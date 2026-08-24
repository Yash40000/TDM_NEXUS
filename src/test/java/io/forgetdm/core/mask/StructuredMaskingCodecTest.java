package io.forgetdm.core.mask;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.core.temenos.TemenosCodec;
import org.junit.jupiter.api.Test;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredMaskingCodecTest {
    private final MaskingEngine engine = new MaskingEngine("structured-mask-test-secret");
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void selectivelyMasksTemenosLeavesAndPreservesEveryMark() {
        String config = StructuredMaskingCodec.encode("TEMENOS", List.of(
                new StructuredMaskingCodec.RuleSpec("$/FM[*]/NAME", "FULL_NAME", "pii.full_name", "FIRST LAST", "PROPER"),
                new StructuredMaskingCodec.RuleSpec("$/FM[*]/VM[*]/ID.NO", "NATIONAL_ID", "pii.tax_id", "GENERIC", "PRESERVE_FORMAT")
        ));
        String original = "RECID=CUSTOMER-1" + TemenosCodec.FM
                + "NAME=Jordan Mercer" + TemenosCodec.FM
                + "ID.NO=28123456789" + TemenosCodec.VM + "STATUS=ACTIVE";

        String masked = engine.maskStructured(config, original, new MaskContext(1));

        assertTrue(masked.startsWith("RECID=CUSTOMER-1" + TemenosCodec.FM + "NAME="));
        assertTrue(masked.endsWith(TemenosCodec.VM + "STATUS=ACTIVE"));
        assertNotEquals(original, masked);
        assertEquals(count(original, TemenosCodec.FM), count(masked, TemenosCodec.FM));
        assertEquals(count(original, TemenosCodec.VM), count(masked, TemenosCodec.VM));
        assertEquals(count(original, TemenosCodec.SVM), count(masked, TemenosCodec.SVM));
    }

    @Test
    void masksEveryOccurrenceOfAKeyedMultiValueAndKeepsTheKeyOnce() {
        String config = StructuredMaskingCodec.encode("TEMENOS", List.of(
                new StructuredMaskingCodec.RuleSpec("$/FM[*]/VM[*]/ID.NO", "NATIONAL_ID",
                        "pii.tax_id", "GENERIC", "PRESERVE_FORMAT")
        ));
        String original = "RECID=CUSTOMER-1" + TemenosCodec.FM
                + "ID.NO=28123456789" + TemenosCodec.VM + "P123456789";

        String masked = engine.maskStructured(config, original, new MaskContext(1));

        String values = masked.substring(masked.indexOf("ID.NO=") + 6);
        String[] parts = values.split(String.valueOf(TemenosCodec.VM), -1);
        assertEquals(2, parts.length);
        assertNotEquals("28123456789", parts[0]);
        assertNotEquals("P123456789", parts[1]);
        assertEquals(1, masked.split("ID.NO=", -1).length - 1);
    }

    @Test
    void sameSemanticValueMasksIdenticallyAsScalarTemenosAndXml() throws Exception {
        String name = "Jordan Mercer";
        String scalar = engine.mask(MaskFunction.FULL_NAME, "pii.full_name", name,
                "FIRST LAST", "PROPER", new MaskContext(1));
        String temenosConfig = StructuredMaskingCodec.encode("TEMENOS", List.of(
                new StructuredMaskingCodec.RuleSpec("$/FM[*]/NAME", "FULL_NAME", "pii.full_name", "FIRST LAST", "PROPER")
        ));
        String temenos = engine.maskStructured(temenosConfig,
                "RECID=CUSTOMER-1" + TemenosCodec.FM + "NAME=" + name, new MaskContext(1));
        assertEquals(scalar, temenos.substring(temenos.indexOf("NAME=") + 5));

        String xmlConfig = StructuredMaskingCodec.encode("XML", List.of(
                new StructuredMaskingCodec.RuleSpec("$/Document[*]/Party[*]/Name[*]", "FULL_NAME",
                        "pii.full_name", "FIRST LAST", "PROPER")
        ));
        String xml = engine.maskStructured(xmlConfig,
                "<Document><Party><Name>Jordan Mercer</Name><Balance>125.50</Balance></Party></Document>",
                new MaskContext(1));
        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals(scalar, document.getElementsByTagName("Name").item(0).getTextContent());
        assertEquals("125.50", document.getElementsByTagName("Balance").item(0).getTextContent());
    }

    @Test
    void rejectsXmlEntityDeclarationsInsteadOfLeakingExternalContent() {
        String config = StructuredMaskingCodec.encode("XML", List.of(
                new StructuredMaskingCodec.RuleSpec("$/x[*]", "REDACT", "pii.text", null, null)
        ));
        assertThrows(IllegalArgumentException.class, () -> engine.maskStructured(config,
                "<!DOCTYPE x [<!ENTITY ext SYSTEM 'file:///secret'>]><x>&ext;</x>", new MaskContext(1)));
    }

    @Test
    void masksJsonPathAndWildcardLeavesWithoutFlatteningTheDocument() throws Exception {
        String config = StructuredMaskingCodec.encode("JSON", List.of(
                new StructuredMaskingCodec.RuleSpec("$.customer.name", "FIXED", "pii.name", "Masked Person", null),
                new StructuredMaskingCodec.RuleSpec("$.customer.contacts[*].email", "FIXED", "pii.email", "masked@example.test", null)
        ));
        String original = "{\"customer\":{\"name\":\"Jordan Mercer\",\"contacts\":["
                + "{\"email\":\"jordan@example.com\",\"primary\":true},"
                + "{\"email\":\"j.mercer@example.com\",\"primary\":false}],\"tier\":3}}";

        JsonNode masked = json.readTree(engine.maskStructured(config, original, new MaskContext(1)));

        assertTrue(masked.path("customer").isObject());
        assertTrue(masked.path("customer").path("contacts").isArray());
        assertEquals("Masked Person", masked.at("/customer/name").asText());
        assertEquals("masked@example.test", masked.at("/customer/contacts/0/email").asText());
        assertEquals("masked@example.test", masked.at("/customer/contacts/1/email").asText());
        assertTrue(masked.at("/customer/contacts/0/primary").isBoolean());
        assertTrue(masked.at("/customer/tier").isIntegralNumber());
    }

    @Test
    void supportsJsonPointerDottedAndQuotedSelectorsWhilePreservingCompatibleScalarTypes() throws Exception {
        String config = StructuredMaskingCodec.encode("JSONB", List.of(
                new StructuredMaskingCodec.RuleSpec("/metrics/balance", "FIXED", "metric.balance", "42.50", null),
                new StructuredMaskingCodec.RuleSpec("flags.active", "FIXED", "flag.active", "false", null),
                new StructuredMaskingCodec.RuleSpec("items[1].code", "FIXED", "item.code", "MASKED", null),
                new StructuredMaskingCodec.RuleSpec("$['property.with.dot']", "FIXED", "pii.dot", "safe", null)
        ));
        String original = "{\"metrics\":{\"balance\":125.75},\"flags\":{\"active\":true},"
                + "\"items\":[{\"code\":\"A\"},{\"code\":\"B\"}],\"property.with.dot\":\"secret\"}";

        JsonNode masked = json.readTree(engine.maskStructured(config, original, new MaskContext(2)));

        assertTrue(masked.at("/metrics/balance").isNumber());
        assertEquals(0, new BigDecimal("42.50").compareTo(masked.at("/metrics/balance").decimalValue()));
        assertTrue(masked.at("/flags/active").isBoolean());
        assertFalse(masked.at("/flags/active").asBoolean());
        assertEquals("A", masked.at("/items/0/code").asText());
        assertEquals("MASKED", masked.at("/items/1/code").asText());
        assertEquals("safe", masked.path("property.with.dot").asText());
    }

    @Test
    void keepsNullAndContainersAndUsesAStringWhenANumericMaskIsIncompatible() throws Exception {
        String config = StructuredMaskingCodec.encode("JSON", List.of(
                new StructuredMaskingCodec.RuleSpec("$.account.number", "FIXED", "account.number", "not-a-number", null),
                new StructuredMaskingCodec.RuleSpec("$.account", "REDACT", "account.object", null, null),
                new StructuredMaskingCodec.RuleSpec("$.account.optional", "FIXED", "account.optional", "replacement", null)
        ));
        String original = "{\"account\":{\"number\":12345,\"optional\":null,\"tags\":[\"one\",\"two\"]}}";

        JsonNode masked = json.readTree(engine.maskStructured(config, original, new MaskContext(3)));

        assertTrue(masked.path("account").isObject());
        assertTrue(masked.at("/account/tags").isArray());
        assertTrue(masked.at("/account/number").isTextual());
        assertEquals("not-a-number", masked.at("/account/number").asText());
        assertTrue(masked.at("/account/optional").isNull());
    }

    @Test
    void rejectsMalformedJsonAndMalformedSelectors() {
        String validSelector = StructuredMaskingCodec.encode("JSON", List.of(
                new StructuredMaskingCodec.RuleSpec("$.name", "FIXED", "pii.name", "safe", null)
        ));
        assertThrows(IllegalArgumentException.class, () -> engine.maskStructured(
                validSelector, "{\"name\":", new MaskContext(1)));

        String brokenSelector = StructuredMaskingCodec.encode("JSON", List.of(
                new StructuredMaskingCodec.RuleSpec("$.items[", "FIXED", "pii.item", "safe", null)
        ));
        assertThrows(IllegalArgumentException.class, () -> engine.maskStructured(
                brokenSelector, "{\"items\":[\"secret\"]}", new MaskContext(1)));
    }

    private static long count(String value, char mark) {
        return value.chars().filter(ch -> ch == mark).count();
    }
}
