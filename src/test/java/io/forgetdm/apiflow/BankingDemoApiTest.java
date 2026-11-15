package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.junit.jupiter.api.Assertions.*;

class BankingDemoApiTest {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private JdbcTemplate jdbc;
    private BankingDemoApi api;

    @BeforeEach
    void setup() throws Exception {
        DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:banking_demo_"
                + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V106__api_flow_demo_bank.sql")).execute(source);
        jdbc = new JdbcTemplate(source);
        api = new BankingDemoApi(jdbc, json, true, 0);
        api.start();
    }

    @AfterEach
    void cleanup() {
        api.stop();
    }

    @Test void performanceProbeMeasuresTenRealReadOnlyRequestsAndEnforcesBounds() throws Exception {
        long before=jdbc.queryForObject("SELECT COUNT(*) FROM api_flow_demo_card",Long.class);
        var response=get("/performance-smoke?profile=FIXTURE_SMOKE&authorized=true");
        assertEquals(200,response.statusCode());
        var evidence=body(response);
        assertEquals(10,evidence.path("completedSamples").asInt());
        assertEquals(10,evidence.path("samples").size());
        assertEquals(0,evidence.path("errors").asInt());
        assertEquals(1,evidence.path("virtualUsers").asInt());
        assertTrue(evidence.path("p95Ms").asDouble()>0);
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM api_flow_demo_card",Long.class));
        for(String query:List.of("profile=LOAD&authorized=true","profile=FIXTURE_SMOKE&authorized=false","profile=FIXTURE_SMOKE&authorized=true&requests=1000","profile=FIXTURE_SMOKE&authorized=true&target=https://example.com"))
            assertEquals(400,get("/performance-smoke?"+query).statusCode());
        assertFalse(response.body().contains("DEMO-CARD")); // Only numeric aggregates/sample evidence leave the runner.
    }

    @Test void performanceProbeAbortsOnInvalidResponseContract() throws Exception {
        jdbc.update("DELETE FROM api_flow_demo_card");
        var evidence=body(get("/performance-smoke?profile=FIXTURE_SMOKE&authorized=true"));
        assertEquals(1,evidence.path("completedSamples").asInt());
        assertEquals(1,evidence.path("errors").asInt());
        assertTrue(evidence.path("aborted").asBoolean());
        assertFalse(evidence.path("passed").asBoolean());
    }

    @Test
    void createsCustomerThenAccountThenCardUsingOnlyReturnedIdsAndReadsItBack() throws Exception {
        HttpResponse<String> customerResponse = post("/customers", "chain-customer",
                Map.of("externalRef", "DEMO-flow-customer-1", "name", "Fictional Demo Flow Customer"));
        assertEquals(201, customerResponse.statusCode());
        String customerId = body(customerResponse).path("id").asText();
        assertTrue(customerId.startsWith("DEMO-CUS-"));

        HttpResponse<String> accountResponse = post("/accounts", "chain-account",
                Map.of("externalRef", "DEMO-flow-account-1", "customerId", customerId, "currency", "USD"));
        assertEquals(201, accountResponse.statusCode());
        String accountId = body(accountResponse).path("id").asText();
        assertEquals(customerId, body(accountResponse).path("customerId").asText());

        HttpResponse<String> cardResponse = post("/cards", "chain-card", Map.of("externalRef", "DEMO-flow-card-1",
                "customerId", customerId, "accountId", accountId, "status", "ACTIVE"));
        assertEquals(201, cardResponse.statusCode());
        JsonNode card = body(cardResponse);
        assertTrue(card.path("id").asText().startsWith("DEMO-CARD-"));
        assertEquals(customerId, card.path("customerId").asText());
        assertEquals(accountId, card.path("accountId").asText());
        assertEquals("ACTIVE", card.path("status").asText());
        assertDoesNotThrow(() -> Instant.parse(card.path("createdAt").asText()));
        HttpResponse<String> readback = get("/cards/" + card.path("id").asText());
        assertEquals(200, readback.statusCode());
        assertEquals(card, body(readback));
        assertEquals(71, count("api_flow_demo_customer"));
        assertEquals(71, count("api_flow_demo_account"));
        assertEquals(71, count("api_flow_demo_card"));
    }

