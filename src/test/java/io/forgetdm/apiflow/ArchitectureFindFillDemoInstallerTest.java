package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArchitectureFindFillDemoInstallerTest {
    @Test
    void publishedAdjustmentTemplateBindsEnvironmentAndRootToOneWrite() {
        var catalog = mock(FlowConnectionCatalog.class);
        when(catalog.require(ArchitectureDemoBank.CONNECTION_ID)).thenReturn(
                new FlowConnectionCatalog.Connection(ArchitectureDemoBank.CONNECTION_ID, "Fictional QA",
                        "http://127.0.0.1:18091/banking/v1", null, false, true));
        var installer = new ArchitectureFindFillDemoInstaller(null, null, null, null, null, null, null, null,
                new ObjectMapper());
        var definition = installer.definition();
        var issues = new FlowDefinitionValidator(catalog).issues("GENERATE", definition);
        assertTrue(issues.isEmpty(), issues.toString());
        String path = definition.path("steps").get(0).path("path").asText();
        assertTrue(path.contains("{{input.environmentId}}"));
        assertTrue(path.contains("{{input.id}}"));
        assertTrue(path.contains("{{input.cardId}}"));
        assertEquals("demo-bank", definition.path("candidateBindings").path("cardId").path("applicationId").asText());
        assertEquals("api_flow_demo_card", definition.path("candidateBindings").path("cardId").path("table").asText());
        assertEquals("PUT", definition.path("steps").get(0).path("method").asText());
        assertEquals("GET", definition.path("steps").get(1).path("method").asText());
    }
}
