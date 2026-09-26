package io.forgetdm.provision;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Transaction log for one synthetic load connection.
 *
 * <p>The target connection is wrapped so that every {@code commit()} and {@code rollback()} is
 * recorded with the rows each table gained in that transaction, the rows rejected by
 * continue-on-error, and the transaction duration. Target preparation statements issued through
 * {@code createStatement()} (TRUNCATE, DELETE, DROP, CREATE, ALTER) are recorded by operation and
 * table only. SQL text, bind values and generated data are never recorded.
 *
 * <p>Row counts come from the loader's own progress reports ({@link #rowsWritten}), which every
 * load path makes after a batch has executed, so the wrapper adds no cost to statement binding.
 * Closing the connection with uncommitted work rolls it back explicitly, so the logged outcome
 * is the real outcome on every driver (some drivers would otherwise commit on close).
 *
 * <p>The first {@value #DETAILED_COMMITS} commits of a connection are logged one by one. After that,
 * checkpoint commits of a table are summarised at most every {@value #SUMMARY_SECONDS} seconds (and when
 * the table finishes), so a small commit interval cannot flood the log or slow the load. Commits
 * with rejected rows, rollbacks and failures are always logged immediately.
 *
 * <p>Logging is best-effort: a failure to record never changes the load.
 */
final class SyntheticTransactionJournal {

    /** Where events go; implementations must not throw. */
    @FunctionalInterface
    interface Sink {
        void emit(String type, String severity, Map<String, ?> context, Throwable failure);
    }

    static final SyntheticTransactionJournal DISABLED = new SyntheticTransactionJournal(null, "", null);

    private static final Pattern STATEMENT = Pattern.compile(
            "^\\s*(TRUNCATE(?:\\s+TABLE)?|DELETE\\s+FROM|DROP\\s+TABLE(?:\\s+IF\\s+EXISTS)?|CREATE\\s+TABLE(?:\\s+IF\\s+NOT\\s+EXISTS)?|ALTER\\s+TABLE)\\s+([^\\s(;]+(?:\\s*,\\s*[^\\s(;]+)*)",
            Pattern.CASE_INSENSITIVE);

    static final int DETAILED_COMMITS = 20;
    static final int SUMMARY_SECONDS = 10;

    private final Sink sink;
    private final String target;
    private final Integer chunk;
    private final Map<String, Counter> counters = new LinkedHashMap<>();
    private final Set<String> external = new HashSet<>();
    private long transactionStarted = System.nanoTime();
    private int commits;
    private long rowsCommitted;
    private boolean statementsInTransaction;
    private long lastLogged = System.nanoTime();
    private final long summaryNanos;

    private static final class Counter {
        final String table;
        long base, lastSeen, committed, rejected, rejectedCommitted;
        // Commits not yet written to the log (summarised checkpoints).
        int pendingCommits, lastCommit;
        long pendingRows, pendingRejected, pendingElapsedMs;
        Counter(String table) { this.table = table; }
        long written() { return base + lastSeen; }
    }

    SyntheticTransactionJournal(Sink sink, String target, Integer chunk) {
        this(sink, target, chunk, SUMMARY_SECONDS * 1_000_000_000L);
    }

    SyntheticTransactionJournal(Sink sink, String target, Integer chunk, long summaryNanos) {
        this.sink = sink;
        this.target = target == null ? "" : target;
        this.chunk = chunk;
        this.summaryNanos = Math.max(0, summaryNanos);
    }

    boolean enabled() { return sink != null; }

    /** The journal behind a connection returned by {@link #wrap}, or {@link #DISABLED}. */
    static SyntheticTransactionJournal of(Connection connection) {
        if (connection != null && Proxy.isProxyClass(connection.getClass())
                && Proxy.getInvocationHandler(connection) instanceof ConnectionHandler handler) {
            return handler.journal;
        }
        return DISABLED;
    }

    Connection wrap(Connection raw) {
        if (!enabled() || raw == null) return raw;
        Map<String, Object> context = base();
        try { context.put("engine", raw.getMetaData().getDatabaseProductName()); } catch (SQLException | RuntimeException ignored) { }
        emit("TARGET_CONNECTED", "INFO", context, null);
        transactionStarted = System.nanoTime();
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                new ConnectionHandler(raw, this));
    }

    /** Cumulative rows written to {@code table} by the current load call on this connection. */
    synchronized void rowsWritten(String table, long tableRowsDone) {
        if (!enabled() || table == null || external.contains(key(table))) return;
        try {
            Counter counter = counters.computeIfAbsent(key(table), k -> new Counter(table));
            if (tableRowsDone < counter.lastSeen) counter.base += counter.lastSeen;   // a new pass over the same table
            counter.lastSeen = Math.max(0, tableRowsDone);
        } catch (RuntimeException ignored) { }
    }

    synchronized void rowRejected(String table) {
        if (!enabled() || table == null) return;
        try { counters.computeIfAbsent(key(table), k -> new Counter(table)).rejected++; } catch (RuntimeException ignored) { }
    }

    /** Rows of this table are staged for an external loader, not written through this connection. */
    synchronized void externalTable(String table) {
        if (enabled() && table != null) external.add(key(table));
    }

    synchronized void externalLoad(String table, String loader, long rows, long rejected, boolean success) {
        if (!enabled()) return;
        flushAll();
        Map<String, Object> context = base();
        context.put("table", table);
        context.put("loaderStrategy", loader);
        context.put(success ? "rowsCommitted" : "rowsRolledBack", rows);
        if (rejected > 0) context.put("rowsRejected", rejected);
        context.put("outcome", success ? "COMMITTED_BY_LOADER" : "FAILED");
        emit(success ? "EXTERNAL_LOAD_COMMITTED" : "EXTERNAL_LOAD_FAILED", success ? "INFO" : "ERROR", context, null);
        if (success) rowsCommitted += rows;
    }

    // ------------------------------------------------------------------------ transaction events

    private synchronized void committed() {
        long now = System.nanoTime();
        long elapsed = (now - transactionStarted) / 1_000_000;
        int number = commits + 1;
        boolean rows = false, rejects = false;
        Set<Counter> touched = new HashSet<>();
        for (Counter counter : counters.values()) {
            long delta = counter.written() - counter.committed;
            long rejected = counter.rejected - counter.rejectedCommitted;
            if (delta <= 0 && rejected <= 0) continue;
            rows = true;
            rejects |= rejected > 0;
            touched.add(counter);
            counter.pendingCommits++;
            counter.lastCommit = number;
            counter.pendingRows += Math.max(0, delta);
            counter.pendingRejected += Math.max(0, rejected);
            counter.pendingElapsedMs += elapsed;
            counter.committed = counter.written();
            counter.rejectedCommitted = counter.rejected;
            rowsCommitted += Math.max(0, delta);
        }
        if (rows || statementsInTransaction) commits = number;
        // A table that received nothing in this commit has finished: close its summary now.
        for (Counter counter : counters.values()) if (!touched.contains(counter)) flush(counter);
        if (rows && (number <= DETAILED_COMMITS || rejects || now - lastLogged >= summaryNanos)) {
            for (Counter counter : touched) flush(counter);
            lastLogged = now;
        }
        if (!rows && statementsInTransaction) {
            Map<String, Object> context = base();
            context.put("commit", number);
            context.put("phase", "TARGET_PREPARATION");
            context.put("rowsCommitted", 0);
            context.put("elapsedMs", elapsed);
            emit("TRANSACTION_COMMITTED", "INFO", context, null);
        }
        statementsInTransaction = false;
        transactionStarted = System.nanoTime();
    }

    /** Write the commits of one table that have not been logged yet as a single event. */
    private void flush(Counter counter) {
        if (counter.pendingCommits == 0) return;
        Map<String, Object> context = base();
        context.put("commit", counter.lastCommit);
        if (counter.pendingCommits > 1) context.put("commits", counter.pendingCommits);
        context.put("table", counter.table);
        context.put("rowsCommitted", counter.pendingRows);
        context.put("rowsWritten", counter.written());
        if (counter.pendingRejected > 0) context.put("rowsRejected", counter.pendingRejected);
        context.put("elapsedMs", counter.pendingElapsedMs);
        emit("TRANSACTION_COMMITTED", counter.pendingRejected > 0 ? "WARN" : "INFO", context, null);
        counter.pendingCommits = 0;
        counter.pendingRows = 0;
        counter.pendingRejected = 0;
        counter.pendingElapsedMs = 0;
    }

    private void flushAll() {
        for (Counter counter : counters.values()) flush(counter);
    }

    private synchronized void rolledBack(String outcome, Throwable failure) {
        flushAll();
        long elapsed = (System.nanoTime() - transactionStarted) / 1_000_000;
        boolean rows = false;
        for (Counter counter : counters.values()) {
            long delta = counter.written() - counter.committed;
            if (delta <= 0) continue;
            rows = true;
            Map<String, Object> context = base();
            context.put("commit", commits + 1);
            context.put("table", counter.table);
            context.put("rowsRolledBack", delta);
            context.put("outcome", outcome);
            context.put("elapsedMs", elapsed);
            emit("TRANSACTION_ROLLED_BACK", "WARN", context, failure);
            counter.committed = counter.written();
            counter.rejectedCommitted = counter.rejected;
        }
        if (!rows) {
            Map<String, Object> context = base();
            context.put("commit", commits + 1);
            context.put("rowsRolledBack", 0);
            context.put("outcome", outcome);
            context.put("elapsedMs", elapsed);
            emit("TRANSACTION_ROLLED_BACK", "WARN", context, failure);
        }
        statementsInTransaction = false;
        transactionStarted = System.nanoTime();
    }

    private synchronized boolean hasUncommittedWork() {
        if (statementsInTransaction) return true;
        for (Counter counter : counters.values()) if (counter.written() > counter.committed) return true;
        return false;
    }

    private synchronized void released() {
        flushAll();
        Map<String, Object> context = base();
        context.put("commit", commits);
        context.put("rowsCommitted", rowsCommitted);
        emit("TARGET_RELEASED", "INFO", context, null);
    }

    private synchronized void statement(String sql, long affected, Throwable failure) {
        Matcher matcher = STATEMENT.matcher(sql == null ? "" : sql);
        if (!matcher.find()) return;
        String operation = matcher.group(1).toUpperCase(Locale.ROOT).replaceAll("\\s+", " ")
                .replace(" IF NOT EXISTS", "").replace(" IF EXISTS", "").replace(" FROM", "");
        if (operation.equals("TRUNCATE TABLE")) operation = "TRUNCATE";
        Map<String, Object> context = base();
        context.put("operation", operation);
        context.put("table", tableNames(matcher.group(2)));
        if (affected >= 0 && operation.equals("DELETE")) context.put("rowsWritten", affected);
        if (failure == null) statementsInTransaction = true;
        emit(failure == null ? "TARGET_STATEMENT" : "TARGET_STATEMENT_FAILED", failure == null ? "INFO" : "WARN", context, failure);
    }

    /** Object names only: quotes, brackets and schema prefixes are removed. */
    static String tableNames(String list) {
        StringBuilder out = new StringBuilder();
        for (String name : list.split(",")) {
            String cleaned = name.trim().replaceAll("[\"`\\[\\]]", "");
            int dot = cleaned.lastIndexOf('.');
            if (dot >= 0) cleaned = cleaned.substring(dot + 1);
            if (cleaned.isEmpty()) continue;
            if (out.length() > 0) out.append(", ");
            out.append(cleaned);
        }
        return out.toString();
    }

    private Map<String, Object> base() {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("target", target);
        if (chunk != null) context.put("chunk", chunk);
        return context;
    }

    private void emit(String type, String severity, Map<String, ?> context, Throwable failure) {
        try { sink.emit(type, severity, context, failure); } catch (RuntimeException ignored) { }
    }

    private static String key(String table) { return table.toLowerCase(Locale.ROOT); }

    // -------------------------------------------------------------------------------- proxies

    private static final class ConnectionHandler implements InvocationHandler {
        private final Connection raw;
        private final SyntheticTransactionJournal journal;
        private boolean closed;

        ConnectionHandler(Connection raw, SyntheticTransactionJournal journal) {
            this.raw = raw;
            this.journal = journal;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "commit" -> {
                    Object result = call(method, args);
                    journal.committed();
                    return result;
                }
                case "rollback" -> {
                    if (args != null && args.length > 0) return call(method, args);   // savepoint: row-level reject retry
                    Object result = call(method, args);
                    journal.rolledBack("ROLLED_BACK", null);
                    return result;
                }
                case "close" -> {
                    if (closed) return null;
                    closed = true;
                    try {
                        if (!raw.isClosed() && !raw.getAutoCommit() && journal.hasUncommittedWork()) {
                            raw.rollback();
                            journal.rolledBack("ROLLED_BACK_ON_CLOSE", null);
                        }
                    } catch (SQLException e) {
                        journal.rolledBack("UNKNOWN_ON_CLOSE", e);
                    }
                    journal.released();
                    return call(method, args);
                }
                case "createStatement" -> {
                    Statement statement = (Statement) call(method, args);
                    return Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[]{Statement.class},
                            new StatementHandler(statement, journal, (Connection) proxy));
                }
                case "equals" -> { return proxy == args[0]; }
                case "hashCode" -> { return System.identityHashCode(proxy); }
                case "toString" -> { return "Journaled(" + raw + ")"; }
                default -> { return call(method, args); }
            }
        }

        private Object call(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(raw, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    private static final class StatementHandler implements InvocationHandler {
        private final Statement raw;
        private final SyntheticTransactionJournal journal;
        private final Connection connection;

        StatementHandler(Statement raw, SyntheticTransactionJournal journal, Connection connection) {
            this.raw = raw;
            this.journal = journal;
            this.connection = connection;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            boolean withSql = args != null && args.length > 0 && args[0] instanceof String
                    && (name.equals("execute") || name.equals("executeUpdate") || name.equals("executeLargeUpdate"));
            if (name.equals("equals")) return proxy == args[0];
            if (name.equals("hashCode")) return System.identityHashCode(proxy);
            if (name.equals("getConnection")) return connection;   // commits through the statement stay journaled
            try {
                Object result = method.invoke(raw, args);
                if (withSql) {
                    long affected = result instanceof Integer i ? i : result instanceof Long l ? l : -1;
                    try { journal.statement((String) args[0], affected, null); } catch (RuntimeException ignored) { }
                }
                return result;
            } catch (InvocationTargetException e) {
                if (withSql) {
                    try { journal.statement((String) args[0], -1, e.getCause()); } catch (RuntimeException ignored) { }
                }
                throw e.getCause();
            }
        }
    }
}
