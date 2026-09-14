package io.forgetdm.security;

import io.forgetdm.audit.AuditService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class EntityRuleCatalogPermissionTest {
    @Test
    void additiveCatalogRoutesRetainExistingArchitecturePermissions() {
        AccessControlFilter filter = new AccessControlFilter(mock(AccessControlService.class), mock(AuditService.class));
        assertEquals("datascope.read", filter.requiredPermission("GET", "/api/entity-architectures/rule-catalog"));
        assertEquals("datascope.manage", filter.requiredPermission("POST", "/api/entity-architectures/rule-catalog/preview"));
    }
}
