package io.forgetdm.ai.requirement.connector;

import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Component;

import java.net.IDN;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Exact deployment allowlist plus public-address pinning for every outbound connector request. */
@Component
public class RequirementConnectorEndpointPolicy {
    private final RequirementConnectorProperties properties;
    private final RequirementConnectorDnsResolver dns;

    public RequirementConnectorEndpointPolicy(RequirementConnectorProperties properties,
                                              RequirementConnectorDnsResolver dns) {
        this.properties = properties;
        this.dns = dns;
    }

    public record ApprovedEndpoint(URI baseUri, String host, InetAddress[] pinnedAddresses) {
        public ApprovedEndpoint {
            pinnedAddresses = pinnedAddresses == null ? new InetAddress[0] : pinnedAddresses.clone();
        }
        @Override public InetAddress[] pinnedAddresses() { return pinnedAddresses.clone(); }
    }

    public ApprovedEndpoint approveBase(String provider, String rawBaseUrl) {
        RequirementConnectorProperties.ProviderPolicy policy = requireAllowlistedBaseNoNetwork(provider, rawBaseUrl);
        URI candidate = canonicalBase(rawBaseUrl);
        InetAddress[] addresses;
        try { addresses = dns.resolve(candidate.getHost()); }
        catch (Exception exception) { throw ApiException.bad("Connector endpoint DNS resolution failed"); }
        if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(address -> !globallyRoutable(address)))
            throw ApiException.bad("Connector endpoint resolves to a private, local, reserved, or ambiguous address");
        return new ApprovedEndpoint(candidate, candidate.getHost(), addresses);
    }

    /** Current deployment-policy validation without DNS or any outbound operation. */
    public RequirementConnectorProperties.ProviderPolicy requireAllowlistedBaseNoNetwork(
            String provider, String rawBaseUrl) {
        RequirementConnectorProperties.ProviderPolicy policy = providerPolicy(provider);
        if (!policy.isEnabled()) throw ApiException.bad("Connector provider is disabled by deployment policy");
        URI candidate = canonicalBase(rawBaseUrl);
        boolean allowed = policy.getAllowedBaseUrls().stream().map(this::canonicalBase)
                .anyMatch(candidate::equals);
        if (!allowed) throw ApiException.bad("Connector endpoint is not on the deployment allowlist");
        return policy;
    }

    /** Revalidates scheme/authority/path and returns a new public-address pin immediately before connect. */
    public ApprovedEndpoint approveRequest(ApprovedEndpoint approvedBase, URI requestUri) {
        if (requestUri == null || requestUri.getUserInfo() != null || requestUri.getFragment() != null
                || !"https".equalsIgnoreCase(requestUri.getScheme()) || requestUri.getHost() == null)
            throw ApiException.bad("Connector request URI violates HTTPS endpoint policy");
        String rawPath = requestUri.getRawPath();
        if (rawPath == null || rawPath.contains("%") || rawPath.contains("\\")
                || !requestUri.normalize().getRawPath().equals(rawPath)
                || Arrays.stream(rawPath.split("/", -1)).anyMatch(segment -> ".".equals(segment) || "..".equals(segment)))
            throw ApiException.bad("Connector request path contains prohibited encoding or dot segments");
        String requestHost = asciiHost(requestUri.getHost());
        int requestPort = effectivePort(requestUri);
        if (!requestHost.equals(approvedBase.host()) || requestPort != effectivePort(approvedBase.baseUri()))
            throw ApiException.bad("Connector request cannot change the approved endpoint authority");
        String basePath = normalizedPath(approvedBase.baseUri().getPath());
        String requestPath = normalizedPath(requestUri.getPath());
        if (!(requestPath.equals(basePath) || requestPath.startsWith(basePath.endsWith("/") ? basePath : basePath + "/")))
            throw ApiException.bad("Connector request escaped the approved endpoint path");
        InetAddress[] current;
        try { current = dns.resolve(requestHost); }
        catch (Exception exception) { throw ApiException.bad("Connector endpoint DNS resolution failed"); }
        if (current.length == 0 || Arrays.stream(current).anyMatch(address -> !globallyRoutable(address)))
            throw ApiException.bad("Connector endpoint DNS changed to a prohibited address");
        return new ApprovedEndpoint(approvedBase.baseUri(), requestHost, current);
    }

    public RequirementConnectorProperties.ProviderPolicy providerPolicy(String provider) {
        String key = provider == null ? "" : provider.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        RequirementConnectorProperties.ProviderPolicy value = properties.getProviders().get(key);
        if (value == null) throw ApiException.bad("Connector provider has no deployment policy");
        return value;
    }

    private URI canonicalBase(String raw) {
        try {
            URI uri = URI.create(raw == null ? "" : raw.trim()).normalize();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
                throw new IllegalArgumentException();
            if (uri.getRawPath() != null && (uri.getRawPath().contains("%") || uri.getRawPath().contains("\\")))
                throw new IllegalArgumentException();
            String host = asciiHost(uri.getHost());
            String path = normalizedPath(uri.getPath());
            String authority = effectivePort(uri) == 443 ? host : host + ":" + effectivePort(uri);
            return URI.create("https://" + authority + ("/".equals(path) ? "" : path));
        } catch (Exception exception) {
            throw ApiException.bad("Connector baseUrl must be an allowlisted HTTPS origin without credentials, query, or fragment");
        }
    }

    private static String asciiHost(String value) {
        String host = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES);
    }

    private static int effectivePort(URI uri) { return uri.getPort() < 0 ? 443 : uri.getPort(); }
    private static String normalizedPath(String value) {
        String path = value == null || value.isBlank() ? "/" : value;
        if (!path.startsWith("/")) path = "/" + path;
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return path;
    }

    static boolean globallyRoutable(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address && bytes.length == 4) {
            return globallyRoutableIpv4(bytes, 0);
        }
        if (address instanceof Inet6Address && bytes.length == 16) {
            int first = bytes[0] & 255;
            if ((first & 0xfe) == 0xfc) return false; // RFC 4193 unique-local fc00::/7
            if ((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x02) return false; // 6to4
            if ((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x01
                    && bytes[2] == 0 && bytes[3] == 0) return false; // Teredo 2001::/32
            if ((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x01
                    && (bytes[2] & 255) == 0x0d && (bytes[3] & 255) == 0xb8) return false; // documentation
            if ((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x01
                    && bytes[2] == 0 && (((bytes[3] & 255) & 0xf0) == 0x10
                    || ((bytes[3] & 255) & 0xf0) == 0x20)) return false; // ORCHID/ORCHIDv2
            boolean discardOnly = (bytes[0] & 255) == 0x01 && bytes[1] == 0;
            for (int i = 2; i < 8; i++) discardOnly &= bytes[i] == 0;
            if (discardOnly) return false; // 100::/64 discard-only
            if ((bytes[0] & 255) == 0x00 && (bytes[1] & 255) == 0x64
                    && (bytes[2] & 255) == 0xff && (bytes[3] & 255) == 0x9b) {
                boolean wellKnown = true;
                for (int i = 4; i < 12; i++) wellKnown &= bytes[i] == 0;
                boolean localUse = bytes[4] == 0 && bytes[5] == 1;
                if (wellKnown || localUse) return false; // NAT64 well-known/local-use prefixes
            }
            boolean compatible = true;
            for (int i = 0; i < 12; i++) compatible &= bytes[i] == 0;
            if (compatible) return false; // deprecated IPv4-compatible ::/96
            boolean translatable = true;
            for (int i = 0; i < 8; i++) translatable &= bytes[i] == 0;
            translatable &= (bytes[8] & 255) == 0xff && (bytes[9] & 255) == 0xff
                    && bytes[10] == 0 && bytes[11] == 0;
            if (translatable) return false; // IPv4-translatable ::ffff:0:0/96
            boolean mapped = true;
            for (int i = 0; i < 10; i++) mapped &= bytes[i] == 0;
            mapped &= (bytes[10] & 255) == 0xff && (bytes[11] & 255) == 0xff;
            if (mapped) return globallyRoutableIpv4(bytes, 12);
        }
        return true;
    }

    private static boolean globallyRoutableIpv4(byte[] bytes, int offset) {
        int a = bytes[offset] & 255, b = bytes[offset + 1] & 255, c = bytes[offset + 2] & 255;
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false;
        if (a == 100 && b >= 64 && b <= 127) return false;
        if (a == 169 && b == 254) return false;
        if (a == 172 && b >= 16 && b <= 31) return false;
        if (a == 192 && (b == 0 || b == 168)) return false;
        if (a == 192 && b == 0 && c == 2) return false;
        if (a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100))) return false;
        return !(a == 203 && b == 0 && c == 113);
    }
}
