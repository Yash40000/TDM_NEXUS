package io.forgetdm.businessentity;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Clone, reload and delete against a real target: key replacement, delete order and guards.
 * <p>
 * By default the target and the metadata tables are H2 databases in PostgreSQL mode. To run the same
 * tests on PostgreSQL, set {@code SCENARA_LIFECYCLE_PG_TARGET_URL} and {@code SCENARA_LIFECYCLE_PG_META_URL}
 * to two empty, disposable databases (each test drops and recreates their {@code public} schema), for
 * example {@code jdbc:postgresql://localhost:5432/lifet?user=postgres&password=...}. See
 * {@code scripts/test/lifecycle-postgres.sh}. Tests that only apply to one engine are skipped on the other.
 */
class BusinessEntityLifecycleServiceTest {
    private static final String PG_TARGET_URL = System.getenv("SCENARA_LIFECYCLE_PG_TARGET_URL");
    private static final String PG_META_URL = System.getenv("SCENARA_LIFECYCLE_PG_META_URL");
    private static final boolean POSTGRES = PG_TARGET_URL != null && !PG_TARGET_URL.isBlank()
            && PG_META_URL != null && !PG_META_URL.isBlank();
    private static final String TARGET_URL = POSTGRES ? PG_TARGET_URL
            : "jdbc:h2:mem:lifecycle_target;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
    private static final String META_URL = POSTGRES ? PG_META_URL
            : "jdbc:h2:mem:lifecycle_meta;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";

    private JdbcTemplate target;
    private JdbcTemplate meta;
    private BusinessEntityService entities;
    private BusinessEntityCapsuleService capsules;
    private DataSourceService dataSources;
    private DataSourceEntity targetDs;
    private BusinessEntityLifecycleService service;
    private AuditService audit;
    private FaultyConnections connectionFactory;

    @BeforeEach
    void setUp() throws Exception {
        target = new JdbcTemplate(new DriverManagerDataSource(TARGET_URL));
        meta = new JdbcTemplate(new DriverManagerDataSource(META_URL));
        if (POSTGRES) {
            target.execute("DROP SCHEMA IF EXISTS arch CASCADE");
            target.execute("DROP SCHEMA public CASCADE");
            target.execute("CREATE SCHEMA public");
            meta.execute("DROP SCHEMA public CASCADE");
            meta.execute("CREATE SCHEMA public");
        } else {
            target.execute("DROP ALL OBJECTS");
            meta.execute("DROP ALL OBJECTS");
        }
        target.execute("CREATE TABLE customers (customer_id BIGINT PRIMARY KEY, name VARCHAR(80))");
        target.execute("CREATE TABLE accounts (account_id VARCHAR(20) PRIMARY KEY, customer_id BIGINT NOT NULL REFERENCES customers(customer_id))");
        target.execute("CREATE TABLE transactions (txn_id BIGINT PRIMARY KEY, account_id VARCHAR(20) NOT NULL REFERENCES accounts(account_id),"
                + " amount NUMERIC(10,2), posted_at TIMESTAMP)");
        target.update("INSERT INTO customers VALUES (1, 'A'), (2, 'B')");
        target.update("INSERT INTO accounts VALUES ('ACC-0001', 1), ('ACC-0002', 1), ('ACC-0003', 2)");
        target.update("INSERT INTO transactions VALUES (10, 'ACC-0001', 1.00, TIMESTAMP '2026-01-01 09:00:00'),"
                + " (11, 'ACC-0002', 2.00, NULL), (12, 'ACC-0003', 3.00, NULL), (13, 'ACC-0001', 4.00, NULL)");

        for (String file : List.of("V118__entity_lifecycle_tasks.sql", "V119__entity_task_plans.sql",
                "V120__entity_task_reconcile.sql", "V121__entity_task_physical_targets.sql")) {
            String migration = Files.readString(Path.of("src/main/resources/db/migration/" + file)).replaceAll("(?m)^--.*$", "");
            for (String statement : migration.split(";")) {
                String sql = statement.trim();
                if (!sql.isEmpty()) meta.execute(sql);
            }
        }
        meta.execute("CREATE TABLE business_entity_reservations (id BIGINT PRIMARY KEY, entity_id BIGINT, reserved_by VARCHAR(200),"
                + " environment VARCHAR(120), business_key_values_json TEXT, status VARCHAR(40), expires_at TIMESTAMP)");

        entities = mock(BusinessEntityService.class);
        when(entities.getDetail(7L)).thenReturn(detail());
        capsules = mock(BusinessEntityCapsuleService.class);
        dataSources = mock(DataSourceService.class);
        targetDs = new DataSourceEntity();
        targetDs.setId(500L);
        targetDs.setName("uat");
        targetDs.setKind(POSTGRES ? "POSTGRES" : "H2");
        targetDs.setJdbcUrl(TARGET_URL);
        targetDs.setRole("BOTH");
        targetDs.setEnvironment("UAT");
        when(dataSources.getTargetCapable(500L)).thenReturn(targetDs);
        audit = mock(AuditService.class);
        connectionFactory = new FaultyConnections();
        service = new BusinessEntityLifecycleService(entities, capsules, dataSources, connectionFactory, meta, audit);
    }

    /**
     * Real connections with injectable faults: a commit that succeeds and then throws (the acknowledgement
     * was lost), and a catalog that refuses to list foreign keys.
     */
    static final class FaultyConnections extends ConnectionFactory {
        volatile boolean commitThenThrow;
        volatile boolean exportedKeysFail;
        volatile CountDownLatch commitEntered;
        volatile CountDownLatch allowCommit;

        @Override
        public Connection openForBulk(DataSourceEntity ds) {
            Connection real = super.openForBulk(ds);
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("commit") && commitEntered != null) {
                            commitEntered.countDown();
                            if (!allowCommit.await(15, TimeUnit.SECONDS)) throw new SQLException("Test commit latch timed out");
                        }
                        if (method.getName().equals("commit") && commitThenThrow) {
                            real.commit();
                            throw new SQLException("I/O error: connection reset while reading the commit acknowledgement");
                        }
                        if (method.getName().equals("getMetaData") && exportedKeysFail) {
                            DatabaseMetaData md = real.getMetaData();
                            InvocationHandler h = (p2, m2, a2) -> {
                                if (m2.getName().equals("getExportedKeys")) throw new SQLException("permission denied for the catalog");
                                return invoke(md, m2, a2);
                            };
                            return Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(), new Class<?>[]{DatabaseMetaData.class}, h);
                        }
                        return invoke(real, method, args);
                    });
        }

        private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    // ------------------------------------------------------------------ request helpers

    private BusinessEntityLifecycleService.TaskResult previewDelete(List<Map<String, Object>> keys) {
        return service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(keys, 500L, null, null, null, null));
    }

    private BusinessEntityLifecycleService.TaskResult runDelete(List<Map<String, Object>> keys, Long previewRunId) {
        return service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(keys, 500L, null, null, false, previewRunId));
    }

    private BusinessEntityLifecycleService.TaskResult delete(List<Map<String, Object>> keys) {
        return runDelete(keys, previewDelete(keys).runId());
    }

    private BusinessEntityLifecycleService.CloneRequest cloneRequest(int copies, Boolean dryRun, Long previewRunId) {
        return new BusinessEntityLifecycleService.CloneRequest(null, copies, 500L, null, null, dryRun, null, previewRunId);
    }

    private BusinessEntityLifecycleService.TaskResult cloneNow(int copies) {
        var plan = service.clone(42L, cloneRequest(copies, null, null));
        assertEquals("PLANNED", plan.status(), String.valueOf(plan.blockers()));
        return service.clone(42L, cloneRequest(copies, false, plan.runId()));
    }

    private BusinessEntityLifecycleService.TaskResult reloadNow(int version) {
        var plan = service.reloadVersion(42L, version, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));
        assertEquals("PLANNED", plan.status(), String.valueOf(plan.blockers()));
        return service.reloadVersion(42L, version, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, false, plan.runId()));
    }

    private String runStatus(Long runId) {
        return meta.queryForObject("SELECT status FROM be_entity_task_runs WHERE id = ?", String.class, runId);
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deletePlansFirstThenRemovesOnlyThatCustomerChildrenFirst() {
        var plan = previewDelete(List.of(Map.of("customer_id", 1)));
        assertTrue(plan.dryRun());
        assertEquals("PLANNED", plan.status());
        assertEquals(List.of(1L, 2L, 3L), plan.tables().stream().map(t -> (Long) t.get("rowsFound")).toList());
        assertEquals(4, count("transactions"));

        // Keys typed in the UI arrive as text; they must still match a BIGINT column (and the plan).
        var done = runDelete(List.of(Map.of("customer_id", "1")), plan.runId());
        assertEquals("SUCCEEDED", done.status());
        assertEquals(List.of(1L, 2L, 3L), done.tables().stream().map(t -> (Long) t.get("rowsDeleted")).toList());
        assertEquals(1, count("customers"));
        assertEquals(1, count("accounts"));
        assertEquals(List.of(12L), target.queryForList("SELECT txn_id FROM transactions", Long.class));
        assertEquals("SUCCEEDED", runStatus(done.runId()));
        assertEquals("EXECUTED", runStatus(plan.runId()));
        assertEquals("#500", meta.queryForObject("SELECT committed_targets FROM be_entity_task_runs WHERE id = ?", String.class, done.runId()));
    }

    @Test
    void aRunNeedsItsOwnUnusedPreviewWithTheSameSettings() {
        ApiException noPreview = assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 1)), null));
        assertTrue(noPreview.getMessage().contains("Preview the task first"), noPreview.getMessage());

        var plan = previewDelete(List.of(Map.of("customer_id", 1)));
        ApiException otherKey = assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 2)), plan.runId()));
        assertTrue(otherKey.getMessage().contains("changed since preview"), otherKey.getMessage());
        assertEquals(2, count("customers"));

        AccessPrincipal bob = new AccessPrincipal(2L, "bob", "Bob", Set.of("TESTER"), Set.of("datascope.manage"));
        assertThrows(ApiException.class, () -> AccessContext.callAs(bob, null, () -> runDelete(List.of(Map.of("customer_id", 1)), plan.runId())));

        assertEquals("SUCCEEDED", runDelete(List.of(Map.of("customer_id", 1)), plan.runId()).status());
        ApiException reused = assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 1)), plan.runId()));
        assertTrue(reused.getMessage().contains("already used"), reused.getMessage());

        // A clone preview cannot authorise a different number of copies, nor a delete.
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        var clonePlan = service.clone(42L, cloneRequest(1, null, null));
        assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(5, false, clonePlan.runId())));
        assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 2)), clonePlan.runId()));
        assertEquals(1, count("customers"));
    }

    @Test
    void aCascadingForeignKeyFromOutsideTheEntityBlocksTheDelete() {
        target.execute("CREATE TABLE notes (note_id BIGINT PRIMARY KEY, customer_id BIGINT REFERENCES customers(customer_id) ON DELETE CASCADE)");
        target.update("INSERT INTO notes VALUES (1, 1), (2, 2)");

        var plan = previewDelete(List.of(Map.of("customer_id", 1)));
        assertEquals("BLOCKED", plan.status());
        assertTrue(plan.blockers().get(0).contains("notes") && plan.blockers().get(0).contains("CASCADE"), plan.blockers().toString());

        ApiException refused = assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 1)), plan.runId()));
        assertTrue(refused.getMessage().contains("BLOCKED"), refused.getMessage());
        assertEquals(2, count("notes"));
        assertEquals(2, count("customers"));
    }

    @Test
    void theRowLimitAlsoCoversTablesThatAreOnlyCounted() {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 1; i <= BusinessEntityLifecycleService.MAX_FOOTPRINT_ROWS; i++) rows.add(new Object[]{100L + i});
        target.batchUpdate("INSERT INTO transactions VALUES (?, 'ACC-0001', 1, NULL)", rows);
        ApiException tooMany = assertThrows(ApiException.class, () -> previewDelete(List.of(Map.of("customer_id", 1))));
        assertTrue(tooMany.getMessage().contains("transactions"), tooMany.getMessage());
    }

    @Test
    void refusesProductionTargetsAndEntitiesReservedByOthersHoweverTheKeyIsWritten() {
        targetDs.setEnvironment("PROD");
        assertThrows(ApiException.class, () -> previewDelete(List.of(Map.of("customer_id", 1))));
        targetDs.setEnvironment("UAT");

        meta.update("INSERT INTO business_entity_reservations VALUES (1, 7, 'alice', 'UAT', '[{\"customer_id\":1}]', 'ACTIVE', ?)",
                Timestamp.from(Instant.now().plusSeconds(3600)));
        AccessPrincipal bob = new AccessPrincipal(2L, "bob", "Bob", Set.of("TESTER"), Set.of("datascope.manage"));
        for (Map<String, Object> key : List.<Map<String, Object>>of(Map.of("customer_id", 1), Map.of("customer_id", "01"),
                Map.of("customer_id", "1.0"), Map.of("CUSTOMER_ID", " 1", "note", "extra"))) {
            ApiException blocked = assertThrows(ApiException.class, () -> AccessContext.callAs(bob, null, () -> previewDelete(List.of(key))),
                    "key " + key);
            assertTrue(blocked.getMessage().contains("reserved by alice"), blocked.getMessage());
        }
        assertEquals(3, count("accounts"));
        assertEquals("FAILED", meta.queryForObject("SELECT status FROM be_entity_task_runs ORDER BY id DESC LIMIT 1", String.class));

        AccessPrincipal alice = new AccessPrincipal(1L, "alice", "Alice", Set.of("TESTER"), Set.of("datascope.manage"));
        var own = AccessContext.callAs(alice, null, () -> delete(List.of(Map.of("customer_id", 1))));
        assertEquals("SUCCEEDED", own.status());
    }

    @Test
    void aTableReachedOnlyByForeignKeyIsPartOfTheFootprint() {
        target.execute("CREATE TABLE profiles (profile_id BIGINT PRIMARY KEY, customer_ref BIGINT REFERENCES customers(customer_id), note VARCHAR(40))");
        target.update("INSERT INTO profiles VALUES (70, 1, 'x'), (71, 2, 'y')");
        BusinessEntityService.BusinessEntityDetail base = detail();
        List<BusinessEntityMemberEntity> members = new ArrayList<>(base.members());
        members.add(member(4L, "profile", "profiles", "profile_id", null, null));
        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(base.entity(), members, null, Map.of()));

        var done = delete(List.of(Map.of("customer_id", 1)));

        assertEquals("SUCCEEDED", done.status(), done.message());
        assertTrue(done.warnings().isEmpty(), String.valueOf(done.warnings()));
        assertEquals(List.of(71L), target.queryForList("SELECT profile_id FROM profiles", Long.class));
    }

    // ------------------------------------------------------------------ clone

    @Test
    void cloneGivesEveryCopyNewKeysAndKeepsTheJoinsIntact() {
        capsuleVersion(1, "Masked A", List.of(
                txn(10, "ACC-0001"), txn(11, "ACC-0002"), txn(13, "ACC-0001")));

        var plan = service.clone(42L, cloneRequest(3, null, null));
        assertTrue(plan.dryRun());
        assertEquals(3, plan.keyGroups().size());
        assertEquals(2, count("customers"));

        var done = service.clone(42L, cloneRequest(3, false, plan.runId()));
        assertEquals("SUCCEEDED", done.status());
        assertEquals(5, count("customers"));
        assertEquals(List.of(3L, 4L, 5L), target.queryForList(
                "SELECT customer_id FROM customers WHERE customer_id > 2 ORDER BY 1", Long.class));
        assertEquals(9, count("accounts"));
        assertEquals(13, count("transactions"));
        List<Map<String, Object>> newAccounts = target.queryForList(
                "SELECT account_id, customer_id FROM accounts WHERE customer_id > 2 ORDER BY account_id");
        assertEquals(6, newAccounts.size());
        for (Map<String, Object> a : newAccounts) assertTrue(String.valueOf(a.get("account_id")).matches("ACC-\\d{4}"));
        Integer orphans = target.queryForObject("""
                SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.account_id = t.account_id
                 WHERE t.txn_id > 13 AND a.customer_id <= 2
                """, Integer.class);
        assertEquals(0, orphans);
        assertEquals(3, target.queryForObject("""
                SELECT COUNT(DISTINCT a.customer_id) FROM transactions t JOIN accounts a ON a.account_id = t.account_id WHERE t.txn_id > 13
                """, Integer.class));
        assertEquals(new java.math.BigDecimal("5.50"), target.queryForObject(
                "SELECT MIN(amount) FROM transactions WHERE txn_id > 13", java.math.BigDecimal.class));

        Map<String, Object> report = service.keyMappings(done.runId());
        @SuppressWarnings("unchecked") List<Map<String, Object>> mappings = (List<Map<String, Object>>) report.get("mappings");
        assertEquals(3 + 6 + 9, mappings.size());
        assertTrue(mappings.stream().anyMatch(m -> "customers.customer_id".equals(m.get("group"))
                && "1".equals(m.get("oldValue")) && "3".equals(m.get("newValue"))));

        // The high-water mark carries over: the next clone continues after the last value handed out.
        cloneNow(1);
        assertEquals(6L, target.queryForObject("SELECT MAX(customer_id) FROM customers", Long.class));
    }

    @Test
    void theRunClonesTheVersionThatWasPreviewed() {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        var plan = service.clone(42L, cloneRequest(1, null, null));
        assertEquals(1, meta.queryForObject("SELECT version_no FROM be_entity_task_runs WHERE id = ?", Integer.class, plan.runId()));

        service.clone(42L, cloneRequest(1, false, plan.runId()));
        verify(capsules).provisionSource(42L, 1);
        ApiException otherVersion = assertThrows(ApiException.class, () -> service.clone(42L,
                new BusinessEntityLifecycleService.CloneRequest(2, 1, 500L, null, null, false, null, plan.runId())));
        assertTrue(otherVersion.getMessage().contains("not a preview of this task"), otherVersion.getMessage());
    }

    @Test
    void aFailureAfterTheCommitIsReportedAsCommittedNotFailed() {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        doThrow(new IllegalStateException("audit store is down")).when(audit).log(anyString(), eq("BUSINESS_ENTITY_CLONE"), anyString());

        var done = cloneNow(1);

        assertEquals("COMMITTED", done.status());
        assertTrue(done.warnings().stream().anyMatch(w -> w.contains("audit store is down")), done.warnings().toString());
        assertEquals("COMMITTED", runStatus(done.runId()));
        assertEquals(3, count("customers"));
        assertTrue(meta.queryForObject("SELECT COUNT(*) FROM be_key_mappings WHERE run_id = ?", Integer.class, done.runId()) > 0);
    }

    @Test
    void aFailedInsertLeavesTheTargetUnchanged() {
        target.execute("CREATE UNIQUE INDEX customers_name ON customers(name)");
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));

        var plan = service.clone(42L, cloneRequest(2, null, null));
        ApiException failed = assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(2, false, plan.runId())));

        assertTrue(failed.getMessage().contains("customers"), failed.getMessage());
        assertEquals(2, count("customers"));
        assertEquals(3, count("accounts"));
        assertEquals("FAILED", meta.queryForObject("SELECT status FROM be_entity_task_runs ORDER BY id DESC LIMIT 1", String.class));
        assertEquals(0, meta.queryForObject("SELECT COUNT(*) FROM be_key_mappings", Integer.class));
    }

    @Test
    void decimalsKeepEveryDigit() {
        target.execute("ALTER TABLE transactions ALTER COLUMN amount SET DATA TYPE NUMERIC(20,2)");
        Map<String, Object> row = txn(10, "ACC-0001");
        row.put("amount", new java.math.BigDecimal("1234567890123456.78"));
        capsuleVersion(1, "Masked A", List.of(row));

        cloneNow(1);

        assertEquals(new java.math.BigDecimal("1234567890123456.78"), target.queryForObject(
                "SELECT amount FROM transactions WHERE txn_id > 13", java.math.BigDecimal.class));
    }

    @Test
    void tablesWithTheSameNameInTwoSchemasGetSeparateKeyGroups() {
        target.execute("CREATE SCHEMA arch");
        target.execute("CREATE TABLE arch.accounts (account_id VARCHAR(20) PRIMARY KEY, customer_id BIGINT NOT NULL)");
        target.update("INSERT INTO arch.accounts VALUES ('ACC-0001', 1)");
        BusinessEntityService.BusinessEntityDetail base = detail();
        List<BusinessEntityMemberEntity> members = new ArrayList<>(base.members());
        BusinessEntityMemberEntity archived = member(5L, "archived", "accounts", "account_id", "customer",
                "{\"parentTable\":\"customers\",\"parentColumns\":\"customer_id\",\"childTable\":\"accounts\",\"childColumns\":\"customer_id\"}");
        archived.setSchemaName("arch");
        members.add(archived);
        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(base.entity(), members, null, Map.of()));
        capsuleFragments(1, List.of(
                fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", "Masked A"))),
                fragment(2L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1))),
                fragment(3L, "transactions", List.of(txn(10, "ACC-0001"))),
                fragment(5L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1)))));

        var done = cloneNow(1);

        assertEquals("SUCCEEDED", done.status(), done.message());
        assertEquals(2, target.queryForObject("SELECT COUNT(*) FROM arch.accounts", Integer.class));
        assertEquals(1, target.queryForObject("SELECT COUNT(*) FROM arch.accounts WHERE customer_id = 3", Integer.class));
        assertEquals(4, done.keyGroups().size(), done.keyGroups().toString());
    }

    @Test
    void theKeyReportNeedsReadAccessToTheCapsule() {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        var done = cloneNow(1);
        doThrow(ApiException.forbidden("You need an active READ grant on capsule #42.")).when(capsules).assertReadable(42L);
        assertThrows(ApiException.class, () -> service.keyMappings(done.runId()));
    }

    // ------------------------------------------------------------------ reload

    @Test
    void reloadPutsTheStoredVersionBackAndLeavesOtherCustomersAlone() {
        target.update("UPDATE customers SET name = 'changed by a tester' WHERE customer_id = 1");
        target.update("INSERT INTO transactions VALUES (14, 'ACC-0001', 9.00, NULL)");
        capsuleVersion(2, "Masked A", List.of(txn(10, "ACC-0001"), txn(11, "ACC-0002")));

        var done = reloadNow(2);
        assertEquals("SUCCEEDED", done.status());
        assertEquals("Masked A", target.queryForObject("SELECT name FROM customers WHERE customer_id = 1", String.class));
        assertEquals(List.of(10L, 11L, 12L), target.queryForList("SELECT txn_id FROM transactions ORDER BY 1", Long.class));
        assertEquals("B", target.queryForObject("SELECT name FROM customers WHERE customer_id = 2", String.class));
        assertEquals(Timestamp.valueOf("2026-01-02 10:00:00"), target.queryForObject(
                "SELECT posted_at FROM transactions WHERE txn_id = 10", Timestamp.class));
    }

    @Test
    void reloadIsBlockedWhenTheVersionCannotRestoreEveryTable() {
        BeEntityFragmentEntity reference = fragment(3L, "transactions", List.of());
        reference.setFragmentType("RAW_REF");
        reference.setPayloadJson(null);
        BeEntityFragmentEntity truncated = fragment(2L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1)));
        truncated.setTruncated(true);
        capsuleFragments(2, List.of(fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", "Masked A"))), truncated, reference));

        var plan = service.reloadVersion(42L, 2, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));
        assertEquals("BLOCKED", plan.status());
        assertEquals(2, plan.blockers().size(), plan.blockers().toString());
        assertThrows(ApiException.class, () -> service.reloadVersion(42L, 2,
                new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, false, plan.runId())));

        capsuleFragments(2, List.of(fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", "Masked A")))));
        var missing = service.reloadVersion(42L, 2, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));
        assertEquals("BLOCKED", missing.status());
        assertEquals(4, count("transactions"));
        assertEquals(3, count("accounts"));
    }

    // ------------------------------------------------------------------ review 3 regressions

    @Test
    void routesMustBeUnambiguousAndThePlanFollowsTheResolvedDestination() {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        DataSourceEntity other = new DataSourceEntity();
        other.setId(501L);
        other.setName("uat-2");
        other.setKind(targetDs.getKind());
        other.setJdbcUrl(TARGET_URL);
        other.setRole("BOTH");
        other.setEnvironment("UAT");
        when(dataSources.getTargetCapable(501L)).thenReturn(other);

        // Two routes for one source: the destination would depend on their order.
        List<BusinessEntityLifecycleService.TargetRoute> twoRoutes = List.of(
                new BusinessEntityLifecycleService.TargetRoute(100L, 500L, null),
                new BusinessEntityLifecycleService.TargetRoute(100L, 501L, null));
        ApiException ambiguous = assertThrows(ApiException.class, () -> service.clone(42L,
                new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null, twoRoutes, null, null, null)));
        assertTrue(ambiguous.getMessage().contains("more than one route"), ambiguous.getMessage());
        ApiException reversed = assertThrows(ApiException.class, () -> service.clone(42L,
                new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null, List.of(twoRoutes.get(1), twoRoutes.get(0)), null, null, null)));
        assertTrue(reversed.getMessage().contains("more than one route"), reversed.getMessage());

        // A preview routed to #500 cannot authorise a run routed to #501.
        var plan = service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null,
                List.of(new BusinessEntityLifecycleService.TargetRoute(100L, 500L, null)), null, null, null));
        ApiException moved = assertThrows(ApiException.class, () -> service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(
                null, 1, 500L, null, List.of(new BusinessEntityLifecycleService.TargetRoute(100L, 501L, null)), false, null, plan.runId())));
        assertTrue(moved.getMessage().contains("changed since preview"), moved.getMessage());

        // Nor a run after the data source was re-pointed to another connection.
        var plan2 = service.clone(42L, cloneRequest(1, null, null));
        targetDs.setJdbcUrl(TARGET_URL + (POSTGRES ? "&ApplicationName=moved" : ";TRACE_LEVEL_FILE=0"));
        ApiException repointed = assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(1, false, plan2.runId())));
        assertTrue(repointed.getMessage().contains("changed since preview"), repointed.getMessage());
        assertEquals(2, count("customers"));
    }

    @Test
    void aCascadeOnSwappedCompositeColumnsBlocksTheDelete() {
        target.execute("CREATE TABLE pp (a INT NOT NULL, b INT NOT NULL, PRIMARY KEY (a, b))");
        target.execute("CREATE TABLE pc (id INT PRIMARY KEY, x INT, y INT, FOREIGN KEY (x, y) REFERENCES pp (a, b) ON DELETE CASCADE)");
        target.update("INSERT INTO pp VALUES (1, 2), (2, 1)");
        target.update("INSERT INTO pc VALUES (1, 1, 2), (2, 2, 1)");
        BusinessEntityDefinitionEntity pair = new BusinessEntityDefinitionEntity();
        pair.setId(8L);
        pair.setName("Pair");
        pair.setRootTable("pp");
        pair.setBusinessKeyColumns("a,b");
        // The entity joins pc.x -> pp.b and pc.y -> pp.a; the database cascades pc.x -> pp.a and pc.y -> pp.b.
        BusinessEntityMemberEntity root = member(11L, "pp", "pp", "a,b", null, null);
        BusinessEntityMemberEntity child = member(12L, "pc", "pc", "id", "pp",
                "{\"parentTable\":\"pp\",\"parentColumns\":\"b,a\",\"childTable\":\"pc\",\"childColumns\":\"x,y\"}");
        when(entities.getDetail(8L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(pair, List.of(root, child), null, Map.of()));

        var plan = service.deleteFootprint(8L, new BusinessEntityLifecycleService.DeleteRequest(
                List.of(Map.of("a", 1, "b", 2)), 500L, null, null, null, null));

        assertEquals("BLOCKED", plan.status(), plan.message());
        assertTrue(plan.blockers().get(0).contains("pc") && plan.blockers().get(0).contains("CASCADE"), plan.blockers().toString());
        assertEquals(2, count("pc"));
        assertEquals(Set.of("x->a", "y->b"), BusinessEntityLifecycleService.columnPairs(List.of("x", "y"), List.of("a", "b")));
        assertNotEquals(BusinessEntityLifecycleService.columnPairs(List.of("x", "y"), List.of("b", "a")),
                BusinessEntityLifecycleService.columnPairs(List.of("x", "y"), List.of("a", "b")));
    }

    @Test
    void aCommitWhoseAcknowledgementIsLostIsUncertainAndBlocksFurtherRuns() {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        var plan = service.clone(42L, cloneRequest(1, null, null));
        connectionFactory.commitThenThrow = true;

        ApiException lost = assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(1, false, plan.runId())));
        connectionFactory.commitThenThrow = false;

        assertTrue(lost.getMessage().contains("may or may not hold"), lost.getMessage());
        assertFalse(lost.getMessage().toLowerCase(Locale.ROOT).contains("nothing was committed"), lost.getMessage());
        Long runId = meta.queryForObject("SELECT MAX(id) FROM be_entity_task_runs", Long.class);
        assertEquals("UNCERTAIN", runStatus(runId));
        assertEquals(3, count("customers"), "the database did commit");
        assertTrue(meta.queryForObject("SELECT COUNT(*) FROM be_key_mappings WHERE run_id = ?", Integer.class, runId) > 0,
                "the key report is kept");

        var blockedClone = service.clone(42L, cloneRequest(1, null, null));
        assertEquals("BLOCKED", blockedClone.status());
        assertTrue(blockedClone.blockers().get(0).contains("Run #" + runId), blockedClone.blockers().toString());
        assertEquals("BLOCKED", previewDelete(List.of(Map.of("customer_id", 2))).status());

        AccessPrincipal bob = new AccessPrincipal(2L, "bob", "Bob", Set.of("TESTER"), Set.of("datascope.manage"));
        assertThrows(ApiException.class, () -> AccessContext.callAs(bob, null, () -> service.reconcile(runId,
                new BusinessEntityLifecycleService.ReconcileRequest("COMMITTED", "checked"))));
        assertThrows(ApiException.class, () -> service.reconcile(runId, new BusinessEntityLifecycleService.ReconcileRequest("COMMITTED", " ")));

        service.reconcile(runId, new BusinessEntityLifecycleService.ReconcileRequest("COMMITTED", "customer 3 and its rows are in the target"));
        assertEquals("RECONCILED", runStatus(runId));
        assertEquals("COMMITTED", service.keyMappings(runId).get("reconciledOutcome"));
        assertEquals("PLANNED", service.clone(42L, cloneRequest(1, null, null)).status());
    }

    @Test
    void unreadableForeignKeyMetadataBlocksDeleteAndReload() {
        capsuleVersion(2, "Masked A", List.of(txn(10, "ACC-0001")));
        connectionFactory.exportedKeysFail = true;

        var delete = previewDelete(List.of(Map.of("customer_id", 1)));
        var reload = service.reloadVersion(42L, 2, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));

        assertEquals("BLOCKED", delete.status());
        assertTrue(delete.blockers().stream().anyMatch(b -> b.contains("could not be read")), delete.blockers().toString());
        assertEquals("BLOCKED", reload.status());
        assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 1)), delete.runId()));
        assertEquals(2, count("customers"));
    }

    @Test
    void identityColumnsAreBlockedOutsidePostgres() {
        org.junit.jupiter.api.Assumptions.assumeFalse(POSTGRES, "H2 only");
        target.execute("CREATE TABLE ledger (entry_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + " customer_id BIGINT REFERENCES customers(customer_id), memo VARCHAR(20))");
        withLedger(900);

        var clone = service.clone(42L, cloneRequest(1, null, null));
        var reload = service.reloadVersion(42L, 1, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));

        assertEquals("BLOCKED", clone.status());
        assertTrue(clone.blockers().stream().anyMatch(b -> b.contains("identity") && b.contains("only supported on PostgreSQL")),
                clone.blockers().toString());
        assertEquals("BLOCKED", reload.status());
    }

    @Test
    void identityColumnsUseTheirSequenceOnPostgres() {
        org.junit.jupiter.api.Assumptions.assumeTrue(POSTGRES, "PostgreSQL only");
        target.execute("CREATE TABLE ledger (entry_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,"
                + " customer_id BIGINT REFERENCES customers(customer_id), memo VARCHAR(20))");
        target.update("INSERT INTO ledger (customer_id, memo) VALUES (1, 'app')");
        withLedger(900);

        // Clone: new ledger keys come from the ledger's own sequence.
        var clone = cloneNow(2);
        assertEquals("SUCCEEDED", clone.status(), clone.message());
        assertEquals(List.of(2L, 3L), target.queryForList("SELECT entry_id FROM ledger WHERE customer_id > 2 ORDER BY 1", Long.class));
        // The application's next insert gets a value the clone did not use (gaps are normal for sequences).
        target.update("INSERT INTO ledger (customer_id, memo) VALUES (1, 'app')");
        assertTrue(target.queryForObject("SELECT MAX(entry_id) FROM ledger WHERE memo = 'app'", Long.class) > 3);

        // Reload: entry 900 is loaded as stored, and the sequence is moved past it first.
        var reload = reloadNow(1);
        assertEquals("SUCCEEDED", reload.status(), reload.message());
        assertEquals(1, target.queryForObject("SELECT COUNT(*) FROM ledger WHERE entry_id = 900", Integer.class));
        target.update("INSERT INTO ledger (customer_id, memo) VALUES (2, 'app')");
        assertTrue(target.queryForObject("SELECT MAX(entry_id) FROM ledger WHERE customer_id = 2", Long.class) > 900);
    }

    private void withLedger(long entryId) {
        BusinessEntityService.BusinessEntityDetail base = detail();
        List<BusinessEntityMemberEntity> members = new ArrayList<>(base.members());
        members.add(member(6L, "ledger", "ledger", "entry_id", "customer",
                "{\"parentTable\":\"customers\",\"parentColumns\":\"customer_id\",\"childTable\":\"ledger\",\"childColumns\":\"customer_id\"}"));
        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(base.entity(), members, null, Map.of()));
        capsuleFragments(1, List.of(
                fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", "Masked A"))),
                fragment(2L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1))),
                fragment(3L, "transactions", List.of(txn(10, "ACC-0001"))),
                fragment(6L, "ledger", List.of(Map.of("entry_id", entryId, "customer_id", 1, "memo", "stored")))));
    }

    @Test
    void newKeysKeepTheShapeOfTheOldOnes() {
        assertEquals("CUST-00107", BusinessEntityLifecycleService.shape("CUST-00042", 107));
        assertEquals("A-12345-X", BusinessEntityLifecycleService.shape("A-00001-X", 12345));
        assertEquals(8, BusinessEntityLifecycleService.shape(7, 8));
        assertEquals(9L, BusinessEntityLifecycleService.shape(7L, 9));
        assertEquals("ABC-4", BusinessEntityLifecycleService.shape("ABC", 4));
        assertEquals("1", BusinessEntityLifecycleService.canonicalValue(new java.math.BigDecimal("1.00")));
        assertEquals("01", BusinessEntityLifecycleService.canonicalValue("01"));
    }

    @Test
    void underscoreInTableNameCannotHideAnOutsideCascade() {
        target.execute("CREATE TABLE account0notes (id BIGINT PRIMARY KEY)");
        target.execute("CREATE TABLE account_notes (id BIGINT PRIMARY KEY)");
        target.execute("CREATE TABLE outside_notes (id BIGINT PRIMARY KEY, parent_id BIGINT REFERENCES account_notes(id) ON DELETE CASCADE)");
        target.update("INSERT INTO account_notes VALUES (1)");
        target.update("INSERT INTO outside_notes VALUES (1, 1)");
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(7L);
        entity.setRootTable("account_notes");
        entity.setBusinessKeyColumns("id");
        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(entity,
                List.of(member(1L, "root", "account_notes", "id", null, null)), null, Map.of()));

        var plan = previewDelete(List.of(Map.of("id", 1)));
        assertEquals("BLOCKED", plan.status());
        assertTrue(plan.blockers().stream().anyMatch(b -> b.contains("outside_notes") && b.contains("CASCADE")), plan.blockers().toString());
        assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("id", 1)), plan.runId()));
        assertEquals(1, count("outside_notes"));
        assertEquals(1, count("account_notes"));
    }

    @Test
    void unqualifiedMemberDoesNotCoverSameNamedTableInAnotherSchema() {
        target.execute("CREATE SCHEMA arch");
        target.execute("CREATE TABLE notes (id BIGINT PRIMARY KEY, customer_id BIGINT REFERENCES customers(customer_id) ON DELETE CASCADE)");
        target.execute("CREATE TABLE arch.notes (id BIGINT PRIMARY KEY, customer_id BIGINT REFERENCES public.customers(customer_id) ON DELETE CASCADE)");
        target.update("INSERT INTO notes VALUES (1, 1)");
        target.update("INSERT INTO arch.notes VALUES (2, 1)");
        var base = detail();
        List<BusinessEntityMemberEntity> members = new ArrayList<>(base.members());
        members.add(member(4L, "note", "notes", "id", "customer",
                "{\"parentTable\":\"customers\",\"parentColumns\":\"customer_id\",\"childTable\":\"notes\",\"childColumns\":\"customer_id\"}"));
        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(base.entity(), members, null, Map.of()));
        var plan = previewDelete(List.of(Map.of("customer_id", 1)));
        assertEquals("BLOCKED", plan.status(), plan.blockers().toString());
        assertTrue(plan.blockers().stream().anyMatch(b -> b.contains("notes") && b.contains("CASCADE")));
        assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 1)), plan.runId()));
        assertEquals(1, count("arch.notes"));
        // Removing the outside FK leaves the legitimate same-schema entity join fully usable.
        target.execute("DROP TABLE arch.notes");
        assertEquals("SUCCEEDED", delete(List.of(Map.of("customer_id", 1))).status());
        assertEquals(0, count("notes"));
    }

    @Test
    void evenAnOldRunCannotBeReconciledWhileItsCommitIsStillRunning() throws Exception {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        var plan = service.clone(42L, cloneRequest(1, null, null));
        connectionFactory.commitEntered = new CountDownLatch(1);
        connectionFactory.allowCommit = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<BusinessEntityLifecycleService.TaskResult> run = executor.submit(() -> service.clone(42L, cloneRequest(1, false, plan.runId())));
        try {
            assertTrue(connectionFactory.commitEntered.await(10, TimeUnit.SECONDS), "worker reached commit");
            Long id = meta.queryForObject("SELECT MAX(id) FROM be_entity_task_runs WHERE dry_run = FALSE", Long.class);
            assertEquals("COMMITTING", runStatus(id));
            meta.update("UPDATE be_entity_task_runs SET started_at = ? WHERE id = ?", Timestamp.from(Instant.now().minusSeconds(3600)), id);
            for (String outcome : List.of("COMMITTED", "NOT_COMMITTED")) {
                ApiException blocked = assertThrows(ApiException.class, () -> service.reconcile(id,
                        new BusinessEntityLifecycleService.ReconcileRequest(outcome, "operator observation")));
                assertTrue(blocked.getMessage().contains("termination"));
            }
            assertEquals("COMMITTING", runStatus(id));
            assertNull(meta.queryForObject("SELECT reconciled_outcome FROM be_entity_task_runs WHERE id = ?", String.class, id));
            connectionFactory.allowCommit.countDown();
            assertEquals("SUCCEEDED", run.get(10, TimeUnit.SECONDS).status());
            assertEquals(3, count("customers"));
        } finally {
            connectionFactory.allowCommit.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void uncertainCommitBlocksAnotherSavedConnectionToTheSamePhysicalTables() {
        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
        DataSourceEntity alias = new DataSourceEntity();
        alias.setId(501L);
        alias.setKind(targetDs.getKind());
        alias.setName("same database, another saved connection");
        alias.setJdbcUrl(TARGET_URL + (POSTGRES ? (TARGET_URL.contains("?") ? "&" : "?") + "ApplicationName=alias" : ";TRACE_LEVEL_FILE=0"));
        alias.setRole("BOTH");
        alias.setEnvironment("UAT");
        when(dataSources.getTargetCapable(501L)).thenReturn(alias);
        var aliasPreview = service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 1, 501L, null, null, true, null, null));
        var plan = service.clone(42L, cloneRequest(1, null, null));
        connectionFactory.commitThenThrow = true;
        assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(1, false, plan.runId())));
        connectionFactory.commitThenThrow = false;
        Long uncertainId = meta.queryForObject("SELECT MAX(id) FROM be_entity_task_runs", Long.class);
        var aliasPlan = service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 1, 501L, null, null, true, null, null));
        assertEquals("BLOCKED", aliasPlan.status());
        assertTrue(aliasPlan.blockers().stream().anyMatch(b -> b.contains("Run #" + uncertainId)));
        assertThrows(ApiException.class, () -> service.clone(42L,
                new BusinessEntityLifecycleService.CloneRequest(null, 1, 501L, null, null, false, null, aliasPreview.runId())));
        assertEquals(3, count("customers"));
        // Runs created before V121 have no fingerprint: they must also fail closed through aliases.
        meta.update("UPDATE be_entity_task_runs SET physical_targets_json = NULL WHERE id = ?", uncertainId);
        assertEquals("BLOCKED", service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 1, 501L, null, null, true, null, null)).status());
    }

    @Test
    void sequenceSettingsRejectCacheDescendingAndCycleWithoutDrawingValues() throws Exception {
        Connection c = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(c.prepareStatement(startsWith("SELECT seqincrement"))).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getLong(1)).thenReturn(1L);
        when(rs.getLong(2)).thenReturn(1000L);
        assertNotNull(BusinessEntityLifecycleService.sequenceBlocker(c, "public.ids"));
        when(rs.getLong(2)).thenReturn(1L);
        when(rs.getLong(1)).thenReturn(-1L);
        assertNotNull(BusinessEntityLifecycleService.sequenceBlocker(c, "public.ids"));
        when(rs.getLong(1)).thenReturn(1L);
        when(rs.getBoolean(3)).thenReturn(true);
        assertNotNull(BusinessEntityLifecycleService.sequenceBlocker(c, "public.ids"));
        when(rs.getBoolean(3)).thenReturn(false);
        assertNull(BusinessEntityLifecycleService.sequenceBlocker(c, "public.ids"));
        when(rs.next()).thenReturn(false);
        assertNotNull(BusinessEntityLifecycleService.sequenceBlocker(c, "public.ids"));
        verify(c, never()).prepareStatement(contains("nextval"));
    }

    @Test
    void cachedPostgresSequenceBlocksReloadAndCloneEvenIfAnApplicationHasReservedValues() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(POSTGRES, "PostgreSQL only");
        target.execute("CREATE TABLE ledger (entry_id BIGINT GENERATED ALWAYS AS IDENTITY (CACHE 1000) PRIMARY KEY,"
                + " customer_id BIGINT REFERENCES customers(customer_id), memo VARCHAR(20))");
        withLedger(900);
        try (Connection application = target.getDataSource().getConnection(); var statement = application.createStatement()) {
            statement.execute("SELECT nextval('public.ledger_entry_id_seq')"); // This session holds 2..1000.
            var reload = service.reloadVersion(42L, 1, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, true, null));
            assertEquals("BLOCKED", reload.status());
            assertTrue(reload.blockers().stream().anyMatch(b -> b.contains("CACHE 1")));
            assertEquals("BLOCKED", service.clone(42L, cloneRequest(1, true, null)).status());
            assertEquals(0, count("ledger"));
        }
    }

    @Test
    void postgresSequenceChangedAfterPreviewIsBlockedBeforeWrites() {
        org.junit.jupiter.api.Assumptions.assumeTrue(POSTGRES, "PostgreSQL only");
        target.execute("CREATE TABLE ledger (entry_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,"
                + " customer_id BIGINT REFERENCES customers(customer_id), memo VARCHAR(20))");
        withLedger(900);
        var plan = service.reloadVersion(42L, 1, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, true, null));
        assertEquals("PLANNED", plan.status());
        target.execute("ALTER SEQUENCE public.ledger_entry_id_seq CACHE 1000");
        assertThrows(ApiException.class, () -> service.reloadVersion(42L, 1,
                new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, false, plan.runId())));
        assertEquals(2, count("customers"));
        assertEquals(0, count("ledger"));
    }

    @Test
    void sequenceIsDrawnFromItsOwningTargetNotTheFirstGroupMember() throws Exception {
        var first = new BusinessEntityLifecycleService.Node(0, 1L, "parent", "parent", "public", 100L,
                null, List.of(), List.of("id"), null);
        var owner = new BusinessEntityLifecycleService.Node(1, 2L, "child", "child", "public", 101L,
                0, List.of("id"), List.of("id"), null);
        var nodes = List.of(first, owner);
        when(dataSources.getTargetCapable(501L)).thenReturn(targetDs);
        try (var targets = spy(service.new Targets(nodes, 500L, null,
                List.of(new BusinessEntityLifecycleService.TargetRoute(101L, 501L, "public"))))) {
            Connection parentConnection = mock(Connection.class);
            Connection ownerConnection = mock(Connection.class);
            DatabaseMetaData md = mock(DatabaseMetaData.class);
            when(parentConnection.getMetaData()).thenReturn(md);
            when(ownerConnection.getMetaData()).thenReturn(md);
            when(md.getDatabaseProductName()).thenReturn("PostgreSQL");
            when(md.getIdentifierQuoteString()).thenReturn("\"");
            doReturn(parentConnection).when(targets).connection(first);
            doReturn(ownerConnection).when(targets).connection(owner);
            doReturn(Set.of()).when(targets).identity(first);
            doReturn(Set.of("id")).when(targets).identity(owner);
            doReturn(Map.of("id", Types.BIGINT)).when(targets).types(first);
            doReturn(Map.of("id", Types.BIGINT)).when(targets).types(owner);
            PreparedStatement empty = mock(PreparedStatement.class);
            when(empty.executeQuery()).thenReturn(mock(ResultSet.class));
            when(parentConnection.prepareStatement(anyString())).thenReturn(empty);
            when(ownerConnection.prepareStatement(anyString())).thenReturn(empty);
            PreparedStatement sequence = mock(PreparedStatement.class);
            ResultSet name = mock(ResultSet.class);
            when(sequence.executeQuery()).thenReturn(name);
            when(name.next()).thenReturn(true);
            when(name.getString(1)).thenReturn("public.child_id_seq");
            when(ownerConnection.prepareStatement("SELECT pg_get_serial_sequence(?, ?)")).thenReturn(sequence);
            PreparedStatement settings = mock(PreparedStatement.class);
            ResultSet config = mock(ResultSet.class);
            when(settings.executeQuery()).thenReturn(config);
            when(config.next()).thenReturn(true);
            when(config.getLong(1)).thenReturn(1L);
            when(config.getLong(2)).thenReturn(1L);
            when(ownerConnection.prepareStatement(startsWith("SELECT seqincrement"))).thenReturn(settings);
            PreparedStatement next = mock(PreparedStatement.class);
            ResultSet values = mock(ResultSet.class);
            when(next.executeQuery()).thenReturn(values);
            when(values.next()).thenReturn(true, false);
            when(values.getLong(1)).thenReturn(901L);
            when(ownerConnection.prepareStatement(startsWith("SELECT nextval"))).thenReturn(next);
            var group = new BusinessEntityLifecycleService.KeyGroup("public.parent.id",
                    List.of(Map.entry(0, "id"), Map.entry(1, "id")), "Relationship key");
            var allocated = service.allocate(group, nodes, targets, Map.of("1", 1L), 1);
            assertEquals(901L, allocated.get(0).get("1"));
            verify(next).setString(1, "public.child_id_seq");
            verify(parentConnection, never()).prepareStatement(contains("nextval"));
            verify(parentConnection, never()).prepareStatement(contains("pg_get_serial_sequence"));
        }
    }

    // ------------------------------------------------------------------ fixtures

    private int count(String table) {
        return target.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static Map<String, Object> txn(long id, String account) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("txn_id", id);
        row.put("account_id", account);
        row.put("amount", "5.50");
        row.put("posted_at", "2026-01-02 10:00:00");
        return row;
    }

    private void capsuleVersion(int version, String name, List<Map<String, Object>> txns) {
        capsuleFragments(version, List.of(
                fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", name))),
                fragment(2L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1),
                        Map.of("account_id", "ACC-0002", "customer_id", 1))),
                fragment(3L, "transactions", txns)));
    }

    private void capsuleFragments(int version, List<BeEntityFragmentEntity> fragments) {
        BeEntityInstanceEntity instance = new BeEntityInstanceEntity();
        instance.setId(42L);
        instance.setEntityId(7L);
        instance.setBusinessKeyJson("{\"customer_id\":1}");
        instance.setCurrentVersion(version);
        when(capsules.provisionSource(eq(42L), any())).thenReturn(
                new BusinessEntityCapsuleService.ProvisionSource(instance, version, fragments));
    }

    private static BeEntityFragmentEntity fragment(Long memberId, String table, List<Map<String, Object>> rows) {
        BeEntityFragmentEntity f = new BeEntityFragmentEntity();
        f.setMemberId(memberId);
        f.setTableName(table);
        f.setFragmentType("MASKED");
        try {
            f.setPayloadJson(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(rows));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        f.setRowCount(rows.size());
        return f;
    }

    private static BusinessEntityService.BusinessEntityDetail detail() {
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(7L);
        entity.setName("Customer");
        entity.setRootTable("customers");
        entity.setBusinessKeyColumns("customer_id");
        BusinessEntityMemberEntity customers = member(1L, "customer", "customers", "customer_id", null, null);
        BusinessEntityMemberEntity accounts = member(2L, "account", "accounts", "account_id", "customer",
                "{\"parentTable\":\"customers\",\"parentColumns\":\"customer_id\",\"childTable\":\"accounts\",\"childColumns\":\"customer_id\"}");
        BusinessEntityMemberEntity transactions = member(3L, "transaction", "transactions", "txn_id", "account",
                "{\"parentTable\":\"accounts\",\"parentColumns\":\"account_id\",\"childTable\":\"transactions\",\"childColumns\":\"account_id\"}");
        // Listed child-first on purpose: the service must still order parents before children.
        return new BusinessEntityService.BusinessEntityDetail(entity, List.of(transactions, customers, accounts), null, Map.of());
    }

    private static BusinessEntityMemberEntity member(Long id, String role, String table, String keys, String joinTo, String relation) {
        BusinessEntityMemberEntity m = new BusinessEntityMemberEntity();
        m.setId(id);
        m.setEntityId(7L);
        m.setLogicalRole(role);
        m.setTableName(table);
        m.setKeyColumns(keys);
        m.setJoinToRole(joinTo);
        m.setRelationshipJson(relation);
        m.setDataSourceId(100L);
        return m;
    }
}
