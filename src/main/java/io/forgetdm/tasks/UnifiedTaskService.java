package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.*;
import io.forgetdm.common.ApiException;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.provision.*;
import io.forgetdm.security.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** One durable task/run contract over the existing engines. Their authorization/approval remains authoritative. */
@Service
public class UnifiedTaskService {
    public record SaveRequest(String name,String type,String engine,String referenceId,Long entityId,Long environmentId,
                              Integer revision,ObjectNode parameters,List<TaskHookService.Hook> hooks,String cron,String zone) {}
    public record RunRequest(String requestKey,Boolean previewOnly,Long previewRunId,String selectionPreviewId) {
        public RunRequest(String key,Boolean preview,Long previewRun){this(key,preview,previewRun,null);}
    }
    private final JdbcTemplate jdbc; private final EnvironmentService environments;
    private final DataScopeJobService dataScope; private final SyntheticGenService synthetic;
    private final ProvisioningService provision; private final BusinessEntityEnterpriseService enterprise;
    private final BusinessEntityLifecycleService lifecycle; private final BusinessEntityReservationService reservations;
    private final FlowStudioService flows; private final TaskHookService hooks;
    private final AccessControlService access; private final AuditService audit;
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private BusinessEntityCapsuleService capsules;
    private IndexedExtractService extracts;
    private TaskPipelineService pipelines;
    private IndexedTaskService indexedTasks;
    @org.springframework.beans.factory.annotation.Autowired
    public void setIndexedTasks(IndexedTaskService service){this.indexedTasks=service;}
    @org.springframework.beans.factory.annotation.Autowired
    public void setPipelines(TaskPipelineService pipelines){this.pipelines=pipelines;}
    @org.springframework.beans.factory.annotation.Autowired
    public void setExtracts(IndexedExtractService extracts){this.extracts=extracts;}
    @org.springframework.beans.factory.annotation.Autowired
    public void setCapsules(BusinessEntityCapsuleService capsules){this.capsules=capsules;}
    private static final Set<String> ENGINES=Set.of("DATASCOPE","SYNTHETIC","ENTITY_PLAN","ENTITY_TEMPLATE","PIPELINE","API_FLOW","CLONE","RELOAD","DELETE","RESERVE","INDEX_EXTRACT","INDEX_CLONE","INDEX_RELOAD");
    private static final Set<String> PREVIEW_ENGINES=Set.of("CLONE","RELOAD","DELETE","INDEX_CLONE","INDEX_RELOAD");
    public UnifiedTaskService(JdbcTemplate jdbc,EnvironmentService environments,DataScopeJobService dataScope,SyntheticGenService synthetic,
                              ProvisioningService provision,BusinessEntityEnterpriseService enterprise,BusinessEntityLifecycleService lifecycle,
                              BusinessEntityReservationService reservations,FlowStudioService flows,TaskHookService hooks,AccessControlService access,AuditService audit) {
        this.jdbc=jdbc;this.environments=environments;this.dataScope=dataScope;this.synthetic=synthetic;this.provision=provision;
        this.enterprise=enterprise;this.lifecycle=lifecycle;this.reservations=reservations;this.flows=flows;this.hooks=hooks;this.access=access;this.audit=audit;
    }
    private AccessPrincipal caller(String permission) {
        var p=AccessContext.current().orElseThrow(()->ApiException.forbidden("Sign in first"));
        if(!p.hasPermission(permission)) throw ApiException.forbidden("Missing permission: "+permission);return p;
    }
    public List<Map<String,Object>> list() {
        var p=caller("datascope.read");
        var rows=jdbc.queryForList("SELECT * FROM tdm_tasks WHERE owner_user_id=? ORDER BY updated_at DESC",p.userId());
        return rows.stream().filter(t->{try{if(t.get("environment_id")!=null)environments.get(number(t.get("environment_id")));return true;}catch(ApiException denied){return false;}}).toList();
    }
    public Map<String,Object> get(String id) {
        var p=caller("datascope.read");var rows=jdbc.queryForList("SELECT * FROM tdm_tasks WHERE id=? AND owner_user_id=?",id,p.userId());
        if(rows.isEmpty()) throw ApiException.notFound("Task not found or not owned by you");
        var task=rows.get(0); if(task.get("environment_id")!=null)environments.get(number(task.get("environment_id")));return task;
    }
    public Map<String,Object> catalog() {
        var p=caller("datascope.read");
        return Map.of("dataScopeJobs",dataScope.list(),"generationJobs",p.hasPermission("synthetic.read")?synthetic.savedJobs():List.of(),"flows",flows.list());
    }
    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> save(String id,SaveRequest request) {
        var p=caller("datascope.manage");
        if(request==null || request.name()==null || request.name().isBlank() || request.name().length()>200 || !ENGINES.contains(Objects.toString(request.engine(),"")))
            throw ApiException.bad("Choose a name and supported task engine");
        if(id!=null && get(id).get("busy_run_id")!=null)throw ApiException.conflict("Wait for the current run before editing this task");
        String type=taskType(request.engine());
        if(!type.equals(request.type())) throw ApiException.bad("Task type must be "+type+" for this engine");
        ObjectNode parameters=request.parameters()==null?json.createObjectNode():request.parameters().deepCopy();
        io.forgetdm.apiflow.FlowDefinitionValidator.rejectSecrets(parameters);
        Set<String> allowed=switch(request.engine()) {
            case "CLONE","RELOAD" -> Set.of("count","instanceId","versionNo","targetDataSourceId","targetSchema");
            case "DELETE" -> Set.of("count","instanceId","businessKeys","targetDataSourceId","targetSchema");
            case "RESERVE" -> Set.of("count","ttlHours");
            case "API_FLOW" -> Set.of("count","inputs");
            case "INDEX_EXTRACT" -> Set.of("count","selection");
            case "INDEX_CLONE","INDEX_RELOAD" -> Set.of("count","selection","targetDataSourceId","targetSchema");
            default -> Set.of("count");
        };
        parameters.fieldNames().forEachRemaining(key->{if(!allowed.contains(key))throw ApiException.bad("Unsupported task parameter: "+key);});
        if(parameters.has("count") && (!parameters.get("count").isIntegralNumber() || !parameters.get("count").canConvertToInt()))throw ApiException.bad("Count must be a whole number");
        int count=parameters.path("count").asInt(1); if(count<1)throw ApiException.bad("Count must be positive");
        if(parameters.has("ttlHours") && (!parameters.get("ttlHours").isIntegralNumber() || !parameters.get("ttlHours").canConvertToInt()))throw ApiException.bad("Reservation hours must be a whole number");
        if(parameters.toString().length()>50000)throw ApiException.bad("Task parameters are too large");
        if(parameters.has("inputs") && !"API_FLOW".equals(request.engine()))throw ApiException.bad("Inputs are only supported on flow tasks");
        if(!"API_FLOW".equals(request.engine())) {
            if(request.environmentId()==null)throw ApiException.bad("Choose an environment");
            environments.authorize(request.environmentId(),action(request.engine()),count,"RESERVE".equals(request.engine())?parameters.path("ttlHours").asInt(24):null);
        }
        validateReference(request.engine(),request.referenceId(),request.entityId());
        Long taskEntity=request.entityId();
        if(Set.of("ENTITY_PLAN","ENTITY_TEMPLATE").contains(request.engine()))taskEntity=number(enterprise.executionPlan(parseId(request.referenceId())).get("entityId"));
        validateLifecycleParameters(request.engine(),request.entityId(),parameters);
        if("PIPELINE".equals(request.engine()))pipelines.freeze(parseId(request.referenceId()),request.environmentId(),count);
        if(request.engine().startsWith("INDEX_"))extracts.validate(request.entityId(),parameters);
        if("DATASCOPE".equals(request.engine())) {
            // Serialize adoption with the legacy schedule editor. A second scheduler must not remain enabled.
            var legacy=jdbc.queryForList("SELECT schedule_enabled FROM datascope_saved_jobs WHERE id=? FOR UPDATE",request.referenceId());
            if(legacy.isEmpty())throw ApiException.notFound("Saved job no longer exists");
            if(Boolean.TRUE.equals(legacy.get(0).get("schedule_enabled")))
                throw ApiException.conflict("Disable the old saved-job schedule before adopting it as a Task");
        }
        var configuredHooks=request.hooks()==null?List.<TaskHookService.Hook>of():request.hooks();hooks.validate(configuredHooks);
        Instant next=null;
        if(request.cron()!=null && !request.cron().isBlank()) {
            if(PREVIEW_ENGINES.contains(request.engine()) || "ENTITY_PLAN".equals(request.engine()))throw ApiException.bad("This task requires a fresh preview or approved plan and cannot be scheduled");
            next=next(request.cron(),request.zone());
            // Existing DataScope schedules must be explicitly disabled before adoption; never silently double-run.
            if("DATASCOPE".equals(request.engine()) && Boolean.TRUE.equals(dataScope.get(request.referenceId()).get("scheduleEnabled")))
                throw ApiException.conflict("Disable the old saved-job schedule before enabling the unified task schedule");
        }
        String config=parameters.toString(),hookJson=write(configuredHooks);
        if(id==null) {
            id=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO tdm_tasks(id,name,task_type,engine,reference_id,entity_id,environment_id,owner_user_id,config_json,hooks_json,schedule_cron,schedule_zone,next_run_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id,request.name().trim(),type,request.engine(),request.referenceId(),taskEntity,request.environmentId(),p.userId(),config,hookJson,request.cron(),request.zone(),ts(next));
        } else if(jdbc.update("UPDATE tdm_tasks SET name=?,task_type=?,engine=?,reference_id=?,entity_id=?,environment_id=?,config_json=?,hooks_json=?,schedule_cron=?,schedule_zone=?,next_run_at=?,revision=revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND revision=? AND busy_run_id IS NULL",
                request.name().trim(),type,request.engine(),request.referenceId(),taskEntity,request.environmentId(),config,hookJson,request.cron(),request.zone(),ts(next),id,request.revision())!=1)
            throw ApiException.conflict("Task changed; reload before saving");
        audit.log(p.username(),"TASK_SAVED","task="+id);return get(id);
    }
    private void validateReference(String engine,String ref,Long entityId) {
        switch(engine) {
            case "DATASCOPE" -> dataScope.get(ref);
            case "SYNTHETIC" -> {caller("synthetic.read");synthetic.savedJob(ref);}
            case "ENTITY_PLAN" -> enterprise.executionPlan(parseId(ref));
            case "ENTITY_TEMPLATE" -> {var p=enterprise.executionPlan(parseId(ref));if(!"TEMPLATE".equals(p.get("mode")))throw ApiException.bad("Choose a saved entity job template");}
            case "PIPELINE" -> {caller("mapping.run");}
            case "API_FLOW" -> {var f=flows.get(ref);if(!"PUBLISHED".equals(f.get("status")))throw ApiException.bad("Publish the flow first");if("AGENT".equals(f.get("kind")))throw ApiException.bad("Task flows cannot collect session AI credentials; choose an API flow");}
            default -> {if(entityId==null)throw ApiException.bad("Choose a business entity");}
        }
    }
    private void validateLifecycleParameters(String engine,Long entityId,ObjectNode parameters) {
        if(Set.of("CLONE","RELOAD").contains(engine)) {
            if(!parameters.path("instanceId").isIntegralNumber() || parameters.path("instanceId").asLong()<1
                    || !parameters.path("versionNo").isIntegralNumber() || parameters.path("versionNo").asInt()<1)
                throw ApiException.bad("Choose a captured entity and saved version");
            if(capsules!=null && !Objects.equals(entityId,capsules.detail(parameters.path("instanceId").asLong()).instance().getEntityId()))
                throw ApiException.bad("The capsule does not belong to the selected business entity");
        }
        if(PREVIEW_ENGINES.contains(engine) && (!parameters.path("targetDataSourceId").isIntegralNumber()
                || parameters.path("targetDataSourceId").asLong()<1 || parameters.path("targetSchema").asText().isBlank()))
            throw ApiException.bad("Choose an explicit environment destination and schema");
        if("DELETE".equals(engine) && (!parameters.path("businessKeys").isArray() || parameters.path("businessKeys").isEmpty()))
            throw ApiException.bad("Select business keys for deletion");
    }
    public List<Map<String,Object>> history(String id) {return history(id,0);}
    public List<Map<String,Object>> history(String id,int offset) {
        get(id);if(offset<0)throw ApiException.bad("History offset cannot be negative");
        return jdbc.queryForList("SELECT * FROM tdm_task_runs WHERE task_id=? ORDER BY created_at DESC,id DESC LIMIT 200 OFFSET ?",id,offset);
    }
    public Map<String,Object> runDetail(String taskId,String runId) {
        get(taskId);var rows=jdbc.queryForList("SELECT * FROM tdm_task_runs WHERE task_id=? AND id=?",taskId,runId);
        if(rows.isEmpty())throw ApiException.notFound("Run not found");var result=rows.get(0);result.put("hooks",hooks.history(runId));
        if(Set.of("INDEX_CLONE","INDEX_RELOAD").contains(result.get("engine")))result.put("selectionSteps",indexedTasks.steps(runId));
        return result;
    }
    public byte[] download(String taskId,String runId) {
        caller("provision.run");var run=runDetail(taskId,runId);
        if(!"INDEX_EXTRACT".equals(run.get("engine")) || !Set.of("SUCCEEDED","COMPLETED","HOOKS_RUNNING","HOOKS_FAILED").contains(run.get("status")))
            throw ApiException.conflict("Only a successful indexed extract has a JSON download");
        var frozen=read(run.get("config_json"));
        var manifest=convert(frozen.path("parameters").path("extractManifest"),IndexedExtractService.Manifest.class);
        environments.authorize(frozen.path("environment_id").longValue(),EnvironmentService.Action.EXTRACT,manifest.capsules().size(),null);
        byte[] output=extracts.download(manifest,runId);
        audit.log(AccessContext.current().orElseThrow().username(),"TASK_EXTRACT_DOWNLOADED","task="+taskId+" run="+runId);
        return output;
    }
    public Map<String,Object> run(String id,RunRequest request) {
        var p=caller("provision.run");var task=get(id);
        if(request==null || request.requestKey()==null || !request.requestKey().matches("[A-Za-z0-9:_-]{1,100}"))throw ApiException.bad("A unique requestKey is required");
        var prior=jdbc.queryForList("SELECT id FROM tdm_task_runs WHERE task_id=? AND request_key=?",id,request.requestKey());
        if(!prior.isEmpty())return runDetail(id,(String)prior.get(0).get("id"));
        ObjectNode parameters=(ObjectNode)read(task.get("config_json"));
        String engine=(String)task.get("engine");Long env=number(task.get("environment_id"));
        if(Boolean.TRUE.equals(request.previewOnly()) && !PREVIEW_ENGINES.contains(engine))throw ApiException.bad("Only lifecycle tasks use previews");
        if(Set.of("CLONE","RELOAD","DELETE").contains(engine) && !Boolean.TRUE.equals(request.previewOnly()) && request.previewRunId()==null)
            throw ApiException.bad("Preview this lifecycle task and provide its previewRunId before execution");
        if(env!=null)environments.authorize(env,action(engine),parameters.path("count").asInt(1),"RESERVE".equals(engine)?parameters.path("ttlHours").asInt(24):null);
        validateReference(engine,(String)task.get("reference_id"),number(task.get("entity_id")));
        validateLifecycleParameters(engine,number(task.get("entity_id")),parameters);
        // Read-only preparation freezes exact indexed versions before any run is dispatched.
        // Failures here are safely rejected, not marked as an uncertain external write.
        if(Set.of("INDEX_CLONE","INDEX_RELOAD").contains(engine) && !Boolean.TRUE.equals(request.previewOnly())) {
            if(request.selectionPreviewId()==null)throw ApiException.bad("Preview the indexed selection before execution");
            var previous=runDetail(id,request.selectionPreviewId());
            if(!"PREVIEW".equals(previous.get("status")) || !Objects.equals(previous.get("task_revision"),task.get("revision")))throw ApiException.conflict("Preview is not current or already consumed");
            parameters=(ObjectNode)read(previous.get("config_json")).path("parameters");
        } else if(engine.startsWith("INDEX_"))parameters.set("extractManifest",json.valueToTree(extracts.freeze(number(task.get("entity_id")),parameters)));
        if("PIPELINE".equals(engine))parameters.set("pipelineSteps",json.valueToTree(pipelines.freeze(parseId((String)task.get("reference_id")),env,parameters.path("count").asInt(1))));
        String run=UUID.randomUUID().toString();
        ObjectNode frozen=json.valueToTree(task);frozen.set("parameters",parameters);
        try {jdbc.update("INSERT INTO tdm_task_runs(id,task_id,task_revision,requested_by,request_key,status,engine,config_json,hooks_json) VALUES (?,?,?,?,?,'SUBMITTING',?,?,?)",
                run,id,task.get("revision"),p.userId(),request.requestKey(),engine,write(frozen),task.get("hooks_json"));}
        catch(org.springframework.dao.DuplicateKeyException duplicate){return runDetail(id,jdbc.queryForObject("SELECT id FROM tdm_task_runs WHERE task_id=? AND request_key=?",String.class,id,request.requestKey()));}
        if(jdbc.update("UPDATE tdm_tasks SET busy_run_id=? WHERE id=? AND revision=? AND busy_run_id IS NULL",run,id,task.get("revision"))!=1) {
            complete(run,id,"BLOCKED",null,"Task changed or another run is active; no execution was dispatched");return runDetail(id,run);
        }
        try {
            if(Set.of("INDEX_CLONE","INDEX_RELOAD").contains(engine) && !Boolean.TRUE.equals(request.previewOnly()) && jdbc.update("UPDATE tdm_task_runs SET status='PREVIEW_CONSUMED' WHERE id=? AND task_id=? AND status='PREVIEW'",request.selectionPreviewId(),id)!=1) {
                complete(run,id,"BLOCKED",null,"Preview already consumed; no execution dispatched");return runDetail(id,run);
            }
            Map<String,Object> result=dispatch(task,parameters,request,run);
            String child=Objects.toString(result.getOrDefault("runId",result.get("id")),null);
            String status=Objects.toString(result.get("status"),"RUNNING");
            jdbc.update("UPDATE tdm_task_runs SET status=?,engine_run_id=?,result_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    Boolean.TRUE.equals(request.previewOnly())?"PREVIEW":PREVIEW_ENGINES.contains(engine) || Set.of("RESERVE","INDEX_EXTRACT").contains(engine)?status:"RUNNING",child,write(evidence(result)),run);
            if(Boolean.TRUE.equals(request.previewOnly())) complete(run,id,"BLOCKED".equals(status)?"BLOCKED":"PREVIEW",write(evidence(result)),Objects.toString(result.get("message"),null));
        } catch(Exception failure) {
            // Submission may already have created a child. Do not mark this as safely retryable.
            jdbc.update("UPDATE tdm_task_runs SET status='UNCERTAIN',message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    "Dispatch did not confirm a result. Inspect engine history before any retry. "+(failure instanceof ApiException?failure.getMessage():"See server diagnostics."),run);
        }
        // Monitoring or hook failure cannot turn a confirmed engine result into an uncertain dispatch.
        try { refreshRun(run); }
        catch(Exception followUp) {
            jdbc.update("UPDATE tdm_task_runs SET message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    "Execution result retained. Follow-up status is unavailable; refresh to retry the read-only status check.",run);
        }
        return runDetail(id,run);
    }
    private Map<String,Object> dispatch(Map<String,Object> task,ObjectNode params,RunRequest request,String runId) {
        String engine=(String)task.get("engine"),ref=(String)task.get("reference_id");Long env=number(task.get("environment_id"));
        int count=params.path("count").asInt(1);Long entity=number(task.get("entity_id"));
        boolean preview=Boolean.TRUE.equals(request.previewOnly());
        if(preview && !PREVIEW_ENGINES.contains(engine))throw ApiException.bad("Only lifecycle tasks use this preview action");
        switch(engine) {
            case "INDEX_CLONE","INDEX_RELOAD": return indexedTasks.dispatch(engine,env,params,preview,request.selectionPreviewId(),runId);
            case "INDEX_EXTRACT": return Map.of("id",runId,"status","SUCCEEDED","recordCount",params.path("extractManifest").path("capsules").size());
            case "DATASCOPE": return dataScope.runTask(ref,env,count);
            case "PIPELINE": return pipelines.submit(parseId(ref),env,count,runId,Arrays.asList(convert(params.path("pipelineSteps"),TaskPipelineService.Step[].class)));
            case "ENTITY_TEMPLATE": return enterprise.instantiateTaskTemplate(parseId(ref),env,count,runId);
            case "SYNTHETIC": {
                var saved=synthetic.savedJob(ref);var plan=(SyntheticGenService.GenPlan)saved.get("plan");
                long rows=((Number)saved.getOrDefault("plannedRows",1)).longValue();
                var routes=new ArrayList<EnvironmentService.Route>();
                if(plan.targetDataSourceId()!=null)routes.add(new EnvironmentService.Route("default",plan.targetDataSourceId(),plan.targetSchema()));
                if(plan.targetSystems()!=null)for(var t:plan.targetSystems())if(t.targetDataSourceId()!=null)routes.add(new EnvironmentService.Route(t.name(),t.targetDataSourceId(),t.targetSchema()));
                environments.guardTargets(env,EnvironmentService.Action.GENERATE,rows,null,routes);
                return synthetic.runSavedJob(ref,env);
            }
            case "ENTITY_PLAN": {
                var plan=enterprise.executionPlan(parseId(ref));var frozen=read(plan.get("planJson"));
                if(!Objects.equals(env,frozen.hasNonNull("environmentId")?frozen.get("environmentId").longValue():null))throw ApiException.bad("Task environment must match the approved plan");
                var result=enterprise.launchExecutionPlan(parseId(ref),null);return Map.of("id",ref,"status","RUNNING","launch",result);
            }
            case "API_FLOW": {
                var result=flows.requestRun(ref,new FlowStudioService.RunRequest(count,params.has("inputs")?params.get("inputs"):json.createObjectNode(),runId));
                // Persist the child identifier before a separate durable launch claim in refreshRun.
                return result;
            }
            case "RESERVE": {
                var result=reservations.reserve(entity,new BusinessEntityReservationService.ReservationRequest((String)task.get("name"),null,null,null,"Unified task",null,null,count,
                        params.path("ttlHours").asInt(24),"BLOCK",null,null,false,null,env));
                return Map.of("id",result.reservation().getId(),"status","SUCCEEDED");
            }
            default: {
                ObjectNode body=params.deepCopy();body.remove("count");body.remove("ttlHours");body.remove("instanceId");
                body.put("environmentId",env);body.put("dryRun",preview);if(request.previewRunId()!=null)body.put("previewRunId",request.previewRunId());
                BusinessEntityLifecycleService.TaskResult result;
                if("CLONE".equals(engine)){body.put("copies",count);result=lifecycle.clone(params.path("instanceId").longValue(),convert(body,BusinessEntityLifecycleService.CloneRequest.class));}
                else if("RELOAD".equals(engine)){body.remove("versionNo");result=lifecycle.reloadVersion(params.path("instanceId").longValue(),params.path("versionNo").asInt(),convert(body,BusinessEntityLifecycleService.ReloadRequest.class));}
                else {body.remove("versionNo");result=lifecycle.deleteFootprint(entity,convert(body,BusinessEntityLifecycleService.DeleteRequest.class));}
                return json.convertValue(result,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
            }
        }
    }
    public void refreshRun(String runId) {
        var row=jdbc.queryForList("SELECT * FROM tdm_task_runs WHERE id=?",runId).get(0);String taskId=(String)row.get("task_id");get(taskId);
        String state=(String)row.get("status"),engine=(String)row.get("engine"),ref=(String)row.get("engine_run_id");
        if(Set.of("SUBMITTING","UNCERTAIN","PREVIEW","PREVIEW_CONSUMED","COMPLETED","FAILED","BLOCKED","HOOKS_FAILED","ARCHIVED","CLOSED_UNCERTAIN").contains(state))return;
        if(!"HOOKS_RUNNING".equals(state)) {
            Map<String,Object> result=switch(engine) {
                case "DATASCOPE" -> Map.of("status",provision.get(parseId(ref)).getStatus());
                case "SYNTHETIC" -> synthetic.generateJob(ref);
                case "ENTITY_PLAN" -> enterprise.executionStatus(parseId(ref));
                case "ENTITY_TEMPLATE" -> {
                    var plan=enterprise.executionPlan(parseId(ref));
                    yield Set.of("APPROVED","READY","READY_FOR_APPROVAL","PENDING_APPROVAL","REJECTED").contains(Objects.toString(plan.get("status"),""))?plan:enterprise.executionStatus(parseId(ref));
                }
                case "PIPELINE" -> pipelines.status(ref);
                case "API_FLOW" -> flows.getRun(ref);
                default -> json.convertValue(read(row.get("result_json")),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
            };
            state=Objects.toString(result.get("status"),"UNKNOWN");
            if(("API_FLOW".equals(engine) || "ENTITY_TEMPLATE".equals(engine)) && Set.of("APPROVED","READY").contains(state)) {
                // A manual refresh must not repeat an in-flight launch whose acknowledgment is pending.
                if(Set.of("LAUNCHING","LAUNCHED").contains(row.get("status")))return;
                if(jdbc.update("UPDATE tdm_task_runs SET status='LAUNCHING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status=?",runId,row.get("status"))!=1)return;
                try {if("API_FLOW".equals(engine))flows.launch(ref);else enterprise.launchExecutionPlan(parseId(ref),null);jdbc.update("UPDATE tdm_task_runs SET status='LAUNCHED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='LAUNCHING'",runId);}
                catch(Exception uncertain) {jdbc.update("UPDATE tdm_task_runs SET status='UNCERTAIN',message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        "Approved flow launch was not confirmed. Inspect engine run "+ref+" before retrying.",runId);}
                return;
            }
            if(Set.of("FAILED","CANCELED","CANCELLED","REJECTED","PARTIAL","PARTIAL_FAILED","UNCERTAIN","COMMITTED","BLOCKED","RECONCILIATION_FAILED").contains(state)) {complete(runId,taskId,state,write(evidence(result)),"No hooks dispatched; execution did not fully succeed");return;}
            if(!Set.of("SUCCEEDED","COMPLETED","CERTIFIED","SUCCESS").contains(state)) {
                jdbc.update("UPDATE tdm_task_runs SET status=?,result_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        Set.of("API_FLOW","ENTITY_TEMPLATE").contains(engine) && Set.of("LAUNCHING","LAUNCHED").contains(row.get("status"))?"LAUNCHED":
                                Set.of("PENDING_APPROVAL","AWAITING_APPROVAL","READY_FOR_APPROVAL","APPROVED","PENDING","QUEUED","READY").contains(state)?state:"RUNNING",write(evidence(result)),runId);return;
            }
        }
        List<TaskHookService.Hook> configured=Arrays.asList(convert(read(row.get("hooks_json")),TaskHookService.Hook[].class));
        String outcome=hooks.advance(runId,configured);
        if("HOOKS_RUNNING".equals(outcome))jdbc.update("UPDATE tdm_task_runs SET status='HOOKS_RUNNING',updated_at=CURRENT_TIMESTAMP WHERE id=?",runId);
        else complete(runId,taskId,outcome,null,null);
    }
    private void complete(String run,String task,String status,String result,String message) {
        jdbc.update("UPDATE tdm_task_runs SET status=?,result_json=COALESCE(?,result_json),message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",status,result,message,run);
        boolean uncertainHook="HOOKS_FAILED".equals(status) && jdbc.queryForObject(
                "SELECT COUNT(*) FROM tdm_task_hook_runs WHERE task_run_id=? AND status IN ('UNCERTAIN','CLAIMED','LAUNCHING')",Long.class,run)>0;
        if(!"UNCERTAIN".equals(status) && !uncertainHook)jdbc.update("UPDATE tdm_tasks SET busy_run_id=NULL WHERE id=? AND busy_run_id=?",task,run);
    }
    @Scheduled(fixedDelayString="${scenara.tasks.poll-ms:20000}")
    public void tick() {
        for(var task:jdbc.queryForList("SELECT * FROM tdm_tasks WHERE next_run_at<=CURRENT_TIMESTAMP AND busy_run_id IS NULL ORDER BY next_run_at LIMIT 20")) {
            try {
                Instant due=instant(task.get("next_run_at"));String id=(String)task.get("id");
                Instant next=next((String)task.get("schedule_cron"),(String)task.get("schedule_zone"));
                if(jdbc.update("UPDATE tdm_tasks SET next_run_at=? WHERE id=? AND next_run_at=? AND busy_run_id IS NULL",ts(next),id,ts(due))!=1)continue;
                var owner=access.principal(number(task.get("owner_user_id")));
                AccessContext.callAs(owner,null,()->run(id,new RunRequest("schedule:"+due.toEpochMilli(),false,null)));
            } catch(Exception failure) {
                String requestKey="schedule:"+instant(task.get("next_run_at")).toEpochMilli();
                try {jdbc.update("INSERT INTO tdm_task_runs(id,task_id,task_revision,requested_by,request_key,status,engine,config_json,hooks_json,message) VALUES (?,?,?,?,?,'BLOCKED',?,?,?,?)",
                        UUID.randomUUID().toString(),task.get("id"),task.get("revision"),task.get("owner_user_id"),requestKey,
                        task.get("engine"),task.get("config_json"),task.get("hooks_json"),"Scheduled dispatch blocked. Check owner permissions, environment limits and artifact readiness.");}
                catch(org.springframework.dao.DuplicateKeyException existing) { /* retain any actual run already recorded */ }
            }
        }
        for(var run:jdbc.queryForList("SELECT id,requested_by FROM tdm_task_runs WHERE status IN ('RUNNING','LAUNCHED','LAUNCHING','SUCCEEDED','HOOKS_RUNNING','PENDING_APPROVAL','AWAITING_APPROVAL','READY_FOR_APPROVAL','APPROVED','PENDING','QUEUED','READY') ORDER BY updated_at LIMIT 100")) {
            try {var p=access.principal(number(run.get("requested_by")));AccessContext.callAs(p,null,()->{refreshRun((String)run.get("id"));return null;});}
            catch(Exception ignored) { /* keep the last confirmed state, never claim successful hooks */ }
        }
    }
    static String taskType(String engine) {return switch(engine){case "DATASCOPE","ENTITY_PLAN","ENTITY_TEMPLATE","PIPELINE","RELOAD","INDEX_RELOAD"->"LOAD";case "SYNTHETIC"->"GENERATE";case "API_FLOW"->"FLOW";case "INDEX_EXTRACT"->"EXTRACT";case "INDEX_CLONE"->"CLONE";default->engine;};}
    static EnvironmentService.Action action(String engine) {return switch(engine){case "SYNTHETIC"->EnvironmentService.Action.GENERATE;case "CLONE","INDEX_CLONE"->EnvironmentService.Action.CLONE;case "DELETE"->EnvironmentService.Action.DELETE;case "RESERVE"->EnvironmentService.Action.RESERVE;case "INDEX_EXTRACT"->EnvironmentService.Action.EXTRACT;default->EnvironmentService.Action.LOAD;};}
    static Instant next(String cron,String zone) {
        try {var next=CronExpression.parse(cron).next(ZonedDateTime.now(ZoneId.of(zone==null || zone.isBlank()?"UTC":zone)));if(next==null)throw new IllegalArgumentException();return next.toInstant();}
        catch(Exception invalid){throw ApiException.bad("Provide a valid six-field cron expression and time zone");}
    }
    private <T>T convert(JsonNode node,Class<T> type) {try{return json.treeToValue(node,type);}catch(Exception e){throw ApiException.bad("Invalid task parameters for "+type.getSimpleName());}}
    /** Results stay in their engine's governed store. Never copy decrypted flow rows into task history. */
    static Map<String,Object> evidence(Map<String,Object> result) {
        Map<String,Object> summary=new LinkedHashMap<>();
        for(String key:List.of("id","runId","status","taskType","dryRun","engine","completedRecords","recordCount","message"))
            if(result.get(key) instanceof String || result.get(key) instanceof Number || result.get(key) instanceof Boolean)summary.put(key,result.get(key));
        return summary;
    }
    static Instant instant(Object value) {
        if(value instanceof Timestamp timestamp)return timestamp.toInstant();
        if(value instanceof OffsetDateTime date)return date.toInstant();
        if(value instanceof Instant date)return date;
        throw new IllegalArgumentException("Unsupported schedule timestamp");
    }
    private JsonNode read(Object value) {try{return json.readTree(Objects.toString(value,"{}"));}catch(Exception e){throw ApiException.bad("Invalid stored task configuration");}}
    private String write(Object value) {try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    static Long number(Object value) {return value==null?null:((Number)value).longValue();}
    static Long parseId(String value) {try{return Long.valueOf(value);}catch(Exception e){throw ApiException.bad("A numeric reference ID is required");}}
    static Timestamp ts(Instant i){return i==null?null:Timestamp.from(i);}
}
