package io.forgetdm.apiflow;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import io.forgetdm.common.ApiException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.net.URIBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared REST JSON transport. Each exchange pins approved DNS answers and never automatically retries. */
@Component
public class FlowHttpTransport {
    static final int MAX_REQUEST_BYTES = 256 * 1024;
    static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT");
    private static final ThreadPoolExecutor EXCHANGES = new ThreadPoolExecutor(0, 4,
            30, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "api-flow-http");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final FlowConnectionCatalog catalog;
    private final Lookup lookup;
    private final long deadlineMillis;
    private final ObjectMapper json;

    public record Response(int status, JsonNode body, Map<String, String> headers) {}

    /** Safe diagnostics only. An uncertain write must be reconciled before another write is attempted. */
    public static final class TransportFailure extends RuntimeException {
        private final boolean uncertain;
        private final Integer status;

        TransportFailure(String message, boolean uncertain, Integer status) {
            super(message);
            this.uncertain = uncertain;
            this.status = status;
        }

        public boolean uncertain() { return uncertain; }
        public Integer status() { return status; }
    }

    @FunctionalInterface
    interface Lookup { InetAddress[] resolve(String host) throws UnknownHostException; }

    @Autowired
    public FlowHttpTransport(FlowConnectionCatalog catalog) {
        this(catalog, InetAddress::getAllByName, 20_000);
    }

