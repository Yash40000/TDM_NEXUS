package io.forgetdm.provision;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unique columns stay unique (PAN within its 10 characters, email) including against rows already in the
 * target, and a keyed column gives the same value for the same key in every row and table.
 */
class SyntheticUniqueAndKeyedGenerationTest {

    private static final String PAN = "[A-Z]{3}[PCHABGJLFT][A-Z][0-9]{4}[A-Z]";
    private static final long TARGET = 301L;

    // ------------------------------------------------------------------ keyed

    @Test
    void theSameCustomerGetsTheSamePanAndEmailInEveryRowAndTable() throws Exception {
        SyntheticGenService.GenTable customers = new SyntheticGenService.GenTable("customers", 200L, List.of(
                col("customer_id", "SEQUENCE", null, null, true, null, null, null),
                col("pan_number", "NATIONAL_ID", "IN_PAN", null, false, null, null, "customer_id"),
                col("email_id", "EMAIL", "IN", null, false, null, null, "customer_id"),
                col("full_name", "FULL_NAME", "IN", null, false, null, null, null)));
        SyntheticGenService.GenTable accounts = new SyntheticGenService.GenTable("accounts", 600L, List.of(
                col("account_id", "SEQUENCE", null, null, true, null, null, null),
                col("customer_id", "SEQUENCE", null, null, false, "customers", "customer_id", null),
                col("pan", "NATIONAL_ID", "IN_PAN", null, false, null, null, "customer_id"),
                col("email", "EMAIL", "IN", null, false, null, null, "customer_id")));

        Map<String, List<Map<String, String>>> out = csv(service(null).generate(plan(List.of(customers, accounts), "CSV"),
                (percent, stage, message) -> { }));

        Map<String, Map<String, String>> byCustomer = new HashMap<>();
        for (Map<String, String> row : out.get("customers")) {
            assertTrue(row.get("pan_number").matches(PAN), row.toString());
            byCustomer.put(row.get("customer_id"), row);
        }
        Map<String, Integer> accountsPerCustomer = new HashMap<>();
        for (Map<String, String> row : out.get("accounts")) {
            Map<String, String> customer = byCustomer.get(row.get("customer_id"));
            assertNotNull(customer, "account for unknown customer " + row);
            assertEquals(customer.get("pan_number"), row.get("pan"), "PAN follows CUSTOMER_ID across tables");
            assertEquals(customer.get("email_id"), row.get("email"), "email follows CUSTOMER_ID across tables");
            accountsPerCustomer.merge(row.get("customer_id"), 1, Integer::sum);
        }
        assertTrue(accountsPerCustomer.values().stream().anyMatch(n -> n > 1), "some customer has several accounts");
        assertEquals(200, new HashSet<>(out.get("customers").stream().map(r -> r.get("pan_number")).toList()).size(),
                "different customers get different PANs");
    }

    @Test
    void keyedValuesRepeatAcrossRunsWithTheSameSeed() throws Exception {
        SyntheticGenService.GenTable first = new SyntheticGenService.GenTable("customers", 50L, List.of(
                col("customer_id", "SEQUENCE", null, null, true, null, null, null),
                col("pan_number", "NATIONAL_ID", "IN_PAN", null, false, null, null, "customer_id")));
        SyntheticGenService.GenTable later = new SyntheticGenService.GenTable("kyc_documents", 50L, List.of(
                col("document_id", "UUID", null, null, true, null, null, null),
                col("customer_ref", "SEQUENCE", null, null, false, null, null, null),
                col("pan_on_file", "NATIONAL_ID", "IN_PAN", null, false, null, null, "customer_ref")));

        List<Map<String, String>> customers = csv(service(null).generate(plan(List.of(first), "CSV"), (p, s, m) -> { })).get("customers");
        List<Map<String, String>> documents = csv(service(null).generate(plan(List.of(later), "CSV"), (p, s, m) -> { })).get("kyc_documents");

        for (int i = 0; i < 50; i++) {
            assertEquals(customers.get(i).get("customer_id"), documents.get(i).get("customer_ref"));
            assertEquals(customers.get(i).get("pan_number"), documents.get(i).get("pan_on_file"),
                    "a separate run and table still gives customer " + customers.get(i).get("customer_id") + " the same PAN");
        }
    }

