package io.forgetdm.virtualization;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/virtualization/oracle-native")
public class OracleNativeController {
    private final OracleNativeService service;
    public OracleNativeController(OracleNativeService service) { this.service = service; }

    /** POST is deliberate: explicit, permission-gated live source inspection, not background polling. */
    @PostMapping("/sources/{id}/inspect")
    public OracleNativeService.Readiness inspect(@PathVariable Long id) { return service.inspect(id); }

    @PostMapping("/plans")
    public OracleNativeService.Plan plan(@RequestBody OracleNativeService.PlanRequest body) { return service.plan(body); }
}
