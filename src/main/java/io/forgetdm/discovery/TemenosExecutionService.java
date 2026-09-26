package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.CapsuleCrypto;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.temenos.TemenosWorkspace;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * Checkpointed staging of a completed, bounded, masked XML snapshot. This is deliberately
 * NOT a resumable source cursor: an interrupted source read gets a new attempt/snapshot.
 * Interrupted output staging can recover the complete encrypted result into a new attempt
 * without reading the source again. No lease is reused by the old and recovering worker.
 * Every payload (including preserved XML fields) is encrypted before durable storage.
 */
@Service
public class TemenosExecutionService {
    public static final int RETENTION_DAYS = 45;
    private static final Duration LEASE = Duration.ofMinutes(3);
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING", "STAGING");
    private static final int CHUNK_RECORDS = 100;
    private static final int CHUNK_CHARS = 2_000_000;
    private static final String HELD = "EXISTS (SELECT 1 FROM temenos_snapshot_hold h WHERE h.execution_id=temenos_execution.id)";

    public record Create(String workspaceId) {}
    public record Summary(String id, String workspaceId, String name, String status, String deliveryState,
                          int recordCount, int stagedRecords, int chunkCount, int attempt, String previousExecutionId,
                          String createdAt, String updatedAt, String finishedAt, String expiresAt,
                          String failureCode, String message) {}
    public record RecordsPage(String id, String status, int offset, int limit, int total, List<TemenosWorkspace.Output> records) {}
    public record Snapshot(String id, String workspaceId, TemenosWorkspace.Definition definition, TemenosWorkspace.Result result, String sourceFingerprint) {
        public Snapshot(String id, String workspaceId, TemenosWorkspace.Definition definition, TemenosWorkspace.Result result) { this(id, workspaceId, definition, result, null); }
    }
    record ChunkRef(int index, int offset, int count, String digest) {}
    record Chunk(String executionId, int index, int offset, List<TemenosWorkspace.Output> records) {}
    record Manifest(String executionId, TemenosWorkspace.Definition definition, TemenosWorkspace.Result metadata, List<ChunkRef> chunks, String sourceFingerprint) {}
    record StagingCheckpoint(String executionId, TemenosWorkspace.Result result) {}
    private static final class SourceChangedException extends RuntimeException {}
    private record Stored(Summary summary, long owner, long sourceId, String salt, String manifestCipher, String manifestIv, String stagingCipher, String stagingIv) {}

    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.forgetdm.diagnostics.RunDiagnostics diagnostics;
    private final ObjectMapper json;
    private final TemenosWorkspaceService workspaces;
    private final DataSourceService sources;
    private final CapsuleCrypto crypto;
    private final ForgeProps props;
    private final AuditService audit;
    private final ExecutorService executor;
    private final TransactionTemplate transactions;
    private final String instanceId = UUID.randomUUID().toString();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final Set<String> delivering = ConcurrentHashMap.newKeySet();
    private volatile boolean closing;

