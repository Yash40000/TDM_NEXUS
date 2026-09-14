package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.virtualization.VirtualDatabaseEntity;
import io.forgetdm.virtualization.VirtualSnapshotEntity;
import io.forgetdm.virtualization.VirtualizationService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessEntitySnapshotServiceTest {
    @Test
    void sourceSnapshotsRefreshAfterEveryMemberIsPreflightedAndSafetyCaptured() {
        Fixture f = new Fixture(2);
        when(f.virtualization.refresh(301L, 401L)).thenAnswer(inv -> {
            assertEquals("APPLYING", f.journalStatus());
            assertEquals("APPLYING", f.actionStatus(0));
            assertEquals(501L, f.safetyId(301));
            assertEquals(502L, f.safetyId(302));
            return f.vdbs.get(301L);
        });

        Map<String, Object> result = f.service.rollback(77L, f.request(false));

        assertEquals("COMPLETED", result.get("status"));
        assertEquals(2, result.get("executed"));
        assertEquals("COMPLETED", f.journalStatus());
        assertEquals("REFRESH", f.action(0).get("restoreType"));
        assertTrue(String.valueOf(result.get("validation")).contains("INDEPENDENT_DATA"));
        InOrder order = inOrder(f.virtualization);
        order.verify(f.virtualization).getVdb(302L);
        order.verify(f.virtualization).snapshotVdb(eq(301L), anyString(), eq(false));
        order.verify(f.virtualization).snapshotVdb(eq(302L), anyString(), eq(false));
        order.verify(f.virtualization).refresh(301L, 401L);
        order.verify(f.virtualization).refresh(302L, 402L);
        verify(f.virtualization, never()).rewind(anyLong(), anyLong());
    }

    @Test
    void ownVdbBookmarkUsesRewindAndSourceBookmarkUsesRefresh() {
        Fixture f = new Fixture(1);
        VirtualSnapshotEntity bookmark = f.physical.get(401L);
        bookmark.setSnapshotType("BOOKMARK");
        bookmark.setSourceId(201L);
        bookmark.setVdbId(301L);
        bookmark.setTimeflowId(701L);
        f.members.get(0).setDataSourceId(201L);
        f.vdbs.get(301L).setTimeflowId(701L);
        var request = new BusinessEntitySnapshotService.RollbackRequest(false, Map.of(), Map.of(401L, 301L), null, "ROLLBACK 77");

        f.service.rollback(77L, request);

        verify(f.virtualization).rewind(301L, 401L);
        verify(f.virtualization, never()).refresh(anyLong(), anyLong());
        assertEquals("REWIND", f.action(0).get("restoreType"));
    }

    @Test
    void dryRunIsReadOnlyAndShowsTypedOperations() {
        Fixture f = new Fixture(2);

        Map<String, Object> result = f.service.rollback(77L, f.request(true));

        assertEquals(true, result.get("restorable"));
        assertEquals("WHOLE_CAPTURED_SCHEMA", result.get("restoreScope"));
        assertTrue(String.valueOf(result.get("actions")).contains("REFRESH"));
        f.verifyNoMutations();
    }

    @Test
    void evidenceOnlyBookmarkIsNeverASuccessfulNoOp() {
        Fixture f = new Fixture(1);
        f.snapshot.setCaptureMode("EVIDENCE_ONLY");
        f.members.get(0).setVirtualSnapshotId(null);

        Map<String, Object> result = f.service.rollback(77L, f.request(true));
        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        assertEquals(false, result.get("restorable"));
        assertTrue(failure.getMessage().contains("not restorable"));
        f.verifyNoMutations();
    }

    @Test
    void oneMissingRequiredCaptureBlocksEveryTargetBeforeSafetyCapture() {
        Fixture f = new Fixture(2);
        f.members.get(1).setVirtualSnapshotId(null);

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        f.verifyNoMutations();
    }

    @Test
    void missingRequiredMemberEvidenceBlocksEveryTarget() {
        Fixture f = new Fixture(1);
        f.snapshot.setTotalMembers(2);

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        f.verifyNoMutations();
    }

    @Test
    void zeroMembersCannotExecuteAsRestore() {
        Fixture f = new Fixture(0);

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        f.verifyNoMutations();
    }

    @Test
    void missingSecondTargetBlocksFirstBeforeSafetyCapture() {
        Fixture f = new Fixture(2);
        var request = new BusinessEntitySnapshotService.RollbackRequest(false, Map.of(101L, 301L), Map.of(), null, "ROLLBACK 77");

        assertThrows(ApiException.class, () -> f.service.rollback(77L, request));

        f.verifyNoMutations();
    }

    @Test
    void wrongSecondSourceLineageBlocksFirstBeforeSafetyCapture() {
        Fixture f = new Fixture(2);
        f.physical.get(602L).setSourceId(101L);

        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        assertTrue(failure.getMessage().contains("original source and schema"));
        f.verifyNoMutations();
    }

    @Test
    void wrongSchemaOrProviderIsNotRestorable() {
        Fixture schema = new Fixture(1);
        schema.physical.get(401L).setSchemaName("other_schema");
        assertThrows(ApiException.class, () -> schema.service.rollback(77L, schema.request(false)));
        schema.verifyNoMutations();

        Fixture provider = new Fixture(1);
        provider.vdbs.get(301L).setProvider("CONTAINER");
        assertThrows(ApiException.class, () -> provider.service.rollback(77L, provider.request(false)));
        provider.verifyNoMutations();
    }

    @Test
    void legacySnapshotWithoutProviderArtifactIsNotRestorable() {
        Fixture f = new Fixture(1);
        f.physical.get(401L).setManifestHash(null);

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        f.verifyNoMutations();
    }

    @Test
    void foreignVdbHistoryCannotBeRewoundIntoAnotherTarget() {
        Fixture f = new Fixture(1);
        f.physical.get(401L).setSnapshotType("VDB_SNAPSHOT");
        f.physical.get(401L).setVdbId(999L);

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        f.verifyNoMutations();
    }

    @Test
    void conflictingSnapshotsCannotOverwriteTheSameTarget() {
        Fixture f = new Fixture(2);
        var request = new BusinessEntitySnapshotService.RollbackRequest(false, Map.of(101L, 301L, 102L, 301L), Map.of(), null, "ROLLBACK 77");

        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, request));

        assertTrue(failure.getMessage().contains("multiple different snapshots"));
        f.verifyNoMutations();
    }

    @Test
    void sourceOnlyTargetAndForeignSnapshotRemainForbidden() {
        Fixture role = new Fixture(1);
        role.dataSources.get(201L).setRole("SOURCE");
        assertThrows(ApiException.class, () -> role.service.rollback(77L, role.request(false)));
        role.verifyNoMutations();

        Fixture visibility = new Fixture(1);
        when(visibility.virtualization.getSnapshot(401L)).thenThrow(ApiException.forbidden("Not visible"));
        ApiException failure = assertThrows(ApiException.class, () -> visibility.service.rollback(77L, visibility.request(false)));
        assertEquals(403, failure.getStatus().value());
        visibility.verifyNoMutations();
    }

    @Test
    void failingPartiallyMutatedMemberIsCompensatedBeforeEarlierMembers() {
        Fixture f = new Fixture(2);
        when(f.virtualization.refresh(302L, 402L)).thenAnswer(inv -> {
            assertEquals("APPLYING", f.actionStatus(1));
            throw new IllegalStateException("driver-password-secret after first DROP");
        });

        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        InOrder order = inOrder(f.virtualization);
        order.verify(f.virtualization).refresh(301L, 401L);
        order.verify(f.virtualization).refresh(302L, 402L);
        order.verify(f.virtualization).rewind(302L, 502L);
        order.verify(f.virtualization).rewind(301L, 501L);
        assertEquals("COMPENSATED", f.journalStatus());
        assertEquals("COMPENSATED", f.actionStatus(0));
        assertEquals("COMPENSATED", f.actionStatus(1));
        assertTrue(failure.getMessage().contains("including the failing member"));
        assertFalse(failure.getMessage().contains("driver-password-secret"));
        assertFalse(f.snapshot.getRollbackPlanJson().contains("driver-password-secret"));
    }

    @Test
    void evenFirstFailedMemberGetsSafetyCompensation() {
        Fixture f = new Fixture(1);
        when(f.virtualization.refresh(301L, 401L)).thenThrow(new IllegalStateException("partial load"));

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        verify(f.virtualization).rewind(301L, 501L);
        assertEquals("COMPENSATED", f.journalStatus());
    }

    @Test
    void compensationFailureIsRecoveryRequiredAndBlocksAutomaticRetry() {
        Fixture f = new Fixture(2);
        when(f.virtualization.refresh(302L, 402L)).thenThrow(new IllegalStateException("partial load"));
        when(f.virtualization.rewind(302L, 502L)).thenThrow(new IllegalStateException("failed compensation"));

        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        assertTrue(failure.getMessage().contains("RECOVERY_REQUIRED"));
        assertEquals("RECOVERY_REQUIRED", f.journalStatus());
        assertEquals("RECOVERY_REQUIRED", f.actionStatus(1));
        assertEquals(502L, f.safetyId(302));
        verify(f.virtualization).rewind(301L, 501L);
        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));
        verify(f.virtualization, times(1)).refresh(301L, 401L);
        verify(f.virtualization, times(1)).snapshotVdb(eq(301L), anyString(), eq(false));
    }

    @Test
    void failedIntentPersistencePreventsProviderCall() {
        Fixture f = new Fixture(1);
        when(f.snapshots.saveAndFlush(any())).thenAnswer(inv -> {
            if ("APPLYING".equals(f.journalStatus())) throw new IllegalStateException("config unavailable");
            return inv.getArgument(0);
        });

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        verify(f.virtualization, never()).refresh(anyLong(), anyLong());
        verify(f.virtualization, never()).rewind(anyLong(), anyLong());
        assertEquals("NOT_STARTED", f.journalStatus());
        assertEquals("NOT_STARTED", f.actionStatus(0));
    }

    @Test
    void providerSuccessThenJournalFailureStillCompensatesAttemptedMember() {
        Fixture f = new Fixture(1);
        when(f.snapshots.saveAndFlush(any())).thenAnswer(inv -> {
            if ("APPLYING".equals(f.journalStatus()) && "COMPLETED".equals(f.actionStatus(0))) {
                throw new IllegalStateException("save after provider failed");
            }
            return inv.getArgument(0);
        });

        assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        verify(f.virtualization).refresh(301L, 401L);
        verify(f.virtualization).rewind(301L, 501L);
        assertEquals("COMPENSATED", f.journalStatus());
    }

    @Test
    void safetyFailureLeavesAllMembersUnrestoredAndRetainsEarlierSafetyReference() {
        Fixture f = new Fixture(2);
        when(f.virtualization.snapshotVdb(eq(302L), anyString(), eq(false))).thenThrow(new IllegalStateException("capture failed"));

        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        assertTrue(failure.getMessage().contains("no member restore was started"));
        assertEquals("PREPARATION_FAILED", f.journalStatus());
        assertEquals(501L, f.safetyId(301));
        verify(f.virtualization, never()).refresh(anyLong(), anyLong());
        verify(f.virtualization, never()).rewind(anyLong(), anyLong());
    }

    @Test
    void unfinishedDurableAttemptRequiresReconciliationBeforeRetry() {
        Fixture f = new Fixture(1);
        f.snapshot.setRollbackPlanJson("{\"lastAttempt\":{\"status\":\"APPLYING\",\"safetySnapshots\":{\"301\":501}}}");

        ApiException failure = assertThrows(ApiException.class, () -> f.service.rollback(77L, f.request(false)));

        assertTrue(failure.getMessage().contains("operator reconciliation"));
        f.verifyNoMutations();
    }

    @Test
    void subsequentCompletedRunPreservesEarlierSafetyJournal() {
        Fixture f = new Fixture(1);
        f.service.rollback(77L, f.request(false));
        String firstAttemptId = String.valueOf(f.journal().get("attemptId"));

        f.service.rollback(77L, f.request(false));

        assertNotEquals(firstAttemptId, f.journal().get("attemptId"));
        assertTrue(f.snapshot.getRollbackPlanJson().contains("previousAttempts"));
        assertTrue(f.snapshot.getRollbackPlanJson().contains(firstAttemptId));
    }

    private static final class Fixture {
        final BusinessEntitySnapshotRepository snapshots = mock(BusinessEntitySnapshotRepository.class);
        final BusinessEntitySnapshotMemberRepository memberRepo = mock(BusinessEntitySnapshotMemberRepository.class);
        final VirtualizationService virtualization = mock(VirtualizationService.class);
        final BusinessEntitySnapshotEntity snapshot = new BusinessEntitySnapshotEntity();
        final List<BusinessEntitySnapshotMemberEntity> members = new ArrayList<>();
        final Map<Long, DataSourceEntity> dataSources = new LinkedHashMap<>();
        final Map<Long, VirtualSnapshotEntity> physical = new LinkedHashMap<>();
        final Map<Long, VirtualDatabaseEntity> vdbs = new LinkedHashMap<>();
        final BusinessEntitySnapshotService service;

        Fixture(int count) {
            BusinessEntityService entities = mock(BusinessEntityService.class);
            DataSourceService sources = mock(DataSourceService.class);
            BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
            entity.setId(1L);
            when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(entity, List.of(), null, Map.of()));
            snapshot.setId(77L);
            snapshot.setEntityId(1L);
            snapshot.setTotalMembers(count);
            snapshot.setCaptureMode("PHYSICAL_SNAPSHOT");
            snapshot.setStatus("AVAILABLE");
            snapshot.setRollbackPlanJson("{\"requiresExplicitConfirm\":true}");
            when(snapshots.findById(77L)).thenReturn(Optional.of(snapshot));
            when(snapshots.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
            when(memberRepo.findBySnapshotIdOrderByIdAsc(77L)).thenReturn(members);
            when(sources.get(anyLong())).thenAnswer(inv -> dataSources.get(inv.getArgument(0)));
            when(virtualization.getSnapshot(anyLong())).thenAnswer(inv -> physical.get(inv.getArgument(0)));
            when(virtualization.getVdb(anyLong())).thenAnswer(inv -> vdbs.get(inv.getArgument(0)));
            for (long i = 1; i <= count; i++) {
                DataSourceEntity source = connection(100 + i, "SOURCE");
                DataSourceEntity target = connection(200 + i, "BOTH");
                dataSources.put(source.getId(), source);
                dataSources.put(target.getId(), target);
                VirtualSnapshotEntity capture = physical(400 + i, 100 + i);
                physical.put(capture.getId(), capture);
                physical.put(600 + i, physical(600 + i, 100 + i));
                VirtualDatabaseEntity vdb = new VirtualDatabaseEntity();
                vdb.setId(300 + i);
                vdb.setSourceSnapshotId(600 + i);
                vdb.setDataSourceId(200 + i);
                vdb.setSchemaName("bank");
                vdbs.put(vdb.getId(), vdb);
                BusinessEntitySnapshotMemberEntity member = new BusinessEntitySnapshotMemberEntity();
                member.setId(i);
                member.setSnapshotId(77L);
                member.setDataSourceId(100 + i);
                member.setSchemaName("bank");
                member.setTableName("table_" + i);
                member.setVirtualSnapshotId(400 + i);
                members.add(member);
                VirtualSnapshotEntity safety = physical(500 + i, 200 + i);
                safety.setSnapshotType("VDB_SNAPSHOT");
                safety.setVdbId(300 + i);
                when(virtualization.snapshotVdb(eq(300 + i), anyString(), eq(false))).thenReturn(safety);
            }
            service = new BusinessEntitySnapshotService(entities, snapshots, memberRepo, sources,
                    mock(ConnectionFactory.class), virtualization, mock(AuditService.class));
        }

        BusinessEntitySnapshotService.RollbackRequest request(boolean dryRun) {
            Map<Long, Long> targets = new LinkedHashMap<>();
            for (BusinessEntitySnapshotMemberEntity member : members) targets.put(member.getDataSourceId(), member.getDataSourceId() + 200);
            return new BusinessEntitySnapshotService.RollbackRequest(dryRun, targets, Map.of(), "test", "ROLLBACK 77");
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> journal() {
            try {
                return (Map<String, Object>) new ObjectMapper().readValue(snapshot.getRollbackPlanJson(), Map.class).get("lastAttempt");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }

        String journalStatus() { return String.valueOf(journal().get("status")); }

        @SuppressWarnings("unchecked")
        Map<String, Object> action(int index) { return ((List<Map<String, Object>>) journal().get("actions")).get(index); }

        String actionStatus(int index) { return String.valueOf(action(index).get("status")); }

        long safetyId(long vdbId) { return ((Number) ((Map<?, ?>) journal().get("safetySnapshots")).get(String.valueOf(vdbId))).longValue(); }

        void verifyNoMutations() {
            verify(snapshots, never()).saveAndFlush(any());
            verify(virtualization, never()).snapshotVdb(anyLong(), anyString(), anyBoolean());
            verify(virtualization, never()).refresh(anyLong(), anyLong());
            verify(virtualization, never()).rewind(anyLong(), anyLong());
        }

        private static DataSourceEntity connection(long id, String role) {
            DataSourceEntity source = new DataSourceEntity();
            source.setId(id);
            source.setName("connection-" + id);
            source.setRole(role);
            return source;
        }

        private static VirtualSnapshotEntity physical(long id, long sourceId) {
            VirtualSnapshotEntity snapshot = new VirtualSnapshotEntity();
            snapshot.setId(id);
            snapshot.setSourceId(sourceId);
            snapshot.setSchemaName("bank");
            snapshot.setSnapshotType("DSOURCE");
            snapshot.setManifestHash("test-manifest-" + id);
            snapshot.setTableCount(1);
            return snapshot;
        }
    }
}
