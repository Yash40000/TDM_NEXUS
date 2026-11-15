package io.forgetdm.businessentity;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/entity-architectures")
public class EntityArchitectureController {
    private final EntityArchitectureService service;

    public EntityArchitectureController(EntityArchitectureService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public EntityArchitectureService.WorkspaceResponse createDraft(
            @RequestBody EntityArchitectureService.WorkspaceRequest body) {
        return service.createDraft(body);
    }

    @GetMapping
    public List<EntityArchitectureService.ArchitectureSummary> list() {
        return service.listArchitectures();
    }

    @GetMapping("/{entityId}")
    public EntityArchitectureService.WorkspaceResponse get(@PathVariable Long entityId) {
        return service.getWorkspace(entityId);
    }

    @PutMapping("/{entityId}")
    public EntityArchitectureService.WorkspaceResponse saveDraft(
            @PathVariable Long entityId,
            @RequestBody EntityArchitectureService.WorkspaceRequest body) {
        return service.saveDraft(entityId, body);
    }

    @PostMapping("/{entityId}/publish")
    public EntityArchitectureService.WorkspaceResponse publish(
            @PathVariable Long entityId,
            @RequestBody(required = false) EntityArchitectureService.PublishRequest request) {
        return service.publish(entityId, request);
    }

    /** Backward-compatible direct-call overload; HTTP clients may simply omit the request body. */
    public EntityArchitectureService.WorkspaceResponse publish(Long entityId) {
        return service.publish(entityId);
    }

    @PostMapping("/{entityId}/edit")
    public EntityArchitectureService.WorkspaceResponse edit(@PathVariable Long entityId) {
        return service.edit(entityId);
    }

    @GetMapping("/{entityId}/member-keys/repair-preview")
    public EntityArchitectureService.MemberKeyRepairPreview previewMemberKeys(@PathVariable Long entityId) {
        return service.previewMemberKeyRepair(entityId);
    }

    public record RepairRequest(int expectedVersion) {}
    @PostMapping("/{entityId}/member-keys/repair")
    public EntityArchitectureService.WorkspaceResponse repairMemberKeys(
            @PathVariable Long entityId, @RequestBody RepairRequest request) {
        return service.applyMemberKeyRepair(entityId, request.expectedVersion());
    }

    @GetMapping("/{entityId}/versions")
    public List<EntityArchitectureService.VersionSummary> versions(@PathVariable Long entityId) {
        return service.listVersions(entityId);
    }

    @GetMapping("/{entityId}/versions/{versionNo}")
    public EntityArchitectureService.VersionResponse version(@PathVariable Long entityId,
                                                             @PathVariable int versionNo) {
        return service.getVersion(entityId, versionNo);
    }
}
