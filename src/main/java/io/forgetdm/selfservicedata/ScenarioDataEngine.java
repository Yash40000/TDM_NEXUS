package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;

/** Pure, bounded JSON generation. No SQL, network, code evaluation or application writes. */
public final class ScenarioDataEngine {
    public static final List<String> RULES = ScenarioGeneratorCatalog.names();
    private static final Set<String> TYPES = Set.of("string", "integer", "number", "boolean", "null");
    private static final Set<String> OPERATORS = Set.of("EQ", "NE", "GT", "GE", "LT", "LE");
    private static final ObjectMapper JSON = new ObjectMapper();
    private ScenarioDataEngine() {}

    public static ObjectNode validate(JsonNode raw, boolean executable) {
        if (raw == null || !raw.isObject() || raw.toString().length() > 24000) fail("Data plan must be an object of at most 24 KB");
        ObjectNode plan = ((ObjectNode) raw).deepCopy();
        only(plan, Set.of("name", "scenario", "count", "asOfDate", "fields", "checks", "questions", "assumptions", "discovery", "setup", "contract"));
        if (plan.has("contract")) plan.set("contract", ScenarioDataContracts.normalizeContract(plan.path("contract")));
        if (plan.toString().length() > 24000) fail("Expanded data plan exceeds 24 KB");
        if (plan.has("discovery") && (!plan.path("discovery").isObject() || plan.path("discovery").toString().length() > 7500)) fail("Invalid discovery snapshot");
        if (plan.has("setup")) {
            JsonNode setup = plan.path("setup"); only(setup, Set.of("flowId", "version", "inputName"));
            try { UUID.fromString(text(setup, "flowId", 36)); } catch (IllegalArgumentException e) { fail("Invalid setup flow ID"); }
            boundedInt(setup.path("version"), 1, Integer.MAX_VALUE, "Select a published flow version");
            if (!text(setup, "inputName", 64).matches("[A-Za-z][A-Za-z0-9_]*")) fail("Invalid setup input name");
        }
        text(plan, "name", 160); text(plan, "scenario", 8000);
        boundedInt(plan.path("count"), 1, 1000, "Count must be 1 to 1,000 records per test case");
        date(text(plan, "asOfDate", 10));
        for (String key : List.of("questions", "assumptions")) {
            JsonNode list = plan.path(key);
            if (!list.isArray() || list.size() > 20) fail(key + " must be an array of at most 20 items");
            for (JsonNode item : list) if (!item.isTextual() || item.asText().isBlank() || item.asText().length() > 1000) fail("Invalid " + key);
        }
        if (executable && !plan.path("questions").isEmpty()) fail("Resolve the open questions and create a new plan before saving or generating");
        JsonNode fields = plan.path("fields");
        if (!fields.isArray() || fields.size() > 20 || (fields.isEmpty() && (executable || plan.path("questions").isEmpty()))) fail("Declare 1 to 20 fields, or explain missing information in questions");
        Map<String, JsonNode> names = new LinkedHashMap<>();
        for (JsonNode field : fields) {
            only(field, Set.of("path", "type", "generator", "param1", "param2", "reference", "unique"));
            String path = text(field, "path", 160);
            if (!path.matches("[A-Za-z][A-Za-z0-9_]*(?:\\[(?:0|[1-9][0-9]?)])?(?:\\.[A-Za-z][A-Za-z0-9_]*(?:\\[(?:0|[1-9][0-9]?)])?){0,5}")
                    || Arrays.stream(path.split("\\.")).anyMatch(p -> Set.of("__proto__", "prototype", "constructor").contains(p))) fail("Invalid JSON field path: " + path);
            if (names.put(path, field) != null) fail("Duplicate field: " + path);
            String type = text(field, "type", 20), rule = text(field, "generator", 40);
            if (!TYPES.contains(type) || !RULES.contains(rule)) fail("Unsupported type or generator at " + path);
            for (String key : List.of("param1", "param2", "reference")) {
                if (!field.path(key).isTextual() || field.path(key).asText().length() > 512) fail("Invalid " + key + " at " + path);
            }
            if (!field.path("unique").isBoolean()) fail("Specify uniqueness at " + path);
            ScenarioGeneratorCatalog.validate(field);
            String a = field.path("param1").asText(), b = field.path("param2").asText();
            boolean ref = rule.equals("REFERENCE") || rule.equals("NUMBER_OFFSET");
            if (ref == field.path("reference").asText().isBlank()) fail("Only reference rules must name a source field: " + path);
            switch (rule) {
                case "INTEGER", "DECIMAL" -> {
                    BigDecimal min = number(a), max = number(b);
                    if (min.compareTo(max) > 0) fail("Minimum exceeds maximum at " + path);
                    if (rule.equals("INTEGER")) { integer(min); integer(max); }
                    else if (min.scale() > 2 || max.scale() > 2) fail("DECIMAL supports up to two decimal places");
                    if (!(type.equals("integer") && rule.equals("INTEGER") || type.equals("number"))) fail("Numeric generator requires a numeric type");
                }
                case "NUMBER_OFFSET" -> { number(a); if (!type.equals("number") && !type.equals("integer")) fail("Offset requires numeric type"); }
                case "DATE_BETWEEN" -> { if (date(a).isAfter(date(b))) fail("Date start exceeds date end"); requireString(type); }
                case "DATE_OFFSET" -> { int min = integer(number(a)), max = integer(number(b)); if (min > max || min < -36500 || max > 36500) fail("Date offset range must be within +/- 36,500 days"); requireString(type); }
                case "LITERAL" -> scalar(a, type);
                case "CHOICE" -> { if (a.isBlank()) fail("Enter choices separated by | "); for (String value : a.split("\\|", -1)) scalar(value, type); }
                case "REFERENCE" -> { }
                default -> { }
            }
        }
        Map<String, Boolean> containerKinds = new HashMap<>();
        for (String path : names.keySet()) {
            for (String other : names.keySet()) if (other.startsWith(path + ".") || other.startsWith(path + "[")) fail("Overlapping JSON paths: " + path + " and " + other);
            String[] tokens = path.replace("[", ".").replace("]", "").split("\\."); String prefix = "";
            for (int i = 0; i < tokens.length - 1; i++) {
                prefix += "/" + tokens[i]; boolean array = tokens[i + 1].matches("[0-9]+");
                Boolean prior = containerKinds.putIfAbsent(prefix, array);
                if (prior != null && prior != array) fail("Conflicting object/array shape at " + path);
            }
        }
        for (JsonNode field : fields) if (!field.path("reference").asText().isEmpty()) {
            JsonNode source = names.get(field.path("reference").asText());
            if (source == null) fail("Reference field not found: " + field.path("reference").asText());
            if (!source.path("type").equals(field.path("type"))) fail("Reference fields must have the same type");
        }
        for (JsonNode field : fields) for (String dependency : ScenarioGeneratorCatalog.dependencies(field)) {
            JsonNode source = names.get(dependency);
            if (source == null) fail("Dependency field not found: " + dependency);
            if (field.path("generator").asText().equals("COPY") && !source.path("type").equals(field.path("type"))) fail("COPY requires the same type as its source field");
            if (field.path("generator").asText().equals("DATE_AFTER") && !source.path("type").asText().equals("string")) fail("DATE_AFTER requires a string date source");
        }
        ordered(fields);
        JsonNode checks = plan.path("checks");
        if (!checks.isArray() || checks.size() > 20) fail("Declare at most 20 assertions");
        for (JsonNode check : checks) {
            only(check, Set.of("left", "operator", "rightField", "value"));
            String left = text(check, "left", 160), op = text(check, "operator", 4);
            if (!names.containsKey(left) || !OPERATORS.contains(op)) fail("Invalid assertion field or operator");
            if (!check.path("rightField").isTextual() || !check.has("value")) fail("Assertion needs rightField and value");
            String right = check.path("rightField").asText();
            if (!right.isEmpty() && !names.containsKey(right)) fail("Assertion reference not found");
            String type = names.get(left).path("type").asText();
            if (!right.isEmpty() && !type.equals(names.get(right).path("type").asText())) fail("Assertion types must match");
            if (right.isEmpty()) typed(check.path("value"), type);
            if (Set.of("boolean", "null").contains(type) && !Set.of("EQ", "NE").contains(op)) fail("Booleans and null support EQ and NE only");
        }
        return plan;
    }

