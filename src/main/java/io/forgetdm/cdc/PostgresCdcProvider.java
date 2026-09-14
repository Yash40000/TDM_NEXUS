package io.forgetdm.cdc;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import org.postgresql.PGConnection;
import org.postgresql.PGProperty;
import org.postgresql.replication.LogSequenceNumber;
import org.postgresql.replication.PGReplicationStream;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * True CDC for PostgreSQL via logical replication.
 *
 * Uses a logical replication slot with the built-in {@code test_decoding} output plugin
 * (present on every stock Postgres, so no server-side extension is required). Each poll
 * resumes from the last confirmed LSN, decodes only the WAL records written since then,
 * returns a complete-commit boundary. The stream is acknowledged only after the caller
 * durably commits its buffer/checkpoint; failed persistence leaves WAL retained. No table
 * is re-read — only rows actually changed are emitted.
 */
@Component
public class PostgresCdcProvider implements CdcProvider {

    @Override
    public boolean supports(DataSourceEntity ds) {
        String url = ds.getJdbcUrl() == null ? "" : ds.getJdbcUrl().toLowerCase(Locale.ROOT);
        String kind = ds.getKind() == null ? "" : ds.getKind().toLowerCase(Locale.ROOT);
        return url.startsWith("jdbc:postgresql:") || kind.contains("postgres");
    }

    @Override
    public String mechanism() { return "PostgreSQL logical replication (test_decoding)"; }

    @Override
    public String pluginName() { return "test_decoding"; }

    // ------------------------------------------------------------------ preflight

    @Override
    public Preflight preflight(DataSourceEntity ds) {
        List<String> messages = new ArrayList<>();
        String walLevel = "unknown";
        boolean privileged = false;
        try (Connection c = openNormal(ds)) {
            walLevel = scalar(c, "SHOW wal_level");
            if (!"logical".equalsIgnoreCase(walLevel)) {
                messages.add("wal_level is '" + walLevel + "'. Set 'wal_level = logical' in postgresql.conf "
                        + "(or 'ALTER SYSTEM SET wal_level = logical;') and restart the server.");
            }
            String priv = scalar(c, "SELECT (rolsuper OR rolreplication)::text FROM pg_roles WHERE rolname = current_user");
            privileged = "true".equalsIgnoreCase(priv);
            if (!privileged) {
                messages.add("Role '" + ds.getUsername() + "' lacks REPLICATION. Grant it: "
                        + "'ALTER ROLE " + safeIdent(ds.getUsername()) + " WITH REPLICATION;'.");
            }
            int maxSlots = intScalar(c, "SHOW max_replication_slots");
            int usedSlots = intScalar(c, "SELECT count(*) FROM pg_replication_slots");
            if (maxSlots > 0 && usedSlots >= maxSlots) {
                messages.add("All " + maxSlots + " replication slots are in use. Raise max_replication_slots "
                        + "or drop an unused slot.");
            }
            // Replication connections must be permitted in pg_hba.conf; surface a hint proactively.
            messages.add("Ensure pg_hba.conf permits replication connections for this user/host "
                    + "(a 'replication' database entry).");
        } catch (Exception e) {
            throw ApiException.bad("CDC preflight failed: " + rootMessage(e));
        }
        boolean ok = "logical".equalsIgnoreCase(walLevel) && privileged;
        return new Preflight(ok, walLevel, privileged, messages);
    }

