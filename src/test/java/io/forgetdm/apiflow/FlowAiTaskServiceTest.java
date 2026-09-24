package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowAiTaskServiceTest {
    final ObjectMapper json = new ObjectMapper();
    AiAssistantService assistant;
    FlowAiTaskService service;
    ObjectNode step;
    @BeforeEach void setup() throws Exception {
        assistant = mock(AiAssistantService.class);
        service = new FlowAiTaskService(assistant, json);
        step = (ObjectNode) json.readTree("""
          {"key":"analyze","label":"Analyze requirements","type":"AI_TASK","providerId":"groq",
           "model":"openai/gpt-oss-20b","prompt":"Extract the requested status and count. Never invent evidence.",
           "input":{"requirement":"{{input.requirement}}"},"responseFields":{"status":"string","count":"number","needsReview":"boolean"}}
          """);
        when(assistant.requirementAiOptions()).thenReturn(new AiAssistantService.RequirementAiCatalog(true,
                List.of(new AiAssistantService.RequirementAiOption("groq","Hosted test provider","HOSTED",
                        "openai/gpt-oss-20b",true,true,true,"Explicit consent required"))));
        when(assistant.isRequirementHostedProvider("groq")).thenReturn(true);
    }
    @AfterEach void stop() { service.close(); }

    @Test void scenarioModelCatalogDoesNotRequireArchitectureAccessButRequiresAiPermission() {
        var reader = new io.forgetdm.security.AccessPrincipal(12L, "requester", "Requester", java.util.Set.of(),
                java.util.Set.of("provision.read", "assistant.use"));
        io.forgetdm.security.AccessContext.callAs(reader, null, () -> {
            assertFalse(((List<?>) service.scenarioDataModelViews().get("models")).isEmpty());
            assertThrows(ApiException.class, () -> service.modelViews());
            return null;
        });
        var noAi = new io.forgetdm.security.AccessPrincipal(12L, "requester", "Requester", java.util.Set.of(), java.util.Set.of("provision.read"));
        io.forgetdm.security.AccessContext.callAs(noAi, null, () -> {
            assertThrows(ApiException.class, () -> service.scenarioDataModelViews()); return null;
        });
    }

    @Test void typedCompletionSendsOnlyExplicitManualInputsWithExactModelAndNoTools() throws Exception {
        when(assistant.completeStructuredRequirement(anyString(),anyString(),eq("groq"),eq("openai/gpt-oss-20b"),eq(true),eq("MANUAL"),any()))
                .thenReturn("{\"status\":\"FAILED\",\"count\":50,\"needsReview\":false}");
        ObjectNode context = json.createObjectNode();
        context.putObject("input").put("requirement", "Find 50 failed cards");
        context.putObject("steps").put("privateResult", "must not be sent");
        context.putObject("record").put("privateCustomer", "must not be sent");
        ObjectNode result = service.execute(step, context, true);
        assertEquals(50,result.path("count").asInt()); assertFalse(result.path("needsReview").asBoolean());
        verify(assistant).completeStructuredRequirement(contains("no tools"),eq("{\"requirement\":\"Find 50 failed cards\"}"),
                eq("groq"),eq("openai/gpt-oss-20b"),eq(true),eq("MANUAL"),argThat(schema ->
                        schema.path("additionalProperties").isBoolean() && !schema.path("additionalProperties").asBoolean()
                                && schema.path("required").size() == 3));
        verify(assistant).assertHostedRequirementContentSafe(eq(step.path("prompt").asText()), anyString());
    }
    @Test void consentRequiredBeforeCompletion() {
        assertThrows(ApiException.class, () -> service.execute(step,json.createObjectNode(),false));
        verify(assistant,never()).completeStructuredRequirement(any(),any(),any(),any(),anyBoolean(),any(),any());
    }
    @Test void unavailableModelDoesNotSilentlyFallback() {
        step.put("model","another-model");
        assertThrows(ApiException.class, () -> service.validateAvailability(step,true));
        verify(assistant,never()).completeStructuredRequirement(any(),any(),any(),any(),anyBoolean(),any(),any());
    }
    @Test void disabledHostedProviderRejected() {
        when(assistant.requirementAiOptions()).thenReturn(new AiAssistantService.RequirementAiCatalog(false,
                List.of(new AiAssistantService.RequirementAiOption("groq","Hosted","HOSTED","openai/gpt-oss-20b",false,true,true,"Disabled"))));
        assertThrows(ApiException.class, () -> service.validateAvailability(step,true));
    }
    @Test void localOptionDoesNotRequireHostedConsent() {
        when(assistant.requirementAiOptions()).thenReturn(new AiAssistantService.RequirementAiCatalog(false,
                List.of(new AiAssistantService.RequirementAiOption("groq","Private","LOCAL","openai/gpt-oss-20b",true,false,false,"Private"))));
        assertDoesNotThrow(() -> service.validateAvailability(step,false));
    }
    @ParameterizedTest @ValueSource(strings={"{{steps.customer.id}}","{{record.id}}","{{generated.name}}","{{run.id}}","{{input.secret", "{{ input.requirement }} {{steps.api.response}}"})
    void responseAndRecordDataCannotBeMappedIntoModel(String binding) {
        ((ObjectNode)step.path("input")).put("requirement",binding);
        assertThrows(ApiException.class, () -> FlowAiTaskService.validateDefinition(step));
    }
    @Test void fixedInstructionsCannotSneakInBindings() {
        step.put("prompt","Send {{steps.customer.id}}");
        assertThrows(ApiException.class, () -> FlowAiTaskService.validateDefinition(step));
    }
    @Test void secretFieldsCannotBeDeclared() {
        ((ObjectNode)step.path("responseFields")).put("apiKey","string");
        assertThrows(ApiException.class, () -> FlowAiTaskService.validateDefinition(step));
    }
    @Test void deterministicCompilerCannotMasqueradeAsAI() {
        step.put("providerId","deterministic");
        assertThrows(ApiException.class, () -> FlowAiTaskService.validateDefinition(step));
    }
    @Test void reviewFlagCannotBeRemovedOrOverwrittenByDuplicateJsonKeys() {
        assertThrows(ApiException.class, () -> service.validateResult("{\"status\":\"FAILED\",\"count\":50,\"needsReview\":true,\"needsReview\":false}", step.path("responseFields")));
        ((ObjectNode)step.path("responseFields")).remove("needsReview");
        assertThrows(ApiException.class, () -> FlowAiTaskService.validateDefinition(step));
    }
    @Test void contentGuardBlocksBeforeModelCall() {
        doThrow(ApiException.bad("Sensitive content blocked")).when(assistant).assertHostedRequirementContentSafe(any(),any());
        ObjectNode context = json.createObjectNode();context.putObject("input").put("requirement","Fictional request");
        assertThrows(ApiException.class, () -> service.execute(step,context,true));
        verify(assistant,never()).completeStructuredRequirement(any(),any(),any(),any(),anyBoolean(),any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"{}","[]","null","{\"status\":\"FAILED\",\"count\":\"50\",\"needsReview\":false}","{\"status\":\"FAILED\",\"count\":50,\"needsReview\":false,\"extra\":true}","{\"status\":\"FAILED\",\"count\":50,\"needsReview\":false} {}","```json\n{}\n```"})
    void malformedOrWronglyTypedAIOutputIsRejected(String output) {
        assertThrows(ApiException.class, () -> service.validateResult(output,step.path("responseFields")));
    }
    @Test void providerErrorDetailsAreNotExposed() {
        when(assistant.completeStructuredRequirement(any(),any(),any(),any(),anyBoolean(),any(),any())).thenThrow(new IllegalStateException("secret provider-body"));
        ObjectNode context = json.createObjectNode();context.putObject("input").put("requirement","Find failed cards");
        ApiException error = assertThrows(ApiException.class, () -> service.execute(step,context,true));
        assertFalse(error.getMessage().contains("secret provider-body"));
        assertNull(error.getCause());
    }
}
