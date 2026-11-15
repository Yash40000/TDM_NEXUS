package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** One reviewed QA intent across find, optional application adjustment, generation and final reservation. */
@Service
public class SelfServiceQaFulfillmentService {
    public record CreateRequest(String previewId, String adjustmentFlowId) {}
    public record ReviewRequest(List<String> selectedCandidateIds, boolean generateRemaining) {}
    public record ProposedAdjustment(String candidateId, Map<String, Object> rootKey,
                                     String flowId, Map<String, Object> inputs, String reason) {}
    public record Plan(String id, SelfServiceFindFillService.SearchRequest request,
                       String status, int initialAvailable, int available, int remaining,
                       List<ProposedAdjustment> proposals, List<String> selectedCandidateIds,
                       boolean generateRemaining, int nextAdjustment, String currentPreviewId,
                       String activeRunId, String generationId, String finalPreviewId,
                       Long reservationId, String message) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SelfServiceFindFillService findFill;
    private final SelfServiceArchitectureGenerationService generation;
    private final FlowStudioService flows;
    private final EntityParameterIndexService parameters;

    public SelfServiceQaFulfillmentService(JdbcTemplate jdbc, ObjectMapper json,
            SelfServiceFindFillService findFill, SelfServiceArchitectureGenerationService generation,
            FlowStudioService flows, EntityParameterIndexService parameters) {
        this.jdbc = jdbc; this.json = json; this.findFill = findFill;
        this.generation = generation; this.flows = flows; this.parameters = parameters;
    }

    public Plan create(CreateRequest input) {
        AccessPrincipal actor = principal("datascope.read");
        if (input == null || input.previewId() == null)
            throw ApiException.bad("Search QA first, then build a fulfillment plan from that preview");
        var request = findFill.requestForPreview(input.previewId());
        // The index is useful for browsing, but only a live count may define a write plan.
        var fresh = findFill.searchLive(request);
        List<ProposedAdjustment> proposals = input.adjustmentFlowId() == null
                || input.adjustmentFlowId().isBlank() || fresh.shortfall() == 0
                ? List.of() : propose(fresh, request, input.adjustmentFlowId());
        String id = UUID.randomUUID().toString();
        Plan plan = new Plan(id, request, "DRAFT", fresh.availableCount(), fresh.availableCount(),
                fresh.shortfall(), proposals, List.of(), true, 0, fresh.id(), null, null,
                null, null, proposals.isEmpty() && fresh.shortfall() > 0
                        ? "No unambiguous application adjustment was proposed. Review generation for the live gap."
                        : "Review the exact records and proposed changes before continuing.");
        jdbc.update("INSERT INTO self_service_qa_fulfillments "
                        + "(id,owner_user_id,entity_id,environment_id,plan_json) VALUES (?,?,?,?,?)",
                id, actor.userId(), request.entityId(), request.environmentId(), encode(plan));
        return plan;
    }

    public List<Plan> mine() {
        AccessPrincipal actor = principal("datascope.read");
        return jdbc.queryForList("SELECT plan_json FROM self_service_qa_fulfillments "
                        + "WHERE owner_user_id=? ORDER BY created_at DESC LIMIT 20", actor.userId())
                .stream().map(row -> decode(row.get("plan_json"))).toList();
    }

    public Plan get(String id) {
        return decode(ownedRow(id, false).get("plan_json"));
    }

    /** A linked design cannot launch after QA availability or the reviewed deficit changed. */
    public void validateGenerationLaunch(String designId, SelfServiceArchitectureGenerationService.Design design) {
        var rows = jdbc.queryForList("SELECT plan_json FROM self_service_qa_fulfillments WHERE generation_id=?",
                designId);
        if (rows.isEmpty()) return;
        Plan plan = decode(rows.get(0).get("plan_json"));
        var actor = principal("provision.run");
        var owned = ownedRow(plan.id(), false);
        if (!Objects.equals(((Number) owned.get("owner_user_id")).longValue(), actor.userId())
                || !"WAITING_FOR_GENERATION".equals(plan.status())
                || !Objects.equals(plan.generationId(), designId)
                || !Objects.equals(design.entityId(), plan.request().entityId())
                || !Objects.equals(design.environmentId(), plan.request().environmentId()))
            throw ApiException.conflict("This generation design is not the active reviewed QA fulfillment step");
        var fresh = findFill.searchLive(plan.request());
        if (fresh.shortfall() != design.rootCount() || fresh.shortfall() != plan.remaining())
            throw ApiException.conflict("QA availability changed after the generation design was reviewed. Build a new fulfillment plan before generating");
    }

