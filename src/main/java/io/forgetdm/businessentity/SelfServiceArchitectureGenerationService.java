package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.forgetdm.apiflow.FlowEphemeralModelClient;
import io.forgetdm.apiflow.FlowSessionCredentials;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A reviewed, request-scoped design. No model output is executable until metadata and catalog validation pass. */
@Service
public class SelfServiceArchitectureGenerationService {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<SelfServiceQaFulfillmentService> fulfillmentGuard;
    public record PreviewRequest(String scenario, Long entityId, Integer rootCount,
                                 String providerId, String modelId,
                                 @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
                                 String apiKey, boolean hostedConsent, Long environmentId) {
        public PreviewRequest(String scenario, Long entityId, Integer rootCount, String providerId,
                              String modelId, String apiKey, boolean hostedConsent) {
            this(scenario, entityId, rootCount, providerId, modelId, apiKey, hostedConsent, null);
        }
        @Override public String toString() { return "PreviewRequest[scenario and credentials redacted]"; }
    }
    public record ColumnChoice(String tableKey, String column, String dataType, int length, int scale,
                               boolean nullable, boolean relationshipKey, String generator,
                               String param1, String param2, String reason, boolean needsReview) {}
    public record TableChoice(String tableKey, String applicationId, String applicationLabel,
                              String table, long rows, boolean included) {}
    public record TargetChoice(String applicationId, Long datasetId, Long targetDataSourceId,
                               String targetSchema, String loadAction) {}
    public record IdentityLink(String parentTableKey, String parentColumn, String childTableKey,
                               String childColumn, String parentAttribute, String childAttribute) {}
    public record Design(String id, Long entityId, String entityName, int architectureVersion,
                         String scenario, int rootCount, String rootTableKey, String status,
                         String designSource, List<TableChoice> tables, List<ColumnChoice> columns,
                         List<TargetChoice> targets, List<IdentityLink> identityLinks,
                         List<String> warnings, Long planId, String runId, Long environmentId) {
        public Design(String id, Long entityId, String entityName, int architectureVersion,
                      String scenario, int rootCount, String rootTableKey, String status,
                      String designSource, List<TableChoice> tables, List<ColumnChoice> columns,
                      List<TargetChoice> targets, List<IdentityLink> identityLinks,
                      List<String> warnings, Long planId, String runId) {
            this(id, entityId, entityName, architectureVersion, scenario, rootCount, rootTableKey,
                    status, designSource, tables, columns, targets, identityLinks, warnings, planId, runId, null);
        }
    }
    public record ReviewRequest(List<TableChoice> tables, List<ColumnChoice> columns,
                                List<TargetChoice> targets, Long environmentId) {
        public ReviewRequest(List<TableChoice> tables, List<ColumnChoice> columns, List<TargetChoice> targets) {
            this(tables, columns, targets, null);
        }
    }

    private final JdbcTemplate jdbc;
    private final EntityArchitectureService architectures;
    private final EntityAiDesignService inspector;
    private final BusinessEntityService entities;
    private final BusinessEntityEnterpriseService enterprise;
    private final DataSourceRepository dataSources;
    private final EntityRuleCatalogService catalog;
    private final EntityRulePreviewService rulePreview;
    private final FlowEphemeralModelClient model;
    private final AuditService audit;
    private final ObjectMapper json;
    private final EnvironmentService environments;
    private static final Pattern COUNT = Pattern.compile("(?i)\\b([1-9][0-9]{0,4}(?:,[0-9]{3})?)\\b(?:\\s+[A-Za-z]+){0,5}\\s+(?:customer|record|row|policy|account|claim)s?\\b");

    public SelfServiceArchitectureGenerationService(JdbcTemplate jdbc, EntityArchitectureService architectures,
            EntityAiDesignService inspector, BusinessEntityService entities,
            BusinessEntityEnterpriseService enterprise, DataSourceRepository dataSources,
            EntityRuleCatalogService catalog,
            EntityRulePreviewService rulePreview, FlowEphemeralModelClient model, AuditService audit,
            ObjectMapper json, EnvironmentService environments) {
        this.jdbc = jdbc; this.architectures = architectures; this.inspector = inspector;
        this.entities = entities; this.enterprise = enterprise; this.dataSources = dataSources; this.catalog = catalog;
        this.rulePreview = rulePreview; this.model = model; this.audit = audit; this.json = json;
        this.environments = environments;
    }

    public List<EntityArchitectureService.ArchitectureSummary> candidates() {
        require("assistant.use");
        return architectures.listArchitectures().stream()
                .filter(item -> "PUBLISHED".equalsIgnoreCase(item.status())).toList();
    }

    public record TargetOption(Long id, String name, String engine, String environment) {}
    public List<EntityRuleCatalogService.Item> generatorOptions() {
        require("assistant.use");
        return catalog.catalog("GENERATE", null, null, false).items().stream()
                .filter(item -> "AVAILABLE".equals(item.readiness())).toList();
    }
    public List<TargetOption> targetOptions() {
        require("assistant.use");
        List<TargetOption> options = new ArrayList<>();
        for (DataSourceEntity source : dataSources.findAll()) {
            try {
                entities.requireAuthorizedDataSource(source.getId());
                if (!"SOURCE".equalsIgnoreCase(source.getRole()))
                    options.add(new TargetOption(source.getId(), source.getName(), source.getKind(), source.getEnvironment()));
            } catch (ApiException ignored) { /* Object visibility is enforced before it reaches the picker. */ }
        }
        return List.copyOf(options);
    }

