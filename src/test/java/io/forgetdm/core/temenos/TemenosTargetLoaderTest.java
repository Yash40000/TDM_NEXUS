package io.forgetdm.core.temenos;

import org.junit.jupiter.api.Test;
import java.io.Reader;
import java.io.StringReader;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TemenosTargetLoaderTest {
    static final TemenosTargetLoader.TargetTable TARGET = new TemenosTargetLoader.TargetTable("CUSTOMER","clone","F_CUSTOMER","RECID","XMLRECORD");
    static final List<TemenosTargetLoader.TargetTable> TARGETS=List.of(TARGET);
    static final List<TemenosWorkspace.Output> RECORDS=List.of(
        new TemenosWorkspace.Output("CUSTOMER","000001","<row id=\"000001\"><c1>Fictional One</c1></row>"),
        new TemenosWorkspace.Output("CUSTOMER","000002","<row id=\"000002\"><c1>Fictional Two</c1></row>"));

    /** In-memory JDBC double only; no network, datasource, database writes, or credentials. */
    static class JdbcFixture {
        Connection connection;
        final boolean oracle;
        boolean autoCommit=true,closed=false,baseTable=true,unique=true,trigger=false,mandatoryExtra=false,rowPolicy=false;
        boolean failCommitBefore=false,failCommitAfter=false,failRollback=false,corruptReadBack=false,failLock=false;
        int keyLength=100,failInsertNumber=-1,inserts=0,commits=0,rollbacks=0;
        final Map<String,String> committed=new LinkedHashMap<>();
        Map<String,String> working;
        final List<String> statements=new ArrayList<>();
        JdbcFixture(boolean oracle) throws Exception {this.oracle=oracle;freshConnection();}
        Connection freshConnection() throws Exception {
            autoCommit=true;closed=false;working=null;
            connection=mock(Connection.class);DatabaseMetaData meta=mock(DatabaseMetaData.class);
            when(connection.getMetaData()).thenReturn(meta);when(meta.getDatabaseProductName()).thenReturn(oracle?"Oracle":"PostgreSQL");
            when(meta.getURL()).thenReturn(oracle?"jdbc:oracle:thin:@localhost:1521/demo":"jdbc:postgresql://localhost/demo");
            when(connection.getAutoCommit()).thenAnswer(i->autoCommit);when(connection.isClosed()).thenAnswer(i->closed);
            when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_READ_COMMITTED);
            doAnswer(i->{boolean next=i.getArgument(0);if(autoCommit&&!next)working=new LinkedHashMap<>(committed);autoCommit=next;return null;}).when(connection).setAutoCommit(anyBoolean());
            doAnswer(i->{commits++;if(failCommitBefore)throw new SQLException("Lost commit before application");committed.clear();committed.putAll(working);working=null;if(failCommitAfter)throw new SQLException("Lost commit acknowledgement");return null;}).when(connection).commit();
            doAnswer(i->{rollbacks++;if(failRollback)throw new SQLException("Connection lost during rollback");working=null;return null;}).when(connection).rollback();
            doAnswer(i->{closed=true;return null;}).when(connection).close();
            when(connection.prepareStatement(anyString())).thenAnswer(i->statement(i.getArgument(0)));
            return connection;
        }
        Map<String,String> current(){return working==null?committed:working;}
        PreparedStatement statement(String sql) throws Exception {
            statements.add(sql);PreparedStatement s=mock(PreparedStatement.class);Map<Integer,String> values=new HashMap<>();
            doAnswer(i->{values.put(i.getArgument(0),i.getArgument(1));return null;}).when(s).setString(anyInt(),anyString());
            doAnswer(i->{values.put(i.getArgument(0),read(i.getArgument(1)));return null;}).when(s).setClob(anyInt(),any(Reader.class));
            doAnswer(i->{values.put(i.getArgument(0),read(i.getArgument(1)));return null;}).when(s).setNClob(anyInt(),any(Reader.class));
            when(s.execute()).thenAnswer(i->{if(failLock)throw new SQLException("Could not lock target");return false;});
            when(s.executeUpdate()).thenAnswer(i->{if(++inserts==failInsertNumber)throw new SQLException("Fixture target constraint");
                if(sql.startsWith("UPDATE ")) {String key=values.get(2);if(!current().containsKey(key))return 0;current().put(key,values.get(1));return 1;}
                String key=values.get(1);if(current().containsKey(key))throw new SQLException("Duplicate target key");current().put(key,values.get(2));return 1;});
            when(s.executeQuery()).thenAnswer(i->{
                if(sql.contains("FROM ALL_TABLES")||sql.contains("FROM pg_catalog.pg_class t JOIN"))return rs(Collections.singletonList(new Object[]{baseTable?1L:0L}));
                if(sql.contains("FROM ALL_TRIGGERS")||sql.contains("FROM pg_catalog.pg_trigger"))return rs(Collections.singletonList(new Object[]{trigger?1L:0L}));
                if(sql.contains("FROM ALL_POLICIES"))return rs(Collections.singletonList(new Object[]{rowPolicy?1L:0L}));
                if(sql.contains("FROM ALL_CONSTRAINTS")||sql.contains("FROM pg_catalog.pg_index"))return rs(Collections.singletonList(new Object[]{unique?1L:0L}));
                if(sql.contains("FROM ALL_TAB_COLS")||sql.contains("FROM pg_catalog.pg_attribute")){
                    List<Object[]> columns=new ArrayList<>();
                    columns.add(new Object[]{"RECID",oracle?"VARCHAR2":"varchar",keyLength,keyLength,"C","N",null,"NO","NO","NO","YES"});
                    columns.add(new Object[]{"XMLRECORD",oracle?"XMLTYPE":"xml",0,0,"C","N",null,"NO","NO","NO","YES"});
                    if(mandatoryExtra)columns.add(new Object[]{"REQUIRED_UNMAPPED",oracle?"VARCHAR2":"varchar",20,20,"C","N",null,"NO","NO","NO","YES"});
                    return rs(columns);
                }
                if(sql.startsWith("SELECT COUNT(*) FROM \""))return rs(Collections.singletonList(new Object[]{(long)current().size()}));
                if(sql.startsWith("SELECT \"RECID\",")){
                    List<Object[]> rows=new ArrayList<>();
                    current().forEach((key,xml)->rows.add(new Object[]{key,corruptReadBack?"<row><c1>WRONG</c1></row>":xml.replace("<row ","<?xml version=\"1.0\"?><row ")}));
                    return rs(rows);
                }
                throw new AssertionError("Unexpected SQL: "+sql);
            });
            return s;
        }
        static ResultSet rs(List<Object[]> rows) throws Exception {
            ResultSet r=mock(ResultSet.class);AtomicInteger index=new AtomicInteger(-1);
            when(r.next()).thenAnswer(i->index.incrementAndGet()<rows.size());
            when(r.getString(anyInt())).thenAnswer(i->{Object value=rows.get(index.get())[i.<Integer>getArgument(0)-1];return value==null?null:value.toString();});
            when(r.getInt(anyInt())).thenAnswer(i->((Number)rows.get(index.get())[i.<Integer>getArgument(0)-1]).intValue());
            when(r.getLong(anyInt())).thenAnswer(i->((Number)rows.get(index.get())[i.<Integer>getArgument(0)-1]).longValue());
            when(r.getCharacterStream(anyInt())).thenAnswer(i->{Object value=rows.get(index.get())[i.<Integer>getArgument(0)-1];return value==null?null:new StringReader(value.toString());});
            return r;
        }
        static String read(Reader reader) throws Exception {StringBuilder value=new StringBuilder();char[] buffer=new char[2048];int n;while((n=reader.read(buffer))!=-1)value.append(buffer,0,n);return value.toString();}
    }

    @Test void preflightIsMetadataOnlyAndFingerprintDetectsCapacityChanges() throws Exception {
        JdbcFixture f=new JdbcFixture(false);
        var before=TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS);
        assertTrue(before.ready());assertEquals("POSTGRES",before.engine());assertEquals(2,before.counts().get("CUSTOMER"));assertEquals(64,before.fingerprint().length());
        assertTrue(f.statements.stream().allMatch(sql->sql.startsWith("SELECT ")&&!sql.contains("FROM \"clone\"")));
        assertEquals(0,f.inserts);verify(f.connection,never()).commit();verify(f.connection,never()).setAutoCommit(anyBoolean());
        f.keyLength=101;assertNotEquals(before.fingerprint(),TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS).fingerprint());
    }
    @Test void rejectsTokenWiderThanTargetBeforeAnyWrite() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.keyLength=35;
        var records=List.of(new TemenosWorkspace.Output("CUSTOMER","12345678-1234-1234-1234-123456789012","<row><c1>Safe</c1></row>"));
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.inspect(f.connection,TARGETS,records));assertEquals(0,f.inserts);
    }
    @Test void rejectsMandatoryUnmappedColumnsAndHiddenWriteTriggers() throws Exception {
        JdbcFixture f=new JdbcFixture(true);f.mandatoryExtra=true;
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS));
        f.mandatoryExtra=false;f.trigger=true;
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS));assertEquals(0,f.inserts);
    }
    @Test void requiresRealBaseTableAndValidSingleColumnUniqueKey() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.baseTable=false;
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS));
        f.baseTable=true;f.unique=false;assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS));
    }
    @Test void oracleRowPoliciesCannotHideNonEmptyTargets() throws Exception {
        JdbcFixture f=new JdbcFixture(true);f.rowPolicy=true;
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS));
        assertEquals(0,f.inserts);assertEquals(0,f.commits);
    }
    @Test void postgresInsertReadsBackCanonicalXmlBeforeSingleCommit() throws Exception {
        JdbcFixture f=new JdbcFixture(false);var fingerprint=TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS).fingerprint();
        var result=TemenosTargetLoader.load(f.connection,TARGETS,RECORDS,fingerprint);
        assertEquals("COMMITTED",result.status());assertEquals(2,f.committed.size());assertEquals(1,f.commits);assertEquals(0,f.rollbacks);assertTrue(f.autoCommit);
        assertTrue(f.statements.stream().anyMatch(s->s.contains("XMLPARSE(DOCUMENT ?)")));
        assertTrue(f.statements.stream().noneMatch(s->s.matches("(?i).*(TRUNCATE|DELETE|UPDATE |CREATE |ALTER |DROP |GRANT ).*")));
    }
    @Test void oracleXmlTypeUsesClobBindAndSerializationForReadBack() throws Exception {
        JdbcFixture f=new JdbcFixture(true);var result=TemenosTargetLoader.load(f.connection,TARGETS,RECORDS);
        assertEquals("COMMITTED",result.status());assertEquals(2,f.committed.size());
        assertTrue(f.statements.stream().anyMatch(s->s.contains("VALUES (?,XMLTYPE(?))")));
        assertTrue(f.statements.stream().anyMatch(s->s.contains("XMLSERIALIZE(DOCUMENT")));
    }
    @Test void secondInsertFailureRollsBackAllInsertedRows() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.failInsertNumber=2;
        assertEquals("ROLLED_BACK",TemenosTargetLoader.load(f.connection,TARGETS,RECORDS).status());
        assertEquals(0,f.committed.size());assertEquals(0,f.commits);assertEquals(1,f.rollbacks);
    }
    @Test void readBackMismatchPreventsCommit() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.corruptReadBack=true;
        assertEquals("ROLLED_BACK",TemenosTargetLoader.load(f.connection,TARGETS,RECORDS).status());assertEquals(0,f.commits);assertTrue(f.committed.isEmpty());
    }
    @Test void nonEmptyCloneIsNeverOverwrittenOrAppendedTo() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.committed.put("existing","<row><c1>Existing</c1></row>");
        assertEquals("ROLLED_BACK",TemenosTargetLoader.load(f.connection,TARGETS,RECORDS).status());assertEquals(0,f.inserts);assertEquals(1,f.committed.size());
    }
    @Test void uncertainCommitClosesConnectionAndRequiresExactRecovery() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.failCommitAfter=true;Connection original=f.connection;
        assertEquals("COMMIT_UNCERTAIN",TemenosTargetLoader.load(original,TARGETS,RECORDS).status());assertTrue(f.closed);assertEquals(2,f.committed.size());
        verify(original,never()).setAutoCommit(true);verify(original,never()).rollback();
        f.failCommitAfter=false;f.freshConnection();int insertCount=f.inserts;
        assertEquals("RECONCILED",TemenosTargetLoader.recover(f.connection,TARGETS,RECORDS).status());assertEquals(insertCount,f.inserts);assertEquals(1,f.commits);
    }
    @Test void uncertainCommitWithEmptyTargetOnlyPermitsExplicitRetry() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.failCommitBefore=true;
        assertEquals("COMMIT_UNCERTAIN",TemenosTargetLoader.load(f.connection,TARGETS,RECORDS).status());
        f.failCommitBefore=false;f.freshConnection();assertEquals("SAFE_TO_RETRY",TemenosTargetLoader.recover(f.connection,TARGETS,RECORDS).status());assertTrue(f.committed.isEmpty());
    }
    @Test void partialConflictingAndExtraRecoveryNeverRetryAutomatically() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.committed.put(RECORDS.get(0).recid(),RECORDS.get(0).maskedXml());
        assertEquals("BLOCKED",TemenosTargetLoader.recover(f.connection,TARGETS,RECORDS).status());
        f.committed.put(RECORDS.get(1).recid(),"<row><c1>Conflicting</c1></row>");
        assertEquals("BLOCKED",TemenosTargetLoader.recover(f.connection,TARGETS,RECORDS).status());
        f.committed.put(RECORDS.get(1).recid(),RECORDS.get(1).maskedXml());f.committed.put("extra","<row/>");
        assertEquals("BLOCKED",TemenosTargetLoader.recover(f.connection,TARGETS,RECORDS).status());assertEquals(0,f.inserts);assertEquals(0,f.commits);
    }
    @Test void metadataDriftAndExistingTransactionsAreRejectedBeforeLoad() throws Exception {
        JdbcFixture f=new JdbcFixture(false);String fingerprint=TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS).fingerprint();f.keyLength=101;
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.load(f.connection,TARGETS,RECORDS,fingerprint));assertEquals(0,f.inserts);
        f.autoCommit=false;assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.load(f.connection,TARGETS,RECORDS,fingerprint));
    }
    @Test void sourceOverlapGuardDoesNotPermitSourceTableAsClone() throws Exception {
        JdbcFixture source=new JdbcFixture(false),target=new JdbcFixture(false);
        var table=new TemenosWorkspace.Table("CUSTOMER","clone","F_CUSTOMER","RECID","XMLRECORD",null,"fingerprint",List.of());
        var definition=new TemenosWorkspace.Definition("Demo",1L,List.of(table),List.of(),"CUSTOMER",null,"ALL",null,1);
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.assertSeparateSource(source.connection,target.connection,definition,TARGETS));
        assertDoesNotThrow(()->TemenosTargetLoader.assertSeparateSource(source.connection,target.connection,definition,List.of(new TemenosTargetLoader.TargetTable("CUSTOMER","separate_clone","F_CUSTOMER","RECID","XMLRECORD"))));
    }
    @Test void rollbackFailureRemainsUncertainAndDoesNotReenableAutoCommit() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.failInsertNumber=2;f.failRollback=true;
        assertEquals("COMMIT_UNCERTAIN",TemenosTargetLoader.load(f.connection,TARGETS,RECORDS).status());assertTrue(f.closed);verify(f.connection,never()).setAutoCommit(true);
    }
    @Test void lockFailureCannotInsertOrCommit() throws Exception {
        JdbcFixture f=new JdbcFixture(false);f.failLock=true;
        assertEquals("ROLLED_BACK",TemenosTargetLoader.load(f.connection,TARGETS,RECORDS).status());assertEquals(0,f.inserts);assertEquals(0,f.commits);
    }
    @Test void canonicalXmlIgnoresSerializationSpellingButNotDataChanges() throws Exception {
        String first="<row id='1'><c1 a='x' b='y'>safe &amp; sound</c1></row>";
        String second="<?xml version='1.0'?><row id=\"1\">\n<c1 b='y' a='x'><![CDATA[safe & sound]]></c1>\n</row>";
        assertEquals(TemenosTargetLoader.canonicalXml(first),TemenosTargetLoader.canonicalXml(second));
        assertNotEquals(TemenosTargetLoader.canonicalXml(first),TemenosTargetLoader.canonicalXml(second.replace("safe & sound"," safe & sound")));
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.canonicalXml("<!DOCTYPE row [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><row>&x;</row>"));
    }
}