    @Override
    public String currentLogPosition(DataSourceEntity ds) {
        try (Connection c = openNormal(ds)) {
            return scalar(c, "SELECT pg_current_wal_lsn()::text");
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Long lag(DataSourceEntity ds, String confirmedPosition) {
        if (confirmedPosition == null || confirmedPosition.isBlank()) return null;
        try (Connection c = openNormal(ds); PreparedStatement ps =
                c.prepareStatement("SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), ?::pg_lsn)")) {
            ps.setString(1, confirmedPosition);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public String lagUnit() { return "bytes"; }

    // ------------------------------------------------------------------ slot mgmt

    @Override
    public SlotInfo createSlot(DataSourceEntity ds, String slotName) {
        try (Connection c = openNormal(ds)) {
            SlotInfo existing = readSlot(c, slotName);
            if (existing != null) return existing;
        } catch (Exception e) {
            throw ApiException.bad("Cannot inspect replication slots: " + rootMessage(e));
        }
        // Create on a replication connection, then read back the durable LSNs.
        try (Connection repl = openReplication(ds)) {
            PGConnection pg = repl.unwrap(PGConnection.class);
            pg.getReplicationAPI()
                    .createReplicationSlot()
                    .logical()
                    .withSlotName(slotName)
                    .withOutputPlugin("test_decoding")
                    .make();
        } catch (Exception e) {
            throw ApiException.bad("Failed to create replication slot '" + slotName + "': " + rootMessage(e));
        }
        try (Connection c = openNormal(ds)) {
            SlotInfo info = readSlot(c, slotName);
            if (info == null) throw ApiException.bad("Slot '" + slotName + "' was created but could not be read back.");
            return info;
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Cannot read new slot: " + rootMessage(e)); }
    }

    @Override
    public void dropSlot(DataSourceEntity ds, String slotName) {
        try (Connection c = openNormal(ds)) {
            // Terminate any walsender still holding the slot so the drop cannot fail as "in use".
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT pg_terminate_backend(active_pid) FROM pg_replication_slots "
                            + "WHERE slot_name = ? AND active_pid IS NOT NULL")) {
                ps.setString(1, slotName);
                ps.execute();
            } catch (Exception ignored) { /* best effort */ }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots WHERE slot_name = ?")) {
                ps.setString(1, slotName);
                ps.execute();
            }
        } catch (Exception e) {
            throw ApiException.bad("Failed to drop replication slot '" + slotName + "': " + rootMessage(e));
        }
    }

    // ------------------------------------------------------------------ poll

    @Override
    public PollResult poll(DataSourceEntity ds, CdcCaptureEntity capture, int maxChanges, long budgetMillis) {
        String slot = capture.getSlotName();
        Map<String, List<String>> pkCache = new LinkedHashMap<>();
        List<DecodedChange> out = new ArrayList<>();
        List<DecodedChange> transaction = new ArrayList<>();
        boolean reachedEnd = false;
        Connection repl = null;
        PGReplicationStream stream = null;

        try {
            LogSequenceNumber start = parseLsn(capture.getConfirmedLsn());
            if (start == null) {
                throw ApiException.bad("The stored PostgreSQL CDC checkpoint is missing or invalid; polling cannot safely resume");
            }
            validateResumePoint(ds, capture, start);
            repl = openReplication(ds);
            PGConnection pg = repl.unwrap(PGConnection.class);
            var builder = pg.getReplicationAPI().replicationStream().logical()
                    .withSlotName(slot)
                    .withSlotOption("include-xids", true)
                    .withSlotOption("skip-empty-xacts", true)
                    .withAutomaticFlush(false)
                    .withStatusInterval(10, TimeUnit.SECONDS);
            builder = builder.withStartPosition(start);

            stream = builder.start();
            long deadline = System.currentTimeMillis() + Math.max(250, budgetMillis);
            LogSequenceNumber committed = start;
            Long curXid = null;
            long ordinal = 0;
            long transactionStarted = 0;
            long transactionBytes = 0;

            boolean inTransaction = false;
            boolean stopAfterCommit = false;
            while ((!stopAfterCommit && out.size() < maxChanges && System.currentTimeMillis() < deadline)
                    || inTransaction) {
                if (inTransaction && monotonicMillis() - transactionStarted > maximumTransactionMillis()) {
                    throw ApiException.bad("PostgreSQL CDC transaction exceeded the 60-second capture safety window; checkpoint retained. Use a bounded transaction or a qualified streaming adapter.");
                }
                ByteBuffer buf = stream.readPending();
                if (buf == null) {
                    reachedEnd = true;
                    if (!out.isEmpty() && !inTransaction) break;
                    Thread.sleep(20);
                    continue;
                }
                reachedEnd = false;
                transactionBytes = Math.addExact(transactionBytes, buf.remaining());
                if (transactionBytes > maximumTransactionBytes()) {
                    throw ApiException.bad("PostgreSQL CDC transaction exceeded the 16 MiB capture safety limit; checkpoint retained. Use a bounded transaction or a qualified streaming adapter.");
                }
                String line = decode(buf);
                LogSequenceNumber lsn = stream.getLastReceiveLSN();
                if (line.startsWith("BEGIN")) {
                    if (inTransaction) throw ApiException.bad("Nested PostgreSQL CDC transaction envelope; checkpoint retained");
                    curXid = tailLong(line);
                    if (curXid == null) throw ApiException.bad("PostgreSQL CDC transaction has no valid identity; checkpoint retained");
                    inTransaction = true;
                    transactionStarted = monotonicMillis();
                    transactionBytes = buf.remaining();
                    ordinal = 0;
                    transaction.clear();
                    continue;
                }
                if (line.startsWith("COMMIT")) {
                    if (!inTransaction || !java.util.Objects.equals(curXid, tailLong(line)) || lsn == null) {
                        throw ApiException.bad("Incomplete PostgreSQL CDC transaction envelope; checkpoint retained");
                    }
                    // Servers may replay a previously acknowledged transaction after reconnect.
                    // Its complete commit boundary, not row values, proves it is already durable.
                    if (start == null || lsn.compareTo(start) > 0) out.addAll(transaction);
                    if (committed == null || lsn.compareTo(committed) > 0) committed = lsn;
                    transaction.clear();
                    transactionBytes = 0;
                    curXid = null;
                    inTransaction = false;
                    stopAfterCommit = out.size() >= maxChanges || System.currentTimeMillis() >= deadline;
                    if (stopAfterCommit) break;
                    continue;
                }

                DecodedChange ch = parseChangeLine(line);
                if (ch == null) {
                    if (line.startsWith("table ")) {
                        throw ApiException.bad("Unsupported PostgreSQL CDC row operation or encoding; checkpoint retained for review");
                    }
                    continue;
                }
                if (!inTransaction || curXid == null || lsn == null) {
                    throw ApiException.bad("PostgreSQL CDC row is outside a complete transaction envelope; checkpoint retained");
                }
                ch.lsn = lsn == null ? null : lsn.asString();
                ch.xid = curXid;
                ch.eventKey = lsn.asString() + ":" + curXid + ":" + (++ordinal);
                if (ch.values.isEmpty()) throw ApiException.bad("PostgreSQL CDC row has no decodable values; checkpoint retained for review");
                attachPk(ch, pkCache, ds);
                if (!ch.oldKey.isEmpty()) {
                    if (ch.pk.isEmpty()) throw ApiException.bad("Cannot validate the old/new PostgreSQL CDC key. Restore primary-key metadata visibility before retrying; checkpoint retained.");
                    for (Map.Entry<String, String> key : ch.pk.entrySet()) {
                        if (!ch.oldKey.containsKey(key.getKey()) || !java.util.Objects.equals(ch.oldKey.get(key.getKey()), key.getValue())) {
                            throw ApiException.bad("Primary-key-changing PostgreSQL CDC updates are not supported by this replay path. Use a new consistent baseline or a key-change-capable adapter; checkpoint retained.");
                        }
                    }
                }
                transaction.add(ch);
                if (transaction.size() > maximumTransactionChanges()) {
                    throw ApiException.bad("PostgreSQL CDC transaction exceeded the 100,000-event safety limit; checkpoint retained. Use a bounded transaction or a qualified streaming adapter.");
                }
                if (out.size() + transaction.size() >= maxChanges || System.currentTimeMillis() >= deadline) stopAfterCommit = true;
            }

            if (inTransaction) throw ApiException.bad("PostgreSQL CDC transaction was not complete; checkpoint retained");
            PGReplicationStream ownedStream = stream;
            Connection ownedConnection = repl;
            LogSequenceNumber durableBoundary = committed;
            return new PollResult(out, committed == null ? capture.getConfirmedLsn() : committed.asString(), reachedEnd,
                    () -> acknowledge(ownedStream, durableBoundary),
                    () -> closePollResources(ownedStream, ownedConnection));
        } catch (ApiException e) {
            closeAfterFailure(stream, repl, e);
            throw e;
        } catch (Exception e) {
            closeAfterFailure(stream, repl, e);
            throw ApiException.bad("CDC poll failed for slot '" + slot + "': " + rootMessage(e));
        }
    }

    // Hard limits are fail-closed: an oversized/incomplete envelope is never partly committed or acknowledged.
    int maximumTransactionChanges() { return 100_000; }
    long maximumTransactionBytes() { return 16L * 1024 * 1024; }
    long maximumTransactionMillis() { return 60_000; }
    long monotonicMillis() { return System.nanoTime() / 1_000_000; }

    private void validateResumePoint(DataSourceEntity ds, CdcCaptureEntity capture, LogSequenceNumber durable) throws Exception {
        // START_REPLICATION begins at max(requested, server-confirmed). A previously premature
        // acknowledgement must not silently conceal a gap in the application buffer on upgrade.
        try (Connection connection = openNormal(ds); PreparedStatement query = connection.prepareStatement(
                "SELECT plugin, database = current_database(), confirmed_flush_lsn::text FROM pg_replication_slots WHERE slot_name = ?")) {
            query.setString(1, capture.getSlotName());
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) throw ApiException.bad("PostgreSQL CDC slot is missing; establish a new consistent baseline before resuming capture");
                if (!"test_decoding".equals(rows.getString(1)) || !rows.getBoolean(2)) {
                    throw ApiException.bad("PostgreSQL CDC slot plugin/database differs from this capture; checkpoint retained for review");
                }
                LogSequenceNumber source = parseLsn(rows.getString(3));
                if (source == null || source.compareTo(durable) > 0) {
                    throw ApiException.bad("PostgreSQL CDC source acknowledgement is ahead of or incompatible with the durable buffer checkpoint. History may be missing; establish a new consistent baseline instead of silently skipping changes.");
                }
            }
        }
    }

