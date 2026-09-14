package io.forgetdm.businessentity;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/entity-architectures/{entityId}/ai-design")
public class EntityAiDesignController {
    private final EntityAiDesignService service;
    public EntityAiDesignController(EntityAiDesignService service) {this.service=service;}
    @GetMapping("/models")
    public java.util.List<EntityAiDesignService.ModelOption> models(@PathVariable Long entityId) {return service.modelOptions(entityId);}
    @PostMapping("/preview")
    public EntityAiDesignService.Response preview(@PathVariable Long entityId,@RequestBody EntityAiDesignService.Request request) {return service.propose(entityId,request);}
}
