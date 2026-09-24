package io.forgetdm.discovery;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/discovery/temenos/workspaces")
public class TemenosWorkspaceController {
    private final TemenosWorkspaceService service;
    public TemenosWorkspaceController(TemenosWorkspaceService service){this.service=service;}
    private ResponseEntity<?> result(Object result){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);}
    @GetMapping public ResponseEntity<?> list(){return result(service.list());}
    @GetMapping("/capabilities") public ResponseEntity<?> capabilities(){return result(service.capabilities());}
    @PostMapping public ResponseEntity<?> save(@RequestBody TemenosWorkspaceService.Save request){return result(service.save(request));}
    @PostMapping("/inspect") public ResponseEntity<?> inspect(@RequestBody TemenosWorkspaceService.Inspect request){return result(service.inspect(request));}
    @PostMapping("/install-demo") public ResponseEntity<?> install(@RequestBody TemenosWorkspaceService.Install request){return result(service.install(request));}
    @PostMapping("/{id}/extract") public ResponseEntity<?> run(@PathVariable String id){return result(service.run(id));}
}
