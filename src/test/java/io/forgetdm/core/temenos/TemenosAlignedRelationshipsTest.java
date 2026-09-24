package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.MaskingEngine;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.forgetdm.core.temenos.TemenosWorkspace.*;
import static org.junit.jupiter.api.Assertions.*;

class TemenosAlignedRelationshipsTest {
    final MaskingEngine engine = new MaskingEngine("aligned-fixture-not-a-production-secret");
    Field field(String name, int index, boolean tokens) {
        return new Field(name, "/row/c" + index, tokens ? "TOKENIZE" : "PRESERVE", name.toLowerCase(Locale.ROOT), null, null);
    }
    Definition definition(boolean required, boolean tokens, String root) {
        List<Field> fields = List.of(field("COMPANY", 1, tokens), field("NUMBER", 2, tokens));
        return new Definition("Reviewed explicit m/s association", 1L,
                List.of(new Table("P", "BANK", "P", "RECID", "XMLRECORD", null, null, fields),
                        new Table("C", "BANK", "C", "RECID", "XMLRECORD", null, null, fields)),
                List.of(new Relation("P", "COMPANY", "C", "COMPANY", true, true, required,
                        List.of("COMPANY", "NUMBER"), List.of("COMPANY", "NUMBER"), "ALIGNED_MV")), root, "RECID", "ALL", "", 1);
    }
    Row row(String id, String xml) { return new Row(id, "<row>" + xml + "</row>"); }
    Map<String,List<Row>> source(String child) {
        return Map.of("P", List.of(row("p1", "<c1>A</c1><c2>001</c2>"), row("p2", "<c1>B</c1><c2>002</c2>"),
                        row("decoy", "<c1>A</c1><c2>002</c2>")), "C", List.of(row("child", child)));
    }
    String reordered() { return "<c1 m='3'>B</c1><c1 m='1'>A</c1><c2 m='1'>001</c2><c2 m='3'>002</c2>"; }

    @Test void joinsExplicitCoordinatesNotDocumentOrderOrCartesianProduct() {
        var result = execute(definition(true, false, "C"), source(reordered()), engine);
        assertEquals(Map.of("P", 2, "C", 1), result.counts());
        assertEquals(Set.of("p1", "p2", "child"), new HashSet<>(result.records().stream().map(Output::recid).toList()));
    }
    @Test void streamedClosureMatchesInMemoryAndTokenizedRiIsPreserved() throws Exception {
        var d = definition(true, true, "C"); var source = source(reordered());
        var streamed = TemenosSubsetReader.read(d, (table, consumer) -> source.get(table.name()).forEach(consumer));
        var result = execute(d, streamed, engine);
        assertEquals(execute(d, source, engine), result);
        assertEquals("PASSED", result.checks().get("Post-mask declared relationships"));
        assertFalse(result.records().stream().anyMatch(o -> o.maskedXml().contains(">001<")));
    }
    @Test void q2ThenQ1IncludesOtherParentsOfSelectedRepeatedChild() {
        var result = execute(definition(true, false, "P"), source(reordered()), engine);
        assertEquals(Map.of("P", 2, "C", 1), result.counts());
    }
    @Test void subvaluesAreMatchedWithinTheSameMultivalue() {
        var xml = "<c1 m='1' s='2'>B</c1><c1 m='1' s='1'>A</c1><c2 m='1' s='1'>001</c2><c2 m='1' s='2'>002</c2>";
        assertEquals(2, execute(definition(true, false, "C"), source(xml), engine).counts().get("P"));
    }
    @Test void rejectsMissingAndImplicitCoordinatesEvenForOptionalReferences() {
        for (String xml : List.of("<c1 m='1'>A</c1><c2 m='2'>001</c2>", "<c1>A</c1><c2>001</c2>",
                "<c1 s='1'>A</c1><c2 s='1'>001</c2>", "<c1 m='1' s='0'>A</c1><c2 m='1'>001</c2>",
                "<c1 m='1'>A</c1>")) {
            assertThrows(IllegalArgumentException.class, () -> execute(definition(false, false, "C"), source(xml), engine));
        }
    }
    @Test void rejectsDuplicateCoordinatesIncludingNumericAliases() {
        for (String xml : List.of("<c1 m='1'>A</c1><c1 m='1'>B</c1><c2 m='1'>001</c2>",
                "<c1 m='01'>A</c1><c1 m='1'>B</c1><c2 m='1'>001</c2>"))
            assertTrue(assertThrows(IllegalArgumentException.class, () -> execute(definition(true, false, "C"), source(xml), engine)).getMessage().contains("Duplicate"));
    }
    @Test void onlyEntireEmptyOptionalTuplesCanBeSkipped() {
        String empty = "<c1 m='1'/><c2 m='1'/>";
        assertEquals(0, execute(definition(false, false, "C"), source(empty), engine).counts().get("P"));
        assertThrows(IllegalArgumentException.class, () -> execute(definition(true, false, "C"), source(empty), engine));
        assertThrows(IllegalArgumentException.class, () -> execute(definition(false, false, "C"), source("<c1 m='1'>A</c1><c2 m='1'/>"), engine));
    }
    @Test void completelyAbsentOptionalAssociationIsAllowedButRequiredIsNot() {
        assertEquals(0, execute(definition(false, false, "C"), source(""), engine).counts().get("P"));
        assertThrows(IllegalArgumentException.class, () -> execute(definition(true, false, "C"), source(""), engine));
    }
    @Test void alignedOrphanDoesNotReleasePartialExport() {
        assertThrows(IllegalArgumentException.class, () -> execute(definition(true, false, "C"), source("<c1 m='1'>B</c1><c2 m='1'>001</c2>"), engine));
    }
    @Test void scalarRecidBroadcastIsRejectedAtConfiguration() {
        var d = definition(true, false, "C");
        var relation = new Relation("P", "COMPANY", "C", "COMPANY", true, true, true,
                List.of("COMPANY", "NUMBER"), List.of("COMPANY", "RECID"), "ALIGNED_MV");
        assertThrows(IllegalArgumentException.class, () -> validate(new Definition(d.name(), d.dataSourceId(), d.tables(), List.of(relation), d.root(), d.filterField(), d.operator(), d.value(), d.rootLimit())));
    }
}
