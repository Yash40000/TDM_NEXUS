package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.common.ApiException;

import java.util.*;

/** Compiles a bounded single-active-path DAG and proves which outputs exist on every route. */
public final class FlowGraphCompiler {
    private FlowGraphCompiler() {}
    private static final Set<String> TYPES = Set.of("HTTP", "MAP", "CONDITION", "LOOP", "AI_TASK", "AI_AGENT", "RETRIEVE");

    public record Plan(boolean graph, Map<String, JsonNode> steps, List<String> order,
                       Map<String, Map<String, String>> routes, Map<String, Set<String>> guaranteed) {
        public String first() { return graph ? next("start", "next") : order.get(0); }
        public List<String> preparation() {
            if (!graph) return List.of();
            List<String> result = new ArrayList<>(); String node = first();
            while (!node.equals("output") && type(step(node)).equals("AI_TASK")) {
                result.add(node); node = next(node, "next");
            }
            return List.copyOf(result);
        }
        public String firstRecord() {
            List<String> preparation = preparation();
            return preparation.isEmpty() ? first() : next(preparation.get(preparation.size() - 1), "next");
        }
        public JsonNode step(String key) {
            JsonNode step = steps.get(key);
            if (step == null) throw ApiException.bad("Flow graph references an unavailable step");
            return step;
        }
        public String next(String source, String port) {
            String next = routes.getOrDefault(source, Map.of()).get(port);
            if (next == null) throw ApiException.bad("Flow graph has no unambiguous route for this node");
            return next;
        }
        public Set<String> before(String node) { return guaranteed.getOrDefault(node, Set.of()); }
    }

    public static String type(JsonNode step) {
        if (!step.has("type")) return "HTTP";
        if (!step.path("type").isTextual() || !TYPES.contains(step.path("type").asText()))
            throw ApiException.bad("Step type must be HTTP, MAP, CONDITION, AI_TASK, AI_AGENT or RETRIEVE");
        return step.path("type").asText();
    }

