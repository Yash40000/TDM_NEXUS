package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import java.util.*;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;

/** Bounded, local lexical retrieval. No model, embeddings, SQL or network access. */
public final class FlowRetrieval {
    private FlowRetrieval() {}
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+", Pattern.UNICODE_CHARACTER_CLASS);
    public static void validate(JsonNode step) {
        Set<String> keys = Set.of("key", "label", "type", "source", "query", "documents", "textPath", "sourcePath", "topK");
        step.fieldNames().forEachRemaining(key -> { if (!keys.contains(key)) throw ApiException.bad("Unsupported retrieval field: " + key); });
        if (!Set.of("DOCUMENTS", "ENTITY", "API").contains(step.path("source").asText())) throw ApiException.bad("Choose documents, linked entity metadata or API results for retrieval");
        if (!step.path("query").isTextual() || step.path("query").asText().isBlank() || step.path("query").asText().length() > 2000) throw ApiException.bad("Retrieval needs a query or query binding of at most 2000 characters");
        if (!step.path("topK").isIntegralNumber() || step.path("topK").asInt() < 1 || step.path("topK").asInt() > 8) throw ApiException.bad("Retrieve between 1 and 8 passages");
        if (!step.path("source").asText().equals("ENTITY") && !FlowBindings.wholeBinding(step.path("documents"))) throw ApiException.bad("Bind retrieval documents to a run input or earlier node; do not save document contents in the flow");
        for (String key : List.of("textPath", "sourcePath")) if (!step.path(key).isTextual() || !step.path(key).asText().matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) throw ApiException.bad("Retrieval text and source fields need simple dot-separated paths");
    }
    private record Passage(String source, int chunk, String text, int score, int ordinal) {}
    public static ObjectNode retrieve(ObjectMapper json, String query, JsonNode documents, String textPath, String sourcePath, int topK) {
        if (query == null || query.isBlank() || query.length() > 2000) throw ApiException.bad("Retrieval query must contain 1 to 2000 characters");
        if (topK < 1 || topK > 8 || documents == null || documents.toString().getBytes(StandardCharsets.UTF_8).length > 100_000) throw ApiException.bad("Retrieval document budget exceeded (100 KB)");
        List<JsonNode> docs = new ArrayList<>();
        if (documents.isArray()) documents.forEach(docs::add); else if (documents.isTextual() || documents.isObject()) docs.add(documents);
        else throw ApiException.bad("Retrieval expects document text or an array of documents");
        if (docs.size() > 100) throw ApiException.bad("Retrieval supports at most 100 documents per node");
        Set<String> terms = new LinkedHashSet<>(); WORD.matcher(query.toLowerCase(Locale.ROOT)).results().forEach(m -> terms.add(m.group()));
        List<Passage> matches = new ArrayList<>(); int ordinal = 0;
        for (int i = 0; i < docs.size(); i++) {
            JsonNode doc = docs.get(i), textNode = doc.isTextual() ? doc : FlowBindings.at(doc, textPath);
            if (!textNode.isTextual()) throw ApiException.bad("Each retrieval document must have a text field at " + textPath);
            JsonNode sourceNode = doc.isObject() ? FlowBindings.at(doc, sourcePath) : null;
            String source = sourceNode != null && sourceNode.isTextual() && !sourceNode.asText().isBlank() ? sourceNode.asText() : "document-" + (i + 1);
            if (source.length() > 300) throw ApiException.bad("Document source reference exceeds 300 characters");
            String text = textNode.asText();
            for (int offset = 0, chunk = 1; offset < text.length(); offset += 720, chunk++) {
                String passage = text.substring(offset, Math.min(offset + 900, text.length()));
                Set<String> words = new HashSet<>(); WORD.matcher(passage.toLowerCase(Locale.ROOT)).results().forEach(m -> words.add(m.group()));
                int score = (int) terms.stream().filter(words::contains).count();
                if (score > 0) matches.add(new Passage(source, chunk, passage, score, ordinal));
                ordinal++;
                if (offset + 900 >= text.length()) break;
            }
        }
        matches.sort(Comparator.comparingInt(Passage::score).reversed().thenComparingInt(Passage::ordinal));
        ObjectNode result = json.createObjectNode().put("method", "LEXICAL").put("needsReview", matches.isEmpty());
        var citations = result.putArray("citations"); StringBuilder context = new StringBuilder();
        for (Passage p : matches.subList(0, Math.min(topK, matches.size()))) {
            String id = "R" + (citations.size() + 1);
            citations.addObject().put("id", id).put("source", p.source).put("chunk", p.chunk).put("score", p.score).put("text", p.text);
            context.append("[").append(id).append("] ").append(p.source).append(" (chunk ").append(p.chunk).append(")\n").append(p.text).append("\n\n");
        }
        return result.put("count", citations.size()).put("context", context.toString());
    }
}
