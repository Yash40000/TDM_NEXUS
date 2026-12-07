package io.forgetdm.provision;

import io.forgetdm.core.mask.MaskFunction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DbMaskPushdownCatalogueTest {
    @Test void nonDefaultCataloguesCannotFallBackToGlobalSqlDictionary() {
        var pushdown = new DbMaskPushdown();
        assertEquals("companies.txt", pushdown.seedlistFor(MaskFunction.COMPANY, null, null));
        assertNull(pushdown.seedlistFor(MaskFunction.COMPANY, "CATALOG_V2", null));
        for (var f : new MaskFunction[]{MaskFunction.FIRST_NAME, MaskFunction.LAST_NAME}) {
            assertTrue(pushdown.isPushdownable(f, null, null));
            for (String option : new String[]{"LOCALE_IN", "LOCALE_IN_V2", "PERSON_IN_HI;KEY=id", "PERSON_IN_LATIN;KEY=id"})
                assertFalse(pushdown.isPushdownable(f, null, option));
        }
    }
}
