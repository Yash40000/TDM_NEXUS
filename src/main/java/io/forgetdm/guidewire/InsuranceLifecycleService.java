package io.forgetdm.guidewire;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.forgetdm.guidewire.InsuranceLifecycleEngine.Run;

/** Persists application-simulation evidence only in the isolated fictional insurance file. */
@Service
public class InsuranceLifecycleService {
    private final GuidewireDemoDatabase database;
    private final ObjectMapper json;

    public InsuranceLifecycleService(GuidewireDemoDatabase database, ObjectMapper json) {
        this.database = database;
        this.json = json;
    }

    public Map<String, Object> catalog() {
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("annualPowerUnitFee", InsuranceLifecycleEngine.annualPowerUnitFee());
        rules.put("term", "2026-01-01 to 2027-01-01; renewed term begins 2027-01-01");
        rules.put("proration", "Calendar days remaining / calendar days in the effective term; round half up to cents");
        rules.put("status", "Fictional illustrative rules; not carrier or Guidewire rating logic");
        Map<String, List<String>> followUps = new LinkedHashMap<>();
        for (var scenario : InsuranceLifecycleEngine.scenarios()) {
            List<String> next = InsuranceLifecycleEngine.followUps(scenario.code());
            if (!next.isEmpty()) followUps.put(scenario.code(), next);
        }
        return Map.of("installed", database.lifecycleInstalled(), "rules", rules,
                "scenarios", InsuranceLifecycleEngine.scenarios(), "followUps", followUps);
    }

    public Map<String, Object> install() {
        database.install();
        return Map.of("installed", database.lifecycleInstalled(), "scenarioCount", InsuranceLifecycleEngine.scenarios().size());
    }

    public Run prepare(String scenarioCode) {
        requireInstalled();
        Run prepared = InsuranceLifecycleEngine.prepare(scenarioCode);
        save(prepared);
        return prepared;
    }

    public Run continueFrom(String priorRunId, String scenarioCode) {
        requireInstalled();
        Run prepared = InsuranceLifecycleEngine.continueFrom(run(priorRunId), scenarioCode);
        save(prepared);
        return prepared;
    }

    private void save(Run prepared) {
        database.jdbc().update("INSERT INTO guidewire_lifecycle_run(id,scenario_code,status,created_at,run_json) VALUES (?,?,?,?,?)",
                prepared.id(), prepared.scenarioCode(), prepared.status(),
                Timestamp.from(Instant.parse(prepared.createdAt())), write(prepared));
    }

    public synchronized Run execute(String id) {
        requireInstalled();
        Run previous = run(id);
        if (!"PREPARED".equals(previous.status())) return previous;
        Run completed = InsuranceLifecycleEngine.execute(previous);
        int changed = database.jdbc().update("UPDATE guidewire_lifecycle_run SET status=?, executed_at=?, run_json=? WHERE id=? AND status='PREPARED'",
                completed.status(), Timestamp.from(Instant.parse(completed.executedAt())), write(completed), id);
        return changed == 1 ? completed : run(id);
    }

    public Run run(String id) {
        requireInstalled();
        if (id == null || !id.matches("[0-9a-fA-F-]{36}")) throw ApiException.bad("Choose a valid demo run ID");
        try {
            String value = database.jdbc().queryForObject("SELECT run_json FROM guidewire_lifecycle_run WHERE id=?",
                    String.class, id);
            return read(value);
        } catch (EmptyResultDataAccessException missing) {
            throw ApiException.notFound("Fictional lifecycle run not found");
        }
    }

    public List<Map<String, Object>> history() {
        requireInstalled();
        return database.jdbc().query("SELECT id,scenario_code,status,created_at,executed_at FROM guidewire_lifecycle_run ORDER BY created_at DESC LIMIT 30",
                (row, index) -> Map.<String, Object>of("id", row.getString("id"),
                        "scenarioCode", row.getString("scenario_code"), "status", row.getString("status"),
                        "createdAt", row.getTimestamp("created_at").toInstant().toString()));
    }

    public Map<String, Object> runCatalog() {
        requireInstalled();
        List<Map<String, Object>> outcomes = new ArrayList<>();
        for (var scenario : InsuranceLifecycleEngine.scenarios()) {
            Run prepared = prepare(scenario.code());
            Run executed = execute(prepared.id());
            outcomes.add(Map.of("code", scenario.code(), "runId", executed.id(), "status", executed.status(),
                    "checks", executed.checks().size()));
        }
        long passed = outcomes.stream().filter(row -> "COMPLETED".equals(row.get("status"))).count();
        return Map.of("total", outcomes.size(), "passed", passed, "failed", outcomes.size() - passed,
                "runs", outcomes);
    }

    private void requireInstalled() {
        if (!database.lifecycleInstalled())
            throw ApiException.conflict("Install the isolated fictional insurance lifecycle demo first");
    }
    private String write(Run value) {
        try { return json.writeValueAsString(value); }
        catch (Exception error) { throw ApiException.conflict("Could not save fictional transaction evidence"); }
    }
    private Run read(String value) {
        try { return json.readValue(value, Run.class); }
        catch (Exception error) { throw ApiException.conflict("Fictional transaction evidence could not be read"); }
    }
}