    private static void acknowledge(PGReplicationStream stream, LogSequenceNumber committed) {
        if (committed == null) return;
        try {
            stream.setAppliedLSN(committed);
            stream.setFlushedLSN(committed);
            stream.forceUpdateStatus();
        } catch (Exception e) {
            throw ApiException.bad("CDC changes are durable, but PostgreSQL acknowledgement failed; retry from the stored checkpoint");
        }
    }

    private static void closePollResources(PGReplicationStream stream, Connection connection) {
        Exception failure = null;
        try { if (stream != null) stream.close(); } catch (Exception e) { failure = e; }
        try { if (connection != null) connection.close(); } catch (Exception e) {
            if (failure == null) failure = e; else failure.addSuppressed(e);
        }
        if (failure != null) throw ApiException.bad("Could not close PostgreSQL CDC poll resources");
    }

    private static void closeAfterFailure(PGReplicationStream stream, Connection connection, Exception original) {
        try { closePollResources(stream, connection); } catch (RuntimeException closeFailure) { original.addSuppressed(closeFailure); }
    }

    // ------------------------------------------------------------------ connections

    Connection openNormal(DataSourceEntity ds) throws Exception {
        Properties p = credentials(ds);
        return DriverManager.getConnection(ds.getJdbcUrl(), p);
    }

