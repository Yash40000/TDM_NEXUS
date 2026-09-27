package io.forgetdm.mapping;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.environment.EnvironmentService;
import org.junit.jupiter.api.Test;
import java.lang.reflect.InvocationTargetException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class MappingTaskEnvironmentTest {
 @Test void modernDatabaseSinkChecksManagedTargetBeforeOpeningConnection() throws Exception {
  var mappings=mock(MappingService.class);doThrow(ApiException.forbidden("Managed destination")).when(mappings).guardLegacyTarget(9L);
  var service=new MappingExecutionService(null,mappings,null,null,null,null,null,null,null,null,null);
  var type=Class.forName("io.forgetdm.mapping.MappingExecutionService$DatabaseSink");var constructor=type.getDeclaredConstructors()[0];constructor.setAccessible(true);
  var denied=assertThrows(InvocationTargetException.class,()->constructor.newInstance(service,new MappingRunEntity(),new ObjectMapper().createObjectNode().put("dataSourceId",9)));
  assertInstanceOf(ApiException.class,denied.getCause());verify(mappings).guardLegacyTarget(9L);service.shutdown();
 }
 @Test void classicMappingUsesSameEnvironmentGuard(){
  var service=mock(MappingService.class,CALLS_REAL_METHODS);var guard=mock(EnvironmentService.class);service.setTaskEnvironments(guard);
  doThrow(ApiException.forbidden("Managed destination")).when(guard).guardTargets(isNull(),eq(EnvironmentService.Action.LOAD),eq(1L),isNull(),anyList());
  assertThrows(ApiException.class,()->service.guardLegacyTarget(9L));
 }
}
