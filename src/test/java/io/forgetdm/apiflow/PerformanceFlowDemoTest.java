package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.net.URI;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PerformanceFlowDemoTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void completeSixAgentDefinitionHasRealMeasurementAndImmutableVerdict() {
        var catalog=mock(FlowConnectionCatalog.class);
        when(catalog.require(ArchitectureDemoBank.CONNECTION_ID)).thenReturn(new FlowConnectionCatalog.Connection(
                ArchitectureDemoBank.CONNECTION_ID,"Fixture","http://127.0.0.1:18091/banking/v1",null,false,true));
        var d=PerformanceFlowDemoController.definition(json);
        assertEquals(List.of(),new FlowDefinitionValidator(catalog).issues("AGENT",d));
        assertEquals(6,FlowAttachments.agents(d).size());
        var graph=FlowGraphCompiler.compile(d);
        assertEquals("manager",graph.first());
        assertEquals("plan_check",graph.next("safety","next"));
        assertEquals("smoke",graph.next("plan_check","next"));
        assertEquals("planner",graph.next("plan_check","repeat"));
        assertEquals(3,graph.step("plan_check").path("maxIterations").asInt());
        assertEquals("{{steps.safety.summary}}",graph.step("plan_check").path("feedback").asText());
        assertEquals("validator",graph.next("analyst","next"));
        assertEquals("reporter",graph.next("validator","next"));
        assertEquals("{{steps.smoke.passed}}",d.path("output").path("smokePassed").asText());
        var probe=graph.step("smoke");
        assertEquals("/performance-smoke",probe.path("path").asText());
        assertEquals("{{input.profile}}",probe.path("query").path("profile").asText());
        assertEquals("{{steps.safety.approved}}",probe.path("query").path("authorized").asText());
        assertTrue(probe.path("assertions").get(1).path("equals").asBoolean());
        assertFalse(FlowAttachments.hasWrites(d));
        assertTrue(FlowAttachments.agents(d).stream().allMatch(a->a.path("maxIterations").asInt()==1));
    }
    @Test void requiresAdminAndPreservesAnExistingEditedDemo() {
        var bank=mock(ArchitectureDemoBank.class); var flows=mock(FlowStudioService.class); var jdbc=mock(JdbcTemplate.class);
        var installer=new PerformanceFlowDemoController(bank,flows,jdbc,json);
        assertThrows(Exception.class,installer::install);
        verifyNoInteractions(bank,flows,jdbc);
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<String>>any(),any(),any())).thenReturn(List.of("saved"));
        when(flows.get("saved")).thenReturn(Map.of("id","saved","name","User edited"));
        var admin=new AccessPrincipal(1L,"admin","Admin",Set.of(),Set.of("admin.all"));
        var result=AccessContext.callAs(admin,null,installer::install);
        assertEquals(true,result.get("preserved"));
        verify(jdbc).queryForList("SELECT id FROM forge_users WHERE id=? FOR NO KEY UPDATE",1L);
        verify(flows,never()).save(any()); verify(flows,never()).publish(anyString(),anyInt());
    }
    @Test void samplerRejectsAllExternalTargetsBeforeNetworkAccess() {
        for(String uri:List.of("https://example.com/banking/v1","http://localhost:18091/banking/v1","http://127.0.0.1:18091/other","http://user@127.0.0.1:18091/banking/v1"))
            assertThrows(IllegalArgumentException.class,()->PerformanceDemoProbe.run(URI.create(uri),"unused",json));
    }
    @Test void feedbackBindingsCannotReadFutureStepsOrEscapeTheLoopRegion() {
        var catalog=mock(FlowConnectionCatalog.class);
        when(catalog.require(anyString())).thenReturn(new FlowConnectionCatalog.Connection(
                ArchitectureDemoBank.CONNECTION_ID,"Fixture","http://127.0.0.1:18091/banking/v1",null,false,true));
        var validator=new FlowDefinitionValidator(catalog);
        var d=definition();
        ((com.fasterxml.jackson.databind.node.ObjectNode)d.path("steps").get(0).path("input")).put("forbidden","{{loop.feedback}}");
        assertFalse(validator.issues("AGENT",d).isEmpty());
        d=definition();
        ((com.fasterxml.jackson.databind.node.ObjectNode)d.path("steps").get(1).path("input")).put("forbidden","{{steps.safety.summary}}");
        assertFalse(validator.issues("AGENT",d).isEmpty());
        assertThrows(Exception.class,()->FlowBindings.checkAgentReferences(json.getNodeFactory().textNode("{{loop.secret}}"),Set.of(),Set.of(),true));
    }
    private com.fasterxml.jackson.databind.node.ObjectNode definition() { return PerformanceFlowDemoController.definition(json); }
}