    @Transactional
    public Plan review(String id, ReviewRequest input) {
        principal("provision.run");
        principal("reservation.manage");
        Plan plan = decode(ownedRow(id, true).get("plan_json"));
        if (!"DRAFT".equals(plan.status())) throw ApiException.conflict("This fulfillment plan was already reviewed");
        if (input == null || input.selectedCandidateIds() == null)
            throw ApiException.bad("Review the proposed adjustments and whether to generate the remaining gap");
        var eligible = plan.proposals().stream().map(ProposedAdjustment::candidateId).toList();
        var chosen = input.selectedCandidateIds();
        if (chosen.size() != new HashSet<>(chosen).size() || !eligible.containsAll(chosen))
            throw ApiException.bad("Choose only distinct adjustments proposed for this QA request");
        boolean generate = plan.remaining() > 0 && input.generateRemaining();
        if (plan.remaining() > 0 && chosen.isEmpty() && !generate)
            throw ApiException.bad("Choose an adjustment or generation to fill the missing QA data");
        if (generate) principal("synthetic.run");
        Plan reviewed = copy(plan, "READY", plan.available(), plan.remaining(), List.copyOf(chosen),
                generate, 0, plan.currentPreviewId(), null, null, null, null,
                "Reviewed. Continue to recheck QA and start the next governed step.");
        save(reviewed);
        return reviewed;
    }

    /** One step per call. An external flow or generation run is never replayed by this coordinator. */
    @Transactional
    public Plan advance(String id) {
        principal("provision.run");
        Plan plan = decode(ownedRow(id, true).get("plan_json"));
        if ("DRAFT".equals(plan.status())) throw ApiException.conflict("Review this fulfillment plan first");
        if (Set.of("COMPLETED", "NEEDS_ATTENTION", "INCOMPLETE").contains(plan.status())) return plan;
        int next = plan.nextAdjustment();
        String activeRun = plan.activeRunId();
        if (activeRun != null) {
            String runStatus = String.valueOf(flows.getRun(activeRun).get("status"));
            if (Set.of("PENDING_APPROVAL", "APPROVED", "RUNNING", "NEEDS_REVIEW").contains(runStatus))
                return save(copy(plan, "WAITING_FOR_ADJUSTMENT", plan.available(), plan.remaining(),
                        plan.selectedCandidateIds(), plan.generateRemaining(), next,
                        plan.currentPreviewId(), activeRun, plan.generationId(), null, null,
                        "Application adjustment is " + runStatus + ". Approve or launch its frozen run, then continue."));
            if (!"COMPLETED".equals(runStatus))
                return save(attention(plan, "Adjustment ended " + runStatus
                        + ". Inspect its evidence; this request will not replay it automatically."));
            next++;
            activeRun = null;
        }
        if (plan.generationId() != null) {
            String status = String.valueOf(generation.status(plan.generationId()).get("status"));
            if (Set.of("PREVIEW", "REVIEWED", "PLANNED", "AWAITING_APPROVAL", "LAUNCHING",
                    "SUBMITTED", "RUNNING").contains(status)) {
                if (Set.of("PREVIEW", "REVIEWED", "PLANNED", "AWAITING_APPROVAL").contains(status)) {
                    var current = findFill.searchLive(plan.request());
                    if (current.shortfall() != plan.remaining())
                        return save(attention(plan, "QA availability changed before generation launched. "
                                + "Start a new reviewed fulfillment plan; the old design cannot launch."));
                }
                return save(copy(plan, "WAITING_FOR_GENERATION", plan.available(), plan.remaining(),
                        plan.selectedCandidateIds(), plan.generateRemaining(), next,
                        plan.currentPreviewId(), null, plan.generationId(), null, null,
                        "Generation is " + status + ". Review and launch its plan, then continue."));
            }
            if (!Set.of("COMPLETED", "COMPLETED_WITH_WARNINGS", "CERTIFIED").contains(status))
                return save(attention(plan, "Generation ended " + status
                        + ". Reconcile the run before deciding what data is still missing."));
        }
        // Every decision below uses the current QA target. A completed adjustment may eliminate the gap.
        var fresh = findFill.searchLive(plan.request());
        int remaining = fresh.shortfall();
        if (remaining == 0) {
            var reserved = findFill.reserve(fresh.id());
            return save(copy(plan, "COMPLETED", reserved.availableCount(), 0,
                    plan.selectedCandidateIds(), plan.generateRemaining(), next, fresh.id(), null,
                    plan.generationId(), fresh.id(), reserved.reservationId(),
                    "All requested connected QA entities were rechecked and reserved. Download their record manifest."));
        }
        if (plan.generationId() != null)
            return save(copy(plan, "INCOMPLETE", fresh.availableCount(), remaining,
                    plan.selectedCandidateIds(), plan.generateRemaining(), next, fresh.id(), null,
                    plan.generationId(), null, null,
                    "Generation finished but the reviewed QA criteria still have a gap. Inspect the run and search results."));
        if (next < plan.selectedCandidateIds().size()) {
            String candidateId = plan.selectedCandidateIds().get(next);
            var proposal = plan.proposals().stream().filter(item -> item.candidateId().equals(candidateId))
                    .findFirst().orElseThrow();
            if (fresh.nearMatches().stream().noneMatch(item -> item.id().equals(candidateId)))
                return save(copy(plan, "READY", fresh.availableCount(), remaining,
                        plan.selectedCandidateIds(), plan.generateRemaining(), next + 1, fresh.id(),
                        null, null, null, null,
                        "A proposed near match changed or is no longer available. It was skipped; continue to recheck the gap."));
            var adjustment = findFill.requestAdjustment(fresh.id(),
                    new SelfServiceFindFillService.AdjustmentRequest(candidateId, proposal.flowId(),
                            json.valueToTree(proposal.inputs())));
            return save(copy(plan, "WAITING_FOR_ADJUSTMENT", fresh.availableCount(), remaining,
                    plan.selectedCandidateIds(), plan.generateRemaining(), next, fresh.id(),
                    adjustment.runId(), null, null, null,
                    "Adjustment requested for one exact connected QA record. Approve and launch its frozen run."));
        }
        if (plan.generateRemaining()) {
            var proposal = findFill.proposeGeneration(fresh.id());
            return save(copy(plan, "WAITING_FOR_GENERATION", fresh.availableCount(), remaining,
                    plan.selectedCandidateIds(), true, next, fresh.id(), null,
                    String.valueOf(proposal.get("generationId")), null, null,
                    "Generation design created for the live remaining gap of " + remaining
                            + ". Review every table, rule and route before launch."));
        }
        return save(copy(plan, "INCOMPLETE", fresh.availableCount(), remaining,
                plan.selectedCandidateIds(), false, next, fresh.id(), null, null, null, null,
                remaining + " connected QA entities are still missing. Build a new reviewed plan to fill them."));
    }

