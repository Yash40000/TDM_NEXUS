package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * No-AI mode: builds a starter design spec from the endpoints found in uploaded API descriptions and
 * keywords in the request. It is deliberately simple and says so in its decisions; the result is a
 * draft for a person to finish, not a working integration.
 */
final class FlowDesignStarter {
    private FlowDesignStarter() {}

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Pattern WORD = Pattern.compile("[a-z][a-z0-9]{2,}");
    private static final Set<String> STOP = Set.of("the", "and", "for", "with", "that", "this", "from", "into", "then", "when",
            "will", "should", "need", "needs", "want", "please", "create", "build", "make", "flow", "workflow", "agent", "api",
            "using", "use", "each", "all", "any", "have", "has", "can", "our", "your", "their", "them", "also", "data");
    private static final Set<String> MINE_WORDS = Set.of("mine", "mining", "extract", "export", "fetch", "find", "search", "list", "pull", "read", "download", "query", "report");
    private static final Set<String> WRITE_WORDS = Set.of("create", "add", "update", "register", "submit", "open", "place", "book", "issue", "onboard", "insert", "post", "change", "cancel");
    private static final Set<String> MEMORY_WORDS = Set.of("chat", "conversation", "follow", "remember", "context", "multi-turn", "previous");

    static ObjectNode starter(String message, List<FlowDesignDocuments.Document> documents, Set<String> allowedKinds, boolean agentStudio) {
        String request = message == null ? "" : message.trim();
        Set<String> words = words(request);
        List<FlowDesignDocuments.Endpoint> endpoints = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String title = null;
        for (var document : documents) {
            if (title == null && document.inventory().title() != null) title = document.inventory().title();
            for (var e : document.inventory().endpoints()) if (seen.add(e.method() + " " + e.path())) endpoints.add(e);
        }
        boolean agent = agentStudio || !allowedKinds.contains("GENERATE") && !allowedKinds.contains("MINE");
        if (agent) return agentStarter(request, words, endpoints, title, documents);
        boolean mine = allowedKinds.contains("MINE") && words.stream().anyMatch(MINE_WORDS::contains)
                && words.stream().noneMatch(WRITE_WORDS::contains);
        return mine ? mineStarter(request, words, endpoints, title) : generateStarter(request, words, endpoints, title);
    }

    // ---- agent ---------------------------------------------------------------------------------------

    private static ObjectNode agentStarter(String request, Set<String> words, List<FlowDesignDocuments.Endpoint> endpoints, String title, List<FlowDesignDocuments.Document> documents) {
        ObjectNode spec = base("AGENT", title == null ? "API assistant" : title + " assistant", request);
        spec.putObject("inputs").put("request", "");
        ArrayNode decisions = spec.putArray("decisions"), tools = spec.putArray("tools"), steps = spec.putArray("steps");
        boolean writes = words.stream().anyMatch(WRITE_WORDS::contains);
        List<FlowDesignDocuments.Endpoint> chosen = rank(endpoints, words).stream()
                .filter(e -> Set.of("GET", "POST", "PUT").contains(e.method()) && (writes || !e.write())).limit(5).toList();
        ObjectNode agent = spec.putArray("agents").addObject().put("key", "assistant").put("label", title == null ? "API assistant" : clip(title, 80) + " assistant");
        ArrayNode toolKeys = agent.putArray("tools");
        Set<String> used = new HashSet<>();
        for (var e : chosen) {
            ObjectNode tool = httpTool(e, used);
            tools.add(tool); toolKeys.add(tool.path("key").asText());
        }
        boolean documentTool = chosen.isEmpty() && !documents.isEmpty();
        if (documentTool) {
            tools.addObject().put("key", "reference_document").put("kind", "DOCUMENT").put("label", "Reference document")
                    .put("description", "Search the document uploaded with the run for facts that answer the request. Cite the passages used.")
                    .put("documentInput", "documents").put("topK", 2);
            toolKeys.add("reference_document");
            ((ObjectNode) spec.path("inputs")).put("documents", "");
        }
        int memory = words.stream().anyMatch(MEMORY_WORDS::contains) ? 3 : 0;
        String purpose = request.isBlank() ? "Answer the user's request." : "Purpose: " + clip(request, 1500);
        agent.put("systemPrompt", "You are an assistant for " + (title == null ? "the connected application" : title) + ". " + purpose
                + (chosen.isEmpty() ? "" : " Look up facts with the attached tools before answering and never invent identifiers or values.")
                + (documentTool ? " Answer from the uploaded document and cite it." : "")
                + (writes ? " Only call a tool that changes data when the user clearly asked for that change." : "")
                + " If the request is ambiguous, a tool fails, or you are not sure, explain why and set needsReview=true.");
        agent.putObject("inputs").put("request", "{{input.request}}");
        agent.putObject("outputs").put("answer", "string");
        agent.put("memoryWindow", memory).put("maxIterations", chosen.isEmpty() && !documentTool ? 1 : 4).put("allowWrites", writes && chosen.stream().anyMatch(FlowDesignDocuments.Endpoint::write));
        steps.addObject().put("type", "AGENT").put("agent", "assistant");
        spec.putObject("output").put("answer", "{{steps.assistant.answer}}").put("needsReview", "{{steps.assistant.needsReview}}");
        decide(decisions, "Agents", "One assistant agent", "No-AI mode does not split work between agents. Add specialists on the canvas if parts of the task need different instructions.");
        if (!chosen.isEmpty()) decide(decisions, "Tools", chosen.size() + " API tools from the uploaded description",
                "Picked by matching words in your request against endpoint paths and summaries" + (writes ? "." : "; write endpoints were skipped because the request did not ask to change data."));
        else if (documentTool) decide(decisions, "Tools", "Document search tool", "No API endpoints were found, so the agent answers from a document uploaded with each run.");
        else decide(decisions, "Tools", "No tools", "No API description or document was provided.");
        decide(decisions, "Memory", memory > 0 ? "Remember the last 3 turns" : "No memory",
                memory > 0 ? "The request mentions a conversation or follow-up questions." : "Each run is independent. Add memory if users ask follow-up questions.");
        decide(decisions, "Mapping", "input.request goes to the agent; answer and needsReview go to the output", "The simplest mapping; rename fields in the agent settings if needed.");
        spec.putArray("questions").add("Check each tool's path, arguments and response fields against the real API before publishing.");
        return spec;
    }

