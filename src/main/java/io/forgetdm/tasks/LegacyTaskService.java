package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.businessentity.BusinessEntityEnterpriseService;
import io.forgetdm.common.ApiException;
import io.forgetdm.mapping.WorkflowService;
import io.forgetdm.provision.*;
import io.forgetdm.security.AccessContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Explicit, idempotent adoption. Legacy evidence is archived, never dispatched or passed to hooks. */
@Service
public class LegacyTaskService {
    private final JdbcTemplate jdbc;
    private final UnifiedTaskService tasks;
    private final BusinessEntityEnterpriseService enterprise;
    private final WorkflowService workflows;
    private final DataScopeJobService jobs;
    private final SyntheticGenService synthetic;
    private final ProvisioningService provision;
    private final FlowStudioService flows;
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    public LegacyTaskService(JdbcTemplate jdbc,UnifiedTaskService tasks,BusinessEntityEnterpriseService enterprise,WorkflowService workflows,
                             DataScopeJobService jobs,SyntheticGenService synthetic,ProvisioningService provision,FlowStudioService flows) {
        this.jdbc=jdbc;this.tasks=tasks;this.enterprise=enterprise;this.workflows=workflows;this.jobs=jobs;this.synthetic=synthetic;this.provision=provision;this.flows=flows;
    }
    public Map<String,Object> catalog() {
        var result=new LinkedHashMap<>(tasks.catalog());
        var plans=new ArrayList<Map<String,Object>>();
        for(Long id:jdbc.queryForList("SELECT id FROM be_entity_execution_plans ORDER BY id DESC",Long.class)) {
            try {
                var p=enterprise.executionPlan(id);
                plans.add(Map.of("id",id,"name",p.get("name"),"entityId",p.get("entityId"),"status",p.get("status"),"mode",p.get("mode")));
            } catch(ApiException hidden) { /* no private requirement or entity leak */ }
        }
        result.put("entityPlans",plans);
        result.put("pipelines",AccessContext.current().orElseThrow().hasPermission("mapping.run")?workflows.list().stream().map(w->Map.of("id",w.getId(),"name",w.getName())).toList():List.of());
        result.put("adoptions",jdbc.queryForList("SELECT engine,reference_id,task_id FROM tdm_task_adoptions WHERE owner_user_id=?",AccessContext.current().orElseThrow().userId()));
        return result;
    }
    @Transactional(timeout=60)
    public Map<String,Object> adopt(UnifiedTaskService.SaveRequest request) {
        var user=AccessContext.current().orElseThrow(()->ApiException.forbidden("Sign in first"));
        if(!user.hasPermission("datascope.manage"))throw ApiException.forbidden("Task management permission required");
        if(request==null || request.referenceId()==null || !Set.of("DATASCOPE","SYNTHETIC","ENTITY_PLAN","ENTITY_TEMPLATE","PIPELINE","API_FLOW").contains(Objects.toString(request.engine(),"")))
            throw ApiException.bad("Choose an existing saved definition to adopt");
        // Serializes same-owner adoption, including schedule transfer, without an external side effect.
        // Audit writes use their own transaction and reference this user by FK. A PostgreSQL
        // FOR UPDATE would block that FK check while this transaction waits for the audit.
        boolean postgres=Boolean.TRUE.equals(jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>)
                c->c.getMetaData().getDatabaseProductName().equalsIgnoreCase("PostgreSQL")));
        jdbc.queryForObject("SELECT id FROM forge_users WHERE id=? FOR "+(postgres?"NO KEY UPDATE":"UPDATE"),Long.class,user.userId());
        var old=jdbc.queryForList("SELECT task_id FROM tdm_task_adoptions WHERE engine=? AND reference_id=? AND owner_user_id=?",request.engine(),request.referenceId(),user.userId());
        if(!old.isEmpty())return tasks.get((String)old.get(0).get("task_id"));
        String cron=request.cron(),zone=request.zone();
        if("DATASCOPE".equals(request.engine())) {
            jobs.get(request.referenceId());
            var saved=jdbc.queryForMap("SELECT * FROM datascope_saved_jobs WHERE id=? FOR UPDATE",request.referenceId());
            if(Boolean.TRUE.equals(saved.get("schedule_enabled"))) {
                if(cron==null || cron.isBlank()){cron=(String)saved.get("schedule_cron");zone=(String)saved.get("schedule_zone");}
                jdbc.update("UPDATE datascope_saved_jobs SET schedule_enabled=FALSE,next_run_at=NULL WHERE id=?",request.referenceId());
            }
        }
        var task=tasks.save(null,new UnifiedTaskService.SaveRequest(request.name(),request.type(),request.engine(),request.referenceId(),request.entityId(),request.environmentId(),null,request.parameters(),request.hooks(),cron,zone));
        String id=(String)task.get("id");
        jdbc.update("INSERT INTO tdm_task_adoptions(engine,reference_id,owner_user_id,task_id) VALUES (?,?,?,?)",request.engine(),request.referenceId(),user.userId(),id);
        migrateHistory(id);
        return tasks.get(id);
    }
    @Transactional
    public Map<String,Object> migrateHistory(String taskId) {
        var task=tasks.get(taskId);String engine=(String)task.get("engine"),ref=(String)task.get("reference_id");
        List<Map<String,Object>> history=new ArrayList<>();
        switch(engine) {
            case "DATASCOPE" -> {
                var saved=jobs.get(ref);Set<Long> ids=new LinkedHashSet<>();
                if(saved.get("lastRunJobId") instanceof Number n)ids.add(n.longValue());
                for(var a:jdbc.queryForList("SELECT metadata FROM audit_events WHERE resource_type='DATASCOPE_SAVED_JOB' AND resource_id=? AND action='DATASCOPE_JOB_RUN' AND owner_user_id=?",ref,task.get("owner_user_id"))) {
                    try{var n=json.readTree(Objects.toString(a.get("metadata"),"{}"));if(n.path("runId").canConvertToLong())ids.add(n.path("runId").longValue());}catch(Exception malformed){/* old incomplete audit is not invented */}
                }
                for(var id:ids)try{var run=provision.get(id);var entry=new LinkedHashMap<String,Object>();entry.put("id",String.valueOf(id));entry.put("status",run.getStatus());entry.put("createdAt",run.getCreatedAt());history.add(entry);}catch(ApiException hidden){}
            }
            case "SYNTHETIC" -> {
                synthetic.savedJob(ref);
                for(String id:jdbc.queryForList("SELECT DISTINCT job_id FROM synthetic_generation_lineage WHERE saved_job_id=? AND LOWER(owner_username)=LOWER(?)",String.class,ref,AccessContext.current().orElseThrow().username()))
                    try{history.add(synthetic.generateJob(id));}catch(ApiException hidden){}
            }
            case "API_FLOW" -> history.addAll(flows.taskHistory(ref));
            case "ENTITY_PLAN" -> {var plan=enterprise.executionPlan(Long.valueOf(ref));var entry=new LinkedHashMap<String,Object>();entry.put("id",ref);entry.put("status",plan.get("status"));entry.put("createdAt",plan.get("createdAt"));history.add(entry);}
            case "PIPELINE" -> {
                var wf=workflows.get(Long.valueOf(ref));
                if(wf.getLastRunJson()!=null)try {
                    var run=json.readTree(wf.getLastRunJson());
                    if(run.has("status"))history.add(Map.of("id","legacy-"+UUID.nameUUIDFromBytes(wf.getLastRunJson().getBytes(java.nio.charset.StandardCharsets.UTF_8)),"status",run.path("status").asText(),"createdAt",run.path("startedAt").asText(),"message","Only the last legacy pipeline execution was retained by the old engine"));
                }catch(Exception malformed){throw ApiException.bad("The legacy pipeline history is unreadable");}
            }
            default -> { }
        }
        int imported=0;
        for(var run:history) {
            String child=Objects.toString(run.getOrDefault("id",run.get("runId")),null);if(child==null)continue;
            String key="legacy:"+UUID.nameUUIDFromBytes((engine+":"+child).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if(jdbc.queryForObject("SELECT COUNT(*) FROM tdm_task_runs WHERE task_id=? AND (request_key=? OR engine_run_id=?)",Long.class,taskId,key,child)>0)continue;
            var evidence=new LinkedHashMap<>(UnifiedTaskService.evidence(run));
            java.time.Instant started=startedAt(run.get("createdAt"));
            evidence.put("importedAt",java.time.Instant.now().toString());
            if(started!=null)evidence.put("originalCreatedAt",started.toString());
            jdbc.update("INSERT INTO tdm_task_runs(id,task_id,task_revision,requested_by,request_key,status,engine,engine_run_id,config_json,hooks_json,result_json,message,created_at) VALUES (?,?,?,?,?,'ARCHIVED',?,?,?,'[]',?,?,?)",
                    UUID.randomUUID().toString(),taskId,task.get("revision"),task.get("owner_user_id"),key,engine,child,"{}",write(evidence),
                    "Imported legacy evidence; no work or hooks replayed. "+(started==null?"Original time unavailable; timestamp is import time.":"Original execution time retained."),java.sql.Timestamp.from(started==null?java.time.Instant.now():started));imported++;
        }
        return Map.of("imported",imported,"retained",jdbc.queryForObject("SELECT COUNT(*) FROM tdm_task_runs WHERE task_id=?",Long.class,taskId));
    }
    private static java.time.Instant startedAt(Object value){
        if(value instanceof java.sql.Timestamp t)return t.toInstant();
        if(value instanceof java.time.Instant i)return i;
        if(value instanceof java.time.OffsetDateTime o)return o.toInstant();
        try{return java.time.Instant.parse(Objects.toString(value,""));}catch(Exception missing){return null;}
    }
    private String write(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
}
