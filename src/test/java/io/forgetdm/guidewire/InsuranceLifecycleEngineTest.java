package io.forgetdm.guidewire;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class InsuranceLifecycleEngineTest {
    @Test
    void everyCustomerScenarioVariantExecutesWithPostedEvidenceAndPassingChecks() {
        assertEquals(33, InsuranceLifecycleEngine.scenarios().size());
        for (var scenario : InsuranceLifecycleEngine.scenarios()) {
            var prepared = InsuranceLifecycleEngine.prepare(scenario.code());
            assertEquals("PREPARED", prepared.status(), scenario.code());
            assertNull(prepared.after(), scenario.code());
            var completed = InsuranceLifecycleEngine.execute(prepared);
            assertEquals("COMPLETED", completed.status(), scenario.code() + ": " + completed.checks());
            assertNotNull(completed.after(), scenario.code());
            assertFalse(completed.invoices().isEmpty(), scenario.code());
            assertTrue(completed.checks().stream().allMatch(InsuranceLifecycleEngine.Check::passed), scenario.code());
            assertEquals(completed, InsuranceLifecycleEngine.execute(completed), "Execution is idempotent");
        }
    }

    @Test
    void midtermAndBackdatedAdjustmentsUseEffectiveDateAndCorrectSign() {
        assertEquals(new BigDecimal("179.51"), posted("2"));
        assertEquals(new BigDecimal("-179.51"), posted("3"));
        assertEquals(new BigDecimal("271.23"), posted("8"));
        assertEquals(new BigDecimal("-271.23"), posted("7"));
        assertEquals(new BigDecimal("14.79"), posted("11"));
        assertEquals(new BigDecimal("-1.97"), posted("34"));
        assertEquals(new BigDecimal("-720.00"), posted("22"));
        assertEquals(new BigDecimal("720.00"), posted("23"));
    }

    @Test
    void renewalRewriteAndLateTermBranchesShowTheirDistinctEvidence() {
        var renewal = InsuranceLifecycleEngine.execute(InsuranceLifecycleEngine.prepare("13"));
        assertEquals("2027-01-01", renewal.after().termStart());
        assertEquals(12, renewal.invoices().size());
        assertEquals(new BigDecimal("1800.00"), posted("13"));

        var rewrite = InsuranceLifecycleEngine.execute(InsuranceLifecycleEngine.prepare("32"));
        assertEquals(rewrite.before().number(), rewrite.after().predecessor());
        assertNotEquals(rewrite.before().number(), rewrite.after().number());
        assertEquals("NEW_PATTERN", rewrite.after().pattern());

        var priorTerm = InsuranceLifecycleEngine.execute(InsuranceLifecycleEngine.prepare("14A"));
        var currentTerm = InsuranceLifecycleEngine.execute(InsuranceLifecycleEngine.prepare("14B"));
        assertEquals("2026 term", priorTerm.ledger().get(priorTerm.ledger().size() - 1).attributedTerm());
        assertEquals("2027 term", currentTerm.ledger().get(currentTerm.ledger().size() - 1).attributedTerm());
        assertTrue(posted("33A").compareTo(posted("33B")) > 0);
    }

    @Test
    void supportedChainsCarryTheSamePolicyAndLedgerUntilRewrite() {
        for (String[] chain : new String[][] {
                {"1", "2", "3"}, {"16", "17", "18"}, {"21", "22", "23", "24"},
                {"26", "27", "28", "29"}, {"13", "14A"}, {"31", "32"}}) {
            var previous = InsuranceLifecycleEngine.execute(InsuranceLifecycleEngine.prepare(chain[0]));
            assertEquals("COMPLETED", previous.status(), chain[0]);
            for (int index = 1; index < chain.length; index++) {
                var next = InsuranceLifecycleEngine.continueFrom(previous, chain[index]);
                assertEquals(previous.id(), next.parentRunId());
                assertEquals(previous.after(), next.before());
                assertEquals(previous.ledger(), next.ledger());
                var result = InsuranceLifecycleEngine.execute(next);
                assertEquals("COMPLETED", result.status(), chain[index] + ": " + result.checks());
                assertEquals(previous.ledger().size() + 1, result.ledger().size());
                if (InsuranceLifecycleEngine.scenario(chain[index]).operation()
                        != InsuranceLifecycleEngine.Operation.REWRITE)
                    assertEquals(previous.after().number(), result.after().number());
                else assertEquals(previous.after().number(), result.after().predecessor());
                previous = result;
            }
        }
    }

    private static BigDecimal posted(String code) {
        var run = InsuranceLifecycleEngine.execute(InsuranceLifecycleEngine.prepare(code));
        return run.ledger().get(run.ledger().size() - 1).amount();
    }
}