    FlowHttpTransport(FlowConnectionCatalog catalog, Lookup lookup, long deadlineMillis) {
        this.catalog = catalog;
        this.lookup = lookup;
        this.deadlineMillis = Math.max(1, Math.min(20_000, deadlineMillis));
        json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64).maxStringLength(MAX_REQUEST_BYTES).maxNumberLength(256).build());
        json.getFactory().setStreamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(64).build());
    }

    public Response exchange(FlowConnectionCatalog.Connection supplied, String method,
                             String relativePath, Map<String, String> query, JsonNode body,
                             String idempotencyKey) {
        FlowConnectionCatalog.Connection connection = catalog.registered(supplied);
        if (!METHODS.contains(method == null ? "" : method))
            throw ApiException.bad("API flow transport supports GET, POST and PUT only");
        if ("GET".equals(method) && body != null && !body.isNull())
            throw ApiException.bad("API flow GET requests cannot contain a body");
        if (idempotencyKey != null && !idempotencyKey.matches("[A-Za-z0-9._:-]{1,128}"))
            throw ApiException.bad("API flow idempotency key has an invalid format");
        URI uri = requestUri(connection, relativePath, query);
        Exchange state = new Exchange(new HttpUriRequestBase(method, uri), !"GET".equals(method));
        Future<Response> future;
        try { future = EXCHANGES.submit(() -> exchangeNow(connection, state, body, idempotencyKey)); }
        catch (RejectedExecutionException exception) {
            throw new TransportFailure("API flow transport capacity is temporarily exhausted", false, null);
        }
        try { return future.get(deadlineMillis, TimeUnit.MILLISECONDS); }
        catch (TimeoutException exception) {
            state.cancel();
            future.cancel(true);
            throw failure("API flow request exceeded its deadline", state);
        } catch (InterruptedException exception) {
            state.cancel();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw failure("API flow request was interrupted", state);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof ApiException api) throw api;
            if (exception.getCause() instanceof TransportFailure safe) throw safe;
            throw failure("API flow request failed", state);
        }
    }

    private Response exchangeNow(FlowConnectionCatalog.Connection connection, Exchange state,
                                 JsonNode body, String idempotencyKey) {
        try {
            if (body != null && !body.isNull())
                state.request.setEntity(new ByteArrayEntity(requestBytes(body), ContentType.APPLICATION_JSON));
            Map<String, String> authentication = catalog.authentication(connection);
            URI base = URI.create(connection.baseUrl());
            String host = FlowConnectionCatalog.unbracket(base.getHost());
            InetAddress[] addresses = approvedAddresses(connection, host);
            DnsResolver pinned = pinnedResolver(host, addresses);
            var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(pinned)
                    .setConnectionFactory(ManagedHttpClientConnectionFactory.builder().http1Config(Http1Config.custom()
                            .setMaxHeaderCount(64).setMaxLineLength(8192).setMaxEmptyLineCount(10).build()).build())
                    .setMaxConnTotal(1).setMaxConnPerRoute(1).build();
            RequestConfig configuration = RequestConfig.custom()
                    .setConnectionRequestTimeout(Timeout.ofSeconds(5))
                    .setConnectTimeout(Timeout.ofSeconds(5))
                    .setResponseTimeout(Timeout.ofSeconds(10))
                    .setRedirectsEnabled(false).build();
            try (CloseableHttpClient client = HttpClients.custom().setConnectionManager(manager)
                    .setDefaultRequestConfig(configuration).disableRedirectHandling().disableAutomaticRetries()
                    .disableContentCompression().disableCookieManagement().disableAuthCaching().build()) {
                state.request.setHeader("Accept", "application/json");
                state.request.setHeader("Accept-Encoding", "identity");
                authentication.forEach(state.request::setHeader);
                if (idempotencyKey != null) state.request.setHeader("Idempotency-Key", idempotencyKey);
                if (!state.begin()) throw failure("API flow request was cancelled before dispatch", state);
                return client.execute(state.request, response -> {
                    state.status = response.getCode();
                    try {
                        String encoding = response.getFirstHeader("Content-Encoding") == null ? null
                                : response.getFirstHeader("Content-Encoding").getValue();
                        if (encoding != null && !"identity".equalsIgnoreCase(encoding))
                            throw failure("API flow response used an unsupported content encoding", state);
                        String type = response.getFirstHeader("Content-Type") == null ? null
                                : response.getFirstHeader("Content-Type").getValue();
                        byte[] bytes = responseBytes(response.getEntity(), state);
                        JsonNode result = NullNode.getInstance();
                        if (bytes.length > 0) {
                            if (type == null || !jsonContentType(type))
                                throw failure("API flow response was not JSON", state);
                            try { result = json.readTree(bytes); }
                            catch (IOException exception) { throw failure("API flow response contained invalid JSON", state); }
                            if (result == null) throw failure("API flow response contained invalid JSON", state);
                        }
                        Map<String, String> headers = new LinkedHashMap<>();
                        for (String name : Set.of("retry-after", "content-type")) {
                            var header = response.getFirstHeader(name);
                            if (header != null && header.getValue().length() <= 512
                                    && header.getValue().chars().noneMatch(c -> c < 32 || c == 127))
                                headers.put(name, header.getValue());
                        }
                        return new Response(response.getCode(), result, Map.copyOf(headers));
                    } catch (RuntimeException | IOException exception) {
                        state.request.cancel(); // Do not drain an unbounded or malformed response on close.
                        throw exception;
                    }
                });
            }
        } catch (ApiException | TransportFailure exception) {
            throw exception;
        } catch (Exception exception) {
            throw failure("API flow request failed", state);
        }
    }

    private InetAddress[] approvedAddresses(FlowConnectionCatalog.Connection connection, String host)
            throws UnknownHostException {
        // Only the exact running, registered demo can bypass the external address policy.
        if (connection.demo()) return new InetAddress[]{InetAddress.getByAddress(new byte[]{127, 0, 0, 1})};
        InetAddress[] resolved = lookup.resolve(host);
        if (resolved == null || resolved.length == 0 || resolved.length > 32)
            throw ApiException.bad("API flow endpoint DNS resolution failed");
        for (InetAddress address : resolved)
            if (!FlowConnectionCatalog.allowedAddress(address, connection.allowPrivate()))
                throw ApiException.bad("API flow endpoint resolves to a prohibited address");
        return resolved.clone();
    }

    static DnsResolver pinnedResolver(String host, InetAddress[] approved) {
        InetAddress[] addresses = approved.clone();
        return new DnsResolver() {
            @Override public InetAddress[] resolve(String requested) throws UnknownHostException {
                if (!host.equalsIgnoreCase(FlowConnectionCatalog.unbracket(requested)))
                    throw new UnknownHostException("Unapproved API flow host");
                return addresses.clone();
            }
            @Override public String resolveCanonicalHostname(String requested) throws UnknownHostException {
                resolve(requested);
                return host;
            }
        };
    }

    static URI requestUri(FlowConnectionCatalog.Connection connection, String relativePath,
                          Map<String, String> query) {
        if (relativePath == null || relativePath.length() > 2048 || !FlowConnectionCatalog.safePath(relativePath)
                || relativePath.contains(":") || relativePath.contains("?") || relativePath.contains("#"))
            throw ApiException.bad("API flow path must stay inside the connection base path");
        try {
            URI base = URI.create(connection.baseUrl());
            String path = base.getRawPath();
            while (path.endsWith("/") && !path.isEmpty()) path = path.substring(0, path.length() - 1);
            String suffix = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
            URIBuilder uri = new URIBuilder(base).setPath(path + (suffix.isEmpty() ? "" : "/" + suffix));
            if (query != null) {
                if (query.size() > 64) throw new IllegalArgumentException();
                for (var entry : query.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null || entry.getKey().length() > 128
                            || entry.getValue().length() > 4096 || entry.getKey().isBlank()
                            || entry.getKey().chars().anyMatch(c -> c < 32 || c == 127)
                            || entry.getValue().chars().anyMatch(c -> c < 32 || c == 127))
                        throw new IllegalArgumentException();
                    uri.addParameter(entry.getKey(), entry.getValue());
                }
            }
            URI result = uri.build();
            if (result.toASCIIString().length() > 16_384) throw new IllegalArgumentException();
            return result;
        } catch (Exception exception) {
            throw ApiException.bad("API flow request path or query is invalid");
        }
    }

    private byte[] requestBytes(JsonNode body) {
        try (ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            OutputStream bounded = new OutputStream() {
                private int total;
                @Override public void write(int value) throws IOException {
                    if (++total > MAX_REQUEST_BYTES) throw new IOException();
                    buffer.write(value);
                }
                @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                    if (length > MAX_REQUEST_BYTES - total) throw new IOException();
                    total += length;
                    buffer.write(bytes, offset, length);
                }
            };
            json.writeValue(bounded, body);
            return buffer.toByteArray();
        } catch (IOException exception) {
            throw ApiException.bad("API flow request exceeds JSON size or nesting limits");
        }
    }

    private static byte[] responseBytes(HttpEntity entity, Exchange state) throws IOException {
        if (entity == null) return new byte[0];
        if (entity.getContentLength() > MAX_RESPONSE_BYTES)
            throw failure("API flow response exceeds its byte limit", state);
        try (InputStream input = entity.getContent(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read > MAX_RESPONSE_BYTES - output.size()) {
                    state.request.cancel(); // Abort before stream close can attempt to drain the remaining entity.
                    throw failure("API flow response exceeds its byte limit", state);
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static boolean jsonContentType(String type) {
        String mime = type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return "application/json".equals(mime) || (mime.startsWith("application/") && mime.endsWith("+json"));
    }

    private static TransportFailure failure(String message, Exchange state) {
        return new TransportFailure(message, state.write && state.dispatched.get(), state.status);
    }

    private static final class Exchange {
        final HttpUriRequestBase request;
        final boolean write;
        final AtomicBoolean dispatched = new AtomicBoolean();
        volatile Integer status;
        private boolean cancelled;

        Exchange(HttpUriRequestBase request, boolean write) { this.request = request; this.write = write; }

        synchronized boolean begin() {
            if (cancelled || Thread.currentThread().isInterrupted()) return false;
            dispatched.set(true);
            return true;
        }

        synchronized void cancel() { cancelled = true; request.cancel(); }
    }
}
