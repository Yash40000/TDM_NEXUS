package io.forgetdm.core.temenos;

import org.w3c.dom.*;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/**
 * INSERT-only delivery of reviewed masked XML to an existing, empty clone.
 * This is NOT a Temenos application loader or application/COB certification.
 * The caller must persist an immutable plan and mark it RUNNING before load(),
 * and must reconcile that exact plan after any uncertain outcome.
 */
public final class TemenosTargetLoader {
    public record TargetTable(String application, String schema, String table, String key, String payload) {}
    public record Preflight(boolean ready, String engine, Map<String,Integer> counts,
                            List<String> checks, String fingerprint) {}
    public record DeliveryResult(String status, Map<String,Integer> counts, List<String> checks, String message) {}
    private record Column(String name, String type, int chars, int bytes, String semantics,
                          boolean nullable, String defaultValue, boolean generated, boolean identity,
                          boolean hidden, boolean system) {}
    private record Shape(TargetTable table, Column key, Column payload, List<Column> columns) {}
    private record Plan(String engine, List<Shape> shapes, Map<String,List<TemenosWorkspace.Output>> rows,
                        Map<String,Integer> counts, String fingerprint) {}
    private TemenosTargetLoader() {}

    /** Metadata only: no target payload is read and no DDL/DML is issued. */
    public static Preflight inspect(Connection connection, List<TargetTable> targets,
                                    List<TemenosWorkspace.Output> records) throws Exception {
        Plan plan = plan(connection, targets, records);
        return new Preflight(true, plan.engine(), plan.counts(), List.of(
            "EXISTING_BASE_TABLES", "TEXTUAL_UNIQUE_KEYS", "KEY_AND_XML_CAPACITY_CHECKED",
            "NO_ENABLED_USER_TRIGGERS", "NO_HIDDEN_REQUIRED_COLUMNS",
            "EMPTY_TARGETS_RECHECKED_UNDER_LOCK_AT_LOAD", "NOT_TEMENOS_APPLICATION_CERTIFIED"), plan.fingerprint());
    }

    public static DeliveryResult load(Connection connection, List<TargetTable> targets,
                                      List<TemenosWorkspace.Output> records) throws Exception {
        return load(connection, targets, records, inspect(connection, targets, records).fingerprint());
    }

    public static DeliveryResult load(Connection connection, List<TargetTable> targets,
                                      List<TemenosWorkspace.Output> records, String expectedFingerprint) throws Exception {
        requireIdle(connection);
        if (expectedFingerprint == null || expectedFingerprint.isBlank())
            throw new IllegalArgumentException("A reviewed target fingerprint is required");
        Plan initial = plan(connection, targets, records);
        requireFingerprint(initial, expectedFingerprint);
        int isolation = connection.getTransactionIsolation();
        boolean started = false, commitAttempted = false;
        try {
            connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            connection.setAutoCommit(false); started = true;
            lock(connection, initial);
            Plan plan = plan(connection, targets, records); // Recheck metadata after DDL-blocking locks.
            requireFingerprint(plan, expectedFingerprint);
            for (Shape shape : plan.shapes()) {
                if (count(connection, shape.table()) != 0)
                    throw new IllegalArgumentException("Target is not empty; reconcile a previous attempt or choose a new clone");
            }
            for (Shape shape : plan.shapes()) insert(connection, plan.engine(), shape, plan.rows().get(shape.table().application()));
            if (!matches(connection, plan))
                throw new IllegalArgumentException("Target read-back differs from the frozen masked output");
            commitAttempted = true;
            connection.commit();
            restore(connection, isolation);
            return result("COMMITTED", plan, "All rows, keys and XML were verified before one target transaction committed");
        } catch (Exception failure) {
            if (commitAttempted) {
                // Never switch auto-commit on or submit another INSERT. The commit may have succeeded.
                closeUncertain(connection);
                return result("COMMIT_UNCERTAIN", initial,
                    "Commit acknowledgement was not received. Reconcile this exact frozen plan using a new connection before retrying");
            }
            if (started) {
                try { connection.rollback(); }
                catch (Exception rollbackFailure) {
                    closeUncertain(connection);
                    return result("COMMIT_UNCERTAIN", initial,
                        "Rollback could not be confirmed. Reconcile this exact frozen plan using a new connection before retrying");
                }
                restore(connection, isolation);
            }
            return result("ROLLED_BACK", initial, safeFailure(failure));
        }
    }