    @Test
    void aUniqueColumnCannotFollowAKeyThatRepeats() {
        SyntheticGenService.GenTable parents = new SyntheticGenService.GenTable("customers", 10L, List.of(
                col("customer_id", "SEQUENCE", null, null, true, null, null, null)));
        SyntheticGenService.GenTable accounts = new SyntheticGenService.GenTable("accounts", 30L, List.of(
                col("customer_id", "SEQUENCE", null, null, false, "customers", "customer_id", null),
                col("pan", "NATIONAL_ID", "IN_PAN", null, true, null, null, "customer_id")));
        ApiException error = assertThrows(ApiException.class, () -> service(null).generate(
                plan(List.of(parents, accounts), "CSV"), (p, s, m) -> { }));
        assertTrue(error.getMessage().contains("must be unique, but it follows customer_id"), error.getMessage());
    }

    @Test
    void aKeyColumnMustBeInTheSameTable() {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("customers", 10L, List.of(
                col("customer_id", "SEQUENCE", null, null, true, null, null, null),
                col("pan_number", "NATIONAL_ID", "IN_PAN", null, false, null, null, "cust_no")));
        ApiException error = assertThrows(ApiException.class, () -> service(null).generate(plan(List.of(t), "CSV"), (p, s, m) -> { }));
        assertTrue(error.getMessage().contains("which is not a column of customers"), error.getMessage());
    }

    // ------------------------------------------------------------------ unique

    @Test
    void keyedCollisionFailsRatherThanChangingTheValueInOneTable() throws Exception {
        String url = target("CREATE TABLE \"CUSTOMER_PII_TEST\" (\"CUSTOMER_ID\" BIGINT, \"PAN_NUMBER\" VARCHAR(10) UNIQUE)");
        SyntheticGenService gen = service(url);
        var columns = List.of(
                col("CUSTOMER_ID", "SEQUENCE", null, null, true, null, null, null),
                col("PAN_NUMBER", "NATIONAL_ID", "IN_PAN", null, false, null, null, "CUSTOMER_ID"));
        var plan = dbPlan(columns, 1L);
        gen.generate(plan, (p, s, m) -> { });
        Exception error = assertThrows(Exception.class, () -> gen.generate(plan, (p, s, m) -> { }));
        assertTrue(error.getMessage().contains("cross-table consistency"), error.getMessage());
        assertEquals(1L, count(url, "SELECT COUNT(*) FROM \"CUSTOMER_PII_TEST\""));
    }

    @Test
    void uniqueKeyedNamesMatchNonUniqueNamesAcrossTables() throws Exception {
        var unique = new SyntheticGenService.GenTable("unique_names", 1L, List.of(
                col("id", "SEQUENCE", null, null, true, null, null, null),
                col("name", "FULL_NAME", "IN", null, true, null, null, "id")));
        var repeated = new SyntheticGenService.GenTable("names", 1L, List.of(
                col("id", "SEQUENCE", null, null, true, null, null, null),
                col("name", "FULL_NAME", "IN", null, false, null, null, "id")));
        var result = csv(service(null).generate(plan(List.of(unique, repeated), "CSV"), (p, s, m) -> { }));
        assertEquals(result.get("unique_names").get(0).get("name"), result.get("names").get(0).get("name"));
    }

    @Test
    void aUniquePanStaysUniqueAndValidInItsTenCharacters() throws Exception {
        SyntheticGenService.GenTable t = new SyntheticGenService.GenTable("pan_master", 150_000L, List.of(
                col("pan_number", "NATIONAL_ID", "IN_PAN", null, true, null, null, null)));
        List<Map<String, String>> rows = csv(service(null).generate(plan(List.of(t), "CSV"), (p, s, m) -> { })).get("pan_master");
        Set<String> seen = new HashSet<>();
        for (Map<String, String> row : rows) {
            String pan = row.get("pan_number");
            assertTrue(pan.matches(PAN), pan);
            assertTrue(seen.add(pan), "duplicate PAN " + pan);
        }
        assertEquals(150_000, seen.size());
    }

