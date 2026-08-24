package io.forgetdm.ai.requirement.connector;

import io.forgetdm.ai.requirement.RequirementContracts;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementConnectorControllerTest {
    @Test
    void previewAndAtomicBatchImportDelegateWithoutExecutionEndpoints() {
        RequirementConnectorService service = mock(RequirementConnectorService.class);
        RequirementConnectorController controller = new RequirementConnectorController(service);
        var previewRequest = new RequirementConnectorContracts.PreviewRequest(
                new RequirementConnectorContracts.Selector("RET", "RET-1", null, null, 1));
        RequirementConnectorContracts.Preview preview = mock(RequirementConnectorContracts.Preview.class);
        when(service.preview(7L, previewRequest)).thenReturn(preview);
        var importRequest = new RequirementConnectorContracts.ImportRequest("a".repeat(43), List.of(
                new RequirementConnectorContracts.ImportSelection("RET-1", "9", "b".repeat(64))));
        List<RequirementContracts.Detail> imported = List.of(mock(RequirementContracts.Detail.class));
        when(service.importPreview(importRequest)).thenReturn(imported);

        var previewResponse = controller.preview(7L, previewRequest);
        var importResponse = controller.importPreview(importRequest);
        assertSame(preview, previewResponse.getBody());
        assertSame(imported, importResponse.getBody());
        org.junit.jupiter.api.Assertions.assertEquals("no-store",
                previewResponse.getHeaders().getCacheControl());
        org.junit.jupiter.api.Assertions.assertEquals("no-store",
                importResponse.getHeaders().getCacheControl());
        verify(service).preview(7L, previewRequest);
        verify(service).importPreview(importRequest);
    }
}
