package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessEntityControllerReleaseReviewTest {
    private BusinessEntityEnterpriseService enterprise;
    private BusinessEntityReleasePreviewService preview;
    private BusinessEntityController controller;

    @BeforeEach
    void setUp() {
        enterprise = mock(BusinessEntityEnterpriseService.class);
        preview = mock(BusinessEntityReleasePreviewService.class);
        controller = new BusinessEntityController(
                mock(BusinessEntityService.class),
                mock(BusinessEntitySnapshotService.class),
                mock(BusinessEntityReservationService.class),
                enterprise,
                preview,
                mock(BusinessEntityFlowService.class),
                mock(BusinessEntityIdentityService.class),
                mock(BusinessEntitySyncService.class),
                mock(BusinessEntityCapsuleService.class));
    }

    @Test
    void certificationRequiresReviewTokenBeforeEnterpriseCertification() {
        doThrow(ApiException.conflict("review required"))
                .when(preview).assertCertificationReview(42L, null);

        assertThrows(ApiException.class, () -> controller.certifyExecution(
                42L, new BusinessEntityController.CertificationReviewRequest(null)));

        verify(enterprise, never()).certifyExecution(42L);
    }

    @Test
    void validReviewTokenIsVerifiedBeforeCertification() {
        when(enterprise.certifyExecution(42L)).thenReturn(Map.of("status", "CERTIFIED"));

        Map<String, Object> response = controller.certifyExecution(
                42L, new BusinessEntityController.CertificationReviewRequest("signed-review"));

        assertEquals("CERTIFIED", response.get("status"));
        verify(preview).assertCertificationReview(42L, "signed-review");
        verify(enterprise).certifyExecution(42L);
    }

    @Test
    void artifactMetadataRouteIsNoStoreAndDelegatesThroughAuthorizedEnterpriseBoundary() {
        when(enterprise.executionArtifacts(42L)).thenReturn(Map.of(
                "planId", 42L, "retentionDays", 45, "items", java.util.List.of()));

        var response = controller.executionArtifacts(42L);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals(42L, response.getBody().get("planId"));
        verify(enterprise).executionArtifacts(42L);
    }

    @Test
    void artifactDownloadUsesSafeAttachmentAndNoStoreStreamingHeaders() throws Exception {
        byte[] clear = "customer_id,email\r\n1,jane@example.test\r\n".getBytes(StandardCharsets.UTF_8);
        when(enterprise.downloadExecutionArtifact(42L, 7L)).thenReturn(
                new BusinessEntityExecutionOutputService.Download(
                        "bank\"data.csv", "text/csv", clear.length, new ByteArrayInputStream(clear)));

        var response = controller.downloadExecutionArtifact(42L, 7L);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
        assertEquals("attachment; filename=\"bankdata.csv\"",
                response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION));
        assertEquals(MediaType.parseMediaType("text/csv"), response.getHeaders().getContentType());
        assertEquals(clear.length, response.getHeaders().getContentLength());
        assertNotNull(response.getBody());
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();
        response.getBody().writeTo(streamed);
        assertEquals(new String(clear, StandardCharsets.UTF_8), streamed.toString(StandardCharsets.UTF_8));
        verify(enterprise).downloadExecutionArtifact(42L, 7L);
    }
}
