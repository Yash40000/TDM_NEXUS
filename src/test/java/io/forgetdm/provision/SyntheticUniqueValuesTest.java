package io.forgetdm.provision;

import io.forgetdm.core.synth.GeneratorPacks;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The value rules every generation path shares: unique within the column length, same key gives the same value. */
class SyntheticUniqueValuesTest {

    @Test
    void numberedValuesNeverGrowPastTheColumnAndNeverRepeat() {
        Set<String> seen = new HashSet<>();
        for (long index = 1; index <= 200_000; index++) {
            String value = SyntheticUniqueValues.disambiguate("ABCPK1234Z", index, 10);
            assertTrue(value.length() <= 10, value);
            assertTrue(seen.add(value), "repeated " + value + " at " + index);
        }
    }

    @Test
    void anEmailKeepsItsDomainWhenTheNameHasToBeShortened() {
        String value = SyntheticUniqueValues.disambiguate("christopher.vanderbilt42@demo-inbox.test", 987_654, 32);
        assertTrue(value.length() <= 32, value);
        assertTrue(value.endsWith("+987654@demo-inbox.test"), value);
        assertEquals("john.doe7+7@bank.test", SyntheticUniqueValues.disambiguate("john.doe7@bank.test", 7, 255));
        assertEquals("ABC-12", SyntheticUniqueValues.disambiguate("ABC", 12, 0));
    }

    @Test
    void aColumnTooShortForTheNumberIsReportedNotTruncated() {
        assertThrows(IllegalArgumentException.class, () -> SyntheticUniqueValues.disambiguate("AB", 123_456, 4));
    }

    @Test
    void fitCutsOnlyWhenTheColumnIsShorter() {
        assertEquals("ABCDE", SyntheticUniqueValues.fit("ABCDEFGH", 5));
        assertEquals("ABC", SyntheticUniqueValues.fit("ABC", 5));
        assertEquals("ABCDEFGH", SyntheticUniqueValues.fit("ABCDEFGH", 0));
        assertNull(SyntheticUniqueValues.fit(null, 5));
    }

    @Test
    void keysHaveOneSpelling() {
        assertEquals("123", SyntheticUniqueValues.normalizeKey("00123"));
        assertEquals("123", SyntheticUniqueValues.normalizeKey(" 123 "));
        assertEquals("123", SyntheticUniqueValues.normalizeKey("123.0"));
        assertEquals("123", SyntheticUniqueValues.normalizeKey("+123"));
        assertEquals("CUST-0001042", SyntheticUniqueValues.normalizeKey("CUST-0001042"));
        assertNull(SyntheticUniqueValues.normalizeKey("  "));
        assertNull(SyntheticUniqueValues.normalizeKey(null));
    }

    @Test
    void numberedKeysKeepTheirNumberSoDistinctKeysGetDistinctIndexes() {
        assertEquals(1042L, SyntheticUniqueValues.keyIndex("1042"));
        assertEquals(1042L, SyntheticUniqueValues.keyIndex("CUST-0001042"));
        assertEquals(SyntheticUniqueValues.keyIndex("abc"), SyntheticUniqueValues.keyIndex("abc"));
        long hashed = SyntheticUniqueValues.keyIndex("abc");
        assertTrue(hashed >= 1 && hashed <= (1L << 53), Long.toString(hashed));
        assertTrue(SyntheticUniqueValues.keyIndex("0") >= 1);
    }

    @Test
    void theSameKeyGivesTheSameRandomStreamInAnyTable() {
        Random a = SyntheticUniqueValues.keyRandom(42L, "NATIONAL_ID", "IN_PAN", null, "1042");
        Random b = SyntheticUniqueValues.keyRandom(42L, "national_id", "IN_PAN", "", "001042");
        assertEquals(a.nextLong(), b.nextLong());
        assertNotEquals(SyntheticUniqueValues.keyRandom(42L, "NATIONAL_ID", "IN_PAN", null, "1043").nextLong(),
                SyntheticUniqueValues.keyRandom(42L, "NATIONAL_ID", "IN_PAN", null, "1042").nextLong());
        assertNotEquals(SyntheticUniqueValues.keyRandom(7L, "NATIONAL_ID", "IN_PAN", null, "1042").nextLong(),
                SyntheticUniqueValues.keyRandom(42L, "NATIONAL_ID", "IN_PAN", null, "1042").nextLong());
        assertNotEquals(SyntheticUniqueValues.keyRandom(42L, "EMAIL", null, null, "1042").nextLong(),
                SyntheticUniqueValues.keyRandom(42L, "NATIONAL_ID", "IN_PAN", null, "1042").nextLong());
    }

    @Test
    void panSlotsWrapInsteadOfFailingForLargeKeys() {
        String base = GeneratorPacks.nationalId(new Random(1), "IN_PAN", false);
        assertEquals(SyntheticUniqueValues.pan(base, 1), SyntheticUniqueValues.pan(base, GeneratorPacks.PAN_UNIQUE_SLOTS + 1));
        assertTrue(SyntheticUniqueValues.pan(base, 9_000_000_001L).matches("[A-Z]{3}[PCHABGJLFT][A-Z][0-9]{4}[A-Z]"));
        assertTrue(SyntheticUniqueValues.isIndianPan("NATIONAL_ID", "IN_PAN"));
        assertFalse(SyntheticUniqueValues.isIndianPan("NATIONAL_ID", "IN_AADHAAR"));
    }

    @Test
    void probesStepPastEveryIndexTheRunUses() {
        long stride = 1_000_000L;
        Set<Long> used = new HashSet<>();
        for (long index = 1; index <= 1_000; index++) used.add(index);
        for (long index = 1; index <= 1_000; index++)
            for (int probe = 1; probe <= 3; probe++)
                assertTrue(used.add(SyntheticUniqueValues.probe(index, stride, probe)), "probe " + probe + " of " + index);
        assertEquals(7L, SyntheticUniqueValues.probe(7L, stride, 0));
    }

    @Test
    void storedValuesMatchIgnoringCaseAndTrailingSpaces() {
        SyntheticUniqueValues.Existing stored = SyntheticUniqueValues.Existing.of(
                List.of("ABCPK1234Z", "maya.patel42@example.test", "C001      "));
        assertTrue(stored.contains("ABCPK1234Z"));
        assertTrue(stored.contains("Maya.Patel42@Example.Test"));
        assertTrue(stored.contains("C001"));
        assertFalse(stored.contains("ABCPK1234Y"));
        assertFalse(stored.contains(null));
        assertTrue(stored.exact());
        assertEquals(3, stored.count());
    }

    @Test
    void manyStoredValuesSwitchToTheFilterWithoutMissingAny() {
        SyntheticUniqueValues.Existing stored = new SyntheticUniqueValues.Existing(1_000);
        for (int i = 0; i < 5_000; i++) stored.add("PAN" + i);
        stored.seal();
        assertFalse(stored.exact());
        for (int i = 0; i < 5_000; i++) assertTrue(stored.contains("PAN" + i), "missed PAN" + i);
        int falsePositives = 0;
        for (int i = 5_000; i < 105_000; i++) if (stored.contains("PAN" + i)) falsePositives++;
        assertTrue(falsePositives < 10, "false positives " + falsePositives);
    }

    @Test
    void addingAfterSealIsRejected() {
        SyntheticUniqueValues.Existing stored = SyntheticUniqueValues.Existing.of(List.of("A"));
        assertThrows(IllegalStateException.class, () -> stored.add("B"));
    }
}
