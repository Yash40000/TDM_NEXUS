package io.forgetdm.apiflow;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Deployment-owned endpoints. Credentials are resolved only when making an outbound request. */
@Component
public class FlowConnectionCatalog {
    private static final String DEMO_ID = "banking-demo";
    private static final Set<String> CONFIG_FIELDS = Set.of(
            "id", "label", "baseUrl", "credentialRef", "allowPrivate", "demo");
    private final Map<String, Connection> configured;
    private final BankingDemoApi demo;
    @Autowired(required = false)
    private ArchitectureDemoBank architectureDemo;
    private final Function<String, String> environment;

    public record Connection(String id, String label, String baseUrl, String credentialRef,
                             boolean allowPrivate, boolean demo) {}

    @Autowired
    public FlowConnectionCatalog(ObjectMapper json, BankingDemoApi demo,
                                 @Value("${FORGETDM_API_FLOW_CONNECTIONS:[]}") String configuration) {
        this(json, demo, configuration, System::getenv);
    }

    FlowConnectionCatalog(ObjectMapper json, BankingDemoApi demo, String configuration,
                          Function<String, String> environment) {
        this.demo = demo;
        this.environment = environment;
        this.configured = parse(json, configuration);
    }

    public List<Connection> connections() {
        List<Connection> result = new ArrayList<>();
        if (demo.enabled()) result.add(demoConnection());
        if (architectureDemo != null && architectureDemo.enabled()) result.add(architectureDemoConnection());
        result.addAll(configured.values());
        return List.copyOf(result);
    }

    public Connection require(String id) {
        if (DEMO_ID.equals(id) && demo.enabled()) return demoConnection();
        if (ArchitectureDemoBank.CONNECTION_ID.equals(id) && architectureDemo != null && architectureDemo.enabled()) return architectureDemoConnection();
        Connection connection = id == null ? null : configured.get(id);
        if (connection == null) throw ApiException.notFound(unavailable(id));
        return connection;
    }

    /** Says which switch turns the connection on; the id comes from a saved flow, so it is clipped and printable only. */
    static String unavailable(String id) {
        if (DEMO_ID.equals(id)) return "API flow connection is not available: the banking demo API is off. "
                + "Start the backend with FORGETDM_API_FLOW_DEMO_ENABLED=true to use it.";
        if (ArchitectureDemoBank.CONNECTION_ID.equals(id)) return "API flow connection is not available: the architecture demo API is off. "
                + "Start the backend with FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true (or FORGETDM_API_FLOW_DEMO_ENABLED=true) to use it.";
        if (id == null || id.isBlank()) return "API flow connection is not available: choose a connection in Flow settings.";
        String shown = id.replaceAll("[^A-Za-z0-9._-]", "?");
        if (shown.length() > 64) shown = shown.substring(0, 64) + "…";
        return "API flow connection is not available: '" + shown + "' is not configured in FORGETDM_API_FLOW_CONNECTIONS on this backend.";
    }

    /** A public record is never authority to supply a different host or turn on demo privileges. */
    Connection registered(Connection supplied) {
        if (supplied == null) throw ApiException.bad("An API flow connection is required");
        Connection actual = require(supplied.id());
        if (!actual.equals(supplied)) throw ApiException.bad("API flow connection differs from deployment policy");
        return actual;
    }

    public Map<String, String> authentication(Connection connection) {
        Connection actual = registered(connection);
        if (actual.demo()) return authorization("Bearer " + (ArchitectureDemoBank.CONNECTION_ID.equals(actual.id())
                ? architectureDemo.api().token() : demo.token()));
        if (actual.credentialRef() == null) return Map.of();
        String secret;
        try { secret = environment.apply(actual.credentialRef()); }
        catch (RuntimeException exception) { throw ApiException.bad("API flow credential is unavailable"); }
        if (secret == null || secret.isBlank()) throw ApiException.bad("API flow credential is unavailable");
        // A full HTTP authorization value may contain a scheme; a bare token defaults to Bearer.
        return authorization(secret.matches("[A-Za-z][A-Za-z0-9_-]* .+") ? secret : "Bearer " + secret);
    }

    private static Map<String, String> authorization(String value) {
        if (value == null || value.length() > 8192 || value.chars().anyMatch(c -> c < 32 || c == 127))
            throw ApiException.bad("API flow credential has an invalid format");
        return Map.of("Authorization", value);
    }

    private Connection demoConnection() {
        URI uri = demo.baseUri();
        if (uri == null || !"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost())
                || uri.getPort() < 1 || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !safePath(uri.getRawPath()))
            throw ApiException.bad("Isolated banking demo connection is unavailable");
        return new Connection(DEMO_ID, "Isolated banking demo API", uri.toString(), null, false, true);
    }

    private Connection architectureDemoConnection() {
        return new Connection(ArchitectureDemoBank.CONNECTION_ID, "Architecture demo - fictional banking API",
                architectureDemo.api().baseUri().toString(), null, false, true);
    }

