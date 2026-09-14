package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Packages reviewed definitions with a real independent Python runtime, never deployment secrets. */
@Service
public class FlowPythonExportService {
    private static final List<String> RESOURCES = List.of("runtime.py", "runner.py", "server.py", "README.md",
            "requirements.txt", "test_runtime.py", ".gitignore");
    private static final Set<String> GENERATORS = Set.of("FULL_NAME", "FIRST_NAME", "LAST_NAME", "EMAIL", "UUID",
            "LITERAL", "SEQUENCE", "INT_RANGE", "DECIMAL_RANGE", "ENUM", "STATUS", "ALPHANUMERIC", "NUMERIC_STRING");
    private final ObjectMapper json;

    public FlowPythonExportService(ObjectMapper json) { this.json = json; }

    /** Caller owns publication/version and RBAC checks. Only definition data is accepted, never a run. */
    public byte[] build(JsonNode definition, String kind, String name, FlowConnectionCatalog.Connection connection) {
        if (definition == null || !definition.isObject() || definition.toString().length() > 200_000)
            throw ApiException.bad("Python export requires a bounded workflow definition");
        if (!Set.of("GENERATE", "MINE", "AGENT").contains(kind == null ? "" : kind))
            throw ApiException.bad("Python export supports GENERATE, MINE and AGENT workflows");
        if (!definition.path("inputs").isObject() || !definition.path("steps").isArray()
                || definition.path("steps").isEmpty() || definition.path("steps").size() > 12)
            throw ApiException.bad("Python export requires declared inputs and 1 to 12 nodes");
        ObjectNode clean = FlowAttachments.resolve(definition).deepCopy();
        // Compile capability edges into executable nested agents, retaining the visual definition in Forge.
        clean.remove(List.of("resources", "attachments"));
        if (clean.path("graph").path("positions").isObject()) {
            Set<String> nodeKeys = new java.util.HashSet<>(Set.of("start", "output"));
            clean.path("steps").forEach(step -> nodeKeys.add(step.path("key").asText()));
            ((ObjectNode) clean.path("graph").path("positions")).retain(nodeKeys);
        }
        for (JsonNode agent : FlowAttachments.agents(clean)) FlowAgentService.validateDefinition(agent);
        for (JsonNode agent : FlowAttachments.agents(clean)) for (JsonNode tool : agent.path("tools"))
            if (FlowNativeTools.nativeTool(tool)) throw ApiException.bad("This workflow uses Forge-authorized architecture discovery or saved flows. Standalone Python export is not yet supported for these tools; run it in Forge Studio.");
        // Never include saved default input values (they can be real customer data).
        ObjectNode examples = json.createObjectNode();
        ObjectNode inputTypes = json.createObjectNode();
        ObjectNode emptyInputs = json.createObjectNode();
        definition.path("inputs").fields().forEachRemaining(entry -> {
            emptyInputs.putNull(entry.getKey());
            inputTypes.put(entry.getKey(), type(entry.getValue()));
            examples.set(entry.getKey(), placeholder(entry.getValue()));
        });
        clean.set("inputs", emptyInputs);
        clean.remove("connectionId");
        FlowDefinitionValidator.rejectSecrets(clean);
        rejectCredentialLiterals(clean);
        for (JsonNode step : clean.path("steps")) {
            String nodeType = step.path("type").asText("HTTP");
            if (!Set.of("HTTP", "MAP", "CONDITION", "LOOP", "AI_TASK", "AI_AGENT", "RETRIEVE").contains(nodeType))
                throw ApiException.bad("Python export does not implement this node type");
            if (nodeType.equals("RETRIEVE")) {
                FlowRetrieval.validate(step);
                if (step.path("source").asText().equals("ENTITY")) {
                    // Standalone code has no Forge RBAC identity: require an explicitly supplied authorized snapshot.
                    String key = step.path("key").asText();
                    String base = "metadata_" + key.substring(0, Math.min(key.length(), 45));
                    String input = base;
                    for (int suffix = 2; emptyInputs.has(input); suffix++) input = base + "_" + suffix;
                    emptyInputs.putNull(input); inputTypes.put(input,"array");
                    examples.putArray(input).addObject().put("source","authorized-entity-snapshot").put("text","Supply approved table and column metadata here");
                    ((ObjectNode)step).put("source","DOCUMENTS").put("documents","{{input." + input + "}}").put("textPath","text").put("sourcePath","source");
                }
            }
            if (Set.of("AI_TASK", "AI_AGENT").contains(nodeType)
                    && !Set.of("openai", "groq").contains(step.path("providerId").asText()))
                throw ApiException.bad("Python export supports OpenAI and Groq provider presets only; choose one before exporting this AI node");
        }
        for (JsonNode rule : clean.path("generators")) {
            if (!GENERATORS.contains(rule.path("function").asText()))
                throw ApiException.bad("This generator is not implemented by the standalone Python runtime");
            if (Set.of("FIRST_NAME", "LAST_NAME", "FULL_NAME", "EMAIL").contains(rule.path("function").asText())) {
                boolean defaultParameters = rule.path("param1").asText("").isBlank() && rule.path("param2").asText("").isBlank();
                boolean usAnyName = !"EMAIL".equals(rule.path("function").asText())
                        && "US".equals(rule.path("param1").asText()) && "ANY".equals(rule.path("param2").asText());
                if (!defaultParameters && !usAnyName)
                    throw ApiException.bad("Python fictional names support defaults or US/ANY only; other locale, gender or email domain parameters are unavailable");
            }
        }
        ObjectNode workflow = json.createObjectNode();
        workflow.put("formatVersion", 1);
        workflow.put("name", name == null ? "Exported workflow" : name.substring(0, Math.min(name.length(), 200)));
        workflow.put("kind", kind);
        workflow.set("definition", clean);
        workflow.set("inputTypes", inputTypes);
        workflow.put("governance", "Standalone process: Forge RBAC and approvals do not apply. Review locally before execution.");
        if (connection != null) {
            // Do not serialize the Connection record: credentialRef and deployment-private policy must not leak.
            try {
                URI base = URI.create(connection.baseUrl());
                if (!Set.of("http", "https").contains(base.getScheme()) || base.getHost() == null
                        || base.getUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null)
                    throw ApiException.bad("Export connection must be a credential-free HTTP(S) base URL");
                workflow.putObject("application").put("baseUrlHint", base.toString());
            } catch (IllegalArgumentException invalid) {
                throw ApiException.bad("Export connection base URL is invalid");
            }
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
                add(zip, "workflow.json", json.writerWithDefaultPrettyPrinter().writeValueAsBytes(workflow));
                add(zip, "inputs.example.json", json.writerWithDefaultPrettyPrinter().writeValueAsBytes(examples));
                for (String file : RESOURCES) {
                    // Maven/JAR defaults exclude SCM dotfiles; package a named template instead.
                    String resourceName = file.equals(".gitignore") ? "gitignore.template" : file;
                    try (InputStream source = FlowPythonExportService.class.getResourceAsStream("/apiflow-python/" + resourceName)) {
                        if (source == null) throw new IOException("Missing export resource");
                        byte[] resource = source.readNBytes(512 * 1024 + 1);
                        if (resource.length > 512 * 1024) throw new IOException("Export resource exceeds limit");
                        add(zip, file, resource);
                    }
                }
            }
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("Standalone Python export resources are unavailable", failure);
        }
    }

    private static void add(ZipOutputStream zip, String name, byte[] content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private JsonNode placeholder(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = json.createObjectNode();
            value.fields().forEachRemaining(entry -> result.set(entry.getKey(), placeholder(entry.getValue())));
            return result;
        }
        if (value.isArray()) return json.createArrayNode();
        if (value.isBoolean()) return json.getNodeFactory().booleanNode(false);
        if (value.isNumber()) return json.getNodeFactory().numberNode(0);
        if (value.isNull()) return json.getNodeFactory().nullNode();
        return json.getNodeFactory().textNode("REPLACE_ME");
    }

    private static String type(JsonNode value) {
        return value.isObject() ? "object" : value.isArray() ? "array" : value.isBoolean() ? "boolean"
                : value.isNumber() ? "number" : value.isNull() ? "null" : "string";
    }

    private static void rejectCredentialLiterals(JsonNode value) {
        if (value.isContainerNode()) { value.forEach(FlowPythonExportService::rejectCredentialLiterals); return; }
        if (value.isTextual() && value.asText().matches("(?s).*(?:\\bBearer [A-Za-z0-9._~+/=-]{8,}|\\bsk-[A-Za-z0-9_-]{12,}|\\bgsk_[A-Za-z0-9]{12,}).*"))
            throw ApiException.bad("Remove embedded credential literals before exporting; credentials must be supplied locally at runtime");
    }
}
