package io.forgetdm.cdc;

import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.forgetdm.cdc.CdcMaskedSyncRunner.*;

/** Opt-in local Oracle fixtures; credentials stay in memory and no existing application rows are changed. */
class CdcMaskedSyncOracleTest {
    DataSourceEntity ds;String schema,parent,child,tp,tc,job;Plan plan;
    CdcMaskedSyncRunner runner=new CdcMaskedSyncRunner(new MaskingEngine("oracle-cdc-test"));
    Connection open()throws Exception{return DriverManager.getConnection(ds.getJdbcUrl(),ds.getUsername(),ds.getPassword());}
    void sql(String sql)throws Exception{try(Connection c=open();Statement s=c.createStatement()){s.execute(sql);}}
    @BeforeEach void setup()throws Exception {
        Assumptions.assumeTrue("true".equals(System.getenv("SCENARA_CDC_TEST_REGISTERED_ORACLE")),"Opt-in registered localhost Oracle test");
        try(Connection c=DriverManager.getConnection(System.getenv("SCENARA_DISCOVERY_TEST_PG_URL"),System.getenv("SCENARA_DISCOVERY_TEST_PG_USER"),System.getenv("SCENARA_DISCOVERY_TEST_PG_PASSWORD"));Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT jdbc_url,username,password FROM data_sources WHERE kind='ORACLE' AND upper(coalesce(environment,''))<>'PROD' ORDER BY id")){
            while(r.next()){String url=r.getString(1);if(!url.matches("(?i)jdbc:oracle:thin:@(//)?(localhost|127\\.0\\.0\\.1):1521[/:].*"))continue;ds=new DataSourceEntity();ds.setJdbcUrl(url);ds.setUsername(r.getString(2));ds.setPassword(r.getString(3));ds.setKind("ORACLE");break;}
        }
        assertNotNull(ds,"A local Oracle fixture connection is required");
        String suffix=Long.toUnsignedString(System.nanoTime(),36).toUpperCase(Locale.ROOT);parent="CS_P_"+suffix;child="CS_C_"+suffix;tp="CT_P_"+suffix;tc="CT_C_"+suffix;job=UUID.randomUUID().toString();
        try(Connection c=open();Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT USER FROM DUAL")){r.next();schema=r.getString(1);System.out.println("Oracle fixture version: "+c.getMetaData().getDatabaseMajorVersion());}
        sql("CREATE TABLE "+parent+" (ID NUMBER(12) PRIMARY KEY, NAME VARCHAR2(100), NOTE VARCHAR2(80), UPDATED_AT TIMESTAMP)");
        sql("CREATE TABLE "+child+" (ID NUMBER(12) PRIMARY KEY, PARENT_ID NUMBER(12) REFERENCES "+parent+"(ID), BALANCE NUMBER(12,2))");
        sql("CREATE TABLE "+tp+" (ID NUMBER(12) PRIMARY KEY, NAME VARCHAR2(100), NOTE VARCHAR2(8), UPDATED_AT TIMESTAMP)");
        sql("CREATE TABLE "+tc+" (ID NUMBER(12) PRIMARY KEY, PARENT_ID NUMBER(12) REFERENCES "+tp+"(ID), BALANCE NUMBER(12,2))");
        sql("INSERT INTO "+parent+" VALUES(1,'Fictional Person','good',TIMESTAMP '2026-01-02 03:04:05.123456')");sql("INSERT INTO "+child+" VALUES(10,1,123.45)");
        // Oracle 11g DDL timestamp granularity can reject READ ONLY immediately after CREATE TABLE.
        Thread.sleep(1200);
        try(Connection s=open();Connection t=open()) {plan=new Plan(1,"epoch",schema,schema,List.of(new TablePlan(child,tc,metadata(s,schema,child),metadata(t,schema,tc),List.of()),new TablePlan(parent,tp,metadata(s,schema,parent),metadata(t,schema,tp),List.of(new Rule("NAME","FULL_NAME",null,null,null)))),30,500,1000,runner.fingerprint());}
    }
    @AfterEach void cleanup()throws Exception {
        if(schema==null)return;
        try(Connection c=open();Statement s=c.createStatement()){
            for(String name:List.of(tc,tp,child,parent))try{s.execute("DROP TABLE "+q(name)+" PURGE");}catch(SQLException e){if(e.getErrorCode()!=942)throw e;}
            for(String name:List.of("SCENARA_CDC_TABLE_OWNER","SCENARA_CDC_CHECKPOINT"))try(PreparedStatement p=c.prepareStatement("DELETE FROM "+q(name)+" WHERE JOB_ID=?")){p.setString(1,job);p.executeUpdate();}catch(SQLException e){if(e.getErrorCode()!=942)throw e;}
        }
    }
    Result run(List<Event> events)throws Exception {try(Connection s=open();Connection t=open()){return runner.run(s,t,job,plan,0,cursor->events.stream().filter(e->e.id()>cursor).toList(),()->true);}}
    String value(String query)throws Exception{try(Connection c=open();Statement s=c.createStatement();ResultSet r=s.executeQuery(query)){r.next();return r.getString(1);}}
    Event event(long id,String table,String op,String key){return new Event(id,schema,table,op,Map.of("ID",key));}
    @Test void oracleBaselineUpdatesDeletesRollbackAndDurableCursor()throws Exception {
        assertEquals(2,run(List.of()).upserts());String masked=value("SELECT NAME FROM "+tp);assertNotEquals("Fictional Person",masked);
        assertEquals("123.45",value("SELECT BALANCE FROM "+tc));assertEquals("123456",value("SELECT TO_CHAR(UPDATED_AT,'FF6') FROM "+tp));
        sql("UPDATE "+parent+" SET NAME='Changed Fiction',NOTE='too long for target' WHERE ID=1");
        assertThrows(SQLException.class,()->run(List.of(event(1,parent,"U","1"))));
        assertEquals(masked,value("SELECT NAME FROM "+tp));assertEquals("0",value("SELECT CHECKPOINT FROM SCENARA_CDC_CHECKPOINT WHERE JOB_ID='"+job+"'"));
        sql("UPDATE "+parent+" SET NOTE='fixed' WHERE ID=1");assertEquals(1,run(List.of(event(1,parent,"U","1"))).checkpoint());
        assertEquals(0,run(List.of(event(1,parent,"U","1"))).upserts());
        sql("INSERT INTO "+parent+" VALUES(2,'Other Fiction','good',NULL)");sql("INSERT INTO "+child+" VALUES(20,2,99.20)");
        assertEquals(2,run(List.of(event(2,child,"I","20"))).upserts());
        sql("DELETE FROM "+child+" WHERE ID=10");sql("DELETE FROM "+parent+" WHERE ID=1");
        assertEquals(2,run(List.of(event(3,parent,"D","1"),event(4,child,"D","10"))).deletes());
    }
    @Test void oraclePauseRollsBackAndGuardInspectsTables()throws Exception {
        try(Connection s=open();Connection t=open()) {CdcMaskedSyncService.requireOrdinaryTable(s,schema,parent);CdcMaskedSyncService.requireOracleTargetOwner(t,schema);
            assertEquals(CdcMaskedSyncService.identity(s),CdcMaskedSyncService.identity(t));
            assertThrows(ApiException.class,()->CdcMaskedSyncService.rejectInPlace(s,t,schema,schema));
            assertThrows(ApiException.class,()->runner.run(s,t,job,plan,0,cursor->List.of(),()->false));}
        assertEquals("0",value("SELECT COUNT(*) FROM "+tp));
        assertEquals("0",value("SELECT COUNT(*) FROM SCENARA_CDC_CHECKPOINT WHERE JOB_ID='"+job+"'"));
    }
    @Test void realLogMinerCommittedTransactionWhenConfigured()throws Exception {
        try(Connection c=open()) {try{OracleCdcProvider.requireContinuousReady(c);}catch(ApiException notReady){Assumptions.abort("Local Oracle is not configured for ARCHIVELOG/LogMiner continuous capture");}}
        var provider=new OracleCdcProvider();var slot=provider.createSlot(ds,"fixture");var capture=new CdcCaptureEntity();capture.setPlugin(provider.pluginName());capture.setRestartLsn(slot.restartLsn());capture.setConfirmedLsn(slot.confirmedLsn());capture.setSchemaName(schema);capture.setTablesJson("[\""+schema+"."+parent+"\",\""+schema+"."+child+"\"]");
        run(List.of());
        // An uncommitted change must survive one empty poll and be delivered after its later commit.
        try(Connection writer=open();Statement s=writer.createStatement()) {writer.setAutoCommit(false);s.executeUpdate("UPDATE "+parent+" SET NAME='Late Commit Fiction' WHERE ID=1");
            try(var before=provider.poll(ds,capture,500,120000)){assertTrue(before.changes().isEmpty());capture.setConfirmedLsn(before.confirmedLsn());}
            writer.commit();
        }
        try(var after=provider.poll(ds,capture,500,120000)){assertEquals(1,after.changes().size());var e=after.changes().get(0);assertNotNull(e.xid);assertNotNull(e.eventKey);assertEquals("1",e.pk.get("ID"));assertEquals(1,run(List.of(new Event(1,e.schema,e.table,e.op,e.pk))).upserts());}
    }
}