    public static Plan compile(JsonNode definition) {
        definition = FlowAttachments.resolve(definition);
        JsonNode array = definition == null ? null : definition.get("steps");
        if (array == null || !array.isArray() || array.isEmpty() || array.size() > 12)
            throw ApiException.bad("A flow needs 1 to 12 steps");
        boolean graph = definition.has("graph");
        Map<String, JsonNode> steps = new LinkedHashMap<>();
        for (JsonNode step : array) {
            String key = step.path("key").asText();
            if (!step.isObject() || !step.path("key").isTextual() || !key.matches("[A-Za-z][A-Za-z0-9_]{0,63}"))
                throw ApiException.bad("Step keys must start with a letter and contain only letters, numbers or underscores");
            if (steps.putIfAbsent(key, step) != null) throw ApiException.bad("Step keys must be unique");
            if (graph && Set.of("start", "output").contains(key)) throw ApiException.bad("start and output are reserved graph node IDs");
            if (!graph && !type(step).equals("HTTP")) throw ApiException.bad("Local and AI steps require an explicit flow graph");
        }
        if (!graph) {
            Map<String, Set<String>> guaranteed = new LinkedHashMap<>();
            Set<String> earlier = new LinkedHashSet<>();
            for (String key : steps.keySet()) { guaranteed.put(key, Set.copyOf(earlier)); earlier.add(key); }
            guaranteed.put("$output", Set.copyOf(earlier));
            return new Plan(false, Collections.unmodifiableMap(steps), List.copyOf(steps.keySet()), Map.of(), Map.copyOf(guaranteed));
        }
        JsonNode spec = definition.path("graph");
        keys(spec, Set.of("version", "edges", "positions"), "Graph");
        if (!spec.path("version").isIntegralNumber() || !spec.path("version").canConvertToInt() || spec.path("version").asInt() != 1)
            throw ApiException.bad("Graph version must be 1");
        JsonNode edges = spec.path("edges");
        if (!edges.isArray() || edges.size() > 2 * steps.size() + 1)
            throw ApiException.bad("Graph edges must be a bounded array");
        Set<String> nodes = new LinkedHashSet<>(); nodes.add("start"); nodes.addAll(steps.keySet()); nodes.add("output");
        Map<String, Map<String, String>> routes = new LinkedHashMap<>();
        Map<String, Set<String>> incoming = new LinkedHashMap<>();
        for (String node : nodes) { routes.put(node, new LinkedHashMap<>()); incoming.put(node, new LinkedHashSet<>()); }
        for (JsonNode edge : edges) {
            keys(edge, Set.of("source", "target", "port"), "Graph edge");
            for (String field : List.of("source", "target", "port"))
                if (!edge.path(field).isTextual()) throw ApiException.bad("Every graph edge requires source, target and port");
            String source = edge.path("source").asText(), target = edge.path("target").asText(), port = edge.path("port").asText();
            if (!nodes.contains(source) || !nodes.contains(target)) throw ApiException.bad("Graph edge references an unknown node");
            if (source.equals("output") || target.equals("start") || source.equals(target))
                throw ApiException.bad("Graph edges cannot enter start, leave output or loop to the same node");
            boolean conditional = steps.containsKey(source) && type(steps.get(source)).equals("CONDITION");
            boolean loop = steps.containsKey(source) && type(steps.get(source)).equals("LOOP");
            if (!(conditional ? Set.of("true", "false") : loop ? Set.of("next", "repeat") : Set.of("next")).contains(port))
                throw ApiException.bad("Graph edge port does not match its source node type");
            if (routes.get(source).putIfAbsent(port, target) != null)
                throw ApiException.bad("Each graph output port must have exactly one route");
            if (!port.equals("repeat")) incoming.get(target).add(source);
        }
        for (String node : nodes) {
            if (node.equals("output")) continue;
            Set<String> required = steps.containsKey(node) && type(steps.get(node)).equals("CONDITION")
                    ? Set.of("true", "false") : steps.containsKey(node) && type(steps.get(node)).equals("LOOP") ? Set.of("next", "repeat") : Set.of("next");
            if (!routes.get(node).keySet().equals(required))
                throw ApiException.bad("Every normal node needs one next route and every condition needs true and false routes");
        }
        if (routes.get("start").get("next").equals("output")) throw ApiException.bad("The start node must connect to a step");
        Set<String> reachable = new HashSet<>(); Deque<String> pending = new ArrayDeque<>(); pending.add("start");
        while (!pending.isEmpty()) {
            String node = pending.removeFirst();
            if (reachable.add(node)) pending.addAll(routes.get(node).values());
        }
        if (!reachable.equals(nodes)) throw ApiException.bad("Every graph node must be reachable from start and lead to output");
        Map<String, Integer> counts = new HashMap<>();
        for (String node : nodes) counts.put(node, incoming.get(node).size());
        pending.add("start"); List<String> topological = new ArrayList<>();
        while (!pending.isEmpty()) {
            String node = pending.removeFirst(); topological.add(node);
            for (String target : routes.get(node).entrySet().stream().filter(edge -> !edge.getKey().equals("repeat")).map(Map.Entry::getValue).distinct().toList())
                if (counts.compute(target, (key, value) -> value - 1) == 0) pending.addLast(target);
        }
        if (topological.size() != nodes.size()) throw ApiException.bad("Flow graphs must be acyclic");
        Map<String, Set<String>> fullDominators = new HashMap<>(), guaranteed = new LinkedHashMap<>();
        for (String node : topological) {
            Set<String> common = null;
            for (String predecessor : incoming.get(node)) {
                if (common == null) common = new LinkedHashSet<>(fullDominators.get(predecessor));
                else common.retainAll(fullDominators.get(predecessor));
            }
            if (common == null) common = new LinkedHashSet<>();
            Set<String> before = new LinkedHashSet<>(common); before.remove("start"); before.remove("output");
            guaranteed.put(node, Set.copyOf(before)); common.add(node); fullDominators.put(node, common);
        }
        Set<String> positioned = new HashSet<>(nodes);
        definition.path("resources").forEach(r -> positioned.add(r.path("key").asText()));
        validatePositions(spec.get("positions"), positioned);
        Map<String, Map<String, String>> immutableRoutes = new LinkedHashMap<>();
        routes.forEach((key, value) -> immutableRoutes.put(key, Map.copyOf(value)));
        Plan plan = new Plan(true, Collections.unmodifiableMap(steps), List.copyOf(topological),
                Map.copyOf(immutableRoutes), Map.copyOf(guaranteed));
        List<JsonNode> loops=steps.values().stream().filter(step -> type(step).equals("LOOP")).toList();
        if(loops.size()>1) throw ApiException.bad("This runtime supports one bounded repeat region per workflow");
        for(JsonNode loop:loops) {
            String key=loop.path("key").asText(), entry=plan.next(key,"repeat");
            if(!plan.before(key).contains(entry)) throw ApiException.bad("Repeat must return to a node that always executes before the loop check");
            Set<String> region=new HashSet<>(); Deque<String> body=new ArrayDeque<>(); body.add(entry);
            while(!body.isEmpty()) {
                String current=body.removeFirst(); if(current.equals(key)||!region.add(current)) continue;
                if(current.equals("output")) throw ApiException.bad("Every repeat-region path must reach its loop check before exiting");
                JsonNode step=steps.get(current);
                if(type(step).equals("AI_TASK")||step.hasNonNull("pagination")) throw ApiException.bad("Preparation and pagination cannot be repeated by a loop");
                boolean writes=type(step).equals("HTTP")?!step.path("method").asText().equals("GET"):type(step).equals("AI_AGENT")&&FlowAttachments.hasWrites(step);
                if(writes&&!loop.path("allowWrites").asBoolean()) throw ApiException.bad("Repeating write operations requires explicit loop write permission");
                body.addAll(routes.get(current).values());
            }
        }
        List<String> preparation = plan.preparation();
        long aiSteps = steps.values().stream().filter(step -> type(step).equals("AI_TASK")).count();
        if (preparation.size() != aiSteps || aiSteps > 5)
            throw ApiException.bad("AI tasks must form a contiguous start prefix of at most five preparation steps");
        return plan;
    }

    private static void validatePositions(JsonNode positions, Set<String> nodes) {
        if (positions == null) return;
        if (!positions.isObject() || positions.size() > nodes.size()) throw ApiException.bad("Graph positions must refer to known nodes");
        positions.fields().forEachRemaining(entry -> {
            if (!nodes.contains(entry.getKey())) throw ApiException.bad("Graph position references an unknown node");
            keys(entry.getValue(), Set.of("x", "y"), "Graph position");
            for (String coordinate : List.of("x", "y")) {
                JsonNode value = entry.getValue().path(coordinate);
                if (!value.isNumber() || !Double.isFinite(value.doubleValue()) || Math.abs(value.doubleValue()) > 1_000_000)
                    throw ApiException.bad("Graph positions need finite numeric x and y coordinates within the canvas bounds");
            }
        });
    }

    private static void keys(JsonNode node, Set<String> allowed, String label) {
        if (node == null || !node.isObject()) throw ApiException.bad(label + " must be an object");
        node.fieldNames().forEachRemaining(key -> {
            if (!allowed.contains(key)) throw ApiException.bad(label + " has an unsupported field: " + key);
        });
    }
}
