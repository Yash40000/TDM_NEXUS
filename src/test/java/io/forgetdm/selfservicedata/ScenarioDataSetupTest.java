package io.forgetdm.selfservicedata;

import io.forgetdm.apiflow.*;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import static io.forgetdm.selfservicedata.ScenarioDataEngineTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScenarioDataSetupTest {
    private static final String FLOW = "12345678-1234-1234-1234-123456789abc";
    private record Context(ScenarioDataService data, ScenarioDataSetup setup, FlowStudioService flows, JdbcTemplate jdbc) {}
    private Context context() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:setup" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V107__scenario_data_specs.sql"), new ClassPathResource("db/migration/V108__scenario_data_setup.sql")).execute(db);
        var jdbc = new JdbcTemplate(db); var flows = mock(FlowStudioService.class);
        var data = new ScenarioDataService(jdbc, JSON, mock(FlowAiTaskService.class), mock(AuditService.class));
        when(flows.get(FLOW)).thenReturn(flow(2));
        when(flows.requestRun(eq(FLOW), any())).thenReturn(Map.of("id", "child-1", "flowVersion", 2, "status", "PENDING_APPROVAL"));
        when(flows.getRun("child-1")).thenReturn(Map.of("id", "child-1", "flowVersion", 2, "status", "PENDING_APPROVAL"));
        return new Context(data, new ScenarioDataSetup(flows, data, jdbc, JSON), flows, jdbc);
    }
    private Map<String, Object> flow(int version) {
        var definition = JSON.createObjectNode(); definition.putObject("inputs").putArray("records");
        return Map.of("id", FLOW, "name", "Setup fixture", "status", "PUBLISHED", "kind", "API", "version", version, "publishedVersion", version, "definition", definition);
    }
    private AccessPrincipal user(long id) { return new AccessPrincipal(id, "tester" + id, "Tester", Set.of(), Set.of("provision.read", "provision.run", "datascope.read")); }
    private ScenarioDataService.Spec save(Context c) {
        var p = plan(); p.putObject("setup").put("flowId", FLOW).put("version", 2).put("inputName", "records");
        return c.data.save(new ScenarioDataService.Save(p, true));
    }
    private String run(Context c, ScenarioDataService.Spec s) { return c.data.run(s.id(), new ScenarioDataService.Run("setup-fixture-001", "REPEATABLE", "fixture", 3)).path("runId").asText(); }

    @Test void generationDoesNotSetupAndPrepareIsIdempotentNeverLaunches() {
        var c = context(); AccessContext.callAs(user(1), null, () -> {
            var s = save(c); var runId = run(c, s); verifyNoInteractions(c.flows);
            assertThrows(ApiException.class, () -> c.setup.prepare(s.id(), runId, false));
            assertEquals("PENDING_APPROVAL", c.setup.prepare(s.id(), runId, true).get("status"));
            assertEquals("child-1", c.setup.prepare(s.id(), runId, true).get("id"));
            var request = ArgumentCaptor.forClass(FlowStudioService.RunRequest.class);
            verify(c.flows, times(1)).requestRun(eq(FLOW), request.capture());
            assertEquals(3, request.getValue().inputs().path("records").size());
            assertEquals("data_setup_" + runId, request.getValue().clientRequestId());
            verify(c.flows, never()).launch(anyString());
            assertEquals(1, c.jdbc.queryForObject("SELECT COUNT(*) FROM scenario_data_setup", Integer.class));
            return null;
        });
    }
    @Test void approvalAndUncertainOutcomeRemainGovernedByFlowService() {
        var c = context(); AccessContext.callAs(user(1), null, () -> {
            var s = save(c); var runId = run(c, s); c.setup.prepare(s.id(), runId, true);
            when(c.flows.launch("child-1")).thenThrow(ApiException.bad("Run must be approved"));
            assertThrows(ApiException.class, () -> c.setup.launch(s.id(), runId, true));
            assertThrows(ApiException.class, () -> c.setup.launch(s.id(), runId, false));
            doReturn(Map.of("id", "child-1", "status", "UNKNOWN_OUTCOME")).when(c.flows).launch("child-1");
            assertEquals("UNKNOWN_OUTCOME", c.setup.launch(s.id(), runId, true).get("status"));
            verify(c.flows, times(1)).requestRun(anyString(), any());
            return null;
        });
    }
    @Test void changedFlowAndMidRequestVersionRaceNeverLaunch() {
        var c = context(); AccessContext.callAs(user(1), null, () -> {
            var s = save(c); var runId = run(c, s);
            when(c.flows.get(FLOW)).thenReturn(flow(3));
            assertThrows(ApiException.class, () -> c.setup.prepare(s.id(), runId, true));
            verify(c.flows, never()).requestRun(anyString(), any());
            when(c.flows.get(FLOW)).thenReturn(flow(2));
            when(c.flows.requestRun(eq(FLOW), any())).thenReturn(Map.of("id", "child-race", "flowVersion", 3));
            assertThrows(ApiException.class, () -> c.setup.prepare(s.id(), runId, true));
            verify(c.flows).cancel("child-race"); verify(c.flows, never()).launch(anyString());
            return null;
        });
    }
    @Test void ownerAndIntegrityChecksApplyToSetupAndReceipt() {
        var c = context(); var s = AccessContext.callAs(user(1), null, () -> save(c));
        var runId = AccessContext.callAs(user(1), null, () -> run(c, s));
        AccessContext.callAs(user(2), null, () -> {
            assertThrows(ApiException.class, () -> c.setup.prepare(s.id(), runId, true));
            assertThrows(ApiException.class, () -> c.setup.status(s.id(), runId)); return null;
        });
        AccessContext.callAs(user(1), null, () -> {
            c.jdbc.update("UPDATE scenario_data_spec SET fingerprint='tampered' WHERE id=?", s.id());
            assertThrows(ApiException.class, () -> c.setup.prepare(s.id(), runId, true)); return null;
        }); verifyNoInteractions(c.flows);
    }
    @Test void setupPickerOnlyShowsPublishedApiFlowsWithArrayInputs() {
        var c = context(); var agent = new HashMap<>(flow(2)); agent.put("kind", "AGENT");
        var draft = new HashMap<>(flow(2)); draft.put("status", "DRAFT");
        when(c.flows.list()).thenReturn(List.of(flow(2), agent, draft));
        assertEquals(1, c.setup.options().size());
    }
}
