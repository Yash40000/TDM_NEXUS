package io.forgetdm.cdc;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * True CDC for Oracle via LogMiner.
 *
 * Oracle has no replication slot; the durable checkpoint is the SCN (System Change Number),
 * carried through the same {@link CdcProvider} contract as Postgres' LSN. Each poll registers
 * the redo/archived log files that cover (lastScn, currentScn], runs {@code DBMS_LOGMNR}, reads
 * committed changes from {@code V$LOGMNR_CONTENTS}, parses each {@code SQL_REDO} into a row change,
 * then advances the checkpoint to the current SCN. Only changed rows are read — no table scan.
 *
 * Prerequisites (reported by preflight): the database in ARCHIVELOG mode, supplemental logging
 * enabled (minimal + primary-key; ALL columns for full update images), and the connecting user
 * granted the version-appropriate LogMiner privileges and direct access to the dynamic views
 * used by this provider. Oracle 11g does not support the {@code LOGMINING} system privilege.
 */
@Component
public class OracleCdcProvider implements CdcProvider {

    @Override
    public boolean supports(DataSourceEntity ds) {
        String url = ds.getJdbcUrl() == null ? "" : ds.getJdbcUrl().toLowerCase(Locale.ROOT);
        String kind = ds.getKind() == null ? "" : ds.getKind().toLowerCase(Locale.ROOT);
        return url.startsWith("jdbc:oracle:") || kind.contains("oracle");
    }

    @Override
    public String mechanism() { return "Oracle LogMiner (redo log)"; }

    @Override
    public String pluginName() { return "logminer_committed_v2"; }

    // ------------------------------------------------------------------ preflight

    @Override
    public Preflight preflight(DataSourceEntity ds) {
        List<String> messages = new ArrayList<>();
        String logMode = "unknown";
        boolean privileged = false;
        boolean supplementalMin = false;
        try (Connection c = open(ds)) {
            int oracleMajorVersion = oracleMajorVersion(c);
            requireContinuousReady(c);
            try {
                logMode = scalar(c, "SELECT LOG_MODE FROM V$DATABASE");
                String suppMin = scalar(c, "SELECT SUPPLEMENTAL_LOG_DATA_MIN FROM V$DATABASE");
                String suppPk = scalar(c, "SELECT SUPPLEMENTAL_LOG_DATA_PK FROM V$DATABASE");
                privileged = true; // reading V$DATABASE at all means we have dictionary access
                supplementalMin = suppMin != null && !"NO".equalsIgnoreCase(suppMin);

                if (!"ARCHIVELOG".equalsIgnoreCase(logMode)) {
                    // Not a hard blocker: LogMiner can still mine the current ONLINE redo log. ARCHIVELOG
                    // is required only to reach changes that have already rotated out of the online logs.
                    messages.add("Recommended: database is in " + logMode + " mode, so only changes still in "
                            + "the current online redo log can be captured. For durable/historic capture enable "
                            + "ARCHIVELOG (as SYSDBA: 'SHUTDOWN IMMEDIATE; STARTUP MOUNT; ALTER DATABASE ARCHIVELOG; "
                            + "ALTER DATABASE OPEN;').");
                }
                if (!supplementalMin) {
                    messages.add("Minimal supplemental logging is off. Run "
                            + "'ALTER DATABASE ADD SUPPLEMENTAL LOG DATA;'.");
                }
                if (suppPk == null || "NO".equalsIgnoreCase(suppPk)) {
                    messages.add("Primary-key supplemental logging is off. Run "
                            + "'ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (PRIMARY KEY) COLUMNS;' "
                            + "(or (ALL) COLUMNS for full update images).");
                }
            } catch (Exception dictErr) {
                messages.add("Cannot read the Oracle redo dictionary. "
                        + logMinerGrantGuidance(oracleMajorVersion, ds.getUsername())
                        + " Oracle reported: " + rootMessage(dictErr));
            }
        } catch (Exception e) {
            throw ApiException.bad("CDC preflight failed: " + rootMessage(e));
        }
        // Capture is possible as long as we have dictionary access and minimal supplemental logging;
        // ARCHIVELOG only widens the reachable history (see recommendation above).
        boolean ok = supplementalMin && privileged;
        return new Preflight(ok, logMode, privileged, messages);
    }

