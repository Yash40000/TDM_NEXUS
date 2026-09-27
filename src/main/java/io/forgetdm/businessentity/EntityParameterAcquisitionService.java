package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.util.*;

/** Explicit bounded source acquisition. Dropdown/count requests never invoke this worker. */
@Service
public class EntityParameterAcquisitionService {
    public record Request(Long policyId,Integer limit,Boolean confirmSourceRead) {}
    private final BusinessEntityService entities;private final BusinessEntityCapsuleService capsules;
    private final EntityParameterIndexService index;private final DataSourceService sources;
    private final ConnectionFactory connections;private final GovernedReferenceGuard references;
    private final AccessControlService access;private final JdbcTemplate jdbc;
    public EntityParameterAcquisitionService(BusinessEntityService entities,BusinessEntityCapsuleService capsules,EntityParameterIndexService index,
                                             DataSourceService sources,ConnectionFactory connections,GovernedReferenceGuard references,AccessControlService access,JdbcTemplate jdbc) {
        this.entities=entities;this.capsules=capsules;this.index=index;this.sources=sources;this.connections=connections;this.references=references;this.access=access;this.jdbc=jdbc;
    }
    private AccessPrincipal caller(){var p=AccessContext.current().orElseThrow(()->ApiException.forbidden("Sign in first"));if(!p.hasPermission("datascope.manage"))throw ApiException.forbidden("Capture requires datascope.manage");return p;}
    public List<Map<String,Object>> history(Long entity){entities.getDetail(entity);return jdbc.queryForList("SELECT * FROM be_parameter_acquisitions WHERE entity_id=? AND requested_by=? ORDER BY created_at DESC LIMIT 100",entity,caller().userId());}
    public Map<String,Object> submit(Long entity,Request request) {
        var p=caller();entities.getDetail(entity);
        if(request==null || !Boolean.TRUE.equals(request.confirmSourceRead()) || request.policyId()==null || request.limit()==null || request.limit()<1 || request.limit()>5000)
            throw ApiException.bad("Choose a masking policy and a limit of 1 to 5000, and explicitly confirm reading the source");
        references.policy(request.policyId());
        if(index.fields(entity).isEmpty())throw ApiException.bad("Configure reviewed non-PII parameters before acquisition");
        root(entity); // Reject ambiguous roots before a job is queued.
        String id=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO be_parameter_acquisitions(id,entity_id,requested_by,status,policy_id,entity_limit) VALUES (?,?,?,'QUEUED',?,?)",id,entity,p.userId(),request.policyId(),request.limit());
        return Map.of("id",id,"status","QUEUED");
    }
    private BusinessEntityMemberEntity root(Long entity) {
        var detail=entities.getDetail(entity);var roots=detail.members().stream().filter(m->Objects.equals(m.getTableName(),detail.entity().getRootTable())).toList();
        if(roots.size()!=1)throw ApiException.bad("Select an unambiguous root table before source acquisition");
        var root=roots.get(0);
        if(root.getKeyColumns()==null || root.getKeyColumns().isBlank())throw ApiException.bad("Configure root key columns before source acquisition");
        return root;
    }
    @Scheduled(fixedDelayString="${scenara.tasks.index-acquire-poll-ms:5000}")
    public void tick() {
        for(var job:jdbc.queryForList("SELECT * FROM be_parameter_acquisitions WHERE status='QUEUED' ORDER BY created_at LIMIT 1")) {
            String id=(String)job.get("id");
            if(jdbc.update("UPDATE be_parameter_acquisitions SET status='RUNNING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='QUEUED'",id)!=1)continue;
            try {AccessContext.callAs(access.principal(((Number)job.get("requested_by")).longValue()),null,()->{try{acquire(job);return null;}catch(java.sql.SQLException e){throw new IllegalStateException(e);}});}
            catch(Exception failure){jdbc.update("UPDATE be_parameter_acquisitions SET status=CASE WHEN captured_count>0 THEN 'PARTIAL' ELSE 'FAILED' END,message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",failure instanceof ApiException?failure.getMessage():"Source capture failed; inspect server diagnostics. Completed capsules remain recorded.",id);}
        }
    }
    void acquire(Map<String,Object> job) throws java.sql.SQLException {
        caller();String id=(String)job.get("id");Long entity=((Number)job.get("entity_id")).longValue(),policy=((Number)job.get("policy_id")).longValue();int limit=((Number)job.get("entity_limit")).intValue();
        references.policy(policy);var root=root(entity);List<String> keys=Arrays.stream(root.getKeyColumns().split(",")).map(String::trim).toList();
        List<Map<String,Object>> selected=new ArrayList<>();
        try(var c=connections.open(sources.get(root.getDataSourceId()))) {
            connections.configureBulkRead(c,Math.min(limit,500));
            String quote=c.getMetaData().getIdentifierQuoteString().trim();
            String columns=String.join(",",keys.stream().map(k->identifier(k,quote)).toList());
            String table=identifier(root.getSchemaName(),quote)+"."+identifier(root.getTableName(),quote);
            // Metadata-owned names only; no caller-provided SQL or filter. JDBC bounds returned keys.
            try(var s=c.createStatement()){s.setMaxRows(limit);s.setQueryTimeout(60);try(var r=s.executeQuery("SELECT "+columns+" FROM "+table+" ORDER BY "+columns)) {
                while(r.next()){Map<String,Object> key=new LinkedHashMap<>();for(int n=0;n<keys.size();n++)key.put(keys.get(n),r.getObject(n+1));selected.add(key);}
            }}
            c.rollback();
        }
        for(var key:selected) {
            caller();entities.getDetail(entity);references.policy(policy); // Effective revocation between captures.
            var captured=capsules.materialize(entity,new BusinessEntityCapsuleService.MaterializeRequest(key,policy,"Explicit business index acquisition "+id,"MANUAL",60));
            index.changed(new EntityParameterIndexService.CapsuleChanged(captured.instance().getId()));
            jdbc.update("UPDATE be_parameter_acquisitions SET captured_count=captured_count+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",id);
        }
        jdbc.update("UPDATE be_parameter_acquisitions SET status='COMPLETED',message='Bounded source capture completed; counts cover only successfully captured, fresh entities.',updated_at=CURRENT_TIMESTAMP WHERE id=?",id);
    }
    static String identifier(String name,String quote){if(name==null || !name.matches("[A-Za-z_][A-Za-z0-9_$#]*"))throw ApiException.bad("Source capture needs simple explicit schema/table/key names");return quote+name+quote;}
}
