package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Append-only, bounded operational logs for coordinated Business Entity executions.
 *
 * <p>Inputs are reduced to a strict allow-list before persistence and are sanitized again on read.
 * Raw launch requests, job specs/results, SQL, row values, credentials, seeds, and stack traces do
 * not belong in this timeline.</p>
 */
@Service
public class BusinessEntityExecutionLogService {
    public static final int RETENTION_DAYS = 45;
    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 200;
    private static final Duration CLOCK_SKEW_TOLERANCE = Duration.ofMinutes(5);
    private static final Set<String> SCOPES = Set.of("COORDINATOR", "APPLICATION", "TABLE", "CHUNK");
    private static final Set<String> LEVELS = Set.of("INFO", "WARN", "ERROR");
    private static final Set<String> TERMINAL_STATUSES = Set.of(
            "COMPLETED", "COMPLETED_WITH_WARNINGS", "FAILED", "PARTIAL_FAILED",
            "CANCELED", "CANCELLED", "LAUNCH_FAILED", "RECONCILED",
            "RECONCILIATION_FAILED", "CERTIFIED", "REJECTED");
    private static final Set<String> CONTEXT_KEYS = Set.of(
            "applicationCount", "applicationLabel", "approvalStatus", "attempt", "attemptCount", "batchSize",
            "chunk", "chunkNo", "engineStatus", "jobId", "loaderStrategy", "operationType", "phase",
            "percent", "plannedRows", "required", "resume", "retryOfJobId", "rowsRead",
            "rowsRejected", "rowsWritten", "rowsProcessed", "rowsTotal", "runKey", "retryable", "sliceCount", "sliceNo",
            "sourceDataSourceId", "tableCount", "tableRowsDone", "tableRowsTotal",
            "targetDataSourceId", "targetSchema", "targetTable", "vendorCode", "sqlState");
    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|authorization|cookie|masking[_-]?seed|api[_-]?key)\\b"
                    + "\\s*[:=]\\s*(?:'[^']*'|\"[^\"]*\"|[^\\s,;]+)");
    private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+\\-/]+=*");
    private static final Pattern URI_USER_INFO = Pattern.compile("(://)[^/\\s:@]+:[^@\\s/]+@");
    private static final Pattern JDBC_URL = Pattern.compile("(?i)\\bjdbc:[^\\s,;]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTTP_URL = Pattern.compile("(?i)\\bhttps?://[^\\s,;]+");
    private static final Pattern CONFLICT_VALUES = Pattern.compile(
            "(?i)detail:\\s*key\\s*\\([^)]*\\)\\s*=\\s*\\([^)]*\\)");
    private static final Pattern LABELED_VALUE = Pattern.compile(
            "(?i)(\\b(?:generated|source|target|offending|rejected|actual)\\s+value\\s*)(?:'[^']*'|\"[^\"]*\")");
    private static final Pattern INVALID_LITERAL = Pattern.compile(
            "(?i)(\\binvalid input syntax[^:]{0,160}:\\s*)(?:'[^']*'|\"[^\"]*\")");
    private static final Pattern VALUE_ASSIGNMENT = Pattern.compile(
            "(?i)(\\b(?:value|input|sample)\\b)\\s*(?:[:=]|\\bis\\b)\\s*(?:'[^']*'|\"[^\"]*\"|[^\\s,;]+)");
    private static final Pattern QUOTED_LITERAL = Pattern.compile("'[^'\\r\\n]{1,256}'|\"[^\"\\r\\n]{1,256}\"");
    private static final Pattern JSON_PAYLOAD = Pattern.compile("(?s)\\{\\s*\"[^\"\\r\\n]+\"\\s*:");
    private static final Pattern STACK_FRAME = Pattern.compile("(?m)^[ \\t]*at [\\w.$]+\\([^\\r\\n]+:\\d+\\)");
    private static final Pattern SQL_TEXT = Pattern.compile(
            "(?is)\\b(insert\\s+into|delete\\s+from|merge\\s+into|select\\s+.+?\\s+from|update\\s+[^\\s]+\\s+set)\\b");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\r\\n\\t]]");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final BusinessEntityExecutionLogWriter writer;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.forgetdm.diagnostics.RunDiagnostics diagnostics;

    public BusinessEntityExecutionLogService(JdbcTemplate jdbc, ObjectMapper json,
                                             BusinessEntityExecutionLogWriter writer) {
        this.jdbc = jdbc;
        this.json = json;
        this.writer = writer;
    }

    /**
     * Best-effort append contract for orchestration and child engines. A logging outage never changes
     * execution outcome; the independent writer transaction still preserves events across caller rollback.
     */
    public void append(Long entityId, Long executionPlanId, Long executionRunId,
                       String engine, String engineRunId, String scope, String applicationSlice,
                       String table, String eventType, String level, String status, String message,
                       String errorCode, Map<String, ?> context) {
        if (entityId == null || executionPlanId == null) return;
        if (diagnostics != null) {
            Map<String, Object> diagnosticContext = new LinkedHashMap<>();
            if (context != null) diagnosticContext.putAll(context);
            diagnosticContext.put("entityId", entityId);
            diagnosticContext.put("executionPlanId", executionPlanId);
            diagnosticContext.put("executionRunId", executionRunId);
            diagnosticContext.put("engineRunId", engineRunId);
            diagnosticContext.put("applicationSlice", applicationSlice);
            diagnosticContext.put("table", table);
            diagnosticContext.put("engine", engine);
            // Entity logs retain their existing resource-scoped endpoint. The aggregate copy is admin-only.
            diagnostics.emit("ENTITY", String.valueOf(executionPlanId), null, eventType, level, status, diagnosticContext, null);
        }
        try {
            String safeLevel = canonical(level, LEVELS, "INFO");
            String safeErrorCode = identifier(errorCode, 120);
            String errorReference = ("ERROR".equals(safeLevel) || safeErrorCode != null)
                    ? UUID.randomUUID().toString().substring(0, 12) : null;
            Event event = new Event(entityId, executionPlanId, executionRunId,
                    identifier(engine, 40), plain(engineRunId, 120), canonicalScope(scope),
                    plain(applicationSlice, 240), plain(table, 512),
                    identifier(eventType == null ? "EXECUTION_EVENT" : eventType, 80), safeLevel,
                    identifier(status, 40), safeMessage(message, errorReference), safeErrorCode,
                    errorReference, contextJson(context), Instant.now());
            writer.append(event);
        } catch (RuntimeException loggingFailure) {
            System.err.println("[execution-log] append failed for plan " + executionPlanId
                    + " (details suppressed)");
        }
    }

    public Map<String, Object> list(Long planId, Filter requested) {
        Filter filter = requested == null ? new Filter(null, null, null, null, null, null,
                null, null, null, null, null, null) : requested;
        if (filter.afterId() != null && filter.beforeId() != null) {
            throw ApiException.bad("Execution log 'afterId' and 'beforeId' cannot be used together");
        }
        int limit = Math.min(Math.max(filter.limit() == null ? DEFAULT_LIMIT : filter.limit(), 1), MAX_LIMIT);
        Instant queriedAt = Instant.now();
        Instant retentionCutoff = queriedAt.minus(Duration.ofDays(RETENTION_DAYS));
        Instant from = filter.from() == null || filter.from().isBlank()
                ? retentionCutoff : later(retentionCutoff, parseInstant(filter.from(), "from"));
        Instant to = filter.to() == null || filter.to().isBlank()
                ? queriedAt.plus(CLOCK_SKEW_TOLERANCE) : parseInstant(filter.to(), "to");
        if (from.isAfter(to)) throw ApiException.bad("Execution log 'from' must be before 'to'");

        Long snapshotHigh = highWatermark(planId, retentionCutoff, filter.afterId());

        StringBuilder sql = new StringBuilder("""
                SELECT id, entity_id, execution_plan_id, execution_run_id, engine, engine_run_id,
                       scope_type, application_slice, table_name, event_type, level, status,
                       message, error_code, error_reference, context_json, occurred_at
                  FROM be_execution_log_events
                 WHERE execution_plan_id = ? AND occurred_at >= ? AND occurred_at <= ?
                """);
        List<Object> args = new ArrayList<>(List.of(planId, Timestamp.from(from), Timestamp.from(to)));
        if (snapshotHigh != null) {
            sql.append(" AND id <= ?");
            args.add(snapshotHigh);
        }
        if (filter.afterId() != null) {
            sql.append(" AND id > ?");
            args.add(Math.max(0L, filter.afterId()));
        }
        if (filter.beforeId() != null) {
            sql.append(" AND id < ?");
            args.add(Math.max(1L, filter.beforeId()));
        }
        appendRequestedFilters(sql, args, filter);
        boolean incremental = filter.afterId() != null;
        sql.append(incremental ? " ORDER BY id ASC LIMIT ?" : " ORDER BY id DESC LIMIT ?");
        args.add(limit + 1);

        List<Map<String, Object>> events = jdbc.query(sql.toString(),
                (rs, rowNum) -> mapEvent(rs), args.toArray());
        boolean hasMore = events.size() > limit;
        if (hasMore) events.remove(events.size() - 1);
        if (!incremental) Collections.reverse(events);
        Long oldest = filter.beforeId();
        if (!events.isEmpty()) {
            oldest = ((Number) events.get(0).get("id")).longValue();
        }
        boolean hasOlder = incremental
                ? oldest != null && hasMatchingOlder(planId, from, to, filter, oldest)
                : hasMore;
        Long nextAfter = snapshotHigh;
        if (incremental && hasMore && !events.isEmpty()) {
            nextAfter = ((Number) events.get(events.size() - 1).get("id")).longValue();
        }

        Map<String, Object> page = new LinkedHashMap<>();
        page.put("nextAfter", nextAfter);
        page.put("hasMore", hasMore);
        page.put("olderBefore", oldest);
        page.put("hasOlder", hasOlder);
        page.put("limit", limit);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("events", events);
        out.put("cursor", nextAfter);
        out.put("page", page);
        out.put("facets", facets(planId, retentionCutoff));
        out.put("retentionDays", RETENTION_DAYS);
        return out;
    }

    private boolean hasMatchingOlder(Long planId, Instant from, Instant to, Filter filter, Long oldest) {
        StringBuilder sql = new StringBuilder("""
                SELECT 1 FROM be_execution_log_events
                 WHERE execution_plan_id = ? AND occurred_at >= ? AND occurred_at <= ? AND id < ?
                """);
        List<Object> args = new ArrayList<>(List.of(
                planId, Timestamp.from(from), Timestamp.from(to), oldest));
        appendRequestedFilters(sql, args, filter);
        sql.append(" LIMIT 1");
        return Boolean.TRUE.equals(jdbc.query(sql.toString(),
                (ResultSetExtractor<Boolean>) ResultSet::next, args.toArray()));
    }

    private static void appendRequestedFilters(StringBuilder sql, List<Object> args, Filter filter) {
        exactFilter(sql, args, "scope_type",
                filter.scope() == null || filter.scope().isBlank() ? null : canonicalScope(filter.scope()), 24);
        exactFilter(sql, args, "application_slice", filter.applicationSlice(), 240);
        exactFilter(sql, args, "table_name", filter.table(), 512);
        exactFilter(sql, args, "engine", filter.engine(), 40);
        exactFilter(sql, args, "level", filter.level(), 16);
        exactFilter(sql, args, "status", filter.status(), 40);
        String q = plain(filter.q(), 200);
        if (q != null) {
            sql.append(" AND (LOWER(message) LIKE ? OR LOWER(event_type) LIKE ?"
                    + " OR LOWER(COALESCE(application_slice,'')) LIKE ? OR LOWER(COALESCE(table_name,'')) LIKE ?)");
            String like = "%" + q.toLowerCase(Locale.ROOT) + "%";
            args.add(like); args.add(like); args.add(like); args.add(like);
        }
    }

    public static boolean terminalStatus(String status) {
        return status != null && TERMINAL_STATUSES.contains(status.trim().toUpperCase(Locale.ROOT));
    }

    /** Automatic operational-log retention. Parent plans/runs and the audit ledger are untouched. */
    @Scheduled(cron = "0 20 2 * * *")
    public void purgeExpiredLogs() {
        purgeBefore(Instant.now().minus(Duration.ofDays(RETENTION_DAYS)));
    }

    int purgeBefore(Instant cutoff) {
        if (cutoff == null) return 0;
        try {
            return jdbc.update("DELETE FROM be_execution_log_events WHERE occurred_at < ?", Timestamp.from(cutoff));
        } catch (RuntimeException cleanupFailure) {
            System.err.println("[execution-log] retention cleanup failed (details suppressed)");
            return 0;
        }
    }

    private Map<String, Object> facets(Long planId, Instant cutoff) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applicationSlices", distinct(planId, cutoff, "application_slice", false));
        out.put("tables", distinct(planId, cutoff, "table_name", false));
        out.put("levels", distinct(planId, cutoff, "level", true));
        out.put("engines", distinct(planId, cutoff, "engine", true));
        out.put("statuses", distinct(planId, cutoff, "status", true));
        return out;
    }

    private Long highWatermark(Long planId, Instant cutoff, Long fallback) {
        Long high = jdbc.query("SELECT MAX(id) FROM be_execution_log_events"
                        + " WHERE execution_plan_id = ? AND occurred_at >= ?",
                rs -> rs.next() ? number(rs, 1) : null, planId, Timestamp.from(cutoff));
        if (high == null) return fallback;
        return fallback == null ? high : Math.max(fallback, high);
    }

    private List<String> distinct(Long planId, Instant cutoff, String column, boolean identifier) {
        // Column names come only from the constants above, never from request data.
        List<String> values = jdbc.query("SELECT DISTINCT " + column + " FROM be_execution_log_events"
                        + " WHERE execution_plan_id = ? AND occurred_at >= ? AND " + column + " IS NOT NULL"
                        + " ORDER BY " + column,
                (rs, rowNum) -> rs.getString(1), planId, Timestamp.from(cutoff));
        LinkedHashSet<String> safe = new LinkedHashSet<>();
        for (String value : values) {
            String cleaned = identifier ? identifier(value, 512) : plain(value, 512);
            if (cleaned != null) safe.add(cleaned);
        }
        return List.copyOf(safe);
    }

    private Map<String, Object> mapEvent(ResultSet rs) throws SQLException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", rs.getLong("id"));
        Instant occurredAt = rs.getTimestamp("occurred_at").toInstant();
        out.put("at", occurredAt);
        out.put("occurredAt", occurredAt);
        put(out, "executionRunId", number(rs, "execution_run_id"));
        put(out, "engine", identifier(rs.getString("engine"), 40));
        put(out, "engineRunId", plain(rs.getString("engine_run_id"), 120));
        out.put("scope", canonicalScope(rs.getString("scope_type")));
        put(out, "applicationSlice", plain(rs.getString("application_slice"), 240));
        put(out, "table", plain(rs.getString("table_name"), 512));
        out.put("eventType", identifier(rs.getString("event_type"), 80));
        out.put("level", canonical(rs.getString("level"), LEVELS, "INFO"));
        put(out, "status", identifier(rs.getString("status"), 40));
        String errorReference = rs.getString("error_reference");
        out.put("message", safeMessage(rs.getString("message"), errorReference,
                "ERROR".equalsIgnoreCase(rs.getString("level"))));
        put(out, "errorCode", identifier(rs.getString("error_code"), 120));
        put(out, "errorReference", plain(errorReference, 40));
        Map<String, Object> context = readContext(rs.getString("context_json"));
        if (!context.isEmpty()) {
            out.put("context", context);
            context.forEach(out::putIfAbsent);
        }
        return out;
    }

    private Map<String, Object> readContext(String raw) {
        if (raw == null || raw.isBlank()) return Map.of();
        try {
            Map<String, Object> parsed = json.readValue(raw, new TypeReference<>() {});
            return sanitizedContext(parsed);
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private String contextJson(Map<String, ?> raw) {
        Map<String, Object> safe = sanitizedContext(raw);
        if (safe.isEmpty()) return null;
        try {
            return json.writeValueAsString(safe);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Map<String, Object> sanitizedContext(Map<String, ?> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        Map<String, Object> safe = new LinkedHashMap<>();
        for (String key : CONTEXT_KEYS) {
            Object value = raw.get(key);
            if (value instanceof Number || value instanceof Boolean) safe.put(key, value);
            else if (value instanceof String text) {
                String cleaned = plain(text, 500);
                if (cleaned != null) safe.put(key, cleaned);
            }
        }
        return safe;
    }

    private static void exactFilter(StringBuilder sql, List<Object> args, String column,
                                    String requested, int max) {
        String value = plain(requested, max);
        if (value == null) return;
        sql.append(" AND UPPER(COALESCE(").append(column).append(",'')) = UPPER(?)");
        args.add(value);
    }

    private static Instant parseInstant(String value, String label) {
        try {
            return Instant.parse(value.trim());
        } catch (RuntimeException invalid) {
            throw ApiException.bad("Execution log '" + label + "' must be an ISO-8601 instant");
        }
    }

    private static Instant later(Instant left, Instant right) {
        return left.isAfter(right) ? left : right;
    }

    private static Long number(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static Long number(ResultSet rs, int column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static void put(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    private static String canonical(String value, Set<String> allowed, String fallback) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if ("WARNING".equals(normalized) && allowed == LEVELS) normalized = "WARN";
        return allowed.contains(normalized) ? normalized : fallback;
    }

    private static String canonicalScope(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if ("PARENT".equals(normalized)) normalized = "COORDINATOR";
        return SCOPES.contains(normalized) ? normalized : "COORDINATOR";
    }

    private static String identifier(String value, int max) {
        String cleaned = plain(value, max);
        if (cleaned == null) return null;
        cleaned = cleaned.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_.:-]", "_");
        return cleaned.isBlank() ? null : clip(cleaned, max);
    }

    private static String plain(String value, int max) {
        if (value == null) return null;
        String cleaned = CONTROL.matcher(value).replaceAll("").trim();
        if (cleaned.isBlank()) return null;
        cleaned = redact(cleaned);
        return clip(cleaned, max);
    }

    private static String safeMessage(String value, String errorReference) {
        return safeMessage(value, errorReference, errorReference != null);
    }

    private static String safeMessage(String value, String errorReference, boolean errorMessage) {
        String cleaned = value == null || value.isBlank() ? "Execution event" : value;
        cleaned = CONTROL.matcher(cleaned).replaceAll("").replace('\r', ' ').replace('\n', ' ').trim();
        cleaned = redact(cleaned);
        if (errorMessage) cleaned = redactQuotedErrorLiterals(cleaned);
        if (SQL_TEXT.matcher(cleaned).find() || JSON_PAYLOAD.matcher(cleaned).find()
                || STACK_FRAME.matcher(value == null ? "" : value).find()) {
            cleaned = "Execution step failed; sensitive diagnostic details were suppressed";
            if (errorReference != null && !errorReference.isBlank()) {
                cleaned += " (reference " + errorReference + ")";
            }
        }
        return clip(cleaned.isBlank() ? "Execution event" : cleaned, 2000);
    }

    private static String redact(String value) {
        String out = SECRET_ASSIGNMENT.matcher(value).replaceAll("$1=[REDACTED]");
        out = BEARER.matcher(out).replaceAll("Bearer [REDACTED]");
        out = URI_USER_INFO.matcher(out).replaceAll("$1[REDACTED]@");
        out = JDBC_URL.matcher(out).replaceAll("[database endpoint redacted]");
        out = HTTP_URL.matcher(out).replaceAll("[external endpoint redacted]");
        out = CONFLICT_VALUES.matcher(out).replaceAll("Detail: key conflict [values redacted]");
        out = LABELED_VALUE.matcher(out).replaceAll("$1[REDACTED]");
        out = INVALID_LITERAL.matcher(out).replaceAll("$1[REDACTED]");
        out = VALUE_ASSIGNMENT.matcher(out).replaceAll("$1=[value redacted]");
        return out;
    }

    private static String redactQuotedErrorLiterals(String value) {
        java.util.regex.Matcher matcher = QUOTED_LITERAL.matcher(value);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            int prefixStart = Math.max(0, matcher.start() - 32);
            String prefix = value.substring(prefixStart, matcher.start()).toLowerCase(Locale.ROOT);
            boolean identifier = prefix.matches("(?s).*\\b(column|field|table|schema|relation|constraint|index)\\s*$")
                    || (matcher.start() > 0 && value.charAt(matcher.start() - 1) == '.')
                    || (matcher.end() < value.length() && value.charAt(matcher.end()) == '.');
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(
                    identifier ? matcher.group() : "[value redacted]"));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String clip(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public record Filter(Long afterId, Long beforeId, Integer limit, String scope, String applicationSlice,
                         String table, String engine, String level, String status, String q,
                         String from, String to) {}

    public record Event(Long entityId, Long executionPlanId, Long executionRunId,
                        String engine, String engineRunId, String scope, String applicationSlice,
                        String table, String eventType, String level, String status, String message,
                        String errorCode, String errorReference, String contextJson, Instant occurredAt) {}
}