    /** No row modifications; exact snapshot reconciliation, never an implicit retry. */
    public static DeliveryResult recover(Connection connection, List<TargetTable> targets,
                                         List<TemenosWorkspace.Output> records) throws Exception {
        return recover(connection, targets, records, null);
    }

    public static DeliveryResult recover(Connection connection, List<TargetTable> targets,
                                         List<TemenosWorkspace.Output> records, String expectedFingerprint) throws Exception {
        requireIdle(connection);
        Plan initial = plan(connection, targets, records);
        if (expectedFingerprint != null) requireFingerprint(initial, expectedFingerprint);
        int isolation = connection.getTransactionIsolation();
        try {
            connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            connection.setAutoCommit(false);
            lock(connection, initial);
            Plan plan = plan(connection, targets, records);
            if (expectedFingerprint != null) requireFingerprint(plan, expectedFingerprint);
            boolean empty = true;
            for (Shape shape : plan.shapes()) empty &= count(connection, shape.table()) == 0;
            String status = matches(connection, plan) ? "RECONCILED" : empty ? "SAFE_TO_RETRY" : "BLOCKED";
            connection.rollback(); // Release locks; recovery never commits or writes rows.
            restore(connection, isolation);
            return result(status, plan, switch (status) {
                case "RECONCILED" -> "Every frozen key and canonical XML payload matches, with no extra rows";
                case "SAFE_TO_RETRY" -> "All target tables are empty; a separate explicit retry may be requested";
                default -> "Partial, extra or conflicting rows exist. No automatic retry or repair is permitted";
            });
        } catch (Exception failure) {
            try { connection.rollback(); restore(connection, isolation); }
            catch (Exception ignored) { closeUncertain(connection); }
            return result("BLOCKED", initial, "Recovery could not prove an exact or empty clone; no retry is permitted");
        }
    }

    /** Additional defence; orchestration must also compare saved source/target connection identities. */
    public static void requireSameKeys(List<TemenosWorkspace.Output> before, List<TemenosWorkspace.Output> after) {
        Set<List<String>> oldKeys = new HashSet<>(), newKeys = new HashSet<>();
        for (var row : before) if (!oldKeys.add(List.of(row.table(), row.recid()))) throw new IllegalArgumentException("Duplicate baseline key");
        for (var row : after) if (!newKeys.add(List.of(row.table(), row.recid()))) throw new IllegalArgumentException("Duplicate replacement key");
        if (!oldKeys.equals(newKeys)) throw new IllegalArgumentException("Refresh/rewind currently requires the identical application/record key set. No implicit row deletion, insertion or re-keying is permitted");
    }

