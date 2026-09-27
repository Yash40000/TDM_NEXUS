package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.cdc.CdcIncrementalApplier;
import io.forgetdm.cdc.CdcService;
import io.forgetdm.cdc.CdcTimeFlowService;
import io.forgetdm.cdc.CdcTimeFlowSecurityFixtures;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VirtualizationSecurityTest {
    private static final AccessPrincipal ALICE = new AccessPrincipal(1L, "alice", "Alice", Set.of("ARCHITECT"), Set.of("virtualization.read", "virtualization.manage"));
    private static final AccessPrincipal BOB = new AccessPrincipal(2L, "bob", "Bob", Set.of("READER"), Set.of("virtualization.read"));
    private static final AccessPrincipal ADMIN = new AccessPrincipal(9L, "admin", "Admin", Set.of("ADMIN"), Set.of("admin.all"));

    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:postgresql://example/db?user=app&password=url-secret",
            "jdbc:oracle:thin:app/url-secret@host:1521/service",
            "jdbc:sqlserver://host;databaseName=db;password={url-secret}",
            "jdbc:h2:mem:test;USER=app;PASSWORD=url-secret"
    })
    void serializationNeverExposesStoredPasswordOrRawJdbcConnection(String jdbcUrl) throws Exception {
        VirtualDatabaseEntity vdb = new VirtualDatabaseEntity();
        vdb.setId(100L);
        vdb.setName("Visible virtual database");
        vdb.setDataSourceId(11L);
        vdb.setJdbcUrl(jdbcUrl);
        vdb.setPassword("stored-secret");
        var json = new ObjectMapper().findAndRegisterModules().valueToTree(vdb);
        assertFalse(json.has("password"));
        assertFalse(json.has("jdbcUrl"));
        assertFalse(json.toString().contains("url-secret"));
        assertFalse(json.toString().contains("stored-secret"));
        assertEquals(jdbcUrl, vdb.getJdbcUrl(), "Internal connection consumers retain the original URL");
        assertEquals("stored-secret", vdb.getPassword());
        assertEquals(11L, json.path("dataSourceId").asLong());
    }

    @Test
    void inventoryAndDetailsRequireBothTargetAndSourceLineageVisibility() {
        Fixture f = new Fixture();
        assertEquals(List.of(10L), as(ALICE, () -> f.service.listSnapshots().stream().map(VirtualSnapshotEntity::getId).toList()));
        assertEquals(List.of(100L), as(ALICE, () -> f.service.listVdbs().stream().map(VirtualDatabaseEntity::getId).toList()));
        assertEquals(List.of(1000L, 1001L), as(ALICE, () -> f.service.listTimeflows().stream().map(TimeFlowEntity::getId).toList()));
        assertEquals(1, as(BOB, () -> f.service.listSnapshots().size()));
        assertEquals(f.aliceVdb, as(ALICE, () -> f.service.getVdb(100L)));
        assertEquals(404, assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.getSnapshot(20L))).getStatus().value());
        // VDB 200 uses a SHARED target but contains Bob's PRIVATE source; target access alone is insufficient.
        assertEquals(404, assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.getVdb(200L))).getStatus().value());
        assertEquals(404, assertThrows(ApiException.class, () -> as(BOB, () -> f.service.getVdb(100L))).getStatus().value());
    }

    @Test
    void unresolvableOrCyclicLineageFailsClosedForUsersButRemainsAdminRepairable() {
        Fixture f = new Fixture();
        VirtualSnapshotEntity cyclic = snapshot(30L, 1L);
        cyclic.setVdbId(300L);
        VirtualDatabaseEntity vdb = vdb(300L, 11L, 30L);
        f.snapshotRows.put(30L, cyclic);
        f.vdbRows.put(300L, vdb);
        f.snapshotRows.put(40L, snapshot(40L, null));
        assertEquals(1, as(ALICE, () -> f.service.listSnapshots().size()));
        assertEquals(404, assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.getVdb(300L))).getStatus().value());
        assertEquals(4, as(ADMIN, () -> f.service.listSnapshots().size()));
        assertEquals(4, f.service.listSnapshots().size(), "Existing trusted system context stays available");
    }

    @Test
    void foreignObjectsAreRejectedBeforeQueueingOrMutatingProviders() {
        Fixture f = new Fixture();
        assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.startProvision(20L, "foreign", null, null, null)));
        assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.startRefresh(100L, 20L)));
        assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.startRewind(200L, 10L)));
        assertThrows(ApiException.class, () -> as(ALICE, () -> { f.service.deleteVdb(200L); return null; }));
        assertThrows(ApiException.class, () -> as(ALICE, () -> { f.service.deleteSnapshot(20L); return null; }));
        verify(f.ops, never()).run(anyString(), anyString(), any());
        verifyNoInteractions(f.container, f.zfs, f.engine, f.connections);
        verify(f.vdbs, never()).delete(any());
        verify(f.snapshots, never()).delete(any());
    }

    @Test
    void asyncWorkCarriesAuthorizedCallerAndRestoresTheWorkersPreviousContext() {
        Fixture f = new Fixture();
        when(f.container.snapshotDataSource(any(), any(), any())).thenAnswer(invocation -> {
            assertEquals(ALICE, AccessContext.current().orElseThrow());
            assertTrue(AccessContext.currentToken().isEmpty(), "No raw session token is retained in the worker");
            return f.snapshotRows.get(10L);
        });
        String id = String.valueOf(as(ALICE, () -> f.service.startSnapshot(1L, "core", "Alice capture", null, "CONTAINER")).get("opId"));
        as(BOB, () -> {
            assertEquals(Map.of("snapshotId", 10L), f.work.get(id).get());
            assertEquals(BOB, AccessContext.current().orElseThrow());
            return null;
        });
        assertTrue(AccessContext.current().isEmpty());
        assertEquals(id, as(ALICE, () -> f.service.operation(id).get("id")));
        assertEquals(List.of(), as(BOB, f.service::operations));
        assertThrows(ApiException.class, () -> as(BOB, () -> f.service.operation(id)));
        assertThrows(ApiException.class, () -> as(BOB, () -> f.service.cancelOperation(id)));
        verify(f.ops, never()).cancel(id);
        as(ALICE, () -> f.service.cancelOperation(id));
        verify(f.ops).cancel(id);
    }

    @Test
    void queuedWorkAndOperationViewsRecheckCurrentDatasourceOwnership() {
        Fixture f = new Fixture();
        String id = String.valueOf(as(ALICE, () -> f.service.startSnapshot(1L, "core", "capture", null, "CONTAINER")).get("opId"));
        f.sourceRows.get(1L).setOwnerUserId(BOB.userId());
        assertThrows(ApiException.class, () -> f.work.get(id).get());
        assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.operation(id)));
        verifyNoInteractions(f.container);
    }

    @Test
    void cdcTimeflowJobsUseTheSameAuthorizedOperationRegistry() {
        Fixture f = new Fixture();
        CdcService cdc = CdcTimeFlowSecurityFixtures.activeCapture(1L, 7L);
        VirtualSnapshotEntity anchor = f.snapshotRows.get(10L);
        anchor.setSnapshotType("CDC_ANCHOR");
        anchor.setCdcCaptureId(7L);
        CdcTimeFlowService timeflow = new CdcTimeFlowService(cdc, f.dataSources, f.connections, mock(CdcIncrementalApplier.class),
                f.snapshots, f.timeflows, f.engine, f.service, f.ops, f.audit);
        String capture = String.valueOf(as(ALICE, () -> timeflow.startAnchor(1L, "core", "CDC capture")).get("opId"));
        String provision = String.valueOf(as(ALICE, () -> timeflow.startProvision(1L, 10L, "CDC VDB", null, null, null)).get("opId"));
        assertEquals("CDC_ANCHOR", as(ALICE, () -> f.service.operation(capture).get("kind")));
        assertEquals("CDC_PIT_PROVISION", as(ALICE, () -> f.service.operation(provision).get("kind")));
        assertThrows(ApiException.class, () -> as(BOB, () -> f.service.operation(provision)));
        assertThrows(ApiException.class, () -> as(ALICE, () -> timeflow.startProvision(1L, 10L, "foreign target", 2L, null, null)));
        assertEquals(2, f.work.size());
        verifyNoInteractions(f.connections, f.container, f.zfs, f.engine);
    }

    @Test
    void operationAndProviderErrorsDoNotExposeConnectionStringsOrSecrets() throws Exception {
        Fixture f = new Fixture();
        String id = String.valueOf(as(ALICE, () -> f.service.startSnapshot(1L, "core", "capture", null, "CONTAINER")).get("opId"));
        f.views.put(id, Map.of("id", id, "error", "password=raw-secret jdbc:postgresql://host/db?password=url-secret",
                "password", "top-secret", "result", Map.of("jdbcUrl", "jdbc:oracle:thin:u/pass@host", "token", "token-secret"),
                "stages", List.of(Map.of("name", "connect jdbc:h2:mem:a;PASSWORD=stage-secret"))));
        String json = new ObjectMapper().writeValueAsString(as(ALICE, () -> f.service.operation(id)));
        assertFalse(json.contains("jdbc:"));
        assertFalse(json.contains("secret"));
        when(f.container.snapshotDataSource(any(), any(), any())).thenThrow(new IllegalStateException("raw-secret jdbc:postgresql://host/db"));
        ApiException failure = assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.snapshotDataSource(1L, "core", "capture", null, "CONTAINER")));
        assertFalse(failure.getMessage().contains("raw-secret"));
        assertFalse(failure.getMessage().contains("jdbc:"));
    }

    @Test
    void scopedPoolMetricsDoNotLeakGlobalPhysicalStorageOrForeignCounts() {
        Fixture f = new Fixture();
        f.snapshotRows.get(10L).setLogicalBytes(100L);
        f.snapshotRows.get(20L).setLogicalBytes(999L);
        Map<String, Object> metrics = as(ALICE, f.service::poolStats);
        assertEquals(100L, metrics.get("logicalBytes"));
        assertEquals(1, metrics.get("snapshots"));
        assertEquals("VISIBLE_OBJECTS", metrics.get("scope"));
        assertFalse(metrics.containsKey("poolPath"));
        assertFalse(metrics.containsKey("storedBytes"));
        verifyNoInteractions(f.pool);
    }

    @Test
    void typedTimestampFailureSurvivesWorkerAndAuthorizedViewWithoutRevealingValues() {
        Fixture f = new Fixture();
        String id = as(ALICE, () -> f.service.submitOperation("PROVISION", "Timestamp fixture", Set.of(1L), Set.of(), Set.of(),
                () -> { throw VirtualizationFailure.invalidTimestamp("customers", "created_at"); }));
        assertThrows(VirtualizationFailure.class, () -> f.work.get(id).get());
        f.views.put(id, Map.of("id", id, "error", "private-raw-value", "errorCode", VirtualizationFailure.INVALID_TIMESTAMP,
                "errorTable", "customers", "errorColumn", "created_at"));
        String message = String.valueOf(as(ALICE, () -> f.service.operation(id)).get("error"));
        assertTrue(message.contains("customers.created_at"));
        assertFalse(message.contains("private-raw-value"));
        assertThrows(ApiException.class, () -> as(BOB, () -> f.service.operation(id)));
    }

    @Test
    void timestampPreflightStopsProvisionBeforeAnyTargetConnectionOrRegistration() {
        Fixture f = new Fixture();
        var manifest = mock(SnapshotManifest.class);
        when(f.engine.loadManifest("manifest-10")).thenReturn(manifest);
        doThrow(VirtualizationFailure.invalidTimestamp("customers", "created_at")).when(f.engine).validateRestore(manifest);
        assertThrows(VirtualizationFailure.class, () -> as(ALICE, () -> f.service.provision(10L, "new-vdb", 11L, null, null)));
        verifyNoInteractions(f.connections);
        verify(f.vdbs, never()).save(any());
        verify(f.ops).stage("Validating snapshot content and timestamps");
    }

    @Test
    void failedProviderRestoreIsNotLeftAdvertisedActive() {
        Fixture f = new Fixture();
        f.aliceVdb.setProvider("CONTAINER");
        doThrow(new IllegalStateException("password=restore-secret")).when(f.container).restore(any(), any(), anyString());
        ApiException failure = assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.refresh(100L, 10L)));
        assertEquals("RECOVERY_REQUIRED", f.aliceVdb.getStatus());
        assertFalse(failure.getMessage().contains("restore-secret"));
        verify(f.vdbs).save(f.aliceVdb);
    }

    @Test
    void poolRestoreValidatesIncomingContentBeforeOpeningOrDeletingTheCurrentDatabase() {
        Fixture f = new Fixture();
        SnapshotManifest manifest = mock(SnapshotManifest.class);
        when(f.engine.loadManifest("manifest-10")).thenReturn(manifest);
        doThrow(ApiException.bad("Snapshot row width does not match columns")).when(f.engine).validateRestore(manifest);
        assertThrows(ApiException.class, () -> as(ALICE, () -> f.service.refresh(100L, 10L)));
        assertEquals("ACTIVE", f.aliceVdb.getStatus(), "A failed read-only preflight has not altered the current VDB");
        verifyNoInteractions(f.connections);
        verify(f.vdbs, never()).save(any());
    }

    @Test
    void entityBookmarkReferenceBlocksDeletionBeforeAnyProviderCleanup() {
        Fixture f = new Fixture();
        when(f.snapshots.countEntitySnapshotReferences(10L)).thenReturn(1L);
        ApiException failure = assertThrows(ApiException.class, () -> as(ALICE, () -> { f.service.deleteSnapshot(10L); return null; }));
        assertEquals(409, failure.getStatus().value());
        assertTrue(failure.getMessage().contains("governed entity"));
        verifyNoInteractions(f.container, f.zfs, f.engine, f.connections);
        verify(f.snapshots, never()).delete(any());
    }

    @Test
    void derivedCdcRecoveryPointBlocksDeletionBeforeAnyProviderCleanup() {
        Fixture f = new Fixture();
        when(f.snapshots.countCdcSnapshotReferences(10L)).thenReturn(1L);
        ApiException failure = assertThrows(ApiException.class, () -> as(ALICE, () -> { f.service.deleteSnapshot(10L); return null; }));
        assertEquals(409, failure.getStatus().value());
        assertTrue(failure.getMessage().contains("derived CDC"));
        verifyNoInteractions(f.container, f.zfs, f.engine, f.connections);
        verify(f.snapshots, never()).delete(any());
    }

    @Test
    void unreferencedSnapshotStillUsesNormalProviderDeletion() {
        Fixture f = new Fixture();
        VirtualSnapshotEntity snapshot = snapshot(30L, 1L);
        snapshot.setProvider("CONTAINER");
        f.snapshotRows.put(30L, snapshot);
        as(ALICE, () -> { f.service.deleteSnapshot(30L); return null; });
        var order = inOrder(f.snapshots, f.container);
        order.verify(f.snapshots).countEntitySnapshotReferences(30L);
        order.verify(f.snapshots).countCdcSnapshotReferences(30L);
        order.verify(f.container).deleteSnapshot(snapshot);
        order.verify(f.snapshots).delete(snapshot);
    }

    @Test
    void deletingVdbCannotBypassProtectionOfItsReferencedBookmarkHistory() {
        Fixture f = new Fixture();
        VirtualSnapshotEntity bookmark = snapshot(30L, 11L);
        bookmark.setVdbId(100L);
        bookmark.setSnapshotType("BOOKMARK");
        f.snapshotRows.put(30L, bookmark);
        f.aliceVdb.setProvider("CONTAINER");
        when(f.snapshots.countEntitySnapshotReferences(30L)).thenReturn(1L);
        ApiException failure = assertThrows(ApiException.class, () -> as(ALICE, () -> { f.service.deleteVdb(100L); return null; }));
        assertEquals(409, failure.getStatus().value());
        verifyNoInteractions(f.container, f.zfs, f.engine, f.connections);
        verify(f.vdbs, never()).delete(any());
        verify(f.snapshots, never()).delete(any());
    }

    private static <T> T as(AccessPrincipal principal, Supplier<T> work) { return AccessContext.callAs(principal, "not-copied-session", work); }

    private static DataSourceEntity source(Long id, Long owner, String visibility) {
        DataSourceEntity source = new DataSourceEntity();
        source.setId(id); source.setName("source-" + id); source.setKind("H2"); source.setRole("BOTH");
        source.setOwnerUserId(owner); source.setVisibility(visibility);
        return source;
    }

    private static VirtualSnapshotEntity snapshot(Long id, Long sourceId) {
        VirtualSnapshotEntity snapshot = new VirtualSnapshotEntity();
        snapshot.setId(id); snapshot.setName("snapshot-" + id); snapshot.setSourceId(sourceId);
        snapshot.setSnapshotType("DSOURCE"); snapshot.setTableCount(1); snapshot.setManifestHash("manifest-" + id);
        return snapshot;
    }

    private static VirtualDatabaseEntity vdb(Long id, Long sourceId, Long origin) {
        VirtualDatabaseEntity vdb = new VirtualDatabaseEntity();
        vdb.setId(id); vdb.setName("vdb-" + id); vdb.setDataSourceId(sourceId); vdb.setSourceSnapshotId(origin);
        return vdb;
    }

    private static TimeFlowEntity flow(Long id, String kind, Long sourceId, Long vdbId) {
        TimeFlowEntity flow = new TimeFlowEntity();
        flow.setId(id); flow.setContainerType(kind); flow.setSourceId(sourceId); flow.setVdbId(vdbId);
        return flow;
    }

    private static final class Fixture {
        final VirtualSnapshotRepository snapshots = mock(VirtualSnapshotRepository.class);
        final VirtualDatabaseRepository vdbs = mock(VirtualDatabaseRepository.class);
        final TimeFlowRepository timeflows = mock(TimeFlowRepository.class);
        final DataSourceRepository sources = mock(DataSourceRepository.class);
        final AuditService audit = mock(AuditService.class);
        final ConnectionFactory connections = mock(ConnectionFactory.class);
        final TimeFlowEngine engine = mock(TimeFlowEngine.class);
        final ChunkStore pool = mock(ChunkStore.class);
        final ContainerVdbProvider container = mock(ContainerVdbProvider.class);
        final ZfsVdbProvider zfs = mock(ZfsVdbProvider.class);
        final VirtOps ops = mock(VirtOps.class);
        final Map<Long, DataSourceEntity> sourceRows = new LinkedHashMap<>();
        final Map<Long, VirtualSnapshotEntity> snapshotRows = new LinkedHashMap<>();
        final Map<Long, VirtualDatabaseEntity> vdbRows = new LinkedHashMap<>();
        final Map<String, Supplier<Object>> work = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> views = new LinkedHashMap<>();
        final VirtualDatabaseEntity aliceVdb = vdb(100L, 11L, 10L);
        final DataSourceService dataSources;
        final VirtualizationService service;

        Fixture() {
            sourceRows.put(1L, source(1L, 1L, "PRIVATE")); sourceRows.put(2L, source(2L, 2L, "PRIVATE"));
            sourceRows.put(11L, source(11L, 1L, "PRIVATE")); sourceRows.put(12L, source(12L, 2L, "SHARED"));
            snapshotRows.put(10L, snapshot(10L, 1L)); snapshotRows.put(20L, snapshot(20L, 2L));
            vdbRows.put(100L, aliceVdb); vdbRows.put(200L, vdb(200L, 12L, 20L));
            when(sources.findById(anyLong())).thenAnswer(invocation -> Optional.ofNullable(sourceRows.get(invocation.getArgument(0))));
            when(sources.findAll()).thenAnswer(invocation -> new ArrayList<>(sourceRows.values()));
            when(snapshots.findById(anyLong())).thenAnswer(invocation -> Optional.ofNullable(snapshotRows.get(invocation.getArgument(0))));
            when(snapshots.findAll()).thenAnswer(invocation -> new ArrayList<>(snapshotRows.values()));
            when(vdbs.findById(anyLong())).thenAnswer(invocation -> Optional.ofNullable(vdbRows.get(invocation.getArgument(0))));
            when(vdbs.findAll()).thenAnswer(invocation -> new ArrayList<>(vdbRows.values()));
            when(vdbs.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
            when(timeflows.findAllByOrderByIdDesc()).thenReturn(List.of(flow(1000L, "DSOURCE", 1L, null), flow(1001L, "VDB", null, 100L), flow(2000L, "DSOURCE", 2L, null), flow(2001L, "VDB", null, 200L)));
            when(ops.run(anyString(), anyString(), any())).thenAnswer(invocation -> {
                String id = "op-" + (work.size() + 1);
                work.put(id, invocation.getArgument(2));
                views.put(id, Map.of("id", id, "kind", invocation.getArgument(0), "label", invocation.getArgument(1), "status", "RUNNING"));
                return id;
            });
            when(ops.view(anyString())).thenAnswer(invocation -> views.get(invocation.getArgument(0)));
            when(ops.recent()).thenAnswer(invocation -> new ArrayList<>(views.values()));
            when(ops.cancel(anyString())).thenReturn(true);
            dataSources = new DataSourceService(sources, connections, audit, new OwnershipGuard(audit), mock(JdbcTemplate.class));
            service = new VirtualizationService(snapshots, vdbs, timeflows, sources, dataSources, connections, audit,
                    engine, pool, container, zfs, mock(TargetEnvironmentRepository.class), ops);
        }
    }
}
