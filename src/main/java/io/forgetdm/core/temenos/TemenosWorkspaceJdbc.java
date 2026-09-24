package io.forgetdm.core.temenos;

import java.sql.*;
import java.io.Reader;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class TemenosWorkspaceJdbc {
    public record Inspection(String fingerprint,List<TemenosViewMappings.Field> candidates,List<String> issues,List<String> views) {}
    private TemenosWorkspaceJdbc() {}
    public static String engine(Connection c)throws SQLException {
        String product=c.getMetaData().getDatabaseProductName();
        if(product.equalsIgnoreCase("Oracle"))return "ORACLE";
        if(product.equalsIgnoreCase("PostgreSQL"))return "POSTGRES";
        throw new IllegalArgumentException("Connected XML workspace supports Oracle and PostgreSQL only");
    }
    public static String q(String id) {TemenosViewMappings.identifier(id);return "\""+id+"\"";}
    private static boolean oracleXml(String type) { return "XMLTYPE".equalsIgnoreCase(type) || "SYS.XMLTYPE".equalsIgnoreCase(type); }
    public static Inspection inspect(Connection c,TemenosWorkspace.Table table)throws Exception {
        String kind=engine(c);for(String id:Arrays.asList(table.schema(),table.physical(),table.key(),table.payload()))q(id);
        StringBuilder shape=new StringBuilder(kind+"|"+table.schema()+"|"+table.physical()+"|"+table.key()+"|"+table.payload());
        try(var s=c.prepareStatement("SELECT "+q(table.key())+","+q(table.payload())+" FROM "+q(table.schema())+"."+q(table.physical())+" WHERE 1=0")) {
            s.setQueryTimeout(10);try(var r=s.executeQuery()){var m=r.getMetaData();for(int i=1;i<=2;i++)shape.append('|').append(m.getColumnType(i)).append(':').append(m.getColumnTypeName(i)).append(':').append(m.getPrecision(i)).append(':').append(m.getScale(i));
                if(!Set.of(Types.VARCHAR,Types.CHAR,Types.NVARCHAR,Types.NCHAR).contains(m.getColumnType(1)))throw new IllegalArgumentException("XML workspace currently requires a textual record key; no numeric-key coercion is performed");
                if(!Set.of(Types.SQLXML,Types.CLOB,Types.NCLOB,Types.VARCHAR,Types.NVARCHAR,Types.LONGVARCHAR,Types.LONGNVARCHAR).contains(m.getColumnType(2)) && !oracleXml(m.getColumnTypeName(2)))
                    throw new IllegalArgumentException("Payload must be XML, CLOB or text");
            }
        }
        List<TemenosViewMappings.Field> fields=new ArrayList<>();List<String> issues=new ArrayList<>();List<String> names=new ArrayList<>();
        if(kind.equals("ORACLE")) {
            var inventory=OracleTafjViewAdapter.inspect(c,table.schema(),table.physical(),table.payload(),table.key());issues.addAll(inventory.limitations());
            if(inventory.views().stream().anyMatch(v -> v.proposal().fingerprint()==null))throw new IllegalArgumentException("A dependent view could not be fully fingerprinted; resolve view metadata access before saving");
            for(var view:inventory.views()){names.add(view.name());shape.append('|').append(view.name()).append(':').append(view.proposal().fingerprint());if(table.view()==null||table.view().isBlank()||table.view().equals(view.name())){fields.addAll(view.proposal().fields());issues.addAll(view.proposal().issues());}}
            if(inventory.limitations().stream().anyMatch(i->i.contains("incomplete")))throw new IllegalArgumentException("View inventory incomplete; cannot fingerprint a reviewed workspace");
        } else {
            for(var view:PostgresTafjViewAdapter.inspect(c,table.schema(),table.physical(),table.payload(),table.key())){names.add(view.name());shape.append('|').append(view.name()).append(':').append(view.definition());if(table.view()==null||table.view().isBlank()||table.view().equals(view.name())){fields.addAll(view.proposal().fields());issues.addAll(view.proposal().issues());}}
        }
        if(table.view()!=null&&!table.view().isBlank()&&!names.contains(table.view()))throw new IllegalArgumentException("Selected view is not a visible direct dependency");
        if(names.isEmpty())issues.add("No visible supported views. Explicit manually reviewed dictionary mappings are required.");
        return new Inspection(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(shape.toString().getBytes(StandardCharsets.UTF_8))),List.copyOf(fields),List.copyOf(issues),List.copyOf(names));
    }
    public static Map<String,List<TemenosWorkspace.Row>> read(Connection c,TemenosWorkspace.Definition d)throws Exception {
        if(c.getAutoCommit()) throw new IllegalArgumentException("Subset extraction requires an explicit consistent source transaction");
        String kind=engine(c);
        return TemenosSubsetReader.read(d, (t, consume) -> {
            String payload=q(t.payload());
            try(var s=c.prepareStatement("SELECT "+q(t.payload())+" FROM "+q(t.schema())+"."+q(t.physical())+" WHERE 1=0")){s.setQueryTimeout(10);try(var r=s.executeQuery()){if(kind.equals("ORACLE")&&oracleXml(r.getMetaData().getColumnTypeName(1)))payload="XMLSERIALIZE(DOCUMENT "+payload+" AS CLOB)";}}
            try(var s=c.prepareStatement("SELECT "+q(t.key())+","+payload+" FROM "+q(t.schema())+"."+q(t.physical())+" ORDER BY "+q(t.key()))) {
                s.setQueryTimeout(20);s.setFetchSize(50);
                try(var r=s.executeQuery()) {while(r.next()) {
                    String id=r.getString(1);String xml;
                    try(Reader reader=r.getCharacterStream(2)) {if(reader==null)throw new IllegalArgumentException("Null XML payload");StringBuilder text=new StringBuilder();char[] buffer=new char[2048];int n;
                        while((n=reader.read(buffer))!=-1){text.append(buffer,0,n);if(text.length()>1_000_000)throw new IllegalArgumentException("XML document exceeds extraction capacity");}xml=text.toString();}
                    consume.accept(new TemenosWorkspace.Row(id,xml));
                }}
            }
        });
    }
}
