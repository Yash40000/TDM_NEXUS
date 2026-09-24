package io.forgetdm.core.temenos;

import java.sql.*;
import java.util.*;

/** Explicit opt-in installation into an existing schema. Never drops or replaces objects. */
public final class TemenosDemoDatabase {
    private TemenosDemoDatabase() {}
    public static TemenosWorkspace.Definition definition(Long source,String schema,String prefix,boolean oracle) {
        validatePrefix(prefix);List<TemenosWorkspace.Table> tables=new ArrayList<>();
        tables.add(table("CUSTOMER",schema,prefix,"CUSTOMER",List.of(f("NAME","/row/c1","FULL_NAME","party.name","FIRST LAST","PROPER"),f("EMAIL","/row/c2","EMAIL","party.email","NAME_SAFE","SAFE_DOMAIN"),f("STATUS","/row/c3","PRESERVE","",null,null)),oracle));
        tables.add(table("ACCOUNT",schema,prefix,"ACCOUNT",List.of(f("CUSTOMER_ID","/row/c1","PRESERVE","",null,null),f("BALANCE","/row/c2","PRESERVE","",null,null),f("HOLDER","/row/c3","FULL_NAME","party.name","FIRST LAST","PROPER")),oracle));
        tables.add(table("TRANSACTION",schema,prefix,"TXN",List.of(f("ACCOUNT_ID","/row/c1","PRESERVE","",null,null),f("STATUS","/row/c2","PRESERVE","",null,null),f("AMOUNT","/row/c3","PRESERVE","",null,null)),oracle));
        return new TemenosWorkspace.Definition("Connected Temenos-style demo",source,tables,List.of(new TemenosWorkspace.Relation("CUSTOMER","RECID","ACCOUNT","CUSTOMER_ID",true,true,true),new TemenosWorkspace.Relation("ACCOUNT","RECID","TRANSACTION","ACCOUNT_ID",true,true,true)),"TRANSACTION","STATUS","EQUALS","FAILED",1);
    }
    private static TemenosWorkspace.Table table(String name,String schema,String prefix,String suffix,List<TemenosWorkspace.Field> fields,boolean oracle) {
        String physical=prefix+"_"+suffix; if(!oracle)physical=physical.toLowerCase(Locale.ROOT);
        return new TemenosWorkspace.Table(name,schema,physical,oracle?"RECID":"recid",oracle?"XMLRECORD":"xmlrecord",physical+"_V",null,fields);
    }
    private static TemenosWorkspace.Field f(String name,String path,String fn,String domain,String p1,String p2){return new TemenosWorkspace.Field(name,path,fn,domain,p1,p2);}
    public static void validatePrefix(String prefix){if(prefix==null||!prefix.matches("FTDM_DEMO_[A-Z0-9]{1,8}"))throw new IllegalArgumentException("Use a new demo prefix FTDM_DEMO_ plus 1–8 uppercase letters/digits");}
    public static Map<String,List<TemenosWorkspace.Row>> records() {
        Map<String,List<TemenosWorkspace.Row>> rows=new LinkedHashMap<>();
        rows.put("CUSTOMER",List.of(new TemenosWorkspace.Row("000101","<row id='000101'><c1>Jordan Mercer</c1><c2>jordan@example.test</c2><c3>ACTIVE</c3></row>"),new TemenosWorkspace.Row("000102","<row id='000102'><c1>Taylor Rowan</c1><c2>taylor@example.test</c2><c3>ACTIVE</c3></row>")));
        rows.put("ACCOUNT",List.of(new TemenosWorkspace.Row("000201","<row id='000201'><c1>000101</c1><c2>125000.50</c2><c3>Jordan Mercer</c3></row>"),new TemenosWorkspace.Row("000202","<row id='000202'><c1>000101</c1><c2>500.00</c2><c3>Jordan Mercer</c3></row>"),new TemenosWorkspace.Row("000203","<row id='000203'><c1>000102</c1><c2>700.00</c2><c3>Taylor Rowan</c3></row>")));
        rows.put("TRANSACTION",List.of(new TemenosWorkspace.Row("000301","<row id='000301'><c1>000201</c1><c2>FAILED</c2><c3>10.00</c3></row>"),new TemenosWorkspace.Row("000302","<row id='000302'><c1>000202</c1><c2>SUCCESS</c2><c3>20.00</c3></row>"),new TemenosWorkspace.Row("000303","<row id='000303'><c1>000203</c1><c2>FAILED</c2><c3>30.00</c3></row>")));
        return rows;
    }
    public static List<String> ddl(TemenosWorkspace.Definition d,boolean oracle) {
        List<String> sql=new ArrayList<>();
        for(var t:d.tables()) {
            String object=q(t.schema())+"."+q(t.physical());
            sql.add("CREATE TABLE "+object+" ("+q(t.key())+" "+(oracle?"VARCHAR2(40)":"VARCHAR(40)")+" PRIMARY KEY, "+q(t.payload())+" "+(oracle?"XMLTYPE":"XML")+" NOT NULL)");
            List<String> columns=new ArrayList<>();columns.add("a."+q(t.key())+" AS \"RECID\"");
            for(var f:t.fields()) columns.add(oracle?"extractValue(a."+q(t.payload())+", '"+f.selector()+"[1]') AS "+q(f.name()):"(xpath('"+f.selector()+"[1]/text()', a."+q(t.payload())+"))[1]::text AS "+q(f.name()));
            sql.add("CREATE VIEW "+q(t.schema())+"."+q(t.view())+" AS SELECT "+String.join(", ",columns)+" FROM "+object+" a");
        }
        return List.copyOf(sql);
    }
    public static TemenosWorkspace.Definition install(Connection c,Long id,String schema,String prefix)throws Exception {
        String kind=TemenosWorkspaceJdbc.engine(c);boolean oracle=kind.equals("ORACLE");TemenosViewMappings.identifier(schema);
        if(oracle&&!schema.equalsIgnoreCase(c.getMetaData().getUserName()))throw new IllegalArgumentException("Install the Oracle demo using a connection authenticated as the selected schema owner");
        var definition=definition(id,schema,prefix,oracle);
        for(var t:definition.tables())for(String object:List.of(t.physical(),t.view())) {
            String sql=oracle?"SELECT COUNT(*) FROM ALL_OBJECTS WHERE OWNER=? AND OBJECT_NAME=?":"SELECT COUNT(*) FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=? AND c.relname=?";
            try(var s=c.prepareStatement(sql)){s.setString(1,schema);s.setString(2,object);s.setQueryTimeout(10);try(var r=s.executeQuery()){r.next();if(r.getInt(1)>0)throw new IllegalArgumentException("Demo object already exists; choose a different prefix. Nothing was overwritten.");}}
        }
        c.setAutoCommit(false);
        try {
            for(String sql:ddl(definition,oracle))try(var s=c.createStatement()){s.setQueryTimeout(20);s.execute(sql);}
            var data=records();for(var t:definition.tables())try(var s=c.prepareStatement("INSERT INTO "+q(t.schema())+"."+q(t.physical())+" ("+q(t.key())+","+q(t.payload())+") VALUES (?,"+(oracle?"XMLTYPE(?)":"CAST(? AS XML)")+")")) {
                for(var row:data.get(t.name())){s.setString(1,row.recid());s.setString(2,row.xml());s.addBatch();}s.executeBatch();
            }
            c.commit();return definition;
        }catch(Exception e){c.rollback();throw e;} // Oracle DDL commits independently: report partial install, never auto-drop.
    }
    private static String q(String id){return TemenosWorkspaceJdbc.q(id);}
}
