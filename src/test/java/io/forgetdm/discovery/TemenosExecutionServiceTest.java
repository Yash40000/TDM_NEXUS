package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.CapsuleCrypto;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.temenos.TemenosDemoDatabase;
import io.forgetdm.core.temenos.TemenosWorkspace;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemenosExecutionServiceTest {
    final ObjectMapper json = new ObjectMapper();
    final TemenosWorkspaceService workspaces = mock(TemenosWorkspaceService.class);
    final DataSourceService sources = mock(DataSourceService.class);
    final DataSourceEntity source = new DataSourceEntity();
    final AuditService audit = mock(AuditService.class);
    final ExecutorService executor = mock(ExecutorService.class);
    final List<Runnable> queued = new ArrayList<>();
    final ForgeProps props = new ForgeProps();
    final AccessPrincipal actor = new AccessPrincipal(1L, "operator", "Operator", Set.of(), Set.of("admin.all"));
    JdbcTemplate jdbc;
    TemenosExecutionService service;

    @BeforeEach void setup() throws Exception {
        var database = new DriverManagerDataSource("jdbc:h2:mem:temenos_execution_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V110__temenos_xml_workspace.sql"), new ClassPathResource("db/migration/V112__temenos_execution_runs.sql"), new ClassPathResource("db/migration/V113__temenos_clone_delivery.sql"), new ClassPathResource("db/migration/V114__temenos_staging_checkpoint.sql"),new ClassPathResource("db/migration/V115__temenos_clone_lifecycle.sql")).execute(database);
        jdbc = new JdbcTemplate(database);
        props.setCapsuleSecret("test-only-private-capsule-secret-not-production-123456789");
        service = runtime();
        source.setId(12L); source.setVersion(1L); source.setKind("ORACLE"); source.setJdbcUrl("jdbc:oracle:thin:@test.invalid:1521/demo"); source.setUsername("DEMO"); source.setRole("SOURCE"); source.setEnvironment("DEMO");
        when(sources.getSourceCapable(12L)).thenReturn(source);
        doAnswer(invocation -> { queued.add(invocation.getArgument(0)); return null; }).when(executor).execute(any(Runnable.class));
        jdbc.update("INSERT INTO temenos_xml_workspace(id,owner_user_id,name,definition_json,created_at) VALUES(?,?,?,?,?)", "workspace-1", 1L, "Demo", json.writeValueAsString(TemenosDemoDatabase.definition(12L, "BANK", "FTDM_DEMO_TEST", true)), Timestamp.from(Instant.now()));
        when(workspaces.run("workspace-1")).thenReturn(result(205));
    }

    TemenosExecutionService runtime() {
        return new TemenosExecutionService(jdbc, json, workspaces, sources, new CapsuleCrypto(props), props, audit, executor);
    }
    <T> T as(Supplier<T> action) { return AccessContext.callAs(actor, null, action); }
    TemenosExecutionService.Summary create() { return as(() -> service.create(new TemenosExecutionService.Create("workspace-1"))); }
    TemenosExecutionService.Summary ready() { var queued = create(); this.queued.remove(0).run(); return as(() -> service.get(queued.id())); }
    TemenosWorkspace.Result result(int count) {
        var records = IntStream.range(0, count).mapToObj(i -> new TemenosWorkspace.Output("CUSTOMER", String.format("%06d", i), "<row id=\"" + i + "\"><c1>fictional-masked-person-" + i + "</c1></row>")).toList();
        return new TemenosWorkspace.Result("VALIDATED", Map.of("CUSTOMER", count), List.of("CUSTOMER"), List.of("Fictional test snapshot"), records, false, "Bounded fixtures", Map.of("ri", "PASSED"), List.of());
    }

    @Test void rejectsDefaultEncryptionSecretBeforeQueueOrExtraction() {
        props.setCapsuleSecret("change-me-in-production");
        var failure = as(() -> assertThrows(ApiException.class, this::create));
        assertTrue(failure.getMessage().contains("capsule-secret"));
        verifyNoInteractions(workspaces, executor);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution", Integer.class));
    }

    @Test void requiresOwnerAndPermissionsBeforeQueue() {
        var noRun = new AccessPrincipal(1L, "reader", "Reader", Set.of(), Set.of("discovery.read", "datasource.read"));
        AccessContext.callAs(noRun, null, () -> { assertThrows(ApiException.class, this::createWithoutActor); return null; });
        var other = new AccessPrincipal(2L, "other", "Other", Set.of(), Set.of("admin.all"));
        AccessContext.callAs(other, null, () -> { assertThrows(ApiException.class, this::createWithoutActor); return null; });
        verifyNoInteractions(workspaces, executor);
    }
    TemenosExecutionService.Summary createWithoutActor() { return service.create(new TemenosExecutionService.Create("workspace-1")); }

    @Test void freezesReviewedConfigurationAndStagesAuthenticatedEncryptedChunks() {
        var queued = create();
        assertEquals("QUEUED", queued.status());
        assertThrows(ApiException.class, () -> as(() -> service.records(queued.id(), 0, 2)));
        this.queued.remove(0).run();
        var done = as(() -> service.get(queued.id()));
        assertEquals("READY", done.status()); assertEquals(205, done.recordCount()); assertEquals(205, done.stagedRecords()); assertEquals(3, done.chunkCount());
        assertEquals("NONE", done.deliveryState());
        var page = as(() -> service.records(done.id(), 99, 3));
        assertEquals(List.of("000099", "000100", "000101"), page.records().stream().map(TemenosWorkspace.Output::recid).toList());
        assertTrue(as(() -> service.records(done.id(), 1000, 10)).records().isEmpty());
        var snapshot = as(() -> service.loadSnapshot(done.id()));
        assertEquals(205, snapshot.result().records().size()); assertEquals(12L, snapshot.definition().dataSourceId()); assertFalse(snapshot.result().sourceModified());
        assertEquals(TemenosExecutionService.sourceFingerprint(source), snapshot.sourceFingerprint());
        String ciphertext = jdbc.queryForObject("SELECT manifest_cipher FROM temenos_execution WHERE id=?", String.class, done.id());
        assertFalse(ciphertext.contains("BANK")); assertFalse(ciphertext.contains("FTDM_DEMO_TEST"));
        for (String value : jdbc.queryForList("SELECT cipher_text FROM temenos_execution_chunk", String.class)) {
            assertFalse(value.contains("<row")); assertFalse(value.contains("fictional-masked"));
        }
        verify(workspaces, times(1)).run("workspace-1");
        verify(sources, atLeastOnce()).getSourceCapable(12L);
    }

    @Test void pageSizesAreBounded() {
        var done = ready();
        as(() -> { assertThrows(ApiException.class, () -> service.records(done.id(), -1, 10)); assertThrows(ApiException.class, () -> service.records(done.id(), 0, 0)); assertThrows(ApiException.class, () -> service.records(done.id(), 0, 201)); return null; });
    }

    @Test void oneExtractionLeaseAcrossServiceInstances() {
        create();
        var another = runtime();
        as(() -> { assertThrows(ApiException.class, () -> another.create(new TemenosExecutionService.Create("workspace-1"))); return null; });
        assertEquals(1, queued.size());
    }

    @Test void queuedSourceRepointIsRejectedBeforeAnySourceRead() {
        var first = create(); source.setJdbcUrl("jdbc:oracle:thin:@different.invalid:1521/demo");
        queued.remove(0).run();
        assertEquals("SOURCE_CHANGED", as(() -> service.get(first.id())).failureCode());
        verifyNoInteractions(workspaces);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk", Integer.class));
    }

    @Test void sourceRepointDuringExtractionWithholdsOutput() {
        when(workspaces.run("workspace-1")).thenAnswer(call -> { source.setVersion(2L); source.setJdbcUrl("jdbc:oracle:thin:@different.invalid:1521/demo"); return result(1); });
        var first = create(); queued.remove(0).run();
        var failed = as(() -> service.get(first.id()));
        assertEquals("FAILED", failed.status()); assertEquals("SOURCE_CHANGED", failed.failureCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk", Integer.class));
        as(() -> { assertThrows(ApiException.class, () -> service.loadSnapshot(first.id())); return null; });
    }

    @Test void downloadedSnapshotRetainsOriginalSourceIdentityAfterRegistrationChange() {
        String original = TemenosExecutionService.sourceFingerprint(source); var done = ready();
        source.setVersion(2L); source.setJdbcUrl("jdbc:oracle:thin:@different.invalid:1521/demo");
        var snapshot = as(() -> service.loadSnapshot(done.id()));
        assertEquals(original, snapshot.sourceFingerprint()); assertNotEquals(TemenosExecutionService.sourceFingerprint(source), snapshot.sourceFingerprint());
    }

    @Test void failureRedactsSourceValuesAndRetryCreatesNewSnapshotAttempt() {
        when(workspaces.run("workspace-1")).thenThrow(ApiException.bad("Sensitive source value john@example.invalid"));
        var first = create(); queued.remove(0).run();
        var failed = as(() -> service.get(first.id()));
        assertEquals("FAILED", failed.status()); assertEquals("EXTRACTION_FAILED", failed.failureCode()); assertFalse(failed.message().contains("john"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk", Integer.class));
        doReturn(result(1)).when(workspaces).run("workspace-1");
        var retry = as(() -> service.retry(first.id()));
        assertNotEquals(first.id(), retry.id()); assertEquals(first.id(), retry.previousExecutionId()); assertEquals(2, retry.attempt());
        queued.remove(0).run();
        assertEquals("READY", as(() -> service.get(retry.id())).status());
        as(() -> { assertThrows(ApiException.class, () -> service.retry(first.id())); return null; });
        assertEquals("FAILED", as(() -> service.get(first.id())).status());
    }

    @Test void cancelledQueueNeverReadsSourceAndCannotBeSilentlyRetried() {
        var first = create();
        assertEquals("CANCELLED", as(() -> service.cancel(first.id())).status());
        queued.remove(0).run();
        verifyNoInteractions(workspaces);
        as(() -> { assertThrows(ApiException.class, () -> service.retry(first.id())); assertThrows(ApiException.class, () -> service.loadSnapshot(first.id())); return null; });
        assertEquals("QUEUED", create().status());
    }

    TemenosExecutionService.Summary interruptedStaging() {
        jdbc = new JdbcTemplate(jdbc.getDataSource()) {
            boolean inject = true;
            @Override public int update(String sql, Object... args) {
                if (inject && sql.startsWith("INSERT INTO temenos_execution_chunk") && Integer.valueOf(1).equals(args[1])) {
                    inject = false;
                    throw new IllegalStateException("Simulated output storage outage");
                }
                return super.update(sql, args);
            }
        };
        service = runtime();
        var run = create(); queued.remove(0).run();
        var failed = as(() -> service.get(run.id()));
        assertEquals("FAILED", failed.status()); assertEquals("STAGING_INTERRUPTED", failed.failureCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk", Integer.class));
        assertFalse(jdbc.queryForObject("SELECT staging_cipher FROM temenos_execution WHERE id=?", String.class, run.id()).contains("fictional-masked"));
        return failed;
    }

    @Test void frozenStagingRecoverySurvivesRestartWithoutReadingChangedSource() {
        var failed = interruptedStaging();
        service = runtime();
        source.setVersion(2L); source.setJdbcUrl("jdbc:oracle:thin:@changed.invalid:1521/new");
        when(workspaces.run("workspace-1")).thenThrow(new AssertionError("Recovery must not read the source"));
        var recovery = as(() -> service.recoverStaging(failed.id()));
        assertEquals(failed.id(), recovery.previousExecutionId()); assertEquals(2, recovery.attempt());
        assertNotEquals(failed.id(), recovery.id());
        queued.remove(0).run();
        var snapshot = as(() -> service.loadSnapshot(recovery.id()));
        assertEquals(result(205), snapshot.result());
        assertNotEquals(TemenosExecutionService.sourceFingerprint(source), snapshot.sourceFingerprint());
        verify(workspaces, times(1)).run("workspace-1");
        assertNull(jdbc.queryForObject("SELECT staging_cipher FROM temenos_execution WHERE id=?", String.class, recovery.id()));
        as(() -> { assertThrows(ApiException.class, () -> service.recoverStaging(failed.id())); assertThrows(ApiException.class, () -> service.retry(failed.id())); return null; });
    }

    @Test void recoveryRequiresOwnerAccessAndValidEncryptionBeforeQueueing() {
        var failed = interruptedStaging();
        var other = new AccessPrincipal(2L, "other", "Other", Set.of(), Set.of("admin.all"));
        AccessContext.callAs(other, null, () -> { assertThrows(ApiException.class, () -> service.recoverStaging(failed.id())); return null; });
        when(sources.getSourceCapable(12L)).thenThrow(ApiException.forbidden("Revoked"));
        as(() -> { assertThrows(ApiException.class, () -> service.recoverStaging(failed.id())); return null; });
        doReturn(source).when(sources).getSourceCapable(12L);
        jdbc.update("UPDATE temenos_execution SET staging_cipher='tampered' WHERE id=?", failed.id());
        as(() -> { assertThrows(ApiException.class, () -> service.recoverStaging(failed.id())); return null; });
        assertTrue(queued.isEmpty());
        verify(workspaces, times(1)).run("workspace-1");
    }

    @Test void expiredStagingLeaseRetainsFrozenOutputButNeverAutomaticallyRestarts() {
        var failed = interruptedStaging();
        jdbc.update("UPDATE temenos_execution SET status='STAGING',failure_code=NULL WHERE id=?", failed.id());
        service = runtime(); service.recoverOnStartup();
        assertEquals("STAGING_INTERRUPTED", as(() -> service.get(failed.id())).failureCode());
        assertTrue(queued.isEmpty());
        as(() -> service.recoverStaging(failed.id())); queued.remove(0).run();
        verify(workspaces, times(1)).run("workspace-1");
    }

    @Test void cancellationOfRecoveredQueueErasesItsCheckpointAndDoesNotReadSource() {
        var failed = interruptedStaging();
        var recovered = as(() -> service.recoverStaging(failed.id()));
        as(() -> service.cancel(recovered.id())); queued.remove(0).run();
        assertNull(jdbc.queryForObject("SELECT staging_cipher FROM temenos_execution WHERE id=?", String.class, recovered.id()));
        as(() -> { assertThrows(ApiException.class, () -> service.recoverStaging(recovered.id())); return null; });
        verify(workspaces, times(1)).run("workspace-1");
    }

    @Test void cannotRecoverExtractionFailureOrReadyOrUncertainDeliveryAsStaging() {
        var done = ready();
        as(() -> { assertThrows(ApiException.class, () -> service.recoverStaging(done.id())); service.claimDelivery(done.id()); service.completeDelivery(done.id(), "UNCERTAIN"); assertThrows(ApiException.class, () -> service.recoverStaging(done.id())); return null; });
        when(workspaces.run("workspace-1")).thenThrow(ApiException.bad("Failed before checkpoint"));
        var failed = create(); queued.remove(0).run();
        as(() -> { assertThrows(ApiException.class, () -> service.recoverStaging(failed.id())); return null; });
    }

    @Test void administratorCannotReadAnotherOwnersEncryptedSnapshot() {
        var done = ready();
        var other = new AccessPrincipal(2L, "other", "Other", Set.of(), Set.of("admin.all"));
        AccessContext.callAs(other, null, () -> {
            assertTrue(service.list(null).isEmpty()); assertThrows(ApiException.class, () -> service.get(done.id())); assertThrows(ApiException.class, () -> service.loadSnapshot(done.id())); return null;
        });
    }

    @Test void sourceRevocationBlocksHistoryDownloadAndDelivery() {
        var done = ready();
        when(sources.getSourceCapable(12L)).thenThrow(ApiException.forbidden("Revoked"));
        as(() -> { assertTrue(service.list(null).isEmpty()); assertThrows(ApiException.class, () -> service.loadSnapshot(done.id())); assertThrows(ApiException.class, () -> service.claimDelivery(done.id())); return null; });
    }

    @Test void interruptedWorkerIsFailedOnlyAfterLeaseExpiresAndIsNotReplayed() {
        var first = create();
        var newInstance = runtime(); newInstance.recoverOnStartup();
        assertEquals("QUEUED", as(() -> newInstance.get(first.id())).status());
        jdbc.update("UPDATE temenos_execution_slot SET lease_until=?", Timestamp.from(Instant.now().minusSeconds(1)));
        newInstance.recoverOnStartup();
        assertEquals("FAILED", as(() -> newInstance.get(first.id())).status()); assertEquals("INTERRUPTED", as(() -> newInstance.get(first.id())).failureCode());
        queued.remove(0).run(); verifyNoInteractions(workspaces);
    }

    @Test void applicationShutdownMarksIncompleteExtractionWithoutSourceReplay() {
        var first = create(); service.shutdown();
        assertEquals("FAILED", as(() -> service.get(first.id())).status());
        queued.remove(0).run(); verifyNoInteractions(workspaces);
    }

    @Test void tamperedCiphertextAndWrongMasterSecretFailClosed() {
        var done = ready();
        props.setCapsuleSecret("different-private-test-capsule-secret-1234567890");
        var wrongKey = runtime();
        as(() -> { assertThrows(ApiException.class, () -> wrongKey.loadSnapshot(done.id())); return null; });
        jdbc.update("UPDATE temenos_execution_chunk SET cipher_text='invalid' WHERE execution_id=? AND chunk_index=1", done.id());
        as(() -> { assertThrows(ApiException.class, () -> service.loadSnapshot(done.id())); assertThrows(ApiException.class, () -> service.records(done.id(), 99, 3)); return null; });
    }

    @Test void missingChunksNeverReturnPartialDownloads() {
        var done = ready();
        jdbc.update("DELETE FROM temenos_execution_chunk WHERE execution_id=? AND chunk_index=2", done.id());
        as(() -> { assertThrows(ApiException.class, () -> service.loadSnapshot(done.id())); return null; });
    }

    @Test void committedDeliveryCannotBeClaimedOrExtractedAgainThroughRetry() {
        var done = ready();
        as(() -> {
            service.claimDelivery(done.id()); assertEquals("LOADING", service.get(done.id()).deliveryState());
            assertThrows(ApiException.class, () -> service.claimDelivery(done.id()));
            service.completeDelivery(done.id(), "COMMITTED");
            service.completeDelivery(done.id(), "COMMITTED"); // Ledger recovery may safely reaffirm evidence.
            assertThrows(ApiException.class, () -> service.completeDelivery(done.id(), "ROLLED_BACK"));
            assertThrows(ApiException.class, () -> service.completeDelivery(done.id(), "UNCERTAIN"));
            assertThrows(ApiException.class, () -> service.claimDelivery(done.id())); assertThrows(ApiException.class, () -> service.retry(done.id())); return null;
        });
        verify(workspaces, times(1)).run("workspace-1");
    }

    @Test void uncertainDeliveryRequiresVerifiedRecoveryBeforeReclaim() {
        var done = ready();
        as(() -> { service.claimDelivery(done.id()); service.completeDelivery(done.id(), "UNCERTAIN"); assertThrows(ApiException.class, () -> service.claimDelivery(done.id()));
            service.completeDelivery(done.id(), "ROLLED_BACK"); service.claimDelivery(done.id()); service.completeDelivery(done.id(), "COMMITTED"); return null; });
        assertEquals("COMMITTED", as(() -> service.get(done.id())).deliveryState());
    }

    @Test void staleDeliveryLeaseBecomesUncertainWithoutAutomaticReplay() {
        var done = ready(); as(() -> { service.claimDelivery(done.id()); return null; });
        jdbc.update("UPDATE temenos_execution SET delivery_lease_until=? WHERE id=?", Timestamp.from(Instant.now().minusSeconds(1)), done.id());
        runtime().recoverOnStartup();
        assertEquals("UNCERTAIN", as(() -> service.get(done.id())).deliveryState());
        as(() -> { assertThrows(ApiException.class, () -> service.claimDelivery(done.id())); return null; });
    }

    @Test void claimBindsDestinationEvenIfAuditFailsImmediatelyAfterDurableClaim() {
        var done = ready();
        insertPlan("plan-1", done.id(), 1L);
        doThrow(new IllegalStateException("Audit temporarily unavailable")).when(audit).log(eq("operator"), eq("TEMENOS_DELIVERY_CLAIMED"), anyString());
        as(() -> { assertThrows(IllegalStateException.class, () -> service.claimDelivery(done.id(), "plan-1")); return null; });
        assertEquals("LOADING", as(() -> service.get(done.id())).deliveryState());
        assertEquals("plan-1", jdbc.queryForObject("SELECT delivery_plan_id FROM temenos_execution WHERE id=?", String.class, done.id()));
        service.shutdown();
        assertEquals("UNCERTAIN", as(() -> service.get(done.id())).deliveryState());
        assertEquals("plan-1", jdbc.queryForObject("SELECT delivery_plan_id FROM temenos_execution WHERE id=?", String.class, done.id()));
        as(() -> { service.completeDelivery(done.id(), "ROLLED_BACK"); return null; });
    }

    @Test void claimRejectsAPlanOwnedByAnotherUserOrBoundToAnotherSnapshot() {
        var done = ready(); var different = ready();
        insertPlan("other-owner", done.id(), 2L);
        insertPlan("other-execution", different.id(), 1L);
        as(() -> {
            assertThrows(ApiException.class, () -> service.claimDelivery(done.id(), "other-owner"));
            assertThrows(ApiException.class, () -> service.claimDelivery(done.id(), "other-execution"));
            assertThrows(ApiException.class, () -> service.claimDelivery(done.id(), "missing"));
            assertEquals("NONE", service.get(done.id()).deliveryState()); return null;
        });
        assertNull(jdbc.queryForObject("SELECT delivery_plan_id FROM temenos_execution WHERE id=?", String.class, done.id()));
    }

    private void insertPlan(String id, String execution, long owner) {
        var now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO temenos_clone_delivery(id,owner_user_id,execution_id,target_source_id,target_config_hash,source_config_hash,mappings_json,metadata_fingerprint,checks_json,status,message,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", id, owner, execution, 99L, "target-test-hash", "source-test-hash", "[]", "metadata-test-hash", "[]", "READY", "Test plan", now, now);
    }

    @Test void cloneReservationPinsExpiredSnapshotsUntilExplicitRelease() {
        var done=ready();var now=Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO temenos_clone_environment(id,owner_user_id,delivery_plan_id,name,current_execution_id,status,created_at,updated_at) VALUES('clone',1,'plan','Held clone',?,'RESERVED',?,?)",done.id(),now,now);
        jdbc.update("INSERT INTO temenos_snapshot_hold(clone_id,execution_id) VALUES('clone',?)",done.id());
        jdbc.update("UPDATE temenos_execution SET expires_at=? WHERE id=?",Timestamp.from(Instant.now().minusSeconds(60)),done.id());
        service.maintain();
        assertEquals(205,as(()->service.loadSnapshot(done.id())).result().records().size());
        assertEquals(1,as(()->service.list("workspace-1")).size());
        jdbc.update("DELETE FROM temenos_snapshot_hold WHERE clone_id='clone'");
        service.maintain();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk",Integer.class));
        as(()->{assertThrows(ApiException.class,()->service.loadSnapshot(done.id()));return null;});
    }

    @Test void retentionDeletesExpiredSnapshotsButPreservesUncertainRecoveryEvidence() {
        var first = ready(); var unresolved = ready();
        as(() -> { service.claimDelivery(unresolved.id()); service.completeDelivery(unresolved.id(), "UNCERTAIN"); return null; });
        jdbc.update("UPDATE temenos_execution SET expires_at=?", Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
        service.maintain();
        as(() -> { assertThrows(ApiException.class, () -> service.get(first.id())); assertEquals(205, service.loadSnapshot(unresolved.id()).result().records().size()); return null; });
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk", Integer.class));
        as(() -> { service.completeDelivery(unresolved.id(), "COMMITTED"); return null; });
        service.maintain();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_chunk", Integer.class));
    }
}
