package io.forgetdm.demo.bank;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static io.forgetdm.demo.bank.Models.*;

@RestController @ConditionalOnProperty(name="lab.mode",havingValue="bank")
public class BankController {
    private final BankStore store;
    public BankController(BankStore store){this.store=store;}
    @GetMapping("/api/health") public Map<String,Object> health(){return Map.of("status","UP","application","Meridian Bank","fictional",true,"storage","H2");}
    @GetMapping("/api/summary") public Map<String,Object> summary(){return store.summary();}
    @GetMapping("/api/data") public Bundle data(@RequestParam(defaultValue="QA") String environment,@RequestParam(defaultValue="ALL") String status,@RequestParam(defaultValue="100") int count){return store.read(environment,status,count);}
    @GetMapping("/api/accounts/{id}") public Map<String,Object> account(@PathVariable String id){return store.account(id);}
    @GetMapping("/api/transactions") public List<Map<String,Object>> transactions(){return store.transactions();}
    @PostMapping("/api/test-support/hydrate") public Map<String,Object> hydrate(@RequestBody ImportRequest r){return store.importQa(r);}
    @PostMapping("/api/banking/{operation}") public Map<String,Object> money(@PathVariable String operation,@RequestBody MoneyRequest r){return store.transact(operation,r);}
    @PostMapping("/api/test-support/reset") public Map<String,Object> reset(@RequestBody Map<String,String> body){if(!"RESET FICTIONAL QA".equals(body.get("confirmation")))throw new ApiErrors.Problem(400,"Explicit QA reset confirmation required");return store.reset();}
}