    @Test
    void anAppendRunStaysUniqueAgainstTheRowsAlreadyInTheTable() throws Exception {
        String url = target("""
                CREATE TABLE "CUSTOMER_PII_TEST" (
                  "CUSTOMER_ID" BIGINT PRIMARY KEY,
                  "PAN_NUMBER" VARCHAR(10) NOT NULL,
                  "EMAIL_ID" VARCHAR(255) NOT NULL,
                  "FULL_NAME" VARCHAR(120),
                  CONSTRAINT "UQ_CUSTOMER_PII_TEST_PAN" UNIQUE ("PAN_NUMBER"),
                  CONSTRAINT "UQ_CUSTOMER_PII_TEST_EMAIL" UNIQUE ("EMAIL_ID")
                )
                """);
        SyntheticGenService gen = service(url);
        SyntheticGenService.GenPlan plan = dbPlan(List.of(col("CUSTOMER_ID", "SEQUENCE", null, null, true, null, null, null),
                col("PAN_NUMBER", "NATIONAL_ID", "IN_PAN", null, false, null, null, null),
                col("EMAIL_ID", "EMAIL", "IN", null, false, null, null, null),
                col("FULL_NAME", "FULL_NAME", "IN", null, false, null, null, null)), 3_000L);

        gen.generate(plan);
        gen.generate(plan);   // same plan, same seed, rows already there

        assertEquals(6_000L, count(url, "SELECT COUNT(*) FROM \"CUSTOMER_PII_TEST\""));
        assertEquals(6_000L, count(url, "SELECT COUNT(DISTINCT \"PAN_NUMBER\") FROM \"CUSTOMER_PII_TEST\""));
        assertEquals(6_000L, count(url, "SELECT COUNT(DISTINCT \"EMAIL_ID\") FROM \"CUSTOMER_PII_TEST\""));
        assertEquals(6_000L, count(url, "SELECT MAX(\"CUSTOMER_ID\") FROM \"CUSTOMER_PII_TEST\""));
        for (String pan : new JdbcTemplate(new DriverManagerDataSource(url))
                .queryForList("SELECT \"PAN_NUMBER\" FROM \"CUSTOMER_PII_TEST\"", String.class)) {
            assertTrue(pan.matches(PAN), pan);
        }
    }

    @Test
    void storedValuesAreAvoidedEvenWithoutAnAppendOffset() throws Exception {
        // The database fills CUSTOMER_ID, and the internal entry point skips the offsets, so the second run makes
        // exactly the first run's values. Each clash with a stored value must move to a free one.
        String url = target("""
                CREATE TABLE "CUSTOMER_PII_TEST" (
                  "CUSTOMER_ID" BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                  "PAN_NUMBER" VARCHAR(10) NOT NULL,
                  "EMAIL_ID" VARCHAR(255) NOT NULL,
                  CONSTRAINT "UQ_PAN_2" UNIQUE ("PAN_NUMBER"),
                  CONSTRAINT "UQ_EMAIL_2" UNIQUE ("EMAIL_ID")
                )
                """);
        SyntheticGenService gen = service(url);
        SyntheticGenService.GenPlan plan = dbPlan(List.of(
                col("PAN_NUMBER", "NATIONAL_ID", "IN_PAN", null, false, null, null, null),
                col("EMAIL_ID", "EMAIL", "IN", null, false, null, null, null)), 2_000L);

        gen.generate(plan, (p, s, m) -> { });
        gen.generate(plan, (p, s, m) -> { });

        assertEquals(4_000L, count(url, "SELECT COUNT(DISTINCT \"PAN_NUMBER\") FROM \"CUSTOMER_PII_TEST\""));
        assertEquals(4_000L, count(url, "SELECT COUNT(DISTINCT \"EMAIL_ID\") FROM \"CUSTOMER_PII_TEST\""));
    }

