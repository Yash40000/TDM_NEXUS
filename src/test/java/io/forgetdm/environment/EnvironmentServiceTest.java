package io.forgetdm.environment;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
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
class EnvironmentServiceTest {
 JdbcTemplate jdbc; EnvironmentService service; DataSourceService sources;
 AccessPrincipal admin=new AccessPrincipal(1L,"admin","Admin",Set.of("ADMIN"),Set.of("admin.all"));
 AccessPrincipal tester=new AccessPrincipal(2L,"tester","Tester",Set.of(),Set.of("datascope.read","provision.run","reservation.manage"));
 @BeforeEach void setup(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:env"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");jdbc=new JdbcTemplate(ds);
  jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY,username VARCHAR(200),active BOOLEAN)");
  jdbc.update("INSERT INTO forge_users VALUES (1,'admin',TRUE),(2,'tester',TRUE),(3,'other',TRUE)");
  jdbc.execute("CREATE TABLE data_sources(id BIGINT PRIMARY KEY)");jdbc.update("INSERT INTO data_sources VALUES(10),(11)");
  jdbc.execute("CREATE TABLE masking_policies(id BIGINT PRIMARY KEY)");jdbc.update("INSERT INTO masking_policies VALUES(2)");
  for(String table:List.of("be_entity_execution_plans","be_entity_task_runs","business_entity_reservations"))jdbc.execute("CREATE TABLE "+table+"(id BIGINT PRIMARY KEY)");
  new ResourceDatabasePopulator(new ClassPathResource("db/migration/V122__tdm_environments.sql")).execute(ds);
  sources=mock(DataSourceService.class);var target=new DataSourceEntity();target.setId(10L);target.setEnvironment("QA");when(sources.getTargetCapable(anyLong())).thenReturn(target);
  service=new EnvironmentService(jdbc,sources,mock(GovernedReferenceGuard.class),mock(AuditService.class));
 }
 <T>T as(AccessPrincipal p,Supplier<T> work){return AccessContext.callAs(p,null,work);}
 EnvironmentService.Environment create(){return as(admin,()->service.save(null,new EnvironmentService.SaveRequest("QA",null,100,3,2L,true,null,List.of(new EnvironmentService.Member("tester","TESTER",Set.of(EnvironmentService.Action.LOAD,EnvironmentService.Action.RESERVE))),List.of(new EnvironmentService.Route("Core",10L,"qa")))));}
 @Test void creationAddsOwnerAndPersistsQuotaAndPolicy(){var e=create();assertEquals(2,e.members().size());assertEquals(2L,e.defaultPolicyId());assertEquals(100,e.maxEntitiesPerTask());}
 @Test void testerNeedsBothGlobalAndEnvironmentPermission(){var e=create();as(tester,()->service.authorize(e.id(),EnvironmentService.Action.LOAD,100,null));assertThrows(ApiException.class,()->as(tester,()->service.authorize(e.id(),EnvironmentService.Action.DELETE,1,null)));var noGlobal=new AccessPrincipal(2L,"tester","Tester",Set.of(),Set.of("datascope.read"));assertThrows(ApiException.class,()->as(noGlobal,()->service.authorize(e.id(),EnvironmentService.Action.LOAD,1,null)));}
 @Test void administratorCannotBypassMembership(){var e=create();var other=new AccessPrincipal(3L,"other","Other",Set.of(),Set.of("admin.all"));assertThrows(ApiException.class,()->as(other,()->service.authorize(e.id(),EnvironmentService.Action.LOAD,1,null)));}
 @Test void quotaAndReservationDurationAreEnforced(){var e=create();assertThrows(ApiException.class,()->as(tester,()->service.authorize(e.id(),EnvironmentService.Action.LOAD,101,null)));assertThrows(ApiException.class,()->as(tester,()->service.authorize(e.id(),EnvironmentService.Action.RESERVE,1,73)));}
 @Test void managedConnectionCannotOmitEnvironmentOrChangeSchema(){var e=create();assertThrows(ApiException.class,()->as(admin,()->service.guardTargets(null,EnvironmentService.Action.LOAD,1,null,List.of(new EnvironmentService.Route("Core",10L,"qa")))));assertThrows(ApiException.class,()->as(admin,()->service.guardTargets(e.id(),EnvironmentService.Action.LOAD,1,null,List.of(new EnvironmentService.Route("Core",10L,"production")))));}
 @Test void staleEditsCannotReplaceMembership(){var e=create();var r=new EnvironmentService.SaveRequest("QA",null,100,3,null,false,e.revision(),e.members(),e.connections());as(admin,()->service.save(e.id(),r));assertThrows(ApiException.class,()->as(admin,()->service.save(e.id(),r)));assertThrows(ApiException.class,()->as(tester,()->service.authorize(e.id(),EnvironmentService.Action.LOAD,1,null)));}
 @Test void testerCannotBecomeOwnerThroughSave(){var e=create();assertThrows(ApiException.class,()->as(tester,()->service.save(e.id(),new EnvironmentService.SaveRequest("QA",null,999,3,null,true,e.revision(),List.of(new EnvironmentService.Member("tester","OWNER",Set.of())),e.connections()))));}
 @Test void disabledEnvironmentStillPermitsAuthorizedRelease(){var e=create();as(admin,()->service.save(e.id(),new EnvironmentService.SaveRequest("QA",null,100,3,null,false,e.revision(),e.members(),e.connections())));as(tester,()->{service.authorizeRelease(e.id());return null;});}
 @Test void generationRequiresTheExistingSyntheticRunPermission(){var e=create();jdbc.update("UPDATE tdm_environment_members SET actions='GENERATE' WHERE username='tester'");assertThrows(ApiException.class,()->as(tester,()->service.authorize(e.id(),EnvironmentService.Action.GENERATE,1,null)));var generator=new AccessPrincipal(2L,"tester","Tester",Set.of(),Set.of("synthetic.run"));assertNotNull(as(generator,()->service.authorize(e.id(),EnvironmentService.Action.GENERATE,1,null)));}
}
