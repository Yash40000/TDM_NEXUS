package io.forgetdm.demo.bank;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import static io.forgetdm.demo.bank.Models.*;

@RestController @ConditionalOnProperty(name="lab.mode",havingValue="studio")
public class StudioController {
    private final DemoStudio studio;private final ObjectMapper json;
    public StudioController(DemoStudio studio,ObjectMapper json){this.studio=studio;this.json=json;}
    @GetMapping("/api/health") public Map<String,Object> health(){return Map.of("status","UP","application","TDM Nexus banking demo workbench","engine","shared source, embedded runtime","genAI",false);}
    @PostMapping("/api/plans") public Map<String,Object> plan(@RequestBody PlanRequest request){return studio.plan(request);}
    @GetMapping("/api/runs") public List<Map<String,Object>> runs(){return studio.history();}
    @GetMapping("/api/runs/{id}") public Map<String,Object> detail(@PathVariable String id){return studio.detail(id);}
    @PostMapping("/api/runs/{id}/launch") public Map<String,Object> launch(@PathVariable String id,@RequestBody Map<String,Boolean> body){if(!Boolean.TRUE.equals(body.get("reviewed")))throw new ApiErrors.Problem(400,"Review the frozen plan before hydration");return studio.launch(id);}
    @GetMapping("/api/runs/{id}/download") public ResponseEntity<String> download(@PathVariable String id,@RequestParam(defaultValue="json") String format)throws Exception{
        Bundle b=studio.data(id);String content,type;
        if(format.equals("json")){content=json.writeValueAsString(b);type="application/json";}
        else if(format.equals("csv")){var s=new StringBuilder("customer_id,full_name,email,address,status,provenance\r\n");for(var c:b.customers())s.append(String.join(",",List.of(c.id(),c.fullName(),c.email(),c.address(),c.status(),c.provenance()).stream().map(this::csv).toList())).append("\r\n");content=s.toString();type="text/csv";}
        else if(format.equals("xml")){var s=new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><customers>");for(var c:b.customers())s.append("<customer><id>").append(xml(c.id())).append("</id><fullName>").append(xml(c.fullName())).append("</fullName><email>").append(xml(c.email())).append("</email></customer>");content=s.append("</customers>").toString();type="application/xml";}
        else throw new ApiErrors.Problem(400,"Choose json, csv or xml. JSON contains all systems; CSV/XML contain customer rows.");
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=banking-"+id+"."+format).contentType(MediaType.parseMediaType(type+";charset=UTF-8")).body(content);
    }
    private String csv(String s){if(s.matches("^[=+@-].*"))s="'"+s;return "\""+s.replace("\"","\"\"")+"\"";}
    private String xml(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
}
