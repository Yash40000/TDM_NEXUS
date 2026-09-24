package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.MaskingEngine;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.forgetdm.core.temenos.TemenosWorkspace.*;
import static org.junit.jupiter.api.Assertions.*;

class TemenosAdvancedRelationshipsTest {
    private final MaskingEngine engine = new MaskingEngine("advanced-relationships-test-only-secret");
    private Field field(String name, int position) { return new Field(name, "/row/c" + position, "PRESERVE", "", null, null); }
    private Table table(String name, Field... fields) { return new Table(name, "BANK", "F_" + name, "RECID", "XMLRECORD", null, null, List.of(fields)); }
    private Row row(String id, String content) { return new Row(id, "<row>" + content + "</row>"); }
    private Definition definition(List<Table> tables, List<Relation> relations, String root) {
        return new Definition("Explicit relationship test", 1L, tables, relations, root, "RECID", "ALL", "", 1);
    }
    private Relation composite(boolean q1, boolean q2) {
        return new Relation("PARENT", "COMPANY", "CHILD", "COMPANY", q1, q2, true,
                List.of("COMPANY", "NUMBER"), List.of("COMPANY", "NUMBER"), "SCALAR");
    }
    private List<Table> compositeTables() {
        return List.of(table("PARENT", field("COMPANY", 1), field("NUMBER", 2)), table("CHILD", field("COMPANY", 1), field("NUMBER", 2)));
    }
    private Map<String,List<Row>> compositeRows() {
        return Map.of("PARENT", List.of(row("p1", "<c1>ab</c1><c2>c</c2>"), row("p2", "<c1>a</c1><c2>bc</c2>")),
                "CHILD", List.of(row("c1", "<c1>a</c1><c2>bc</c2>"), row("c2", "<c1>ab</c1><c2>c</c2>")));
    }
    @Test void compositeClosureUsesExactTuplesAndNeverConcatenatedKeys() {
        var result = execute(definition(compositeTables(), List.of(composite(true, false)), "CHILD"), compositeRows(), engine);
        assertEquals(Map.of("PARENT", 1, "CHILD", 1), result.counts());
        assertEquals("p2", result.records().get(0).recid());
    }
    @Test void compositeQ2SelectsOnlyMatchingTuple() {
        var result = execute(definition(compositeTables(), List.of(composite(true, true)), "PARENT"), compositeRows(), engine);
        assertEquals("c2", result.records().get(result.records().size() - 1).recid());
    }
    @Test void compositeScanAndInMemoryClosureAgree() throws Exception {
        Definition d = definition(compositeTables(), List.of(composite(true, true)), "CHILD");
        var source = compositeRows();
        var scanned = TemenosSubsetReader.read(d, (table, accept) -> source.get(table.name()).forEach(accept));
        assertEquals(execute(d, source, engine), execute(d, scanned, engine));
    }
    @Test void duplicateCompositeParentAndPartialChildAreRejected() {
        Definition d = definition(compositeTables(), List.of(composite(true, false)), "CHILD");
        var source = new HashMap<>(compositeRows());
        source.put("PARENT", List.of(row("p1", "<c1>a</c1><c2>bc</c2>"), row("p2", "<c1>a</c1><c2>bc</c2>")));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> execute(d, source, engine)).getMessage().contains("not unique"));
        source.put("PARENT", compositeRows().get("PARENT"));
        source.put("CHILD", List.of(row("c1", "<c1>a</c1><c2/>")));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> execute(d, source, engine)).getMessage().contains("Partial composite"));
    }
    private Definition repeated(boolean required, boolean tokenize) {
        Field parent = tokenize ? new Field("KEY", "/row/c1", "TOKENIZE", "party.key", null, null) : field("KEY", 1);
        Field child = tokenize ? new Field("REF", "/row/c1", "TOKENIZE", "party.key", null, null) : field("REF", 1);
        return definition(List.of(table("PARENT", parent), table("CHILD", child)), List.of(new Relation("PARENT", "KEY", "CHILD", "REF", true, true, required,
                List.of(), List.of(), "EACH_VALUE")), "CHILD");
    }
    private Map<String,List<Row>> repeatedRows() {
        return Map.of("PARENT", List.of(row("p1", "<c1>001</c1>"), row("p2", "<c1>002</c1>")),
                "CHILD", List.of(row("c1", "<c1 m='1'>001</c1><c1 m='3'>002</c1><c1 m='4'>001</c1>")));
    }
    @Test void explicitMultivalueReferenceIncludesAllParentsAndPreservesOccurrences() {
        var result = execute(repeated(true, false), repeatedRows(), engine);
        assertEquals(Map.of("PARENT", 2, "CHILD", 1), result.counts());
        assertTrue(result.records().get(result.records().size() - 1).maskedXml().contains("m='3'"));
    }
    @Test void multivalueReferencesRemainValidAfterTokenization() throws Exception {
        Definition d = repeated(true, true); var source = repeatedRows();
        var scanned = TemenosSubsetReader.read(d, (table, accept) -> source.get(table.name()).forEach(accept));
        var result = execute(d, scanned, engine);
        assertEquals("PASSED", result.checks().get("Post-mask declared relationships"));
        assertTrue(result.records().stream().noneMatch(output -> output.maskedXml().contains(">001<") || output.maskedXml().contains(">002<")));
    }
    @Test void missingAnyRepeatedParentRejectsEntireExport() {
        var source = new HashMap<>(repeatedRows()); source.put("PARENT", List.of(row("p1", "<c1>001</c1>")));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> execute(repeated(true, false), source, engine)).getMessage().contains("orphan"));
    }
    @Test void requiredAndOptionalEmptyRepeatedReferencesAreDifferent() {
        var source = new HashMap<>(repeatedRows()); source.put("CHILD", List.of(row("c1", "<c1/>")));
        assertThrows(IllegalArgumentException.class, () -> execute(repeated(true, false), source, engine));
        assertEquals(0, execute(repeated(false, false), source, engine).counts().get("PARENT"));
    }
    @Test void rejectsCartesianCompositeMultivalueAndAmbiguousLegacyFields() {
        Relation each = new Relation("PARENT", "COMPANY", "CHILD", "COMPANY", true, true, true,
                List.of("COMPANY", "NUMBER"), List.of("COMPANY", "NUMBER"), "EACH_VALUE");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> validate(definition(compositeTables(), List.of(each), "CHILD"))).getMessage().contains("Cartesian"));
        Relation ambiguous = new Relation("PARENT", "NUMBER", "CHILD", "COMPANY", true, true, true,
                List.of("COMPANY", "NUMBER"), List.of("COMPANY", "NUMBER"), "SCALAR");
        assertThrows(IllegalArgumentException.class, () -> validate(definition(compositeTables(), List.of(ambiguous), "CHILD")));
    }
    @Test void compositeComponentsMustUseCorrespondingIdentityDomains() {
        var tables = new ArrayList<>(compositeTables());
        tables.set(0, table("PARENT", new Field("COMPANY", "/row/c1", "TOKENIZE", "company", null, null), field("NUMBER", 2)));
        assertThrows(IllegalArgumentException.class, () -> validate(definition(tables, List.of(composite(true, false)), "CHILD")));
    }
    private Definition cycle() {
        return definition(List.of(table("A", field("B_REF", 1)), table("B", field("A_REF", 1)), table("C", field("B_REF", 1))),
                List.of(new Relation("B", "RECID", "A", "B_REF", true, true, true),
                        new Relation("A", "RECID", "B", "A_REF", true, true, true),
                        new Relation("B", "RECID", "C", "B_REF", true, true, true)), "A");
    }
    @Test void cyclesReachFixedPointAndExportComponentsBeforeDependentTables() throws Exception {
        Definition d = cycle();
        Map<String,List<Row>> source = Map.of("A", List.of(row("a1", "<c1>b1</c1>")), "B", List.of(row("b1", "<c1>a1</c1>")), "C", List.of(row("c1", "<c1>b1</c1>")));
        var scanned = TemenosSubsetReader.read(d, (table, accept) -> source.get(table.name()).forEach(accept));
        var result = execute(d, scanned, engine);
        assertEquals(Map.of("A", 1, "B", 1, "C", 1), result.counts());
        assertEquals(List.of("A", "B", "C"), result.loadOrder());
        assertEquals(List.of(List.of("A", "B")), loadPlan(d).cyclicGroups());
        assertEquals("DEFERRED_LOAD_POLICY_REQUIRED", result.checks().get("Load ordering"));
        assertTrue(result.warnings().stream().anyMatch(warning -> warning.contains("No parent-first guarantee")));
    }
    @Test void selfReferenceIsADeferredGroupAndOrphanStillFails() {
        Definition d = definition(List.of(table("A", field("REF", 1))), List.of(new Relation("A", "RECID", "A", "REF", true, true, true)), "A");
        assertTrue(loadPlan(d).requiresDeferredConstraints());
        assertEquals(1, execute(d, Map.of("A", List.of(row("a1", "<c1>a1</c1>"))), engine).records().size());
        assertThrows(IllegalArgumentException.class, () -> execute(d, Map.of("A", List.of(row("a1", "<c1>missing</c1>"))), engine));
    }
    @Test void oldRelationJsonDefaultsToScalarSemantics() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        Relation relation = mapper.readValue("{\"parent\":\"A\",\"parentField\":\"RECID\",\"child\":\"B\",\"childField\":\"REF\",\"q1\":true,\"q2\":false,\"required\":true}", Relation.class);
        assertEquals("SCALAR", relation.childValueMode()); assertEquals(List.of("RECID"), parentFields(relation));
    }
}
