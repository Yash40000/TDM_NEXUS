package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EntityArchitectureServiceTest {
    private BusinessEntityDefinitionRepository definitions;
    private BusinessEntityArchitectureVersionRepository versions;
    private BusinessEntityService businessEntities;
    private BusinessEntityFilterValidator validator;
    private BusinessEntityMemberRepository memberRepository;
    private BusinessEntityReservationRepository reservationRepository;
    private AuditService audit;
    private ObjectMapper mapper;
    private EntityArchitectureService service;

    @BeforeEach
    void setUp() {
        definitions = mock(BusinessEntityDefinitionRepository.class);
        versions = mock(BusinessEntityArchitectureVersionRepository.class);
        businessEntities = mock(BusinessEntityService.class);
        validator = mock(BusinessEntityFilterValidator.class);
        memberRepository = mock(BusinessEntityMemberRepository.class);
        reservationRepository = mock(BusinessEntityReservationRepository.class);
        audit = mock(AuditService.class);
        mapper = new ObjectMapper();
        service = new EntityArchitectureService(definitions, versions, businessEntities, validator,
                memberRepository, reservationRepository, mapper, audit);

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
        when(validator.inspectTable(any(), eq("CARDS"), eq("CUSTOMER"))).thenReturn(
                new BusinessEntityFilterValidator.TableMetadata(
                        Set.of("card_row_id", "customer_id", "display_name"),
                        Map.of("card_row_id", Types.BIGINT, "customer_id", Types.BIGINT,
                                "display_name", Types.VARCHAR), List.of("card_row_id")));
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
        assertEquals("card_row_id", captured.get(1).getKeyColumns(),
                "The child row key must be its PK, even when the relationship joins on customer_id");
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
        assertEquals("GROUP", result.visibility());
        assertNotNull(result.publishedAt());
        verify(businessEntities).compileArchitectureDataScopes(42L);
        verify(versions).save(argThat(version -> version.getVersionNo() == 2
                && "PUBLISHED".equals(version.getLifecycleStatus())));
    }

    @Test
    void repairsLegacyRelationshipKeysInPlaceWithAReviewableVersion() throws Exception {
        var request = workspace();
        var entity = draftEntity(request);
        entity.setStatus("PUBLISHED"); entity.setCurrentVersionNo(4); entity.setPublishedVersionNo(4);
        when(businessEntities.get(42L)).thenReturn(entity);
        var core = new BusinessEntityMemberEntity();
        core.setId(101L); core.setEntityId(42L); core.setApplicationId("core");
        core.setDataSourceId(10L); core.setSchemaName("CORE"); core.setTableName("CUSTOMER");
        core.setKeyColumns("customer_id");
        var cards = new BusinessEntityMemberEntity();
        cards.setId(102L); cards.setEntityId(42L); cards.setApplicationId("cards");
        cards.setDataSourceId(10L); cards.setSchemaName("CARDS"); cards.setTableName("CUSTOMER");
        cards.setKeyColumns("customer_id");
        when(memberRepository.findByEntityIdOrderByOrdinalNoAscIdAsc(42L))
                .thenReturn(List.of(core, cards));
        when(validator.inspectTable(any(), eq("CORE"), eq("CUSTOMER"))).thenReturn(
                new BusinessEntityFilterValidator.TableMetadata(Set.of("customer_id", "display_name"),
                        Map.of("customer_id", Types.BIGINT, "display_name", Types.VARCHAR), List.of("customer_id")));
        when(validator.inspectTable(any(), eq("CARDS"), eq("CUSTOMER"))).thenReturn(
                new BusinessEntityFilterValidator.TableMetadata(Set.of("card_row_id", "customer_id", "display_name"),
                        Map.of("card_row_id", Types.BIGINT, "customer_id", Types.BIGINT,
                                "display_name", Types.VARCHAR), List.of("card_row_id")));

        AccessContext.callAs(principal(7, false), null, () -> {
            var preview = service.previewMemberKeyRepair(42L);
            assertTrue(preview.ready());
            assertFalse(preview.members().get(0).changed());
            assertTrue(preview.members().get(1).changed());
            assertThrows(ApiException.class, () -> service.applyMemberKeyRepair(42L, 3));
            var result = service.applyMemberKeyRepair(42L, 4);
            assertEquals("PUBLISHED", result.status());
            assertEquals(6, result.currentVersionNo());
            return null;
        });
        assertEquals(101L, core.getId());
        assertEquals(102L, cards.getId());
        assertEquals("card_row_id", cards.getKeyColumns());
        verify(memberRepository).saveAllAndFlush(anyList());
        verify(businessEntities, never()).replaceMembers(eq(42L), anyList());
    }

    @Test
    void ownerCanFreezePublicationVisibilityBeforeArchitectureCompilation() throws Exception {
        EntityArchitectureService.WorkspaceRequest request = workspace();
        BusinessEntityDefinitionEntity entity = draftEntity(request);
        entity.setOwnerUserId(7L);
        entity.setVisibility("GROUP");
        when(businessEntities.get(42L)).thenReturn(entity);

        EntityArchitectureService.WorkspaceResponse result = AccessContext.callAs(
                principal(7L, false), "owner-token",
                () -> service.publish(42L, new EntityArchitectureService.PublishRequest("private")));

        assertEquals("PRIVATE", result.visibility());
        assertEquals("PRIVATE", entity.getVisibility());
        InOrder persistedBeforeCompile = inOrder(definitions, businessEntities);
        persistedBeforeCompile.verify(definitions).save(same(entity));
        persistedBeforeCompile.verify(businessEntities).compileArchitectureDataScopes(42L);
        verify(audit).log(eq("owner-7"), eq("ENTITY_ARCHITECTURE_VISIBILITY_CHANGE"),
                contains("from=GROUP to=PRIVATE"));
    }

    @Test
    void nonOwnerCannotChangePublicationVisibilityEvenWhenEntityIsVisible() throws Exception {
        EntityArchitectureService.WorkspaceRequest request = workspace();
        BusinessEntityDefinitionEntity entity = draftEntity(request);
        entity.setOwnerUserId(7L);
        entity.setVisibility("GROUP");
        when(businessEntities.get(42L)).thenReturn(entity);

        ApiException error = assertThrows(ApiException.class, () -> AccessContext.callAs(
                principal(8L, false), "member-token",
                () -> service.publish(42L, new EntityArchitectureService.PublishRequest("SHARED"))));

        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN, error.getStatus());
        verify(businessEntities, never()).compileArchitectureDataScopes(anyLong());
        verify(audit, never()).log(anyString(), eq("ENTITY_ARCHITECTURE_VISIBILITY_CHANGE"), anyString());
    }

    @Test
    void administratorCanChangePublicationVisibilityAndInvalidScopesFailClosed() throws Exception {
        EntityArchitectureService.WorkspaceRequest request = workspace();
        BusinessEntityDefinitionEntity entity = draftEntity(request);
        entity.setOwnerUserId(7L);
        entity.setVisibility("PRIVATE");
        when(businessEntities.get(42L)).thenReturn(entity);

        EntityArchitectureService.WorkspaceResponse result = AccessContext.callAs(
                principal(99L, true), "admin-token",
                () -> service.publish(42L, new EntityArchitectureService.PublishRequest("SHARED")));
        assertEquals("SHARED", result.visibility());

        BusinessEntityDefinitionEntity second = draftEntity(request);
        second.setOwnerUserId(7L);
        second.setVisibility("GROUP");
        when(businessEntities.get(43L)).thenReturn(second);
        ApiException error = assertThrows(ApiException.class, () -> AccessContext.callAs(
                principal(7L, false), "owner-token",
                () -> service.publish(43L, new EntityArchitectureService.PublishRequest("GLOBAL"))));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, error.getStatus());
        assertTrue(error.getMessage().contains("PRIVATE, GROUP, or SHARED"));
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
        assertEquals("GROUP", result.get(0).visibility());
    }

    private BusinessEntityDefinitionEntity draftEntity(EntityArchitectureService.WorkspaceRequest request) throws Exception {
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(42L);
        entity.setName(request.name());
        entity.setStatus("DRAFT");
        entity.setCurrentVersionNo(1);
        entity.setArchitectureJson(mapper.writeValueAsString(request));
        entity.setArchitectureGraphJson(mapper.writeValueAsString(request.relationships()));
        return entity;
    }

    @Test
    void invalidGeneratorNameAndParametersFailBeforeArchitecturePersistence() {
        for (String[] settings : List.of(new String[]{"DOES_NOT_EXIST", null, null},
                new String[]{"INT_RANGE", "100", "10"},
                new String[]{"WEIGHTED", "ACTIVE:0|FAILED:0", null},
                new String[]{"IBAN", "ZZ", null})) {
            var rule = new EntityArchitectureService.FieldRule("invalid", "core", "CUSTOMER", "display_name", null,
                    "VARCHAR", null, null, null, "GENERATE", null, null, null,
                    settings[0], settings[1], settings[2], null, "MANUAL", null, null, null);
            ApiException error = assertThrows(ApiException.class, () -> service.createDraft(withRule(rule)));
            assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, error.getStatus());
            assertTrue(error.getMessage().contains("CUSTOMER.display_name"));
        }
        verify(businessEntities, never()).create(any());
        verify(versions, never()).save(any());
    }

    @Test
    void invalidMaskParametersFailBeforeArchitecturePersistence() {
        var rule = new EntityArchitectureService.FieldRule("invalid", "core", "CUSTOMER", "display_name", null,
                "VARCHAR", null, null, null, "MASK", "NUMERIC_BUCKET", "0", null,
                null, null, null, null, "MANUAL", null, null, null);
        ApiException error = assertThrows(ApiException.class, () -> service.createDraft(withRule(rule)));
        assertTrue(error.getMessage().contains("CUSTOMER.display_name"));
        assertTrue(error.getMessage().contains("positive"));
        verify(businessEntities, never()).create(any());
    }

    @Test
    void inactiveRetainedSettingsDoNotBlockPassthrough() {
        var rule = new EntityArchitectureService.FieldRule("retained", "core", "CUSTOMER", "display_name", null,
                "VARCHAR", null, null, null, "PASSTHROUGH", "NUMERIC_BUCKET", "0", null,
                "OLD_GENERATOR", null, null, null, "MANUAL", null, null, null);
        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
        entity.setId(77L);
        entity.setStatus("DRAFT");
        when(businessEntities.create(any())).thenReturn(entity);
        assertEquals("PASSTHROUGH", service.createDraft(withRule(rule)).fieldRules().get(0).executionAction());
    }

    private static EntityArchitectureService.WorkspaceRequest withRule(EntityArchitectureService.FieldRule rule) {
        var original = workspace();
        return new EntityArchitectureService.WorkspaceRequest(original.name(), original.description(), original.domain(),
                original.root(), original.applications(), original.relationships(), List.of(rule), original.tablePlans(),
                original.layout(), original.expandedTableIds(), original.planMode(), original.changeReason());
    }

    private static AccessPrincipal principal(long userId, boolean admin) {
        return new AccessPrincipal(userId, "owner-" + userId, "Owner " + userId,
                Set.of("TDM_ARCHITECT"), admin ? Set.of("admin.all") : Set.of("datascope.manage"));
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
