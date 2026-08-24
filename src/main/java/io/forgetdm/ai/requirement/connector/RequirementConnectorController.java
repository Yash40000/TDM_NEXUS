package io.forgetdm.ai.requirement.connector;

import io.forgetdm.ai.requirement.RequirementContracts;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Requirement intake only. No endpoint launches provisioning or invokes the analysis model. */
@RestController
@RequestMapping("/api/agent/requirements/connectors")
public class RequirementConnectorController {
    private final RequirementConnectorService service;

    public RequirementConnectorController(RequirementConnectorService service) { this.service = service; }

    @GetMapping("/catalog")
    public List<RequirementConnectorContracts.CatalogEntry> catalog() { return service.catalog(); }

    @GetMapping
    public List<RequirementConnectorContracts.Connection> list() { return service.list(); }

    @PostMapping("/validate")
    public RequirementConnectorContracts.Validation validate(
            @RequestBody RequirementConnectorContracts.ConfigInput request) {
        return service.validate(request);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RequirementConnectorContracts.Connection create(
            @RequestBody RequirementConnectorContracts.ConfigInput request) {
        return service.create(request);
    }

    @PutMapping("/{connectorId}")
    public RequirementConnectorContracts.Connection update(
            @PathVariable long connectorId,
            @RequestBody RequirementConnectorContracts.ConfigInput request) {
        return service.update(connectorId, request);
    }

    @PostMapping("/{connectorId}/disable")
    public RequirementConnectorContracts.Connection disable(
            @PathVariable long connectorId,
            @RequestBody RequirementConnectorContracts.DisableRequest request) {
        return service.disable(connectorId, request);
    }

    @PostMapping("/{connectorId}/preview")
    public ResponseEntity<RequirementConnectorContracts.Preview> preview(
            @PathVariable long connectorId,
            @RequestBody RequirementConnectorContracts.PreviewRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.preview(connectorId, request));
    }

    @PostMapping("/normalized/preview")
    public ResponseEntity<RequirementConnectorContracts.Preview> previewNormalized(
            @RequestBody RequirementConnectorContracts.NormalizedImportPreviewRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.previewNormalized(request));
    }

    @PostMapping("/import")
    public ResponseEntity<List<RequirementContracts.Detail>> importPreview(
            @RequestBody RequirementConnectorContracts.ImportRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(service.importPreview(request));
    }
}
