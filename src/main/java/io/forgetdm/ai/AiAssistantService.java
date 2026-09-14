package io.forgetdm.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Orchestrates the TDM assistant: builds a grounded system prompt, runs an OpenAI-style tool loop
 * for read-only tools, and — for any data-changing action — STOPS and returns a pending action for
 * the user to confirm in the UI (executed later via {@link #act}). Real data values are never sent
 * to the model; only metadata, schema and the assistant's own tool results.
 */
@Service
public class AiAssistantService {

    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)\\b(?:api[_ -]?key|client[_ -]?secret|password|passwd|access[_ -]?token|authorization)" +
                    "\\s*[:=]\\s*[\\\"']?[^\\s,;\\\"']{8,}");
    private static final Pattern EMAIL_VALUE = Pattern.compile(
            "(?i)(?<![a-z0-9._%+-])[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}(?![a-z0-9._%+-])");
    private static final Pattern SSN_VALUE = Pattern.compile("(?<!\\d)\\d{3}-\\d{2}-\\d{4}(?!\\d)");
    private static final Pattern CARD_VALUE = Pattern.compile("(?<!\\d)(?:\\d[ -]?){12,18}\\d(?!\\d)");
    private static final Pattern HIGH_ENTROPY_VALUE = Pattern.compile(
            "(?<![A-Za-z0-9+/=_-])[A-Za-z0-9+/=_-]{32,}(?![A-Za-z0-9+/=_-])");

    private final AiProperties props;
    private final LlmClient llm;
    private final AiTools tools;
    private final AuditService audit;
    private final TdmKnowledgeService knowledge;
    private final ObjectMapper json = new ObjectMapper();

    public AiAssistantService(AiProperties props, LlmClient llm, AiTools tools, AuditService audit,
                              TdmKnowledgeService knowledge) {
        this.props = props; this.llm = llm; this.tools = tools; this.audit = audit; this.knowledge = knowledge;
    }

    public Map<String, Object> status() {
        Map<String, AiProperties.Provider> eff = props.effectiveProviders();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, AiProperties.Provider> e : eff.entrySet()) {
            if (!e.getValue().configured()) continue;
            LlmClient.ModelRuntime runtime = llm.runtime(e.getValue());
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("id", e.getKey());
            p.put("label", e.getValue().getLabel());
            p.put("model", runtime.model());
            p.put("configuredModel", runtime.configuredModel());
            p.put("reachable", runtime.reachable());
            p.put("autoSelected", runtime.autoSelected());
            p.put("availableModels", runtime.availableModels());
            p.put("detail", runtime.detail());
            p.put("local", e.getValue().isLocal());   // on-prem endpoint — UI can badge "no data leaves your network"
            list.add(p);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", !list.isEmpty());
        out.put("providers", list);
        out.put("default", props.resolveDefaultId(eff));
        return out;
    }

    /** Safe, secret-free catalog for Requirement Studio's explicit AI choice. */
    public RequirementAiCatalog requirementAiOptions() {
        List<RequirementAiOption> options = new ArrayList<>();
        options.add(new RequirementAiOption("deterministic", "Deterministic compiler", "DETERMINISTIC",
                null, true, false, false,
                "No model is called and requirement content stays inside ForgeTDM"));
        Set<String> hostedAllowlist = normalizedRequirementHostedAllowlist();
        boolean hostedEnabled = props.getRequirements().isHostedEnabled();
        for (Map.Entry<String, AiProperties.Provider> entry : props.effectiveProviders().entrySet()) {
            String id = entry.getKey();
            AiProperties.Provider provider = entry.getValue();
            if (provider == null || !provider.configured()) continue;
            if (provider.isLocal()) {
                if (!literalPrivateEndpoint(provider.getBaseUrl())) continue;
                options.add(new RequirementAiOption(id, provider.getLabel(), "LOCAL", provider.getModel(),
                        true, false, false,
                        "Configured local/private model; availability is checked when analysis starts"));
                continue;
            }
            if (!hostedAllowlist.contains(normalizeProviderId(id)) || !hostedEndpointAllowed(provider.getBaseUrl())
                    || !hostedModelAllowed(id, provider.getModel())) continue;
            options.add(new RequirementAiOption(id, provider.getLabel(), "HOSTED", provider.getModel(),
                    hostedEnabled, true, true, hostedEnabled
                    ? "Requirement content is sent to the configured hosted provider only after explicit consent"
                    : "Hosted Requirement Studio AI is disabled by the server administrator"));
        }
        return new RequirementAiCatalog(hostedEnabled, List.copyOf(options));
    }

    /**
     * Resolve an exact Requirement Studio choice. Blank or "deterministic" is deliberately no-model;
     * every model-backed choice must name both the exact configured provider and exact configured model.
     */
    public Optional<RequirementModelSelection> requirementModelSelection(
            String providerId, String requestedModel, boolean hostedEgressApproved, String sourceType) {
        String exactId = providerId == null ? "" : providerId.trim();
        String exactModel = requestedModel == null ? "" : requestedModel.trim();
        if (exactId.isBlank() || "deterministic".equalsIgnoreCase(exactId)) {
            if (!exactModel.isBlank())
                throw ApiException.bad("A model cannot be supplied when deterministic analysis is selected");
            if (hostedEgressApproved)
                throw ApiException.bad("Hosted AI consent is only valid when an eligible hosted provider is selected");
            return Optional.empty();
        }

        AiProperties.Provider provider = props.effectiveProviders().get(exactId);
        if (provider == null)
            throw ApiException.bad("Requirement AI provider '" + exactId + "' is not configured or allowed");
        if (!provider.configured())
            throw ApiException.bad("Requirement AI provider '" + exactId + "' is missing its base URL, model, or API key");
        if (exactModel.isBlank() || provider.getModel() == null || !exactModel.equals(provider.getModel()))
            throw ApiException.bad("Requirement AI model must exactly match the configured model for provider '" + exactId + "'");

        if (provider.isLocal()) {
            if (!literalPrivateEndpoint(provider.getBaseUrl()))
                throw ApiException.bad("A provider marked local must use a literal loopback, RFC1918, or ULA endpoint");
            LlmClient.ModelRuntime runtime = llm.runtime(provider);
            if (!runtime.reachable() || runtime.autoSelected() || !exactModel.equals(runtime.model()))
                throw ApiException.bad("The exact configured local Requirement AI model is unavailable; no other provider was used");
            return Optional.of(new RequirementModelSelection(exactId, exactModel, "LOCAL", false));
        }

        if (!props.getRequirements().isHostedEnabled())
            throw ApiException.bad("Hosted Requirement Studio AI is disabled by the server administrator");
        if (!normalizedRequirementHostedAllowlist().contains(normalizeProviderId(exactId)))
            throw ApiException.bad("Hosted Requirement AI provider '" + exactId + "' is not allowlisted");
        if (!hostedEndpointAllowed(provider.getBaseUrl()))
            throw ApiException.bad("Hosted Requirement AI endpoint origin is not present in the server allowlist");
        if (!hostedModelAllowed(exactId, exactModel))
            throw ApiException.bad("Hosted Requirement AI provider/model pair is not present in the server allowlist");
        if (!"MANUAL".equalsIgnoreCase(sourceType))
            throw ApiException.bad("Hosted Requirement AI is allowed only for manually entered requirement snapshots");
        if (!hostedEgressApproved)
            throw ApiException.bad("Explicit hosted AI data-egress consent is required for this analysis");
        return Optional.of(new RequirementModelSelection(exactId, exactModel, "HOSTED", true));
    }

    /** Fail closed before hosted egress when obvious secret/PII/high-entropy values are present. */
    public void assertHostedRequirementContentSafe(String title, String content) {
        String candidate = String.valueOf(title) + "\n" + String.valueOf(content);
        if (SECRET_ASSIGNMENT.matcher(candidate).find() || EMAIL_VALUE.matcher(candidate).find()
                || SSN_VALUE.matcher(candidate).find() || CARD_VALUE.matcher(candidate).find()
                || containsHighEntropyValue(candidate)) {
            throw ApiException.bad("Hosted Requirement AI blocked apparent secret, PII, or high-entropy data; " +
                    "redact values or use deterministic/local analysis");
        }
    }

    public boolean isRequirementHostedProvider(String providerId) {
        if (providerId == null || providerId.isBlank() || "deterministic".equalsIgnoreCase(providerId)) return false;
        AiProperties.Provider provider = props.effectiveProviders().get(providerId.trim());
        return provider != null && !provider.isLocal();
    }

    /** Strict-schema completion for a selection already admitted through the Requirement Studio policy. */
    public String completeStructuredRequirement(String system, String user, String providerId,
                                                String requestedModel, boolean hostedEgressApproved,
                                                String sourceType, JsonNode schema) {
        return completeStructuredRequirementWithDiagnostics(system, user, providerId, requestedModel,
                hostedEgressApproved, sourceType, schema).content();
    }

    /** Requirement-only completion with sanitized provider diagnostics for durable stage evidence. */
    public StructuredRequirementCompletion completeStructuredRequirementWithDiagnostics(
            String system, String user, String providerId, String requestedModel,
            boolean hostedEgressApproved, String sourceType, JsonNode schema) {
        RequirementModelSelection selection = requirementModelSelection(providerId, requestedModel,
                hostedEgressApproved, sourceType).orElseThrow(() ->
                ApiException.bad("A model-backed Requirement AI option must be selected"));
        if ("HOSTED".equals(selection.mode())) assertHostedRequirementContentSafe("", user);
        AiProperties.Provider provider = props.effectiveProviders().get(selection.providerId());
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", user));
        if ("HOSTED".equals(selection.mode())
                && "groq".equalsIgnoreCase(selection.providerId())
                && selection.modelName().toLowerCase(Locale.ROOT).startsWith("openai/gpt-oss-")) {
            LlmClient.StructuredCompletion completion = llm.groqStructuredCompletion(
                    provider, selection.modelName(), messages, schema);
            return new StructuredRequirementCompletion(completion.content(), completion.diagnostic());
        }
        JsonNode msg = llm.chat(provider, selection.modelName(), messages, null, schema);
        return new StructuredRequirementCompletion(msg.path("content").asText(""),
                new LlmClient.CompletionDiagnostic("COMPLETED", null, null,
                        null, null, null));
    }

    public record RequirementAiOption(String id, String label, String mode, String model,
                                      boolean selectable, boolean consentRequired,
                                      boolean sendsRequirementContentOffPlatform, String detail) {}
    public record RequirementAiCatalog(boolean hostedEgressEnabled, List<RequirementAiOption> options) {}
    public record StructuredRequirementCompletion(String content,
                                                  LlmClient.CompletionDiagnostic diagnostic) {}
    public record RequirementModelSelection(String providerId, String modelName, String mode,
                                            boolean hostedEgressApproved) {}

    private AiProperties.Provider resolveProvider(String id) {
        Map<String, AiProperties.Provider> eff = props.effectiveProviders();
        if (id != null && !id.isBlank()) {
            AiProperties.Provider p = eff.get(id);
            if (p != null && p.configured()) return p;
        }
        String def = props.resolveDefaultId(eff);
        AiProperties.Provider p = def == null ? null : eff.get(def);
        return (p != null && p.configured()) ? p : null;
    }

    /** Plain LLM completion (no tools) — used by the provisioning agent to draft a plan. */
    public String complete(String system, String user, String providerId, String model) {
        return complete(system, user, providerId, model, false);
    }

    public String complete(String system, String user, String providerId, String model, boolean jsonMode) {
        AiProperties.Provider provider = resolveProvider(providerId);
        if (provider == null) throw ApiException.bad("No AI provider is configured. See AI_COPILOT_SETUP.txt.");
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", user));
        JsonNode msg = llm.chat(provider, model, messages, null, jsonMode);
        return msg.path("content").asText("");
    }

    public String completeStructured(String system, String user, String providerId, String model, JsonNode schema) {
        AiProperties.Provider provider = resolveProvider(providerId);
        if (provider == null) throw ApiException.bad("No private AI provider is configured. See AI_COPILOT_SETUP.txt.");
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", user));
        JsonNode msg = llm.chat(provider, model, messages, null, schema);
        return msg.path("content").asText("");
    }

    /**
     * Exact, local-only model selection for sensitive requirement snapshots. Unlike the general
     * assistant resolver this method never falls back from an unknown client-supplied provider id
     * and never accepts an arbitrary model override.
     */
    public Optional<PrivateModelSelection> privateModelSelection(String providerId, String requestedModel) {
        Map<String, AiProperties.Provider> providers = props.effectiveProviders();
        String exactId = providerId == null || providerId.isBlank()
                ? props.resolveDefaultId(providers) : providerId.trim();
        if (exactId == null) return Optional.empty();
        AiProperties.Provider provider = providers.get(exactId);
        if (provider == null || !provider.configured() || !provider.isLocal()
                || !literalPrivateEndpoint(provider.getBaseUrl())) return Optional.empty();
        LlmClient.ModelRuntime runtime = llm.runtime(provider);
        if (!runtime.reachable() || runtime.autoSelected() || runtime.model() == null || runtime.model().isBlank()
                || !runtime.model().equals(provider.getModel())) return Optional.empty();
        if (requestedModel != null && !requestedModel.isBlank()
                && !requestedModel.trim().equals(runtime.model())) return Optional.empty();
        return Optional.of(new PrivateModelSelection(exactId, runtime.model()));
    }

    public String completeStructuredPrivate(String system, String user, String providerId,
                                            String requestedModel, JsonNode schema) {
        PrivateModelSelection selection = privateModelSelection(providerId, requestedModel)
                .orElseThrow(() -> ApiException.bad(
                        "The selected private model is unavailable; requirement content was not sent to another provider"));
        AiProperties.Provider provider = props.effectiveProviders().get(selection.providerId());
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", user));
        JsonNode msg = llm.chat(provider, selection.modelName(), messages, null, schema);
        return msg.path("content").asText("");
    }

    public record PrivateModelSelection(String providerId, String modelName) {}

    /** Requirement snapshots only use literal loopback/RFC1918/ULA endpoints; no DNS is resolved here. */
    private static boolean literalPrivateEndpoint(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            if (!Set.of("http", "https").contains(String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT))
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return false;
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(host)) return true;
            String ipv6 = host.replace("[", "").replace("]", "");
            if (ipv6.contains(":") && ipv6.matches("[0-9a-f:]+")
                    && ("::1".equals(ipv6) || ipv6.startsWith("fc") || ipv6.startsWith("fd"))) return true;
            if (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
            String[] parts = host.split("\\.");
            int a = Integer.parseInt(parts[0]); int b = Integer.parseInt(parts[1]);
            for (String part : parts) if (Integer.parseInt(part) > 255) return false;
            return a == 10 || a == 127 || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && b == 168);
        } catch (Exception ignored) { return false; }
    }

    private Set<String> normalizedRequirementHostedAllowlist() {
        Set<String> result = new LinkedHashSet<>();
        for (String value : props.getRequirements().getHostedProviderAllowlist()) {
            String normalized = normalizeProviderId(value);
            if (!normalized.isBlank()) result.add(normalized);
        }
        return Set.copyOf(result);
    }

    private Set<String> normalizedRequirementHostedOriginAllowlist() {
        Set<String> result = new LinkedHashSet<>();
        for (String value : props.getRequirements().getHostedOriginAllowlist()) {
            String origin = configuredOrigin(value, true);
            if (origin != null) result.add(origin);
        }
        return Set.copyOf(result);
    }

    private boolean hostedModelAllowed(String providerId, String model) {
        if (model == null || model.isBlank()) return false;
        String requested = normalizeProviderId(providerId) + ":" + model.trim();
        return props.getRequirements().getHostedModelAllowlist().stream()
                .filter(Objects::nonNull).map(String::trim).anyMatch(requested::equals);
    }

    private static String normalizeProviderId(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private boolean hostedEndpointAllowed(String rawUrl) {
        String origin = configuredOrigin(rawUrl, false);
        return origin != null && normalizedRequirementHostedOriginAllowlist().contains(origin);
    }

    private static String configuredOrigin(String rawUrl, boolean requireOriginOnly) {
        try {
            URI uri = URI.create(rawUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return null;
            String path = uri.getPath();
            if (requireOriginOnly && path != null && !path.isBlank() && !"/".equals(path)) return null;
            int port = uri.getPort();
            return "https://" + uri.getHost().toLowerCase(Locale.ROOT) + (port < 0 || port == 443 ? "" : ":" + port);
        } catch (Exception ignored) { return null; }
    }

    private static boolean containsHighEntropyValue(String value) {
        var matcher = HIGH_ENTROPY_VALUE.matcher(value);
        while (matcher.find()) {
            String token = matcher.group();
            boolean letter = token.chars().anyMatch(Character::isLetter);
            boolean digit = token.chars().anyMatch(Character::isDigit);
            if (letter && digit) return true;
        }
        return false;
    }

    /** Whether any AI provider is configured (the agent needs one). */
    public boolean ready() { return !props.effectiveProviders().isEmpty() && resolveProvider(null) != null; }

    /** Provider-aware readiness; private runtimes must also be reachable to avoid blocking compilation. */
    public boolean ready(String providerId) {
        AiProperties.Provider provider = resolveProvider(providerId);
        return provider != null && (!provider.isLocal() || llm.runtime(provider).reachable());
    }

    /** True if the given (or default) provider is a local/on-prem endpoint — callers can run leaner on slow CPU models. */
    public boolean isLocalProvider(String providerId) {
        AiProperties.Provider p = resolveProvider(providerId);
        return p != null && p.isLocal();
    }

    // ------------------------------------------------------------------ chat

    public Map<String, Object> chat(JsonNode history, String providerId, String model) {
        AiProperties.Provider provider = resolveProvider(providerId);
        if (provider == null) return message(
                "No AI provider is reachable yet. For a fully on-prem setup, run a local model with Ollama "
                + "(`ollama serve` + `ollama pull llama3.1`) and pick **Local · Ollama** — nothing leaves your network. "
                + "Or configure OpenAI/Groq. See AI_COPILOT_SETUP.txt.");

        // Lean mode for local/CPU models: smaller prompt (trimmed grounding + a focused tool subset) and fewer
        // tool-loop hops, so a slow on-prem model responds in a fraction of the time.
        boolean lean = provider.isLocal() && props.isLeanLocalPrompt();
        List<Object> messages = baseMessages(history, lean);
        // TDM Advisor (RAG): retrieve curated playbook guidance for the user's scenario and inject it right after
        // the system prompt, so the assistant advises from vetted best practice, not just general knowledge.
        Map<String, Object> advisor = advisorSystemMessage(history, lean);
        if (advisor != null) messages.add(1, advisor);
        List<Object> toolSpecs = tools.specs(lean);
        int maxHops = lean ? Math.min(2, props.getMaxToolHops()) : props.getMaxToolHops();

        for (int hop = 0; hop < maxHops; hop++) {
            JsonNode msg = llm.chat(provider, model, messages, toolSpecs);
            JsonNode calls = msg.path("tool_calls");

            if (!calls.isArray() || calls.isEmpty())
                return message(msg.path("content").asText(""));

            // If the model wants any data-changing action, stop and ask the user to confirm.
            for (JsonNode call : calls) {
                String name = call.path("function").path("name").asText("");
                if (tools.requiresConfirmation(name)) {
                    JsonNode args = parseArgs(call);
                    String summary = msg.path("content").asText("");
                    if (summary.isBlank()) summary = "I'd like to run **" + name + "**. Confirm to proceed.";
                    audit.log("system", "AI_ACTION_PROPOSED", name + " " + args);
                    return pending(name, args, summary);
                }
            }

            // All read-only: echo the assistant tool-call message, then append each tool result.
            messages.add(json.convertValue(msg, Map.class));
            for (JsonNode call : calls) {
                String id = call.path("id").asText("");
                String name = call.path("function").path("name").asText("");
                String result;
                try { result = tools.execute(name, parseArgs(call)); }
                catch (Exception e) { result = "{\"error\":" + str(e.getMessage()) + "}"; }
                Map<String, Object> toolMsg = new LinkedHashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", id);
                toolMsg.put("content", clip(result, 3000));
                messages.add(toolMsg);
            }
        }
        return message("I gathered some information but reached the tool-call limit before finishing. "
                + "Could you narrow the request a little?");
    }

    // ------------------------------------------------------------------ confirmed action

    public Map<String, Object> act(String name, JsonNode args, JsonNode history, String providerId, String model) {
        return act(name, args, history, providerId, model, true);
    }

    /** @param summarize when false, return the raw tool result without a second LLM call (faster — used by the agent). */
    public Map<String, Object> act(String name, JsonNode args, JsonNode history, String providerId, String model, boolean summarize) {
        if (!tools.exists(name) || !tools.requiresConfirmation(name))
            return message("That action isn't available.");
        String result;
        try {
            result = tools.execute(name, args);
            audit.log("system", "AI_ACTION_EXECUTED", name + " " + args);
        } catch (Exception e) {
            audit.log("system", "AI_ACTION_FAILED", name + ": " + e.getMessage());
            return message("The action **" + name + "** failed: " + e.getMessage());
        }
        AiProperties.Provider provider = resolveProvider(providerId);
        if (!summarize || provider == null)
            return message("Done. Result: " + clip(result, 1500));

        // Ask the model to summarize the outcome in plain language.
        List<Object> messages = baseMessages(history, provider.isLocal() && props.isLeanLocalPrompt());
        Map<String, Object> note = new LinkedHashMap<>();
        note.put("role", "user");
        note.put("content", "The action '" + name + "' was just executed on the user's behalf. Raw result:\n"
                + clip(result, 4000) + "\n\nConfirm to the user in one short paragraph what happened and any next step.");
        messages.add(note);
        JsonNode msg = llm.chat(provider, model, messages, null);
        return message(msg.path("content").asText("Done."));
    }

    // ------------------------------------------------------------------ prompt + helpers

    /** Retrieve the most relevant TDM playbook entries for the latest user turn, as a system message (or null). */
    private Map<String, Object> advisorSystemMessage(JsonNode history, boolean lean) {
        String q = latestUserText(history);
        if (q == null || q.isBlank() || knowledge == null) return null;
        List<TdmKnowledgeService.Entry> hits = knowledge.search(q, lean ? 2 : 3);
        if (hits.isEmpty()) return null;
        int cap = lean ? 450 : 750;
        StringBuilder sb = new StringBuilder("RELEVANT TDM PLAYBOOK (authoritative ForgeTDM best-practice — base your "
                + "advice on this and name the specific ForgeTDM feature/tool to use):\n");
        for (TdmKnowledgeService.Entry e : hits)
            sb.append("• ").append(e.title()).append(" — ").append(clip(e.body(), cap)).append("\n");
        return Map.of("role", "system", "content", sb.toString());
    }

    private static String latestUserText(JsonNode history) {
        if (history == null || !history.isArray()) return null;
        String last = null;
        for (JsonNode m : history) if ("user".equals(m.path("role").asText(""))) last = m.path("content").asText("");
        return last;
    }

    private List<Object> baseMessages(JsonNode history, boolean lean) {
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt(lean)));
        if (history != null && history.isArray()) {
            for (JsonNode m : history) {
                String role = m.path("role").asText("user");
                if (!role.equals("user") && !role.equals("assistant")) role = "user";
                messages.add(Map.of("role", role, "content", m.path("content").asText("")));
            }
        }
        return messages;
    }

    private String systemPrompt(boolean lean) {
        if (lean) return leanSystemPrompt();
        StringBuilder sb = new StringBuilder();
        sb.append("You are ForgeTDM Copilot, an assistant inside ForgeTDM, an enterprise Test Data Management platform. ")
          .append("ForgeTDM covers the TDM lifecycle: PII discovery & classification, deterministic masking, subsetting with referential integrity, ")
          .append("synthetic data generation, data virtualization/snapshots, mainframe copybook masking, validation, and provisioning jobs.\n\n")
          .append("For greetings, small talk, or general questions you can answer from your own knowledge, REPLY DIRECTLY and do NOT call any tool. ")
          .append("Only call a tool when you genuinely need live data from this ForgeTDM instance (e.g. the user asks what data sources exist). ")
          .append("HOW YOU HELP: answer TDM questions, explain features, and help users run real work by calling the provided tools. ")
          .append("Read-only tools run automatically. Any data-changing action (run_discovery, generate_policy, submit_job, generate_synthetic, run_datascope_job) ")
          .append("will be shown to the user for explicit confirmation before it runs — so when a task needs one, call the action tool with complete arguments and clearly explain what it will do.\n\n")
          .append("GUARDRAILS: never ask for or output real sensitive values (PII). Work only with metadata, schema, IDs and tool results. ")
          .append("Prefer calling read tools (e.g. list_data_sources, list_columns, get_discovery_results, get_pii_coverage) to discover real IDs before proposing an action — never invent IDs. ")
          .append("Be concise and concrete. When proposing a masking policy or job, briefly justify your choices. ")
          .append("For 'what should I do for X' scenario questions, follow the RELEVANT TDM PLAYBOOK guidance (provided as a system note, or call search_tdm_knowledge) and name the specific ForgeTDM feature to use.\n\n");
        // RAG grounding: inject a compact, live snapshot of THIS instance's catalog (metadata only — no row data),
        // so the model answers from current state and uses real ids/names without a tool round-trip for the basics.
        sb.append("CURRENT FORGETDM STATE (live snapshot — metadata only, IDs are real, use them; call tools for detail):\n");
        sb.append("• Data sources: ").append(safeTool("list_data_sources", 1400)).append("\n");
        sb.append("• Masking policies: ").append(safeTool("list_policies", 700)).append("\n");
        sb.append("• DataScope access definitions: ").append(safeTool("list_datasets", 700)).append("\n");
        sb.append("• Masking functions available: ").append(safeTool("list_mask_functions", 700)).append("\n");
        sb.append("• Reference value lists: ").append(safeTool("list_value_lists", 500)).append("\n");
        sb.append("• Saved DataScope jobs: ").append(safeTool("list_datascope_jobs", 700)).append("\n");
        sb.append("\nIf the snapshot above is empty for something the user asks about, say so or call the matching tool.\n");
        return sb.toString();
    }

    /** Compact system prompt for slow local models: keeps the essential guardrails, trims the grounding to the
     *  smallest useful snapshot. Sent on every hop, so every character saved speeds a CPU model up. */
    private String leanSystemPrompt() {
        StringBuilder sb = new StringBuilder();
        sb.append("You are ForgeTDM Copilot inside ForgeTDM (Test Data Management: PII discovery, masking, subsetting, ")
          .append("synthetic data, provisioning). Answer TDM questions directly; call a tool only when you need live data. ")
          .append("Read tools run automatically; data-changing actions (run_discovery, generate_policy, submit_job) are ")
          .append("confirmed by the user first. Never output real PII — use only metadata/IDs from tools; never invent IDs. Be brief. ")
          .append("For scenario 'what should I do' questions, follow any RELEVANT TDM PLAYBOOK note (or call search_tdm_knowledge) and name the ForgeTDM feature.\n\n");
        sb.append("Data sources: ").append(safeTool("list_data_sources", 500)).append("\n");
        sb.append("Policies: ").append(safeTool("list_policies", 300)).append("\n");
        return sb.toString();
    }

    private String safeTool(String name, int cap) {
        try { return clip(tools.execute(name, json.createObjectNode()), cap); }
        catch (Exception e) { return "(unavailable)"; }
    }

    private Map<String, Object> message(String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "message");
        m.put("content", content == null ? "" : content);
        return m;
    }

    private Map<String, Object> pending(String name, JsonNode args, String summary) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "action");
        m.put("name", name);
        m.put("arguments", args);
        m.put("summary", summary);
        return m;
    }

    private JsonNode parseArgs(JsonNode call) {
        String raw = call.path("function").path("arguments").asText("");
        if (raw == null || raw.isBlank()) return json.createObjectNode();
        try { return json.readTree(raw); } catch (Exception e) { return json.createObjectNode(); }
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…(truncated)" : s;
    }
    private String str(String s) { try { return json.writeValueAsString(s == null ? "" : s); } catch (Exception e) { return "\"\""; } }
}
