package io.forgetdm.discovery;

import io.forgetdm.datasource.SqlDialect;

import java.io.Reader;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads the values discovery classifies.
 * <p>
 * Values are non-null and, where the engine supports it, random: ORDER BY a random function for
 * tables the catalog says are small, a TABLESAMPLE/SAMPLE clause for large ones. The first rows a
 * database returns are usually the oldest or a single load batch, which is the least representative
 * part of the table. When the catalog has no row estimate (no statistics, a view) or the random query
 * fails, the sampler falls back to the first non-null rows and says so in {@link Sample#method()}.
 * <p>
 * Random sampling SQL is exercised on H2 and PostgreSQL in tests. The Oracle, SQL Server, MySQL and
 * Db2 forms follow each engine's documented syntax but are not covered by automated tests here; any
 * error falls back to first rows rather than failing the scan.
 * <p>
 * A column that cannot be read at all returns an error instead of an empty list, so the scan can
 * report it as not scanned rather than as not PII.
 */
final class DiscoverySampler {
    /** Up to this many rows (catalog estimate) a full random ordering is cheap enough. */
    static final long RANDOM_ORDER_ROW_LIMIT = 50_000;
    static final int MAX_CELL_CHARS = 262_144;

    enum Method { RANDOM, FIRST_ROWS, NOT_SAMPLED }

    record Sample(List<String> values, Method method, String error) {
        static Sample failed(String error) { return new Sample(List.of(), Method.NOT_SAMPLED, error); }
        boolean readable() { return error == null; }
    }

    private DiscoverySampler() {}

    static String quoteIdent(SqlDialect dialect, String ident) {
        if (ident == null || ident.isEmpty() || ident.indexOf('\0') >= 0) throw new IllegalArgumentException("Illegal identifier");
        if (dialect == SqlDialect.MYSQL) return "`" + ident.replace("`", "``") + "`";
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    static String qualified(SqlDialect dialect, String schema, String table) {
        return schema == null || schema.isBlank() ? quoteIdent(dialect, table)
                : quoteIdent(dialect, schema) + "." + quoteIdent(dialect, table);
    }

    /** Catalog row estimate, or null when the catalog has none (no statistics, views, unsupported engine). */
    static Long estimateRows(Connection c, SqlDialect dialect, String schema, String table) {
        String sql;
        switch (dialect) {
            case POSTGRES -> sql = "SELECT c.reltuples FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                    + " WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('r','m','p')";
            case ORACLE -> sql = "SELECT num_rows FROM all_tables WHERE owner = ? AND table_name = ?";
            case SQLSERVER -> sql = "SELECT SUM(p.rows) FROM sys.partitions p JOIN sys.tables t ON t.object_id = p.object_id"
                    + " JOIN sys.schemas s ON s.schema_id = t.schema_id WHERE s.name = ? AND t.name = ? AND p.index_id IN (0, 1)";
            case MYSQL -> sql = "SELECT table_rows FROM information_schema.tables WHERE table_schema = ? AND table_name = ?"
                    + " AND table_type = 'BASE TABLE'";
            case DB2 -> sql = "SELECT card FROM syscat.tables WHERE tabschema = ? AND tabname = ?";
            case H2 -> sql = null;
            default -> { return null; }
        }
        try {
            return guarded(c, () -> {
                if (sql == null) {
                    // H2 is used for demos and tests only; an exact count is cheap there.
                    try (Statement st = c.createStatement();
                         ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + qualified(dialect, schema, table))) {
                        return rs.next() ? rs.getLong(1) : null;
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, schema == null ? "" : schema);
                    ps.setString(2, table);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return null;
                        double n = rs.getDouble(1);
                        return rs.wasNull() || n <= 0 ? null : (long) n;
                    }
                }
            });
        } catch (SQLException e) {
            return null;
        }
    }

    static Sample sample(Connection c, SqlDialect dialect, String schema, String table, String column,
                         int rows, Long estimatedRows) {
        int n = Math.max(1, rows);
        String col;
        String from;
        try {
            col = quoteIdent(dialect, column);
            from = qualified(dialect, schema, table);
        } catch (IllegalArgumentException e) {
            return Sample.failed("identifier cannot be quoted");
        }
        String random = estimatedRows == null ? null : randomSql(dialect, col, from, n, estimatedRows);
        String lastError = null;
        Sample randomSample = null;
        if (random != null) {
            try {
                randomSample = new Sample(read(c, random, n), Method.RANDOM, null);
                // A TABLESAMPLE fraction on a sparse column can come back nearly empty; first rows then
                // describe the column better than a handful of random ones.
                if (randomSample.values().size() * 4 >= n || estimatedRows <= RANDOM_ORDER_ROW_LIMIT) return randomSample;
            } catch (SQLException e) {
                lastError = describe(e);
            }
        }
        for (String sql : List.of(
                limitSql(dialect, "SELECT " + col + " FROM " + from + " WHERE " + col + " IS NOT NULL", n),
                limitSql(dialect, "SELECT " + col + " FROM " + from, n))) {
            try {
                List<String> values = read(c, sql, n);
                if (randomSample != null && randomSample.values().size() >= values.size()) return randomSample;
                return new Sample(values, Method.FIRST_ROWS, null);
            } catch (SQLException e) {
                lastError = describe(e);
            }
        }
        if (randomSample != null) return randomSample;
        return Sample.failed(lastError == null ? "column could not be read" : lastError);
    }

    static String randomSql(SqlDialect dialect, String col, String from, int n, long estimatedRows) {
        boolean small = estimatedRows <= RANDOM_ORDER_ROW_LIMIT;
        // Ask for about five times the rows needed so nulls and an unlucky draw still leave enough.
        double percent = Math.min(99.0, Math.max(0.0001, 100.0 * n * 5 / Math.max(1, estimatedRows)));
        String pct = String.format(Locale.ROOT, "%.4f", percent);
        String notNull = col + " IS NOT NULL";
        return switch (dialect) {
            case POSTGRES -> small
                    ? "SELECT " + col + " FROM " + from + " WHERE " + notNull + " ORDER BY random() LIMIT " + n
                    : "SELECT " + col + " FROM " + from + " TABLESAMPLE BERNOULLI (" + pct + ") WHERE " + notNull + " LIMIT " + n;
            case H2 -> "SELECT " + col + " FROM " + from + " WHERE " + notNull + " ORDER BY RAND() LIMIT " + n;
            case ORACLE -> small
                    ? "SELECT v FROM (SELECT " + col + " v FROM " + from + " WHERE " + notNull
                      + " ORDER BY DBMS_RANDOM.VALUE) WHERE ROWNUM <= " + n
                    : "SELECT " + col + " FROM " + from + " SAMPLE (" + pct + ") WHERE " + notNull + " AND ROWNUM <= " + n;
            case SQLSERVER -> small
                    ? "SELECT TOP (" + n + ") " + col + " FROM " + from + " WHERE " + notNull + " ORDER BY NEWID()"
                    : "SELECT TOP (" + n + ") " + col + " FROM " + from + " TABLESAMPLE (" + pct + " PERCENT) WHERE " + notNull;
            case MYSQL -> small
                    ? "SELECT " + col + " FROM " + from + " WHERE " + notNull + " ORDER BY RAND() LIMIT " + n
                    : "SELECT " + col + " FROM " + from + " WHERE " + notNull + " AND RAND() < "
                      + String.format(Locale.ROOT, "%.6f", percent / 100.0) + " LIMIT " + n;
            case DB2 -> small
                    ? "SELECT " + col + " FROM " + from + " WHERE " + notNull + " ORDER BY RAND() FETCH FIRST " + n + " ROWS ONLY"
                    : "SELECT " + col + " FROM " + from + " TABLESAMPLE BERNOULLI (" + pct + ") WHERE " + notNull
                      + " FETCH FIRST " + n + " ROWS ONLY";
            default -> null;
        };
    }

    /** First-rows SQL; the row cap is also enforced with setMaxRows for engines without a LIMIT form. */
    static String limitSql(SqlDialect dialect, String select, int n) {
        return switch (dialect) {
            case POSTGRES, H2, MYSQL -> select + " LIMIT " + n;
            case DB2 -> select + " FETCH FIRST " + n + " ROWS ONLY";
            default -> select;
        };
    }

    private static List<String> read(Connection c, String sql, int n) throws SQLException {
        return guarded(c, () -> {
            List<String> out = new ArrayList<>();
            try (Statement st = c.createStatement()) {
                st.setMaxRows(n);
                try (ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next() && out.size() < n) out.add(readCellBounded(rs));
                }
            }
            return out;
        });
    }

    interface SqlWork<T> { T run() throws SQLException; }

    /**
     * Runs one statement so that its failure cannot poison the caller's transaction. PostgreSQL aborts
     * the whole transaction after any error; a savepoint confines the damage to this statement.
     */
    static <T> T guarded(Connection c, SqlWork<T> work) throws SQLException {
        if (c.getAutoCommit()) return work.run();
        Savepoint sp = c.setSavepoint();
        try {
            T result = work.run();
            c.releaseSavepoint(sp);
            return result;
        } catch (SQLException | RuntimeException e) {
            try { c.rollback(sp); } catch (SQLException ignored) { }
            throw e;
        }
    }

    static String readCellBounded(ResultSet rs) throws SQLException {
        Reader reader = null;
        try {
            reader = rs.getCharacterStream(1);
            if (reader == null) return null;
            StringBuilder out = new StringBuilder(4_096);
            char[] buffer = new char[4_096];
            int read;
            while (out.length() < MAX_CELL_CHARS
                    && (read = reader.read(buffer, 0, Math.min(buffer.length, MAX_CELL_CHARS - out.length()))) >= 0) {
                out.append(buffer, 0, read);
            }
            return out.toString();
        } catch (java.io.IOException | SQLException streamFailure) {
            String value = rs.getString(1);
            return value == null || value.length() <= MAX_CELL_CHARS ? value : value.substring(0, MAX_CELL_CHARS);
        } finally {
            if (reader != null) try { reader.close(); } catch (Exception ignored) { }
        }
    }

    /** Engine error without values: the SQLState and the first line of the message, capped. */
    static String describe(SQLException e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        int nl = message.indexOf('\n');
        if (nl > 0) message = message.substring(0, nl);
        if (message.length() > 200) message = message.substring(0, 200);
        return (e.getSQLState() == null ? "" : "SQLState " + e.getSQLState() + ": ") + message;
    }
}
