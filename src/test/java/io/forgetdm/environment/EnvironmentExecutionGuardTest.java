package io.forgetdm.environment;
import io.forgetdm.common.ApiException;
import io.forgetdm.provision.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class EnvironmentExecutionGuardTest {
    EnvironmentService environments=mock(EnvironmentService.class);
    EnvironmentExecutionGuard guard=new EnvironmentExecutionGuard(environments);
    EnvironmentService.Environment env=new EnvironmentService.Environment(1L,"QA",null,100,3,5L,true,2,List.of(),List.of());
    ProvisionJobEntity job(String spec) {var j=new ProvisionJobEntity();j.setJobType("SUBSET_MASK");j.setTargetId(10L);j.setSpecJson(spec);return j;}
    void managed(){when(environments.guardTargets(eq(1L),any(),anyLong(),isNull(),anyList())).thenReturn(env);}
    @Test void legacySubmissionStillChecksManagedTarget(){var j=job("{}");guard.provisioning(j);verify(environments).guardTargets(isNull(),eq(EnvironmentService.Action.LOAD),eq(0L),isNull(),argThat(routes->routes.get(0).dataSourceId().equals(10L)));}
    @Test void positiveBoundAndSafeOperationAreRequired(){managed();assertThrows(ApiException.class,()->guard.provisioning(job("{\"environmentId\":1}")));var j=job("{\"environmentId\":1,\"maxDriverRows\":10}");j.setJobType("MASK_COPY");assertThrows(ApiException.class,()->guard.provisioning(j));}
    @Test void replaceRequiresDeleteButInsertDoesNot(){managed();guard.provisioning(job("{\"environmentId\":1,\"maxDriverRows\":10,\"loadAction\":\"INSERT\"}"));verify(environments,never()).authorize(anyLong(),eq(EnvironmentService.Action.DELETE),anyLong(),isNull());guard.provisioning(job("{\"environmentId\":1,\"maxDriverRows\":10,\"loadAction\":\"REPLACE\"}"));verify(environments).authorize(1L,EnvironmentService.Action.DELETE,10,null);}
    @Test void staleEnvironmentBlockedAndDefaultPolicyApplied(){managed();var j=job("{\"environmentId\":1,\"environmentRevision\":2,\"maxDriverRows\":10,\"loadAction\":\"INSERT\"}");guard.provisioning(j);assertEquals(5L,j.getPolicyId());assertThrows(ApiException.class,()->guard.provisioning(job("{\"environmentId\":1,\"environmentRevision\":1,\"maxDriverRows\":10}")));}
    @Test void fractionalIdDoesNotSelectDifferentEnvironment(){assertThrows(ApiException.class,()->guard.provisioning(job("{\"environmentId\":1.5}")));verifyNoInteractions(environments);}
    @Test void generationCountsEveryTableAndChecksDestination(){managed();var p=new SyntheticGenService.GenPlan("demo",List.of(new SyntheticGenService.GenTable("parent",20L,List.of()),new SyntheticGenService.GenTable("child",30L,List.of())),1L,"DB",10L,"qa",false,false,null,"INSERT","NONE",List.of(),100,0,false,0,false);guard.generation(p,1L);verify(environments).guardTargets(eq(1L),eq(EnvironmentService.Action.GENERATE),eq(50L),isNull(),argThat(r->r.get(0).schemaName().equals("qa")));}
}
