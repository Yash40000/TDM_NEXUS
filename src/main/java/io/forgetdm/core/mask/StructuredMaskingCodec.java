package io.forgetdm.core.mask;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.core.temenos.TemenosCodec;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Applies semantic masking rules to leaves embedded in Temenos, XML, or JSON columns. */
public final class StructuredMaskingCodec {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Config> CACHE = new ConcurrentHashMap<>();
    private static final Pattern INDEX = Pattern.compile("\\[\\d+]");
    private static final char[] MARKS = { TemenosCodec.FM, TemenosCodec.VM, TemenosCodec.SVM, TemenosCodec.TM };
    private static final String[] LABELS = { "FM", "VM", "SVM", "TM" };

    public record RuleSpec(String selector, String function, String salt, String param1, String param2) {}
    public record Config(String format, List<RuleSpec> rules) {}

    private StructuredMaskingCodec() {}

    public static String encode(String format, List<RuleSpec> rules) {
        try {
            return JSON.writeValueAsString(new Config(format == null ? "TEMENOS" : format.toUpperCase(Locale.ROOT),
                    rules == null ? List.of() : List.copyOf(rules)));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Structured masking plan could not be encoded", e);
        }
    }

    public static Config decode(String json) {
        if (json == null || json.isBlank()) throw new IllegalArgumentException("Structured masking plan is empty");
        if (CACHE.size() > 1_024) CACHE.clear();
        return CACHE.computeIfAbsent(json, key -> {
            try {
                Config parsed = JSON.readValue(key, Config.class);
                if (parsed.rules() == null || parsed.rules().isEmpty())
                    throw new IllegalArgumentException("Structured masking plan has no leaf rules");
                return parsed;
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("Structured masking plan is invalid", e);
            }
        });
    }

    public static String mask(MaskingEngine engine, String configJson, String value, MaskContext context) {
        if (value == null || value.isEmpty()) return value;
        Config config = decode(configJson);
        String format = config.format() == null ? "" : config.format().toUpperCase(Locale.ROOT);
        if (format.endsWith("_PARTIAL") || format.startsWith("XML_UNRESOLVED"))
            throw new IllegalArgumentException("Structured coverage or XML dictionary/namespace/selector mappings are unresolved; a reviewed supported profile is required before masking");
        if ("XML_V2".equals(format)) {
            var rules = config.rules().stream().map(r -> new io.forgetdm.core.temenos.LogicalXmlMasker.Rule(
                    r.selector(), r.selector(), r.function(), r.salt(), r.param1(), r.param2(), 1, 5_000)).toList();
            return io.forgetdm.core.temenos.LogicalXmlMasker.mask(value, rules, Map.of(), engine).xml();
        }
        if ("XML".equals(format)) {
            if (!value.stripLeading().startsWith("<")) return maskUnstructuredScalar(engine, config, value, context);
            return maskXml(engine, config, value, context);
        }
        if ("JSON".equals(format) || "JSONB".equals(format)) {
            return maskJson(engine, config, value, context);
        }
        return maskTemenos(engine, config, value, context);
    }

    private static String maskJson(MaskingEngine engine, Config config, String value, MaskContext context) {
        JsonNode root;
        try {
            root = JSON.readTree(value);
        } catch (JsonProcessingException e) {
            String leading = value.stripLeading();
            if (!leading.startsWith("{") && !leading.startsWith("[") && !leading.startsWith("\"")) {
                return maskUnstructuredScalar(engine, config, value, context);
            }
            throw new IllegalArgumentException("Structured JSON masking failed: " + e.getOriginalMessage(), e);
        }
        if (root == null) return value;
        for (RuleSpec rule : config.rules()) {
            root = maskJsonNode(engine, rule, root, jsonSelectorTokens(rule.selector()), 0, context);
        }
        try {
            return JSON.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Structured JSON masking could not preserve the document", e);
        }
    }

