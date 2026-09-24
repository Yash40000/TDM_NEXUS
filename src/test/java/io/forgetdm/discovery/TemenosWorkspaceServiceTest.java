package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.temenos.TemenosDemoDatabase;
import io.forgetdm.core.temenos.TemenosWorkspace;
import io.forgetdm.core.temenos.TemenosWorkspaceJdbc;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemenosWorkspaceServiceTest {
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final DataSourceService sources=mock(DataSourceService.class);
    final ConnectionFactory connections=mock(ConnectionFactory.class);
    final ObjectMapper json=new ObjectMapper();
    final TemenosWorkspaceService service=new TemenosWorkspaceService(jdbc,json,sources,connections,new ForgeProps(),mock(AuditService.class));
    AccessPrincipal actor(String...permissions){return new AccessPrincipal(1L,"tester","Tester",Set.of(),Set.of(permissions));}
    @Test void capabilitiesArePermissionGatedAndDoNotClaimApplicationCertification(){
        AccessContext.callAs(actor(),null,()->{assertThrows(ApiException.class,service::capabilities);return null;});
        AccessContext.callAs(actor("discovery.read"),null,()->{var result=service.capabilities();assertEquals(5,result.get("version"));assertEquals(true,result.get("keyTokenization"));assertEquals(false,result.get("applicationCertified"));assertEquals(true,result.get("targetLoading"));assertEquals(true,result.get("alignedMultivalueRelationships"));assertEquals(true,result.get("frozenStagingRecovery"));assertEquals(true,result.get("cloneLifecycle"));assertEquals(false,result.get("resumableSourceScan"));return null;});
        verifyNoInteractions(jdbc,sources,connections);
    }
    @Test void installRequiresExplicitConfirmationAndWritePermission(){
        AccessContext.callAs(actor("discovery.manage","datasource.read"),null,()->{assertThrows(ApiException.class,()->service.install(new TemenosWorkspaceService.Install(1L,"BANK","FTDM_DEMO_TEST",true)));return null;});
        AccessContext.callAs(actor("admin.all"),null,()->{assertThrows(ApiException.class,()->service.install(new TemenosWorkspaceService.Install(1L,"BANK","FTDM_DEMO_TEST",false)));return null;});
        verifyNoInteractions(sources,connections,jdbc);
    }
    @Test void sourceOnlyConnectionCannotBeUsedForInstall(){
        when(sources.getTargetCapable(1L)).thenThrow(ApiException.forbidden("Source-only connection"));
        AccessContext.callAs(actor("admin.all"),null,()->{assertThrows(ApiException.class,()->service.install(new TemenosWorkspaceService.Install(1L,"BANK","FTDM_DEMO_TEST",true)));return null;});verifyNoInteractions(connections,jdbc);
    }
    @Test void saveRequiresReviewBeforeMetadataAccess(){
        AccessContext.callAs(actor("admin.all"),null,()->{assertThrows(ApiException.class,()->service.save(new TemenosWorkspaceService.Save(TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_TEST",true),false)));return null;});verifyNoInteractions(sources,connections,jdbc);
    }
    @Test void runChecksPermissionBeforeReadingStoredDefinitions(){
        AccessContext.callAs(actor("discovery.manage","datasource.read"),null,()->{assertThrows(ApiException.class,()->service.run("other"));return null;});verifyNoInteractions(jdbc,sources,connections);
    }
    @Test void runIsOwnerScopedAndRechecksSourceAccess() throws Exception {
        String sql="SELECT definition_json FROM temenos_xml_workspace WHERE id=? AND owner_user_id=?";
        when(jdbc.queryForList(sql,"owned",1L)).thenReturn(List.of(Map.of("definition_json",json.writeValueAsString(TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_TEST",true)))));
        when(sources.getSourceCapable(1L)).thenThrow(ApiException.forbidden("Access revoked"));
        AccessContext.callAs(actor("admin.all"),null,()->{assertThrows(ApiException.class,()->service.run("owned"));return null;});verify(sources).getSourceCapable(1L);verifyNoInteractions(connections);
    }
    @Test void unknownWorkspaceDoesNotOpenAnySource(){
        AccessContext.callAs(actor("admin.all"),null,()->{assertThrows(ApiException.class,()->service.run("unknown"));return null;});verifyNoInteractions(sources,connections);
    }
    @Test void savedDefinitionIsImmutableOwnerScopedAndDriftBlocksRun() throws Exception {
        var database=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:xml_workspace;DB_CLOSE_DELAY=-1","sa","");
        var store=new JdbcTemplate(database);
        store.execute("CREATE TABLE temenos_xml_workspace(id VARCHAR(36) PRIMARY KEY,owner_user_id BIGINT,name VARCHAR(120),definition_json TEXT,created_at TIMESTAMP WITH TIME ZONE)");
        var runtime=new TemenosWorkspaceService(store,json,sources,connections,new ForgeProps(),mock(AuditService.class));
        var connection=mock(java.sql.Connection.class);var ds=new DataSourceEntity();ds.setId(1L);
        when(sources.getSourceCapable(1L)).thenReturn(ds);when(connections.open(ds)).thenReturn(connection);
        var raw=TemenosDemoDatabase.definition(1L,"BANK","FTDM_DEMO_TEST",true);
        var mapped=raw.tables().stream().map(t->new TemenosWorkspace.Table(t.name(),t.schema(),t.physical(),t.key(),t.payload(),t.view(),"current",t.fields())).toList();
        var definition=new TemenosWorkspace.Definition(raw.name(),1L,mapped,raw.relationships(),raw.root(),raw.filterField(),raw.operator(),raw.value(),1);
        try(var adapter=mockStatic(TemenosWorkspaceJdbc.class)) {
            adapter.when(()->TemenosWorkspaceJdbc.inspect(eq(connection),any())).thenReturn(new TemenosWorkspaceJdbc.Inspection("current",List.of(),List.of(),List.of()));
            adapter.when(()->TemenosWorkspaceJdbc.engine(connection)).thenReturn("ORACLE");
            adapter.when(()->TemenosWorkspaceJdbc.read(connection,definition)).thenReturn(TemenosDemoDatabase.records());
            AccessContext.callAs(actor("admin.all"),null,()->{
                var first=runtime.save(new TemenosWorkspaceService.Save(definition,true));
                var second=runtime.save(new TemenosWorkspaceService.Save(definition,true));assertNotEquals(first.id(),second.id());assertEquals(2,runtime.list().size());
                var result=runtime.run(first.id());assertEquals(5,result.records().size());assertFalse(result.sourceModified());
                adapter.when(()->TemenosWorkspaceJdbc.inspect(eq(connection),any())).thenReturn(new TemenosWorkspaceJdbc.Inspection("changed",List.of(),List.of(),List.of()));
                assertThrows(ApiException.class,()->runtime.run(first.id()));
                AccessContext.callAs(new AccessPrincipal(2L,"other","Other",Set.of(),Set.of("admin.all")),null,()->{assertTrue(runtime.list().isEmpty());assertThrows(ApiException.class,()->runtime.run(first.id()));return null;});
                return null;
            });
        }
        verify(connection,atLeastOnce()).rollback();verify(connection,never()).commit();
        assertEquals(2,store.queryForObject("SELECT COUNT(*) FROM temenos_xml_workspace",Integer.class));
    }
}
