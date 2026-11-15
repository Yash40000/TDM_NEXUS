package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.businessentity.BusinessEntityCapsuleService;
import io.forgetdm.businessentity.BusinessEntityLifecycleService;
import io.forgetdm.businessentity.EntityParameterIndexService;
import io.forgetdm.businessentity.SelfServiceFindFillService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.tasks.UnifiedTaskService;
import io.forgetdm.virtualization.VirtualSnapshotEntity;
import io.forgetdm.virtualization.VirtualizationService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** One frozen, typed request and one durable run receipt across the four data origins. */
@Service
public class DataRecipeService {
    public record Request(String origin, String destination, String specId, Long entityId, Long environmentId,
                          Long fieldMemberId, String fieldColumn, String fieldValue, Long capsuleId, Integer versionNo,
                          Long targetDataSourceId, String targetSchema, Long snapshotId, String copyName,
                          Long virtualEnvironmentId, String vdbTargetId, Integer count, Integer holdHours,
                          String deliveryTarget) {}
    public record Compiled(String id, String origin, String destination, String status, String fingerprint,
                           JsonNode preview, Instant expiresAt) {}
    public record RunView(String id, String compilationId, String origin, String destination, String status,
                          int requestedCount, int completedCount, String message, JsonNode result, Instant createdAt) {}
    private record Outcome(String status, int count, JsonNode result, String message) {}

    private static final Map<String, Set<String>> COMPATIBILITY = Map.of(
            "GENERATE", Set.of("JSON", "CSV", "XLSX", "APPROVED_API_FLOW", "KAFKA", "HTTP", "JMS"),
            "QUERY", Set.of("RESERVATION_MANIFEST", "MASKED_JSON"),
            "ENTITY_CLONE", Set.of("DATABASE"),
            "ENVIRONMENT_CLONE", Set.of("VIRTUAL_DATABASE"));
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final ScenarioDataService generation;
    private final ScenarioDataSetup setup;
    private final SelfServiceFindFillService findFill;
    private final EntityParameterIndexService index;
    private final BusinessEntityLifecycleService lifecycle;
    private final BusinessEntityCapsuleService capsules;
    private final UnifiedTaskService tasks;
    private final VirtualizationService virtualization;
    private final ScenarioKafkaDeliveryService kafka;
    private final List<DataRecipeDeliveryAdapter> adapters;

    public DataRecipeService(JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager manager,
            ObjectMapper json, ScenarioDataService generation, ScenarioDataSetup setup,
            SelfServiceFindFillService findFill, EntityParameterIndexService index,
            BusinessEntityLifecycleService lifecycle, BusinessEntityCapsuleService capsules,
            UnifiedTaskService tasks, VirtualizationService virtualization, ScenarioKafkaDeliveryService kafka,
            List<DataRecipeDeliveryAdapter> adapters) {
        this.jdbc = jdbc; this.transactions = new TransactionTemplate(manager); this.json = json;
        this.generation = generation; this.setup = setup; this.findFill = findFill; this.index = index;
        this.lifecycle = lifecycle; this.capsules = capsules; this.tasks = tasks;
        this.virtualization = virtualization; this.kafka = kafka; this.adapters = adapters;
    }

    public Compiled compile(Request request) {
        AccessPrincipal actor = caller("provision.read");
        if (request == null || request.origin() == null || !COMPATIBILITY.containsKey(request.origin())
                || !COMPATIBILITY.get(request.origin()).contains(request.destination()))
            throw ApiException.bad("Choose a supported data origin and destination");
        int count = count(request);
        if (count > 1000) throw ApiException.bad("The guided request supports at most 1,000 records or copies");
        JsonNode preview = switch (request.origin()) {
            case "GENERATE" -> compileGenerate(request, count);
            case "QUERY" -> compileQuery(request, count);
            case "ENTITY_CLONE" -> compileClone(request, count);
            case "ENVIRONMENT_CLONE" -> compileEnvironment(request);
            default -> throw ApiException.bad("Unsupported data origin");
        };
        String status = "BLOCKED".equals(preview.path("status").asText()) ? "BLOCKED" : "READY";
        String id = UUID.randomUUID().toString();
        Instant expires = Instant.now().plus(30, ChronoUnit.MINUTES);
        String requestJson = write(request);
        String fingerprint = sha256(requestJson);
        jdbc.update("INSERT INTO data_recipe_compilations(id,owner_user_id,origin,destination,request_json,fingerprint,preview_json,status,expires_at) VALUES(?,?,?,?,?,?,?,?,?)",
                id, actor.userId(), request.origin(), request.destination(), requestJson, fingerprint,
                preview.toString(), status, Timestamp.from(expires));
        return new Compiled(id, request.origin(), request.destination(), status, fingerprint, preview, expires);
    }

