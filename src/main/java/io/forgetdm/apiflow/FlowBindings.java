package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;

/** A deliberately small data-binding language, not a scripting or expression evaluator. */
public final class FlowBindings {
    private FlowBindings() {}
    private static final String FIELD_PATH = "[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*";
    private static final Pattern TOKEN = Pattern.compile("\\{\\{\\s*(" + FIELD_PATH + ")\\s*}}");
    public static JsonNode resolve(JsonNode template, JsonNode context) {
        if (template == null || template.isNull()) return NullNode.instance;
        if (template.isObject()) {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            template.fields().forEachRemaining(e -> out.set(e.getKey(), resolve(e.getValue(), context)));
            return out;
        }
        if (template.isArray()) {
            ArrayNode out = JsonNodeFactory.instance.arrayNode();
            template.forEach(n -> out.add(resolve(n, context))); return out;
        }
        if (!template.isTextual()) return template.deepCopy();
        String value = template.asText(); Matcher matcher = TOKEN.matcher(value);
        if (matcher.matches()) return required(context, matcher.group(1)).deepCopy();
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            JsonNode found = required(context, matcher.group(1));
            if (found.isContainerNode() || found.isNull()) throw ApiException.bad("Only scalar non-null values can be embedded in text bindings");
            matcher.appendReplacement(out, Matcher.quoteReplacement(found.asText()));
        }
        matcher.appendTail(out);
        if (out.indexOf("{{") >= 0 || out.indexOf("}}") >= 0) throw ApiException.bad("Invalid flow binding syntax");
        return TextNode.valueOf(out.toString());
    }
    public static JsonNode at(JsonNode node, String path) {
        if (path == null || path.isBlank()) return node;
        if (path.length() > 1024 || !path.matches(FIELD_PATH))
            throw ApiException.bad("Use a simple dot-separated JSON field path without empty segments");
        for (String part : path.split("\\.")) {
            if (node == null) return MissingNode.getInstance();
            if (node.isArray() && part.matches("[0-9]{1,6}")) node = node.path(Integer.parseInt(part));
            else node = node.path(part);
        }
        return node == null ? MissingNode.getInstance() : node;
    }
    private static JsonNode required(JsonNode context, String path) {
        JsonNode node = at(context, path);
        if (node.isMissingNode()) throw ApiException.bad("Missing binding: " + path);
        return node;
    }
    public static void checkReferences(JsonNode value, Set<String> earlierSteps, Set<String> inputs, Set<String> generators) {
        if (value == null) return;
        if (value.isContainerNode()) { value.forEach(n -> checkReferences(n, earlierSteps, inputs, generators)); return; }
        if (!value.isTextual()) return;
        Matcher m = TOKEN.matcher(value.asText());
        while (m.find()) {
            String[] p = m.group(1).split("\\.");
            if (p.length < 2 || !Set.of("input", "record", "run", "generated", "steps").contains(p[0]))
                throw ApiException.bad("Unknown binding namespace: " + m.group(1));
            if (p[0].equals("steps") && (p.length < 3 || !earlierSteps.contains(p[1])))
                throw ApiException.bad("Binding must reference a step guaranteed to run earlier: " + m.group(1));
            if (p[0].equals("input") && !inputs.contains(p[1])) throw ApiException.bad("Declare input before using it: " + p[1]);
            if (p[0].equals("generated") && !generators.contains(p[1])) throw ApiException.bad("Unknown generated field: " + p[1]);
            if (p[0].equals("run") && (p.length != 2 || !Set.of("id", "startedAt").contains(p[1])))
                throw ApiException.bad("Unknown run binding");
        }
        String rest = TOKEN.matcher(value.asText()).replaceAll("");
        if (rest.contains("{{") || rest.contains("}}")) throw ApiException.bad("Invalid flow binding syntax");
    }
    /** Allows deployment path validation before values are known; references must first be checked. */
    static String pathProbe(String path) { return TOKEN.matcher(path).replaceAll("bound"); }
    static boolean wholeBinding(JsonNode value) { return value.isTextual() && TOKEN.matcher(value.asText()).matches(); }
    public static void checkInputReferences(JsonNode value, Set<String> inputs) {
        checkReferences(value, Set.of(), inputs, Set.of());
        if (value == null) return;
        if (value.isContainerNode()) { value.forEach(node -> checkInputReferences(node, inputs)); return; }
        if (!value.isTextual()) return;
        Matcher matcher = TOKEN.matcher(value.asText());
        while (matcher.find())
            if (!matcher.group(1).startsWith("input."))
                throw ApiException.bad("AI task bindings may reference only declared run inputs");
    }

    /** Tool templates can consume only declared arguments and frozen user inputs. */
    public static void checkToolReferences(JsonNode value, Set<String> arguments, Set<String> inputs) {
        if (value == null) return;
        if (value.isContainerNode()) { value.forEach(n -> checkToolReferences(n, arguments, inputs)); return; }
        if (!value.isTextual()) return;
        Matcher matcher = TOKEN.matcher(value.asText());
        while (matcher.find()) {
            String[] path = matcher.group(1).split("\\.");
            if (path.length < 2 || !(path[0].equals("args") ? path.length == 2 && arguments.contains(path[1])
                    : path[0].equals("input") && inputs.contains(path[1])))
                throw ApiException.bad("Tool bindings may reference only declared args and frozen inputs");
        }
        String rest = TOKEN.matcher(value.asText()).replaceAll("");
        if (rest.contains("{{") || rest.contains("}}")) throw ApiException.bad("Invalid tool binding syntax");
    }
    public static void checkAgentReferences(JsonNode value, Set<String> earlierSteps, Set<String> inputs) {
        checkReferences(value,earlierSteps,inputs,Set.of());
        if (value == null) return;
        if (value.isContainerNode()) { value.forEach(n -> checkAgentReferences(n,earlierSteps,inputs)); return; }
        if (!value.isTextual()) return;
        Matcher matcher = TOKEN.matcher(value.asText());
        while (matcher.find()) if (!matcher.group(1).startsWith("input.") && !matcher.group(1).startsWith("steps."))
            throw ApiException.bad("Agent inputs may reference only declared inputs and guaranteed previous steps");
    }

    /** Feedback is a bounded carry channel, never permission to reference future step output. */
    public static void checkAgentReferences(JsonNode value, Set<String> earlierSteps, Set<String> inputs, boolean inLoop) {
        if (!inLoop) { checkAgentReferences(value, earlierSteps, inputs); return; }
        if (value == null) return;
        if (value.isContainerNode()) { value.forEach(n -> checkAgentReferences(n, earlierSteps, inputs, true)); return; }
        if (!value.isTextual()) return;
        Matcher matcher = TOKEN.matcher(value.asText()); StringBuffer checked = new StringBuffer();
        while (matcher.find()) {
            String replacement = Set.of("loop.feedback", "loop.iteration").contains(matcher.group(1)) ? "loop-value" : matcher.group();
            matcher.appendReplacement(checked, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(checked);
        checkAgentReferences(TextNode.valueOf(checked.toString()), earlierSteps, inputs);
    }

    /** A model-controlled path value cannot add segments, query syntax or escaping. */
    public static String resolveToolPath(JsonNode template, JsonNode context) {
        Matcher matcher = TOKEN.matcher(template.asText());
        while (matcher.find()) {
            JsonNode value = required(context, matcher.group(1));
            if (!value.isValueNode() || value.isNull() || !value.asText().matches("[A-Za-z0-9_-]{1,256}"))
                throw ApiException.bad("Tool path arguments must be single safe identifier segments");
        }
        return resolve(template, context).asText();
    }

    public static boolean conditionMatches(JsonNode left, JsonNode right, String operator) {
        if (left == null || left.isMissingNode()) throw ApiException.bad("Condition left value is unavailable");
        if ("IS_EMPTY".equals(operator))
            return left.isNull() || (left.isTextual() && left.asText().isEmpty()) || (left.isContainerNode() && left.isEmpty());
        if (right == null || right.isMissingNode()) throw ApiException.bad("Condition right value is unavailable");
        if ("EQUALS".equals(operator)) return left.equals(right);
        if ("NOT_EQUALS".equals(operator)) return !left.equals(right);
        if (!Set.of("GREATER_THAN", "LESS_THAN").contains(operator == null ? "" : operator))
            throw ApiException.bad("Unsupported condition operator");
        if (!left.isNumber() || !right.isNumber()) throw ApiException.bad("Numeric conditions require JSON numbers");
        try {
            int comparison = left.decimalValue().compareTo(right.decimalValue());
            return "GREATER_THAN".equals(operator) ? comparison > 0 : comparison < 0;
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw ApiException.bad("Numeric conditions require finite JSON numbers");
        }
    }
    /** Assertion failures never coerce values or include provider data in an exception. */
    public static boolean assertMatches(JsonNode actual, JsonNode expected, String operator) {
        if (actual == null || expected == null || actual.isMissingNode() || expected.isMissingNode()) return false;
        String comparison = operator == null ? "EQUALS" : operator;
        if (comparison.equals("EQUALS")) return actual.equals(expected);
        if (!comparison.equals("AT_OR_AFTER") || !actual.isTextual() || !expected.isTextual()
                || actual.asText().length() > 128 || expected.asText().length() > 128) return false;
        try { return !Instant.parse(actual.asText()).isBefore(Instant.parse(expected.asText())); }
        catch (DateTimeException exception) { return false; }
    }
    public static Set<String> names(JsonNode node) {
        Set<String> result = new LinkedHashSet<>(); if(node != null) node.fieldNames().forEachRemaining(result::add); return result;
    }
}
