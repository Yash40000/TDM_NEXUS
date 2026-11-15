package io.forgetdm.core.mask;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaskingAgeTest {
    private final MaskingEngine engine = new MaskingEngine("age-test-secret");

    @Test
    void shiftsDatesByTheConfiguredAmountAndClampsMonthEnds() {
        assertEquals("2026-11-20", age("2026-11-15", "+5d", null));
        assertEquals("2026-11-10", age("2026-11-15", "-5d", null));
        assertEquals("2026-02-28", age("2026-01-31", "+1m", null));
        assertEquals("2025-02-28", age("2024-02-29", "+1y", null));
        assertEquals("2024-03-01", age("2024-02-29", "+1d", null));
        assertEquals("2025-12-31", age("2026-01-31", "-1m", null));
    }

    @Test
    void preservesTimestampSuffixAndSupportsExplicitDateFormats() {
        assertEquals("2026-02-01T14:22:09Z", age("2026-01-31T14:22:09Z", "+1d", null));
        assertEquals("01/03/2024", age("29/02/2024", "+1d", "dd/MM/yyyy"));
        assertEquals("20240301", age("20240229", "+1d", "uuuuMMdd"));
        assertEquals("20240301", age("20240229", "+1d", "yyyyMMdd"));
        assertEquals("20261120", age("20261115", "+5d", null));
        assertEquals("11/20/2026", age("11/15/2026", "+5d", null));
        assertEquals("04/09/2026", age("04/04/2026", "+5d", "MM/dd/yyyy"));
        assertEquals("10/11/2026", age("15/11/2026", "-5d", null));
    }

    @Test
    void validatesShiftSyntaxAndPreservesNullOrEmptyInput() {
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.AGE, null, null));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.AGE, "tomorrow", null));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.AGE, "+1m junk", null));
        assertNull(age(null, "+1y", null));
        assertEquals("", age("", "+1y", null));
        assertThrows(IllegalStateException.class, () -> age("03/04/2026", "+5d", null));
        assertThrows(IllegalStateException.class, () -> age("not-a-date", "+5d", null));
    }

    private String age(String value, String shift, String format) {
        return engine.mask(MaskFunction.AGE, "age-test", value, shift, format, null);
    }
}
