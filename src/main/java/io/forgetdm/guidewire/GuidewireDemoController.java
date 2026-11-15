package io.forgetdm.guidewire;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.List;

@RestController
@RequestMapping("/api/demo/guidewire")
public class GuidewireDemoController {
    private final GuidewireDemoService service;
    public GuidewireDemoController(GuidewireDemoService service) { this.service = service; }

    @GetMapping("/manifest")
    public ResponseEntity<Map<String, Object>> manifest() { return response(service.manifest()); }
    @PostMapping("/install")
    public ResponseEntity<Map<String, Object>> install() { return response(service.install()); }
    @PostMapping("/reset-qa")
    public ResponseEntity<Map<String, Object>> resetQa() { return response(service.resetQa()); }
    @GetMapping("/cases/{code}")
    public ResponseEntity<Map<String, Object>> caseData(@PathVariable String code,
            @RequestParam(defaultValue = "SOURCE") String scope) { return response(service.caseData(code, scope)); }
    @GetMapping("/qa-customers")
    public ResponseEntity<List<Map<String, Object>>> qaCustomers(@RequestParam(defaultValue = "") String q) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.qaCustomers(q));
    }
    @GetMapping("/qa-customers/{customerId}")
    public ResponseEntity<Map<String, Object>> qaCustomer(@PathVariable String customerId) {
        return response(service.qaCustomer(customerId));
    }
    @GetMapping("/cases/{code}/applications/{application}")
    public ResponseEntity<Map<String, Object>> applicationData(@PathVariable String code,
            @PathVariable String application, @RequestParam(defaultValue = "SOURCE") String scope) {
        return response(service.applicationData(code, scope, application));
    }
    @GetMapping("/cases/{code}/compare")
    public ResponseEntity<Map<String, Object>> compare(@PathVariable String code) { return response(service.compare(code)); }
    @GetMapping("/cases/{code}/reservation-selection")
    public ResponseEntity<Map<String, Object>> reservationSelection(@PathVariable String code) {
        return response(service.reservationSelection(code));
    }
    private static ResponseEntity<Map<String, Object>> response(Map<String, Object> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
