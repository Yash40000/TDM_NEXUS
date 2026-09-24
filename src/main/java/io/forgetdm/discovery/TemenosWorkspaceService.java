package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.*;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import io.forgetdm.audit.AuditService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;

@Service
public class TemenosWorkspaceService {
    public record Save(TemenosWorkspace.Definition definition,boolean reviewed) {}
    public record Install(Long dataSourceId,String schema,String prefix,boolean confirmed) {}
    public record Inspect(Long dataSourceId,TemenosWorkspace.Table table) {}
    public record Saved(String id,TemenosWorkspace.Definition definition,String createdAt) {}
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final DataSourceService sources;private final ConnectionFactory connections;private final ForgeProps props;private final AuditService audit;
    private final Semaphore capacity=new Semaphore(1);
    public TemenosWorkspaceService(JdbcTemplate jdbc,ObjectMapper json,DataSourceService sources,ConnectionFactory connections,ForgeProps props,AuditService audit){this.jdbc=jdbc;this.json=json;this.sources=sources;this.connections=connections;this.props=props;this.audit=audit;}
    private AccessPrincipal caller(String permission){var actor=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));if(!actor.hasPermission(permission))throw ApiException.forbidden("Permission required: "+permission);return actor;}
    private void enter(){if(!capacity.tryAcquire())throw ApiException.conflict("Connected XML workspace is busy; retry shortly");}
    public Map<String,Object> capabilities(){
        caller("discovery.read");
        return Map.ofEntries(Map.entry("version",5),Map.entry("keyTokenization",true),Map.entry("streamedSubsetScan",true),
                Map.entry("typedCriteria",true),Map.entry("targetLoading",true),Map.entry("durableMaskedSnapshots",true),
                Map.entry("advancedRelationships",true),Map.entry("alignedMultivalueRelationships",true),Map.entry("frozenStagingRecovery",true),
                Map.entry("cloneLifecycle",true),Map.entry("resumableSourceScan",false),Map.entry("applicationCertified",false));
    }
    public Object inspect(Inspect request){caller("discovery.manage");caller("datasource.read");if(request==null||request.table()==null||request.dataSourceId()==null)throw ApiException.bad("Source and table required");var ds=sources.getSourceCapable(request.dataSourceId());enter();try(var c=connections.open(ds)){return TemenosWorkspaceJdbc.inspect(c,request.table());}catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());}catch(Exception e){throw ApiException.bad("Table/view inspection failed; check source access and identifiers");}finally{capacity.release();}}
    public Object install(Install request){var actor=caller("discovery.manage");caller("datasource.manage");if(request==null||!request.confirmed()||request.dataSourceId()==null)throw ApiException.bad("Explicit demo installation confirmation required");var ds=sources.getTargetCapable(request.dataSourceId());sources.getSourceCapable(request.dataSourceId());enter();
        try(var c=connections.open(ds)){var result=TemenosDemoDatabase.install(c,ds.getId(),request.schema(),request.prefix());audit.log(actor.username(),"TEMENOS_DEMO_INSTALLED","source="+ds.getId()+"; prefix="+request.prefix()+"; fictional records only");return result;}
        catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());}catch(Exception e){throw ApiException.bad("Demo installation failed. Oracle DDL may have left partial demo objects; nothing was dropped. Inspect the chosen prefix before retrying with a new prefix.");}finally{capacity.release();}}
    public List<Saved> list(){var actor=caller("discovery.read");return jdbc.query("SELECT id,definition_json,created_at FROM temenos_xml_workspace WHERE owner_user_id=? ORDER BY created_at DESC LIMIT 100",(r,n)->new Saved(r.getString(1),decode(r.getString(2)),r.getString(3)),actor.userId());}
    private TemenosWorkspace.Definition decode(String value){try{return json.readValue(value,TemenosWorkspace.Definition.class);}catch(Exception e){throw ApiException.bad("Stored workspace definition could not be read");}}
    private TemenosWorkspace.Definition validate(TemenosWorkspace.Definition d){try{return TemenosWorkspace.validate(d);}catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());}}
    public Saved save(Save request){var actor=caller("discovery.manage");caller("datasource.read");if(request==null||!request.reviewed())throw ApiException.bad("Review the mappings and declared relationships before saving");var d=validate(request.definition());var ds=sources.getSourceCapable(d.dataSourceId());enter();
        try(var c=connections.open(ds)){
            checkFingerprints(c,d);String id=UUID.randomUUID().toString();var now=Instant.now();jdbc.update("INSERT INTO temenos_xml_workspace(id,owner_user_id,name,definition_json,created_at) VALUES(?,?,?,?,?)",id,actor.userId(),d.name(),json.writeValueAsString(d),Timestamp.from(now));audit.log(actor.username(),"TEMENOS_WORKSPACE_REVIEWED","workspace="+id+"; tables="+d.tables().size()+"; immutable definition; no source writes");return new Saved(id,d,now.toString());
        }catch(ApiException e){throw e;}catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());}catch(Exception e){throw ApiException.bad("Workspace could not be validated/saved; verify metadata access");}finally{capacity.release();}}
    private void checkFingerprints(Connection c,TemenosWorkspace.Definition d)throws Exception {for(var t:d.tables()){var current=TemenosWorkspaceJdbc.inspect(c,t);if(t.fingerprint()==null||!t.fingerprint().equals(current.fingerprint()))throw ApiException.conflict("Metadata/view definition changed or was not inspected for "+t.name()+". Inspect and review again.");}}
    public TemenosWorkspace.Result run(String id){var actor=caller("provision.run");caller("discovery.manage");caller("datasource.read");var rows=jdbc.queryForList("SELECT definition_json FROM temenos_xml_workspace WHERE id=? AND owner_user_id=?",id,actor.userId());if(rows.isEmpty())throw ApiException.notFound("Workspace not found");var d=validate(decode((String)rows.get(0).get("definition_json")));var ds=sources.getSourceCapable(d.dataSourceId());enter();
        try(var c=connections.open(ds)){
            String kind=TemenosWorkspaceJdbc.engine(c);c.setTransactionIsolation(kind.equals("ORACLE")?Connection.TRANSACTION_SERIALIZABLE:Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            try{checkFingerprints(c,d);var data=TemenosWorkspaceJdbc.read(c,d);var result=TemenosWorkspace.execute(d,data,new MaskingEngine(props.getMaskingSecret()));checkFingerprints(c,d);c.rollback();audit.log(actor.username(),"TEMENOS_XML_EXPORTED","workspace="+id+"; rows="+result.records().size()+"; declared RI checked; no source writes");return result;}finally{c.rollback();}
        }catch(ApiException e){throw e;}catch(IllegalArgumentException e){throw ApiException.bad(e.getMessage());}catch(Exception e){throw ApiException.bad("Connected extraction failed; no source records were modified. Check profile, access and payload compatibility.");}finally{capacity.release();}}
}
