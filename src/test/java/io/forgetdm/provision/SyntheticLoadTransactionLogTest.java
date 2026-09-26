package io.forgetdm.provision;

import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.diagnostics.RunDiagnostics;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

/** A started synthetic database load writes its real commit / rollback outcome to the run diagnostics. */
class SyntheticLoadTransactionLogTest {

    record Emitted(String module, String nativeId, String type, String severity, Map<String, ?> context) { }

    private static final String JOB = "job-transaction-log";

    @Test
    void anAllOrNothingLoadIsOneCommitCoveringPreparationAndRows() throws Exception {
        String url = target("""
                CREATE TABLE "customer" ("customer_id" BIGINT PRIMARY KEY, "full_name" VARCHAR(120));
                INSERT INTO "customer" VALUES (9001, 'Old Row');
                """);
        List<Emitted> events = new ArrayList<>();
        SyntheticGenService gen = service(url, events);

        gen.generate(plan(35L, "REPLACE", "DELETE", 10, 10), progress());

        assertEquals(35L, count(url));
        List<Emitted> commits = of(events, "TRANSACTION_COMMITTED").stream()
                .filter(e -> "customer".equalsIgnoreCase(String.valueOf(e.context().get("table")))).toList();
        assertFalse(commits.isEmpty(), events.toString());
        // Loads below the streaming threshold commit once, after every table (commit interval applies to streaming loads).
        assertEquals(1, commits.size(), commits.toString());
        assertEquals(35L, commits.get(0).context().get("rowsCommitted"));
        Emitted delete = of(events, "TARGET_STATEMENT").stream().filter(e -> "DELETE".equals(e.context().get("operation"))).findFirst().orElseThrow();
        assertEquals(1L, delete.context().get("rowsWritten"));
        assertEquals("target-501.PUBLIC", delete.context().get("target"));
        assertFalse(of(events, "TARGET_CONNECTED").isEmpty());
        assertFalse(of(events, "TARGET_RELEASED").isEmpty());
        assertTrue(of(events, "TRANSACTION_ROLLED_BACK").isEmpty(), events.toString());
        for (Emitted e : events) {
            assertEquals("GENERATION", e.module());
            assertEquals(JOB, e.nativeId());
            assertFalse(e.context().toString().contains("Old Row"), e.toString());
        }
    }

    @Test
    void aFailedLoadIsRolledBackAndLoggedInsteadOfBeingCommittedOnClose() throws Exception {
        // Row 26 already exists, so the batch holding generated id 26 fails. The connection is then
        // closed with rows 1-20 uncommitted: the journal rolls them back (Oracle would commit on close).
        String url = target("""
                CREATE TABLE "customer" ("customer_id" BIGINT PRIMARY KEY, "full_name" VARCHAR(120));
                INSERT INTO "customer" VALUES (26, 'Existing');
                """);
        List<Emitted> events = new ArrayList<>();
        SyntheticGenService gen = service(url, events);

        assertThrows(RuntimeException.class, () -> gen.generate(plan(35L, "INSERT", "NONE", 10, 10), progress()));

        long committed = of(events, "TRANSACTION_COMMITTED").stream()
                .filter(e -> e.context().get("rowsCommitted") instanceof Number)
                .mapToLong(e -> ((Number) e.context().get("rowsCommitted")).longValue()).sum();
        assertEquals(count(url) - 1, committed, "logged commits match what the target kept: " + events);
        assertEquals(1L, count(url), "nothing from the failed load is kept");
        Emitted rolledBack = of(events, "TRANSACTION_ROLLED_BACK").get(0);
        assertEquals("ROLLED_BACK_ON_CLOSE", rolledBack.context().get("outcome"));
        assertEquals(20L, rolledBack.context().get("rowsRolledBack"));
        assertTrue(of(events, "TRANSACTION_ROLLED_BACK").stream().allMatch(e -> "WARN".equals(e.severity())));
    }

    @Test
    void runsWithoutAJobIdAreNotJournaled() throws Exception {
        String url = target("""
                CREATE TABLE "customer" ("customer_id" BIGINT PRIMARY KEY, "full_name" VARCHAR(120));
                """);
        List<Emitted> events = new ArrayList<>();
        SyntheticGenService gen = service(url, events);
        gen.generate(plan(12L, "INSERT", "NONE", 5, 5), (percent, stage, message) -> { });
        assertEquals(12L, count(url));
        assertTrue(events.stream().noneMatch(e -> e.type().startsWith("TRANSACTION_") || e.type().startsWith("TARGET_")), events.toString());
    }

    private static SyntheticGenService.ProgressSink progress() {
        return new SyntheticGenService.ProgressSink() {
            @Override public void update(int percent, String stage, String message) { }
            @Override public String jobId() { return JOB; }
        };
    }

    private static SyntheticGenService.GenPlan plan(long rows, String action, String prep, int batch, int commitEvery) {
        SyntheticGenService.GenTable customer = new SyntheticGenService.GenTable("customer", rows, List.of(
                new SyntheticGenService.GenColumn("customer_id", "SEQUENCE", "", "", true, null, null, "BIGINT", null, null),
                new SyntheticGenService.GenColumn("full_name", "FULL_NAME", "US", "ANY", false, null, null, "VARCHAR", null, null)));
        return new SyntheticGenService.GenPlan("tx-log", List.of(customer), 11L, "DB", 501L, "PUBLIC", false, false,
                null, action, prep, List.of(), batch, commitEvery, false, 0, false, "SINGLE", null, null);
    }

    private static SyntheticGenService service(String url, List<Emitted> events) throws Exception {
        DataSourceEntity ds = new DataSourceEntity();
        ds.setId(501L);
        ds.setName("target-501");
        ds.setKind("H2");
        ds.setJdbcUrl(url);
        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(501L)).thenReturn(ds);
        when(dataSources.getTargetCapable(501L)).thenReturn(ds);
        SyntheticGenService gen = new SyntheticGenService(dataSources, new ConnectionFactory(),
                new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:txlog_meta_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1")),
                mock(AuditService.class), 1, 2555);
        RunDiagnostics diagnostics = mock(RunDiagnostics.class);
        doAnswer(inv -> {
            events.add(new Emitted(inv.getArgument(0), inv.getArgument(1), inv.getArgument(3), inv.getArgument(4), inv.getArgument(6)));
            return null;
        }).when(diagnostics).emit(anyString(), anyString(), any(), anyString(), anyString(), anyString(), any(), any());
        Field field = SyntheticGenService.class.getDeclaredField("diagnostics");
        field.setAccessible(true);
        field.set(gen, diagnostics);
        return gen;
    }

    private static List<Emitted> of(List<Emitted> events, String type) {
        return events.stream().filter(e -> e.type().equals(type)).toList();
    }

    private static String target(String ddl) throws Exception {
        String url = "jdbc:h2:mem:txlog_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            for (String sql : ddl.split(";")) if (!sql.isBlank()) st.execute(sql);
        }
        return url;
    }

    private static long count(String url) throws Exception {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"customer\"")) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
