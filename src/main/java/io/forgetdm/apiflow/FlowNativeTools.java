package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import java.util.*;

/** Forge-native, read-only capabilities. No arbitrary URLs, SQL or implicit write authority. */
public final class FlowNativeTools {
    private FlowNativeTools() {}
    public static boolean nativeTool(JsonNode tool) {
        return Set.of("FIND_ARCHITECTURE", "RUN_SAVED_FLOW").contains(tool.path("type").asText());
    }
    public static ObjectNode materialize(JsonNode resource) {
        ObjectNode tool = resource.path("config").deepCopy();
        boolean find = resource.path("kind").asText().equals("ARCHITECTURE_TOOL");
        tool.put("key", resource.path("key").asText()).put("label", resource.path("label").asText())
            .put("type", find ? "FIND_ARCHITECTURE" : "RUN_SAVED_FLOW").put("allowStructuredResponse", true);
        ObjectNode arguments = tool.putObject("arguments");
        if (find) arguments.put("query", "string");
        else arguments.put("flowId", "string").put("entityId", "number").put("count", "number").put("inputsJson", "string");
        ObjectNode fields = tool.putObject("responseFields");
        for (String field : find ? List.of("candidates", "needsReview", "message")
                : List.of("runId", "flowId", "entityId", "status", "completedRecords", "downloadPath", "needsReview")) fields.put(field, field);
        return tool;
    }
    public static void validate(JsonNode tool) {
        if (!nativeTool(tool)) throw ApiException.bad("Unknown Forge tool");
        Set<String> keys = Set.of("key", "label", "type", "description", "flowIds", "maxRecords", "arguments", "responseFields", "allowStructuredResponse");
        tool.fieldNames().forEachRemaining(key -> { if (!keys.contains(key)) throw ApiException.bad("Unsupported Forge tool setting: " + key); });
        if (!tool.path("key").asText().matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                || tool.path("description").asText().isBlank() || tool.path("description").asText().length() > 1000)
            throw ApiException.bad("Name and describe this Forge tool");
        JsonNode ids = tool.path("flowIds");
        Set<String> distinct = new HashSet<>();
        if (!ids.isArray() || ids.isEmpty() || ids.size() > 8) throw ApiException.bad("Choose 1 to 8 approved read-only flows for this tool");
        for (JsonNode id : ids) if (!id.isTextual() || !id.asText().matches("[a-fA-F0-9-]{36}") || !distinct.add(id.asText()))
            throw ApiException.bad("Saved flow IDs must be distinct UUIDs");
        if (!tool.path("maxRecords").isIntegralNumber() || tool.path("maxRecords").asInt() < 1 || tool.path("maxRecords").asInt() > 100)
            throw ApiException.bad("Forge tools require a record limit from 1 to 100");
        // Do not allow an edited tool to project private state or invent its argument contract.
        ObjectNode config = tool.deepCopy();
        config.remove(List.of("key", "label", "type", "arguments", "responseFields", "allowStructuredResponse"));
        ObjectNode resource = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("key", tool.path("key").asText()).put("label", tool.path("label").asText())
            .put("kind", tool.path("type").asText().equals("FIND_ARCHITECTURE") ? "ARCHITECTURE_TOOL" : "SAVED_FLOW_TOOL");
        resource.set("config", config);
        ObjectNode expected = materialize(resource);
        if (!expected.path("arguments").equals(tool.path("arguments")) || !expected.path("responseFields").equals(tool.path("responseFields"))
                || !tool.path("allowStructuredResponse").asBoolean()) throw ApiException.bad("Forge tool input/output contracts cannot be overridden");
    }
}
