package io.forgetdm.discovery;

import io.forgetdm.core.temenos.TemenosCodec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredValueInspectorTest {
    @Test void inheritsNamedFieldMeaningWithoutClassifyingTheLabelAsPii() {
        var inspected = StructuredValueInspector.inspect("<r><field name='EMAIL.ADDRESS' position='11'><value>a@example.test</value></field><field name='ACCOUNT.BALANCE'><value>125000.50</value></field></r>");
        assertEquals(2, inspected.leaves().size());
        assertEquals(StructuredValueInspector.Format.XML_V2, inspected.format());
        assertEquals("/r[1]/field[@name='EMAIL.ADDRESS']/value[1]", inspected.leaves().get(0).path());
        assertEquals("email", inspected.leaves().get(0).semanticName());
        assertEquals("account_balance", inspected.leaves().get(1).semanticName());
        assertFalse(inspected.truncated());
    }

    @Test void unresolvedLabelsAndNamespacesCannotBecomeLegacyWildcardPlans() {
        assertEquals(StructuredValueInspector.Format.XML_UNRESOLVED_SELECTOR,
                StructuredValueInspector.inspect("<r><field name='unsafe label'><value>A</value></field></r>").format());
        assertEquals(StructuredValueInspector.Format.XML_UNRESOLVED_NAMESPACE,
                StructuredValueInspector.inspect("<r xmlns='urn:example'><email>a@example.test</email></r>").format());
    }

    @Test void reportsIncompleteCoverageRatherThanClaimingAllLeaves() {
        var result = StructuredValueInspector.inspect("<r>" + "<c1>value</c1>".repeat(300) + "</r>");
        assertTrue(result.truncated());
        assertEquals(256, result.leaves().size());
        assertEquals(null, result.leaves().get(0).semanticName());
    }

    @Test void positionalTagsRequireDictionaryEvenWhenValuesLookLikePii() {
        var inspected = StructuredValueInspector.inspect("<row id='000123'><c1>a@example.test</c1><c2 m='3'>Jordan Mercer</c2></row>");
        assertEquals(StructuredValueInspector.Format.XML_UNRESOLVED_DICTIONARY, inspected.format());
        var email = inspected.leaves().stream().filter(l -> l.value().equals("a@example.test")).findFirst().orElseThrow();
        assertEquals(null, email.semanticName());
        assertEquals("$/row[1]/c1[1]", email.path());
    }

    @Test
    void decodesTemenosMarksAndKeyValueLeavesWithLogicalPaths() {
        String value = "RECID=CUSTOMER-1" + TemenosCodec.FM
                + "NAME=Jordan Mercer" + TemenosCodec.FM
                + "ID.NO=28123456789" + TemenosCodec.VM + "P123456789";

        StructuredValueInspector.Inspection inspection = StructuredValueInspector.inspect(value);

        assertEquals(StructuredValueInspector.Format.TEMENOS, inspection.format());
        assertEquals(List.of("$/FM[1]/RECID", "$/FM[2]/NAME", "$/FM[3]/VM[1]/ID.NO",
                        "$/FM[3]/VM[2]/ID.NO"),
                inspection.leaves().stream().map(StructuredValueInspector.Leaf::path).toList());
        assertEquals("full_name", inspection.leaves().get(1).semanticName());
        assertEquals("national_id", inspection.leaves().get(2).semanticName());
        assertEquals("national_id", inspection.leaves().get(3).semanticName());
        assertFalse(inspection.truncated());
    }

    @Test
    void securelyExtractsXmlTextAndAttributesWithoutExpandingDoctype() {
        String xml = "<Document><Party role=\"debtor\"><EmailAddress>jordan@example.test</EmailAddress>"
                + "<PhoneNumber>+97455551234</PhoneNumber></Party></Document>";

        StructuredValueInspector.Inspection inspection = StructuredValueInspector.inspect(xml);

        assertEquals(StructuredValueInspector.Format.XML, inspection.format());
        assertTrue(inspection.leaves().stream().anyMatch(leaf -> leaf.path().endsWith("/@role")
                && leaf.value().equals("debtor")));
        assertTrue(inspection.leaves().stream().anyMatch(leaf -> leaf.semanticName().equals("email")
                && leaf.value().equals("jordan@example.test")));

        String xxe = "<!DOCTYPE x [<!ENTITY ext SYSTEM \"file:///does-not-read\">]><x>&ext;</x>";
        StructuredValueInspector.Inspection rejected = StructuredValueInspector.inspect(xxe);
        assertEquals(StructuredValueInspector.Format.SCALAR, rejected.format());
        assertTrue(rejected.leaves().get(0).value().contains("DOCTYPE"));
    }
}
