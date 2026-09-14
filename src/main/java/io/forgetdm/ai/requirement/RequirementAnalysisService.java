package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.AiAssistantService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static io.forgetdm.ai.requirement.RequirementContracts.RequestStatus;

/** Durable workflow around the side-effect-free requirement analysis engine. */
@Service
public class RequirementAnalysisService {
    private static final int MAX_SOURCE_CHARS = 50_000;
    private static final Duration SOURCE_RETENTION = Duration.ofDays(365);
    private static final Duration CANDIDATE_RETENTION = Duration.ofDays(180);

    private final RequirementAnalysisRepository repository;
    private final RequirementAnalysisEngine engine;
    private final OwnershipGuard ownership;
    private final AuditService audit;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public RequirementAnalysisService(RequirementAnalysisRepository repository,
                                      RequirementAnalysisEngine engine,
                                      OwnershipGuard ownership,
                                      AuditService audit,
                                      ObjectMapper json,
                                      PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.engine = engine;
        this.ownership = ownership;
        this.audit = audit;
        this.json = json.copy().findAndRegisterModules();
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public RequirementContracts.Detail create(RequirementContracts.CreateRequest raw) {
        AccessPrincipal principal = principal();
        if (raw == null) throw ApiException.bad("Requirement request is required");
        String title = bounded(raw.title(), "title", 5, 240);
        String content = content(raw.content());
        String sourceHash = RequirementAnalysisEngine.sha256(content);
        RequirementContracts.SourceInput source = source(raw.source(), sourceHash);
        Instant retentionUntil = Instant.now().plus(SOURCE_RETENTION);
        Long ownerGroupId = unambiguousGroup(principal);
        String visibility = ownerGroupId == null ? OwnershipGuard.PRIVATE : OwnershipGuard.GROUP;
        RequirementContracts.Analysis initial = emptyAnalysis();
        String fingerprint = fingerprint(sourceHash, initial);

        Long id = transactions.execute(status -> {
            long requestId = repository.insertRequest(title, source, principal.username(), "INTERNAL",
                    retentionUntil, requiredUserId(principal), ownerGroupId, visibility);
            repository.insertRevision(requestId, 1, RequestStatus.DRAFT.name(), source.sourceRevision(),
                    sourceHash, content, json.valueToTree(initial), fingerprint, "Initial immutable snapshot",
                    null, null, false, principal.username(), requiredUserId(principal), "LOCAL_ONLY", "INTERNAL", retentionUntil);
            repository.insertEvent(requestId, 1, null, fingerprint, "CREATED", principal.username(),
                    requiredUserId(principal),
                    "Created an immutable, untrusted requirement snapshot", detail("sourceType", source.type()));
            return requestId;
        });
        audit(id, "REQUIREMENT_CREATED", "Created requirement-analysis request",
                Map.of("sourceType", source.type(), "sourceHash", sourceHash, "revisionNo", 1));
        return get(Objects.requireNonNull(id));
    }

    /**
     * Internal connector seam. Only a server adapter can construct this value; public create still
     * rejects credential references and cannot claim API_VERIFIED.
     */
    public record ConnectedSnapshot(String provider, String project, String externalId,
                                    String sourceRevision, String title, String content,
                                    String contentHash, String verificationStatus,
                                    Long ownerGroupId, String visibility) {}

    public RequirementContracts.Detail createConnectedSnapshot(ConnectedSnapshot raw) {
        return createConnectedSnapshot(raw, true);
    }

    /** Connector batch imports defer success auditing until the enclosing transaction commits. */
    public RequirementContracts.Detail createConnectedSnapshot(ConnectedSnapshot raw, boolean recordSuccessAudit) {
        AccessPrincipal principal = principal();
        if (raw == null) throw ApiException.bad("Connected requirement snapshot is required");
        String provider = upper(bounded(raw.provider(), "provider", 2, 80), "");
        if (!Set.of("JIRA_CLOUD", "AZURE_DEVOPS", "SERVICENOW", "GENERIC_REST", "NORMALIZED_IMPORT")
                .contains(provider)) throw ApiException.bad("Connected snapshot provider is unsupported");
        String verification = upper(raw.verificationStatus(), "");
        if (!Set.of("API_VERIFIED", "API_UNVERIFIED").contains(verification))
            throw ApiException.bad("Connected snapshot verification status is invalid");
        if ("NORMALIZED_IMPORT".equals(provider) && !"API_UNVERIFIED".equals(verification))
            throw ApiException.bad("A user-supplied normalized import cannot claim API verification");
        if (!"NORMALIZED_IMPORT".equals(provider) && !"API_VERIFIED".equals(verification))
            throw ApiException.bad("A governed remote connector must supply verified provenance");
        String title = bounded(raw.title(), "title", 5, 240);
        String content = content(raw.content());
        String contentHash = lowerHex(raw.contentHash(), "contentHash");
        if (!constantTimeEquals(contentHash, RequirementAnalysisEngine.sha256(content)))
            throw ApiException.bad("Connected snapshot contentHash does not match normalized content");
        String project = boundedOptional(raw.project(), 160);
        String externalId = bounded(raw.externalId(), "externalId", 1, 240);
        String sourceRevision = bounded(raw.sourceRevision(), "sourceRevision", 1, 240);
        Instant retentionUntil = Instant.now().plus(SOURCE_RETENTION);
        String visibility = upper(raw.visibility(), OwnershipGuard.PRIVATE);
        Long ownerGroupId = raw.ownerGroupId();
        if (!Set.of(OwnershipGuard.PRIVATE, OwnershipGuard.GROUP).contains(visibility))
            throw ApiException.bad("Connected snapshot visibility is invalid");
        if (OwnershipGuard.PRIVATE.equals(visibility) && ownerGroupId != null)
            throw ApiException.bad("A private connected snapshot cannot carry a group owner");
        if (OwnershipGuard.GROUP.equals(visibility)) {
            if (ownerGroupId == null || (!principal.isAdmin() && !principal.groupIds().contains(ownerGroupId)))
                throw ApiException.forbidden("Connected snapshot group scope is not available to the caller");
        }
        if ("NORMALIZED_IMPORT".equals(provider)
                && (!OwnershipGuard.PRIVATE.equals(visibility) || ownerGroupId != null))
            throw ApiException.bad("A normalized user import must remain private");
        RequirementContracts.SourceInput source = new RequirementContracts.SourceInput("API", provider, project,
                externalId, null, null, null, sourceRevision);
        RequirementContracts.Analysis initial = emptyAnalysis();
        String fingerprint = fingerprint(contentHash, initial);

        Long id = transactions.execute(status -> {
            long requestId = repository.insertRequest(title, source, principal.username(), "INTERNAL",
                    retentionUntil, requiredUserId(principal), ownerGroupId, visibility, verification);
            repository.insertRevision(requestId, 1, RequestStatus.DRAFT.name(), sourceRevision, contentHash,
                    content, json.valueToTree(initial), fingerprint,
                    "Immutable normalized connector snapshot", null, null, false,
                    principal.username(), requiredUserId(principal), "LOCAL_ONLY", "INTERNAL", retentionUntil);
            repository.insertEvent(requestId, 1, null, fingerprint, "CONNECTED_SOURCE_IMPORTED",
                    principal.username(), requiredUserId(principal),
                    "Imported a bounded immutable connector snapshot",
                    detail("provider", provider, "project", project, "externalId", externalId,
                            "sourceRevision", sourceRevision, "verificationStatus", verification,
                            "sourceHash", contentHash));
            return requestId;
        });
        if (recordSuccessAudit) {
            audit(id, "REQUIREMENT_CONNECTED_SOURCE_IMPORTED", "Imported normalized requirement source",
                    Map.of("provider", provider, "externalIdHash", RequirementAnalysisEngine.sha256(externalId),
                            "sourceRevisionHash", RequirementAnalysisEngine.sha256(sourceRevision),
                            "sourceHash", contentHash, "verificationStatus", verification));
        }
        return get(Objects.requireNonNull(id));
    }

    public List<RequirementContracts.Summary> list(int limit) {
        AccessPrincipal principal = principal();
        return repository.listReadable(scope(principal), principal.hasPermission("provision.approve"), limit)
                .stream().map(this::summary).toList();
    }

    public RequirementContracts.Detail get(long id) {
        AccessPrincipal principal = principal();
        RequirementAnalysisRepository.StoredRequest request = repository.getReadable(
                id, scope(principal), principal.hasPermission("provision.approve"));
        assertOwnedOrReviewable(request, principal);
        return detail(request, principal);
    }

    public AiAssistantService.RequirementAiCatalog aiOptions() {
        AccessPrincipal principal = principal();
        AiAssistantService.RequirementAiCatalog catalog = engine.aiOptions();
        if (canUseHostedAi(principal)) return catalog;
        List<AiAssistantService.RequirementAiOption> options = catalog.options().stream().map(option ->
                !"HOSTED".equals(option.mode()) ? option : new AiAssistantService.RequirementAiOption(
                        option.id(), option.label(), option.mode(), option.model(), false,
                        option.consentRequired(), option.sendsRequirementContentOffPlatform(),
                        "Hosted Requirement AI is restricted to administrators during testing"))
                .toList();
        return new AiAssistantService.RequirementAiCatalog(catalog.hostedEgressEnabled(), options);
    }

    /** Synchronous analysis; persistence is CAS-protected after the private-model work finishes. */
    public RequirementContracts.Detail analyze(long id, String requestedProvider, String requestedModel) {
        return analyze(id, requestedProvider, requestedModel, false);
    }

    public RequirementContracts.Detail analyze(long id, String requestedProvider, String requestedModel,
                                               boolean hostedEgressApproved) {
        return analyze(id, requestedProvider, requestedModel, hostedEgressApproved, null, null);
    }

    public RequirementContracts.Detail analyze(long id, String requestedProvider, String requestedModel,
                                               boolean hostedEgressApproved, Integer expectedRevisionNo,
                                               String expectedSourceContentHash) {
        AccessPrincipal principal = principal();
        RequirementAnalysisRepository.StoredRequest snapshot = visible(id, principal, false);
        requireHostedAiPermission(id, principal, requestedProvider);
        requireMutable(snapshot.status(), "analyze");
        RequirementAnalysisRepository.StoredRevision source = repository.revision(id, snapshot.activeRevisionNo());
        validateHostedConsentSnapshot(requestedProvider, snapshot, source, expectedRevisionNo,
                expectedSourceContentHash);
        RequirementAnalysisEngine.Result result;
        try {
            authorizeHostedBeforeEgress(id, snapshot, source, principal, snapshot.title(), source.content(),
                    source.sourceHash(), requestedProvider, requestedModel, hostedEgressApproved, "ANALYZE");
            result = engine.analyze(snapshot.title(), source.content(), requestedProvider, requestedModel,
                    sourceUnverified(snapshot), hostedEgressApproved, snapshot.sourceType());
        } catch (ApiException exception) {
            auditHostedPolicyRejection(id, requestedProvider, requestedModel, hostedEgressApproved,
                    "ANALYZE_POLICY_REJECTED");
            throw exception;
        }
        String nextStatus = engine.readyForReview(result.analysis())
                ? RequestStatus.READY_FOR_REVIEW.name() : RequestStatus.NEEDS_INPUT.name();
        String nextFingerprint = fingerprint(source.sourceHash(), result.analysis());

        transactions.executeWithoutResult(status -> {
            RequirementAnalysisRepository.StoredRequest locked = repository.lockVisible(id, scope(principal));
            if (locked.activeRevisionNo() != snapshot.activeRevisionNo()) stale(snapshot.activeRevisionNo());
            int nextRevision = locked.activeRevisionNo() + 1;
            repository.insertRevision(id, nextRevision, nextStatus, source.sourceRevision(), source.sourceHash(),
                    source.content(), json.valueToTree(result.analysis()), nextFingerprint,
                    "Analyzed immutable snapshot revision " + source.revisionNo(), result.providerId(),
                    result.modelName(), result.modelAssisted(), result.aiMode(), result.hostedEgressApproved(),
                    principal.username(), requiredUserId(principal), redactionStatus(result),
                    contentClassification(result),
                    source.retentionUntil());
            if (!repository.activateRevision(id, locked.activeRevisionNo(), nextRevision, nextStatus))
                stale(locked.activeRevisionNo());
            repository.insertEvent(id, nextRevision, locked.activeRevisionNo(), nextFingerprint,
                    "ANALYZED", principal.username(), requiredUserId(principal),
                    "Compiled a review-only requirement contract",
                    detail("storyCount", result.analysis().stories().size(), "testCaseCount",
                            result.analysis().testCases().size(), "blockerCount",
                            blockerCount(result.analysis()), "modelAssisted", result.modelAssisted(),
                            "aiMode", result.aiMode(), "providerId", result.providerId(),
                            "modelName", result.modelName(), "hostedEgressApproved",
                            result.hostedEgressApproved()));
            insertHostedAiEvidence(id, nextRevision, locked.activeRevisionNo(), nextFingerprint,
                    principal, source.sourceHash(), result);
        });
        Map<String, Object> aiEvidence = aiEvidence(result);
        aiEvidence.put("expectedRevisionNo", snapshot.activeRevisionNo());
        aiEvidence.put("fingerprint", nextFingerprint);
        aiEvidence.put("status", nextStatus);
        if (result.hostedEgressApproved()) aiEvidence.put("sourceContentHash", source.sourceHash());
        audit(id, "REQUIREMENT_ANALYZED", "Analyzed requirement without execution side effects",
                aiEvidence);
        return get(id);
    }

    public RequirementContracts.Detail clarify(long id, RequirementContracts.ClarificationRequest raw) {
        AccessPrincipal principal = principal();
        if (raw == null || raw.expectedRevisionNo() == null) {
            throw ApiException.bad("expectedRevisionNo is required");
        }
        RequirementAnalysisRepository.StoredRequest snapshot = visible(id, principal, false);
        requireHostedAiPermission(id, principal, raw.aiProvider());
        if (snapshot.activeRevisionNo() != raw.expectedRevisionNo()) stale(raw.expectedRevisionNo());
        requireMutable(snapshot.status(), "clarify");
        RequirementAnalysisRepository.StoredRevision previous = repository.revision(id, snapshot.activeRevisionNo());
        String revisedContent = revisedContent(previous.content(), raw.content(), raw.answers());
        String sourceRevision = boundedOptional(raw.sourceRevision(), 240);
        if (sourceRevision == null) sourceRevision = previous.sourceRevision() + "+clarification-" + (previous.revisionNo() + 1);
        String sourceHash = RequirementAnalysisEngine.sha256(revisedContent);
        if (sourceHash.equals(previous.sourceHash()) && sourceRevision.equals(previous.sourceRevision())) {
            throw ApiException.bad("Clarification must materially change the content or source revision");
        }

        boolean humanAmendsVerifiedSource = "API_VERIFIED".equals(snapshot.sourceVerificationStatus());
        RequirementAnalysisEngine.Result result;
        try {
            authorizeHostedBeforeEgress(id, snapshot, previous, principal, snapshot.title(), revisedContent,
                    sourceHash, raw.aiProvider(), raw.aiModel(),
                    Boolean.TRUE.equals(raw.hostedEgressApproved()), "CLARIFY");
            result = engine.analyze(snapshot.title(), revisedContent, raw.aiProvider(), raw.aiModel(),
                    sourceUnverified(snapshot) || humanAmendsVerifiedSource,
                    Boolean.TRUE.equals(raw.hostedEgressApproved()), snapshot.sourceType());
        } catch (ApiException exception) {
            auditHostedPolicyRejection(id, raw.aiProvider(), raw.aiModel(),
                    Boolean.TRUE.equals(raw.hostedEgressApproved()), "CLARIFY_POLICY_REJECTED");
            throw exception;
        }
        String nextStatus = engine.readyForReview(result.analysis())
                ? RequestStatus.READY_FOR_REVIEW.name() : RequestStatus.NEEDS_INPUT.name();
        String nextFingerprint = fingerprint(sourceHash, result.analysis());
        String finalSourceRevision = sourceRevision;
        transactions.executeWithoutResult(status -> {
            RequirementAnalysisRepository.StoredRequest locked = repository.lockVisible(id, scope(principal));
            if (locked.activeRevisionNo() != raw.expectedRevisionNo()) stale(raw.expectedRevisionNo());
            if (humanAmendsVerifiedSource
                    && !repository.downgradeConnectedVerification(id, locked.activeRevisionNo()))
                throw ApiException.conflict("Connected source verification changed; reload before clarifying");
            int nextRevision = locked.activeRevisionNo() + 1;
            repository.insertRevision(id, nextRevision, nextStatus, finalSourceRevision, sourceHash,
                    revisedContent, json.valueToTree(result.analysis()), nextFingerprint,
                    "Material human clarification of revision " + previous.revisionNo(), result.providerId(),
                    result.modelName(), result.modelAssisted(), result.aiMode(), result.hostedEgressApproved(),
                    principal.username(), requiredUserId(principal), redactionStatus(result),
                    contentClassification(result),
                    previous.retentionUntil());
            if (!repository.activateRevision(id, locked.activeRevisionNo(), nextRevision, nextStatus))
                stale(locked.activeRevisionNo());
            repository.insertEvent(id, nextRevision, raw.expectedRevisionNo(), nextFingerprint,
                    "CLARIFIED", principal.username(), requiredUserId(principal),
                    "Created and analyzed an immutable clarification revision",
                    detail("answerCount", safeAnswers(raw.answers()).size(), "sourceChanged",
                            !sourceHash.equals(previous.sourceHash()), "blockerCount", blockerCount(result.analysis()),
                            "aiMode", result.aiMode(), "providerId", result.providerId(),
                            "modelName", result.modelName(), "hostedEgressApproved",
                            result.hostedEgressApproved()));
            insertHostedAiEvidence(id, nextRevision, raw.expectedRevisionNo(), nextFingerprint,
                    principal, sourceHash, result);
        });
        Map<String, Object> clarificationEvidence = aiEvidence(result);
        clarificationEvidence.put("expectedRevisionNo", raw.expectedRevisionNo());
        clarificationEvidence.put("sourceHash", sourceHash);
        clarificationEvidence.put("fingerprint", nextFingerprint);
        if (result.hostedEgressApproved()) clarificationEvidence.put("sourceContentHash", sourceHash);
        audit(id, "REQUIREMENT_CLARIFIED", "Created immutable material clarification",
                clarificationEvidence);
        return get(id);
    }

    public RequirementContracts.Detail approve(long id, RequirementContracts.DecisionRequest decision) {
        return decide(id, decision, true);
    }

    public RequirementContracts.Detail reject(long id, RequirementContracts.DecisionRequest decision) {
        return decide(id, decision, false);
    }

    public RequirementContracts.Detail feedback(long id, RequirementContracts.FeedbackRequest raw) {
        AccessPrincipal principal = principal();
        if (raw == null) throw ApiException.bad("Feedback is required");
        if (raw.rating() != null && (raw.rating() < 1 || raw.rating() > 5))
            throw ApiException.bad("rating must be between 1 and 5");
        String comment = boundedOptional(raw.comment(), 10_000);
        List<String> labels = boundedList(raw.labels(), 20, 80);
        if (raw.rating() == null && comment == null && labels.isEmpty())
            throw ApiException.bad("Provide a rating, comment, or label");

        transactions.executeWithoutResult(status -> {
            RequirementAnalysisRepository.StoredRequest request = repository.lockVisible(id, scope(principal));
            ownership.assertCanSee("requirement request", id, request.ownerUserId(),
                    request.ownerGroupId(), request.visibility());
            RequirementAnalysisRepository.StoredRevision revision = repository.revision(id, request.activeRevisionNo());
            repository.insertFeedback(id, revision.revisionNo(), raw.rating(), comment,
                    json.valueToTree(labels), principal.username(), requiredUserId(principal));
            RequirementAnalysisRepository.StoredCandidate candidate = repository.ensureLearningCandidate(
                    id, revision, request.title(), learningPattern(id, revision), principal.username(),
                    requiredUserId(principal),
                    Instant.now().plus(CANDIDATE_RETENTION));
            repository.insertEvent(id, revision.revisionNo(), revision.revisionNo(), revision.fingerprint(),
                    "FEEDBACK_RECORDED", principal.username(), requiredUserId(principal),
                    "Recorded feedback and created or retained a steward-review learning candidate",
                    detail("ratingProvided", raw.rating() != null, "commentLength",
                            comment == null ? 0 : comment.length(), "labelCount", labels.size(),
                            "candidateId", candidate.id(), "retrievalActive", false));
        });
        audit(id, "REQUIREMENT_FEEDBACK_RECORDED", "Recorded requirement feedback",
                Map.of("ratingProvided", raw.rating() != null, "commentProvided", comment != null,
                        "labelCount", labels.size(), "retrievalActive", false));
        return get(id);
    }

    public List<RequirementContracts.LearningCandidate> learningCandidates(String status, int limit) {
        AccessPrincipal principal = requireManage();
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (normalized != null && !Set.of("PENDING", "PROMOTED", "REJECTED").contains(normalized))
            throw ApiException.bad("status must be PENDING, PROMOTED, or REJECTED");
        return repository.candidates(normalized, limit, scope(principal)).stream().map(this::candidate).toList();
    }

    public RequirementContracts.LearningCandidate promote(long candidateId,
                                                           RequirementContracts.LearningDecisionRequest raw) {
        AccessPrincipal principal = requireManage();
        if (raw == null || !Boolean.TRUE.equals(raw.deidentifiedAttested()))
            throw ApiException.bad("Explicit deidentifiedAttested=true is required");
        String evaluationVersion = bounded(raw.evaluationVersion(), "evaluationVersion", 3, 120);
        String evaluationFingerprint = lowerHex(raw.evaluationFingerprint(), "evaluationFingerprint");
        int expiryDays = raw.expiryDays() == null ? 180 : raw.expiryDays();
        if (expiryDays < 1 || expiryDays > 365) throw ApiException.bad("expiryDays must be between 1 and 365");
        String notes = bounded(raw.notes(), "notes", 8, 2000);

        RequirementContracts.LearningCandidate promoted = transactions.execute(status -> {
            RequirementAnalysisRepository.StoredCandidate stored = repository.candidate(candidateId, scope(principal));
            if (!"PENDING".equals(stored.status())) throw ApiException.conflict("Learning candidate is already decided");
            if (Objects.equals(principal.userId(), stored.proposedByUserId()))
                throw ApiException.forbidden("A learning-candidate proposer cannot promote their own candidate");
            RequirementAnalysisRepository.StoredRequest request = repository.lockVisible(stored.requestId(), scope(principal));
            ownership.assertCanSee("requirement request", request.id(), request.ownerUserId(), request.ownerGroupId(), request.visibility());
            RequirementAnalysisRepository.StoredRevision revision = repository.revisionById(stored.revisionId());
            if (revision.requestId() != request.id()) throw ApiException.conflict("Candidate revision linkage is invalid");
            if (!"APPROVED".equals(revision.status()) || !"APPROVED".equals(request.status())
                    || request.activeRevisionNo() != revision.revisionNo()) {
                throw ApiException.conflict("Only the active approved revision can be promoted");
            }
            if (Objects.equals(principal.userId(), request.ownerUserId())
                    || Objects.equals(principal.userId(), request.approvedByUserId())
                    || Objects.equals(principal.userId(), revision.createdByUserId()))
                throw ApiException.forbidden("The requirement author cannot promote its learning candidate");
            if (raw.rollbackOfCandidateId() != null) {
                RequirementAnalysisRepository.StoredCandidate previous =
                        repository.candidate(raw.rollbackOfCandidateId(), scope(principal));
                if (!"PROMOTED".equals(previous.status()))
                    throw ApiException.bad("rollbackOfCandidateId must reference a promoted visible candidate");
                if (previous.requestId() != stored.requestId()
                        || !Objects.equals(previous.candidate().path("schemaVersion").asText(),
                        stored.candidate().path("schemaVersion").asText()))
                    throw ApiException.bad("Rollback candidate must belong to the same request and pattern version");
            }
            boolean changed = repository.promoteCandidate(candidateId, principal.username(), requiredUserId(principal), notes, null,
                    true, evaluationVersion, evaluationFingerprint, Instant.now().plus(Duration.ofDays(expiryDays)),
                    raw.rollbackOfCandidateId());
            if (!changed) throw ApiException.conflict("Learning candidate changed before review completed");
            repository.insertEvent(request.id(), revision.revisionNo(), revision.revisionNo(), revision.fingerprint(),
                    "LEARNING_CANDIDATE_PROMOTED", principal.username(), requiredUserId(principal),
                    "Steward promoted de-identified evidence; it is not active in retrieval",
                    detail("candidateId", candidateId, "evaluationVersion", evaluationVersion,
                            "evaluationFingerprint", evaluationFingerprint, "retrievalActive", false));
            return candidate(repository.candidate(candidateId, scope(principal)));
        });
        audit(promoted.requirementId(), "REQUIREMENT_LEARNING_CANDIDATE_PROMOTED",
                "Promoted reviewed evidence without activating live retrieval",
                Map.of("candidateId", candidateId, "evaluationFingerprint", evaluationFingerprint,
                        "retrievalActive", false));
        return promoted;
    }

    public RequirementContracts.LearningCandidate rejectCandidate(long candidateId,
                                                                  RequirementContracts.LearningDecisionRequest raw) {
        AccessPrincipal principal = requireManage();
        String notes = bounded(raw == null ? null : raw.notes(), "notes", 8, 2000);
        RequirementContracts.LearningCandidate rejected = transactions.execute(status -> {
            RequirementAnalysisRepository.StoredCandidate stored = repository.candidate(candidateId, scope(principal));
            if (Objects.equals(principal.userId(), stored.proposedByUserId()))
                throw ApiException.forbidden("A learning-candidate proposer cannot review their own candidate");
            RequirementAnalysisRepository.StoredRequest request = repository.lockVisible(stored.requestId(), scope(principal));
            ownership.assertCanSee("requirement request", request.id(), request.ownerUserId(), request.ownerGroupId(), request.visibility());
            if (!repository.rejectCandidate(candidateId, principal.username(), requiredUserId(principal), notes))
                throw ApiException.conflict("Learning candidate is already decided");
            RequirementAnalysisRepository.StoredRevision revision = repository.revisionById(stored.revisionId());
            repository.insertEvent(request.id(), revision.revisionNo(), revision.revisionNo(), revision.fingerprint(),
                    "LEARNING_CANDIDATE_REJECTED", principal.username(), requiredUserId(principal),
                    "Steward rejected a learning candidate", detail("candidateId", candidateId));
            return candidate(repository.candidate(candidateId, scope(principal)));
        });
        audit(rejected.requirementId(), "REQUIREMENT_LEARNING_CANDIDATE_REJECTED",
                "Rejected learning candidate", Map.of("candidateId", candidateId));
        return rejected;
    }

    private RequirementContracts.Detail decide(long id, RequirementContracts.DecisionRequest raw,
                                                boolean approve) {
        AccessPrincipal principal = principal();
        if (!principal.hasPermission("provision.approve"))
            throw ApiException.forbidden("Provision approval permission is required");
        if (raw == null || raw.expectedRevisionNo() == null)
            throw ApiException.bad("expectedRevisionNo is required");
        String reason = boundedOptional(raw.reason(), 2000);
        if (!approve && (reason == null || reason.length() < 8))
            throw ApiException.bad("A rejection reason of at least 8 characters is required");

        transactions.executeWithoutResult(status -> {
            RequirementAnalysisRepository.StoredRequest request = repository.lockReadable(
                    id, scope(principal), true);
            assertOwnedOrReviewable(request, principal);
            if (request.activeRevisionNo() != raw.expectedRevisionNo()) stale(raw.expectedRevisionNo());
            if (!RequestStatus.READY_FOR_REVIEW.name().equals(request.status()))
                throw ApiException.conflict("Only a READY_FOR_REVIEW requirement can be decided");
            RequirementAnalysisRepository.StoredRevision reviewed = repository.revision(id, request.activeRevisionNo());
            if (Objects.equals(principal.userId(), request.ownerUserId())
                    || Objects.equals(principal.userId(), reviewed.createdByUserId())) {
                throw ApiException.forbidden("The request or active-revision author cannot review their own plan");
            }
            RequirementContracts.Analysis analysis = analysis(reviewed);
            String recomputedSourceHash = RequirementAnalysisEngine.sha256(reviewed.content());
            String recomputedFingerprint = fingerprint(recomputedSourceHash, analysis);
            if (!constantTimeEquals(reviewed.sourceHash(), recomputedSourceHash)
                    || !constantTimeEquals(reviewed.fingerprint(), recomputedFingerprint)) {
                throw ApiException.conflict("Stored requirement content or analysis no longer matches its immutable fingerprint");
            }
            if (approve && !engine.readyForReview(analysis))
                throw ApiException.conflict("The active revision still has blockers or required questions");
            int decisionRevisionNo = reviewed.revisionNo() + 1;
            String decisionStatus = approve ? RequestStatus.APPROVED.name() : RequestStatus.REJECTED.name();
            long decisionRevisionId = repository.insertRevision(id, decisionRevisionNo, decisionStatus,
                    reviewed.sourceRevision(), reviewed.sourceHash(), reviewed.content(), reviewed.analysis(),
                     reviewed.fingerprint(), (approve ? "Approved" : "Rejected") + " reviewed revision " + reviewed.revisionNo(),
                     reviewed.providerId(), reviewed.modelName(), reviewed.modelAssisted(), reviewed.aiMode(),
                     reviewed.hostedEgressApproved(), principal.username(),
                     requiredUserId(principal), reviewed.redactionStatus(), reviewed.classification(), reviewed.retentionUntil());
            boolean activated = repository.activateDecisionRevision(id, reviewed.revisionNo(), decisionRevisionNo,
                    RequestStatus.READY_FOR_REVIEW.name(), reviewed.fingerprint(), decisionStatus,
                    principal.username(), requiredUserId(principal), reason);
            if (!activated) throw ApiException.conflict("The active revision or fingerprint changed before the decision");
            repository.insertDecision(id, reviewed, raw.expectedRevisionNo(), approve ? "APPROVE" : "REJECT",
                    reason, principal.username(), requiredUserId(principal));
            repository.insertEvent(id, decisionRevisionNo, raw.expectedRevisionNo(), reviewed.fingerprint(),
                    approve ? "APPROVED" : "REJECTED", principal.username(), requiredUserId(principal),
                    approve ? "Approved the exact active requirement fingerprint" : "Rejected the exact active requirement fingerprint",
                    detail("reviewedRevisionId", reviewed.id(), "decisionRevisionId", decisionRevisionId,
                            "expectedRevisionNo", raw.expectedRevisionNo(), "fingerprint", reviewed.fingerprint()));
        });
        audit(id, approve ? "REQUIREMENT_APPROVED" : "REQUIREMENT_REJECTED",
                approve ? "Approved immutable requirement contract" : "Rejected immutable requirement contract",
                Map.of("expectedRevisionNo", raw.expectedRevisionNo(), "reasonProvided", reason != null));
        return get(id);
    }

    private RequirementAnalysisRepository.StoredRequest visible(long id, AccessPrincipal principal,
                                                                boolean managerOnly) {
        if (managerOnly && !principal.hasPermission("assistant.manage"))
            throw ApiException.forbidden("Assistant management permission is required");
        RequirementAnalysisRepository.StoredRequest request = repository.getVisible(id, scope(principal));
        ownership.assertCanSee("requirement request", id, request.ownerUserId(), request.ownerGroupId(), request.visibility());
        return request;
    }

    private RequirementContracts.Detail detail(RequirementAnalysisRepository.StoredRequest request,
                                                AccessPrincipal principal) {
        RequirementAnalysisRepository.StoredRevision active = repository.revision(request.id(), request.activeRevisionNo());
        RequirementContracts.RevisionDetail revision = revision(active);
        boolean sensitiveConnectorMetadata = principal.hasPermission("assistant.manage");
        RequirementContracts.Source source = source(request, active, sensitiveConnectorMetadata);
        List<RequirementContracts.RevisionSummary> history = repository.revisions(request.id()).stream()
                .map(row -> new RequirementContracts.RevisionSummary(row.revisionNo(), row.status(), row.fingerprint(),
                        row.createdBy(), row.createdAt(), row.materialReason())).toList();
        List<RequirementContracts.Event> events = repository.events(request.id()).stream()
                .map(event -> new RequirementContracts.Event(event.id(), event.revisionNo(), event.type(),
                        event.actor(), event.message(), event.detail(), event.createdAt())).toList();
        boolean terminal = Set.of("APPROVED", "REJECTED").contains(request.status());
        boolean authorAccess = hasOwnedAccess(request, principal);
        boolean reviewer = principal.hasPermission("provision.approve")
                && !Objects.equals(principal.userId(), request.ownerUserId())
                && !Objects.equals(principal.userId(), active.createdByUserId());
        return new RequirementContracts.Detail(request.id(), request.title(), request.status(), source,
                active.content(), request.activeRevisionNo(), request.createdBy(), request.approvedBy(),
                request.approvedAt(), request.rejectedBy(), request.rejectedAt(), request.rejectionReason(),
                request.createdAt(), request.updatedAt(), revision, history, events,
                authorAccess && !terminal && !"ANALYZING".equals(request.status()), authorAccess,
                reviewer && "READY_FOR_REVIEW".equals(request.status()),
                reviewer && "READY_FOR_REVIEW".equals(request.status()));
    }

    private void assertOwnedOrReviewable(RequirementAnalysisRepository.StoredRequest request,
                                         AccessPrincipal principal) {
        if (hasOwnedAccess(request, principal) || hasApprovalReadAccess(request, principal)) return;
        ownership.assertCanSee("requirement request", request.id(), request.ownerUserId(),
                request.ownerGroupId(), request.visibility());
    }

    private boolean hasOwnedAccess(RequirementAnalysisRepository.StoredRequest request,
                                   AccessPrincipal principal) {
        if (principal.isAdmin() || Objects.equals(principal.userId(), request.ownerUserId())) return true;
        return OwnershipGuard.GROUP.equals(request.visibility()) && request.ownerGroupId() != null
                && principal.groupIds().contains(request.ownerGroupId());
    }

    private boolean hasApprovalReadAccess(RequirementAnalysisRepository.StoredRequest request,
                                          AccessPrincipal principal) {
        if (!principal.hasPermission("provision.approve")
                || Objects.equals(principal.userId(), request.ownerUserId())) return false;
        if (Objects.equals(principal.userId(), request.approvedByUserId())
                || Objects.equals(principal.userId(), request.rejectedByUserId())) return true;
        if (!RequestStatus.READY_FOR_REVIEW.name().equals(request.status())) return false;
        RequirementAnalysisRepository.StoredRevision active = repository.revision(
                request.id(), request.activeRevisionNo());
        return !Objects.equals(principal.userId(), active.createdByUserId());
    }

    private RequirementContracts.Summary summary(RequirementAnalysisRepository.StoredRequest request) {
        RequirementAnalysisRepository.StoredRevision active = repository.revision(request.id(), request.activeRevisionNo());
        RequirementContracts.Analysis analysis = analysis(active);
        return new RequirementContracts.Summary(request.id(), request.title(), request.status(),
                source(request, active, false), request.activeRevisionNo(), request.createdBy(),
                request.approvedBy(), request.createdAt(), request.updatedAt(), analysis.stories().size(),
                analysis.testCases().size(), blockerCount(analysis));
    }

    private RequirementContracts.RevisionDetail revision(RequirementAnalysisRepository.StoredRevision row) {
        RequirementContracts.Analysis analysis = analysis(row);
        return new RequirementContracts.RevisionDetail(row.id(), row.revisionNo(), row.status(), row.content(),
                row.sourceRevision(), row.sourceHash(), row.fingerprint(), row.materialReason(), row.providerId(),
                row.modelName(), row.modelAssisted(), row.aiMode(), row.hostedEgressApproved(),
                row.redactionStatus(), row.classification(), row.createdBy(), row.createdAt(), analysis.stories(),
                analysis.testCases(), analysis.dataRequirements(), analysis.entityMatches(), analysis.questions(),
                analysis.findings(), analysis.manifest(), analysis.agentTrace(), analysis.schemaVersion(),
                analysis.compilerVersion(), analysis.analyzedAt());
    }

    private RequirementContracts.Source source(RequirementAnalysisRepository.StoredRequest request,
                                               RequirementAnalysisRepository.StoredRevision revision,
                                               boolean includeSensitiveConnectorMetadata) {
        return new RequirementContracts.Source(request.sourceType(), request.sourceProvider(), request.sourceProject(),
                request.sourceExternalId(), includeSensitiveConnectorMetadata ? request.sourceExternalUrl() : null,
                includeSensitiveConnectorMetadata ? request.sourceQuery() : null,
                revision.sourceRevision(), revision.sourceHash(), request.sourceVerificationStatus());
    }

    private RequirementContracts.Analysis analysis(RequirementAnalysisRepository.StoredRevision revision) {
        try {
            if (revision.analysis() == null || !revision.analysis().isObject()) return emptyAnalysis();
            RequirementContracts.Analysis parsed = json.treeToValue(revision.analysis(), RequirementContracts.Analysis.class);
            return parsed == null ? emptyAnalysis() : parsed;
        } catch (Exception exception) {
            throw new IllegalStateException("Stored requirement analysis is invalid", exception);
        }
    }

    private RequirementContracts.Analysis emptyAnalysis() {
        RequirementContracts.Manifest manifest = new RequirementContracts.Manifest(
                "Analysis has not been run", List.of(),
                new RequirementContracts.Destination(null, null, null, null, null, Map.of(),
                        null, null, null, "Run analysis to create a delivery contract"),
                new RequirementContracts.Format(null, null, null, json.createObjectNode().put("status", "UNRESOLVED")),
                new RequirementContracts.Serialization("UTF-8", "DOCUMENT", ",", true, true, "NONE"),
                new RequirementContracts.RecordCounts(null, null, "Counts are unresolved"),
                new RequirementContracts.Privacy("INHERIT", null, false, List.of("No execution side effects")),
                new RequirementContracts.Retention(null, "Source-retention enforcement is a future control"),
                new RequirementContracts.Approvals(true, "NOT_READY", "Analysis and independent review are required"),
                List.of(), List.of("Requirement analysis has not been run"));
        return new RequirementContracts.Analysis(List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), manifest, List.of(), RequirementContracts.SCHEMA_VERSION,
                RequirementContracts.COMPILER_VERSION, null);
    }

