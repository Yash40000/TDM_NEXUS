package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.subset.SubsetService;
import io.forgetdm.tasks.IndexedExtractService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Searches a registered test environment, then freezes only verified, connected record keys for review. */
@Service
public class SelfServiceFindFillService {
    private static final int MAX_ROOT_SCAN = 5000, MAX_MEMBER_ROWS = 2000,
            MAX_TOTAL_ROWS = 10000, MAX_INDEX_ROWS = 100000;
    private final EntityArchitectureService architectures;
    private final BusinessEntityService entities;
    private final EntityParameterIndexService parameters;
    private final EnvironmentService environments;
    private final BusinessEntityReservationService reservations;
    private final SelfServiceArchitectureGenerationService generation;
    private final DataSourceService sources;
    private final ConnectionFactory connections;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final ObjectMapper json;
    private final IndexedExtractService extracts;
    private final BusinessEntityLifecycleService lifecycle;
    private final FlowStudioService flows;

    public record SearchRequest(Long entityId, Long environmentId, Integer count, Integer holdHours,
                                String scenario, EntityParameterIndexService.Selection selection) {}
    public record SearchPreview(String id, Long entityId, Long environmentId, int architectureVersion,
                                int requestedCount, int availableCount, int shortfall,
                                int matchingCount, int alreadyReservedCount, String status,
                                String coverage, Long reservationId, String generationId, Instant expiresAt,
                                List<NearMatch> nearMatches) {}
    public record NearMatch(String id, Map<String, Object> rootKey, int matchedConditions,
                            int totalConditions, List<String> unmetCriteria) {}
    public record AdjustmentRequest(String candidateId, String flowId, JsonNode inputs) {}
    public record CandidateRecord(Long memberId, String applicationId, String tableName,
                                  Map<String, Object> key, Map<String, String> reviewedValues) {}
    public record CandidateDetails(String candidateId, Map<String, Object> rootKey,
                                   List<CandidateRecord> records) {}
    public record AdjustmentPlan(String id, String previewId, String candidateId, String flowId,
                                 String runId, String status, int count) {}
    public record IndexStatus(String snapshotId, Long entityId, Long environmentId, int rootCount,
                              int rowCount, Instant refreshedAt, boolean current) {}
    public record TopUpStep(Long capsuleId, int versionNo, Long previewRunId, Long executionRunId,
                            String status, String message) {}
    public record TopUpPlan(String id, String previewId, int plannedEntities, String status,
                            IndexedExtractService.Manifest manifest, List<TopUpStep> steps,
                            String message) {}
    private record Row(Map<String, Object> values, Map<String, Object> key) {}
    private record Edge(Long fromId, String fromColumn, Long toId, String toColumn) {}
    private record SearchContext(EnvironmentService.Environment environment,
            EntityArchitectureService.WorkspaceResponse architecture,
            List<BusinessEntityMemberEntity> members, BusinessEntityMemberEntity root,
            Map<Long, EnvironmentService.Route> routes, Map<Long, DataSourceEntity> targetSources,
            List<EntityParameterIndexService.Field> allowed,
            EntityParameterIndexService.Selection selection, List<Edge> edges,
            Map<Long, Set<String>> columns, Map<Long, String> filters) {}
    private record Inspected(List<Map<Long, List<Map<String, Object>>>> footprints,
                             List<NearMatch> nearMatches, int matching, int reserved, int version,
                             String indexSnapshotId) {}

    public SelfServiceFindFillService(EntityArchitectureService architectures, BusinessEntityService entities,
            EntityParameterIndexService parameters, EnvironmentService environments,
            BusinessEntityReservationService reservations, SelfServiceArchitectureGenerationService generation,
            DataSourceService sources, ConnectionFactory connections, JdbcTemplate jdbc,
            AuditService audit, ObjectMapper json, IndexedExtractService extracts,
            BusinessEntityLifecycleService lifecycle, FlowStudioService flows) {
        this.architectures = architectures; this.entities = entities; this.parameters = parameters;
        this.environments = environments; this.reservations = reservations; this.generation = generation;
        this.sources = sources; this.connections = connections; this.jdbc = jdbc; this.audit = audit; this.json = json;
        this.extracts = extracts; this.lifecycle = lifecycle; this.flows = flows;
    }

    public List<EntityParameterIndexService.Field> fields(Long entityId) {
        principal("datascope.read");
        return parameters.reviewedFields(entityId);
    }

    public IndexStatus indexStatus(Long entityId, Long environmentId) {
        principal("datascope.read");
        environments.authorize(environmentId, EnvironmentService.Action.READ, 1, null);
        var row = indexRow(entityId, environmentId);
        if (row == null) return new IndexStatus(null, entityId, environmentId, 0, 0, null, false);
        return new IndexStatus(String.valueOf(row.get("id")), entityId, environmentId,
                ((Number) row.get("root_count")).intValue(), ((Number) row.get("row_count")).intValue(),
                instant(row.get("refreshed_at")), currentIndex(entityId, environmentId) != null);
    }

    /** Snapshot only record keys and steward-reviewed non-PII values from registered QA targets. */
    @Transactional
    public IndexStatus refreshIndex(Long entityId, Long environmentId) {
        principal("datascope.manage");
        environments.authorize(environmentId, EnvironmentService.Action.MANAGE, 1, null);
        var context = context(new SearchRequest(entityId, environmentId, 1, 24,
                "Refresh reviewed QA search fields", new EntityParameterIndexService.Selection(List.of(), Map.of())));
        for (var field : context.allowed()) context.columns().get(field.memberId()).add(field.column());
        Map<Long, List<Row>> byMember = new LinkedHashMap<>();
        int totalRows = 0;
        for (var member : context.members()) {
            var rows = readRows(member, context.routes().get(member.getId()),
                    context.targetSources().get(member.getId()), context.columns().get(member.getId()),
                    context.filters().get(member.getId()), null, null, MAX_INDEX_ROWS + 1);
            totalRows += rows.size();
            if (totalRows > MAX_INDEX_ROWS)
                throw ApiException.conflict("QA index exceeds 100,000 selected rows. Partition the environment or narrow published table filters");
            byMember.put(member.getId(), rows);
        }
        Map<String, Map<String, List<Row>>> joins = new HashMap<>();
        for (var edge : context.edges()) {
            String key = edge.toId() + ":" + edge.toColumn().toLowerCase(Locale.ROOT);
            if (joins.containsKey(key)) continue;
            Map<String, List<Row>> values = new HashMap<>();
            for (var row : byMember.get(edge.toId())) {
                Object raw = value(row.values(), edge.toColumn());
                if (raw != null) values.computeIfAbsent(joinValue(raw), ignored -> new ArrayList<>()).add(row);
            }
            joins.put(key, values);
        }
        List<Object[]> entries = new ArrayList<>();
        String snapshotId = UUID.randomUUID().toString();
        for (var root : byMember.get(context.root().getId())) {
            var found = new LinkedHashMap<Long, LinkedHashMap<String, Row>>();
            for (var member : context.members()) found.put(member.getId(), new LinkedHashMap<>());
            record Step(Long memberId, Row row) {}
            ArrayDeque<Step> pending = new ArrayDeque<>();
            found.get(context.root().getId()).put(keyText(root.key()), root);
            pending.add(new Step(context.root().getId(), root));
            int connectedRows = 1;
            while (!pending.isEmpty()) {
                var step = pending.removeFirst();
                for (var edge : context.edges()) {
                    if (!edge.fromId().equals(step.memberId())) continue;
                    Object raw = value(step.row().values(), edge.fromColumn());
                    if (raw == null) continue;
                    String join = edge.toId() + ":" + edge.toColumn().toLowerCase(Locale.ROOT);
                    for (var linked : joins.get(join).getOrDefault(joinValue(raw), List.of())) {
                        if (found.get(edge.toId()).putIfAbsent(keyText(linked.key()), linked) == null) {
                            if (++connectedRows > MAX_TOTAL_ROWS)
                                throw ApiException.conflict("A connected QA entity exceeds 10,000 rows; narrow its published filters");
                            pending.add(new Step(edge.toId(), linked));
                        }
                    }
                }
            }
            Map<Long, List<Map<String, Object>>> footprint = new LinkedHashMap<>();
            Map<Long, List<Map<String, Object>>> reviewed = new LinkedHashMap<>();
            for (var member : context.members()) {
                var rows = found.get(member.getId()).values();
                footprint.put(member.getId(), rows.stream().map(Row::key).toList());
                List<Map<String, Object>> values = new ArrayList<>();
                for (var row : rows) {
                    Map<String, Object> safe = new LinkedHashMap<>();
                    for (var field : context.allowed()) if (field.memberId().equals(member.getId())) {
                        Object item = value(row.values(), field.column());
                        if (item != null) safe.put(field.column(), item);
                    }
                    values.add(safe);
                }
                reviewed.put(member.getId(), values);
            }
            entries.add(new Object[]{snapshotId, rootId(root.key()), serialize(root.key()),
                    serialize(footprint), serialize(reviewed)});
        }
        jdbc.update("DELETE FROM self_service_qa_search_snapshots WHERE entity_id=? AND environment_id=?",
                entityId, environmentId);
        jdbc.update("INSERT INTO self_service_qa_search_snapshots "
                        + "(id,entity_id,environment_id,architecture_version,environment_revision,root_count,row_count) "
                        + "VALUES (?,?,?,?,?,?,?)", snapshotId, entityId, environmentId,
                context.architecture().currentVersionNo(), context.environment().revision(),
                entries.size(), totalRows);
        for (int from = 0; from < entries.size(); from += 500)
            jdbc.batchUpdate("INSERT INTO self_service_qa_search_roots "
                            + "(snapshot_id,root_id,root_key_json,footprint_json,reviewed_values_json) "
                            + "VALUES (?,?,?,?,?)", entries.subList(from, Math.min(from + 500, entries.size())));
        var actor = principal("datascope.manage");
        audit.log(actor.username(), "SELF_SERVICE_QA_INDEX_REFRESH", "entity=" + entityId
                + " environment=" + environmentId + " roots=" + entries.size());
        return indexStatus(entityId, environmentId);
    }

