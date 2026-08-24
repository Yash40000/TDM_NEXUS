package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EntityArchitectureServiceTest {
    private BusinessEntityDefinitionRepository definitions;
    private BusinessEntityArchitectureVersionRepository versions;
    private BusinessEntityService businessEntities;
    private BusinessEntityFilterValidator validator;
    private AuditService audit;
    private ObjectMapper mapper;
    private EntityArchitectureService service;

    @BeforeEach
    void setUp() {
        definitions = mock(BusinessEntityDefinitionRepository.class);
        versions = mock(BusinessEntityArchitectureVersionRepository.class);
        businessEntities = mock(BusinessEntityService.class);
        validator = mock(BusinessEntityFilterValidator.class);
        audit = mock(AuditService.class);
        mapper = new ObjectMapper();
        service = new EntityArchitectureService(definitions, versions, businessEntities, validator, mapper, audit);

        DataSourceEntity source = new DataSourceEntity();
        source.setId(10L);
        source.setName("shared-source");
        when(businessEntities.requireAuthorizedDataSource(10L)).thenReturn(source);
        when(validator.inspectTable(any(), anyString(), anyString())).thenReturn(
                new BusinessEntityFilterValidator.TableMetadata(
                        java.util.Set.of("customer_id", "display_name"),
                        Map.of("customer_id", Types.BIGINT, "display_name", Types.VARCHAR)));
        when(definitions.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(versions.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(businessEntities.replaceMembers(anyLong(), anyList())).thenAnswer(invocation -> invocation.getArgument(1));
    }

    @Test
    void persistsDuplicateLabelsAndSameDatasourceAcrossSchemasAsDistinctApplications() {
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(42L);
        entity.setName("Customer ecosystem");
        entity.setStatus("DRAFT");
        when(businessEntities.create(any())).thenReturn(entity);
        List<BusinessEntityMemberEntity> captured = new ArrayList<>();
        when(businessEntities.replaceMembers(eq(42L), anyList())).thenAnswer(invocation -> {
            captured.addAll(invocation.getArgument(1));
            return invocation.getArgument(1);
        });

        EntityArchitectureService.WorkspaceResponse result = service.createDraft(workspace());

        assertEquals("DRAFT", result.status());
        assertEquals(1, result.currentVersionNo());
        assertEquals("MIXED", result.planMode());
        assertEquals(List.of("core", "cards"), captured.stream().map(BusinessEntityMemberEntity::getApplicationId).toList());
        assertEquals(List.of("CORE", "CARDS"), captured.stream().map(BusinessEntityMemberEntity::getSchemaName).toList());
        assertTrue(entity.getArchitectureJson().contains("\"executionAction\":\"MASK\""));
        assertTrue(entity.getArchitectureGraphJson().contains("cross-customer"));
        verify(versions).save(argThat(version -> version.getVersionNo() == 1
                && "DRAFT".equals(version.getLifecycleStatus())));
    }

    @Test
    void rejectsRelationshipColumnThatDoesNotExistBeforePersistence() {
        EntityArchitectureService.WorkspaceRequest valid = workspace();
        EntityArchitectureService.Relationship invalid = new EntityArchitectureService.Relationship(
                "broken", "core", "CUSTOMER", "missing_column", "cards", "CUSTOMER", "customer_id",
                "PARENT_CHILD", "ENTITY_ARCHITECTURE", "TOOL", true, true, true);
        EntityArchitectureService.WorkspaceRequest request = new EntityArchitectureService.WorkspaceRequest(
                valid.name(), valid.description(), valid.domain(), valid.root(), valid.applications(), List.of(invalid),
                valid.fieldRules(), valid.tablePlans(), valid.layout(), valid.expandedTableIds(), valid.planMode(), null);

        RuntimeException error = assertThrows(RuntimeException.class, () -> service.createDraft(request));

        assertTrue(error.getMessage().contains("does not exist"));
        verify(businessEntities, never()).create(any());
        verify(versions, never()).save(any());
    }

    @Test
    void publishCreatesImmutablePublishedVersionAndLocksWorkspace() throws Exception {
        EntityArchitectureService.WorkspaceRequest request = workspace();
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(42L);
        entity.setName(request.name());
        entity.setStatus("DRAFT");
        entity.setCurrentVersionNo(1);
        entity.setArchitectureJson(mapper.writeValueAsString(request));
        entity.setArchitectureGraphJson(mapper.writeValueAsString(request.relationships()));
        when(businessEntities.get(42L)).thenReturn(entity);

        EntityArchitectureService.WorkspaceResponse result = service.publish(42L);

        assertEquals("PUBLISHED", result.status());
        assertEquals(2, result.currentVersionNo());
        assertEquals(2, result.publishedVersionNo());
        assertNotNull(result.publishedAt());
        verify(businessEntities).compileArchitectureDataScopes(42L);
        verify(versions).save(argThat(version -> version.getVersionNo() == 2
                && "PUBLISHED".equals(version.getLifecycleStatus())));
    }

    @Test
    void governedLookupIsValidatedDuringConfigurationAndInfersMaskMode() {
        EntityArchitectureService.WorkspaceRequest valid = workspace();
        EntityArchitectureService.FieldRule lookup = new EntityArchitectureService.FieldRule(
                "core-status", "core", "CUSTOMER", "display_name", null,
                "VARCHAR", null, "STATUS", "APPROVED", "LOOKUP", "DIRECT_LOOKUP",
                "ACTIVE=>TEST_ACTIVE|INACTIVE=>TEST_INACTIVE", "NOT_FOUND=REDACT",
                null, null, null, 1.0, "MANUAL", "status-domain", "PARENT", null);
        EntityArchitectureService.WorkspaceRequest request = new EntityArchitectureService.WorkspaceRequest(
                valid.name(), valid.description(), valid.domain(), valid.root(), valid.applications(), valid.relationships(),
                List.of(lookup), valid.tablePlans(), valid.layout(), valid.expandedTableIds(), null, null);
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(77L);
        entity.setName(request.name());
        entity.setStatus("DRAFT");
        when(businessEntities.create(any())).thenReturn(entity);

        EntityArchitectureService.WorkspaceResponse result = service.createDraft(request);

        assertEquals("MASK", result.planMode());
    }

    @Test
    void rejectsIncompleteLookupBeforePersistence() {
        EntityArchitectureService.WorkspaceRequest valid = workspace();
        EntityArchitectureService.FieldRule invalidLookup = new EntityArchitectureService.FieldRule(
                "core-status", "core", "CUSTOMER", "display_name", null,
                "VARCHAR", null, "STATUS", "APPROVED", "LOOKUP", "DIRECT_LOOKUP",
                null, null, null, null, null, 1.0, "MANUAL", "status-domain", "PARENT", null);
        EntityArchitectureService.WorkspaceRequest request = new EntityArchitectureService.WorkspaceRequest(
                valid.name(), valid.description(), valid.domain(), valid.root(), valid.applications(), valid.relationships(),
                List.of(invalidLookup), valid.tablePlans(), valid.layout(), valid.expandedTableIds(), null, null);

        RuntimeException error = assertThrows(RuntimeException.class, () -> service.createDraft(request));

        assertTrue(error.getMessage().contains("parameter 1"));
        verify(businessEntities, never()).create(any());
    }

    @Test
    void listsOnlyVisibleArchitectureWorkspacesWithBrowseMetadata() throws Exception {
        EntityArchitectureService.WorkspaceRequest request = workspace();
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(42L);
        entity.setName(request.name());
        entity.setStatus("PUBLISHED");
        entity.setCurrentVersionNo(4);
        entity.setPublishedVersionNo(3);
        entity.setUpdatedAt(Instant.parse("2026-08-21T12:00:00Z"));
        entity.setArchitectureJson(mapper.writeValueAsString(request));
        when(businessEntities.list()).thenReturn(List.of(new BusinessEntityService.BusinessEntitySummary(
                42L, request.name(), request.description(), request.domain(), "owner", null, null,
                "CUSTOMER", "customer_id", "PUBLISHED", 2, 1,
                Instant.parse("2026-08-21T12:00:00Z"))));
        when(definitions.findById(42L)).thenReturn(java.util.Optional.of(entity));

        List<EntityArchitectureService.ArchitectureSummary> result = service.listArchitectures();

        assertEquals(1, result.size());
        assertEquals(2, result.get(0).applicationCount());
        assertEquals(2, result.get(0).tableCount());
        assertEquals(4, result.get(0).currentVersionNo());
        assertEquals(3, result.get(0).publishedVersionNo());
    }

    private static EntityArchitectureService.WorkspaceRequest workspace() {
        List<EntityArchitectureService.ApplicationSlice> applications = List.of(
                new EntityArchitectureService.ApplicationSlice("core", "Banking", 10L, "shared-source", "CORE", List.of("CUSTOMER")),
                new EntityArchitectureService.ApplicationSlice("cards", "Banking", 10L, "shared-source", "CARDS", List.of("CUSTOMER")));
        EntityArchitectureService.Relationship relationship = new EntityArchitectureService.Relationship(
                "cross-customer", "core", "CUSTOMER", "customer_id", "cards", "CUSTOMER", "customer_id",
                "SAME_AS", "ENTITY_ARCHITECTURE", "TOOL", true, true, true);
        List<EntityArchitectureService.FieldRule> rules = List.of(
                new EntityArchitectureService.FieldRule("core-name", "core", "CUSTOMER", "display_name", null,
                        "VARCHAR", null, "NAME", "APPROVED", "MASK", "FORMAT_PRESERVE", null, null,
                        null, null, null, 0.98, "DISCOVERY", "customer-name", "PARENT", null),
                new EntityArchitectureService.FieldRule("cards-id", "cards", "CUSTOMER", "customer_id", null,
                        "BIGINT", null, null, null, "PASSTHROUGH", null, null, null,
                        null, null, null, null, "MANUAL", "customer-id", "PEER", null));
        return new EntityArchitectureService.WorkspaceRequest("Customer ecosystem", "Cross-schema entity", "Banking",
                new EntityArchitectureService.RootAnchor("core", "CUSTOMER", "customer_id"), applications,
                List.of(relationship), rules, List.of(), JsonNodeFactory.instance.objectNode(),
                List.of("core|CUSTOMER"), "MIXED", "Initial draft");
    }
}