    Connection openReplication(DataSourceEntity ds) throws Exception {
        Properties p = credentials(ds);
        PGProperty.REPLICATION.set(p, "database");
        PGProperty.ASSUME_MIN_SERVER_VERSION.set(p, "9.4");
        PGProperty.PREFER_QUERY_MODE.set(p, "simple");
        return DriverManager.getConnection(ds.getJdbcUrl(), p);
    }

    private Properties credentials(DataSourceEntity ds) {
        Properties p = new Properties();
        if (ds.getUsername() != null) p.setProperty("user", ds.getUsername());
        if (ds.getPassword() != null) p.setProperty("password", ds.getPassword());
        return p;
    }

    // ------------------------------------------------------------------ slot readback

    private SlotInfo readSlot(Connection c, String slotName) throws Exception {
        String sql = "SELECT restart_lsn::text, confirmed_flush_lsn::text FROM pg_replication_slots WHERE slot_name = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, slotName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new SlotInfo(slotName, rs.getString(1), rs.getString(2));
            }
        }
    }

    // ------------------------------------------------------------------ PK lookup

    private void attachPk(DecodedChange ch, Map<String, List<String>> cache, DataSourceEntity ds) {
        String key = ch.schema + "." + ch.table;
        List<String> pk = cache.computeIfAbsent(key, k -> loadPk(ds, ch.schema, ch.table));
        for (String col : pk) {
            if (ch.values.containsKey(col)) ch.pk.put(col, ch.values.get(col));
        }
    }

    private List<String> loadPk(DataSourceEntity ds, String schema, String table) {
        List<String> pk = new ArrayList<>();
        String sql = "SELECT a.attname FROM pg_index i "
                + "JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey) "
                + "WHERE i.indrelid = (quote_ident(?) || '.' || quote_ident(?))::regclass AND i.indisprimary "
                + "ORDER BY array_position(i.indkey, a.attnum)";
        try (Connection c = openNormal(ds); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) pk.add(rs.getString(1));
            }
        } catch (Exception ignored) { /* PK is best-effort */ }
        return pk;
    }

    // ------------------------------------------------------------------ test_decoding parsing

    /**
     * Parse a single test_decoding row line into a change. Returns null for lines that are
     * not row changes. Handles default and FULL replica identity (old-key / new-tuple).
     *
     * Examples:
     *   table public.accounts: INSERT: id[integer]:5 name[character varying]:'John'
     *   table public.accounts: UPDATE: id[integer]:5 name[character varying]:'Jane'
     *   table public.accounts: DELETE: id[integer]:5
     *   table public.accounts: UPDATE: old-key: id[integer]:5 new-tuple: id[integer]:5 name[...]:'Jane'
     */
    static DecodedChange parseChangeLine(String line) {
        if (line == null || !line.startsWith("table ")) return null;
        String rest = line.substring("table ".length());
        int nameEnd = topLevelIndex(rest, ": ");
        if (nameEnd < 0) return null;
        String qualified = rest.substring(0, nameEnd).trim();
        String after = rest.substring(nameEnd + 2);
        int opEnd = after.indexOf(':');
        if (opEnd < 0) return null;
        String opWord = after.substring(0, opEnd).trim().toUpperCase(Locale.ROOT);
        String body = after.substring(opEnd + 1).trim();

        DecodedChange ch = new DecodedChange();
        String[] st = splitQualified(qualified);
        ch.schema = st[0];
        ch.table = st[1];
        ch.op = switch (opWord) {
            case "INSERT" -> "I";
            case "UPDATE" -> "U";
            case "DELETE" -> "D";
            default -> null;
        };
        if (ch.op == null) return null;

        // FULL replica identity splits old-key / new-tuple.
        int nt = "U".equals(ch.op) ? tupleMarkerIndex(body, "new-tuple:") : -1;
        if (nt >= 0) {
            String before = body.substring(0, nt).trim();
            if (before.startsWith("old-key:")) ch.oldKey = parseTuples(before.substring("old-key:".length()).trim());
            body = body.substring(nt + "new-tuple:".length()).trim();
        } else if (body.startsWith("old-key:")) {
            body = body.substring("old-key:".length()).trim();
        }
        ch.values = parseTuples(body);
        return ch;
    }

    /** Envelope tokens inside quoted user values are data, never decoding instructions. */
    private static int tupleMarkerIndex(String text, String marker) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    if (i + 1 < text.length() && text.charAt(i + 1) == quote) i++;
                    else quote = 0;
                }
            } else if (ch == '\'' || ch == '"') quote = ch;
            else if ((i == 0 || Character.isWhitespace(text.charAt(i - 1))) && text.startsWith(marker, i)) return i;
        }
        return -1;
    }

    /** Split "schema.table" honoring double-quoted identifiers. */
    static String[] splitQualified(String q) {
        int dot = topLevelIndex(q, ".");
        String schema = dot < 0 ? "public" : q.substring(0, dot);
        String table = dot < 0 ? q : q.substring(dot + 1);
        return new String[]{ unquoteIdent(schema), unquoteIdent(table) };
    }

    static String unquoteIdent(String s) {
        s = s.trim();
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return s;
    }

    /** Index of {@code token} in {@code s} ignoring occurrences inside double quotes. */
    static int topLevelIndex(String s, String token) {
        boolean inQuote = false;
        for (int i = 0; i + token.length() <= s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inQuote = !inQuote;
            if (!inQuote && s.startsWith(token, i)) return i;
        }
        return -1;
    }

    /**
     * Parse {@code col[type]:value col2[type]:value} tuples. Values may be single-quoted
     * strings (with '' escaping) or bare tokens (numbers, booleans, or the literal null).
     */
    static Map<String, String> parseTuples(String s) {
        Map<String, String> out = new LinkedHashMap<>();
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && s.charAt(i) == ' ') i++;
            if (i >= n) break;

            // column name (possibly double-quoted), terminated by '['
            StringBuilder name = new StringBuilder();
            if (s.charAt(i) == '"') {
                i++;
                while (i < n) {
                    char c = s.charAt(i++);
                    if (c == '"') { if (i < n && s.charAt(i) == '"') { name.append('"'); i++; } else break; }
                    else name.append(c);
                }
            } else {
                while (i < n && s.charAt(i) != '[') name.append(s.charAt(i++));
            }
            if (i >= n || s.charAt(i) != '[') break;
            // type: read to matching ']'
            i++; // skip '['
            int depth = 1;
            while (i < n && depth > 0) {
                char c = s.charAt(i++);
                if (c == '[') depth++;
                else if (c == ']') depth--;
            }
            if (i >= n || s.charAt(i) != ':') break;
            i++; // skip ':'

            // value: quoted string or bare token
            String value;
            if (i < n && s.charAt(i) == '\'') {
                i++;
                StringBuilder v = new StringBuilder();
                while (i < n) {
                    char c = s.charAt(i++);
                    if (c == '\'') { if (i < n && s.charAt(i) == '\'') { v.append('\''); i++; } else break; }
                    else v.append(c);
                }
                value = v.toString();
            } else {
                StringBuilder v = new StringBuilder();
                while (i < n && s.charAt(i) != ' ') v.append(s.charAt(i++));
                String bare = v.toString();
                value = "null".equals(bare) ? null : bare;
            }
            out.put(name.toString().trim(), value);
        }
        return out;
    }

    // ------------------------------------------------------------------ small helpers

    private static String decode(ByteBuffer buf) {
        return StandardCharsets.UTF_8.decode(buf.asReadOnlyBuffer()).toString();
    }

    private static LogSequenceNumber parseLsn(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            LogSequenceNumber lsn = LogSequenceNumber.valueOf(s.trim());
            return lsn == LogSequenceNumber.INVALID_LSN ? null : lsn;
        } catch (Exception e) { return null; }
    }

    private static Long tailLong(String line) {
        int sp = line.lastIndexOf(' ');
        if (sp < 0) return null;
        try { return Long.parseLong(line.substring(sp + 1).trim()); } catch (Exception e) { return null; }
    }

    private static String scalar(Connection c, String sql) throws Exception {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static int intScalar(Connection c, String sql) {
        try { String v = scalar(c, sql); return v == null ? 0 : Integer.parseInt(v.trim()); }
        catch (Exception e) { return 0; }
    }

    private static String safeIdent(String s) {
        return s == null ? "<user>" : s.replaceAll("[^A-Za-z0-9_]", "");
    }

    private static String rootMessage(Throwable e) {
        Throwable r = e;
        while (r.getCause() != null && r.getCause() != r) r = r.getCause();
        return r.getMessage() == null ? r.toString() : r.getMessage();
    }
}
