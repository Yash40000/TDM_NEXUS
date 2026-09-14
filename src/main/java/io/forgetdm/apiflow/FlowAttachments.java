package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import java.util.*;

/** Typed capability edges are compiled separately from record execution edges. */
public final class FlowAttachments {
    private FlowAttachments() {}
    public static JsonNode resolve(JsonNode definition) {
        if (definition == null || !definition.has("resources")) return definition;
        if (!definition.path("resources").isArray() || definition.path("resources").size() > 32
                || !definition.path("attachments").isArray() || definition.path("attachments").size() > 64)
            throw ApiException.bad("Use at most 32 capability nodes and 64 typed attachments");
        Map<String, JsonNode> resources = new LinkedHashMap<>();
        Set<String> targets = new HashSet<>();
        for (JsonNode step : definition.path("steps")) if (step.path("type").asText().equals("AI_AGENT")) targets.add(step.path("key").asText());
        Set<String> reserved = new HashSet<>(); definition.path("steps").forEach(s -> reserved.add(s.path("key").asText()));
        reserved.addAll(Set.of("start", "output"));
        for (JsonNode resource : definition.path("resources")) {
            String key = resource.path("key").asText(), kind = resource.path("kind").asText();
            if (!key.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || reserved.contains(key) || resources.putIfAbsent(key, resource) != null)
                throw ApiException.bad("Capability node keys must be unique safe identifiers");
            if (!Set.of("MODEL", "MEMORY", "HTTP_TOOL", "DOCUMENT_TOOL", "ARCHITECTURE_TOOL", "SAVED_FLOW_TOOL", "AGENT").contains(kind) || !resource.path("config").isObject())
                throw ApiException.bad("Unknown capability node type or configuration");
            if (kind.equals("AGENT")) targets.add(key);
        }
        Map<String,List<JsonNode>> incoming = new HashMap<>(); Set<String> pairs = new HashSet<>();
        for (JsonNode edge : definition.path("attachments")) {
            String source = edge.path("source").asText(), target = edge.path("target").asText(), port = edge.path("port").asText();
            JsonNode resource = resources.get(source);
            String expected = resource == null ? "" : switch(resource.path("kind").asText()) { case "MODEL" -> "model"; case "MEMORY" -> "memory"; default -> "tool"; };
            if (resource == null || !targets.contains(target) || !port.equals(expected) || source.equals(target) || !pairs.add(source + ":" + target))
                throw ApiException.bad("Attachment must connect a compatible capability output to an agent input");
            incoming.computeIfAbsent(target, k -> new ArrayList<>()).add(resource);
        }
        // Validate cycles, including disconnected resource islands, before materializing.
        for (String key : targets) cycle(key, incoming, new HashSet<>(), 0);
        ObjectNode result = definition.deepCopy(); ArrayNode steps = result.putArray("steps");
        for (JsonNode step : definition.path("steps")) steps.add(step.path("type").asText().equals("AI_AGENT")
            ? agent(step.path("key").asText(), step, incoming, 0) : step.deepCopy());
        return result;
    }
    private static void cycle(String key, Map<String,List<JsonNode>> incoming, Set<String> path, int depth) {
        if (!path.add(key) || depth > 2) throw ApiException.bad("Agent delegation must be acyclic and at most three agents deep");
        for (JsonNode r : incoming.getOrDefault(key,List.of())) if (r.path("kind").asText().equals("AGENT")) cycle(r.path("key").asText(), incoming, new HashSet<>(path), depth+1);
    }
    private static ObjectNode agent(String key, JsonNode source, Map<String,List<JsonNode>> incoming, int depth) {
        if (depth > 2) throw ApiException.bad("Agent delegation depth exceeded");
        ObjectNode out = source.deepCopy(); out.put("key",key).put("type","AI_AGENT");
        out.put("providerId","").put("model",""); out.remove("memory"); ArrayNode tools=out.putArray("tools");
        int models=0, memories=0;
        for (JsonNode r : incoming.getOrDefault(key,List.of())) {
            JsonNode config=r.path("config");
            switch(r.path("kind").asText()) {
                case "MODEL" -> { models++; out.set("providerId",config.path("providerId")); out.set("model",config.path("model")); }
                case "MEMORY" -> { memories++; out.set("memory",config.deepCopy()); }
                case "HTTP_TOOL" -> { ObjectNode tool=config.deepCopy(); tool.put("key",r.path("key").asText()); tools.add(tool); }
                case "ARCHITECTURE_TOOL", "SAVED_FLOW_TOOL" -> tools.add(FlowNativeTools.materialize(r));
                case "DOCUMENT_TOOL" -> {
                    ObjectNode tool=config.deepCopy(); tool.put("key",r.path("key").asText()).put("label",r.path("label").asText()).put("type","DOCUMENT").put("allowStructuredResponse",true);
                    tool.putObject("arguments").put("query","string");
                    tool.putObject("responseFields").put("context","context").put("citations","citations").put("count","count").put("needsReview","needsReview");
                    tools.add(tool);
                }
                case "AGENT" -> {
                    ObjectNode child=agent(r.path("key").asText(),config,incoming,depth+1);
                    ObjectNode tool=tools.addObject().put("key",r.path("key").asText()).put("label",r.path("label").asText(r.path("key").asText()))
                        .put("type","AGENT").put("description",config.path("description").asText("Delegate this task to the specialist"));
                    child.remove("description"); tool.set("agent",child);
                    tool.putObject("arguments").put("request","string");
                    ObjectNode projection=tool.putObject("responseFields"); child.path("responseFields").fieldNames().forEachRemaining(name -> projection.put(name,name));
                }
            }
        }
        if (models != 1 || memories > 1 || tools.size() > 6) throw ApiException.bad("Agent " + key + " needs exactly one model, at most one memory and six tools");
        return out;
    }
    public static List<JsonNode> agents(JsonNode definition) {
        List<JsonNode> result=new ArrayList<>(); Set<String> names=new HashSet<>();
        JsonNode resolved=resolve(definition);
        for(JsonNode step:resolved.path("steps")) if(step.path("type").asText().equals("AI_AGENT")) collect(step,result,names,0);
        for(JsonNode step:resolved.path("steps")) if(!step.path("type").asText().equals("AI_AGENT") && names.contains(step.path("key").asText())) throw ApiException.bad("Agent keys cannot collide with workflow steps");
        if(result.size()>8) throw ApiException.bad("A workflow supports at most eight distinct agents");
        return result;
    }
    private static void collect(JsonNode agent,List<JsonNode> result,Set<String> names,int depth) {
        if(depth>2) throw ApiException.bad("Agent delegation depth exceeded");
        if(names.add(agent.path("key").asText())) result.add(agent);
        else if(result.stream().anyMatch(existing -> existing.path("key").equals(agent.path("key")) && !existing.equals(agent))) throw ApiException.bad("An agent key must identify one exact configuration");
        for(JsonNode tool:agent.path("tools")) if(tool.path("type").asText().equals("AGENT")) collect(tool.path("agent"),result,names,depth+1);
    }
    public static boolean hasHttp(JsonNode agent) {
        for(JsonNode tool:agent.path("tools")) if(!FlowNativeTools.nativeTool(tool) && !tool.path("type").asText().equals("DOCUMENT") && (!tool.path("type").asText().equals("AGENT") || hasHttp(tool.path("agent")))) return true;
        return false;
    }
    public static boolean hasWrites(JsonNode agent) {
        for(JsonNode tool:agent.path("tools")) if(!FlowNativeTools.nativeTool(tool) && !tool.path("type").asText().equals("DOCUMENT") && (tool.path("type").asText().equals("AGENT") ? hasWrites(tool.path("agent")) : !tool.path("method").asText().equals("GET"))) return true;
        return false;
    }
}
