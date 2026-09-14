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
import java.util.Optional;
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
        verify(context.engine(), never()).analyze(anyString(), anyString(), any(), any(), anyBoolean(),
                anyBoolean(), anyString());

        assertEquals(requestId, AccessContext.callAs(groupReviewer(), null,
                () -> context.service().get(requestId).id()));
    }

    @Test
    void makerCheckerUsesExpectedRevisionAndRejectsTamperedAnalysisFingerprint() {
        Context context = context();
        RequirementContracts.Analysis ready = readyAnalysis();
        when(context.engine().analyze(anyString(), anyString(), any(), any(), anyBoolean(),
                anyBoolean(), anyString()))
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
    void independentApproverCanReviewPrivateRequestWithoutReceivingAuthoringAccess() {
        Context context = context();
        RequirementContracts.Analysis ready = readyAnalysis();
        when(context.engine().analyze(anyString(), anyString(), any(), any(), anyBoolean(),
                anyBoolean(), anyString()))
                .thenReturn(new RequirementAnalysisEngine.Result(ready, null, null, false));
        when(context.engine().readyForReview(any())).thenReturn(true);

        RequirementContracts.Detail created = AccessContext.callAs(privateOwner(), null,
                () -> context.service().create(create()));
        assertEquals("PRIVATE", context.jdbc().queryForObject(
                "select visibility from forge_ai_requirement_requests where id=?",
                String.class, created.id()));
        RequirementContracts.Detail analyzed = AccessContext.callAs(privateOwner(), null,
                () -> context.service().analyze(created.id(), null, null));
        assertEquals("READY_FOR_REVIEW", analyzed.status());

        List<RequirementContracts.Summary> reviewQueue = AccessContext.callAs(privateReviewer(), null,
                () -> context.service().list(100));
        assertEquals(List.of(created.id()), reviewQueue.stream().map(RequirementContracts.Summary::id).toList());
        RequirementContracts.Detail review = AccessContext.callAs(privateReviewer(), null,
                () -> context.service().get(created.id()));
        assertTrue(review.canApprove());
        assertTrue(review.canReject());
        assertFalse(review.canAnalyze());
        assertFalse(review.canClarify());

        RequirementContracts.Detail approved = AccessContext.callAs(privateReviewer(), null,
                () -> context.service().approve(created.id(),
                        new RequirementContracts.DecisionRequest(2, "Independent private review")));
        assertEquals("APPROVED", approved.status());
        assertEquals("private-checker", approved.approvedBy());
        assertFalse(approved.canApprove());
        assertFalse(approved.canReject());
        assertEquals(created.id(), AccessContext.callAs(privateReviewer(), null,
                () -> context.service().get(created.id()).id()));
        assertTrue(AccessContext.callAs(privateReviewer(), null,
                () -> context.service().list(100)).stream().anyMatch(row -> row.id() == created.id()));

        assertThrows(ApiException.class, () -> AccessContext.callAs(outsider(), null,
                () -> context.service().get(created.id())));
    }

    @Test
    void feedbackCandidateNeedsIndependentStewardAndNeverActivatesRetrieval() {
        Context context = context();
        RequirementContracts.Analysis ready = readyAnalysis();
        when(context.engine().analyze(anyString(), anyString(), any(), any(), anyBoolean(),
                anyBoolean(), anyString()))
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

    @Test
    void hostedAuthorizationEvidenceIsCommittedBeforeModelAnalysisBegins() {
        Context context = context();
        RequirementContracts.Analysis ready = readyAnalysis();
        var selection = new io.forgetdm.ai.AiAssistantService.RequirementModelSelection(
                "groq", "openai/gpt-oss-20b", "HOSTED", true);
        when(context.engine().isHostedProvider("groq")).thenReturn(true);
        when(context.engine().authorizeModelSelection(anyString(), anyString(),
                org.mockito.ArgumentMatchers.eq("groq"),
                org.mockito.ArgumentMatchers.eq("openai/gpt-oss-20b"),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq("MANUAL")))
                .thenReturn(Optional.of(selection));
        when(context.engine().readyForReview(any())).thenReturn(true);
        RequirementContracts.Detail created = AccessContext.callAs(hostedAdmin(), null,
                () -> context.service().create(create()));
        long requestId = created.id();
        when(context.engine().analyze(anyString(), anyString(),
                org.mockito.ArgumentMatchers.eq("groq"),
                org.mockito.ArgumentMatchers.eq("openai/gpt-oss-20b"), anyBoolean(),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq("MANUAL")))
                .thenAnswer(invocation -> {
                    assertEquals(1, context.jdbc().queryForObject(
                            "select count(*) from forge_ai_requirement_events " +
                                    "where request_id=? and event_type='HOSTED_AI_AUTHORIZED'",
                            Integer.class, requestId));
                    String evidence = context.jdbc().queryForObject(
                            "select detail_json from forge_ai_requirement_events " +
                                    "where request_id=? and event_type='HOSTED_AI_AUTHORIZED'",
                            String.class, requestId);
                    assertTrue(evidence.contains("sourceContentHash"));
                    assertFalse(evidence.contains(create().content()));
                    return new RequirementAnalysisEngine.Result(ready, "groq",
                            "openai/gpt-oss-20b", false, "HOSTED", true);
                });

        RequirementContracts.Detail analyzed = AccessContext.callAs(hostedAdmin(), null,
                () -> context.service().analyze(requestId, "groq", "openai/gpt-oss-20b", true,
                        created.activeRevisionNo(), created.activeRevision().sourceHash()));

        assertEquals("HOSTED", analyzed.activeRevision().aiMode());
        assertTrue(analyzed.activeRevision().hostedEgressApproved());
        assertEquals("HOSTED_EGRESS_APPROVED", analyzed.activeRevision().redactionStatus());
    }

    @Test
    void hostedConsentSnapshotMismatchStopsBeforeAuthorizationAndModelPath() {
        Context context = context();
        when(context.engine().isHostedProvider("groq")).thenReturn(true);
        RequirementContracts.Detail created = AccessContext.callAs(hostedAdmin(), null,
                () -> context.service().create(create()));

        ApiException mismatch = assertThrows(ApiException.class, () ->
                AccessContext.callAs(hostedAdmin(), null, () -> context.service().analyze(created.id(),
                        "groq", "openai/gpt-oss-20b", true, created.activeRevisionNo(), "0".repeat(64))));

        assertTrue(mismatch.getMessage().contains("source hash"));
        verify(context.engine(), never()).authorizeModelSelection(anyString(), anyString(), anyString(),
                anyString(), anyBoolean(), anyString());
        verify(context.engine(), never()).analyze(anyString(), anyString(), any(), any(), anyBoolean(),
                anyBoolean(), anyString());
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_events " +
                        "where request_id=? and event_type='HOSTED_AI_AUTHORIZED'",
                Integer.class, created.id()));
    }

    @Test
    void hostedFallbackPersistsSanitizedStageDiagnosticsWithoutProviderContent() {
        Context context = context();
        var selection = new io.forgetdm.ai.AiAssistantService.RequirementModelSelection(
                "groq", "openai/gpt-oss-20b", "HOSTED", true);
        when(context.engine().isHostedProvider("groq")).thenReturn(true);
        when(context.engine().authorizeModelSelection(anyString(), anyString(),
                org.mockito.ArgumentMatchers.eq("groq"),
                org.mockito.ArgumentMatchers.eq("openai/gpt-oss-20b"),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq("MANUAL")))
                .thenReturn(Optional.of(selection));
        when(context.engine().readyForReview(any())).thenReturn(true);
        RequirementContracts.Detail created = AccessContext.callAs(hostedAdmin(), null,
                () -> context.service().create(create()));
        var diagnostic = new RequirementContracts.ModelDiagnostic("PROVIDER_RATE_LIMITED", 429,
                "rate_limit_exceeded", null, "req-safe-429",
                new RequirementContracts.ModelUsage(120L, 0L, 0L, 120L));
        RequirementContracts.Analysis fallback = withTrace(readyAnalysis(), List.of(
                new RequirementContracts.AgentTrace("TEST_DESIGN", "REQUIREMENT_AND_TEST_DESIGNER",
                        "FALLBACK", false, "groq", "openai/gpt-oss-20b", Instant.now(), Instant.now(),
                        "Deterministic fallback", List.of("MODEL_TEST_DESIGN_FALLBACK"), diagnostic)));
        when(context.engine().analyze(anyString(), anyString(),
                org.mockito.ArgumentMatchers.eq("groq"),
                org.mockito.ArgumentMatchers.eq("openai/gpt-oss-20b"), anyBoolean(),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq("MANUAL")))
                .thenReturn(new RequirementAnalysisEngine.Result(fallback, "groq",
                        "openai/gpt-oss-20b", false, "HOSTED", true));

        AccessContext.callAs(hostedAdmin(), null, () -> context.service().analyze(created.id(),
                "groq", "openai/gpt-oss-20b", true,
                created.activeRevisionNo(), created.activeRevision().sourceHash()));

        String event = context.jdbc().queryForObject(
                "select detail_json from forge_ai_requirement_events " +
                        "where request_id=? and event_type='HOSTED_AI_FALLBACK'",
                String.class, created.id());
        String analysis = context.jdbc().queryForObject(
                "select analysis_json from forge_ai_requirement_revisions " +
                        "where request_id=? and revision_no=2", String.class, created.id());
        for (String retained : List.of(event, analysis)) {
            assertTrue(retained.contains("PROVIDER_RATE_LIMITED"));
            assertTrue(retained.contains("req-safe-429"));
            assertTrue(retained.contains("rate_limit_exceeded"));
            assertFalse(retained.contains(create().content()));
            assertFalse(retained.contains("provider-response-secret"));
            assertFalse(retained.contains("api.groq.com"));
        }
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
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V99__agent_requirement_studio.sql"),
                new ClassPathResource("db/migration/V101__requirement_hosted_ai_evidence.sql")).execute(source);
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

    private static RequirementContracts.Analysis withTrace(
            RequirementContracts.Analysis analysis, List<RequirementContracts.AgentTrace> trace) {
        return new RequirementContracts.Analysis(analysis.stories(), analysis.testCases(),
                analysis.dataRequirements(), analysis.entityMatches(), analysis.questions(), analysis.findings(),
                analysis.manifest(), trace, analysis.schemaVersion(), analysis.compilerVersion(), analysis.analyzedAt());
    }

    private static AccessPrincipal owner() {
        return principal(1L, "owner", Set.of("assistant.use"), 10L);
    }
    private static AccessPrincipal privateOwner() {
        return new AccessPrincipal(1L, "private-owner", "private-owner", Set.of("TDM_ARCHITECT"),
                Set.of("assistant.use"), List.of());
    }
    private static AccessPrincipal privateReviewer() {
        return new AccessPrincipal(2L, "private-checker", "private-checker", Set.of("TDM_ARCHITECT"),
                Set.of("assistant.use", "provision.approve"), List.of());
    }
    private static AccessPrincipal hostedAdmin() {
        return new AccessPrincipal(1L, "owner", "owner", Set.of("ADMIN"),
                Set.of("admin.all", "assistant.use"),
                List.of(new AccessControlService.GroupLite(10L, "group-10")));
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
