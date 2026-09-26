package io.forgetdm.policy;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskContext;
import io.forgetdm.core.mask.MaskingEngine;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.*;

/** These POST routes require policy.manage via AccessControlFilter. No draft source is persisted by tests. */
@RestController
@RequestMapping("/api/policies/scripts")
public class ScriptWorkbenchController {
    private final MaskingEngine engine;
    private final MaskingScriptService service;
    public ScriptWorkbenchController(MaskingEngine engine, MaskingScriptService service) {
        this.engine = engine; this.service = service;
    }
    public record DraftRequest(String luaSource, String value, String param, String seed, Long rowIndex,
                               Map<String, String> row, Map<String, String> maskedRow) { }
    public record SaveRequest(MaskingScriptEntity script, boolean createOnly, Instant expectedUpdatedAt) { }
    public record SavedPreviewRequest(String name, DraftRequest input) { }

    @PostMapping("/saved/preview")
    public Map<String, String> savedPreview(@RequestBody SavedPreviewRequest request) {
        MaskingScriptEntity script = service.list().stream()
                .filter(s -> s.getName().equalsIgnoreCase(request.name())).findFirst()
                .orElseThrow(() -> ApiException.bad("Saved script is unavailable"));
        DraftRequest input = request.input();
        if (input == null) throw ApiException.bad("Preview input is required");
        return preview(new DraftRequest(script.getLuaSource(), input.value(), input.param(), input.seed(), input.rowIndex(), input.row(), input.maskedRow()));
    }

    @PostMapping("/validate")
    public Map<String, Boolean> validate(@RequestBody DraftRequest request) {
        source(request.luaSource());
        String error = engine.checkScriptSyntax(request.luaSource());
        if (error != null) throw ApiException.bad("Lua syntax error: " + error);
        return Map.of("valid", true);
    }

    @PostMapping("/draft-preview")
    public Map<String, String> preview(@RequestBody DraftRequest request) {
        source(request.luaSource());
        bounded(request.value(), "Sample", 10_000); bounded(request.param(), "Parameter", 2_000);
        bounded(request.seed(), "Seed", 200);
        long index = request.rowIndex() == null ? 1 : request.rowIndex();
        if (index < 1 || index > 1_000_000) throw ApiException.bad("Row index must be between 1 and 1,000,000");
        MaskContext context = new MaskContext(index);
        copyRow(request.row(), context.row); copyRow(request.maskedRow(), context.masked);
        try {
            String masked = engine.withSeed(request.seed()).previewScriptDraft(request.luaSource(), request.value(), request.param(), context);
            return PolicyController.previewResponse(request.value(), masked);
        } catch (IllegalArgumentException | IllegalStateException e) { throw ApiException.bad(e.getMessage()); }
    }

    @PostMapping("/reviewed-save")
    @Transactional
    public MaskingScriptEntity save(@RequestBody SaveRequest request) {
        if (request.script() == null || request.script().getName() == null || request.script().getName().isBlank())
            throw ApiException.bad("Script name is required");
        return service.saveReviewed(request.script(), request.createOnly(), request.expectedUpdatedAt());
    }

    private static void source(String source) {
        if (source == null || source.isBlank()) throw ApiException.bad("Lua source is required");
        bounded(source, "Lua source", 20_000);
    }
    private static void bounded(String value, String label, int max) {
        if (value != null && value.length() > max) throw ApiException.bad(label + " exceeds " + max + " characters");
    }
    private static void copyRow(Map<String, String> input, Map<String, String> target) {
        if (input == null) return;
        if (input.size() > 30) throw ApiException.bad("At most 30 context columns are allowed per context type");
        for (var entry : input.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || key.length() > 128) throw ApiException.bad("Context column name is required (maximum 128 characters)");
            key = key.trim().toLowerCase(Locale.ROOT);
            if (target.containsKey(key)) throw ApiException.bad("Duplicate context column: " + key);
            bounded(entry.getValue(), "Context value", 2_000);
            target.put(key, entry.getValue());
        }
    }
}
