package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Durable, ordered hooks. A claimed external action is never replayed automatically. */
@Service
public class TaskHookService {
    public record Hook(String kind,String referenceId) {}
    private final JdbcTemplate jdbc;
    private final FlowStudioService flows;
    private final Environment settings;
    private final ObjectMapper json=new ObjectMapper();
    public TaskHookService(JdbcTemplate jdbc,FlowStudioService flows,Environment settings) {
        this.jdbc=jdbc;this.flows=flows;this.settings=settings;
    }
    public void validate(List<Hook> hooks) {
        if(hooks==null || hooks.size()>10) throw ApiException.bad("At most ten hooks are allowed");
        for(var h:hooks) {
            if(h==null || h.referenceId()==null || h.referenceId().isBlank() || h.referenceId().length()>100 || h.kind()==null || !Set.of("WEBHOOK","API_FLOW","SCRIPT").contains(h.kind())) throw ApiException.bad("Choose a webhook, API flow or allowlisted script");
            if("API_FLOW".equals(h.kind())) {
                var f=flows.get(h.referenceId());
                if(!"PUBLISHED".equals(f.get("status"))) throw ApiException.bad("A hook requires a published API flow");
                if("AGENT".equals(f.get("kind"))) throw ApiException.bad("Scheduled hooks cannot collect session AI keys; choose an API flow");
            } else {
                if(!AccessContext.current().orElseThrow().isAdmin()) throw ApiException.forbidden("Only administrators attach external webhook or script hooks");
                if("WEBHOOK".equals(h.kind()) && jdbc.queryForObject("SELECT COUNT(*) FROM integration_endpoints WHERE id=? AND enabled=TRUE",Long.class,h.referenceId())!=1)
                    throw ApiException.bad("Choose an enabled integration endpoint");
                if("SCRIPT".equals(h.kind())) scriptCommand(h.referenceId(),"validation");
            }
        }
    }
    private Path script(String name) {
        if(!name.matches("[A-Za-z0-9_-]{1,64}")) throw ApiException.bad("Invalid script identifier");
        String file=settings.getProperty("scenara.tasks.scripts."+name);
        if(file==null) throw ApiException.bad("Script is not in the server allowlist");
        Path path=Path.of(file);
        if(!path.isAbsolute() || !Files.isRegularFile(path) || Files.isSymbolicLink(path)) throw ApiException.bad("Allowlisted script must be an absolute regular file");
        return path;
    }
    List<String> scriptCommand(String name,String runId) {
        Path path=script(name);
        String file=path.getFileName().toString().toLowerCase(Locale.ROOT);
        String extension=file.contains(".")?file.substring(file.lastIndexOf('.')+1):"";
        if(Set.of("ps1","py","sh").contains(extension)) {
            String configured=settings.getProperty("scenara.tasks.interpreters."+extension);
            if(configured==null)throw ApiException.bad("Configure an absolute allowlisted interpreter for ."+extension+" scripts");
            Path interpreter=Path.of(configured);
            if(!interpreter.isAbsolute() || !Files.isRegularFile(interpreter) || Files.isSymbolicLink(interpreter))throw ApiException.bad("Invalid allowlisted interpreter");
            return "ps1".equals(extension)?List.of(interpreter.toString(),"-NoProfile","-NonInteractive","-File",path.toString(),runId)
                    :List.of(interpreter.toString(),path.toString(),runId);
        }
        if(Set.of("bat","cmd").contains(extension))throw ApiException.bad("Use an allowlisted PowerShell script or executable instead of a shell command file");
        return List.of(path.toString(),runId);
    }
    public List<Map<String,Object>> history(String runId) {
        return jdbc.queryForList("SELECT ordinal_no,kind,status,reference_id,message,updated_at FROM tdm_task_hook_runs WHERE task_run_id=? ORDER BY ordinal_no",runId);
    }
    public String advance(String runId,List<Hook> hooks) {
        for(int i=0;i<hooks.size();i++) {
            Hook hook=hooks.get(i);
            var rows=jdbc.queryForList("SELECT * FROM tdm_task_hook_runs WHERE task_run_id=? AND ordinal_no=?",runId,i);
            if(rows.isEmpty()) {
                // Validate again as the original requester: revocation is effective before dispatch.
                String id=UUID.randomUUID().toString();
                try {validate(List.of(hook));}
                catch(ApiException denied) {
                    try {jdbc.update("INSERT INTO tdm_task_hook_runs(id,task_run_id,ordinal_no,kind,status,message) VALUES (?,?,?,?,'FAILED',?)",id,runId,i,hook.kind(),"Hook validation failed before dispatch: "+denied.getMessage());}
                    catch(org.springframework.dao.DuplicateKeyException raced){return "HOOKS_RUNNING";}
                    return "HOOKS_FAILED";
                }
                try {jdbc.update("INSERT INTO tdm_task_hook_runs(id,task_run_id,ordinal_no,kind,status) VALUES (?,?,?,?,'CLAIMED')",id,runId,i,hook.kind());}
                catch(org.springframework.dao.DuplicateKeyException raced){return "HOOKS_RUNNING";}
                try {
                    switch(hook.kind()) {
                        case "WEBHOOK" -> {
                            String payload=json.writeValueAsString(Map.of("eventId",id,"eventType","TASK_COMPLETED","occurredAt",Instant.now().toString(),"data",Map.of("taskRunId",runId)));
                            Timestamp now=Timestamp.from(Instant.now());
                            jdbc.update("INSERT INTO integration_outbox(id,endpoint_id,event_type,payload_json,status,attempts,next_attempt_at,created_at,updated_at) VALUES (?,?,'TASK_COMPLETED',?,'PENDING',0,?,?,?)",id,hook.referenceId(),payload,now,now,now);
                            update(id,"WAITING",id,null);
                        }
                        case "API_FLOW" -> {
                            var inputs=json.createObjectNode();
                            var definition=json.valueToTree(flows.get(hook.referenceId()).get("definition"));
                            var declared=definition.path("inputs").get("taskRunId");
                            if(declared!=null) {
                                if(!declared.isNull() && !declared.isTextual())throw ApiException.bad("Hook flow taskRunId input must be text");
                                inputs.put("taskRunId",runId);
                            }
                            Map<String,Object> request=flows.requestRun(hook.referenceId(),new FlowStudioService.RunRequest(1,inputs,id));
                            String child=Objects.toString(request.get("id"),null);
                            if(child==null) throw new IllegalStateException("Flow returned no run identifier");
                            update(id,"WAITING",child,null);
                            // Every launch, including immediately approved requests, uses the durable claim below.
                        }
                        case "SCRIPT" -> {
                            var builder=new ProcessBuilder(scriptCommand(hook.referenceId(),runId));
                            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
                            builder.environment().clear(); // no provider/database credentials inherited
                            for(String name:List.of("SystemRoot","WINDIR","TEMP","TMP")) {
                                String value=System.getenv(name);if(value!=null)builder.environment().put(name,value);
                            }
                            Process process=builder.start();
                            if(!process.waitFor(30,TimeUnit.SECONDS)) {process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();update(id,"UNCERTAIN",null,"Script timed out; inspect effects before a manual retry");return "HOOKS_FAILED";}
                            update(id,process.exitValue()==0?"COMPLETED":"FAILED",null,"Exit code "+process.exitValue());
                        }
                    }
                } catch(Exception failure) {
                    if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
                    update(id,"UNCERTAIN",null,"Hook dispatch did not confirm completion; inspect the destination before retrying");
                    return "HOOKS_FAILED";
                }
                return "HOOKS_RUNNING";
            }
            var row=rows.get(0);String status=(String)row.get("status"),ref=(String)row.get("reference_id");
            if(Set.of("WAITING","RUNNING","LAUNCHING").contains(status)) {
                if("WEBHOOK".equals(hook.kind())) status=jdbc.queryForObject("SELECT status FROM integration_outbox WHERE id=?",String.class,ref);
                else status=Objects.toString(flows.getRun(ref).get("status"),"UNKNOWN");
                if("API_FLOW".equals(hook.kind()) && Set.of("APPROVED","READY").contains(status)) {
                    if(!"WAITING".equals(row.get("status")))return "HOOKS_RUNNING";
                    // Approval arrived after the initial request. Claim the launch before dispatching once.
                    String hookId=(String)row.get("id");
                    if(jdbc.update("UPDATE tdm_task_hook_runs SET status='LAUNCHING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='WAITING'",hookId)==1) {
                        try {flows.launch(ref);update(hookId,"RUNNING",ref,null);}
                        catch(Exception uncertain){update(hookId,"UNCERTAIN",ref,"Approved flow launch was not confirmed; inspect the child run before retrying");return "HOOKS_FAILED";}
                    }
                    return "HOOKS_RUNNING";
                }
                if(Set.of("DELIVERED","COMPLETED","SUCCEEDED").contains(status)) {update((String)row.get("id"),"COMPLETED",ref,null);continue;}
                if(Set.of("DEAD","FAILED","CANCELED","CANCELLED","REJECTED").contains(status)) {update((String)row.get("id"),"FAILED",ref,"Child action ended with "+status);return "HOOKS_FAILED";}
                return "HOOKS_RUNNING";
            }
            if(!"COMPLETED".equals(status)) return Set.of("CLAIMED","LAUNCHING").contains(status)?"HOOKS_RUNNING":"HOOKS_FAILED";
        }
        return "COMPLETED";
    }
    private void update(String id,String status,String ref,String message) {
        jdbc.update("UPDATE tdm_task_hook_runs SET status=?,reference_id=COALESCE(?,reference_id),message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",status,ref,message,id);
    }
}