    public Design preview(PreviewRequest request) {
        AccessPrincipal caller = require("assistant.use");
        if (request == null || request.scenario() == null || request.scenario().trim().length() < 12
                || request.scenario().length() > 3000) throw ApiException.bad("Describe the required data in 12 to 3000 characters");
        String scenario = request.scenario().trim();
        int rootCount = parseRootCount(request.rootCount(), scenario);
        if (request.apiKey() != null && !request.apiKey().isBlank() && !request.hostedConsent())
            throw ApiException.bad("Confirm hosted AI metadata sharing before asking a model to suggest rules");
        EntityArchitectureService.WorkspaceResponse workspace = chooseArchitecture(request, scenario);
        if (workspace.root() == null || workspace.root().sliceId() == null || workspace.root().table() == null)
            throw ApiException.bad("The published architecture needs a root table before generation");
        if (workspace.applications().size() > 12) throw ApiException.bad("Select an architecture with at most 12 applications for one request");
        String rootKey = key(workspace.root().sliceId(), workspace.root().table());
        List<TableChoice> tables = new ArrayList<>();
        List<ColumnChoice> columns = new ArrayList<>();
        int offset = 0;
        for (EntityArchitectureService.ApplicationSlice app : workspace.applications()) {
            DataSourceEntity source = entities.requireAuthorizedDataSource(app.dataSourceId());
            for (String table : app.tables()) {
                String tableKey = key(app.id(), table);
                tables.add(new TableChoice(tableKey, app.id(), app.label(), table, rootCount, true));
                List<EntityAiDesignService.Column> metadata = inspector.inspect(app, table, source,
                        workspace.relationships(), offset, 250);
                offset += metadata.size();
                if (offset > 250) throw ApiException.bad("Review a smaller architecture: one request supports at most 250 columns");
                for (EntityAiDesignService.Column column : metadata) columns.add(suggest(tableKey, column, scenario));
            }
        }
        if (tables.size() > 25) throw ApiException.bad("Review a smaller architecture: one request supports at most 25 tables");
        if (tables.stream().noneMatch(table -> table.tableKey().equals(rootKey)))
            throw ApiException.bad("The root table is missing from the published architecture");
        Set<String> relevant = relevantTables(scenario, workspace, rootKey);
        tables = tables.stream().map(table -> new TableChoice(table.tableKey(), table.applicationId(),
                table.applicationLabel(), table.table(), table.rows(), relevant.contains(table.tableKey()))).toList();
        List<IdentityLink> identityLinks = identityLinks(workspace, rootKey, columns);
        columns = applyIdentityLookups(columns, identityLinks);
        String designSource = "RULE_CATALOG";
        List<String> warnings = new ArrayList<>();
        if (request.apiKey() != null && !request.apiKey().isBlank()) {
            columns = aiSuggestions(request, scenario, tables, columns);
            columns = applyIdentityLookups(columns, identityLinks);
            designSource = "AI_REVIEWED_AGAINST_CATALOG";
        } else {
            warnings.add("No model was selected. Catalog and column-name heuristics proposed the rules; review every field and table count.");
        }
        warnings.add("Source values are not sent to hosted AI. Published masking rules are not changed by this request.");
        if (!identityLinks.isEmpty()) warnings.add("Shared identity keys and names are linked from the customer root. Keep those tables at the same count for this one-to-one proposal.");
        List<TargetChoice> targets = targetSuggestions(workspace);
        Design design = new Design(UUID.randomUUID().toString(), workspace.entityId(), workspace.name(),
                workspace.currentVersionNo(), scenario, rootCount, rootKey, "PREVIEW",
                designSource, List.copyOf(tables), List.copyOf(columns), targets, identityLinks,
                List.copyOf(warnings), null, null, request.environmentId());
        jdbc.update("INSERT INTO self_service_generation_requests(id,owner_user_id,entity_id,architecture_version,status,scenario,root_count,design_json) VALUES (?,?,?,?,?,?,?,?)",
                design.id(), caller.userId(), design.entityId(), design.architectureVersion(), design.status(),
                design.scenario(), design.rootCount(), write(design));
        audit.log(caller.username(), "SELF_SERVICE_GENERATION_PREVIEW", "request=" + design.id() + " entity=" + design.entityId());
        return design;
    }

    public Design get(String id) {
        AccessPrincipal caller = require("assistant.use");
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT owner_user_id,design_json,status,plan_id,run_id FROM self_service_generation_requests WHERE id=?", id);
        if (found.isEmpty()) throw ApiException.notFound("Generation request not found");
        Map<String, Object> row = found.get(0);
        if (!caller.isAdmin() && !Objects.equals(caller.userId(), number(row.get("owner_user_id"))))
            throw ApiException.forbidden("Generation request belongs to another user");
        Design saved = read(String.valueOf(row.get("design_json")));
        return new Design(saved.id(), saved.entityId(), saved.entityName(), saved.architectureVersion(),
                saved.scenario(), saved.rootCount(), saved.rootTableKey(), String.valueOf(row.get("status")),
                saved.designSource(), saved.tables(), saved.columns(), saved.targets(), saved.identityLinks(), saved.warnings(),
                number(row.get("plan_id")), (String) row.get("run_id"), saved.environmentId());
    }

    public List<Design> mine() {
        AccessPrincipal caller = require("assistant.use");
        return jdbc.queryForList("SELECT id FROM self_service_generation_requests WHERE owner_user_id=? ORDER BY created_at DESC",
                caller.userId()).stream().limit(30).map(row -> get(String.valueOf(row.get("id")))).toList();
    }

