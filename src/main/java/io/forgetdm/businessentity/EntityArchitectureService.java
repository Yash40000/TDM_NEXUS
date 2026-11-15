package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingRuleValidator;
import io.forgetdm.core.synth.Generators;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.security.AccessContext;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Durable, versioned backing service for the Entity Architecture design surface. */
@Service
public class EntityArchitectureService {
    private static final Set<String> PLAN_MODES = Set.of("MASK", "GENERATE", "PASSTHROUGH", "MIXED");
    private static final Set<String> FIELD_ACTIONS = Set.of("MASK", "GENERATE", "PASSTHROUGH", "LOOKUP", "SUPPRESS");
    private static final Set<String> LOOKUP_FUNCTIONS =
            Set.of("DIRECT_LOOKUP", "HASH_LOOKUP", "SECURE_LOOKUP", "HASH_LOV");
    private static final Set<String> RELATIONSHIP_SOURCES =
            Set.of("DB_CATALOG", "TOOL_DEFINED", "ENTITY_ARCHITECTURE", "ENTITY_CROSSWALK");
    private static final Set<String> RELATIONSHIP_PREFERENCES = Set.of("DB", "TOOL", "NONE", "AUTO");
    private static final Set<String> RELATIONSHIP_KINDS = Set.of("PARENT_CHILD", "SAME_AS", "REFERENCE");
    private static final Set<String> TRAVERSAL_STRATEGIES = Set.of("INHERIT", "INDEPENDENT");

    private final BusinessEntityDefinitionRepository definitions;
    private final BusinessEntityArchitectureVersionRepository versions;
    private final BusinessEntityService businessEntities;
    private final BusinessEntityFilterValidator filterValidator;
    private final BusinessEntityMemberRepository memberRepository;
    private final BusinessEntityReservationRepository reservationRepository;
    private final ObjectMapper mapper;
    private final AuditService audit;

    public EntityArchitectureService(BusinessEntityDefinitionRepository definitions,
                                     BusinessEntityArchitectureVersionRepository versions,
                                     BusinessEntityService businessEntities,
                                     BusinessEntityFilterValidator filterValidator,
                                     BusinessEntityMemberRepository memberRepository,
                                     BusinessEntityReservationRepository reservationRepository,
                                     ObjectMapper mapper,
                                     AuditService audit) {
        this.definitions = definitions;
        this.versions = versions;
        this.businessEntities = businessEntities;
        this.filterValidator = filterValidator;
        this.memberRepository = memberRepository;
        this.reservationRepository = reservationRepository;
        this.mapper = mapper;
        this.audit = audit;
    }

    public record RootAnchor(String sliceId, String table, String column) {}
    public record ApplicationSlice(String id, String label, Long dataSourceId, String dataSourceName,
                                   String schema, List<String> tables) {}
    public record Relationship(String id, String parentSliceId, String parentTable, String parentColumn,
                               String childSliceId, String childTable, String childColumn, String kind,
                               String source, String preference, Boolean q1, Boolean q2, Boolean enabled) {}
    public record FieldRule(String id, String sliceId, String table, String column, String fieldPath,
                            String dataType, Long classificationId, String piiType, String piiStatus,
                            String executionAction, String maskFunction, String maskParam1, String maskParam2,
                            String generator, String generatorParam1, String generatorParam2,
                            Double confidence, String recommendationSource, String dependencyGroup,
                            String dependencyRole, String updatedAt) {}
    public record TablePlan(String sliceId, String table, String subsetWhereClause,
                            List<BusinessEntityFilterValidator.Criterion> criteria,
                            Boolean traverseParents, Boolean traverseChildren, String strategy,
                            String validatedAt) {}
    public record WorkspaceRequest(String name, String description, String domain, RootAnchor root,
                                   List<ApplicationSlice> applications, List<Relationship> relationships,
                                   List<FieldRule> fieldRules, List<TablePlan> tablePlans, JsonNode layout,
                                   List<String> expandedTableIds, String planMode, String changeReason) {}
    public record PublishRequest(@JsonAlias("publicationVisibility") String visibility) {}
    public record WorkspaceResponse(Long entityId, String status, int currentVersionNo,
                                    Integer publishedVersionNo, Long primaryDatasetId,
                                    String name, String description, String domain, RootAnchor root,
                                    List<ApplicationSlice> applications, List<Relationship> relationships,
                                    List<FieldRule> fieldRules, List<TablePlan> tablePlans, JsonNode layout,
                                    List<String> expandedTableIds, String planMode,
                                    Instant createdAt, Instant updatedAt, Instant publishedAt,
                                    String visibility) {
        /** Backward-compatible constructor for existing internal callers and focused tests. */
        public WorkspaceResponse(Long entityId, String status, int currentVersionNo,
                                 Integer publishedVersionNo, Long primaryDatasetId,
                                 String name, String description, String domain, RootAnchor root,
                                 List<ApplicationSlice> applications, List<Relationship> relationships,
                                 List<FieldRule> fieldRules, List<TablePlan> tablePlans, JsonNode layout,
                                 List<String> expandedTableIds, String planMode,
                                 Instant createdAt, Instant updatedAt, Instant publishedAt) {
            this(entityId, status, currentVersionNo, publishedVersionNo, primaryDatasetId,
                    name, description, domain, root, applications, relationships, fieldRules,
                    tablePlans, layout, expandedTableIds, planMode, createdAt, updatedAt, publishedAt,
                    null);
        }
    }
    public record ArchitectureSummary(Long entityId, String name, String description, String domain,
                                      String status, int currentVersionNo, Integer publishedVersionNo,
                                      int applicationCount, int tableCount, Instant updatedAt, Instant publishedAt,
                                      String visibility) {
        /** Backward-compatible constructor for requirement matching tests compiled before visibility was exposed. */
        public ArchitectureSummary(Long entityId, String name, String description, String domain,
                                   String status, int currentVersionNo, Integer publishedVersionNo,
                                   int applicationCount, int tableCount, Instant updatedAt, Instant publishedAt) {
            this(entityId, name, description, domain, status, currentVersionNo, publishedVersionNo,
                    applicationCount, tableCount, updatedAt, publishedAt, null);
        }
    }
    public record VersionSummary(int versionNo, String status, String planMode, String changeReason,
                                 String createdBy, Instant createdAt) {}
    public record VersionResponse(Long entityId, int versionNo, String status, String planMode,
                                  String changeReason, String createdBy, Instant createdAt,
                                  WorkspaceRequest workspace) {}

