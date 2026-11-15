package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.synth.Generators;
import org.springframework.stereotype.Component;
import java.util.*;

/** Fail closed on capabilities outside the bounded graph, REST and agent runtimes. */
@Component
public class FlowDefinitionValidator {
    private final FlowConnectionCatalog connections;
    private static final Set<String> GENERATORS = Set.of("FULL_NAME", "FIRST_NAME", "LAST_NAME", "EMAIL", "UUID",
            "LITERAL", "SEQUENCE", "PATTERN", "INT_RANGE", "DECIMAL_RANGE", "ENUM", "STATUS", "ALPHANUMERIC", "NUMERIC_STRING");
    public FlowDefinitionValidator(FlowConnectionCatalog connections) { this.connections = connections; }
    public List<String> issues(String kind, JsonNode definition) {
        try { validate(kind, definition); return List.of(); }
        catch (IllegalArgumentException | ApiException e) { return List.of(e.getMessage()); }
    }
    public void validate(String kind, JsonNode d) {
        d = FlowAttachments.resolve(d);
        if (kind == null || !Set.of("GENERATE", "MINE", "AGENT").contains(kind)) throw ApiException.bad("Choose GENERATE, MINE or AGENT");
        keys(d, Set.of("connectionId", "inputs", "generators", "steps", "output", "maxRecords", "graph", "resources", "attachments", "candidateBindings"), "Definition");
        FlowAttachments.agents(d);
        FlowConnectionCatalog.Connection connection = requiresConnection(d) || d.hasNonNull("connectionId")
                && !d.path("connectionId").asText().isBlank() ? connections.require(d.path("connectionId").asText()) : null;
        integer(d.path("maxRecords"), 1, kind.equals("AGENT") ? 1 : 100, "maxRecords");
        if (!d.path("inputs").isObject()) throw ApiException.bad("inputs must be an object");
        if (d.path("inputs").size() > 30) throw ApiException.bad("At most 30 declared inputs are supported");
        if (!d.path("generators").isObject()) throw ApiException.bad("generators must be an object");
        if (d.path("generators").size() > 30) throw ApiException.bad("At most 30 generated fields are supported");
        d.path("generators").fields().forEachRemaining(e -> {
            identifier(e.getKey()); keys(e.getValue(), Set.of("function", "param1", "param2"), "Generator");
            String fn = e.getValue().path("function").asText();
            if (!GENERATORS.contains(fn)) throw ApiException.bad("Generator not supported in API flows: " + fn + ". Use an HTTP step for remote generation.");
            Generators.validateConfiguration(fn, e.getValue().path("param1").asText(null), e.getValue().path("param2").asText(null));
        });
        if (kind.equals("MINE") && d.path("generators").size() > 0) throw ApiException.bad("Mining cannot silently generate missing data");
        if (kind.equals("AGENT") && !d.path("generators").isEmpty()) throw ApiException.bad("Agent conversations cannot generate record batches");
        Set<String> inputs = FlowBindings.names(d.path("inputs")), generators = FlowBindings.names(d.path("generators"));
        inputs.forEach(FlowDefinitionValidator::identifier);
        if (d.has("candidateBindings")) {
            JsonNode bindings = d.path("candidateBindings");
            if (!bindings.isObject() || bindings.size() > 30)
                throw ApiException.bad("candidateBindings must be an object with at most 30 inputs");
            bindings.fields().forEachRemaining(entry -> {
                identifier(entry.getKey());
                if (!inputs.contains(entry.getKey()))
                    throw ApiException.bad("A connected-record binding must name a declared input");
                JsonNode location = entry.getValue();
                keys(location, Set.of("applicationId", "table", "column"), "Connected-record binding");
                for (String field : List.of("applicationId", "table", "column")) {
                    String value = location.path(field).asText();
                    if (!location.path(field).isTextual() || value.isBlank() || value.length() > 128
                            || !value.matches("[A-Za-z0-9_\\-]+"))
                        throw ApiException.bad("Connected-record binding requires safe application, table and column names");
                }
            });
        }
        FlowGraphCompiler.Plan plan = FlowGraphCompiler.compile(d);
        if (kind.equals("AGENT") && (!plan.graph() || plan.steps().values().stream().noneMatch(step -> FlowGraphCompiler.type(step).equals("AI_AGENT"))))
            throw ApiException.bad("An agent conversation requires a graph containing an AI_AGENT node");
        if (kind.equals("MINE") && ((plan.graph() && plan.firstRecord().equals("output"))
                || !FlowGraphCompiler.type(plan.step(plan.firstRecord())).equals("HTTP")
                || !plan.step(plan.firstRecord()).hasNonNull("pagination")))
            throw ApiException.bad("Mining must begin record execution with a paginated HTTP GET after any AI preparation");
        for (JsonNode step : d.path("steps")) {
            String key = step.path("key").asText(); identifier(key);
            Set<String> earlier = plan.before(key);
            String type = FlowGraphCompiler.type(step);
            if (type.equals("RETRIEVE")) {
                FlowRetrieval.validate(step);
                FlowBindings.checkAgentReferences(step.path("query"), earlier, inputs);
                if (!step.path("source").asText().equals("ENTITY")) FlowBindings.checkAgentReferences(step.path("documents"), earlier, inputs);
                continue;
            }
            if (type.equals("AI_AGENT")) {
                if (!kind.equals("AGENT")) throw ApiException.bad("Tool-calling agents require AGENT kind with one approved conversation");
                FlowAgentService.validateDefinition(step);
                boolean inLoop = plan.steps().values().stream().filter(n -> FlowGraphCompiler.type(n).equals("LOOP")).anyMatch(loop -> {
                    String loopKey = loop.path("key").asText(), entry = plan.next(loopKey,"repeat");
                    return plan.before(loopKey).contains(key) && (key.equals(entry) || earlier.contains(entry));
                });
                FlowBindings.checkAgentReferences(step.path("input"), earlier, inputs, inLoop);
                FlowAgentService.validateTools(step, connection, inputs, connections::require);
                continue;
            }
            if (type.equals("MAP")) {
                keys(step, Set.of("key", "label", "type", "values"), "Map step");
                if (!step.path("values").isObject() || step.path("values").isEmpty() || step.path("values").size() > 50)
                    throw ApiException.bad("Map steps require 1 to 50 named values");
                step.path("values").fieldNames().forEachRemaining(FlowDefinitionValidator::identifier);
                FlowBindings.checkReferences(step.path("values"), earlier, inputs, generators);
                continue;
            }
            if (type.equals("CONDITION") || type.equals("LOOP")) {
                keys(step, type.equals("LOOP") ? Set.of("key","label","type","condition","maxIterations","allowWrites","feedback") : Set.of("key", "label", "type", "condition"), "Condition step");
                if (type.equals("LOOP") && step.has("feedback")) {
                    if (!step.path("feedback").isTextual() || step.path("feedback").asText().length()>8000) throw ApiException.bad("Loop feedback must be text up to 8000 characters");
                    FlowBindings.checkReferences(step.path("feedback"),earlier,inputs,generators);
                }
                if(type.equals("LOOP")) { integer(step.path("maxIterations"),1,8,"Loop maximum iterations"); if(!step.path("allowWrites").isBoolean()) throw ApiException.bad("Loop allowWrites must be explicit"); }
                JsonNode condition = step.path("condition");
                keys(condition, Set.of("left", "operator", "right"), "Condition");
                String operator = condition.path("operator").asText();
                if (!condition.has("left") || !Set.of("EQUALS", "NOT_EQUALS", "GREATER_THAN", "LESS_THAN", "IS_EMPTY").contains(operator))
                    throw ApiException.bad("Condition requires a left value and a supported operator");
                if (!operator.equals("IS_EMPTY") && !condition.has("right"))
                    throw ApiException.bad("This condition operator requires a right value");
                FlowBindings.checkReferences(condition.path("left"), earlier, inputs, generators);
                FlowBindings.checkReferences(condition.path("right"), earlier, inputs, generators);
                if (Set.of("GREATER_THAN", "LESS_THAN").contains(operator)) {
                    for (String side : List.of("left", "right")) {
                        JsonNode value = condition.path(side);
                        if (!value.isNumber() && !FlowBindings.wholeBinding(value))
                            throw ApiException.bad("Numeric conditions require JSON numbers or bindings that resolve to numbers");
                    }
                }
                continue;
            }
            if (type.equals("AI_TASK")) {
                keys(step, Set.of("key", "label", "type", "providerId", "model", "prompt", "input", "responseFields"), "AI task");
                FlowAiTaskService.validateDefinition(step);
                FlowBindings.checkInputReferences(step.path("input"), inputs);
                FlowBindings.checkInputReferences(step.path("prompt"), inputs);
                continue;
            }
            keys(step, Set.of("key", "label", "type", "method", "path", "query", "body", "expectedStatus", "assertions", "pagination"), "HTTP step");
            String method = step.path("method").asText();
            if (!Set.of("GET", "POST", "PUT").contains(method)) throw ApiException.bad("Only GET, POST and PUT are supported");
            if (kind.equals("MINE") && !method.equals("GET")) throw ApiException.bad("Mining flows are read-only; application writes require a separate approved generation flow");
            String path = step.path("path").asText();
            if (!step.path("path").isTextual() || !path.startsWith("/") || path.length() > 2048)
                throw ApiException.bad("Use a relative API path; configure query parameters separately");
            FlowBindings.checkReferences(step.path("path"), earlier, inputs, generators);
            FlowHttpTransport.requestUri(connection, FlowBindings.pathProbe(path), Map.of());
            integer(step.path("expectedStatus"), 200, 299, "expectedStatus");
            if (!step.path("query").isObject()) throw ApiException.bad("Step query must be an object");
            if (step.path("query").size() > 64) throw ApiException.bad("Step query supports at most 64 parameters");
            Map<String, String> queryProbe = new LinkedHashMap<>();
            step.path("query").fields().forEachRemaining(entry -> {
                String name = entry.getKey(); JsonNode value = entry.getValue();
                if (name.isBlank() || name.length() > 128 || name.contains("{{") || name.contains("}}")
                        || name.chars().anyMatch(c -> c < 32 || c == 127))
                    throw ApiException.bad("Query parameter names must be literal nonempty names of at most 128 characters");
                if (!value.isValueNode() || value.isNull() || value.asText().length() > 4096
                        || value.asText().chars().anyMatch(c -> c < 32 || c == 127))
                    throw ApiException.bad("Query parameter values must be scalar values or bindings of at most 4096 characters");
                queryProbe.put(name, value.isTextual() ? FlowBindings.pathProbe(value.asText()) : value.asText());
            });
            FlowHttpTransport.requestUri(connection, FlowBindings.pathProbe(path), queryProbe);
            if (method.equals("GET") && !step.path("body").isNull() && !step.path("body").isMissingNode())
                throw ApiException.bad("GET steps cannot have a request body");
            FlowBindings.checkReferences(step.path("query"), earlier, inputs, generators);
            FlowBindings.checkReferences(step.path("body"), earlier, inputs, generators);
            if (step.hasNonNull("pagination")) {
                if (!kind.equals("MINE") || !key.equals(plan.firstRecord())) throw ApiException.bad("Only the first HTTP step of a mining flow supports pagination");
                JsonNode p = step.path("pagination");
                keys(p, Set.of("itemsPath", "nextCursorPath", "cursorParam", "pageSizeParam", "pageSize", "maxPages", "identityPath"), "Pagination");
                for(String k : List.of("itemsPath", "nextCursorPath", "identityPath")) jsonPath(p.path(k).asText());
                identifier(p.path("cursorParam").asText()); identifier(p.path("pageSizeParam").asText());
                if (p.path("cursorParam").asText().equals(p.path("pageSizeParam").asText()))
                    throw ApiException.bad("Pagination cursor and page-size parameters must have different names");
                if (step.path("query").has(p.path("cursorParam").asText())
                        || step.path("query").has(p.path("pageSizeParam").asText()))
                    throw ApiException.bad("Pagination owns its cursor and page-size query parameters");
                integer(p.path("pageSize"), 1, 100, "pageSize"); integer(p.path("maxPages"), 1, 50, "maxPages");
            }
            // Assertions may compare this step's response to earlier outputs, not to themselves.
            if (!step.path("assertions").isArray() || step.path("assertions").size() > 20) throw ApiException.bad("assertions must be an array with at most 20 checks");
            for (JsonNode a : step.path("assertions")) {
                keys(a, Set.of("path", "equals", "operator"), "Assertion"); jsonPath(a.path("path").asText());
                if (!a.has("equals")) throw ApiException.bad("Assertion expected value is required");
                String operator = a.has("operator") ? a.path("operator").asText() : "EQUALS";
                if ((a.has("operator") && !a.path("operator").isTextual())
                        || !Set.of("EQUALS", "AT_OR_AFTER").contains(operator))
                    throw ApiException.bad("Assertion operator must be EQUALS or AT_OR_AFTER");
                FlowBindings.checkReferences(a.path("equals"), earlier, inputs, generators);
                if (operator.equals("AT_OR_AFTER") && (!a.path("equals").isTextual()
                        || (!a.path("equals").asText().contains("{{")
                        && !FlowBindings.assertMatches(a.path("equals"), a.path("equals"), operator))))
                    throw ApiException.bad("AT_OR_AFTER requires an ISO instant or a text binding as its expected value");
            }
        }
        if (!d.path("output").isObject() || d.path("output").isEmpty() || d.path("output").size() > 50)
            throw ApiException.bad("Define 1 to 50 explicit output columns");
        d.path("output").fieldNames().forEachRemaining(FlowDefinitionValidator::identifier);
        FlowBindings.checkReferences(d.path("output"), plan.before(plan.graph() ? "output" : "$output"), inputs, generators);
        rejectSecrets(d);
        if (d.toString().length() > 200_000) throw ApiException.bad("Flow definition exceeds 200 KB");
    }
    static boolean requiresConnection(JsonNode definition) {
        definition = FlowAttachments.resolve(definition);
        for (JsonNode step : definition.path("steps"))
            if (step.path("type").asText("HTTP").equals("HTTP")
                    || step.path("type").asText().equals("AI_AGENT") && needsDefaultConnection(step)) return true;
        return false;
    }
    private static boolean needsDefaultConnection(JsonNode agent) {
        for(JsonNode tool:agent.path("tools")) {
            if(FlowNativeTools.nativeTool(tool)) continue;
            if(tool.path("type").asText().equals("AGENT")) { if(needsDefaultConnection(tool.path("agent"))) return true; }
            else if(!tool.path("type").asText().equals("DOCUMENT")&&!tool.hasNonNull("connectionId")) return true;
        }
        return false;
    }
    static boolean hasWrites(JsonNode definition) {
        definition = FlowAttachments.resolve(definition);
        for (JsonNode step : definition.path("steps")) {
            if (step.path("type").asText("HTTP").equals("HTTP") && !step.path("method").asText().equals("GET")) return true;
            if (step.path("type").asText().equals("AI_AGENT") && FlowAttachments.hasWrites(step)) return true;
        }
        return false;
    }
    public static void rejectSecrets(JsonNode value) {
        if (value == null) return;
        if (value.isObject()) value.fields().forEachRemaining(e -> {
            if (e.getKey().matches("(?i).*(password|authorization|credential|api[_-]?key|access[_-]?token|secret).*"))
                throw ApiException.bad("Credentials belong in deployment-managed connections, not flow payloads or inputs");
            rejectSecrets(e.getValue());
        });
        else if (value.isArray()) value.forEach(FlowDefinitionValidator::rejectSecrets);
    }
    private static void keys(JsonNode node, Set<String> permitted, String label) {
        if (node == null || !node.isObject()) throw ApiException.bad(label + " must be an object");
        node.fieldNames().forEachRemaining(k -> { if (!permitted.contains(k)) throw ApiException.bad(label + " has an unsupported field: " + k); });
    }
    private static void identifier(String value) {
        if (!value.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) throw ApiException.bad("Names must start with a letter and contain only letters, numbers or underscores");
    }
    private static void jsonPath(String path) {
        if (!path.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) throw ApiException.bad("Use a simple dot-separated JSON field path");
    }
    private static void integer(JsonNode n, int min, int max, String label) {
        if (!n.isIntegralNumber() || n.asLong() < min || n.asLong() > max) throw ApiException.bad(label + " must be between " + min + " and " + max);
    }
}
