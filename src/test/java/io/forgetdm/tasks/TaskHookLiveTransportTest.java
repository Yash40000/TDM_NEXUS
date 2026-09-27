package io.forgetdm.tasks;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.automation.IntegrationWebhookService;
import io.forgetdm.platform.ClusterLeaseService;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class TaskHookLiveTransportTest {
 JdbcTemplate jdbc;TaskHookService hooks;StandardEnvironment settings;ObjectMapper json=new ObjectMapper();
 AccessPrincipal admin=new AccessPrincipal(1L,"owner","Owner",Set.of(),Set.of("admin.all"));
 @BeforeEach void setup(){
  // Keep this disposable metadata database alive for the separate delivery connection.
  jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:transport"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa",""));
  jdbc.execute("CREATE TABLE tdm_task_hook_runs(id VARCHAR PRIMARY KEY,task_run_id VARCHAR,ordinal_no INT,kind VARCHAR,status VARCHAR,reference_id VARCHAR,message VARCHAR,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,UNIQUE(task_run_id,ordinal_no))");
  jdbc.execute("CREATE TABLE integration_endpoints(id VARCHAR PRIMARY KEY,name VARCHAR,kind VARCHAR,url VARCHAR,event_types VARCHAR,secret_env VARCHAR,enabled BOOLEAN,created_by VARCHAR,created_at TIMESTAMP,updated_at TIMESTAMP)");
  jdbc.execute("CREATE TABLE integration_outbox(id VARCHAR PRIMARY KEY,endpoint_id VARCHAR,event_type VARCHAR,payload_json VARCHAR,status VARCHAR,attempts INT,next_attempt_at TIMESTAMP,created_at TIMESTAMP,updated_at TIMESTAMP,delivered_at TIMESTAMP,last_error VARCHAR)");
  settings=new StandardEnvironment();hooks=new TaskHookService(jdbc,mock(FlowStudioService.class),settings);
 }
 @Test void taskWebhookActuallyArrivesOverHttpAndThenCompletes() throws Exception {
  var received=new AtomicReference<String>();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/hook",exchange->{received.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));exchange.sendResponseHeaders(204,-1);exchange.close();});server.start();
  try{
   var leases=mock(ClusterLeaseService.class);when(leases.acquire(anyString(),any())).thenReturn(true);
   var webhooks=new IntegrationWebhookService(jdbc,mock(AuditService.class),leases,json,true); // HTTP enabled only in this isolated test instance.
   AccessContext.callAs(admin,null,()->{
    String endpoint=(String)webhooks.save(null,new IntegrationWebhookService.EndpointRequest("Local acceptance","GENERIC","http://127.0.0.1:"+server.getAddress().getPort()+"/hook","TASK_COMPLETED",null,true)).get("id");
    var configured=List.of(new TaskHookService.Hook("WEBHOOK",endpoint));String id=UUID.randomUUID().toString();
    assertEquals("HOOKS_RUNNING",hooks.advance(id,configured));webhooks.dispatch();assertEquals("COMPLETED",hooks.advance(id,configured));
    assertTrue(received.get().contains(id));assertEquals("DELIVERED",jdbc.queryForObject("SELECT status FROM integration_outbox",String.class));return null;
   });
  }finally{server.stop(0);}
 }
 @Test void installedPythonScriptRunsWithNoInheritedSecrets(){
  String python=System.getenv("SCENARA_TEST_PYTHON");Assumptions.assumeTrue(python!=null,"Set an absolute local Python path for script acceptance");
  settings.getPropertySources().addFirst(new MapPropertySource("acceptance",Map.of("scenara.tasks.scripts.acceptance",Path.of("src/test/resources/tasks/acceptance_hook.py").toAbsolutePath().toString(),"scenara.tasks.interpreters.py",python)));
  AccessContext.callAs(admin,null,()->{String run=UUID.randomUUID().toString();var configured=List.of(new TaskHookService.Hook("SCRIPT","acceptance"));assertEquals("HOOKS_RUNNING",hooks.advance(run,configured));assertEquals("COMPLETED",hooks.advance(run,configured));assertEquals("Exit code 0",jdbc.queryForObject("SELECT message FROM tdm_task_hook_runs",String.class));return null;});
 }
}
