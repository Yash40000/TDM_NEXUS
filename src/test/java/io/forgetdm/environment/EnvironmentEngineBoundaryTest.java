package io.forgetdm.environment;
import io.forgetdm.common.ApiException;
import io.forgetdm.provision.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class EnvironmentEngineBoundaryTest {
    @Test void oldProvisionEndpointCannotBypassEnvironmentGuard() {
        var guard=mock(EnvironmentExecutionGuard.class);
        var service=mock(ProvisioningService.class,CALLS_REAL_METHODS);
        service.setEnvironmentGuard(guard);
        var job=new ProvisionJobEntity();job.setJobType("SUBSET_MASK");
        doThrow(ApiException.forbidden("Environment denied")).when(guard).provisioning(job);
        assertThrows(ApiException.class,()->service.submit(job));
        verify(guard).provisioning(job);
    }
    @Test void bothGenerationEndpointsCheckEnvironmentBeforeAnyWork() {
        var guard=mock(EnvironmentExecutionGuard.class);
        var service=mock(SyntheticGenService.class,CALLS_REAL_METHODS);service.setEnvironmentGuard(guard);
        var plan=new SyntheticGenService.GenPlan("demo",List.of(),1L,"DB",10L,"qa",false,false,null,"INSERT","NONE",List.of(),100,0,false,0,false);
        doThrow(ApiException.forbidden("Environment denied")).when(guard).generation(plan,null);
        assertThrows(ApiException.class,()->service.generate(plan));
        assertThrows(ApiException.class,()->service.startGenerate(plan));
        verify(guard,times(2)).generation(plan,null);
    }
}
