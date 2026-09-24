package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioDataEngineTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static ObjectNode plan() {
        ObjectNode p = JSON.createObjectNode();
        p.put("name", "Insufficient funds"); p.put("scenario", "Generate synthetic payment payloads only");
        p.put("count", 50); p.put("asOfDate", "2026-09-23");
        p.putArray("fields").add(field("setup.id", "string", "UUID", "", "", "", true))
                .add(field("setup.balance", "number", "LITERAL", "100", "", "", false))
                .add(field("request.id", "string", "REFERENCE", "", "", "setup.id", false))
                .add(field("request.amount", "number", "NUMBER_OFFSET", "50", "", "setup.balance", false));
        p.putArray("checks").addObject().put("left", "request.amount").put("operator", "GT").put("rightField", "setup.balance").putNull("value");
        p.putArray("questions"); p.putArray("assumptions").add("Application prerequisites are not created");
        return p;
    }
    static ObjectNode field(String path, String type, String rule, String a, String b, String ref, boolean unique) {
        return JSON.createObjectNode().put("path", path).put("type", type).put("generator", rule).put("param1", a).put("param2", b).put("reference", ref).put("unique", unique);
    }
    @Test void exactCountNestedJsonAndRelationships() {
        var rows = ScenarioDataEngine.generate(plan(), "test", 50);
        assertEquals(50, rows.size());
        for (var row : rows) {
            assertEquals(row.at("/setup/id"), row.at("/request/id"));
            assertEquals(150, row.at("/request/amount").intValue());
            assertEquals(2, row.size());
        }
    }
    @Test void repeatableSeedsAndFreshValues() {
        var first = ScenarioDataEngine.generate(plan(), "seed-a", 10);
        assertEquals(first, ScenarioDataEngine.generate(plan(), "seed-a", 10));
        assertNotEquals(first, ScenarioDataEngine.generate(plan(), "seed-b", 10));
    }
    @Test void uniquenessFailureReturnsNoPartialResult() {
        var p = plan(); ((ArrayNode)p.path("fields")).add(field("status", "string", "LITERAL", "ACTIVE", "", "", true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(p, "x", 50));
    }
    @Test void rejectsArbitraryCodeNetworkAndUnknownProperties() {
        for (String rule : new String[]{"API", "SQL", "JAVASCRIPT", "PYTHON", "PATTERN"}) {
            var p = plan(); ((ObjectNode)p.path("fields").get(0)).put("generator", rule);
            assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
        }
        var p = plan(); p.put("sql", "select 1"); assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
    @Test void rejectsCyclesMissingReferencesAndOverlappingPaths() {
        var p = plan(); ((ArrayNode)p.path("fields")).add(field("setup", "string", "LITERAL", "bad", "", "", false));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
        var missing = plan(); ((ObjectNode)missing.path("fields").get(2)).put("reference", "missing");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(missing, true));
        var cycle = plan(); ((ObjectNode)cycle.path("fields").get(0)).put("generator", "REFERENCE").put("reference", "request.id");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(cycle, true));
    }
    @Test void forwardReferencesAreResolved() {
        var p = plan(); var fields = (ArrayNode)p.path("fields"); var first = fields.remove(0); fields.add(first);
        assertEquals(50, ScenarioDataEngine.generate(p, "seed", 50).size());
    }
    @Test void refusesOpenQuestionsAndFailedAssertions() {
        var p = plan(); ((ArrayNode)p.path("questions")).add("Which API contract?");
        assertDoesNotThrow(() -> ScenarioDataEngine.validate(p, false));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(p, "x", 1));
        var q = plan(); ((ObjectNode)q.path("checks").get(0)).put("operator", "LT");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(q, "x", 1));
    }
    @Test void allowsClarificationWithoutInventedFields() {
        var p = plan(); p.putArray("fields"); p.putArray("checks"); ((ArrayNode)p.path("questions")).add("Which existing database?");
        assertDoesNotThrow(() -> ScenarioDataEngine.validate(p, false));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
    @Test void dateOffsetsUseFrozenAnchorAndNumericBoundsAreEnforced() {
        var p = plan(); ((ArrayNode)p.path("fields")).add(field("date", "string", "DATE_OFFSET", "-7", "-1", "", false));
        for (var row : ScenarioDataEngine.generate(p, "date-seed", 50)) {
            var date = java.time.LocalDate.parse(row.path("date").asText());
            assertFalse(date.isBefore(java.time.LocalDate.of(2026, 9, 16)));
            assertFalse(date.isAfter(java.time.LocalDate.of(2026, 9, 22)));
        }
        ((ArrayNode)p.path("fields")).add(field("number", "integer", "INTEGER", "2", "1", "", false));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
    @Test void typedValuesAndCountLimits() {
        var p = plan(); ((ArrayNode)p.path("fields")).add(field("flag", "boolean", "CHOICE", "true|false", "", "", false));
        assertTrue(ScenarioDataEngine.generate(p, "x", 1).get(0).path("flag").isBoolean());
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(p, "x", 51));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.generate(p, "x", 0));
        ((ObjectNode)p.path("fields").get(4)).put("param1", "yes");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
    @Test void missingAndWronglyTypedAssertionsRejected() {
        var p = plan(); ((ObjectNode)p.path("checks").get(0)).put("rightField", "").put("value", "150");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
}