    public static ArrayNode generate(JsonNode raw, String seed, int count) {
        JsonNode plan = validate(raw, true);
        if (count < 1 || count > plan.path("count").asInt()) fail("Requested count exceeds the saved plan limit");
        if (seed == null || seed.isBlank() || seed.length() > 128) fail("Seed must contain 1 to 128 characters");
        var fields = ordered(plan.path("fields"));
        Map<String, java.util.function.BiFunction<Long, Random, String>> compiled = new HashMap<>();
        Set<String> special = Set.of("LITERAL", "CHOICE", "INTEGER", "DECIMAL", "SEQUENCE", "DATE_BETWEEN", "DATE_OFFSET", "REFERENCE", "NUMBER_OFFSET", "COPY", "CASE", "DATE_AFTER", "TEMPLATE", "NULL");
        for (var field : fields) if (!special.contains(field.path("generator").asText()))
            compiled.put(field.path("path").asText(), ScenarioGeneratorCatalog.compile(field, seed, plan.path("asOfDate").asText()));
        Map<String, Set<JsonNode>> unique = new HashMap<>();
        ArrayNode rows = JSON.createArrayNode();
        for (int row = 0; row < count; row++) {
            ObjectNode result = JSON.createObjectNode();
            Map<String, JsonNode> flat = new LinkedHashMap<>();
            for (JsonNode field : fields) {
                String path = field.path("path").asText(), rule = field.path("generator").asText(), type = field.path("type").asText();
                String a = field.path("param1").asText(), b = field.path("param2").asText();
                Random random = new Random(Long.parseUnsignedLong(hash(seed + "|" + ScenarioGeneratorCatalog.randomDomain(field) + "|" + row).substring(0, 16), 16));
                JsonNode value = switch (rule) {
                    case "LITERAL" -> scalar(a, type);
                    case "CHOICE" -> { String[] choices = a.split("\\|", -1); yield scalar(choices[random.nextInt(choices.length)], type); }
                    case "INTEGER" -> JSON.getNodeFactory().numberNode(random.nextLong(number(a).longValueExact(), number(b).longValueExact() + 1));
                    case "DECIMAL" -> JSON.getNodeFactory().numberNode(BigDecimal.valueOf(random.nextLong(number(a).movePointRight(2).longValueExact(), number(b).movePointRight(2).longValueExact() + 1), 2));
                    case "SEQUENCE" -> new TextNode(a + (row + 1));
                    case "DATE_BETWEEN" -> new TextNode(LocalDate.ofEpochDay(random.nextLong(date(a).toEpochDay(), date(b).toEpochDay() + 1)).toString());
                    case "DATE_OFFSET" -> new TextNode(date(plan.path("asOfDate").asText()).plusDays(random.nextInt(integer(number(a)), integer(number(b)) + 1)).toString());
                    case "REFERENCE" -> flat.get(field.path("reference").asText());
                    case "NUMBER_OFFSET" -> scalar(flat.get(field.path("reference").asText()).decimalValue().add(number(a)).toPlainString(), type);
                    case "COPY", "CASE", "DATE_AFTER", "TEMPLATE", "NULL" -> ScenarioGeneratorCatalog.derived(field, flat, random);
                    default -> {
                        try { yield scalar(compiled.get(path).apply((long) row + 1, random), type); }
                        catch (IllegalArgumentException ex) { throw ApiException.bad("Generator " + rule + " failed at " + path + ": " + ex.getMessage()); }
                    }
                };
                typed(value, type);
                if (value.isTextual() && value.asText().length() > 1024) fail("Generated text exceeds 1024 characters at " + path);
                if (field.path("unique").asBoolean() && !unique.computeIfAbsent(path, k -> new HashSet<>()).add(value)) fail("Uniqueness collision at " + path + "; no partial data was delivered. Use UUID or a sequence for identifiers");
                flat.put(path, value); put(result, path, value);
            }
            for (JsonNode check : plan.path("checks")) {
                JsonNode left = flat.get(check.path("left").asText());
                JsonNode right = check.path("rightField").asText().isEmpty() ? check.path("value") : flat.get(check.path("rightField").asText());
                int comparison = left.isNumber() ? left.decimalValue().compareTo(right.decimalValue()) : left.asText().compareTo(right.asText());
                boolean pass = switch (check.path("operator").asText()) { case "EQ" -> comparison == 0; case "NE" -> comparison != 0; case "GT" -> comparison > 0; case "GE" -> comparison >= 0; case "LT" -> comparison < 0; default -> comparison <= 0; };
                if (!pass) fail("Scenario assertion failed at record " + (row + 1) + ": " + check.path("left").asText() + ". No partial data was delivered");
            }
            if (plan.has("contract")) ScenarioDataContracts.validateOutput(plan.path("contract"), result, "$ ");
            rows.add(result);
        }
        return rows;
    }