    private static JsonNode maskJsonNode(MaskingEngine engine, RuleSpec rule, JsonNode node,
                                         List<String> tokens, int offset, MaskContext context) {
        if (node == null || node.isMissingNode()) return node;
        if (offset == tokens.size()) {
            if (node.isContainerNode() || node.isNull()) return node;
            return jsonScalar(apply(engine, rule, node.asText(), context), node);
        }
        String token = tokens.get(offset);
        if (node instanceof ObjectNode object) {
            if ("*".equals(token)) {
                List<String> fields = new ArrayList<>();
                object.fieldNames().forEachRemaining(fields::add);
                for (String field : fields) {
                    object.set(field, maskJsonNode(engine, rule, object.get(field), tokens, offset + 1, context));
                }
            } else if (object.has(token)) {
                object.set(token, maskJsonNode(engine, rule, object.get(token), tokens, offset + 1, context));
            }
            return object;
        }
        if (node instanceof ArrayNode array) {
            if ("*".equals(token)) {
                for (int i = 0; i < array.size(); i++) {
                    array.set(i, maskJsonNode(engine, rule, array.get(i), tokens, offset + 1, context));
                }
                return array;
            }
            int index = arrayIndex(token);
            if (index >= 0 && index < array.size()) {
                array.set(index, maskJsonNode(engine, rule, array.get(index), tokens, offset + 1, context));
            }
        }
        return node;
    }

