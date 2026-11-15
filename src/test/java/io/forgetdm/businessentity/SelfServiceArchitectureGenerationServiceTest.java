package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowEphemeralModelClient;
import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SelfServiceArchitectureGenerationServiceTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final EntityArchitectureService architectures = mock(EntityArchitectureService.class);
    private final BusinessEntityService entities = mock(BusinessEntityService.class);
    private final BusinessEntityEnterpriseService enterprise = mock(BusinessEntityEnterpriseService.class);
    private final EnvironmentService environment = mock(EnvironmentService.class);
    private final AccessPrincipal admin = new AccessPrincipal(7L, "reviewer", "Reviewer", Set.of(), Set.of("admin.all"));
    private JdbcTemplate jdbc;
    private SelfServiceArchitectureGenerationService service;
    private SelfServiceArchitectureGenerationService.Design design;

    @BeforeEach void setup() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:generation_review_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL"));
        jdbc.execute("CREATE TABLE self_service_generation_requests (id VARCHAR(36) PRIMARY KEY, owner_user_id BIGINT, entity_id BIGINT, architecture_version INTEGER, status VARCHAR(30), scenario VARCHAR(3000), root_count INTEGER, design_json CLOB, plan_id BIGINT, run_id VARCHAR(100), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)");
        EntityRuleCatalogService catalog = new EntityRuleCatalogService();
        service = new SelfServiceArchitectureGenerationService(jdbc, architectures,
                mock(EntityAiDesignService.class), entities, enterprise,
                mock(DataSourceRepository.class), catalog, new EntityRulePreviewService(catalog),
                mock(FlowEphemeralModelClient.class), mock(AuditService.class), json, environment);
        var app = new EntityArchitectureService.ApplicationSlice("policy", "Policy", 11L, "source", "pc", List.of("customer"));
        var root = new EntityArchitectureService.RootAnchor("policy", "customer", "customer_id");
        when(architectures.getWorkspace(3L)).thenReturn(new EntityArchitectureService.WorkspaceResponse(
                3L, "PUBLISHED", 4, 4, 20L, "Insurance customer", "", "Insurance", root,
                List.of(app), List.of(), List.of(), List.of(), json.createObjectNode(), List.of(), "MASK",
                java.time.Instant.now(), java.time.Instant.now(), java.time.Instant.now()));
        DataSourceEntity target = new DataSourceEntity(); target.setId(12L);
        when(entities.requireAuthorizedDataSource(12L)).thenReturn(target);
        var table = new SelfServiceArchitectureGenerationService.TableChoice("policy.customer", "policy", "Policy", "customer", 10, true);
        var column = new SelfServiceArchitectureGenerationService.ColumnChoice("policy.customer", "customer_id", "VARCHAR", 40, 0,
                false, true, "SEQUENCE", "C-", null, "Unique key", false);
        var route = new SelfServiceArchitectureGenerationService.TargetChoice("policy", 20L, null, null, "INSERT");
        design = new SelfServiceArchitectureGenerationService.Design(UUID.randomUUID().toString(), 3L, "Insurance customer",
                4, "Create 10 new insurance customers", 10, "policy.customer", "PREVIEW", "RULE_CATALOG",
                List.of(table), List.of(column), List.of(route), List.of(), List.of(), null, null);
        jdbc.update("INSERT INTO self_service_generation_requests(id,owner_user_id,entity_id,architecture_version,status,scenario,root_count,design_json) VALUES (?,?,?,?,?,?,?,?)",
                design.id(), 7L, 3L, 4, "PREVIEW", design.scenario(), 10, json.writeValueAsString(design));
    }

    @Test void countInOneLineMustAgreeWithExplicitRootCount() {
        assertEquals(1000, SelfServiceArchitectureGenerationService.parseRootCount(null,
                "Create 1000 new insurance customers with policies"));
        assertThrows(RuntimeException.class, () -> SelfServiceArchitectureGenerationService.parseRootCount(500,
                "Create 1000 new insurance customers with policies"));
    }

    @Test void oneLineRequestSelectsRequiredBranchesAndTheirParents() {
        var policy = new EntityArchitectureService.ApplicationSlice("policy", "Policy", 11L,
                "source", "pc", List.of("pc_customer", "pc_policy", "pc_driver"));
        var billing = new EntityArchitectureService.ApplicationSlice("billing", "Billing", 11L,
                "source", "bc", List.of("bc_account", "bc_invoice"));
        var claims = new EntityArchitectureService.ApplicationSlice("claims", "Claims", 11L,
                "source", "cc", List.of("cc_claim"));
        var customerPolicy = new EntityArchitectureService.Relationship("cp", "policy", "pc_customer",
                "customer_id", "policy", "pc_policy", "customer_id", "PARENT_CHILD", "TOOL",
                "TOOL", true, true, true);
        var policyAccount = new EntityArchitectureService.Relationship("pa", "policy", "pc_policy",
                "policy_number", "billing", "bc_account", "policy_number", "PARENT_CHILD", "TOOL",
                "TOOL", true, true, true);
        var workspace = new EntityArchitectureService.WorkspaceResponse(3L, "PUBLISHED", 4, 4, 20L,
                "Insurance", "", "Insurance",
                new EntityArchitectureService.RootAnchor("policy", "pc_customer", "customer_id"),
                List.of(policy, billing, claims), List.of(customerPolicy, policyAccount), List.of(), List.of(),
                json.createObjectNode(), List.of(), "MASK", java.time.Instant.now(),
                java.time.Instant.now(), java.time.Instant.now());
        var selected = SelfServiceArchitectureGenerationService.relevantTables(
                "Create 1000 new customers with linked policies and billing accounts", workspace,
                "policy.pc_customer");
        assertEquals(Set.of("policy.pc_customer", "policy.pc_policy", "billing.bc_account"), selected);
    }

    @Test void publishedIdentityDomainProposesCustomerNameLookupWithoutChangingArchitecture() {
        var parentName = new EntityArchitectureService.FieldRule("name", "policy", "pc_customer",
                "full_name", null, "VARCHAR", null, null, null, "MASK", "FULL_NAME",
                null, null, null, null, null, null, "DEMO", "party.name", null, null);
        var childName = new EntityArchitectureService.FieldRule("billing-name", "billing", "bc_account",
                "customer_name", null, "VARCHAR", null, null, null, "MASK", "FULL_NAME",
                null, null, null, null, null, null, "DEMO", "party.name", null, null);
        var workspace = new EntityArchitectureService.WorkspaceResponse(3L, "PUBLISHED", 4, 4, 20L,
                "Insurance", "", "Insurance",
                new EntityArchitectureService.RootAnchor("policy", "pc_customer", "customer_id"),
                List.of(), List.of(), List.of(parentName, childName), List.of(), json.createObjectNode(),
                List.of(), "MASK", java.time.Instant.now(), java.time.Instant.now(), java.time.Instant.now());
        var columns = List.of(
                new SelfServiceArchitectureGenerationService.ColumnChoice("policy.pc_customer", "party_key",
                        "VARCHAR", 40, 0, false, false, "SEQUENCE", "T", null, "", false),
                new SelfServiceArchitectureGenerationService.ColumnChoice("policy.pc_customer", "full_name",
                        "VARCHAR", 120, 0, false, false, "FULL_NAME", null, null, "", false),
                new SelfServiceArchitectureGenerationService.ColumnChoice("billing.bc_account", "party_key",
                        "VARCHAR", 40, 0, false, false, "SEQUENCE", "T", null, "", false),
                new SelfServiceArchitectureGenerationService.ColumnChoice("billing.bc_account", "customer_name",
                        "VARCHAR", 120, 0, false, false, "FULL_NAME", null, null, "", false));
        var links = SelfServiceArchitectureGenerationService.identityLinks(workspace, "policy.pc_customer", columns);
        assertEquals(1, links.size());
        var changed = SelfServiceArchitectureGenerationService.applyIdentityLookups(columns, links);
        assertEquals("LOOKUP", changed.get(3).generator());
        assertEquals("full_name", changed.get(3).param1());
        assertEquals("party_key", changed.get(3).param2());
        assertEquals("FULL_NAME", columns.get(3).generator());
    }

    @Test void reviewFreezesExactRootAndRejectsReplay() {
        var wrong = new SelfServiceArchitectureGenerationService.TableChoice("policy.customer", "policy", "Policy", "customer", 9, true);
        var route = new SelfServiceArchitectureGenerationService.TargetChoice("policy", 20L, 12L, "qa_pc", "INSERT");
        AccessContext.callAs(admin, null, () -> {
            assertThrows(RuntimeException.class, () -> service.review(design.id(),
                    new SelfServiceArchitectureGenerationService.ReviewRequest(List.of(wrong), design.columns(), List.of(route))));
            assertEquals("PREVIEW", service.get(design.id()).status());
            var reviewed = service.review(design.id(), new SelfServiceArchitectureGenerationService.ReviewRequest(
                    design.tables(), design.columns(), List.of(route), 9L));
            assertEquals("REVIEWED", reviewed.status());
            assertEquals(9L, reviewed.environmentId());
            verify(environment).guardTargets(9L, EnvironmentService.Action.GENERATE, 10L, null,
                    List.of(new EnvironmentService.Route("policy", 12L, "qa_pc")));
            assertEquals(10, reviewed.tables().get(0).rows());
            assertThrows(RuntimeException.class, () -> service.review(design.id(),
                    new SelfServiceArchitectureGenerationService.ReviewRequest(design.tables(), design.columns(), List.of(route))));
            return null;
        });
    }

    @Test void runStatusFollowsExecutionAndPersistsItsTerminalOutcome() {
        jdbc.update("UPDATE self_service_generation_requests SET status='SUBMITTED',plan_id=9,run_id='run-9' WHERE id=?",
                design.id());
        when(enterprise.executionStatus(9L)).thenReturn(Map.of("status", "COMPLETED", "applications",
                List.of(Map.of("applicationSliceLabel", "Policy", "status", "COMPLETED",
                        "rowsProcessed", 20L, "tableStates", List.of(Map.of("table", "pc_customer",
                                "rowsProcessed", 10L, "plannedRows", 10L, "state", "COMPLETED")),
                        "internalPlanJson", "must not be returned"),
                        Map.of("applicationSliceLabel", "Policy spreadsheet", "status", "COMPLETED",
                                "targetType", "XLSX", "rowsProcessed", 20L,
                                "outputEvidence", Map.of("fileName", "policy.xlsx", "rowCount", 20L,
                                        "downloadUrl", "/api/business-entities/execution-plans/9/artifacts/7/download")))));
        AccessContext.callAs(admin, null, () -> {
            Map<String, Object> live = service.status(design.id());
            assertEquals("COMPLETED", live.get("status"));
            assertEquals("COMPLETED", service.get(design.id()).status());
            assertEquals("COMPLETED", service.mine().get(0).status());
            assertEquals(20L, ((Map<?, ?>) ((List<?>) live.get("applications")).get(0)).get("rowsProcessed"));
            assertFalse(((Map<?, ?>) ((List<?>) live.get("applications")).get(0)).containsKey("internalPlanJson"));
            Map<?, ?> workbook = (Map<?, ?>) ((List<?>) live.get("applications")).get(1);
            assertEquals("XLSX", workbook.get("targetType"));
            assertEquals("/api/business-entities/execution-plans/9/artifacts/7/download",
                    ((Map<?, ?>) workbook.get("outputEvidence")).get("downloadUrl"));
            return null;
        });
    }

    @Test void approvalRequestIsNotMistakenForADataRun() {
        jdbc.update("UPDATE self_service_generation_requests SET status='AWAITING_APPROVAL',plan_id=9 WHERE id=?",
                design.id());
        AccessContext.callAs(admin, null, () -> {
            assertEquals("AWAITING_APPROVAL", service.status(design.id()).get("status"));
            verifyNoInteractions(enterprise);
            return null;
        });
    }
}
