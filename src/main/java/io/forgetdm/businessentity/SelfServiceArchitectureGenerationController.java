package io.forgetdm.businessentity;

import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/self-service/architecture-generation")
public class SelfServiceArchitectureGenerationController {
    private final SelfServiceArchitectureGenerationService service;
    public SelfServiceArchitectureGenerationController(SelfServiceArchitectureGenerationService service) {
        this.service = service;
    }
    @GetMapping("/architectures")
    public List<EntityArchitectureService.ArchitectureSummary> architectures() { return service.candidates(); }
    @GetMapping("/targets")
    public List<SelfServiceArchitectureGenerationService.TargetOption> targets() { return service.targetOptions(); }
    @GetMapping("/generators")
    public List<EntityRuleCatalogService.Item> generators() { return service.generatorOptions(); }
    @GetMapping
    public List<SelfServiceArchitectureGenerationService.Design> mine() { return service.mine(); }
    @PostMapping("/preview")
    public SelfServiceArchitectureGenerationService.Design preview(
            @RequestBody SelfServiceArchitectureGenerationService.PreviewRequest request) {
        return service.preview(request);
    }
    @GetMapping("/{id}")
    public SelfServiceArchitectureGenerationService.Design get(@PathVariable String id) { return service.get(id); }
    @PostMapping("/{id}/review")
    public SelfServiceArchitectureGenerationService.Design review(@PathVariable String id,
            @RequestBody SelfServiceArchitectureGenerationService.ReviewRequest request) {
        return service.review(id, request);
    }
    @PostMapping("/{id}/launch")
    public SelfServiceArchitectureGenerationService.Design launch(@PathVariable String id) { return service.launch(id); }
    @GetMapping("/{id}/status")
    public Map<String, Object> status(@PathVariable String id) { return service.status(id); }
}
