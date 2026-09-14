package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.dataset.DataSetDefinitionEntity;
import io.forgetdm.dataset.DataSetDefinitionRepository;
import io.forgetdm.dataset.SchemaDriftService;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.mainframe.DataScopeMainframeAssetService;
import io.forgetdm.mainframe.DataScopeMainframeRunService;
import io.forgetdm.provision.ProvisionJobEntity;
import io.forgetdm.provision.ProvisioningService;
import io.forgetdm.provision.SyntheticGenService;
import io.forgetdm.provision.loader.NativeLoadRegistry;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.GovernedReferenceGuard;
import io.forgetdm.virtualization.VirtualizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Focused executable contracts for the Entity Architecture execution hand-off.
 *
 * These tests intentionally exercise public service methods and the persisted run evidence. They
 * protect the boundary where a published logical architecture becomes an immutable physical job.
 */
class BusinessEntityExecutionContractTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private JdbcTemplate jdbc;
    private BusinessEntityService entities;
    private DataSourceRepository dataSources;
    private ProvisioningService provisioning;
    private DataSetDefinitionRepository datasets;
    private SchemaDriftService schemaDrift;
    private SyntheticGenService synthetic;
    private BusinessEntityEnterpriseService service;
    private BusinessEntityDefinitionEntity entity;
    private BusinessEntityMemberEntity member;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:be_execution_contract;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"));
        createExecutionTables();

        entities = mock(BusinessEntityService.class);
        dataSources = mock(DataSourceRepository.class);
        provisioning = mock(ProvisioningService.class);
        datasets = mock(DataSetDefinitionRepository.class);
        schemaDrift = mock(SchemaDriftService.class);
        when(schemaDrift.current(org.mockito.ArgumentMatchers.anyLong())).thenReturn(Map.of(
                "baselineRequired", false, "blocking", false, "status", "READY"));
        synthetic = mock(SyntheticGenService.class);

        entity = new BusinessEntityDefinitionEntity();
        entity.setId(1L);
        entity.setName("Customer 360");
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(7);
        entity.setPublishedVersionNo(7);
        entity.setRootTable("customers");
        entity.setBusinessKeyColumns("customer_id");
        entity.setPrimaryDatasetId(201L);

        member = new BusinessEntityMemberEntity();
        member.setId(11L);
        member.setEntityId(1L);
        member.setApplicationId("app-core");
        member.setSystemName("Core Banking");
        member.setDataSourceId(101L);
        member.setDatasetId(201L);
        member.setSchemaName("public");
        member.setTableName("customers");
        member.setKeyColumns("customer_id");
        member.setLogicalRole("customer");
        member.setCompiledFilterExpr("status = 'ACTIVE'");

        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(member), null, Map.of(101L, "source-postgres")));
        DataSourceEntity source = source(101L, "POSTGRES", "SOURCE");
        DataSourceEntity target = source(102L, "POSTGRES", "TARGET");
        when(dataSources.findAllById(any())).thenReturn(List.of(source));
        when(dataSources.findById(101L)).thenReturn(Optional.of(source));
        when(dataSources.findById(102L)).thenReturn(Optional.of(target));
        when(datasets.findById(201L)).thenReturn(Optional.of(dataset()));

        service = new BusinessEntityEnterpriseService(
                jdbc,
                entities,
                dataSources,
                mock(AuditService.class),
                provisioning,
                datasets,
                schemaDrift,
                synthetic,
                new NativeLoadRegistry(),
                mock(BusinessEntityCapsuleService.class),
                new ForgeProps(),
                mock(GovernedReferenceGuard.class),
                mock(DataScopeMainframeAssetService.class),
                mock(DataScopeMainframeRunService.class));
    }

    @Test
    void freezesExplicitMaskGenerateAndPassthroughActionsIntoProvisionJob() throws Exception {
        entity.setArchitecturePlanMode("HYBRID");
        entity.setArchitectureJson("""
                {
                  "planMode": "HYBRID",
                  "applications": [{"id":"app-core","tables":["customers"]}],
                  "relationships": [],
                  "tablePlans": [{"sliceId":"app-core","table":"customers","q1":true,"q2":false}],
                  "fieldRules": [
                    {"sliceId":"app-core","table":"customers","column":"email","executionAction":"MASK","function":"EMAIL"},
                    {"sliceId":"app-core","table":"customers","column":"test_reference","executionAction":"GENERATE","generator":"UUID"},
                    {"sliceId":"app-core","table":"customers","column":"customer_id","executionAction":"PASSTHROUGH"}
                  ]
                }
                """);

        ProvisionJobEntity submitted = new ProvisionJobEntity();
        ReflectionTestUtils.setField(submitted, "id", 900L);
        submitted.setStatus("PENDING");
        submitted.setApprovalStatus("NOT_REQUIRED");
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenReturn(submitted);

        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Hybrid customer release", "HYBRID", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null)));

        // A later edit must not leak into an already-created execution plan.
        entity.setArchitectureJson("""
                {"planMode":"PASSTHROUGH","applications":[{"id":"app-core","tables":["customers"]}],
                 "relationships":[],"tablePlans":[],
                 "fieldRules":[{"sliceId":"app-core","table":"customers","column":"email","executionAction":"PASSTHROUGH"}]}
                """);

        service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(
                        102L, "uat", null, "stable-seed", "REPLACE", "DELETE",
                        100, null, 42L, "SINGLE", null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(ProvisionJobEntity.class);
        verify(provisioning).submit(captor.capture());
        ProvisionJobEntity job = captor.getValue();
        Map<String, Object> spec = JSON.readValue(job.getSpecJson(), new TypeReference<>() {});

        assertEquals("SUBSET_MASK", job.getJobType(), "DataScope remains the physical engine dispatch type");
        assertEquals("HYBRID", spec.get("operationType"));
        assertEquals("MIXED", spec.get("provisioningMode"));
        assertEquals("PASSTHROUGH", spec.get("defaultFieldAction"));
        assertEquals(7, ((Number) spec.get("architectureVersionNo")).intValue());
        assertEquals(true, spec.get("explicitFieldActionContract"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rules = (List<Map<String, Object>>) spec.get("fieldRules");
        Map<String, String> actionsByColumn = rules.stream().collect(java.util.stream.Collectors.toMap(
                rule -> String.valueOf(rule.get("column")),
                rule -> String.valueOf(rule.get("executionAction"))));
        assertEquals(Map.of(
                "email", "MASK",
                "test_reference", "GENERATE",
                "customer_id", "PASSTHROUGH"), actionsByColumn);
        assertEquals("ENTITY_ARCHITECTURE_VALIDATED",
                ((Map<?, ?>) ((List<?>) spec.get("tableCriteria")).get(0)).get("source"));
    }

    @Test
    void publishedArchitectureSyntheticGenerationUsesFrozenSourceIndependentPlanWithoutLookalikeProfile() throws Exception {
        BusinessEntityMemberEntity cardMember = new BusinessEntityMemberEntity();
        cardMember.setId(12L);
        cardMember.setEntityId(1L);
        cardMember.setApplicationId("app-cards");
        cardMember.setSystemName("Card Servicing");
        cardMember.setDataSourceId(103L);
        cardMember.setDatasetId(202L);
        cardMember.setSchemaName("cards");
        cardMember.setTableName("card_accounts");
        cardMember.setKeyColumns("card_account_id");
        cardMember.setLogicalRole("card-account");

        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[
                    {"id":"app-core","tables":["customers"]},
                    {"id":"app-cards","tables":["card_accounts"]}
                  ],
                  "relationships":[],
                  "tablePlans":[],
                  "fieldRules":[
                    {"sliceId":"app-core","table":"customers","column":"customer_id",
                     "dataType":"BIGINT","executionAction":"GENERATE","generator":"NUMERIC_STRING",
                     "generatorParam1":"12","dependencyGroup":"customer-id"},
                    {"sliceId":"app-cards","table":"card_accounts","column":"core_customer_no",
                     "dataType":"VARCHAR(32)","executionAction":"GENERATE","generator":"ALPHANUMERIC",
                     "generatorParam1":"16","dependencyGroup":"customer-number"}
                  ]
                }
                """);

        DataSourceEntity coreSource = source(101L, "POSTGRES", "SOURCE");
        DataSourceEntity cardSource = source(103L, "ORACLE", "SOURCE");
        DataSourceEntity coreTarget = source(102L, "POSTGRES", "TARGET");
        DataSourceEntity cardTarget = source(104L, "ORACLE", "TARGET");
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(member, cardMember), null,
                Map.of(101L, "source-postgres", 103L, "source-oracle")));
        when(dataSources.findAllById(any())).thenReturn(List.of(coreSource, cardSource));
        when(dataSources.findById(101L)).thenReturn(Optional.of(coreSource));
        when(dataSources.findById(102L)).thenReturn(Optional.of(coreTarget));
        when(dataSources.findById(103L)).thenReturn(Optional.of(cardSource));
        when(dataSources.findById(104L)).thenReturn(Optional.of(cardTarget));

        DataSetDefinitionEntity cards = dataset();
        ReflectionTestUtils.setField(cards, "id", 202L);
        cards.setName("Cards Scope");
        cards.setDataSourceId(103L);
        cards.setTargetDataSourceId(104L);
        cards.setSchemaName("cards");
        cards.setTargetSchemaName("cards_uat");
        cards.setDriverTable("card_accounts");
        when(datasets.findById(202L)).thenReturn(Optional.of(cards));

        List<BusinessEntityEnterpriseService.ApplicationTargetRequest> routes = List.of(
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "core_uat", null,
                        "REPLACE", "DELETE", 5000, true, Map.of(), "JDBC",
                        List.of("ROW_COUNT", "PRIVACY")),
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        202L, "Card Servicing", 104L, "cards_uat", null,
                        "REPLACE", "DELETE", 5000, true, Map.of(), "JDBC",
                        List.of("ROW_COUNT", "PRIVACY")));

        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Architecture generation fan-out", "SYNTHETIC_GENERATION", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, routes, 37)));
        Map<String, Object> acceptedValidation = JSON.readValue(
                String.valueOf(plan.get("validationJson")), new TypeReference<>() {});
        assertEquals(true, acceptedValidation.get("ready"));
        assertEquals("NOT_APPLICABLE", preflight(acceptedValidation, "SCHEMA_BASELINE").get("status"));

        // An approved plan must keep the published mapping it froze even if the editable object changes later.
        entity.setArchitectureJson("""
                {"planMode":"PASSTHROUGH","applications":[{"id":"app-core","tables":["customers"]}],
                 "relationships":[],"tablePlans":[],"fieldRules":[]}
                """);

        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "architecture-contract-1", "status", "PENDING"));

        Map<String, Object> launch = service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(
                        null, null, null, "stable-seed", null, null,
                        null, null, null, "SINGLE", null, null));

        assertEquals("SYNTHETIC", launch.get("engine"));
        assertEquals(true, launch.get("sourceIndependent"));
        assertEquals(37L, launch.get("rowsPerTable"));
        assertEquals(2, ((Number) launch.get("plannedTables")).intValue());
        assertEquals(74L, launch.get("plannedRows"));
        verify(provisioning, never()).submit(any());

        var captor = org.mockito.ArgumentCaptor.forClass(SyntheticGenService.GenPlan.class);
        verify(synthetic).startGenerateForExecution(captor.capture(),
                anyLong(), anyLong(), anyString(), anyString());
        SyntheticGenService.GenPlan generation = captor.getValue();
        assertEquals("SINGLE", generation.executionMode());
        assertEquals(2, generation.tables().size());
        assertTrue(generation.tables().stream().allMatch(table -> table.rowCount().equals(37L)));
        assertEquals(2, generation.targetSystems().size());

        Map<Long, SyntheticGenService.TargetSystem> targetsById = generation.targetSystems().stream()
                .collect(java.util.stream.Collectors.toMap(
                        SyntheticGenService.TargetSystem::targetDataSourceId, targetSystem -> targetSystem));
        assertEquals(Set.of(102L, 104L), targetsById.keySet());
        assertEquals("core_uat", targetsById.get(102L).targetSchema());
        assertEquals("cards_uat", targetsById.get(104L).targetSchema());
        assertEquals(List.of("customers"), targetsById.get(102L).tables().stream()
                .map(SyntheticGenService.TableProjection::physicalTable).toList());
        assertEquals(List.of("card_accounts"), targetsById.get(104L).tables().stream()
                .map(SyntheticGenService.TableProjection::physicalTable).toList());

        Integer runs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM be_execution_plan_runs WHERE execution_plan_id = ? AND engine = 'SYNTHETIC'",
                Integer.class, plan.get("id"));
        assertEquals(1, runs);
    }

    @Test
    void frozenSyntheticFileTargetNormalizesLegacyTruncateOnlySettingsAndRetainsRequestedRows() {
        configureSimpleSyntheticArchitecture();
        BusinessEntityExecutionOutputService outputs = mock(BusinessEntityExecutionOutputService.class);
        Map<String, Object> outputConfiguration = Map.of("fileName", "customers.csv");
        when(outputs.validateTarget("CSV", outputConfiguration))
                .thenReturn(new BusinessEntityExecutionOutputService.ValidatedTarget(
                        "CSV", outputConfiguration));
        ReflectionTestUtils.setField(service, "executionOutputService", outputs);

        BusinessEntityEnterpriseService.ApplicationTargetRequest legacyFileRoute =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", null, null, null,
                        "TRUNCATE_ONLY", "TRUNCATE", 5000, true,
                        Map.of(), List.of(), "AUTOMATIC", List.of("ROW_COUNT", "PRIVACY"),
                        "CSV", outputConfiguration);
        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Legacy truncate-only CSV generation", "SYNTHETIC_GENERATION", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(legacyFileRoute), 41)));

        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "legacy-file-output-1", "status", "PENDING"));

        service.launchExecutionPlan(((Number) plan.get("id")).longValue(), null);

        var captor = org.mockito.ArgumentCaptor.forClass(SyntheticGenService.GenPlan.class);
        verify(synthetic).startGenerateForExecution(captor.capture(),
                anyLong(), anyLong(), anyString(), anyString());
        SyntheticGenService.GenPlan compiled = captor.getValue();
        assertEquals(1, compiled.targetSystems().size());
        SyntheticGenService.TargetSystem target = compiled.targetSystems().get(0);
        assertEquals("CSV", target.targetType());
        assertEquals("INSERT", target.loadAction(),
                "file output must never inherit the database-only truncate action");
        assertEquals("NONE", target.targetPrep(),
                "file output must never inherit database target preparation");
        assertEquals(1, target.tables().size());
        String logicalTable = target.tables().get(0).logicalTable();
        assertEquals(41L, compiled.tables().stream()
                        .filter(table -> table.name().equals(logicalTable))
                        .findFirst().orElseThrow().rowCount(),
                "normalization must preserve the requested generated row count");
    }

    @Test
    void missingSourceSchemaBaselineDoesNotBlockSourceIndependentArchitectureGeneration() throws Exception {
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
                     "generatorParam1":"12","dependencyGroup":"customer-id"}
                  ]
                }
                """);
        when(schemaDrift.current(201L)).thenReturn(Map.of(
                "datasetId", 201L,
                "datasetName", "Customer Scope",
                "baselineRequired", true,
                "blocking", false,
                "status", "BASELINE_REQUIRED"));

        BusinessEntityEnterpriseService.ApplicationTargetRequest route =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "uat", null,
                        "REPLACE", "DELETE", 5000, true, Map.of(), "JDBC",
                        List.of("ROW_COUNT", "PRIVACY"));
        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Synthetic without baseline", "SYNTHETIC_GENERATION", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(route), 25)));

        Map<String, Object> validation = JSON.readValue(
                String.valueOf(plan.get("validationJson")), new TypeReference<>() {});
        assertEquals(true, validation.get("ready"));
        Map<String, Object> baselineCheck = preflight(validation, "SCHEMA_BASELINE");
        assertEquals("NOT_APPLICABLE", baselineCheck.get("status"));
        assertTrue(String.valueOf(baselineCheck.get("message")).contains("source-independent"));
        assertFalse(String.valueOf(validation.get("errors")).contains("source-schema baseline"));

        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "source-independent-1", "status", "PENDING"));
        Map<String, Object> launch = service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(), null);

        assertEquals("SYNTHETIC", launch.get("engine"));
        assertEquals(true, launch.get("sourceIndependent"));
        verify(provisioning, never()).submit(any());
        verify(synthetic).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void legacyDatabaseTargetJsonStillFreezesAsDatabaseRoute() throws Exception {
        BusinessEntityEnterpriseService.ApplicationTargetRequest legacy = JSON.readValue("""
                {
                  "datasetId": 201,
                  "systemName": "Core Banking",
                  "targetDataSourceId": 102,
                  "targetSchema": "uat",
                  "loadAction": "REPLACE",
                  "targetPrep": "DELETE",
                  "batchSize": 5000,
                  "required": true,
                  "targetTableMappings": {},
                  "targetColumnMappings": [],
                  "loaderStrategy": "JDBC",
                  "validationRules": ["ROW_COUNT"]
                }
                """, BusinessEntityEnterpriseService.ApplicationTargetRequest.class);

        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Legacy database route", "SUBSET_MASK", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(legacy))));

        Map<String, Object> frozen = JSON.readValue(
                String.valueOf(plan.get("planJson")), new TypeReference<>() {});
        @SuppressWarnings("unchecked")
        Map<String, Object> route = ((List<Map<String, Object>>) frozen.get("applicationSlices")).get(0);
        assertEquals("DATABASE", route.get("targetType"));
        assertEquals(Map.of(), route.get("outputConfiguration"));
        assertEquals(102L, ((Number) route.get("targetDataSourceId")).longValue());
    }

    @Test
    void dataScopeCsvTargetPassesReadinessAndFreezesTheOutputRoute() throws Exception {
        BusinessEntityExecutionOutputService outputs = mock(BusinessEntityExecutionOutputService.class);
        when(outputs.validateTarget("CSV", Map.of("fileName", "masked-customers.csv")))
                .thenReturn(new BusinessEntityExecutionOutputService.ValidatedTarget(
                        "CSV", Map.of("fileName", "masked-customers.csv")));
        ReflectionTestUtils.setField(service, "executionOutputService", outputs);

        BusinessEntityEnterpriseService.ApplicationTargetRequest fileRoute =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", null, null, null,
                        "REPLACE", "NONE", 5000, true, Map.of(), List.of(), "AUTOMATIC",
                        List.of("ROW_COUNT"), "CSV", Map.of("fileName", "masked-customers.csv"));

        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Subset CSV route", "SUBSET_MASK", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(fileRoute))));

        Map<String, Object> validation = JSON.readValue(
                String.valueOf(plan.get("validationJson")), new TypeReference<>() {});
        assertEquals(true, validation.get("ready"));
        assertEquals(List.of(), validation.get("errors"));
        Map<String, Object> frozen = JSON.readValue(
                String.valueOf(plan.get("planJson")), new TypeReference<>() {});
        @SuppressWarnings("unchecked")
        Map<String, Object> route = ((List<Map<String, Object>>) frozen.get("applicationSlices")).get(0);
        assertEquals("CSV", route.get("targetType"));
        assertEquals(Map.of("fileName", "masked-customers.csv"), route.get("outputConfiguration"));
        verify(outputs).validateTarget("CSV", Map.of("fileName", "masked-customers.csv"));
    }

    @Test
    void artifactMetadataAndDownloadAuthorizeTheOwningPlanBeforeAccessingOutputStorage() {
        insertPlan(77L, "COMPLETED");
        BusinessEntityExecutionOutputService outputs = mock(BusinessEntityExecutionOutputService.class);
        ReflectionTestUtils.setField(service, "executionOutputService", outputs);
        when(entities.getDetail(1L)).thenThrow(ApiException.forbidden("Business Entity access denied"));

        ApiException listDenied = assertThrows(ApiException.class, () -> service.executionArtifacts(77L));
        assertEquals(HttpStatus.FORBIDDEN, listDenied.getStatus());
        verify(outputs, never()).list(anyLong());

        ApiException downloadDenied = assertThrows(ApiException.class,
                () -> service.downloadExecutionArtifact(77L, 700L));
        assertEquals(HttpStatus.FORBIDDEN, downloadDenied.getStatus());
        verify(outputs, never()).download(anyLong(), anyLong());
    }

    @Test
    void newSyntheticPlansDefaultToFreshAndFreezeTheirDatasetIdentityAtPlanTime() throws Exception {
        configureSimpleSyntheticArchitecture();
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "fresh-dataset-1", "status", "PENDING"));

        Map<String, Object> firstPlan = createSyntheticPlan("Fresh customer release one", null, null);
        Map<String, Object> firstFrozen = JSON.readValue(
                String.valueOf(firstPlan.get("planJson")), new TypeReference<>() {});

        assertEquals("FRESH", firstFrozen.get("generationDatasetMode"));
        assertTrue(firstFrozen.get("generationSeed") instanceof Number);
        assertTrue(String.valueOf(firstFrozen.get("generationInstanceId"))
                .matches("[0-9a-fA-F-]{36}"));
        assertTrue(String.valueOf(firstFrozen.get("generationReferenceInstant")).contains("T"));

        service.launchExecutionPlan(((Number) firstPlan.get("id")).longValue(), null);

        var captor = org.mockito.ArgumentCaptor.forClass(SyntheticGenService.GenPlan.class);
        verify(synthetic).startGenerateForExecution(captor.capture(),
                anyLong(), anyLong(), anyString(), anyString());
        SyntheticGenService.GenPlan launched = captor.getValue();
        assertEquals(((Number) firstFrozen.get("generationSeed")).longValue(), launched.seed());
        assertEquals(firstFrozen.get("generationInstanceId"), launched.generationInstanceId());
        assertEquals("FRESH", launched.generationDatasetMode());

        Map<String, Object> secondPlan = createSyntheticPlan("Fresh customer release two", null, null);
        Map<String, Object> secondFrozen = JSON.readValue(
                String.valueOf(secondPlan.get("planJson")), new TypeReference<>() {});
        assertEquals("FRESH", secondFrozen.get("generationDatasetMode"));
        assertNotEquals(firstFrozen.get("generationInstanceId"), secondFrozen.get("generationInstanceId"));
        assertNotEquals(((Number) firstFrozen.get("generationSeed")).longValue(),
                ((Number) secondFrozen.get("generationSeed")).longValue());
    }

    @Test
    void callerCannotOverrideTheApprovedSyntheticDatasetSeedAtLaunch() throws Exception {
        configureSimpleSyntheticArchitecture();
        Map<String, Object> plan = createSyntheticPlan("Tamper-resistant customer release", "FRESH", null);
        Map<String, Object> frozen = JSON.readValue(
                String.valueOf(plan.get("planJson")), new TypeReference<>() {});
        long approvedSeed = ((Number) frozen.get("generationSeed")).longValue();
        long callerSeed = approvedSeed == Long.MAX_VALUE ? approvedSeed - 1 : approvedSeed + 1;

        ApiException conflict = assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(
                        null, null, null, null, null, null,
                        null, null, callerSeed, "SINGLE", null, null)));

        assertTrue(conflict.getMessage().contains("identity is frozen"));
        verify(synthetic, never()).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void reuseSameDatasetRequiresACompletedSourceSyntheticPlan() {
        configureSimpleSyntheticArchitecture();

        ApiException missingSource = assertThrows(ApiException.class,
                () -> createSyntheticPlan("Repeat customer release", "REUSE_SAME", null));

        assertTrue(missingSource.getMessage().contains("completed synthetic release"));
        verify(synthetic, never()).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void successfulLaunchClaimsThePlanAndRejectsASecondLaunch() {
        configureSimpleSyntheticArchitecture();
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "claimed-fresh-run", "status", "PENDING"));
        Map<String, Object> plan = createSyntheticPlan("Claim once", "FRESH", null);
        long planId = ((Number) plan.get("id")).longValue();

        service.launchExecutionPlan(planId, null);
        ApiException conflict = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(planId, null));

        assertTrue(conflict.getMessage().contains("approved before launch"));
        assertEquals("RUNNING", service.executionPlan(planId).get("status"));
        verify(synthetic).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void failedLaunchRequiresANewExecutionPlanInsteadOfReportingMissingApproval() {
        configureSimpleSyntheticArchitecture();
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("synthetic engine unavailable"));
        Map<String, Object> plan = createSyntheticPlan("Failed launch", "FRESH", null);
        long planId = ((Number) plan.get("id")).longValue();

        IllegalStateException launchFailure = assertThrows(IllegalStateException.class,
                () -> service.launchExecutionPlan(planId, null));
        ApiException retryConflict = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(planId, null));

        assertTrue(launchFailure.getMessage().contains("synthetic engine unavailable"));
        assertEquals("LAUNCH_FAILED", service.executionPlan(planId).get("status"));
        assertTrue(retryConflict.getMessage().contains("previous launch"));
        assertTrue(retryConflict.getMessage().contains("new execution plan"));
        verify(synthetic).startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void governedRetryUsesTheRetainedEffectiveSequenceOffset() throws Exception {
        configureSimpleSyntheticArchitecture();
        when(synthetic.startGenerateForExecution(any(SyntheticGenService.GenPlan.class),
                anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(Map.of("id", "retained-fresh-run", "status", "PENDING"))
                .thenReturn(Map.of("id", "retained-retry-run", "status", "PENDING"));
        Map<String, Object> plan = createSyntheticPlan("Retry stable identities", "FRESH", null);
        long planId = ((Number) plan.get("id")).longValue();

        service.launchExecutionPlan(planId, null);
        var firstCaptor = org.mockito.ArgumentCaptor.forClass(SyntheticGenService.GenPlan.class);
        verify(synthetic).startGenerateForExecution(firstCaptor.capture(),
                anyLong(), anyLong(), anyString(), anyString());
        SyntheticGenService.GenPlan first = firstCaptor.getValue();
        SyntheticGenService.GenColumn original = first.tables().get(0).columns().get(0);
        SyntheticGenService.GenColumn resolved = new SyntheticGenService.GenColumn(
                original.name(), original.generator(), original.param1(), "900",
                original.primaryKey(), original.fkTable(), original.fkColumn(), original.sqlType(),
                original.fkMin(), original.fkMax());
        SyntheticGenService.GenPlan retained = new SyntheticGenService.GenPlan(
                first.dataset(), List.of(new SyntheticGenService.GenTable(
                        first.tables().get(0).name(), first.tables().get(0).rowCount(), List.of(resolved))),
                first.seed(), first.receiver(), first.targetDataSourceId(), first.targetSchema(),
                first.createTable(), first.dropTable(), first.prepMode(), first.loadAction(), first.targetPrep(),
                first.keyColumns(), first.batchSize(), first.commitEveryRows(), first.continueOnError(),
                first.maxRejects(), first.fastLoad(), first.executionMode(), first.partitionCount(),
                first.partitionSize(), first.targetSystems(), first.generationDatasetMode(),
                first.generationInstanceId(), first.referenceInstant());
        jdbc.update("""
                INSERT INTO synthetic_generation_jobs(id, dataset, status, plan_json, started_at, updated_at)
                VALUES (?, ?, 'FAILED', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, "retained-fresh-run", "retry-stable", JSON.writeValueAsString(retained));
        // This models the explicit governed retry transition after an operator reviews the failed child run.
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'APPROVED' WHERE id = ?", planId);
        org.mockito.Mockito.clearInvocations(synthetic);

        service.launchExecutionPlan(planId, null);

        var retryCaptor = org.mockito.ArgumentCaptor.forClass(SyntheticGenService.GenPlan.class);
        verify(synthetic).startGenerateForExecution(retryCaptor.capture(),
                anyLong(), anyLong(), anyString(), anyString());
        SyntheticGenService.GenPlan retried = retryCaptor.getValue();
        assertEquals("RETRY_SAME", retried.generationDatasetMode());
        assertEquals("900", retried.tables().get(0).columns().get(0).param2());
        assertEquals(first.seed(), retried.seed());
        assertEquals(first.generationInstanceId(), retried.generationInstanceId());
    }

    @Test
    void reuseSameRejectsDateAfterBecauseItsBlankSourceFallbackUsesWallClock() throws Exception {
        configureSimpleSyntheticArchitecture();
        Map<String, Object> sourcePlan = createSyntheticPlan("Source with relative derived date", "FRESH", null);
        long sourcePlanId = ((Number) sourcePlan.get("id")).longValue();
        Map<String, Object> sourceFrozen = JSON.readValue(
                String.valueOf(sourcePlan.get("planJson")), new TypeReference<>() {});
        long seed = ((Number) sourceFrozen.get("generationSeed")).longValue();
        String instanceId = String.valueOf(sourceFrozen.get("generationInstanceId"));
        SyntheticGenService.GenPlan retained = new SyntheticGenService.GenPlan(
                "relative-date", List.of(new SyntheticGenService.GenTable("customer", 1000L, List.of(
                        new SyntheticGenService.GenColumn("customer_id", "SEQUENCE", null, null, true,
                                null, null, "BIGINT", null, null),
                        new SyntheticGenService.GenColumn("due_date", "DATE_AFTER", "optional_date", "30", false,
                                null, null, "DATE", null, null)))),
                seed, "DB", null, null, false, false, null, "INSERT", "NONE", List.of(),
                100, 0, false, 1000, false, "SINGLE", null, null, List.of(),
                "FRESH", instanceId, "2026-08-23T00:00:00Z");
        jdbc.update("""
                INSERT INTO synthetic_generation_jobs(id, dataset, status, plan_json, plan_hash, started_at, updated_at)
                VALUES ('date-after-run', 'relative-date', 'COMPLETED', ?, 'date-after-hash',
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, JSON.writeValueAsString(retained));
        jdbc.update("""
                INSERT INTO be_execution_plan_runs(entity_id, execution_plan_id, engine, engine_run_id,
                    engine_status, status, created_at, updated_at)
                VALUES (1, ?, 'SYNTHETIC', 'date-after-run', 'COMPLETED', 'COMPLETED',
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, sourcePlanId);
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'COMPLETED' WHERE id = ?", sourcePlanId);

        ApiException conflict = assertThrows(ApiException.class,
                () -> createSyntheticPlan("Replay relative derived date", "REUSE_SAME", sourcePlanId));

        assertTrue(conflict.getMessage().contains("DATE_AFTER"));
    }

    @Test
    void rehydratesEveryFrozenApplicationRouteFieldAtLaunch() throws Exception {
        entity.setArchitecturePlanMode("PASSTHROUGH");
        entity.setArchitectureJson("""
                {"planMode":"PASSTHROUGH","applications":[{"id":"app-core","tables":["customers"]}],
                 "relationships":[],"tablePlans":[],"fieldRules":[]}
                """);
        BusinessEntityEnterpriseService.ApplicationTargetRequest frozenRoute =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "uat", null, "REPLACE", "DELETE", 777, true,
                        List.of(Map.of("sourceTable", "customers", "targetTable", "customer_copy")),
                        "JDBC", List.of("ROW_COUNT", "PRIVACY"));

        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Frozen physical customer route", "EXTRACT_ONLY", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(frozenRoute))));

        ProvisionJobEntity submitted = new ProvisionJobEntity();
        ReflectionTestUtils.setField(submitted, "id", 901L);
        submitted.setStatus("PENDING");
        submitted.setApprovalStatus("NOT_REQUIRED");
        when(provisioning.submit(any(ProvisionJobEntity.class))).thenReturn(submitted);

        service.launchExecutionPlan(((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(
                        null, null, null, "stable-seed", null, null,
                        50, null, 42L, "SINGLE", null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(ProvisionJobEntity.class);
        verify(provisioning).submit(captor.capture());
        ProvisionJobEntity job = captor.getValue();
        Map<String, Object> spec = JSON.readValue(job.getSpecJson(), new TypeReference<>() {});
        assertEquals(101L, job.getSourceId());
        assertEquals(102L, job.getTargetId());
        assertEquals(201L, job.getDatasetId());
        assertEquals(301L, job.getPolicyId(), "the effective blueprint policy is part of the frozen route");
        assertEquals("Core Banking", spec.get("applicationSliceLabel"));
        assertEquals("uat", spec.get("targetSchema"));
        assertEquals("REPLACE", spec.get("loadAction"));
        assertEquals("DELETE", spec.get("targetPrep"));
        assertEquals(777, ((Number) spec.get("batchSize")).intValue());
        assertEquals(true, spec.get("required"));
        assertEquals(Map.of("customers", "customer_copy"), spec.get("targetTableMappings"));
        assertEquals("JDBC", spec.get("requestedLoaderStrategy"));
        assertEquals("JDBC", spec.get("nativeLoadMode"));
        assertEquals(List.of("ROW_COUNT", "PRIVACY"), spec.get("validationRules"));
    }

    @Test
    void rejectsApplicationRouteChangesAfterPlanApproval() {
        entity.setArchitecturePlanMode("PASSTHROUGH");
        entity.setArchitectureJson("""
                {"planMode":"PASSTHROUGH","applications":[{"id":"app-core","tables":["customers"]}],
                 "relationships":[],"tablePlans":[],"fieldRules":[]}
                """);
        BusinessEntityEnterpriseService.ApplicationTargetRequest frozenRoute =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "uat", null, "REPLACE", "DELETE", 777, true,
                        Map.of("customers", "customer_copy"), "JDBC", List.of("ROW_COUNT", "PRIVACY"));
        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Immutable physical customer route", "EXTRACT_ONLY", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(frozenRoute))));

        BusinessEntityEnterpriseService.ApplicationTargetRequest changedRoute =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        null, "Core Banking", 102L, "other_schema", null, "REPLACE", "DELETE", 777, true,
                        List.of(Map.of("sourceTable", "customers", "targetTable", "customer_copy")),
                        "JDBC", List.of("ROW_COUNT", "PRIVACY"));
        ApiException conflict = assertThrows(ApiException.class, () -> service.launchExecutionPlan(
                ((Number) plan.get("id")).longValue(),
                new BusinessEntityEnterpriseService.LaunchRequest(
                        null, null, null, null, null, null, null, null, null,
                        null, null, null, List.of(changedRoute))));

        assertTrue(conflict.getMessage().contains("routes are frozen"));
        verify(provisioning, never()).submit(any());
    }

    @Test
    void rejectsStaleArchitectureVersionStatusAndMemberDatasetIdentity() {
        entity.setArchitecturePlanMode("PASSTHROUGH");
        entity.setArchitectureJson("""
                {"planMode":"PASSTHROUGH","applications":[{"id":"app-core","tables":["customers"]}],
                 "relationships":[],"tablePlans":[],"fieldRules":[]}
                """);
        Map<String, Object> plan = asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        "Version bound customer route", "EXTRACT_ONLY", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null)));
        long planId = ((Number) plan.get("id")).longValue();

        entity.setCurrentVersionNo(8);
        ApiException versionConflict = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(planId, null));
        assertTrue(versionConflict.getMessage().contains("version 7"));

        entity.setCurrentVersionNo(7);
        member.setDatasetId(999L);
        ApiException memberConflict = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(planId, null));
        assertTrue(memberConflict.getMessage().contains("member or DataScope identity"));

        member.setDatasetId(201L);
        entity.setStatus("DRAFT");
        ApiException statusConflict = assertThrows(ApiException.class,
                () -> service.launchExecutionPlan(planId, null));
        assertTrue(statusConflict.getMessage().contains("no longer published"));
        verify(provisioning, never()).submit(any());
    }

    @Test
    void oldFailedAttemptBecomesAnIdempotentNoOpWhenItsSliceAlreadyHasANewerSuccess() {
        insertPlan(10L, "RUNNING");
        insertProvisionJob(100L, "FAILED", "core", true, null, null, null);
        insertProvisionJob(101L, "COMPLETED", "core", true, null, null, null);
        insertRun(10L, 100L, "FAILED");
        insertRun(10L, 101L, "COMPLETED");

        Map<String, Object> result = service.retryExecution(10L,
                new BusinessEntityEnterpriseService.RetryRequest(100L, null, false));

        @SuppressWarnings("unchecked")
        Map<String, Object> retry = (Map<String, Object>) result.get("retry");
        assertFalse((Boolean) retry.get("submitted"));
        assertTrue((Boolean) retry.get("idempotent"));
        assertEquals(101L, ((Number) retry.get("jobId")).longValue());
        verify(provisioning, never()).retry(any());
        verify(provisioning, never()).resume(any());

        ApiException foreignJob = assertThrows(ApiException.class, () -> service.retryExecution(10L,
                new BusinessEntityEnterpriseService.RetryRequest(999L, null, true)));
        assertTrue(foreignJob.getMessage().contains("not part of execution plan"));
    }

    @Test
    void treatsBothCancellationSpellingsAsARequiredPartialFailure() {
        insertPlan(20L, "RUNNING");
        insertProvisionJob(200L, "COMPLETED", "core", true, null, null, null);
        insertProvisionJob(201L, "CANCELED", "cards", true, null, null, null);
        insertRun(20L, 200L, "COMPLETED");
        insertRun(20L, 201L, "CANCELED");

        assertEquals("PARTIAL_FAILED", service.executionStatus(20L).get("operationalStatus"));

        jdbc.update("UPDATE provision_jobs SET status = 'CANCELLED' WHERE id = 201");
        assertEquals("PARTIAL_FAILED", service.executionStatus(20L).get("operationalStatus"));
    }

    @Test
    void syntheticOnlyExecutionReportsReconcilesAndCertifiesByEngineQualifiedRunKey() {
        insertPlan(21L, "RUNNING");
        jdbc.update("UPDATE be_entity_execution_plans SET operation_type = 'SYNTHETIC_LOOKALIKE' WHERE id = 21");
        insertEngineRun(21L, "SYNTHETIC", "syn-contract-21", "PENDING",
                "{\"id\":\"syn-contract-21\",\"status\":\"PENDING\"}");
        jdbc.update("""
                INSERT INTO synthetic_generation_jobs(
                    id, dataset, status, rows_done, rows_total, planned_rows, table_count, percent,
                    stage, message, receiver, load_action, plan_json, started_at, finished_at, updated_at)
                VALUES ('syn-contract-21', 'Customer 360', 'COMPLETED', 25, 25, 25, 1, 100,
                    'Completed', 'Synthetic generation completed', 'DB', 'REPLACE',
                    '{"targetDataSourceId":102,"targetSchema":"uat","loadAction":"REPLACE"}',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """);
        jdbc.update("""
                INSERT INTO synthetic_job_partitions(
                    id, job_id, partition_number, dependency_wave, table_name, rows_completed,
                    planned_rows, status, started_at, finished_at)
                VALUES ('syn-contract-21-p1', 'syn-contract-21', 1, 0, 'customers', 25,
                    25, 'COMPLETED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """);

        Map<String, Object> status = service.executionStatus(21L);
        assertEquals("COMPLETED", status.get("operationalStatus"));
        @SuppressWarnings("unchecked")
        Map<String, Object> application = ((List<Map<String, Object>>) status.get("applications")).get(0);
        assertEquals("SYNTHETIC", application.get("engine"));
        assertEquals("SYNTHETIC:syn-contract-21", application.get("runKey"));
        assertEquals(25L, ((Number) application.get("rowsProcessed")).longValue());

        Map<String, Object> reconciled = service.reconcileExecution(21L);
        @SuppressWarnings("unchecked")
        Map<String, Object> reconciliation = (Map<String, Object>) reconciled.get("reconciliation");
        assertEquals(List.of("SYNTHETIC:syn-contract-21"), reconciliation.get("runKeys"));
        assertEquals(List.of(), reconciliation.get("runJobIds"));

        Map<String, Object> certified = service.certifyExecution(21L);
        assertEquals("CERTIFIED", certified.get("status"));
        @SuppressWarnings("unchecked")
        Map<String, Object> certificate = (Map<String, Object>) certified.get("certification");
        assertEquals(List.of("SYNTHETIC:syn-contract-21"), certificate.get("runKeys"));
    }

    @Test
    void fileOutputReconciliationRequiresExactCurrentArtifactAndRowsWritten() throws Exception {
        configureSyntheticOutputRun(31L, "output-run-31", "CSV", "GENERATE", 3L);
        BusinessEntityExecutionOutputService outputs = mock(BusinessEntityExecutionOutputService.class);
        ReflectionTestUtils.setField(service, "executionOutputService", outputs);
        AtomicReference<Map<String, Object>> current = new AtomicReference<>(reconciliationArtifact(
                31L, 81L, "output-run-31", "core", "CSV", 3L, "READY"));
        when(outputs.list(31L)).thenAnswer(ignored -> Map.of(
                "planId", 31L, "retentionDays", 45, "items", List.of(current.get())));

        Map<String, Object> reconciled = service.reconcileExecution(31L);

        assertEquals("RECONCILED", reconciled.get("status"));
        Map<String, Object> evidence = map(reconciled.get("reconciliation"));
        assertEquals("PASSED", evidence.get("status"));
        Map<String, Object> application = maps(evidence.get("applications")).get(0);
        assertEquals("PASSED", map(application.get("validationResults")).get("ROW_COUNT"));
        assertEquals("PASSED", map(application.get("validationResults")).get("PRIVACY"));
        assertEquals(81L, ((Number) map(application.get("outputArtifact")).get("artifactId")).longValue());

        List<Map<String, Object>> mismatches = List.of(
                reconciliationArtifact(31L, 81L, "other-run", "core", "CSV", 3L, "READY"),
                reconciliationArtifact(31L, 81L, "output-run-31", "cards", "CSV", 3L, "READY"),
                reconciliationArtifact(31L, 81L, "output-run-31", "core", "JSON", 3L, "READY"),
                reconciliationArtifact(31L, 81L, "output-run-31", "core", "CSV", 4L, "READY"),
                reconciliationArtifact(31L, 81L, "output-run-31", "core", "CSV", 3L, "STORED"));
        for (Map<String, Object> mismatch : mismatches) {
            resetReconciliation(31L);
            current.set(mismatch);
            ApiException failure = assertThrows(ApiException.class, () -> service.reconcileExecution(31L));
            assertTrue(failure.getMessage().contains("output artifact or delivery evidence"),
                    failure.getMessage());
        }
    }

    @Test
    void httpApiReconciliationRequiresCompleteDeliveryReceipt() throws Exception {
        configureSyntheticOutputRun(32L, "output-run-32", "HTTP_API", "GENERATE", 3L);
        BusinessEntityExecutionOutputService outputs = mock(BusinessEntityExecutionOutputService.class);
        ReflectionTestUtils.setField(service, "executionOutputService", outputs);
        Map<String, Object> delivered = reconciliationArtifact(
                32L, 82L, "output-run-32", "core", "HTTP_API", 3L, "DELIVERED");
        delivered.put("deliveryStatus", "DELIVERED");
        delivered.put("httpStatus", 202);
        delivered.put("deliveredRows", 3L);
        AtomicReference<Map<String, Object>> current = new AtomicReference<>(delivered);
        when(outputs.list(32L)).thenAnswer(ignored -> Map.of(
                "planId", 32L, "retentionDays", 45, "items", List.of(current.get())));

        assertEquals("RECONCILED", service.reconcileExecution(32L).get("status"));

        resetReconciliation(32L);
        Map<String, Object> incomplete = new LinkedHashMap<>(delivered);
        incomplete.put("deliveredRows", 2L);
        current.set(incomplete);
        ApiException failure = assertThrows(ApiException.class, () -> service.reconcileExecution(32L));
        assertTrue(failure.getMessage().contains("output artifact or delivery evidence"));
    }

    @Test
    void outputMediumDoesNotBypassApprovedPiiFieldActionContract() throws Exception {
        configureSyntheticOutputRun(33L, "output-run-33", "CSV", "PASSTHROUGH", 3L);
        BusinessEntityExecutionOutputService outputs = mock(BusinessEntityExecutionOutputService.class);
        ReflectionTestUtils.setField(service, "executionOutputService", outputs);
        when(outputs.list(33L)).thenReturn(Map.of(
                "planId", 33L,
                "retentionDays", 45,
                "items", List.of(reconciliationArtifact(
                        33L, 83L, "output-run-33", "core", "CSV", 3L, "READY"))));

        ApiException failure = assertThrows(ApiException.class, () -> service.reconcileExecution(33L));

        assertTrue(failure.getMessage().contains("approved PII"), failure.getMessage());
        Map<String, Object> plan = service.executionPlan(33L);
        Map<String, Object> evidence = JSON.readValue(
                String.valueOf(plan.get("reconciliationJson")), new TypeReference<>() {});
        assertEquals("FAILED", evidence.get("status"));
        Map<String, Object> application = maps(evidence.get("applications")).get(0);
        assertEquals("FAILED", map(application.get("validationResults")).get("PRIVACY"));
    }

    @Test
    void mainframeOnlyHybridExecutionReportsAndReconcilesItsChildJobs() {
        insertPlan(22L, "RUNNING");
        insertEngineRun(22L, "DATASCOPE_HYBRID", "mf-group-22", "SUBMITTED",
                "{\"engine\":\"DATASCOPE_HYBRID\",\"runId\":\"mf-group-22\"}");
        jdbc.update("""
                INSERT INTO mf_jobs(
                    id, name, status, records_processed, message, files_total, files_done,
                    source_connection_id, target_connection_id, dataset_id, policy_id,
                    execution_plan_id, run_group_id, manifest_json, created_at, started_at, finished_at)
                VALUES (2201, 'Customer VSAM', 'COMPLETED', 12, 'Completed', 1, 1,
                    501, 502, 201, 301, 22, 'mf-group-22', '{}',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """);
        jdbc.update("""
                INSERT INTO mf_job_files(
                    id, job_id, source_name, target_name, status, record_count, ordinal)
                VALUES (2202, 2201, 'PROD.CUSTOMER', 'UAT.CUSTOMER', 'COMPLETED', 12, 0)
                """);

        Map<String, Object> status = service.executionStatus(22L);
        assertEquals("COMPLETED", status.get("operationalStatus"));
        @SuppressWarnings("unchecked")
        Map<String, Object> application = ((List<Map<String, Object>>) status.get("applications")).get(0);
        assertEquals("MAINFRAME", application.get("engine"));
        assertEquals("MAINFRAME:2201", application.get("runKey"));
        assertEquals(12L, ((Number) application.get("rowsProcessed")).longValue());

        Map<String, Object> reconciled = service.reconcileExecution(22L);
        @SuppressWarnings("unchecked")
        Map<String, Object> reconciliation = (Map<String, Object>) reconciled.get("reconciliation");
        assertEquals(List.of("MAINFRAME:2201"), reconciliation.get("runKeys"));
        assertEquals("PASSED", reconciliation.get("status"));
    }

    @Test
    void reconciliationPersistsTableRowLoaderAndConflictEvidence() {
        insertPlan(30L, "RUNNING");
        insertProvisionJob(
                300L,
                "COMPLETED",
                "core",
                true,
                "[{\"table\":\"customers\",\"state\":\"DONE\"}]",
                "{\"rowsRead\":10,\"rowsWritten\":10,\"nativeRowsRejected\":0,"
                        + "\"loaderStrategy\":\"POSTGRES_COPY\",\"nativeEvidenceSha256\":\"sha-300\"}",
                "{}");
        jdbc.update("UPDATE provision_jobs SET rows_processed = 10 WHERE id = 300");
        insertRun(30L, 300L, "COMPLETED");

        Map<String, Object> reconciled = service.reconcileExecution(30L);

        assertEquals("RECONCILED", reconciled.get("status"));
        @SuppressWarnings("unchecked")
        Map<String, Object> evidence = (Map<String, Object>) reconciled.get("reconciliation");
        assertEquals("PASSED", evidence.get("status"));
        assertEquals("FULL", evidence.get("evidenceQuality"));
        assertEquals(10L, ((Number) evidence.get("rowsProcessed")).longValue());
        assertEquals(300L, ((Number) ((List<?>) evidence.get("runJobIds")).get(0)).longValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> contracts = (List<Map<String, Object>>) evidence.get("contracts");
        assertTrue(contracts.stream()
                .filter(contract -> Boolean.TRUE.equals(contract.get("required")))
                .allMatch(contract -> "PASSED".equals(contract.get("status"))));
    }

    @Test
    void acceptsMetadataAsTheBackwardCompatibleEvidenceOnlyBookmarkMode() throws Exception {
        String sourceUrl = "jdbc:h2:mem:be_metadata_alias;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
        try (Connection connection = DriverManager.getConnection(sourceUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS customers (customer_id BIGINT PRIMARY KEY)");
            statement.execute("DELETE FROM customers");
            statement.execute("INSERT INTO customers(customer_id) VALUES (1), (2)");
        }

        BusinessEntityService snapshotEntities = mock(BusinessEntityService.class);
        BusinessEntitySnapshotRepository snapshots = mock(BusinessEntitySnapshotRepository.class);
        BusinessEntitySnapshotMemberRepository snapshotMembers = mock(BusinessEntitySnapshotMemberRepository.class);
        DataSourceService snapshotSources = mock(DataSourceService.class);
        BusinessEntityMemberEntity snapshotMember = new BusinessEntityMemberEntity();
        snapshotMember.setId(11L);
        snapshotMember.setEntityId(1L);
        snapshotMember.setDataSourceId(101L);
        snapshotMember.setTableName("customers");
        snapshotMember.setLogicalRole("customer");
        snapshotMember.setKeyColumns("customer_id");
        when(snapshotEntities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                entity, List.of(snapshotMember), null, Map.of()));

        DataSourceEntity snapshotSource = source(101L, "H2", "SOURCE");
        snapshotSource.setJdbcUrl(sourceUrl);
        when(snapshotSources.get(101L)).thenReturn(snapshotSource);
        when(snapshots.save(any())).thenAnswer(invocation -> {
            BusinessEntitySnapshotEntity saved = invocation.getArgument(0);
            if (saved.getId() == null) ReflectionTestUtils.setField(saved, "id", 77L);
            return saved;
        });
        when(snapshotMembers.saveAll(any())).thenAnswer(invocation -> new ArrayList<>(invocation.getArgument(0)));

        BusinessEntitySnapshotService snapshotService = new BusinessEntitySnapshotService(
                snapshotEntities,
                snapshots,
                snapshotMembers,
                snapshotSources,
                new ConnectionFactory(),
                mock(VirtualizationService.class),
                mock(AuditService.class));

        BusinessEntitySnapshotService.SnapshotDetail created = snapshotService.create(1L,
                new BusinessEntitySnapshotService.SnapshotRequest(
                        "Legacy UI bookmark", "ENTITY_BOOKMARK", "METADATA",
                        "before test cycle", 7, null, null));

        assertEquals("EVIDENCE_ONLY", created.snapshot().getCaptureMode());
        assertEquals("AVAILABLE", created.snapshot().getStatus());
        assertEquals(2L, created.members().get(0).getRowCount());
    }

    private Map<String, Object> asAdmin(java.util.function.Supplier<Map<String, Object>> work) {
        return AccessContext.callAs(new AccessPrincipal(
                99L, "admin", "Admin", Set.of("ADMIN"), Set.of("admin.all")), null, work);
    }

    private void configureSyntheticOutputRun(long planId, String runId, String targetType,
                                             String piiAction, long rows) throws Exception {
        insertPlan(planId, "RUNNING");
        long artifactId = planId + 50;
        Map<String, Object> frozen = new LinkedHashMap<>();
        frozen.put("operationType", "SYNTHETIC");
        frozen.put("fieldRules", List.of(Map.of(
                "sliceId", "core",
                "table", "customers",
                "column", "email",
                "piiType", "EMAIL",
                "piiStatus", "APPROVED",
                "executionAction", piiAction)));
        frozen.put("applicationSlices", List.of(Map.of(
                "sliceKey", "core",
                "targetType", targetType,
                "members", List.of(Map.of("memberId", 11L)))));
        jdbc.update("UPDATE be_entity_execution_plans SET operation_type = 'SYNTHETIC', plan_json = ? WHERE id = ?",
                JSON.writeValueAsString(frozen), planId);

        Map<String, Object> targetEvidence = new LinkedHashMap<>();
        targetEvidence.put("applicationSlice", "core");
        targetEvidence.put("label", "Core Banking");
        targetEvidence.put("syntheticTargetKey", "core-output");
        targetEvidence.put("targetType", targetType);
        targetEvidence.put("required", true);
        targetEvidence.put("plannedRows", rows);
        targetEvidence.put("tables", List.of(Map.of("name", "customers", "rows", rows)));
        insertEngineRun(planId, "SYNTHETIC", runId, "PENDING", JSON.writeValueAsString(Map.of(
                "id", runId,
                "status", "PENDING",
                "applicationTargets", List.of(targetEvidence))));

        Map<String, Object> targetResult = new LinkedHashMap<>();
        targetResult.put("name", "core-output");
        targetResult.put("applicationSlice", "core");
        targetResult.put("targetType", targetType);
        targetResult.put("status", "COMPLETED");
        targetResult.put("artifactId", artifactId);
        targetResult.put("rowCount", rows);
        targetResult.put("sha256", "a".repeat(64));
        targetResult.put("tables", List.of(Map.of("name", "customers", "rows", rows)));
        jdbc.update("""
                INSERT INTO synthetic_generation_jobs(
                    id, dataset, status, rows_done, rows_total, planned_rows, table_count, percent,
                    stage, message, receiver, load_action, plan_json, result_json,
                    started_at, finished_at, updated_at)
                VALUES (?, 'Customer output', 'COMPLETED', ?, ?, ?, 1, 100,
                    'Completed', 'Output created', ?, 'OUTPUT', '{}', ?,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, runId, rows, rows, rows, targetType, JSON.writeValueAsString(Map.of(
                "targets", List.of(targetResult))));
    }

    private static Map<String, Object> reconciliationArtifact(long planId, long artifactId,
                                                               String runId, String slice, String targetType,
                                                               long rows, String status) {
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("artifactId", artifactId);
        artifact.put("executionPlanId", planId);
        artifact.put("engineRunId", runId);
        artifact.put("applicationSlice", slice);
        artifact.put("targetType", targetType);
        artifact.put("fileName", "customers.csv");
        artifact.put("contentType", "text/csv");
        artifact.put("sizeBytes", 512L);
        artifact.put("sha256", "a".repeat(64));
        artifact.put("rowCount", rows);
        artifact.put("status", status);
        artifact.put("expiresAt", Instant.now().plusSeconds(3_600).toString());
        return artifact;
    }

    private void resetReconciliation(long planId) {
        jdbc.update("UPDATE be_entity_execution_plans SET status = 'RUNNING', reconciliation_json = NULL, "
                + "reconciled_at = NULL WHERE id = ?", planId);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private void configureSimpleSyntheticArchitecture() {
        entity.setArchitecturePlanMode("GENERATE");
        entity.setArchitectureJson("""
                {
                  "planMode":"GENERATE",
                  "applications":[{"id":"app-core","tables":["customers"]}],
                  "relationships":[],
                  "tablePlans":[{"sliceId":"app-core","table":"customers","q1":true,"q2":true}],
                  "fieldRules":[
                    {"sliceId":"app-core","table":"customers","column":"customer_id",
                     "dataType":"BIGINT","primaryKey":true,"executionAction":"GENERATE",
                     "generator":"SEQUENCE"}
                  ]
                }
                """);
    }

    private Map<String, Object> createSyntheticPlan(String name, String datasetMode, Long reusePlanId) {
        BusinessEntityEnterpriseService.ApplicationTargetRequest route =
                new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                        201L, "Core Banking", 102L, "uat", null,
                        "INSERT", "NONE", 5000, true, Map.of(), "JDBC",
                        List.of("ROW_COUNT", "REFERENTIAL_INTEGRITY"));
        return asAdmin(() -> service.createExecutionPlan(1L,
                new BusinessEntityEnterpriseService.ExecutionPlanRequest(
                        name, "SYNTHETIC_GENERATION", "PROD", "UAT",
                        "APPROVED_RUN_READY", null, null, null, List.of(route), 1000,
                        datasetMode, reusePlanId)));
    }

    @SuppressWarnings("unchecked")
    private static List<String> ruleColumns(Map<String, Object> spec) {
        return ((List<Map<String, Object>>) spec.get("fieldRules")).stream()
                .map(rule -> String.valueOf(rule.get("column")))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static boolean everyRuleGenerates(Map<String, Object> spec) {
        List<Map<String, Object>> rules = (List<Map<String, Object>>) spec.get("fieldRules");
        return !rules.isEmpty() && rules.stream()
                .allMatch(rule -> "GENERATE".equals(rule.get("executionAction")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> preflight(Map<String, Object> validation, String name) {
        return ((List<Map<String, Object>>) validation.get("preflightChecks")).stream()
                .filter(check -> name.equals(check.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing preflight check " + name));
    }

    private DataSetDefinitionEntity dataset() {
        DataSetDefinitionEntity definition = new DataSetDefinitionEntity();
        ReflectionTestUtils.setField(definition, "id", 201L);
        definition.setName("Customer Scope");
        definition.setDataSourceId(101L);
        definition.setTargetDataSourceId(102L);
        definition.setPolicyId(301L);
        definition.setSchemaName("public");
        definition.setTargetSchemaName("uat");
        definition.setDriverTable("customers");
        definition.setDriverFilter("status = 'ACTIVE'");
        return definition;
    }

    private static DataSourceEntity source(Long id, String kind, String role) {
        DataSourceEntity dataSource = new DataSourceEntity();
        dataSource.setId(id);
        dataSource.setName("source-" + id);
        dataSource.setKind(kind);
        dataSource.setRole(role);
        dataSource.setJdbcUrl("jdbc:h2:mem:none");
        return dataSource;
    }

    private void insertPlan(long id, String status) {
        jdbc.update("""
                INSERT INTO be_entity_execution_plans(
                    id, entity_id, name, operation_type, status, plan_json, validation_json,
                    loader_strategy_json, created_at, updated_at)
                VALUES (?, 1, 'contract plan', 'SUBSET_MASK', ?, '{}', '{}', '{}', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, status);
    }

    private void insertRun(long planId, long jobId, String status) {
        jdbc.update("""
                INSERT INTO be_execution_plan_runs(
                    entity_id, execution_plan_id, engine, engine_run_id, engine_status, status,
                    launch_result_json, loader_strategy_json, created_at, updated_at)
                VALUES (1, ?, 'DATASCOPE', ?, ?, ?, '{}', '{}', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, planId, String.valueOf(jobId), status, status);
    }

    private void insertEngineRun(long planId, String engine, String runId, String status, String launchResultJson) {
        jdbc.update("""
                INSERT INTO be_execution_plan_runs(
                    entity_id, execution_plan_id, engine, engine_run_id, engine_status, status,
                    launch_result_json, loader_strategy_json, created_at, updated_at)
                VALUES (1, ?, ?, ?, ?, ?, ?, '{}', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, planId, engine, runId, status, status, launchResultJson);
    }

    private void insertProvisionJob(long id,
                                    String status,
                                    String slice,
                                    boolean required,
                                    String tableStatesJson,
                                    String metricsJson,
                                    String conflictJson) {
        String spec = "{\"applicationSlice\":\"" + slice + "\",\"required\":" + required
                + ",\"provisioningMode\":\"MASK\",\"fieldRules\":[]}";
        jdbc.update("""
                INSERT INTO provision_jobs(
                    id, name, status, rows_processed, table_states_json, execution_metrics_json,
                    source_id, target_id, dataset_id, policy_id, approval_status, spec_json,
                    conflict_json, created_at)
                VALUES (?, 'job', ?, 0, ?, ?, 101, 102, 201, 301, 'NOT_REQUIRED', ?, ?, CURRENT_TIMESTAMP)
                """, id, status, tableStatesJson, metricsJson, spec, conflictJson);
    }

    private void createExecutionTables() {
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
                CREATE TABLE be_entity_execution_plans (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                  entity_id BIGINT,
                  name VARCHAR(220),
                  operation_type VARCHAR(80),
                  source_environment VARCHAR(120),
                  target_environment VARCHAR(120),
                  mode VARCHAR(80),
                  status VARCHAR(40),
                  issue_package_id BIGINT,
                  lookalike_profile_id BIGINT,
                  approved_request_id BIGINT,
                  plan_json CLOB,
                  validation_json CLOB,
                  loader_strategy_json CLOB,
                  reconciliation_json CLOB,
                  certification_json CLOB,
                  reconciled_at TIMESTAMP,
                  certified_at TIMESTAMP,
                  created_by VARCHAR(200),
                  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                  updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE be_execution_plan_runs (
                  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                  entity_id BIGINT,
                  execution_plan_id BIGINT,
                  engine VARCHAR(40),
                  engine_run_id VARCHAR(120),
                  engine_status VARCHAR(80),
                  status VARCHAR(40),
                  launch_request_json CLOB,
                  launch_result_json CLOB,
                  loader_strategy_json CLOB,
                  created_by VARCHAR(200),
                  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                  updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE data_sources (
                  id BIGINT PRIMARY KEY,
                  name VARCHAR(200),
                  kind VARCHAR(80))
                """);
        jdbc.update("INSERT INTO data_sources(id, name, kind) VALUES (101, 'source', 'POSTGRES')");
        jdbc.update("INSERT INTO data_sources(id, name, kind) VALUES (102, 'target', 'POSTGRES')");
        jdbc.execute("""
                CREATE TABLE provision_jobs (
                  id BIGINT PRIMARY KEY,
                  name VARCHAR(220),
                  status VARCHAR(80),
                  rows_processed BIGINT,
                  message CLOB,
                  table_states_json CLOB,
                  execution_metrics_json CLOB,
                  created_at TIMESTAMP,
                  started_at TIMESTAMP,
                  finished_at TIMESTAMP,
                  source_id BIGINT,
                  target_id BIGINT,
                  dataset_id BIGINT,
                  policy_id BIGINT,
                  approval_status VARCHAR(80),
                  spec_json CLOB,
                  conflict_json CLOB)
                """);
        jdbc.execute("""
                CREATE TABLE synthetic_generation_jobs (
                  id VARCHAR(80) PRIMARY KEY,
                  dataset VARCHAR(200),
                  status VARCHAR(30),
                  rows_done BIGINT,
                  rows_total BIGINT,
                  planned_rows BIGINT,
                  table_count INTEGER,
                  percent INTEGER,
                  stage VARCHAR(160),
                  message CLOB,
                  detail CLOB,
                  current_table VARCHAR(240),
                  receiver VARCHAR(30),
                  load_action VARCHAR(40),
                  plan_json CLOB,
                  plan_hash VARCHAR(128),
                  result_json CLOB,
                  error CLOB,
                  started_at TIMESTAMP,
                  finished_at TIMESTAMP,
                  updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE synthetic_job_partitions (
                  id VARCHAR(120) PRIMARY KEY,
                  job_id VARCHAR(80),
                  partition_number INTEGER,
                  dependency_wave INTEGER,
                  table_name VARCHAR(240),
                  rows_completed BIGINT,
                  planned_rows BIGINT,
                  status VARCHAR(30),
                  error CLOB,
                  started_at TIMESTAMP,
                  finished_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE mf_jobs (
                  id BIGINT PRIMARY KEY,
                  name VARCHAR(160),
                  status VARCHAR(30),
                  records_processed BIGINT,
                  message CLOB,
                  files_total INTEGER,
                  files_done INTEGER,
                  source_connection_id BIGINT,
                  target_connection_id BIGINT,
                  dataset_id BIGINT,
                  policy_id BIGINT,
                  execution_plan_id BIGINT,
                  run_group_id VARCHAR(120),
                  manifest_json CLOB,
                  created_at TIMESTAMP,
                  started_at TIMESTAMP,
                  finished_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE mf_job_files (
                  id BIGINT PRIMARY KEY,
                  job_id BIGINT,
                  source_name VARCHAR(400),
                  target_name VARCHAR(400),
                  status VARCHAR(30),
                  record_count BIGINT,
                  message CLOB,
                  ordinal INTEGER)
                """);
    }
}
