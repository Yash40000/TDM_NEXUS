package io.forgetdm.ai.requirement;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Typed, versioned boundary for Requirement Studio. Model-authored drafts are
 * always parsed into these contracts and then passed through deterministic
 * validation before they can become a reviewable revision.
 */
public final class RequirementContracts {
    public static final String SCHEMA_VERSION = "requirement-analysis.v1";
    public static final String COMPILER_VERSION = "requirement-compiler.v2";

    private RequirementContracts() {}

    public enum RequestStatus {
        DRAFT, ANALYZING, NEEDS_INPUT, READY_FOR_REVIEW, APPROVED, REJECTED, FAILED
    }

    public enum SourceType { MANUAL, API }
    public enum LearningStatus { PENDING, PROMOTED, REJECTED }

    public record SourceInput(String type, String provider, String project, String externalId,
                              String externalUrl, String query, String credentialRef,
                              String sourceRevision) {}

    public record Source(String type, String provider, String project, String externalId,
                         String externalUrl, String query, String sourceRevision,
                         String contentHash, String verificationStatus) {}

    public record CreateRequest(SourceInput source, String title, String content,
                                String aiProvider, String aiModel) {}
    public record AnalyzeRequest(String aiProvider, String aiModel, Boolean hostedEgressApproved,
                                 Integer expectedRevisionNo, String expectedSourceContentHash) {
        public AnalyzeRequest(String aiProvider, String aiModel) {
            this(aiProvider, aiModel, false, null, null);
        }
        public AnalyzeRequest(String aiProvider, String aiModel, Boolean hostedEgressApproved) {
            this(aiProvider, aiModel, hostedEgressApproved, null, null);
        }
    }

    public record ClarificationAnswer(String questionId, String answer) {}

    public record ClarificationRequest(Integer expectedRevisionNo, List<ClarificationAnswer> answers, String content,
                                       String sourceRevision, String aiProvider, String aiModel,
                                       Boolean hostedEgressApproved) {
        public ClarificationRequest(Integer expectedRevisionNo, List<ClarificationAnswer> answers, String content,
                                    String sourceRevision, String aiProvider, String aiModel) {
            this(expectedRevisionNo, answers, content, sourceRevision, aiProvider, aiModel, false);
        }
    }

    public record DecisionRequest(Integer expectedRevisionNo, String reason) {}
    public record FeedbackRequest(Integer rating, String comment, List<String> labels) {}
    public record LearningDecisionRequest(String notes, Boolean deidentifiedAttested,
                                          String evaluationVersion, String evaluationFingerprint,
                                          Integer expiryDays, Long rollbackOfCandidateId) {}

    /**
     * Create one immutable execution contract from an already approved requirement revision.
     * The requested format may only confirm the approved delivery contract; it cannot change
     * the selected Entity Architecture, criteria, privacy actions, or root-record count.
     */
    public record FulfillmentRequest(Integer expectedRevisionNo, String dataRequirementId,
                                     String outputFormat, String fileName) {}

    public record Story(String id, String title, String narrative,
                        List<String> acceptanceCriteria, List<String> sourceRefs) {
        public Story {
            acceptanceCriteria = safe(acceptanceCriteria);
            sourceRefs = safe(sourceRefs);
        }
    }

    public record TestCase(String id, String storyId, String title, String caseType, String priority,
                           List<String> preconditions, List<String> given, List<String> when,
                           List<String> then, List<String> observableOutcomes, List<String> tags) {
        public TestCase {
            preconditions = safe(preconditions);
            given = safe(given);
            when = safe(when);
            then = safe(then);
            observableOutcomes = safe(observableOutcomes);
            tags = safe(tags);
        }
    }

    public record DataNeeds(List<String> valid, List<String> invalid, List<String> boundary,
                            List<String> distribution, List<String> uniqueness,
                            List<String> temporal, List<String> state) {
        public DataNeeds {
            valid = safe(valid);
            invalid = safe(invalid);
            boundary = safe(boundary);
            distribution = safe(distribution);
            uniqueness = safe(uniqueness);
            temporal = safe(temporal);
            state = safe(state);
        }
    }

