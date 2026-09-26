package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.filevault.ManagedFileVault;
import io.forgetdm.policy.MaskingScriptEntity;
import io.forgetdm.policy.MaskingScriptService;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnstructuredFunctionControllerTest {
    @Test void catalogIncludesSharedFunctionsAndOnlyJobReadyScriptMetadata() throws Exception {
        var service = mock(MaskingScriptService.class);
        var ready = new MaskingScriptEntity(); ready.setName("file-safe"); ready.setVisibility("GLOBAL");
        ready.setDescription("Mask a matched value"); ready.setLuaSource("return 'SECRET_SOURCE'");
        var draft = new MaskingScriptEntity(); draft.setName("private-draft"); draft.setVisibility("PRIVATE");
        when(service.list()).thenReturn(List.of(ready, draft));
        var catalog = new UnstructuredFunctionController(service).functions();
        assertTrue(catalog.functions().containsAll(List.of("SCRIPT", "FIXED", "REDACT", "EMAIL", "IBAN")));
        assertFalse(catalog.functions().stream().anyMatch(List.of("BY_INDICATOR", "PHONE_SPLIT", "SSN_SPLIT", "DATE_SPLIT")::contains));
        assertEquals(List.of("file-safe"), catalog.scripts().stream().map(UnstructuredFunctionController.ScriptOption::name).toList());
        String json = new ObjectMapper().writeValueAsString(catalog);
        assertFalse(json.contains("SECRET_SOURCE")); assertFalse(json.contains("private-draft"));
    }

    @Test void filePreviewExecutesCustomScriptOnOnlyTheCapturedValue() {
        var profiles = mock(UnstructuredProfileRepository.class);
        var profile = new UnstructuredProfileEntity(); profile.setId(7L); profile.setName("script-profile");
        profile.setRulesJson("""
          [{"name":"Reference","piiType":"CUSTOM","pattern":"ref: ([A-Z0-9]+)","function":"SCRIPT",
            "param1":"file-safe","param2":"MASKED","selector":"","enabled":true,"valueGroup":1}]
          """);
        when(profiles.findById(7L)).thenReturn(Optional.of(profile));
        var engine = new MaskingEngine("test-secret");
        engine.setScriptProvider(name -> "file-safe".equals(name) ? "return param .. '-' .. string.sub(value, -2)" : null);
        var service = new UnstructuredMaskingService(profiles, mock(UnstructuredJobRepository.class),
                mock(ManagedFileVault.class), engine, new ObjectMapper(), mock(AuditService.class),
                mock(OwnershipGuard.class), 10000, 10000, 72);
        try {
            var result = service.preview(7L, "ref: AB1234; untouched", "repeatable");
            assertEquals("ref: MASKED-34; untouched", result.get("masked"));
            assertEquals(1L, ((Number) result.get("findingsCount")).longValue());
        } finally { service.shutdown(); }
    }
}
