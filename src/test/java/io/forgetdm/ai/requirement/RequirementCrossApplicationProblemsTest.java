package io.forgetdm.ai.requirement;

import io.forgetdm.businessentity.EntityArchitectureService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequirementCrossApplicationProblemsTest {

    private static EntityArchitectureService.VersionResponse version(
            List<EntityArchitectureService.Relationship> relationships,
            List<EntityArchitectureService.FieldRule> rules) {
        var workspace = new EntityArchitectureService.WorkspaceRequest("Customer", "Customer data", "Retail",
                new EntityArchitectureService.RootAnchor("core", "customers", "customer_id"),
                List.of(new EntityArchitectureService.ApplicationSlice("core", "Core", 1L, "Postgres", "public", List.of("customers")),
                        new EntityArchitectureService.ApplicationSlice("cards", "Cards", 2L, "Oracle", "CARDS", List.of("cardholders"))),
                relationships, rules, List.of(), null, List.of(), "MASK", "published");
        return new EntityArchitectureService.VersionResponse(7L, 3, "PUBLISHED", "MASK", "published", "architect",
                Instant.now(), workspace);
    }

    private static EntityArchitectureService.Relationship customerLink() {
        return new EntityArchitectureService.Relationship("customer-cardholder", "core", "customers", "customer_id",
                "cards", "cardholders", "core_customer_id", "PARENT_CHILD", "ENTITY_ARCHITECTURE", "AUTO",
                true, true, true);
    }

    @Test
    void linkedApplicationsWithMatchingKeyActionsHaveNoProblems() {
        assertEquals(List.of(), RequirementAnalysisEngine.crossApplicationProblems(version(List.of(customerLink()), List.of())));
    }

    @Test
    void unlinkedApplicationsAreReported() {
        List<String> problems = RequirementAnalysisEngine.crossApplicationProblems(version(List.of(), List.of()));

        assertTrue(problems.stream().anyMatch(p -> p.contains("No enabled relationship")));
    }

    @Test
    void oneSidedMaskingOfALinkedKeyIsReported() {
        var rule = new EntityArchitectureService.FieldRule("core-id", "core", "customers", "customer_id", null,
                "BIGINT", null, null, null, "MASK", "TOKENIZE", null, null, null, null, null,
                null, "MANUAL", null, null, null);

        List<String> problems = RequirementAnalysisEngine.crossApplicationProblems(
                version(List.of(customerLink()), List.of(rule)));

        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("MASK/TOKENIZE"));
    }

    @Test
    void unreadableVersionIsAProblem() {
        assertEquals(1, RequirementAnalysisEngine.crossApplicationProblems(null).size());
    }
}