    private static List<JsonNode> ordered(JsonNode fields) {
        List<JsonNode> result = new ArrayList<>(); Set<String> done = new HashSet<>();
        while (result.size() < fields.size()) {
            int before = result.size();
            for (JsonNode field : fields) {
                String path = field.path("path").asText();
                if (!done.contains(path) && done.containsAll(ScenarioGeneratorCatalog.dependencies(field))) { result.add(field); done.add(path); }
            }
            if (before == result.size()) fail("Reference cycle or missing field in data plan");
        }
        return result;
    }
    private static void put(ObjectNode root, String path, JsonNode value) {
        String[] parts = path.replace("[", ".").replace("]", "").split("\\."); JsonNode parent = root;
        for (int i = 0; i < parts.length; i++) {
            boolean last = i == parts.length - 1; JsonNode child;
            if (parent instanceof ObjectNode object) {
                if (last) { object.set(parts[i], value); return; }
                child = object.get(parts[i]);
                if (child == null) { child = parts[i + 1].matches("[0-9]+") ? JSON.createArrayNode() : JSON.createObjectNode(); object.set(parts[i], child); }
            } else if (parent instanceof ArrayNode array) {
                int index = Integer.parseInt(parts[i]); while (array.size() <= index) array.addNull();
                if (last) { array.set(index, value); return; }
                child = array.get(index);
                if (child.isNull()) { child = JSON.createObjectNode(); array.set(index, child); }
            } else { fail("Conflicting array/object paths"); return; }
            parent = child;
        }
    }
    static JsonNode scalar(String value, String type) {
        return switch (type) {
            case "integer" -> JSON.getNodeFactory().numberNode(integer(number(value)));
            case "number" -> JSON.getNodeFactory().numberNode(number(value));
            case "boolean" -> { if (!Set.of("true", "false").contains(value)) fail("Boolean value must be true or false"); yield BooleanNode.valueOf(Boolean.parseBoolean(value)); }
            default -> new TextNode(value);
        };
    }
    private static void typed(JsonNode value, String type) {
        boolean valid = value != null && switch (type) { case "null" -> value.isNull(); case "string" -> value.isTextual(); case "boolean" -> value.isBoolean(); case "integer" -> value.isIntegralNumber(); default -> value.isNumber(); };
        if (!valid) fail("Value does not match declared type " + type);
    }
    private static BigDecimal number(String text) {
        try { BigDecimal n = new BigDecimal(text); if (n.abs().compareTo(new BigDecimal("1000000000")) > 0 || n.scale() > 6) fail("Number outside supported range (+/- 1 billion, six decimals)"); return n; }
        catch (NumberFormatException e) { throw ApiException.bad("Invalid numeric rule parameter"); }
    }
    private static int integer(BigDecimal n) { try { return n.intValueExact(); } catch (ArithmeticException e) { throw ApiException.bad("Expected an integer within supported range"); } }
    private static LocalDate date(String text) { try { return LocalDate.parse(text); } catch (RuntimeException e) { throw ApiException.bad("Use an ISO date (YYYY-MM-DD)"); } }
    private static void requireString(String type) { if (!type.equals("string")) fail("This generator requires string output"); }
    static void only(JsonNode node, Set<String> keys) { if (node == null || !node.isObject()) fail("Expected an object"); node.fieldNames().forEachRemaining(k -> { if (!keys.contains(k)) fail("Unsupported property: " + k); }); }
    static String text(JsonNode node, String key, int max) { JsonNode v = node.path(key); if (!v.isTextual() || v.asText().isBlank() || v.asText().length() > max) fail("Invalid " + key); return v.asText(); }
    static void boundedInt(JsonNode v, int min, int max, String message) { if (!v.isIntegralNumber() || !v.canConvertToInt() || v.asInt() < min || v.asInt() > max) fail(message); }
    public static String hash(String value) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); } }
    private static void fail(String message) { throw ApiException.bad(message); }
}