    public TemenosExecutionService(JdbcTemplate jdbc, ObjectMapper json, TemenosWorkspaceService workspaces,
                                   DataSourceService sources, CapsuleCrypto crypto, ForgeProps props,
                                   AuditService audit, ExecutorService provisioningExecutor) {
        this.jdbc = jdbc; this.json = json; this.workspaces = workspaces; this.sources = sources;
        this.crypto = crypto; this.props = props; this.audit = audit; this.executor = provisioningExecutor;
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource())));
    }

    private AccessPrincipal caller(String... permissions) {
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        for (String permission : permissions) if (!actor.hasPermission(permission)) throw ApiException.forbidden("Permission required: " + permission);
        return actor;
    }

    private void encryptionConfigured() {
        String secret = props.getCapsuleSecret();
        if (secret == null || secret.isBlank()) secret = props.getMaskingSecret();
        if (secret == null || secret.length() < 32 || secret.toLowerCase(Locale.ROOT).contains("change-me"))
            throw ApiException.bad("Encrypted Temenos exports require a private, stable forgetdm.capsule-secret of at least 32 characters. Configure it on the backend and restart; never put it in this form. Keep the same secret while exports are retained.");
    }

    public Summary create(Create request) {
        var actor = caller("provision.run", "discovery.manage", "discovery.read", "datasource.read");
        if (request == null || request.workspaceId() == null || request.workspaceId().isBlank()) throw ApiException.bad("Choose a reviewed saved workspace");
        return queue(request.workspaceId(), null, 1, actor);
    }

    private Summary queue(String workspaceId, String previous, int attempt, AccessPrincipal actor) {
        return queue(workspaceId, previous, attempt, actor, null);
    }

    private Summary queue(String workspaceId, String previous, int attempt, AccessPrincipal actor, Snapshot recovered) {
        if (closing) throw ApiException.conflict("Application is stopping; no extraction was started");
        encryptionConfigured();
        var rows = jdbc.queryForList("SELECT definition_json FROM temenos_xml_workspace WHERE id=? AND owner_user_id=?", workspaceId, actor.userId());
        if (rows.isEmpty()) throw ApiException.notFound("Workspace not found");
        var definition = recovered == null ? read((String) rows.get(0).get("definition_json"), TemenosWorkspace.Definition.class) : recovered.definition();
        var source = sources.getSourceCapable(definition.dataSourceId());
        String sourceFingerprint = recovered == null ? sourceFingerprint(source) : recovered.sourceFingerprint();
        String id = UUID.randomUUID().toString(), salt = crypto.newKeySalt();
        Instant now = Instant.now();
        // Freeze reviewed configuration, including any source filter values, encrypted at rest.
        var frozen = crypto.encrypt(write(new Manifest(id, definition, null, List.of(), sourceFingerprint)), salt);
        var checkpoint = recovered == null ? null : crypto.encrypt(write(new StagingCheckpoint(id, recovered.result())), salt);
        try { if (recovered == null) requireSourceFingerprint(definition.dataSourceId(), sourceFingerprint); }
        catch (SourceChangedException e) { throw ApiException.conflict("Source connection changed while queueing. Review it and start a new extraction."); }
        transactions.executeWithoutResult(tx -> {
            if (jdbc.update("UPDATE temenos_execution_slot SET execution_id=?,lease_until=? WHERE slot_id=1 AND (execution_id IS NULL OR lease_until<?)", id, ts(now.plus(LEASE)), ts(now)) != 1)
                throw ApiException.conflict("A Temenos extraction is already active; wait or cancel it before starting another");
            if (previous != null && jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution WHERE previous_execution_id=?", Integer.class, previous) > 0)
                throw ApiException.conflict("This failed execution already has a retry; open that attempt");
            jdbc.update("INSERT INTO temenos_execution(id,workspace_id,owner_user_id,source_id,name,status,delivery_state,previous_execution_id,attempt,key_salt,manifest_cipher,manifest_iv,created_at,updated_at,expires_at,message) VALUES(?,?,?,?,?,'QUEUED','NONE',?,?,?,?,?,?,?,?,?)",
                    id, workspaceId, actor.userId(), definition.dataSourceId(), definition.name(), previous, attempt, salt,
                    frozen.cipherTextBase64(), frozen.ivHex(), ts(now), ts(now), ts(now.plus(Duration.ofDays(RETENTION_DAYS))),
                    "Queued extraction. No application database writes.");
            if (checkpoint != null) jdbc.update("UPDATE temenos_execution SET staging_cipher=?,staging_iv=?,message=? WHERE id=?",
                    checkpoint.cipherTextBase64(), checkpoint.ivHex(), "Queued recovery of frozen masked output. Source will not be reread.", id);
        });
        active.add(id);
        try {
            audit.log(actor.username(), "TEMENOS_EXECUTION_QUEUED", "execution=" + id + "; workspace=" + workspaceId + "; attempt=" + attempt);
            // Principal is propagated, never its bearer token or database credentials.
            executor.execute(() -> AccessContext.callAs(actor, null, () -> { extract(id, workspaceId, actor); return null; }));
        } catch (RuntimeException e) {
            fail(id, "QUEUE_FAILED", "The worker could not start. Retry creates a new extraction attempt.");
            release(id);
        }
        return get(id);
    }

    private void extract(String id, String workspaceId, AccessPrincipal actor) {
        try {
            if (!transition(id, "QUEUED", "RUNNING", "Reading a consistent source snapshot; nothing is written to the source.")) return;
            if (diagnostics != null) diagnostics.emit("TEMENOS", id, null, "EXTRACTION_STARTED", "INFO", "RUNNING", Map.of(), null);
            var initial = owned(id);
            var frozen = manifest(initial);
            var definition = frozen.definition();
            TemenosWorkspace.Result result;
            if (initial.stagingCipher() != null) result = checkpoint(initial);
            else {
                requireSourceFingerprint(definition.dataSourceId(), frozen.sourceFingerprint());
                // Workspace service rechecks owner, source permissions, metadata fingerprint, and RI.
                result = workspaces.run(workspaceId);
                requireSourceFingerprint(definition.dataSourceId(), frozen.sourceFingerprint());
            }
            var chunks = chunks(id, result.records());
            var refs = chunks.stream().map(c -> new ChunkRef(c.index(), c.offset(), c.records().size(), digest(write(c)))).toList();
            var metadata = new TemenosWorkspace.Result(result.status(), result.counts(), result.loadOrder(), result.steps(), List.of(), result.sourceModified(), result.coverage(), result.checks(), result.warnings());
            var encrypted = crypto.encrypt(write(new Manifest(id, definition, metadata, refs, frozen.sourceFingerprint())), initial.salt());
            var checkpoint = crypto.encrypt(write(new StagingCheckpoint(id, result)), initial.salt());
            transactions.executeWithoutResult(tx -> {
                fenced(id, "RUNNING");
                jdbc.update("UPDATE temenos_execution SET status='STAGING',manifest_cipher=?,manifest_iv=?,staging_cipher=?,staging_iv=?,record_count=?,updated_at=?,message=? WHERE id=?",
                        encrypted.cipherTextBase64(), encrypted.ivHex(), checkpoint.cipherTextBase64(), checkpoint.ivHex(), result.records().size(), ts(Instant.now()),
                        "Frozen masked output checkpoint saved. Encrypting paginated output; interrupted staging can recover without a source reread.", id);
            });
            for (Chunk chunk : chunks) {
                var payload = crypto.encrypt(write(chunk), initial.salt());
                transactions.executeWithoutResult(tx -> {
                    fenced(id, "STAGING");
                    jdbc.update("INSERT INTO temenos_execution_chunk(execution_id,chunk_index,first_record,record_count,cipher_text,iv) VALUES(?,?,?,?,?,?)", id, chunk.index(), chunk.offset(), chunk.records().size(), payload.cipherTextBase64(), payload.ivHex());
                    jdbc.update("UPDATE temenos_execution SET staged_records=staged_records+?,chunk_count=chunk_count+1,updated_at=? WHERE id=?", chunk.records().size(), ts(Instant.now()), id);
                });
            }
            transactions.executeWithoutResult(tx -> {
                fenced(id, "STAGING");
                if (jdbc.update("UPDATE temenos_execution SET status='READY',staging_cipher=NULL,staging_iv=NULL,finished_at=?,updated_at=?,message=? WHERE id=? AND staged_records=record_count AND chunk_count=?", ts(Instant.now()), ts(Instant.now()), "Encrypted masked snapshot ready. Delivery reuses this exact snapshot; source reads are not replayed.", id, chunks.size()) != 1)
                    throw ApiException.conflict("Staged snapshot is incomplete");
            });
            audit.log(actor.username(), "TEMENOS_EXECUTION_READY", "execution=" + id + "; rows=" + result.records().size() + "; chunks=" + chunks.size());
            if (diagnostics != null) diagnostics.emit("TEMENOS", id, null, "EXTRACTION_COMPLETED", "INFO", "READY",
                    Map.of("rowsProcessed", result.records().size(), "chunk", chunks.size()), null);
        } catch (Exception e) {
            // No source exception text: drivers and masking validators can include source values.
            if (e instanceof SourceChangedException) fail(id, "SOURCE_CHANGED", "Source connection identity changed after queueing or during extraction. Output was withheld. Review the source registration; a new attempt must extract a new snapshot.");
            else fail(id, "EXTRACTION_FAILED", "Extraction or encrypted staging failed. Check reviewed mappings, source access and backend health. No partial output is available; retry starts a new source snapshot.");
            audit.log(actor.username(), "TEMENOS_EXECUTION_FAILED", "execution=" + id + "; partial output withheld; source unchanged");
            if (diagnostics != null) diagnostics.emit("TEMENOS", id, null, "EXTRACTION_EXCEPTION", "ERROR", "FAILED", Map.of(), e);
        } finally { release(id); }
    }

    private boolean transition(String id, String from, String to, String message) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            if (!leaseHeld(id)) return false;
            return jdbc.update("UPDATE temenos_execution SET status=?,message=?,updated_at=? WHERE id=? AND status=?", to, message, ts(Instant.now()), id, from) == 1;
        }));
    }

    private void fenced(String id, String status) {
        var current = jdbc.queryForList("SELECT status FROM temenos_execution WHERE id=? FOR UPDATE", id);
        if (current.isEmpty() || !status.equals(current.get(0).get("status")) || !leaseHeld(id))
            throw ApiException.conflict("Execution stopped or worker lease expired; partial output is withheld");
    }

    private boolean leaseHeld(String id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM temenos_execution_slot WHERE slot_id=1 AND execution_id=? AND lease_until>?", Integer.class, id, ts(Instant.now())) == 1;
    }

    private void fail(String id, String code, String message) {
        fail(id, code, message, false);
    }

    private void fail(String id, String code, String message, boolean onlyExpiredLease) {
        transactions.executeWithoutResult(tx -> {
            String sql = "UPDATE temenos_execution SET status='FAILED',failure_code=CASE WHEN staging_cipher IS NOT NULL THEN 'STAGING_INTERRUPTED' ELSE ? END,message=CASE WHEN staging_cipher IS NOT NULL THEN 'Output staging interrupted. Recover the encrypted frozen output without rereading the source, or explicitly start a fresh-source retry.' ELSE ? END,finished_at=?,updated_at=?,staged_records=0,chunk_count=0 WHERE id=? AND status IN ('QUEUED','RUNNING','STAGING')";
            int changed = onlyExpiredLease
                    ? jdbc.update(sql + " AND NOT EXISTS (SELECT 1 FROM temenos_execution_slot s WHERE s.execution_id=temenos_execution.id AND s.lease_until>?)", code, message, ts(Instant.now()), ts(Instant.now()), id, ts(Instant.now()))
                    : jdbc.update(sql, code, message, ts(Instant.now()), ts(Instant.now()), id);
            if (changed > 0) jdbc.update("DELETE FROM temenos_execution_chunk WHERE execution_id=?", id);
        });
    }

    private void release(String id) {
        active.remove(id);
        jdbc.update("UPDATE temenos_execution_slot SET execution_id=NULL,lease_until=NULL WHERE slot_id=1 AND execution_id=?", id);
    }

    public Summary get(String id) { return owned(id).summary(); }

    public List<Summary> list(String workspaceId) {
        var actor = caller("discovery.read", "datasource.read");
        List<Stored> rows = workspaceId == null || workspaceId.isBlank()
                ? jdbc.query("SELECT * FROM temenos_execution WHERE owner_user_id=? AND (expires_at>? OR delivery_state IN ('LOADING','UNCERTAIN') OR "+HELD+") ORDER BY created_at DESC LIMIT 100", this::stored, actor.userId(), ts(Instant.now()))
                : jdbc.query("SELECT * FROM temenos_execution WHERE owner_user_id=? AND workspace_id=? AND (expires_at>? OR delivery_state IN ('LOADING','UNCERTAIN') OR "+HELD+") ORDER BY created_at DESC LIMIT 100", this::stored, actor.userId(), workspaceId, ts(Instant.now()));
        List<Summary> visible = new ArrayList<>();
        for (Stored row : rows) {
            try { sources.getSourceCapable(row.sourceId()); visible.add(row.summary()); }
            catch (ApiException e) { /* Revoked sources must not expose their export history. */ }
        }
        return visible;
    }

    private Stored owned(String id) {
        var actor = caller("discovery.read", "datasource.read");
        var rows = jdbc.query("SELECT * FROM temenos_execution WHERE id=? AND owner_user_id=? AND (expires_at>? OR delivery_state IN ('LOADING','UNCERTAIN') OR "+HELD+")", this::stored, id, actor.userId(), ts(Instant.now()));
        if (rows.isEmpty()) throw ApiException.notFound("Execution not found or its 45-day retention expired");
        var row = rows.get(0);
        sources.getSourceCapable(row.sourceId());
        return row;
    }

    private Stored stored(ResultSet r, int ignored) throws SQLException {
        var summary = new Summary(r.getString("id"), r.getString("workspace_id"), r.getString("name"), r.getString("status"), r.getString("delivery_state"),
                r.getInt("record_count"), r.getInt("staged_records"), r.getInt("chunk_count"), r.getInt("attempt"), r.getString("previous_execution_id"),
                time(r, "created_at"), time(r, "updated_at"), time(r, "finished_at"), time(r, "expires_at"), r.getString("failure_code"), r.getString("message"));
        return new Stored(summary, r.getLong("owner_user_id"), r.getLong("source_id"), r.getString("key_salt"), r.getString("manifest_cipher"), r.getString("manifest_iv"), r.getString("staging_cipher"), r.getString("staging_iv"));
    }

    public RecordsPage records(String id, int offset, int limit) {
        caller("provision.run", "discovery.manage");
        if (offset < 0 || limit < 1 || limit > 200) throw ApiException.bad("Choose offset >= 0 and a page size of 1–200 records");
        var row = ready(id);
        var manifest = manifest(row);
        int end = (int) Math.min((long) row.summary().recordCount(), (long) offset + limit);
        List<TemenosWorkspace.Output> records = new ArrayList<>();
        for (ChunkRef ref : manifest.chunks()) {
            if (ref.offset() < end && ref.offset() + ref.count() > offset) {
                var chunk = chunk(row, ref);
                int from = Math.max(0, offset - ref.offset()), to = Math.min(ref.count(), end - ref.offset());
                records.addAll(chunk.records().subList(from, to));
            }
        }
        if (records.size() != Math.max(0, end - offset)) throw ApiException.conflict("Staged snapshot is incomplete; output withheld");
        return new RecordsPage(id, row.summary().status(), offset, limit, row.summary().recordCount(), List.copyOf(records));
    }

    public Snapshot loadSnapshot(String id) {
        caller("provision.run", "discovery.manage");
        var row = ready(id); var manifest = manifest(row);
        List<TemenosWorkspace.Output> records = new ArrayList<>();
        for (ChunkRef ref : manifest.chunks()) records.addAll(chunk(row, ref).records());
        if (records.size() != row.summary().recordCount()) throw ApiException.conflict("Staged snapshot is incomplete; output withheld");
        var meta = manifest.metadata();
        var result = new TemenosWorkspace.Result(meta.status(), meta.counts(), meta.loadOrder(), meta.steps(), List.copyOf(records), meta.sourceModified(), meta.coverage(), meta.checks(), meta.warnings());
        return new Snapshot(id, row.summary().workspaceId(), manifest.definition(), result, manifest.sourceFingerprint());
    }

    private Stored ready(String id) {
        var row = owned(id);
        if (!"READY".equals(row.summary().status())) throw ApiException.conflict("Only a complete READY snapshot can be read or delivered");
        encryptionConfigured();
        return row;
    }

    private Manifest manifest(Stored row) {
        try {
            var value = read(crypto.decrypt(row.manifestCipher(), row.manifestIv(), row.salt()), Manifest.class);
            if (!row.summary().id().equals(value.executionId()) || value.definition() == null || !Objects.equals(row.sourceId(), value.definition().dataSourceId()) || value.sourceFingerprint() == null || !value.sourceFingerprint().matches("[a-f0-9]{64}")) throw new IllegalArgumentException();
            if ("READY".equals(row.summary().status())) {
                if (value.metadata() == null || value.chunks() == null || value.chunks().size() != row.summary().chunkCount()) throw new IllegalArgumentException();
                int count = 0, index = 0;
                for (ChunkRef ref : value.chunks()) {
                    if (ref.index() != index++ || ref.offset() != count || ref.count() < 1) throw new IllegalArgumentException();
                    count += ref.count();
                }
                if (count != row.summary().recordCount()) throw new IllegalArgumentException();
            }
            return value;
        } catch (RuntimeException e) { throw ApiException.conflict("Encrypted snapshot cannot be verified. Check the stable backend capsule secret; no partial output will be returned."); }
    }

    private Chunk chunk(Stored row, ChunkRef ref) {
        try {
            var chunks = jdbc.queryForList("SELECT cipher_text,iv FROM temenos_execution_chunk WHERE execution_id=? AND chunk_index=?", row.summary().id(), ref.index());
            if (chunks.size() != 1) throw new IllegalArgumentException();
            var payload = chunks.get(0);
            String clear = crypto.decrypt((String) payload.get("cipher_text"), (String) payload.get("iv"), row.salt());
            if (!MessageDigest.isEqual(digest(clear).getBytes(StandardCharsets.US_ASCII), ref.digest().getBytes(StandardCharsets.US_ASCII))) throw new IllegalArgumentException();
            var chunk = read(clear, Chunk.class);
            if (!row.summary().id().equals(chunk.executionId()) || chunk.index() != ref.index() || chunk.offset() != ref.offset() || chunk.records().size() != ref.count()) throw new IllegalArgumentException();
            return chunk;
        } catch (RuntimeException e) { throw ApiException.conflict("Encrypted output chunk cannot be verified; no partial output will be returned"); }
    }

    public Summary cancel(String id) {
        var actor = caller("provision.run", "discovery.manage");
        var row = owned(id);
        if (!ACTIVE.contains(row.summary().status())) return row.summary();
        transactions.executeWithoutResult(tx -> {
            int changed = jdbc.update("UPDATE temenos_execution SET status='CANCELLED',staging_cipher=NULL,staging_iv=NULL,message=?,updated_at=?,finished_at=?,staged_records=0,chunk_count=0 WHERE id=? AND status IN ('QUEUED','RUNNING','STAGING')", "Cancelled. An already-started source read may finish safely; its output will not be released.", ts(Instant.now()), ts(Instant.now()), id);
            if (changed > 0) jdbc.update("DELETE FROM temenos_execution_chunk WHERE execution_id=?", id);
        });
        audit.log(actor.username(), "TEMENOS_EXECUTION_CANCELLED", "execution=" + id);
        return get(id);
    }

    public Summary retry(String id) {
        var actor = caller("provision.run", "discovery.manage");
        var row = owned(id);
        if (!"FAILED".equals(row.summary().status()) || !"NONE".equals(row.summary().deliveryState()))
            throw ApiException.conflict("Only failed pre-delivery extraction can be retried. Ready snapshots are reused; uncertain deliveries require reconciliation.");
        return queue(row.summary().workspaceId(), id, row.summary().attempt() + 1, actor);
    }

    /** New staging attempt, same validated data. Never resumes a live source cursor or an uncertain target write. */
    public Summary recoverStaging(String id) {
        var actor = caller("provision.run", "discovery.manage");
        encryptionConfigured();
        var row = owned(id);
        if (!"FAILED".equals(row.summary().status()) || !"NONE".equals(row.summary().deliveryState())
                || !"STAGING_INTERRUPTED".equals(row.summary().failureCode()) || row.stagingCipher() == null)
            throw ApiException.conflict("Only failed output staging with a complete encrypted checkpoint can be recovered; source extraction and target delivery are never replayed");
        var manifest = manifest(row);
        var result = checkpoint(row);
        var recovered = new Snapshot(id, row.summary().workspaceId(), manifest.definition(), result, manifest.sourceFingerprint());
        audit.log(actor.username(), "TEMENOS_STAGING_RECOVERY_REQUESTED", "execution=" + id + "; frozen output; no source reread");
        return queue(row.summary().workspaceId(), id, row.summary().attempt() + 1, actor, recovered);
    }

    private TemenosWorkspace.Result checkpoint(Stored row) {
        try {
            var value = read(crypto.decrypt(row.stagingCipher(), row.stagingIv(), row.salt()), StagingCheckpoint.class);
            if (!row.summary().id().equals(value.executionId()) || value.result() == null || value.result().records() == null
                    || value.result().sourceModified()) throw new IllegalArgumentException();
            return value.result();
        } catch (RuntimeException e) { throw ApiException.conflict("Frozen staging checkpoint cannot be verified. No source read or partial output was released."); }
    }

    /** Target delivery service only. Claim the frozen snapshot exactly once before any target DML. */
    public void claimDelivery(String id) {
        claimDelivery(id, null);
    }

    /** Atomically bind a reviewed destination to the claim: crashes can never lose recovery identity. */
    public void claimDelivery(String id, String planId) {
        var actor = caller("provision.run", "discovery.manage"); ready(id);
        String sql = "UPDATE temenos_execution SET delivery_state='LOADING',delivery_instance=?,delivery_lease_until=?,updated_at=?,delivery_plan_id=? WHERE id=? AND status='READY' AND delivery_state IN ('NONE','ROLLED_BACK')";
        int changed = planId == null
                ? jdbc.update(sql, instanceId, ts(Instant.now().plus(LEASE)), ts(Instant.now()), null, id)
                : jdbc.update(sql + " AND EXISTS (SELECT 1 FROM temenos_clone_delivery p WHERE p.id=? AND p.execution_id=temenos_execution.id AND p.owner_user_id=?)", instanceId, ts(Instant.now().plus(LEASE)), ts(Instant.now()), planId, id, planId, actor.userId());
        if (changed != 1)
            throw ApiException.conflict("This snapshot is already loading, committed, or uncertain. Reconcile the existing delivery; do not replay it.");
        delivering.add(id);
        audit.log(actor.username(), "TEMENOS_DELIVERY_CLAIMED", "execution=" + id);
    }

    /** No public endpoint: only the validated delivery/reconciliation service may call this. */
    public void completeDelivery(String id, String state) {
        var actor = caller("provision.run", "discovery.manage"); owned(id);
        if (!Set.of("COMMITTED", "ROLLED_BACK", "UNCERTAIN").contains(state)) throw ApiException.bad("Unsupported delivery outcome");
        if (jdbc.update("UPDATE temenos_execution SET delivery_state=?,delivery_instance=NULL,delivery_lease_until=NULL,updated_at=? WHERE id=? AND (delivery_state='UNCERTAIN' OR (delivery_state='LOADING' AND delivery_instance=?) OR (delivery_state=? AND delivery_state IN ('COMMITTED','ROLLED_BACK')))", state, ts(Instant.now()), id, instanceId, state) != 1)
            throw ApiException.conflict("Delivery outcome no longer matches the active claim; reconcile before retrying");
        delivering.remove(id);
        audit.log(actor.username(), "TEMENOS_DELIVERY_" + state, "execution=" + id);
        if (diagnostics != null) diagnostics.emit("TEMENOS", id, null, "DELIVERY_FINISHED", state.equals("UNCERTAIN") ? "ERROR" : "INFO", state, Map.of(), null);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() { maintain(); }

    @Scheduled(fixedDelay = 15000, initialDelay = 15000)
    public void maintain() {
        Instant now = Instant.now();
        if (!closing) {
            for (String id : active) jdbc.update("UPDATE temenos_execution_slot SET lease_until=? WHERE slot_id=1 AND execution_id=? AND lease_until>?", ts(now.plus(LEASE)), id, ts(now));
            for (String id : delivering) jdbc.update("UPDATE temenos_execution SET delivery_lease_until=? WHERE id=? AND delivery_state='LOADING' AND delivery_instance=? AND delivery_lease_until>?", ts(now.plus(LEASE)), id, instanceId, ts(now));
        }
        var interrupted = jdbc.queryForList("SELECT id FROM temenos_execution WHERE status IN ('QUEUED','RUNNING','STAGING') AND NOT EXISTS (SELECT 1 FROM temenos_execution_slot s WHERE s.execution_id=temenos_execution.id AND s.lease_until>?)", String.class, ts(now));
        for (String id : interrupted) fail(id, "INTERRUPTED", "Worker stopped or its lease expired. Partial output was discarded. Explicit retry creates a new attempt and source snapshot.", true);
        jdbc.update("UPDATE temenos_execution SET delivery_state='UNCERTAIN',delivery_instance=NULL,delivery_lease_until=NULL,updated_at=? WHERE delivery_state='LOADING' AND delivery_lease_until<?", ts(now), ts(now));
        jdbc.update("UPDATE temenos_execution_slot SET execution_id=NULL,lease_until=NULL WHERE lease_until<?", ts(now));
        // Forty-five-day payload retention is extended while a target outcome is unresolved.
        // Recovery needs the exact encrypted snapshot; never erase it or permit a replay.
        transactions.executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM temenos_execution_chunk WHERE execution_id IN (SELECT id FROM temenos_execution WHERE expires_at<? AND delivery_state NOT IN ('LOADING','UNCERTAIN') AND NOT "+HELD+")", ts(now));
            jdbc.update("UPDATE temenos_execution SET manifest_cipher=NULL,manifest_iv=NULL WHERE expires_at<? AND delivery_state NOT IN ('LOADING','UNCERTAIN') AND NOT "+HELD, ts(now));
            jdbc.update("DELETE FROM temenos_execution WHERE expires_at<? AND delivery_state NOT IN ('LOADING','UNCERTAIN') AND NOT "+HELD, ts(now));
        });
    }

    @PreDestroy
    public void shutdown() {
        closing = true;
        for (String id : List.copyOf(active)) { fail(id, "INTERRUPTED", "Application stopped. Explicit retry starts a new source snapshot; partial output was discarded."); release(id); }
        jdbc.update("UPDATE temenos_execution SET delivery_state='UNCERTAIN',delivery_instance=NULL,delivery_lease_until=NULL,updated_at=? WHERE delivery_state='LOADING' AND delivery_instance=?", ts(Instant.now()), instanceId);
        delivering.clear();
    }

    private static List<Chunk> chunks(String id, List<TemenosWorkspace.Output> records) {
        List<Chunk> chunks = new ArrayList<>(); List<TemenosWorkspace.Output> pending = new ArrayList<>(); int chars = 0, offset = 0;
        for (var record : records) {
            int size = record.maskedXml().length();
            if (!pending.isEmpty() && (pending.size() == CHUNK_RECORDS || chars + size > CHUNK_CHARS)) {
                chunks.add(new Chunk(id, chunks.size(), offset, List.copyOf(pending))); offset += pending.size(); pending.clear(); chars = 0;
            }
            pending.add(record); chars += size;
        }
        if (!pending.isEmpty()) chunks.add(new Chunk(id, chunks.size(), offset, List.copyOf(pending)));
        return chunks;
    }

    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw ApiException.bad("Snapshot could not be encoded"); } }
    /** Does not read the password field; only the digest, never connection strings, enters the manifest. */
    static String sourceFingerprint(DataSourceEntity source) {
        if (source == null) throw ApiException.bad("Source connection identity is unavailable");
        try {
            return digest(new ObjectMapper().writeValueAsString(Arrays.asList(source.getId(), source.getVersion(), source.getKind(), source.getJdbcUrl(), source.getUsername(), source.getRole(), source.getEnvironment())));
        } catch (Exception e) { throw ApiException.bad("Source connection identity could not be fingerprinted"); }
    }
    private void requireSourceFingerprint(Long sourceId, String expected) {
        if (expected == null || !expected.equals(sourceFingerprint(sources.getSourceCapable(sourceId)))) throw new SourceChangedException();
    }
    private <T> T read(String value, Class<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw ApiException.bad("Stored workspace/snapshot could not be read"); } }
    private static String digest(String value) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException("SHA-256 unavailable"); } }
    private static Timestamp ts(Instant instant) { return Timestamp.from(instant); }
    private static String time(ResultSet r, String column) throws SQLException { Timestamp value = r.getTimestamp(column); return value == null ? null : value.toInstant().toString(); }
}
