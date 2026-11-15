package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.dataset.DataSetDefinitionEntity;
import io.forgetdm.dataset.DataSetDefinitionRepository;
import io.forgetdm.dataset.SchemaDriftService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.provision.ProvisionJobEntity;
import io.forgetdm.provision.ProvisioningService;
import io.forgetdm.provision.SyntheticGenService;
import io.forgetdm.provision.loader.NativeLoadRegistry;
import io.forgetdm.mainframe.DataScopeMainframeAssetService;
import io.forgetdm.mainframe.DataScopeMainframeRunService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.GovernedReferenceGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessEntityEnterpriseServiceTest {
    private JdbcTemplate jdbc;
    private BusinessEntityService entities;
    private DataSourceRepository dataSources;
    private AuditService audit;
    private ProvisioningService provisioning;
    private DataSetDefinitionRepository datasets;
    private SchemaDriftService schemaDrift;
    private SyntheticGenService synthetic;
    private NativeLoadRegistry loaders;
    private BusinessEntityCapsuleService capsules;
    private GovernedReferenceGuard references;
    private BusinessEntityEnterpriseService service;
    private BusinessEntityDefinitionEntity entity;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:be_enterprise_ops;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"));
        createTables();
        entities = mock(BusinessEntityService.class);
        dataSources = mock(DataSourceRepository.class);
        audit = mock(AuditService.class);
        provisioning = mock(ProvisioningService.class);
        datasets = mock(DataSetDefinitionRepository.class);
        schemaDrift = mock(SchemaDriftService.class);
        when(schemaDrift.current(anyLong())).thenReturn(Map.of(
                "baselineRequired", false, "blocking", false, "status", "READY"));
        synthetic = mock(SyntheticGenService.class);
        loaders = new NativeLoadRegistry();
        capsules = mock(BusinessEntityCapsuleService.class);
        references = mock(GovernedReferenceGuard.class);
        service = new BusinessEntityEnterpriseService(jdbc, entities, dataSources, audit, provisioning, datasets, schemaDrift, synthetic, loaders,
                capsules, new io.forgetdm.config.ForgeProps(), references,
                mock(DataScopeMainframeAssetService.class), mock(DataScopeMainframeRunService.class));

        entity = new BusinessEntityDefinitionEntity();
        entity.setId(1L);
        entity.setName("Customer 360");
        entity.setDomain("Retail Banking");
        entity.setOwnerUsername("owner1");
        entity.setRootTable("customers");
        entity.setBusinessKeyColumns("customer_id");
        entity.setPrimaryDatasetId(201L);

        BusinessEntityMemberEntity customer = member(11L, 101L, "customers", "customer_id", "customer");
        BusinessEntityMemberEntity account = member(12L, 101L, "accounts", "account_id", "account");
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(entity, List.of(customer, account), null, Map.of(101L, "pg-source")));
        when(dataSources.findAllById(any())).thenReturn(List.of(source(101L, "POSTGRES")));
        when(dataSources.findById(102L)).thenReturn(Optional.of(source(102L, "POSTGRES")));
        when(datasets.findById(201L)).thenReturn(Optional.of(dataset(201L)));
    }

    @Test
    void createsEnterpriseArtifactsAndRunnerPackage() {
        Map<String, Object> catalog = service.syncCatalog(1L);
        assertEquals(3, ((List<?>) catalog.get("catalogAssets")).size());
        Map<String, Object> repeatedCatalog = service.syncCatalog(1L);
        assertEquals(3, ((List<?>) repeatedCatalog.get("catalogAssets")).size());

        Map<String, Object> gov = service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest("BUSINESS_ENTITY", 1L, "RUN", "checker1", "HIGH", "UAT release"));
        assertEquals("PENDING", gov.get("status"));
        Map<String, Object> approved = asUser("checker1", () -> service.approveGovernanceRequest(((Number) gov.get("id")).longValue(),
                new BusinessEntityEnterpriseService.DecisionRequest("checker1", "approved", "signed")));
        assertEquals("APPROVED", approved.get("status"));
        assertNotNull(approved.get("eSignatureHash"));

        Map<String, Object> issue = service.createIssuePackage(1L,
                new BusinessEntityEnterpriseService.IssuePackageRequest("INC-100", "Payment defect", "HIGH", "PROD", "UAT",
                        null, null, "MASKED_SUBSET", "MASK_OR_SYNTHETIC", 24, List.of(Map.of("customer_id", 100))));
        assertEquals("INC-100", issue.get("issueKey"));
        assertTrue(String.valueOf(issue.get("packageManifestJson")).contains("Payment defect"));

        Map<String, Object> lookalike = service.createLookalikeProfile(1L,
                new BusinessEntityEnterpriseService.LookalikeProfileRequest("UAT lookalike", "customer/account shape", "NO_RAW_VALUES", 5000L));
        assertTrue(String.valueOf(lookalike.get("safetyReportJson")).contains("rawValuesStored"));

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Customer release", "SUBSET_MASK", "PROD", "UAT",
                        "PLAN_ONLY", ((Number) issue.get("id")).longValue(), ((Number) lookalike.get("id")).longValue(), null));
        assertEquals("APPROVED", plan.get("status"));
        assertTrue(String.valueOf(plan.get("loaderStrategyJson")).contains("POSTGRES_COPY"));

        Map<String, Object> pkg = service.createOperationalPackage(1L,
                new BusinessEntityEnterpriseService.OperationalPackageRequest("Nightly package", ((Number) plan.get("id")).longValue(),
                        "SCHEDULER_RUNNER", "UAT"));
        assertEquals("READY", pkg.get("status"));
        assertTrue(String.valueOf(pkg.get("shellScript")).contains("FORGETDM_TOKEN"));
        assertEquals(1, ((List<?>) pkg.get("versions")).size());
        Map<String, Object> version = service.createPackageVersion(((Number) pkg.get("id")).longValue(),
                new BusinessEntityEnterpriseService.PackageVersionRequest("STANDARD_7_YEAR", 2555, "promote-ready"));
        assertEquals("IMMUTABLE", version.get("status"));
        Map<String, Object> promotion = service.promotePackageVersion(((Number) pkg.get("id")).longValue(),
                new BusinessEntityEnterpriseService.PromotionRequest(((Number) version.get("id")).longValue(), "DEV", "UAT",
                        "checker1", "promote to UAT"));
        assertEquals("PROMOTED", promotion.get("status"));
        verify(audit, atLeastOnce()).log(any(), any(), any());
    }

    @Test
    void deniesBetaGovernancePlanPackageAndVersionIdsBeforeAnySideEffect() {
        jdbc.update("""
                INSERT INTO be_governance_requests(id, entity_id, object_type, object_id, action, requested_by,
                    reviewer, status, risk_level, risk_json, evidence_json)
                VALUES (701, 2, 'BUSINESS_ENTITY', 2, 'RUN', 'beta-maker', 'beta-checker', 'PENDING',
                    'HIGH', '{}', '{}')
                """);
        jdbc.update("""
                INSERT INTO be_entity_execution_plans(id, entity_id, name, operation_type, mode, status,
                    plan_json, validation_json, loader_strategy_json)
                VALUES (702, 2, 'Beta plan', 'SUBSET_MASK', 'PLAN_ONLY', 'APPROVED', '{}', '{}', '[]')
                """);
        jdbc.update("""
                INSERT INTO be_operational_packages(id, entity_id, execution_plan_id, package_type, name, status,
                    manifest_json, shell_script, health_check_json, promotion_json)
                VALUES (703, 2, 702, 'SCHEDULER_RUNNER', 'Beta package', 'READY', '{}', 'blocked', '{}', '{}')
                """);
        jdbc.update("""
                INSERT INTO be_operational_package_versions(id, package_id, entity_id, version_number, status,
                    artifact_hash, manifest_json, shell_script, health_check_json, promotion_json,
                    immutable_manifest_json, retention_policy)
                VALUES (704, 703, 2, 1, 'IMMUTABLE', 'beta-hash', '{}', 'blocked', '{}', '{}', '{}', 'STANDARD')
                """);
        when(entities.getDetail(2L)).thenThrow(new ApiException(HttpStatus.FORBIDDEN, "BETA entity"));

        assertThrows(ApiException.class, () -> service.approveGovernanceRequest(701L,
                new BusinessEntityEnterpriseService.DecisionRequest("alpha-checker", "blocked", "blocked")));
        assertThrows(ApiException.class, () -> service.launchExecutionPlan(702L,
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, null,
                        "REPLACE", "DELETE", null, null, null, "SINGLE", null, null)));
        assertThrows(ApiException.class, () -> service.getOperationalPackage(703L));
        assertThrows(ApiException.class, () -> service.listPackageVersions(703L));
        assertThrows(ApiException.class, () -> service.createPackageVersion(703L,
                new BusinessEntityEnterpriseService.PackageVersionRequest("STANDARD", 30, "blocked")));
        assertThrows(ApiException.class, () -> service.promotePackageVersion(703L,
                new BusinessEntityEnterpriseService.PromotionRequest(704L, "DEV", "QA", "alpha", "blocked")));

        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM be_governance_requests WHERE id = 701", String.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_operational_package_versions WHERE package_id = 703", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_operational_package_promotions WHERE package_id = 703", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_execution_plan_runs WHERE entity_id = 2", Integer.class));
        verifyNoInteractions(provisioning, synthetic);
    }

    @Test
    void requirementAttachedPlansRemainPrivateToTheirFulfillmentWorkflow() {
        jdbc.update("""
                INSERT INTO be_entity_execution_plans(id, entity_id, name, operation_type, mode, status,
                    plan_json, validation_json, loader_strategy_json)
                VALUES (799, 1, 'Private requirement plan', 'SUBSET_MASK', 'PLAN_ONLY', 'APPROVED',
                    '{"requirementContract":{"requirementId":77,"compiledFilter":"REGION = US"}}',
                    '{"ready":true,"approvalEvidence":{"approvedBy":"private-checker"}}', '[]')
                """);

        Map<String, Object> dashboard = service.dashboard(1L);
        assertTrue(((List<?>) dashboard.get("executionPlans")).stream()
                .map(item -> (Map<?, ?>) item)
                .noneMatch(item -> ((Number) item.get("id")).longValue() == 799L));
        assertTrue(((List<?>) dashboard.get("executionRuns")).isEmpty());

        assertThrows(ApiException.class, () -> service.executionPlan(799L));
        assertThrows(ApiException.class, () -> service.createOperationalPackage(1L,
                new BusinessEntityEnterpriseService.OperationalPackageRequest(
                        "Leaked package", 799L, "SCHEDULER_RUNNER", "QA")));
        assertThrows(ApiException.class, () -> asUser("entity-maker", () -> service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest(
                        "EXECUTION_PLAN", 799L, "RUN", "entity-checker", "HIGH", "must be rejected"))));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_operational_packages WHERE execution_plan_id = 799", Integer.class));

        jdbc.update("""
                INSERT INTO be_governance_requests(id, entity_id, object_type, object_id, action, requested_by,
                    reviewer, status, risk_level, risk_json, evidence_json)
                VALUES (800, 1, 'EXECUTION_PLAN', 799, 'RUN', 'entity-maker', 'entity-checker',
                    'PENDING', 'HIGH', '{}', '{}')
                """);
        Map<String, Object> dashboardWithLegacyGovernance = service.dashboard(1L);
        assertTrue(((List<?>) dashboardWithLegacyGovernance.get("governanceRequests")).stream()
                .map(item -> (Map<?, ?>) item)
                .noneMatch(item -> ((Number) item.get("id")).longValue() == 800L),
                "generic entity dashboards must not reveal governance rows for private requirement plans");
        assertThrows(ApiException.class, () -> asUser("entity-checker", () -> service.approveGovernanceRequest(
                800L, new BusinessEntityEnterpriseService.DecisionRequest(
                        "entity-checker", "should not mutate", "signature"))));
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM be_governance_requests WHERE id = 800", String.class));
        assertEquals("APPROVED", jdbc.queryForObject(
                "SELECT status FROM be_entity_execution_plans WHERE id = 799", String.class));
    }

    @Test
    void requirementApprovalEvidenceNeverErasesFailedOperationalPreflight() {
        jdbc.update("""
                INSERT INTO be_entity_execution_plans(id, entity_id, name, operation_type, mode, status,
                    plan_json, validation_json, loader_strategy_json)
                VALUES (798, 1, 'Not ready requirement plan', 'SUBSET_MASK', 'PLAN_ONLY', 'READY_FOR_APPROVAL',
                    '{"maxRows":25}', '{"ready":false,"errors":["target route unavailable"]}', '[]')
                """);
        Map<String, Object> contract = Map.of(
                "operationType", "SUBSET_MASK", "entityId", 1L, "rootRecordCount", 25L,
                "contractFingerprint", "c".repeat(64), "tableCriteria", List.of());
        ProvisioningService.ApprovalEvidence approval = new ProvisioningService.ApprovalEvidence(
                "REQUIREMENT_STUDIO", "77:1", "checker", "approved immutable revision");

        ApiException failure = assertThrows(ApiException.class,
                () -> service.attachApprovedRequirementContract(798L, contract, approval));
        assertTrue(failure.getMessage().contains("preflight is not ready"));
        assertEquals("READY_FOR_APPROVAL", jdbc.queryForObject(
                "SELECT status FROM be_entity_execution_plans WHERE id = 798", String.class));
        assertTrue(jdbc.queryForObject(
                "SELECT validation_json FROM be_entity_execution_plans WHERE id = 798", String.class)
                .contains("target route unavailable"));
        assertFalse(jdbc.queryForObject(
                "SELECT plan_json FROM be_entity_execution_plans WHERE id = 798", String.class)
                .contains("requirementContract"));
    }

    @Test
    void approvedGenerationContractIsPinnedWithoutAcceptingOperationOrFilterOverrides() {
        jdbc.update("""
                INSERT INTO be_entity_execution_plans(id, entity_id, name, operation_type, mode, status,
                    plan_json, validation_json, loader_strategy_json)
                VALUES (797, 1, 'Approved case generation', 'SYNTHETIC', 'PLAN_ONLY', 'READY_FOR_APPROVAL',
                    '{"maxRows":25,"generationRowsPerTable":25}', '{"ready":true}', '[]')
                """);
        ProvisioningService.ApprovalEvidence approval = new ProvisioningService.ApprovalEvidence(
                "REQUIREMENT_STUDIO", "77:1", "checker", "approved immutable revision");
        Map<String, Object> contract = new java.util.LinkedHashMap<>(Map.of(
                "operationType", "SUBSET_MASK", "entityId", 1L, "rootRecordCount", 25L,
                "contractFingerprint", "c".repeat(64), "tableCriteria", List.of()));
        assertThrows(ApiException.class, () -> service.attachApprovedRequirementContract(797L, contract, approval));
        contract.put("operationType", "SYNTHETIC");
        contract.put("compiledFilter", "status = 'FAILED'");
        assertThrows(ApiException.class, () -> service.attachApprovedRequirementContract(797L, contract, approval));
        contract.remove("compiledFilter");
        service.attachApprovedRequirementContract(797L, contract, approval);
        assertEquals("APPROVED", jdbc.queryForObject(
                "SELECT status FROM be_entity_execution_plans WHERE id = 797", String.class));
        String frozen = jdbc.queryForObject("SELECT plan_json FROM be_entity_execution_plans WHERE id = 797", String.class);
        assertTrue(frozen.contains("\"operationType\":\"SYNTHETIC\""));
        assertTrue(frozen.contains("\"approvedBy\":\"checker\""));
    }

    @Test
    void governanceAndPackageAuditsAreStructuredAttributedAndSecretFree() {
        Map<String, Object> release = asUser("maker1", () -> service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest(
                        "BUSINESS_ENTITY", 1L, "RELEASE", "checker1", "HIGH", "private maker rationale")));
        long releaseId = ((Number) release.get("id")).longValue();
        asUser("checker1", () -> service.approveGovernanceRequest(releaseId,
                new BusinessEntityEnterpriseService.DecisionRequest(
                        "checker1", "private checker rationale", "private-electronic-signature")));

        Map<String, Object> rejected = asUser("maker1", () -> service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest(
                        "BUSINESS_ENTITY", 1L, "RELEASE", "checker1", "MEDIUM", "reject this release")));
        long rejectedId = ((Number) rejected.get("id")).longValue();
        asUser("checker1", () -> service.rejectGovernanceRequest(rejectedId,
                new BusinessEntityEnterpriseService.DecisionRequest(
                        "checker1", "private rejection rationale", "private-rejection-signature")));

        Map<String, Object> plan = asUser("maker1", () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Audited release", "SUBSET_MASK", "DEV", "QA", "PLAN_ONLY", null, null, null)));
        Map<String, Object> pkg = asUser("maker1", () -> service.createOperationalPackage(1L,
                new BusinessEntityEnterpriseService.OperationalPackageRequest(
                        "Audited package", ((Number) plan.get("id")).longValue(), "SCHEDULER_RUNNER", "QA")));
        long packageId = ((Number) pkg.get("id")).longValue();
        Map<String, Object> promoteApproval = asUser("maker1", () -> service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest(
                        "OPERATIONAL_PACKAGE", packageId, "PROMOTE", "checker1", "HIGH", "promote to QA")));
        long promoteApprovalId = ((Number) promoteApproval.get("id")).longValue();
        asUser("checker1", () -> service.approveGovernanceRequest(promoteApprovalId,
                new BusinessEntityEnterpriseService.DecisionRequest("checker1", "promotion approved", "promotion-signature")));
        Map<String, Object> version = asUser("maker1", () -> service.createPackageVersion(packageId,
                new BusinessEntityEnterpriseService.PackageVersionRequest(
                        "STANDARD_7_YEAR", 2555, "private version note")));
        var spoofedApprover = assertThrows(io.forgetdm.common.ApiException.class,
                () -> asUser("maker1", () -> service.promotePackageVersion(packageId,
                        new BusinessEntityEnterpriseService.PromotionRequest(
                                ((Number) version.get("id")).longValue(), "DEV", "QA", "imposter",
                                "spoofed approver"))));
        assertTrue(spoofedApprover.getMessage().contains("signer of the approved governance request"));

        Map<String, Object> promotion = asUser("maker1", () -> service.promotePackageVersion(packageId,
                new BusinessEntityEnterpriseService.PromotionRequest(
                        ((Number) version.get("id")).longValue(), "DEV", "QA", "checker1", "private promotion note")));

        assertEquals("PROMOTED", promotion.get("status"));
        assertEquals("checker1", promotion.get("approvedBy"));
        assertEquals(promoteApprovalId, ((Number) promotion.get("approvedRequestId")).longValue());

        verify(audit).record(eq("maker1"), eq("BUSINESS_ENTITY_GOVERNANCE_REQUEST"), eq("GOVERNANCE"),
                eq("business-entity-governance-request"), eq(String.valueOf(releaseId)), contains("RELEASE"),
                eq("SUCCESS"), contains("Created governance request"), argThat(metadata ->
                        metadata.contains("\"riskLevel\":\"HIGH\"")
                                && metadata.contains("\"commentsPresent\":true")
                                && !metadata.contains("private maker rationale")));
        verify(audit).record(eq("checker1"), eq("BUSINESS_ENTITY_GOVERNANCE_APPROVED"), eq("GOVERNANCE"),
                eq("business-entity-governance-request"), eq(String.valueOf(releaseId)), contains("RELEASE"),
                eq("SUCCESS"), contains("Approved governance request"), argThat(metadata ->
                        metadata.contains("\"decision\":\"APPROVED\"")
                                && metadata.contains("\"eSignaturePresent\":true")
                                && !metadata.contains("private checker rationale")
                                && !metadata.contains("private-electronic-signature")));
        verify(audit).record(eq("checker1"), eq("BUSINESS_ENTITY_GOVERNANCE_REJECTED"), eq("GOVERNANCE"),
                eq("business-entity-governance-request"), eq(String.valueOf(rejectedId)), contains("RELEASE"),
                eq("SUCCESS"), contains("Rejected governance request"), argThat(metadata ->
                        metadata.contains("\"decision\":\"REJECTED\"")
                                && !metadata.contains("private rejection rationale")
                                && !metadata.contains("private-rejection-signature")));
        verify(audit, atLeast(2)).record(eq("maker1"), eq("BUSINESS_ENTITY_PACKAGE_VERSION_CREATE"), eq("RELEASE"),
                eq("business-entity-package-version"), anyString(), contains("Audited package"), eq("SUCCESS"),
                contains("Created immutable package version"), argThat(metadata ->
                        metadata.contains("\"artifactHash\"")
                                && metadata.contains("\"retentionPolicy\":\"STANDARD_7_YEAR\"")
                                && !metadata.contains("private version note")));
        verify(audit).record(eq("maker1"), eq("BUSINESS_ENTITY_PACKAGE_PROMOTION"), eq("RELEASE"),
                eq("business-entity-package-promotion"), anyString(), contains("DEV -> QA"), eq("SUCCESS"),
                contains("PROMOTED"), argThat(metadata ->
                        metadata.contains("\"governanceApprovedBy\":\"checker1\"")
                                && metadata.contains("\"approvedRequestId\":" + promoteApprovalId)
                                && !metadata.contains("private promotion note")));
    }

    @Test
    void makerCannotApproveOwnRequest() {
        Map<String, Object> gov = service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest("BUSINESS_ENTITY", 1L, "RELEASE", "system", "MEDIUM", null));
        var ex = assertThrows(io.forgetdm.common.ApiException.class, () -> service.approveGovernanceRequest(((Number) gov.get("id")).longValue(),
                new BusinessEntityEnterpriseService.DecisionRequest("system", "self approval", "signed")));
        assertTrue(ex.getMessage().contains("Maker-checker"));
    }

    @Test
    void reviewerCannotBeImpersonatedInDecisionPayload() {
        Map<String, Object> gov = service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest("BUSINESS_ENTITY", 1L, "RELEASE", "checker1", "MEDIUM", null));
        var ex = assertThrows(io.forgetdm.common.ApiException.class, () -> asUser("intruder", () ->
                service.approveGovernanceRequest(((Number) gov.get("id")).longValue(),
                        new BusinessEntityEnterpriseService.DecisionRequest("checker1", "spoofed approval", "signed"))));
        assertTrue(ex.getMessage().contains("authenticated user"));
    }

    @Test
    void launchBlocksUnapprovedPlan() {
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Unapproved", "SUBSET_MASK", "PROD", "UAT",
                        "PLAN_ONLY", null, null, null));
        assertEquals("READY_FOR_APPROVAL", plan.get("status"));
        var ex = assertThrows(io.forgetdm.common.ApiException.class, () -> service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "public", null, "seed1",
                        "REPLACE", "DELETE", 100, null, 99L, "SINGLE", null, null)));
        assertTrue(ex.getMessage().contains("approved"));
    }

    @Test
    void savedJobTemplatePersistsFullConfigurationIsListedAndCannotBeApprovedOrLaunched() throws Exception {
        List<PhysicalColumnMapping> columnMappings = List.of(
                new PhysicalColumnMapping("customers", "customers_archive", "customer_id", "customer_key", "MAP"),
                new PhysicalColumnMapping("accounts", "accounts_archive", "account_id", null, "OMIT_DEFAULT"));
        BusinessEntityEnterpriseService.ApplicationTargetRequest route =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "saved_job_tgt", 301L,
                        "INSERT", "NONE", 250, true,
                        Map.of("customers", "customers_archive", "accounts", "accounts_archive"),
                        columnMappings, "AUTO", List.of("ROW_COUNT", "PRIVACY"));

        Map<String, Object> template = asUser("maker1", () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Reusable customer delivery", "SUBSET_MASK", "PROD", "SIT", "TEMPLATE",
                        null, null, null, List.of(route), 1000, null, null)));
        long templateId = ((Number) template.get("id")).longValue();

        assertEquals("TEMPLATE", template.get("mode"));
        assertEquals("TEMPLATE", template.get("status"));
        assertNull(template.get("approvedRequestId"));
        JsonNode frozen = new ObjectMapper().findAndRegisterModules()
                .readTree(String.valueOf(template.get("planJson")));
        assertTrue(frozen.path("template").asBoolean());
        assertEquals(1000, frozen.path("maxRows").asInt());
        JsonNode frozenRoute = frozen.path("applicationSlices").get(0);
        assertEquals(201L, frozenRoute.path("datasetId").asLong());
        assertEquals(102L, frozenRoute.path("targetDataSourceId").asLong());
        assertEquals("saved_job_tgt", frozenRoute.path("targetSchema").asText());
        assertEquals("INSERT", frozenRoute.path("loadAction").asText());
        assertEquals("NONE", frozenRoute.path("targetPrep").asText());
        assertEquals(250, frozenRoute.path("batchSize").asInt());
        assertEquals("customers_archive", frozenRoute.path("targetTableMappings").path("customers").asText());
        assertEquals("customer_key", frozenRoute.path("targetColumnMappings").get(0).path("targetColumn").asText());
        assertEquals("OMIT_DEFAULT", frozenRoute.path("targetColumnMappings").get(1).path("mappingAction").asText());
        assertTrue(frozenRoute.path("validationRules").toString().contains("ROW_COUNT"));

        Map<String, Object> dashboard = service.dashboard(1L);
        assertTrue(((List<?>) dashboard.get("executionPlans")).stream()
                .map(row -> (Map<?, ?>) row)
                .anyMatch(row -> templateId == ((Number) row.get("id")).longValue()
                        && "TEMPLATE".equals(row.get("status"))
                        && String.valueOf(row.get("planJson")).contains("customers_archive")));

        ApiException governanceRequestError = assertThrows(ApiException.class,
                () -> service.createGovernanceRequest(1L,
                        new BusinessEntityEnterpriseService.GovernanceRequestRequest(
                                "EXECUTION_PLAN", templateId, "RUN", "checker1", "HIGH", null)));
        assertTrue(governanceRequestError.getMessage().contains("Saved job templates"));

        jdbc.update("""
                INSERT INTO be_governance_requests(id, entity_id, object_type, object_id, action, requested_by,
                    reviewer, status, risk_level, risk_json, evidence_json)
                VALUES (900, 1, 'EXECUTION_PLAN', ?, 'RUN', 'maker1', 'checker1', 'PENDING', 'HIGH', '{}', '{}')
                """, templateId);
        ApiException governanceDecisionError = assertThrows(ApiException.class, () -> asUser("checker1",
                () -> service.approveGovernanceRequest(900L,
                        new BusinessEntityEnterpriseService.DecisionRequest("checker1", "approve", "signed"))));
        assertTrue(governanceDecisionError.getMessage().contains("Saved job templates"));
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM be_governance_requests WHERE id = 900", String.class));
        assertEquals("TEMPLATE", jdbc.queryForObject(
                "SELECT status FROM be_entity_execution_plans WHERE id = ?", String.class, templateId));

        ApiException launchError = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(templateId, null));
        assertTrue(launchError.getMessage().contains("Saved job templates cannot be launched"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_execution_plan_runs WHERE execution_plan_id = ?",
                Integer.class, templateId));
        verifyNoInteractions(provisioning, synthetic);
    }

    @Test
    void taskInstantiationCompilesFreshPlanAndPreservesLegacyTemplateMapping() throws Exception {
        var route=new BusinessEntityEnterpriseService.ApplicationTargetRequest(201L,"Core Banking",102L,"uat",301L,"INSERT","NONE",250,true);
        var template=asUser("maker1",()->service.createExecutionPlan(1L,new BusinessEntityEnterpriseService.ExecutionPlanRequest("Repeat delivery","SUBSET_MASK","PROD","QA","TEMPLATE",null,null,null,List.of(route),100)));
        Long id=((Number)template.get("id")).longValue();
        var first=asUser("maker1",()->service.instantiateTaskTemplate(id,null,4,"first"));
        var second=asUser("maker1",()->service.instantiateTaskTemplate(id,null,2,"second"));
        assertNotEquals(first.get("id"),second.get("id"));assertEquals("PLAN_ONLY",first.get("mode"));assertEquals("READY_FOR_APPROVAL",first.get("status"));assertNull(first.get("approvedRequestId"));
        var mapper=new ObjectMapper();var frozen=mapper.readTree(first.get("planJson").toString());assertEquals(4,frozen.path("maxRows").asInt());assertEquals("uat",frozen.path("applicationSlices").get(0).path("targetSchema").asText());
        var old=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(template.get("planJson").toString());old.remove("templateRequest");
        jdbc.update("UPDATE be_entity_execution_plans SET plan_json=? WHERE id=?",old.toString(),id);
        var legacy=asUser("maker1",()->service.instantiateTaskTemplate(id,null,3,"legacy"));
        assertEquals(102L,mapper.readTree(legacy.get("planJson").toString()).path("applicationSlices").get(0).path("targetDataSourceId").asLong());
        old.put("architectureVersionNo",999);jdbc.update("UPDATE be_entity_execution_plans SET plan_json=? WHERE id=?",old.toString(),id);
        assertThrows(ApiException.class,()->asUser("maker1",()->service.instantiateTaskTemplate(id,null,1,"changed")));
        verifyNoInteractions(provisioning,synthetic);
    }

    @Test
    void omittedDriverLimitSurvivesPlanningAndLaunchWithEnvironmentIntegration() throws Exception {
        var environment = mock(io.forgetdm.environment.EnvironmentService.class);
        service.setEnvironments(environment);
        approveRun();
        ProvisionJobEntity submitted = new ProvisionJobEntity();
        ReflectionTestUtils.setField(submitted, "id", 701L);
        submitted.setStatus("PENDING");
        submitted.setApprovalStatus("NOT_REQUIRED");
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenReturn(submitted);

        var plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("All matching customers", "SUBSET_MASK",
                        "PROD", "UAT", "APPROVED_RUN_READY", null, null, null, List.of(), null));
        var frozen = new ObjectMapper().readTree(plan.get("planJson").toString());
        assertTrue(frozen.has("maxRows"));
        assertTrue(frozen.get("maxRows").isNull());
        service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, "seed1",
                        "INSERT", "NONE", null, null, 99L, "SINGLE", null, "status = 'ACTIVE'"));
        verify(environment, times(2)).guardTargets(isNull(),
                eq(io.forgetdm.environment.EnvironmentService.Action.LOAD), eq(0L), isNull(), anyList());
        var job = org.mockito.ArgumentCaptor.forClass(ProvisionJobEntity.class);
        verify(provisioning).submit(job.capture());
        var spec = new ObjectMapper().readTree(job.getValue().getSpecJson());
        assertEquals(0, spec.path("maxDriverRows").asInt(-1));
        assertTrue(job.getValue().getSpecJson().contains("status = 'ACTIVE'"));
    }

    @Test
    void savedTemplateKeepsAnOmittedLimit() throws Exception {
        var plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("No cap template", "SUBSET_MASK",
                        "PROD", "UAT", "TEMPLATE", null, null, null, List.of(), null));
        assertTrue(new ObjectMapper().readTree(plan.get("planJson").toString()).get("maxRows").isNull());
    }

    @Test
    void managedEnvironmentDoesNotAllowAnUnboundedQuotaBypass() {
        var environment = mock(io.forgetdm.environment.EnvironmentService.class);
        service.setEnvironments(environment);
        ApiException error = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Managed no cap", "SUBSET_MASK",
                        "PROD", "UAT", "PLAN_ONLY", null, null, null, List.of(), null, null, null, 9L)));
        assertTrue(error.getMessage().contains("per-task quota"));
        verifyNoInteractions(environment, provisioning);
    }

    @Test
    void zeroAndNegativeLimitsAreNotTreatedAsOmitted() {
        for (int count : List.of(0, -1)) {
            assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                    new BusinessEntityEnterpriseService.ExecutionPlanRequest("Invalid cap", "SUBSET_MASK",
                            "PROD", "UAT", "PLAN_ONLY", null, null, null, List.of(), count)));
        }
    }

    @Test
    void publishedArchitectureNoLimitIsFrozenAgainstLaunchOverrides() {
        var frozen = Map.<String, Object>of("planJson", "{\"architectureConfigured\":true,\"maxRows\":null}");
        var request = new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, null,
                "INSERT", "NONE", 10, null, null, "SINGLE", null, null);
        ApiException error = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "effectiveLaunchRequest", frozen, request));
        assertTrue(error.getMessage().contains("frozen"));
        BusinessEntityEnterpriseService.LaunchRequest unchanged = ReflectionTestUtils.invokeMethod(
                service, "effectiveLaunchRequest", frozen, (Object) null);
        assertNotNull(unchanged);
        assertNull(unchanged.maxRows());
    }

    @Test
    void approvedSubsetPlanSubmitsProvisioningJobAndRecordsRun() {
        approveRun();
        ProvisionJobEntity submitted = new ProvisionJobEntity();
        ReflectionTestUtils.setField(submitted, "id", 700L);
        submitted.setStatus("PENDING");
        submitted.setApprovalStatus("NOT_REQUIRED");
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenReturn(submitted);

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Approved subset", "SUBSET_MASK", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null));
        Map<String, Object> launch = service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, "seed1",
                        "REPLACE", "DELETE", 100, null, 99L, "SINGLE", null, "status = 'ACTIVE'"));

        assertEquals("DATASCOPE", launch.get("engine"));
        assertEquals(700L, launch.get("runId"));
        verify(provisioning).submit(argThat(job ->
                "SUBSET_MASK".equals(job.getJobType())
                        && Long.valueOf(201L).equals(job.getDatasetId())
                        && Long.valueOf(101L).equals(job.getSourceId())
                        && Long.valueOf(102L).equals(job.getTargetId())
                        && job.getSpecJson().contains("\"executionPlanId\"")
                        && job.getSpecJson().contains("\"POSTGRES_COPY\"")));
        Integer runs = jdbc.queryForObject("SELECT COUNT(*) FROM be_execution_plan_runs WHERE execution_plan_id = ?",
                Integer.class, plan.get("id"));
        assertEquals(1, runs);
    }

    @Test
    void capsuleBackedPlanProvisionsWithoutReadingLiveSources() {
        approveRun();
        when(capsules.planAttachmentEvidence(1L, 55L)).thenReturn(Map.of(
                "capsuleInstanceId", 55L, "capsuleVersion", 5, "capsuleStatus", "ACTIVE"));
        when(capsules.provisionToTarget(eq(55L), any())).thenReturn(Map.of(
                "instanceId", 55L, "version", 5, "fragmentsLoaded", 43, "rowsInserted", 265L));

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Customer Micro-DB release", "SUBSET_MASK",
                        "MICRO_DB", "UAT", "PLAN_ONLY", null, null, 55L));
        Map<String, Object> launch = service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, null,
                        "REPLACE", "DELETE", null, null, 99L, "SINGLE", null, null));

        assertEquals("MICRO_DB", launch.get("engine"));
        assertEquals(false, launch.get("sourceRead"));
        assertEquals(43, launch.get("fragmentsLoaded"));
        verify(capsules).provisionToTarget(eq(55L), argThat(request ->
                Long.valueOf(102L).equals(request.targetDataSourceId())
                        && "uat".equals(request.targetSchema())
                        && Boolean.TRUE.equals(request.deleteExistingByKey())));
        verifyNoInteractions(provisioning);
        Integer runs = jdbc.queryForObject("SELECT COUNT(*) FROM be_execution_plan_runs WHERE engine = 'MICRO_DB'",
                Integer.class);
        assertEquals(1, runs);
    }

    @Test
    void approvedSubsetPlanFansOutAcrossMemberDataScopeBlueprints() {
        approveRun();
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(1L);
        entity.setName("Customer 360");
        entity.setDomain("Retail Banking");
        entity.setRootTable("customers");
        entity.setBusinessKeyColumns("customer_id");
        entity.setPrimaryDatasetId(201L);

        BusinessEntityMemberEntity customer = member(11L, 101L, "customers", "customer_id", "customer");
        customer.setSystemName("Core Banking");
        customer.setDatasetId(201L);
        BusinessEntityMemberEntity card = member(12L, 103L, "cards", "card_id", "card");
        card.setSystemName("Card Platform");
        card.setDatasetId(202L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(entity,
                List.of(customer, card), null, Map.of(101L, "core-db2", 103L, "cards-oracle")));
        when(dataSources.findAllById(any())).thenReturn(List.of(source(101L, "DB2UDB"), source(103L, "ORACLE")));
        when(datasets.findById(202L)).thenReturn(Optional.of(dataset(202L, 103L, 104L, "Cards Scope")));
        when(dataSources.findById(104L)).thenReturn(Optional.of(source(104L, "ORACLE")));

        AtomicLong ids = new AtomicLong(800L);
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenAnswer(inv -> {
            ProvisionJobEntity job = inv.getArgument(0);
            ReflectionTestUtils.setField(job, "id", ids.getAndIncrement());
            job.setStatus("PENDING");
            job.setApprovalStatus("NOT_REQUIRED");
            return job;
        });

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Customer multi-app release",
                        "SUBSET_MASK", "PROD", "UAT", "APPROVED_RUN_READY", null, null, null));
        Map<String, Object> launch = service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, "seed1",
                        "REPLACE", "DELETE", 100, null, 99L, "SINGLE", null, null));

        assertEquals("DATASCOPE_FANOUT", launch.get("engine"));
        assertEquals(2, ((List<?>) launch.get("runs")).size());
        var captor = org.mockito.ArgumentCaptor.forClass(ProvisionJobEntity.class);
        verify(provisioning, times(2)).submit(captor.capture());
        List<ProvisionJobEntity> jobs = captor.getAllValues();
        assertEquals(List.of(201L, 202L), jobs.stream().map(ProvisionJobEntity::getDatasetId).toList());
        assertEquals(List.of(102L, 104L), jobs.stream().map(ProvisionJobEntity::getTargetId).toList());
        assertTrue(jobs.get(0).getSpecJson().contains("\"fanOutRunId\""));
        assertTrue(jobs.get(1).getSpecJson().contains("\"Card Platform\""));
        Integer runRows = jdbc.queryForObject("SELECT COUNT(*) FROM be_execution_plan_runs WHERE execution_plan_id = ?",
                Integer.class, plan.get("id"));
        assertEquals(3, runRows);
        Integer parentRows = jdbc.queryForObject("SELECT COUNT(*) FROM be_execution_plan_runs WHERE engine = 'DATASCOPE_FANOUT'",
                Integer.class);
        assertEquals(1, parentRows);
    }

    @Test
    void preflightsEveryFanOutSliceBeforeSubmittingTheFirstJob() {
        approveRun();
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(1L);
        entity.setName("Customer 360");
        entity.setPrimaryDatasetId(201L);
        BusinessEntityMemberEntity core = member(11L, 101L, "customers", "customer_id", "customer");
        core.setDatasetId(201L);
        BusinessEntityMemberEntity cards = member(12L, 103L, "cards", "card_id", "card");
        cards.setDatasetId(202L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(core, cards), null, Map.of(101L, "core", 103L, "cards")));
        when(dataSources.findAllById(any())).thenReturn(List.of(source(101L, "POSTGRES"), source(103L, "ORACLE")));
        DataSetDefinitionEntity cardDataset = dataset(202L, 103L, 104L, "Cards Scope");
        cardDataset.setPolicyId(999L);
        when(datasets.findById(202L)).thenReturn(Optional.of(cardDataset));
        when(dataSources.findById(104L)).thenReturn(Optional.of(source(104L, "ORACLE")));
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "BETA policy")).when(references).policy(999L);

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Preflight all slices", "SUBSET_MASK",
                        "PROD", "UAT", "APPROVED_RUN_READY", null, null, null));

        assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, "seed1",
                        "REPLACE", "DELETE", 100, null, 99L, "SINGLE", null, null)));

        verifyNoInteractions(provisioning);
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_execution_plan_runs WHERE execution_plan_id = ?",
                Integer.class, plan.get("id")));
    }

    @Test
    void syntheticPreflightReportsEveryMissingActiveRelationshipEndpointBeforeLaunch() throws Exception {
        approveRun();
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(8);
        entity.setPublishedVersionNo(8);
        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[{"id":"app-core","tables":["customers","accounts"]}],
                  "relationships":[
                    {"id":"customer-accounts","enabled":true,"preference":"AUTO","kind":"PARENT_CHILD",
                     "parentSliceId":"app-core","parentTable":"customers","parentColumn":"customer_id",
                     "childSliceId":"app-core","childTable":"accounts","childColumn":"customer_id"},
                    {"id":"same-account-number","enabled":true,"preference":"AUTO","kind":"SAME_AS",
                     "parentSliceId":"app-core","parentTable":"customers","parentColumn":"account_no",
                     "childSliceId":"app-core","childTable":"accounts","childColumn":"account_no"},
                    {"id":"ignored-link","enabled":true,"preference":"NONE","kind":"PARENT_CHILD",
                     "parentSliceId":"app-core","parentTable":"customers","parentColumn":"ignored_parent",
                     "childSliceId":"app-core","childTable":"accounts","childColumn":"ignored_child"}
                  ],
                  "tablePlans":[],
                   "fieldRules":[
                     {"sliceId":"app-core","table":"customers","column":"customer_id",
                      "dataType":"BIGINT","executionAction":"GENERATE","generator":"SEQUENCE"},
                     {"sliceId":"app-core","table":"accounts","column":"customer_id",
                      "dataType":"BIGINT","executionAction":"SUPPRESS","generator":"SEQUENCE"},
                     {"sliceId":"app-core","table":"customers","column":"account_no",
                      "dataType":"VARCHAR(20)","executionAction":"GENERATE","generator":"API"},
                     {"sliceId":"app-core","table":"accounts","column":"account_no",
                      "dataType":"VARCHAR(20)","executionAction":"GENERATE","generator":"ALPHANUMERIC",
                      "generatorParam1":"16"}
                  ]
                }
                """);
        BusinessEntityMemberEntity customer = member(11L, 101L, "customers", "customer_id", "customer");
        customer.setApplicationId("app-core");
        customer.setSystemName("Core Banking");
        customer.setDatasetId(201L);
        BusinessEntityMemberEntity account = member(12L, 101L, "accounts", "account_id", "account");
        account.setApplicationId("app-core");
        account.setSystemName("Core Banking");
        account.setDatasetId(201L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(customer, account), null, Map.of(101L, "pg-source")));

        var target = new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                201L, "Core Banking", 102L, "uat", null, "REPLACE", "DELETE", 5000, true);
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Incomplete relationship generation", "SYNTHETIC", "PROD", "UAT",
                        "EXECUTE", null, null, null, List.of(target), 1000));

        JsonNode validation = new ObjectMapper().findAndRegisterModules()
                .readTree(String.valueOf(plan.get("validationJson")));
        assertFalse(validation.path("ready").asBoolean());
        JsonNode mappingCheck = null;
        for (JsonNode check : validation.path("preflightChecks")) {
            if ("ARCHITECTURE_GENERATION_MAPPING".equals(check.path("name").asText())) {
                mappingCheck = check;
                break;
            }
        }
        assertNotNull(mappingCheck);
        assertEquals("FAILED", mappingCheck.path("status").asText());
        String message = mappingCheck.path("message").asText();
        assertTrue(message.contains("app-core.accounts.customer_id"), message);
        assertTrue(message.contains("app-core.customers.account_no"), message);
        assertFalse(message.contains("ignored_parent"), message);
        assertFalse(message.contains("ignored_child"), message);

        ApiException launchFailure = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(((Number) plan.get("id")).longValue(), null));
        assertTrue(launchFailure.getMessage().contains("Execution plan preflight failed"));
        assertEquals("APPROVED", jdbc.queryForObject(
                "SELECT status FROM be_entity_execution_plans WHERE id = ?", String.class, plan.get("id")));
        verifyNoInteractions(synthetic);
    }

    @Test
    void copyPreflightNamesRowDerivedGeneratorsInsteadOfWritingNulls() throws Exception {
        approveRun();
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(9);
        entity.setPublishedVersionNo(9);
        entity.setArchitecturePlanMode("MASK");
        entity.setArchitectureJson("""
                {
                  "planMode":"MASK",
                  "applications":[{"id":"app-core","tables":["customers"]}],
                  "relationships":[],
                  "tablePlans":[],
                  "fieldRules":[
                    {"sliceId":"app-core","table":"customers","column":"email_address",
                     "dataType":"VARCHAR(320)","executionAction":"GENERATE","generator":"TEMPLATE",
                     "generatorParam1":"${first_name | lower}@${domain}"},
                    {"sliceId":"app-core","table":"customers","column":"card_no",
                     "dataType":"VARCHAR(19)","executionAction":"GENERATE","generator":"CREDIT_CARD"}
                  ]
                }
                """);

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Copy with template", "SUBSET_MASK", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null));

        JsonNode validation = new ObjectMapper().findAndRegisterModules()
                .readTree(String.valueOf(plan.get("validationJson")));
        JsonNode modeCheck = null;
        for (JsonNode check : validation.path("preflightChecks")) {
            if ("FIELD_ACTION_MODE".equals(check.path("name").asText())) modeCheck = check;
        }
        assertNotNull(modeCheck);
        assertEquals("FAILED", modeCheck.path("status").asText());
        String message = modeCheck.path("message").asText();
        assertTrue(message.contains("customers.email_address"), message);
        assertFalse(message.contains("card_no"), message);
        assertThrows(ApiException.class, () -> service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, "seed1",
                        "REPLACE", "DELETE", 100, null, 99L, "SINGLE", null, null)));
        verifyNoInteractions(provisioning);
    }

    @Test
    void architectureSyntheticPlanGeneratesTheFrozenExactRowsWithoutReadingSourceRows() {
        approveRun();
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(8);
        entity.setPublishedVersionNo(8);
        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[{"id":"app-core","tables":["customers","accounts"]}],
                  "relationships":[
                    {"id":"customer-accounts","enabled":true,"preference":"AUTO","kind":"PARENT_CHILD",
                     "parentSliceId":"app-core","parentTable":"customers","parentColumn":"customer_id",
                     "childSliceId":"app-core","childTable":"accounts","childColumn":"customer_id"}
                  ],
                  "tablePlans":[],
                  "fieldRules":[
                    {"sliceId":"app-core","table":"customers","column":"customer_id",
                     "dataType":"BIGINT","executionAction":"GENERATE","generator":"PADDED_SEQUENCE",
                     "generatorParam1":"12","dependencyGroup":"customer-id"},
                    {"sliceId":"app-core","table":"customers","column":"email_address",
                     "dataType":"VARCHAR(320)","executionAction":"GENERATE","generator":"EMAIL",
                     "generatorParam1":"GLOBAL","generatorParam2":"ANY"},
                    {"sliceId":"app-core","table":"accounts","column":"account_id",
                     "dataType":"BIGINT","executionAction":"GENERATE","generator":"PADDED_SEQUENCE",
                     "generatorParam1":"12"},
                    {"sliceId":"app-core","table":"accounts","column":"customer_id",
                     "dataType":"BIGINT","executionAction":"GENERATE","generator":"PADDED_SEQUENCE",
                     "generatorParam1":"12","dependencyGroup":"customer-id"}
                  ]
                }
                """);
        BusinessEntityMemberEntity customer = member(11L, 101L, "customers", "customer_id", "customer");
        customer.setApplicationId("app-core");
        customer.setSystemName("Core Banking");
        customer.setDatasetId(201L);
        BusinessEntityMemberEntity account = member(12L, 101L, "accounts", "account_id", "account");
        account.setApplicationId("app-core");
        account.setSystemName("Core Banking");
        account.setDatasetId(201L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(customer, account), null, Map.of(101L, "pg-source")));
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "architecture-syn-1", "status", "PENDING"));

        var target = new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                201L, "Core Banking", 102L, "uat", null, "REPLACE", "DELETE", 5000, true);
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Exact architecture generation", "SYNTHETIC", "PROD", "UAT",
                        "EXECUTE", null, null, null, List.of(target), 1000));
        Map<String, Object> launch = service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, null,
                        null, null, 1000, null, null, "SINGLE", null, null));

        assertEquals("SYNTHETIC", launch.get("engine"));
        assertEquals(1000L, launch.get("rowsPerTable"));
        assertEquals(true, launch.get("sourceIndependent"));
        verifyNoInteractions(provisioning);
        verify(synthetic).startGenerateForExecution(argThat(generation -> {
            var childFk = generation.tables().stream().flatMap(table -> table.columns().stream())
                    .filter(column -> column.fkTable() != null).findFirst().orElse(null);
            return generation.tables().size() == 2
                    && generation.tables().stream().allMatch(table -> table.rowCount().equals(1000L))
                    && generation.targetSystems() != null
                    && generation.targetSystems().size() == 1
                    && Long.valueOf(102L).equals(generation.targetSystems().get(0).targetDataSourceId())
                    && "uat".equals(generation.targetSystems().get(0).targetSchema())
                    && generation.targetSystems().get(0).tables().size() == 2
                    && childFk != null && Integer.valueOf(1).equals(childFk.fkMin())
                    && Integer.valueOf(1).equals(childFk.fkMax());
        }), anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void reviewedRequestGeneratesExactRootCountAndLargerLinkedTableWithoutEditingPublishedRules() {
        approveRun();
        BusinessEntityExecutionOutputService outputService = mock(BusinessEntityExecutionOutputService.class);
        when(outputService.validateTarget(eq("XLSX"), any())).thenAnswer(invocation ->
                new BusinessEntityExecutionOutputService.ValidatedTarget("XLSX", invocation.getArgument(1)));
        ReflectionTestUtils.setField(service, "executionOutputService", outputService);
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(10);
        entity.setPublishedVersionNo(10);
        entity.setArchitecturePlanMode("MASK");
        entity.setArchitectureJson("""
                {"planMode":"MASK","applications":[{"id":"app-core","tables":["customers","accounts"]}],
                 "relationships":[{"id":"customer-accounts","enabled":true,"preference":"AUTO","kind":"PARENT_CHILD",
                   "parentSliceId":"app-core","parentTable":"customers","parentColumn":"customer_id",
                   "childSliceId":"app-core","childTable":"accounts","childColumn":"customer_id"}],
                 "fieldRules":[{"sliceId":"app-core","table":"customers","column":"full_name",
                    "executionAction":"MASK","maskFunction":"FULL_NAME"}],"tablePlans":[]}
                """);
        BusinessEntityMemberEntity customer = member(11L, 101L, "customers", "customer_id", "customer");
        customer.setApplicationId("app-core"); customer.setSystemName("Core Banking"); customer.setDatasetId(201L);
        BusinessEntityMemberEntity account = member(12L, 101L, "accounts", "account_id", "account");
        account.setApplicationId("app-core"); account.setSystemName("Core Banking"); account.setDatasetId(201L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(customer, account), null, Map.of(101L, "pg-source")));
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "reviewed-generation-run", "status", "PENDING"));
        List<EntityArchitectureService.FieldRule> reviewed = List.of(
                generated("customers", "customer_id", "BIGINT", "SEQUENCE"),
                generated("customers", "full_name", "VARCHAR", "FULL_NAME"),
                generated("accounts", "account_id", "BIGINT", "SEQUENCE"),
                generated("accounts", "customer_id", "BIGINT", "SEQUENCE"),
                new EntityArchitectureService.FieldRule("accounts-customer-name", "app-core", "accounts",
                        "customer_name", null, "VARCHAR", null, null, null, "GENERATE",
                        null, null, null, "LOOKUP", "full_name", "customer_id",
                        null, "SELF_SERVICE_REVIEW", null, null, null));
        var target = new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                201L, "Core Banking", 102L, "uat", null, "INSERT", "NONE", 1000, true);
        var design = new BusinessEntityEnterpriseService.ReviewedGenerationDesign(10, reviewed,
                Map.of("app-core.customers", 1000L, "app-core.accounts", 2000L), List.of(),
                "request-test", "Create 1000 customers and 2000 linked accounts");
        Map<String, Object> plan = service.createReviewedGenerationPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Reviewed generation", "SYNTHETIC", "PROD", "UAT", "PLAN_ONLY",
                        null, null, null, List.of(target), 1000), design);
        assertTrue(String.valueOf(plan.get("validationJson")).contains("REVIEWED_GENERATION_VOLUME"));
        service.launchExecutionPlan(((Number) plan.get("id")).longValue(), null);
        verify(synthetic).startGenerateForExecution(argThat(generation -> {
            if (generation.tables().size() != 2) return false;
            if (generation.targetSystems().size() != 2
                    || !"DATABASE".equals(generation.targetSystems().get(0).targetType())
                    || !"XLSX".equals(generation.targetSystems().get(1).targetType())
                    || !generation.targetSystems().get(0).tables().equals(generation.targetSystems().get(1).tables())
                    || !"self-service-request-test-application-1.xlsx".equals(
                            ((Map<?, ?>) generation.targetSystems().get(1).outputConfiguration()).get("fileName"))) {
                return false;
            }
            var counts = generation.tables().stream().map(SyntheticGenService.GenTable::rowCount).sorted().toList();
            var fk = generation.tables().stream().flatMap(table -> table.columns().stream())
                    .filter(column -> column.fkTable() != null).findFirst().orElse(null);
            var lookup = generation.tables().stream().flatMap(table -> table.columns().stream())
                    .filter(column -> "LOOKUP".equals(column.generator())).findFirst().orElse(null);
            boolean resolvedLookup = lookup != null && generation.tables().stream().anyMatch(table ->
                    table.columns().stream().anyMatch(column -> column.name().equals(lookup.param1())))
                    && generation.tables().stream().anyMatch(table -> table.columns().stream()
                            .anyMatch(column -> column.name().equals(lookup.param2())));
            return counts.equals(List.of(1000L, 2000L)) && fk != null
                    && Integer.valueOf(1).equals(fk.fkMin()) && Integer.valueOf(2).equals(fk.fkMax())
                    && resolvedLookup;
        }), anyLong(), anyLong(), anyString(), anyString());
        assertTrue(entity.getArchitectureJson().contains("\"maskFunction\":\"FULL_NAME\""));
    }

    private static EntityArchitectureService.FieldRule generated(String table, String column,
                                                                   String type, String generator) {
        return new EntityArchitectureService.FieldRule(table + "-" + column, "app-core", table, column,
                null, type, null, null, null, "GENERATE", null, null, null,
                generator, null, null, null, "SELF_SERVICE_REVIEW", null, null, null);
    }

    @Test
    void architectureSyntheticPlanGeneratesOneSharedCrossApplicationIdentityCohort() {
        approveRun();
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(9);
        entity.setPublishedVersionNo(9);
        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[
                    {"id":"core","tables":["customers"]},
                    {"id":"cards","tables":["CARD_CUSTOMERS"]}
                  ],
                  "relationships":[
                    {"id":"same-customer","enabled":true,"preference":"AUTO","kind":"SAME_AS",
                     "parentSliceId":"core","parentTable":"customers","parentColumn":"customer_no",
                     "childSliceId":"cards","childTable":"CARD_CUSTOMERS","childColumn":"CORE_CUSTOMER_NO"}
                  ],
                  "tablePlans":[],
                  "fieldRules":[
                    {"sliceId":"core","table":"customers","column":"customer_id","dataType":"BIGINT",
                     "executionAction":"GENERATE","generator":"PADDED_SEQUENCE","generatorParam1":"12"},
                    {"sliceId":"core","table":"customers","column":"customer_no","dataType":"VARCHAR(20)",
                     "executionAction":"GENERATE","generator":"ALPHANUMERIC","generatorParam1":"16",
                     "dependencyGroup":"bank-customer-number"},
                    {"sliceId":"core","table":"customers","column":"first_name","dataType":"VARCHAR(60)",
                     "executionAction":"GENERATE","generator":"FIRST_NAME","generatorParam1":"GLOBAL",
                     "dependencyGroup":"bank-customer-first-name"},
                    {"sliceId":"cards","table":"CARD_CUSTOMERS","column":"CARD_CUSTOMER_ID","dataType":"NUMBER(12)",
                     "executionAction":"GENERATE","generator":"PADDED_SEQUENCE","generatorParam1":"12"},
                    {"sliceId":"cards","table":"CARD_CUSTOMERS","column":"CORE_CUSTOMER_NO","dataType":"VARCHAR2(20)",
                     "executionAction":"GENERATE","generator":"ALPHANUMERIC","generatorParam1":"16",
                     "dependencyGroup":"bank-customer-number"},
                    {"sliceId":"cards","table":"CARD_CUSTOMERS","column":"FIRST_NAME","dataType":"VARCHAR2(60)",
                     "executionAction":"GENERATE","generator":"FIRST_NAME","generatorParam1":"GLOBAL",
                     "dependencyGroup":"bank-customer-first-name"}
                  ]
                }
                """);
        BusinessEntityMemberEntity core = member(11L, 101L, "customers", "customer_no", "core_customer");
        core.setApplicationId("core");
        core.setSystemName("Core Banking");
        core.setDatasetId(201L);
        BusinessEntityMemberEntity cards = member(12L, 103L, "CARD_CUSTOMERS", "CORE_CUSTOMER_NO", "card_customer");
        cards.setApplicationId("cards");
        cards.setSystemName("Card Servicing");
        cards.setDatasetId(202L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(core, cards), null, Map.of(101L, "core-source", 103L, "card-source")));
        when(dataSources.findAllById(any())).thenReturn(List.of(source(101L, "POSTGRES"), source(103L, "ORACLE")));
        when(datasets.findById(202L)).thenReturn(Optional.of(dataset(202L, 103L, 104L, "Card Scope")));
        when(dataSources.findById(104L)).thenReturn(Optional.of(source(104L, "ORACLE")));
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "architecture-syn-2", "status", "PENDING"));

        List<BusinessEntityEnterpriseService.ApplicationTargetRequest> targets = List.of(
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "uat", null, "REPLACE", "DELETE", 5000, true),
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        202L, "Card Servicing", 104L, "CARD_UAT", null, "REPLACE", "DELETE", 5000, true));
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Cross-application identities", "SYNTHETIC", "PROD", "UAT",
                        "EXECUTE", null, null, null, targets, 1000));
        service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, null,
                        null, null, 1000, null, null, "SINGLE", null, null));

        verify(synthetic).startGenerateForExecution(argThat(generation -> {
            if (generation.tables().size() != 1 || generation.targetSystems() == null
                    || generation.targetSystems().size() != 2) return false;
            var coreProjection = generation.targetSystems().get(0).tables().get(0);
            var cardProjection = generation.targetSystems().get(1).tables().get(0);
            String coreIdentity = coreProjection.columns().stream()
                    .filter(column -> "customer_no".equalsIgnoreCase(column.physicalColumn()))
                    .map(SyntheticGenService.ColumnProjection::logicalColumn).findFirst().orElse(null);
            String cardIdentity = cardProjection.columns().stream()
                    .filter(column -> "CORE_CUSTOMER_NO".equalsIgnoreCase(column.physicalColumn()))
                    .map(SyntheticGenService.ColumnProjection::logicalColumn).findFirst().orElse(null);
            String coreName = coreProjection.columns().stream()
                    .filter(column -> "first_name".equalsIgnoreCase(column.physicalColumn()))
                    .map(SyntheticGenService.ColumnProjection::logicalColumn).findFirst().orElse(null);
            String cardName = cardProjection.columns().stream()
                    .filter(column -> "FIRST_NAME".equalsIgnoreCase(column.physicalColumn()))
                    .map(SyntheticGenService.ColumnProjection::logicalColumn).findFirst().orElse(null);
            return coreProjection.logicalTable().equals(cardProjection.logicalTable())
                    && java.util.Objects.equals(coreIdentity, cardIdentity)
                    && java.util.Objects.equals(coreName, cardName)
                    && generation.tables().get(0).rowCount().equals(1000L);
        }), anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void architectureSyntheticPlanRejectsPartitionedExecutionOverride() {
        List<BusinessEntityEnterpriseService.ApplicationTargetRequest> targets =
                configureTwoTargetSharedArchitecture();
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Exact shared identities", "SYNTHETIC", "PROD", "UAT",
                        "EXECUTE", null, null, null, targets, 1000));

        ApiException error = assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, null,
                        null, null, 1000, null, null, "PARTITIONED", null, null)));

        assertTrue(error.getMessage().contains("requires SINGLE execution mode"));
        verify(synthetic, never()).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_execution_plan_runs WHERE execution_plan_id = ?",
                Integer.class, plan.get("id")));
    }

    @Test
    void architectureSyntheticSharedTargetBoundaryAllowsFiveHundredThousandAndRejectsTheNextRow() {
        List<BusinessEntityEnterpriseService.ApplicationTargetRequest> targets =
                configureTwoTargetSharedArchitecture();
        Map<String, Object> boundaryPlan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Shared identity boundary", "SYNTHETIC", "PROD", "UAT",
                        "EXECUTE", null, null, null, targets, 500_000));

        Map<String, Object> launch = service.launchExecutionPlan(
                ((Number) boundaryPlan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, null,
                        null, null, 500_000, null, null, "SINGLE", null, null));

        assertEquals(500_000L, launch.get("plannedRows"));
        verify(synthetic).startGenerateForExecution(argThat(generation ->
                "SINGLE".equals(generation.executionMode())
                        && generation.tables().size() == 1
                        && generation.tables().get(0).rowCount().equals(500_000L)
                        && generation.targetSystems() != null
                        && generation.targetSystems().size() == 2),
                anyLong(), anyLong(), anyString(), anyString());

        Map<String, Object> overLimitPlan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Shared identity over limit", "SYNTHETIC", "PROD", "UAT",
                        "EXECUTE", null, null, null, targets, 500_001));
        ApiException error = assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) overLimitPlan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, null,
                        null, null, 500_001, null, null, "SINGLE", null, null)));

        assertTrue(error.getMessage().contains("limited to 500000 logical rows"));
        assertTrue(error.getMessage().contains("requests 500001 logical rows"));
        verify(synthetic, times(1)).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void approvedLookalikePlanStartsSyntheticJobAndRecordsRun() {
        approveRun();
        Map<String, Object> lookalike = service.createLookalikeProfile(1L,
                new BusinessEntityEnterpriseService.LookalikeProfileRequest("Lookalike", "customer/account", "NO_RAW_VALUES", 25L));
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "syn-1", "status", "PENDING"));
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Approved synthetic", "SYNTHETIC_LOOKALIKE", "DEV", "UAT",
                        "APPROVED_RUN_READY", null, ((Number) lookalike.get("id")).longValue(), null));

        Map<String, Object> launch = service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, null,
                        "REPLACE", "DELETE", null, 50L, 123L, "SINGLE", null, null));

        assertEquals("SYNTHETIC", launch.get("engine"));
        assertEquals("syn-1", launch.get("runId"));
        verify(synthetic).startGenerateForExecution(argThat(gen ->
                Long.valueOf(102L).equals(gen.targetDataSourceId())
                        && "uat".equals(gen.targetSchema())
                        && gen.tables().size() == 2
                        && gen.tables().get(0).rowCount().equals(50L)),
                anyLong(), anyLong(), anyString(), anyString());
        Integer runs = jdbc.queryForObject("SELECT COUNT(*) FROM be_execution_plan_runs WHERE engine = 'SYNTHETIC'",
                Integer.class);
        assertEquals(1, runs);
    }

    @Test
    void confirmedInPlaceRouteIsFrozenAndPropagatedToProvisioning() throws Exception {
        approveRun();
        when(dataSources.findById(101L)).thenReturn(Optional.of(source(101L, "POSTGRES")));
        ProvisionJobEntity submitted = new ProvisionJobEntity();
        ReflectionTestUtils.setField(submitted, "id", 701L);
        submitted.setStatus("PENDING");
        submitted.setApprovalStatus("NOT_REQUIRED");
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenReturn(submitted);

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Mask source in place", "SUBSET_MASK", "SIT", "SIT", "APPROVED_RUN_READY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "NONE",
                        Map.of("customers", "customers", "accounts", "accounts"), true)), 100));

        JsonNode frozen = new ObjectMapper().findAndRegisterModules()
                .readTree(String.valueOf(plan.get("planJson")));
        assertTrue(frozen.path("applicationSlices").get(0)
                .path("confirmInPlaceSubsetDelete").asBoolean());

        service.launchExecutionPlan(((Number) plan.get("id")).longValue(), null);

        verify(provisioning).submit(argThat(job ->
                Long.valueOf(101L).equals(job.getSourceId())
                        && Long.valueOf(101L).equals(job.getTargetId())
                        && job.getSpecJson().contains("\"loadAction\":\"IN_PLACE\"")
                        && job.getSpecJson().contains("\"confirmInPlaceSubsetDelete\":true")));
    }

    @Test
    void inPlacePlanRejectsEveryUnsafeRouteVariantBeforePersistence() {
        when(dataSources.findById(101L)).thenReturn(Optional.of(source(101L, "POSTGRES")));

        ApiException wrongOperation = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Wrong operation", "EXTRACT_ONLY", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "NONE", Map.of(), true)), 100)));
        assertTrue(wrongOperation.getMessage().contains("only for the Subset and mask"));

        ApiException wrongTarget = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Wrong target", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(102L, "public", "NONE", Map.of(), true)), 100)));
        assertTrue(wrongTarget.getMessage().contains("same data source connection"));

        ApiException wrongSchema = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Wrong schema", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "archive", "NONE", Map.of(), true)), 100)));
        assertTrue(wrongSchema.getMessage().contains("same source and target schema"));

        ApiException destructivePrep = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Wrong prep", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "DELETE", Map.of(), true)), 100)));
        assertTrue(destructivePrep.getMessage().contains("target preparation NONE"));

        ApiException redirectedTable = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Wrong table", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "NONE",
                        Map.of("customers", "customers_copy"), true)), 100)));
        assertTrue(redirectedTable.getMessage().contains("identity table mappings"));

        ApiException unconfirmed = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "No confirmation", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "NONE", Map.of(), false)), 100)));
        assertTrue(unconfirmed.getMessage().contains("Confirm the destructive in-place subset"));

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM be_entity_execution_plans", Integer.class));
    }

    @Test
    void inPlacePlanRequiresTheSharedConnectionRoleToRemainBoth() {
        DataSourceEntity sourceOnly = source(101L, "POSTGRES");
        sourceOnly.setRole("SOURCE");
        when(dataSources.findById(101L)).thenReturn(Optional.of(sourceOnly));

        ApiException failure = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Source-only in place", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "NONE", Map.of(), true)), 100)));

        assertTrue(failure.getMessage().contains("role must be BOTH"));
    }

    @Test
    void inPlacePlanRejectsGenerateFieldActionsBeforePersistence() {
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(3);
        entity.setPublishedVersionNo(3);
        entity.setArchitectureJson("""
                {
                  "planMode":"MASK",
                  "applications":[{"id":"core","tables":["customers","accounts"]}],
                  "relationships":[],
                  "tablePlans":[],
                  "fieldRules":[
                    {"table":"customers","column":"email_address","executionAction":"GENERATE",
                     "generator":"EMAIL"},
                    {"table":"accounts","column":"account_status","executionAction":"MASK",
                     "maskFunction":"HASH"}
                  ]
                }
                """);
        when(dataSources.findById(101L)).thenReturn(Optional.of(source(101L, "POSTGRES")));

        ApiException failure = assertThrows(ApiException.class, () -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Unsafe generated source field", "SUBSET_MASK", "SIT", "SIT", "PLAN_ONLY",
                        null, null, null, List.of(inPlaceRoute(101L, "public", "NONE", Map.of(), true)), 100)));

        assertTrue(failure.getMessage().contains("cannot execute GENERATE field actions"));
        assertTrue(failure.getMessage().contains("customers.email_address"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM be_entity_execution_plans", Integer.class));
    }

    @Test
    void legacyLookalikeOperationStillRequiresAProfile() {
        approveRun();
        publishGenerationArchitecture();
        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Legacy lookalike", "SYNTHETIC_LOOKALIKE", "DEV", "UAT",
                        "APPROVED_RUN_READY", null, null, null));

        ApiException error = assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(102L, "uat", null, null,
                        "REPLACE", "DELETE", null, 50L, 123L, "SINGLE", null, null)));

        assertTrue(error.getMessage().contains("look-alike profile"));
        verifyNoInteractions(synthetic);
    }

    private List<BusinessEntityEnterpriseService.ApplicationTargetRequest> configureTwoTargetSharedArchitecture() {
        approveRun();
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(10);
        entity.setPublishedVersionNo(10);
        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[
                    {"id":"core","tables":["customers"]},
                    {"id":"cards","tables":["CARD_CUSTOMERS"]}
                  ],
                  "relationships":[
                    {"id":"same-customer","enabled":true,"preference":"AUTO","kind":"SAME_AS",
                     "parentSliceId":"core","parentTable":"customers","parentColumn":"customer_no",
                     "childSliceId":"cards","childTable":"CARD_CUSTOMERS","childColumn":"CORE_CUSTOMER_NO"}
                  ],
                  "tablePlans":[],
                  "fieldRules":[
                    {"sliceId":"core","table":"customers","column":"customer_no","dataType":"VARCHAR(20)",
                     "executionAction":"GENERATE","generator":"ALPHANUMERIC","generatorParam1":"16",
                     "dependencyGroup":"bank-customer-number"},
                    {"sliceId":"cards","table":"CARD_CUSTOMERS","column":"CORE_CUSTOMER_NO","dataType":"VARCHAR2(20)",
                     "executionAction":"GENERATE","generator":"ALPHANUMERIC","generatorParam1":"16",
                     "dependencyGroup":"bank-customer-number"}
                  ]
                }
                """);
        BusinessEntityMemberEntity core = member(11L, 101L, "customers", "customer_no", "core_customer");
        core.setApplicationId("core");
        core.setSystemName("Core Banking");
        core.setDatasetId(201L);
        BusinessEntityMemberEntity cards = member(12L, 103L, "CARD_CUSTOMERS", "CORE_CUSTOMER_NO", "card_customer");
        cards.setApplicationId("cards");
        cards.setSystemName("Card Servicing");
        cards.setDatasetId(202L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(core, cards), null, Map.of(101L, "core-source", 103L, "card-source")));
        when(dataSources.findAllById(any())).thenReturn(List.of(source(101L, "POSTGRES"), source(103L, "ORACLE")));
        when(datasets.findById(202L)).thenReturn(Optional.of(dataset(202L, 103L, 104L, "Card Scope")));
        when(dataSources.findById(104L)).thenReturn(Optional.of(source(104L, "ORACLE")));
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "architecture-shared", "status", "PENDING"));
        return List.of(
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "uat", null, "REPLACE", "DELETE", 5000, true),
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        202L, "Card Servicing", 104L, "CARD_UAT", null, "REPLACE", "DELETE", 5000, true));
    }

    private void publishGenerationArchitecture() {
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(5);
        entity.setPublishedVersionNo(5);
        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[{"id":"app-core","tables":["customers"]}],
                  "relationships":[],
                  "tablePlans":[],
                  "fieldRules":[
                    {"sliceId":"app-core","table":"customers","column":"customer_id",
                     "dataType":"BIGINT","executionAction":"GENERATE","generator":"NUMERIC_STRING",
                     "generatorParam1":"12","dependencyGroup":"customer-id"},
                    {"sliceId":"app-core","table":"customers","column":"email_address",
                     "dataType":"VARCHAR(320)","executionAction":"GENERATE","generator":"EMAIL",
                     "generatorParam1":"GLOBAL","generatorParam2":"ANY"}
                  ]
                }
                """);
    }

    private void configureLinkedCoreAndCards(String relationshipsJson) {
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(4);
        entity.setPublishedVersionNo(4);
        entity.setArchitectureJson("""
                {
                  "planMode":"MASK",
                  "root":{"sliceId":"core","table":"customers","column":"customer_id"},
                  "applications":[
                    {"id":"core","tables":["customers"]},
                    {"id":"cards","tables":["cardholders"]}
                  ],
                  "relationships":%s,
                  "tablePlans":[],
                  "fieldRules":[]
                }
                """.formatted(relationshipsJson));
        BusinessEntityMemberEntity core = member(11L, 101L, "customers", "customer_id", "customer");
        core.setApplicationId("core");
        core.setSystemName("Core Banking");
        core.setDatasetId(201L);
        BusinessEntityMemberEntity cards = member(12L, 103L, "cardholders", "cardholder_id", "cardholder");
        cards.setApplicationId("cards");
        cards.setSystemName("Card Platform");
        cards.setDatasetId(202L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(entity,
                List.of(core, cards), null, Map.of(101L, "core-pg", 103L, "cards-oracle")));
        when(dataSources.findAllById(any())).thenReturn(List.of(source(101L, "POSTGRES"), source(103L, "ORACLE")));
        when(datasets.findById(202L)).thenReturn(Optional.of(dataset(202L, 103L, 104L, "Cards Scope")));
        when(dataSources.findById(104L)).thenReturn(Optional.of(source(104L, "ORACLE")));
        AtomicLong ids = new AtomicLong(900L);
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenAnswer(inv -> {
            ProvisionJobEntity job = inv.getArgument(0);
            ReflectionTestUtils.setField(job, "id", ids.getAndIncrement());
            job.setStatus("PENDING");
            job.setApprovalStatus("NOT_REQUIRED");
            return job;
        });
    }

    /** Planner stand-in: the root selects customers 1 and 2; cards selects whatever the linked keys point at. */
    private static final class FixedPlanner implements CrossApplicationKeyCoordinator.ApplicationPlanner {
        @Override
        public io.forgetdm.subset.SubsetService.SubsetPlan plan(Long datasetId, JsonNode spec,
                                                                List<io.forgetdm.subset.SubsetService.SeedKeys> seeds) {
            var plan = new io.forgetdm.subset.SubsetService.SubsetPlan();
            if (seeds.isEmpty()) {
                plan.driverTable = "customers";
                plan.slices.put("customers", io.forgetdm.subset.SubsetService.TableSlice.keyed(
                        "customers", "customer_id", new java.util.LinkedHashSet<>(List.of("1", "2"))));
            } else {
                plan.driverTable = seeds.get(0).table();
                plan.slices.put(seeds.get(0).table(), io.forgetdm.subset.SubsetService.TableSlice.keyed(
                        seeds.get(0).table(), seeds.get(0).column(), new java.util.LinkedHashSet<>(seeds.get(0).values())));
            }
            plan.slices.values().forEach(s -> plan.rowCounts.put(s.table(), s.pkValues().size()));
            plan.totalRows = plan.rowCounts.values().stream().mapToLong(Integer::longValue).sum();
            plan.loadOrder = List.copyOf(plan.slices.keySet());
            return plan;
        }

        @Override
        public io.forgetdm.subset.SubsetService.SubsetPlan extend(Long datasetId, JsonNode spec,
                                                                  io.forgetdm.subset.SubsetService.SubsetPlan base,
                                                                  List<io.forgetdm.subset.SubsetService.SeedKeys> newSeeds) {
            var plan = io.forgetdm.subset.SubsetService.copyOf(base);
            for (var seed : newSeeds) {
                plan.slices.computeIfAbsent(seed.table(), t -> io.forgetdm.subset.SubsetService.TableSlice.keyed(
                        t, seed.column(), new java.util.LinkedHashSet<>())).pkValues().addAll(seed.values());
            }
            plan.rowCounts.clear();
            plan.slices.values().forEach(s -> plan.rowCounts.put(s.table(), s.pkValues().size()));
            plan.totalRows = plan.rowCounts.values().stream().mapToLong(Integer::longValue).sum();
            return plan;
        }

        @Override
        public Set<String> columnValues(Long datasetId, JsonNode spec, io.forgetdm.subset.SubsetService.SubsetPlan plan,
                                        String table, String column) {
            var slice = plan.slices.get(table);
            return slice == null ? Set.of() : Set.copyOf(slice.pkValues());
        }
    }

    @Test
    void linkedApplicationsLaunchFromOneFrozenRootSelection() {
        approveRun();
        configureLinkedCoreAndCards("""
                [{"id":"customer-cardholder","enabled":true,"preference":"AUTO","kind":"PARENT_CHILD",
                  "source":"ENTITY_ARCHITECTURE","q1":true,"q2":true,
                  "parentSliceId":"core","parentTable":"customers","parentColumn":"customer_id",
                  "childSliceId":"cards","childTable":"cardholders","childColumn":"core_customer_id"}]
                """);
        ReflectionTestUtils.setField(service, "keyCoordinator", new CrossApplicationKeyCoordinator(
                new FixedPlanner(), new io.forgetdm.provision.CoordinatedKeyManifestRegistry(), null, "test-secret"));

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Linked release",
                        "SUBSET_MASK", "PROD", "UAT", "APPROVED_RUN_READY", null, null, null, List.of(), 2));
        assertTrue(String.valueOf(plan.get("validationJson")).contains("CROSS_APPLICATION_KEYS"));
        Map<String, Object> launch = service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, "seed1",
                        "REPLACE", "DELETE", 2, null, 99L, "SINGLE", null, null));

        assertEquals("KEYS", ((Map<?, ?>) launch.get("keyCoordination")).get("mode"));
        var captor = org.mockito.ArgumentCaptor.forClass(ProvisionJobEntity.class);
        verify(provisioning, times(2)).submit(captor.capture());
        String coreSpec = captor.getAllValues().get(0).getSpecJson();
        String cardsSpec = captor.getAllValues().get(1).getSpecJson();
        assertTrue(coreSpec.contains("\"coordinatedKeyManifest\""));
        assertTrue(coreSpec.contains("\"role\":\"ROOT\""));
        assertTrue(coreSpec.contains("\"maxDriverRows\":2"));
        assertTrue(cardsSpec.contains("\"role\":\"LINKED\""));
        assertTrue(cardsSpec.contains("\"maxDriverRows\":0"));
        assertTrue(coreSpec.contains("customers.customer_id"));
        assertTrue(cardsSpec.contains("cardholders.core_customer_id"));
    }

    @Test
    void applicationsWithoutALinkAreNotLaunchedIndependently() {
        approveRun();
        configureLinkedCoreAndCards("[]");

        Map<String, Object> plan = service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest("Unlinked release",
                        "SUBSET_MASK", "PROD", "UAT", "APPROVED_RUN_READY", null, null, null));
        ApiException refused = assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(null, null, null, "seed1",
                        "REPLACE", "DELETE", 2, null, 99L, "SINGLE", null, null)));

        assertTrue(refused.getMessage().contains("no enabled cross-application relationship"), refused.getMessage());
        verify(provisioning, never()).submit(any());
    }

    private void approveRun() {
        Map<String, Object> gov = service.createGovernanceRequest(1L,
                new BusinessEntityEnterpriseService.GovernanceRequestRequest("BUSINESS_ENTITY", 1L, "RUN", "checker1", "HIGH", null));
        asUser("checker1", () -> service.approveGovernanceRequest(((Number) gov.get("id")).longValue(),
                new BusinessEntityEnterpriseService.DecisionRequest("checker1", "approved", "signed")));
    }

    private <T> T asUser(String username, Supplier<T> work) {
        return AccessContext.callAs(new AccessPrincipal(99L, username, username, Set.of("TDM_ARCHITECT"),
                Set.of("datascope.manage", "provision.approve")), null, work);
    }

    private BusinessEntityMemberEntity member(Long id, Long ds, String table, String keys, String role) {
        BusinessEntityMemberEntity m = new BusinessEntityMemberEntity();
        m.setId(id);
        m.setEntityId(1L);
        m.setDataSourceId(ds);
        m.setTableName(table);
        m.setKeyColumns(keys);
        m.setLogicalRole(role);
        return m;
    }

    private DataSourceEntity source(Long id, String kind) {
        DataSourceEntity ds = new DataSourceEntity();
        ds.setId(id);
        ds.setName("source-" + id);
        ds.setKind(kind);
        ds.setRole("BOTH");
        ds.setJdbcUrl("jdbc:h2:mem:none");
        return ds;
    }

    private BusinessEntityEnterpriseService.ApplicationTargetRequest inPlaceRoute(
            Long targetDataSourceId,
            String targetSchema,
            String targetPrep,
            Object targetTableMappings,
            boolean confirmed) {
        return new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                201L, "Customer Scope", targetDataSourceId, targetSchema, 301L,
                "IN_PLACE", targetPrep, 10_000, true, targetTableMappings, List.of(),
                "JDBC", List.of("ROW_COUNT", "REFERENTIAL_INTEGRITY", "PRIVACY"),
                "DATABASE", Map.of(), confirmed);
    }

    private DataSetDefinitionEntity dataset(Long id) {
        return dataset(id, 101L, 102L, "Customer Scope");
    }

    private DataSetDefinitionEntity dataset(Long id, Long sourceId, Long targetId, String name) {
        DataSetDefinitionEntity def = new DataSetDefinitionEntity();
        ReflectionTestUtils.setField(def, "id", id);
        def.setName(name);
        def.setDataSourceId(sourceId);
        def.setTargetDataSourceId(targetId);
        def.setPolicyId(301L);
        def.setSchemaName("public");
        def.setTargetSchemaName("uat");
        def.setDriverTable("customers");
        def.setDriverFilter("customer_id > 0");
        return def;
    }

    private void createTables() {
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
                CREATE TABLE be_issue_packages (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, issue_key VARCHAR(160), title VARCHAR(300),
                  severity VARCHAR(40), source_environment VARCHAR(120), target_environment VARCHAR(120), snapshot_id BIGINT,
                  reservation_id BIGINT, recreation_mode VARCHAR(60), privacy_action VARCHAR(60), status VARCHAR(40),
                  business_keys_json CLOB, package_manifest_json CLOB, replay_instructions CLOB, approval_status VARCHAR(40) DEFAULT 'NOT_REQUESTED',
                  created_by VARCHAR(200), approved_by VARCHAR(200), expires_at TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_lookalike_profiles (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, name VARCHAR(220), objective CLOB,
                  privacy_mode VARCHAR(80), sample_policy VARCHAR(80), row_goal BIGINT, generator_plan_json CLOB,
                  safety_report_json CLOB, status VARCHAR(40), created_by VARCHAR(200), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_catalog_assets (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, asset_type VARCHAR(80), asset_id BIGINT,
                  qualified_name VARCHAR(500) UNIQUE, display_name VARCHAR(300), owner_username VARCHAR(200), domain VARCHAR(120),
                  tags CLOB, certification_status VARCHAR(60), lineage_json CLOB, dependencies_json CLOB, quality_score DOUBLE,
                  status VARCHAR(40), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_governance_requests (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, object_type VARCHAR(80), object_id BIGINT,
                  action VARCHAR(120), requested_by VARCHAR(200), reviewer VARCHAR(200), status VARCHAR(40), risk_level VARCHAR(40),
                  risk_json CLOB, evidence_json CLOB, comments CLOB, signed_by VARCHAR(200), signed_at TIMESTAMP,
                  e_signature_hash VARCHAR(200), due_at TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_entity_execution_plans (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, name VARCHAR(220), operation_type VARCHAR(80),
                  source_environment VARCHAR(120), target_environment VARCHAR(120), mode VARCHAR(80), status VARCHAR(40),
                  issue_package_id BIGINT, lookalike_profile_id BIGINT, approved_request_id BIGINT, plan_json CLOB,
                  validation_json CLOB, loader_strategy_json CLOB, reconciliation_json CLOB, certification_json CLOB,
                  reconciled_at TIMESTAMP, certified_at TIMESTAMP, created_by VARCHAR(200),
                  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_operational_packages (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, execution_plan_id BIGINT, package_type VARCHAR(80),
                  name VARCHAR(220), status VARCHAR(40), manifest_json CLOB, shell_script CLOB, health_check_json CLOB,
                  promotion_json CLOB, created_by VARCHAR(200), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_operational_package_versions (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, package_id BIGINT, entity_id BIGINT, version_number INTEGER,
                  status VARCHAR(40), artifact_hash VARCHAR(128), manifest_json CLOB, shell_script CLOB, health_check_json CLOB,
                  promotion_json CLOB, immutable_manifest_json CLOB, retention_policy VARCHAR(80), retention_until TIMESTAMP,
                  created_by VARCHAR(200), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_operational_package_promotions (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, package_id BIGINT, entity_id BIGINT, version_id BIGINT,
                  from_environment VARCHAR(120), to_environment VARCHAR(120), status VARCHAR(40), approved_request_id BIGINT,
                  evidence_json CLOB, requested_by VARCHAR(200), approved_by VARCHAR(200), promoted_at TIMESTAMP,
                  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_execution_plan_runs (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, entity_id BIGINT, execution_plan_id BIGINT, engine VARCHAR(40),
                  engine_run_id VARCHAR(120), engine_status VARCHAR(80), status VARCHAR(40), launch_request_json CLOB,
                  launch_result_json CLOB, loader_strategy_json CLOB, created_by VARCHAR(200),
                  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE synthetic_generation_jobs (
                  id VARCHAR(80) PRIMARY KEY, status VARCHAR(30), plan_json CLOB,
                  started_at TIMESTAMP, updated_at TIMESTAMP)
                """);
    }
}