    private List<ProposedAdjustment> propose(SelfServiceFindFillService.SearchPreview preview,
            SelfServiceFindFillService.SearchRequest request, String flowId) {
        Map<String, Object> flow = flows.get(flowId);
        if (!Objects.equals(flow.get("entityId"), request.entityId())
                || !"GENERATE".equals(flow.get("kind")) || !"PUBLISHED".equals(flow.get("status"))
                || !Objects.equals(flow.get("version"), flow.get("publishedVersion")))
            throw ApiException.bad("Choose a current published application flow linked to this architecture");
        JsonNode definition = (JsonNode) flow.get("definition");
        JsonNode declared = definition.path("inputs");
        JsonNode bindings = definition.path("candidateBindings");
        if (!declared.isObject() || !declared.has("environmentId"))
            throw ApiException.bad("The adjustment flow must declare a QA environment input");
        List<ProposedAdjustment> result = new ArrayList<>();
        List<EntityParameterIndexService.Condition> conditions = request.selection() == null
                || request.selection().conditions() == null ? List.of() : request.selection().conditions();
        var reviewedFields = parameters.reviewedFields(request.entityId());
        for (var candidate : preview.nearMatches()) {
            if (result.size() >= preview.shortfall()) break;
            var details = findFill.candidateDetails(preview.id(), candidate.id());
            Map<String, Object> inputs = new LinkedHashMap<>();
            inputs.put("environmentId", request.environmentId());
            boolean safe = true;
            for (var key : candidate.rootKey().entrySet()) {
                String name = fieldName(declared, key.getKey());
                if (name == null && candidate.rootKey().size() == 1 && declared.has("id")) name = "id";
                if (name == null) { safe = false; break; }
                inputs.put(name, key.getValue());
            }
            if (!safe) continue;
            if (bindings.isObject()) for (var entry = bindings.fields(); entry.hasNext();) {
                var binding = entry.next();
                JsonNode location = binding.getValue();
                var records = details.records().stream().filter(record ->
                        Objects.equals(record.applicationId(), location.path("applicationId").asText())
                        && Objects.equals(record.tableName(), location.path("table").asText())
                        && keyValue(record.key(), location.path("column").asText()) != null
                        && conditions.stream().anyMatch(condition -> "EQ".equals(condition.operator())
                                && condition.memberId().equals(record.memberId())
                                && reviewedFields.stream().anyMatch(field ->
                                        field.memberId().equals(record.memberId())
                                        && field.column().equalsIgnoreCase(condition.column())
                                        && record.reviewedValues().containsKey(field.label())
                                        && !Objects.equals(record.reviewedValues().get(field.label()),
                                                condition.value())))).toList();
                if (records.size() != 1 || !declared.has(binding.getKey())) { safe = false; break; }
                inputs.put(binding.getKey(), keyValue(records.get(0).key(), location.path("column").asText()));
            }
            if (!safe) continue;
            for (var name = declared.fieldNames(); name.hasNext();) {
                String input = name.next();
                if (inputs.containsKey(input)) continue;
                var values = conditions.stream().filter(condition ->
                        "EQ".equals(condition.operator()) && canonical(condition.column()).equals(canonical(input)))
                        .map(EntityParameterIndexService.Condition::value).distinct().toList();
                if (values.size() != 1 || input.endsWith("Id")) { safe = false; break; }
                inputs.put(input, values.get(0));
            }
            if (!safe || candidate.unmetCriteria().stream().anyMatch(unmet ->
                    conditions.stream().noneMatch(condition ->
                            unmet.startsWith(condition.column() + " needs")
                            && inputs.keySet().stream().anyMatch(input ->
                                    canonical(input).equals(canonical(condition.column())))))) continue;
            result.add(new ProposedAdjustment(candidate.id(), candidate.rootKey(), flowId,
                    Map.copyOf(inputs), String.join("; ", candidate.unmetCriteria())));
        }
        return List.copyOf(result);
    }

