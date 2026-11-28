package io.forgetdm.cdc;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class OracleCommittedCaptureTest {
    Connection c;CallableStatement start;PreparedStatement contents;OracleCdcProvider provider;CdcCaptureEntity capture;
    static ResultSet rows(List<Map<String,Object>> data)throws Exception {
        ResultSet r=mock(ResultSet.class);int[] i={-1};when(r.next()).thenAnswer(x->++i[0]<data.size());
        when(r.getString(anyString())).thenAnswer(x->{Object v=data.get(i[0]).get(x.getArgument(0));return v==null?null:v.toString();});
        when(r.getString(anyInt())).thenAnswer(x->{Object v=data.get(i[0]).get(String.valueOf((int)x.getArgument(0)));return v==null?null:v.toString();});
        when(r.getBigDecimal(anyString())).thenAnswer(x->{Object v=data.get(i[0]).get(x.getArgument(0));return v==null?null:new BigDecimal(v.toString());});
        when(r.getBigDecimal(anyInt())).thenAnswer(x->new BigDecimal(data.get(i[0]).get(String.valueOf((int)x.getArgument(0))).toString()));
        when(r.getInt(anyString())).thenAnswer(x->((Number)data.get(i[0]).getOrDefault(x.getArgument(0),0)).intValue());
        when(r.getLong(anyString())).thenAnswer(x->((Number)data.get(i[0]).getOrDefault(x.getArgument(0),0L)).longValue());return r;
    }
    @BeforeEach void setup()throws Exception {
        c=mock(Connection.class);DatabaseMetaData md=mock(DatabaseMetaData.class);when(c.getMetaData()).thenReturn(md);when(md.getDatabaseMajorVersion()).thenReturn(19);
        Statement s=mock(Statement.class);when(c.createStatement()).thenReturn(s);
        when(s.executeQuery(anyString())).thenAnswer(x->{String sql=x.getArgument(0);
            if(sql.contains("LOG_MODE"))return rows(List.of(Map.of("1","ARCHIVELOG","2","YES","3","YES")));
            if(sql.contains("V$PARAMETER"))return rows(List.of(Map.of("1","FALSE")));
            if(sql.contains("SELECT CDB"))return rows(List.of(Map.of("1","NO")));
            if(sql.contains("CURRENT_SCN"))return rows(List.of(Map.of("1","200")));
            if(sql.contains("V$ARCHIVED_LOG"))return rows(List.of(Map.of("1","redo.log","2","90","3","300")));
            throw new AssertionError(sql);
        });
        start=mock(CallableStatement.class);when(c.prepareCall(anyString())).thenReturn(start);
        contents=mock(PreparedStatement.class);when(c.prepareStatement(anyString())).thenAnswer(x->{String sql=x.getArgument(0);if(sql.contains("V$LOGMNR_CONTENTS")){assertTrue(sql.contains("COMMIT_SCN>?"));return contents;}
            PreparedStatement keys=mock(PreparedStatement.class);when(keys.executeQuery()).thenAnswer(invocation->rows(List.of(Map.of("1","ID"))));return keys;});
        provider=new OracleCdcProvider(){@Override Connection open(DataSourceEntity ds){return c;}};
        capture=new CdcCaptureEntity();capture.setPlugin(provider.pluginName());capture.setRestartLsn("100");capture.setConfirmedLsn("120");capture.setSchemaName("S");capture.setTablesJson("[\"S.T\"]");
    }
    Map<String,Object> row(String redo,int csf){Map<String,Object> r=new HashMap<>();r.put("SCN",110);r.put("COMMITTED_SCN",150);r.put("XIDUSN",1L);r.put("XIDSLT",2L);r.put("XIDSQN",3L);r.put("RS_ID","R1");r.put("SSN",1L);r.put("CSF",csf);r.put("STATUS",0);r.put("SEG_OWNER","S");r.put("TABLE_NAME","T");r.put("OPERATION","UPDATE");r.put("SQL_REDO",redo);return r;}
    @Test void lateCommitUsesRetainedOriginAndStableIdentity()throws Exception {
        when(contents.executeQuery()).thenAnswer(invocation->rows(List.of(row("update \"S\".\"T\" set \"NAME\"='Fiction' where \"ID\"=1",0))));
        try(var result=provider.poll(new DataSourceEntity(),capture,1,120000)){assertEquals("200",result.confirmedLsn());var e=result.changes().get(0);assertEquals("150",e.lsn);assertEquals("1",e.pk.get("ID"));assertNotNull(e.xid);assertNotNull(e.eventKey);}
        verify(start,atLeastOnce()).setBigDecimal(1,new BigDecimal("100"));
    }
    @Test void continuedRedoIsAssembledBeforeParsing()throws Exception {
        when(contents.executeQuery()).thenAnswer(invocation->rows(List.of(row("update \"S\".\"T\" set \"NAME\"='Fic",1),row("tion' where \"ID\"=1",0))));
        try(var result=provider.poll(new DataSourceEntity(),capture,10,120000)){assertEquals(1,result.changes().size());assertEquals("Fiction",result.changes().get(0).values.get("NAME"));}
    }
    @Test void keyChangeAndIncompleteRedoCannotAdvanceCheckpoint()throws Exception {
        when(contents.executeQuery()).thenAnswer(invocation->rows(List.of(row("update \"S\".\"T\" set \"ID\"=2 where \"ID\"=1",0))));
        assertThrows(ApiException.class,()->provider.poll(new DataSourceEntity(),capture,10,120000));
        when(contents.executeQuery()).thenAnswer(invocation->rows(List.of(row("update \"S\".\"T\" set \"NAME\"='Fic",1))));
        assertThrows(ApiException.class,()->provider.poll(new DataSourceEntity(),capture,10,120000));
    }
}
