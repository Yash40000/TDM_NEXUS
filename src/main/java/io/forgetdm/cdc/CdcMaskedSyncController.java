package io.forgetdm.cdc;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api/cdc/masked-syncs")
public class CdcMaskedSyncController {
    private final CdcMaskedSyncService service;
    public CdcMaskedSyncController(CdcMaskedSyncService service){this.service=service;}
    @GetMapping public List<Map<String,Object>> list(@RequestParam long sourceId){return service.list(sourceId);}
    @PostMapping("/preview") public Map<String,Object> preview(@RequestBody CdcMaskedSyncService.Request r){return service.preview(r);}
    @PostMapping public Map<String,Object> create(@RequestBody CdcMaskedSyncService.Request r){return service.create(r);}
    @GetMapping("/{id}") public Map<String,Object> detail(@PathVariable String id){return service.detail(id);}
    @GetMapping("/{id}/runs") public List<Map<String,Object>> runs(@PathVariable String id){return service.history(id);}
    @PostMapping("/{id}/{action}") public Map<String,Object> action(@PathVariable String id,@PathVariable String action){return service.action(id,action);}
}
