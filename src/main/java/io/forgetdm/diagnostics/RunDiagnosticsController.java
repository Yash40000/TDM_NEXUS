package io.forgetdm.diagnostics;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/diagnostics")
public class RunDiagnosticsController {
    private final RunDiagnostics logs;
    public RunDiagnosticsController(RunDiagnostics logs) { this.logs = logs; }
    private ResponseEntity<?> result(Object body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
    @GetMapping("/overview") public ResponseEntity<?> overview(@RequestParam(defaultValue="7") int days,
            @RequestParam(required=false) String module, @RequestParam(required=false) String q,
            @RequestParam(defaultValue="ALL") String category, @RequestParam(defaultValue="0") int offset) {
        return result(logs.overview(days, module, q, category, offset));
    }
    @GetMapping("/runs") public ResponseEntity<?> runs(@RequestParam(required=false) String module, @RequestParam(defaultValue="0") int offset) { return result(logs.list(module, offset)); }
    @GetMapping("/runs/{id}/events") public ResponseEntity<?> events(@PathVariable String id, @RequestParam(defaultValue="0") long after,
            @RequestParam(required=false) String level, @RequestParam(required=false) String q) { return result(logs.events(id, after, level, q)); }
    public record Settings(String level, int minutes) {}
    @PutMapping("/runs/{id}/settings") public ResponseEntity<?> settings(@PathVariable String id, @RequestBody Settings settings) { return result(logs.configure(id, settings.level(), settings.minutes())); }
}
