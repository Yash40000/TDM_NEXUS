package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.security.GovernedReferenceGuard;
import org.junit.jupiter.api.*;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real metadata DB transactions/row locks; repository reads and writes use the same transaction. */
class BusinessEntityReservationServiceTest {
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    BusinessEntityReservationRepository repo;
    BusinessEntityReservationMemberRepository members;
    BusinessEntityService entities;
    DataSourceService sources;
    ConnectionFactory connections;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    BusinessEntityReservationService service;
    BusinessEntityMemberEntity root;

    @BeforeEach void setup() throws Exception {
        String url="jdbc:h2:mem:entity_reserve_"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000";
        var db=new DriverManagerDataSource(url,"sa",""); jdbc=new JdbcTemplate(db); tx=new TransactionTemplate(new DataSourceTransactionManager(db));
        jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)"); jdbc.update("INSERT INTO business_entities VALUES(1),(2)");
        jdbc.execute("CREATE TABLE data_sources(id BIGINT PRIMARY KEY)"); jdbc.update("INSERT INTO data_sources VALUES(10)");
        jdbc.execute("CREATE TABLE held(id BIGINT PRIMARY KEY, entity_id BIGINT, status VARCHAR(20), payload TEXT)");
        jdbc.execute("CREATE TABLE held_members(id BIGINT PRIMARY KEY, reservation_id BIGINT, payload TEXT)");
        jdbc.execute("CREATE TABLE customers(id INT PRIMARY KEY)"); jdbc.update("INSERT INTO customers VALUES(1),(2),(3)");
        jdbc.execute("CREATE TABLE accounts(id INT PRIMARY KEY)"); jdbc.update("INSERT INTO accounts VALUES(10)");
        repo=mock(BusinessEntityReservationRepository.class); members=mock(BusinessEntityReservationMemberRepository.class);
        entities=mock(BusinessEntityService.class); sources=mock(DataSourceService.class); connections=mock(ConnectionFactory.class);
        var ds=new DataSourceEntity(); ds.setId(10L); ds.setKind("H2"); ds.setJdbcUrl(url); when(sources.get(10L)).thenReturn(ds);
        when(connections.open(ds)).thenAnswer(call->DriverManager.getConnection(url,"sa",""));
        String lockEntity=BusinessEntityReservationRepository.class.getMethod("lockEntity",Long.class).getAnnotation(Query.class).value().replace(":entityId","?");
        String lockSources=BusinessEntityReservationRepository.class.getMethod("lockSources",List.class).getAnnotation(Query.class).value();
        when(repo.lockEntity(anyLong())).thenAnswer(call->jdbc.queryForObject(lockEntity,Long.class,call.<Long>getArgument(0)));
        when(repo.lockSources(anyList())).thenAnswer(call->{ List<Long> ids=call.getArgument(0); return jdbc.queryForList(lockSources.replace(":ids",String.join(",",Collections.nCopies(ids.size(),"?"))),Long.class,ids.toArray()); });
        AtomicLong ids=new AtomicLong();
        when(repo.save(any())).thenAnswer(call->{ BusinessEntityReservationEntity row=call.getArgument(0); if(row.getId()==null)row.setId(ids.incrementAndGet());
            jdbc.update("MERGE INTO held KEY(id) VALUES(?,?,?,?)",row.getId(),row.getEntityId(),row.getStatus(),json.writeValueAsString(row)); return row; });
        when(repo.findByStatus(anyString())).thenAnswer(call->jdbc.query("SELECT payload FROM held WHERE status=?",(rs,n)->read(rs.getString(1),BusinessEntityReservationEntity.class),call.<String>getArgument(0)));
        when(repo.findByEntityIdAndStatus(anyLong(),anyString())).thenAnswer(call->jdbc.query("SELECT payload FROM held WHERE entity_id=? AND status=?",(rs,n)->read(rs.getString(1),BusinessEntityReservationEntity.class),call.<Long>getArgument(0),call.<String>getArgument(1)));
        when(repo.findById(anyLong())).thenAnswer(call->jdbc.query("SELECT payload FROM held WHERE id=?",(rs,n)->read(rs.getString(1),BusinessEntityReservationEntity.class),call.<Long>getArgument(0)).stream().findFirst());
        AtomicLong memberIds=new AtomicLong();
        when(members.saveAll(any())).thenAnswer(call->{ List<BusinessEntityReservationMemberEntity> rows=call.getArgument(0); for(var row:rows){row.setId(memberIds.incrementAndGet());jdbc.update("INSERT INTO held_members VALUES(?,?,?)",row.getId(),row.getReservationId(),json.writeValueAsString(row));}return rows;});
        when(members.findByReservationIdOrderByIdAsc(anyLong())).thenAnswer(call->jdbc.query("SELECT payload FROM held_members WHERE reservation_id=? ORDER BY id",(rs,n)->read(rs.getString(1),BusinessEntityReservationMemberEntity.class),call.<Long>getArgument(0)));
        root=member(1L,"customers"); design(1L,List.of(root)); design(2L,List.of(member(2L,"customers")));
        service=newService();
    }
    private <T> T read(String raw,Class<T> type){try{return json.readValue(raw,type);}catch(Exception e){throw new IllegalStateException(e);}}
    private BusinessEntityReservationService newService(){return new BusinessEntityReservationService(entities,repo,members,mock(BusinessEntitySnapshotRepository.class),sources,connections,mock(AuditService.class),mock(BusinessEntityCapsuleService.class),mock(GovernedReferenceGuard.class));}
    private BusinessEntityMemberEntity member(long id,String table){var m=new BusinessEntityMemberEntity();m.setId(id);m.setDataSourceId(10L);m.setSchemaName("public");m.setTableName(table);m.setLogicalRole(table);m.setKeyColumns("id");return m;}
    private void design(long id,List<BusinessEntityMemberEntity> rows){var e=new BusinessEntityDefinitionEntity();e.setId(id);e.setName("Entity "+id);e.setRootTable("customers");e.setBusinessKeyColumns("id");when(entities.getDetail(id)).thenReturn(new BusinessEntityService.BusinessEntityDetail(e,rows,null,Map.of(10L,"Fixture")));}
    private BusinessEntityReservationService.ReservationRequest request(List<Map<String,Object>> keys){return new BusinessEntityReservationService.ReservationRequest("Test",null,null,null,null,"QA",null,keys.size(),24,"BLOCK",keys,Map.of(),false,null);}
    private BusinessEntityReservationService.ReservationDetail reserve(long entity,int... ids){var keys=new ArrayList<Map<String,Object>>();for(int id:ids)keys.add(Map.of("id",id));return tx.execute(s->service.reserve(entity,request(keys)));}
    private int count(){return jdbc.queryForObject("SELECT COUNT(*) FROM held",Integer.class);}

    @Test void managedReservationUsesTargetRouteAndDoesNotMutateEntityDefinition(){
        jdbc.update("INSERT INTO data_sources VALUES(11)");root.setSystemName("Core");
        var env=mock(io.forgetdm.environment.EnvironmentService.class);
        when(env.authorize(eq(7L),any(),anyLong(),any())).thenReturn(new io.forgetdm.environment.EnvironmentService.Environment(7L,"QA",null,100,7,null,true,1,List.of(),List.of(new io.forgetdm.environment.EnvironmentService.Route("Core",11L,"qa"))));
        service.setEnvironments(env);
        var req=new BusinessEntityReservationService.ReservationRequest("Target",null,null,null,null,null,null,1,24,"BLOCK",List.of(Map.of("id",1)),Map.of(),false,null,7L);
        var result=tx.execute(s->service.reserve(1L,req));
        assertEquals(7L,result.reservation().getEnvironmentId());assertEquals(11L,result.members().get(0).getDataSourceId());assertEquals("qa",result.members().get(0).getSchemaName());
        assertEquals(10L,root.getDataSourceId());assertEquals("public",root.getSchemaName());
    }

    @Test void duplicateAndPartialOverlapBlockedButDisjointAllowed(){reserve(1,1,2);assertThrows(ApiException.class,()->reserve(1,2));assertThrows(ApiException.class,()->reserve(1,2,3));reserve(1,3);assertEquals(2,count());}
    @Test void sameOwnerCannotBypassAndReleaseAllowsReuse(){var first=reserve(1,1);assertThrows(ApiException.class,()->reserve(1,1));io.forgetdm.security.AccessContext.callAs(new io.forgetdm.security.AccessPrincipal(1L,"administrator","Administrator",Set.of(),Set.of("admin.all")),null,()->tx.execute(s->service.release(first.reservation().getId())));reserve(1,1);assertEquals(2,count());}
    @Test void anotherUserCannotReleaseReservation(){var first=reserve(1,1);assertThrows(ApiException.class,()->io.forgetdm.security.AccessContext.callAs(new io.forgetdm.security.AccessPrincipal(2L,"other","Other",Set.of(),Set.of("reservation.manage")),null,()->service.release(first.reservation().getId())));}
    @Test void onlyOwnerOrAdminCanExtendAnActiveHold(){var first=reserve(1,1);long id=first.reservation().getId();
        assertThrows(ApiException.class,()->io.forgetdm.security.AccessContext.callAs(new io.forgetdm.security.AccessPrincipal(2L,"other","Other",Set.of(),Set.of("reservation.manage")),null,()->service.extend(id,48)));
        io.forgetdm.security.AccessContext.callAs(new io.forgetdm.security.AccessPrincipal(1L,"administrator","Administrator",Set.of(),Set.of("admin.all")),null,()->{
            var extended=service.extend(id,48);assertTrue(extended.reservation().getExpiresAt().isAfter(Instant.now().plusSeconds(47*3600)));
            service.release(id);assertThrows(ApiException.class,()->service.extend(id,48));return null;
        });
    }
    @Test void expiredReservationAllowsReuseWithoutWaitingForScheduler(){var first=reserve(1,1).reservation();first.setExpiresAt(Instant.now().minusSeconds(1));repo.save(first);reserve(1,1);assertEquals(2,count());}
    @Test void memberOverlapBlockedEvenWithDifferentRootKeys(){design(1,List.of(root,member(3,"accounts")));reserve(1,1);assertThrows(ApiException.class,()->reserve(1,2));assertEquals(1,count());}
    @Test void sameTableRecordsCannotBeReservedThroughAnotherEntity(){reserve(1,1);assertThrows(ApiException.class,()->reserve(2,1));assertEquals(1,count());}
    @Test void keyCaseOrderAndNumericRepresentationCannotBypass(){root.setKeyColumns("id,region");tx.execute(s->service.reserve(1L,request(List.of(Map.of("ID",1,"region","west")))));var keys=new LinkedHashMap<String,Object>();keys.put("REGION","west");keys.put("id",new java.math.BigDecimal("1.00"));assertThrows(ApiException.class,()->tx.execute(s->service.reserve(1L,request(List.of(keys)))));}
    @Test void scientificNumericKeysCannotBypass(){reserve(1,1);assertThrows(ApiException.class,()->tx.execute(s->service.reserve(1L,request(List.of(Map.of("id","1e0"))))));}
    @Test void duplicateIncompleteAndExtraKeysAreRejected(){for(var keys:List.of(List.<Map<String,Object>>of(Map.of("id",1),Map.of("ID",1)),List.<Map<String,Object>>of(Map.of("other",1)),List.<Map<String,Object>>of(Map.of("id",1,"extra",2))))assertThrows(ApiException.class,()->tx.execute(s->service.reserve(1L,request(keys))));assertEquals(0,count());}
    @Test void unreadableActiveEvidenceFailsClosed(){var first=reserve(1,1).reservation();first.setBusinessKeyValuesJson("broken");repo.save(first);assertThrows(ApiException.class,()->reserve(1,2));assertEquals(1,count());}
    @Test void failedMemberReadDoesNotCreateAPartialReservation(){design(1,List.of(root,member(3,"missing_table")));assertThrows(ApiException.class,()->reserve(1,1));assertEquals(0,count());}
    @Test void publishedMemberWithoutConfiguredKeyUsesItsPhysicalPrimaryKey(){
        var account=member(3,"accounts");account.setKeyColumns(null);design(1,List.of(root,account));
        var result=reserve(1,1);
        var captured=result.members().stream().filter(row->"accounts".equals(row.getTableName())).findFirst().orElseThrow();
        assertEquals("id",captured.getKeyColumns().toLowerCase(Locale.ROOT));
        assertEquals(List.of(Map.of("id",10)),read(captured.getRowKeysJson(),List.class));
    }
    @Test void reservationDefaultsToSavedRootSelectionCriteria(){
        root.setCompiledFilterExpr("id = 2");
        var request=new BusinessEntityReservationService.ReservationRequest("Selected",null,null,null,null,"QA",null,1,24,"BLOCK",null,Map.of(),false,null);
        var result=tx.execute(s->service.reserve(1L,request));
        assertEquals(List.of(Map.of("id",2)),read(result.reservation().getBusinessKeyValuesJson(),List.class));
    }
    @Test void concurrentInstancesCannotDoubleReserveAcrossEntities() throws Exception {
        var second=newService();var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{var tasks=new ArrayList<Future<Boolean>>();for(long id:List.of(1L,2L)){tasks.add(pool.submit(()->{start.await();try{tx.execute(s->(id==1?service:second).reserve(id,request(List.of(Map.of("id",1)))));return true;}catch(ApiException conflict){assertEquals(409,conflict.getStatus().value());return false;}}));}start.countDown();int winners=0;for(var task:tasks)if(task.get(10,TimeUnit.SECONDS))winners++;assertEquals(1,winners);assertEquals(1,count());}finally{pool.shutdownNow();}
    }
}