    private static String fieldName(JsonNode declared, String column) {
        for (var names = declared.fieldNames(); names.hasNext();) {
            String name = names.next();
            if (canonical(name).equals(canonical(column))) return name;
        }
        return null;
    }
    private static String canonical(String value) {
        return value.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }
    private static Object keyValue(Map<String, Object> key, String column) {
        return key.entrySet().stream().filter(item -> item.getKey().equalsIgnoreCase(column))
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }
    private AccessPrincipal principal(String permission) {
        var user = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Sign in first"));
        if (!user.hasPermission(permission)) throw ApiException.forbidden("Missing permission: " + permission);
        return user;
    }
    private Map<String, Object> ownedRow(String id, boolean lock) {
        AccessPrincipal user = principal("datascope.read");
        if (id == null || !id.matches("[0-9a-fA-F-]{36}")) throw ApiException.bad("Invalid fulfillment ID");
        var rows = jdbc.queryForList("SELECT * FROM self_service_qa_fulfillments "
                + "WHERE id=? AND owner_user_id=?" + (lock ? " FOR UPDATE" : ""), id, user.userId());
        if (rows.isEmpty()) throw ApiException.notFound("QA fulfillment request not found");
        return rows.get(0);
    }
    private String encode(Plan plan) {
        try { return json.writeValueAsString(plan); }
        catch (Exception error) { throw ApiException.conflict("QA fulfillment plan could not be saved"); }
    }
    private Plan decode(Object value) {
        try { return json.readValue(String.valueOf(value), Plan.class); }
        catch (Exception error) { throw ApiException.conflict("Saved QA fulfillment plan cannot be read"); }
    }
    private Plan save(Plan plan) {
        jdbc.update("UPDATE self_service_qa_fulfillments SET plan_json=?,generation_id=?,"
                        + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                encode(plan), plan.generationId(), plan.id());
        return plan;
    }
    private Plan attention(Plan plan, String message) {
        return copy(plan, "NEEDS_ATTENTION", plan.available(), plan.remaining(),
                plan.selectedCandidateIds(), plan.generateRemaining(), plan.nextAdjustment(),
                plan.currentPreviewId(), plan.activeRunId(), plan.generationId(), null, null, message);
    }
    private Plan copy(Plan plan, String status, int available, int remaining, List<String> selected,
            boolean generate, int next, String currentPreview, String run, String generationId,
            String finalPreview, Long reservation, String message) {
        return new Plan(plan.id(), plan.request(), status, plan.initialAvailable(), available,
                remaining, plan.proposals(), selected, generate, next, currentPreview,
                run, generationId, finalPreview, reservation, message);
    }
}
