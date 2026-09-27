package io.forgetdm.tasks;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Manual incident closure, not a retry or a fabricated successful result. */
@Service
public class TaskRecoveryService {
    public record Resolution(String expectedStatus,Integer hookOrdinal,String evidence,Boolean confirmedStopped) {}
    private final UnifiedTaskService tasks;private final JdbcTemplate jdbc;
    public TaskRecoveryService(UnifiedTaskService tasks,JdbcTemplate jdbc){this.tasks=tasks;this.jdbc=jdbc;}
    public List<Map<String,Object>> history(String task,String run){tasks.runDetail(task,run);return jdbc.queryForList("SELECT * FROM tdm_task_recoveries WHERE task_run_id=? ORDER BY resolved_at",run);}
    @Transactional
    public Object close(String task,String run,Resolution request) {
        var caller=AccessContext.current().orElseThrow(()->ApiException.forbidden("Sign in first"));
        if(!caller.isAdmin())throw ApiException.forbidden("An administrator must review uncertain external effects");
        var current=tasks.runDetail(task,run);
        if(request==null || !Boolean.TRUE.equals(request.confirmedStopped()) || request.evidence()==null || request.evidence().trim().length()<20 || request.evidence().length()>2000)
            throw ApiException.bad("Confirm that the engine is stopped and document how its database/external effects were checked (20 to 2000 characters)");
        jdbc.queryForObject("SELECT id FROM tdm_tasks WHERE id=? FOR UPDATE",String.class,task);
        String status=Objects.toString(current.get("status"));
        if(!Objects.equals(status,request.expectedStatus()))throw ApiException.conflict("Run status changed; inspect it again");
        if(!Set.of("UNCERTAIN","SUBMITTING","LAUNCHING","LAUNCHED","HOOKS_FAILED","HOOKS_RUNNING").contains(status))throw ApiException.bad("Only a stuck or uncertain run needs manual recovery");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM tdm_task_runs WHERE id=? AND updated_at < ?",Long.class,run,java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(60)))!=1)
            throw ApiException.conflict("Wait at least one minute after the last update and verify the worker has stopped");
        if(request.hookOrdinal()!=null) {
            int changed=jdbc.update("UPDATE tdm_task_hook_runs SET status='CLOSED_UNCERTAIN',message=?,updated_at=CURRENT_TIMESTAMP WHERE task_run_id=? AND ordinal_no=? AND status IN ('UNCERTAIN','CLAIMED','LAUNCHING','RUNNING','WAITING','FAILED')",request.evidence(),run,request.hookOrdinal());
            if(changed!=1)throw ApiException.conflict("The selected hook no longer needs recovery");
        }
        // Preserve all child IDs and evidence; never submit or mark a write successful from an attestation.
        if(jdbc.update("UPDATE tdm_task_runs SET status='CLOSED_UNCERTAIN',message=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status=?", "Administrator closed after investigation; effects are recorded in recovery evidence. No retry or remaining hooks were dispatched.",run,status)!=1)
            throw ApiException.conflict("Run changed during recovery");
        jdbc.update("INSERT INTO tdm_task_recoveries(id,task_run_id,hook_ordinal,previous_status,resolution,evidence,resolved_by) VALUES (?,?,?,?, 'CLOSE_WITHOUT_REPLAY',?,?)",UUID.randomUUID().toString(),run,request.hookOrdinal(),status,request.evidence().trim(),caller.userId());
        jdbc.update("UPDATE tdm_tasks SET busy_run_id=NULL,schedule_cron=NULL,next_run_at=NULL WHERE id=? AND busy_run_id=?",task,run);
        return tasks.runDetail(task,run);
    }
}
