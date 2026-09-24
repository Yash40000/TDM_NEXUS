package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;

@Service
public class BankingDataService {
    public record Request(String name, BankingDataEngine.Config configuration, String seed, String requestKey, boolean reviewed) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AuditService audit;
    private final TransactionTemplate transaction;
    private final Semaphore slots = new Semaphore(2);
    public BankingDataService(JdbcTemplate jdbc, ObjectMapper json, AuditService audit, PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.json=json; this.audit=audit; this.transaction=new TransactionTemplate(manager);
        this.transaction.setTimeout(90);
    }
    public ObjectNode create(Request request) {
        var actor=caller("provision.run"); caller("provision.read");
        if(request==null||!request.reviewed()) throw ApiException.bad("Review the linked banking rules before generating");
        if(request.name()==null||request.name().isBlank()||request.name().length()>160)throw ApiException.bad("Name must contain 1–160 characters");
        if(request.requestKey()==null||!request.requestKey().matches("[A-Za-z0-9_-]{8,100}"))throw ApiException.bad("Use an 8–100 character request key");
        var config=BankingDataEngine.validate(request.configuration());
        String inputSeed=request.seed()==null?"":request.seed();
        if(inputSeed.length()>128||!inputSeed.isEmpty()&&inputSeed.isBlank())throw ApiException.bad("Seed must be empty or contain 1–128 characters");
        ObjectNode inputs=json.createObjectNode().put("name",request.name().trim()).put("seed",inputSeed);
        inputs.set("configuration",json.valueToTree(config));
        String hash=ScenarioDataEngine.hash(inputs.toString());
        if(!slots.tryAcquire())throw ApiException.conflict("Generation capacity is busy. Retry using the same request key");
        try {
            return transaction.execute(status -> {
                // Database row lock works across server processes. Allocation and immutable receipt commit together.
                var allocation=jdbc.queryForMap("SELECT namespace,next_customer FROM banking_data_allocator WHERE id=1 FOR UPDATE");
                var prior=jdbc.queryForList("SELECT * FROM banking_data_run WHERE owner_user_id=? AND request_key=?",actor.userId(),request.requestKey());
                if(!prior.isEmpty()) {
                    if(!hash.equals(prior.get(0).get("request_hash")))throw ApiException.conflict("Request key already belongs to different inputs; use a new key only for a new run");
                    return receipt(prior.get(0),true);
                }
                long first=((Number)allocation.get("next_customer")).longValue();
                if(first>1_000_000_000L-config.customers()+1)throw ApiException.conflict("Banking identifier space exhausted; no allocation was made");
                String namespace=(String)allocation.get("namespace");
                if(namespace==null)namespace=UUID.randomUUID().toString();
                String seed=inputSeed.isEmpty()?UUID.randomUUID().toString():inputSeed;
                String id=UUID.randomUUID().toString();
                var result=BankingDataEngine.generate(config,namespace,first,seed,id);
                jdbc.update("UPDATE banking_data_allocator SET namespace=?,next_customer=? WHERE id=1",namespace,first+config.customers());
                jdbc.update("INSERT INTO banking_data_run(id,owner_user_id,request_key,request_hash,name,config_json,seed,namespace,first_customer,last_customer,output_hash,output_json,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        id,actor.userId(),request.requestKey(),hash,request.name().trim(),inputs.path("configuration").toString(),seed,namespace,first,first+config.customers()-1,
                        result.sha256(),result.output(),Timestamp.from(Instant.now()));
                audit.log(actor.username(),"LINKED_BANKING_DATA_GENERATED","run="+id+"; customers="+config.customers()+"; first="+first+"; sha256="+result.sha256()+"; JSON only");
                return receipt(find(id,actor),false);
            });
        } finally { slots.release(); }
    }
    public List<ObjectNode> list() {
        var actor=caller("provision.read");
        return jdbc.queryForList("SELECT id,name,config_json,seed,first_customer,last_customer,output_hash,created_at FROM banking_data_run WHERE owner_user_id=? ORDER BY created_at DESC,id DESC LIMIT 50",actor.userId())
                .stream().map(this::summary).toList();
    }
    public ObjectNode get(String id) { return receipt(find(id,caller("provision.read")),true); }
    public String download(String id) {
        var actor=caller("provision.read"); var row=find(id,actor); String output=verifiedOutput(row);
        audit.log(actor.username(),"LINKED_BANKING_DATA_DOWNLOADED","run="+id+"; sha256="+row.get("output_hash"));
        return output;
    }
    private Map<String,Object> find(String id,AccessPrincipal actor) {
        try { UUID.fromString(id); } catch(Exception e){throw ApiException.bad("Invalid banking run ID");}
        return jdbc.queryForList("SELECT * FROM banking_data_run WHERE id=? AND owner_user_id=?",id,actor.userId()).stream().findFirst()
                .orElseThrow(()->ApiException.notFound("Banking dataset not found"));
    }
    private String verifiedOutput(Map<String,Object> row) {
        String output=(String)row.get("output_json");
        if(output==null||!ScenarioDataEngine.hash(output).equals(row.get("output_hash")))throw ApiException.conflict("Stored dataset integrity check failed; no output returned");
        return output;
    }
    private ObjectNode receipt(Map<String,Object> row,boolean replayed) {
        JsonNode snapshot=parse(verifiedOutput(row));
        var out=summary(row); out.put("replayed",replayed).put("applicationStatePrepared",false);
        out.set("evidence",snapshot.path("evidence"));
        var preview=out.putArray("preview"); if(!snapshot.path("customers").isEmpty())preview.add(snapshot.path("customers").get(0));
        out.put("note",snapshot.path("notice").asText());
        return out;
    }
    private ObjectNode summary(Map<String,Object> row) {
        var out=json.createObjectNode().put("runId",(String)row.get("id")).put("name",(String)row.get("name"))
                .put("seed",(String)row.get("seed")).put("firstCustomer",((Number)row.get("first_customer")).longValue())
                .put("lastCustomer",((Number)row.get("last_customer")).longValue()).put("sha256",(String)row.get("output_hash"))
                .put("createdAt",row.get("created_at") instanceof Timestamp ts ? ts.toInstant().toString() : row.get("created_at").toString());
        out.set("configuration",parse((String)row.get("config_json"))); return out;
    }
    private JsonNode parse(String text) {try{return json.readTree(text);}catch(Exception e){throw ApiException.conflict("Stored dataset could not be read");}}
    private AccessPrincipal caller(String permission) {
        var actor=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));
        if(actor.userId()==null||!actor.hasPermission(permission))throw ApiException.forbidden("Permission required: "+permission);
        return actor;
    }
}
