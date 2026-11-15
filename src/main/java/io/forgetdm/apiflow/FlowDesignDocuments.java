package io.forgetdm.apiflow;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.microsoft.ooxml.OOXMLParser;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.sax.BodyContentHandler;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Reads the documents a user gives the AI flow designer: requirement text, PDF, Word, and API
 * descriptions. Nothing is stored. OpenAPI 3, Swagger 2 and Postman collections are parsed into an
 * endpoint inventory without any model, so the designer (and its no-AI mode) works from the real
 * method, path, parameter and field names instead of a model's reading of them.
 */
public final class FlowDesignDocuments {
    private FlowDesignDocuments() {}

    public static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    public static final int MAX_TEXT = 60_000;
    static final int MAX_ENDPOINTS = 80;
    private static final Set<String> EXTENSIONS = Set.of("pdf", "docx", "txt", "md", "csv", "json", "xml", "yaml", "yml");
    private static final List<String> METHODS = List.of("get", "post", "put", "patch", "delete");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    static {
        JSON.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64).maxStringLength(MAX_FILE_BYTES).maxNumberLength(64).build());
    }

    public record Param(String name, String in, boolean required, String type) {}
    public record Endpoint(String method, String path, String operationId, String summary,
                           List<Param> parameters, List<String> requestFields, List<String> responseFields) {
        public boolean write() { return !"GET".equals(method); }
    }
    /** format: OPENAPI_3, SWAGGER_2, POSTMAN or TEXT. */
    public record Inventory(String format, String title, String serverUrl, List<Endpoint> endpoints, boolean truncated) {
        static Inventory text() { return new Inventory("TEXT", null, null, List.of(), false); }
        public boolean api() { return !endpoints.isEmpty(); }
    }
    public record Document(String source, String format, String text, boolean truncated, Inventory inventory) {}

    public static Document extract(String fileName, byte[] bytes) {
        String name = safeName(fileName);
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_FILE_BYTES)
            throw ApiException.bad("Upload a document of at most 4 MB");
        String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!EXTENSIONS.contains(extension))
            throw ApiException.bad("Choose PDF, Word (.docx), text, Markdown, CSV, JSON, XML or YAML");
        String text;
        try {
            text = switch (extension) {
                case "pdf" -> parse(new PDFParser(), bytes);
                case "docx" -> parse(new OOXMLParser(), bytes);
                default -> StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            };
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.bad("Could not read " + name + ". Use an unencrypted text PDF, a .docx file or UTF-8 text; scanned PDFs need OCR first.");
        }
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        if (text.indexOf('\0') >= 0) throw ApiException.bad(name + " contains binary data");
        if (text.isBlank()) throw ApiException.bad(name + " has no readable text");
        return fromText(name, text);
    }

    /** Re-reads text the browser sends back; the inventory is always rebuilt on the server. */
    public static Document fromText(String source, String text) {
        String name = safeName(source);
        if (text == null || text.isBlank()) throw ApiException.bad("Document " + name + " is empty");
        Inventory inventory = inventory(text);
        boolean truncated = text.length() > MAX_TEXT;
        String kept = truncated ? text.substring(0, MAX_TEXT) : text;
        return new Document(name, inventory.format(), kept, truncated, inventory);
    }

    /**
     * Endpoints the browser sends back with a document (large specs are kept as an endpoint list,
     * not raw text). They are descriptive only, but still bounded and checked like parsed ones.
     */
    public static List<Endpoint> clean(List<Endpoint> endpoints) {
        List<Endpoint> out = new ArrayList<>();
        if (endpoints == null) return out;
        for (Endpoint e : endpoints) {
            if (out.size() >= MAX_ENDPOINTS) break;
            if (e == null || e.method() == null || e.path() == null) continue;
            String method = e.method().toUpperCase(Locale.ROOT);
            String path = trim(e.path(), 300);
            if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method) || !path.startsWith("/")) continue;
            List<Param> params = new ArrayList<>();
            if (e.parameters() != null) for (Param p : e.parameters()) {
                if (p == null || p.name() == null || !Set.of("path", "query").contains(p.in())) continue;
                params.add(new Param(trim(p.name(), 64), p.in(), p.required(), trim(Objects.toString(p.type(), "string"), 20)));
            }
            out.add(new Endpoint(method, path, identifierOrNull(e.operationId()), trim(e.summary(), 200),
                    dedupeParams(params), limit(e.requestFields() == null ? List.of() : e.requestFields()),
                    limit(e.responseFields() == null ? List.of() : e.responseFields())));
        }
        return out;
    }

    private static String parse(Parser parser, byte[] bytes) throws Exception {
        BodyContentHandler handler = new BodyContentHandler(MAX_TEXT * 2);
        ParseContext context = new ParseContext();
        // Embedded files (attachments inside the PDF or Word file) are never opened.
        context.set(org.apache.tika.extractor.EmbeddedDocumentExtractor.class, new org.apache.tika.extractor.EmbeddedDocumentExtractor() {
            public boolean shouldParseEmbedded(Metadata metadata) { return false; }
            public void parseEmbedded(java.io.InputStream input, org.xml.sax.ContentHandler h, Metadata m, boolean html) { }
        });
        try (var stream = new ByteArrayInputStream(bytes)) {
            parser.parse(stream, handler, new Metadata(), context);
        } catch (org.xml.sax.SAXException limit) {
            // Write limit reached: keep what was read; the caller marks the text as truncated.
            if (handler.toString().isBlank()) throw limit;
        }
        return handler.toString();
    }

    static String safeName(String fileName) {
        String name = Objects.toString(fileName, "document").replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) name = "document";
        return name.length() > 120 ? name.substring(0, 120) : name;
    }

    // ---- API description parsing ---------------------------------------------------------------

    static Inventory inventory(String text) {
        JsonNode root = structured(text);
        if (root == null || !root.isObject()) return Inventory.text();
        try {
            if (root.hasNonNull("openapi") && root.path("paths").isObject()) return openApi(root, true);
            if (root.hasNonNull("swagger") && root.path("paths").isObject()) return openApi(root, false);
            if (root.path("item").isArray() && (root.path("info").has("_postman_id")
                    || root.path("info").path("schema").asText().contains("getpostman"))) return postman(root);
        } catch (RuntimeException malformed) {
            return Inventory.text();
        }
        return Inventory.text();
    }

    private static JsonNode structured(String text) {
        String trimmed = text.stripLeading();
        if (trimmed.startsWith("{")) {
            try { return JSON.readTree(trimmed); } catch (Exception e) { return null; }
        }
        if (!trimmed.matches("(?s)^(?:#[^\\n]*\\n|\\s)*(?:openapi|swagger)\\s*:.*")) return null;
        try {
            LoaderOptions options = new LoaderOptions();
            options.setMaxAliasesForCollections(20);
            options.setAllowDuplicateKeys(false);
            options.setCodePointLimit(MAX_FILE_BYTES);
            Object value = new Yaml(new SafeConstructor(options)).load(trimmed);
            return value instanceof Map ? JSON.valueToTree(value) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Inventory openApi(JsonNode root, boolean v3) {
        String title = trim(root.path("info").path("title").asText(null), 120);
        String server = null;
        if (v3 && root.path("servers").isArray() && root.path("servers").size() > 0)
            server = root.path("servers").get(0).path("url").asText(null);
        else if (!v3 && root.hasNonNull("host")) {
            String scheme = root.path("schemes").isArray() && root.path("schemes").size() > 0 ? root.path("schemes").get(0).asText("https") : "https";
            server = scheme + "://" + root.path("host").asText() + root.path("basePath").asText("");
        }
        List<Endpoint> endpoints = new ArrayList<>();
        boolean truncated = false;
        Iterator<Map.Entry<String, JsonNode>> paths = root.path("paths").fields();
        while (paths.hasNext()) {
            var entry = paths.next();
            String path = entry.getKey();
            JsonNode item = entry.getValue();
            if (!path.startsWith("/") || !item.isObject()) continue;
            for (String method : METHODS) {
                JsonNode op = item.path(method);
                if (!op.isObject()) continue;
                if (endpoints.size() >= MAX_ENDPOINTS) { truncated = true; break; }
                List<Param> params = new ArrayList<>();
                addParams(root, item.path("parameters"), params, v3);
                addParams(root, op.path("parameters"), params, v3);
                List<String> request = new ArrayList<>();
                if (v3) request.addAll(fields(root, op.path("requestBody").path("content").path("application/json").path("schema"), 0));
                else for (JsonNode p : op.path("parameters")) if ("body".equals(resolve(root, p).path("in").asText()))
                    request.addAll(fields(root, resolve(root, p).path("schema"), 0));
                List<String> response = new ArrayList<>();
                JsonNode responses = op.path("responses");
                for (String code : List.of("200", "201", "202", "default")) {
                    JsonNode r = resolve(root, responses.path(code));
                    JsonNode schema = v3 ? r.path("content").path("application/json").path("schema") : r.path("schema");
                    if (!schema.isMissingNode()) { response.addAll(fields(root, schema, 0)); break; }
                }
                endpoints.add(new Endpoint(method.toUpperCase(Locale.ROOT), trim(path, 300),
                        identifierOrNull(op.path("operationId").asText(null)),
                        trim(firstNonBlank(op.path("summary").asText(null), op.path("description").asText(null)), 200),
                        dedupeParams(params), limit(request), limit(response)));
            }
            if (truncated) break;
        }
        return new Inventory(v3 ? "OPENAPI_3" : "SWAGGER_2", title, trim(server, 300), List.copyOf(endpoints), truncated);
    }

    private static void addParams(JsonNode root, JsonNode list, List<Param> out, boolean v3) {
        if (!list.isArray()) return;
        for (JsonNode raw : list) {
            JsonNode p = resolve(root, raw);
            String in = p.path("in").asText();
            if (!Set.of("path", "query").contains(in) || !p.hasNonNull("name")) continue;
            String type = v3 ? resolve(root, p.path("schema")).path("type").asText("string") : p.path("type").asText("string");
            out.add(new Param(trim(p.path("name").asText(), 64), in, p.path("required").asBoolean(in.equals("path")), trim(type, 20)));
        }
    }

    private static List<Param> dedupeParams(List<Param> params) {
        Map<String, Param> unique = new LinkedHashMap<>();
        for (Param p : params) unique.put(p.in() + ":" + p.name(), p);
        return List.copyOf(unique.values()).subList(0, Math.min(unique.size(), 20));
    }

    /** Top-level field names of a schema; arrays use their item schema, $ref is followed two levels. */
    private static List<String> fields(JsonNode root, JsonNode schema, int depth) {
        if (depth > 3) return List.of();
        JsonNode s = resolve(root, schema);
        if (s.path("type").asText().equals("array") || s.has("items")) return fields(root, s.path("items"), depth + 1);
        List<String> out = new ArrayList<>();
        s.path("properties").fieldNames().forEachRemaining(out::add);
        for (String combinator : List.of("allOf", "oneOf", "anyOf"))
            for (JsonNode part : s.path(combinator)) out.addAll(fields(root, part, depth + 1));
        return out;
    }

    private static JsonNode resolve(JsonNode root, JsonNode node) {
        JsonNode current = node;
        for (int hop = 0; hop < 4 && current.has("$ref"); hop++) {
            String ref = current.path("$ref").asText();
            if (!ref.startsWith("#/")) return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
            JsonNode target = root;
            for (String part : ref.substring(2).split("/")) target = target.path(part.replace("~1", "/").replace("~0", "~"));
            current = target;
        }
        return current;
    }

    private static Inventory postman(JsonNode root) {
        List<Endpoint> endpoints = new ArrayList<>();
        boolean truncated = walkPostman(root.path("item"), endpoints, 0);
        return new Inventory("POSTMAN", trim(root.path("info").path("name").asText(null), 120), null, List.copyOf(endpoints), truncated);
    }

    private static boolean walkPostman(JsonNode items, List<Endpoint> out, int depth) {
        if (depth > 6 || !items.isArray()) return false;
        for (JsonNode item : items) {
            if (item.path("item").isArray()) { if (walkPostman(item.path("item"), out, depth + 1)) return true; continue; }
            JsonNode request = item.path("request");
            if (!request.isObject() && !request.isTextual()) continue;
            if (out.size() >= MAX_ENDPOINTS) return true;
            String method = request.path("method").asText("GET").toUpperCase(Locale.ROOT);
            if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method)) continue;
            JsonNode url = request.isTextual() ? request : request.path("url");
            String path;
            List<Param> params = new ArrayList<>();
            if (url.isTextual()) path = postmanPath(url.asText());
            else {
                if (url.path("path").isArray()) {
                    List<String> parts = new ArrayList<>();
                    url.path("path").forEach(p -> parts.add(p.asText().startsWith(":") ? "{" + p.asText().substring(1) + "}" : p.asText()));
                    path = "/" + String.join("/", parts);
                } else path = postmanPath(url.path("raw").asText(""));
                for (JsonNode q : url.path("query"))
                    if (q.hasNonNull("key")) params.add(new Param(trim(q.path("key").asText(), 64), "query", false, "string"));
            }
            for (String segment : path.split("/"))
                if (segment.startsWith("{") && segment.endsWith("}")) params.add(new Param(segment.substring(1, segment.length() - 1), "path", true, "string"));
            List<String> body = new ArrayList<>();
            if ("raw".equals(request.path("body").path("mode").asText())) {
                try {
                    JsonNode raw = JSON.readTree(request.path("body").path("raw").asText(""));
                    if (raw != null && raw.isObject()) raw.fieldNames().forEachRemaining(body::add);
                } catch (Exception ignored) { /* non-JSON body: no field names */ }
            }
            out.add(new Endpoint(method, trim(path, 300), null, trim(item.path("name").asText(null), 200),
                    dedupeParams(params), limit(body), List.of()));
        }
        return false;
    }

    private static String postmanPath(String raw) {
        String value = raw.replaceAll("\\{\\{[^}]*}}", "").replaceFirst("^[a-zA-Z]+://[^/]*", "");
        int query = value.indexOf('?');
        if (query >= 0) value = value.substring(0, query);
        value = value.replaceAll("/:([A-Za-z0-9_]+)", "/{$1}");
        return value.startsWith("/") ? value : "/" + value;
    }

    private static List<String> limit(List<String> fields) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String f : fields) if (f != null && f.matches("[A-Za-z0-9_.-]{1,64}")) unique.add(f);
        return List.copyOf(unique).subList(0, Math.min(unique.size(), 25));
    }

    private static String identifierOrNull(String value) {
        return value != null && value.matches("[A-Za-z][A-Za-z0-9_]{0,63}") ? value : null;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    static String trim(String value, int max) {
        if (value == null) return null;
        String v = value.replaceAll("\\s+", " ").trim();
        return v.length() > max ? v.substring(0, max) : v;
    }
}
