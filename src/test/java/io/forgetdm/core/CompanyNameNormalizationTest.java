package io.forgetdm.core;

import io.forgetdm.core.mask.*;
import io.forgetdm.provision.DbMaskPushdown;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompanyNameNormalizationTest {
    @Test void commonLegalSpellingsShareCanonicalValues() {
        for (String spelling : new String[]{"Capgemini LTD", "Capgemini Limited", "  CAPGEMINI   Ltd. ", "Capgemini, Ltd.", "Capgemini , Ltd.", "Ｃａｐｇｅｍｉｎｉ\u00a0LTD"})
            assertEquals("capgemini limited", CompanyNameNormalization.canonical(spelling));
        assertEquals(CompanyNameNormalization.canonical("Example Pvt. Ltd."), CompanyNameNormalization.canonical("EXAMPLE Private Limited"));
        assertEquals(CompanyNameNormalization.canonical("Example Inc."), CompanyNameNormalization.canonical("Example Incorporated"));
        assertEquals(CompanyNameNormalization.canonical("Example Corp."), CompanyNameNormalization.canonical("Example Corporation"));
        assertEquals(CompanyNameNormalization.canonical("Example L.L.C."), CompanyNameNormalization.canonical("Example LLC"));
    }
    @Test void preservesMaterialDifferencesAndIsIdempotent() {
        for (String value : new String[]{"Example", "Example Ltd", "Example LLP", "Example UK Ltd", "Example US Ltd", "A&B Ltd", "A B Ltd", "Ltd Foods", "Example Private Limited"}) {
            String key = CompanyNameNormalization.canonical(value);
            assertEquals(key, CompanyNameNormalization.canonical(key));
        }
        assertNotEquals(CompanyNameNormalization.canonical("Example Ltd"), CompanyNameNormalization.canonical("Example LLP"));
        assertNotEquals(CompanyNameNormalization.canonical("A&B Ltd"), CompanyNameNormalization.canonical("A B Ltd"));
        assertEquals("ltd foods", CompanyNameNormalization.canonical("Ltd Foods"));
        assertNull(CompanyNameNormalization.canonical(null));
        assertEquals("", CompanyNameNormalization.canonical(""));
    }
    @Test void normalizedMasksReplayAcrossRowsAndCataloguesWithoutChangingDefaults() {
        var engine = new MaskingEngine("company-test");
        for (String catalogue : new String[]{"LEGACY", "CATALOG_V2", "UPPER"}) {
            String option = catalogue + ";NORMALIZE=LEGAL_V1";
            MaskingRuleValidator.validate(MaskFunction.COMPANY, option, null);
            String a = engine.mask(MaskFunction.COMPANY,"company","Capgemini LTD",option,null,new MaskContext(1));
            String b = new MaskingEngine("company-test").mask(MaskFunction.COMPANY,"company","Capgemini Limited",option,null,new MaskContext(500));
            assertEquals(a,b);
            assertFalse(new DbMaskPushdown().isPushdownable(MaskFunction.COMPANY,option,null));
        }
        assertFalse(CompanyNameNormalization.options(null).normalize());
        assertFalse(CompanyNameNormalization.options("CATALOG_V2").normalize());
        assertEquals(engine.mask(MaskFunction.COMPANY,"company","Example",null,null,new MaskContext(1)),
                engine.mask(MaskFunction.COMPANY,"company","Example","LEGACY",null,new MaskContext(1)));
        assertThrows(RuntimeException.class,()->MaskingRuleValidator.validate(MaskFunction.COMPANY,"CATALOG_V2;NORMALIZE=FUZZY",null));
        assertThrows(RuntimeException.class,()->MaskingRuleValidator.validate(MaskFunction.COMPANY,"CATALOG_V2;NORMALIZE=LEGAL_V1;NORMALIZE=LEGAL_V1",null));
    }
}
