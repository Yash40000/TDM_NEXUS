package io.forgetdm.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thin client for any OpenAI-compatible Chat Completions endpoint, with tool (function) calling.
 * Returns the raw assistant `message` node so the orchestrator can inspect tool_calls and content.
 */
@Component
public class LlmClient {

    private static final Set<String> GROQ_UNSUPPORTED_STRICT_SCHEMA_KEYWORDS =
            Set.of("maxLength", "maxItems");
    private static final int MAX_HOSTED_STRUCTURED_RESPONSE_BYTES = 1_000_000;

    public record ModelRuntime(String model, String configuredModel, boolean reachable,
                               boolean autoSelected, List<String> availableModels, String detail) {}

    /** Sanitized provider evidence. It never contains prompts, response bodies, endpoints, or credentials. */
    public record CompletionUsage(Long inputTokens, Long outputTokens,
                                  Long reasoningTokens, Long totalTokens) {}

    public record CompletionDiagnostic(String category, Integer httpStatus, String providerCode,
                                       String finishReason, String requestId, CompletionUsage usage) {
        public CompletionDiagnostic withCategory(String value) {
            return new CompletionDiagnostic(value, httpStatus, providerCode, finishReason, requestId, usage);
        }
    }

    public record StructuredCompletion(String content, CompletionDiagnostic diagnostic) {}

    private record BoundedHttpResponse(int statusCode, HttpHeaders headers, String body) {}

    public static final class StructuredCompletionException extends RuntimeException {
        private final CompletionDiagnostic diagnostic;

        private StructuredCompletionException(CompletionDiagnostic diagnostic) {
            super("Hosted structured completion failed: " + diagnostic.category());
            this.diagnostic = diagnostic;
        }

        public CompletionDiagnostic diagnostic() { return diagnostic; }
    }

    private record CachedRuntime(ModelRuntime runtime, Instant expiresAt) {}

    private final AiProperties props;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final Map<String, CachedRuntime> modelCache = new ConcurrentHashMap<>();

    public LlmClient(AiProperties props) { this.props = props; }

    /**
     * @param provider resolved provider (base URL, key, model) to call
     * @param messages OpenAI-format messages (each an object with at least role; content/tool_calls/tool_call_id as needed)
     * @param tools    OpenAI-format tool specs (array of {type:function, function:{...}}); may be null/empty
     * @return the assistant message node (choices[0].message)
     */
    public JsonNode chat(AiProperties.Provider provider, String modelOverride, List<Object> messages, List<Object> tools) {
        return chat(provider, modelOverride, messages, tools, false);
    }

    /** @param jsonMode when true, ask the provider to return a JSON object (response_format) — used for planning. */
    public JsonNode chat(AiProperties.Provider provider, String modelOverride, List<Object> messages, List<Object> tools, boolean jsonMode) {
        return chat(provider, modelOverride, messages, tools, jsonMode, null);
    }

    /** Schema-constrained completion for local/private runtimes that support OpenAI JSON Schema output. */
    public JsonNode chat(AiProperties.Provider provider, String modelOverride, List<Object> messages,
                         List<Object> tools, JsonNode responseSchema) {
        return chat(provider, modelOverride, messages, tools, false, responseSchema);
    }

    /**
     * Groq GPT-OSS structured completion used only by the explicitly admitted hosted Requirement Studio path.
     * Generic chat and local/private providers deliberately continue through {@link #chat} unchanged.
     */
    public StructuredCompletion groqStructuredCompletion(AiProperties.Provider provider, String modelOverride,
                                                          List<Object> messages, JsonNode responseSchema) {
        if (provider == null || !provider.configured() || provider.isLocal()) {
            throw structuredFailure("PROVIDER_NOT_CONFIGURED", null, null, null, null, null);
        }

        ObjectNode body = json.createObjectNode();
        body.put("model", resolveModel(provider, modelOverride));
        body.put("temperature", props.getTemperature());
        int configuredLimit = props.getRequirements().getHostedStructuredMaxOutputTokens();
        body.put("max_completion_tokens", Math.max(1024, Math.min(8192, configuredLimit)));
        body.put("reasoning_effort", "low");
        body.put("include_reasoning", false);
        body.put("stream", false);
        body.set("messages", json.valueToTree(messages));
        ObjectNode responseFormat = body.putObject("response_format");
        responseFormat.put("type", "json_schema");
        ObjectNode schema = responseFormat.putObject("json_schema");
        schema.put("name", "forge_test_data_intent");
        schema.put("strict", true);
        schema.set("schema", groqCompatibleSchema(responseSchema));

        String payload;
        try {
            payload = json.writeValueAsString(body);
        } catch (Exception exception) {
            throw structuredFailure("REQUEST_BUILD_FAILED", null, null, null, null, null);
        }

        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create(trimSlash(provider.getBaseUrl()) + "/chat/completions"))
                .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        if (provider.getApiKey() != null && !provider.getApiKey().isBlank()) {
            request.header("Authorization", "Bearer " + provider.getApiKey());
        }

