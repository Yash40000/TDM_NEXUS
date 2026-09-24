package io.forgetdm.discovery;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.*;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import java.sql.Connection;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class TemenosCloneLifecycleServiceTest {
    JdbcTemplate jdbc;
    TemenosExecutionService executions=mock(TemenosExecutionService.class);
    TemenosDeliveryService deliveries=mock(TemenosDeliveryService.class);
    ConnectionFactory connections=mock(ConnectionFactory.class);
    AuditService audit=mock(AuditService.class);
    TemenosCloneLifecycleService service;
    AccessPrincipal admin=new AccessPrincipal(1L,"operator","Operator",Set.of(),Set.of("admin.all"));
    List<TemenosTargetLoader.TargetTable> tables=List.of(new TemenosTargetLoader.TargetTable("CUSTOMER","clone","CUSTOMER","RECID","XMLRECORD"));
    TemenosDeliveryService.Plan plan=new TemenosDeliveryService.Plan("plan","s1",2L,"COMMITTED","Verified",tables,List.of(),"fingerprint","today");
    MockedStatic<TemenosTargetLoader> loader;
    @BeforeEach void setup()throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:clone_"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=200","sa","");jdbc=new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE temenos_execution(id VARCHAR(36) PRIMARY KEY,workspace_id VARCHAR(36))");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V113__temenos_clone_delivery.sql"),new ClassPathResource("db/migration/V115__temenos_clone_lifecycle.sql")).execute(ds);
        for(String id:List.of("s1","s2","s3"))jdbc.update("INSERT INTO temenos_execution(id,workspace_id) VALUES(?,'workspace')",id);
        var definition=TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_LIFE",false);
        when(executions.loadSnapshot(anyString())).thenAnswer(i->{String id=i.getArgument(0);if(!List.of("s1","s2","s3").contains(id))throw ApiException.notFound("Snapshot not found");return new TemenosExecutionService.Snapshot(id,"workspace",definition,new TemenosWorkspace.Result("VALIDATED",Map.of("CUSTOMER",1),List.of("CUSTOMER"),List.of(),List.of(new TemenosWorkspace.Output("CUSTOMER","001","<row><c1>"+id+"</c1></row>")),false,"Fixture",Map.of(),List.of()),"source-fingerprint");});
        when(deliveries.lifecyclePlan("plan")).thenReturn(plan);
        var target=new DataSourceEntity();target.setId(2L);target.setEnvironment("QA");
        when(deliveries.lifecycleTarget(any(),any())).thenReturn(target);when(deliveries.lifecycleTarget(any(),any(),anyBoolean())).thenReturn(target);
        when(connections.open(target)).thenAnswer(i->mock(Connection.class));
        loader=mockStatic(TemenosTargetLoader.class);
        loader.when(()->TemenosTargetLoader.recover(any(),anyList(),anyList(),anyString())).thenReturn(outcome("RECONCILED"));
        loader.when(()->TemenosTargetLoader.inspect(any(),anyList(),anyList())).thenReturn(new TemenosTargetLoader.Preflight(true,"POSTGRES",Map.of(),List.of(),"fingerprint"));
        loader.when(()->TemenosTargetLoader.refresh(any(),anyList(),anyList(),anyList(),anyString(),anyBoolean())).thenReturn(outcome("COMMITTED"));
        service=new TemenosCloneLifecycleService(jdbc,executions,deliveries,connections,audit);
    }
    @AfterEach void close(){if(loader!=null)loader.close();}
    TemenosTargetLoader.DeliveryResult outcome(String status){return new TemenosTargetLoader.DeliveryResult(status,Map.of("CUSTOMER",1),List.of(),"Fixture "+status);}
    <T>T as(Supplier<T> work){return AccessContext.callAs(admin,null,work);}
    TemenosCloneLifecycleService.Environment reserve(){return as(()->service.reserve(new TemenosCloneLifecycleService.Reserve("plan","Test clone",true)));}
    TemenosCloneLifecycleService.Environment plan(String clone,String execution){return as(()->service.planChange(clone,new TemenosCloneLifecycleService.Change(execution,null)));}
    TemenosCloneLifecycleService.Environment apply(String clone,String operation){return as(()->service.apply(clone,operation,new TemenosCloneLifecycleService.Confirm(true)));}
    @Test void reserveRefreshBookmarkAndRewindRetainTheSameReviewedScope() {
        var env=reserve();assertEquals("RESERVED",env.status());assertEquals(1,env.bookmarks().size());
        var change=plan(env.id(),"s2");assertEquals("READY",change.operations().get(0).status());
        var refreshed=apply(env.id(),change.operations().get(0).id());assertEquals("s2",refreshed.currentExecutionId());
        as(()->service.addBookmark(env.id(),new TemenosCloneLifecycleService.Name("After refresh")));
        var rewind=as(()->service.planChange(env.id(),new TemenosCloneLifecycleService.Change(null,env.bookmarks().get(0).id())));
        var rewindOp=rewind.operations().stream().filter(o->o.kind().equals("REWIND")).findFirst().orElseThrow();
        assertEquals("s1",apply(env.id(),rewindOp.id()).currentExecutionId());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM temenos_snapshot_hold",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM temenos_target_reservation",Integer.class));
    }
    @Test void duplicateReservationAndAliasesConflictEvenForTheSameOwner() {
        reserve();as(()->{assertThrows(ApiException.class,this::reserve);return null;});
        assertEquals(TemenosCloneGuard.keys(tables),TemenosCloneGuard.keys(List.of(new TemenosTargetLoader.TargetTable("OTHER","CLONE","customer","KEY","XML"))));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM temenos_clone_environment",Integer.class));
    }
    @Test void explicitConfirmationRequiredBeforeReservationAndWrites() {
        as(()->{assertThrows(ApiException.class,()->service.reserve(new TemenosCloneLifecycleService.Reserve("plan","Clone",false)));return null;});
        var env=reserve();var change=plan(env.id(),"s2");
        as(()->{assertThrows(ApiException.class,()->service.apply(env.id(),change.operations().get(0).id(),new TemenosCloneLifecycleService.Confirm(false)));return null;});
        loader.verify(()->TemenosTargetLoader.refresh(any(),anyList(),anyList(),anyList(),anyString(),anyBoolean()),never());
    }
    @Test void targetDriftBlocksReservationAndBookmark() {
        var env=reserve();loader.when(()->TemenosTargetLoader.recover(any(),anyList(),anyList(),anyString())).thenReturn(outcome("BLOCKED"));
        as(()->{assertThrows(ApiException.class,()->service.addBookmark(env.id(),new TemenosCloneLifecycleService.Name("Unsafe")));return null;});
        assertEquals(1,as(()->service.get(env.id())).bookmarks().size());
    }
    @Test void ownerAndAdminPermissionsCannotBeBypassed() {
        var env=reserve();
        var other=new AccessPrincipal(2L,"other","Other",Set.of(),Set.of("admin.all"));
        AccessContext.callAs(other,null,()->{assertThrows(ApiException.class,()->service.get(env.id()));assertTrue(service.list("workspace").isEmpty());return null;});
        var reader=new AccessPrincipal(1L,"reader","Reader",Set.of(),Set.of("discovery.read"));
        AccessContext.callAs(reader,null,()->{assertThrows(ApiException.class,()->service.get(env.id()));return null;});
    }
    @Test void uncertainWritePinsBothSnapshotsAndBlocksReleaseUntilReconciled() {
        var env=reserve();var change=plan(env.id(),"s2");String op=change.operations().get(0).id();
        loader.when(()->TemenosTargetLoader.refresh(any(),anyList(),anyList(),anyList(),anyString(),eq(false))).thenReturn(outcome("COMMIT_UNCERTAIN"));
        assertEquals("UNCERTAIN",apply(env.id(),op).status());
        as(()->{assertThrows(ApiException.class,()->service.release(env.id(),new TemenosCloneLifecycleService.Confirm(true)));assertThrows(ApiException.class,()->service.apply(env.id(),op,new TemenosCloneLifecycleService.Confirm(true)));return null;});
        loader.when(()->TemenosTargetLoader.refresh(any(),anyList(),anyList(),anyList(),anyString(),eq(true))).thenReturn(outcome("RECONCILED"));
        var recovered=as(()->service.reconcile(env.id(),op));assertEquals("s2",recovered.currentExecutionId());assertNull(recovered.activeOperationId());
        assertEquals("RESERVED",recovered.status());
    }
    @Test void interruptedApplyingLedgerCanRecoverButOtherOperationCannot() {
        var env=reserve();var change=plan(env.id(),"s2");String op=change.operations().get(0).id();
        jdbc.update("UPDATE temenos_clone_operation SET status='APPLYING' WHERE id=?",op);
        jdbc.update("UPDATE temenos_clone_environment SET status='BUSY',active_operation_id=? WHERE id=?",op,env.id());
        as(()->{assertThrows(ApiException.class,()->service.reconcile(env.id(),"other-op"));return null;});
        loader.when(()->TemenosTargetLoader.refresh(any(),anyList(),anyList(),anyList(),anyString(),eq(true))).thenReturn(outcome("SAFE_TO_RETRY"));
        var recovered=as(()->service.reconcile(env.id(),op));assertEquals("s1",recovered.currentExecutionId());assertEquals("ROLLED_BACK",recovered.operations().get(0).status());
    }
    @Test void stalePlanIsNeverAppliedAgainstANewerBaseline() {
        var env=reserve();var first=plan(env.id(),"s2").operations().get(0);var another=plan(env.id(),"s3").operations().stream().filter(o->o.afterExecutionId().equals("s3")).findFirst().orElseThrow();
        apply(env.id(),first.id());as(()->{assertThrows(ApiException.class,()->service.apply(env.id(),another.id(),new TemenosCloneLifecycleService.Confirm(true)));return null;});
    }
    @Test void releaseRemovesReservationsAndHoldsWithoutTargetDml() {
        var env=reserve();var released=as(()->service.release(env.id(),new TemenosCloneLifecycleService.Confirm(true)));
        assertEquals("RELEASED",released.status());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM temenos_snapshot_hold",Integer.class));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM temenos_target_reservation",Integer.class));
        loader.verify(()->TemenosTargetLoader.refresh(any(),anyList(),anyList(),anyList(),anyString(),anyBoolean()),never());
        as(()->{assertThrows(ApiException.class,()->service.planChange(env.id(),new TemenosCloneLifecycleService.Change("s2",null)));return null;});
    }
    @Test void activeScopeLockRejectsConcurrentOperation()throws Exception {
        var env=reserve();try(var lock=new TemenosCloneGuard(jdbc).lock(tables)) {
            as(()->{assertThrows(ApiException.class,()->service.addBookmark(env.id(),new TemenosCloneLifecycleService.Name("Concurrent")));return null;});
        }
    }
}
