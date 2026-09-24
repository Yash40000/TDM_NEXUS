package io.forgetdm.teststudio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import io.cucumber.gherkin.GherkinParser;
import io.cucumber.gherkin.GherkinDialectProvider;
import io.cucumber.messages.types.GherkinDocument;
import io.cucumber.messages.types.ParseError;
import io.cucumber.messages.types.Scenario;
import io.forgetdm.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Versioned design contract; no generated test text is treated as execution evidence. */
public final class TestSuiteDesign {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final List<String> LEVELS = List.of("UNIT", "COMPONENT", "INTEGRATION", "SYSTEM", "E2E", "ACCEPTANCE");
    public static final List<String> OBJECTIVES = List.of("FUNCTIONAL", "API", "UI", "CODE", "CONTRACT", "PERFORMANCE", "SECURITY", "ACCESSIBILITY", "VISUAL", "MOBILE", "DATA", "RESILIENCE", "AI", "COMPATIBILITY", "OPERATIONS", "USABILITY");
    public static final List<String> PURPOSES = List.of("SMOKE", "REGRESSION", "RELEASE", "EXPLORATORY");
    private TestSuiteDesign() {}

    public static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public static String bounded(String text, int max, String label) {
        if (text == null || text.isBlank() || text.length() > max || text.indexOf('\0') >= 0) throw ApiException.bad(label + " is required (maximum " + max + " characters)");
        return text;
    }
    public static ObjectNode empty(String name, String kind, String filename, String content) {
        bounded(content, 100_000, "Source text");
        ObjectNode out = JSON.createObjectNode().put("schemaVersion", 1).put("name", bounded(name, 160, "Suite name"));
        out.putObject("source").put("name", bounded(filename, 200, "Source name")).put("kind", kind).put("text", content).put("sha256", hash(content));
        out.putArray("cases"); out.putArray("questions");
        return out;
    }
    public static ObjectNode newCase(String id, String title) {
        ObjectNode c = JSON.createObjectNode().put("id", id).put("title", title).put("level", "SYSTEM").put("polarity", "UNSPECIFIED")
                .put("priority", "MEDIUM").put("reviewStatus", "DRAFT").put("dataNeeds", "").put("dataSpecId", "");
        c.putArray("objectives").add("FUNCTIONAL"); c.putArray("purposes"); c.putArray("tags"); c.putArray("steps"); c.putArray("sourceLines"); c.putArray("questions");
        return c;
    }
    public static ObjectNode gherkin(String name, String filename, String content) {
        ObjectNode suite = empty(name, "GHERKIN", filename, content);
        var envelopes = GherkinParser.builder().includeSource(false).build().parse(filename, content.getBytes(StandardCharsets.UTF_8)).toList();
        var errors = envelopes.stream().flatMap(e -> e.getParseError().stream()).map(ParseError::getMessage).toList();
        if (!errors.isEmpty()) throw ApiException.bad("Invalid feature file: " + String.join("; ", errors).substring(0, Math.min(1600, String.join("; ", errors).length())));
        Map<String, Integer> lines = new HashMap<>();
        for (var e : envelopes) e.getGherkinDocument().flatMap(GherkinDocument::getFeature).ifPresent(f -> {
            suite.put("featureName", f.getName()); suite.put("language", f.getLanguage());
            var outlineKeywords = new GherkinDialectProvider().getDialect(f.getLanguage()).orElseThrow().getScenarioOutlineKeywords();
            for (var child : f.getChildren()) {
                child.getBackground().ifPresent(b -> b.getSteps().forEach(s -> lines.put(s.getId(), s.getLocation().getLine())));
                child.getScenario().ifPresent(s -> index(s, lines, outlineKeywords));
                child.getRule().ifPresent(r -> r.getChildren().forEach(rc -> {
                    rc.getBackground().ifPresent(b -> b.getSteps().forEach(s -> lines.put(s.getId(), s.getLocation().getLine())));
                    rc.getScenario().ifPresent(s -> index(s, lines, outlineKeywords));
                }));
            }
        });
        ArrayNode cases = (ArrayNode) suite.get("cases");
        for (var e : envelopes) e.getPickle().ifPresent(p -> {
            if (cases.size() >= 200) throw ApiException.bad("A suite may contain at most 200 expanded scenarios; split the feature file");
            ObjectNode c = newCase("TC-" + (cases.size() + 1), p.getName());
            p.getAstNodeIds().stream().map(lines::get).filter(Objects::nonNull).distinct().forEach(l -> ((ArrayNode)c.get("sourceLines")).add(l));
            p.getTags().forEach(t -> { ((ArrayNode)c.get("tags")).add(t.getName()); String tag = t.getName().substring(1).toUpperCase(Locale.ROOT);
                if (PURPOSES.contains(tag)) ((ArrayNode)c.get("purposes")).add(tag);
                if (Set.of("POSITIVE", "NEGATIVE", "BOUNDARY").contains(tag)) c.put("polarity", tag);
            });
            for (var step : p.getSteps()) {
                String kind = step.getType().map(Enum::name).orElse("UNKNOWN");
                ObjectNode s = ((ArrayNode)c.get("steps")).addObject().put("kind", kind).put("text", step.getText());
                step.getAstNodeIds().stream().map(lines::get).filter(Objects::nonNull).findFirst().ifPresent(l -> s.put("line", l));
                step.getArgument().ifPresent(a -> {
                    a.getDocString().ifPresent(d -> { s.put("docString", d.getContent()); d.getMediaType().ifPresent(m -> s.put("mediaType", m)); });
                    a.getDataTable().ifPresent(t -> { ArrayNode table = s.putArray("table"); t.getRows().forEach(r -> { ArrayNode row = table.addArray(); r.getCells().forEach(cell -> row.add(cell.getValue())); }); });
                });
            }
            if (p.getSteps().stream().noneMatch(s -> s.getType().map(t -> t.name().equals("OUTCOME")).orElse(false)))
                ((ArrayNode)c.get("questions")).add("Define an observable expected outcome before marking this case reviewed.");
            cases.add(c);
        });
        if (cases.isEmpty()) throw ApiException.bad("No runnable scenarios found; Scenario Outlines need Examples rows");
        suite.put("importedCaseCount", cases.size()); return validate(suite);
    }
    private static void index(Scenario s, Map<String, Integer> lines, List<String> outlineKeywords) {
        if (outlineKeywords.contains(s.getKeyword()) && s.getExamples().stream().allMatch(e -> e.getTableBody().isEmpty()))
            throw ApiException.bad("Scenario Outline at line " + s.getLocation().getLine() + " requires Examples rows");
        lines.put(s.getId(), s.getLocation().getLine()); s.getSteps().forEach(step -> lines.put(step.getId(), step.getLocation().getLine()));
        s.getExamples().forEach(e -> e.getTableBody().forEach(r -> lines.put(r.getId(), r.getLocation().getLine())));
    }
    public static ObjectNode validate(JsonNode raw) {
        if (raw == null || !raw.isObject() || raw.toString().length() > 1_000_000) throw ApiException.bad("Invalid or oversized suite");
        ObjectNode suite = ((ObjectNode)raw).deepCopy();
        only(suite, Set.of("schemaVersion", "name", "source", "cases", "questions", "featureName", "language", "importedCaseCount", "analysis"));
        if (suite.path("schemaVersion").asInt() != 1) throw ApiException.bad("Unsupported suite schema version");
        bounded(suite.path("name").asText(), 160, "Suite name");
        JsonNode source = suite.path("source");
        if (!source.isObject()) throw ApiException.bad("Source document required");
        only(source, Set.of("name", "kind", "text", "sha256"));
        String content = bounded(source.path("text").asText(), 100_000, "Source text");
        bounded(source.path("name").asText(), 200, "Source name");
        oneOf(source.path("kind").asText(), List.of("GHERKIN", "DOCUMENT"), "source type");
        ((ObjectNode)source).put("sha256", hash(content));
        int lineCount = content.split("\n", -1).length;
        strings(suite.path("questions"), 30, 1000, "suite questions");
        JsonNode cases = suite.path("cases");
        if (!cases.isArray() || cases.isEmpty() || cases.size() > 200) throw ApiException.bad("Supply 1 to 200 cases");
        Set<String> ids = new HashSet<>();
        for (JsonNode c : cases) {
            only(c, Set.of("id", "title", "level", "objectives", "polarity", "purposes", "priority", "reviewStatus", "tags", "steps", "sourceLines", "questions", "dataNeeds", "dataSpecId"));
            String id = c.path("id").asText();
            if (!id.matches("[A-Za-z0-9_-]{1,80}") || !ids.add(id)) throw ApiException.bad("Case identifiers must be unique safe identifiers");
            bounded(c.path("title").asText(), 300, "Case title");
            oneOf(c.path("level").asText(), LEVELS, "test level");
            oneOf(c.path("polarity").asText(), List.of("UNSPECIFIED", "POSITIVE", "NEGATIVE", "BOUNDARY", "RECOVERY"), "scenario type");
            oneOf(c.path("priority").asText(), List.of("LOW", "MEDIUM", "HIGH", "CRITICAL"), "priority");
            oneOf(c.path("reviewStatus").asText(), List.of("DRAFT", "REVIEWED"), "review status");
            strings(c.path("objectives"), 16, 40, "objectives"); c.path("objectives").forEach(v -> oneOf(v.asText(), OBJECTIVES, "objective"));
            if (c.path("objectives").isEmpty()) throw ApiException.bad("Choose at least one objective");
            strings(c.path("purposes"), 4, 30, "purposes"); c.path("purposes").forEach(v -> oneOf(v.asText(), PURPOSES, "purpose"));
            strings(c.path("tags"), 100, 200, "tags"); strings(c.path("questions"), 20, 1000, "case questions");
            if (c.path("dataNeeds").asText().length() > 4000 || c.path("dataSpecId").asText().length() > 36) throw ApiException.bad("Data requirements exceed limits");
            if (!c.path("sourceLines").isArray() || c.path("sourceLines").isEmpty() || c.path("sourceLines").size() > 100) throw ApiException.bad("Each case needs source line references");
            for (var line : c.path("sourceLines")) if (!line.isIntegralNumber() || !line.canConvertToInt() || line.asInt() < 1 || line.asInt() > lineCount) throw ApiException.bad("Source line reference is outside the document");
            var steps = c.path("steps");
            if (!steps.isArray() || steps.isEmpty() || steps.size() > 100) throw ApiException.bad("Each case requires 1 to 100 steps");
            boolean outcome = false;
            for (var s : steps) {
                only(s, Set.of("kind", "text", "line", "table", "docString", "mediaType"));
                oneOf(s.path("kind").asText(), List.of("CONTEXT", "ACTION", "OUTCOME", "UNKNOWN"), "step kind");
                bounded(s.path("text").asText(), 4000, "Step text"); outcome |= s.path("kind").asText().equals("OUTCOME");
                if (s.has("docString") && (!s.get("docString").isTextual() || s.get("docString").asText().length() > 20_000)) throw ApiException.bad("Doc string exceeds limit");
                if (s.has("table")) { if (!s.get("table").isArray() || s.get("table").size() > 200) throw ApiException.bad("Invalid step table"); for(var r:s.get("table")) strings(r, 100, 4000, "table cells"); }
            }
            if (c.path("reviewStatus").asText().equals("REVIEWED") && (!outcome || !c.path("questions").isEmpty() || !suite.path("questions").isEmpty()))
                throw ApiException.bad("Resolve questions and define expected outcomes before reviewing " + id);
        }
        return suite;
    }
    private static void strings(JsonNode n, int max, int length, String label) {
        if (!n.isArray() || n.size() > max) throw ApiException.bad("Invalid " + label);
        for (var v : n) if (!v.isTextual() || v.asText().length() > length) throw ApiException.bad("Invalid " + label);
    }
    private static void only(JsonNode node, Set<String> keys) {
        if (!node.isObject()) throw ApiException.bad("Expected a structured test definition");
        node.fieldNames().forEachRemaining(key -> { if (!keys.contains(key)) throw ApiException.bad("Unsupported test-definition field: " + key); });
    }
    private static void oneOf(String value, List<String> options, String label) { if (!options.contains(value)) throw ApiException.bad("Invalid " + label); }
    public static String scenario(JsonNode c) {
        StringBuilder text = new StringBuilder(c.path("title").asText()).append('\n');
        c.path("steps").forEach(s -> { text.append(s.path("kind").asText()).append(": ").append(s.path("text").asText()).append('\n');
            if(s.has("docString")) text.append(s.path("docString").asText()).append('\n'); if(s.has("table")) text.append(s.path("table")).append('\n'); });
        return text.append("Data requirements: ").append(c.path("dataNeeds").asText()).toString();
    }
}
