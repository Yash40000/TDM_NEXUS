package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.datasource.SqlDialect;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.vault.MaskingSecretResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLXML;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded, target-only evidence for reviewing a completed Entity Architecture release.
 *
 * <p>The request deliberately contains no physical route or SQL. Those values are recovered from
 * the immutable execution plan and its latest application attempts, authorized again for the
 * current caller, resolved through JDBC metadata, and quoted with the target engine's identifier
 * rules. Returned values are the post-provision target values; approved PII that was passed through
 * (or whose legacy protection contract is unknown) is redacted before it leaves this service.</p>
 */
@Service
public class BusinessEntityReleasePreviewService {
    private static final Logger LOG = LoggerFactory.getLogger(BusinessEntityReleasePreviewService.class);
    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 20;
    private static final int MAX_TABLES = 50;
    private static final int MAX_COLUMNS_PER_TABLE = 250;
    private static final int MAX_TOTAL_CELLS = 20_000;
    private static final int MAX_CELL_TEXT = 256;
    private static final int MAX_CORRELATION_LOB_BYTES = 32 * 1024;
    private static final int MAX_CORRELATION_CLOB_CHARS = 16 * 1024;
    private static final int QUERY_TIMEOUT_SECONDS = 15;
    private static final int REQUEST_DEADLINE_SECONDS = 30;
    private static final int PREVIEW_WORKERS = 8;
    private static final int PREVIEW_QUEUE_CAPACITY = 32;
    private static final long REVIEW_TOKEN_TTL_SECONDS = 10 * 60L;
    private static final Set<String> COMPLETE = Set.of("COMPLETED", "COMPLETED_WITH_WARNINGS", "SUCCESS", "DONE");
    private static final Set<String> SAFE_SENSITIVE_ACTIONS = Set.of("MASK", "GENERATE", "LOOKUP", "SUPPRESS");
    private static final Set<String> APPROVED_PII = Set.of("APPROVED", "ACCEPTED", "CONFIRMED", "MANUAL");
    private static final Set<String> REJECTED_PII = Set.of("REJECTED", "NOT_PII", "IGNORED", "FALSE_POSITIVE");
    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();
    private static final ThreadPoolExecutor PREVIEW_EXECUTOR = boundedExecutor("release-preview", PREVIEW_WORKERS,
            PREVIEW_QUEUE_CAPACITY);
    private static final ThreadPoolExecutor CLEANUP_EXECUTOR = boundedExecutor("release-preview-cleanup", 2, 16);
    private static final ArrayBlockingQueue<Runnable> CLEANUP_RETRY_QUEUE = new ArrayBlockingQueue<>(32);
    private static final AtomicLong CLEANUP_REJECTIONS = new AtomicLong();

    private final BusinessEntityEnterpriseService enterprise;
    private final DataSourceService dataSources;
    private final ConnectionFactory connections;
    private final MaskingSecretResolver secrets;
    private final AuditService audit;
    private final long requestDeadlineMillis;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Autowired
    public BusinessEntityReleasePreviewService(BusinessEntityEnterpriseService enterprise,
                                               DataSourceService dataSources,
                                               ConnectionFactory connections,
                                               MaskingSecretResolver secrets,
                                               AuditService audit) {
        this(enterprise, dataSources, connections, secrets, audit,
                TimeUnit.SECONDS.toMillis(REQUEST_DEADLINE_SECONDS));
    }

    BusinessEntityReleasePreviewService(BusinessEntityEnterpriseService enterprise,
                                        DataSourceService dataSources,
                                        ConnectionFactory connections,
                                        MaskingSecretResolver secrets,
                                        AuditService audit,
                                        long requestDeadlineMillis) {
        this.enterprise = enterprise;
        this.dataSources = dataSources;
        this.connections = connections;
        this.secrets = secrets;
        this.audit = audit;
        this.requestDeadlineMillis = Math.max(1, requestDeadlineMillis);
    }

    public Map<String, Object> samples(Long planId, Integer requestedLimit) {
        // This deadline bounds external target work. The governance audit below remains synchronous
        // and reliable, so local audit persistence latency may be added after target work completes.
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestDeadlineMillis);
        int limit = Math.max(1, Math.min(MAX_LIMIT, requestedLimit == null ? DEFAULT_LIMIT : requestedLimit));

        // Both calls authorize the plan's Business Entity before any external connection is opened.
        Map<String, Object> plan = enterprise.executionPlan(planId);
        Map<String, Object> status = enterprise.executionStatus(planId);
        List<Map<String, Object>> applications = mapList(status.get("applications"));
        List<Map<String, Object>> required = applications.stream()
                .filter(application -> !Boolean.FALSE.equals(application.get("required"))).toList();
        if (required.isEmpty()) {
            throw ApiException.conflict("Launch the execution plan before reviewing release samples.");
        }
        List<Map<String, Object>> incomplete = required.stream()
                .filter(application -> !isComplete(application.get("status"))).toList();
        if (!incomplete.isEmpty()) {
            throw ApiException.conflict("Release samples are available after every required application run completes.");
        }

        Map<String, Object> frozen = object(plan.get("planJson"));
        boolean outputPlan = hasOutputTargets(frozen);
        List<Map<String, Object>> outputArtifacts = outputPlan
                ? mapList(enterprise.executionArtifacts(planId).get("items")) : List.of();
        List<Map<String, Object>> frozenMembers = mapList(frozen.get("members"));
        Map<Long, Map<String, Object>> frozenMemberById = new LinkedHashMap<>();
        for (Map<String, Object> member : frozenMembers) {
            Long id = number(member.get("memberId"));
            if (id != null) frozenMemberById.put(id, member);
        }
        List<String> runKeys = applications.stream().map(this::runKey).filter(Objects::nonNull)
                .sorted().toList();
        String releaseScope = "plan:" + planId + "|runs:" + String.join(",", runKeys);
        String correlationSecret = secrets.resolve().secret();
        if (correlationSecret == null || correlationSecret.isBlank()) {
            throw ApiException.conflict("Release sample correlation is unavailable because the masking key is not configured.");
        }

        Budget budget = new Budget(MAX_TABLES, MAX_TOTAL_CELLS);
        List<Map<String, Object>> applicationSamples = new ArrayList<>();
        for (Map<String, Object> application : applications) {
            if (!isComplete(application.get("status"))) continue; // optional incomplete routes do not block review
            applicationSamples.add(applicationSamples(planId, frozen, frozenMemberById, application,
                    outputArtifacts, limit, releaseScope, correlationSecret, budget, deadlineNanos));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("planId", planId);
        out.put("status", first(status.get("status"), status.get("lifecycleStatus"), status.get("operationalStatus")));
        out.put("generatedAt", Instant.now().toString());
        out.put("limit", limit);
        out.put("source", "TARGET_ONLY");
        out.put("applications", List.copyOf(applicationSamples));
        if (deadlineExceeded(deadlineNanos)) budget.truncated = true;
        out.put("truncated", budget.truncated);
        String coverageFingerprint = coverageFingerprint(applicationSamples);
        if (deadlineExceeded(deadlineNanos)) {
            budget.truncated = true;
            out.put("truncated", true);
        } else if (certifiable(status, runKeys, applicationSamples, budget.truncated)
                && (!outputPlan || outputEvidenceComplete(frozen, applications, outputArtifacts))) {
            String reviewToken = outputPlan
                    ? issueOutputReviewToken(planId, runKeys, coverageFingerprint,
                    outputEvidenceFingerprint(applicationSamples), Instant.now().getEpochSecond(), correlationSecret)
                    : issueReviewToken(planId, runKeys, coverageFingerprint,
                    Instant.now().getEpochSecond(), correlationSecret);
            if (deadlineExceeded(deadlineNanos)) {
                budget.truncated = true;
                out.put("truncated", true);
            } else {
                out.put("reviewToken", reviewToken);
            }
        }

        auditPreview(planId, plan, runKeys, applicationSamples);
        return out;
    }

