package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.BusinessEntityDefinitionEntity;
import io.forgetdm.businessentity.BusinessEntityEnterpriseService;
import io.forgetdm.businessentity.BusinessEntityFilterValidator;
import io.forgetdm.businessentity.BusinessEntityService;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.common.ApiException;
import io.forgetdm.dataset.DataSetService;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RequirementFulfillmentServiceTest {
    private JdbcTemplate jdbc;
    private RequirementAnalysisService requirements;
    private EntityArchitectureService architectures;
    private BusinessEntityEnterpriseService enterprise;
    private BusinessEntityFilterValidator filters;
    private DataSourceService dataSources;
    private RequirementFulfillmentService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        requirements = mock(RequirementAnalysisService.class);
        architectures = mock(EntityArchitectureService.class);
        enterprise = mock(BusinessEntityEnterpriseService.class);
        filters = mock(BusinessEntityFilterValidator.class);
        dataSources = mock(DataSourceService.class);
        service = new RequirementFulfillmentService(jdbc, new ObjectMapper().findAndRegisterModules(),
                requirements, architectures, mock(BusinessEntityService.class), enterprise,
                filters, dataSources,
                mock(DataSetService.class), mock(AuditService.class));
    }

    @Test
    void artifactMetadataAlwaysUsesTheRequirementScopedDownloadRoute() {
        Map<String, Object> row = fulfillmentRow("COMPLETED");
        when(jdbc.queryForList(anyString(), eq(44L), eq(7L))).thenReturn(List.of(row));
        when(enterprise.requirementExecutionStatus(901L, "contract-fingerprint"))
                .thenReturn(Map.of("status", "COMPLETED"));
        when(enterprise.requirementExecutionArtifacts(901L, "contract-fingerprint"))
                .thenReturn(Map.of("items", List.of(Map.of(
                        "artifactId", 123L,
                        "downloadUrl", "/api/business-entities/execution-plans/901/artifacts/123/download",
                        "filename", "approved.xlsx"))));

        Map<String, Object> result = asRequester(Set.of("assistant.use", "query.run"),
                () -> service.artifacts(7L, 44L));
        Map<?, ?> artifact = (Map<?, ?>) ((List<?>) result.get("items")).get(0);

        assertEquals("/api/agent/requirements/7/fulfillments/44/artifacts/123/download",
                artifact.get("downloadUrl"));
        assertFalse(String.valueOf(artifact.get("downloadUrl")).contains("/api/business-entities/"));
    }

    @Test
    void malformedArtifactMetadataFailsClosedInsteadOfLeakingAGenericUrl() {
        Map<String, Object> row = fulfillmentRow("COMPLETED");
        when(jdbc.queryForList(anyString(), eq(44L), eq(7L))).thenReturn(List.of(row));
        when(enterprise.requirementExecutionStatus(anyLong(), anyString()))
                .thenReturn(Map.of("status", "COMPLETED"));
        when(enterprise.requirementExecutionArtifacts(anyLong(), anyString()))
                .thenReturn(Map.of("items", List.of(Map.of("id", 123L, "downloadUrl", "/generic"))));

        ApiException failure = assertThrows(ApiException.class,
                () -> asRequester(Set.of("assistant.use", "query.run"),
                        () -> service.artifacts(7L, 44L)));
        assertTrue(failure.getMessage().contains("malformed artifact metadata"));
    }

    @Test
    void launchAtomicallyClaimsReadyFulfillmentBeforeCallingTheExecutionEngine() {
        RequirementContracts.Detail detail = mock(RequirementContracts.Detail.class);
        RequirementContracts.RevisionDetail revision = mock(RequirementContracts.RevisionDetail.class);
        when(detail.status()).thenReturn("APPROVED");
        when(detail.activeRevision()).thenReturn(revision);
        when(detail.approvedBy()).thenReturn("checker");
        when(revision.status()).thenReturn("APPROVED");
        when(revision.revisionNo()).thenReturn(3);
        when(revision.fingerprint()).thenReturn("r".repeat(64));
        when(requirements.get(7L)).thenReturn(detail);

        EntityArchitectureService.WorkspaceRequest workspace = workspace();
        EntityArchitectureService.VersionResponse version = new EntityArchitectureService.VersionResponse(
                12L, 2, "PUBLISHED", "MASK", "published", "owner", Instant.EPOCH, workspace);
        String serialized = ReflectionTestUtils.invokeMethod(service, "write", version);
        String fingerprint = ReflectionTestUtils.invokeMethod(service, "sha256", serialized);
        EntityArchitectureService.WorkspaceResponse current = new EntityArchitectureService.WorkspaceResponse(
                12L, "PUBLISHED", 2, 2, 50L, "Customer data", null, null,
                workspace.root(), workspace.applications(), workspace.relationships(), workspace.fieldRules(),
                workspace.tablePlans(), workspace.layout(), workspace.expandedTableIds(), workspace.planMode(),
                Instant.EPOCH, Instant.EPOCH, Instant.EPOCH);
        when(architectures.getWorkspace(12L)).thenReturn(current);
        when(architectures.getVersion(12L, 2)).thenReturn(version);

        Map<String, Object> row = fulfillmentRow("READY");
        row.put("architecture_fingerprint", fingerprint);
        when(jdbc.queryForList(anyString(), eq(44L), eq(7L))).thenReturn(List.of(row));
        when(jdbc.update(contains("status='SUBMITTED'"), any(), any(), eq(44L), eq(7L)))
                .thenReturn(0);

        ApiException failure = assertThrows(ApiException.class,
                () -> asRequester(Set.of("assistant.use", "provision.run"),
                        () -> service.launch(7L, 44L)));
        assertTrue(failure.getMessage().contains("already launched"));
        verify(enterprise, never()).launchApprovedRequirementPlan(anyLong(), anyString());
    }

    @Test
    void compilerRejectsUnsafeFilenameAndPreservesNegativeOperatorSemantics() {
        RequirementContracts.Delivery unsafe = new RequirementContracts.Delivery(
                "XLSX", "MANAGED", "report.xlsx\r\nX-Injected: yes", null,
                null, true, List.of());
        ApiException filenameFailure = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "outputContract", "XLSX", null, unsafe, 7));
        assertTrue(filenameFailure.getMessage().contains("control characters"));

        assertEquals("LTE", ReflectionTestUtils.invokeMethod(service, "normalizeOperator", "GT", true));
        ApiException betweenFailure = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "normalizeOperator", "BETWEEN", true));
        assertTrue(betweenFailure.getMessage().contains("Negative BETWEEN"));
    }

    @Test
    void fulfillmentOutputContractFreezesApprovedRetentionAndRejectsPolicyBypass() {
        RequirementContracts.Delivery delivery = new RequirementContracts.Delivery(
                "XLSX", "MANAGED", "approved.xlsx", null, null, true, List.of());

        Map<String, Object> contract = ReflectionTestUtils.invokeMethod(
                service, "outputContract", "XLSX", null, delivery, 7);
        assertEquals(7, contract.get("retentionDays"));

        ApiException missing = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        service, "outputContract", "XLSX", null, delivery, null));
        assertTrue(missing.getMessage().contains("between 1 and 45"));
        ApiException tooLong = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        service, "outputContract", "XLSX", null, delivery, 46));
        assertTrue(tooLong.getMessage().contains("between 1 and 45"));
    }

    @Test
    void unsupportedKeyShapesAndNonRootPredicatesAreHumanReviewBlockers() {
        when(filters.inspectTable(any(), eq("public"), eq("customers")))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("tenant_id", "customer_id"), Map.of(),
                        List.of("tenant_id", "customer_id")));
        ApiException composite = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        service, "requireSupportedKeyAndFilterTopology", workspace()));
        assertTrue(composite.getMessage().contains("composite primary key"));
        assertTrue(composite.getMessage().contains("tuple-key traversal"));

        EntityArchitectureService.WorkspaceRequest filteredChild = new EntityArchitectureService.WorkspaceRequest(
                "Customer data", null, null,
                new EntityArchitectureService.RootAnchor("core", "customers", "customer_id"),
                List.of(new EntityArchitectureService.ApplicationSlice(
                        "core", "Core", 101L, "source", "public", List.of("customers", "orders"))),
                List.of(), List.of(),
                List.of(new EntityArchitectureService.TablePlan(
                        "core", "orders", "STATUS = 'OPEN'", List.of(), true, true,
                        "INHERIT", null)),
                null, List.of(), "MASK", "published");
        ApiException filtered = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        service, "requireSupportedKeyAndFilterTopology", filteredChild));
        assertTrue(filtered.getMessage().contains("non-root filter"));

        when(filters.inspectTable(any(), eq("public"), eq("customers")))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("customer_id"), Map.of("customer_id", java.sql.Types.BIGINT),
                        List.of("customer_id")));
        when(filters.inspectTable(any(), eq("public"), eq("orders")))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("order_id", "status"),
                        Map.of("order_id", java.sql.Types.BIGINT, "status", java.sql.Types.VARCHAR),
                        List.of("order_id")));
        EntityArchitectureService.WorkspaceRequest childCriteriaWorkspace = new EntityArchitectureService.WorkspaceRequest(
                "Customer data", null, null,
                new EntityArchitectureService.RootAnchor("core", "customers", "customer_id"),
                filteredChild.applications(), List.of(), List.of(), List.of(),
                null, List.of(), "MASK", "published");
        RequirementContracts.CriteriaOverlay overlay = new RequirementContracts.CriteriaOverlay(
                List.of(new RequirementContracts.Criterion(
                        "core.orders.status", "EQ", "OPEN", List.of(), false)), true);
        ApiException nonRoot = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "compileCriteria",
                        childCriteriaWorkspace, mock(BusinessEntityService.BusinessEntityDetail.class), overlay, 10L));
        assertTrue(nonRoot.getMessage().contains("only the Entity Architecture root table"));
    }

    @Test
    void extractionCannotBypassPublisherPiiProtectionOrUseGeneration() {
        EntityArchitectureService.WorkspaceRequest unsafeWorkspace =
                workspaceWithRules(List.of(fieldRule("PASSTHROUGH", "APPROVED")));
        BusinessEntityDefinitionEntity definition = new BusinessEntityDefinitionEntity();
        definition.setId(12L);
        BusinessEntityService.BusinessEntityDetail detail = new BusinessEntityService.BusinessEntityDetail(
                definition, List.of(), null, Map.of());

        ApiException privacy = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        service, "rejectUnsafeApprovedPii", unsafeWorkspace, detail));
        assertTrue(privacy.getMessage().contains("publisher-locked MASK, LOOKUP, or SUPPRESS"));

        EntityArchitectureService.VersionResponse generated = new EntityArchitectureService.VersionResponse(
                12L, 2, "PUBLISHED", "MIXED", "published", "owner", Instant.EPOCH,
                workspaceWithRules(List.of(fieldRule("GENERATE", null))));
        ApiException generation = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "rejectGeneratedFields", generated));
        assertTrue(generation.getMessage().contains("cannot execute published GENERATE fields"));
    }

    @Test
    void generationUsesOnlyCompletePublishedScalarRulesAndNeverReadsSourceRows() {
        when(filters.inspectTable(any(), eq("public"), eq("customers")))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("email"), Map.of("email", java.sql.Types.VARCHAR), List.of()));
        EntityArchitectureService.WorkspaceRequest generated = workspaceWithRules(
                List.of(fieldRule("GENERATE", "APPROVED")));
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(service,
                "requirePublishedGeneration", generated, new RequirementContracts.CriteriaOverlay(List.of(), true)));
        verify(filters).inspectTable(any(), eq("public"), eq("customers"));
        verifyNoInteractions(enterprise);

        ApiException passthrough = assertThrows(ApiException.class, () -> ReflectionTestUtils.invokeMethod(service,
                "requirePublishedGeneration", workspaceWithRules(List.of(fieldRule("PASSTHROUGH", null))), null));
        assertTrue(passthrough.getMessage().contains("Missing or incompatible: core.customers.email"));

        when(filters.inspectTable(any(), eq("public"), eq("customers")))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("email", "customer_id"), Map.of(), List.of("customer_id")));
        ApiException missing = assertThrows(ApiException.class, () -> ReflectionTestUtils.invokeMethod(service,
                "requirePublishedGeneration", generated, null));
        assertTrue(missing.getMessage().contains("core.customers.customer_id"));
    }

    @Test
    void generationCannotSilentlyDropACaseFilterOrUseSourceDependentRules() {
        RequirementContracts.CriteriaOverlay criteria = new RequirementContracts.CriteriaOverlay(
                List.of(new RequirementContracts.Criterion("customers.status", "EQ", "FAILED", List.of(), false)), true);
        ApiException failure = assertThrows(ApiException.class, () -> ReflectionTestUtils.invokeMethod(service,
                "requirePublishedGeneration", workspace(), criteria));
        assertTrue(failure.getMessage().contains("Generation criteria need steward review"));
        verifyNoInteractions(filters, dataSources, enterprise);

        EntityArchitectureService.FieldRule copy = new EntityArchitectureService.FieldRule(
                "rule-1", "core", "customers", "email", null, "VARCHAR", null, null, null,
                "GENERATE", null, null, null, "COPY", "email", null, 1.0, "TEST", null, null, null);
        when(filters.inspectTable(any(), eq("public"), eq("customers")))
                .thenReturn(new BusinessEntityFilterValidator.TableMetadata(Set.of("email"), Map.of(), List.of()));
        ApiException sourceDependent = assertThrows(ApiException.class, () -> ReflectionTestUtils.invokeMethod(service,
                "requirePublishedGeneration", workspaceWithRules(List.of(copy)), null));
        assertTrue(sourceDependent.getMessage().contains("source-independent generator"));
    }

    @Test
    void generationLaunchRequiresSyntheticPermissionBeforeClaimingTheRun() {
        RequirementContracts.Detail detail = mock(RequirementContracts.Detail.class);
        RequirementContracts.RevisionDetail revision = mock(RequirementContracts.RevisionDetail.class);
        when(detail.status()).thenReturn("APPROVED");
        when(detail.activeRevision()).thenReturn(revision);
        when(detail.approvedBy()).thenReturn("checker");
        when(revision.status()).thenReturn("APPROVED");
        when(requirements.get(7L)).thenReturn(detail);
        Map<String, Object> row = fulfillmentRow("READY");
        row.put("operation_type", "SYNTHETIC");
        when(jdbc.queryForList(anyString(), eq(44L), eq(7L))).thenReturn(List.of(row));

        ApiException failure = assertThrows(ApiException.class, () -> asRequester(
                Set.of("assistant.use", "provision.run"), () -> service.launch(7L, 44L)));
        assertTrue(failure.getMessage().contains("synthetic.run"));
        verify(enterprise, never()).launchApprovedRequirementPlan(anyLong(), anyString());
        verify(jdbc, never()).update(contains("status='SUBMITTED'"), any(), any(), any(), any());
    }

    @Test
    void fulfillmentInsertUsesTheIdWhenPostgresReturnsMultipleGeneratedColumns() {
        when(jdbc.update(any(PreparedStatementCreator.class), any(KeyHolder.class)))
                .thenAnswer(invocation -> {
                    KeyHolder keys = invocation.getArgument(1);
                    keys.getKeyList().add(Map.of(
                            "id", 77L,
                            "created_at", Timestamp.from(Instant.EPOCH)));
                    return 1;
                });

        Long id = ReflectionTestUtils.invokeMethod(service, "insert",
                new Object[]{"INSERT INTO probe(value) VALUES (?)", new Object[]{"value"}});

        assertEquals(77L, id);
    }

    private Map<String, Object> fulfillmentRow(String status) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 44L);
        row.put("request_id", 7L);
        row.put("status", status);
        row.put("execution_plan_id", 901L);
        row.put("entity_id", 12L);
        row.put("entity_name", "Customer data");
        row.put("architecture_version", 2);
        row.put("architecture_fingerprint", "a".repeat(64));
        row.put("revision_no", 3);
        row.put("revision_fingerprint", "r".repeat(64));
        row.put("data_requirement_id", "DR-1");
        row.put("operation_type", "SUBSET_MASK");
        row.put("root_record_count", 25L);
        row.put("criteria_overlay_json", "{\"criteria\":[],\"baseCriteriaPreserved\":true}");
        row.put("compiled_filter", null);
        row.put("output_format", "XLSX");
        row.put("output_contract_json", "{\"targetType\":\"XLSX\"}");
        row.put("contract_fingerprint", "contract-fingerprint");
        row.put("attempt_no", 1);
        row.put("parent_fulfillment_id", null);
        row.put("created_by_user_id", 5L);
        row.put("created_by", "requester");
        row.put("created_at", Timestamp.from(Instant.EPOCH));
        row.put("launched_at", null);
        row.put("completed_at", null);
        row.put("error_message", null);
        return row;
    }

    private EntityArchitectureService.WorkspaceRequest workspace() {
        return new EntityArchitectureService.WorkspaceRequest(
                "Customer data", null, null,
                new EntityArchitectureService.RootAnchor("core", "customers", "customer_id"),
                List.of(new EntityArchitectureService.ApplicationSlice(
                        "core", "Core", 101L, "source", "public", List.of("customers"))),
                List.of(), List.of(), List.of(), null, List.of(), "MASK", "published");
    }

    private EntityArchitectureService.WorkspaceRequest workspaceWithRules(
            List<EntityArchitectureService.FieldRule> rules) {
        EntityArchitectureService.WorkspaceRequest base = workspace();
        return new EntityArchitectureService.WorkspaceRequest(
                base.name(), base.description(), base.domain(), base.root(), base.applications(),
                base.relationships(), rules, base.tablePlans(), base.layout(), base.expandedTableIds(),
                base.planMode(), base.changeReason());
    }

    private EntityArchitectureService.FieldRule fieldRule(String action, String piiStatus) {
        return new EntityArchitectureService.FieldRule(
                "rule-1", "core", "customers", "email", null, "VARCHAR", 91L,
                "EMAIL", piiStatus, action, null, null, null,
                "EMAIL", null, null, 1.0, "TEST", null, null, Instant.EPOCH.toString());
    }

    private <T> T asRequester(Set<String> permissions, java.util.function.Supplier<T> work) {
        return AccessContext.callAs(new AccessPrincipal(5L, "requester", "Requester",
                Set.of("TESTER"), permissions), null, work);
    }
}
