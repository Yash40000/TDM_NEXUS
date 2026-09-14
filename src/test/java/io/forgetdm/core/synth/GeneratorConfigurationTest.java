package io.forgetdm.core.synth;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class GeneratorConfigurationTest {
    @Test
    void ibanMatchesCountryStructureAndIndependentMod97Verification() {
        Map<String, String> formats = Map.of(
                "DE", "DE[0-9]{20}",
                "GB", "GB[0-9]{2}[A-Z]{4}[0-9]{14}",
                "NL", "NL[0-9]{2}[A-Z]{4}[0-9]{10}");
        formats.forEach((country, shape) -> {
            for (String iban : samples("IBAN", country, "COMPACT", 711L, 100)) {
                assertTrue(iban.matches(shape), country + " country structure");
                assertEquals(BigInteger.ONE, ibanRemainder(iban), country + " mod-97 checksum");
            }
        });
    }

    @Test
    void spacedIbanIsOnlyAPresentationChangeAndDefaultsStayExplicit() {
        for (String country : List.of("DE", "GB", "NL")) {
            List<String> compact = samples("IBAN", country, "COMPACT", 91L, 20);
            List<String> spaced = samples("IBAN", country.toLowerCase(), " spaced ", 91L, 20);
            for (int index = 0; index < compact.size(); index++) {
                assertEquals(compact.get(index), spaced.get(index).replace(" ", ""));
                assertTrue(spaced.get(index).matches("[A-Z0-9]{4}( [A-Z0-9]{4})* [A-Z0-9]{2}"));
                assertEquals(BigInteger.ONE, ibanRemainder(spaced.get(index)));
            }
        }
        assertEquals(samples("IBAN", "DE", "COMPACT", 42L, 5), samples("IBAN", null, null, 42L, 5));
        assertTrue(Generators.catalog().contains("IBAN_LIKE"), "Keep the legacy shape-only generator available");
        assertTrue(samples("IBAN_LIKE", null, null, 42L, 1).get(0).matches("DE[0-9]{20}"));
    }

    @Test
    void newIbanAndPatternGeneratorsRepeatForTheSameRandomStream() {
        assertEquals(samples("IBAN", "GB", null, 417L, 20), samples("IBAN", "GB", null, 417L, 20));
        assertNotEquals(samples("IBAN", "GB", null, 417L, 20), samples("IBAN", "GB", null, 418L, 20));
        assertEquals(samples("PATTERN", "CC-AAAA-########", null, 417L, 20),
                samples("PATTERN", "CC-AAAA-########", null, 417L, 20));
        assertNotEquals(samples("PATTERN", "CC-AAAA-########", null, 417L, 20),
                samples("PATTERN", "CC-AAAA-########", null, 418L, 20));
    }

    @Test
    void patternSupportsEscapedLiteralsAndDocumentedCharacterClassesOnly() {
        for (String value : samples("PATTERN", "\\A\\a\\#\\*\\\\-Aa##*", null, 5L, 100)) {
            assertTrue(value.startsWith("Aa#*\\-"));
            assertTrue(value.substring(6).matches("[A-Z][a-z][0-9]{2}[A-Za-z0-9]"));
        }
        assertEquals("[0-9]{8}", samples("PATTERN", "[0-9]{8}", null, 5L, 1).get(0),
                "The bounded template must not pretend to interpret arbitrary regular expressions");
    }

    @Test
    void patternBoundsAreMeasuredInUnicodeCodePoints() {
        String template = "😀".repeat(1024);
        String value = samples("PATTERN", template, null, 1L, 1).get(0);
        assertEquals(1024, value.codePointCount(0, value.length()));
        assertEquals(template, value);
        assertThrows(IllegalArgumentException.class, () -> PatternGenerator.compile("#".repeat(1025)));
        assertThrows(IllegalArgumentException.class, () -> PatternGenerator.compile("😀".repeat(1025)));
    }

    @Test
    void patternRejectsMissingTemplatesControlCharactersAndUnfinishedEscapes() {
        for (String template : new String[] { null, "", " ", "CC-\\", "CC-\n##", "CC-\t##", "CC-\u0000##" }) {
            assertThrows(IllegalArgumentException.class, () -> PatternGenerator.compile(template));
            assertThrows(IllegalArgumentException.class, () -> Generators.of("PATTERN", template, null));
        }
    }

    @Test
    void configurationAndRuntimeFactoryRejectMalformedParametersConsistently() {
        List<Config> invalid = List.of(
                new Config("INT_RANGE", "x", "10"),
                new Config("INT_RANGE", "10", "1"),
                new Config("INT_RANGE", "-2147483649", "1"),
                new Config("DECIMAL_RANGE", "NaN", "10"),
                new Config("DECIMAL_RANGE", "0", "Infinity"),
                new Config("DECIMAL_RANGE", "-1e308", "1e308"),
                new Config("NORMAL_INT", "oops", "1"),
                new Config("NORMAL_INT", "1e20", "0"),
                new Config("NORMAL_DECIMAL", "0", "-1"),
                new Config("NORMAL_DECIMAL", "0", "NaN"),
                new Config("LATITUDE", "-91", "90"),
                new Config("LONGITUDE", "-180", "181"),
                new Config("CURRENCY_USD", "0", null),
                new Config("BOOLEAN_WEIGHTED", "101", null),
                new Config("ALPHA", "0", null),
                new Config("ALPHANUMERIC", "4097", null),
                new Config("NUMERIC_STRING", "-1", null),
                new Config("ACCOUNT_NUMBER", "long", null),
                new Config("PADDED_SEQUENCE", "4097", "ACC-"),
                new Config("DATE_RECENT", "0", null),
                new Config("DATE_BETWEEN", "2023-02-29", "2024-02-29"),
                new Config("DATE_BETWEEN", "2025-01-01", "2024-01-01"),
                new Config("SEQUENCE", "ID-", "-1"),
                new Config("SEQUENCE", "ID-", "start"),
                new Config("ENUM", "A||B", null),
                new Config("STATUS", "A|", null),
                new Config("COPY", null, null),
                new Config("LOOKUP", "", null),
                new Config("TEMPLATE", "", null),
                new Config("DATE_AFTER", "created_at", "-1"),
                new Config("CASE", "status", "A=1|A=2"),
                new Config("CASE", "status", "not-a-mapping"),
                new Config("CASE", "status", " =replacement"),
                new Config("IBAN", "US", null),
                new Config("IBAN", "DE", "DASHED"));
        for (Config config : invalid) {
            assertThrows(IllegalArgumentException.class,
                    () -> GeneratorConfiguration.validate(config.name(), config.param1(), config.param2()), config.name());
            assertThrows(IllegalArgumentException.class,
                    () -> Generators.of(config.name(), config.param1(), config.param2()), config.name());
        }
    }

    @Test
    void weightsRejectImpossibleAmbiguousOrOverflowingSpecifications() {
        for (String weights : List.of("A", "A:0|B:0", "A:-1|B:2", "A:x", "A:1.5", "A:1|A:2",
                " :1", "A:1|", "A:1:2", "A:2147483647|B:1", "A:2147483648")) {
            assertThrows(IllegalArgumentException.class, () -> Generators.of("WEIGHTED", weights, null), weights);
            assertThrows(IllegalArgumentException.class, () -> Generators.of("GENDER_WEIGHTED", weights, null), weights);
        }
    }

    @Test
    void normalSamplesRejectOverflowInsteadOfWrappingOrEmittingInfinity() {
        var positiveOverflow = Generators.of("NORMAL_INT", String.valueOf(Integer.MAX_VALUE), "1");
        var negativeOverflow = Generators.of("NORMAL_INT", String.valueOf(Integer.MIN_VALUE), "1");
        var nonfiniteDecimal = Generators.of("NORMAL_DECIMAL", "1e308", "1e308");
        assertThrows(IllegalArgumentException.class, () -> positiveOverflow.apply(1L, fixedGaussian(2.0)));
        assertThrows(IllegalArgumentException.class, () -> negativeOverflow.apply(1L, fixedGaussian(-2.0)));
        assertThrows(IllegalArgumentException.class, () -> nonfiniteDecimal.apply(1L, fixedGaussian(2.0)));
    }

    @Test
    void finiteNormalSamplesKeepLegacySeededValues() {
        List<String> integers = samples("NORMAL_INT", "100", "15", 81L, 100);
        List<String> decimals = samples("NORMAL_DECIMAL", "100", "15", 81L, 100);
        Random reference = new Random(81L);
        for (int index = 0; index < integers.size(); index++) {
            double value = 100 + reference.nextGaussian() * 15;
            assertEquals(String.valueOf((int) Math.round(value)), integers.get(index));
            assertEquals(String.format(Locale.US, "%.2f", value), decimals.get(index));
        }
    }

    @Test
    void decimalRangesRetainTwoPlaceRoundingWithStrictContainmentForCentAlignedBounds() {
        assertEquals(List.of("0.00"), samples("DECIMAL_RANGE", "0.001", "0.002", 12L, 1),
                "Preserve existing rounding behavior; descriptors must not promise sub-cent containment");
        for (String value : samples("DECIMAL_RANGE", "1.01", "2.99", 21L, 200)) {
            BigDecimal amount = new BigDecimal(value);
            assertTrue(amount.compareTo(new BigDecimal("1.01")) >= 0);
            assertTrue(amount.compareTo(new BigDecimal("2.99")) <= 0);
            assertEquals(2, amount.scale());
        }
    }

    @Test
    void weightsKeepExistingSeededRandomSequenceAndExcludeZeroWeightValues() {
        String weights = "ACTIVE:80|DORMANT:15|CLOSED:5|NEVER:0";
        List<String> actual = samples("WEIGHTED", weights, null, 912L, 200);
        Random reference = new Random(912L);
        for (String value : actual) {
            int pick = reference.nextInt(100);
            assertEquals(pick < 80 ? "ACTIVE" : pick < 95 ? "DORMANT" : "CLOSED", value,
                    "Factory precompilation must not change valid legacy random-stream output");
        }
        assertEquals(actual, samples("WEIGHTED", weights, null, 912L, 200));
        assertEquals(List.of("ONLY", "ONLY", "ONLY"), samples("WEIGHTED", "NEVER:0|ONLY:2147483647", null, 1L, 3));
        assertEquals(List.of("A", "A", "A"), samples("WEIGHTED", null, null, 1L, 3));
    }

    @Test
    void fullIntegerRangeIncludesBothSignsWithoutOverflowOrDegenerateOutput() {
        List<String> actual = samples("INT_RANGE", String.valueOf(Integer.MIN_VALUE), String.valueOf(Integer.MAX_VALUE), 881L, 500);
        Set<Integer> values = new HashSet<>();
        for (String value : actual) values.add(Integer.valueOf(value));
        assertTrue(values.stream().anyMatch(value -> value < 0));
        assertTrue(values.stream().anyMatch(value -> value >= 0));
        assertTrue(values.size() > 490, "Overflow must not collapse the whole integer domain to one endpoint");
        assertEquals(List.of(String.valueOf(Integer.MIN_VALUE)),
                samples("INT_RANGE", String.valueOf(Integer.MIN_VALUE), String.valueOf(Integer.MIN_VALUE), 1L, 1));
        assertEquals(List.of(String.valueOf(Integer.MAX_VALUE)),
                samples("INT_RANGE", String.valueOf(Integer.MAX_VALUE), String.valueOf(Integer.MAX_VALUE), 1L, 1));
    }

    @Test
    void ordinaryIntegerRangeKeepsValidLegacySeededOutput() {
        List<String> values = samples("INT_RANGE", "10", "20", 19L, 100);
        Random reference = new Random(19L);
        for (String value : values) assertEquals(String.valueOf(10 + reference.nextInt(11)), value);
        assertEquals(values, samples(" int_range ", "10", "20", 19L, 100));
    }

    @Test
    void catalogueEntriesHaveRuntimeImplementationsAndExplicitContextRequirements() {
        Set<String> names = new HashSet<>(Generators.catalog());
        assertEquals(Generators.catalog().size(), names.size(), "Catalogue names must be unique");
        assertTrue(names.containsAll(Set.of("IBAN", "IBAN_LIKE", "PATTERN", "INT_RANGE", "DECIMAL_RANGE")));
        Set<String> contextRequired = Set.of("API", "COPY", "LOOKUP", "TEMPLATE", "CASE", "DATE_AFTER");
        for (Generators.GeneratorSpec spec : Generators.catalogDetails()) {
            String p1 = switch (spec.name()) {
                case "PATTERN" -> "CC-########";
                case "COPY", "LOOKUP" -> "customer_name";
                case "DATE_AFTER" -> "opened_on";
                case "CASE" -> "status";
                case "TEMPLATE" -> "${customer_name}";
                default -> null;
            };
            String p2 = "CASE".equals(spec.name()) ? "ACTIVE=Y|*=N" : null;
            BiFunction<Long, Random, String> generator = assertDoesNotThrow(
                    () -> Generators.of(spec.name(), p1, p2, 1L, "catalogue." + spec.name()), spec.name());
            String output = assertDoesNotThrow(() -> generator.apply(1L, new Random(1L)), spec.name());
            if (contextRequired.contains(spec.name()) || "NULL".equals(spec.name())) {
                assertNull(output, spec.name() + " must not fabricate scalar context during preview");
            } else {
                assertNotNull(output, spec.name());
                assertFalse(output.startsWith("GEN("), spec.name() + " returned a placeholder instead of data");
            }
        }
    }

    @Test
    void unknownNamesFailClosedInsteadOfProducingPlaceholderRecords() {
        for (String name : new String[] { null, "", "MISSPELLED_GENERATOR" }) {
            assertThrows(IllegalArgumentException.class, () -> GeneratorConfiguration.validate(name, null, null));
            assertThrows(IllegalArgumentException.class, () -> Generators.of(name, null, null));
        }
    }

    private static List<String> samples(String name, String param1, String param2, long seed, int count) {
        var generator = Generators.of(name, param1, param2, seed, "configuration-test." + name);
        Random random = new Random(seed);
        List<String> values = new ArrayList<>();
        for (long row = 1; row <= count; row++) values.add(generator.apply(row, random));
        return values;
    }

    private static Random fixedGaussian(double value) {
        return new Random(1L) {
            @Override public double nextGaussian() { return value; }
        };
    }

    /** Independent whole-number remainder calculation, not the engine's streaming checksum routine. */
    private static BigInteger ibanRemainder(String value) {
        String compact = value.replace(" ", "");
        String rearranged = compact.substring(4) + compact.substring(0, 4);
        StringBuilder digits = new StringBuilder();
        for (char letter : rearranged.toCharArray()) {
            if (letter >= 'A' && letter <= 'Z') digits.append(letter - 'A' + 10);
            else digits.append(letter);
        }
        return new BigInteger(digits.toString()).mod(BigInteger.valueOf(97));
    }

    private record Config(String name, String param1, String param2) { }
}