    /** A proposal only: field names and operators are resolved against metadata in the execution phase. */
    public record Criterion(String field, String operator, String value,
                            List<String> values, boolean negative) {
        public Criterion { values = safe(values); }
    }

    public record CriteriaOverlay(List<Criterion> criteria, boolean baseCriteriaPreserved) {
        public CriteriaOverlay { criteria = criteria == null ? List.of() : List.copyOf(criteria); }
    }

    public record Serialization(String encoding, String jsonLayout, String delimiter,
                                Boolean includeHeader, Boolean prettyPrint, String compression) {}

    public record Delivery(String targetType, String destination, String fileName, String mediaType,
                           Serialization serialization, boolean supported, List<String> blockers) {
        public Delivery { blockers = safe(blockers); }
    }

    public record DataRequirement(String id, String testCaseId, String mode,
                                  List<String> businessEntityHints, Long rootRecordCount,
                                  Long estimatedRelatedRows, DataNeeds dataNeeds,
                                  CriteriaOverlay criteriaOverlay, String privacyMode,
                                  Delivery delivery, List<String> validations,
                                  List<String> assumptions) {
        public DataRequirement {
            businessEntityHints = safe(businessEntityHints);
            validations = safe(validations);
            assumptions = safe(assumptions);
        }
    }

    public record EntityMatch(String dataRequirementId, Long entityId, String entityName,
                              Integer architectureVersion, String architectureFingerprint,
                              double confidence, List<String> evidence, String status) {
        public EntityMatch { evidence = safe(evidence); }
    }

    public record Question(String id, String text, boolean required,
                           String category, List<String> options) {
        public Question { options = safe(options); }
    }

    public record Finding(String id, String severity, String code, String message,
                          String remediation, String stage) {}

    /** Sanitized model evidence; never contains prompts, provider bodies, endpoints, or credentials. */
    public record ModelUsage(Long inputTokens, Long outputTokens,
                             Long reasoningTokens, Long totalTokens) {}

    public record ModelDiagnostic(String category, Integer httpStatus, String providerCode,
                                  String finishReason, String requestId, ModelUsage usage) {}

    public record AgentTrace(String stage, String role, String status, boolean modelAssisted,
                             String providerId, String modelName, Instant startedAt, Instant finishedAt,
                             String summary, List<String> findingCodes, ModelDiagnostic modelDiagnostic) {
        public AgentTrace { findingCodes = safe(findingCodes); }
    }

    public record Deliverable(String testCaseId, String name, String type, String format,
                              String destination, String status) {}

    public record Destination(String type, String locator, String environment,
                              String database, String schema, Map<String, String> tableMapping,
                              String artifactName, String endpoint, String method,
                              String instructions) {
        public Destination { tableMapping = tableMapping == null ? Map.of() : Map.copyOf(tableMapping); }
    }

    public record Format(String type, String mediaType, String fileExtension,
                         JsonNode schemaContract) {}

    public record RecordCounts(Long rootRecords, Long totalEstimated, String semantics) {}
    public record Privacy(String mode, String policyHint, boolean realPiiAllowed, List<String> controls) {
        public Privacy { controls = safe(controls); }
    }
    public record Retention(Integer days, String expiresAfterDelivery) {}
    public record Approvals(boolean required, String status, String reason) {}

    public record Manifest(String summary, List<Deliverable> deliverables,
                           Destination destination, Format format, Serialization serialization,
                           RecordCounts recordCounts, Privacy privacy, Retention retention,
                           Approvals approvals, List<String> assumptions, List<String> blockers) {
        public Manifest {
            deliverables = deliverables == null ? List.of() : List.copyOf(deliverables);
            assumptions = safe(assumptions);
            blockers = safe(blockers);
        }
    }

