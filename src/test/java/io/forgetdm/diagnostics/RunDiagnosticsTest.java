package io.forgetdm.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

class RunDiagnosticsTest {
    JdbcTemplate jdbc;
    RunDiagnostics logs;
    DataSourceTransactionManager manager;
    final AccessPrincipal admin = new AccessPrincipal(1L,"admin","Admin",Set.of(),Set.of("admin.all"));
    final AccessPrincipal owner = new AccessPrincipal(2L,"owner","Owner",Set.of(),Set.of("audit.read","provision.read"));
    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:diag_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V116__persistent_run_diagnostics.sql")).execute(ds);
        jdbc = new JdbcTemplate(ds); manager = new DataSourceTransactionManager(ds);
        logs = new RunDiagnostics(jdbc, new ObjectMapper(), manager);
    }
    <T> T as(AccessPrincipal p, Supplier<T> work) { return AccessContext.callAs(p,null,work); }
    void emit(String type, String level) { logs.emit("PROVISION","job-1",2L,type,level,"RUNNING",Map.of("rowsProcessed",12),null); }
    String id() { return jdbc.queryForObject("SELECT id FROM diagnostic_run WHERE native_run_id='job-1'",String.class); }
    long events() { return jdbc.queryForObject("SELECT COUNT(*) FROM diagnostic_event",Long.class); }
    @Test void retainedAcrossServiceRecreationAndCallerRollback() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> { emit("RUN_STARTED","INFO"); tx.setRollbackOnly(); });
        var recreated = new RunDiagnostics(jdbc,new ObjectMapper(),manager);
        assertEquals(1, ((List<?>)as(owner,()->recreated.events(id(),0,null,null)).get("events")).size());
    }
    @Test void ownerIsolationAndDeveloperRestriction() {
        logs.emit("PROVISION","job-1",2L,"RUN_FAILED","ERROR","FAILED",Map.of(),new SQLException("secret row", "42883", 4));
        String other = as(new AccessPrincipal(3L,"other","Other",Set.of(),Set.of("audit.read","provision.read")),()->logs.list(null,0).toString());
        assertFalse(other.contains("job-1"));
        assertThrows(ApiException.class,()->as(new AccessPrincipal(3L,"other","Other",Set.of(),Set.of("audit.read","provision.read")),()->logs.events(id(),0,null,null)));
        assertFalse(as(owner,()->logs.events(id(),0,null,null)).toString().contains("developer="));
        assertTrue(as(admin,()->logs.events(id(),0,null,null)).toString().contains("42883"));
        assertThrows(ApiException.class,()->as(owner,()->logs.configure(id(),"TRACE",15)));
    }
    @Test void engineRunEventsArePagedWithContextButWithoutDeveloperDetail() {
        assertEquals(false, logs.nativeRunEvents("GENERATION","job-9",0,50).get("recorded"));
        logs.emit("GENERATION","job-9",2L,"TRANSACTION_COMMITTED","INFO","RUNNING",Map.of("table","customer","rowsCommitted",500L,"commit",1),null);
        logs.emit("GENERATION","job-9",2L,"TRANSACTION_ROLLED_BACK","WARN","RUNNING",Map.of("table","customer","rowsRolledBack",20L,"outcome","ROLLED_BACK_ON_CLOSE"),
                new SQLException("duplicate key value 'jane@example.com'", "23505", 1));
        logs.emit("PROVISION","job-9",2L,"RUN_STARTED","INFO","RUNNING",Map.of(),null);   // same id, other engine
        Map<String, Object> first = logs.nativeRunEvents("GENERATION","job-9",0,1);   // no AccessContext needed: the engine checked the run
        assertEquals(true, first.get("recorded"));
        assertEquals(true, first.get("hasMore"));
        List<?> page = (List<?>) first.get("events");
        assertEquals(1, page.size());
        Map<?, ?> commit = (Map<?, ?>) page.get(0);
        assertEquals("TRANSACTION_COMMITTED", commit.get("type"));
        assertEquals(500, ((Number) ((Map<?, ?>) commit.get("context")).get("rowsCommitted")).intValue());
        Map<String, Object> second = logs.nativeRunEvents("GENERATION","job-9",((Number) first.get("nextAfter")).longValue(),50);
        List<?> rest = (List<?>) second.get("events");
        assertEquals(1, rest.size());
        assertEquals(false, second.get("hasMore"));
        String text = second.toString();
        assertTrue(text.contains("ROLLED_BACK_ON_CLOSE"), text);
        assertTrue(text.contains("errorReference"), text);
        assertFalse(text.contains("jane@example.com"), text);
        assertFalse(text.contains("frames") || text.contains("developer"), text);
    }
    @Test void modulePermissionRequiredEvenForOwner() {
        emit("RUN_STARTED","INFO");
        var revoked = new AccessPrincipal(2L,"owner","Owner",Set.of(),Set.of("audit.read"));
        assertTrue(((List<?>)as(revoked,()->logs.list(null,0)).get("runs")).isEmpty());
        assertThrows(ApiException.class,()->as(revoked,()->logs.events(id(),0,null,null)));
    }
    @Test void debugAndTraceAreExplicitAndExpire() {
        emit("RUN_STARTED","INFO"); emit("CHECKPOINT","DEBUG"); assertEquals(1,events());
        as(admin,()->logs.configure(id(),"DEBUG",15)); emit("CHECKPOINT","DEBUG"); emit("DETAIL","TRACE"); assertEquals(3,events());
        as(admin,()->logs.configure(id(),"TRACE",15)); emit("DETAIL","TRACE"); assertEquals(5,events());
        jdbc.update("UPDATE diagnostic_run SET trace_until=?",Timestamp.from(Instant.now().minusSeconds(1)));
        emit("DETAIL","TRACE"); assertEquals(5,events());
        assertEquals("STANDARD",as(owner,()->logs.events(id(),0,null,null)).get("effectiveLevel"));
        assertThrows(ApiException.class,()->as(admin,()->logs.configure(id(),"TRACE",1000)));
    }
    @Test void noPayloadsOrExceptionMessagesPersisted() {
        logs.emit("PROVISION","job-1",2L,"RUN_FAILED","ERROR","FAILED",
                Map.of("password","secret","payload","<row>private</row>","table","CUSTOMER","phase","token=abcd"),
                new SQLException("actual password=verysecret email=a@example.com value=123456", "42883", 0));
        String stored = jdbc.queryForList("SELECT * FROM diagnostic_event").toString();
        assertFalse(stored.contains("verysecret")); assertFalse(stored.contains("123456")); assertFalse(stored.contains("private"));
        assertTrue(stored.contains("42883")); assertTrue(stored.contains("CUSTOMER")); assertTrue(stored.contains("redacted"));
    }
    @Test void retentionDoesNotDeleteOtherTables() {
        emit("RUN_STARTED","INFO");
        jdbc.update("UPDATE diagnostic_event SET occurred_at=?", Timestamp.from(Instant.now().minus(46,ChronoUnit.DAYS)));
        jdbc.update("UPDATE diagnostic_run SET updated_at=?", Timestamp.from(Instant.now().minus(46,ChronoUnit.DAYS)));
        logs.purge(); assertEquals(0,events()); assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM diagnostic_run",Long.class));
    }
    @Test void cursorFiltersAndEventBudgetPreserveFailures() {
        emit("RUN_STARTED","INFO"); jdbc.update("UPDATE diagnostic_run SET event_count=20000");
        emit("PROGRESS","INFO"); emit("RUN_FAILED","ERROR");
        assertEquals(2,events()); assertEquals(1,jdbc.queryForObject("SELECT suppressed_count FROM diagnostic_run",Long.class));
        var page=as(owner,()->logs.events(id(),0,"ERROR",null)); assertEquals(1,((List<?>)page.get("events")).size());
        assertTrue(((List<?>)as(owner,()->logs.events(id(),((Number)page.get("nextAfter")).longValue(),null,null)).get("events")).isEmpty());
    }
    @Test void simultaneousFirstEventsShareOneRun() throws Exception {
        var pool=Executors.newFixedThreadPool(4);
        try { List<Future<?>> writes=new ArrayList<>(); for(int i=0;i<8;i++) writes.add(pool.submit(()->emit("PROGRESS","INFO"))); for(var write:writes) write.get(15,TimeUnit.SECONDS); }
        finally { pool.shutdownNow(); }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM diagnostic_run",Long.class)); assertEquals(8,events());
    }
    @Test void outageDoesNotReplayOrFailAnEngineButIsReported() {
        jdbc.execute("DROP TABLE diagnostic_event"); emit("RUN_STARTED","INFO");
        assertEquals(1L,as(admin,()->logs.list(null,0)).get("writeFailuresSinceStartup"));
    }
    @Test void virtualizationFailureRetainsDurableStageAndCause() throws Exception {
        var ops = new io.forgetdm.virtualization.VirtOps();
        org.springframework.test.util.ReflectionTestUtils.setField(ops,"diagnostics",logs);
        String nativeId = as(admin,()->ops.run("SNAPSHOT","fixture",()->{
            ops.stage("Capturing snapshot"); throw new IllegalStateException("raw confidential payload");
        }));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && jdbc.queryForObject("SELECT COUNT(*) FROM diagnostic_event WHERE event_type='OPERATION_FINISHED'",Long.class) == 0) Thread.sleep(20);
        String persisted = jdbc.queryForList("SELECT * FROM diagnostic_event").toString();
        assertTrue(persisted.contains("OPERATION_FINISHED"));
        assertTrue(persisted.contains("Capturing snapshot"));
        assertTrue(persisted.contains("IllegalStateException"));
        assertFalse(persisted.contains("raw confidential"));
        var restarted = new RunDiagnostics(jdbc,new ObjectMapper(),manager);
        assertTrue(as(admin,()->restarted.list("VIRTUALIZATION",0)).toString().contains(nativeId));
    }
    @Test void searchIsLiteralAndPagingDoesNotDropEvents() {
        for (int i=0;i<205;i++) emit("PROGRESS","INFO");
        var first=as(owner,()->logs.events(id(),0,null,null)); assertEquals(200,((List<?>)first.get("events")).size());
        assertEquals(true, first.get("hasMore"));
        var next=as(owner,()->logs.events(id(),((Number)first.get("nextAfter")).longValue(),null,null));
        assertEquals(5,((List<?>)next.get("events")).size());
        assertTrue(((List<?>)as(owner,()->logs.events(id(),0,null,"%" )).get("events")).isEmpty());
    }
}
