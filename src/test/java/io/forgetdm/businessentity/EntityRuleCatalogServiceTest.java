package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.synth.Generators;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class EntityRuleCatalogServiceTest {
    private final EntityRuleCatalogService service = new EntityRuleCatalogService();

    @Test void expandedPacksExposePhysicalTypesAndVisiblePresetSemantics() {
        for (String name : Set.of("BINOMIAL", "POISSON", "GEOMETRIC", "BOUNDARY_INTEGER"))
            assertEquals("COMPATIBLE", service.requireItem("GENERATE", name, "INTEGER").compatibility());
        assertEquals("COMPATIBLE", service.requireItem("GENERATE", "BETA", "NUMBER(10,6)").compatibility());
        assertEquals("COMPATIBLE", service.requireItem("GENERATE", "BUSINESS_DATE", "DATE").compatibility());
        assertEquals("COMPATIBLE", service.requireItem("GENERATE", "UUID_V4", "UUID").compatibility());
        assertEquals("INCOMPATIBLE", service.requireItem("GENERATE", "EAN13", "INTEGER").compatibility());
        assertTrue(service.requireItem("GENERATE", "LOAN_STATUS", "TEXT").description().contains("Vocabulary preset"));
    }

    @Test
    void inventoryComesExactlyFromRuntimeRegistriesWithoutDuplicatesOrInventedNames() {
        var response = service.catalog(null, null, null, false);
        var expected = new HashSet<String>();
        Arrays.stream(MaskFunction.values()).forEach(fn -> expected.add("MASK:" + fn.name()));
        Generators.catalog().forEach(fn -> expected.add("GENERATE:" + fn));
        assertEquals(expected, response.items().stream().map(EntityRuleCatalogService.Item::id).collect(Collectors.toSet()));
        assertEquals(expected.size(), response.total());
        assertEquals(response.total(), response.items().size());
        assertTrue(response.items().stream().allMatch(item -> !item.readinessReason().isBlank()));
    }

    @Test
    void searchSupportsTokensInDescriptionAndNameAndStableOrdering() {
        var found = service.catalog(" generate ", "LUHN visa trillion", "VARCHAR2(19)", false);
        assertEquals(1, found.total());
        assertEquals("CREDIT_CARD_VISA", found.items().get(0).name());
        assertEquals("COMPATIBLE", found.items().get(0).compatibility());
        assertEquals(service.catalog(null, "", "TEXT", false), service.catalog(null, "", "TEXT", false));
        assertEquals(0, service.catalog("MASK", "this-function-does-not-exist", "TEXT", false).total());
    }

    @ParameterizedTest
    @CsvSource({
            "VARCHAR2(100),TEXT", "NVARCHAR(100),TEXT", "CHARACTER VARYING(80),TEXT", "CLOB,TEXT",
            "INTEGER,INTEGER", "BIGINT UNSIGNED,INTEGER", "NUMBER(10),DECIMAL", "NUMERIC,DECIMAL",
            "BINARY_DOUBLE,DECIMAL", "BINARY_FLOAT,DECIMAL", "TIMESTAMP WITH TIME ZONE,TIMESTAMP",
            "DATETIME2,TIMESTAMP", "DATE,DATE", "TIME WITH TIME ZONE,TIME", "BOOLEAN,BOOLEAN",
            "JSONB,JSON", "XMLTYPE,XML", "UNIQUEIDENTIFIER,UUID", "BYTEA,BINARY", "RAW(16),BINARY",
            "VARCHAR[],UNKNOWN", "MY_CUSTOM_DOMAIN,UNKNOWN"
    })
    void recognizesPhysicalTypeFamiliesWithoutGuessingCustomDomains(String type, String expected) {
        assertEquals(expected, EntityRuleCatalogService.typeFamily(type));
    }

    @Test
    void incompatibleFunctionsRemainDiscoverableButCanBeExplicitlyFiltered() {
        var email = service.requireItem("MASK", "EMAIL", "INTEGER");
        assertEquals("INCOMPATIBLE", email.compatibility());
        var onlyCompatible = service.catalog("MASK", "", "INTEGER", true);
        assertTrue(onlyCompatible.items().stream().allMatch(item -> item.compatibility().equals("COMPATIBLE")));
        assertTrue(onlyCompatible.items().stream().anyMatch(item -> item.name().equals("NUMERIC_BUCKET")));
        assertFalse(onlyCompatible.items().stream().anyMatch(item -> item.name().equals("EMAIL")));
        assertEquals("REVIEW", service.requireItem("MASK", "FIXED", "INTEGER").compatibility());
        assertEquals("REVIEW", service.requireItem("GENERATE", "SEQUENCE", "INTEGER").compatibility());
        assertEquals("REVIEW", service.requireItem("MASK", "PHONE", "INTEGER").compatibility());
        assertEquals("REVIEW", service.requireItem("MASK", "EMAIL", null).compatibility());
    }

    @Test
    void parameterContractUsesStableKeysAndReflectsRequiredConfiguration() {
        var minMax = service.requireItem("MASK", "MIN_MAX", "NUMBER(8)");
        assertEquals(Set.of("param1", "param2"), minMax.parameters().stream().map(EntityRuleCatalogService.Parameter::key).collect(Collectors.toSet()));
        assertTrue(minMax.parameters().stream().allMatch(EntityRuleCatalogService.Parameter::required));
        var date = service.requireItem("MASK", "DATE_GENERALIZE", "DATE");
        assertTrue(date.parameters().get(0).required());
        assertFalse(date.parameters().get(1).required());
        var pattern = service.requireItem("GENERATE", "PATTERN", "VARCHAR(20)");
        assertEquals("Character pattern", pattern.parameters().get(0).label());
        assertTrue(pattern.parameters().get(0).required());
        assertEquals("Mean", service.requireItem("GENERATE", "NORMAL_INT", "INTEGER").parameters().get(0).label());
    }

    @Test
    void contextAndLimitsAreExplicitAndNoSavedReferenceNamesAreRead() {
        for (String name : Set.of("API", "COPY", "LOOKUP", "TEMPLATE", "CASE", "DATE_AFTER")) {
            var item = service.requireItem("GENERATE", name, "TEXT");
            assertEquals("CONTEXT_REQUIRED", item.readiness(), name);
            assertFalse(item.dependencies().isEmpty(), name);
        }
        for (String name : Set.of("SCRIPT", "BY_INDICATOR", "PHONE_SPLIT", "HASH_LOOKUP")) {
            assertEquals("CONTEXT_REQUIRED", service.requireItem("MASK", name, "TEXT").readiness());
        }
        assertEquals("REVIEW", service.requireItem("GENERATE", "IBAN_LIKE", "TEXT").readiness());
        assertTrue(service.requireItem("GENERATE", "IBAN_LIKE", "TEXT").readinessReason().contains("does not guarantee"));
        assertEquals("AVAILABLE", service.requireItem("GENERATE", "IBAN", "TEXT").readiness());
        assertTrue(service.requireItem("MASK", "NUMERIC_BUCKET", "DECIMAL").description().contains("May create duplicates"));
    }

    @Test
    void malformedKindsAndOversizedQueriesFailRatherThanReturnAMisleadingCatalog() {
        assertThrows(ApiException.class, () -> service.catalog("SYNTHETIC", "", "", false));
        assertThrows(ApiException.class, () -> service.catalog(null, "q".repeat(161), "", false));
        assertThrows(ApiException.class, () -> service.catalog(null, "", "x".repeat(129), false));
        assertThrows(ApiException.class, () -> service.requireItem("MASK", "UNKNOWN_MASK", "TEXT"));
        assertThrows(ApiException.class, () -> service.requireItem("GENERATE", "UNKNOWN_GENERATOR", "TEXT"));
    }
}