    public Design review(String id, ReviewRequest request) {
        AccessPrincipal caller = require("assistant.use");
        require("provision.run");
        Design saved = get(id);
        if (!"PREVIEW".equals(saved.status())) throw ApiException.conflict("This generation preview was already reviewed or launched");
        EntityArchitectureService.WorkspaceResponse workspace = architectures.getWorkspace(saved.entityId());
        if (!"PUBLISHED".equals(workspace.status()) || workspace.currentVersionNo() != saved.architectureVersion())
            throw ApiException.conflict("The published architecture changed. Create a fresh preview.");
        if (request == null || request.tables() == null || request.columns() == null || request.targets() == null)
            throw ApiException.bad("Review table counts, rules and target routes before provisioning");
        Map<String, TableChoice> originalTables = saved.tables().stream()
                .collect(Collectors.toMap(TableChoice::tableKey, table -> table));
        if (request.tables().size() != originalTables.size()
                || request.tables().stream().anyMatch(table -> !originalTables.containsKey(table.tableKey())))
            throw ApiException.bad("Reviewed tables must match the preview; create a new preview if the architecture changed");
        Map<String, TableChoice> selected = new LinkedHashMap<>();
        for (TableChoice table : request.tables()) {
            TableChoice original = originalTables.get(table.tableKey());
            if (!Objects.equals(original.applicationId(), table.applicationId())
                    || !Objects.equals(original.table(), table.table())) throw ApiException.bad("Table identity changed since preview");
            if (table.included()) {
                if (table.rows() < 1 || table.rows() > 50_000) throw ApiException.bad("Each table needs 1 to 50,000 rows");
                selected.put(table.tableKey(), table);
            }
        }
        if (!selected.containsKey(saved.rootTableKey())) throw ApiException.bad("The root table must be included");
        if (selected.get(saved.rootTableKey()).rows() != saved.rootCount())
            throw ApiException.bad("The root-table count must equal the requested customer/root count");
        if (selected.values().stream().mapToLong(TableChoice::rows).sum() > 500_000)
            throw ApiException.bad("One reviewed request is limited to 500,000 logical rows");
        for (IdentityLink link : safeLinks(saved)) {
            TableChoice child = selected.get(link.childTableKey());
            if (child != null && (selected.get(link.parentTableKey()) == null
                    || child.rows() != selected.get(link.parentTableKey()).rows()))
                throw ApiException.bad("Linked identity requires equal root and child counts for " + link.childTableKey());
        }
        for (EntityArchitectureService.Relationship link : workspace.relationships()) {
            if (Boolean.FALSE.equals(link.enabled()) || "NONE".equalsIgnoreCase(link.preference())) continue;
            if ("PARENT_CHILD".equalsIgnoreCase(link.kind()) && selected.containsKey(key(link.childSliceId(), link.childTable()))
                    && !selected.containsKey(key(link.parentSliceId(), link.parentTable())))
                throw ApiException.bad("Include parent " + link.parentTable() + " before child " + link.childTable());
            if ("SAME_AS".equalsIgnoreCase(link.kind())) {
                TableChoice left = selected.get(key(link.parentSliceId(), link.parentTable()));
                TableChoice right = selected.get(key(link.childSliceId(), link.childTable()));
                if ((left == null) != (right == null) || left != null && left.rows() != right.rows())
                    throw ApiException.bad("SAME_AS tables must both be included with equal row counts");
            }
        }
        Map<String, ColumnChoice> originals = saved.columns().stream()
                .collect(Collectors.toMap(column -> column.tableKey() + "." + column.column().toLowerCase(Locale.ROOT),
                        column -> column));
        Map<String, ColumnChoice> reviewed = new LinkedHashMap<>();
        for (ColumnChoice chosen : request.columns()) {
            String columnKey = chosen.tableKey() + "." + chosen.column().toLowerCase(Locale.ROOT);
            ColumnChoice original = originals.get(columnKey);
            if (original == null || reviewed.containsKey(columnKey)) throw ApiException.bad("Invalid or duplicate reviewed column: " + columnKey);
            if (!Objects.equals(original.dataType(), chosen.dataType()) || original.length() != chosen.length()
                    || original.scale() != chosen.scale()) throw ApiException.bad("Column metadata changed since preview");
            if (!selected.containsKey(chosen.tableKey())) continue;
            for (IdentityLink link : safeLinks(saved)) {
                if (link.childTableKey().equals(chosen.tableKey())
                        && link.childAttribute().equalsIgnoreCase(chosen.column())
                        && (!"LOOKUP".equalsIgnoreCase(chosen.generator())
                            || !link.parentAttribute().equalsIgnoreCase(chosen.param1())
                            || !link.childColumn().equalsIgnoreCase(chosen.param2())))
                    throw ApiException.bad("The shared identity name must follow its reviewed customer key: " + columnKey);
            }
            if ("LOOKUP".equalsIgnoreCase(chosen.generator())) {
                boolean approvedLookup = safeLinks(saved).stream().anyMatch(link ->
                        link.childTableKey().equals(chosen.tableKey())
                        && link.childAttribute().equalsIgnoreCase(chosen.column()));
                if (!approvedLookup) throw ApiException.bad("Unreviewed cross-table lookup: " + columnKey);
            }
            validateGenerator(chosen);
            reviewed.put(columnKey, chosen);
        }
        long expected = saved.columns().stream().filter(column -> selected.containsKey(column.tableKey())).count();
        if (reviewed.size() != expected) throw ApiException.bad("Every selected source column needs a reviewed generation rule");
        Map<String, EntityArchitectureService.ApplicationSlice> apps = workspace.applications().stream()
                .collect(Collectors.toMap(EntityArchitectureService.ApplicationSlice::id, app -> app));
        Map<String, TargetChoice> originalTargets = saved.targets().stream()
                .collect(Collectors.toMap(TargetChoice::applicationId, target -> target));
        Set<String> selectedApps = selected.values().stream().map(TableChoice::applicationId).collect(Collectors.toSet());
        if (request.targets().size() != selectedApps.size()) throw ApiException.bad("Choose one target route for every included application");
        Set<String> seenApps = new HashSet<>();
        for (TargetChoice target : request.targets()) {
            if (!selectedApps.contains(target.applicationId()) || !seenApps.add(target.applicationId())
                    || target.targetDataSourceId() == null || target.targetSchema() == null || target.targetSchema().isBlank())
                throw ApiException.bad("Choose an authorized target database and schema for each application");
            if (!Objects.equals(target.datasetId(), originalTargets.get(target.applicationId()).datasetId())
                    || target.datasetId() == null)
                throw ApiException.bad("The application DataScope route changed since preview");
            if (!target.targetSchema().matches("[A-Za-z_][A-Za-z0-9_$]{0,127}"))
                throw ApiException.bad("Enter a valid target schema identifier");
            if (!"INSERT".equalsIgnoreCase(target.loadAction()))
                throw ApiException.bad("Request-driven generation currently supports append/INSERT only");
            EntityArchitectureService.ApplicationSlice app = apps.get(target.applicationId());
            if (app == null || Objects.equals(app.dataSourceId(), target.targetDataSourceId())
                    && app.schema().equalsIgnoreCase(target.targetSchema()))
                throw ApiException.bad("Generation cannot insert into the same source schema in this workflow");
            DataSourceEntity destination = entities.requireAuthorizedDataSource(target.targetDataSourceId());
            if ("SOURCE".equalsIgnoreCase(destination.getRole())
                    || "PROD".equalsIgnoreCase(destination.getEnvironment())
                    || "PRODUCTION".equalsIgnoreCase(destination.getEnvironment()))
                throw ApiException.bad("Choose a non-production target connection for Self-Service generation");
        }
        Long environmentId = request.environmentId() == null ? saved.environmentId() : request.environmentId();
        environments.guardTargets(environmentId, EnvironmentService.Action.GENERATE, saved.rootCount(), null,
                request.targets().stream().map(target -> new EnvironmentService.Route(target.applicationId(),
                        target.targetDataSourceId(), target.targetSchema())).toList());
        Design design = new Design(saved.id(), saved.entityId(), saved.entityName(), saved.architectureVersion(),
                saved.scenario(), saved.rootCount(), saved.rootTableKey(), "REVIEWED", saved.designSource(),
                List.copyOf(request.tables()), List.copyOf(reviewed.values()), List.copyOf(request.targets()),
                saved.identityLinks(), saved.warnings(), null, null, environmentId);
        int changed = jdbc.update("UPDATE self_service_generation_requests SET status='REVIEWED',design_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND owner_user_id=? AND status='PREVIEW'",
                write(design), id, caller.userId());
        if (changed != 1) throw ApiException.conflict("Generation preview changed while it was being reviewed");
        audit.log(caller.username(), "SELF_SERVICE_GENERATION_REVIEWED", "request=" + id + " entity=" + design.entityId());
        return design;
    }