    private static String joinValue(Object value) {
        return value instanceof Number ? normalizedValue(String.valueOf(value)) : String.valueOf(value);
    }

    private static String rootId(Map<String, Object> key) {
        return UUID.nameUUIDFromBytes(keyText(key).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private String serialize(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception error) { throw ApiException.conflict("QA search snapshot could not be written"); }
    }

    private Map<String, Object> indexRow(Long entityId, Long environmentId) {
        var rows = jdbc.queryForList("SELECT * FROM self_service_qa_search_snapshots "
                + "WHERE entity_id=? AND environment_id=?", entityId, environmentId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> currentIndex(Long entityId, Long environmentId) {
        var row = indexRow(entityId, environmentId);
        if (row == null || instant(row.get("refreshed_at")).isBefore(Instant.now().minusSeconds(1800)))
            return null;
        var architecture = architectures.getWorkspace(entityId);
        var environment = environments.get(environmentId);
        if (!"PUBLISHED".equals(architecture.status())
                || !Objects.equals(architecture.publishedVersionNo(), architecture.currentVersionNo())
                || architecture.currentVersionNo() != ((Number) row.get("architecture_version")).intValue()
                || environment.revision() != ((Number) row.get("environment_revision")).intValue())
            return null;
        return row;
    }

    private static Instant instant(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof java.time.OffsetDateTime offset) return offset.toInstant();
        if (value instanceof Instant instant) return instant;
        throw ApiException.conflict("QA snapshot timestamp cannot be verified");
    }

    public SearchPreview search(SearchRequest request) {
        return search(request, false);
    }

    /** Re-read QA targets for a coordinated fulfillment; a stale index must not set its deficit. */
    public SearchPreview searchLive(SearchRequest request) {
        return search(request, true);
    }

    SearchRequest requestForPreview(String id) {
        return readRequest(previewRow(id));
    }

    private SearchPreview search(SearchRequest request, boolean forceLive) {
        AccessPrincipal actor = principal("datascope.read");
        validate(request);
        Inspected inspected = forceLive ? inspectLive(request) : inspect(request);
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO self_service_find_fill_previews "
                            + "(id,owner_user_id,entity_id,architecture_version,environment_id,request_json,"
                            + "footprint_json,near_matches_json,found_count,matching_count,already_reserved_count,"
                            + "requested_count,index_snapshot_id,status) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'PREVIEW')",
                    id, actor.userId(), request.entityId(), inspected.version(), request.environmentId(),
                    json.writeValueAsString(request), json.writeValueAsString(inspected.footprints()),
                    json.writeValueAsString(inspected.nearMatches()),
                    inspected.footprints().size(), inspected.matching(), inspected.reserved(), request.count(),
                    inspected.indexSnapshotId());
        } catch (Exception error) { throw new IllegalStateException("Could not save the reviewed search preview", error); }
        audit.log(actor.username(), "SELF_SERVICE_SIT_SEARCH", "entity=" + request.entityId()
                + " environment=" + request.environmentId() + " preview=" + id
                + " available=" + inspected.footprints().size() + " shortfall="
                + Math.max(0, request.count() - inspected.footprints().size()));
        return response(id, request, inspected, "PREVIEW", null, null);
    }

    public SearchPreview get(String id) {
        var row = previewRow(id);
        SearchRequest request = readRequest(row);
        int found = ((Number) row.get("found_count")).intValue();
        Long reservationId = row.get("reservation_id") instanceof Number n ? n.longValue() : null;
        String status = String.valueOf(row.get("status"));
        Instant expiresAt = null;
        if (reservationId != null) {
            var reservation = reservations.detail(reservationId).reservation();
            expiresAt = reservation.getExpiresAt();
            if ("RESERVED".equals(status)) {
                if (!"ACTIVE".equals(reservation.getStatus())) status = reservation.getStatus();
                else if (expiresAt != null && !expiresAt.isAfter(Instant.now())) status = "EXPIRED";
            }
        }
        return new SearchPreview(id, request.entityId(), request.environmentId(),
                ((Number) row.get("architecture_version")).intValue(), request.count(), found,
                Math.max(0, request.count() - found),
                ((Number) row.get("matching_count")).intValue(),
                ((Number) row.get("already_reserved_count")).intValue(), status,
                row.get("index_snapshot_id") == null
                        ? "Live, bounded search of the registered QA target using reviewed non-PII fields."
                        : "Refreshed QA snapshot; selected records are rechecked live before reservation or adjustment.",
                reservationId, (String) row.get("generation_id"), expiresAt,
                readNearMatches(row));
    }

    public List<SearchPreview> mine() {
        AccessPrincipal actor = principal("datascope.read");
        return jdbc.queryForList("SELECT id FROM self_service_find_fill_previews WHERE owner_user_id=? "
                + "ORDER BY created_at DESC LIMIT 30", actor.userId()).stream()
                .map(row -> get(String.valueOf(row.get("id")))).toList();
    }

    /** A preview is single-use; a new search is required if data or reservations changed. */
    @Transactional
    public SearchPreview reserve(String id) {
        principal("reservation.manage");
        var row = previewRow(id);
        if (!"PREVIEW".equals(row.get("status"))) throw ApiException.conflict("This preview was already used");
        Object storedTime = row.get("created_at");
        Instant created;
        if (storedTime instanceof java.sql.Timestamp timestamp) created = timestamp.toInstant();
        else if (storedTime instanceof java.time.OffsetDateTime offset) created = offset.toInstant();
        else if (storedTime instanceof Instant instant) created = instant;
        else throw ApiException.conflict("Search preview timestamp cannot be verified");
        if (created.isBefore(Instant.now().minusSeconds(30 * 60)))
            throw ApiException.conflict("Search preview expired. Search the environment again before reserving");
        SearchRequest request = readRequest(row);
        requireCurrentSnapshot(row, request);
        Inspected fresh = row.get("index_snapshot_id") == null
                ? inspectLive(request) : inspectFrozenSelection(request, row);
        if (fresh.version() != ((Number) row.get("architecture_version")).intValue())
            throw ApiException.conflict("The published architecture changed. Search again");
        List<Map<Long, List<Map<String, Object>>>> expected = parse(row.get("footprint_json"),
                new com.fasterxml.jackson.core.type.TypeReference<>() {});
        if (expected.size() != fresh.footprints().size())
            throw ApiException.conflict("Matching or reserved test records changed. Search again before reserving");
        for (int i = 0; i < expected.size(); i++)
            if (!sameFootprint(expected.get(i), fresh.footprints().get(i)))
                throw ApiException.conflict("Matching or reserved test records changed. Search again before reserving");
        List<Map<Long, List<Map<String, Object>>>> frozen = fresh.footprints();
        if (frozen.isEmpty()) throw ApiException.conflict("No available records to reserve; review a fill option");
        var detail = entities.getDetail(request.entityId());
        Map<Long, List<Map<String, Object>>> combined = new LinkedHashMap<>();
        for (var member : detail.members()) combined.put(member.getId(), new ArrayList<>());
        for (var footprint : frozen) footprint.forEach((member, keys) -> {
            var target = combined.get(member);
            if (target == null) throw ApiException.conflict("An entity member changed since the search");
            for (var key : keys) if (!target.contains(key)) target.add(key);
        });
        var reservation = reservations.reserveExact(request.entityId(),
                new BusinessEntityReservationService.ReservationRequest(
                        "Self-Service / " + id.substring(0, 8), null, null, null,
                        request.scenario(), null, null, frozen.size(), request.holdHours(),
                        "BLOCK", null, null, false, null, request.environmentId()), combined);
        if (jdbc.update("UPDATE self_service_find_fill_previews SET status='RESERVED',reservation_id=?,"
                        + "updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PREVIEW'",
                reservation.reservation().getId(), id) != 1)
            throw ApiException.conflict("Search preview was consumed concurrently");
        return get(id);
    }