    // ---- generate --------------------------------------------------------------------------------------

    private static ObjectNode generateStarter(String request, Set<String> words, List<FlowDesignDocuments.Endpoint> endpoints, String title) {
        ObjectNode spec = base("GENERATE", title == null ? "Generate test data" : "Generate " + title + " data", request);
        ObjectNode inputs = spec.putObject("inputs"), generators = spec.putObject("generators"), output = spec.putObject("output");
        ArrayNode decisions = spec.putArray("decisions"), steps = spec.putArray("steps");
        List<FlowDesignDocuments.Endpoint> ranked = rank(endpoints, words).stream().filter(e -> Set.of("POST", "PUT").contains(e.method())).limit(3).toList();
        List<FlowDesignDocuments.Endpoint> chosen = endpoints.stream().filter(ranked::contains).toList(); // keep document order
        Map<String, String> created = new LinkedHashMap<>(); // singular resource name -> step key
        Set<String> used = new HashSet<>();
        for (var e : chosen) {
            String key = unique(stepKey(e), used);
            ObjectNode step = steps.addObject().put("type", "HTTP").put("key", key).put("label", label(e)).put("method", e.method())
                    .put("path", pathWithBindings(e.path(), created, inputs)).put("expectedStatus", e.method().equals("POST") ? 201 : 200);
            ObjectNode body = step.putObject("body");
            for (String field : e.requestFields().stream().limit(12).toList()) body.put(field, value(field, created, inputs, generators));
            step.putObject("query");
            created.put(resource(e.path()), key);
            if (e.responseFields().contains("id")) output.put(identifier((resource(e.path()).isEmpty() ? key : resource(e.path())) + "Id"), "{{steps." + key + ".id}}");
        }
        if (chosen.isEmpty()) {
            steps.addObject().put("type", "HTTP").put("key", "create").put("label", "Create record").put("method", "POST").put("path", "/records")
                    .put("expectedStatus", 201).putObject("body").put("externalRef", "{{record.key}}");
            output.put("recordId", "{{steps.create.id}}");
            decide(decisions, "Steps", "A placeholder POST step", "No create or update endpoints were found in the uploaded documents. Replace the path and body.");
        } else decide(decisions, "Steps", chosen.size() + " write calls in document order",
                "Matched your request to POST/PUT endpoints. IDs returned by earlier steps are passed to later ones where field names line up.");
        if (output.isEmpty()) output.put("runId", "{{run.id}}");
        decide(decisions, "Generated values", generators.isEmpty() ? "No generators" : String.join(", ", iterable(generators.fieldNames())),
                "Chosen from field names (name, email, ...). Other body fields became run inputs you fill in.");
        spec.put("maxRecords", 10);
        spec.putArray("questions").add("Confirm the order of the calls and which response field carries each new ID.");
        return spec;
    }