    public Compiled compilation(String id) {
        AccessPrincipal actor = caller("provision.read");
        Map<String, Object> row = jdbc.queryForList("SELECT * FROM data_recipe_compilations WHERE id=? AND owner_user_id=?",
                id, actor.userId()).stream().findFirst().orElseThrow(() -> ApiException.notFound("Compiled data request not found"));
        return compiled(row);
    }

    public RunView run(String compilationId, String requestKey) {
        AccessPrincipal actor = caller("provision.read");
        if (requestKey == null || !requestKey.matches("[A-Za-z0-9_-]{8,100}"))
            throw ApiException.bad("Provide a unique request key of 8 to 100 safe characters");
        List<Map<String, Object>> previous = jdbc.queryForList("SELECT id,compilation_id FROM data_recipe_runs WHERE owner_user_id=? AND request_key=?",
                actor.userId(), requestKey);
        if (!previous.isEmpty()) {
            if (!compilationId.equals(previous.get(0).get("compilation_id"))) throw ApiException.conflict("Request key belongs to another compiled request");
            return receipt(String.valueOf(previous.get(0).get("id")));
        }
        String runId = UUID.randomUUID().toString();
        boolean claimed;
        try {
            claimed = Boolean.TRUE.equals(transactions.execute(state -> {
                Map<String, Object> row = jdbc.queryForList("SELECT * FROM data_recipe_compilations WHERE id=? AND owner_user_id=? FOR UPDATE",
                        compilationId, actor.userId()).stream().findFirst().orElseThrow(() -> ApiException.notFound("Compiled data request not found"));
                if (!"READY".equals(row.get("status")) || row.get("consumed_run_id") != null)
                    throw ApiException.conflict("This preview is blocked or already used; compile a fresh request");
                if (instant(row.get("expires_at")).isBefore(Instant.now()))
                    throw ApiException.conflict("The preview expired; compile a fresh request");
                Request request = readRequest(String.valueOf(row.get("request_json")));
                if (!sha256(String.valueOf(row.get("request_json"))).equals(row.get("fingerprint")))
                    throw ApiException.conflict("Compiled request integrity check failed");
                int count = count(request);
                jdbc.update("INSERT INTO data_recipe_runs(id,compilation_id,owner_user_id,request_key,origin,destination,status,requested_count) VALUES(?,?,?,?,?,?,?,?)",
                        runId, compilationId, actor.userId(), requestKey, request.origin(), request.destination(), "RUNNING", count);
                jdbc.update("UPDATE data_recipe_compilations SET consumed_run_id=?,status='CONSUMED' WHERE id=?", runId, compilationId);
                return true;
            }));
        } catch (org.springframework.dao.DuplicateKeyException raced) {
            List<Map<String, Object>> winner = jdbc.queryForList("SELECT id,compilation_id FROM data_recipe_runs WHERE owner_user_id=? AND request_key=?",
                    actor.userId(), requestKey);
            if (!winner.isEmpty() && compilationId.equals(winner.get(0).get("compilation_id")))
                return receipt(String.valueOf(winner.get(0).get("id")));
            throw ApiException.conflict("This request or preview was submitted concurrently; refresh its receipt");
        }
        if (!claimed) throw ApiException.conflict("Unable to claim the compiled request");
        Map<String, Object> saved = jdbc.queryForMap("SELECT request_json,preview_json FROM data_recipe_compilations WHERE id=?", compilationId);
        Request request = readRequest(String.valueOf(saved.get("request_json")));
        JsonNode preview = read(String.valueOf(saved.get("preview_json")));
        try {
            Outcome outcome = dispatch(request, preview, runId);
            update(runId, outcome.status(), outcome.count(), outcome.result(), outcome.message());
        } catch (Exception uncertain) {
            Map<String, Object> current = jdbc.queryForMap("SELECT completed_count,result_json FROM data_recipe_runs WHERE id=?", runId);
            JsonNode retained = current.get("result_json") == null ? json.createObjectNode() : read(String.valueOf(current.get("result_json")));
            update(runId, "UNCERTAIN", ((Number) current.get("completed_count")).intValue(), retained,
                    "Execution did not confirm an outcome. Inspect the origin and destination by run ID before retrying.");
        }
        return receipt(runId);
    }

