package io.forgetdm.demo.bank;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.util.*;

@RestController @ConditionalOnProperty(name="lab.mode",havingValue="bank")
public class LegacyBatchController {
    private final LegacyBatchService service;
    public LegacyBatchController(LegacyBatchService service){this.service=service;}
    @GetMapping("/api/mainframe/batches")public List<Map<String,Object>> list()throws Exception{return service.list();}
    @PostMapping("/api/mainframe/batches")public Map<String,Object> prepare(@RequestBody LegacyBatchService.Prepare body)throws Exception{return service.prepare(body);}
    @GetMapping("/api/mainframe/batches/{id}")public Map<String,Object> detail(@PathVariable String id)throws Exception{return service.detail(id);}
    @PostMapping("/api/mainframe/batches/{id}/process")public Map<String,Object> process(@PathVariable String id,@RequestBody Map<String,Boolean> body)throws Exception{if(!Boolean.TRUE.equals(body.get("confirmed")))throw new ApiErrors.Problem(400,"Confirm processing fictional QA transactions");return service.process(id);}
    @GetMapping("/api/mainframe/batches/{id}/files/{name}")public ResponseEntity<byte[]> file(@PathVariable String id,@PathVariable String name)throws Exception{return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).header("Content-Disposition","attachment; filename=\""+name.replaceAll("[^A-Za-z0-9.-]","")+"\"").body(service.file(id,name));}
}
