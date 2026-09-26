package io.forgetdm.dashboard;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Executive overview for the home dashboard (dashboard.read; sections gated by module permissions). */
@RestController
@RequestMapping("/api/dashboard")
public class ExecutiveDashboardController {
    private final ExecutiveDashboardService service;

    public ExecutiveDashboardController(ExecutiveDashboardService service) {
        this.service = service;
    }

    @GetMapping("/executive")
    public Map<String, Object> executive(@RequestParam(defaultValue = "6") int months) {
        return service.overview(months);
    }
}
