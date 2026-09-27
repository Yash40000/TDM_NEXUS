package io.forgetdm.tasks;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class TaskHookServiceTest {
 JdbcTemplate jdbc;TaskHookService hooks;FlowStudioService flows;
 AccessPrincipal admin=new AccessPrincipal(1L,"admin","Admin",Set.of(),Set.of("admin.all"));
 @BeforeEach void setup(){
  jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:hooks"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa",""));
  jdbc.execute("CREATE TABLE tdm_task_hook_runs(id VARCHAR(36) PRIMARY KEY,task_run_id VARCHAR(36),ordinal_no INTEGER,kind VARCHAR(30),status VARCHAR(40),reference_id VARCHAR(100),message VARCHAR(2000),updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,UNIQUE(task_run_id,ordinal_no))");
  jdbc.execute("CREATE TABLE integration_endpoints(id VARCHAR(36) PRIMARY KEY,enabled BOOLEAN)");jdbc.update("INSERT INTO integration_endpoints VALUES('endpoint',TRUE)");
  jdbc.execute("CREATE TABLE integration_outbox(id VARCHAR(36) PRIMARY KEY,endpoint_id VARCHAR(36),event_type VARCHAR(100),payload_json TEXT,status VARCHAR(40),attempts INTEGER,next_attempt_at TIMESTAMP,created_at TIMESTAMP,updated_at TIMESTAMP)");
  flows=mock(FlowStudioService.class);when(flows.get("flow")).thenReturn(Map.of("status","PUBLISHED","kind","MINE"));
  when(flows.requestRun(eq("flow"),any())).thenReturn(Map.of("id","child","status","PENDING_APPROVAL"));when(flows.getRun("child")).thenReturn(Map.of("status","PENDING_APPROVAL"));
  hooks=new TaskHookService(jdbc,flows,new MockEnvironment());
 }
 <T>T as(Supplier<T> work){return AccessContext.callAs(admin,null,work);}
 @Test void webhookIsQueuedOnlyOnce(){var config=List.of(new TaskHookService.Hook("WEBHOOK","endpoint"));as(()->hooks.advance("run",config));as(()->hooks.advance("run",config));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM integration_outbox",Integer.class));}
 @Test void subsequentHookWaitsForDelivery(){var config=List.of(new TaskHookService.Hook("WEBHOOK","endpoint"),new TaskHookService.Hook("API_FLOW","flow"));as(()->hooks.advance("run",config));as(()->hooks.advance("run",config));verify(flows,never()).requestRun(anyString(),any());jdbc.update("UPDATE integration_outbox SET status='DELIVERED'");as(()->hooks.advance("run",config));verify(flows).requestRun(eq("flow"),any());}
 @Test void failedWebhookStopsTheChain(){var config=List.of(new TaskHookService.Hook("WEBHOOK","endpoint"),new TaskHookService.Hook("API_FLOW","flow"));as(()->hooks.advance("run",config));jdbc.update("UPDATE integration_outbox SET status='DEAD'");assertEquals("HOOKS_FAILED",as(()->hooks.advance("run",config)));verify(flows,never()).requestRun(anyString(),any());}
 @Test void pendingApprovalIsNotBypassed(){var config=List.of(new TaskHookService.Hook("API_FLOW","flow"));as(()->hooks.advance("run",config));assertEquals("HOOKS_RUNNING",as(()->hooks.advance("run",config)));verify(flows,never()).approve(anyString());verify(flows,never()).launch(anyString());}
 @Test void undeclaredTaskInputIsNotSent(){as(()->hooks.advance("run",List.of(new TaskHookService.Hook("API_FLOW","flow"))));verify(flows).requestRun(eq("flow"),argThat(r->r.inputs().isEmpty()));}
 @Test void declaredTaskRunInputCarriesCorrelation(){when(flows.get("flow")).thenReturn(Map.of("status","PUBLISHED","kind","MINE","definition",Map.of("inputs",Map.of("taskRunId",""))));as(()->hooks.advance("run",List.of(new TaskHookService.Hook("API_FLOW","flow"))));verify(flows).requestRun(eq("flow"),argThat(r->"run".equals(r.inputs().path("taskRunId").asText())));}
 @Test void laterApprovalLaunchesChildOnce(){var config=List.of(new TaskHookService.Hook("API_FLOW","flow"));as(()->hooks.advance("run",config));when(flows.getRun("child")).thenReturn(Map.of("status","APPROVED"));doAnswer(invocation->{when(flows.getRun("child")).thenReturn(Map.of("status","RUNNING"));return Map.of("id","child","status","RUNNING");}).when(flows).launch("child");as(()->hooks.advance("run",config));as(()->hooks.advance("run",config));verify(flows,times(1)).launch("child");verify(flows,never()).approve(anyString());}
 @Test void disabledEndpointIsRejectedAtDispatch(){jdbc.update("UPDATE integration_endpoints SET enabled=FALSE");assertEquals("HOOKS_FAILED",as(()->hooks.advance("run",List.of(new TaskHookService.Hook("WEBHOOK","endpoint")))));assertEquals("FAILED",jdbc.queryForObject("SELECT status FROM tdm_task_hook_runs",String.class));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM integration_outbox",Integer.class));}
 @Test void arbitraryScriptOrPathCannotExecute(){assertThrows(ApiException.class,()->as(()->{hooks.validate(List.of(new TaskHookService.Hook("SCRIPT","../shell")));return null;}));assertThrows(ApiException.class,()->as(()->{hooks.validate(List.of(new TaskHookService.Hook("SCRIPT","unknown")));return null;}));}
 @Test void nonAdminCannotAttachExternalHooks(){var p=new AccessPrincipal(2L,"tester","Tester",Set.of(),Set.of("provision.run"));assertThrows(ApiException.class,()->AccessContext.callAs(p,null,()->{hooks.validate(List.of(new TaskHookService.Hook("WEBHOOK","endpoint")));return null;}));}
 @Test void lostFlowDispatchIsNotReplayed(){when(flows.requestRun(eq("flow"),any())).thenThrow(new IllegalStateException("Acknowledgment lost"));var config=List.of(new TaskHookService.Hook("API_FLOW","flow"));assertEquals("HOOKS_FAILED",as(()->hooks.advance("run",config)));assertEquals("HOOKS_FAILED",as(()->hooks.advance("run",config)));verify(flows,times(1)).requestRun(eq("flow"),any());}
 @Test void immediatelyApprovedFlowIsDurablyClaimedAndCannotLaunchTwice(){
  when(flows.requestRun(eq("flow"),any())).thenReturn(Map.of("id","child","status","APPROVED"));when(flows.getRun("child")).thenReturn(Map.of("status","APPROVED"));
  var config=List.of(new TaskHookService.Hook("API_FLOW","flow"));as(()->hooks.advance("run",config));verify(flows,never()).launch(anyString());
  doAnswer(invocation->{assertEquals("LAUNCHING",jdbc.queryForObject("SELECT status FROM tdm_task_hook_runs",String.class));return Map.of("status","RUNNING");}).when(flows).launch("child");
  as(()->hooks.advance("run",config));as(()->hooks.advance("run",config));verify(flows,times(1)).launch("child");
 }
}
