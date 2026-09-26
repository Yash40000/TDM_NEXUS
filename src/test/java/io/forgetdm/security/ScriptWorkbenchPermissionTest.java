package io.forgetdm.security;
import io.forgetdm.audit.AuditService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
class ScriptWorkbenchPermissionTest {
    @Test void arbitraryLuaRequiresManageButSavedTestsAndVisibleReferencesRequireRead() {
        var filter = new AccessControlFilter(mock(AccessControlService.class), mock(AuditService.class));
        for (String route : new String[] {"validate", "draft-preview", "reviewed-save"})
            assertEquals("policy.manage", filter.requiredPermission("POST", "/api/policies/scripts/" + route));
        assertEquals("policy.read", filter.requiredPermission("POST", "/api/policies/scripts/saved/preview"));
        assertEquals("policy.read", filter.requiredPermission("GET", "/api/policies/script-references"));
    }
}
