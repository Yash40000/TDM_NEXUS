package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.ai.ForgeIntelligenceStoreService;
import io.forgetdm.ai.LlmClient;
import io.forgetdm.businessentity.EntityArchitectureService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementAnalysisEngineTest {

    @Test
    void explicitSingleCaseRequestCannotExpandIntoInventedModelCases() throws Exception {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("groq", "openai/gpt-oss-20b", true, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "groq", "openai/gpt-oss-20b", "HOSTED", true)));
        var story = new RequirementContracts.Story("S-001", "Policy extraction", "One dataset",
                List.of(), List.of());
        var sourceCase = new RequirementContracts.TestCase("TC-001", "S-001", "Extract policy",
                "POSITIVE", "HIGH", List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        var inventedCase = new RequirementContracts.TestCase("TC-002", "S-001", "Change masking policy",
                "STATE", "HIGH", List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        String proposal = new ObjectMapper().writeValueAsString(new RequirementContracts.TestDesignDraft(
                List.of(story), List.of(sourceCase, inventedCase), List.of(), List.of()));
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any())).thenReturn(completion(proposal), completion("{invalid"));

        var result = engine(assistant, List.of()).analyze("Policy extract",
                "One QA test case only: extract 1 policy record as XLSX. No request-specific criteria.",
                "groq", "openai/gpt-oss-20b", false, true, "MANUAL");

        assertEquals(1, result.analysis().testCases().size());
        assertEquals(1, result.analysis().dataRequirements().size());
        assertEquals(1L, result.analysis().dataRequirements().get(0).rootRecordCount());
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "MODEL_CASE_SCOPE_CORRECTED".equals(finding.code())));
        assertTrue(result.analysis().agentTrace().stream()
                .anyMatch(trace -> "TEST_DESIGN".equals(trace.stage()) && "FALLBACK".equals(trace.status())));
    }

    @Test
    void publishedRelationshipGraphAnswersWhichTablesAreRelated() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("local", "private-model", false, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "local", "private-model", "LOCAL", false)));
        var story = new RequirementContracts.Story("S-001", "Policy extract", "Policy and linked claim",
                List.of(), List.of());
        var testCase = new RequirementContracts.TestCase("TC-001", "S-001", "Extract policy and claim",
                "POSITIVE", "HIGH", List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        var modelQuestion = new RequirementContracts.Question("Q-RELATED",
                "Which tables are considered related to the policy record in this extraction?",
                true, "REQUIREMENT", List.of());
        var rootQuestion = new RequirementContracts.Question("Q-ROOT",
                "What is the exact definition of 'exactly 1 policy record' in the architecture?",
                true, "REQUIREMENT", List.of());
        var design = new RequirementContracts.TestDesignDraft(List.of(story), List.of(testCase),
                List.of(modelQuestion, rootQuestion), List.of());
        var delivery = new RequirementContracts.Delivery("XLSX", "Managed artifact", null, null,
                null, false, List.of());
        var requirement = new RequirementContracts.DataRequirement("DR-001", "TC-001", "EXTRACT",
                List.of("Policy"), 1L, null, null,
                new RequirementContracts.CriteriaOverlay(List.of(), true), "INHERIT", delivery,
                List.of(), List.of());
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any())).thenReturn(completion(json.writeValueAsString(design)),
                        completion(json.writeValueAsString(new RequirementContracts.DataPlanDraft(
                                List.of(requirement), List.of(), List.of()))));
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(architectures.listArchitectures()).thenReturn(List.of(
                new EntityArchitectureService.ArchitectureSummary(7L, "Policy", "Policy with claims",
                        "Insurance", "PUBLISHED", 1, 1, 1, 2, Instant.now(), Instant.now())));
        var relationship = new EntityArchitectureService.Relationship("policy-claim", "policy", "policy",
                "policy_id", "policy", "claim", "policy_id", "MANUAL", "TOOL", "TOOL",
                true, true, true);
        var workspace = new EntityArchitectureService.WorkspaceRequest("Policy", "Policy with claims",
                "Insurance", new EntityArchitectureService.RootAnchor("policy", "policy", "policy_id"),
                List.of(new EntityArchitectureService.ApplicationSlice("policy", "Policy", 1L,
                        "Demo source", "pc", List.of("policy", "claim"))), List.of(relationship),
                List.of(), List.of(), json.createObjectNode(), List.of(), "MASK", "published");
        when(architectures.getVersion(7L, 1)).thenReturn(new EntityArchitectureService.VersionResponse(
                7L, 1, "PUBLISHED", "MASK", "published", "architect", Instant.now(), workspace));
        ForgeIntelligenceStoreService intelligence = mock(ForgeIntelligenceStoreService.class);
        when(intelligence.search(anyString(), any(Integer.class))).thenReturn(List.of());
        var engine = new RequirementAnalysisEngine(assistant, intelligence, architectures,
                new RequirementCapabilityMatrix(), json);

        var result = engine.analyze("Policy", "Extract 1 policy record and its linked records from the "
                + "published Policy architecture. Deliver XLSX. No request-specific criteria.",
                "local", "private-model", false);

        assertEquals("MATCHED", result.analysis().entityMatches().get(0).status());
        assertTrue(result.analysis().questions().stream().noneMatch(question ->
                question.text().contains("Which tables are considered related")));
        assertTrue(result.analysis().questions().stream().noneMatch(question ->
                question.text().contains("definition of 'exactly 1 policy record'")));
    }

    @Test
    void unknownProviderCannotFallBackAndSendRequirementToAnotherModel() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("unknown-provider", "unknown-model", false, "MANUAL"))
                .thenReturn(Optional.empty());
        RequirementAnalysisEngine engine = engine(assistant, List.of());

        var result = engine.analyze("Customer onboarding", requirementText(),
                "unknown-provider", "unknown-model", false);

        assertFalse(result.modelAssisted());
        assertEquals(1, result.analysis().testCases().size());
        verify(assistant, never()).completeStructuredRequirementWithDiagnostics(anyString(), anyString(), any(), any(),
                anyBoolean(), anyString(), any());
    }

    @Test
    void oversizedPrivateModelOutputFallsBackBeforeJsonParsingOrAmplification() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("local", "private-model", false, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "local", "private-model", "LOCAL", false)));
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any()))
                .thenReturn(completion("x".repeat(512_001)));
        RequirementAnalysisEngine engine = engine(assistant, List.of());

        var result = engine.analyze("Customer onboarding", requirementText(),
                "local", "private-model", false);

        assertFalse(result.modelAssisted());
        assertEquals(1, result.analysis().testCases().size());
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "MODEL_TEST_DESIGN_FALLBACK".equals(finding.code())));
    }

    @Test
    void hostedProviderFailureKeepsHostedConsentEvidenceWhileCompilerFallsBack() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("groq", "openai/gpt-oss-20b", true, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "groq", "openai/gpt-oss-20b", "HOSTED", true)));
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any()))
                .thenThrow(new IllegalStateException("provider unavailable"));

        var result = engine(assistant, List.of()).analyze("Customer onboarding", requirementText(),
                "groq", "openai/gpt-oss-20b", false, true, "MANUAL");

        assertEquals("HOSTED", result.aiMode());
        assertTrue(result.hostedEgressApproved());
        assertEquals("groq", result.providerId());
        assertFalse(result.modelAssisted());
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "HOSTED_AI_EGRESS_APPROVED".equals(finding.code())));
        assertTrue(result.analysis().agentTrace().stream()
                .filter(trace -> Set.of("TEST_DESIGN", "DATA_PLANNING").contains(trace.stage()))
                .allMatch(trace -> "FALLBACK".equals(trace.status())));
    }

    @Test
    void invalidHostedContractRetainsOnlySanitizedStageDiagnostics() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("groq", "openai/gpt-oss-20b", true, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "groq", "openai/gpt-oss-20b", "HOSTED", true)));
        var providerEvidence = new LlmClient.CompletionDiagnostic("COMPLETED", 200, null,
                "stop", "req_safe-123", new LlmClient.CompletionUsage(50L, 12L, 3L, 62L));
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any()))
                .thenReturn(new AiAssistantService.StructuredRequirementCompletion("{invalid", providerEvidence));

        var result = engine(assistant, List.of()).analyze("Customer onboarding", requirementText(),
                "groq", "openai/gpt-oss-20b", false, true, "MANUAL");

        assertTrue(result.analysis().agentTrace().stream()
                .filter(trace -> Set.of("TEST_DESIGN", "DATA_PLANNING").contains(trace.stage()))
                .allMatch(trace -> trace.modelDiagnostic() != null
                        && "INVALID_CONTRACT".equals(trace.modelDiagnostic().category())
                        && Integer.valueOf(200).equals(trace.modelDiagnostic().httpStatus())
                        && "req_safe-123".equals(trace.modelDiagnostic().requestId())
                        && Long.valueOf(3).equals(trace.modelDiagnostic().usage().reasoningTokens())));
        String retained = result.analysis().agentTrace().toString();
        assertFalse(retained.contains(requirementText()));
        assertFalse(retained.contains("{invalid"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Extract exactly 2 root loan payment records into Excel.",
            "Download 2 existing root records for the loan payment test."
    })
    void deterministicFallbackHonorsCommonExactRootCountPhrases(String requirement) {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());

        var result = engine(assistant, List.of()).analyze("Loan payment extract", requirement,
                null, null, false);

        assertTrue(result.analysis().dataRequirements().stream()
                .allMatch(item -> Long.valueOf(2L).equals(item.rootRecordCount())));
    }

    @Test
    void immutableSourcePinsTypedSubsetArtifactNameAndRetentionDuringFallback() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        String requirement = """
                Use the published Codex E2E Loan Payment Extract architecture.
                Extract exactly 2 root loan payment records from existing data only.
                Apply subset criterion loan_payments.payment_id >= 1 and include all governed columns.
                Deliver managed XLSX codex_e2e_loan_payments.xlsx with checksum and row-count evidence.
                The managed artifact must be retained for exactly 7 calendar days and require maker-checker approval before any source read.
                """;

        var result = engine(assistant, List.of()).analyze("Codex E2E Loan Payment Existing-Data XLSX",
                requirement, null, null, false);

        assertTrue(result.analysis().dataRequirements().stream().allMatch(item -> {
            var criteria = item.criteriaOverlay().criteria();
            return Long.valueOf(2L).equals(item.rootRecordCount())
                    && criteria.size() == 1
                    && "loan_payments.payment_id".equals(criteria.get(0).field())
                    && "GTE".equals(criteria.get(0).operator())
                    && "1".equals(criteria.get(0).value())
                    && "XLSX".equals(item.delivery().targetType())
                    && "codex_e2e_loan_payments.xlsx".equals(item.delivery().fileName());
        }));
        assertEquals(7, result.analysis().manifest().retention().days());
        assertTrue(result.analysis().findings().stream()
                .noneMatch(finding -> "EXPLICIT_CRITERIA_REQUIRES_CLARIFICATION".equals(finding.code())));
    }

    @Test
    void rawSqlLikeSubsetFailsClosedInsteadOfSilentlyDroppingIt() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());

        var result = engine(assistant, List.of()).analyze("Unsafe subset", """
                Extract exactly 2 loan payment records to XLSX.
                Apply subset criterion loan_payments.payment_id >= 1; DROP TABLE loan_payments.
                """, null, null, false);

        assertTrue(result.analysis().dataRequirements().stream()
                .allMatch(item -> item.criteriaOverlay().criteria().isEmpty()));
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "EXPLICIT_CRITERIA_REQUIRES_CLARIFICATION".equals(finding.code())
                        && "BLOCKER".equals(finding.severity())));
        assertTrue(result.analysis().questions().stream()
                .anyMatch(question -> question.required() && "CRITERIA".equals(question.category())));
        assertFalse(engine(assistant, List.of()).readyForReview(result.analysis()));
    }

    @Test
    void unrelatedProseSemicolonDoesNotEraseASafeTypedCriterionOnAnotherLine() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());

        var result = engine(assistant, List.of()).analyze("Safe subset", """
                This is a read-only extraction; do not generate or modify source rows.
                Extract exactly 2 loan payment records into managed XLSX.
                Apply subset criterion loan_payments.payment_id >= 1.
                Retain for 7 days.
                """, null, null, false);

        assertTrue(result.analysis().dataRequirements().stream().allMatch(item -> {
            var criteria = item.criteriaOverlay().criteria();
            return criteria.size() == 1
                    && "loan_payments.payment_id".equals(criteria.get(0).field())
                    && "GTE".equals(criteria.get(0).operator())
                    && "1".equals(criteria.get(0).value());
        }));
        assertTrue(result.analysis().findings().stream()
                .noneMatch(finding -> "EXPLICIT_CRITERIA_REQUIRES_CLARIFICATION".equals(finding.code())));
    }

    @Test
    void approximateOrMaximumCountsAreNotPromotedToExactRootCounts() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());

        var result = engine(assistant, List.of()).analyze("Loan payment extract",
                "Extract up to 2 existing root records into Excel.", null, null, false);

        assertTrue(result.analysis().dataRequirements().stream()
                .allMatch(item -> item.rootRecordCount() == null));
    }

    @Test
    void sourceTextCanMatchOnlyVisiblePublishedEntityAndApiSnapshotStaysBlocked() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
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
        when(assistant.requirementModelSelection("local", "private-model", false, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "local", "private-model", "LOCAL", false)));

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
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any()))
                .thenReturn(completion(json.writeValueAsString(design)), completion(json.writeValueAsString(plan)));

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

    @Test
    void selfServiceNormalizesModelProposalToPinnedExistingDataExtraction() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("local", "private-model", false, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection(
                        "local", "private-model", "LOCAL", false)));
        var story = new RequirementContracts.Story("S-001", "Active customers", "Extract active customers",
                List.of("Only active customers are included"), List.of("SOURCE-SNAPSHOT"));
        var testCase = new RequirementContracts.TestCase("TC-001", "S-001", "Active customer extract",
                "POSITIVE", "HIGH", List.of(), List.of("Given existing customer data"),
                List.of("When the governed subset is requested"), List.of("Then an XLSX artifact is available"),
                List.of("The root count and filter are verified"), List.of("customer"));
        var design = new RequirementContracts.TestDesignDraft(List.of(story), List.of(testCase), List.of(
                new RequirementContracts.Question("Q-COUNT", "How many root Customer records should be extracted?", true,
                        "COUNT", List.of("25", "50")),
                new RequirementContracts.Question("Q-TABLE", "Which table is used for extraction?", true,
                        "ENTITY", List.of("customer", "account")),
                new RequirementContracts.Question("Q-PRIVACY", "What privacy action should be applied?", true,
                        "PRIVACY", List.of("Publisher policy", "Requester mask")),
                new RequirementContracts.Question("Q-APPROVAL", "What approval process is required?", true,
                        "DELIVERY", List.of("Maker-checker", "None")),
                new RequirementContracts.Question("Q-FORMAT", "Which output format is required?", true,
                        "FORMAT", List.of("XLSX", "CSV")),
                new RequirementContracts.Question("Q-RETENTION", "What is the exact retention period?", true,
                        "DELIVERY", List.of("7", "14")),
                new RequirementContracts.Question("Q-COLUMNS", "Which columns must be included?", true,
                        "ENTITY", List.of("status")),
                new RequirementContracts.Question("Q-STORAGE", "Where should the artifact be stored?", true,
                        "DELIVERY", List.of("Managed artifact")),
                new RequirementContracts.Question("Q-CRITERIA",
                        "What qualified field, operator, and typed value should define the subset?", true,
                        "CRITERIA", List.of("table.column = value"))), List.of());
        var criterion = new RequirementContracts.Criterion("customer.status", "EQ", "ACTIVE", List.of(), false);
        var delivery = new RequirementContracts.Delivery("XLSX", "Managed ForgeTDM artifact",
                "active-customers.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                new RequirementContracts.Serialization("UTF-8", "DOCUMENT", ",", true, true, "NONE"),
                false, List.of());
        var proposed = new RequirementContracts.DataRequirement("DR-001", "TC-001", "GENERATE",
                List.of("Customer"), 25L, null,
                new RequirementContracts.DataNeeds(List.of("Active customer"), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of("ACTIVE")),
                new RequirementContracts.CriteriaOverlay(List.of(criterion), true), "MASKED", delivery,
                List.of(), List.of());
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any()))
                .thenReturn(completion(json.writeValueAsString(design)),
                        completion(json.writeValueAsString(new RequirementContracts.DataPlanDraft(
                                List.of(proposed), List.of(), List.of()))));

        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(architectures.listArchitectures()).thenReturn(List.of(
                new EntityArchitectureService.ArchitectureSummary(7L, "Customer", "Customer data", "Retail",
                        "PUBLISHED", 3, 3, 1, 1, Instant.now(), Instant.now())));
        var statusField = new EntityArchitectureService.FieldRule("field-status", "core", "customer",
                "status", "customer.status", "VARCHAR(20)", null, null, null, "PASSTHROUGH",
                null, null, null, null, null, null, .99, "CATALOG", null, null, Instant.now().toString());
        var workspace = new EntityArchitectureService.WorkspaceRequest("Customer", "Customer data", "Retail",
                null, List.of(), List.of(), List.of(statusField), List.of(), json.createObjectNode(),
                List.of(), "PASSTHROUGH", "published");
        when(architectures.getVersion(7L, 3)).thenReturn(new EntityArchitectureService.VersionResponse(
                7L, 3, "PUBLISHED", "PASSTHROUGH", "published", "architect", Instant.now(), workspace));
        ForgeIntelligenceStoreService intelligence = mock(ForgeIntelligenceStoreService.class);
        when(intelligence.search(anyString(), any(Integer.class))).thenReturn(List.of());
        RequirementAnalysisEngine engine = new RequirementAnalysisEngine(assistant, intelligence, architectures,
                new RequirementCapabilityMatrix(), json);

        var result = engine.analyze("Customer extraction",
                "Extract exactly 25 Customer records from the customer table where customer.status = 'ACTIVE' " +
                        "into a managed Excel artifact. Include all governed columns, retain for 7 days, use the " +
                        "publisher's privacy actions, and require maker-checker approval before source data is read.",
                "local", "private-model", false);

        var requirement = result.analysis().dataRequirements().get(0);
        assertEquals("EXTRACT", requirement.mode());
        assertEquals("INHERIT", requirement.privacyMode());
        assertEquals("XLSX", requirement.delivery().targetType());
        assertTrue(requirement.delivery().supported(), () -> "delivery=" + requirement.delivery()
                + ", findings=" + result.analysis().findings());
        assertEquals(3, result.analysis().entityMatches().get(0).architectureVersion());
        assertTrue(result.analysis().questions().isEmpty(), () -> "questions=" + result.analysis().questions());
        assertTrue(engine.readyForReview(result.analysis()), () -> "findings=" + result.analysis().findings()
                + ", questions=" + result.analysis().questions()
                + ", blockers=" + result.analysis().manifest().blockers());
    }

    @Test
    void reviewBlocksActiveDraftAndUncoordinatedMultiApplicationExtraction() {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(architectures.listArchitectures()).thenReturn(List.of(
                new EntityArchitectureService.ArchitectureSummary(7L, "Customer", "Customer data", "Retail",
                        "DRAFT", 4, 3, 2, 2, Instant.now(), Instant.now())));
        var workspace = new EntityArchitectureService.WorkspaceRequest("Customer", "Customer data", "Retail",
                null, List.of(
                        new EntityArchitectureService.ApplicationSlice("core", "Core", 1L, "Postgres", "public", List.of("customer")),
                        new EntityArchitectureService.ApplicationSlice("cards", "Cards", 2L, "Oracle", "CARDS", List.of("card_customer"))),
                List.of(), List.of(), List.of(), json.createObjectNode(), List.of(), "PASSTHROUGH", "published");
        when(architectures.getVersion(7L, 3)).thenReturn(new EntityArchitectureService.VersionResponse(
                7L, 3, "PUBLISHED", "PASSTHROUGH", "published", "architect", Instant.now(), workspace));
        ForgeIntelligenceStoreService intelligence = mock(ForgeIntelligenceStoreService.class);
        when(intelligence.search(anyString(), any(Integer.class))).thenReturn(List.of());
        RequirementAnalysisEngine engine = new RequirementAnalysisEngine(assistant, intelligence, architectures,
                new RequirementCapabilityMatrix(), json);

        var result = engine.analyze("Customer extraction",
                "Extract 10 Customer records into an Excel spreadsheet.", null, null, false);

        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "ENTITY_ARCHITECTURE_DRAFT_ACTIVE".equals(finding.code())));
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "CROSS_APPLICATION_KEY_MANIFEST_REQUIRED".equals(finding.code())));
        assertFalse(engine.readyForReview(result.analysis()));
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

    @Test
    void fallbackPreservesDistinctExplicitTestCaseOperationsAndCounts() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        var result = engine(assistant, List.of()).analyze("Card testing", """
                Provide managed XLSX artifacts and retain for 7 days.
                TC-1: Extract exactly 50 Customer records where customer.status = 'FAILED'.
                TC-2: Generate exactly 25 Account records using published mappings.
                """, null, null, false);

        assertEquals(2, result.analysis().testCases().size());
        var extracted = result.analysis().dataRequirements().get(0);
        var generated = result.analysis().dataRequirements().get(1);
        assertEquals("EXTRACT", extracted.mode());
        assertEquals(50L, extracted.rootRecordCount());
        assertEquals("FAILED", extracted.criteriaOverlay().criteria().get(0).value());
        assertEquals("GENERATE", generated.mode());
        assertEquals(25L, generated.rootRecordCount());
        assertTrue(generated.criteriaOverlay().criteria().isEmpty());
        assertTrue(result.analysis().testCases().get(0).observableOutcomes().stream()
                .anyMatch(value -> value.contains("exactly 50")));
        assertEquals(75L, result.analysis().manifest().recordCounts().rootRecords());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Extract exactly 5 Customer records containing an XML source field and deliver CSV output.",
            "The source stores JSON documents. Extract exactly 5 Customer records and export as CSV.",
            "Extract exactly 5 Customer records from XML payloads into a managed CSV artifact."
    })
    void deliveryIntentOutranksIncidentalSourceFormats(String source) {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        var result = engine(assistant, List.of()).analyze("Customer export", source, null, null, false);
        assertEquals("CSV", result.analysis().dataRequirements().get(0).delivery().targetType());
        assertTrue(result.analysis().findings().stream()
                .noneMatch(finding -> "XML_NOT_EXECUTABLE".equals(finding.code())));
    }

    @Test
    void unsupportedExplicitPredicateCannotBeSilentlyLostFromACompoundFilter() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        var result = engine(assistant, List.of()).analyze("Customer export", """
                Extract exactly 5 Customer records into XLSX.
                customer.status = 'ACTIVE' AND customer.country IN ('US', 'GB')
                """, null, null, false);
        assertTrue(result.analysis().dataRequirements().get(0).criteriaOverlay().criteria().isEmpty());
        assertTrue(result.analysis().findings().stream()
                .anyMatch(finding -> "EXPLICIT_CRITERIA_REQUIRES_CLARIFICATION".equals(finding.code())));
    }

    @Test
    void compilerQuestionForUnsupportedXmlRemainsVisible() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        var result = engine(assistant, List.of()).analyze("Customer export",
                "Extract exactly 5 Customer records and deliver XML output.", null, null, false);
        assertFalse(engine(assistant, List.of()).readyForReview(result.analysis()));
        assertTrue(result.analysis().questions().stream().anyMatch(question -> question.required()
                && question.text().contains("supported managed download format")));
    }

    @Test
    void plainRequestedFormatAndExplicitNoGenerationAreRespected() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        var result = engine(assistant, List.of()).analyze("Customer export",
                "Extract exactly 5 Customer records without synthetic data generation. I need XML.", null, null, false);
        assertEquals("EXTRACT", result.analysis().dataRequirements().get(0).mode());
        assertEquals("XML", result.analysis().dataRequirements().get(0).delivery().targetType());
        assertFalse(engine(assistant, List.of()).readyForReview(result.analysis()));
        assertTrue(result.analysis().findings().stream().anyMatch(finding -> "XML_NOT_EXECUTABLE".equals(finding.code())));
    }

    @Test
    void generationCannotDeclareGenericDataReadyForAnUncompiledNegativeCase() {
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection(null, null, false, "MANUAL")).thenReturn(Optional.empty());
        var result = engine(assistant, List.of()).analyze("Negative customer data",
                "Generate exactly 5 invalid Customer records and deliver XLSX output.", null, null, false);
        assertEquals("GENERATE", result.analysis().dataRequirements().get(0).mode());
        assertEquals("NEGATIVE", result.analysis().testCases().get(0).caseType());
        assertTrue(result.analysis().findings().stream().anyMatch(finding ->
                "GENERATION_SCENARIO_CONSTRAINTS_REVIEW_REQUIRED".equals(finding.code())
                        && "BLOCKER".equals(finding.severity())));
        assertFalse(engine(assistant, List.of()).readyForReview(result.analysis()));
    }

    @Test
    void modelCasesKeepIndependentCountsModesAndArchitectureMatches() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AiAssistantService assistant = mock(AiAssistantService.class);
        when(assistant.requirementModelSelection("local", "private-model", false, "MANUAL"))
                .thenReturn(Optional.of(new AiAssistantService.RequirementModelSelection("local", "private-model", "LOCAL", false)));
        var story = new RequirementContracts.Story("S-001", "Payments", "Existing failures and new accounts",
                List.of("Both scenarios have governed data"), List.of("SOURCE-SNAPSHOT"));
        var extractCase = new RequirementContracts.TestCase("TC-001", "S-001", "Existing failed customer payments",
                "NEGATIVE", "HIGH", List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        var generateCase = new RequirementContracts.TestCase("TC-002", "S-001", "Generate account fixtures",
                "BOUNDARY", "HIGH", List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        var design = new RequirementContracts.TestDesignDraft(List.of(story), List.of(extractCase, generateCase),
                List.of(new RequirementContracts.Question("BUSINESS", "When should the customer table transition to a closed state?",
                        true, "REQUIREMENT", List.of())), List.of());
        var delivery = new RequirementContracts.Delivery("XLSX", "Managed ForgeTDM artifact", null, null,
                null, false, List.of());
        var extraction = new RequirementContracts.DataRequirement("D1", "TC-001", "EXTRACT", List.of("Customer"),
                3L, null, null, new RequirementContracts.CriteriaOverlay(List.of(), true), "INHERIT", delivery, List.of(), List.of());
        var generation = new RequirementContracts.DataRequirement("D2", "TC-002", "GENERATE", List.of("Account"),
                17L, null, null, new RequirementContracts.CriteriaOverlay(List.of(), true), "INHERIT", delivery, List.of(), List.of());
        when(assistant.completeStructuredRequirementWithDiagnostics(anyString(), anyString(), anyString(), anyString(),
                anyBoolean(), anyString(), any())).thenReturn(completion(json.writeValueAsString(design)),
                completion(json.writeValueAsString(new RequirementContracts.DataPlanDraft(List.of(extraction, generation), List.of(), List.of()))));
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(architectures.listArchitectures()).thenReturn(List.of(
                new EntityArchitectureService.ArchitectureSummary(7L, "Customer", "Customer data", "Banking", "PUBLISHED", 1, 1, 1, 1, Instant.now(), Instant.now()),
                new EntityArchitectureService.ArchitectureSummary(8L, "Account", "Account data", "Banking", "PUBLISHED", 1, 1, 2, 1, Instant.now(), Instant.now())));
        for (long id : List.of(7L, 8L)) {
            String name = id == 7L ? "Customer" : "Account";
            String action = id == 7L ? "PASSTHROUGH" : "GENERATE";
            var rule = new EntityArchitectureService.FieldRule("field-" + id, "core", name.toLowerCase(), "id",
                    null, "INTEGER", null, null, null, action, null, null, null,
                    id == 7L ? null : "SEQUENCE", null, null, 1.0, "PUBLISHED", null, null, null);
            var workspace = new EntityArchitectureService.WorkspaceRequest(name, "", "Banking", null,
                    List.of(), List.of(), List.of(rule), List.of(), json.createObjectNode(), List.of(), action, "published");
            when(architectures.getVersion(id, 1)).thenReturn(new EntityArchitectureService.VersionResponse(id, 1,
                    "PUBLISHED", action, "published", "architect", Instant.now(), workspace));
        }
        var engine = new RequirementAnalysisEngine(assistant, mock(ForgeIntelligenceStoreService.class), architectures,
                new RequirementCapabilityMatrix(), json);
        var result = engine.analyze("Customer and Account tests", """
                Deliver XLSX artifacts using the published privacy rules.
                TC-1: Extract exactly 3 Customer records.
                TC-2: Generate exactly 17 Account records.
                """, "local", "private-model", false);
        assertEquals(List.of(3L, 17L), result.analysis().dataRequirements().stream().map(RequirementContracts.DataRequirement::rootRecordCount).toList());
        assertEquals(List.of("EXTRACT", "GENERATE"), result.analysis().dataRequirements().stream().map(RequirementContracts.DataRequirement::mode).toList());
        assertEquals(List.of(7L, 8L), result.analysis().entityMatches().stream().map(RequirementContracts.EntityMatch::entityId).toList());
        assertTrue(result.analysis().entityMatches().stream().allMatch(match -> "MATCHED".equals(match.status())));
        assertTrue(result.analysis().findings().stream().noneMatch(finding -> "CROSS_APPLICATION_KEY_MANIFEST_REQUIRED".equals(finding.code())));
        assertTrue(result.analysis().questions().stream().anyMatch(question -> question.text().contains("transition to a closed state")));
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

    private static AiAssistantService.StructuredRequirementCompletion completion(String content) {
        return new AiAssistantService.StructuredRequirementCompletion(content,
                new LlmClient.CompletionDiagnostic("COMPLETED", null, null, null, null, null));
    }
}
