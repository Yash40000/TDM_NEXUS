package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.BusinessEntityEnterpriseService;
import io.forgetdm.businessentity.BusinessEntityExecutionOutputService;
import io.forgetdm.businessentity.BusinessEntityFilterValidator;
import io.forgetdm.businessentity.BusinessEntityMemberEntity;
import io.forgetdm.businessentity.BusinessEntityService;
import io.forgetdm.businessentity.CrossApplicationTopology;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.dataset.DataSetService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.subset.SubsetService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic bridge from an approved Requirement Studio revision to the existing
 * governed Business Entity execution engine. The bridge never asks a model to execute
 * tools: it resolves typed criteria against live metadata, freezes every material input,
 * reuses maker-checker evidence, and executes publisher-governed extraction or generation.
 */
@Service
public class RequirementFulfillmentService {
    private static final Set<String> OUTPUT_FORMATS = Set.of("XLSX", "CSV", "JSON", "SQL_SCRIPT");
    private static final Set<String> SOURCE_DEPENDENT_GENERATORS = Set.of(
            "API", "TEMPLATE", "COPY", "LOOKUP", "CASE", "DATE_AFTER");
    private static final String PENDING_LAUNCH_CONFIRMATION = "Launch confirmation pending. "
            + "The existing execution plan is retained because data processing may already have started. "
            + "Refresh to reconcile its run evidence; do not launch a new attempt. "
            + "If confirmation remains unavailable, ask an operator to reconcile this plan.";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ObjectMapper canonicalJson;
    private final RequirementAnalysisService requirements;
    private final EntityArchitectureService architectures;
    private final BusinessEntityService entities;
    private final BusinessEntityEnterpriseService enterprise;
    private final BusinessEntityFilterValidator filters;
    private final DataSourceService dataSources;
    private final DataSetService datasets;
    private final AuditService audit;