    private static Map<String, Connection> parse(ObjectMapper supplied, String configuration) {
        try {
            if (configuration == null || configuration.length() > 65_536) throw new IllegalArgumentException();
            ObjectMapper json = supplied.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
            json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(8).maxStringLength(4096).maxNumberLength(32).build());
            JsonNode entries = json.readTree(configuration);
            if (entries == null || !entries.isArray() || entries.size() > 32) throw new IllegalArgumentException();
            Map<String, Connection> result = new LinkedHashMap<>();
            for (JsonNode entry : entries) {
                if (!entry.isObject()) throw new IllegalArgumentException();
                entry.fieldNames().forEachRemaining(name -> {
                    if (!CONFIG_FIELDS.contains(name)) throw new IllegalArgumentException();
                });
                String id = requiredText(entry, "id"), label = requiredText(entry, "label");
                if (!id.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}") || DEMO_ID.equals(id) || ArchitectureDemoBank.CONNECTION_ID.equals(id)
                        || label.length() > 120 || label.chars().anyMatch(c -> c < 32 || c == 127)
                        || result.containsKey(id)) throw new IllegalArgumentException();
                String credentialRef = null;
                if (entry.hasNonNull("credentialRef")) {
                    credentialRef = requiredText(entry, "credentialRef");
                    if (credentialRef.length() > 128 || !credentialRef.matches("FORGETDM_FLOW_SECRET_[A-Z0-9_]+"))
                        throw new IllegalArgumentException();
                }
                boolean allowPrivate = optionalBoolean(entry, "allowPrivate");
                if (optionalBoolean(entry, "demo")) throw new IllegalArgumentException();
                URI base = externalBase(requiredText(entry, "baseUrl"));
                // Literal hosts are checked without any network access during application startup.
                String host = unbracket(base.getHost());
                if ((host.contains(":") || host.matches("[0-9.]+"))
                        && !allowedAddress(InetAddress.getByName(host), allowPrivate))
                    throw new IllegalArgumentException();
                result.put(id, new Connection(id, label, base.toASCIIString(), credentialRef, allowPrivate, false));
            }
            return java.util.Collections.unmodifiableMap(result);
        } catch (Exception exception) {
            // Configuration may contain a mistakenly pasted secret; never retain parser diagnostics.
            throw new IllegalArgumentException("Invalid API flow deployment connection configuration");
        }
    }

    static URI externalBase(String value) {
        URI uri = URI.create(value);
        String host = uri.getHost();
        if (value.length() > 2048 || !"https".equalsIgnoreCase(uri.getScheme()) || host == null
                || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPort() == 0 || uri.getPort() > 65535 || !safePath(uri.getRawPath())
                || host.contains("%") || host.endsWith(".") || "localhost".equalsIgnoreCase(host)
                || host.toLowerCase(Locale.ROOT).endsWith(".localhost")) throw new IllegalArgumentException();
        String path = uri.getRawPath();
        while (path.endsWith("/") && !path.isEmpty()) path = path.substring(0, path.length() - 1);
        return URI.create("https://" + host.toLowerCase(Locale.ROOT)
                + (uri.getPort() < 0 || uri.getPort() == 443 ? "" : ":" + uri.getPort()) + path);
    }

    static boolean safePath(String path) {
        if (path == null || path.contains("%") || path.contains("\\") || path.contains("//")
                || path.contains(";") || path.chars().anyMatch(c -> c <= 32 || c >= 127)) return false;
        for (String segment : path.split("/", -1)) if (".".equals(segment) || "..".equals(segment)) return false;
        return true;
    }

    static String unbracket(String host) {
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    /** RFC1918 may be approved; local, metadata, translation, multicast and reserved ranges may not. */
    static boolean allowedAddress(InetAddress address, boolean allowPrivate) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
            if (a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)) return allowPrivate;
            if (a == 0 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b <= 127)
                    || (a == 169 && b == 254) || (a == 192 && (b == 0 || (b == 88 && c == 99)))
                    || (a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                    || (a == 203 && b == 0 && c == 113)) return false;
            // Azure's platform virtual IP is not an external API endpoint.
            return !(a == 168 && b == 63 && c == 129 && (bytes[3] & 255) == 16);
        }
        if (address instanceof Inet6Address) {
            // Public global unicast only. This excludes IPv4 translation and unique/site-local ranges.
            int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255, d = bytes[3] & 255;
            if ((a & 0xe0) != 0x20 || (a == 0x20 && b == 2)) return false; // 6to4
            if (a == 0x20 && b == 1 && (c < 2 || (c == 0x0d && d == 0xb8))) return false;
            return !(a == 0x3f && b == 0xff && c < 0x10); // documentation 3fff::/20
        }
        return false;
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) throw new IllegalArgumentException();
        return value.asText();
    }

    private static boolean optionalBoolean(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null) return false;
        if (!value.isBoolean()) throw new IllegalArgumentException();
        return value.booleanValue();
    }
}
