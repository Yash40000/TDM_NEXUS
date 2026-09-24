package io.forgetdm.core.temenos;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TemenosViewMappingsTest {
    private TemenosViewMappings.Proposal analyze(String sql) {
        return TemenosViewMappings.analyze(new TemenosViewMappings.Request("BANK", "F_ACCOUNT", "XMLRECORD", "RECID", sql));
    }
    @Test void exampleProducesReviewableMappingsNotAnExecutablePolicy() {
        var p = TemenosViewMappings.analyze(TemenosViewMappings.example());
        assertFalse(p.executable()); assertEquals("REVIEW_REQUIRED", p.status()); assertEquals(5, p.fields().size());
        assertEquals("RECORD_KEY", p.fields().get(0).kind());
        assertEquals("/row/c1[1]", p.fields().get(1).selector());
        assertEquals("/row/c4", p.fields().get(3).selector());
        assertEquals("UNRESOLVED", p.fields().get(4).kind());
        assertEquals(64, p.fingerprint().length());
    }
    @Test void preservesCaseSensitiveNamesAndExactSparseSelectors() {
        var p = analyze("select extractValue(a.\"XMLRECORD\", '/row/c4[@m=''3'']') \"AddressThree\", a.RECID from \"BANK\".\"F_ACCOUNT\" a");
        assertEquals("AddressThree", p.fields().get(0).column());
        assertEquals("/row/c4[@m='3']", p.fields().get(0).selector());
        assertEquals("RECID", p.fields().get(1).column());
    }
    @Test void rejectsWrongPayloadOrAliasRatherThanGuessing() {
        var p = analyze("SELECT extractValue(b.XMLRECORD, '/row/c1') NAME, extractValue(a.OTHER, '/row/c2') EMAIL FROM BANK.F_ACCOUNT a");
        assertTrue(p.fields().stream().allMatch(f -> f.kind().equals("UNRESOLVED") && f.selector() == null));
    }
    @Test void flagsNamespaceFunctionsWildcardsAndTransformedValues() {
        for (String expression : new String[]{"extractValue(a.XMLRECORD, '//c1')", "extractValue(a.XMLRECORD, '/row/x:c1', 'xmlns:x=\"urn:x\"')", "UPPER(extractValue(a.XMLRECORD, '/row/c1'))", "a.*", "custom_mask(a.XMLRECORD)"}) {
            var p = analyze("SELECT " + expression + " AS NAME FROM BANK.F_ACCOUNT a");
            assertEquals("UNRESOLVED", p.fields().get(0).kind(), expression);
            assertNull(p.fields().get(0).selector());
        }
    }
    @Test void refusesComplexSourcesDdlMalformedSqlAndWrongPhysicalTable() {
        for (String sql : new String[]{"CREATE VIEW V AS SELECT a.RECID FROM BANK.F_ACCOUNT a", "SELECT a.RECID FROM BANK.F_ACCOUNT a; DELETE FROM X", "SELECT a.RECID FROM BANK.F_ACCOUNT a WHERE 1=1", "SELECT a.RECID FROM BANK.F_ACCOUNT a JOIN BANK.X b ON 1=1", "SELECT a.RECID FROM OTHER.F_ACCOUNT a", "SELECT a.RECID FROM BANK.OTHER a", "SELECT a.RECID FROM BANK.F_ACCOUNT a, XMLTABLE('/row' PASSING a.XMLRECORD) x", "SELECT extractValue(a.XMLRECORD, '/row/c1) NAME FROM BANK.F_ACCOUNT a", "SELECT /* hint */ a.RECID FROM BANK.F_ACCOUNT a"}) {
            var p = analyze(sql); assertEquals("UNRESOLVED", p.status(), sql); assertTrue(p.fields().isEmpty()); assertFalse(p.executable());
        }
    }
    @Test void quotesDoNotConfuseFromOrCommaDetection() {
        var p = analyze("SELECT 'literal FROM value,still literal' AS EXAMPLE, extractValue(a.XMLRECORD, '/row/c2[2]') NAME FROM BANK.F_ACCOUNT a");
        assertEquals(2, p.fields().size()); assertEquals("UNRESOLVED", p.fields().get(0).kind()); assertEquals("/row/c2[2]", p.fields().get(1).selector());
    }
    @Test void flagsDuplicateColumnsAndOverlappingPaths() {
        assertEquals("UNRESOLVED", analyze("SELECT a.RECID AS ID, a.RECID AS ID FROM BANK.F_ACCOUNT a").status());
        var p = analyze("SELECT extractValue(a.XMLRECORD, '/row/c2') AS A, extract(a.XMLRECORD, '/row/c2') AS B FROM BANK.F_ACCOUNT a");
        assertTrue(p.issues().stream().anyMatch(i -> i.contains("overlapping")));
    }
    @Test void boundsInputAndFingerprintsSourceAndDefinition() {
        assertThrows(IllegalArgumentException.class, () -> analyze("x".repeat(65537)));
        assertThrows(IllegalArgumentException.class, () -> TemenosViewMappings.analyze(new TemenosViewMappings.Request("BANK;DROP", "F_ACCOUNT", "XMLRECORD", "RECID", "SELECT 1")));
        String sql = "SELECT a.RECID FROM BANK.F_ACCOUNT a";
        assertEquals(analyze(sql).fingerprint(), analyze(sql).fingerprint());
        assertNotEquals(analyze(sql).fingerprint(), analyze(sql + " ").fingerprint());
    }
    @Test void directXmlTableProjectionsProduceReviewableFieldMappings() {
        var p = analyze("SELECT a.RECID AS ACCOUNT_ID, x.HOLDER AS ACCOUNT_HOLDER, x.EMAIL FROM BANK.F_ACCOUNT a, "
                + "XMLTABLE('/row' PASSING a.XMLRECORD COLUMNS HOLDER VARCHAR2(100 CHAR) PATH 'c1[1]', EMAIL VARCHAR2(200) PATH 'c2/text()') x");
        assertEquals("REVIEW_REQUIRED", p.status()); assertFalse(p.executable()); assertEquals(3, p.fields().size());
        assertEquals("RECORD_KEY", p.fields().get(0).kind());
        assertEquals("ACCOUNT_HOLDER", p.fields().get(1).column()); assertEquals("/row/c1[1]", p.fields().get(1).selector());
        assertEquals("EMAIL", p.fields().get(2).column()); assertEquals("/row/c2", p.fields().get(2).selector());
        assertTrue(p.issues().stream().anyMatch(issue -> issue.contains("Direct XMLTABLE")));
    }
    @Test void directXmlTableSupportsQuotedNamesAndCrossJoinButKeepsUnknownExpressionsUnresolved() {
        var p = analyze("SELECT x.\"Name\" AS \"FriendlyName\", UPPER(x.\"Name\") AS TRANSFORMED FROM BANK.F_ACCOUNT a CROSS JOIN "
                + "XMLTABLE('/row' PASSING a.XMLRECORD COLUMNS \"Name\" VARCHAR2(100) PATH 'c1[@m=''2'']') x");
        assertEquals("FriendlyName", p.fields().get(0).column());
        assertEquals("/row/c1[@m='2']", p.fields().get(0).selector());
        assertEquals("UNRESOLVED", p.fields().get(1).kind());
    }
    @Test void xmlTableNeverInfersFromRowExpansionNamespacesDefaultsWrongPayloadOrExtraJoins() {
        String valid = "SELECT x.NAME FROM BANK.F_ACCOUNT a, XMLTABLE('/row' PASSING a.XMLRECORD COLUMNS NAME VARCHAR2(100) PATH 'c1') x";
        for (String sql : new String[]{valid.replace("'/row'", "'/row/c1'"), valid.replace("a.XMLRECORD", "a.OTHER"),
                valid.replace("a.XMLRECORD", "b.XMLRECORD"), valid.replace("PATH 'c1'", "PATH '//c1'"),
                valid.replace("PATH 'c1'", "PATH 'c1' DEFAULT 'unknown'"), valid + ", BANK.OTHER b", valid + " WHERE 1=1",
                valid.replace("COLUMNS", "RETURNING SEQUENCE BY REF COLUMNS"), valid.replace("XMLTABLE('/row'", "XMLTABLE(XMLNAMESPACES('urn:x' AS x), '/row'"),
                valid.replace("x.NAME FROM", "x.MISSING FROM"), valid.replace("NAME VARCHAR2(100)", "NAME VARCHAR2(100), NAME VARCHAR2(100)")}) {
            assertEquals("UNRESOLVED", analyze(sql).status(), sql);
        }
        assertNotEquals(analyze(valid).fingerprint(), analyze(valid.replace("VARCHAR2(100)", "VARCHAR2(200)")).fingerprint());
    }
}
