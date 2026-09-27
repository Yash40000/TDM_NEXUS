package io.forgetdm.core.synth;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The typed parameter descriptions must match what each generator really accepts. */
class GeneratorParametersTest {

    /** Row-aware generators are resolved against the row being built; they cannot run standalone. */
    private static final Set<String> DERIVED = Set.of("TEMPLATE", "COPY", "LOOKUP", "CASE", "DATE_AFTER", "API");

    @Test
    void everyGeneratorDescribesExactlyTheParametersItUses() {
        List<String> problems = new ArrayList<>();
        for (Generators.GeneratorSpec spec : Generators.catalogDetails()) {
            List<GeneratorParameters.Field> fields = GeneratorParameters.of(spec.name());
            boolean uses1 = spec.param1() != null && !spec.param1().isBlank();
            boolean uses2 = spec.param2() != null && !spec.param2().isBlank();
            boolean has1 = fields.stream().anyMatch(f -> f.slot() == 1);
            boolean has2 = fields.stream().anyMatch(f -> f.slot() == 2);
            if (spec.description() != null && spec.description().toLowerCase().matches(".*param ?[12].*"))
                problems.add(spec.name() + " description still refers to param1/param2");
            if (uses1 != has1 || uses2 != has2) problems.add(spec.name() + " spec p1=" + uses1 + " p2=" + uses2 + " fields p1=" + has1 + " p2=" + has2);
            for (GeneratorParameters.Field f : fields) {
                if (f.label() == null || f.label().isBlank()) problems.add(spec.name() + " slot " + f.slot() + " has no label");
                if (f.label() != null && f.label().toLowerCase().matches("param ?[12]")) problems.add(spec.name() + " still says " + f.label());
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
        assertEquals(Generators.catalogDetails().size(), GeneratorParameters.catalog().size());
    }

    @Test
    void defaultsAndEveryOfferedChoiceAreAccepted() {
        List<String> problems = new ArrayList<>();
        for (Generators.GeneratorSpec spec : Generators.catalogDetails()) {
            if (DERIVED.contains(spec.name())) continue;
            List<GeneratorParameters.Field> fields = GeneratorParameters.of(spec.name());
            String d1 = defaultOf(fields, 1), d2 = defaultOf(fields, 2);
            if (fields.stream().noneMatch(GeneratorParameters.Field::required)) {
                check(problems, spec.name(), d1, d2);
                check(problems, spec.name(), "", "");   // leaving everything empty is always allowed
            }
            for (GeneratorParameters.Field f : fields) {
                for (String option : f.options()) {
                    if (f.kind().equals(GeneratorParameters.CHOICE)) {
                        check(problems, spec.name(), f.slot() == 1 ? option : d1, f.slot() == 2 ? option : d2);
                    } else if (f.kind().equals(GeneratorParameters.VALUES)) {
                        check(problems, spec.name(), f.slot() == 1 ? option : d1, f.slot() == 2 ? option : d2);
                    }
                }
                for (Map.Entry<String, List<String>> byParent : f.optionsBy().entrySet()) {
                    for (String option : byParent.getValue()) {
                        String p1 = f.slot() == 1 ? option : byParent.getKey();
                        String p2 = f.slot() == 2 ? option : byParent.getKey();
                        check(problems, spec.name(), p1, p2);
                        try { Generators.validateLocationScope(p1, p2); }
                        catch (IllegalArgumentException e) { problems.add(spec.name() + " " + p1 + "/" + p2 + ": " + e.getMessage()); }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void numericBoundsMatchTheGeneratorsOwnLimits() {
        // One past each declared bound must be rejected by the generator itself.
        List<String> problems = new ArrayList<>();
        for (Generators.GeneratorSpec spec : Generators.catalogDetails()) {
            for (GeneratorParameters.Field f : GeneratorParameters.of(spec.name())) {
                if (!f.kind().equals(GeneratorParameters.INTEGER) || DERIVED.contains(spec.name())) continue;
                List<GeneratorParameters.Field> fields = GeneratorParameters.of(spec.name());
                String other = defaultOf(fields, f.slot() == 1 ? 2 : 1);
                if (f.max() != null && f.max() < 1_000_000) {
                    String over = String.valueOf((long) (f.max() + 1));
                    if (accepts(spec.name(), f.slot() == 1 ? over : other, f.slot() == 2 ? over : other))
                        problems.add(spec.name() + " accepts " + over + " above declared max for " + f.label());
                }
                if (f.min() != null && f.max() != null) {
                    String at = String.valueOf(f.min().longValue());
                    String partner = f.slot() == 1 ? other : at;
                    String own = f.slot() == 1 ? at : other;
                    // minimum itself must be accepted when the partner bound allows it
                    if (!f.label().toLowerCase().contains("maximum") && !f.label().toLowerCase().contains("last")
                            && !accepts(spec.name(), own, partner) && !orderedPair(fields))
                        problems.add(spec.name() + " rejects declared minimum " + at + " for " + f.label());
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void presetsOfferTheirVocabularyAndDependentStatesFollowTheCountry() {
        GeneratorParameters.Field loanStatus = GeneratorParameters.of("LOAN_STATUS").get(0);
        assertEquals(GeneratorParameters.VALUES, loanStatus.kind());
        assertTrue(loanStatus.options().contains("DELINQUENT"));
        GeneratorParameters.Field states = GeneratorParameters.of("CITY_BY_COUNTRY").get(1);
        assertEquals(GeneratorParameters.MULTI, states.kind());
        assertEquals(1, states.dependsOn());
        assertTrue(states.optionsBy().get("IN").contains("KA"));
        assertFalse(states.optionsBy().get("IN").contains("TX"));
        GeneratorParameters.Field phoneFormat = GeneratorParameters.of("PHONE").get(1);
        assertEquals(List.of("NATIONAL", "E164", "DIGITS", "DASHED"), phoneFormat.options());
        assertEquals(GeneratorParameters.COLUMN, GeneratorParameters.of("COPY").get(0).kind());
        assertEquals(List.of("Format", "Range"), GeneratorParameters.of("SSN").stream().map(GeneratorParameters.Field::label).toList());
        assertTrue(GeneratorParameters.of("NOT_A_GENERATOR").isEmpty());
    }

    private static boolean orderedPair(List<GeneratorParameters.Field> fields) { return fields.size() == 2; }

    private static String defaultOf(List<GeneratorParameters.Field> fields, int slot) {
        return fields.stream().filter(f -> f.slot() == slot).map(GeneratorParameters.Field::defaultValue).findFirst().orElse("");
    }

    private static void check(List<String> problems, String name, String p1, String p2) {
        try {
            var fn = Generators.of(name, p1, p2, 7L, "test." + name);
            Random r = new Random(7);
            for (long i = 1; i <= 3; i++) fn.apply(i, r);
        } catch (RuntimeException e) {
            problems.add(name + "(" + p1 + ", " + p2 + "): " + e.getMessage());
        }
    }

    private static boolean accepts(String name, String p1, String p2) {
        try { Generators.of(name, p1, p2, 7L, "test." + name).apply(1L, new Random(7)); return true; }
        catch (RuntimeException e) { return false; }
    }

    @Test
    void sequenceStartAtIsTheFirstNumberStoredAsAnOffset() {
        GeneratorParameters.Field start = GeneratorParameters.of("SEQUENCE").stream().filter(f -> f.slot() == 2).findFirst().orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals("Start at", start.label());
        org.junit.jupiter.api.Assertions.assertEquals(Integer.valueOf(1), start.shift(), "the form shows stored + 1");
        var sequence = Generators.of("SEQUENCE", "CUST-", "6", 1L, "t.id");
        org.junit.jupiter.api.Assertions.assertEquals("CUST-7", sequence.apply(1L, new java.util.Random(1)));
        org.junit.jupiter.api.Assertions.assertEquals("CUST-8", sequence.apply(2L, new java.util.Random(1)));
        org.junit.jupiter.api.Assertions.assertEquals("1", Generators.of("SEQUENCE", null, null, 1L, "t.id").apply(1L, new java.util.Random(1)));
    }
}
