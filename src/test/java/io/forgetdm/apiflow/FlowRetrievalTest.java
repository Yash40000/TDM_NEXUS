package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowRetrievalTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void ranksRelevantPassagesAndPreservesSourceReferences() throws Exception {
        var documents = json.readTree("""
          [{"source":"cards.md","text":"Failed cards from the last seven days"},
           {"source":"loans.md","text":"Active loans"},
           {"source":"other.md","text":"Other failed requests"}]
          """);
        var result = FlowRetrieval.retrieve(json, "failed cards", documents, "text", "source", 2);
        assertEquals(2, result.path("count").asInt());
        assertEquals("cards.md", result.at("/citations/0/source").asText());
        assertEquals(2, result.at("/citations/0/score").asInt());
        assertFalse(result.path("needsReview").asBoolean());
        assertTrue(result.path("context").asText().startsWith("[R1] cards.md"));
    }

    @Test void emptyResultsRequestReviewWithoutFabricatedEvidence() {
        var result = FlowRetrieval.retrieve(json, "cards", json.getNodeFactory().textNode("loans only"), "text", "source", 3);
        assertTrue(result.path("needsReview").asBoolean());
        assertEquals(0, result.path("count").asInt());
        assertEquals("", result.path("context").asText());
    }

    @Test void enforcesDocumentAndQueryBudgets() {
        assertThrows(ApiException.class, () -> FlowRetrieval.retrieve(json, " ", json.createArrayNode(), "text", "source", 3));
        assertThrows(ApiException.class, () -> FlowRetrieval.retrieve(json, "cards", json.getNodeFactory().textNode("界".repeat(34000)), "text", "source", 3));
        var many = json.createArrayNode();
        for (int i = 0; i < 101; i++) many.add("cards");
        assertThrows(ApiException.class, () -> FlowRetrieval.retrieve(json, "cards", many, "text", "source", 3));
        assertThrows(ApiException.class, () -> FlowRetrieval.retrieve(json, "cards", json.createArrayNode().addObject().put("title", "cards"), "text", "source", 3));
    }

    @Test void definitionsRequireBoundDocumentsInsteadOfPersistedContents() throws Exception {
        var step = json.readTree("""
          {"key":"retrieve","type":"RETRIEVE","source":"DOCUMENTS","query":"{{input.message}}",
           "documents":"{{input.documents}}","textPath":"text","sourcePath":"source","topK":3}
          """);
        assertDoesNotThrow(() -> FlowRetrieval.validate(step));
        ((com.fasterxml.jackson.databind.node.ObjectNode) step).put("documents", "secret document contents");
        assertThrows(ApiException.class, () -> FlowRetrieval.validate(step));
    }
}
