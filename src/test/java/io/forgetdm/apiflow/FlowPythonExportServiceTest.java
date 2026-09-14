package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipInputStream;
import static org.junit.jupiter.api.Assertions.*;

class FlowPythonExportServiceTest {
    final ObjectMapper json=new ObjectMapper();
    final FlowPythonExportService exporter=new FlowPythonExportService(json);
    ObjectNode definition() throws Exception {
        return (ObjectNode)json.readTree("""
            {"connectionId":"private-config-name","inputs":{"message":"Private saved input default"},"generators":{},"maxRecords":1,
             "steps":[{"key":"agent","type":"AI_AGENT","providerId":"groq","model":"openai/gpt-oss-20b","prompt":"Explain fictional status",
                "input":{"message":"{{input.message}}"},"responseFields":{"answer":"string","needsReview":"boolean"},"maxIterations":2,"allowWrites":false,"tools":[]}],
             "output":{"answer":"{{steps.agent.answer}}"},"graph":{"version":1,"edges":[{"source":"start","target":"agent","port":"next"},{"source":"agent","target":"output","port":"next"}],"positions":{}}}
            """);
    }
    Map<String,String> unpack(byte[] bytes) throws Exception {
        Map<String,String> files=new LinkedHashMap<>();
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes),StandardCharsets.UTF_8)) {
            java.util.zip.ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) files.put(entry.getName(),new String(zip.readAllBytes(),StandardCharsets.UTF_8));
        }
        return files;
    }
    @Test void realRuntimePackageHasNoServerCredentialsOrSavedInputValues() throws Exception {
        var connection=new FlowConnectionCatalog.Connection("private-config-name","Private","https://api.example.test/v1","FORGETDM_FLOW_SECRET_TEST",false,false);
        var files=unpack(exporter.build(definition(),"AGENT","Agent",connection));
        assertTrue(files.keySet().containsAll(java.util.Set.of("workflow.json","runner.py","runtime.py","server.py","requirements.txt","README.md","test_runtime.py",".gitignore","inputs.example.json")));
        var workflow=json.readTree(files.get("workflow.json"));
        assertTrue(workflow.path("definition").path("inputs").path("message").isNull());
        assertEquals("string",workflow.path("inputTypes").path("message").asText());
        assertFalse(workflow.path("definition").has("connectionId"));
        assertFalse(files.toString().contains("Private saved input default"));
        assertFalse(files.toString().contains("FORGETDM_FLOW_SECRET_TEST"));
        assertTrue(files.get("runtime.py").contains("class Runner:"));
        assertNotNull(FlowPythonExportService.class.getResource("/apiflow-python/gitignore.template"));
        assertTrue(files.get(".gitignore").contains("*.sqlite3"));
        assertTrue(files.get("server.py").contains("127.0.0.1"));
    }
    @Test void pureAgentExportsWithoutAnApplicationAndUnsupportedProviderFailsClearly() throws Exception {
        ObjectNode definition=definition(); definition.remove("connectionId");
        assertFalse(json.readTree(unpack(exporter.build(definition,"AGENT","Pure agent",null)).get("workflow.json")).has("application"));
        ((ObjectNode)definition.path("steps").get(0)).put("providerId","ollama");
        assertThrows(ApiException.class,()->exporter.build(definition,"AGENT","Unsupported",null));
    }
    @Test void linkedMetadataExportRequiresAnExplicitSnapshotWithAValidUniqueInputName() throws Exception {
        var definition = definition();
        ((ObjectNode) definition.path("inputs")).put("metadata_knowledge", "private input");
        var retrieval = json.createObjectNode().put("key", "knowledge").put("type", "RETRIEVE")
            .put("source", "ENTITY").put("query", "{{input.message}}")
            .put("textPath", "text").put("sourcePath", "source").put("topK", 3);
        ((com.fasterxml.jackson.databind.node.ArrayNode) definition.path("steps")).insert(0, retrieval);
        var edges = ((ObjectNode) definition.path("graph")).putArray("edges");
        edges.addObject().put("source", "start").put("target", "knowledge").put("port", "next");
        edges.addObject().put("source", "knowledge").put("target", "agent").put("port", "next");
        edges.addObject().put("source", "agent").put("target", "output").put("port", "next");
        var exported = json.readTree(unpack(exporter.build(definition, "AGENT", "Retrieval", null)).get("workflow.json"));
        assertEquals("{{input.metadata_knowledge_2}}", exported.at("/definition/steps/0/documents").asText());
        assertEquals("DOCUMENTS", exported.at("/definition/steps/0/source").asText());
        assertEquals("array", exported.at("/inputTypes/metadata_knowledge_2").asText());
        assertEquals("ENTITY", definition.at("/steps/0/source").asText());
    }
    @Test void bankingDemoNamesExportButUnsupportedGeneratorsDoNotPretendToWork() throws Exception {
        ObjectNode definition=definition();
        var rule=definition.putObject("generators").putObject("name").put("function","FULL_NAME").put("param1","US").put("param2","ANY");
        assertDoesNotThrow(()->exporter.build(definition,"GENERATE","Demo",null));
        rule.put("function","PATTERN");
        assertThrows(ApiException.class,()->exporter.build(definition,"GENERATE","Unsupported",null));
    }
}
