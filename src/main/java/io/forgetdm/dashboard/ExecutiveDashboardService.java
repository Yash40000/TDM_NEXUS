package io.forgetdm.dashboard;

import io.forgetdm.audit.AuditEventEntity;
import io.forgetdm.audit.AuditEventRepository;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.discovery.ClassificationRepository;
import io.forgetdm.policy.MaskingPolicyEntity;
import io.forgetdm.policy.MaskingPolicyRepository;
import io.forgetdm.policy.MaskingRuleEntity;
import io.forgetdm.policy.MaskingRuleRepository;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executive overview: PII by type, coverage KPIs, scanned data sources, a monthly run trend, what needs
 * action and recent events. Everything is scoped to what the caller can see: data sources through
 * ownership, PII sections behind discovery.read, run series behind their module permission, events
 * behind audit.read. Counts describe recorded evidence, not a certification of coverage.
 */
@Service
public class ExecutiveDashboardService {

    static final int MAX_MONTHS = 24;
    private static final Pattern SCAN_SOURCE = Pattern.compile("^datasource=(.*?) schema=");
    private static final Pattern SCAN_SCHEMA = Pattern.compile(" schema=(\\S*)");
    private static final Pattern SCAN_FINDINGS = Pattern.compile(" findings=(\\d+)");
    private static final Pattern QUEUED_SOURCE = Pattern.compile("dataSourceId=(\\d+)");
    private static final List<String> EVENT_CATEGORIES = List.of("DISCOVERY", "MASKING", "PROVISIONING", "SYNTHETIC");

    private final DataSourceService dataSources;
    private final ClassificationRepository classifications;
    private final MaskingPolicyRepository policies;
    private final MaskingRuleRepository rules;
    private final AuditEventRepository auditEvents;
    private final OwnershipGuard ownership;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public ExecutiveDashboardService(DataSourceService dataSources, ClassificationRepository classifications,
                                     MaskingPolicyRepository policies, MaskingRuleRepository rules,
                                     AuditEventRepository auditEvents, OwnershipGuard ownership, JdbcTemplate jdbc) {
        this(dataSources, classifications, policies, rules, auditEvents, ownership, jdbc, Clock.systemUTC());
    }

