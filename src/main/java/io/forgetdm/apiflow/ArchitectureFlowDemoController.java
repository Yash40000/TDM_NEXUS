package io.forgetdm.apiflow;

import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/api-flows/demo/architecture")
public class ArchitectureFlowDemoController {
    private final ArchitectureFlowDemoInstaller installer;
    public ArchitectureFlowDemoController(ArchitectureFlowDemoInstaller installer) { this.installer=installer; }
    @PostMapping public Map<String,Object> install() { return installer.install(); }
    @PostMapping("/agent") public Map<String,Object> installAgent() { return installer.installAgentDemo(); }
}
