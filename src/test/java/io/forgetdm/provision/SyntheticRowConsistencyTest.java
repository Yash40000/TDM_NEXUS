package io.forgetdm.provision;

import io.forgetdm.audit.AuditService;
import io.forgetdm.core.synth.Generators;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Fields that describe the same person or address in a row stay consistent when the designer asks for it. */
class SyntheticRowConsistencyTest {

    private static SyntheticGenService.GenColumn col(String name, String generator, String p1, String p2) {
        return new SyntheticGenService.GenColumn(name, generator, p1, p2, false, null, null, "VARCHAR", null, null);
    }

    private static SyntheticGenService.GenColumn col(String name, String generator) { return col(name, generator, null, null); }

    private static Map<String, List<String>> fixes(List<SyntheticConsistencyChecks.Finding> findings) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        for (SyntheticConsistencyChecks.Finding f : findings) out.put(f.column(), List.of(f.kind(), f.generator(), f.param1(), f.param2()));
        return out;
    }

    @Test
    void theScreenshotDesignFlagsTheIndependentFullName() {
        SyntheticGenService.GenTable customers = new SyntheticGenService.GenTable("customers", 10L, List.of(
                col("customer_id", "SEQUENCE", "88884884", null), col("first_name", "FIRST_NAME"), col("last_name", "LAST_NAME"),
                col("email", "TEMPLATE", "${first_name}.${last_name}@${domain}", null), col("phone", "PHONE"),
                col("address", "ADDRESS_BY_COUNTRY", "US", "OH"), col("fullname", "FULL_NAME")));
        Map<String, List<String>> fixes = fixes(SyntheticConsistencyChecks.check(List.of(customers)));
        assertEquals(List.of("NAME", "TEMPLATE", "${first_name} ${last_name}", ""), fixes.get("fullname"));
        assertEquals(1, fixes.size(), fixes.toString());
    }

    @Test
    void emailUsernameAgeCardAndAddressSuggestions() {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("party", 10L, List.of(
                col("cust_first_name", "FIRST_NAME"), col("cust_last_name", "LAST_NAME"), col("customer_name", "FULL_NAME"),
                col("email_address", "EMAIL"), col("user_name", "USERNAME"),
                col("dob", "DOB_ADULT"), col("age", "AGE"),
                col("card_number", "CREDIT_CARD_VISA"), col("card_last4", "NUMERIC_STRING", "4", null),
                col("street", "STREET_ADDRESS"), col("city", "CITY"), col("state", "STATE_BY_COUNTRY", "US", null), col("zip", "ZIP"),
                col("mailing_address", "ADDRESS_BY_COUNTRY")));
        Map<String, List<String>> fixes = fixes(SyntheticConsistencyChecks.check(List.of(t)));
        assertEquals("${cust_first_name} ${cust_last_name}", fixes.get("customer_name").get(2));
        assertEquals("${cust_first_name | lower}.${cust_last_name | lower}${row}@${domain}", fixes.get("email_address").get(2));
        assertEquals("${cust_first_name | left(1) | lower}${cust_last_name | lower}${row}", fixes.get("user_name").get(2));
        assertEquals("${dob | age}", fixes.get("age").get(2));
        assertEquals("${card_number | digits | right(4)}", fixes.get("card_last4").get(2));
        assertEquals(List.of("LOCATION", "STATE", "", ""), fixes.get("state"));
        assertEquals("${street}, ${city}, ${state} ${zip}", fixes.get("mailing_address").get(2));
        assertTrue(fixes.containsKey("email_address"));
        assertEquals(7, fixes.size(), fixes.toString());
    }

    @Test
    void lookalikeNamesAreNotMistakenForPersonOrAddressFields() {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("loans", 10L, List.of(
                col("first_name", "FIRST_NAME"), col("last_name", "LAST_NAME"), col("product_name", "ALPHA"),
                col("company_name", "COMPANY"), col("loan_state", "ENUM"), col("ip_address", "IPV4"),
                col("email_address", "TEMPLATE", "${first_name}@${domain}", null), col("pan_number", "ALPHANUMERIC"),
                col("full_name", "TEMPLATE", "${first_name} ${last_name}", null)));
        assertTrue(SyntheticConsistencyChecks.check(List.of(t)).isEmpty());
    }

    @Test
    void appliedFixesProduceRowsThatAgree() throws Exception {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("customers", 40L, List.of(
                col("customer_id", "SEQUENCE", "C", null), col("first_name", "FIRST_NAME", "IN", null), col("last_name", "LAST_NAME", "IN", null),
                col("full_name", "TEMPLATE", "${first_name} ${last_name}", null),
                col("email", "TEMPLATE", "${first_name | lower}.${last_name | lower}${row}@${domain}", null),
                col("initials", "TEMPLATE", "${first_name | left(1) | upper}${last_name | left(1) | upper}", null),
                col("dob", "DOB_ADULT"), col("age", "TEMPLATE", "${dob | age}", null),
                col("card_number", "CREDIT_CARD_VISA"), col("card_last4", "TEMPLATE", "${card_number | digits | right(4)}", null),
                col("city", "CITY_BY_COUNTRY", "IN", null), col("state", "STATE_BY_COUNTRY", "IN", null), col("zip", "POSTAL_BY_COUNTRY", "IN", null),
                col("full_address", "TEMPLATE", "${city}, ${state} ${zip}", null)));
        SyntheticGenService gen = new SyntheticGenService(mock(DataSourceService.class), new ConnectionFactory(),
                new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:rowcons_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1")),
                mock(AuditService.class), 1, 2555);
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan("row-consistency", List.of(t), 7L, "CSV",
                null, null, false, false, null, null, null, List.of(), 100, 0, false, 0, false, "SINGLE", null, null);
        Map<String, Object> result = gen.generate(plan, (percent, stage, message) -> { });
        @SuppressWarnings("unchecked")
        List<Map<String, String>> files = (List<Map<String, String>>) result.get("files");
        String[] lines = files.get(0).get("content").split("\n");
        List<String> header = List.of(lines[0].split(","));
        Set<String> indianTuples = Set.of("Mumbai,MH,400001", "Pune,MH,411001", "Bengaluru,KA,560001", "Mysuru,KA,570001",
                "Delhi,DL,110001", "New Delhi,DL,110011", "Chennai,TN,600001", "Coimbatore,TN,641001",
                "Hyderabad,TS,500001", "Jaipur,RJ,302001", "Ahmedabad,GJ,380001", "Kolkata,WB,700001");
        List<String> problems = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String[] v = lines[i].split(",", -1);
            java.util.function.Function<String, String> f = name -> v[header.indexOf(name)];
            if (!f.apply("full_name").equals(f.apply("first_name") + " " + f.apply("last_name"))) problems.add("full name row " + i);
            if (!f.apply("email").startsWith((f.apply("first_name") + "." + f.apply("last_name")).toLowerCase() + i + "@")) problems.add("email row " + i + " " + f.apply("email"));
            if (!f.apply("initials").equals(("" + f.apply("first_name").charAt(0) + f.apply("last_name").charAt(0)).toUpperCase())) problems.add("initials row " + i);
            int age = Period.between(LocalDate.parse(f.apply("dob")), LocalDate.now()).getYears();
            if (!f.apply("age").equals(String.valueOf(age))) problems.add("age row " + i);
            String digits = f.apply("card_number").replaceAll("\\D", "");
            if (!f.apply("card_last4").equals(digits.substring(digits.length() - 4))) problems.add("last4 row " + i);
            if (!indianTuples.contains(f.apply("city") + "," + f.apply("state") + "," + f.apply("zip"))) problems.add("location row " + i + " " + f.apply("city") + "/" + f.apply("state"));
        }
        assertTrue(problems.isEmpty(), String.join("; ", problems));
    }

    @Test
    void byCountryFieldsOfOneRowShareOneTuple() {
        Random r = new Random(1);
        var city = Generators.of("CITY_BY_COUNTRY", "US", null, 11L, "customers.city");
        var state = Generators.of("STATE_BY_COUNTRY", "US", null, 11L, "customers.state");
        var zip = Generators.of("POSTAL_BY_COUNTRY", "US", null, 11L, "customers.zip");
        var address = Generators.of("ADDRESS_BY_COUNTRY", "US", null, 11L, "customers.address");
        for (long row = 1; row <= 200; row++) {
            String c = city.apply(row, r), s = state.apply(row, r), z = zip.apply(row, r);
            assertTrue(address.apply(row, r).endsWith(", " + c + ", " + s + " " + z), "row " + row);
        }
    }

    @Test
    void templatePreviewRendersSampleValuesAndReportsMistakes() {
        Map<String, Object> ok = SyntheticGenService.templatePreview("${first_name | left(1)}. ${last_name | upper} #${row}",
                Map.of("first_name", "Maria", "last_name", "Lopez"));
        assertEquals("M. LOPEZ #1", ok.get("output"));
        assertEquals(List.of("first_name", "last_name", "row"), ok.get("fields"));
        Map<String, Object> bad = SyntheticGenService.templatePreview("${first_name | shout}", Map.of());
        assertTrue(String.valueOf(bad.get("error")).contains("Unknown function 'shout'"), bad.toString());
        assertTrue(String.valueOf(SyntheticGenService.templatePreview("", Map.of()).get("error")).contains("empty"));
    }

    @Test
    void aGeneratedFullAddressLeadsItsCityStateAndPostcode() {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("customers", 10L, List.of(
                col("address", "ADDRESS_BY_COUNTRY", "IN", null), col("city", "CITY"), col("state", "STATE_BY_COUNTRY", "IN", null),
                col("zip", "POSTAL_BY_COUNTRY")));
        Map<String, List<String>> fixes = fixes(SyntheticConsistencyChecks.check(List.of(t)));
        assertEquals(List.of("LOCATION", "CITY_BY_COUNTRY", "IN", ""), fixes.get("city"));
        assertEquals(List.of("LOCATION", "POSTAL_BY_COUNTRY", "IN", ""), fixes.get("zip"));
        assertEquals(2, fixes.size(), "the address keeps its street and the matching state is left alone: " + fixes);
        // Default country is US, and the order of states does not matter.
        SyntheticGenService.GenTable us = new SyntheticGenService.GenTable("customers", 10L, List.of(
                col("address", "ADDRESS_BY_COUNTRY", "US", "OH|TX"), col("city", "CITY_BY_COUNTRY", null, "TX,OH")));
        assertTrue(SyntheticConsistencyChecks.check(List.of(us)).isEmpty());
    }

    @Test
    void withoutAStreetColumnTheFullAddressAndItsPartsMoveToOnePlace() {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("customers", 10L, List.of(
                col("address", "STREET_ADDRESS"), col("city", "CITY"), col("state", "STATE")));
        Map<String, List<String>> fixes = fixes(SyntheticConsistencyChecks.check(List.of(t)));
        assertEquals(List.of("ADDRESS", "ADDRESS_BY_COUNTRY", "US", ""), fixes.get("address"));
        assertEquals(List.of("LOCATION", "CITY_BY_COUNTRY", "US", ""), fixes.get("city"));
        assertEquals(List.of("LOCATION", "STATE_BY_COUNTRY", "US", ""), fixes.get("state"));
    }

    @Test
    void aCardTypeColumnFollowsTheCardNumber() {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("cards", 10L, List.of(
                col("card_number", "CREDIT_CARD"), col("card_type", "ENUM", "VISA|MASTERCARD", null), col("product_type", "ENUM")));
        Map<String, List<String>> fixes = fixes(SyntheticConsistencyChecks.check(List.of(t)));
        assertEquals(List.of("CARD_BRAND", "TEMPLATE", "${card_number | cardbrand}", ""), fixes.get("card_type"));
        assertEquals(1, fixes.size(), fixes.toString());
    }
}
