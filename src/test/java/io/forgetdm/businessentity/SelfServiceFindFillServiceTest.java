package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.tasks.IndexedExtractService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.sql.DriverManager;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SelfServiceFindFillServiceTest {
    private final AccessPrincipal user = new AccessPrincipal(7L, "tester", "Tester", Set.of(),
            Set.of("datascope.read", "datascope.manage", "reservation.manage", "synthetic.run",
                    "provision.run", "assistant.use"));
    private JdbcTemplate jdbc;
    private SelfServiceFindFillService service;
    private BusinessEntityReservationService reservations;
    private BusinessEntityMemberEntity customer;
    private BusinessEntityMemberEntity account;
    private IndexedExtractService extracts;
    private BusinessEntityLifecycleService lifecycle;
    private FlowStudioService flows;
    private BusinessEntityService entities;
    private EntityArchitectureService architectures;
    private EntityParameterIndexService parameters;
    private EnvironmentService environments;
    private DataSourceService sources;
    private ConnectionFactory connections;

    @BeforeEach void setup() {
        String url = "jdbc:h2:mem:find_fill_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        var db = new DriverManagerDataSource(url, "sa", "");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO forge_users VALUES(7)");
        jdbc.update("INSERT INTO business_entities VALUES(1)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V129__self_service_find_fill.sql")).execute(db);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V130__self_service_qa_adjustments.sql")).execute(db);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V131__self_service_qa_search_index.sql")).execute(db);
        jdbc.execute("CREATE SCHEMA qa");
        jdbc.execute("CREATE TABLE qa.customers(id INT PRIMARY KEY, state VARCHAR(20))");
        jdbc.execute("CREATE TABLE qa.accounts(id INT PRIMARY KEY, customer_id INT, status VARCHAR(20))");
        jdbc.update("INSERT INTO qa.customers VALUES(1,'NY'),(2,'NY'),(3,'CA')");
        jdbc.update("INSERT INTO qa.accounts VALUES(10,1,'ACTIVE'),(11,1,'ACTIVE'),(12,2,'ACTIVE'),(13,3,'ACTIVE')");

        customer = member(10L, "core", "customers");
        account = member(11L, "cards", "accounts");
        var definition = new BusinessEntityDefinitionEntity();
        definition.setId(1L); definition.setRootTable("customers");
        entities = mock(BusinessEntityService.class);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(
                definition, List.of(customer, account), null, Map.of()));
        architectures = mock(EntityArchitectureService.class);
        var root = new EntityArchitectureService.RootAnchor("core", "customers", "id");
        var relation = new EntityArchitectureService.Relationship("link", "core", "customers", "id",
                "cards", "accounts", "customer_id", "PARENT_CHILD", "TOOL_DEFINED", "TOOL", true, true, true);
        when(architectures.getWorkspace(1L)).thenReturn(new EntityArchitectureService.WorkspaceResponse(
                1L, "PUBLISHED", 1, 1, null, "Customer", null, null, root,
                List.of(), List.of(relation), List.of(), List.of(), null, List.of(), "MASK",
                null, null, null));
        parameters = mock(EntityParameterIndexService.class);
        when(parameters.reviewedFields(1L)).thenReturn(List.of(
                new EntityParameterIndexService.Field(10L, "state", "State", true),
                new EntityParameterIndexService.Field(11L, "status", "Account status", true)));
        environments = mock(EnvironmentService.class);
        var qa = new EnvironmentService.Environment(5L, "SIT4", null, 1000, 7, null,
                true, 1, List.of(), List.of(
                new EnvironmentService.Route("core", 30L, "qa"),
                new EnvironmentService.Route("cards", 30L, "qa")));
        when(environments.authorize(eq(5L), any(), anyLong(), any())).thenReturn(qa);
        when(environments.authorize(eq(5L), any(), anyLong(), isNull())).thenReturn(qa);
        when(environments.get(5L)).thenReturn(qa);
        reservations = mock(BusinessEntityReservationService.class);
        when(reservations.available(eq(1L), eq(5L), anyMap(), anyMap())).thenReturn(true);
        var reservation = new BusinessEntityReservationEntity(); reservation.setId(45L);
        reservation.setStatus("ACTIVE");
        when(reservations.detail(45L)).thenReturn(new BusinessEntityReservationService.ReservationDetail(reservation, List.of()));
        when(reservations.reserveExact(eq(1L), any(), anyMap())).thenReturn(
                new BusinessEntityReservationService.ReservationDetail(reservation, List.of()));
        sources = mock(DataSourceService.class);
        var source = new DataSourceEntity(); source.setId(30L); source.setKind("H2");
        when(sources.get(30L)).thenReturn(source);
        connections = mock(ConnectionFactory.class);
        try { when(connections.open(source)).thenAnswer(ignored -> DriverManager.getConnection(url, "sa", "")); }
        catch (Exception error) { throw new IllegalStateException(error); }
        extracts = mock(IndexedExtractService.class);
        lifecycle = mock(BusinessEntityLifecycleService.class);
        flows = mock(FlowStudioService.class);
        service = new SelfServiceFindFillService(architectures, entities, parameters, environments,
                reservations, mock(SelfServiceArchitectureGenerationService.class), sources, connections,
                jdbc, mock(AuditService.class), new ObjectMapper().findAndRegisterModules(), extracts, lifecycle, flows);
    }

    private BusinessEntityMemberEntity member(Long id, String app, String table) {
        var row = new BusinessEntityMemberEntity();
        row.setId(id); row.setApplicationId(app); row.setSystemName(app);
        row.setDataSourceId(20L); row.setSchemaName("source"); row.setTableName(table);
        row.setKeyColumns("id"); return row;
    }

    private SelfServiceFindFillService.SearchRequest request() {
        return new SelfServiceFindFillService.SearchRequest(1L, 5L, 2, 72,
                "Customers in NY with two active accounts", new EntityParameterIndexService.Selection(
                List.of(new EntityParameterIndexService.Condition(10L, "state", "EQ", "NY"),
                        new EntityParameterIndexService.Condition(11L, "status", "EQ", "ACTIVE")),
                Map.of(11L, 2)));
    }

    @Test void nonUniqueRelationshipColumnCannotSilentlyCollapseChildRows() {
        account.setKeyColumns("customer_id");
        AccessContext.callAs(user, null, () -> {
            var error = assertThrows(ApiException.class, () -> service.search(request()));
            assertTrue(error.getMessage().contains("not unique"));
            return null;
        });
    }

    @Test void connectedCardinalityAndExactReservationExcludeUnrelatedAccount() {
        AccessContext.callAs(user, null, () -> {
            var preview = service.search(request());
            assertEquals(1, preview.availableCount());
            assertEquals(1, preview.shortfall());
            var reserved = service.reserve(preview.id());
            assertEquals("RESERVED", reserved.status());
            assertEquals(45L, reserved.reservationId());
            return null;
        });
        @SuppressWarnings("unchecked") var captured = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(reservations).reserveExact(eq(1L), any(), captured.capture());
        Map<Long, List<Map<String, Object>>> keys = captured.getValue();
        assertEquals(List.of(Map.of("id", 1)), keys.get(10L));
        assertEquals(List.of(Map.of("id", 10), Map.of("id", 11)), keys.get(11L));
    }

    @Test void refreshedQaIndexSearchesReviewedValuesAndRechecksSelectedRowsLive() {
        AccessContext.callAs(user, null, () -> {
            var index = service.refreshIndex(1L, 5L);
            assertTrue(index.current());
            assertEquals(3, index.rootCount());
            assertEquals(7, index.rowCount());
            var preview = service.search(request());
            assertEquals(1, preview.availableCount());
            assertTrue(preview.coverage().contains("snapshot"));
            assertEquals(2, preview.nearMatches().size());
            jdbc.update("UPDATE qa.accounts SET status='CLOSED' WHERE id=11");
            assertThrows(ApiException.class, () -> service.reserve(preview.id()));
            return null;
        });
        verify(reservations, never()).reserveExact(anyLong(), any(), anyMap());
    }

    @Test void refreshedIndexInvalidatesEarlierPreviews() {
        AccessContext.callAs(user, null, () -> {
            service.refreshIndex(1L, 5L);
            var preview = service.search(request());
            service.refreshIndex(1L, 5L);
            assertThrows(ApiException.class, () -> service.reserve(preview.id()));
            return null;
        });
    }

    @Test void qaSnapshotCanSearchBeyondTheDirectRootScanLimit() {
        var batch = new ArrayList<Object[]>();
        for (int id = 100; id < 5101; id++) batch.add(new Object[]{id, "CA"});
        jdbc.batchUpdate("INSERT INTO qa.customers(id,state) VALUES (?,?)", batch);
        AccessContext.callAs(user, null, () -> {
            assertThrows(ApiException.class, () -> service.search(request()));
            assertEquals(5004, service.refreshIndex(1L, 5L).rootCount());
            var preview = service.search(request());
            assertEquals(1, preview.availableCount());
            assertEquals(1, preview.matchingCount());
            return null;
        });
    }

    @Test void nearMatchAdjustmentBindsExactRootAndEnvironmentAndRequestsApprovalOnce() {
        var definition = new ObjectMapper().createObjectNode();
        definition.putObject("inputs").put("environmentId", 0).put("id", 0).put("status", "ACTIVE");
        definition.putArray("steps").addObject().put("method", "PATCH")
                .put("path", "/environments/{{input.environmentId}}/customers/{{input.id}}")
                .putObject("body").put("status", "{{input.status}}");
        when(flows.get("flow-1")).thenReturn(Map.of("entityId", 1L, "kind", "GENERATE",
                "status", "PUBLISHED", "version", 2, "publishedVersion", 2,
                "definition", definition));
        when(flows.requestRun(eq("flow-1"), any())).thenReturn(Map.of("id", "run-1",
                "status", "PENDING_APPROVAL"));
        when(flows.getRun("run-1")).thenReturn(Map.of("status", "PENDING_APPROVAL"));
        AccessContext.callAs(user, null, () -> {
            var preview = service.search(request());
            assertEquals(2, preview.nearMatches().size());
            var candidate = preview.nearMatches().stream()
                    .filter(item -> Objects.equals(item.rootKey().get("id"), 2)).findFirst().orElseThrow();
            var wrong = new ObjectMapper().createObjectNode()
                    .put("environmentId", 6).put("id", 2).put("status", "ACTIVE");
            assertThrows(ApiException.class, () -> service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-1", wrong)));
            verify(flows, never()).requestRun(anyString(), any());
            var valid = new ObjectMapper().createObjectNode()
                    .put("environmentId", 5).put("id", 2).put("status", "ACTIVE");
            var steps = definition.withArray("steps");
            var writeStep = steps.get(0).deepCopy();
            steps.removeAll();
            assertThrows(ApiException.class, () -> service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-1", valid)));
            steps.add(writeStep);
            var plan = service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-1", valid));
            assertEquals("PENDING_APPROVAL", plan.status());
            assertEquals("run-1", plan.runId());
            assertEquals(plan, service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-1", valid)));
            return null;
        });
        verify(flows, times(1)).requestRun(eq("flow-1"), any());
    }

    @Test void nearMatchAdjustmentOnlyAcceptsAConnectedPhysicalAccountKey() {
        var definition = new ObjectMapper().createObjectNode();
        definition.putObject("inputs").put("environmentId", 0).put("id", 0)
                .put("accountId", 0).put("status", "ACTIVE");
        definition.putObject("candidateBindings").putObject("accountId")
                .put("applicationId", "cards").put("table", "accounts").put("column", "id");
        definition.putArray("steps").addObject().put("method", "PUT")
                .put("path", "/environments/{{input.environmentId}}/customers/{{input.id}}/accounts/{{input.accountId}}")
                .putObject("body").put("status", "{{input.status}}");
        when(flows.get("flow-2")).thenReturn(Map.of("entityId", 1L, "kind", "GENERATE",
                "status", "PUBLISHED", "version", 1, "publishedVersion", 1,
                "definition", definition));
        when(flows.requestRun(eq("flow-2"), any())).thenReturn(Map.of("id", "run-2",
                "status", "PENDING_APPROVAL"));
        AccessContext.callAs(user, null, () -> {
            service.refreshIndex(1L, 5L);
            var preview = service.search(request());
            var candidate = preview.nearMatches().stream()
                    .filter(item -> Objects.equals(item.rootKey().get("id"), 2)).findFirst().orElseThrow();
            var details = service.candidateDetails(preview.id(), candidate.id());
            assertTrue(details.records().stream().anyMatch(record ->
                    record.memberId() == 11L && Objects.equals(record.key().get("id"), 12)
                            && "ACTIVE".equals(record.reviewedValues().get("Account status"))));
            var wrong = new ObjectMapper().createObjectNode()
                    .put("environmentId", 5).put("id", 2).put("accountId", 13).put("status", "ACTIVE");
            assertThrows(ApiException.class, () -> service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-2", wrong)));
            verify(flows, never()).requestRun(anyString(), any());
            jdbc.update("UPDATE qa.accounts SET customer_id=3 WHERE id=12");
            assertThrows(ApiException.class, () -> service.candidateDetails(preview.id(), candidate.id()));
            jdbc.update("UPDATE qa.accounts SET customer_id=2 WHERE id=12");
            var valid = new ObjectMapper().createObjectNode()
                    .put("environmentId", 5).put("id", 2).put("accountId", 12).put("status", "ACTIVE");
            assertEquals("PENDING_APPROVAL", service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-2", valid)).status());
            return null;
        });
        verify(flows, times(1)).requestRun(eq("flow-2"), any());
    }

    @Test void connectedBindingCannotUseOnlyPartOfACompositePhysicalKey() {
        account.setKeyColumns("id,customer_id");
        var definition = new ObjectMapper().createObjectNode();
        definition.putObject("inputs").put("environmentId", 0).put("id", 0)
                .put("accountId", 0).put("status", "ACTIVE");
        definition.putObject("candidateBindings").putObject("accountId")
                .put("applicationId", "cards").put("table", "accounts").put("column", "id");
        definition.putArray("steps").addObject().put("method", "PUT")
                .put("path", "/environments/{{input.environmentId}}/customers/{{input.id}}/accounts/{{input.accountId}}")
                .putObject("body").put("status", "{{input.status}}");
        when(flows.get("flow-composite")).thenReturn(Map.of("entityId", 1L, "kind", "GENERATE",
                "status", "PUBLISHED", "version", 1, "publishedVersion", 1,
                "definition", definition));
        AccessContext.callAs(user, null, () -> {
            var preview = service.search(request());
            var candidate = preview.nearMatches().stream()
                    .filter(item -> Objects.equals(item.rootKey().get("id"), 2)).findFirst().orElseThrow();
            var inputs = new ObjectMapper().createObjectNode()
                    .put("environmentId", 5).put("id", 2).put("accountId", 12).put("status", "ACTIVE");
            assertThrows(ApiException.class, () -> service.requestAdjustment(preview.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidate.id(), "flow-composite", inputs)));
            return null;
        });
        verify(flows, never()).requestRun(anyString(), any());
    }

    @Test void changedTargetInvalidatesPreviewBeforeAnyReservation() {
        AccessContext.callAs(user, null, () -> {
            var preview = service.search(request());
            jdbc.update("UPDATE qa.accounts SET status='CLOSED' WHERE id=11");
            assertThrows(ApiException.class, () -> service.reserve(preview.id()));
            return null;
        });
        verify(reservations, never()).reserveExact(anyLong(), any(), anyMap());
    }

    @Test void crossEngineStyleTextToNumericRelationshipUsesTargetParameterType() {
        jdbc.execute("ALTER TABLE qa.customers ALTER COLUMN id VARCHAR(20)");
        AccessContext.callAs(user, null, () -> {
            var result = service.search(request());
            assertEquals(1, result.availableCount());
            return null;
        });
    }

    @Test void unreviewedBusinessColumnIsRejected() {
        var unsafe = new SelfServiceFindFillService.SearchRequest(1L, 5L, 1, 24,
                "Search account owner", new EntityParameterIndexService.Selection(
                List.of(new EntityParameterIndexService.Condition(10L, "ssn", "EQ", "123")), Map.of()));
        AccessContext.callAs(user, null, () -> {
            assertThrows(ApiException.class, () -> service.search(unsafe)); return null;
        });
    }

    @Test void maskedGoldenTopUpRequiresPreviewAndCannotReplay() {
        var manifest = new IndexedExtractService.Manifest(1L, 1,
                List.of(new IndexedExtractService.Captured(100L, 1, List.of())), 3);
        when(extracts.freeze(eq(1L), any())).thenReturn(manifest);
        when(extracts.download(eq(manifest), anyString())).thenReturn("{}".getBytes());
        when(lifecycle.clone(eq(100L), any())).thenAnswer(call -> {
            var req = call.<BusinessEntityLifecycleService.CloneRequest>getArgument(1);
            return new BusinessEntityLifecycleService.TaskResult(
                    Boolean.TRUE.equals(req.dryRun()) ? 500L : 501L, "CLONE",
                    Boolean.TRUE.equals(req.dryRun()) ? "PLANNED" : "SUCCEEDED",
                    Boolean.TRUE.equals(req.dryRun()), "OK", List.of(), List.of(), List.of(), List.of());
        });
        AccessContext.callAs(user, null, () -> {
            var preview = service.search(request());
            var plan = service.planTopUp(preview.id());
            assertEquals("PREVIEW", plan.status());
            assertEquals(1, plan.plannedEntities());
            assertEquals(500L, plan.steps().get(0).previewRunId());
            var result = service.executeTopUp(preview.id());
            assertEquals("SUCCEEDED", result.status());
            assertEquals(501L, result.steps().get(0).executionRunId());
            assertThrows(ApiException.class, () -> service.executeTopUp(preview.id()));
            return null;
        });
        verify(lifecycle, times(2)).clone(eq(100L), any());
    }

    @Test void blockedGoldenPreviewDoesNotPreventASeparateGenerationProposal() {
        var manifest = new IndexedExtractService.Manifest(1L, 1,
                List.of(new IndexedExtractService.Captured(100L, 1, List.of())), 3);
        when(extracts.freeze(eq(1L), any())).thenReturn(manifest);
        when(extracts.download(eq(manifest), anyString())).thenReturn("{}".getBytes());
        when(lifecycle.clone(eq(100L), any())).thenReturn(new BusinessEntityLifecycleService.TaskResult(
                500L, "CLONE", "BLOCKED", true, "Target schema missing", List.of(), List.of(), List.of(), List.of()));
        var generation = mock(SelfServiceArchitectureGenerationService.class);
        var proposed = new SelfServiceArchitectureGenerationService.Design("design-1", 1L, "Customer", 1,
                "Generate linked customers", 1, "core.customers", "PREVIEW", "RULE_CATALOG",
                List.of(), List.of(), List.of(), List.of(), List.of(), null, null);
        when(generation.preview(any())).thenReturn(proposed);
        service = new SelfServiceFindFillService(architectures, entities, parameters, environments,
                reservations, generation, sources, connections,
                jdbc, mock(AuditService.class), new ObjectMapper().findAndRegisterModules(), extracts, lifecycle, flows);
        AccessContext.callAs(user, null, () -> {
            var preview = service.search(request());
            assertEquals("BLOCKED", service.planTopUp(preview.id()).status());
            assertEquals("design-1", service.proposeGeneration(preview.id()).get("generationId"));
            var forwarded = org.mockito.ArgumentCaptor.forClass(SelfServiceArchitectureGenerationService.PreviewRequest.class);
            verify(generation).preview(forwarded.capture());
            assertTrue(forwarded.getValue().scenario().contains("complete entity"));
            assertEquals(5L, forwarded.getValue().environmentId());
            return null;
        });
    }

}