    public RunView runForCompilation(String compilationId) {
        AccessPrincipal actor = caller("provision.read");
        Map<String, Object> row = jdbc.queryForList("SELECT id FROM data_recipe_runs WHERE compilation_id=? AND owner_user_id=?",
                compilationId, actor.userId()).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("No run has been recorded for this compiled request"));
        return receipt(String.valueOf(row.get("id")));
    }

    public RunView launchSetup(String runId) {
        RunView current = receipt(runId);
        if (!"GENERATE".equals(current.origin()) || !"APPROVED_API_FLOW".equals(current.destination()))
            throw ApiException.bad("This run has no governed API-flow setup");
        if (!"PENDING_APPROVAL".equals(current.status()))
            throw ApiException.conflict("This API flow is not awaiting an approved launch");
        String specId = current.result().path("specId").asText();
        String dataRunId = current.result().path("runId").asText();
        Map<String, Object> status = setup.status(specId, dataRunId);
        if (!"APPROVED".equals(status.get("status"))) throw ApiException.conflict("Approve the API-flow run first");
        Map<String, Object> launched = setup.launch(specId, dataRunId, true);
        ObjectNode result = current.result().deepCopy(); result.set("setup", json.valueToTree(launched));
        update(runId, "RUNNING", current.completedCount(), result, "Approved API flow launched");
        return receipt(runId);
    }

    public RunView receipt(String runId) {
        AccessPrincipal actor = caller("provision.read");
        Map<String, Object> row = jdbc.queryForList("SELECT * FROM data_recipe_runs WHERE id=? AND owner_user_id=?",
                runId, actor.userId()).stream().findFirst().orElseThrow(() -> ApiException.notFound("Data recipe run not found"));
        if ("RUNNING".equals(row.get("status")) && "ENVIRONMENT_CLONE".equals(row.get("origin")) && row.get("result_json") != null) {
            JsonNode result = read(String.valueOf(row.get("result_json")));
            String operationId = result.path("opId").asText("");
            if (!operationId.isBlank()) {
                try {
                    Map<String, Object> operation = virtualization.operation(operationId);
                    String status = String.valueOf(operation.get("status"));
                    if (Set.of("DONE", "FAILED", "CANCELLED").contains(status)) {
                        update(runId, "DONE".equals(status) ? "COMPLETED" : status, "DONE".equals(status) ? 1 : 0,
                                json.valueToTree(operation), "DONE".equals(status) ? "Virtual database ready" : "Virtual database operation did not complete");
                        row = jdbc.queryForMap("SELECT * FROM data_recipe_runs WHERE id=? AND owner_user_id=?", runId, actor.userId());
                    }
                } catch (RuntimeException lost) {
                    update(runId, "UNCERTAIN", 0, result, "Virtualization operation status is unavailable; inspect the target before retrying.");
                    row = jdbc.queryForMap("SELECT * FROM data_recipe_runs WHERE id=? AND owner_user_id=?", runId, actor.userId());
                }
            }
        }
        if (Set.of("RUNNING", "PENDING_APPROVAL").contains(row.get("status"))
                && "APPROVED_API_FLOW".equals(row.get("destination")) && row.get("result_json") != null) {
            ObjectNode result = (ObjectNode) read(String.valueOf(row.get("result_json")));
            if (result.hasNonNull("specId") && result.hasNonNull("runId")) {
                try {
                    Map<String, Object> flow = setup.status(result.path("specId").asText(), result.path("runId").asText());
                    result.set("setup", json.valueToTree(flow));
                    String flowStatus = String.valueOf(flow.get("status"));
                    String status = Set.of("COMPLETED", "CERTIFIED").contains(flowStatus) ? "COMPLETED"
                            : Set.of("FAILED", "CANCELLED").contains(flowStatus) ? flowStatus
                            : "APPROVED".equals(flowStatus) || "PENDING_APPROVAL".equals(flowStatus) ? "PENDING_APPROVAL" : "RUNNING";
                    update(runId, status, ((Number) row.get("completed_count")).intValue(), result,
                            "COMPLETED".equals(status) ? "API flow completed" : "API flow " + flowStatus);
                    row = jdbc.queryForMap("SELECT * FROM data_recipe_runs WHERE id=? AND owner_user_id=?", runId, actor.userId());
                } catch (RuntimeException unavailable) { /* Keep the last durable receipt. */ }
            }
        }
        return new RunView(String.valueOf(row.get("id")), String.valueOf(row.get("compilation_id")),
                String.valueOf(row.get("origin")), String.valueOf(row.get("destination")), String.valueOf(row.get("status")),
                ((Number) row.get("requested_count")).intValue(), ((Number) row.get("completed_count")).intValue(),
                Objects.toString(row.get("message"), ""), row.get("result_json") == null ? json.createObjectNode() : read(String.valueOf(row.get("result_json"))),
                instant(row.get("created_at")));
    }

    private JsonNode compileGenerate(Request request, int count) {
        caller("provision.run");
        if (request.specId() == null) throw ApiException.bad("Choose a reviewed data specification");
        ScenarioDataService.Spec spec = generation.get(request.specId());
        if (count > spec.plan().path("count").asInt()) throw ApiException.bad("Count exceeds the reviewed specification");
        if ("APPROVED_API_FLOW".equals(request.destination()) && spec.plan().path("setup").isMissingNode())
            throw ApiException.bad("Bind a published API flow to the specification first");
        if (Set.of("HTTP", "JMS", "KAFKA").contains(request.destination())) requireDeliveryTarget(request);
        ObjectNode plan = spec.plan().deepCopy(); plan.put("count", count);
        return json.valueToTree(generation.preview(plan));
    }

    private JsonNode compileQuery(Request request, int count) {
        caller("datascope.read");
        if (request.entityId() == null || request.environmentId() == null || request.fieldMemberId() == null
                || request.fieldColumn() == null || request.fieldValue() == null || request.fieldValue().isBlank())
            throw ApiException.bad("Choose an entity, environment and indexed business parameter");
        EntityParameterIndexService.Selection selection = selection(request);
        if ("MASKED_JSON".equals(request.destination())) {
            caller("datascope.manage"); caller("provision.run");
            Map<String, Object> match = index.select(request.entityId(), selection);
            int found = ((Number) match.get("count")).intValue();
            ObjectNode preview = json.createObjectNode();
            preview.put("status", "READY"); preview.put("matchingCount", found);
            preview.put("requestedCount", count); preview.put("availableCount", Math.min(count, found));
            preview.put("shortfall", Math.max(0, count - found));
            preview.set("instanceIds", json.valueToTree(match.get("instanceIds")));
            preview.put("coverage", String.valueOf(match.get("coverage")));
            return preview;
        }
        caller("reservation.manage");
        int hours = request.holdHours() == null ? 72 : request.holdHours();
        if (hours < 1 || hours > 720) throw ApiException.bad("Reservation must be 1 to 720 hours");
        return json.valueToTree(findFill.search(new SelfServiceFindFillService.SearchRequest(
                request.entityId(), request.environmentId(), count, hours, "Compiled data recipe", selection)));
    }

    private JsonNode compileClone(Request request, int count) {
        caller("datascope.manage"); caller("provision.run");
        if (request.capsuleId() == null || request.versionNo() == null || request.targetDataSourceId() == null)
            throw ApiException.bad("Choose a captured entity and target database");
        int version = request.versionNo();
        return json.valueToTree(lifecycle.clone(request.capsuleId(), new BusinessEntityLifecycleService.CloneRequest(
                version, count, request.targetDataSourceId(), request.targetSchema(), null, true, false, null, request.environmentId())));
    }

    private JsonNode compileEnvironment(Request request) {
        caller("virtualization.manage");
        if (request.snapshotId() == null || request.copyName() == null || request.copyName().isBlank())
            throw ApiException.bad("Choose a snapshot and virtual database name");
        VirtualSnapshotEntity snapshot = virtualization.getSnapshot(request.snapshotId());
        if ("POOL".equals(snapshot.getProvider()) && (request.vdbTargetId() == null || request.vdbTargetId().isBlank()))
            throw ApiException.bad("Choose a target database or the embedded workspace");
        if ("POOL".equals(snapshot.getProvider()) && !"EMBEDDED".equals(request.vdbTargetId())
                && !request.vdbTargetId().matches("[1-9][0-9]{0,17}"))
            throw ApiException.bad("Choose a registered target database");
        if (request.copyName().trim().length() > 120)
            throw ApiException.bad("Virtual database name is too long");
        if ("ZFS".equals(snapshot.getProvider()) && request.virtualEnvironmentId() == null)
            throw ApiException.bad("Choose a ZFS target environment");
        if ("ZFS".equals(snapshot.getProvider()) && !Boolean.TRUE.equals(virtualization.engineTest().get("ready")))
            throw ApiException.conflict("ZFS engine readiness checks are not complete");
        return json.valueToTree(Map.of("status", "READY", "snapshotId", snapshot.getId(), "provider", snapshot.getProvider(),
                "tables", snapshot.getTableCount(), "rows", snapshot.getRowCount(), "copyName", request.copyName().trim()));
    }

    private Outcome dispatch(Request request, JsonNode preview, String recipeRunId) {
        int count = count(request);
        switch (request.origin()) {
            case "GENERATE": {
                ObjectNode generated = generation.run(request.specId(), new ScenarioDataService.Run(recipeRunId, "FRESH", null, count));
                String generatedRunId = generated.path("runId").asText();
                ObjectNode result = json.createObjectNode();
                result.put("specId", request.specId()); result.put("runId", generatedRunId);
                result.put("count", generated.path("count").asInt()); result.put("sha256", generated.path("sha256").asText());
                update(recipeRunId, "RUNNING", count, result, "Generated output recorded; destination step pending");
                if ("APPROVED_API_FLOW".equals(request.destination())) {
                    Map<String, Object> flow = setup.prepare(request.specId(), generatedRunId, true);
                    if ("APPROVED".equals(flow.get("status"))) flow = setup.launch(request.specId(), generatedRunId, true);
                    result.set("setup", json.valueToTree(flow));
                    return new Outcome("PENDING_APPROVAL".equals(flow.get("status")) ? "PENDING_APPROVAL" : "RUNNING",
                            count, result, "Generated data is bound to its governed API flow");
                }
                if ("KAFKA".equals(request.destination())) {
                    Map<String, Object> delivery = kafka.deliver(request.specId(), generatedRunId, request.deliveryTarget(), recipeRunId);
                    result.set("delivery", json.valueToTree(delivery));
                    return new Outcome("DELIVERED".equals(delivery.get("status")) ? "COMPLETED" : "UNCERTAIN",
                            ((Number) delivery.get("acknowledged_count")).intValue(), result,
                            "DELIVERED".equals(delivery.get("status")) ? "Kafka records acknowledged" : "Kafka delivery requires reconciliation");
                }
                if (Set.of("HTTP", "JMS").contains(request.destination())) {
                    DataRecipeDeliveryAdapter adapter = adapter(request.destination());
                    DataRecipeDeliveryAdapter.DeliveryResult delivered = adapter.deliver(generated, request.deliveryTarget(), recipeRunId);
                    result.set("delivery", json.valueToTree(delivered));
                    return new Outcome("DELIVERED".equals(delivered.status()) ? "COMPLETED" : "UNCERTAIN",
                            delivered.acknowledged(), result, delivered.message());
                }
                return new Outcome("COMPLETED", count, result, "Generated run is ready for download");
            }
            case "QUERY": {
                if ("RESERVATION_MANIFEST".equals(request.destination())) {
                    SelfServiceFindFillService.SearchPreview reserved = findFill.reserve(preview.path("id").asText());
                    return new Outcome("COMPLETED", reserved.availableCount(), json.valueToTree(reserved), "Matching entities reserved");
                }
                JsonNode current = json.valueToTree(index.select(request.entityId(), selection(request)));
                if (!current.path("instanceIds").equals(preview.path("instanceIds")))
                    throw ApiException.conflict("Captured entity selection changed after preview; compile a fresh request");
                ObjectNode params = json.createObjectNode(); params.put("count", count);
                params.set("selection", json.valueToTree(selection(request)));
                Map<String, Object> task = tasks.save(null, new UnifiedTaskService.SaveRequest(
                        "Masked extract · compiled request " + recipeRunId, "EXTRACT", "INDEX_EXTRACT", null,
                        request.entityId(), request.environmentId(), null, params, List.of(), null, null));
                Map<String, Object> taskRun = tasks.run(String.valueOf(task.get("id")), new UnifiedTaskService.RunRequest(recipeRunId, false, null));
                ObjectNode result = json.createObjectNode();
                result.put("taskId", String.valueOf(task.get("id"))); result.put("runId", String.valueOf(taskRun.get("id")));
                result.put("status", String.valueOf(taskRun.get("status")));
                return new Outcome("SUCCEEDED".equals(taskRun.get("status")) ? "COMPLETED" : "UNCERTAIN",
                        "SUCCEEDED".equals(taskRun.get("status")) ? Math.min(count, preview.path("matchingCount").asInt()) : 0,
                        result, "SUCCEEDED".equals(taskRun.get("status")) ? "Masked extract ready" : "Inspect the task run before retrying");
            }
            case "ENTITY_CLONE": {
                BusinessEntityLifecycleService.TaskResult cloned = lifecycle.clone(request.capsuleId(), new BusinessEntityLifecycleService.CloneRequest(
                        request.versionNo(), count, request.targetDataSourceId(), request.targetSchema(), null, false, false,
                        preview.path("runId").asLong(), request.environmentId()));
                return new Outcome("SUCCEEDED".equals(cloned.status()) ? "COMPLETED" : cloned.status(),
                        "SUCCEEDED".equals(cloned.status()) || "COMMITTED".equals(cloned.status()) ? count : 0,
                        json.valueToTree(cloned), cloned.message());
            }
            case "ENVIRONMENT_CLONE": {
                Long target = request.vdbTargetId() == null || "EMBEDDED".equals(request.vdbTargetId()) ? null : Long.valueOf(request.vdbTargetId());
                Map<String, Object> started = virtualization.startProvision(request.snapshotId(), request.copyName().trim(), target,
                        null, request.virtualEnvironmentId());
                return new Outcome("RUNNING", 0, json.valueToTree(started), "Virtual database provision started");
            }
            default: throw ApiException.bad("Unsupported origin");
        }
    }

    private void requireDeliveryTarget(Request request) {
        if (request.deliveryTarget() == null || request.deliveryTarget().isBlank())
            throw ApiException.bad("Choose an approved delivery target");
        if ("KAFKA".equals(request.destination())) {
            if (!kafka.available() || !kafka.topics().contains(request.deliveryTarget()))
                throw ApiException.bad("Choose an approved Kafka topic");
        } else if (!adapter(request.destination()).targets().contains(request.deliveryTarget()))
            throw ApiException.bad("Choose an approved delivery target");
    }

    private DataRecipeDeliveryAdapter adapter(String destination) {
        return adapters.stream().filter(a -> a.destination().equals(destination) && a.available()).findFirst()
                .orElseThrow(() -> ApiException.conflict("This delivery adapter is not configured"));
    }

    private EntityParameterIndexService.Selection selection(Request request) {
        if (request.fieldValue().length() > 200) throw ApiException.bad("Parameter value is too long");
        return new EntityParameterIndexService.Selection(List.of(new EntityParameterIndexService.Condition(
                request.fieldMemberId(), request.fieldColumn(), "EQ", request.fieldValue().trim())), Map.of());
    }

    private int count(Request request) {
        if ("ENVIRONMENT_CLONE".equals(request.origin())) return 1;
        int count = request.count() == null ? 1 : request.count();
        if (count < 1) throw ApiException.bad("Choose a positive record count");
        return count;
    }

    private Compiled compiled(Map<String, Object> row) {
        return new Compiled(String.valueOf(row.get("id")), String.valueOf(row.get("origin")),
                String.valueOf(row.get("destination")), String.valueOf(row.get("status")),
                String.valueOf(row.get("fingerprint")), read(String.valueOf(row.get("preview_json"))),
                instant(row.get("expires_at")));
    }

    private Instant instant(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof java.time.OffsetDateTime offset) return offset.toInstant();
        if (value instanceof java.time.Instant direct) return direct;
        throw ApiException.conflict("Stored data recipe timestamp is unavailable");
    }

    private Request readRequest(String value) {
        try { return json.readValue(value, Request.class); }
        catch (Exception broken) { throw ApiException.conflict("Compiled data request cannot be read"); }
    }

    private JsonNode read(String value) {
        try { return json.readTree(value); }
        catch (Exception broken) { throw ApiException.conflict("Data recipe receipt cannot be read"); }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception impossible) { throw new IllegalStateException("Unable to store data recipe", impossible); }
    }

    private void update(String runId, String status, int completed, JsonNode result, String message) {
        jdbc.update("UPDATE data_recipe_runs SET status=?,completed_count=?,result_json=?,message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                status, completed, result.toString(), message == null ? "" : message.substring(0, Math.min(message.length(), 500)), runId);
    }

    private AccessPrincipal caller(String permission) {
        AccessPrincipal actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (actor.userId() == null || !actor.hasPermission(permission)) throw ApiException.forbidden("Permission required: " + permission);
        return actor;
    }

    private String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
