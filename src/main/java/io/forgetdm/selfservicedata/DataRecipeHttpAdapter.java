package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One POST per recorded JSON row. A non-2xx or lost response remains uncertain. */
@Service
public class DataRecipeHttpAdapter implements DataRecipeDeliveryAdapter {
    private record Target(URI uri, String tokenEnv) {}
    private final Map<String, Target> configured;
    private final HttpClient client;

    @org.springframework.beans.factory.annotation.Autowired
    public DataRecipeHttpAdapter(ObjectMapper json,
            @Value("${FORGETDM_RECIPE_HTTP_TARGETS_JSON:}") String targetsJson) {
        this(json, targetsJson, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    DataRecipeHttpAdapter(ObjectMapper json, String targetsJson, HttpClient client) {
        this.client = client;
        Map<String, Target> parsed = new HashMap<>();
        if (targetsJson != null && !targetsJson.isBlank()) {
            try {
                JsonNode targets = json.readTree(targetsJson);
                if (!targets.isArray() || targets.size() > 30) throw new IllegalArgumentException();
                for (JsonNode entry : targets) {
                    String id = entry.path("id").asText("");
                    String url = entry.path("url").asText("");
                    String tokenEnv = entry.path("tokenEnv").asText("");
                    if (!id.matches("[A-Za-z0-9_-]{1,64}") || !tokenEnv.isBlank()
                            && !tokenEnv.matches("[A-Z][A-Z0-9_]{1,100}")) throw new IllegalArgumentException();
                    URI uri = URI.create(url);
                    if (!safe(uri) || parsed.putIfAbsent(id, new Target(uri, tokenEnv)) != null)
                        throw new IllegalArgumentException();
                }
            } catch (Exception invalid) {
                // Misconfigured destinations stay unavailable; never expose the URL or secret in an API error.
                parsed.clear();
            }
        }
        this.configured = Map.copyOf(parsed);
    }

    @Override public String destination() { return "HTTP"; }
    @Override public boolean available() { return !configured.isEmpty(); }
    @Override public List<String> targets() { return configured.keySet().stream().sorted(Comparator.naturalOrder()).toList(); }

    @Override
    public DeliveryResult deliver(JsonNode receipt, String target, String runId) {
        Target configuredTarget = configured.get(target);
        if (configuredTarget == null) throw ApiException.bad("Choose an approved HTTP destination");
        JsonNode rows = receipt.path("data");
        if (!rows.isArray() || rows.isEmpty() || rows.size() > 1000)
            throw ApiException.bad("HTTP delivery requires 1 to 1,000 recorded rows");
        String bearer = configuredTarget.tokenEnv().isBlank() ? "" : System.getenv(configuredTarget.tokenEnv());
        if (!configuredTarget.tokenEnv().isBlank() && (bearer == null || bearer.isBlank() || bearer.contains("\r") || bearer.contains("\n")))
            throw ApiException.conflict("The configured HTTP credential is unavailable");
        List<Map<String, Object>> evidence = new ArrayList<>();
        int acknowledged = 0;
        for (int index = 0; index < rows.size(); index++) {
            try {
                HttpRequest.Builder request = HttpRequest.newBuilder(configuredTarget.uri())
                        .timeout(Duration.ofSeconds(12))
                        .header("Content-Type", "application/json")
                        .header("X-Scenara-Run-Id", runId)
                        .header("Idempotency-Key", runId + ":" + index)
                        .POST(HttpRequest.BodyPublishers.ofString(rows.get(index).toString(), StandardCharsets.UTF_8));
                if (bearer != null && !bearer.isBlank()) request.header("Authorization", "Bearer " + bearer);
                HttpResponse<Void> response = client.send(request.build(), HttpResponse.BodyHandlers.discarding());
                evidence.add(Map.of("index", index, "httpStatus", response.statusCode()));
                if (response.statusCode() < 200 || response.statusCode() >= 300)
                    return new DeliveryResult("UNCERTAIN", acknowledged, rows.size(), evidence,
                            "HTTP destination returned a non-success response. Check the destination by run ID before any retry.");
                acknowledged++;
            } catch (Exception uncertain) {
                if (uncertain instanceof InterruptedException) Thread.currentThread().interrupt();
                return new DeliveryResult("UNCERTAIN", acknowledged, rows.size(), evidence,
                        "HTTP response was not confirmed. Check the destination by run ID before any retry.");
            }
        }
        return new DeliveryResult("DELIVERED", acknowledged, rows.size(), evidence, "All HTTP responses were acknowledged.");
    }

    private static boolean safe(URI uri) {
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null) return false;
        String scheme = uri.getScheme();
        if ("https".equalsIgnoreCase(scheme)) return true;
        return "http".equalsIgnoreCase(scheme) && List.of("localhost", "127.0.0.1", "::1").contains(uri.getHost().toLowerCase());
    }
}
