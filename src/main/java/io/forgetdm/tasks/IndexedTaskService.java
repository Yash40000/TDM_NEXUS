package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.businessentity.BusinessEntityLifecycleService;
import io.forgetdm.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Selection-backed writes consume the exact capsule versions and single-use lifecycle previews. */
@Service
public class IndexedTaskService {
    private final IndexedExtractService extracts;private final BusinessEntityLifecycleService lifecycle;private final JdbcTemplate jdbc;
    private final ObjectMapper json=new ObjectMapper();
    public IndexedTaskService(IndexedExtractService extracts,BusinessEntityLifecycleService lifecycle,JdbcTemplate jdbc){this.extracts=extracts;this.lifecycle=lifecycle;this.jdbc=jdbc;}
    public Map<String,Object> dispatch(String engine,Long environment,ObjectNode parameters,boolean preview,String previewTaskRun,String runId) {
        var manifest=json.convertValue(parameters.path("extractManifest"),IndexedExtractService.Manifest.class);
        extracts.download(manifest,runId); // Validate every frozen member/hash/access before any write.
        var prior=preview?List.<Map<String,Object>>of():jdbc.queryForList("SELECT * FROM tdm_indexed_task_steps WHERE task_run_id=?",previewTaskRun);
        if(!preview && (prior.size()!=manifest.capsules().size() || prior.stream().anyMatch(p->!"PLANNED".equals(p.get("status")))))throw ApiException.conflict("Every selected capsule needs a successful preview");
        int completed=0;String status=preview?"PREVIEW":"SUCCEEDED";
        for(var captured:manifest.capsules()) {
            Long previewId=preview?null:prior.stream().filter(p->Objects.equals(UnifiedTaskService.number(p.get("instance_id")),captured.instanceId()) && ((Number)p.get("version_no")).intValue()==captured.versionNo()).findFirst().map(p->UnifiedTaskService.number(p.get("preview_run_id"))).orElseThrow(()->ApiException.conflict("Selection differs from preview"));
            jdbc.update("INSERT INTO tdm_indexed_task_steps(task_run_id,instance_id,version_no,preview_run_id,status) VALUES (?,?,?,?,'DISPATCHING')",runId,captured.instanceId(),captured.versionNo(),previewId);
            try {
                BusinessEntityLifecycleService.TaskResult child;
                if("INDEX_CLONE".equals(engine))child=lifecycle.clone(captured.instanceId(),new BusinessEntityLifecycleService.CloneRequest(captured.versionNo(),1,parameters.path("targetDataSourceId").longValue(),parameters.path("targetSchema").asText(),List.of(),preview,false,previewId,environment));
                else child=lifecycle.reloadVersion(captured.instanceId(),captured.versionNo(),new BusinessEntityLifecycleService.ReloadRequest(parameters.path("targetDataSourceId").longValue(),parameters.path("targetSchema").asText(),List.of(),preview,previewId,environment));
                jdbc.update("UPDATE tdm_indexed_task_steps SET engine_run_id=?,preview_run_id=COALESCE(preview_run_id,?),status=? WHERE task_run_id=? AND instance_id=?",child.runId(),preview?child.runId():null,child.status(),runId,captured.instanceId());
                if(!Set.of("PLANNED","SUCCEEDED").contains(child.status())){status=preview?"BLOCKED":"UNCERTAIN".equals(child.status())?"UNCERTAIN":completed>0?"PARTIAL":child.status();break;}
                completed++;
            }catch(Exception uncertain) {
                jdbc.update("UPDATE tdm_indexed_task_steps SET status='UNCERTAIN' WHERE task_run_id=? AND instance_id=?",runId,captured.instanceId());
                status=preview?"BLOCKED":"UNCERTAIN";break; // A child may exist: never retry it automatically.
            }
        }
        return Map.of("id",runId,"status",status,"recordCount",completed,"message",preview?"Review all selected capsule previews before execution":"Selected versions processed; inspect per-capsule outcomes");
    }
    public List<Map<String,Object>> steps(String runId){return jdbc.queryForList("SELECT * FROM tdm_indexed_task_steps WHERE task_run_id=? ORDER BY instance_id",runId);}
}
