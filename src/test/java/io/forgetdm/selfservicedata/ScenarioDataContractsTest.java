package io.forgetdm.selfservicedata;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioDataContractsTest {
    final ObjectMapper json = new ObjectMapper();
    ObjectNode schema() throws Exception { return (ObjectNode)json.readTree("""
        {"type":"object","additionalProperties":false,"required":["id","items"],"properties":{
          "id":{"type":"string","format":"uuid"},
          "items":{"type":"array","minItems":2,"maxItems":3,"items":{"type":"object","properties":{
            "amount":{"type":"number","minimum":10,"maximum":20},"status":{"type":"string","enum":["FAILED"]}
          }}}}}
        """); }
    @Test void nestedArraysAndConstraintsGenerateValidPayloads() throws Exception {
        var plan = ScenarioDataContracts.compile(new ScenarioDataContracts.Import("Contract", "Contract example", 10, schema(), null, null));
        var rows = ScenarioDataEngine.generate(plan, "contract-test", 10);
        assertEquals(10, rows.size());
        rows.forEach(row -> { assertEquals(2, row.path("items").size()); assertEquals("FAILED", row.path("items").get(0).path("status").asText()); });
        ((ObjectNode)plan.path("fields").get(1)).put("param1", "25").put("param2", "25");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(plan, "x", 1));
    }
    @Test void openApiLocalRefsAreResolvedAndRemoteRefsAreRejected() throws Exception {
        ObjectNode doc = json.createObjectNode().put("openapi", "3.0.3");
        doc.putObject("components").putObject("schemas").set("Payment", schema());
        doc.putObject("paths").putObject("/payments").putObject("post").putObject("requestBody").putObject("content").putObject("application/json").putObject("schema").put("$ref", "#/components/schemas/Payment");
        assertFalse(ScenarioDataContracts.compile(new ScenarioDataContracts.Import("API", "API test", 5, doc, "/payments", "post")).path("fields").isEmpty());
        ((ObjectNode)doc.at("/paths/~1payments/post/requestBody/content/application~1json/schema")).put("$ref", "https://external/schema");
        assertThrows(ApiException.class, () -> ScenarioDataContracts.compile(new ScenarioDataContracts.Import("API", "API test", 5, doc, "/payments", "post")));
    }
    @Test void unsupportedConstraintsAreNotSilentlyDropped() throws Exception {
        var s = schema(); ((ObjectNode)s.path("properties").path("id")).put("pattern", ".*");
        assertThrows(ApiException.class, () -> ScenarioDataContracts.compile(new ScenarioDataContracts.Import("Test", "Test", 1, s, null, null)));
    }
    @Test void conflictingArrayObjectPathsRejectedBeforeExecution() {
        var p = ScenarioDataEngineTest.plan();
        ((ArrayNode)p.path("fields")).add(ScenarioDataEngineTest.field("a[0].x", "string", "UUID", "", "", "", false));
        ((ArrayNode)p.path("fields")).add(ScenarioDataEngineTest.field("a.x", "string", "UUID", "", "", "", false));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
    @Test void savedContractReferencesCannotBypassRuntimeValidation() throws Exception {
        var p = ScenarioDataEngineTest.plan();
        p.set("contract", json.readTree("""
          {"type":"object","properties":{"setup":{"$ref":"#/$defs/setup"}},"$defs":{
          "setup":{"type":"object","properties":{"balance":{"type":"number","maximum":1}}}}}
          """));
        var normalized = ScenarioDataEngine.validate(p, true);
        assertEquals("object", normalized.path("contract").path("properties").path("setup").path("type").asText());
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(normalized, "seed", 1));
    }
    @Test void zeroLengthStringsAreValidAndStable() throws Exception {
        var s = json.readTree("{\"type\":\"object\",\"properties\":{\"empty\":{\"type\":\"string\",\"maxLength\":0}}}");
        var p = ScenarioDataContracts.compile(new ScenarioDataContracts.Import("Empty", "Empty field", 1, s, null, null));
        assertEquals("", ScenarioDataEngine.generate(p, "seed", 1).get(0).path("empty").asText());
    }
}
