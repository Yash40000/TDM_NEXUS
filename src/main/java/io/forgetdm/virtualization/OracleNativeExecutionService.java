package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.platform.ClusterLeaseService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * One-shot approved restore/snapshot, not a published VDB. Uncertain dispatches retain their slot.
 * <ul>
 *   <li>Worker calls run on a dedicated pool ({@link OracleNativeExecutor}), never the provisioning pool.</li>
 *   <li>A sweep reads the worker journal of runs left DISPATCHED/RUNNING (for example after a backend restart).
 *       It never re-dispatches; it only records what the worker reports, or RECOVERY_REQUIRED.</li>
 *   <li>A finished restore run's dataset slot can be released after a DBA cleaned it up; the worker
 *       verifies the cleanup and TDM Nexus deletes nothing itself.</li>
 * </ul>
 */
@Service
public class OracleNativeExecutionService {
    private final JdbcTemplate jdbc;
    private final OracleNativeService plans;
    private final OracleNativeWorkerClient workers;
    private final DataSourceService sources;
    private final ExecutorService executor;
    private final ObjectMapper json = new ObjectMapper();
    private final ClusterLeaseService leases;
    /** Runs this JVM has queued or is calling a worker for; the sweep leaves them alone. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    static final Duration STALE_AFTER = Duration.ofMinutes(2);

    /** Tests: caller-supplied executor, no cluster lease. */
    public OracleNativeExecutionService(JdbcTemplate jdbc, OracleNativeService plans, OracleNativeWorkerClient workers,
                                        DataSourceService sources, ExecutorService executor) {
        this(jdbc, plans, workers, sources, executor, null);
    }

    @Autowired
    public OracleNativeExecutionService(JdbcTemplate jdbc, OracleNativeService plans, OracleNativeWorkerClient workers,
                                        DataSourceService sources, OracleNativeExecutor executor, ClusterLeaseService leases) {
        this(jdbc, plans, workers, sources, executor.executor(), leases);
    }

