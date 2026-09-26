package io.forgetdm.subset;

import io.forgetdm.core.JdbcKeyBinder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.Collection;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A session-scoped temporary table holding a large set of key values, so a query can use
 * {@code column IN (SELECT fdm_k FROM <temp>)} instead of thousands of bound IN-lists.
 *
 * <p>The table is created with the exact type of the column it will be compared with
 * ({@code CREATE ... AS SELECT column FROM table WHERE 1=0}), filled with batched inserts and dropped on
 * {@link #close()}. It is used only above {@link #threshold()} keys. Any failure while setting it up (missing
 * privilege, no user temporary tablespace on Db2, an Oracle release without private temporary tables, an
 * unsupported engine) returns {@code null} and the caller keeps its IN-list path; a transaction in progress is
 * rolled back to a savepoint first so the connection stays usable.</p>
 *
 * <p>Supported: PostgreSQL, H2, SQL Server ({@code #temp}), MySQL/MariaDB ({@code TEMPORARY}), Oracle 18c+
 * (private temporary table), Db2 LUW and z/OS ({@code DECLARE GLOBAL TEMPORARY TABLE}).</p>
 *
 * <p>Environment: {@code FORGETDM_KEY_TEMP_TABLE_THRESHOLD} (default 20000 keys, 0 disables) and
 * {@code FORGETDM_KEY_TEMP_TABLE=false} to disable.</p>
 */
public final class KeyTempTable implements AutoCloseable {

    public static final String KEY_COLUMN = "fdm_k";
    private static final int DEFAULT_THRESHOLD = 20_000;
    private static final int INSERT_BATCH = 5_000;
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final Connection connection;
    private final String name;
    private final String dropSql;

    private KeyTempTable(Connection connection, String name, String dropSql) {
        this.connection = connection;
        this.name = name;
        this.dropSql = dropSql;
    }

    /** Keys above this count use a temp table; 0 means never. */
    public static int threshold() {
        String enabled = System.getenv("FORGETDM_KEY_TEMP_TABLE");
        if (enabled != null && "false".equalsIgnoreCase(enabled.trim())) return 0;
        String property = System.getProperty("forgetdm.keyTempTableThreshold");
        String value = property != null ? property : System.getenv("FORGETDM_KEY_TEMP_TABLE_THRESHOLD");
        try {
            return value == null || value.isBlank() ? DEFAULT_THRESHOLD : Math.max(0, Integer.parseInt(value.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_THRESHOLD;
        }
    }

    /** True when {@code keyCount} should use a temp table under the given threshold. */
    public static boolean worthIt(int keyCount, int threshold) {
        return threshold > 0 && keyCount > threshold;
    }

    /** Sub-query to use on the right of {@code IN}: {@code (SELECT fdm_k FROM <temp>)}. */
    public String inSubquery() {
        return "(SELECT " + KEY_COLUMN + " FROM " + name + ")";
    }

    public String name() {
        return name;
    }

    /**
     * Create and fill a temp table typed like {@code sourceSchema.sourceTable.sourceColumn}.
     *
     * @param quotedSource  the already-quoted source table reference, for example {@code "public"."orders"}
     * @param quotedColumn  the already-quoted source column
     * @param keyType       key type from {@link JdbcKeyBinder#column}, used to bind the inserted values
     * @return the table, or null when the engine or the session cannot provide one
     */
    public static KeyTempTable open(Connection connection, String quotedSource, String quotedColumn,
                                    JdbcKeyBinder.KeyType keyType, Collection<String> keys) {
        if (connection == null || keys == null || keys.isEmpty() || keyType == null) return null;
        String product;
        try {
            product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        } catch (SQLException e) {
            return null;
        }
        long n = SEQUENCE.incrementAndGet();
        String base = "fdm_keys_" + n;
        String select = "SELECT " + quotedColumn + " AS " + KEY_COLUMN + " FROM " + quotedSource + " WHERE 1=0";
        String name;
        String create;
        String drop;
        if (product.contains("postgres")) {
            name = base;
            create = "CREATE TEMPORARY TABLE " + name + " AS " + select;
            drop = "DROP TABLE IF EXISTS " + name;
        } else if (product.contains("h2")) {
            name = base;
            create = "CREATE LOCAL TEMPORARY TABLE " + name + " AS " + select;
            drop = "DROP TABLE IF EXISTS " + name;
        } else if (product.contains("microsoft") || product.contains("sql server")) {
            name = "#" + base;
            // An expression stops SELECT INTO from copying an IDENTITY property onto the key column.
            create = "SELECT ISNULL(" + quotedColumn + ", " + quotedColumn + ") AS " + KEY_COLUMN + " INTO " + name
                    + " FROM " + quotedSource + " WHERE 1=0";
            drop = "DROP TABLE " + name;
        } else if (product.contains("mysql") || product.contains("mariadb")) {
            name = base;
            create = "CREATE TEMPORARY TABLE " + name + " AS " + select;
            drop = "DROP TEMPORARY TABLE IF EXISTS " + name;
        } else if (product.contains("oracle")) {
            name = "ORA$PTT_" + base.toUpperCase(Locale.ROOT);
            create = "CREATE PRIVATE TEMPORARY TABLE " + name + " ON COMMIT PRESERVE DEFINITION AS " + select;
            drop = "DROP TABLE " + name;
        } else if (product.contains("db2")) {
            name = "SESSION." + base.toUpperCase(Locale.ROOT);
            create = "DECLARE GLOBAL TEMPORARY TABLE " + name + " AS (SELECT " + quotedColumn + " AS " + KEY_COLUMN
                    + " FROM " + quotedSource + ") DEFINITION ONLY ON COMMIT PRESERVE ROWS NOT LOGGED";
            drop = "DROP TABLE " + name;
        } else {
            return null;
        }

        Savepoint savepoint = null;
        try {
            if (!connection.getAutoCommit()) savepoint = connection.setSavepoint();
        } catch (SQLException e) {
            return null;
        }
        try {
            try (Statement st = connection.createStatement()) {
                st.execute(create);
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + name + " (" + KEY_COLUMN + ") VALUES (?)")) {
                int pending = 0;
                for (String key : keys) {
                    JdbcKeyBinder.bind(insert, 1, key, keyType);
                    insert.addBatch();
                    if (++pending == INSERT_BATCH) {
                        insert.executeBatch();
                        pending = 0;
                    }
                }
                if (pending > 0) insert.executeBatch();
            }
            if (product.contains("postgres")) {
                // Autovacuum never analyzes temporary tables; without statistics the planner guesses badly.
                try (Statement st = connection.createStatement()) {
                    st.execute("ANALYZE " + name);
                }
            }
            if (savepoint != null) {
                try { connection.releaseSavepoint(savepoint); } catch (SQLException ignored) { /* optional */ }
            }
            return new KeyTempTable(connection, name, drop);
        } catch (SQLException | RuntimeException failure) {
            try {
                if (savepoint != null) connection.rollback(savepoint);
            } catch (SQLException ignored) {
                // The caller's own error handling covers a connection that cannot roll back.
            }
            try (Statement st = connection.createStatement()) {
                st.execute(drop);
            } catch (SQLException ignored) {
                // Nothing was created, or the session will discard it.
            }
            return null;
        }
    }

    /** Drop the table. Failures are ignored: a session temp table disappears with the session anyway. */
    @Override
    public void close() {
        try (Statement st = connection.createStatement()) {
            st.execute(dropSql);
        } catch (SQLException ignored) {
            // Session-scoped; nothing else to clean up.
        }
    }
}
