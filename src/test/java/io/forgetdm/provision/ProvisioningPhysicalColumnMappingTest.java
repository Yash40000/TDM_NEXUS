package io.forgetdm.provision;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProvisioningPhysicalColumnMappingTest {

    @Test
    void approvedProjectionRenamesColumnsAndDoesNotFallBackToUnreviewedSameNameTarget() {
        List<ProvisioningService.ColumnPlan> plans = ProvisioningService.buildColumnPlans(
                "customers", "CUSTOMER_COPY",
                List.of("customer_id", "email"),
                List.of("CUSTOMER_ID", "EMAIL", "EMAIL_HASH"),
                Map.of(), Map.of(),
                Map.of("customer_id", "customer_id", "email_hash", "email"));

        assertEquals(List.of("CUSTOMER_ID", "EMAIL_HASH"),
                plans.stream().map(ProvisioningService.ColumnPlan::targetColumn).toList());
        assertEquals(List.of("customer_id", "email"),
                plans.stream().map(ProvisioningService.ColumnPlan::sourceColumn).toList());
        assertFalse(plans.stream().anyMatch(plan -> "EMAIL".equals(plan.targetColumn())),
                "an unmapped same-name target must not bypass the approved projection");
    }

    @Test
    void legacyPlanWithoutExplicitProjectionStillUsesSameNameMatching() {
        List<ProvisioningService.ColumnPlan> plans = ProvisioningService.buildColumnPlans(
                "customers", "CUSTOMER_COPY",
                List.of("customer_id", "email"),
                List.of("CUSTOMER_ID", "EMAIL"),
                Map.of(), Map.of(), null);

        assertEquals(List.of("CUSTOMER_ID", "EMAIL"),
                plans.stream().map(ProvisioningService.ColumnPlan::targetColumn).toList());
    }

    @Test
    void staleApprovedSourceColumnFailsBeforeRowsAreWritten() {
        ApiException failure = assertThrows(ApiException.class, () ->
                ProvisioningService.resolveExplicitTargetColumns(
                        "customers", "CUSTOMER_COPY",
                        List.of("customer_id"), List.of("CUSTOMER_ID"),
                        Map.of("customer_id", "missing_source")));

        assertTrue(failure.getMessage().contains("customers.missing_source"));
        assertTrue(failure.getMessage().contains("Rebuild the execution plan"));
    }

    @Test
    void staleApprovedTargetColumnFailsBeforeRowsAreWritten() {
        ApiException failure = assertThrows(ApiException.class, () ->
                ProvisioningService.resolveExplicitTargetColumns(
                        "customers", "CUSTOMER_COPY",
                        List.of("customer_id"), List.of("CUSTOMER_ID"),
                        Map.of("MISSING_TARGET", "customer_id")));

        assertTrue(failure.getMessage().contains("CUSTOMER_COPY.MISSING_TARGET"));
        assertTrue(failure.getMessage().contains("Rebuild the execution plan"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void explicitOmitDecisionIsExcludedFromTheTargetInsertProjection() throws Exception {
        JsonNode spec = new ObjectMapper().readTree("""
                {"targetColumnMappings":[
                  {"sourceTable":"customers","targetTable":"CUSTOMER_COPY","sourceColumn":"customer_id","targetColumn":"CUSTOMER_ID","mappingAction":"MAP"},
                  {"sourceTable":"customers","targetTable":"CUSTOMER_COPY","sourceColumn":"legacy_note","targetColumn":null,"mappingAction":"OMIT_DEFAULT"}
                ]}
                """);
        var parser = ProvisioningService.class.getDeclaredMethod(
                "targetColumnProjection", JsonNode.class, Map.class);
        parser.setAccessible(true);
        Object projection = parser.invoke(null, spec, Map.of("customers", "CUSTOMER_COPY"));
        var tableProjection = projection.getClass().getDeclaredMethod("forSourceTable", String.class);
        tableProjection.setAccessible(true);
        Map<String, String> allowedTargets = (Map<String, String>) tableProjection.invoke(projection, "customers");

        List<ProvisioningService.ColumnPlan> plans = ProvisioningService.buildColumnPlans(
                "customers", "CUSTOMER_COPY",
                List.of("customer_id", "legacy_note"),
                List.of("CUSTOMER_ID"),
                Map.of(), Map.of(), allowedTargets);

        assertEquals(List.of("CUSTOMER_ID"),
                plans.stream().map(ProvisioningService.ColumnPlan::targetColumn).toList());
        assertEquals(List.of("customer_id"),
                plans.stream().map(ProvisioningService.ColumnPlan::sourceColumn).toList());
        assertFalse(plans.stream().anyMatch(plan -> "legacy_note".equalsIgnoreCase(plan.sourceColumn())),
                "OMIT_DEFAULT must not silently fall back into the generated INSERT projection");
    }
}