    public Design launch(String id) {
        AccessPrincipal caller = require("provision.run");
        require("synthetic.run");
        Design design = get(id);
        if (fulfillmentGuard != null) {
            var guard = fulfillmentGuard.getIfAvailable();
            if (guard != null) guard.validateGenerationLaunch(id, design);
        }
        if ("AWAITING_APPROVAL".equals(design.status())) {
            if (design.planId() == null || !"APPROVED".equalsIgnoreCase(
                    String.valueOf(enterprise.executionPlan(design.planId()).get("status"))))
                throw ApiException.conflict("The execution plan is still waiting for a different approver");
            int approvedClaim = jdbc.update("UPDATE self_service_generation_requests SET status='LAUNCHING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND owner_user_id=? AND status='AWAITING_APPROVAL'",
                    id, caller.userId());
            if (approvedClaim != 1) throw ApiException.conflict("The approved request is already launching");
            try {
                Map<String, Object> run = enterprise.launchExecutionPlan(design.planId(), null);
                String runId = String.valueOf(run.getOrDefault("runId", ""));
                jdbc.update("UPDATE self_service_generation_requests SET status='SUBMITTED',run_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", runId, id);
                return get(id);
            } catch (RuntimeException failure) {
                jdbc.update("UPDATE self_service_generation_requests SET status='FAILED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='LAUNCHING'", id);
                throw failure;
            }
        }
        if (!"REVIEWED".equals(design.status())) throw ApiException.conflict("Review this request before launching it");
        int claimed = jdbc.update("UPDATE self_service_generation_requests SET status='LAUNCHING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND owner_user_id=? AND status='REVIEWED'",
                id, caller.userId());
        if (claimed != 1) throw ApiException.conflict("This reviewed request is already launching; refresh its status");
        try {
            List<EntityArchitectureService.FieldRule> rules = design.columns().stream()
                    .filter(column -> design.tables().stream().anyMatch(table -> table.included()
                            && table.tableKey().equals(column.tableKey())))
                    .map(this::fieldRule).toList();
            Map<String, Long> counts = design.tables().stream().filter(TableChoice::included)
                    .collect(Collectors.toMap(TableChoice::tableKey, TableChoice::rows));
            List<BusinessEntityEnterpriseService.ApplicationTargetRequest> routes = design.targets().stream()
                    .map(target -> new BusinessEntityEnterpriseService.ApplicationTargetRequest(
                            target.datasetId(), target.applicationId(), target.targetDataSourceId(),
                            target.targetSchema(), null, "INSERT", "NONE", 1000, true)).toList();
            String name = "Self-Service / " + design.scenario().substring(0, Math.min(110, design.scenario().length()));
            var planRequest = new BusinessEntityEnterpriseService.ExecutionPlanRequest(name, "SYNTHETIC", null,
                    "QA", "PLAN_ONLY", null, null, null, routes, design.rootCount(), "FRESH", null,
                    design.environmentId());
            var override = new BusinessEntityEnterpriseService.ReviewedGenerationDesign(
                    design.architectureVersion(), rules, counts,
                    safeLinks(design).stream().filter(link -> counts.containsKey(link.childTableKey()))
                            .map(link -> new EntityArchitectureService.Relationship(
                                    "request-identity-" + link.childTableKey(),
                                    link.parentTableKey().substring(0, link.parentTableKey().indexOf('.')),
                                    link.parentTableKey().substring(link.parentTableKey().indexOf('.') + 1),
                                    link.parentColumn(),
                                    link.childTableKey().substring(0, link.childTableKey().indexOf('.')),
                                    link.childTableKey().substring(link.childTableKey().indexOf('.') + 1),
                                    link.childColumn(), "PARENT_CHILD", "REQUEST_REVIEW", "TOOL", true, true, true))
                            .toList(), design.id(), design.scenario());
            Map<String, Object> plan = enterprise.createReviewedGenerationPlan(design.entityId(), planRequest, override);
            Long planId = number(plan.get("id"));
            jdbc.update("UPDATE self_service_generation_requests SET plan_id=?,status='PLANNED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='LAUNCHING'",
                    planId, id);
            JsonNode validation = json.readTree(String.valueOf(plan.get("validationJson")));
            if (!validation.path("ready").asBoolean(false))
                throw ApiException.conflict("Execution plan preflight failed: " + validation.path("errors"));
            if (!"APPROVED".equalsIgnoreCase(String.valueOf(plan.get("status")))) {
                enterprise.createGovernanceRequest(design.entityId(),
                        new BusinessEntityEnterpriseService.GovernanceRequestRequest(
                                "EXECUTION_PLAN", planId, "RUN", null, "MEDIUM",
                                "Reviewed Self-Service generation request " + id));
                jdbc.update("UPDATE self_service_generation_requests SET status='AWAITING_APPROVAL',updated_at=CURRENT_TIMESTAMP WHERE id=?", id);
                return get(id);
            }
            Map<String, Object> run = enterprise.launchExecutionPlan(planId, null);
            String runId = String.valueOf(run.getOrDefault("runId", ""));
            jdbc.update("UPDATE self_service_generation_requests SET status='SUBMITTED',run_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", runId, id);
            audit.log(caller.username(), "SELF_SERVICE_GENERATION_SUBMITTED", "request=" + id + " plan=" + planId + " run=" + runId);
            return get(id);
        } catch (Exception failure) {
            jdbc.update("UPDATE self_service_generation_requests SET status='FAILED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('LAUNCHING','PLANNED')", id);
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw ApiException.conflict("Generation plan could not be submitted; inspect the saved request before retrying");
        }
    }