        BoundedHttpResponse response = sendGroqStructured(request.build());
        String headerRequestId = sanitizedToken(response.headers().firstValue("x-request-id").orElse(null), 160);
        String responseBody = response.body();
        if (response.statusCode() / 100 != 2) {
            JsonNode error = parseProviderJson(responseBody);
            String requestId = firstNonBlank(headerRequestId,
                    sanitizedToken(error.path("id").asText(null), 160));
            String providerCode = firstNonBlank(
                    sanitizedToken(error.path("error").path("code").asText(null), 80),
                    sanitizedToken(error.path("error").path("type").asText(null), 80));
            throw structuredFailure(httpCategory(response.statusCode()), response.statusCode(), providerCode,
                    null, requestId, usage(error));
        }

        JsonNode root;
        try {
            root = json.readTree(responseBody);
        } catch (Exception exception) {
            throw structuredFailure("PROVIDER_INVALID_RESPONSE", response.statusCode(), null,
                    null, headerRequestId, null);
        }
        String requestId = firstNonBlank(headerRequestId,
                sanitizedToken(root.path("id").asText(null), 160));
        JsonNode choice = root.path("choices").path(0);
        JsonNode message = choice.path("message");
        String finishReason = sanitizedToken(choice.path("finish_reason").asText(null), 40);
        CompletionUsage usage = usage(root);
        if (choice.isMissingNode() || message.isMissingNode()) {
            throw structuredFailure("PROVIDER_INVALID_RESPONSE", response.statusCode(), null,
                    finishReason, requestId, usage);
        }
        if ("length".equalsIgnoreCase(finishReason) || "max_tokens".equalsIgnoreCase(finishReason)) {
            throw structuredFailure("TRUNCATED", response.statusCode(), null,
                    finishReason, requestId, usage);
        }
        String refusal = message.path("refusal").asText("").trim();
        if (!refusal.isBlank() || "content_filter".equalsIgnoreCase(finishReason)) {
            throw structuredFailure("REFUSAL", response.statusCode(), null,
                    finishReason, requestId, usage);
        }
        String content = message.path("content").asText("");
        if (content.isBlank()) {
            throw structuredFailure("EMPTY_CONTENT", response.statusCode(), null,
                    finishReason, requestId, usage);
        }
        return new StructuredCompletion(content, new CompletionDiagnostic("COMPLETED", response.statusCode(),
                null, finishReason, requestId, usage));
    }

    private JsonNode chat(AiProperties.Provider provider, String modelOverride, List<Object> messages,
                          List<Object> tools, boolean jsonMode, JsonNode responseSchema) {
        if (provider == null || !provider.configured())
            throw ApiException.bad("Selected AI provider is not configured (set its API key / base URL / model).");

        ObjectNode body = json.createObjectNode();
        body.put("model", resolveModel(provider, modelOverride));
        body.put("temperature", props.getTemperature());
        int outputLimit = provider.isLocal()
                ? Math.min(props.getMaxOutputTokens(), props.getLocalMaxOutputTokens())
                : props.getMaxOutputTokens();
        body.put("max_tokens", Math.max(128, outputLimit));
        body.set("messages", json.valueToTree(messages));
        if (tools != null && !tools.isEmpty()) {
            body.set("tools", json.valueToTree(tools));
            body.put("tool_choice", "auto");
        }
        if (responseSchema != null && !responseSchema.isNull()) {
            ObjectNode rf = json.createObjectNode();
            rf.put("type", "json_schema");
            ObjectNode schema = rf.putObject("json_schema");
            schema.put("name", "forge_test_data_intent");
            schema.put("strict", true);
            schema.set("schema", responseSchema);
            body.set("response_format", rf);
        } else if (jsonMode) {
            ObjectNode rf = json.createObjectNode(); rf.put("type", "json_object");
            body.set("response_format", rf);
        }

        String url = trimSlash(provider.getBaseUrl()) + "/chat/completions";
        String payload;
        try { payload = json.writeValueAsString(body); }
        catch (Exception e) { throw ApiException.bad("AI request build failed: " + e.getMessage()); }

        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(provider.isLocal()
                        ? Math.max(5, Math.min(props.getTimeoutSeconds(), props.getLocalTimeoutSeconds()))
                        : props.getTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        // Local endpoints (Ollama/vLLM without auth) send no key — only add the header when one is set.
        if (provider.getApiKey() != null && !provider.getApiKey().isBlank())
            rb.header("Authorization", "Bearer " + provider.getApiKey());
        HttpRequest req = rb.build();

        HttpResponse<String> resp;
        try { resp = http.send(req, HttpResponse.BodyHandlers.ofString()); }
        catch (Exception e) { throw ApiException.bad("AI provider call failed: " + e.getMessage()); }

        if (resp.statusCode() / 100 != 2)
            throw ApiException.bad("AI provider returned " + resp.statusCode() + ": " + snippet(resp.body()));

        try {
            JsonNode root = json.readTree(resp.body());
            JsonNode msg = root.path("choices").path(0).path("message");
            if (msg.isMissingNode())
                throw ApiException.bad("AI provider response had no message: " + snippet(resp.body()));
            return msg;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.bad("AI response parse failed: " + e.getMessage());
        }
    }

    /**
     * Resolve an installed model for a private OpenAI-compatible runtime. An explicit request model
     * always wins; otherwise a missing configured model falls back to an installed local model.
     */
    public String resolveModel(AiProperties.Provider provider, String modelOverride) {
        if (modelOverride != null && !modelOverride.isBlank()) return modelOverride.trim();
        ModelRuntime runtime = runtime(provider);
        return runtime.model() == null || runtime.model().isBlank() ? provider.getModel() : runtime.model();
    }

    /** Lightweight model inventory for private-runtime health screens. Results are cached briefly. */
    public ModelRuntime runtime(AiProperties.Provider provider) {
        String configured = provider == null ? null : provider.getModel();
        if (provider == null || !provider.isLocal())
            return new ModelRuntime(configured, configured, true, false,
                    configured == null ? List.of() : List.of(configured), "Configured remote model");

        String key = trimSlash(provider.getBaseUrl());
        CachedRuntime cached = modelCache.get(key);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) return cached.runtime();

        ModelRuntime resolved;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(key + "/models"))
                    .timeout(Duration.ofSeconds(4)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                resolved = new ModelRuntime(configured, configured, false, false, List.of(),
                        "Private runtime returned HTTP " + response.statusCode());
            } else {
                JsonNode root = json.readTree(response.body());
                List<String> models = new ArrayList<>();
                JsonNode data = root.path("data");
                if (data.isArray()) for (JsonNode item : data) {
                    String id = item.path("id").asText("").trim();
                    if (!id.isBlank()) models.add(id);
                }
                String selected = models.stream().filter(name -> name.equalsIgnoreCase(configured)).findFirst()
                        .orElse(models.isEmpty() ? configured : models.get(0));
                boolean auto = selected != null && configured != null && !selected.equalsIgnoreCase(configured);
                resolved = new ModelRuntime(selected, configured, true, auto, List.copyOf(models),
                        models.isEmpty() ? "Runtime is reachable; no models were reported" :
                                auto ? "Configured model is unavailable; selected an installed private model" :
                                        "Configured private model is installed");
            }
        } catch (Exception e) {
            resolved = new ModelRuntime(configured, configured, false, false, List.of(),
                    "Private runtime is not reachable: " + e.getClass().getSimpleName());
        }
        modelCache.put(key, new CachedRuntime(resolved, Instant.now().plusSeconds(15)));
        return resolved;
    }

    private static String trimSlash(String s) { return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s; }
    private static String snippet(String s) { return s == null ? "" : (s.length() > 400 ? s.substring(0, 400) + "…" : s); }

    private JsonNode groqCompatibleSchema(JsonNode schema) {
        JsonNode copy = schema == null || schema.isNull() ? json.createObjectNode() : schema.deepCopy();
        stripUnsupportedGroqKeywords(copy);
        return copy;
    }

    private static void stripUnsupportedGroqKeywords(JsonNode node) {
        if (node == null) return;
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            GROQ_UNSUPPORTED_STRICT_SCHEMA_KEYWORDS.forEach(object::remove);
            List<JsonNode> children = new ArrayList<>();
            object.elements().forEachRemaining(children::add);
            children.forEach(LlmClient::stripUnsupportedGroqKeywords);
        } else if (node.isArray()) {
            node.elements().forEachRemaining(LlmClient::stripUnsupportedGroqKeywords);
        }
    }

    private JsonNode parseProviderJson(String body) {
        if (body == null || body.isBlank()) return json.createObjectNode();
        try { return json.readTree(body); }
        catch (Exception ignored) { return json.createObjectNode(); }
    }

    /**
     * The hosted Requirement Studio may make two sequential specialist calls under one explicit
     * consent. Groq's free tier can ask the second call to wait for its minute token window. Honor
     * one bounded Retry-After response for the exact same request; never switch provider/model or
     * silently reuse consent in a later user action.
     */
    private BoundedHttpResponse sendGroqStructured(HttpRequest request) {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (java.net.http.HttpTimeoutException exception) {
                throw structuredFailure("PROVIDER_TIMEOUT", null, null, null, null, null);
            } catch (Exception exception) {
                throw structuredFailure("PROVIDER_NETWORK_ERROR", null, null, null, null, null);
            }

            String requestId = sanitizedToken(
                    response.headers().firstValue("x-request-id").orElse(null), 160);
            String responseBody;
            try (InputStream input = response.body()) {
                byte[] bytes = input.readNBytes(MAX_HOSTED_STRUCTURED_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_HOSTED_STRUCTURED_RESPONSE_BYTES) {
                    throw structuredFailure("PROVIDER_RESPONSE_TOO_LARGE", response.statusCode(), null,
                            null, requestId, null);
                }
                responseBody = new String(bytes, StandardCharsets.UTF_8);
            } catch (StructuredCompletionException exception) {
                throw exception;
            } catch (Exception exception) {
                throw structuredFailure("PROVIDER_NETWORK_ERROR", response.statusCode(), null,
                        null, requestId, null);
            }

            Long delayMillis = attempt == 0 && response.statusCode() == 429
                    ? boundedRetryAfterMillis(response.headers()) : null;
            if (delayMillis != null) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw structuredFailure("PROVIDER_RETRY_INTERRUPTED", response.statusCode(), null,
                            null, requestId, null);
                }
                continue;
            }
            return new BoundedHttpResponse(response.statusCode(), response.headers(), responseBody);
        }
        throw structuredFailure("PROVIDER_RATE_LIMITED", 429, null, null, null, null);
    }

    private static Long boundedRetryAfterMillis(HttpHeaders headers) {
        String raw = headers == null ? null : headers.firstValue("retry-after").orElse(null);
        if (raw == null || raw.isBlank()) return null;
        try {
            double seconds = Double.parseDouble(raw.trim());
            if (!Double.isFinite(seconds) || seconds < 0 || seconds > 60) return null;
            return (long) Math.ceil(seconds * 1000d);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static CompletionUsage usage(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) return null;
        JsonNode usage = root.path("usage");
        if (!usage.isObject()) return null;
        Long input = positiveOrZero(usage.path("prompt_tokens"));
        Long output = positiveOrZero(usage.path("completion_tokens"));
        Long reasoning = positiveOrZero(usage.path("completion_tokens_details").path("reasoning_tokens"));
        if (reasoning == null) reasoning = positiveOrZero(usage.path("reasoning_tokens"));
        Long total = positiveOrZero(usage.path("total_tokens"));
        return input == null && output == null && reasoning == null && total == null
                ? null : new CompletionUsage(input, output, reasoning, total);
    }

    private static Long positiveOrZero(JsonNode value) {
        return value != null && value.canConvertToLong() && value.asLong() >= 0 ? value.asLong() : null;
    }

    private static StructuredCompletionException structuredFailure(
            String category, Integer httpStatus, String providerCode, String finishReason,
            String requestId, CompletionUsage usage) {
        return new StructuredCompletionException(new CompletionDiagnostic(category, httpStatus,
                sanitizedToken(providerCode, 80), sanitizedToken(finishReason, 40),
                sanitizedToken(requestId, 160), usage));
    }

    private static String httpCategory(int status) {
        if (status == 400 || status == 404 || status == 409 || status == 422)
            return "PROVIDER_REQUEST_REJECTED";
        if (status == 401 || status == 403) return "PROVIDER_AUTHORIZATION_FAILED";
        if (status == 408) return "PROVIDER_TIMEOUT";
        if (status == 429) return "PROVIDER_RATE_LIMITED";
        if (status >= 500) return "PROVIDER_UNAVAILABLE";
        return "PROVIDER_HTTP_ERROR";
    }

    private static String sanitizedToken(String value, int maxLength) {
        if (value == null) return null;
        String normalized = value.trim();
        if (normalized.isBlank() || normalized.length() > maxLength
                || !normalized.matches("[A-Za-z0-9_.:-]+")) return null;
        return normalized;
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    /** Convenience: an empty tools array node (rarely needed; chat() accepts a List). */
    public ArrayNode emptyTools() { return json.createArrayNode(); }
}
