package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowEphemeralModelClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AiAssistantService guard = mock(AiAssistantService.class);
    private final FlowSessionCredentials keys = new FlowSessionCredentials(Map.of("agent", "test-key-not-real"));
    private ArrayNode messages() { return json.createArrayNode().add(json.createObjectNode().put("role","user").put("content","Find failed fictional cards")); }
    private FlowEphemeralModelClient.Reply reply(String content) {
        return new FlowEphemeralModelClient.Reply(200,content.getBytes(StandardCharsets.UTF_8));
    }
    private String valid() { return """
        {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"{\\"needsReview\\":false}","reasoning":"private reasoning"}}]}
        """; }

    @Test void exactProviderModelKeyAndNoStoreWithoutPersistingReasoning() {
        var client = new FlowEphemeralModelClient(guard, (uri,key,body) -> {
            assertEquals("https://api.openai.com/v1/chat/completions",uri.toString());
            assertEquals("test-key-not-real",key);
            var request=json.readTree(body);
            assertEquals("gpt-4.1-mini",request.path("model").asText());
            assertFalse(request.path("store").asBoolean(true));
            assertFalse(request.toString().contains(key));
            assertFalse(request.has("tools"));
            assertEquals("json_object",request.path("response_format").path("type").asText());
            return reply(valid());
        });
        var message=client.complete("openai","gpt-4.1-mini",messages(),json.createArrayNode(),keys,"agent");
        assertEquals("assistant",message.path("role").asText()); assertFalse(message.has("reasoning"));
        verify(guard).assertHostedRequirementContentSafe("","Find failed fictional cards");
    }
    @Test void groqToolContractIsSerialAndDoesNotUseUnsupportedStoreParameter() {
        var client = new FlowEphemeralModelClient(guard, (uri,key,body) -> {
            assertEquals("api.groq.com",uri.getHost()); var request=json.readTree(body);
            assertFalse(request.has("store")); assertFalse(request.path("parallel_tool_calls").asBoolean(true));
            assertEquals("auto",request.path("tool_choice").asText());
            assertFalse(request.has("response_format"), "Do not mix Groq tool calling with JSON output mode");
            return reply("""
              {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"call_123","type":"function","function":{"name":"find_cards","arguments":"{}"}}]}}]}
              """);
        });
        var tools=json.createArrayNode().add(json.createObjectNode().put("type","function"));
        assertEquals("find_cards",client.complete("groq","openai/gpt-oss-20b",messages(),tools,keys,"agent").path("tool_calls").path(0).path("function").path("name").asText());
    }
    @Test void requiredDiscoveryIsAnExplicitDeclaredProviderToolChoice() {
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)-> {
            var request=json.readTree(body);
            assertEquals("function",request.path("tool_choice").path("type").asText());
            assertEquals("find_architecture",request.path("tool_choice").path("function").path("name").asText());
            assertFalse(request.path("parallel_tool_calls").asBoolean(true));
            assertFalse(request.toString().contains(key));
            return reply("""
                {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"call_discover","type":"function","function":{"name":"find_architecture","arguments":"{\\"query\\":\\"failed cards\\"}"}}]}}]}
                """);
        });
        var tools=json.createArrayNode(); tools.addObject().put("type","function").putObject("function").put("name","find_architecture");
        var result=client.complete("groq","openai/gpt-oss-20b",messages(),tools,keys,"agent","find_architecture");
        assertEquals("find_architecture",result.path("tool_calls").path(0).path("function").path("name").asText());
    }
    @Test void unknownRequiredToolIsBlockedBeforeSending() {
        var sent=new AtomicBoolean();
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)-> { sent.set(true); return reply(valid()); });
        assertThrows(ApiException.class,()->client.complete("groq","openai/gpt-oss-20b",messages(),json.createArrayNode(),keys,"agent","not_declared"));
        assertFalse(sent.get());
    }
    @ParameterizedTest @ValueSource(ints={301,400,401,403,404,422,429,500})
    void errorsAreSanitizedWithoutReflectingProviderBody(int status) {
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)->new FlowEphemeralModelClient.Reply(status,"secret reflected test-key-not-real".getBytes(StandardCharsets.UTF_8)));
        var failure=assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"agent"));
        assertFalse(failure.getMessage().contains("test-key")); assertFalse(failure.getMessage().contains("secret reflected"));
    }
    @Test void transportExceptionsNeverLeakRawRequestOrKey() {
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)->{throw new java.io.IOException("Authorization "+key);});
        var failure=assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"agent"));
        assertNull(failure.getCause()); assertFalse(failure.getMessage().contains("test-key"));
    }
    @Test void groqToolFreeCallsRequestJsonWithoutToolParameters() {
        var client = new FlowEphemeralModelClient(guard,(uri,key,body)-> {
            var request=json.readTree(body);
            assertEquals("llama-3.3-70b-versatile",request.path("model").asText());
            assertEquals("json_object",request.path("response_format").path("type").asText());
            assertFalse(request.has("tools")); assertFalse(request.has("tool_choice"));
            assertFalse(request.has("parallel_tool_calls"));
            return reply(valid());
        });
        client.complete("groq","llama-3.3-70b-versatile",messages(),json.createArrayNode(),keys,"agent");
    }
    @ParameterizedTest @ValueSource(strings={"openai/gpt-oss-20b","openai/gpt-oss-120b"})
    void groqTypedAgentsUseExactStrictSchemaWithoutToolsOrRetries(String model) {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var fields=json.createObjectNode().put("summary","string").put("needsReview","boolean").put("approved","boolean").put("sampleCount","number");
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)->{
            calls.incrementAndGet(); var request=json.readTree(body);
            assertEquals("json_schema",request.at("/response_format/type").asText());
            assertTrue(request.at("/response_format/json_schema/strict").asBoolean());
            var schema=request.at("/response_format/json_schema/schema");
            assertFalse(schema.path("additionalProperties").asBoolean(true));
            assertEquals(4,schema.path("required").size());
            assertEquals("boolean",schema.at("/properties/approved/type").asText());
            assertEquals("number",schema.at("/properties/sampleCount/type").asText());
            assertFalse(request.has("tools")); assertFalse(request.has("tool_choice"));
            assertEquals(2048,request.path("max_completion_tokens").asInt());
            return new FlowEphemeralModelClient.Reply(400,"{\"error\":{\"code\":\"json_validate_failed\"}}".getBytes(StandardCharsets.UTF_8));
        });
        assertThrows(ApiException.class,()->client.completeStructured("groq",model,messages(),keys,"agent",fields));
        assertEquals(1,calls.get());
    }
    @Test void structuredCallsRejectInvalidFieldsAndUnsupportedModelsBeforeSending() {
        var sent=new AtomicBoolean();
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)->{sent.set(true);return reply(valid());});
        assertThrows(ApiException.class,()->client.completeStructured("groq","openai/gpt-oss-20b",messages(),keys,"agent",json.createObjectNode().put("payload","object")));
        assertThrows(ApiException.class,()->client.completeStructured("groq","llama-3.3-70b-versatile",messages(),keys,"agent",json.createObjectNode().put("summary","string")));
        assertFalse(sent.get());
    }
    @ParameterizedTest @ValueSource(strings={"model_not_found","model_decommissioned","tool_use_failed","json_validate_failed","context_length_exceeded","model_permission_blocked"})
    void safeErrorCodesExplainFailureWithoutProviderContent(String code) {
        var error=json.createObjectNode();
        error.putObject("error").put("code",code).put("message","secret reflected test-key-not-real").put("failed_generation","private input");
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)->new FlowEphemeralModelClient.Reply(400,json.writeValueAsBytes(error)));
        var failure=assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"agent"));
        assertTrue(failure.getMessage().contains(code)); assertTrue(failure.getMessage().contains("HTTP 400"));
        assertFalse(failure.getMessage().contains("test-key")); assertFalse(failure.getMessage().contains("private input"));
    }
    @Test void unknownOrOversizedProviderErrorsCannotLeakThroughCode() {
        for(String body: new String[]{"{\"error\":{\"code\":\"test-key-not-real\"}}", "x".repeat(8193)}) {
            var client=new FlowEphemeralModelClient(guard,(uri,key,request)->new FlowEphemeralModelClient.Reply(400,body.getBytes(StandardCharsets.UTF_8)));
            var failure=assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"agent"));
            assertFalse(failure.getMessage().contains("test-key"));
            assertTrue(failure.getMessage().contains("HTTP 400"));
        }
    }
    @Test void guardAndMissingKeyFailBeforeNetwork() {
        AtomicBoolean called=new AtomicBoolean();
        var client=new FlowEphemeralModelClient(guard,(uri,key,body)->{called.set(true);return reply(valid());});
        assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"other"));
        doThrow(ApiException.bad("Sensitive content blocked")).when(guard).assertHostedRequirementContentSafe(anyString(),anyString());
        assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"agent"));
        assertFalse(called.get());
    }
    @Test void secretReflectionsAndMalformedResponsesFailClosed() {
        for(String malformed:new String[]{valid().replace("private reasoning","test-key-not-real"),valid()+"{}",
                valid().replace("\"finish_reason\":\"stop\"","\"finish_reason\":\"length\""),
                valid().replace("\"role\":\"assistant\"","\"role\":\"user\""),
                valid().replace("\"choices\":", "\"choices\":[],\"choices\":"),"{"}) {
            var client=new FlowEphemeralModelClient(guard,(uri,key,body)->reply(malformed));
            assertThrows(ApiException.class,()->client.complete("groq","model",messages(),null,keys,"agent"));
        }
    }
    @Test void fixedProviderAllowlistAndModelIdentifierRejectUrlsControlsAndFallback() {
        for(String provider:new String[]{"ollama","https://evil.example", "", "GROQ"})
            assertThrows(ApiException.class,()->FlowEphemeralModelClient.validateSelection(provider,"model"));
        for(String model:new String[]{"", " model", "x\r\nAuthorization: bad", "x".repeat(161)})
            assertThrows(ApiException.class,()->FlowEphemeralModelClient.validateSelection("groq",model));
        assertDoesNotThrow(()->FlowEphemeralModelClient.validateSelection("groq","openai/gpt-oss-20b"));
        assertEquals("LAUNCH_ONLY",FlowEphemeralModelClient.providerViews().get("keyPolicy"));
    }
}
