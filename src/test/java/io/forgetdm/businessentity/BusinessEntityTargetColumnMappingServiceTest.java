package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessEntityTargetColumnMappingServiceTest {
    private final DataSourceService dataSources = mock(DataSourceService.class);
    private final DataSourceEntity source = mock(DataSourceEntity.class);
    private final DataSourceEntity target = mock(DataSourceEntity.class);
    private BusinessEntityTargetColumnMappingService service;

    @BeforeEach
    void setUp() {
        service = new BusinessEntityTargetColumnMappingService(
                dataSources, new ObjectMapper().findAndRegisterModules());
        when(dataSources.getSourceCapable(11L)).thenReturn(source);
        when(dataSources.getTargetCapable(22L)).thenReturn(target);
        when(dataSources.columns(11L, "core", "customers")).thenReturn(List.of(
                column("customer_id"), column("full_name"), column("email_address")));
        when(dataSources.columns(22L, "sit", "CUSTOMER_COPY")).thenReturn(List.of(
                column("CUSTOMER_ID"), column("FULL_NAME"), column("EMAIL")));
    }

    @Test
    void suggestsOnlyUnambiguousSameNameColumnsUsingPhysicalSpelling() {
        List<PhysicalColumnMapping> suggestions = service.suggestSameNameMappings(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"));

        assertEquals(List.of(
                new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"),
                new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "full_name", "FULL_NAME")), suggestions);
    }

    @Test
    void validatesCompleteUserMappingAndCanonicalizesColumnCase() {
        List<PhysicalColumnMapping> result = service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(
                        Map.of("sourceTable", "CUSTOMERS", "targetTable", "customer_copy",
                                "sourceColumn", "CUSTOMER_ID", "targetColumn", "customer_id"),
                        Map.of("sourceTable", "customers", "targetTable", "CUSTOMER_COPY",
                                "sourceColumn", "full_name", "targetColumn", "FULL_NAME"),
                        Map.of("sourceTable", "customers", "targetTable", "CUSTOMER_COPY",
                                "sourceColumn", "email_address", "targetColumn", "EMAIL")));

        assertEquals(List.of(
                new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"),
                new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "full_name", "FULL_NAME"),
                new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "email_address", "EMAIL")), result);
    }

    @Test
    void rejectsIncompleteMappingBeforePlanIsFrozen() {
        ApiException failure = assertThrows(ApiException.class, () -> service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "full_name", "FULL_NAME"))));

        assertTrue(failure.getMessage().contains("customers.email_address"));
    }

    @Test
    void allowsExtraSourceColumnToBeExplicitlyOmittedWhenTargetHasFewerColumns() {
        when(dataSources.columns(22L, "sit", "CUSTOMER_COPY")).thenReturn(List.of(
                column("CUSTOMER_ID"), column("FULL_NAME")));

        List<PhysicalColumnMapping> result = service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "full_name", "FULL_NAME"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "email_address", null,
                                "OMIT_DEFAULT")));

        assertEquals(3, result.size());
        assertTrue(result.get(2).omitted());
        assertEquals(null, result.get(2).targetColumn());
    }

    @Test
    void rejectsUnmappedRequiredTargetColumnWithoutDatabaseDefault() {
        when(dataSources.columns(11L, "core", "customers")).thenReturn(List.of(column("customer_id")));
        when(dataSources.columns(22L, "sit", "CUSTOMER_COPY")).thenReturn(List.of(
                column("CUSTOMER_ID"), requiredColumn("TENANT_ID")));

        ApiException failure = assertThrows(ApiException.class, () -> service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(new PhysicalColumnMapping(
                        "customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"))));

        assertTrue(failure.getMessage().contains("CUSTOMER_COPY.TENANT_ID"));
        assertTrue(failure.getMessage().contains("database default"));
    }

    @Test
    void rejectsUnknownTargetColumnBeforeLaunch() {
        ApiException failure = assertThrows(ApiException.class, () -> service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "full_name", "FULL_NAME"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "email_address", "EMAIL_ADDRESS"))));

        assertTrue(failure.getMessage().contains("No target column named 'CUSTOMER_COPY.EMAIL_ADDRESS'"));
    }

    @Test
    void rejectsTwoSourceColumnsWritingOneTargetColumn() {
        ApiException failure = assertThrows(ApiException.class, () -> service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "customer_id", "CUSTOMER_ID"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "full_name", "FULL_NAME"),
                        new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "email_address", "FULL_NAME"))));

        assertTrue(failure.getMessage().contains("receives more than one source column"));
    }

    @Test
    void rejectsMalformedNonArrayContract() {
        ApiException failure = assertThrows(ApiException.class,
                () -> service.normalize(Map.of("customers", Map.of("customer_id", "CUSTOMER_ID"))));

        assertTrue(failure.getMessage().contains("targetColumnMappings must be an array"));
    }

    @Test
    void exactPhysicalSpellingResolvesCaseDistinctQuotedColumns() {
        when(dataSources.columns(11L, "core", "customers")).thenReturn(List.of(column("email")));
        when(dataSources.columns(22L, "sit", "CUSTOMER_COPY")).thenReturn(List.of(
                column("EMAIL"), column("email")));

        List<PhysicalColumnMapping> result = service.validateAndCanonicalize(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers"),
                List.of(new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "email", "email")));

        assertEquals(List.of(new PhysicalColumnMapping("customers", "CUSTOMER_COPY", "email", "email")), result);
        assertEquals(List.of(), service.suggestSameNameMappings(
                11L, "core", 22L, "sit", Map.of("customers", "CUSTOMER_COPY"), List.of("customers")),
                "auto-match must not guess when folded names are ambiguous");
    }

    @Test
    void sameConnectionAndSchemaUsesExplicitInPlaceCapability() {
        when(dataSources.columns(11L, "core", "customers")).thenReturn(List.of(
                column("customer_id"), column("full_name")));

        List<PhysicalColumnMapping> result = service.suggestSameNameMappings(
                11L, "core", 11L, "core", Map.of(), List.of("customers"));

        assertEquals(2, result.size());
        verify(dataSources).getInPlaceCapable(11L, 11L);
    }

    private static Map<String, Object> column(String name) {
        return Map.of("column", name, "type", "VARCHAR", "nullable", true,
                "autoIncrement", false, "generated", false);
    }

    private static Map<String, Object> requiredColumn(String name) {
        return Map.of("column", name, "type", "VARCHAR", "nullable", false,
                "autoIncrement", false, "generated", false);
    }
}
