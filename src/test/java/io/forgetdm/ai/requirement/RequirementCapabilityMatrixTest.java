package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequirementCapabilityMatrixTest {
    private final RequirementCapabilityMatrix matrix = new RequirementCapabilityMatrix();

    @Test
    void strictModelSchemaSupportsPerCaseModesAndActionableClarificationCategories() {
        var schema = RequirementContracts.dataPlanSchema(new ObjectMapper());
        var modes = schema.at("/properties/dataRequirements/items/properties/mode/enum");
        assertEquals(List.of("EXTRACT", "GENERATE"), java.util.stream.StreamSupport.stream(modes.spliterator(), false)
                .map(value -> value.asText()).toList());
        var categories = schema.at("/properties/questions/items/properties/category/enum");
        var names = java.util.stream.StreamSupport.stream(categories.spliterator(), false)
                .map(value -> value.asText()).toList();
        assertTrue(names.containsAll(List.of("CRITERIA", "FORMAT")));
        assertEquals("INHERIT", schema.at("/properties/dataRequirements/items/properties/privacyMode/enum/0").asText());
    }

    @Test
    void blocksXmlButAllowsGovernedExistingDataCsv() {
        var xml = matrix.assess(requirement("EXTRACT", "XML", "Managed ForgeTDM artifact",
                "application/xml", List.of()), 1, true);
        assertFalse(xml.delivery().supported());
        assertTrue(xml.delivery().blockers().stream().anyMatch(message -> message.contains("XML/XSD")));
        assertTrue(xml.findings().stream().anyMatch(finding -> "XML_NOT_EXECUTABLE".equals(finding.code())));

        var extraction = matrix.assess(requirement("EXTRACT", "CSV", "Managed ForgeTDM artifact",
                "text/csv", List.of()), 2, true);
        assertTrue(extraction.delivery().supported());
        assertTrue(extraction.delivery().blockers().isEmpty());

        var xlsx = matrix.assess(requirement("EXTRACT", "XLSX", "Managed ForgeTDM artifact",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", List.of()), 3, true);
        assertTrue(xlsx.delivery().supported());
        assertTrue(xlsx.findings().stream().noneMatch(finding -> "XML_NOT_EXECUTABLE".equals(finding.code())));
    }

    @Test
    void approvedGenerationIsSupportedButUncompiledGenerationCriteriaRemainBlocked() {
        var assessment = matrix.assess(requirement("GENERATE", "JSON", "Managed ForgeTDM artifact",
                "application/json", List.of()), 1, true);
        assertTrue(assessment.delivery().supported());
        var constrained = matrix.assess(requirement("GENERATE", "JSON", "Managed ForgeTDM artifact",
                "application/json", List.of(new RequirementContracts.Criterion(
                        "customer.status", "EQ", "ACTIVE", List.of(), false))), 1, true);
        assertFalse(constrained.delivery().supported());
        assertTrue(constrained.findings().stream()
                .anyMatch(finding -> "GENERATION_CRITERIA_REVIEW_REQUIRED".equals(finding.code())));
    }

    @Test
    void httpsSyntaxNeverAuthorizesReceiverAndCriteriaRemainProposalOnly() {
        var http = matrix.assess(requirement("EXTRACT", "HTTP_API", "https://receiver.example.test/tdm",
                "application/json", List.of()), 1, true);
        assertFalse(http.delivery().supported());
        assertTrue(http.findings().stream()
                .anyMatch(finding -> "HTTP_RECEIVER_POLICY_UNRESOLVED".equals(finding.code())));

        var criterion = new RequirementContracts.Criterion("customer.status", "IN", null,
                List.of("ACTIVE"), false);
        var unresolved = matrix.assess(requirement("EXTRACT", "XLSX", "Managed ForgeTDM artifact",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", List.of(criterion)), 2, false);
        assertFalse(unresolved.delivery().supported());
        assertTrue(unresolved.findings().stream()
                .anyMatch(finding -> "CRITERIA_METADATA_VALIDATION_REQUIRED".equals(finding.code())));
    }

    @Test
    void unknownModeAndUnmaskedDataFailClosed() {
        RequirementContracts.DataRequirement requirement = requirement("DO_ANYTHING", "DATABASE", "QA target",
                "application/vnd.forgetdm.database-rows", List.of());
        requirement = new RequirementContracts.DataRequirement(requirement.id(), requirement.testCaseId(),
                requirement.mode(), requirement.businessEntityHints(), requirement.rootRecordCount(),
                requirement.estimatedRelatedRows(), requirement.dataNeeds(), requirement.criteriaOverlay(),
                "UNMASKED", requirement.delivery(), requirement.validations(), requirement.assumptions());
        var assessment = matrix.assess(requirement, 1, true);
        assertFalse(assessment.delivery().supported());
        assertTrue(assessment.findings().stream().anyMatch(finding -> "DATA_MODE_UNSUPPORTED".equals(finding.code())));
        assertTrue(assessment.findings().stream()
                .anyMatch(finding -> "PRIVACY_CONTROL_LOCKED".equals(finding.code())));
    }

    @Test
    void arbitraryDatabaseAndFileDestinationStringsAreNotResolvedReceivers() {
        var database = matrix.assess(requirement("EXTRACT", "DATABASE", "prod01",
                "application/vnd.forgetdm.database-rows", List.of()), 1, true);
        assertFalse(database.delivery().supported());
        assertTrue(database.findings().stream()
                .anyMatch(finding -> "DATABASE_TARGET_UNPINNED".equals(finding.code())));

        var bucket = matrix.assess(requirement("EXTRACT", "JSON", "s3://customer-bucket/output",
                "application/json", List.of()), 2, true);
        assertFalse(bucket.delivery().supported());
        assertTrue(bucket.findings().stream()
                .anyMatch(finding -> "FILE_RECEIVER_UNSUPPORTED".equals(finding.code())));
    }

    @Test
    void criterionShapesAndUnsupportedNegationFailClosedBeforeExecution() {
        var scalarPlusList = new RequirementContracts.Criterion("customer.status", "IN", "ACTIVE",
                List.of("ACTIVE"), false);
        var embeddedComma = new RequirementContracts.Criterion("customer.status", "IN", null,
                List.of("ACTIVE,LOCKED"), false);
        var notBetween = new RequirementContracts.Criterion("customer.age", "BETWEEN", null,
                List.of("18", "65"), true);
        var assessment = matrix.assess(requirement("EXTRACT", "XLSX", "Managed ForgeTDM artifact",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                List.of(scalarPlusList, embeddedComma, notBetween)), 1, true);

        assertFalse(assessment.delivery().supported());
        assertTrue(assessment.findings().stream()
                .anyMatch(finding -> "CRITERION_CARDINALITY_INVALID".equals(finding.code())));
        assertTrue(assessment.findings().stream()
                .anyMatch(finding -> "CRITERION_LIST_VALUE_AMBIGUOUS".equals(finding.code())));
        assertTrue(assessment.findings().stream()
                .anyMatch(finding -> "CRITERION_NEGATION_UNSUPPORTED".equals(finding.code())));
    }

    @Test
    void artifactFilenameCannotInjectHeadersOrFilesystemPaths() {
        RequirementContracts.DataRequirement baseline = requirement("EXTRACT", "XLSX",
                "Managed ForgeTDM artifact",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", List.of());
        RequirementContracts.Delivery unsafeDelivery = new RequirementContracts.Delivery(
                baseline.delivery().targetType(), baseline.delivery().destination(),
                "customer-data.xlsx\r\nX-Injected: true", baseline.delivery().mediaType(),
                baseline.delivery().serialization(), false, List.of());
        RequirementContracts.DataRequirement unsafe = new RequirementContracts.DataRequirement(
                baseline.id(), baseline.testCaseId(), baseline.mode(), baseline.businessEntityHints(),
                baseline.rootRecordCount(), baseline.estimatedRelatedRows(), baseline.dataNeeds(),
                baseline.criteriaOverlay(), baseline.privacyMode(), unsafeDelivery,
                baseline.validations(), baseline.assumptions());

        var assessment = matrix.assess(unsafe, 1, true);

        assertFalse(assessment.delivery().supported());
        assertTrue(assessment.findings().stream()
                .anyMatch(finding -> "UNSAFE_ARTIFACT_NAME".equals(finding.code())));
    }

    private static RequirementContracts.DataRequirement requirement(String mode, String target,
                                                                      String destination, String mediaType,
                                                                      List<RequirementContracts.Criterion> criteria) {
        var serialization = new RequirementContracts.Serialization("UTF-8", "DOCUMENT", ",",
                true, true, "NONE");
        var delivery = new RequirementContracts.Delivery(target, destination, null, mediaType,
                serialization, false, List.of());
        var needs = new RequirementContracts.DataNeeds(List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of());
        return new RequirementContracts.DataRequirement("DR-001", "TC-001", mode,
                List.of("Customer"), 10L, 20L, needs,
                new RequirementContracts.CriteriaOverlay(criteria, true), "INHERIT", delivery,
                List.of(), List.of());
    }
}
