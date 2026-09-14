package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.subset.SubsetService;
import io.forgetdm.virtualization.VirtualDatabaseEntity;
import io.forgetdm.virtualization.VirtualSnapshotEntity;
import io.forgetdm.virtualization.VirtualizationService;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class BusinessEntitySnapshotService {
    private final BusinessEntityService entities;
    private final BusinessEntitySnapshotRepository snapshots;
    private final BusinessEntitySnapshotMemberRepository snapshotMembers;
    private final DataSourceService dataSources;
    private final ConnectionFactory connections;
    private final VirtualizationService virtualization;
    private final AuditService audit;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public BusinessEntitySnapshotService(BusinessEntityService entities,
                                         BusinessEntitySnapshotRepository snapshots,
                                         BusinessEntitySnapshotMemberRepository snapshotMembers,
                                         DataSourceService dataSources,
                                         ConnectionFactory connections,
                                         VirtualizationService virtualization,
                                         AuditService audit) {
        this.entities = entities;
        this.snapshots = snapshots;
        this.snapshotMembers = snapshotMembers;
        this.dataSources = dataSources;
        this.connections = connections;
        this.virtualization = virtualization;
        this.audit = audit;
    }

    public record SnapshotRequest(String name, String snapshotType, String captureMode, String note,
                                  Integer retentionDays, String criteria, Map<String, String> memberCriteria) {}
    public record SnapshotDetail(BusinessEntitySnapshotEntity snapshot,
                                 List<BusinessEntitySnapshotMemberEntity> members) {}
    public record RollbackRequest(Boolean dryRun, Map<Long, Long> targetVdbByDataSource,
                                  Map<Long, Long> targetVdbBySnapshot, String reason, String confirmText) {}

    public List<BusinessEntitySnapshotEntity> list(Long entityId) {
        entities.getDetail(entityId);
        return snapshots.findByEntityIdOrderByCreatedAtDesc(entityId);
    }

    public SnapshotDetail detail(Long snapshotId) {
        BusinessEntitySnapshotEntity snapshot = get(snapshotId);
        return new SnapshotDetail(snapshot, snapshotMembers.findBySnapshotIdOrderByIdAsc(snapshotId));
    }

    @Transactional
    public SnapshotDetail create(Long entityId, SnapshotRequest request) {
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        if (detail.entity().getId() == null) throw ApiException.notFound("Business Entity not found: " + entityId);
        String mode = normalizeMode(request == null ? null : request.captureMode());
        String consistencyId = "BE-" + entityId + "-" + Instant.now().toEpochMilli();

        BusinessEntitySnapshotEntity snapshot = new BusinessEntitySnapshotEntity();
        snapshot.setEntityId(entityId);
        snapshot.setName(requiredName(request == null ? null : request.name(), detail.entity().getName() + " snapshot"));
        snapshot.setSnapshotType(blankToDefault(request == null ? null : request.snapshotType(), "ENTITY_BOOKMARK").toUpperCase(Locale.ROOT));
        snapshot.setCaptureMode(mode);
        snapshot.setConsistencyId(consistencyId);
        snapshot.setCreatedBy(currentUsername());
        snapshot.setNote(blankToNull(request == null ? null : request.note()));
        snapshot.setRetentionUntil(retentionDays(request == null ? null : request.retentionDays()));
        snapshot.setEntityJson(writeJson(detail.entity()));
        snapshot.setMemberManifestJson(writeJson(detail.members()));
        snapshot.setTotalMembers(detail.members().size());
        snapshot.setStatus("CAPTURING");
        snapshot.setCreatedAt(Instant.now());
        snapshot = snapshots.save(snapshot);

        Map<String, Long> physicalSnapshots = new LinkedHashMap<>();
        if ("PHYSICAL_SNAPSHOT".equals(mode)) {
            physicalSnapshots = capturePhysicalSnapshots(detail, snapshot, request);
        }

        List<BusinessEntitySnapshotMemberEntity> rows = new ArrayList<>();
        long totalRows = 0;
        int linked = 0;
        int countFailures = 0;
        for (BusinessEntityMemberEntity member : detail.members()) {
            BusinessEntitySnapshotMemberEntity row = new BusinessEntitySnapshotMemberEntity();
            row.setSnapshotId(snapshot.getId());
            row.setEntityMemberId(member.getId());
            row.setDataSourceId(member.getDataSourceId());
            row.setSchemaName(member.getSchemaName());
            row.setTableName(member.getTableName());
            row.setKeyColumns(member.getKeyColumns());
            String criteria = criteriaFor(member, request);
            row.setCriteria(criteria);
            Long vSnap = physicalSnapshots.get(systemKey(member.getDataSourceId(), member.getSchemaName()));
            if (vSnap != null) {
                row.setVirtualSnapshotId(vSnap);
                linked++;
            }
            CountEvidence count = countRows(member, criteria);
            row.setRowCount(count.rowCount());
            totalRows += count.rowCount();
            if (!count.success()) countFailures++;
            row.setStatus(!count.success() ? "COUNT_FAILED"
                    : vSnap == null && "PHYSICAL_SNAPSHOT".equals(mode) ? "EVIDENCE_ONLY" : "CAPTURED");
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("consistencyId", consistencyId);
            evidence.put("captureMode", mode);
            evidence.put("businessRole", String.valueOf(member.getLogicalRole()));
            evidence.put("tableAlias", String.valueOf(member.getTableAlias()));
            evidence.put("countVerified", count.success());
            if (count.message() != null) evidence.put("countMessage", count.message());
            row.setEvidenceJson(writeJson(evidence));
            rows.add(row);
        }
        rows = snapshotMembers.saveAll(rows);
        snapshot.setLinkedVirtualSnapshots(linked);
        snapshot.setTotalRows(totalRows);
        snapshot.setRollbackPlanJson(writeRollbackPlan(rows));
        snapshot.setStatus(countFailures == 0 ? "AVAILABLE" : "AVAILABLE_WITH_WARNINGS");
        snapshot.setCompletedAt(Instant.now());
        snapshot = snapshots.save(snapshot);
        audit.log("system", "BUSINESS_ENTITY_SNAPSHOT_CREATE",
                "entity=" + detail.entity().getName() + " snapshot=" + snapshot.getId()
                        + " mode=" + mode + " linked=" + linked + " countFailures=" + countFailures);
        return new SnapshotDetail(snapshot, rows);
    }

    // Journal entries must commit independently of a caller's transaction because
    // restoring external databases cannot be rolled back by the metadata transaction.
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    public Map<String, Object> rollback(Long snapshotId, RollbackRequest request) {
        SnapshotDetail detail = detail(snapshotId);
        boolean dryRun = request == null || !Boolean.FALSE.equals(request.dryRun());
        List<Map<String, Object>> actions = rollbackActions(detail.members(), request);
        Map<String, Object> plan = readRollbackPlan(detail.snapshot());
        List<String> blockers = preflightRollback(detail, actions, plan);
        List<Map<String, Object>> missing = actions.stream()
                .filter(a -> a.get("virtualSnapshotId") != null && a.get("targetVdbId") == null)
                .toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotId", snapshotId);
        out.put("dryRun", dryRun);
        out.put("requiredConfirmText", "ROLLBACK " + snapshotId);
        out.put("actions", actions);
        out.put("missingTargets", missing);
        out.put("restorable", blockers.isEmpty());
        out.put("blockers", blockers);
        out.put("restoreScope", "WHOLE_CAPTURED_SCHEMA");
        out.put("consistency", "MEMBER_SNAPSHOTS_NOT_A_CROSS_DATABASE_BARRIER");
        if (dryRun) return out;

        String confirm = request == null ? null : request.confirmText();
        if (!Objects.equals(confirm, "ROLLBACK " + snapshotId)) {
            throw ApiException.bad("Type exactly ROLLBACK " + snapshotId + " to execute rollback.");
        }
        if (!blockers.isEmpty()) throw ApiException.conflict("Entity restore is not ready: " + String.join(" ", blockers));

        Map<String, Object> attempt = beginAttempt(plan, actions);
        Map<Long, Long> safetySnapshots = new LinkedHashMap<>();
        attempt.put("safetySnapshots", safetySnapshots);
        persistAttempt(detail.snapshot(), plan, attempt, "PREPARING");
        // All required members have passed read-only preflight. Capture every target
        // before any destructive restore; these snapshots are retained for recovery.
        try {
            for (Map<String, Object> action : actions) {
                Long vdbId = (Long) action.get("targetVdbId");
                if (safetySnapshots.containsKey(vdbId)) continue;
                VirtualSnapshotEntity safety = virtualization.snapshotVdb(vdbId,
                        "Before coordinated entity restore " + snapshotId, false);
                if (safety == null || safety.getId() == null || !Objects.equals(safety.getVdbId(), vdbId)) {
                    throw ApiException.conflict("A target safety snapshot could not be verified.");
                }
                safetySnapshots.put(vdbId, safety.getId());
                action.put("safetySnapshotId", safety.getId());
                action.put("status", "PREPARED");
                persistAttempt(detail.snapshot(), plan, attempt, "PREPARING");
            }
            persistAttempt(detail.snapshot(), plan, attempt, "PREPARED");
        } catch (RuntimeException failure) {
            attempt.put("failure", "Safety preparation failed; no member restore was started.");
            tryPersistAttempt(detail.snapshot(), plan, attempt, "PREPARATION_FAILED");
            throw ApiException.conflict("Entity restore preparation failed; no member restore was started. "
                    + "Previously captured safety snapshots are retained in the rollback journal.");
        }

        Set<String> executed = new LinkedHashSet<>();
        List<Map<String, Object>> attempted = new ArrayList<>();
        try {
            for (Map<String, Object> action : actions) {
                Long vSnapId = (Long) action.get("virtualSnapshotId");
                Long vdbId = (Long) action.get("targetVdbId");
                String key = vdbId + "|" + vSnapId;
                if (!executed.add(key)) continue;
                action.put("status", "APPLYING");
                persistAttempt(detail.snapshot(), plan, attempt, "APPLYING");
                // Include this member BEFORE entering the provider: an exception can
                // mean it already dropped/loaded tables, not that nothing happened.
                attempted.add(action);
                if ("REFRESH".equals(action.get("restoreType"))) virtualization.refresh(vdbId, vSnapId);
                else virtualization.rewind(vdbId, vSnapId);
                action.put("status", "COMPLETED");
                persistAttempt(detail.snapshot(), plan, attempt, "APPLYING");
            }
            persistAttempt(detail.snapshot(), plan, attempt, "COMPLETED");
        } catch (RuntimeException failure) {
            List<Long> compensationFailed = new ArrayList<>();
            boolean journalFailed = false;
            for (Map<String, Object> action : actions) {
                if (!attempted.contains(action)) action.put("status", "NOT_STARTED");
            }
            Collections.reverse(attempted);
            for (Map<String, Object> action : attempted) {
                Long vdbId = (Long) action.get("targetVdbId");
                action.put("status", "COMPENSATING");
                // A journal write failure must not prevent recovery of a target that
                // may already have been changed. The previous APPLYING intent remains.
                journalFailed |= !tryPersistAttempt(detail.snapshot(), plan, attempt, "COMPENSATING");
                try {
                    virtualization.rewind(vdbId, safetySnapshots.get(vdbId));
                    action.put("status", "COMPENSATED");
                } catch (RuntimeException compensationFailure) {
                    compensationFailed.add(vdbId);
                    action.put("status", "RECOVERY_REQUIRED");
                }
                journalFailed |= !tryPersistAttempt(detail.snapshot(), plan, attempt, "COMPENSATING");
            }
            attempt.put("compensationFailedTargets", compensationFailed);
            attempt.put("failure", "A member restore or its journal update failed.");
            String recoveryStatus = !compensationFailed.isEmpty() || journalFailed
                    ? "RECOVERY_REQUIRED" : attempted.isEmpty() ? "NOT_STARTED" : "COMPENSATED";
            journalFailed |= !tryPersistAttempt(detail.snapshot(), plan, attempt, recoveryStatus);
            audit.log("system", "BUSINESS_ENTITY_ROLLBACK_FAILED",
                    "snapshot=" + snapshotId + " attempted=" + attempted.size()
                            + " compensationFailed=" + compensationFailed + " journalFailed=" + journalFailed);
            if (!compensationFailed.isEmpty() || journalFailed) {
                throw ApiException.conflict("RECOVERY_REQUIRED: Entity restore failed; compensation or recovery journal persistence "
                        + "could not be confirmed. Failed compensation targets: " + compensationFailed
                        + ". Preserve safety snapshots " + safetySnapshots + " and have an operator reconcile every attempted target before continuing.");
            }
            throw ApiException.conflict(attempted.isEmpty()
                    ? "Entity restore did not start because its mutation intent could not be recorded."
                    : "Entity restore failed. Safety-snapshot compensation completed for every attempted target, including the failing member. "
                    + "Verify restored data and constraints before reuse; this is not proof of an atomic cross-database restore.");
        }
        audit.log("system", "BUSINESS_ENTITY_ROLLBACK",
                "snapshot=" + snapshotId + " actions=" + executed.size()
                        + " reason=" + blankToNull(request == null ? null : request.reason()));
        out.put("executed", executed.size());
        out.put("safetySnapshots", safetySnapshots);
        out.put("compensated", false);
        out.put("status", "COMPLETED");
        out.put("attemptId", attempt.get("attemptId"));
        out.put("validation", "PROVIDER_COMPLETED; INDEPENDENT_DATA_AND_CONSTRAINT_VERIFICATION_REQUIRED");
        out.put("dryRun", false);
        return out;
    }

    private List<String> preflightRollback(SnapshotDetail detail, List<Map<String, Object>> actions,
                                            Map<String, Object> plan) {
        List<String> blockers = new ArrayList<>();
        if (!Set.of("AVAILABLE", "AVAILABLE_WITH_WARNINGS").contains(String.valueOf(detail.snapshot().getStatus()))) {
            blockers.add("The entity snapshot is not available.");
        }
        if (detail.members().isEmpty() || detail.members().size() != detail.snapshot().getTotalMembers()) {
            blockers.add("The snapshot does not contain evidence for every required entity member.");
        }
        if (!"PHYSICAL_SNAPSHOT".equals(detail.snapshot().getCaptureMode())) {
            blockers.add("Evidence-only bookmarks are not restorable; capture a physical snapshot first.");
        }
        Object previous = plan.get("lastAttempt");
        if (previous instanceof Map<?, ?> last && !Set.of("COMPLETED", "COMPENSATED", "PREPARATION_FAILED", "NOT_STARTED")
                .contains(String.valueOf(last.get("status")))) {
            blockers.add("A previous restore requires operator reconciliation before another attempt.");
        }
        Map<Long, Long> snapshotByTarget = new HashMap<>();
        for (Map<String, Object> action : actions) {
            if (action.get("virtualSnapshotId") == null) {
                blockers.add("Every required member needs a physical snapshot; evidence-only members cannot be skipped.");
                continue;
            }
            if (action.get("targetVdbId") == null) {
                blockers.add("A rollback target VDB is missing for a required source snapshot.");
                continue;
            }
            Long vdbId = (Long) action.get("targetVdbId");
            Long snapshotId = (Long) action.get("virtualSnapshotId");
            Long previousSnapshot = snapshotByTarget.putIfAbsent(vdbId, snapshotId);
            if (previousSnapshot != null && !previousSnapshot.equals(snapshotId)) {
                action.put("status", "INCOMPATIBLE");
                blockers.add("Target VDB " + vdbId + " is mapped to multiple different snapshots.");
                continue;
            }
            try {
                preflightAction(action);
            } catch (ApiException failure) {
                // Do not turn access denial or an unavailable protected object into a
                // partially executable dry-run. Authorized lookups remain authoritative.
                if (failure.getStatus().value() != 400) throw failure;
                action.put("status", "INCOMPATIBLE");
                action.put("message", failure.getMessage());
                blockers.add(failure.getMessage());
            }
        }
        return blockers.stream().distinct().toList();
    }

    private void preflightAction(Map<String, Object> action) {
        Long sourceId = (Long) action.get("dataSourceId");
        if (sourceId == null) throw ApiException.bad("A required member has no source connection.");
        dataSources.get(sourceId);
        VirtualSnapshotEntity snapshot = virtualization.getSnapshot((Long) action.get("virtualSnapshotId"));
        VirtualDatabaseEntity vdb = virtualization.getVdb((Long) action.get("targetVdbId"));
        Long targetSourceId = vdb.getTargetDataSourceId() == null ? vdb.getDataSourceId() : vdb.getTargetDataSourceId();
        if (targetSourceId == null) throw ApiException.bad("The selected target VDB has no registered connection.");
        DataSourceEntity target = dataSources.get(targetSourceId);
        if ("SOURCE".equalsIgnoreCase(target.getRole())) throw ApiException.bad("The selected VDB target is registered as SOURCE only.");
        if (!"ACTIVE".equals(vdb.getStatus())) throw ApiException.bad("The selected target VDB is not ACTIVE.");
        if (!Objects.equals(sourceId, snapshot.getSourceId())) throw ApiException.bad("A member's physical snapshot belongs to a different source connection.");
        String memberSchema = blankToNull((String) action.get("schemaName"));
        if (memberSchema != null && !Objects.equals(memberSchema, blankToNull(snapshot.getSchemaName()))) {
            throw ApiException.bad("A member's physical snapshot belongs to a different source schema.");
        }
        String provider = snapshot.getProvider();
        if (!Set.of("POOL", "CONTAINER", "ZFS").contains(String.valueOf(provider)) || !Objects.equals(provider, vdb.getProvider())) {
            throw ApiException.bad("The snapshot and target VDB must use the same supported restore provider.");
        }
        if (snapshot.getTableCount() <= 0) throw ApiException.bad("A required physical snapshot contains no tables.");
        if ("POOL".equals(provider) ? blankToNull(snapshot.getManifestHash()) == null : blankToNull(snapshot.getImageRef()) == null) {
            throw ApiException.bad("A required physical snapshot has no restorable provider artifact.");
        }
        if ("DSOURCE".equals(snapshot.getSnapshotType())) {
            VirtualSnapshotEntity origin = sourceOrigin(vdb);
            if (!Objects.equals(origin.getSourceId(), snapshot.getSourceId())
                    || !Objects.equals(blankToNull(origin.getSchemaName()), blankToNull(snapshot.getSchemaName()))) {
                throw ApiException.bad("Refresh requires a snapshot from the target VDB's original source and schema.");
            }
            action.put("restoreType", "REFRESH");
        } else if (Set.of("VDB_SNAPSHOT", "BOOKMARK").contains(String.valueOf(snapshot.getSnapshotType()))
                && Objects.equals(snapshot.getVdbId(), vdb.getId())
                && (snapshot.getTimeflowId() == null || Objects.equals(snapshot.getTimeflowId(), vdb.getTimeflowId()))) {
            action.put("restoreType", "REWIND");
        } else {
            throw ApiException.bad("Rewind requires a snapshot or bookmark from the selected VDB's own history.");
        }
        action.put("status", "READY");
    }

    private VirtualSnapshotEntity sourceOrigin(VirtualDatabaseEntity vdb) {
        Set<Long> seen = new HashSet<>();
        Long snapshotId = vdb.getSourceSnapshotId();
        while (snapshotId != null && seen.add(snapshotId) && seen.size() <= 100) {
            VirtualSnapshotEntity origin = virtualization.getSnapshot(snapshotId);
            if ("DSOURCE".equals(origin.getSnapshotType())) return origin;
            if (origin.getVdbId() == null) break;
            snapshotId = virtualization.getVdb(origin.getVdbId()).getSourceSnapshotId();
        }
        throw ApiException.bad("The target VDB's original source lineage cannot be verified.");
    }

    private Map<String, Object> readRollbackPlan(BusinessEntitySnapshotEntity snapshot) {
        if (blankToNull(snapshot.getRollbackPlanJson()) == null) return new LinkedHashMap<>();
        try {
            Map<String, Object> plan = json.readValue(snapshot.getRollbackPlanJson(), new TypeReference<>() {});
            if (plan == null) throw new IllegalArgumentException();
            return plan;
        } catch (Exception failure) {
            throw ApiException.conflict("The existing rollback journal cannot be read; operator reconciliation is required.");
        }
    }

    private Map<String, Object> beginAttempt(Map<String, Object> plan, List<Map<String, Object>> actions) {
        Object previous = plan.get("lastAttempt");
        if (previous != null) {
            List<Object> history = new ArrayList<>();
            if (plan.get("previousAttempts") instanceof List<?> old) history.addAll(old);
            history.add(previous);
            plan.put("previousAttempts", history);
        }
        Map<String, Object> attempt = new LinkedHashMap<>();
        attempt.put("attemptId", UUID.randomUUID().toString());
        attempt.put("startedAt", Instant.now().toString());
        attempt.put("requestedBy", currentUsername());
        attempt.put("actions", actions);
        plan.put("lastAttempt", attempt);
        return attempt;
    }

    private void persistAttempt(BusinessEntitySnapshotEntity snapshot, Map<String, Object> plan,
                                Map<String, Object> attempt, String status) {
        attempt.put("status", status);
        attempt.put("updatedAt", Instant.now().toString());
        snapshot.setRollbackPlanJson(writeJson(plan));
        snapshots.saveAndFlush(snapshot);
    }

    private boolean tryPersistAttempt(BusinessEntitySnapshotEntity snapshot, Map<String, Object> plan,
                                     Map<String, Object> attempt, String status) {
        try {
            persistAttempt(snapshot, plan, attempt, status);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private Map<String, Long> capturePhysicalSnapshots(BusinessEntityService.BusinessEntityDetail detail,
                                                       BusinessEntitySnapshotEntity snapshot,
                                                       SnapshotRequest request) {
        Map<String, Long> out = new LinkedHashMap<>();
        Set<String> systems = new LinkedHashSet<>();
        for (BusinessEntityMemberEntity member : detail.members()) {
            if (member.getDataSourceId() != null) systems.add(systemKey(member.getDataSourceId(), member.getSchemaName()));
        }
        for (String key : systems) {
            String[] parts = key.split("\\|", 2);
            Long dsId = Long.valueOf(parts[0]);
            String schema = parts.length > 1 && !parts[1].isBlank() ? parts[1] : null;
            VirtualSnapshotEntity v = virtualization.snapshotDataSource(dsId, schema,
                    snapshot.getName() + " / " + dataSources.get(dsId).getName(),
                    "Business Entity " + detail.entity().getName() + " snapshot " + snapshot.getConsistencyId(),
                    "POOL");
            out.put(key, v.getId());
        }
        return out;
    }

    private List<Map<String, Object>> rollbackActions(List<BusinessEntitySnapshotMemberEntity> members,
                                                      RollbackRequest request) {
        Map<Long, Long> byDs = request == null || request.targetVdbByDataSource() == null ? Map.of() : request.targetVdbByDataSource();
        Map<Long, Long> bySnap = request == null || request.targetVdbBySnapshot() == null ? Map.of() : request.targetVdbBySnapshot();
        Map<String, Map<String, Object>> grouped = new LinkedHashMap<>();
        for (BusinessEntitySnapshotMemberEntity member : members) {
            String key = String.valueOf(member.getVirtualSnapshotId()) + "|" + member.getDataSourceId() + "|" + member.getSchemaName();
            Map<String, Object> action = grouped.computeIfAbsent(key, k -> {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("virtualSnapshotId", member.getVirtualSnapshotId());
                a.put("dataSourceId", member.getDataSourceId());
                a.put("schemaName", member.getSchemaName());
                Long target = member.getVirtualSnapshotId() == null ? null : bySnap.get(member.getVirtualSnapshotId());
                if (target == null && member.getDataSourceId() != null) target = byDs.get(member.getDataSourceId());
                a.put("targetVdbId", target);
                a.put("tables", new ArrayList<String>());
                a.put("status", member.getVirtualSnapshotId() == null ? "NO_PHYSICAL_SNAPSHOT" : (target == null ? "NEEDS_TARGET_VDB" : "READY"));
                return a;
            });
            @SuppressWarnings("unchecked")
            List<String> tables = (List<String>) action.get("tables");
            tables.add(member.getTableName());
        }
        return new ArrayList<>(grouped.values());
    }

    private String writeRollbackPlan(List<BusinessEntitySnapshotMemberEntity> rows) {
        return writeJson(Map.of(
                "requiresExplicitConfirm", true,
                "confirmPattern", "ROLLBACK {snapshotId}",
                "physicalSnapshots", rows.stream().filter(r -> r.getVirtualSnapshotId() != null).count(),
                "members", rows.size(),
                "restorable", !rows.isEmpty() && rows.stream().allMatch(r -> r.getVirtualSnapshotId() != null),
                "restoreScope", "WHOLE_CAPTURED_SCHEMA"));
    }

    private CountEvidence countRows(BusinessEntityMemberEntity member, String criteria) {
        if (member.getDataSourceId() == null || member.getTableName() == null) {
            return new CountEvidence(0, false, "Member data source or table is not configured.");
        }
        if (criteria != null) SubsetService.guardFilter(criteria);
        try {
            DataSourceEntity ds = dataSources.get(member.getDataSourceId());
            try (Connection c = connections.open(ds); Statement st = c.createStatement()) {
                String sql = "SELECT COUNT(*) FROM " + BusinessEntitySql.name(ds, member.getSchemaName(), member.getTableName())
                        + (criteria == null || criteria.isBlank() ? "" : " WHERE " + criteria);
                try (ResultSet rs = st.executeQuery(sql)) {
                    return rs.next()
                            ? new CountEvidence(rs.getLong(1), true, null)
                            : new CountEvidence(0, false, "Count query returned no row.");
                }
            }
        } catch (Exception e) {
            String message = e.getMessage();
            if (message == null || message.isBlank()) message = e.getClass().getSimpleName();
            return new CountEvidence(0, false, message.length() > 500 ? message.substring(0, 500) : message);
        }
    }

    private record CountEvidence(long rowCount, boolean success, String message) {}

    private String criteriaFor(BusinessEntityMemberEntity member, SnapshotRequest request) {
        if (request == null) return null;
        Map<String, String> byMember = request.memberCriteria() == null ? Map.of() : request.memberCriteria();
        String v = byMember.get(member.getLogicalRole());
        if (v == null) v = byMember.get(member.getTableName());
        if (v == null) v = request.criteria();
        return blankToNull(v);
    }

    private BusinessEntitySnapshotEntity get(Long id) {
        BusinessEntitySnapshotEntity snapshot = snapshots.findById(id)
                .orElseThrow(() -> ApiException.notFound("Business Entity snapshot not found: " + id));
        entities.getDetail(snapshot.getEntityId());
        return snapshot;
    }

    private static String normalizeMode(String mode) {
        String clean = blankToDefault(mode, "EVIDENCE_ONLY").toUpperCase(Locale.ROOT);
        // Older Entity Architecture clients called an evidence-only bookmark METADATA.
        // Keep that wire value backward compatible while persisting one canonical mode.
        if (Set.of("METADATA", "BOOKMARK", "EVIDENCE").contains(clean)) clean = "EVIDENCE_ONLY";
        if (!Set.of("EVIDENCE_ONLY", "PHYSICAL_SNAPSHOT").contains(clean)) {
            throw ApiException.bad("captureMode must be EVIDENCE_ONLY (METADATA is accepted as an alias) or PHYSICAL_SNAPSHOT");
        }
        return clean;
    }

    private Instant retentionDays(Integer days) {
        if (days == null || days <= 0) return null;
        return Instant.now().plus(Math.min(days, 3650), ChronoUnit.DAYS);
    }

    private String writeJson(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw ApiException.bad("Could not serialize snapshot evidence: " + e.getMessage()); }
    }

    private static String systemKey(Long dataSourceId, String schema) {
        return String.valueOf(dataSourceId) + "|" + String.valueOf(schema == null ? "" : schema);
    }

    private static String requiredName(String value, String fallback) {
        String clean = blankToNull(value);
        return clean == null ? fallback : clean;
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
}
