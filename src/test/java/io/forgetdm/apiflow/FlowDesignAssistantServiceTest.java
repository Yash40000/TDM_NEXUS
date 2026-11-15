package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowDesignAssistantServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AiAssistantService guard = new AiAssistantService(null, null, null, null, null);
    private final AuditService audit = mock(AuditService.class);
    private static final String SAVED_FLOW = "11111111-2222-3333-4444-555555555555";
    private static final AccessPrincipal DESIGNER = new AccessPrincipal(1L, "designer", "Designer", Set.of(), Set.of("datascope.read", "datascope.manage"));

    private FlowDesignAssistantService service(FlowEphemeralModelClient.Sender sender) {
        FlowStudioService flows = mock(FlowStudioService.class);
        Map<String, Object> saved = new HashMap<>();
        saved.put("id", SAVED_FLOW); saved.put("name", "Failed cards"); saved.put("kind", "MINE"); saved.put("status", "PUBLISHED"); saved.put("entityId", 7L);
        when(flows.list()).thenReturn(List.of(saved));
        EntityArchitectureService architectures = mock(EntityArchitectureService.class);
        when(architectures.listArchitectures()).thenReturn(List.of(new EntityArchitectureService.ArchitectureSummary(7L, "Cards", "Customers, accounts and cards", "banking", "PUBLISHED", 1, 1, 1, 3, Instant.now(), Instant.now())));
        FlowConnectionCatalog catalog = mock(FlowConnectionCatalog.class);
        var connection = new FlowConnectionCatalog.Connection("test", "Test API", "https://api.example.test/v1", null, false, false);
        when(catalog.connections()).thenReturn(List.of(connection));
        when(catalog.require("test")).thenReturn(connection);
        return new FlowDesignAssistantService(flows, architectures, catalog, new FlowDefinitionValidator(catalog),
                new FlowEphemeralModelClient(guard, sender), mock(FlowAiTaskService.class), guard, audit, json);
    }

    private FlowDesignAssistantService.Request request(String mode, String message, List<FlowDesignAssistantService.DocumentInput> docs, String key, boolean consent, String studio) {
        return new FlowDesignAssistantService.Request(studio, message, List.of(), docs, mode, mode.equals("SESSION") ? "groq" : null,
                mode.equals("SESSION") ? "openai/gpt-oss-20b" : null, key, consent, null, null, null, null, null, null, null, null);
    }

    private List<FlowDesignAssistantService.DocumentInput> openApi() {
        var doc = FlowDesignDocuments.extract("bank.json", FlowDesignDocumentsTest.OPENAPI.getBytes(StandardCharsets.UTF_8));
        return List.of(new FlowDesignAssistantService.DocumentInput(doc.source(), doc.format(), doc.inventory().title(), null, doc.inventory().endpoints()));
    }

    @Test void redactionRemovesWhatTheHostedGuardBlocksButKeepsLongPaths() {
        int[] count = {0};
        String text = "Mail ops@bank.example.test, apiKey: sk_live_abcdefghijklmnop, card 4111 1111 1111 1111, ssn 123-45-6789, "
                + "token Zx9QwErTy7UiOp3AsDfGh5JkLzXcVbNm12 and path /api/v2/customers/accounts/transactions/history";
        String redacted = FlowDesignAssistantService.redact(text, count);
        assertDoesNotThrow(() -> guard.assertHostedRequirementContentSafe("", redacted), redacted);
        assertFalse(redacted.contains("ops@"));
        assertFalse(redacted.contains("sk_live"));
        assertFalse(redacted.contains("4111"));
        assertFalse(redacted.contains("123-45-6789"));
        assertFalse(redacted.contains("Zx9QwErTy7"));
        assertTrue(redacted.contains("/api /v2 /customers"), redacted);
        assertEquals(5, count[0]);
        assertThrows(ApiException.class, () -> guard.assertHostedRequirementContentSafe("", text), "the guard itself still blocks the raw text");
    }

    @Test void noAiModeBuildsAValidStarterWithoutAModel() {
        var svc = service((uri, key, body) -> { throw new AssertionError("No-AI mode must not call a model"); });
        var out = AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("NONE", "Create a customer and open an account", openApi(), null, false, "api")));
        assertEquals("NONE", out.mode());
        assertEquals("GENERATE", out.kind());
        assertTrue(out.valid(), String.valueOf(out.issues()));
        assertFalse(out.decisions().isEmpty());
        verify(audit).log(eq("designer"), eq("API_FLOW_AI_DESIGN"), anyString());
        assertThrows(ApiException.class, () -> AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("NONE", "x", List.of(), "a-key", false, "api"))));
        assertThrows(ApiException.class, () -> AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("NONE", "", List.of(), null, false, "api"))));
    }

    @Test void sessionModeSendsARedactedPayloadAndRepairsOnce() {
        List<JsonNode> sent = new ArrayList<>();
        String broken = """
            {"reply":"Two agents.","kind":"AGENT","name":"Card help","inputs":{"request":""},
             "agents":[{"key":"triage","systemPrompt":"Classify the request.","inputs":{"request":"{{input.request}}"},"outputs":{"score":"number"}},
                       {"key":"answer","systemPrompt":"Answer.","inputs":{"request":"{{input.request}}","score":"{{steps.triage.score}}"}}],
             "steps":[{"type":"AGENT","agent":"triage"},{"type":"CONDITION","key":"urgent","condition":{"left":"{{steps.triage.score}}","operator":"GREATER_THAN","right":"high"},"elseGoTo":"output"},{"type":"AGENT","agent":"answer"}],
             "output":{"answer":"{{steps.triage.score}}"}}
            """;
        String fixed = broken.replace("\"right\":\"high\"", "\"right\":5");
        var svc = service((uri, key, body) -> {
            assertEquals("gsk-test-not-real", key);
            JsonNode request = json.readTree(body);
            sent.add(request);
            assertEquals(8192, request.path("max_completion_tokens").asInt());
            String content = sent.size() == 1 ? broken : fixed;
            String reply = json.createObjectNode().set("choices", json.createArrayNode().add(json.createObjectNode().put("finish_reason", "stop")
                    .set("message", json.createObjectNode().put("role", "assistant").put("content", content)))).toString();
            return new FlowEphemeralModelClient.Reply(200, reply.getBytes(StandardCharsets.UTF_8));
        });
        var docs = new ArrayList<>(openApi());
        docs.add(new FlowDesignAssistantService.DocumentInput("notes.txt", "TEXT", null, "Escalate to lead@bank.example.test. password: hunter2hunter2", null));
        var out = AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("SESSION", "Help agents answer card questions", docs, "gsk-test-not-real", true, "agent")));
        assertEquals(List.of(), out.issues());
        assertEquals(2, sent.size(), "one repair round");
        assertTrue(out.repaired());
        assertTrue(out.valid(), String.valueOf(out.issues()));
        assertEquals(2, out.agents().size());
        assertTrue(out.redactions() >= 2, "redactions=" + out.redactions() + " " + sent.get(0).path("messages").get(1).path("content").asText());
        String firstUser = sent.get(0).path("messages").get(1).path("content").asText();
        assertFalse(firstUser.contains("lead@bank"));
        assertFalse(firstUser.contains("hunter2"));
        assertFalse(firstUser.contains(SAVED_FLOW), "saved flows are sent by alias");
        assertTrue(firstUser.contains("\"alias\":\"F1\""));
        assertTrue(firstUser.contains("E2: POST /customers (createCustomer)"));
        assertFalse(sent.get(0).toString().contains("gsk-test-not-real"));
        String repair = sent.get(1).path("messages").get(3).path("content").asText();
        assertTrue(repair.contains("Numeric conditions"), repair);
    }

    @Test void consentKeysAndPermissionAreRequired() {
        var svc = service((uri, key, body) -> { throw new AssertionError("must not call the model"); });
        assertThrows(ApiException.class, () -> AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("SESSION", "x", List.of(), "gsk-test-not-real", false, "agent"))));
        assertThrows(ApiException.class, () -> AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("SESSION", "x", List.of(), " ", true, "agent"))));
        assertThrows(ApiException.class, () -> AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("OTHER", "x", List.of(), null, true, "agent"))));
        var reader = new AccessPrincipal(2L, "reader", "Reader", Set.of(), Set.of("datascope.read"));
        assertThrows(ApiException.class, () -> AccessContext.callAs(reader, null, () -> svc.propose(request("NONE", "x", openApi(), null, false, "api"))));
        assertThrows(ApiException.class, () -> AccessContext.callAs(reader, null, svc::modelOptions));
        assertEquals("NONE", AccessContext.callAs(DESIGNER, null, svc::modelOptions).get(0).id());
    }

    @Test void secretsInTheRequestAreRedactedBeforeTheModelSeesThem() {
        List<String> users = new ArrayList<>();
        var svc = service((uri, key, body) -> {
            users.add(json.readTree(body).path("messages").get(1).path("content").asText());
            String reply = json.createObjectNode().set("choices", json.createArrayNode().add(json.createObjectNode().put("finish_reason", "stop")
                    .set("message", json.createObjectNode().put("role", "assistant").put("content", "{\"kind\":\"AGENT\",\"agents\":[{\"key\":\"a\"}],\"steps\":[{\"type\":\"AGENT\",\"agent\":\"a\"}]}")))).toString();
            return new FlowEphemeralModelClient.Reply(200, reply.getBytes(StandardCharsets.UTF_8));
        });
        var out = AccessContext.callAs(DESIGNER, null, () -> svc.propose(request("SESSION", "Use api_key=abcd1234efgh5678 to call support@bank.example.test", List.of(), "gsk-test-not-real", true, "agent")));
        assertTrue(out.valid(), String.valueOf(out.issues()));
        assertFalse(users.get(0).contains("abcd1234efgh5678"));
        assertFalse(users.get(0).contains("support@"));
    }
}
