package io.forgetdm.discovery;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/discovery/temenos/clones")
public class TemenosCloneLifecycleController {
    private final TemenosCloneLifecycleService service;
    public TemenosCloneLifecycleController(TemenosCloneLifecycleService service){this.service=service;}
    private ResponseEntity<?> response(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
    @GetMapping public ResponseEntity<?> list(@RequestParam String workspaceId){return response(service.list(workspaceId));}
    @PostMapping public ResponseEntity<?> reserve(@RequestBody TemenosCloneLifecycleService.Reserve body){return response(service.reserve(body));}
    @GetMapping("/{id}") public ResponseEntity<?> get(@PathVariable String id){return response(service.get(id));}
    @PostMapping("/{id}/bookmarks") public ResponseEntity<?> bookmark(@PathVariable String id,@RequestBody TemenosCloneLifecycleService.Name body){return response(service.addBookmark(id,body));}
    @PostMapping("/{id}/changes") public ResponseEntity<?> plan(@PathVariable String id,@RequestBody TemenosCloneLifecycleService.Change body){return response(service.planChange(id,body));}
    @PostMapping("/{id}/changes/{operationId}/apply") public ResponseEntity<?> apply(@PathVariable String id,@PathVariable String operationId,@RequestBody TemenosCloneLifecycleService.Confirm body){return response(service.apply(id,operationId,body));}
    @PostMapping("/{id}/changes/{operationId}/reconcile") public ResponseEntity<?> reconcile(@PathVariable String id,@PathVariable String operationId){return response(service.reconcile(id,operationId));}
    @PostMapping("/{id}/release") public ResponseEntity<?> release(@PathVariable String id,@RequestBody TemenosCloneLifecycleService.Confirm body){return response(service.release(id,body));}
}
