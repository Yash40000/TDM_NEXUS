package io.forgetdm.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.core.mask.MaskContext;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingEngine;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class TestOnlyScriptTemplatesTest {
    private String source(String name) throws Exception {
        String ui = Files.readString(Path.of("frontend/src/features/masking/utils.ts"));
        int start = ui.indexOf("luaSource: ", ui.indexOf("name: \"" + name + "\"")) + 11;
        String literal = ui.substring(start, ui.indexOf('\n', start)).trim();
        assertTrue(Files.readString(Path.of("src/main/resources/static/app.js")).contains("code: " + literal));
        return new ObjectMapper().readValue(literal, String.class);
    }
    private String run(String source, String value, long index, String offset) {
        MaskingEngine engine = new MaskingEngine("template-test-secret");
        engine.setScriptProvider(n -> source);
        return engine.mask(MaskFunction.SCRIPT, "test", value, "template", offset, new MaskContext(index));
    }
    @Test void templatesHaveDistinctInvalidIdentifiersAndDisjointOffsets() throws Exception {
        for (String name : new String[]{"pan-invalid-test-token", "phone-in-test-token", "aadhaar-invalid-test-token"}) {
            String code = source(name);
            String pattern = name.startsWith("pan") ? "[A-Z]{5}[0-9]{5}" : name.startsWith("aadhaar") ? "T[0-9]{11}" : "T[0-9]{9}";
            var seen = new HashSet<String>();
            for (int i = 1; i <= 1000; i++) {
                String a = run(code, "fictional-source", i, "0");
                assertTrue(a.matches(pattern), a);
                assertTrue(seen.add(a), a);
                assertEquals(a, run(code, "another-source", i, "0"));
                assertTrue(seen.add(run(code, "fictional-source", i, "1000")));
            }
            assertNull(run(code, null, 1, "0"));
            assertEquals("", run(code, "", 1, "0"));
        }
    }
    @Test void invalidOffsetsAndExhaustedRangesFailInsteadOfWrapping() throws Exception {
        for (String name : new String[]{"pan-invalid-test-token", "phone-in-test-token", "aadhaar-invalid-test-token"}) {
            String code = source(name);
            for (String offset : new String[]{"-1", "1.5", "abc"})
                assertThrows(RuntimeException.class, () -> run(code, "sample", 1, offset));
            assertThrows(RuntimeException.class, () -> run(code, "sample", 0, "0"));
            long capacity = name.startsWith("pan") ? 1188137600000L : name.startsWith("aadhaar") ? 100000000000L : 1000000000L;
            assertNotNull(run(code, "sample", 1, Long.toString(capacity - 1)));
            assertThrows(RuntimeException.class, () -> run(code, "sample", 2, Long.toString(capacity - 1)));
        }
    }
}
