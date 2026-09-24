package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.*;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.sql.Connection;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemenosDeliveryServiceTest {
    final TemenosExecutionService executions=mock(TemenosExecutionService.class);
    final DataSourceService sources=mock(DataSourceService.class);
    final ConnectionFactory connections=mock(ConnectionFactory.class);
    final AuditService audit=mock(AuditService.class);
    final AccessPrincipal actor=new AccessPrincipal(1L,"operator","Operator",Set.of(),Set.of("admin.all"));
    final Connection sourceConnection=mock(Connection.class),targetConnection=mock(Connection.class);
    final DataSourceEntity source=new DataSourceEntity(),target=new DataSourceEntity();
    JdbcTemplate jdbc; TemenosDeliveryService service; MockedStatic<TemenosTargetLoader> loader;
    TemenosWorkspace.Definition definition; TemenosExecutionService.Snapshot snapshot;
    List<TemenosTargetLoader.TargetTable> mappings;

    @BeforeEach void setup() throws Exception {
        var db=new DriverManagerDataSource("jdbc:h2:mem:clone_"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=100", "sa", "");
        jdbc=new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE temenos_execution(id VARCHAR(36) PRIMARY KEY,delivery_state VARCHAR(32))");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V113__temenos_clone_delivery.sql"),new ClassPathResource("db/migration/V115__temenos_clone_lifecycle.sql")).execute(db);
        jdbc.update("INSERT INTO temenos_execution(id,delivery_state) VALUES('execution','NONE')");
        service=new TemenosDeliveryService(jdbc,new ObjectMapper(),executions,sources,connections,audit);
        source.setId(1L);source.setVersion(1L);source.setKind("ORACLE");source.setJdbcUrl("jdbc:source");source.setRole("SOURCE");source.setEnvironment("QA");
        target.setId(2L);target.setVersion(1L);target.setKind("POSTGRES");target.setJdbcUrl("jdbc:target");target.setRole("TARGET");target.setEnvironment("QA");
        when(sources.getSourceCapable(1L)).thenReturn(source);when(sources.getTargetCapable(2L)).thenReturn(target);
        when(connections.open(source)).thenReturn(sourceConnection);when(connections.open(target)).thenReturn(targetConnection);
        definition=TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_TEST",true);
        var result=TemenosWorkspace.execute(definition,TemenosDemoDatabase.records(),new io.forgetdm.core.mask.MaskingEngine("test-only-masking-secret-at-least-32-characters"));
        snapshot=new TemenosExecutionService.Snapshot("execution","workspace",definition,result,TemenosExecutionService.sourceFingerprint(source));
        when(executions.loadSnapshot("execution")).thenReturn(snapshot);
        mappings=definition.tables().stream().map(t->new TemenosTargetLoader.TargetTable(t.name(),"CLONE",t.physical(),"RECID","XMLRECORD")).toList();
        doAnswer(call->{jdbc.update("UPDATE temenos_execution SET delivery_state='LOADING',delivery_plan_id=? WHERE id='execution'",call.getArgument(1,String.class));return null;}).when(executions).claimDelivery(eq("execution"),anyString());
        doAnswer(call->{jdbc.update("UPDATE temenos_execution SET delivery_state=? WHERE id='execution'",call.getArgument(1,String.class));return null;}).when(executions).completeDelivery(eq("execution"),anyString());
        loader=mockStatic(TemenosTargetLoader.class);
        loader.when(()->TemenosTargetLoader.inspect(eq(targetConnection),anyList(),anyList())).thenReturn(new TemenosTargetLoader.Preflight(true,"POSTGRES",result.counts(),List.of("METADATA_ONLY"),"fingerprint"));
        outcome("COMMITTED");
    }
    @AfterEach void close(){loader.close();}
    <T>T as(Supplier<T> work){return AccessContext.callAs(actor,null,work);}
    TemenosDeliveryService.Plan plan(){return as(()->service.plan(new TemenosDeliveryService.Request("execution",2L,mappings)));}
    TemenosDeliveryService.Plan load(String id){return as(()->service.load(id,new TemenosDeliveryService.Confirmation(true)));}
    void outcome(String state){loader.when(()->TemenosTargetLoader.load(eq(targetConnection),anyList(),anyList(),eq("fingerprint"))).thenReturn(new TemenosTargetLoader.DeliveryResult(state,Map.of(),List.of(),"safe status"));}
    void recovery(String state){loader.when(()->TemenosTargetLoader.recover(eq(targetConnection),anyList(),anyList(),eq("fingerprint"))).thenReturn(new TemenosTargetLoader.DeliveryResult(state,Map.of(),List.of(),"safe recovery"));}

    @Test void rejectsUnconfirmedLoadBeforeLookingUpPlan(){as(()->{assertThrows(ApiException.class,()->service.load("missing",new TemenosDeliveryService.Confirmation(false)));return null;});verifyNoInteractions(connections);}
    @Test void permissionsCheckedBeforeSourceOrSnapshot(){var reader=new AccessPrincipal(1L,"reader","Reader",Set.of(),Set.of("discovery.read"));AccessContext.callAs(reader,null,()->{assertThrows(ApiException.class,()->service.plan(new TemenosDeliveryService.Request("execution",2L,mappings)));return null;});verifyNoInteractions(executions,connections);}
    @Test void rejectsProductionAndUnknownEnvironments(){for(String env:Arrays.asList("PROD","PRODUCTION","",null)){target.setEnvironment(env);assertThrows(ApiException.class,this::plan);}verifyNoInteractions(connections);}
    @Test void rejectsProductionSourceBeforePlanning(){source.setEnvironment("PROD");assertThrows(ApiException.class,this::plan);verifyNoInteractions(connections);}
    @Test void rejectsSourceRepointedAfterExtraction(){source.setJdbcUrl("jdbc:repointed");assertThrows(ApiException.class,this::plan);verifyNoInteractions(connections);}
    @Test void rejectsSourceObjectNamesAcrossRegistrations(){mappings=definition.tables().stream().map(t->new TemenosTargetLoader.TargetTable(t.name(),t.schema(),t.physical(),t.key(),t.payload())).toList();assertThrows(ApiException.class,this::plan);verifyNoInteractions(connections);}
    @Test void ordinaryProvisionPermissionDoesNotBypassPilotGovernance(){var operator=new AccessPrincipal(1L,"operator","Operator",Set.of(),Set.of("discovery.read","discovery.manage","provision.run","datasource.read"));AccessContext.callAs(operator,null,()->{assertThrows(ApiException.class,()->service.plan(new TemenosDeliveryService.Request("execution",2L,mappings)));return null;});verifyNoInteractions(executions,connections);}
    @Test void requiresAllApplicationsExactlyOnce(){mappings=mappings.subList(0,1);assertThrows(ApiException.class,this::plan);verifyNoInteractions(connections);}
    @Test void metadataPlanIsOrderedAndDoesNotLoad(){var reversed=new ArrayList<>(mappings);Collections.reverse(reversed);mappings=reversed;var plan=plan();assertEquals(snapshot.result().loadOrder(),plan.tables().stream().map(TemenosTargetLoader.TargetTable::application).toList());assertEquals("READY",plan.status());verify(executions,never()).claimDelivery(anyString());loader.verify(()->TemenosTargetLoader.load(any(),anyList(),anyList(),anyString()),never());}
    @Test void planOwnershipIsNotBypassedByAdmin(){var plan=plan();AccessContext.callAs(new AccessPrincipal(2L,"other","Other",Set.of(),Set.of("admin.all")),null,()->{assertThrows(ApiException.class,()->service.load(plan.id(),new TemenosDeliveryService.Confirmation(true)));return null;});verify(executions,never()).claimDelivery(anyString());}
    @Test void configurationDriftFailsBeforeTargetWrite(){var plan=plan();target.setVersion(2L);assertThrows(ApiException.class,()->load(plan.id()));verify(executions,never()).claimDelivery(anyString());}
    @Test void successfulInsertCannotBeReplayed(){var plan=plan();assertEquals("COMMITTED",load(plan.id()).status());assertThrows(ApiException.class,()->load(plan.id()));assertEquals(plan.id(),jdbc.queryForObject("SELECT delivery_plan_id FROM temenos_execution WHERE id='execution'",String.class));loader.verify(()->TemenosTargetLoader.load(eq(targetConnection),anyList(),anyList(),eq("fingerprint")),times(1));}
    @Test void uncertainCommitRequiresReadOnlyReconciliation(){outcome("COMMIT_UNCERTAIN");var plan=plan();assertEquals("UNCERTAIN",load(plan.id()).status());assertThrows(ApiException.class,()->load(plan.id()));recovery("RECONCILED");assertEquals("COMMITTED",as(()->service.reconcile(plan.id())).status());loader.verify(()->TemenosTargetLoader.load(eq(targetConnection),anyList(),anyList(),eq("fingerprint")),times(1));verify(executions).completeDelivery("execution","COMMITTED");}
    @Test void emptyRecoveryAllowsExplicitRetryOnly(){outcome("COMMIT_UNCERTAIN");var plan=plan();load(plan.id());recovery("SAFE_TO_RETRY");assertEquals("ROLLED_BACK",as(()->service.reconcile(plan.id())).status());loader.verify(()->TemenosTargetLoader.load(eq(targetConnection),anyList(),anyList(),eq("fingerprint")),times(1));outcome("COMMITTED");assertEquals("COMMITTED",load(plan.id()).status());}
    @Test void conflictingRecoveryKeepsUncertainty(){outcome("COMMIT_UNCERTAIN");var plan=plan();load(plan.id());recovery("BLOCKED");assertEquals("UNCERTAIN",as(()->service.reconcile(plan.id())).status());assertThrows(ApiException.class,()->load(plan.id()));}
    @Test void unrelatedPlanCannotReconcileAnotherDestination(){outcome("COMMIT_UNCERTAIN");var first=plan();var second=plan();load(first.id());jdbc.update("UPDATE temenos_clone_delivery SET status='ROLLED_BACK' WHERE id=?",second.id());assertThrows(ApiException.class,()->as(()->service.reconcile(second.id())));loader.verify(()->TemenosTargetLoader.recover(any(),anyList(),anyList(),anyString()),never());}
    @Test void activeLockBlocksInsertionAndRecovery() throws Exception {var plan=plan();try(var lock=jdbc.getDataSource().getConnection()){lock.setAutoCommit(false);try(var s=lock.prepareStatement("SELECT execution_id FROM temenos_clone_mutex WHERE execution_id='execution' FOR UPDATE")){s.executeQuery();assertThrows(ApiException.class,()->load(plan.id()));verify(executions,never()).claimDelivery(anyString());}finally{lock.rollback();}}}
    @Test void historyRechecksSourceAccess(){when(executions.get("execution")).thenThrow(ApiException.forbidden("revoked"));assertThrows(ApiException.class,()->as(()->service.list("execution")));}
    @Test void reservedScopeBlocksLegacyInsertionBeforeClaim() {
        var plan=plan();var now=java.sql.Timestamp.from(java.time.Instant.now());
        jdbc.update("INSERT INTO temenos_clone_environment(id,owner_user_id,delivery_plan_id,name,current_execution_id,status,created_at,updated_at) VALUES('reserved',1,'older','Existing clone','execution','RESERVED',?,?)",now,now);
        for(String key:TemenosCloneGuard.keys(mappings))jdbc.update("INSERT INTO temenos_target_reservation(scope_key,clone_id) VALUES(?,'reserved')",key);
        assertThrows(ApiException.class,()->load(plan.id()));verify(executions,never()).claimDelivery(anyString(),anyString());
        loader.verify(()->TemenosTargetLoader.load(any(),anyList(),anyList(),anyString()),never());
    }
    @Test void lifecycleRequiresSameImmutableWorkspaceAndNonproductionConfiguration() {
        var plan=load(plan().id());
        var changed=new TemenosExecutionService.Snapshot("other","other-workspace",definition,snapshot.result(),snapshot.sourceFingerprint());
        as(()->{assertThrows(ApiException.class,()->service.lifecycleTarget(plan,changed));return null;});
        target.setEnvironment("PROD");as(()->{assertThrows(ApiException.class,()->service.lifecycleTarget(plan,snapshot));return null;});
    }
    @Test void readOnlyLifecycleRecoveryAllowsSourceDriftButNeverTargetDrift() {
        var plan=load(plan().id());source.setVersion(2L);
        as(()->{assertThrows(ApiException.class,()->service.lifecycleTarget(plan,snapshot));assertEquals(target,service.lifecycleTarget(plan,snapshot,true));return null;});
        target.setVersion(2L);as(()->{assertThrows(ApiException.class,()->service.lifecycleTarget(plan,snapshot,true));return null;});
    }
}
