package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.MaskingEngine;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TemenosWorkspaceTest {
    private final MaskingEngine engine=new MaskingEngine("test-only-temenos-workspace-secret");
    private TemenosWorkspace.Definition demo(){return TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_TEST",true);}
    private TemenosWorkspace.Definition relations(List<TemenosWorkspace.Relation> relations){var d=demo();return new TemenosWorkspace.Definition(d.name(),d.dataSourceId(),d.tables(),relations,d.root(),d.filterField(),d.operator(),d.value(),d.rootLimit());}
    @Test void followsTwoHopsAndQ2WithoutLosingLeadingZeroKeys(){
        var result=TemenosWorkspace.execute(demo(),TemenosDemoDatabase.records(),engine);
        assertEquals(Map.of("CUSTOMER",1,"ACCOUNT",2,"TRANSACTION",2),result.counts());
        assertEquals(List.of("CUSTOMER","ACCOUNT","TRANSACTION"),result.loadOrder());assertFalse(result.sourceModified());
        assertTrue(result.records().stream().anyMatch(r->r.recid().equals("000101")));
        assertTrue(result.records().stream().filter(r->r.table().equals("ACCOUNT")).allMatch(r->r.maskedXml().contains("<c1>000101</c1>")));
        assertFalse(result.records().get(0).maskedXml().contains("Jordan Mercer"));
        assertTrue(result.steps().stream().anyMatch(s->s.startsWith("Q2")));
        var customer=LogicalXmlMasker.parse(result.records().get(0).maskedXml()).getElementsByTagName("c1").item(0).getTextContent();
        var account=result.records().stream().filter(r->r.table().equals("ACCOUNT")).findFirst().orElseThrow();
        assertEquals(customer,LogicalXmlMasker.parse(account.maskedXml()).getElementsByTagName("c3").item(0).getTextContent());
    }
    @Test void q1OnlyIncludesParentsNotSiblings(){
        var d=relations(demo().relationships().stream().map(r->new TemenosWorkspace.Relation(r.parent(),r.parentField(),r.child(),r.childField(),true,false,true)).toList());
        assertEquals(Map.of("CUSTOMER",1,"ACCOUNT",1,"TRANSACTION",1),TemenosWorkspace.execute(d,TemenosDemoDatabase.records(),engine).counts());
    }
    @Test void disabledQ1CannotExportOrphans(){
        var d=relations(demo().relationships().stream().map(r->new TemenosWorkspace.Relation(r.parent(),r.parentField(),r.child(),r.childField(),false,false,true)).toList());
        assertTrue(assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(d,TemenosDemoDatabase.records(),engine)).getMessage().contains("orphan"));
    }
    @Test void missingParentFailsRatherThanDroppingChild(){
        var rows=new LinkedHashMap<>(TemenosDemoDatabase.records());rows.put("CUSTOMER",List.of());
        assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(demo(),rows,engine));
    }
    @Test void duplicateKeysAndExcessInventoryFail(){
        var rows=new LinkedHashMap<>(TemenosDemoDatabase.records());rows.put("CUSTOMER",Collections.nCopies(2,rows.get("CUSTOMER").get(0)));
        assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(demo(),rows,engine));
        rows.put("CUSTOMER",Collections.nCopies(1001,rows.get("CUSTOMER").get(0)));
        assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(demo(),rows,engine));
    }
    @Test void multivalueRelationshipsAreNotGuessed(){
        var rows=new LinkedHashMap<>(TemenosDemoDatabase.records());rows.put("ACCOUNT",List.of(new TemenosWorkspace.Row("000201","<row><c1>000101</c1><c1>000102</c1><c2>1</c2><c3>Jordan Mercer</c3></row>")));
        assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(demo(),rows,engine));
    }
    @Test void cyclicGraphRequiresAnExplicitDeferredLoadPolicy(){
        var edges=new ArrayList<>(demo().relationships());edges.add(new TemenosWorkspace.Relation("TRANSACTION","RECID","CUSTOMER","STATUS",true,false,true));
        var plan=TemenosWorkspace.loadPlan(relations(edges));
        assertTrue(plan.requiresDeferredConstraints());
        assertEquals(List.of(List.of("CUSTOMER","ACCOUNT","TRANSACTION")),plan.cyclicGroups());
    }
    @Test void missingDictionaryCoverageCannotLeakAnUnmappedXmlElement(){
        var rows=new LinkedHashMap<>(TemenosDemoDatabase.records());
        var customer=rows.get("CUSTOMER").get(0);rows.put("CUSTOMER",List.of(new TemenosWorkspace.Row(customer.recid(),customer.xml().replace("</row>","<c99>Unknown sensitive field</c99></row>"))));
        assertTrue(assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(demo(),rows,engine)).getMessage().contains("Unmapped XML element"));
    }
    @Test void preservedOverlappingFieldCannotBeMasked(){
        var d=demo();var tables=new ArrayList<>(d.tables());var t=tables.get(0);var fields=new ArrayList<>(t.fields());fields.add(new TemenosWorkspace.Field("UNCHANGED_NAME","/row/c1[1]","PRESERVE","",null,null));
        tables.set(0,new TemenosWorkspace.Table(t.name(),t.schema(),t.physical(),t.key(),t.payload(),t.view(),null,fields));
        var changed=new TemenosWorkspace.Definition(d.name(),1L,tables,d.relationships(),d.root(),d.filterField(),d.operator(),d.value(),1);
        assertTrue(assertThrows(IllegalArgumentException.class,()->TemenosWorkspace.execute(changed,TemenosDemoDatabase.records(),engine)).getMessage().contains("preserved field"));
    }
    @Test void demoInstallerSqlUsesEngineTypesAndNewObjectsOnly(){
        for(boolean oracle:List.of(true,false)){
            var sql=TemenosDemoDatabase.ddl(TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_TEST",oracle),oracle);
            assertEquals(6,sql.size());assertTrue(sql.stream().noneMatch(s->s.contains("DROP")||s.contains("REPLACE")));
            assertTrue(sql.get(0).contains(oracle?"XMLTYPE":" XML "));
        }
        assertThrows(IllegalArgumentException.class,()->TemenosDemoDatabase.validatePrefix("EXISTING_BANK"));
    }
}
