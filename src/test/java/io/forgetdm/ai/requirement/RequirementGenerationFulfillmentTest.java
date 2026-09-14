package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.BusinessEntityDefinitionEntity;
import io.forgetdm.businessentity.BusinessEntityEnterpriseService;
import io.forgetdm.businessentity.BusinessEntityFilterValidator;
import io.forgetdm.businessentity.BusinessEntityMemberEntity;
import io.forgetdm.businessentity.BusinessEntityService;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.common.ApiException;
import io.forgetdm.dataset.DataSetService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.provision.ProvisioningService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises the public bridge and real migrated persistence; the execution engine is an explicit boundary mock. */
class RequirementGenerationFulfillmentTest {
    private static final long REQUIREMENT_ID = 7L;
    private static final long ENTITY_ID = 12L;
    private static final long PLAN_ID = 901L;
    private static final String REVISION_FINGERPRINT = "a".repeat(64);
    private static final Instant APPROVED_AT = Instant.parse("2026-09-09T12:00:00Z");
    private static final Set<String> GENERATION_PERMISSIONS =
            Set.of("assistant.use", "provision.run", "synthetic.run");

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final RequirementAnalysisService requirements = mock(RequirementAnalysisService.class);
    private final EntityArchitectureService architectures = mock(EntityArchitectureService.class);
    private final BusinessEntityService entities = mock(BusinessEntityService.class);
    private final BusinessEntityEnterpriseService enterprise = mock(BusinessEntityEnterpriseService.class);
    private final BusinessEntityFilterValidator filters = mock(BusinessEntityFilterValidator.class);
    private final DataSourceService dataSources = mock(DataSourceService.class);
    private final DataSetService datasets = mock(DataSetService.class);
    private final AtomicReference<String> engineStatus = new AtomicReference<>("READY");
    private JdbcTemplate jdbc;
    private RequirementFulfillmentService service;
    private DataSourceEntity source;
    private String architectureFingerprint;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource database = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_generation_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(database);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.execute("create table business_entities(id bigint primary key)");
        jdbc.execute("create table be_entity_execution_plans(id bigint primary key)");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V99__agent_requirement_studio.sql"),
                new ClassPathResource("db/migration/V101__requirement_hosted_ai_evidence.sql"),
                new ClassPathResource("db/migration/V102__requirement_fulfillments.sql"),
                new ClassPathResource("db/migration/V103__requirement_generation_fulfillments.sql"))
                .execute(database);
        jdbc.update("insert into forge_users(id) values (5),(6)");
        jdbc.update("insert into business_entities(id) values (?)", ENTITY_ID);
        jdbc.update("""
                insert into forge_ai_requirement_requests(
                    id,title,source_type,source_verification_status,status,active_revision_no,
                    owner_user_id,visibility,created_by,approved_by,approved_by_user_id,approved_at)
                values (?,'Generate customer test emails','MANUAL','MANUAL_ATTESTED','APPROVED',3,
                        5,'PRIVATE','requester','checker',6,?)
                """, REQUIREMENT_ID, Timestamp.from(APPROVED_AT));
        jdbc.update("""
                insert into forge_ai_requirement_revisions(
                    id,request_id,revision_no,revision_status,source_hash,source_content,
                    plan_fingerprint,material_reason,created_by,created_by_user_id)
                values (11,?,3,'APPROVED',?,'Generate 25 customer emails per table as XLSX',?,
                        'Reviewed generation contract','requester',5)
                """, REQUIREMENT_ID, REVISION_FINGERPRINT, REVISION_FINGERPRINT);

        EntityArchitectureService.WorkspaceRequest workspace = new EntityArchitectureService.WorkspaceRequest(
                "Customer generation", null, "Banking",
                new EntityArchitectureService.RootAnchor("core", "customers", "email"),
                List.of(new EntityArchitectureService.ApplicationSlice(
                        "core", "Core banking", 101L, "Source metadata", "public", List.of("customers"))),
                List.of(), List.of(new EntityArchitectureService.FieldRule(
                        "email-rule", "core", "customers", "email", null, "VARCHAR", null,
                        "EMAIL", "APPROVED", "GENERATE", null, null, null,
                        "EMAIL", null, null, 1.0, "PUBLISHER", null, null, APPROVED_AT.toString())),
                List.of(), null, List.of(), "SYNTHETIC", "Published generation design");
        EntityArchitectureService.VersionResponse version = new EntityArchitectureService.VersionResponse(
                ENTITY_ID, 2, "PUBLISHED", "SYNTHETIC", "Published generation design", "publisher",
                APPROVED_AT, workspace);
        architectureFingerprint = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(version)));
        when(architectures.getVersion(ENTITY_ID, 2)).thenReturn(version);
        when(architectures.getWorkspace(ENTITY_ID)).thenReturn(new EntityArchitectureService.WorkspaceResponse(
                ENTITY_ID, "PUBLISHED", 2, 2, 501L, workspace.name(), null, workspace.domain(),
                workspace.root(), workspace.applications(), workspace.relationships(), workspace.fieldRules(),
                workspace.tablePlans(), workspace.layout(), workspace.expandedTableIds(), workspace.planMode(),
                APPROVED_AT, APPROVED_AT, APPROVED_AT));

        BusinessEntityDefinitionEntity definition = new BusinessEntityDefinitionEntity();
        definition.setId(ENTITY_ID);
        definition.setPrimaryDatasetId(501L);
        BusinessEntityMemberEntity member = new BusinessEntityMemberEntity();
        member.setEntityId(ENTITY_ID);
        member.setApplicationId("core");
        member.setSystemName("Core banking");
        member.setDataSourceId(101L);
        member.setDatasetId(501L);
        member.setSchemaName("public");
        member.setTableName("customers");
        when(entities.getDetail(ENTITY_ID)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                definition, List.of(member), "Customer generation blueprint", Map.of(101L, "Source metadata")));
        source = new DataSourceEntity();
        source.setId(101L);
        when(dataSources.get(101L)).thenReturn(source);
        when(filters.inspectTable(source, "public", "customers"))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("email"), Map.of("email", java.sql.Types.VARCHAR), List.of()));

        RequirementContracts.RevisionDetail revision = mock(RequirementContracts.RevisionDetail.class);
        when(revision.id()).thenReturn(11L);
        when(revision.revisionNo()).thenReturn(3);
        when(revision.status()).thenReturn("APPROVED");
        when(revision.fingerprint()).thenReturn(REVISION_FINGERPRINT);
        when(revision.dataRequirements()).thenReturn(List.of(new RequirementContracts.DataRequirement(
                "DR-GENERATE", "TC-CUSTOMERS", "GENERATE", List.of("Customer generation"), 25L, null,
                null, new RequirementContracts.CriteriaOverlay(List.of(), true), "INHERIT",
                new RequirementContracts.Delivery("XLSX", "Managed ForgeTDM artifact", "customer_emails.xlsx", null,
                        null, true, List.of()), List.of("ROW_COUNT"), List.of())));
        when(revision.entityMatches()).thenReturn(List.of(new RequirementContracts.EntityMatch(
                "DR-GENERATE", ENTITY_ID, workspace.name(), 2, architectureFingerprint,
                1.0, List.of("Approved publisher generation rules"), "MATCHED")));
        when(revision.manifest()).thenReturn(new RequirementContracts.Manifest(
                "25 generated customer emails per table", List.of(), null, null, null,
                new RequirementContracts.RecordCounts(25L, 25L, "PER_TABLE"), null,
                new RequirementContracts.Retention(7, "7 days after delivery"),
                new RequirementContracts.Approvals(true, "APPROVED", "Independent checker"), List.of(), List.of()));
        RequirementContracts.Detail detail = mock(RequirementContracts.Detail.class);
        when(detail.title()).thenReturn("Generate customer test emails");
        when(detail.status()).thenReturn("APPROVED");
        when(detail.activeRevision()).thenReturn(revision);
        when(detail.approvedBy()).thenReturn("checker");
        when(detail.approvedAt()).thenReturn(APPROVED_AT);
        when(requirements.get(REQUIREMENT_ID)).thenReturn(detail);

        when(enterprise.createExecutionPlan(eq(ENTITY_ID), any())).thenAnswer(invocation -> {
            jdbc.update("insert into be_entity_execution_plans(id) values (?)", PLAN_ID);
            return Map.of("id", PLAN_ID);
        });
        when(enterprise.requirementExecutionStatus(eq(PLAN_ID), anyString()))
                .thenAnswer(invocation -> Map.of("status", engineStatus.get()));
        service = new RequirementFulfillmentService(jdbc, json, requirements, architectures, entities,
                enterprise, filters, dataSources, datasets, mock(AuditService.class));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void approvedGenerationCreatesAndClaimsASyntheticPlanWithFrozenCountAndRetention() throws Exception {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        assertTrue(ready.id() > 0, "The public service must read a real generated JDBC id");
        assertEquals("READY", ready.status());
        assertEquals("SYNTHETIC", ready.operationType());
        assertEquals(25L, ready.rootRecordCount());
        assertEquals(7, ready.outputContract().path("retentionDays").asInt());
        assertEquals("customer_emails.xlsx", ready.outputContract().path("fileName").asText());
        assertNull(ready.compiledFilter());

        ArgumentCaptor<BusinessEntityEnterpriseService.ExecutionPlanRequest> planCaptor =
                ArgumentCaptor.forClass(BusinessEntityEnterpriseService.ExecutionPlanRequest.class);
        verify(enterprise).createExecutionPlan(eq(ENTITY_ID), planCaptor.capture());
        BusinessEntityEnterpriseService.ExecutionPlanRequest plan = planCaptor.getValue();
        assertEquals("SYNTHETIC", plan.operationType());
        assertEquals(25, plan.maxRows());
        assertEquals("FRESH", plan.generationDatasetMode());
        assertNull(plan.lookalikeProfileId());
        assertEquals("SELF_SERVICE_ARTIFACT", plan.targetEnvironment());
        assertEquals(1, plan.applicationTargets().size());
        BusinessEntityEnterpriseService.ApplicationTargetRequest route = plan.applicationTargets().get(0);
        assertEquals(501L, route.datasetId());
        assertEquals("XLSX", route.targetType());
        assertNull(route.targetDataSourceId(), "Managed output must not become a source-database load");
        assertEquals(7, ((Map<?, ?>) route.outputConfiguration()).get("retentionDays"));

        ArgumentCaptor<Map> contractCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<ProvisioningService.ApprovalEvidence> approvalCaptor =
                ArgumentCaptor.forClass(ProvisioningService.ApprovalEvidence.class);
        verify(enterprise).attachApprovedRequirementContract(eq(PLAN_ID), contractCaptor.capture(), approvalCaptor.capture());
        Map<?, ?> frozen = contractCaptor.getValue();
        assertEquals("GENERATE", frozen.get("dataMode"));
        assertEquals("SYNTHETIC", frozen.get("operationType"));
        assertEquals("PER_TABLE", frozen.get("countScope"));
        assertEquals(25L, frozen.get("generationRowsPerTable"));
        assertEquals(false, frozen.get("requireExactRootRows"));
        assertEquals(false, frozen.get("requireCompleteTraversal"));
        assertEquals(REVISION_FINGERPRINT, frozen.get("revisionFingerprint"));
        assertEquals(architectureFingerprint, frozen.get("architectureFingerprint"));
        assertEquals("checker", frozen.get("approvedBy"));
        assertEquals(APPROVED_AT, frozen.get("approvedAt"));
        assertEquals(ready.contractFingerprint(), frozen.get("contractFingerprint"));
        assertEquals(64, ready.contractFingerprint().length());
        assertEquals("REQUIREMENT_STUDIO", approvalCaptor.getValue().source());
        assertEquals("7:3", approvalCaptor.getValue().reference());
        assertEquals("checker", approvalCaptor.getValue().approvedBy());
        assertTrue(approvalCaptor.getValue().basis().contains(REVISION_FINGERPRINT));

        Map<String, Object> persisted = jdbc.queryForMap(
                "select * from forge_ai_requirement_fulfillments where id=?", ready.id());
        assertEquals("SYNTHETIC", persisted.get("operation_type"));
        assertEquals(25L, ((Number) persisted.get("root_record_count")).longValue());
        assertEquals(7, json.readTree(String.valueOf(persisted.get("output_contract_json"))).path("retentionDays").asInt());
        assertEquals(ready.contractFingerprint(), persisted.get("contract_fingerprint"));
        verify(enterprise, never()).launchApprovedRequirementPlan(anyLong(), anyString());

        when(enterprise.launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint())).thenAnswer(invocation -> {
            Map<String, Object> claimed = jdbc.queryForMap(
                    "select status,launched_at from forge_ai_requirement_fulfillments where id=?", ready.id());
            assertEquals("SUBMITTED", claimed.get("status"), "The durable claim must precede execution");
            assertNotNull(claimed.get("launched_at"));
            engineStatus.set("RUNNING");
            return Map.of("status", "RUNNING", "planId", PLAN_ID);
        });
        RequirementContracts.Fulfillment running = asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id()));
        assertEquals("RUNNING", running.status());
        assertNotNull(running.launchedAt());
        ApiException duplicate = assertThrows(ApiException.class, () -> asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id())));
        assertTrue(duplicate.getMessage().contains("Only a READY"));
        verify(enterprise, times(1)).launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint());

        engineStatus.set("COMPLETED");
        RequirementContracts.Fulfillment completed = asRequester(GENERATION_PERMISSIONS,
                () -> service.get(REQUIREMENT_ID, ready.id()));
        assertEquals("COMPLETED", completed.status());
        assertNotNull(completed.completedAt());
        verify(dataSources).get(101L);
        verify(filters).inspectTable(source, "public", "customers");
        verifyNoMoreInteractions(dataSources, filters);
        verifyNoInteractions(datasets);
    }

    @Test
    void generationWithoutSyntheticPermissionCannotCreateAPlanOrPersistAFulfillment() {
        ApiException denied = assertThrows(ApiException.class, () -> asRequester(
                Set.of("assistant.use", "provision.run"), () -> service.create(REQUIREMENT_ID, request())));
        assertTrue(denied.getMessage().contains("synthetic.run"));
        assertEquals(0L, jdbc.queryForObject("select count(*) from forge_ai_requirement_fulfillments", Long.class));
        assertEquals(0L, jdbc.queryForObject("select count(*) from be_entity_execution_plans", Long.class));
        verifyNoInteractions(architectures, entities, enterprise, dataSources, filters, datasets);
    }

    @Test
    void lostLaunchAcknowledgementRetainsTheSamePlanUntilItsOutcomeIsConfirmed() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        when(enterprise.launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint()))
                .thenThrow(new IllegalStateException("transport failure containing private provider details"));
        when(enterprise.requirementExecutionStatus(PLAN_ID, ready.contractFingerprint()))
                .thenThrow(new IllegalStateException("engine temporarily unreachable"));

        RequirementContracts.Fulfillment pending = asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id()));
        assertEquals("SUBMITTED", pending.status());
        assertNotNull(pending.launchedAt());
        assertNull(pending.completedAt());
        assertTrue(pending.error().startsWith("Launch confirmation pending."));
        assertFalse(pending.error().contains("private provider details"));
        assertEquals("PENDING_CONFIRMATION", pending.execution().path("launchAcknowledgement").asText());
        assertEquals("SUBMITTED", jdbc.queryForObject(
                "select status from forge_ai_requirement_fulfillments where id=?", String.class, ready.id()));

        RequirementContracts.Fulfillment reused = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        assertEquals(ready.id(), reused.id());
        assertEquals(ready.planId(), reused.planId());
        verify(enterprise, times(1)).createExecutionPlan(eq(ENTITY_ID), any());
        assertThrows(ApiException.class, () -> asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id())));
        verify(enterprise, times(1)).launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint());

        doReturn(Map.of("status", "NOT_STARTED")).when(enterprise)
                .requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());
        RequirementContracts.Fulfillment stillPending = asRequester(GENERATION_PERMISSIONS,
                () -> service.get(REQUIREMENT_ID, ready.id()));
        assertEquals("SUBMITTED", stillPending.status(), "Absent child evidence does not prove that no child started");
        assertEquals(pending.error(), stillPending.error());

        doReturn(Map.of("status", "RUNNING")).when(enterprise)
                .requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());
        RequirementContracts.Fulfillment running = asRequester(GENERATION_PERMISSIONS,
                () -> service.get(REQUIREMENT_ID, ready.id()));
        assertEquals("RUNNING", running.status());
        assertNull(running.error());
        assertFalse(running.execution().has("launchAcknowledgement"));

        doReturn(Map.of("status", "COMPLETED")).when(enterprise)
                .requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());
        RequirementContracts.Fulfillment completed = asRequester(GENERATION_PERMISSIONS,
                () -> service.get(REQUIREMENT_ID, ready.id()));
        assertEquals("COMPLETED", completed.status());
        assertNotNull(completed.completedAt());
    }

    @Test
    void partialFailureWithARunningChildCannotCreateAnotherAttempt() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        // Reproduce an earlier version recording a failed acknowledgement as terminal failure.
        jdbc.update("update forge_ai_requirement_fulfillments set status='FAILED',error_message='lost acknowledgement' where id=?", ready.id());
        doReturn(Map.of("status", "PARTIAL_FAILED", "applications", List.of(
                Map.of("status", "FAILED", "applicationSlice", "core"),
                Map.of("status", "RUNNING", "applicationSlice", "cards"))))
                .when(enterprise).requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());

        RequirementContracts.Fulfillment existing = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        assertEquals(ready.id(), existing.id());
        assertEquals("RUNNING", existing.status());
        assertNull(existing.error(), "A stale acknowledgement error must not label an active child as failed");
        verify(enterprise, times(1)).createExecutionPlan(eq(ENTITY_ID), any());
        assertEquals(1L, jdbc.queryForObject("select count(*) from forge_ai_requirement_fulfillments", Long.class));

        doReturn(Map.of("status", "PARTIAL_FAILED", "applications", List.of(
                Map.of("status", "FAILED"), Map.of("status", "QUEUED"))))
                .when(enterprise).requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());
        RequirementContracts.Fulfillment queued = asRequester(GENERATION_PERMISSIONS,
                () -> service.get(REQUIREMENT_ID, ready.id()));
        assertEquals("SUBMITTED", queued.status());
        assertNull(queued.completedAt());
    }

    @Test
    void anOldFailedAttemptWithUnavailableEvidenceIsRetainedForReconciliation() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        jdbc.update("update forge_ai_requirement_fulfillments set status='FAILED',completed_at=? where id=?",
                Timestamp.from(APPROVED_AT), ready.id());
        when(enterprise.requirementExecutionStatus(PLAN_ID, ready.contractFingerprint()))
                .thenThrow(new IllegalStateException("status unavailable"));

        RequirementContracts.Fulfillment existing = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        assertEquals(ready.id(), existing.id());
        assertEquals("SUBMITTED", existing.status());
        assertNull(existing.completedAt());
        assertTrue(existing.error().startsWith("Launch confirmation pending."));
        verify(enterprise, times(1)).createExecutionPlan(eq(ENTITY_ID), any());

        doReturn(Map.of("status", "FAILED", "applications", List.of(Map.of("status", "FAILED"))))
                .when(enterprise).requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());
        RequirementContracts.Fulfillment failed = asRequester(GENERATION_PERMISSIONS,
                () -> service.get(REQUIREMENT_ID, ready.id()));
        assertEquals("FAILED", failed.status());
        assertNotNull(failed.completedAt());
        assertFalse(failed.error().contains("pending"));
        assertFalse(failed.execution().has("launchAcknowledgement"));
    }

    @Test
    void rejectionBeforeTheClaimLeavesTheExistingPlanReadyAndDoesNotSubmitWork() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        assertThrows(ApiException.class, () -> asRequester(Set.of("assistant.use", "provision.run"),
                () -> service.launch(REQUIREMENT_ID, ready.id())));
        Map<String, Object> stored = jdbc.queryForMap(
                "select status,error_message,launched_at from forge_ai_requirement_fulfillments where id=?", ready.id());
        assertEquals("READY", stored.get("status"));
        assertNull(stored.get("error_message"));
        assertNull(stored.get("launched_at"));
        verify(enterprise, never()).launchApprovedRequirementPlan(anyLong(), anyString());
    }

    @Test
    void aConfirmedTerminalFailureAllowsANewLinkedAttempt() {
        RequirementContracts.Fulfillment first = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        jdbc.update("update forge_ai_requirement_fulfillments set status='FAILED' where id=?", first.id());
        doReturn(Map.of("status", "FAILED", "applications", List.of(Map.of("status", "FAILED"))))
                .when(enterprise).requirementExecutionStatus(PLAN_ID, first.contractFingerprint());
        when(enterprise.createExecutionPlan(eq(ENTITY_ID), any())).thenAnswer(invocation -> {
            jdbc.update("insert into be_entity_execution_plans(id) values (902)");
            return Map.of("id", 902L);
        });

        RequirementContracts.Fulfillment retry = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        assertNotEquals(first.id(), retry.id());
        assertEquals(902L, retry.planId());
        assertEquals(2, retry.attemptNo());
        assertEquals(first.id(), retry.parentFulfillmentId());
        assertEquals("READY", retry.status());
        assertEquals(first.contractFingerprint(), retry.contractFingerprint());
        verify(enterprise, times(2)).createExecutionPlan(eq(ENTITY_ID), any());
        verify(enterprise, never()).launchApprovedRequirementPlan(anyLong(), anyString());
    }

    @Test
    void launchAcknowledgementUsesChildEvidenceBeforePersistingAnAggregateFailure() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        Map<String, Object> partial = Map.of("status", "PARTIAL_FAILED", "applications", List.of(
                Map.of("status", "FAILED", "required", true),
                Map.of("status", "RUNNING", "required", true)));
        when(enterprise.launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint())).thenReturn(partial);
        when(enterprise.requirementExecutionStatus(PLAN_ID, ready.contractFingerprint())).thenAnswer(invocation -> {
            assertEquals("RUNNING", jdbc.queryForObject(
                    "select status from forge_ai_requirement_fulfillments where id=?", String.class, ready.id()),
                    "The initial acknowledgement must never persist retryable FAILED while a child is active");
            return partial;
        });

        RequirementContracts.Fulfillment running = asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id()));
        assertEquals("RUNNING", running.status());
        assertNull(running.completedAt());
    }

    @Test
    void completedWithOptionalWarningsFinishesButRetainsTheDetailedEngineStatus() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        Map<String, Object> optionalWarning = Map.of("status", "COMPLETED_WITH_WARNINGS", "applications", List.of(
                Map.of("status", "COMPLETED", "required", true),
                Map.of("status", "FAILED", "required", false)));
        when(enterprise.launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint())).thenReturn(optionalWarning);
        doReturn(optionalWarning).when(enterprise).requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());

        RequirementContracts.Fulfillment completed = asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id()));
        assertEquals("COMPLETED", completed.status());
        assertNotNull(completed.completedAt());
        assertEquals("COMPLETED_WITH_WARNINGS", completed.execution().path("status").asText());
    }

    @Test
    void aRequiredFailedChildOverridesAnInconsistentCompletedAcknowledgement() {
        RequirementContracts.Fulfillment ready = asRequester(GENERATION_PERMISSIONS,
                () -> service.create(REQUIREMENT_ID, request()));
        Map<String, Object> inconsistent = Map.of("status", "COMPLETED_WITH_WARNINGS", "applications", List.of(
                Map.of("status", "COMPLETED", "required", true),
                Map.of("status", "FAILED", "required", true)));
        when(enterprise.launchApprovedRequirementPlan(PLAN_ID, ready.contractFingerprint())).thenReturn(inconsistent);
        doReturn(inconsistent).when(enterprise).requirementExecutionStatus(PLAN_ID, ready.contractFingerprint());

        RequirementContracts.Fulfillment failed = asRequester(GENERATION_PERMISSIONS,
                () -> service.launch(REQUIREMENT_ID, ready.id()));
        assertEquals("FAILED", failed.status());
        assertNotNull(failed.completedAt());
    }

    private RequirementContracts.FulfillmentRequest request() {
        return new RequirementContracts.FulfillmentRequest(3, "DR-GENERATE", "XLSX", "customer_emails.xlsx");
    }

    private <T> T asRequester(Set<String> permissions, Supplier<T> action) {
        return AccessContext.callAs(new AccessPrincipal(5L, "requester", "Requester",
                Set.of("TESTER"), permissions), null, action);
    }
}
