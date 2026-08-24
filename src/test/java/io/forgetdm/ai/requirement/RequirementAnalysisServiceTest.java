package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessControlService;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementAnalysisServiceTest {

    @Test
    void ownerAndGroupScopePrefilterEveryRequestOperation() {
        Context context = context();
        long requestId = AccessContext.callAs(owner(), null,
                () -> context.service().create(create()).id());

        List<RequirementContracts.Summary> outsiderList = AccessContext.callAs(outsider(), null,
                () -> context.service().list(100));
        assertTrue(outsiderList.isEmpty());
        assertThrows(ApiException.class, () -> AccessContext.callAs(outsider(), null,
                () -> context.service().get(requestId)));
        assertThrows(ApiException.class, () -> AccessContext.callAs(outsider(), null,
                () -> context.service().analyze(requestId, null, null)));
        verify(context.engine(), never()).analyze(anyString(), anyString(), any(), any(), anyBoolean());

        assertEquals(requestId, AccessContext.callAs(groupReviewer(), null,
                () -> context.service().get(requestId).id()));
    }

    @Test
    void makerCheckerUsesExpectedRevisionAndRejectsTamperedAnalysisFingerprint() {
        Context context = context();
        RequirementContracts.Analysis ready = readyAnalysis();
        when(context.engine().analyze(anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn(new RequirementAnalysisEngine.Result(ready, null, null, false));
        when(context.engine().readyForReview(any())).thenReturn(true);
        long requestId = AccessContext.callAs(owner(), null,
                () -> context.service().create(create()).id());
        RequirementContracts.Detail analyzed = AccessContext.callAs(owner(), null,
                () -> context.service().analyze(requestId, null, null));
        assertEquals("READY_FOR_REVIEW", analyzed.status());
        assertEquals(2, analyzed.activeRevisionNo());

        assertThrows(ApiException.class, () -> AccessContext.callAs(owner(), null,
                () -> context.service().approve(requestId,
                        new RequirementContracts.DecisionRequest(2, "owner approval"))));
        assertThrows(ApiException.class, () -> AccessContext.callAs(groupReviewer(), null,
                () -> context.service().approve(requestId,
                        new RequirementContracts.DecisionRequest(1, "stale approval"))));

        context.jdbc().update("update forge_ai_requirement_revisions set analysis_json='{}' " +
                "where request_id=? and revision_no=2", requestId);
        ApiException tampered = assertThrows(ApiException.class, () -> AccessContext.callAs(groupReviewer(), null,
                () -> context.service().approve(requestId,
                        new RequirementContracts.DecisionRequest(2, "independent approval"))));
        assertTrue(tampered.getMessage().contains("fingerprint"));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_decisions where request_id=?", Integer.class, requestId));
    }

    @Test
    void feedbackCandidateNeedsIndependentStewardAndNeverActivatesRetrieval() {
        Context context = context();
        RequirementContracts.Analysis ready = readyAnalysis();
        when(context.engine().analyze(anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn(new RequirementAnalysisEngine.Result(ready, null, null, false));
        when(context.engine().readyForReview(any())).thenReturn(true);
        long requestId = AccessContext.callAs(owner(), null,
                () -> context.service().create(create()).id());
        AccessContext.callAs(owner(), null, () -> context.service().analyze(requestId, null, null));
        RequirementContracts.Detail approved = AccessContext.callAs(groupReviewer(), null,
                () -> context.service().approve(requestId,
                        new RequirementContracts.DecisionRequest(2, "independent approval")));
        assertEquals("APPROVED", approved.status());

        AccessContext.callAs(owner(), null, () -> context.service().feedback(requestId,
                new RequirementContracts.FeedbackRequest(5, "Useful reviewed plan", List.of("accurate"))));
        long candidateId = context.jdbc().queryForObject(
                "select id from forge_ai_requirement_learning_candidates where request_id=?", Long.class, requestId);
        String evaluationHash = "c".repeat(64);
        var decision = new RequirementContracts.LearningDecisionRequest("Passed offline golden evaluation",
                true, "golden-v1", evaluationHash, 90, null);

        assertThrows(ApiException.class, () -> AccessContext.callAs(groupReviewer(), null,
                () -> context.service().promote(candidateId, decision)));
        RequirementContracts.LearningCandidate promoted = AccessContext.callAs(steward(), null,
                () -> context.service().promote(candidateId, decision));
        assertEquals("PROMOTED", promoted.status());
        assertTrue(promoted.deidentifiedAttested());
        assertNull(promoted.forgeDocumentId());
        assertFalse(promoted.candidate().path("retrievalActive").asBoolean(true));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_documents", Integer.class));
    }

    private static Context context() {
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_service_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.execute("create table forge_ai_documents(id bigint primary key)");
        jdbc.update("insert into forge_users(id) values (1),(2),(3),(4)");
        jdbc.update("insert into forge_groups(id) values (10),(20)");
        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V99__agent_requirement_studio.sql")).execute(source);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AuditService audit = mock(AuditService.class);
        RequirementAnalysisEngine engine = mock(RequirementAnalysisEngine.class);
        RequirementAnalysisRepository repository = new RequirementAnalysisRepository(jdbc, json);
        RequirementAnalysisService service = new RequirementAnalysisService(repository, engine,
                new OwnershipGuard(audit), audit, json, new DataSourceTransactionManager(source));
        return new Context(jdbc, engine, service);
    }

    private static RequirementContracts.CreateRequest create() {
        return new RequirementContracts.CreateRequest(
                new RequirementContracts.SourceInput("MANUAL", null, null, null, null,
                        null, null, "manual-1"), "Customer onboarding coverage",
                "Create 10 Customer records for positive, negative, boundary, and state testing in a managed JSON artifact.",
                null, null);
    }

    private static RequirementContracts.Analysis readyAnalysis() {
        var story = new RequirementContracts.Story("S-001", "Customer onboarding", "As a tester",
                List.of("Customer can onboard"), List.of("SOURCE-SNAPSHOT"));
        var test = new RequirementContracts.TestCase("TC-001", "S-001", "Onboard customer", "POSITIVE",
                "HIGH", List.of(), List.of("Valid customer"), List.of("Submit"), List.of("Accepted"),
                List.of("Customer created"), List.of("positive"));
        var delivery = new RequirementContracts.Delivery("JSON", "Managed ForgeTDM artifact",
                "customer.json", "application/json",
                new RequirementContracts.Serialization("UTF-8", "DOCUMENT", ",", true, true, "NONE"),
                true, List.of());
        var data = new RequirementContracts.DataRequirement("DR-001", "TC-001", "GENERATE",
                List.of("Customer"), 10L, 20L,
                new RequirementContracts.DataNeeds(List.of("valid"), List.of(), List.of(), List.of(),
                        List.of("unique key"), List.of(), List.of()),
                new RequirementContracts.CriteriaOverlay(List.of(), true), "SYNTHETIC", delivery,
                List.of("count"), List.of());
        var manifest = new RequirementContracts.Manifest("Ready", List.of(),
                new RequirementContracts.Destination("JSON", "Managed ForgeTDM artifact", "NON_PRODUCTION",
                        null, null, Map.of(), "customer.json", null, null, "Review only"),
                new RequirementContracts.Format("JSON", "application/json", ".json",
                        new ObjectMapper().createObjectNode()), delivery.serialization(),
                new RequirementContracts.RecordCounts(10L, 20L, "root versus related"),
                new RequirementContracts.Privacy("SYNTHETIC", "Published policy", false, List.of()),
                new RequirementContracts.Retention(45, "45 days"),
                new RequirementContracts.Approvals(true, "AWAITING_REVIEW", "maker checker"),
                List.of(), List.of());
        return new RequirementContracts.Analysis(List.of(story), List.of(test), List.of(data), List.of(),
                List.of(), List.of(), manifest, List.of(), RequirementContracts.SCHEMA_VERSION,
                RequirementContracts.COMPILER_VERSION, Instant.parse("2026-08-23T00:00:00Z"));
    }

    private static AccessPrincipal owner() {
        return principal(1L, "owner", Set.of("assistant.use"), 10L);
    }
    private static AccessPrincipal groupReviewer() {
        return principal(2L, "checker", Set.of("assistant.use", "provision.approve", "assistant.manage"), 10L);
    }
    private static AccessPrincipal steward() {
        return principal(3L, "steward", Set.of("assistant.use", "assistant.manage"), 10L);
    }
    private static AccessPrincipal outsider() {
        return principal(4L, "outsider", Set.of("assistant.use", "provision.approve"), 20L);
    }
    private static AccessPrincipal principal(long id, String username, Set<String> permissions, long groupId) {
        return new AccessPrincipal(id, username, username, Set.of("TDM_ARCHITECT"), permissions,
                List.of(new AccessControlService.GroupLite(groupId, "group-" + groupId)));
    }

    private record Context(JdbcTemplate jdbc, RequirementAnalysisEngine engine,
                           RequirementAnalysisService service) {}
}
