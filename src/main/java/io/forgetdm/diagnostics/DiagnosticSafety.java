package io.forgetdm.diagnostics;

import java.sql.SQLException;
import java.util.*;

/** Diagnostics deliberately do not persist exception messages, SQL text or payloads. */
public final class DiagnosticSafety {
    private DiagnosticSafety() {}
    private static final Set<String> KEYS = Set.of("phase", "table", "column", "nodeId", "applicationSlice",
            "engine", "engineRunId", "eventType", "loaderStrategy", "rowsRead", "rowsWritten", "rowsProcessed",
            "rowsRejected", "rowsTotal", "plannedRows", "chunk", "attempt", "elapsedMs", "httpStatus",
            "sqlState", "vendorCode", "expectedType", "actualType", "mappingVersion", "ruleId", "fileId",
            "snapshotId", "executionPlanId", "executionRunId", "entityId", "batchSize", "eventCount", "actorUserId", "nodeStatus",
            // Target transaction log (synthetic loads): object names and counts only, never SQL or values.
            "target", "commit", "commits", "operation", "rowsCommitted", "rowsRolledBack", "outcome");

    public static String text(String value, int max) {
        if (value == null) return "";
        String s = value.replaceAll("[\\p{Cntrl}]", " ")
                .replaceAll("(?i)\\b(password|passwd|pwd|secret|token|authorization|cookie|api[_-]?key)\\b\\s*[:=]\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)", "$1=[redacted]")
                .replaceAll("(?i)Bearer\\s+[^\\s,;]+", "Bearer [redacted]")
                .replaceAll("(?:gsk_|ghp_|github_pat_|sk-proj-)[A-Za-z0-9_-]+", "[credential redacted]")
                .replaceAll("(?i)(?:jdbc:|https?://)[^\\s]+", "[endpoint redacted]")
                .replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}", "[email redacted]");
        if (s.matches("(?is).*(<[^>]+>|\\{\\s*\"|\\b(select\\s+.*\\s+from|insert\\s+into|update\\s+.*\\s+set|delete\\s+from)\\b).*"))
            return "Payload or statement omitted from diagnostics";
        return s.substring(0, Math.min(max, s.length()));
    }

    public static Map<String, Object> context(Map<String, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (source != null) source.forEach((k, v) -> {
            if (KEYS.contains(k) && v != null) {
                if (v instanceof Number || v instanceof Boolean) out.put(k, v);
                else if (v instanceof String s) out.put(k, text(s, 240));
            }
        });
        return out;
    }

    public static Map<String, Object> exception(Throwable failure) {
        if (failure == null) return Map.of();
        List<Map<String, Object>> causes = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = failure; t != null && causes.size() < 6 && seen.add(t); t = t.getCause()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("exception", t.getClass().getName());
            c.put("frames", Arrays.stream(t.getStackTrace()).limit(16)
                    .map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber()).toList());
            if (t instanceof SQLException sql) {
                c.put("sqlState", text(sql.getSQLState(), 10)); c.put("vendorCode", sql.getErrorCode());
            }
            causes.add(c);
        }
        return Map.of("causes", causes, "nextAction", "Inspect the engine run and transaction outcome before retrying; diagnostics do not authorize replay.");
    }

    public static String advice(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = failure; t != null && seen.size() < 6 && seen.add(t); t = t.getCause()) {
            if (t instanceof SQLException sql) {
                String state = Objects.toString(sql.getSQLState(), "");
                if (state.equals("42883")) return "Database operator or function could not be resolved. Check identifier and parameter types; preserve textual IDs. Transaction outcome must be checked before retrying.";
                if (state.equals("23505")) return "Unique constraint rejected the write. Check key allocation, existing target data and load action. Do not blindly replay.";
                if (state.equals("23503")) return "Relationship constraint rejected the write. Check parent selection, key mappings and load order.";
                if (state.equals("42501") || sql.getErrorCode() == 1031) return "Database privilege check failed. Verify the execution user's access to the target object and requested operation.";
                if (state.startsWith("08")) return "Database connection failed. Commit outcome may be uncertain; reconcile the engine run before retrying.";
                return "Database operation failed. Inspect SQLState and vendor code in developer details; confirm the transaction outcome before retrying.";
            }
        }
        return "Execution error recorded. Inspect the phase, engine run and developer details; confirm side effects before retrying.";
    }
}
