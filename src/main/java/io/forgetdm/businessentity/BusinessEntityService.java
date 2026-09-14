package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.dataset.DataSetDefinitionEntity;
import io.forgetdm.dataset.DataSetDefinitionRepository;
import io.forgetdm.dataset.DataSetService;
import io.forgetdm.dataset.TableProfileEntity;
import io.forgetdm.dataset.UserDefinedRelationshipEntity;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.OwnershipGuard;
import jakarta.transaction.Transactional;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BusinessEntityService {
    private static final ObjectMapper ARCHITECTURE_MAPPER = new ObjectMapper();
    private final BusinessEntityDefinitionRepository defs;
    private final BusinessEntityMemberRepository members;
    private final DataSetDefinitionRepository datasets;
    private final DataSetService dataSetService;
    private final DataSourceRepository dataSources;
    private final AuditService audit;
    private final OwnershipGuard ownership;
    private final BusinessEntityFilterValidator filterValidator;

    public BusinessEntityService(BusinessEntityDefinitionRepository defs,
                                 BusinessEntityMemberRepository members,
                                 DataSetDefinitionRepository datasets,
                                 DataSetService dataSetService,
                                 DataSourceRepository dataSources,
                                 AuditService audit,
                                 OwnershipGuard ownership,
                                 BusinessEntityFilterValidator filterValidator) {
        this.defs = defs;
        this.members = members;
        this.datasets = datasets;
        this.dataSetService = dataSetService;
        this.dataSources = dataSources;
        this.audit = audit;
        this.ownership = ownership;
        this.filterValidator = filterValidator;
    }

    public record BusinessEntitySummary(Long id, String name, String description, String domain,
                                        String ownerUsername, Long primaryDatasetId, String primaryDatasetName,
                                        String rootTable, String businessKeyColumns, String status,
                                        long memberCount, long dataSourceCount, Instant updatedAt) {}
    public record BusinessEntityDetail(BusinessEntityDefinitionEntity entity,
                                       List<BusinessEntityMemberEntity> members,
                                       String primaryDatasetName,
                                       Map<Long, String> dataSourceNames) {}
    public record FromDatasetRequest(String name, String description, String domain) {}
    public record ImportDatasetRequest(Boolean makePrimary, String systemName) {}
    public record DatasetImportResult(BusinessEntityDetail detail, Long datasetId, String datasetName,
                                      String systemName, int addedMembers, int skippedDuplicates) {}
    public record ArchitectureCreateRequest(String name, String description, String domain,
                                            String rootTable, String businessKeyColumns,
                                            List<BusinessEntityMemberEntity> members) {}

    public BusinessEntityFilterValidator.ValidationResult validateMemberFilter(
            BusinessEntityFilterValidator.ValidationRequest request) {
        if (request == null || request.dataSourceId() == null) {
            throw ApiException.bad("Data source is required");
        }
        DataSourceEntity source = requireAuthorizedDataSource(request.dataSourceId());
        return filterValidator.validate(source, request.schemaName(), request.tableName(),
                request.subsetWhereClause(), request.selectionCriteriaJson());
    }

    public List<BusinessEntitySummary> list() {
        List<BusinessEntityDefinitionEntity> visible = defs.findAll(Sort.by(Sort.Direction.ASC, "name")).stream()
                .filter(d -> ownership.canSee(d.getOwnerUserId(), d.getOwnerGroupId(), d.getVisibility()))
                .toList();
        Set<Long> visibleIds = visible.stream().map(BusinessEntityDefinitionEntity::getId).collect(Collectors.toSet());
        Map<Long, String> datasetNames = visible.stream()
                .map(BusinessEntityDefinitionEntity::getPrimaryDatasetId)
                .filter(Objects::nonNull)
                .distinct()
                .map(this::requireAuthorizedDataset)
                .collect(Collectors.toMap(DataSetDefinitionEntity::getId, DataSetDefinitionEntity::getName));
        Map<Long, Long> dataSourceCounts = members.findAll().stream()
                .filter(m -> visibleIds.contains(m.getEntityId()))
                .filter(m -> m.getEntityId() != null && m.getDataSourceId() != null)
                .collect(Collectors.groupingBy(BusinessEntityMemberEntity::getEntityId,
                        Collectors.mapping(BusinessEntityMemberEntity::getDataSourceId,
                                Collectors.collectingAndThen(Collectors.toSet(), s -> (long) s.size()))));
        return visible.stream()
                .map(d -> new BusinessEntitySummary(
                        d.getId(), d.getName(), d.getDescription(), d.getDomain(), d.getOwnerUsername(),
                        d.getPrimaryDatasetId(), datasetNames.get(d.getPrimaryDatasetId()),
                        d.getRootTable(), d.getBusinessKeyColumns(), d.getStatus(),
                        members.countByEntityId(d.getId()), dataSourceCounts.getOrDefault(d.getId(), 0L),
                        d.getUpdatedAt()))
                .toList();
    }

    public BusinessEntityDetail getDetail(Long id) {
        BusinessEntityDefinitionEntity entity = get(id);
        List<BusinessEntityMemberEntity> memberRows = members.findByEntityIdOrderByOrdinalNoAscIdAsc(id);
        memberRows.stream().map(BusinessEntityMemberEntity::getDatasetId).filter(Objects::nonNull)
                .distinct().forEach(this::requireAuthorizedDataset);
        Set<Long> dsIds = memberRows.stream().map(BusinessEntityMemberEntity::getDataSourceId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, String> dsNames = dataSources.findAllById(dsIds).stream()
                .peek(this::assertDataSourceAccess)
                .collect(Collectors.toMap(DataSourceEntity::getId, DataSourceEntity::getName,
                        (a, b) -> a, LinkedHashMap::new));
        String datasetName = entity.getPrimaryDatasetId() == null ? null
                : requireAuthorizedDataset(entity.getPrimaryDatasetId()).getName();
        return new BusinessEntityDetail(entity, memberRows, datasetName, dsNames);
    }

    @Transactional
    public BusinessEntityDefinitionEntity create(BusinessEntityDefinitionEntity body) {
        BusinessEntityDefinitionEntity clean = cleanDefinition(body, new BusinessEntityDefinitionEntity());
        defs.findByName(clean.getName()).ifPresent(existing -> {
            throw ApiException.conflict("Business Entity name already exists: " + clean.getName());
        });
        clean.setOwnerUserId(ownership.defaultOwnerUserId());
        clean.setOwnerUsername(ownership.defaultOwnerUsername());
        clean.setOwnerGroupId(ownership.defaultOwnerGroupId());
        clean.setVisibility(ownership.caller().isEmpty()
                ? OwnershipGuard.SHARED
                : normalizeVisibility(body != null && body.isVisibilitySpecified() ? body.getVisibility() : ownership.defaultVisibility()));
        clean.setCreatedAt(Instant.now());
        clean.setUpdatedAt(Instant.now());
        BusinessEntityDefinitionEntity saved = defs.save(clean);
        audit.log(currentUsername(), "BUSINESS_ENTITY_CREATE", "Created " + saved.getName());
        return saved;
    }

    /**
     * Persist a cross-application architecture as one atomic Business Entity definition. This
     * endpoint deliberately accepts the definition and physical members together so a failed
     * source/key validation cannot leave a half-created entity behind.
     */
    @Transactional
    public BusinessEntityDetail createArchitecture(ArchitectureCreateRequest request) {
        if (request == null) throw ApiException.bad("Entity architecture is required");
        String name = trimToNull(request.name());
        if (name == null || name.length() < 8 || name.length() > 120) {
            throw ApiException.bad("Entity name must be between 8 and 120 characters");
        }
        String rootTable = trimToNull(request.rootTable());
        String rootKeys = trimToNull(request.businessKeyColumns());
        if (rootTable == null || rootKeys == null) {
            throw ApiException.bad("A primary root table and business key are required");
        }
        List<BusinessEntityMemberEntity> requestedMembers = request.members() == null
                ? List.of() : request.members();
        if (requestedMembers.isEmpty()) throw ApiException.bad("At least one member table is required");

        Set<Long> sourceIds = requestedMembers.stream()
                .map(BusinessEntityMemberEntity::getDataSourceId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> applicationScopes = requestedMembers.stream()
                .map(BusinessEntityService::applicationScope)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (applicationScopes.size() < 2) {
            throw ApiException.bad("A cross-application entity requires at least two application scopes. "
                    + "Applications may use different data sources, schemas, or system names.");
        }
        sourceIds.forEach(this::requireAuthorizedDataSource);
        boolean rootPresent = requestedMembers.stream().anyMatch(member ->
                rootTable.equalsIgnoreCase(String.valueOf(member.getTableName()))
                        && rootKeys.equalsIgnoreCase(String.valueOf(member.getKeyColumns())));
        if (!rootPresent) {
            throw ApiException.bad("The primary root table and key must match a selected member");
        }

        BusinessEntityDefinitionEntity body = new BusinessEntityDefinitionEntity();
        body.setName(name);
        body.setDescription(trimToNull(request.description()));
        body.setDomain(trimToNull(request.domain()));
        body.setRootTable(rootTable);
        body.setBusinessKeyColumns(rootKeys);
        BusinessEntityDefinitionEntity saved = create(body);
        Map<String, DataSetDefinitionEntity> executableSlices = createArchitectureDataScopeSlices(
                saved, requestedMembers, rootTable, rootKeys, null);
        for (BusinessEntityMemberEntity member : requestedMembers) {
            DataSetDefinitionEntity slice = executableSlices.get(applicationScope(member));
            if (slice != null) member.setDatasetId(slice.getId());
        }
        DataSetDefinitionEntity primarySlice = requestedMembers.stream()
                .filter(member -> rootTable.equalsIgnoreCase(String.valueOf(member.getTableName()))
                        && rootKeys.equalsIgnoreCase(String.valueOf(member.getKeyColumns())))
                .map(member -> executableSlices.get(applicationScope(member)))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(executableSlices.values().iterator().next());
        saved.setPrimaryDatasetId(primarySlice.getId());
        saved.setUpdatedAt(Instant.now());
        defs.save(saved);
        replaceMembers(saved.getId(), requestedMembers);
        audit.log(currentUsername(), "BUSINESS_ENTITY_ARCHITECTURE_CREATE",
                "Created cross-application architecture " + saved.getName()
                        + " across " + applicationScopes.size() + " application scopes on "
                        + sourceIds.size() + " data sources");
        return getDetail(saved.getId());
    }

    /**
     * Entity Architecture is an executable design surface. Each physical application becomes an
     * independent DataScope slice so source and target engines can be chosen independently later.
     */
    private Map<String, DataSetDefinitionEntity> createArchitectureDataScopeSlices(
            BusinessEntityDefinitionEntity entity,
            List<BusinessEntityMemberEntity> requestedMembers,
            String rootTable,
            String rootKeys,
            String graphJson) {
        Map<String, List<BusinessEntityMemberEntity>> grouped = requestedMembers.stream()
                .collect(Collectors.groupingBy(BusinessEntityService::applicationScope,
                        LinkedHashMap::new, Collectors.toList()));
        Map<String, DataSetDefinitionEntity> created = new LinkedHashMap<>();
        for (Map.Entry<String, List<BusinessEntityMemberEntity>> entry : grouped.entrySet()) {
            List<BusinessEntityMemberEntity> applicationMembers = entry.getValue();
            BusinessEntityMemberEntity first = applicationMembers.get(0);
            BusinessEntityMemberEntity driver = applicationMembers.stream()
                    .filter(member -> rootTable.equalsIgnoreCase(String.valueOf(member.getTableName()))
                            && rootKeys.equalsIgnoreCase(String.valueOf(member.getKeyColumns())))
                    .findFirst()
                    .orElseGet(() -> applicationMembers.stream()
                            .filter(member -> trimToNull(member.getKeyColumns()) != null)
                            .findFirst().orElse(first));

            DataSetDefinitionEntity definition = new DataSetDefinitionEntity();
            definition.setName(architectureSliceName(entity, first));
            definition.setDescription("Executable Entity Architecture slice for "
                    + displayApplication(first) + " in " + entity.getName());
            definition.setScopeKind("RELATIONAL");
            definition.setDataSourceId(first.getDataSourceId());
            definition.setSchemaName(first.getSchemaName());
            definition.setDriverTable(driver.getTableName());
            definition.setDriverFilter(trimToNull(driver.getCompiledFilterExpr()) != null
                    ? driver.getCompiledFilterExpr() : driver.getSubsetWhereClause());
            definition.setGlobalQ1(true);
            definition.setGlobalQ2(true);
            DataSetDefinitionEntity savedDefinition = dataSetService.create(definition);

            List<TableProfileEntity> profiles = new ArrayList<>();
            for (BusinessEntityMemberEntity member : applicationMembers) {
                TableProfileEntity profile = new TableProfileEntity();
                profile.setSourceDataSourceId(member.getDataSourceId());
                profile.setSourceSchemaName(member.getSchemaName());
                profile.setTableName(member.getTableName());
                profile.setTargetTableName(trimToNull(member.getTableAlias()) == null
                        ? member.getTableName() : member.getTableAlias());
                profile.setIncluded(member.isIncludeInSubset());
                profile.setFilterExpr(trimToNull(member.getCompiledFilterExpr()) != null
                        ? member.getCompiledFilterExpr() : member.getSubsetWhereClause());
                profile.setReferentialStrategy(normalizeTraversalStrategy(member.getTraversalStrategy()));
                profile.setQ1Mode(member.isTraverseParents() ? "YES" : "NO");
                profile.setQ2Mode(member.isTraverseChildren() ? "YES" : "NO");
                profile.setLoadPriority(member.getOrdinalNo());
                profiles.add(profile);
            }
            dataSetService.saveProfiles(savedDefinition.getId(), profiles);
            persistIntraSliceRelationships(savedDefinition.getId(), first.getApplicationId(), graphJson);
            created.put(entry.getKey(), savedDefinition);
        }
        return created;
    }

    private static String architectureSliceName(BusinessEntityDefinitionEntity entity,
                                                BusinessEntityMemberEntity member) {
        String scope = applicationScope(member);
        String suffix = Integer.toUnsignedString(scope.hashCode(), 16);
        String base = "EA-" + entity.getId() + "-v" + Math.max(1, entity.getCurrentVersionNo() + 1)
                + "-" + displayApplication(member) + "-" + suffix;
        String clean = base.replaceAll("[^A-Za-z0-9._-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (clean.length() > 64) {
            int suffixLength = suffix.length() + 1;
            clean = clean.substring(0, Math.max(1, 64 - suffixLength)).replaceAll("-$", "") + "-" + suffix;
        }
        return clean.length() >= 8 ? clean : "EA-" + entity.getId() + "-application";
    }

    /** Compile the current validated architecture draft into one executable DataScope per application. */
    @Transactional
    public BusinessEntityDetail compileArchitectureDataScopes(Long entityId) {
        BusinessEntityDefinitionEntity entity = get(entityId);
        if (trimToNull(entity.getArchitectureJson()) == null) {
            throw ApiException.bad("Business Entity is not a durable Entity Architecture workspace");
        }
        if (!"DRAFT".equalsIgnoreCase(entity.getStatus())) {
            throw ApiException.conflict("Only an Entity Architecture draft can be compiled");
        }
        List<BusinessEntityMemberEntity> requestedMembers =
                members.findByEntityIdOrderByOrdinalNoAscIdAsc(entityId);
        if (requestedMembers.isEmpty()) throw ApiException.bad("Entity architecture has no selected tables");
        Map<String, DataSetDefinitionEntity> slices = createArchitectureDataScopeSlices(
                entity, requestedMembers, entity.getRootTable(), entity.getBusinessKeyColumns(),
                entity.getArchitectureGraphJson());
        requestedMembers.forEach(member -> {
            DataSetDefinitionEntity slice = slices.get(applicationScope(member));
            if (slice != null) member.setDatasetId(slice.getId());
        });
        BusinessEntityMemberEntity root = requestedMembers.stream()
                .filter(member -> Objects.equals(norm(member.getApplicationId()), norm(entity.getRootApplicationId())))
                .filter(member -> Objects.equals(norm(member.getTableName()), norm(entity.getRootTable())))
                .findFirst()
                .orElseGet(() -> requestedMembers.stream()
                        .filter(member -> Objects.equals(norm(member.getTableName()), norm(entity.getRootTable())))
                        .findFirst().orElse(requestedMembers.get(0)));
        DataSetDefinitionEntity primary = slices.get(applicationScope(root));
        if (primary == null) throw ApiException.bad("Could not resolve the primary application DataScope");
        entity.setPrimaryDatasetId(primary.getId());
        entity.setUpdatedAt(Instant.now());
        defs.save(entity);
        members.saveAll(requestedMembers);
        return getDetail(entityId);
    }

    private void persistIntraSliceRelationships(Long datasetId, String applicationId, String graphJson) {
        if (trimToNull(applicationId) == null || trimToNull(graphJson) == null) return;
        try {
            JsonNode rows = ARCHITECTURE_MAPPER.readTree(graphJson);
            if (!rows.isArray()) throw ApiException.bad("Architecture relationships must be a JSON array");
            for (JsonNode row : rows) {
                if (!applicationId.equals(row.path("parentSliceId").asText())
                        || !applicationId.equals(row.path("childSliceId").asText())) continue;
                if (!row.path("enabled").asBoolean(true)
                        || "NONE".equalsIgnoreCase(row.path("preference").asText())) continue;
                String source = row.path("source").asText("ENTITY_ARCHITECTURE");
                if ("DB_CATALOG".equalsIgnoreCase(source)
                        && !"TOOL".equalsIgnoreCase(row.path("preference").asText())) continue;
                UserDefinedRelationshipEntity rel = new UserDefinedRelationshipEntity();
                rel.setRelName(trimToNull(row.path("id").asText()) == null
                        ? row.path("parentTable").asText() + "_" + row.path("childTable").asText()
                        : row.path("id").asText());
                rel.setParentTable(row.path("parentTable").asText());
                rel.setParentColumns(row.path("parentColumn").asText());
                rel.setChildTable(row.path("childTable").asText());
                rel.setChildColumns(row.path("childColumn").asText());
                rel.setNote("Entity Architecture source=" + source
                        + " preference=" + row.path("preference").asText("AUTO")
                        + " q1=" + row.path("q1").asBoolean(true)
                        + " q2=" + row.path("q2").asBoolean(true));
                dataSetService.createUserRel(datasetId, rel);
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.bad("Architecture relationship graph is invalid: " + e.getMessage());
        }
    }

    private static String displayApplication(BusinessEntityMemberEntity member) {
        String system = trimToNull(member.getSystemName());
        if (system != null) return system;
        return "source-" + member.getDataSourceId() + "-" + norm(member.getSchemaName());
    }

    @Transactional
    public BusinessEntityDefinitionEntity update(Long id, BusinessEntityDefinitionEntity body) {
        BusinessEntityDefinitionEntity existing = get(id);
        assertArchitectureEditable(existing);
        Long ownerUserId = existing.getOwnerUserId();
        String ownerUsername = existing.getOwnerUsername();
        Long ownerGroupId = existing.getOwnerGroupId();
        String visibility = normalizeVisibility(existing.getVisibility());
        String requestedVisibility = body != null && body.isVisibilitySpecified()
                ? normalizeVisibility(body.getVisibility()) : visibility;
        boolean visibilityChanged = !Objects.equals(visibility, requestedVisibility);
        if (visibilityChanged) assertOwnerOrAdminVisibilityChange(existing);
        BusinessEntityDefinitionEntity clean = cleanDefinition(body, existing);
        defs.findByName(clean.getName()).ifPresent(other -> {
            if (!Objects.equals(other.getId(), id)) throw ApiException.conflict("Business Entity name already exists: " + clean.getName());
        });
        clean.setOwnerUserId(ownerUserId);
        clean.setOwnerUsername(ownerUsername);
        clean.setOwnerGroupId(ownerGroupId);
        clean.setVisibility(requestedVisibility);
        clean.setUpdatedAt(Instant.now());
        BusinessEntityDefinitionEntity saved = defs.save(clean);
        audit.log(currentUsername(), "BUSINESS_ENTITY_UPDATE", "Updated " + saved.getName());
        if (visibilityChanged) {
            audit.log(currentUsername(), "BUSINESS_ENTITY_VISIBILITY_CHANGE",
                    "entity=" + id + " from=" + visibility + " to=" + requestedVisibility);
        }
        return saved;
    }

    @Transactional
    public void delete(Long id) {
        BusinessEntityDefinitionEntity existing = get(id);
        members.deleteByEntityId(id);
        members.flush();
        defs.delete(existing);
        audit.log(currentUsername(), "BUSINESS_ENTITY_DELETE", "Deleted " + existing.getName());
    }

    @Transactional
    public List<BusinessEntityMemberEntity> replaceMembers(Long entityId, List<BusinessEntityMemberEntity> incoming) {
        BusinessEntityDefinitionEntity entity = get(entityId);
        assertArchitectureEditable(entity);
        List<BusinessEntityMemberEntity> existing = members.findByEntityIdOrderByOrdinalNoAscIdAsc(entityId);
        Map<String, BusinessEntityMemberEntity> existingByLogicalKey = existing.stream()
                .collect(Collectors.toMap(this::memberKey, m -> m, (first, ignored) -> first, LinkedHashMap::new));
        List<BusinessEntityMemberEntity> clean = cleanMembers(entityId, incoming == null ? List.of() : incoming);
        Set<Long> retainedIds = new HashSet<>();
        for (BusinessEntityMemberEntity member : clean) {
            BusinessEntityMemberEntity prior = existingByLogicalKey.get(memberKey(member));
            if (prior != null) {
                member.setId(prior.getId());
                retainedIds.add(prior.getId());
            }
        }
        List<BusinessEntityMemberEntity> removed = existing.stream()
                .filter(member -> !retainedIds.contains(member.getId()))
                .toList();
        if (!removed.isEmpty()) {
            members.deleteAll(removed);
            members.flush();
        }
        List<BusinessEntityMemberEntity> saved = members.saveAll(clean);
        entity.setUpdatedAt(Instant.now());
        defs.save(entity);
        audit.log(currentUsername(), "BUSINESS_ENTITY_MEMBERS_SAVE", "Saved " + saved.size() + " members for " + entity.getName());
        return saved;
    }

    @Transactional
    public BusinessEntityDetail createFromDataset(Long datasetId, FromDatasetRequest request) {
        DataSetDefinitionEntity ds = dataSetService.get(datasetId);
        String requestedName = trimToNull(request == null ? null : request.name());
        String name = requestedName != null ? requestedName : ds.getName() + " Entity";
        BusinessEntityDefinitionEntity body = new BusinessEntityDefinitionEntity();
        body.setName(name);
        body.setDescription(trimToNull(request == null ? null : request.description()));
        body.setDomain(trimToNull(request == null ? null : request.domain()));
        body.setPrimaryDatasetId(datasetId);
        body.setRootTable(ds.getDriverTable());
        body.setBusinessKeyColumns(rootKeyColumns(datasetId, ds.getDriverTable()));
        BusinessEntityDefinitionEntity saved = create(body);
        replaceMembers(saved.getId(), membersFromDataset(ds));
        return getDetail(saved.getId());
    }

    /**
     * Attach another DataScope blueprint to an existing Business Entity. A Business Entity has one
     * canonical (primary) blueprint, but any number of application blueprints; every imported member
     * retains its own dataset/data-source identity. Re-importing is idempotent and role names are made
     * unique so cross-application tables with the same physical name remain unambiguous.
     */
    @Transactional
    public DatasetImportResult importDataset(Long entityId, Long datasetId, ImportDatasetRequest request) {
        BusinessEntityDefinitionEntity entity = get(entityId);
        DataSetDefinitionEntity dataset = dataSetService.get(datasetId);
        List<BusinessEntityMemberEntity> existing = members.findByEntityIdOrderByOrdinalNoAscIdAsc(entityId);
        List<BusinessEntityMemberEntity> candidates = membersFromDataset(dataset);
        String requestedSystem = trimToNull(request == null ? null : request.systemName());
        String systemName = requestedSystem != null ? requestedSystem : dataset.getName();

        Set<String> physicalMembers = existing.stream()
                .map(this::physicalMemberKey)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> usedRoles = existing.stream()
                .map(BusinessEntityMemberEntity::getLogicalRole)
                .filter(Objects::nonNull)
                .map(BusinessEntityService::norm)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<BusinessEntityMemberEntity> imported = new ArrayList<>();
        Map<String, String> importedRoles = new LinkedHashMap<>();
        int skipped = 0;
        for (BusinessEntityMemberEntity candidate : candidates) {
            if (!physicalMembers.add(physicalMemberKey(candidate))) {
                skipped++;
                continue;
            }
            String oldRole = candidate.getLogicalRole();
            String role = uniqueRole(oldRole, systemName, usedRoles);
            importedRoles.put(norm(oldRole), role);
            candidate.setLogicalRole(role);
            candidate.setSystemName(systemName);
            imported.add(candidate);
        }
        for (BusinessEntityMemberEntity candidate : imported) {
            String parentRole = trimToNull(candidate.getJoinToRole());
            if (parentRole != null && importedRoles.containsKey(norm(parentRole))) {
                candidate.setJoinToRole(importedRoles.get(norm(parentRole)));
            }
        }

        boolean makePrimary = entity.getPrimaryDatasetId() == null
                || (request != null && Boolean.TRUE.equals(request.makePrimary()));
        if (makePrimary) {
            entity.setPrimaryDatasetId(datasetId);
            entity.setRootTable(dataset.getDriverTable());
            entity.setBusinessKeyColumns(rootKeyColumns(datasetId, dataset.getDriverTable()));
            entity.setUpdatedAt(Instant.now());
            defs.save(entity);
        }

        List<BusinessEntityMemberEntity> merged = new ArrayList<>(existing);
        merged.addAll(imported);
        replaceMembers(entityId, merged);
        audit.log(currentUsername(), "BUSINESS_ENTITY_BLUEPRINT_ATTACH",
                "entity=" + entityId + " dataset=" + datasetId + " added=" + imported.size()
                        + " skipped=" + skipped + " primary=" + makePrimary);
        return new DatasetImportResult(getDetail(entityId), datasetId, dataset.getName(), systemName,
                imported.size(), skipped);
    }

    private List<BusinessEntityMemberEntity> membersFromDataset(DataSetDefinitionEntity ds) {
        Map<String, String> pkMap = dataSetService.customPkMap(ds.getId());
        Map<String, UserDefinedRelationshipEntity> childToRel = dataSetService.listUserRels(ds.getId()).stream()
                .collect(Collectors.toMap(r -> norm(r.getChildTable()), r -> r, (a, b) -> a, LinkedHashMap::new));
        List<TableProfileEntity> profiles = dataSetService.listProfiles(ds.getId());
        List<BusinessEntityMemberEntity> out = new ArrayList<>();
        int ordinal = 0;
        for (TableProfileEntity p : profiles) {
            BusinessEntityMemberEntity m = new BusinessEntityMemberEntity();
            m.setDatasetId(ds.getId());
            m.setDataSourceId(p.getSourceDataSourceId() != null ? p.getSourceDataSourceId() : ds.getDataSourceId());
            m.setSchemaName(trimToNull(p.getSourceSchemaName()) != null ? p.getSourceSchemaName() : ds.getSchemaName());
            m.setTableName(p.getTableName());
            m.setLogicalRole(logicalRole(p.getTableName()));
            m.setTableAlias(trimToNull(p.getTargetTableName()));
            m.setKeyColumns(pkMap.get(norm(p.getTableName())));
            UserDefinedRelationshipEntity rel = childToRel.get(norm(p.getTableName()));
            if (rel != null) {
                m.setJoinToRole(logicalRole(rel.getParentTable()));
                m.setRelationshipJson(relationshipJson(rel));
            }
            m.setIncludeInSubset(p.isIncluded());
            m.setIncludeInSynthetic(p.isIncluded());
            m.setOrdinalNo(ordinal++);
            out.add(m);
        }
        return out;
    }

    private String memberKey(BusinessEntityMemberEntity member) {
        return norm(member.getLogicalRole()) + "|" + norm(member.getTableName());
    }

    private String physicalMemberKey(BusinessEntityMemberEntity member) {
        return String.valueOf(member.getDatasetId()) + "|" + String.valueOf(member.getDataSourceId()) + "|"
                + norm(member.getSchemaName()) + "|" + norm(member.getTableName());
    }

    private static String uniqueRole(String requestedRole, String systemName, Set<String> usedRoles) {
        String base = roleSlug(requestedRole);
        if (usedRoles.add(norm(base))) return base;
        String prefix = roleSlug(systemName);
        String candidate = prefix + "_" + base;
        int suffix = 2;
        while (!usedRoles.add(norm(candidate))) candidate = prefix + "_" + base + "_" + suffix++;
        return candidate;
    }

    private static String roleSlug(String value) {
        String clean = norm(value).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return clean.isBlank() ? "member" : clean;
    }

    public BusinessEntityDefinitionEntity get(Long id) {
        BusinessEntityDefinitionEntity entity = defs.findById(id)
                .orElseThrow(() -> ApiException.notFound("Business Entity not found: " + id));
        ownership.assertCanSee("business entity", id,
                entity.getOwnerUserId(), entity.getOwnerGroupId(), entity.getVisibility());
        return entity;
    }

    private BusinessEntityDefinitionEntity cleanDefinition(BusinessEntityDefinitionEntity source,
                                                          BusinessEntityDefinitionEntity target) {
        if (source == null) throw ApiException.bad("Business Entity body is required");
        String name = trimToNull(source.getName());
        if (name == null) throw ApiException.bad("Business Entity name is required");
        target.setName(name);
        target.setDescription(trimToNull(source.getDescription()));
        target.setDomain(trimToNull(source.getDomain()));
        target.setPrimaryDatasetId(source.getPrimaryDatasetId());
        if (source.getPrimaryDatasetId() != null) requireAuthorizedDataset(source.getPrimaryDatasetId());
        target.setRootTable(trimToNull(source.getRootTable()));
        target.setBusinessKeyColumns(trimToNull(source.getBusinessKeyColumns()));
        String status = trimToNull(source.getStatus());
        target.setStatus(status == null ? "ACTIVE" : status.toUpperCase(Locale.ROOT));
        return target;
    }

    private List<BusinessEntityMemberEntity> cleanMembers(Long entityId, List<BusinessEntityMemberEntity> incoming) {
        Set<String> seen = new HashSet<>();
        List<BusinessEntityMemberEntity> out = new ArrayList<>();
        int ordinal = 0;
        for (BusinessEntityMemberEntity raw : incoming) {
            if (raw == null) continue;
            String table = trimToNull(raw.getTableName());
            if (table == null) throw ApiException.bad("Member table name is required");
            String role = trimToNull(raw.getLogicalRole());
            if (role == null) role = logicalRole(table);
            String key = role.toLowerCase(Locale.ROOT) + "|" + table.toLowerCase(Locale.ROOT);
            if (!seen.add(key)) throw ApiException.bad("Duplicate member role/table: " + role + " / " + table);
            if (raw.getDatasetId() != null) requireAuthorizedDataset(raw.getDatasetId());
            DataSourceEntity memberSource = raw.getDataSourceId() == null
                    ? null : requireAuthorizedDataSource(raw.getDataSourceId());
            BusinessEntityMemberEntity m = new BusinessEntityMemberEntity();
            m.setEntityId(entityId);
            m.setSystemName(trimToNull(raw.getSystemName()));
            m.setApplicationId(trimToNull(raw.getApplicationId()));
            m.setDataSourceId(raw.getDataSourceId());
            m.setSchemaName(trimToNull(raw.getSchemaName()));
            m.setDatasetId(raw.getDatasetId());
            m.setLogicalRole(role);
            m.setTableName(table);
            m.setTableAlias(trimToNull(raw.getTableAlias()));
            m.setKeyColumns(trimToNull(raw.getKeyColumns()));
            m.setJoinToRole(trimToNull(raw.getJoinToRole()));
            m.setRelationshipJson(trimToNull(raw.getRelationshipJson()));
            m.setFieldRulesJson(trimToNull(raw.getFieldRulesJson()));
            m.setSelectionCriteriaJson(trimToNull(raw.getSelectionCriteriaJson()));
            m.setSubsetWhereClause(trimToNull(raw.getSubsetWhereClause()));
            m.setCompiledFilterExpr(trimToNull(raw.getCompiledFilterExpr()));
            m.setTraversalStrategy(normalizeTraversalStrategy(raw.getTraversalStrategy()));
            m.setTraverseParents(raw.isTraverseParents());
            m.setTraverseChildren(raw.isTraverseChildren());
            m.setIncludeInSubset(raw.isIncludeInSubset());
            m.setIncludeInSynthetic(raw.isIncludeInSynthetic());
            m.setOrdinalNo(raw.getOrdinalNo() > 0 ? raw.getOrdinalNo() : ordinal);
            if (m.getSubsetWhereClause() != null || m.getSelectionCriteriaJson() != null) {
                if (memberSource == null) throw ApiException.bad("A data source is required to validate table filters");
                filterValidator.validateMember(memberSource, m);
            }
            out.add(m);
            ordinal++;
        }
        return out;
    }

    private String rootKeyColumns(Long datasetId, String rootTable) {
        if (rootTable == null || rootTable.isBlank()) return null;
        return dataSetService.customPkMap(datasetId).get(norm(rootTable));
    }

    private static String relationshipJson(UserDefinedRelationshipEntity rel) {
        return "{\"name\":\"" + json(rel.getRelName()) + "\",\"parentTable\":\"" + json(rel.getParentTable()) +
                "\",\"parentColumns\":\"" + json(rel.getParentColumns()) + "\",\"childTable\":\"" +
                json(rel.getChildTable()) + "\",\"childColumns\":\"" + json(rel.getChildColumns()) + "\"}";
    }

    private static String logicalRole(String table) {
        String clean = trimToNull(table);
        return clean == null ? "member" : clean.toLowerCase(Locale.ROOT);
    }

    private static String applicationScope(BusinessEntityMemberEntity member) {
        String applicationId = trimToNull(member.getApplicationId());
        if (applicationId != null) return "application|" + norm(applicationId);
        return String.valueOf(member.getDataSourceId()) + "|"
                + norm(member.getSchemaName()) + "|" + norm(member.getSystemName());
    }

    private static String normalizeTraversalStrategy(String value) {
        String normalized = trimToNull(value);
        normalized = normalized == null ? "INHERIT" : normalized.toUpperCase(Locale.ROOT);
        if (!Set.of("INHERIT", "INDEPENDENT").contains(normalized)) {
            throw ApiException.bad("traversalStrategy must be INHERIT or INDEPENDENT");
        }
        return normalized;
    }

    private static void assertArchitectureEditable(BusinessEntityDefinitionEntity entity) {
        if (trimToNull(entity.getArchitectureJson()) != null && "PUBLISHED".equalsIgnoreCase(entity.getStatus())) {
            throw ApiException.conflict("Published Entity Architecture is read-only; explicitly create an edit draft first");
        }
    }

    private static String norm(String s) {
        return String.valueOf(s == null ? "" : s).trim().toLowerCase(Locale.ROOT);
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String json(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    DataSetDefinitionEntity requireAuthorizedDataset(Long datasetId) {
        return dataSetService.get(datasetId);
    }

    DataSourceEntity requireAuthorizedDataSource(Long dataSourceId) {
        DataSourceEntity source = dataSources.findById(dataSourceId)
                .orElseThrow(() -> ApiException.notFound("Data source " + dataSourceId + " not found"));
        assertDataSourceAccess(source);
        return source;
    }

    private void assertDataSourceAccess(DataSourceEntity dataSource) {
        ownership.assertCanSee("data source", dataSource.getId(), dataSource.getOwnerUserId(),
                dataSource.getOwnerGroupId(), dataSource.getVisibility());
    }

    private static String normalizeVisibility(String value) {
        String normalized = trimToNull(value);
        normalized = normalized == null ? OwnershipGuard.GROUP : normalized.toUpperCase(Locale.ROOT);
        if (!Set.of(OwnershipGuard.PRIVATE, OwnershipGuard.GROUP, OwnershipGuard.SHARED).contains(normalized)) {
            throw ApiException.bad("visibility must be PRIVATE, GROUP, or SHARED");
        }
        return normalized;
    }

    private static void assertOwnerOrAdminVisibilityChange(BusinessEntityDefinitionEntity entity) {
        AccessContext.current().ifPresent(principal -> {
            if (principal.isAdmin() || Objects.equals(principal.userId(), entity.getOwnerUserId())) return;
            throw ApiException.forbidden("Only the Business Entity owner or a platform administrator can change visibility");
        });
    }

    private static String currentUsername() {
        return AccessContext.current().map(p -> p.username()).orElse("system");
    }
}
