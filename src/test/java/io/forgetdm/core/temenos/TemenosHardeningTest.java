package io.forgetdm.core.temenos;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.core.mask.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.forgetdm.core.temenos.TemenosWorkspace.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TemenosHardeningTest {
    final MaskingEngine engine = new MaskingEngine("fictional-hardening-test-secret");
    Definition demo() { return TemenosDemoDatabase.definition(1L, "BANK", "FTDM_DEMO_TEST", true); }
    Field token(String name, String path, String domain) { return new Field(name, path, "TOKENIZE", domain, null, null); }
    Definition rekeyed() {
        var d = demo(); List<Table> tables = new ArrayList<>();
        for (Table t : d.tables()) {
            List<Field> fields = t.fields().stream().map(f -> f.name().equals("CUSTOMER_ID") ? token(f.name(), f.selector(), "customer.key") : f.name().equals("ACCOUNT_ID") ? token(f.name(), f.selector(), "account.key") : f).toList();
            tables.add(new Table(t.name(), t.schema(), t.physical(), t.key(), t.payload(), t.view(), null, fields, token("RECID", "$RECID", t.name().toLowerCase(Locale.ROOT) + ".key")));
        }
        return new Definition(d.name(), d.dataSourceId(), tables, d.relationships(), d.root(), d.filterField(), d.operator(), d.value(), d.rootLimit());
    }
    @Test void tokenizedPhysicalKeysXmlIdsAndReferencesRemainConsistent() {
        var result = execute(rekeyed(), TemenosDemoDatabase.records(), engine);
        assertEquals(5, result.records().size());
        var customer = result.records().stream().filter(r -> r.table().equals("CUSTOMER")).findFirst().orElseThrow();
        assertTrue(customer.recid().startsWith("TKN_"));
        for (Output row : result.records()) {
            var xml = LogicalXmlMasker.parse(row.maskedXml());
            assertEquals(row.recid(), xml.getDocumentElement().getAttribute("id"));
            assertFalse(row.maskedXml().contains("000101"));
            if (row.table().equals("ACCOUNT")) assertEquals(customer.recid(), xml.getElementsByTagName("c1").item(0).getTextContent());
            if (row.table().equals("TRANSACTION")) assertTrue(result.records().stream().filter(r -> r.table().equals("ACCOUNT")).anyMatch(r -> r.recid().equals(xml.getElementsByTagName("c1").item(0).getTextContent())));
        }
        assertEquals(result.records(), execute(rekeyed(), TemenosDemoDatabase.records(), engine).records());
        assertEquals("PASSED", result.checks().get("Post-mask declared relationships"));
        assertEquals("NOT_VERIFIED", result.checks().get("Temenos application / COB"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("length/format")));
    }
    @Test void endpointPolicyMismatchIsRejectedBeforeReadingData() {
        var d = rekeyed(); var tables = new ArrayList<>(d.tables()); var t = tables.get(0);
        tables.set(0, new Table(t.name(), t.schema(), t.physical(), t.key(), t.payload(), null, null, t.fields()));
        var invalid = new Definition(d.name(), 1L, tables, d.relationships(), d.root(), d.filterField(), d.operator(), d.value(), 1);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> validate(invalid)).getMessage().contains("same identity domain"));
    }
    @Test void collisionsAreRejectedAndNeverReturnPartialOutput() {
        MaskingEngine bad = mock(MaskingEngine.class);
        when(bad.mask(any(), anyString(), anyString(), nullable(String.class), nullable(String.class), any())).thenAnswer(call -> call.getArgument(0) == MaskFunction.TOKENIZE ? "COLLISION" : "SAFE");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> execute(rekeyed(), TemenosDemoDatabase.records(), bad)).getMessage().toLowerCase(Locale.ROOT).contains("collision"));
    }
    @Test void inconsistentRootIdentityCannotLeak() {
        var data = new LinkedHashMap<>(TemenosDemoDatabase.records()); var row = data.get("CUSTOMER").get(0);
        data.put("CUSTOMER", List.of(new Row(row.recid(), row.xml().replace("id='000101'", "id='secret-other-key'"))));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> execute(rekeyed(), data, engine)).getMessage().contains("row id differs"));
    }
    @Test void oldJsonWithoutKeyPolicyRemainsCompatible() throws Exception {
        ObjectMapper mapper = new ObjectMapper(); var json = mapper.valueToTree(demo());
        for (var t : json.get("tables")) ((com.fasterxml.jackson.databind.node.ObjectNode)t).remove("recordKeyRule");
        var loaded = mapper.treeToValue(json, Definition.class);
        assertEquals(5, execute(loaded, TemenosDemoDatabase.records(), engine).records().size());
    }
    @Test void streamingSelectionWorksWithMoreThan1000SourceRowsWithoutExportingUnrelatedData() throws Exception {
        var source = new LinkedHashMap<>(TemenosDemoDatabase.records());
        List<Row> transactions = new ArrayList<>();
        for (int i = 0; i < 1600; i++) transactions.add(new Row("unrelated-" + i, "<row><c1>000203</c1><c2>SUCCESS</c2><c3>9</c3></row>"));
        transactions.addAll(source.get("TRANSACTION")); source.put("TRANSACTION", transactions);
        var data = TemenosSubsetReader.read(demo(), (table, consume) -> source.get(table.name()).forEach(consume));
        assertEquals(2, data.get("TRANSACTION").size());
        assertEquals(execute(demo(), TemenosDemoDatabase.records(), engine).counts(), execute(demo(), data, engine).counts());
    }
    @Test void missingParentAndSelectedOverflowFailClosed() {
        var source = new LinkedHashMap<>(TemenosDemoDatabase.records()); source.put("CUSTOMER", List.of());
        assertThrows(IllegalArgumentException.class, () -> TemenosSubsetReader.read(demo(), (t, c) -> source.get(t.name()).forEach(c)));
        source.putAll(TemenosDemoDatabase.records()); List<Row> many = new ArrayList<>(source.get("ACCOUNT"));
        for (int i = 0; i < 1001; i++) many.add(new Row("extra-" + i, "<row><c1>000101</c1><c2>1</c2><c3>Jordan Mercer</c3></row>"));
        source.put("ACCOUNT", many);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> TemenosSubsetReader.read(demo(), (t, c) -> source.get(t.name()).forEach(c))).getMessage().contains("closure exceeds"));
    }
    @Test void duplicateParentIsDetectedEvenBeyondFirstDriverRecord() {
        var d = demo(); var parent = d.tables().get(0); var child = d.tables().get(1);
        var definition = new Definition(d.name(), 1L, List.of(parent, child), List.of(new Relation("CUSTOMER", "STATUS", "ACCOUNT", "CUSTOMER_ID", false, false, false)), "CUSTOMER", "RECID", "ALL", "", 1);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> TemenosSubsetReader.read(definition, (t,c) -> TemenosDemoDatabase.records().get(t.name()).forEach(c))).getMessage().contains("not unique"));
    }
    @Test void filtersUseExactStringsTypedDecimalsAndDates() {
        assertFalse(TemenosFilter.matches("EQUALS", "001", "1"));
        assertTrue(TemenosFilter.matches("IN", "001\n002", "001"));
        assertFalse(TemenosFilter.matches("NOT_IN", "001\n002", null));
        assertTrue(TemenosFilter.matches("NUM_BETWEEN", "10.00\n20.00", "20.00"));
        assertTrue(TemenosFilter.matches("DATE_BETWEEN", "2026-09-01\n2026-09-23", "2026-09-23"));
        assertTrue(TemenosFilter.matches("IS_EMPTY", null, null));
        assertThrows(IllegalArgumentException.class, () -> TemenosFilter.validate("NUM_BETWEEN", "20\n10"));
        assertThrows(IllegalArgumentException.class, () -> TemenosFilter.validate("DATE_AFTER", "2026-02-30"));
        assertThrows(IllegalArgumentException.class, () -> TemenosFilter.matches("NUM_GT", "1", "not a number"));
        assertThrows(IllegalArgumentException.class, () -> TemenosFilter.validate("SQL", "1=1"));
    }
    @Test void scanBudgetsAndCancellationNeverReturnPartialPayloads() {
        var d = demo(); String xml = "<row><c1>000201</c1><c2>SUCCESS</c2><c3>10</c3></row>";
        Thread.currentThread().interrupt();
        try {
            assertTrue(assertThrows(IllegalArgumentException.class, () -> TemenosSubsetReader.read(d, (t, consumer) -> consumer.accept(new Row("unselected", xml)))).getMessage().contains("time budget"));
        } finally { Thread.interrupted(); }
    }
    @Test void maskedIdentityNormalizationCollisionsAreNotSilentlyMerged() {
        var d = rekeyed(); var source = new LinkedHashMap<>(TemenosDemoDatabase.records());
        var customers = List.of(new Row("ABC", "<row id='ABC'><c1>Jane Fiction</c1><c2>jane@example.test</c2><c3>ACTIVE</c3></row>"), new Row("abc", "<row id='abc'><c1>John Fiction</c1><c2>john@example.test</c2><c3>ACTIVE</c3></row>"));
        source.put("CUSTOMER", customers);
        var definition = new Definition(d.name(), 1L, List.of(d.tables().get(0)), List.of(), "CUSTOMER", "RECID", "ALL", "", 2);
        assertThrows(IllegalArgumentException.class, () -> execute(definition, source, engine));
    }
}
