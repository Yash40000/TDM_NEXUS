package io.forgetdm.demo.bank;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.net.http.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static io.forgetdm.demo.bank.Models.*;

/** Bounded real HTTP checks; the result is persisted, not inferred from data generation. */
@RestController @ConditionalOnProperty(name="lab.mode",havingValue="studio")
public class RegressionRunner {
    private final DemoStudio studio;private final JdbcTemplate db;private final ObjectMapper json;private final String url;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    public RegressionRunner(DemoStudio studio,JdbcTemplate db,ObjectMapper json,@Value("${lab.bank-url}")String url){this.studio=studio;this.db=db;this.json=json;this.url=url;db.execute("CREATE TABLE IF NOT EXISTS DEMO_TEST(ID VARCHAR(40) PRIMARY KEY,RUN_ID VARCHAR(40),CREATED_AT VARCHAR(40),REPORT CLOB)");}
    @PostMapping("/api/runs/{id}/test") public synchronized Map<String,Object> test(@PathVariable String id)throws Exception{
        if(!"COMPLETED".equals(studio.detail(id).get("status")))throw new ApiErrors.Problem(409,"Complete hydration first");
        var checks=new ArrayList<Map<String,Object>>();String attempt=UUID.randomUUID().toString();long started=System.nanoTime();
        Bundle expected=studio.data(id);var data=call("GET","/api/data?environment=QA&count=500",null);Set<String> ids=new HashSet<>();expected.customers().forEach(c->ids.add(c.id()));
        try{DemoStudio.validate(DemoStudio.subset(json.readValue(data.body(),Bundle.class),ids),ids.size());add(checks,"Connected customer / account / card / digital identities",data.statusCode()==200);}catch(Exception e){add(checks,"Connected customer / account / card / digital identities",false);}
        var a=expected.accounts().stream().filter(x->x.product().equals("CHECKING")).findFirst().orElseThrow();
        var b=expected.accounts().stream().filter(x->x.customerId().equals(a.customerId())&&x.product().equals("SAVINGS")).findFirst().orElseThrow();
        var before=account(a.id());var balance=new BigDecimal(before.get("BALANCE").toString());
        add(checks,"Negative amount rejected (HTTP 400)",call("POST","/api/banking/withdraw",new MoneyRequest(attempt+"n",a.id(),null,new BigDecimal("-1"))).statusCode()==400);
        add(checks,"Unknown account rejected (HTTP 404)",call("POST","/api/banking/withdraw",new MoneyRequest(attempt+"m","MISSING",null,BigDecimal.ONE)).statusCode()==404);
        add(checks,"Overdraft / frozen account rejected (HTTP 409)",call("POST","/api/banking/withdraw",new MoneyRequest(attempt+"o",a.id(),null,balance.add(BigDecimal.ONE))).statusCode()==409);
        add(checks,"Rejected operations preserve balance",balance.compareTo(new BigDecimal(account(a.id()).get("BALANCE").toString()))==0);
        if(a.status().equals("ACTIVE")&&balance.signum()>0){
            BigDecimal destBefore=new BigDecimal(account(b.id()).get("BALANCE").toString());BigDecimal amount=balance.min(BigDecimal.ONE);
            var request=new MoneyRequest(attempt+"t",a.id(),b.id(),amount);
            add(checks,"Transfer succeeds (HTTP 200)",call("POST","/api/banking/transfer",request).statusCode()==200);
            var replay=call("POST","/api/banking/transfer",request);add(checks,"Repeated request is idempotent",replay.statusCode()==200&&Boolean.TRUE.equals(json.readValue(replay.body(),Map.class).get("replayed")));
            BigDecimal now=new BigDecimal(account(a.id()).get("BALANCE").toString()),destNow=new BigDecimal(account(b.id()).get("BALANCE").toString());
            add(checks,"Exact debit / credit and conserved total",now.compareTo(balance.subtract(amount))==0&&destNow.compareTo(destBefore.add(amount))==0&&now.add(destNow).compareTo(balance.add(destBefore))==0);
            add(checks,"Conflicting idempotency key rejected",call("POST","/api/banking/transfer",new MoneyRequest(attempt+"t",a.id(),b.id(),amount.add(BigDecimal.ONE))).statusCode()==409);
        }
        if("BOUNDARY".equals(((Map<?,?>)studio.detail(id).get("plan")).get("scenario"))){BigDecimal remaining=new BigDecimal(account(a.id()).get("BALANCE").toString());if(remaining.signum()>0)add(checks,"Exact-balance withdrawal reaches zero",call("POST","/api/banking/withdraw",new MoneyRequest(attempt+"b",a.id(),null,remaining)).statusCode()==200&&new BigDecimal(account(a.id()).get("BALANCE").toString()).signum()==0);}
        var report=new LinkedHashMap<String,Object>();report.put("id",attempt);report.put("runId",id);report.put("createdAt",Instant.now().toString());report.put("checks",checks);report.put("passed",checks.stream().allMatch(c->Boolean.TRUE.equals(c.get("passed"))));report.put("durationMs",(System.nanoTime()-started)/1_000_000);report.put("scope","Real HTTP functional checks against fictional QA; not a production performance benchmark");
        db.update("INSERT INTO DEMO_TEST VALUES(?,?,?,?)",attempt,id,report.get("createdAt"),json.writeValueAsString(report));return report;
    }
    @GetMapping("/api/runs/{id}/tests")public List<Object> reports(@PathVariable String id){studio.detail(id);return db.query("SELECT REPORT FROM DEMO_TEST WHERE RUN_ID=? ORDER BY CREATED_AT DESC",(rs,n)->{try{return json.readValue(rs.getString(1),Map.class);}catch(Exception e){throw new IllegalStateException(e);}},id);}
    private Map<?,?> account(String id)throws Exception{var r=call("GET","/api/accounts/"+id,null);if(r.statusCode()!=200)throw new ApiErrors.Problem(409,"Run data is no longer in QA; create a new plan after reset");return json.readValue(r.body(),Map.class);}
    private HttpResponse<String> call(String method,String path,Object body)throws Exception{return client.send(HttpRequest.newBuilder(URI.create(url+path)).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json").method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());}
    private void add(List<Map<String,Object>> checks,String name,boolean passed){checks.add(Map.of("name",name,"passed",passed));}
}