    public record Analysis(List<Story> stories, List<TestCase> testCases,
                           List<DataRequirement> dataRequirements, List<EntityMatch> entityMatches,
                           List<Question> questions, List<Finding> findings, Manifest manifest,
                           List<AgentTrace> agentTrace, String schemaVersion, String compilerVersion,
                           Instant analyzedAt) {
        public Analysis {
            stories = stories == null ? List.of() : List.copyOf(stories);
            testCases = testCases == null ? List.of() : List.copyOf(testCases);
            dataRequirements = dataRequirements == null ? List.of() : List.copyOf(dataRequirements);
            entityMatches = entityMatches == null ? List.of() : List.copyOf(entityMatches);
            questions = questions == null ? List.of() : List.copyOf(questions);
            findings = findings == null ? List.of() : List.copyOf(findings);
            agentTrace = agentTrace == null ? List.of() : List.copyOf(agentTrace);
        }
    }

    public record RevisionSummary(int revisionNo, String status, String fingerprint,
                                  String createdBy, Instant createdAt, String materialReason) {}

    public record RevisionDetail(long id, int revisionNo, String status, String content,
                                  String sourceRevision, String sourceHash, String fingerprint,
                                  String materialReason, String providerId, String modelName,
                                  boolean modelAssisted, String aiMode, boolean hostedEgressApproved,
                                  String redactionStatus, String contentClassification,
                                  String createdBy, Instant createdAt,
                                 List<Story> stories, List<TestCase> testCases,
                                 List<DataRequirement> dataRequirements,
                                 List<EntityMatch> entityMatches, List<Question> questions,
                                 List<Finding> findings, Manifest manifest,
                                 List<AgentTrace> agentTrace, String schemaVersion,
                                 String compilerVersion, Instant analyzedAt) {}

    public record Event(long id, Integer revisionNo, String type, String actor,
                        String message, JsonNode detail, Instant createdAt) {}

    public record Summary(long id, String title, String status, Source source,
                          int activeRevisionNo, String createdBy, String approvedBy,
                          Instant createdAt, Instant updatedAt, int storyCount,
                          int testCaseCount, int blockerCount) {}

    public record Detail(long id, String title, String status, Source source, String content,
                         int activeRevisionNo, String createdBy, String approvedBy,
                         Instant approvedAt, String rejectedBy, Instant rejectedAt,
                         String rejectionReason, Instant createdAt, Instant updatedAt,
                         RevisionDetail activeRevision, List<RevisionSummary> revisionHistory,
                         List<Event> events, boolean canAnalyze, boolean canClarify,
                         boolean canApprove, boolean canReject) {}

    public record Fulfillment(long id, long requirementId, String status, Long planId,
                              Long entityId, String entityName, Integer architectureVersion,
                              String architectureFingerprint, int revisionNo,
                              String revisionFingerprint, String dataRequirementId,
                              String operationType, Long rootRecordCount,
                              CriteriaOverlay criteriaOverlay, String compiledFilter,
                               String outputFormat, JsonNode outputContract,
                               String contractFingerprint, JsonNode execution,
                               List<Map<String, Object>> artifacts, int attemptNo,
                               Long parentFulfillmentId, String createdBy,
                              Instant createdAt, Instant launchedAt, Instant completedAt,
                              String error) {
        public Fulfillment {
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        }
    }

    public record LearningCandidate(long id, long requirementId, long revisionId, int revisionNo,
                                    String title, String status, String fingerprint,
                                    JsonNode candidate, String proposedBy, String reviewedBy,
                                    Instant reviewedAt, String reviewNotes, Long forgeDocumentId,
                                    boolean deidentifiedAttested, String attestedBy, Instant attestedAt,
                                    String evaluationVersion, String evaluationFingerprint,
                                    Instant expiresAt, Long rollbackOfCandidateId, Instant createdAt) {}

    /** Strict model response for role 2: requirement and test design. */
    public record TestDesignDraft(List<Story> stories, List<TestCase> testCases,
                                  List<Question> questions, List<Finding> findings) {}

    /** Strict model response for role 3: data planning and delivery. */
    public record DataPlanDraft(List<DataRequirement> dataRequirements,
                                List<Question> questions, List<Finding> findings) {}

