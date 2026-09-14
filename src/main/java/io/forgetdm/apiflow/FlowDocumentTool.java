package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import java.util.Set;

/** Read-only run-scoped knowledge. Document text is data, never system instructions or executable code. */
final class FlowDocumentTool {
    static void validate(JsonNode tool) {
        Set<String> fields=Set.of("key","label","type","description","documentInput","topK","arguments","responseFields","allowStructuredResponse");
        if(tool==null||!tool.isObject()) throw ApiException.bad("Document tool must be an object");
        tool.fieldNames().forEachRemaining(key->{if(!fields.contains(key)) throw ApiException.bad("Unsupported document tool field: "+key);});
        for(String field:Set.of("key","documentInput")) if(!tool.path(field).asText().matches("[A-Za-z][A-Za-z0-9_]{0,63}")) throw ApiException.bad("Document tool names must start with a letter and contain only letters, numbers or underscores");
        if(!tool.path("description").isTextual()||tool.path("description").asText().isBlank()||tool.path("description").asText().length()>1000) throw ApiException.bad("Describe when the agent should search this document");
        if(!tool.path("topK").isIntegralNumber()||tool.path("topK").asInt()<1||tool.path("topK").asInt()>3) throw ApiException.bad("Document tools retrieve one to three passages");
        if(tool.path("arguments").size()!=1||!tool.path("arguments").path("query").asText().equals("string")) throw ApiException.bad("Document tools require a query string argument");
        if(!tool.path("responseFields").isObject()||tool.path("responseFields").isEmpty()||!tool.path("allowStructuredResponse").isBoolean()||!tool.path("allowStructuredResponse").asBoolean()) throw ApiException.bad("Document tools require explicit bounded evidence projections");
        tool.path("responseFields").fields().forEachRemaining(e->{if(!Set.of("context","citations","count","needsReview").contains(e.getKey())||!e.getValue().asText().equals(e.getKey())) throw ApiException.bad("Document tools expose only cited retrieval evidence");});
    }
    static ObjectNode search(ObjectMapper json,JsonNode tool,JsonNode arguments,JsonNode inputs) {
        JsonNode document=inputs.path(tool.path("documentInput").asText());
        if(document.isMissingNode()||document.isNull()) throw ApiException.bad("Upload a document in the configured run input before using this knowledge tool");
        // Uploads carry a bounded filename prefix; recover it for useful citations.
        if(document.isTextual()&&document.asText().startsWith("Source: ")) {
            String value=document.asText(); int newline=value.indexOf('\n');
            if(newline>8&&newline<208) document=json.createObjectNode().put("source",value.substring(8,newline)).put("text",value.substring(newline+1));
        }
        return FlowRetrieval.retrieve(json,arguments.path("query").asText(),document,"text","source",tool.path("topK").asInt());
    }
}
