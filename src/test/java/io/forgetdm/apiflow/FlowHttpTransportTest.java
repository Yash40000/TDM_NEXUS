package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowHttpTransportTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BankingDemoApi demo = mock(BankingDemoApi.class);
    private HttpServer server;
    private ExecutorService serverThreads;
    private FlowConnectionCatalog catalog;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
        if (serverThreads != null) serverThreads.shutdownNow();
    }

    @Test
    void requestKeepsBasePathEscapesQueryAndUsesOnlyControlledCredentials() throws Exception {
        AtomicReference<String> method = new AtomicReference<>(), path = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>(), key = new AtomicReference<>();
        start(exchange -> {
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().toASCIIString());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            key.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.getRequestBody().readAllBytes();
            reply(exchange, 201, "{\"accountId\":\"ACC-1\"}");
        });
        var response = transport().exchange(catalog.require("banking-demo"), "POST", "/accounts",
                Map.of("search", "A&B /?"), json.readTree("{\"name\":\"Synthetic test\"}"), "run-1-step-2");
        assertEquals(201, response.status());
        assertEquals("ACC-1", response.body().path("accountId").asText());
        assertEquals("POST", method.get());
        assertTrue(path.get().startsWith("/banking/v1/accounts?search="));
        assertTrue(path.get().contains("%26"));
        assertEquals("Bearer isolated-test-token", authorization.get());
        assertEquals("run-1-step-2", key.get());
    }

    @Test
    void returnsNonSuccessJsonAndOnlySelectedResponseHeaders() throws Exception {
        start(exchange -> {
            exchange.getResponseHeaders().set("Retry-After", "2");
            exchange.getResponseHeaders().set("Set-Cookie", "private-session=secret");
            exchange.getResponseHeaders().set("X-Internal-Token", "secret");
            reply(exchange, 429, "{\"error\":\"rate_limit\"}");
        });
        var response = transport().exchange(catalog.require("banking-demo"), "GET", "customers", Map.of(), null, null);
        assertEquals(429, response.status());
        assertEquals("rate_limit", response.body().path("error").asText());
        assertEquals(Map.of("retry-after", "2", "content-type", "application/json"), response.headers());
    }

    @Test
    void redirectsAreReturnedWithoutFollowingThemOrReplayingWrites() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        start(exchange -> {
            hits.incrementAndGet();
            exchange.getResponseHeaders().set("Location", "/banking/v1/redirect-target");
            reply(exchange, 307, "{\"redirect\":true}");
        });
        var response = transport().exchange(catalog.require("banking-demo"), "POST", "redirect", Map.of(),
                json.createObjectNode(), "write-once");
        assertEquals(307, response.status());
        assertEquals(1, hits.get());
    }

    @Test
    void transportDoesNotRetryAWriteWhenServerClosesWithoutResponse() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        start(exchange -> { writes.incrementAndGet(); exchange.getRequestBody().readAllBytes(); exchange.close(); });
        var failure = assertThrows(FlowHttpTransport.TransportFailure.class, () -> transport().exchange(
                catalog.require("banking-demo"), "POST", "write", Map.of(), json.createObjectNode(), "once-only"));
        assertTrue(failure.uncertain());
        assertEquals(1, writes.get());
        assertNull(failure.getCause());
    }

    @Test
    void responseSizeAndJsonDepthLimitsReturnSafeFailureWithKnownHttpStatus() throws Exception {
        AtomicReference<String> payload = new AtomicReference<>("{\"secret\":\"" + "x".repeat(FlowHttpTransport.MAX_RESPONSE_BYTES) + "\"}");
        start(exchange -> reply(exchange, 200, payload.get()));
        var oversized = assertThrows(FlowHttpTransport.TransportFailure.class, () -> transport().exchange(
                catalog.require("banking-demo"), "GET", "large", Map.of(), null, null));
        assertEquals(200, oversized.status());
        assertFalse(oversized.uncertain());
        assertFalse(oversized.getMessage().contains("secret"));
        payload.set("[".repeat(70) + "1" + "]".repeat(70));
        var nested = assertThrows(FlowHttpTransport.TransportFailure.class, () -> transport().exchange(
                catalog.require("banking-demo"), "GET", "nested", Map.of(), null, null));
        assertEquals(200, nested.status());
        assertNull(nested.getCause());
    }

    @Test
    void invalidJsonAndCompressionNeverLeakProviderPayloads() throws Exception {
        AtomicInteger call = new AtomicInteger();
        start(exchange -> {
            if (call.incrementAndGet() == 2) exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            reply(exchange, 500, "provider-secret invalid JSON");
        });
        for (int i = 0; i < 2; i++) {
            var failure = assertThrows(FlowHttpTransport.TransportFailure.class, () -> transport().exchange(
                    catalog.require("banking-demo"), "GET", "invalid", Map.of(), null, null));
            assertEquals(500, failure.status());
            assertFalse(failure.getMessage().contains("provider-secret"));
            assertNull(failure.getCause());
        }
    }

    @Test
    void oversizedWriteIsRejectedBeforeTheServerReceivesAnything() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        start(exchange -> { writes.incrementAndGet(); reply(exchange, 200, "{}"); });
        var body = json.createObjectNode().put("data", "x".repeat(FlowHttpTransport.MAX_REQUEST_BYTES));
        assertThrows(ApiException.class, () -> transport().exchange(catalog.require("banking-demo"),
                "PUT", "large", Map.of(), body, null));
        assertEquals(0, writes.get());
    }

    @Test
    void chunkedResponseCannotEvadeTheByteLimit() throws Exception {
        start(exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                byte[] block = "x".repeat(8192).getBytes(StandardCharsets.UTF_8);
                for (int i = 0; i < 130; i++) output.write(block);
            } finally { exchange.close(); }
        });
        var failure = assertThrows(FlowHttpTransport.TransportFailure.class, () -> transport().exchange(
                catalog.require("banking-demo"), "GET", "chunked", Map.of(), null, null));
        assertEquals("API flow response exceeds its byte limit", failure.getMessage());
    }

    @Test
    void excessiveResponseHeadersAreBoundedBeforeBodyParsing() throws Exception {
        start(exchange -> {
            exchange.getResponseHeaders().set("X-Large", "x".repeat(16_384));
            reply(exchange, 200, "{}");
        });
        var failure = assertThrows(FlowHttpTransport.TransportFailure.class, () -> transport().exchange(
                catalog.require("banking-demo"), "GET", "headers", Map.of(), null, null));
        assertFalse(failure.uncertain());
        assertNull(failure.getCause());
    }

    @Test
    void absoluteDeadlineCancelsStalledWriteAndMarksItsOutcomeUncertain() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        start(exchange -> {
            received.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        try {
            var bounded = new FlowHttpTransport(catalog, InetAddress::getAllByName, 500);
            var failure = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThrows(
                    FlowHttpTransport.TransportFailure.class, () -> bounded.exchange(catalog.require("banking-demo"),
                            "POST", "stall", Map.of(), json.createObjectNode(), "deadline-write")));
            assertTrue(received.await(1, TimeUnit.SECONDS));
            assertTrue(failure.uncertain());
        } finally { release.countDown(); }
    }

    @Test
    void dnsDeadlineBeforeDispatchIsNotAnUncertainWrite() {
        var external = externalCatalog();
        var bounded = new FlowHttpTransport(external, host -> {
            try { new CountDownLatch(1).await(5, TimeUnit.SECONDS); }
            catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
            throw new UnknownHostException("private details");
        }, 50);
        var failure = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThrows(
                FlowHttpTransport.TransportFailure.class, () -> bounded.exchange(external.require("external"),
                        "POST", "customers", Map.of(), json.createObjectNode(), null)));
        assertFalse(failure.uncertain());
        assertFalse(failure.getMessage().contains("private details"));
    }

    @Test
    void allDnsAnswersMustPassPolicyBeforeAnyConnectionIsAttempted() throws Exception {
        var external = externalCatalog();
        var bounded = new FlowHttpTransport(external, host -> new InetAddress[]{
                InetAddress.getByName("8.8.8.8"), InetAddress.getByName("127.0.0.1")}, 1000);
        assertThrows(ApiException.class, () -> bounded.exchange(external.require("external"),
                "GET", "customers", Map.of(), null, null));
    }

    @Test
    void pinnedResolverCannotResolveAnotherHostOrChangeItsApprovedAddresses() throws Exception {
        var original = new InetAddress[]{InetAddress.getByName("8.8.8.8")};
        var resolver = FlowHttpTransport.pinnedResolver("api.example.test", original);
        original[0] = InetAddress.getByName("127.0.0.1");
        var returned = resolver.resolve("api.example.test");
        assertEquals("8.8.8.8", returned[0].getHostAddress());
        returned[0] = original[0];
        assertEquals("8.8.8.8", resolver.resolve("api.example.test")[0].getHostAddress());
        assertThrows(UnknownHostException.class, () -> resolver.resolve("attacker.test"));
        assertThrows(UnknownHostException.class, () -> resolver.resolveCanonicalHostname("attacker.test"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../admin", "/../admin", "https://attacker.test", "//attacker.test/admin", "/%2e%2e/admin",
            "/%252e%252e/admin", "/customers/./admin", "/customers\\..\\admin", "/customers;ignored/../admin", "/a?b=c", "/a#b"})
    void pathEscapesAndAmbiguousEncodingsAreRejected(String path) {
        var external = externalCatalog();
        assertThrows(ApiException.class, () -> FlowHttpTransport.requestUri(external.require("external"), path, Map.of()));
    }

    @Test
    void aLeadingSlashStillStaysUnderTheDeploymentPrefix() {
        var external = externalCatalog();
        assertEquals(URI.create("https://api.example.test/approved/v1/customers"),
                FlowHttpTransport.requestUri(external.require("external"), "/customers", Map.of()));
        assertThrows(ApiException.class, () -> new FlowHttpTransport(external).exchange(external.require("external"),
                "DELETE", "customers", Map.of(), null, null));
    }

    private FlowConnectionCatalog externalCatalog() {
        return new FlowConnectionCatalog(json, demo,
                "[{\"id\":\"external\",\"label\":\"Approved test API\",\"baseUrl\":\"https://api.example.test/approved/v1\"}]");
    }

    private FlowHttpTransport transport() { return new FlowHttpTransport(catalog); }

    private void start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0), 0);
        serverThreads = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "flow-transport-test-server");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(serverThreads);
        server.createContext("/banking/v1", handler);
        server.start();
        when(demo.enabled()).thenReturn(true);
        when(demo.baseUri()).thenReturn(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/banking/v1"));
        when(demo.token()).thenReturn("isolated-test-token");
        catalog = new FlowConnectionCatalog(json, demo, "[]");
    }

    private static void reply(HttpExchange exchange, int status, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
        finally { exchange.close(); }
    }
}
