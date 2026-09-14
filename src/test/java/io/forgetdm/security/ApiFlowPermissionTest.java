package io.forgetdm.security;

import io.forgetdm.audit.AuditService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class ApiFlowPermissionTest {
    @ParameterizedTest
    @CsvSource({
        "GET,/api/api-flows,datascope.read", "GET,/api/api-flows/connections,datascope.read",
        "POST,/api/api-flows,datascope.manage", "POST,/api/api-flows/demo,datascope.manage",
        "POST,/api/api-flows/flow/publish,datascope.manage", "POST,/api/api-flows/flow/runs,provision.run",
        "POST,/api/api-flows/runs/run/approve,provision.approve", "POST,/api/api-flows/runs/run/launch,provision.run",
        "POST,/api/api-flows/runs/run/cancel,provision.run", "GET,/api/api-flows/runs/run/download,provision.read",
        "POST,/api/api-flows/documents/text,provision.run",
        "POST,/api/api-flows/runs/run/review,provision.approve", "POST,/api/api-flows/runs/run/resume,provision.run"
    })
    void apiFlowRoutesHaveExplicitPermissions(String method,String path,String permission) {
        var filter=new AccessControlFilter(mock(AccessControlService.class),mock(AuditService.class));
        assertEquals(permission,filter.requiredPermission(method,path));
    }
}
