package io.forgetdm.cdc;

import io.forgetdm.common.ApiException;
import java.sql.*;
import java.util.*;
import static io.forgetdm.cdc.CdcMaskedSyncRunner.*;

/** Database-specific SQL. Oracle DDL is deliberately completed before any target data transaction. */
final class CdcMaskedSyncDialect {
    static boolean oracle(Connection c)throws SQLException{return c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("oracle");}
    static String ledger(Connection c,String schema)throws SQLException{return oracle(c)?table(schema,"SCENARA_CDC_CHECKPOINT"):"scenara_cdc.sync_checkpoint";}
    static String owners(Connection c,String schema)throws SQLException{return oracle(c)?table(schema,"SCENARA_CDC_TABLE_OWNER"):"scenara_cdc.sync_table_owner";}
    static void prepare(Connection c,String schema)throws SQLException {
        if(!oracle(c))return;
        // Never execute DDL after inserting a cursor, ownership claim or business row.
        c.setAutoCommit(true);
        create(c,"CREATE TABLE "+ledger(c,schema)+" (job_id VARCHAR2(36) PRIMARY KEY, checkpoint NUMBER(19) NOT NULL, initialized NUMBER(1) NOT NULL CHECK(initialized IN (0,1)))");
        create(c,"CREATE TABLE "+owners(c,schema)+" (schema_name VARCHAR2(128) NOT NULL, table_name VARCHAR2(128) NOT NULL, job_id VARCHAR2(36) NOT NULL, PRIMARY KEY(schema_name,table_name))");
    }
    private static void create(Connection c,String sql)throws SQLException{try(Statement s=c.createStatement()){s.execute(sql);}catch(SQLException e){if(e.getErrorCode()!=955)throw e;}}
    static void insertCursor(Connection c,String schema,String job)throws SQLException {
        String sql=oracle(c)?"INSERT INTO "+ledger(c,schema)+" VALUES (?,0,0)":"INSERT INTO "+ledger(c,schema)+" VALUES (?,0,false) ON CONFLICT DO NOTHING";
        try(PreparedStatement s=c.prepareStatement(sql)){s.setQueryTimeout(120);s.setString(1,job);s.executeUpdate();}catch(SQLException e){if(!oracle(c)||e.getErrorCode()!=1)throw e;}
    }
    static void claim(Connection c,String schema,String name,String job)throws SQLException {
        String sql="INSERT INTO "+owners(c,schema)+" VALUES (?,?,?)"+(oracle(c)?"":" ON CONFLICT DO NOTHING");
        try(PreparedStatement s=c.prepareStatement(sql)){s.setQueryTimeout(120);s.setString(1,schema);s.setString(2,name);s.setString(3,job);s.executeUpdate();}catch(SQLException e){if(!oracle(c)||e.getErrorCode()!=1)throw e;}
        try(PreparedStatement s=c.prepareStatement("SELECT job_id FROM "+owners(c,schema)+" WHERE schema_name=? AND table_name=?")){s.setString(1,schema);s.setString(2,name);try(ResultSet r=s.executeQuery()){if(!r.next()||!job.equals(r.getString(1)))throw ApiException.bad("Target table already belongs to another masked sync: "+name);}}
    }
    static void sourceSnapshot(Connection c)throws SQLException {
        if(oracle(c)){try(Statement s=c.createStatement()){s.execute("SET TRANSACTION READ ONLY");}}
    }
    static void bind(Connection c,PreparedStatement s,Map<String,String> values,Metadata metadata)throws SQLException {
        if(!oracle(c)){CdcMaskedSyncRunner.bind(s,values.values());return;}
        int i=1;for(var e:values.entrySet()) {
            Column column=metadata.columns().stream().filter(x->x.name().equals(e.getKey())).findFirst().orElseThrow();
            String value=e.getValue();if(value==null)s.setNull(i,column.type());
            else switch(column.type()) {
                case Types.NUMERIC,Types.DECIMAL,Types.INTEGER,Types.BIGINT,Types.SMALLINT -> s.setBigDecimal(i,new java.math.BigDecimal(value));
                case Types.DATE,Types.TIMESTAMP -> s.setTimestamp(i,Timestamp.valueOf(value.length()==10?value+" 00:00:00":value));
                default -> s.setString(i,value);
            }i++;
        }
    }
    static void upsert(Connection c,String schema,TablePlan t,Map<String,String> row)throws SQLException {
        // Update then insert avoids MERGE's restrictions on updating ON columns, and binds each type explicitly.
        LinkedHashMap<String,String> key=new LinkedHashMap<>(),nonKeys=new LinkedHashMap<>();
        for(Column column:t.sourceMetadata().columns())(t.sourceMetadata().keys().contains(column.name())?key:nonKeys).put(column.name(),row.get(column.name()));
        int found=0;
        if(!nonKeys.isEmpty()) {
            String assignments=String.join(",",nonKeys.keySet().stream().map(k->q(k)+"=?").toList());
            LinkedHashMap<String,String> params=new LinkedHashMap<>(nonKeys);params.putAll(key);
            try(PreparedStatement s=c.prepareStatement("UPDATE "+table(schema,t.target())+" SET "+assignments+" WHERE "+where(key.keySet()))){s.setQueryTimeout(120);bind(c,s,params,t.targetMetadata());found=s.executeUpdate();}
        }else try(PreparedStatement s=c.prepareStatement("SELECT 1 FROM "+table(schema,t.target())+" WHERE "+where(key.keySet()))){bind(c,s,key,t.targetMetadata());try(ResultSet r=s.executeQuery()){found=r.next()?1:0;}}
        if(found==0){LinkedHashMap<String,String> ordered=new LinkedHashMap<>();t.sourceMetadata().columns().forEach(col->ordered.put(col.name(),row.get(col.name())));
            try(PreparedStatement s=c.prepareStatement("INSERT INTO "+table(schema,t.target())+" ("+columns(t)+") VALUES ("+String.join(",",Collections.nCopies(ordered.size(),"?"))+")")){s.setQueryTimeout(120);bind(c,s,ordered,t.targetMetadata());s.executeUpdate();}}
    }
    static void validateOracleTypes(Metadata md){
        Set<Integer> types=Set.of(Types.VARCHAR,Types.NVARCHAR,Types.CHAR,Types.NCHAR,Types.NUMERIC,Types.DECIMAL,Types.INTEGER,Types.BIGINT,Types.SMALLINT,Types.DATE,Types.TIMESTAMP);
        for(Column c:md.columns())if(!types.contains(c.type()))throw ApiException.bad("Oracle masked sync currently supports character, NUMBER, DATE and TIMESTAMP columns; unsupported column: "+c.name()+" ("+c.typeName()+")");
        for(String key:md.keys()){Column col=md.columns().stream().filter(c->c.name().equals(key)).findFirst().orElseThrow();if(col.type()==Types.DATE||col.type()==Types.TIMESTAMP)throw ApiException.bad("Oracle capture requires character or numeric primary keys: "+key);}
    }
}
