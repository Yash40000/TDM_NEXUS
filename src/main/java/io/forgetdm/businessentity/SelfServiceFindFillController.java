package io.forgetdm.businessentity;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

/** The requester reviews a live test-environment search before reserving or proposing a fill. */
@RestController
@RequestMapping("/api/self-service/find-fill")
public class SelfServiceFindFillController {
    private final SelfServiceFindFillService service;
    private final SelfServiceFindFillInterpreter interpreter;
    public SelfServiceFindFillController(SelfServiceFindFillService service, SelfServiceFindFillInterpreter interpreter) {
        this.service = service; this.interpreter = interpreter;
    }

    @PostMapping("/interpret")
    public ResponseEntity<?> interpret(@RequestBody SelfServiceFindFillInterpreter.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(interpreter.suggest(request));
    }

    @GetMapping("/fields/{entityId}")
    public ResponseEntity<?> fields(@PathVariable Long entityId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.fields(entityId));
    }

    @GetMapping("/index/{entityId}/{environmentId}")
    public ResponseEntity<?> indexStatus(@PathVariable Long entityId, @PathVariable Long environmentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.indexStatus(entityId, environmentId));
    }

    @PostMapping("/index/{entityId}/{environmentId}/refresh")
    public ResponseEntity<?> refreshIndex(@PathVariable Long entityId, @PathVariable Long environmentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.refreshIndex(entityId, environmentId));
    }

    @GetMapping
    public ResponseEntity<?> mine() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.mine());
    }

    @PostMapping("/search")
    public ResponseEntity<?> search(@RequestBody SelfServiceFindFillService.SearchRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.search(request));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(id));
    }

    @PostMapping("/{id}/reserve")
    public ResponseEntity<?> reserve(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.reserve(id));
    }

    @PostMapping("/{id}/release")
    public ResponseEntity<?> release(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.release(id));
    }

    public record ExtendRequest(Integer hours) {}
    @PostMapping("/{id}/extend")
    public ResponseEntity<?> extend(@PathVariable String id, @RequestBody ExtendRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.extend(id, request == null || request.hours() == null ? 0 : request.hours()));
    }

    @GetMapping("/{id}/manifest.csv")
    public ResponseEntity<byte[]> manifest(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text", "csv"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"qa-reservation-" + id + ".csv\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(service.reservationManifest(id));
    }

    @PostMapping("/{id}/generation")
    public ResponseEntity<?> generation(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.proposeGeneration(id));
    }

    @GetMapping("/{id}/adjustment")
    public ResponseEntity<?> adjustment(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.adjustmentForPreview(id));
    }

    @GetMapping("/{id}/candidates/{candidateId}")
    public ResponseEntity<?> candidate(@PathVariable String id, @PathVariable String candidateId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.candidateDetails(id, candidateId));
    }

    @PostMapping("/{id}/adjustment")
    public ResponseEntity<?> requestAdjustment(@PathVariable String id,
            @RequestBody SelfServiceFindFillService.AdjustmentRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.requestAdjustment(id, request));
    }

    @GetMapping("/{id}/top-up")
    public ResponseEntity<?> topUp(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.topUp(id));
    }

    @PostMapping("/{id}/top-up")
    public ResponseEntity<?> planTopUp(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.planTopUp(id));
    }

    @PostMapping("/{id}/top-up/execute")
    public ResponseEntity<?> executeTopUp(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.executeTopUp(id));
    }
}
