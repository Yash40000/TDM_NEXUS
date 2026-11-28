package io.forgetdm.cdc;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.policy.*;
import io.forgetdm.security.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static io.forgetdm.cdc.CdcMaskedSyncRunner.*;

@Service
public class CdcMaskedSyncService {
    public record Mapping(String source,String target) {}
    public record Request(String name,long sourceId,long targetId,long policyId,String sourceSchema,String targetSchema,
                          List<Mapping> tables,int intervalSeconds,int batchSize,int initialRowLimit,boolean acknowledgeUnmaskedColumns) {}
    private final JdbcTemplate db;private final DataSourceService sources;private final ConnectionFactory connections;
    private final CdcCaptureRepository captures;private final CdcChangeRepository changes;private final CdcService cdc;
    private final MaskingRuleRepository rules;private final GovernedReferenceGuard references;private final AccessControlService access;
    private final CdcMaskedSyncRunner runner;private final EnvironmentService environments;private final AuditService audit;private final ObjectMapper json;
    private final Set<String> pending=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),r->{Thread t=new Thread(r,"cdc-masked-sync");t.setDaemon(true);return t;});
    public CdcMaskedSyncService(JdbcTemplate db,DataSourceService sources,ConnectionFactory connections,CdcCaptureRepository captures,
       CdcChangeRepository changes,CdcService cdc,MaskingRuleRepository rules,GovernedReferenceGuard references,AccessControlService access,
       CdcMaskedSyncRunner runner,EnvironmentService environments,AuditService audit,ObjectMapper json) {
        this.db=db;this.sources=sources;this.connections=connections;this.captures=captures;this.changes=changes;this.cdc=cdc;this.rules=rules;
        this.references=references;this.access=access;this.runner=runner;this.environments=environments;this.audit=audit;this.json=json;
    }
    @PreDestroy void shutdown(){workers.shutdownNow();}
    AccessPrincipal caller(){return AccessContext.current().orElseThrow(()->ApiException.forbidden("Login required"));}
    void permission(){if(!caller().hasPermission("virtualization.manage")||!caller().hasPermission("policy.read"))throw ApiException.forbidden("Masked sync requires virtualization.manage and policy.read");}
    Map<String,Object> owned(String id){var row=db.queryForList("SELECT * FROM cdc_masked_sync WHERE id=?",id);if(row.isEmpty())throw ApiException.notFound("Sync not found");var job=row.get(0);if(!caller().isAdmin()&&((Number)job.get("owner_id")).longValue()!=caller().userId())throw ApiException.forbidden("This sync belongs to another user");return job;}
    public List<Map<String,Object>> list(long source){sources.get(source);var p=caller();return db.queryForList("SELECT id,name,source_id,target_id,policy_id,status,checkpoint,rows_loaded,last_error,last_run_at,next_run_at,created_at FROM cdc_masked_sync WHERE source_id=? AND (? OR owner_id=?) ORDER BY created_at DESC",source,p.isAdmin(),p.userId());}
    public List<Map<String,Object>> history(String id){owned(id);return db.queryForList("SELECT * FROM cdc_masked_sync_run WHERE sync_id=? ORDER BY id DESC LIMIT 50",id);}
    public Map<String,Object> detail(String id){var job=owned(id);if(!caller().hasPermission("policy.read"))throw ApiException.forbidden("Policy read permission is required to inspect saved rules");references.policy(number(job,"policy_id"));Plan plan=read(job.get("config_json").toString(),Plan.class);Map<String,Object> out=new LinkedHashMap<>(job);out.remove("config_json");out.put("plan",plan);return out;}
    public Map<String,Object> preview(Request r){permission();Plan plan=plan(r);return Map.of("plan",plan,"unmaskedColumns",unmasked(plan),"message","Initial load requires empty target tables. Keys and columns without policy rules are copied unchanged. Target checkpoint tables will be created in scenara_cdc. No data has been written.");}
    public Map<String,Object> create(Request r){permission();if(!r.acknowledgeUnmaskedColumns())throw ApiException.bad("Review and acknowledge the unchanged columns before saving.");Plan plan=plan(r);
        String id=UUID.randomUUID().toString();db.update("INSERT INTO cdc_masked_sync(id,name,source_id,target_id,policy_id,owner_id,config_json) VALUES (?,?,?,?,?,?,?)",id,r.name().trim(),r.sourceId(),r.targetId(),r.policyId(),caller().userId(),write(plan));
        audit.log(caller().username(),"CDC_MASKED_SYNC_CREATED","sync="+id+" source="+r.sourceId()+" target="+r.targetId()+" policy="+r.policyId());return detail(id);
    }
    public Map<String,Object> action(String id,String action){permission();var job=owned(id);
        if("pause".equals(action)){db.update("UPDATE cdc_masked_sync SET status='PAUSED',next_run_at=NULL WHERE id=?",id);audit.log(caller().username(),"CDC_MASKED_SYNC_PAUSED","sync="+id);}
        else if("start".equals(action)||"retry".equals(action)) {
            // Resume as the original owner; permission revocation must also stop background delivery.
            AccessPrincipal owner=access.principal(((Number)job.get("owner_id")).longValue());
            AccessContext.callAs(owner,null,()->{permission();validateAccess(job);return null;});
            db.update("UPDATE cdc_masked_sync SET status='ACTIVE',last_error=NULL,next_run_at=CURRENT_TIMESTAMP WHERE id=?",id);
            enqueue(id);audit.log(caller().username(),"CDC_MASKED_SYNC_STARTED","sync="+id);
        }else throw ApiException.bad("Choose start, pause or retry");return detail(id);
    }
    Plan plan(Request r) {
        if(r.name()==null||r.name().isBlank()||r.name().length()>160)throw ApiException.bad("Enter a sync name (1–160 characters)");
        if(r.intervalSeconds()<10||r.intervalSeconds()>3600||r.batchSize()<1||r.batchSize()>5000||r.initialRowLimit()<1||r.initialRowLimit()>1000000)throw ApiException.bad("Interval must be 10–3600 seconds, batch 1–5000, initial load limit 1–1000000 rows.");
        if(r.tables()==null||r.tables().isEmpty()||r.tables().size()>50)throw ApiException.bad("Select 1–50 tables");
        if(r.sourceSchema()==null||r.sourceSchema().isBlank()||r.targetSchema()==null||r.targetSchema().isBlank()||r.targetSchema().equals("scenara_cdc"))throw ApiException.bad("Select source and target schemas; scenara_cdc is reserved.");
        DataSourceEntity src=sources.getSourceCapable(r.sourceId()),dst=sources.getTargetCapable(r.targetId());checkEngines(src,dst);
        environments.guardTargets(null,EnvironmentService.Action.LOAD,r.initialRowLimit(),null,List.of(new EnvironmentService.Route("cdc-masked-sync",r.targetId(),r.targetSchema())));
        CdcCaptureEntity capture=capture(r.sourceId());checkCoverage(capture,r.sourceSchema(),r.tables().stream().map(Mapping::source).toList());
        var policy=references.policy(r.policyId());if(policy.getDataSourceId()!=null&&!policy.getDataSourceId().equals(r.sourceId()))throw ApiException.bad("Choose a policy for this source");
        if(policy.getSchemaName()!=null&&!policy.getSchemaName().isBlank()&&!policy.getSchemaName().equals(r.sourceSchema()))throw ApiException.bad("Policy schema does not match source schema");
        List<MaskingRuleEntity> policyRules=rules.findByPolicyId(r.policyId());List<TablePlan> plans=new ArrayList<>();Set<String> sourceNames=new HashSet<>(),targetNames=new HashSet<>();
        try(Connection s=connections.open(src);Connection t=connections.open(dst)) {
            if(CdcMaskedSyncDialect.oracle(s)){
                if(!"logminer_committed_v2".equals(capture.getPlugin()))throw ApiException.bad("Re-enable Oracle capture with the updated committed-transaction provider before creating a sync");
                OracleCdcProvider.requireContinuousReady(s);
                requireOracleTargetOwner(t,r.targetSchema());
            }
            rejectInPlace(s,t,r.sourceSchema(),r.targetSchema());rejectControlCapture(s,r.sourceSchema());
            for(Mapping m:r.tables()) {
                if(m.source()==null||m.target()==null||!sourceNames.add(m.source())||!targetNames.add(m.target()))throw ApiException.bad("Each source and target table must be mapped once");
                requireOrdinaryTable(s,r.sourceSchema(),m.source());requireOrdinaryTable(t,r.targetSchema(),m.target());
                Metadata sm=metadata(s,r.sourceSchema(),m.source()),tm=metadata(t,r.targetSchema(),m.target());
                if(CdcMaskedSyncDialect.oracle(s)){CdcMaskedSyncDialect.validateOracleTypes(sm);CdcMaskedSyncDialect.validateOracleTypes(tm);}
                if(sm.keys().isEmpty()||!sm.keys().equals(tm.keys()))throw ApiException.bad("Matching source/target primary keys are required: "+m.source());
                if(!sm.columns().stream().map(Column::name).toList().equals(tm.columns().stream().map(Column::name).toList()))throw ApiException.bad("Source and target must have the same column names/order: "+m.source());
                if(tm.columns().stream().anyMatch(c->"YES".equals(c.generated())))throw ApiException.bad("Generated target columns need a separate mapping strategy: "+m.target());
                List<Rule> selected=new ArrayList<>();Set<String> seen=new HashSet<>();
                for(var rule:policyRules)if(m.source().equals(rule.getTableName())&&(rule.getSchemaName()==null||rule.getSchemaName().isBlank()||r.sourceSchema().equals(rule.getSchemaName()))) {
                    if(!seen.add(rule.getColumnName()))throw ApiException.bad("Duplicate policy rule for "+m.source()+"."+rule.getColumnName());
                    if(sm.columns().stream().noneMatch(c->c.name().equals(rule.getColumnName())))throw ApiException.bad("Policy refers to a missing column: "+rule.getColumnName());
                    validateRule(rule);
                    selected.add(new Rule(rule.getColumnName(),rule.getFunction(),rule.getParam1(),rule.getParam2(),rule.getSemanticSalt()));
                }
                plans.add(new TablePlan(m.source(),m.target(),sm,tm,List.copyOf(selected)));
            }
            List<TablePlan> ordered=order(plans,r.sourceSchema());
            for(TablePlan table:ordered) {
                Set<String> protectedCols=new HashSet<>(table.sourceMetadata().keys());
                for(ForeignKey f:table.sourceMetadata().foreignKeys())protectedCols.addAll(f.columns());
                for(TablePlan other:ordered)for(ForeignKey f:other.sourceMetadata().foreignKeys())if(f.parentTable().equals(table.source()))protectedCols.addAll(f.parentColumns());
                for(Rule rule:table.rules())if(protectedCols.contains(rule.column())&&!rule.function().equals("PASSTHROUGH"))throw ApiException.bad("This sync preserves relationship keys; remove masking from "+table.source()+"."+rule.column());
                Set<String> expected=new HashSet<>();for(ForeignKey f:table.sourceMetadata().foreignKeys()) {
                    String mapped=ordered.stream().filter(x->x.source().equals(f.parentTable())).findFirst().orElseThrow().target();
                    expected.add(new ForeignKey(r.targetSchema(),mapped,f.columns(),f.parentColumns()).toString());
                }
                Set<String> actual=new HashSet<>();table.targetMetadata().foreignKeys().forEach(f->actual.add(f.toString()));
                if(!expected.equals(actual))throw ApiException.bad("Target foreign keys must match the mapped source relationships: "+table.target());
            }
            if(ordered.stream().flatMap(x->x.rules().stream()).noneMatch(x->!x.function().equals("PASSTHROUGH")))throw ApiException.bad("The policy has no masking rules for the selected tables");
            return new Plan(capture.getId(),capture.getCaptureEpoch(),r.sourceSchema(),r.targetSchema(),ordered,r.intervalSeconds(),r.batchSize(),r.initialRowLimit(),runner.fingerprint());
        }catch(SQLException e){throw ApiException.bad("Could not validate database mappings (SQLSTATE "+e.getSQLState()+"). Check connection and metadata privileges.");}
    }
    static void validateRule(MaskingRuleEntity r) {
        if(!r.isDeterministic())throw ApiException.bad("Continuous sync requires deterministic rules");
        if(r.getStructuredConfig()!=null&&!r.getStructuredConfig().isBlank())throw ApiException.bad("Structured path policies are not yet supported by continuous sync; use a scalar supported rule or another table scope.");
        String fn=r.getFunction();io.forgetdm.core.mask.MaskFunction.valueOf(fn);
        if(Set.of("SCRIPT","SEQUENCE","DOB_AGE_BAND","DATE_SPLIT","BY_INDICATOR","PARTIAL_MASK").contains(fn))throw ApiException.bad(fn+" needs a qualified replay-stable adapter before continuous sync");
        if(Set.of("SECURE_LOOKUP","DIRECT_LOOKUP","HASH_LOOKUP").contains(fn)&&r.getParam1()!=null&&r.getParam1().trim().startsWith("@"))throw ApiException.bad("Dynamic reference catalogues are not frozen by this sync; use inline rule parameters");
    }
    static Map<String,List<String>> unmasked(Plan plan){Map<String,List<String>> out=new LinkedHashMap<>();for(TablePlan t:plan.tables())out.put(t.source(),t.sourceMetadata().columns().stream().map(Column::name).filter(c->t.rules().stream().noneMatch(r->r.column().equals(c)&&!r.function().equals("PASSTHROUGH"))).toList());return out;}
    CdcCaptureEntity capture(long source){var c=captures.findByDataSourceId(source).orElseThrow(()->ApiException.bad("Enable CDC capture first"));if(!"ACTIVE".equals(c.getStatus()))throw ApiException.bad("CDC capture must be active");cdc.checkpoint(source);return c;}
    void checkCoverage(CdcCaptureEntity c,String schema,List<String> tables){if(c.getSchemaName()==null||c.getSchemaName().isBlank())throw ApiException.bad("Enable CDC with an explicit source schema before configuring masked sync; unscoped capture can capture its own writes");if(c.getSchemaName()!=null&&!c.getSchemaName().isBlank()&&!c.getSchemaName().equals(schema))throw ApiException.bad("Selected schema is outside CDC capture scope");
        List<String> allowed=c.getTablesJson()==null?List.of():read(c.getTablesJson(),new TypeReference<List<String>>(){});
        if(!allowed.isEmpty())for(String table:tables)if(allowed.stream().noneMatch(x->x.equalsIgnoreCase(schema+"."+table)))throw ApiException.bad("Table is outside CDC capture scope: "+table);
    }
    void checkEngines(DataSourceEntity src,DataSourceEntity dst){boolean pg=src.getJdbcUrl().startsWith("jdbc:postgresql:")&&dst.getJdbcUrl().startsWith("jdbc:postgresql:");boolean ora=src.getJdbcUrl().startsWith("jdbc:oracle:")&&dst.getJdbcUrl().startsWith("jdbc:oracle:");if(!pg&&!ora)throw ApiException.bad("Choose PostgreSQL to PostgreSQL or Oracle to Oracle; cross-engine sync is not yet supported");if("PROD".equalsIgnoreCase(dst.getEnvironment()))throw ApiException.bad("A production target is not allowed for masked sync");}
    void rejectControlCapture(Connection source,String sourceSchema)throws SQLException {
        try(Connection control=Objects.requireNonNull(db.getDataSource()).getConnection()) {
            if(sourceSchema.equals(control.getSchema())&&identity(source).equals(identity(control)))
                throw ApiException.bad("The application control schema cannot be a masked-sync source. Use a separate business schema to avoid capturing control-table writes.");
        }
    }
    @Scheduled(fixedDelay=3600000,initialDelay=3600000) public void expireRunHistory(){
        db.update("DELETE FROM cdc_masked_sync_run WHERE created_at<CURRENT_TIMESTAMP-INTERVAL '45 days' AND status<>'RUNNING'");
    }
    static void requireOracleTargetOwner(Connection c,String schema)throws SQLException {
        try(Statement st=c.createStatement();ResultSet r=st.executeQuery("SELECT USER FROM DUAL")){r.next();if(!schema.equals(r.getString(1)))throw ApiException.bad("For Oracle sync, connect as the target schema owner so checkpoint tables are isolated with the target");}
    }
    static void requireOrdinaryTable(Connection c,String schema,String table)throws SQLException {
        if(CdcMaskedSyncDialect.oracle(c)){
            if(table.toUpperCase(Locale.ROOT).startsWith("SCENARA_CDC_"))throw ApiException.bad("SCENARA_CDC_ tables are reserved for sync recovery metadata");
            try(PreparedStatement s=c.prepareStatement("SELECT PARTITIONED,TEMPORARY,NESTED,IOT_TYPE FROM ALL_TABLES WHERE OWNER=? AND TABLE_NAME=?")){
                s.setString(1,schema);s.setString(2,table);try(ResultSet r=s.executeQuery()){if(!r.next()||!"NO".equals(r.getString(1))||!"N".equals(r.getString(2))||!"NO".equals(r.getString(3))||r.getString(4)!=null)throw ApiException.bad("Oracle masked sync requires ordinary non-partitioned heap tables: "+schema+"."+table);}}
            for(String sql:List.of("SELECT COUNT(*) FROM ALL_POLICIES WHERE OBJECT_OWNER=? AND OBJECT_NAME=?", "SELECT COUNT(*) FROM ALL_TRIGGERS WHERE TABLE_OWNER=? AND TABLE_NAME=? AND STATUS='ENABLED'", "SELECT COUNT(*) FROM ALL_TAB_COLS WHERE OWNER=? AND TABLE_NAME=? AND VIRTUAL_COLUMN='YES'"))
                try(PreparedStatement s=c.prepareStatement(sql)){s.setString(1,schema);s.setString(2,table);try(ResultSet r=s.executeQuery()){r.next();if(r.getInt(1)>0)throw ApiException.bad("Oracle sync refuses VPD policies, enabled triggers and virtual columns: "+schema+"."+table);}}
            if(c.getMetaData().getDatabaseMajorVersion()>=12)try(PreparedStatement s=c.prepareStatement("SELECT COUNT(*) FROM ALL_TAB_IDENTITY_COLS WHERE OWNER=? AND TABLE_NAME=?")){s.setString(1,schema);s.setString(2,table);try(ResultSet r=s.executeQuery()){r.next();if(r.getInt(1)>0)throw ApiException.bad("Oracle identity columns require a separate load strategy");}}
            return;
        }
        try(PreparedStatement q=c.prepareStatement("SELECT c.relkind,c.relispartition,c.relrowsecurity,EXISTS(SELECT 1 FROM pg_inherits i WHERE i.inhrelid=c.oid OR i.inhparent=c.oid) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=? AND c.relname=?")) {
            q.setString(1,schema);q.setString(2,table);try(ResultSet r=q.executeQuery()) {
                if(!r.next()||!"r".equals(r.getString(1))||r.getBoolean(2)||r.getBoolean(3)||r.getBoolean(4))
                    throw ApiException.bad("Masked sync requires ordinary tables without partitioning, inheritance or row-level security: "+schema+"."+table);
            }
        }
    }
    static String identity(Connection c)throws SQLException{
        if(CdcMaskedSyncDialect.oracle(c))try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT SYS_CONTEXT('USERENV','DB_UNIQUE_NAME'),SYS_CONTEXT('USERENV','SERVER_HOST'),"+(c.getMetaData().getDatabaseMajorVersion()>=12?"SYS_CONTEXT('USERENV','CON_NAME')":"'NONCDB'")+" FROM DUAL")){r.next();return "oracle|"+r.getString(1)+"|"+r.getString(2)+"|"+r.getString(3);}
        try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT current_database(),inet_server_addr()::text,inet_server_port()")){r.next();return r.getString(1)+"|"+r.getString(2)+"|"+r.getString(3);}}
    static void rejectInPlace(Connection source,Connection target,String ss,String ts)throws SQLException{if(ss.equals(ts)&&identity(source).equals(identity(target)))throw ApiException.bad("Source and target schema cannot be the same database location");}
    void validateAccess(Map<String,Object> job){permission();var src=sources.getSourceCapable(number(job,"source_id"));var dst=sources.getTargetCapable(number(job,"target_id"));checkEngines(src,dst);references.policy(number(job,"policy_id"));}
    @Scheduled(fixedDelay=5000,initialDelay=15000) public void sweep(){for(var row:db.queryForList("SELECT id FROM cdc_masked_sync WHERE status='ACTIVE' AND (next_run_at IS NULL OR next_run_at<=CURRENT_TIMESTAMP) ORDER BY next_run_at NULLS FIRST LIMIT 32"))enqueue(row.get("id").toString());}
    void enqueue(String id){if(!pending.add(id))return;try{workers.execute(()->{try{execute(id);}finally{pending.remove(id);}});}catch(RejectedExecutionException busy){pending.remove(id);}}
    void execute(String id){
        // A transaction-scoped advisory lock is released by rollback/connection loss, including pooled connections.
        try(Connection lock=Objects.requireNonNull(db.getDataSource()).getConnection()) {
            lock.setAutoCommit(false);
            try {
                try(PreparedStatement statement=lock.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))")) {
                    statement.setString(1,"scenara.masked.sync:"+id);
                    try(ResultSet r=statement.executeQuery()){r.next();if(!r.getBoolean(1))return;}
                }
                var job=db.queryForMap("SELECT * FROM cdc_masked_sync WHERE id=?",id);if(!"ACTIVE".equals(job.get("status")))return;
                AccessPrincipal owner=access.principal(number(job,"owner_id"));AccessContext.callAs(owner,null,()->{perform(job);return null;});
            }catch(Exception error){fail(id,error);}
            finally{lock.rollback();}
        }catch(Exception error){fail(id,error);}
    }
    void perform(Map<String,Object> job){String id=job.get("id").toString();validateAccess(job);Plan plan=read(job.get("config_json").toString(),Plan.class);
        long sourceId=number(job,"source_id"),targetId=number(job,"target_id");var capture=capture(sourceId);
        if(capture.getId()!=plan.captureId()||!capture.getCaptureEpoch().equals(plan.epoch()))throw ApiException.bad("Capture was reset. Create a new baseline and sync.");
        checkCoverage(capture,plan.sourceSchema(),plan.tables().stream().map(TablePlan::source).toList());
        environments.guardTargets(null,EnvironmentService.Action.LOAD,plan.initialRowLimit(),null,List.of(new EnvironmentService.Route("cdc-masked-sync",targetId,plan.targetSchema())));
        db.update("UPDATE cdc_masked_sync_run SET status='INTERRUPTED',detail='Worker restarted; target checkpoint will be reconciled' WHERE sync_id=? AND status='RUNNING'",id);
        Long runId=db.queryForObject("INSERT INTO cdc_masked_sync_run(sync_id,status,detail) VALUES (?,'RUNNING','Polling the source capture') RETURNING id",Long.class,id);
        cdc.poll(sourceId);long boundary=changes.maxIdForCapture(plan.captureId());
        db.update("UPDATE cdc_masked_sync_run SET detail='Reading complete source rows and masking inside a pending target transaction' WHERE id=?",runId);
        try(Connection source=connections.openForBulk(sources.getSourceCapable(sourceId));Connection target=connections.openForBulk(sources.getTargetCapable(targetId))) {
            if(CdcMaskedSyncDialect.oracle(source)){OracleCdcProvider.requireContinuousReady(source);requireOracleTargetOwner(target,plan.targetSchema());}
            rejectInPlace(source,target,plan.sourceSchema(),plan.targetSchema());rejectControlCapture(source,plan.sourceSchema());
            long[] nextCheck={0};boolean[] running={true};
            java.util.function.BooleanSupplier stillRunning=()->{
                if(Thread.currentThread().isInterrupted())return false;
                if(System.nanoTime()>=nextCheck[0]){running[0]="ACTIVE".equals(db.queryForObject("SELECT status FROM cdc_masked_sync WHERE id=?",String.class,id));nextCheck[0]=System.nanoTime()+250_000_000L;}
                return running[0];
            };
            Result result=runner.run(source,target,id,plan,boundary,cursor->events(plan,cursor),stillRunning);
            db.update("UPDATE cdc_masked_sync SET checkpoint=?,rows_loaded=rows_loaded+?,last_error=NULL,last_run_at=CURRENT_TIMESTAMP,next_run_at=? WHERE id=?",result.checkpoint(),result.upserts(),Timestamp.from(Instant.now().plusSeconds(plan.intervalSeconds())),id);
            db.update("UPDATE cdc_masked_sync_run SET status='COMPLETED',checkpoint=?,upserts=?,deletes=?,detail='Target changes and checkpoint committed together' WHERE id=?",result.checkpoint(),result.upserts(),result.deletes(),runId);
            audit.log(caller().username(),"CDC_MASKED_SYNC_COMMITTED","sync="+id+" checkpoint="+result.checkpoint()+" upserts="+result.upserts()+" deletes="+result.deletes());
        }catch(Exception e){throw new SyncFailure(e);}
    }
    List<Event> events(Plan plan,long cursor){
        List<CdcChangeEntity> batch=changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(plan.captureId(),cursor,PageRequest.of(0,plan.batchSize()+1));
        if(batch.size()>plan.batchSize()) {
            Long last=batch.get(plan.batchSize()-1).getXid();int end=plan.batchSize();
            if(Objects.equals(last,batch.get(end).getXid())) {
                while(end>0&&Objects.equals(last,batch.get(end-1).getXid()))end--;
                if(end==0){batch=changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(plan.captureId(),cursor,PageRequest.of(0,100001));end=0;while(end<batch.size()&&Objects.equals(last,batch.get(end).getXid()))end++;if(end>100000)throw ApiException.bad("CDC transaction exceeds sync event limit");}
            }
            batch=batch.subList(0,end);
        }
        List<Event> events=new ArrayList<>();for(var e:batch){if(e.getXid()==null)throw ApiException.bad("CDC transaction identity is missing");events.add(new Event(e.getId(),e.getSchemaName(),e.getTableName(),e.getOp(),read(e.getPkJson(),new TypeReference<Map<String,String>>(){})));}return events;
    }
    void fail(String id,Exception error){Throwable cause=error;while(cause.getCause()!=null)cause=cause.getCause();
        String message=cause instanceof SQLException sqlError&&sqlError.getErrorCode()==1466?"Oracle table definition changed near the source snapshot. Wait for DDL to finish, review schema changes and Retry; the target batch was rolled back.":cause instanceof ApiException?cause.getMessage():cause instanceof SQLException?"Database operation failed (SQLSTATE "+((SQLException)cause).getSQLState()+"). Check constraints, privileges and connectivity; no source values are logged.":"Sync could not complete. Check permissions and configuration, then retry; target checkpoint prevents replay of committed batches.";
        if(message.length()>1900)message=message.substring(0,1900);
        db.update("UPDATE cdc_masked_sync SET status=CASE WHEN status='PAUSED' THEN 'PAUSED' ELSE 'ERROR' END,last_error=?,last_run_at=CURRENT_TIMESTAMP WHERE id=?",message,id);
        db.update("UPDATE cdc_masked_sync_run SET status='FAILED',detail=? WHERE sync_id=? AND status='RUNNING'",message,id);
        audit.log("system","CDC_MASKED_SYNC_FAILED","sync="+id+" "+message);
    }
    static class SyncFailure extends RuntimeException{SyncFailure(Throwable e){super(e);}}
    static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    String write(Object x){try{return json.writeValueAsString(x);}catch(Exception e){throw new IllegalStateException(e);}}
    <T>T read(String value,Class<T> type){try{return json.readValue(value,type);}catch(Exception e){throw ApiException.bad("Invalid saved sync configuration");}}
    <T>T read(String value,TypeReference<T> type){try{return json.readValue(value,type);}catch(Exception e){throw ApiException.bad("Invalid CDC metadata");}}
}
