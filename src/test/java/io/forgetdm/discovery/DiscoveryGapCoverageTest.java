package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.core.util.ColumnNameExpander;
import io.forgetdm.core.util.Luhn;
import io.forgetdm.core.util.PiiPatterns;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Scoring-level coverage for the PII discovery gaps: names, values, numbers, countries, nulls, ambiguity, samples. */
class DiscoveryGapCoverageTest {

    // ---- 1. abbreviated and run-together column names -------------------------------------------------

    @Test void legacyAbbreviatedColumnNamesAreRecognised() {
        assertEquals("FULL_NAME", type("CUST_NM", names()));
        assertTrue(score("CUST_NM", names()).confidence() > 0.8, "recognisable names confirm a name-type column");
        assertEquals("FULL_NAME", type("NM1", names()));
        assertEquals("DOB", type("BRTH_DT", List.of("1980-02-11", "1975-07-30", "1990-12-01")));
        assertEquals("ADDRESS", type("ADR_LN1", List.of("12 Baker Street", "221 Main St", "7 Park Avenue")));
        assertEquals("EMAIL", type("custEml", List.of("a.b@example.com", "c@example.org", "d@example.net")));
        assertEquals("PHONE", type("PHONENUMBER", List.of("(513) 555-0142", "(614) 555-0101", "(212) 555-0199")));
        assertEquals("SSN", type("SOC_SEC_NBR", List.of("123-45-6780", "234-56-7891", "345-67-8902")));
        assertEquals("LAST_NAME", type("CUST_LST_NM", List.of("Smith", "Garcia", "Okafor")));
        assertEquals(List.of("CUST_NM1", "customer_name_1", "customer_name"), ColumnNameExpander.candidates("CUST_NM1"));
    }

    @Test void stricterNameBoundariesDropOldFalsePositives() {
        List<String> codes = List.of("A1", "B2", "C3");
        assertNull(type("statement_date_txt", codes), "statement is not STATE");
        assertNull(type("agency_code", codes), "agency is not AGE");
        assertNull(type("machine_type", codes), "machine is not MAC_ADDRESS");
        assertNull(type("japan_flag", codes), "japan is not a card PAN");
        assertNull(type("column_names", codes), "column_names lists objects, not people");
        assertEquals("COMPANY", type("company", List.of("Acme Ltd", "Globex", "Initech")));
    }

    @Test void clientQuestionnaireColumnAbbreviationsAreCovered() {
        assertEquals("FIRST_NAME", type("FRST_NM", List.of("Priya", "James", "Maria")));
        assertEquals("USERNAME", type("USR_NM", List.of("jdoe", "asmith", "rpatel")));
        for(String column:List.of("PHN_NMBR","PH_NM"))
            assertEquals("PHONE",type(column,List.of("(513) 555-0142","(614) 555-0101","(212) 555-0199")));
        for(String column:List.of("BDATE","BRTH_DATE"))
            assertEquals("DOB",type(column,List.of("1980-02-11","1975-07-30","1990-12-01")));
        assertNull(type("candidate_update_flag",List.of("A","B","C")),"An unrelated date-like substring must not become a date of birth");
    }

    // ---- 9. several matching types: most specific wins, others kept ----------------------------------

    @Test void mostSpecificNameWinsAndAlternativesAreKept() {
        DiscoveryService.Scored company = score("company_name", List.of("Acme Ltd", "Globex", "Initech"));
        assertEquals("COMPANY", company.piiType());
        assertTrue(company.evidence().contains("also matched FULL_NAME"), company.evidence());
        assertEquals("USERNAME", type("user_name", List.of("jdoe", "asmith", "rpatel")));
        // Values settle a tie between two name candidates.
        DiscoveryService.Scored contact = score("contact_email_phone", List.of("a@example.com", "b@example.com", "c@example.com"));
        assertEquals("EMAIL", contact.piiType());
    }

    // ---- 1. value-only names and addresses -----------------------------------------------------------

    @Test void personNameValuesAreFoundWithoutAHelpfulColumnName() {
        DiscoveryService.Scored full = score("COL_07", names());
        assertEquals("FULL_NAME", full.piiType());
        assertTrue(full.confidence() <= 0.65, "dictionary evidence stays below name evidence: " + full.confidence());
        assertEquals("FIRST_NAME", type("ATTR_A", List.of("James", "Priya", "Maria", "Ahmed", "Wei", "Olivia")));
        assertEquals("LAST_NAME", type("ATTR_B", List.of("Sharma", "Garcia", "Nguyen", "Muller", "Kowalczyk", "Okafor")));
        // Codes, statuses and product names are not names.
        assertNull(type("ATTR_C", List.of("ACTIVE", "PENDING", "CLOSED", "ACTIVE", "DORMANT")));
        assertNull(type("ATTR_D", List.of("Widget Pro", "Gadget Max", "Sprocket", "Flange Kit")));
        // A city column full of cities that are also first names keeps its own type.
        assertEquals("CITY", type("city", List.of("Austin", "Jackson", "Charlotte", "Madison", "Tyler")));
    }