    public RequirementFulfillmentService(JdbcTemplate jdbc,
                                         ObjectMapper json,
                                         RequirementAnalysisService requirements,
                                         EntityArchitectureService architectures,
                                         BusinessEntityService entities,
                                         BusinessEntityEnterpriseService enterprise,
                                         BusinessEntityFilterValidator filters,
                                         DataSourceService dataSources,
                                         DataSetService datasets,
                                         AuditService audit) {
        this.jdbc = jdbc;
        this.json = json.copy().configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, false);
        this.canonicalJson = json.copy()
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.requirements = requirements;
        this.architectures = architectures;
        this.entities = entities;
        this.enterprise = enterprise;
        this.filters = filters;
        this.dataSources = dataSources;
        this.datasets = datasets;
        this.audit = audit;
    }

    @Transactional
    public RequirementContracts.Fulfillment create(long requirementId,
                                                   RequirementContracts.FulfillmentRequest request) {
        AccessPrincipal actor = current();
        requirePermissions(actor, "assistant.use", "provision.run");
        RequirementContracts.Detail detail = approvedRequirement(requirementId);
        RequirementContracts.RevisionDetail revision = detail.activeRevision();
        if (request == null || request.expectedRevisionNo() == null) {
            throw ApiException.bad("expectedRevisionNo is required");
        }
        if (request.expectedRevisionNo() != revision.revisionNo()) {
            throw ApiException.conflict("Requirement revision changed; refresh before creating fulfillment");
        }
        RequirementContracts.DataRequirement dataRequirement = selectDataRequirement(
                revision.dataRequirements(), request.dataRequirementId());
        boolean generation = "GENERATE".equalsIgnoreCase(dataRequirement.mode());
        if (!generation && !"EXTRACT".equalsIgnoreCase(dataRequirement.mode())) {
            throw ApiException.bad("Self-service fulfillment requires an approved EXTRACT or GENERATE test case");
        }
        if (generation) requirePermissions(actor, "synthetic.run");
        String operationType = generation ? "SYNTHETIC" : "SUBSET_MASK";
        if (dataRequirement.rootRecordCount() == null || dataRequirement.rootRecordCount() < 1
                || dataRequirement.rootRecordCount() > SubsetService.MAX_DRIVER_ROWS) {
            throw ApiException.bad("Approved root-record count must be between 1 and "
                    + SubsetService.MAX_DRIVER_ROWS);
        }
        if (dataRequirement.criteriaOverlay() != null
                && !dataRequirement.criteriaOverlay().baseCriteriaPreserved()) {
            throw ApiException.bad("Self-service criteria must preserve the published Entity Architecture criteria");
        }

        RequirementContracts.EntityMatch match = selectEntityMatch(
                revision.entityMatches(), dataRequirement.id());
        EntityArchitectureService.VersionResponse version = requirePinnedPublishedVersion(match);
        BusinessEntityService.BusinessEntityDetail entity = entities.getDetail(match.entityId());
        CompiledCriteria compiled;
        if (generation) {
            if (RequirementAnalysisEngine.hasUncompiledGenerationNeeds(dataRequirement.dataNeeds())) {
                throw ApiException.conflict("This test case has generation constraints that are not compiled into "
                        + "published rules. Steward review is required before generating the case data.");
            }
            requirePublishedGeneration(version.workspace(), dataRequirement.criteriaOverlay());
            compiled = new CompiledCriteria(null, List.of());
        } else {
            rejectGeneratedFields(version);
            requireCoordinatedExecutableScope(entity, version.workspace());
            requireSupportedKeyAndFilterTopology(version.workspace());
            rejectUnsafeApprovedPii(version.workspace(), entity);
            compiled = compileCriteria(version.workspace(), entity,
                    dataRequirement.criteriaOverlay(), dataRequirement.rootRecordCount());
        }

        String outputFormat = outputFormat(dataRequirement.delivery(), request.outputFormat());
        int approvedRetentionDays = approvedRetentionDays(revision);
        Map<String, Object> outputContract = outputContract(outputFormat,
                request.fileName(), dataRequirement.delivery(), approvedRetentionDays);
        List<BusinessEntityEnterpriseService.ApplicationTargetRequest> routes =
                outputRoutes(entity, outputFormat, outputContract);

        Map<String, Object> frozen = new LinkedHashMap<>();
        frozen.put("schemaVersion", "requirement-fulfillment.v1");
        frozen.put("requirementId", requirementId);
        frozen.put("revisionId", revision.id());
        frozen.put("revisionNo", revision.revisionNo());
        frozen.put("revisionFingerprint", revision.fingerprint());
        frozen.put("dataRequirementId", dataRequirement.id());
        frozen.put("entityId", match.entityId());
        frozen.put("entityName", match.entityName());
        frozen.put("architectureVersion", match.architectureVersion());
        frozen.put("architectureFingerprint", match.architectureFingerprint());
        frozen.put("operationType", operationType);
        frozen.put("dataMode", generation ? "GENERATE" : "EXTRACT");
        frozen.put("countScope", generation ? "PER_TABLE" : "ROOT_RECORDS");
        frozen.put("rootRecordCount", dataRequirement.rootRecordCount());
        frozen.put("requireExactRootRows", !generation);
        frozen.put("requireCompleteTraversal", !generation);
        if (generation) frozen.put("generationRowsPerTable", dataRequirement.rootRecordCount());
        frozen.put("criteriaOverlay", dataRequirement.criteriaOverlay());
        frozen.put("compiledFilter", compiled.rootFilter());
        frozen.put("tableCriteria", compiled.tableCriteria());
        frozen.put("outputFormat", outputFormat);
        frozen.put("outputContract", outputContract);
        frozen.put("baseCriteriaPreserved", true);
        frozen.put("approvedBy", detail.approvedBy());
        frozen.put("approvedAt", detail.approvedAt());
        String contractFingerprint = sha256(writeCanonical(frozen));
        frozen.put("contractFingerprint", contractFingerprint);

        List<Map<String, Object>> priorAttempts = jdbc.queryForList("""
                SELECT * FROM forge_ai_requirement_fulfillments
                 WHERE request_id=? AND revision_no=? AND data_requirement_id=? AND contract_fingerprint=?
                 ORDER BY attempt_no DESC,id DESC
                """, requirementId, revision.revisionNo(), dataRequirement.id(), contractFingerprint);
        // Older releases marked any launch exception FAILED, even after a child had started.
        // Require current engine evidence before treating those attempts as safe to replace.
        for (Map<String, Object> attempt : priorAttempts) {
            if ("FAILED".equals(String.valueOf(attempt.get("status")))) {
                synchronize(attempt);
                Map<String, Object> reconciled = row(requirementId, ((Number) attempt.get("id")).longValue());
                attempt.putAll(reconciled);
            }
        }
        Map<String, Object> activeAttempt = priorAttempts.stream()
                .filter(row -> !"FAILED".equals(String.valueOf(row.get("status"))))
                .findFirst().orElse(null);
        if (activeAttempt != null) {
            if ("COMPLETED".equals(String.valueOf(activeAttempt.get("status")))) {
                throw ApiException.conflict("This exact approved requirement contract already completed. "
                        + "Use its existing managed artifact while retained; a new execution requires a new "
                        + "reviewed and approved requirement revision.");
            }
            return get(requirementId, ((Number) activeAttempt.get("id")).longValue());
        }
        int attemptNo = priorAttempts.isEmpty() ? 1
                : ((Number) priorAttempts.get(0).get("attempt_no")).intValue() + 1;
        Long parentFulfillmentId = priorAttempts.isEmpty() ? null
                : ((Number) priorAttempts.get(0).get("id")).longValue();

        BusinessEntityEnterpriseService.ExecutionPlanRequest planRequest =
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Requirement " + requirementId + " / " + dataRequirement.testCaseId(),
                        operationType, null, "SELF_SERVICE_ARTIFACT", "PLAN_ONLY",
                        null, null, null, routes,
                        Math.toIntExact(dataRequirement.rootRecordCount()), generation ? "FRESH" : null, null);
        Map<String, Object> plan = enterprise.createExecutionPlan(match.entityId(), planRequest);
        Long planId = number(plan.get("id"));
        if (planId == null) throw ApiException.conflict("Business Entity execution plan was not created");
        enterprise.attachApprovedRequirementContract(planId, frozen,
                new io.forgetdm.provision.ProvisioningService.ApprovalEvidence(
                        "REQUIREMENT_STUDIO", requirementId + ":" + revision.revisionNo(),
                        required(detail.approvedBy(), "Requirement approver"),
                        "Approved immutable requirement revision " + revision.fingerprint()));

        long id = insert("""
                INSERT INTO forge_ai_requirement_fulfillments(
                    request_id,revision_id,revision_no,revision_fingerprint,data_requirement_id,
                    entity_id,entity_name,architecture_version,architecture_fingerprint,operation_type,
                    root_record_count,criteria_overlay_json,compiled_filter,table_criteria_json,
                    output_format,output_contract_json,contract_fingerprint,execution_plan_id,
                    attempt_no,parent_fulfillment_id,status,
                    created_by_user_id,created_by,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'READY',?,?,?,?)
                """, requirementId, revision.id(), revision.revisionNo(), revision.fingerprint(),
                dataRequirement.id(), match.entityId(), match.entityName(), match.architectureVersion(),
                match.architectureFingerprint(), operationType, dataRequirement.rootRecordCount(),
                write(dataRequirement.criteriaOverlay()), compiled.rootFilter(), write(compiled.tableCriteria()),
                outputFormat, write(outputContract), contractFingerprint, planId,
                attemptNo, parentFulfillmentId,
                actor.userId(), actor.username(), ts(Instant.now()), ts(Instant.now()));
        audit.record(actor.username(), "REQUIREMENT_FULFILLMENT_CREATED", "SELF_SERVICE",
                "requirement-fulfillment", String.valueOf(id), detail.title(), "SUCCESS",
                "Created frozen governed " + (generation ? "generation" : "subset") + " fulfillment",
                write(Map.of("requirementId", requirementId, "revisionNo", revision.revisionNo(),
                        "entityId", match.entityId(), "executionPlanId", planId,
                        "contractFingerprint", contractFingerprint, "attemptNo", attemptNo,
                        "parentFulfillmentId", parentFulfillmentId == null ? 0 : parentFulfillmentId)));
        return get(requirementId, id);
    }

    public List<RequirementContracts.Fulfillment> list(long requirementId) {
        requirePermissions(current(), "assistant.use");
        requirements.get(requirementId); // applies request ownership/group visibility
        return jdbc.query("""
                SELECT id FROM forge_ai_requirement_fulfillments
                 WHERE request_id=? ORDER BY created_at DESC,id DESC
                """, (rs, row) -> get(requirementId, rs.getLong(1)), requirementId);
    }

    public RequirementContracts.Fulfillment get(long requirementId, long fulfillmentId) {
        requirePermissions(current(), "assistant.use");
        requirements.get(requirementId);
        Map<String, Object> row = row(requirementId, fulfillmentId);
        synchronize(row);
        row = row(requirementId, fulfillmentId);
        return view(row);
    }

    public RequirementContracts.Fulfillment launch(long requirementId, long fulfillmentId) {
        AccessPrincipal actor = current();
        requirePermissions(actor, "assistant.use", "provision.run");
        RequirementContracts.Detail detail = approvedRequirement(requirementId);
        Map<String, Object> row = row(requirementId, fulfillmentId);
        if ("SYNTHETIC".equals(row.get("operation_type"))) requirePermissions(actor, "synthetic.run");
        if (!Objects.equals(actor.userId(), number(row.get("created_by_user_id"))) && !actor.isAdmin()) {
            throw ApiException.forbidden("Only the fulfillment requester or an administrator can launch it");
        }
        if (!"READY".equals(row.get("status"))) {
            throw ApiException.conflict("Only a READY requirement fulfillment can be launched");
        }
        RequirementContracts.RevisionDetail revision = detail.activeRevision();
        if (revision.revisionNo() != ((Number) row.get("revision_no")).intValue()
                || !Objects.equals(revision.fingerprint(), row.get("revision_fingerprint"))) {
            throw ApiException.conflict("The approved requirement revision no longer matches this fulfillment");
        }
        requirePinnedPublishedVersion(new RequirementContracts.EntityMatch(
                String.valueOf(row.get("data_requirement_id")), number(row.get("entity_id")),
                String.valueOf(row.get("entity_name")), ((Number) row.get("architecture_version")).intValue(),
                String.valueOf(row.get("architecture_fingerprint")), 1.0, List.of(), "MATCHED"));
        Long planId = number(row.get("execution_plan_id"));
        int claimed = jdbc.update("""
                UPDATE forge_ai_requirement_fulfillments
                   SET status='SUBMITTED',launched_at=?,updated_at=?
                 WHERE id=? AND request_id=? AND status='READY'
                """, ts(Instant.now()), ts(Instant.now()), fulfillmentId, requirementId);
        if (claimed != 1) {
            throw ApiException.conflict("Requirement fulfillment was already launched by another request");
        }
        try {
            Map<String, Object> result = enterprise.launchApprovedRequirementPlan(
                    planId, String.valueOf(row.get("contract_fingerprint")));
            String status = reconciledExecutionStatus(result);
            jdbc.update("""
                    UPDATE forge_ai_requirement_fulfillments
                       SET status=?,launch_result_json=?,launched_at=?,completed_at=?,updated_at=?
                     WHERE id=? AND request_id=? AND status='SUBMITTED'
                    """, status, write(result), ts(Instant.now()),
                    Set.of("COMPLETED", "FAILED").contains(status) ? ts(Instant.now()) : null,
                    ts(Instant.now()), fulfillmentId, requirementId);
            audit.record(actor.username(), "REQUIREMENT_FULFILLMENT_LAUNCHED", "SELF_SERVICE",
                    "requirement-fulfillment", String.valueOf(fulfillmentId), detail.title(), "SUCCESS",
                    "Launched approved governed data fulfillment",
                    write(Map.of("executionPlanId", planId, "status", status)));
        } catch (RuntimeException failure) {
            // A failed acknowledgement is not proof that an external engine never started.
            // Keep the durable claim and return inspectable, nonterminal state. Reconciliation
            // below may recover RUNNING/COMPLETED/FAILED from authoritative child-run evidence.
            jdbc.update("""
                    UPDATE forge_ai_requirement_fulfillments
                       SET error_message=?,completed_at=NULL,updated_at=?
                     WHERE id=? AND request_id=? AND status='SUBMITTED'
                    """, PENDING_LAUNCH_CONFIRMATION, ts(Instant.now()), fulfillmentId, requirementId);
        }
        return get(requirementId, fulfillmentId);
    }

    public Map<String, Object> artifacts(long requirementId, long fulfillmentId) {
        requirePermissions(current(), "assistant.use", "query.run");
        RequirementContracts.Fulfillment fulfillment = get(requirementId, fulfillmentId);
        if (fulfillment.planId() == null) return Map.of("fulfillmentId", fulfillmentId, "items", List.of());
        Map<String, Object> artifacts = enterprise.requirementExecutionArtifacts(
                fulfillment.planId(), fulfillment.contractFingerprint());
        Map<String, Object> out = new LinkedHashMap<>(artifacts);
        Object rawItems = artifacts.get("items");
        if (rawItems instanceof Collection<?> items) {
            List<Map<String, Object>> scoped = new ArrayList<>();
            for (Object raw : items) {
                if (!(raw instanceof Map<?, ?> item)) continue;
                Map<String, Object> copy = new LinkedHashMap<>();
                item.forEach((key, value) -> copy.put(String.valueOf(key), value));
                Long artifactId = number(copy.get("artifactId"));
                if (artifactId == null || artifactId < 1) {
                    throw ApiException.conflict("Managed execution returned malformed artifact metadata");
                }
                copy.put("downloadUrl", "/api/agent/requirements/" + requirementId
                        + "/fulfillments/" + fulfillmentId + "/artifacts/" + artifactId + "/download");
                scoped.add(copy);
            }
            out.put("items", List.copyOf(scoped));
        }
        out.put("fulfillmentId", fulfillmentId);
        out.put("requirementId", requirementId);
        return out;
    }

    public io.forgetdm.businessentity.BusinessEntityExecutionOutputService.Download download(
            long requirementId, long fulfillmentId, long artifactId) {
        requirePermissions(current(), "assistant.use", "query.run");
        RequirementContracts.Fulfillment fulfillment = get(requirementId, fulfillmentId);
        if (fulfillment.planId() == null) throw ApiException.notFound("Fulfillment has no execution artifact");
        return enterprise.downloadRequirementExecutionArtifact(
                fulfillment.planId(), artifactId, fulfillment.contractFingerprint());
    }

    private RequirementContracts.Detail approvedRequirement(long requirementId) {
        RequirementContracts.Detail detail = requirements.get(requirementId);
        if (!"APPROVED".equals(detail.status()) || detail.activeRevision() == null
                || !"APPROVED".equals(detail.activeRevision().status())) {
            throw ApiException.conflict("Requirement must be approved before fulfillment");
        }
        if (detail.approvedBy() == null || detail.approvedBy().isBlank()) {
            throw ApiException.conflict("Approved requirement is missing maker-checker evidence");
        }
        return detail;
    }

    private RequirementContracts.DataRequirement selectDataRequirement(
            List<RequirementContracts.DataRequirement> values, String id) {
        List<RequirementContracts.DataRequirement> rows = values == null ? List.of() : values;
        if (id == null || id.isBlank()) {
            if (rows.size() != 1) throw ApiException.bad("dataRequirementId is required when analysis has multiple data requirements");
            return rows.get(0);
        }
        return rows.stream().filter(value -> id.equals(value.id())).findFirst()
                .orElseThrow(() -> ApiException.notFound("Approved data requirement " + id + " not found"));
    }

    private RequirementContracts.EntityMatch selectEntityMatch(List<RequirementContracts.EntityMatch> values,
                                                                 String dataRequirementId) {
        return (values == null ? List.<RequirementContracts.EntityMatch>of() : values).stream()
                .filter(value -> Objects.equals(dataRequirementId, value.dataRequirementId()))
                .filter(value -> "MATCHED".equals(value.status()))
                .filter(value -> value.entityId() != null && value.architectureVersion() != null
                        && value.architectureFingerprint() != null)
                .findFirst().orElseThrow(() -> ApiException.conflict(
                        "Approved data requirement has no exact published Entity Architecture match"));
    }

    /** Fail closed on current/draft drift until the execution engine can compile directly from an old version row. */
    private EntityArchitectureService.VersionResponse requirePinnedPublishedVersion(
            RequirementContracts.EntityMatch match) {
        EntityArchitectureService.WorkspaceResponse current = architectures.getWorkspace(match.entityId());
        if (!"PUBLISHED".equalsIgnoreCase(current.status())
                || !Objects.equals(current.publishedVersionNo(), match.architectureVersion())
                || current.currentVersionNo() != match.architectureVersion()) {
            throw ApiException.conflict("The approved Entity Architecture version is no longer the current published version. "
                    + "Re-analyze the requirement after publishing the intended architecture version");
        }
        EntityArchitectureService.VersionResponse version =
                architectures.getVersion(match.entityId(), match.architectureVersion());
        String actual = sha256(write(version));
        if (!actual.equals(match.architectureFingerprint())) {
            throw ApiException.conflict("Entity Architecture fingerprint changed after requirement approval");
        }
        return version;
    }

    private void rejectGeneratedFields(EntityArchitectureService.VersionResponse version) {
        List<String> generated = version.workspace().fieldRules().stream()
                .filter(rule -> "GENERATE".equalsIgnoreCase(rule.executionAction()))
                .map(rule -> rule.sliceId() + "." + rule.table() + "." + rule.column()).limit(20).toList();
        if (!generated.isEmpty()) {
            throw ApiException.conflict("Extract-only self-service cannot execute published GENERATE fields: "
                    + String.join(", ", generated));
        }
    }

    /** No requester or model may replace publisher-approved generators or silently discard a predicate. */
    private void requirePublishedGeneration(EntityArchitectureService.WorkspaceRequest workspace,
                                            RequirementContracts.CriteriaOverlay overlay) {
        if (overlay != null && overlay.criteria() != null && !overlay.criteria().isEmpty()) {
            throw ApiException.conflict("Generation criteria need steward review: publish compatible generator "
                    + "rules for this test case before requesting generation. Extraction predicates cannot be ignored.");
        }
        if (workspace == null || workspace.applications() == null || workspace.applications().isEmpty()) {
            throw ApiException.conflict("Generation requires a published Entity Architecture with application tables");
        }
        if (workspace.tablePlans() != null && workspace.tablePlans().stream().anyMatch(plan ->
                (plan.subsetWhereClause() != null && !plan.subsetWhereClause().isBlank())
                        || (plan.criteria() != null && !plan.criteria().isEmpty()))) {
            throw ApiException.conflict("This architecture has published subset filters. A steward must publish "
                    + "a generation design for this case; source selection criteria cannot be silently dropped.");
        }
        List<EntityArchitectureService.FieldRule> rules = workspace.fieldRules() == null
                ? List.of() : workspace.fieldRules();
        List<String> gaps = new ArrayList<>();
        for (EntityArchitectureService.ApplicationSlice app : workspace.applications()) {
            for (String table : app.tables()) {
                // Metadata only: no source values are read for generation.
                BusinessEntityFilterValidator.TableMetadata metadata = filters.inspectTable(
                        dataSources.get(app.dataSourceId()), app.schema(), table);
                if (metadata == null || metadata.columns().isEmpty()) {
                    throw ApiException.conflict("Cannot verify published generator coverage for " + app.id() + "." + table);
                }
                for (String column : metadata.columns()) {
                    List<EntityArchitectureService.FieldRule> scalar = rules.stream()
                            .filter(rule -> app.id().equalsIgnoreCase(rule.sliceId()) && table.equalsIgnoreCase(rule.table())
                                    && column.equalsIgnoreCase(rule.column())
                                    && (rule.fieldPath() == null || rule.fieldPath().isBlank()))
                            .toList();
                    if (scalar.size() != 1 || !publishedGenerationRule(scalar.get(0))) {
                        gaps.add(app.id() + "." + table + "." + column);
                    }
                }
            }
        }
        if (!gaps.isEmpty()) {
            throw ApiException.conflict("Publish one GENERATE rule with a source-independent generator, or an "
                    + "explicit SUPPRESS rule, for every included column. Missing or incompatible: "
                    + String.join(", ", gaps.stream().limit(20).toList()));
        }
        if (rules.stream().anyMatch(rule -> rule.fieldPath() != null && !rule.fieldPath().isBlank())) {
            throw ApiException.conflict("Structured subfield generation requires steward review; this fulfillment "
                    + "path executes published scalar generation rules only.");
        }
    }

    private static boolean publishedGenerationRule(EntityArchitectureService.FieldRule rule) {
        if ("SUPPRESS".equalsIgnoreCase(rule.executionAction())) return true;
        String generator = rule.generator() == null ? "" : rule.generator().trim().toUpperCase(Locale.ROOT);
        return "GENERATE".equalsIgnoreCase(rule.executionAction()) && !generator.isBlank()
                && !SOURCE_DEPENDENT_GENERATORS.contains(generator);
    }

    /**
     * The Entity Architecture field contract is authoritative at execution and intentionally replaces ad-hoc
     * DataScope policy rules. Therefore every Discovery-approved PII column in an included dataset table must
     * have an explicit publisher-reviewed protective action in the pinned architecture.
     */
    private void rejectUnsafeApprovedPii(EntityArchitectureService.WorkspaceRequest workspace,
                                         BusinessEntityService.BusinessEntityDetail entity) {
        List<String> unsafe = new ArrayList<>();
        Map<Long, List<BusinessEntityMemberEntity>> membersByDataset = new LinkedHashMap<>();
        Long primaryDataset = entity.entity().getPrimaryDatasetId();
        for (BusinessEntityMemberEntity member : entity.members()) {
            if (!member.isIncludeInSubset()) continue;
            Long datasetId = member.getDatasetId() == null ? primaryDataset : member.getDatasetId();
            if (datasetId != null) membersByDataset.computeIfAbsent(datasetId, ignored -> new ArrayList<>()).add(member);
        }
        for (Map.Entry<Long, List<BusinessEntityMemberEntity>> dataset : membersByDataset.entrySet()) {
            Object rawTables = datasets.piiCoverage(dataset.getKey(), null).get("tables");
            if (!(rawTables instanceof Collection<?> tables)) continue;
            for (Object rawTable : tables) {
                if (!(rawTable instanceof Map<?, ?> table)) continue;
                String tableName = string(table.get("table"));
                if (tableName == null) continue;
                List<BusinessEntityMemberEntity> matchingMembers = dataset.getValue().stream()
                        .filter(member -> tableName.equalsIgnoreCase(member.getTableName())).toList();
                if (matchingMembers.isEmpty()) continue;
                Object rawColumns = table.get("columns");
                if (!(rawColumns instanceof Collection<?> columns)) continue;
                for (Object rawColumn : columns) {
                    if (!(rawColumn instanceof Map<?, ?> column)
                            || !"APPROVED".equalsIgnoreCase(string(column.get("status")))) continue;
                    String columnName = string(column.get("column"));
                    if (columnName == null) continue;
                    for (BusinessEntityMemberEntity member : matchingMembers) {
                        List<EntityArchitectureService.FieldRule> rules = workspace.fieldRules().stream()
                                .filter(rule -> member.getApplicationId() == null || rule.sliceId() == null
                                        || member.getApplicationId().equalsIgnoreCase(rule.sliceId()))
                                .filter(rule -> tableName.equalsIgnoreCase(rule.table()))
                                .filter(rule -> columnName.equalsIgnoreCase(rule.column()))
                                .toList();
                        boolean protective = !rules.isEmpty() && rules.stream().allMatch(rule -> Set.of(
                                        "MASK", "LOOKUP", "SUPPRESS")
                                .contains(requiredAction(rule.executionAction())));
                        if (!protective) {
                            unsafe.add((member.getApplicationId() == null ? "" : member.getApplicationId() + ".")
                                    + tableName + "." + columnName);
                        }
                    }
                }
            }
        }
        for (EntityArchitectureService.FieldRule rule : workspace.fieldRules()) {
            String piiStatus = rule.piiStatus() == null ? "" : rule.piiStatus().trim().toUpperCase(Locale.ROOT);
            boolean approved = Set.of("APPROVED", "ACCEPTED", "CONFIRMED", "MANUAL").contains(piiStatus)
                    || (piiStatus.isBlank() && rule.piiType() != null && !rule.piiType().isBlank());
            if (approved && !Set.of("MASK", "LOOKUP", "SUPPRESS").contains(requiredAction(rule.executionAction()))) {
                unsafe.add(rule.sliceId() + "." + rule.table() + "." + rule.column());
            }
        }
        if (!unsafe.isEmpty()) {
            throw ApiException.conflict("Extract-only self-service would expose approved PII without an explicit "
                    + "publisher-locked MASK, LOOKUP, or SUPPRESS action: "
                    + String.join(", ", unsafe.stream().distinct().limit(20).toList()));
        }
    }

    /**
     * A multi-application entity is extracted as one coordinated run: the root application selects the approved
     * root records once and their keys are passed to every linked application (see
     * {@code CrossApplicationKeyCoordinator}). That only represents one business entity when every application is
     * reachable from the root through enabled single-column relationships and the linked keys are transformed the
     * same way on both sides. Anything else fails here, before an execution plan exists, and goes to human review.
     */
    private void requireCoordinatedExecutableScope(BusinessEntityService.BusinessEntityDetail entity,
                                                   EntityArchitectureService.WorkspaceRequest workspace) {
        Long primary = entity.entity().getPrimaryDatasetId();
        Set<Long> datasetIds = entity.members().stream().filter(BusinessEntityMemberEntity::isIncludeInSubset)
                .map(member -> member.getDatasetId() == null ? primary : member.getDatasetId())
                .filter(Objects::nonNull).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (datasetIds.size() <= 1) return;
        Map<String, String> appToUnit = new LinkedHashMap<>();
        for (BusinessEntityMemberEntity member : entity.members()) {
            if (!member.isIncludeInSubset() || member.getApplicationId() == null || member.getApplicationId().isBlank()) continue;
            Long datasetId = member.getDatasetId() == null ? primary : member.getDatasetId();
            if (datasetId != null) appToUnit.putIfAbsent(member.getApplicationId().trim(), String.valueOf(datasetId));
        }
        List<String> units = datasetIds.stream().map(String::valueOf).toList();
        String rootApp = workspace == null || workspace.root() == null ? null : workspace.root().sliceId();
        List<CrossApplicationTopology.Link> links = CrossApplicationTopology.linksFromRecords(
                workspace == null ? List.of() : workspace.relationships());
        CrossApplicationTopology.Analysis analysis =
                CrossApplicationTopology.analyze(rootApp, appToUnit, units, links, Map.of());
        List<String> problems = new ArrayList<>(analysis.blockers());
        if (!analysis.linked()) {
            problems.add("This approved Entity Architecture spans " + datasetIds.size() + " DataScope applications "
                    + "but no enabled relationship links them; independent extracts would not represent the same entity.");
        } else {
            problems.addAll(CrossApplicationTopology.maskingConflicts(analysis.crossLinks(),
                    CrossApplicationTopology.fieldRuleMaps(workspace == null ? List.of() : workspace.fieldRules())));
        }
        if (!problems.isEmpty()) {
            throw ApiException.conflict("Self-service extraction across applications needs review: "
                    + String.join(" ", problems));
        }
    }

    private static String requiredAction(String action) {
        return action == null || action.isBlank() ? "PASSTHROUGH" : action.trim().toUpperCase(Locale.ROOT);
    }

    private void requireSupportedKeyAndFilterTopology(EntityArchitectureService.WorkspaceRequest workspace) {
        if (workspace == null || workspace.root() == null) {
            throw ApiException.conflict("Published Entity Architecture is missing its root table");
        }
        Map<String, EntityArchitectureService.ApplicationSlice> applications = new LinkedHashMap<>();
        workspace.applications().forEach(app -> applications.put(app.id().toLowerCase(Locale.ROOT), app));
        Map<TableKey, EntityArchitectureService.TablePlan> tablePlans = new LinkedHashMap<>();
        for (EntityArchitectureService.TablePlan plan : workspace.tablePlans()) {
            tablePlans.put(new TableKey(plan.sliceId(), plan.table()), plan);
            boolean root = workspace.root().sliceId().equalsIgnoreCase(plan.sliceId())
                    && workspace.root().table().equalsIgnoreCase(plan.table());
            boolean independent = "INDEPENDENT".equalsIgnoreCase(plan.strategy());
            boolean filtered = (plan.subsetWhereClause() != null && !plan.subsetWhereClause().isBlank())
                    || (plan.criteria() != null && !plan.criteria().isEmpty());
            if (!root && !independent && filtered) {
                throw ApiException.conflict("Self-service extraction cannot use the published non-root filter on "
                        + plan.sliceId() + "." + plan.table() + " until predicate-aware referential re-closure "
                        + "is enabled. Mark the table INDEPENDENT or route this request to human review.");
            }
        }

        Set<TableKey> scalarKeyTables = new LinkedHashSet<>();
        scalarKeyTables.add(new TableKey(workspace.root().sliceId(), workspace.root().table()));
        for (EntityArchitectureService.Relationship relationship : workspace.relationships()) {
            if (Boolean.FALSE.equals(relationship.enabled())) continue;
            TableKey parent = new TableKey(relationship.parentSliceId(), relationship.parentTable());
            TableKey child = new TableKey(relationship.childSliceId(), relationship.childTable());
            if (!isIndependent(tablePlans.get(parent))) scalarKeyTables.add(parent);
            if (!isIndependent(tablePlans.get(child))) scalarKeyTables.add(child);
        }
        for (TableKey table : scalarKeyTables) {
            EntityArchitectureService.ApplicationSlice app = applications.get(table.sliceId().toLowerCase(Locale.ROOT));
            if (app == null) throw ApiException.conflict("Published relationship references an unknown application: " + table.sliceId());
            BusinessEntityFilterValidator.TableMetadata metadata = filters.inspectTable(
                    dataSources.get(app.dataSourceId()), app.schema(), table.table());
            if (metadata.primaryKeyColumns().size() != 1) {
                String shape = metadata.primaryKeyColumns().isEmpty() ? "no primary key"
                        : "a composite primary key (" + String.join(", ", metadata.primaryKeyColumns()) + ")";
                throw ApiException.conflict("Self-service exact governed extraction requires one scalar primary key, but "
                        + app.id() + "." + table.table() + " has " + shape
                        + ". Route this topology to human review until tuple-key traversal is enabled.");
            }
        }
    }

    private static boolean isIndependent(EntityArchitectureService.TablePlan plan) {
        return plan != null && "INDEPENDENT".equalsIgnoreCase(plan.strategy());
    }

    private CompiledCriteria compileCriteria(EntityArchitectureService.WorkspaceRequest workspace,
                                              BusinessEntityService.BusinessEntityDetail entity,
                                              RequirementContracts.CriteriaOverlay overlay,
                                              long rootCount) {
        if (overlay == null || overlay.criteria().isEmpty()) return new CompiledCriteria(null, List.of());
        Map<String, EntityArchitectureService.ApplicationSlice> applications = new LinkedHashMap<>();
        workspace.applications().forEach(app -> applications.put(app.id().toLowerCase(Locale.ROOT), app));
        Map<TableKey, BusinessEntityFilterValidator.TableMetadata> metadata = new LinkedHashMap<>();
        for (EntityArchitectureService.ApplicationSlice app : workspace.applications()) {
            DataSourceEntity source = dataSources.get(app.dataSourceId());
            for (String table : app.tables()) {
                metadata.put(new TableKey(app.id(), table), filters.inspectTable(source, app.schema(), table));
            }
        }
        Map<TableKey, List<BusinessEntityFilterValidator.Criterion>> grouped = new LinkedHashMap<>();
        int ordinal = 0;
        for (RequirementContracts.Criterion criterion : overlay.criteria()) {
            Field field = resolveField(criterion.field(), metadata);
            if (workspace.root() == null
                    || !workspace.root().sliceId().equalsIgnoreCase(field.table().sliceId())
                    || !workspace.root().table().equalsIgnoreCase(field.table().table())) {
                throw ApiException.conflict("Self-service criteria can currently target only the Entity Architecture "
                        + "root table. A non-root predicate requires predicate-aware referential re-closure and human review: "
                        + criterion.field());
            }
            grouped.computeIfAbsent(field.table(), ignored -> new ArrayList<>())
                    .add(toCriterion(criterion, field.column(), ++ordinal));
        }
        List<Map<String, Object>> tableCriteria = new ArrayList<>();
        String rootFilter = null;
        for (Map.Entry<TableKey, List<BusinessEntityFilterValidator.Criterion>> entry : grouped.entrySet()) {
            EntityArchitectureService.ApplicationSlice app = applications.get(entry.getKey().sliceId().toLowerCase(Locale.ROOT));
            DataSourceEntity source = dataSources.get(app.dataSourceId());
            BusinessEntityFilterValidator.ValidationResult result = filters.validate(source, app.schema(),
                    entry.getKey().table(), null, write(entry.getValue()));
            Long datasetId = datasetId(entity, entry.getKey());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("applicationId", app.id());
            row.put("datasetId", datasetId);
            row.put("table", entry.getKey().table());
            row.put("filter", result.compiledFilterExpr());
            tableCriteria.add(row);
            if (workspace.root() != null
                    && workspace.root().sliceId().equalsIgnoreCase(app.id())
                    && workspace.root().table().equalsIgnoreCase(entry.getKey().table())) {
                rootFilter = result.compiledFilterExpr();
            }
        }
        tableCriteria.sort(Comparator.comparing(value -> String.valueOf(value.get("applicationId")) + "."
                + value.get("table")));
        return new CompiledCriteria(rootFilter, List.copyOf(tableCriteria));
    }

    private Field resolveField(String raw, Map<TableKey, BusinessEntityFilterValidator.TableMetadata> metadata) {
        String field = required(raw, "Criterion field").replace("\"", "").trim();
        String[] parts = Arrays.stream(field.split("\\."))
                .map(String::trim).filter(value -> !value.isBlank()).toArray(String[]::new);
        if (parts.length < 1 || parts.length > 3) {
            throw ApiException.bad("Criterion field must be column, table.column, or application.table.column: " + field);
        }
        String column = parts[parts.length - 1];
        List<Field> candidates = new ArrayList<>();
        for (Map.Entry<TableKey, BusinessEntityFilterValidator.TableMetadata> entry : metadata.entrySet()) {
            TableKey key = entry.getKey();
            if (parts.length >= 2 && !key.table().equalsIgnoreCase(parts[parts.length - 2])) continue;
            if (parts.length == 3 && !key.sliceId().equalsIgnoreCase(parts[0])) continue;
            entry.getValue().columns().stream().filter(value -> value.equalsIgnoreCase(column)).findFirst()
                    .ifPresent(actual -> candidates.add(new Field(key, actual)));
        }
        if (candidates.isEmpty()) throw ApiException.bad("Criterion field does not exist in the pinned Entity Architecture: " + field);
        if (candidates.size() > 1) throw ApiException.bad("Criterion field is ambiguous; qualify it with application and table: " + field);
        return candidates.get(0);
    }

    private BusinessEntityFilterValidator.Criterion toCriterion(RequirementContracts.Criterion source,
                                                                 String column, int ordinal) {
        String operator = normalizeOperator(source.operator(), source.negative());
        List<String> values = source.values() == null ? List.of() : source.values();
        String scalar = source.value() == null || source.value().isBlank() ? null : source.value().trim();
        String first = null;
        String second = null;
        if (Set.of("IS_NULL", "IS_NOT_NULL").contains(operator)) {
            if (scalar != null || !values.isEmpty()) {
                throw ApiException.bad(operator + " criterion must not contain value or values");
            }
        } else if (Set.of("IN", "NOT_IN").contains(operator)) {
            if (scalar != null || values.isEmpty() || values.stream().anyMatch(value -> value == null || value.isBlank())) {
                throw ApiException.bad(operator + " criterion requires a non-empty values list and no scalar value");
            }
            if (values.stream().anyMatch(value -> value.contains(","))) {
                throw ApiException.bad(operator + " values cannot contain commas in the current typed compiler");
            }
            first = String.join(",", values.stream().map(String::trim).toList());
        } else if ("BETWEEN".equals(operator)) {
            if (scalar != null || values.size() != 2
                    || values.stream().anyMatch(value -> value == null || value.isBlank())) {
                throw ApiException.bad("BETWEEN criterion requires exactly two values and no scalar value");
            }
            first = values.get(0).trim();
            second = values.get(1).trim();
        } else {
            if (scalar == null || !values.isEmpty()) {
                throw ApiException.bad(operator + " criterion requires one scalar value and no values list");
            }
            first = scalar;
        }
        return new BusinessEntityFilterValidator.Criterion("REQ-" + ordinal, column, operator, first, second);
    }

    private static String normalizeOperator(String raw, boolean negative) {
        String normalized = required(raw, "Criterion operator").toUpperCase(Locale.ROOT).replace(' ', '_');
        String value = switch (normalized) {
            case "=", "EQ" -> "EQ";
            case "!=", "<>", "NE" -> "NE";
            case ">", "GT" -> "GT";
            case ">=", "GTE" -> "GTE";
            case "<", "LT" -> "LT";
            case "<=", "LTE" -> "LTE";
            case "LIKE" -> "LIKE";
            case "NOT_LIKE" -> "NOT_LIKE";
            case "IN" -> "IN";
            case "NOT_IN" -> "NOT_IN";
            case "BETWEEN" -> "BETWEEN";
            case "IS_NULL" -> "IS_NULL";
            case "IS_NOT_NULL" -> "IS_NOT_NULL";
            default -> normalized;
        };
        if (negative) value = switch (value) {
            case "EQ" -> "NE";
            case "NE" -> "EQ";
            case "GT" -> "LTE";
            case "GTE" -> "LT";
            case "LT" -> "GTE";
            case "LTE" -> "GT";
            case "IN" -> "NOT_IN";
            case "NOT_IN" -> "IN";
            case "LIKE" -> "NOT_LIKE";
            case "NOT_LIKE" -> "LIKE";
            case "IS_NULL" -> "IS_NOT_NULL";
            case "IS_NOT_NULL" -> "IS_NULL";
            case "BETWEEN" -> throw ApiException.bad("Negative BETWEEN is not supported; express two approved criteria explicitly");
            default -> value;
        };
        if (!Set.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "LIKE", "NOT_LIKE",
                "IN", "NOT_IN", "BETWEEN", "IS_NULL", "IS_NOT_NULL").contains(value)) {
            throw ApiException.bad("Unsupported criterion operator: " + raw);
        }
        return value;
    }

    private Long datasetId(BusinessEntityService.BusinessEntityDetail entity, TableKey table) {
        List<Long> ids = entity.members().stream()
                .filter(member -> member.getApplicationId() != null
                        && member.getApplicationId().equalsIgnoreCase(table.sliceId()))
                .filter(member -> member.getTableName() != null
                        && member.getTableName().equalsIgnoreCase(table.table()))
                .map(member -> member.getDatasetId() == null
                        ? entity.entity().getPrimaryDatasetId() : member.getDatasetId())
                .filter(Objects::nonNull).distinct().toList();
        if (ids.size() != 1) throw ApiException.conflict("Could not resolve one DataScope blueprint for "
                + table.sliceId() + "." + table.table());
        return ids.get(0);
    }

    private List<BusinessEntityEnterpriseService.ApplicationTargetRequest> outputRoutes(
            BusinessEntityService.BusinessEntityDetail entity, String format,
            Map<String, Object> outputContract) {
        Map<Long, List<BusinessEntityMemberEntity>> byDataset = new LinkedHashMap<>();
        for (BusinessEntityMemberEntity member : entity.members()) {
            if (!member.isIncludeInSubset()) continue;
            Long datasetId = member.getDatasetId() == null
                    ? entity.entity().getPrimaryDatasetId() : member.getDatasetId();
            if (datasetId != null) byDataset.computeIfAbsent(datasetId, ignored -> new ArrayList<>()).add(member);
        }
        if (byDataset.isEmpty()) throw ApiException.conflict("Entity Architecture has no executable DataScope blueprint");
        List<BusinessEntityEnterpriseService.ApplicationTargetRequest> routes = new ArrayList<>();
        for (Map.Entry<Long, List<BusinessEntityMemberEntity>> entry : byDataset.entrySet()) {
            String label = entry.getValue().stream().map(BusinessEntityMemberEntity::getSystemName)
                    .filter(Objects::nonNull).filter(value -> !value.isBlank()).findFirst()
                    .orElse("Application " + entry.getKey());
            Map<String, Object> config = new LinkedHashMap<>(outputContract);
            config.remove("targetType");
            if (byDataset.size() > 1 && config.get("fileName") != null) {
                config.put("fileName", sliceFilename(String.valueOf(config.get("fileName")), label, format));
            }
            routes.add(new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                    entry.getKey(), label, null, null, null, "INSERT", "NONE", 5000, true,
                    Map.of(), List.of(), "AUTO",
                    List.of("ROW_COUNT", "REFERENTIAL_INTEGRITY", "PRIVACY"), format, config, false));
        }
        return List.copyOf(routes);
    }

    private String outputFormat(RequirementContracts.Delivery delivery, String requested) {
        String approved = delivery == null ? null : normalizeFormat(delivery.targetType());
        String desired = normalizeFormat(requested);
        if (approved == null || !OUTPUT_FORMATS.contains(approved)) {
            throw ApiException.conflict("Approved requirement delivery must be XLSX, CSV, JSON, or SQL_SCRIPT. "
                    + "Re-analyze and approve a supported managed-artifact contract");
        }
        if (desired != null && !desired.equals(approved)) {
            throw ApiException.conflict("Output format is frozen by the approved requirement contract as " + approved);
        }
        return approved;
    }

    private static String normalizeFormat(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace("-", "_");
        if (Set.of("EXCEL", "SPREADSHEET", "XLS").contains(normalized)) return "XLSX";
        if ("SQL".equals(normalized)) return "SQL_SCRIPT";
        if (Set.of("FILE", "ARTIFACT", "MANAGED_ARTIFACT").contains(normalized)) return null;
        return normalized;
    }

    private Map<String, Object> outputContract(String format, String requestedFilename,
                                               RequirementContracts.Delivery delivery,
                                               Integer approvedRetentionDays) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("targetType", format);
        if (approvedRetentionDays == null || approvedRetentionDays < 1
                || approvedRetentionDays > BusinessEntityExecutionOutputService.RETENTION_DAYS) {
            throw ApiException.conflict("Approved managed-artifact retention must be between 1 and "
                    + BusinessEntityExecutionOutputService.RETENTION_DAYS
                    + " days. Re-analyze and approve a valid retention contract");
        }
        out.put("retentionDays", approvedRetentionDays);
        String approvedFilename = delivery == null || delivery.fileName() == null
                || delivery.fileName().isBlank() ? null : delivery.fileName().trim();
        String requested = requestedFilename == null || requestedFilename.isBlank()
                ? null : requestedFilename.trim();
        if (requested != null && !Objects.equals(requested, approvedFilename)) {
            throw ApiException.conflict("Output file name is frozen by the approved requirement contract");
        }
        String filename = approvedFilename;
        if (filename != null && !filename.isBlank()) {
            filename = filename.trim();
            requireSafeArtifactFilename(filename);
            out.put("fileName", filename);
        }
        out.put("compression", Set.of("XLSX", "SQL_SCRIPT").contains(format) ? "NONE" : "AUTO");
        out.put("includeHeader", true);
        if ("JSON".equals(format)) {
            String layout = delivery != null && delivery.serialization() != null
                    ? delivery.serialization().jsonLayout() : null;
            out.put("jsonLayout", layout == null || layout.isBlank() ? "DOCUMENT" : layout);
            out.put("prettyPrint", true);
        }
        if ("CSV".equals(format) && delivery != null && delivery.serialization() != null
                && delivery.serialization().delimiter() != null) {
            out.put("delimiter", delivery.serialization().delimiter());
        }
        if ("SQL_SCRIPT".equals(format)) {
            out.put("sqlDialect", "ANSI");
            out.put("includeDdl", true);
        }
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(out));
    }

    private int approvedRetentionDays(RequirementContracts.RevisionDetail revision) {
        Integer days = revision == null || revision.manifest() == null || revision.manifest().retention() == null
                ? null : revision.manifest().retention().days();
        if (days == null || days < 1 || days > BusinessEntityExecutionOutputService.RETENTION_DAYS) {
            throw ApiException.conflict("Approved managed-artifact retention must be between 1 and "
                    + BusinessEntityExecutionOutputService.RETENTION_DAYS
                    + " days. Re-analyze and approve a valid retention contract");
        }
        return days;
    }

    private static void requireSafeArtifactFilename(String filename) {
        if (filename.length() > 240 || filename.equals(".") || filename.equals("..")
                || filename.contains("/") || filename.contains("\\") || filename.contains("..")) {
            throw ApiException.bad("Approved artifact name must be a plain safe filename");
        }
        for (int index = 0; index < filename.length(); index++) {
            if (Character.isISOControl(filename.charAt(index))) {
                throw ApiException.bad("Approved artifact name cannot contain control characters");
            }
        }
    }

    private static String sliceFilename(String filename, String label, String format) {
        String extension = "." + ("SQL_SCRIPT".equals(format) ? "sql" : format.toLowerCase(Locale.ROOT));
        String base = filename;
        if (base.toLowerCase(Locale.ROOT).endsWith(extension)) {
            base = base.substring(0, base.length() - extension.length());
        }
        String suffix = label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        return base + "-" + (suffix.isBlank() ? "application" : suffix) + extension;
    }

    private void synchronize(Map<String, Object> row) {
        Long planId = number(row.get("execution_plan_id"));
        String stored = String.valueOf(row.get("status"));
        if (planId == null || Set.of("READY", "COMPLETED").contains(stored)) return;
        try {
            Map<String, Object> execution = enterprise.requirementExecutionStatus(
                    planId, String.valueOf(row.get("contract_fingerprint")));
            String current = reconciledExecutionStatus(execution);
            boolean pendingConfirmation = PENDING_LAUNCH_CONFIRMATION.equals(row.get("error_message"));
            String error = string(row.get("error_message"));
            if ("SUBMITTED".equals(current) && (pendingConfirmation || "FAILED".equals(stored))) {
                error = PENDING_LAUNCH_CONFIRMATION;
            } else if ((pendingConfirmation || "FAILED".equals(stored)) && !"SUBMITTED".equals(current)) {
                error = "FAILED".equals(current)
                        ? pendingConfirmation
                            ? "Execution failure confirmed. Review application run evidence before creating a new attempt."
                            : error
                        : null;
            }
            if (!current.equals(stored) || !Objects.equals(error, row.get("error_message"))) {
                boolean terminal = Set.of("COMPLETED", "FAILED").contains(current);
                jdbc.update("""
                        UPDATE forge_ai_requirement_fulfillments
                           SET status=?,error_message=?,completed_at=?,updated_at=? WHERE id=? AND status=?
                        """, current, error, terminal ? ts(Instant.now()) : null, ts(Instant.now()), row.get("id"), stored);
            }
        } catch (RuntimeException ignored) {
            if ("FAILED".equals(stored)) {
                jdbc.update("""
                        UPDATE forge_ai_requirement_fulfillments
                           SET status='SUBMITTED',error_message=?,completed_at=NULL,updated_at=?
                         WHERE id=? AND status='FAILED'
                        """, PENDING_LAUNCH_CONFIRMATION, ts(Instant.now()), row.get("id"));
            }
            // An unavailable status lookup never releases the durable launch claim.
        }
    }

    private static String reconciledExecutionStatus(Map<String, Object> execution) {
        if (execution == null) return "SUBMITTED";
        String status = normalizeStatus(string(execution.get("status")));
        // The coordinator can report FAILED as soon as one required application fails,
        // while another application is still writing. Such a plan is not safe to repeat.
        Object children = execution.get("applications");
        if (!(children instanceof Collection<?> applications) || applications.isEmpty()) {
            children = execution.get("evidence");
        }
        if (children instanceof Collection<?> rows && !rows.isEmpty()) {
            boolean unresolvedChild = false;
            boolean requiredFailure = false;
            for (Object child : rows) {
                if (!(child instanceof Map<?, ?> childRow)) {
                    unresolvedChild = true;
                    continue;
                }
                String childStatus = normalizeStatus(string(childRow.get("status")));
                if ("RUNNING".equals(childStatus)) return "RUNNING";
                if ("SUBMITTED".equals(childStatus)) unresolvedChild = true;
                if ("FAILED".equals(childStatus) && !Boolean.FALSE.equals(childRow.get("required"))) {
                    requiredFailure = true;
                }
            }
            if (unresolvedChild) return "SUBMITTED";
            if (requiredFailure && "COMPLETED".equals(status)) return "FAILED";
        }
        return status;
    }

    private RequirementContracts.Fulfillment view(Map<String, Object> row) {
        Long planId = number(row.get("execution_plan_id"));
        JsonNode execution = null;
        // Artifact metadata and download URLs are deliberately exposed only by the dedicated
        // query.run-protected /artifacts route, never by the ordinary assistant.use detail route.
        List<Map<String, Object>> artifacts = List.of();
        if (planId != null) {
            try {
                execution = json.valueToTree(enterprise.requirementExecutionStatus(
                        planId, String.valueOf(row.get("contract_fingerprint"))));
            } catch (RuntimeException ignored) { }
        }
        if (PENDING_LAUNCH_CONFIRMATION.equals(row.get("error_message"))) {
            com.fasterxml.jackson.databind.node.ObjectNode confirmation = execution != null && execution.isObject()
                    ? (com.fasterxml.jackson.databind.node.ObjectNode) execution.deepCopy() : json.createObjectNode();
            confirmation.put("launchAcknowledgement", "PENDING_CONFIRMATION");
            execution = confirmation;
        }
        RequirementContracts.CriteriaOverlay overlay = read(row.get("criteria_overlay_json"),
                RequirementContracts.CriteriaOverlay.class, new RequirementContracts.CriteriaOverlay(List.of(), true));
        return new RequirementContracts.Fulfillment(
                number(row.get("id")), number(row.get("request_id")), String.valueOf(row.get("status")), planId,
                number(row.get("entity_id")), String.valueOf(row.get("entity_name")),
                ((Number) row.get("architecture_version")).intValue(),
                String.valueOf(row.get("architecture_fingerprint")),
                ((Number) row.get("revision_no")).intValue(), String.valueOf(row.get("revision_fingerprint")),
                String.valueOf(row.get("data_requirement_id")), String.valueOf(row.get("operation_type")),
                number(row.get("root_record_count")), overlay, string(row.get("compiled_filter")),
                String.valueOf(row.get("output_format")), readTree(row.get("output_contract_json")),
                String.valueOf(row.get("contract_fingerprint")), execution, artifacts,
                ((Number) row.get("attempt_no")).intValue(), number(row.get("parent_fulfillment_id")),
                String.valueOf(row.get("created_by")), instant(row.get("created_at")),
                instant(row.get("launched_at")), instant(row.get("completed_at")),
                string(row.get("error_message")));
    }

    private Map<String, Object> row(long requirementId, long fulfillmentId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT * FROM forge_ai_requirement_fulfillments WHERE id=? AND request_id=?
                """, fulfillmentId, requirementId);
        if (rows.isEmpty()) throw ApiException.notFound("Requirement fulfillment " + fulfillmentId + " not found");
        return rows.get(0);
    }

    private long insert(String sql, Object... args) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[]{"id"});
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            return statement;
        }, keys);
        Number key = keys.getKeyList().isEmpty()
                ? null : (Number) keys.getKeyList().get(0).get("id");
        if (key == null) key = keys.getKey();
        if (key == null) throw ApiException.conflict("Requirement fulfillment identifier was not generated");
        return key.longValue();
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception exception) { throw ApiException.bad("Could not serialize requirement fulfillment contract"); }
    }

    private String writeCanonical(Object value) {
        try { return canonicalJson.writeValueAsString(value); }
        catch (Exception exception) { throw ApiException.bad("Could not canonicalize requirement fulfillment contract"); }
    }

    private JsonNode readTree(Object value) {
        if (value == null) return json.createObjectNode();
        try { return json.readTree(String.valueOf(value)); }
        catch (Exception ignored) { return json.createObjectNode(); }
    }

    private <T> T read(Object value, Class<T> type, T fallback) {
        if (value == null) return fallback;
        try { return json.readValue(String.valueOf(value), type); }
        catch (Exception ignored) { return fallback; }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    private static String normalizeStatus(String raw) {
        String value = raw == null ? "SUBMITTED" : raw.trim().toUpperCase(Locale.ROOT);
        if (Set.of("DONE", "SUCCESS", "SUCCEEDED", "CERTIFIED", "COMPLETED", "COMPLETED_WITH_WARNINGS").contains(value)) return "COMPLETED";
        if (Set.of("FAILED", "ERROR", "CANCELED", "CANCELLED", "PARTIAL_FAILED", "REJECTED").contains(value)) return "FAILED";
        if (Set.of("RUNNING", "IN_PROGRESS", "EXECUTING").contains(value)) return "RUNNING";
        return "SUBMITTED";
    }

    private static AccessPrincipal current() {
        return AccessContext.current().orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Login required"));
    }

    private static void requirePermissions(AccessPrincipal actor, String... permissions) {
        for (String permission : permissions) {
            if (!actor.hasPermission(permission)) throw ApiException.forbidden("Missing permission: " + permission);
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) throw ApiException.bad(label + " is required");
        return value.trim();
    }

    private static Long number(Object value) {
        if (value instanceof Number number) return number.longValue();
        if (value == null || String.valueOf(value).isBlank()) return null;
        try { return Long.valueOf(String.valueOf(value)); } catch (NumberFormatException ignored) { return null; }
    }

    private static String string(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value);
    }

    private static Instant instant(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof Instant instant) return instant;
        if (value == null) return null;
        try { return Instant.parse(String.valueOf(value)); } catch (Exception ignored) { return null; }
    }

    private static Timestamp ts(Instant value) { return value == null ? null : Timestamp.from(value); }
    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record TableKey(String sliceId, String table) {
        private TableKey {
            sliceId = sliceId == null ? "" : sliceId.trim().toLowerCase(Locale.ROOT);
            table = table == null ? "" : table.trim().toLowerCase(Locale.ROOT);
        }
    }
    private record Field(TableKey table, String column) {}
    private record CompiledCriteria(String rootFilter, List<Map<String, Object>> tableCriteria) {}
}
