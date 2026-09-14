package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowDefinitionValidatorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowConnectionCatalog catalog = mock(FlowConnectionCatalog.class);

    private FlowDefinitionValidator validator() {
        when(catalog.require("test")).thenReturn(new FlowConnectionCatalog.Connection(
                "test", "Test API", "https://api.example.test/approved/v1", null, false, false));
        return new FlowDefinitionValidator(catalog);
    }

    @Test
    void validTemplatedPathsAndTypedQueryScalarsPassWithoutCallingTheApi() throws Exception {
        assertDoesNotThrow(() -> validator().validate("GENERATE", definition()));
    }

    @Test void connectionlessAgentNeedsOneConversationAndCannotEnterARecordBatchFlow() throws Exception {
        ObjectNode definition = agentDefinition();
        assertDoesNotThrow(() -> validator().validate("AGENT",definition));
        verify(catalog,never()).require(anyString());
        assertThrows(ApiException.class, () -> validator().validate("GENERATE",definition));
        assertThrows(ApiException.class, () -> validator().validate("MINE",definition));
        definition.put("maxRecords",2);
        assertThrows(ApiException.class, () -> validator().validate("AGENT",definition));
    }

    @Test void agentToolBindingsAndResponseProjectionsFailClosed() throws Exception {
        ObjectNode definition = agentDefinition(); definition.put("connectionId","test");
        ObjectNode agent = (ObjectNode)definition.path("steps").get(0);
        ObjectNode tool = agent.putArray("tools").addObject().put("key","lookup").put("description","Look up fictional record")
                .put("method","GET").put("path","/customers/{{args.id}}").put("expectedStatus",200);
        tool.putObject("query"); tool.putObject("arguments").put("id","string"); tool.putObject("responseFields").put("name","customer.name");
        assertDoesNotThrow(() -> validator().validate("AGENT",definition));
        tool.put("path","/../admin");
        assertThrows(ApiException.class, () -> validator().validate("AGENT",definition));
        tool.put("path","/customers/{{args.unknown}}");
        assertThrows(ApiException.class, () -> validator().validate("AGENT",definition));
        tool.put("path","/customers/{{steps.assistant.id}}");
        assertThrows(ApiException.class, () -> validator().validate("AGENT",definition));
        tool.put("path","/customers/{{args.id}}").put("method","POST");
        assertThrows(ApiException.class, () -> validator().validate("AGENT",definition));
        agent.put("allowWrites",true);
        assertDoesNotThrow(() -> validator().validate("AGENT",definition));
        ((ObjectNode)tool.path("responseFields")).put("name","customer..name");
        assertThrows(ApiException.class, () -> validator().validate("AGENT",definition));
    }

    @Test void agentInputsRequireDeclaredInputsOrGuaranteedPriorSteps() throws Exception {
        ObjectNode definition = agentDefinition();
        ObjectNode input = (ObjectNode)definition.path("steps").get(0).path("input");
        for (String binding : new String[]{"{{steps.after.summary}}","{{record.name}}","{{generated.name}}","{{input.unknown}}"}) {
            input.put("request",binding);
            assertThrows(ApiException.class, () -> validator().validate("AGENT",definition), binding);
        }
        input.put("request","{{input.request}}");
        assertDoesNotThrow(() -> validator().validate("AGENT",definition));
    }

    private ObjectNode agentDefinition() throws Exception {
        return (ObjectNode)json.readTree("""
            {"maxRecords":1,"inputs":{"request":"Fictional requirement"},"generators":{},
             "steps":[{"key":"assistant","type":"AI_AGENT","providerId":"groq","model":"openai/gpt-oss-20b","prompt":"Analyze fictional requirement",
              "input":{"request":"{{input.request}}"},"responseFields":{"summary":"string","needsReview":"boolean"},"maxIterations":3,"allowWrites":false,"tools":[]},
              {"key":"after","type":"MAP","values":{"summary":"{{steps.assistant.summary}}"}}],
             "output":{"summary":"{{steps.after.summary}}"},"graph":{"version":1,"edges":[
              {"source":"start","target":"assistant","port":"next"},{"source":"assistant","target":"after","port":"next"},
              {"source":"after","target":"output","port":"next"}]}}
            """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/../admin", "/customers/./admin", "/customers//admin", "/%2e%2e/admin",
            "/%252e%252e/admin", "/customers;v=1", "//attacker.test", "/customers?next=other",
            "/customers/{{input.customerId.}}", "/customers/{{input..customerId}}"})
    void unsafeLiteralPathsAreRejectedBeforeAFlowCanRun(String path) throws Exception {
        ObjectNode flow = definition();
        step(flow).put("path", path);
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "null"})
    void staticStructuredOrNullQueryValuesCannotBeSilentlyCoerced(String value) throws Exception {
        ObjectNode flow = definition();
        ((ObjectNode) step(flow).path("query")).set("search", json.readTree(value));
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
    }

    @Test
    void oversizedQueryAndDynamicQueryNamesFailValidation() throws Exception {
        ObjectNode flow = definition();
        ((ObjectNode) step(flow).path("query")).put("search", "x".repeat(4097));
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
        ((ObjectNode) step(flow).path("query")).removeAll().put("{{input.search}}", "value");
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
    }

    @Test
    void paginationParametersCannotBeOverriddenOrShareTheSameName() throws Exception {
        ObjectNode flow = definition();
        ObjectNode pagination = step(flow).putObject("pagination");
        pagination.put("itemsPath", "items").put("nextCursorPath", "nextCursor").put("identityPath", "customerId")
                .put("cursorParam", "cursor").put("pageSizeParam", "limit").put("pageSize", 10).put("maxPages", 5);
        assertDoesNotThrow(() -> validator().validate("MINE", flow));
        ((ObjectNode) step(flow).path("query")).put("cursor", "start-here");
        assertThrows(ApiException.class, () -> validator().validate("MINE", flow));
        ((ObjectNode) step(flow).path("query")).remove("cursor");
        pagination.put("pageSizeParam", "cursor");
        assertThrows(ApiException.class, () -> validator().validate("MINE", flow));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{{input.customerId.}}", "{{input..customerId}}", "{{.input.customerId}}",
            "{{run.id.extra}}", "{{run.startedAt.extra}}", "{{run.other}}", "{{steps.later.customerId}}"})
    void invalidOrUnavailableBindingReferencesAreRejected(String token) {
        assertThrows(ApiException.class, () -> FlowBindings.checkReferences(TextNode.valueOf(token),
                Set.of("read"), Set.of("customerId"), Set.of()));
    }

    @Test
    void bindingsPreserveWholeValueTypesAndRejectContainerInterpolation() throws Exception {
        JsonNode context = json.readTree("{\"input\":{\"count\":3,\"customer\":{\"id\":\"C-1\"}}}");
        assertTrue(FlowBindings.resolve(TextNode.valueOf("{{input.count}}"), context).isInt());
        assertTrue(FlowBindings.resolve(TextNode.valueOf("{{input.customer}}"), context).isObject());
        assertEquals("count=3", FlowBindings.resolve(TextNode.valueOf("count={{input.count}}"), context).asText());
        assertThrows(ApiException.class, () -> FlowBindings.resolve(TextNode.valueOf("customer={{input.customer}}"), context));
        assertThrows(ApiException.class, () -> FlowBindings.at(context, "input.customer."));
        assertThrows(ApiException.class, () -> FlowBindings.at(context, "input..customer"));
    }

    @Test
    void assertionsSupportDefaultEqualityAndExplicitInstantComparison() throws Exception {
        ObjectNode flow = definition();
        var assertions = step(flow).putArray("assertions");
        assertions.addObject().put("path", "id").put("equals", "{{input.customerId}}");
        assertions.addObject().put("path", "active").put("operator", "EQUALS").put("equals", true);
        assertions.addObject().put("path", "createdAt").put("operator", "AT_OR_AFTER").put("equals", "{{run.startedAt}}");
        assertions.addObject().put("path", "createdAt").put("operator", "AT_OR_AFTER").put("equals", "2026-09-01T00:00:00Z");
        assertDoesNotThrow(() -> validator().validate("GENERATE", flow));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"CONTAINS\"", "\"at_or_after\"", "null", "1", "{}", "\"\""})
    void invalidAssertionOperatorsCannotFallBackToEquality(String value) throws Exception {
        ObjectNode flow = definition();
        ObjectNode assertion = step(flow).putArray("assertions").addObject().put("path", "createdAt").put("equals", "2026-09-01T00:00:00Z");
        assertion.set("operator", json.readTree(value));
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"not-a-date\"", "\"2026-09-01\"", "\"2026-09-01T00:00:00\"", "null", "1234", "{}"})
    void dateAssertionsRejectInvalidStaticExpectedValues(String value) throws Exception {
        ObjectNode flow = definition();
        ObjectNode assertion = step(flow).putArray("assertions").addObject().put("path", "createdAt").put("operator", "AT_OR_AFTER");
        assertion.set("equals", json.readTree(value));
        assertThrows(ApiException.class, () -> validator().validate("GENERATE", flow));
    }

    private ObjectNode definition() throws Exception {
        return (ObjectNode) json.readTree("""
                {"connectionId":"test","maxRecords":1,
                 "inputs":{"customerId":"string","search":"string"},"generators":{},
                 "steps":[{"key":"read","label":"Read customer","method":"GET",
                   "path":"/customers/{{input.customerId}}",
                   "query":{"search":"{{input.search}}","active":true,"count":2},
                   "body":null,"expectedStatus":200,"assertions":[]}],
                 "output":{"customerId":"{{steps.read.customerId}}"}}
                """);
    }

    private ObjectNode step(ObjectNode definition) { return (ObjectNode) definition.path("steps").get(0); }
}
