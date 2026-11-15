package io.forgetdm.apiflow;

import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/api-flows/demo/architecture")
public class ArchitectureFlowDemoController {
    private final ArchitectureFlowDemoInstaller installer;
    private final ArchitectureFindFillDemoInstaller findFill;
    public ArchitectureFlowDemoController(ArchitectureFlowDemoInstaller installer,
            ArchitectureFindFillDemoInstaller findFill) { this.installer=installer; this.findFill=findFill; }
    @PostMapping public Map<String,Object> install() { return installer.install(); }
    @PostMapping("/agent") public Map<String,Object> installAgent() { return installer.installAgentDemo(); }
    @PostMapping("/find-fill") public Map<String,Object> installFindFill() { return findFill.install(); }
}