    @Transactional
    public WorkspaceResponse createDraft(WorkspaceRequest raw) {
        WorkspaceRequest request = normalize(raw);
        ValidationState validation = validate(request, false);
        BusinessEntityDefinitionEntity body = new BusinessEntityDefinitionEntity();
        body.setName(request.name());
        body.setDescription(request.description());
        body.setDomain(request.domain());
        body.setRootTable(request.root() == null ? null : request.root().table());
        body.setBusinessKeyColumns(request.root() == null ? null : request.root().column());
        body.setStatus("DRAFT");
        BusinessEntityDefinitionEntity entity = businessEntities.create(body);
        applyWorkspace(entity, request);
        definitions.save(entity);
        businessEntities.replaceMembers(entity.getId(), buildMembers(request, validation));
        persistVersion(entity, request, "DRAFT", request.changeReason());
        audit.log(actor(), "ENTITY_ARCHITECTURE_DRAFT_CREATE",
                "entity=" + entity.getId() + " version=" + entity.getCurrentVersionNo());
        return response(entity, request);
    }

    @Transactional
    public WorkspaceResponse saveDraft(Long entityId, WorkspaceRequest raw) {
        BusinessEntityDefinitionEntity entity = requireArchitecture(entityId);
        requireStatus(entity, "DRAFT", "Only an editable draft can be saved");
        WorkspaceRequest request = normalize(raw);
        ValidationState validation = validate(request, false);
        definitions.findByName(request.name()).ifPresent(other -> {
            if (!Objects.equals(other.getId(), entityId)) {
                throw ApiException.conflict("Business Entity name already exists: " + request.name());
            }
        });
        entity.setName(request.name());
        entity.setDescription(request.description());
        entity.setDomain(request.domain());
        applyWorkspace(entity, request);
        definitions.save(entity);
        businessEntities.replaceMembers(entityId, buildMembers(request, validation));
        persistVersion(entity, request, "DRAFT", request.changeReason());
        audit.log(actor(), "ENTITY_ARCHITECTURE_DRAFT_SAVE",
                "entity=" + entityId + " version=" + entity.getCurrentVersionNo());
        return response(entity, request);
    }

    public WorkspaceResponse getWorkspace(Long entityId) {
        BusinessEntityDefinitionEntity entity = requireArchitecture(entityId);
        return response(entity, readWorkspace(entity.getArchitectureJson()));
    }

