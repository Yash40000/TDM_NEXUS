package io.forgetdm.core;

import io.forgetdm.core.synth.ExpandedIdentityCatalog;
import io.forgetdm.core.mask.*;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class ExpandedIdentityCatalogTest {
    @Test void expandedCataloguesHaveDistinctEntriesAndStableReplay() {
        var companies = ExpandedIdentityCatalog.companyNames();
        assertTrue(companies.size() >= 30000);
        assertEquals(companies.size(), new HashSet<>(companies).size());
        assertEquals(16000, ExpandedIdentityCatalog.indianFirstNames().size());
        assertTrue(ExpandedIdentityCatalog.indianLastNames().size() >= 20000);
        var engine = new MaskingEngine("catalogue-test");
        for (var fn : new MaskFunction[]{MaskFunction.FIRST_NAME, MaskFunction.MIDDLE_NAME, MaskFunction.LAST_NAME, MaskFunction.FULL_NAME}) {
            MaskingRuleValidator.validate(fn, null, "LOCALE_IN_V2");
            String a = engine.mask(fn, "name", "Arjun Kumar Sharma", null, "LOCALE_IN_V2", new MaskContext(1));
            String b = new MaskingEngine("catalogue-test").mask(fn, "name", "Arjun Kumar Sharma", null, "LOCALE_IN_V2", new MaskContext(50));
            assertEquals(a,b);
            assertFalse(a.isBlank());
        }
        MaskingRuleValidator.validate(MaskFunction.COMPANY, "CATALOG_V2", "UPPER");
        String a = engine.mask(MaskFunction.COMPANY, "company", "Example", "CATALOG_V2", null, new MaskContext(1));
        assertTrue(companies.contains(a));
        assertEquals(a, engine.mask(MaskFunction.COMPANY, "company", "Example", "CATALOG_V2", null, new MaskContext(2)));
        assertNotEquals(a, engine.mask(MaskFunction.COMPANY, "company", "Example", null, null, new MaskContext(1)));
    }
    @Test void splitAndFullNamesUseSameExpandedParts() {
        var engine = new MaskingEngine("catalogue-test");
        var ctx = new MaskContext(1);
        String first = engine.mask(MaskFunction.FIRST_NAME,"name.first","Arjun",null,"LOCALE_IN_V2",ctx);
        String middle = engine.mask(MaskFunction.MIDDLE_NAME,"name.middle","Kumar",null,"LOCALE_IN_V2",ctx);
        String last = engine.mask(MaskFunction.LAST_NAME,"name.last","Sharma",null,"LOCALE_IN_V2",ctx);
        assertEquals(first+" "+middle+" "+last, engine.mask(MaskFunction.FULL_NAME,"name.full","Arjun Kumar Sharma","FIRST MIDDLE LAST","LOCALE_IN_V2",ctx));
    }
}
