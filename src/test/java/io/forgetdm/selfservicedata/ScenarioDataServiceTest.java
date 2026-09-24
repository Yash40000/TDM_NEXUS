package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.apiflow.FlowAiTaskService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.Set;
import java.util.UUID;
import static io.forgetdm.selfservicedata.ScenarioDataEngineTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScenarioDataServiceTest {
    private record Context(ScenarioDataService service, FlowAiTaskService ai, JdbcTemplate jdbc) {}
    private Context context() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:scenario" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V107__scenario_data_specs.sql")).execute(db);
        var jdbc = new JdbcTemplate(db); var ai = mock(FlowAiTaskService.class);
        return new Context(new ScenarioDataService(jdbc, JSON, ai, mock(AuditService.class)), ai, jdbc);
    }
    private AccessPrincipal user(long id, String... permissions) { return new AccessPrincipal(id, "user" + id, "Test", Set.of(), Set.of(permissions)); }
    private AccessPrincipal owner() { return user(1, "provision.read", "provision.run", "assistant.use"); }

    @Test void saveRunReplayAndReuseWithoutAi() {
        var c = context();
        AccessContext.callAs(owner(), null, () -> {
            var saved = c.service.save(new ScenarioDataService.Save(plan(), true));
            var req = new ScenarioDataService.Run("test-request-001", "FRESH", null, 50);
            var result = c.service.run(saved.id(), req);
            var replay = c.service.run(saved.id(), req);
            assertEquals(result.path("data"), replay.path("data")); assertEquals(result.path("runId"), replay.path("runId"));
            assertTrue(replay.path("replayed").asBoolean()); assertFalse(result.path("applicationStatePrepared").asBoolean());
            assertEquals(50, result.path("data").size()); assertEquals(1, c.service.list().size());
            assertEquals(1, c.jdbc.queryForObject("SELECT COUNT(*) FROM scenario_data_run", Integer.class));
            var another = c.service.run(saved.id(), new ScenarioDataService.Run("test-request-002", "FRESH", null, 50));
            assertNotEquals(result.path("data"), another.path("data"));
            assertThrows(ApiException.class, () -> c.service.run(saved.id(), new ScenarioDataService.Run("test-request-001", "FRESH", null, 1)));
            return null;
        });
        verifyNoInteractions(c.ai);
    }
    @Test void ownerIsolationAndPermissions() {
        var c = context(); var spec = AccessContext.callAs(owner(), null, () -> c.service.save(new ScenarioDataService.Save(plan(), true)));
        AccessContext.callAs(user(2, "provision.read", "provision.run"), null, () -> {
            assertTrue(c.service.list().isEmpty()); assertThrows(ApiException.class, () -> c.service.get(spec.id()));
            assertThrows(ApiException.class, () -> c.service.run(spec.id(), new ScenarioDataService.Run("other-request", "FRESH", null, 1))); return null;
        });
        AccessContext.callAs(user(1, "provision.read"), null, () -> {
            assertThrows(ApiException.class, () -> c.service.save(new ScenarioDataService.Save(plan(), true)));
            assertThrows(ApiException.class, () -> c.service.run(spec.id(), new ScenarioDataService.Run("readonly-request", "FRESH", null, 1))); return null;
        });
        assertThrows(ApiException.class, () -> c.service.list());
    }
    @Test void reviewAndIntegrityAreRequired() {
        var c = context(); AccessContext.callAs(owner(), null, () -> {
            assertThrows(ApiException.class, () -> c.service.save(new ScenarioDataService.Save(plan(), false)));
            var spec = c.service.save(new ScenarioDataService.Save(plan(), true));
            c.jdbc.update("UPDATE scenario_data_spec SET fingerprint='tampered' WHERE id=?", spec.id());
            assertThrows(ApiException.class, () -> c.service.run(spec.id(), new ScenarioDataService.Run("test-request-001", "FRESH", null, 50))); return null;
        });
    }
    @Test void repeatableExecutionAndPreviewDontRequireModel() {
        var c = context(); AccessContext.callAs(owner(), null, () -> {
            assertEquals(5, ((com.fasterxml.jackson.databind.JsonNode)c.service.preview(plan()).get("data")).size());
            var spec = c.service.save(new ScenarioDataService.Save(plan(), true));
            var one = c.service.run(spec.id(), new ScenarioDataService.Run("repeatable-one", "REPEATABLE", "fixed", 50));
            var two = c.service.run(spec.id(), new ScenarioDataService.Run("repeatable-two", "REPEATABLE", "fixed", 50));
            assertEquals(one.path("data"), two.path("data"));
            assertThrows(ApiException.class, () -> c.service.run(spec.id(), new ScenarioDataService.Run("repeatable-bad", "REPEATABLE", "", 50))); return null;
        });
    }
    @Test void aiProposesOnlyAndUncertaintyCannotExecute() {
        var c = context(); ObjectNode proposal = plan(); proposal.remove(java.util.List.of("name", "scenario", "count", "asOfDate"));
        when(c.ai.execute(any(), any(), eq(true))).thenReturn(JSON.createObjectNode().put("planJson", proposal.toString()).put("needsReview", true));
        AccessContext.callAs(owner(), null, () -> {
            var planned = c.service.analyze(new ScenarioDataService.Analysis("Synthetic test case", "Case", 20, "configured", "model", true, true));
            assertEquals(20, planned.path("count").asInt()); assertEquals("Synthetic test case", planned.path("scenario").asText());
            assertFalse(planned.path("questions").isEmpty()); assertTrue(c.service.list().isEmpty());
            assertThrows(ApiException.class, () -> c.service.save(new ScenarioDataService.Save(planned, true))); return null;
        });
        var step = org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(c.ai).execute(step.capture(), any(), eq(true));
        assertDoesNotThrow(() -> FlowAiTaskService.validateDefinition(step.getValue()));
        assertTrue(step.getValue().path("input").path("generatorCatalog").asText().contains("CREDIT_CARD_VISA"));
        assertTrue(step.getValue().path("input").path("generatorCatalog").asText().contains("PATTERN"));
        assertFalse(step.getValue().path("input").path("generatorCatalog").asText().contains("\nAPI ["));
    }
    @Test void aiConsentFailureDoesNotCallProvider() {
        var c = context(); AccessContext.callAs(owner(), null, () -> {
            assertThrows(ApiException.class, () -> c.service.analyze(new ScenarioDataService.Analysis("Test", "Case", 20, "provider", "model", false, false))); return null;
        }); verifyNoInteractions(c.ai);
    }
    @Test void batchAuthorizesEveryCaseBeforeGeneratingAndReportsFailures() {
        var c = context(); AccessContext.callAs(owner(), null, () -> {
            var saved = c.service.save(new ScenarioDataService.Save(plan(), true));
            var valid = new ScenarioDataService.BatchCase(saved.id(), new ScenarioDataService.Run("batch-case-one", "REPEATABLE", "suite", 5));
            var missing = new ScenarioDataService.BatchCase("missing", valid.run());
            assertThrows(ApiException.class, () -> c.service.batch(java.util.List.of(valid, missing)));
            assertEquals(0, c.jdbc.queryForObject("SELECT COUNT(*) FROM scenario_data_run", Integer.class));
            var invalid = new ScenarioDataService.BatchCase(saved.id(), new ScenarioDataService.Run("batch-case-two", "REPEATABLE", "suite", 1001));
            var response = c.service.batch(java.util.List.of(valid, invalid));
            assertEquals("PARTIAL_FAILED", response.path("status").asText());
            assertEquals(5, response.path("results").get(0).path("output").path("count").asInt());
            assertEquals("FAILED", response.path("results").get(1).path("status").asText());
            assertFalse(response.path("applicationStatePrepared").asBoolean()); return null;
        });
    }
    @Test void decompositionReturnsProposalsNotExecutionsAndPreservesReviewFlag() {
        var c = context(); when(c.ai.execute(any(), any(), eq(true))).thenReturn(JSON.createObjectNode()
            .put("casesJson", "[{\"name\":\"Case\",\"scenario\":\"Which currency?\",\"count\":5}]").put("needsReview", true));
        AccessContext.callAs(owner(), null, () -> {
            var output = c.service.decompose(new ScenarioDataService.Analysis("BRD excerpt", "BRD", 5, "configured", "model", true, true));
            assertTrue(output.path("needsReview").asBoolean()); assertEquals(1, output.path("cases").size());
            assertTrue(c.service.list().isEmpty());
            assertEquals(0, c.jdbc.queryForObject("SELECT COUNT(*) FROM scenario_data_run", Integer.class)); return null;
        });
        var step = org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(c.ai).execute(step.capture(), any(), eq(true));
        assertDoesNotThrow(() -> FlowAiTaskService.validateDefinition(step.getValue()));
    }
}
