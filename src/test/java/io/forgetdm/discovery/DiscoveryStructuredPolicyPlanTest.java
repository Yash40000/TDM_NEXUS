package io.forgetdm.discovery;

import io.forgetdm.core.mask.StructuredMaskingCodec;
import io.forgetdm.core.util.PiiPatterns;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DiscoveryStructuredPolicyPlanTest {

    @Test void namedFieldInspectionReviewAndMaskingRetainExactSelectors() {
        String xml = "<r><field name='EMAIL.ADDRESS'><value>original@example.test</value></field><field name='BALANCE'><value>125000.50</value></field></r>";
        var inspection = StructuredValueInspector.inspect(xml);
        String selector = inspection.leaves().get(0).path();
        ClassificationEntity classification = new ClassificationEntity();
        classification.setContentFormat(inspection.format().name());
        classification.setLogicalPaths(selector + " [EMAIL]");
        classification.setStructuredReview(StructuredReviewCodec.encode(java.util.List.of(
                new StructuredReviewCodec.Field(selector, "EMAIL", .99, null, "APPROVED", "FIXED", "safe@example.test", null))));
        String plan = DiscoveryService.structuredMaskingPlan(classification, PiiPatterns.SUGGESTED);
        assertEquals(selector, StructuredMaskingCodec.decode(plan).rules().get(0).selector());
        String masked = new io.forgetdm.core.mask.MaskingEngine("fixture").maskStructured(plan, xml, new io.forgetdm.core.mask.MaskContext(1));
        assertTrue(masked.contains("safe@example.test"));
        assertTrue(masked.contains("125000.50"));
        assertFalse(masked.contains("original@example.test"));
    }

    @Test void partialDiscoveryAndOmittedEvidenceCannotCompile() {
        var inspection = StructuredValueInspector.inspect("<r>" + "<email>a@example.test</email>".repeat(300) + "</r>");
        assertEquals("XML_PARTIAL", DiscoveryService.discoveryFormat(inspection.format(), java.util.List.of(inspection), java.util.Map.of(), "$/r[1]/email[1] [EMAIL]"));
        var small = StructuredValueInspector.inspect("<r><email>a@example.test</email><email>b@example.test</email></r>");
        var paths = new java.util.LinkedHashSet<>(small.leaves().stream().map(StructuredValueInspector.Leaf::path).toList());
        assertEquals("XML_PARTIAL", DiscoveryService.discoveryFormat(small.format(), java.util.List.of(small), java.util.Map.of("EMAIL", paths), "$/r[1]/email[1] [EMAIL]"));
        for (String format : java.util.List.of("XML_PARTIAL", "XML_V2_PARTIAL", "XML_UNRESOLVED_NAMESPACE", "XML_UNRESOLVED_SELECTOR", "XML_UNRESOLVED_DICTIONARY")) {
            var classification = new ClassificationEntity();
            classification.setContentFormat(format);
            classification.setLogicalPaths("/r/email [EMAIL]");
            assertThrows(io.forgetdm.common.ApiException.class, () -> DiscoveryService.structuredMaskingPlan(classification, PiiPatterns.SUGGESTED));
        }
    }

    @Test
    void compilesAllApprovedLogicalPathsIntoOnePhysicalColumnPlan() {
        ClassificationEntity classification = new ClassificationEntity();
        classification.setContentFormat("TEMENOS");
        classification.setLogicalPaths("$/FM[2]/NAME [FULL_NAME]; $/FM[3]/VM[1]/ID.NO [TAX_ID]");

        String encoded = DiscoveryService.structuredMaskingPlan(classification, PiiPatterns.SUGGESTED);
        StructuredMaskingCodec.Config config = StructuredMaskingCodec.decode(encoded);

        assertNotNull(encoded);
        assertEquals("TEMENOS", config.format());
        assertEquals(2, config.rules().size());
        assertEquals("FULL_NAME", config.rules().get(0).function());
        assertEquals("pii.full_name", config.rules().get(0).salt());
        assertEquals("NATIONAL_ID", config.rules().get(1).function());
    }

    @Test
    void compilesOnlyLogicalFieldsApprovedByTheAnalyst() {
        ClassificationEntity classification = new ClassificationEntity();
        classification.setContentFormat("XML");
        classification.setLogicalPaths("$/Customer/FirstName[1] [FIRST_NAME]; $/Customer/Email[1] [EMAIL]");
        classification.setStructuredReview(StructuredReviewCodec.encode(java.util.List.of(
                new StructuredReviewCodec.Field("$/Customer/FirstName[1]", "FIRST_NAME", 0.99,
                        "Yeshpal", "APPROVED", "FIRST_NAME", "PROPER", null),
                new StructuredReviewCodec.Field("$/Customer/Email[1]", "EMAIL", 0.99,
                        "yeshpal@example.test", "REJECTED", "EMAIL", "NAME_SAFE", "SAFE_DOMAIN")
        )));

        String encoded = DiscoveryService.structuredMaskingPlan(classification, PiiPatterns.SUGGESTED);
        StructuredMaskingCodec.Config config = StructuredMaskingCodec.decode(encoded);

        assertEquals(1, config.rules().size());
        assertEquals("$/Customer/FirstName[*]", config.rules().get(0).selector());
        assertEquals("FIRST_NAME", config.rules().get(0).function());
    }
}
