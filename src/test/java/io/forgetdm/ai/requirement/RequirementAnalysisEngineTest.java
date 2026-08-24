package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.ai.ForgeIntelligenceStoreService;
import io.forgetdm.businessentity.EntityArchitectureService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementAnalysisEngineTest {

    @Test
    void unknownProviderCannotFallBackAndSendRequirementToAnotherModel() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.privateModelSelection("unknown-provider", "unknown-model")).thenReturn(Optional.empty());
        RequirementAnalysisEngine engine = engine(assistant, List.of());

        var result = engine.analyze("Customer onboarding", requirementText(),
                "unknown-provider", "unknown-model", false);

        assertFalse(result.modelAssisted());
        assertEquals(4, result.analysis().testCases().size());
        verify(assistant, never()).completeStructuredPrivate(anyString(), anyString(), any(), any(), any());
    }

    @Test
    void oversizedPrivateModelOutputFallsBackBeforeJsonParsingOrAmplification() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.privateModelSelection("local", "private-model"))
                .thenReturn(Optional.of(new AiAssistantService.PrivateModelSelection("local", "private-model")));
        when(assistant.completeStructuredPrivate(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn("x".repeat(512_001));
        RequirementAnalysisEngine engine = engine(assistant, List.of());

        var result = engine.analyze("Customer onboarding", requirementText(),
                "local", "private-model", false);

        assertFalse(result.modelAssisted());
        assertEquals(4, result.analysis().testCases().size());
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "PRIVATE_MODEL_FALLBACK".equals(finding.code())));
    }

    @Test
    void sourceTextCanMatchOnlyVisiblePublishedEntityAndApiSnapshotStaysBlocked() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.privateModelSelection(null, null)).thenReturn(Optional.empty());
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        var visible = new EntityArchitectureService.ArchitectureSummary(7L, "Customer", "Customer data",
                "Retail", "PUBLISHED", 3, 3, 1, 2, Instant.now(), Instant.now());
        when(architectures.listArchitectures()).thenReturn(List.of(visible));
        var piiPassthrough = new EntityArchitectureService.FieldRule("field-1", "core", "customer",
                "email", "customer.email", "VARCHAR", 12L, "EMAIL", "APPROVED", "PASSTHROUGH",
                null, null, null, null, null, null, .99, "TEST", null, null, Instant.now().toString());
        var workspace = new EntityArchitectureService.WorkspaceRequest("Customer", "Customer data", "Retail",
                null, List.of(), List.of(), List.of(piiPassthrough), List.of(), new ObjectMapper().createObjectNode(),
                List.of(), "GENERATE", "published");
        when(architectures.getVersion(7L, 3)).thenReturn(new EntityArchitectureService.VersionResponse(
                7L, 3, "PUBLISHED", "GENERATE", "published", "architect", Instant.now(), workspace));
        ForgeIntelligenceStoreService intelligence = mock(ForgeIntelligenceStoreService.class);
        when(intelligence.search(anyString(), any(Integer.class))).thenReturn(List.of(
                new ForgeIntelligenceStoreService.SearchHit(99, "FDS-99", "BUSINESS_ENTITY", "SYSTEM",
                        "Hidden Payroll", "hidden", 99, new ObjectMapper().createObjectNode().put("id", 999),
                        "METADATA_ONLY", Instant.now())));
        RequirementAnalysisEngine engine = new RequirementAnalysisEngine(assistant, intelligence, architectures,
                new RequirementCapabilityMatrix(), new ObjectMapper());

        var result = engine.analyze("Customer onboarding", requirementText(), null, null, true);

        assertTrue(result.analysis().entityMatches().stream().allMatch(match -> "MATCHED".equals(match.status())));
        assertTrue(result.analysis().entityMatches().stream().flatMap(match -> match.evidence().stream())
                .noneMatch(evidence -> evidence.contains("Hidden Payroll")));
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "API_SOURCE_UNVERIFIED".equals(finding.code())));
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "PINNED_PRIVACY_CONFLICT".equals(finding.code())));
        assertFalse(engine.readyForReview(result.analysis()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"INHERIT", "SYNTHETIC"})
    void matchedPublishedPiiPassthroughPolicyBlocksInheritAndSyntheticPlans(String privacyMode) throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.privateModelSelection("local", "private-model"))
                .thenReturn(Optional.of(new AiAssistantService.PrivateModelSelection("local", "private-model")));

        var story = new RequirementContracts.Story("S-001", "Customer fixture", "Create customer data",
                List.of("A governed fixture is described"), List.of("SOURCE-SNAPSHOT"));
        var testCase = new RequirementContracts.TestCase("TC-001", "S-001", "Create customer fixture",
                "POSITIVE", "HIGH", List.of(), List.of("Given a published Customer architecture"),
                List.of("When a fixture is requested"), List.of("Then JSON is described"),
                List.of("The contract is reviewable"), List.of("customer"));
        var design = new RequirementContracts.TestDesignDraft(List.of(story), List.of(testCase),
                List.of(), List.of());
        var needs = new RequirementContracts.DataNeeds(List.of("Valid customer"), List.of(), List.of(),
                List.of(), List.of("Customer key"), List.of(), List.of());
        var serialization = new RequirementContracts.Serialization("UTF-8", "DOCUMENT", ",",
                true, true, "NONE");
        var delivery = new RequirementContracts.Delivery("JSON", "Managed ForgeTDM artifact",
                "customer.json", "application/json", serialization, false, List.of());
        var requirement = new RequirementContracts.DataRequirement("DR-001", "TC-001", "GENERATE",
                List.of("Customer"), 10L, 10L, needs,
                new RequirementContracts.CriteriaOverlay(List.of(), true), privacyMode, delivery,
                List.of(), List.of());
        var plan = new RequirementContracts.DataPlanDraft(List.of(requirement), List.of(), List.of());
        when(assistant.completeStructuredPrivate(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(json.writeValueAsString(design), json.writeValueAsString(plan));

        RequirementAnalysisEngine engine = piiPassthroughEngine(assistant, json);
        var result = engine.analyze("Customer fixture", "Create 10 Customer records as a managed JSON artifact.",
                "local", "private-model", false);

        assertTrue(result.analysis().entityMatches().stream()
                .allMatch(match -> "MATCHED".equals(match.status())));
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "PINNED_PRIVACY_CONFLICT".equals(finding.code())
                        && "BLOCKER".equals(finding.severity())));
        assertFalse(engine.readyForReview(result.analysis()));
        assertTrue(result.analysis().manifest().blockers().stream()
                .anyMatch(message -> message.contains("privacy treatment conflicts")));
    }

    private static RequirementAnalysisEngine piiPassthroughEngine(AiAssistantService assistant, ObjectMapper json) {
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        var visible = new EntityArchitectureService.ArchitectureSummary(7L, "Customer", "Customer data",
                "Retail", "PUBLISHED", 3, 3, 1, 2, Instant.now(), Instant.now());
        when(architectures.listArchitectures()).thenReturn(List.of(visible));
        var piiPassthrough = new EntityArchitectureService.FieldRule("field-1", "core", "customer",
                "email", "customer.email", "VARCHAR", 12L, "EMAIL", "APPROVED", "PASSTHROUGH",
                null, null, null, null, null, null, .99, "TEST", null, null, Instant.now().toString());
        var workspace = new EntityArchitectureService.WorkspaceRequest("Customer", "Customer data", "Retail",
                null, List.of(), List.of(), List.of(piiPassthrough), List.of(), json.createObjectNode(),
                List.of(), "GENERATE", "published");
        when(architectures.getVersion(7L, 3)).thenReturn(new EntityArchitectureService.VersionResponse(
                7L, 3, "PUBLISHED", "GENERATE", "published", "architect", Instant.now(), workspace));
        ForgeIntelligenceStoreService intelligence = mock(ForgeIntelligenceStoreService.class);
        when(intelligence.search(anyString(), any(Integer.class))).thenReturn(List.of());
        return new RequirementAnalysisEngine(assistant, intelligence, architectures,
                new RequirementCapabilityMatrix(), json);
    }

    private static RequirementAnalysisEngine engine(AiAssistantService assistant,
                                                     List<EntityArchitectureService.ArchitectureSummary> summaries) {
        ForgeIntelligenceStoreService intelligence = mock(ForgeIntelligenceStoreService.class);
        when(intelligence.search(anyString(), any(Integer.class))).thenReturn(List.of());
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(architectures.listArchitectures()).thenReturn(summaries);
        return new RequirementAnalysisEngine(assistant, intelligence, architectures,
                new RequirementCapabilityMatrix(), new ObjectMapper());
    }

    private static String requirementText() {
        return "Create 10 Customer records in the QA database for positive, negative, boundary, and state tests.";
    }
}
