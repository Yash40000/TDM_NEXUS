package io.forgetdm.diagnostics;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Shared bounded operational evidence. Never a substitute for the engine's recovery ledger. */
@Service
public class RunDiagnostics {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate independent;
    private final AtomicLong writeFailures = new AtomicLong();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.forgetdm.audit.AuditService audit;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RunDiagnostics.class);
    private static final Map<String, String> PERMISSIONS = Map.of("ENTITY", "provision.read", "PROVISION", "provision.read",
            "GENERATION", "synthetic.read", "VIRTUALIZATION", "virtualization.read", "MAINFRAME", "mainframe.read",
            "API_FLOW", "datascope.read", "AGENT", "datascope.read");
    public RunDiagnostics(JdbcTemplate jdbc, ObjectMapper json, PlatformTransactionManager transactions) {
        this.jdbc = jdbc; this.json = json;
        independent = new TransactionTemplate(transactions);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.setTimeout(5);
    }

    /** Owner is supplied by the engine from its persisted run, never by a browser request. */
    public void emit(String module, String nativeId, Long owner, String type, String severity,
                     String status, Map<String, ?> context, Throwable failure) {
        if (nativeId == null || nativeId.isBlank()) return;
        try {
            String m = code(module, 40), n = DiagnosticSafety.text(nativeId, 160);
            // Isolated insert: a duplicate race must not poison the subsequent PostgreSQL transaction.
            try {
                independent.executeWithoutResult(tx -> {
                    if (jdbc.queryForObject("SELECT COUNT(*) FROM diagnostic_run WHERE module=? AND native_run_id=?", Long.class, m, n) == 0)
                        jdbc.update("INSERT INTO diagnostic_run(id,module,native_run_id,owner_user_id,observed_status,created_at,updated_at) VALUES (?,?,?,?,?,?,?)",
                                UUID.randomUUID().toString(), m, n, owner, "OBSERVED", now(), now());
                });
            } catch (DuplicateKeyException raced) { /* The concurrent creator has committed. */ }
            independent.executeWithoutResult(tx -> {
                Map<String, Object> run = jdbc.queryForMap("SELECT * FROM diagnostic_run WHERE module=? AND native_run_id=? FOR UPDATE", m, n);
                String id = String.valueOf(run.get("id"));
                String level = code(severity, 16);
                if (!Set.of("INFO", "WARN", "ERROR", "DEBUG", "TRACE").contains(level)) level = "INFO";
                String mode = effectiveMode(run);
                if ((level.equals("TRACE") && !mode.equals("TRACE")) || (level.equals("DEBUG") && mode.equals("STANDARD"))) return;
                long count = ((Number) run.get("event_count")).longValue();
                String event = code(type, 80);
                boolean critical = level.equals("ERROR") || level.equals("WARN") || event.endsWith("COMPLETED") || event.endsWith("FINISHED") || event.endsWith("STARTED");
                if (count >= 20000 && !critical) {
                    jdbc.update("UPDATE diagnostic_run SET suppressed_count=suppressed_count+1 WHERE id=?", id); return;
                }
                String ref = failure != null || level.equals("ERROR") ? UUID.randomUUID().toString() : null;
                // Messages are generated from controlled event codes, not raw engine/provider messages.
                String message = event.replace('_', ' ').toLowerCase(Locale.ROOT);
                if (failure != null) message += ": " + DiagnosticSafety.advice(failure);
                Map<String, Object> technical = new LinkedHashMap<>(DiagnosticSafety.exception(failure));
                if (!mode.equals("STANDARD")) {
                    technical.put("emitterFrames", Arrays.stream(Thread.currentThread().getStackTrace())
                            .filter(f -> f.getClassName().startsWith("io.forgetdm.") && !f.getClassName().startsWith("io.forgetdm.diagnostics."))
                            .limit(mode.equals("TRACE") ? 16 : 6)
                            .map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber()).toList());
                    technical.put("captureLevel", mode);
                }
                jdbc.update("INSERT INTO diagnostic_event(run_id,occurred_at,severity,event_type,observed_status,message,context_json,diagnostic_json,error_reference) VALUES (?,?,?,?,?,?,?,?,?)",
                        id, now(), level, event, code(status, 40), message, encode(DiagnosticSafety.context(context)), encode(technical), ref);
                jdbc.update("UPDATE diagnostic_run SET observed_status=?,updated_at=?,event_count=event_count+1 WHERE id=?", code(status, 40), now(), id);
            });
        } catch (RuntimeException unavailable) {
            long failures = writeFailures.incrementAndGet();
            if (failures == 1 || failures % 100 == 0) LOG.error("Persistent diagnostics unavailable; {} writes failed on this process. Exception details suppressed.", failures);
        }
    }

    public Map<String, Object> list(String module, int offset) {
        AccessPrincipal p = principal();
        List<Object> args = new ArrayList<>();
        String where = " WHERE updated_at>=?"; args.add(Timestamp.from(Instant.now().minus(45, ChronoUnit.DAYS)));
        where += visibility(p, args);
        if (module != null && !module.isBlank()) { where += " AND module=?"; args.add(code(module, 40)); }
        args.add(101); args.add(Math.max(0, Math.min(offset, 100000)));
        List<Map<String, Object>> runs = jdbc.queryForList("SELECT * FROM diagnostic_run" + where + " ORDER BY updated_at DESC,id LIMIT ? OFFSET ?", args.toArray());
        boolean more = runs.size() > 100; if (more) runs.remove(100);
        return Map.of("runs", runs, "hasMore", more, "retentionDays", 45, "writeFailuresSinceStartup", p.isAdmin() ? writeFailures.get() : 0, "canConfigureTrace", p.isAdmin());
    }

    private String visibility(AccessPrincipal p, List<Object> args) {
        String where = "";
        if (!p.isAdmin()) {
            where += " AND owner_user_id=?"; args.add(p.userId());
            List<String> allowed = PERMISSIONS.entrySet().stream().filter(e -> p.hasPermission(e.getValue())).map(Map.Entry::getKey).toList();
            if (allowed.isEmpty()) where += " AND 1=0";
            else { where += " AND module IN (" + String.join(",", Collections.nCopies(allowed.size(), "?")) + ")"; args.addAll(allowed); }
        }
        return where;
    }

    /** Permission-scoped aggregates over the entire selected window, never just the visible page.
     * Counts represent engine operations, not distinct coordinated releases or delivered datasets.
     * ENTITY is a plan-level mixed activity stream, not a reliable parent-run status source.
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> overview(int days, String module, String search, String category, int offset) {
        AccessPrincipal p = principal();
        if (!Set.of(1, 7, 30, 45).contains(days)) throw ApiException.bad("Choose 1, 7, 30 or 45 days");
        Set<String> categories = Set.of("ALL", "ACTIVE", "ATTENTION", "APPROVAL", "COMPLETED", "OTHER");
        String selected = category == null ? "ALL" : category.toUpperCase(Locale.ROOT);
        if (!categories.contains(selected)) throw ApiException.bad("Unknown operation filter");
        Instant checked = Instant.now();
        List<Object> args = new ArrayList<>();
        String where = " WHERE updated_at>=?";
        args.add(Timestamp.from(checked.minus(days, ChronoUnit.DAYS)));
        where += visibility(p, args);
        if (module != null && !module.isBlank()) { where += " AND module=?"; args.add(code(module, 40)); }
        if (search != null && !search.isBlank()) {
            String literal = search.trim().substring(0, Math.min(search.trim().length(), 120)).toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_");
            where += " AND (LOWER(native_run_id) LIKE ? ESCAPE '!' OR LOWER(module) LIKE ? ESCAPE '!')";
            args.add("%" + literal + "%"); args.add("%" + literal + "%");
        }
        String active = "'RUNNING','PENDING','QUEUED','VALIDATING','STARTED','CANCELLING','CANCEL_REQUESTED','EXTRACTING','LOADING'";
        String grouping = "CASE WHEN observed_status IN ('FAILED','ERROR','PARTIAL_FAILED','UNKNOWN_OUTCOME','UNCERTAIN','NEEDS_REVIEW','SHORTFALL','ROLLED_BACK','BLOCKED') THEN 'ATTENTION' "
                + "WHEN module='ENTITY' THEN 'OTHER' "
                + "WHEN observed_status IN (" + active + ") AND updated_at<? THEN 'ATTENTION' "
                + "WHEN observed_status IN ('PENDING_APPROVAL','AWAITING_APPROVAL','REQUESTED') THEN 'APPROVAL' "
                + "WHEN observed_status IN (" + active + ") THEN 'ACTIVE' "
                + "WHEN observed_status IN ('COMPLETED','DONE','COMMITTED','CERTIFIED') THEN 'COMPLETED' ELSE 'OTHER' END";
        List<Object> baseArgs = new ArrayList<>(); baseArgs.add(Timestamp.from(checked.minus(15, ChronoUnit.MINUTES))); baseArgs.addAll(args);
        String cte = "WITH scoped AS (SELECT id,module,native_run_id,observed_status,updated_at,created_at,event_count,suppressed_count,"
                + grouping + " AS category FROM diagnostic_run" + where + ") ";
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String c : List.of("ACTIVE", "ATTENTION", "APPROVAL", "COMPLETED", "OTHER")) counts.put(c, 0L);
        for (var row : jdbc.queryForList(cte + "SELECT category,COUNT(*) AS total FROM scoped GROUP BY category", baseArgs.toArray()))
            counts.put(String.valueOf(row.get("category")), ((Number)row.get("total")).longValue());
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        List<Object> pageArgs = new ArrayList<>(baseArgs);
        String filter = selected.equals("ALL") ? "" : " WHERE category=?";
        if (!selected.equals("ALL")) pageArgs.add(selected);
        int page = Math.max(0, Math.min(offset, 100000)); pageArgs.add(page);
        var rows = jdbc.queryForList(cte + "SELECT * FROM scoped" + filter + " ORDER BY updated_at DESC,id LIMIT 25 OFFSET ?", pageArgs.toArray());
        for (var row : rows) {
            var evidence = jdbc.queryForList("SELECT occurred_at,event_type,message,context_json,error_reference FROM diagnostic_event WHERE run_id=? AND occurred_at>=? ORDER BY id DESC LIMIT 1",
                    row.get("id"), Timestamp.from(checked.minus(45, ChronoUnit.DAYS)));
            if (!evidence.isEmpty()) {
                var event = evidence.get(0); event.put("context", decode(String.valueOf(event.remove("context_json")))); row.put("latestEvent", event);
            }
            boolean stale = "ATTENTION".equals(row.get("category")) && Set.of("RUNNING","PENDING","QUEUED","VALIDATING","STARTED","CANCELLING","CANCEL_REQUESTED","EXTRACTING","LOADING").contains(row.get("observed_status"));
            row.put("stale", stale);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", counts); result.put("total", total); result.put("runs", rows);
        result.put("hasMore", page + rows.size() < (selected.equals("ALL") ? total : counts.get(selected)));
        result.put("checkedAt", checked.toString()); result.put("retentionDays", 45); result.put("staleAfterMinutes", 15);
        result.put("scope", p.isAdmin() ? "All recorded operations" : "Your recorded operations");
        if (p.isAdmin()) result.put("logging", Map.of("writeFailuresSinceStartup", writeFailures.get(), "storeReadable", true));
        return result;
    }

    public Map<String, Object> events(String id, long after, String level, String q) {
        AccessPrincipal p = principal(); Map<String, Object> run = visible(id, p);
        List<Object> args = new ArrayList<>(List.of(id, Math.max(0, after), Timestamp.from(Instant.now().minus(45, ChronoUnit.DAYS))));
        String where = " WHERE run_id=? AND id>? AND occurred_at>=?";
        if (level != null && !level.isBlank()) { where += " AND severity=?"; args.add(code(level, 16)); }
        if (q != null && !q.isBlank()) {
            where += " AND (LOWER(message) LIKE ? ESCAPE '!' OR LOWER(context_json) LIKE ? ESCAPE '!' OR error_reference=?)";
            String search = DiagnosticSafety.text(q, 120).toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_");
            args.add("%" + search + "%"); args.add("%" + search + "%"); args.add(q);
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM diagnostic_event" + where + " ORDER BY id LIMIT 201", args.toArray());
        boolean more = rows.size() > 200; if (more) rows.remove(200);
        for (Map<String, Object> row : rows) {
            row.put("context", decode(String.valueOf(row.remove("context_json"))));
            String detail = String.valueOf(row.remove("diagnostic_json"));
            if (p.isAdmin()) row.put("developer", decode(detail));
        }
        return Map.of("run", run, "events", rows, "hasMore", more, "nextAfter", rows.isEmpty() ? after : rows.get(rows.size()-1).get("id"),
                "effectiveLevel", effectiveMode(run), "retentionDays", 45);
    }

    /**
     * Events of one engine run, for that engine's own page. The engine has already checked that the
     * caller may see the run, so audit.read is not required here; developer detail (frames, trace)
     * is never returned. Context is the allow-listed, redacted map written by {@link #emit}.
     */
    public Map<String, Object> nativeRunEvents(String module, String nativeId, long after, int limit) {
        int pageSize = Math.max(1, Math.min(limit, 1000));
        Map<String, Object> out = new LinkedHashMap<>();
        var runs = jdbc.queryForList("SELECT id,observed_status,event_count,suppressed_count,created_at,updated_at FROM diagnostic_run WHERE module=? AND native_run_id=?",
                code(module, 40), DiagnosticSafety.text(nativeId, 160));
        if (runs.isEmpty()) {
            out.put("recorded", false); out.put("events", List.of()); out.put("hasMore", false); out.put("nextAfter", Math.max(0, after));
            out.put("retentionDays", 45);
            return out;
        }
        Map<String, Object> run = runs.get(0);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,occurred_at,severity,event_type,observed_status,message,context_json,error_reference FROM diagnostic_event "
                        + "WHERE run_id=? AND id>? AND occurred_at>=? ORDER BY id LIMIT ?",
                run.get("id"), Math.max(0, after), Timestamp.from(Instant.now().minus(45, ChronoUnit.DAYS)), pageSize + 1);
        boolean more = rows.size() > pageSize; if (more) rows.remove(pageSize);
        List<Map<String, Object>> events = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("id", row.get("id"));
            Object at = row.get("occurred_at");
            event.put("occurredAt", at instanceof Timestamp t ? t.toInstant().toString() : String.valueOf(at));
            event.put("severity", row.get("severity"));
            event.put("type", row.get("event_type"));
            event.put("status", row.get("observed_status"));
            event.put("message", row.get("message"));
            event.put("context", decode(String.valueOf(row.get("context_json"))));
            if (row.get("error_reference") != null) event.put("errorReference", row.get("error_reference"));
            events.add(event);
        }
        out.put("recorded", true);
        out.put("events", events);
        out.put("hasMore", more);
        out.put("nextAfter", events.isEmpty() ? Math.max(0, after) : events.get(events.size() - 1).get("id"));
        out.put("eventCount", run.get("event_count"));
        out.put("suppressedCount", run.get("suppressed_count"));
        out.put("retentionDays", 45);
        return out;
    }

    public Map<String, Object> configure(String id, String requested, int minutes) {
        AccessPrincipal p = principal(); if (!p.isAdmin()) throw ApiException.forbidden("Only administrators can enable diagnostic trace");
        visible(id, p);
        String mode = code(requested, 16);
        if (!Set.of("STANDARD", "DEBUG", "TRACE").contains(mode)) throw ApiException.bad("Choose STANDARD, DEBUG or TRACE");
        if (minutes < 1 || minutes > 60) throw ApiException.bad("Diagnostic duration must be 1 to 60 minutes");
        independent.executeWithoutResult(tx -> {
            jdbc.update("UPDATE diagnostic_run SET diagnostic_level=?,trace_until=?,event_count=event_count+1 WHERE id=?", mode,
                    mode.equals("STANDARD") ? null : Timestamp.from(Instant.now().plus(minutes, ChronoUnit.MINUTES)), id);
            jdbc.update("INSERT INTO diagnostic_event(run_id,occurred_at,severity,event_type,observed_status,message,context_json,diagnostic_json) VALUES (?,?,?,?,?,?,?,?)",
                    id, now(), "INFO", "DIAGNOSTICS_CONFIGURED", "CONFIGURATION", "Diagnostic mode changed to " + mode,
                    encode(Map.of("actorUserId", p.userId(), "durationMinutes", minutes)), "{}");
        });
        if (audit != null) audit.log(p.username(), "DIAGNOSTICS_CONFIGURED", "run=" + id + "; level=" + mode + "; minutes=" + minutes);
        return Map.of("level", mode, "minutes", minutes);
    }

    @Scheduled(cron = "0 40 2 * * *")
    public void purge() {
        // Bounded batches; deleting diagnostics never deletes engine jobs or audit records.
        independent.executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM diagnostic_event WHERE id IN (SELECT id FROM diagnostic_event WHERE occurred_at<? ORDER BY id LIMIT 10000)", Timestamp.from(Instant.now().minus(45, ChronoUnit.DAYS)));
            jdbc.update("DELETE FROM diagnostic_run WHERE id IN (SELECT r.id FROM diagnostic_run r WHERE updated_at<? AND NOT EXISTS (SELECT 1 FROM diagnostic_event e WHERE e.run_id=r.id) LIMIT 1000)", Timestamp.from(Instant.now().minus(45, ChronoUnit.DAYS)));
        });
    }

    private Map<String, Object> visible(String id, AccessPrincipal p) {
        var runs = jdbc.queryForList("SELECT * FROM diagnostic_run WHERE id=?", id);
        if (runs.isEmpty()) throw ApiException.notFound("Run diagnostics not found");
        var run = runs.get(0); Object owner = run.get("owner_user_id");
        if (!p.isAdmin() && (!(owner instanceof Number n) || !Objects.equals(n.longValue(), p.userId()))) throw ApiException.notFound("Run diagnostics not found");
        if (!p.isAdmin() && !p.hasPermission(PERMISSIONS.getOrDefault(String.valueOf(run.get("module")), "admin.all"))) throw ApiException.notFound("Run diagnostics not found");
        return run;
    }
    private AccessPrincipal principal() {
        var p = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Login required"));
        if (!p.hasPermission("audit.read")) throw ApiException.forbidden("Run diagnostics requires audit.read");
        return p;
    }
    private String effectiveMode(Map<String, Object> run) {
        Object value = run.get("trace_until");
        Instant until = value instanceof Timestamp t ? t.toInstant() : value instanceof java.time.OffsetDateTime t ? t.toInstant() : null;
        return until != null && until.isAfter(Instant.now()) ? String.valueOf(run.get("diagnostic_level")) : "STANDARD";
    }
    private String encode(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException("Diagnostic serialization failed"); } }
    private Map<String, Object> decode(String value) { try { return json.readValue(value, new TypeReference<>() {}); } catch (Exception e) { return Map.of("unavailable", true); } }
    private static String code(String value, int max) { return DiagnosticSafety.text(value, max).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_.:-]", "_"); }
    private static Timestamp now() { return Timestamp.from(Instant.now()); }
}
