package io.forgetdm.demo.bank;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import java.util.*;

@RestController @ConditionalOnProperty(name="lab.mode",havingValue="studio")
public class LegacyDemoController {
    public record Request(String requestId,String scenario){}
    private final DemoStudio studio;private final RestClient bank;private final String bankUrl;
    public LegacyDemoController(DemoStudio studio,@Value("${lab.bank-url}")String url){this.studio=studio;this.bankUrl=url;var factory=new org.springframework.http.client.JdkClientHttpRequestFactory();factory.setReadTimeout(java.time.Duration.ofSeconds(30));bank=RestClient.builder().baseUrl(url).requestFactory(factory).build();}
    @PostMapping("/api/runs/{id}/mainframe") public Map<String,Object> prepare(@PathVariable String id,@RequestBody Request request){
        if(!"COMPLETED".equals(studio.detail(id).get("status")))throw new ApiErrors.Problem(409,"Hydrate and reconcile the banking run first");
        var customers=studio.data(id).customers().stream().map(c->c.id()).toList();
        var response=bank.post().uri("/api/mainframe/batches").body(new LegacyBatchService.Prepare(request.requestId(),id,customers,request.scenario())).retrieve().body(Map.class);
        var result=new LinkedHashMap<String,Object>();result.put("batch",response);result.put("consoleUrl",bankUrl+"/legacy.html?batchId="+request.requestId());return result;
    }
}
