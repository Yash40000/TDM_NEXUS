package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** JDBC persistence for the append-only Requirement Studio history. */
@Repository
public class RequirementAnalysisRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public RequirementAnalysisRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json.copy().findAndRegisterModules();
    }

    public record StoredRequest(long id, String title, String sourceType, String sourceProvider,
                                String sourceProject, String sourceExternalId, String sourceExternalUrl,
                                String sourceQuery, String sourceVerificationStatus, String classification,
                                Instant retentionUntil, String status, int activeRevisionNo,
                                Long ownerUserId, Long ownerGroupId, String visibility,
                                String createdBy, String approvedBy, Long approvedByUserId, Instant approvedAt,
                                String rejectedBy, Long rejectedByUserId, Instant rejectedAt, String rejectionReason,
                                Instant createdAt, Instant updatedAt) {}

    public record StoredRevision(long id, long requestId, int revisionNo, String status,
                                 String sourceRevision, String sourceHash, String content,
                                 boolean sourceContentRedacted, String redactionStatus,
                                 String classification, Instant retentionUntil, JsonNode analysis,
                                  String fingerprint, String materialReason, String providerId,
                                  String modelName, boolean modelAssisted, String aiMode,
                                  boolean hostedEgressApproved, String createdBy,
                                  Long createdByUserId, Instant createdAt) {}

    public record StoredEvent(long id, long requestId, Integer revisionNo,
                              Integer expectedRevisionNo, String fingerprint, String type,
                              String actor, Long actorUserId, String message, JsonNode detail,
                              String classification, Instant createdAt) {}

    public record StoredCandidate(long id, long requestId, long revisionId, int revisionNo,
                                  String title, String status, String fingerprint,
                                  JsonNode candidate, String proposedBy, Long proposedByUserId,
                                  String reviewedBy, Long reviewedByUserId,
                                  Instant reviewedAt, String reviewNotes, Long forgeDocumentId,
                                  boolean deidentifiedAttested, String attestedBy, Long attestedByUserId,
                                  Instant attestedAt,
                                  String evaluationVersion, String evaluationFingerprint,
                                  Instant expiresAt, Long rollbackOfCandidateId, Instant createdAt) {}

    public record VisibilityScope(long ownerUserId, Set<Long> ownerGroupIds, boolean administrator) {
        public VisibilityScope {
            ownerGroupIds = ownerGroupIds == null ? Set.of() : Set.copyOf(ownerGroupIds);
        }
    }

    public long insertRequest(String title, RequirementContracts.SourceInput source, String actor,
                              String classification, Instant retentionUntil, Long ownerUserId,
                              Long ownerGroupId, String visibility) {
        return insertRequest(title, source, actor, classification, retentionUntil, ownerUserId,
                ownerGroupId, visibility, "API".equals(source.type()) ? "API_UNVERIFIED" : "MANUAL_ATTESTED");
    }

    public long insertRequest(String title, RequirementContracts.SourceInput source, String actor,
                              String classification, Instant retentionUntil, Long ownerUserId,
                              Long ownerGroupId, String visibility, String verificationStatus) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO forge_ai_requirement_requests(" +
                            "title,source_type,source_provider,source_project,source_external_id," +
                            "source_external_url,source_query,source_verification_status,content_classification," +
                            "retention_until,status,active_revision_no,owner_user_id,owner_group_id,visibility," +
                            "created_by,created_at,updated_at) " +
                            "VALUES(?,?,?,?,?,?,?,?,?,?,'DRAFT',1,?,?,?,?,?,?)",
                    new String[]{"id"});
            int index = 0;
            statement.setString(++index, title);
            statement.setString(++index, source.type());
            statement.setString(++index, source.provider());
            statement.setString(++index, source.project());
            statement.setString(++index, source.externalId());
            statement.setString(++index, source.externalUrl());
            statement.setString(++index, source.query());
            statement.setString(++index, verificationStatus);
            statement.setString(++index, classification);
            statement.setTimestamp(++index, timestamp(retentionUntil));
            statement.setLong(++index, ownerUserId);
            if (ownerGroupId == null) statement.setNull(++index, java.sql.Types.BIGINT);
            else statement.setLong(++index, ownerGroupId);
            statement.setString(++index, visibility);
            statement.setString(++index, actor);
            Timestamp now = timestamp(Instant.now());
            statement.setTimestamp(++index, now);
            statement.setTimestamp(++index, now);
            return statement;
        }, keys);
        return key(keys);
    }

    public long insertRevision(long requestId, int revisionNo, String status,
                               String sourceRevision, String sourceHash, String content,
                               JsonNode analysis, String fingerprint, String materialReason,
                               String providerId, String modelName, boolean modelAssisted,
                               String actor, long actorUserId, String redactionStatus, String classification,
                               Instant retentionUntil) {
        return insertRevision(requestId, revisionNo, status, sourceRevision, sourceHash, content,
                analysis, fingerprint, materialReason, providerId, modelName, modelAssisted,
                modelAssisted ? "LOCAL" : "DETERMINISTIC", false, actor, actorUserId,
                redactionStatus, classification, retentionUntil);
    }

    public long insertRevision(long requestId, int revisionNo, String status,
                               String sourceRevision, String sourceHash, String content,
                               JsonNode analysis, String fingerprint, String materialReason,
                               String providerId, String modelName, boolean modelAssisted,
                               String aiMode, boolean hostedEgressApproved,
                               String actor, long actorUserId, String redactionStatus, String classification,
                               Instant retentionUntil) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO forge_ai_requirement_revisions(" +
                            "request_id,revision_no,revision_status,source_revision,source_hash,source_content," +
                            "source_content_redacted,redaction_status,content_classification,retention_until," +
                            "analysis_json,plan_fingerprint,material_reason,provider_id,model_name,model_assisted," +
                            "ai_mode,hosted_egress_approved,created_by,created_by_user_id,created_at) " +
                            "VALUES(?,?,?,?,?,?,FALSE,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    new String[]{"id"});
            int index = 0;
            statement.setLong(++index, requestId);
            statement.setInt(++index, revisionNo);
            statement.setString(++index, status);
            statement.setString(++index, sourceRevision);
            statement.setString(++index, sourceHash);
            statement.setString(++index, content);
            statement.setString(++index, redactionStatus);
            statement.setString(++index, classification);
            statement.setTimestamp(++index, timestamp(retentionUntil));
            statement.setString(++index, write(analysis));
            statement.setString(++index, fingerprint);
            statement.setString(++index, materialReason);
            statement.setString(++index, providerId);
            statement.setString(++index, modelName);
            statement.setBoolean(++index, modelAssisted);
            statement.setString(++index, aiMode);
            statement.setBoolean(++index, hostedEgressApproved);
            statement.setString(++index, actor);
            statement.setLong(++index, actorUserId);
            statement.setTimestamp(++index, timestamp(Instant.now()));
            return statement;
        }, keys);
        return key(keys);
    }

    /** Locks the aggregate head so revision numbering and expected-revision checks are serial. */
    public StoredRequest lockVisible(long id, VisibilityScope scope) {
        ScopedPredicate visible = visibility(scope, "");
        List<Object> arguments = new ArrayList<>(); arguments.add(id); arguments.addAll(visible.arguments());
        List<StoredRequest> rows = jdbc.query(requestSql() + " WHERE id=?" + visible.sql() + " FOR UPDATE",
                requestMapper(), arguments.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Requirement request " + id + " not found");
        return rows.get(0);
    }

    /**
     * Approval-only access deliberately crosses private/group ownership for an independent
     * provision approver, but only while the request awaits review or when that same user is the
     * recorded terminal reviewer. All authoring paths continue to use lockVisible/getVisible.
     */
    public StoredRequest lockReadable(long id, VisibilityScope scope, boolean approvalReviewer) {
        ScopedPredicate readable = requestReadAccess(scope, approvalReviewer, "");
        List<Object> arguments = new ArrayList<>(); arguments.add(id); arguments.addAll(readable.arguments());
        List<StoredRequest> rows = jdbc.query(requestSql() + " WHERE id=?" + readable.sql() + " FOR UPDATE",
                requestMapper(), arguments.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Requirement request " + id + " not found");
        return rows.get(0);
    }

    public StoredRequest getVisible(long id, VisibilityScope scope) {
        ScopedPredicate visible = visibility(scope, "");
        List<Object> arguments = new ArrayList<>(); arguments.add(id); arguments.addAll(visible.arguments());
        List<StoredRequest> rows = jdbc.query(requestSql() + " WHERE id=?" + visible.sql(),
                requestMapper(), arguments.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Requirement request " + id + " not found");
        return rows.get(0);
    }

    public StoredRequest getReadable(long id, VisibilityScope scope, boolean approvalReviewer) {
        ScopedPredicate readable = requestReadAccess(scope, approvalReviewer, "");
        List<Object> arguments = new ArrayList<>(); arguments.add(id); arguments.addAll(readable.arguments());
        List<StoredRequest> rows = jdbc.query(requestSql() + " WHERE id=?" + readable.sql(),
                requestMapper(), arguments.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Requirement request " + id + " not found");
        return rows.get(0);
    }

    public List<StoredRequest> listVisible(VisibilityScope scope, int requestedLimit) {
        int limit = Math.max(1, Math.min(200, requestedLimit));
        if (scope.administrator()) {
            return jdbc.query(requestSql() + " ORDER BY updated_at DESC,id DESC LIMIT " + limit, requestMapper());
        }
        ScopedPredicate visible = visibility(scope, "");
        return jdbc.query(requestSql() + " WHERE 1=1" + visible.sql()
                        + " ORDER BY updated_at DESC,id DESC LIMIT " + limit,
                requestMapper(), visible.arguments().toArray());
    }

    public List<StoredRequest> listReadable(VisibilityScope scope, boolean approvalReviewer,
                                            int requestedLimit) {
        int limit = Math.max(1, Math.min(200, requestedLimit));
        if (scope.administrator()) {
            return jdbc.query(requestSql() + " ORDER BY updated_at DESC,id DESC LIMIT " + limit, requestMapper());
        }
        ScopedPredicate readable = requestReadAccess(scope, approvalReviewer, "");
        return jdbc.query(requestSql() + " WHERE 1=1" + readable.sql()
                        + " ORDER BY updated_at DESC,id DESC LIMIT " + limit,
                requestMapper(), readable.arguments().toArray());
    }

    public StoredRevision revision(long requestId, int revisionNo) {
        List<StoredRevision> rows = jdbc.query(revisionSql() + " WHERE request_id=? AND revision_no=?",
                revisionMapper(), requestId, revisionNo);
        if (rows.isEmpty()) throw ApiException.notFound(
                "Requirement revision " + requestId + "/" + revisionNo + " not found");
        return rows.get(0);
    }

    public StoredRevision revisionById(long revisionId) {
        List<StoredRevision> rows = jdbc.query(revisionSql() + " WHERE id=?", revisionMapper(), revisionId);
        if (rows.isEmpty()) throw ApiException.notFound("Requirement revision " + revisionId + " not found");
        return rows.get(0);
    }

    public List<StoredRevision> revisions(long requestId) {
        return jdbc.query(revisionSql() + " WHERE request_id=? ORDER BY revision_no DESC",
                revisionMapper(), requestId);
    }

    /**
     * Activates an ordinary revision using compare-and-swap. Approval fields are cleared because
     * any material revision invalidates a previous decision.
     */
    public boolean activateRevision(long requestId, int expectedRevisionNo, int newRevisionNo,
                                    String status) {
        return jdbc.update("UPDATE forge_ai_requirement_requests SET active_revision_no=?,status=?," +
                        "approved_by=NULL,approved_by_user_id=NULL,approved_at=NULL," +
                        "rejected_by=NULL,rejected_by_user_id=NULL,rejected_at=NULL," +
                        "rejection_reason=NULL,updated_at=? WHERE id=? AND active_revision_no=?",
                newRevisionNo, status, timestamp(Instant.now()), requestId, expectedRevisionNo) == 1;
    }

    /** A human-amended connected snapshot is no longer provider-verified. */
    public boolean downgradeConnectedVerification(long requestId, int expectedRevisionNo) {
        return jdbc.update("UPDATE forge_ai_requirement_requests SET source_verification_status='API_UNVERIFIED'," +
                        "updated_at=? WHERE id=? AND active_revision_no=? AND source_verification_status='API_VERIFIED'",
                timestamp(Instant.now()), requestId, expectedRevisionNo) == 1;
    }

    /** Atomic expected-revision decision projection; the immutable decision row remains authoritative. */
    public boolean activateDecisionRevision(long requestId, int expectedRevisionNo, int newRevisionNo,
                                            String currentStatus, String expectedFingerprint,
                                            String decision, String actor, long actorUserId, String reason) {
        Instant now = Instant.now();
        if ("APPROVED".equals(decision)) {
            return jdbc.update("UPDATE forge_ai_requirement_requests SET active_revision_no=?,status='APPROVED'," +
                            "approved_by=?,approved_by_user_id=?,approved_at=?,rejected_by=NULL,rejected_by_user_id=NULL," +
                            "rejected_at=NULL,rejection_reason=NULL," +
                            "updated_at=? WHERE id=? AND active_revision_no=? AND status=? " +
                            "AND EXISTS(SELECT 1 FROM forge_ai_requirement_revisions r WHERE " +
                            "r.request_id=forge_ai_requirement_requests.id AND r.revision_no=? AND r.plan_fingerprint=?)",
                    newRevisionNo, actor, actorUserId, timestamp(now), timestamp(now), requestId,
                    expectedRevisionNo, currentStatus, expectedRevisionNo, expectedFingerprint) == 1;
        }
        return jdbc.update("UPDATE forge_ai_requirement_requests SET active_revision_no=?,status='REJECTED'," +
                        "rejected_by=?,rejected_by_user_id=?,rejected_at=?,rejection_reason=?," +
                        "approved_by=NULL,approved_by_user_id=NULL,approved_at=NULL," +
                        "updated_at=? WHERE id=? AND active_revision_no=? AND status=? " +
                        "AND EXISTS(SELECT 1 FROM forge_ai_requirement_revisions r WHERE " +
                        "r.request_id=forge_ai_requirement_requests.id AND r.revision_no=? AND r.plan_fingerprint=?)",
                newRevisionNo, actor, actorUserId, timestamp(now), reason, timestamp(now), requestId,
                expectedRevisionNo, currentStatus, expectedRevisionNo, expectedFingerprint) == 1;
    }

    public void insertDecision(long requestId, StoredRevision reviewed, int expectedRevisionNo,
                               String decision, String reason, String actor, long actorUserId) {
        jdbc.update("INSERT INTO forge_ai_requirement_decisions(" +
                        "request_id,revision_id,revision_no,expected_revision_no,plan_fingerprint," +
                        "decision,reason,decided_by,decided_by_user_id,decided_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                requestId, reviewed.id(), reviewed.revisionNo(), expectedRevisionNo,
                reviewed.fingerprint(), decision, reason, actor, actorUserId, timestamp(Instant.now()));
    }

    public void insertEvent(long requestId, Integer revisionNo, Integer expectedRevisionNo,
                            String fingerprint, String type, String actor, long actorUserId, String message,
                            JsonNode detail) {
        jdbc.update("INSERT INTO forge_ai_requirement_events(" +
                        "request_id,revision_no,expected_revision_no,plan_fingerprint,event_type,actor,actor_user_id," +
                        "message,detail_json,content_classification,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                requestId, revisionNo, expectedRevisionNo, fingerprint, type, actor, actorUserId, message,
                write(detail), "METADATA_ONLY", timestamp(Instant.now()));
    }

    public List<StoredEvent> events(long requestId) {
        return jdbc.query("SELECT id,request_id,revision_no,expected_revision_no,plan_fingerprint," +
                        "event_type,actor,actor_user_id,message,detail_json,content_classification,created_at " +
                        "FROM forge_ai_requirement_events WHERE request_id=? ORDER BY created_at,id",
                (rs, row) -> new StoredEvent(rs.getLong("id"), rs.getLong("request_id"),
                        integer(rs, "revision_no"), integer(rs, "expected_revision_no"),
                        rs.getString("plan_fingerprint"), rs.getString("event_type"),
                        rs.getString("actor"), rs.getLong("actor_user_id"), rs.getString("message"), read(rs.getString("detail_json")),
                        rs.getString("content_classification"), instant(rs.getTimestamp("created_at"))),
                requestId);
    }

    public void insertFeedback(long requestId, int revisionNo, Integer rating, String comment,
                               JsonNode labels, String actor, long actorUserId) {
        jdbc.update("INSERT INTO forge_ai_requirement_feedback(" +
                        "request_id,revision_no,rating,comment_text,labels_json,submitted_by,submitted_by_user_id,created_at) " +
                        "VALUES(?,?,?,?,?,?,?,?)",
                requestId, revisionNo, rating, comment, write(labels), actor, actorUserId, timestamp(Instant.now()));
    }

    public StoredCandidate ensureLearningCandidate(long requestId, StoredRevision revision,
                                                    String title, JsonNode candidate, String actor,
                                                    long actorUserId, Instant expiresAt) {
        List<StoredCandidate> existing = candidatesByRevision(revision.id());
        if (!existing.isEmpty()) return existing.get(0);
        try {
            jdbc.update("INSERT INTO forge_ai_requirement_learning_candidates(" +
                            "request_id,revision_id,status,candidate_json,proposed_by,proposed_by_user_id,expires_at,created_at) " +
                            "VALUES(?,?,'PENDING',?,?,?,?,?)",
                    requestId, revision.id(), write(candidate), actor, actorUserId,
                    timestamp(expiresAt), timestamp(Instant.now()));
        } catch (DuplicateKeyException ignored) {
            // Concurrent feedback for the same immutable revision converges on one candidate.
        }
        return candidatesByRevision(revision.id()).get(0);
    }

    public StoredCandidate candidate(long id, VisibilityScope scope) {
        ScopedPredicate visible = visibility(scope, "q.");
        List<Object> arguments = new ArrayList<>(); arguments.add(id); arguments.addAll(visible.arguments());
        List<StoredCandidate> rows = jdbc.query(candidateSql() + " WHERE c.id=?" + visible.sql(),
                candidateMapper(), arguments.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Learning candidate " + id + " not found");
        return rows.get(0);
    }

    public List<StoredCandidate> candidates(String status, int requestedLimit, VisibilityScope scope) {
        int limit = Math.max(1, Math.min(200, requestedLimit));
        ScopedPredicate visible = visibility(scope, "q.");
        List<Object> arguments = new ArrayList<>();
        if (status == null || status.isBlank()) {
            return jdbc.query(candidateSql() + " WHERE 1=1" + visible.sql()
                            + " ORDER BY c.created_at DESC,c.id DESC LIMIT " + limit,
                    candidateMapper(), visible.arguments().toArray());
        }
        arguments.add(status); arguments.addAll(visible.arguments());
        return jdbc.query(candidateSql() + " WHERE c.status=?" + visible.sql()
                        + " ORDER BY c.created_at DESC,c.id DESC LIMIT " + limit,
                candidateMapper(), arguments.toArray());
    }

    public boolean promoteCandidate(long id, String actor, long actorUserId, String notes, Long documentId,
                                    boolean deidentifiedAttested,
                                    String evaluationVersion, String evaluationFingerprint,
                                    Instant expiresAt, Long rollbackOfCandidateId) {
        Instant now = Instant.now();
        return jdbc.update("UPDATE forge_ai_requirement_learning_candidates SET status='PROMOTED'," +
                        "reviewed_by=?,reviewed_by_user_id=?,reviewed_at=?,review_notes=?,forge_document_id=?," +
                        "deidentified_attested=?,attested_by=?,attested_by_user_id=?,attested_at=?,evaluation_version=?," +
                        "evaluation_fingerprint=?,expires_at=?,rollback_of_candidate_id=? " +
                        "WHERE id=? AND status='PENDING'",
                actor, actorUserId, timestamp(now), notes, documentId, deidentifiedAttested,
                actor, actorUserId, timestamp(now), evaluationVersion,
                evaluationFingerprint, timestamp(expiresAt), rollbackOfCandidateId, id) == 1;
    }

    public boolean rejectCandidate(long id, String actor, long actorUserId, String notes) {
        return jdbc.update("UPDATE forge_ai_requirement_learning_candidates SET status='REJECTED'," +
                        "reviewed_by=?,reviewed_by_user_id=?,reviewed_at=?,review_notes=? WHERE id=? AND status='PENDING'",
                actor, actorUserId, timestamp(Instant.now()), notes, id) == 1;
    }

    private List<StoredCandidate> candidatesByRevision(long revisionId) {
        return jdbc.query(candidateSql() + " WHERE c.revision_id=?", candidateMapper(), revisionId);
    }

    private record ScopedPredicate(String sql, List<Object> arguments) {}

    private static ScopedPredicate visibility(VisibilityScope scope, String prefix) {
        if (scope.administrator()) return new ScopedPredicate("", List.of());
        List<Object> arguments = new ArrayList<>();
        arguments.add(scope.ownerUserId());
        String sql = " AND ((" + prefix + "visibility='PRIVATE' AND " + prefix + "owner_user_id=?)";
        if (!scope.ownerGroupIds().isEmpty()) {
            sql += " OR (" + prefix + "visibility='GROUP' AND " + prefix + "owner_group_id IN (" +
                    String.join(",", Collections.nCopies(scope.ownerGroupIds().size(), "?")) + "))";
            arguments.addAll(scope.ownerGroupIds());
        }
        return new ScopedPredicate(sql + ")", List.copyOf(arguments));
    }

    private static ScopedPredicate requestReadAccess(VisibilityScope scope, boolean approvalReviewer,
                                                     String prefix) {
        if (scope.administrator()) return new ScopedPredicate("", List.of());
        String outerRequestPrefix = prefix == null || prefix.isBlank()
                ? "forge_ai_requirement_requests." : prefix;
        List<Object> arguments = new ArrayList<>();
        arguments.add(scope.ownerUserId());
        String predicate = "((" + prefix + "visibility='PRIVATE' AND " + prefix + "owner_user_id=?)";
        if (!scope.ownerGroupIds().isEmpty()) {
            predicate += " OR (" + prefix + "visibility='GROUP' AND " + prefix + "owner_group_id IN (" +
                    String.join(",", Collections.nCopies(scope.ownerGroupIds().size(), "?")) + "))";
            arguments.addAll(scope.ownerGroupIds());
        }
        if (approvalReviewer) {
            predicate += " OR (" + prefix + "status='READY_FOR_REVIEW' AND " + prefix + "owner_user_id<>? " +
                    "AND EXISTS(SELECT 1 FROM forge_ai_requirement_revisions review_revision WHERE " +
                    "review_revision.request_id=" + outerRequestPrefix + "id AND " +
                    "review_revision.revision_no=" + outerRequestPrefix + "active_revision_no AND " +
                    "review_revision.created_by_user_id<>?))" +
                    " OR (" + prefix + "approved_by_user_id=? OR " + prefix + "rejected_by_user_id=?)";
            arguments.add(scope.ownerUserId());
            arguments.add(scope.ownerUserId());
            arguments.add(scope.ownerUserId());
            arguments.add(scope.ownerUserId());
        }
        return new ScopedPredicate(" AND " + predicate + ")", List.copyOf(arguments));
    }

    private String requestSql() {
        return "SELECT id,title,source_type,source_provider,source_project,source_external_id," +
                "source_external_url,source_query,source_verification_status,content_classification,retention_until," +
                "status,active_revision_no,owner_user_id,owner_group_id,visibility,created_by," +
                "approved_by,approved_by_user_id,approved_at,rejected_by,rejected_by_user_id,rejected_at," +
                "rejection_reason,created_at,updated_at FROM forge_ai_requirement_requests";
    }

    private RowMapper<StoredRequest> requestMapper() {
        return (rs, row) -> new StoredRequest(rs.getLong("id"), rs.getString("title"),
                rs.getString("source_type"), rs.getString("source_provider"),
                rs.getString("source_project"), rs.getString("source_external_id"),
                rs.getString("source_external_url"), rs.getString("source_query"),
                rs.getString("source_verification_status"), rs.getString("content_classification"),
                instant(rs.getTimestamp("retention_until")), rs.getString("status"),
                rs.getInt("active_revision_no"), rs.getLong("owner_user_id"),
                longValue(rs, "owner_group_id"), rs.getString("visibility"), rs.getString("created_by"),
                rs.getString("approved_by"), longValue(rs, "approved_by_user_id"), instant(rs.getTimestamp("approved_at")),
                rs.getString("rejected_by"), longValue(rs, "rejected_by_user_id"), instant(rs.getTimestamp("rejected_at")),
                rs.getString("rejection_reason"), instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at")));
    }

    private String revisionSql() {
        return "SELECT id,request_id,revision_no,revision_status,source_revision,source_hash," +
                "source_content,source_content_redacted,redaction_status,content_classification," +
                "retention_until,analysis_json,plan_fingerprint,material_reason,provider_id,model_name," +
                "model_assisted,ai_mode,hosted_egress_approved,created_by,created_by_user_id,created_at " +
                "FROM forge_ai_requirement_revisions";
    }

    private RowMapper<StoredRevision> revisionMapper() {
        return (rs, row) -> new StoredRevision(rs.getLong("id"), rs.getLong("request_id"),
                rs.getInt("revision_no"), rs.getString("revision_status"),
                rs.getString("source_revision"), rs.getString("source_hash"),
                rs.getString("source_content"), rs.getBoolean("source_content_redacted"),
                rs.getString("redaction_status"), rs.getString("content_classification"),
                instant(rs.getTimestamp("retention_until")), read(rs.getString("analysis_json")),
                rs.getString("plan_fingerprint"), rs.getString("material_reason"),
                rs.getString("provider_id"), rs.getString("model_name"),
                rs.getBoolean("model_assisted"), rs.getString("ai_mode"),
                rs.getBoolean("hosted_egress_approved"), rs.getString("created_by"),
                rs.getLong("created_by_user_id"),
                instant(rs.getTimestamp("created_at")));
    }

    private String candidateSql() {
        return "SELECT c.id,c.request_id,c.revision_id,r.revision_no,q.title,c.status," +
                "r.plan_fingerprint,c.candidate_json,c.proposed_by,c.reviewed_by,c.reviewed_at," +
                "c.proposed_by_user_id,c.reviewed_by_user_id,c.review_notes,c.forge_document_id," +
                "c.deidentified_attested,c.attested_by,c.attested_by_user_id,c.attested_at," +
                "c.evaluation_version,c.evaluation_fingerprint,c.expires_at,c.rollback_of_candidate_id," +
                "c.created_at FROM forge_ai_requirement_learning_candidates c " +
                "JOIN forge_ai_requirement_revisions r ON r.id=c.revision_id AND r.request_id=c.request_id " +
                "JOIN forge_ai_requirement_requests q ON q.id=c.request_id";
    }

    private RowMapper<StoredCandidate> candidateMapper() {
        return (rs, row) -> new StoredCandidate(rs.getLong("id"), rs.getLong("request_id"),
                rs.getLong("revision_id"), rs.getInt("revision_no"), rs.getString("title"),
                rs.getString("status"), rs.getString("plan_fingerprint"),
                read(rs.getString("candidate_json")), rs.getString("proposed_by"),
                rs.getLong("proposed_by_user_id"), rs.getString("reviewed_by"),
                longValue(rs, "reviewed_by_user_id"), instant(rs.getTimestamp("reviewed_at")),
                rs.getString("review_notes"), longValue(rs, "forge_document_id"),
                rs.getBoolean("deidentified_attested"), rs.getString("attested_by"),
                longValue(rs, "attested_by_user_id"),
                instant(rs.getTimestamp("attested_at")), rs.getString("evaluation_version"),
                rs.getString("evaluation_fingerprint"), instant(rs.getTimestamp("expires_at")),
                longValue(rs, "rollback_of_candidate_id"), instant(rs.getTimestamp("created_at")));
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception exception) { throw new IllegalStateException("Could not serialize requirement state", exception); }
    }

    private JsonNode read(String value) {
        try { return value == null || value.isBlank() ? json.createObjectNode() : json.readTree(value); }
        catch (Exception exception) { throw new IllegalStateException("Stored requirement JSON is invalid", exception); }
    }

    private static long key(KeyHolder holder) {
        Number key = holder.getKey();
        if (key == null) throw new IllegalStateException("Database did not return a generated key");
        return key.longValue();
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static Integer integer(java.sql.ResultSet result, String column) throws java.sql.SQLException {
        int value = result.getInt(column); return result.wasNull() ? null : value;
    }

    private static Long longValue(java.sql.ResultSet result, String column) throws java.sql.SQLException {
        long value = result.getLong(column); return result.wasNull() ? null : value;
    }
}
