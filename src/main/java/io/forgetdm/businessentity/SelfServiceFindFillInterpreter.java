package io.forgetdm.businessentity;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import io.forgetdm.apiflow.FlowEphemeralModelClient;
import io.forgetdm.apiflow.FlowSessionCredentials;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Model suggestions are limited to visible architecture IDs and reviewed business fields. No search or write is launched. */
@Service
public class SelfServiceFindFillInterpreter {
    public record Request(String requirement, Long entityId, String providerId, String modelId,
                          @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String apiKey,
                          boolean hostedConsent) {
        @Override public String toString() { return "Request[requirement and credentials redacted]"; }
    }
    public record Suggestion(Long entityId, Integer count, List<EntityParameterIndexService.Condition> conditions,
                             Map<Long, Integer> minimumMatchingRows, List<String> unresolved,
                             String explanation) {}

    private final EntityArchitectureService architectures;
    private final EntityParameterIndexService parameters;
    private final FlowEphemeralModelClient model;
    private final ObjectMapper json;
    private final AuditService audit;

    public SelfServiceFindFillInterpreter(EntityArchitectureService architectures,
            EntityParameterIndexService parameters, FlowEphemeralModelClient model, ObjectMapper json,
            AuditService audit) {
        this.architectures = architectures; this.parameters = parameters; this.model = model; this.json = json;
        this.audit = audit;
    }