    public Map<String, Object> status(String id) {
        Design design = get(id);
        if (design.planId() == null || design.runId() == null || design.runId().isBlank())
            return Map.of("status", design.status());
        Map<String, Object> execution = enterprise.executionStatus(design.planId());
        String liveStatus = String.valueOf(execution.getOrDefault("status", design.status()))
                .toUpperCase(Locale.ROOT);
        if (Set.of("RUNNING", "COMPLETED", "COMPLETED_WITH_WARNINGS", "FAILED",
                "PARTIAL_FAILED", "CANCELLED", "RECONCILED", "RECONCILIATION_FAILED", "CERTIFIED")
                .contains(liveStatus)) {
            jdbc.update("UPDATE self_service_generation_requests SET status=?,updated_at=CURRENT_TIMESTAMP "
                            + "WHERE id=? AND status IN ('SUBMITTED','RUNNING') AND status<>?",
                    liveStatus, id, liveStatus);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", liveStatus);
        result.put("planId", design.planId());
        result.put("runId", design.runId());
        List<Map<String, Object>> applications = new ArrayList<>();
        if (execution.get("applications") instanceof List<?> rawApplications) {
            for (Object raw : rawApplications) {
                if (!(raw instanceof Map<?, ?> application)) continue;
                Map<String, Object> summary = new LinkedHashMap<>();
                for (String field : List.of("applicationSliceLabel", "name", "status", "targetType",
                        "targetSchema", "targetDataSourceName", "rowsProcessed", "message",
                        "tableStates", "executionMetrics", "outputEvidence")) {
                    if (application.get(field) != null) summary.put(field, application.get(field));
                }
                applications.add(summary);
            }
        }
        result.put("applications", applications);
        return result;
    }

    private ColumnChoice suggest(String tableKey, EntityAiDesignService.Column column, String scenario) {
        String name = column.column().toLowerCase(Locale.ROOT);
        String lower = scenario.toLowerCase(Locale.ROOT);
        String type = column.dataType().toUpperCase(Locale.ROOT);
        String generator;
        String p1 = null, p2 = null, reason;
        boolean review = column.structured();
        if (column.structured() && type.startsWith("TIMESTAMP")) {
            generator = "TIMESTAMP_RECENT"; p1 = "1440";
            reason = "Timestamp semantics and timezone need review"; review = true;
        } else if (column.structured()) {
            generator = null; reason = "Structured or unsupported field needs an explicit compatible rule";
        } else if (name.equals("id") || name.endsWith("_id") || name.endsWith("_key")
                || name.equals("scenario_code")
                || name.matches("(policy|claim|account|customer|invoice|payment|transaction|card)_number")) {
            generator = "SEQUENCE";
            p1 = type.contains("CHAR") || type.contains("TEXT") ? "T" : null;
            reason = "Unique business/key candidate; relationships are compiled from the published graph";
        } else if (name.contains("full_name") || name.contains("customer_name") || name.contains("claimant_name")) {
            generator = "FULL_NAME"; reason = "Fictional person name";
        } else if (name.contains("first_name")) {
            generator = "FIRST_NAME"; reason = "Fictional first name";
        } else if (name.contains("last_name")) {
            generator = "LAST_NAME"; reason = "Fictional last name";
        } else if (name.contains("email")) {
            generator = "EMAIL"; reason = "Fictional email";
        } else if (name.contains("ssn")) {
            generator = "SSN"; reason = "Fictional SSN; source values are not copied";
        } else if (name.contains("address")) {
            generator = "STREET_ADDRESS"; reason = "Fictional address";
        } else if (name.contains("phone")) {
            generator = "PHONE_US"; reason = "Fictional phone";
        } else if (name.contains("birth") || name.equals("dob")) {
            generator = "DATE_BETWEEN"; p1 = "1975-01-01"; p2 = "2002-12-31";
            reason = "Adult birth-date range";
        } else if (name.contains("effective_date") || name.contains("due_date") || name.contains("loss_date")) {
            generator = "DATE_BETWEEN"; p1 = LocalDate.now().toString(); p2 = LocalDate.now().plusDays(30).toString();
            reason = "Bounded scenario date; review timing semantics"; review = true;
        } else if (name.contains("expiration_date")) {
            generator = "DATE_BETWEEN"; p1 = LocalDate.now().plusDays(365).toString();
            p2 = LocalDate.now().plusDays(395).toString(); reason = "After policy effective date"; review = true;
        } else if (type.contains("DATE") || type.contains("TIME")) {
            generator = column.nullable() ? "NULL" : "DATE_BETWEEN";
            if (!column.nullable()) { p1 = LocalDate.now().minusDays(30).toString(); p2 = LocalDate.now().toString(); }
            reason = "Date semantics need review"; review = true;
        } else if (name.equals("transaction_type")) {
            generator = "LITERAL";
            p1 = lower.contains("renew") ? "RENEWAL" : lower.contains("cancel") ? "CANCELLATION"
                    : lower.contains("rewrite") ? "REWRITE" : "NEW_BUSINESS";
            reason = "Scenario transaction candidate; confirm application-valid value"; review = true;
        } else if (name.contains("status")) {
            generator = "LITERAL";
            p1 = lower.contains("failed") && tableKey.contains("payment") ? "FAILED"
                    : lower.contains("delinquen") && tableKey.contains("account") ? "DELINQUENT"
                    : lower.contains("cancel") ? "CANCELLED"
                    : tableKey.contains("bc_account") ? "CURRENT" : "ACTIVE";
            reason = "Scenario status candidate; confirm application-valid value"; review = true;
        } else if (name.equals("state_code") || name.equals("state")) {
            generator = "LITERAL"; p1 = lower.matches(".*\\bny\\b.*") ? "NY" : "CA";
            reason = "State candidate; review requested jurisdiction"; review = !lower.matches(".*\\b(?:ny|ca)\\b.*");
        } else if (name.contains("currency")) {
            generator = "LITERAL"; p1 = "USD"; reason = "Currency candidate";
        } else if (type.contains("DECIMAL") || type.contains("NUMERIC") || type.contains("NUMBER")) {
            generator = "DECIMAL_RANGE"; p1 = "10"; p2 = "1000"; reason = "Bounded fictional amount";
        } else if (type.contains("INT")) {
            generator = "INT_RANGE"; p1 = "0"; p2 = "3"; reason = "Bounded integer candidate";
        } else if (type.contains("BOOL") || type.contains("BIT")) {
            generator = "BOOLEAN"; reason = "Fictional boolean";
        } else {
            generator = "ALPHANUMERIC"; p1 = String.valueOf(Math.min(12, Math.max(1, column.length())));
            reason = "Generic text candidate; review business meaning"; review = true;
        }
        return new ColumnChoice(tableKey, column.column(), column.dataType(), column.length(), column.scale(),
                column.nullable(), column.key(), generator, p1, p2, reason, review);
    }

    private static List<IdentityLink> safeLinks(Design design) {
        return design.identityLinks() == null ? List.of() : design.identityLinks();
    }

    static Set<String> relevantTables(String scenario, EntityArchitectureService.WorkspaceResponse workspace,
                                      String rootKey) {
        Set<String> selected = new LinkedHashSet<>();
        selected.add(rootKey);
        String lower = scenario.toLowerCase(Locale.ROOT);
        boolean fullGraph = lower.matches(".*\\b(?:all related|complete entity|entire architecture)\\b.*");
        Set<String> terms = Arrays.stream(lower.split("[^a-z0-9]+"))
                .map(word -> word.endsWith("ies") && word.length() > 4
                        ? word.substring(0, word.length() - 3) + "y"
                        : word.endsWith("s") && word.length() > 4 ? word.substring(0, word.length() - 1) : word)
                .collect(Collectors.toSet());
        for (EntityArchitectureService.ApplicationSlice app : workspace.applications()) {
            for (String table : app.tables()) {
                String base = table.toLowerCase(Locale.ROOT).replaceFirst("^(pc|bc|cc)_", "");
                String[] parts = base.split("_");
                boolean mentioned = Arrays.stream(parts).anyMatch(part -> terms.contains(part));
                if ("bc_account".equalsIgnoreCase(table) && terms.contains("billing")) mentioned = true;
                if ("cc_claim".equalsIgnoreCase(table) && terms.contains("claim")) mentioned = true;
                if (fullGraph || mentioned) selected.add(key(app.id(), table));
            }
        }
        boolean changed;
        do {
            changed = false;
            for (EntityArchitectureService.Relationship link : workspace.relationships()) {
                if (Boolean.FALSE.equals(link.enabled()) || "NONE".equalsIgnoreCase(link.preference())) continue;
                String child = key(link.childSliceId(), link.childTable());
                if (selected.contains(child)) changed |= selected.add(key(link.parentSliceId(), link.parentTable()));
            }
        } while (changed);
        return Set.copyOf(selected);
    }

    /** Reuse a published dependency domain as evidence, keeping extra links in this request only. */
    static List<IdentityLink> identityLinks(EntityArchitectureService.WorkspaceResponse workspace,
                                                    String rootKey, List<ColumnChoice> columns) {
        Map<String, ColumnChoice> byKey = columns.stream().collect(Collectors.toMap(
                column -> column.tableKey() + "." + column.column().toLowerCase(Locale.ROOT), column -> column));
        List<IdentityLink> links = new ArrayList<>();
        for (EntityArchitectureService.FieldRule parent : workspace.fieldRules()) {
            if (!rootKey.equals(key(parent.sliceId(), parent.table()))
                    || parent.dependencyGroup() == null || parent.dependencyGroup().isBlank()) continue;
            if (!byKey.containsKey(rootKey + "." + parent.column().toLowerCase(Locale.ROOT))) continue;
            for (EntityArchitectureService.FieldRule child : workspace.fieldRules()) {
                String childTable = key(child.sliceId(), child.table());
                if (rootKey.equals(childTable) || !parent.dependencyGroup().equals(child.dependencyGroup())
                        || !byKey.containsKey(childTable + "." + child.column().toLowerCase(Locale.ROOT))) continue;
                // A shared name by itself does not identify the same person across applications.
                String identityColumn = "party_key";
                if (!byKey.containsKey(rootKey + "." + identityColumn)
                        || !byKey.containsKey(childTable + "." + identityColumn)) continue;
                boolean alreadyLinked = workspace.relationships().stream().anyMatch(relation ->
                        key(relation.parentSliceId(), relation.parentTable()).equals(rootKey)
                        && key(relation.childSliceId(), relation.childTable()).equals(childTable)
                        && identityColumn.equalsIgnoreCase(relation.parentColumn())
                        && identityColumn.equalsIgnoreCase(relation.childColumn()));
                if (!alreadyLinked) links.add(new IdentityLink(rootKey, identityColumn, childTable,
                        identityColumn, parent.column(), child.column()));
            }
        }
        return List.copyOf(links);
    }

    static List<ColumnChoice> applyIdentityLookups(List<ColumnChoice> columns, List<IdentityLink> links) {
        if (links.isEmpty()) return columns;
        return columns.stream().map(column -> {
            for (IdentityLink link : links) if (link.childTableKey().equals(column.tableKey())
                    && link.childAttribute().equalsIgnoreCase(column.column()))
                return new ColumnChoice(column.tableKey(), column.column(), column.dataType(),
                        column.length(), column.scale(), column.nullable(), column.relationshipKey(),
                        "LOOKUP", link.parentAttribute(), link.childColumn(),
                        "Use the generated customer name reached by the shared party key", false);
            return column;
        }).toList();
    }

    private List<ColumnChoice> aiSuggestions(PreviewRequest request, String scenario,
                                               List<TableChoice> tables, List<ColumnChoice> baseline) {
        FlowEphemeralModelClient.validateSelection(request.providerId(), request.modelId());
        model.assertSafeContent(scenario);
        var prompt = json.createObjectNode();
        prompt.put("scenario", scenario);
        prompt.set("tables", json.valueToTree(tables.stream().map(TableChoice::tableKey).toList()));
        prompt.set("columns", json.valueToTree(baseline.stream().map(column -> Map.of(
                "tableKey", column.tableKey(), "column", column.column(), "type", column.dataType(),
                "nullable", column.nullable(), "relationshipKey", column.relationshipKey(),
                "suggested", Objects.toString(column.generator(), ""))).toList()));
        var messages = json.createArrayNode();
        messages.addObject().put("role", "system").put("content", "You propose fictional test-data generators for a published architecture. "
                + "Do not request or use source values. Return a JSON object with decisions array. "
                + "Each decision: tableKey, column, generator, param1, param2, reason. "
                + "Use only source-independent generators: SEQUENCE, UUID, LITERAL, ENUM, STATUS, "
                + "INT_RANGE, DECIMAL_RANGE, DATE_BETWEEN, DOB_ADULT, FULL_NAME, FIRST_NAME, LAST_NAME, "
                + "EMAIL, PHONE_US, SSN, STREET_ADDRESS, ALPHANUMERIC, NUMERIC_STRING, BOOLEAN, NULL. "
                + "Keep relationship keys as SEQUENCE candidates; the deterministic compiler links foreign keys. "
                + "Do not invent a production value or a target. You may omit uncertain fields. No SQL or code.");
        messages.addObject().put("role", "user").put("content", prompt.toString());
        try (FlowSessionCredentials keys = new FlowSessionCredentials(Map.of("designer", request.apiKey()))) {
            keys.assertNoSecrets(prompt.toString());
            var response = model.completeDesign(request.providerId(), request.modelId(), messages, keys, "designer");
            String content = response.path("content").asText();
            keys.assertNoSecrets(content);
            model.assertSafeContent(content);
            JsonNode answer = json.readTree(content);
            JsonNode decisions = answer.path("decisions");
            if (!decisions.isArray() || decisions.size() > baseline.size())
                throw ApiException.bad("AI returned an invalid generator proposal");
            Map<String, ColumnChoice> byKey = baseline.stream().collect(Collectors.toMap(
                    column -> column.tableKey() + "." + column.column().toLowerCase(Locale.ROOT), column -> column));
            Set<String> seen = new HashSet<>();
            for (JsonNode decision : decisions) {
                String columnKey = decision.path("tableKey").asText().toLowerCase(Locale.ROOT)
                        + "." + decision.path("column").asText().toLowerCase(Locale.ROOT);
                ColumnChoice prior = byKey.get(columnKey);
                if (prior == null || !seen.add(columnKey)) throw ApiException.bad("AI referenced an unknown or duplicate column");
                String function = decision.path("generator").asText("").toUpperCase(Locale.ROOT);
                if (function.isBlank()) continue;
                ColumnChoice chosen = new ColumnChoice(prior.tableKey(), prior.column(), prior.dataType(),
                        prior.length(), prior.scale(), prior.nullable(), prior.relationshipKey(), function,
                        decision.path("param1").asText(null), decision.path("param2").asText(null),
                        decision.path("reason").asText("AI suggestion; review before launch"), true);
                validateGenerator(chosen);
                byKey.put(columnKey, chosen);
            }
            return List.copyOf(byKey.values());
        } catch (ApiException error) { throw error; }
        catch (Exception error) { throw ApiException.bad("AI generator proposal failed validation; no preview was saved"); }
    }

    private void validateGenerator(ColumnChoice column) {
        String generator = column.generator() == null ? "" : column.generator().trim().toUpperCase(Locale.ROOT);
        if (generator.isEmpty()) throw ApiException.bad("Choose a generator for " + column.tableKey() + "." + column.column());
        if (Set.of("API", "TEMPLATE", "COPY", "CASE", "DATE_AFTER").contains(generator))
            throw ApiException.bad("Source-dependent generator is unavailable for request-driven generation: " + generator);
        if ("LOOKUP".equals(generator)) return; // The reviewed identity link and parent field are checked above.
        if ("NULL".equals(generator) && !column.nullable())
            throw ApiException.bad("Non-nullable column cannot use NULL: " + column.tableKey() + "." + column.column());
        if (column.param1() != null && column.param1().length() > 128
                || column.param2() != null && column.param2().length() > 128)
            throw ApiException.bad("Generator parameters are too long");
        EntityRuleCatalogService.Item item = catalog.requireItem("GENERATE", generator, column.dataType());
        if (!"AVAILABLE".equals(item.readiness()) || "INCOMPATIBLE".equals(item.compatibility()))
            throw ApiException.bad("Generator " + generator + " is unavailable for " + column.dataType());
        var result = rulePreview.preview(new EntityRulePreviewService.Request("GENERATE", generator,
                column.param1(), column.param2(), column.dataType(), null, 3, 42L));
        if (!"PREVIEWED".equals(result.status()))
            throw ApiException.bad("Generator " + generator + " failed illustrative validation for " + column.column());
        for (var sample : result.samples()) if (sample.output() != null && column.length() > 0
                && (column.dataType().toUpperCase(Locale.ROOT).contains("CHAR")
                || column.dataType().toUpperCase(Locale.ROOT).contains("TEXT"))
                && sample.output().length() > column.length())
            throw ApiException.bad("Generator output exceeds width of " + column.tableKey() + "." + column.column());
    }

    private EntityArchitectureService.FieldRule fieldRule(ColumnChoice column) {
        int split = column.tableKey().indexOf('.');
        String app = column.tableKey().substring(0, split);
        String table = column.tableKey().substring(split + 1);
        return new EntityArchitectureService.FieldRule(UUID.randomUUID().toString(), app, table,
                column.column(), null, column.dataType(), null, null, null, "GENERATE",
                null, null, null, column.generator(), column.param1(), column.param2(),
                null, "SELF_SERVICE_REVIEW", null, null, Instant.now().toString());
    }

    private List<TargetChoice> targetSuggestions(EntityArchitectureService.WorkspaceResponse workspace) {
        var detail = entities.getDetail(workspace.entityId());
        Map<Long, TargetChoice> priorByDataset = new HashMap<>();
        List<Map<String, Object>> prior = jdbc.queryForList(
                "SELECT plan_json FROM be_entity_execution_plans WHERE entity_id=? ORDER BY id DESC", workspace.entityId());
        for (Map<String, Object> row : prior.stream().limit(20).toList()) {
            try {
                JsonNode plan = json.readTree(String.valueOf(row.get("plan_json")));
                for (JsonNode slice : plan.path("applicationSlices")) {
                    if (!slice.path("datasetId").canConvertToLong() || !slice.path("targetDataSourceId").canConvertToLong()) continue;
                    long datasetId = slice.path("datasetId").longValue();
                    priorByDataset.putIfAbsent(datasetId, new TargetChoice("", datasetId,
                            slice.path("targetDataSourceId").longValue(), slice.path("targetSchema").asText(null), "INSERT"));
                }
            } catch (Exception ignored) { /* Ignore a legacy route that cannot be decoded. */ }
        }
        List<TargetChoice> targets = new ArrayList<>();
        DataSourceEntity demoTarget = null;
        if (workspace.name() != null && workspace.name().startsWith("Insurance demo - ")) {
            int suffixAt = workspace.name().lastIndexOf(" - demo ");
            if (suffixAt >= 0) {
                String targetName = "Insurance demo QA target" + workspace.name().substring(suffixAt);
                demoTarget = dataSources.findAll().stream()
                        .filter(source -> targetName.equals(source.getName()))
                        .filter(source -> {
                            try { entities.requireAuthorizedDataSource(source.getId()); return true; }
                            catch (ApiException ignored) { return false; }
                        }).findFirst().orElse(null);
            }
        }
        for (EntityArchitectureService.ApplicationSlice app : workspace.applications()) {
            Long datasetId = detail.members().stream().filter(member -> app.id().equals(member.getApplicationId()))
                    .map(BusinessEntityMemberEntity::getDatasetId).filter(Objects::nonNull).findFirst().orElse(null);
            TargetChoice priorRoute = datasetId == null ? null : priorByDataset.get(datasetId);
            if (priorRoute != null) {
                try {
                    DataSourceEntity destination = entities.requireAuthorizedDataSource(priorRoute.targetDataSourceId());
                    if ("SOURCE".equalsIgnoreCase(destination.getRole())
                            || "PROD".equalsIgnoreCase(destination.getEnvironment())
                            || "PRODUCTION".equalsIgnoreCase(destination.getEnvironment())) priorRoute = null;
                }
                catch (ApiException ignored) { priorRoute = null; }
            }
            targets.add(new TargetChoice(app.id(), datasetId,
                    priorRoute != null ? priorRoute.targetDataSourceId()
                            : demoTarget == null ? null : demoTarget.getId(),
                    priorRoute != null ? priorRoute.targetSchema()
                            : demoTarget == null ? null : "qa_" + app.schema().toLowerCase(Locale.ROOT), "INSERT"));
        }
        return List.copyOf(targets);
    }

    private EntityArchitectureService.WorkspaceResponse chooseArchitecture(PreviewRequest request, String scenario) {
        Long id = request.entityId();
        if (id != null) {
            EntityArchitectureService.WorkspaceResponse chosen = architectures.getWorkspace(id);
            if (!"PUBLISHED".equalsIgnoreCase(chosen.status())) throw ApiException.conflict("Select a published Entity Architecture");
            return chosen;
        }
        if (request.apiKey() != null && !request.apiKey().isBlank()) {
            FlowEphemeralModelClient.validateSelection(request.providerId(), request.modelId());
            model.assertSafeContent(scenario);
            List<EntityArchitectureService.ArchitectureSummary> visible = candidates();
            if (visible.isEmpty()) throw ApiException.bad("No published Entity Architecture is visible to this user");
            var payload = json.createObjectNode().put("scenario", scenario);
            payload.set("candidates", json.valueToTree(visible.stream().map(item -> Map.of(
                    "entityId", item.entityId(), "name", Objects.toString(item.name(), ""),
                    "domain", Objects.toString(item.domain(), ""),
                    "applicationCount", item.applicationCount(), "tableCount", item.tableCount())).toList()));
            ArrayNode messages = json.createArrayNode();
            messages.addObject().put("role", "system").put("content", "Select exactly one published architecture from the supplied candidates for the QA scenario. "
                    + "Return JSON object {entityId:number,confidence:number,reason:string}. Choose no other ID. "
                    + "Use only candidate descriptions; do not claim to have inspected raw database rows.");
            messages.addObject().put("role", "user").put("content", payload.toString());
            try (FlowSessionCredentials keys = new FlowSessionCredentials(Map.of("selector", request.apiKey()))) {
                JsonNode answer = json.readTree(model.completeDesign(request.providerId(), request.modelId(),
                        messages, keys, "selector").path("content").asText());
                keys.assertNoSecrets(answer.toString());
                Long chosenId = answer.path("entityId").canConvertToLong() ? answer.path("entityId").longValue() : null;
                if (chosenId == null || answer.path("confidence").asDouble() < 0.75
                        || visible.stream().noneMatch(item -> item.entityId().equals(chosenId)))
                    throw ApiException.bad("AI could not confidently select a visible architecture. Choose one explicitly.");
                return architectures.getWorkspace(chosenId);
            } catch (ApiException error) { throw error; }
            catch (Exception error) { throw ApiException.bad("AI architecture selection failed. Choose an architecture explicitly."); }
        }
        List<EntityArchitectureService.ArchitectureSummary> ranked = candidates().stream()
                .sorted(Comparator.comparingInt((EntityArchitectureService.ArchitectureSummary item) ->
                        score(scenario, item)).reversed()).toList();
        if (ranked.isEmpty() || score(scenario, ranked.get(0)) < 2)
            throw ApiException.bad("No published Entity Architecture clearly matches. Choose one in the request form.");
        if (ranked.size() > 1 && score(scenario, ranked.get(0)) == score(scenario, ranked.get(1)))
            throw ApiException.bad("More than one architecture matches. Choose the intended published architecture.");
        return architectures.getWorkspace(ranked.get(0).entityId());
    }

    static int score(String scenario, EntityArchitectureService.ArchitectureSummary item) {
        Set<String> words = Arrays.stream(scenario.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(word -> word.length() > 3).collect(Collectors.toSet());
        String name = (item.name() + " " + item.domain()).toLowerCase(Locale.ROOT);
        int score = 0;
        for (String word : words) if (name.contains(word) || name.contains(word.replaceAll("s$", ""))) score++;
        if (name.contains("demo - customer policy billing claim") && words.contains("customer")) score++;
        return score;
    }

    static int parseRootCount(Integer supplied, String scenario) {
        Matcher match = COUNT.matcher(scenario);
        Integer inferred = match.find() ? Integer.valueOf(match.group(1).replace(",", "")) : null;
        int count = supplied == null ? (inferred == null ? 0 : inferred) : supplied;
        if (count < 1 || count > 50_000) throw ApiException.bad("Specify 1 to 50,000 root records in the request");
        if (inferred != null && inferred != count)
            throw ApiException.bad("The count in the request does not match the root-record count field");
        return count;
    }

    private static String key(String application, String table) {
        return (application + "." + table).toLowerCase(Locale.ROOT);
    }

    private static Long number(Object value) {
        return value instanceof Number n ? n.longValue() : value == null ? null : Long.valueOf(String.valueOf(value));
    }

    private AccessPrincipal require(String permission) {
        AccessPrincipal caller = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!caller.hasPermission(permission)) throw ApiException.forbidden("Permission " + permission + " is required");
        return caller;
    }

    private String write(Design design) {
        try { return json.writeValueAsString(design); }
        catch (Exception error) { throw ApiException.bad("Could not save generation design"); }
    }
    private Design read(String value) {
        try { return json.readValue(value, Design.class); }
        catch (Exception error) { throw ApiException.conflict("Saved generation design is invalid"); }
    }
}
