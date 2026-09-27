package io.forgetdm.virtualization;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OracleNativeExecutionServiceTest {
    JdbcTemplate jdbc;
    OracleNativeService plans;
    OracleNativeWorkerClient workers;
    DataSourceService sources;
    ExecutorService executor;
    OracleNativeExecutionService service;
    OracleNativeWorkerClient.Worker worker;
    List<Runnable> queue;
    AccessPrincipal user = new AccessPrincipal(1L, "admin", "Admin", Set.of(), Set.of("admin.all"));
    OracleNativeService.Plan plan;
    String pgSchema;
    javax.sql.DataSource database;
    @BeforeEach void setup() {
        String pg = System.getenv("SCENARA_NATIVE_TEST_JDBC_URL");
        javax.sql.DataSource db;
        if (pg != null && !pg.isBlank()) {
            pgSchema = "scenara_native_test_" + UUID.randomUUID().toString().replace("-", "");
            var root = new DriverManagerDataSource(pg, System.getenv("SCENARA_NATIVE_TEST_DB_USER"), System.getenv("SCENARA_NATIVE_TEST_DB_PASS"));
            new JdbcTemplate(root).execute("CREATE SCHEMA " + pgSchema);
            db = new DriverManagerDataSource(pg + (pg.contains("?") ? "&" : "?") + "currentSchema=" + pgSchema,
                    System.getenv("SCENARA_NATIVE_TEST_DB_USER"), System.getenv("SCENARA_NATIVE_TEST_DB_PASS"));
        } else db = new DriverManagerDataSource("jdbc:h2:mem:native" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        database = db;
        jdbc = new JdbcTemplate(db); jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)"); jdbc.update("INSERT INTO forge_users VALUES(1),(2)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V126__oracle_native_execution.sql")).execute(db);
        plans = mock(OracleNativeService.class); workers = mock(OracleNativeWorkerClient.class); sources = mock(DataSourceService.class); executor = mock(ExecutorService.class);
        service = new OracleNativeExecutionService(jdbc, plans, workers, sources, executor);
        var settings = new OracleNativeService.PlanRequest(11L, "stage.example.test", "STAGE1", "/stage/native", "/backup/native", "/oracle/home", "tank/scenara/stage", "100", true);
        worker = new OracleNativeWorkerClient.Worker("lab", "Isolated Oracle lab", 11L, "stage.example.test", "scenara", 22, "key", "hosts", settings);
        var inventory = new OracleNativeInspector.Inventory(19, "19c", "PROD", "PROD", "123", "1", "1000", "ARCHIVELOG", "PRIMARY", "READ WRITE", "Linux x86 64-bit", "NO", "0", "FALSE", 0, List.of("/source/data/system.dbf"));
        var ready = new OracleNativeService.Readiness(11L, "Oracle", OracleNativeService.MODE, "SOURCE_ELIGIBLE_PLAN_ONLY", true, false, java.time.Instant.now(), inventory, List.of());
        plan = new OracleNativeService.Plan(OracleNativeService.MODE, "DBA_REVIEW_REQUIRED", false, java.time.Instant.now(), ready,
                Map.of("sourceDbid", "123", "untilScnExclusive", "100", "zfsDataset", "tank/scenara/stage"), List.of(), List.of(), List.of());
        when(plans.plan(any())).thenReturn(plan); when(workers.worker("lab")).thenReturn(worker); when(workers.workers()).thenReturn(List.of(worker)); when(workers.enabled()).thenReturn(true);
        when(workers.call(eq(worker), anyMap())).thenAnswer(call -> {
            Map<String, Object> input = call.getArgument(1);
            return Map.of("runId", input.get("runId"), "status", "READY", "stage", "PREFLIGHT", "profileDigest", "a".repeat(64));
        });
        queue = new ArrayList<>(); when(executor.submit(any(Runnable.class))).thenAnswer(call -> { queue.add(call.getArgument(0)); return null; });
    }
    @AfterEach void cleanup() {
        // Only the test's freshly generated schema. Never drop a shared/public schema.
        if (pgSchema != null && database != null && pgSchema.matches("scenara_native_test_[a-f0-9]{32}")) new JdbcTemplate(database).execute("DROP SCHEMA " + pgSchema + " CASCADE");
    }
    <T> T as(Supplier<T> work) { return AccessContext.callAs(user, null, work); }
    String preview() { return (String) as(() -> service.preview(new OracleNativeExecutionService.PreviewRequest("lab", "100", true))).get("id"); }
    String capture() {
        String id = preview(); execute(id);
        service.update(id, Map.of("status", "SNAPSHOT_CAPTURED", "stage", "COMPLETE", "snapshot", "tank/scenara/stage@scenara-" + id,
                "snapshotGuid", "777", "auxiliaryDbid", "456", "datafileCount", 1));
        return id;
    }
    String lifecycle(String op, String parent) {
        return (String) as(() -> service.lifecyclePreview(new OracleNativeExecutionService.LifecycleRequest("lab", op, parent, null, "100", true))).get("id");
    }
    @Test void lifecycleDisabledEvenWhenRestoreEnabled() {
        assertThrows(ApiException.class, () -> lifecycle("CAPTURE_IMAGE", null));
        verify(workers, never()).call(any(), any());
    }
    @Test void lifecycleRequiresConsentAndKnownOperation() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        assertThrows(ApiException.class, () -> as(() -> service.lifecyclePreview(new OracleNativeExecutionService.LifecycleRequest("lab", "OPEN", null, null, "100", false))));
        assertThrows(ApiException.class, () -> lifecycle("DESTROY", null));
        assertThrows(ApiException.class, () -> lifecycle(null, null));
    }
    @Test void openConsumesClosedStateAndBookmarkConsumesOpenState() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture(), open = lifecycle("OPEN", parent); execute(open);
        service.update(open, Map.of("status", "OPEN_RESTRICTED", "stage", "COMPLETE", "auxiliaryDbid", "456", "datasetGuid", "999"));
        assertEquals("SUPERSEDED", as(() -> service.get(parent)).get("status"));
        assertEquals(false, as(() -> service.get(open)).get("usableVdb"));
        assertEquals(false, as(() -> service.get(open)).get("applicationCutoverEnabled"));
        String bookmark = lifecycle("BOOKMARK", open); execute(bookmark);
        service.update(bookmark, Map.of("status", "BOOKMARK_CAPTURED", "stage", "COMPLETE", "auxiliaryDbid", "456", "datasetGuid", "999",
                "snapshot", "tank/scenara/stage@scenara-" + bookmark, "snapshotGuid", "888", "datafileCount", 1));
        assertEquals("SUPERSEDED", as(() -> service.get(open)).get("status"));
        assertEquals("BOOKMARK_CAPTURED", as(() -> service.get(bookmark)).get("status"));
        assertThrows(ApiException.class, () -> lifecycle("BOOKMARK", open));
    }
    @Test void lifecycleParentMustRemainCurrentBeforeExecute() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture(), open = lifecycle("OPEN", parent);
        jdbc.update("UPDATE oracle_native_runs SET status='SUPERSEDED' WHERE id=?", parent);
        assertThrows(ApiException.class, () -> execute(open));
        assertEquals("PREVIEW", as(() -> service.get(open)).get("status"));
    }
    @Test void openedDatabaseCannotRetainSourceDatabaseIdentity() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String id = lifecycle("OPEN", capture()); execute(id);
        service.update(id, Map.of("status", "OPEN_RESTRICTED", "stage", "COMPLETE", "auxiliaryDbid", "123", "datasetGuid", "999"));
        assertEquals("RECOVERY_REQUIRED", as(() -> service.get(id)).get("status"));
    }
    @Test void imageCaptureMustRetainSourceIdentityAndHaveSnapshotEvidence() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String id = lifecycle("CAPTURE_IMAGE", null); execute(id);
        service.update(id, Map.of("status", "IMAGE_CAPTURED", "stage", "COMPLETE", "auxiliaryDbid", "123", "datasetGuid", "999",
                "snapshot", "tank/scenara/stage@scenara-" + id, "snapshotGuid", "888", "datafileCount", 2));
        assertEquals("IMAGE_CAPTURED", as(() -> service.get(id)).get("status"));
    }
    @Test void lifecycleRejectsWrongParentOwnerAndWrongTransition() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture();
        assertThrows(ApiException.class, () -> lifecycle("BOOKMARK", parent));
        user = new AccessPrincipal(2L, "other", "Other", Set.of(), Set.of("admin.all"));
        assertThrows(ApiException.class, () -> lifecycle("OPEN", parent));
    }
    @Test void refreshAndRewindCannotOverwriteParentOrExistingBranch() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture();
        jdbc.update("UPDATE oracle_native_runs SET status='BOOKMARK_CAPTURED' WHERE id=?", parent);
        for (String op : List.of("PROVISION", "REFRESH", "REWIND", "INCREMENTAL_REFRESH"))
            assertThrows(ApiException.class, () -> lifecycle(op, parent));
    }
    @Test void clonePreviewRequiresTheSelectedImageBoundary() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture();
        var moved = new LinkedHashMap<>(plan.parameters()); moved.put("untilScnExclusive", "200");
        when(plans.plan(any())).thenReturn(new OracleNativeService.Plan(plan.mode(), plan.status(), plan.executionEnabled(), plan.createdAt(), plan.readiness(), moved, plan.artifacts(), plan.steps(), plan.executionBlockers()));
        assertThrows(ApiException.class, () -> lifecycle("OPEN", parent));
    }
    String branchPreview() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture();
        jdbc.update("UPDATE oracle_native_runs SET status='BOOKMARK_CAPTURED' WHERE id=?", parent);
        var settings = new OracleNativeService.PlanRequest(11L, "stage.example.test", "BRANCH1", "/stage/branch", "/backup/native", "/oracle/home", "tank/scenara/branch", "100", true);
        var branch = new OracleNativeWorkerClient.Worker("branch", "Branch", 11L, worker.host(), worker.user(), 22, "key", "hosts", settings);
        when(workers.worker("branch")).thenReturn(branch);
        when(workers.call(eq(branch), anyMap())).thenAnswer(call -> {
            Map<String, Object> input = call.getArgument(1);
            return Map.of("runId", input.get("runId"), "status", "READY", "stage", "PREFLIGHT", "profileDigest", "a".repeat(64));
        });
        var parameters = new LinkedHashMap<>(plan.parameters()); parameters.put("zfsDataset", "tank/scenara/branch");
        when(plans.plan(any())).thenReturn(new OracleNativeService.Plan(plan.mode(), plan.status(), plan.executionEnabled(), plan.createdAt(), plan.readiness(), parameters, plan.artifacts(), plan.steps(), plan.executionBlockers()));
        return (String) as(() -> service.lifecyclePreview(new OracleNativeExecutionService.LifecycleRequest("branch", "PROVISION", parent, null, "100", true))).get("id");
    }
    @Test void branchSuccessNeedsNewIdentityAndExactOriginWithoutConsumingSnapshot() {
        String id = branchPreview(); execute(id);
        String parent = (String) as(() -> service.get(id)).get("parentRunId");
        service.update(id, Map.of("status", "OPEN_RESTRICTED", "stage", "COMPLETE", "auxiliaryDbid", "789", "datasetGuid", "999",
                "originSnapshot", "tank/scenara/stage@scenara-" + parent));
        assertEquals("OPEN_RESTRICTED", as(() -> service.get(id)).get("status"));
        assertEquals("BOOKMARK_CAPTURED", as(() -> service.get(parent)).get("status"));
        assertEquals("100", as(() -> service.get(id)).get("recoveryScnExclusive"));
    }
    @Test void branchCannotReportSuccessUsingItsParentDatabaseId() {
        String id = branchPreview(); execute(id);
        String parent = (String) as(() -> service.get(id)).get("parentRunId");
        service.update(id, Map.of("status", "OPEN_RESTRICTED", "stage", "COMPLETE", "auxiliaryDbid", "456", "datasetGuid", "999",
                "originSnapshot", "tank/scenara/stage@scenara-" + parent));
        assertEquals("RECOVERY_REQUIRED", as(() -> service.get(id)).get("status"));
    }
    Map<String, Object> execute(String id) { return as(() -> service.execute(id, new OracleNativeExecutionService.Confirmation(true))); }
    @Test void disabledAndNonAdminCannotDispatch() {
        user = new AccessPrincipal(2L, "operator", "Operator", Set.of(), Set.of("virtualization.manage"));
        assertThrows(ApiException.class, this::preview); verifyNoInteractions(workers, plans);
    }
    @Test void explicitConsentRequiredBeforeWorkerProbe() {
        assertThrows(ApiException.class, () -> as(() -> service.preview(new OracleNativeExecutionService.PreviewRequest("lab", "100", false))));
        verify(workers, never()).call(any(), any());
    }
    @Test void previewDoesNotExecuteAndDoesNotExposePrivateSettings() {
        String id = preview(); var view = as(() -> service.get(id)); assertEquals("PREVIEW", view.get("status"));
        assertFalse(view.containsKey("request_json")); assertEquals(false, view.get("usableVdb")); assertTrue(queue.isEmpty());
        assertFalse(view.toString().contains("/source/data"));
    }
    @Test void singleUseAndConfirmation() {
        String id = preview(); assertThrows(ApiException.class, () -> as(() -> service.execute(id, new OracleNativeExecutionService.Confirmation(false))));
        execute(id); assertEquals(1, queue.size()); assertThrows(ApiException.class, () -> execute(id)); assertEquals(1, queue.size());
    }
    @Test void expiredPreviewCannotClaim() {
        String id = preview(); jdbc.update("UPDATE oracle_native_runs SET expires_at=TIMESTAMP '2000-01-01 00:00:00' WHERE id=?", id);
        assertThrows(ApiException.class, () -> execute(id)); assertTrue(queue.isEmpty());
    }
    @Test void ownerAndCurrentSourceVisibilityAreEnforced() {
        String id = preview(); user = new AccessPrincipal(2L, "other", "Other", Set.of(), Set.of("admin.all"));
        assertThrows(ApiException.class, () -> as(() -> service.get(id))); assertThrows(ApiException.class, () -> execute(id));
        user = new AccessPrincipal(1L, "admin", "Admin", Set.of(), Set.of("admin.all"));
        when(sources.getSourceCapable(11L)).thenThrow(ApiException.notFound("hidden")); assertThrows(ApiException.class, () -> execute(id));
    }
    @Test void sourceIdentityChangeBlocksExecution() {
        String id = preview(); var changed = new HashMap<>(plan.parameters()); changed.put("sourceDbid", "456");
        when(plans.plan(any())).thenReturn(new OracleNativeService.Plan(plan.mode(), plan.status(), false, plan.createdAt(), plan.readiness(), changed, List.of(), List.of(), List.of()));
        assertThrows(ApiException.class, () -> execute(id)); assertTrue(queue.isEmpty());
    }
    @Test void sameDatasetCannotHaveTwoRunsEvenWithDifferentPreview() {
        String one = preview(), two = preview(); execute(one); assertThrows(ApiException.class, () -> execute(two)); assertEquals(1, queue.size());
    }
    @Test void simultaneousClicksDispatchExactlyOnce() throws Exception {
        String id = preview(); var barrier = new java.util.concurrent.CyclicBarrier(2);
        when(plans.plan(any())).thenAnswer(call -> { barrier.await(10, java.util.concurrent.TimeUnit.SECONDS); return plan; });
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Boolean> click = () -> { try { execute(id); return true; } catch (ApiException rejected) { return false; } };
            var one = pool.submit(click); var two = pool.submit(click);
            assertNotEquals(one.get(15, java.util.concurrent.TimeUnit.SECONDS), two.get(15, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, queue.size());
        } finally { pool.shutdownNow(); }
    }
    @Test void lossOfConnectionRetainsClaimAndReconcileNeverRedispatches() {
        String id = preview(); execute(id); when(workers.call(any(), any())).thenThrow(ApiException.bad("connection lost")); queue.get(0).run();
        assertEquals("RECOVERY_REQUIRED", as(() -> service.get(id)).get("status")); assertNotNull(jdbc.queryForObject("SELECT resource_key FROM oracle_native_runs WHERE id=?", String.class, id));
        as(() -> service.reconcile(id)); assertEquals(1, queue.size()); assertThrows(ApiException.class, () -> execute(id));
    }
    @Test void successRequiresClosedSnapshotEvidenceAndCannotRegress() {
        String id = preview(); execute(id);
        var result = Map.<String, Object>of("status", "SNAPSHOT_CAPTURED", "stage", "COMPLETE", "snapshot", "tank/scenara/stage@scenara-" + id,
                "snapshotGuid", "789", "auxiliaryDbid", "456", "datafileCount", 3);
        service.update(id, result); service.update(id, Map.of("status", "RUNNING", "stage", "RMAN_DUPLICATE"));
        assertEquals("SNAPSHOT_CAPTURED", as(() -> service.get(id)).get("status")); assertEquals(false, as(() -> service.get(id)).get("usableVdb"));
        assertNotNull(jdbc.queryForObject("SELECT resource_key FROM oracle_native_runs WHERE id=?", String.class, id));
    }
    @Test void incompleteSuccessIsUncertainAndNeverPublishesVdb() {
        String id = preview(); execute(id); service.update(id, Map.of("status", "SNAPSHOT_CAPTURED", "stage", "COMPLETE"));
        assertEquals("RECOVERY_REQUIRED", as(() -> service.get(id)).get("status"));
    }
    @Test void workerProbeFailureDoesNotCreateRunnablePreview() {
        when(workers.call(any(), any())).thenReturn(Map.of("status", "BLOCKED")); assertThrows(ApiException.class, this::preview);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM oracle_native_runs", Integer.class));
    }
    @Test void rawWorkerDiagnosticsAreNotExposed() {
        var result = OracleNativeExecutionService.sanitize(Map.of("password", "secret", "stderr", "jdbc:oracle:secret", "stage", "x".repeat(1000), "errorCode", "BACKUP_SIZE_CHANGED"));
        assertEquals(Map.of("errorCode", "BACKUP_SIZE_CHANGED"), result);
    }

    // ------------------------------------------------------------------ dedicated pool, restart sweep, release

    @Test void fullExecutorFreesTheSlotAndSendsNothing() {
        String id = preview();
        when(executor.submit(any(Runnable.class))).thenThrow(new java.util.concurrent.RejectedExecutionException("full"));
        assertThrows(ApiException.class, () -> execute(id));
        assertEquals("BLOCKED", as(() -> service.get(id)).get("status"));
        assertNull(jdbc.queryForObject("SELECT resource_key FROM oracle_native_runs WHERE id=?", String.class, id));
        verify(workers, times(1)).call(eq(worker), argThat(m -> m != null && "probe".equals(m.get("action"))));
        verify(workers, never()).call(any(), argThat(m -> m != null && "execute".equals(m.get("action"))));
    }
    @Test void queuedRunReconciledMeanwhileIsNeverDispatched() {
        String id = preview(); execute(id);
        jdbc.update("UPDATE oracle_native_runs SET status='RECOVERY_REQUIRED' WHERE id=?", id);
        queue.get(0).run();
        verify(workers, never()).call(any(), argThat(m -> m != null && "execute".equals(m.get("action"))));
    }
    @Test void dispatchMarksRunningBeforeCallingTheWorker() {
        String id = preview(); execute(id);
        when(workers.call(any(), argThat(m -> m != null && "execute".equals(m.get("action"))))).thenAnswer(call -> {
            assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM oracle_native_runs WHERE id=?", String.class, id));
            return Map.of("runId", id, "status", "RECOVERY_REQUIRED", "stage", "RMAN_DUPLICATE", "errorCode", "RMAN_RECOVERY_FAILED");
        });
        queue.get(0).run();
        assertEquals("RECOVERY_REQUIRED", as(() -> service.get(id)).get("status"));
    }
    @Test void sweepReadsTheJournalOfStaleRunsAndNeverRedispatches() {
        String id = preview(); execute(id);
        // Simulate a backend restart: the queued call is lost and the run is old.
        queue.clear();
        service = new OracleNativeExecutionService(jdbc, plans, workers, sources, executor);
        jdbc.update("UPDATE oracle_native_runs SET updated_at=TIMESTAMP '2000-01-01 00:00:00' WHERE id=?", id);
        when(workers.call(any(), argThat(m -> m != null && "status".equals(m.get("action")))))
                .thenReturn(Map.of("runId", id, "status", "RUNNING", "stage", "RMAN_DUPLICATE"));
        service.reconcileInterrupted();
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM oracle_native_runs WHERE id=?", String.class, id));
        int events = jdbc.queryForObject("SELECT COUNT(*) FROM oracle_native_events WHERE run_id=?", Integer.class, id);
        jdbc.update("UPDATE oracle_native_runs SET updated_at=TIMESTAMP '2000-01-01 00:00:00' WHERE id=?", id);
        service.reconcileInterrupted();
        assertEquals(events, jdbc.queryForObject("SELECT COUNT(*) FROM oracle_native_events WHERE run_id=?", Integer.class, id), "no event per repeated read");
        when(workers.call(any(), argThat(m -> m != null && "status".equals(m.get("action"))))).thenThrow(ApiException.bad("unreachable"));
        jdbc.update("UPDATE oracle_native_runs SET updated_at=TIMESTAMP '2000-01-01 00:00:00' WHERE id=?", id);
        service.reconcileInterrupted();
        assertEquals("RECOVERY_REQUIRED", jdbc.queryForObject("SELECT status FROM oracle_native_runs WHERE id=?", String.class, id));
        verify(workers, never()).call(any(), argThat(m -> m != null && "execute".equals(m.get("action"))));
    }
    @Test void sweepLeavesFreshAndInFlightRunsAlone() {
        String id = preview(); execute(id);
        jdbc.update("UPDATE oracle_native_runs SET updated_at=TIMESTAMP '2000-01-01 00:00:00' WHERE id=?", id);
        service.reconcileInterrupted(); // still queued in this JVM
        verify(workers, never()).call(any(), argThat(m -> m != null && "status".equals(m.get("action"))));
        when(workers.enabled()).thenReturn(false);
        service = new OracleNativeExecutionService(jdbc, plans, workers, sources, executor);
        service.reconcileInterrupted(); // feature disabled
        verify(workers, never()).call(any(), argThat(m -> m != null && "status".equals(m.get("action"))));
    }
    @Test void releaseFreesTheDatasetOnlyWhenTheWorkerConfirmsCleanup() {
        String id = capture();
        assertThrows(ApiException.class, () -> as(() -> service.release(id, new OracleNativeExecutionService.ReleaseRequest(false))));
        when(workers.call(any(), argThat(m -> m != null && "release".equals(m.get("action")))))
                .thenReturn(Map.of("runId", id, "status", "RECOVERY_REQUIRED", "errorCode", "STAGING_NOT_EMPTY"));
        var refused = assertThrows(ApiException.class, () -> as(() -> service.release(id, new OracleNativeExecutionService.ReleaseRequest(true))));
        assertTrue(refused.getMessage().contains("STAGING_NOT_EMPTY"), refused.getMessage());
        assertNotNull(jdbc.queryForObject("SELECT resource_key FROM oracle_native_runs WHERE id=?", String.class, id));
        when(workers.call(any(), argThat(m -> m != null && "release".equals(m.get("action")))))
                .thenReturn(Map.of("runId", id, "status", "RELEASED", "stage", "COMPLETE"));
        assertEquals("RELEASED", as(() -> service.release(id, new OracleNativeExecutionService.ReleaseRequest(true))).get("status"));
        assertNull(jdbc.queryForObject("SELECT resource_key FROM oracle_native_runs WHERE id=?", String.class, id));
        // The same dataset can now take a new restore.
        String next = preview(); execute(next); assertEquals(2, queue.size());
        // A released run is final: a late worker answer cannot revive it.
        service.update(id, Map.of("status", "RECOVERY_REQUIRED", "stage", "UNKNOWN"));
        assertEquals("RELEASED", as(() -> service.get(id)).get("status"));
    }
    @Test void releaseRefusesActiveRunsLifecycleRunsAndParents() {
        when(workers.lifecycleEnabled()).thenReturn(true);
        String parent = capture();
        String open = lifecycle("OPEN", parent);
        assertThrows(ApiException.class, () -> as(() -> service.release(parent, new OracleNativeExecutionService.ReleaseRequest(true))));
        assertThrows(ApiException.class, () -> as(() -> service.release(open, new OracleNativeExecutionService.ReleaseRequest(true))));
        jdbc.update("UPDATE oracle_native_runs SET status='BLOCKED' WHERE id=?", open);
        jdbc.update("UPDATE oracle_native_runs SET status='RUNNING' WHERE id=?", parent);
        var active = assertThrows(ApiException.class, () -> as(() -> service.release(parent, new OracleNativeExecutionService.ReleaseRequest(true))));
        assertTrue(active.getMessage().contains("still be working"), active.getMessage());
        verify(workers, never()).call(any(), argThat(m -> m != null && "release".equals(m.get("action"))));
    }
    @Test void dedicatedExecutorIsBoundedAndRejectsWhenFull() throws Exception {
        var env = new org.springframework.mock.env.MockEnvironment().withProperty("scenara.oracle-native.max-concurrent-operations", "1")
                .withProperty("scenara.oracle-native.max-queued-operations", "0");
        var pool = new OracleNativeExecutor(env);
        try {
            var hold = new java.util.concurrent.CountDownLatch(1);
            pool.executor().submit(() -> { try { hold.await(); } catch (InterruptedException ignored) { } });
            assertThrows(java.util.concurrent.RejectedExecutionException.class, () -> pool.executor().submit(() -> { }));
            hold.countDown();
        } finally { pool.destroy(); }
    }
}
