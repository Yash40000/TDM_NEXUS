package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowGraphCompilerTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void edgesControlOrderAndJoinDominatorsIncludeOnlyGuaranteedNodes() throws Exception {
        var plan = FlowGraphCompiler.compile(branch());
        assertEquals("prepare", plan.first());
        assertEquals("left", plan.next("choose", "true"));
        assertEquals("right", plan.next("choose", "false"));
        assertEquals(Set.of("prepare", "choose"), plan.before("join"));
        assertEquals(Set.of("prepare", "choose", "join"), plan.before("output"));
        assertTrue(plan.order().indexOf("prepare") < plan.order().indexOf("join"));
        assertDoesNotThrow(() -> validator().validate("GENERATE", branch()));
    }

    @Test
    void branchOnlyValuesCannotBeBoundAfterAJoinOrInOutput() throws Exception {
        ObjectNode flow = branch();
        ((ObjectNode) flow.path("steps").get(0).path("values")).put("value", "{{steps.left.value}}");
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
        ObjectNode invalid = branch();
        ((ObjectNode) invalid.path("output")).put("value", "{{steps.right.value}}");
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", invalid));
    }

    @Test
    void duplicatePortsCyclesDanglingEdgesAndOrphansFailClosed() throws Exception {
        ObjectNode flow = branch();
        edges(flow).addObject().put("source", "left").put("target", "output").put("port", "next");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(flow));
        ObjectNode cycle = branch();
        ((ObjectNode) edges(cycle).get(6)).put("target", "choose");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(cycle));
        ObjectNode dangling = branch();
        ((ObjectNode) edges(dangling).get(2)).put("target", "unknown");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(dangling));
        ObjectNode orphan = branch();
        ((ObjectNode) edges(orphan).get(3)).put("target", "left");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(orphan));
    }

    @Test
    void bothConditionPortsAreRequiredAndOneNormalPortCannotFanOut() throws Exception {
        ObjectNode missing = branch(); edges(missing).remove(3);
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(missing));
        ObjectNode extra = branch();
        ((ObjectNode) edges(extra).get(4)).put("port", "true");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(extra));
    }

    @Test
    void legacyOrderAndGuaranteedOutputsRemainUnchangedWithoutGraph() throws Exception {
        ObjectNode legacy = (ObjectNode) json.readTree("""
            {"steps":[{"key":"secondInName","method":"GET"},{"key":"firstInName","type":"HTTP","method":"GET"}]}
            """);
        var plan = FlowGraphCompiler.compile(legacy);
        assertFalse(plan.graph());
        assertEquals("secondInName", plan.first());
        assertEquals(Set.of("secondInName"), plan.before("firstInName"));
        assertEquals(Set.of("secondInName", "firstInName"), plan.before("$output"));
        ObjectNode local = branch(); local.remove("graph");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(local));
    }

    @Test
    void positionsCannotIntroduceUnknownNodesOrNonNumericCoordinates() throws Exception {
        ObjectNode unknown = branch();
        ((ObjectNode) unknown.path("graph")).putObject("positions").putObject("unknown").put("x", 1).put("y", 1);
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(unknown));
        ObjectNode invalid = branch();
        ((ObjectNode) invalid.path("graph")).putObject("positions").putObject("prepare").put("x", "NaN").put("y", 1);
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(invalid));
    }

    @Test
    void aiTasksMustBeARunPreparationPrefixAndCannotConsumePriorStepData() throws Exception {
        ObjectNode flow = branch();
        ObjectNode ai = aiStep();
        ((ArrayNode) flow.path("steps")).add(ai);
        ((ObjectNode) edges(flow).get(0)).put("target", "plan");
        edges(flow).addObject().put("source", "plan").put("target", "prepare").put("port", "next");
        var plan = FlowGraphCompiler.compile(flow);
        assertEquals(java.util.List.of("plan"), plan.preparation());
        assertEquals("prepare", plan.firstRecord());
        assertDoesNotThrow(() -> validator().validate("GENERATE", flow));
        ((ObjectNode) ai.path("input")).put("requirement", "{{steps.prepare.value}}");
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
        ((ObjectNode) ai.path("input")).put("requirement", "{{input.requirement}}");
        ((ObjectNode) edges(flow).get(0)).put("target", "prepare");
        ((ObjectNode) edges(flow).get(1)).put("target", "plan");
        ((ObjectNode) edges(flow).get(7)).put("target", "choose");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(flow));
    }

    @Test
    void numericConditionsRejectImplicitStringConversion() throws Exception {
        assertTrue(FlowBindings.conditionMatches(json.readTree("2.01"), json.readTree("2"), "GREATER_THAN"));
        assertFalse(FlowBindings.conditionMatches(json.readTree("2"), json.readTree("2.0"), "LESS_THAN"));
        assertThrows(ApiException.class, () -> FlowBindings.conditionMatches(json.readTree("\"2\""), json.readTree("1"), "GREATER_THAN"));
        assertTrue(FlowBindings.conditionMatches(json.getNodeFactory().nullNode(), null, "IS_EMPTY"));
        assertTrue(FlowBindings.conditionMatches(json.createArrayNode(), null, "IS_EMPTY"));
        assertFalse(FlowBindings.conditionMatches(json.readTree("0"), null, "IS_EMPTY"));
    }

    @Test
    void boundedRepeatHasAnExplicitBackEdgeAndValidatedLimits() throws Exception {
        ObjectNode flow = loop();
        assertEquals("poll", FlowGraphCompiler.compile(flow).next("until", "repeat"));
        assertDoesNotThrow(() -> validator().validate("GENERATE", flow));
        ((ObjectNode) flow.path("steps").get(1)).put("maxIterations", 9);
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
    }

    @Test
    void repeatCannotEscapeItsGateOrRepeatUnapprovedWrites() throws Exception {
        ObjectNode forward = loop();
        ((ObjectNode) edges(forward).get(3)).put("target", "output");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(forward));
        ObjectNode write = loop();
        ((ObjectNode) write.path("steps").get(0)).put("type", "HTTP").put("method", "POST");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(write));
        ((ObjectNode) write.path("steps").get(1)).put("allowWrites", true);
        assertDoesNotThrow(() -> FlowGraphCompiler.compile(write));
        ObjectNode escape = loop();
        ((ObjectNode) escape.path("steps").get(0)).put("type", "CONDITION");
        ((ObjectNode) edges(escape).get(1)).put("port", "true");
        edges(escape).addObject().put("source", "poll").put("port", "false").put("target", "output");
        assertThrows(ApiException.class, () -> FlowGraphCompiler.compile(escape));
    }

    private ObjectNode loop() throws Exception {
        return (ObjectNode) json.readTree("""
            {"connectionId":"test","maxRecords":1,"inputs":{},"generators":{},
             "steps":[{"key":"poll","type":"MAP","values":{"status":"READY"}},
              {"key":"until","type":"LOOP","condition":{"left":"{{steps.poll.status}}","operator":"EQUALS","right":"READY"},"maxIterations":3,"allowWrites":false}],
             "output":{"status":"{{steps.poll.status}}"},"graph":{"version":1,"edges":[
              {"source":"start","port":"next","target":"poll"},{"source":"poll","port":"next","target":"until"},
              {"source":"until","port":"next","target":"output"},{"source":"until","port":"repeat","target":"poll"}]}}
            """);
    }

    private FlowDefinitionValidator validator() {
        FlowConnectionCatalog catalog = mock(FlowConnectionCatalog.class);
        when(catalog.require("test")).thenReturn(new FlowConnectionCatalog.Connection("test", "Test", "https://api.example.test", null, false, false));
        return new FlowDefinitionValidator(catalog);
    }

    private ArrayNode edges(ObjectNode flow) { return (ArrayNode) flow.path("graph").path("edges"); }

    private ObjectNode aiStep() throws Exception {
        return (ObjectNode) json.readTree("""
            {"key":"plan","label":"Plan query","type":"AI_TASK","providerId":"local","model":"configured-model",
             "prompt":"Extract a bounded requirement","input":{"requirement":"{{input.requirement}}"},"responseFields":{"status":"string","needsReview":"boolean"}}
            """);
    }

    private ObjectNode branch() throws Exception {
        return (ObjectNode) json.readTree("""
            {"connectionId":"test","maxRecords":2,"inputs":{"takeLeft":true,"requirement":"Fictional test requirement"},"generators":{},
             "steps":[
              {"key":"join","type":"MAP","values":{"value":"{{steps.prepare.value}}"}},
              {"key":"right","type":"MAP","values":{"value":"right"}},
              {"key":"left","type":"MAP","values":{"value":"left"}},
              {"key":"choose","type":"CONDITION","condition":{"left":"{{input.takeLeft}}","operator":"EQUALS","right":true}},
              {"key":"prepare","type":"MAP","values":{"value":"shared"}}],
             "output":{"value":"{{steps.join.value}}"},
             "graph":{"version":1,"edges":[
              {"source":"start","target":"prepare","port":"next"},
              {"source":"prepare","target":"choose","port":"next"},
              {"source":"choose","target":"left","port":"true"},
              {"source":"choose","target":"right","port":"false"},
              {"source":"left","target":"join","port":"next"},
              {"source":"right","target":"join","port":"next"},
              {"source":"join","target":"output","port":"next"}],"positions":{}}}
            """);
    }
}
