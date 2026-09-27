package io.forgetdm.tasks;
import io.forgetdm.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
@Component
public class TaskAdoptionGuard {
 private final JdbcTemplate jdbc;
 public TaskAdoptionGuard(JdbcTemplate jdbc){this.jdbc=jdbc;}
 public void requireUnmanaged(String engine,String reference){
  if(jdbc.queryForObject("SELECT COUNT(*) FROM tdm_tasks WHERE engine=? AND reference_id=?",Long.class,engine,reference)>0)
   throw ApiException.conflict("This definition is managed by Tasks. Run it from Tasks to retain its environment, schedule and history.");
 }
}