    @Test
    void adjustsOnlyTheBoundFictionalCardAndReplaysOneApprovedWrite() throws Exception {
        String path = "/environments/5/customers/DEMO-CUS-SEED-001/cards/DEMO-CARD-SEED-001";
        assertEquals("FAILED", body(get("/cards/DEMO-CARD-SEED-001")).path("status").asText());
        HttpResponse<String> changed = put(path, "adjust-seed-001", "ACTIVE");
        assertEquals(200, changed.statusCode());
        assertEquals(5, body(changed).path("environmentId").asInt());
        assertEquals("ACTIVE", body(get("/cards/DEMO-CARD-SEED-001")).path("status").asText());
        HttpResponse<String> replay = put(path, "adjust-seed-001", "ACTIVE");
        assertEquals(changed.body(), replay.body());
        assertEquals("true", replay.headers().firstValue("Idempotency-Replayed").orElseThrow());
        assertEquals(409, put(path, "adjust-seed-001", "FAILED").statusCode());
        assertEquals(404, put("/environments/5/customers/DEMO-CUS-SEED-002/cards/DEMO-CARD-SEED-001",
                "adjust-wrong-customer", "FAILED").statusCode());
        assertEquals(400, put(path, "adjust-invalid", "UNKNOWN").statusCode());
        assertEquals("ACTIVE", body(get("/cards/DEMO-CARD-SEED-001")).path("status").asText());
        assertEquals(1, count("api_flow_demo_idempotency"));
    }

    @Test
    void filtersAndPaginatesSixtyFailedFixturesStablyAcrossThreeHttpPages() throws Exception {
        String since = URLEncoder.encode(Instant.now().minus(7, ChronoUnit.DAYS).toString(), StandardCharsets.UTF_8);
        String cursor = "0";
        Set<String> ids = new HashSet<>();
        List<String> orderedIds = new ArrayList<>();
        List<Integer> pageSizes = new ArrayList<>();
        while (cursor != null) {
            HttpResponse<String> response = get("/cards?status=FAILED&since=" + since + "&limit=20&cursor=" + cursor);
            assertEquals(200, response.statusCode());
            JsonNode page = body(response);
            pageSizes.add(page.path("items").size());
            for (JsonNode card : page.path("items")) {
                assertEquals("FAILED", card.path("status").asText());
                assertTrue(ids.add(card.path("id").asText()), "Pagination repeated a record");
                orderedIds.add(card.path("id").asText());
                assertTrue(Instant.parse(card.path("createdAt").asText()).isAfter(Instant.now().minus(7, ChronoUnit.DAYS)));
            }
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asText();
            assertTrue(pageSizes.size() <= 3);
        }
        assertEquals(List.of(20, 20, 20), pageSizes);
        assertEquals(60, ids.size());
        assertEquals("DEMO-CARD-SEED-001", orderedIds.get(0));
        assertEquals("DEMO-CARD-SEED-060", orderedIds.get(59));
        assertEquals(10, body(get("/cards?status=ACTIVE&limit=100")).path("items").size());
        assertEquals(0, body(get("/cards?since=" + URLEncoder.encode(Instant.now().toString(), StandardCharsets.UTF_8))).path("items").size());
        assertEquals(0, body(get("/cards?cursor=999")).path("items").size());
    }

    @Test
    void idempotencyReplaysExactOriginalResponseAndRejectsChangedRequestWithoutWrites() throws Exception {
        HttpResponse<String> created = post("/customers", "demo-stable-key", Map.of("externalRef", "DEMO-replay", "name", "Fictional Demo Replay"));
        HttpResponse<String> replay = rawPost("/customers", "demo-stable-key",
                "{\"name\":\"Fictional Demo Replay\", \"externalRef\":\"DEMO-replay\"}", api.token());
        assertEquals(201, created.statusCode());
        assertEquals(201, replay.statusCode());
        assertEquals(created.body(), replay.body());
        assertEquals("true", replay.headers().firstValue("Idempotency-Replayed").orElseThrow());
        assertEquals(71, count("api_flow_demo_customer"));
        assertEquals(1, count("api_flow_demo_idempotency"));
        HttpResponse<String> collision = post("/customers", "demo-stable-key", Map.of("externalRef", "DEMO-replay", "name", "Fictional Demo Changed"));
        assertEquals(409, collision.statusCode());
        assertEquals(71, count("api_flow_demo_customer"));
        assertEquals(1, count("api_flow_demo_idempotency"));
    }

