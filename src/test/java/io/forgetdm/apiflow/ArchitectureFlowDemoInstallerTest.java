package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ArchitectureFlowDemoInstallerTest {
    final ObjectMapper json=new ObjectMapper();
    final ArchitectureDemoBank bank=mock(ArchitectureDemoBank.class);
    final DataSourceService sources=mock(DataSourceService.class);
    final EntityArchitectureService architectures=mock(EntityArchitectureService.class);
    final FlowStudioService flows=mock(FlowStudioService.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final FlowDemoInstaller templates=new FlowDemoInstaller(flows,mock(BankingDemoApi.class),jdbc,json);
    final ArchitectureFlowDemoInstaller installer=new ArchitectureFlowDemoInstaller(bank,sources,architectures,flows,templates,jdbc,json);
    final AccessPrincipal admin=new AccessPrincipal(1L,"admin","Admin",Set.of(),Set.of("admin.all"));

    @Test void requiresAdministratorBeforeTouchingInfrastructure() {
        assertThrows(Exception.class,installer::install);
        var designer=new AccessPrincipal(2L,"designer","Designer",Set.of(),Set.of("datascope.manage"));
        assertThrows(Exception.class,()->AccessContext.callAs(designer,null,installer::install));
        verifyNoInteractions(bank,sources,architectures,flows,jdbc);
    }

    @Test void installsRealLinkedValidatedFlowsAndKeepsEditedObjectsOnRepeat() {
        when(bank.jdbcUrl()).thenReturn("jdbc:h2:mem:demo");
        var source=new DataSourceEntity(); source.setId(7L); source.setName("Architecture API bank - demo 1");
        source.setJdbcUrl(bank.jdbcUrl()); source.setUsername(ArchitectureDemoBank.READER);
        when(sources.list()).thenReturn(List.of(),List.of(source));
        when(sources.create(any())).thenAnswer(call->{
            DataSourceEntity created=call.getArgument(0); assertEquals("SOURCE",created.getRole());
            assertEquals("PRIVATE",created.getVisibility()); return source;
        });
        var entity=mock(EntityArchitectureService.WorkspaceResponse.class);
        when(entity.entityId()).thenReturn(42L); when(entity.publishedVersionNo()).thenReturn(2);
        when(entity.name()).thenReturn("API Banking - Customer Account Card - demo 1");
        var summary=mock(EntityArchitectureService.ArchitectureSummary.class);
        when(summary.name()).thenReturn("API Banking - Customer Account Card - demo 1"); when(summary.entityId()).thenReturn(42L);
        when(architectures.listArchitectures()).thenReturn(List.of(),List.of(summary));
        when(architectures.createDraft(any())).thenReturn(entity);
        when(architectures.publish(eq(42L),any())).thenReturn(entity);
        when(architectures.getWorkspace(42L)).thenReturn(entity);
        var catalog=mock(FlowConnectionCatalog.class);
        when(catalog.require(ArchitectureDemoBank.CONNECTION_ID)).thenReturn(new FlowConnectionCatalog.Connection(
                ArchitectureDemoBank.CONNECTION_ID,"Demo","http://127.0.0.1:18091/banking/v1",null,false,true));
        var validator=new FlowDefinitionValidator(catalog);
        when(flows.save(any())).thenAnswer(call->{
            FlowStudioService.SaveRequest request=call.getArgument(0);
            assertEquals(42L,request.entityId());
            assertTrue(validator.issues(request.kind(),request.definition()).isEmpty(),validator.issues(request.kind(),request.definition()).toString());
            assertTrue(request.definition().path("graph").path("edges").size()>1);
            return Map.of("id",request.kind(),"version",1);
        });
        when(flows.publish(anyString(),eq(1))).thenAnswer(call->Map.of("id",call.getArgument(0),"status","PUBLISHED"));
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<String>>any(),any(),any()))
                .thenReturn(List.of(),List.of(),List.of("GENERATE"),List.of("MINE"));
        when(flows.get(anyString())).thenAnswer(call->Map.of("id",call.getArgument(0),"status","DRAFT","name","User edited"));
        var first=AccessContext.callAs(admin,null,installer::install);
        assertEquals(42L,first.get("entityId"));
        var again=AccessContext.callAs(admin,null,installer::install);
        assertTrue(again.get("flows").toString().contains("User edited"));
        verify(sources,times(1)).create(any()); verify(architectures,times(1)).createDraft(any());
        verify(flows,times(2)).save(any()); verify(flows,times(2)).publish(anyString(),anyInt());
    }
}
