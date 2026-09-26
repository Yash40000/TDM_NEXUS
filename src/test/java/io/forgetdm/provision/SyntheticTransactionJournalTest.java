package io.forgetdm.provision;

import io.forgetdm.diagnostics.DiagnosticSafety;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The synthetic load transaction log records real commit / rollback outcomes and never SQL or values. */
class SyntheticTransactionJournalTest {

    record Event(String type, String severity, Map<String, Object> context, Throwable failure) { }

    static final class Recorder implements SyntheticTransactionJournal.Sink {
        final List<Event> events = new ArrayList<>();
        @Override public void emit(String type, String severity, Map<String, ?> context, Throwable failure) {
            events.add(new Event(type, severity, new LinkedHashMap<>(context), failure));
        }
        List<Event> of(String type) { return events.stream().filter(e -> e.type().equals(type)).toList(); }
    }

    private static String url() { return "jdbc:h2:mem:journal" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1"; }

    private static void createTable(String url) throws SQLException {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE CUSTOMERS (ID INT PRIMARY KEY, EMAIL VARCHAR(80))");
        }
    }

    private static void insert(Connection c, int from, int to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO CUSTOMERS (ID, EMAIL) VALUES (?, ?)")) {
            for (int i = from; i <= to; i++) { ps.setInt(1, i); ps.setString(2, "person" + i + "@example.com"); ps.addBatch(); }
            ps.executeBatch();
        }
    }

    private static long count(String url) throws SQLException {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM CUSTOMERS")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void commitsAreLoggedPerTableWithTheRowsEachTransactionAdded() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "Core.PUBLIC", null);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            insert(c, 1, 3);
            journal.rowsWritten("CUSTOMERS", 3);
            c.commit();
            insert(c, 4, 5);
            journal.rowsWritten("CUSTOMERS", 5);
            c.commit();
        }
        assertEquals("H2", log.of("TARGET_CONNECTED").get(0).context().get("engine"));
        List<Event> commits = log.of("TRANSACTION_COMMITTED");
        assertEquals(2, commits.size(), log.events.toString());
        assertEquals(3L, commits.get(0).context().get("rowsCommitted"));
        assertEquals(1, commits.get(0).context().get("commit"));
        assertEquals(2L, commits.get(1).context().get("rowsCommitted"));
        assertEquals(5L, commits.get(1).context().get("rowsWritten"));
        assertEquals("CUSTOMERS", commits.get(1).context().get("table"));
        assertEquals("Core.PUBLIC", commits.get(1).context().get("target"));
        Event released = log.of("TARGET_RELEASED").get(0);
        assertEquals(5L, released.context().get("rowsCommitted"));
        assertEquals(2, released.context().get("commit"));
        assertTrue(log.of("TRANSACTION_ROLLED_BACK").isEmpty());
        assertEquals(5, count(url));
    }

    @Test
    void closingWithUncommittedRowsRollsThemBackAndSaysSo() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "Core.PUBLIC", 3);
        Connection c = journal.wrap(DriverManager.getConnection(url));
        c.setAutoCommit(false);
        insert(c, 1, 4);
        journal.rowsWritten("CUSTOMERS", 4);
        c.commit();
        insert(c, 5, 7);
        journal.rowsWritten("CUSTOMERS", 7);
        c.close();   // e.g. the load threw and try-with-resources closed the connection

        Event rolled = log.of("TRANSACTION_ROLLED_BACK").get(0);
        assertEquals("ROLLED_BACK_ON_CLOSE", rolled.context().get("outcome"));
        assertEquals(3L, rolled.context().get("rowsRolledBack"));
        assertEquals(3, rolled.context().get("chunk"));
        assertEquals("WARN", rolled.severity());
        assertEquals(4, count(url), "the logged outcome is the real outcome");
        assertEquals(4L, log.of("TARGET_RELEASED").get(0).context().get("rowsCommitted"));
    }

    @Test
    void explicitRollbackIsLoggedButSavepointRetriesAreNot() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "t", null);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            insert(c, 1, 2);
            Savepoint sp = c.setSavepoint();
            insert(c, 3, 3);
            c.rollback(sp);                   // row-level reject retry
            journal.rowsWritten("CUSTOMERS", 2);
            assertTrue(log.of("TRANSACTION_ROLLED_BACK").isEmpty());
            c.rollback();
        }
        Event rolled = log.of("TRANSACTION_ROLLED_BACK").get(0);
        assertEquals("ROLLED_BACK", rolled.context().get("outcome"));
        assertEquals(2L, rolled.context().get("rowsRolledBack"));
        assertEquals(1, log.of("TRANSACTION_ROLLED_BACK").size(), "close after rollback has nothing left to undo");
        assertEquals(0, count(url));
    }

    @Test
    void rejectedRowsMakeTheCommitAWarning() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "t", null);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            insert(c, 1, 9);
            journal.rowRejected("CUSTOMERS");
            journal.rowsWritten("CUSTOMERS", 9);
            c.commit();
        }
        Event commit = log.of("TRANSACTION_COMMITTED").get(0);
        assertEquals("WARN", commit.severity());
        assertEquals(1L, commit.context().get("rowsRejected"));
        assertEquals(9L, commit.context().get("rowsCommitted"));
    }

    @Test
    void preparationStatementsAreLoggedByOperationAndTableNeverBySql() throws Exception {
        String url = url(); createTable(url);
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            st.execute("INSERT INTO CUSTOMERS VALUES (1, 'secret.person@example.com'), (2, 'x@example.com')");
        }
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "t", null);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM \"PUBLIC\".\"CUSTOMERS\" WHERE EMAIL = 'secret.person@example.com'");
                assertSame(c, st.getConnection(), "commits through the statement stay journaled");
                assertThrows(SQLException.class, () -> st.execute("DROP TABLE PUBLIC.MISSING_TABLE"));
            }
            c.commit();
        }
        Event delete = log.of("TARGET_STATEMENT").get(0);
        assertEquals("DELETE", delete.context().get("operation"));
        assertEquals("CUSTOMERS", delete.context().get("table"));
        assertEquals(1L, delete.context().get("rowsWritten"));
        Event failed = log.of("TARGET_STATEMENT_FAILED").get(0);
        assertEquals("DROP TABLE", failed.context().get("operation"));
        assertEquals("MISSING_TABLE", failed.context().get("table"));
        assertNotNull(failed.failure());
        Event prep = log.of("TRANSACTION_COMMITTED").get(0);
        assertEquals("TARGET_PREPARATION", prep.context().get("phase"));
        for (Event e : log.events) {
            String text = e.context().toString();
            assertFalse(text.contains("secret.person"), text);
            assertFalse(text.toUpperCase().contains("WHERE"), text);
            // Every key the journal writes survives the diagnostics allow-list.
            assertEquals(e.context().keySet(), DiagnosticSafety.context(e.context()).keySet(), e.type());
        }
    }

    @Test
    void smallCommitIntervalsAreSummarisedWithoutLosingRows() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "t", null, Long.MAX_VALUE);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            for (int i = 1; i <= 60; i++) {
                insert(c, i, i);
                journal.rowsWritten("CUSTOMERS", i);
                c.commit();
            }
        }
        List<Event> commits = log.of("TRANSACTION_COMMITTED");
        assertEquals(SyntheticTransactionJournal.DETAILED_COMMITS + 1, commits.size(), "20 detailed, then one summary");
        Event summary = commits.get(commits.size() - 1);
        assertEquals(40, summary.context().get("commits"));
        assertEquals(60, summary.context().get("commit"));
        assertEquals(40L, summary.context().get("rowsCommitted"));
        long total = commits.stream().mapToLong(e -> ((Number) e.context().get("rowsCommitted")).longValue()).sum();
        assertEquals(60L, total);
        assertEquals(60, count(url));
    }

    @Test
    void aTableThatFinishesClosesItsSummaryAtTheNextTablesCommit() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "t", null, Long.MAX_VALUE);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            for (int i = 1; i <= 25; i++) { journal.rowsWritten("PARENT", i); c.commit(); }
            journal.rowsWritten("CHILD", 7);
            c.commit();
        }
        List<Event> parent = log.of("TRANSACTION_COMMITTED").stream().filter(e -> "PARENT".equals(e.context().get("table"))).toList();
        Event last = parent.get(parent.size() - 1);
        assertEquals(5, last.context().get("commits"));
        assertEquals(25, last.context().get("commit"));
        Event child = log.of("TRANSACTION_COMMITTED").stream().filter(e -> "CHILD".equals(e.context().get("table"))).findFirst().orElseThrow();
        assertEquals(7L, child.context().get("rowsCommitted"));
        assertTrue(log.events.indexOf(last) < log.events.indexOf(child), "parent summary precedes the child commit");
    }

    @Test
    void externalLoaderTablesAreReportedByTheLoaderNotByConnectionCommits() throws Exception {
        String url = url(); createTable(url);
        Recorder log = new Recorder();
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal(log, "t", null);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            SyntheticTransactionJournal.of(c).externalTable("CUSTOMERS");
            journal.rowsWritten("CUSTOMERS", 1000);       // staging progress, not target rows
            c.commit();
            SyntheticTransactionJournal.of(c).externalLoad("CUSTOMERS", "ORACLE_SQLLDR", 1000, 2, true);
        }
        assertTrue(log.of("TRANSACTION_COMMITTED").isEmpty(), log.events.toString());
        Event load = log.of("EXTERNAL_LOAD_COMMITTED").get(0);
        assertEquals(1000L, load.context().get("rowsCommitted"));
        assertEquals(2L, load.context().get("rowsRejected"));
        assertEquals("ORACLE_SQLLDR", load.context().get("loaderStrategy"));
        assertEquals(1000L, log.of("TARGET_RELEASED").get(0).context().get("rowsCommitted"));
    }

    @Test
    void disabledJournalLeavesTheConnectionUntouched() throws Exception {
        try (Connection raw = DriverManager.getConnection(url())) {
            assertSame(raw, SyntheticTransactionJournal.DISABLED.wrap(raw));
            assertSame(SyntheticTransactionJournal.DISABLED, SyntheticTransactionJournal.of(raw));
        }
        assertEquals("CUSTOMERS, ORDERS", SyntheticTransactionJournal.tableNames("\"PUBLIC\".\"CUSTOMERS\", [dbo].[ORDERS]"));
    }

    @Test
    void aFailingSinkNeverBreaksTheLoad() throws Exception {
        String url = url(); createTable(url);
        SyntheticTransactionJournal journal = new SyntheticTransactionJournal((t, s, c, f) -> { throw new IllegalStateException("store down"); }, "t", null);
        try (Connection c = journal.wrap(DriverManager.getConnection(url))) {
            c.setAutoCommit(false);
            insert(c, 1, 2);
            journal.rowsWritten("CUSTOMERS", 2);
            c.commit();
        }
        assertEquals(2, count(url));
    }
}