    @Override
    public String currentLogPosition(DataSourceEntity ds) {
        try (Connection c = open(ds)) {
            return scalar(c, "SELECT CURRENT_SCN FROM V$DATABASE");
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Long lag(DataSourceEntity ds, String confirmedPosition) {
        if (confirmedPosition == null || !confirmedPosition.matches("\\d+")) return null;
        try (Connection c = open(ds)) {
            String cur = scalar(c, "SELECT CURRENT_SCN FROM V$DATABASE");
            if (cur == null || !cur.matches("\\d+")) return null;
            return new java.math.BigInteger(cur).subtract(new java.math.BigInteger(confirmedPosition)).longValue();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public String lagUnit() { return "SCN"; }

    // ------------------------------------------------------------------ checkpoint (no slot)

    @Override
    public SlotInfo createSlot(DataSourceEntity ds, String slotName) {
        // Oracle keeps no server-side slot; the checkpoint is simply the current SCN.
        try (Connection c = open(ds)) {
            requireContinuousReady(c);
            String scn = scalar(c, "SELECT CURRENT_SCN FROM V$DATABASE");
            String active = scalar(c, "SELECT MIN(START_SCNW * 4294967296 + START_SCNB) FROM V$TRANSACTION");
            BigDecimal origin=new BigDecimal(scn);if(active!=null)origin=origin.min(new BigDecimal(active));
            qualifiedLogs(c,origin,new BigDecimal(scn));
            return new SlotInfo(slotName, origin.toPlainString(), scn);
        } catch (Exception e) {
            throw ApiException.bad("Cannot read current SCN (needs dictionary access): " + rootMessage(e));
        }
    }

    @Override
    public void dropSlot(DataSourceEntity ds, String slotName) {
        // Nothing persistent to drop for Oracle LogMiner.
    }

    // ------------------------------------------------------------------ poll

    @Override
    public PollResult poll(DataSourceEntity ds, CdcCaptureEntity capture, int maxChanges, long budgetMillis) {
        if(!pluginName().equals(capture.getPlugin()))throw ApiException.bad("Oracle capture uses the older SCN format. Disable and re-enable capture, then create a new masked baseline.");
        BigDecimal startScn=new BigDecimal(safeScn(capture.getRestartLsn(),"0"));
        BigDecimal confirmed=new BigDecimal(safeScn(capture.getConfirmedLsn(),"0"));
        if(startScn.signum()<=0||startScn.compareTo(confirmed)>0)throw ApiException.bad("Invalid Oracle capture start; re-enable capture");
        try(Connection c=open(ds)) {
            requireContinuousReady(c);
            BigDecimal endScn=new BigDecimal(scalar(c,"SELECT CURRENT_SCN FROM V$DATABASE"));
            if(endScn.compareTo(confirmed)<0)throw ApiException.bad("Oracle SCN moved backwards; re-baseline capture");
            if(endScn.compareTo(confirmed)==0)return new PollResult(List.of(),confirmed.toPlainString(),true);
            // Re-mine from the retained capture origin, not the last commit SCN. This includes
            // transactions which began before the preceding poll and committed afterwards.
            Set<String> logs=qualifiedLogs(c,startScn,endScn);
            boolean first=true;for(String file:logs){addLogFile(c,file,first);first=false;}
            startLogMiner(c,startScn,endScn);
            try {
                String commit="COMMIT_SCN";
                String sql="SELECT SCN,"+commit+" AS COMMITTED_SCN,XIDUSN,XIDSLT,XIDSQN,RS_ID,SSN,CSF,STATUS,SEG_OWNER,TABLE_NAME,OPERATION,SQL_REDO FROM V$LOGMNR_CONTENTS "
                    +"WHERE OPERATION IN ('INSERT','UPDATE','DELETE','DDL','MISSING_SCN','UNSUPPORTED') "
                    +"AND ("+commit+">? OR OPERATION IN ('DDL','MISSING_SCN','UNSUPPORTED')) ORDER BY "+commit+",XIDUSN,XIDSLT,XIDSQN,SCN,RS_ID,SSN";
                List<DecodedChange> out=new ArrayList<>();Map<String,List<String>> pkCache=new LinkedHashMap<>();
                java.util.Set<String> selected=new java.util.HashSet<>();
                if(capture.getTablesJson()!=null&&!capture.getTablesJson().isBlank())for(String t:new com.fasterxml.jackson.databind.ObjectMapper().readValue(capture.getTablesJson(),String[].class))selected.add(t);
                BigDecimal boundary=confirmed,soft=null;boolean complete=true;
                try(PreparedStatement ps=c.prepareStatement(sql)) {
                    ps.setQueryTimeout((int)Math.max(1,Math.min(120,(budgetMillis+999)/1000)));ps.setBigDecimal(1,confirmed);
                    try(ResultSet rs=ps.executeQuery()) {while(rs.next()) {
                        String op=rs.getString("OPERATION"),owner=rs.getString("SEG_OWNER"),name=rs.getString("TABLE_NAME");
                        BigDecimal scn=rs.getBigDecimal("SCN"),committed=rs.getBigDecimal("COMMITTED_SCN");
                        if("MISSING_SCN".equals(op))throw ApiException.bad("Oracle redo has a missing SCN range; capture checkpoint retained");
                        if(capture.getSchemaName()!=null&&!capture.getSchemaName().equals(owner))continue;
                        if(!selected.isEmpty()&&!selected.contains(owner+"."+name))continue;
                        if("DDL".equals(op)&&scn.compareTo(confirmed)<=0)continue;
                        if(!java.util.Set.of("INSERT","UPDATE","DELETE").contains(op)||rs.getInt("STATUS")!=0)throw ApiException.bad("Unsupported Oracle redo or schema change in capture scope; checkpoint retained for review");
                        if(committed==null||committed.compareTo(confirmed)<=0)throw ApiException.bad("Oracle commit boundary is missing");
                        if(soft!=null&&committed.compareTo(soft)>0){complete=false;break;}
                        String rsid=rs.getString("RS_ID");long ssn=rs.getLong("SSN");
                        long xid=transactionId(rs.getLong("XIDUSN"),rs.getLong("XIDSLT"),rs.getLong("XIDSQN"));
                        StringBuilder redo=new StringBuilder(java.util.Objects.toString(rs.getString("SQL_REDO"),""));
                        while(rs.getInt("CSF")==1){
                            if(!rs.next()||!java.util.Objects.equals(rsid,rs.getString("RS_ID"))||ssn!=rs.getLong("SSN"))throw ApiException.bad("Incomplete Oracle redo continuation; checkpoint retained");
                            redo.append(java.util.Objects.toString(rs.getString("SQL_REDO"),""));if(redo.length()>1048576)throw ApiException.bad("Oracle redo statement exceeds the supported size");
                        }
                        DecodedChange ch=parseRedo(op,owner,name,redo.toString());
                        if(ch==null)throw ApiException.bad("Oracle redo could not be decoded");
                        ch.lsn=committed.toPlainString();ch.xid=xid;ch.eventKey="oracle:"+committed+":"+xid+":"+rsid+":"+ssn;
                        attachPk(ch,pkCache,ds);
                        List<String> keys=pkCache.get(owner+"."+name);
                        if(keys==null||keys.isEmpty()||ch.pk.size()!=keys.size()||ch.pk.values().stream().anyMatch(java.util.Objects::isNull))throw ApiException.bad("Oracle redo lacks a complete primary key for "+owner+"."+name+"; enable primary-key supplemental logging");
                        if("UPDATE".equals(op)) {
                            int set=indexOfKeyword(redo.toString().toLowerCase(Locale.ROOT)," set ",0),where=indexOfKeyword(redo.toString().toLowerCase(Locale.ROOT)," where ",0);
                            if(set<0||where<0)throw ApiException.bad("Unsupported Oracle update redo");
                            Map<String,String> changed=parsePairs(redo.substring(set+5,where),",");
                            if(keys.stream().anyMatch(changed::containsKey))throw ApiException.bad("Oracle primary-key updates require a new baseline; checkpoint retained");
                        }
                        for(String key:keys)if(ch.pk.get(key).matches("(?is).*(?:TO_DATE|TO_TIMESTAMP|HEXTORAW|UNISTR)\\s*\\(.*"))throw ApiException.bad("Unsupported Oracle primary-key expression: "+key);
                        out.add(ch);boundary=committed;
                        if(out.size()>100000)throw ApiException.bad("Oracle commit group exceeds 100000 changes");
                        if(out.size()>=maxChanges&&soft==null)soft=committed;
                    }}
                }
                return new PollResult(out,(complete?endScn:boundary).toPlainString(),complete);
            }finally{endLogMiner(c);}
        }catch(ApiException e){throw e;}catch(Exception e){throw ApiException.bad("Oracle CDC failed; check LogMiner privileges, redo retention and connectivity. Checkpoint retained.");}
    }

    static long transactionId(long usn,long slot,long sequence){
        if(usn<0||usn>65535||slot<0||slot>65535||sequence<0||sequence>0xffffffffL)throw ApiException.bad("Oracle transaction identity is outside the supported range");
        return (usn<<48)|(slot<<32)|sequence;
    }
    static void requireContinuousReady(Connection c)throws java.sql.SQLException {
        if(c.getMetaData().getDatabaseMajorVersion()<11)throw ApiException.bad("Oracle continuous capture requires Oracle 11g or later");
        try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT LOG_MODE,SUPPLEMENTAL_LOG_DATA_MIN,SUPPLEMENTAL_LOG_DATA_PK FROM V$DATABASE")){
            if(!r.next()||!"ARCHIVELOG".equals(r.getString(1))||"NO".equals(r.getString(2))||!"YES".equals(r.getString(3)))throw ApiException.bad("Oracle continuous sync requires ARCHIVELOG and database-level minimal plus primary-key supplemental logging");}
        try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT VALUE FROM V$PARAMETER WHERE NAME='cluster_database'")){if(!r.next()||!"FALSE".equalsIgnoreCase(r.getString(1)))throw ApiException.bad("RAC capture is not qualified for continuous masked sync");}
        if(c.getMetaData().getDatabaseMajorVersion()>=12)try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT CDB FROM V$DATABASE")){if(!r.next()||!"NO".equals(r.getString(1)))throw ApiException.bad("CDB/PDB LogMiner requires a container-aware adapter; use a non-CDB source for this route");}
    }
    record RedoRange(String file,BigDecimal first,BigDecimal next){}
    static Set<String> coveringLogs(List<RedoRange> ranges,BigDecimal first,BigDecimal end){
        ranges=new ArrayList<>(ranges);ranges.sort(java.util.Comparator.comparing(RedoRange::first));
        BigDecimal covered=first;Set<String> files=new LinkedHashSet<>();
        for(RedoRange range:ranges){if(range.next().compareTo(covered)<=0)continue;if(range.first().compareTo(covered)>0)break;files.add(range.file());covered=range.next();if(covered.compareTo(end)>0)return files;}
        throw ApiException.bad("Oracle redo no longer covers the capture origin. Restore retained logs or create a new capture and masked baseline; checkpoint retained.");
    }
    private Set<String> qualifiedLogs(Connection c,BigDecimal first,BigDecimal end)throws Exception {
        List<RedoRange> ranges=new ArrayList<>();
        String sql="SELECT NAME,FIRST_CHANGE#,NEXT_CHANGE# FROM V$ARCHIVED_LOG WHERE NAME IS NOT NULL AND DELETED='NO' AND STANDBY_DEST='NO' AND RESETLOGS_CHANGE#=(SELECT RESETLOGS_CHANGE# FROM V$DATABASE) UNION ALL SELECT f.MEMBER,l.FIRST_CHANGE#,l.NEXT_CHANGE# FROM V$LOG l JOIN V$LOGFILE f ON f.GROUP#=l.GROUP#";
        try(Statement s=c.createStatement();ResultSet r=s.executeQuery(sql)){while(r.next())ranges.add(new RedoRange(r.getString(1),r.getBigDecimal(2),r.getBigDecimal(3)));}
        return coveringLogs(ranges,first,end);
    }

    // ------------------------------------------------------------------ LogMiner control

    private Set<String> logFilesCovering(Connection c, BigDecimal startScn, BigDecimal endScn) throws Exception {
        Set<String> files = new LinkedHashSet<>();
        // Archived logs overlapping the range.
        String arch = "SELECT NAME FROM V$ARCHIVED_LOG WHERE NAME IS NOT NULL AND DELETED='NO' "
                + "AND STANDBY_DEST='NO' AND NEXT_CHANGE# > ? AND FIRST_CHANGE# <= ? ORDER BY FIRST_CHANGE#";
        try (PreparedStatement ps = c.prepareStatement(arch)) {
            ps.setBigDecimal(1, startScn);
            ps.setBigDecimal(2, endScn);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) files.add(rs.getString(1)); }
        } catch (Exception ignored) { /* archivelog may be off */ }
        // Online logs (current and any whose range overlaps).
        String online = "SELECT f.MEMBER FROM V$LOG l JOIN V$LOGFILE f ON f.GROUP# = l.GROUP# "
                + "WHERE l.STATUS = 'CURRENT' OR l.NEXT_CHANGE# > ?";
        try (PreparedStatement ps = c.prepareStatement(online)) {
            ps.setBigDecimal(1, startScn);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) files.add(rs.getString(1)); }
        } catch (Exception ignored) { /* fall through */ }
        return files;
    }

    private void addLogFile(Connection c, String file, boolean first) throws Exception {
        String opt = first ? "DBMS_LOGMNR.NEW" : "DBMS_LOGMNR.ADDFILE";
        try (CallableStatement cs = c.prepareCall(
                "BEGIN DBMS_LOGMNR.ADD_LOGFILE(LOGFILENAME => ?, OPTIONS => " + opt + "); END;")) {
            cs.setString(1, file);
            cs.execute();
        }
    }

    private void startLogMiner(Connection c, BigDecimal startScn, BigDecimal endScn) throws Exception {
        try (CallableStatement cs = c.prepareCall(
                "BEGIN DBMS_LOGMNR.START_LOGMNR(STARTSCN => ?, ENDSCN => ?, OPTIONS => "
                        + "DBMS_LOGMNR.DICT_FROM_ONLINE_CATALOG + DBMS_LOGMNR.COMMITTED_DATA_ONLY "
                        + "+ DBMS_LOGMNR.NO_SQL_DELIMITER + DBMS_LOGMNR.NO_ROWID_IN_STMT); END;")) {
            cs.setBigDecimal(1, startScn);
            cs.setBigDecimal(2, endScn);
            cs.execute();
        }
    }

    private void endLogMiner(Connection c) {
        try (CallableStatement cs = c.prepareCall("BEGIN DBMS_LOGMNR.END_LOGMNR; END;")) {
            cs.execute();
        } catch (Exception ignored) { /* best effort */ }
    }

    // ------------------------------------------------------------------ SQL_REDO parsing

    /**
     * Parse a LogMiner {@code SQL_REDO} statement into a change. OPERATION drives the shape:
     *   INSERT: insert into "S"."T"("C1","C2") values (v1, v2)
     *   UPDATE: update "S"."T" set "C1" = v1 where "C2" = v2 and ...
     *   DELETE: delete from "S"."T" where "C1" = v1 and ...
     */
    static DecodedChange parseRedo(String operation, String owner, String table, String redo) {
        if (redo == null || operation == null) return null;
        DecodedChange ch = new DecodedChange();
        ch.schema = owner;
        ch.table = table;
        ch.op = switch (operation.toUpperCase(Locale.ROOT)) {
            case "INSERT" -> "I";
            case "UPDATE" -> "U";
            case "DELETE" -> "D";
            default -> null;
        };
        if (ch.op == null) return null;

        String lower = redo.toLowerCase(Locale.ROOT);
        try {
            if ("I".equals(ch.op)) {
                int lp = redo.indexOf('(');
                int rp = matchParen(redo, lp);
                int vpos = lower.indexOf("values", rp);
                int vlp = redo.indexOf('(', vpos);
                int vrp = matchParen(redo, vlp);
                List<String> cols = splitTopLevel(redo.substring(lp + 1, rp), ",");
                List<String> vals = splitTopLevel(redo.substring(vlp + 1, vrp), ",");
                for (int i = 0; i < cols.size() && i < vals.size(); i++) {
                    ch.values.put(unquoteIdent(cols.get(i)), literal(vals.get(i)));
                }
            } else if ("D".equals(ch.op)) {
                int w = indexOfKeyword(lower, " where ", 0);
                if (w >= 0) ch.values.putAll(parsePairs(redo.substring(w + 7), " and "));
            } else { // UPDATE
                int setPos = indexOfKeyword(lower, " set ", 0);
                int wherePos = indexOfKeyword(lower, " where ", setPos < 0 ? 0 : setPos);
                String setPart = redo.substring(setPos + 5, wherePos < 0 ? redo.length() : wherePos);
                ch.values.putAll(parsePairs(setPart, ","));
                if (wherePos >= 0) {
                    // WHERE carries the old row image incl. the primary key.
                    Map<String, String> where = parsePairs(redo.substring(wherePos + 7), " and ");
                    where.forEach(ch.values::putIfAbsent);
                }
            }
        } catch (Exception e) {
            // Parsing best-effort: keep whatever we extracted rather than dropping the change.
        }
        return ch;
    }

    /** Split {@code "COL" = value} assignments separated by {@code sep} (top level), into a map. */
    static Map<String, String> parsePairs(String s, String sep) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String piece : splitTopLevel(s, sep)) {
            int eq = topLevelChar(piece, '=');
            if (eq < 0) continue;
            String col = unquoteIdent(piece.substring(0, eq).trim());
            String val = literal(piece.substring(eq + 1).trim());
            if (!col.isBlank()) out.put(col, val);
        }
        return out;
    }

    /** Split respecting single-quoted strings ('' escape) and parenthesis nesting. */
    static List<String> splitTopLevel(String s, String delim) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean q = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (q) {
                if (ch == '\'') { if (i + 1 < s.length() && s.charAt(i + 1) == '\'') i++; else q = false; }
                continue;
            }
            if (ch == '\'') { q = true; continue; }
            if (ch == '(') depth++;
            else if (ch == ')') depth--;
            else if (depth == 0 && s.regionMatches(true, i, delim, 0, delim.length())) {
                out.add(s.substring(start, i));
                i += delim.length() - 1;
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static int topLevelChar(String s, char target) {
        boolean q = false; int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (q) { if (ch == '\'') { if (i + 1 < s.length() && s.charAt(i + 1) == '\'') i++; else q = false; } continue; }
            if (ch == '\'') { q = true; continue; }
            if (ch == '(') depth++;
            else if (ch == ')') depth--;
            else if (depth == 0 && ch == target) return i;
        }
        return -1;
    }

    private static int indexOfKeyword(String lower, String kw, int from) {
        boolean q = false;
        for (int i = Math.max(0, from); i + kw.length() <= lower.length(); i++) {
            char ch = lower.charAt(i);
            if (ch == '\'') q = !q;
            if (!q && lower.startsWith(kw, i)) return i;
        }
        return -1;
    }

    private static int matchParen(String s, int open) {
        int depth = 0;
        boolean q = false;
        for (int i = open; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (q) { if (ch == '\'') { if (i + 1 < s.length() && s.charAt(i + 1) == '\'') i++; else q = false; } continue; }
            if (ch == '\'') { q = true; }
            else if (ch == '(') depth++;
            else if (ch == ')') { depth--; if (depth == 0) return i; }
        }
        return s.length();
    }

    static String unquoteIdent(String s) {
        s = s.trim();
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return s;
    }

    /** Normalise a redo value literal: strip quotes, unescape, map NULL to null, keep others raw. */
    static String literal(String v) {
        v = v.trim();
        if (v.isEmpty() || v.equalsIgnoreCase("NULL")) return null;
        if (v.length() >= 2 && v.charAt(0) == '\'' && v.charAt(v.length() - 1) == '\'') {
            return v.substring(1, v.length() - 1).replace("''", "'");
        }
        return v;
    }

    // ------------------------------------------------------------------ PK lookup

    private void attachPk(DecodedChange ch, Map<String, List<String>> cache, DataSourceEntity ds) {
        String key = ch.schema + "." + ch.table;
        List<String> pk = cache.computeIfAbsent(key, k -> loadPk(ds, ch.schema, ch.table));
        for (String col : pk) if (ch.values.containsKey(col)) ch.pk.put(col, ch.values.get(col));
    }

    private List<String> loadPk(DataSourceEntity ds, String owner, String table) {
        List<String> pk = new ArrayList<>();
        String sql = "SELECT cc.COLUMN_NAME FROM ALL_CONSTRAINTS ct "
                + "JOIN ALL_CONS_COLUMNS cc ON cc.CONSTRAINT_NAME = ct.CONSTRAINT_NAME AND cc.OWNER = ct.OWNER "
                + "WHERE ct.CONSTRAINT_TYPE = 'P' AND ct.OWNER = ? AND ct.TABLE_NAME = ? ORDER BY cc.POSITION";
        try (Connection c = open(ds); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, owner);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) pk.add(rs.getString(1)); }
        } catch (Exception ignored) { /* best effort */ }
        return pk;
    }

    // ------------------------------------------------------------------ helpers

    Connection open(DataSourceEntity ds) throws Exception {
        Properties p = new Properties();
        if (ds.getUsername() != null) p.setProperty("user", ds.getUsername());
        if (ds.getPassword() != null) p.setProperty("password", ds.getPassword());
        return DriverManager.getConnection(ds.getJdbcUrl(), p);
    }

    private static String scalar(Connection c, String sql) throws Exception {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static String safeScn(String s, String fallback) {
        if (s == null || s.isBlank()) return fallback;
        String t = s.trim();
        return t.matches("\\d+") ? t : fallback;
    }

    private static String safeIdent(String s) {
        return s == null ? "<user>" : s.replaceAll("[^A-Za-z0-9_$#]", "");
    }

    private static int oracleMajorVersion(Connection connection) {
        try { return connection.getMetaData().getDatabaseMajorVersion(); }
        catch (Exception ignored) { return 0; }
    }

    static String logMinerGrantGuidance(int oracleMajorVersion, String username) {
        String user = safeIdent(username);
        StringBuilder sql = new StringBuilder("Ask an Oracle SYSDBA to run: ");
        if (oracleMajorVersion >= 12) {
            sql.append("GRANT LOGMINING TO ").append(user).append("; ");
        } else if (oracleMajorVersion > 0) {
            sql.append("Oracle ").append(oracleMajorVersion)
                    .append("g does not support GRANT LOGMINING. ");
        }
        sql.append("GRANT SELECT ANY TRANSACTION TO ").append(user).append("; ")
                .append("GRANT EXECUTE ON SYS.DBMS_LOGMNR TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$DATABASE TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$ARCHIVED_LOG TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$LOG TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$LOGFILE TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$LOGMNR_CONTENTS TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$TRANSACTION TO ").append(user).append("; ")
                .append("GRANT SELECT ON SYS.V_$PARAMETER TO ").append(user).append(";");
        return sql.toString();
    }

    private static String rootMessage(Throwable e) {
        Throwable r = e;
        while (r.getCause() != null && r.getCause() != r) r = r.getCause();
        return r.getMessage() == null ? r.toString() : r.getMessage();
    }
}
