package io.forgetdm.provision;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SyntheticMultiSystemTargetTest {

    private static final String TARGET_ONE_URL = "jdbc:h2:mem:synthetic_multi_target_one;DB_CLOSE_DELAY=-1";
    private static final String TARGET_TWO_URL = "jdbc:h2:mem:synthetic_multi_target_two;DB_CLOSE_DELAY=-1";
    private static final String TARGET_THREE_URL = "jdbc:h2:mem:synthetic_multi_target_three;DB_CLOSE_DELAY=-1";
    private static final String TARGET_FOUR_URL = "jdbc:h2:mem:synthetic_multi_target_four;DB_CLOSE_DELAY=-1";
    private static final String TARGET_FIVE_URL = "jdbc:h2:mem:synthetic_multi_target_five;DB_CLOSE_DELAY=-1";

    @Test
    void loadsOneLogicalDatasetIntoDifferentPhysicalTargets() throws Exception {
        resetTarget(TARGET_ONE_URL, """
                DROP TABLE IF EXISTS "pg_customer";
                CREATE TABLE "pg_customer" (
                  "cust_id" BIGINT PRIMARY KEY,
                  "full_nm" VARCHAR(120)
                );
                """);
        resetTarget(TARGET_TWO_URL, """
                DROP TABLE IF EXISTS "ora_party";
                CREATE TABLE "ora_party" (
                  "party_no" BIGINT PRIMARY KEY,
                  "party_name" VARCHAR(120)
                );
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(101L)).thenReturn(target(101L, TARGET_ONE_URL));
        when(dataSources.get(202L)).thenReturn(target(202L, TARGET_TWO_URL));
        when(dataSources.getTargetCapable(101L)).thenReturn(target(101L, TARGET_ONE_URL));
        when(dataSources.getTargetCapable(202L)).thenReturn(target(202L, TARGET_TWO_URL));
        SyntheticGenService gen = new SyntheticGenService(
                dataSources,
                new ConnectionFactory(),
                new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:synthetic_multi_meta;DB_CLOSE_DELAY=-1")),
                mock(AuditService.class),
                2,
                2555);

        SyntheticGenService.GenTable customer = new SyntheticGenService.GenTable("customer", 25L, List.of(
                new SyntheticGenService.GenColumn("customer_id", "SEQUENCE", "", "", true, null, null, "BIGINT", null, null),
                new SyntheticGenService.GenColumn("full_name", "FULL_NAME", "US", "ANY", false, null, null, "VARCHAR", null, null)
        ));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan("multi-system", List.of(customer), 77L,
                "DB", null, null, false, false, null, "REPLACE", "DELETE", List.of(),
                500, 0, false, 1000, false, "SINGLE", null, null, List.of(
                new SyntheticGenService.TargetSystem("postgres-like", 101L, "PUBLIC",
                        false, false, null, "REPLACE", "DELETE", List.of(), 500, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("customer", "pg_customer", List.of(
                                new SyntheticGenService.ColumnProjection("customer_id", "cust_id", "BIGINT"),
                                new SyntheticGenService.ColumnProjection("full_name", "full_nm", "VARCHAR")
                        )))),
                new SyntheticGenService.TargetSystem("oracle-like", 202L, "PUBLIC",
                        false, false, null, "REPLACE", "DELETE", List.of(), 500, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("customer", "ora_party", List.of(
                                new SyntheticGenService.ColumnProjection("customer_id", "party_no", "BIGINT"),
                                new SyntheticGenService.ColumnProjection("full_name", "party_name", "VARCHAR")
                        ))))
        ));

        Map<String, Object> result = gen.generate(plan);

        assertEquals(true, result.get("multiSystem"));
        assertEquals(25L, count(TARGET_ONE_URL, "SELECT COUNT(*) FROM \"pg_customer\""));
        assertEquals(25L, count(TARGET_TWO_URL, "SELECT COUNT(*) FROM \"ora_party\""));
        assertEquals(
                rows(TARGET_ONE_URL, "SELECT \"cust_id\" id, \"full_nm\" name FROM \"pg_customer\" ORDER BY \"cust_id\""),
                rows(TARGET_TWO_URL, "SELECT \"party_no\" id, \"party_name\" name FROM \"ora_party\" ORDER BY \"party_no\"")
        );
        assertTrue(((List<?>) result.get("targets")).size() == 2);
    }

    @Test
    void remapsDerivedColumnsAndEnforcesTargetCheckRules() throws Exception {
        resetTarget(TARGET_THREE_URL, """
                DROP TABLE IF EXISTS "acct";
                CREATE TABLE "acct" (
                  "id" BIGINT PRIMARY KEY,
                  "fname" VARCHAR(80),
                  "lname" VARCHAR(80),
                  "stat_cd" VARCHAR(20) CHECK ("stat_cd" IN ('OPEN','CLOSED')),
                  "email_addr" VARCHAR(160)
                );
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(303L)).thenReturn(target(303L, TARGET_THREE_URL));
        when(dataSources.getTargetCapable(303L)).thenReturn(target(303L, TARGET_THREE_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable account = new SyntheticGenService.GenTable("account", 40L, List.of(
                new SyntheticGenService.GenColumn("account_id", "SEQUENCE", "", "", true, null, null, "BIGINT", null, null),
                new SyntheticGenService.GenColumn("first_name", "FIRST_NAME", "US", "ANY", false, null, null, "VARCHAR", null, null),
                new SyntheticGenService.GenColumn("last_name", "LAST_NAME", "US", "", false, null, null, "VARCHAR", null, null),
                new SyntheticGenService.GenColumn("status", "LITERAL", "BAD", "", false, null, null, "VARCHAR", null, null),
                new SyntheticGenService.GenColumn("email", "TEMPLATE", "${first_name:lower}.${last_name:lower}@${domain}", "", false, null, null, "VARCHAR", null, null)
        ));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan("multi-derived", List.of(account), 91L,
                "DB", null, null, false, false, null, "REPLACE", "DELETE", List.of(),
                500, 0, false, 1000, false, "SINGLE", null, null, List.of(
                new SyntheticGenService.TargetSystem("h2-target", 303L, "PUBLIC",
                        false, false, null, "REPLACE", "DELETE", List.of(), 500, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("account", "acct", List.of(
                                new SyntheticGenService.ColumnProjection("account_id", "id", "BIGINT"),
                                new SyntheticGenService.ColumnProjection("first_name", "fname", "VARCHAR"),
                                new SyntheticGenService.ColumnProjection("last_name", "lname", "VARCHAR"),
                                new SyntheticGenService.ColumnProjection("status", "stat_cd", "VARCHAR"),
                                new SyntheticGenService.ColumnProjection("email", "email_addr", "VARCHAR")
                        ))))
        ));

        Map<String, Object> result = gen.generate(plan);

        assertEquals(true, result.get("multiSystem"));
        assertEquals(40L, count(TARGET_THREE_URL, "SELECT COUNT(*) FROM \"acct\""));
        assertEquals(0L, count(TARGET_THREE_URL, "SELECT COUNT(*) FROM \"acct\" WHERE \"stat_cd\" NOT IN ('OPEN','CLOSED')"));
        assertEquals(0L, count(TARGET_THREE_URL, "SELECT COUNT(*) FROM \"acct\" WHERE \"email_addr\" NOT LIKE '%@%'"));
    }

    @Test
    void planSummaryUsesStreamingReplayForLargeMultiTargetRuns() {
        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(101L)).thenReturn(target(101L, TARGET_ONE_URL));
        when(dataSources.getTargetCapable(101L)).thenReturn(target(101L, TARGET_ONE_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable customer = new SyntheticGenService.GenTable("customer", 600_000L, List.of(
                new SyntheticGenService.GenColumn("customer_id", "SEQUENCE", "", "", true, null, null, "BIGINT", null, null),
                new SyntheticGenService.GenColumn("full_name", "FULL_NAME", "US", "ANY", false, null, null, "VARCHAR", null, null)
        ));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan("large-multi-system", List.of(customer), 77L,
                "DB", null, null, false, false, null, "INSERT", "NONE", List.of(),
                5000, 0, false, 1000, false, "LOCAL_PARTITIONED", 4, null, List.of(
                new SyntheticGenService.TargetSystem("postgres-like", 101L, "PUBLIC",
                        false, false, null, "INSERT", "NONE", List.of(), 5000, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("customer", "pg_customer", List.of(
                                new SyntheticGenService.ColumnProjection("customer_id", "cust_id", "BIGINT"),
                                new SyntheticGenService.ColumnProjection("full_name", "full_nm", "VARCHAR")
                        ))))
        ));

        Map<String, Object> summary = gen.planSummary(plan);

        assertEquals(true, summary.get("multiSystem"));
        assertEquals("STREAMING_REPLAY", summary.get("memoryMode"));
        assertEquals("STREAMING_REPLAY_PER_TARGET", summary.get("writeMode"));
    }

    @Test
    void freshDirectAppendReservesEachProjectedSequenceWithoutDemandingOtherApplicationColumns() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "core_customer";
                CREATE TABLE "core_customer" ("core_id" BIGINT PRIMARY KEY);
                INSERT INTO "core_customer" ("core_id") VALUES (40);
                """);
        resetTarget(TARGET_FIVE_URL, """
                DROP TABLE IF EXISTS "card_customer";
                CREATE TABLE "card_customer" ("card_id" BIGINT PRIMARY KEY);
                INSERT INTO "card_customer" ("card_id") VALUES (90);
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.get(505L)).thenReturn(target(505L, TARGET_FIVE_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(505L)).thenReturn(target(505L, TARGET_FIVE_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable logicalCustomer = new SyntheticGenService.GenTable("customer", 2L, List.of(
                new SyntheticGenService.GenColumn("core_id", "SEQUENCE", "", "", true,
                        null, null, "BIGINT", null, null),
                new SyntheticGenService.GenColumn("card_id", "SEQUENCE", "", "", true,
                        null, null, "BIGINT", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-projected-append", List.of(logicalCustomer), 123L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(
                        new SyntheticGenService.TargetSystem("core", 404L, "PUBLIC",
                                false, false, null, "INSERT", "NONE", List.of(),
                                100, 0, false, 1000, false,
                                List.of(new SyntheticGenService.TableProjection("customer", "core_customer", List.of(
                                        new SyntheticGenService.ColumnProjection("core_id", "core_id", "BIGINT"))))),
                        new SyntheticGenService.TargetSystem("cards", 505L, "PUBLIC",
                                false, false, null, "INSERT", "NONE", List.of(),
                                100, 0, false, 1000, false,
                                List.of(new SyntheticGenService.TableProjection("customer", "card_customer", List.of(
                                        new SyntheticGenService.ColumnProjection("card_id", "card_id", "BIGINT")))))),
                "FRESH", "fresh-projected-1", "2026-08-23T00:00:00Z");

        Map<String, Object> result = gen.generate(plan);

        assertEquals(true, result.get("multiSystem"));
        assertEquals(42L, count(TARGET_FOUR_URL, "SELECT MAX(\"core_id\") FROM \"core_customer\""));
        assertEquals(92L, count(TARGET_FIVE_URL, "SELECT MAX(\"card_id\") FROM \"card_customer\""));
    }

    @Test
    void freshClearingRouteDoesNotRejectExistingPaddedSequenceRows() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "replace_customer";
                CREATE TABLE "replace_customer" ("customer_code" VARCHAR(20) PRIMARY KEY);
                INSERT INTO "replace_customer" ("customer_code") VALUES ('C0001');
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable logicalCustomer = new SyntheticGenService.GenTable("customer", 1L, List.of(
                new SyntheticGenService.GenColumn("customer_code", "PADDED_SEQUENCE", "4", "C", true,
                        null, null, "VARCHAR", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-clearing-padded", List.of(logicalCustomer), 456L, "DB",
                null, null, false, false, null, "INSERT", "DELETE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(new SyntheticGenService.TargetSystem("replace", 404L, "PUBLIC",
                        false, false, null, "INSERT", "DELETE", List.of(),
                        100, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("customer", "replace_customer", List.of(
                                new SyntheticGenService.ColumnProjection("customer_code", "customer_code", "VARCHAR")))))),
                "FRESH", "fresh-clearing-1", "2026-08-23T00:00:00Z");

        gen.generate(plan);

        assertEquals(1L, count(TARGET_FOUR_URL, "SELECT COUNT(*) FROM \"replace_customer\""));
        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"replace_customer\" WHERE \"customer_code\" = 'C0001'"));
    }

    @Test
    void freshInsertWithoutPreparationReservesCommonPaddedRangeAcrossTargets() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "core_tax_id";
                CREATE TABLE "core_tax_id" ("tax_id" VARCHAR(20) PRIMARY KEY);
                INSERT INTO "core_tax_id" ("tax_id") VALUES ('TST-000000009');
                """);
        resetTarget(TARGET_FIVE_URL, """
                DROP TABLE IF EXISTS "card_tax_id";
                CREATE TABLE "card_tax_id" ("party_tax_id" VARCHAR(20) PRIMARY KEY);
                INSERT INTO "card_tax_id" ("party_tax_id") VALUES ('TST-000000025');
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.get(505L)).thenReturn(target(505L, TARGET_FIVE_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(505L)).thenReturn(target(505L, TARGET_FIVE_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable customer = new SyntheticGenService.GenTable("customer", 2L, List.of(
                new SyntheticGenService.GenColumn("tax_identifier", "PADDED_SEQUENCE", "9", "TST-", true,
                        null, null, "VARCHAR", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-padded-append", List.of(customer), 789L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "LOCAL_PARTITIONED", 2, null,
                List.of(
                        new SyntheticGenService.TargetSystem("core", 404L, "PUBLIC",
                                false, false, null, "INSERT", "NONE", List.of(),
                                100, 0, false, 1000, false,
                                List.of(new SyntheticGenService.TableProjection("customer", "core_tax_id", List.of(
                                        new SyntheticGenService.ColumnProjection("tax_identifier", "tax_id", "VARCHAR"))))),
                        new SyntheticGenService.TargetSystem("cards", 505L, "PUBLIC",
                                false, false, null, "INSERT", "NONE", List.of(),
                                100, 0, false, 1000, false,
                                List.of(new SyntheticGenService.TableProjection("customer", "card_tax_id", List.of(
                                        new SyntheticGenService.ColumnProjection("tax_identifier", "party_tax_id", "VARCHAR")))))),
                "FRESH", "fresh-padded-1", "2026-08-23T00:00:00Z");

        gen.generate(plan);

        assertEquals(3L, count(TARGET_FOUR_URL, "SELECT COUNT(*) FROM \"core_tax_id\""));
        assertEquals(3L, count(TARGET_FIVE_URL, "SELECT COUNT(*) FROM \"card_tax_id\""));
        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"core_tax_id\" WHERE \"tax_id\" = 'TST-000000026'"));
        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"core_tax_id\" WHERE \"tax_id\" = 'TST-000000027'"));
        assertEquals(1L, count(TARGET_FIVE_URL,
                "SELECT COUNT(*) FROM \"card_tax_id\" WHERE \"party_tax_id\" = 'TST-000000026'"));
        assertEquals(1L, count(TARGET_FIVE_URL,
                "SELECT COUNT(*) FROM \"card_tax_id\" WHERE \"party_tax_id\" = 'TST-000000027'"));
    }

    @Test
    void freshInsertReservesUnprefixedPaddedSequenceFromNumericTargetMaximum() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "numeric_transactions";
                CREATE TABLE "numeric_transactions" ("transaction_id" BIGINT PRIMARY KEY);
                INSERT INTO "numeric_transactions" ("transaction_id") VALUES (1000);
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable transactions = new SyntheticGenService.GenTable("transactions", 2L, List.of(
                new SyntheticGenService.GenColumn("transaction_id", "PADDED_SEQUENCE", "14", "", true,
                        null, null, "BIGINT", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-numeric-padded-append", List.of(transactions), 919L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(new SyntheticGenService.TargetSystem("transactions", 404L, "PUBLIC",
                        false, false, null, "INSERT", "NONE", List.of(),
                        100, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("transactions", "numeric_transactions", List.of(
                                new SyntheticGenService.ColumnProjection(
                                        "transaction_id", "transaction_id", "BIGINT")))))),
                "FRESH", "fresh-numeric-padded-1", "2026-08-23T00:00:00Z");

        gen.generate(plan);

        assertEquals(2L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"numeric_transactions\" WHERE \"transaction_id\" IN (1001, 1002)"));
        assertEquals(1002L, count(TARGET_FOUR_URL,
                "SELECT MAX(\"transaction_id\") FROM \"numeric_transactions\""));
    }

    @Test
    void freshInsertRejectsPaddedSequencePrefixForNumericTarget() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "numeric_prefixed_transactions";
                CREATE TABLE "numeric_prefixed_transactions" ("transaction_id" BIGINT PRIMARY KEY);
                INSERT INTO "numeric_prefixed_transactions" ("transaction_id") VALUES (1000);
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable transactions = new SyntheticGenService.GenTable("transactions", 1L, List.of(
                new SyntheticGenService.GenColumn("transaction_id", "PADDED_SEQUENCE", "14", "TXN-", true,
                        null, null, "BIGINT", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-numeric-prefixed-padded", List.of(transactions), 920L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(new SyntheticGenService.TargetSystem("transactions", 404L, "PUBLIC",
                        false, false, null, "INSERT", "NONE", List.of(),
                        100, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection(
                                "transactions", "numeric_prefixed_transactions", List.of(
                                new SyntheticGenService.ColumnProjection(
                                        "transaction_id", "transaction_id", "BIGINT")))))),
                "FRESH", "fresh-numeric-prefixed-padded-1", "2026-08-23T00:00:00Z");

        ApiException error = assertThrows(ApiException.class, () -> gen.generate(plan));

        assertTrue(error.getMessage().contains("numeric target column"), error.getMessage());
        assertTrue(error.getMessage().contains("prefix 'TXN-'"), error.getMessage());
        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"numeric_prefixed_transactions\""));
    }

    @Test
    void freshInsertUsesTheLargestUnprefixedSequenceAcrossTargets() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "core_customer_id";
                CREATE TABLE "core_customer_id" ("customer_id" BIGINT PRIMARY KEY);
                INSERT INTO "core_customer_id" ("customer_id") VALUES (40);
                """);
        resetTarget(TARGET_FIVE_URL, """
                DROP TABLE IF EXISTS "card_customer_id";
                CREATE TABLE "card_customer_id" ("party_id" BIGINT PRIMARY KEY);
                INSERT INTO "card_customer_id" ("party_id") VALUES (90);
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.get(505L)).thenReturn(target(505L, TARGET_FIVE_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(505L)).thenReturn(target(505L, TARGET_FIVE_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable customer = new SyntheticGenService.GenTable("customer", 2L, List.of(
                new SyntheticGenService.GenColumn("customer_id", "SEQUENCE", "", "", true,
                        null, null, "BIGINT", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-numeric-append", List.of(customer), 876L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(
                        new SyntheticGenService.TargetSystem("core", 404L, "PUBLIC",
                                false, false, null, "INSERT", "NONE", List.of(),
                                100, 0, false, 1000, false,
                                List.of(new SyntheticGenService.TableProjection("customer", "core_customer_id", List.of(
                                        new SyntheticGenService.ColumnProjection("customer_id", "customer_id", "BIGINT"))))),
                        new SyntheticGenService.TargetSystem("cards", 505L, "PUBLIC",
                                false, false, null, "INSERT", "NONE", List.of(),
                                100, 0, false, 1000, false,
                                List.of(new SyntheticGenService.TableProjection("customer", "card_customer_id", List.of(
                                        new SyntheticGenService.ColumnProjection("customer_id", "party_id", "BIGINT")))))),
                "FRESH", "fresh-numeric-1", "2026-08-23T00:00:00Z");

        gen.generate(plan);

        assertEquals(2L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"core_customer_id\" WHERE \"customer_id\" IN (91, 92)"));
        assertEquals(2L, count(TARGET_FIVE_URL,
                "SELECT COUNT(*) FROM \"card_customer_id\" WHERE \"party_id\" IN (91, 92)"));
    }

    @Test
    void freshInsertExtendsAPrefixedSequenceByNumericSuffix() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "orders";
                CREATE TABLE "orders" ("order_code" VARCHAR(20) PRIMARY KEY);
                INSERT INTO "orders" ("order_code") VALUES ('ORD-9');
                INSERT INTO "orders" ("order_code") VALUES ('ORD-120');
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable orders = new SyntheticGenService.GenTable("orders", 1L, List.of(
                new SyntheticGenService.GenColumn("order_code", "SEQUENCE", "ORD-", "", true,
                        null, null, "VARCHAR", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-prefixed-append", List.of(orders), 987L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(new SyntheticGenService.TargetSystem("orders", 404L, "PUBLIC",
                        false, false, null, "INSERT", "NONE", List.of(),
                        100, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("orders", "orders", List.of(
                                new SyntheticGenService.ColumnProjection("order_code", "order_code", "VARCHAR")))))),
                "FRESH", "fresh-prefixed-1", "2026-08-23T00:00:00Z");

        gen.generate(plan);

        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"orders\" WHERE \"order_code\" = 'ORD-121'"));
    }

    @Test
    void freshInsertRejectsAnExhaustedPaddedWidthBeforeChangingTheTarget() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "exhausted_codes";
                CREATE TABLE "exhausted_codes" ("code" VARCHAR(20) PRIMARY KEY);
                INSERT INTO "exhausted_codes" ("code") VALUES ('C9999');
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable codes = new SyntheticGenService.GenTable("codes", 1L, List.of(
                new SyntheticGenService.GenColumn("code", "PADDED_SEQUENCE", "4", "C", true,
                        null, null, "VARCHAR", null, null)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "fresh-exhausted-padded", List.of(codes), 654L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null,
                List.of(new SyntheticGenService.TargetSystem("codes", 404L, "PUBLIC",
                        false, false, null, "INSERT", "NONE", List.of(),
                        100, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("codes", "exhausted_codes", List.of(
                                new SyntheticGenService.ColumnProjection("code", "code", "VARCHAR")))))),
                "FRESH", "fresh-exhausted-1", "2026-08-23T00:00:00Z");

        ApiException error = assertThrows(ApiException.class, () -> gen.generate(plan));

        assertTrue(error.getMessage().contains("width 4"), error.getMessage());
        assertEquals(1L, count(TARGET_FOUR_URL, "SELECT COUNT(*) FROM \"exhausted_codes\""));
    }

    @Test
    void retrySameReplaysTheFrozenPaddedRangeAndKeepsTheConfiguredPrefix() throws Exception {
        resetTarget(TARGET_FOUR_URL, """
                DROP TABLE IF EXISTS "retry_codes";
                CREATE TABLE "retry_codes" ("code" VARCHAR(20) PRIMARY KEY);
                """);

        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        when(dataSources.getTargetCapable(404L)).thenReturn(target(404L, TARGET_FOUR_URL));
        SyntheticGenService gen = service(dataSources);

        SyntheticGenService.GenTable codes = new SyntheticGenService.GenTable("codes", 2L, List.of(
                new SyntheticGenService.GenColumn("code", "PADDED_SEQUENCE", "4", "R", true,
                        null, null, "VARCHAR", null, null, 25L)));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "retry-frozen-padded", List.of(codes), 321L, "DB",
                null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "LOCAL_PARTITIONED", 2, null,
                List.of(new SyntheticGenService.TargetSystem("codes", 404L, "PUBLIC",
                        false, false, null, "INSERT", "NONE", List.of(),
                        100, 0, false, 1000, false,
                        List.of(new SyntheticGenService.TableProjection("codes", "retry_codes", List.of(
                                new SyntheticGenService.ColumnProjection("code", "code", "VARCHAR")))))),
                "RETRY_SAME", "retry-frozen-1", "2026-08-23T00:00:00Z");

        ObjectMapper json = new ObjectMapper();
        SyntheticGenService.GenPlan frozen = json.readValue(json.writeValueAsBytes(plan),
                SyntheticGenService.GenPlan.class);

        assertEquals("R", frozen.tables().get(0).columns().get(0).param2());
        assertEquals(25L, frozen.tables().get(0).columns().get(0).sequenceOffset());
        gen.generate(frozen);

        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"retry_codes\" WHERE \"code\" = 'R0026'"));
        assertEquals(1L, count(TARGET_FOUR_URL,
                "SELECT COUNT(*) FROM \"retry_codes\" WHERE \"code\" = 'R0027'"));
    }

    private static DataSourceEntity target(long id, String url) {
        DataSourceEntity ds = new DataSourceEntity();
        ds.setId(id);
        ds.setName("target-" + id);
        ds.setKind("H2");
        ds.setJdbcUrl(url);
        return ds;
    }

    private static SyntheticGenService service(DataSourceService dataSources) {
        return new SyntheticGenService(
                dataSources,
                new ConnectionFactory(),
                new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:synthetic_multi_meta_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1")),
                mock(AuditService.class),
                2,
                2555);
    }

    private static void resetTarget(String url, String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) st.execute(statement);
            }
        }
    }

    private static long count(String url, String sql) {
        return new JdbcTemplate(new DriverManagerDataSource(url)).queryForObject(sql, Long.class);
    }

    private static List<Map<String, Object>> rows(String url, String sql) {
        return new JdbcTemplate(new DriverManagerDataSource(url)).queryForList(sql);
    }
}
