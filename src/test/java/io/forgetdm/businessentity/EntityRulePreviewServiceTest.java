package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EntityRulePreviewServiceTest {
    private final EntityRulePreviewService service = new EntityRulePreviewService(new EntityRuleCatalogService());

    @Test void expandedPacksAreExecutableThroughTheArchitecturePreview() {
        for (String name : List.of("BINOMIAL", "EAN13", "LOAN_STATUS", "LOCALE_POSTAL", "BUSINESS_DATE")) {
            var request = request("GENERATE", name, null, null, "TEXT");
            var result = service.preview(request);
            assertEquals("PREVIEWED", result.status(), name);
            assertEquals(3, result.samples().size());
            assertEquals(result, service.preview(request));
        }
    }

    private EntityRulePreviewService.Request request(String kind, String name, String p1, String p2, String type) {
        return new EntityRulePreviewService.Request(kind, name, p1, p2, type, null, 3, 42L);
    }

    @Test
    void scalarGeneratorPreviewRunsActualRuntimeAndIsSeedRepeatable() {
        var request = request("GENERATE", "PATTERN", "\\AC-####AA", null, "VARCHAR(20)");
        var result = service.preview(request);
        assertEquals("PREVIEWED", result.status());
        assertEquals(3, result.samples().size());
        assertTrue(result.samples().stream().allMatch(sample -> sample.input() == null && sample.output().matches("AC-[0-9]{4}[A-Z]{2}")));
        assertEquals(result, service.preview(request));
        assertTrue(result.warnings().get(0).contains("No source data was fetched or written"));
    }

    @Test
    void maskingPreviewUsesActualBucketAndDateRuntime() {
        var bucket = service.preview(new EntityRulePreviewService.Request("MASK", "NUMERIC_BUCKET", "10", "0", "DECIMAL",
                List.of("127.5", "-1", "0"), 3, 42L));
        assertEquals("PREVIEWED", bucket.status());
        assertEquals(List.of("120", "-10", "0"), bucket.samples().stream().map(EntityRulePreviewService.Sample::output).toList());
        var date = service.preview(new EntityRulePreviewService.Request("MASK", "DATE_GENERALIZE", "MONTH", null, "DATE",
                List.of("2025-06-15"), 1, 42L));
        assertEquals("2025-06-01", date.samples().get(0).output());
    }

    @Test
    void noSourceSamplesAreRequiredForMaskingPreview() {
        var result = service.preview(request("MASK", "EMAIL", null, null, "VARCHAR(100)"));
        assertEquals("PREVIEWED", result.status());
        assertEquals(3, result.samples().size());
        assertTrue(result.samples().stream().allMatch(sample -> sample.input().equals("alex.morgan@example.test")));
        assertTrue(result.samples().stream().allMatch(sample -> sample.output().contains("@")));
        assertEquals(result.samples().get(0).output(), result.samples().get(result.samples().size() - 1).output());
    }

    @Test
    void missingRowAndExternalDependenciesNeverPretendToProduceNullSamples() {
        for (String name : List.of("API", "COPY", "LOOKUP", "TEMPLATE", "CASE", "DATE_AFTER")) {
            var result = service.preview(request("GENERATE", name, "http://127.0.0.1:1/must-not-call", null, "TEXT"));
            assertEquals("CONTEXT_REQUIRED", result.status(), name);
            assertTrue(result.samples().isEmpty(), name);
        }
        for (String name : List.of("SCRIPT", "HASH_LOOKUP", "DIRECT_LOOKUP", "SECURE_LOOKUP", "HASH_LOV", "BY_INDICATOR", "PHONE_SPLIT", "SSN_SPLIT", "DATE_SPLIT")) {
            var result = service.preview(request("MASK", name, "@private-not-to-read", null, "TEXT"));
            assertEquals("CONTEXT_REQUIRED", result.status(), name);
            assertTrue(result.samples().isEmpty(), name);
        }
    }

    @Test
    void customEmailSeedlistsAndArbitraryRegexAreNotExecuted() {
        var custom = service.preview(request("MASK", "EMAIL", "private-uploaded-list.txt", null, "TEXT"));
        assertEquals("CONTEXT_REQUIRED", custom.status());
        assertTrue(custom.samples().isEmpty());
        var regex = service.preview(request("MASK", "PARTIAL_MASK", "(a+)+$", "FIRST_NAME", "TEXT"));
        assertEquals("REVIEW", regex.status());
        assertTrue(regex.samples().isEmpty());
    }

    @Test
    void wrongTypeAndShapeOnlyFunctionsHaveNoMisleadingSuccessfulPreview() {
        var incompatible = service.preview(request("MASK", "EMAIL", null, null, "INTEGER"));
        assertEquals("INCOMPATIBLE", incompatible.status());
        assertTrue(incompatible.samples().isEmpty());
        var ibanLike = service.preview(request("GENERATE", "IBAN_LIKE", null, null, "TEXT"));
        assertEquals("REVIEW", ibanLike.status());
        assertTrue(ibanLike.samples().isEmpty());
    }

    @Test
    void invalidScalarParametersUseSharedValidators() {
        assertThrows(ApiException.class, () -> service.preview(request("MASK", "NUMERIC_BUCKET", "0", null, "DECIMAL")));
        assertThrows(ApiException.class, () -> service.preview(request("MASK", "DATE_GENERALIZE", "QUARTER", null, "DATE")));
        assertThrows(ApiException.class, () -> service.preview(request("GENERATE", "INT_RANGE", "9", "1", "INTEGER")));
        assertThrows(ApiException.class, () -> service.preview(request("GENERATE", "BOOLEAN_WEIGHTED", "101", null, "BOOLEAN")));
        assertThrows(ApiException.class, () -> service.preview(request("GENERATE", "PATTERN", "", null, "TEXT")));
        assertThrows(ApiException.class, () -> service.preview(request("GENERATE", "MISSING_GENERATOR", null, null, "TEXT")));
    }

    @Test
    void previewsHaveInputCountAndComputeBounds() {
        assertThrows(ApiException.class, () -> service.preview(new EntityRulePreviewService.Request("GENERATE", "UUID", null, null, "TEXT", null, 6, null)));
        assertThrows(ApiException.class, () -> service.preview(new EntityRulePreviewService.Request("MASK", "PASSTHROUGH", null, null, "TEXT", List.of("x".repeat(257)), 1, null)));
        assertThrows(ApiException.class, () -> service.preview(new EntityRulePreviewService.Request("MASK", "PASSTHROUGH", null, null, "TEXT", List.of("1", "2", "3", "4", "5", "6"), 1, null)));
        assertThrows(ApiException.class, () -> service.preview(request("GENERATE", "ALPHA", "257", null, "TEXT")));
        assertThrows(ApiException.class, () -> service.preview(request("GENERATE", "LOREM_SENTENCE", "51", null, "TEXT")));
        assertThrows(ApiException.class, () -> service.preview(request("MASK", "FIXED", "x".repeat(2049), null, "TEXT")));
    }

    @Test
    void nullOutputsAreRealNullsNotErrorMarkers() {
        var generated = service.preview(request("GENERATE", "NULL", null, null, "INTEGER"));
        assertEquals("PREVIEWED", generated.status());
        assertEquals(3, generated.samples().size());
        assertTrue(generated.samples().stream().allMatch(sample -> sample.output() == null));
        var masked = service.preview(new EntityRulePreviewService.Request("MASK", "PASSTHROUGH", null, null, "TEXT", Arrays.asList(null, ""), 2, null));
        assertNull(masked.samples().get(0).output());
        assertEquals("", masked.samples().get(masked.samples().size() - 1).output());
    }

    @Test
    void clockDependentGeneratorStatesItsRepeatabilityLimit() {
        var result = service.preview(request("GENERATE", "DATE_RECENT", "7", null, "DATE"));
        assertEquals("PREVIEWED", result.status());
        assertTrue(result.warnings().stream().anyMatch(warning -> warning.contains("current clock")));
    }
}
