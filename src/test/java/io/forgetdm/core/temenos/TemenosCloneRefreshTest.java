package io.forgetdm.core.temenos;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.forgetdm.core.temenos.TemenosTargetLoaderTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemenosCloneRefreshTest {
    final List<TemenosWorkspace.Output> next=RECORDS.stream().map(r->new TemenosWorkspace.Output(r.table(),r.recid(),r.maskedXml().replace("Fictional","Refreshed"))).toList();
    JdbcFixture loaded(boolean oracle)throws Exception {var f=new JdbcFixture(oracle);RECORDS.forEach(r->f.committed.put(r.recid(),r.maskedXml()));return f;}
    String fingerprint(JdbcFixture f)throws Exception{return TemenosTargetLoader.inspect(f.connection,TARGETS,RECORDS).fingerprint();}
    @Test void postgresRefreshThenRewindPreserveKeysAndUseOnlyXmlUpdates()throws Exception {
        var f=loaded(false);String fingerprint=fingerprint(f);
        assertEquals("COMMITTED",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint,false).status());
        assertEquals(next.get(0).maskedXml(),f.committed.get("000001"));
        assertTrue(f.statements.stream().anyMatch(s->s.startsWith("UPDATE ")&&s.contains("XMLPARSE(DOCUMENT ?)")));
        assertTrue(f.statements.stream().noneMatch(s->s.matches("(?i).*(DELETE |INSERT |TRUNCATE |DROP |CREATE |ALTER ).*")));
        f.freshConnection();assertEquals("COMMITTED",TemenosTargetLoader.refresh(f.connection,TARGETS,next,RECORDS,fingerprint,false).status());
        assertEquals(RECORDS.get(0).maskedXml(),f.committed.get("000001"));assertEquals(2,f.commits);
    }
    @Test void oracleRefreshUsesXmltypeClobBindingAndVerifiesPayloads()throws Exception {
        var f=loaded(true);assertEquals("COMMITTED",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint(f),false).status());
        assertTrue(f.statements.stream().anyMatch(s->s.startsWith("UPDATE ")&&s.contains("XMLTYPE(?)")));
        assertEquals(next.get(1).maskedXml(),f.committed.get("000002"));
    }
    @Test void driftBlocksUpdatesAndPreservesOtherWritersChanges()throws Exception {
        var f=loaded(false);f.committed.put("000001","<row><c1>Changed externally</c1></row>");
        assertEquals("ROLLED_BACK",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint(f),false).status());
        assertEquals(0,f.inserts);assertEquals(0,f.commits);assertTrue(f.committed.get("000001").contains("externally"));
    }
    @Test void keySetChangesAreRejectedBeforeAnyUpdate()throws Exception {
        var f=loaded(false);String fingerprint=fingerprint(f);
        assertThrows(IllegalArgumentException.class,()->TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next.subList(0,1),fingerprint,false));
        assertEquals(0,f.inserts);assertEquals(0,f.rollbacks);
    }
    @Test void secondUpdateFailureRollsBackTheWholeRefresh()throws Exception {
        var f=loaded(false);f.failInsertNumber=2;
        assertEquals("ROLLED_BACK",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint(f),false).status());
        assertEquals(RECORDS.get(0).maskedXml(),f.committed.get("000001"));assertEquals(0,f.commits);
    }
    @Test void lostCommitAcknowledgementIsResolvedFromExactAfterSnapshotWithoutWrites()throws Exception {
        var f=loaded(false);String fingerprint=fingerprint(f);var original=f.connection;f.failCommitAfter=true;
        assertEquals("COMMIT_UNCERTAIN",TemenosTargetLoader.refresh(original,TARGETS,RECORDS,next,fingerprint,false).status());
        verify(original,never()).setAutoCommit(true);f.failCommitAfter=false;f.freshConnection();int writes=f.inserts;
        assertEquals("RECONCILED",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint,true).status());assertEquals(writes,f.inserts);
    }
    @Test void recoveryDistinguishesBeforeStateAndMixedStateWithoutRepair()throws Exception {
        var f=loaded(false);String fingerprint=fingerprint(f);
        assertEquals("SAFE_TO_RETRY",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint,true).status());
        f.freshConnection();f.committed.put("000001",next.get(0).maskedXml());
        assertEquals("BLOCKED",TemenosTargetLoader.refresh(f.connection,TARGETS,RECORDS,next,fingerprint,true).status());assertEquals(0,f.inserts);
    }
}
