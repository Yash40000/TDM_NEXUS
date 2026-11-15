package io.forgetdm.apiflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** A real, opt-in HTTP application with only fictional data in dedicated metadata tables. */
@Component
@DependsOnDatabaseInitialization
public class BankingDemoApi {
    private static final String PREFIX = "/banking/v1";
    private static final int MAX_BODY_BYTES = 16_384;
    private static final int MAX_GENERATED_PER_ENTITY = 10_000;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    private final boolean configured;
    private final int port;
    private final String processToken;
    private volatile HttpServer server;
    private ThreadPoolExecutor executor;
    private final java.util.concurrent.Semaphore performanceProbe = new java.util.concurrent.Semaphore(1);

    public BankingDemoApi(JdbcTemplate jdbc, ObjectMapper json,
            @Value("${forgetdm.api-flow.demo-enabled:${FORGETDM_API_FLOW_DEMO_ENABLED:false}}") boolean configured,
            @Value("${forgetdm.api-flow.demo-port:${FORGETDM_API_FLOW_DEMO_PORT:18089}}") int port) {
        this.jdbc = jdbc;
        this.json = json.copy().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(
                java.util.Objects.requireNonNull(jdbc.getDataSource(), "Demo metadata datasource is required")));
        this.configured = configured;
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Invalid demo API port");
        this.port = port;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        this.processToken = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    public boolean enabled() {
        return server != null;
    }

    public URI baseUri() {
        HttpServer current = server;
        return URI.create("http://127.0.0.1:" + (current == null ? port : current.getAddress().getPort()) + PREFIX);
    }

