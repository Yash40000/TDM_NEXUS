package io.forgetdm.businessentity;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Entity tasks on a target: clone with new keys, reload a capsule version, delete an entity's rows.
 * Every task is a dry run unless the request says {@code "dryRun": false}. Writes need
 * datascope.manage (the Business Entity route rule) and, for capsule-based tasks, a PROVISION grant.
 */
@RestController
@RequestMapping("/api/business-entities")
public class BusinessEntityLifecycleController {
    private final BusinessEntityLifecycleService lifecycle;

    public BusinessEntityLifecycleController(BusinessEntityLifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @PostMapping("/capsules/{instanceId}/clone")
    public BusinessEntityLifecycleService.TaskResult clone(@PathVariable Long instanceId,
                                                          @RequestBody BusinessEntityLifecycleService.CloneRequest body) {
        return lifecycle.clone(instanceId, body);
    }

    @PostMapping("/capsules/{instanceId}/versions/{versionNo}/reload")
    public BusinessEntityLifecycleService.TaskResult reload(@PathVariable Long instanceId, @PathVariable int versionNo,
                                                           @RequestBody BusinessEntityLifecycleService.ReloadRequest body) {
        return lifecycle.reloadVersion(instanceId, versionNo, body);
    }

    @PostMapping("/{id}/footprint/delete")
    public BusinessEntityLifecycleService.TaskResult delete(@PathVariable Long id,
                                                           @RequestBody BusinessEntityLifecycleService.DeleteRequest body) {
        return lifecycle.deleteFootprint(id, body);
    }

    @GetMapping("/{id}/entity-tasks")
    public List<Map<String, Object>> runs(@PathVariable Long id) {
        return lifecycle.runs(id);
    }

    /** Record what an UNCERTAIN run actually did, after checking the target. */
    @PostMapping("/entity-tasks/{runId}/reconcile")
    public Map<String, Object> reconcile(@PathVariable Long runId,
                                         @RequestBody BusinessEntityLifecycleService.ReconcileRequest body) {
        return lifecycle.reconcile(runId, body);
    }

    @GetMapping("/entity-tasks/{runId}/key-mappings")
    public Map<String, Object> keyMappings(@PathVariable Long runId) {
        return lifecycle.keyMappings(runId);
    }
}
