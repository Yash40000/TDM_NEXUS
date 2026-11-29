package io.forgetdm.demo.bank;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.core.synth.Generators;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import static io.forgetdm.demo.bank.Models.*;

/** Just-in-time fixtures for this isolated banking demo, not a platform approval bypass. */
@RestController @ConditionalOnProperty(name="lab.mode",havingValue="studio")
public class OnDemandFixtures {
    public record Request(String requestId,String operation,String scenario,Long seed,String delivery) {}
    private final DemoStudio studio;private final JdbcTemplate db;private final ObjectMapper json;private final TransactionTemplate tx;private final String bankUrl;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    public OnDemandFixtures(DemoStudio studio,JdbcTemplate db,ObjectMapper json,PlatformTransactionManager manager,@Value("${lab.bank-url}")String bankUrl){
        this.studio=studio;this.db=db;this.json=json;this.tx=new TransactionTemplate(manager);this.bankUrl=bankUrl;
        db.execute("CREATE TABLE IF NOT EXISTS DEMO_FIXTURE(REQUEST_ID VARCHAR(100) PRIMARY KEY,REQUEST_JSON CLOB,RESPONSE_JSON CLOB)");
    }
    @PostMapping("/api/fixtures") public synchronized Map<String,Object> prepare(@RequestBody Request r){
        if(r==null||r.requestId()==null||!r.requestId().matches("[A-Za-z0-9_-]{1,80}")||!Arrays.asList("transfer","withdraw").contains(r.operation())||!Arrays.asList("STANDARD","BOUNDARY","ZERO_BALANCE","BLOCKED_ACCOUNT").contains(r.scenario())||!Arrays.asList("PAYLOAD_ONLY","HYDRATE_QA").contains(r.delivery()))throw new ApiErrors.Problem(400,"Supply a unique requestId, transfer/withdraw, supported scenario and PAYLOAD_ONLY/HYDRATE_QA delivery");
        Map<String,Object> result=tx.execute(status->{
            var saved=db.queryForList("SELECT REQUEST_JSON,RESPONSE_JSON FROM DEMO_FIXTURE WHERE REQUEST_ID=?",r.requestId());
            if(!saved.isEmpty()){String old=db.queryForObject("SELECT REQUEST_JSON FROM DEMO_FIXTURE WHERE REQUEST_ID=?",String.class,r.requestId());if(!write(r).equals(old))throw new ApiErrors.Problem(409,"Request ID already belongs to a different fixture request");return get(r.requestId());}
            long seed=r.seed()==null?new java.security.SecureRandom().nextLong(1L<<53):r.seed();
            var run=studio.plan(new PlanRequest("GENERATE",1,seed,"ACTIVE",r.scenario(),"Just-in-time "+r.operation()+" fixture for API/UI test "+r.requestId()));
            String runId=(String)run.get("id");Bundle data=studio.data(runId);
            Account from=data.accounts().stream().filter(a->a.product().equals("CHECKING")).findFirst().orElseThrow(),to=data.accounts().stream().filter(a->a.product().equals("SAVINGS")).findFirst().orElseThrow();
            BigDecimal amount=r.scenario().equals("BOUNDARY")?from.balance():new BigDecimal(Generators.of("DECIMAL_RANGE","1","50").apply(1L,new Random(seed^0x5deece66dL)));
            MoneyRequest payload=new MoneyRequest("txn-"+runId,from.id(),r.operation().equals("transfer")?to.id():null,amount);
            var out=new LinkedHashMap<String,Object>();out.put("requestId",r.requestId());out.put("runId",runId);out.put("seed",seed);out.put("scenario",r.scenario());out.put("operation",r.operation());out.put("delivery",r.delivery());out.put("qaReady",false);out.put("method","POST");out.put("path","/api/banking/"+r.operation());out.put("payload",payload);out.put("data",data);out.put("expectedStatus",List.of("ZERO_BALANCE","BLOCKED_ACCOUNT").contains(r.scenario())?409:200);
            out.put("uiUrl",bankUrl+"/?customerId="+from.customerId()+"&operation="+r.operation()+"&accountId="+from.id()+"&destinationId="+(payload.destinationId()==null?"":payload.destinationId())+"&amount="+amount.toPlainString()+"&requestId="+payload.requestId());
            out.put("downloadUrl","/api/runs/"+runId+"/download?format=json");
            db.update("INSERT INTO DEMO_FIXTURE VALUES(?,?,?)",r.requestId(),write(r),write(out));return out;
        });
        if(r.delivery().equals("HYDRATE_QA")){
            var run=studio.launch((String)result.get("runId"));
            if(!"COMPLETED".equals(run.get("status")))throw new ApiErrors.Problem(503,"Fixture saved but hydration failed. Retry the SAME requestId to resume, not a new request. Inspect saved run "+result.get("runId"));
            // Verify the exact fixture still exists: a QA reset must not return stale ready=true.
            try{MoneyRequest payload=json.convertValue(result.get("payload"),MoneyRequest.class);if(call("GET","/api/accounts/"+payload.accountId(),null).statusCode()!=200)throw new Exception();}
            catch(Exception e){throw new ApiErrors.Problem(409,"Fixture QA data is unavailable, possibly reset. Create a new requestId for new data.");}
            result.put("qaReady",true);save(r.requestId(),result);
        }
        return result;
    }
    @GetMapping("/api/fixtures/{id}") public Map<String,Object> get(@PathVariable String id){
        var rows=db.query("SELECT RESPONSE_JSON FROM DEMO_FIXTURE WHERE REQUEST_ID=?",(rs,n)->read(rs.getString(1)),id);if(rows.isEmpty())throw new ApiErrors.Problem(404,"Fixture not found");return rows.get(0);
    }
    @PostMapping("/api/fixtures/{id}/execute") public synchronized Map<String,Object> execute(@PathVariable String id)throws Exception{
        var fixture=get(id);if(!Boolean.TRUE.equals(fixture.get("qaReady")))throw new ApiErrors.Problem(409,"This fixture is payload-only. Request a new HYDRATE_QA fixture to run a banking transaction.");
        MoneyRequest payload=json.convertValue(fixture.get("payload"),MoneyRequest.class);Bundle data=json.convertValue(fixture.get("data"),Bundle.class);
        var response=call("POST",(String)fixture.get("path"),payload);
        var checks=new ArrayList<Map<String,Object>>();int expected=((Number)fixture.get("expectedStatus")).intValue();checks.add(Map.of("name","Expected HTTP "+expected,"passed",response.statusCode()==expected));
        for(Account original:data.accounts()){
            var current=call("GET","/api/accounts/"+original.id(),null);boolean matched=false;
            if(current.statusCode()==200){BigDecimal balance=original.balance();if(expected==200){if(original.id().equals(payload.accountId()))balance=balance.subtract(payload.amount());else if(original.id().equals(payload.destinationId()))balance=balance.add(payload.amount());}matched=new BigDecimal(read(current.body()).get("BALANCE").toString()).compareTo(balance)==0;}
            checks.add(Map.of("name",original.product()+" balance matches generated test expectation","passed",matched));
        }
        var report=new LinkedHashMap<String,Object>();report.put("httpStatus",response.statusCode());report.put("response",read(response.body()));report.put("checks",checks);report.put("passed",checks.stream().allMatch(c->Boolean.TRUE.equals(c.get("passed"))));report.put("at",java.time.Instant.now().toString());
        fixture.put("execution",report);save(id,fixture);return fixture;
    }
    private HttpResponse<String> call(String method,String path,Object body)throws Exception{return client.send(HttpRequest.newBuilder(URI.create(bankUrl+path)).timeout(Duration.ofSeconds(20)).header("Content-Type","application/json").method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(write(body))).build(),HttpResponse.BodyHandlers.ofString());}
    private void save(String id,Map<String,Object> value){db.update("UPDATE DEMO_FIXTURE SET RESPONSE_JSON=? WHERE REQUEST_ID=?",write(value),id);}
    private String write(Object o){try{return json.writeValueAsString(o);}catch(Exception e){throw new IllegalStateException(e);}}
    @SuppressWarnings("unchecked") private Map<String,Object> read(String s){try{return json.readValue(s,LinkedHashMap.class);}catch(Exception e){throw new IllegalStateException(e);}}
}
