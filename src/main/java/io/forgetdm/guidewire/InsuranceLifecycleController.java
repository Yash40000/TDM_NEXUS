package io.forgetdm.guidewire;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import static io.forgetdm.guidewire.InsuranceLifecycleEngine.Run;

@RestController
@RequestMapping("/api/demo/guidewire/lifecycle")
public class InsuranceLifecycleController {
    private final InsuranceLifecycleService service;

    public InsuranceLifecycleController(InsuranceLifecycleService service) { this.service = service; }

    @GetMapping("/scenarios")
    public ResponseEntity<Map<String, Object>> scenarios() { return response(service.catalog()); }

    @PostMapping("/install")
    public ResponseEntity<Map<String, Object>> install() { return response(service.install()); }

    @GetMapping("/runs")
    public ResponseEntity<List<Map<String, Object>>> history() { return noStore(service.history()); }

    @PostMapping("/runs")
    public ResponseEntity<Run> prepare(@RequestBody PrepareRequest request) {
        return noStore(service.prepare(request == null ? null : request.scenarioCode()));
    }

    @PostMapping("/runs/all")
    public ResponseEntity<Map<String, Object>> runCatalog() { return response(service.runCatalog()); }

    @GetMapping("/runs/{id}")
    public ResponseEntity<Run> run(@PathVariable String id) { return noStore(service.run(id)); }

    @PostMapping("/runs/{id}/execute")
    public ResponseEntity<Run> execute(@PathVariable String id) { return noStore(service.execute(id)); }

    @PostMapping("/runs/{id}/continue")
    public ResponseEntity<Run> continueFrom(@PathVariable String id, @RequestBody PrepareRequest request) {
        return noStore(service.continueFrom(id, request == null ? null : request.scenarioCode()));
    }

    public record PrepareRequest(String scenarioCode) {}

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
    private static ResponseEntity<Map<String, Object>> response(Map<String, Object> body) {
        return noStore(body);
    }
}