    /**
     * Verifies that certification follows a recent, complete target review of the current attempts.
     * The token contains only signed plan/run/coverage digests and a timestamp; it never contains
     * sampled values, SQL, credentials, or physical route identifiers.
     */
    public void assertCertificationReview(Long planId, String reviewToken) {
        Map<String, Object> plan = enterprise.executionPlan(planId); // entity/tenant authorization before token evaluation
        Map<String, Object> frozen = object(plan.get("planJson"));
        boolean outputPlan = hasOutputTargets(frozen);
        Map<String, Object> status = enterprise.executionStatus(planId);
        List<Map<String, Object>> applications = mapList(status.get("applications"));
        List<String> runKeys = applications.stream().map(this::runKey).filter(Objects::nonNull)
                .sorted().toList();
        boolean requiredComplete = applications.stream()
                .filter(application -> !Boolean.FALSE.equals(application.get("required")))
                .allMatch(application -> isComplete(application.get("status")));
        if (applications.isEmpty() || runKeys.isEmpty() || !requiredComplete
                || !reconciledWithCurrentRuns(status, runKeys)) {
            throw reviewConflict();
        }

        String secret = secrets.resolve().secret();
        if (secret == null || secret.isBlank() || reviewToken == null || reviewToken.isBlank()
                || reviewToken.length() > 2_048) {
            throw reviewConflict();
        }
        try {
            String[] tokenParts = reviewToken.split("\\.", -1);
            if (tokenParts.length != 2) throw reviewConflict();
            byte[] payloadBytes = Base64.getUrlDecoder().decode(tokenParts[0]);
            byte[] suppliedSignature = Base64.getUrlDecoder().decode(tokenParts[1]);
            byte[] expectedSignature = reviewTokenSignature(secret, payloadBytes);
            if (!MessageDigest.isEqual(expectedSignature, suppliedSignature)) throw reviewConflict();

            String[] payload = new String(payloadBytes, StandardCharsets.UTF_8).split("\\n", -1);
            boolean v1 = payload.length == 5 && "v1".equals(payload[0]);
            boolean v2 = payload.length == 6 && "v2".equals(payload[0]);
            if ((!v1 && !v2) || !String.valueOf(planId).equals(payload[1])
                    || (outputPlan && !v2) || (!outputPlan && !v1)) throw reviewConflict();
            long issuedAt = Long.parseLong(payload[2]);
            long now = Instant.now().getEpochSecond();
            if (issuedAt > now + 30 || issuedAt < now - REVIEW_TOKEN_TTL_SECONDS) throw reviewConflict();
            if (!sha256(String.join("\n", runKeys)).equals(payload[3])
                    || !payload[4].matches("[0-9a-f]{64}")) throw reviewConflict();
            if (v2) {
                List<Map<String, Object>> artifacts = mapList(enterprise.executionArtifacts(planId).get("items"));
                if (!outputEvidenceComplete(frozen, applications, artifacts)
                        || !outputEvidenceFingerprint(frozen, applications, artifacts).equals(payload[5])) {
                    throw reviewConflict();
                }
            }
        } catch (ApiException error) {
            throw error;
        } catch (Exception error) {
            throw reviewConflict();
        }

        Map<String, Object> metadata = Map.of(
                "planId", planId,
                "runCount", runKeys.size(),
                "reviewedAt", Instant.now().toString());
        audit.record(actor(), "BUSINESS_ENTITY_RELEASE_SAMPLE_REVIEW_ACCEPTED", "PROVISIONING",
                "business-entity-execution-plan", String.valueOf(planId), null,
                "SUCCESS", "Accepted bounded release sample review evidence.", write(metadata));
    }

    String issueReviewToken(Long planId, List<String> runKeys, String coverageFingerprint, long issuedAtEpochSecond) {
        String secret = secrets.resolve().secret();
        if (secret == null || secret.isBlank()) {
            throw ApiException.conflict("Release sample review is unavailable because the masking key is not configured.");
        }
        return issueReviewToken(planId, runKeys, coverageFingerprint, issuedAtEpochSecond, secret);
    }

