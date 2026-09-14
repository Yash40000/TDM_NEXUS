package io.forgetdm.apiflow;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class FlowSessionCredentialsTest {
    @Test void launchOwnedSecretsAreRedactedAndClosedIdempotently() {
        var keys = new FlowSessionCredentials(Map.of("agent", "fixture-key-only"));
        assertTrue(keys.contains("agent")); assertEquals("fixture-key-only", keys.require("agent"));
        assertFalse(keys.toString().contains("fixture-key"));
        assertThrows(ApiException.class, () -> keys.assertNoSecrets("reflection fixture-key-only"));
        keys.close(); keys.close();
        assertFalse(keys.contains("agent")); assertTrue(keys.nodeKeys().isEmpty());
        assertThrows(ApiException.class, () -> keys.require("agent"));
    }
    @Test void invalidValuesNeverAppearInValidationMessages() {
        for (String value : new String[]{"", "bad\nheader-value", "bad key", "x".repeat(8193)}) {
            var failure = assertThrows(ApiException.class, () -> new FlowSessionCredentials(Map.of("agent", value)));
            if (!value.isEmpty()) assertFalse(failure.getMessage().contains(value));
        }
        assertThrows(ApiException.class, () -> new FlowSessionCredentials(Map.of("../node", "fixture-key")));
        assertDoesNotThrow(() -> new FlowSessionCredentials(null).close());
    }
}
