package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.mapping.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskConvergenceServiceTest {
 JdbcTemplate jdbc,target;TaskPipelineService pipelines;WorkflowService workflows;EnvironmentService env;DataSourceService sources;DataSourceEntity ds;
 UnifiedTaskService tasks;TaskRecoveryService recovery;ObjectMapper json=new ObjectMapper();
 AccessPrincipal admin=new AccessPrincipal(1L,"owner","Owner",Set.of(),Set.of("admin.all"));
 @BeforeEach void setup() throws Exception {
  var metadata=new DriverManagerDataSource("jdbc:h2:mem:convergence"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");jdbc=new JdbcTemplate(metadata);
  jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");jdbc.execute("INSERT INTO forge_users VALUES(1)");
  jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");jdbc.execute("CREATE TABLE be_entity_instances(id BIGINT PRIMARY KEY)");
  jdbc.execute("CREATE TABLE tdm_environments(id BIGINT PRIMARY KEY)");jdbc.execute("INSERT INTO tdm_environments VALUES(1)");
  jdbc.execute("CREATE TABLE be_parameter_values(instance_id BIGINT,version_no INT,member_id BIGINT,row_no INT)");
  new ResourceDatabasePopulator(new ClassPathResource("db/migration/V124__unified_tasks.sql"),new ClassPathResource("db/migration/V125__task_convergence.sql")).execute(metadata);
  var physical=new DriverManagerDataSource("jdbc:h2:mem:target"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");target=new JdbcTemplate(physical);target.execute("CREATE TABLE public.demo(id INT PRIMARY KEY)");
  workflows=mock(WorkflowService.class);var workflow=new WorkflowEntity();workflow.setId(7L);workflow.setName("Pipeline");workflow.setStepsJson("[{\"type\":\"SQL\",\"dataSourceId\":4,\"sql\":\"INSERT INTO public.demo(id) VALUES (1),(2)\"}]");when(workflows.get(7L)).thenReturn(workflow);
  sources=mock(DataSourceService.class);ds=new DataSourceEntity();ds.setId(4L);ds.setKind("H2");when(sources.getTargetCapable(4L)).thenReturn(ds);
  var cf=mock(ConnectionFactory.class);when(cf.open(ds)).thenAnswer(i->physical.getConnection());
  env=mock(EnvironmentService.class);when(env.authorize(eq(1L),any(),anyLong(),any())).thenReturn(new EnvironmentService.Environment(1L,"QA","",10,7,null,true,1,List.of(),List.of()));
  var access=mock(AccessControlService.class);when(access.principal(1L)).thenReturn(admin);
  pipelines=new TaskPipelineService(workflows,mock(MappingService.class),sources,cf,env,access,jdbc);
  tasks=mock(UnifiedTaskService.class);recovery=new TaskRecoveryService(tasks,jdbc);
 }
 <T>T as(Supplier<T> action){return AccessContext.callAs(admin,null,action);}
 String run(int limit){return as(()->{String id=UUID.randomUUID().toString();pipelines.submit(7L,1L,limit,id,pipelines.freeze(7L,1L,limit));pipelines.tick();return id;});}
 @Test void migrationCreatesConvergenceTables(){for(String table:List.of("tdm_task_adoptions","tdm_task_recoveries","tdm_pipeline_runs","be_parameter_acquisitions","tdm_indexed_task_steps"))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class));}
 @Test void pipelineExecutesRealTransactionalInsert(){String id=run(2);assertEquals("COMPLETED",as(()->pipelines.status(id)).get("status"));assertEquals(2,target.queryForObject("SELECT COUNT(*) FROM demo",Integer.class));}
 @Test void excessiveRowsRollbackBeforeCommit(){String id=run(1);assertEquals("FAILED",as(()->pipelines.status(id)).get("status"));assertEquals(0,target.queryForObject("SELECT COUNT(*) FROM demo",Integer.class));}
 @Test void secondFailureReportsPartialNotFalseSuccess(){workflows.get(7L).setStepsJson("[{\"type\":\"SQL\",\"dataSourceId\":4,\"sql\":\"INSERT INTO public.demo(id) VALUES (1)\"},{\"type\":\"SQL\",\"dataSourceId\":4,\"sql\":\"INSERT INTO public.demo(id) VALUES (1)\"}]");String id=run(3);assertEquals("PARTIAL",as(()->pipelines.status(id)).get("status"));assertEquals(1,target.queryForObject("SELECT COUNT(*) FROM demo",Integer.class));}
 @Test void frozenPipelineIgnoresLaterEdits(){as(()->{var frozen=pipelines.freeze(7L,1L,2);workflows.get(7L).setStepsJson("[]");pipelines.submit(7L,1L,2,"frozen",frozen);pipelines.tick();return null;});assertEquals(2,target.queryForObject("SELECT COUNT(*) FROM demo",Integer.class));}
 @Test void environmentChangeBlocksQueuedPipeline(){as(()->{pipelines.submit(7L,1L,2,"stale",pipelines.freeze(7L,1L,2));when(env.authorize(eq(1L),any(),anyLong(),any())).thenReturn(new EnvironmentService.Environment(1L,"QA","",10,7,null,true,2,List.of(),List.of()));pipelines.tick();return null;});assertNotEquals("COMPLETED",jdbc.queryForObject("SELECT status FROM tdm_pipeline_runs WHERE id='stale'",String.class));assertEquals(0,target.queryForObject("SELECT COUNT(*) FROM demo",Integer.class));}
 @Test void unsupportedDdlMultiStatementsAndFunctionsRejected(){for(String sql:List.of("CREATE TABLE public.demo AS SELECT 1","INSERT INTO public.demo VALUES(1); DELETE FROM demo","WITH x AS (DELETE FROM demo) INSERT INTO public.demo VALUES(1)","INSERT INTO public.demo SELECT dangerous_function()"))assertThrows(ApiException.class,()->TaskPipelineService.insertSchema(sql));}
 @Test void schemaMustBeExplicit(){assertThrows(ApiException.class,()->TaskPipelineService.insertSchema("INSERT INTO demo VALUES(1)"));assertEquals("public",TaskPipelineService.insertSchema("INSERT INTO public.demo(id) VALUES(1)"));}
 @Test void tableNameDoesNotWhitelistAFunction(){assertThrows(ApiException.class,()->TaskPipelineService.insertSchema("INSERT INTO public.demo(id) SELECT demo()"));assertThrows(ApiException.class,()->TaskPipelineService.insertSchema("INSERT INTO public.demo(id) SELECT public.round(1)"));assertEquals("public",TaskPipelineService.insertSchema("INSERT INTO public.demo(id) SELECT round(1)"));}
 @Test void pipelineNeedsGlobalPermissionAsWellAsEnvironment(){var tester=new AccessPrincipal(2L,"tester","Tester",Set.of(),Set.of("provision.run"));assertThrows(ApiException.class,()->AccessContext.callAs(tester,null,()->pipelines.freeze(7L,1L,2)));}
 void uncertain(){jdbc.update("INSERT INTO tdm_tasks(id,name,task_type,engine,owner_user_id,config_json,hooks_json,busy_run_id,schedule_cron) VALUES('task','Task','FLOW','API_FLOW',1,'{}','[]','run','0 0 * * * *')");jdbc.update("INSERT INTO tdm_task_runs(id,task_id,task_revision,requested_by,request_key,status,engine,config_json,hooks_json,updated_at) VALUES('run','task',1,1,'req','UNCERTAIN','API_FLOW','{}','[]',?)",java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(90)));when(tasks.runDetail("task","run")).thenAnswer(i->jdbc.queryForMap("SELECT * FROM tdm_task_runs WHERE id='run'"));}
 @Test void recoveryPreservesUncertaintyAndStopsScheduleWithoutReplay(){uncertain();as(()->recovery.close("task","run",new TaskRecoveryService.Resolution("UNCERTAIN",null,"Verified worker stopped and checked target rows in incident 123.",true)));assertEquals("CLOSED_UNCERTAIN",jdbc.queryForObject("SELECT status FROM tdm_task_runs WHERE id='run'",String.class));assertNull(jdbc.queryForObject("SELECT busy_run_id FROM tdm_tasks WHERE id='task'",String.class));assertNull(jdbc.queryForObject("SELECT schedule_cron FROM tdm_tasks WHERE id='task'",String.class));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM tdm_task_recoveries",Integer.class));verify(tasks,never()).run(anyString(),any());}
 @Test void recoveryRejectsUninvestigatedOrFreshOutcome(){uncertain();assertThrows(ApiException.class,()->as(()->recovery.close("task","run",new TaskRecoveryService.Resolution("UNCERTAIN",null,"short",false))));jdbc.update("UPDATE tdm_task_runs SET updated_at=CURRENT_TIMESTAMP");assertThrows(ApiException.class,()->as(()->recovery.close("task","run",new TaskRecoveryService.Resolution("UNCERTAIN",null,"Verified stopped with enough written evidence",true))));}
 @Test void adoptionGuardBlocksLegacyReplay(){uncertain();var guard=new TaskAdoptionGuard(jdbc);jdbc.update("UPDATE tdm_tasks SET reference_id='saved'");assertThrows(ApiException.class,()->guard.requireUnmanaged("API_FLOW","saved"));assertDoesNotThrow(()->guard.requireUnmanaged("API_FLOW","unmanaged"));}
}