    OracleNativeExecutionService(JdbcTemplate jdbc, OracleNativeService plans, OracleNativeWorkerClient workers,
                                 DataSourceService sources, ExecutorService executor, ClusterLeaseService leases) {
        this.jdbc = jdbc; this.plans = plans; this.workers = workers; this.sources = sources; this.executor = executor; this.leases = leases;
    }
    public record PreviewRequest(String workerId, String untilScn, boolean wholeDatabaseAcknowledged) {}
    public record Confirmation(boolean isolatedRestoreAcknowledged) {}
    /** The operator confirms the auxiliary is shut down and the staging directory has been emptied by a DBA. */
    public record ReleaseRequest(boolean operatorCleanupConfirmed) {}
    public record LifecycleRequest(String workerId, String operation, String parentRunId, String previousRunId,
                                   String untilScn, boolean isolatedLifecycleAcknowledged) {}
    private static final Set<String> LIFECYCLE = Set.of("OPEN", "BOOKMARK", "PROVISION", "REFRESH", "REWIND", "CAPTURE_IMAGE", "INCREMENTAL_REFRESH");
    private static final Set<String> BRANCHES = Set.of("PROVISION", "REFRESH", "REWIND", "INCREMENTAL_REFRESH");
    public Map<String, Object> configuration() {
        admin();
        var visible = new ArrayList<Map<String, Object>>();
        for (var worker : workers.workers()) {
            try { sources.getSourceCapable(worker.sourceId()); }
            catch (ApiException denied) { continue; }
            visible.add(Map.of("id", worker.id(), "label", worker.label(), "sourceId", worker.sourceId()));
        }
        return Map.of("enabled", workers.enabled(), "workers", visible, "scope", "RESTORE_NOOPEN_CLOSED_SNAPSHOT",
                "lifecycleEnabled", workers.lifecycleEnabled(), "lifecycleOperations", LIFECYCLE.stream().sorted().toList(),
                "labQualified", false, "applicationCutoverEnabled", false);
    }
    public Map<String, Object> lifecyclePreview(LifecycleRequest request) {
        var principal = admin();
        if (!workers.lifecycleEnabled()) throw ApiException.bad("Native lifecycle execution is disabled until an isolated lab is configured.");
        if (request == null || !request.isolatedLifecycleAcknowledged() || request.operation() == null || !LIFECYCLE.contains(request.operation()))
            throw ApiException.bad("Choose a supported lifecycle operation and acknowledge isolated-lab writes and downtime.");
        var worker = workers.worker(request.workerId());
        var plan = plans.plan(settings(worker, request.untilScn()));
        var payload = new LinkedHashMap<String, Object>();
        String id = UUID.randomUUID().toString();
        payload.put("action", "probe"); payload.put("runId", id); payload.put("profileId", worker.id());
        payload.put("operation", request.operation()); payload.put("parameters", plan.parameters());
        payload.put("sourceDatabaseName", plan.readiness().inventory().databaseName());
        if (!"CAPTURE_IMAGE".equals(request.operation())) {
            var parent = owned(request.parentRunId(), principal);
            var evidence = read((String) parent.get("evidence_json"));
            payload.put("parentRunId", request.parentRunId()); payload.put("parentProfileId", parent.get("worker_id"));
            payload.put("parentDbid", evidence.get("auxiliaryDbid"));
            if (evidence.containsKey("snapshot")) { payload.put("parentSnapshot", evidence.get("snapshot")); payload.put("parentSnapshotGuid", evidence.get("snapshotGuid")); }
        }
        if (Set.of("REFRESH", "REWIND").contains(request.operation())) payload.put("previousRunId", request.previousRunId());
        validateLifecycle(payload, worker, principal);
        var evidence = workers.call(worker, payload);
        if (!"READY".equals(evidence.get("status")) || !(evidence.get("profileDigest") instanceof String digest) || !digest.matches("[a-f0-9]{64}"))
            throw ApiException.bad("Lifecycle preflight blocked. Inspect the isolated worker's evidence; no lifecycle operation was dispatched.");
        payload.put("expectedProfileDigest", digest);
        jdbc.update("INSERT INTO oracle_native_runs(id,owner_user_id,source_id,worker_id,status,stage,request_json,evidence_json,expires_at) VALUES(?,?,?,?,?,?,?,?,?)",
                id, principal.userId(), worker.sourceId(), worker.id(), "PREVIEW", "PREFLIGHT", write(payload), write(sanitize(evidence)), Timestamp.from(Instant.now().plusSeconds(1800)));
        event(id, "PREVIEW", "PREFLIGHT"); return get(id);
    }
    private void validateLifecycle(Map<String, Object> payload, OracleNativeWorkerClient.Worker worker, AccessPrincipal principal) {
        if (!workers.lifecycleEnabled()) throw ApiException.bad("Native lifecycle execution is disabled.");
        String op = String.valueOf(payload.get("operation"));
        if (!LIFECYCLE.contains(op)) throw ApiException.bad("Unsupported native lifecycle operation.");
        if (!"CAPTURE_IMAGE".equals(op)) {
            var parent = owned((String) payload.get("parentRunId"), principal);
            var other = workers.worker((String) parent.get("worker_id"));
            if (!Objects.equals(worker.sourceId(), other.sourceId()) || !Objects.equals(worker.host(), other.host())
                    || !Objects.equals(worker.user(), other.user()) || !Objects.equals(worker.settings().oracleHome(), other.settings().oracleHome()))
                throw ApiException.bad("Native branches must share the same source, isolated host, OS account and Oracle home.");
            var allowed = "OPEN".equals(op) ? Set.of("SNAPSHOT_CAPTURED") : "BOOKMARK".equals(op) ? Set.of("OPEN_RESTRICTED") : Set.of("BOOKMARK_CAPTURED", "IMAGE_CAPTURED");
            if (!allowed.contains(parent.get("status"))) throw ApiException.bad("The parent is not in the required state. Refresh its worker evidence.");
            var evidence = read((String) parent.get("evidence_json"));
            if (!Objects.equals(evidence.get("auxiliaryDbid"), payload.get("parentDbid"))
                    || !Objects.equals(evidence.get("snapshot"), payload.get("parentSnapshot")) || !Objects.equals(evidence.get("snapshotGuid"), payload.get("parentSnapshotGuid")))
                throw ApiException.bad("Parent identity changed; create a new lifecycle preview.");
            if (!"INCREMENTAL_REFRESH".equals(op)) {
                var parentRequest = read((String) parent.get("request_json"));
                var parentParameters = (Map<?, ?>) parentRequest.get("parameters");
                var parameters = (Map<?, ?>) payload.get("parameters");
                if (!Objects.equals(parentParameters.get("untilScnExclusive"), parameters.get("untilScnExclusive")))
                    throw ApiException.bad("Use the selected parent's recovery SCN. Only incremental recovery can advance the source recovery boundary.");
            }
            if (BRANCHES.contains(op)) {
                if (worker.settings().zfsDataset().equals(other.settings().zfsDataset()) || worker.settings().stagingDatabaseName().equals(other.settings().stagingDatabaseName()))
                    throw ApiException.bad("Use a fresh dataset and SID for a branch. Existing databases are never overwritten.");
            } else if (!worker.id().equals(other.id())) throw ApiException.bad("Open and bookmark use the parent's worker profile.");
        }
        if (Set.of("REFRESH", "REWIND").contains(op)) {
            var previous = owned((String) payload.get("previousRunId"), principal);
            if (!Objects.equals(previous.get("source_id"), worker.sourceId()) || !"OPEN_RESTRICTED".equals(previous.get("status")))
                throw ApiException.bad("Select the previous restricted-open branch from the same source. It will be retained, not replaced.");
            var previousWorker = workers.worker((String) previous.get("worker_id"));
            if (worker.host().equals(previousWorker.host()) && (worker.settings().zfsDataset().equals(previousWorker.settings().zfsDataset())
                    || worker.settings().stagingDatabaseName().equals(previousWorker.settings().stagingDatabaseName())))
                throw ApiException.bad("Refresh/rewind must use a different dataset and SID from the retained branch.");
            var previousParameters = (Map<?, ?>) read((String) previous.get("request_json")).get("parameters");
            var parameters = (Map<?, ?>) payload.get("parameters");
            var before = new java.math.BigInteger(String.valueOf(previousParameters.get("untilScnExclusive")));
            var after = new java.math.BigInteger(String.valueOf(parameters.get("untilScnExclusive")));
            if ("REFRESH".equals(op) && after.compareTo(before) < 0 || "REWIND".equals(op) && after.compareTo(before) > 0)
                throw ApiException.bad("The selected image is on the wrong side of the previous source recovery boundary for this action.");
        }
    }
    public Map<String, Object> preview(PreviewRequest request) {
        var principal = admin();
        if (request == null || !request.wholeDatabaseAcknowledged()) throw ApiException.bad("Confirm whole-database scope.");
        var worker = workers.worker(request.workerId());
        var settings = settings(worker, request.untilScn());
        var plan = plans.plan(settings); // Fresh permission and source identity checks.
        String id = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "probe"); payload.put("runId", id); payload.put("profileId", worker.id());
        payload.put("parameters", plan.parameters());
        payload.put("sourceDatabaseName", plan.readiness().inventory().databaseName());
        var evidence = workers.call(worker, payload);
        if (!"READY".equals(evidence.get("status")) || !(evidence.get("profileDigest") instanceof String digest)
                || !digest.matches("[a-f0-9]{64}")) throw ApiException.bad("Worker preflight blocked this restore. Check the isolated host's local evidence.");
        payload.put("expectedProfileDigest", evidence.get("profileDigest"));
        jdbc.update("INSERT INTO oracle_native_runs(id,owner_user_id,source_id,worker_id,status,stage,request_json,evidence_json,expires_at) VALUES(?,?,?,?,?,?,?,?,?)",
                id, principal.userId(), worker.sourceId(), worker.id(), "PREVIEW", "PREFLIGHT", write(payload), write(sanitize(evidence)),
                Timestamp.from(Instant.now().plusSeconds(1800)));
        event(id, "PREVIEW", "PREFLIGHT");
        return get(id);
    }
    public Map<String, Object> execute(String id, Confirmation confirmation) {
        var principal = admin();
        var row = owned(id, principal);
        if (confirmation == null || !confirmation.isolatedRestoreAcknowledged()) throw ApiException.bad("Explicit approval of this isolated operation is required, including its stated writes and downtime.");
        if (!"PREVIEW".equals(row.get("status"))) throw ApiException.bad("This preview was already used. Inspect or reconcile its run instead of replaying it.");
        var worker = workers.worker((String) row.get("worker_id"));
        var payload = read((String) row.get("request_json"));
        if (payload.containsKey("operation")) validateLifecycle(payload, worker, principal);
        @SuppressWarnings("unchecked") var parameters = (Map<String, String>) payload.get("parameters");
        var fresh = plans.plan(settings(worker, parameters.get("untilScnExclusive")));
        if (!fresh.parameters().equals(parameters) || !Objects.equals(fresh.readiness().inventory().databaseName(), payload.get("sourceDatabaseName")))
            throw ApiException.bad("Source identity or worker settings changed. Create a fresh preview.");
        String resource = worker.host().toLowerCase(Locale.ROOT) + "/" + parameters.get("zfsDataset");
        if (Set.of("OPEN", "BOOKMARK").contains(String.valueOf(payload.get("operation"))))
            resource = "native-state/" + payload.get("parentRunId"); // Consume a live state once, not the immutable snapshot.
        try {
            if (jdbc.update("UPDATE oracle_native_runs SET status='DISPATCHED',stage='WORKER',resource_key=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PREVIEW' AND expires_at>CURRENT_TIMESTAMP",
                    resource, id) != 1) throw ApiException.bad("Preview expired or was consumed. Create a new preview only after checking run status.");
        } catch (DuplicateKeyException conflict) { throw ApiException.bad("This isolated dataset already has a native operation. Reconcile it; do not overwrite it."); }
        event(id, "DISPATCHED", "WORKER");
        payload.put("action", "execute");
        inFlight.add(id);
        try {
            executor.submit(() -> {
                try {
                    // A long-queued run may have been reconciled meanwhile (by another node): never dispatch it then.
                    if (jdbc.update("UPDATE oracle_native_runs SET status='RUNNING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='DISPATCHED'", id) != 1) return;
                    event(id, "RUNNING", "WORKER");
                    update(id, workers.call(worker, payload));
                } catch (Exception failure) { uncertain(id); }
                finally { inFlight.remove(id); }
            });
        } catch (RejectedExecutionException busy) {
            // Nothing was sent to the worker: free the slot and say so, instead of leaving an uncertain run.
            inFlight.remove(id);
            if (jdbc.update("UPDATE oracle_native_runs SET status='BLOCKED',stage='PREFLIGHT',resource_key=NULL,evidence_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='DISPATCHED'",
                    write(Map.of("status", "BLOCKED", "stage", "PREFLIGHT", "errorCode", "EXECUTOR_BUSY")), id) == 1) event(id, "BLOCKED", "PREFLIGHT");
            throw ApiException.conflict("All native worker slots are busy. Nothing was sent to the worker; create a new preview later.");
        } catch (RuntimeException failure) { inFlight.remove(id); uncertain(id); }
        return get(id);
    }

    /**
     * Free the dataset slot of a finished restore run so a new restore can use the dataset. TDM Nexus deletes
     * nothing: a DBA shuts the auxiliary down and empties the staging directory first. The worker refuses
     * unless its lock is free, the SID is idle, the run is finished and the staging directory is empty.
     * Lifecycle runs (OPEN, BOOKMARK, branches) keep their slots; they are released on the worker by the DBA.
     */
    public Map<String, Object> release(String id, ReleaseRequest request) {
        var principal = admin();
        var row = owned(id, principal);
        if (request == null || !request.operatorCleanupConfirmed())
            throw ApiException.bad("Confirm that a DBA has shut down the auxiliary and emptied the staging directory. TDM Nexus deletes nothing.");
        var payload = read((String) row.get("request_json"));
        if (payload.containsKey("operation")) throw ApiException.bad("Only restore runs can be released here. Lifecycle runs keep their datasets.");
        String status = String.valueOf(row.get("status"));
        if (!Set.of("SNAPSHOT_CAPTURED", "RECOVERY_REQUIRED").contains(status))
            throw ApiException.bad(Set.of("DISPATCHED", "RUNNING").contains(status)
                    ? "The run may still be working. Check worker status first." : "This run holds no dataset slot to release (" + status + ").");
        Integer children = jdbc.queryForObject("SELECT COUNT(*) FROM oracle_native_runs WHERE request_json LIKE ? AND status NOT IN ('BLOCKED','RELEASED')",
                Integer.class, "%\"parentRunId\":\"" + id + "\"%");
        if (children != null && children > 0) throw ApiException.bad("A lifecycle run uses this restore as its parent. Release it from the lifecycle chain first.");
        var worker = workers.worker((String) row.get("worker_id"));
        payload.put("action", "release");
        Map<String, Object> evidence;
        try { evidence = workers.call(worker, payload); }
        catch (Exception failure) { throw ApiException.bad("The worker could not be reached; the slot stays reserved."); }
        if (!"RELEASED".equals(evidence.get("status")))
            throw ApiException.bad("The worker refused to release the dataset (" + sanitize(evidence).getOrDefault("errorCode", "UNKNOWN")
                    + "). Check that the auxiliary is shut down and the staging directory is empty.");
        if (jdbc.update("UPDATE oracle_native_runs SET status='RELEASED',resource_key=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status=?", id, status) == 1)
            event(id, "RELEASED", "COMPLETE");
        return get(id);
    }

    /**
     * Runs left DISPATCHED or RUNNING without a live call in this JVM (backend restart, lost thread) are
     * reconciled from the worker journal. Read-only on the worker: nothing is re-dispatched.
     */
    @Scheduled(initialDelayString = "${scenara.oracle-native.reconcile-initial-delay-ms:60000}",
               fixedDelayString = "${scenara.oracle-native.reconcile-interval-ms:120000}")
    public void reconcileInterrupted() {
        if (!workers.enabled()) return;
        if (leases != null && !leases.acquire("oracle-native-reconcile", Duration.ofSeconds(100))) return;
        List<Map<String, Object>> stale;
        try {
            stale = jdbc.queryForList("SELECT id, worker_id, request_json FROM oracle_native_runs WHERE status IN ('DISPATCHED','RUNNING') AND updated_at < ?",
                    Timestamp.from(Instant.now().minus(STALE_AFTER)));
        } catch (Exception unavailable) { return; }
        for (var row : stale) {
            String id = (String) row.get("id");
            if (inFlight.contains(id)) continue;
            try {
                var worker = workers.worker((String) row.get("worker_id"));
                var payload = read((String) row.get("request_json"));
                payload.put("action", "status");
                update(id, workers.call(worker, payload));
            } catch (Exception failure) { uncertain(id); }
        }
    }
    public Map<String, Object> reconcile(String id) {
        var row = owned(id, admin());
        if ("PREVIEW".equals(row.get("status"))) return get(id);
        var worker = workers.worker((String) row.get("worker_id"));
        var payload = read((String) row.get("request_json")); payload.put("action", "status");
        // Read worker journal only. Never re-dispatch RMAN on a timeout/restart.
        try { update(id, workers.call(worker, payload)); }
        catch (Exception failure) { uncertain(id); }
        return get(id);
    }
    public List<Map<String, Object>> list() {
        var principal = admin();
        List<Map<String, Object>> result = new ArrayList<>();
        for (String id : jdbc.queryForList("SELECT id FROM oracle_native_runs WHERE owner_user_id=? ORDER BY created_at DESC FETCH FIRST 50 ROWS ONLY", String.class, principal.userId())) {
            try { result.add(get(id)); } catch (ApiException inaccessible) { /* Re-check current source visibility. */ }
        }
        return result;
    }
    public Map<String, Object> get(String id) {
        var row = owned(id, admin());
        var result = new LinkedHashMap<String, Object>();
        for (var key : List.of("id", "source_id", "worker_id", "status", "stage", "created_at", "updated_at", "expires_at")) result.put(key, row.get(key));
        result.put("evidence", read((String) row.get("evidence_json")));
        result.put("events", jdbc.queryForList("SELECT status,stage,recorded_at FROM oracle_native_events WHERE run_id=? ORDER BY event_id", id));
        result.put("usableVdb", false);
        var request = read((String) row.get("request_json"));
        result.put("operation", request.getOrDefault("operation", "RESTORE"));
        result.put("recoveryScnExclusive", ((Map<?, ?>) request.get("parameters")).get("untilScnExclusive"));
        for (var key : List.of("parentRunId", "previousRunId")) if (request.containsKey(key)) result.put(key, request.get(key));
        result.put("applicationCutoverEnabled", false);
        return result;
    }
    private Map<String, Object> owned(String id, AccessPrincipal principal) {
        if (id == null || !id.matches("[a-f0-9-]{36}")) throw ApiException.bad("Invalid native run ID.");
        var rows = jdbc.queryForList("SELECT * FROM oracle_native_runs WHERE id=? AND owner_user_id=?", id, principal.userId());
        if (rows.isEmpty()) throw ApiException.notFound("Native run not found.");
        var row = rows.get(0); sources.getSourceCapable(((Number) row.get("source_id")).longValue());
        return row;
    }
    synchronized void update(String id, Map<String, Object> evidence) {
        if ("SUPERSEDED".equals(evidence.get("status")) && String.valueOf(evidence.get("supersededBy")).matches("[a-f0-9-]{36}")) {
            jdbc.update("UPDATE oracle_native_runs SET status='SUPERSEDED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('SNAPSHOT_CAPTURED','OPEN_RESTRICTED')", id);
            return;
        }
        String status = String.valueOf(evidence.get("status"));
        if (!Set.of("RUNNING", "SNAPSHOT_CAPTURED", "OPEN_RESTRICTED", "BOOKMARK_CAPTURED", "IMAGE_CAPTURED", "BLOCKED", "RECOVERY_REQUIRED").contains(status)) status = "RECOVERY_REQUIRED";
        String stage = String.valueOf(sanitize(evidence).getOrDefault("stage", "UNKNOWN"));
        if (!Set.of("PREFLIGHT", "BACKUP_VERIFY", "AUXILIARY_START", "RMAN_DUPLICATE", "VERIFY_MOUNTED", "AUXILIARY_STOP", "ZFS_SNAPSHOT", "COMPLETE",
                "MOUNT", "OPEN_RESTRICTED", "VERIFY_DATABASE", "CLOSE_DATABASE", "SEAL_SNAPSHOT", "CLONE_DATASET", "REMAP_FILES", "INCREMENTAL_RECOVERY",
                "OPEN_RECOVERED_BRANCH", "CHANGE_DATABASE_ID", "MOUNT_NEW_IDENTITY").contains(stage)) stage = "UNKNOWN";
        if ("SNAPSHOT_CAPTURED".equals(status)) {
            var request = read(jdbc.queryForObject("SELECT request_json FROM oracle_native_runs WHERE id=?", String.class, id));
            var parameters = (Map<?, ?>) request.get("parameters");
            if (!Objects.equals(parameters.get("zfsDataset") + "@scenara-" + id, evidence.get("snapshot"))
                    || !String.valueOf(evidence.get("snapshotGuid")).matches("[1-9][0-9]{0,37}")
                    || !String.valueOf(evidence.get("auxiliaryDbid")).matches("[1-9][0-9]{0,37}")
                    || Objects.equals(parameters.get("sourceDbid"), evidence.get("auxiliaryDbid"))
                    || !(evidence.get("datafileCount") instanceof Number count) || count.longValue() < 1
                    || !"COMPLETE".equals(stage)) { status = "RECOVERY_REQUIRED"; stage = "UNKNOWN"; }
        }
        if (Set.of("OPEN_RESTRICTED", "BOOKMARK_CAPTURED", "IMAGE_CAPTURED").contains(status)) {
            var request = read(jdbc.queryForObject("SELECT request_json FROM oracle_native_runs WHERE id=?", String.class, id));
            var parameters = (Map<?, ?>) request.get("parameters");
            String op = String.valueOf(request.get("operation"));
            String expected = Set.of("OPEN", "PROVISION", "REFRESH", "REWIND").contains(op) ? "OPEN_RESTRICTED"
                    : "BOOKMARK".equals(op) ? "BOOKMARK_CAPTURED" : Set.of("CAPTURE_IMAGE", "INCREMENTAL_REFRESH").contains(op) ? "IMAGE_CAPTURED" : "INVALID";
            boolean valid = status.equals(expected) && "COMPLETE".equals(stage)
                    && String.valueOf(evidence.get("auxiliaryDbid")).matches("[1-9][0-9]{0,37}")
                    && String.valueOf(evidence.get("datasetGuid")).matches("[1-9][0-9]{0,37}");
            if ("IMAGE_CAPTURED".equals(status)) valid &= Objects.equals(parameters.get("sourceDbid"), evidence.get("auxiliaryDbid"));
            else valid &= !Objects.equals(parameters.get("sourceDbid"), evidence.get("auxiliaryDbid"));
            if (Set.of("PROVISION", "REFRESH", "REWIND").contains(op)) valid &= !Objects.equals(request.get("parentDbid"), evidence.get("auxiliaryDbid"))
                    && Objects.equals(request.get("parentSnapshot"), evidence.get("originSnapshot"));
            if (Set.of("OPEN", "BOOKMARK").contains(op)) valid &= Objects.equals(request.get("parentDbid"), evidence.get("auxiliaryDbid"));
            if (!"OPEN_RESTRICTED".equals(status)) valid &= Objects.equals(parameters.get("zfsDataset") + "@scenara-" + id, evidence.get("snapshot"))
                    && String.valueOf(evidence.get("snapshotGuid")).matches("[1-9][0-9]{0,37}")
                    && evidence.get("datafileCount") instanceof Number count && count.longValue() > 0;
            if ("INCREMENTAL_REFRESH".equals(op)) valid &= Objects.equals(parameters.get("untilScnExclusive"), evidence.get("recoveryScnExclusive"));
            if (!valid) { status = "RECOVERY_REQUIRED"; stage = "UNKNOWN"; }
        }
        // Do not regress a final result when a simultaneous status request returns an older journal.
        var safe = sanitize(evidence); safe.put("status", status); safe.put("stage", stage);
        var before = jdbc.queryForList("SELECT status, stage FROM oracle_native_runs WHERE id=?", id);
        int changed = jdbc.update("UPDATE oracle_native_runs SET status=?,stage=?,evidence_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('DISPATCHED','RUNNING','RECOVERY_REQUIRED')",
                status, stage, write(safe), id);
        // One event per real transition; repeated status reads of a long run only refresh updated_at.
        boolean same = !before.isEmpty() && status.equals(before.get(0).get("status")) && stage.equals(before.get(0).get("stage"));
        if (changed > 0 && !same) event(id, status, stage);
        if (changed > 0 && Set.of("OPEN_RESTRICTED", "BOOKMARK_CAPTURED").contains(status)) {
            var request = read(jdbc.queryForObject("SELECT request_json FROM oracle_native_runs WHERE id=?", String.class, id));
            if (Set.of("OPEN", "BOOKMARK").contains(String.valueOf(request.get("operation")))) {
                String parent = (String) request.get("parentRunId");
                if (jdbc.update("UPDATE oracle_native_runs SET status='SUPERSEDED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('SNAPSHOT_CAPTURED','OPEN_RESTRICTED')", parent) > 0)
                    event(parent, "SUPERSEDED", "COMPLETE");
            }
        }
    }
    private void uncertain(String id) { update(id, Map.of("status", "RECOVERY_REQUIRED", "stage", "UNKNOWN")); }
    private void event(String id, String status, String stage) {
        jdbc.update("INSERT INTO oracle_native_events(run_id,status,stage) VALUES(?,?,?)", id, status, stage);
    }
    static Map<String, Object> sanitize(Map<String, Object> result) {
        var safe = new LinkedHashMap<String, Object>();
        for (var key : List.of("status", "stage", "profileDigest", "snapshot", "snapshotGuid", "auxiliaryDbid", "datafileCount", "errorCode", "datasetGuid", "originSnapshot", "recoveryScnExclusive", "operation")) {
            var value = result.get(key);
            if (value instanceof Number || value instanceof String s && s.length() <= 255 && s.matches("[A-Za-z0-9_/@.:-]+")) safe.put(key, value);
        }
        return safe;
    }
    private static OracleNativeService.PlanRequest settings(OracleNativeWorkerClient.Worker worker, String scn) {
        var s = worker.settings();
        return new OracleNativeService.PlanRequest(worker.sourceId(), s.stagingHost(), s.stagingDatabaseName(), s.stagingRoot(), s.backupDirectory(), s.oracleHome(), s.zfsDataset(), scn, true);
    }
    private static AccessPrincipal admin() {
        var principal = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Sign in to manage native execution."));
        if (!principal.isAdmin() || !principal.hasPermission("virtualization.manage")) throw ApiException.forbidden("Native execution is restricted to platform administrators.");
        return principal;
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException("Native run serialization failed", e); } }
    private Map<String, Object> read(String value) { try { return json.readValue(value, new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {}); } catch (Exception e) { throw new IllegalStateException("Native run journal unreadable", e); } }
}
