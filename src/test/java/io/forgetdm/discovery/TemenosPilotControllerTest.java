package io.forgetdm.discovery;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemenosPilotControllerTest {
    @Test void viewAnalysisIsLocalAndPermissionGated() {
        var example = io.forgetdm.core.temenos.TemenosViewMappings.example();
        assertThrows(ApiException.class, () -> controller.analyzeView(example));
        AccessContext.callAs(actor("discovery.read"), null, () -> { assertNotNull(controller.viewExample().getBody()); assertThrows(ApiException.class, () -> controller.analyzeView(example)); return null; });
        var result = AccessContext.callAs(actor("discovery.manage"), null, () -> controller.analyzeView(example));
        assertEquals("no-store", result.getHeaders().getCacheControl()); verifyNoInteractions(sources, connections);
    }
    @Test void viewInventoryRequiresDatasourcePermissionAndOwnership() {
        var request = new TemenosPilotController.Inspect(4L, "24", "BANK", "F_CUSTOMER", "RECID", "XMLRECORD");
        AccessContext.callAs(actor("discovery.manage"), null, () -> { assertThrows(ApiException.class, () -> controller.inspectViews(request)); return null; });
        verifyNoInteractions(sources, connections);
        when(sources.getSourceCapable(4L)).thenThrow(ApiException.forbidden("Private source"));
        AccessContext.callAs(actor("discovery.manage", "datasource.read"), null, () -> { assertThrows(ApiException.class, () -> controller.inspectViews(request)); return null; });
        verifyNoInteractions(connections);
    }
    @Test void bundledSampleIsReadOnlyAndRequiresDiscoveryAccess() {
        assertThrows(ApiException.class, controller::demo);
        var response = AccessContext.callAs(actor("discovery.read"), null, controller::demo);
        assertNotNull(response.getBody());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verifyNoInteractions(sources, connections);
    }
    private final DataSourceService sources = mock(DataSourceService.class);
    private final ConnectionFactory connections = mock(ConnectionFactory.class);
    private final TemenosPilotController controller = new TemenosPilotController(sources, connections);
    private AccessPrincipal actor(String... permissions) { return new AccessPrincipal(1L, "tester", "Tester", Set.of(), Set.of(permissions)); }
    @Test void syntheticPilotRequiresPermissionAndNoDatabaseAccess() {
        assertThrows(ApiException.class, controller::pilot);
        AccessContext.callAs(actor("discovery.read"), null, () -> { assertThrows(ApiException.class, controller::pilot); return null; });
        var response = AccessContext.callAs(actor("discovery.manage"), null, controller::pilot);
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertNotNull(response.getBody()); verifyNoInteractions(sources, connections);
    }
    @Test void metadataRequiresDatasourcePermissionAndUsesOwnershipGate() {
        var request = new TemenosPilotController.Inspect(4L, "24", "BANK", "F_CUSTOMER", "RECID", "XMLRECORD");
        AccessContext.callAs(actor("discovery.manage"), null, () -> { assertThrows(ApiException.class, () -> controller.inspect(request)); return null; });
        verifyNoInteractions(sources, connections);
        when(sources.getSourceCapable(4L)).thenThrow(ApiException.forbidden("Private source"));
        AccessContext.callAs(actor("discovery.manage", "datasource.read"), null, () -> { assertThrows(ApiException.class, () -> controller.inspect(request)); return null; });
        verify(sources).getSourceCapable(4L); verifyNoInteractions(connections);
    }
    @Test void rejectsMissingFieldsAndNonOracleConnections() {
        AccessContext.callAs(actor("admin.all"), null, () -> {
            assertThrows(ApiException.class, () -> controller.inspect(null));
            DataSourceEntity ds = new DataSourceEntity(); ds.setKind("POSTGRES"); when(sources.getSourceCapable(4L)).thenReturn(ds);
            assertThrows(ApiException.class, () -> controller.inspect(new TemenosPilotController.Inspect(4L, "24", "BANK", "F_ACCOUNT", "RECID", "XMLRECORD")));
            return null;
        });
        verifyNoInteractions(connections);
    }
}
