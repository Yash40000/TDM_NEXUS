package io.forgetdm.ai.requirement;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementAnalysisControllerTest {

    @Test
    void createAndSynchronousAnalyzeReturnTheCompleteServiceDetail() {
        RequirementAnalysisService service = mock(RequirementAnalysisService.class);
        RequirementAnalysisController controller = new RequirementAnalysisController(service);
        RequirementContracts.CreateRequest create = new RequirementContracts.CreateRequest(
                new RequirementContracts.SourceInput("MANUAL", null, null, null, null,
                        null, null, "manual-1"),
                "Customer requirement", "A sufficiently bounded requirement snapshot for testing.", null, null);
        RequirementContracts.Detail created = mock(RequirementContracts.Detail.class);
        RequirementContracts.Detail analyzed = mock(RequirementContracts.Detail.class);
        when(service.create(create)).thenReturn(created);
        when(service.analyze(42L, null, null)).thenReturn(analyzed);

        assertSame(created, controller.create(create));
        assertSame(analyzed, controller.analyze(42L, null));
        verify(service).create(create);
        verify(service).analyze(42L, null, null);
    }

    @Test
    void learningRoutesDelegateOnlyToTheStewardWorkflow() {
        RequirementAnalysisService service = mock(RequirementAnalysisService.class);
        RequirementAnalysisController controller = new RequirementAnalysisController(service);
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
}
