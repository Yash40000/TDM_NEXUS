package io.forgetdm.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.core.mask.MaskContext;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingEngine;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MaskingPreviewNullSemanticsTest {
    @Test
    void serializerPreservesNullEmptyAndLiteralText() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        for (String output : new String[]{null, "", "(null)", "0", "false"}) {
            var json = mapper.readTree(mapper.writeValueAsString(PolicyController.previewResponse(null, output)));
            assertTrue(json.get("original").isNull());
            if (output == null) assertTrue(json.get("masked").isNull());
            else assertEquals(output, json.get("masked").asText());
        }
    }

    @Test
    void scalarAndStructuredPreviewKeepActualNull() {
        MaskingEngine engine = new MaskingEngine("fictional-test-key") {
            @Override public MaskingEngine withSeed(String seed) { return this; }
            @Override public String mask(MaskFunction fn, String salt, String value, String param1, String param2, MaskContext ctx) { return null; }
            @Override public String maskStructured(String config, String value, MaskContext ctx) { return null; }
        };
        PolicyController controller = new PolicyController(null, null, engine, null, null, null, null);
        Map<String, String> scalar = new HashMap<>();
        scalar.put("function", "EMAIL");
        scalar.put("value", null);
        var response = controller.preview(scalar);
        assertTrue(response.containsKey("masked"));
        assertNull(response.get("masked"));
        assertNull(response.get("original"));
        var structured = controller.preview(Map.of("structuredConfig", "{}", "value", ""));
        assertEquals("", structured.get("original"));
        assertNull(structured.get("masked"));
    }
}
