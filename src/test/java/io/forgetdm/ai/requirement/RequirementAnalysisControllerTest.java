package io.forgetdm.ai.requirement;

import org.junit.jupiter.api.Test;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementAnalysisControllerTest {

    @Test
    void createAndSynchronousAnalyzeReturnTheCompleteServiceDetail() {
        RequirementAnalysisService service = mock(RequirementAnalysisService.class);
        RequirementAnalysisController controller = new RequirementAnalysisController(
                service, mock(RequirementFulfillmentService.class));
        RequirementContracts.CreateRequest create = new RequirementContracts.CreateRequest(
                new RequirementContracts.SourceInput("MANUAL", null, null, null, null,
                        null, null, "manual-1"),
                "Customer requirement", "A sufficiently bounded requirement snapshot for testing.", null, null);
        RequirementContracts.Detail created = mock(RequirementContracts.Detail.class);
        RequirementContracts.Detail analyzed = mock(RequirementContracts.Detail.class);
        when(service.create(create)).thenReturn(created);
        when(service.analyze(42L, null, null, false, null, null)).thenReturn(analyzed);

        assertSame(created, controller.create(create));
        assertSame(analyzed, controller.analyze(42L, null));
        verify(service).create(create);
        verify(service).analyze(42L, null, null, false, null, null);
    }

    @Test
    void learningRoutesDelegateOnlyToTheStewardWorkflow() {
        RequirementAnalysisService service = mock(RequirementAnalysisService.class);
        RequirementAnalysisController controller = new RequirementAnalysisController(
                service, mock(RequirementFulfillmentService.class));
        RequirementContracts.LearningCandidate candidate = mock(RequirementContracts.LearningCandidate.class);
        RequirementContracts.LearningDecisionRequest decision = new RequirementContracts.LearningDecisionRequest(
                "Reviewed evidence", true, "golden-v1", "a".repeat(64), 90, null);
        when(service.learningCandidates("PENDING", 20)).thenReturn(List.of(candidate));
        when(service.promote(7L, decision)).thenReturn(candidate);

        assertSame(candidate, controller.learningCandidates("PENDING", 20).get(0));
        assertSame(candidate, controller.promote(7L, decision));
        verify(service).learningCandidates("PENDING", 20);
        verify(service).promote(7L, decision);
    }

    @Test
    void hostedAnalyzeDelegatesConsentBoundRevisionAndSourceHash() {
        RequirementAnalysisService service = mock(RequirementAnalysisService.class);
        RequirementAnalysisController controller = new RequirementAnalysisController(
                service, mock(RequirementFulfillmentService.class));
        RequirementContracts.Detail analyzed = mock(RequirementContracts.Detail.class);
        String sourceHash = "a".repeat(64);
        RequirementContracts.AnalyzeRequest request = new RequirementContracts.AnalyzeRequest(
                "groq", "openai/gpt-oss-20b", true, 7, sourceHash);
        when(service.analyze(42L, "groq", "openai/gpt-oss-20b", true, 7, sourceHash))
                .thenReturn(analyzed);

        assertSame(analyzed, controller.analyze(42L, request));
        verify(service).analyze(42L, "groq", "openai/gpt-oss-20b", true, 7, sourceHash);
    }

    @Test
    void fulfillmentMetadataResponsesAreNeverCacheable() {
        RequirementAnalysisService service = mock(RequirementAnalysisService.class);
        RequirementFulfillmentService fulfillments = mock(RequirementFulfillmentService.class);
        RequirementAnalysisController controller = new RequirementAnalysisController(service, fulfillments);
        RequirementContracts.Fulfillment fulfillment = mock(RequirementContracts.Fulfillment.class);
        Map<String, Object> artifacts = Map.of("items", List.of());
        when(fulfillments.list(42L)).thenReturn(List.of(fulfillment));
        when(fulfillments.get(42L, 9L)).thenReturn(fulfillment);
        when(fulfillments.artifacts(42L, 9L)).thenReturn(artifacts);

        ResponseEntity<List<RequirementContracts.Fulfillment>> list = controller.fulfillments(42L);
        ResponseEntity<RequirementContracts.Fulfillment> detail = controller.fulfillment(42L, 9L);
        ResponseEntity<Map<String, Object>> artifactMetadata = controller.fulfillmentArtifacts(42L, 9L);

        String noStore = CacheControl.noStore().getHeaderValue();
        assertEquals(noStore, list.getHeaders().getCacheControl());
        assertEquals(noStore, detail.getHeaders().getCacheControl());
        assertEquals(noStore, artifactMetadata.getHeaders().getCacheControl());
        assertSame(fulfillment, detail.getBody());
        assertSame(artifacts, artifactMetadata.getBody());
    }
}
