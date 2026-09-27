package io.forgetdm.core.synth;

import io.forgetdm.core.expr.FieldTemplate;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CREDIT_CARD mixes brands by weight, stays unique and Luhn-valid, and cardbrand names the brand of a number. */
class MixedCardGeneratorTest {

    private static boolean luhn(String digits) {
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(digits.length() - 1 - i) - '0';
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
        }
        return sum % 10 == 0;
    }

    @Test
    void defaultMixCoversEveryBrandUniquelyAndValidly() {
        var cards = Generators.of("CREDIT_CARD", null, null, 42L, "customers.card_number");
        Set<String> seen = new HashSet<>();
        Map<String, Integer> brands = new HashMap<>();
        Random random = new Random(1);
        for (long row = 1; row <= 20_000; row++) {
            String card = cards.apply(row, random);
            assertTrue(card.matches("\\d{14,16}"), card);
            assertTrue(luhn(card), "Luhn " + card);
            assertTrue(seen.add(card), "duplicate " + card);
            brands.merge(FieldTemplate.compile("${c | cardbrand}").render(f -> card), 1, Integer::sum);
        }
        assertEquals(Set.of("VISA", "MASTERCARD", "AMEX", "DISCOVER", "JCB", "DINERS", "UNIONPAY"), brands.keySet());
        assertTrue(brands.get("VISA") > 9_000 && brands.get("VISA") < 11_000, brands.toString());
        assertTrue(brands.get("MASTERCARD") > 5_300 && brands.get("MASTERCARD") < 6_700, brands.toString());
    }

    @Test
    void rowsKeepTheirCardAcrossRunsAndPartitions() {
        var first = Generators.of("CREDIT_CARD", "VISA:1|AMEX:1", null, 7L, "t.card");
        var again = Generators.of("CREDIT_CARD", "VISA:1|AMEX:1", null, 7L, "t.card");
        for (long row : new long[]{1, 2, 999, 123_456}) {
            assertEquals(first.apply(row, new Random(row)), again.apply(row, new Random(99)));
        }
    }

    @Test
    void neighbouringRowsDoNotGetNeighbouringNumbers() {
        var visa = Generators.of("CREDIT_CARD", "VISA:1", null, 42L, "t.card");
        int similar = 0;
        String previous = visa.apply(1L, new Random(1));
        for (long row = 2; row <= 200; row++) {
            String card = visa.apply(row, new Random(1));
            int same = 0;
            for (int i = 1; i < card.length() - 1; i++) if (card.charAt(i) == previous.charAt(i)) same++;
            if (same >= card.length() - 4) similar++;   // differs in at most two body digits
            previous = card;
        }
        assertTrue(similar <= 2, similar + " neighbouring pairs were near-identical");
    }

    @Test
    void formatsAndSingleBrandMixes() {
        var spaced = Generators.of("CREDIT_CARD", "AMEX:1", "SPACES", 3L, "t.card");
        String amex = spaced.apply(1L, new Random(1));
        assertTrue(amex.matches("3[47]\\d{2} \\d{6} \\d{5}"), amex);
        var dashed = Generators.of("CREDIT_CARD", "VISA:1", "DASHES", 3L, "t.card");
        assertTrue(dashed.apply(5L, new Random(1)).matches("4\\d{3}-\\d{4}-\\d{4}-\\d{4}"));
        assertTrue(Generators.of("CREDIT_CARD", "DINERS:1", "SPACES", 3L, "t.card").apply(2L, new Random(1)).matches("3[68]\\d{2} \\d{6} \\d{4}"));
    }

    @Test
    void configurationIsChecked() {
        assertDoesNotThrow(() -> Generators.validateConfiguration("CREDIT_CARD", null, null));
        assertDoesNotThrow(() -> Generators.validateConfiguration("CREDIT_CARD", "visa:3|mastercard:1", "spaces"));
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("CREDIT_CARD", "RUPAY:1", null));
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("CREDIT_CARD", "VISA:0", null));
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("CREDIT_CARD", null, "STARS"));
    }

    @Test
    void cardBrandReadsTheLeadingDigits() {
        Map<String, String> expected = Map.of("4111 1111 1111 1111", "VISA", "5500-0000-0000-0004", "MASTERCARD",
                "2221000000000009", "MASTERCARD", "378282246310005", "AMEX", "6011111111111117", "DISCOVER",
                "3530111333300000", "JCB", "30569309025904", "DINERS", "6200000000000005", "UNIONPAY", "9999", "");
        expected.forEach((card, brand) -> assertEquals(brand, FieldTemplate.compile("${c | cardbrand}").render(f -> card), card));
    }
}