    @Transactional
    public SearchPreview release(String id) {
        principal("reservation.manage");
        var row = previewRow(id);
        if (!"RESERVED".equals(row.get("status")) || !(row.get("reservation_id") instanceof Number number))
            throw ApiException.conflict("This request has no active reservation to release");
        reservations.release(number.longValue());
        jdbc.update("UPDATE self_service_find_fill_previews SET status='RELEASED',updated_at=CURRENT_TIMESTAMP "
                + "WHERE id=? AND status='RESERVED'", id);
        return get(id);
    }

    public SearchPreview extend(String id, int hours) {
        principal("reservation.manage");
        var row = previewRow(id);
        if (!"RESERVED".equals(row.get("status")) || !(row.get("reservation_id") instanceof Number number))
            throw ApiException.conflict("This request has no active reservation to extend");
        reservations.extend(number.longValue(), hours);
        return get(id);
    }

    /** A bounded tester-facing record manifest; it contains IDs and lineage, never unmasked row payloads. */
    public byte[] reservationManifest(String id) {
        principal("reservation.manage");
        var row = previewRow(id);
        if (!(row.get("reservation_id") instanceof Number number))
            throw ApiException.conflict("Reserve records before downloading their manifest");
        var detail = reservations.detail(number.longValue());
        var members = entities.getDetail(((Number) row.get("entity_id")).longValue()).members();
        StringBuilder csv = new StringBuilder("reservation_id,environment_id,entity_id,application,schema,table,key_columns,key_values,status,expires_at\r\n");
        for (var member : detail.members()) {
            String application = members.stream().filter(item -> Objects.equals(item.getId(), member.getEntityMemberId()))
                    .map(item -> Objects.toString(item.getSystemName(), "")).findFirst().orElse("");
            List<Map<String, Object>> keys;
            try { keys = json.readValue(member.getRowKeysJson(), new com.fasterxml.jackson.core.type.TypeReference<>() {}); }
            catch (Exception error) { throw ApiException.conflict("Reservation key evidence cannot be exported"); }
            for (var key : keys) {
                for (Object value : List.of(number.longValue(), row.get("environment_id"), row.get("entity_id"),
                        application, Objects.toString(member.getSchemaName(), ""),
                        Objects.toString(member.getTableName(), ""), Objects.toString(member.getKeyColumns(), ""),
                        jsonString(key), detail.reservation().getStatus(),
                        Objects.toString(detail.reservation().getExpiresAt(), "")))
                    csv.append(csvCell(value)).append(',');
                csv.setLength(csv.length() - 1);
                csv.append("\r\n");
            }
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String csvCell(Object raw) {
        String value = Objects.toString(raw, "");
        if (!value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private String jsonString(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception error) { throw ApiException.conflict("Reservation key evidence cannot be exported"); }
    }

    /** Creates a separately reviewed generation design for the exact shortfall; it never auto-launches. */
    public Map<String, Object> proposeGeneration(String id) {
        principal("synthetic.run");
        var row = previewRow(id);
        SearchRequest request = readRequest(row);
        int shortage = Math.max(0, request.count() - ((Number) row.get("found_count")).intValue());
        var topUp = topUpForPreview(id);
        if (topUp != null) {
            if (Set.of("SUCCEEDED", "COMMITTED").contains(topUp.status()))
                shortage = Math.max(0, shortage - topUp.plannedEntities());
            else if (!"BLOCKED".equals(topUp.status()) && !"FAILED".equals(topUp.status()))
                throw ApiException.conflict("Finish or reconcile the golden-copy top-up before generating the remaining shortfall");
            else if (topUp.steps().stream().anyMatch(step -> step.executionRunId() != null))
                throw ApiException.conflict("A failed top-up may have written target rows; reconcile it before generating more");
        }
        if (shortage == 0) throw ApiException.conflict("No shortfall remains in this search preview");
        if (row.get("generation_id") != null) return Map.of("generationId", row.get("generation_id"));
        // A search inspects complete connected footprints, so a shortfall must propose the whole entity.
        // The requester may remove optional tables during the separate generation review.
        String scenario = "Generate " + shortage + " root records as a complete entity for: " + request.scenario();
        var design = generation.preview(new SelfServiceArchitectureGenerationService.PreviewRequest(
                scenario.substring(0, Math.min(3000, scenario.length())), request.entityId(), shortage,
                null, null, null, false, request.environmentId()));
        jdbc.update("UPDATE self_service_find_fill_previews SET generation_id=?,updated_at=CURRENT_TIMESTAMP "
                + "WHERE id=? AND generation_id IS NULL", design.id(), id);
        return Map.of("generationId", get(id).generationId(), "status", design.status());
    }

    /** An explicit, frozen request to adjust one unreserved near match through a linked published flow. */
    public CandidateDetails candidateDetails(String previewId, String candidateId) {
        var preview = previewRow(previewId);
        var candidate = verifiedNearMatch(preview, candidateId);
        var context = context(readRequest(preview));
        List<CandidateRecord> records = new ArrayList<>();
        for (var member : context.members()) {
            for (var key : candidate.footprint().getOrDefault(member.getId(), List.of())) {
                if (records.size() >= 100)
                    throw ApiException.conflict("This connected QA record is too large to review here. Narrow the search");
                var row = candidate.found().get(member.getId()).values().stream()
                        .filter(item -> sameKey(item.key(), key)).findFirst().orElseThrow();
                Map<String, String> reviewed = new LinkedHashMap<>();
                for (var field : context.allowed()) if (field.memberId().equals(member.getId())
                        && field.reviewedNonPii()) {
                    Object value = value(row.values(), field.column());
                    if (value != null) reviewed.put(field.label(), String.valueOf(value)
                            .substring(0, Math.min(200, String.valueOf(value).length())));
                }
                records.add(new CandidateRecord(member.getId(), member.getApplicationId(),
                        member.getTableName(), key, Map.copyOf(reviewed)));
            }
        }
        return new CandidateDetails(candidateId, candidate.root().key(), List.copyOf(records));
    }

    @Transactional
    public AdjustmentPlan requestAdjustment(String previewId, AdjustmentRequest request) {
        AccessPrincipal actor = principal("provision.run");
        var preview = previewRow(previewId);
        jdbc.queryForObject("SELECT id FROM self_service_find_fill_previews WHERE id=? FOR UPDATE",
                String.class, previewId);
        var existing = adjustmentRow(previewId);
        if (existing != null) return adjustment(existing);
        if (request == null || request.candidateId() == null || request.flowId() == null
                || request.inputs() == null || !request.inputs().isObject())
            throw ApiException.bad("Choose a near match, a published application flow and reviewed inputs");
        if (((Number) preview.get("requested_count")).intValue()
                <= ((Number) preview.get("found_count")).intValue())
            throw ApiException.conflict("No shortfall remains in this search");
        requireSamePublishedArchitecture(preview);
        SearchRequest search = readRequest(preview);
        requireCurrentSnapshot(preview, search);
        var candidate = readNearMatches(preview).stream()
                .filter(item -> item.id().equals(request.candidateId())).findFirst()
                .orElseThrow(() -> ApiException.bad("Choose a near match from this search preview"));
        var live = verifiedNearMatch(preview, candidate.id());
        var flow = flows.get(request.flowId());
        if (!Objects.equals(flow.get("entityId"), search.entityId())
                || !"GENERATE".equals(flow.get("kind"))
                || !"PUBLISHED".equals(flow.get("status"))
                || !Objects.equals(flow.get("version"), flow.get("publishedVersion")))
            throw ApiException.bad("Choose a current published application flow linked to this architecture");
        JsonNode definition = (JsonNode) flow.get("definition");
        JsonNode declared = definition.path("inputs");
        requireBoundInput(declared, request.inputs(), "environmentId", search.environmentId());
        List<String> immutableBindings = new ArrayList<>(List.of("environmentId"));
        for (var key : candidate.rootKey().entrySet()) {
            String inputName = null;
            for (var name = declared.fieldNames(); name.hasNext();) {
                String next = name.next();
                if (canonical(next).equals(canonical(key.getKey()))) { inputName = next; break; }
            }
            if (inputName == null && candidate.rootKey().size() == 1 && declared.has("id")) inputName = "id";
            if (inputName == null)
                throw ApiException.bad("The application flow must declare an input for root key " + key.getKey());
            requireBoundInput(declared, request.inputs(), inputName, key.getValue());
            immutableBindings.add(inputName);
        }
        JsonNode candidateBindings = definition.path("candidateBindings");
        var context = context(search);
        Map<Long, Map<String, String>> connectedKeys = new LinkedHashMap<>();
        if (candidateBindings.isObject()) for (var binding = candidateBindings.fields(); binding.hasNext();) {
            var entry = binding.next();
            String inputName = entry.getKey();
            if (immutableBindings.contains(inputName))
                throw ApiException.bad("A connected-record binding cannot replace a root or environment binding");
            JsonNode location = entry.getValue();
            var matchingMembers = context.members().stream().filter(member ->
                    Objects.equals(member.getApplicationId(), location.path("applicationId").asText())
                    && Objects.equals(member.getTableName(), location.path("table").asText())).toList();
            if (matchingMembers.size() != 1)
                throw ApiException.bad("A connected-record binding must identify one architecture member");
            var member = matchingMembers.get(0);
            String column = location.path("column").asText();
            if (member.getKeyColumns() == null || !Arrays.stream(member.getKeyColumns().split(","))
                    .map(String::trim).anyMatch(key -> key.equalsIgnoreCase(column)))
                throw ApiException.bad("Connected-record binding must use a reviewed physical key column");
            if (!declared.has(inputName) || !request.inputs().hasNonNull(inputName))
                throw ApiException.bad("Flow input " + inputName + " must identify a connected record of the selected QA entity");
            connectedKeys.computeIfAbsent(member.getId(), ignored -> new LinkedHashMap<>())
                    .put(canonical(column), normalizedValue(request.inputs().get(inputName).asText()));
            immutableBindings.add(inputName);
        }
        for (var bound : connectedKeys.entrySet()) {
            var member = context.members().stream().filter(item -> item.getId().equals(bound.getKey()))
                    .findFirst().orElseThrow();
            var columns = Arrays.stream(member.getKeyColumns().split(","))
                    .map(String::trim).toList();
            if (!bound.getValue().keySet().containsAll(columns.stream()
                    .map(SelfServiceFindFillService::canonical).toList())
                    || live.footprint().getOrDefault(member.getId(), List.of()).stream().noneMatch(key ->
                    columns.stream().allMatch(column -> value(key, column) != null
                            && normalizedValue(String.valueOf(value(key, column)))
                            .equals(bound.getValue().get(canonical(column))))))
                throw ApiException.bad("Connected-record inputs must identify one complete physical row key in the selected QA entity");
        }
        for (var name = declared.fieldNames(); name.hasNext();) {
            String inputName = name.next();
            if (inputName.endsWith("Id") && !immutableBindings.contains(inputName))
                throw ApiException.bad("Flow input " + inputName + " needs an explicit connected-record binding");
        }
        if (!usesBoundWriteStep(definition.path("steps"), immutableBindings))
            throw ApiException.bad("The linked flow must use the QA environment and selected record key in a write step before it can adjust a near match");
        String clientId = "ffadj_" + UUID.randomUUID().toString().replace("-", "");
        var run = flows.requestRun(request.flowId(),
                new FlowStudioService.RunRequest(1, request.inputs(), clientId, false, null));
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO self_service_find_fill_adjustments "
                        + "(id,preview_id,owner_user_id,candidate_id,flow_id,run_id) VALUES (?,?,?,?,?,?)",
                id, previewId, actor.userId(), candidate.id(), request.flowId(), run.get("id"));
        audit.log(actor.username(), "SELF_SERVICE_QA_ADJUSTMENT_REQUESTED",
                "preview=" + previewId + " flow=" + request.flowId() + " run=" + run.get("id"));
        return new AdjustmentPlan(id, previewId, candidate.id(), request.flowId(),
                String.valueOf(run.get("id")), String.valueOf(run.get("status")), 1);
    }

    private LiveCandidate verifiedNearMatch(Map<String, Object> preview, String candidateId) {
        requireSamePublishedArchitecture(preview);
        SearchRequest search = readRequest(preview);
        requireCurrentSnapshot(preview, search);
        var expected = readNearMatches(preview).stream()
                .filter(item -> item.id().equals(candidateId)).findFirst()
                .orElseThrow(() -> ApiException.bad("Choose a near match from this search preview"));
        var context = context(search);
        var live = liveCandidate(context, expected.rootKey());
        if (live == null || matches(context.selection(), live.found())
                || !reservations.available(search.entityId(), search.environmentId(),
                        live.footprint(), context.routes()))
            throw ApiException.conflict("Near-match record changed or became reserved. Refresh and search again");
        var checked = nearMatch(live.root(), context.selection(), live.found());
        if (!checked.id().equals(expected.id()) || !checked.rootKey().equals(expected.rootKey())
                || !checked.unmetCriteria().equals(expected.unmetCriteria()))
            throw ApiException.conflict("Near-match criteria changed. Refresh and search again");
        if (preview.get("index_snapshot_id") != null) {
            var indexed = jdbc.queryForList("SELECT footprint_json FROM self_service_qa_search_roots "
                    + "WHERE snapshot_id=? AND root_id=?", preview.get("index_snapshot_id"), rootId(expected.rootKey()));
            if (indexed.size() != 1 || !sameFootprint(live.footprint(), parse(indexed.get(0).get("footprint_json"),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<Long, List<Map<String, Object>>>>() {})))
                throw ApiException.conflict("Connected QA record keys changed. Refresh the index and search again");
        }
        return live;
    }

    public AdjustmentPlan adjustmentForPreview(String previewId) {
        previewRow(previewId);
        var row = adjustmentRow(previewId);
        if (row == null) throw ApiException.notFound("No application adjustment was requested for this search");
        return adjustment(row);
    }

    private Map<String, Object> adjustmentRow(String previewId) {
        var rows = jdbc.queryForList("SELECT * FROM self_service_find_fill_adjustments WHERE preview_id=?",
                previewId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private AdjustmentPlan adjustment(Map<String, Object> row) {
        String runId = String.valueOf(row.get("run_id"));
        var run = flows.getRun(runId);
        return new AdjustmentPlan(String.valueOf(row.get("id")), String.valueOf(row.get("preview_id")),
                String.valueOf(row.get("candidate_id")), String.valueOf(row.get("flow_id")),
                runId, String.valueOf(run.get("status")), 1);
    }

    private static void requireBoundInput(JsonNode declared, JsonNode supplied, String name, Object expected) {
        if (!declared.has(name) || !supplied.has(name) || supplied.get(name).isNull()
                || !Objects.equals(normalizedValue(supplied.get(name).asText()),
                        normalizedValue(String.valueOf(expected))))
            throw ApiException.bad("The flow input " + name + " must identify the selected QA environment or exact near-match record");
    }

    private static String canonical(String name) {
        return name.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }

    private static String normalizedValue(String raw) {
        try { return new BigDecimal(raw).stripTrailingZeros().toPlainString(); }
        catch (NumberFormatException ignored) { return raw; }
    }

    public TopUpPlan topUp(String id) {
        previewRow(id);
        TopUpPlan plan = topUpForPreview(id);
        if (plan == null) throw ApiException.notFound("No golden-copy top-up is planned for this search");
        return plan;
    }

    /** Plan immutable, masked capsule versions and lifecycle previews against registered QA routes. */
    public TopUpPlan planTopUp(String id) {
        AccessPrincipal actor = principal("datascope.manage");
        var row = previewRow(id);
        if (topUpForPreview(id) != null) throw ApiException.conflict("A golden-copy plan already exists for this search");
        requireSamePublishedArchitecture(row);
        SearchRequest request = readRequest(row);
        int shortfall = Math.max(0, request.count() - ((Number) row.get("found_count")).intValue());
        if (shortfall == 0) throw ApiException.conflict("This search has no shortfall to fill");
        var environment = environments.authorize(request.environmentId(), EnvironmentService.Action.CLONE,
                shortfall, null);
        var detail = entities.getDetail(request.entityId());
        var routes = routes(detail.members(), environment);
        var root = member(detail.members(), architectures.getWorkspace(request.entityId()).root().sliceId(),
                architectures.getWorkspace(request.entityId()).root().table());
        var rootRoute = routes.get(root.getId());
        List<BusinessEntityLifecycleService.TargetRoute> targetRoutes = targetRoutes(detail.members(), routes);
        ObjectNode parametersNode = json.createObjectNode().put("count", shortfall);
        parametersNode.set("selection", json.valueToTree(request.selection() == null
                ? new EntityParameterIndexService.Selection(List.of(), Map.of()) : request.selection()));
        IndexedExtractService.Manifest manifest = extracts.freeze(request.entityId(), parametersNode);
        extracts.download(manifest, id); // Require complete masked fragments before lifecycle previews.
        List<TopUpStep> steps = new ArrayList<>();
        for (var captured : manifest.capsules()) {
            var result = lifecycle.clone(captured.instanceId(),
                    new BusinessEntityLifecycleService.CloneRequest(captured.versionNo(), 1,
                            rootRoute.dataSourceId(), rootRoute.schemaName(), targetRoutes,
                            true, false, null, request.environmentId()));
            steps.add(new TopUpStep(captured.instanceId(), captured.versionNo(), result.runId(), null,
                    result.status(), result.message()));
            if (!"PLANNED".equals(result.status())) break;
        }
        String status = steps.size() == manifest.capsules().size()
                && steps.stream().allMatch(step -> "PLANNED".equals(step.status())) ? "PREVIEW" : "BLOCKED";
        TopUpPlan plan = new TopUpPlan(UUID.randomUUID().toString(), id, manifest.capsules().size(),
                status, manifest, List.copyOf(steps), status.equals("PREVIEW")
                ? "Review the masked golden-copy versions and target clone previews before executing"
                : "A clone preview was blocked; no target rows were written");
        try {
            jdbc.update("INSERT INTO self_service_find_fill_topups(id,preview_id,owner_user_id,status,plan_json) "
                    + "VALUES (?,?,?,?,?)", plan.id(), id, actor.userId(), status, json.writeValueAsString(plan));
        } catch (Exception error) { throw new IllegalStateException("Could not save golden-copy preview", error); }
        audit.log(actor.username(), "SELF_SERVICE_GOLDEN_TOPUP_PREVIEW", "preview=" + id
                + " plan=" + plan.id() + " count=" + plan.plannedEntities() + " status=" + status);
        return plan;
    }

    /** Single-use execution. A partial or uncertain child is preserved for reconciliation, never replayed. */
    public TopUpPlan executeTopUp(String id) {
        AccessPrincipal actor = principal("datascope.manage");
        var preview = previewRow(id);
        TopUpPlan plan = topUp(id);
        if (!"PREVIEW".equals(plan.status())) throw ApiException.conflict("This golden-copy preview is not executable");
        requireSamePublishedArchitecture(preview);
        SearchRequest request = readRequest(preview);
        var environment = environments.authorize(request.environmentId(), EnvironmentService.Action.CLONE,
                plan.plannedEntities(), null);
        var detail = entities.getDetail(request.entityId());
        var routes = routes(detail.members(), environment);
        var root = member(detail.members(), architectures.getWorkspace(request.entityId()).root().sliceId(),
                architectures.getWorkspace(request.entityId()).root().table());
        var rootRoute = routes.get(root.getId());
        List<BusinessEntityLifecycleService.TargetRoute> targetRoutes = targetRoutes(detail.members(), routes);
        extracts.download(plan.manifest(), id); // Fingerprints, grants and completeness checked again.
        if (jdbc.update("UPDATE self_service_find_fill_topups SET status='RUNNING',updated_at=CURRENT_TIMESTAMP "
                + "WHERE id=? AND owner_user_id=? AND status='PREVIEW'", plan.id(), actor.userId()) != 1)
            throw ApiException.conflict("Golden-copy preview was already consumed");
        List<TopUpStep> completed = new ArrayList<>();
        String status = "SUCCEEDED";
        for (var step : plan.steps()) {
            try {
                var result = lifecycle.clone(step.capsuleId(),
                        new BusinessEntityLifecycleService.CloneRequest(step.versionNo(), 1,
                                rootRoute.dataSourceId(), rootRoute.schemaName(), targetRoutes,
                                false, false, step.previewRunId(), request.environmentId()));
                completed.add(new TopUpStep(step.capsuleId(), step.versionNo(), step.previewRunId(),
                        result.runId(), result.status(), result.message()));
                if (!Set.of("SUCCEEDED", "COMMITTED").contains(result.status())) {
                    status = "UNCERTAIN".equals(result.status()) ? "UNCERTAIN"
                            : completed.size() > 1 ? "PARTIAL" : "FAILED";
                    break;
                }
                if ("COMMITTED".equals(result.status())) status = "COMMITTED";
            } catch (Exception uncertain) {
                completed.add(new TopUpStep(step.capsuleId(), step.versionNo(), step.previewRunId(),
                        null, "UNCERTAIN", "Inspect the lifecycle run before any retry"));
                status = "UNCERTAIN";
                break;
            }
            saveTopUp(new TopUpPlan(plan.id(), id, plan.plannedEntities(), "RUNNING", plan.manifest(),
                    List.copyOf(completed), "Execution in progress"));
        }
        if (completed.size() < plan.steps().size() && "SUCCEEDED".equals(status)) status = "PARTIAL";
        TopUpPlan result = new TopUpPlan(plan.id(), id, plan.plannedEntities(), status,
                plan.manifest(), List.copyOf(completed),
                Set.of("SUCCEEDED", "COMMITTED").contains(status)
                        ? "New QA identities were cloned; search the environment again to reserve them"
                        : "Review every child outcome and reconcile uncertain writes before another attempt");
        saveTopUp(result);
        audit.log(actor.username(), "SELF_SERVICE_GOLDEN_TOPUP", "preview=" + id
                + " plan=" + plan.id() + " status=" + status);
        return result;
    }

    private void saveTopUp(TopUpPlan plan) {
        try { jdbc.update("UPDATE self_service_find_fill_topups SET status=?,plan_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                plan.status(), json.writeValueAsString(plan), plan.id()); }
        catch (Exception error) { throw new IllegalStateException("Could not persist golden-copy execution evidence", error); }
    }

    private TopUpPlan topUpForPreview(String previewId) {
        var rows = jdbc.queryForList("SELECT plan_json,status FROM self_service_find_fill_topups WHERE preview_id=?", previewId);
        if (rows.isEmpty()) return null;
        try {
            TopUpPlan stored = json.readValue(String.valueOf(rows.get(0).get("plan_json")), TopUpPlan.class);
            return new TopUpPlan(stored.id(), stored.previewId(), stored.plannedEntities(),
                    String.valueOf(rows.get(0).get("status")), stored.manifest(), stored.steps(), stored.message());
        }
        catch (Exception error) { throw ApiException.conflict("Stored golden-copy plan cannot be read"); }
    }

    private void requireSamePublishedArchitecture(Map<String, Object> row) {
        var architecture = architectures.getWorkspace(((Number) row.get("entity_id")).longValue());
        if (!"PUBLISHED".equals(architecture.status())
                || architecture.publishedVersionNo() == null
                || architecture.currentVersionNo() != ((Number) row.get("architecture_version")).intValue())
            throw ApiException.conflict("The published Entity Architecture changed; search again before filling QA");
    }

    private List<BusinessEntityLifecycleService.TargetRoute> targetRoutes(
            List<BusinessEntityMemberEntity> members, Map<Long, EnvironmentService.Route> routes) {
        Map<Long, EnvironmentService.Route> bySource = new LinkedHashMap<>();
        for (var member : members) {
            var existing = bySource.putIfAbsent(member.getDataSourceId(), routes.get(member.getId()));
            if (existing != null && (!Objects.equals(existing.dataSourceId(), routes.get(member.getId()).dataSourceId())
                    || !Objects.equals(existing.schemaName(), routes.get(member.getId()).schemaName())))
                throw ApiException.conflict("Golden-copy cloning cannot route one source connection to two target schemas. Split the source route or use reviewed generation");
        }
        return bySource.entrySet().stream().map(entry -> new BusinessEntityLifecycleService.TargetRoute(
                entry.getKey(), entry.getValue().dataSourceId(), entry.getValue().schemaName())).toList();
    }

    private Inspected inspect(SearchRequest request) {
        var index = currentIndex(request.entityId(), request.environmentId());
        return index == null ? inspectLive(request) : inspectIndex(request, index);
    }

    private void requireCurrentSnapshot(Map<String, Object> preview, SearchRequest request) {
        if (preview.get("index_snapshot_id") == null) return;
        var current = currentIndex(request.entityId(), request.environmentId());
        if (current == null || !Objects.equals(String.valueOf(current.get("id")),
                String.valueOf(preview.get("index_snapshot_id"))))
            throw ApiException.conflict("The QA search snapshot changed or expired. Search again before using this preview");
    }

    private Inspected inspectIndex(SearchRequest request, Map<String, Object> snapshot) {
        var context = context(request);
        List<Map<Long, List<Map<String, Object>>>> available = new ArrayList<>();
        List<NearMatch> nearMatches = new ArrayList<>();
        int matching = 0, reserved = 0;
        for (var indexed : jdbc.queryForList("SELECT root_key_json,footprint_json,reviewed_values_json "
                + "FROM self_service_qa_search_roots WHERE snapshot_id=? ORDER BY root_id",
                snapshot.get("id"))) {
            Map<String, Object> rootKey = parse(indexed.get("root_key_json"), new com.fasterxml.jackson.core.type.TypeReference<>() {});
            Map<Long, List<Map<String, Object>>> footprint = parse(indexed.get("footprint_json"), new com.fasterxml.jackson.core.type.TypeReference<>() {});
            Map<Long, List<Map<String, Object>>> values = parse(indexed.get("reviewed_values_json"), new com.fasterxml.jackson.core.type.TypeReference<>() {});
            Map<Long, LinkedHashMap<String, Row>> found = new LinkedHashMap<>();
            for (var member : context.members()) {
                var rows = new LinkedHashMap<String, Row>();
                int ordinal = 0;
                for (var fields : values.getOrDefault(member.getId(), List.of()))
                    rows.put(String.valueOf(ordinal++), new Row(fields, Map.of()));
                found.put(member.getId(), rows);
            }
            if (!matches(context.selection(), found)) {
                if (!context.selection().conditions().isEmpty() && reservations.available(request.entityId(),
                        request.environmentId(), footprint, context.routes()))
                    nearMatches.add(nearMatch(new Row(rootKey, rootKey), context.selection(), found));
                continue;
            }
            matching++;
            if (!reservations.available(request.entityId(), request.environmentId(), footprint, context.routes())) {
                reserved++;
                continue;
            }
            if (available.size() < request.count()) available.add(footprint);
        }
        nearMatches.sort(Comparator.comparingInt(NearMatch::matchedConditions).reversed()
                .thenComparing(NearMatch::id));
        return new Inspected(List.copyOf(available), List.copyOf(nearMatches.subList(0,
                Math.min(10, nearMatches.size()))), matching, reserved,
                context.architecture().currentVersionNo(), String.valueOf(snapshot.get("id")));
    }

    private Inspected inspectFrozenSelection(SearchRequest request, Map<String, Object> preview) {
        var context = context(request);
        List<Map<Long, List<Map<String, Object>>>> frozen = parse(preview.get("footprint_json"),
                new com.fasterxml.jackson.core.type.TypeReference<>() {});
        List<Map<Long, List<Map<String, Object>>>> verified = new ArrayList<>();
        for (var expected : frozen) {
            var roots = expected.get(context.root().getId());
            if (roots == null || roots.size() != 1)
                throw ApiException.conflict("Frozen QA root key is incomplete; search again");
            var live = liveCandidate(context, roots.get(0));
            if (live == null || !matches(context.selection(), live.found())
                    || !sameFootprint(live.footprint(), expected)
                    || !reservations.available(request.entityId(), request.environmentId(),
                            live.footprint(), context.routes()))
                throw ApiException.conflict("Indexed QA record changed or became reserved. Refresh and search again");
            verified.add(live.footprint());
        }
        return new Inspected(List.copyOf(verified), readNearMatches(preview),
                ((Number) preview.get("matching_count")).intValue(),
                ((Number) preview.get("already_reserved_count")).intValue(),
                context.architecture().currentVersionNo(), String.valueOf(preview.get("index_snapshot_id")));
    }

    private Inspected inspectFrozenNearMatch(SearchRequest request, NearMatch expected) {
        var context = context(request);
        var live = liveCandidate(context, expected.rootKey());
        if (live == null || matches(context.selection(), live.found())
                || !reservations.available(request.entityId(), request.environmentId(),
                        live.footprint(), context.routes()))
            throw ApiException.conflict("Near-match record changed or became reserved. Refresh and search again");
        var checked = nearMatch(live.root(), context.selection(), live.found());
        return new Inspected(List.of(), List.of(checked), 0, 0,
                context.architecture().currentVersionNo(), null);
    }

    private record LiveCandidate(Row root, Map<Long, LinkedHashMap<String, Row>> found,
                                 Map<Long, List<Map<String, Object>>> footprint) {}

    private LiveCandidate liveCandidate(SearchContext context, Map<String, Object> rootKey) {
        if (rootKey.isEmpty()) return null;
        var first = rootKey.entrySet().iterator().next();
        var candidates = readRows(context.root(), context.routes().get(context.root().getId()),
                context.targetSources().get(context.root().getId()), context.columns().get(context.root().getId()),
                context.filters().get(context.root().getId()), first.getKey(), first.getValue(),
                MAX_MEMBER_ROWS + 1);
        Row root = candidates.stream().filter(row -> sameKey(row.key(), rootKey)).findFirst().orElse(null);
        if (root == null) return null;
        Map<Long, LinkedHashMap<String, Row>> found = new LinkedHashMap<>();
        for (var member : context.members()) found.put(member.getId(), new LinkedHashMap<>());
        found.get(context.root().getId()).put(keyText(root.key()), root);
        traverse(context.members(), context.routes(), context.targetSources(), context.columns(),
                context.filters(), context.edges(), found);
        Map<Long, List<Map<String, Object>>> footprint = new LinkedHashMap<>();
        found.forEach((memberId, rows) -> footprint.put(memberId,
                rows.values().stream().map(Row::key).toList()));
        return new LiveCandidate(root, found, footprint);
    }

    private static boolean sameKey(Map<String, Object> actual, Map<String, Object> expected) {
        if (actual.size() != expected.size()) return false;
        for (var entry : expected.entrySet()) {
            Object value = value(actual, entry.getKey());
            Object frozen = entry.getValue();
            if (value == null || frozen == null) return false;
            if (value instanceof Number || frozen instanceof Number) {
                if (!normalizedValue(String.valueOf(value)).equals(normalizedValue(String.valueOf(frozen))))
                    return false;
            } else if (!String.valueOf(value).equals(String.valueOf(frozen))) return false;
        }
        return true;
    }

    private static boolean usesBoundWriteStep(JsonNode steps, List<String> names) {
        if (!steps.isArray()) return false;
        for (var step : steps) {
            if (!Set.of("POST", "PUT", "PATCH").contains(step.path("method").asText().toUpperCase(Locale.ROOT)))
                continue;
            String request = step.path("path").toString() + step.path("query") + step.path("body");
            if (names.stream().allMatch(name -> java.util.regex.Pattern.compile(
                    "\\{\\{\\s*input\\." + java.util.regex.Pattern.quote(name) + "\\s*}}")
                    .matcher(request).find())) return true;
        }
        return false;
    }

    private boolean sameFootprint(Map<Long, List<Map<String, Object>>> left,
                                  Map<Long, List<Map<String, Object>>> right) {
        if (!left.keySet().equals(right.keySet())) return false;
        for (var memberId : left.keySet()) {
            var a = left.get(memberId).stream().map(this::canonicalKey).sorted().toList();
            var b = right.get(memberId).stream().map(this::canonicalKey).sorted().toList();
            if (!a.equals(b)) return false;
        }
        return true;
    }

    private String canonicalKey(Map<String, Object> key) {
        var sorted = new TreeMap<String, Object>(String.CASE_INSENSITIVE_ORDER);
        sorted.putAll(key);
        return serialize(sorted);
    }

    private <T> T parse(Object stored, com.fasterxml.jackson.core.type.TypeReference<T> type) {
        try { return json.readValue(String.valueOf(stored), type); }
        catch (Exception error) { throw ApiException.conflict("Stored QA search evidence cannot be read"); }
    }

    private Inspected inspectLive(SearchRequest request) {
        var context = context(request);
        var environment = context.environment();
        var architecture = context.architecture();
        var members = context.members();
        var root = context.root();
        var routes = context.routes();
        var targetSources = context.targetSources();
        var selection = context.selection();
        var edges = context.edges();
        var columns = context.columns();
        var filters = context.filters();
        List<Map<Long, List<Map<String, Object>>>> available = new ArrayList<>();
        List<NearMatch> nearMatches = new ArrayList<>();
        int matching = 0, reserved = 0;
        var rootRoute = routes.get(root.getId());
        List<Row> roots = readRows(root, rootRoute, targetSources.get(root.getId()),
                columns.get(root.getId()), filters.get(root.getId()), null, null, MAX_ROOT_SCAN + 1);
        if (roots.size() > MAX_ROOT_SCAN)
            throw ApiException.conflict("More than 5,000 root records need inspection. Refresh the QA index or narrow the business criteria");
        for (Row candidate : roots) {
            Map<Long, LinkedHashMap<String, Row>> found = new LinkedHashMap<>();
            for (var m : members) found.put(m.getId(), new LinkedHashMap<>());
            found.get(root.getId()).put(keyText(candidate.key()), candidate);
            traverse(members, routes, targetSources, columns, filters, edges, found);
            Map<Long, List<Map<String, Object>>> footprint = new LinkedHashMap<>();
            found.forEach((memberId, rows) -> footprint.put(memberId,
                    rows.values().stream().map(Row::key).toList()));
            if (!matches(selection, found)) {
                if (!selection.conditions().isEmpty() && reservations.available(request.entityId(),
                        request.environmentId(), footprint, routes))
                    nearMatches.add(nearMatch(candidate, selection, found));
                continue;
            }
            matching++;
            if (!reservations.available(request.entityId(), request.environmentId(), footprint, routes)) {
                reserved++;
                continue;
            }
            if (available.size() < request.count()) available.add(footprint);
        }
        nearMatches.sort(Comparator.comparingInt(NearMatch::matchedConditions).reversed()
                .thenComparing(NearMatch::id));
        return new Inspected(List.copyOf(available), List.copyOf(nearMatches.subList(0,
                Math.min(10, nearMatches.size()))), matching, reserved, architecture.currentVersionNo(), null);
    }

    private SearchContext context(SearchRequest request) {
        var environment = environments.authorize(request.environmentId(), EnvironmentService.Action.READ,
                request.count(), null);
        var architecture = architectures.getWorkspace(request.entityId());
        if (!"PUBLISHED".equals(architecture.status()) || architecture.publishedVersionNo() == null
                || architecture.publishedVersionNo() != architecture.currentVersionNo())
            throw ApiException.conflict("Publish the current Entity Architecture before searching a test environment");
        var detail = entities.getDetail(request.entityId());
        if (architecture.root() == null) throw ApiException.bad("Entity Architecture needs a root table");
        var members = detail.members();
        var root = member(members, architecture.root().sliceId(), architecture.root().table());
        Map<Long, EnvironmentService.Route> routes = routes(members, environment);
        Map<Long, DataSourceEntity> targetSources = new HashMap<>();
        for (var route : routes.entrySet()) targetSources.put(route.getKey(), sources.get(route.getValue().dataSourceId()));
        List<EntityParameterIndexService.Field> allowed = parameters.reviewedFields(request.entityId());
        var selection = selection(request.selection(), allowed, members);
        List<Edge> edges = edges(architecture.relationships(), members);
        Set<Long> connected = new HashSet<>(Set.of(root.getId()));
        for (int i = 0; i < members.size(); i++) for (var edge : edges)
            if (connected.contains(edge.fromId())) connected.add(edge.toId());
        if (connected.size() != members.size())
            throw ApiException.conflict("Every entity member needs a published relationship path from the root before exact reservation");
        Map<Long, Set<String>> columns = columns(members, edges, selection);
        Map<Long, String> filters = new HashMap<>();
        for (var member : members) {
            String filter = member.getCompiledFilterExpr();
            if (filter != null && !filter.isBlank()) { SubsetService.guardFilter(filter); filters.put(member.getId(), filter); }
        }
        return new SearchContext(environment, architecture, members, root, routes, targetSources,
                allowed, selection, edges, columns, filters);
    }

    private void traverse(List<BusinessEntityMemberEntity> members,
                          Map<Long, EnvironmentService.Route> routes, Map<Long, DataSourceEntity> targets,
                          Map<Long, Set<String>> columns, Map<Long, String> filters, List<Edge> edges,
                          Map<Long, LinkedHashMap<String, Row>> found) {
        int total = 1;
        Map<Long, BusinessEntityMemberEntity> memberById = members.stream()
                .collect(Collectors.toMap(BusinessEntityMemberEntity::getId, member -> member));
        // Cyclic relationships are valid. Each directed edge needs each discovered source row once;
        // re-querying all earlier rows on every pass makes multi-table graphs unnecessarily slow.
        Map<Edge, Set<String>> visited = new HashMap<>();
        boolean changed;
        do {
            changed = false;
            for (var edge : edges) {
                var sourceRows = new ArrayList<>(found.get(edge.fromId()).values());
                var targetRows = found.get(edge.toId());
                var target = memberById.get(edge.toId());
                Set<String> processed = visited.computeIfAbsent(edge, ignored -> new HashSet<>());
                for (var sourceRow : sourceRows) {
                    if (!processed.add(keyText(sourceRow.key()))) continue;
                    Object value = value(sourceRow.values(), edge.fromColumn());
                    if (value == null) continue;
                    for (var row : readRows(target, routes.get(target.getId()), targets.get(target.getId()),
                            columns.get(target.getId()), filters.get(target.getId()), edge.toColumn(), value,
                            MAX_MEMBER_ROWS + 1)) {
                        if (targetRows.putIfAbsent(keyText(row.key()), row) == null) {
                            changed = true;
                            if (++total > MAX_TOTAL_ROWS || targetRows.size() > MAX_MEMBER_ROWS)
                                throw ApiException.conflict("Connected test data exceeds the bounded inspection limit; narrow the request");
                        }
                    }
                }
            }
        } while (changed);
    }

    private List<Row> readRows(BusinessEntityMemberEntity member, EnvironmentService.Route route,
                               DataSourceEntity source, Set<String> columns, String filter,
                               String joinColumn, Object joinValue, int max) {
        if (route == null || source == null) throw ApiException.bad("A target route is missing");
        String keyColumns = member.getKeyColumns();
        if (keyColumns == null || keyColumns.isBlank())
            throw ApiException.bad("Configure key columns on " + member.getTableName() + " before searching it");
        List<String> keys = Arrays.stream(keyColumns.split(",")).map(String::trim).toList();
        String sql = "SELECT " + columns.stream().map(column -> BusinessEntitySql.identifier(source, column))
                .reduce((a, b) -> a + "," + b).orElseThrow()
                + " FROM " + BusinessEntitySql.name(source, route.schemaName(), member.getTableName())
                + " WHERE 1=1" + (filter == null ? "" : " AND (" + filter + ")")
                + (joinColumn == null ? "" : " AND " + BusinessEntitySql.identifier(source, joinColumn) + "=?");
        List<Row> result = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        try (Connection connection = connections.open(source)) {
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(30);
            statement.setMaxRows(max);
            if (joinColumn != null) bindJoin(statement, joinValue);
            try (ResultSet rows = statement.executeQuery()) {
                ResultSetMetaData metadata = rows.getMetaData();
                while (rows.next()) {
                    Map<String, Object> values = new LinkedHashMap<>();
                    for (int i = 1; i <= metadata.getColumnCount(); i++)
                        values.put(metadata.getColumnLabel(i), rows.getObject(i));
                    Map<String, Object> key = new LinkedHashMap<>();
                    for (String column : keys) {
                        Object item = value(values, column);
                        if (item == null) throw ApiException.conflict("Target row has a null business key in " + member.getTableName());
                        key.put(column, item);
                    }
                    if (!seenKeys.add(keyText(key)))
                        throw ApiException.conflict("Configured key columns are not unique in test table "
                                + member.getTableName() + ". Set its physical primary key in the Entity Architecture member before searching or reserving");
                    result.add(new Row(values, key));
                }
            }
            }
        } catch (ApiException error) { throw error; }
        catch (Exception error) { throw ApiException.conflict("Could not inspect the registered test target "
                + member.getTableName() + ". Check its schema, grants and published filters"); }
        return result;
    }

    /** Bind according to the target column, since a relationship may cross Oracle and PostgreSQL. */
    private static void bindJoin(PreparedStatement statement, Object value) throws java.sql.SQLException {
        int type;
        try { type = statement.getParameterMetaData().getParameterType(1); }
        catch (java.sql.SQLException unsupported) { statement.setObject(1, value); return; }
        switch (type) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR ->
                    statement.setString(1, value instanceof Number
                            ? new BigDecimal(String.valueOf(value)).stripTrailingZeros().toPlainString()
                            : String.valueOf(value));
            case Types.INTEGER, Types.SMALLINT, Types.TINYINT, Types.BIGINT, Types.NUMERIC, Types.DECIMAL -> {
                try { statement.setBigDecimal(1, new BigDecimal(String.valueOf(value))); }
                catch (NumberFormatException mismatch) { throw ApiException.conflict("Published relationship joins incompatible target key types"); }
            }
            default -> statement.setObject(1, value);
        }
    }

    private static Object value(Map<String, Object> row, String column) {
        for (var entry : row.entrySet()) if (entry.getKey().equalsIgnoreCase(column)) return entry.getValue();
        return null;
    }

    private static String keyText(Map<String, Object> key) {
        var normalized = new TreeMap<String, String>();
        key.forEach((name, value) -> normalized.put(name.toLowerCase(Locale.ROOT), String.valueOf(value)));
        return normalized.toString();
    }

    private Map<Long, Set<String>> columns(List<BusinessEntityMemberEntity> members, List<Edge> edges,
                                           EntityParameterIndexService.Selection selection) {
        Map<Long, Set<String>> result = new HashMap<>();
        for (var member : members) {
            if (member.getKeyColumns() == null || member.getKeyColumns().isBlank())
                throw ApiException.bad("Configure key columns on " + member.getTableName());
            result.put(member.getId(), new LinkedHashSet<>(Arrays.stream(member.getKeyColumns().split(","))
                    .map(String::trim).toList()));
        }
        for (var edge : edges) { result.get(edge.fromId()).add(edge.fromColumn()); result.get(edge.toId()).add(edge.toColumn()); }
        for (var condition : selection.conditions()) result.get(condition.memberId()).add(condition.column());
        return result;
    }

    private EntityParameterIndexService.Selection selection(EntityParameterIndexService.Selection raw,
            List<EntityParameterIndexService.Field> allowed, List<BusinessEntityMemberEntity> members) {
        var selected = raw == null ? new EntityParameterIndexService.Selection(List.of(), Map.of()) : raw;
        List<EntityParameterIndexService.Condition> conditions = selected.conditions() == null ? List.of() : selected.conditions();
        Map<Long, Integer> minimum = selected.minimumMatchingRows() == null ? Map.of() : selected.minimumMatchingRows();
        if (conditions.size() > 30 || minimum.size() > members.size()) throw ApiException.bad("Too many business conditions");
        for (var condition : conditions) {
            if (condition == null || condition.value() == null || condition.value().length() > 200
                    || !Set.of("EQ", "NE").contains(condition.operator())
                    || allowed.stream().noneMatch(field -> Objects.equals(field.memberId(), condition.memberId())
                    && field.column().equalsIgnoreCase(condition.column())))
                throw ApiException.bad("Choose reviewed non-PII business fields and EQ/NE values");
        }
        for (var entry : minimum.entrySet()) if (entry.getValue() == null || entry.getValue() < 1
                || entry.getValue() > 500 || conditions.stream().noneMatch(c -> Objects.equals(c.memberId(), entry.getKey())))
            throw ApiException.bad("A related-row minimum must be 1 to 500 and have a matching condition");
        return new EntityParameterIndexService.Selection(conditions, minimum);
    }

    private boolean matches(EntityParameterIndexService.Selection selection,
                            Map<Long, LinkedHashMap<String, Row>> found) {
        Map<Long, List<EntityParameterIndexService.Condition>> grouped = new HashMap<>();
        for (var condition : selection.conditions()) grouped.computeIfAbsent(condition.memberId(), ignored -> new ArrayList<>()).add(condition);
        for (var group : grouped.entrySet()) {
            int count = 0;
            for (var row : found.get(group.getKey()).values()) if (group.getValue().stream().allMatch(condition -> {
                Object actual = value(row.values(), condition.column());
                boolean equal = actual != null && String.valueOf(actual).equals(condition.value());
                return "EQ".equals(condition.operator()) ? equal : actual != null && !equal;
            })) count++;
            if (count < selection.minimumMatchingRows().getOrDefault(group.getKey(), 1)) return false;
        }
        return true;
    }

    private NearMatch nearMatch(Row root, EntityParameterIndexService.Selection selection,
                               Map<Long, LinkedHashMap<String, Row>> found) {
        int satisfied = 0;
        List<String> unmet = new ArrayList<>();
        for (var condition : selection.conditions()) {
            int count = 0;
            for (var row : found.get(condition.memberId()).values()) {
                Object actual = value(row.values(), condition.column());
                boolean equal = actual != null && String.valueOf(actual).equals(condition.value());
                if ("EQ".equals(condition.operator()) ? equal : actual != null && !equal) count++;
            }
            int required = selection.minimumMatchingRows().getOrDefault(condition.memberId(), 1);
            if (count >= required) satisfied++;
            else unmet.add(condition.column() + " needs " + required + " matching row"
                    + (required == 1 ? "" : "s"));
        }
        if (unmet.isEmpty()) unmet.add("The conditions must match the same connected row");
        String id = UUID.nameUUIDFromBytes(keyText(root.key()).getBytes(StandardCharsets.UTF_8)).toString();
        return new NearMatch(id, Map.copyOf(root.key()), satisfied, selection.conditions().size(),
                List.copyOf(unmet));
    }

    private List<Edge> edges(List<EntityArchitectureService.Relationship> relationships,
                             List<BusinessEntityMemberEntity> members) {
        List<Edge> result = new ArrayList<>();
        for (var relation : relationships == null ? List.<EntityArchitectureService.Relationship>of() : relationships) {
            if (Boolean.FALSE.equals(relation.enabled()) || "NONE".equalsIgnoreCase(relation.preference())) continue;
            var parent = member(members, relation.parentSliceId(), relation.parentTable());
            var child = member(members, relation.childSliceId(), relation.childTable());
            result.add(new Edge(parent.getId(), relation.parentColumn(), child.getId(), relation.childColumn()));
            result.add(new Edge(child.getId(), relation.childColumn(), parent.getId(), relation.parentColumn()));
        }
        return result;
    }

    private BusinessEntityMemberEntity member(List<BusinessEntityMemberEntity> members, String app, String table) {
        var matches = members.stream().filter(member -> table != null && table.equalsIgnoreCase(member.getTableName())
                && app != null && (app.equals(member.getApplicationId()) || app.equals(member.getSystemName()))).toList();
        if (matches.size() != 1) throw ApiException.bad("Published relationship cannot identify one member for " + app + "." + table);
        return matches.get(0);
    }

    private Map<Long, EnvironmentService.Route> routes(List<BusinessEntityMemberEntity> members,
                                                        EnvironmentService.Environment environment) {
        Map<Long, EnvironmentService.Route> result = new LinkedHashMap<>();
        for (var member : members) {
            var matches = environment.connections().stream().filter(route ->
                    route.applicationKey().equals(member.getApplicationId())
                    || route.applicationKey().equals(member.getSystemName())).toList();
            if (matches.size() != 1) throw ApiException.bad("Register one test target for " + member.getSystemName());
            result.put(member.getId(), matches.get(0));
        }
        return result;
    }

    private void validate(SearchRequest request) {
        if (request == null || request.entityId() == null || request.environmentId() == null
                || request.count() == null || request.count() < 1 || request.count() > 1000
                || request.holdHours() == null || request.holdHours() < 1
                || request.scenario() == null || request.scenario().isBlank() || request.scenario().length() > 3000)
            throw ApiException.bad("Choose a published entity, test environment, 1–1000 records, hold time and purpose");
        environments.authorize(request.environmentId(), EnvironmentService.Action.RESERVE,
                request.count(), request.holdHours());
    }

    private AccessPrincipal principal(String permission) {
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Sign in first"));
        if (!actor.hasPermission(permission)) throw ApiException.forbidden("Missing permission: " + permission);
        return actor;
    }

    private Map<String, Object> previewRow(String id) {
        AccessPrincipal actor = principal("datascope.read");
        if (id == null || !id.matches("[0-9a-fA-F-]{36}")) throw ApiException.bad("Invalid preview ID");
        var rows = jdbc.queryForList("SELECT * FROM self_service_find_fill_previews WHERE id=? AND owner_user_id=?",
                id, actor.userId());
        if (rows.isEmpty()) throw ApiException.notFound("Search preview not found");
        return rows.get(0);
    }

    private SearchRequest readRequest(Map<String, Object> row) {
        try { return json.readValue(String.valueOf(row.get("request_json")), SearchRequest.class); }
        catch (Exception error) { throw ApiException.conflict("Stored search request cannot be read"); }
    }

    private List<NearMatch> readNearMatches(Map<String, Object> row) {
        try {
            String stored = Objects.toString(row.get("near_matches_json"), "[]");
            return json.readValue(stored, new com.fasterxml.jackson.core.type.TypeReference<>() {});
        } catch (Exception error) { throw ApiException.conflict("Stored near-match evidence cannot be read"); }
    }

    private SearchPreview response(String id, SearchRequest request, Inspected inspected,
                                   String status, Long reservation, String generationId) {
        int available = inspected.footprints().size();
        return new SearchPreview(id, request.entityId(), request.environmentId(), inspected.version(),
                request.count(), available, Math.max(0, request.count() - available),
                inspected.matching(), inspected.reserved(), status,
                inspected.indexSnapshotId() == null
                        ? "Live QA search, capped at 5,000 root records. Counts include complete connected footprints."
                        : "Refreshed QA snapshot; selected records are rechecked live before reservation or adjustment.",
                reservation, generationId, null, inspected.nearMatches());
    }
}
