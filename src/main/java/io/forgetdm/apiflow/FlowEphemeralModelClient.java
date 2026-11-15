package io.forgetdm.apiflow;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.common.ApiException;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/** Fixed hosted providers with per-launch authentication; no environment-key or local-model fallback. */
@Component
public class FlowEphemeralModelClient {
    static final int MAX_BYTES = 256 * 1024;
    private static final Map<String, String> ENDPOINTS = Map.of(
            "openai", "https://api.openai.com/v1/chat/completions",
            "groq", "https://api.groq.com/openai/v1/chat/completions");
    private static final ThreadPoolExecutor CALLS = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "flow-session-model"); thread.setDaemon(true); return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final AiAssistantService guard;
    private final ObjectMapper json;
    private final Sender sender;
    private final boolean defaultSender;

    record Reply(int status, byte[] body) {}
    @FunctionalInterface interface Sender { Reply send(URI uri, String key, byte[] body) throws Exception; }

    @Autowired public FlowEphemeralModelClient(AiAssistantService guard) { this(guard, null); }
    FlowEphemeralModelClient(AiAssistantService guard, Sender sender) {
        this.guard = guard;
        this.sender = sender == null ? this::send : sender;
        this.defaultSender = sender == null;
        json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64).maxStringLength(MAX_BYTES).maxNumberLength(128).build());
        json.getFactory().setStreamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(64).build());
    }

    public static void validateSelection(String provider, String model) {
        if (!ENDPOINTS.containsKey(provider == null ? "" : provider))
            throw ApiException.bad("Choose OpenAI or Groq for a session-key agent");
        if (model == null || !model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,159}"))
            throw ApiException.bad("Enter a valid model ID supported by the selected provider's chat tool API");
    }

    public static Map<String, Object> providerViews() {
        return Map.of("keyPolicy", "LAUNCH_ONLY", "providers", List.of(
                Map.of("id", "openai", "label", "OpenAI", "models", List.of("gpt-4.1-mini", "gpt-4.1"),
                        "endpoint", ENDPOINTS.get("openai"), "available", true),
                Map.of("id", "groq", "label", "Groq", "models", List.of("openai/gpt-oss-20b", "llama-3.3-70b-versatile"),
                        "endpoint", ENDPOINTS.get("groq"), "available", true)));
    }

    public void assertSafeContent(String value) { guard.assertHostedRequirementContentSafe("", value); }

    /** Returns only the assistant message; reasoning and provider diagnostics are never recorded. */
    public ObjectNode complete(String provider, String model, ArrayNode messages, ArrayNode tools,
                               FlowSessionCredentials keys, String nodeKey) {
        return complete(provider, model, messages, tools, keys, nodeKey, null);
    }

    /** The orchestrator may require a declared read-only lookup; never accept a model-invented tool name. */
    public ObjectNode complete(String provider, String model, ArrayNode messages, ArrayNode tools,
                               FlowSessionCredentials keys, String nodeKey, String requiredTool) {
        return completeRequest(provider,model,messages,tools,keys,nodeKey,requiredTool,null,2048,45);
    }

    /**
     * Flow design assistant: one tool-free JSON-object answer with a larger output budget and deadline,
     * because a whole workflow design is longer than an agent turn. Same key, safety and response checks.
     */
    public ObjectNode completeDesign(String provider, String model, ArrayNode messages, FlowSessionCredentials keys, String nodeKey) {
        return completeRequest(provider, model, messages, null, keys, nodeKey, null, null, 8192, 120);
    }

    public static boolean supportsStrictOutput(String provider,String model) {
        return "groq".equals(provider) && model!=null && java.util.Set.of("openai/gpt-oss-20b","openai/gpt-oss-120b").contains(model);
    }

    /** Tool-free typed agents only. Never combine structured outputs with tool calling. */
    public ObjectNode completeStructured(String provider,String model,ArrayNode messages,
            FlowSessionCredentials keys,String nodeKey,com.fasterxml.jackson.databind.JsonNode fields) {
        if(!supportsStrictOutput(provider,model)) throw ApiException.bad("This provider/model does not support the configured strict output contract");
        if(fields==null || !fields.isObject() || fields.isEmpty() || fields.size()>20)
            throw ApiException.bad("Structured agent output requires 1 to 20 scalar fields");
        ObjectNode schema=json.createObjectNode().put("type","object").put("additionalProperties",false);
        ObjectNode properties=schema.putObject("properties"); ArrayNode required=schema.putArray("required");
        fields.fields().forEachRemaining(entry->{
            if(!entry.getKey().matches("[A-Za-z][A-Za-z0-9_]{0,63}") || !entry.getValue().isTextual()
                    || !java.util.Set.of("string","number","boolean").contains(entry.getValue().asText()))
                throw ApiException.bad("Structured agent output supports named string, number and boolean fields only");
            properties.putObject(entry.getKey()).put("type",entry.getValue().asText()); required.add(entry.getKey());
        });
        return completeRequest(provider,model,messages,null,keys,nodeKey,null,schema,2048,45);
    }

    private ObjectNode completeRequest(String provider,String model,ArrayNode messages,ArrayNode tools,
            FlowSessionCredentials keys,String nodeKey,String requiredTool,ObjectNode outputSchema,int maxTokens,int timeoutSeconds) {
        validateSelection(provider, model);
        if (messages == null || messages.isEmpty() || messages.size() > 70 || tools != null && tools.size() > 6)
            throw ApiException.bad("Agent message or tool budget exceeded");
        ObjectNode request = json.createObjectNode().put("model", model).put("max_completion_tokens", maxTokens);
        request.set("messages", messages);
        if ("openai".equals(provider)) request.put("store", false);
        if (tools != null && !tools.isEmpty()) {
            request.set("tools", tools); request.put("tool_choice", "auto"); request.put("parallel_tool_calls", false);
            if (requiredTool != null) {
                boolean declared=false;
                for (JsonNode tool : tools) if (tool.path("function").path("name").asText().equals(requiredTool)) declared=true;
                if (!declared) throw ApiException.bad("Required discovery tool is not declared");
                request.putObject("tool_choice").put("type","function").putObject("function").put("name",requiredTool);
            }
        } else {
            if (requiredTool != null) throw ApiException.bad("Required discovery tool is not declared");
            // Tool-free agents still have a typed final-answer contract. In particular,
            // Groq Llama supports JSON object mode, not strict JSON-schema mode.
            if(outputSchema==null) request.putObject("response_format").put("type", "json_object");
            else {
                ObjectNode format=request.putObject("response_format").put("type","json_schema");
                format.putObject("json_schema").put("name","forge_agent_result").put("strict",true).set("schema",outputSchema);
            }
        }
        try {
            byte[] body = json.writeValueAsBytes(request);
            if (body.length > 128 * 1024) throw ApiException.bad("Agent conversation exceeds its request budget");
            String content = new String(body, StandardCharsets.UTF_8);
            keys.assertNoSecrets(content);
            // Scan application/model content, not opaque provider-generated tool-call IDs.
            for (JsonNode message : messages) {
                if (message.hasNonNull("content")) assertSafeContent(message.path("content").asText());
                for (JsonNode call : message.path("tool_calls"))
                    assertSafeContent(call.path("function").path("arguments").asText());
            }
            if (tools != null) assertSafeContent(tools.toString());
            Reply reply;
            try { reply = defaultSender ? send(URI.create(ENDPOINTS.get(provider)), keys.require(nodeKey), body, timeoutSeconds)
                    : sender.send(URI.create(ENDPOINTS.get(provider)), keys.require(nodeKey), body); }
            catch (ApiException safe) { throw safe; }
            catch (Exception ignored) { throw ApiException.bad("Hosted model request failed; no automatic retry was attempted"); }
            if (reply.status != 200) throw statusFailure(reply);
            if (reply.body == null || reply.body.length == 0 || reply.body.length > MAX_BYTES)
                throw ApiException.bad("Hosted model response exceeded its size budget or was empty");
            keys.assertNoSecrets(new String(reply.body, StandardCharsets.UTF_8));
            JsonNode response;
            try { response = json.readTree(reply.body); }
            catch (Exception ignored) { throw ApiException.bad("Hosted model returned invalid JSON"); }
            JsonNode choice = response.path("choices").path(0);
            if (!java.util.Set.of("stop", "tool_calls").contains(choice.path("finish_reason").asText()))
                throw ApiException.bad("Hosted model did not finish within the response contract; review the model and output budget");
            JsonNode message = choice.path("message");
            if (!message.isObject() || !"assistant".equals(message.path("role").asText()))
                throw ApiException.bad("Hosted model returned an invalid assistant message");
            ObjectNode result = json.createObjectNode().put("role", "assistant");
            if (!message.path("content").isNull() && !message.path("content").isMissingNode()) {
                if (!message.path("content").isTextual()) throw ApiException.bad("Hosted model content must be text");
                result.set("content", message.get("content"));
            }
            if (message.has("tool_calls")) {
                if (!message.path("tool_calls").isArray() || message.path("tool_calls").size() > 1)
                    throw ApiException.bad("Agent accepts at most one tool call per model turn");
                result.set("tool_calls", message.get("tool_calls"));
            }
            if (!result.has("content") && !result.has("tool_calls")) throw ApiException.bad("Hosted model returned no result");
            return result;
        } catch (ApiException safe) { throw safe; }
        catch (Exception ignored) { throw ApiException.bad("Hosted model response could not be processed safely"); }
    }

    private ApiException statusFailure(Reply reply) {
        String code = "";
        // Provider message/failed_generation can reflect keys or user data. Only
        // recognize fixed error codes; never echo arbitrary provider strings.
        try {
            if (reply.body != null && reply.body.length <= 8192)
                code = json.readTree(reply.body).path("error").path("code").asText("");
        } catch (Exception ignored) { }
        String detail = switch (code) {
            case "model_not_found", "model_decommissioned" -> "The selected model is unavailable or inaccessible to this provider key; select a model available in your provider account";
            case "tool_use_failed" -> "The model produced an invalid tool call. Check the attached tools and prompt; no unvalidated tool was executed";
            case "json_validate_failed" -> "The model could not produce the required JSON response; review its output fields and instructions";
            case "context_length_exceeded" -> "The model context limit was exceeded; reduce the input or conversation memory";
            case "model_permission_blocked", "model_not_allowed" -> "This model is blocked by your provider organization's model permissions";
            default -> "";
        };
        if (!detail.isEmpty()) return ApiException.bad(detail + " (provider HTTP " + reply.status + ", " + code + ")");
        return ApiException.bad((switch (reply.status) {
            case 401, 403 -> "Hosted provider rejected the session API key or model access; enter a permitted key";
            case 429 -> "Hosted provider rate or quota limit reached; check your provider account before retrying";
            case 400, 404, 422 -> "Hosted provider rejected the selected model or tool contract; choose a compatible chat/tool model";
            default -> "Hosted provider request failed; no automatic retry was attempted";
        }) + " (provider HTTP " + reply.status + ")");
    }

    private Reply send(URI uri, String key, byte[] body) { return send(uri, key, body, 45); }

    private Reply send(URI uri, String key, byte[] body, int timeoutSeconds) {
        HttpPost request = new HttpPost(uri);
        Future<Reply> future;
        try { future = CALLS.submit(() -> sendNow(uri, key, body, request, timeoutSeconds <= 45 ? 30 : timeoutSeconds - 5)); }
        catch (RejectedExecutionException ignored) { throw ApiException.bad("Hosted model capacity is busy; try again later"); }
        try { return future.get(timeoutSeconds, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) {
            request.cancel(); future.cancel(true); Thread.currentThread().interrupt();
            throw ApiException.bad("Hosted model request was interrupted");
        } catch (TimeoutException timeout) {
            request.cancel(); future.cancel(true); throw ApiException.bad("Hosted model request exceeded its " + timeoutSeconds + " second deadline");
        } catch (ExecutionException failure) {
            request.cancel();
            if (failure.getCause() instanceof ApiException safe) throw safe;
            throw ApiException.bad("Hosted model connection failed; no automatic retry was attempted");
        }
    }

    private Reply sendNow(URI uri, String key, byte[] body, HttpPost request, int responseSeconds) throws Exception {
        InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
        if (addresses.length == 0 || addresses.length > 32) throw ApiException.bad("Hosted model DNS resolution failed");
        for (InetAddress address : addresses) if (!FlowConnectionCatalog.allowedAddress(address, false))
            throw ApiException.bad("Hosted model DNS resolved to a prohibited address");
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(FlowHttpTransport.pinnedResolver(uri.getHost(), addresses))
                .setConnectionFactory(ManagedHttpClientConnectionFactory.builder().http1Config(Http1Config.custom()
                        .setMaxHeaderCount(64).setMaxLineLength(8192).build()).build())
                .setMaxConnTotal(1).setMaxConnPerRoute(1).build();
        var config = RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofSeconds(5))
                .setConnectTimeout(Timeout.ofSeconds(5)).setResponseTimeout(Timeout.ofSeconds(responseSeconds))
                .setRedirectsEnabled(false).build();
        try (var client = HttpClients.custom().setConnectionManager(manager).setDefaultRequestConfig(config)
                .disableRedirectHandling().disableAutomaticRetries().disableCookieManagement().disableAuthCaching()
                .disableContentCompression().build()) {
            request.setHeader("Authorization", "Bearer " + key);
            request.setHeader("Accept", "application/json"); request.setHeader("Accept-Encoding", "identity");
            request.setEntity(new ByteArrayEntity(body, ContentType.APPLICATION_JSON));
            if (request.isCancelled() || Thread.currentThread().isInterrupted()) throw ApiException.bad("Hosted model request cancelled");
            return client.execute(request, response -> {
                if (response.getCode() != 200) {
                    // Bounded transient parsing only; statusFailure exposes fixed codes,
                    // never error messages, generated content, keys or raw bodies.
                    byte[] error = new byte[0];
                    if (response.getEntity() != null) {
                        try (var input = response.getEntity().getContent()) {
                            error = input.readNBytes(8193);
                            if (error.length > 8192) error = new byte[0];
                        } catch (java.io.IOException ignored) { }
                    }
                    request.cancel(); return new Reply(response.getCode(), error);
                }
                try {
                    var encoding = response.getFirstHeader("Content-Encoding");
                    if (encoding != null && !"identity".equalsIgnoreCase(encoding.getValue()))
                        throw ApiException.bad("Hosted model response encoding is unsupported");
                    var type = response.getFirstHeader("Content-Type");
                    if (type == null || !type.getValue().toLowerCase(java.util.Locale.ROOT).startsWith("application/json"))
                        throw ApiException.bad("Hosted model response was not JSON");
                    var entity = response.getEntity();
                    if (entity == null || entity.getContentLength() > MAX_BYTES)
                        throw ApiException.bad("Hosted model response exceeded its size budget or was empty");
                    try (var input = entity.getContent(); var buffer = new ByteArrayOutputStream()) {
                        byte[] chunk = new byte[8192]; int size;
                        while ((size = input.read(chunk)) != -1) {
                            if (buffer.size() + size > MAX_BYTES) {
                                request.cancel(); throw ApiException.bad("Hosted model response exceeded its size budget");
                            }
                            buffer.write(chunk, 0, size);
                        }
                        return new Reply(200, buffer.toByteArray());
                    }
                } catch (RuntimeException | java.io.IOException failure) { request.cancel(); throw failure; }
            });
        } finally { request.removeHeaders("Authorization"); }
    }
}