    @Test void streetAndFullAddressValuesAreFound() {
        assertEquals("ADDRESS", type("LINE_A", List.of("12 Baker Street", "4500 Oak Ave Apt 3", "77 MG Road", "PO Box 1234")));
        assertEquals("FULL_ADDRESS", type("LINE_B", List.of("12 Baker Street, London, NW1 6XE",
                "4500 Oak Ave, Cincinnati, OH 45202", "77 MG Road, Bengaluru, 560001")));
    }

    // ---- 2. PII inside free text ------------------------------------------------------------------------

    @Test void identifiersInsideFreeTextAreFoundAndMaskedInPlace() {
        List<String> notes = new ArrayList<>(List.of(
                "Customer called from (513) 555-0142 about card 4111 1111 1111 1111",
                "Asked to update email to jane.doe@example.com before Friday",
                "Verified identity using SSN 123-45-6789 and date of birth",
                "Second call from (513) 555-0142, no change needed today",
                "Routine balance inquiry, nothing further to record here"));
        DiscoveryService.Scored s = score("remarks", notes);
        assertEquals(PiiPatterns.FREE_TEXT_PII, s.piiType());
        assertTrue(s.evidence().contains("SSN") && s.evidence().contains("EMAIL") && s.evidence().contains("PHONE"), s.evidence());
        assertNotNull(s.maskPattern());
        assertTrue(s.maskPattern().length() <= 300, "fits suggested_param1");
        assertTrue(FreeTextPiiScanner.ALL_TYPES_MASK_REGEX.length() <= 300, "default regex fits suggested_param1");

        MaskingEngine engine = new MaskingEngine("discovery-gap-test");
        for (String note : notes) {
            String masked = engine.mask(MaskFunction.PARTIAL_MASK, "pii.free_text_pii", note, s.maskPattern(), "CHARACTER_MAP", null);
            assertFalse(masked.contains("123-45-6789") || masked.contains("jane.doe@example.com")
                    || masked.contains("555-0142") || masked.contains("4111 1111 1111 1111"), masked);
        }
        assertEquals("Routine balance inquiry, nothing further to record here",
                engine.mask(MaskFunction.PARTIAL_MASK, "pii.free_text_pii", notes.get(4), s.maskPattern(), "CHARACTER_MAP", null),
                "text without identifiers is unchanged");
        // Reference numbers that fail the validators are not reported.
        assertNull(type("comments", List.of("Order 4000001234567891 shipped to the warehouse today",
                "Ticket 123-00-4567 was closed after review by the team")));
    }

    // ---- 3. numeric columns ------------------------------------------------------------------------------

    @Test void numericColumnsGetCheckDigitValueEvidence() {
        List<String> cards = List.of("4111111111111111", "5555555555554444", "378282246310005", "6011111111111117", "4012888888881881");
        assertEquals("CREDIT_CARD", numericType("ATTR_X", cards, false));
        assertNull(numericType("ATTR_X", cards, true), "key columns are not classified from numeric values alone");
        // Nine-digit numbers alone are ids, not SSNs.
        assertNull(numericType("ATTR_Y", List.of("123456789", "234567891", "345678912", "456789123", "567891234"), false));
        // SSN-named numeric column: values confirm the name even after leading zeros were dropped.
        DiscoveryService.Scored ssn = numericScore("SSN_NBR", List.of("12345678", "234567891", "1234567", "345678912"), false);
        assertEquals("SSN", ssn.piiType());
        assertTrue(ssn.confidence() > 0.9, "values confirm the name: " + ssn.confidence());
        // Undashed SSNs in text columns confirm an SSN name too.
        assertTrue(score("ssn", List.of("123456789", "234567891", "345678912")).confidence() > 0.9);
        assertFalse(PiiPatterns.ssnValid("000123456", false));
        assertFalse(PiiPatterns.ssnValid("666123456", false));
    }

    // ---- 4. international identifiers --------------------------------------------------------------------

