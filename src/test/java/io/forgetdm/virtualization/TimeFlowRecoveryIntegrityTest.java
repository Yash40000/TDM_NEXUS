package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.SqlDialect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TimeFlowRecoveryIntegrityTest {
    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();

    @Test void missingChunkFailsBeforeExistingTargetIsChanged() throws Exception {
        var engine = new TimeFlowEngine(new ChunkStore(directory));
        try (Connection target = existingTarget("missing")) {
            var manifest = manifest(table("items", 1, List.of("a".repeat(64))));
            assertThrows(ApiException.class, () -> engine.materialize(target, SqlDialect.H2, manifest));
            assertOriginal(target);
        }
    }

    @Test void mismatchedManifestCountFailsBeforeExistingTargetIsChanged() throws Exception {
        ChunkStore store = new ChunkStore(directory);
        String chunk = store.put(json.writeValueAsBytes(List.of(List.of("20")))).hash();
        try (Connection target = existingTarget("count")) {
            var manifest = manifest(table("items", 2, List.of(chunk)));
            assertTrue(assertThrows(ApiException.class,
                    () -> new TimeFlowEngine(store).materialize(target, SqlDialect.H2, manifest)).getMessage().contains("row count"));
            assertOriginal(target);
        }
    }

    @Test void malformedRowWidthFailsBeforeExistingTargetIsChanged() throws Exception {
        ChunkStore store = new ChunkStore(directory);
        String chunk = store.put(json.writeValueAsBytes(List.of(List.of("20", "extra")))).hash();
        try (Connection target = existingTarget("width")) {
            var manifest = manifest(table("items", 1, List.of(chunk)));
            assertTrue(assertThrows(ApiException.class,
                    () -> new TimeFlowEngine(store).materialize(target, SqlDialect.H2, manifest)).getMessage().contains("row width"));
            assertOriginal(target);
        }
    }

    @Test void duplicateTableAndInvalidKeyManifestsFailBeforeTargetDdl() throws Exception {
        var engine = new TimeFlowEngine(new ChunkStore(directory));
        try (Connection target = existingTarget("duplicates")) {
            var table = table("items", 0, List.of());
            var duplicate = new SnapshotManifest(1, "public", List.of(table, table), List.of());
            assertThrows(ApiException.class, () -> engine.materialize(target, SqlDialect.H2, duplicate));
            var badKey = new SnapshotManifest.TableManifest("items", table.columns(), List.of("not_present"), 0, List.of());
            assertThrows(ApiException.class, () -> engine.materialize(target, SqlDialect.H2, manifest(badKey)));
            assertOriginal(target);
        }
    }

    @Test void includedForeignKeyFailureIsNotReportedAsSuccessfulRestore() throws Exception {
        ChunkStore store = new ChunkStore(directory);
        String childChunk = store.put(json.writeValueAsBytes(List.of(List.of("999")))).hash();
        var manifest = new SnapshotManifest(1, "public", List.of(table("parents", 0, List.of()), table("children", 1, List.of(childChunk))),
                List.of(new SnapshotManifest.FkInfo("children", List.of("id"), "parents", List.of("id"))));
        try (Connection target = DriverManager.getConnection("jdbc:h2:mem:restore_fk;DATABASE_TO_LOWER=TRUE")) {
            assertThrows(ApiException.class, () -> new TimeFlowEngine(store).materialize(target, SqlDialect.H2, manifest));
            assertTrue(target.getAutoCommit(), "Connection state is reset, but H2 DDL may already have committed");
        }
    }

    @Test void successfulRestoreValidatesAndPreservesActualRowsAndForeignKeys() throws Exception {
        ChunkStore store = new ChunkStore(directory);
        String chunk = store.put(json.writeValueAsBytes(List.of(List.of("20"), List.of("21")))).hash();
        var manifest = new SnapshotManifest(1, "public", List.of(table("parents", 2, List.of(chunk)), table("children", 2, List.of(chunk))),
                List.of(new SnapshotManifest.FkInfo("children", List.of("id"), "parents", List.of("id"))));
        try (Connection target = DriverManager.getConnection("jdbc:h2:mem:restore_valid;DATABASE_TO_LOWER=TRUE")) {
            assertEquals(4, new TimeFlowEngine(store).materialize(target, SqlDialect.H2, manifest));
            try (ResultSet keys = target.getMetaData().getImportedKeys(null, "public", "children")) { assertTrue(keys.next()); }
            try (ResultSet rows = target.createStatement().executeQuery("select count(*) from children")) {
                assertTrue(rows.next()); assertEquals(2, rows.getLong(1));
            }
        }
    }

    @Test void ddlPermissionFailureRollsBackWithoutIntermediateCommit() throws Exception {
        Connection target = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(target.getAutoCommit()).thenReturn(true);
        when(target.createStatement()).thenReturn(statement);
        when(statement.execute(startsWith("DROP TABLE"))).thenThrow(new SQLException("permission denied", "42501"));
        var manifest = new SnapshotManifest(1, null, List.of(table("items", 0, List.of())), List.of());
        assertThrows(ApiException.class, () -> new TimeFlowEngine(new ChunkStore(directory)).materialize(target, SqlDialect.POSTGRES, manifest));
        verify(target).rollback();
        verify(target, never()).commit();
        verify(statement, never()).execute(startsWith("CREATE TABLE"));
        verify(target).setAutoCommit(true);
    }

    @Test void restoreRefusesToCommitAnExistingCallerTransaction() throws Exception {
        Connection target = mock(Connection.class);
        when(target.getAutoCommit()).thenReturn(false);
        assertThrows(ApiException.class, () -> new TimeFlowEngine(new ChunkStore(directory))
                .materialize(target, SqlDialect.POSTGRES, manifest(table("items", 0, List.of()))));
        verify(target, never()).commit();
        verify(target, never()).rollback();
        verify(target, never()).createStatement();
    }

    @Test void failedRollbackDiscardsConnectionWithoutEnablingAutoCommit() throws Exception {
        Connection target = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(target.getAutoCommit()).thenReturn(true);
        when(target.createStatement()).thenReturn(statement);
        when(statement.execute(anyString())).thenThrow(new SQLException("write failed", "08006"));
        doThrow(new SQLException("rollback failed", "08006")).when(target).rollback();
        var manifest = new SnapshotManifest(1, null, List.of(table("items", 0, List.of())), List.of());
        assertThrows(ApiException.class, () -> new TimeFlowEngine(new ChunkStore(directory)).materialize(target, SqlDialect.POSTGRES, manifest));
        verify(target).close();
        verify(target, never()).setAutoCommit(true);
        verify(target, never()).commit();
    }

    @Test void clearingPreviousTablesCannotCommitCallerWork() throws Exception {
        Connection target = mock(Connection.class);
        when(target.getAutoCommit()).thenReturn(false);
        assertThrows(ApiException.class, () -> new TimeFlowEngine(new ChunkStore(directory)).dropTables(target, manifest(table("items", 0, List.of()))));
        verify(target, never()).commit();
        verify(target, never()).rollback();
        verify(target, never()).createStatement();
    }

    @Test void replacementRemovesObsoleteTablesOnlyAfterIncomingChunksValidate() throws Exception {
        ChunkStore store = new ChunkStore(directory);
        try (Connection target = existingTarget("replacement")) {
            target.createStatement().execute("create table obsolete(id bigint)");
            var old = new SnapshotManifest(1, "public", List.of(table("items", 1, List.of()), table("obsolete", 0, List.of())), List.of());
            var invalid = manifest(table("items", 1, List.of("a".repeat(64))));
            var engine = new TimeFlowEngine(store);
            assertThrows(ApiException.class, () -> engine.materialize(target, SqlDialect.H2, invalid, old));
            assertOriginal(target);
            try (ResultSet tables = target.getMetaData().getTables(null, "public", "obsolete", new String[]{"TABLE"})) { assertTrue(tables.next()); }
            assertEquals(0, engine.materialize(target, SqlDialect.H2, manifest(table("items", 0, List.of())), old));
            try (ResultSet tables = target.getMetaData().getTables(null, "public", "obsolete", new String[]{"TABLE"})) { assertFalse(tables.next()); }
        }
    }

    @Test void ordinaryCaptureUsesOneSerializableReadAndRestoresConnectionState() throws Exception {
        try (Connection underlying = existingTarget("capture")) {
            Connection source = mock(Connection.class, org.mockito.AdditionalAnswers.delegatesTo(underlying));
            int initial = source.getTransactionIsolation();
            var result = new TimeFlowEngine(new ChunkStore(directory)).ingest(source, "public");
            assertEquals(1, result.rowCount());
            verify(source).setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            verify(source).rollback();
            verify(source, never()).commit();
            assertTrue(source.getAutoCommit());
            assertEquals(initial, source.getTransactionIsolation());
        }
    }

    @Test void capturePreservesCallerOwnedSnapshotTransaction() throws Exception {
        try (Connection underlying = existingTarget("owned")) {
            underlying.setAutoCommit(false);
            Connection source = mock(Connection.class, org.mockito.AdditionalAnswers.delegatesTo(underlying));
            new TimeFlowEngine(new ChunkStore(directory)).ingest(source, "public");
            verify(source, never()).commit();
            verify(source, never()).rollback();
            verify(source, never()).setTransactionIsolation(anyInt());
            assertFalse(source.getAutoCommit());
            underlying.rollback();
        }
    }

    private static Connection existingTarget(String name) throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:h2:mem:restore_" + name + ";DATABASE_TO_LOWER=TRUE");
        connection.createStatement().execute("create table items(id bigint primary key)");
        connection.createStatement().execute("insert into items values(7)");
        return connection;
    }

    private static void assertOriginal(Connection target) throws Exception {
        try (ResultSet rows = target.createStatement().executeQuery("select id from items")) {
            assertTrue(rows.next()); assertEquals(7, rows.getInt(1)); assertFalse(rows.next());
        }
    }

    private static SnapshotManifest manifest(SnapshotManifest.TableManifest table) {
        return new SnapshotManifest(1, "public", List.of(table), List.of());
    }

    private static SnapshotManifest.TableManifest table(String name, long rows, List<String> chunks) {
        return new SnapshotManifest.TableManifest(name, List.of(new SnapshotManifest.ColumnInfo("id", Types.BIGINT, "BIGINT", 19, 0, false)),
                List.of("id"), rows, chunks);
    }
}
