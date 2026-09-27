package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.*;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.mapping.*;
import io.forgetdm.security.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.regex.Pattern;

/** Frozen mapping/SQL pipeline steps, bounded transactional inserts and durable per-step evidence. */
@Service
public class TaskPipelineService {
    public record Step(String label,Long dataSourceId,String schema,String sql,String onError) {}
    private final WorkflowService workflows;private final MappingService mappings;
    private final DataSourceService sources;private final ConnectionFactory connections;
    private final EnvironmentService environments;private final AccessControlService access;private final JdbcTemplate jdbc;
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private static final String IDENT="(?:[A-Za-z_][A-Za-z0-9_$#]*|\"[A-Za-z_][A-Za-z0-9_$#]*\")";
    private static final Pattern INSERT=Pattern.compile("(?is)^\\s*INSERT\\s+INTO\\s+("+IDENT+")\\s*\\.\\s*("+IDENT+")\\s*(?:\\(|SELECT\\b|VALUES\\b).*" );
    public TaskPipelineService(WorkflowService workflows,MappingService mappings,DataSourceService sources,ConnectionFactory connections,
                               EnvironmentService environments,AccessControlService access,JdbcTemplate jdbc) {
        this.workflows=workflows;this.mappings=mappings;this.sources=sources;this.connections=connections;this.environments=environments;this.access=access;this.jdbc=jdbc;
    }
    private void permission(){if(!AccessContext.current().orElseThrow().hasPermission("mapping.run"))throw ApiException.forbidden("Global mapping.run permission is required");}
    public List<Step> freeze(Long workflow,Long environment,int limit) {
        permission();var saved=workflows.get(workflow);var steps=read(saved.getStepsJson());
        if(!steps.isArray() || steps.isEmpty() || steps.size()>50)throw ApiException.bad("A pipeline needs 1 to 50 steps");
        List<Step> result=new ArrayList<>();
        for(var step:steps) {
            String label=step.path("label").asText("Step "+(result.size()+1));
            String onError=step.path("onError").asText("STOP").toUpperCase(Locale.ROOT);
            if(!Set.of("STOP","CONTINUE").contains(onError))throw ApiException.bad("Unknown pipeline failure policy");
            if("SQL".equalsIgnoreCase(step.path("type").asText()))result.add(checked(label,step.path("dataSourceId").longValue(),step.path("sql").asText(),onError,environment,limit));
            else if("MAPPING".equalsIgnoreCase(step.path("type").asText())) {
                var spec=read(mappings.get(step.path("mappingId").longValue()).getSpecJson());
                if(!spec.path("target").path("dsId").isIntegralNumber() || !spec.path("loadStatements").isArray() || spec.path("loadStatements").isEmpty())throw ApiException.bad("Save the mapping with its target and load statements first");
                for(var sql:spec.path("loadStatements"))result.add(checked(label,spec.path("target").path("dsId").longValue(),sql.asText(),onError,environment,limit));
            } else throw ApiException.bad("Pipeline steps must be SQL or MAPPING");
        }
        if(result.size()>100)throw ApiException.bad("At most 100 insert statements per pipeline");
        return result;
    }
    static String insertSchema(String sql) {
        if(sql==null || sql.length()>100000 || sql.contains(";") || sql.contains("--") || sql.contains("/*") || sql.contains("$$"))throw ApiException.bad("Task pipelines require a single bounded INSERT, without comments or multiple statements");
        var matcher=INSERT.matcher(sql);if(!matcher.matches())throw ApiException.bad("Use INSERT INTO schema.table. DDL/CTAS cannot participate in rollback-safe task quotas; prepare the table separately.");
        String tokens=sql.substring(matcher.end(2)).replaceAll("'(?:''|[^'])*'","''");
        if(tokens.stripLeading().startsWith("(")) {
            int end=tokens.indexOf(')');
            if(end<0 || !tokens.substring(0,end+1).matches("(?is)\\s*\\(\\s*"+IDENT+"(?:\\s*,\\s*"+IDENT+")*\\s*\\)"))throw ApiException.bad("Use plain target column identifiers");
            tokens=tokens.substring(end+1);
        }
        if(Pattern.compile("(?i)\\b(INSERT|UPDATE|DELETE|MERGE|CREATE|ALTER|DROP|TRUNCATE|CALL|EXEC|EXECUTE|COPY|RETURNING|INTO|WITH)\\b").matcher(tokens).find())throw ApiException.bad("Only a single INSERT SELECT or INSERT VALUES is allowed");
        // No user-defined function calls: their side effects cannot be bounded by inserted row counts.
        var calls=Pattern.compile("(?i)([A-Za-z_][A-Za-z0-9_$#]*)\\s*\\(").matcher(tokens);
        while(calls.find())if(!Set.of("VALUES","IN","CAST","COALESCE","NULLIF","COUNT","SUM","MIN","MAX","AVG","ROUND","UPPER","LOWER","TRIM","SUBSTRING","VARCHAR","NUMERIC","DECIMAL").contains(calls.group(1).toUpperCase(Locale.ROOT)))throw ApiException.bad("Pipeline function is not in the side-effect-free allowlist: "+calls.group(1));
        if(Pattern.compile("(?i)\\.\\s*\\\"?[A-Za-z_][A-Za-z0-9_$#]*\\\"?\\s*\\(").matcher(tokens).find())throw ApiException.bad("Schema-qualified function calls are not allowed in bounded pipelines");
        if(Pattern.compile("\"[^\"]+\"\\s*\\(").matcher(tokens).find() || tokens.contains("::"))throw ApiException.bad("Quoted functions and custom cast syntax are not supported in bounded pipelines");
        return matcher.group(1).replace("\"","");
    }
    private Step checked(String label,Long ds,String sql,String policy,Long env,int limit) {
        String schema=insertSchema(sql);var source=sources.getTargetCapable(ds);
        if(!Set.of(SqlDialect.POSTGRES,SqlDialect.H2).contains(SqlDialect.of(source)))throw ApiException.bad("Quota-safe task pipelines currently require PostgreSQL or H2 transactional targets");
        environments.guardTargets(env,EnvironmentService.Action.LOAD,limit,null,List.of(new EnvironmentService.Route("pipeline",ds,schema)));
        return new Step(label,ds,schema,sql,policy);
    }
    public Map<String,Object> submit(Long workflow,Long env,int limit,String runId,List<Step> frozen) {
        permission();workflows.get(workflow);var e=environments.authorize(env,EnvironmentService.Action.LOAD,limit,null);
        for(var step:frozen)checked(step.label(),step.dataSourceId(),step.sql(),step.onError(),env,limit);
        jdbc.update("INSERT INTO tdm_pipeline_runs(id,workflow_id,owner_user_id,environment_id,environment_revision,row_limit,status,steps_json,result_json) VALUES (?,?,?,?,?,?,'QUEUED',?,'[]')",runId,workflow,AccessContext.current().orElseThrow().userId(),env,e.revision(),limit,write(frozen));
        return Map.of("id",runId,"status","QUEUED");
    }
    public Map<String,Object> status(String runId) {
        permission();var row=jdbc.queryForMap("SELECT * FROM tdm_pipeline_runs WHERE id=?",runId);
        if(!Objects.equals(UnifiedTaskService.number(row.get("owner_user_id")),AccessContext.current().orElseThrow().userId()))throw ApiException.forbidden("Pipeline run belongs to another user");
        workflows.get(UnifiedTaskService.number(row.get("workflow_id")));environments.get(UnifiedTaskService.number(row.get("environment_id")));
        // A worker reports at least once per bounded (60s) statement. Do not replay an abandoned claim.
        if("RUNNING".equals(row.get("status")) && jdbc.update("UPDATE tdm_pipeline_runs SET status='UNCERTAIN',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='RUNNING' AND updated_at<?",runId,java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(300)))==1)row.put("status","UNCERTAIN");
        return Map.of("id",runId,"status",row.get("status"),"steps",read(row.get("result_json").toString()));
    }
    @Scheduled(fixedDelayString="${scenara.tasks.pipeline-poll-ms:3000}")
    public void tick() {
        for(var row:jdbc.queryForList("SELECT * FROM tdm_pipeline_runs WHERE status='QUEUED' ORDER BY created_at LIMIT 2")) {
            String id=(String)row.get("id");
            if(jdbc.update("UPDATE tdm_pipeline_runs SET status='RUNNING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='QUEUED'",id)!=1)continue;
            try {AccessContext.callAs(access.principal(UnifiedTaskService.number(row.get("owner_user_id"))),null,()->{execute(row);return null;});}
            catch(Exception denied){jdbc.update("UPDATE tdm_pipeline_runs SET status='UNCERTAIN',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='RUNNING'",id);}
        }
    }
    void execute(Map<String,Object> row) {
        permission();String id=(String)row.get("id");Long env=UnifiedTaskService.number(row.get("environment_id"));int limit=((Number)row.get("row_limit")).intValue();
        workflows.get(UnifiedTaskService.number(row.get("workflow_id")));
        if(environments.authorize(env,EnvironmentService.Action.LOAD,limit,null).revision()!=((Number)row.get("environment_revision")).intValue())throw ApiException.conflict("Environment changed before pipeline execution");
        List<Map<String,Object>> evidence=new ArrayList<>();long committed=0;boolean failed=false;
        for(var n:read(row.get("steps_json").toString())) {
            var step=json.convertValue(n,Step.class);var state=new LinkedHashMap<String,Object>();state.put("label",step.label());state.put("status","RUNNING");evidence.add(state);persist(id,"RUNNING",evidence);
            boolean commitAttempted=false,committedStep=false;
            try {
                checked(step.label(),step.dataSourceId(),step.sql(),step.onError(),env,limit);
                try(var c=connections.open(sources.getTargetCapable(step.dataSourceId()))) {
                    c.setAutoCommit(false);
                    try {
                        // Triggers/rules can mutate outside the declared footprint. Refuse such destinations.
                        String table=INSERT.matcher(step.sql()).replaceFirst("$2").replace("\"","");
                        if(SqlDialect.fromConnection(c)==SqlDialect.POSTGRES) {
                            try(var s=c.createStatement()){s.execute("SET LOCAL search_path TO pg_catalog");}
                            try(var p=c.prepareStatement("SELECT r.relkind, r.relhasrules FROM pg_class r JOIN pg_namespace s ON s.oid=r.relnamespace WHERE s.nspname=? AND r.relname=?")) {
                                p.setString(1,step.schema());p.setString(2,table);
                                try(var r=p.executeQuery()){if(!r.next() || !"r".equals(r.getString(1)) || r.getBoolean(2))throw ApiException.bad("Bounded pipelines require an ordinary table without rewrite rules or partitions");}
                            }
                        }
                        String triggerSql=SqlDialect.fromConnection(c)==SqlDialect.POSTGRES?
                            "SELECT COUNT(*) FROM pg_trigger t JOIN pg_class r ON r.oid=t.tgrelid JOIN pg_namespace s ON s.oid=r.relnamespace WHERE NOT t.tgisinternal AND s.nspname=? AND r.relname=?":
                            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TRIGGERS WHERE EVENT_OBJECT_SCHEMA=? AND EVENT_OBJECT_TABLE=?";
                        try(var p=c.prepareStatement(triggerSql)){p.setString(1,step.schema());p.setString(2,table);try(var r=p.executeQuery()){r.next();if(r.getLong(1)>0)throw ApiException.bad("Pipeline targets with triggers need a reviewed dedicated engine");}}
                        long rows;try(var statement=c.createStatement()){statement.setQueryTimeout(60);rows=statement.executeLargeUpdate(step.sql());}
                        if(rows<0 || committed+rows>limit)throw ApiException.bad("Pipeline row limit exceeded; current transaction rolled back");
                        commitAttempted=true;c.commit();committedStep=true;committed+=rows;state.put("rows",rows);state.put("status","COMPLETED");
                    }catch(Exception error){if(!commitAttempted)c.rollback();throw error;}
                }
            }catch(Exception error) {
                failed=true;state.put("status",committedStep?"COMMITTED":commitAttempted?"UNCERTAIN":"FAILED");state.put("message",error instanceof ApiException?error.getMessage():"Database step failed; inspect server diagnostics");
                if(commitAttempted){persist(id,committedStep?"COMMITTED":"UNCERTAIN",evidence);return;}
                if(!"CONTINUE".equals(step.onError()))break;
            }
            persist(id,"RUNNING",evidence);
        }
        persist(id,failed?(committed>0?"PARTIAL":"FAILED"):"COMPLETED",evidence);
    }
    private void persist(String id,String status,Object evidence){jdbc.update("UPDATE tdm_pipeline_runs SET status=?,result_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",status,write(evidence),id);}
    private JsonNode read(String text){try{return json.readTree(text);}catch(Exception invalid){throw ApiException.bad("Invalid pipeline definition");}}
    private String write(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalStateException(invalid);}}
}
