package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.SqlDialect;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Ingest and materialize logic for the TimeFlow engine.
 *
 * Ingest: stream every user table of a source connection in primary-key order,
 * serialize rows into fixed-size batches ("blocks"), and store each batch in the
 * content-addressed pool. Stable PK ordering means an unchanged region of a table
 * produces byte-identical chunks on the next snapshot, so only changed blocks are
 * physically written (the dedup is the incremental ingestion).
 *
 * Materialize: rebuild a snapshot into a writable layer — an H2 file VDB or a real
 * Postgres / Oracle / DB2 / SQL Server target — with dialect-aware DDL type mapping,
 * batched inserts, and FKs applied after data load.
 */
@Component
public class TimeFlowEngine {
    static final int ROWS_PER_CHUNK = 512;
    static final int INSERT_BATCH = 500;

    private final ChunkStore pool;
    private final ObjectMapper json = new ObjectMapper();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private VirtOps operations;
    private static final Pattern TIMESTAMP_OFFSET = Pattern.compile("([+-])(\\d{2})(?::?(\\d{2}))?(?::?(\\d{2}))?$");

    private void stage(String name) {
        if (operations != null) operations.stage(name);
    }

    public TimeFlowEngine(ChunkStore pool) {
        this.pool = pool;
    }

    public record IngestResult(String manifestHash, int tableCount, long rowCount,
                               int chunkCount, int newChunkCount, long logicalBytes, long storedBytes) {}

    // ---------------------------------------------------------------- ingest

