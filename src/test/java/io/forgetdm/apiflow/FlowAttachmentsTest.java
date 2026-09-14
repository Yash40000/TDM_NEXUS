package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowAttachmentsTest {
    final ObjectMapper json=new ObjectMapper();
    ObjectNode definition() throws Exception {
        return (ObjectNode)json.readTree("""
            {"steps":[{"key":"manager","type":"AI_AGENT","tools":[]}],
             "resources":[{"key":"model","kind":"MODEL","config":{"providerId":"groq","model":"fixture-model"}},
             {"key":"memory","kind":"MEMORY","config":{"window":2}},
             {"key":"child","kind":"AGENT","config":{"responseFields":{"answer":"string","needsReview":"boolean"},"tools":[]}}],
             "attachments":[{"source":"model","target":"manager","port":"model"},{"source":"model","target":"child","port":"model"},
             {"source":"memory","target":"child","port":"memory"},{"source":"child","target":"manager","port":"tool"}]}
            """);
    }
    @Test void materializesTypedResourcesWithoutMutatingVisualDefinition() throws Exception {
        ObjectNode original=definition(); var resolved=FlowAttachments.resolve(original);
        assertEquals("fixture-model",resolved.at("/steps/0/model").asText());
        assertEquals("AGENT",resolved.at("/steps/0/tools/0/type").asText());
        assertEquals(2,resolved.at("/steps/0/tools/0/agent/memory/window").asInt());
        assertEquals(0,original.at("/steps/0/tools").size());
        assertEquals(2,FlowAttachments.agents(original).size());
        assertFalse(FlowDefinitionValidator.requiresConnection(original));
        assertFalse(FlowDefinitionValidator.hasWrites(original));
    }
    @Test void rejectsWrongPortsMissingModelsAndCycles() throws Exception {
        ObjectNode wrong=definition(); ((ObjectNode)wrong.at("/attachments/0")).put("port","tool");
        assertThrows(ApiException.class,()->FlowAttachments.resolve(wrong));
        ObjectNode missing=definition(); ((ArrayNode)missing.path("attachments")).remove(0);
        assertThrows(ApiException.class,()->FlowAttachments.resolve(missing));
        ObjectNode cycle=definition(); ((ArrayNode)cycle.path("attachments")).addObject().put("source","child").put("target","child").put("port","tool");
        assertThrows(ApiException.class,()->FlowAttachments.resolve(cycle));
    }
    @Test void preservesLegacyAndRejectsDuplicateResourceKeys() throws Exception {
        ObjectNode legacy=json.createObjectNode(); legacy.putArray("steps"); assertSame(legacy,FlowAttachments.resolve(legacy));
        ObjectNode duplicate=definition(); ((ArrayNode)duplicate.path("resources")).add(duplicate.at("/resources/0").deepCopy());
        assertThrows(ApiException.class,()->FlowAttachments.resolve(duplicate));
    }
}
