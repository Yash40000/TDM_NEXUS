package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Explicit, idempotent installation of owned demo definitions. Never auto-approves or launches. */
@Service
public class FlowDemoInstaller {
    private final FlowStudioService flows;
    private final BankingDemoApi demo;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public FlowDemoInstaller(FlowStudioService flows,BankingDemoApi demo,JdbcTemplate jdbc,ObjectMapper json) {
        this.flows=flows;this.demo=demo;this.jdbc=jdbc;this.json=json;
    }
    public Map<String,Object> install() {
        var p=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));
        if(!p.hasPermission("datascope.manage"))throw ApiException.forbidden("Design permission required");
        if(!demo.enabled())throw ApiException.bad("The isolated banking demo API is disabled. Enable FORGETDM_API_FLOW_DEMO_ENABLED on the backend.");
        List<Map<String,Object>> installed=new ArrayList<>();
        for(String kind:List.of("GENERATE","MINE")) {
            String name=kind.equals("GENERATE")?"Banking API demo - create linked customers, accounts and cards":"Banking API demo - mine 50 failed cards";
            List<String> ids=jdbc.query("SELECT id FROM api_flow_definition WHERE owner_user_id=? AND name=? ORDER BY created_at",(rs,n)->rs.getString(1),p.userId(),name);
            if(!ids.isEmpty()) {installed.add(flows.get(ids.get(0)));continue;}
            ObjectNode d=definition(kind);
            var saved=flows.save(new FlowStudioService.SaveRequest(null,null,name,
                    "Isolated fictional banking service. Real HTTP requests, persisted IDs, response assertions and downloadable evidence. No existing application database is modified.",kind,null,d));
            installed.add(flows.publish((String)saved.get("id"),((Number)saved.get("version")).intValue()));
        }
        return Map.of("flows",installed);
    }
    ObjectNode definition(String kind) {
        try {
            ObjectNode d=(ObjectNode)json.readTree(kind.equals("GENERATE")?CREATE:MINE);
            if(kind.equals("MINE")) ((ObjectNode)d.path("inputs")).put("since",Instant.now().minus(7,ChronoUnit.DAYS).toString());
            return d;
        }catch(Exception e){throw new IllegalStateException("Invalid built-in demo definition",e);}
    }
    private static final String CREATE="""
        {
          "connectionId":"banking-demo","maxRecords":100,
          "inputs":{"currency":"USD","cardStatus":"ACTIVE"},
          "generators":{"name":{"function":"FULL_NAME","param1":"US","param2":"ANY"}},
          "steps":[
            {"key":"customer","label":"Create customer","method":"POST","path":"/customers","query":{},
             "body":{"externalRef":"{{record.key}}","name":"{{generated.name}}"},"expectedStatus":201,"assertions":[]},
            {"key":"account","label":"Open account using customer ID","method":"POST","path":"/accounts","query":{},
             "body":{"externalRef":"{{record.key}}-account","customerId":"{{steps.customer.id}}","currency":"{{input.currency}}"},
             "expectedStatus":201,"assertions":[{"path":"customerId","equals":"{{steps.customer.id}}"}]},
            {"key":"card","label":"Issue linked card","method":"POST","path":"/cards","query":{},
             "body":{"externalRef":"{{record.key}}-card","accountId":"{{steps.account.id}}","customerId":"{{steps.customer.id}}","status":"{{input.cardStatus}}"},
             "expectedStatus":201,"assertions":[{"path":"customerId","equals":"{{steps.customer.id}}"},{"path":"accountId","equals":"{{steps.account.id}}"}]},
            {"key":"verify","label":"Read back and verify application state","method":"GET","path":"/cards/{{steps.card.id}}","query":{},"body":null,
             "expectedStatus":200,"assertions":[{"path":"id","equals":"{{steps.card.id}}"},{"path":"customerId","equals":"{{steps.customer.id}}"},{"path":"accountId","equals":"{{steps.account.id}}"},{"path":"status","equals":"{{input.cardStatus}}"}]}
          ],
          "output":{"customerId":"{{steps.customer.id}}","customerName":"{{steps.customer.name}}","accountId":"{{steps.account.id}}","cardId":"{{steps.verify.id}}","status":"{{steps.verify.status}}","createdAt":"{{steps.verify.createdAt}}"}
        }
        """;
    private static final String MINE="""
        {
          "connectionId":"banking-demo","maxRecords":100,"inputs":{"since":"2026-01-01T00:00:00Z","status":"FAILED"},"generators":{},
          "steps":[
            {"key":"search","label":"Find distinct failed cards with cursor pagination","method":"GET","path":"/cards",
             "query":{"status":"{{input.status}}","since":"{{input.since}}"},"body":null,"expectedStatus":200,"assertions":[],
             "pagination":{"itemsPath":"items","nextCursorPath":"nextCursor","cursorParam":"cursor","pageSizeParam":"limit","pageSize":20,"maxPages":20,"identityPath":"id"}},
            {"key":"verify","label":"Read back each matching card","method":"GET","path":"/cards/{{record.id}}","query":{},"body":null,
             "expectedStatus":200,"assertions":[{"path":"id","equals":"{{record.id}}"},{"path":"status","equals":"{{input.status}}"},{"path":"customerId","equals":"{{record.customerId}}"},{"path":"accountId","equals":"{{record.accountId}}"},{"path":"createdAt","operator":"AT_OR_AFTER","equals":"{{input.since}}"}]}
          ],
          "output":{"cardId":"{{steps.verify.id}}","customerId":"{{steps.verify.customerId}}","accountId":"{{steps.verify.accountId}}","status":"{{steps.verify.status}}","createdAt":"{{steps.verify.createdAt}}"}
        }
        """;
}
