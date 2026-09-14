package io.forgetdm.ai;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiAssistantRequirementModelSelectionTest {

    @Test
    void blankSelectionIsDeterministicAndNeverResolvesAnyRuntime() {
        AiProperties properties = hostedProperties();
        LlmClient llm = mock(LlmClient.class);

        Optional<AiAssistantService.RequirementModelSelection> selected =
                assistant(properties, llm).requirementModelSelection(null, null, false, "MANUAL");

        assertTrue(selected.isEmpty());
        verify(llm, never()).runtime(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void hostedSelectionRequiresEveryExplicitBoundary() {
        AiProperties properties = hostedProperties();
        AiAssistantService assistant = assistant(properties, mock(LlmClient.class));

        assertMessage("disabled", () -> assistant.requirementModelSelection(
                "groq", "openai/gpt-oss-20b", true, "MANUAL"));
        properties.getRequirements().setHostedEnabled(true);
        assertMessage("consent", () -> assistant.requirementModelSelection(
                "groq", "openai/gpt-oss-20b", false, "MANUAL"));
        assertMessage("manually", () -> assistant.requirementModelSelection(
                "groq", "openai/gpt-oss-20b", true, "API"));
        assertMessage("exactly match", () -> assistant.requirementModelSelection(
                "groq", "different-model", true, "MANUAL"));

        AiAssistantService.RequirementModelSelection selected = assistant.requirementModelSelection(
                "groq", "openai/gpt-oss-20b", true, "MANUAL").orElseThrow();
        assertEquals("HOSTED", selected.mode());
        assertTrue(selected.hostedEgressApproved());
    }

    @Test
    void hostedProviderAndOriginMustBothBeAllowlistedAndRemoteCannotMasqueradeAsLocal() {
        AiProperties properties = hostedProperties();
        properties.getRequirements().setHostedEnabled(true);
        properties.getRequirements().setHostedProviderAllowlist(Set.of("other"));
        assertMessage("not allowlisted", () -> assistant(properties, mock(LlmClient.class))
                .requirementModelSelection("groq", "openai/gpt-oss-20b", true, "MANUAL"));

        properties.getRequirements().setHostedProviderAllowlist(Set.of("groq"));
        properties.getRequirements().setHostedOriginAllowlist(Set.of("https://models.example.test"));
        assertMessage("origin", () -> assistant(properties, mock(LlmClient.class))
                .requirementModelSelection("groq", "openai/gpt-oss-20b", true, "MANUAL"));

        properties.getProviders().get("groq").setLocal(true);
        assertMessage("marked local", () -> assistant(properties, mock(LlmClient.class))
                .requirementModelSelection("groq", "openai/gpt-oss-20b", false, "MANUAL"));
    }

    @Test
    void apparentSensitiveValuesAreBlockedBeforeHostedCompletion() {
        AiProperties properties = hostedProperties();
        properties.getRequirements().setHostedEnabled(true);
        LlmClient llm = mock(LlmClient.class);
        AiAssistantService assistant = assistant(properties, llm);

        assertMessage("blocked", () -> assistant.completeStructuredRequirement(
                "System", "Use api_key=sk_test_12345678901234567890 for jane@example.com",
                "groq", "openai/gpt-oss-20b", true, "MANUAL",
                new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()));
        verify(llm, never()).chat(any(AiProperties.Provider.class), anyString(), anyList(), any(),
                any(com.fasterxml.jackson.databind.JsonNode.class));
        assertDoesNotThrow(() -> assistant.assertHostedRequirementContentSafe(
                "Customer API", "Generate 25 synthetic customers and return a managed JSON artifact"));
    }

    @Test
    void admittedGroqGptOssRequirementUsesTheDedicatedStructuredTransport() {
        AiProperties properties = hostedProperties();
        properties.getRequirements().setHostedEnabled(true);
        LlmClient llm = mock(LlmClient.class);
        var diagnostic = new LlmClient.CompletionDiagnostic("COMPLETED", 200, null,
                "stop", "req-safe", new LlmClient.CompletionUsage(10L, 5L, 1L, 15L));
        when(llm.groqStructuredCompletion(any(AiProperties.Provider.class),
                org.mockito.ArgumentMatchers.eq("openai/gpt-oss-20b"), anyList(),
                any(com.fasterxml.jackson.databind.JsonNode.class)))
                .thenReturn(new LlmClient.StructuredCompletion("{\"ok\":true}", diagnostic));

        AiAssistantService.StructuredRequirementCompletion completion = assistant(properties, llm)
                .completeStructuredRequirementWithDiagnostics("System", "safe requirement",
                        "groq", "openai/gpt-oss-20b", true, "MANUAL",
                        new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());

        assertEquals("{\"ok\":true}", completion.content());
        assertEquals("req-safe", completion.diagnostic().requestId());
        verify(llm).groqStructuredCompletion(any(AiProperties.Provider.class),
                org.mockito.ArgumentMatchers.eq("openai/gpt-oss-20b"), anyList(),
                any(com.fasterxml.jackson.databind.JsonNode.class));
        verify(llm, never()).chat(any(AiProperties.Provider.class), anyString(), anyList(), any(),
                any(com.fasterxml.jackson.databind.JsonNode.class));
    }

    @Test
    void catalogContainsOnlySecretFreeDeterministicLocalAndAllowlistedHostedMetadata() {
        AiProperties properties = hostedProperties();
        properties.getRequirements().setHostedEnabled(true);
        AiProperties.Provider local = new AiProperties.Provider();
        local.setLabel("Local test"); local.setBaseUrl("http://127.0.0.1:11434/v1");
        local.setModel("qwen-test"); local.setLocal(true);
        properties.getProviders().put("local", local);

        AiAssistantService.RequirementAiCatalog catalog = assistant(properties, mock(LlmClient.class))
                .requirementAiOptions();

        assertEquals(List.of("deterministic", "groq", "local"),
                catalog.options().stream().map(AiAssistantService.RequirementAiOption::id).toList());
        assertTrue(catalog.options().stream().filter(option -> "groq".equals(option.id()))
                .allMatch(option -> option.consentRequired() && option.sendsRequirementContentOffPlatform()));
        String serialized = catalog.toString();
        assertFalse(serialized.contains("test-secret"));
        assertFalse(serialized.contains("api.groq.com"));
    }

    private static AiProperties hostedProperties() {
        AiProperties properties = new AiProperties();
        properties.setOllamaEnabled(false);
        AiProperties.Provider provider = new AiProperties.Provider();
        provider.setLabel("Groq test"); provider.setBaseUrl("https://api.groq.com/openai/v1");
        provider.setModel("openai/gpt-oss-20b"); provider.setApiKey("test-secret");
        properties.getProviders().put("groq", provider);
        return properties;
    }

    private static AiAssistantService assistant(AiProperties properties, LlmClient llm) {
        return new AiAssistantService(properties, llm, mock(AiTools.class), mock(AuditService.class),
                mock(TdmKnowledgeService.class));
    }

    private static void assertMessage(String fragment, org.junit.jupiter.api.function.Executable action) {
        ApiException error = assertThrows(ApiException.class, action);
        assertTrue(error.getMessage().toLowerCase().contains(fragment.toLowerCase()), error.getMessage());
    }
}
