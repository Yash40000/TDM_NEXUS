package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import java.time.*;
import java.util.*;

/** Explicit supported JSON Schema subset. Unsupported constraints fail closed, never get ignored. */
public final class ScenarioDataContracts {
    private static final ObjectMapper JSON = new ObjectMapper();
    private ScenarioDataContracts() {}
    public record Import(String name, String scenario, int count, JsonNode document, String operationPath, String method) {}
    public static ObjectNode compile(Import request) {
        if (request == null || request.document() == null || request.document().toString().length() > 100000) throw ApiException.bad("Import a JSON contract of at most 100 KB");
        JsonNode root = request.document(), source = root;
        if (root.has("openapi")) {
            if (request.operationPath() == null || request.method() == null) throw ApiException.bad("Choose the OpenAPI operation path and HTTP method");
            source = resolve(root.path("paths").path(request.operationPath()).path(request.method().toLowerCase(Locale.ROOT)).path("requestBody"), root, 0);
            source = source.path("content").path("application/json").path("schema");
            if (source.isMissingNode()) throw ApiException.bad("This operation does not declare an application/json request schema");
        }
        ObjectNode normalized = normalize(source, root, 0);
        if (!normalized.path("type").asText().equals("object")) throw ApiException.bad("The root payload must be a JSON object");
        ObjectNode plan = JSON.createObjectNode().put("name", request.name()).put("scenario", request.scenario()).put("count", request.count()).put("asOfDate", LocalDate.now(ZoneOffset.UTC).toString());
        ArrayNode fields = plan.putArray("fields"); flatten(normalized, "", fields);
        plan.putArray("checks"); plan.putArray("questions");
        plan.putArray("assumptions").add("Imported API contract. All declared properties are included; arrays use a fixed valid length. Review business conditions separately.")
                .add("Unknown business values use placeholders or bounded defaults. No application records are created.");
        plan.set("contract", normalized);
        return ScenarioDataEngine.validate(plan, true);
    }
    public static ObjectNode normalizeContract(JsonNode schema) {
        if (schema == null || schema.toString().length() > 100000) throw ApiException.bad("Contract exceeds 100 KB");
        ObjectNode normalized = normalize(schema, schema, 0);
        if (!"object".equals(normalized.path("type").asText())) throw ApiException.bad("The root payload must be a JSON object");
        return normalized;
    }
    private static JsonNode resolve(JsonNode schema, JsonNode root, int depth) {
        if (depth > 12) throw ApiException.bad("Recursive or overly deep contract references are unsupported");
        if (!schema.isObject()) throw ApiException.bad("Schema must be an object");
        if (!schema.has("$ref")) return schema;
        if (schema.size() != 1 || !schema.path("$ref").isTextual() || !schema.path("$ref").asText().startsWith("#/")) throw ApiException.bad("Only local, standalone JSON-pointer references are supported");
        JsonNode target = root.at(schema.path("$ref").asText().substring(1));
        if (target.isMissingNode()) throw ApiException.bad("Unresolved contract reference");
        return resolve(target, root, depth + 1);
    }
    private static ObjectNode normalize(JsonNode input, JsonNode root, int depth) {
        return normalize(input, root, depth, new int[]{250});
    }
    private static ObjectNode normalize(JsonNode input, JsonNode root, int depth, int[] budget) {
        if (--budget[0] < 0) throw ApiException.bad("Expanded contract exceeds 250 schema nodes");
        if (depth > 6) throw ApiException.bad("Contract nesting exceeds six levels");
        JsonNode schema = resolve(input, root, depth);
        String type = schema.path("type").asText();
        Set<String> keys = new HashSet<>(Set.of("$schema", "$defs", "definitions", "title", "description", "type"));
        switch (type) {
            case "object" -> keys.addAll(Set.of("properties", "required", "additionalProperties"));
            case "array" -> keys.addAll(Set.of("items", "minItems", "maxItems"));
            case "string" -> keys.addAll(Set.of("enum", "const", "format", "minLength", "maxLength"));
            case "integer", "number" -> keys.addAll(Set.of("enum", "const", "minimum", "maximum"));
            case "boolean" -> keys.addAll(Set.of("enum", "const"));
            default -> throw ApiException.bad("Unsupported contract type; use object, array, string, integer, number or boolean");
        }
        ScenarioDataEngine.only(schema, keys);
        ObjectNode out = ((ObjectNode)schema).deepCopy(); out.remove(List.of("$schema", "$defs", "definitions", "title", "description"));
        if (schema.has("enum") && (!schema.path("enum").isArray() || schema.path("enum").isEmpty() || schema.path("enum").size() > 30)) throw ApiException.bad("Enum must contain 1 to 30 values");
        if (schema.has("enum")) for (JsonNode item : schema.path("enum")) scalarType(type, item);
        if (schema.has("const")) scalarType(type, schema.path("const"));
        if (type.equals("object")) {
            if (!schema.path("properties").isObject() || schema.path("properties").isEmpty() || schema.path("properties").size() > 20) throw ApiException.bad("Objects require 1 to 20 declared properties");
            if (schema.has("additionalProperties") && !schema.path("additionalProperties").isBoolean()) throw ApiException.bad("Schema-valued additionalProperties is unsupported");
            if (schema.has("required")) {
                if (!schema.path("required").isArray()) throw ApiException.bad("required must be an array");
                for (var name : schema.path("required")) if (!name.isTextual() || !schema.path("properties").has(name.asText())) throw ApiException.bad("Required property is not declared");
            }
            ObjectNode props = out.putObject("properties");
            schema.path("properties").fields().forEachRemaining(e -> { if (!e.getKey().matches("[A-Za-z][A-Za-z0-9_]*")) throw ApiException.bad("Unsupported property name: " + e.getKey()); props.set(e.getKey(), normalize(e.getValue(), root, depth + 1, budget)); });
        } else if (type.equals("array")) {
            int min = bound(schema, "minItems", 1, 0, 10), max = bound(schema, "maxItems", Math.max(1, min), 0, 10);
            if (min > max || max == 0) throw ApiException.bad("Arrays require a nonempty bounded shape (up to 10 items)");
            out.set("items", normalize(schema.path("items"), root, depth + 1, budget));
        } else if (type.equals("string")) {
            int min = bound(schema, "minLength", 0, 0, 512), max = bound(schema, "maxLength", 512, 0, 512);
            if (min > max) throw ApiException.bad("Invalid string length range");
            if (schema.has("format") && !Set.of("uuid", "email", "date").contains(schema.path("format").asText())) throw ApiException.bad("Supported formats: uuid, email, date");
        } else if (type.equals("number") || type.equals("integer")) {
            for (String k : List.of("minimum", "maximum")) if (schema.has(k) && (!schema.path(k).isNumber() || !Double.isFinite(schema.path(k).asDouble()))) throw ApiException.bad("Invalid numeric bound");
        }
        return out;
    }
    private static int bound(JsonNode n, String key, int fallback, int min, int max) {
        if (!n.has(key)) return fallback;
        ScenarioDataEngine.boundedInt(n.path(key), min, max, "Invalid " + key + " bound"); return n.path(key).asInt();
    }
    private static void flatten(JsonNode schema, String path, ArrayNode fields) {
        String type = schema.path("type").asText();
        if (type.equals("object")) { schema.path("properties").fields().forEachRemaining(e -> flatten(e.getValue(), path.isEmpty() ? e.getKey() : path + "." + e.getKey(), fields)); return; }
        if (type.equals("array")) { int count = Math.max(1, schema.path("minItems").asInt(1)); for (int i = 0; i < count; i++) flatten(schema.path("items"), path + "[" + i + "]", fields); return; }
        if (fields.size() >= 20) throw ApiException.bad("Expanded contract exceeds 20 scalar fields; narrow the request schema");
        String rule = "LITERAL", a = "", b = "";
        if (schema.has("const")) a = schema.path("const").asText();
        else if (schema.has("enum")) {
            List<String> values = new ArrayList<>(); for (var v : schema.path("enum")) { if (v.asText().contains("|")) throw ApiException.bad("Enum values containing | are unsupported"); values.add(v.asText()); }
            rule = "CHOICE"; a = String.join("|", values);
        } else switch (type) {
            case "integer", "number" -> { rule = type.equals("integer") ? "INTEGER" : "DECIMAL"; a = schema.path("minimum").asText("0"); b = schema.path("maximum").asText(a); }
            case "boolean" -> { rule = "CHOICE"; a = "true|false"; }
            default -> {
                switch (schema.path("format").asText()) {
                    case "uuid" -> rule = "UUID";
                    case "email" -> rule = "EMAIL";
                    case "date" -> { rule = "DATE_BETWEEN"; int year = LocalDate.now(ZoneOffset.UTC).getYear(); a = year + "-01-01"; b = year + "-12-31"; }
                    default -> { rule = "ALPHANUMERIC"; a = String.valueOf(Math.max(schema.path("minLength").asInt(0), Math.min(12, schema.path("maxLength").asInt(12)))); if (a.equals("0")) { rule = "LITERAL"; a = ""; } }
                }
            }
        }
        fields.addObject().put("path", path).put("type", type).put("generator", rule).put("param1", a).put("param2", b).put("reference", "").put("unique", rule.equals("UUID"));
    }
    public static void validateOutput(JsonNode schema, JsonNode value, String path) {
        String type = schema.path("type").asText();
        if (type.equals("object")) {
            if (!value.isObject()) invalid(path);
            schema.path("properties").fields().forEachRemaining(e -> { if (!value.has(e.getKey())) invalid(path + "." + e.getKey()); validateOutput(e.getValue(), value.path(e.getKey()), path + "." + e.getKey()); });
            if (!schema.path("additionalProperties").asBoolean(true)) value.fieldNames().forEachRemaining(k -> { if (!schema.path("properties").has(k)) invalid(path + "." + k); });
        } else if (type.equals("array")) {
            if (!value.isArray() || value.size() < schema.path("minItems").asInt(0) || value.size() > schema.path("maxItems").asInt(10)) invalid(path);
            for (int i = 0; i < value.size(); i++) validateOutput(schema.path("items"), value.get(i), path + "[" + i + "]");
        } else {
            scalarType(type, value);
            if (schema.has("const") && !equivalent(schema.path("const"), value)) invalid(path);
            if (schema.has("enum")) { boolean found = false; for (var v : schema.path("enum")) if (equivalent(v, value)) found = true; if (!found) invalid(path); }
            if (value.isNumber()) {
                if (schema.has("minimum") && value.decimalValue().compareTo(schema.path("minimum").decimalValue()) < 0) invalid(path);
                if (schema.has("maximum") && value.decimalValue().compareTo(schema.path("maximum").decimalValue()) > 0) invalid(path);
            }
            if (value.isTextual()) {
                String s = value.asText(); if (s.length() < schema.path("minLength").asInt(0) || s.length() > schema.path("maxLength").asInt(512)) invalid(path);
                try { switch (schema.path("format").asText()) { case "uuid" -> UUID.fromString(s); case "date" -> LocalDate.parse(s); case "email" -> { if (!s.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) invalid(path); } } } catch (RuntimeException e) { invalid(path); }
            }
        }
    }
    private static boolean equivalent(JsonNode a, JsonNode b) { return a.isNumber() && b.isNumber() ? a.decimalValue().compareTo(b.decimalValue()) == 0 : a.equals(b); }
    private static void scalarType(String type, JsonNode value) {
        boolean valid = switch (type) { case "string" -> value.isTextual(); case "boolean" -> value.isBoolean(); case "integer" -> value.isIntegralNumber(); case "number" -> value.isNumber(); default -> false; };
        if (!valid) throw ApiException.bad("Contract value does not match type " + type);
    }
    private static void invalid(String path) { throw ApiException.bad("Generated data violates the imported contract at " + path + "; no partial data returned"); }
}
