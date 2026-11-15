package io.forgetdm.unstructured;

import io.forgetdm.audit.AuditService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/unstructured")
public class UnstructuredMaskingController {
    private final UnstructuredMaskingService service;
    private final FileColumnDiscoveryService fileDiscovery;
    private final FileRuleReviewService reviews;
    private final AuditService audit;
    public UnstructuredMaskingController(UnstructuredMaskingService service, FileColumnDiscoveryService fileDiscovery,
                                         FileRuleReviewService reviews,
                                         AuditService audit) {
        this.service = service;
        this.fileDiscovery = fileDiscovery;
        this.reviews = reviews;
        this.audit = audit;
    }

    @GetMapping("/capabilities") public Map<String, Object> capabilities() { return service.capabilities(); }
    @GetMapping("/profiles") public List<UnstructuredProfileEntity> profiles() { return service.listProfiles(); }
    @GetMapping("/profiles/{id}") public UnstructuredProfileEntity profile(@PathVariable Long id) { return service.getProfile(id); }
    @PostMapping("/profiles") public UnstructuredProfileEntity saveProfile(@RequestBody UnstructuredProfileEntity body) { return service.saveProfile(body); }
    @DeleteMapping("/profiles/{id}") public void deleteProfile(@PathVariable Long id) { service.deleteProfile(id); }

    public record PreviewRequest(Long profileId, String text, String seed) {}
    @PostMapping("/preview") public Map<String, Object> preview(@RequestBody PreviewRequest request) {
        return service.preview(request.profileId(), request.text(), request.seed());
    }

    /** Classify a CSV/TSV/Excel file's columns like table discovery; the file is sampled, not stored. */
    @PostMapping(value = "/scan", consumes = "multipart/form-data")
    public FileColumnDiscoveryService.ScanResult scan(@RequestPart("file") MultipartFile file) {
        return fileDiscovery.scan(file);
    }

    /** Save approved columns and their masking functions as an active, column-exact masking profile. */
    @PostMapping("/scan/profile")
    public UnstructuredProfileEntity saveApprovedColumns(@RequestBody FileColumnDiscoveryService.ApprovalRequest request) {
        return fileDiscovery.saveApproved(request);
    }

    @PostMapping(value = "/reviews", consumes = "multipart/form-data")
    public FileRuleReviewService.ReviewView review(@RequestPart("file") MultipartFile file, @RequestParam Long profileId) {
        return reviews.inspect(profileId, file);
    }

    @PostMapping(value = "/jobs", consumes = "multipart/form-data")
    @Transactional
    public UnstructuredJobEntity start(@RequestPart("file") MultipartFile file,
                                       @RequestParam Long profileId,
                                       @RequestParam String reviewId,
                                       @RequestParam String approvedRules,
                                       @RequestParam(required = false) String seed) {
        reviews.consume(reviewId, profileId, file, approvedRules);
        UnstructuredJobEntity job = service.start(profileId, file, seed);
        reviews.bindJob(reviewId, job.getId());
        return job;
    }
    @GetMapping("/jobs") public List<UnstructuredJobEntity> jobs() { return service.listJobs(); }
    @GetMapping("/jobs/{id}") public UnstructuredJobEntity job(@PathVariable Long id) { return service.getJob(id); }
    @PostMapping("/jobs/{id}/cancel") public UnstructuredJobEntity cancel(@PathVariable Long id) { return service.cancel(id); }
    @DeleteMapping("/jobs/{id}") public void deleteJob(@PathVariable Long id) { service.deleteJob(id); }

    @GetMapping("/jobs/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable Long id) {
        UnstructuredMaskingService.Download file = service.output(id);
        audit.record(null, "UNSTRUCTURED_OUTPUT_EXPORTED", "MASKING", "unstructured-job",
                String.valueOf(id), file.filename(), "SUCCESS", "Masked file download prepared",
                "{\"format\":\"file\"}");
        StreamingResponseBody body = output -> { try (var in = file.stream()) { in.transferTo(output); } };
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + file.filename().replace("\"", "") + "\"")
                .contentType(MediaType.parseMediaType(file.contentType())).body(body);
    }
}
