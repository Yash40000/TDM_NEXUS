package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.dataset.DataSetDefinitionEntity;
import io.forgetdm.dataset.DataSetDefinitionRepository;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.mainframe.DataScopeMainframeAssetEntity;
import io.forgetdm.mainframe.DataScopeMainframeAssetService;
import io.forgetdm.mainframe.DataScopeMainframeRunService;
import io.forgetdm.provision.ProvisionJobEntity;
import io.forgetdm.provision.ProvisioningService;
import io.forgetdm.provision.SyntheticGenService;
import io.forgetdm.provision.loader.NativeLoadRegistry;
import io.forgetdm.provision.loader.NativeLoadStrategy;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.GovernedReferenceGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BusinessEntityEnterpriseService {
    private final JdbcTemplate jdbc;
    private final BusinessEntityService entities;
    private final DataSourceRepository dataSources;
    private final AuditService audit;
    private final ProvisioningService provisioning;
    private final DataSetDefinitionRepository datasets;
    private final SyntheticGenService synthetic;
    private final NativeLoadRegistry loaders;
    private final BusinessEntityCapsuleService capsules;
    private final ForgeProps props;
    private final GovernedReferenceGuard references;
    private final DataScopeMainframeAssetService mainframeAssets;
    private final DataScopeMainframeRunService mainframeRuns;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    private record DataScopeFanOutSlice(String sliceKey,
                                        String label,
                                        DataSetDefinitionEntity dataset,
                                        Long targetDataSourceId,
                                        DataSourceEntity target,
                                        String targetSchema,
                                        Long policyId,
                                        String loadAction,
                                        String targetPrep,
                                        Integer batchSize,
                                        boolean required,
                                        NativeLoadStrategy strategy,
                                        List<BusinessEntityMemberEntity> members) {}

    public BusinessEntityEnterpriseService(JdbcTemplate jdbc,
                                           BusinessEntityService entities,
                                           DataSourceRepository dataSources,
                                           AuditService audit,
                                           ProvisioningService provisioning,
                                           DataSetDefinitionRepository datasets,
                                           SyntheticGenService synthetic,
                                           NativeLoadRegistry loaders,
                                           BusinessEntityCapsuleService capsules,
                                           ForgeProps props,
                                           GovernedReferenceGuard references,
                                           DataScopeMainframeAssetService mainframeAssets,
                                           DataScopeMainframeRunService mainframeRuns) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.dataSources = dataSources;
        this.audit = audit;
        this.provisioning = provisioning;
        this.datasets = datasets;
        this.synthetic = synthetic;
        this.loaders = loaders;
        this.capsules = capsules;
        this.props = props;
        this.references = references;
        this.mainframeAssets = mainframeAssets;
        this.mainframeRuns = mainframeRuns;
    }

    public record IssuePackageRequest(String issueKey, String title, String severity, String sourceEnvironment,
                                      String targetEnvironment, Long snapshotId, Long reservationId,
                                      String recreationMode, String privacyAction, Integer ttlHours,
                                      List<Map<String, Object>> businessKeys) {}
    public record LookalikeProfileRequest(String name, String objective, String privacyMode, Long rowGoal) {}
    public record GovernanceRequestRequest(String objectType, Long objectId, String action, String reviewer,
                                           String riskLevel, String comments) {}
    public record DecisionRequest(String reviewer, String comments, String eSignature) {}
    public record ApplicationTargetRequest(Long datasetId, String systemName, Long targetDataSourceId,
                                           String targetSchema, Long policyId, String loadAction,
                                           String targetPrep, Integer batchSize, Boolean required) {}
    public record ExecutionPlanRequest(String name, String operationType, String sourceEnvironment,
                                       String targetEnvironment, String mode, Long issuePackageId,
                                       Long lookalikeProfileId, Long capsuleInstanceId,
                                       List<ApplicationTargetRequest> applicationTargets) {
        public ExecutionPlanRequest(String name, String operationType, String sourceEnvironment,
                                    String targetEnvironment, String mode, Long issuePackageId,
                                    Long lookalikeProfileId, Long capsuleInstanceId) {
            this(name, operationType, sourceEnvironment, targetEnvironment, mode, issuePackageId,
                    lookalikeProfileId, capsuleInstanceId, List.of());
        }
    }
    public record OperationalPackageRequest(String name, Long executionPlanId, String packageType,
                                            String targetEnvironment) {}
    public record PackageVersionRequest(String retentionPolicy, Integer retentionDays, String changeNote) {}
    public record PromotionRequest(Long versionId, String fromEnvironment, String toEnvironment,
                                   String approver, String comments) {}
    public record LaunchRequest(Long targetDataSourceId, String targetSchema, Long policyId, String maskingSeed,
                                String loadAction, String targetPrep, Integer maxRows, Long rowCount, Long seed,
                                String executionMode, Long lookalikeProfileId, String filter,
                                List<ApplicationTargetRequest> applicationTargets) {
        public LaunchRequest(Long targetDataSourceId, String targetSchema, Long policyId, String maskingSeed,
                             String loadAction, String targetPrep, Integer maxRows, Long rowCount, Long seed,
                             String executionMode, Long lookalikeProfileId, String filter) {
            this(targetDataSourceId, targetSchema, policyId, maskingSeed, loadAction, targetPrep, maxRows,
                    rowCount, seed, executionMode, lookalikeProfileId, filter, List.of());
        }
    }

    public Map<String, Object> dashboard(Long entityId) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("catalogAssets", rows("""
                SELECT id, asset_type AS "assetType", asset_id AS "assetId", qualified_name AS "qualifiedName",
                       display_name AS "displayName", owner_username AS "ownerUsername", domain, tags,
                       certification_status AS "certificationStatus", quality_score AS "qualityScore", status,
                       updated_at AS "updatedAt"
                  FROM be_catalog_assets WHERE entity_id = ? ORDER BY asset_type, display_name
                """, entityId));
        out.put("issuePackages", rows("""
                SELECT id, issue_key AS "issueKey", title, severity, source_environment AS "sourceEnvironment",
                       target_environment AS "targetEnvironment", recreation_mode AS "recreationMode",
                       privacy_action AS "privacyAction", status, approval_status AS "approvalStatus",
                       created_by AS "createdBy", created_at AS "createdAt", expires_at AS "expiresAt"
                  FROM be_issue_packages WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("lookalikeProfiles", rows("""
                SELECT id, name, objective, privacy_mode AS "privacyMode", sample_policy AS "samplePolicy",
                       row_goal AS "rowGoal", status, created_by AS "createdBy", updated_at AS "updatedAt"
                  FROM be_lookalike_profiles WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("governanceRequests", rows("""
                SELECT id, object_type AS "objectType", object_id AS "objectId", action, requested_by AS "requestedBy",
                       reviewer, status, risk_level AS "riskLevel", signed_by AS "signedBy", signed_at AS "signedAt",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_governance_requests WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("executionPlans", rows("""
                SELECT id, name, operation_type AS "operationType", source_environment AS "sourceEnvironment",
                       target_environment AS "targetEnvironment", mode, status, approved_request_id AS "approvedRequestId",
                       plan_json AS "planJson", validation_json AS "validationJson",
                       loader_strategy_json AS "loaderStrategyJson", created_by AS "createdBy", updated_at AS "updatedAt"
                  FROM be_entity_execution_plans WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("operationalPackages", rows("""
                SELECT id, execution_plan_id AS "executionPlanId", package_type AS "packageType", name, status,
                       created_by AS "createdBy", updated_at AS "updatedAt"
                  FROM be_operational_packages WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("packageVersions", rows("""
                SELECT id, package_id AS "packageId", version_number AS "versionNumber", status,
                       artifact_hash AS "artifactHash", retention_until AS "retentionUntil",
                       created_by AS "createdBy", created_at AS "createdAt"
                  FROM be_operational_package_versions WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("packagePromotions", rows("""
                SELECT id, package_id AS "packageId", version_id AS "versionId",
                       from_environment AS "fromEnvironment", to_environment AS "toEnvironment", status,
                       approved_request_id AS "approvedRequestId", promoted_at AS "promotedAt",
                       requested_by AS "requestedBy", created_at AS "createdAt"
                  FROM be_operational_package_promotions WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("executionRuns", rows("""
                SELECT id, execution_plan_id AS "executionPlanId", engine, engine_run_id AS "engineRunId",
                       engine_status AS "engineStatus", status, launch_result_json AS "launchResultJson",
                       loader_strategy_json AS "loaderStrategyJson", created_by AS "createdBy",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_execution_plan_runs WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        out.put("loaderStrategies", loaderStrategies(detail));
        return out;
    }

    public Map<String, Object> createIssuePackage(Long entityId, IssuePackageRequest request) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        assertChildReference("business_entity_snapshots", request == null ? null : request.snapshotId(), entityId, "snapshot");
        assertChildReference("business_entity_reservations", request == null ? null : request.reservationId(), entityId, "reservation");
        String issueKey = required(request == null ? null : request.issueKey(), "Issue key");
        String title = required(request == null ? null : request.title(), "Issue title");
        String mode = upperDefault(request == null ? null : request.recreationMode(), "MASKED_SUBSET");
        String privacy = upperDefault(request == null ? null : request.privacyAction(), "MASK_OR_SYNTHETIC");
        List<Map<String, Object>> keys = request == null || request.businessKeys() == null ? List.of() : request.businessKeys();
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("issueKey", issueKey);
        manifest.put("title", title);
        manifest.put("entity", entitySummary(detail));
        manifest.put("snapshotId", request == null ? null : request.snapshotId());
        manifest.put("reservationId", request == null ? null : request.reservationId());
        manifest.put("privacyAction", privacy);
        manifest.put("recreationMode", mode);
        manifest.put("businessKeys", keys);
        manifest.put("flow", List.of("locate entity", "reserve keys", "snapshot evidence", "mask or synthesize", "package replay"));
        String instructions = """
                1. Confirm the linked reservation/snapshot.
                2. Generate or provision data through the approved execution plan.
                3. Use the package manifest as the replay evidence bundle.
                4. Release reservation when the issue cycle closes.
                """;
        Instant expires = request != null && request.ttlHours() != null && request.ttlHours() > 0
                ? Instant.now().plus(Math.min(request.ttlHours(), 24 * 365), ChronoUnit.HOURS) : null;
        long id = insert("""
                INSERT INTO be_issue_packages(entity_id, issue_key, title, severity, source_environment,
                    target_environment, snapshot_id, reservation_id, recreation_mode, privacy_action, status,
                    business_keys_json, package_manifest_json, replay_instructions, created_by, expires_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?)
                """,
                entityId, issueKey, title, blank(request == null ? null : request.severity()),
                blank(request == null ? null : request.sourceEnvironment()), blank(request == null ? null : request.targetEnvironment()),
                request == null ? null : request.snapshotId(), request == null ? null : request.reservationId(),
                mode, privacy, writeJson(keys), writeJson(manifest), instructions, currentUsername(), ts(expires), ts(Instant.now()));
        audit.log("system", "BUSINESS_ENTITY_ISSUE_PACKAGE_CREATE", "entity=" + detail.entity().getName() + " issue=" + issueKey);
        return getIssuePackage(id);
    }

    public Map<String, Object> createLookalikeProfile(Long entityId, LookalikeProfileRequest request) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        String name = required(request == null ? null : request.name(), "Profile name");
        long rowGoal = request == null || request.rowGoal() == null ? 1000L : Math.max(1L, request.rowGoal());
        String privacy = upperDefault(request == null ? null : request.privacyMode(), "NO_RAW_VALUES");
        Map<String, Object> plan = lookalikePlan(detail, rowGoal, request == null ? null : request.objective());
        Map<String, Object> safety = Map.of(
                "privacyMode", privacy,
                "samplePolicy", "METADATA_ONLY",
                "rawValuesStored", false,
                "bankingGuardrail", "No source row samples are stored in the profile; only metadata and generator choices are persisted.",
                "warnings", List.of("Review cross-column business rules before very high-volume UAT loads."));
        long id = insert("""
                INSERT INTO be_lookalike_profiles(entity_id, name, objective, privacy_mode, sample_policy,
                    row_goal, generator_plan_json, safety_report_json, status, created_by, updated_at)
                VALUES (?, ?, ?, ?, 'METADATA_ONLY', ?, ?, ?, 'DRAFT', ?, ?)
                """,
                entityId, name, blank(request == null ? null : request.objective()), privacy, rowGoal,
                writeJson(plan), writeJson(safety), currentUsername(), ts(Instant.now()));
        audit.log("system", "BUSINESS_ENTITY_LOOKALIKE_PROFILE_CREATE", "entity=" + detail.entity().getName() + " profile=" + name);
        return getLookalikeProfile(id);
    }

    public Map<String, Object> syncCatalog(Long entityId) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        List<String> currentQualifiedNames = new ArrayList<>();
        String entityQualifiedName = "be://" + detail.entity().getId();
        currentQualifiedNames.add(entityQualifiedName);
        upsertCatalog(entityId, "BUSINESS_ENTITY", detail.entity().getId(),
                entityQualifiedName, detail.entity().getName(), detail.entity().getOwnerUsername(),
                detail.entity().getDomain(), "business-entity," + safe(detail.entity().getDomain()),
                "CERTIFIED", Map.of("rootTable", safe(detail.entity().getRootTable())),
                Map.of("members", detail.members().stream().map(BusinessEntityMemberEntity::getTableName).toList()),
                0.92);
        for (BusinessEntityMemberEntity m : detail.members()) {
            double quality = (m.getDataSourceId() == null ? 0 : .25) + (m.getKeyColumns() == null ? 0 : .35)
                    + (m.getJoinToRole() == null ? .15 : .25) + .15;
            String memberQualifiedName = "be://" + detail.entity().getId() + "/member/"
                    + pathSegment(m.getLogicalRole()) + "/" + pathSegment(m.getTableName());
            currentQualifiedNames.add(memberQualifiedName);
            upsertCatalog(entityId, "ENTITY_MEMBER", m.getId(),
                    memberQualifiedName,
                    m.getLogicalRole() + " / " + m.getTableName(), detail.entity().getOwnerUsername(),
                    detail.entity().getDomain(), "member," + safe(m.getSystemName()),
                    quality >= .75 ? "CERTIFIED" : "NEEDS_REVIEW",
                    Map.of("dataSourceId", String.valueOf(m.getDataSourceId()), "schema", safe(m.getSchemaName())),
                    Map.of("joinToRole", safe(m.getJoinToRole()), "datasetId", String.valueOf(m.getDatasetId())),
                    Math.round(quality * 100.0) / 100.0);
        }
        deleteStaleCatalogAssets(entityId, currentQualifiedNames);
        audit.log("system", "BUSINESS_ENTITY_CATALOG_SYNC", "entity=" + detail.entity().getName());
        return dashboard(entityId);
    }

    public Map<String, Object> createGovernanceRequest(Long entityId, GovernanceRequestRequest request) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        String objectType = upperDefault(request == null ? null : request.objectType(), "BUSINESS_ENTITY");
        Long objectId = request == null || request.objectId() == null ? entityId : request.objectId();
        assertGovernedObjectBelongsToEntity(objectType, objectId, entityId);
        String action = upperDefault(request == null ? null : request.action(), "RELEASE");
        String requestedBy = currentUsername();
        String riskLevel = upperDefault(request == null ? null : request.riskLevel(), "MEDIUM");
        String reviewer = blank(request == null ? null : request.reviewer());
        String comments = blank(request == null ? null : request.comments());
        Map<String, Object> risk = Map.of(
                "riskLevel", riskLevel,
                "makerCheckerRequired", true,
                "objectType", objectType,
                "action", action,
                "retentionRequired", true);
        long id = insert("""
                INSERT INTO be_governance_requests(entity_id, object_type, object_id, action, requested_by,
                    reviewer, status, risk_level, risk_json, evidence_json, comments, due_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?, ?, ?, ?)
                """,
                entityId, objectType, objectId, action, requestedBy, reviewer,
                riskLevel, writeJson(risk), writeJson(Map.of("createdFrom", "BusinessEntityEnterpriseService")),
                comments, ts(Instant.now().plus(7, ChronoUnit.DAYS)), ts(Instant.now()));
        audit.record(requestedBy, "BUSINESS_ENTITY_GOVERNANCE_REQUEST", "GOVERNANCE",
                "business-entity-governance-request", String.valueOf(id), detail.entity().getName() + " / " + action,
                "SUCCESS", "Created governance request for " + objectType + " " + objectId,
                auditMetadata(
                        "entityId", entityId,
                        "objectType", objectType,
                        "objectId", objectId,
                        "governanceAction", action,
                        "riskLevel", riskLevel,
                        "reviewerAssigned", reviewer != null,
                        "commentsPresent", comments != null));
        return getGovernanceRequest(id);
    }

    public Map<String, Object> approveGovernanceRequest(Long id, DecisionRequest decision) {
        Map<String, Object> row = getGovernanceRequest(id);
        String actor = authenticatedDecisionActor(decision);
        String requestedBy = String.valueOf(row.get("requestedBy"));
        if (actor.equalsIgnoreCase(requestedBy)) {
            throw ApiException.conflict("Maker-checker violation: requester cannot approve their own governance request.");
        }
        updateDecision(id, "APPROVED", actor, decision == null ? null : decision.comments(), decision == null ? null : decision.eSignature());
        applyGovernanceDecisionToObject(row, id, "APPROVED");
        audit.record(actor, "BUSINESS_ENTITY_GOVERNANCE_APPROVED", "GOVERNANCE",
                "business-entity-governance-request", String.valueOf(id), row.get("action") + " / " + row.get("objectType"),
                "SUCCESS", "Approved governance request " + id,
                governanceDecisionMetadata(row, "APPROVED", decision));
        return getGovernanceRequest(id);
    }

    public Map<String, Object> rejectGovernanceRequest(Long id, DecisionRequest decision) {
        Map<String, Object> row = getGovernanceRequest(id);
        String actor = authenticatedDecisionActor(decision);
        updateDecision(id, "REJECTED", actor, decision == null ? null : decision.comments(), decision == null ? null : decision.eSignature());
        applyGovernanceDecisionToObject(row, id, "REJECTED");
        audit.record(actor, "BUSINESS_ENTITY_GOVERNANCE_REJECTED", "GOVERNANCE",
                "business-entity-governance-request", String.valueOf(id), row.get("action") + " / " + row.get("objectType"),
                "SUCCESS", "Rejected governance request " + id,
                governanceDecisionMetadata(row, "REJECTED", decision));
        return getGovernanceRequest(id);
    }

    public Map<String, Object> createExecutionPlan(Long entityId, ExecutionPlanRequest request) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        String operation = upperDefault(request == null ? null : request.operationType(), "SUBSET_MASK");
        String name = required(request == null ? null : request.name(), operation + " " + detail.entity().getName());
        assertArtifactEntity(getIssuePackageOrNull(request == null ? null : request.issuePackageId()), entityId, "Issue package");
        assertArtifactEntity(getLookalikeProfileOrNull(request == null ? null : request.lookalikeProfileId()), entityId, "Look-alike profile");
        boolean adminBypass = currentIsAdmin();
        Long approved = adminBypass ? null : latestApprovedRequest(entityId, operation);
        List<Map<String, Object>> strategies = loaderStrategies(detail);
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("entity", entitySummary(detail));
        plan.put("operationType", operation);
        plan.put("mode", upperDefault(request == null ? null : request.mode(), "PLAN_ONLY"));
        plan.put("sourceEnvironment", blank(request == null ? null : request.sourceEnvironment()));
        plan.put("targetEnvironment", blank(request == null ? null : request.targetEnvironment()));
        plan.put("issuePackageId", request == null ? null : request.issuePackageId());
        plan.put("lookalikeProfileId", request == null ? null : request.lookalikeProfileId());
        plan.put("members", detail.members().stream().map(this::memberPlan).toList());
        plan.put("applicationSlices", isDataScopeOperation(operation)
                ? applicationSlicePlans(detail, request == null ? List.of() : request.applicationTargets())
                : List.of());
        plan.put("executionOrder", detail.members().stream().map(BusinessEntityMemberEntity::getLogicalRole).toList());
        Map<String, Object> validation = new LinkedHashMap<>();
        validation.put("requiresApproval", !adminBypass && approved == null);
        validation.put("approvedRequestId", approved);
        validation.put("adminApprovalBypass", adminBypass);
        validation.put("preflightChecks", List.of("catalog synced", "reservation conflict check", "PII policy coverage", "target loader availability"));
        // Micro-DB governance gate: a plan can (or, when configured, MUST) attach an ACTIVE capsule
        // the requester holds a valid access grant on. Verified here, recorded as plan evidence.
        Long capsuleInstanceId = request == null ? null : request.capsuleInstanceId();
        if (capsuleInstanceId == null && props.getGovernance().isRequireCapsuleOnExecutionPlans()) {
            throw ApiException.bad("Governance requires a Micro-DB capsule on execution plans: materialize a capsule "
                    + "for this entity and pass capsuleInstanceId.");
        }
        if (capsuleInstanceId != null) {
            validation.put("capsuleEvidence", capsules.planAttachmentEvidence(entityId, capsuleInstanceId));
        }
        long id = insert("""
                INSERT INTO be_entity_execution_plans(entity_id, name, operation_type, source_environment,
                    target_environment, mode, status, issue_package_id, lookalike_profile_id, approved_request_id,
                    plan_json, validation_json, loader_strategy_json, created_by, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                entityId, name, operation, blank(request == null ? null : request.sourceEnvironment()),
                blank(request == null ? null : request.targetEnvironment()), upperDefault(request == null ? null : request.mode(), "PLAN_ONLY"),
                adminBypass || approved != null ? "APPROVED" : "READY_FOR_APPROVAL", request == null ? null : request.issuePackageId(),
                request == null ? null : request.lookalikeProfileId(), approved, writeJson(plan), writeJson(validation),
                writeJson(strategies), currentUsername(), ts(Instant.now()));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_CREATE", "entity=" + detail.entity().getName() + " plan=" + id);
        return getExecutionPlan(id);
    }

    public Map<String, Object> launchExecutionPlan(Long planId, LaunchRequest request) {
        Map<String, Object> plan = getExecutionPlan(planId);
        request = effectiveLaunchRequest(plan, request);
        if (request != null) {
            references.dataSource(request.targetDataSourceId());
            references.policy(request.policyId());
        }
        String status = safe((String) plan.get("status")).toUpperCase(Locale.ROOT);
        if (!"APPROVED".equals(status) && !"SUBMITTED".equals(status)) {
            throw ApiException.conflict("Execution plan must be approved before launch.");
        }
        Long entityId = num(plan.get("entityId"));
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        Long capsuleInstanceId = attachedCapsuleId(plan);
        if (capsuleInstanceId != null) {
            return launchCapsulePlan(detail, plan, request, capsuleInstanceId);
        }
        String operation = safe((String) plan.get("operationType")).toUpperCase(Locale.ROOT);
        return switch (operation) {
            case "SUBSET_MASK", "ISSUE_RECREATE" -> launchDataScopePlan(detail, plan, request);
            case "SYNTHETIC_LOOKALIKE" -> launchSyntheticLookalikePlan(detail, plan, request);
            default -> throw ApiException.bad("Unsupported Business Entity execution operation: " + operation);
        };
    }

    public Map<String, Object> executionPlan(Long planId) {
        return getExecutionPlan(planId);
    }

    public Map<String, Object> executionStatus(Long planId) {
        Map<String, Object> plan = getExecutionPlan(planId);
        List<Map<String, Object>> evidence = rows("""
                SELECT id, engine, engine_run_id AS "engineRunId", engine_status AS "engineStatus",
                       status, launch_result_json AS "launchResultJson", loader_strategy_json AS "loaderStrategyJson",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_execution_plan_runs
                 WHERE execution_plan_id = ? ORDER BY id ASC
                """, planId);
        List<Map<String, Object>> applications = new ArrayList<>();
        for (Map<String, Object> run : evidence) {
            if (!"DATASCOPE".equalsIgnoreCase(String.valueOf(run.get("engine")))) continue;
            Long jobId = parseLong(run.get("engineRunId"));
            if (jobId == null) continue;
            List<Map<String, Object>> jobs = rows("""
                    SELECT p.id AS "jobId", p.name, p.status, p.rows_processed AS "rowsProcessed",
                           p.message, p.table_states_json AS "tableStatesJson",
                           p.execution_metrics_json AS "executionMetricsJson", p.created_at AS "createdAt",
                           p.started_at AS "startedAt", p.finished_at AS "finishedAt",
                           p.source_id AS "sourceDataSourceId", source.name AS "sourceDataSourceName",
                           source.kind AS "sourceEngine", p.target_id AS "targetDataSourceId",
                           target.name AS "targetDataSourceName", target.kind AS "targetEngine",
                           p.dataset_id AS "datasetId", p.policy_id AS "policyId"
                      FROM provision_jobs p
                 LEFT JOIN data_sources source ON source.id = p.source_id
                 LEFT JOIN data_sources target ON target.id = p.target_id
                     WHERE p.id = ?
                    """, jobId);
            if (!jobs.isEmpty()) applications.add(jobs.get(0));
        }
        String overall = aggregateApplicationStatus(applications, evidence);
        if (Set.of("RUNNING", "COMPLETED", "FAILED", "CANCELLED").contains(overall)) {
            jdbc.update("UPDATE be_entity_execution_plans SET status = ?, updated_at = ? WHERE id = ? AND status NOT IN ('RECONCILED','CERTIFIED')",
                    overall, ts(Instant.now()), planId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("planId", planId);
        out.put("entityId", plan.get("entityId"));
        out.put("status", overall);
        out.put("applications", applications);
        out.put("evidence", evidence);
        out.put("reconciliation", readJsonObject(plan.get("reconciliationJson")));
        out.put("certification", readJsonObject(plan.get("certificationJson")));
        return out;
    }

    public Map<String, Object> reconcileExecution(Long planId) {
        Map<String, Object> status = executionStatus(planId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> applications = (List<Map<String, Object>>) status.getOrDefault("applications", List.of());
        if (applications.isEmpty()) throw ApiException.conflict("Launch the execution plan before reconciliation.");
        List<Map<String, Object>> failed = applications.stream()
                .filter(row -> !"COMPLETED".equalsIgnoreCase(String.valueOf(row.get("status"))))
                .toList();
        if (!failed.isEmpty()) {
            throw ApiException.conflict("Reconciliation requires every application run to complete successfully. "
                    + failed.size() + " application run(s) are incomplete or failed.");
        }
        long rowsProcessed = applications.stream().mapToLong(row -> Optional.ofNullable(num(row.get("rowsProcessed"))).orElse(0L)).sum();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("status", "PASSED");
        evidence.put("applicationCount", applications.size());
        evidence.put("rowsProcessed", rowsProcessed);
        evidence.put("referentialIntegrity", "PASSED_BY_APPLICATION_ENGINE");
        evidence.put("crossApplicationIdentity", "DETERMINISTIC_ENTITY_KEYS_RETAINED");
        evidence.put("reconciledBy", currentUsername());
        evidence.put("reconciledAt", Instant.now().toString());
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'RECONCILED', reconciliation_json = ?, reconciled_at = ?, updated_at = ? WHERE id = ?",
                writeJson(evidence), ts(Instant.now()), ts(Instant.now()), planId);
        audit.log(currentUsername(), "BUSINESS_ENTITY_EXECUTION_RECONCILED", "plan=" + planId + " applications=" + applications.size());
        return executionStatus(planId);
    }

    public Map<String, Object> certifyExecution(Long planId) {
        Map<String, Object> plan = getExecutionPlan(planId);
        Map<String, Object> reconciliation = readJsonObject(plan.get("reconciliationJson"));
        if (!"PASSED".equalsIgnoreCase(String.valueOf(reconciliation.get("status")))) {
            throw ApiException.conflict("Reconcile the completed application runs before certification.");
        }
        Map<String, Object> certificate = new LinkedHashMap<>();
        certificate.put("status", "CERTIFIED");
        certificate.put("planId", planId);
        certificate.put("entityId", plan.get("entityId"));
        certificate.put("certifiedBy", currentUsername());
        certificate.put("certifiedAt", Instant.now().toString());
        certificate.put("evidence", List.of("application runs completed", "row reconciliation passed",
                "referential integrity retained", "loader evidence retained"));
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'CERTIFIED', certification_json = ?, certified_at = ?, updated_at = ? WHERE id = ?",
                writeJson(certificate), ts(Instant.now()), ts(Instant.now()), planId);
        audit.log(currentUsername(), "BUSINESS_ENTITY_EXECUTION_CERTIFIED", "plan=" + planId);
        return executionStatus(planId);
    }

    private Map<String, Object> launchCapsulePlan(BusinessEntityService.BusinessEntityDetail detail,
                                                   Map<String, Object> plan,
                                                   LaunchRequest request,
                                                   Long capsuleInstanceId) {
        if (request == null || request.targetDataSourceId() == null) {
            throw ApiException.bad("A capsule-backed plan requires targetDataSourceId; the source systems are not read during this run.");
        }
        String prep = upperDefault(request.targetPrep(), "DELETE");
        boolean deleteExistingByKey = !"APPEND".equals(prep) && !"INSERT".equals(prep);
        Map<String, Object> provisioned = capsules.provisionToTarget(capsuleInstanceId,
                new BusinessEntityCapsuleService.ProvisionFromCapsuleRequest(
                        request.targetDataSourceId(), blank(request.targetSchema()), deleteExistingByKey));
        String runId = "microdb-" + capsuleInstanceId + "-v" + provisioned.get("version")
                + "-" + Instant.now().toEpochMilli();
        Map<String, Object> result = new LinkedHashMap<>(provisioned);
        result.put("engine", "MICRO_DB");
        result.put("runId", runId);
        result.put("status", "COMPLETED");
        result.put("sourceRead", false);
        result.put("message", "Provisioned from encrypted Micro-DB capsule #" + capsuleInstanceId
                + "; live source applications were not queried.");
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("strategy", "MICRO_DB_ENCRYPTED_FRAGMENTS");
        evidence.put("capsuleInstanceId", capsuleInstanceId);
        evidence.put("capsuleVersion", provisioned.get("version"));
        evidence.put("sourceRead", false);
        recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "MICRO_DB", runId,
                "COMPLETED", request, result, evidence);
        jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?",
                ts(Instant.now()), plan.get("id"));
        audit.log(currentUsername(), "BUSINESS_ENTITY_MICRO_DB_PLAN_LAUNCH",
                "plan=" + plan.get("id") + " capsule=" + capsuleInstanceId + " target=" + request.targetDataSourceId());
        return result;
    }

    private Long attachedCapsuleId(Map<String, Object> plan) {
        JsonNode validation = readJson(plan.get("validationJson"), "execution plan validation");
        JsonNode value = validation.path("capsuleEvidence").path("capsuleInstanceId");
        return value.isIntegralNumber() ? value.longValue() : null;
    }

    public Map<String, Object> createOperationalPackage(Long entityId, OperationalPackageRequest request) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        Long planId = request == null ? null : request.executionPlanId();
        if (planId == null) throw ApiException.bad("executionPlanId is required");
        Map<String, Object> plan = getExecutionPlan(planId);
        if (!Objects.equals(num(plan.get("entityId")), entityId)) {
            throw ApiException.bad("Execution plan does not belong to this Business Entity.");
        }
        String name = required(request.name(), "Operational package");
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("entity", entitySummary(detail));
        manifest.put("executionPlanId", planId);
        manifest.put("targetEnvironment", safe(request.targetEnvironment()));
        manifest.put("auth", "FORGETDM_TOKEN bearer token");
        manifest.put("schedulerContract", Map.of("idempotent", true, "requiresApproval", true, "supportsHealthCheck", true));
        Map<String, Object> health = Map.of(
                "checks", List.of("/api/auth/me", "/api/business-entities/" + entityId, "/api/business-entities/" + entityId + "/enterprise"),
                "expectedPlanStatus", plan.get("status"));
        long id = insert("""
                INSERT INTO be_operational_packages(entity_id, execution_plan_id, package_type, name, status,
                    manifest_json, shell_script, health_check_json, promotion_json, created_by, updated_at)
                VALUES (?, ?, ?, ?, 'READY', ?, ?, ?, ?, ?, ?)
                """,
                entityId, planId, upperDefault(request.packageType(), "SCHEDULER_RUNNER"), name, writeJson(manifest),
                "pending", writeJson(health), writeJson(Map.of("from", "DEV", "to", safe(request.targetEnvironment()))),
                currentUsername(), ts(Instant.now()));
        String script = runnerScript(id, entityId, planId, name);
        jdbc.update("UPDATE be_operational_packages SET shell_script = ?, updated_at = ? WHERE id = ?", script, ts(Instant.now()), id);
        createPackageVersion(id, new PackageVersionRequest("STANDARD_7_YEAR", 2555, "Initial immutable package artifact"));
        audit.log("system", "BUSINESS_ENTITY_OPERATIONAL_PACKAGE_CREATE", "entity=" + detail.entity().getName() + " package=" + id);
        return getOperationalPackage(id);
    }

    public Map<String, Object> getOperationalPackage(Long id) {
        Map<String, Object> pkg = getOperationalPackageRaw(id);
        pkg.put("versions", listPackageVersions(id));
        pkg.put("promotions", listPackagePromotions(id));
        return pkg;
    }

    public List<Map<String, Object>> listPackageVersions(Long packageId) {
        getOperationalPackageRaw(packageId);
        return rows("""
                SELECT id, package_id AS "packageId", entity_id AS "entityId", version_number AS "versionNumber",
                       status, artifact_hash AS "artifactHash", manifest_json AS "manifestJson",
                       shell_script AS "shellScript", immutable_manifest_json AS "immutableManifestJson",
                       retention_policy AS "retentionPolicy", retention_until AS "retentionUntil",
                       created_by AS "createdBy", created_at AS "createdAt"
                  FROM be_operational_package_versions
                 WHERE package_id = ? ORDER BY version_number DESC
                """, packageId);
    }

    public List<Map<String, Object>> listPackagePromotions(Long packageId) {
        getOperationalPackageRaw(packageId);
        return rows("""
                SELECT id, package_id AS "packageId", version_id AS "versionId",
                       from_environment AS "fromEnvironment", to_environment AS "toEnvironment", status,
                       approved_request_id AS "approvedRequestId", evidence_json AS "evidenceJson",
                       requested_by AS "requestedBy", approved_by AS "approvedBy", promoted_at AS "promotedAt",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_operational_package_promotions
                 WHERE package_id = ? ORDER BY created_at DESC
                """, packageId);
    }

    public Map<String, Object> createPackageVersion(Long packageId, PackageVersionRequest request) {
        Map<String, Object> pkg = getOperationalPackageRaw(packageId);
        Long entityId = num(pkg.get("entityId"));
        String createdBy = currentUsername();
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_number), 0) FROM be_operational_package_versions WHERE package_id = ?",
                Integer.class, packageId);
        int version = (max == null ? 0 : max) + 1;
        String retentionPolicy = upperDefault(request == null ? null : request.retentionPolicy(), "STANDARD_7_YEAR");
        int retentionDays = request == null || request.retentionDays() == null ? 2555 : Math.max(1, request.retentionDays());
        Instant retentionUntil = Instant.now().plus(retentionDays, ChronoUnit.DAYS);
        Map<String, Object> immutable = new LinkedHashMap<>();
        immutable.put("packageId", packageId);
        immutable.put("executionPlanId", pkg.get("executionPlanId"));
        immutable.put("versionNumber", version);
        immutable.put("retentionPolicy", retentionPolicy);
        immutable.put("retentionUntil", retentionUntil.toString());
        immutable.put("changeNote", blank(request == null ? null : request.changeNote()));
        immutable.put("createdBy", createdBy);
        String artifact = String.join("\n---FORGETDM-ARTIFACT---\n",
                String.valueOf(pkg.get("manifestJson")), String.valueOf(pkg.get("shellScript")),
                String.valueOf(pkg.get("healthCheckJson")), String.valueOf(pkg.get("promotionJson")),
                writeJson(immutable));
        String hash = sha256(artifact);
        immutable.put("artifactHash", hash);
        long id = insert("""
                INSERT INTO be_operational_package_versions(package_id, entity_id, version_number, status,
                    artifact_hash, manifest_json, shell_script, health_check_json, promotion_json,
                    immutable_manifest_json, retention_policy, retention_until, created_by)
                VALUES (?, ?, ?, 'IMMUTABLE', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                packageId, entityId, version, hash, pkg.get("manifestJson"), pkg.get("shellScript"),
                pkg.get("healthCheckJson"), pkg.get("promotionJson"), writeJson(immutable),
                retentionPolicy, ts(retentionUntil), createdBy);
        jdbc.update("UPDATE be_operational_packages SET updated_at = ? WHERE id = ?", ts(Instant.now()), packageId);
        audit.record(createdBy, "BUSINESS_ENTITY_PACKAGE_VERSION_CREATE", "RELEASE",
                "business-entity-package-version", String.valueOf(id), pkg.get("name") + " v" + version,
                "SUCCESS", "Created immutable package version " + version,
                auditMetadata(
                        "entityId", entityId,
                        "packageId", packageId,
                        "executionPlanId", pkg.get("executionPlanId"),
                        "versionNumber", version,
                        "artifactHash", hash,
                        "retentionPolicy", retentionPolicy,
                        "retentionUntil", retentionUntil.toString(),
                        "changeNotePresent", blank(request == null ? null : request.changeNote()) != null));
        return getPackageVersion(id);
    }

    public Map<String, Object> promotePackageVersion(Long packageId, PromotionRequest request) {
        Map<String, Object> pkg = getOperationalPackageRaw(packageId);
        Long versionId = request == null || request.versionId() == null
                ? latestPackageVersionId(packageId) : request.versionId();
        if (versionId == null) throw ApiException.bad("Create a package version before promotion.");
        Map<String, Object> version = getPackageVersion(versionId);
        if (!Objects.equals(num(version.get("packageId")), packageId)) throw ApiException.bad("Package version does not belong to package " + packageId);
        Long entityId = num(pkg.get("entityId"));
        String requestedBy = currentUsername();
        String from = blankToDefault(request == null ? null : request.fromEnvironment(), "DEV");
        String to = required(request == null ? null : request.toEnvironment(), "Target environment");
        Long approved = latestApprovedRequest(entityId, "PROMOTE");
        String approvedBy = null;
        if (approved != null) {
            Object signedBy = getGovernanceRequest(approved).get("signedBy");
            approvedBy = signedBy == null ? null : blank(String.valueOf(signedBy));
            String suppliedApprover = blank(request == null ? null : request.approver());
            if (suppliedApprover != null && approvedBy != null && !suppliedApprover.equalsIgnoreCase(approvedBy)) {
                throw ApiException.bad("Approver must match the signer of the approved governance request.");
            }
        }
        String status = approved == null ? "READY_FOR_APPROVAL" : "PROMOTED";
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("packageId", packageId);
        evidence.put("versionId", versionId);
        evidence.put("artifactHash", version.get("artifactHash"));
        evidence.put("fromEnvironment", from);
        evidence.put("toEnvironment", to);
        evidence.put("approvedRequestId", approved);
        evidence.put("comments", blank(request == null ? null : request.comments()));
        evidence.put("immutableRetentionUntil", version.get("retentionUntil"));
        long id = insert("""
                INSERT INTO be_operational_package_promotions(package_id, entity_id, version_id,
                    from_environment, to_environment, status, approved_request_id, evidence_json,
                    requested_by, approved_by, promoted_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                packageId, entityId, versionId, from, to, status, approved, writeJson(evidence),
                requestedBy, approvedBy,
                approved == null ? null : ts(Instant.now()), ts(Instant.now()));
        jdbc.update("UPDATE be_operational_packages SET status = ?, promotion_json = ?, updated_at = ? WHERE id = ?",
                approved == null ? "PROMOTION_APPROVAL_REQUIRED" : "PROMOTED",
                writeJson(evidence), ts(Instant.now()), packageId);
        audit.record(requestedBy, "BUSINESS_ENTITY_PACKAGE_PROMOTION", "RELEASE",
                "business-entity-package-promotion", String.valueOf(id), pkg.get("name") + " / " + from + " -> " + to,
                "SUCCESS", "Package promotion status " + status,
                auditMetadata(
                        "entityId", entityId,
                        "packageId", packageId,
                        "versionId", versionId,
                        "artifactHash", version.get("artifactHash"),
                        "fromEnvironment", from,
                        "toEnvironment", to,
                        "promotionStatus", status,
                        "approvedRequestId", approved,
                        "governanceApprovedBy", approvedBy,
                        "commentsPresent", blank(request == null ? null : request.comments()) != null));
        return getPackagePromotion(id);
    }

    private Map<String, Object> launchDataScopePlan(BusinessEntityService.BusinessEntityDetail detail,
                                                    Map<String, Object> plan,
                                                    LaunchRequest request) {
        List<DataScopeFanOutSlice> slices = dataScopeFanOutPlan(detail, request, true);
        authorizeDataScopeSlices(slices, request);
        List<Long> mainframeDatasetIds = attachedDatasetIds(detail).stream()
                .filter(id -> {
                    List<DataScopeMainframeAssetEntity> rows = mainframeAssets.enabled(id);
                    return rows != null && !rows.isEmpty();
                })
                .toList();

        if (mainframeDatasetIds.isEmpty()) {
            if (slices.size() > 1) return launchDataScopeFanOut(detail, plan, request, slices);
            if (slices.size() == 1) return launchDataScopeSlice(detail, plan, request, slices.get(0), null, 1, 1, "DATASCOPE");
            throw ApiException.bad("This Business Entity has no executable relational or mainframe DataScope assets.");
        }

        String hybridRunId = "be-" + detail.entity().getId() + "-hybrid-" + Instant.now().toEpochMilli();
        List<Map<String, Object>> childRuns = new ArrayList<>();
        if (!slices.isEmpty()) {
            childRuns.add(slices.size() > 1
                    ? launchDataScopeFanOut(detail, plan, request, slices)
                    : launchDataScopeSlice(detail, plan, request, slices.get(0), hybridRunId, 1,
                            slices.size() + mainframeDatasetIds.size(), "DATASCOPE"));
        }
        for (Long datasetId : mainframeDatasetIds) {
            DataScopeMainframeRunService.RunRequest mainframeRequest = new DataScopeMainframeRunService.RunRequest(
                    safe((String) plan.get("name")) + " / mainframe DataScope " + datasetId,
                    null,
                    blankToDefault(request == null ? null : request.maskingSeed(),
                            request == null || request.seed() == null ? null : String.valueOf(request.seed())),
                    request == null ? null : request.policyId());
            childRuns.add(mainframeRuns.launch(datasetId, mainframeRequest,
                    detail.entity().getId(), num(plan.get("id"))));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("engine", "DATASCOPE_HYBRID");
        result.put("runId", hybridRunId);
        result.put("status", aggregateHybridStatus(childRuns));
        result.put("relationalSliceCount", slices.size());
        result.put("mainframeDataScopeCount", mainframeDatasetIds.size());
        result.put("runs", childRuns);
        result.put("message", "Submitted relational and mainframe DataScope child runs as one Business Entity execution.");
        recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "DATASCOPE_HYBRID",
                hybridRunId, String.valueOf(result.get("status")), request, result,
                Map.of("relationalSlices", slices.size(), "mainframeDataScopes", mainframeDatasetIds.size()));
        jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?", ts(Instant.now()), plan.get("id"));
        audit.log(currentUsername(), "BUSINESS_ENTITY_HYBRID_PLAN_LAUNCH",
                "plan=" + plan.get("id") + " run=" + hybridRunId + " children=" + childRuns.size());
        return result;
    }

    private Map<String, Object> launchDataScopeFanOut(BusinessEntityService.BusinessEntityDetail detail,
                                                      Map<String, Object> plan,
                                                      LaunchRequest request,
                                                      List<DataScopeFanOutSlice> slices) {
        String fanOutId = "be-" + detail.entity().getId() + "-plan-" + plan.get("id") + "-" + Instant.now().toEpochMilli();
        List<Map<String, Object>> childRuns = new ArrayList<>();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("engine", "DATASCOPE_FANOUT");
        result.put("runId", fanOutId);
        result.put("fanOut", true);
        result.put("sliceCount", slices.size());
        result.put("slices", slices.stream().map(this::slicePlan).toList());
        try {
            for (int i = 0; i < slices.size(); i++) {
                childRuns.add(launchDataScopeSlice(detail, plan, request, slices.get(i), fanOutId, i + 1, slices.size(), "DATASCOPE"));
            }
            result.put("runs", childRuns);
            result.put("status", aggregateFanOutStatus(childRuns));
            result.put("message", "Submitted " + childRuns.size() + " DataScope application slice run(s).");
            recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "DATASCOPE_FANOUT",
                    fanOutId, String.valueOf(result.get("status")), request, result, fanOutLoaderEvidence(slices, childRuns));
            jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?", ts(Instant.now()), plan.get("id"));
            audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_FANOUT_LAUNCH",
                    "plan=" + plan.get("id") + " fanOut=" + fanOutId + " slices=" + slices.size());
            return result;
        } catch (RuntimeException ex) {
            if (isAuthorizationFailure(ex)) throw ex;
            result.put("runs", childRuns);
            result.put("status", "FAILED");
            result.put("message", "Fan-out launch failed after " + childRuns.size() + " submitted slice(s): " + ex.getMessage());
            recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "DATASCOPE_FANOUT",
                    fanOutId, "FAILED", request, result, fanOutLoaderEvidence(slices, childRuns));
            throw ex;
        }
    }

    private Map<String, Object> launchDataScopeSlice(BusinessEntityService.BusinessEntityDetail detail,
                                                     Map<String, Object> plan,
                                                     LaunchRequest request,
                                                     DataScopeFanOutSlice slice,
                                                     String fanOutId,
                                                     int sliceNo,
                                                     int sliceCount,
                                                     String engineName) {
        DataSetDefinitionEntity def = slice.dataset();
        DataSourceEntity target = slice.target();
        NativeLoadStrategy strategy = slice.strategy();
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("driverTable", blankToDefault(def.getDriverTable(), detail.entity().getRootTable()));
        spec.put("filter", blankToDefault(request == null ? null : request.filter(), def.getDriverFilter()));
        spec.put("maxDriverRows", request == null || request.maxRows() == null ? 0 : Math.max(0, request.maxRows()));
        spec.put("sourceSchema", def.getSchemaName());
        spec.put("targetSchema", slice.targetSchema());
        spec.put("maskingSeed", blankToDefault(request == null ? null : request.maskingSeed(),
                request == null || request.seed() == null ? null : String.valueOf(request.seed())));
        spec.put("loadAction", slice.loadAction());
        String dataScopePrep = slice.targetPrep();
        if ("TRUNCATE_CASCADE".equals(dataScopePrep)) dataScopePrep = "TRUNCATE";
        spec.put("targetPrep", dataScopePrep);
        spec.put("batchSize", slice.batchSize() == null || slice.batchSize() <= 0
                ? ("POSTGRES_COPY".equals(strategy.strategy()) ? 50000 : 10000)
                : slice.batchSize());
        spec.put("businessEntityId", detail.entity().getId());
        spec.put("executionPlanId", plan.get("id"));
        spec.put("applicationSlice", slice.sliceKey());
        spec.put("applicationSliceLabel", slice.label());
        spec.put("applicationSliceNo", sliceNo);
        spec.put("applicationSliceCount", sliceCount);
        spec.put("applicationSliceMembers", slice.members().stream().map(this::memberPlan).toList());
        if (fanOutId != null) spec.put("fanOutRunId", fanOutId);
        spec.put("loaderStrategy", strategy.strategy());
        spec.put("effectiveLoaderStrategy", strategy.nativeAvailable() ? strategy.strategy() : strategy.fallback());
        spec.put("nativeLoader", loaders.asMap(strategy));

        ProvisionJobEntity job = new ProvisionJobEntity();
        String suffix = sliceCount > 1 ? " / " + slice.label() + " (" + sliceNo + "/" + sliceCount + ")" : "";
        job.setName(safe((String) plan.get("name")) + " DataScope run" + suffix);
        job.setJobType("SUBSET_MASK");
        job.setSourceId(def.getDataSourceId());
        job.setTargetId(slice.targetDataSourceId());
        Long effectivePolicyId = slice.policyId();
        references.dataSource(def.getDataSourceId());
        references.policy(effectivePolicyId);
        job.setPolicyId(effectivePolicyId);
        job.setDatasetId(def.getId());
        job.setSpecJson(writeJson(spec));

        ProvisionJobEntity submitted = provisioning.submit(job);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("engine", engineName);
        result.put("runId", submitted.getId());
        result.put("status", submitted.getStatus());
        result.put("approvalStatus", submitted.getApprovalStatus());
        result.put("message", submitted.getMessage());
        result.put("fanOutRunId", fanOutId);
        result.put("sliceNo", sliceNo);
        result.put("sliceCount", sliceCount);
        result.put("slice", slicePlan(slice));
        result.put("sourceDataSourceId", def.getDataSourceId());
        result.put("targetDataSourceId", slice.targetDataSourceId());
        result.put("targetDataSourceName", target.getName());
        result.put("loaderStrategy", loaders.asMap(strategy));
        recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "DATASCOPE",
                submitted.getId() == null ? null : String.valueOf(submitted.getId()), submitted.getStatus(),
                request, result, strategy);
        jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?", ts(Instant.now()), plan.get("id"));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_LAUNCH",
                "plan=" + plan.get("id") + " engine=DATASCOPE slice=" + slice.sliceKey() + " run=" + submitted.getId());
        return result;
    }

    private Map<String, Object> launchSyntheticLookalikePlan(BusinessEntityService.BusinessEntityDetail detail,
                                                             Map<String, Object> plan,
                                                             LaunchRequest request) {
        Long profileId = firstNonNull(request == null ? null : request.lookalikeProfileId(), num(plan.get("lookalikeProfileId")));
        if (profileId == null) throw ApiException.bad("Choose a look-alike profile before launching synthetic generation.");
        Map<String, Object> profile = getLookalikeProfile(profileId);
        if (!Objects.equals(num(profile.get("entityId")), detail.entity().getId())) {
            throw ApiException.bad("Look-alike profile does not belong to this Business Entity.");
        }
        Long targetId = request == null ? null : request.targetDataSourceId();
        if (targetId == null) throw ApiException.bad("Choose a target data source before launching synthetic generation.");
        references.dataSource(targetId);
        DataSourceEntity target = dataSources.findById(targetId)
                .orElseThrow(() -> ApiException.notFound("Target data source " + targetId + " not found"));
        NativeLoadStrategy strategy = loaders.strategyFor(target);
        Long seed = request == null || request.seed() == null ? stableSeed(detail.entity().getName(), profileId) : request.seed();
        Long rowCount = request == null || request.rowCount() == null
                ? Math.max(1L, Optional.ofNullable(num(profile.get("rowGoal"))).orElse(1000L))
                : Math.max(1L, request.rowCount());

        SyntheticGenService.GenPlan genPlan = new SyntheticGenService.GenPlan(
                safe(detail.entity().getName()) + "-plan-" + plan.get("id"),
                syntheticTables(profile, rowCount),
                seed,
                "DB",
                targetId,
                request == null ? null : request.targetSchema(),
                true,
                false,
                null,
                upperDefault(request == null ? null : request.loadAction(), "REPLACE"),
                upperDefault(request == null ? null : request.targetPrep(), "DELETE"),
                List.of(),
                5000,
                0,
                false,
                1000,
                strategy.nativeAvailable() || "POSTGRES_COPY".equals(strategy.strategy()),
                upperDefault(request == null ? null : request.executionMode(), "SINGLE"),
                null,
                null,
                null);

        Map<String, Object> started = synthetic.startGenerate(genPlan);
        String runId = String.valueOf(started.getOrDefault("id", started.getOrDefault("runId", "")));
        Map<String, Object> result = new LinkedHashMap<>(started);
        result.put("engine", "SYNTHETIC");
        result.put("runId", runId);
        result.put("loaderStrategy", loaders.asMap(strategy));
        recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "SYNTHETIC",
                runId.isBlank() ? null : runId, String.valueOf(started.getOrDefault("status", "PENDING")),
                request, result, strategy);
        jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?", ts(Instant.now()), plan.get("id"));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_LAUNCH",
                "plan=" + plan.get("id") + " engine=SYNTHETIC run=" + runId);
        return result;
    }

    private List<Map<String, Object>> loaderStrategies(BusinessEntityService.BusinessEntityDetail detail) {
        Map<Long, DataSourceEntity> byId = dataSources.findAllById(detail.members().stream()
                .map(BusinessEntityMemberEntity::getDataSourceId).filter(Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(DataSourceEntity::getId, d -> d));
        List<Map<String, Object>> out = new ArrayList<>();
        for (BusinessEntityMemberEntity m : detail.members()) {
            DataSourceEntity ds = byId.get(m.getDataSourceId());
            String kind = ds == null ? "GENERIC" : String.valueOf(ds.getKind()).toUpperCase(Locale.ROOT);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("memberId", m.getId());
            row.put("role", m.getLogicalRole());
            row.put("table", m.getTableName());
            row.put("dataSourceId", m.getDataSourceId());
            NativeLoadStrategy strategy = loaders.strategyFor(ds);
            row.put("engine", kind);
            row.put("strategy", strategy.strategy());
            row.put("nativeAvailable", strategy.nativeAvailable());
            row.put("executor", strategy.executor());
            row.put("enterpriseReady", strategy.nativeAvailable() || !kind.equals("GENERIC"));
            row.put("fallback", strategy.fallback());
            row.put("launchMode", strategy.launchMode());
            row.put("configureHint", strategy.configureHint());
            row.put("notes", strategy.notes());
            out.add(row);
        }
        return out;
    }

    private List<DataScopeFanOutSlice> dataScopeFanOutPlan(BusinessEntityService.BusinessEntityDetail detail,
                                                           LaunchRequest request,
                                                           boolean requireTarget) {
        Map<Long, List<BusinessEntityMemberEntity>> byDataset = new LinkedHashMap<>();
        Long primaryDatasetId = detail.entity().getPrimaryDatasetId();
        for (BusinessEntityMemberEntity member : detail.members()) {
            if (!member.isIncludeInSubset()) continue;
            Long datasetId = firstNonNull(member.getDatasetId(), primaryDatasetId);
            if (datasetId == null) continue;
            byDataset.computeIfAbsent(datasetId, k -> new ArrayList<>()).add(member);
        }
        if (byDataset.isEmpty() && primaryDatasetId != null) {
            byDataset.put(primaryDatasetId, List.of());
        }
        if (byDataset.isEmpty()) {
            throw ApiException.bad("This Business Entity needs at least one DataScope blueprint before a subset/mask launch.");
        }

        List<ApplicationTargetRequest> requestedTargets = request == null || request.applicationTargets() == null
                ? List.of() : request.applicationTargets();
        if (byDataset.size() > 1 && requestedTargets.isEmpty()
                && request != null && request.targetDataSourceId() != null) {
            throw ApiException.bad("A multi-application entity requires one target route per application. "
                    + "A single global target cannot be applied ambiguously across every source.");
        }
        List<DataScopeFanOutSlice> slices = new ArrayList<>();
        for (Map.Entry<Long, List<BusinessEntityMemberEntity>> entry : byDataset.entrySet()) {
            Long datasetId = entry.getKey();
            DataSetDefinitionEntity def = datasets.findById(datasetId)
                    .orElseThrow(() -> ApiException.notFound("DataScope blueprint " + datasetId + " not found"));
            entities.requireAuthorizedDataset(datasetId);
            if (def.getDataSourceId() == null || "MAINFRAME".equalsIgnoreCase(def.getScopeKind())) {
                continue;
            }
            String label = sliceLabel(def, entry.getValue());
            ApplicationTargetRequest route = findApplicationTarget(requestedTargets, datasetId, label);
            Long legacyTargetId = byDataset.size() == 1 && request != null ? request.targetDataSourceId() : null;
            Long targetId = firstNonNull(route == null ? null : route.targetDataSourceId(),
                    firstNonNull(legacyTargetId, def.getTargetDataSourceId()));
            boolean required = route == null || !Boolean.FALSE.equals(route.required());
            if (targetId == null) {
                if (!requireTarget) {
                    NativeLoadStrategy strategy = loaders.strategyFor(null);
                    slices.add(new DataScopeFanOutSlice(
                            "dataset-" + datasetId + "-target-unresolved",
                            label,
                            def,
                            null,
                            null,
                            route == null ? def.getTargetSchemaName() : blankToDefault(route.targetSchema(), def.getTargetSchemaName()),
                            firstNonNull(route == null ? null : route.policyId(), def.getPolicyId()),
                            upperDefault(route == null ? null : route.loadAction(), "REPLACE"),
                            upperDefault(route == null ? null : route.targetPrep(), "DELETE"),
                            route == null ? null : route.batchSize(),
                            required,
                            strategy,
                            List.copyOf(entry.getValue())));
                    continue;
                }
                if (!required) continue;
                throw ApiException.bad("Choose a target data source, or configure target DB on DataScope blueprint '" + def.getName() + "'.");
            }
            DataSourceEntity target = dataSources.findById(targetId)
                    .orElseThrow(() -> ApiException.notFound("Target data source " + targetId + " not found"));
            references.dataSource(targetId);
            String targetRole = safe(target.getRole()).toUpperCase(Locale.ROOT);
            if (!Set.of("TARGET", "BOTH").contains(targetRole)) {
                throw ApiException.bad("Data source '" + target.getName() + "' is not target-capable. Change its role to TARGET or BOTH.");
            }
            NativeLoadStrategy strategy = loaders.strategyFor(target);
            slices.add(new DataScopeFanOutSlice(
                    "dataset-" + datasetId + "-target-" + targetId,
                    label,
                    def,
                    targetId,
                    target,
                    route == null ? blankToDefault(request == null ? null : request.targetSchema(), def.getTargetSchemaName())
                            : blankToDefault(route.targetSchema(), def.getTargetSchemaName()),
                    firstNonNull(route == null ? null : route.policyId(),
                            firstNonNull(request == null ? null : request.policyId(), def.getPolicyId())),
                    upperDefault(route == null ? (request == null ? null : request.loadAction()) : route.loadAction(), "REPLACE"),
                    upperDefault(route == null ? (request == null ? null : request.targetPrep()) : route.targetPrep(), "DELETE"),
                    route == null ? null : route.batchSize(),
                    required,
                    strategy,
                    List.copyOf(entry.getValue())));
        }
        return slices;
    }

    private List<Map<String, Object>> applicationSlicePlans(BusinessEntityService.BusinessEntityDetail detail,
                                                             List<ApplicationTargetRequest> applicationTargets) {
        List<Map<String, Object>> out = new ArrayList<>();
        LaunchRequest planRequest = new LaunchRequest(null, null, null, null, null, null,
                null, null, null, null, null, null, applicationTargets);
        out.addAll(dataScopeFanOutPlan(detail, planRequest, false).stream().map(this::slicePlan).toList());
        for (Long datasetId : attachedDatasetIds(detail)) {
            List<DataScopeMainframeAssetEntity> rows = mainframeAssets.enabled(datasetId);
            if (rows == null) continue;
            for (DataScopeMainframeAssetEntity asset : rows) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("sliceKey", "dataset-" + datasetId + "-mainframe-asset-" + asset.getId());
                row.put("engine", "MAINFRAME");
                row.put("datasetId", datasetId);
                row.put("assetId", asset.getId());
                row.put("label", asset.getLogicalRole());
                row.put("sourceConnectionId", asset.getSourceConnectionId());
                row.put("targetConnectionId", asset.getTargetConnectionId());
                row.put("sourceNamePattern", asset.getSourceNamePattern());
                row.put("copybookId", asset.getCopybookId());
                row.put("recfm", asset.getRecfm());
                row.put("lrecl", asset.getLrecl());
                row.put("selectionMode", asset.getSelectionMode());
                row.put("keyFieldPaths", asset.getKeyFieldPaths());
                row.put("entityKeyFieldPath", asset.getEntityKeyFieldPath());
                out.add(row);
            }
        }
        return out;
    }

    private ApplicationTargetRequest findApplicationTarget(List<ApplicationTargetRequest> routes,
                                                             Long datasetId,
                                                             String label) {
        if (routes == null || routes.isEmpty()) return null;
        List<ApplicationTargetRequest> matches = routes.stream()
                .filter(Objects::nonNull)
                .filter(route -> Objects.equals(route.datasetId(), datasetId)
                        || (route.datasetId() == null && blank(route.systemName()) != null
                        && safe(label).equalsIgnoreCase(route.systemName().trim())))
                .toList();
        if (matches.size() > 1) {
            throw ApiException.bad("More than one target route was supplied for application slice '" + label + "'.");
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    private Set<Long> attachedDatasetIds(BusinessEntityService.BusinessEntityDetail detail) {
        Set<Long> ids = new LinkedHashSet<>();
        Long primary = detail.entity().getPrimaryDatasetId();
        for (BusinessEntityMemberEntity member : detail.members()) {
            Long datasetId = firstNonNull(member.getDatasetId(), primary);
            if (datasetId != null) ids.add(datasetId);
        }
        if (primary != null) ids.add(primary);
        return ids;
    }

    private String aggregateHybridStatus(List<Map<String, Object>> runs) {
        boolean approval = false;
        for (Map<String, Object> run : runs) {
            String status = safe(String.valueOf(run.get("status"))).toUpperCase(Locale.ROOT);
            if (Set.of("FAILED", "CANCELED", "REJECTED").contains(status)) return "FAILED";
            if (status.contains("APPROVAL")) approval = true;
        }
        return approval ? "AWAITING_APPROVAL" : "SUBMITTED";
    }

    private void authorizeDataScopeSlices(List<DataScopeFanOutSlice> slices, LaunchRequest request) {
        for (DataScopeFanOutSlice slice : slices) {
            DataSetDefinitionEntity dataset = slice.dataset();
            references.dataSource(dataset.getDataSourceId());
            references.dataSource(slice.targetDataSourceId());
            references.policy(slice.policyId());
        }
    }

    private static boolean isAuthorizationFailure(RuntimeException failure) {
        return failure instanceof ApiException api
                && (api.getStatus().value() == 401 || api.getStatus().value() == 403);
    }

    private Map<String, Object> slicePlan(DataScopeFanOutSlice slice) {
        Map<String, Object> row = new LinkedHashMap<>();
        DataSetDefinitionEntity def = slice.dataset();
        row.put("sliceKey", slice.sliceKey());
        row.put("label", slice.label());
        row.put("datasetId", def.getId());
        row.put("datasetName", def.getName());
        row.put("sourceDataSourceId", def.getDataSourceId());
        DataSourceEntity source = def.getDataSourceId() == null ? null : dataSources.findById(def.getDataSourceId()).orElse(null);
        row.put("sourceDataSourceName", source == null ? null : source.getName());
        row.put("sourceEngine", source == null ? null : source.getKind());
        row.put("sourceSchema", def.getSchemaName());
        row.put("targetDataSourceId", slice.targetDataSourceId());
        row.put("targetDataSourceName", slice.target() == null ? null : slice.target().getName());
        row.put("targetEngine", slice.target() == null ? null : slice.target().getKind());
        row.put("targetSchema", slice.targetSchema());
        row.put("route", source == null || slice.target() == null ? "Target not selected"
                : safe(source.getKind()).toUpperCase(Locale.ROOT) + " -> "
                + safe(slice.target().getKind()).toUpperCase(Locale.ROOT));
        row.put("policyId", slice.policyId());
        row.put("loadAction", slice.loadAction());
        row.put("targetPrep", slice.targetPrep());
        row.put("batchSize", slice.batchSize());
        row.put("required", slice.required());
        row.put("driverTable", def.getDriverTable());
        row.put("memberCount", slice.members().size());
        row.put("members", slice.members().stream().map(m -> {
            Map<String, Object> member = new LinkedHashMap<>();
            member.put("memberId", m.getId());
            member.put("role", safe(m.getLogicalRole()));
            member.put("table", safe(m.getTableName()));
            member.put("system", safe(m.getSystemName()));
            return member;
        }).toList());
        row.put("loaderStrategy", loaders.asMap(slice.strategy()));
        return row;
    }

    private Map<String, Object> fanOutLoaderEvidence(List<DataScopeFanOutSlice> slices,
                                                     List<Map<String, Object>> childRuns) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("fanOut", true);
        evidence.put("sliceCount", slices.size());
        evidence.put("slices", slices.stream().map(this::slicePlan).toList());
        evidence.put("childRuns", childRuns.stream().map(r -> {
            Map<String, Object> child = new LinkedHashMap<>();
            child.put("runId", r.get("runId"));
            child.put("status", r.get("status"));
            child.put("sliceNo", r.get("sliceNo"));
            child.put("slice", r.get("slice"));
            return child;
        }).toList());
        return evidence;
    }

    private String aggregateFanOutStatus(List<Map<String, Object>> childRuns) {
        if (childRuns.isEmpty()) return "FAILED";
        boolean approval = false;
        for (Map<String, Object> child : childRuns) {
            String status = safe(String.valueOf(child.get("status"))).toUpperCase(Locale.ROOT);
            String approvalStatus = safe(String.valueOf(child.get("approvalStatus"))).toUpperCase(Locale.ROOT);
            if (Set.of("FAILED", "CANCELED", "REJECTED").contains(status) || "REJECTED".equals(approvalStatus)) return "FAILED";
            if (status.contains("APPROVAL") || approvalStatus.contains("APPROVAL") || "PENDING_APPROVAL".equals(approvalStatus)) {
                approval = true;
            }
        }
        return approval ? "AWAITING_APPROVAL" : "SUBMITTED";
    }

    private String sliceLabel(DataSetDefinitionEntity def, List<BusinessEntityMemberEntity> members) {
        String system = members == null ? null : members.stream()
                .map(BusinessEntityMemberEntity::getSystemName)
                .filter(s -> s != null && !s.isBlank())
                .findFirst().orElse(null);
        String base = blank(system);
        if (base == null) base = blank(def.getName());
        if (base == null) base = "DataScope " + def.getId();
        return base;
    }

    private static boolean isDataScopeOperation(String operation) {
        String op = safe(operation).toUpperCase(Locale.ROOT);
        return "SUBSET_MASK".equals(op) || "ISSUE_RECREATE".equals(op);
    }

    private void recordExecutionRun(Long entityId, Long planId, String engine, String engineRunId, String engineStatus,
                                    LaunchRequest request, Map<String, Object> result, NativeLoadStrategy strategy) {
        recordExecutionRun(entityId, planId, engine, engineRunId, engineStatus, request, result, loaders.asMap(strategy));
    }

    private void recordExecutionRun(Long entityId, Long planId, String engine, String engineRunId, String engineStatus,
                                    LaunchRequest request, Map<String, Object> result, Map<String, Object> loaderEvidence) {
        long id = insert("""
                INSERT INTO be_execution_plan_runs(entity_id, execution_plan_id, engine, engine_run_id,
                    engine_status, status, launch_request_json, launch_result_json, loader_strategy_json,
                    created_by, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                entityId, planId, engine, blank(engineRunId), blank(engineStatus), runStatus(engineStatus),
                writeJson(request == null ? Map.of() : request), writeJson(result), writeJson(loaderEvidence == null ? Map.of() : loaderEvidence),
                currentUsername(), ts(Instant.now()));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_RUN_RECORDED", "runRecord=" + id + " plan=" + planId);
    }

    private List<SyntheticGenService.GenTable> syntheticTables(Map<String, Object> profile, long rowCount) {
        JsonNode root = readJson(profile.get("generatorPlanJson"), "look-alike generator plan");
        JsonNode tables = root.path("tables");
        if (!tables.isArray() || tables.isEmpty()) throw ApiException.bad("Look-alike profile has no runnable table plan.");
        List<SyntheticGenService.GenTable> out = new ArrayList<>();
        for (JsonNode table : tables) {
            String tableName = required(text(table, "table", null), "Synthetic table name");
            Set<String> keys = new LinkedHashSet<>(split(text(table, "keyColumns", "")));
            List<SyntheticGenService.GenColumn> cols = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            JsonNode suggestions = table.path("suggestedColumns");
            if (suggestions.isArray()) {
                for (JsonNode col : suggestions) {
                    String name = blank(text(col, "column", null));
                    if (name == null || !seen.add(name.toLowerCase(Locale.ROOT))) continue;
                    String generator = upperDefault(text(col, "generator", null), "LITERAL");
                    cols.add(syntheticColumn(name, generator, keys.contains(name)));
                }
            }
            for (String key : keys) {
                if (key != null && !key.isBlank() && seen.add(key.toLowerCase(Locale.ROOT))) {
                    cols.add(syntheticColumn(key, "SEQUENCE", true));
                }
            }
            if (cols.isEmpty()) cols.add(syntheticColumn("id", "SEQUENCE", true));
            out.add(new SyntheticGenService.GenTable(tableName, rowCount, cols));
        }
        return out;
    }

    private SyntheticGenService.GenColumn syntheticColumn(String name, String generator, boolean primaryKey) {
        String g = upperDefault(generator, "LITERAL");
        String p1 = null, p2 = null, sqlType = "VARCHAR";
        switch (g) {
            case "SEQUENCE" -> sqlType = "BIGINT";
            case "DECIMAL_RANGE", "CURRENCY_USD", "PERCENT", "NORMAL_DECIMAL", "RISK_SCORE" -> {
                sqlType = "DECIMAL(12,2)";
                p1 = "0";
                p2 = "999.99";
            }
            case "DATE_RECENT", "DATE_FUTURE", "DATE_BETWEEN", "DOB_ADULT" -> {
                sqlType = "DATE";
                if ("DATE_RECENT".equals(g) || "DATE_FUTURE".equals(g)) p1 = "365";
            }
            case "TIMESTAMP_RECENT" -> {
                sqlType = "TIMESTAMP";
                p1 = "1440";
            }
            case "AGE", "NORMAL_INT", "INT_RANGE" -> {
                sqlType = "INTEGER";
                p1 = "18";
                p2 = "79";
            }
            case "STATUS" -> p1 = "ACTIVE|INACTIVE|PENDING";
            case "EMAIL", "FIRST_NAME", "LAST_NAME", "FULL_NAME", "USERNAME" -> {
                p1 = "US";
                p2 = "ANY";
            }
            case "PHONE_US" -> sqlType = "VARCHAR(32)";
            case "LITERAL" -> p1 = "";
            default -> {
                if (name.toLowerCase(Locale.ROOT).endsWith("_id")) {
                    g = "SEQUENCE";
                    sqlType = "BIGINT";
                    primaryKey = primaryKey || name.equalsIgnoreCase("id");
                }
            }
        }
        return new SyntheticGenService.GenColumn(name, g, p1, p2, primaryKey, null, null, sqlType, null, null);
    }

    private String runStatus(String engineStatus) {
        String status = safe(engineStatus).toUpperCase(Locale.ROOT);
        if (status.isBlank()) return "SUBMITTED";
        if (Set.of("FAILED", "CANCELED", "COMPLETED", "AWAITING_APPROVAL").contains(status)) return status;
        return "SUBMITTED";
    }

    private Map<String, Object> lookalikePlan(BusinessEntityService.BusinessEntityDetail detail, long rowGoal, String objective) {
        return Map.of(
                "objective", safe(objective),
                "rowGoal", rowGoal,
                "seedPolicy", "deterministic per entity + run seed",
                "tables", detail.members().stream().map(m -> Map.of(
                        "role", m.getLogicalRole(),
                        "table", m.getTableName(),
                        "keyColumns", safe(m.getKeyColumns()),
                        "suggestedColumns", suggestedColumns(m),
                        "relationship", safe(m.getJoinToRole()))).toList());
    }

    private List<Map<String, String>> suggestedColumns(BusinessEntityMemberEntity m) {
        String hay = (m.getLogicalRole() + " " + m.getTableName()).toLowerCase(Locale.ROOT);
        List<Map<String, String>> cols = new ArrayList<>();
        for (String key : split(m.getKeyColumns())) cols.add(Map.of("column", key, "generator", "SEQUENCE"));
        if (hay.contains("customer") || hay.contains("party")) {
            cols.add(Map.of("column", "first_name", "generator", "FIRST_NAME"));
            cols.add(Map.of("column", "last_name", "generator", "LAST_NAME"));
            cols.add(Map.of("column", "email", "generator", "EMAIL"));
            cols.add(Map.of("column", "phone", "generator", "PHONE_US"));
        } else if (hay.contains("account")) {
            cols.add(Map.of("column", "account_status", "generator", "STATUS"));
            cols.add(Map.of("column", "balance", "generator", "DECIMAL_RANGE"));
        } else if (hay.contains("transaction") || hay.contains("payment")) {
            cols.add(Map.of("column", "amount", "generator", "DECIMAL_RANGE"));
            cols.add(Map.of("column", "txn_date", "generator", "DATE_RECENT"));
        } else {
            cols.add(Map.of("column", "status", "generator", "STATUS"));
        }
        return cols;
    }

    private Map<String, Object> entitySummary(BusinessEntityService.BusinessEntityDetail detail) {
        return Map.of("id", detail.entity().getId(), "name", detail.entity().getName(),
                "domain", safe(detail.entity().getDomain()), "rootTable", safe(detail.entity().getRootTable()),
                "members", detail.members().size());
    }

    private Map<String, Object> memberPlan(BusinessEntityMemberEntity m) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("memberId", m.getId());
        row.put("role", safe(m.getLogicalRole()));
        row.put("systemName", safe(m.getSystemName()));
        row.put("table", safe(m.getTableName()));
        row.put("tableAlias", safe(m.getTableAlias()));
        row.put("dataSourceId", m.getDataSourceId());
        row.put("schema", safe(m.getSchemaName()));
        row.put("datasetId", m.getDatasetId());
        row.put("keyColumns", safe(m.getKeyColumns()));
        row.put("joinToRole", safe(m.getJoinToRole()));
        row.put("includeInSubset", m.isIncludeInSubset());
        row.put("includeInSynthetic", m.isIncludeInSynthetic());
        return row;
    }

    private Long latestApprovedRequest(Long entityId, String operation) {
        List<Map<String, Object>> rows = rows("""
                SELECT id AS "id" FROM be_governance_requests
                 WHERE entity_id = ? AND status = 'APPROVED'
                   AND (action = ? OR action = 'RELEASE' OR action = 'RUN')
                 ORDER BY signed_at DESC, id DESC
                """, entityId, operation);
        if (rows.isEmpty()) return null;
        return ((Number) rows.get(0).get("id")).longValue();
    }

    private void upsertCatalog(Long entityId, String type, Long assetId, String qualifiedName, String displayName,
                               String owner, String domain, String tags, String certification,
                               Object lineage, Object dependencies, double quality) {
        List<Map<String, Object>> existing = rows("SELECT id FROM be_catalog_assets WHERE qualified_name = ?", qualifiedName);
        if (existing.isEmpty()) {
            insert("""
                    INSERT INTO be_catalog_assets(entity_id, asset_type, asset_id, qualified_name, display_name,
                        owner_username, domain, tags, certification_status, lineage_json, dependencies_json,
                        quality_score, status, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)
                    """, entityId, type, assetId, qualifiedName, displayName, blank(owner), blank(domain), blank(tags),
                    certification, writeJson(lineage), writeJson(dependencies), quality, ts(Instant.now()));
        } else {
            jdbc.update("""
                    UPDATE be_catalog_assets SET display_name = ?, owner_username = ?, domain = ?, tags = ?,
                        certification_status = ?, lineage_json = ?, dependencies_json = ?, quality_score = ?,
                        status = 'ACTIVE', updated_at = ? WHERE qualified_name = ?
                    """, displayName, blank(owner), blank(domain), blank(tags), certification, writeJson(lineage),
                    writeJson(dependencies), quality, ts(Instant.now()), qualifiedName);
        }
    }

    private void deleteStaleCatalogAssets(Long entityId, List<String> currentQualifiedNames) {
        if (currentQualifiedNames.isEmpty()) {
            jdbc.update("DELETE FROM be_catalog_assets WHERE entity_id = ?", entityId);
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(currentQualifiedNames.size(), "?"));
        List<Object> params = new ArrayList<>(currentQualifiedNames.size() + 1);
        params.add(entityId);
        params.addAll(currentQualifiedNames);
        jdbc.update("DELETE FROM be_catalog_assets WHERE entity_id = ? AND qualified_name NOT IN (" + placeholders + ")",
                params.toArray());
    }

    private static String pathSegment(String value) {
        return URLEncoder.encode(safe(value).toLowerCase(Locale.ROOT), StandardCharsets.UTF_8).replace("+", "%20");
    }

    private void updateDecision(Long id, String status, String signedBy, String comments, String signature) {
        String hash = sha256(id + "|" + status + "|" + signedBy + "|" + blank(comments) + "|" + blank(signature));
        jdbc.update("""
                UPDATE be_governance_requests SET status = ?, signed_by = ?, signed_at = ?, e_signature_hash = ?,
                    comments = ?, updated_at = ? WHERE id = ?
                """, status, signedBy, ts(Instant.now()), hash, blank(comments), ts(Instant.now()), id);
    }

    private Map<String, Object> getIssuePackage(Long id) {
        Map<String, Object> row = one("""
                SELECT id, entity_id AS "entityId", issue_key AS "issueKey", title, severity, status, approval_status AS "approvalStatus",
                       package_manifest_json AS "packageManifestJson", replay_instructions AS "replayInstructions"
                  FROM be_issue_packages WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private Map<String, Object> getLookalikeProfile(Long id) {
        Map<String, Object> row = one("""
                SELECT id, entity_id AS "entityId", name, objective, privacy_mode AS "privacyMode", row_goal AS "rowGoal",
                       generator_plan_json AS "generatorPlanJson", safety_report_json AS "safetyReportJson", status
                  FROM be_lookalike_profiles WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private Map<String, Object> getGovernanceRequest(Long id) {
        Map<String, Object> row = one("""
                SELECT id, entity_id AS "entityId", object_type AS "objectType", object_id AS "objectId",
                       action, requested_by AS "requestedBy", reviewer, status, risk_level AS "riskLevel",
                       comments, signed_by AS "signedBy", signed_at AS "signedAt", e_signature_hash AS "eSignatureHash"
                  FROM be_governance_requests WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private Map<String, Object> getOperationalPackageRaw(Long id) {
        Map<String, Object> row = one("""
                SELECT id, entity_id AS "entityId", execution_plan_id AS "executionPlanId", package_type AS "packageType",
                       name, status, manifest_json AS "manifestJson", shell_script AS "shellScript",
                       health_check_json AS "healthCheckJson", promotion_json AS "promotionJson",
                       created_by AS "createdBy", updated_at AS "updatedAt"
                  FROM be_operational_packages WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private Map<String, Object> getPackageVersion(Long id) {
        Map<String, Object> row = one("""
                SELECT id, package_id AS "packageId", entity_id AS "entityId", version_number AS "versionNumber",
                       status, artifact_hash AS "artifactHash", manifest_json AS "manifestJson",
                       shell_script AS "shellScript", health_check_json AS "healthCheckJson",
                       promotion_json AS "promotionJson", immutable_manifest_json AS "immutableManifestJson",
                       retention_policy AS "retentionPolicy", retention_until AS "retentionUntil",
                       created_by AS "createdBy", created_at AS "createdAt"
                  FROM be_operational_package_versions WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private Map<String, Object> getPackagePromotion(Long id) {
        Map<String, Object> row = one("""
                SELECT id, package_id AS "packageId", entity_id AS "entityId", version_id AS "versionId",
                       from_environment AS "fromEnvironment", to_environment AS "toEnvironment", status,
                       approved_request_id AS "approvedRequestId", evidence_json AS "evidenceJson",
                       requested_by AS "requestedBy", approved_by AS "approvedBy", promoted_at AS "promotedAt",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_operational_package_promotions WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private Long latestPackageVersionId(Long packageId) {
        List<Map<String, Object>> rows = rows("""
                SELECT id FROM be_operational_package_versions
                 WHERE package_id = ? ORDER BY version_number DESC LIMIT 1
                """, packageId);
        return rows.isEmpty() ? null : num(rows.get(0).get("id"));
    }

    private Map<String, Object> getExecutionPlan(Long id) {
        Map<String, Object> row = one("""
                SELECT id, entity_id AS "entityId", name, operation_type AS "operationType", mode, status,
                       issue_package_id AS "issuePackageId", lookalike_profile_id AS "lookalikeProfileId",
                       approved_request_id AS "approvedRequestId", plan_json AS "planJson",
                       validation_json AS "validationJson", loader_strategy_json AS "loaderStrategyJson",
                       reconciliation_json AS "reconciliationJson", certification_json AS "certificationJson",
                       reconciled_at AS "reconciledAt", certified_at AS "certifiedAt"
                  FROM be_entity_execution_plans WHERE id = ?
                """, id);
        authorizeArtifact(row);
        return row;
    }

    private LaunchRequest effectiveLaunchRequest(Map<String, Object> plan, LaunchRequest request) {
        LaunchRequest supplied = request == null
                ? new LaunchRequest(null, null, null, null, null, null, null, null, null, null, null, null, List.of())
                : request;
        if (supplied.applicationTargets() != null && !supplied.applicationTargets().isEmpty()) return supplied;

        JsonNode slices = readJson(plan.get("planJson"), "execution plan").path("applicationSlices");
        List<ApplicationTargetRequest> frozenRoutes = new ArrayList<>();
        if (slices.isArray()) {
            for (JsonNode slice : slices) {
                Long datasetId = slice.path("datasetId").canConvertToLong() ? slice.path("datasetId").longValue() : null;
                Long targetId = slice.path("targetDataSourceId").canConvertToLong() ? slice.path("targetDataSourceId").longValue() : null;
                String label = text(slice, "label", null);
                if (datasetId == null || label == null) continue;
                frozenRoutes.add(new ApplicationTargetRequest(
                        datasetId,
                        label,
                        targetId,
                        text(slice, "targetSchema", null),
                        slice.path("policyId").canConvertToLong() ? slice.path("policyId").longValue() : null,
                        text(slice, "loadAction", "INSERT"),
                        text(slice, "targetPrep", "NONE"),
                        slice.path("batchSize").canConvertToInt() ? slice.path("batchSize").intValue() : null,
                        !slice.has("required") || slice.path("required").asBoolean(true)));
            }
        }
        return new LaunchRequest(
                supplied.targetDataSourceId(), supplied.targetSchema(), supplied.policyId(), supplied.maskingSeed(),
                supplied.loadAction(), supplied.targetPrep(), supplied.maxRows(), supplied.rowCount(), supplied.seed(),
                supplied.executionMode(), supplied.lookalikeProfileId(), supplied.filter(), frozenRoutes);
    }

    private void applyGovernanceDecisionToObject(Map<String, Object> request, Long requestId, String decision) {
        if (!"EXECUTION_PLAN".equalsIgnoreCase(String.valueOf(request.get("objectType")))) return;
        Long planId = num(request.get("objectId"));
        if (planId == null) return;
        String planStatus = "APPROVED".equalsIgnoreCase(decision) ? "APPROVED" : "REJECTED";
        jdbc.update("UPDATE be_entity_execution_plans SET status = ?, approved_request_id = ?, updated_at = ? WHERE id = ?",
                planStatus, "APPROVED".equals(planStatus) ? requestId : null, ts(Instant.now()), planId);
    }

    private String aggregateApplicationStatus(List<Map<String, Object>> applications,
                                              List<Map<String, Object>> evidence) {
        if (applications == null || applications.isEmpty()) {
            if (evidence == null || evidence.isEmpty()) return "NOT_STARTED";
            boolean failed = evidence.stream().anyMatch(row -> "FAILED".equalsIgnoreCase(String.valueOf(row.get("status"))));
            if (failed) return "FAILED";
            boolean completed = evidence.stream().allMatch(row -> "COMPLETED".equalsIgnoreCase(String.valueOf(row.get("status"))));
            return completed ? "COMPLETED" : "RUNNING";
        }
        Set<String> states = applications.stream()
                .map(row -> upperDefault(String.valueOf(row.get("status")), "PENDING"))
                .collect(Collectors.toSet());
        if (states.stream().anyMatch(Set.of("FAILED", "ERROR")::contains)) return "FAILED";
        if (states.contains("CANCELLED")) return "CANCELLED";
        if (states.stream().allMatch(Set.of("COMPLETED", "SUCCESS", "SUCCEEDED")::contains)) return "COMPLETED";
        if (states.stream().anyMatch(Set.of("RUNNING", "STARTED", "QUEUED", "PENDING")::contains)) return "RUNNING";
        return states.iterator().next();
    }

    private Map<String, Object> readJsonObject(Object value) {
        JsonNode node = readJson(value, "execution evidence");
        if (!node.isObject()) return Map.of();
        return json.convertValue(node, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
    }

    private static Long parseLong(Object value) {
        return num(value);
    }

    private static boolean currentIsAdmin() {
        return AccessContext.current().map(p -> p.isAdmin()).orElse(false);
    }

    private Map<String, Object> getIssuePackageOrNull(Long id) {
        return id == null ? null : getIssuePackage(id);
    }

    private Map<String, Object> getLookalikeProfileOrNull(Long id) {
        return id == null ? null : getLookalikeProfile(id);
    }

    private void authorizeArtifact(Map<String, Object> artifact) {
        if (artifact != null) entities.getDetail(num(artifact.get("entityId")));
    }

    private void assertArtifactEntity(Map<String, Object> artifact, Long entityId, String label) {
        if (artifact != null && !Objects.equals(num(artifact.get("entityId")), entityId)) {
            throw ApiException.bad(label + " does not belong to this Business Entity.");
        }
    }

    private void assertChildReference(String table, Long id, Long entityId, String label) {
        if (id == null) return;
        if (!Set.of("business_entity_snapshots", "business_entity_reservations").contains(table)) {
            throw ApiException.bad("Unsupported Business Entity child reference");
        }
        Map<String, Object> row = one("SELECT entity_id AS \"entityId\" FROM " + table + " WHERE id = ?", id);
        Long ownerEntityId = num(row.get("entityId"));
        entities.getDetail(ownerEntityId);
        if (!Objects.equals(ownerEntityId, entityId)) {
            throw ApiException.bad("Referenced " + label + " does not belong to this Business Entity.");
        }
    }

    private void assertGovernedObjectBelongsToEntity(String type, Long objectId, Long entityId) {
        String normalized = upperDefault(type, "BUSINESS_ENTITY");
        switch (normalized) {
            case "BUSINESS_ENTITY" -> {
                entities.getDetail(objectId);
                if (!Objects.equals(objectId, entityId)) throw ApiException.bad("Governance object belongs to another Business Entity.");
            }
            case "ISSUE_PACKAGE" -> assertArtifactEntity(getIssuePackage(objectId), entityId, "Issue package");
            case "LOOKALIKE_PROFILE" -> assertArtifactEntity(getLookalikeProfile(objectId), entityId, "Look-alike profile");
            case "EXECUTION_PLAN" -> assertArtifactEntity(getExecutionPlan(objectId), entityId, "Execution plan");
            case "OPERATIONAL_PACKAGE" -> assertArtifactEntity(getOperationalPackageRaw(objectId), entityId, "Operational package");
            case "PACKAGE_VERSION" -> assertArtifactEntity(getPackageVersion(objectId), entityId, "Package version");
            case "SNAPSHOT" -> assertChildReference("business_entity_snapshots", objectId, entityId, "snapshot");
            case "RESERVATION" -> assertChildReference("business_entity_reservations", objectId, entityId, "reservation");
            case "CAPSULE" -> capsules.planAttachmentEvidence(entityId, objectId);
            case "FLOW" -> {
                Map<String, Object> row = one("SELECT entity_id AS \"entityId\" FROM be_orchestration_flows WHERE id = ?", objectId);
                Long ownerEntityId = num(row.get("entityId"));
                entities.getDetail(ownerEntityId);
                if (!Objects.equals(ownerEntityId, entityId)) throw ApiException.bad("Flow does not belong to this Business Entity.");
            }
            default -> throw ApiException.bad("Unsupported Business Entity governance object type: " + normalized);
        }
    }

    private String runnerScript(Long packageId, Long entityId, Long planId, String name) {
        return """
                # ForgeTDM enterprise runner: %s
                param(
                  [string]$BaseUrl = $env:FORGETDM_BASE_URL,
                  [string]$Token = $env:FORGETDM_TOKEN,
                  [string]$TargetDataSourceId = $env:FORGETDM_TARGET_DATASOURCE_ID,
                  [string]$TargetSchema = $env:FORGETDM_TARGET_SCHEMA,
                  [string]$Seed = $env:FORGETDM_RUN_SEED
                )
                if (-not $BaseUrl) { throw "FORGETDM_BASE_URL is required" }
                if (-not $Token) { throw "FORGETDM_TOKEN is required" }
                $headers = @{ Authorization = "Bearer $Token"; "Content-Type" = "application/json" }
                Write-Host "Checking ForgeTDM API..."
                Invoke-RestMethod -Method GET -Uri "$BaseUrl/api/auth/me" -Headers $headers | Out-Null
                Write-Host "Loading operational package %d for Business Entity %d..."
                $package = Invoke-RestMethod -Method GET -Uri "$BaseUrl/api/business-entities/operational-packages/%d" -Headers $headers
                Write-Host "Execution plan: %d"
                Write-Host "Package status: $($package.status)"
                $payload = @{
                  targetDataSourceId = if ($TargetDataSourceId) { [long]$TargetDataSourceId } else { $null }
                  targetSchema = if ($TargetSchema) { $TargetSchema } else { $null }
                  seed = if ($Seed) { [long]$Seed } else { $null }
                  maskingSeed = if ($Seed) { $Seed } else { $null }
                  loadAction = "REPLACE"
                  targetPrep = "DELETE"
                } | ConvertTo-Json -Depth 8
                $run = Invoke-RestMethod -Method POST -Uri "$BaseUrl/api/business-entities/execution-plans/%d/launch" -Headers $headers -Body $payload
                Write-Host "Submitted $($run.engine) run: $($run.runId) status=$($run.status)"
                """.formatted(name.replace("%", "%%"), packageId, entityId, packageId, planId, planId);
    }

    private long insert(String sql, Object... args) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, key);
        Number n = key.getKeyList().isEmpty() ? null : (Number) key.getKeyList().get(0).get("id");
        if (n == null) n = key.getKey();
        if (n == null) throw ApiException.bad("Insert did not return an id");
        return n.longValue();
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = rows(sql, args);
        if (rows.isEmpty()) throw ApiException.notFound("Enterprise object not found");
        return rows.get(0);
    }

    private String writeJson(Object v) {
        try { return json.writeValueAsString(v); }
        catch (Exception e) { throw ApiException.bad("Could not write enterprise manifest: " + e.getMessage()); }
    }

    private String governanceDecisionMetadata(Map<String, Object> request, String decisionStatus, DecisionRequest decision) {
        return auditMetadata(
                "entityId", request.get("entityId"),
                "objectType", request.get("objectType"),
                "objectId", request.get("objectId"),
                "governanceAction", request.get("action"),
                "decision", decisionStatus,
                "priorStatus", request.get("status"),
                "requestedBy", request.get("requestedBy"),
                "riskLevel", request.get("riskLevel"),
                "commentsPresent", blank(decision == null ? null : decision.comments()) != null,
                "eSignaturePresent", blank(decision == null ? null : decision.eSignature()) != null);
    }

    private String auditMetadata(Object... entries) {
        if (entries == null || entries.length % 2 != 0) {
            throw ApiException.bad("Audit metadata requires key/value pairs");
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            Object value = entries[i + 1];
            if (value != null) metadata.put(String.valueOf(entries[i]), value);
        }
        return writeJson(metadata);
    }

    private JsonNode readJson(Object v, String label) {
        try {
            if (v == null) return json.createObjectNode();
            return json.readTree(String.valueOf(v));
        } catch (Exception e) {
            throw ApiException.bad("Could not read " + label + ": " + e.getMessage());
        }
    }

    private static Timestamp ts(Instant i) { return i == null ? null : Timestamp.from(i); }
    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        if (values == null) return null;
        for (T v : values) if (v != null) return v;
        return null;
    }
    private static Long num(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        try {
            String s = String.valueOf(v).trim();
            return s.isEmpty() ? null : Long.parseLong(s);
        } catch (Exception e) { return null; }
    }
    private static long stableSeed(String name, Long id) {
        long value = Objects.hash(safe(name), id, "lookalike");
        return value == Long.MIN_VALUE ? 1L : Math.abs(value);
    }
    private static String text(JsonNode n, String field, String def) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull()) return def;
        return v.asText(def);
    }
    private static String required(String v, String label) {
        String clean = blank(v);
        if (clean == null) throw ApiException.bad(label + " is required");
        return clean;
    }
    private static String upperDefault(String v, String d) {
        String clean = blank(v);
        return (clean == null ? d : clean).toUpperCase(Locale.ROOT);
    }
    private static String blankToDefault(String v, String d) {
        String clean = blank(v);
        return clean == null ? d : clean;
    }
    private static String blank(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }
    private static String safe(String v) {
        String clean = blank(v);
        return clean == null ? "" : clean;
    }
    private static List<String> split(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
    }
    private static String currentUsername() {
        return AccessContext.current().map(p -> p.username()).orElse("system");
    }
    private static String authenticatedDecisionActor(DecisionRequest decision) {
        String actor = currentUsername();
        String suppliedReviewer = blank(decision == null ? null : decision.reviewer());
        if (suppliedReviewer != null && !suppliedReviewer.equalsIgnoreCase(actor)) {
            throw ApiException.bad("Reviewer must match the authenticated user.");
        }
        return actor;
    }
    private static String sha256(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format("%02x", b));
            return out.toString();
        } catch (Exception e) { return UUID.randomUUID().toString(); }
    }
}