    @Test
    void concurrentIdenticalRequestsCreateOnePersistentRecord() throws Exception {
        HttpRequest request = postRequest("/customers", "demo-concurrent-key",
                json.writeValueAsString(Map.of("externalRef", "DEMO-concurrent", "name", "Fictional Demo Concurrent")), api.token());
        List<CompletableFuture<HttpResponse<String>>> requests = new ArrayList<>();
        for (int i = 0; i < 12; i++) requests.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
        Set<String> responses = new HashSet<>();
        for (CompletableFuture<HttpResponse<String>> task : requests) {
            HttpResponse<String> response = task.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(201, response.statusCode());
            responses.add(response.body());
        }
        assertEquals(1, responses.size());
        assertEquals(71, count("api_flow_demo_customer"));
        assertEquals(1, count("api_flow_demo_idempotency"));
    }

    @Test
    void requiresTokenAndIdempotencyKeyAndRejectsOversizedOrMalformedRequests() throws Exception {
        String customer = "{\"externalRef\":\"DEMO-denied\",\"name\":\"Fictional Demo Denied\"}";
        assertEquals(401, rawPost("/customers", "denied", customer, null).statusCode());
        assertEquals(401, rawPost("/customers", "denied", customer, "wrong-token").statusCode());
        assertEquals(400, rawPost("/customers", null, customer, api.token()).statusCode());
        assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(api.baseUri() + "/cards")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(401, client.send(HttpRequest.newBuilder(api.baseUri().resolve("/health")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(413, rawPost("/customers", "oversized", " ".repeat(16_385), api.token()).statusCode());
        assertEquals(400, rawPost("/customers", "duplicate-json", "{\"name\":\"x\",\"name\":\"y\",\"externalRef\":\"DEMO-dup\"}", api.token()).statusCode());
        assertEquals(400, rawPost("/customers", "trailing-json", customer + " {}", api.token()).statusCode());
        assertEquals(400, get("/cards?limit=101").statusCode());
        assertEquals(400, get("/cards?limit=0").statusCode());
        assertEquals(400, get("/cards?cursor=-1").statusCode());
        assertEquals(400, get("/cards?status=UNKNOWN").statusCode());
        assertEquals(400, get("/cards?since=not-a-time").statusCode());
        assertEquals(400, get("/cards?limit=1&limit=2").statusCode());
        assertEquals(400, get("/cards?privateData=1").statusCode());
        assertEquals(70, count("api_flow_demo_customer"));
        assertEquals(0, count("api_flow_demo_idempotency"));
    }

    @Test
    void failedRelationshipsAndDuplicateReferencesRollBackBusinessAndIdempotencyRows() throws Exception {
        assertEquals(422, post("/accounts", "bad-customer", Map.of("externalRef", "DEMO-bad-account",
                "customerId", "DEMO-CUS-does-not-exist", "currency", "USD")).statusCode());
        assertEquals(422, post("/cards", "bad-owner", Map.of("externalRef", "DEMO-bad-card",
                "customerId", "DEMO-CUS-SEED-002", "accountId", "DEMO-ACC-SEED-001", "status", "ACTIVE")).statusCode());
        assertEquals(400, post("/cards", "bad-status", Map.of("externalRef", "DEMO-bad-card",
                "customerId", "DEMO-CUS-SEED-001", "accountId", "DEMO-ACC-SEED-001", "status", "INVALID")).statusCode());
        assertEquals(409, post("/customers", "duplicate-ref", Map.of("externalRef", "DEMO-SEED-CUSTOMER-001", "name", "Fictional Demo Duplicate")).statusCode());
        assertEquals(70, count("api_flow_demo_customer"));
        assertEquals(70, count("api_flow_demo_account"));
        assertEquals(70, count("api_flow_demo_card"));
        assertEquals(0, count("api_flow_demo_idempotency"));
        // A failed attempt must not consume a key or leave an orphan business row.
        assertEquals(201, post("/accounts", "bad-customer", Map.of("externalRef", "DEMO-valid-account",
                "customerId", "DEMO-CUS-SEED-001", "currency", "USD")).statusCode());
    }

    @Test
    void persistedRowsAndIdempotencySurviveDemoServiceRestartWhileCredentialRotates() throws Exception {
        Map<String, String> payload = Map.of("externalRef", "DEMO-persist", "name", "Fictional Demo Persistent");
        HttpResponse<String> created = post("/customers", "persist-key", payload);
        assertEquals(201, created.statusCode());
        String oldToken = api.token();
        api.stop();
        api = new BankingDemoApi(jdbc, json, true, 0);
        api.start();
        assertTrue(api.enabled());
        assertNotEquals(oldToken, api.token());
        assertEquals(71, count("api_flow_demo_customer"), "Restart must not reseed duplicate fixtures");
        assertEquals(70, count("api_flow_demo_card"));
        HttpResponse<String> replay = post("/customers", "persist-key", payload);
        assertEquals(201, replay.statusCode());
        assertEquals(created.body(), replay.body());
        assertEquals("true", replay.headers().firstValue("Idempotency-Replayed").orElseThrow());
        assertEquals(401, rawPost("/customers", "persist-key", json.writeValueAsString(payload), oldToken).statusCode());
        assertEquals(1, count("api_flow_demo_idempotency"));
    }

    @Test
    void boundsGeneratedDataAndNeverExposesCredentialInDocumentation() throws Exception {
        jdbc.update("INSERT INTO api_flow_demo_customer(id, external_ref, name, created_at, fixture) "
                + "SELECT CONCAT('DEMO-CUS-CAP-', seq.n), CONCAT('DEMO-CAP-', seq.n), 'Fictional Capacity Fixture', CURRENT_TIMESTAMP, FALSE FROM SYSTEM_RANGE(1, 10000) AS seq(n)");
        assertEquals(429, post("/customers", "capacity-key", Map.of("externalRef", "DEMO-capacity-excess", "name", "Fictional Excess")).statusCode());
        assertEquals(10070, count("api_flow_demo_customer"));
        assertEquals(0, count("api_flow_demo_idempotency"));
        HttpResponse<String> docs = get("/openapi.json");
        assertEquals(200, docs.statusCode());
        assertEquals("3.0.3", body(docs).path("openapi").asText());
        assertTrue(body(docs).path("paths").has("/cards/{id}"));
        assertFalse(docs.body().contains(api.token()));
        assertEquals("127.0.0.1", api.baseUri().getHost());
    }

    @Test
    void disabledServiceDoesNotStartOrSeed() throws Exception {
        api.stop();
        jdbc.update("DELETE FROM api_flow_demo_card");
        jdbc.update("DELETE FROM api_flow_demo_account");
        jdbc.update("DELETE FROM api_flow_demo_customer");
        api = new BankingDemoApi(jdbc, json, false, 0);
        api.start();
        assertFalse(api.enabled());
        assertEquals(0, count("api_flow_demo_customer"));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private JsonNode body(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(api.baseUri() + path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + api.token()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String key, Map<String, String> payload) throws Exception {
        return rawPost(path, key, json.writeValueAsString(payload), api.token());
    }

    private HttpResponse<String> put(String path, String key, String status) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(api.baseUri() + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + api.token()).header("Idempotency-Key", key)
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("status", status)))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> rawPost(String path, String key, String payload, String token) throws Exception {
        return client.send(postRequest(path, key, payload, token), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest postRequest(String path, String key, String payload, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(api.baseUri() + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (key != null) builder.header("Idempotency-Key", key);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder.POST(HttpRequest.BodyPublishers.ofString(payload)).build();
    }
}
