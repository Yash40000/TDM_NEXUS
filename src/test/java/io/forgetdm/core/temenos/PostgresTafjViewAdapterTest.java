package io.forgetdm.core.temenos;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PostgresTafjViewAdapterTest {
    @Test void recognizesQuotedPostgresXpathAndKey(){
        var p=PostgresTafjViewAdapter.analyze("public","ftdm_demo_bank_customer","xmlrecord","recid","SELECT a.recid AS \"RECID\", (xpath('/row/c1[1]/text()'::text, a.xmlrecord))[1]::text AS \"NAME\" FROM public.ftdm_demo_bank_customer a;");
        assertEquals("RECORD_KEY",p.fields().get(0).kind());assertEquals("CANDIDATE",p.fields().get(1).kind());assertEquals("/row/c1[1]",p.fields().get(1).selector());
    }
    @Test void demoDdlProjectionsRecognized(){
        var d=TemenosDemoDatabase.definition(1L,"public","FTDM_DEMO_TEST",false);var ddl=TemenosDemoDatabase.ddl(d,false);
        for(int i=0;i<d.tables().size();i++){var t=d.tables().get(i);String sql=ddl.get(i*2+1);sql=sql.substring(sql.indexOf(" AS SELECT ")+4);var p=PostgresTafjViewAdapter.analyze(t.schema(),t.physical(),t.payload(),t.key(),sql);assertEquals(4,p.fields().size(),sql);assertEquals(3,p.fields().stream().filter(f->f.kind().equals("CANDIDATE")).count());}
    }
    @Test void rejectsUnknownTransformAndWrongSource(){
        var p=PostgresTafjViewAdapter.analyze("public","customers","xmlrecord","recid","SELECT upper(a.xmlrecord::text) AS name FROM public.customers a");
        assertEquals("UNRESOLVED",p.fields().get(0).kind());
        var wrong=PostgresTafjViewAdapter.analyze("public","customers","xmlrecord","recid","SELECT a.recid FROM public.accounts a");assertEquals("UNRESOLVED",wrong.status());
    }
}