    /** For the internal connection catalog only. Never serialize or log this value. */
    public String token() {
        return processToken;
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() throws IOException {
        if (!configured || server != null) return;
        // ReadyEvent and the database initialization dependency ensure Flyway has finished.
        seedFixtures();
        HttpServer created = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
        executor = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(64), runnable -> {
                    Thread thread = new Thread(runnable, "api-flow-banking-demo");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        created.setExecutor(executor);
        created.createContext("/", this::handle);
        created.start();
        server = created;
    }

    @PreDestroy
    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            List<String> auth = exchange.getRequestHeaders().get("Authorization");
            if (auth == null || auth.size() != 1 || !MessageDigest.isEqual(
                    auth.get(0).getBytes(StandardCharsets.UTF_8),
                    ("Bearer " + processToken).getBytes(StandardCharsets.UTF_8))) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                throw problem(401, "A valid demo connection token is required");
            }
            URI uri = exchange.getRequestURI();
            if (uri.toString().length() > 2048) throw problem(414, "Request URI is too long");
            String path = uri.getPath();
            String method = exchange.getRequestMethod();
            Response response;
            if ("GET".equals(method) && ("/health".equals(path) || (PREFIX + "/health").equals(path))) {
                response = response(200, Map.of("status", "UP", "fixture", "fictional-banking-demo"));
            } else if ("GET".equals(method) && (PREFIX + "/performance-smoke").equals(path)) {
                Map<String,String> parameters = query(uri.getRawQuery());
                if (!parameters.equals(Map.of("profile", "FIXTURE_SMOKE", "authorized", "true")))
                    throw problem(400, "Only the approved FIXTURE_SMOKE profile is supported; external targets and overrides are forbidden");
                if (!performanceProbe.tryAcquire()) throw problem(429, "A fixture smoke probe is already running");
                try { response = response(200, PerformanceDemoProbe.run(baseUri(), processToken, json)); }
                finally { performanceProbe.release(); }
            } else if ("GET".equals(method) && ("/openapi.json".equals(path) || (PREFIX + "/openapi.json").equals(path))) {
                response = response(200, openApi());
            } else if ("POST".equals(method) && Set.of(PREFIX + "/customers", PREFIX + "/accounts", PREFIX + "/cards").contains(path)) {
                if (uri.getRawQuery() != null) throw problem(400, "POST query parameters are not supported");
                List<String> keys = exchange.getRequestHeaders().get("Idempotency-Key");
                if (keys == null || keys.size() != 1 || !keys.get(0).matches("[A-Za-z0-9_.:/-]{1,200}")) {
                    throw problem(400, "Idempotency-Key is required (1 to 200 safe characters)");
                }
                String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
                if (contentType == null || !contentType.toLowerCase(Locale.ROOT).split(";", 2)[0].trim().equals("application/json")) {
                    throw problem(415, "Content-Type must be application/json");
                }
                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
                if (body.length > MAX_BODY_BYTES) throw problem(413, "Request body is too large");
                JsonNode payload;
                try {
                    payload = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
                } catch (JsonProcessingException invalid) {
                    throw problem(400, "A valid JSON object is required");
                }
                if (payload == null || !payload.isObject()) throw problem(400, "A JSON object is required");
                response = create(path.substring(PREFIX.length()), keys.get(0), payload);
            } else if ("PUT".equals(method) && path.matches(java.util.regex.Pattern.quote(PREFIX)
                    + "/environments/[0-9]{1,12}/customers/DEMO-CUS-[A-Za-z0-9-]{1,48}/cards/DEMO-CARD-[A-Za-z0-9-]{1,48}")) {
                if (uri.getRawQuery() != null) throw problem(400, "Card adjustment does not accept query parameters");
                List<String> keys = exchange.getRequestHeaders().get("Idempotency-Key");
                if (keys == null || keys.size() != 1 || !keys.get(0).matches("[A-Za-z0-9_.:/-]{1,200}"))
                    throw problem(400, "Idempotency-Key is required");
                String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
                if (contentType == null || !contentType.toLowerCase(Locale.ROOT).split(";", 2)[0].trim().equals("application/json"))
                    throw problem(415, "Content-Type must be application/json");
                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
                if (body.length > MAX_BODY_BYTES) throw problem(413, "Request body is too large");
                JsonNode payload;
                try { payload = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body); }
                catch (JsonProcessingException invalid) { throw problem(400, "A valid JSON object is required"); }
                if (payload == null || !payload.isObject()) throw problem(400, "A JSON object is required");
                response = adjustCard(path.substring(PREFIX.length()), keys.get(0), payload);
            } else if ("GET".equals(method) && (PREFIX + "/cards").equals(path)) {
                response = listCards(query(uri.getRawQuery()));
            } else if ("GET".equals(method) && path.startsWith(PREFIX + "/cards/")) {
                if (uri.getRawQuery() != null) throw problem(400, "Card readback does not accept query parameters");
                String id = path.substring((PREFIX + "/cards/").length());
                if (!id.matches("DEMO-CARD-[A-Za-z0-9-]{1,48}")) throw problem(404, "Demo card not found");
                List<Map<String, Object>> cards = jdbc.query("SELECT * FROM api_flow_demo_card WHERE id = ?", this::card, id);
                if (cards.isEmpty()) throw problem(404, "Demo card not found");
                response = response(200, cards.get(0));
            } else {
                throw problem(404, "Demo endpoint not found");
            }
            send(exchange, response);
        } catch (DemoProblem failure) {
            send(exchange, response(failure.status, Map.of("error", failure.getMessage())));
        } catch (DataIntegrityViolationException conflict) {
            send(exchange, response(409, Map.of("error", "A demo externalRef or idempotency key already exists")));
        } catch (Exception failure) {
            // Do not log request bodies, credentials, or database errors from the demo application.
            send(exchange, response(500, Map.of("error", "Demo request failed")));
        } finally {
            exchange.close();
        }
    }

    private synchronized Response create(String endpoint, String key, JsonNode payload) {
        String keyHash = hash(key);
        Map<String, String> fields = new TreeMap<>();
        payload.fields().forEachRemaining(field -> {
            if (!field.getValue().isTextual()) throw problem(400, "All request fields must be strings");
            fields.put(field.getKey(), field.getValue().textValue());
        });
        String requestHash = hash(serialize(fields));
        return transactions.execute(transaction -> {
            List<Map<String, Object>> existing = jdbc.query("SELECT request_hash, response_status, response_body FROM api_flow_demo_idempotency WHERE endpoint = ? AND key_hash = ?",
                    (rs, index) -> Map.of("hash", rs.getString(1), "status", rs.getInt(2), "body", rs.getString(3)), endpoint, keyHash);
            if (!existing.isEmpty()) {
                Map<String, Object> prior = existing.get(0);
                if (!requestHash.equals(prior.get("hash"))) throw problem(409, "Idempotency-Key was already used for a different request");
                return new Response((Integer) prior.get("status"), (String) prior.get("body"), true);
            }
            String externalRef = required(fields, "externalRef", 120);
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            Map<String, Object> result = new LinkedHashMap<>();
            String id;
            if ("/customers".equals(endpoint)) {
                requireFields(fields, Set.of("externalRef", "name"));
                checkCapacity("api_flow_demo_customer");
                String name = required(fields, "name", 120);
                id = "DEMO-CUS-" + UUID.randomUUID();
                jdbc.update("INSERT INTO api_flow_demo_customer(id, external_ref, name, created_at, fixture) VALUES (?, ?, ?, ?, FALSE)",
                        id, externalRef, name, Timestamp.from(now));
                result.put("name", name);
            } else if ("/accounts".equals(endpoint)) {
                requireFields(fields, Set.of("externalRef", "customerId", "currency"));
                checkCapacity("api_flow_demo_account");
                String customerId = required(fields, "customerId", 64);
                String currency = required(fields, "currency", 3);
                if (!currency.matches("[A-Z]{3}")) throw problem(400, "currency must be a three-letter uppercase code");
                requireCustomer(customerId);
                id = "DEMO-ACC-" + UUID.randomUUID();
                jdbc.update("INSERT INTO api_flow_demo_account(id, external_ref, customer_id, currency, created_at, fixture) VALUES (?, ?, ?, ?, ?, FALSE)",
                        id, externalRef, customerId, currency, Timestamp.from(now));
                result.put("customerId", customerId);
                result.put("currency", currency);
            } else {
                requireFields(fields, Set.of("externalRef", "accountId", "customerId", "status"));
                checkCapacity("api_flow_demo_card");
                String customerId = required(fields, "customerId", 64);
                String accountId = required(fields, "accountId", 64);
                String status = status(required(fields, "status", 10));
                requireCustomer(customerId);
                Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM api_flow_demo_account WHERE id = ? AND customer_id = ?", Integer.class, accountId, customerId);
                if (count == null || count != 1) throw problem(422, "accountId must belong to customerId");
                id = "DEMO-CARD-" + UUID.randomUUID();
                jdbc.update("INSERT INTO api_flow_demo_card(id, external_ref, account_id, customer_id, status, created_at, fixture) VALUES (?, ?, ?, ?, ?, ?, FALSE)",
                        id, externalRef, accountId, customerId, status, Timestamp.from(now));
                result.put("accountId", accountId);
                result.put("customerId", customerId);
                result.put("status", status);
            }
            result.put("id", id);
            result.put("externalRef", externalRef);
            result.put("createdAt", now.toString());
            Response created = response(201, result);
            jdbc.update("INSERT INTO api_flow_demo_idempotency(endpoint, key_hash, request_hash, response_status, response_body, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                    endpoint, keyHash, requestHash, created.status, created.body, Timestamp.from(now));
            return created;
        });
    }

    /** Fictional QA-only status adjustment, scoped to the exact customer and card. */
    private synchronized Response adjustCard(String path, String key, JsonNode payload) {
        String[] parts = path.split("/");
        if (parts.length != 7) throw problem(404, "Demo card not found");
        long environmentId;
        try { environmentId = Long.parseLong(parts[2]); }
        catch (NumberFormatException invalid) { throw problem(400, "Invalid QA environment"); }
        if (environmentId < 1 || environmentId > 1_000_000) throw problem(400, "Invalid QA environment");
        String customerId = parts[4], cardId = parts[6];
        Map<String, String> fields = new TreeMap<>();
        payload.fields().forEachRemaining(field -> {
            if (!field.getValue().isTextual()) throw problem(400, "Card status must be text");
            fields.put(field.getKey(), field.getValue().textValue());
        });
        requireFields(fields, Set.of("status"));
        String selectedStatus = status(required(fields, "status", 10));
        String keyHash = hash(key);
        String requestHash = hash(path + ":" + selectedStatus);
        return transactions.execute(transaction -> {
            String endpoint = "/cards/adjust";
            List<Map<String, Object>> prior = jdbc.query("SELECT request_hash,response_status,response_body FROM api_flow_demo_idempotency WHERE endpoint=? AND key_hash=?",
                    (rs, n) -> Map.of("hash", rs.getString(1), "status", rs.getInt(2), "body", rs.getString(3)), endpoint, keyHash);
            if (!prior.isEmpty()) {
                if (!requestHash.equals(prior.get(0).get("hash"))) throw problem(409, "Idempotency-Key was already used for a different request");
                return new Response((Integer) prior.get(0).get("status"), (String) prior.get(0).get("body"), true);
            }
            int changed = jdbc.update("UPDATE api_flow_demo_card SET status=? WHERE id=? AND customer_id=?",
                    selectedStatus, cardId, customerId);
            if (changed != 1) throw problem(404, "Card does not belong to the selected demo customer");
            Map<String, Object> card = jdbc.query("SELECT * FROM api_flow_demo_card WHERE id=?", this::card, cardId).get(0);
            Map<String, Object> result = new LinkedHashMap<>(card);
            result.put("environmentId", environmentId);
            Response updated = response(200, result);
            jdbc.update("INSERT INTO api_flow_demo_idempotency(endpoint,key_hash,request_hash,response_status,response_body,created_at) VALUES (?,?,?,?,?,?)",
                    endpoint, keyHash, requestHash, updated.status, updated.body, Timestamp.from(Instant.now()));
            return updated;
        });
    }

    private Response listCards(Map<String, String> query) {
        if (!Set.of("status", "since", "limit", "cursor").containsAll(query.keySet())) throw problem(400, "Unsupported card query parameter");
        String selectedStatus = query.containsKey("status") ? status(query.get("status")) : null;
        Instant since;
        try {
            since = query.containsKey("since") ? Instant.parse(query.get("since")) : Instant.EPOCH;
        } catch (RuntimeException invalid) {
            throw problem(400, "since must be an ISO-8601 instant");
        }
        int limit = boundedInteger(query.getOrDefault("limit", "20"), 1, 100, "limit");
        int cursor = boundedInteger(query.getOrDefault("cursor", "0"), 0, 1_000_000, "cursor");
        List<Object> args = new ArrayList<>();
        String sql = "SELECT * FROM api_flow_demo_card WHERE created_at >= ?";
        args.add(Timestamp.from(since));
        if (selectedStatus != null) {
            sql += " AND status = ?";
            args.add(selectedStatus);
        }
        sql += " ORDER BY created_at, id LIMIT ? OFFSET ?";
        args.add(limit + 1);
        args.add(cursor);
        List<Map<String, Object>> rows = jdbc.query(sql, this::card, args.toArray());
        boolean more = rows.size() > limit;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", more ? rows.subList(0, limit) : rows);
        result.put("nextCursor", more ? String.valueOf(cursor + limit) : null);
        return response(200, result);
    }

    private Map<String, Object> card(ResultSet rs, int row) throws SQLException {
        return Map.of("id", rs.getString("id"), "externalRef", rs.getString("external_ref"),
                "accountId", rs.getString("account_id"), "customerId", rs.getString("customer_id"),
                "status", rs.getString("status"), "createdAt", rs.getTimestamp("created_at").toInstant().toString());
    }

    private void requireCustomer(String customerId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM api_flow_demo_customer WHERE id = ?", Integer.class, customerId);
        if (count == null || count != 1) throw problem(422, "customerId must refer to an existing demo customer");
    }

    private void checkCapacity(String table) {
        // table is selected only from compile-time constants above, never from HTTP input.
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE fixture = FALSE", Integer.class);
        if (count != null && count >= MAX_GENERATED_PER_ENTITY) throw problem(429, "The isolated demo supports at most 10000 generated records per entity");
    }

    private void seedFixtures() {
        transactions.executeWithoutResult(transaction -> {
            Instant fixtureTime = Instant.now().minus(6, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
            for (int i = 1; i <= 70; i++) {
                String suffix = String.format(Locale.ROOT, "%03d", i);
                String customerId = "DEMO-CUS-SEED-" + suffix;
                Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM api_flow_demo_customer WHERE id = ?", Integer.class, customerId);
                if (exists != null && exists > 0) continue;
                Timestamp created = Timestamp.from(fixtureTime.plus(i, ChronoUnit.HOURS));
                String accountId = "DEMO-ACC-SEED-" + suffix;
                jdbc.update("INSERT INTO api_flow_demo_customer(id, external_ref, name, created_at, fixture) VALUES (?, ?, ?, ?, TRUE)",
                        customerId, "DEMO-SEED-CUSTOMER-" + suffix, "Fictional Demo Customer " + suffix, created);
                jdbc.update("INSERT INTO api_flow_demo_account(id, external_ref, customer_id, currency, created_at, fixture) VALUES (?, ?, ?, ?, ?, TRUE)",
                        accountId, "DEMO-SEED-ACCOUNT-" + suffix, customerId, "USD", created);
                jdbc.update("INSERT INTO api_flow_demo_card(id, external_ref, account_id, customer_id, status, created_at, fixture) VALUES (?, ?, ?, ?, ?, ?, TRUE)",
                        "DEMO-CARD-SEED-" + suffix, "DEMO-SEED-CARD-" + suffix, accountId, customerId, i <= 60 ? "FAILED" : "ACTIVE", created);
            }
        });
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> values = new HashMap<>();
        if (raw == null || raw.isEmpty()) return values;
        for (String part : raw.split("&", -1)) {
            String[] pair = part.split("=", 2);
            try {
                String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                String value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                if (values.putIfAbsent(key, value) != null) throw problem(400, "Duplicate query parameters are not supported");
            } catch (IllegalArgumentException invalid) {
                throw problem(400, "Malformed query parameter");
            }
        }
        return values;
    }

    private static int boundedInteger(String value, int min, int max, String field) {
        try {
            if (!value.matches("[0-9]{1,7}")) throw new NumberFormatException();
            int number = Integer.parseInt(value);
            if (number < min || number > max) throw new NumberFormatException();
            return number;
        } catch (NumberFormatException invalid) {
            throw problem(400, field + " must be between " + min + " and " + max);
        }
    }

    private static String required(Map<String, String> fields, String name, int maxLength) {
        String value = fields.get(name);
        if (value == null || value.isBlank() || value.length() > maxLength || value.chars().anyMatch(Character::isISOControl)) {
            throw problem(400, name + " must contain 1 to " + maxLength + " printable characters");
        }
        return value;
    }

    private static void requireFields(Map<String, String> fields, Set<String> allowed) {
        if (!allowed.equals(fields.keySet())) throw problem(400, "Request fields must be " + String.join(", ", new java.util.TreeSet<>(allowed)));
    }

    private static String status(String value) {
        if (!Set.of("ACTIVE", "FAILED").contains(value)) throw problem(400, "status must be ACTIVE or FAILED");
        return value;
    }

    private Map<String, Object> openApi() {
        Map<String, Object> paths = new LinkedHashMap<>();
        for (String endpoint : List.of("customers", "accounts", "cards")) {
            List<String> fields = switch (endpoint) {
                case "customers" -> List.of("externalRef", "name");
                case "accounts" -> List.of("externalRef", "customerId", "currency");
                default -> List.of("externalRef", "accountId", "customerId", "status");
            };
            Map<String, Object> properties = new LinkedHashMap<>();
            fields.forEach(field -> properties.put(field, field.equals("status")
                    ? Map.of("type", "string", "enum", List.of("ACTIVE", "FAILED")) : Map.of("type", "string")));
            Map<String, Object> post = Map.of("operationId", "create" + Character.toUpperCase(endpoint.charAt(0)) + endpoint.substring(1),
                    "parameters", List.of(Map.of("name", "Idempotency-Key", "in", "header", "required", true, "schema", Map.of("type", "string"))),
                    "requestBody", Map.of("required", true, "content", Map.of("application/json", Map.of("schema", Map.of(
                            "type", "object", "required", fields, "additionalProperties", false, "properties", properties)))),
                    "responses", Map.of("201", Map.of("description", "Created fictional demo record; id is returned for chaining"),
                            "409", Map.of("description", "Idempotency collision or duplicate externalRef")));
            Map<String, Object> operations = new LinkedHashMap<>();
            operations.put("post", post);
            if (endpoint.equals("cards")) operations.put("get", Map.of("operationId", "listCards", "parameters", List.of(
                    Map.of("name", "status", "in", "query", "schema", Map.of("type", "string", "enum", List.of("ACTIVE", "FAILED"))),
                    Map.of("name", "since", "in", "query", "schema", Map.of("type", "string", "format", "date-time")),
                    Map.of("name", "limit", "in", "query", "schema", Map.of("type", "integer", "minimum", 1, "maximum", 100, "default", 20)),
                    Map.of("name", "cursor", "in", "query", "schema", Map.of("type", "string"))),
                    "responses", Map.of("200", Map.of("description", "{items: [...], nextCursor: string or null}; ordered by createdAt and id"))));
            paths.put("/" + endpoint, operations);
        }
        paths.put("/cards/{id}", Map.of("get", Map.of("operationId", "getCard", "parameters", List.of(
                Map.of("name", "id", "in", "path", "required", true, "schema", Map.of("type", "string"))),
                "responses", Map.of("200", Map.of("description", "Card with id, externalRef, accountId, customerId, status, createdAt")))));
        paths.put("/environments/{environmentId}/customers/{customerId}/cards/{cardId}", Map.of("put", Map.of(
                "operationId", "adjustCardStatusInFictionalQa",
                "description", "Update one fictional QA card after a governed, environment and customer bound flow review",
                "parameters", List.of(
                        Map.of("name", "environmentId", "in", "path", "required", true, "schema", Map.of("type", "integer")),
                        Map.of("name", "customerId", "in", "path", "required", true, "schema", Map.of("type", "string")),
                        Map.of("name", "cardId", "in", "path", "required", true, "schema", Map.of("type", "string")),
                        Map.of("name", "Idempotency-Key", "in", "header", "required", true, "schema", Map.of("type", "string"))),
                "requestBody", Map.of("required", true, "content", Map.of("application/json", Map.of("schema", Map.of(
                        "type", "object", "required", List.of("status"), "additionalProperties", false,
                        "properties", Map.of("status", Map.of("type", "string", "enum", List.of("ACTIVE", "FAILED"))))))),
                "responses", Map.of("200", Map.of("description", "Updated fictional card"),
                        "404", Map.of("description", "Card is outside the selected customer"),
                        "409", Map.of("description", "Idempotency key collision")))));
        return Map.of("openapi", "3.0.3", "info", Map.of("title", "Fictional Banking Demo API", "version", "1.0.0"),
                "servers", List.of(Map.of("url", baseUri().toString())), "paths", paths,
                "security", List.of(Map.of("bearerAuth", List.of())),
                "components", Map.of("securitySchemes", Map.of("bearerAuth", Map.of("type", "http", "scheme", "bearer"))));
    }

    private Response response(int status, Object body) {
        return new Response(status, serialize(body), false);
    }

    private String serialize(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Could not encode demo response");
        }
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void send(HttpExchange exchange, Response response) throws IOException {
        byte[] body = response.body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (response.replayed) exchange.getResponseHeaders().set("Idempotency-Replayed", "true");
        exchange.sendResponseHeaders(response.status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static DemoProblem problem(int status, String message) {
        return new DemoProblem(status, message);
    }

    private record Response(int status, String body, boolean replayed) { }

    private static final class DemoProblem extends RuntimeException {
        private final int status;
        private DemoProblem(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
