package io.forgetdm.tasks;

import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.businessentity.BusinessEntityEnterpriseService;
import io.forgetdm.mapping.*;
import io.forgetdm.provision.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyTaskServiceTest {
 JdbcTemplate jdbc;UnifiedTaskService tasks;LegacyTaskService legacy;WorkflowService workflows;DataScopeJobService jobs;FlowStudioService flows;
 AccessPrincipal owner=new AccessPrincipal(1L,"owner","Owner",Set.of(),Set.of("admin.all"));
 @BeforeEach void setup(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:legacy"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");jdbc=new JdbcTemplate(ds);
  jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");jdbc.execute("INSERT INTO forge_users VALUES(1)");
  jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");jdbc.execute("CREATE TABLE be_entity_instances(id BIGINT PRIMARY KEY)");jdbc.execute("CREATE TABLE tdm_environments(id BIGINT PRIMARY KEY)");
  jdbc.execute("CREATE TABLE be_parameter_values(instance_id BIGINT,version_no INT,member_id BIGINT,row_no INT)");
  jdbc.execute("CREATE TABLE datascope_saved_jobs(id VARCHAR PRIMARY KEY,schedule_enabled BOOLEAN,schedule_cron VARCHAR,schedule_zone VARCHAR,next_run_at TIMESTAMP)");
  jdbc.execute("CREATE TABLE audit_events(resource_type VARCHAR,resource_id VARCHAR,action VARCHAR,owner_user_id BIGINT,metadata VARCHAR)");
  new ResourceDatabasePopulator(new ClassPathResource("db/migration/V124__unified_tasks.sql"),new ClassPathResource("db/migration/V125__task_convergence.sql")).execute(ds);
  tasks=mock(UnifiedTaskService.class);workflows=mock(WorkflowService.class);jobs=mock(DataScopeJobService.class);flows=mock(FlowStudioService.class);
  legacy=new LegacyTaskService(jdbc,tasks,mock(BusinessEntityEnterpriseService.class),workflows,jobs,mock(SyntheticGenService.class),mock(ProvisioningService.class),flows);
  when(tasks.get("task")).thenAnswer(i->jdbc.queryForMap("SELECT * FROM tdm_tasks WHERE id='task'"));
  when(tasks.history("task")).thenAnswer(i->jdbc.queryForList("SELECT * FROM tdm_task_runs WHERE task_id='task'"));
 }
 void task(String engine,String ref){jdbc.update("INSERT INTO tdm_tasks(id,name,task_type,engine,reference_id,owner_user_id,config_json,hooks_json) VALUES('task','Task','LOAD',?,?,1,'{}','[]')",engine,ref);}
 @Test void pipelineHistoryKeepsOriginalTimeAndNeverReplays(){
  task("PIPELINE","7");var w=new WorkflowEntity();w.setLastRunJson("{\"status\":\"COMPLETED\",\"startedAt\":\"2026-01-01T12:00:00Z\",\"rows\":[{\"private\":\"never-copy\"}]}");when(workflows.get(7L)).thenReturn(w);
  AccessContext.callAs(owner,null,()->{assertEquals(1,legacy.migrateHistory("task").get("imported"));assertEquals(0,legacy.migrateHistory("task").get("imported"));return null;});
  var r=jdbc.queryForMap("SELECT * FROM tdm_task_runs");assertEquals("ARCHIVED",r.get("status"));assertEquals("2026-01-01T12:00:00Z",UnifiedTaskService.instant(r.get("created_at")).toString());assertFalse(r.get("result_json").toString().contains("never-copy"));verify(tasks,never()).run(anyString(),any());
 }
 @Test void existingAdoptionReturnsSameTaskWithoutImportOrSave(){
  task("PIPELINE","7");jdbc.update("INSERT INTO tdm_task_adoptions(engine,reference_id,owner_user_id,task_id) VALUES('PIPELINE','7',1,'task')");
  var req=new UnifiedTaskService.SaveRequest("Ignored","LOAD","PIPELINE","7",null,null,null,null,List.of(),null,null);
  assertEquals("task",AccessContext.callAs(owner,null,()->legacy.adopt(req)).get("id"));verify(tasks,never()).save(any(),any());verifyNoInteractions(workflows);
 }
 @Test void adoptionTransfersLegacyScheduleBeforeTaskSave(){
  jdbc.update("INSERT INTO datascope_saved_jobs VALUES('job',TRUE,'0 0 9 * * *','UTC',CURRENT_TIMESTAMP)");when(jobs.get("job")).thenReturn(Map.of("id","job"));
  when(tasks.save(isNull(),any())).thenAnswer(i->{var req=i.getArgument(1,UnifiedTaskService.SaveRequest.class);assertEquals("0 0 9 * * *",req.cron());assertFalse(jdbc.queryForObject("SELECT schedule_enabled FROM datascope_saved_jobs",Boolean.class));task("DATASCOPE","job");return tasks.get("task");});
  var req=new UnifiedTaskService.SaveRequest("Adopt","LOAD","DATASCOPE","job",null,1L,null,new ObjectMapper().createObjectNode().put("count",1),List.of(),null,null);
  assertEquals("task",AccessContext.callAs(owner,null,()->legacy.adopt(req)).get("id"));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM tdm_task_adoptions",Integer.class));
 }
 @Test void flowPayloadAndCredentialsAreNotImported(){
  task("API_FLOW","flow");when(flows.taskHistory("flow")).thenReturn(List.of(Map.of("id","child","status","FAILED","rows",List.of("secret"),"inputs",Map.of("password","secret"))));
  AccessContext.callAs(owner,null,()->legacy.migrateHistory("task"));assertFalse(jdbc.queryForObject("SELECT result_json FROM tdm_task_runs",String.class).contains("secret"));verify(flows,never()).launch(anyString());
 }
}
