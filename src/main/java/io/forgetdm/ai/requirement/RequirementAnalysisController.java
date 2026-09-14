package io.forgetdm.ai.requirement;

import io.forgetdm.ai.AiAssistantService;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.nio.charset.StandardCharsets;

/** Requirement Studio analysis, approval, and governed approved-revision fulfillment API. */
@RestController
@RequestMapping("/api/agent/requirements")
public class RequirementAnalysisController {
    private final RequirementAnalysisService service;
    private final RequirementFulfillmentService fulfillments;

    public RequirementAnalysisController(RequirementAnalysisService service,
                                         RequirementFulfillmentService fulfillments) {
        this.service = service;
        this.fulfillments = fulfillments;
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

    @GetMapping("/ai-options")
    public AiAssistantService.RequirementAiCatalog aiOptions() {
        return service.aiOptions();
    }

    @GetMapping("/{id}")
    public RequirementContracts.Detail detail(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping("/{id}/analyze")
    public RequirementContracts.Detail analyze(@PathVariable long id,
                                               @RequestBody(required = false) RequirementContracts.AnalyzeRequest request) {
        return service.analyze(id, request == null ? null : request.aiProvider(),
                request == null ? null : request.aiModel(),
                request != null && Boolean.TRUE.equals(request.hostedEgressApproved()),
                request == null ? null : request.expectedRevisionNo(),
                request == null ? null : request.expectedSourceContentHash());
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

    @GetMapping("/{id}/fulfillments")
    public ResponseEntity<List<RequirementContracts.Fulfillment>> fulfillments(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(fulfillments.list(id));
    }

    @PostMapping("/{id}/fulfillments")
    public ResponseEntity<RequirementContracts.Fulfillment> createFulfillment(
            @PathVariable long id,
            @RequestBody RequirementContracts.FulfillmentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(fulfillments.create(id, request));
    }

    @GetMapping("/{id}/fulfillments/{fulfillmentId}")
    public ResponseEntity<RequirementContracts.Fulfillment> fulfillment(@PathVariable long id,
                                                                        @PathVariable long fulfillmentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(fulfillments.get(id, fulfillmentId));
    }

    @PostMapping("/{id}/fulfillments/{fulfillmentId}/launch")
    public ResponseEntity<RequirementContracts.Fulfillment> launchFulfillment(@PathVariable long id,
                                                                              @PathVariable long fulfillmentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(fulfillments.launch(id, fulfillmentId));
    }

    @GetMapping("/{id}/fulfillments/{fulfillmentId}/artifacts")
    public ResponseEntity<java.util.Map<String, Object>> fulfillmentArtifacts(@PathVariable long id,
                                                                              @PathVariable long fulfillmentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(fulfillments.artifacts(id, fulfillmentId));
    }

    @GetMapping("/{id}/fulfillments/{fulfillmentId}/artifacts/{artifactId}/download")
    public ResponseEntity<StreamingResponseBody> downloadFulfillmentArtifact(
            @PathVariable long id, @PathVariable long fulfillmentId, @PathVariable long artifactId) {
        io.forgetdm.businessentity.BusinessEntityExecutionOutputService.Download file =
                fulfillments.download(id, fulfillmentId, artifactId);
        StreamingResponseBody body = output -> {
            try (var input = file.stream()) { input.transferTo(output); }
        };
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(file.filename(), StandardCharsets.UTF_8)
                                .build().toString())
                .contentLength(file.sizeBytes())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(body);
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
