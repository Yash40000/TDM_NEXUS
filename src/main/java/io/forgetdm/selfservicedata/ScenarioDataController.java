package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/self-service/data-specs")
public class ScenarioDataController {
    private final ScenarioDataService service;
    private final ScenarioDataSetup setup;
    public ScenarioDataController(ScenarioDataService service, ScenarioDataSetup setup) { this.service = service; this.setup = setup; }
    public record Confirmation(boolean confirmed) {}
    @GetMapping("/setup-flows") public ResponseEntity<?> setupFlows() { return noStore(setup.options()); }
    @GetMapping("/{id}/runs/{runId}") public ResponseEntity<?> receipt(@PathVariable String id, @PathVariable String runId) { return noStore(service.receipt(id, runId)); }
    @GetMapping("/{id}/runs/{runId}/download")
    public ResponseEntity<byte[]> download(@PathVariable String id, @PathVariable String runId,
                                           @RequestParam(defaultValue = "json") String format) {
        String selected = format.toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("json", "csv", "xlsx").contains(selected))
            throw io.forgetdm.common.ApiException.bad("Choose JSON, CSV or XLSX");
        byte[] body = ScenarioDataExport.render(service.receipt(id, runId), selected);
        MediaType type = switch (selected) {
            case "csv" -> new MediaType("text", "csv");
            case "xlsx" -> MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            default -> MediaType.APPLICATION_JSON;
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"generated-" + runId + "." + selected + "\"")
                .header("X-Content-Type-Options", "nosniff").body(body);
    }
    @PostMapping("/{id}/runs/{runId}/setup") public ResponseEntity<?> setup(@PathVariable String id, @PathVariable String runId, @RequestBody Confirmation request) { return noStore(setup.prepare(id, runId, request.confirmed())); }
    @GetMapping("/{id}/runs/{runId}/setup") public ResponseEntity<?> setupStatus(@PathVariable String id, @PathVariable String runId) { return noStore(setup.status(id, runId)); }
    @PostMapping("/{id}/runs/{runId}/setup/launch") public ResponseEntity<?> launchSetup(@PathVariable String id, @PathVariable String runId, @RequestBody Confirmation request) { return noStore(setup.launch(id, runId, request.confirmed())); }
    @GetMapping public ResponseEntity<?> list() { return noStore(service.list()); }
    @GetMapping("/catalog") public ResponseEntity<?> catalog() { return noStore(service.catalog()); }
    @GetMapping("/models") public ResponseEntity<?> models() { return noStore(service.models()); }
    @PostMapping("/analyze") public ResponseEntity<?> analyze(@RequestBody ScenarioDataService.Analysis request) { return noStore(service.analyze(request)); }
    @PostMapping("/discover") public ResponseEntity<?> discover(@RequestBody ScenarioDataDiscovery.Request request) { return noStore(service.discover(request)); }
    @PostMapping("/import-contract") public ResponseEntity<?> importContract(@RequestBody ScenarioDataContracts.Import request) { return noStore(service.importContract(request)); }
    @PostMapping("/decompose") public ResponseEntity<?> decompose(@RequestBody ScenarioDataService.Analysis request) { return noStore(service.decompose(request)); }
    @PostMapping("/batch") public ResponseEntity<?> batch(@RequestBody java.util.List<ScenarioDataService.BatchCase> request) { return noStore(service.batch(request)); }
    @PostMapping("/preview") public ResponseEntity<?> preview(@RequestBody JsonNode plan) { return noStore(service.preview(plan)); }
    @PostMapping public ResponseEntity<?> save(@RequestBody ScenarioDataService.Save request) { return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(service.save(request)); }
    @GetMapping("/{id}") public ResponseEntity<?> get(@PathVariable String id) { return noStore(service.get(id)); }
    @PostMapping("/{id}/runs") public ResponseEntity<?> run(@PathVariable String id, @RequestBody ScenarioDataService.Run request) { return noStore(service.run(id, request)); }
    private ResponseEntity<?> noStore(Object value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
}