    // ---- mine ----------------------------------------------------------------------------------------------

    private static ObjectNode mineStarter(String request, Set<String> words, List<FlowDesignDocuments.Endpoint> endpoints, String title) {
        ObjectNode spec = base("MINE", title == null ? "Find existing records" : "Find " + title + " records", request);
        ObjectNode inputs = spec.putObject("inputs"), output = spec.putObject("output");
        ArrayNode decisions = spec.putArray("decisions"), steps = spec.putArray("steps");
        spec.putObject("generators");
        var list = rank(endpoints, words).stream().filter(e -> e.method().equals("GET") && !e.path().contains("{")).findFirst().orElse(null);
        ObjectNode step = steps.addObject().put("type", "HTTP").put("key", "search").put("method", "GET").put("expectedStatus", 200);
        ObjectNode query = step.putObject("query");
        if (list != null) {
            step.put("label", label(list)).put("path", list.path());
            for (var p : list.parameters()) if (p.in().equals("query") && query.size() < 4 && !Set.of("cursor", "limit", "page", "pageSize", "offset").contains(p.name())) {
                String name = identifier(p.name()); inputs.put(name, ""); query.put(p.name(), "{{input." + name + "}}");
            }
            List<String> fields = list.responseFields().stream().filter(f -> !Set.of("items", "data", "results", "nextCursor", "next", "total", "page").contains(f)).limit(10).toList();
            for (String f : fields) output.put(identifier(f), "{{record." + f + "}}");
        } else step.put("label", "List records").put("path", "/records");
        if (output.isEmpty()) output.put("id", "{{record.id}}");
        step.putObject("pagination").put("itemsPath", "items").put("nextCursorPath", "nextCursor").put("cursorParam", "cursor")
                .put("pageSizeParam", "limit").put("pageSize", 50).put("maxPages", 5).put("identityPath", "id");
        decide(decisions, "Steps", list == null ? "A placeholder list call" : "Paginated GET " + list.path(),
                list == null ? "No list endpoint was found. Replace the path." : "Mining starts with a paginated read. Query parameters became run inputs.");
        decide(decisions, "Pagination", "Cursor paging: items, nextCursor, cursor, limit", "These are common defaults, not read from the API description. Check them.");
        spec.put("maxRecords", 50);
        spec.putArray("questions").add("Which response fields hold the item list and the next-page cursor?");
        return spec;
    }

    // ---- helpers -------------------------------------------------------------------------------------------

    private static ObjectNode base(String kind, String name, String request) {
        ObjectNode spec = NODES.objectNode().put("kind", kind).put("name", clip(name, 120))
                .put("description", request.isBlank() ? "Starter draft built without AI." : "Starter draft built without AI for: " + clip(request, 400));
        spec.put("reply", "Built a starter draft without AI from the uploaded API description and keywords in your request. Review every step before saving.");
        return spec;
    }

    private static ObjectNode httpTool(FlowDesignDocuments.Endpoint e, Set<String> used) {
        String key = unique(e.operationId() != null ? identifier(e.operationId()) : stepKey(e), used);
        ObjectNode tool = NODES.objectNode().put("key", key).put("kind", "HTTP").put("label", label(e))
                .put("description", e.summary() == null ? label(e) : e.summary()).put("method", e.method()).put("path", e.path());
        ObjectNode arguments = tool.putObject("arguments"), query = tool.putObject("query");
        for (var p : e.parameters()) {
            String name = identifier(p.name());
            if (p.in().equals("path")) arguments.put(name, "string");
            else if (query.size() < 4 && (p.required() || query.size() < 2)) { arguments.put(name, p.type().matches("integer|number") ? "number" : "string"); query.put(p.name(), "{{args." + name + "}}"); }
        }
        if (e.write()) {
            ObjectNode body = tool.putObject("body");
            for (String field : e.requestFields().stream().limit(8).toList()) { String name = identifier(field); arguments.put(name, "string"); body.put(field, "{{args." + name + "}}"); }
        }
        ObjectNode returns = tool.putObject("returns");
        for (String f : e.responseFields().stream().limit(8).toList()) returns.put(identifier(f), f);
        return tool;
    }

