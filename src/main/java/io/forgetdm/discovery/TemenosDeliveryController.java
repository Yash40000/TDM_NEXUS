package io.forgetdm.discovery;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/discovery/temenos/deliveries")
public class TemenosDeliveryController {
    private final TemenosDeliveryService service;
    public TemenosDeliveryController(TemenosDeliveryService service) { this.service = service; }
    private ResponseEntity<?> response(Object value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
    @GetMapping public ResponseEntity<?> list(@RequestParam String executionId) { return response(service.list(executionId)); }
    @PostMapping public ResponseEntity<?> plan(@RequestBody TemenosDeliveryService.Request request) { return response(service.plan(request)); }
    @PostMapping("/{id}/load") public ResponseEntity<?> load(@PathVariable String id, @RequestBody TemenosDeliveryService.Confirmation request) { return response(service.load(id, request)); }
    @PostMapping("/{id}/reconcile") public ResponseEntity<?> reconcile(@PathVariable String id) { return response(service.reconcile(id)); }
}
