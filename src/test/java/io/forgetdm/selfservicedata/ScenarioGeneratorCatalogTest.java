package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.synth.Generators;
import org.junit.jupiter.api.*;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;
import static io.forgetdm.selfservicedata.ScenarioDataEngineTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioGeneratorCatalogTest {
    private ObjectNode single(String rule, String type, String a, String b) {
        var p = plan(); ((ArrayNode)p.path("fields")).add(field("value", type, rule, a, b, "", false)); return p;
    }
    @Test void everySharedGeneratorIsVisibleAndOnlyExternalDependenciesAreUnavailable() {
        var entries = ScenarioGeneratorCatalog.entries();
        assertTrue(entries.stream().map(ScenarioGeneratorCatalog.Entry::name).toList().containsAll(Generators.catalog()));
        assertEquals(Set.of("API", "LOOKUP"), new HashSet<>(entries.stream().filter(e -> !e.available()).map(ScenarioGeneratorCatalog.Entry::name).toList()));
        assertFalse(ScenarioGeneratorCatalog.modelCatalog().contains("\nAPI ["));
        assertTrue(ScenarioGeneratorCatalog.modelCatalog().contains("CREDIT_CARD_VISA"));
        assertTrue(ScenarioGeneratorCatalog.modelCatalog().contains("PATTERN"));
    }
    @TestFactory Stream<DynamicTest> everyCompatibleSharedGeneratorProducesRepeatableTypedJson() {
        return ScenarioGeneratorCatalog.entries().stream().filter(e -> e.available() && ScenarioGeneratorCatalog.shared(e.name())).map(e -> DynamicTest.dynamicTest(e.name(), () -> {
            String a = "", b = "";
            switch (e.name()) {
                case "PATTERN" -> a = "CC-########";
                case "LITERAL" -> a = "value";
                case "COPY" -> a = "setup.id";
                case "TEMPLATE" -> a = "${setup.id:upper}-${domain}-${rand:A|B}";
                case "CASE" -> { a = "setup.id"; b = "*=READY"; }
                case "DATE_AFTER" -> { a = "anchor"; b = "30"; }
                case "DATE_BETWEEN" -> { a = "2026-01-01"; b = "2026-12-31"; }
            }
            var p = single(e.name(), e.types().get(0), a, b);
            if (e.name().equals("DATE_AFTER")) ((ArrayNode)p.path("fields")).add(field("anchor", "string", "LITERAL", "2026-01-01", "", "", false));
            var first = ScenarioDataEngine.generate(p, "generator-catalog-test", 3);
            assertEquals(3, first.size()); assertTrue(first.get(0).has("value"));
            assertEquals(first, ScenarioDataEngine.generate(p, "generator-catalog-test", 3));
            if (!e.name().equals("NULL")) assertFalse(first.get(0).path("value").isNull());
        }));
    }
    @Test void blockedDependenciesInvalidParametersAndIncompatibleTypesFailBeforeGeneration() {
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("API", "string", "http://localhost/secrets", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("LOOKUP", "string", "customer_id", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("CREDIT_CARD_VISA", "number", "", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("ACCOUNT_NUMBER", "string", "10000000", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("FIRST_NAME", "string", "invalid-locale", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("WEIGHTED", "string", "A:-1|B:2", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("TEMPLATE", "string", "${missing:execute}", ""), true));
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(single("CITY_BY_COUNTRY", "string", "IN", "ZZ"), true));
    }
    @Test void derivedDependenciesAreOrderedAndCyclesAreRejected() {
        var p = single("TEMPLATE", "string", "${copied:lower}-${status}", "");
        ((ArrayNode)p.path("fields")).add(field("copied", "string", "COPY", "setup.id", "", "", false));
        ((ArrayNode)p.path("fields")).add(field("status", "string", "CASE", "copied", "*=ACTIVE", "", false));
        var rows = ScenarioDataEngine.generate(p, "links", 1);
        assertEquals(rows.get(0).at("/setup/id").asText() + "-ACTIVE", rows.get(0).path("value").asText());
        ((ObjectNode)p.path("fields").get(0)).put("generator", "COPY").put("param1", "value");
        assertThrows(ApiException.class, () -> ScenarioDataEngine.validate(p, true));
    }
    @Test void relativeDatesUseFrozenAnchorAndNotTodaysClock() {
        var p = single("DATE_RECENT", "string", "1", ""); p.put("asOfDate", "2001-01-01");
        assertEquals("2001-01-01", ScenarioDataEngine.generate(p, "dates", 1).get(0).path("value").asText());
        ((ObjectNode)p.path("fields").get(4)).put("generator", "TIMESTAMP_RECENT");
        assertEquals("2001-01-01T00:00", ScenarioDataEngine.generate(p, "dates", 1).get(0).path("value").asText());
        ((ObjectNode)p.path("fields").get(4)).put("generator", "DATE_FUTURE");
        assertEquals(LocalDate.of(2001, 1, 2).toString(), ScenarioDataEngine.generate(p, "dates", 1).get(0).path("value").asText());
    }
    @Test void cardsKeepDistinctRowsAndHonorDifferentRunSeeds() {
        var p = single("CREDIT_CARD_VISA", "string", "", ""); ((ObjectNode)p.path("fields").get(4)).put("unique", true);
        var first = ScenarioDataEngine.generate(p, "cards-1", 50);
        Set<String> numbers = new HashSet<>(); first.forEach(r -> { String card = r.path("value").asText(); assertEquals(16, card.length()); assertTrue(card.startsWith("4")); numbers.add(card); });
        assertEquals(50, numbers.size());
        assertNotEquals(first.get(0).path("value"), ScenarioDataEngine.generate(p, "cards-2", 50).get(0).path("value"));
    }
    @Test void previouslyDelegatedGeneratorValuesRemainCompatibleWithSavedV1Receipts() {
        for (String name : List.of("UUID", "FULL_NAME", "EMAIL", "ALPHANUMERIC")) {
            String param = name.equals("ALPHANUMERIC") ? "12" : "";
            var p = single(name, "string", param, "");
            var rows = ScenarioDataEngine.generate(p, "legacy", 5);
            for (int row = 0; row < 5; row++) {
                var random = new Random(Long.parseUnsignedLong(ScenarioDataEngine.hash("legacy|value|" + row).substring(0, 16), 16));
                String oldValue = Generators.of(name, param, "").apply((long)row + 1, random);
                assertEquals(oldValue, rows.get(row).path("value").asText(), name);
            }
        }
    }
    @Test void matchingCountryLocationFieldsShareOneSelection() {
        var p = single("CITY_BY_COUNTRY", "string", "IN", "MH");
        ((ArrayNode)p.path("fields")).add(field("state", "string", "STATE_BY_COUNTRY", "IN", "MH", "", false));
        ((ArrayNode)p.path("fields")).add(field("postal", "string", "POSTAL_BY_COUNTRY", "IN", "MH", "", false));
        for (var row : ScenarioDataEngine.generate(p, "locations", 50)) {
            assertEquals("MH", row.path("state").asText());
            assertEquals(row.path("value").asText().equals("Mumbai") ? "400001" : "411001", row.path("postal").asText());
        }
    }
    @Test void expandedCatalogRetainsEveryAvailableNameWithinPlanningBudget() {
        String model = ScenarioGeneratorCatalog.modelCatalog();
        assertTrue(model.length() < 10000, "Leave space for user requirements and metadata; length=" + model.length());
        for (var e : ScenarioGeneratorCatalog.entries()) if(e.available()) assertTrue(model.contains(e.name()),e.name());
        assertEquals("PRESET",ScenarioGeneratorCatalog.entries().stream().filter(e->e.name().equals("LOAN_STATUS")).findFirst().orElseThrow().kind());
        assertEquals("ALIAS",ScenarioGeneratorCatalog.entries().stream().filter(e->e.name().equals("PHONE_US")).findFirst().orElseThrow().kind());
    }
}
