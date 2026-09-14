package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowConnectionCatalogTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BankingDemoApi demo = mock(BankingDemoApi.class);

    @Test
    void emptyDeploymentHasNoExternalConnectionAndDemoAppearsOnlyWhileRunning() {
        var catalog = catalog("[]", Map.of());
        assertTrue(catalog.connections().isEmpty());
        assertThrows(ApiException.class, () -> catalog.require("banking-demo"));
        when(demo.enabled()).thenReturn(true);
        when(demo.baseUri()).thenReturn(URI.create("http://127.0.0.1:18089/banking/v1"));
        when(demo.token()).thenReturn("only-demo-token");
        var connection = catalog.require("banking-demo");
        assertTrue(connection.demo());
        assertEquals("http://127.0.0.1:18089/banking/v1", connection.baseUrl());
        assertEquals(Map.of("Authorization", "Bearer only-demo-token"), catalog.authentication(connection));
        assertEquals(1, catalog.connections().size());
        when(demo.enabled()).thenReturn(false);
        assertThrows(ApiException.class, () -> catalog.authentication(connection));
    }

    @Test
    void deploymentReferencesResolveOnlyApprovedEnvironmentNames() {
        var configuration = """
                [{"id":"external","label":"Approved test API","baseUrl":"https://api.example.test/v1/",
                  "credentialRef":"FORGETDM_FLOW_SECRET_TEST"}]
                """;
        var bearer = catalog(configuration, Map.of("FORGETDM_FLOW_SECRET_TEST", "secret-token"));
        assertEquals("https://api.example.test/v1", bearer.require("external").baseUrl());
        assertEquals("Bearer secret-token", bearer.authentication(bearer.require("external")).get("Authorization"));
        var full = catalog(configuration, Map.of("FORGETDM_FLOW_SECRET_TEST", "Basic dGVzdDp0ZXN0"));
        assertEquals("Basic dGVzdDp0ZXN0", full.authentication(full.require("external")).get("Authorization"));
        var missing = catalog(configuration, Map.of());
        var failure = assertThrows(ApiException.class, () -> missing.authentication(missing.require("external")));
        assertFalse(failure.getMessage().contains("FORGETDM_FLOW_SECRET_TEST"));
        var invalid = catalog(configuration, Map.of("FORGETDM_FLOW_SECRET_TEST", "secret\r\nInjected: value"));
        failure = assertThrows(ApiException.class, () -> invalid.authentication(invalid.require("external")));
        assertFalse(failure.getMessage().contains("secret"));
        assertNull(failure.getCause());
    }

    @Test
    void callerCannotForgeConnectionPrivilegesOrEndpoint() {
        var catalog = catalog("[{\"id\":\"external\",\"label\":\"API\",\"baseUrl\":\"https://api.example.test/v1\"}]", Map.of());
        assertThrows(ApiException.class, () -> catalog.authentication(new FlowConnectionCatalog.Connection(
                "external", "API", "http://127.0.0.1:18089/banking/v1", null, true, true)));
        assertThrows(ApiException.class, () -> catalog.authentication(new FlowConnectionCatalog.Connection(
                "external", "API", "https://api.example.test/v2", null, false, false)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[{\"id\":\"banking-demo\",\"label\":\"Demo\",\"baseUrl\":\"https://api.example.test\"}]",
            "[{\"id\":\"fake-demo\",\"label\":\"Demo\",\"baseUrl\":\"https://api.example.test\",\"demo\":true}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"http://api.example.test\"}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://api.example.test\",\"credentialRef\":\"PATH\"}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://user:secret@api.example.test\"}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://api.example.test/v1/../admin\"}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://api.example.test/v1/%2e%2e/admin\"}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://api.example.test?token=secret\"}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://127.0.0.1\",\"allowPrivate\":true}]",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://169.254.169.254\",\"allowPrivate\":true}]",
            "[] {\"secret\":\"secret-value\"}",
            "[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://api.example.test\",\"allowPrivate\":\"true\"}]"
    })
    void unsafeConfigurationFailsWithoutLeakingInput(String configuration) {
        var failure = assertThrows(IllegalArgumentException.class, () -> catalog(configuration, Map.of()));
        assertEquals("Invalid API flow deployment connection configuration", failure.getMessage());
        assertNull(failure.getCause());
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "169.254.169.254", "0.0.0.0", "100.100.100.200", "168.63.129.16",
            "224.0.0.1", "198.18.0.1", "192.0.2.1", "::1", "::ffff:127.0.0.1", "fd00::1", "fe80::1",
            "2001:db8::1", "2002:7f00:1::", "64:ff9b::7f00:1", "2001::1", "3fff::1"})
    void localMetadataAndReservedAddressesCannotBeApprovedAsPrivate(String literal) throws Exception {
        assertFalse(FlowConnectionCatalog.allowedAddress(InetAddress.getByName(literal), false));
        assertFalse(FlowConnectionCatalog.allowedAddress(InetAddress.getByName(literal), true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.2.3.4", "172.16.1.1", "192.168.1.2"})
    void onlyExplicitlyApprovedRfc1918IsAllowed(String literal) throws Exception {
        assertFalse(FlowConnectionCatalog.allowedAddress(InetAddress.getByName(literal), false));
        assertTrue(FlowConnectionCatalog.allowedAddress(InetAddress.getByName(literal), true));
        assertDoesNotThrow(() -> catalog("[{\"id\":\"api\",\"label\":\"API\",\"baseUrl\":\"https://"
                + literal + "/v1\",\"allowPrivate\":true}]", Map.of()));
    }

    @Test
    void publicIpv4AndIpv6AreAllowed() throws Exception {
        assertTrue(FlowConnectionCatalog.allowedAddress(InetAddress.getByName("8.8.8.8"), false));
        assertTrue(FlowConnectionCatalog.allowedAddress(InetAddress.getByName("2606:4700:4700::1111"), false));
    }

    private FlowConnectionCatalog catalog(String configuration, Map<String, String> environment) {
        return new FlowConnectionCatalog(json, demo, configuration, environment::get);
    }
}
