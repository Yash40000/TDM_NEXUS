package io.forgetdm.core;

import io.forgetdm.core.synth.Generators;
import io.forgetdm.core.util.Luhn;
import io.forgetdm.core.util.SeedLists;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GeneratorsTest {
    @Test void allCardNetworksAreLuhnValidAndCollisionFree() {
        assertUniqueCards("CREDIT_CARD_VISA", 16, value -> value.startsWith("4"));
        assertUniqueCards("CREDIT_CARD_MC", 16, value -> value.matches("5[1-5].*"));
        assertUniqueCards("CREDIT_CARD_AMEX", 15, value -> value.startsWith("34") || value.startsWith("37"));
        assertUniqueCards("CREDIT_CARD_DISCOVER", 16, value -> value.startsWith("6011"));
        assertUniqueCards("CREDIT_CARD_JCB", 16, value -> value.startsWith("35"));
        assertUniqueCards("CREDIT_CARD_DINERS", 14, value -> value.startsWith("36") || value.startsWith("38"));
        assertUniqueCards("CREDIT_CARD_UNIONPAY", 16, value -> value.startsWith("62"));
    }

    @Test void cardCapacityMatchesEverySupportedNetworkAndRejectsOverflow() {
        assertEquals(100_000_000_000_000L, Generators.cardCapacity("CREDIT_CARD_VISA"));
        assertEquals(50_000_000_000_000L, Generators.cardCapacity("CREDIT_CARD_MC"));
        assertEquals(2_000_000_000_000L, Generators.cardCapacity("CREDIT_CARD_AMEX"));
        assertEquals(100_000_000_000L, Generators.cardCapacity("CREDIT_CARD_DISCOVER"));
        assertEquals(10_000_000_000_000L, Generators.cardCapacity("CREDIT_CARD_JCB"));
        assertEquals(200_000_000_000L, Generators.cardCapacity("CREDIT_CARD_DINERS"));
        assertEquals(10_000_000_000_000L, Generators.cardCapacity("CREDIT_CARD_UNIONPAY"));
        assertEquals(0L, Generators.cardCapacity("EMAIL"));
        assertEquals(16, Generators.cardLength("CREDIT_CARD_VISA"));
        assertEquals(16, Generators.cardLength("CREDIT_CARD_MC"));
        assertEquals(15, Generators.cardLength("CREDIT_CARD_AMEX"));
        assertEquals(16, Generators.cardLength("CREDIT_CARD_DISCOVER"));
        assertEquals(16, Generators.cardLength("CREDIT_CARD_JCB"));
        assertEquals(14, Generators.cardLength("CREDIT_CARD_DINERS"));
        assertEquals(16, Generators.cardLength("CREDIT_CARD_UNIONPAY"));

        var amex = Generators.of("CREDIT_CARD_AMEX", null, null, 42L, "cards.pan");
        assertThrows(IllegalArgumentException.class,
                () -> amex.apply(Generators.cardCapacity("CREDIT_CARD_AMEX") + 1, new Random(1)));
    }

    @Test void cardGenerationReplaysAcrossWorkersAndChangesWithSeed() {
        var workerOne = Generators.of("CREDIT_CARD_VISA", null, null, 42L, "cards.pan");
        var workerTwo = Generators.of("CREDIT_CARD_VISA", null, null, 42L, "cards.pan");
        var otherSeed = Generators.of("CREDIT_CARD_VISA", null, null, 43L, "cards.pan");

        Set<String> partitioned = new HashSet<>();
        for (long row = 1; row <= 10_000; row++) {
            String firstAttempt = (row <= 5_000 ? workerOne : workerTwo).apply(row, new Random(row));
            String retry = workerTwo.apply(row, new Random(999_999L - row));
            assertEquals(firstAttempt, retry, "row " + row);
            assertTrue(partitioned.add(firstAttempt), "duplicate at row " + row);
        }
        assertNotEquals(workerOne.apply(1L, new Random(1)), otherSeed.apply(1L, new Random(1)));
    }

    private static void assertUniqueCards(String generator, int length,
                                          java.util.function.Predicate<String> prefixCheck) {
        var fn = Generators.of(generator, null, null, 987_654_321L, "payment_cards.pan");
        Set<String> values = new HashSet<>();
        for (long row = 1; row <= 100_000; row++) {
            String card = fn.apply(row, new Random(row));
            assertEquals(length, card.length(), card);
            assertTrue(prefixCheck.test(card), card);
            assertTrue(Luhn.isValid(card), card);
            assertTrue(values.add(card), "duplicate " + card + " at row " + row);
        }
    }
    @Test void intRangeRespectsBounds() {
        Random r = new Random(7);
        for (long i = 0; i < 100; i++) {
            int v = Integer.parseInt(Generators.of("INT_RANGE", "10", "20").apply(i, r));
            assertTrue(v >= 10 && v <= 20);
        }
    }
    @Test void sameSeedSameData() {
        String a = Generators.of("FULL_NAME", null, null).apply(1L, new Random(99));
        String b = Generators.of("FULL_NAME", null, null).apply(1L, new Random(99));
        assertEquals(a, b);
    }

    @Test void sequenceSupportsAnInternalNumericStartOffsetWithoutChangingLegacyOutput() {
        assertEquals("ACC-1", Generators.of("SEQUENCE", "ACC-", null)
                .apply(1L, new Random(7)));
        assertEquals("ACC-1", Generators.of("SEQUENCE", "ACC-", "")
                .apply(1L, new Random(7)));
        assertEquals("ACC-1001", Generators.of("SEQUENCE", "ACC-", "1000")
                .apply(1L, new Random(7)));
        assertEquals("ACC-2001", Generators.of("SEQUENCE", "ACC-", null,
                        1L, "accounts.account_id", 2000L)
                .apply(1L, new Random(7)));
    }

    @Test void paddedSequenceSupportsAFrozenAppendOffsetWithoutChangingItsWidthOrPrefix() {
        var append = Generators.of("PADDED_SEQUENCE", "9", "TST-",
                1L, "customers.tax_identifier", 1_000L);

        assertEquals("TST-000001001", append.apply(1L, new Random(7)));
        assertEquals("TST-000001002", append.apply(2L, new Random(99)));
        assertEquals("TST-000000001", Generators.of("PADDED_SEQUENCE", "9", "TST-")
                .apply(1L, new Random(7)));
    }

    @Test void phoneGeneratorNameProducesSafePhoneInsteadOfFallbackText() {
        var phone = Generators.of("PHONE", null, null, 42L, "customers.phone");
        String value = phone.apply(1L, new Random(7));

        assertFalse(value.startsWith("GEN("), value);
        assertTrue(value.matches("\\([2-9]\\d{2}\\) 555-01\\d{2}"), value);
        assertEquals(value, phone.apply(1L, new Random(999)), "retry must replay by row index");
    }

    @Test void phoneGeneratorSupportsLegacyAliasFormatsAndLargeUniqueBatches() {
        var phone = Generators.of("PHONE_US", null, null, 77L, "customers.phone");
        Set<String> values = new HashSet<>();
        for (long row = 1; row <= 50_000; row++) {
            String value = phone.apply(row, new Random(row));
            assertTrue(value.matches("\\([2-9]\\d{2}\\) 555-01\\d{2}"), value);
            assertTrue(values.add(value), "duplicate " + value + " at row " + row);
        }

        assertTrue(Generators.of("PHONE", "415", "E164", 1L, "phone")
                .apply(1L, new Random()).matches("\\+141555501\\d{2}"));
        assertTrue(Generators.of("PHONE", "415", "DIGITS", 1L, "phone")
                .apply(1L, new Random()).matches("41555501\\d{2}"));
        assertTrue(Generators.of("PHONE", "415", "DASHED", 1L, "phone")
                .apply(1L, new Random()).matches("415-555-01\\d{2}"));
    }

    @Test void expandedNameCatalogHasGenRocketScaleCombinatorics() {
        assertTrue(Generators.fullNameSpace(null, null) >= 40_000_000L);
        assertTrue(Generators.fullNameSpace("US", "M") >= 40_000_000L);
        assertTrue(Generators.fullNameSpace("IN", "F") >= 40_000_000L);
    }

    @Test void expandedFullNamesAvoidTinyDictionaryRepeatPressure() {
        var gen = Generators.of("FULL_NAME", null, null);
        Random rng = new Random(123);
        Set<String> values = new HashSet<>();
        for (long i = 1; i <= 10_000; i++) values.add(gen.apply(i, rng));
        assertTrue(values.size() > 9_800, "distinct names: " + values.size());
    }

    @Test void genderAndLocaleAwareNameGeneratorsAreDistinctAndSeeded() {
        String male = Generators.of("MALE_FIRST_NAME", "IN", null).apply(1L, new Random(7));
        String female = Generators.of("FEMALE_FIRST_NAME", "IN", null).apply(1L, new Random(7));
        assertNotEquals(male, female);

        String inName = Generators.of("FULL_NAME_BY_LOCALE", "IN", "F").apply(1L, new Random(11));
        String usName = Generators.of("FULL_NAME_BY_LOCALE", "US", "F").apply(1L, new Random(11));
        assertNotEquals(inName, usName);
        assertEquals(inName, Generators.of("FULL_NAME_BY_LOCALE", "IN", "F").apply(1L, new Random(11)));
    }

    @Test void catalogIncludesEnterpriseGeneratorBreadth() {
        assertTrue(Generators.catalog().size() >= 50);
        assertTrue(Generators.catalog().contains("ACCOUNT_NUMBER"));
        assertTrue(Generators.catalog().contains("PHONE"));
        assertTrue(Generators.catalog().contains("PHONE_US"));
        assertTrue(Generators.catalog().contains("CREDIT_CARD_DISCOVER"));
        assertTrue(Generators.catalog().contains("CREDIT_CARD_JCB"));
        assertTrue(Generators.catalog().contains("CREDIT_CARD_DINERS"));
        assertTrue(Generators.catalog().contains("CREDIT_CARD_UNIONPAY"));
        assertTrue(Generators.catalog().contains("ROUTING_NUMBER_US"));
        assertTrue(Generators.catalog().contains("IPV4"));
        assertTrue(Generators.catalog().contains("JSON_OBJECT"));
    }

    @Test void rowIndexedGeoColumnsStayCoherent() {
        long row = 42L;
        String triplet = Generators.of("GEO_TRIPLET", null, null).apply(row, new Random(1));
        String city = Generators.of("CITY", null, null).apply(row, new Random(2));
        String state = Generators.of("STATE", null, null).apply(row, new Random(3));
        String zip = Generators.of("ZIP", null, null).apply(row, new Random(4));
        assertEquals(city + "," + state + "," + zip, triplet);
    }

    @Test void usAddressSeedPoolCoversEveryStateWithMultipleRows() {
        Set<String> expectedStates = Set.of(
                "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "FL", "GA",
                "HI", "ID", "IL", "IN", "IA", "KS", "KY", "LA", "ME", "MD",
                "MA", "MI", "MN", "MS", "MO", "MT", "NE", "NV", "NH", "NJ",
                "NM", "NY", "NC", "ND", "OH", "OK", "OR", "PA", "RI", "SC",
                "SD", "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY");
        Map<String, Integer> counts = new HashMap<>();
        for (String row : SeedLists.get("cities_us.csv")) {
            String[] parts = row.split(",");
            assertEquals(3, parts.length, row);
            counts.merge(parts[1], 1, Integer::sum);
        }
        expectedStates.forEach(state -> assertTrue(counts.getOrDefault(state, 0) >= 5, state));
        assertTrue(counts.getOrDefault("DC", 0) >= 5);
        assertTrue(SeedLists.get("streets.txt").size() >= 100);
    }
}
