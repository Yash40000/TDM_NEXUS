package io.forgetdm.cdc;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.*;
import org.springframework.stereotype.Component;
import java.sql.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Current-state reconciliation, not historical transaction replay. Target data and cursor commit together. */
@Component
public class CdcMaskedSyncRunner {
    public record Column(String name,int type,String typeName,int size,int nullable,String generated) {}
    public record ForeignKey(String parentSchema,String parentTable,List<String> columns,List<String> parentColumns) {}
    public record Metadata(List<Column> columns,List<String> keys,List<ForeignKey> foreignKeys) {}
    public record Rule(String column,String function,String param1,String param2,String salt) {}
    public record TablePlan(String source,String target,Metadata sourceMetadata,Metadata targetMetadata,List<Rule> rules) {}
    public record Plan(long captureId,String epoch,String sourceSchema,String targetSchema,List<TablePlan> tables,
                       int intervalSeconds,int batchSize,int initialRowLimit,String engineFingerprint) {}
    public record Result(long checkpoint,long upserts,long deletes,boolean initialized) {}
    public record Event(long id,String schema,String table,String operation,Map<String,String> keys) {}
    private final MaskingEngine engine;
    public CdcMaskedSyncRunner(MaskingEngine engine){this.engine=engine;}
    public String fingerprint(){return engine.mask(MaskFunction.TOKENIZE,"cdc.sync.secret","continuity-check","","64",new MaskContext(0));}
    static String q(String s){if(s==null||s.isBlank()||s.indexOf('\0')>=0)throw ApiException.bad("Invalid identifier");return "\""+s.replace("\"","\"\"")+"\"";}
    static String table(String schema,String name){return q(schema)+"."+q(name);}
    static String pattern(DatabaseMetaData md,String s)throws SQLException {String e=md.getSearchStringEscape();return s.replace(e,e+e).replace("_",e+"_").replace("%",e+"%");}
    public static Metadata metadata(Connection c,String schema,String table)throws SQLException {
        DatabaseMetaData md=c.getMetaData();List<Column> cols=new ArrayList<>();
        try(ResultSet rs=md.getTables(null,pattern(md,schema),pattern(md,table),new String[]{"TABLE","PARTITIONED TABLE"})) {
            if(!rs.next())throw ApiException.bad("Base table not found: "+schema+"."+table);
        }
        try(ResultSet r=md.getColumns(null,pattern(md,schema),pattern(md,table),null)) {
            while(r.next())cols.add(new Column(r.getString("COLUMN_NAME"),r.getInt("DATA_TYPE"),r.getString("TYPE_NAME"),r.getInt("COLUMN_SIZE"),r.getInt("NULLABLE"),r.getString("IS_GENERATEDCOLUMN")));
        }
        TreeMap<Integer,String> pk=new TreeMap<>();
        try(ResultSet r=md.getPrimaryKeys(null,schema,table)){while(r.next())pk.put(r.getInt("KEY_SEQ"),r.getString("COLUMN_NAME"));}
        Map<String,TreeMap<Integer,String>> fkCols=new TreeMap<>(),parentCols=new TreeMap<>();Map<String,String[]> parents=new HashMap<>();
        try(ResultSet r=md.getImportedKeys(null,schema,table)){while(r.next()){
            String name=r.getString("FK_NAME");int seq=r.getInt("KEY_SEQ");
            fkCols.computeIfAbsent(name,k->new TreeMap<>()).put(seq,r.getString("FKCOLUMN_NAME"));
            parentCols.computeIfAbsent(name,k->new TreeMap<>()).put(seq,r.getString("PKCOLUMN_NAME"));
            parents.put(name,new String[]{r.getString("PKTABLE_SCHEM"),r.getString("PKTABLE_NAME")});
        }}
        List<ForeignKey> fks=new ArrayList<>();for(String key:fkCols.keySet())fks.add(new ForeignKey(parents.get(key)[0],parents.get(key)[1],List.copyOf(fkCols.get(key).values()),List.copyOf(parentCols.get(key).values())));
        fks.sort(Comparator.comparing(Object::toString));return new Metadata(List.copyOf(cols),List.copyOf(pk.values()),List.copyOf(fks));
    }
    public static List<TablePlan> order(List<TablePlan> tables,String sourceSchema) {
        List<TablePlan> ordered=new ArrayList<>();Set<String> done=new HashSet<>();Set<String> selected=new HashSet<>();tables.forEach(t->selected.add(t.source()));
        for(TablePlan t:tables)for(ForeignKey f:t.sourceMetadata().foreignKeys())
            if(!sourceSchema.equals(f.parentSchema())||!selected.contains(f.parentTable()))throw ApiException.bad("Include referenced parent table "+f.parentSchema()+"."+f.parentTable()+" for "+t.source());
        while(ordered.size()<tables.size()) {
            boolean progress=false;
            for(TablePlan t:tables)if(!done.contains(t.source())&&t.sourceMetadata().foreignKeys().stream().allMatch(f->done.contains(f.parentTable()))) {
                ordered.add(t);done.add(t.source());progress=true;
            }
            if(!progress)throw ApiException.bad("Cyclic/self-referencing relationships require a separate load strategy; this sync cannot start.");
        }
        return ordered;
    }
    public Map<String,String> mask(TablePlan t,Map<String,String> row) {
        MaskContext ctx=new MaskContext(0);row.forEach((k,v)->ctx.row.put(k.toLowerCase(Locale.ROOT),v));
        int[] dateRange=MaskingEngine.intersectDateShiftRanges(t.rules().stream().filter(r->r.function().equals("DATE_SHIFT")).map(Rule::param1).toList());
        if(dateRange!=null)ctx.useSharedDateShiftRange(dateRange[0],dateRange[1]);
        Map<String,String> out=new LinkedHashMap<>(row);
        for(Rule r:MaskingSemantics.evaluationOrder(t.rules(),Rule::function,Rule::column,Rule::param1)) {
            String salt=MaskingSemantics.canonicalSalt(r.function(),r.salt());if(salt==null)salt=t.source().toLowerCase(Locale.ROOT)+"."+r.column().toLowerCase(Locale.ROOT);
            if(r.function().equals("DERIVED"))row.forEach((column,original)->{
                if(t.rules().stream().noneMatch(rule->rule.column().equals(column)))ctx.masked.putIfAbsent(column.toLowerCase(Locale.ROOT),original);
            });
            String value;
            try{value=engine.mask(MaskFunction.valueOf(r.function()),salt,row.get(r.column()),r.param1(),r.param2(),ctx);}
            catch(RuntimeException invalid){throw ApiException.bad("Masking failed for "+t.source()+"."+r.column()+" ("+r.function()+"). Validate the rule parameters and source format; no target batch was committed.");}
            out.put(r.column(),value);ctx.masked.put(r.column().toLowerCase(Locale.ROOT),value);
            String alias=MaskingSemantics.contextAlias(r.function());if(alias!=null)ctx.masked.put(alias,value);
        }
        return out;
    }
    public Result run(Connection source,Connection target,String job,Plan plan,long baselineCursor,
                      java.util.function.LongFunction<List<Event>> events,BooleanSupplier keepRunning)throws Exception {
        if(!fingerprint().equals(plan.engineFingerprint()))throw ApiException.bad("Masking secret changed. Create a new baseline; do not resume this sync.");
        CdcMaskedSyncDialect.prepare(target,plan.targetSchema());
        source.setAutoCommit(false);if(!CdcMaskedSyncDialect.oracle(source)){source.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);source.setReadOnly(true);}
        target.setAutoCommit(false);
        try {
            if(!CdcMaskedSyncDialect.oracle(target))try(Statement s=target.createStatement()){s.execute("SET LOCAL lock_timeout='10s'");s.execute("SET LOCAL statement_timeout='120s'");}
            // Qualified, dedicated target metadata, committed atomically with target data.
            if(!CdcMaskedSyncDialect.oracle(target))try(Statement s=target.createStatement()){
                s.execute("CREATE SCHEMA IF NOT EXISTS scenara_cdc");
                s.execute("CREATE TABLE IF NOT EXISTS scenara_cdc.sync_checkpoint (job_id varchar(36) PRIMARY KEY, checkpoint bigint NOT NULL, initialized boolean NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS scenara_cdc.sync_table_owner (schema_name text NOT NULL, table_name text NOT NULL, job_id varchar(36) NOT NULL, PRIMARY KEY(schema_name,table_name))");
            }
            CdcMaskedSyncDialect.insertCursor(target,plan.targetSchema(),job);
            long cursor;boolean initialized;
            try(PreparedStatement s=target.prepareStatement("SELECT checkpoint,initialized FROM "+CdcMaskedSyncDialect.ledger(target,plan.targetSchema())+" WHERE job_id=? FOR UPDATE")) {
                s.setQueryTimeout(120);s.setString(1,job);try(ResultSet r=s.executeQuery()){r.next();cursor=r.getLong(1);initialized=r.getBoolean(2);}
            }
            // Fetch the committed buffer before opening the source snapshot: otherwise a newly
            // captured event could be checkpointed against an older source view and be lost.
            List<Event> batch=initialized?events.apply(cursor):List.of();
            check(keepRunning);
            CdcMaskedSyncDialect.sourceSnapshot(source);
            List<TablePlan> ordered=order(plan.tables(),plan.sourceSchema());
            for(TablePlan t:ordered) {
                CdcMaskedSyncService.requireOrdinaryTable(source,plan.sourceSchema(),t.source());
                CdcMaskedSyncService.requireOrdinaryTable(target,plan.targetSchema(),t.target());
                if(!metadata(source,plan.sourceSchema(),t.source()).equals(t.sourceMetadata())||!metadata(target,plan.targetSchema(),t.target()).equals(t.targetMetadata()))
                    throw ApiException.bad("Schema drift detected for "+t.source()+". Review mappings and create a new sync.");
                CdcMaskedSyncDialect.claim(target,plan.targetSchema(),t.target(),job);
            }
            long upserts=0,deletes=0;
            if(!initialized) {
                // Never replace an existing test dataset implicitly.
                for(TablePlan t:ordered)try(Statement s=target.createStatement();ResultSet r=s.executeQuery("SELECT 1 FROM "+table(plan.targetSchema(),t.target())+(CdcMaskedSyncDialect.oracle(target)?" WHERE ROWNUM=1":" LIMIT 1"))){if(r.next())throw ApiException.bad("Initial masked load requires empty target tables: "+t.target());}
                for(TablePlan t:ordered)try(Statement s=source.createStatement()) {
                    s.setFetchSize(500);s.setQueryTimeout(120);
                    try(ResultSet r=s.executeQuery("SELECT "+columns(t)+" FROM "+table(plan.sourceSchema(),t.source()))) {
                        while(r.next()) {check(keepRunning);if(++upserts>plan.initialRowLimit())throw ApiException.bad("Initial load exceeds the configured row limit; nothing committed.");upsert(target,plan.targetSchema(),t,mask(t,read(t,r)));}
                    }
                }
                cursor=baselineCursor;
            } else {
                Map<String,TablePlan> byName=new HashMap<>();ordered.forEach(t->byName.put(t.source(),t));
                Map<String,LinkedHashMap<Map<String,String>,Map<String,String>>> rows=new HashMap<>();
                Map<String,LinkedHashSet<Map<String,String>>> removed=new HashMap<>();
                for(Event e:batch) {
                    check(keepRunning);cursor=Math.max(cursor,e.id());
                    TablePlan t=plan.sourceSchema().equals(e.schema())?byName.get(e.table()):null;if(t==null)continue;
                    if(!Set.of("I","U","D").contains(e.operation()))throw ApiException.bad("Unsupported CDC operation. Re-baseline after truncate/schema changes.");
                    Map<String,String> key=new LinkedHashMap<>();for(String k:t.sourceMetadata().keys()) {if(e.keys().get(k)==null)throw ApiException.bad("Incomplete captured primary key for "+t.source());key.put(k,e.keys().get(k));}
                    Map<String,String> row=fetch(source,plan.sourceSchema(),t,key);
                    if(row==null)removed.computeIfAbsent(t.source(),k->new LinkedHashSet<>()).add(key);
                    else collect(source,plan,byName,t,row,rows,new HashSet<>());
                }
                List<TablePlan> reverse=new ArrayList<>(ordered);Collections.reverse(reverse);
                for(TablePlan t:reverse)for(Map<String,String> key:removed.getOrDefault(t.source(),new LinkedHashSet<>())) {check(keepRunning);deletes+=delete(target,plan.targetSchema(),t,key);}
                for(TablePlan t:ordered)for(Map<String,String> row:rows.getOrDefault(t.source(),new LinkedHashMap<>()).values()) {check(keepRunning);upsert(target,plan.targetSchema(),t,mask(t,row));upserts++;}
            }
            check(keepRunning);
            try(PreparedStatement s=target.prepareStatement("UPDATE "+CdcMaskedSyncDialect.ledger(target,plan.targetSchema())+" SET checkpoint=?,initialized="+(CdcMaskedSyncDialect.oracle(target)?"1":"true")+" WHERE job_id=?")){s.setLong(1,cursor);s.setString(2,job);s.executeUpdate();}
            target.commit();return new Result(cursor,upserts,deletes,true);
        }catch(Exception e){target.rollback();throw e;}finally{source.rollback();}
    }
    private void collect(Connection source,Plan plan,Map<String,TablePlan> byName,TablePlan t,Map<String,String> row,
                         Map<String,LinkedHashMap<Map<String,String>,Map<String,String>>> rows,Set<String> visiting)throws Exception {
        Map<String,String> key=new LinkedHashMap<>();t.sourceMetadata().keys().forEach(k->key.put(k,row.get(k)));
        var dest=rows.computeIfAbsent(t.source(),k->new LinkedHashMap<>());if(dest.containsKey(key))return;dest.put(key,row);
        int count=rows.values().stream().mapToInt(Map::size).sum();if(count>10000)throw ApiException.bad("Relationship expansion exceeds 10000 rows; narrow the sync scope.");
        for(ForeignKey fk:t.sourceMetadata().foreignKeys()) {
            Map<String,String> parentKey=new LinkedHashMap<>();for(int i=0;i<fk.columns().size();i++)parentKey.put(fk.parentColumns().get(i),row.get(fk.columns().get(i)));
            if(parentKey.values().stream().anyMatch(Objects::isNull))continue;
            TablePlan parent=byName.get(fk.parentTable());Map<String,String> parentRow=fetch(source,plan.sourceSchema(),parent,parentKey);
            if(parentRow==null)throw ApiException.bad("Source relationship is missing a parent for "+t.source());
            collect(source,plan,byName,parent,parentRow,rows,visiting);
        }
    }
    static Map<String,String> fetch(Connection c,String schema,TablePlan t,Map<String,String> key)throws SQLException {
        try(PreparedStatement s=c.prepareStatement("SELECT "+columns(t)+" FROM "+table(schema,t.source())+" WHERE "+where(key.keySet()))) {
            CdcMaskedSyncDialect.bind(c,s,key,t.sourceMetadata());s.setQueryTimeout(120);try(ResultSet r=s.executeQuery()){if(!r.next())return null;Map<String,String> row=read(t,r);if(r.next())throw ApiException.bad("Non-unique source key");return row;}
        }
    }
    static Map<String,String> read(TablePlan t,ResultSet r)throws SQLException {Map<String,String> row=new LinkedHashMap<>();for(Column c:t.sourceMetadata().columns())row.put(c.name(),(c.type()==Types.DATE||c.type()==Types.TIMESTAMP)&&CdcMaskedSyncDialect.oracle(r.getStatement().getConnection())?(r.getTimestamp(c.name())==null?null:r.getTimestamp(c.name()).toString()):r.getString(c.name()));return row;}
    static String columns(TablePlan t){return String.join(",",t.sourceMetadata().columns().stream().map(c->q(c.name())).toList());}
    static String where(Collection<String> keys){return String.join(" AND ",keys.stream().map(k->q(k)+"=?").toList());}
    static void bind(PreparedStatement s,Collection<String> values)throws SQLException{int i=1;for(String v:values)s.setObject(i++,v,Types.OTHER);}
    static void upsert(Connection c,String schema,TablePlan t,Map<String,String> row)throws SQLException {
        if(CdcMaskedSyncDialect.oracle(c)){CdcMaskedSyncDialect.upsert(c,schema,t,row);return;}
        List<String> cols=t.sourceMetadata().columns().stream().map(Column::name).toList();
        List<String> updates=cols.stream().filter(k->!t.sourceMetadata().keys().contains(k)).map(k->q(k)+"=EXCLUDED."+q(k)).toList();
        String sql="INSERT INTO "+table(schema,t.target())+" ("+columns(t)+") OVERRIDING SYSTEM VALUE VALUES ("+String.join(",",Collections.nCopies(cols.size(),"?"))+") ON CONFLICT ("+String.join(",",t.sourceMetadata().keys().stream().map(CdcMaskedSyncRunner::q).toList())+") "+(updates.isEmpty()?"DO NOTHING":"DO UPDATE SET "+String.join(",",updates));
        try(PreparedStatement s=c.prepareStatement(sql)){bind(s,cols.stream().map(row::get).toList());s.executeUpdate();}
    }
    static int delete(Connection c,String schema,TablePlan t,Map<String,String> key)throws SQLException {
        try(PreparedStatement s=c.prepareStatement("DELETE FROM "+table(schema,t.target())+" WHERE "+where(key.keySet()))){CdcMaskedSyncDialect.bind(c,s,key,t.targetMetadata());s.setQueryTimeout(120);return s.executeUpdate();}
    }
    static void check(BooleanSupplier running){if(!running.getAsBoolean())throw ApiException.conflict("Sync paused; current uncommitted batch rolled back.");}
}
