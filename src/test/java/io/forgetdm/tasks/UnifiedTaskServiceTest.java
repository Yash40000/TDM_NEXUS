package io.forgetdm.tasks;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.*;
import io.forgetdm.common.ApiException;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.provision.*;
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
class UnifiedTaskServiceTest {
 JdbcTemplate jdbc;UnifiedTaskService tasks;FlowStudioService flows;TaskHookService hooks;EnvironmentService environments;ObjectMapper json=new ObjectMapper();
 AccessPrincipal user=new AccessPrincipal(1L,"owner","Owner",Set.of(),Set.of("datascope.read","datascope.manage","provision.run"));
 @BeforeEach void setup(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:tasks"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");jdbc=new JdbcTemplate(ds);
  jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");jdbc.execute("CREATE TABLE tdm_environments(id BIGINT PRIMARY KEY)");jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");jdbc.update("INSERT INTO forge_users VALUES(1),(2)");
  new ResourceDatabasePopulator(new ClassPathResource("db/migration/V124__unified_tasks.sql")).execute(ds);
  environments=mock(EnvironmentService.class);flows=mock(FlowStudioService.class);hooks=mock(TaskHookService.class);
  tasks=new UnifiedTaskService(jdbc,environments,mock(DataScopeJobService.class),mock(SyntheticGenService.class),mock(ProvisioningService.class),mock(BusinessEntityEnterpriseService.class),mock(BusinessEntityLifecycleService.class),mock(BusinessEntityReservationService.class),flows,hooks,mock(AccessControlService.class),mock(AuditService.class));
  when(flows.get("demo")).thenReturn(Map.of("id","demo","status","PUBLISHED","kind","MINE"));
  when(flows.requestRun(eq("demo"),any())).thenReturn(Map.of("id","flow-run","status","APPROVED"));
  when(flows.getRun("flow-run")).thenReturn(Map.of("status","RUNNING"));when(hooks.advance(anyString(),anyList())).thenReturn("COMPLETED");
 }
 <T>T as(Supplier<T> work){return AccessContext.callAs(user,null,work);}
 String save(){return (String)as(()->tasks.save(null,new UnifiedTaskService.SaveRequest("API demo","FLOW","API_FLOW","demo",null,null,null,json.createObjectNode().put("count",1),List.of(new TaskHookService.Hook("API_FLOW","followup")),null,"UTC"))).get("id");}
 @Test void duplicateRequestDoesNotDispatchTwice(){String id=save();var request=new UnifiedTaskService.RunRequest("request-1",false,null);var a=as(()->tasks.run(id,request));var b=as(()->tasks.run(id,request));assertEquals(a.get("id"),b.get("id"));verify(flows,times(1)).requestRun(eq("demo"),any());}
 @Test void differentRequestCannotOverlapActiveRun(){String id=save();as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));assertEquals("BLOCKED",as(()->tasks.run(id,new UnifiedTaskService.RunRequest("b",false,null))).get("status"));verify(flows,times(1)).requestRun(eq("demo"),any());assertNotNull(as(()->tasks.get(id)).get("busy_run_id"));}
 @Test void hooksWaitForConfirmedSuccess(){String id=save();var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));verify(hooks,never()).advance(anyString(),anyList());when(flows.getRun("flow-run")).thenReturn(Map.of("status","COMPLETED"));as(()->{tasks.refreshRun((String)run.get("id"));return null;});verify(hooks).advance(eq((String)run.get("id")),anyList());assertEquals("COMPLETED",as(()->tasks.runDetail(id,(String)run.get("id"))).get("status"));assertNull(as(()->tasks.get(id)).get("busy_run_id"));}
 @Test void failedLoadDoesNotDispatchHooks(){String id=save();when(flows.getRun("flow-run")).thenReturn(Map.of("status","FAILED"));var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));assertEquals("FAILED",run.get("status"));verify(hooks,never()).advance(anyString(),anyList());}
 @Test void statusReadFailureKeepsConfirmedRunIdentifier(){String id=save();when(flows.getRun("flow-run")).thenThrow(new IllegalStateException("Network"));var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));assertEquals("flow-run",run.get("engine_run_id"));assertEquals("RUNNING",run.get("status"));}
 @Test void dispatchUncertaintyBlocksFurtherExecutions(){String id=save();when(flows.requestRun(eq("demo"),any())).thenThrow(new IllegalStateException("Lost acknowledgment"));assertEquals("UNCERTAIN",as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null))).get("status"));assertNotNull(as(()->tasks.get(id)).get("busy_run_id"));verify(hooks,never()).advance(anyString(),anyList());}
 @Test void otherOwnerCannotReadTaskOrHistory(){String id=save();var other=new AccessPrincipal(2L,"other","Other",Set.of(),Set.of("admin.all"));assertThrows(ApiException.class,()->AccessContext.callAs(other,null,()->tasks.history(id)));}
 @Test void historyCanBrowseBeyondFirstTwoHundredRuns(){String id=save();for(int n=0;n<205;n++)jdbc.update("INSERT INTO tdm_task_runs(id,task_id,task_revision,requested_by,request_key,status,engine,config_json,hooks_json) VALUES(?,?,1,1,?,'ARCHIVED','API_FLOW','{}','[]')","old-"+n,id,"legacy-"+n);assertEquals(200,as(()->tasks.history(id)).size());assertEquals(5,as(()->tasks.history(id,200)).size());assertThrows(ApiException.class,()->as(()->tasks.history(id,-1)));}
 @Test void staleUpdateAndCredentialsAreRejected(){String id=save();assertThrows(ApiException.class,()->as(()->tasks.save(id,new UnifiedTaskService.SaveRequest("Edit","FLOW","API_FLOW","demo",null,null,0,json.createObjectNode(),List.of(),null,"UTC"))));var params=json.createObjectNode();params.putObject("inputs").put("apiKey","test-secret");assertThrows(ApiException.class,()->as(()->tasks.save(null,new UnifiedTaskService.SaveRequest("Secrets","FLOW","API_FLOW","demo",null,null,null,params,List.of(),null,"UTC"))));}
 @Test void partialResultCannotTriggerHooks(){String id=save();when(flows.getRun("flow-run")).thenReturn(Map.of("status","PARTIAL_FAILED"));var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));assertEquals("PARTIAL_FAILED",run.get("status"));verify(hooks,never()).advance(anyString(),anyList());}
 @Test void pausedApprovalIsPreserved(){String id=save();when(flows.requestRun(eq("demo"),any())).thenReturn(Map.of("id","flow-run","status","PENDING_APPROVAL"));when(flows.getRun("flow-run")).thenReturn(Map.of("status","PENDING_APPROVAL"));as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));verify(flows,never()).approve(anyString());verify(flows,never()).launch(anyString());verify(hooks,never()).advance(anyString(),anyList());}
 @Test void decryptedFlowPayloadsNeverEnterTaskHistory(){String id=save();when(flows.getRun("flow-run")).thenReturn(Map.of("status","RUNNING","rows",List.of(Map.of("email","private@example.test")),"inputs",Map.of("secretValue","sensitive")));var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("a",false,null)));assertFalse(Objects.toString(run.get("result_json")).contains("private"));assertFalse(Objects.toString(run.get("result_json")).contains("sensitive"));}
 @Test void concurrentEditBeforeClaimPreventsDispatch(){String id=save();when(flows.get("demo")).thenAnswer(invocation->{jdbc.update("UPDATE tdm_tasks SET revision=revision+1 WHERE id=?",id);return Map.of("status","PUBLISHED","kind","MINE");});var result=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("race",false,null)));assertEquals("BLOCKED",result.get("status"));verify(flows,never()).requestRun(anyString(),any());}
 @Test void fractionalCountAndUnsupportedParametersAreRejected(){var p=json.createObjectNode().put("count",1.5);assertThrows(ApiException.class,()->as(()->tasks.save(null,new UnifiedTaskService.SaveRequest("Bad count","FLOW","API_FLOW","demo",null,null,null,p,List.of(),null,null))));p.put("count",1).put("targetSchema","ignored");assertThrows(ApiException.class,()->as(()->tasks.save(null,new UnifiedTaskService.SaveRequest("Unused option","FLOW","API_FLOW","demo",null,null,null,p,List.of(),null,null))));}
 @Test void launchFailureRetainsKnownChildAndCannotReplay(){String id=save();when(flows.getRun("flow-run")).thenReturn(Map.of("status","APPROVED"));when(flows.launch("flow-run")).thenThrow(new IllegalStateException("Lost response"));var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("launch",false,null)));assertEquals("UNCERTAIN",run.get("status"));assertEquals("flow-run",run.get("engine_run_id"));as(()->{tasks.refreshRun((String)run.get("id"));return null;});verify(flows,times(1)).launch("flow-run");}
 @Test void slowOrRepeatedApprovalStatusDoesNotLaunchTwice(){String id=save();when(flows.getRun("flow-run")).thenReturn(Map.of("status","APPROVED"));var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("launch",false,null)));as(()->{tasks.refreshRun((String)run.get("id"));tasks.refreshRun((String)run.get("id"));return null;});assertEquals("LAUNCHED",as(()->tasks.runDetail(id,(String)run.get("id"))).get("status"));verify(flows,times(1)).launch("flow-run");}
 @Test void indexedExtractUsesFrozenManifestAndRechecksEnvironmentOnDownload(){
  jdbc.update("INSERT INTO business_entities VALUES(1)");jdbc.update("INSERT INTO tdm_environments VALUES(7)");
  var extracts=mock(IndexedExtractService.class);tasks.setExtracts(extracts);
  var manifest=new IndexedExtractService.Manifest(1L,1,List.of(new IndexedExtractService.Captured(100L,1,List.of(new IndexedExtractService.Part(10L,"hash",2)))),2);
  when(extracts.freeze(eq(1L),any())).thenReturn(manifest);when(extracts.download(any(),anyString())).thenReturn("{}".getBytes());
  var p=json.createObjectNode().put("count",1);p.putObject("selection").putArray("conditions");
  var saved=as(()->tasks.save(null,new UnifiedTaskService.SaveRequest("Extract","EXTRACT","INDEX_EXTRACT",null,1L,7L,null,p,List.of(),null,"UTC")));
  String id=(String)saved.get("id");var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("extract-1",false,null)));assertEquals("COMPLETED",run.get("status"));
  assertTrue(run.get("config_json").toString().contains("extractManifest"));assertEquals(2,as(()->tasks.download(id,(String)run.get("id"))).length);
  verify(environments,atLeast(3)).authorize(7L,EnvironmentService.Action.EXTRACT,1,null);
  doThrow(ApiException.forbidden("Revoked")).when(environments).authorize(7L,EnvironmentService.Action.EXTRACT,1,null);
  assertThrows(ApiException.class,()->as(()->tasks.download(id,(String)run.get("id"))));verify(extracts,times(1)).download(any(),anyString());
 }
 @Test void uncertainHookPreventsNextScheduledOrManualRun(){
  String id=save();when(flows.getRun("flow-run")).thenReturn(Map.of("status","COMPLETED"));
  when(hooks.advance(anyString(),anyList())).thenAnswer(call->{jdbc.update("INSERT INTO tdm_task_hook_runs(id,task_run_id,ordinal_no,kind,status) VALUES ('hook',?,0,'API_FLOW','UNCERTAIN')",call.getArgument(0,String.class));return "HOOKS_FAILED";});
  var run=as(()->tasks.run(id,new UnifiedTaskService.RunRequest("uncertain-hook",false,null)));assertEquals("HOOKS_FAILED",run.get("status"));assertEquals(run.get("id"),as(()->tasks.get(id)).get("busy_run_id"));
  assertEquals("BLOCKED",as(()->tasks.run(id,new UnifiedTaskService.RunRequest("do-not-replay",false,null))).get("status"));verify(flows,times(1)).requestRun(anyString(),any());
 }
}
