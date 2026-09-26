package io.forgetdm.dataset;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.GovernedReferenceGuard;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DataSetTableMapValidationTest {
    private final DataSetDefinitionRepository definitions = mock(DataSetDefinitionRepository.class);
    private final TableProfileRepository profiles = mock(TableProfileRepository.class);
    private final DataSourceService sources = mock(DataSourceService.class);
    private DataSetDefinitionEntity definition;
    private DataSetService service;

    @BeforeEach void setup() {
        definition = new DataSetDefinitionEntity();
        definition.setName("mapping-test"); definition.setDataSourceId(1L); definition.setSchemaName("banking");
        definition.setTargetDataSourceId(2L); definition.setTargetSchemaName("test_bank");
        when(definitions.findById(71L)).thenReturn(Optional.of(definition));
        DataSourceEntity source = new DataSourceEntity(); source.setName("Source"); source.setRole("SOURCE");
        DataSourceEntity target = new DataSourceEntity(); target.setName("Target"); target.setRole("TARGET");
        when(sources.get(1L)).thenReturn(source); when(sources.getSourceCapable(1L)).thenReturn(source);
        when(sources.getTargetCapable(2L)).thenReturn(target);
        when(sources.tables(1L, "banking")).thenReturn(List.of(Map.of("table", "customers")));
        when(sources.tables(2L, "test_bank")).thenReturn(List.of(Map.of("table", "CUSTOMERS")));
        when(profiles.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(profiles.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service = new DataSetService(definitions, profiles, null, null, null, null, null, sources,
                null, mock(AuditService.class), null, null, mock(OwnershipGuard.class), mock(GovernedReferenceGuard.class));
    }

    private TableProfileEntity profile(String target) {
        TableProfileEntity p = new TableProfileEntity(); p.setTableName("customers"); p.setTargetTableName(target); p.setIncluded(true); return p;
    }

    @Test void existingTargetIsVerifiedAndCanonicalizedBeforeSave() {
        TableProfileEntity p = profile(null); p.setFilterExpr(" WHERE status = 'ACTIVE'\n AND balance > 100 ");
        service.saveProfiles(71L, List.of(p));
        assertEquals("CUSTOMERS", p.getTargetTableName());
        assertEquals("status = 'ACTIVE'\n AND balance > 100", p.getFilterExpr());
        verify(sources).getTargetCapable(2L);
        verify(profiles).saveAll(anyList());
    }

    @Test void missingTargetDoesNotDeleteOrReplaceExistingMappings() {
        var error = assertThrows(ApiException.class, () -> service.saveProfiles(71L, List.of(profile("typo"))));
        assertTrue(error.getMessage().contains("not found or is not visible"));
        verify(profiles, never()).deleteByDatasetId(anyLong()); verify(profiles, never()).saveAll(anyList());
    }

    @Test void singleProfileEndpointAlsoRejectsMissingTarget() {
        assertThrows(ApiException.class, () -> service.saveProfile(71L, profile("typo")));
        verify(profiles, never()).deleteById(anyLong()); verify(profiles, never()).save(any());
    }

    @Test void unavailableMetadataIsNotTreatedAsValid() {
        when(sources.tables(2L, "test_bank")).thenThrow(ApiException.bad("Metadata access denied"));
        assertThrows(ApiException.class, () -> service.saveProfiles(71L, List.of(profile(null))));
        verify(profiles, never()).deleteByDatasetId(anyLong());
    }

    @Test void sourceOnlyDraftDoesNotRequireADestination() {
        definition.setTargetDataSourceId(null);
        service.saveProfiles(71L, List.of(profile(null)));
        verify(sources, never()).tables(2L, "test_bank");
    }

    @Test void excludedTableDoesNotRequireTarget() {
        TableProfileEntity p = profile("future_table"); p.setIncluded(false);
        service.saveProfiles(71L, List.of(p));
        verify(sources, never()).tables(2L, "test_bank");
    }

    @Test void targetAccessIsCheckedBeforeReadingCatalog() {
        when(sources.getTargetCapable(2L)).thenThrow(ApiException.bad("Target not permitted"));
        assertThrows(ApiException.class, () -> service.saveProfiles(71L, List.of(profile(null))));
        verify(sources, never()).tables(2L, "test_bank");
        verify(profiles, never()).deleteByDatasetId(anyLong());
    }

    @Test void conditionsAcceptOptionalWhereAndPreserveLiterals() {
        assertEquals("name LIKE 'A%'", DataSetService.normalizeTableCondition(" where name LIKE 'A%' "));
        assertEquals("name = 'O''Brien'", DataSetService.normalizeTableCondition("name = 'O''Brien'"));
        assertNull(DataSetService.normalizeTableCondition("  "));
    }

    @Test void statementOrEmptyWhereRejectedBeforeProfileDeletion() {
        for (String value : List.of("WHERE", "SELECT * FROM customers", "WITH a AS (SELECT 1) SELECT * FROM a", "x=1; DELETE FROM customers")) {
            var p = profile(null); p.setFilterExpr(value);
            assertThrows(ApiException.class, () -> service.saveProfiles(71L, List.of(p)));
        }
        verify(profiles, never()).deleteByDatasetId(anyLong());
    }
}