    /** Compare-and-update XML only. Never deletes rows, changes keys or touches extra columns. */
    public static DeliveryResult refresh(Connection c, List<TargetTable> targets, List<TemenosWorkspace.Output> before,
                                         List<TemenosWorkspace.Output> after, String fingerprint, boolean reconcileOnly) throws Exception {
        requireIdle(c); requireSameKeys(before, after);
        Plan oldPlan = plan(c, targets, before), nextPlan = plan(c, targets, after);
        requireFingerprint(oldPlan, fingerprint); requireFingerprint(nextPlan, fingerprint);
        int isolation = c.getTransactionIsolation(); boolean started = false, committing = false;
        try {
            c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE); c.setAutoCommit(false); started = true;
            lock(c, nextPlan);
            oldPlan = plan(c, targets, before); nextPlan = plan(c, targets, after);
            requireFingerprint(oldPlan, fingerprint); requireFingerprint(nextPlan, fingerprint);
            if (reconcileOnly) {
                String status = matches(c, nextPlan) ? "RECONCILED" : matches(c, oldPlan) ? "SAFE_TO_RETRY" : "BLOCKED";
                c.rollback(); restore(c, isolation);
                return refreshResult(status, nextPlan, status.equals("BLOCKED") ? "Target matches neither frozen state. No repair or replay is permitted" : "Exact frozen target state established; no rows modified");
            }
            if (!matches(c, oldPlan)) throw new IllegalArgumentException("Target drift: current rows/keys/XML differ from the verified baseline. No overwrite is permitted");
            for (Shape shape : nextPlan.shapes()) {
                TargetTable t = shape.table();
                String expression = shape.payload().type().equals("XMLTYPE") ? "XMLTYPE(?)" : shape.payload().type().equals("XML") ? "XMLPARSE(DOCUMENT ?)" : "?";
                try (var statement = c.prepareStatement("UPDATE " + table(t) + " SET " + q(t.payload()) + "=" + expression + " WHERE " + q(t.key()) + "=?")) {
                    statement.setQueryTimeout(60);
                    for (var row : nextPlan.rows().get(t.application())) {
                        if (Set.of("CLOB", "XMLTYPE").contains(shape.payload().type())) statement.setClob(1, new java.io.StringReader(row.maskedXml()));
                        else if (shape.payload().type().equals("NCLOB")) statement.setNClob(1, new java.io.StringReader(row.maskedXml()));
                        else statement.setString(1, row.maskedXml());
                        statement.setString(2, row.recid());
                        if (statement.executeUpdate() != 1) throw new SQLException("Refresh must update exactly one existing key");
                    }
                }
            }
            if (!matches(c, nextPlan)) throw new IllegalArgumentException("Refresh read-back differs from the frozen desired state");
            committing = true; c.commit(); restore(c, isolation);
            return refreshResult("COMMITTED", nextPlan, "XML updated and read-back verified in one transaction; record keys were preserved");
        } catch (Exception failure) {
            if (committing) { closeUncertain(c); return refreshResult("COMMIT_UNCERTAIN", nextPlan, "Commit acknowledgement missing. Reconcile the two frozen states before retrying"); }
            if (started) {
                try { c.rollback(); restore(c, isolation); }
                catch (Exception rollbackFailure) { closeUncertain(c); return refreshResult("COMMIT_UNCERTAIN", nextPlan, "Rollback could not be confirmed. Reconcile before retrying"); }
            }
            return refreshResult(reconcileOnly ? "BLOCKED" : "ROLLED_BACK", nextPlan,
                    failure instanceof IllegalArgumentException ? failure.getMessage() : "Refresh failed; no unverified automatic repair is permitted");
        }
    }
    private static DeliveryResult refreshResult(String status, Plan plan, String message) {
        return new DeliveryResult(status, plan.counts(), List.of("SAME_KEY_SET_XML_ONLY", "BASELINE_DRIFT_CHECKED_UNDER_LOCK", "EXACT_READ_BACK", "NOT_TEMENOS_APPLICATION_CERTIFIED"), message);
    }

    /** Additional defence; orchestration must also compare saved source/target connection identities. */
    public static void assertSeparateSource(Connection source, Connection target, TemenosWorkspace.Definition definition,
                                            List<TargetTable> targets) throws SQLException {
        if (definition == null || definition.tables() == null) throw new IllegalArgumentException("Source definition is required");
        String sourceUrl = endpoint(source.getMetaData().getURL()), targetUrl = endpoint(target.getMetaData().getURL());
        boolean sameDatabase = source == target || (!sourceUrl.isEmpty() && sourceUrl.equals(targetUrl));
        if (!sameDatabase) return;
        for (var sourceTable : definition.tables()) for (var destination : targets)
            if (sourceTable.schema().equals(destination.schema()) && sourceTable.physical().equals(destination.table()))
                throw new IllegalArgumentException("Source tables cannot be clone delivery targets");
    }

    private static String endpoint(String url) {
        if (url == null) return "";
        // JDBC connection options/user credentials do not distinguish the physical database.
        int question = url.indexOf('?'), semicolon = url.indexOf(';');
        int end = question < 0 ? url.length() : question;
        if (semicolon >= 0) end = Math.min(end, semicolon);
        String result = url.substring(0, end);
        if (result.startsWith("jdbc:oracle:thin:") && result.contains("@"))
            result = "jdbc:oracle:thin:@" + result.substring(result.indexOf('@') + 1);
        return result;
    }

    private static Plan plan(Connection connection, List<TargetTable> targets, List<TemenosWorkspace.Output> records) throws Exception {
        if (targets == null || targets.isEmpty() || targets.size() > 10 || records == null)
            throw new IllegalArgumentException("Provide 1 to 10 explicit target mappings and frozen output records");
        String engine = TemenosWorkspaceJdbc.engine(connection);
        Map<String,List<TemenosWorkspace.Output>> rows = new LinkedHashMap<>(); Set<String> physical = new HashSet<>();
        for (TargetTable t : targets) {
            if (t == null) throw new IllegalArgumentException("Target table mapping is required");
            for (String id : List.of(t.application(),t.schema(),t.table(),t.key(),t.payload())) q(id);
            if (t.key().equals(t.payload()) || rows.put(t.application(), new ArrayList<>()) != null || !physical.add(table(t)))
                throw new IllegalArgumentException("Target applications, tables, and key/payload columns must be distinct");
        }
        Set<String> keys = new HashSet<>(); long totalChars = 0;
        for (var row : records) {
            if (row == null || !rows.containsKey(row.table()) || row.recid() == null || row.recid().isBlank()
                || row.recid().indexOf('\0') >= 0 || row.maskedXml() == null || !keys.add(row.table()+"\0"+row.recid()))
                throw new IllegalArgumentException("Frozen output contains missing mappings, invalid keys or duplicate keys");
            canonicalXml(row.maskedXml());
            if ((totalChars += row.maskedXml().length()) > 64_000_000 || records.size() > 50_000)
                throw new IllegalArgumentException("Clone delivery exceeds the bounded transaction capacity; use smaller reviewed partitions");
            rows.get(row.table()).add(row);
        }
        List<Shape> shapes = new ArrayList<>(); Map<String,Integer> counts = new LinkedHashMap<>();
        StringBuilder signature = new StringBuilder(engine).append('|').append(connection.getMetaData().getURL());
        for (TargetTable target : targets) {
            Shape shape = shape(connection, engine, target); shapes.add(shape);
            for (var row : rows.get(target.application())) {
                capacity(shape.key(), row.recid()); capacity(shape.payload(), row.maskedXml());
            }
            counts.put(target.application(), rows.get(target.application()).size());
            signature.append('|').append(target).append('|').append(shape.columns());
        }
        return new Plan(engine, List.copyOf(shapes), rows, Collections.unmodifiableMap(counts), hash(signature.toString()));
    }

    private static Shape shape(Connection c, String engine, TargetTable target) throws Exception {
        String tableSql = engine.equals("ORACLE")
            ? "SELECT COUNT(*) FROM ALL_TABLES WHERE OWNER=? AND TABLE_NAME=? AND TEMPORARY='N' AND NESTED='NO' AND SECONDARY='N'"
            : "SELECT COUNT(*) FROM pg_catalog.pg_class t JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.relname=? AND t.relkind='r' AND NOT t.relrowsecurity AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits h WHERE h.inhrelid=t.oid OR h.inhparent=t.oid) AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_rewrite w WHERE w.ev_class=t.oid AND w.rulename<>'_RETURN')";
        if (metadataCount(c, tableSql, target.schema(), target.table()) != 1)
            throw new IllegalArgumentException("Target must be an existing ordinary base table without row security: " + target.application());
        // Oracle VPD can hide existing rows from count/read-back. Never treat a
        // policy-filtered view of a target as evidence that the whole table is empty.
        if (engine.equals("ORACLE") && metadataCount(c,
                "SELECT COUNT(*) FROM ALL_POLICIES WHERE OBJECT_OWNER=? AND OBJECT_NAME=? AND ENABLE='YES'",target.schema(),target.table()) != 0)
            throw new IllegalArgumentException("Clone target has enabled Oracle row-security policies; complete target visibility cannot be established");
        String triggerSql = engine.equals("ORACLE")
            ? "SELECT COUNT(*) FROM ALL_TRIGGERS WHERE TABLE_OWNER=? AND TABLE_NAME=? AND STATUS='ENABLED'"
            : "SELECT COUNT(*) FROM pg_catalog.pg_trigger g JOIN pg_catalog.pg_class t ON t.oid=g.tgrelid JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.relname=? AND NOT g.tgisinternal AND g.tgenabled<>'D'";
        if (metadataCount(c, triggerSql, target.schema(), target.table()) != 0)
            throw new IllegalArgumentException("Clone delivery does not run tables with enabled user triggers");
        String uniqueSql = engine.equals("ORACLE")
            ? "SELECT COUNT(*) FROM ALL_CONSTRAINTS k WHERE k.OWNER=? AND k.TABLE_NAME=? AND k.CONSTRAINT_TYPE IN ('P','U') AND k.STATUS='ENABLED' AND k.VALIDATED='VALIDATED' AND (SELECT COUNT(*) FROM ALL_CONS_COLUMNS x WHERE x.OWNER=k.OWNER AND x.CONSTRAINT_NAME=k.CONSTRAINT_NAME)=1 AND EXISTS (SELECT 1 FROM ALL_CONS_COLUMNS x WHERE x.OWNER=k.OWNER AND x.CONSTRAINT_NAME=k.CONSTRAINT_NAME AND x.COLUMN_NAME=?)"
            : "SELECT COUNT(*) FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class t ON t.oid=i.indrelid JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attnum=i.indkey[0] WHERE n.nspname=? AND t.relname=? AND a.attname=? AND i.indisunique AND i.indisvalid AND i.indisready AND i.indnkeyatts=1 AND i.indpred IS NULL AND i.indexprs IS NULL";
        if (metadataCount(c, uniqueSql, target.schema(), target.table(), target.key()) < 1)
            throw new IllegalArgumentException("Target key needs an enabled, validated, single-column unique constraint/index");
        String columnSql = engine.equals("ORACLE")
            ? "SELECT COLUMN_NAME,DATA_TYPE,CHAR_LENGTH,DATA_LENGTH,CHAR_USED,NULLABLE,DATA_DEFAULT,VIRTUAL_COLUMN,IDENTITY_COLUMN,HIDDEN_COLUMN,USER_GENERATED FROM ALL_TAB_COLS WHERE OWNER=? AND TABLE_NAME=? ORDER BY INTERNAL_COLUMN_ID"
            : "SELECT a.attname,y.typname,CASE WHEN y.typname IN ('varchar','bpchar') AND a.atttypmod>4 THEN a.atttypmod-4 ELSE 0 END,0,'C',CASE WHEN a.attnotnull THEN 'N' ELSE 'Y' END,pg_catalog.pg_get_expr(d.adbin,d.adrelid),a.attgenerated,a.attidentity,'NO','YES' FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_class t ON t.oid=a.attrelid JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace JOIN pg_catalog.pg_type y ON y.oid=a.atttypid LEFT JOIN pg_catalog.pg_attrdef d ON d.adrelid=t.oid AND d.adnum=a.attnum WHERE n.nspname=? AND t.relname=? AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum";
        List<Column> columns = new ArrayList<>();
        try (var statement = c.prepareStatement(columnSql)) {
            statement.setString(1,target.schema()); statement.setString(2,target.table()); statement.setQueryTimeout(15);
            try (var r = statement.executeQuery()) { while (r.next()) columns.add(new Column(r.getString(1),r.getString(2).toUpperCase(Locale.ROOT),
                r.getInt(3),r.getInt(4),r.getString(5),"Y".equals(r.getString(6)),r.getString(7),
                positiveFlag(r.getString(8)),positiveFlag(r.getString(9)),"YES".equals(r.getString(10)),"NO".equals(r.getString(11)))); }
        }
        Column key = columns.stream().filter(x -> x.name().equals(target.key())).findFirst().orElseThrow(() -> new IllegalArgumentException("Target key column not visible"));
        Column payload = columns.stream().filter(x -> x.name().equals(target.payload())).findFirst().orElseThrow(() -> new IllegalArgumentException("Target XML payload column not visible"));
        if (!Set.of("VARCHAR","VARCHAR2","NVARCHAR2","TEXT").contains(key.type()) || key.generated() || key.identity() || key.hidden())
            throw new IllegalArgumentException("Target key must be a writable variable-length textual column; fixed CHAR padding is not supported");
        if (!Set.of("XML","XMLTYPE","CLOB","NCLOB","VARCHAR","VARCHAR2","NVARCHAR2","TEXT").contains(payload.type()) || payload.generated() || payload.identity() || payload.hidden())
            throw new IllegalArgumentException("Target payload must be a writable native XML, CLOB or variable-length text column");
        for (Column extra : columns) {
            if (extra == key || extra == payload || extra.hidden() && extra.system()) continue;
            if (!extra.nullable() || extra.defaultValue()!=null || extra.generated() || extra.identity())
                throw new IllegalArgumentException("Additional target columns require values or implicit computation; use a reviewed two-column clone shape");
        }
        return new Shape(target,key,payload,List.copyOf(columns));
    }

    private static boolean positiveFlag(String value) { return value != null && !value.isBlank() && !"NO".equalsIgnoreCase(value); }
    private static void capacity(Column column, String value) {
        if (column.chars() > 0 && value.codePointCount(0,value.length()) > column.chars())
            throw new IllegalArgumentException("Masked output exceeds target character capacity for " + column.name());
        if ("B".equals(column.semantics()) && column.bytes() > 0) {
            // AL32UTF8 uses at most four bytes/code point; this conservative bound also
            // prevents multibyte truncation without relying on session NLS assumptions.
            long upperBound = value.codePoints().mapToLong(cp -> cp < 128 ? 1 : cp <= 0xffff ? 3 : 6).sum();
            if (upperBound > column.bytes()) throw new IllegalArgumentException("Masked output may exceed target byte capacity for " + column.name());
        }
    }
    private static long metadataCount(Connection c, String sql, String... values) throws SQLException {
        try (var s=c.prepareStatement(sql)) { for(int i=0;i<values.length;i++)s.setString(i+1,values[i]);s.setQueryTimeout(15);
            try(var r=s.executeQuery()){if(!r.next())throw new SQLException("Target metadata result missing");return r.getLong(1);} }
    }
    private static long count(Connection c, TargetTable t) throws SQLException {
        try(var s=c.prepareStatement("SELECT COUNT(*) FROM "+table(t))){s.setQueryTimeout(30);try(var r=s.executeQuery()){if(!r.next())throw new SQLException("Target count unavailable");return r.getLong(1);}}
    }
    private static void lock(Connection c, Plan plan) throws SQLException {
        List<String> tables = plan.shapes().stream().map(s -> table(s.table())).sorted().toList();
        for (String target : tables) try(var s=c.prepareStatement("LOCK TABLE "+target+" IN EXCLUSIVE MODE NOWAIT")){s.setQueryTimeout(15);s.execute();}
    }
    private static void insert(Connection c, String engine, Shape shape, List<TemenosWorkspace.Output> rows) throws SQLException {
        TargetTable t=shape.table(); String expression = shape.payload().type().equals("XMLTYPE") ? "XMLTYPE(?)"
            : shape.payload().type().equals("XML") ? "XMLPARSE(DOCUMENT ?)" : "?";
        try(var s=c.prepareStatement("INSERT INTO "+table(t)+" ("+q(t.key())+","+q(t.payload())+") VALUES (?,"+expression+")")) {
            s.setQueryTimeout(60);
            for (var row:rows) {
                s.setString(1,row.recid());
                if(shape.payload().type().equals("CLOB") || shape.payload().type().equals("XMLTYPE"))s.setClob(2,new java.io.StringReader(row.maskedXml()));
                else if(shape.payload().type().equals("NCLOB"))s.setNClob(2,new java.io.StringReader(row.maskedXml()));
                else s.setString(2,row.maskedXml());
                if(s.executeUpdate()!=1)throw new SQLException("Target insert did not affect exactly one row");
            }
        }
    }
    private static boolean matches(Connection c, Plan plan) throws Exception {
        for (Shape shape:plan.shapes()) {
            TargetTable t=shape.table();List<TemenosWorkspace.Output> rows=plan.rows().get(t.application());
            if(count(c,t)!=rows.size())return false;
            Map<String,String> expected=new HashMap<>();for(var row:rows)expected.put(row.recid(),canonicalXml(row.maskedXml()));
            String payload=shape.payload().type().equals("XMLTYPE") ? "XMLSERIALIZE(DOCUMENT "+q(t.payload())+" AS CLOB)" : q(t.payload());
            try(var s=c.prepareStatement("SELECT "+q(t.key())+","+payload+" FROM "+table(t))) {
                s.setQueryTimeout(60);s.setFetchSize(100);
                try(var r=s.executeQuery()){while(r.next()) {
                    String wanted=expected.remove(r.getString(1));if(wanted==null)return false;
                    StringBuilder xml=new StringBuilder();try(Reader reader=r.getCharacterStream(2)){if(reader==null)return false;char[] buffer=new char[4096];int n;
                        while((n=reader.read(buffer))!=-1){xml.append(buffer,0,n);if(xml.length()>LogicalXmlMasker.MAX_CHARACTERS)return false;}}
                    if(!wanted.equals(canonicalXml(xml.toString())))return false;
                }}
            }
            if(!expected.isEmpty())return false;
        }
        return true;
    }

    /** Ignores XML declaration/attribute order/CDATA spelling, preserving values and element order. */
    static String canonicalXml(String xml) throws Exception {
        Document doc=LogicalXmlMasker.parse(xml);doc.normalizeDocument();StringBuilder canonical=new StringBuilder();
        appendNode(doc.getDocumentElement(),canonical);return hash(canonical.toString());
    }
    private static void appendNode(Node node,StringBuilder out) {
        if(node instanceof Element element) {
            piece(out,"E");piece(out,name(element));List<Node> attributes=new ArrayList<>();
            for(int i=0;i<element.getAttributes().getLength();i++){Node a=element.getAttributes().item(i);if(!"http://www.w3.org/2000/xmlns/".equals(a.getNamespaceURI()))attributes.add(a);}
            attributes.sort(Comparator.comparing(TemenosTargetLoader::name));piece(out,Integer.toString(attributes.size()));
            for(Node a:attributes){piece(out,name(a));piece(out,a.getNodeValue());}
            boolean hasElements=false,hasNonWhitespace=false;
            for(Node c=element.getFirstChild();c!=null;c=c.getNextSibling()){hasElements|=c instanceof Element;if(c.getNodeType()==Node.TEXT_NODE||c.getNodeType()==Node.CDATA_SECTION_NODE)hasNonWhitespace|=!c.getNodeValue().isBlank();}
            StringBuilder text=new StringBuilder();
            for(Node c=element.getFirstChild();c!=null;c=c.getNextSibling()) {
                if(c.getNodeType()==Node.TEXT_NODE||c.getNodeType()==Node.CDATA_SECTION_NODE) {if(!(hasElements&&!hasNonWhitespace&&c.getNodeValue().isBlank()))text.append(c.getNodeValue());}
                else {if(!text.isEmpty()){piece(out,"T");piece(out,text.toString());text.setLength(0);}appendNode(c,out);}
            }
            if(!text.isEmpty()){piece(out,"T");piece(out,text.toString());}piece(out,"END");
        } else {piece(out,Short.toString(node.getNodeType()));piece(out,node.getNodeName());piece(out,node.getNodeValue());}
    }
    private static String name(Node n){return Objects.toString(n.getNamespaceURI(),"")+"|"+(n.getLocalName()==null?n.getNodeName():n.getLocalName());}
    private static void piece(StringBuilder s,String value){String v=Objects.toString(value,"");s.append(v.length()).append(':').append(v);}
    private static String hash(String value) throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
    private static String q(String id){return TemenosWorkspaceJdbc.q(id);}
    private static String table(TargetTable t){return q(t.schema())+"."+q(t.table());}
    private static void requireIdle(Connection c) throws SQLException {if(c.isClosed()||!c.getAutoCommit()||c.isReadOnly())throw new IllegalArgumentException("Use a new writable auto-commit target connection; clone loader owns its transaction");}
    private static void requireFingerprint(Plan p,String expected){if(!p.fingerprint().equals(expected))throw new IllegalArgumentException("Target metadata changed; inspect and review the clone delivery plan again");}
    private static DeliveryResult result(String status,Plan p,String message){return new DeliveryResult(status,p.counts(),List.of("INSERT_ONLY_EXISTING_EMPTY_CLONE","EXACT_KEY_COUNT_AND_CANONICAL_XML_RECONCILIATION","NOT_TEMENOS_APPLICATION_CERTIFIED"),message);}
    private static String safeFailure(Exception e){return e instanceof IllegalArgumentException ? e.getMessage() : "Clone delivery failed before commit; the target transaction was rolled back. Inspect target privileges, constraints and capacity";}
    private static void closeUncertain(Connection c){try{c.close();}catch(Exception ignored){}}
    private static void restore(Connection c,int isolation){try{c.setAutoCommit(true);c.setTransactionIsolation(isolation);}catch(Exception ignored){closeUncertain(c);}}
}