    public Suggestion suggest(Request request) {
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Sign in first"));
        if (!actor.hasPermission("assistant.use") || !actor.hasPermission("datascope.read"))
            throw ApiException.forbidden("AI search assistance requires assistant and data-read permissions");
        if (request == null || request.requirement() == null || request.requirement().trim().length() < 12
                || request.requirement().length() > 3000 || request.apiKey() == null || request.apiKey().isBlank())
            throw ApiException.bad("Describe the test data in 12 to 3000 characters and enter a session API key");
        if (!request.hostedConsent()) throw ApiException.bad("Confirm hosted AI metadata sharing before interpreting this requirement");
        FlowEphemeralModelClient.validateSelection(request.providerId(), request.modelId());
        model.assertSafeContent(request.requirement());

        var visible = architectures.listArchitectures().stream()
                .filter(item -> "PUBLISHED".equalsIgnoreCase(item.status()))
                .filter(item -> request.entityId() == null || Objects.equals(request.entityId(), item.entityId()))
                .limit(25).toList();
        if (visible.isEmpty()) throw ApiException.bad("Choose a visible published Entity Architecture first");
        var choices = new ArrayList<Map<String, Object>>();
        for (var architecture : visible) {
            try {
                var fields = parameters.reviewedFields(architecture.entityId());
                choices.add(Map.of("entityId", architecture.entityId(), "name", Objects.toString(architecture.name(), ""),
                        "fields", fields.stream().map(field -> Map.of("memberId", field.memberId(),
                                "column", field.column(), "label", Objects.toString(field.label(), ""))).toList()));
            } catch (ApiException unsafe) {
                if (request.entityId() != null) throw unsafe;
                // Other architectures with unreviewed or changed classification are not candidates.
            }
        }
        if (choices.isEmpty()) throw ApiException.bad("No visible architecture has reviewed searchable fields");
        var messages = json.createArrayNode();
        messages.addObject().put("role", "system").put("content", "Interpret a QA test-data request using only the supplied published architectures and reviewed non-PII fields. "
                + "Return one JSON object with entityId, count, conditions, minimumMatchingRows, unresolved, explanation. "
                + "Each condition has memberId, column, operator EQ or NE, and value as a string. "
                + "Only use identifiers supplied in the input. Never invent a field, value, count, source, or target. "
                + "If a requested condition lacks a reviewed field or an exact value, put it in unresolved and omit that condition. "
                + "If count is unknown use null. A related-row count belongs in minimumMatchingRows keyed by memberId. "
                + "Do not produce SQL, code, credentials or row data. A human must review every suggestion before search.");
        messages.addObject().put("role", "user").put("content", json.valueToTree(Map.of(
                "requirement", request.requirement(), "architectures", choices)).toString());
        try (var keys = new FlowSessionCredentials(Map.of("interpreter", request.apiKey()))) {
            JsonNode reply = model.completeDesign(request.providerId(), request.modelId(), messages, keys, "interpreter");
            String content = reply.path("content").asText();
            keys.assertNoSecrets(content);
            model.assertSafeContent(content);
            JsonNode proposal = json.copy().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(content);
            if (!proposal.isObject()) throw ApiException.bad("AI did not return a reviewable request");
            Long chosen = proposal.path("entityId").isIntegralNumber() ? proposal.path("entityId").longValue() : null;
            if (chosen == null || choices.stream().noneMatch(item -> Objects.equals(item.get("entityId"), chosen)))
                throw ApiException.bad("AI did not choose a visible published architecture");
            var allowed = parameters.reviewedFields(chosen);
            Integer count = proposal.path("count").isIntegralNumber() ? proposal.path("count").intValue() : null;
            if (count != null && (count < 1 || count > 1000)) throw ApiException.bad("AI proposed a count outside 1 to 1000");
            var raw = proposal.path("conditions");
            if (!raw.isArray() || raw.size() > 30) throw ApiException.bad("AI proposed invalid business conditions");
            List<EntityParameterIndexService.Condition> conditions = new ArrayList<>();
            for (JsonNode condition : raw) {
                long member = condition.path("memberId").asLong(-1);
                String column = condition.path("column").asText("");
                String operator = condition.path("operator").asText("");
                String value = condition.path("value").asText("");
                if (!Set.of("EQ", "NE").contains(operator) || value.isBlank() || value.length() > 200
                        || allowed.stream().noneMatch(field -> Objects.equals(field.memberId(), member)
                        && field.column().equalsIgnoreCase(column)))
                    throw ApiException.bad("AI suggested an unreviewed field or unsupported condition");
                conditions.add(new EntityParameterIndexService.Condition(member, column, operator, value));
            }
            var minima = new java.util.LinkedHashMap<Long, Integer>();
            JsonNode rawMinima = proposal.path("minimumMatchingRows");
            if (rawMinima.isObject()) rawMinima.fields().forEachRemaining(entry -> {
                try {
                    long member = Long.parseLong(entry.getKey());
                    int minimum = entry.getValue().intValue();
                    if (!entry.getValue().isIntegralNumber() || minimum < 1 || minimum > 500
                            || conditions.stream().noneMatch(condition -> Objects.equals(condition.memberId(), member)))
                        throw ApiException.bad("AI proposed an invalid related-record minimum");
                    minima.put(member, minimum);
                } catch (NumberFormatException error) { throw ApiException.bad("AI proposed an invalid member ID"); }
            });
            List<String> unresolved = new ArrayList<>();
            JsonNode rawUnresolved = proposal.path("unresolved");
            if (rawUnresolved.isArray()) for (JsonNode item : rawUnresolved) {
                if (unresolved.size() >= 20) break;
                String text = item.asText("");
                if (!text.isBlank()) unresolved.add(text.substring(0, Math.min(text.length(), 300)));
            }
            audit.log(actor.username(), "SELF_SERVICE_QA_INTERPRETATION",
                    "entity=" + chosen + " conditions=" + conditions.size() + " unresolved=" + unresolved.size());
            return new Suggestion(chosen, count, List.copyOf(conditions), Map.copyOf(minima),
                    List.copyOf(unresolved), proposal.path("explanation").asText("").substring(
                    0, Math.min(600, proposal.path("explanation").asText("").length())));
        } catch (ApiException error) { throw error; }
        catch (Exception error) { throw ApiException.bad("AI request interpretation failed validation. Review the criteria manually"); }
    }
}
