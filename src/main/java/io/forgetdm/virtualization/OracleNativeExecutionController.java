package io.forgetdm.virtualization;

import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/virtualization/oracle-native/execution")
public class OracleNativeExecutionController {
    private final OracleNativeExecutionService service;
    public OracleNativeExecutionController(OracleNativeExecutionService service) { this.service = service; }
    @GetMapping("/configuration") public Map<String, Object> configuration() { return service.configuration(); }
    @GetMapping("/runs") public List<Map<String, Object>> list() { return service.list(); }
    @GetMapping("/runs/{id}") public Map<String, Object> get(@PathVariable String id) { return service.get(id); }
    @PostMapping("/previews") public Map<String, Object> preview(@RequestBody OracleNativeExecutionService.PreviewRequest body) { return service.preview(body); }
    @PostMapping("/lifecycle-previews") public Map<String, Object> lifecycle(@RequestBody OracleNativeExecutionService.LifecycleRequest body) { return service.lifecyclePreview(body); }
    @PostMapping("/runs/{id}/execute") public Map<String, Object> execute(@PathVariable String id, @RequestBody OracleNativeExecutionService.Confirmation body) { return service.execute(id, body); }
    @PostMapping("/runs/{id}/release") public Map<String, Object> release(@PathVariable String id, @RequestBody OracleNativeExecutionService.ReleaseRequest body) { return service.release(id, body); }
    @PostMapping("/runs/{id}/reconcile") public Map<String, Object> reconcile(@PathVariable String id) { return service.reconcile(id); }
}
