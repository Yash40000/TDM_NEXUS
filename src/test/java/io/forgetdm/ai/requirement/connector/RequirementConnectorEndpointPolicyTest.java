package io.forgetdm.ai.requirement.connector;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RequirementConnectorEndpointPolicyTest {

    @Test
    void systemDnsResolverIsConstructibleBySpring() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(RequirementConnectorProperties.class);
            context.register(RequirementConnectorDnsResolver.SystemResolver.class);
            context.refresh();

            assertNotNull(context.getBean(RequirementConnectorDnsResolver.class));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.0.0.1", "169.254.169.254", "172.16.1.1",
            "192.168.1.1", "100.64.0.1", "192.0.2.5", "198.51.100.8", "203.0.113.9",
            "::1", "fd00::1", "fe80::1", "2001:db8::1", "::ffff:127.0.0.1",
            "::192.168.1.1", "2002:7f00:1::", "2001::1", "100::1", "2001:10::1",
            "64:ff9b::808:808", "64:ff9b:1::808:808", "::ffff:0:127.0.0.1"})
    void reservedPrivateAndDocumentationAddressesAreNeverRoutable(String literal) throws Exception {
        assertFalse(RequirementConnectorEndpointPolicy.globallyRoutable(InetAddress.getByName(literal)), literal);
    }

    @Test
    void exactAllowlistAndPublicDnsAreRequired() throws Exception {
        RequirementConnectorDnsResolver dns = mock(RequirementConnectorDnsResolver.class);
        when(dns.resolve("jira.example.com"))
                .thenReturn(new InetAddress[]{InetAddress.getByName("8.8.8.8")});
        RequirementConnectorEndpointPolicy policy = new RequirementConnectorEndpointPolicy(properties(), dns);

        var approved = policy.approveBase("JIRA_CLOUD", "https://jira.example.com");
        assertEquals("jira.example.com", approved.host());
        assertThrows(ApiException.class,
                () -> policy.approveBase("JIRA_CLOUD", "https://jira.example.com.evil.test"));
        assertThrows(ApiException.class,
                () -> policy.approveBase("JIRA_CLOUD", "https://jira.example.com?redirect=http://127.0.0.1"));
    }

    @Test
    void dnsRebindingAndCrossAuthorityOrPathRequestsFailBeforeTransportConnect() throws Exception {
        RequirementConnectorDnsResolver dns = mock(RequirementConnectorDnsResolver.class);
        when(dns.resolve("jira.example.com"))
                .thenReturn(new InetAddress[]{InetAddress.getByName("8.8.8.8")},
                        new InetAddress[]{InetAddress.getByName("127.0.0.1")});
        RequirementConnectorEndpointPolicy policy = new RequirementConnectorEndpointPolicy(properties(), dns);
        var approved = policy.approveBase("JIRA_CLOUD", "https://jira.example.com");

        assertThrows(ApiException.class, () -> policy.approveRequest(approved,
                URI.create("https://jira.example.com/rest/api/3/issue/RET-1")));
        assertThrows(ApiException.class, () -> policy.approveRequest(approved,
                URI.create("https://evil.example/rest/api/3/issue/RET-1")));
        assertThrows(ApiException.class, () -> policy.approveRequest(approved,
                URI.create("https://jira.example.com/rest/../admin")));
        assertThrows(ApiException.class, () -> policy.approveRequest(approved,
                URI.create("https://jira.example.com/rest/%2e%2e/admin")));
        assertThrows(ApiException.class, () -> policy.approveRequest(approved,
                URI.create("https://jira.example.com/rest%5c..%5cadmin")));
    }

    @Test
    void knownPublicAddressIsRoutable() throws Exception {
        assertTrue(RequirementConnectorEndpointPolicy.globallyRoutable(InetAddress.getByName("8.8.8.8")));
        assertTrue(RequirementConnectorEndpointPolicy.globallyRoutable(
                InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test
    void systemDnsResolutionHasABoundedDeadline() {
        RequirementConnectorProperties configuration = new RequirementConnectorProperties();
        configuration.setDnsTimeoutSeconds(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var resolver = new RequirementConnectorDnsResolver.SystemResolver(configuration, executor, host -> {
                try { new CountDownLatch(1).await(10, TimeUnit.SECONDS); }
                catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new java.net.UnknownHostException("interrupted");
                }
                return new InetAddress[0];
            });
            assertThrows(java.net.UnknownHostException.class, () -> resolver.resolve("jira.example.com"));
        } finally {
            executor.shutdownNow();
        }
    }

    private static RequirementConnectorProperties properties() {
        RequirementConnectorProperties value = new RequirementConnectorProperties();
        RequirementConnectorProperties.ProviderPolicy jira = new RequirementConnectorProperties.ProviderPolicy();
        jira.setEnabled(true); jira.setAllowedBaseUrls(List.of("https://jira.example.com"));
        value.setProviders(Map.of("JIRA_CLOUD", jira));
        return value;
    }
}
