package io.forgetdm.environment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.provision.ProvisionJobEntity;
import io.forgetdm.provision.SyntheticGenService;
import org.springframework.stereotype.Service;
import java.util.*;

/** Shared engine boundary: old endpoints cannot silently write into a managed environment. */
@Service
public class EnvironmentExecutionGuard {
    private final EnvironmentService environments;
    private final ObjectMapper json=new ObjectMapper();
    public EnvironmentExecutionGuard(EnvironmentService environments) {this.environments=environments;}

    public void provisioning(ProvisionJobEntity job) {
        JsonNode spec;
        try {spec=json.readTree(job.getSpecJson()==null?"{}":job.getSpecJson());}
        catch(Exception invalid) {throw ApiException.bad("Invalid provisioning specification");}
        if(spec==null || !spec.isObject())throw ApiException.bad("Provisioning specification must be an object");
        Long id=spec.hasNonNull("environmentId")?positiveId(spec.get("environmentId")):null;
        List<EnvironmentService.Route> routes=job.getTargetId()==null?List.of():List.of(
                new EnvironmentService.Route("default",job.getTargetId(),spec.path("targetSchema").asText(null)));
        long count=spec.path("maxDriverRows").asLong(0);
        boolean extract="EXTRACT_ONLY".equals(spec.path("operationType").asText());
        var environment=environments.guardTargets(id,extract?EnvironmentService.Action.EXTRACT:EnvironmentService.Action.LOAD,count,null,routes);
        if(environment==null)return;
        // Bulk copies and partition exchange do not honor the bounded-driver contract.
        if(!"SUBSET_MASK".equals(job.getJobType()) || count<1 || spec.hasNonNull("exchangePartition"))
            throw ApiException.bad("Managed environments require a bounded subset plan; bulk copy/partition exchange is not supported");
        if(spec.hasNonNull("environmentRevision") && spec.path("environmentRevision").asInt()!=environment.revision())
            throw ApiException.conflict("Environment changed; rebuild the plan before execution");
        if(destructive(spec.path("loadAction").asText("REPLACE")) || destructive(spec.path("targetPrep").asText()))
            environments.authorize(id,EnvironmentService.Action.DELETE,count,null);
        if(!extract && job.getPolicyId()==null)job.setPolicyId(environment.defaultPolicyId());
    }

    public void generation(SyntheticGenService.GenPlan plan,Long environmentId) {
        if(plan==null)throw ApiException.bad("Generation plan is required");
        List<EnvironmentService.Route> routes=new ArrayList<>();
        if(plan.targetDataSourceId()!=null)routes.add(new EnvironmentService.Route("default",plan.targetDataSourceId(),plan.targetSchema()));
        if(plan.targetSystems()!=null)for(var target:plan.targetSystems())if(target.targetDataSourceId()!=null)
            routes.add(new EnvironmentService.Route(target.name(),target.targetDataSourceId(),target.targetSchema()));
        long count=0;
        try {if(plan.tables()!=null)for(var table:plan.tables()) {
            long rows=table.rowCount()==null?100:table.rowCount();
            if(rows<0)throw ApiException.bad("Generation volume must not be negative");
            count=Math.addExact(count,rows);
        }}
        catch(ArithmeticException overflow){throw ApiException.bad("Generation volume is too large");}
        var environment=environments.guardTargets(environmentId,EnvironmentService.Action.GENERATE,count,null,routes);
        if(environment==null)return;
        boolean deletes=Boolean.TRUE.equals(plan.dropTable()) || destructive(plan.targetPrep()) || destructive(plan.loadAction());
        if(plan.targetSystems()!=null)for(var target:plan.targetSystems())
            deletes|=Boolean.TRUE.equals(target.dropTable()) || destructive(target.targetPrep()) || destructive(target.loadAction());
        if(deletes)environments.authorize(environmentId,EnvironmentService.Action.DELETE,count,null);
    }
    private static Long positiveId(JsonNode value) {
        if(!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue()<1)throw ApiException.bad("Invalid environment ID");
        return value.longValue();
    }
    static boolean destructive(String value) {
        return value!=null && Set.of("REPLACE","DELETE","TRUNCATE","TRUNCATE_ONLY","TRUNCATE_CASCADE","DROP","DROP_CREATE").contains(value.toUpperCase(Locale.ROOT));
    }
}