    private RequirementContracts.SourceInput source(RequirementContracts.SourceInput raw, String sourceHash) {
        String type = raw == null ? "MANUAL" : upper(raw.type(), "MANUAL");
        if (!Set.of("MANUAL", "API").contains(type)) throw ApiException.bad("source.type must be MANUAL or API");
        String provider = boundedOptional(raw == null ? null : raw.provider(), 80);
        String project = boundedOptional(raw == null ? null : raw.project(), 160);
        String externalId = boundedOptional(raw == null ? null : raw.externalId(), 240);
        String externalUrl = boundedOptional(raw == null ? null : raw.externalUrl(), 1000);
        String query = boundedOptional(raw == null ? null : raw.query(), 1000);
        String credentialRef = boundedOptional(raw == null ? null : raw.credentialRef(), 120);
        String sourceRevision = boundedOptional(raw == null ? null : raw.sourceRevision(), 240);
        if ("API".equals(type)) {
            if (provider == null) throw ApiException.bad("source.provider is required for API snapshots");
            if (sourceRevision == null) throw ApiException.bad("source.sourceRevision is required for API snapshots");
            if (externalId == null && externalUrl == null && query == null)
                throw ApiException.bad("API source requires externalId, externalUrl, or query metadata");
        }
        if (externalUrl != null) validateSourceUrl(externalUrl);
        if (credentialRef != null)
            throw ApiException.bad("source.credentialRef is not accepted until a configured connector can verify ownership");
        if (sourceRevision == null) sourceRevision = "snapshot-" + sourceHash.substring(0, 16);
        return new RequirementContracts.SourceInput(type, provider, project, externalId, externalUrl,
                query, credentialRef, sourceRevision);
    }

