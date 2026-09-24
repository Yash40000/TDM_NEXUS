package io.forgetdm.discovery;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/discovery/temenos/executions")
public class TemenosExecutionController {
    private final TemenosExecutionService service;
    public TemenosExecutionController(TemenosExecutionService service) { this.service = service; }
    private ResponseEntity<?> result(Object value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
    @PostMapping public ResponseEntity<?> create(@RequestBody TemenosExecutionService.Create request) { return result(service.create(request)); }
    @GetMapping public ResponseEntity<?> list(@RequestParam(required = false) String workspaceId) { return result(service.list(workspaceId)); }
    @GetMapping("/{id}") public ResponseEntity<?> get(@PathVariable String id) { return result(service.get(id)); }
    @GetMapping("/{id}/records") public ResponseEntity<?> records(@PathVariable String id, @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "100") int limit) { return result(service.records(id, offset, limit)); }
    @PostMapping("/{id}/cancel") public ResponseEntity<?> cancel(@PathVariable String id) { return result(service.cancel(id)); }
    @PostMapping("/{id}/retry") public ResponseEntity<?> retry(@PathVariable String id) { return result(service.retry(id)); }
    @PostMapping("/{id}/recover-staging") public ResponseEntity<?> recoverStaging(@PathVariable String id) { return result(service.recoverStaging(id)); }
    @GetMapping("/{id}/download") public ResponseEntity<?> download(@PathVariable String id) {
        var snapshot = service.loadSnapshot(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"temenos-masked-export.json\"")
                .body(snapshot.result());
    }
}