    @Test void internationalIdentifiersAreValidatedByValue() {
        List<String> aadhaar = new ArrayList<>();
        Random r = new Random(7);
        while (aadhaar.size() < 6) aadhaar.add(aadhaar(r));
        assertEquals("AADHAAR", type("ATTR_1", aadhaar));
        assertEquals("AADHAAR", numericType("ATTR_1", aadhaar, false));
        assertNull(type("ATTR_2", List.of("234567890123", "345678901234", "456789012345", "567890123456", "678901234567")),
                "12-digit numbers without a Verhoeff digit are not Aadhaar");
        assertEquals("IN_PAN", type("ATTR_3", List.of("ABCPE1234F", "BNZPM2501F", "AAACR5055K", "DEFPK7788L")));
        assertEquals("UK_NINO", type("ATTR_4", List.of("AB123456C", "CE 12 34 56 A", "JG103759A", "TM765432D")));
        List<String> sins = new ArrayList<>();
        while (sins.size() < 5) sins.add(sin(r));
        assertEquals("CA_SIN", type("ATTR_5", sins));
        assertEquals("POSTCODE", type("postal_code", List.of("SW1A 1AA", "EC1A 1BB", "M1 1AE", "K1A 0B1", "M5V 3L9")));
        assertEquals("ZIP", type("postal_code", List.of("45202", "10001", "94105")), "US ZIPs keep the ZIP type");
        assertEquals("NATIONAL_ID", PiiPatterns.SUGGESTED.get("UK_NINO"));
        assertEquals("UK", DiscoveryService.defaultParam1("NATIONAL_ID", "UK_NINO"));
        assertEquals("CA", DiscoveryService.defaultParam1("NATIONAL_ID", "CA_SIN"));
    }

    // ---- 6. empty values do not dilute the ratio ---------------------------------------------------------

    @Test void nullsAndBlanksAreIgnoredInTheValueRatio() {
        List<String> sample = new ArrayList<>(Collections.nCopies(7, (String) null));
        sample.addAll(List.of("a@example.com", "b@example.com", "  ", "c@example.com"));
        DiscoveryService.Scored s = score("contact_value", sample);
        assertEquals("EMAIL", s.piiType());
        assertTrue(s.evidence().contains("3 of 3 non-empty") && s.evidence().contains("8 empty ignored"), s.evidence());
    }

    // ---- 11. samples are not part of the read API --------------------------------------------------------

    @Test void classificationJsonCarriesNoSamples() throws Exception {
        ClassificationEntity e = new ClassificationEntity();
        e.setPiiType("STRUCTURED_DATA");
        e.setSampleValue("j***oe");
        e.setStructuredReview(StructuredReviewCodec.encode(List.of(new StructuredReviewCodec.Field(
                "$.name", "FULL_NAME", 0.9, "J***oe", "SUGGESTED", "FULL_NAME", null, null))));
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(e);
        assertFalse(json.contains("***"), json);
        assertFalse(json.contains("\"sampleValue\":\"") , json);
        assertTrue(json.contains("\"sampleAvailable\":true"), json);
        assertTrue(json.contains("$.name"), "the review itself is still returned: " + json);
        assertEquals("j***oe", e.getSampleValue(), "the stored sample is unchanged");
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private static List<String> names() {
        return List.of("James Smith", "Priya Sharma", "Maria Garcia", "Ahmed Khan", "Olivia Brown", "Wei Zhang");
    }

    private static String type(String column, List<String> samples) {
        DiscoveryService.Scored s = score(column, samples);
        return s == null ? null : s.piiType();
    }

    private static DiscoveryService.Scored score(String column, List<String> samples) {
        return DiscoveryService.scoreLegacy(column, "VARCHAR", PiiPatterns.NAME_HINTS, PiiPatterns.VALUE_HINTS, samples);
    }

    private static String numericType(String column, List<String> samples, boolean key) {
        DiscoveryService.Scored s = numericScore(column, samples, key);
        return s == null ? null : s.piiType();
    }

    private static DiscoveryService.Scored numericScore(String column, List<String> samples, boolean key) {
        return DiscoveryService.score(new DiscoveryService.ColumnInput(column, "BIGINT", PiiPatterns.NAME_HINTS,
                PiiPatterns.VALUE_HINTS, samples, key, Set.of()));
    }

    static String aadhaar(Random r) {
        while (true) {
            StringBuilder body = new StringBuilder().append(2 + r.nextInt(8));
            for (int i = 0; i < 10; i++) body.append(r.nextInt(10));
            for (int d = 0; d < 10; d++) if (PiiPatterns.verhoeffValid(body.toString() + d)) {
                String v = body.toString() + d;
                if (PiiPatterns.looksLikeAadhaar(v)) return v.substring(0, 4) + " " + v.substring(4, 8) + " " + v.substring(8);
            }
        }
    }

    static String sin(Random r) {
        StringBuilder body = new StringBuilder().append(1 + r.nextInt(7));
        for (int i = 0; i < 7; i++) body.append(r.nextInt(10));
        String v = body.toString() + Luhn.checkDigit(body.toString());
        return v.substring(0, 3) + " " + v.substring(3, 6) + " " + v.substring(6);
    }

}