    private String issueReviewToken(Long planId, List<String> runKeys, String coverageFingerprint,
                                    long issuedAtEpochSecond, String secret) {
        try {
            String payload = String.join("\n", "v1", String.valueOf(planId), String.valueOf(issuedAtEpochSecond),
                    sha256(String.join("\n", runKeys.stream().sorted().toList())), coverageFingerprint);
            byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes) + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(reviewTokenSignature(secret, payloadBytes));
        } catch (ApiException error) {
            throw error;
        } catch (Exception error) {
            throw ApiException.conflict("Release sample review evidence could not be signed.");
        }
    }

    private String issueOutputReviewToken(Long planId, List<String> runKeys, String coverageFingerprint,
                                          String artifactFingerprint, long issuedAtEpochSecond, String secret) {
        try {
            String payload = String.join("\n", "v2", String.valueOf(planId), String.valueOf(issuedAtEpochSecond),
                    sha256(String.join("\n", runKeys.stream().sorted().toList())), coverageFingerprint,
                    artifactFingerprint);
            byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes) + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(reviewTokenSignature(secret, payloadBytes));
        } catch (ApiException error) {
            throw error;
        } catch (Exception error) {
            throw ApiException.conflict("Release sample review evidence could not be signed.");
        }
    }

    private static byte[] reviewTokenSignature(String secret, byte[] payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update("business-entity-release-review-v1".getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 0);
        return mac.doFinal(payload);
    }

    private static ApiException reviewConflict() {
        return ApiException.conflict("A recent successful sample review of the reconciled current release is required before certification.");
    }

    private Map<String, Object> applicationSamples(Long planId,
                                                   Map<String, Object> frozen,
                                                   Map<Long, Map<String, Object>> frozenMemberById,
                                                   Map<String, Object> application,
                                                   List<Map<String, Object>> outputArtifacts,
                                                   int limit,
                                                   String releaseScope,
                                                   String secret,
                                                   Budget budget,
                                                   long deadlineNanos) {
        String sliceKey = text(application.get("applicationSlice"));
        Map<String, Object> spec = object(application.get("specJson"));
        Map<String, Object> slice = findSlice(frozen, sliceKey);
        String targetType = upper(firstText(application.get("targetType"), spec.get("targetType"),
                slice.get("targetType")), "DATABASE");
        if ("SQL".equals(targetType)) targetType = "SQL_SCRIPT";
        Long targetId = number(application.get("targetDataSourceId"));
        String targetSchema = firstText(application.get("targetSchema"), spec.get("targetSchema"), slice.get("targetSchema"));
        String loadAction = upper(firstText(application.get("loadAction"), spec.get("loadAction"), slice.get("loadAction")), "");
        String targetPrep = upper(firstText(application.get("targetPrep"), spec.get("targetPrep"), slice.get("targetPrep")), "");
        // A REPLACE label alone does not prove isolation: only frozen preparation evidence showing
        // the target table was cleared makes these rows attributable to this release alone.
        String evidenceScope = targetPrep.contains("DELETE") || targetPrep.contains("TRUNCATE")
                || "TRUNCATE_ONLY".equals(loadAction)
                ? "RELEASE_ISOLATED" : "TARGET_CURRENT";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applicationSlice", sliceKey);
        out.put("label", first(application.get("applicationSliceLabel"), application.get("name"), slice.get("label"), sliceKey));
        out.put("required", !Boolean.FALSE.equals(application.get("required")));
        out.put("status", upper(text(application.get("status")), "COMPLETED"));
        out.put("evidenceScope", evidenceScope);
        out.put("targetType", targetType);

        if (!"DATABASE".equals(targetType)) {
            String outputTargetType = targetType;
            List<Map<String, Object>> artifacts = applicationArtifacts(application, slice, outputTargetType, outputArtifacts);
            List<Map<String, Object>> safeArtifacts = artifacts.stream().map(this::safeArtifactEvidence).toList();
            Long expectedRows = expectedOutputRows(application);
            long ready = artifacts.stream().filter(artifact -> usableOutputEvidence(outputTargetType, artifact, expectedRows)).count();
            out.put("targetDataSourceName", null);
            out.put("targetEngine", targetType);
            out.put("targetSchema", null);
            out.put("evidenceScope", "OUTPUT_ARTIFACT");
            out.put("artifacts", safeArtifacts);
            out.put("tables", List.of());
            out.put("coverage", coverage(1, ready > 0 ? 1 : 0, ready > 0 ? 0 : 1));
            if (ready == 0 && !Boolean.FALSE.equals(application.get("required"))) out.put("status", "ERROR");
            return out;
        }

        if (targetId == null) {
            // Mainframe/file applications do not expose JDBC target records through this endpoint.
            out.put("targetDataSourceName", application.get("targetDataSourceName"));
            out.put("targetEngine", application.get("targetEngine"));
            out.put("targetSchema", targetSchema);
            out.put("tables", List.of());
            out.put("coverage", coverage(1, 0, 1));
            if (!Boolean.FALSE.equals(application.get("required"))) out.put("status", "ERROR");
            return out;
        }

        // Object-level tenant authorization and target capability are re-evaluated at preview time.
        DataSourceEntity target = dataSources.getTargetCapable(targetId);
        out.put("targetDataSourceName", target.getName());
        out.put("targetEngine", target.getKind());
        out.put("targetSchema", targetSchema);

        List<TableRoute> routes = tableRoutes(frozen, frozenMemberById, application, spec, slice);
        List<Map<String, Object>> tables = new ArrayList<>();
        for (TableRoute route : routes) {
            if (deadlineExceeded(deadlineNanos) || !budget.takeTable()) {
                budget.truncated = true;
                break;
            }
            tables.add(previewTableBounded(target, targetSchema, route, limit, releaseScope, secret,
                    budget, deadlineNanos));
        }
        int sampled = (int) tables.stream().filter(table -> Set.of("READY", "EMPTY").contains(table.get("status"))).count();
        int errors = (int) tables.stream().filter(table -> "ERROR".equals(table.get("status"))).count();
        Map<String, Object> coverage = coverage(routes.size(), sampled, errors);
        if (!Boolean.TRUE.equals(coverage.get("complete")) && !Boolean.FALSE.equals(application.get("required"))) {
            out.put("status", "ERROR");
        }
        out.put("tables", List.copyOf(tables));
        out.put("coverage", coverage);
        return out;
    }

    private List<TableRoute> tableRoutes(Map<String, Object> frozen,
                                         Map<Long, Map<String, Object>> frozenMemberById,
                                         Map<String, Object> application,
                                         Map<String, Object> spec,
                                         Map<String, Object> slice) {
        List<Map<String, Object>> members = mapList(spec.get("applicationSliceMembers"));
        if (members.isEmpty()) members = mapList(slice.get("members"));
        List<Map<String, Object>> enriched = new ArrayList<>();
        for (Map<String, Object> member : members) {
            Map<String, Object> merged = new LinkedHashMap<>();
            Map<String, Object> frozenMember = frozenMemberById.get(number(member.get("memberId")));
            if (frozenMember != null) merged.putAll(frozenMember);
            merged.putAll(member);
            enriched.add(merged);
        }

        String applicationId = enriched.stream().map(member -> text(member.get("applicationId")))
                .filter(Objects::nonNull).findFirst().orElse(null);
        if (enriched.isEmpty() && applicationId != null) {
            for (Map<String, Object> member : frozenMemberById.values()) {
                if (same(applicationId, text(member.get("applicationId")))) enriched.add(member);
            }
        }

        Map<String, String> mappings = stringMap(firstNonEmptyMap(spec.get("targetTableMappings"),
                slice.get("targetTableMappings")));
        List<Map<String, Object>> rules = mapList(application.get("fieldRuleDefinitions"));
        if (rules.isEmpty()) rules = mapList(spec.get("fieldRules"));
        if (rules.isEmpty()) rules = mapList(frozen.get("fieldRules"));
        boolean explicitContract = Boolean.TRUE.equals(application.get("explicitFieldActionContract"))
                || Boolean.TRUE.equals(frozen.get("architectureConfigured"));
        boolean legacyUnknown = !explicitContract || rules.isEmpty();

        Map<String, ReportedTable> reportedTables = new LinkedHashMap<>();
        for (Map<String, Object> state : mapList(application.get("tableStates"))) {
            String table = firstText(state.get("table"), state.get("name"), state.get("physicalTable"));
            if (table == null || "__meta__".equalsIgnoreCase(table)) continue;
            Long actualRows = number(first(state.get("rowsDone"), state.get("rowsProcessed"), state.get("rows")));
            Long plannedRows = number(first(state.get("rowsTotal"), state.get("plannedRows")));
            reportedTables.put(fold(table), new ReportedTable(table,
                    actualRows == null ? 0L : actualRows,
                    plannedRows == null ? 0L : plannedRows));
        }

        List<TableRoute> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String operation = upper(text(frozen.get("operationType")), "");
        for (Map<String, Object> member : enriched) {
            if ("SYNTHETIC".equals(operation) && Boolean.FALSE.equals(member.get("includeInSynthetic"))) continue;
            if (!"SYNTHETIC".equals(operation) && Boolean.FALSE.equals(member.get("includeInSubset"))) continue;
            String sourceTable = text(member.get("table"));
            if (sourceTable == null) continue;
            String targetTable = mappings.getOrDefault(fold(sourceTable), sourceTable);
            if (!seen.add(fold(targetTable))) continue;

            String memberApplication = firstText(member.get("applicationId"), applicationId);
            List<Map<String, Object>> tableRules = rules.stream()
                    .filter(rule -> same(sourceTable, text(rule.get("table"))))
                    .filter(rule -> text(rule.get("sliceId")) == null || memberApplication == null
                            || same(memberApplication, text(rule.get("sliceId"))))
                    .toList();
            Map<String, Set<String>> relationshipDomains = relationshipDomains(
                    frozen, memberApplication, sourceTable);
            ReportedTable reported = reportedTables.get(fold(targetTable));
            if (reported == null) reported = reportedTables.get(fold(sourceTable));
            out.add(new TableRoute(sourceTable, targetTable, tableRules, relationshipDomains,
                    legacyUnknown, reported == null ? 0L : reported.actualRows()));
        }

        if (out.isEmpty()) {
            for (ReportedTable reported : reportedTables.values()) {
                if (seen.add(fold(reported.physicalTable()))) {
                    out.add(new TableRoute(reported.physicalTable(), reported.physicalTable(), List.of(),
                            Map.of(), true, reported.actualRows()));
                }
            }
        }
        return List.copyOf(out);
    }

    private Map<String, Object> previewTableBounded(DataSourceEntity target,
                                                    String requestedSchema,
                                                    TableRoute route,
                                                    int requestedLimit,
                                                    String releaseScope,
                                                    String secret,
                                                    Budget sharedBudget,
                                                    long deadlineNanos) {
        try {
            DataSourceService.validateMetadataReference(requestedSchema, route.targetTable(), null);
        } catch (ApiException invalidReference) {
            return tableError(route, "The frozen target schema or table identifier is invalid.");
        }
        int availableCells = sharedBudget.remainingCells;
        Budget workerBudget = new Budget(0, availableCells);
        PreviewOperation operation = new PreviewOperation();
        AccessPrincipal principal = AccessContext.current().orElse(null);
        String accessToken = AccessContext.currentToken().orElse(null);
        Future<Map<String, Object>> future;
        try {
            future = PREVIEW_EXECUTOR.submit(() -> AccessContext.callAs(principal, accessToken,
                    () -> previewTable(target, requestedSchema, route, requestedLimit, releaseScope,
                            secret, workerBudget, deadlineNanos, operation)));
        } catch (RejectedExecutionException unavailable) {
            sharedBudget.truncated = true;
            return tableError(route, "Release preview capacity is temporarily unavailable.");
        }

        int waitMillis = remainingDeadlineMillis(deadlineNanos);
        if (waitMillis < 1) {
            cancelPreview(future, operation);
            sharedBudget.truncated = true;
            return tableError(route, "Release preview deadline reached.");
        }
        try {
            Map<String, Object> result = future.get(waitMillis, TimeUnit.MILLISECONDS);
            sharedBudget.consume(availableCells - workerBudget.remainingCells);
            sharedBudget.truncated |= workerBudget.truncated;
            return result;
        } catch (TimeoutException timeout) {
            cancelPreview(future, operation);
            sharedBudget.truncated = true;
            return tableError(route, "Release preview deadline reached.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cancelPreview(future, operation);
            sharedBudget.truncated = true;
            return tableError(route, "Release preview was interrupted.");
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof ApiException api
                    && (api.getStatus().value() == 401 || api.getStatus().value() == 403)) throw api;
            return tableError(route, "Target table metadata or sample rows are unavailable.");
        }
    }

    private static void cancelPreview(Future<?> future, PreviewOperation operation) {
        operation.cancelAsync();
        future.cancel(true);
        PREVIEW_EXECUTOR.purge();
    }

    private Map<String, Object> previewTable(DataSourceEntity target,
                                             String requestedSchema,
                                             TableRoute route,
                                             int requestedLimit,
                                             String releaseScope,
                                             String secret,
                                             Budget budget,
                                             long deadlineNanos,
                                             PreviewOperation operation) {
        try {
            operation.checkpoint(deadlineNanos);
            Map<String, List<Map<String, Object>>> rulesByColumn = new LinkedHashMap<>();
            for (Map<String, Object> rule : route.rules()) {
                String column = text(rule.get("column"));
                if (column != null) rulesByColumn.computeIfAbsent(fold(column), ignored -> new ArrayList<>()).add(rule);
            }

            try {
            try (Connection connection = connections.openPooled(target)) {
                operation.registerConnection(connection, deadlineNanos);
                int originalNetworkTimeout = -1;
                try {
                int remainingNetworkMillis = remainingDeadlineMillis(deadlineNanos);
                if (remainingNetworkMillis < 1) throw new PreviewDeadlineException();
                try { originalNetworkTimeout = connection.getNetworkTimeout(); } catch (Exception ignored) { }
                try {
                    connection.setNetworkTimeout(Runnable::run,
                            Math.min(QUERY_TIMEOUT_SECONDS * 1_000, remainingNetworkMillis));
                } catch (Exception ignored) { }
                operation.checkpoint(deadlineNanos);
                DataSourceService.ResolvedTableMetadata resolved = dataSources.resolveTableMetadata(
                        target.getId(), connection, requestedSchema, route.targetTable());
                operation.checkpoint(deadlineNanos);
                String schema = nullableText(resolved.reference().get("schema"));
                String table = text(resolved.reference().get("table"));
                List<Map<String, Object>> metadata = resolved.columns();
                if (metadata.size() > MAX_COLUMNS_PER_TABLE) {
                    return tableError(route, "Target table exceeds the bounded preview column limit.");
                }
                try { connection.setReadOnly(true); } catch (Exception ignored) { }
                try { connection.setAutoCommit(false); } catch (Exception ignored) { }
                List<String> primaryKeys = primaryKeys(connection, target, schema, table);

                List<PreviewColumn> columns = new ArrayList<>();
                for (Map<String, Object> column : metadata.stream()
                        .sorted(Comparator.comparingLong(value -> numberOr(value.get("ordinal"), Long.MAX_VALUE))).toList()) {
                    String name = text(column.get("column"));
                    if (name == null) continue;
                    List<Map<String, Object>> columnRules = rulesByColumn.getOrDefault(fold(name), List.of());
                    if (columnRules.stream().anyMatch(rule -> text(rule.get("fieldPath")) == null
                            && "SUPPRESS".equals(ruleAction(rule)))) continue;

                    Set<String> actions = new LinkedHashSet<>();
                    Set<String> piiTypes = new LinkedHashSet<>();
                    Set<String> domains = new LinkedHashSet<>();
                    boolean pii = false;
                    boolean redact = route.legacyUnknown();
                    boolean protectedValue = false;
                    String ruleDataType = null;
                    for (Map<String, Object> rule : columnRules) {
                        String action = ruleAction(rule);
                        actions.add(action);
                        boolean safeAction = SAFE_SENSITIVE_ACTIONS.contains(action)
                                && !("GENERATE".equals(action)
                                && "REFERENCE_TABLE".equalsIgnoreCase(text(rule.get("generator"))));
                        protectedValue |= safeAction;
                        String piiType = text(rule.get("piiType"));
                        String piiStatus = upper(text(rule.get("piiStatus")), "");
                        boolean sensitive = !REJECTED_PII.contains(piiStatus)
                                && (piiType != null || APPROVED_PII.contains(piiStatus)
                                || Boolean.TRUE.equals(rule.get("pii")));
                        pii |= sensitive;
                        if (sensitive && !safeAction) redact = true;
                        if (piiType != null) piiTypes.add(piiType);
                        String dependencyGroup = text(rule.get("dependencyGroup"));
                        if (dependencyGroup != null) domains.add("dep:" + fold(dependencyGroup));
                        if (ruleDataType == null) ruleDataType = text(rule.get("dataType"));
                    }
                    domains.addAll(route.relationshipDomains().getOrDefault(fold(name), Set.of()));
                    String action = route.legacyUnknown() ? "UNKNOWN"
                            : actions.isEmpty() ? "PASSTHROUGH"
                            : actions.size() == 1 ? actions.iterator().next() : "MIXED";
                    String piiType = piiTypes.isEmpty() ? null
                            : piiTypes.size() == 1 ? piiTypes.iterator().next() : "MULTIPLE";
                    // A governed relationship is the authoritative cross-application identity
                    // domain. Dependency groups remain a fallback for fields without a link.
                    String correlationDomain = domains.stream()
                            .filter(domain -> domain.startsWith("rel:"))
                            .sorted().findFirst()
                            .orElseGet(() -> domains.stream().sorted().findFirst().orElse(null));
                    String dataType = firstText(ruleDataType, column.get("type"), "UNKNOWN");
                    columns.add(new PreviewColumn(name, dataType, pii, piiType, action, redact,
                            protectedValue, correlationDomain));
                }

                if (columns.isEmpty()) {
                    return route.reportedRows() > 0
                            ? tableError(route, "The completed run reported target rows, but no previewable target columns are visible.")
                            : tableResult(route, "EMPTY", List.of(), List.of(), null);
                }
                int effectiveLimit = Math.min(requestedLimit, budget.rowsAvailable(columns.size()));
                if (effectiveLimit < 1) {
                    budget.truncated = true;
                    return tableError(route, "Release preview response limit reached.");
                }
                if (effectiveLimit < requestedLimit) budget.truncated = true;
                if (deadlineExceeded(deadlineNanos)) {
                    budget.truncated = true;
                    return tableError(route, "Release preview deadline reached.");
                }

                String select = String.join(", ", columns.stream().map(column -> {
                    try { return quote(connection, column.name()); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                }).toList());
                String orderBy = primaryKeys.isEmpty() ? "" : " ORDER BY " + String.join(", ",
                        primaryKeys.stream().map(key -> {
                            try { return quote(connection, key); }
                            catch (Exception e) { throw new IllegalStateException(e); }
                        }).toList());
                String sql = "SELECT " + select + " FROM " + qualified(connection, schema, table) + orderBy;
                List<Map<String, Object>> rows = new ArrayList<>();
                try (Statement statement = connection.createStatement()) {
                    operation.registerStatement(statement, deadlineNanos);
                    statement.setMaxRows(effectiveLimit);
                    try { statement.setFetchSize(effectiveLimit); } catch (Exception ignored) { }
                    int remainingSeconds = remainingDeadlineSeconds(deadlineNanos);
                    if (remainingSeconds < 1) {
                        budget.truncated = true;
                        return tableError(route, "Release preview deadline reached.");
                    }
                    try { statement.setQueryTimeout(Math.min(QUERY_TIMEOUT_SECONDS, remainingSeconds)); }
                    catch (Exception ignored) { }
                    try (ResultSet result = statement.executeQuery(sql)) {
                        ResultSetMetaData resultMetadata = result.getMetaData();
                        while (result.next() && rows.size() < effectiveLimit) {
                            if (deadlineExceeded(deadlineNanos)) {
                                budget.truncated = true;
                                return tableError(route, "Release preview deadline reached.");
                            }
                            Map<String, Object> row = new LinkedHashMap<>();
                            for (int index = 1; index <= resultMetadata.getColumnCount(); index++) {
                                PreviewColumn column = columns.get(index - 1);
                                Object value = result.getObject(index);
                                row.put(column.name(), cell(value, column, releaseScope, secret, deadlineNanos));
                            }
                            rows.add(row);
                        }
                    }
                } finally {
                    operation.clearStatement();
                }
                budget.consume(rows.size() * columns.size());
                if (route.reportedRows() > 0 && rows.isEmpty()) {
                    return tableError(route, "The completed run reported target rows, but the live target sample is empty.");
                }
                String tableStatus = rows.isEmpty() ? "EMPTY" : "READY";
                return tableResult(route, tableStatus, columnResponse(columns), rows, null);
                } finally {
                    operation.clearStatement();
                    try { connection.rollback(); } catch (Exception ignored) { }
                    if (originalNetworkTimeout >= 0) {
                        try { connection.setNetworkTimeout(Runnable::run, originalNetworkTimeout); }
                        catch (Exception ignored) { }
                    }
                }
            }
            } finally {
                // Keep the cancellation handle registered until try-with-resources has completed
                // the pooled connection close/reset operation.
                operation.clearConnection();
            }
        } catch (PreviewDeadlineException error) {
            budget.truncated = true;
            return tableError(route, "Release preview deadline reached.");
        } catch (ApiException error) {
            if (error.getStatus().value() == 401 || error.getStatus().value() == 403) throw error;
            return tableError(route, "Target table metadata or sample rows are unavailable.");
        } catch (Exception error) {
            return tableError(route, "Target table metadata or sample rows are unavailable.");
        }
    }

    private Map<String, Object> cell(Object value, PreviewColumn column, String releaseScope, String secret,
                                     long deadlineNanos)
            throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        if (value == null) {
            out.put("state", "NULL");
            return out;
        }
        if (column.redact()) {
            out.put("state", "REDACTED");
        } else {
            out.put("state", column.protectedValue() ? "PROTECTED" : "VISIBLE");
            out.put("displayValue", display(value, deadlineNanos));
        }
        if (column.correlationDomain() != null) {
            String token = correlationToken(secret, releaseScope, column.correlationDomain(), value, deadlineNanos);
            if (token != null) out.put("correlationToken", token);
        }
        return out;
    }

    private String correlationToken(String secret, String releaseScope, String domain, Object value,
                                    long deadlineNanos) throws Exception {
        byte[] canonical = canonicalBytes(value, deadlineNanos);
        if (canonical == null) return null;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update(releaseScope.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 0);
        mac.update(domain.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 0);
        mac.update(canonical);
        return "ct_" + HexFormat.of().formatHex(mac.doFinal(), 0, 12);
    }

    private static byte[] canonicalBytes(Object value, long deadlineNanos) throws Exception {
        requireBeforeDeadline(deadlineNanos);
        if (value instanceof byte[] bytes) {
            return bytes.length <= MAX_CORRELATION_LOB_BYTES ? bytes.clone() : null;
        }
        if (value instanceof Blob blob) {
            if (blob.length() > MAX_CORRELATION_LOB_BYTES) return null;
            try (InputStream input = blob.getBinaryStream()) {
                return readBoundedBytes(input, MAX_CORRELATION_LOB_BYTES, deadlineNanos);
            }
        }
        String canonical;
        if (value instanceof Clob clob) {
            if (clob.length() > MAX_CORRELATION_CLOB_CHARS) return null;
            try (Reader reader = clob.getCharacterStream()) {
                canonical = readBoundedText(reader, MAX_CORRELATION_CLOB_CHARS, deadlineNanos);
            }
        } else if (value instanceof SQLXML xml) {
            try (Reader reader = xml.getCharacterStream()) {
                canonical = readBoundedText(reader, MAX_CORRELATION_CLOB_CHARS, deadlineNanos);
            }
        } else {
            canonical = canonical(value);
        }
        if (canonical == null) return null;
        byte[] encoded = canonical.trim().getBytes(StandardCharsets.UTF_8);
        return encoded.length <= MAX_CORRELATION_LOB_BYTES ? encoded : null;
    }

    private static byte[] readBoundedBytes(InputStream input, int maximum, long deadlineNanos) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.min(maximum, 8192));
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while (true) {
            requireBeforeDeadline(deadlineNanos);
            read = input.read(buffer, 0, Math.min(buffer.length, maximum + 1 - total));
            requireBeforeDeadline(deadlineNanos);
            if (read < 0) break;
            if (read == 0) continue;
            total += read;
            if (total > maximum) return null;
            out.write(buffer, 0, read);
            if (total == maximum) {
                requireBeforeDeadline(deadlineNanos);
                if (input.read() >= 0) return null;
                requireBeforeDeadline(deadlineNanos);
                break;
            }
        }
        return out.toByteArray();
    }

    private static String readBoundedText(Reader reader, int maximum, long deadlineNanos) throws Exception {
        StringBuilder out = new StringBuilder(Math.min(maximum, 4096));
        char[] buffer = new char[4096];
        int total = 0;
        int read;
        while (true) {
            requireBeforeDeadline(deadlineNanos);
            read = reader.read(buffer, 0, Math.min(buffer.length, maximum + 1 - total));
            requireBeforeDeadline(deadlineNanos);
            if (read < 0) break;
            if (read == 0) continue;
            total += read;
            if (total > maximum) return null;
            out.append(buffer, 0, read);
            if (total == maximum) {
                requireBeforeDeadline(deadlineNanos);
                if (reader.read() >= 0) return null;
                requireBeforeDeadline(deadlineNanos);
                break;
            }
        }
        return out.toString();
    }

    private static String canonical(Object value) {
        if (value instanceof BigDecimal decimal) return decimal.stripTrailingZeros().toPlainString();
        if (value instanceof Number number) {
            try { return new BigDecimal(String.valueOf(number)).stripTrailingZeros().toPlainString(); }
            catch (NumberFormatException ignored) { }
        }
        return String.valueOf(value).trim();
    }

    private static String display(Object value, long deadlineNanos) throws Exception {
        requireBeforeDeadline(deadlineNanos);
        if (value instanceof Blob blob) return "[binary " + blob.length() + " bytes]";
        if (value instanceof byte[] bytes) return "[binary " + bytes.length + " bytes]";
        String text;
        if (value instanceof Clob clob) {
            try (Reader reader = clob.getCharacterStream()) {
                text = readBoundedText(reader, MAX_CELL_TEXT + 1, deadlineNanos);
            }
            if (text == null) text = "[large text value exceeds preview limit]";
        } else if (value instanceof SQLXML xml) {
            try (Reader reader = xml.getCharacterStream()) {
                text = readBoundedText(reader, MAX_CELL_TEXT + 1, deadlineNanos);
            }
            if (text == null) text = "[structured value exceeds preview limit]";
        } else {
            text = String.valueOf(value);
        }
        return text.length() <= MAX_CELL_TEXT ? text : text.substring(0, MAX_CELL_TEXT) + "…";
    }

    private static List<String> primaryKeys(Connection connection, DataSourceEntity target,
                                            String schema, String table) throws Exception {
        boolean mysql = SqlDialect.of(target) == SqlDialect.MYSQL;
        String catalog = mysql ? (schema == null ? connection.getCatalog() : schema) : null;
        String schemaPattern = mysql ? null : schema;
        Map<Short, String> ordered = new java.util.TreeMap<>();
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet rows = metadata.getPrimaryKeys(catalog, schemaPattern, table)) {
            while (rows.next()) ordered.put(rows.getShort("KEY_SEQ"), rows.getString("COLUMN_NAME"));
        }
        return new ArrayList<>(ordered.values());
    }

    private static String qualified(Connection connection, String schema, String table) throws Exception {
        return schema == null || schema.isBlank() ? quote(connection, table)
                : quote(connection, schema) + "." + quote(connection, table);
    }

    private static String quote(Connection connection, String identifier) throws Exception {
        String quote = connection.getMetaData().getIdentifierQuoteString();
        if (quote == null || quote.isBlank()) quote = "\"";
        return quote + identifier.replace(quote, quote + quote) + quote;
    }

    private List<Map<String, Object>> columnResponse(List<PreviewColumn> columns) {
        return columns.stream().map(column -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", column.name());
            out.put("dataType", column.dataType());
            out.put("pii", column.pii());
            out.put("piiType", column.piiType());
            out.put("action", column.action());
            return out;
        }).toList();
    }

    private static Map<String, Object> tableResult(TableRoute route, String status,
                                                    List<Map<String, Object>> columns,
                                                    List<Map<String, Object>> rows,
                                                    String error) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sourceTable", route.sourceTable());
        out.put("targetTable", route.targetTable());
        out.put("status", status);
        out.put("columns", columns);
        out.put("rows", rows);
        if (error != null) out.put("error", error);
        return out;
    }

    private static Map<String, Object> tableError(TableRoute route, String error) {
        return tableResult(route, "ERROR", List.of(), List.of(), error);
    }

    private Map<String, Set<String>> relationshipDomains(Map<String, Object> frozen,
                                                          String applicationId,
                                                          String table) {
        if (applicationId == null || table == null) return Map.of();
        Map<String, Set<String>> graph = new LinkedHashMap<>();
        Map<String, RelationshipEndpoint> endpoints = new LinkedHashMap<>();
        for (Map<String, Object> relationship : mapList(frozen.get("relationships"))) {
            if (Boolean.FALSE.equals(relationship.get("enabled"))
                    || "NONE".equals(upper(text(relationship.get("preference")), "AUTO"))) continue;
            RelationshipEndpoint parent = new RelationshipEndpoint(text(relationship.get("parentSliceId")),
                    text(relationship.get("parentTable")), text(relationship.get("parentColumn")));
            RelationshipEndpoint child = new RelationshipEndpoint(text(relationship.get("childSliceId")),
                    text(relationship.get("childTable")), text(relationship.get("childColumn")));
            if (!parent.valid() || !child.valid()) continue;
            String parentKey = parent.key();
            String childKey = child.key();
            endpoints.put(parentKey, parent);
            endpoints.put(childKey, child);
            graph.computeIfAbsent(parentKey, ignored -> new LinkedHashSet<>()).add(childKey);
            graph.computeIfAbsent(childKey, ignored -> new LinkedHashSet<>()).add(parentKey);
        }

        Map<String, Set<String>> out = new LinkedHashMap<>();
        Set<String> visited = new LinkedHashSet<>();
        for (String start : graph.keySet().stream().sorted().toList()) {
            if (!visited.add(start)) continue;
            List<String> component = new ArrayList<>();
            List<String> pending = new ArrayList<>();
            pending.add(start);
            for (int index = 0; index < pending.size(); index++) {
                String current = pending.get(index);
                component.add(current);
                for (String neighbour : graph.getOrDefault(current, Set.of())) {
                    if (visited.add(neighbour)) pending.add(neighbour);
                }
            }
            component.sort(String::compareTo);
            String domain = "rel:" + sha256(String.join("\n", component)).substring(0, 24);
            for (String endpointKey : component) {
                RelationshipEndpoint endpoint = endpoints.get(endpointKey);
                if (endpoint != null && same(applicationId, endpoint.applicationId())
                        && same(table, endpoint.table())) {
                    out.computeIfAbsent(fold(endpoint.column()), ignored -> new LinkedHashSet<>()).add(domain);
                }
            }
        }
        Map<String, Set<String>> immutable = new LinkedHashMap<>();
        out.forEach((column, domains) -> immutable.put(column, Set.copyOf(domains)));
        return Map.copyOf(immutable);
    }

    private static String ruleAction(Map<String, Object> rule) {
        return upper(firstText(rule.get("executionAction"), rule.get("effectiveExecutionAction")), "PASSTHROUGH");
    }

    private boolean certifiable(Map<String, Object> status,
                                List<String> runKeys,
                                List<Map<String, Object>> applications,
                                boolean truncated) {
        if (truncated || runKeys.isEmpty() || applications.isEmpty()
                || !reconciledWithCurrentRuns(status, runKeys)) return false;
        return applications.stream().allMatch(application -> {
            Map<String, Object> coverage = object(application.get("coverage"));
            return !"ERROR".equals(application.get("status"))
                    && Boolean.TRUE.equals(coverage.get("complete"));
        });
    }

    private boolean reconciledWithCurrentRuns(Map<String, Object> status, List<String> currentRunKeys) {
        Map<String, Object> reconciliation = object(status.get("reconciliation"));
        if (!"PASSED".equalsIgnoreCase(text(reconciliation.get("status")))) return false;
        if (reconciliation.get("runKeys") instanceof List<?>) {
            return currentRunKeys.stream().sorted().toList().equals(sortedStrings(reconciliation.get("runKeys")));
        }
        // Compatibility for plans reconciled before stable cross-engine run keys were retained.
        // Only job-backed application sets are eligible for the numeric fallback; mixed/non-job
        // attempts must be reconciled again so identity cannot be inferred ambiguously.
        List<Map<String, Object>> applications = mapList(status.get("applications"));
        List<Long> currentJobIds = applications.stream().map(application -> number(application.get("jobId")))
                .filter(Objects::nonNull).sorted().toList();
        return !applications.isEmpty() && currentJobIds.size() == applications.size()
                && currentJobIds.equals(sortedLongs(reconciliation.get("runJobIds")));
    }

    private boolean hasOutputTargets(Map<String, Object> frozen) {
        return mapList(frozen.get("applicationSlices")).stream().anyMatch(slice ->
                !"DATABASE".equals(upper(text(slice.get("targetType")), "DATABASE")));
    }

    private List<Map<String, Object>> applicationArtifacts(Map<String, Object> application,
                                                            Map<String, Object> slice,
                                                            String targetType,
                                                            List<Map<String, Object>> artifacts) {
        String applicationSlice = firstText(application.get("applicationSlice"), slice.get("sliceKey"));
        String runId = text(first(application.get("runId"), application.get("engineRunId")));
        if (applicationSlice == null || runId == null) return List.of();
        return artifacts.stream().filter(artifact -> {
                    String artifactType = upper(text(artifact.get("targetType")), "");
                    if ("SQL".equals(artifactType)) artifactType = "SQL_SCRIPT";
                    if (!targetType.equals(artifactType)) return false;
                    String artifactSlice = text(artifact.get("applicationSlice"));
                    if (!same(applicationSlice, artifactSlice)) return false;
                    String artifactRun = text(artifact.get("engineRunId"));
                    return same(runId, artifactRun);
                })
                .sorted(Comparator.comparingLong(artifact -> -numberOr(artifact.get("artifactId"), -1)))
                .toList();
    }

    private Map<String, Object> safeArtifactEvidence(Map<String, Object> artifact) {
        Map<String, Object> safe = new LinkedHashMap<>();
        for (String key : List.of("artifactId", "fileName", "contentType", "sizeBytes", "sha256", "rowCount",
                "status", "createdAt", "expiresAt", "downloadUrl", "deliveryStatus", "httpStatus",
                "deliveredRows", "attempts", "endpointHost", "errorReference", "targetType")) {
            if (artifact.get(key) != null) safe.put(key, artifact.get(key));
        }
        return Map.copyOf(safe);
    }

    private boolean usableOutputEvidence(String targetType, Map<String, Object> artifact, Long expectedRows) {
        Long artifactId = number(artifact.get("artifactId"));
        Long rowCount = number(artifact.get("rowCount"));
        String sha = text(artifact.get("sha256"));
        Instant expiry = instant(artifact.get("expiresAt"));
        if (artifactId == null || rowCount == null || rowCount < 0
                || (expectedRows != null && !expectedRows.equals(rowCount)) || sha == null
                || !sha.matches("(?i)[0-9a-f]{64}") || expiry == null || !expiry.isAfter(Instant.now())) {
            return false;
        }
        if ("HTTP_API".equals(targetType)) {
            Long delivered = number(artifact.get("deliveredRows"));
            Long httpStatus = number(artifact.get("httpStatus"));
            return "DELIVERED".equals(upper(text(artifact.get("status")), ""))
                    && "DELIVERED".equals(upper(text(artifact.get("deliveryStatus")), ""))
                    && delivered != null && delivered.equals(rowCount)
                    && httpStatus != null && httpStatus >= 200 && httpStatus < 300;
        }
        return "READY".equals(upper(text(artifact.get("status")), ""));
    }

    private Long expectedOutputRows(Map<String, Object> application) {
        if (application.get("rowsProcessed") instanceof Number) return number(application.get("rowsProcessed"));
        long total = 0;
        boolean reported = false;
        for (Map<String, Object> state : mapList(application.get("tableStates"))) {
            Long rows = number(first(state.get("rowsDone"), state.get("rowsProcessed"),
                    state.get("rows"), state.get("plannedRows")));
            if (rows != null) {
                total = Math.addExact(total, rows);
                reported = true;
            }
        }
        return reported ? total : null;
    }

    private boolean outputEvidenceComplete(Map<String, Object> frozen,
                                           List<Map<String, Object>> applications,
                                           List<Map<String, Object>> artifacts) {
        for (Map<String, Object> slice : mapList(frozen.get("applicationSlices"))) {
            String frozenType = upper(text(slice.get("targetType")), "DATABASE");
            if ("SQL".equals(frozenType)) frozenType = "SQL_SCRIPT";
            if ("DATABASE".equals(frozenType) || Boolean.FALSE.equals(slice.get("required"))) continue;
            String sliceKey = text(slice.get("sliceKey"));
            if (sliceKey == null || applications.stream().noneMatch(application ->
                    !Boolean.FALSE.equals(application.get("required"))
                            && isComplete(application.get("status"))
                            && same(sliceKey, text(application.get("applicationSlice"))))) return false;
        }
        for (Map<String, Object> application : applications) {
            if (Boolean.FALSE.equals(application.get("required"))) continue;
            Map<String, Object> slice = findSlice(frozen, text(application.get("applicationSlice")));
            String targetType = upper(firstText(application.get("targetType"), slice.get("targetType")), "DATABASE");
            if ("SQL".equals(targetType)) targetType = "SQL_SCRIPT";
            if ("DATABASE".equals(targetType)) continue;
            String expectedType = targetType;
            Long expectedRows = expectedOutputRows(application);
            if (applicationArtifacts(application, slice, expectedType, artifacts).stream()
                    .noneMatch(artifact -> usableOutputEvidence(expectedType, artifact, expectedRows))) return false;
        }
        return true;
    }

    private String outputEvidenceFingerprint(List<Map<String, Object>> applicationSamples) {
        List<Map<String, Object>> artifacts = applicationSamples.stream()
                .flatMap(application -> mapList(application.get("artifacts")).stream()).toList();
        return artifactFingerprint(artifacts);
    }

    private String outputEvidenceFingerprint(Map<String, Object> frozen,
                                             List<Map<String, Object>> applications,
                                             List<Map<String, Object>> artifacts) {
        List<Map<String, Object>> current = new ArrayList<>();
        for (Map<String, Object> application : applications) {
            if (!isComplete(application.get("status"))) continue;
            Map<String, Object> slice = findSlice(frozen, text(application.get("applicationSlice")));
            String targetType = upper(firstText(application.get("targetType"), slice.get("targetType")), "DATABASE");
            if ("SQL".equals(targetType)) targetType = "SQL_SCRIPT";
            if (!"DATABASE".equals(targetType)) {
                current.addAll(applicationArtifacts(application, slice, targetType, artifacts));
            }
        }
        return artifactFingerprint(current);
    }

    private String artifactFingerprint(List<Map<String, Object>> artifacts) {
        StringBuilder canonical = new StringBuilder();
        artifacts.stream().sorted(Comparator.comparingLong(artifact -> numberOr(artifact.get("artifactId"), -1)))
                .forEach(artifact -> canonical.append("artifact|")
                        .append(numberOr(artifact.get("artifactId"), -1)).append('|')
                        .append(text(artifact.get("targetType"))).append('|')
                        .append(text(artifact.get("sha256"))).append('|')
                        .append(numberOr(artifact.get("rowCount"), -1)).append('|')
                        .append(numberOr(artifact.get("sizeBytes"), -1)).append('|')
                        .append(text(artifact.get("status"))).append('|')
                        .append(text(artifact.get("deliveryStatus"))).append('|')
                        .append(numberOr(artifact.get("httpStatus"), -1)).append('|')
                        .append(numberOr(artifact.get("deliveredRows"), -1)).append('|')
                        .append(text(artifact.get("expiresAt"))).append('\n'));
        return sha256(canonical.toString());
    }

    private static Instant instant(Object raw) {
        if (raw instanceof Instant instant) return instant;
        if (raw == null) return null;
        try { return Instant.parse(String.valueOf(raw)); }
        catch (Exception ignored) { return null; }
    }

    private String coverageFingerprint(List<Map<String, Object>> applications) {
        StringBuilder canonical = new StringBuilder();
        applications.stream()
                .sorted(Comparator.comparing(application -> fold(text(application.get("applicationSlice")))))
                .forEach(application -> {
                    canonical.append("app|").append(text(application.get("applicationSlice"))).append('|')
                            .append(text(application.get("targetDataSourceName"))).append('|')
                            .append(text(application.get("targetEngine"))).append('|')
                            .append(text(application.get("targetSchema"))).append('|')
                            .append(text(application.get("status"))).append('|')
                            .append(application.get("required")).append('|')
                            .append(text(application.get("evidenceScope"))).append('\n');
                    Map<String, Object> coverage = object(application.get("coverage"));
                    canonical.append("coverage|").append(numberOr(coverage.get("expectedTables"), -1)).append('|')
                            .append(numberOr(coverage.get("sampledTables"), -1)).append('|')
                            .append(numberOr(coverage.get("errorTables"), -1)).append('|')
                            .append(coverage.get("complete")).append('\n');
                    mapList(application.get("tables")).stream()
                            .sorted(Comparator.comparing(table -> fold(firstText(
                                    table.get("sourceTable"), table.get("targetTable")))))
                            .forEach(table -> {
                                canonical.append("table|").append(text(table.get("sourceTable"))).append('|')
                                        .append(text(table.get("targetTable"))).append('|')
                                        .append(text(table.get("status"))).append('|')
                                        .append(mapList(table.get("rows")).size()).append('\n');
                                mapList(table.get("columns")).forEach(column -> canonical.append("column|")
                                        .append(text(column.get("name"))).append('|')
                                        .append(text(column.get("dataType"))).append('|')
                                        .append(column.get("pii")).append('|')
                                        .append(text(column.get("piiType"))).append('|')
                                        .append(text(column.get("action"))).append('\n'));
                            });
                });
        return sha256(canonical.toString());
    }

    private static Map<String, Object> coverage(int expected, int sampled, int errors) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("expectedTables", expected);
        out.put("sampledTables", sampled);
        out.put("errorTables", errors);
        out.put("complete", expected > 0 && expected == sampled && errors == 0);
        return out;
    }

    private static boolean deadlineExceeded(long deadlineNanos) {
        return System.nanoTime() >= deadlineNanos;
    }

    private static int remainingDeadlineSeconds(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) return 0;
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE,
                (remaining + TimeUnit.SECONDS.toNanos(1) - 1) / TimeUnit.SECONDS.toNanos(1)));
    }

    private static int remainingDeadlineMillis(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) return 0;
        long millis = (remaining + TimeUnit.MILLISECONDS.toNanos(1) - 1)
                / TimeUnit.MILLISECONDS.toNanos(1);
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, millis));
    }

    private static void requireBeforeDeadline(long deadlineNanos) throws PreviewDeadlineException {
        if (deadlineExceeded(deadlineNanos)) throw new PreviewDeadlineException();
    }

    private static List<String> sortedStrings(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream().map(BusinessEntityReleasePreviewService::text)
                .filter(Objects::nonNull).sorted().toList();
    }

    private static List<Long> sortedLongs(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream().map(BusinessEntityReleasePreviewService::number)
                .filter(Objects::nonNull).sorted().toList();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private Map<String, Object> findSlice(Map<String, Object> frozen, String sliceKey) {
        if (sliceKey == null) return Map.of();
        return mapList(frozen.get("applicationSlices")).stream()
                .filter(slice -> same(sliceKey, text(slice.get("sliceKey"))))
                .findFirst().orElse(Map.of());
    }

    private void auditPreview(Long planId, Map<String, Object> plan, List<String> runKeys,
                              List<Map<String, Object>> applications) {
        int tableCount = applications.stream().mapToInt(application -> mapList(application.get("tables")).size()).sum();
        int rowCount = applications.stream().flatMap(application -> mapList(application.get("tables")).stream())
                .mapToInt(table -> mapList(table.get("rows")).size()).sum();
        Map<String, Object> metadata = Map.of(
                "planId", planId,
                "runKeys", runKeys,
                "applicationCount", applications.size(),
                "tableCount", tableCount,
                "sampleRowCount", rowCount,
                "source", "TARGET_ONLY");
        audit.record(actor(), "BUSINESS_ENTITY_RELEASE_SAMPLE_VIEWED", "PROVISIONING",
                "business-entity-execution-plan", String.valueOf(planId), text(plan.get("name")),
                "SUCCESS", "Viewed bounded target-only release sample evidence.", write(metadata));
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception ignored) { return "{}"; }
    }

    private Map<String, Object> object(Object raw) {
        if (raw == null) return Map.of();
        try {
            if (raw instanceof Map<?, ?> map) return json.convertValue(map, new TypeReference<>() {});
            String value = String.valueOf(raw);
            if (value.isBlank()) return Map.of();
            return json.readValue(value, new TypeReference<>() {});
        } catch (Exception error) {
            throw ApiException.conflict("Stored execution evidence is not readable.");
        }
    }

    private List<Map<String, Object>> mapList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) out.add(json.convertValue(map, new TypeReference<>() {}));
        }
        return List.copyOf(out);
    }

    private static Object firstNonEmptyMap(Object first, Object second) {
        return first instanceof Map<?, ?> map && !map.isEmpty() ? first : second;
    }

    private static Map<String, String> stringMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            String k = text(key);
            String v = text(value);
            if (k != null && v != null) out.put(fold(k), v);
        });
        return out;
    }

    private String runKey(Map<String, Object> application) {
        String direct = text(application.get("runKey"));
        if (direct != null) return direct;
        Object runId = first(application.get("runId"), application.get("jobId"));
        return runId == null ? null : upper(text(application.get("engine")), "RUN") + ":" + runId;
    }

    private static boolean isComplete(Object status) {
        return COMPLETE.contains(upper(text(status), ""));
    }

    private static String actor() {
        return AccessContext.current().map(principal -> principal.username()).orElse("system");
    }

    private static Long number(Object value) {
        if (value instanceof Number number) return number.longValue();
        try { return value == null ? null : Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException ignored) { return null; }
    }

    private static long numberOr(Object value, long fallback) {
        Long parsed = number(value);
        return parsed == null ? fallback : parsed;
    }

    private static Object first(Object... values) {
        for (Object value : values) if (value != null) return value;
        return null;
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            String text = text(value);
            if (text != null) return text;
        }
        return null;
    }

    private static String nullableText(Object value) {
        return value == null ? null : text(value);
    }

    private static String text(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text) ? null : text;
    }

    private static String upper(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String fold(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean same(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private static ThreadPoolExecutor boundedExecutor(String name, int workers, int queueCapacity) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(workers, workers, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), runnable -> {
                    Thread thread = new Thread(runnable,
                            "forgetdm-" + name + "-" + THREAD_SEQUENCE.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private record TableRoute(String sourceTable, String targetTable, List<Map<String, Object>> rules,
                              Map<String, Set<String>> relationshipDomains,
                              boolean legacyUnknown, long reportedRows) {}

    private record PreviewColumn(String name, String dataType, boolean pii, String piiType,
                                 String action, boolean redact, boolean protectedValue,
                                 String correlationDomain) {}

    private record ReportedTable(String physicalTable, long actualRows, long plannedRows) {}

    private record RelationshipEndpoint(String applicationId, String table, String column) {
        private boolean valid() {
            return applicationId != null && table != null && column != null;
        }

        private String key() {
            return fold(applicationId) + "|" + fold(table) + "|" + fold(column);
        }
    }

    private static final class PreviewDeadlineException extends Exception {}

    private static final class PreviewOperation {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<Connection> connection = new AtomicReference<>();
        private final AtomicReference<Statement> statement = new AtomicReference<>();

        private void checkpoint(long deadlineNanos) throws PreviewDeadlineException {
            if (cancelled.get()) throw new PreviewDeadlineException();
            requireBeforeDeadline(deadlineNanos);
        }

        private void registerConnection(Connection value, long deadlineNanos) throws PreviewDeadlineException {
            connection.set(value);
            if (cancelled.get()) {
                if (cleanupConnection(value)) connection.compareAndSet(value, null);
                throw new PreviewDeadlineException();
            }
            checkpoint(deadlineNanos);
        }

        private void registerStatement(Statement value, long deadlineNanos) throws PreviewDeadlineException {
            statement.set(value);
            if (cancelled.get()) {
                if (cleanupStatement(value)) statement.compareAndSet(value, null);
                throw new PreviewDeadlineException();
            }
            checkpoint(deadlineNanos);
        }

        private void clearStatement() {
            statement.set(null);
        }

        private void clearConnection() {
            connection.set(null);
        }

        private void cancelAsync() {
            if (!cancelled.compareAndSet(false, true)) return;
            Statement activeStatement = statement.get();
            Connection activeConnection = connection.get();
            if (activeStatement != null && cleanupStatement(activeStatement)) {
                statement.compareAndSet(activeStatement, null);
            }
            if (activeConnection != null && cleanupConnection(activeConnection)) {
                connection.compareAndSet(activeConnection, null);
            }
        }

        private static boolean cleanupStatement(Statement value) {
            return submitCleanup(() -> {
                try { value.cancel(); } catch (Exception ignored) { }
                try { value.close(); } catch (Exception ignored) { }
            });
        }

        private static boolean cleanupConnection(Connection value) {
            return submitCleanup(() -> {
                try { value.abort(Runnable::run); } catch (Exception ignored) { }
                try { value.close(); } catch (Exception ignored) { }
            });
        }

        private static boolean submitCleanup(Runnable cleanup) {
            try {
                CLEANUP_EXECUTOR.execute(cleanupTask(cleanup));
                return true;
            } catch (RejectedExecutionException rejected) {
                recordCleanupRejection();
                return CLEANUP_RETRY_QUEUE.offer(cleanup);
            }
        }

        private static Runnable cleanupTask(Runnable cleanup) {
            return () -> {
                try {
                    cleanup.run();
                } finally {
                    Runnable retry;
                    while ((retry = CLEANUP_RETRY_QUEUE.poll()) != null) {
                        try { retry.run(); }
                        catch (RuntimeException ignored) { }
                    }
                }
            };
        }

        private static void recordCleanupRejection() {
            long rejected = CLEANUP_REJECTIONS.incrementAndGet();
            if (rejected == 1 || (rejected & (rejected - 1)) == 0) {
                LOG.warn("Release preview cleanup executor rejected work {} time(s); bounded retry is active.", rejected);
            }
        }
    }

    private static final class Budget {
        private int remainingTables;
        private int remainingCells;
        private boolean truncated;

        private Budget(int tables, int cells) {
            this.remainingTables = tables;
            this.remainingCells = cells;
        }

        private boolean takeTable() {
            if (remainingTables <= 0) {
                truncated = true;
                return false;
            }
            remainingTables--;
            return true;
        }

        private int rowsAvailable(int columnCount) {
            return columnCount <= 0 ? MAX_LIMIT : remainingCells / columnCount;
        }

        private void consume(int cells) {
            remainingCells = Math.max(0, remainingCells - Math.max(0, cells));
        }
    }
}