    private void validateSourceUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null)
                throw new IllegalArgumentException();
        } catch (Exception exception) {
            throw ApiException.bad("source.externalUrl must be metadata for an HTTPS resource without embedded credentials");
        }
    }

    private static boolean sourceUnverified(RequirementAnalysisRepository.StoredRequest request) {
        return "API".equals(request.sourceType())
                && !"API_VERIFIED".equals(request.sourceVerificationStatus());
    }

    private String revisedContent(String previous, String replacement,
                                  List<RequirementContracts.ClarificationAnswer> answers) {
        String base = replacement == null || replacement.isBlank() ? previous : content(replacement);
        List<RequirementContracts.ClarificationAnswer> safe = safeAnswers(answers);
        if (safe.isEmpty() && base.equals(previous))
            throw ApiException.bad("Provide changed content or at least one clarification answer");
        StringBuilder revised = new StringBuilder(base);
        if (!safe.isEmpty()) {
            revised.append("\n\nHuman clarifications (untrusted source content):");
            for (RequirementContracts.ClarificationAnswer answer : safe) {
                revised.append("\n- ").append(answer.questionId()).append(": ").append(answer.answer());
            }
        }
        return content(revised.toString());
    }

    private List<RequirementContracts.ClarificationAnswer> safeAnswers(
            List<RequirementContracts.ClarificationAnswer> answers) {
        if (answers == null) return List.of();
        if (answers.size() > 50) throw ApiException.bad("At most 50 clarification answers are allowed");
        List<RequirementContracts.ClarificationAnswer> result = new ArrayList<>();
        for (RequirementContracts.ClarificationAnswer answer : answers) {
            if (answer == null) continue;
            String questionId = bounded(answer.questionId(), "questionId", 1, 80);
            String value = bounded(answer.answer(), "answer", 1, 4000);
            result.add(new RequirementContracts.ClarificationAnswer(questionId, value));
        }
        return List.copyOf(result);
    }

    private JsonNode learningPattern(long requestId, RequirementAnalysisRepository.StoredRevision revision) {
        RequirementContracts.Analysis analysis = analysis(revision);
        var node = json.createObjectNode();
        node.put("schemaVersion", RequirementContracts.SCHEMA_VERSION);
        node.put("compilerVersion", RequirementContracts.COMPILER_VERSION);
        node.put("requestId", requestId); node.put("revisionNo", revision.revisionNo());
        node.put("fingerprint", revision.fingerprint()); node.put("deidentified", true);
        node.put("retrievalActive", false); node.put("activationBridge", "NOT_IMPLEMENTED");
        node.set("caseTypes", json.valueToTree(analysis.testCases().stream()
                .map(RequirementContracts.TestCase::caseType).distinct().toList()));
        node.set("dataModes", json.valueToTree(analysis.dataRequirements().stream()
                .map(RequirementContracts.DataRequirement::mode).distinct().toList()));
        node.set("targetTypes", json.valueToTree(analysis.dataRequirements().stream()
                .map(item -> item.delivery().targetType()).distinct().toList()));
        node.set("findingCodes", json.valueToTree(analysis.findings().stream()
                .map(RequirementContracts.Finding::code).distinct().toList()));
        node.put("storyCount", analysis.stories().size()); node.put("testCaseCount", analysis.testCases().size());
        return node;
    }

    private RequirementContracts.LearningCandidate candidate(RequirementAnalysisRepository.StoredCandidate row) {
        return new RequirementContracts.LearningCandidate(row.id(), row.requestId(), row.revisionId(),
                row.revisionNo(), row.title(), row.status(), row.fingerprint(), row.candidate(), row.proposedBy(),
                row.reviewedBy(), row.reviewedAt(), row.reviewNotes(), row.forgeDocumentId(),
                row.deidentifiedAttested(), row.attestedBy(), row.attestedAt(), row.evaluationVersion(),
                row.evaluationFingerprint(), row.expiresAt(), row.rollbackOfCandidateId(), row.createdAt());
    }

    private AccessPrincipal principal() { return ownership.require(); }

    private AccessPrincipal requireManage() {
        AccessPrincipal principal = principal();
        if (!principal.hasPermission("assistant.manage"))
            throw ApiException.forbidden("Assistant management permission is required");
        return principal;
    }

    private RequirementAnalysisRepository.VisibilityScope scope(AccessPrincipal principal) {
        return new RequirementAnalysisRepository.VisibilityScope(requiredUserId(principal),
                principal.groupIds(), principal.isAdmin());
    }

    private long requiredUserId(AccessPrincipal principal) {
        if (principal.userId() == null) throw ApiException.forbidden("A durable user identity is required");
        return principal.userId();
    }

    private static Long unambiguousGroup(AccessPrincipal principal) {
        return principal.groupIds().size() == 1 ? principal.groupIds().iterator().next() : null;
    }

    private void requireMutable(String status, String action) {
        if (Set.of("ANALYZING").contains(status)) throw ApiException.conflict("Requirement is already being analyzed");
        if ("APPROVED".equals(status) || "REJECTED".equals(status)) {
            // Clarification/analyze is allowed to supersede a decision, and activateRevision clears its projection.
            return;
        }
        if (!Set.of("DRAFT", "NEEDS_INPUT", "READY_FOR_REVIEW", "FAILED").contains(status))
            throw ApiException.conflict("Requirement cannot be " + action + "d from status " + status);
    }

    private String fingerprint(String sourceHash, RequirementContracts.Analysis analysis) {
        try {
            return RequirementAnalysisEngine.sha256(sourceHash + "|" + RequirementContracts.SCHEMA_VERSION
                    + "|" + json.writeValueAsString(analysis));
        } catch (Exception exception) { throw new IllegalStateException("Could not fingerprint requirement analysis", exception); }
    }

    private JsonNode detail(Object... pairs) {
        var node = json.createObjectNode();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            String key = String.valueOf(pairs[index]); Object value = pairs[index + 1];
            node.set(key, json.valueToTree(value));
        }
        return node;
    }

    private void audit(long id, String action, String message, Map<String, Object> metadata) {
        String actor = ownership.caller().map(AccessPrincipal::username).orElse("system");
        try {
            audit.record(actor, action, "AI", "requirement-request", String.valueOf(id),
                    "Requirement request " + id, "SUCCESS", message, json.writeValueAsString(metadata));
        } catch (Exception exception) { throw new IllegalStateException("Could not write requirement audit metadata", exception); }
    }

    private static String redactionStatus(RequirementAnalysisEngine.Result result) {
        return result.hostedEgressApproved() ? "HOSTED_EGRESS_APPROVED" : "LOCAL_ONLY";
    }

    private static String contentClassification(RequirementAnalysisEngine.Result result) {
        return result.hostedEgressApproved() ? "CONFIDENTIAL" : "INTERNAL";
    }

    private static Map<String, Object> aiEvidence(RequirementAnalysisEngine.Result result) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("aiMode", result.aiMode());
        evidence.put("providerId", result.providerId());
        evidence.put("modelName", result.modelName());
        evidence.put("modelAssisted", result.modelAssisted());
        evidence.put("hostedEgressApproved", result.hostedEgressApproved());
        evidence.put("modelOutcome", modelOutcome(result));
        List<Map<String, Object>> stageDiagnostics = stageDiagnostics(result);
        if (!stageDiagnostics.isEmpty()) evidence.put("stageDiagnostics", stageDiagnostics);
        return evidence;
    }

    private void insertHostedAiEvidence(long id, int revisionNo, int expectedRevisionNo,
                                        String fingerprint, AccessPrincipal principal, String sourceContentHash,
                                        RequirementAnalysisEngine.Result result) {
        if (!result.hostedEgressApproved()) return;
        repository.insertEvent(id, revisionNo, expectedRevisionNo, fingerprint,
                "HOSTED_AI_" + modelOutcome(result), principal.username(), requiredUserId(principal),
                "Recorded hosted Requirement AI attempt without content, endpoint, response body, or credentials",
                detail("aiMode", result.aiMode(), "providerId", result.providerId(),
                        "modelName", result.modelName(), "hostedEgressApproved", true,
                        "sourceContentHash", sourceContentHash, "modelOutcome", modelOutcome(result),
                        "stageDiagnostics", stageDiagnostics(result)));
    }

    private static List<Map<String, Object>> stageDiagnostics(RequirementAnalysisEngine.Result result) {
        if (result == null || result.analysis() == null || result.analysis().agentTrace() == null) return List.of();
        return result.analysis().agentTrace().stream()
                .filter(trace -> trace != null && trace.modelDiagnostic() != null)
                .map(trace -> {
                    RequirementContracts.ModelDiagnostic diagnostic = trace.modelDiagnostic();
                    Map<String, Object> retained = new LinkedHashMap<>();
                    retained.put("stage", trace.stage());
                    retained.put("category", diagnostic.category());
                    if (diagnostic.httpStatus() != null) retained.put("httpStatus", diagnostic.httpStatus());
                    if (diagnostic.providerCode() != null) retained.put("providerCode", diagnostic.providerCode());
                    if (diagnostic.finishReason() != null) retained.put("finishReason", diagnostic.finishReason());
                    if (diagnostic.requestId() != null) retained.put("requestId", diagnostic.requestId());
                    if (diagnostic.usage() != null) retained.put("usage", diagnostic.usage());
                    return Map.copyOf(retained);
                }).toList();
    }

    private void authorizeHostedBeforeEgress(
            long id, RequirementAnalysisRepository.StoredRequest snapshot,
            RequirementAnalysisRepository.StoredRevision sourceRevision, AccessPrincipal principal,
            String title, String content, String sourceContentHash, String providerId, String modelName,
            boolean hostedEgressApproved, String operation) {
        if (!engine.isHostedProvider(providerId)) return;
        AiAssistantService.RequirementModelSelection selection = engine.authorizeModelSelection(
                title, content, providerId, modelName, hostedEgressApproved, snapshot.sourceType())
                .filter(value -> "HOSTED".equals(value.mode()) && value.hostedEgressApproved())
                .orElseThrow(() -> ApiException.bad("Hosted Requirement AI authorization was not admitted"));
        JsonNode evidence = detail("operation", operation, "aiMode", selection.mode(),
                "providerId", selection.providerId(), "modelName", selection.modelName(),
                "hostedEgressApproved", true, "sourceContentHash", sourceContentHash);
        repository.insertEvent(id, sourceRevision.revisionNo(), snapshot.activeRevisionNo(),
                sourceRevision.fingerprint(), "HOSTED_AI_AUTHORIZED", principal.username(),
                requiredUserId(principal),
                "Persisted exact hosted AI authorization before provider invocation", evidence);
        audit(id, "REQUIREMENT_HOSTED_AI_AUTHORIZED",
                "Persisted hosted AI authorization before provider invocation",
                Map.of("operation", operation, "aiMode", selection.mode(),
                        "providerId", selection.providerId(), "modelName", selection.modelName(),
                        "hostedEgressApproved", true, "sourceContentHash", sourceContentHash,
                        "authorizedRevisionNo", sourceRevision.revisionNo()));
    }

    private void validateHostedConsentSnapshot(
            String providerId, RequirementAnalysisRepository.StoredRequest snapshot,
            RequirementAnalysisRepository.StoredRevision source, Integer expectedRevisionNo,
            String expectedSourceContentHash) {
        if (!engine.isHostedProvider(providerId)) return;
        if (expectedRevisionNo == null)
            throw ApiException.bad("expectedRevisionNo is required for hosted Requirement AI consent");
        if (expectedSourceContentHash == null || expectedSourceContentHash.isBlank())
            throw ApiException.bad("expectedSourceContentHash is required for hosted Requirement AI consent");
        String expectedHash = lowerHex(expectedSourceContentHash, "expectedSourceContentHash");
        if (snapshot.activeRevisionNo() != expectedRevisionNo)
            throw ApiException.conflict("Hosted AI consent was given for requirement revision " +
                    expectedRevisionNo + "; reload the current revision before analysis");
        if (!constantTimeEquals(source.sourceHash(), expectedHash))
            throw ApiException.conflict("Hosted AI consent source hash no longer matches the active requirement snapshot");
    }

    private static String modelOutcome(RequirementAnalysisEngine.Result result) {
        if (!result.hostedEgressApproved()) return result.modelAssisted() ? "USED" : "NOT_USED";
        long modelStages = result.analysis().agentTrace().stream()
                .filter(trace -> Set.of("TEST_DESIGN", "DATA_PLANNING").contains(trace.stage())).count();
        long completed = result.analysis().agentTrace().stream()
                .filter(trace -> Set.of("TEST_DESIGN", "DATA_PLANNING").contains(trace.stage()))
                .filter(trace -> trace.modelAssisted() && "COMPLETED".equals(trace.status())).count();
        if (completed == 0) return "FALLBACK";
        return completed == modelStages ? "USED" : "PARTIAL_FALLBACK";
    }

    private void requireHostedAiPermission(long id, AccessPrincipal principal, String providerId) {
        if (engine.isHostedProvider(providerId) && !canUseHostedAi(principal)) {
            auditHostedPolicyRejection(id, providerId, null, false, "PERMISSION_REJECTED");
            throw ApiException.forbidden("Hosted Requirement AI is restricted to administrators during testing");
        }
    }

    private void auditHostedPolicyRejection(long id, String providerId, String modelName,
                                            boolean consentRequested, String reason) {
        if (!engine.isHostedProvider(providerId)) return;
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("aiMode", "HOSTED");
        metadata.put("providerId", providerId);
        if (modelName != null && !modelName.isBlank())
            metadata.put("requestedModelHash", RequirementAnalysisEngine.sha256(modelName));
        metadata.put("hostedEgressApproved", consentRequested);
        metadata.put("outcome", reason);
        audit(id, "REQUIREMENT_HOSTED_AI_REJECTED",
                "Hosted Requirement AI request was rejected; this event does not assert provider invocation", metadata);
    }

    private static boolean canUseHostedAi(AccessPrincipal principal) {
        return principal.isAdmin();
    }

    private static int blockerCount(RequirementContracts.Analysis analysis) {
        return (int) analysis.findings().stream().filter(f -> "BLOCKER".equals(f.severity())).count();
    }

    private static void stale(int expected) {
        throw ApiException.conflict("Requirement revision changed; expected active revision " + expected);
    }

    private static String content(String value) {
        if (value == null) throw ApiException.bad("content is required");
        String normalized = value.replace("\u0000", "").replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.length() < 20) throw ApiException.bad("content must be at least 20 characters");
        if (normalized.length() > MAX_SOURCE_CHARS)
            throw ApiException.bad("content exceeds the 50,000 character snapshot limit");
        return normalized;
    }

    private static String bounded(String value, String field, int min, int max) {
        String normalized = boundedOptional(value, max);
        if (normalized == null || normalized.length() < min)
            throw ApiException.bad(field + " must be between " + min + " and " + max + " characters");
        return normalized;
    }

    private static String boundedOptional(String value, int max) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim();
        if (normalized.length() > max) throw ApiException.bad("Value exceeds " + max + " characters");
        return normalized;
    }

    private static List<String> boundedList(List<String> values, int maxItems, int maxLength) {
        if (values == null) return List.of();
        if (values.size() > maxItems) throw ApiException.bad("Too many list values; maximum is " + maxItems);
        return values.stream().filter(Objects::nonNull).map(value -> boundedOptional(value, maxLength))
                .filter(Objects::nonNull).distinct().toList();
    }

    private static String lowerHex(String value, String field) {
        String normalized = bounded(value, field, 64, 64).toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) throw ApiException.bad(field + " must be a SHA-256 hex value");
        return normalized;
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.US_ASCII),
                right.getBytes(StandardCharsets.US_ASCII));
    }

    private static String upper(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }
}
