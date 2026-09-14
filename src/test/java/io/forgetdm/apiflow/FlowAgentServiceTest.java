package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowAgentServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowEphemeralModelClient client = mock(FlowEphemeralModelClient.class);
    private final FlowAgentService agents = new FlowAgentService(client, json);

    @Test void structuredToolResultsRequireExplicitOptInAndRemainBounded() throws Exception {
        var response=json.readTree("{\"items\":[{\"title\":\"Fictional message\"}]}");
        var fields=json.readTree("{\"results\":\"items\"}");
        assertThrows(ApiException.class,()->agents.projectForModel(response,fields));
        assertEquals("Fictional message",agents.projectForModel(response,fields,true).at("/results/0/title").asText());
        var tooLarge=json.createObjectNode(); tooLarge.putArray("items").add("x".repeat(4097));
        assertThrows(ApiException.class,()->agents.projectForModel(tooLarge,fields,true));
        var secret=json.readTree("{\"items\":[{\"password\":\"private-value\"}]}");
        assertThrows(ApiException.class,()->agents.projectForModel(secret,fields,true));
    }

    @Test void toolConnectionIsResolvedIndependentlyAndCannotBeModelBound() throws Exception {
        var step=agent(); var tool=(ObjectNode)step.path("tools").get(0); tool.put("connectionId","mail");
        var target=new FlowConnectionCatalog.Connection("mail","Mail","https://gmail.googleapis.com",null,false,false);
        var ids=new java.util.ArrayList<String>();
        FlowAgentService.validateDefinition(step);
        FlowAgentService.validateTools(step,null,java.util.Set.of(),id->{ids.add(id);return target;});
        assertEquals(java.util.List.of("mail"),ids);
        tool.put("connectionId","{{args.host}}");
        assertThrows(ApiException.class,()->FlowAgentService.validateDefinition(step));
    }

    @Test void performsARealFunctionLoopWithOnlyProjectedResultsAndExactArguments() throws Exception {
        ObjectNode step = agent();
        AtomicInteger models = new AtomicInteger(), tools = new AtomicInteger(), checkpoints = new AtomicInteger();
        when(client.complete(anyString(), anyString(), any(), any(), any(), anyString())).thenAnswer(invocation -> {
            ArrayNode messages = invocation.getArgument(2);
            ArrayNode schemas = invocation.getArgument(3);
            assertEquals("lookup", schemas.get(0).path("function").path("name").asText());
            assertFalse(schemas.toString().contains("/customers"));
            if (models.getAndIncrement() == 0) return toolCall("call_1", "lookup", "{\"customerId\":\"DEMO-CUS-1\"}");
            assertEquals("tool", messages.get(messages.size() - 1).path("role").asText());
            assertEquals("{\"name\":\"Fictional user\"}", messages.get(messages.size() - 1).path("content").asText());
            assertFalse(messages.toString().contains("private-not-projected"));
            return finalAnswer(false);
        });
        try (FlowSessionCredentials keys = credentials()) {
            ObjectNode result = agents.execute(step, context(), keys, true, (tool, args, iteration) -> {
                tools.incrementAndGet(); assertEquals(1, iteration);
                assertEquals("DEMO-CUS-1", args.path("customerId").asText());
                return json.createObjectNode().put("name", "Fictional user").put("internal", "private-not-projected");
            }, checkpoints::incrementAndGet, new FlowAgentService.Budget());
            assertFalse(result.path("needsReview").asBoolean());
        }
        assertEquals(2, models.get()); assertEquals(1, tools.get()); assertEquals(2, checkpoints.get());
    }

    @Test void rejectsUndeclaredToolsUnknownArgsWrongTypesAndDuplicateJsonBeforeDispatch() throws Exception {
        for (ObjectNode invalid : new ObjectNode[]{toolCall("one", "invented", "{}"),
                toolCall("one", "lookup", "{\"customerId\":\"one\",\"extra\":true}"),
                toolCall("one", "lookup", "{\"customerId\":123}"),
                toolCall("one", "lookup", "{\"customerId\":\"one\",\"customerId\":\"two\"}"),
                toolCall("one", "lookup", "{\"customerId\":\"one\"} {}")}) {
            when(client.complete(anyString(), anyString(), any(), any(), any(), anyString())).thenReturn(invalid);
            AtomicInteger calls = new AtomicInteger();
            try (FlowSessionCredentials keys = credentials()) {
                assertThrows(ApiException.class, () -> agents.execute(agent(), context(), keys, true,
                        (tool, args, iteration) -> { calls.incrementAndGet(); return json.createObjectNode(); },
                        () -> {}, new FlowAgentService.Budget()));
            }
            assertEquals(0, calls.get());
        }
    }

    @Test void rejectsBatchBeforeDispatchAndNeverDispatchesOnFinalIteration() throws Exception {
        ObjectNode batch = toolCall("one", "lookup", "{\"customerId\":\"one\"}");
        ((ArrayNode) batch.path("tool_calls")).add(toolCall("two", "lookup", "{\"customerId\":\"two\"}").path("tool_calls").get(0));
        when(client.complete(anyString(), anyString(), any(), any(), any(), anyString())).thenReturn(batch);
        AtomicInteger calls = new AtomicInteger();
        try (FlowSessionCredentials keys = credentials()) {
            assertThrows(ApiException.class, () -> agents.execute(agent(), context(), keys, true,
                    (tool, args, i) -> { calls.incrementAndGet(); return json.createObjectNode(); }, () -> {}, new FlowAgentService.Budget()));
            ObjectNode step = agent(); step.put("maxIterations", 1);
            when(client.complete(anyString(), anyString(), any(), any(), any(), anyString())).thenReturn(toolCall("one", "lookup", "{\"customerId\":\"one\"}"));
            assertThrows(ApiException.class, () -> agents.execute(step, context(), keys, true,
                    (tool, args, i) -> { calls.incrementAndGet(); return json.createObjectNode(); }, () -> {}, new FlowAgentService.Budget()));
        }
        assertEquals(0, calls.get());
    }

    @Test void rejectsRepeatedWritesEvenWithDifferentCallIds() throws Exception {
        ObjectNode step = agent(); step.put("allowWrites", true);
        ((ObjectNode) step.path("tools").get(0)).put("method", "POST");
        when(client.complete(anyString(), anyString(), any(), any(), any(), anyString()))
                .thenReturn(toolCall("one", "lookup", "{\"customerId\":\"one\"}"), toolCall("two", "lookup", "{\"customerId\":\"one\"}"));
        AtomicInteger calls = new AtomicInteger();
        try (FlowSessionCredentials keys = credentials()) {
            assertThrows(ApiException.class, () -> agents.execute(step, context(), keys, true,
                    (tool, args, i) -> { calls.incrementAndGet(); return json.createObjectNode().put("name", "Fictional user"); },
                    () -> {}, new FlowAgentService.Budget()));
        }
        assertEquals(1, calls.get());
    }

    @Test void projectionPolicyBlocksSensitiveResultsBeforeAnotherModelCall() throws Exception {
        when(client.complete(anyString(), anyString(), any(), any(), any(), anyString()))
                .thenReturn(toolCall("one", "lookup", "{\"customerId\":\"one\"}"));
        doThrow(ApiException.bad("Sensitive content blocked")).when(client).assertSafeContent(contains("blocked-personal-value"));
        try (FlowSessionCredentials keys = credentials()) {
            assertThrows(ApiException.class, () -> agents.execute(agent(), context(), keys, true,
                    (tool, args, i) -> json.createObjectNode().put("name", "blocked-personal-value"), () -> {}, new FlowAgentService.Budget()));
        }
        verify(client, times(1)).complete(anyString(), anyString(), any(), any(), any(), anyString());
    }

    @Test void finalOutputRequiresExactTypesAndReviewFlagAndIsScanned() throws Exception {
        for (String invalid : new String[]{"{\"needsReview\":\"false\",\"summary\":\"x\"}",
                "{\"summary\":\"x\"}", "{\"needsReview\":false,\"summary\":\"x\",\"extra\":1}"}) {
            when(client.complete(anyString(), anyString(), any(), any(), any(), anyString()))
                    .thenReturn(json.createObjectNode().put("content", invalid));
            try (FlowSessionCredentials keys = credentials()) {
                assertThrows(ApiException.class, () -> agents.execute(agent(), context(), keys, true,
                        (tool, args, i) -> null, () -> {}, new FlowAgentService.Budget()));
            }
        }
        when(client.complete(anyString(), anyString(), any(), any(), any(), anyString())).thenReturn(finalAnswer(true));
        try (FlowSessionCredentials keys = credentials()) {
            assertTrue(agents.execute(agent(), context(), keys, true, (tool, args, i) -> null, () -> {}, new FlowAgentService.Budget())
                    .path("needsReview").asBoolean());
        }
    }

    @Test void consentAndSessionKeyAreRequiredBeforeAnyModelCall() throws Exception {
        try (FlowSessionCredentials keys = credentials(); FlowSessionCredentials empty = new FlowSessionCredentials(Map.of())) {
            assertThrows(ApiException.class, () -> agents.execute(agent(), context(), keys, false, (t, a, i) -> null, () -> {}, new FlowAgentService.Budget()));
            assertThrows(ApiException.class, () -> agents.execute(agent(), context(), empty, true, (t, a, i) -> null, () -> {}, new FlowAgentService.Budget()));
        }
        verifyNoInteractions(client);
    }

    @Test void aggregateBudgetsAreSharedAcrossAgentNodes() {
        FlowAgentService.Budget budget = new FlowAgentService.Budget();
        for (int i = 0; i < 16; i++) budget.model();
        assertThrows(ApiException.class, budget::model);
        for (int i = 0; i < 12; i++) budget.tool();
        assertThrows(ApiException.class, budget::tool);
    }

    @Test void toolPathBindingsCannotIntroduceSegmentsQueriesOrEscaping() throws Exception {
        ObjectNode context = context();
        ObjectNode args = context.putObject("args");
        for (String invalid : new String[]{"../admin", "safe/other", "safe?mode=admin", "%2e%2e", ".", "https://host"}) {
            args.put("customerId", invalid);
            assertThrows(ApiException.class, () -> FlowBindings.resolveToolPath(json.getNodeFactory().textNode("/customers/{{args.customerId}}"), context));
        }
        args.put("customerId", "DEMO-CUS-1");
        assertEquals("/customers/DEMO-CUS-1", FlowBindings.resolveToolPath(json.getNodeFactory().textNode("/customers/{{args.customerId}}"), context));
    }

    @Test void toolFreeGroqAgentPassesTypedContractAndStillValidatesReturnedFields() throws Exception {
        var step=agent(); step.put("providerId","groq").put("model","openai/gpt-oss-20b"); step.putArray("tools");
        when(client.completeStructured(eq("groq"),eq("openai/gpt-oss-20b"),any(),any(),eq("assistant"),eq(step.path("responseFields"))))
                .thenReturn(finalAnswer(false),json.createObjectNode().put("role","assistant").put("content","{\"summary\":\"Wrong type\",\"needsReview\":\"false\"}"));
        try(var keys=credentials()) {
            var result=agents.execute(step,context(),keys,true,(tool,args,iteration)->{fail("No tool may execute");return null;},()->{},new FlowAgentService.Budget());
            assertFalse(result.path("needsReview").asBoolean());
            assertThrows(ApiException.class,()->agents.execute(step,context(),keys,true,(tool,args,iteration)->null,()->{},new FlowAgentService.Budget()));
        }
        verify(client,never()).complete(anyString(),anyString(),any(),any(),any(),anyString());
    }

    private ObjectNode agent() throws Exception {
        return (ObjectNode) json.readTree("""
            {"key":"assistant","type":"AI_AGENT","providerId":"openai","model":"gpt-4.1-mini","prompt":"Look up the fictional customer and summarize",
             "input":{"requirement":"{{input.requirement}}"},"responseFields":{"summary":"string","needsReview":"boolean"},
             "maxIterations":4,"allowWrites":false,"tools":[{"key":"lookup","label":"Find customer","description":"Find one fictional customer",
             "method":"GET","path":"/customers/{{args.customerId}}","query":{},"body":null,"expectedStatus":200,
             "arguments":{"customerId":"string"},"responseFields":{"name":"name"}}]}
            """);
    }
    private ObjectNode context() {
        ObjectNode context = json.createObjectNode(); context.putObject("input").put("requirement", "Fictional customer lookup"); context.putObject("steps"); return context;
    }
    private FlowSessionCredentials credentials() { return new FlowSessionCredentials(Map.of("assistant", "unit-session-value")); }
    private ObjectNode toolCall(String id, String name, String arguments) {
        ObjectNode message = json.createObjectNode().put("role", "assistant");
        message.putArray("tool_calls").addObject().put("id", id).put("type", "function").putObject("function").put("name", name).put("arguments", arguments);
        return message;
    }
    private ObjectNode finalAnswer(boolean review) {
        return json.createObjectNode().put("role", "assistant").put("content", "{\"needsReview\":" + review + ",\"summary\":\"Fictional lookup result\"}");
    }
}
