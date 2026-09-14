package io.forgetdm.businessentity;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Existing architecture authorization applies: metadata read; preview requires datascope.manage. */
@RestController
@RequestMapping("/api/entity-architectures/rule-catalog")
public class EntityRuleCatalogController {
    private final EntityRuleCatalogService catalog;
    private final EntityRulePreviewService preview;

    public EntityRuleCatalogController(EntityRuleCatalogService catalog, EntityRulePreviewService preview) {
        this.catalog = catalog;
        this.preview = preview;
    }

    @GetMapping
    public EntityRuleCatalogService.Response catalog(@RequestParam(required = false) String kind,
                                                     @RequestParam(required = false) String q,
                                                     @RequestParam(required = false) String dataType,
                                                     @RequestParam(defaultValue = "false") boolean compatibleOnly) {
        return catalog.catalog(kind, q, dataType, compatibleOnly);
    }

    @PostMapping("/preview")
    public EntityRulePreviewService.Response preview(@RequestBody EntityRulePreviewService.Request body) {
        return preview.preview(body);
    }
}
