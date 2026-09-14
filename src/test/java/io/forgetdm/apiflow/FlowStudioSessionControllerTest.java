package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowStudioSessionControllerTest {
    final ObjectMapper json=new ObjectMapper();
    final FlowStudioService flows=mock(FlowStudioService.class);
    final FlowPythonExportService python=mock(FlowPythonExportService.class);
    final FlowConnectionCatalog catalog=mock(FlowConnectionCatalog.class);
    final FlowStudioController controller=new FlowStudioController(flows,null,null,python,catalog);
    final AccessPrincipal reader=new AccessPrincipal(1L,"reader","Reader",Set.of(),Set.of("datascope.read"));
    final String id="38aed441-d0cd-456b-9050-8c3d3c868e92";

    @Test void launchTransfersKeysOnlyToWorkerAndMarksResponseUncacheable() throws Exception {
        when(flows.launch(eq(id),any(FlowSessionCredentials.class))).thenAnswer(call->{
            var keys=call.getArgument(1,FlowSessionCredentials.class);
            assertEquals("fixture-session-only",keys.require("agent"));
            keys.close(); return Map.of("status","RUNNING");
        });
        var response=controller.launch(id,json.readTree("{\"modelKeys\":{\"agent\":\"fixture-session-only\"}}"));
        assertEquals("no-store",response.getHeaders().getCacheControl());
        assertFalse(String.valueOf(response.getBody()).contains("fixture-session-only"));
        verify(flows).launch(eq(id),any(FlowSessionCredentials.class));
        verifyNoMoreInteractions(flows);
    }
    @Test void rejectedLaunchDiscardsKeyAndUnsupportedBodyNeverReachesService() throws Exception {
        when(flows.launch(eq(id),any(FlowSessionCredentials.class))).thenThrow(ApiException.bad("Approval required"));
        assertThrows(ApiException.class,()->controller.launch(id,json.readTree("{\"modelKeys\":{\"agent\":\"fixture-key\"}}")));
        var captured=ArgumentCaptor.forClass(FlowSessionCredentials.class);
        verify(flows).launch(eq(id),captured.capture()); assertTrue(captured.getValue().nodeKeys().isEmpty());
        clearInvocations(flows);
        for(String body:new String[]{"[]","{\"apiKey\":\"wrongplace\"}","{\"modelKeys\":[]}","{\"modelKeys\":{\"agent\":42}}"})
            assertThrows(ApiException.class,()->controller.launch(id,json.readTree(body)));
        verifyNoInteractions(flows);
    }
    @Test void providerListRequiresAuthenticatedReadAccess() {
        assertThrows(ApiException.class,controller::agentProviders);
        assertEquals("LAUNCH_ONLY",AccessContext.callAs(reader,null,controller::agentProviders).get("keyPolicy"));
    }
    @Test void exportRequiresVisiblePublishedCurrentVersionAndNoApplicationConnectionForPureAgent() throws Exception {
        var definition=json.readTree("{\"maxRecords\":1,\"steps\":[]}");
        when(flows.get(id)).thenReturn(Map.of("name","Agent demo","kind","AGENT","status","PUBLISHED","version",2,"publishedVersion",2,"definition",definition));
        when(python.build(definition,"AGENT","Agent demo",null)).thenReturn(new byte[]{1,2});
        assertThrows(ApiException.class,()->controller.exportPython(id));
        var response=AccessContext.callAs(reader,null,()->controller.exportPython(id));
        assertEquals("application/zip",String.valueOf(response.getHeaders().getContentType()));
        assertEquals("no-store",response.getHeaders().getCacheControl());
        verifyNoInteractions(catalog);
        when(flows.get(id)).thenReturn(Map.of("status","DRAFT","version",3,"publishedVersion",2,"definition",definition));
        assertThrows(ApiException.class,()->AccessContext.callAs(reader,null,()->controller.exportPython(id)));
        when(flows.get(id)).thenThrow(ApiException.forbidden("Not visible"));
        assertThrows(ApiException.class,()->AccessContext.callAs(reader,null,()->controller.exportPython(id)));
        verify(python,times(1)).build(any(),anyString(),anyString(),any());
    }
}
