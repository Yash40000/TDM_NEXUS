package io.forgetdm.core.synth;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** A unique IN_PAN column must stay unique across partition workers without a shared seen-set. */
class UniquePanTest {

    private static final String PAN = "[A-Z]{3}[PCHABGJLFT][A-Z][0-9]{4}[A-Z]";

    @Test
    void oneMillionRowsGiveOneMillionDistinctValidPans() {
        Random r = new Random(42);
        Set<String> seen = new HashSet<>(2_000_000);
        for (long row = 1; row <= 1_000_000; row++) {
            String pan = GeneratorPacks.uniquePan(GeneratorPacks.nationalId(r, "IN_PAN", false), row);
            assertTrue(pan.matches(PAN), pan);
            assertTrue(seen.add(pan), "duplicate PAN at row " + row + ": " + pan);
        }
    }

    @Test
    void partitionsThatShareNothingStillNeverCollide() {
        // three workers, each with its own random stream, covering rows 1-333,334 / 333,335-666,667 / 666,668-1,000,000
        long[][] ranges = {{1, 333_334}, {333_335, 666_667}, {666_668, 1_000_000}};
        Set<String> seen = new HashSet<>(2_000_000);
        for (int p = 0; p < ranges.length; p++) {
            Random worker = new Random(7);   // same seed on purpose: the worst case for independent workers
            for (long row = ranges[p][0]; row <= ranges[p][1]; row++)
                assertTrue(seen.add(GeneratorPacks.uniquePan(GeneratorPacks.nationalId(worker, "IN_PAN", false), row)), "row " + row);
        }
        assertEquals(1_000_000, seen.size());
    }

    @Test
    void keepsHolderTypeSurnameLetterAndLastLetterFromTheGeneratedValue() {
        String out = GeneratorPacks.uniquePan("ABCPK1234Z", 12_345);
        assertEquals('P', out.charAt(3));
        assertEquals('K', out.charAt(4));
        assertEquals('Z', out.charAt(9));
        assertEquals(out, GeneratorPacks.uniquePan("ABCPK1234Z", 12_345), "same row, same PAN: reruns reproduce the data");
    }

    @Test
    void rejectsRowsBeyondTheSlotCount() {
        assertThrows(IllegalArgumentException.class, () -> GeneratorPacks.uniquePan("ABCPK1234Z", 0));
        assertThrows(IllegalArgumentException.class, () -> GeneratorPacks.uniquePan("ABCPK1234Z", GeneratorPacks.PAN_UNIQUE_SLOTS + 1));
    }
}
