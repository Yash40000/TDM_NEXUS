package io.forgetdm.ai.requirement;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequirementCapabilityMatrixTest {
    private final RequirementCapabilityMatrix matrix = new RequirementCapabilityMatrix();

    @Test
    void honestlyBlocksXmlAndNonDatabaseExtractionWithHumanMessages() {
        var xml = matrix.assess(requirement("GENERATE", "XML", "Managed ForgeTDM artifact",
                "application/xml", List.of()), 1, true);
        assertFalse(xml.delivery().supported());
        assertTrue(xml.delivery().blockers().stream().anyMatch(message -> message.contains("XML/XSD")));
        assertTrue(xml.findings().stream().anyMatch(finding -> "XML_NOT_EXECUTABLE".equals(finding.code())));

        var extraction = matrix.assess(requirement("EXTRACT", "CSV", "Managed ForgeTDM artifact",
                "text/csv", List.of()), 2, true);
        assertFalse(extraction.delivery().supported());
        assertTrue(extraction.findings().stream()
                .anyMatch(finding -> "DATASCOPE_RECEIVER_UNSUPPORTED".equals(finding.code())));
    }

    @Test
    void permitsOnlyARealCurrentGeneratedJsonCombination() {
        var assessment = matrix.assess(requirement("GENERATE", "JSON", "Managed ForgeTDM artifact",
                "application/json", List.of()), 1, true);
        assertTrue(assessment.delivery().supported());
        assertTrue(assessment.delivery().blockers().isEmpty());
        assertTrue("UTF-8".equals(assessment.delivery().serialization().encoding()));
    }

    @Test
    void httpsSyntaxNeverAuthorizesReceiverAndCriteriaRemainProposalOnly() {
        var http = matrix.assess(requirement("GENERATE", "HTTP_API", "https://receiver.example.test/tdm",
                "application/json", List.of()), 1, true);
        assertFalse(http.delivery().supported());
        assertTrue(http.findings().stream()
                .anyMatch(finding -> "HTTP_RECEIVER_POLICY_UNRESOLVED".equals(finding.code())));

        var criterion = new RequirementContracts.Criterion("customer.status", "IN", null,
                List.of("ACTIVE"), false);
        var unresolved = matrix.assess(requirement("GENERATE", "DATABASE", "QA target",
                "application/vnd.forgetdm.database-rows", List.of(criterion)), 2, false);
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
                .anyMatch(finding -> "UNMASKED_PII_REQUIRES_EXCEPTION".equals(finding.code())));
    }

    @Test
    void arbitraryDatabaseAndFileDestinationStringsAreNotResolvedReceivers() {
        var database = matrix.assess(requirement("GENERATE", "DATABASE", "prod01",
                "application/vnd.forgetdm.database-rows", List.of()), 1, true);
        assertFalse(database.delivery().supported());
        assertTrue(database.findings().stream()
                .anyMatch(finding -> "DATABASE_TARGET_UNPINNED".equals(finding.code())));

        var bucket = matrix.assess(requirement("GENERATE", "JSON", "s3://customer-bucket/output",
                "application/json", List.of()), 2, true);
        assertFalse(bucket.delivery().supported());
        assertTrue(bucket.findings().stream()
                .anyMatch(finding -> "FILE_RECEIVER_UNSUPPORTED".equals(finding.code())));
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
                new RequirementContracts.CriteriaOverlay(criteria, true), "SYNTHETIC", delivery,
                List.of(), List.of());
    }
}