    ExecutiveDashboardService(DataSourceService dataSources, ClassificationRepository classifications,
                              MaskingPolicyRepository policies, MaskingRuleRepository rules,
                              AuditEventRepository auditEvents, OwnershipGuard ownership, JdbcTemplate jdbc, Clock clock) {
        this.dataSources = dataSources;
        this.classifications = classifications;
        this.policies = policies;
        this.rules = rules;
        this.auditEvents = auditEvents;
        this.ownership = ownership;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Map<String, Object> overview(int months) {
        int span = Math.max(1, Math.min(MAX_MONTHS, months));
        YearMonth last = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        YearMonth first = last.minusMonths(span - 1L);
        Instant from = first.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant to = clock.instant();

        Optional<AccessPrincipal> caller = AccessContext.current();
        boolean piiVisible = allowed(caller, "discovery.read");
        boolean auditVisible = allowed(caller, "audit.read");
        boolean provisionVisible = allowed(caller, "provision.read");
        boolean syntheticVisible = allowed(caller, "synthetic.read");

        List<DataSourceEntity> sources = dataSources.list().stream()
                .sorted(Comparator.comparing(DataSourceEntity::getName, String.CASE_INSENSITIVE_ORDER)).toList();
        Map<Long, DataSourceEntity> byId = new LinkedHashMap<>();
        Map<String, DataSourceEntity> byName = new HashMap<>();
        for (DataSourceEntity ds : sources) {
            byId.put(ds.getId(), ds);
            byName.put(ds.getName(), ds);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("range", Map.of("from", first.toString(), "to", last.toString(), "months", span));
        out.put("generatedAt", to.toString());
        Map<String, Boolean> visible = new LinkedHashMap<>();
        visible.put("pii", piiVisible);
        visible.put("audit", auditVisible);
        visible.put("provisioning", provisionVisible);
        visible.put("synthetic", syntheticVisible);
        out.put("visible", visible);

        // ---------------------------------------------------------------- PII by type, coverage, scans
        Map<Long, SourceStats> stats = new LinkedHashMap<>();
        for (DataSourceEntity ds : sources) stats.put(ds.getId(), new SourceStats());
        Map<String, Long> byType = new HashMap<>();
        long approved = 0, suggested = 0, rejected = 0;
        List<ScanEvent> scanEvents = List.of();
        if (piiVisible) {
            for (Object[] row : classifications.countByDataSourceTypeAndStatus()) {
                SourceStats s = stats.get(asLong(row[0]));
                if (s == null) continue;
                String type = row[1] == null ? "UNKNOWN" : String.valueOf(row[1]);
                String status = row[2] == null ? "SUGGESTED" : String.valueOf(row[2]).toUpperCase(Locale.ROOT);
                long n = asLong(row[3]);
                switch (status) {
                    case "APPROVED" -> { approved += n; s.approved += n; byType.merge(type, n, Long::sum); }
                    case "REJECTED" -> rejected += n;
                    default -> { suggested += n; s.suggested += n; byType.merge(type, n, Long::sum); }
                }
            }
            for (Object[] row : classifications.latestDiscoveryBySource()) {
                SourceStats s = stats.get(asLong(row[0]));
                if (s != null) s.lastScan = later(s.lastScan, asInstant(row[1]));
            }
            countUnprotected(stats);
            scanEvents = scanEvents(byName);
            for (ScanEvent e : scanEvents) {
                SourceStats s = stats.get(e.sourceId());
                if (s != null) s.lastScan = later(s.lastScan, e.at());
            }
        }

        List<Map<String, Object>> piiByType = new ArrayList<>();
        byType.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> piiByType.add(Map.of("type", e.getKey(), "count", e.getValue())));

        long sourcesWithPii = stats.values().stream().filter(s -> s.approved + s.suggested > 0).count();
        long unprotected = stats.values().stream().mapToLong(s -> s.unprotected).sum();
        long scanned = stats.values().stream().filter(s -> s.lastScan != null).count();

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("dataSources", (long) sources.size());
        if (piiVisible) {
            kpis.put("sourcesWithPii", sourcesWithPii);
            kpis.put("unprotectedPii", unprotected);
            kpis.put("piiFindings", approved + suggested);
            kpis.put("approved", approved);
            kpis.put("awaitingReview", suggested);
            kpis.put("notPii", rejected);
        }
        out.put("kpis", kpis);
        out.put("piiByType", piiVisible ? piiByType : null);

        List<Map<String, Object>> sourceRows = new ArrayList<>();
        for (DataSourceEntity ds : sources) {
            SourceStats s = stats.get(ds.getId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", ds.getId());
            row.put("name", ds.getName());
            row.put("kind", ds.getKind());
            row.put("role", ds.getRole());
            row.put("environment", ds.getEnvironment());
            if (piiVisible) {
                row.put("scanned", s.lastScan != null);
                row.put("lastScanAt", s.lastScan == null ? null : s.lastScan.toString());
                row.put("findings", s.approved + s.suggested);
                row.put("awaitingReview", s.suggested);
                row.put("unprotected", s.unprotected);
            }
            sourceRows.add(row);
        }
        out.put("scanStatus", piiVisible
                ? Map.of("scanned", scanned, "notScanned", (long) sources.size() - scanned, "sources", sourceRows)
                : Map.of("sources", sourceRows));

        // ---------------------------------------------------------------------------- monthly trend
        TreeMap<YearMonth, Month> trend = new TreeMap<>();
        for (YearMonth m = first; !m.isAfter(last); m = m.plusMonths(1)) trend.put(m, new Month());
        long approvals = 0;
        if (piiVisible) discoveryTrend(trend, scanEvents, from, byId);
        if (provisionVisible || syntheticVisible) approvals = provisionTrend(trend, from, provisionVisible, syntheticVisible);
        if (syntheticVisible) syntheticTrend(trend, from, caller);
        List<Map<String, Object>> trendRows = new ArrayList<>();
        long failedRuns = 0;
        for (Map.Entry<YearMonth, Month> e : trend.entrySet()) {
            Month m = e.getValue();
            failedRuns += m.failed;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", e.getKey().toString());
            row.put("discovery", piiVisible ? m.discovery : null);
            row.put("masking", provisionVisible ? m.masking : null);
            row.put("synthetic", syntheticVisible ? m.synthetic : null);
            row.put("failed", m.failed);
            row.put("durationMinutes", Math.round(m.durationSeconds / 6.0) / 10.0);
            trendRows.add(row);
        }
        out.put("trend", trendRows);

        // -------------------------------------------------------------------------- action required
        List<Map<String, Object>> actions = new ArrayList<>();
        if (piiVisible) {
            long unprotectedSources = stats.values().stream().filter(s -> s.unprotected > 0).count();
            if (unprotectedSources > 0) actions.add(action("UNPROTECTED_PII", "high", unprotectedSources,
                    plural(unprotectedSources, "data source has", "data sources have") + " approved PII without a masking rule",
                    unprotected + " PII column" + (unprotected == 1 ? "" : "s") + " would be copied unmasked", "/masking"));
            if (suggested > 0) actions.add(action("REVIEW", "medium", suggested,
                    plural(suggested, "PII finding is", "PII findings are") + " waiting for review",
                    "Approve or mark Not PII before generating policies", "/pii-discovery"));
            long neverScanned = sources.stream()
                    .filter(ds -> !"TARGET".equalsIgnoreCase(String.valueOf(ds.getRole())))
                    .filter(ds -> stats.get(ds.getId()).lastScan == null).count();
            if (neverScanned > 0) actions.add(action("NOT_SCANNED", "medium", neverScanned,
                    plural(neverScanned, "data source has", "data sources have") + " never been scanned for PII",
                    "No findings is not evidence of no PII", "/pii-discovery"));
        }
        if (failedRuns > 0) actions.add(action("FAILED_RUNS", "high", failedRuns,
                plural(failedRuns, "run", "runs") + " failed in the selected period",
                "Inspect the evidence before retrying", "/run-diagnostics"));
        if (approvals > 0) actions.add(action("APPROVALS", "medium", approvals,
                plural(approvals, "job is", "jobs are") + " waiting for approval", "Approve or reject in the job monitor", "/datascope"));
        out.put("actions", actions);

        out.put("events", auditVisible ? recentEvents(caller) : null);
        return out;
    }

    // ------------------------------------------------------------------------------------ coverage

    /** Approved PII columns that no masking rule (other than PASSTHROUGH) covers, per data source. */
    private void countUnprotected(Map<Long, SourceStats> stats) {
        Map<Long, Long> policySource = new HashMap<>();
        for (MaskingPolicyEntity p : policies.findAll()) policySource.put(p.getId(), p.getDataSourceId());
        Map<String, List<RuleScope>> covered = new HashMap<>();
        for (MaskingRuleEntity r : rules.findAll()) {
            if (r.getTableName() == null || r.getColumnName() == null) continue;
            if ("PASSTHROUGH".equalsIgnoreCase(String.valueOf(r.getFunction()))) continue;
            if (!policySource.containsKey(r.getPolicyId())) continue;
            covered.computeIfAbsent(key(r.getTableName(), r.getColumnName()), k -> new ArrayList<>())
                    .add(new RuleScope(policySource.get(r.getPolicyId()), r.getSchemaName()));
        }
        for (Object[] row : classifications.approvedColumns()) {
            SourceStats s = stats.get(asLong(row[0]));
            if (s == null) continue;
            Long ds = asLong(row[0]);
            String schema = row[1] == null ? null : String.valueOf(row[1]);
            List<RuleScope> scopes = covered.getOrDefault(key(String.valueOf(row[2]), String.valueOf(row[3])), List.of());
            boolean protectedColumn = scopes.stream().anyMatch(scope ->
                    (scope.dataSourceId() == null || scope.dataSourceId().equals(ds))
                            && (scope.schema() == null || schema == null || scope.schema().equalsIgnoreCase(schema)));
            if (!protectedColumn) s.unprotected++;
        }
    }

    private static String key(String table, String column) {
        return table.toLowerCase(Locale.ROOT) + "|" + column.toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------------------ run evidence

    /** DISCOVERY_SCAN audit events (written for every completed scan) for visible data sources. */
    private List<ScanEvent> scanEvents(Map<String, DataSourceEntity> byName) {
        List<ScanEvent> out = new ArrayList<>();
        jdbc.query("SELECT detail, created_at FROM audit_events WHERE action = 'DISCOVERY_SCAN' ORDER BY id DESC LIMIT 20000",
                (ResultSet rs) -> {
                    String detail = rs.getString(1);
                    Matcher m = detail == null ? null : SCAN_SOURCE.matcher(detail);
                    if (m == null || !m.find()) return;
                    DataSourceEntity ds = byName.get(m.group(1));
                    if (ds == null) return;
                    out.add(new ScanEvent(ds.getId(), instant(rs, 2), detail));
                });
        return out;
    }

    private void discoveryTrend(TreeMap<YearMonth, Month> trend, List<ScanEvent> scans, Instant from,
                                Map<Long, DataSourceEntity> byId) {
        for (ScanEvent e : scans) {
            if (e.at() == null || e.at().isBefore(from)) continue;
            Month m = trend.get(month(e.at()));
            if (m != null) m.discovery++;
        }
        // Background scan jobs: QUEUED names the data source; COMPLETED / FAILED share its job id.
        Map<String, Instant> queuedAt = new HashMap<>();
        Map<String, Long> queuedSource = new HashMap<>();
        List<Object[]> ends = new ArrayList<>();
        jdbc.query("SELECT action, resource_id, detail, created_at FROM audit_events WHERE action IN "
                        + "('DISCOVERY_JOB_QUEUED', 'DISCOVERY_JOB_COMPLETED', 'DISCOVERY_JOB_FAILED') AND created_at >= ? "
                        + "ORDER BY id LIMIT 50000",
                (ResultSet rs) -> {
                    String action = rs.getString(1);
                    String job = rs.getString(2);
                    if (job == null) return;
                    if ("DISCOVERY_JOB_QUEUED".equals(action)) {
                        Matcher m = QUEUED_SOURCE.matcher(String.valueOf(rs.getString(3)));
                        if (m.find()) queuedSource.put(job, Long.parseLong(m.group(1)));
                        queuedAt.put(job, instant(rs, 4));
                    } else {
                        ends.add(new Object[]{action, job, instant(rs, 4)});
                    }
                }, Timestamp.from(from));
        for (Object[] end : ends) {
            String job = (String) end[1];
            Long source = queuedSource.get(job);
            if (source == null || !byId.containsKey(source)) continue;
            Instant finished = (Instant) end[2];
            Month m = finished == null ? null : trend.get(month(finished));
            if (m == null) continue;
            if ("DISCOVERY_JOB_FAILED".equals(end[0])) m.failed++;
            Instant started = queuedAt.get(job);
            if (started != null && finished.isAfter(started)) m.durationSeconds += Duration.between(started, finished).toSeconds();
        }
    }

    /** Provisioning jobs by month (SYNTHETIC_LOAD counts as synthetic); returns jobs awaiting approval. */
    private long provisionTrend(TreeMap<YearMonth, Month> trend, Instant from, boolean provisionVisible, boolean syntheticVisible) {
        long[] approvals = {0};
        jdbc.query("SELECT job_type, status, created_at, started_at, finished_at, owner_user_id, owner_group_id, visibility "
                        + "FROM provision_jobs WHERE started_at >= ? OR status = 'AWAITING_APPROVAL'",
                (ResultSet rs) -> {
                    Long owner = nullableLong(rs, 6);
                    Long group = nullableLong(rs, 7);
                    if (!ownership.canSee(owner, group, rs.getString(8))) return;
                    boolean synthetic = "SYNTHETIC_LOAD".equalsIgnoreCase(rs.getString(1));
                    if (synthetic ? !syntheticVisible : !provisionVisible) return;
                    String status = String.valueOf(rs.getString(2)).toUpperCase(Locale.ROOT);
                    if ("AWAITING_APPROVAL".equals(status)) approvals[0]++;
                    Instant started = instant(rs, 4);
                    Instant finished = instant(rs, 5);
                    // A run counts in the month it started; queued or awaiting-approval jobs have not run.
                    if (started == null || started.isBefore(from)) return;
                    Month m = trend.get(month(started));
                    if (m == null) return;
                    if (synthetic) m.synthetic++; else m.masking++;
                    if ("FAILED".equals(status)) m.failed++;
                    if (started != null && finished != null && finished.isAfter(started))
                        m.durationSeconds += Duration.between(started, finished).toSeconds();
                }, Timestamp.from(from));
        return approvals[0];
    }

    private void syntheticTrend(TreeMap<YearMonth, Month> trend, Instant from, Optional<AccessPrincipal> caller) {
        boolean all = caller.isEmpty() || caller.get().isAdmin();
        Long userId = caller.map(AccessPrincipal::userId).orElse(null);
        String username = caller.map(AccessPrincipal::username).orElse(null);
        jdbc.query("SELECT status, started_at, finished_at, owner_user_id, owner_username FROM synthetic_generation_jobs WHERE started_at >= ?",
                (ResultSet rs) -> {
                    if (!all) {
                        Long owner = nullableLong(rs, 4);
                        String ownerName = rs.getString(5);
                        boolean mine = (owner != null && Objects.equals(owner, userId))
                                || (ownerName != null && ownerName.equalsIgnoreCase(username));
                        if (!mine) return;
                    }
                    Instant started = instant(rs, 2);
                    Instant finished = instant(rs, 3);
                    Month m = started == null ? null : trend.get(month(started));
                    if (m == null) return;
                    m.synthetic++;
                    if ("FAILED".equalsIgnoreCase(rs.getString(1))) m.failed++;
                    if (finished != null && finished.isAfter(started)) m.durationSeconds += Duration.between(started, finished).toSeconds();
                }, Timestamp.from(from));
    }

    // ------------------------------------------------------------------------------ recent events

    private List<Map<String, Object>> recentEvents(Optional<AccessPrincipal> caller) {
        boolean global = caller.isEmpty() || caller.get().isAdmin();
        Long userId = caller.map(AccessPrincipal::userId).filter(Objects::nonNull).orElse(Long.MIN_VALUE);
        Set<Long> groups = caller.map(AccessPrincipal::groupIds).filter(g -> !g.isEmpty()).orElse(Set.of(Long.MIN_VALUE));
        Map<Long, AuditEventEntity> events = new HashMap<>();
        for (String category : EVENT_CATEGORIES) {
            auditEvents.searchScoped(global, userId, groups, "", "", category, "", "", Instant.EPOCH,
                    Instant.parse("9999-12-31T23:59:59Z"), "", PageRequest.of(0, 10))
                    .forEach(e -> events.put(e.getId(), e));
        }
        auditEvents.searchScoped(global, userId, groups, "", "", "", "FAILURE", "", Instant.EPOCH,
                        Instant.parse("9999-12-31T23:59:59Z"), "", PageRequest.of(0, 10))
                .forEach(e -> { if (!"AUTH".equals(e.getCategory()) && !"SECURITY".equals(e.getCategory())) events.put(e.getId(), e); });
        return events.values().stream()
                .sorted(Comparator.comparing(AuditEventEntity::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(AuditEventEntity::getId, Comparator.reverseOrder()))
                .limit(8)
                .map(ExecutiveDashboardService::event)
                .toList();
    }

    static Map<String, Object> event(AuditEventEntity e) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", e.getId());
        out.put("at", e.getCreatedAt() == null ? null : e.getCreatedAt().toString());
        out.put("action", e.getAction());
        out.put("category", e.getCategory());
        out.put("outcome", e.getOutcome());
        out.put("severity", e.getSeverity());
        out.put("actor", e.getActor());
        out.put("summary", summary(e));
        return out;
    }

    /** One readable sentence per event; free-text details are clipped. */
    static String summary(AuditEventEntity e) {
        String action = String.valueOf(e.getAction());
        String detail = e.getDetail() == null ? "" : e.getDetail();
        String resource = e.getResourceName() == null || e.getResourceName().isBlank() ? "" : e.getResourceName();
        switch (action) {
            case "DISCOVERY_SCAN" -> {
                Matcher source = SCAN_SOURCE.matcher(detail);
                Matcher schema = SCAN_SCHEMA.matcher(detail);
                Matcher findings = SCAN_FINDINGS.matcher(detail);
                String where = (source.find() ? source.group(1) : "a data source")
                        + (schema.find() && !"null".equals(schema.group(1)) && !schema.group(1).isBlank() ? " / " + schema.group(1) : "");
                return "PII scan of " + where + (findings.find() ? " found " + findings.group(1) + " finding" + ("1".equals(findings.group(1)) ? "" : "s") : " completed");
            }
            case "DISCOVERY_JOB_FAILED" -> { return "PII scan failed" + (resource.isEmpty() ? "" : " on " + resource); }
            case "DISCOVERY_JOB_COMPLETED" -> { return "PII scan job finished" + (resource.isEmpty() ? "" : " for " + resource); }
            case "POLICY_GENERATED" -> { return "Masking policy generated: " + clip(detail, 90); }
            case "CLASSIFICATIONS_APPROVED" -> { return "PII findings approved" + (detail.isEmpty() ? "" : ": " + clip(detail, 80)); }
            case "CLASSIFICATIONS_REJECTED" -> { return "Findings marked not PII" + (detail.isEmpty() ? "" : ": " + clip(detail, 80)); }
            default -> {
                String words = action.toLowerCase(Locale.ROOT).replace('_', ' ');
                words = Character.toUpperCase(words.charAt(0)) + words.substring(1);
                return words + (resource.isEmpty() ? "" : ": " + clip(resource, 80));
            }
        }
    }

    // ---------------------------------------------------------------------------------- helpers

    private static boolean allowed(Optional<AccessPrincipal> caller, String permission) {
        return caller.isEmpty() || caller.get().hasPermission(permission);
    }

    private static Map<String, Object> action(String kind, String severity, long count, String title, String detail, String href) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind);
        out.put("severity", severity);
        out.put("count", count);
        out.put("title", title);
        out.put("detail", detail);
        out.put("href", href);
        return out;
    }

    private static String plural(long n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    private static String clip(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > max ? t.substring(0, max - 1) + "…" : t;
    }

    private static YearMonth month(Instant at) {
        return YearMonth.from(at.atZone(ZoneOffset.UTC));
    }

    private static Instant later(Instant a, Instant b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isAfter(b) ? a : b;
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static Long nullableLong(ResultSet rs, int column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    private static long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : value == null ? Long.MIN_VALUE : Long.parseLong(String.valueOf(value));
    }

    private static Instant asInstant(Object value) {
        if (value instanceof Instant i) return i;
        if (value instanceof Timestamp t) return t.toInstant();
        if (value instanceof java.time.OffsetDateTime o) return o.toInstant();
        if (value instanceof java.time.LocalDateTime l) return l.toInstant(ZoneOffset.UTC);
        return null;
    }

    private static final class SourceStats {
        long approved;
        long suggested;
        long unprotected;
        Instant lastScan;
    }

    private static final class Month {
        long discovery;
        long masking;
        long synthetic;
        long failed;
        long durationSeconds;
    }

    private record RuleScope(Long dataSourceId, String schema) { }

    private record ScanEvent(Long sourceId, Instant at, String detail) { }

}
