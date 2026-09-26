package io.forgetdm.core.util;

import io.forgetdm.core.mask.MaskFunction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PiiPatternsTest {

    @Test
    void everyDetectionTypeHasAValidPolicyFunction() {
        assertTrue(PiiPatterns.NAME_HINTS.keySet().stream().allMatch(PiiPatterns.SUGGESTED::containsKey));
        assertTrue(PiiPatterns.VALUE_HINTS.keySet().stream().allMatch(PiiPatterns.SUGGESTED::containsKey));
        PiiPatterns.SUGGESTED.values().forEach(function ->
                assertDoesNotThrow(() -> MaskFunction.valueOf(function)));
    }

    @Test
    void sensitiveAuthenticationDataIsNeverPreserved() {
        assertEquals("NULLIFY", PiiPatterns.SUGGESTED.get("CVV"));
        assertEquals("NULLIFY", PiiPatterns.SUGGESTED.get("FULL_TRACK_DATA"));
        assertEquals("NULLIFY", PiiPatterns.SUGGESTED.get("PIN_BLOCK"));
        assertTrue(PiiPatterns.NAME_HINTS.get("PIN_BLOCK").matcher("card_pin").find());
        assertFalse(PiiPatterns.NAME_HINTS.get("PIN_BLOCK").matcher("pincode").find());
    }
    @Test
    void networkAddressColumnsAreNotClassifiedAsPostalAddresses() {
        assertEquals("IP_ADDRESS", firstNameHint("ip_address"));
        assertEquals("IP_ADDRESS", firstNameHint("IP_ADDR"));
        assertEquals("IP_ADDRESS", firstNameHint("last_login_ipv4_address"));
        assertEquals("MAC_ADDRESS", firstNameHint("mac_address"));
        assertEquals("EMAIL", firstNameHint("email_address"));
        assertEquals("ADDRESS", firstNameHint("home_address"));
        assertEquals("ADDRESS", firstNameHint("ship_address"));
        assertEquals("ADDRESS", firstNameHint("address_line1"));
        assertEquals("ADDRESS", firstNameHint("street"));
        assertEquals("FULL_ADDRESS", firstNameHint("mailing_address"));
    }

    @Test
    void phoneValuesNeedPhoneStructureUnlessTheColumnIsNamedPhone() {
        java.util.regex.Pattern phone = PiiPatterns.VALUE_HINTS.get("PHONE");
        for (String v : new String[]{"(513) 555-0142", "513-555-0142", "513.555.0142", "+1 513 555 0142",
                "1-513-555-0142", "(513) 555-0199 x204", "+44 20 7946 0123"}) {
            assertTrue(PiiPatterns.looksLikePhone(phone, v, false), v);
        }
        // Shapes the old 7-18 character pattern accepted as phones.
        for (String v : new String[]{"5135550142", "0001234567", "123456789", "203.0.113.45", "45202-1234",
                "912-34-5678", "2026-09-26", "4000001234567899"}) {
            assertFalse(PiiPatterns.looksLikePhone(phone, v, false), v);
        }
        assertTrue(PiiPatterns.looksLikePhone(phone, "5135550142", true));
        assertTrue(PiiPatterns.looksLikePhone(phone, "020 7946 0123", true));
        assertFalse(PiiPatterns.looksLikePhone(phone, "N/A", true));
        assertFalse(PiiPatterns.looksLikePhone(phone, " ", true));
    }

    private static String firstNameHint(String column) {
        return PiiPatterns.NAME_HINTS.entrySet().stream()
                .filter(e -> e.getValue().matcher(column).find())
                .map(java.util.Map.Entry::getKey)
                .findFirst().orElse(null);
    }
}
