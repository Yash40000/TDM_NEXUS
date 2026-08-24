package io.forgetdm.ai;

import io.forgetdm.audit.AuditService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiAssistantPrivateModelSelectionTest {

    @Test
    void localFlagCannotAuthorizePublicOrHostnameLookalikeEndpoints() {
        for (String url : List.of("https://api.example.com/v1", "http://fcevil.example/v1",
                "http://fd.example.com/v1", "http://8.8.8.8/v1")) {
            AiProperties properties = properties(url, "approved-model");
            LlmClient llm = mock(LlmClient.class);
            AiAssistantService assistant = assistant(properties, llm);

            assertTrue(assistant.privateModelSelection("private", "approved-model").isEmpty(), url);
            verify(llm, never()).runtime(properties.getProviders().get("private"));
        }
    }

    @Test
    void literalPrivateIpv6AndExactConfiguredModelCanBeSelected() {
        AiProperties properties = properties("http://[fd00::1]:8000/v1", "approved-model");
        LlmClient llm = mock(LlmClient.class);
        when(llm.runtime(properties.getProviders().get("private"))).thenReturn(
                new LlmClient.ModelRuntime("approved-model", "approved-model", true,
                        false, List.of("approved-model"), "ready"));

        var selected = assistant(properties, llm).privateModelSelection("private", "approved-model");

        assertTrue(selected.isPresent());
        assertEquals("approved-model", selected.orElseThrow().modelName());
    }

    @Test
    void autoSelectedOrDifferentRuntimeModelIsNeverAccepted() {
        AiProperties properties = properties("http://127.0.0.1:11434/v1", "approved-model");
        LlmClient llm = mock(LlmClient.class);
        when(llm.runtime(properties.getProviders().get("private"))).thenReturn(
                new LlmClient.ModelRuntime("other-model", "approved-model", true,
                        true, List.of("other-model"), "auto selected"));

        assertTrue(assistant(properties, llm).privateModelSelection("private", null).isEmpty());
    }

    private static AiProperties properties(String url, String model) {
        AiProperties properties = new AiProperties();
        properties.setOllamaEnabled(false);
        properties.setDefaultProvider("private");
        AiProperties.Provider provider = new AiProperties.Provider();
        provider.setLabel("Private"); provider.setBaseUrl(url); provider.setModel(model); provider.setLocal(true);
        properties.getProviders().put("private", provider);
        return properties;
    }

    private static AiAssistantService assistant(AiProperties properties, LlmClient llm) {
        return new AiAssistantService(properties, llm, mock(AiTools.class), mock(AuditService.class),
                mock(TdmKnowledgeService.class));
    }
}