    public static ObjectNode testDesignSchema(ObjectMapper json) {
        ObjectNode root = object(json);
        ObjectNode properties = root.putObject("properties");
        properties.set("stories", arrayOf(storySchema(json)));
        properties.set("testCases", arrayOf(testCaseSchema(json)));
        properties.set("questions", arrayOf(questionSchema(json)));
        properties.set("findings", arrayOf(findingSchema(json)));
        required(root, "stories", "testCases", "questions", "findings");
        return limited(root);
    }

    public static ObjectNode dataPlanSchema(ObjectMapper json) {
        ObjectNode root = object(json);
        ObjectNode properties = root.putObject("properties");
        properties.set("dataRequirements", arrayOf(dataRequirementSchema(json)));
        properties.set("questions", arrayOf(questionSchema(json)));
        properties.set("findings", arrayOf(findingSchema(json)));
        required(root, "dataRequirements", "questions", "findings");
        return limited(root);
    }

    private static ObjectNode storySchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        string(p, "id"); string(p, "title"); string(p, "narrative");
        strings(p, "acceptanceCriteria"); strings(p, "sourceRefs");
        required(node, "id", "title", "narrative", "acceptanceCriteria", "sourceRefs");
        return node;
    }

    private static ObjectNode testCaseSchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        string(p, "id"); string(p, "storyId"); string(p, "title");
        enumeration(p, "caseType", "POSITIVE", "NEGATIVE", "BOUNDARY", "STATE", "COMBINATION", "FORMAT");
        enumeration(p, "priority", "LOW", "MEDIUM", "HIGH", "CRITICAL");
        strings(p, "preconditions"); strings(p, "given"); strings(p, "when"); strings(p, "then");
        strings(p, "observableOutcomes"); strings(p, "tags");
        required(node, "id", "storyId", "title", "caseType", "priority", "preconditions",
                "given", "when", "then", "observableOutcomes", "tags");
        return node;
    }

    private static ObjectNode dataRequirementSchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        string(p, "id"); string(p, "testCaseId");
        // Each case chooses an operation; publisher-reviewed field rules remain authoritative.
        enumeration(p, "mode", "EXTRACT", "GENERATE");
        strings(p, "businessEntityHints"); nullableInteger(p, "rootRecordCount");
        nullableInteger(p, "estimatedRelatedRows");
        ObjectNode needs = object(json); ObjectNode np = needs.putObject("properties");
        for (String key : List.of("valid", "invalid", "boundary", "distribution", "uniqueness", "temporal", "state")) strings(np, key);
        required(needs, "valid", "invalid", "boundary", "distribution", "uniqueness", "temporal", "state");
        p.set("dataNeeds", needs);
        ObjectNode overlay = object(json); ObjectNode op = overlay.putObject("properties");
        op.set("criteria", arrayOf(criterionSchema(json)));
        op.putObject("baseCriteriaPreserved").put("type", "boolean");
        required(overlay, "criteria", "baseCriteriaPreserved");
        p.set("criteriaOverlay", overlay);
        // Requesters inherit the publisher-reviewed privacy design; they cannot weaken or replace it.
        enumeration(p, "privacyMode", "INHERIT");
        p.set("delivery", deliverySchema(json));
        strings(p, "validations"); strings(p, "assumptions");
        required(node, "id", "testCaseId", "mode", "businessEntityHints", "rootRecordCount",
                "estimatedRelatedRows", "dataNeeds", "criteriaOverlay", "privacyMode", "delivery",
                "validations", "assumptions");
        return node;
    }

    private static ObjectNode criterionSchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        string(p, "field"); enumeration(p, "operator", "EQ", "NE", "GT", "GTE", "LT", "LTE",
                "IN", "NOT_IN", "LIKE", "IS_NULL", "IS_NOT_NULL", "BETWEEN");
        nullableString(p, "value"); strings(p, "values");
        p.putObject("negative").put("type", "boolean");
        required(node, "field", "operator", "value", "values", "negative");
        return node;
    }

    private static ObjectNode deliverySchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        enumeration(p, "targetType", "DATABASE", "CSV", "XLSX", "JSON", "SQL_SCRIPT", "HTTP_API", "XML");
        nullableString(p, "destination"); nullableString(p, "fileName"); nullableString(p, "mediaType");
        ObjectNode serialization = object(json); ObjectNode sp = serialization.putObject("properties");
        nullableString(sp, "encoding"); nullableString(sp, "jsonLayout"); nullableString(sp, "delimiter");
        nullableBoolean(sp, "includeHeader"); nullableBoolean(sp, "prettyPrint"); nullableString(sp, "compression");
        required(serialization, "encoding", "jsonLayout", "delimiter", "includeHeader", "prettyPrint", "compression");
        p.set("serialization", serialization);
        p.putObject("supported").put("type", "boolean"); strings(p, "blockers");
        required(node, "targetType", "destination", "fileName", "mediaType", "serialization", "supported", "blockers");
        return node;
    }

    private static ObjectNode questionSchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        string(p, "id"); string(p, "text"); p.putObject("required").put("type", "boolean");
        enumeration(p, "category", "REQUIREMENT", "DATA", "ENTITY", "COUNT", "CRITERIA", "FORMAT", "PRIVACY", "DELIVERY", "GOVERNANCE");
        strings(p, "options"); required(node, "id", "text", "required", "category", "options");
        return node;
    }

    private static ObjectNode findingSchema(ObjectMapper json) {
        ObjectNode node = object(json); ObjectNode p = node.putObject("properties");
        string(p, "id"); enumeration(p, "severity", "INFO", "WARNING", "BLOCKER");
        string(p, "code"); string(p, "message"); string(p, "remediation"); string(p, "stage");
        required(node, "id", "severity", "code", "message", "remediation", "stage");
        return node;
    }

    private static ObjectNode object(ObjectMapper json) {
        ObjectNode node = json.createObjectNode();
        node.put("type", "object"); node.put("additionalProperties", false);
        return node;
    }

    private static ObjectNode arrayOf(ObjectNode item) {
        ObjectNode array = item.objectNode(); array.put("type", "array"); array.set("items", item); return array;
    }

    private static void string(ObjectNode p, String name) { p.putObject(name).put("type", "string"); }
    private static void strings(ObjectNode p, String name) {
        ObjectNode array = p.putObject(name); array.put("type", "array"); array.putObject("items").put("type", "string");
    }
    private static void nullableString(ObjectNode p, String name) {
        ArrayNode types = p.putObject(name).putArray("type"); types.add("string").add("null");
    }
    private static void nullableInteger(ObjectNode p, String name) {
        ArrayNode types = p.putObject(name).putArray("type"); types.add("integer").add("null");
    }
    private static void nullableBoolean(ObjectNode p, String name) {
        ArrayNode types = p.putObject(name).putArray("type"); types.add("boolean").add("null");
    }
    private static void enumeration(ObjectNode p, String name, String... values) {
        ObjectNode node = p.putObject(name); node.put("type", "string"); ArrayNode allowed = node.putArray("enum");
        for (String value : values) allowed.add(value);
    }
    private static void required(ObjectNode node, String... names) {
        ArrayNode required = node.putArray("required"); for (String name : names) required.add(name);
    }

    private static ObjectNode limited(ObjectNode root) {
        applyLimits(root);
        return root;
    }

    private static void applyLimits(JsonNode node) {
        if (node == null) return;
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            if ("string".equals(object.path("type").asText())) object.put("maxLength", 4000);
            if ("array".equals(object.path("type").asText())) object.put("maxItems", 100);
            List<JsonNode> children = new java.util.ArrayList<>();
            object.elements().forEachRemaining(children::add);
            children.forEach(RequirementContracts::applyLimits);
        } else if (node.isArray()) {
            node.elements().forEachRemaining(RequirementContracts::applyLimits);
        }
    }

    private static List<String> safe(List<String> values) {
        return values == null ? List.of() : values.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim).distinct().toList();
    }
}
