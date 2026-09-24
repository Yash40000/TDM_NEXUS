package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BankingDataServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private record Context(BankingDataService service, JdbcTemplate jdbc, AuditService audit, DriverManagerDataSource db) {}
    private Context context() {
        var db=new DriverManagerDataSource("jdbc:h2:mem:banking"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V109__linked_banking_data.sql")).execute(db);
        var jdbc=new JdbcTemplate(db);var audit=mock(AuditService.class);
        return new Context(new BankingDataService(jdbc,JSON,audit,new DataSourceTransactionManager(db)),jdbc,audit,db);
    }
    private AccessPrincipal user(long id){return new AccessPrincipal(id,"tester"+id,"Tester",Set.of(),Set.of("provision.read","provision.run"));}
    private BankingDataService.Request request(String key,int count){return new BankingDataService.Request("Banking test",new BankingDataEngine.Config(count,2,1,4,"2026-09-23","USD"),"fixed-seed",key,true);}

    @Test void twoThousandCustomerMilestoneHasDisjointKeysAndExactSavedReplay() throws Exception {
        var c=context();
        AccessContext.callAs(user(1),null,()->{
            var first=c.service.create(request("banking-first-1000",1000));
            var second=c.service.create(request("banking-next-1000",1000));
            assertEquals(1,first.path("firstCustomer").asLong());assertEquals(1001,second.path("firstCustomer").asLong());
            assertEquals(1000,first.path("evidence").path("customers").asInt());
            assertEquals(13000,first.path("evidence").path("totalRecords").asInt());
            assertTrue(first.path("evidence").path("failedTransactions").asInt()>0);
            String a=c.service.download(first.path("runId").asText()), b=c.service.download(second.path("runId").asText());
            Set<String> idsA=identities(a),idsB=identities(b);assertTrue(Collections.disjoint(idsA,idsB));assertEquals(15000,idsA.size());
            var restarted=new BankingDataService(c.jdbc,JSON,c.audit,new DataSourceTransactionManager(c.db));
            assertEquals(a,restarted.download(first.path("runId").asText()));assertEquals(b,restarted.download(second.path("runId").asText()));
            assertEquals(first.path("sha256").asText(),ScenarioDataEngine.hash(a));
            var retry=restarted.create(request("banking-first-1000",1000));assertEquals(first.path("runId"),retry.path("runId"));assertTrue(retry.path("replayed").asBoolean());
            assertEquals(2001L,c.jdbc.queryForObject("SELECT next_customer FROM banking_data_allocator WHERE id=1",Long.class));
            assertEquals(2,restarted.list().size());return null;
        });
    }
    private Set<String> identities(String output){
        try {
            Set<String> ids=new HashSet<>();var root=JSON.readTree(output);
            for(var customer:root.path("customers")){ids.add(customer.path("customerId").asText());for(var account:customer.path("accounts")){
                ids.add(account.path("accountId").asText());for(var card:account.path("cards")){ids.add(card.path("cardId").asText());ids.add(card.path("pan").asText());}
                for(var tx:account.path("transactions"))ids.add(tx.path("transactionId").asText());
            }}return ids;
        }catch(Exception e){throw new AssertionError(e);}
    }
    @Test void configurationChangesAndDifferentOwnersStillUseDisjointGlobalAllocations() {
        var c=context();
        var a=AccessContext.callAs(user(1),null,()->c.service.create(request("same-request-key",2)));
        var request=new BankingDataService.Request("Other fanout",new BankingDataEngine.Config(2,3,2,20,"2026-09-23","QAR"),"other-seed","same-request-key",true);
        var b=AccessContext.callAs(user(2),null,()->c.service.create(request));
        String outA=AccessContext.callAs(user(1),null,()->c.service.download(a.path("runId").asText()));
        String outB=AccessContext.callAs(user(2),null,()->c.service.download(b.path("runId").asText()));
        assertTrue(Collections.disjoint(identities(outA),identities(outB)));
        AccessContext.callAs(user(2),null,()->{assertThrows(ApiException.class,()->c.service.get(a.path("runId").asText()));assertEquals(1,c.service.list().size());return null;});
    }
    @Test void sameKeyDifferentInputsConflictsAndReadOnlyCannotAllocate() {
        var c=context();AccessContext.callAs(user(1),null,()->{
            c.service.create(request("stable-request-key",2));
            assertThrows(ApiException.class,()->c.service.create(request("stable-request-key",3)));
            assertEquals(3L,c.jdbc.queryForObject("SELECT next_customer FROM banking_data_allocator WHERE id=1",Long.class));return null;
        });
        var readOnly=new AccessPrincipal(1L,"reader","Reader",Set.of(),Set.of("provision.read"));
        AccessContext.callAs(readOnly,null,()->{assertThrows(ApiException.class,()->c.service.create(request("another-request",2)));assertEquals(1,c.service.list().size());return null;});
        assertThrows(ApiException.class,c.service::list);
    }
    @Test void failedTransactionRollsBackAllocationAndSnapshot() {
        var c=context();doThrow(new IllegalStateException("audit unavailable")).when(c.audit).log(anyString(),anyString(),anyString());
        AccessContext.callAs(user(1),null,()->{
            assertThrows(IllegalStateException.class,()->c.service.create(request("rollback-request",2)));
            assertEquals(1L,c.jdbc.queryForObject("SELECT next_customer FROM banking_data_allocator WHERE id=1",Long.class));
            assertEquals(0,c.jdbc.queryForObject("SELECT COUNT(*) FROM banking_data_run",Integer.class));
            reset(c.audit);assertEquals(1,c.service.create(request("rollback-request",2)).path("firstCustomer").asInt());return null;
        });
    }
    @Test void concurrentProcessesSerializeSameKeyWithoutAllocatingTwice() throws Exception {
        var c=context();var other=new BankingDataService(c.jdbc,JSON,c.audit,new DataSourceTransactionManager(c.db));
        var executor=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try {
            var a=executor.submit(()->{gate.await();return AccessContext.callAs(user(1),null,()->c.service.create(request("concurrent-same-key",25)));});
            var b=executor.submit(()->{gate.await();return AccessContext.callAs(user(1),null,()->other.create(request("concurrent-same-key",25)));});
            gate.countDown();assertEquals(a.get(30,TimeUnit.SECONDS).path("runId"),b.get(30,TimeUnit.SECONDS).path("runId"));
            assertEquals(26L,c.jdbc.queryForObject("SELECT next_customer FROM banking_data_allocator WHERE id=1",Long.class));
        }finally{executor.shutdownNow();}
    }
    @Test void tamperedSnapshotCannotBeDownloadedOrReplayed() {
        var c=context();AccessContext.callAs(user(1),null,()->{
            var row=c.service.create(request("integrity-request",2));String id=row.path("runId").asText();
            c.jdbc.update("UPDATE banking_data_run SET output_json='{}' WHERE id=?",id);
            assertThrows(ApiException.class,()->c.service.download(id));assertThrows(ApiException.class,()->c.service.create(request("integrity-request",2)));return null;
        });
    }
}
