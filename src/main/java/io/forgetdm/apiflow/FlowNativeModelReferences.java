package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Per-agent invocation references: hosted models never need internal UUIDs or download URLs. */
final class FlowNativeModelReferences {
    private final Map<String,String> flows = new LinkedHashMap<>();
    private final Map<String,String> runs = new LinkedHashMap<>();

    ObjectNode arguments(JsonNode tool, ObjectNode modelArguments) {
        ObjectNode result = modelArguments.deepCopy();
        if ("RUN_SAVED_FLOW".equals(tool.path("type").asText())) {
            String reference = result.path("flowId").asText();
            String actual = flows.entrySet().stream().filter(e -> e.getValue().equals(reference))
                    .map(Map.Entry::getKey).findFirst().orElseThrow(() ->
                            ApiException.bad("Choose a flow reference returned by architecture discovery in this run"));
            result.put("flowId", actual);
        }
        return result;
    }

    JsonNode response(JsonNode tool, JsonNode evidence) {
        if (!FlowNativeTools.nativeTool(tool)) return evidence;
        ObjectNode result = evidence.deepCopy();
        if ("FIND_ARCHITECTURE".equals(tool.path("type").asText())) {
            for (JsonNode candidate : result.path("candidates")) {
                ((ObjectNode) candidate).put("flowId", reference(flows, candidate.path("flowId").asText(), "flow_"));
            }
        } else {
            result.put("flowId", reference(flows, result.path("flowId").asText(), "flow_"));
            result.put("runId", reference(runs, result.path("runId").asText(), "extract_"));
            result.put("downloadPath", result.path("downloadPath").asText().isBlank() ? "" : "Available in Child extracts");
        }
        return result;
    }

    private String reference(Map<String,String> references, String actual, String prefix) {
        try { if (!UUID.fromString(actual).toString().equalsIgnoreCase(actual)) throw new IllegalArgumentException(); }
        catch (IllegalArgumentException invalid) { throw ApiException.bad("Invalid internal Forge reference"); }
        if (!references.containsKey(actual) && references.size() >= 64) throw ApiException.bad("Forge reference budget exceeded");
        return references.computeIfAbsent(actual, ignored -> prefix + (references.size() + 1));
    }
}