    public IngestResult ingest(Connection c, String schema) {
        // Own one consistent read for ordinary POOL snapshots. CDC callers may supply
        // their own established transaction; this does NOT align a source WAL/SCN point.
        boolean owned = false;
        int originalIsolation = Connection.TRANSACTION_NONE;
        try {
            if (c.getAutoCommit()) {
                originalIsolation = c.getTransactionIsolation();
                if (!c.getMetaData().supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE))
                    throw ApiException.bad("This source cannot provide a serializable logical snapshot; use a qualified physical snapshot provider");
                c.setAutoCommit(false);
                owned = true;
                c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            }
            return ingestWithinTransaction(c, schema);
        } catch (ApiException e) { throw e; }
        catch (SQLException e) { throw ApiException.bad("Could not establish a consistent snapshot read"); }
        finally {
            if (owned) {
                // A read-only workflow must never commit caller work or leave a long-lived read open.
                try {
                    c.rollback();
                    c.setAutoCommit(true);
                    c.setTransactionIsolation(originalIsolation);
                } catch (SQLException cleanupFailure) {
                    closeAfterFailure(c, cleanupFailure);
                    throw ApiException.bad("Snapshot read connection could not be reset safely");
                }
            }
        }
    }

    private IngestResult ingestWithinTransaction(Connection c, String schema) {
        try {
            List<String> tables = userTables(c, schema);
            List<SnapshotManifest.TableManifest> tableManifests = new ArrayList<>();
            int chunkCount = 0, newChunks = 0;
            long rows = 0, logicalBytes = 0, storedBytes = 0;

            for (String table : tables) {
                List<SnapshotManifest.ColumnInfo> columns = columns(c, schema, table);
                if (columns.isEmpty()) continue;
                List<String> pk = primaryKey(c, schema, table);
                List<String> chunkHashes = new ArrayList<>();
                long tableRows = 0;

                String order = pk.isEmpty() ? "" :
                        " ORDER BY " + String.join(", ", pk.stream().map(TimeFlowEngine::q).toList());
                String select = "SELECT " + String.join(", ", columns.stream().map(col -> q(col.name())).toList())
                        + " FROM " + q(schema, table) + order;
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(select)) {
                    List<List<String>> batch = new ArrayList<>(ROWS_PER_CHUNK);
                    while (rs.next()) {
                        batch.add(readRow(rs, columns));
                        tableRows++;
                        if (batch.size() >= ROWS_PER_CHUNK) {
                            ChunkStore.PutResult put = storeBatch(batch);
                            chunkHashes.add(put.hash());
                            chunkCount++; if (put.stored()) { newChunks++; storedBytes += put.storedBytes(); }
                            logicalBytes += put.logicalBytes();
                            batch.clear();
                        }
                    }
                    if (!batch.isEmpty()) {
                        ChunkStore.PutResult put = storeBatch(batch);
                        chunkHashes.add(put.hash());
                        chunkCount++; if (put.stored()) { newChunks++; storedBytes += put.storedBytes(); }
                        logicalBytes += put.logicalBytes();
                    }
                }
                rows += tableRows;
                tableManifests.add(new SnapshotManifest.TableManifest(table, columns, pk, tableRows, chunkHashes));
            }

            SnapshotManifest manifest = new SnapshotManifest(1, schema, tableManifests, foreignKeys(c, schema, tables));
            ChunkStore.PutResult put = pool.put(json.writeValueAsBytes(manifest));
            chunkCount++; if (put.stored()) { newChunks++; storedBytes += put.storedBytes(); }
            logicalBytes += put.logicalBytes();

            return new IngestResult(put.hash(), tableManifests.size(), rows,
                    chunkCount, newChunks, logicalBytes, storedBytes);
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("TimeFlow ingest failed: " + e.getMessage()); }
    }

    public SnapshotManifest loadManifest(String manifestHash) {
        try {
            return json.readValue(pool.get(manifestHash), SnapshotManifest.class);
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Cannot read snapshot manifest: " + e.getMessage()); }
    }

    private ChunkStore.PutResult storeBatch(List<List<String>> rows) throws Exception {
        return pool.put(json.writeValueAsBytes(rows));
    }

    private List<String> readRow(ResultSet rs, List<SnapshotManifest.ColumnInfo> columns) throws SQLException {
        List<String> row = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            if (isBinary(columns.get(i).jdbcType())) {
                byte[] b = rs.getBytes(i + 1);
                row.add(b == null ? null : Base64.getEncoder().encodeToString(b));
            } else {
                row.add(rs.getString(i + 1));
            }
        }
        return row;
    }

    // ----------------------------------------------------------- materialize

    /**
     * Create tables (PKs inline), stream chunk data in, then add FK constraints.
     *
     * If any table already exists in the target schema (e.g. from a prior failed
     * or partial materialization) it is dropped first after validating all chunk content.
     * FK constraints are dropped alongside their child tables via CASCADE where the
     * dialect supports it, or by dropping FKs explicitly first otherwise.
     */
    public long materialize(Connection target, SqlDialect dialect, SnapshotManifest manifest) {
        return materialize(target, dialect, manifest, null);
    }

    /** Restore a replacement and remove obsolete prior-manifest tables in the same
     * transaction where transactional DDL is supported. Never pre-commit a separate DROP phase.
     */
    public long materialize(Connection target, SqlDialect dialect, SnapshotManifest manifest, SnapshotManifest previousManifest) {
        long rows = 0;
        try {
            stage("Validating snapshot content and timestamps");
            validateRestoreManifest(manifest);
            if (!target.getAutoCommit()) throw ApiException.bad("Snapshot restore requires a dedicated connection without an active transaction");
            if (previousManifest != null) validateDropManifest(previousManifest);
            target.setAutoCommit(false);
            boolean resetAllowed = true;
            try (Statement st = target.createStatement()) {
                String schema = normalizedTargetSchema(target, manifest.schemaName());
                stage("Preparing target schema");

                // Preserve the captured application schema. Previously all logical
                // VDB tables were unqualified, which put DB2 OMD1 snapshots in H2 PUBLIC.
                ensureSchema(target, st, dialect, schema);

                // 1) Drop existing tables children-first so FK constraints don't block the drop
                if (previousManifest != null) {
                    dropTablesIfExist(st, dialect, previousManifest, normalizedTargetSchema(target, previousManifest.schemaName()));
                }
                dropTablesIfExist(st, dialect, manifest, schema);

                // 2) Create tables (PKs inline, FKs deferred)
                stage("Creating target tables");
                for (SnapshotManifest.TableManifest t : manifest.tables()) {
                    st.execute(createTableDdl(t, dialect, schema));
                }

                // 3) Load data
                for (SnapshotManifest.TableManifest t : manifest.tables()) {
                    stage("Loading table " + t.name());
                    rows += loadTable(target, dialect, schema, t);
                }

                // 4) Add FK constraints after data is fully loaded (avoids ordering issues)
                stage("Restoring relationships");
                for (String fk : foreignKeyDdl(manifest, dialect, schema)) {
                    // external references are excluded by foreignKeyDdl; every included FK is required.
                    st.execute(fk);
                }
                stage("Verifying restored tables and row counts");
                verifyMaterialization(target, dialect, manifest, schema);
                stage("Committing restored data");
                target.commit();
            } catch (Exception failure) {
                try { target.rollback(); } catch (SQLException rollbackFailure) {
                    resetAllowed = false;
                    failure.addSuppressed(rollbackFailure);
                    closeAfterFailure(target, failure);
                }
                throw failure;
            } finally {
                if (resetAllowed) {
                    try { target.setAutoCommit(true); }
                    catch (SQLException resetFailure) { closeAfterFailure(target, resetFailure); throw resetFailure; }
                }
            }
            return rows;
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Materialize VDB failed: " + e.getMessage()); }
    }

    public void validateRestore(SnapshotManifest manifest) {
        try { validateRestoreManifest(manifest); }
        catch (ApiException failure) { throw failure; }
        catch (Exception failure) { throw ApiException.bad("Snapshot content could not be validated before restore"); }
    }

    private static void closeAfterFailure(Connection connection, Exception failure) {
        try { connection.close(); } catch (SQLException closeFailure) { failure.addSuppressed(closeFailure); }
    }

    private static void validateDropManifest(SnapshotManifest manifest) {
        if (manifest.tables() == null || manifest.foreignKeys() == null)
            throw ApiException.bad("Incomplete previous snapshot manifest");
        if (manifest.schemaName() != null && !manifest.schemaName().isBlank()) q(manifest.schemaName());
        for (SnapshotManifest.TableManifest table : manifest.tables()) q(table.name());
    }

    /** Validate every chunk before any destructive DDL, keeping only one chunk in memory.
     * DDL is transactional on PostgreSQL, but H2/Oracle/MySQL may commit DDL implicitly;
     * callers still need a safety snapshot and compensation for those providers.
     */
    private void validateRestoreManifest(SnapshotManifest manifest) throws Exception {
        if (manifest == null || manifest.formatVersion() != 1 || manifest.tables() == null || manifest.foreignKeys() == null)
            throw ApiException.bad("Unsupported or incomplete snapshot manifest");
        Map<String, Set<String>> tableColumns = new HashMap<>();
        for (SnapshotManifest.TableManifest table : manifest.tables()) {
            if (table == null || table.columns() == null || table.columns().isEmpty()
                    || table.chunks() == null || table.primaryKey() == null || table.rowCount() < 0)
                throw ApiException.bad("Incomplete snapshot table manifest");
            q(table.name());
            Set<String> names = new HashSet<>();
            for (SnapshotManifest.ColumnInfo column : table.columns()) {
                q(column.name());
                if (!names.add(column.name())) throw ApiException.bad("Duplicate snapshot column: " + table.name() + "." + column.name());
            }
            if (tableColumns.putIfAbsent(table.name(), names) != null) throw ApiException.bad("Duplicate snapshot table: " + table.name());
            if (!names.containsAll(table.primaryKey())) throw ApiException.bad("Snapshot primary key references missing columns: " + table.name());
            long actual = 0;
            for (String hash : table.chunks()) {
                List<List<String>> batch = json.readValue(pool.get(hash), json.getTypeFactory().constructCollectionType(List.class,
                        json.getTypeFactory().constructCollectionType(List.class, String.class)));
                if (batch == null) throw ApiException.bad("Snapshot chunk has no row array: " + table.name());
                for (List<String> row : batch) {
                    if (row == null || row.size() != table.columns().size()) throw ApiException.bad("Snapshot row width does not match columns: " + table.name());
                    // Reject unparseable timestamps before any DROP/CREATE on the target.
                    for (int i = 0; i < table.columns().size(); i++) {
                        var column = table.columns().get(i);
                        if (row.get(i) != null && isTimestamp(column)) timestampValue(table.name(), column, row.get(i));
                    }
                }
                actual = Math.addExact(actual, batch.size());
            }
            if (actual != table.rowCount()) throw ApiException.bad("Snapshot row count mismatch for " + table.name()
                    + ": expected " + table.rowCount() + ", found " + actual);
        }
        for (SnapshotManifest.FkInfo fk : manifest.foreignKeys()) {
            if (fk == null || fk.childColumns() == null || fk.parentColumns() == null
                    || fk.childColumns().isEmpty() || fk.childColumns().size() != fk.parentColumns().size())
                throw ApiException.bad("Invalid snapshot relationship");
            if (tableColumns.containsKey(fk.childTable()) && tableColumns.containsKey(fk.parentTable())
                    && (!tableColumns.get(fk.childTable()).containsAll(fk.childColumns())
                    || !tableColumns.get(fk.parentTable()).containsAll(fk.parentColumns())))
                throw ApiException.bad("Snapshot relationship references missing columns");
        }
    }

    /**
     * Drop all manifest tables from the target if they exist, children before parents.
     * Uses DROP TABLE IF EXISTS where the dialect supports it; otherwise suppresses
     * "table does not exist" errors from a plain DROP TABLE.
     */
    private void dropTablesIfExist(Statement st, SqlDialect dialect, SnapshotManifest manifest, String schema) throws SQLException {
        List<String> order = new ArrayList<>(manifest.tables().stream()
                .map(SnapshotManifest.TableManifest::name).toList());
        // Children before parents: sort by FK depth descending
        order.sort(Comparator.comparingInt((String t) -> depth(t, manifest)).reversed());
        for (String table : order) {
            try {
                String sql = dropIfExistsSql(dialect, schema, table);
                st.execute(sql);
            } catch (SQLException error) {
                // Other dialects express IF EXISTS in SQL. Never hide permissions, locks or connection loss.
                if (dialect != SqlDialect.DB2 || !(error.getErrorCode() == -204 || "42704".equals(error.getSQLState())))
                    throw error;
            }
        }
    }

    /**
     * Returns a DROP TABLE statement that does not error if the table is absent.
     * Postgres, H2, MySQL: DROP TABLE IF EXISTS t
     * SQL Server:          IF OBJECT_ID(N't','U') IS NOT NULL DROP TABLE t
     * Oracle:              uses exception-suppression (no native IF EXISTS before 23c)
     * DB2:                 plain DROP TABLE (exception suppressed by caller)
     */
    private static String dropIfExistsSql(SqlDialect dialect, String schema, String table) {
        String qt = q(schema, table);
        return switch (dialect) {
            case SQLSERVER -> "IF OBJECT_ID(N'" + sqlServerObjectName(schema, table) + "', N'U') IS NOT NULL DROP TABLE " + qt;
            case ORACLE    -> "BEGIN EXECUTE IMMEDIATE 'DROP TABLE " + qt + " CASCADE CONSTRAINTS'; EXCEPTION WHEN OTHERS THEN IF SQLCODE != -942 THEN RAISE; END IF; END;";
            case DB2       -> "DROP TABLE " + qt;   // caller suppresses "table not found" (SQLCODE -204)
            // Portable H2 VDBs and PostgreSQL targets may contain circular or self-referencing
            // foreign keys. CASCADE removes only dependent schema objects; the tables are rebuilt
            // immediately from the governed manifest below.
            case H2, POSTGRES -> "DROP TABLE IF EXISTS " + qt + " CASCADE";
            default        -> "DROP TABLE IF EXISTS " + qt;  // MySQL, Teradata, Generic
        };
    }

    /** Drop the manifest's tables from a target (children before parents). Missing tables are skipped. */
    public void dropTables(Connection target, SnapshotManifest manifest) {
        try {
            validateDropManifest(manifest);
            if (!target.getAutoCommit()) throw ApiException.bad("Clearing snapshot tables requires a dedicated connection without an active transaction");
            target.setAutoCommit(false);
            boolean resetAllowed = true;
            try (Statement st = target.createStatement()) {
                String schema = normalizedTargetSchema(target, manifest.schemaName());
                dropTablesIfExist(st, SqlDialect.fromConnection(target), manifest, schema);
                target.commit();
            } catch (Exception failure) {
                try { target.rollback(); } catch (SQLException rollbackFailure) {
                    resetAllowed = false;
                    failure.addSuppressed(rollbackFailure);
                    closeAfterFailure(target, failure);
                }
                throw failure;
            } finally {
                if (resetAllowed) {
                    try { target.setAutoCommit(true); }
                    catch (SQLException resetFailure) { closeAfterFailure(target, resetFailure); throw resetFailure; }
                }
            }
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Could not clear VDB target tables: " + e.getMessage()); }
    }

    private int depth(String table, SnapshotManifest manifest) {
        int d = 0; String cur = table; Set<String> seen = new HashSet<>();
        while (seen.add(cur)) {
            String parent = null;
            for (SnapshotManifest.FkInfo fk : manifest.foreignKeys()) {
                if (fk.childTable().equals(cur) && !fk.parentTable().equals(cur)) { parent = fk.parentTable(); break; }
            }
            if (parent == null) return d;
            cur = parent; d++;
        }
        return d;
    }

    private long loadTable(Connection target, SqlDialect dialect, String schema, SnapshotManifest.TableManifest t) throws Exception {
        if (t.chunks().isEmpty()) return 0;
        String sql = "INSERT INTO " + q(schema, t.name()) + " ("
                + String.join(", ", t.columns().stream().map(c -> q(c.name())).toList())
                + ") VALUES (" + String.join(", ", Collections.nCopies(t.columns().size(), "?")) + ")";
        long rows = 0;
        try (PreparedStatement ps = target.prepareStatement(sql)) {
            int pending = 0;
            for (String chunkHash : t.chunks()) {
                List<List<String>> batch = json.readValue(pool.get(chunkHash),
                        json.getTypeFactory().constructCollectionType(List.class,
                                json.getTypeFactory().constructCollectionType(List.class, String.class)));
                for (List<String> row : batch) {
                    bindRow(ps, dialect, t.name(), t.columns(), row);
                    ps.addBatch();
                    rows++;
                    if (++pending >= INSERT_BATCH) { ps.executeBatch(); pending = 0; }
                }
            }
            if (pending > 0) ps.executeBatch();
        }
        return rows;
    }

    private void bindRow(PreparedStatement ps, SqlDialect dialect, String table, List<SnapshotManifest.ColumnInfo> columns, List<String> row) throws SQLException {
        for (int i = 0; i < columns.size(); i++) {
            SnapshotManifest.ColumnInfo col = columns.get(i);
            String v = i < row.size() ? row.get(i) : null;
            int idx = i + 1;
            if (isTimestamp(col)) {
                boolean offset = hasTimestampZone(col);
                boolean nativeOffset = offset && supportsTimestampZone(dialect);
                if (v == null) ps.setNull(idx, nativeOffset ? Types.TIMESTAMP_WITH_TIMEZONE : Types.TIMESTAMP);
                else {
                    Object timestamp = timestampValue(table, col, v);
                    if (nativeOffset) ps.setObject(idx, timestamp, Types.TIMESTAMP_WITH_TIMEZONE);
                    else {
                        // Targets without an offset type receive UTC wall time, never JVM-local time.
                        LocalDateTime local = timestamp instanceof OffsetDateTime zoned
                                ? LocalDateTime.ofInstant(zoned.toInstant(), ZoneOffset.UTC) : (LocalDateTime) timestamp;
                        ps.setObject(idx, local, Types.TIMESTAMP);
                    }
                }
                continue;
            }
            if (v == null) { ps.setNull(idx, portableSqlType(col.jdbcType())); continue; }
            switch (col.jdbcType()) {
                case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT,
                     Types.DECIMAL, Types.NUMERIC, Types.FLOAT, Types.REAL, Types.DOUBLE ->
                        ps.setBigDecimal(idx, new BigDecimal(v.trim()));
                case Types.BOOLEAN, Types.BIT ->
                        ps.setBoolean(idx, v.equalsIgnoreCase("true") || v.equals("1")
                                || v.equalsIgnoreCase("t") || v.equalsIgnoreCase("y"));
                case Types.DATE -> ps.setDate(idx, java.sql.Date.valueOf(v.substring(0, Math.min(10, v.length()))));
                case Types.TIME, Types.TIME_WITH_TIMEZONE -> ps.setTime(idx, Time.valueOf(v.substring(0, Math.min(8, v.length()))));
                case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB ->
                        ps.setBytes(idx, Base64.getDecoder().decode(v));
                default -> ps.setString(idx, v);
            }
        }
    }

    private static boolean isTimestamp(SnapshotManifest.ColumnInfo column) {
        return column.jdbcType() == Types.TIMESTAMP || hasTimestampZone(column);
    }

    private static boolean hasTimestampZone(SnapshotManifest.ColumnInfo column) {
        // pgJDBC reports timestamptz as JDBC TIMESTAMP (93), not TIMESTAMP_WITH_TIMEZONE.
        String type = column.typeName() == null ? "" : column.typeName().toUpperCase(Locale.ROOT)
                .replaceAll("\\(\\d+\\)", "").replaceAll("\\s+", " ").trim();
        return column.jdbcType() == Types.TIMESTAMP_WITH_TIMEZONE || type.equals("TIMESTAMPTZ")
                || type.equals("DATETIMEOFFSET") || type.equals("TIMESTAMP WITH TIME ZONE")
                || type.equals("TIMESTAMP WITH LOCAL TIME ZONE");
    }

    private static boolean supportsTimestampZone(SqlDialect dialect) {
        return Set.of(SqlDialect.POSTGRES, SqlDialect.H2, SqlDialect.ORACLE, SqlDialect.SQLSERVER).contains(dialect);
    }

    private static Object timestampValue(String table, SnapshotManifest.ColumnInfo column, String value) {
        try {
            String text = value.trim();
            if (text.length() == 10) text += "T00:00:00";
            if (text.length() > 10 && text.charAt(10) == ' ') text = text.substring(0, 10) + "T" + text.substring(11).stripLeading();
            text = text.replaceAll("\\s+(?=[+-]\\d{2}|Z$)", "");
            var offset = TIMESTAMP_OFFSET.matcher(text);
            if (offset.find() && offset.start() > 10) {
                text = text.substring(0, offset.start()) + offset.group(1) + offset.group(2) + ":"
                        + (offset.group(3) == null ? "00" : offset.group(3))
                        + (offset.group(4) == null ? "" : ":" + offset.group(4));
            }
            if (hasTimestampZone(column)) return OffsetDateTime.parse(text);
            // Legacy manifests may label an offset-bearing value as a plain TIMESTAMP.
            if (text.endsWith("Z") || TIMESTAMP_OFFSET.matcher(text).find()) {
                return LocalDateTime.ofInstant(OffsetDateTime.parse(text).toInstant(), ZoneOffset.UTC);
            }
            return LocalDateTime.parse(text);
        } catch (DateTimeException | IllegalArgumentException invalid) {
            throw VirtualizationFailure.invalidTimestamp(table, column.name());
        }
    }

    private static boolean isBinary(int jdbcType) {
        return jdbcType == Types.BINARY || jdbcType == Types.VARBINARY
                || jdbcType == Types.LONGVARBINARY || jdbcType == Types.BLOB;
    }

    private static int portableSqlType(int jdbcType) {
        return switch (jdbcType) {
            case Types.TIME_WITH_TIMEZONE -> Types.TIME;
            case Types.TIMESTAMP_WITH_TIMEZONE -> Types.TIMESTAMP;
            case Types.BLOB -> Types.VARBINARY;
            case Types.CLOB, Types.NCLOB -> Types.VARCHAR;
            default -> jdbcType;
        };
    }

    // ------------------------------------------------------------------ DDL

    String createTableDdl(SnapshotManifest.TableManifest t, SqlDialect dialect) {
        return createTableDdl(t, dialect, null);
    }

    String createTableDdl(SnapshotManifest.TableManifest t, SqlDialect dialect, String schema) {
        StringBuilder sb = new StringBuilder("CREATE TABLE ").append(q(schema, t.name())).append(" (");
        for (int i = 0; i < t.columns().size(); i++) {
            SnapshotManifest.ColumnInfo c = t.columns().get(i);
            if (i > 0) sb.append(", ");
            sb.append(q(c.name())).append(' ').append(columnType(c, dialect));
            if (!c.nullable()) sb.append(" NOT NULL");
        }
        if (!t.primaryKey().isEmpty()) {
            sb.append(", PRIMARY KEY (")
              .append(String.join(", ", t.primaryKey().stream().map(TimeFlowEngine::q).toList()))
              .append(')');
        }
        return sb.append(')').toString();
    }

    List<String> foreignKeyDdl(SnapshotManifest manifest, SqlDialect dialect) {
        return foreignKeyDdl(manifest, dialect, null);
    }

    List<String> foreignKeyDdl(SnapshotManifest manifest, SqlDialect dialect, String schema) {
        Set<String> tables = new HashSet<>();
        manifest.tables().forEach(t -> tables.add(t.name()));
        List<String> out = new ArrayList<>();
        int n = 0;
        for (SnapshotManifest.FkInfo fk : manifest.foreignKeys()) {
            if (!tables.contains(fk.childTable()) || !tables.contains(fk.parentTable())) continue;
            out.add("ALTER TABLE " + q(schema, fk.childTable())
                    + " ADD CONSTRAINT " + q("fk_vdb_" + fk.childTable() + "_" + (++n))
                    + " FOREIGN KEY (" + String.join(", ", fk.childColumns().stream().map(TimeFlowEngine::q).toList())
                    + ") REFERENCES " + q(schema, fk.parentTable())
                    + " (" + String.join(", ", fk.parentColumns().stream().map(TimeFlowEngine::q).toList()) + ")");
        }
        return out;
    }

    private static String normalizedTargetSchema(Connection target, String capturedSchema) {
        if (capturedSchema == null || capturedSchema.isBlank()) return null;
        return io.forgetdm.datasource.DataSourceService.normalizeSchema(target, capturedSchema);
    }

    private static void ensureSchema(Connection target, Statement st, SqlDialect dialect, String schema) throws SQLException {
        if (schema == null || schema.isBlank() || schemaExists(target, schema)) return;
        String sql = switch (dialect) {
            case ORACLE -> null; // Oracle schemas are users; never create an account implicitly.
            default -> "CREATE SCHEMA " + q(schema);
        };
        if (sql == null) {
            throw ApiException.bad("Target Oracle schema " + schema
                    + " does not exist. Create the Oracle user/schema first or use an existing target schema.");
        }
        st.execute(sql);
    }

    private static boolean schemaExists(Connection target, String schema) throws SQLException {
        try (ResultSet rs = target.getMetaData().getSchemas()) {
            while (rs.next()) {
                String physical = rs.getString("TABLE_SCHEM");
                if (physical != null && physical.equalsIgnoreCase(schema)) return true;
            }
        }
        return false;
    }

    /**
     * A provision is successful only when the captured schema and every manifest table
     * are visible through the target driver's metadata. This catches default-schema and
     * identifier-case mistakes before a VDB is advertised as ACTIVE.
     */
    private static void verifyMaterialization(Connection target, SqlDialect dialect,
                                              SnapshotManifest manifest, String schema) throws SQLException {
        if (schema != null && !schema.isBlank() && dialect != SqlDialect.MYSQL && !schemaExists(target, schema)) {
            throw ApiException.bad("Provisioned schema '" + schema + "' is not visible on the target connection");
        }

        Set<String> visible = new HashSet<>();
        DatabaseMetaData metadata = target.getMetaData();
        String catalog = dialect == SqlDialect.MYSQL ? schema : null;
        String schemaPattern = dialect == SqlDialect.MYSQL ? null : schema;
        try (ResultSet rs = metadata.getTables(catalog, schemaPattern, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String table = rs.getString("TABLE_NAME");
                if (table != null) visible.add(table.toLowerCase(Locale.ROOT));
            }
        }

        List<String> missing = manifest.tables().stream()
                .map(SnapshotManifest.TableManifest::name)
                .filter(name -> !visible.contains(name.toLowerCase(Locale.ROOT)))
                .toList();
        if (!missing.isEmpty()) {
            throw ApiException.bad("Provisioned schema '" + String.valueOf(schema)
                    + "' is missing table(s): " + String.join(", ", missing));
        }
        for (SnapshotManifest.TableManifest table : manifest.tables()) {
            try (Statement statement = target.createStatement();
                 ResultSet count = statement.executeQuery("SELECT COUNT(*) FROM " + q(schema, table.name()))) {
                if (!count.next() || count.getLong(1) != table.rowCount())
                    throw ApiException.bad("Restored row count does not match snapshot: " + table.name());
            }
        }
    }

    private static String sqlServerObjectName(String schema, String table) {
        String name = schema == null || schema.isBlank() ? table : schema + "." + table;
        return name.replace("'", "''");
    }

    /** Portable column type rendered for the target dialect. */
    String columnType(SnapshotManifest.ColumnInfo c, SqlDialect d) {
        int size = Math.max(1, Math.min(c.size(), 32_000));
        int precision = Math.max(1, Math.min(c.size(), 38));
        int scale = Math.max(0, Math.min(c.scale(), precision));
        if (isTimestamp(c)) {
            if (hasTimestampZone(c) && supportsTimestampZone(d)) return switch (d) {
                case SQLSERVER -> "DATETIMEOFFSET(7)";
                case POSTGRES -> "TIMESTAMP(6) WITH TIME ZONE";
                default -> "TIMESTAMP(9) WITH TIME ZONE";
            };
            return switch (d) {
                case SQLSERVER -> "DATETIME2(7)";
                case H2, ORACLE -> "TIMESTAMP(9)";
                case MYSQL -> "DATETIME(6)";
                default -> "TIMESTAMP";
            };
        }
        return switch (c.jdbcType()) {
            case Types.CHAR, Types.NCHAR -> charType(d, size);
            case Types.VARCHAR, Types.NVARCHAR -> c.size() <= 0 || c.size() > 32_000 ? textType(d) : varcharType(d, size);
            case Types.LONGVARCHAR, Types.LONGNVARCHAR, Types.CLOB, Types.NCLOB, Types.SQLXML -> textType(d);
            case Types.TINYINT, Types.SMALLINT -> d == SqlDialect.ORACLE ? "NUMBER(5)" : "SMALLINT";
            case Types.INTEGER -> d == SqlDialect.ORACLE ? "NUMBER(10)" : "INTEGER";
            case Types.BIGINT -> d == SqlDialect.ORACLE ? "NUMBER(19)" : "BIGINT";
            case Types.DECIMAL, Types.NUMERIC ->
                    (d == SqlDialect.ORACLE ? "NUMBER(" : "DECIMAL(") + precision + "," + scale + ")";
            case Types.REAL, Types.FLOAT, Types.DOUBLE -> switch (d) {
                case ORACLE -> "BINARY_DOUBLE";
                case SQLSERVER -> "FLOAT";
                default -> "DOUBLE PRECISION";
            };
            case Types.BOOLEAN, Types.BIT -> switch (d) {
                case ORACLE -> "NUMBER(1)";
                case SQLSERVER -> "BIT";
                default -> "BOOLEAN";
            };
            case Types.DATE -> "DATE";
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> d == SqlDialect.ORACLE ? "VARCHAR2(18)" : "TIME";
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> switch (d) {
                case POSTGRES -> "BYTEA";
                case SQLSERVER -> "VARBINARY(MAX)";
                case ORACLE, DB2 -> "BLOB";
                default -> "VARBINARY(" + Math.max(size, 255) + ")";
            };
            default -> varcharType(d, 4000);
        };
    }

    private static String charType(SqlDialect d, int n) {
        return (d == SqlDialect.ORACLE ? "CHAR(" : "CHAR(") + n + ")";
    }

    private static String varcharType(SqlDialect d, int n) {
        return (d == SqlDialect.ORACLE ? "VARCHAR2(" : "VARCHAR(") + n + ")";
    }

    private static String textType(SqlDialect d) {
        return switch (d) {
            case POSTGRES -> "TEXT";
            case SQLSERVER -> "VARCHAR(MAX)";
            case ORACLE, DB2 -> "CLOB";
            default -> "CLOB";
        };
    }

    // ------------------------------------------------------------- metadata

    List<String> userTables(Connection c, String schema) throws SQLException {
        List<String> out = new ArrayList<>();
        try (ResultSet rs = c.getMetaData().getTables(null, schema, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String t = rs.getString("TABLE_NAME");
                if (t == null || SqlDialect.isSystemTable(t)) continue;
                if (t.toLowerCase(Locale.ROOT).startsWith("flyway_")) continue;
                out.add(t);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private List<SnapshotManifest.ColumnInfo> columns(Connection c, String schema, String table) throws SQLException {
        List<SnapshotManifest.ColumnInfo> out = new ArrayList<>();
        try (ResultSet rs = c.getMetaData().getColumns(null, schema, table, "%")) {
            while (rs.next()) {
                out.add(new SnapshotManifest.ColumnInfo(
                        rs.getString("COLUMN_NAME"),
                        rs.getInt("DATA_TYPE"),
                        rs.getString("TYPE_NAME"),
                        rs.getInt("COLUMN_SIZE"),
                        Math.max(0, rs.getInt("DECIMAL_DIGITS")),
                        rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls));
            }
        }
        return out;
    }

    private List<String> primaryKey(Connection c, String schema, String table) throws SQLException {
        TreeMap<Short, String> cols = new TreeMap<>();
        try (ResultSet rs = c.getMetaData().getPrimaryKeys(null, schema, table)) {
            while (rs.next()) cols.put(rs.getShort("KEY_SEQ"), rs.getString("COLUMN_NAME"));
        }
        return new ArrayList<>(cols.values());
    }

    private List<SnapshotManifest.FkInfo> foreignKeys(Connection c, String schema, List<String> tables) throws SQLException {
        List<SnapshotManifest.FkInfo> out = new ArrayList<>();
        for (String table : tables) {
            Map<String, List<String[]>> byFk = new LinkedHashMap<>();
            try (ResultSet rs = c.getMetaData().getImportedKeys(null, schema, table)) {
                while (rs.next()) {
                    String fkName = rs.getString("FK_NAME");
                    byFk.computeIfAbsent(fkName == null ? table + "_" + byFk.size() : fkName, k -> new ArrayList<>())
                        .add(new String[]{rs.getString("FKCOLUMN_NAME"), rs.getString("PKTABLE_NAME"), rs.getString("PKCOLUMN_NAME")});
                }
            }
            for (List<String[]> parts : byFk.values()) {
                if (parts.isEmpty()) continue;
                out.add(new SnapshotManifest.FkInfo(table,
                        parts.stream().map(p -> p[0]).toList(),
                        parts.get(0)[1],
                        parts.stream().map(p -> p[2]).toList()));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- utils

    static String q(String ident) {
        if (ident == null || !ident.matches("[A-Za-z0-9_]+")) throw ApiException.bad("Illegal identifier: " + ident);
        return "\"" + ident + "\"";
    }

    static String q(String schema, String table) {
        return schema == null || schema.isBlank() ? q(table) : q(schema) + "." + q(table);
    }
}
