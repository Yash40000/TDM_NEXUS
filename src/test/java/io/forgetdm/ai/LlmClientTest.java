package io.forgetdm.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LlmClientTest {

    @Test
    void selectsAnInstalledPrivateModelWhenConfiguredModelIsMissing() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/models", exchange -> {
            byte[] body = "{\"data\":[{\"id\":\"llama3.2:3b\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            AiProperties.Provider provider = local("http://localhost:" + server.getAddress().getPort() + "/v1", "qwen2.5:3b");
            LlmClient client = new LlmClient(new AiProperties());

            LlmClient.ModelRuntime runtime = client.runtime(provider);

            assertThat(runtime.reachable()).isTrue();
            assertThat(runtime.autoSelected()).isTrue();
            assertThat(runtime.model()).isEqualTo("llama3.2:3b");
            assertThat(client.resolveModel(provider, null)).isEqualTo("llama3.2:3b");
            assertThat(client.resolveModel(provider, "pinned-model")).isEqualTo("pinned-model");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preservesConfiguredModelWhenPrivateRuntimeIsOffline() {
        AiProperties.Provider provider = local("http://127.0.0.1:1/v1", "bank-approved-model");
        LlmClient.ModelRuntime runtime = new LlmClient(new AiProperties()).runtime(provider);

        assertThat(runtime.reachable()).isFalse();
        assertThat(runtime.model()).isEqualTo("bank-approved-model");
    }

    @Test
    void groqStructuredCompletionUsesCompatibleParametersAndRetainsSanitizedEvidence() throws Exception {
        ObjectMapper json = new ObjectMapper();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/openai/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"id\":\"chatcmpl-safe\",\"choices\":[{\"finish_reason\":\"stop\"," +
                    "\"message\":{\"content\":\"{\\\"ok\\\":true}\"}}],\"usage\":{" +
                    "\"prompt_tokens\":120,\"completion_tokens\":30,\"total_tokens\":150," +
                    "\"completion_tokens_details\":{\"reasoning_tokens\":8}}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-request-id", "req_groq-123");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            AiProperties properties = new AiProperties();
            assertThat(properties.getRequirements().getHostedStructuredMaxOutputTokens()).isEqualTo(4096);
            properties.getRequirements().setHostedStructuredMaxOutputTokens(50_000);
            LlmClient client = new LlmClient(properties);
            AiProperties.Provider provider = remote(
                    "http://localhost:" + server.getAddress().getPort() + "/openai/v1");
            JsonNode schema = json.readTree("""
                    {"type":"object","properties":{
                      "name":{"type":"string","maxLength":4000},
                      "items":{"type":"array","maxItems":100,"items":{"type":"string","maxLength":4000}}
                    },"required":["name","items"],"additionalProperties":false}
                    """);

            LlmClient.StructuredCompletion completion = client.groqStructuredCompletion(provider,
                    "openai/gpt-oss-20b", List.of(Map.of("role", "user", "content", "safe input")), schema);

            JsonNode sent = json.readTree(requestBody.get());
            assertThat(sent.path("max_completion_tokens").asInt()).isEqualTo(8192);
            assertThat(sent.has("max_tokens")).isFalse();
            assertThat(sent.path("reasoning_effort").asText()).isEqualTo("low");
            assertThat(sent.path("include_reasoning").asBoolean()).isFalse();
            assertThat(sent.path("stream").asBoolean()).isFalse();
            assertThat(sent.has("reasoning_format")).isFalse();
            assertThat(sent.has("tools")).isFalse();
            JsonNode transportedSchema = sent.path("response_format").path("json_schema").path("schema");
            assertThat(transportedSchema.toString()).doesNotContain("maxLength", "maxItems");
            assertThat(schema.toString()).contains("maxLength", "maxItems");
            assertThat(completion.content()).isEqualTo("{\"ok\":true}");
            assertThat(completion.diagnostic().category()).isEqualTo("COMPLETED");
            assertThat(completion.diagnostic().finishReason()).isEqualTo("stop");
            assertThat(completion.diagnostic().requestId()).isEqualTo("req_groq-123");
            assertThat(completion.diagnostic().usage().reasoningTokens()).isEqualTo(8L);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void groqHttpFailureRetainsOnlyWhitelistedErrorMetadata() throws Exception {
        LlmClient.StructuredCompletionException failure = failureForResponse(401,
                "{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"secret-provider-detail\"}}",
                "req_auth-401");

        assertThat(failure.diagnostic().category()).isEqualTo("PROVIDER_AUTHORIZATION_FAILED");
        assertThat(failure.diagnostic().httpStatus()).isEqualTo(401);
        assertThat(failure.diagnostic().providerCode()).isEqualTo("invalid_api_key");
        assertThat(failure.diagnostic().requestId()).isEqualTo("req_auth-401");
        assertThat(failure.getMessage()).doesNotContain("secret-provider-detail", "localhost", "test-secret");
    }

    @Test
    void groqRetriesOneRateLimitedRequestUsingBoundedRetryAfter() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/openai/v1/chat/completions", exchange -> {
            int call = calls.incrementAndGet();
            byte[] body = (call == 1
                    ? "{\"error\":{\"type\":\"rate_limit_exceeded\"}}"
                    : "{\"id\":\"chatcmpl-retry\",\"choices\":[{\"finish_reason\":\"stop\"," +
                    "\"message\":{\"content\":\"{\\\"ok\\\":true}\"}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-request-id", "req-retry-" + call);
            if (call == 1) exchange.getResponseHeaders().add("Retry-After", "0");
            exchange.sendResponseHeaders(call == 1 ? 429 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            LlmClient.StructuredCompletion completion = new LlmClient(new AiProperties())
                    .groqStructuredCompletion(remote(
                                    "http://localhost:" + server.getAddress().getPort() + "/openai/v1"),
                            "openai/gpt-oss-20b", List.of(Map.of("role", "user", "content", "safe")),
                            new ObjectMapper().createObjectNode().put("type", "object"));

            assertThat(calls).hasValue(2);
            assertThat(completion.content()).isEqualTo("{\"ok\":true}");
            assertThat(completion.diagnostic().requestId()).isEqualTo("req-retry-2");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void groqDetectsTruncationRefusalAndBlankContent() throws Exception {
        assertThat(failureForResponse(200,
                "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{\"}}]}",
                "req-length").diagnostic().category()).isEqualTo("TRUNCATED");
        assertThat(failureForResponse(200,
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":null," +
                        "\"refusal\":\"provider refusal text must not persist\"}}]}",
                "req-refusal").diagnostic().category()).isEqualTo("REFUSAL");
        assertThat(failureForResponse(200,
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"   \"}}]}",
                "req-empty").diagnostic().category()).isEqualTo("EMPTY_CONTENT");
    }

    @Test
    void groqStructuredResponseIsBoundedBeforeJsonParsing() throws Exception {
        LlmClient.StructuredCompletionException failure = failureForResponse(200,
                "x".repeat(1_000_001), "req-too-large");

        assertThat(failure.diagnostic().category()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
        assertThat(failure.diagnostic().requestId()).isEqualTo("req-too-large");
        assertThat(failure.getMessage()).doesNotContain("xxxxx");
    }

    @Test
    void ordinaryLocalStructuredChatKeepsExistingRequestShapeAndSchema() throws Exception {
        ObjectMapper json = new ObjectMapper();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"{}\"}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            AiProperties.Provider provider = local(
                    "http://localhost:" + server.getAddress().getPort() + "/v1", "local-model");
            JsonNode schema = json.readTree("{\"type\":\"string\",\"maxLength\":4000}");

            new LlmClient(new AiProperties()).chat(provider, "local-model",
                    List.of(Map.of("role", "user", "content", "safe")), null, schema);

            JsonNode sent = json.readTree(requestBody.get());
            assertThat(sent.path("max_tokens").asInt()).isEqualTo(450);
            assertThat(sent.has("max_completion_tokens")).isFalse();
            assertThat(sent.has("reasoning_effort")).isFalse();
            assertThat(sent.path("response_format").path("json_schema").path("schema")
                    .path("maxLength").asInt()).isEqualTo(4000);
        } finally {
            server.stop(0);
        }
    }

    private LlmClient.StructuredCompletionException failureForResponse(
            int status, String response, String requestId) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/openai/v1/chat/completions", exchange -> {
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-request-id", requestId);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            LlmClient client = new LlmClient(new AiProperties());
            return assertThrows(LlmClient.StructuredCompletionException.class,
                    () -> client.groqStructuredCompletion(remote(
                                    "http://localhost:" + server.getAddress().getPort() + "/openai/v1"),
                            "openai/gpt-oss-20b", List.of(Map.of("role", "user", "content", "safe")),
                            new ObjectMapper().createObjectNode().put("type", "object")));
        } finally {
            server.stop(0);
        }
    }

    private AiProperties.Provider local(String baseUrl, String model) {
        AiProperties.Provider provider = new AiProperties.Provider();
        provider.setLabel("Local test runtime");
        provider.setBaseUrl(baseUrl);
        provider.setModel(model);
        provider.setLocal(true);
        return provider;
    }

    private AiProperties.Provider remote(String baseUrl) {
        AiProperties.Provider provider = new AiProperties.Provider();
        provider.setLabel("Groq test runtime");
        provider.setBaseUrl(baseUrl);
        provider.setModel("openai/gpt-oss-20b");
        provider.setApiKey("test-secret");
        return provider;
    }
}
