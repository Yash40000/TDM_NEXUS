package io.forgetdm.businessentity;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BusinessEntityCriteriaProvenanceTest {
    @Test
    void architectureOnlyKeepsItsValidatedOriginAndMetadata() {
        Map<String, Object> criterion = Map.of("table", "accounts", "filter", "status = 'ACTIVE'",
                "source", "ENTITY_ARCHITECTURE_VALIDATED", "architectureVersion", 7);

        Map<String, Object> row = merge(List.of(criterion)).get(0);

        assertEquals("ENTITY_ARCHITECTURE_VALIDATED", row.get("source"));
        assertEquals("status = 'ACTIVE'", row.get("filter"));
        assertEquals(7, row.get("architectureVersion"));
    }

    @Test
    void approvedRequirementOnlyDoesNotInventArchitectureCriteria() {
        Map<String, Object> criterion = Map.of("table", "accounts", "filter", "balance > 100",
                "source", "APPROVED_REQUIREMENT", "applicationId", "core", "datasetId", 11L);

        Map<String, Object> row = merge(List.of(criterion)).get(0);

        assertEquals("APPROVED_REQUIREMENT", row.get("source"));
        assertEquals("core", row.get("applicationId"));
        assertEquals(11L, row.get("datasetId"));
    }

    @Test
    void combinedFiltersAreAndedAndLaterApprovedMetadataIsRetained() {
        Map<String, Object> architecture = Map.of("table", "accounts", "filter", "status = 'ACTIVE'",
                "source", "ENTITY_ARCHITECTURE_VALIDATED", "architectureVersion", 7);
        Map<String, Object> approved = Map.of("table", "ACCOUNTS", "filter", "balance > 100",
                "source", "APPROVED_REQUIREMENT", "applicationId", "core", "datasetId", 11L, "approvalId", 21L);

        List<Map<String, Object>> result = merge(List.of(architecture, approved));

        assertEquals(1, result.size());
        Map<String, Object> row = result.get(0);
        assertEquals("ENTITY_ARCHITECTURE_AND_APPROVED_REQUIREMENT", row.get("source"));
        assertEquals("(status = 'ACTIVE') AND (balance > 100)", row.get("filter"));
        assertEquals("accounts", row.get("table"));
        assertEquals("core", row.get("applicationId"));
        assertEquals(11L, row.get("datasetId"));
        assertEquals(21L, row.get("approvalId"));
        assertEquals(7, row.get("architectureVersion"));
        assertEquals("ENTITY_ARCHITECTURE_VALIDATED", architecture.get("source"));
        assertFalse(architecture.containsKey("datasetId"), "Frozen inputs must not be mutated");
    }

    @Test
    void multipleFiltersFromOneOriginDoNotClaimTwoOrigins() {
        Map<String, Object> first = Map.of("table", "accounts", "filter", "balance > 100", "source", "APPROVED_REQUIREMENT");
        Map<String, Object> second = Map.of("table", "accounts", "filter", "currency = 'USD'", "source", "APPROVED_REQUIREMENT");

        Map<String, Object> row = merge(List.of(first, second)).get(0);

        assertEquals("APPROVED_REQUIREMENT", row.get("source"));
        assertEquals("(balance > 100) AND (currency = 'USD')", row.get("filter"));
    }

    @Test
    void equalFiltersStillKeepEvidenceOfBothOriginsWithoutDuplicatingPredicate() {
        Map<String, Object> architecture = Map.of("table", "accounts", "filter", "balance > 100", "source", "ENTITY_ARCHITECTURE_VALIDATED");
        Map<String, Object> approved = Map.of("table", "accounts", "filter", "balance > 100", "source", "APPROVED_REQUIREMENT");

        Map<String, Object> row = merge(List.of(architecture, approved)).get(0);

        assertEquals("ENTITY_ARCHITECTURE_AND_APPROVED_REQUIREMENT", row.get("source"));
        assertEquals("balance > 100", row.get("filter"));
    }

    @Test
    void blankCriteriaDoNotAddFalseOriginAndUnlabelledCriteriaDoNotInventApproval() {
        Map<String, Object> architecture = Map.of("table", "accounts", "filter", "balance > 100", "source", "ENTITY_ARCHITECTURE_VALIDATED");
        Map<String, Object> emptyApproved = Map.of("table", "accounts", "filter", " ", "source", "APPROVED_REQUIREMENT");
        assertEquals("ENTITY_ARCHITECTURE_VALIDATED", merge(List.of(architecture, emptyApproved)).get(0).get("source"));

        Map<String, Object> unlabelled = new LinkedHashMap<>();
        unlabelled.put("table", "accounts");
        unlabelled.put("filter", "balance > 100");
        assertFalse(merge(List.of(unlabelled)).get(0).containsKey("source"));
        assertTrue(merge(null).isEmpty());
    }

    private static List<Map<String, Object>> merge(List<Map<String, Object>> criteria) {
        return ReflectionTestUtils.invokeMethod(BusinessEntityEnterpriseService.class, "mergeTableCriteria", criteria);
    }
}
