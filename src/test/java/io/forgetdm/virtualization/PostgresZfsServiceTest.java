package io.forgetdm.virtualization;

import io.forgetdm.audit.AuditService;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.datasource.*;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PostgresZfsServiceTest {
    private static class Fixture {
        final ZfsCli zfs = mock(ZfsCli.class);
        final ForgeProps.Zfs config = new ForgeProps.Zfs();
        final VirtualSnapshotRepository snapshots = mock(VirtualSnapshotRepository.class);
        final VirtualDatabaseRepository vdbs = mock(VirtualDatabaseRepository.class);
        final TimeFlowRepository timeflows = mock(TimeFlowRepository.class);
        final DataSourceService sources = mock(DataSourceService.class);
        final ConnectionFactory connections = mock(ConnectionFactory.class);
        final AuditService audit = mock(AuditService.class);
        final VirtOps ops = mock(VirtOps.class);
        final List<String> commands = new ArrayList<>();
        final PostgresPhysicalSafety.Evidence evidence = new PostgresPhysicalSafety.Evidence("123", "BASEBACKUP", "a".repeat(64));
        final VirtualSnapshotEntity snapshot = new VirtualSnapshotEntity();
        final VirtualDatabaseEntity vdb = new VirtualDatabaseEntity();
        final DataSourceEntity source = new DataSourceEntity();
        final PostgresZfsService service;
        Fixture() throws Exception {
            config.setPool("tank/scenara"); config.setPostgresNativeEnabled(true);
            when(zfs.config()).thenReturn(config); when(zfs.available()).thenReturn(true);
            when(zfs.exec(anyInt(), anyString())).thenAnswer(inv -> {
                String c = inv.getArgument(1); commands.add(c);
                if (c.startsWith("zfs get")) return "/tank/scenara/fixture";
                if (c.startsWith("cat ") && c.contains("scenara-postgres.evidence")) return evidence.encode().strip();
                if (c.startsWith("cat ") && c.contains("PG_VERSION")) return "17";
                if (c.startsWith("sha256sum")) return "a".repeat(64) + "  global/pg_control";
                if (c.contains("pg_controldata")) return "Database system identifier: 123\nDatabase cluster state: shut down\n";
                if (c.startsWith("docker port")) return "127.0.0.1:55498";
                if (c.startsWith("docker inspect")) return "false:0";
                return "";
            });
            when(zfs.exec(anyInt(), anyString(), anyString())).thenAnswer(inv -> { commands.add(inv.getArgument(1)); return ""; });
            source.setId(1L); source.setKind("POSTGRES"); source.setName("fictional");
            source.setUsername("lab"); source.setPassword("test-credential"); source.setJdbcUrl("jdbc:postgresql://127.0.0.1:55497/demo");
            when(sources.get(anyLong())).thenReturn(source);
            when(sources.create(any())).thenAnswer(i -> { DataSourceEntity d = i.getArgument(0); d.setId(2L); return d; });
            snapshot.setId(1L); snapshot.setSourceId(1L); snapshot.setProvider("ZFS"); snapshot.setSnapshotType("DSOURCE");
            snapshot.setImageRef("tank/scenara/dsources/ds-1/pg-fixture@s1");
            snapshot.setManifestHash("PG17:" + PostgresPhysicalSafety.digest(evidence.encode()));
            when(snapshots.findById(1L)).thenReturn(Optional.of(snapshot));
            when(snapshots.save(any())).thenAnswer(i -> { VirtualSnapshotEntity s = i.getArgument(0); s.setId(2L); return s; });
            when(timeflows.save(any())).thenAnswer(i -> { TimeFlowEntity f = i.getArgument(0); f.setId(3L); return f; });
            when(vdbs.claimMaintenance(anyLong())).thenReturn(1);
            when(vdbs.save(any())).thenAnswer(i -> { VirtualDatabaseEntity v = i.getArgument(0); v.setId(4L); return v; });
            vdb.setId(4L); vdb.setSourceSnapshotId(1L); vdb.setCurrentSnapshotId(1L); vdb.setDataSourceId(2L);
            vdb.setName("test"); vdb.setProvider("ZFS"); vdb.setTargetKind("ZFS_PG"); vdb.setHostPort(55498);
            vdb.setContainerId("scenara-pg-original"); vdb.setStoragePath("zfs:tank/scenara/vdbs/pg-original");
            vdb.setJdbcUrl("jdbc:postgresql://127.0.0.1:55498/demo"); vdb.setUsername("lab"); vdb.setPassword("test-credential");
            Connection connection = mock(Connection.class); Statement statement = mock(Statement.class);
            when(connections.open(any())).thenReturn(connection); when(connection.createStatement()).thenReturn(statement);
            when(connections.open(any(), eq(5))).thenReturn(connection);
            when(statement.executeQuery(anyString())).thenAnswer(inv -> {
                String q = inv.getArgument(0); ResultSet r = mock(ResultSet.class); when(r.next()).thenReturn(true);
                if (q.startsWith("SELECT datname FROM")) { when(r.next()).thenReturn(false); return r; }
                if (q.contains("server_version_num")) {
                    when(r.getString(1)).thenReturn("17"); when(r.getString(2)).thenReturn("PostgreSQL 17.10 on x86_64-pc-linux-gnu");
                    when(r.getString(3)).thenReturn("123"); when(r.getString(5)).thenReturn("");
                } else if (q.startsWith("SELECT current_setting('max_connections')")) when(r.getBoolean(1)).thenReturn(true);
                else { when(r.getString(1)).thenReturn("123"); when(r.getString(3)).thenReturn("off");
                    when(r.getString(4)).thenReturn("off"); when(r.getString(5)).thenReturn(""); when(r.getString(6)).thenReturn(""); }
                return r;
            });
            service = new PostgresZfsService(zfs, snapshots, vdbs, timeflows, sources, connections, audit, ops);
        }
        void noDestruction() { assertThat(commands).noneMatch(c -> c.contains("zfs destroy") || c.contains("docker rm") || c.contains("zfs rollback") || c.contains("rm -rf")); }
    }
    @Test void disabledByDefault() throws Exception {
        Fixture f = new Fixture(); f.config.setPostgresNativeEnabled(false);
        assertThatThrownBy(() -> f.service.provision(f.snapshot, "demo", null, null)).hasMessageContaining("disabled");
        assertThat(f.commands).isEmpty(); verifyNoInteractions(f.connections);
    }
    @Test void remoteLoopbackIsNotPublishedAsAReachableDatabase() throws Exception {
        Fixture f = new Fixture(); when(f.zfs.remote()).thenReturn(true);
        assertThatThrownBy(() -> f.service.requireEnabled()).hasMessageContaining("private engine bind");
        assertThat(f.commands).isEmpty();
    }
    @Test void captureVerifiesBeforeSnapshotAndUsesStdinCredentials() throws Exception {
        Fixture f = new Fixture(); var result = f.service.capture(f.source, "fixture", null);
        int verify = index(f.commands, "pg_verifybackup"), snap = index(f.commands, "zfs snapshot");
        assertThat(verify).isGreaterThan(0).isLessThan(snap);
        assertThat(result.getManifestHash()).startsWith("PG17:");
        assertThat(f.commands).noneMatch(c -> c.contains("test-credential") || c.contains("rsync") || c.contains("--incremental"));
        verify(f.zfs).exec(anyInt(), contains("pg_basebackup"), eq("test-credential\n")); f.noDestruction();
    }
    @Test void damagedBackupNeverBecomesASnapshot() throws Exception {
        Fixture f = new Fixture(); doThrow(new IllegalStateException("checksum failure")).when(f.zfs).exec(anyInt(), contains("pg_verifybackup"));
        assertThatThrownBy(() -> f.service.capture(f.source, "fixture", null)).hasMessageContaining("checksum");
        verify(f.snapshots, never()).save(any()); f.noDestruction();
    }
    @Test void legacySnapshotDoesNotStartDatabase() throws Exception {
        Fixture f = new Fixture(); f.snapshot.setManifestHash(null);
        assertThatThrownBy(() -> f.service.provision(f.snapshot, "demo", null, null)).hasMessageContaining("Legacy");
        assertThat(f.commands).isEmpty();
    }
    @Test void pitrCannotFallThroughToUnsafeLegacyRecovery() throws Exception {
        Fixture f = new Fixture(); assertThatThrownBy(() -> f.service.provision(f.snapshot, "demo", "2026-09-30", null)).hasMessageContaining("PITR");
        assertThat(f.commands).isEmpty();
    }
    @Test void provisionStartsOnlyAfterEvidenceAndBackupVerification() throws Exception {
        Fixture f = new Fixture(); var result = f.service.provision(f.snapshot, "demo", null, null);
        assertThat(index(f.commands, "pg_verifybackup")).isLessThan(index(f.commands, "docker run -d"));
        assertThat(result.getStatus()).isEqualTo("ACTIVE");
        assertThat(f.commands).anyMatch(c -> c.contains("127.0.0.1:0:5432")); f.noDestruction();
    }
    @Test void concurrentMaintenanceIsRefusedWithoutChangingOwnerState() throws Exception {
        Fixture f = new Fixture(); when(f.vdbs.claimMaintenance(4L)).thenReturn(0);
        assertThatThrownBy(() -> f.service.bookmark(f.vdb, "b", true)).hasMessageContaining("busy");
        verify(f.vdbs, never()).save(any()); assertThat(f.commands).isEmpty();
    }
    @Test void forcedStopCannotCreateBookmark() throws Exception {
        Fixture f = new Fixture(); doReturn("false:137").when(f.zfs).exec(anyInt(), startsWith("docker inspect"));
        assertThatThrownBy(() -> f.service.bookmark(f.vdb, "b", true)).hasMessageContaining("not clean");
        verify(f.snapshots, never()).save(any()); assertThat(f.vdb.getStatus()).isEqualTo("RECOVERY_REQUIRED"); f.noDestruction();
    }
    @Test void bookmarkRestartsOnlyAfterSnapshotAndHold() throws Exception {
        Fixture f = new Fixture(); var result = f.service.bookmark(f.vdb, "b", true);
        assertThat(result.getSnapshotType()).isEqualTo("BOOKMARK");
        assertThat(index(f.commands, "zfs hold")).isLessThan(index(f.commands, "docker start"));
        assertThat(f.vdb.getStatus()).isEqualTo("ACTIVE"); f.noDestruction();
    }
    @Test void candidateFailureNeverStopsOldDatabase() throws Exception {
        Fixture f = new Fixture(); doThrow(new IllegalStateException("candidate launch failed")).when(f.zfs).exec(anyInt(), startsWith("docker run -d"));
        assertThatThrownBy(() -> f.service.restore(f.vdb, f.snapshot, "REFRESH")).hasMessageContaining("candidate");
        assertThat(f.commands).noneMatch(c -> c.contains("docker stop") && c.contains("scenara-pg-original"));
        assertThat(f.vdb.getContainerId()).isEqualTo("scenara-pg-original");
        assertThat(f.vdb.getStatus()).isEqualTo("RECOVERY_REQUIRED"); f.noDestruction();
    }
    @Test void refreshStagesCandidateThenPreservesOldBranch() throws Exception {
        Fixture f = new Fixture(); f.service.restore(f.vdb, f.snapshot, "REFRESH");
        assertThat(index(f.commands, "docker run -d")).isLessThan(index(f.commands, "docker stop -t 120 'scenara-pg-original'"));
        assertThat(f.vdb.getContainerId()).isNotEqualTo("scenara-pg-original");
        assertThat(f.vdb.getStatus()).isEqualTo("ACTIVE"); f.noDestruction();
    }
    @Test void auditFailureDoesNotMarkCommittedBranchFailed() throws Exception {
        Fixture f = new Fixture(); doThrow(new IllegalStateException("audit unavailable")).when(f.audit).log(anyString(), anyString(), anyString());
        f.service.restore(f.vdb, f.snapshot, "REFRESH");
        assertThat(f.vdb.getStatus()).isEqualTo("ACTIVE");
        verify(f.ops).stage(contains("audit persistence"));
    }
    @Test void reachableSqlInWrongClusterCannotBeMarkedActive() throws Exception {
        Fixture f = new Fixture(); Connection wrong = mock(Connection.class); Statement st = mock(Statement.class); ResultSet rs = mock(ResultSet.class);
        when(f.connections.open(any(), eq(5))).thenReturn(wrong); when(wrong.createStatement()).thenReturn(st);
        when(st.executeQuery(anyString())).thenReturn(rs); when(rs.next()).thenReturn(true); when(rs.getString(1)).thenReturn("999");
        assertThatThrownBy(() -> f.service.provision(f.snapshot, "wrong", null, null)).hasMessageContaining("identifier");
        verify(f.sources, never()).create(any()); verify(f.vdbs, never()).save(any()); f.noDestruction();
    }
    @Test void connectionStartupErrorsAreRetriedButNotMistakenForRecoveryProof() throws Exception {
        Fixture f = new Fixture(); Connection good = f.connections.open(f.source, 5);
        when(f.connections.open(any(), eq(5))).thenThrow(io.forgetdm.common.ApiException.bad("starting")).thenReturn(good);
        assertThat(f.service.provision(f.snapshot, "retry-startup", null, null).getStatus()).isEqualTo("ACTIVE");
    }
    @Test void journalIsDurableBeforeStoppingOldDatabase() throws Exception {
        Fixture f = new Fixture(); f.service.restore(f.vdb, f.snapshot, "REWIND");
        assertThat(index(f.commands, "OLD_STOP_REQUESTED")).isLessThan(index(f.commands, "docker stop -t 120 'scenara-pg-original'"));
        assertThat(f.commands).anyMatch(c -> c.contains("sync -f") && c.contains("scenara-transition.json"));
        f.noDestruction();
    }
    private static int index(List<String> commands, String text) {
        for (int i = 0; i < commands.size(); i++) if (commands.get(i).contains(text)) return i;
        throw new AssertionError("Expected command fragment: " + text);
    }
}