    @Test
    void aNumberThatMakesAValueUniqueReplacesItsEndInsteadOfBeingCutOff() throws Exception {
        // 26^2 two-letter codes cannot cover 5,000 rows, so most values need a number ("AB-4321" is 7 characters),
        // and the column is 6 wide. Cutting the number off would repeat earlier values.
        String url = target("""
                CREATE TABLE "BRANCH" ("BRANCH_CODE" VARCHAR(6) NOT NULL, CONSTRAINT "UQ_BRANCH" UNIQUE ("BRANCH_CODE"))
                """);
        SyntheticGenService gen = service(url);
        gen.generate(dbPlan("BRANCH", List.of(col("BRANCH_CODE", "ALPHA", "2", null, false, null, null, null)), 5_000L),
                (p, s, m) -> { });
        assertEquals(5_000L, count(url, "SELECT COUNT(DISTINCT \"BRANCH_CODE\") FROM \"BRANCH\""));
        assertEquals(0L, count(url, "SELECT COUNT(*) FROM \"BRANCH\" WHERE LENGTH(\"BRANCH_CODE\") > 6"));
    }

    // ---------------------------------------------------------------- helpers

    private static SyntheticGenService.GenColumn col(String name, String generator, String p1, String p2, boolean pk,
                                                     String fkTable, String fkColumn, String keyColumn) {
        return new SyntheticGenService.GenColumn(name, generator, p1, p2, pk, fkTable, fkColumn, "VARCHAR",
                null, null, null, keyColumn);
    }

    private static SyntheticGenService.GenPlan plan(List<SyntheticGenService.GenTable> tables, String receiver) {
        return new SyntheticGenService.GenPlan("unique-keyed", tables, 42L, receiver, null, null, false, false,
                null, null, null, List.of(), 1000, 0, false, 0, false, "SINGLE", null, null);
    }

    private static SyntheticGenService.GenPlan dbPlan(List<SyntheticGenService.GenColumn> columns, long rows) {
        return dbPlan("CUSTOMER_PII_TEST", columns, rows);
    }

    private static SyntheticGenService.GenPlan dbPlan(String table, List<SyntheticGenService.GenColumn> columns, long rows) {
        return new SyntheticGenService.GenPlan("unique-append", List.of(new SyntheticGenService.GenTable(table, rows, columns)),
                42L, "DB", TARGET, "PUBLIC", false, false, null, "INSERT", "NONE", List.of(), 500, 0, false, 0, false,
                "SINGLE", null, null);
    }

    private static SyntheticGenService service(String url) {
        DataSourceService dataSources = mock(DataSourceService.class);
        if (url != null) {
            DataSourceEntity ds = new DataSourceEntity();
            ds.setId(TARGET);
            ds.setName("target-" + TARGET);
            ds.setKind("H2");
            ds.setJdbcUrl(url);
            when(dataSources.get(TARGET)).thenReturn(ds);
            when(dataSources.getTargetCapable(TARGET)).thenReturn(ds);
        }
        return new SyntheticGenService(dataSources, new ConnectionFactory(),
                new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:unique_meta_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1")),
                mock(AuditService.class), 1, 2555);
    }

    private static String target(String ddl) throws Exception {
        String url = "jdbc:h2:mem:unique_target_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            st.execute(ddl);
        }
        return url;
    }

    private static long count(String url, String sql) {
        return new JdbcTemplate(new DriverManagerDataSource(url)).queryForObject(sql, Long.class);
    }

    /** CSV receiver output as rows per table (the generated values here contain no commas or quotes). */
    @SuppressWarnings("unchecked")
    private static Map<String, List<Map<String, String>>> csv(Map<String, Object> result) {
        Map<String, List<Map<String, String>>> out = new LinkedHashMap<>();
        for (Map<String, String> file : (List<Map<String, String>>) result.get("files")) {
            String[] lines = file.get("content").split("\n");
            String[] header = lines[0].split(",", -1);
            List<Map<String, String>> rows = new ArrayList<>();
            for (int i = 1; i < lines.length; i++) {
                String[] cells = lines[i].split(",", -1);
                Map<String, String> row = new LinkedHashMap<>();
                for (int c = 0; c < header.length; c++) row.put(header[c], c < cells.length ? cells[c] : "");
                rows.add(row);
            }
            out.put(file.get("name").replaceFirst("\\.csv$", ""), rows);
        }
        return out;
    }
}
