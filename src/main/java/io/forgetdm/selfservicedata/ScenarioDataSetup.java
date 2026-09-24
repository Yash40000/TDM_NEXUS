package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Opt-in bridge to existing immutable, governed API-flow executions. Never bypasses flow approvals. */
@Service
public class ScenarioDataSetup {
    private final FlowStudioService flows;
    private final ScenarioDataService data;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public ScenarioDataSetup(FlowStudioService flows, ScenarioDataService data, JdbcTemplate jdbc, ObjectMapper json) {
        this.flows = flows; this.data = data; this.jdbc = jdbc; this.json = json;
    }
    public List<Map<String, Object>> options() {
        return flows.list().stream().filter(f -> "PUBLISHED".equals(f.get("status")) && !"AGENT".equals(f.get("kind")))
                .map(f -> {
                    List<String> inputs = new ArrayList<>();
                    ((JsonNode) f.get("definition")).path("inputs").fields().forEachRemaining(e -> { if (e.getValue().isArray()) inputs.add(e.getKey()); });
                    return Map.<String, Object>of("id", f.get("id"), "name", f.get("name"), "version", f.get("version"), "recordInputs", inputs);
                }).filter(f -> !((List<?>)f.get("recordInputs")).isEmpty()).toList();
    }
    public Map<String, Object> prepare(String specId, String runId, boolean confirmed) {
        if (!confirmed) throw ApiException.bad("Explicitly confirm application setup; it may create records through the selected API flow");
        requireRun();
        var spec = data.get(specId);
        JsonNode binding = spec.plan().path("setup");
        if (binding.isMissingNode()) throw ApiException.bad("Save and review an API-flow setup binding first");
        var existing = mapped(runId);
        if (!existing.isEmpty()) { data.receipt(specId, runId); return flows.getRun(existing.get(0)); }
        ObjectNode receipt = data.receipt(specId, runId);
        String flowId = binding.path("flowId").asText(), input = binding.path("inputName").asText();
        var flow = flows.get(flowId);
        if (!"PUBLISHED".equals(flow.get("status")) || ((Number)flow.get("version")).intValue() != binding.path("version").asInt()
                || !Objects.equals(flow.get("version"), flow.get("publishedVersion"))) throw ApiException.conflict("The setup flow changed or is unpublished; review a new data specification");
        if ("AGENT".equals(flow.get("kind")) || !((JsonNode)flow.get("definition")).path("inputs").path(input).isArray()) throw ApiException.bad("Choose an API flow with a declared array input for generated records");
        ObjectNode inputs = json.createObjectNode(); inputs.set(input, receipt.path("data"));
        if (inputs.toString().length() > 20000) throw ApiException.bad("Generated data exceeds the API-flow input limit (20 KB). Use a smaller saved record count");
        var run = flows.requestRun(flowId, new FlowStudioService.RunRequest(1, inputs, "data_setup_" + runId));
        String child = String.valueOf(run.get("id"));
        if (((Number)run.get("flowVersion")).intValue() != binding.path("version").asInt()) {
            flows.cancel(child); throw ApiException.conflict("Setup flow version changed while requesting execution; nothing was launched");
        }
        try { jdbc.update("INSERT INTO scenario_data_setup(data_run_id,flow_run_id,owner_user_id,created_at) VALUES(?,?,?,?)", runId, child, owner(), Timestamp.from(Instant.now())); }
        catch (DuplicateKeyException raced) { return flows.getRun(mapped(runId).get(0)); }
        return run;
    }
    public Map<String, Object> status(String specId, String runId) {
        data.receipt(specId, runId);
        var ids = mapped(runId);
        if (ids.isEmpty()) throw ApiException.notFound("No setup request for this data run");
        return flows.getRun(ids.get(0));
    }
    public Map<String, Object> launch(String specId, String runId, boolean confirmed) {
        if (!confirmed) throw ApiException.bad("Confirm launch of the selected application setup");
        requireRun();
        var run = status(specId, runId);
        return flows.launch(String.valueOf(run.get("id"))); // Existing approval, allowlist, bounded execution and uncertain-outcome protection.
    }
    private List<String> mapped(String id) { return jdbc.query("SELECT flow_run_id FROM scenario_data_setup WHERE data_run_id=? AND owner_user_id=?", (rs, n) -> rs.getString(1), id, owner()); }
    private Long owner() { return AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required")).userId(); }
    private void requireRun() { if (!AccessContext.current().map(p -> p.hasPermission("provision.run")).orElse(false)) throw ApiException.forbidden("provision.run required"); }
}
