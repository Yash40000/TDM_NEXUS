package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LogicalXmlMaskerTest {
    @Test void bundledDemoMatchesExecutedInputsAndKeepsDictionarySeparate() {
        var demo = TemenosCustomerAccountPilot.demo();
        var run = TemenosCustomerAccountPilot.run();
        assertEquals(5, demo.samples().size());
        assertEquals(8, demo.dictionary().size());
        for (int i = 0; i < demo.samples().size(); i++) {
            assertEquals(demo.samples().get(i).xml(), run.records().get(i).before());
            assertFalse(demo.samples().get(i).xml().contains("CUSTOMER.NAME"));
            for (var evidence : run.records().get(i).evidence()) {
                String application = run.records().get(i).application();
                assertTrue(demo.dictionary().stream().anyMatch(m -> m.application().equals(application)
                        && m.logicalField().equals(evidence.field()) && m.selector().equals(evidence.selector())));
            }
        }
    }
    private final MaskingEngine engine = new MaskingEngine("fixture");
    private LogicalXmlMasker.Rule rule(String field, String selector, String value) { return new LogicalXmlMasker.Rule(field, selector, "FIXED", "test.domain", value, null, 1, 10); }
    @Test void namedFieldsRemainDistinctWhenReordered() {
        String source = "<temenosRecord><field name='BALANCE'><value>125000.50</value></field><field name='EMAIL.ADDRESS'><value>original@example.test</value></field></temenosRecord>";
        var result = LogicalXmlMasker.mask(source, List.of(rule("EMAIL", "/temenosRecord/field[@name='EMAIL.ADDRESS']/value", "masked@example.test")), Map.of(), engine);
        assertTrue(result.xml().contains("125000.50")); assertFalse(result.xml().contains("original@example.test"));
        assertEquals(1, result.evidence().get(0).matched());
    }
    @Test void exactPositionsAreNotSilentlyPromotedToWildcards() {
        var result = LogicalXmlMasker.mask("<row><c2 m='1'>A</c2><c2 m='2'>B</c2></row>", List.of(rule("SECOND", "/row/c2[2]", "MASKED")), Map.of(), engine);
        var doc = LogicalXmlMasker.parse(result.xml());
        assertEquals("A", doc.getElementsByTagName("c2").item(0).getTextContent());
        assertEquals("MASKED", doc.getElementsByTagName("c2").item(1).getTextContent());
    }
    @Test void namespaceIdentityAndSparseMultivaluesArePreserved() {
        var result = LogicalXmlMasker.mask("<r xmlns:a='urn:a' xmlns:b='urn:b'><a:value m='3'>A</a:value><b:value>B</b:value></r>",
                List.of(rule("A", "/r/a:value[@m='3']", "SAFE")), Map.of("a", "urn:a"), engine);
        var d = LogicalXmlMasker.parse(result.xml());
        assertEquals("SAFE", d.getElementsByTagNameNS("urn:a", "value").item(0).getTextContent());
        assertEquals("B", d.getElementsByTagNameNS("urn:b", "value").item(0).getTextContent());
    }
    @Test void rejectsMissingOverlappingContainerAndUnsafeSelectors() {
        for (String selector : List.of("/row/missing", "//c1", "/row", "/row/c1 | /row/c2", "/row/@id"))
            assertThrows(IllegalArgumentException.class, () -> LogicalXmlMasker.mask("<row><c1>A</c1></row>", List.of(rule("X", selector, "safe")), Map.of(), engine));
        assertThrows(IllegalArgumentException.class, () -> LogicalXmlMasker.mask("<row><c1>A</c1></row>",
                List.of(rule("A", "/row/c1", "one"), rule("B", "/row/c1[1]", "two")), Map.of(), engine));
    }
    @Test void rejectsDtdMalformedAndOverLimitPayloads() {
        for (String xml : List.of("<!DOCTYPE r [<!ENTITY e SYSTEM 'file:///secret'>]><r>&e;</r>", "<r>", "x".repeat(1_000_001), "<r>".repeat(65) + "</r>".repeat(65)))
            assertThrows(IllegalArgumentException.class, () -> LogicalXmlMasker.parse(xml));
    }
    @Test void validatesAllDeclaredFieldsBeyondLegacyDiscoveryLimit() {
        String xml = "<row>" + "<c1>A</c1>".repeat(300) + "</row>";
        var result = LogicalXmlMasker.mask(xml, List.of(new LogicalXmlMasker.Rule("ALL", "/row/c1", "FIXED", "demo", "B", null, 300, 300)), Map.of(), engine);
        assertEquals(300, result.evidence().get(0).matched());
    }
    @Test void legacyNamedWrappersAreBlockedAndStrictV2Works() {
        String xml = "<r><field name='EMAIL'><value>A</value></field></r>";
        var spec = new StructuredMaskingCodec.RuleSpec("$/r[1]/field[1]/value[1]", "FIXED", "demo", "B", null);
        assertThrows(IllegalArgumentException.class, () -> engine.maskStructured(StructuredMaskingCodec.encode("XML", List.of(spec)), xml, new MaskContext(1)));
        var strict = new StructuredMaskingCodec.RuleSpec("/r/field[@name='EMAIL']/value", "FIXED", "demo", "B", null);
        assertTrue(engine.maskStructured(StructuredMaskingCodec.encode("XML_V2", List.of(strict)), xml, new MaskContext(1)).contains(">B<"));
    }
    @Test void legacyPositionalXmlCannotBypassDictionaryReview() {
        var spec = new StructuredMaskingCodec.RuleSpec("$/row/c1[1]", "FIXED", "demo", "B", null);
        assertThrows(IllegalArgumentException.class, () -> engine.maskStructured(
                StructuredMaskingCodec.encode("XML", List.of(spec)), "<row><c1>A</c1><c1>C</c1></row>", new MaskContext(1)));
    }
    @Test void customerAccountPilotIsDeterministicAndNeverClaimsApplicationCertification() {
        var first = TemenosCustomerAccountPilot.run();
        assertEquals(first, TemenosCustomerAccountPilot.run());
        assertFalse(first.databaseWritten()); assertTrue(first.synthetic()); assertEquals(5, first.records().size());
        assertEquals("PASSED", first.checks().get("relationships"));
    }
}
