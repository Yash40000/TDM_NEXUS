package io.forgetdm.cdc;

import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static io.forgetdm.cdc.CdcMaskedSyncRunner.*;

/** Real PostgreSQL source and target schemas. Fixtures are fictional; cleanup only touches these unique schemas. */
class CdcMaskedSyncPostgresTest {
    String url,user,password,src,dst,job;CdcMaskedSyncRunner runner=new CdcMaskedSyncRunner(new MaskingEngine("cdc-test-secret"));Plan plan;
    Connection open()throws Exception{return DriverManager.getConnection(url,user,password);}
    void sql(String statement)throws Exception{try(Connection c=open();Statement s=c.createStatement()){s.execute(statement);}}
    @BeforeEach void setup()throws Exception {
        url=System.getenv("SCENARA_DISCOVERY_TEST_PG_URL");Assumptions.assumeTrue(url!=null&&!url.isBlank(),"Set test PostgreSQL connection environment");
        user=System.getenv("SCENARA_DISCOVERY_TEST_PG_USER");password=System.getenv("SCENARA_DISCOVERY_TEST_PG_PASSWORD");
        String suffix=Long.toUnsignedString(System.nanoTime(),36);src="cdc_sync_src_"+suffix;dst="cdc_sync_dst_"+suffix;job=UUID.randomUUID().toString();
        sql("CREATE SCHEMA "+src);sql("CREATE SCHEMA "+dst);
        for(String schema:List.of(src,dst)) {
            sql("CREATE TABLE "+schema+".customers(id bigint PRIMARY KEY, name text, address text, line1 text, city text, note "+(schema.equals(src)?"text":"varchar(8)")+")");
            sql("CREATE TABLE "+schema+".accounts(id bigint PRIMARY KEY, customer_id bigint REFERENCES "+schema+".customers(id), balance numeric(12,2))");
        }
        sql("INSERT INTO "+src+".customers VALUES(1,'Fictional Person','12 Demo Road Pune Maharashtra 411001 India','12 Demo Road','Pune','good')");
        sql("INSERT INTO "+src+".accounts VALUES(10,1,100.50)");
        try(Connection s=open();Connection t=open()) {
            List<Rule> rules=List.of(new Rule("name","FULL_NAME",null,null,null),new Rule("address","ADDRESS_IN","FULL","SOURCE=address",null),new Rule("line1","ADDRESS_IN","LINE1","SOURCE=address",null),new Rule("city","ADDRESS_IN","CITY","SOURCE=address",null));
            plan=new Plan(1,"epoch",src,dst,List.of(new TablePlan("accounts","accounts",metadata(s,src,"accounts"),metadata(t,dst,"accounts"),List.of()),new TablePlan("customers","customers",metadata(s,src,"customers"),metadata(t,dst,"customers"),rules)),30,500,1000,runner.fingerprint());
        }
    }
    @AfterEach void cleanup()throws Exception {if(src==null)return;try(Connection c=open();Statement s=c.createStatement()) {
        s.execute("DROP SCHEMA "+src+" CASCADE");s.execute("DROP SCHEMA "+dst+" CASCADE");
        if(c.getMetaData().getTables(null,"scenara_cdc","sync_table_owner",null).next()) {
            try(PreparedStatement p=c.prepareStatement("DELETE FROM scenara_cdc.sync_table_owner WHERE job_id=?")){p.setString(1,job);p.executeUpdate();}
            try(PreparedStatement p=c.prepareStatement("DELETE FROM scenara_cdc.sync_checkpoint WHERE job_id=?")){p.setString(1,job);p.executeUpdate();}
        }
    }}
    Result run(long baseline,List<Event> events)throws Exception{try(Connection s=open();Connection t=open()){return runner.run(s,t,job,plan,baseline,cursor->events.stream().filter(e->e.id()>cursor).toList(),()->true);}}
    Event event(long id,String table,String op,String key){return new Event(id,src,table,op,Map.of("id",key));}
    String value(String expression)throws Exception{try(Connection c=open();Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT "+expression)){r.next();return r.getString(1);}}
    @Test void baselinePartialUpdateHydratedParentDeleteAndRestartCheckpoint()throws Exception {
        assertEquals(2,run(0,List.of()).upserts());
        assertNotEquals("Fictional Person",value("name FROM "+dst+".customers WHERE id=1"));
        String full=value("address FROM "+dst+".customers WHERE id=1");assertTrue(full.contains(value("line1 FROM "+dst+".customers WHERE id=1")));assertTrue(full.contains(value("city FROM "+dst+".customers WHERE id=1")));
        sql("UPDATE "+src+".customers SET address='99 Fiction Lane Delhi 110001 India' WHERE id=1");
        assertEquals(1,run(0,List.of(event(1,"customers","U","1"))).checkpoint());
        assertNotEquals(full,value("address FROM "+dst+".customers WHERE id=1"));
        assertEquals(0,run(0,List.of(event(1,"customers","U","1"))).upserts(),"committed cursor survives a new connection/worker");
        sql("INSERT INTO "+src+".customers VALUES(2,'Second Fiction','77 Demo Street Mumbai 400001 India','77 Demo Street','Mumbai','good')");
        sql("INSERT INTO "+src+".accounts VALUES(20,2,250)");
        assertEquals(2,run(0,List.of(event(2,"accounts","I","20"))).upserts(),"hydrates referenced parent even before its own event batch");
        assertEquals("2",value("customer_id FROM "+dst+".accounts WHERE id=20"));
        sql("DELETE FROM "+src+".accounts WHERE id=10");sql("DELETE FROM "+src+".customers WHERE id=1");
        assertEquals(2,run(0,List.of(event(3,"customers","D","1"),event(4,"accounts","D","10"))).deletes());
        assertEquals("0",value("count(*) FROM "+dst+".customers WHERE id=1"));
    }
    @Test void failureRollsBackTargetAndCheckpointAndRetryRecovers()throws Exception {
        run(0,List.of());String previous=value("name FROM "+dst+".customers WHERE id=1");
        sql("UPDATE "+src+".customers SET name='Changed Fiction',note='far too long for target' WHERE id=1");
        assertThrows(SQLException.class,()->run(0,List.of(event(1,"customers","U","1"))));
        assertEquals(previous,value("name FROM "+dst+".customers WHERE id=1"));
        assertEquals("0",value("checkpoint FROM scenara_cdc.sync_checkpoint WHERE job_id='"+job+"'"));
        sql("UPDATE "+src+".customers SET note='fixed' WHERE id=1");assertEquals(1,run(0,List.of(event(1,"customers","U","1"))).checkpoint());
    }
    @Test void pauseAndSchemaDriftStopBeforeCommit()throws Exception {
        try(Connection s=open();Connection t=open()){assertThrows(ApiException.class,()->runner.run(s,t,job,plan,0,n->List.of(),()->false));}
        assertEquals("0",value("count(*) FROM "+dst+".customers"));run(0,List.of());
        sql("ALTER TABLE "+src+".customers ADD COLUMN another text");
        assertThrows(ApiException.class,()->run(0,List.of(event(1,"customers","U","1"))));
    }
    @Test void refusesExistingDataAndOtherJobOwnership()throws Exception {
        sql("INSERT INTO "+dst+".customers(id) VALUES(99)");assertThrows(ApiException.class,()->run(0,List.of()));
        sql("DELETE FROM "+dst+".customers");run(0,List.of());
        try(Connection s=open();Connection t=open()){assertThrows(ApiException.class,()->runner.run(s,t,UUID.randomUUID().toString(),plan,0,n->List.of(),()->true));}
    }
    @Test void sourceSnapshotStartsAfterBufferedEventsAreSelected()throws Exception {
        run(0,List.of());
        try(Connection s=open();Connection t=open()) {
            runner.run(s,t,job,plan,0,cursor->{try{sql("UPDATE "+src+".customers SET name='Latest Fiction' WHERE id=1");}catch(Exception e){throw new RuntimeException(e);}return List.of(event(1,"customers","U","1"));},()->true);
        }
        var customer=plan.tables().stream().filter(x->x.source().equals("customers")).findFirst().orElseThrow();
        try(Connection c=open()){Map<String,String> raw=fetch(c,src,customer,Map.of("id","1"));assertEquals(runner.mask(customer,raw).get("name"),value("name FROM "+dst+".customers WHERE id=1"));}
    }
    @Test void actualLogicalCaptureFeedsMaskedTarget()throws Exception {
        var ds=new io.forgetdm.datasource.DataSourceEntity();ds.setId(987654L);ds.setName("isolated CDC fixture");ds.setKind("POSTGRES");ds.setJdbcUrl(url);ds.setUsername(user);ds.setPassword(password);
        var provider=new PostgresCdcProvider();assertTrue(provider.preflight(ds).ok(),"Test PostgreSQL must have logical replication configured");
        String slot="scenara_test_"+Long.toUnsignedString(System.nanoTime(),36);
        var info=provider.createSlot(ds,slot);var capture=new CdcCaptureEntity();capture.setSlotName(slot);capture.setConfirmedLsn(info.confirmedLsn());
        try {
            run(0,List.of());sql("UPDATE "+src+".customers SET address='45 Demo Chennai 600001 India' WHERE id=1");
            List<Event> decoded=new ArrayList<>();long id=0;
            for(int attempt=0;attempt<5&&decoded.isEmpty();attempt++) {
                try(var result=provider.poll(ds,capture,5000,4000)) {
                    for(var change:result.changes())if(src.equals(change.schema))decoded.add(new Event(++id,change.schema,change.table,change.op,change.pk));
                    if(!decoded.isEmpty())run(0,decoded);
                    capture.setConfirmedLsn(result.confirmedLsn());result.acknowledge();
                }
            }
            assertFalse(decoded.isEmpty(),"Expected a real WAL update");
            assertEquals("1",value("checkpoint FROM scenara_cdc.sync_checkpoint WHERE job_id='"+job+"'"));
            assertNotEquals("45 Demo Chennai 600001 India",value("address FROM "+dst+".customers WHERE id=1"));
        }finally{provider.dropSlot(ds,slot);}
    }

    @Test void savedJobLifecycleUsesDurableTargetCursorAndRechecksOwner()throws Exception {
        String control=src+"_ctl";sql("CREATE SCHEMA "+control);
        var ds=new org.postgresql.ds.PGSimpleDataSource();ds.setURL(url);ds.setUser(user);ds.setPassword(password);ds.setCurrentSchema(control);
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
        try(var input=getClass().getResourceAsStream("/db/migration/V137__cdc_masked_sync.sql")) {
            for(String statement:new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).split(";"))if(!statement.isBlank())jdbc.execute(statement);
        }
        var sources=org.mockito.Mockito.mock(io.forgetdm.datasource.DataSourceService.class);
        var source=new io.forgetdm.datasource.DataSourceEntity();source.setId(1L);source.setName("fixture source");source.setJdbcUrl(url);source.setUsername(user);source.setPassword(password);
        var target=new io.forgetdm.datasource.DataSourceEntity();target.setId(2L);target.setName("fixture target");target.setJdbcUrl(url);target.setUsername(user);target.setPassword(password);
        org.mockito.Mockito.when(sources.getSourceCapable(1L)).thenReturn(source);org.mockito.Mockito.when(sources.getTargetCapable(2L)).thenReturn(target);
        var captures=org.mockito.Mockito.mock(CdcCaptureRepository.class);var capture=new CdcCaptureEntity();capture.setId(1L);capture.setDataSourceId(1L);capture.setCaptureEpoch("epoch");capture.setSchemaName(src);capture.setStatus("ACTIVE");
        org.mockito.Mockito.when(captures.findByDataSourceId(1L)).thenReturn(Optional.of(capture));
        var changes=org.mockito.Mockito.mock(CdcChangeRepository.class);var cdc=org.mockito.Mockito.mock(CdcService.class);
        org.mockito.Mockito.when(changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        var ruleRepo=org.mockito.Mockito.mock(io.forgetdm.policy.MaskingRuleRepository.class);var rule=new io.forgetdm.policy.MaskingRuleEntity();rule.setSchemaName(src);rule.setTableName("customers");rule.setColumnName("name");rule.setFunction("FULL_NAME");
        org.mockito.Mockito.when(ruleRepo.findByPolicyId(10L)).thenReturn(List.of(rule));
        var references=org.mockito.Mockito.mock(io.forgetdm.security.GovernedReferenceGuard.class);var policy=new io.forgetdm.policy.MaskingPolicyEntity();policy.setId(10L);policy.setDataSourceId(1L);policy.setSchemaName(src);
        org.mockito.Mockito.when(references.policy(10L)).thenReturn(policy);
        var access=org.mockito.Mockito.mock(io.forgetdm.security.AccessControlService.class);
        var owner=new io.forgetdm.security.AccessPrincipal(101L,"fixture","Fixture",Set.of(),Set.of("virtualization.manage","policy.read"));
        org.mockito.Mockito.when(access.principal(101L)).thenReturn(owner);
        var service=new CdcMaskedSyncService(jdbc,sources,new io.forgetdm.datasource.ConnectionFactory(),captures,changes,cdc,ruleRepo,references,access,runner,
                org.mockito.Mockito.mock(io.forgetdm.environment.EnvironmentService.class),org.mockito.Mockito.mock(io.forgetdm.audit.AuditService.class),new com.fasterxml.jackson.databind.ObjectMapper());
        try {
            var request=new CdcMaskedSyncService.Request("Fixture sync",1,2,10,src,dst,List.of(new CdcMaskedSyncService.Mapping("customers","customers"),new CdcMaskedSyncService.Mapping("accounts","accounts")),30,500,1000,true);
            var created=io.forgetdm.security.AccessContext.callAs(owner,null,()->service.create(request));job=created.get("id").toString();
            assertEquals("PAUSED",created.get("status"));assertEquals("0",value("count(*) FROM "+dst+".customers"));
            jdbc.update("UPDATE cdc_masked_sync SET status='ACTIVE' WHERE id=?",job);service.execute(job);
            assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM cdc_masked_sync WHERE id=?",String.class,job));
            assertEquals(2L,jdbc.queryForObject("SELECT rows_loaded FROM cdc_masked_sync WHERE id=?",Long.class,job));
            sql("UPDATE "+src+".customers SET name='Updated Fiction' WHERE id=1");
            var event=new CdcChangeEntity();event.setId(1L);event.setXid(99L);event.setSchemaName(src);event.setTableName("customers");event.setOp("U");event.setPkJson("{\"id\":\"1\"}");
            org.mockito.Mockito.when(changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.eq(0L),org.mockito.ArgumentMatchers.any())).thenReturn(List.of(event));
            service.execute(job);assertEquals(1L,jdbc.queryForObject("SELECT checkpoint FROM cdc_masked_sync WHERE id=?",Long.class,job));
            long writes=jdbc.queryForObject("SELECT rows_loaded FROM cdc_masked_sync WHERE id=?",Long.class,job);
            jdbc.update("UPDATE cdc_masked_sync SET checkpoint=0 WHERE id=?",job);service.execute(job);
            assertEquals(writes,jdbc.queryForObject("SELECT rows_loaded FROM cdc_masked_sync WHERE id=?",Long.class,job),"target cursor wins over a stale application mirror");
            assertEquals(1L,jdbc.queryForObject("SELECT checkpoint FROM cdc_masked_sync WHERE id=?",Long.class,job));
            org.mockito.Mockito.when(access.principal(101L)).thenReturn(new io.forgetdm.security.AccessPrincipal(101L,"fixture","Fixture",Set.of(),Set.of()));
            service.execute(job);assertEquals("ERROR",jdbc.queryForObject("SELECT status FROM cdc_masked_sync WHERE id=?",String.class,job));
        }finally{service.shutdown();sql("DROP SCHEMA "+control+" CASCADE");}
    }

}
