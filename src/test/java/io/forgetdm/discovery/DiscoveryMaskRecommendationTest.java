package io.forgetdm.discovery;

import io.forgetdm.core.util.PiiPatterns;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoveryMaskRecommendationTest {

    @Test
    void dobValueEvidenceRequiresDobSemanticColumnName() {
        Pattern valuePattern = PiiPatterns.VALUE_HINTS.get("DOB");
        Pattern namePattern = PiiPatterns.NAME_HINTS.get("DOB");

        assertTrue(DiscoveryService.valueMatches("DOB", valuePattern, "1987-06-15",
                "date_of_birth", namePattern));
        assertFalse(DiscoveryService.valueMatches("DOB", valuePattern, "2028-06-01",
                "effective_date", namePattern));
        assertFalse(DiscoveryService.valueMatches("DOB", valuePattern, "2029-06-01",
                "expiration_date", namePattern));
    }

    @Test void creditCardValueSignalRequiresLuhnInsteadOfAnyLongDigitString() {
        Pattern looseCardPattern = PiiPatterns.VALUE_HINTS.get("CREDIT_CARD");
        assertFalse(DiscoveryService.valueMatches("CREDIT_CARD", looseCardPattern, "00000000000001"));
        assertTrue(DiscoveryService.valueMatches("CREDIT_CARD", looseCardPattern, "4111111111111111"));
    }

    @Test void ibanValueSignalRequiresMod97InsteadOfOnlyAnIbanShapedReference() {
        Pattern ibanPattern = PiiPatterns.VALUE_HINTS.get("IBAN");
        assertTrue(DiscoveryService.valueMatches("IBAN", ibanPattern, "GB82WEST12345698765432"));
        assertFalse(DiscoveryService.valueMatches("IBAN", ibanPattern, "FT20250101000000001"));
    }

    @Test void regulatedIdentifiersUseDedicatedMaskers() {
        assertEquals("NATIONAL_ID", PiiPatterns.SUGGESTED.get("IN_IFSC"));
        assertTrue(PiiPatterns.NAME_HINTS.get("IN_IFSC").matcher("ifsc_code").find());
        assertFalse(PiiPatterns.NAME_HINTS.get("ROUTING").matcher("ifsc_code").find());
        assertEquals("IBAN", PiiPatterns.SUGGESTED.get("IBAN"));
        assertEquals("SWIFT_BIC", PiiPatterns.SUGGESTED.get("SWIFT_BIC"));
        assertEquals("BANK_ACCOUNT", PiiPatterns.SUGGESTED.get("BANK_ACCOUNT"));
        assertEquals("ABA_ROUTING", PiiPatterns.SUGGESTED.get("ROUTING"));
        assertEquals("NATIONAL_ID", PiiPatterns.SUGGESTED.get("TAX_ID"));
        assertEquals("TOKENIZE", PiiPatterns.SUGGESTED.get("USERNAME"));
    }

    @Test void taxIdentifiersDoNotGetMisclassifiedAsSsnByName() {
        assertFalse(PiiPatterns.NAME_HINTS.get("SSN").matcher("tax_id").find());
        assertTrue(PiiPatterns.NAME_HINTS.get("TAX_ID").matcher("tax_id").find());
        assertTrue(PiiPatterns.NAME_HINTS.get("TAX_ID").matcher("national_id").find());
    }

    @Test void typeSafetyKeepsSpecializedNumericOutputWritable() {
        assertEquals("ABA_ROUTING", DiscoveryService.typeSafeFunction("ABA_ROUTING", "BIGINT"));
        assertEquals("BANK_ACCOUNT", DiscoveryService.typeSafeFunction("BANK_ACCOUNT", "NUMERIC"));
        assertEquals("NUMERIC_NOISE", DiscoveryService.typeSafeFunction("NUMERIC_NOISE", "DECIMAL"));
        assertEquals("FORMAT_PRESERVE", DiscoveryService.typeSafeFunction("IBAN", "BIGINT"));
        assertEquals("IP_ADDRESS", DiscoveryService.typeSafeFunction("IP_ADDRESS", "VARCHAR"));
    }

    @Test void discoverySuppliesSafeUsableDefaults() {
        assertEquals("PRESERVE_COUNTRY", DiscoveryService.defaultParam1("IBAN", "IBAN"));
        assertEquals("PRESERVE_FORMAT", DiscoveryService.defaultParam2("IBAN", "IBAN"));
        assertEquals("SAFE_TEST_RANGE", DiscoveryService.defaultParam1("IP_ADDRESS", "IP_ADDRESS"));
        assertEquals("0:365", DiscoveryService.defaultParam1("DATE_SHIFT", "CARD_EXPIRY"));
        assertEquals("F|M|X", DiscoveryService.defaultParam1("SECURE_LOOKUP", "GENDER"));
        assertEquals("UPPER", DiscoveryService.defaultParam2("SECURE_LOOKUP", "GENDER"));
    }

    @Test void narrowerProfileLocksExistingOutOfScopeClassification() {
        assertTrue(DiscoveryService.shouldLockExistingClassification(false, "SUGGESTED"));
        assertTrue(DiscoveryService.shouldLockExistingClassification(true, "APPROVED"));
        assertFalse(DiscoveryService.shouldLockExistingClassification(true, "SUGGESTED"));
    }

    @Test void generatedPolicySkipsOneSidedRelationshipMask() {
        Map<String, ClassificationEntity> classifications = new HashMap<>();
        classifications.put("child.customer_id", classification("FORMAT_PRESERVE", null, null));
        Set<String> unsafe = new TreeSet<>();

        DiscoveryService.addUnsafeRiPair(classifications, unsafe,
                "parent", "id", "child", "customer_id");

        assertEquals(Set.of("child.customer_id"), unsafe);
    }

    @Test void generatedPolicySkipsBothSidesWhenRelationshipMasksDiffer() {
        Map<String, ClassificationEntity> classifications = new HashMap<>();
        classifications.put("parent.id", classification("TOKENIZE", "A", null));
        classifications.put("child.customer_id", classification("TOKENIZE", "B", null));
        Set<String> unsafe = new TreeSet<>();

        DiscoveryService.addUnsafeRiPair(classifications, unsafe,
                "parent", "id", "child", "customer_id");

        assertEquals(Set.of("parent.id", "child.customer_id"), unsafe);
    }

    @Test void generatedPolicyKeepsMatchingRelationshipMasks() {
        ClassificationEntity parent = classification("TOKENIZE", "CUSTOMER", null);
        ClassificationEntity child = classification("TOKENIZE", "CUSTOMER", null);
        Map<String, ClassificationEntity> classifications = Map.of(
                "parent.id", parent,
                "child.customer_id", child);
        Set<String> unsafe = new TreeSet<>();

        DiscoveryService.addUnsafeRiPair(classifications, unsafe,
                "parent", "id", "child", "customer_id");

        assertTrue(DiscoveryService.sameEffectiveMask(parent, child));
        assertTrue(unsafe.isEmpty());
    }

    private static ClassificationEntity classification(String function, String param1, String param2) {
        ClassificationEntity entity = new ClassificationEntity();
        entity.setSuggestedFunction(function);
        entity.setSuggestedParam1(param1);
        entity.setSuggestedParam2(param2);
        entity.setPiiType("BANK_ACCOUNT");
        return entity;
    }
    @Test void accountRoutingAndPassportNumbersKeepTheirNameTypeInsteadOfPhone() {
        java.util.List<String> accounts = java.util.List.of("1234567890", "0001234567", "987654321012", "5135550142", "3456789012");
        java.util.List<String> routing = java.util.List.of("021000021", "011401533", "091000019", "121042882", "026009593");
        java.util.List<String> passports = java.util.List.of("912345678", "123456789", "555012345", "300400500", "777888999");

        assertEquals("BANK_ACCOUNT", score("account_number", accounts).piiType());
        assertEquals("ROUTING", score("routing_number", routing).piiType());
        assertEquals("PASSPORT", score("passport_number", passports).piiType());
    }

    @Test void networkAddressesAreClassifiedAsIpAndMacAddresses() {
        assertEquals("IP_ADDRESS", score("ip_address",
                java.util.List.of("203.0.113.45", "198.51.100.7", "192.0.2.10", "203.0.113.200", "198.51.100.99")).piiType());
        assertEquals("MAC_ADDRESS", score("mac_address",
                java.util.List.of("02:1A:2B:3C:4D:5E", "02:00:5E:10:00:01", "02:AB:CD:EF:01:23")).piiType());
    }

    @Test void phoneColumnsStillScoreAsPhoneWithValueSupport() {
        DiscoveryService.Scored phone = score("mobile",
                java.util.List.of("(513) 555-0142", "513-555-0143", "+1 513 555 0144", "5135550145", "513.555.0146"));
        assertEquals("PHONE", phone.piiType());
        assertTrue(phone.confidence() > 0.9, "name and values agree: " + phone.confidence());
        assertEquals("PHONE", score("contact_value",
                java.util.List.of("(513) 555-0142", "(614) 555-0101", "(212) 555-0199")).piiType());
    }

    @Test void valuesStillOverrideANameTheyContradict() {
        // A column named like a phone that actually holds SSNs is classified from its data.
        assertEquals("SSN", score("mobile",
                java.util.List.of("912-34-5678", "923-01-0001", "934-45-6789", "945-12-3456", "956-22-1111")).piiType());
    }

    private static DiscoveryService.Scored score(String column, java.util.List<String> samples) {
        return DiscoveryService.scoreLegacy(column, "VARCHAR", PiiPatterns.NAME_HINTS, PiiPatterns.VALUE_HINTS, samples);
    }
}
