package io.forgetdm.environment;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Compare server-reported identities, not datasource aliases, before permitting an unmanaged write. */
@Service
public class ManagedTargetIdentityService {
    private final DataSourceRepository sources;private final ConnectionFactory connections;private final JdbcTemplate jdbc;
    public ManagedTargetIdentityService(DataSourceRepository sources,ConnectionFactory connections,JdbcTemplate jdbc){this.sources=sources;this.connections=connections;this.jdbc=jdbc;}
    public boolean managed(Long target) {
        var ids=jdbc.queryForList("SELECT DISTINCT data_source_id FROM tdm_environment_connections",Long.class);
        if(ids.contains(target))return true;
        if(ids.isEmpty())return false;
        var actual=sources.findById(target).orElseThrow(()->ApiException.bad("Target connection no longer exists"));
        var candidates=sources.findAllById(ids).stream().filter(ds->SqlDialect.of(ds)==SqlDialect.of(actual)).toList();
        if(candidates.isEmpty())return false;
        String identity=identity(actual);
        for(var registered:candidates)if(identity.equals(identity(registered)))return true;
        return false;
    }
    String identity(DataSourceEntity ds) {
        if(SqlDialect.of(ds)==SqlDialect.H2)return Objects.toString(ds.getJdbcUrl()).split(";",2)[0];
        String query=switch(SqlDialect.of(ds)) {
            // Cluster identity is stable across DNS/IP aliases; listener address is not.
            // If the login cannot read this identity, the caller must choose a registered route.
            case POSTGRES -> "SELECT current_database(), system_identifier::text FROM pg_control_system()";
            case ORACLE -> "SELECT SYS_CONTEXT('USERENV','DB_UNIQUE_NAME'), SYS_CONTEXT('USERENV','CON_NAME') FROM dual";
            case SQLSERVER -> "SELECT CONVERT(varchar(256),SERVERPROPERTY('MachineName')),CONVERT(varchar(256),SERVERPROPERTY('InstanceName')),DB_NAME()";
            case MYSQL -> "SELECT @@server_uuid,DATABASE()";
            default -> throw ApiException.conflict("Cannot establish physical target identity for this engine. Register and choose an explicit environment instead of using an unmanaged alias.");
        };
        try(var c=connections.openPooled(ds);var s=c.createStatement()) {
            s.setQueryTimeout(8);
            try(var r=s.executeQuery(query)) {
                if(!r.next())throw new IllegalStateException();
                List<String> parts=new ArrayList<>();for(int i=1;i<=r.getMetaData().getColumnCount();i++)parts.add(Objects.toString(r.getObject(i),""));
                if(parts.get(0).isBlank())throw new IllegalStateException();
                return SqlDialect.of(ds)+":"+String.join("\u0000",parts);
            }
        }catch(Exception unavailable){throw ApiException.conflict("Cannot verify physical target isolation while a registered environment database is unavailable. Choose an explicit registered environment route.");}
    }
}
