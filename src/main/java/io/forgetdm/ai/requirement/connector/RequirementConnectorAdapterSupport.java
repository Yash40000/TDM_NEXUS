package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.requirement.RequirementAnalysisEngine;
import io.forgetdm.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

abstract class RequirementConnectorAdapterSupport implements RequirementConnectorAdapter {
    protected final RequirementConnectorTransport transport;
    protected final ObjectMapper json;

    RequirementConnectorAdapterSupport(RequirementConnectorTransport transport, ObjectMapper mapper) {
        this.transport = transport;
        this.json = mapper.copy().findAndRegisterModules();
        this.json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(100).maxStringLength(100_000).maxNumberLength(1000).build());
    }

    protected JsonNode get(RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint, URI uri,
                           Map<String, String> headers) {
        return parse(transport.get(endpoint, uri, headers).body());
    }

    protected JsonNode post(RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint, URI uri,
                            Map<String, String> headers, JsonNode body) {
        return parse(transport.postJson(endpoint, uri, headers, body.toString()).body());
    }

    protected JsonNode parse(String body) {
        try {
            JsonNode node = json.readTree(body);
            if (node == null || !node.isObject()) throw new IllegalArgumentException();
            return node;
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Connector provider returned an invalid normalized JSON response");
        }
    }

    protected URI uri(URI base, List<String> segments, Map<String, ?> query) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUri(base);
        for (String segment : segments) builder.pathSegment(segment);
        query.forEach((key, value) -> {
            if (value != null) builder.queryParam(key, value);
        });
        return builder.build().encode().toUri();
    }

    protected static String mapped(Configuration config, String logical, String fallback) {
        String value = config.fieldMap() == null ? null : config.fieldMap().get(logical);
        return text(value) == null ? fallback : value.trim();
    }

    protected static String scalar(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isValueNode()) return clip(node.asText(), 50_000);
        for (String key : List.of("display_value", "name", "value", "key")) {
            String value = scalar(node.get(key)); if (value != null) return value;
        }
        return null;
    }

    protected static List<String> strings(JsonNode node, int maxItems, int maxLength) {
        if (node == null || node.isNull()) return List.of();
        LinkedHashSet<String> values = new LinkedHashSet<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                String value = scalar(item);
                if (value != null) values.add(clip(value, maxLength));
                if (values.size() >= maxItems) break;
            }
        } else {
            String value = scalar(node);
            if (value != null) {
                for (String line : value.split("\\R")) {
                    if (!line.isBlank()) values.add(clip(line.trim(), maxLength));
                    if (values.size() >= maxItems) break;
                }
            }
        }
        return List.copyOf(values);
    }

    protected static String flatten(JsonNode node, int maxChars) {
        StringBuilder output = new StringBuilder();
        flatten(node, output, 0, new int[]{0}, maxChars);
        return clip(output.toString().replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim(), maxChars);
    }

    private static void flatten(JsonNode node, StringBuilder output, int depth, int[] visited, int maxChars) {
        if (node == null || node.isNull() || depth > 30 || visited[0]++ > 10_000 || output.length() >= maxChars) return;
        if (node.isTextual()) { output.append(node.asText()); return; }
        if (node.isArray()) {
            for (JsonNode child : node) { flatten(child, output, depth + 1, visited, maxChars); output.append('\n'); }
            return;
        }
        if (node.isObject()) {
            JsonNode text = node.get("text");
            if (text != null && text.isTextual()) output.append(text.asText());
            JsonNode content = node.get("content");
            if (content != null) flatten(content, output, depth + 1, visited, maxChars);
        }
    }

    protected static Instant instant(String value) {
        if (text(value) == null) return null;
        try { return Instant.parse(value); }
        catch (Exception ignored) {
            try { return OffsetDateTime.parse(value).toInstant(); }
            catch (Exception ignoredAgain) { return null; }
        }
    }

    protected static String revision(String supplied, String remoteHash) {
        String value = text(supplied);
        return value == null ? "payload-sha256:" + remoteHash : clip(value, 240);
    }

    protected static String remoteHash(JsonNode item) {
        return RequirementAnalysisEngine.sha256(item == null ? "null" : item.toString());
    }

    protected static String required(String value, String label, int max) {
        String result = text(value);
        if (result == null) throw new ApiException(HttpStatus.BAD_GATEWAY, label + " is missing from provider response");
        return clip(result, max);
    }

    protected static String text(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    protected static String clip(String value, int max) {
        if (value == null) return null;
        String clean = value.replace('\u0000', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
    protected static int maxItems(RequirementConnectorContracts.Selector selector, Bounds bounds) {
        int requested = selector == null || selector.maxItems() == null ? Math.min(20, bounds.maxItems())
                : selector.maxItems();
        if (requested < 1 || requested > bounds.maxItems())
            throw ApiException.bad("selector.maxItems must be between 1 and " + bounds.maxItems());
        return requested;
    }

    /**
     * Rejects a relative provider predicate that could terminate the server-owned project wrapper.
     * Quotes and parentheses are checked locally because neither Jira nor Azure is an authorization
     * boundary, and their parsers must not be allowed to reinterpret an unbalanced caller fragment.
     */
    protected static String relativeFilter(String raw, String error, List<Pattern> forbidden) {
        String value = text(raw);
        if (value == null) return null;
        if (value.length() > 2000 || value.matches("(?s).*[;\\r\\n\\u0000].*")
                || value.contains("--") || value.contains("/*") || value.contains("*/"))
            throw ApiException.bad(error);
        StringBuilder outsideQuotes = new StringBuilder(value.length());
        char quote = 0; int depth = 0;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (quote != 0) {
                outsideQuotes.append(' ');
                if (current == '\\' && index + 1 < value.length()) {
                    outsideQuotes.append(' '); index++; continue;
                }
                if (current == quote) {
                    if (index + 1 < value.length() && value.charAt(index + 1) == quote) {
                        outsideQuotes.append(' '); index++; continue;
                    }
                    quote = 0;
                }
                continue;
            }
            if (current == '\'' || current == '"') {
                quote = current; outsideQuotes.append(' '); continue;
            }
            if (current == '(') depth++;
            else if (current == ')' && --depth < 0) throw ApiException.bad(error);
            outsideQuotes.append(current);
        }
        if (quote != 0 || depth != 0) throw ApiException.bad(error);
        String unquoted = outsideQuotes.toString();
        if (forbidden != null && forbidden.stream().anyMatch(pattern -> pattern.matcher(unquoted).find()))
            throw ApiException.bad(error);
        return value;
    }
    protected static String provider(Configuration config) { return config.provider().toUpperCase(Locale.ROOT); }
    protected static List<String> safe(List<String> values) { return values == null ? List.of() : values; }
}
