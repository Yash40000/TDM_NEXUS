package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.dataset.DataSetDefinitionEntity;
import io.forgetdm.dataset.DataSetDefinitionRepository;
import io.forgetdm.dataset.SchemaDriftService;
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
import io.forgetdm.subset.SubsetService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BusinessEntityEnterpriseService {
    private io.forgetdm.environment.EnvironmentService environments;
    @org.springframework.beans.factory.annotation.Autowired
    public void setEnvironments(io.forgetdm.environment.EnvironmentService service) { environments=service; }
    private static final long ARCHITECTURE_SHARED_GENERATION_MAX_LOGICAL_ROWS = 500_000L;
    private static final Set<String> SOURCE_DEPENDENT_SYNTHETIC_GENERATORS = Set.of(
            "API", "TEMPLATE", "COPY", "LOOKUP", "CASE", "DATE_AFTER");
    private static final SecureRandom GENERATION_RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final BusinessEntityService entities;
    private final DataSourceRepository dataSources;
    private final AuditService audit;
    private final ProvisioningService provisioning;
    private final DataSetDefinitionRepository datasets;
    private final SchemaDriftService schemaDrift;
    private final SyntheticGenService synthetic;
    private final NativeLoadRegistry loaders;
    private final BusinessEntityCapsuleService capsules;
    private final ForgeProps props;
    private final GovernedReferenceGuard references;
    private final DataScopeMainframeAssetService mainframeAssets;
    private final DataScopeMainframeRunService mainframeRuns;
    private final BusinessEntityExecutionLogService executionLogs;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BusinessEntityTargetColumnMappingService targetColumnMappingService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BusinessEntityExecutionOutputService executionOutputService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CrossApplicationKeyCoordinator keyCoordinator;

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
                                        boolean confirmInPlaceSubsetDelete,
                                        NativeLoadStrategy strategy,
                                        String requestedLoaderStrategy,
                                        Map<String, String> targetTableMappings,
                                        List<PhysicalColumnMapping> targetColumnMappings,
                                        List<String> validationRules,
                                        String targetType,
                                        Map<String, Object> outputConfiguration,
                                        List<BusinessEntityMemberEntity> members) {}

    private record ArchitectureExecutionContext(boolean configured,
                                                String status,
                                                int versionNo,
                                                String planMode,
                                                Map<String, Object> root,
                                                List<Map<String, Object>> relationships,
                                                List<Map<String, Object>> fieldRules,
                                                List<Map<String, Object>> tablePlans,
                                                List<String> executionOrder) {}

    private record ExecutionMemberIdentity(Long memberId,
                                           String applicationId,
                                           Long dataSourceId,
                                           String schema,
                                           String table,
                                           Long datasetId) {}

    /** Frozen, source-independent generation graph compiled from a published architecture version. */
    private record ArchitectureSyntheticManifest(List<SyntheticGenService.GenTable> tables,
                                                 List<SyntheticGenService.TargetSystem> targets,
                                                 List<Map<String, Object>> targetEvidence,
                                                 long rowsPerTable) {}

    private record GenerationDatasetContext(String mode,
                                            Long sourcePlanId,
                                            String sourceRunId,
                                            long seed,
                                            String instanceId,
                                            Instant referenceInstant,
                                            String contractHash) {}

    private record RetainedGenerationPlan(String runId,
                                          String status,
                                          SyntheticGenService.GenPlan plan) {}

    private static final class DisjointSet {
        private final Map<String, String> parents = new LinkedHashMap<>();

        void add(String value) { parents.putIfAbsent(value, value); }

        String root(String value) {
            add(value);
            String parent = parents.get(value);
            if (parent.equals(value)) return value;
            String root = root(parent);
            parents.put(value, root);
            return root;
        }

        void union(String left, String right) {
            String leftRoot = root(left);
            String rightRoot = root(right);
            if (leftRoot.equals(rightRoot)) return;
            // Stable root selection makes the frozen manifest deterministic across JVM runs.
            if (leftRoot.compareTo(rightRoot) <= 0) parents.put(rightRoot, leftRoot);
            else parents.put(leftRoot, rightRoot);
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    public BusinessEntityEnterpriseService(JdbcTemplate jdbc,
                                           BusinessEntityService entities,
                                           DataSourceRepository dataSources,
                                           AuditService audit,
                                           ProvisioningService provisioning,
                                           DataSetDefinitionRepository datasets,
                                           SchemaDriftService schemaDrift,
                                           SyntheticGenService synthetic,
                                           NativeLoadRegistry loaders,
                                           BusinessEntityCapsuleService capsules,
                                           ForgeProps props,
                                           GovernedReferenceGuard references,
                                           DataScopeMainframeAssetService mainframeAssets,
                                           DataScopeMainframeRunService mainframeRuns,
                                           BusinessEntityExecutionLogService executionLogs) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.dataSources = dataSources;
        this.audit = audit;
        this.provisioning = provisioning;
        this.datasets = datasets;
        this.schemaDrift = schemaDrift;
        this.synthetic = synthetic;
        this.loaders = loaders;
        this.capsules = capsules;
        this.props = props;
        this.references = references;
        this.mainframeAssets = mainframeAssets;
        this.mainframeRuns = mainframeRuns;
        this.executionLogs = executionLogs;
    }

    /** Source-compatible constructor retained for focused tests and integrations. */
    public BusinessEntityEnterpriseService(JdbcTemplate jdbc,
                                           BusinessEntityService entities,
                                           DataSourceRepository dataSources,
                                           AuditService audit,
                                           ProvisioningService provisioning,
                                           DataSetDefinitionRepository datasets,
                                           SchemaDriftService schemaDrift,
                                           SyntheticGenService synthetic,
                                           NativeLoadRegistry loaders,
                                           BusinessEntityCapsuleService capsules,
                                           ForgeProps props,
                                           GovernedReferenceGuard references,
                                           DataScopeMainframeAssetService mainframeAssets,
                                           DataScopeMainframeRunService mainframeRuns) {
        this(jdbc, entities, dataSources, audit, provisioning, datasets, schemaDrift, synthetic, loaders,
                capsules, props, references, mainframeAssets, mainframeRuns, null);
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
                                           String targetPrep, Integer batchSize, Boolean required,
                                           Object targetTableMappings,
                                           Object targetColumnMappings,
                                           String loaderStrategy,
                                           Object validationRules,
                                           String targetType,
                                           Object outputConfiguration,
                                           Boolean confirmInPlaceSubsetDelete) {
        /** Source-compatible constructor retained for the pre-in-place receiver contract. */
        public ApplicationTargetRequest(Long datasetId, String systemName, Long targetDataSourceId,
                                        String targetSchema, Long policyId, String loadAction,
                                        String targetPrep, Integer batchSize, Boolean required,
                                        Object targetTableMappings, Object targetColumnMappings,
                                        String loaderStrategy, Object validationRules,
                                        String targetType, Object outputConfiguration) {
            this(datasetId, systemName, targetDataSourceId, targetSchema, policyId, loadAction,
                    targetPrep, batchSize, required, targetTableMappings, targetColumnMappings,
                    loaderStrategy, validationRules, targetType, outputConfiguration, false);
        }

        /** Source-compatible constructor for the database-only target contract. */
        public ApplicationTargetRequest(Long datasetId, String systemName, Long targetDataSourceId,
                                        String targetSchema, Long policyId, String loadAction,
                                        String targetPrep, Integer batchSize, Boolean required,
                                        Object targetTableMappings, Object targetColumnMappings,
                                        String loaderStrategy, Object validationRules) {
            this(datasetId, systemName, targetDataSourceId, targetSchema, policyId, loadAction,
                    targetPrep, batchSize, required, targetTableMappings, targetColumnMappings,
                    loaderStrategy, validationRules, "DATABASE", Map.of(), false);
        }

        public ApplicationTargetRequest(Long datasetId, String systemName, Long targetDataSourceId,
                                        String targetSchema, Long policyId, String loadAction,
                                        String targetPrep, Integer batchSize, Boolean required,
                                        Object targetTableMappings, String loaderStrategy,
                                        Object validationRules) {
            this(datasetId, systemName, targetDataSourceId, targetSchema, policyId, loadAction,
                    targetPrep, batchSize, required, targetTableMappings, List.of(), loaderStrategy,
                    validationRules, "DATABASE", Map.of(), false);
        }

        public ApplicationTargetRequest(Long datasetId, String systemName, Long targetDataSourceId,
                                        String targetSchema, Long policyId, String loadAction,
                                        String targetPrep, Integer batchSize, Boolean required) {
            this(datasetId, systemName, targetDataSourceId, targetSchema, policyId, loadAction,
                    targetPrep, batchSize, required, Map.of(), List.of(), null, Map.of(),
                    "DATABASE", Map.of(), false);
        }
    }
    public record ExecutionPlanRequest(String name, String operationType, String sourceEnvironment,
                                       String targetEnvironment, String mode, Long issuePackageId,
                                       Long lookalikeProfileId, Long capsuleInstanceId,
                                       List<ApplicationTargetRequest> applicationTargets,
                                       Integer maxRows,
                                       String generationDatasetMode,
                                       Long reuseGenerationPlanId, Long environmentId) {
        public ExecutionPlanRequest(String n,String op,String src,String dst,String mode,Long issue,Long look,Long capsule,
                                    List<ApplicationTargetRequest> targets,Integer rows,String generation,Long reuse) {
            this(n,op,src,dst,mode,issue,look,capsule,targets,rows,generation,reuse,null);
        }
        public ExecutionPlanRequest(String name, String operationType, String sourceEnvironment,
                                    String targetEnvironment, String mode, Long issuePackageId,
                                    Long lookalikeProfileId, Long capsuleInstanceId,
                                    List<ApplicationTargetRequest> applicationTargets,
                                    Integer maxRows) {
            this(name, operationType, sourceEnvironment, targetEnvironment, mode, issuePackageId,
                    lookalikeProfileId, capsuleInstanceId, applicationTargets, maxRows, null, null);
        }

        public ExecutionPlanRequest(String name, String operationType, String sourceEnvironment,
                                    String targetEnvironment, String mode, Long issuePackageId,
                                    Long lookalikeProfileId, Long capsuleInstanceId,
                                    List<ApplicationTargetRequest> applicationTargets) {
            this(name, operationType, sourceEnvironment, targetEnvironment, mode, issuePackageId,
                    lookalikeProfileId, capsuleInstanceId, applicationTargets, null, null, null);
        }

        public ExecutionPlanRequest(String name, String operationType, String sourceEnvironment,
                                    String targetEnvironment, String mode, Long issuePackageId,
                                    Long lookalikeProfileId, Long capsuleInstanceId) {
            this(name, operationType, sourceEnvironment, targetEnvironment, mode, issuePackageId,
                    lookalikeProfileId, capsuleInstanceId, List.of(), null, null, null);
        }
    }
    /** Internal request-specific design. It is never accepted by the public execution-plan controller. */
    public record ReviewedGenerationDesign(int architectureVersion,
                                           List<EntityArchitectureService.FieldRule> fieldRules,
                                           Map<String, Long> rowsByTable,
                                           List<EntityArchitectureService.Relationship> identityLinks,
                                           String requestId, String requirement) {}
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
    public record RetryRequest(Long jobId, String applicationSlice, Boolean resume) {}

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
        List<Map<String, Object>> visibleGovernanceRequests = new ArrayList<>(rows("""
                SELECT id, object_type AS "objectType", object_id AS "objectId", action, requested_by AS "requestedBy",
                       reviewer, status, risk_level AS "riskLevel", signed_by AS "signedBy", signed_at AS "signedAt",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_governance_requests WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        List<Map<String, Object>> visibleExecutionPlans = new ArrayList<>(rows("""
                SELECT id, name, operation_type AS "operationType", source_environment AS "sourceEnvironment",
                       target_environment AS "targetEnvironment", mode, status, approved_request_id AS "approvedRequestId",
                       plan_json AS "planJson", validation_json AS "validationJson",
                       loader_strategy_json AS "loaderStrategyJson", created_by AS "createdBy", updated_at AS "updatedAt"
                  FROM be_entity_execution_plans WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        // Requirement fulfillments have their own request/group ACL. Entity visibility alone must not reveal
        // frozen request criteria, approval evidence, output contract, or existence of a private fulfillment.
        Set<Long> privateRequirementPlanIds = visibleExecutionPlans.stream()
                .filter(plan -> readJsonObject(plan.get("planJson")).get("requirementContract") instanceof Map<?, ?>)
                .map(plan -> num(plan.get("id")))
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        visibleExecutionPlans.removeIf(plan -> privateRequirementPlanIds.contains(num(plan.get("id"))));
        visibleGovernanceRequests.removeIf(request ->
                "EXECUTION_PLAN".equalsIgnoreCase(String.valueOf(request.get("objectType")))
                        && privateRequirementPlanIds.contains(num(request.get("objectId"))));
        out.put("governanceRequests", List.copyOf(visibleGovernanceRequests));
        out.put("executionPlans", List.copyOf(visibleExecutionPlans));
        List<Map<String, Object>> visibleOperationalPackages = new ArrayList<>(rows("""
                SELECT id, execution_plan_id AS "executionPlanId", package_type AS "packageType", name, status,
                       created_by AS "createdBy", updated_at AS "updatedAt"
                  FROM be_operational_packages WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        Set<Long> privateRequirementPackageIds = visibleOperationalPackages.stream()
                .filter(row -> privateRequirementPlanIds.contains(num(row.get("executionPlanId"))))
                .map(row -> num(row.get("id")))
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        visibleOperationalPackages.removeIf(row -> privateRequirementPackageIds.contains(num(row.get("id"))));
        out.put("operationalPackages", List.copyOf(visibleOperationalPackages));
        List<Map<String, Object>> visiblePackageVersions = new ArrayList<>(rows("""
                SELECT id, package_id AS "packageId", version_number AS "versionNumber", status,
                       artifact_hash AS "artifactHash", retention_until AS "retentionUntil",
                       created_by AS "createdBy", created_at AS "createdAt"
                  FROM be_operational_package_versions WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        visiblePackageVersions.removeIf(row -> privateRequirementPackageIds.contains(num(row.get("packageId"))));
        out.put("packageVersions", List.copyOf(visiblePackageVersions));
        List<Map<String, Object>> visiblePackagePromotions = new ArrayList<>(rows("""
                SELECT id, package_id AS "packageId", version_id AS "versionId",
                       from_environment AS "fromEnvironment", to_environment AS "toEnvironment", status,
                       approved_request_id AS "approvedRequestId", promoted_at AS "promotedAt",
                       requested_by AS "requestedBy", created_at AS "createdAt"
                  FROM be_operational_package_promotions WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        visiblePackagePromotions.removeIf(row -> privateRequirementPackageIds.contains(num(row.get("packageId"))));
        out.put("packagePromotions", List.copyOf(visiblePackagePromotions));
        List<Map<String, Object>> visibleExecutionRuns = new ArrayList<>(rows("""
                SELECT id, execution_plan_id AS "executionPlanId", engine, engine_run_id AS "engineRunId",
                       engine_status AS "engineStatus", status, launch_result_json AS "launchResultJson",
                       loader_strategy_json AS "loaderStrategyJson", created_by AS "createdBy",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_execution_plan_runs WHERE entity_id = ? ORDER BY created_at DESC
                """, entityId));
        visibleExecutionRuns.removeIf(row -> privateRequirementPlanIds.contains(num(row.get("executionPlanId"))));
        out.put("executionRuns", List.copyOf(visibleExecutionRuns));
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
        assertGovernanceDecisionAllowed(row);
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
        assertGovernanceDecisionAllowed(row);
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
        return createExecutionPlan(entityId, request, null);
    }

    public Map<String, Object> createReviewedGenerationPlan(Long entityId, ExecutionPlanRequest request,
                                                              ReviewedGenerationDesign design) {
        if (design == null || !"SYNTHETIC".equals(canonicalOperation(request == null ? null : request.operationType()))) {
            throw ApiException.bad("A reviewed synthetic generation design is required");
        }
        return createExecutionPlan(entityId, request, design);
    }

    private Map<String, Object> createExecutionPlan(Long entityId, ExecutionPlanRequest request,
                                                     ReviewedGenerationDesign design) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        String operation = canonicalOperation(request == null ? null : request.operationType());
        String planMode = upperDefault(request == null ? null : request.mode(), "PLAN_ONLY");
        boolean template = "TEMPLATE".equals(planMode);
        Integer maxRows = normalizedMaxRows(request == null ? null : request.maxRows());
        Long environmentId=request==null?null:request.environmentId();
        var environment=environments==null?null:environments.guardTargets(environmentId,
                "SYNTHETIC".equals(operation)?io.forgetdm.environment.EnvironmentService.Action.GENERATE:
                        "EXTRACT_ONLY".equals(operation)?io.forgetdm.environment.EnvironmentService.Action.EXTRACT:io.forgetdm.environment.EnvironmentService.Action.LOAD,
                environmentGuardVolume(environmentId, maxRows),null,request==null || request.applicationTargets()==null?List.of():request.applicationTargets().stream()
                        .filter(a->a.targetDataSourceId()!=null).map(a->new io.forgetdm.environment.EnvironmentService.Route(a.systemName(),a.targetDataSourceId(),a.targetSchema())).toList());
        if(environment!=null && environment.defaultPolicyId()!=null && request.applicationTargets()!=null) {
            List<ApplicationTargetRequest> routes=request.applicationTargets().stream().map(a->new ApplicationTargetRequest(
                    a.datasetId(),a.systemName(),a.targetDataSourceId(),a.targetSchema(),a.policyId()==null?environment.defaultPolicyId():a.policyId(),
                    a.loadAction(),a.targetPrep(),a.batchSize(),a.required(),a.targetTableMappings(),a.targetColumnMappings(),a.loaderStrategy(),
                    a.validationRules(),a.targetType(),a.outputConfiguration(),a.confirmInPlaceSubsetDelete())).toList();
            request=new ExecutionPlanRequest(request.name(),request.operationType(),request.sourceEnvironment(),environment.name(),request.mode(),
                    request.issuePackageId(),request.lookalikeProfileId(),request.capsuleInstanceId(),routes,request.maxRows(),request.generationDatasetMode(),request.reuseGenerationPlanId(),environmentId);
        }
        ArchitectureExecutionContext architecture = architectureExecutionContext(detail, operation);
        if (architecture.configured() && !"PUBLISHED".equalsIgnoreCase(architecture.status())) {
            throw ApiException.conflict("Publish the Entity Architecture before creating an execution plan. "
                    + "Draft architectures remain editable and cannot provision data.");
        }
        if (design != null) architecture = reviewedGenerationContext(architecture, design);
        String name = required(request == null ? null : request.name(), operation + " " + detail.entity().getName());
        GenerationDatasetContext generationDataset = "SYNTHETIC".equals(operation)
                ? generationDatasetContext(detail.entity().getId(), architecture, maxRows, request)
                : null;
        assertArtifactEntity(getIssuePackageOrNull(request == null ? null : request.issuePackageId()), entityId, "Issue package");
        assertArtifactEntity(getLookalikeProfileOrNull(request == null ? null : request.lookalikeProfileId()), entityId, "Look-alike profile");
        boolean adminBypass = !template && currentIsAdmin();
        Long approved = template || adminBypass ? null : latestApprovedRequest(entityId, operation);
        List<Map<String, Object>> strategies = loaderStrategies(detail);
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("entity", entitySummary(detail));
        plan.put("operationType", operation);
        plan.put("provisioningMode", resolvedProvisioningMode(operation, architecture.planMode()));
        plan.put("architectureConfigured", architecture.configured());
        plan.put("architectureStatus", architecture.status());
        plan.put("architectureVersionNo", architecture.versionNo());
        plan.put("architectureRoot", architecture.root());
        plan.put("relationships", architecture.relationships());
        List<Map<String, Object>> resolvedFieldRules = resolveFieldActions(architecture.fieldRules(), operation);
        plan.put("fieldRules", resolvedFieldRules);
        if (design != null) {
            plan.put("generationTableRows", design.rowsByTable());
            plan.put("reviewedGenerationRequestId", design.requestId());
            plan.put("reviewedGenerationRequirement", design.requirement());
            plan.put("reviewedGenerationOutput", "XLSX");
        }
        plan.put("tablePlans", architecture.tablePlans());
        plan.put("mode", planMode);
        plan.put("template", template);
        if (template && request != null) plan.put("templateRequest", request);
        plan.put("sourceEnvironment", blank(request == null ? null : request.sourceEnvironment()));
        plan.put("targetEnvironment", blank(request == null ? null : request.targetEnvironment()));
        if(environment!=null) {
            plan.put("environmentId",environment.id()); plan.put("environmentRevision",environment.revision());
            plan.put("targetEnvironment",environment.name()); plan.put("defaultPolicyId",environment.defaultPolicyId());
        }
        plan.put("issuePackageId", request == null ? null : request.issuePackageId());
        plan.put("lookalikeProfileId", request == null ? null : request.lookalikeProfileId());
        plan.put("maxRows", maxRows);
        if ("SYNTHETIC".equals(operation)) {
            // Architecture generation is source-independent. Keep its exact physical volume separate
            // from DataScope's maxDriverRows cap so a request for N rows cannot silently shrink to the
            // number of source fixture rows that happen to exist.
            plan.put("generationRowsPerTable", maxRows);
            plan.put("generationDatasetMode", generationDataset.mode());
            plan.put("generationInstanceId", generationDataset.instanceId());
            plan.put("generationSeed", generationDataset.seed());
            plan.put("generationReferenceInstant", generationDataset.referenceInstant().toString());
            plan.put("reuseGenerationPlanId", generationDataset.sourcePlanId());
            plan.put("reuseGenerationRunId", generationDataset.sourceRunId());
            plan.put("generationContractHash", generationDataset.contractHash());
        }
        plan.put("members", detail.members().stream().map(member -> {
            Map<String, Object> entry = memberPlan(member);
            if (design != null) entry.put("includeInSynthetic", design.rowsByTable().containsKey(
                    generationTableKey(member.getApplicationId(), member.getTableName())));
            return entry;
        }).toList());
        List<Map<String, Object>> applicationSlices = isDataScopeOperation(operation)
                ? applicationSlicePlans(detail, request == null ? List.of() : request.applicationTargets(), operation)
                : List.of();
        if (design != null) {
            Set<Long> selectedMemberIds = detail.members().stream().filter(member -> design.rowsByTable().containsKey(
                    generationTableKey(member.getApplicationId(), member.getTableName())))
                    .map(BusinessEntityMemberEntity::getId).collect(Collectors.toSet());
            applicationSlices = applicationSlices.stream().filter(slice ->
                    asMapList(slice.get("members")).stream().anyMatch(member ->
                            selectedMemberIds.contains(num(member.get("memberId"))))).toList();
        }
        validateInPlaceFieldActions(detail, applicationSlices, resolvedFieldRules);
        plan.put("applicationSlices", applicationSlices);
        plan.put("executionOrder", architecture.executionOrder().isEmpty()
                ? detail.members().stream().map(BusinessEntityMemberEntity::getLogicalRole).toList()
                : architecture.executionOrder());
        Map<String, Object> validation = new LinkedHashMap<>();
        validation.put("requiresApproval", !template && !adminBypass && approved == null);
        validation.put("approvedRequestId", approved);
        validation.put("adminApprovalBypass", adminBypass);
        validation.put("executionEligible", !template);
        List<Map<String, Object>> preflightChecks = planPreflightChecks(
                detail, operation, applicationSlices, architecture, maxRows, design != null);
        if (design != null) {
            preflightChecks = new ArrayList<>(preflightChecks);
            preflightChecks.removeIf(check -> "EXACT_GENERATION_VOLUME".equals(check.get("name")));
            preflightChecks.add(preflight("REVIEWED_GENERATION_VOLUME", "PASSED",
                    "Exactly " + maxRows + " root record(s) and reviewed counts for "
                            + design.rowsByTable().size() + " physical table(s) are frozen into this plan."));
        }
        validation.put("preflightChecks", preflightChecks);
        validation.put("ready", preflightChecks.stream().noneMatch(check -> "FAILED".equals(check.get("status"))));
        validation.put("errors", preflightChecks.stream()
                .filter(check -> "FAILED".equals(check.get("status")))
                .map(check -> String.valueOf(check.get("message"))).toList());
        // Micro-DB governance gate: a plan can (or, when configured, MUST) attach an ACTIVE capsule
        // the requester holds a valid access grant on. Verified here, recorded as plan evidence.
        Long capsuleInstanceId = request == null ? null : request.capsuleInstanceId();
        if (!template && capsuleInstanceId == null && props.getGovernance().isRequireCapsuleOnExecutionPlans()) {
            throw ApiException.bad("Governance requires a Micro-DB capsule on execution plans: materialize a capsule "
                    + "for this entity and pass capsuleInstanceId.");
        }
        if (capsuleInstanceId != null) {
            validation.put("capsuleEvidence", capsules.planAttachmentEvidence(entityId, capsuleInstanceId));
        }
        String createdStatus = template ? "TEMPLATE"
                : (adminBypass || approved != null ? "APPROVED" : "READY_FOR_APPROVAL");
        long id = insert("""
                INSERT INTO be_entity_execution_plans(entity_id, name, operation_type, source_environment,
                    target_environment, mode, status, issue_package_id, lookalike_profile_id, approved_request_id,
                    plan_json, validation_json, loader_strategy_json, created_by, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                entityId, name, operation, blank(request == null ? null : request.sourceEnvironment()),
                blank(request == null ? null : request.targetEnvironment()), planMode, createdStatus,
                request == null ? null : request.issuePackageId(),
                request == null ? null : request.lookalikeProfileId(), approved, writeJson(plan), writeJson(validation),
                writeJson(strategies), currentUsername(), ts(Instant.now()));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_CREATE", "entity=" + detail.entity().getName() + " plan=" + id);
        if(environmentId!=null) jdbc.update("UPDATE be_entity_execution_plans SET environment_id=? WHERE id=?",environmentId,id);
        executionLog(entityId, id, null, null, null, "COORDINATOR", null, null,
                "PLAN_CREATED", "INFO", createdStatus, "Execution plan created", null,
                Map.of("operationType", operation, "applicationCount", applicationSlices.size()));
        return getExecutionPlan(id);
    }

    /**
     * Attach an immutable, already maker-checker-approved Requirement Studio contract to a newly
     * built plan. This internal service boundary is deliberately not exposed as a controller route:
     * callers cannot manufacture approval evidence in an HTTP payload. The exact compiled filter,
     * per-table criteria, count, output routes, entity version, and fingerprints become part of
     * plan_json and therefore cannot be replaced at launch.
     */
    public Map<String, Object> attachApprovedRequirementContract(
            Long planId, Map<String, Object> contract,
            ProvisioningService.ApprovalEvidence approvalEvidence) {
        if (contract == null || contract.isEmpty()) throw ApiException.bad("Requirement contract is required");
        if (approvalEvidence == null) throw ApiException.bad("Requirement approval evidence is required");
        Map<String, Object> stored = getExecutionPlan(planId);
        String operation = canonicalOperation(String.valueOf(stored.get("operationType")));
        if (!Set.of("SUBSET_MASK", "SYNTHETIC").contains(operation)) {
            throw ApiException.conflict("Requirement fulfillment must use governed SUBSET_MASK or SYNTHETIC execution");
        }
        String status = upperDefault(String.valueOf(stored.get("status")), "");
        if (!Set.of("READY_FOR_APPROVAL", "APPROVED").contains(status)) {
            throw ApiException.conflict("Requirement contract can only be attached before execution launch");
        }
        Map<String, Object> plan = new LinkedHashMap<>(readJsonObject(stored.get("planJson")));
        if (!operation.equals(canonicalOperation(mapText(contract, "operationType")))) {
            throw ApiException.bad("Requirement contract operation must match the frozen execution plan");
        }
        if ("SYNTHETIC".equals(operation) && (blank(mapText(contract, "compiledFilter")) != null
                || !asMapList(contract.get("tableCriteria")).isEmpty())) {
            throw ApiException.bad("Generation cannot silently ignore approved extraction criteria");
        }
        Long contractEntityId = num(contract.get("entityId"));
        if (!Objects.equals(contractEntityId, num(stored.get("entityId")))) {
            throw ApiException.conflict("Requirement contract entity does not match the execution plan");
        }
        Long rootRows = num(contract.get("rootRecordCount"));
        if (rootRows == null || rootRows < 1 || rootRows > SubsetService.MAX_DRIVER_ROWS) {
            throw ApiException.bad("Requirement root-record count is outside the governed subset limit");
        }
        if (!Objects.equals(num(plan.get("maxRows")), rootRows)) {
            throw ApiException.conflict("Requirement root-record count does not match the frozen execution plan");
        }
        String contractFingerprint = required(mapText(contract, "contractFingerprint"),
                "Requirement contract fingerprint");
        plan.put("requirementContract", new LinkedHashMap<>(contract));
        plan.put("requestFilter", blank(mapText(contract, "compiledFilter")));
        plan.put("requestTableCriteria", contract.getOrDefault("tableCriteria", List.of()));
        plan.put("requirementContractFingerprint", contractFingerprint);
        plan.put("approvalEvidence", Map.of(
                "source", approvalEvidence.source(),
                "reference", approvalEvidence.reference(),
                "approvedBy", approvalEvidence.approvedBy(),
                "basis", approvalEvidence.basis()));

        Map<String, Object> validation = new LinkedHashMap<>(readJsonObject(stored.get("validationJson")));
        if (!Boolean.TRUE.equals(validation.get("ready"))) {
            throw ApiException.conflict("Execution plan preflight is not ready; resolve its validation errors before fulfillment");
        }
        validation.put("requiresApproval", false);
        validation.put("requirementApprovalAccepted", true);
        validation.put("requirementContractFingerprint", contractFingerprint);
        validation.put("approvalSource", approvalEvidence.source());
        validation.put("approvalReference", approvalEvidence.reference());
        validation.put("approvedBy", approvalEvidence.approvedBy());
        jdbc.update("""
                UPDATE be_entity_execution_plans
                   SET status='APPROVED', plan_json=?, validation_json=?, updated_at=?
                 WHERE id=? AND status IN ('READY_FOR_APPROVAL','APPROVED')
                """, writeJson(plan), writeJson(validation), ts(Instant.now()), planId);
        audit.record(currentUsername(), "BUSINESS_ENTITY_REQUIREMENT_CONTRACT_ATTACHED", "GOVERNANCE",
                "business-entity-execution-plan", String.valueOf(planId), String.valueOf(stored.get("name")),
                "SUCCESS", "Attached approved Requirement Studio contract",
                auditMetadata("contractFingerprint", contractFingerprint,
                        "approvalSource", approvalEvidence.source(),
                        "approvalReference", approvalEvidence.reference(),
                        "approvedBy", approvalEvidence.approvedBy()));
        return getExecutionPlan(planId);
    }

    public Map<String, Object> launchExecutionPlan(Long planId, LaunchRequest request) {
        return launchExecutionPlanInternal(planId, request, false);
    }

    /** Internal, unforgeable bridge used only after RequirementFulfillmentService enforces object ownership. */
    public Map<String, Object> launchApprovedRequirementPlan(Long planId, String contractFingerprint) {
        Map<String, Object> stored = getExecutionPlan(planId);
        Map<String, Object> frozen = readJsonObject(stored.get("planJson"));
        if (!(frozen.get("requirementContract") instanceof Map<?, ?>)) {
            throw ApiException.conflict("Execution plan is not an approved Requirement Studio fulfillment");
        }
        String expected = required(mapText(frozen, "requirementContractFingerprint"),
                "Requirement contract fingerprint");
        if (!sameText(expected, required(contractFingerprint, "Requirement contract fingerprint"))) {
            throw ApiException.conflict("Requirement fulfillment contract fingerprint does not match the execution plan");
        }
        return launchExecutionPlanInternal(planId, null, true);
    }

    private Map<String, Object> launchExecutionPlanInternal(Long planId, LaunchRequest request,
                                                            boolean trustedRequirementLaunch) {
        Map<String, Object> plan = getExecutionPlan(planId);
        Map<String, Object> frozenPlan = readJsonObject(plan.get("planJson"));
        boolean requirementPlan = frozenPlan.get("requirementContract") instanceof Map<?, ?>;
        if (requirementPlan && !trustedRequirementLaunch) {
            throw ApiException.forbidden("Requirement Studio execution plans can only be launched from their "
                    + "owned fulfillment after its immutable contract is revalidated");
        }
        if (trustedRequirementLaunch && request != null) {
            throw ApiException.conflict("Approved requirement launches do not accept runtime overrides");
        }
        if (executionPlanIsTemplate(plan)) {
            throw ApiException.conflict("Saved job templates cannot be launched. Load the saved job and build a new execution plan first.");
        }
        String status = safe((String) plan.get("status")).toUpperCase(Locale.ROOT);
        if ("LAUNCH_FAILED".equals(status)) {
            throw ApiException.conflict("The previous launch of this execution plan failed. "
                    + "Build and approve a new execution plan before launching again; "
                    + "the failed plan is retained for audit.");
        }
        if (!"APPROVED".equals(status) && !"SUBMITTED".equals(status)) {
            throw ApiException.conflict("Execution plan must be approved before launch.");
        }
        assertExecutionPlanReady(plan);
        Long entityId = num(plan.get("entityId"));
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        assertFrozenArchitectureStillCurrent(plan, detail);
        request = effectiveLaunchRequest(plan, request);
        if(environments!=null) {
            var actual=new ArrayList<io.forgetdm.environment.EnvironmentService.Route>();
            if(request!=null && request.targetDataSourceId()!=null) actual.add(new io.forgetdm.environment.EnvironmentService.Route("default",request.targetDataSourceId(),request.targetSchema()));
            if(request!=null && request.applicationTargets()!=null) for(var a:request.applicationTargets()) if(a.targetDataSourceId()!=null)
                actual.add(new io.forgetdm.environment.EnvironmentService.Route(a.systemName(),a.targetDataSourceId(),a.targetSchema()));
            var checked=environments.guardTargets(num(frozenPlan.get("environmentId")),canonicalOperation(safe((String)plan.get("operationType"))).startsWith("SYNTHETIC")
                    ?io.forgetdm.environment.EnvironmentService.Action.GENERATE:"EXTRACT_ONLY".equals(canonicalOperation(safe((String)plan.get("operationType"))))
                    ?io.forgetdm.environment.EnvironmentService.Action.EXTRACT:io.forgetdm.environment.EnvironmentService.Action.LOAD,
                    environmentGuardVolume(num(frozenPlan.get("environmentId")), request!=null && request.rowCount()!=null
                            ? request.rowCount() : request==null || request.maxRows()==null ? null : request.maxRows().longValue()),null,actual);
            if(checked!=null && !Objects.equals(num(frozenPlan.get("environmentRevision")),(long)checked.revision()))
                throw ApiException.conflict("Environment changed after planning; build a fresh execution plan");
        }
        if (request != null) {
            references.dataSource(request.targetDataSourceId());
            references.policy(request.policyId());
        }
        claimExecutionPlanLaunch(planId);
        executionLog(entityId, planId, null, null, null, "COORDINATOR", null, null,
                "LAUNCH_CLAIMED", "INFO", "LAUNCHING", "Coordinated launch claimed", null,
                Map.of("operationType", canonicalOperation(safe((String) plan.get("operationType")))));
        try {
            Long capsuleInstanceId = attachedCapsuleId(plan);
            Map<String, Object> result;
            if (capsuleInstanceId != null) {
                result = launchCapsulePlan(detail, plan, request, capsuleInstanceId);
            } else {
                String operation = canonicalOperation(safe((String) plan.get("operationType")));
                result = switch (operation) {
                    case "EXTRACT_ONLY", "SUBSET_MASK", "ISSUE_RECREATE", "HYBRID" ->
                            launchDataScopePlan(detail, plan, request);
                    case "SYNTHETIC" -> launchArchitectureSyntheticPlan(detail, plan, request);
                    case "SYNTHETIC_LOOKALIKE" -> launchSyntheticLookalikePlan(detail, plan, request);
                    default -> throw ApiException.bad("Unsupported Business Entity execution operation: " + operation);
                };
            }
            jdbc.update("UPDATE be_entity_execution_plans SET status = 'RUNNING', updated_at = ? "
                            + "WHERE id = ? AND status = 'LAUNCHING'",
                    ts(Instant.now()), planId);
            String resultEngine = result.get("engine") == null ? null : String.valueOf(result.get("engine"));
            String resultRunId = result.get("runId") == null ? null : String.valueOf(result.get("runId"));
            int applicationCount = !asMapList(result.get("runs")).isEmpty()
                    ? asMapList(result.get("runs")).size()
                    : !asMapList(result.get("applicationTargets")).isEmpty()
                    ? asMapList(result.get("applicationTargets")).size() : 1;
            executionLog(entityId, planId, null, resultEngine, resultRunId,
                    "COORDINATOR", null, null, "LAUNCH_SUBMITTED", "INFO", "RUNNING",
                    "Coordinated execution submitted", null,
                    Map.of("applicationCount", applicationCount,
                            "operationType", canonicalOperation(safe((String) plan.get("operationType")))));
            return result;
        } catch (RuntimeException failure) {
            // Do not silently reopen an approved plan after a launch-side effect may already have happened.
            // An explicit governed retry can transition LAUNCH_FAILED after examining child-run evidence.
            jdbc.update("UPDATE be_entity_execution_plans SET status = 'LAUNCH_FAILED', updated_at = ? "
                            + "WHERE id = ? AND status = 'LAUNCHING'",
                    ts(Instant.now()), planId);
            executionLog(entityId, planId, null, null, null, "COORDINATOR", null, null,
                    "LAUNCH_FAILED", "ERROR", "LAUNCH_FAILED",
                    "Coordinated launch failed: " + safe(failure.getMessage()),
                    failure instanceof ApiException ? "LAUNCH_VALIDATION_FAILED" : "LAUNCH_EXECUTION_FAILED",
                    Map.of("retryable", false,
                            "operationType", canonicalOperation(safe((String) plan.get("operationType")))));
            throw failure;
        }
    }

    private void claimExecutionPlanLaunch(Long planId) {
        int claimed = jdbc.update("UPDATE be_entity_execution_plans SET status = 'LAUNCHING', updated_at = ? "
                        + "WHERE id = ? AND status IN ('APPROVED','SUBMITTED')",
                ts(Instant.now()), planId);
        if (claimed != 1) {
            throw ApiException.conflict("Execution plan is already launching or has already been launched. "
                    + "Refresh its run status before retrying.");
        }
    }

    private GenerationDatasetContext generationDatasetContext(Long entityId,
                                                               ArchitectureExecutionContext architecture,
                                                               Integer maxRows,
                                                               ExecutionPlanRequest request) {
        String requestedMode = upperDefault(request == null ? null : request.generationDatasetMode(), "FRESH");
        String mode = switch (requestedMode) {
            case "FRESH", "NEW", "NEW_RELEASE" -> "FRESH";
            case "REUSE", "REUSE_SAME", "REPEAT", "REPEATABLE" -> "REUSE_SAME";
            default -> throw ApiException.bad("generationDatasetMode must be FRESH or REUSE_SAME");
        };
        Long sourcePlanId = request == null ? null : request.reuseGenerationPlanId();
        if ("FRESH".equals(mode)) {
            if (sourcePlanId != null) {
                throw ApiException.bad("reuseGenerationPlanId is only valid when generationDatasetMode is REUSE_SAME");
            }
            String instanceId = UUID.randomUUID().toString();
            long seed = positiveRandomSeed();
            Instant referenceInstant = Instant.now();
            String contractHash = sha256(entityId + "|" + architecture.versionNo() + "|" + maxRows
                    + "|" + instanceId + "|architecture-synthetic-v1");
            return new GenerationDatasetContext(mode, null, null, seed, instanceId, referenceInstant, contractHash);
        }

        if (sourcePlanId == null) {
            throw ApiException.bad("Choose a completed synthetic release to reuse.");
        }
        Map<String, Object> sourcePlan = getExecutionPlan(sourcePlanId);
        if (!Objects.equals(entityId, num(sourcePlan.get("entityId")))) {
            throw ApiException.bad("The reusable release must belong to this Business Entity.");
        }
        if (!"SYNTHETIC".equals(canonicalOperation(String.valueOf(sourcePlan.get("operationType"))))) {
            throw ApiException.bad("Only a synthetic Entity Architecture release can be reused.");
        }
        String sourceStatus = upperDefault(String.valueOf(sourcePlan.get("status")), "UNKNOWN");
        if (!Set.of("COMPLETED", "RECONCILED", "CERTIFIED").contains(sourceStatus)) {
            throw ApiException.conflict("The selected synthetic release must complete before its generated data can be reused.");
        }
        Map<String, Object> sourceFrozen = readJsonObject(sourcePlan.get("planJson"));
        Long sourceRows = firstNonNull(num(sourceFrozen.get("generationRowsPerTable")), num(sourceFrozen.get("maxRows")));
        if (sourceRows == null || maxRows == null || sourceRows.longValue() != maxRows.longValue()) {
            throw ApiException.conflict("Reusing generated data requires the same exact rows-per-table value as release "
                    + sourcePlanId + " (" + sourceRows + ").");
        }
        Long sourceArchitectureVersion = num(sourceFrozen.get("architectureVersionNo"));
        if (sourceArchitectureVersion == null || sourceArchitectureVersion.intValue() != architecture.versionNo()) {
            throw ApiException.conflict("The selected release uses Entity Architecture version "
                    + sourceArchitectureVersion + ", but the current published version is " + architecture.versionNo()
                    + ". Reuse requires an identical architecture version.");
        }

        Map<String, Object> sourceRun = rows("""
                SELECT r.engine_run_id AS "engineRunId", j.plan_json AS "jobPlanJson",
                       j.plan_hash AS "planHash", j.started_at AS "startedAt"
                  FROM be_execution_plan_runs r
                  JOIN synthetic_generation_jobs j ON j.id = r.engine_run_id
                 WHERE r.execution_plan_id = ? AND UPPER(r.engine) = 'SYNTHETIC'
                   AND UPPER(j.status) = 'COMPLETED'
                 ORDER BY r.created_at DESC
                """, sourcePlanId).stream().findFirst().orElseThrow(() -> ApiException.conflict(
                "The selected release has no completed synthetic generation artifact to reuse."));
        String sourceRunId = required(String.valueOf(sourceRun.get("engineRunId")), "Reusable synthetic run");
        JsonNode sourceJobPlan = readJson(sourceRun.get("jobPlanJson"), "reusable synthetic generation plan");
        assertReusableGeneratorPlan(sourceJobPlan, sourceRunId);
        Long seed = sourceJobPlan.path("seed").canConvertToLong()
                ? sourceJobPlan.path("seed").longValue() : num(sourceFrozen.get("generationSeed"));
        if (seed == null) throw ApiException.conflict("The selected release does not retain a reusable generation seed.");
        String instanceId = firstNonNull(
                blank(sourceJobPlan.path("generationInstanceId").asText(null)),
                blank(sourceFrozen.get("generationInstanceId") == null ? null : String.valueOf(sourceFrozen.get("generationInstanceId"))),
                sourceRunId);
        String referenceText = firstNonNull(
                blank(sourceJobPlan.path("referenceInstant").asText(null)),
                blank(sourceFrozen.get("generationReferenceInstant") == null ? null : String.valueOf(sourceFrozen.get("generationReferenceInstant"))),
                blank(sourceRun.get("startedAt") == null ? null : String.valueOf(sourceRun.get("startedAt"))));
        Instant referenceInstant;
        try {
            referenceInstant = referenceText == null ? Instant.now() : Instant.parse(referenceText);
        } catch (RuntimeException ignored) {
            referenceInstant = Instant.now();
        }
        String contractHash = firstNonNull(blank(sourceRun.get("planHash") == null ? null : String.valueOf(sourceRun.get("planHash"))),
                blank(sourceFrozen.get("generationContractHash") == null ? null : String.valueOf(sourceFrozen.get("generationContractHash"))),
                sha256(String.valueOf(sourceRun.get("jobPlanJson"))));
        return new GenerationDatasetContext(mode, sourcePlanId, sourceRunId, seed, instanceId,
                referenceInstant, contractHash);
    }

    private static void assertReusableGeneratorPlan(JsonNode plan, String runId) {
        List<String> nonReplayable = new ArrayList<>();
        JsonNode tables = plan == null ? null : plan.path("tables");
        if (tables != null && tables.isArray()) {
            for (JsonNode table : tables) {
                String tableName = text(table, "name", "table");
                for (JsonNode column : table.path("columns")) {
                    String generator = upperDefault(text(column, "generator", null), "SEQUENCE");
                    boolean relativeDate = Set.of("DOB_ADULT", "DATE_RECENT", "DATE_FUTURE", "TIMESTAMP_RECENT")
                            .contains(generator);
                    boolean openDateBetween = "DATE_BETWEEN".equals(generator)
                            && (blank(text(column, "param1", null)) == null || blank(text(column, "param2", null)) == null);
                    // DATE_AFTER falls back to LocalDate.now() when its source value is blank. The frozen
                    // generator plan cannot prove that every source value will be present, so exact replay
                    // must reject it until the engine consumes generationReferenceInstant as its clock.
                    boolean dateAfterCanUseWallClock = "DATE_AFTER".equals(generator);
                    if ("API".equals(generator) || relativeDate || openDateBetween || dateAfterCanUseWallClock) {
                        nonReplayable.add(tableName + "." + text(column, "name", "column") + " (" + generator + ")");
                    }
                }
            }
        }
        if (!nonReplayable.isEmpty()) {
            throw ApiException.conflict("Synthetic run " + runId + " contains generators whose values were not frozen for exact replay: "
                    + String.join(", ", nonReplayable.stream().limit(8).toList())
                    + (nonReplayable.size() > 8 ? " and " + (nonReplayable.size() - 8) + " more" : "")
                    + ". Choose Fresh records, or replace those generators with fixed-range/deterministic rules.");
        }
    }

    private static long positiveRandomSeed() {
        long value;
        do value = GENERATION_RANDOM.nextLong(); while (value == 0L || value == Long.MIN_VALUE);
        return Math.abs(value);
    }

    private void assertExecutionPlanReady(Map<String, Object> plan) {
        JsonNode validation = readJson(plan.get("validationJson"), "execution plan validation");
        if (!validation.has("ready") || validation.path("ready").asBoolean(true)) return;
        List<String> errors = new ArrayList<>();
        for (JsonNode error : validation.path("errors")) {
            String message = blank(error.asText(null));
            if (message != null) errors.add(message);
        }
        throw ApiException.conflict(errors.isEmpty()
                ? "Execution plan preflight failed. Resolve the plan errors and build a new plan before launch."
                : "Execution plan preflight failed: " + String.join(" ", errors));
    }

    /** Templates are reusable designs, never reusable approval. Recompile with current guards on each run. */
    public Map<String, Object> instantiateTaskTemplate(Long templateId, Long environmentId, int count, String taskRunId) {
        Map<String,Object> stored=executionPlan(templateId);
        if(!executionPlanIsTemplate(stored)) throw ApiException.bad("Choose a saved entity job template");
        Map<String,Object> frozen=readJsonObject(stored.get("planJson"));
        Long entityId=num(stored.get("entityId"));
        var current=architectureExecutionContext(entities.getDetail(entityId),String.valueOf(stored.get("operationType")));
        if(!Objects.equals(num(frozen.get("architectureVersionNo")),num(current.versionNo())))
            throw ApiException.conflict("Architecture changed since this template was saved. Review and save the template again.");
        ExecutionPlanRequest original;
        if(frozen.get("templateRequest")!=null) original=json.convertValue(frozen.get("templateRequest"),ExecutionPlanRequest.class);
        else {
            // Upgrade legacy template snapshots without losing any application routing/mapping settings.
            List<ApplicationTargetRequest> targets=new ArrayList<>();
            for(Object item:(List<?>)frozen.getOrDefault("applicationSlices",List.of())) {
                JsonNode slice=json.valueToTree(item);
                if(slice.path("datasetId").isMissingNode() || slice.path("datasetId").isNull())
                    throw ApiException.bad("This legacy template has a non-database slice. Re-save it to capture its complete task request.");
                var route=json.createObjectNode();
                for(String key:List.of("datasetId","targetDataSourceId","targetSchema","policyId","loadAction","targetPrep","batchSize","required","targetTableMappings","targetColumnMappings","validationRules","targetType","outputConfiguration","confirmInPlaceSubsetDelete"))
                    if(slice.has(key))route.set(key,slice.get(key));
                route.set("systemName",slice.path("label"));route.set("loaderStrategy",slice.path("requestedLoaderStrategy"));
                targets.add(json.convertValue(route,ApplicationTargetRequest.class));
            }
            if(targets.isEmpty())throw ApiException.bad("Re-save this legacy template so its complete application targets are retained");
            original=new ExecutionPlanRequest(String.valueOf(stored.get("name")),String.valueOf(stored.get("operationType")),
                    mapText(frozen,"sourceEnvironment"),mapText(frozen,"targetEnvironment"),"PLAN_ONLY",num(frozen.get("issuePackageId")),
                    num(frozen.get("lookalikeProfileId")),num(readJsonObject(stored.get("validationJson")).get("capsuleInstanceId")),targets,count,
                    mapText(frozen,"generationDatasetMode"),num(frozen.get("reuseGenerationPlanId")),environmentId);
        }
        return createExecutionPlan(entityId,new ExecutionPlanRequest(original.name()+" / task "+taskRunId,original.operationType(),original.sourceEnvironment(),original.targetEnvironment(),"PLAN_ONLY",
                original.issuePackageId(),original.lookalikeProfileId(),original.capsuleInstanceId(),original.applicationTargets(),count,original.generationDatasetMode(),original.reuseGenerationPlanId(),environmentId));
    }

    public Map<String, Object> executionPlan(Long planId) {
        Map<String, Object> plan = getExecutionPlan(planId);
        rejectGenericRequirementPlanAccess(plan);
        return plan;
    }

    public Map<String, Object> executionLogs(Long planId, BusinessEntityExecutionLogService.Filter filter) {
        Map<String, Object> plan = getExecutionPlan(planId); // authorization must precede every log query
        rejectGenericRequirementPlanAccess(plan);
        Map<String, Object> out = executionLogs == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(executionLogs.list(planId, filter));
        out.putIfAbsent("events", List.of());
        out.putIfAbsent("cursor", filter == null ? null : filter.afterId());
        if (!out.containsKey("page")) {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("nextAfter", filter == null ? null : filter.afterId());
            page.put("hasMore", false);
            page.put("olderBefore", filter == null ? null : filter.beforeId());
            page.put("hasOlder", false);
            page.put("limit", 100);
            out.put("page", page);
        }
        out.putIfAbsent("facets", Map.of(
                "applicationSlices", List.of(), "tables", List.of(), "levels", List.of(),
                "engines", List.of(), "statuses", List.of()));
        out.putIfAbsent("retentionDays", BusinessEntityExecutionLogService.RETENTION_DAYS);
        String status = upperDefault(String.valueOf(plan.get("status")), "UNKNOWN");
        out.put("planId", planId);
        out.put("status", status);
        out.put("terminal", BusinessEntityExecutionLogService.terminalStatus(status));
        out.put("generatedAt", Instant.now());
        return out;
    }

    public Map<String, Object> executionArtifacts(Long planId) {
        Map<String, Object> plan = getExecutionPlan(planId); // authorize the plan/entity before reading artifact metadata
        rejectGenericRequirementPlanAccess(plan);
        BusinessEntityExecutionOutputService outputs = executionOutputService;
        if (outputs == null) throw ApiException.conflict("Entity Architecture output receivers are unavailable");
        return outputs.list(planId);
    }

    public BusinessEntityExecutionOutputService.Download downloadExecutionArtifact(Long planId, Long artifactId) {
        Map<String, Object> plan = getExecutionPlan(planId); // an opaque artifact id must never bypass plan/entity tenancy
        rejectGenericRequirementPlanAccess(plan);
        BusinessEntityExecutionOutputService outputs = executionOutputService;
        if (outputs == null) throw ApiException.conflict("Entity Architecture output receivers are unavailable");
        return outputs.download(planId, artifactId);
    }

    public Map<String, Object> requirementExecutionArtifacts(Long planId, String contractFingerprint) {
        requireRequirementPlan(planId, contractFingerprint);
        BusinessEntityExecutionOutputService outputs = executionOutputService;
        if (outputs == null) throw ApiException.conflict("Entity Architecture output receivers are unavailable");
        return outputs.list(planId);
    }

    public BusinessEntityExecutionOutputService.Download downloadRequirementExecutionArtifact(
            Long planId, Long artifactId, String contractFingerprint) {
        requireRequirementPlan(planId, contractFingerprint);
        BusinessEntityExecutionOutputService outputs = executionOutputService;
        if (outputs == null) throw ApiException.conflict("Entity Architecture output receivers are unavailable");
        return outputs.download(planId, artifactId);
    }

    public Map<String, Object> executionStatus(Long planId) {
        Map<String, Object> plan = getExecutionPlan(planId);
        rejectGenericRequirementPlanAccess(plan);
        return executionStatusInternal(planId, plan);
    }

    public Map<String, Object> requirementExecutionStatus(Long planId, String contractFingerprint) {
        return executionStatusInternal(planId, requireRequirementPlan(planId, contractFingerprint));
    }

    private Map<String, Object> executionStatusInternal(Long planId, Map<String, Object> plan) {
        Map<String, Object> frozenPlan = readJsonObject(plan.get("planJson"));
        List<Map<String, Object>> evidence = rows("""
                SELECT id, engine, engine_run_id AS "engineRunId", engine_status AS "engineStatus",
                       status, launch_result_json AS "launchResultJson", loader_strategy_json AS "loaderStrategyJson",
                       created_at AS "createdAt", updated_at AS "updatedAt"
                  FROM be_execution_plan_runs
                 WHERE execution_plan_id = ? ORDER BY id ASC
                """, planId);
        List<Map<String, Object>> applicationAttempts = new ArrayList<>();
        Map<String, Map<String, Object>> latestApplicationAttempt = new LinkedHashMap<>();
        for (Map<String, Object> run : evidence) {
            String engine = upperDefault(String.valueOf(run.get("engine")), "UNKNOWN");
            if ("SYNTHETIC".equals(engine)) {
                for (Map<String, Object> syntheticAttempt : syntheticApplicationAttempts(run, plan, frozenPlan)) {
                    addApplicationAttempt(applicationAttempts, latestApplicationAttempt, syntheticAttempt);
                }
                continue;
            }
            if (!"DATASCOPE".equals(engine)) continue;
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
                            p.dataset_id AS "datasetId", p.policy_id AS "policyId",
                            p.approval_status AS "approvalStatus", p.spec_json AS "specJson",
                            p.conflict_json AS "conflictJson"
                      FROM provision_jobs p
                 LEFT JOIN data_sources source ON source.id = p.source_id
                 LEFT JOIN data_sources target ON target.id = p.target_id
                     WHERE p.id = ?
                    """, jobId);
            if (!jobs.isEmpty()) {
                Map<String, Object> job = jobs.get(0);
                Map<String, Object> spec = readJsonObject(job.get("specJson"));
                Object rawSlice = spec.get("applicationSlice");
                String slice = rawSlice == null ? null : blank(String.valueOf(rawSlice));
                if (slice == null) slice = "job-" + jobId;
                job.put("engine", "DATASCOPE");
                job.put("runId", jobId);
                job.put("runKey", executionRunKey("DATASCOPE", jobId));
                job.put("applicationSlice", slice);
                job.put("applicationSliceLabel", spec.get("applicationSliceLabel"));
                job.put("sliceNo", spec.get("applicationSliceNo"));
                job.put("sliceCount", spec.get("applicationSliceCount"));
                job.put("required", !Boolean.FALSE.equals(spec.get("required")));
                job.put("provisioningMode", spec.get("provisioningMode"));
                job.put("operationType", spec.get("operationType"));
                job.put("fieldActions", readFieldActions(spec));
                job.put("fieldRuleDefinitions", spec.getOrDefault("fieldRules", List.of()));
                job.put("explicitFieldActionContract", Boolean.TRUE.equals(spec.get("explicitFieldActionContract")));
                job.put("validationRules", spec.getOrDefault("validationRules", List.of()));
                job.put("targetTableMappings", spec.getOrDefault("targetTableMappings", Map.of()));
                job.put("targetColumnMappings", spec.getOrDefault("targetColumnMappings", List.of()));
                job.put("tableStates", readJsonValue(job.get("tableStatesJson")));
                job.put("executionMetrics", readJsonValue(job.get("executionMetricsJson")));
                addApplicationAttempt(applicationAttempts, latestApplicationAttempt, job);
            }
        }
        boolean hasMainframeChildren = evidence.stream()
                .map(row -> upperDefault(String.valueOf(row.get("engine")), "UNKNOWN"))
                .anyMatch(engine -> Set.of("MAINFRAME", "MAINFRAME_FANOUT", "DATASCOPE_HYBRID").contains(engine));
        if (hasMainframeChildren) {
            for (Map<String, Object> mainframeAttempt : mainframeApplicationAttempts(planId, plan)) {
                addApplicationAttempt(applicationAttempts, latestApplicationAttempt, mainframeAttempt);
            }
        }
        List<Map<String, Object>> applications = new ArrayList<>(latestApplicationAttempt.values());
        String overall = aggregateApplicationStatus(applications, evidence);
        String priorOperationalStatus = upperDefault(String.valueOf(plan.get("status")), "UNKNOWN");
        if (Set.of("RUNNING", "COMPLETED", "COMPLETED_WITH_WARNINGS", "FAILED", "PARTIAL_FAILED", "CANCELLED")
                .contains(overall)) {
            int changed = jdbc.update("UPDATE be_entity_execution_plans SET status = ?, updated_at = ? "
                            + "WHERE id = ? AND status NOT IN ('RECONCILED','RECONCILIATION_FAILED','CERTIFIED') "
                            + "AND UPPER(COALESCE(status,'')) <> ?",
                    overall, ts(Instant.now()), planId, overall);
            if (changed == 1) {
                executionLog(num(plan.get("entityId")), planId, null, null, null,
                        "COORDINATOR", null, null, "STATUS_CHANGED",
                        Set.of("FAILED", "PARTIAL_FAILED", "CANCELLED").contains(overall) ? "ERROR" : "INFO",
                        overall, "Coordinated execution status changed from " + priorOperationalStatus
                                + " to " + overall,
                        Set.of("FAILED", "PARTIAL_FAILED").contains(overall) ? "CHILD_EXECUTION_FAILED" : null,
                        Map.of("applicationCount", applications.size()));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("planId", planId);
        out.put("entityId", plan.get("entityId"));
        String lifecycleStatus = upperDefault(String.valueOf(plan.get("status")), overall);
        boolean lifecycleTerminal = Set.of("RECONCILED", "RECONCILIATION_FAILED", "CERTIFIED")
                .contains(lifecycleStatus);
        out.put("status", lifecycleTerminal ? lifecycleStatus : overall);
        out.put("operationalStatus", overall);
        out.put("lifecycleStatus", lifecycleTerminal ? lifecycleStatus : overall);
        out.put("applications", applications);
        out.put("applicationAttempts", applicationAttempts);
        out.put("evidence", evidence);
        out.put("reconciliation", readJsonObject(plan.get("reconciliationJson")));
        out.put("certification", readJsonObject(plan.get("certificationJson")));
        return out;
    }

    private List<Map<String, Object>> syntheticApplicationAttempts(Map<String, Object> run,
                                                                   Map<String, Object> plan,
                                                                   Map<String, Object> frozenPlan) {
        Map<String, Object> base = syntheticApplicationAttempt(run, plan, frozenPlan);
        Map<String, Object> launch = readJsonObject(run.get("launchResultJson"));
        List<Map<String, Object>> targetEvidence = asMapList(launch.get("applicationTargets"));
        if (targetEvidence.isEmpty()) return List.of(base);

        Map<String, Object> generationResult = base.get("syntheticResult") instanceof Map<?, ?> raw
                ? json.convertValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {})
                : Map.of();
        List<Map<String, Object>> targetResults = asMapList(generationResult.get("targets"));
        List<Map<String, Object>> attempts = new ArrayList<>();
        String overallStatus = upperDefault(String.valueOf(base.get("status")), "PENDING");
        for (Map<String, Object> evidence : targetEvidence) {
            Map<String, Object> attempt = new LinkedHashMap<>(base);
            attempt.remove("syntheticResult");
            Long targetId = num(evidence.get("targetDataSourceId"));
            String targetName = blank(mapText(evidence, "label"));
            String targetKey = blank(mapText(evidence, "syntheticTargetKey"));
            String targetSchema = blank(mapText(evidence, "targetSchema"));
            String targetType = upperDefault(blankToDefault(mapText(evidence, "targetType"), "DATABASE"), "DATABASE");
            if ("SQL".equals(targetType)) targetType = "SQL_SCRIPT";
            Map<String, Object> targetResult = targetResults.stream().filter(candidate ->
                            (targetKey != null && targetKey.equalsIgnoreCase(mapText(candidate, "name")))
                                    || (targetId != null && Objects.equals(targetId, num(candidate.get("targetDataSourceId")))
                                    && targetSchema != null && targetSchema.equalsIgnoreCase(mapText(candidate, "targetSchema")))
                                    || (targetName != null && targetName.equalsIgnoreCase(mapText(candidate, "name"))))
                    .findFirst().orElse(Map.of());
            String targetStatus;
            if (!targetResult.isEmpty()) {
                targetStatus = upperDefault(mapText(targetResult, "status"), overallStatus);
            } else if ("FAILED".equals(overallStatus) && !targetResults.isEmpty()) {
                targetStatus = "CANCELLED";
            } else {
                targetStatus = overallStatus;
            }
            attempt.put("applicationSlice", blankToDefault(mapText(evidence, "applicationSlice"),
                    "synthetic-target-" + Optional.ofNullable(targetId).map(String::valueOf).orElse(targetName)));
            attempt.put("applicationSliceLabel", firstNonNull(evidence.get("label"), evidence.get("applicationId")));
            attempt.put("name", firstNonNull(evidence.get("label"), evidence.get("applicationId"), base.get("name")));
            attempt.put("required", !Boolean.FALSE.equals(evidence.get("required")));
            attempt.put("status", targetStatus);
            attempt.put("targetType", targetType);
            attempt.put("syntheticTargetKey", targetKey);
            attempt.put("targetDataSourceId", targetId);
            attempt.put("targetDataSourceName", evidence.get("targetDataSourceName"));
            attempt.put("targetSchema", evidence.get("targetSchema"));
            attempt.put("loadAction", evidence.get("loadAction"));
            attempt.put("targetPrep", evidence.get("targetPrep"));
            List<Map<String, Object>> tables = targetResult.isEmpty()
                    ? asMapList(evidence.get("tables")) : asMapList(targetResult.get("tables"));
            long rows = tables.stream().mapToLong(table -> Optional.ofNullable(num(firstNonNull(
                    table.get("rows"), table.get("plannedRows"), table.get("rowsProcessed")))).orElse(0L)).sum();
            List<Map<String, Object>> tableStates = tables.stream().map(table -> {
                Map<String, Object> state = new LinkedHashMap<>();
                state.put("table", firstNonNull(table.get("name"), table.get("table"), table.get("physicalTable")));
                long tableRows = Optional.ofNullable(num(firstNonNull(table.get("rows"), table.get("plannedRows"),
                        table.get("rowsProcessed")))).orElse(0L);
                state.put("rowsProcessed", Set.of("COMPLETED", "COMPLETED_WITH_WARNINGS").contains(targetStatus) ? tableRows : 0L);
                state.put("plannedRows", tableRows);
                state.put("state", targetStatus);
                return state;
            }).toList();
            attempt.put("tableStates", tableStates);
            attempt.put("tableStatesJson", writeJson(tableStates));
            long artifactRows = Optional.ofNullable(num(targetResult.get("rowCount"))).orElse(rows);
            attempt.put("rowsProcessed", Set.of("COMPLETED", "COMPLETED_WITH_WARNINGS").contains(targetStatus)
                    ? artifactRows : 0L);
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("rowsRead", 0L);
            metrics.put("rowsWritten", attempt.get("rowsProcessed"));
            metrics.put("rowsTotal", Optional.ofNullable(num(evidence.get("plannedRows"))).orElse(rows));
            metrics.put("nativeRowsRejected", 0L);
            metrics.put("stage", base.get("executionMetrics") instanceof Map<?, ?> current
                    ? current.get("stage") : null);
            if (!"DATABASE".equals(targetType)) {
                String artifactSha = blank(mapText(targetResult, "sha256"));
                metrics.put("artifactSha256", artifactSha);
                metrics.put("nativeEvidenceSha256", artifactSha);
                attempt.put("validationRules", List.of("ROW_COUNT", "PRIVACY", "CHECKSUM"));
                Map<String, Object> outputEvidence = new LinkedHashMap<>();
                for (String key : List.of("artifactId", "fileName", "contentType", "sizeBytes", "sha256",
                        "rowCount", "artifactStatus", "downloadUrl", "expiresAt", "deliveryStatus",
                        "httpStatus", "deliveredRows", "attempts", "endpointHost", "errorReference")) {
                    if (targetResult.get(key) != null) outputEvidence.put(key, targetResult.get(key));
                }
                attempt.put("outputEvidence", Map.copyOf(outputEvidence));
            }
            attempt.put("executionMetrics", metrics);
            if (targetResult.get("error") != null) attempt.put("message", targetResult.get("error"));
            else if ("CANCELLED".equals(targetStatus) && "FAILED".equals(overallStatus)) {
                attempt.put("message", "This application target was not attempted because an earlier target failed.");
            }
            attempts.add(attempt);
        }
        return List.copyOf(attempts);
    }

    private Map<String, Object> syntheticApplicationAttempt(Map<String, Object> run,
                                                             Map<String, Object> plan,
                                                             Map<String, Object> frozenPlan) {
        String runId = blank(run.get("engineRunId") == null ? null : String.valueOf(run.get("engineRunId")));
        Map<String, Object> launch = readJsonObject(run.get("launchResultJson"));
        Map<String, Object> live = Map.of();
        if (runId != null) {
            List<Map<String, Object>> jobs = rows("""
                    SELECT id AS "runId", dataset AS name, status, rows_done AS "rowsProcessed",
                           rows_total AS "rowsTotal", planned_rows AS "plannedRows", table_count AS "tableCount",
                           percent, stage, message, detail, current_table AS "currentTable",
                            receiver, load_action AS "loadAction", plan_json AS "jobPlanJson",
                            result_json AS "resultJson", error,
                           started_at AS "startedAt", finished_at AS "finishedAt", updated_at AS "updatedAt"
                      FROM synthetic_generation_jobs WHERE id = ?
                    """, runId);
            if (!jobs.isEmpty()) live = jobs.get(0);
        }

        Map<String, Object> job = new LinkedHashMap<>();
        job.put("engine", "SYNTHETIC");
        job.put("runId", runId);
        job.put("runKey", executionRunKey("SYNTHETIC", runId));
        job.put("applicationSlice", "synthetic");
        job.put("applicationSliceLabel", firstNonNull(live.get("name"), launch.get("dataset"), plan.get("name")));
        job.put("name", firstNonNull(live.get("name"), launch.get("dataset"), plan.get("name")));
        job.put("required", true);
        job.put("status", firstNonNull(live.get("status"), launch.get("status"), run.get("engineStatus"), run.get("status")));
        job.put("rowsProcessed", firstNonNull(num(live.get("rowsProcessed")), num(launch.get("rowsDone")), 0L));
        job.put("message", firstNonNull(live.get("message"), launch.get("message")));
        job.put("createdAt", firstNonNull(live.get("startedAt"), run.get("createdAt")));
        job.put("startedAt", live.get("startedAt"));
        job.put("finishedAt", live.get("finishedAt"));
        job.put("provisioningMode", "GENERATE");
        job.put("operationType", plan.get("operationType"));
        job.put("fieldActions", readFieldActions(frozenPlan));
        job.put("fieldRuleDefinitions", frozenPlan.getOrDefault("fieldRules", List.of()));
        // A synthetic run is itself an explicit GENERATE contract, including legacy plans that
        // predate per-column architecture rules.
        job.put("explicitFieldActionContract", true);
        job.put("validationRules", List.of("ROW_COUNT", "PRIVACY"));

        Map<String, Object> jobPlan = readJsonObject(live.get("jobPlanJson"));
        job.put("targetDataSourceId", jobPlan.get("targetDataSourceId"));
        job.put("targetSchema", jobPlan.get("targetSchema"));
        job.put("loadAction", firstNonNull(live.get("loadAction"), jobPlan.get("loadAction")));

        long rowsDone = Optional.ofNullable(num(job.get("rowsProcessed"))).orElse(0L);
        long rowsTotal = Optional.ofNullable(num(live.get("rowsTotal")))
                .orElse(Optional.ofNullable(num(live.get("plannedRows"))).orElse(0L));
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("rowsRead", 0L);
        metrics.put("rowsWritten", rowsDone);
        metrics.put("rowsTotal", rowsTotal);
        metrics.put("nativeRowsRejected", 0L);
        metrics.put("percent", live.get("percent"));
        metrics.put("stage", live.get("stage"));
        job.put("executionMetrics", metrics);

        if (runId != null && !live.isEmpty()) {
            List<Map<String, Object>> partitions = rows("""
                    SELECT table_name AS "table", partition_number AS "partitionNumber",
                           status AS state, rows_completed AS "rowsProcessed", planned_rows AS "plannedRows",
                           error, started_at AS "startedAt", finished_at AS "finishedAt"
                      FROM synthetic_job_partitions
                     WHERE job_id = ? ORDER BY dependency_wave, table_name, partition_number
                    """, runId);
            if (!partitions.isEmpty()) job.put("tableStates", partitions);
        }
        Map<String, Object> syntheticResult = readJsonObject(live.get("resultJson"));
        if (!syntheticResult.isEmpty()) job.put("syntheticResult", syntheticResult);
        return job;
    }

    private List<Map<String, Object>> mainframeApplicationAttempts(Long planId, Map<String, Object> plan) {
        List<Map<String, Object>> jobs = rows("""
                SELECT id AS "runId", name, status, records_processed AS "rowsProcessed", message,
                       files_total AS "filesTotal", files_done AS "filesDone",
                       source_connection_id AS "sourceConnectionId", target_connection_id AS "targetConnectionId",
                       dataset_id AS "datasetId", policy_id AS "policyId", run_group_id AS "runGroupId",
                       manifest_json AS "manifestJson", created_at AS "createdAt", started_at AS "startedAt",
                       finished_at AS "finishedAt"
                  FROM mf_jobs WHERE execution_plan_id = ? ORDER BY id ASC
                """, planId);
        List<Map<String, Object>> attempts = new ArrayList<>();
        for (Map<String, Object> job : jobs) {
            Object runId = job.get("runId");
            String slice = "mainframe-" + Optional.ofNullable(num(job.get("datasetId")))
                    .map(String::valueOf).orElse("dataset") + "-source-"
                    + Optional.ofNullable(num(job.get("sourceConnectionId")))
                    .map(String::valueOf).orElse("default");
            job.put("engine", "MAINFRAME");
            job.put("runKey", executionRunKey("MAINFRAME", runId));
            job.put("applicationSlice", slice);
            job.put("applicationSliceLabel", job.get("name"));
            job.put("required", true);
            job.put("provisioningMode", "MASK");
            job.put("operationType", plan.get("operationType"));
            job.put("fieldActions", Map.of("configured", Map.of(), "default", "MASK", "mode", "MASK"));
            job.put("fieldRuleDefinitions", List.of());
            job.put("explicitFieldActionContract", false);
            job.put("validationRules", List.of("ROW_COUNT", "PRIVACY"));
            List<Map<String, Object>> files = rows("""
                    SELECT source_name AS "table", target_name AS "targetTable", status AS state,
                           record_count AS "rowsProcessed", message, ordinal
                      FROM mf_job_files WHERE job_id = ? ORDER BY ordinal, id
                    """, runId);
            if (!files.isEmpty()) job.put("tableStates", files);
            long processed = Optional.ofNullable(num(job.get("rowsProcessed"))).orElse(0L);
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("rowsRead", processed);
            metrics.put("rowsWritten", processed);
            metrics.put("nativeRowsRejected", 0L);
            metrics.put("filesTotal", Optional.ofNullable(num(job.get("filesTotal"))).orElse(0L));
            metrics.put("filesDone", Optional.ofNullable(num(job.get("filesDone"))).orElse(0L));
            job.put("executionMetrics", metrics);
            attempts.add(job);
        }
        return List.copyOf(attempts);
    }

    private static void addApplicationAttempt(List<Map<String, Object>> attempts,
                                              Map<String, Map<String, Object>> latestBySlice,
                                              Map<String, Object> attempt) {
        if (attempt == null || attempt.isEmpty()) return;
        String slice = blank(attempt.get("applicationSlice") == null
                ? null : String.valueOf(attempt.get("applicationSlice")));
        if (slice == null) slice = executionRunKey(String.valueOf(attempt.get("engine")), attempt.get("runId"));
        if (slice == null) return;
        attempt.put("applicationSlice", slice);
        attempts.add(attempt);
        latestBySlice.put(slice, attempt);
    }

    private static String executionRunKey(String engine, Object runId) {
        String id = blank(runId == null ? null : String.valueOf(runId));
        if (id == null) return null;
        return upperDefault(engine, "UNKNOWN") + ":" + id;
    }

    private static String applicationRunKey(Map<String, Object> application) {
        String explicit = blank(application.get("runKey") == null
                ? null : String.valueOf(application.get("runKey")));
        if (explicit != null) return explicit;
        Object runId = application.get("runId") == null ? application.get("jobId") : application.get("runId");
        return executionRunKey(String.valueOf(application.get("engine")), runId);
    }

    public Map<String, Object> retryExecution(Long planId, RetryRequest request) {
        Map<String, Object> current = executionStatus(planId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> latest = (List<Map<String, Object>>) current.getOrDefault("applications", List.of());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> attempts = (List<Map<String, Object>>) current.getOrDefault("applicationAttempts", List.of());
        Long requestedJobId = request == null ? null : request.jobId();
        String requestedSlice = blank(request == null ? null : request.applicationSlice());
        boolean resume = request != null && Boolean.TRUE.equals(request.resume());

        if (requestedJobId != null) {
            Map<String, Object> requestedAttempt = attempts.stream()
                    .filter(row -> Objects.equals(num(row.get("jobId")), requestedJobId))
                    .findFirst().orElseThrow(() -> ApiException.notFound(
                            "Provisioning job " + requestedJobId + " is not part of execution plan " + planId));
            String resolvedSlice = String.valueOf(requestedAttempt.get("applicationSlice"));
            requestedSlice = resolvedSlice;
            Map<String, Object> newest = latest.stream()
                    .filter(row -> resolvedSlice.equals(String.valueOf(row.get("applicationSlice"))))
                    .findFirst().orElse(requestedAttempt);
            if (!Objects.equals(num(newest.get("jobId")), requestedJobId)
                    && !retryableProvisionStatus(String.valueOf(newest.get("status")))) {
                Map<String, Object> noOp = new LinkedHashMap<>(current);
                noOp.put("retry", Map.of(
                        "submitted", false,
                        "idempotent", true,
                        "message", "A newer attempt already exists for application slice " + resolvedSlice,
                        "jobId", newest.get("jobId")));
                return noOp;
            }
        }

        final String sliceFilter = requestedSlice;
        final Long jobFilter = requestedJobId;
        List<Map<String, Object>> candidates = latest.stream()
                .filter(row -> "DATASCOPE".equalsIgnoreCase(String.valueOf(row.get("engine"))))
                .filter(row -> num(row.get("jobId")) != null)
                .filter(row -> jobFilter == null || Objects.equals(num(row.get("jobId")), jobFilter))
                .filter(row -> sliceFilter == null || sliceFilter.equals(String.valueOf(row.get("applicationSlice"))))
                .filter(row -> retryableProvisionStatus(String.valueOf(row.get("status"))))
                .toList();
        if (candidates.isEmpty()) {
            throw ApiException.conflict("No failed or canceled application attempt matches this retry request.");
        }

        List<Map<String, Object>> submitted = new ArrayList<>();
        for (Map<String, Object> candidate : candidates) {
            Long priorJobId = num(candidate.get("jobId"));
            ProvisionJobEntity next = resume ? provisioning.resume(priorJobId) : provisioning.retry(priorJobId);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("engine", "DATASCOPE");
            result.put("runId", next.getId());
            result.put("status", next.getStatus());
            result.put("approvalStatus", next.getApprovalStatus());
            result.put("retryOfJobId", priorJobId);
            result.put("resume", resume);
            result.put("applicationSlice", candidate.get("applicationSlice"));
            result.put("message", next.getMessage());
            Map<String, Object> retryEvidence = new LinkedHashMap<>();
            retryEvidence.put("retryOfJobId", priorJobId);
            retryEvidence.put("resume", resume);
            retryEvidence.put("applicationSlice", candidate.get("applicationSlice"));
            recordExecutionRun(num(current.get("entityId")), planId, "DATASCOPE", String.valueOf(next.getId()),
                    next.getStatus(), null, result, retryEvidence);
            submitted.add(result);
        }
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'RUNNING', updated_at = ? WHERE id = ?",
                ts(Instant.now()), planId);
        audit.log(currentUsername(), resume ? "BUSINESS_ENTITY_EXECUTION_RESUMED" : "BUSINESS_ENTITY_EXECUTION_RETRIED",
                "plan=" + planId + " attempts=" + submitted.size());
        executionLog(num(current.get("entityId")), planId, null, null, null,
                "COORDINATOR", null, null, resume ? "EXECUTION_RESUMED" : "EXECUTION_RETRIED",
                "INFO", "RUNNING", resume ? "Application execution resumed" : "Application retry submitted",
                null, Map.of("applicationCount", submitted.size(), "resume", resume));
        Map<String, Object> out = new LinkedHashMap<>(executionStatus(planId));
        out.put("retry", Map.of("submitted", true, "idempotent", false, "attempts", submitted));
        return out;
    }

    public Map<String, Object> reconcileExecution(Long planId) {
        Map<String, Object> status = executionStatus(planId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> applications = (List<Map<String, Object>>) status.getOrDefault("applications", List.of());
        if (applications.isEmpty()) throw ApiException.conflict("Launch the execution plan before reconciliation.");
        List<Map<String, Object>> failed = applications.stream()
                .filter(row -> !successfulExecutionStatus(String.valueOf(row.get("status"))))
                .toList();
        if (!failed.isEmpty()) {
            throw ApiException.conflict("Reconciliation requires every application run to complete successfully. "
                    + failed.size() + " application run(s) are incomplete or failed.");
        }
        long rowsProcessed = applications.stream().mapToLong(row -> Optional.ofNullable(num(row.get("rowsProcessed"))).orElse(0L)).sum();
        boolean hasOutputApplications = applications.stream().anyMatch(application ->
                !"DATABASE".equals(applicationTargetType(application)));
        List<Map<String, Object>> outputArtifacts = hasOutputApplications
                ? asMapList(executionArtifacts(planId).get("items")) : List.of();
        List<Map<String, Object>> applicationEvidence = new ArrayList<>();
        List<String> contractFailures = new ArrayList<>();
        List<Long> runJobIds = new ArrayList<>();
        List<String> runKeys = new ArrayList<>();
        for (Map<String, Object> application : applications) {
            Long jobId = num(application.get("jobId"));
            if (jobId != null) runJobIds.add(jobId);
            String runKey = applicationRunKey(application);
            if (runKey != null) runKeys.add(runKey);
            String runRef = runKey == null ? "application " + application.get("applicationSlice") : runKey;
            Map<String, Object> metrics = application.get("executionMetrics") instanceof Map<?, ?> raw
                    ? json.convertValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {})
                    : Map.of();
            long rowsRead = Optional.ofNullable(num(metrics.get("rowsRead"))).orElse(0L);
            long rowsWritten = Optional.ofNullable(num(metrics.get("rowsWritten"))).orElse(0L);
            long rejected = Optional.ofNullable(num(metrics.get("nativeRowsRejected"))).orElse(0L);
            String targetType = applicationTargetType(application);
            boolean outputTarget = !"DATABASE".equals(targetType);
            List<String> requestedRules = outputTarget
                    ? List.of("ROW_COUNT", "PRIVACY", "CHECKSUM") : asStringList(application.get("validationRules"));
            boolean tableEvidenceReported = application.get("tableStates") instanceof List<?>;
            List<String> incompleteTables = incompleteTableStates(application.get("tableStates"));
            Map<String, Object> outputArtifact = outputTarget
                    ? currentOutputArtifact(application, targetType, outputArtifacts) : Map.of();
            boolean outputEvidencePassed = !outputTarget || validOutputArtifact(targetType, application, outputArtifact);
            Long artifactRows = outputTarget ? num(outputArtifact.get("rowCount")) : null;
            boolean rowCountsMatch = outputTarget
                    ? outputEvidencePassed && artifactRows != null && artifactRows == rowsWritten
                    : rowsRead == 0 || rowsWritten == 0 || rowsRead == rowsWritten;
            boolean conflictFree = outputTarget || !hasConflictEvidence(application.get("conflictJson"));
            boolean privacyPassed = privacyContractPassed(application);
            String checksum = outputTarget ? blank(mapText(outputArtifact, "sha256"))
                    : blank(metrics.get("nativeEvidenceSha256") == null
                    ? null : String.valueOf(metrics.get("nativeEvidenceSha256")));
            boolean checksumPassed = checksum != null;

            Map<String, Object> app = new LinkedHashMap<>();
            app.put("jobId", jobId);
            app.put("engine", application.get("engine"));
            app.put("runId", application.get("runId"));
            app.put("runKey", runKey);
            app.put("applicationSlice", application.get("applicationSlice"));
            app.put("targetType", targetType);
            app.put("required", application.get("required"));
            app.put("status", application.get("status"));
            app.put("rowsProcessed", application.get("rowsProcessed"));
            app.put("rowsRead", rowsRead);
            app.put("rowsWritten", rowsWritten);
            app.put("nativeRowsRejected", rejected);
            app.put("tableEvidenceReported", tableEvidenceReported);
            app.put("incompleteTables", incompleteTables);
            app.put("loaderStrategy", metrics.get("loaderStrategy"));
            app.put("nativeEvidenceSha256", checksum);
            if (outputTarget) app.put("outputArtifact", outputArtifact);
            app.put("validationRules", requestedRules);
            app.put("validationResults", Map.of(
                    "ROW_COUNT", rowCountsMatch ? "PASSED" : "FAILED",
                    "REFERENTIAL_INTEGRITY", outputTarget ? "NOT_APPLICABLE"
                            : incompleteTables.isEmpty() && conflictFree ? "PASSED" : "FAILED",
                    "PRIVACY", privacyPassed ? "PASSED" : "FAILED",
                    "CHECKSUM", checksumPassed ? "PASSED" : "NOT_REPORTED"));
            applicationEvidence.add(app);

            if (outputTarget && !outputEvidencePassed) {
                contractFailures.add(runRef + " output artifact or delivery evidence is missing, expired, mismatched, or incomplete");
            }
            if (!outputTarget && requestedRules.contains("REFERENTIAL_INTEGRITY") && !incompleteTables.isEmpty()) {
                contractFailures.add(runRef + " incomplete tables " + incompleteTables);
            }
            if (requestedRules.contains("ROW_COUNT") && !rowCountsMatch) {
                contractFailures.add(outputTarget
                        ? runRef + " artifactRows=" + (artifactRows == null ? "missing" : artifactRows)
                        + " rowsWritten=" + rowsWritten
                        : runRef + " rowsRead=" + rowsRead + " rowsWritten=" + rowsWritten);
            }
            if (!outputTarget && rejected > 0) contractFailures.add(runRef + " rejected " + rejected + " row(s)");
            if (!outputTarget && requestedRules.contains("REFERENTIAL_INTEGRITY") && !conflictFree) {
                contractFailures.add(runRef + " reported a constraint conflict");
            }
            if (requestedRules.contains("PRIVACY") && !privacyPassed) {
                contractFailures.add(runRef + " has approved PII fields resolved as PASSTHROUGH without a masking policy");
            }
            if (requestedRules.contains("CHECKSUM") && !checksumPassed) {
                contractFailures.add(runRef + " requested CHECKSUM validation but produced no checksum evidence");
            }
        }
        Collections.sort(runJobIds);
        Collections.sort(runKeys);
        List<Map<String, Object>> contracts = new ArrayList<>();
        contracts.add(reconciliationContract("APPLICATION_COMPLETION", "PASSED", true,
                applications.size() + " latest required application attempt(s) completed."));
        contracts.add(reconciliationContract("TABLE_COMPLETION",
                contractFailures.stream().anyMatch(f -> f.contains("incomplete tables")) ? "FAILED" : "PASSED", true,
                "Every reported table state must be DONE/COMPLETED/SUCCESS."));
        contracts.add(reconciliationContract("ROW_COUNTS",
                contractFailures.stream().anyMatch(f -> f.contains("rowsRead=") || f.contains("artifactRows="))
                        ? "FAILED" : "PASSED", true,
                "Database read/write counters and output artifact/completed-row counters were compared when reported."));
        contracts.add(reconciliationContract("LOADER_REJECTS",
                contractFailures.stream().anyMatch(f -> f.contains("rejected")) ? "FAILED" : "PASSED", true,
                "Native loader reject counts must be zero."));
        contracts.add(reconciliationContract("CONSTRAINT_CONFLICTS",
                contractFailures.stream().anyMatch(f -> f.contains("constraint conflict")) ? "FAILED" : "PASSED", true,
                "Provisioning conflict evidence must be empty."));
        boolean privacyRequired = applicationEvidence.stream().anyMatch(app -> asStringList(app.get("validationRules")).contains("PRIVACY"));
        boolean checksumRequired = applicationEvidence.stream().anyMatch(app -> asStringList(app.get("validationRules")).contains("CHECKSUM"));
        contracts.add(reconciliationContract("PRIVACY",
                contractFailures.stream().anyMatch(f -> f.contains("approved PII")) ? "FAILED"
                        : privacyRequired ? "PASSED" : "NOT_APPLICABLE", privacyRequired,
                "Approved PII fields must resolve to MASK, GENERATE, LOOKUP, or SUPPRESS."));
        contracts.add(reconciliationContract("CHECKSUM",
                contractFailures.stream().anyMatch(f -> f.contains("CHECKSUM")) ? "FAILED"
                        : checksumRequired ? "PASSED" : "NOT_APPLICABLE", checksumRequired,
                 "A requested loader checksum must be retained as run evidence."));
        if (hasOutputApplications) {
            contracts.add(reconciliationContract("OUTPUT_ARTIFACT_OR_DELIVERY",
                    contractFailures.stream().anyMatch(f -> f.contains("output artifact or delivery"))
                            ? "FAILED" : "PASSED", true,
                    "Each file target must retain a current READY artifact; each HTTP API target must retain a complete delivery receipt."));
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("status", contractFailures.isEmpty() ? "PASSED" : "FAILED");
        evidence.put("applicationCount", applications.size());
        evidence.put("rowsProcessed", rowsProcessed);
        evidence.put("runJobIds", runJobIds);
        evidence.put("runKeys", runKeys);
        evidence.put("applications", applicationEvidence);
        evidence.put("contracts", contracts);
        evidence.put("referentialIntegrity", hasOutputApplications
                ? "DATABASE_TARGETS_VALIDATED; OUTPUT_RECEIVERS_SHARE_THE_GOVERNED_LOGICAL_GENERATION_GRAPH"
                : "VALIDATED_BY_PROVISIONING_CONSTRAINT_AND_TABLE_EVIDENCE");
        evidence.put("crossApplicationIdentity", applications.size() > 1
                ? "CONFIGURATION_RETAINED; VALUE_LEVEL_COMPARISON_REQUIRES_AN_EXPLICIT_VALIDATION_RULE"
                : "NOT_APPLICABLE");
        evidence.put("evidenceQuality", applicationEvidence.stream().allMatch(app -> Boolean.TRUE.equals(app.get("tableEvidenceReported")))
                ? "FULL" : "PARTIAL");
        evidence.put("failures", contractFailures);
        evidence.put("reconciledBy", currentUsername());
        evidence.put("reconciledAt", Instant.now().toString());
        String nextStatus = contractFailures.isEmpty() ? "RECONCILED" : "RECONCILIATION_FAILED";
        jdbc.update("UPDATE be_entity_execution_plans SET status = ?, reconciliation_json = ?, reconciled_at = ?, updated_at = ? WHERE id = ?",
                nextStatus, writeJson(evidence), ts(Instant.now()), ts(Instant.now()), planId);
        audit.log(currentUsername(), "BUSINESS_ENTITY_EXECUTION_RECONCILED", "plan=" + planId + " applications=" + applications.size());
        executionLog(num(status.get("entityId")), planId, null, null, null,
                "COORDINATOR", null, null, "RECONCILIATION_COMPLETED",
                contractFailures.isEmpty() ? "INFO" : "ERROR", nextStatus,
                contractFailures.isEmpty() ? "Execution reconciliation passed"
                        : "Execution reconciliation failed one or more required contracts",
                contractFailures.isEmpty() ? null : "RECONCILIATION_CONTRACT_FAILED",
                Map.of("applicationCount", applications.size(), "rowsProcessed", rowsProcessed));
        if (!contractFailures.isEmpty()) {
            throw ApiException.conflict("Reconciliation failed: " + String.join("; ", contractFailures));
        }
        return executionStatus(planId);
    }

    public Map<String, Object> certifyExecution(Long planId) {
        Map<String, Object> plan = getExecutionPlan(planId);
        Map<String, Object> reconciliation = readJsonObject(plan.get("reconciliationJson"));
        if (!"PASSED".equalsIgnoreCase(String.valueOf(reconciliation.get("status")))) {
            throw ApiException.conflict("Reconcile the completed application runs before certification.");
        }
        Map<String, Object> current = executionStatus(planId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> applications = (List<Map<String, Object>>) current.getOrDefault("applications", List.of());
        List<Long> currentJobIds = applications.stream().map(row -> num(row.get("jobId")))
                .filter(Objects::nonNull).sorted().toList();
        List<String> currentRunKeys = applications.stream().map(BusinessEntityEnterpriseService::applicationRunKey)
                .filter(Objects::nonNull).sorted().toList();
        boolean reconciliationHasRunKeys = reconciliation.get("runKeys") instanceof List<?>;
        boolean attemptsChanged = reconciliationHasRunKeys
                ? !currentRunKeys.equals(asSortedStringList(reconciliation.get("runKeys")))
                : !currentJobIds.equals(asLongList(reconciliation.get("runJobIds")));
        if (attemptsChanged) {
            throw ApiException.conflict("Application attempts changed after reconciliation. Reconcile the latest attempts before certification.");
        }
        List<Map<String, Object>> contracts = asMapList(reconciliation.get("contracts"));
        List<String> failedContracts = contracts.stream()
                .filter(contract -> Boolean.TRUE.equals(contract.get("required")))
                .filter(contract -> !"PASSED".equalsIgnoreCase(String.valueOf(contract.get("status"))))
                .map(contract -> String.valueOf(contract.get("name"))).toList();
        if (!failedContracts.isEmpty()) {
            throw ApiException.conflict("Required reconciliation contracts did not pass: " + failedContracts);
        }
        Map<String, Object> certificate = new LinkedHashMap<>();
        certificate.put("status", "CERTIFIED");
        certificate.put("planId", planId);
        certificate.put("entityId", plan.get("entityId"));
        certificate.put("certifiedBy", currentUsername());
        certificate.put("certifiedAt", Instant.now().toString());
        certificate.put("runJobIds", currentJobIds);
        certificate.put("runKeys", currentRunKeys);
        certificate.put("reconciliationContracts", contracts);
        certificate.put("reconciliationEvidenceQuality", reconciliation.get("evidenceQuality"));
        certificate.put("evidence", List.of("latest application attempts completed", "required reconciliation contracts passed",
                "table and row evidence retained", "loader rejects and conflicts checked"));
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'CERTIFIED', certification_json = ?, certified_at = ?, updated_at = ? WHERE id = ?",
                writeJson(certificate), ts(Instant.now()), ts(Instant.now()), planId);
        audit.log(currentUsername(), "BUSINESS_ENTITY_EXECUTION_CERTIFIED", "plan=" + planId);
        executionLog(num(plan.get("entityId")), planId, null, null, null,
                "COORDINATOR", null, null, "EXECUTION_CERTIFIED", "INFO", "CERTIFIED",
                "Execution release certified", null, Map.of("applicationCount", applications.size()));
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
                        request.targetDataSourceId(), blank(request.targetSchema()), deleteExistingByKey,
                        num(readJsonObject(plan.get("planJson")).get("environmentId"))));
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
        rejectGenericRequirementPlanAccess(plan);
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
        List<DataScopeFanOutSlice> slices = dataScopeFanOutPlan(
                detail, request, true, canonicalOperation(String.valueOf(plan.get("operationType"))));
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
        // Build every application's job spec first, then coordinate keys across the linked applications. Both
        // steps can refuse the launch; nothing has been submitted at that point.
        List<Map<String, Object>> specs = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            specs.add(dataScopeSliceSpec(detail, plan, request, slices.get(i), fanOutId, i + 1, slices.size()));
        }
        CrossApplicationKeyCoordinator.Outcome coordination = coordinateApplicationKeys(plan, slices, specs);
        if (coordination.mode() != CrossApplicationKeyCoordinator.Mode.NOT_APPLICABLE) {
            result.put("keyCoordination", coordination.evidence());
            Long entityId = detail.entity().getId();
            executionLog(entityId, num(plan.get("id")), null, "DATASCOPE_FANOUT", fanOutId, "COORDINATOR", null, null,
                    "KEY_MANIFEST_FROZEN", "INFO", "LAUNCHING",
                    coordination.mode() == CrossApplicationKeyCoordinator.Mode.KEYS
                            ? "Root keys selected once and frozen for " + slices.size() + " linked application(s)"
                            : "Linked key columns share one masking salt across " + slices.size() + " application(s)",
                    null, Map.of("mode", coordination.mode().name(),
                            "manifestId", coordination.manifestId() == null ? "" : coordination.manifestId()));
            audit.log("system", "BUSINESS_ENTITY_KEY_MANIFEST_FROZEN", "plan=" + plan.get("id")
                    + " mode=" + coordination.mode() + " manifest=" + coordination.manifestId());
        }
        try {
            for (int i = 0; i < slices.size(); i++) {
                childRuns.add(submitDataScopeSlice(detail, plan, request, slices.get(i), specs.get(i),
                        fanOutId, i + 1, slices.size(), "DATASCOPE"));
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
            List<Map<String, Object>> compensation = new ArrayList<>();
            ListIterator<Map<String, Object>> attempts = childRuns.listIterator(childRuns.size());
            while (attempts.hasPrevious()) {
                Map<String, Object> child = attempts.previous();
                Long jobId = num(child.get("runId"));
                if (jobId == null) continue;
                Map<String, Object> action = new LinkedHashMap<>();
                action.put("jobId", jobId);
                try {
                    ProvisionJobEntity canceled = provisioning.cancel(jobId);
                    action.put("status", canceled.getStatus());
                    action.put("compensated", Set.of("CANCELED", "CANCEL_REQUESTED").contains(
                            upperDefault(canceled.getStatus(), "UNKNOWN")));
                } catch (RuntimeException compensationFailure) {
                    action.put("status", "COMPENSATION_FAILED");
                    action.put("compensated", false);
                    action.put("error", compensationFailure.getMessage());
                }
                compensation.add(action);
            }
            result.put("runs", childRuns);
            result.put("compensation", compensation);
            result.put("recoveryRequired", compensation.stream().anyMatch(action -> !Boolean.TRUE.equals(action.get("compensated"))));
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
        Map<String, Object> spec = dataScopeSliceSpec(detail, plan, request, slice, fanOutId, sliceNo, sliceCount);
        return submitDataScopeSlice(detail, plan, request, slice, spec, fanOutId, sliceNo, sliceCount, engineName);
    }

    /**
     * Coordinate keys across the relational applications of a fan-out launch. Applies only when the frozen plan
     * carries a published architecture with enabled relationships between different applications; otherwise
     * every application keeps its own DataScope selection (single-application and legacy entities).
     */
    private CrossApplicationKeyCoordinator.Outcome coordinateApplicationKeys(Map<String, Object> plan,
                                                                            List<DataScopeFanOutSlice> slices,
                                                                            List<Map<String, Object>> specs) {
        CrossApplicationKeyCoordinator.Outcome none =
                new CrossApplicationKeyCoordinator.Outcome(CrossApplicationKeyCoordinator.Mode.NOT_APPLICABLE, null, Map.of());
        Map<String, Object> frozenPlan = readJsonObject(plan.get("planJson"));
        if (!Boolean.TRUE.equals(frozenPlan.get("architectureConfigured")) || slices.size() < 2) return none;
        String rootApp = frozenPlan.get("architectureRoot") instanceof Map<?, ?> root && root.get("sliceId") != null
                ? blank(String.valueOf(root.get("sliceId"))) : null;
        List<CrossApplicationTopology.Link> links =
                CrossApplicationTopology.linksFromMaps(asMapList(frozenPlan.get("relationships")));
        Map<String, String> appToUnit = new LinkedHashMap<>();
        List<CrossApplicationKeyCoordinator.Unit> units = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            DataScopeFanOutSlice slice = slices.get(i);
            for (BusinessEntityMemberEntity member : slice.members()) {
                String app = blank(member.getApplicationId());
                if (app != null) appToUnit.putIfAbsent(app, slice.sliceKey());
            }
            units.add(new CrossApplicationKeyCoordinator.Unit(slice.sliceKey(), slice.dataset().getId(), slice.label(),
                    specs.get(i), "IN_PLACE".equals(slice.loadAction())));
        }
        if (rootApp == null || appToUnit.isEmpty()) return none;
        List<CrossApplicationTopology.Link> active = links.stream().filter(link -> {
            String parent = link.parentApp() == null ? null : appToUnit.get(link.parentApp());
            String child = link.childApp() == null ? null : appToUnit.get(link.childApp());
            return parent != null && child != null && !parent.equals(child);
        }).toList();
        if (active.isEmpty()) {
            if (new HashSet<>(appToUnit.values()).size() > 1) {
                throw ApiException.conflict(slices.size() + " applications run in this plan but no enabled "
                        + "relationship links them, so each would select its own unrelated records. Link the "
                        + "applications to the root entity, or run them as separate plans. Nothing was submitted.");
            }
            return none;
        }
        if (keyCoordinator == null) {
            throw ApiException.conflict("This entity links several applications, but cross-application key "
                    + "coordination is not available on this server. The launch was stopped before any application ran.");
        }
        return keyCoordinator.coordinate(rootApp, appToUnit, units, links, asMapList(frozenPlan.get("fieldRules")));
    }

    private Map<String, Object> dataScopeSliceSpec(BusinessEntityService.BusinessEntityDetail detail,
                                                   Map<String, Object> plan,
                                                   LaunchRequest request,
                                                   DataScopeFanOutSlice slice,
                                                   String fanOutId,
                                                   int sliceNo,
                                                   int sliceCount) {
        DataSetDefinitionEntity def = slice.dataset();
        NativeLoadStrategy strategy = slice.strategy();
        Map<String, Object> frozenPlan = readJsonObject(plan.get("planJson"));
        boolean requirementFulfillment = frozenPlan.get("requirementContract") instanceof Map<?, ?>;
        boolean requirementRootSlice = requirementFulfillment
                && sliceContainsArchitectureRoot(slice, frozenPlan.get("architectureRoot"));
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("driverTable", blankToDefault(def.getDriverTable(), detail.entity().getRootTable()));
        String requestFilter = request == null ? null : request.filter();
        spec.put("filter", requirementFulfillment
                ? andFilters(def.getDriverFilter(), requirementRootSlice ? requestFilter : null)
                : blankToDefault(requestFilter, def.getDriverFilter()));
        spec.put("maxDriverRows", request == null || request.maxRows() == null ? 0 : Math.max(0, request.maxRows()));
        if (requirementRootSlice) spec.put("requireExactRootRows", true);
        if (requirementFulfillment) spec.put("requireCompleteTraversal", true);
        spec.put("requirementRootSlice", requirementRootSlice);
        spec.put("sourceSchema", def.getSchemaName());
        spec.put("targetSchema", slice.targetSchema());
        spec.put("maskingSeed", blankToDefault(request == null ? null : request.maskingSeed(),
                request == null || request.seed() == null ? null : String.valueOf(request.seed())));
        spec.put("loadAction", slice.loadAction());
        if ("IN_PLACE".equals(slice.loadAction())) {
            if (!slice.confirmInPlaceSubsetDelete()) {
                throw ApiException.conflict("The approved in-place route is missing its explicit destructive "
                        + "subset confirmation. Build and approve a new execution plan.");
            }
            spec.put("confirmInPlaceSubsetDelete", true);
        }
        String dataScopePrep = slice.targetPrep();
        if ("TRUNCATE_CASCADE".equals(dataScopePrep)) dataScopePrep = "TRUNCATE";
        spec.put("targetPrep", dataScopePrep);
        spec.put("batchSize", slice.batchSize() == null || slice.batchSize() <= 0
                ? ("POSTGRES_COPY".equals(strategy.strategy()) ? 50000 : 10000)
                : slice.batchSize());
        spec.put("businessEntityId", detail.entity().getId());
        spec.put("executionPlanId", plan.get("id"));
        if(frozenPlan.get("environmentId")!=null) {
            spec.put("environmentId",frozenPlan.get("environmentId"));
            spec.put("environmentRevision",frozenPlan.get("environmentRevision"));
        }
        spec.put("applicationSlice", slice.sliceKey());
        spec.put("applicationSliceLabel", slice.label());
        spec.put("applicationSliceNo", sliceNo);
        spec.put("applicationSliceCount", sliceCount);
        spec.put("required", slice.required());
        spec.put("applicationSliceMembers", slice.members().stream().map(this::memberPlan).toList());
        String operationType = canonicalOperation(String.valueOf(plan.get("operationType")));
        spec.put("operationType", operationType);
        spec.put("provisioningMode", frozenPlan.getOrDefault("provisioningMode", provisioningMode(operationType)));
        spec.put("defaultFieldAction", "PASSTHROUGH");
        spec.put("architectureVersionNo", frozenPlan.get("architectureVersionNo"));
        spec.put("explicitFieldActionContract", Boolean.TRUE.equals(frozenPlan.get("architectureConfigured")));
        spec.put("executionOrder", frozenPlan.getOrDefault("executionOrder", List.of()));
        spec.put("relationships", frozenPlan.getOrDefault("relationships", List.of()));
        spec.put("fieldRules", rulesForSlice(frozenPlan.get("fieldRules"), slice));
        spec.put("tablePlans", rulesForSlice(frozenPlan.get("tablePlans"), slice));
        List<Map<String, Object>> tableCriteria = new ArrayList<>(compiledTableCriteria(slice));
        if (requirementFulfillment) {
            for (Map<String, Object> criterion : asMapList(frozenPlan.get("requestTableCriteria"))) {
                Long datasetId = num(criterion.get("datasetId"));
                if (datasetId != null && !Objects.equals(datasetId, def.getId())) continue;
                Map<String, Object> approvedCriterion = new LinkedHashMap<>(criterion);
                // This origin comes from the frozen approved contract, not a caller-supplied label.
                approvedCriterion.put("source", "APPROVED_REQUIREMENT");
                tableCriteria.add(approvedCriterion);
            }
        }
        spec.put("tableCriteria", mergeTableCriteria(tableCriteria));
        spec.put("targetTableMappings", slice.targetTableMappings());
        spec.put("targetColumnMappings", slice.targetColumnMappings());
        spec.put("validationRules", slice.validationRules());
        if (fanOutId != null) spec.put("fanOutRunId", fanOutId);
        spec.put("requestedLoaderStrategy", blankToDefault(slice.requestedLoaderStrategy(), "AUTO"));
        String nativeLoadMode = upperDefault(slice.requestedLoaderStrategy(), "AUTO");
        spec.put("nativeLoadMode", Set.of("AUTO", "NATIVE", "JDBC").contains(nativeLoadMode)
                ? nativeLoadMode : "AUTO");
        spec.put("loaderStrategy", resolvedLoaderStrategy(slice.requestedLoaderStrategy(), strategy));
        spec.put("effectiveLoaderStrategy", resolvedLoaderStrategy(slice.requestedLoaderStrategy(), strategy));
        spec.put("nativeLoader", loaders.asMap(strategy));
        if (!"DATABASE".equals(slice.targetType())) {
            spec.put("outputTargetType", slice.targetType());
            spec.put("outputConfiguration", slice.outputConfiguration());
        }
        return spec;
    }

    private Map<String, Object> submitDataScopeSlice(BusinessEntityService.BusinessEntityDetail detail,
                                                     Map<String, Object> plan,
                                                     LaunchRequest request,
                                                     DataScopeFanOutSlice slice,
                                                     Map<String, Object> spec,
                                                     String fanOutId,
                                                     int sliceNo,
                                                     int sliceCount,
                                                     String engineName) {
        DataSetDefinitionEntity def = slice.dataset();
        DataSourceEntity target = slice.target();
        NativeLoadStrategy strategy = slice.strategy();
        Map<String, Object> frozenPlan = readJsonObject(plan.get("planJson"));
        boolean requirementFulfillment = frozenPlan.get("requirementContract") instanceof Map<?, ?>;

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

        ProvisioningService.ApprovalEvidence frozenApproval = requirementFulfillment
                ? approvalEvidence(frozenPlan.get("approvalEvidence")) : null;
        ProvisionJobEntity submitted = frozenApproval == null
                ? provisioning.submit(job)
                : provisioning.submitWithApprovalEvidence(job, frozenApproval);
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
        result.put("targetDataSourceName", target == null ? slice.targetType() + " artifact" : target.getName());
        result.put("targetType", slice.targetType());
        result.put("loaderStrategy", loaders.asMap(strategy));
        recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "DATASCOPE",
                submitted.getId() == null ? null : String.valueOf(submitted.getId()), submitted.getStatus(),
                request, result, strategy);
        jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?", ts(Instant.now()), plan.get("id"));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_LAUNCH",
                "plan=" + plan.get("id") + " engine=DATASCOPE slice=" + slice.sliceKey() + " run=" + submitted.getId());
        return result;
    }

    private Map<String, Object> launchArchitectureSyntheticPlan(BusinessEntityService.BusinessEntityDetail detail,
                                                                Map<String, Object> plan,
                                                                LaunchRequest request) {
        Map<String, Object> frozenPlan = readJsonObject(plan.get("planJson"));
        if (!Boolean.TRUE.equals(frozenPlan.get("architectureConfigured"))) {
            throw ApiException.bad("Synthetic generation requires a published Entity Architecture mapping.");
        }
        Long frozenRows = firstNonNull(num(frozenPlan.get("generationRowsPerTable")), num(frozenPlan.get("maxRows")));
        if (frozenRows == null || frozenRows < 1) {
            throw ApiException.bad("Build a new synthetic execution plan with a positive exact row count.");
        }
        String datasetMode = upperDefault(mapText(frozenPlan, "generationDatasetMode"), "FRESH");
        Long frozenSeed = num(frozenPlan.get("generationSeed"));
        long seed = frozenSeed == null
                ? stableSeed(detail.entity().getName(), num(plan.get("id"))) : frozenSeed;
        if (request != null && request.seed() != null && request.seed().longValue() != seed) {
            throw ApiException.conflict("The generated dataset identity is frozen in the approved execution plan. "
                    + "Build a new plan to choose fresh records or reuse an earlier release.");
        }
        String generationInstanceId = firstNonNull(blank(mapText(frozenPlan, "generationInstanceId")),
                "legacy-plan-" + plan.get("id"));
        String referenceInstant = firstNonNull(blank(mapText(frozenPlan, "generationReferenceInstant")),
                Instant.now().toString());
        ArchitectureSyntheticManifest manifest = compileArchitectureSyntheticManifest(frozenPlan, frozenRows);
        String engineDatasetMode = datasetMode;
        if ("REUSE_SAME".equals(datasetMode)) {
            String sourceRunId = required(mapText(frozenPlan, "reuseGenerationRunId"), "Reusable generation run");
            SyntheticGenService.GenPlan reusable = reusableSyntheticPlan(sourceRunId);
            assertReusableManifest(manifest, reusable, sourceRunId);
            assertReusableTargetWriteSafety(reusable, manifest.targets());
            manifest = new ArchitectureSyntheticManifest(List.copyOf(reusable.tables()), manifest.targets(),
                    manifest.targetEvidence(), manifest.rowsPerTable());
        } else if ("FRESH".equals(datasetMode)) {
            RetainedGenerationPlan retained = retainedGenerationPlan(num(plan.get("id")));
            if (retained != null) {
                assertReusableGeneratorPlan(json.valueToTree(retained.plan()), retained.runId());
                assertReusableManifest(manifest, retained.plan(), retained.runId());
                if (retained.plan().seed() != null && retained.plan().seed().longValue() != seed) {
                    throw ApiException.conflict("The retained generation artifact for this execution plan has a different "
                            + "seed. Build a new plan rather than replaying an inconsistent dataset.");
                }
                manifest = new ArchitectureSyntheticManifest(List.copyOf(retained.plan().tables()), manifest.targets(),
                        manifest.targetEvidence(), manifest.rowsPerTable());
                // Internal mode: the first launch already resolved append-safe sequence offsets. Preserve those
                // exact offsets instead of running MAX reservation again during an explicit governed retry.
                engineDatasetMode = "RETRY_SAME";
            }
        }
        if ("XLSX".equals(mapText(frozenPlan, "reviewedGenerationOutput"))) {
            manifest = withReviewedGenerationWorkbooks(manifest,
                    required(mapText(frozenPlan, "reviewedGenerationRequestId"), "Reviewed generation request"));
        }
        String requestedExecutionMode = upperDefault(request == null ? null : request.executionMode(), "SINGLE");
        if (!"SINGLE".equals(requestedExecutionMode)) {
            throw ApiException.bad("Exact Entity Architecture generation requires SINGLE execution mode so every "
                    + "application target receives the same governed logical rows. Build a separate synthetic job "
                    + "for partitioned execution.");
        }
        long logicalRows = manifest.tables().stream().mapToLong(SyntheticGenService.GenTable::rowCount).sum();
        if (manifest.targets().size() > 1
                && logicalRows > ARCHITECTURE_SHARED_GENERATION_MAX_LOGICAL_ROWS) {
            throw ApiException.bad("Exact multi-target Entity Architecture generation is limited to "
                    + ARCHITECTURE_SHARED_GENERATION_MAX_LOGICAL_ROWS
                    + " logical rows while shared application identities use the in-memory projection path. "
                    + "This plan requests " + logicalRows + " logical rows across " + manifest.tables().size()
                    + " logical table(s). Reduce the reviewed table counts or run a single-target synthetic plan.");
        }

        SyntheticGenService.GenPlan generationPlan = new SyntheticGenService.GenPlan(
                safe(detail.entity().getName()) + "-architecture-plan-" + plan.get("id"),
                manifest.tables(), seed, "DB",
                null, null, false, false, null,
                "REPLACE", "NONE", List.of(),
                 5000, 0, false, 1000, false,
                 "SINGLE",
                 null, null, manifest.targets(), engineDatasetMode, generationInstanceId, referenceInstant);

        Map<String, Object> started = synthetic.startGenerateForExecution(generationPlan,
                detail.entity().getId(), num(plan.get("id")), "architecture-synthetic",
                safe(detail.entity().getName()));
        String runId = String.valueOf(started.getOrDefault("id", started.getOrDefault("runId", "")));
        Map<String, Object> result = new LinkedHashMap<>(started);
        result.put("engine", "SYNTHETIC");
        result.put("runId", runId);
        result.put("applicationSlice", "architecture-synthetic");
        result.put("applicationSliceLabel", detail.entity().getName());
        result.put("applicationTargets", manifest.targetEvidence());
        result.put("rowsPerTable", manifest.rowsPerTable());
        result.put("plannedTables", manifest.tables().size());
        result.put("plannedRows", logicalRows);
        result.put("generationDatasetMode", datasetMode);
        result.put("generationInstanceId", generationInstanceId);
        if ("REUSE_SAME".equals(datasetMode)) {
            result.put("reusedFromPlanId", frozenPlan.get("reuseGenerationPlanId"));
            result.put("reusedFromRunId", frozenPlan.get("reuseGenerationRunId"));
        }
        result.put("sourceIndependent", true);
        long databaseTargets = manifest.targets().stream().filter(target ->
                "DATABASE".equalsIgnoreCase(blankToDefault(target.targetType(), "DATABASE"))).count();
        result.put("message", "Submitted architecture generation for " + manifest.rowsPerTable()
                + " root record(s) and " + logicalRows + " logical rows across "
                + databaseTargets + " application target(s).");
        recordExecutionRun(detail.entity().getId(), num(plan.get("id")), "SYNTHETIC",
                runId.isBlank() ? null : runId, String.valueOf(started.getOrDefault("status", "PENDING")),
                request, result, Map.of(
                        "mode", "ARCHITECTURE_EXACT_GENERATION",
                        "sourceIndependent", true,
                        "generationDatasetMode", datasetMode,
                        "generationInstanceId", generationInstanceId,
                        "rowsPerTable", manifest.rowsPerTable(),
                        "targetCount", manifest.targets().size()));
        jdbc.update("UPDATE be_entity_execution_plans SET updated_at = ? WHERE id = ?", ts(Instant.now()), plan.get("id"));
        audit.log("system", "BUSINESS_ENTITY_EXECUTION_PLAN_LAUNCH",
                "plan=" + plan.get("id") + " engine=SYNTHETIC architecture=true run=" + runId
                        + " rowsPerTable=" + manifest.rowsPerTable());
        return result;
    }

    private SyntheticGenService.GenPlan reusableSyntheticPlan(String runId) {
        String planJson = jdbc.query("""
                        SELECT plan_json FROM synthetic_generation_jobs
                         WHERE id = ? AND UPPER(status) = 'COMPLETED'
                        """,
                (rs, rowNum) -> rs.getString(1), runId).stream().findFirst().orElseThrow(() ->
                ApiException.conflict("Reusable synthetic run " + runId + " is no longer available or did not complete."));
        try {
            return json.readValue(planJson, SyntheticGenService.GenPlan.class);
        } catch (Exception e) {
            throw ApiException.conflict("Reusable synthetic run " + runId
                    + " has an incompatible generation artifact. Build a fresh plan instead.");
        }
    }

    private RetainedGenerationPlan retainedGenerationPlan(Long executionPlanId) {
        if (executionPlanId == null) return null;
        List<Map<String, Object>> retained = rows("""
                SELECT r.engine_run_id AS "runId", j.status, j.plan_json AS "planJson"
                  FROM be_execution_plan_runs r
                  JOIN synthetic_generation_jobs j ON j.id = r.engine_run_id
                 WHERE r.execution_plan_id = ? AND UPPER(r.engine) = 'SYNTHETIC'
                   AND j.plan_json IS NOT NULL
                 ORDER BY r.created_at DESC, r.id DESC
                """, executionPlanId);
        if (retained.isEmpty()) return null;
        Map<String, Object> row = retained.get(0);
        String runId = required(String.valueOf(row.get("runId")), "Retained synthetic run");
        try {
            SyntheticGenService.GenPlan retainedPlan = json.readValue(
                    String.valueOf(row.get("planJson")), SyntheticGenService.GenPlan.class);
            return new RetainedGenerationPlan(runId, upperDefault(String.valueOf(row.get("status")), "UNKNOWN"),
                    retainedPlan);
        } catch (Exception e) {
            throw ApiException.conflict("Synthetic run " + runId
                    + " has an incompatible retained generation artifact. Build a new plan instead.");
        }
    }

    private static void assertReusableManifest(ArchitectureSyntheticManifest current,
                                               SyntheticGenService.GenPlan reusable,
                                               String runId) {
        if (reusable == null || reusable.tables() == null || reusable.tables().isEmpty()) {
            throw ApiException.conflict("Reusable synthetic run " + runId + " has no retained logical rows contract.");
        }
        Map<String, SyntheticGenService.GenTable> currentTables = current.tables().stream().collect(Collectors.toMap(
                table -> table.name().toLowerCase(Locale.ROOT), table -> table));
        Map<String, SyntheticGenService.GenTable> reusableTables = reusable.tables().stream().collect(Collectors.toMap(
                table -> table.name().toLowerCase(Locale.ROOT), table -> table));
        if (!currentTables.keySet().equals(reusableTables.keySet())) {
            throw ApiException.conflict("Reusable synthetic run " + runId
                    + " does not match the current logical table contract.");
        }
        for (Map.Entry<String, SyntheticGenService.GenTable> entry : currentTables.entrySet()) {
            SyntheticGenService.GenTable source = reusableTables.get(entry.getKey());
            if (!Objects.equals(entry.getValue().rowCount(), source.rowCount())
                    || !columnNames(entry.getValue()).equals(columnNames(source))) {
                throw ApiException.conflict("Reusable synthetic run " + runId
                        + " does not match the current row or column contract for " + entry.getValue().name() + ".");
            }
        }
    }

    private static void assertReusableTargetWriteSafety(SyntheticGenService.GenPlan reusable,
                                                        List<SyntheticGenService.TargetSystem> requestedTargets) {
        Set<String> priorTargets = Optional.ofNullable(reusable.targetSystems()).orElse(List.of()).stream()
                .filter(BusinessEntityEnterpriseService::syntheticDatabaseTarget)
                .map(BusinessEntityEnterpriseService::syntheticTargetIdentity)
                .collect(Collectors.toSet());
        for (SyntheticGenService.TargetSystem target : Optional.ofNullable(requestedTargets).orElse(List.of())) {
            if (!syntheticDatabaseTarget(target)) continue;
            String loadAction = upperDefault(target.loadAction(), "INSERT");
            String targetPrep = upperDefault(target.targetPrep(), "NONE");
            if ("INSERT".equals(loadAction) && "NONE".equals(targetPrep)
                    && priorTargets.contains(syntheticTargetIdentity(target))) {
                throw ApiException.conflict("The selected generated dataset already loaded into "
                        + target.name() + ". Reusing it with INSERT would duplicate the same identities. "
                        + "Choose a different/empty target, INSERT_UPDATE, or Replace with target preparation.");
            }
        }
    }

    private static String syntheticTargetIdentity(SyntheticGenService.TargetSystem target) {
        if (target == null) return "";
        return String.valueOf(target.targetDataSourceId()) + "|"
                + safe(target.targetSchema()).toLowerCase(Locale.ROOT);
    }

    private static boolean syntheticDatabaseTarget(SyntheticGenService.TargetSystem target) {
        return target == null || target.targetType() == null || target.targetType().isBlank()
                || "DATABASE".equalsIgnoreCase(target.targetType());
    }

    private static Set<String> columnNames(SyntheticGenService.GenTable table) {
        return Optional.ofNullable(table.columns()).orElse(List.of()).stream()
                .map(SyntheticGenService.GenColumn::name)
                .filter(Objects::nonNull)
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Compiles a published architecture into one logical deterministic dataset and a physical projection per
     * application. Cross-application SAME_AS table pairs become one logical row cohort, so shared business keys
     * and attributes are generated once and rendered into every participating target.
     */
    private ArchitectureSyntheticManifest compileArchitectureSyntheticManifest(Map<String, Object> frozenPlan,
                                                                                 long rowsPerTable) {
        if (rowsPerTable < 1) throw ApiException.bad("Synthetic rows per table must be at least 1.");
        Map<String, Long> requestedRows = new LinkedHashMap<>();
        if (frozenPlan.get("generationTableRows") instanceof Map<?, ?> rawCounts) {
            rawCounts.forEach((key, value) -> {
                Long count = num(value);
                if (count == null || count < 1 || count > 50_000)
                    throw ApiException.bad("Invalid reviewed generation count for " + key);
                requestedRows.put(String.valueOf(key).toLowerCase(Locale.ROOT), count);
            });
        }
        List<Map<String, Object>> members = asMapList(frozenPlan.get("members")).stream()
                .filter(member -> !Boolean.FALSE.equals(member.get("includeInSynthetic")))
                .toList();
        List<Map<String, Object>> relationships = asMapList(frozenPlan.get("relationships")).stream()
                .filter(BusinessEntityEnterpriseService::activeArchitectureRelationship)
                .toList();
        List<Map<String, Object>> rules = asMapList(frozenPlan.get("fieldRules")).stream()
                .filter(rule -> blank(mapText(rule, "fieldPath")) == null)
                .toList();
        if (members.isEmpty()) throw ApiException.bad("The published architecture has no tables enabled for synthetic generation.");
        if (rules.isEmpty()) throw ApiException.bad("The published architecture has no scalar column generation mappings.");

        Map<String, Map<String, Object>> memberByTable = new LinkedHashMap<>();
        Map<Long, String> applicationByMemberId = new LinkedHashMap<>();
        DisjointSet tableSets = new DisjointSet();
        for (Map<String, Object> member : members) {
            String application = required(mapText(member, "applicationId"), "Architecture application id");
            String table = required(mapText(member, "table"), "Architecture table name");
            String key = architectureTableKey(application, table);
            if (memberByTable.putIfAbsent(key, member) != null) {
                throw ApiException.bad("Published architecture contains the same application table more than once: "
                        + application + "." + table);
            }
            tableSets.add(key);
            Long memberId = num(member.get("memberId"));
            if (memberId != null) applicationByMemberId.put(memberId, application);
        }

        for (Map<String, Object> relationship : relationships) {
            String parentTable = architectureTableKey(mapText(relationship, "parentSliceId"), mapText(relationship, "parentTable"));
            String childTable = architectureTableKey(mapText(relationship, "childSliceId"), mapText(relationship, "childTable"));
            assertSyntheticRelationshipTable(memberByTable, parentTable, relationship);
            assertSyntheticRelationshipTable(memberByTable, childTable, relationship);
            if ("SAME_AS".equals(upperDefault(mapText(relationship, "kind"), "PARENT_CHILD"))) {
                tableSets.union(parentTable, childTable);
            }
        }
        Map<String, Long> logicalRows = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : memberByTable.entrySet()) {
            Map<String, Object> member = entry.getValue();
            String key = generationTableKey(mapText(member, "applicationId"), mapText(member, "table"));
            long count = requestedRows.getOrDefault(key, rowsPerTable);
            String logicalRoot = tableSets.root(entry.getKey());
            Long prior = logicalRows.putIfAbsent(logicalRoot, count);
            if (prior != null && prior != count)
                throw ApiException.bad("SAME_AS tables must use the same reviewed row count: " + key);
        }

        Map<String, List<Map<String, Object>>> rulesByPhysicalColumn = new LinkedHashMap<>();
        DisjointSet columnSets = new DisjointSet();
        for (Map<String, Object> rule : rules) {
            String tableKey = architectureTableKey(mapText(rule, "sliceId"), mapText(rule, "table"));
            if (!memberByTable.containsKey(tableKey)) continue;
            String column = required(mapText(rule, "column"), "Architecture generation column");
            String columnKey = architectureColumnKey(tableKey, column);
            columnSets.add(columnKey);
            rulesByPhysicalColumn.computeIfAbsent(columnKey, ignored -> new ArrayList<>()).add(rule);
        }

        // SAME_AS endpoints represent the same logical value, even when the physical column names differ.
        for (Map<String, Object> relationship : relationships) {
            if (!"SAME_AS".equals(upperDefault(mapText(relationship, "kind"), "PARENT_CHILD"))) continue;
            String parentTable = architectureTableKey(mapText(relationship, "parentSliceId"), mapText(relationship, "parentTable"));
            String childTable = architectureTableKey(mapText(relationship, "childSliceId"), mapText(relationship, "childTable"));
            String parentColumn = architectureColumnKey(parentTable, required(mapText(relationship, "parentColumn"), "SAME_AS parent column"));
            String childColumn = architectureColumnKey(childTable, required(mapText(relationship, "childColumn"), "SAME_AS child column"));
            assertSyntheticMappedColumn(rulesByPhysicalColumn, parentColumn, relationship);
            assertSyntheticMappedColumn(rulesByPhysicalColumn, childColumn, relationship);
            columnSets.union(parentColumn, childColumn);
        }

        // Fields that share a governed dependency domain inside a merged row cohort are generated once.
        Map<String, String> firstColumnByDomain = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : rulesByPhysicalColumn.entrySet()) {
            Map<String, Object> rule = entry.getValue().get(0);
            String domain = blank(mapText(rule, "dependencyGroup"));
            if (domain == null) continue;
            String tableRoot = tableSets.root(physicalTableKeyFromColumn(entry.getKey()));
            String domainKey = tableRoot + "\u001f" + domain.toLowerCase(Locale.ROOT);
            String prior = firstColumnByDomain.putIfAbsent(domainKey, entry.getKey());
            if (prior != null) columnSets.union(prior, entry.getKey());
        }

        Map<String, String> logicalTableNames = new LinkedHashMap<>();
        memberByTable.keySet().stream().map(tableSets::root).distinct().sorted().forEach(root ->
                logicalTableNames.put(root, syntheticIdentifier("ea_table", root)));

        Map<String, List<Map<String, Object>>> rulesByLogicalColumn = new LinkedHashMap<>();
        Map<String, String> logicalTableByColumnRoot = new LinkedHashMap<>();
        Map<String, String> logicalColumnNames = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : rulesByPhysicalColumn.entrySet()) {
            String columnRoot = columnSets.root(entry.getKey());
            String tableRoot = tableSets.root(physicalTableKeyFromColumn(entry.getKey()));
            String priorTable = logicalTableByColumnRoot.putIfAbsent(columnRoot, tableRoot);
            if (priorTable != null && !priorTable.equals(tableRoot)) {
                throw ApiException.bad("A SAME_AS column mapping spans unrelated logical row cohorts: " + entry.getKey());
            }
            rulesByLogicalColumn.computeIfAbsent(columnRoot, ignored -> new ArrayList<>()).addAll(entry.getValue());
        }
        rulesByLogicalColumn.keySet().stream().sorted().forEach(root -> {
            Map<String, Object> example = rulesByLogicalColumn.get(root).get(0);
            String base = firstNonNull(blank(mapText(example, "dependencyGroup")), blank(mapText(example, "column")), "column");
            logicalColumnNames.put(root, syntheticIdentifier("ea_col_" + base, root));
        });

        Set<String> parentPhysicalColumns = new LinkedHashSet<>();
        Map<String, String[]> foreignKeyByLogicalColumn = new LinkedHashMap<>();
        for (Map<String, Object> relationship : relationships) {
            String kind = upperDefault(mapText(relationship, "kind"), "PARENT_CHILD");
            if (!"PARENT_CHILD".equals(kind)) continue;
            String parentTable = architectureTableKey(mapText(relationship, "parentSliceId"), mapText(relationship, "parentTable"));
            String childTable = architectureTableKey(mapText(relationship, "childSliceId"), mapText(relationship, "childTable"));
            String parentColumn = architectureColumnKey(parentTable, required(mapText(relationship, "parentColumn"), "Relationship parent column"));
            String childColumn = architectureColumnKey(childTable, required(mapText(relationship, "childColumn"), "Relationship child column"));
            assertSyntheticMappedColumn(rulesByPhysicalColumn, parentColumn, relationship);
            assertSyntheticMappedColumn(rulesByPhysicalColumn, childColumn, relationship);
            parentPhysicalColumns.add(parentColumn);
            String parentTableRoot = tableSets.root(parentTable);
            String childTableRoot = tableSets.root(childTable);
            String parentColumnRoot = columnSets.root(parentColumn);
            String childColumnRoot = columnSets.root(childColumn);
            if (parentTableRoot.equals(childTableRoot)) {
                if (!parentColumnRoot.equals(childColumnRoot)) {
                    throw ApiException.bad("Synthetic generation cannot compile a parent/child loop inside one logical row cohort: "
                            + relationship.get("id"));
                }
                continue;
            }
            String[] target = new String[]{parentTableRoot, parentColumnRoot};
            String[] prior = foreignKeyByLogicalColumn.putIfAbsent(childColumnRoot, target);
            if (prior != null && (!prior[0].equals(target[0]) || !prior[1].equals(target[1]))) {
                // A single generated row per table makes transitive paths to the same
                // parent value unambiguous. For multiple rows, independently allocated
                // foreign keys could break a composite relationship, so keep blocking.
                String priorRoot = syntheticForeignKeyRoot(prior[1], foreignKeyByLogicalColumn);
                String targetRoot = syntheticForeignKeyRoot(target[1], foreignKeyByLogicalColumn);
                if (priorRoot != null && priorRoot.equals(targetRoot)
                        && logicalRows.getOrDefault(parentTableRoot, rowsPerTable) == 1
                        && logicalRows.getOrDefault(prior[0], rowsPerTable) == 1
                        && logicalRows.getOrDefault(childTableRoot, rowsPerTable) == 1) continue;
                throw ApiException.bad("Synthetic column participates in conflicting parent relationships: "
                        + childTable + "." + mapText(relationship, "childColumn"));
            }
        }

        Map<String, List<SyntheticGenService.GenColumn>> columnsByLogicalTable = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : rulesByLogicalColumn.entrySet()) {
            List<Map<String, Object>> generated = entry.getValue().stream()
                    .filter(rule -> !"SUPPRESS".equals(upperDefault(mapText(rule, "executionAction"), "PASSTHROUGH")))
                    .toList();
            if (generated.isEmpty()) continue;
            for (Map<String, Object> rule : generated) {
                if (!"GENERATE".equals(upperDefault(mapText(rule, "executionAction"), "PASSTHROUGH"))) {
                    throw ApiException.bad("Synthetic architecture field is not configured to GENERATE: "
                            + mapText(rule, "table") + "." + mapText(rule, "column"));
                }
            }
            Map<String, Object> selected = compatibleGeneratorRule(generated);
            String generator = required(mapText(selected, "generator"), "Generator for "
                    + mapText(selected, "table") + "." + mapText(selected, "column"));
            if ("REFERENCE_TABLE".equalsIgnoreCase(generator) && generated.stream().anyMatch(rule -> {
                String status = upperDefault(mapText(rule, "piiStatus"), "");
                return Set.of("APPROVED", "ACCEPTED", "CONFIRMED", "MANUAL").contains(status)
                        || (status.isEmpty() && blank(mapText(rule, "piiType")) != null);
            })) {
                throw ApiException.bad("Original reference values cannot be used for a field classified as PII: "
                        + mapText(selected, "table") + "." + mapText(selected, "column"));
            }
            String logicalColumnRoot = entry.getKey();
            String tableRoot = logicalTableByColumnRoot.get(logicalColumnRoot);
            String[] foreignKey = foreignKeyByLogicalColumn.get(logicalColumnRoot);
            String foreignTable = foreignKey == null ? null : logicalTableNames.get(foreignKey[0]);
            String foreignColumn = foreignKey == null ? null : logicalColumnNames.get(foreignKey[1]);
            boolean primary = rulesByPhysicalColumn.entrySet().stream()
                    .filter(candidate -> columnSets.root(candidate.getKey()).equals(logicalColumnRoot))
                    .anyMatch(candidate -> parentPhysicalColumns.contains(candidate.getKey()));
            long childRows = logicalRows.getOrDefault(tableRoot, rowsPerTable);
            long parentRows = foreignKey == null ? 0 : logicalRows.getOrDefault(foreignKey[0], rowsPerTable);
            int fkMin = foreignKey == null || childRows < parentRows ? 0 : 1;
            int fkMax = foreignKey == null ? 0 : (int) Math.min(Integer.MAX_VALUE,
                    Math.max(1L, (childRows + parentRows - 1) / Math.max(1L, parentRows)));
            String param1 = blank(mapText(selected, "generatorParam1"));
            String param2 = blank(mapText(selected, "generatorParam2"));
            if ("LOOKUP".equalsIgnoreCase(generator)) {
                if (foreignKey != null) throw ApiException.bad("LOOKUP output cannot also be a relationship key");
                String childTable = architectureTableKey(mapText(selected, "sliceId"), mapText(selected, "table"));
                String fkPhysical = architectureColumnKey(childTable, required(param2, "LOOKUP key column"));
                String[] lookupParent = foreignKeyByLogicalColumn.get(columnSets.root(fkPhysical));
                if (lookupParent == null) throw ApiException.bad("LOOKUP requires a reviewed parent relationship for "
                        + mapText(selected, "table") + "." + mapText(selected, "column"));
                String parentPhysical = architectureColumnKey(lookupParent[0], required(param1, "LOOKUP parent column"));
                if (!rulesByPhysicalColumn.containsKey(parentPhysical))
                    throw ApiException.bad("LOOKUP parent column is not mapped: " + param1);
                param1 = logicalColumnNames.get(columnSets.root(parentPhysical));
                param2 = logicalColumnNames.get(columnSets.root(fkPhysical));
            }
            SyntheticGenService.GenColumn column = new SyntheticGenService.GenColumn(
                    logicalColumnNames.get(logicalColumnRoot), generator,
                    param1, param2,
                    primary, foreignTable, foreignColumn, blankToDefault(mapText(selected, "dataType"), "VARCHAR"),
                    foreignKey == null ? null : fkMin, foreignKey == null ? null : fkMax);
            columnsByLogicalTable.computeIfAbsent(tableRoot, ignored -> new ArrayList<>()).add(column);
        }

        List<SyntheticGenService.GenTable> logicalTables = logicalTableNames.entrySet().stream()
                .map(entry -> {
                    List<SyntheticGenService.GenColumn> columns = columnsByLogicalTable.getOrDefault(entry.getKey(), List.of());
                    if (columns.isEmpty()) throw ApiException.bad("Logical architecture table has no generated columns: " + entry.getValue());
                    return new SyntheticGenService.GenTable(entry.getValue(),
                            logicalRows.getOrDefault(entry.getKey(), rowsPerTable), List.copyOf(columns));
                })
                .toList();

        List<SyntheticGenService.TargetSystem> targets = new ArrayList<>();
        List<Map<String, Object>> targetEvidence = new ArrayList<>();
        for (Map<String, Object> slice : asMapList(frozenPlan.get("applicationSlices"))) {
            List<Map<String, Object>> sliceMembers = asMapList(slice.get("members"));
            String application = sliceMembers.stream().map(member -> applicationByMemberId.get(num(member.get("memberId"))))
                    .filter(Objects::nonNull).findFirst().orElse(null);
            if (application == null) {
                throw ApiException.bad("Could not resolve the architecture application for target route " + slice.get("label"));
            }
            String targetType = upperDefault(mapText(slice, "targetType"), "DATABASE");
            if ("SQL".equals(targetType)) targetType = "SQL_SCRIPT";
            Long targetDataSourceId = num(slice.get("targetDataSourceId"));
            String targetSchema = blank(mapText(slice, "targetSchema"));
            Map<String, Object> outputConfiguration = slice.get("outputConfiguration") instanceof Map<?, ?>
                    ? json.convertValue(slice.get("outputConfiguration"),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {})
                    : Map.of();
            if ("DATABASE".equals(targetType)) {
                if (targetDataSourceId == null) throw ApiException.bad("Choose a target data source for " + slice.get("label"));
                references.dataSource(targetDataSourceId);
                targetSchema = required(targetSchema, "Target schema for " + slice.get("label"));
            } else {
                BusinessEntityExecutionOutputService outputs = executionOutputService;
                if (outputs == null) throw ApiException.conflict("Entity Architecture output receivers are unavailable");
                BusinessEntityExecutionOutputService.ValidatedTarget validated =
                        outputs.validateTarget(targetType, outputConfiguration);
                targetType = validated.targetType();
                outputConfiguration = validated.configuration();
                targetDataSourceId = null;
                targetSchema = null;
            }
            Map<String, String> tableMappings = stringMap(slice.get("targetTableMappings"));
            List<PhysicalColumnMapping> columnMappingDecisions = normalizeTargetColumnMappings(
                    slice.get("targetColumnMappings"));
            Map<String, String> columnMappings = physicalTargetColumnMap(columnMappingDecisions);
            Set<String> omittedSourceColumns = columnMappingDecisions.stream()
                    .filter(PhysicalColumnMapping::omitted)
                    .map(mapping -> physicalColumnMappingKey(mapping.sourceTable(), mapping.sourceColumn()))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean explicitColumnProjection = !columnMappingDecisions.isEmpty();
            List<SyntheticGenService.TableProjection> projections = new ArrayList<>();
            Set<String> projectedLogicalTables = new HashSet<>();
            for (Map.Entry<String, Map<String, Object>> memberEntry : memberByTable.entrySet()) {
                Map<String, Object> member = memberEntry.getValue();
                if (!application.equalsIgnoreCase(mapText(member, "applicationId"))) continue;
                String sourceTable = required(mapText(member, "table"), "Architecture source table");
                String tableRoot = tableSets.root(memberEntry.getKey());
                String logicalTable = logicalTableNames.get(tableRoot);
                if (!projectedLogicalTables.add(logicalTable)) {
                    throw ApiException.bad("One application maps more than one physical table to logical cohort "
                            + logicalTable + "; split or remove the SAME_AS table relationship before generation.");
                }
                List<SyntheticGenService.ColumnProjection> columnProjections = new ArrayList<>();
                Set<String> projectedColumns = new HashSet<>();
                for (Map.Entry<String, List<Map<String, Object>>> columnEntry : rulesByPhysicalColumn.entrySet()) {
                    if (!physicalTableKeyFromColumn(columnEntry.getKey()).equals(memberEntry.getKey())) continue;
                    Map<String, Object> columnRule = columnEntry.getValue().stream()
                            .filter(rule -> !"SUPPRESS".equals(upperDefault(mapText(rule, "executionAction"), "PASSTHROUGH")))
                            .findFirst().orElse(null);
                    if (columnRule == null) continue;
                    String sourceColumn = required(mapText(columnRule, "column"), "Source column");
                    String mappingKey = physicalColumnMappingKey(sourceTable, sourceColumn);
                    if (omittedSourceColumns.contains(mappingKey)) continue;
                    String physicalColumn = columnMappings.get(mappingKey);
                    if (physicalColumn == null && explicitColumnProjection) continue;
                    if (physicalColumn == null) physicalColumn = sourceColumn;
                    if (!projectedColumns.add(physicalColumn.toLowerCase(Locale.ROOT))) continue;
                    String logicalColumn = logicalColumnNames.get(columnSets.root(columnEntry.getKey()));
                    columnProjections.add(new SyntheticGenService.ColumnProjection(logicalColumn, physicalColumn,
                            blankToDefault(mapText(columnRule, "dataType"), "VARCHAR")));
                }
                if (columnProjections.isEmpty()) {
                    throw ApiException.bad("No generated target columns were compiled for " + application + "." + sourceTable);
                }
                projections.add(new SyntheticGenService.TableProjection(logicalTable,
                        tableMappings.getOrDefault(sourceTable.toLowerCase(Locale.ROOT), sourceTable),
                        List.copyOf(columnProjections)));
            }
            if (projections.isEmpty()) throw ApiException.bad("No synthetic tables were compiled for " + slice.get("label"));
            int batchSize = Optional.ofNullable(num(slice.get("batchSize"))).map(Long::intValue).filter(v -> v > 0).orElse(5000);
            boolean fastLoad = "DATABASE".equals(targetType) && syntheticFastLoad(slice);
            String loadAction = "DATABASE".equals(targetType)
                    ? upperDefault(mapText(slice, "loadAction"), "REPLACE") : "INSERT";
            String targetPrep = "DATABASE".equals(targetType)
                    ? upperDefault(mapText(slice, "targetPrep"), "DELETE") : "NONE";
            String label = blankToDefault(mapText(slice, "label"), application);
            String targetKey = blankToDefault(mapText(slice, "sliceKey"),
                    application + "-target-" + targetDataSourceId + "-" + targetSchema);
            targets.add(new SyntheticGenService.TargetSystem(targetKey, targetDataSourceId, targetSchema,
                    false, false, null,
                    loadAction, targetPrep, List.of(),
                    batchSize, 0, false, 1000, fastLoad, List.copyOf(projections),
                    targetType, outputConfiguration));
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("applicationSlice", blankToDefault(mapText(slice, "sliceKey"), application));
            evidence.put("syntheticTargetKey", targetKey);
            evidence.put("applicationId", application);
            evidence.put("label", label);
            evidence.put("targetType", targetType);
            evidence.put("targetDataSourceId", targetDataSourceId);
            evidence.put("targetDataSourceName", slice.get("targetDataSourceName"));
            evidence.put("targetSchema", targetSchema);
            evidence.put("loadAction", loadAction);
            evidence.put("targetPrep", targetPrep);
            evidence.put("required", !Boolean.FALSE.equals(slice.get("required")));
            evidence.put("tableCount", projections.size());
            evidence.put("rowsPerTable", rowsPerTable);
            evidence.put("plannedRows", projections.stream().mapToLong(projection -> logicalTables.stream()
                    .filter(table -> table.name().equals(projection.logicalTable())).findFirst()
                    .orElseThrow().rowCount()).sum());
            evidence.put("tables", projections.stream().map(projection -> Map.<String, Object>of(
                    "physicalTable", projection.physicalTable(), "plannedRows", logicalTables.stream()
                            .filter(table -> table.name().equals(projection.logicalTable())).findFirst()
                            .orElseThrow().rowCount())).toList());
            targetEvidence.add(evidence);
        }
        if (targets.isEmpty()) throw ApiException.bad("The synthetic architecture has no physical application targets.");
        return new ArchitectureSyntheticManifest(List.copyOf(logicalTables), List.copyOf(targets),
                List.copyOf(targetEvidence), rowsPerTable);
    }

    private ArchitectureSyntheticManifest withReviewedGenerationWorkbooks(ArchitectureSyntheticManifest manifest,
                                                                          String requestId) {
        BusinessEntityExecutionOutputService outputs = executionOutputService;
        if (outputs == null) throw ApiException.conflict("Reviewed generation needs the governed XLSX output service");
        List<SyntheticGenService.TargetSystem> targets = new ArrayList<>(manifest.targets());
        List<Map<String, Object>> evidence = new ArrayList<>(manifest.targetEvidence());
        int databaseTargets = manifest.targets().size();
        for (int index = 0; index < databaseTargets; index++) {
            SyntheticGenService.TargetSystem database = manifest.targets().get(index);
            if (!"DATABASE".equalsIgnoreCase(blankToDefault(database.targetType(), "DATABASE"))) continue;
            Map<String, Object> databaseEvidence = manifest.targetEvidence().get(index);
            String outputKey = database.name() + "-reviewed-xlsx";
            String fileName = "self-service-" + requestId + "-application-" + (index + 1) + ".xlsx";
            Map<String, Object> configuration = outputs.validateTarget("XLSX",
                    Map.of("fileName", fileName, "retentionDays", 45)).configuration();
            targets.add(new SyntheticGenService.TargetSystem(outputKey, null, null,
                    false, false, null, "INSERT", "NONE", List.of(),
                    5000, 0, false, 0, false, database.tables(), "XLSX", configuration));
            Map<String, Object> outputEvidence = new LinkedHashMap<>(databaseEvidence);
            outputEvidence.put("applicationSlice", String.valueOf(databaseEvidence.get("applicationSlice")) + "-xlsx");
            outputEvidence.put("syntheticTargetKey", outputKey);
            outputEvidence.put("label", String.valueOf(databaseEvidence.get("label")) + " spreadsheet");
            outputEvidence.put("targetType", "XLSX");
            outputEvidence.put("targetDataSourceId", null);
            outputEvidence.put("targetDataSourceName", null);
            outputEvidence.put("targetSchema", null);
            outputEvidence.put("loadAction", "DOWNLOAD");
            outputEvidence.put("targetPrep", "NONE");
            evidence.add(outputEvidence);
        }
        return new ArchitectureSyntheticManifest(manifest.tables(), List.copyOf(targets),
                List.copyOf(evidence), manifest.rowsPerTable());
    }

    private static Map<String, Object> compatibleGeneratorRule(List<Map<String, Object>> rules) {
        Map<String, Object> selected = rules.get(0);
        String expected = generatorSignature(selected);
        for (int index = 1; index < rules.size(); index++) {
            if (!expected.equals(generatorSignature(rules.get(index)))) {
                throw ApiException.bad("Fields in dependency group '" + mapText(selected, "dependencyGroup")
                        + "' use incompatible generators: " + mapText(selected, "table") + "."
                        + mapText(selected, "column") + " and " + mapText(rules.get(index), "table") + "."
                        + mapText(rules.get(index), "column"));
            }
        }
        return selected;
    }

    private static String generatorSignature(Map<String, Object> rule) {
        return upperDefault(mapText(rule, "generator"), "") + "\u001f"
                + safe(mapText(rule, "generatorParam1")) + "\u001f" + safe(mapText(rule, "generatorParam2"));
    }

    private static boolean activeArchitectureRelationship(Map<String, Object> relationship) {
        if (Boolean.FALSE.equals(relationship.get("enabled"))) return false;
        return !"NONE".equals(upperDefault(mapText(relationship, "preference"), "AUTO"));
    }

    private static void assertSyntheticRelationshipTable(Map<String, Map<String, Object>> members,
                                                         String tableKey,
                                                         Map<String, Object> relationship) {
        if (!members.containsKey(tableKey)) {
            throw ApiException.bad("Published relationship references a table not enabled for synthetic generation: "
                    + relationship.get("id"));
        }
    }

    private static void assertSyntheticMappedColumn(Map<String, List<Map<String, Object>>> columns,
                                                    String columnKey,
                                                    Map<String, Object> relationship) {
        if (!columns.containsKey(columnKey)) {
            throw ApiException.bad("Published relationship endpoint has no scalar generation mapping: "
                    + relationship.get("id") + " (" + columnKey.replace('\u001f', '.') + ")");
        }
    }

    private static String architectureTableKey(String application, String table) {
        return required(application, "Relationship application id").toLowerCase(Locale.ROOT) + "\u001f"
                + required(table, "Relationship table").toLowerCase(Locale.ROOT);
    }

    private static String architectureColumnKey(String tableKey, String column) {
        return tableKey + "\u001f" + required(column, "Relationship column").toLowerCase(Locale.ROOT);
    }

    private static String physicalTableKeyFromColumn(String columnKey) {
        int last = columnKey.lastIndexOf('\u001f');
        return last < 0 ? columnKey : columnKey.substring(0, last);
    }

    static String syntheticForeignKeyRoot(String column,
                                          Map<String, String[]> foreignKeys) {
        Set<String> visited = new HashSet<>();
        String current = column;
        while (visited.add(current)) {
            String[] parent = foreignKeys.get(current);
            if (parent == null) return current;
            current = parent[1];
        }
        return null;
    }

    private static String syntheticIdentifier(String prefix, String stableKey) {
        String clean = (prefix == null ? "ea" : prefix).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_]+", "_").replaceAll("_+", "_");
        if (clean.length() > 42) clean = clean.substring(0, 42);
        String suffix = Integer.toUnsignedString(stableKey.hashCode(), 36);
        return clean.replaceAll("^_+|_+$", "") + "_" + suffix;
    }

    private static String mapText(Map<String, Object> map, String field) {
        Object value = map == null ? null : map.get(field);
        return value == null ? null : String.valueOf(value);
    }

    private static Map<String, String> stringMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = blank(entry.getKey() == null ? null : String.valueOf(entry.getKey()));
            String value = blank(entry.getValue() == null ? null : String.valueOf(entry.getValue()));
            if (key != null && value != null) out.put(key.toLowerCase(Locale.ROOT), value);
        }
        return Map.copyOf(out);
    }

    private static boolean syntheticFastLoad(Map<String, Object> slice) {
        if ("JDBC".equals(upperDefault(mapText(slice, "requestedLoaderStrategy"), "AUTO"))) return false;
        Object raw = slice.get("loaderStrategy");
        return raw instanceof Map<?, ?> loader && Boolean.TRUE.equals(loader.get("nativeAvailable"));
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

        Map<String, Object> started = synthetic.startGenerateForExecution(genPlan,
                detail.entity().getId(), num(plan.get("id")), "synthetic-lookalike",
                safe(detail.entity().getName()));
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
                                                           boolean requireTarget,
                                                           String operation) {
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
            throw ApiException.bad("This Business Entity needs at least one DataScope blueprint before a routed provisioning launch.");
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
            BusinessEntityExecutionOutputService.ValidatedTarget targetContract = validatedTargetContract(route);
            String targetType = targetContract.targetType();
            String requestedLoadAction = upperDefault(
                    route == null ? (request == null ? null : request.loadAction()) : route.loadAction(), "REPLACE");
            if ("IN_PLACE".equals(requestedLoadAction) && !"DATABASE".equals(targetType)) {
                throw ApiException.bad("In-place masking requires a DATABASE receiver for application '" + label + "'.");
            }
            if (!"DATABASE".equals(targetType)) {
                NativeLoadStrategy strategy = loaders.strategyFor(null);
                slices.add(new DataScopeFanOutSlice(
                        "dataset-" + datasetId + "-output-" + targetType.toLowerCase(Locale.ROOT),
                        label, def, null, null, null,
                        firstNonNull(route == null ? null : route.policyId(), def.getPolicyId()),
                        "INSERT", "NONE",
                         route == null ? null : route.batchSize(),
                         route == null || !Boolean.FALSE.equals(route.required()),
                         false,
                         strategy,
                         route == null ? null : blank(route.loaderStrategy()),
                        normalizeTargetTableMappings(route == null ? null : route.targetTableMappings()),
                        normalizeTargetColumnMappings(route == null ? null : route.targetColumnMappings()),
                        normalizeValidationRules(route == null ? null : route.validationRules()),
                        targetType, targetContract.configuration(), List.copyOf(entry.getValue())));
                continue;
            }
            Long legacyTargetId = byDataset.size() == 1 && request != null ? request.targetDataSourceId() : null;
            Long targetId = firstNonNull(route == null ? null : route.targetDataSourceId(),
                    firstNonNull(legacyTargetId, def.getTargetDataSourceId()));
            boolean required = route == null || !Boolean.FALSE.equals(route.required());
            if (targetId == null) {
                if ("IN_PLACE".equals(requestedLoadAction)) {
                    throw ApiException.bad("In-place masking requires application '" + label
                            + "' to select its source data source as the target.");
                }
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
                             false,
                             strategy,
                             route == null ? null : blank(route.loaderStrategy()),
                             normalizeTargetTableMappings(route == null ? null : route.targetTableMappings()),
                             normalizeTargetColumnMappings(route == null ? null : route.targetColumnMappings()),
                             normalizeValidationRules(route == null ? null : route.validationRules()),
                             "DATABASE", Map.of(),
                             List.copyOf(entry.getValue())));
                    continue;
                }
                if (!required) continue;
                throw ApiException.bad("Choose a target data source, or configure target DB on DataScope blueprint '" + def.getName() + "'.");
            }
            String targetSchema = route == null
                    ? blankToDefault(request == null ? null : request.targetSchema(), def.getTargetSchemaName())
                    : blankToDefault(route.targetSchema(), def.getTargetSchemaName());
            String loadAction = requestedLoadAction;
            String targetPrep = upperDefault(
                    route == null ? (request == null ? null : request.targetPrep()) : route.targetPrep(), "DELETE");
            Map<String, String> targetTableMappings = normalizeTargetTableMappings(
                    route == null ? null : route.targetTableMappings());
            boolean confirmInPlaceSubsetDelete = route != null
                    && Boolean.TRUE.equals(route.confirmInPlaceSubsetDelete());
            boolean inPlace = "IN_PLACE".equals(loadAction);
            if (inPlace) {
                validateInPlaceApplicationRoute(operation, label, def, targetId, targetSchema, targetPrep,
                        targetTableMappings, confirmInPlaceSubsetDelete);
            }

            DataSourceEntity target = dataSources.findById(targetId)
                    .orElseThrow(() -> ApiException.notFound("Target data source " + targetId + " not found"));
            references.dataSource(targetId);
            String targetRole = safe(target.getRole()).toUpperCase(Locale.ROOT);
            if (inPlace && !"BOTH".equals(targetRole)) {
                throw ApiException.bad("In-place masking reads and writes data source '" + target.getName()
                        + "', so its role must be BOTH (current role=" + targetRole + ").");
            }
            if (!inPlace && !Set.of("TARGET", "BOTH").contains(targetRole)) {
                throw ApiException.bad("Data source '" + target.getName() + "' is not target-capable. Change its role to TARGET or BOTH.");
             }
             NativeLoadStrategy strategy = loaders.strategyFor(target);
             validateRequestedLoader(route == null ? null : route.loaderStrategy(), strategy, target);
             validateApplicationValidationRules(
                     normalizeValidationRules(route == null ? null : route.validationRules()),
                     route == null ? null : route.loaderStrategy(), strategy, target);
             slices.add(new DataScopeFanOutSlice(
                    "dataset-" + datasetId + "-target-" + targetId,
                    label,
                    def,
                    targetId,
                    target,
                    targetSchema,
                    firstNonNull(route == null ? null : route.policyId(),
                            firstNonNull(request == null ? null : request.policyId(), def.getPolicyId())),
                    loadAction,
                    targetPrep,
                     route == null ? null : route.batchSize(),
                     required,
                     confirmInPlaceSubsetDelete,
                     strategy,
                     route == null ? null : blank(route.loaderStrategy()),
                     targetTableMappings,
                     inPlace
                             ? normalizeTargetColumnMappings(route == null ? null : route.targetColumnMappings())
                             : validatedTargetColumnMappings(def, targetId, targetSchema, targetTableMappings,
                                     entry.getValue(), route == null ? null : route.targetColumnMappings()),
                     normalizeValidationRules(route == null ? null : route.validationRules()),
                     "DATABASE", Map.of(),
                     List.copyOf(entry.getValue())));
        }
        return slices;
    }

    private void validateInPlaceApplicationRoute(String operation,
                                                 String label,
                                                 DataSetDefinitionEntity source,
                                                 Long targetDataSourceId,
                                                 String targetSchema,
                                                 String targetPrep,
                                                 Map<String, String> targetTableMappings,
                                                 boolean confirmInPlaceSubsetDelete) {
        if (!"SUBSET_MASK".equals(canonicalOperation(operation))) {
            throw ApiException.bad("In-place masking is supported only for the Subset and mask operation; "
                    + "application '" + label + "' uses " + canonicalOperation(operation) + ".");
        }
        if (!Objects.equals(source.getDataSourceId(), targetDataSourceId)) {
            throw ApiException.bad("In-place masking requires application '" + label
                    + "' to use the same data source connection for source and target.");
        }
        String sourceSchema = blank(source.getSchemaName());
        if (sourceSchema == null || blank(targetSchema) == null || !sameText(sourceSchema, targetSchema)) {
            throw ApiException.bad("In-place masking requires application '" + label
                    + "' to use the same source and target schema (source=" + safe(sourceSchema)
                    + ", target=" + safe(targetSchema) + ").");
        }
        if (!"NONE".equals(upperDefault(targetPrep, "DELETE"))) {
            throw ApiException.bad("In-place masking must use target preparation NONE for application '"
                    + label + "'. Truncate/delete preparation is not allowed on the source schema.");
        }
        List<String> renamedTables = targetTableMappings.entrySet().stream()
                .filter(entry -> !sameText(entry.getKey(), entry.getValue()))
                .map(entry -> entry.getKey() + " -> " + entry.getValue())
                .toList();
        if (!renamedTables.isEmpty()) {
            throw ApiException.bad("In-place masking cannot rename or redirect physical tables for application '"
                    + label + "'. Use identity table mappings only: " + String.join(", ", renamedTables) + ".");
        }
        if (!confirmInPlaceSubsetDelete) {
            throw ApiException.bad("Confirm the destructive in-place subset action for application '" + label
                    + "'. Entity Architecture applies a record limit/criteria and will permanently delete "
                    + "non-matching rows before masking the selected source rows.");
        }
    }

    private void validateInPlaceFieldActions(BusinessEntityService.BusinessEntityDetail detail,
                                             List<Map<String, Object>> applicationSlices,
                                             List<Map<String, Object>> fieldRules) {
        Set<Long> inPlaceDatasets = applicationSlices.stream()
                .filter(slice -> "IN_PLACE".equalsIgnoreCase(mapText(slice, "loadAction")))
                .map(slice -> num(slice.get("datasetId")))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (inPlaceDatasets.isEmpty() || fieldRules == null || fieldRules.isEmpty()) return;

        Long primaryDatasetId = detail.entity().getPrimaryDatasetId();
        Set<String> inPlaceTables = new LinkedHashSet<>();
        Set<String> inPlaceApplications = new LinkedHashSet<>();
        for (BusinessEntityMemberEntity member : detail.members()) {
            Long datasetId = firstNonNull(member.getDatasetId(), primaryDatasetId);
            if (!inPlaceDatasets.contains(datasetId)) continue;
            String table = blank(member.getTableName());
            if (table != null) inPlaceTables.add(table.toLowerCase(Locale.ROOT));
            String applicationId = blank(member.getApplicationId());
            if (applicationId != null) inPlaceApplications.add(applicationId.toLowerCase(Locale.ROOT));
        }

        List<String> generatedFields = fieldRules.stream()
                .filter(rule -> "GENERATE".equalsIgnoreCase(mapText(rule, "executionAction")))
                .filter(rule -> {
                    String table = blank(mapText(rule, "table"));
                    if (table == null || !inPlaceTables.contains(table.toLowerCase(Locale.ROOT))) return false;
                    String sliceId = blank(mapText(rule, "sliceId"));
                    return sliceId == null || inPlaceApplications.isEmpty()
                            || inPlaceApplications.contains(sliceId.toLowerCase(Locale.ROOT));
                })
                .map(rule -> safe(mapText(rule, "table")) + "." + safe(mapText(rule, "column")))
                .toList();
        if (!generatedFields.isEmpty()) {
            throw ApiException.bad("In-place masking cannot execute GENERATE field actions because it updates "
                    + "existing source rows only. Change these fields to MASK, LOOKUP, SUPPRESS, or PASSTHROUGH, "
                    + "or choose a separate target: " + String.join(", ", generatedFields) + ".");
        }
    }

    private List<Map<String, Object>> applicationSlicePlans(BusinessEntityService.BusinessEntityDetail detail,
                                                             List<ApplicationTargetRequest> applicationTargets,
                                                             String operation) {
        List<Map<String, Object>> out = new ArrayList<>();
        LaunchRequest planRequest = new LaunchRequest(null, null, null, null, null, null,
                null, null, null, null, null, null, applicationTargets);
        out.addAll(dataScopeFanOutPlan(detail, planRequest, false, operation).stream().map(this::slicePlan).toList());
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

    private BusinessEntityExecutionOutputService.ValidatedTarget validatedTargetContract(ApplicationTargetRequest route) {
        String requested = route == null ? "DATABASE" : route.targetType();
        Object configuration = route == null ? null : route.outputConfiguration();
        boolean emptyConfiguration = configuration == null
                || (configuration instanceof Map<?, ?> map && map.isEmpty());
        if ((requested == null || requested.isBlank() || "DATABASE".equalsIgnoreCase(requested))
                && emptyConfiguration) {
            return new BusinessEntityExecutionOutputService.ValidatedTarget("DATABASE", Map.of());
        }
        BusinessEntityExecutionOutputService outputs = executionOutputService;
        if (outputs == null) throw ApiException.conflict("Entity Architecture output receivers are unavailable");
        return outputs.validateTarget(requested, configuration);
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
            if (slice.targetDataSourceId() != null) references.dataSource(slice.targetDataSourceId());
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
        row.put("targetType", slice.targetType());
        row.put("outputConfiguration", slice.outputConfiguration());
        row.put("targetDataSourceId", slice.targetDataSourceId());
        row.put("targetDataSourceName", slice.target() == null ? null : slice.target().getName());
        row.put("targetEngine", slice.target() == null ? null : slice.target().getKind());
        row.put("targetSchema", slice.targetSchema());
        row.put("route", !"DATABASE".equals(slice.targetType())
                ? safe(source == null ? null : source.getKind()).toUpperCase(Locale.ROOT) + " -> " + slice.targetType()
                : source == null || slice.target() == null ? "Target not selected"
                : safe(source.getKind()).toUpperCase(Locale.ROOT) + " -> "
                + safe(slice.target().getKind()).toUpperCase(Locale.ROOT));
        row.put("policyId", slice.policyId());
        row.put("loadAction", slice.loadAction());
        row.put("targetPrep", slice.targetPrep());
        row.put("batchSize", slice.batchSize());
        row.put("required", slice.required());
        row.put("confirmInPlaceSubsetDelete", slice.confirmInPlaceSubsetDelete());
        row.put("requestedLoaderStrategy", blankToDefault(slice.requestedLoaderStrategy(), "AUTO"));
        row.put("effectiveLoaderStrategy", resolvedLoaderStrategy(slice.requestedLoaderStrategy(), slice.strategy()));
        row.put("targetTableMappings", slice.targetTableMappings());
        row.put("targetColumnMappings", slice.targetColumnMappings());
        row.put("validationRules", slice.validationRules());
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

    private void validateRequestedLoader(String requested, NativeLoadStrategy available, DataSourceEntity target) {
        String choice = upperDefault(requested, "AUTO");
        if ("AUTO".equals(choice)) return;
        String nativeChoice = upperDefault(available.strategy(), "JDBC_MULTI_ROW");
        String fallback = upperDefault(available.fallback(), "JDBC_MULTI_ROW");
        if ("NATIVE".equals(choice)) choice = nativeChoice;
        if ("JDBC".equals(choice)) choice = fallback;
        if (!choice.equals(nativeChoice) && !choice.equals(fallback)) {
            throw ApiException.bad("Loader strategy '" + choice + "' is not available for target '"
                    + target.getName() + "'. Choose AUTO, " + nativeChoice + " or " + fallback + ".");
        }
        if (choice.equals(nativeChoice) && !available.nativeAvailable() && !nativeChoice.equals(fallback)) {
            throw ApiException.bad("Loader strategy '" + choice + "' was explicitly selected for target '"
                    + target.getName() + "' but its native loader is not ready. " + available.configureHint());
        }
    }

    private void validateApplicationValidationRules(List<String> rules, String requestedLoader,
                                                     NativeLoadStrategy available, DataSourceEntity target) {
        Set<String> supported = Set.of("ROW_COUNT", "REFERENTIAL_INTEGRITY", "PRIVACY", "CHECKSUM");
        List<String> unknown = rules.stream().filter(rule -> !supported.contains(rule)).toList();
        if (!unknown.isEmpty()) {
            throw ApiException.bad("Unsupported validation rule(s) for target '" + target.getName() + "': " + unknown);
        }
        if (rules.contains("CHECKSUM")) {
            String choice = upperDefault(requestedLoader, "AUTO");
            boolean nativeSelected = "NATIVE".equals(choice)
                    || ("AUTO".equals(choice) && available.nativeAvailable());
            if (!nativeSelected || !available.nativeAvailable()) {
                throw ApiException.bad("CHECKSUM validation for target '" + target.getName()
                        + "' requires a ready native loader. Choose NATIVE after configuring it, or remove CHECKSUM.");
            }
        }
    }

    private static String resolvedLoaderStrategy(String requested, NativeLoadStrategy available) {
        String choice = upperDefault(requested, "AUTO");
        if ("NATIVE".equals(choice)) return available.strategy();
        if ("JDBC".equals(choice)) return available.fallback();
        if (!"AUTO".equals(choice)) return choice;
        return available.nativeAvailable() ? available.strategy() : available.fallback();
    }

    private Map<String, String> normalizeTargetTableMappings(Object raw) {
        if (raw == null) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        JsonNode node = json.valueToTree(raw);
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                String target = blank(entry.getValue().asText(null));
                if (target != null) out.put(entry.getKey(), target);
            });
        } else if (node.isArray()) {
            for (JsonNode row : node) {
                String source = blank(text(row, "sourceTable", null));
                String target = blank(text(row, "targetTable", null));
                if (source != null && target != null) out.put(source, target);
            }
        } else {
            throw ApiException.bad("targetTableMappings must be an object or an array of {sourceTable,targetTable} values.");
        }
        return Map.copyOf(out);
    }

    private List<PhysicalColumnMapping> validatedTargetColumnMappings(DataSetDefinitionEntity source,
                                                                      Long targetDataSourceId,
                                                                      String targetSchema,
                                                                      Map<String, String> tableMappings,
                                                                      List<BusinessEntityMemberEntity> members,
                                                                      Object raw) {
        List<PhysicalColumnMapping> normalized = normalizeTargetColumnMappings(raw);
        if (normalized.isEmpty() || targetColumnMappingService == null) return normalized;
        List<String> sourceTables = Optional.ofNullable(members).orElse(List.of()).stream()
                .map(BusinessEntityMemberEntity::getTableName)
                .filter(Objects::nonNull)
                .toList();
        if (sourceTables.isEmpty() && source.getDriverTable() != null) {
            sourceTables = List.of(source.getDriverTable());
        }
        return targetColumnMappingService.validateAndCanonicalize(
                source.getDataSourceId(), source.getSchemaName(), targetDataSourceId, targetSchema,
                tableMappings, sourceTables, normalized);
    }

    private List<PhysicalColumnMapping> normalizeTargetColumnMappings(Object raw) {
        if (raw == null) return List.of();
        if (targetColumnMappingService != null) return targetColumnMappingService.normalize(raw);
        try {
            JsonNode node = json.valueToTree(raw);
            if (!node.isArray()) {
                throw ApiException.bad("targetColumnMappings must be an array of "
                        + "{sourceTable,targetTable,sourceColumn,targetColumn,mappingAction} values.");
            }
            List<PhysicalColumnMapping> out = new ArrayList<>();
            for (JsonNode row : node) {
                String sourceTable = blank(text(row, "sourceTable", null));
                String targetTable = blank(text(row, "targetTable", null));
                String sourceColumn = blank(text(row, "sourceColumn", null));
                String targetColumn = blank(text(row, "targetColumn", null));
                String mappingAction = upperDefault(text(row, "mappingAction", null), "MAP");
                if (!Set.of("MAP", "OMIT_DEFAULT").contains(mappingAction)) {
                    throw ApiException.bad("mappingAction must be MAP or OMIT_DEFAULT.");
                }
                if (sourceTable == null || targetTable == null || sourceColumn == null
                        || ("MAP".equals(mappingAction) && targetColumn == null)
                        || ("OMIT_DEFAULT".equals(mappingAction) && targetColumn != null)) {
                    throw ApiException.bad("Every targetColumnMappings row requires sourceTable, targetTable, "
                            + "sourceColumn, mappingAction, and targetColumn when mappingAction is MAP.");
                }
                out.add(new PhysicalColumnMapping(
                        sourceTable, targetTable, sourceColumn, targetColumn, mappingAction));
            }
            return List.copyOf(out);
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw ApiException.bad("targetColumnMappings must be an array of "
                    + "{sourceTable,targetTable,sourceColumn,targetColumn,mappingAction} values.");
        }
    }

    private Map<String, String> physicalTargetColumnMap(List<PhysicalColumnMapping> mappings) {
        Map<String, String> out = new LinkedHashMap<>();
        for (PhysicalColumnMapping mapping : Optional.ofNullable(mappings).orElse(List.of())) {
            if (mapping.omitted()) continue;
            String key = physicalColumnMappingKey(mapping.sourceTable(), mapping.sourceColumn());
            String prior = out.putIfAbsent(key, mapping.targetColumn());
            if (prior != null && !prior.equalsIgnoreCase(mapping.targetColumn())) {
                throw ApiException.bad("Source column " + mapping.sourceTable() + "." + mapping.sourceColumn()
                        + " has more than one target column mapping.");
            }
        }
        return Map.copyOf(out);
    }

    private static String physicalColumnMappingKey(String table, String column) {
        return safe(table).toLowerCase(Locale.ROOT) + "\u0000" + safe(column).toLowerCase(Locale.ROOT);
    }

    private List<String> normalizeValidationRules(Object raw) {
        if (raw == null) return List.of();
        JsonNode node = json.valueToTree(raw);
        List<String> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                String rule = blank(item.asText(null));
                if (rule != null) out.add(rule);
            }
        } else if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (!entry.getValue().isBoolean() || entry.getValue().asBoolean()) out.add(entry.getKey());
            });
        } else {
            throw ApiException.bad("validationRules must be an array of rule names or an object.");
        }
        return List.copyOf(out);
    }

    private List<Map<String, Object>> rulesForSlice(Object rawRules, DataScopeFanOutSlice slice) {
        if (!(rawRules instanceof List<?> rules)) return List.of();
        Set<String> applicationIds = slice.members().stream()
                .map(BusinessEntityMemberEntity::getApplicationId)
                .filter(Objects::nonNull).map(String::trim).filter(value -> !value.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> tables = slice.members().stream().map(BusinessEntityMemberEntity::getTableName)
                .filter(Objects::nonNull).map(value -> value.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rules) {
            if (!(item instanceof Map<?, ?> map)) continue;
            String ruleSlice = map.get("sliceId") == null ? null : blank(String.valueOf(map.get("sliceId")));
            String table = map.get("table") == null ? null : blank(String.valueOf(map.get("table")));
            boolean matches = ruleSlice != null && applicationIds.contains(ruleSlice);
            if (!matches && applicationIds.isEmpty() && table != null) {
                matches = tables.contains(table.toLowerCase(Locale.ROOT));
            }
            if (matches) {
                out.add(json.convertValue(map,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
            }
        }
        return List.copyOf(out);
    }

    private static List<Map<String, Object>> compiledTableCriteria(DataScopeFanOutSlice slice) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (BusinessEntityMemberEntity member : slice.members()) {
            String filter = blank(member.getCompiledFilterExpr());
            if (filter == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("table", member.getTableName());
            row.put("filter", filter);
            row.put("source", "ENTITY_ARCHITECTURE_VALIDATED");
            out.add(row);
        }
        return List.copyOf(out);
    }

    private static boolean sliceContainsArchitectureRoot(DataScopeFanOutSlice slice, Object rawRoot) {
        if (!(rawRoot instanceof Map<?, ?> root)) return false;
        String rootSlice = root.get("sliceId") == null ? null : blank(String.valueOf(root.get("sliceId")));
        String rootTable = root.get("table") == null ? null : blank(String.valueOf(root.get("table")));
        if (rootSlice == null || rootTable == null) return false;
        return slice.members().stream().anyMatch(member -> member.getApplicationId() != null
                && member.getApplicationId().equalsIgnoreCase(rootSlice)
                && member.getTableName() != null && member.getTableName().equalsIgnoreCase(rootTable));
    }

    /** AND-merge independently validated Entity Architecture and requester criteria per table. */
    private static List<Map<String, Object>> mergeTableCriteria(List<Map<String, Object>> criteria) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        Map<String, Set<String>> origins = new LinkedHashMap<>();
        for (Map<String, Object> criterion : criteria == null ? List.<Map<String, Object>>of() : criteria) {
            String table = blank(mapText(criterion, "table"));
            String filter = blank(mapText(criterion, "filter"));
            if (table == null || filter == null) continue;
            // This method is invoked for one already dataset-filtered application slice. Keying only by
            // table ensures the pinned Architecture filter and approved requester overlay are ANDed rather
            // than emitted as two competing directives with different metadata decoration.
            String key = table.toLowerCase(Locale.ROOT);
            Map<String, Object> row = merged.computeIfAbsent(key, ignored -> {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("table", table);
                return value;
            });
            // The architecture row often arrives first without application/dataset decoration.
            // Keep later contract metadata without replacing the first table name or its filter.
            criterion.forEach((field, value) -> {
                if (!Set.of("table", "filter", "source").contains(field) && value != null) row.putIfAbsent(field, value);
            });
            Set<String> sources = origins.computeIfAbsent(key, ignored -> new LinkedHashSet<>());
            String source = blank(mapText(criterion, "source"));
            if ("ENTITY_ARCHITECTURE_AND_APPROVED_REQUIREMENT".equals(source)) {
                sources.add("ENTITY_ARCHITECTURE_VALIDATED");
                sources.add("APPROVED_REQUIREMENT");
            } else if (source != null) sources.add(source);
            row.put("filter", andFilters(mapText(row, "filter"), filter));
        }
        merged.forEach((key, row) -> {
            Set<String> sources = origins.get(key);
            if (sources.equals(Set.of("ENTITY_ARCHITECTURE_VALIDATED", "APPROVED_REQUIREMENT"))) {
                row.put("source", "ENTITY_ARCHITECTURE_AND_APPROVED_REQUIREMENT");
            } else if (sources.size() == 1) {
                row.put("source", sources.iterator().next());
            } else if (!sources.isEmpty()) {
                row.put("source", "MULTIPLE_CRITERIA_SOURCES");
                row.put("sources", List.copyOf(sources));
            }
        });
        return List.copyOf(merged.values());
    }

    private static String andFilters(String left, String right) {
        String first = blank(left);
        String second = blank(right);
        if (first == null) return second;
        if (second == null) return first;
        if (sameText(first, second)) return first;
        return "(" + first + ") AND (" + second + ")";
    }

    private static ProvisioningService.ApprovalEvidence approvalEvidence(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) return null;
        Object source = map.get("source");
        Object reference = map.get("reference");
        Object approvedBy = map.get("approvedBy");
        Object basis = map.get("basis");
        if (source == null || reference == null || approvedBy == null || basis == null) return null;
        return new ProvisioningService.ApprovalEvidence(
                String.valueOf(source), String.valueOf(reference), String.valueOf(approvedBy), String.valueOf(basis));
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
        String op = canonicalOperation(operation);
        return Set.of("EXTRACT_ONLY", "SUBSET_MASK", "ISSUE_RECREATE", "SYNTHETIC", "HYBRID").contains(op);
    }

    private static String canonicalOperation(String operation) {
        String op = upperDefault(operation, "SUBSET_MASK");
        op = switch (op) {
            case "PASSTHROUGH", "EXTRACT" -> "EXTRACT_ONLY";
            case "MASK" -> "SUBSET_MASK";
            case "GENERATE", "SYNTHETIC_GENERATION" -> "SYNTHETIC";
            default -> op;
        };
        if (!Set.of("EXTRACT_ONLY", "SUBSET_MASK", "ISSUE_RECREATE", "SYNTHETIC",
                "SYNTHETIC_LOOKALIKE", "HYBRID").contains(op)) {
            throw ApiException.bad("operationType must be EXTRACT_ONLY, SUBSET_MASK, SYNTHETIC, or HYBRID");
        }
        return op;
    }

    private static Integer normalizedMaxRows(Integer maxRows) {
        if (maxRows == null) return null;
        if (maxRows < 1) throw ApiException.bad("maxRows must be at least 1 when supplied");
        return maxRows;
    }

    private static long environmentGuardVolume(Long environmentId, Number rows) {
        if (rows == null && environmentId != null) {
            throw ApiException.bad("This managed environment has a per-task quota. "
                    + "Enter a driver row limit within that quota before building or launching the plan.");
        }
        // Zero is only used for the unmanaged-target check, which does not authorize
        // an environment or bypass its quota. Never unbox a missing optional limit.
        return rows == null ? 0L : rows.longValue();
    }

    private static String provisioningMode(String operation) {
        return switch (canonicalOperation(operation)) {
            case "EXTRACT_ONLY" -> "PASSTHROUGH";
            case "SYNTHETIC", "SYNTHETIC_LOOKALIKE" -> "GENERATE";
            case "HYBRID" -> "MIXED";
            default -> "MASK";
        };
    }

    private List<Map<String, Object>> planPreflightChecks(BusinessEntityService.BusinessEntityDetail detail,
                                                           String operation,
                                                           List<Map<String, Object>> applicationSlices,
                                                           ArchitectureExecutionContext architecture,
                                                           Integer maxRows, boolean reviewedGeneration) {
        List<Map<String, Object>> checks = new ArrayList<>();
        if (architecture.configured()) {
            checks.add(preflight("ARCHITECTURE_PUBLISHED",
                    "PUBLISHED".equalsIgnoreCase(architecture.status()) ? "PASSED" : "FAILED",
                    "PUBLISHED".equalsIgnoreCase(architecture.status())
                            ? "Immutable architecture version " + architecture.versionNo() + " is frozen into this plan."
                            : "Publish the architecture before planning a release."));
        }
        checks.add(preflight("ENTITY_MEMBERS", detail.members().isEmpty() ? "FAILED" : "PASSED",
                detail.members().isEmpty() ? "The entity has no selected tables." : detail.members().size() + " selected table(s) resolved."));
        checks.add(preflight("ROOT_SELECTION",
                blank(detail.entity().getRootTable()) == null ? "FAILED" : "PASSED",
                blank(detail.entity().getRootTable()) == null
                        ? "Choose a root/driver table before execution."
                        : "Driver table " + detail.entity().getRootTable() + " is configured."));

        if (isDataScopeOperation(operation)) {
            if (applicationSlices.isEmpty()) {
                checks.add(preflight("APPLICATION_ROUTES", "FAILED", "No executable application slice was compiled."));
            } else {
                long unresolved = applicationSlices.stream().filter(slice ->
                        "DATABASE".equalsIgnoreCase(blankToDefault(mapText(slice, "targetType"), "DATABASE"))
                                && slice.get("targetDataSourceId") == null
                                && !"MAINFRAME".equals(slice.get("engine"))).count();
                checks.add(preflight("APPLICATION_ROUTES", unresolved == 0 ? "PASSED" : "FAILED",
                        unresolved == 0
                                ? applicationSlices.size() + " application route(s) resolved."
                                : unresolved + " database application route(s) still need a target data source."));
                long loaderNotReady = applicationSlices.stream().filter(slice -> {
                    if (!"DATABASE".equalsIgnoreCase(blankToDefault(mapText(slice, "targetType"), "DATABASE"))) return false;
                    Object raw = slice.get("loaderStrategy");
                    if (!(raw instanceof Map<?, ?> loader)) return false;
                    return Boolean.FALSE.equals(loader.get("enterpriseReady"));
                }).count();
                checks.add(preflight("TARGET_LOADER_READINESS", loaderNotReady == 0 ? "PASSED" : "FAILED",
                        loaderNotReady == 0
                                ? "Every selected database target has a runnable native or JDBC loader route; file/API receivers are validated separately."
                                : loaderNotReady + " application target(s) have no runnable loader."));

                long nonDatabase = applicationSlices.stream().filter(slice ->
                        !"DATABASE".equalsIgnoreCase(blankToDefault(mapText(slice, "targetType"), "DATABASE"))
                                && !"MAINFRAME".equals(slice.get("engine"))).count();
                long unsupportedDataScopeOutputs = applicationSlices.stream().filter(slice -> {
                    String type = upperDefault(mapText(slice, "targetType"), "DATABASE");
                    return !Set.of("DATABASE", "MAINFRAME", "XLSX", "CSV", "JSON", "SQL_SCRIPT").contains(type);
                }).count();
                String canonical = canonicalOperation(operation);
                boolean outputSupported = nonDatabase == 0 || "SYNTHETIC".equals(canonical)
                        || ("SUBSET_MASK".equals(canonical) && unsupportedDataScopeOutputs == 0);
                checks.add(preflight("OUTPUT_RECEIVER_READINESS", outputSupported ? "PASSED" : "FAILED",
                        outputSupported
                                ? (nonDatabase == 0 ? "All application routes use database receivers."
                                : nonDatabase + " managed output receiver(s) are validated for "
                                + ("SUBSET_MASK".equals(canonical) ? "governed DataScope extraction." : "shared synthetic generation."))
                                : "DataScope extraction supports only DATABASE, XLSX, CSV, JSON, or SQL_SCRIPT; "
                                + "HTTP API delivery remains unavailable for this operation."));

                if ("SYNTHETIC".equals(canonicalOperation(operation))) {
                    checks.add(preflight("SCHEMA_BASELINE", "NOT_APPLICABLE",
                            "Source-schema baselines are not required for source-independent Entity Architecture generation."));
                } else {
                    List<String> missingBaselines = new ArrayList<>();
                    List<String> blockingDrift = new ArrayList<>();
                    List<String> unavailableDriftState = new ArrayList<>();
                    for (Map<String, Object> slice : applicationSlices) {
                        String label = slice.get("label") == null ? null : blank(String.valueOf(slice.get("label")));
                        if (label == null) label = "DataScope " + slice.get("datasetId");
                        Long datasetId = num(slice.get("datasetId"));
                        if (datasetId == null) {
                            unavailableDriftState.add(label);
                            continue;
                        }
                        try {
                            Map<String, Object> drift = schemaDrift.current(datasetId);
                            if (drift == null) {
                                unavailableDriftState.add(label);
                            } else if (Boolean.TRUE.equals(drift.get("baselineRequired"))) {
                                missingBaselines.add(label);
                            } else if (Boolean.TRUE.equals(drift.get("blocking"))) {
                                blockingDrift.add(label);
                            }
                        } catch (RuntimeException ignored) {
                            unavailableDriftState.add(label);
                        }
                    }
                    boolean schemaReady = missingBaselines.isEmpty()
                            && blockingDrift.isEmpty()
                            && unavailableDriftState.isEmpty();
                    String schemaMessage;
                    if (!missingBaselines.isEmpty()) {
                        schemaMessage = "Capture and accept a source-schema baseline for: "
                                + String.join(", ", missingBaselines) + ".";
                    } else if (!blockingDrift.isEmpty()) {
                        schemaMessage = "Resolve or accept blocking schema drift for: "
                                + String.join(", ", blockingDrift) + ".";
                    } else if (!unavailableDriftState.isEmpty()) {
                        schemaMessage = "Schema-governance readiness could not be read for: "
                                + String.join(", ", unavailableDriftState) + ".";
                    } else {
                        schemaMessage = "Every application DataScope has an accepted source-schema baseline.";
                    }
                    checks.add(preflight("SCHEMA_BASELINE", schemaReady ? "PASSED" : "FAILED", schemaMessage));
                }
            }
        }
        if ("SYNTHETIC".equals(canonicalOperation(operation))) {
            List<Map<String, Object>> resolvedRules = resolveFieldActions(architecture.fieldRules(), operation);
            List<String> missingRelationshipMappings = missingSyntheticRelationshipScalarMappings(
                    architecture.relationships(), resolvedRules);
            List<Map<String, Object>> preflightRules = reviewedGeneration
                    ? resolvedRules.stream().filter(rule -> !"LOOKUP".equalsIgnoreCase(mapText(rule, "generator"))).toList()
                    : resolvedRules;
            List<String> invalidGenerators = rowDerivedGeneratorFields(preflightRules, true);
            boolean mappingReady = architecture.configured() && !resolvedRules.isEmpty()
                    && missingRelationshipMappings.isEmpty() && invalidGenerators.isEmpty();
            String message;
            if (!architecture.configured()) {
                message = "Synthetic generation requires a published Entity Architecture mapping.";
            } else if (!missingRelationshipMappings.isEmpty()) {
                message = "Configure scalar generation mappings in Field intelligence for every active relationship "
                        + "endpoint: " + String.join(", ", missingRelationshipMappings) + ".";
            } else if (resolvedRules.isEmpty()) {
                message = "Configure explicit generators for the Entity Architecture fields before synthetic generation.";
            } else if (!invalidGenerators.isEmpty()) {
                message = ROW_DERIVED_MESSAGE + String.join(", ", invalidGenerators) + ".";
            } else {
                message = resolvedRules.size() + " explicit Entity Architecture field generator(s) are frozen into this plan.";
            }
            checks.add(preflight("ARCHITECTURE_GENERATION_MAPPING", mappingReady ? "PASSED" : "FAILED", message));
        }
        String mode = resolvedProvisioningMode(operation, architecture.planMode());
        // Row-derived generators read other fields of a generated row; an entity copy has no such row, so
        // they would write NULL. Say so before the run instead of after it.
        List<String> rowDerived = "SYNTHETIC".equals(canonicalOperation(operation)) ? List.of()
                : resolveFieldActions(architecture.fieldRules(), operation).stream()
                .filter(rule -> "GENERATE".equalsIgnoreCase(mapText(rule, "executionAction")))
                .filter(rule -> "REFERENCE_TABLE".equalsIgnoreCase(mapText(rule, "generator"))
                        || !hasCopySafeSyntheticGenerator(rule))
                .map(rule -> mapText(rule, "table") + "." + mapText(rule, "column"))
                .toList();
        checks.add(rowDerived.isEmpty()
                ? preflight("FIELD_ACTION_MODE", "PASSED",
                        "Provisioning will use explicit " + mode + " actions; unconfigured fields resolve to PASSTHROUGH.")
                : preflight("FIELD_ACTION_MODE", "FAILED", ROW_DERIVED_MESSAGE + String.join(", ", rowDerived) + "."));
        checks.add(preflight("FILTER_VALIDATION", "PASSED",
                "Saved table WHERE clauses and structured criteria are validated before physical planning."));
        if ("SYNTHETIC".equals(canonicalOperation(operation))) {
            checks.add(preflight("EXACT_GENERATION_VOLUME", maxRows == null ? "FAILED" : "PASSED", maxRows == null
                    ? "Enter the exact number of rows to generate for every included architecture table."
                    : "Exactly " + maxRows + " row(s) will be generated for every included architecture table; source row counts are not used."));
        } else if (isDataScopeOperation(operation)) {
            Map<String, Object> crossApplication = crossApplicationPreflight(detail, operation, applicationSlices, architecture);
            boolean linked = crossApplication != null && "PASSED".equals(crossApplication.get("status"));
            if (crossApplication != null) checks.add(crossApplication);
            checks.add(preflight("ROOT_RECORD_LIMIT", "PASSED", maxRows == null
                    ? "No explicit root-record limit is configured; every eligible driver row may be selected."
                    : linked
                    ? "At most " + maxRows + " root record(s) are selected in the root application; linked "
                    + "applications deliver the records related to them."
                    : "At most " + maxRows + " eligible driver record(s) will seed each application DataScope."));
        }
        return List.copyOf(checks);
    }

    /**
     * Preflight for coordinated cross-application extraction: every relational application of the plan must be
     * reachable from the root application through enabled relationships, and linked keys must be transformed the
     * same way on both sides. Null when the plan has fewer than two relational applications or no architecture.
     */
    private Map<String, Object> crossApplicationPreflight(BusinessEntityService.BusinessEntityDetail detail,
                                                          String operation,
                                                          List<Map<String, Object>> applicationSlices,
                                                          ArchitectureExecutionContext architecture) {
        if (!architecture.configured()) return null;
        LinkedHashSet<String> units = new LinkedHashSet<>();
        Map<String, String> labels = new LinkedHashMap<>();
        for (Map<String, Object> slice : applicationSlices) {
            if ("MAINFRAME".equals(slice.get("engine")) || slice.get("datasetId") == null) continue;
            String unit = String.valueOf(slice.get("datasetId"));
            units.add(unit);
            labels.putIfAbsent(unit, blankToDefault(mapText(slice, "label"), "DataScope " + unit));
        }
        if (units.size() < 2) return null;
        Map<String, String> appToUnit = new LinkedHashMap<>();
        Long primary = detail.entity().getPrimaryDatasetId();
        for (BusinessEntityMemberEntity member : detail.members()) {
            if (!member.isIncludeInSubset()) continue;
            String app = blank(member.getApplicationId());
            Long datasetId = firstNonNull(member.getDatasetId(), primary);
            if (app != null && datasetId != null) appToUnit.putIfAbsent(app, String.valueOf(datasetId));
        }
        String rootApp = architecture.root() == null || architecture.root().get("sliceId") == null
                ? null : blank(String.valueOf(architecture.root().get("sliceId")));
        List<CrossApplicationTopology.Link> links = CrossApplicationTopology.linksFromMaps(architecture.relationships());
        CrossApplicationTopology.Analysis analysis =
                CrossApplicationTopology.analyze(rootApp, appToUnit, units, links, labels);
        List<String> problems = new ArrayList<>(analysis.blockers());
        if (analysis.linked()) {
            problems.addAll(CrossApplicationTopology.maskingConflicts(analysis.crossLinks(),
                    resolveFieldActions(architecture.fieldRules(), operation)));
        }
        if (!analysis.linked() && problems.isEmpty()) {
            return preflight("CROSS_APPLICATION_KEYS", "FAILED", units.size() + " applications run in this plan but "
                    + "no enabled relationship links them. Each would select its own unrelated records. Link the "
                    + "applications to the root entity, or run them as separate plans.");
        }
        if (!problems.isEmpty()) return preflight("CROSS_APPLICATION_KEYS", "FAILED", String.join(" ", problems));
        return preflight("CROSS_APPLICATION_KEYS", "PASSED", "Root keys from "
                + labels.getOrDefault(analysis.rootUnit(), analysis.rootUnit()) + " are selected once and passed to "
                + (analysis.order().size() - 1) + " linked application(s) through " + analysis.crossLinks().size()
                + " relationship(s); linked key columns share one masking salt.");
    }

    private static List<String> missingSyntheticRelationshipScalarMappings(
            List<Map<String, Object>> relationships,
            List<Map<String, Object>> fieldRules) {
        Set<String> scalarMappings = Optional.ofNullable(fieldRules).orElse(List.of()).stream()
                .filter(rule -> blank(mapText(rule, "fieldPath")) == null)
                .filter(BusinessEntityEnterpriseService::hasCopySafeSyntheticGenerator)
                .map(BusinessEntityEnterpriseService::syntheticScalarMappingKey)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<String, String> activeEndpoints = new LinkedHashMap<>();
        for (Map<String, Object> relationship : Optional.ofNullable(relationships).orElse(List.of())) {
            if (!activeArchitectureRelationship(relationship)) continue;
            String kind = upperDefault(mapText(relationship, "kind"), "PARENT_CHILD");
            if (!Set.of("PARENT_CHILD", "SAME_AS").contains(kind)) continue;
            addSyntheticRelationshipEndpoint(activeEndpoints,
                    mapText(relationship, "parentSliceId"), mapText(relationship, "parentTable"),
                    mapText(relationship, "parentColumn"));
            addSyntheticRelationshipEndpoint(activeEndpoints,
                    mapText(relationship, "childSliceId"), mapText(relationship, "childTable"),
                    mapText(relationship, "childColumn"));
        }
        return activeEndpoints.entrySet().stream()
                .filter(entry -> !scalarMappings.contains(entry.getKey()))
                .map(Map.Entry::getValue)
                .toList();
    }

    static final String ROW_DERIVED_MESSAGE = "Row-derived generators (TEMPLATE, COPY, CASE, DATE_AFTER, LOOKUP, API) "
            + "and REFERENCE_TABLE are unavailable in source-copy operations; use synthetic generation for: ";

    /** GENERATE rules whose generator reads other row fields (and, when asked, ones with no generator at all). */
    private static List<String> rowDerivedGeneratorFields(List<Map<String, Object>> rules, boolean includeMissing) {
        return rules.stream()
                .filter(rule -> "GENERATE".equalsIgnoreCase(String.valueOf(rule.get("executionAction"))))
                .filter(rule -> (includeMissing || blank(mapText(rule, "generator")) != null) && !hasCopySafeSyntheticGenerator(rule))
                .map(rule -> String.valueOf(rule.get("table")) + "." + String.valueOf(rule.get("column"))
                        + (blank(mapText(rule, "fieldPath")) == null ? "" : " " + mapText(rule, "fieldPath")))
                .toList();
    }

    private static boolean hasCopySafeSyntheticGenerator(Map<String, Object> fieldRule) {
        if (!"GENERATE".equalsIgnoreCase(mapText(fieldRule, "executionAction"))) return false;
        String generator = blank(mapText(fieldRule, "generator"));
        return generator != null
                && !SOURCE_DEPENDENT_SYNTHETIC_GENERATORS.contains(generator.toUpperCase(Locale.ROOT));
    }

    private static void addSyntheticRelationshipEndpoint(Map<String, String> endpoints,
                                                         String sliceId,
                                                         String table,
                                                         String column) {
        String key = syntheticScalarMappingKey(sliceId, table, column);
        if (key == null) return;
        endpoints.putIfAbsent(key, sliceId.trim() + "." + table.trim() + "." + column.trim());
    }

    private static String syntheticScalarMappingKey(Map<String, Object> fieldRule) {
        return syntheticScalarMappingKey(mapText(fieldRule, "sliceId"), mapText(fieldRule, "table"),
                mapText(fieldRule, "column"));
    }

    private static String syntheticScalarMappingKey(String sliceId, String table, String column) {
        String normalizedSlice = blank(sliceId);
        String normalizedTable = blank(table);
        String normalizedColumn = blank(column);
        if (normalizedSlice == null || normalizedTable == null || normalizedColumn == null) return null;
        return normalizedSlice.toLowerCase(Locale.ROOT) + "\u001f"
                + normalizedTable.toLowerCase(Locale.ROOT) + "\u001f"
                + normalizedColumn.toLowerCase(Locale.ROOT);
    }

    private ArchitectureExecutionContext architectureExecutionContext(
            BusinessEntityService.BusinessEntityDetail detail, String operation) {
        BusinessEntityDefinitionEntity entity = detail.entity();
        String raw = blank(entity.getArchitectureJson());
        if (raw == null) {
            return new ArchitectureExecutionContext(false, safe(entity.getStatus()), entity.getCurrentVersionNo(),
                    provisioningMode(operation), Map.of(), List.of(), List.of(), List.of(), List.of());
        }
        JsonNode workspace = readJson(raw, "Entity Architecture workspace");
        if (!workspace.isObject()) throw ApiException.bad("Saved Entity Architecture workspace is invalid.");
        List<Map<String, Object>> relationships = jsonObjectList(workspace.path("relationships"));
        List<Map<String, Object>> fieldRules = jsonObjectList(workspace.path("fieldRules"));
        List<Map<String, Object>> tablePlans = jsonObjectList(workspace.path("tablePlans"));
        Map<String, Object> root = workspace.path("root").isObject()
                ? json.convertValue(workspace.path("root"),
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}) : Map.of();
        String configuredPlanMode = upperDefault(text(workspace, "planMode", entity.getArchitecturePlanMode()),
                provisioningMode(operation));
        List<String> order = topologicalArchitectureOrder(workspace.path("applications"), relationships);
        return new ArchitectureExecutionContext(true, safe(entity.getStatus()), entity.getCurrentVersionNo(),
                configuredPlanMode, root, relationships, fieldRules, tablePlans, order);
    }

    private ArchitectureExecutionContext reviewedGenerationContext(ArchitectureExecutionContext source,
                                                                    ReviewedGenerationDesign design) {
        if (!source.configured() || source.versionNo() != design.architectureVersion())
            throw ApiException.conflict("The published Entity Architecture changed since generation review");
        if (design.rowsByTable() == null || design.rowsByTable().isEmpty()
                || design.fieldRules() == null || design.fieldRules().isEmpty())
            throw ApiException.bad("Review at least one table and its generation rules");
        if (design.rowsByTable().values().stream().anyMatch(count -> count == null || count < 1 || count > 50_000))
            throw ApiException.bad("Each selected table must have between 1 and 50,000 generated rows");
        Set<String> selected = design.rowsByTable().keySet();
        List<Map<String, Object>> allRelationships = new ArrayList<>(source.relationships());
        if (design.identityLinks() != null) for (EntityArchitectureService.Relationship link : design.identityLinks())
            allRelationships.add(json.convertValue(link,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
        List<Map<String, Object>> relationships = allRelationships.stream().filter(link ->
                selected.contains(generationTableKey(mapText(link, "parentSliceId"), mapText(link, "parentTable")))
                && selected.contains(generationTableKey(mapText(link, "childSliceId"), mapText(link, "childTable")))).toList();
        List<Map<String, Object>> rules = design.fieldRules().stream().map(rule ->
                json.convertValue(rule, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}))
                .filter(rule -> selected.contains(generationTableKey(mapText(rule, "sliceId"), mapText(rule, "table"))))
                .toList();
        return new ArchitectureExecutionContext(source.configured(), source.status(), source.versionNo(),
                "GENERATE", source.root(), relationships, rules, source.tablePlans(), source.executionOrder());
    }

    private static String generationTableKey(String application, String table) {
        return safe(application).toLowerCase(Locale.ROOT) + "." + safe(table).toLowerCase(Locale.ROOT);
    }

    private List<Map<String, Object>> resolveFieldActions(List<Map<String, Object>> configured, String operation) {
        if (configured == null || configured.isEmpty()) return List.of();
        String op = canonicalOperation(operation);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> source : configured) {
            Map<String, Object> rule = new LinkedHashMap<>(source);
            String configuredAction = upperDefault(source.get("executionAction") == null
                    ? null : String.valueOf(source.get("executionAction")), "PASSTHROUGH");
            String effective = switch (op) {
                case "EXTRACT_ONLY" -> "PASSTHROUGH";
                case "SYNTHETIC", "SYNTHETIC_LOOKALIKE" -> "SUPPRESS".equals(configuredAction)
                        ? "SUPPRESS" : "GENERATE";
                default -> configuredAction;
            };
            rule.put("configuredExecutionAction", configuredAction);
            rule.put("effectiveExecutionAction", effective);
            rule.put("executionAction", effective);
            out.add(rule);
        }
        return List.copyOf(out);
    }

    private static String resolvedProvisioningMode(String operation, String architecturePlanMode) {
        String op = canonicalOperation(operation);
        return switch (op) {
            case "EXTRACT_ONLY" -> "PASSTHROUGH";
            case "SYNTHETIC", "SYNTHETIC_LOOKALIKE" -> "GENERATE";
            case "HYBRID" -> "MIXED";
            default -> upperDefault(architecturePlanMode, "MASK");
        };
    }

    private List<Map<String, Object>> jsonObjectList(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        return json.convertValue(node,
                new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {});
    }

    private List<String> topologicalArchitectureOrder(JsonNode applications,
                                                       List<Map<String, Object>> relationships) {
        LinkedHashSet<String> nodes = new LinkedHashSet<>();
        if (applications != null && applications.isArray()) {
            for (JsonNode app : applications) {
                String slice = text(app, "id", "application");
                for (JsonNode table : app.path("tables")) nodes.add(slice + "." + table.asText());
            }
        }
        Map<String, LinkedHashSet<String>> outgoing = new LinkedHashMap<>();
        Map<String, Integer> indegree = new LinkedHashMap<>();
        nodes.forEach(node -> indegree.put(node, 0));
        for (Map<String, Object> relationship : relationships) {
            if (Boolean.FALSE.equals(relationship.get("enabled"))
                    || "NONE".equalsIgnoreCase(String.valueOf(relationship.get("preference")))) continue;
            String parent = relationship.get("parentSliceId") + "." + relationship.get("parentTable");
            String child = relationship.get("childSliceId") + "." + relationship.get("childTable");
            if (!nodes.contains(parent) || !nodes.contains(child) || parent.equals(child)) continue;
            if (outgoing.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(child)) {
                indegree.put(child, indegree.getOrDefault(child, 0) + 1);
            }
        }
        ArrayDeque<String> ready = new ArrayDeque<>();
        indegree.forEach((node, degree) -> { if (degree == 0) ready.add(node); });
        List<String> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            String node = ready.removeFirst();
            ordered.add(node);
            for (String child : outgoing.getOrDefault(node, new LinkedHashSet<>())) {
                int next = indegree.computeIfPresent(child, (ignored, degree) -> degree - 1);
                if (next == 0) ready.addLast(child);
            }
        }
        // Cycles are valid in some physical schemas. Preserve deterministic member order for the
        // strongly-connected remainder; loaders can then use deferred/disabled constraints.
        nodes.stream().filter(node -> !ordered.contains(node)).forEach(ordered::add);
        return List.copyOf(ordered);
    }

    private static Map<String, Object> preflight(String name, String status, String message) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("status", status);
        row.put("message", message);
        return row;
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
        Map<String, Object> context = new LinkedHashMap<>();
        if (result != null) {
            copyLogContext(result, context, "sliceNo", "sliceCount", "required", "plannedRows",
                    "rowsProcessed", "approvalStatus");
            Object label = firstNonNull(result.get("applicationSliceLabel"), result.get("name"));
            if (label != null) context.put("applicationLabel", String.valueOf(label));
        }
        context.put("engineStatus", upperDefault(engineStatus, "SUBMITTED"));
        executionLog(entityId, planId, id, engine, engineRunId, "APPLICATION",
                result == null || result.get("applicationSlice") == null
                        ? null : String.valueOf(result.get("applicationSlice")),
                null, "CHILD_RUN_RECORDED", "INFO", runStatus(engineStatus),
                "Application child run recorded", null, context);
    }

    private void executionLog(Long entityId, Long planId, Long executionRunId,
                              String engine, String engineRunId, String scope, String applicationSlice,
                              String table, String eventType, String level, String status, String message,
                              String errorCode, Map<String, ?> context) {
        if (executionLogs == null) return;
        executionLogs.append(entityId, planId, executionRunId, engine, engineRunId, scope,
                applicationSlice, table, eventType, level, status, message, errorCode, context);
    }

    private static void copyLogContext(Map<String, Object> source, Map<String, Object> target,
                                       String... keys) {
        if (source == null || target == null || keys == null) return;
        for (String key : keys) {
            Object value = source.get(key);
            if (value != null) target.put(key, value);
        }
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
        if ("CANCELLED".equals(status)) status = "CANCELED";
        if (Set.of("FAILED", "ERROR", "CANCELED", "REJECTED", "COMPLETED", "AWAITING_APPROVAL")
                .contains(status)) return status;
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
        row.put("applicationId", safe(m.getApplicationId()));
        row.put("role", safe(m.getLogicalRole()));
        row.put("systemName", safe(m.getSystemName()));
        row.put("table", safe(m.getTableName()));
        row.put("tableAlias", safe(m.getTableAlias()));
        row.put("dataSourceId", m.getDataSourceId());
        row.put("schema", safe(m.getSchemaName()));
        row.put("datasetId", m.getDatasetId());
        row.put("keyColumns", safe(m.getKeyColumns()));
        row.put("joinToRole", safe(m.getJoinToRole()));
        row.put("compiledFilterExpr", blank(m.getCompiledFilterExpr()));
        row.put("traversalStrategy", upperDefault(m.getTraversalStrategy(), "INHERIT"));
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

    private Map<String, Object> requireRequirementPlan(Long planId, String contractFingerprint) {
        Map<String, Object> plan = getExecutionPlan(planId);
        Map<String, Object> frozen = readJsonObject(plan.get("planJson"));
        if (!(frozen.get("requirementContract") instanceof Map<?, ?>)) {
            throw ApiException.conflict("Execution plan is not a Requirement Studio fulfillment");
        }
        String expected = required(mapText(frozen, "requirementContractFingerprint"),
                "Requirement contract fingerprint");
        if (!sameText(expected, required(contractFingerprint, "Requirement contract fingerprint"))) {
            throw ApiException.forbidden("Requirement fulfillment does not own this execution plan");
        }
        return plan;
    }

    private void rejectGenericRequirementPlanAccess(Map<String, Object> plan) {
        if (readJsonObject(plan.get("planJson")).get("requirementContract") instanceof Map<?, ?>) {
            throw ApiException.forbidden("Requirement Studio execution details and artifacts are private to the "
                    + "authorized fulfillment route");
        }
    }

    private static boolean executionPlanIsTemplate(Map<String, Object> plan) {
        if (plan == null) return false;
        return "TEMPLATE".equalsIgnoreCase(String.valueOf(plan.get("mode")))
                || "TEMPLATE".equalsIgnoreCase(String.valueOf(plan.get("status")));
    }

    private void assertGovernanceDecisionAllowed(Map<String, Object> request) {
        if (!"EXECUTION_PLAN".equalsIgnoreCase(String.valueOf(request.get("objectType")))) return;
        Long planId = num(request.get("objectId"));
        if (planId == null) throw ApiException.bad("Governance request is missing its execution plan reference.");
        Map<String, Object> plan = getExecutionPlan(planId);
        rejectGenericRequirementPlanAccess(plan);
        if (executionPlanIsTemplate(plan)) {
            throw ApiException.conflict("Saved job templates cannot be approved or rejected. "
                    + "Load the saved job and build a new execution plan first.");
        }
    }

    private void assertFrozenArchitectureStillCurrent(Map<String, Object> plan,
                                                       BusinessEntityService.BusinessEntityDetail detail) {
        JsonNode frozen = readJson(plan.get("planJson"), "execution plan");
        if (!frozen.path("architectureConfigured").asBoolean(false)) return;

        BusinessEntityDefinitionEntity current = detail.entity();
        if (!"PUBLISHED".equalsIgnoreCase(current.getStatus())) {
            throw ApiException.conflict("Execution plan is stale: Entity Architecture " + current.getId()
                    + " is no longer published. Publish the draft and build a new execution plan.");
        }
        JsonNode frozenVersionNode = frozen.path("architectureVersionNo");
        if (!frozenVersionNode.canConvertToInt()) {
            throw ApiException.conflict("Execution plan is missing its frozen Entity Architecture version. Build a new plan.");
        }
        int frozenVersion = frozenVersionNode.intValue();
        if (current.getCurrentVersionNo() != frozenVersion
                || (current.getPublishedVersionNo() != null && current.getPublishedVersionNo() != frozenVersion)) {
            throw ApiException.conflict("Execution plan is stale: it was approved for Entity Architecture version "
                    + frozenVersion + " but version " + current.getCurrentVersionNo()
                    + " is current. Build and approve a new execution plan.");
        }

        JsonNode frozenMembersNode = frozen.path("members");
        if (!frozenMembersNode.isArray()) {
            throw ApiException.conflict("Execution plan is missing its frozen application members. Build a new plan.");
        }
        List<ExecutionMemberIdentity> frozenMembers = new ArrayList<>();
        for (JsonNode member : frozenMembersNode) frozenMembers.add(memberIdentity(member));
        List<ExecutionMemberIdentity> currentMembers = detail.members().stream()
                .map(this::memberIdentity).toList();
        if (frozenMembers.size() != currentMembers.size()
                || !new LinkedHashSet<>(frozenMembers).equals(new LinkedHashSet<>(currentMembers))) {
            throw ApiException.conflict("Execution plan is stale: its application member or DataScope identity no longer "
                    + "matches the published architecture. Build and approve a new execution plan.");
        }
    }

    private ExecutionMemberIdentity memberIdentity(JsonNode member) {
        return new ExecutionMemberIdentity(
                member.path("memberId").canConvertToLong() ? member.path("memberId").longValue() : null,
                identityPart(text(member, "applicationId", null)),
                member.path("dataSourceId").canConvertToLong() ? member.path("dataSourceId").longValue() : null,
                identityPart(text(member, "schema", null)),
                identityPart(text(member, "table", null)),
                member.path("datasetId").canConvertToLong() ? member.path("datasetId").longValue() : null);
    }

    private ExecutionMemberIdentity memberIdentity(BusinessEntityMemberEntity member) {
        return new ExecutionMemberIdentity(member.getId(), identityPart(member.getApplicationId()),
                member.getDataSourceId(), identityPart(member.getSchemaName()), identityPart(member.getTableName()),
                member.getDatasetId());
    }

    private static String identityPart(String value) {
        String normalized = blank(value);
        return normalized == null ? "" : normalized.toLowerCase(Locale.ROOT);
    }

    private LaunchRequest effectiveLaunchRequest(Map<String, Object> plan, LaunchRequest request) {
        LaunchRequest supplied = request == null
                ? new LaunchRequest(null, null, null, null, null, null, null, null, null, null, null, null, List.of())
                : request;

        JsonNode frozenPlan = readJson(plan.get("planJson"), "execution plan");
        boolean requirementFulfillment = frozenPlan.path("requirementContract").isObject();
        String frozenFilter = text(frozenPlan, "requestFilter", null);
        JsonNode slices = frozenPlan.path("applicationSlices");
        Integer frozenMaxRows = frozenPlan.path("maxRows").canConvertToInt()
                ? frozenPlan.path("maxRows").intValue() : null;
        boolean frozenRowLimit = frozenMaxRows != null || (frozenPlan.has("maxRows")
                && frozenPlan.path("architectureConfigured").asBoolean(false));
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
                        !slice.has("required") || slice.path("required").asBoolean(true),
                        slice.hasNonNull("targetTableMappings")
                                ? json.convertValue(slice.get("targetTableMappings"), Object.class) : Map.of(),
                        slice.hasNonNull("targetColumnMappings")
                                ? json.convertValue(slice.get("targetColumnMappings"), Object.class) : List.of(),
                        text(slice, "requestedLoaderStrategy", "AUTO"),
                        slice.hasNonNull("validationRules")
                                ? json.convertValue(slice.get("validationRules"), Object.class) : List.of(),
                        text(slice, "targetType", "DATABASE"),
                        slice.hasNonNull("outputConfiguration")
                                ? json.convertValue(slice.get("outputConfiguration"), Object.class) : Map.of(),
                        slice.path("confirmInPlaceSubsetDelete").asBoolean(false)));
            }
        }
        if (frozenRoutes.isEmpty() && !frozenRowLimit) return supplied;
        if (!frozenRoutes.isEmpty()) {
            assertNoApplicationRouteOverride(supplied.applicationTargets(), frozenRoutes);
        }
        if (frozenRowLimit && supplied.maxRows() != null
                && !Objects.equals(frozenMaxRows, supplied.maxRows())) {
            throw ApiException.conflict("The root-record limit is frozen in the approved execution plan. "
                    + "Build and approve a new plan to change it.");
        }
        if (requirementFulfillment && blank(supplied.filter()) != null
                && !sameText(supplied.filter(), frozenFilter)) {
            throw ApiException.conflict("The requirement criteria are frozen in the approved execution plan. "
                    + "Create and approve a new requirement revision to change them.");
        }
        return new LaunchRequest(
                supplied.targetDataSourceId(), supplied.targetSchema(), supplied.policyId(), supplied.maskingSeed(),
                supplied.loadAction(), supplied.targetPrep(), frozenRowLimit ? frozenMaxRows : supplied.maxRows(),
                supplied.rowCount(), supplied.seed(), supplied.executionMode(), supplied.lookalikeProfileId(),
                requirementFulfillment ? frozenFilter : supplied.filter(),
                frozenRoutes.isEmpty() ? supplied.applicationTargets() : frozenRoutes);
    }

    private void assertNoApplicationRouteOverride(List<ApplicationTargetRequest> suppliedRoutes,
                                                   List<ApplicationTargetRequest> frozenRoutes) {
        if (suppliedRoutes == null || suppliedRoutes.isEmpty()) return;
        if (suppliedRoutes.size() != frozenRoutes.size()) {
            throw frozenRouteConflict();
        }
        for (ApplicationTargetRequest frozen : frozenRoutes) {
            List<ApplicationTargetRequest> matches = suppliedRoutes.stream()
                    .filter(Objects::nonNull)
                    .filter(route -> Objects.equals(route.datasetId(), frozen.datasetId())
                            || (route.datasetId() == null && sameText(route.systemName(), frozen.systemName())))
                    .toList();
            if (matches.size() != 1 || overridesFrozenRoute(matches.get(0), frozen)) {
                throw frozenRouteConflict();
            }
        }
    }

    private boolean overridesFrozenRoute(ApplicationTargetRequest supplied, ApplicationTargetRequest frozen) {
        if (supplied.datasetId() != null && !Objects.equals(supplied.datasetId(), frozen.datasetId())) return true;
        BusinessEntityExecutionOutputService.ValidatedTarget suppliedTarget = validatedTargetContract(supplied);
        BusinessEntityExecutionOutputService.ValidatedTarget frozenTarget = validatedTargetContract(frozen);
        if (!suppliedTarget.targetType().equals(frozenTarget.targetType())) return true;
        if (supplied.targetDataSourceId() != null
                && !Objects.equals(supplied.targetDataSourceId(), frozen.targetDataSourceId())) return true;
        if (blank(supplied.targetSchema()) != null && !sameText(supplied.targetSchema(), frozen.targetSchema())) return true;
        if (supplied.policyId() != null && !Objects.equals(supplied.policyId(), frozen.policyId())) return true;
        if (blank(supplied.loadAction()) != null
                && !upperDefault(supplied.loadAction(), "REPLACE").equals(upperDefault(frozen.loadAction(), "REPLACE"))) return true;
        if (blank(supplied.targetPrep()) != null
                && !upperDefault(supplied.targetPrep(), "DELETE").equals(upperDefault(frozen.targetPrep(), "DELETE"))) return true;
        if (supplied.batchSize() != null && !Objects.equals(supplied.batchSize(), frozen.batchSize())) return true;
        if (supplied.required() != null
                && !Objects.equals(supplied.required(), !Boolean.FALSE.equals(frozen.required()))) return true;
        if (supplied.confirmInPlaceSubsetDelete() != null
                && !Objects.equals(supplied.confirmInPlaceSubsetDelete(),
                Boolean.TRUE.equals(frozen.confirmInPlaceSubsetDelete()))) return true;
        if (supplied.targetTableMappings() != null
                && !normalizeTargetTableMappings(supplied.targetTableMappings()).isEmpty()
                && !canonicalTargetMappings(supplied.targetTableMappings())
                .equals(canonicalTargetMappings(frozen.targetTableMappings()))) return true;
        if (supplied.targetColumnMappings() != null
                && !normalizeTargetColumnMappings(supplied.targetColumnMappings()).isEmpty()
                && !canonicalTargetColumnMappings(supplied.targetColumnMappings())
                .equals(canonicalTargetColumnMappings(frozen.targetColumnMappings()))) return true;
        if (blank(supplied.loaderStrategy()) != null
                && !upperDefault(supplied.loaderStrategy(), "AUTO")
                .equals(upperDefault(frozen.loaderStrategy(), "AUTO"))) return true;
        if (supplied.outputConfiguration() != null
                && supplied.outputConfiguration() instanceof Map<?, ?> map && !map.isEmpty()
                && !json.valueToTree(suppliedTarget.configuration())
                .equals(json.valueToTree(frozenTarget.configuration()))) return true;
        return supplied.validationRules() != null
                && !normalizeValidationRules(supplied.validationRules()).isEmpty()
                && !canonicalValidationRules(supplied.validationRules())
                .equals(canonicalValidationRules(frozen.validationRules()));
    }

    private Map<String, String> canonicalTargetMappings(Object raw) {
        Map<String, String> normalized = new LinkedHashMap<>();
        normalizeTargetTableMappings(raw).forEach((source, target) ->
                normalized.put(source.toLowerCase(Locale.ROOT), target));
        return Map.copyOf(normalized);
    }

    private Set<String> canonicalTargetColumnMappings(Object raw) {
        return normalizeTargetColumnMappings(raw).stream()
                .map(mapping -> physicalColumnMappingKey(mapping.sourceTable(), mapping.sourceColumn()) + "\u0000"
                        + safe(mapping.targetTable()).toLowerCase(Locale.ROOT) + "\u0000"
                        + safe(mapping.targetColumn()).toLowerCase(Locale.ROOT) + "\u0000"
                        + mapping.effectiveAction())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private Set<String> canonicalValidationRules(Object raw) {
        return normalizeValidationRules(raw).stream()
                .map(value -> value.toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static boolean sameText(String left, String right) {
        String l = blank(left);
        String r = blank(right);
        return l == null ? r == null : r != null && l.equalsIgnoreCase(r);
    }

    private static ApiException frozenRouteConflict() {
        return ApiException.conflict("Application target routes are frozen in the approved execution plan. "
                + "Build and approve a new plan to change a target, schema, mapping, loader, or validation contract.");
    }

    private void applyGovernanceDecisionToObject(Map<String, Object> request, Long requestId, String decision) {
        if (!"EXECUTION_PLAN".equalsIgnoreCase(String.valueOf(request.get("objectType")))) return;
        Long planId = num(request.get("objectId"));
        if (planId == null) return;
        String planStatus = "APPROVED".equalsIgnoreCase(decision) ? "APPROVED" : "REJECTED";
        jdbc.update("UPDATE be_entity_execution_plans SET status = ?, approved_request_id = ?, updated_at = ? "
                        + "WHERE id = ? AND UPPER(COALESCE(mode, '')) <> 'TEMPLATE' "
                        + "AND UPPER(COALESCE(status, '')) <> 'TEMPLATE'",
                planStatus, "APPROVED".equals(planStatus) ? requestId : null, ts(Instant.now()), planId);
        executionLog(num(request.get("entityId")), planId, null, null, null,
                "COORDINATOR", null, null,
                "APPROVED".equals(planStatus) ? "PLAN_APPROVED" : "PLAN_REJECTED",
                "APPROVED".equals(planStatus) ? "INFO" : "WARN", planStatus,
                "APPROVED".equals(planStatus) ? "Execution plan approved" : "Execution plan rejected",
                null, Map.of("approvalStatus", planStatus));
    }

    private String aggregateApplicationStatus(List<Map<String, Object>> applications,
                                              List<Map<String, Object>> evidence) {
        if (applications == null || applications.isEmpty()) {
            if (evidence == null || evidence.isEmpty()) return "NOT_STARTED";
            boolean failed = evidence.stream().anyMatch(row -> retryableProvisionStatus(String.valueOf(row.get("status"))));
            if (failed) return "FAILED";
            boolean completed = evidence.stream().allMatch(row -> "COMPLETED".equalsIgnoreCase(String.valueOf(row.get("status"))));
            return completed ? "COMPLETED" : "RUNNING";
        }
        Set<String> success = Set.of("COMPLETED", "SUCCESS", "SUCCEEDED");
        Set<String> active = Set.of("RUNNING", "STARTED", "QUEUED", "PENDING", "AWAITING_APPROVAL");
        boolean anySuccess = applications.stream()
                .anyMatch(row -> success.contains(upperDefault(String.valueOf(row.get("status")), "PENDING")));
        boolean requiredFailure = applications.stream().anyMatch(row ->
                !Boolean.FALSE.equals(row.get("required"))
                        && retryableProvisionStatus(String.valueOf(row.get("status"))));
        boolean optionalFailure = applications.stream().anyMatch(row ->
                Boolean.FALSE.equals(row.get("required"))
                        && retryableProvisionStatus(String.valueOf(row.get("status"))));
        if (requiredFailure) return anySuccess ? "PARTIAL_FAILED" : "FAILED";
        boolean canceled = applications.stream().anyMatch(row -> Set.of("CANCELED", "CANCELLED")
                .contains(upperDefault(String.valueOf(row.get("status")), "PENDING")));
        if (canceled) return anySuccess ? "PARTIAL_FAILED" : "CANCELLED";
        boolean allRequiredComplete = applications.stream()
                .filter(row -> !Boolean.FALSE.equals(row.get("required")))
                .allMatch(row -> success.contains(upperDefault(String.valueOf(row.get("status")), "PENDING")));
        if (allRequiredComplete && optionalFailure) return "COMPLETED_WITH_WARNINGS";
        if (applications.stream().allMatch(row -> success.contains(
                upperDefault(String.valueOf(row.get("status")), "PENDING")))) return "COMPLETED";
        if (applications.stream().anyMatch(row -> active.contains(
                upperDefault(String.valueOf(row.get("status")), "PENDING")))) return "RUNNING";
        return "RUNNING";
    }

    private static boolean retryableProvisionStatus(String status) {
        return Set.of("FAILED", "ERROR", "CANCELED", "CANCELLED", "REJECTED")
                .contains(upperDefault(status, "UNKNOWN"));
    }

    private static boolean successfulExecutionStatus(String status) {
        return Set.of("COMPLETED", "SUCCESS", "SUCCEEDED", "DONE")
                .contains(upperDefault(status, "UNKNOWN"));
    }

    private static String applicationTargetType(Map<String, Object> application) {
        String type = upperDefault(mapText(application, "targetType"), "DATABASE");
        return "SQL".equals(type) ? "SQL_SCRIPT" : type;
    }

    private Map<String, Object> currentOutputArtifact(Map<String, Object> application,
                                                      String targetType,
                                                      List<Map<String, Object>> artifacts) {
        String slice = blank(mapText(application, "applicationSlice"));
        String runId = blank(firstNonNull(application.get("runId"), application.get("engineRunId")) == null
                ? null : String.valueOf(firstNonNull(application.get("runId"), application.get("engineRunId"))));
        if (slice == null || runId == null) return Map.of();
        Map<String, Object> prior = application.get("outputEvidence") instanceof Map<?, ?> raw
                ? json.convertValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {})
                : Map.of();
        Long expectedArtifactId = num(prior.get("artifactId"));
        return artifacts.stream().filter(artifact -> {
                    String artifactType = upperDefault(mapText(artifact, "targetType"), "");
                    if ("SQL".equals(artifactType)) artifactType = "SQL_SCRIPT";
                    if (!targetType.equals(artifactType)) return false;
                    if (!sameText(slice, mapText(artifact, "applicationSlice"))) return false;
                    if (!sameText(runId, mapText(artifact, "engineRunId"))) return false;
                    return expectedArtifactId == null || Objects.equals(expectedArtifactId, num(artifact.get("artifactId")));
                })
                .max(Comparator.comparingLong(artifact -> Optional.ofNullable(num(artifact.get("artifactId"))).orElse(-1L)))
                .orElse(Map.of());
    }

    private boolean validOutputArtifact(String targetType,
                                        Map<String, Object> application,
                                        Map<String, Object> artifact) {
        if (artifact.isEmpty() || num(artifact.get("artifactId")) == null) return false;
        Long rowCount = num(artifact.get("rowCount"));
        String sha = blank(mapText(artifact, "sha256"));
        Instant expiresAt;
        try { expiresAt = Instant.parse(mapText(artifact, "expiresAt")); }
        catch (Exception ignored) { return false; }
        if (rowCount == null || rowCount < 0 || sha == null || !sha.matches("(?i)[0-9a-f]{64}")
                || expiresAt == null || !expiresAt.isAfter(Instant.now())) return false;
        Long expectedRows = num(application.get("rowsProcessed"));
        if (expectedRows != null && !expectedRows.equals(rowCount)) return false;

        Map<String, Object> prior = application.get("outputEvidence") instanceof Map<?, ?> raw
                ? json.convertValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {})
                : Map.of();
        if (prior.get("artifactId") != null && !Objects.equals(num(prior.get("artifactId")), num(artifact.get("artifactId")))) {
            return false;
        }
        if (blank(mapText(prior, "sha256")) != null && !sameText(mapText(prior, "sha256"), sha)) return false;

        if ("HTTP_API".equals(targetType)) {
            Long delivered = num(artifact.get("deliveredRows"));
            Long httpStatus = num(artifact.get("httpStatus"));
            return "DELIVERED".equals(upperDefault(mapText(artifact, "status"), ""))
                    && "DELIVERED".equals(upperDefault(mapText(artifact, "deliveryStatus"), ""))
                    && delivered != null && delivered.equals(rowCount)
                    && httpStatus != null && httpStatus >= 200 && httpStatus < 300;
        }
        return "READY".equals(upperDefault(mapText(artifact, "status"), ""));
    }

    private List<String> incompleteTableStates(Object raw) {
        if (!(raw instanceof List<?> rows)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            String table = row.get("table") == null ? null : String.valueOf(row.get("table"));
            if (table == null || "__meta__".equals(table)) continue;
            String state = upperDefault(row.get("state") == null ? null : String.valueOf(row.get("state")), "UNKNOWN");
            if (!Set.of("DONE", "COMPLETED", "SUCCESS", "SUCCEEDED").contains(state)) {
                out.add(table + "=" + state);
            }
        }
        return List.copyOf(out);
    }

    private boolean hasConflictEvidence(Object raw) {
        if (raw == null || blank(String.valueOf(raw)) == null) return false;
        JsonNode node = readJson(raw, "constraint conflict evidence");
        return !(node.isObject() && node.isEmpty()) && !(node.isArray() && node.isEmpty()) && !node.isNull();
    }

    private static Map<String, Object> reconciliationContract(String name, String status,
                                                               boolean required, String message) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("status", status);
        row.put("required", required);
        row.put("message", message);
        return row;
    }

    private static List<Long> asLongList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream().map(BusinessEntityEnterpriseService::num)
                .filter(Objects::nonNull).sorted().toList();
    }

    private static List<String> asSortedStringList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream().filter(Objects::nonNull).map(String::valueOf)
                .map(String::trim).filter(value -> !value.isEmpty()).sorted().toList();
    }

    private static List<String> asStringList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream().filter(Objects::nonNull).map(String::valueOf)
                .map(value -> value.trim().toUpperCase(Locale.ROOT)).filter(value -> !value.isEmpty())
                .distinct().toList();
    }

    private static boolean privacyContractPassed(Map<String, Object> application) {
        if (!Boolean.TRUE.equals(application.get("explicitFieldActionContract"))) {
            return application.get("policyId") != null;
        }
        Object raw = application.get("fieldRuleDefinitions");
        if (!(raw instanceof List<?> rules)) return true;
        for (Object item : rules) {
            if (!(item instanceof Map<?, ?> rule)) continue;
            String piiStatus = upperDefault(rule.get("piiStatus") == null ? null
                    : String.valueOf(rule.get("piiStatus")), "");
            String piiType = rule.get("piiType") == null ? null : blank(String.valueOf(rule.get("piiType")));
            boolean approvedPii = Set.of("APPROVED", "ACCEPTED", "CONFIRMED", "MANUAL").contains(piiStatus)
                    || (piiStatus.isEmpty() && piiType != null);
            if (!approvedPii) continue;
            String action = upperDefault(rule.get("executionAction") == null ? null
                    : String.valueOf(rule.get("executionAction")), "PASSTHROUGH");
            if ("PASSTHROUGH".equals(action) || "GENERATE".equals(action)
                    && "REFERENCE_TABLE".equalsIgnoreCase(String.valueOf(rule.get("generator")))) return false;
        }
        return true;
    }

    private List<Map<String, Object>> asMapList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                out.add(json.convertValue(map,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
            }
        }
        return List.copyOf(out);
    }

    private Map<String, Object> readJsonObject(Object value) {
        JsonNode node = readJson(value, "execution evidence");
        if (!node.isObject()) return Map.of();
        return json.convertValue(node, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
    }

    private Object readJsonValue(Object value) {
        if (value == null || blank(String.valueOf(value)) == null) return null;
        JsonNode node = readJson(value, "execution evidence");
        return json.convertValue(node, Object.class);
    }

    private static Map<String, Object> readFieldActions(Map<String, Object> spec) {
        Map<String, Long> counts = new LinkedHashMap<>();
        Object raw = spec.get("fieldRules");
        if (raw instanceof List<?> rules) {
            for (Object item : rules) {
                if (!(item instanceof Map<?, ?> rule)) continue;
                String action = upperDefault(rule.get("executionAction") == null
                        ? null : String.valueOf(rule.get("executionAction")), "PASSTHROUGH");
                counts.put(action, counts.getOrDefault(action, 0L) + 1);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", counts);
        out.put("default", "PASSTHROUGH");
        out.put("mode", spec.getOrDefault("provisioningMode", "PASSTHROUGH"));
        return out;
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
            case "EXECUTION_PLAN" -> {
                Map<String, Object> plan = getExecutionPlan(objectId);
                assertArtifactEntity(plan, entityId, "Execution plan");
                rejectGenericRequirementPlanAccess(plan);
                if (executionPlanIsTemplate(plan)) {
                    throw ApiException.conflict("Saved job templates cannot be submitted for governance approval. "
                            + "Load the saved job and build a new execution plan first.");
                }
            }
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
            if (v instanceof JsonNode node) return node;
            if (v instanceof Map<?, ?> || v instanceof Collection<?>) return json.valueToTree(v);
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