    private static List<FlowDesignDocuments.Endpoint> rank(List<FlowDesignDocuments.Endpoint> endpoints, Set<String> words) {
        Map<FlowDesignDocuments.Endpoint, Integer> score = new HashMap<>();
        for (var e : endpoints) {
            Set<String> terms = words((e.path() + " " + Objects.toString(e.operationId(), "").replaceAll("([a-z])([A-Z])", "$1 $2") + " " + Objects.toString(e.summary(), "")).toLowerCase(Locale.ROOT));
            int s = 0;
            for (String w : words) if (terms.contains(w) || terms.contains(w + "s") || w.endsWith("s") && terms.contains(w.substring(0, w.length() - 1))) s++;
            score.put(e, s);
        }
        List<FlowDesignDocuments.Endpoint> out = new ArrayList<>(endpoints);
        out.sort(Comparator.comparingInt((FlowDesignDocuments.Endpoint e) -> -score.get(e)));
        return out;
    }

    private static String value(String field, Map<String, String> created, ObjectNode inputs, ObjectNode generators) {
        String f = field.toLowerCase(Locale.ROOT);
        String name = identifier(field);
        if (f.contains("email")) { generators.putObject(name).put("function", "EMAIL"); return "{{generated." + name + "}}"; }
        if (f.matches("first_?name|given_?name")) { generators.putObject(name).put("function", "FIRST_NAME"); return "{{generated." + name + "}}"; }
        if (f.matches("last_?name|surname|family_?name")) { generators.putObject(name).put("function", "LAST_NAME"); return "{{generated." + name + "}}"; }
        if (f.matches("(full_?)?name|customer_?name|holder_?name")) { generators.putObject(name).put("function", "FULL_NAME").put("param1", "US").put("param2", "ANY"); return "{{generated." + name + "}}"; }
        if (f.matches("external_?ref|reference|ref|external_?id")) return "{{record.key}}";
        Matcher id = Pattern.compile("(.+?)_?id").matcher(f);
        if (id.matches() && created.containsKey(id.group(1))) return "{{steps." + created.get(id.group(1)) + ".id}}";
        if (!inputs.has(name) && inputs.size() < 30) inputs.put(name, "");
        return "{{input." + name + "}}";
    }

    private static String pathWithBindings(String path, Map<String, String> created, ObjectNode inputs) {
        Matcher m = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]*)}").matcher(path);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String p = m.group(1), lower = p.toLowerCase(Locale.ROOT);
            String binding = null;
            for (var entry : created.entrySet()) if (lower.equals(entry.getKey() + "id") || lower.equals(entry.getKey() + "_id")) binding = "{{steps." + entry.getValue() + ".id}}";
            if (binding == null) { String name = identifier(p); if (!inputs.has(name)) inputs.put(name, ""); binding = "{{input." + name + "}}"; }
            m.appendReplacement(out, Matcher.quoteReplacement(binding));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String resource(String path) {
        String last = "";
        for (String segment : path.split("/")) if (!segment.isBlank() && !segment.startsWith("{")) last = segment.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return last.endsWith("ies") ? last.substring(0, last.length() - 3) + "y" : last.endsWith("s") ? last.substring(0, last.length() - 1) : last;
    }
    private static String stepKey(FlowDesignDocuments.Endpoint e) {
        String r = resource(e.path());
        return identifier((e.method().equals("GET") ? "get_" : e.method().equals("POST") ? "create_" : "update_") + (r.isEmpty() ? "record" : r));
    }
    private static String label(FlowDesignDocuments.Endpoint e) {
        return e.summary() != null && !e.summary().isBlank() ? clip(e.summary(), 80) : e.method() + " " + clip(e.path(), 70);
    }
    private static void decide(ArrayNode decisions, String topic, String decision, String reason) {
        decisions.addObject().put("topic", topic).put("decision", decision).put("reason", reason);
    }
    private static Set<String> words(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) if (!STOP.contains(m.group())) out.add(m.group());
        return out;
    }
    private static String identifier(String raw) { return FlowDesignCompiler.identifier(raw, "field"); }
    private static String unique(String base, Set<String> used) { String key = base; for (int i = 2; !used.add(key); i++) key = base + "_" + i; return key; }
    private static String clip(String v, int max) { return v.length() > max ? v.substring(0, max) : v; }
    private static <T> Iterable<T> iterable(Iterator<T> it) { List<T> out = new ArrayList<>(); it.forEachRemaining(out::add); return out; }
}
