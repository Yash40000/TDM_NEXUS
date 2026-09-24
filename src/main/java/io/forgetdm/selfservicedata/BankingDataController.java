package io.forgetdm.selfservicedata;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/self-service/banking-data/runs")
public class BankingDataController {
    private final BankingDataService service;
    public BankingDataController(BankingDataService service){this.service=service;}
    @GetMapping public ResponseEntity<?> list(){return noStore(service.list());}
    @PostMapping public ResponseEntity<?> create(@RequestBody BankingDataService.Request request){return noStore(service.create(request));}
    @GetMapping("/{id}") public ResponseEntity<?> get(@PathVariable String id){return noStore(service.get(id));}
    @GetMapping("/{id}/download") public ResponseEntity<String> download(@PathVariable String id){
        String output=service.download(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("application/json;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("banking-"+id+".json").build().toString()).body(output);
    }
    private ResponseEntity<?> noStore(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
