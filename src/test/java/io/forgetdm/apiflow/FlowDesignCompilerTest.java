package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowDesignCompilerTest {
    private final ObjectMapper json = new ObjectMapper();
    private static final String FLOW_A = "11111111-2222-3333-4444-555555555555";

    private FlowDefinitionValidator validator() {
        FlowConnectionCatalog catalog = mock(FlowConnectionCatalog.class);
        when(catalog.require("test")).thenReturn(new FlowConnectionCatalog.Connection("test", "Test API", "https://api.example.test/v1", null, false, false));
        return new FlowDefinitionValidator(catalog);
    }

    private FlowDesignCompiler.Context context(Set<String> kinds) {
        return context(kinds, Map.of("F1", FLOW_A), Map.of());
    }
    private FlowDesignCompiler.Context context(Set<String> kinds, Map<String, String> saved, Map<String, FlowDesignDocuments.Endpoint> endpoints) {
        return new FlowDesignCompiler.Context(kinds, "groq", "openai/gpt-oss-20b", null, null,
                Map.of("test", "Test API"), "test", saved, Set.of(7L), endpoints);
    }

    private JsonNode spec(String text) throws Exception { return json.readTree(text); }

    @Test void multiAgentDesignWithSpecialistMemoryLoopAndToolsValidates() throws Exception {
        JsonNode spec = spec("""
            {"reply":"Planner drafts, reviewer checks, up to 3 rounds.","kind":"AGENT","name":"Support triage","description":"Answer support questions",
             "connectionId":"test","entityArchitectureId":7,"inputs":{"request":"","customerId":""},
             "decisions":[{"topic":"Agents","decision":"Planner and reviewer","reason":"Separate drafting from checking"}],
             "questions":["Which statuses count as closed?"],
             "tools":[
               {"key":"getCustomer","kind":"HTTP","label":"Get customer","description":"Read one customer","method":"GET","path":"/customers/{customerId}","returns":{"name":"name","status":"status"}},
               {"key":"policy","kind":"DOCUMENT","description":"Search the refund policy","topK":2},
               {"key":"finder","kind":"FIND_ARCHITECTURE","flows":["F1"]}
             ],
             "agents":[
               {"key":"planner","label":"Planner","systemPrompt":"Draft an answer for {{input.request}}.","inputs":{"request":"input.request","customer":"{{input.customerId}}","feedback":"{{loop.feedback}}"},
                "outputs":{"draft":"string"},"memoryWindow":3,"tools":["getCustomer","policy"]},
               {"key":"lookup","label":"Data lookup","parent":"planner","description":"Find test data sets","systemPrompt":"Find the matching data set.","outputs":{"summary":"string"},"tools":["finder"]},
               {"key":"reviewer","label":"Reviewer","systemPrompt":"Check the draft.","inputs":{"draft":"steps.planner.draft"},"outputs":{"approved":"boolean","summary":"string"}}
             ],
             "steps":[{"type":"AGENT","agent":"planner"},{"type":"AGENT","agent":"reviewer"},
               {"type":"LOOP","key":"check","until":{"left":"steps.reviewer.approved","operator":"EQUALS","right":true},"repeatFrom":"planner","maxIterations":3,"feedback":"steps.reviewer.summary"}],
             "output":{"answer":"{{steps.planner.draft}}","approved":"steps.reviewer.approved"}}
            """);
        var result = FlowDesignCompiler.compile(spec, context(Set.of("AGENT")));
        assertEquals(List.of(), validator().issues(result.kind(), result.definition()), result.definition().toPrettyString());
        assertEquals("AGENT", result.kind());
        assertEquals(7L, result.entityId());
        ObjectNode d = result.definition();
        assertEquals("/customers/{{args.customerId}}", find(d.path("resources"), "getCustomer").path("config").path("path").asText());
        assertEquals("{{input.request}}", d.path("steps").get(0).path("input").path("request").asText());
        assertEquals("Draft an answer for {input.request}.", d.path("steps").get(0).path("prompt").asText());
        assertEquals(FLOW_A, find(d.path("resources"), "finder").path("config").path("flowIds").get(0).asText());
        assertEquals("AGENT", find(d.path("resources"), "lookup").path("kind").asText());
        assertEquals("boolean", d.path("steps").get(1).path("responseFields").path("needsReview").asText());
        assertTrue(d.path("inputs").has("documents"), "document tool input is declared on Start");
        assertTrue(hasEdge(d, "check", "planner", "repeat"));
        assertEquals(2, result.agents().stream().filter(a -> a.role().equals("STEP")).count());
        assertEquals("planner", result.agents().stream().filter(a -> a.key().equals("lookup")).findFirst().orElseThrow().parent());
        assertEquals(1, result.decisions().size());
        assertEquals(1, result.questions().size());
        assertEquals(120, d.path("graph").path("positions").path("planner").path("y").asInt());
        for (JsonNode r : d.path("resources")) assertTrue(d.path("graph").path("positions").has(r.path("key").asText()), "every capability node is placed");
    }

    @Test void untrustedSpecsAreCleanedAndExplained() throws Exception {
        JsonNode spec = spec("""
            {"kind":"GENERATE","name":"x","inputs":{"api_key":"abc","bad name":"1"},
             "tools":[{"key":"remove","kind":"HTTP","method":"DELETE","path":"/x"},{"key":"patch","kind":"HTTP","method":"PATCH","path":"/items/:itemId","returns":{}}],
             "agents":[{"key":"Main Agent","systemPrompt":"","tools":["patch","ghost"],"maxIterations":1,"outputs":{"score":"integer","needsReview":"boolean"}}],
             "steps":[{"type":"AGENT","agent":"Main Agent"},{"type":"SCRIPT","key":"x"}],
             "output":{"score":"{{steps.main_agent.score}}","bogus":"{{steps.nowhere.id}}"}}
            """);
        var result = FlowDesignCompiler.compile(spec, context(Set.of("GENERATE", "MINE", "AGENT")));
        assertEquals("AGENT", result.kind(), "agents force the agent kind");
        assertEquals(List.of(), validator().issues(result.kind(), result.definition()), result.definition().toPrettyString());
        ObjectNode d = result.definition();
        assertFalse(d.path("inputs").has("api_key"));
        JsonNode agent = d.path("steps").get(0);
        assertEquals("main_agent", agent.path("key").asText());
        assertTrue(agent.path("allowWrites").asBoolean(), "a write tool enables writes, with a warning");
        assertTrue(agent.path("maxIterations").asInt() >= 2);
        assertEquals("number", agent.path("responseFields").path("score").asText());
        JsonNode patch = find(d.path("resources"), "patch").path("config");
        assertEquals("PUT", patch.path("method").asText());
        assertEquals("/items/{{args.itemId}}", patch.path("path").asText());
        assertEquals("string", patch.path("arguments").path("itemId").asText());
        assertFalse(d.path("output").has("bogus"));
        String warnings = String.join("\n", result.warnings());
        for (String expected : List.of("DELETE", "PATCH", "ghost", "SCRIPT", "writes were enabled", "kind was changed", "bogus"))
            assertTrue(warnings.contains(expected), expected + " in " + warnings);
    }

    @Test void agentStudioNeverProducesRecordFlowsAndEmptyDesignsGetOneAgent() throws Exception {
        var result = FlowDesignCompiler.compile(spec("{\"kind\":\"GENERATE\",\"steps\":[]}"), context(Set.of("AGENT")));
        assertEquals("AGENT", result.kind());
        assertEquals(1, result.agents().size());
        assertEquals(List.of(), validator().issues(result.kind(), result.definition()));
        assertThrows(ApiException.class, () -> FlowDesignCompiler.compile(spec("{\"kind\":\"GENERATE\",\"steps\":[]}"), context(Set.of("GENERATE"))));
        assertThrows(ApiException.class, () -> FlowDesignCompiler.compile(spec("[]"), context(Set.of("AGENT"))));
    }

    @Test void miningGetsPaginationAndRecordBindings() throws Exception {
        JsonNode spec = spec("""
            {"kind":"MINE","name":"Failed cards","inputs":{"status":"FAILED"},
             "steps":[{"type":"HTTP","key":"search","method":"GET","path":"/cards","query":{"status":"input.status","limit":"10"}},
                      {"type":"HTTP","key":"verify","method":"GET","path":"/cards/{id}"},
                      {"type":"HTTP","key":"write","method":"POST","path":"/cards"}],
             "output":{"cardId":"{{steps.verify.id}}"}}
            """);
        var result = FlowDesignCompiler.compile(spec, context(Set.of("GENERATE", "MINE", "AGENT")));
        assertEquals(List.of(), validator().issues(result.kind(), result.definition()), result.definition().toPrettyString());
        JsonNode search = result.definition().path("steps").get(0);
        assertEquals("items", search.path("pagination").path("itemsPath").asText());
        assertFalse(search.path("query").has("limit"), "pagination owns its page-size parameter");
        assertEquals("{{input.status}}", search.path("query").path("status").asText());
        assertEquals("/cards/{{record.id}}", result.definition().path("steps").get(1).path("path").asText());
        assertEquals(2, result.definition().path("steps").size(), "mining never writes");
    }

    @Test void savedFlowToolsNeedReusableFlowsAndUseAliases() throws Exception {
        JsonNode spec = spec("""
            {"kind":"AGENT","tools":[{"key":"run","kind":"RUN_SAVED_FLOW","flows":["F9"]}],
             "agents":[{"key":"a","tools":["run"]}],"steps":[{"type":"AGENT","agent":"a"}]}
            """);
        var withFlows = FlowDesignCompiler.compile(spec, context(Set.of("AGENT")));
        assertEquals(FLOW_A, find(withFlows.definition().path("resources"), "run").path("config").path("flowIds").get(0).asText(), "unknown aliases fall back to the reusable flows");
        assertEquals(List.of(), validator().issues(withFlows.kind(), withFlows.definition()));
        var without = FlowDesignCompiler.compile(spec, context(Set.of("AGENT"), Map.of(), Map.of()));
        assertTrue(find(without.definition().path("resources"), "run").isMissingNode());
        assertTrue(String.join(" ", without.warnings()).contains("published mining flow"));
    }

    @Test void endpointIdsFillMethodPathArgumentsAndReturns() throws Exception {
        var doc = FlowDesignDocuments.extract("bank.json", FlowDesignDocumentsTest.OPENAPI.getBytes(StandardCharsets.UTF_8));
        Map<String, FlowDesignDocuments.Endpoint> ids = new LinkedHashMap<>();
        for (var e : doc.inventory().endpoints()) ids.put("E" + (ids.size() + 1), e);
        String getId = ids.entrySet().stream().filter(e -> "getCustomer".equals(e.getValue().operationId())).findFirst().orElseThrow().getKey();
        JsonNode spec = spec("{\"kind\":\"AGENT\",\"tools\":[{\"key\":\"lookup\",\"kind\":\"HTTP\",\"endpoint\":\"" + getId + "\",\"path\":\"/customers /{customerId}\"}],"
                + "\"agents\":[{\"key\":\"a\",\"tools\":[\"lookup\"]}],\"steps\":[{\"type\":\"AGENT\",\"agent\":\"a\"}]}");
        var result = FlowDesignCompiler.compile(spec, context(Set.of("AGENT"), Map.of(), ids));
        JsonNode tool = find(result.definition().path("resources"), "lookup").path("config");
        assertEquals("GET", tool.path("method").asText());
        assertEquals("/customers/{{args.customerId}}", tool.path("path").asText(), "transport spaces are removed");
        assertTrue(tool.path("responseFields").has("id"));
        assertEquals(List.of(), validator().issues(result.kind(), result.definition()));
    }

    @Test void describedWorkflowsCompileBackToTheSameShape() throws Exception {
        var first = FlowDesignCompiler.compile(spec("""
            {"kind":"AGENT","tools":[{"key":"finder","kind":"FIND_ARCHITECTURE","flows":["F1"]},{"key":"lookup","kind":"HTTP","method":"GET","path":"/x/{id}","returns":{"id":"id"}}],
             "agents":[{"key":"router","tools":["lookup"],"memoryWindow":2,"outputs":{"answer":"string"}},{"key":"data","parent":"router","tools":["finder"]}],
             "steps":[{"type":"AGENT","agent":"router"}]}
            """), context(Set.of("AGENT")));
        ObjectNode described = FlowDesignCompiler.describe(first.kind(), "Router", "", null, first.definition(), Map.of(FLOW_A, "F1"));
        assertEquals("F1", find(described.path("tools"), "finder").path("flows").get(0).asText());
        assertEquals("router", find(described.path("agents"), "data").path("parent").asText());
        assertEquals(2, find(described.path("agents"), "router").path("memoryWindow").asInt());
        var second = FlowDesignCompiler.compile(described, context(Set.of("AGENT")));
        assertEquals(List.of(), validator().issues(second.kind(), second.definition()), second.definition().toPrettyString());
        assertEquals(keys(first.definition().path("resources")), keys(second.definition().path("resources")));
        assertEquals(first.definition().path("steps").get(0).path("input"), second.definition().path("steps").get(0).path("input"));
    }

    @Test void noAiStartersFromAnApiDescriptionValidate() throws Exception {
        var doc = FlowDesignDocuments.extract("bank.json", FlowDesignDocumentsTest.OPENAPI.getBytes(StandardCharsets.UTF_8));
        var generate = FlowDesignCompiler.compile(FlowDesignStarter.starter("Create a customer and open an account", List.of(doc), Set.of("GENERATE", "MINE", "AGENT"), false), context(Set.of("GENERATE", "MINE", "AGENT")));
        assertEquals("GENERATE", generate.kind());
        assertEquals(List.of(), validator().issues(generate.kind(), generate.definition()), generate.definition().toPrettyString());
        JsonNode steps = generate.definition().path("steps");
        assertEquals("POST", steps.get(0).path("method").asText());
        assertEquals("{{steps." + steps.get(0).path("key").asText() + ".id}}", steps.get(1).path("body").path("customerId").asText());
        assertEquals("EMAIL", generate.definition().path("generators").path("email").path("function").asText());

        var mine = FlowDesignCompiler.compile(FlowDesignStarter.starter("List customers by status", List.of(doc), Set.of("GENERATE", "MINE", "AGENT"), false), context(Set.of("GENERATE", "MINE", "AGENT")));
        assertEquals("MINE", mine.kind());
        assertEquals(List.of(), validator().issues(mine.kind(), mine.definition()), mine.definition().toPrettyString());

        var agent = FlowDesignCompiler.compile(FlowDesignStarter.starter("Answer questions about a customer in a chat", List.of(doc), Set.of("AGENT"), true), context(Set.of("AGENT")));
        assertEquals(List.of(), validator().issues(agent.kind(), agent.definition()), agent.definition().toPrettyString());
        assertEquals(3, agent.agents().get(0).memoryWindow());
        assertTrue(agent.agents().get(0).tools().stream().noneMatch(t -> t.toLowerCase(Locale.ROOT).contains("create")), "read-only unless asked to change data");

        var text = FlowDesignDocuments.fromText("policy.txt", "Refunds are allowed within 30 days.");
        var documentAgent = FlowDesignCompiler.compile(FlowDesignStarter.starter("Answer refund questions", List.of(text), Set.of("AGENT"), true), context(Set.of("AGENT")));
        assertEquals(List.of(), validator().issues(documentAgent.kind(), documentAgent.definition()));
        assertTrue(documentAgent.definition().path("inputs").has("documents"));
    }

    private static JsonNode find(JsonNode array, String key) {
        for (JsonNode n : array) if (n.path("key").asText().equals(key)) return n;
        return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }
    private static boolean hasEdge(JsonNode d, String source, String target, String port) {
        for (JsonNode e : d.path("graph").path("edges")) if (e.path("source").asText().equals(source) && e.path("target").asText().equals(target) && e.path("port").asText().equals(port)) return true;
        return false;
    }
    private static Set<String> keys(JsonNode array) { Set<String> out = new TreeSet<>(); array.forEach(n -> out.add(n.path("key").asText() + ":" + n.path("kind").asText())); return out; }
}
