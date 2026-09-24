package io.forgetdm.discovery;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.TemenosTargetLoader;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.security.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Explicit nonproduction XML-only lifecycle. Retained snapshots are evidence, not database backups. */
@Service
public class TemenosCloneLifecycleService {
    public record Reserve(String deliveryPlanId, String name, boolean confirmed) {}
    public record Name(String name) {}
    public record Change(String executionId, String bookmarkId) {}
    public record Confirm(boolean confirmed) {}
    public record Bookmark(String id, String name, String executionId, String createdAt) {}
    public record Operation(String id, String kind, String status, String beforeExecutionId, String afterExecutionId, String message, String createdAt) {}
    public record Environment(String id, String name, String status, String deliveryPlanId, String currentExecutionId,
                              String activeOperationId, List<Bookmark> bookmarks, List<Operation> operations) {}
    private final JdbcTemplate jdbc;
    private final TemenosExecutionService executions;
    private final TemenosDeliveryService deliveries;
    private final ConnectionFactory connections;
    private final AuditService audit;
    private final TransactionTemplate transactions;
    private final TemenosCloneGuard guard;
    public TemenosCloneLifecycleService(JdbcTemplate jdbc, TemenosExecutionService executions, TemenosDeliveryService deliveries, ConnectionFactory connections, AuditService audit) {
        this.jdbc=jdbc; this.executions=executions; this.deliveries=deliveries; this.connections=connections; this.audit=audit;
        this.transactions=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource())));
        this.guard=new TemenosCloneGuard(jdbc);
    }
    private AccessPrincipal actor() {
        var actor=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));
        if(!actor.isAdmin()) throw ApiException.forbidden("Clone lifecycle is an administrator-only nonproduction pilot");
        for(String permission:List.of("provision.run","discovery.manage","datasource.read")) if(!actor.hasPermission(permission)) throw ApiException.forbidden("Permission required: "+permission);
        return actor;
    }
    private String name(String value) {
        if(value==null || value.isBlank() || value.length()>120) throw ApiException.bad("Choose a name of 1–120 characters");
        return value.trim();
    }
    private Timestamp now(){return Timestamp.from(Instant.now());}
    private Map<String,Object> row(String id) {
        var actor=actor();
        var rows=jdbc.queryForList("SELECT * FROM temenos_clone_environment WHERE id=? AND owner_user_id=?",id,actor.userId());
        if(rows.isEmpty()) throw ApiException.notFound("Reserved clone not found");
        return rows.get(0);
    }
    public Environment get(String id) {
        var row=row(id);
        // Current source permissions remain necessary even for retained snapshot metadata.
        if(!"RELEASED".equals(row.get("status"))) executions.get((String)row.get("current_execution_id"));
        return new Environment(id,(String)row.get("name"),(String)row.get("status"),(String)row.get("delivery_plan_id"),(String)row.get("current_execution_id"),(String)row.get("active_operation_id"),
                jdbc.queryForList("SELECT * FROM temenos_clone_bookmark WHERE clone_id=? ORDER BY created_at",id).stream().map(b->new Bookmark((String)b.get("id"),(String)b.get("name"),(String)b.get("execution_id"),String.valueOf(b.get("created_at")))).toList(),
                jdbc.queryForList("SELECT * FROM temenos_clone_operation WHERE clone_id=? ORDER BY created_at DESC",id).stream().map(o->new Operation((String)o.get("id"),(String)o.get("kind"),(String)o.get("status"),(String)o.get("before_execution_id"),(String)o.get("after_execution_id"),(String)o.get("message"),String.valueOf(o.get("created_at")))).toList());
    }
    public List<Environment> list(String workspaceId) {
        var actor=actor(); List<Environment> result=new ArrayList<>();
        for(String id:jdbc.queryForList("SELECT e.id FROM temenos_clone_environment e JOIN temenos_execution x ON x.id=e.current_execution_id WHERE e.owner_user_id=? AND x.workspace_id=? ORDER BY e.created_at DESC",String.class,actor.userId(),workspaceId)) {
            try { result.add(get(id)); } catch(ApiException unavailable) { /* Revoked source or expired released payload. */ }
        }
        return List.copyOf(result);
    }
    private void hold(String clone,String execution) {
        // FK prevents a racing retention sweep from deleting newly pinned evidence.
        jdbc.update("INSERT INTO temenos_snapshot_hold(clone_id,execution_id) SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM temenos_snapshot_hold WHERE clone_id=? AND execution_id=?)",clone,execution,clone,execution);
    }
    private void bookmark(String clone,String execution,String name) {
        hold(clone,execution);
        jdbc.update("INSERT INTO temenos_clone_bookmark(id,clone_id,execution_id,name,created_at) VALUES(?,?,?,?,?)",UUID.randomUUID().toString(),clone,execution,name,now());
    }
    public Environment reserve(Reserve request) {
        var actor=actor();
        if(request==null || !request.confirmed()) throw ApiException.bad("Confirm reservation of the whole reviewed target table scope");
        String label=name(request.name()); var plan=deliveries.lifecyclePlan(request.deliveryPlanId());
        var snapshot=executions.loadSnapshot(plan.executionId()); var target=deliveries.lifecycleTarget(plan,snapshot);
        try(var locked=guard.lock(plan.tables())) {
            guard.requireReservation(plan.tables(),null);
            try(var c=connections.open(target)) {
                if(!"RECONCILED".equals(TemenosTargetLoader.recover(c,plan.tables(),snapshot.result().records(),plan.fingerprint()).status()))
                    throw ApiException.conflict("Target no longer matches its committed snapshot. Reservation requires verified baseline evidence; no changes were made");
            }
            String id=UUID.randomUUID().toString();
            transactions.executeWithoutResult(tx->{
                jdbc.update("INSERT INTO temenos_clone_environment(id,owner_user_id,delivery_plan_id,name,current_execution_id,status,created_at,updated_at) VALUES(?,?,?,?,?,'RESERVED',?,?)",id,actor.userId(),plan.id(),label,plan.executionId(),now(),now());
                for(String key:TemenosCloneGuard.keys(plan.tables())) jdbc.update("INSERT INTO temenos_target_reservation(scope_key,clone_id) VALUES(?,?)",key,id);
                bookmark(id,plan.executionId(),"Initial verified baseline");
            });
            audit.log(actor.username(),"TEMENOS_CLONE_RESERVED","clone="+id+"; plan="+plan.id()+"; whole-table reservation; no target writes");
            return get(id);
        }catch(ApiException e){throw e;}catch(Exception e){throw ApiException.conflict("Reservation could not complete. Refresh clone history before retrying; no application data was modified");}
    }
    private void idle(Map<String,Object> clone) {
        if(!"RESERVED".equals(clone.get("status")) || clone.get("active_operation_id")!=null) throw ApiException.conflict("Clone is released, busy or uncertain. Reconcile its active operation before changing it");
    }
    public Environment addBookmark(String id,Name request) {
        String label=name(request==null?null:request.name()); var clone=row(id); var plan=deliveries.lifecyclePlan((String)clone.get("delivery_plan_id"));
        try(var locked=guard.lock(plan.tables())) {
            clone=row(id); idle(clone); guard.requireReservation(plan.tables(),id);
            String current=(String)clone.get("current_execution_id"); var snapshot=executions.loadSnapshot(current);
            var target=deliveries.lifecycleTarget(plan,snapshot);
            try(var c=connections.open(target)) {
                if(!"RECONCILED".equals(TemenosTargetLoader.recover(c,plan.tables(),snapshot.result().records(),plan.fingerprint()).status())) throw ApiException.conflict("Target drift prevents a verified bookmark");
            }
            transactions.executeWithoutResult(tx->bookmark(id,current,label));
            audit.log(actor().username(),"TEMENOS_CLONE_BOOKMARKED","clone="+id+"; execution="+current);
            return get(id);
        }catch(ApiException e){throw e;}catch(Exception e){throw ApiException.conflict("Could not verify and bookmark this clone");}
    }
    public Environment planChange(String id,Change request) {
        if(request==null || (request.executionId()==null)==(request.bookmarkId()==null)) throw ApiException.bad("Choose exactly one fresh snapshot or retained bookmark");
        var clone=row(id); var plan=deliveries.lifecyclePlan((String)clone.get("delivery_plan_id"));
        try(var locked=guard.lock(plan.tables())) {
            clone=row(id); idle(clone); guard.requireReservation(plan.tables(),id);
            String desired=request.executionId(); String kind="REFRESH";
            if(request.bookmarkId()!=null) {
                var bookmarks=jdbc.queryForList("SELECT execution_id FROM temenos_clone_bookmark WHERE id=? AND clone_id=?",String.class,request.bookmarkId(),id);
                if(bookmarks.size()!=1) throw ApiException.notFound("Bookmark does not belong to this clone");
                desired=bookmarks.get(0); kind="REWIND";
            }
            String beforeId=(String)clone.get("current_execution_id");
            if(beforeId.equals(desired)) throw ApiException.bad("The clone already uses this snapshot");
            var before=executions.loadSnapshot(beforeId); var after=executions.loadSnapshot(desired);
            var target=deliveries.lifecycleTarget(plan,after); deliveries.lifecycleTarget(plan,before);
            TemenosTargetLoader.requireSameKeys(before.result().records(),after.result().records());
            try(var c=connections.open(target)) {
                if(!plan.fingerprint().equals(TemenosTargetLoader.inspect(c,plan.tables(),after.result().records()).fingerprint())) throw ApiException.conflict("Target metadata drift; lifecycle operation blocked");
            }
            String operationId=UUID.randomUUID().toString(), afterId=desired, operationKind=kind;
            transactions.executeWithoutResult(tx->{
                hold(id,beforeId); hold(id,afterId);
                jdbc.update("INSERT INTO temenos_clone_operation(id,clone_id,before_execution_id,after_execution_id,kind,status,message,created_at,updated_at) VALUES(?,?,?,?,?,'READY',?,?,?)",operationId,id,beforeId,afterId,operationKind,"Frozen XML-only change planned. Exact baseline comparison and confirmation required before writes.",now(),now());
            });
            audit.log(actor().username(),"TEMENOS_CLONE_CHANGE_PLANNED","clone="+id+"; operation="+operationId+"; kind="+kind+"; no target writes");
            return get(id);
        }catch(ApiException e){throw e;}catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());}catch(Exception e){throw ApiException.bad("Change preflight failed; no target writes were performed");}
    }
    public Environment apply(String cloneId,String operationId,Confirm confirmation) {
        if(confirmation==null || !confirmation.confirmed()) throw ApiException.bad("Explicitly confirm the reviewed XML refresh or rewind");
        return operate(cloneId,operationId,false);
    }
    public Environment reconcile(String cloneId,String operationId) { return operate(cloneId,operationId,true); }
    private Environment operate(String id,String operationId,boolean recovery) {
        var clone=row(id); var plan=deliveries.lifecyclePlan((String)clone.get("delivery_plan_id"));
        try(var locked=guard.lock(plan.tables())) {
            clone=row(id); guard.requireReservation(plan.tables(),id);
            var rows=jdbc.queryForList("SELECT * FROM temenos_clone_operation WHERE id=? AND clone_id=?",operationId,id);
            if(rows.isEmpty()) throw ApiException.notFound("Clone operation not found");
            var op=rows.get(0); String beforeId=(String)op.get("before_execution_id"),afterId=(String)op.get("after_execution_id");
            if(recovery) {
                if(!operationId.equals(clone.get("active_operation_id")) || !Set.of("APPLYING","UNCERTAIN").contains(op.get("status"))) throw ApiException.conflict("Only the active uncertain/interrupted operation can be reconciled");
            } else {
                idle(clone);
                if(!Set.of("READY","ROLLED_BACK").contains(op.get("status")) || !beforeId.equals(clone.get("current_execution_id"))) throw ApiException.conflict("This plan is stale or already applied. Review a new change against the current baseline");
            }
            var before=executions.loadSnapshot(beforeId); var after=executions.loadSnapshot(afterId);
            var target=deliveries.lifecycleTarget(plan,after,recovery);
            deliveries.lifecycleTarget(plan,before,recovery);
            if(!recovery) transactions.executeWithoutResult(tx->{
                jdbc.update("UPDATE temenos_clone_operation SET status='APPLYING',updated_at=? WHERE id=?",now(),operationId);
                jdbc.update("UPDATE temenos_clone_environment SET status='BUSY',active_operation_id=?,updated_at=? WHERE id=?",operationId,now(),id);
            });
            boolean invoked=false;
            try(var c=connections.open(target)) {
                invoked=true;
                var result=TemenosTargetLoader.refresh(c,plan.tables(),before.result().records(),after.result().records(),plan.fingerprint(),recovery);
                String status=Set.of("COMMITTED","RECONCILED").contains(result.status())?"COMMITTED":Set.of("ROLLED_BACK","SAFE_TO_RETRY").contains(result.status())?"ROLLED_BACK":"UNCERTAIN";
                audit.log(actor().username(),"TEMENOS_CLONE_CHANGE_"+status,"clone="+id+"; operation="+operationId+"; recovery="+recovery);
                finish(id,operationId,beforeId,afterId,status,result.message());
            } catch(Exception failure) {
                finish(id,operationId,beforeId,afterId,invoked||recovery?"UNCERTAIN":"ROLLED_BACK",invoked||recovery?"Outcome uncertain. Reconcile the exact frozen states; no replay permitted.":"Target operation was not invoked. Review connectivity before explicit retry.");
            }
            return get(id);
        }catch(ApiException e){throw e;}catch(Exception e){throw ApiException.conflict("Lifecycle status could not be established. Refresh history and reconcile; do not replay the operation.");}
    }
    private void finish(String clone,String op,String before,String after,String status,String message) {
        transactions.executeWithoutResult(tx->{
            jdbc.update("UPDATE temenos_clone_operation SET status=?,message=?,updated_at=? WHERE id=?",status,message,now(),op);
            jdbc.update("UPDATE temenos_clone_environment SET status=?,current_execution_id=?,active_operation_id=?,updated_at=? WHERE id=?",status.equals("UNCERTAIN")?"UNCERTAIN":"RESERVED",status.equals("COMMITTED")?after:before,status.equals("UNCERTAIN")?op:null,now(),clone);
        });
    }
    public Environment release(String id,Confirm confirmation) {
        if(confirmation==null || !confirmation.confirmed()) throw ApiException.bad("Confirm release of reservation and retained snapshot holds; target rows will remain unchanged");
        var clone=row(id); var plan=deliveries.lifecyclePlan((String)clone.get("delivery_plan_id"));
        try(var locked=guard.lock(plan.tables())) {
            clone=row(id); idle(clone); guard.requireReservation(plan.tables(),id);
            transactions.executeWithoutResult(tx->{
                jdbc.update("UPDATE temenos_clone_environment SET status='RELEASED',updated_at=? WHERE id=?",now(),id);
                jdbc.update("DELETE FROM temenos_target_reservation WHERE clone_id=?",id);
                jdbc.update("DELETE FROM temenos_snapshot_hold WHERE clone_id=?",id);
            });
            audit.log(actor().username(),"TEMENOS_CLONE_RELEASED","clone="+id+"; target rows unchanged; normal retention restored");
            return get(id);
        }catch(ApiException e){throw e;}catch(Exception e){throw ApiException.conflict("Release could not complete. Refresh status; no application data was deleted");}
    }
}
