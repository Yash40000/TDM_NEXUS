package io.forgetdm.discovery;

import io.forgetdm.core.util.PiiPatterns;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class DiscoveryValueDetectorRegressionTest {
    private DiscoveryService.Scored score(String... values) {
        return DiscoveryService.scoreLegacy("c01", "VARCHAR", PiiPatterns.NAME_HINTS, PiiPatterns.VALUE_HINTS, List.of(values));
    }
    @Test void ipSyntaxIsStrictAndDoesNotUseDns() {
        for (String ip : List.of("192.0.2.1", "::", "::1", "2001:db8::1", "::ffff:192.0.2.1", "1:2:3:4:5:6:7:8"))
            assertTrue(PiiPatterns.looksLikeIp(ip), ip);
        for (String value : List.of("999.0.2.1", "192.00.2.1", "02:00:00:00:00:01", "1:2:3", "1::2::3", ":1::2", "1::2:", "example.test", "1:2:3:4:5:6:7:8::"))
            assertFalse(PiiPatterns.looksLikeIp(value), value);
        assertEquals("MAC_ADDRESS", score("02:00:00:00:00:01", "02:00:00:00:00:02", "02:00:00:00:00:03").piiType());
    }
    @Test void indianIdentifiersAreCandidatesAndBadChecksumsRejected() {
        var ifsc = score("SBIN0001234", "HDFC0001234", "ICIC0001234");
        assertEquals("IN_IFSC", ifsc.piiType()); assertTrue(ifsc.confidence() <= 0.55);
        assertEquals("IN_UPI", score("demo.one@upi", "demo.two@upi", "demo.three@upi").piiType());
        assertEquals("EMAIL", score("demo.one@example.test", "demo.two@example.test", "demo.three@example.test").piiType());
        assertTrue(PiiPatterns.looksLikeGstin("27AAPFU0939F1ZV"));
        assertFalse(PiiPatterns.looksLikeGstin("27AAPFU0939F1Z0"));
        assertFalse(PiiPatterns.looksLikeGstin("00AAPFU0939F1ZV"));
        assertEquals("IN_GSTIN", score("27AAPFU0939F1ZV", "27AAPFU0939F1ZV", "27AAPFU0939F1ZV").piiType());
        for (String[] sample : List.of(new String[]{"A1234567", "B2345678", "C3456789"},
                new String[]{"ABC1234567", "DEF2345678", "GHI3456789"},
                new String[]{"MH1420110012345", "KA0520120023456", "DL0120130034567"})) {
            var finding=score(sample); assertNotNull(finding); assertTrue(finding.evidence().contains("format-only candidate"));
        }
    }
    @Test void categoricalValuesDoNotBecomeNamesButOrdinaryNamesStillWork() {
        assertNull(score("Asian", "Black", "White"));
        assertNull(score("Hindu", "Christian", "Muslim"));
        assertNull(score("Christian", "Christian", "Christian"));
        assertEquals("FULL_NAME", score("James Smith", "Priya Sharma", "Maria Garcia").piiType());
        assertNull(score("2024-01-01", "2024-02-01", "2024-03-01"));
        assertNull(score("560001", "400001", "110001"));
    }
}