    private static JsonNode jsonScalar(String masked, JsonNode original) {
        if (masked == null) return JsonNodeFactory.instance.nullNode();
        String value = masked.trim();
        try {
            if (original.isIntegralNumber()) {
                return JsonNodeFactory.instance.numberNode(new BigInteger(value));
            }
            if (original.isFloatingPointNumber()) {
                return JsonNodeFactory.instance.numberNode(new BigDecimal(value));
            }
            if (original.isBoolean() && ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value))) {
                return JsonNodeFactory.instance.booleanNode(Boolean.parseBoolean(value));
            }
        } catch (NumberFormatException ignored) {
            // A masking function can intentionally change a scalar's representation. Preserve the
            // original JSON type when compatible and use a JSON string when it is not.
        }
        return JsonNodeFactory.instance.textNode(masked);
    }

    /**
     * Convert JSONPath (`$.party.name`, `$['party'].phones[*]`), JSON Pointer
     * (`/party/phones/0`) or dotted (`party.phones[0]`) selectors to traversal tokens.
     */
    private static List<String> jsonSelectorTokens(String selector) {
        if (selector == null || selector.isBlank()) throw new IllegalArgumentException("JSON selector is empty");
        String value = selector.trim();
        if (value.startsWith("/")) return jsonPointerTokens(value);
        int offset = value.startsWith("$") ? 1 : 0;
        if (offset == value.length()) return List.of();
        List<String> tokens = new ArrayList<>();
        while (offset < value.length()) {
            char current = value.charAt(offset);
            if (current == '.') {
                offset++;
                if (offset >= value.length() || value.charAt(offset) == '.') invalidJsonSelector(selector);
                continue;
            }
            if (current == '[') {
                int close = closingBracket(value, offset, selector);
                String token = bracketToken(value.substring(offset + 1, close).trim(), selector);
                tokens.add(token);
                offset = close + 1;
                continue;
            }
            int end = offset;
            while (end < value.length() && value.charAt(end) != '.' && value.charAt(end) != '[') end++;
            String token = value.substring(offset, end).trim();
            if (token.isEmpty()) invalidJsonSelector(selector);
            tokens.add(token);
            offset = end;
        }
        return List.copyOf(tokens);
    }

    private static List<String> jsonPointerTokens(String selector) {
        String[] raw = selector.substring(1).split("/", -1);
        List<String> tokens = new ArrayList<>(raw.length);
        for (String token : raw) tokens.add(unescapePointer(token, selector));
        return List.copyOf(tokens);
    }

    private static String unescapePointer(String token, String selector) {
        StringBuilder out = new StringBuilder(token.length());
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (ch != '~') {
                out.append(ch);
                continue;
            }
            if (i + 1 >= token.length()) invalidJsonSelector(selector);
            char escaped = token.charAt(++i);
            if (escaped == '0') out.append('~');
            else if (escaped == '1') out.append('/');
            else invalidJsonSelector(selector);
        }
        return out.toString();
    }

    private static int closingBracket(String value, int open, String selector) {
        char quote = 0;
        boolean escaped = false;
        for (int i = open + 1; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (ch == '\\') { escaped = true; continue; }
            if (quote != 0) {
                if (ch == quote) quote = 0;
                continue;
            }
            if (ch == '\'' || ch == '"') { quote = ch; continue; }
            if (ch == ']') return i;
        }
        invalidJsonSelector(selector);
        return -1;
    }

    private static String bracketToken(String raw, String selector) {
        if (raw.isEmpty()) invalidJsonSelector(selector);
        if ((raw.startsWith("\"") && raw.endsWith("\""))
                || (raw.startsWith("'") && raw.endsWith("'"))) {
            if (raw.length() < 2) invalidJsonSelector(selector);
            if (raw.charAt(0) == '"') {
                try {
                    return JSON.readValue(raw, String.class);
                } catch (JsonProcessingException e) {
                    throw new IllegalArgumentException("Invalid JSON selector " + selector, e);
                }
            }
            return raw.substring(1, raw.length() - 1).replace("\\'", "'").replace("\\\\", "\\");
        }
        if (raw.indexOf('"') >= 0 || raw.indexOf('\'') >= 0) invalidJsonSelector(selector);
        return raw;
    }

    private static int arrayIndex(String token) {
        if (!token.matches("0|[1-9]\\d*")) return -1;
        try { return Integer.parseInt(token); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private static void invalidJsonSelector(String selector) {
        throw new IllegalArgumentException("Invalid JSON selector " + selector);
    }

    private static String maskTemenos(MaskingEngine engine, Config config, String value, MaskContext context) {
        return mapTemenosLevel(engine, config, value, context, 0, "$", null);
    }

    private static String mapTemenosLevel(MaskingEngine engine, Config config, String value, MaskContext context,
                                          int level, String path, String inheritedKey) {
        int next = -1;
        for (int i = level; i < MARKS.length; i++) {
            if (value.indexOf(MARKS[i]) >= 0) { next = i; break; }
        }
        if (next < 0) return maskTemenosLeaf(engine, config, path, value, context, inheritedKey);
        String payload = value;
        String prefix = "";
        String key = inheritedKey;
        int equals = value.indexOf('=');
        int delimiter = value.indexOf(MARKS[next]);
        if (next > 0 && equals > 0 && equals < delimiter && equals <= 80) {
            String candidate = value.substring(0, equals).trim();
            if (candidate.matches("[A-Za-z0-9_.-]+")) {
                key = candidate;
                prefix = value.substring(0, equals + 1);
                payload = value.substring(equals + 1);
            }
        }
        List<String> parts = split(payload, MARKS[next]);
        StringBuilder out = new StringBuilder(value.length()).append(prefix);
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) out.append(MARKS[next]);
            out.append(mapTemenosLevel(engine, config, parts.get(i), context, next + 1,
                    path + "/" + LABELS[next] + "[" + (i + 1) + "]", key));
        }
        return out.toString();
    }

    private static String maskTemenosLeaf(MaskingEngine engine, Config config, String path, String raw,
                                          MaskContext context, String inheritedKey) {
        if (raw == null || raw.isEmpty()) return raw;
        String prefix = "";
        String value = raw;
        String leafPath = path;
        int equals = raw.indexOf('=');
        if (equals > 0 && equals <= 80) {
            String key = raw.substring(0, equals).trim();
            if (key.matches("[A-Za-z0-9_.-]+")) {
                prefix = raw.substring(0, equals + 1);
                value = raw.substring(equals + 1);
                leafPath += "/" + key;
            }
        } else if (inheritedKey != null) {
            leafPath += "/" + inheritedKey;
        }
        RuleSpec rule = match(config.rules(), leafPath);
        if (rule == null) return raw;
        String masked = apply(engine, rule, value, context);
        return prefix + (masked == null ? "" : masked);
    }

    private static String maskXml(MaskingEngine engine, Config config, String value, MaskContext context) {
        String upper = value.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY"))
            throw new IllegalArgumentException("XML with DTD or entity declarations cannot be masked");
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(value)));
            Element root = document.getDocumentElement();
            NodeList elements = document.getElementsByTagName("*");
            for (int i = 0; i < elements.getLength(); i++) {
                if (localName(elements.item(i)).matches("c[0-9]+"))
                    throw new IllegalArgumentException("Positional XML requires dictionary-reviewed XML_V2 selectors; legacy wildcard matching is unsafe");
            }
            NodeList wrappers = document.getElementsByTagNameNS("*", "field");
            if (wrappers.getLength() > 0) {
                for (int i = 0; i < wrappers.getLength(); i++) {
                    if (((Element) wrappers.item(i)).hasAttribute("name"))
                        throw new IllegalArgumentException("Named XML fields require reviewed XML_V2 attribute selectors; legacy positional matching is unsafe");
                }
            }
            maskXmlElement(engine, config, root, "$/" + localName(root) + "[1]", context);

            TransformerFactory transformers = TransformerFactory.newInstance();
            transformers.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            transformers.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            transformers.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            Transformer transformer = transformers.newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION,
                    value.stripLeading().startsWith("<?xml") ? "no" : "yes");
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            StringWriter out = new StringWriter(value.length());
            transformer.transform(new DOMSource(document), new StreamResult(out));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalArgumentException("Structured XML masking failed: " + e.getMessage(), e);
        }
    }

    private static void maskXmlElement(MaskingEngine engine, Config config, Element element, String path,
                                       MaskContext context) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            if (attribute.getNodeName().startsWith("xmlns")) continue;
            RuleSpec rule = match(config.rules(), path + "/@" + localName(attribute));
            if (rule != null) {
                String masked = apply(engine, rule, attribute.getNodeValue(), context);
                attribute.setNodeValue(masked == null ? "" : masked);
            }
        }

        Map<String, Integer> occurrences = new LinkedHashMap<>();
        boolean hasElementChild = false;
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element childElement) {
                hasElementChild = true;
                String name = localName(childElement);
                int occurrence = occurrences.merge(name, 1, Integer::sum);
                maskXmlElement(engine, config, childElement, path + "/" + name + "[" + occurrence + "]", context);
            }
        }
        if (hasElementChild) return;
        RuleSpec rule = match(config.rules(), path);
        if (rule == null) return;
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                String original = child.getNodeValue();
                if (original == null || original.isBlank()) continue;
                String leading = original.substring(0, original.length() - original.stripLeading().length());
                String trailing = original.substring(original.stripTrailing().length());
                String masked = apply(engine, rule, original.trim(), context);
                child.setNodeValue(leading + (masked == null ? "" : masked) + trailing);
            }
        }
    }

    private static String maskUnstructuredScalar(MaskingEngine engine, Config config, String value, MaskContext context) {
        if (config.rules().size() != 1) return value;
        return apply(engine, config.rules().get(0), value, context);
    }

    private static String apply(MaskingEngine engine, RuleSpec rule, String value, MaskContext context) {
        MaskFunction function;
        try { function = MaskFunction.valueOf(rule.function().toUpperCase(Locale.ROOT)); }
        catch (Exception e) { throw new IllegalArgumentException("Unknown structured masking function " + rule.function()); }
        String salt = rule.salt() == null || rule.salt().isBlank()
                ? "structured." + function.name().toLowerCase(Locale.ROOT) : rule.salt();
        return engine.mask(function, salt, value, rule.param1(), rule.param2(), context);
    }

    private static RuleSpec match(List<RuleSpec> rules, String actualPath) {
        String normalized = normalize(actualPath);
        for (RuleSpec rule : rules) if (normalize(rule.selector()).equals(normalized)) return rule;
        String tail = tail(normalized);
        RuleSpec found = null;
        for (RuleSpec rule : rules) {
            if (!tail(rule.selector()).equalsIgnoreCase(tail)) continue;
            if (found != null) return null;
            found = rule;
        }
        return found;
    }

    public static String normalize(String selector) {
        if (selector == null) return "";
        // V2 absolute selectors are identity-bearing; never erase their exact occurrences.
        if (selector.trim().startsWith("/")) return selector.trim();
        return INDEX.matcher(selector.trim()).replaceAll("[*]");
    }

    private static String tail(String selector) {
        String normalized = normalize(selector);
        return normalized.substring(normalized.lastIndexOf('/') + 1).replace("[*]", "");
    }

    private static String localName(Node node) {
        return node.getLocalName() == null ? node.getNodeName().replaceFirst("^.*:", "") : node.getLocalName();
    }

    private static List<String> split(String value, char mark) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == mark) { out.add(value.substring(start, i)); start = i + 1; }
        }
        out.add(value.substring(start));
        return out;
    }
}
