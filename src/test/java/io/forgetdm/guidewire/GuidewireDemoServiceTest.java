package io.forgetdm.guidewire;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GuidewireDemoServiceTest {
    @TempDir Path temp;

    @Test
    void reservationSelectionContainsOnlyKeysFromTheChosenFictionalCase() {
        GuidewireDemoDatabase database = new GuidewireDemoDatabase(temp.resolve("insurance").toString());
        database.install();
        GuidewireDemoService service = new GuidewireDemoService(database, mock(DataSourceService.class),
                mock(EntityArchitectureService.class), new ObjectMapper(), mock(AuditService.class)) {
            @Override public Map<String, Object> caseData(String code, String scope) {
                return database.caseData(code, scope);
            }
        };
        Map<String, Object> selection = service.reservationSelection("CLAIM_PARTIAL_CHECK");
        assertEquals(List.of(Map.of("policy_number", "P-AZ-3001")), selection.get("businessKeys"));
        @SuppressWarnings("unchecked") Map<String, String> filters = (Map<String, String>) selection.get("memberCriteria");
        assertEquals("customer_id IN ('C-AZ-3001')", filters.get("pc_customer"));
        assertEquals("1=0", filters.get("bc_payment"));
        assertEquals("claim_number IN ('CL-AZ-3001')", filters.get("cc_claim"));
        Map<String, Object> kemperSelection = service.reservationSelection("KEMPER_KCC_CHECK");
        @SuppressWarnings("unchecked") Map<String, String> kemperFilters =
                (Map<String, String>) kemperSelection.get("memberCriteria");
        assertEquals("policy_number IN ('P-IL-4001')", kemperFilters.get("pc_policy"));
        assertTrue(kemperFilters.get("cc_check_event").contains("EV-IL-4001-P-1"));
        assertEquals("request_id IN ('FORM-IL-4001')", kemperFilters.get("cc_form_request"));
        assertEquals("job_id IN ('ESC-IL-4001')", kemperFilters.get("cc_financial_escalation"));
    }
    @Test
    void kemperDataContractPassesOnlyAfterAllLinkedRowsReachQa() {
        GuidewireDemoDatabase database = new GuidewireDemoDatabase(temp.resolve("kemper-delivery").toString());
        database.install();
        GuidewireDemoService service = new GuidewireDemoService(database, mock(DataSourceService.class),
                mock(EntityArchitectureService.class), new ObjectMapper(), mock(AuditService.class)) {
            @Override public Map<String, Object> manifest() { return Map.of("installed", true); }
        };
        assertEquals("NOT_PROVISIONED", service.compare("KEMPER_KCC_CHECK").get("status"));
        for (String table : List.of("pc.pc_customer", "pc.pc_policy", "pc.pc_driver", "pc.pc_vehicle",
                "pc.pc_coverage", "bc.bc_account", "bc.bc_invoice", "bc.bc_payment",
                "cc.cc_claim", "cc.cc_exposure", "cc.cc_check", "cc.cc_check_event",
                "cc.cc_form_request", "cc.cc_financial_escalation")) {
            database.jdbc().update("INSERT INTO qa_" + table + " SELECT * FROM " + table);
        }
        database.jdbc().update("UPDATE qa_pc.pc_customer SET full_name='Masked Person',date_of_birth=DATE '1990-01-01',ssn='900-00-0000',street_address='Fictional QA Street'");
        database.jdbc().update("UPDATE qa_pc.pc_driver SET full_name='Masked Person',license_number='MASKED-LICENSE'");
        database.jdbc().update("UPDATE qa_bc.bc_account SET customer_name='Masked Person'");
        database.jdbc().update("UPDATE qa_cc.cc_claim SET claimant_name='Masked Person'");
        Map<String, Object> proof = service.compare("KEMPER_KCC_CHECK");
        assertEquals("PASS", proof.get("status"), String.valueOf(proof.get("checks")));
        assertTrue(((List<?>) proof.get("checks")).size() > 30);
        Map<String, Integer> removed = database.resetQa();
        assertEquals(3, removed.get("qa_cc.cc_check_event"));
        assertEquals(1, removed.get("qa_cc.cc_form_request"));
        assertEquals(1, removed.get("qa_cc.cc_financial_escalation"));
        assertEquals(0, database.jdbc().queryForObject("SELECT COUNT(*) FROM qa_pc.pc_policy", Integer.class));
    }
    @Test
    void installerPublishesGeneralAndFourScenarioScopedDesigns() {
        GuidewireDemoDatabase database = mock(GuidewireDemoDatabase.class);
        DataSourceService sources = mock(DataSourceService.class);
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(database.jdbcUrl()).thenReturn("jdbc:h2:file:/fictional/insurance");
        when(sources.list()).thenReturn(List.of());
        AtomicLong ids = new AtomicLong(100);
        when(sources.create(any())).thenAnswer(call -> {
            DataSourceEntity row = call.getArgument(0);
            row.setId(ids.incrementAndGet());
            return row;
        });
        List<EntityArchitectureService.WorkspaceRequest> requests = new ArrayList<>();
        when(architectures.createDraft(any())).thenAnswer(call -> {
            requests.add(call.getArgument(0));
            var response = mock(EntityArchitectureService.WorkspaceResponse.class);
            when(response.entityId()).thenReturn(ids.incrementAndGet());
            return response;
        });
        GuidewireDemoService service = new GuidewireDemoService(database, sources, architectures,
                new ObjectMapper(), mock(AuditService.class));
        AccessPrincipal admin = new AccessPrincipal(5L, "demo-admin", "Demo Admin", Set.of(), Set.of("admin.all"));

        AccessContext.callAs(admin, null, service::install);

        assertEquals(5, requests.size());
        assertEquals(3, requests.stream().mapToInt(item -> item.applications().size()).min().orElse(0));
        assertTrue(requests.stream().allMatch(item -> item.relationships().size() >= 10));
        assertTrue(requests.stream().allMatch(item -> item.fieldRules().size() == 8));
        var kemper = requests.get(4);
        assertEquals(13, kemper.relationships().size());
        assertEquals(6, kemper.applications().get(2).tables().size());
        assertTrue(requests.get(0).tablePlans().isEmpty());
        for (int index = 1; index < requests.size(); index++) {
            var scoped = requests.get(index);
            assertEquals("pc_policy", scoped.root().table());
            assertEquals("scenario_code", scoped.tablePlans().get(0).criteria().get(0).column());
            assertEquals("EQ", scoped.tablePlans().get(0).criteria().get(0).operator());
        }
        verify(database).install();
        verify(architectures, times(5)).publish(anyLong(), any());
    }

    @Test
    void nonAdministratorCannotInstallOrResetFixture() {
        GuidewireDemoDatabase database = mock(GuidewireDemoDatabase.class);
        GuidewireDemoService service = new GuidewireDemoService(database, mock(DataSourceService.class),
                mock(EntityArchitectureService.class), new ObjectMapper(), mock(AuditService.class));
        AccessPrincipal tester = new AccessPrincipal(6L, "tester", "Tester", Set.of(), Set.of("provision.read"));
        assertThrows(RuntimeException.class, () -> AccessContext.callAs(tester, null, service::install));
        assertThrows(RuntimeException.class, () -> AccessContext.callAs(tester, null, service::resetQa));
        verifyNoInteractions(database);
    }
}
