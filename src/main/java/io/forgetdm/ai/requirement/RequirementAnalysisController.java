package io.forgetdm.ai.requirement;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Review-only Requirement Studio API. No endpoint in this controller executes test data. */
@RestController
@RequestMapping("/api/agent/requirements")
public class RequirementAnalysisController {
    private final RequirementAnalysisService service;

    public RequirementAnalysisController(RequirementAnalysisService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RequirementContracts.Detail create(@RequestBody RequirementContracts.CreateRequest request) {
        return service.create(request);
    }

    @GetMapping
    public List<RequirementContracts.Summary> list(@RequestParam(defaultValue = "100") int limit) {
        return service.list(limit);
    }

    @GetMapping("/{id}")
    public RequirementContracts.Detail detail(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping("/{id}/analyze")
    public RequirementContracts.Detail analyze(@PathVariable long id,
                                               @RequestBody(required = false) RequirementContracts.AnalyzeRequest request) {
        return service.analyze(id, request == null ? null : request.aiProvider(),
                request == null ? null : request.aiModel());
    }

    @PostMapping("/{id}/clarify")
    public RequirementContracts.Detail clarify(@PathVariable long id,
                                               @RequestBody RequirementContracts.ClarificationRequest request) {
        return service.clarify(id, request);
    }

    @PostMapping("/{id}/approve")
    public RequirementContracts.Detail approve(@PathVariable long id,
                                               @RequestBody RequirementContracts.DecisionRequest request) {
        return service.approve(id, request);
    }

    @PostMapping("/{id}/reject")
    public RequirementContracts.Detail reject(@PathVariable long id,
                                              @RequestBody RequirementContracts.DecisionRequest request) {
        return service.reject(id, request);
    }

    @PostMapping("/{id}/feedback")
    public RequirementContracts.Detail feedback(@PathVariable long id,
                                                @RequestBody RequirementContracts.FeedbackRequest request) {
        return service.feedback(id, request);
    }

    @GetMapping("/learning-candidates")
    public List<RequirementContracts.LearningCandidate> learningCandidates(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "100") int limit) {
        return service.learningCandidates(status, limit);
    }

    @PostMapping("/learning-candidates/{candidateId}/promote")
    public RequirementContracts.LearningCandidate promote(
            @PathVariable long candidateId,
            @RequestBody RequirementContracts.LearningDecisionRequest request) {
        return service.promote(candidateId, request);
    }

    @PostMapping("/learning-candidates/{candidateId}/reject")
    public RequirementContracts.LearningCandidate rejectCandidate(
            @PathVariable long candidateId,
            @RequestBody RequirementContracts.LearningDecisionRequest request) {
        return service.rejectCandidate(candidateId, request);
    }
}
