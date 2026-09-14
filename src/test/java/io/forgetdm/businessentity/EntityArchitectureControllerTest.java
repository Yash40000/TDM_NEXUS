package io.forgetdm.businessentity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EntityArchitectureControllerTest {

    @Test
    void publishDelegatesCanonicalVisibilityContract() {
        EntityArchitectureService service = mock(EntityArchitectureService.class);
        EntityArchitectureController controller = new EntityArchitectureController(service);
        EntityArchitectureService.PublishRequest request =
                new EntityArchitectureService.PublishRequest("SHARED");
        EntityArchitectureService.WorkspaceResponse expected =
                mock(EntityArchitectureService.WorkspaceResponse.class);
        when(service.publish(42L, request)).thenReturn(expected);

        assertSame(expected, controller.publish(42L, request));
        verify(service).publish(42L, request);
    }

    @Test
    void legacyNoBodyPublishStillUsesLegacyServiceOverload() {
        EntityArchitectureService service = mock(EntityArchitectureService.class);
        EntityArchitectureController controller = new EntityArchitectureController(service);
        EntityArchitectureService.WorkspaceResponse expected =
                mock(EntityArchitectureService.WorkspaceResponse.class);
        when(service.publish(42L)).thenReturn(expected);

        assertSame(expected, controller.publish(42L));
        verify(service).publish(42L);
    }
}
