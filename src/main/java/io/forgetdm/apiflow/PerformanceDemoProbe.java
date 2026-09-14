package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Fixed, read-only local smoke probe. Not a general-purpose load generator. */
final class PerformanceDemoProbe {
    static final int REQUESTS = 10;
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private PerformanceDemoProbe() {}

    static ObjectNode run(URI base, String token, ObjectMapper json) throws Exception {
        // Destination is supplied by the running fictional server, never by an agent or request.
        if (!"http".equals(base.getScheme()) || !"127.0.0.1".equals(base.getHost())
                || base.getPort() < 1 || !"/banking/v1".equals(base.getPath())
                || base.getQuery() != null || base.getFragment() != null || base.getUserInfo() != null)
            throw new IllegalArgumentException("Only the isolated bank fixture may be measured");
        {
            var request = HttpRequest.newBuilder(URI.create(base + "/cards?status=FAILED&limit=1"))
                    .timeout(Duration.ofSeconds(2)).header("Authorization", "Bearer " + token).GET().build();
            long started = System.nanoTime();
            var samples = json.createArrayNode();
            var latencies = new ArrayList<Double>();
            int errors = 0;
            for (int i = 0; i < REQUESTS; i++) {
                if (System.nanoTime() - started > Duration.ofSeconds(8).toNanos()) break;
                long begin = System.nanoTime(); int status = 0; boolean valid = false;
                try {
                    var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                    status = response.statusCode();
                    var body = json.readTree(response.body());
                    valid = status == 200 && body.path("items").isArray() && body.path("items").size() == 1
                            && "FAILED".equals(body.path("items").get(0).path("status").asText());
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw interrupted; }
                catch (Exception unavailable) { /* Count a failed sample; never retry it automatically. */ }
                double ms = Math.round((System.nanoTime() - begin) / 1_000.0) / 1000.0;
                latencies.add(ms);
                samples.addObject().put("sample", i + 1).put("status", status).put("durationMs", ms).put("contractPassed", valid);
                if (!valid) errors++;
                if (!valid || ms >= 1500) break; // Hard abort independent of any model verdict.
                if (i + 1 < REQUESTS) Thread.sleep(200); // At most 5 requests/second, one active request.
            }
            var sorted = latencies.stream().sorted().toList();
            double p95 = percentile(sorted, .95), p50 = percentile(sorted, .50);
            boolean passed = samples.size() == REQUESTS && errors == 0 && p95 < 1000;
            ObjectNode result = json.createObjectNode().put("profile", "FIXTURE_SMOKE").put("fixtureOnly", true)
                    .put("requestedSamples", REQUESTS).put("completedSamples", samples.size()).put("errors", errors)
                    .put("virtualUsers", 1).put("p50Ms", p50).put("p95Ms", p95)
                    .put("maxMs", sorted.isEmpty() ? 0 : sorted.get(sorted.size() - 1))
                    .put("wallTimeMs", (System.nanoTime() - started) / 1_000_000)
                    .put("thresholdP95Ms", 1000).put("passed", passed).put("aborted", samples.size() < REQUESTS)
                    .put("scope", "Local fictional bank GET cards; cold first request included; not production capacity certification");
            result.set("samples", samples);
            return result;
        }
    }
    private static double percentile(List<Double> sorted, double rank) {
        return sorted.isEmpty() ? 0 : sorted.get(Math.max(0, (int)Math.ceil(sorted.size() * rank) - 1));
    }
}
