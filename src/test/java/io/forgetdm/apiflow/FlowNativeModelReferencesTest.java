package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowNativeModelReferencesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AiAssistantService guard = new AiAssistantService(null,null,null,null,null);
    private final String flowId = "49dff144-2097-4d15-827f-60d0ef273d4f";
    private final String runId = "b6b70ad7-a55f-40ed-bcfb-adab4f75635f";
    private ObjectNode tool(String type) { return json.createObjectNode().put("type",type); }
    private ObjectNode discovery() {
        var result=json.createObjectNode();
        result.putArray("candidates").addObject().put("flowId",flowId).put("flowName","Failed cards");
        return result;
    }

    @Test void referencesPassRealGuardWithoutExposingInternalIdsOrMutatingEvidence() {
        var refs=new FlowNativeModelReferences(); var original=discovery();
        assertThrows(ApiException.class,()->guard.assertHostedRequirementContentSafe("",original.toString()));
        var safe=refs.response(tool("FIND_ARCHITECTURE"),original);
        assertEquals("flow_1",safe.at("/candidates/0/flowId").asText());
        assertEquals(flowId,original.at("/candidates/0/flowId").asText());
        assertDoesNotThrow(()->guard.assertHostedRequirementContentSafe("",safe.toString()));
        var args=json.createObjectNode().put("flowId","flow_1").put("count",50);
        assertEquals(flowId,refs.arguments(tool("RUN_SAVED_FLOW"),args).path("flowId").asText());
        assertEquals("flow_1",args.path("flowId").asText());
        var child=json.createObjectNode().put("flowId",flowId).put("runId",runId)
            .put("downloadPath","/api/api-flows/runs/"+runId+"/download?format=xlsx").put("completedRecords",50);
        var projected=refs.response(tool("RUN_SAVED_FLOW"),child);
        assertEquals("extract_1",projected.path("runId").asText());
        assertFalse(projected.toString().contains(flowId)); assertFalse(projected.toString().contains(runId));
        assertDoesNotThrow(()->guard.assertHostedRequirementContentSafe("",projected.toString()));
        assertEquals(projected,refs.response(tool("RUN_SAVED_FLOW"),child));
    }

    @Test void unknownReferencesAndReferencesFromAnotherInvocationCannotExecute() {
        var refs=new FlowNativeModelReferences();
        assertThrows(ApiException.class,()->refs.arguments(tool("RUN_SAVED_FLOW"),json.createObjectNode().put("flowId","flow_1")));
        refs.response(tool("FIND_ARCHITECTURE"),discovery());
        for(String unknown:new String[]{flowId,"flow_9"})
            assertThrows(ApiException.class,()->refs.arguments(tool("RUN_SAVED_FLOW"),json.createObjectNode().put("flowId",unknown)));
        assertThrows(ApiException.class,()->new FlowNativeModelReferences().arguments(tool("RUN_SAVED_FLOW"),json.createObjectNode().put("flowId","flow_1")));
    }

    @Test void descriptiveContentStillUsesTheUnchangedPrivacyGuard() {
        var original=discovery(); ((ObjectNode)original.at("/candidates/0")).put("flowName","person@example.com");
        var projected=new FlowNativeModelReferences().response(tool("FIND_ARCHITECTURE"),original);
        assertThrows(ApiException.class,()->guard.assertHostedRequirementContentSafe("",projected.toString()));
    }
}
