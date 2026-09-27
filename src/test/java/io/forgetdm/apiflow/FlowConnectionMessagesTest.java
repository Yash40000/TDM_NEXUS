package io.forgetdm.apiflow;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A missing connection says which switch or setting turns it on. */
class FlowConnectionMessagesTest {

    @Test
    void demoConnectionsNameTheirEnvironmentSwitch() {
        assertTrue(FlowConnectionCatalog.unavailable("architecture-banking-demo").contains("FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true"));
        assertTrue(FlowConnectionCatalog.unavailable("banking-demo").contains("FORGETDM_API_FLOW_DEMO_ENABLED=true"));
        assertTrue(FlowConnectionCatalog.unavailable("").contains("Flow settings"));
    }

    @Test
    void configuredConnectionIdsAreClippedAndPrintable() {
        assertEquals("API flow connection is not available: 'core?api' is not configured in FORGETDM_API_FLOW_CONNECTIONS on this backend.",
                FlowConnectionCatalog.unavailable("core\napi"));
        assertTrue(FlowConnectionCatalog.unavailable("x".repeat(500)).length() < 200);
    }
}
