package io.forgetdm.policy;

import io.forgetdm.core.mask.*;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScriptWorkbenchTest {
    final MaskingEngine engine = new MaskingEngine("test-only-secret");
    final MaskingScriptService service = mock(MaskingScriptService.class);
    final MaskingScriptRepository repo = mock(MaskingScriptRepository.class);
    final ScriptWorkbenchController controller = new ScriptWorkbenchController(engine, service);
    ScriptWorkbenchController.DraftRequest request(String source, String value) {
        return new ScriptWorkbenchController.DraftRequest(source, value, "fallback", "seed", 2L,
                Map.of("TYPE_IND", "P"), Map.of("first_name", "Avery"));
    }
    @Test void draftUsesCurrentSourceAndContextWithoutSavingOrChangingProvider() {
        engine.setScriptProvider(name -> "return 'saved-value'");
        var result = controller.preview(request("return row['type_ind'] .. ':' .. param .. ':' .. rowIndex .. ':' .. forge.masked('first_name')", "input"));
        assertEquals("P:fallback:2:Avery", result.get("masked"));
        assertEquals("saved-value", engine.mask(MaskFunction.SCRIPT, "s", "x", "existing", null, new MaskContext(1)));
        verifyNoInteractions(service, repo);
    }
    @Test void nilEmptyAndLiteralNullAreDistinct() {
        assertNull(controller.preview(request("return value", null)).get("masked"));
        assertEquals("", controller.preview(request("return value", "")).get("masked"));
        assertEquals("(null)", controller.preview(request("return value", "(null)")).get("masked"));
    }
    @Test void compileOnlyDoesNotExecuteAndReturnsLineError() {
        assertTrue(controller.validate(request("error('must not execute')", "")).get("valid"));
        assertThrows(ApiException.class, () -> controller.validate(request("local x =\nreturn x", "")));
        verifyNoInteractions(service, repo);
    }
    @Test void boundsAndDuplicateNormalizedColumnsAreRejected() {
        assertThrows(ApiException.class, () -> controller.preview(request("return value", "x".repeat(10_001))));
        var duplicate = new ScriptWorkbenchController.DraftRequest("return value", "", null, null, 1L, Map.of("X", "a", "x", "b"), null);
        assertThrows(ApiException.class, () -> controller.preview(duplicate));
        assertThrows(ApiException.class, () -> controller.preview(request("return {}", "")));
    }
    @Test void endlessLoopAndProtectedLoopExhaustBudget() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThrows(ApiException.class, () -> controller.preview(request("while true do end", "")));
            assertThrows(ApiException.class, () -> controller.preview(request("while true do pcall(function() while true do end end) end", "")));
        });
    }
    @Test void draftCannotAccessFilesystemOrDebugAndGlobalsDoNotLeak() {
        assertEquals("nil:nil:nil:nil:nil", controller.preview(request("return type(io)..':'..type(os)..':'..type(require)..':'..type(debug)..':'..type(loadfile)", "")).get("masked"));
        controller.preview(request("leak = 'secret'; return leak", ""));
        assertNull(controller.preview(request("return leak", "")).get("masked"));
    }
    @Test void savedPreviewIgnoresSubmittedSourceAndUsesVisibleRegistry() {
        var saved = new MaskingScriptEntity(); saved.setName("safe"); saved.setLuaSource("return 'registry'");
        when(service.list()).thenReturn(List.of(saved));
        assertEquals("registry", controller.savedPreview(new ScriptWorkbenchController.SavedPreviewRequest("safe", request("return 'untrusted'", ""))).get("masked"));
        assertThrows(ApiException.class, () -> controller.savedPreview(new ScriptWorkbenchController.SavedPreviewRequest("private-other", request("return 1", ""))));
    }
    @Test void reviewedSaveRejectsCollisionsAndStaleUpdate() {
        var writer = new MaskingScriptService(repo, engine, mock(io.forgetdm.audit.AuditService.class));
        var saved = new MaskingScriptEntity(); saved.setName("example"); saved.setLuaSource("return value"); saved.setUpdatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        org.springframework.test.util.ReflectionTestUtils.setField(saved, "id", 1L);
        when(repo.lockByName("example")).thenReturn(Optional.of(saved));
        assertThrows(ApiException.class, () -> writer.saveReviewed(saved, true, null));
        assertThrows(ApiException.class, () -> writer.saveReviewed(saved, false, Instant.EPOCH));
        verify(repo, never()).save(any());
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        writer.saveReviewed(saved, false, saved.getUpdatedAt());
        verify(repo).save(saved);
        assertEquals(0, saved.getUpdatedAt().getNano() % 1000);
        verify(repo, never()).findByNameIgnoreCase(any());
    }
}
