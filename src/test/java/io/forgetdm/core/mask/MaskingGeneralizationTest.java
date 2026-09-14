package io.forgetdm.core.mask;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaskingGeneralizationTest {
    private final MaskingEngine engine = new MaskingEngine("generalization-test-key");

    @Test
    void bucketsUseMathematicalFloorForPositiveNegativeAndBoundaryValues() {
        assertEquals("20", bucket("29.99", "10", null));
        assertEquals("20", bucket("20", "10", "0"));
        assertEquals("-10", bucket("-0.01", "10", null));
        assertEquals("-10", bucket("-10", "10", null));
        assertEquals("-20", bucket("-10.01", "10", null));
        assertEquals("0", bucket("0", "10", null));
    }

    @Test
    void bucketsSupportDecimalWidthsAndNonzeroOriginsWithoutRoundingDrift() {
        assertEquals("0.3", bucket("0.39", "0.1", "0"));
        assertEquals("0.25", bucket("0.30", "0.1", "0.05"));
        assertEquals("-0.15", bucket("-0.10", "0.1", "0.05"));
        assertEquals("-5", bucket("-1", "10", "5"));
        assertEquals("1000000000000000000000000000000", bucket("1000000000000000000000000000001", "10", null));
    }

    @Test
    void bucketParametersRejectMissingNonpositiveAndNonnumericValues() {
        for (String width : new String[] { null, "", "0", "-1", "NaN", "Infinity", "wide" }) {
            assertThrows(ApiException.class,
                    () -> MaskingRuleValidator.validate(MaskFunction.NUMERIC_BUCKET, width, null));
        }
        assertThrows(ApiException.class,
                () -> MaskingRuleValidator.validate(MaskFunction.NUMERIC_BUCKET, "10", "origin"));
        assertThrows(IllegalStateException.class, () -> bucket("sensitive-value", "10", null));
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.NUMERIC_BUCKET, "0.25", "-0.5"));
    }

    @Test
    void datesGeneralizeToTheStartOfTheChosenPeriod() {
        assertEquals("2024-01-01", date("2024-02-29", "YEAR", null));
        assertEquals("2024-02-01", date("2024-02-29", "MONTH", null));
        assertEquals("2024-02-29", date("2024-02-29", "DAY", null));
        assertEquals("01/02/2024", date("29/02/2024", "month", "dd/MM/yyyy"));
        assertEquals("20240101", date("20240229", "YEAR", "uuuuMMdd"));
        assertEquals("2024-01-01", date("2024-01-01", "YEAR", "yyyy-MM-dd"));
    }

    @Test
    void datesRejectInvalidCalendarValuesFormatMismatchAndTrailingInput() {
        for (String input : new String[] { "2023-02-29", "2024-02-30", "2024-13-01", "29/02/2024", "2024-02-29extra", "2024-02-29 ", "2024-02-29T12:00:00" }) {
            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> date(input, "MONTH", null));
            assertFalse(error.getMessage().contains(input), "Do not leak source dates into errors");
        }
    }

    @Test
    void datesRejectUnsupportedOrIncompleteConfiguration() {
        for (String period : new String[] { null, "", "QUARTER", "WEEK" }) {
            assertThrows(ApiException.class,
                    () -> MaskingRuleValidator.validate(MaskFunction.DATE_GENERALIZE, period, null));
        }
        for (String format : new String[] { "yyyy", "yyyy-MM", "yy-MM-dd", "HH:mm:ss", "yyyy-MM-dd'", "YYYYDDD" }) {
            assertThrows(ApiException.class,
                    () -> MaskingRuleValidator.validate(MaskFunction.DATE_GENERALIZE, "YEAR", format));
        }
    }

    @Test
    void generalizationIsRepeatableAndIntentionallyNotUniqueOrSecretDependent() {
        assertEquals(bucket("25", "10", null), bucket("29", "10", null));
        assertEquals(date("2024-02-10", "MONTH", null), date("2024-02-29", "MONTH", null));
        assertEquals(bucket("25", "10", null), new MaskingEngine("another-test-key")
                .mask(MaskFunction.NUMERIC_BUCKET, "other-domain", "25", "10", null, null));
        assertEquals(date("2024-02-29", "YEAR", null), date("2024-02-29", "YEAR", null));
    }

    @Test
    void newFunctionsPreserveTheNullAndEmptySourceContract() {
        for (MaskFunction function : new MaskFunction[] { MaskFunction.NUMERIC_BUCKET, MaskFunction.DATE_GENERALIZE }) {
            String param1 = function == MaskFunction.NUMERIC_BUCKET ? "10" : "MONTH";
            assertNull(engine.mask(function, "test", null, param1, null, null));
            assertEquals("", engine.mask(function, "test", "", param1, null, null));
        }
    }

    private String bucket(String value, String width, String origin) {
        return engine.mask(MaskFunction.NUMERIC_BUCKET, "test", value, width, origin, null);
    }

    private String date(String value, String period, String format) {
        return engine.mask(MaskFunction.DATE_GENERALIZE, "test", value, period, format, null);
    }
}
