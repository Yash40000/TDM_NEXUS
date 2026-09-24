package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScenarioDataDiscoveryTest {
    final DataSourceService sources = mock(DataSourceService.class);
    final ScenarioDataDiscovery service = new ScenarioDataDiscovery(sources, new ObjectMapper());
    AccessPrincipal user(String... permissions) { return new AccessPrincipal(1L, "tester", "Tester", Set.of(), Set.of(permissions)); }
    ScenarioDataDiscovery.Request scope() { return new ScenarioDataDiscovery.Request(true, List.of(new ScenarioDataDiscovery.Scope(1L, "bank", List.of("accounts")))); }
    @Test void disabledNeverReadsAnySource() {
        assertFalse(service.discover(null).path("enabled").asBoolean());
        assertFalse(service.discover(new ScenarioDataDiscovery.Request(false, List.of())).path("enabled").asBoolean());
        assertThrows(ApiException.class, () -> service.discover(new ScenarioDataDiscovery.Request(false, scope().sources())));
        verifyNoInteractions(sources);
    }
    @Test void permissionsRequiredBeforeMetadataReads() {
        AccessContext.callAs(user("provision.run"), null, () -> { assertThrows(ApiException.class, () -> service.discover(scope())); return null; });
        verifyNoInteractions(sources);
    }
    @Test void scopedMetadataOnlyNeverReturnsDefaultsRemarksOrCredentials() {
        when(sources.tables(1L, "bank")).thenReturn(List.of(Map.of("table", "accounts")));
        when(sources.columns(1L, "bank", "accounts")).thenReturn(List.of(Map.of("column", "id", "type", "VARCHAR", "size", 40, "defaultValue", "sensitive-default", "remarks", "sensitive-comment")));
        when(sources.foreignKeys(1L, "bank", "accounts")).thenReturn(List.of(Map.of("column", "customer_id", "refTable", "customers", "refColumn", "id", "refSchema", "bank")));
        var value = AccessContext.callAs(user("datasource.read"), null, () -> service.discover(scope()));
        assertEquals("accounts", value.path("tables").get(0).path("table").asText());
        assertFalse(value.toString().contains("sensitive")); assertTrue(value.path("metadataOnly").asBoolean());
        verify(sources).getSourceCapable(1L); verify(sources).columns(1L, "bank", "accounts");
    }
    @Test void broadOrInventedScopesFailClosed() {
        when(sources.tables(1L, "bank")).thenReturn(List.of(Map.of("table", "other")));
        AccessContext.callAs(user("datasource.read"), null, () -> { assertThrows(ApiException.class, () -> service.discover(scope())); return null; });
        verify(sources, never()).columns(anyLong(), anyString(), anyString());
    }
}