    public List<ArchitectureSummary> listArchitectures() {
        List<ArchitectureSummary> out = new ArrayList<>();
        for (BusinessEntityService.BusinessEntitySummary visible : businessEntities.list()) {
            BusinessEntityDefinitionEntity entity = definitions.findById(visible.id()).orElse(null);
            if (entity == null || entity.getArchitectureJson() == null || entity.getArchitectureJson().isBlank()) continue;
            WorkspaceRequest workspace = readWorkspace(entity.getArchitectureJson());
            List<ApplicationSlice> applications = safe(workspace.applications());
            int tableCount = applications.stream().mapToInt(application -> safe(application.tables()).size()).sum();
            out.add(new ArchitectureSummary(entity.getId(), workspace.name(), workspace.description(), workspace.domain(),
                    entity.getStatus(), entity.getCurrentVersionNo(), entity.getPublishedVersionNo(),
                    applications.size(), tableCount, entity.getUpdatedAt(), entity.getPublishedAt(),
                    normalizedStoredVisibility(entity.getVisibility())));
        }
        out.sort(Comparator.comparing(ArchitectureSummary::name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(out);
    }

    @Transactional
    public WorkspaceResponse publish(Long entityId) {
        return publish(entityId, null);
    }

    @Transactional
    public WorkspaceResponse publish(Long entityId, PublishRequest publication) {
        BusinessEntityDefinitionEntity entity = requireArchitecture(entityId);
        requireStatus(entity, "DRAFT", "Only a draft can be published");
        WorkspaceRequest request = normalize(readWorkspace(entity.getArchitectureJson()));
        validate(request, true);
        applyPublicationVisibility(entity, publication == null ? null : publication.visibility());
        businessEntities.compileArchitectureDataScopes(entityId);
        entity = businessEntities.get(entityId);
        entity.setStatus("PUBLISHED");
        entity.setPublishedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());
        persistVersion(entity, request, "PUBLISHED", "Published entity architecture");
        entity.setPublishedVersionNo(entity.getCurrentVersionNo());
        definitions.save(entity);
        audit.log(actor(), "ENTITY_ARCHITECTURE_PUBLISH",
                "entity=" + entityId + " version=" + entity.getPublishedVersionNo()
                        + " visibility=" + normalizedStoredVisibility(entity.getVisibility()));
        return response(entity, request);
    }

    @Transactional
    public WorkspaceResponse edit(Long entityId) {
        BusinessEntityDefinitionEntity entity = requireArchitecture(entityId);
        requireStatus(entity, "PUBLISHED", "Only a published architecture can be opened for editing");
        WorkspaceRequest request = readWorkspace(entity.getArchitectureJson());
        entity.setStatus("DRAFT");
        entity.setUpdatedAt(Instant.now());
        persistVersion(entity, request, "DRAFT", "Explicit edit of published version " + entity.getPublishedVersionNo());
        definitions.save(entity);
        audit.log(actor(), "ENTITY_ARCHITECTURE_EDIT",
                "entity=" + entityId + " version=" + entity.getCurrentVersionNo());
        return response(entity, request);
    }

    public record MemberKeyProposal(Long memberId, String applicationId, String schema, String table,
                                    String currentKey, String physicalPrimaryKey, boolean changed) {}
    public record MemberKeyRepairPreview(Long entityId, int version, boolean ready,
                                         List<MemberKeyProposal> members) {}

    /** Review a legacy design's row identity without changing joins, data, or member IDs. */
    public MemberKeyRepairPreview previewMemberKeyRepair(Long entityId) {
        requireManage();
        BusinessEntityDefinitionEntity entity = requireArchitecture(entityId);
        requireStatus(entity, "PUBLISHED", "Repair row keys on a published architecture");
        List<MemberKeyProposal> proposals = new ArrayList<>();
        boolean ready = true;
        for (BusinessEntityMemberEntity member : memberRepository.findByEntityIdOrderByOrdinalNoAscIdAsc(entityId)) {
            DataSourceEntity source = businessEntities.requireAuthorizedDataSource(member.getDataSourceId());
            List<String> physical = filterValidator.inspectTable(source, member.getSchemaName(),
                    member.getTableName()).primaryKeyColumns();
            String key = physical.isEmpty() ? null : String.join(",", physical);
            if (key == null) ready = false;
            proposals.add(new MemberKeyProposal(member.getId(), member.getApplicationId(),
                    member.getSchemaName(), member.getTableName(), member.getKeyColumns(), key,
                    key != null && !sameKeyColumns(member.getKeyColumns(), key)));
        }
        if (proposals.isEmpty()) ready = false;
        return new MemberKeyRepairPreview(entityId, entity.getCurrentVersionNo(), ready, List.copyOf(proposals));
    }

    /** The previewed version is repaired atomically; historical member IDs and relationship definitions survive. */
    @Transactional
    public WorkspaceResponse applyMemberKeyRepair(Long entityId, int expectedVersion) {
        requireManage();
        requireArchitecture(entityId);
        reservationRepository.lockEntity(entityId);
        MemberKeyRepairPreview preview = previewMemberKeyRepair(entityId);
        if (preview.version() != expectedVersion)
            throw ApiException.conflict("Entity Architecture changed since the row-key preview");
        if (!preview.ready())
            throw ApiException.conflict("Every selected table needs a visible physical primary key before repair");
        if (preview.members().stream().noneMatch(MemberKeyProposal::changed))
            throw ApiException.conflict("All member row keys already match the physical primary keys");
        if (reservationRepository.findByEntityIdAndStatus(entityId, "ACTIVE").stream()
                .anyMatch(hold -> hold.getExpiresAt() != null && hold.getExpiresAt().isAfter(Instant.now())))
            throw ApiException.conflict("Release active entity reservations before changing row identity");
        Map<Long, String> proposed = preview.members().stream().collect(Collectors.toMap(
                MemberKeyProposal::memberId, MemberKeyProposal::physicalPrimaryKey));
        List<BusinessEntityMemberEntity> members = memberRepository.findByEntityIdOrderByOrdinalNoAscIdAsc(entityId);
        if (members.size() != proposed.size())
            throw ApiException.conflict("Entity members changed during row-key review");
        for (BusinessEntityMemberEntity member : members) {
            String key = proposed.get(member.getId());
            if (key == null) throw ApiException.conflict("Entity members changed during row-key review");
            member.setKeyColumns(key);
        }
        edit(entityId);
        memberRepository.saveAllAndFlush(members);
        WorkspaceResponse published = publish(entityId);
        audit.log(actor(), "ENTITY_ARCHITECTURE_ROW_KEYS_REPAIRED",
                "entity=" + entityId + " fromVersion=" + expectedVersion
                        + " toVersion=" + published.currentVersionNo());
        return published;
    }

    private static boolean sameKeyColumns(String a, String b) {
        if (a == null) return false;
        return Arrays.stream(a.split(",")).map(String::trim).map(String::toLowerCase).toList()
                .equals(Arrays.stream(b.split(",")).map(String::trim).map(String::toLowerCase).toList());
    }

    private static void requireManage() {
        if (AccessContext.current().isEmpty() ||
                !AccessContext.current().orElseThrow().hasPermission("datascope.manage"))
            throw ApiException.forbidden("Entity Architecture row-key repair requires manage permission");
    }

    public List<VersionSummary> listVersions(Long entityId) {
        requireArchitecture(entityId);
        return versions.findByEntityIdOrderByVersionNoDesc(entityId).stream()
                .map(row -> new VersionSummary(row.getVersionNo(), row.getLifecycleStatus(), row.getPlanMode(),
                        row.getChangeReason(), row.getCreatedBy(), row.getCreatedAt()))
                .toList();
    }

    public VersionResponse getVersion(Long entityId, int versionNo) {
        requireArchitecture(entityId);
        BusinessEntityArchitectureVersionEntity row = versions.findByEntityIdAndVersionNo(entityId, versionNo)
                .orElseThrow(() -> ApiException.notFound("Entity Architecture version not found: " + versionNo));
        return new VersionResponse(entityId, row.getVersionNo(), row.getLifecycleStatus(), row.getPlanMode(),
                row.getChangeReason(), row.getCreatedBy(), row.getCreatedAt(), readWorkspace(row.getDefinitionJson()));
    }

    private ValidationState validate(WorkspaceRequest request, boolean publishing) {
        if (request.name() == null || request.name().length() < 8 || request.name().length() > 120) {
            throw ApiException.bad("Entity application name must be between 8 and 120 characters");
        }
        if (request.applications().isEmpty()) throw ApiException.bad("At least one source application is required");
        Map<String, ApplicationSlice> applications = uniqueMap(request.applications(), ApplicationSlice::id,
                "Duplicate application id: ");
        Map<String, BusinessEntityFilterValidator.TableMetadata> tables = new LinkedHashMap<>();
        Map<String, DataSourceEntity> sources = new LinkedHashMap<>();
        for (ApplicationSlice application : request.applications()) {
            required(application.id(), "Application id");
            required(application.label(), "Application label");
            required(application.schema(), "Application schema");
            if (application.dataSourceId() == null) throw ApiException.bad("Application data source is required");
            if (application.tables().isEmpty()) throw ApiException.bad("Application " + application.label() + " has no selected tables");
            Set<String> seen = new HashSet<>();
            DataSourceEntity source = businessEntities.requireAuthorizedDataSource(application.dataSourceId());
            if (application.dataSourceName() != null
                    && !application.dataSourceName().equalsIgnoreCase(source.getName())) {
                throw ApiException.bad("Database alias does not match data source " + application.dataSourceId()
                        + ": " + application.dataSourceName());
            }
            sources.put(application.id(), source);
            for (String table : application.tables()) {
                required(table, "Selected table");
                if (!seen.add(norm(table))) throw ApiException.bad("Duplicate selected table in " + application.label() + ": " + table);
                tables.put(tableKey(application.id(), table), filterValidator.inspectTable(source, application.schema(), table));
            }
        }

        if (publishing && request.root() == null) throw ApiException.bad("A root table and business key are required before publishing");
        if (request.root() != null) {
            requireTable(applications, tables, request.root().sliceId(), request.root().table(), "Root");
            requireColumns(tables.get(tableKey(request.root().sliceId(), request.root().table())),
                    request.root().column(), "Root business key");
        }

        Set<String> relationshipIds = new HashSet<>();
        for (Relationship relationship : request.relationships()) {
            if (!relationshipIds.add(norm(required(relationship.id(), "Relationship id")))) {
                throw ApiException.bad("Duplicate relationship id: " + relationship.id());
            }
            requireValue(RELATIONSHIP_KINDS, relationship.kind(), "relationship kind");
            requireValue(RELATIONSHIP_SOURCES, relationship.source(), "relationship source");
            requireValue(RELATIONSHIP_PREFERENCES, relationship.preference(), "relationship preference");
            BusinessEntityFilterValidator.TableMetadata parent = requireTable(applications, tables,
                    relationship.parentSliceId(), relationship.parentTable(), "Relationship parent");
            BusinessEntityFilterValidator.TableMetadata child = requireTable(applications, tables,
                    relationship.childSliceId(), relationship.childTable(), "Relationship child");
            List<String> parentColumns = requireColumns(parent, relationship.parentColumn(), "Relationship parent");
            List<String> childColumns = requireColumns(child, relationship.childColumn(), "Relationship child");
            if (parentColumns.size() != childColumns.size()) {
                throw ApiException.bad("Relationship " + relationship.id() + " has mismatched parent/child column counts");
            }
            if (Objects.equals(tableKey(relationship.parentSliceId(), relationship.parentTable()),
                    tableKey(relationship.childSliceId(), relationship.childTable()))
                    && parentColumns.equals(childColumns)) {
                throw ApiException.bad("Relationship " + relationship.id() + " cannot link a column to itself");
            }
        }

        Set<String> fieldIds = new HashSet<>();
        Set<String> fieldKeys = new HashSet<>();
        for (FieldRule rule : request.fieldRules()) {
            if (rule.id() != null && !fieldIds.add(norm(rule.id()))) throw ApiException.bad("Duplicate field rule id: " + rule.id());
            BusinessEntityFilterValidator.TableMetadata table = requireTable(applications, tables,
                    rule.sliceId(), rule.table(), "Field rule");
            requireColumns(table, rule.column(), "Field rule");
            validateFieldPath(rule.fieldPath(), rule.table(), rule.column());
            requireValue(FIELD_ACTIONS, rule.executionAction(), "field executionAction");
            String fieldKey = tableKey(rule.sliceId(), rule.table()) + "|" + norm(rule.column())
                    + "|" + norm(rule.fieldPath());
            if (!fieldKeys.add(fieldKey)) {
                throw ApiException.bad("Duplicate field action for " + rule.table() + "." + rule.column()
                        + (rule.fieldPath() == null ? "" : " at " + rule.fieldPath()));
            }
            if ("MASK".equals(rule.executionAction())) {
                if (rule.maskFunction() == null) {
                    throw ApiException.bad("MASK requires a masking function for " + rule.table() + "." + rule.column());
                }
                requireMaskFunction(rule.maskFunction(), rule.table(), rule.column());
            }
            if ("LOOKUP".equals(rule.executionAction())) {
                String function = upperOr(rule.maskFunction(), "");
                if (!LOOKUP_FUNCTIONS.contains(function)) {
                    throw ApiException.bad("LOOKUP requires DIRECT_LOOKUP, HASH_LOOKUP, SECURE_LOOKUP, or HASH_LOV for "
                            + rule.table() + "." + rule.column());
                }
                if (!"HASH_LOV".equals(function) && rule.maskParam1() == null) {
                    throw ApiException.bad(function + " requires lookup values or a governed lookup reference in parameter 1 for "
                            + rule.table() + "." + rule.column());
                }
            }
            if ("GENERATE".equals(rule.executionAction())) {
                if (rule.generator() == null) {
                    throw ApiException.bad("GENERATE requires a generator for " + rule.table() + "." + rule.column());
                }
                if ("API".equalsIgnoreCase(rule.generator())) {
                    throw ApiException.bad("API generators cannot run inside an Entity Architecture copy plan; use a governed lookup or saved synthetic job");
                }
            }
            validateRuleConfiguration(rule);
        }

        Map<String, String> compiledFilters = new LinkedHashMap<>();
        Set<String> plannedTables = new HashSet<>();
        for (TablePlan plan : request.tablePlans()) {
            String key = tableKey(plan.sliceId(), plan.table());
            if (!plannedTables.add(key)) throw ApiException.bad("Duplicate table plan for " + plan.sliceId() + "." + plan.table());
            requireTable(applications, tables, plan.sliceId(), plan.table(), "Table plan");
            requireValue(TRAVERSAL_STRATEGIES, plan.strategy(), "traversal strategy");
            ApplicationSlice application = applications.get(plan.sliceId());
            String criteriaJson = write(plan.criteria());
            BusinessEntityFilterValidator.ValidationResult result = filterValidator.validate(
                    sources.get(plan.sliceId()), application.schema(), plan.table(),
                    plan.subsetWhereClause(), criteriaJson);
            compiledFilters.put(key, result.compiledFilterExpr());
        }
        return new ValidationState(compiledFilters, tables);
    }

    private static void validateRuleConfiguration(FieldRule rule) {
        try {
            if ("GENERATE".equals(rule.executionAction())) {
                Generators.validateConfiguration(rule.generator(), rule.generatorParam1(), rule.generatorParam2());
            } else if ("MASK".equals(rule.executionAction()) || "LOOKUP".equals(rule.executionAction())) {
                MaskingRuleValidator.validate(MaskFunction.valueOf(rule.maskFunction().trim().toUpperCase(Locale.ROOT)),
                        rule.maskParam1(), rule.maskParam2());
            }
        } catch (IllegalArgumentException | ApiException error) {
            throw ApiException.bad("Invalid " + rule.executionAction().toLowerCase(Locale.ROOT) + " rule for "
                    + rule.table() + "." + rule.column() + ": " + error.getMessage());
        }
    }

    private List<BusinessEntityMemberEntity> buildMembers(WorkspaceRequest request, ValidationState validation) {
        Map<String, TablePlan> plans = request.tablePlans().stream()
                .collect(Collectors.toMap(plan -> tableKey(plan.sliceId(), plan.table()), Function.identity()));
        Map<String, List<FieldRule>> rules = request.fieldRules().stream()
                .collect(Collectors.groupingBy(rule -> tableKey(rule.sliceId(), rule.table()), LinkedHashMap::new, Collectors.toList()));
        Map<String, List<Relationship>> inbound = request.relationships().stream()
                .filter(rel -> Boolean.TRUE.equals(rel.enabled()) && !"NONE".equals(rel.preference()))
                .collect(Collectors.groupingBy(rel -> tableKey(rel.childSliceId(), rel.childTable()), LinkedHashMap::new, Collectors.toList()));
        Map<String, String> roles = new LinkedHashMap<>();
        Set<String> usedRoles = new HashSet<>();
        for (ApplicationSlice application : request.applications()) {
            for (String table : application.tables()) {
                String base = roleSlug(application.id()) + "_" + roleSlug(table);
                String role = base;
                int suffix = 2;
                while (!usedRoles.add(norm(role))) role = base + "_" + suffix++;
                roles.put(tableKey(application.id(), table), role);
            }
        }
        List<BusinessEntityMemberEntity> members = new ArrayList<>();
        int ordinal = 0;
        for (ApplicationSlice application : request.applications()) {
            for (String table : application.tables()) {
                String key = tableKey(application.id(), table);
                TablePlan plan = plans.get(key);
                List<Relationship> incoming = inbound.getOrDefault(key, List.of());
                BusinessEntityMemberEntity member = new BusinessEntityMemberEntity();
                member.setApplicationId(application.id());
                member.setSystemName(application.label());
                member.setDataSourceId(application.dataSourceId());
                member.setSchemaName(application.schema());
                member.setLogicalRole(roles.get(key));
                member.setTableName(table);
                member.setKeyColumns(keyColumns(request.root(), application.id(), table, incoming,
                        validation.tables().get(key)));
                if (!incoming.isEmpty()) {
                    Relationship first = incoming.get(0);
                    member.setJoinToRole(roles.get(tableKey(first.parentSliceId(), first.parentTable())));
                    member.setRelationshipJson(write(first));
                }
                List<FieldRule> fieldRules = rules.getOrDefault(key, List.of());
                member.setFieldRulesJson(fieldRules.isEmpty() ? null : write(fieldRules));
                if (plan != null) {
                    member.setSelectionCriteriaJson(plan.criteria().isEmpty() ? null : write(plan.criteria()));
                    member.setSubsetWhereClause(plan.subsetWhereClause());
                    member.setCompiledFilterExpr(validation.compiledFilters().get(key));
                    member.setTraversalStrategy(plan.strategy());
                    boolean independent = "INDEPENDENT".equals(plan.strategy());
                    member.setTraverseParents(!independent && Boolean.TRUE.equals(plan.traverseParents()));
                    member.setTraverseChildren(!independent && Boolean.TRUE.equals(plan.traverseChildren()));
                } else {
                    member.setTraversalStrategy("INHERIT");
                    member.setTraverseParents(true);
                    member.setTraverseChildren(true);
                }
                member.setIncludeInSubset(true);
                // Physical membership is independent of per-field execution behavior. The frozen
                // execution plan resolves MASK/GENERATE/PASSTHROUGH/LOOKUP/SUPPRESS for each field.
                member.setIncludeInSynthetic(true);
                member.setOrdinalNo(ordinal++);
                members.add(member);
            }
        }
        return members;
    }

    private WorkspaceRequest normalize(WorkspaceRequest raw) {
        if (raw == null) throw ApiException.bad("Entity Architecture workspace is required");
        List<ApplicationSlice> applications = safe(raw.applications()).stream()
                .filter(Objects::nonNull)
                .map(app -> new ApplicationSlice(trim(app.id()), trim(app.label()), app.dataSourceId(), trim(app.dataSourceName()),
                        trim(app.schema()), safe(app.tables()).stream().map(EntityArchitectureService::trim).toList()))
                .toList();
        List<Relationship> relationships = safe(raw.relationships()).stream().filter(Objects::nonNull)
                .map(rel -> {
                    String preference = upperOr(rel.preference(), "AUTO");
                    return new Relationship(trim(rel.id()), trim(rel.parentSliceId()), trim(rel.parentTable()), trim(rel.parentColumn()),
                            trim(rel.childSliceId()), trim(rel.childTable()), trim(rel.childColumn()), upperOr(rel.kind(), "PARENT_CHILD"),
                            upperOr(rel.source(), "ENTITY_ARCHITECTURE"), preference,
                            rel.q1() == null ? Boolean.TRUE : rel.q1(), rel.q2() == null ? Boolean.TRUE : rel.q2(),
                            "NONE".equals(preference) ? Boolean.FALSE : rel.enabled() == null ? Boolean.TRUE : rel.enabled());
                }).toList();
        List<FieldRule> fieldRules = safe(raw.fieldRules()).stream().filter(Objects::nonNull)
                .map(rule -> new FieldRule(trim(rule.id()), trim(rule.sliceId()), trim(rule.table()), trim(rule.column()),
                        trim(rule.fieldPath()), trim(rule.dataType()), rule.classificationId(), trim(rule.piiType()), trim(rule.piiStatus()),
                        normalizeFieldAction(rule), trim(rule.maskFunction()), trim(rule.maskParam1()), trim(rule.maskParam2()),
                        trim(rule.generator()), trim(rule.generatorParam1()), trim(rule.generatorParam2()), rule.confidence(),
                        trim(rule.recommendationSource()), trim(rule.dependencyGroup()), trim(rule.dependencyRole()), trim(rule.updatedAt())))
                .toList();
        List<TablePlan> tablePlans = safe(raw.tablePlans()).stream().filter(Objects::nonNull)
                .map(plan -> new TablePlan(trim(plan.sliceId()), trim(plan.table()), trim(plan.subsetWhereClause()),
                        safe(plan.criteria()), plan.traverseParents() == null ? Boolean.TRUE : plan.traverseParents(),
                        plan.traverseChildren() == null ? Boolean.TRUE : plan.traverseChildren(),
                        upperOr(plan.strategy(), "INHERIT"), trim(plan.validatedAt())))
                .toList();
        RootAnchor root = raw.root() == null ? null : new RootAnchor(trim(raw.root().sliceId()),
                trim(raw.root().table()), trim(raw.root().column()));
        String planMode = upperOr(raw.planMode(), inferPlanMode(fieldRules));
        requireValue(PLAN_MODES, planMode, "planMode");
        return new WorkspaceRequest(trim(raw.name()), trim(raw.description()), trim(raw.domain()), root,
                applications, relationships, fieldRules, tablePlans,
                raw.layout() == null || raw.layout().isNull() ? JsonNodeFactory.instance.objectNode() : raw.layout(),
                safe(raw.expandedTableIds()).stream().filter(Objects::nonNull).distinct().toList(),
                planMode, trim(raw.changeReason()));
    }

    private void applyWorkspace(BusinessEntityDefinitionEntity entity, WorkspaceRequest request) {
        entity.setRootApplicationId(request.root() == null ? null : request.root().sliceId());
        entity.setRootTable(request.root() == null ? null : request.root().table());
        entity.setBusinessKeyColumns(request.root() == null ? null : request.root().column());
        entity.setArchitectureJson(write(request));
        entity.setArchitectureGraphJson(write(request.relationships()));
        entity.setArchitectureLayoutJson(write(request.layout()));
        entity.setArchitectureExpandedJson(write(request.expandedTableIds()));
        entity.setArchitecturePlanMode(request.planMode());
        entity.setStatus("DRAFT");
        entity.setUpdatedAt(Instant.now());
    }

    private void persistVersion(BusinessEntityDefinitionEntity entity, WorkspaceRequest request,
                                String status, String reason) {
        int nextVersion = entity.getCurrentVersionNo() + 1;
        BusinessEntityArchitectureVersionEntity version = new BusinessEntityArchitectureVersionEntity();
        version.setEntityId(entity.getId());
        version.setVersionNo(nextVersion);
        version.setLifecycleStatus(status);
        version.setDefinitionJson(write(request));
        version.setGraphJson(write(request.relationships()));
        version.setLayoutJson(write(request.layout()));
        version.setExpandedStateJson(write(request.expandedTableIds()));
        version.setPlanMode(request.planMode());
        version.setChangeReason(reason);
        version.setCreatedBy(actor());
        version.setCreatedAt(Instant.now());
        versions.save(version);
        entity.setCurrentVersionNo(nextVersion);
        entity.setUpdatedAt(Instant.now());
        definitions.save(entity);
    }

    private WorkspaceResponse response(BusinessEntityDefinitionEntity entity, WorkspaceRequest workspace) {
        return new WorkspaceResponse(entity.getId(), entity.getStatus(), entity.getCurrentVersionNo(),
                entity.getPublishedVersionNo(), entity.getPrimaryDatasetId(), workspace.name(), workspace.description(),
                workspace.domain(), workspace.root(), workspace.applications(), workspace.relationships(), workspace.fieldRules(),
                workspace.tablePlans(), workspace.layout(), workspace.expandedTableIds(), workspace.planMode(),
                entity.getCreatedAt(), entity.getUpdatedAt(), entity.getPublishedAt(),
                normalizedStoredVisibility(entity.getVisibility()));
    }

    private void applyPublicationVisibility(BusinessEntityDefinitionEntity entity, String requestedVisibility) {
        if (requestedVisibility == null || requestedVisibility.isBlank()) return;
        String requested = normalizePublicationVisibility(requestedVisibility);
        String current = normalizedStoredVisibility(entity.getVisibility());
        if (Objects.equals(current, requested)) return;
        assertOwnerOrAdmin(entity);
        entity.setVisibility(requested);
        entity.setUpdatedAt(Instant.now());
        // The audience boundary is durable before compilation creates any published execution assets.
        definitions.save(entity);
        audit.log(actor(), "ENTITY_ARCHITECTURE_VISIBILITY_CHANGE",
                "entity=" + entity.getId() + " from=" + current + " to=" + requested);
    }

    private static void assertOwnerOrAdmin(BusinessEntityDefinitionEntity entity) {
        AccessContext.current().ifPresent(principal -> {
            if (principal.isAdmin() || Objects.equals(principal.userId(), entity.getOwnerUserId())) return;
            throw ApiException.forbidden("Only the Entity Architecture owner or a platform administrator can change publication visibility");
        });
    }

    private static String normalizePublicationVisibility(String value) {
        String normalized = trim(value).toUpperCase(Locale.ROOT);
        if (!Set.of("PRIVATE", "GROUP", "SHARED").contains(normalized)) {
            throw ApiException.bad("visibility must be PRIVATE, GROUP, or SHARED");
        }
        return normalized;
    }

    private static String normalizedStoredVisibility(String value) {
        return value == null || value.isBlank() ? "GROUP" : value.trim().toUpperCase(Locale.ROOT);
    }

    private BusinessEntityDefinitionEntity requireArchitecture(Long entityId) {
        BusinessEntityDefinitionEntity entity = businessEntities.get(entityId);
        if (entity.getArchitectureJson() == null || entity.getArchitectureJson().isBlank()) {
            throw ApiException.bad("Business Entity " + entityId + " is not an Entity Architecture workspace");
        }
        return entity;
    }

    private WorkspaceRequest readWorkspace(String json) {
        try {
            return mapper.readValue(json, WorkspaceRequest.class);
        } catch (Exception e) {
            throw ApiException.bad("Stored Entity Architecture workspace is invalid: " + e.getMessage());
        }
    }

    private static BusinessEntityFilterValidator.TableMetadata requireTable(
            Map<String, ApplicationSlice> applications,
            Map<String, BusinessEntityFilterValidator.TableMetadata> tables,
            String sliceId, String table, String label) {
        if (!applications.containsKey(sliceId)) throw ApiException.bad(label + " application is not selected: " + sliceId);
        BusinessEntityFilterValidator.TableMetadata metadata = tables.get(tableKey(sliceId, table));
        if (metadata == null) throw ApiException.bad(label + " table is not selected: " + sliceId + "." + table);
        return metadata;
    }

    private static List<String> requireColumns(BusinessEntityFilterValidator.TableMetadata metadata,
                                               String columns, String label) {
        List<String> requested = splitColumns(columns);
        Set<String> live = metadata.columns().stream().map(EntityArchitectureService::norm).collect(Collectors.toSet());
        requested.forEach(column -> {
            if (!live.contains(norm(column))) throw ApiException.bad(label + " column does not exist: " + column);
        });
        return requested.stream().map(EntityArchitectureService::norm).toList();
    }

    private static String keyColumns(RootAnchor root, String sliceId, String table, List<Relationship> incoming,
                                     BusinessEntityFilterValidator.TableMetadata metadata) {
        // Relationship columns identify a join, not necessarily one physical row. Prefer the live PK
        // so one-to-many children remain distinct in reservations and connected QA searches.
        if (metadata != null && !metadata.primaryKeyColumns().isEmpty())
            return String.join(",", metadata.primaryKeyColumns());
        if (root != null && Objects.equals(norm(root.sliceId()), norm(sliceId))
                && Objects.equals(norm(root.table()), norm(table))) return root.column();
        LinkedHashSet<String> columns = incoming.stream().flatMap(rel -> splitColumns(rel.childColumn()).stream())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return columns.isEmpty() ? null : String.join(",", columns);
    }

    private static List<String> splitColumns(String value) {
        List<String> columns = Arrays.stream(required(value, "Column").split(","))
                .map(String::trim).filter(v -> !v.isEmpty()).toList();
        if (columns.isEmpty()) throw ApiException.bad("At least one column is required");
        return columns;
    }

    private static String normalizeFieldAction(FieldRule rule) {
        String explicit = trim(rule.executionAction());
        if (explicit != null) return explicit.toUpperCase(Locale.ROOT);
        if (trim(rule.maskFunction()) != null) return "MASK";
        if (trim(rule.generator()) != null) return "GENERATE";
        return "PASSTHROUGH";
    }

    private static String inferPlanMode(List<FieldRule> rules) {
        Set<String> modes = rules.stream().map(FieldRule::executionAction)
                .map(action -> switch (action) {
                    case "MASK", "LOOKUP", "SUPPRESS" -> "MASK";
                    case "GENERATE" -> "GENERATE";
                    default -> "PASSTHROUGH";
                }).collect(Collectors.toSet());
        return modes.isEmpty() ? "PASSTHROUGH" : modes.size() == 1 ? modes.iterator().next() : "MIXED";
    }

    private static void validateFieldPath(String fieldPath, String table, String column) {
        if (fieldPath == null) return;
        if (fieldPath.length() > 1_000 || fieldPath.contains(";") || fieldPath.contains("--")
                || fieldPath.contains("/*") || fieldPath.contains("*/")) {
            throw ApiException.bad("Invalid structured field path for " + table + "." + column);
        }
        if (!(fieldPath.startsWith("$") || fieldPath.startsWith("/")
                || fieldPath.matches("[A-Za-z_][A-Za-z0-9_.\\[\\]-]*"))) {
            throw ApiException.bad("Structured field path must be a JSONPath, XPath, or dotted field path");
        }
    }

    private static void requireMaskFunction(String function, String table, String column) {
        try {
            MaskFunction.valueOf(function.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw ApiException.bad("Unknown masking function " + function + " for " + table + "." + column);
        }
    }

    private static <T> Map<String, T> uniqueMap(List<T> values, Function<T, String> keyFn, String errorPrefix) {
        Map<String, T> map = new LinkedHashMap<>();
        Set<String> normalizedKeys = new HashSet<>();
        for (T value : values) {
            String key = keyFn.apply(value);
            if (key == null || key.isBlank()) throw ApiException.bad("Application id is required");
            if (!normalizedKeys.add(norm(key))) throw ApiException.bad(errorPrefix + key);
            map.put(key, value);
        }
        return map;
    }

    private static void requireStatus(BusinessEntityDefinitionEntity entity, String expected, String message) {
        if (!expected.equalsIgnoreCase(entity.getStatus())) throw ApiException.conflict(message);
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw ApiException.bad("Entity Architecture state cannot be serialized: " + e.getMessage());
        }
    }

    private static String tableKey(String sliceId, String table) { return norm(sliceId) + "|" + norm(table); }
    private static String roleSlug(String value) {
        String slug = norm(value).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return slug.isBlank() ? "member" : slug;
    }
    private static String upperOr(String value, String fallback) {
        String clean = trim(value);
        return clean == null ? fallback : clean.toUpperCase(Locale.ROOT);
    }
    private static String trim(String value) {
        if (value == null) return null;
        String clean = value.trim();
        return clean.isEmpty() ? null : clean;
    }
    private static String norm(String value) { return value == null ? "" : value.trim().toLowerCase(Locale.ROOT); }
    private static String required(String value, String label) {
        String clean = trim(value);
        if (clean == null) throw ApiException.bad(label + " is required");
        return clean;
    }
    private static void requireValue(Set<String> allowed, String value, String label) {
        if (value == null || !allowed.contains(value.toUpperCase(Locale.ROOT))) {
            throw ApiException.bad(label + " must be one of " + String.join(", ", allowed));
        }
    }
    private static String actor() {
        return AccessContext.current().map(principal -> principal.username()).orElse("system");
    }
    private static <T> List<T> safe(List<T> values) { return values == null ? List.of() : values; }
    private record ValidationState(Map<String, String> compiledFilters,
                                   Map<String, BusinessEntityFilterValidator.TableMetadata> tables) {}
}
