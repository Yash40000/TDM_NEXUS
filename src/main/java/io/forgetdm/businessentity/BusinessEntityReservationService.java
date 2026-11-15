package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.GovernedReferenceGuard;
import io.forgetdm.subset.SubsetService;
import jakarta.transaction.Transactional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class BusinessEntityReservationService {
    private final BusinessEntityService entities;
    private final BusinessEntityReservationRepository reservations;
    private final BusinessEntityReservationMemberRepository reservationMembers;
    private final BusinessEntitySnapshotRepository snapshots;
    private final DataSourceService dataSources;
    private final ConnectionFactory connections;
    private final AuditService audit;
    private final BusinessEntityCapsuleService capsules;
    private final GovernedReferenceGuard references;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private io.forgetdm.environment.EnvironmentService environments;
    @org.springframework.beans.factory.annotation.Autowired
    public void setEnvironments(io.forgetdm.environment.EnvironmentService service) { environments=service; }

    public BusinessEntityReservationService(BusinessEntityService entities,
                                            BusinessEntityReservationRepository reservations,
                                            BusinessEntityReservationMemberRepository reservationMembers,
                                            BusinessEntitySnapshotRepository snapshots,
                                            DataSourceService dataSources,
                                            ConnectionFactory connections,
                                            AuditService audit,
                                            BusinessEntityCapsuleService capsules,
                                            GovernedReferenceGuard references) {
        this.entities = entities;
        this.reservations = reservations;
        this.reservationMembers = reservationMembers;
        this.snapshots = snapshots;
        this.dataSources = dataSources;
        this.connections = connections;
        this.audit = audit;
        this.capsules = capsules;
        this.references = references;
    }

    public record ReservationRequest(String name, Long snapshotId, String reservedBy, String ownerGroup,
                                     String purpose, String environment, String criteria, Integer count,
                                     Integer ttlHours, String conflictPolicy, List<Map<String, Object>> businessKeys,
                                     Map<String, String> memberCriteria,
                                     Boolean materializeCapsules, Long capsulePolicyId, Long environmentId) {
        public ReservationRequest(String n,Long s,String by,String g,String p,String e,String c,Integer count,Integer ttl,String conflict,
                                  List<Map<String,Object>> keys,Map<String,String> criteria,Boolean materialize,Long policy) {
            this(n,s,by,g,p,e,c,count,ttl,conflict,keys,criteria,materialize,policy,null);
        }
    }
    public record ReservationDetail(BusinessEntityReservationEntity reservation,
                                    List<BusinessEntityReservationMemberEntity> members) {}

    public List<BusinessEntityReservationEntity> list(Long entityId) {
        entities.getDetail(entityId);
        return reservations.findByEntityIdOrderByCreatedAtDesc(entityId);
    }

    public ReservationDetail detail(Long reservationId) {
        BusinessEntityReservationEntity r = get(reservationId);
        return new ReservationDetail(r, reservationMembers.findByReservationIdOrderByIdAsc(reservationId));
    }

    /** Read-only availability check for an inspected target footprint. The write path checks again under locks. */
    public boolean available(Long entityId, Long environmentId,
                             Map<Long, List<Map<String, Object>>> memberKeys,
                             Map<Long, io.forgetdm.environment.EnvironmentService.Route> routes) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        if (memberKeys == null || routes == null || memberKeys.size() != detail.members().size()
                || routes.size() != detail.members().size())
            throw ApiException.bad("Availability needs every member's inspected keys and target route");
        BusinessEntityMemberEntity root = rootMember(detail);
          if (detail.members().stream().anyMatch(member -> !memberKeys.containsKey(member.getId())
                  || memberKeys.get(member.getId()) == null))
              throw ApiException.bad("Availability needs inspected keys for every member");
        try {
            assertNoActiveConflict(entityId, environmentId, validateKeys(memberKeys.get(root.getId()),
                    keyColumns(root, detail.entity())));
            List<BusinessEntityReservationMemberEntity> wanted = new ArrayList<>();
            for (BusinessEntityMemberEntity member : detail.members()) {
                var route = routes.get(member.getId());
                if (route == null || route.dataSourceId() == null) throw ApiException.bad("Missing target route");
                var row = new BusinessEntityReservationMemberEntity();
                row.setDataSourceId(route.dataSourceId());
                row.setSchemaName(route.schemaName());
                row.setTableName(member.getTableName());
                row.setKeyColumns(keyColumns(member, detail.entity()));
                row.setRowKeysJson(writeJson(validateKeys(memberKeys.get(member.getId()), row.getKeyColumns())));
                wanted.add(row);
            }
            assertNoMemberConflict(wanted);
            return true;
        } catch (ApiException conflict) {
            if (conflict.getMessage() != null && conflict.getMessage().contains("active reservation")) return false;
            throw conflict;
        }
    }

    @Transactional
    public ReservationDetail reserve(Long entityId, ReservationRequest request) {
        return reserveInternal(entityId, request, null);
    }

    /** Reserve a previously inspected connected row set without sampling unrelated member rows. */
    @Transactional
    public ReservationDetail reserveExact(Long entityId, ReservationRequest request,
                                           Map<Long, List<Map<String, Object>>> memberKeys) {
        if (memberKeys == null || memberKeys.isEmpty())
            throw ApiException.bad("Exact reservation needs the inspected keys for every entity member");
        return reserveInternal(entityId, request, memberKeys);
    }

    private ReservationDetail reserveInternal(Long entityId, ReservationRequest request,
                                               Map<Long, List<Map<String, Object>>> exactMemberKeys) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        int count = Math.max(1, request == null || request.count() == null ? 1 : request.count());
        var environment=request==null || request.environmentId()==null || environments==null?null:
                environments.authorize(request.environmentId(),io.forgetdm.environment.EnvironmentService.Action.RESERVE,
                        Math.max(count,request.businessKeys()==null?0:request.businessKeys().size()),request.ttlHours()==null?24:request.ttlHours());
        if(environment!=null) {
            if(Boolean.TRUE.equals(request.materializeCapsules()))throw ApiException.bad("Capture target capsules separately; environment reservations do not capture source capsules");
            List<BusinessEntityMemberEntity> targetMembers=new ArrayList<>();
            for(var member:detail.members()) {
                var route=environment.connections().stream().filter(r->Objects.equals(r.applicationKey(),member.getSystemName())
                        || Objects.equals(r.applicationKey(),member.getApplicationId())).findFirst()
                        .orElseThrow(()->ApiException.bad("Register an environment route for application "+member.getSystemName()));
                var target=new BusinessEntityMemberEntity();org.springframework.beans.BeanUtils.copyProperties(member,target);
                target.setDataSourceId(route.dataSourceId());target.setSchemaName(route.schemaName());targetMembers.add(target);
            }
            detail=new BusinessEntityService.BusinessEntityDetail(detail.entity(),targetMembers,detail.primaryDatasetName(),detail.dataSourceNames());
        } else if(environments!=null) {
            environments.guardTargets(null,io.forgetdm.environment.EnvironmentService.Action.RESERVE,count,null,detail.members().stream()
                    .map(m->new io.forgetdm.environment.EnvironmentService.Route(m.getSystemName(),m.getDataSourceId(),m.getSchemaName())).toList());
        }
        if (detail.members().isEmpty()) throw ApiException.bad("Business Entity has no member tables to reserve.");
        if (detail.members().stream().anyMatch(member -> member.getDataSourceId() == null))
            throw ApiException.bad("Every reserved member must identify its data source");
        if (reservations.lockEntity(entityId) == null) throw ApiException.notFound("Business Entity no longer exists");
        List<Long> sourceIds = detail.members().stream().map(BusinessEntityMemberEntity::getDataSourceId).filter(Objects::nonNull).distinct().sorted().toList();
        if (sourceIds.isEmpty() || reservations.lockSources(sourceIds).size() != sourceIds.size())
            throw ApiException.bad("Reservation source configuration is incomplete");
        String conflictPolicy = blankToDefault(request == null ? null : request.conflictPolicy(), "BLOCK").toUpperCase(Locale.ROOT);
        if (!"BLOCK".equals(conflictPolicy)) throw ApiException.bad("Only BLOCK conflict policy is supported for entity reservations.");
        String criteria = blankToNull(request == null ? null : request.criteria());
        if (criteria != null) SubsetService.guardFilter(criteria);
        if (request != null && request.snapshotId() != null) {
            BusinessEntitySnapshotEntity snapshot = snapshots.findById(request.snapshotId())
                    .orElseThrow(() -> ApiException.bad("Business Entity snapshot not found: " + request.snapshotId()));
            entities.getDetail(snapshot.getEntityId());
            if (!Objects.equals(snapshot.getEntityId(), entityId)) {
                throw ApiException.bad("Snapshot does not belong to this Business Entity.");
            }
        }
        if (request != null && Boolean.TRUE.equals(request.materializeCapsules())) {
            references.policy(request.capsulePolicyId());
        }

        BusinessEntityMemberEntity root = rootMember(detail);
        if (exactMemberKeys != null && (exactMemberKeys.size() != detail.members().size()
                || detail.members().stream().anyMatch(member -> !exactMemberKeys.containsKey(member.getId()))))
            throw ApiException.bad("Exact reservation must include every entity member");
        if (blankToNull(root.getKeyColumns()) == null && detail.entity().getBusinessKeyColumns() != null) {
            root.setKeyColumns(detail.entity().getBusinessKeyColumns());
        }
        List<Map<String, Object>> businessKeys = exactMemberKeys != null
                ? exactMemberKeys.get(root.getId())
                : request != null && request.businessKeys() != null && !request.businessKeys().isEmpty()
                ? request.businessKeys()
                : pickKeys(root, criteriaFor(root, request), count);
        if (businessKeys == null || exactMemberKeys != null && businessKeys.size() != count)
            throw ApiException.bad("Exact root keys must match the requested count");
        businessKeys = validateKeys(businessKeys, keyColumns(root, detail.entity()));
        if (businessKeys.size() < count) {
            throw ApiException.conflict("Only " + businessKeys.size() + " unreserved entity key(s) found; requested " + count + ".");
        }
        assertNoActiveConflict(entityId, environment==null?null:environment.id(), businessKeys);

        BusinessEntityReservationEntity r = new BusinessEntityReservationEntity();
        r.setEntityId(entityId);
        r.setSnapshotId(request == null ? null : request.snapshotId());
        r.setName(blankToNull(request == null ? null : request.name()));
        r.setReservedBy(currentUsername());
        r.setOwnerGroup(currentGroupName());
        r.setPurpose(blankToNull(request == null ? null : request.purpose()));
        r.setEnvironment(blankToNull(request == null ? null : request.environment()));
        if(environment!=null) { r.setEnvironmentId(environment.id()); r.setEnvironment(environment.name()); }
        r.setCriteria(criteria);
        r.setRequestedCount(count);
        r.setConflictPolicy(conflictPolicy);
        r.setBusinessKeyValuesJson(writeJson(businessKeys));
        int ttl = request == null || request.ttlHours() == null ? 24 : request.ttlHours();
        r.setExpiresAt(Instant.now().plus(Math.max(1, Math.min(ttl, 24 * 365)), ChronoUnit.HOURS));
        r.setStatus("ACTIVE");
        List<BusinessEntityReservationMemberEntity> memberRows = new ArrayList<>();
        for (BusinessEntityMemberEntity member : detail.members()) {
            BusinessEntityReservationMemberEntity row = new BusinessEntityReservationMemberEntity();
            row.setEntityMemberId(member.getId());
            row.setDataSourceId(member.getDataSourceId());
            row.setSchemaName(member.getSchemaName());
            row.setTableName(member.getTableName());
            row.setKeyColumns(keyColumns(member, detail.entity()));
            row.setCriteria(criteriaFor(member, request));
            List<Map<String, Object>> keys = exactMemberKeys != null
                    ? exactMemberKeys.get(member.getId())
                    : member == root || member.getId() != null && Objects.equals(member.getId(), root.getId())
                    ? businessKeys
                    : pickKeys(member, row.getCriteria(), count);
            if (keys == null) throw ApiException.bad("Exact member keys are missing for " + member.getTableName());
            keys = validateKeys(keys, row.getKeyColumns());
            row.setRowKeysJson(writeJson(keys));
            row.setRowCount(keys.size());
            row.setStatus(keys.isEmpty() ? "NO_KEYS_CAPTURED" : "RESERVED");
            memberRows.add(row);
        }
        assertNoMemberConflict(memberRows);
        r = reservations.save(r);
        for (BusinessEntityReservationMemberEntity row : memberRows) row.setReservationId(r.getId());
        memberRows = reservationMembers.saveAll(memberRows);
        audit.log(r.getReservedBy(), "BUSINESS_ENTITY_RESERVED",
                "entity=" + detail.entity().getName() + " reservation=" + r.getId()
                        + " keys=" + businessKeys.size() + " expires=" + r.getExpiresAt());
        // Opt-in: materialize (or refresh) a Micro-DB capsule for each reserved business key, so the
        // reserved entity is immediately available as a governed, reusable row source. Best-effort —
        // a capture failure never breaks the reservation itself.
        if (request != null && Boolean.TRUE.equals(request.materializeCapsules())) {
            for (Map<String, Object> key : businessKeys) {
                capsules.materializeForSystem(entityId, key, request.capsulePolicyId(),
                        "auto-materialized by reservation #" + r.getId());
            }
        }
        // Best-effort: if a Micro-DB capsule already exists for any of these business keys, record this
        // reservation on its lineage trail. Never creates a new capsule unless opted in above.
        capsules.recordLineageForKeys(entityId, businessKeys, "RESERVED", "reservation=" + r.getId());
        return new ReservationDetail(r, memberRows);
    }

    @Transactional
    public ReservationDetail release(Long id) {
        BusinessEntityReservationEntity r = get(id);
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Sign in first"));
        if (!actor.isAdmin() && !actor.username().equalsIgnoreCase(r.getReservedBy()))
            throw ApiException.forbidden("Only the reservation owner or an administrator can release it");
        if(environments!=null && r.getEnvironmentId()!=null)
            environments.authorizeRelease(r.getEnvironmentId());
        r.setStatus("RELEASED");
        r.setReleasedAt(Instant.now());
        r = reservations.save(r);
        audit.log(r.getReservedBy(), "BUSINESS_ENTITY_RESERVATION_RELEASED", "reservation=" + id);
        return detail(r.getId());
    }

    /** Renew an active hold from now, bounded by the registered environment's reservation quota. */
    @Transactional
    public ReservationDetail extend(Long id, int hours) {
        BusinessEntityReservationEntity r = get(id);
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Sign in first"));
        if (!actor.isAdmin() && !actor.username().equalsIgnoreCase(r.getReservedBy()))
            throw ApiException.forbidden("Only the reservation owner or an administrator can extend it");
        if (!"ACTIVE".equals(r.getStatus()) || r.getExpiresAt() == null || !r.getExpiresAt().isAfter(Instant.now()))
            throw ApiException.conflict("Only an active, unexpired reservation can be extended");
        if (hours < 1 || hours > 24 * 365) throw ApiException.bad("Choose 1 to 8760 hours");
        if (environments != null && r.getEnvironmentId() != null)
            environments.authorize(r.getEnvironmentId(), io.forgetdm.environment.EnvironmentService.Action.RESERVE,
                    Math.max(1, r.getRequestedCount()), hours);
        r.setExpiresAt(Instant.now().plus(hours, ChronoUnit.HOURS));
        reservations.save(r);
        audit.log(actor.username(), "BUSINESS_ENTITY_RESERVATION_EXTENDED", "reservation=" + id + " hours=" + hours);
        return detail(id);
    }

    @Scheduled(fixedDelay = 60_000)
    @Transactional
    public void expireStale() {
        List<BusinessEntityReservationEntity> active = reservations.findByStatus("ACTIVE");
        active.forEach(r -> entities.getDetail(r.getEntityId()));
        for (BusinessEntityReservationEntity r : active) {
            if (r.getExpiresAt() != null && r.getExpiresAt().isBefore(Instant.now())) {
                r.setStatus("EXPIRED");
                r.setReleasedAt(Instant.now());
                reservations.save(r);
                audit.log("system", "BUSINESS_ENTITY_RESERVATION_EXPIRED", "reservation=" + r.getId());
            }
        }
    }

    private void assertNoActiveConflict(Long entityId, Long environmentId, List<Map<String, Object>> requested) {
        Set<String> requestedKeys = canonicalSet(requested);
        for (BusinessEntityReservationEntity existing : reservations.findByEntityIdAndStatus(entityId, "ACTIVE")) {
            // Physical member checks below still catch the same target shared by two environments.
            if(!Objects.equals(environmentId,existing.getEnvironmentId()))continue;
            if (existing.getExpiresAt() != null && existing.getExpiresAt().isBefore(Instant.now())) continue;
            Set<String> active = canonicalSet(readKeys(existing.getBusinessKeyValuesJson()));
            active.retainAll(requestedKeys);
            if (!active.isEmpty()) {
                throw ApiException.conflict("Requested records have an active reservation. Release it or wait for expiry before reserving the same records again.");
            }
        }
    }

    private BusinessEntityMemberEntity rootMember(BusinessEntityService.BusinessEntityDetail detail) {
        String root = detail.entity().getRootTable();
        if (root != null) {
            for (BusinessEntityMemberEntity member : detail.members()) {
                if (root.equalsIgnoreCase(member.getTableName())) return member;
            }
        }
        return detail.members().get(0);
    }

    private void assertNoMemberConflict(List<BusinessEntityReservationMemberEntity> requested) {
        Instant now = Instant.now();
        for (BusinessEntityReservationEntity active : reservations.findByStatus("ACTIVE")) {
            if (active.getExpiresAt() != null && !active.getExpiresAt().isAfter(now)) continue;
            for (BusinessEntityReservationMemberEntity held : reservationMembers.findByReservationIdOrderByIdAsc(active.getId())) {
                for (BusinessEntityReservationMemberEntity wanted : requested) {
                    if (!Objects.equals(held.getDataSourceId(), wanted.getDataSourceId())
                            || (!normalizedName(held.getSchemaName()).isEmpty() && !normalizedName(wanted.getSchemaName()).isEmpty()
                                && !Objects.equals(normalizedName(held.getSchemaName()), normalizedName(wanted.getSchemaName())))
                            || !Objects.equals(normalizedName(held.getTableName()), normalizedName(wanted.getTableName()))) continue;
                    List<Map<String,Object>> heldRows = readKeys(held.getRowKeysJson());
                    List<Map<String,Object>> wantedRows = readKeys(wanted.getRowKeysJson());
                    if (heldRows.isEmpty() || wantedRows.isEmpty()) continue;
                    if (held.getKeyColumns() == null || held.getKeyColumns().isBlank()) throw ApiException.conflict("Active member reservation has no record identity. Reconcile it before reserving this table again.");
                    Set<String> heldColumns = new TreeSet<>(splitColumns(held.getKeyColumns()).stream().map(this::normalizedName).toList());
                    Set<String> wantedColumns = new TreeSet<>(splitColumns(wanted.getKeyColumns()).stream().map(this::normalizedName).toList());
                    if (!heldColumns.equals(wantedColumns)) throw ApiException.conflict("An active reservation uses different key columns for this table. Release it before changing record identity.");
                    Set<String> overlap = canonicalSet(heldRows); overlap.retainAll(canonicalSet(wantedRows));
                    if (!overlap.isEmpty()) throw ApiException.conflict("Requested member records have an active reservation. Release it or wait for expiry before reserving the same records again.");
                }
            }
        }
    }

    private String normalizedName(String name) { return name == null ? "" : name.trim().toLowerCase(Locale.ROOT); }

    private List<Map<String,Object>> validateKeys(List<Map<String,Object>> rows, String columns) {
        if (columns == null || columns.isBlank()) throw ApiException.bad("Key columns are required to reserve records");
        Set<String> expected = new TreeSet<>(splitColumns(columns).stream().map(this::normalizedName).toList());
        Set<String> unique = new HashSet<>();
        for (Map<String,Object> row : rows) {
            if (row == null || row.isEmpty() || row.keySet().stream().anyMatch(Objects::isNull)
                    || row.values().stream().anyMatch(v -> v == null || v instanceof Map || v instanceof Collection)
                    || row.size() != expected.size() || !expected.equals(new TreeSet<>(row.keySet().stream().map(this::normalizedName).toList())))
                throw ApiException.bad("Each reserved record must contain exactly its non-null key columns");
            if (!unique.add(canonical(row))) throw ApiException.bad("Duplicate record keys in the reservation request");
        }
        return rows;
    }

    private List<Map<String, Object>> pickKeys(BusinessEntityMemberEntity member, String criteria, int count) {
        String keyColumns = keyColumns(member, null);
        if (keyColumns == null) throw ApiException.bad("Key columns are required for member table " + member.getTableName()
                + ". Add key columns on the Business Entity member before reserving.");
        if (member.getDataSourceId() == null) throw ApiException.bad("Data source is required for member table " + member.getTableName());
        if (criteria != null) SubsetService.guardFilter(criteria);
        List<String> cols = splitColumns(keyColumns);
        List<Map<String, Object>> out = new ArrayList<>();
        DataSourceEntity ds = dataSources.get(member.getDataSourceId());
        try (Connection c = connections.open(ds); Statement st = c.createStatement()) {
            st.setMaxRows(Math.max(count * 10, 100));
            String sql = "SELECT " + cols.stream().map(column -> BusinessEntitySql.identifier(ds, column)).reduce((a, b) -> a + ", " + b).orElseThrow()
                    + " FROM " + BusinessEntitySql.name(ds, member.getSchemaName(), member.getTableName())
                    + (criteria == null || criteria.isBlank() ? "" : " WHERE " + criteria);
            try (ResultSet rs = st.executeQuery(sql)) {
                while (rs.next() && out.size() < count) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 0; i < cols.size(); i++) row.put(cols.get(i), rs.getObject(i + 1));
                    out.add(row);
                }
            }
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Could not reserve keys from " + member.getTableName() + ": " + e.getMessage()); }
        return out;
    }

    private String keyColumns(BusinessEntityMemberEntity member, BusinessEntityDefinitionEntity entity) {
        String cols = blankToNull(member.getKeyColumns());
        if (cols == null && entity != null && entity.getRootTable() != null
                && entity.getRootTable().equalsIgnoreCase(member.getTableName())) {
            cols = blankToNull(entity.getBusinessKeyColumns());
        }
        if (cols == null && member.getDataSourceId() != null) {
            DataSourceEntity source = dataSources.get(member.getDataSourceId());
            try (Connection connection = connections.open(source)) {
                List<String> physicalKey = BusinessEntityFilterValidator.primaryKeyColumns(
                        connection, member.getSchemaName(), member.getTableName());
                if (!physicalKey.isEmpty()) cols = String.join(",", physicalKey);
            } catch (ApiException error) {
                throw error;
            } catch (Exception error) {
                throw ApiException.bad("Could not inspect record identity for " + member.getTableName()
                        + ": " + error.getMessage());
            }
        }
        return cols;
    }

    private String criteriaFor(BusinessEntityMemberEntity member, ReservationRequest request) {
        Map<String, String> byMember = request == null || request.memberCriteria() == null ? Map.of() : request.memberCriteria();
        String v = byMember.get(member.getLogicalRole());
        if (v == null) v = byMember.get(member.getTableName());
        if (v == null && request != null) v = request.criteria();
        if (v == null) v = member.getCompiledFilterExpr();
        return blankToNull(v);
    }

    private BusinessEntityReservationEntity get(Long id) {
        BusinessEntityReservationEntity reservation = reservations.findById(id)
                .orElseThrow(() -> ApiException.notFound("Business Entity reservation not found: " + id));
        entities.getDetail(reservation.getEntityId());
        return reservation;
    }

    private List<Map<String, Object>> readKeys(String raw) {
        try {
            List<Map<String,Object>> rows = json.readValue(raw, new TypeReference<List<Map<String, Object>>>() {});
            if (rows == null || rows.stream().anyMatch(row -> row == null || row.isEmpty() || row.values().stream().anyMatch(Objects::isNull))) throw new IllegalArgumentException();
            return rows;
        } catch (Exception e) { throw ApiException.conflict("Stored reservation key evidence is unreadable. Reconcile the active reservation before reserving more records."); }
    }

    private Set<String> canonicalSet(List<Map<String, Object>> rows) {
        Set<String> out = new LinkedHashSet<>();
        for (Map<String, Object> row : rows) out.add(canonical(row));
        return out;
    }

    private String canonical(Map<String, Object> row) {
        Map<String,String> normalized = new TreeMap<>();
        row.forEach((key,value) -> {
            String text = String.valueOf(value);
            if (text.matches("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?"))
                text = new java.math.BigDecimal(text).stripTrailingZeros().toString();
            normalized.put(normalizedName(key), text);
        });
        return writeJson(normalized);
    }

    private String writeJson(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw ApiException.bad("Could not serialize reservation evidence: " + e.getMessage()); }
    }

    private static List<String> splitColumns(String columns) {
        return Arrays.stream(columns.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();
    }

    private static String blankToDefault(String value, String fallback) {
        String clean = blankToNull(value);
        return clean == null ? fallback : clean;
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String currentUsername() {
        return AccessContext.current().map(p -> p.username()).orElse("system");
    }

    private static String currentGroupName() {
        return AccessContext.current().stream()
                .flatMap(p -> p.groups() == null ? java.util.stream.Stream.empty() : p.groups().stream())
                .map(g -> g.name())
                .filter(Objects::nonNull)
                .findFirst().orElse(null);
    }
}
