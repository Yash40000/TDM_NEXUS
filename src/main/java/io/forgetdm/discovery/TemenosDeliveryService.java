package io.forgetdm.discovery;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.*;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.sql.Timestamp;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;

/** Immutable approved destination + uncertain-commit recovery. Never stores XML payloads here. */
@Service
public class TemenosDeliveryService {
    public record Request(String executionId, Long targetDataSourceId, List<TemenosTargetLoader.TargetTable> tables) {}
    public record Confirmation(boolean confirmed) {}
    public record Plan(String id, String executionId, Long targetDataSourceId, String status, String message,
                       List<TemenosTargetLoader.TargetTable> tables, List<String> checks, String fingerprint, String createdAt) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TemenosExecutionService executions;
    private final DataSourceService sources;
    private final ConnectionFactory connections;
    private final AuditService audit;
    private static final Set<String> NONPROD = Set.of("DEV","DEVELOPMENT","QA","TEST","TESTING","UAT","SIT","STAGE","STAGING","DEMO","SANDBOX");
    public TemenosDeliveryService(JdbcTemplate jdbc, ObjectMapper json, TemenosExecutionService executions, DataSourceService sources, ConnectionFactory connections, AuditService audit) {
        this.jdbc=jdbc; this.json=json; this.executions=executions; this.sources=sources; this.connections=connections; this.audit=audit;
    }
    private AccessPrincipal actor() {
        var actor=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));
        if(!actor.isAdmin()) throw ApiException.forbidden("Clone delivery is an administrator-only nonproduction pilot until provisioning approvals are integrated");
        for(String permission:List.of("provision.run","discovery.manage","datasource.read")) if(!actor.hasPermission(permission)) throw ApiException.forbidden("Permission required: "+permission);
        return actor;
    }
    private DataSourceEntity target(Long id) {
        if(id==null) throw ApiException.bad("Choose a registered nonproduction target connection");
        var ds=sources.getTargetCapable(id);
        if(!NONPROD.contains(ds.getEnvironment()==null?"":ds.getEnvironment().toUpperCase(Locale.ROOT))) throw ApiException.bad("Clone delivery requires an explicitly nonproduction target environment (DEV, QA, TEST, UAT, SIT, STAGE, DEMO or SANDBOX) in Data Sources");
        return ds;
    }
    private String configHash(DataSourceEntity ds) {
        return TemenosExecutionService.sourceFingerprint(ds);
    }
    private void reviewedSource(TemenosExecutionService.Snapshot snapshot,DataSourceEntity source) {
        if(!NONPROD.contains(source.getEnvironment()==null?"":source.getEnvironment().toUpperCase(Locale.ROOT))) throw ApiException.bad("This clone pilot requires an explicitly nonproduction source as well as target. Production provisioning must use the governed application workflow.");
        if(snapshot.sourceFingerprint()==null || !configHash(source).equals(snapshot.sourceFingerprint())) throw ApiException.conflict("Source connection changed since extraction. Create a new reviewed extraction; this snapshot cannot be delivered from a repointed source.");
    }
    private void scope(TemenosExecutionService.Snapshot snapshot, List<TemenosTargetLoader.TargetTable> tables) {
        if(tables==null || tables.size()!=snapshot.definition().tables().size()) throw ApiException.bad("Map each workspace application exactly once");
        var expected=new HashSet<>(snapshot.definition().tables().stream().map(TemenosWorkspace.Table::name).toList());
        var actual=new HashSet<String>();
        for(var table:tables) if(table==null || !actual.add(table.application())) throw ApiException.bad("Duplicate or missing application mapping");
        if(!actual.equals(expected)) throw ApiException.bad("Target applications do not match the frozen source workspace");
        if(TemenosWorkspace.loadPlan(snapshot.definition()).requiresDeferredConstraints()) throw ApiException.bad("This graph has cyclic dependencies. XML export is supported, but clone loading requires a separately validated deferred-constraint strategy.");
        if(snapshot.result().records().isEmpty()) throw ApiException.bad("The frozen extract contains no records to deliver");
    }
    public Plan plan(Request request) {
        var actor=actor();
        if(request==null || request.executionId()==null) throw ApiException.bad("Choose a completed durable extraction");
        var snapshot=executions.loadSnapshot(request.executionId()); scope(snapshot,request.tables());
        // The user's mapping order must never override the validated parent-first order.
        var ordered=snapshot.result().loadOrder().stream().map(name->request.tables().stream().filter(t->name.equals(t.application())).findFirst().orElseThrow()).toList();
        var source=sources.getSourceCapable(snapshot.definition().dataSourceId()); var target=target(request.targetDataSourceId());
        reviewedSource(snapshot,source);
        rejectSameSourceObjects(source,target,snapshot.definition(),ordered);
        try(var sourceConnection=connections.open(source); var targetConnection=connections.open(target)) {
            TemenosTargetLoader.assertSeparateSource(sourceConnection,targetConnection,snapshot.definition(),ordered);
            var preflight=TemenosTargetLoader.inspect(targetConnection,ordered,snapshot.result().records());
            if(!preflight.ready()) throw ApiException.bad("Target preflight is not ready; resolve the reported target requirements");
            String id=UUID.randomUUID().toString(); var now=Timestamp.from(Instant.now());
            jdbc.update("INSERT INTO temenos_clone_delivery(id,owner_user_id,execution_id,target_source_id,target_config_hash,source_config_hash,mappings_json,metadata_fingerprint,checks_json,status,message,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,actor.userId(),request.executionId(),target.getId(),configHash(target),configHash(source),json.writeValueAsString(ordered),preflight.fingerprint(),json.writeValueAsString(preflight.checks()),"READY","Metadata preflight passed. Target emptiness is checked under lock at insertion; explicit confirmation is required.",now,now);
            try { jdbc.update("INSERT INTO temenos_clone_mutex(execution_id) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM temenos_clone_mutex WHERE execution_id=?)",request.executionId(),request.executionId()); }
            catch(org.springframework.dao.DuplicateKeyException alreadyCreated) { /* Concurrent metadata-only plans share one execution lock. */ }
            audit.log(actor.username(),"TEMENOS_CLONE_PLANNED","plan="+id+"; execution="+request.executionId()+"; target="+target.getId()+"; no target writes");
            return get(id,actor.userId());
        } catch(ApiException e){throw e;} catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());} catch(Exception e){throw ApiException.bad("Clone preflight failed. Verify metadata access and target constraints; no application data was written.");}
    }
    public List<Plan> list(String executionId) {
        var actor=actor();
        executions.get(executionId); // Recheck execution ownership and source access, even for metadata.
        return jdbc.queryForList("SELECT * FROM temenos_clone_delivery WHERE owner_user_id=? AND execution_id=? ORDER BY created_at DESC",actor.userId(),executionId).stream().map(this::decode).toList();
    }
    private Map<String,Object> row(String id,long owner) {
        var rows=jdbc.queryForList("SELECT * FROM temenos_clone_delivery WHERE id=? AND owner_user_id=?",id,owner);
        if(rows.isEmpty()) throw ApiException.notFound("Clone plan not found"); return rows.get(0);
    }
    private Plan get(String id,long owner) {return decode(row(id,owner));}
    private Plan decode(Map<String,Object> row) {
        try {return new Plan((String)row.get("id"),(String)row.get("execution_id"),((Number)row.get("target_source_id")).longValue(),(String)row.get("status"),(String)row.get("message"),json.readValue((String)row.get("mappings_json"),new TypeReference<>(){}),json.readValue((String)row.get("checks_json"),new TypeReference<>(){}),(String)row.get("metadata_fingerprint"),String.valueOf(row.get("created_at")));}
        catch(Exception e){throw ApiException.bad("Stored clone plan could not be read");}
    }
    private void finish(String id,long owner,String status,String message) {
        jdbc.update("UPDATE temenos_clone_delivery SET status=?,message=?,updated_at=? WHERE id=? AND owner_user_id=?",status,message,Timestamp.from(Instant.now()),id,owner);
    }
    public Plan load(String id,Confirmation confirmation) {
        var owner=actor();
        if(confirmation==null || !confirmation.confirmed()) throw ApiException.bad("Explicitly confirm insertion into the reviewed empty clone targets");
        var plan=get(id,owner.userId());
        var guard = new TemenosCloneGuard(jdbc);
        try(var scopeLock=guard.lock(plan.tables());var lock=lockExecution(plan.executionId())) { guard.requireReservation(plan.tables(),null); return loadLocked(id,confirmation); }
        catch(ApiException e){throw e;}catch(Exception e){throw ApiException.conflict("Clone operation is already running or its lock could not be established. Do not replay an uncertain write.");}
    }
    private Connection lockExecution(String executionId) {
        Connection c=null;
        try {
            c=Objects.requireNonNull(jdbc.getDataSource()).getConnection(); c.setAutoCommit(false);
            try(var statement=c.prepareStatement("SELECT execution_id FROM temenos_clone_mutex WHERE execution_id=? FOR UPDATE NOWAIT")) {
                statement.setString(1,executionId); statement.setQueryTimeout(5);
                try(var rows=statement.executeQuery()){if(!rows.next())throw ApiException.conflict("Clone lock record is missing; create a new plan");}
            }
            return c;
        }catch(Exception e){if(c!=null)try{c.close();}catch(Exception ignored){}throw ApiException.conflict("Another clone operation is active or the control-database lock is unavailable. Retry status, not insertion.");}
    }
    private Plan loadLocked(String id,Confirmation confirmation) {
        var actor=actor();
        if(confirmation==null || !confirmation.confirmed()) throw ApiException.bad("Explicitly confirm insertion into the reviewed empty clone targets");
        var stored=row(id,actor.userId()); var plan=decode(stored);
        if(!Set.of("READY","ROLLED_BACK").contains(plan.status())) throw ApiException.conflict("This plan cannot be replayed. Reconcile an uncertain execution before retrying.");
        var snapshot=executions.loadSnapshot(plan.executionId()); scope(snapshot,plan.tables());
        var source=sources.getSourceCapable(snapshot.definition().dataSourceId()); var target=target(plan.targetDataSourceId());
        reviewedSource(snapshot,source);
        rejectSameSourceObjects(source,target,snapshot.definition(),plan.tables());
        if(!configHash(target).equals(stored.get("target_config_hash")) || !configHash(source).equals(stored.get("source_config_hash"))) throw ApiException.conflict("A source/target connection changed after preflight. Create and review a new clone plan.");
        if(jdbc.update("UPDATE temenos_clone_delivery SET status='LOADING',updated_at=? WHERE id=? AND owner_user_id=? AND status IN ('READY','ROLLED_BACK')",Timestamp.from(Instant.now()),id,actor.userId())!=1) throw ApiException.conflict("This clone plan is already being handled");
        boolean claimed=false, loadInvoked=false;
        try {
            executions.claimDelivery(plan.executionId(),id); claimed=true;
            try(var sourceConnection=connections.open(source); var targetConnection=connections.open(target)) {
                TemenosTargetLoader.assertSeparateSource(sourceConnection,targetConnection,snapshot.definition(),plan.tables());
                loadInvoked=true;
                var result=TemenosTargetLoader.load(targetConnection,plan.tables(),snapshot.result().records(),plan.fingerprint());
                String state="COMMITTED".equals(result.status()) ? "COMMITTED" : "COMMIT_UNCERTAIN".equals(result.status()) ? "UNCERTAIN" : "ROLLED_BACK";
                executions.completeDelivery(plan.executionId(),state);
                finish(id,actor.userId(),state,result.message());
                audit.log(actor.username(),"TEMENOS_CLONE_"+state,"plan="+id+"; execution="+plan.executionId()+"; no application certification");
            }
        } catch(Exception e) {
            // Once load was invoked, an orchestration/ledger failure is uncertain even if
            // a commit may have succeeded. Reconciliation, never replay, is the safe next step.
            boolean uncertain=loadInvoked;
            try {
                // A claim audit can fail after its atomic state+destination update.
                // Only this plan's binding may finalize that claim, never another plan.
                boolean bound=id.equals(jdbc.queryForObject("SELECT delivery_plan_id FROM temenos_execution WHERE id=?",String.class,plan.executionId()));
                if(claimed || bound) executions.completeDelivery(plan.executionId(),loadInvoked?"UNCERTAIN":"ROLLED_BACK");
            } catch(Exception ledgerUnavailable) { uncertain=true; }
            finish(id,actor.userId(),uncertain?"UNCERTAIN":"ROLLED_BACK",uncertain?"Delivery result is uncertain. Reconcile the target before any retry.":"No target write was invoked. Verify access and execution state before retrying.");
            if(!loadInvoked && e instanceof ApiException api) throw api;
        }
        return get(id,actor.userId());
    }
    public Plan reconcile(String id) {
        var owner=actor(); var plan=get(id,owner.userId());
        var guard = new TemenosCloneGuard(jdbc);
        try(var scopeLock=guard.lock(plan.tables());var lock=lockExecution(plan.executionId())) { guard.requireReservation(plan.tables(),null); return reconcileLocked(id); }
        catch(ApiException e){throw e;}catch(Exception e){throw ApiException.conflict("An active clone operation prevents recovery. Refresh status before trying again.");}
    }
    private Plan reconcileLocked(String id) {
        var actor=actor(); var stored=row(id,actor.userId()); var plan=decode(stored);
        if(!Set.of("UNCERTAIN","LOADING","ROLLED_BACK").contains(plan.status())) throw ApiException.conflict("Only interrupted, uncertain or rolled-back plans need recovery");
        if(!id.equals(jdbc.queryForObject("SELECT delivery_plan_id FROM temenos_execution WHERE id=?",String.class,plan.executionId()))) throw ApiException.conflict("Only the active delivery's reviewed destination can be reconciled. Open that clone plan.");
        var snapshot=executions.loadSnapshot(plan.executionId()); scope(snapshot,plan.tables());
        var target=target(plan.targetDataSourceId());
        if(!configHash(target).equals(stored.get("target_config_hash"))) throw ApiException.conflict("Target configuration changed; restore the reviewed destination before reconciliation");
        // Recovery only reads the target. The loader's locks prevent observing a partial
        // in-flight transaction as a safe empty retry.
        try(var c=connections.open(target)) {
            var result=TemenosTargetLoader.recover(c,plan.tables(),snapshot.result().records(),plan.fingerprint());
            String state="RECONCILED".equals(result.status())?"COMMITTED":"SAFE_TO_RETRY".equals(result.status())?"ROLLED_BACK":"UNCERTAIN";
            executions.completeDelivery(plan.executionId(),state); finish(id,actor.userId(),state,result.message());
            audit.log(actor.username(),"TEMENOS_CLONE_RECONCILED","plan="+id+"; status="+state+"; no target writes");
            return get(id,actor.userId());
        } catch(ApiException e){throw e;} catch(Exception e){throw ApiException.conflict("Could not establish a safe target outcome. Do not replay; check target access, locks and the reviewed plan.");}
    }
    private void rejectSameSourceObjects(DataSourceEntity source,DataSourceEntity target,TemenosWorkspace.Definition definition,List<TemenosTargetLoader.TargetTable> tables) {
        // Conservative even across different registrations/host aliases: identical
        // source object names require a distinct clone schema before any delivery.
        for(var destination:tables) for(var original:definition.tables())
            if(destination.schema()!=null && destination.table()!=null && destination.schema().equalsIgnoreCase(original.schema()) && destination.table().equalsIgnoreCase(original.physical()))
                throw ApiException.bad("Clone delivery cannot write to a source table; select a separate target schema/table");
    }
    Plan lifecyclePlan(String id) {
        var plan=get(id,actor().userId());
        if(!"COMMITTED".equals(plan.status())) throw ApiException.conflict("A verified committed clone delivery is required before reserving or maintaining its environment");
        return plan;
    }
    DataSourceEntity lifecycleTarget(Plan plan, TemenosExecutionService.Snapshot snapshot) {
        return lifecycleTarget(plan,snapshot,false);
    }
    DataSourceEntity lifecycleTarget(Plan plan, TemenosExecutionService.Snapshot snapshot,boolean recovery) {
        var saved=row(plan.id(),actor().userId());
        scope(snapshot,plan.tables());
        var original=executions.loadSnapshot(plan.executionId());
        if(!original.workspaceId().equals(snapshot.workspaceId()) || !original.definition().equals(snapshot.definition()))
            throw ApiException.bad("Lifecycle snapshots must use the same immutable reviewed workspace. Changed dictionaries, masking policies or graphs require a separately reviewed clone");
        var target=target(plan.targetDataSourceId());
        if(!configHash(target).equals(saved.get("target_config_hash"))) throw ApiException.conflict("Restore the reviewed target configuration before lifecycle recovery");
        if(recovery) return target; // Read-only reconciliation must remain possible if source registration drifts.
        var source=sources.getSourceCapable(snapshot.definition().dataSourceId());
        reviewedSource(snapshot,source); rejectSameSourceObjects(source,target,snapshot.definition(),plan.tables());
        if(!configHash(source).equals(saved.get("source_config_hash")) || !configHash(target).equals(saved.get("target_config_hash")))
            throw ApiException.conflict("Reviewed source/target registration changed. Restore the exact reviewed configuration before lifecycle operations");
        return target;
    }
}
