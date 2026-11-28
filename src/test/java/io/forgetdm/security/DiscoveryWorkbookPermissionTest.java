package io.forgetdm.security;
import io.forgetdm.audit.AuditService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
class DiscoveryWorkbookPermissionTest {
    @Test void workbookExportAndImportRequireManage() {
        var filter=new AccessControlFilter(mock(AccessControlService.class),mock(AuditService.class));
        assertEquals("discovery.manage",filter.requiredPermission("POST","/api/discovery/review-workbook/1/export"));
        assertEquals("discovery.manage",filter.requiredPermission("POST","/api/discovery/review-workbook/1/import"));
    }
}
