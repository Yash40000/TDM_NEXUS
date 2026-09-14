package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.requirement.RequirementAnalysisEngine;
import io.forgetdm.ai.requirement.RequirementAnalysisRepository;
import io.forgetdm.ai.requirement.RequirementAnalysisService;
import io.forgetdm.ai.requirement.RequirementContracts;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessControlService;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.net.InetAddress;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementConnectorServiceTest {

    @Test
    void normalizedPreviewIsOwnerBoundSingleUseAndBatchImportIsAtomicAndUnverified() {
        Context context = context();
        var preview = AccessContext.callAs(user(), null,
                () -> context.connectors().previewNormalized(normalized("REQ-1", "REQ-2")));
        assertEquals("API_UNVERIFIED", preview.verification().status());
        assertEquals(2, preview.items().size());
        assertNotEquals(preview.previewToken(), RequirementAnalysisEngine.sha256(preview.previewToken()));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_connector_previews where token_hash=?",
                Integer.class, preview.previewToken()));

        var selections = preview.items().stream().map(item -> new RequirementConnectorContracts.ImportSelection(
                item.externalId(), item.sourceRevision(), item.contentHash())).toList();
        var request = new RequirementConnectorContracts.ImportRequest(preview.previewToken(), selections);
        assertThrows(ApiException.class, () -> AccessContext.callAs(outsider(), null,
                () -> context.connectors().importPreview(request)));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_requests", Integer.class));

        List<RequirementContracts.Detail> imported = AccessContext.callAs(user(), null,
                () -> context.connectors().importPreview(request));
        assertEquals(2, imported.size());
        assertTrue(imported.stream().allMatch(detail -> "API_UNVERIFIED".equals(
                detail.source().verificationStatus())));
        assertEquals(2, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_source_snapshots", Integer.class));
        assertThrows(ApiException.class, () -> AccessContext.callAs(user(), null,
                () -> context.connectors().importPreview(request)), "preview tokens are single-use");

        var stalePreview = AccessContext.callAs(user(), null,
                () -> context.connectors().previewNormalized(normalized("REQ-3", "REQ-4")));
        int before = context.jdbc().queryForObject("select count(*) from forge_ai_requirement_requests", Integer.class);
        List<RequirementConnectorContracts.ImportSelection> stale = List.of(
                selection(stalePreview.items().get(0)),
                new RequirementConnectorContracts.ImportSelection(stalePreview.items().get(1).externalId(),
                        stalePreview.items().get(1).sourceRevision(), "f".repeat(64)));
        assertThrows(ApiException.class, () -> AccessContext.callAs(user(), null,
                () -> context.connectors().importPreview(
                        new RequirementConnectorContracts.ImportRequest(stalePreview.previewToken(), stale))));
        assertEquals(before, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_requests", Integer.class),
                "a stale selection must roll back the entire batch");
    }

    @Test
    void crossOwnerConnectorDenialOccursBeforeCredentialResolutionOrNetwork() throws Exception {
        Context context = context();
        RequirementConnectorProperties.ProviderPolicy policy = jiraPolicy();
        when(context.endpoints().providerPolicy("JIRA_CLOUD")).thenReturn(policy);
        when(context.endpoints().requireAllowlistedBaseNoNetwork("JIRA_CLOUD", "https://jira.example.com"))
                .thenReturn(policy);
        when(context.endpoints().approveBase(eq("JIRA_CLOUD"), anyString())).thenReturn(
                new RequirementConnectorEndpointPolicy.ApprovedEndpoint(URI.create("https://jira.example.com"),
                        "jira.example.com", new InetAddress[]{InetAddress.getByName("8.8.8.8")}));
        when(context.credentials().configured("JIRA_READ", "JIRA_CLOUD")).thenReturn(true);
        long connectorId = AccessContext.callAs(manager(), null, () -> context.connectors().create(
                new RequirementConnectorContracts.ConfigInput(null, "Jira Retail", "JIRA_CLOUD",
                        "https://jira.example.com", List.of("RET"), List.of("Story"), Map.of(),
                        "BEARER", null, "JIRA_READ")).id());
        clearInvocations(context.endpoints(), context.credentials(), context.adapter());

        assertThrows(ApiException.class, () -> AccessContext.callAs(outsider(), null,
                () -> context.connectors().preview(connectorId,
                        new RequirementConnectorContracts.PreviewRequest(
                                new RequirementConnectorContracts.Selector("RET", "RET-1", null, null, 1)))));
        verify(context.endpoints(), never()).approveBase(anyString(), anyString());
        verify(context.credentials(), never()).resolve(anyString(), anyString());
        verify(context.adapter(), never()).fetch(any(), any(), any(), any(), any());
    }

    @Test
    void humanClarificationDowngradesVerifiedConnectorSnapshotAndReintroducesUnverifiedBlocker() {
        Context context = context();
        RequirementContracts.Analysis analysis = emptyAnalysis();
        when(context.engine().analyze(anyString(), anyString(), any(), any(), eq(true),
                eq(false), eq("API")))
                .thenReturn(new RequirementAnalysisEngine.Result(analysis, null, null, false));
        when(context.engine().readyForReview(any())).thenReturn(false);
        String content = "Provider-verified Customer story with enough immutable source content.";
        RequirementContracts.Detail imported = AccessContext.callAs(user(), null,
                () -> context.requirements().createConnectedSnapshot(new RequirementAnalysisService.ConnectedSnapshot(
                        "JIRA_CLOUD", "RET", "RET-1", "provider-rev-9", "Customer story", content,
                        RequirementAnalysisEngine.sha256(content), "API_VERIFIED", null,
                        OwnershipGuard.PRIVATE)));
        assertEquals("API_VERIFIED", imported.source().verificationStatus());

        RequirementContracts.Detail clarified = AccessContext.callAs(user(), null,
                () -> context.requirements().clarify(imported.id(), new RequirementContracts.ClarificationRequest(
                        1, List.of(), content + " Human amendment.", "human-rev-2", null, null)));
        assertEquals("API_UNVERIFIED", clarified.source().verificationStatus());
        verify(context.engine()).analyze(anyString(), anyString(), any(), any(), eq(true),
                eq(false), eq("API"));
    }

    @Test
    void previewQuotaIsHardBoundedPerOwnerAndConsumedSlotsAreReclaimed() {
        Context context = context();
        var consumed = AccessContext.callAs(user(), null,
                () -> context.connectors().previewNormalized(normalized("Q-CONSUMED")));
        AccessContext.callAs(user(), null, () -> context.connectors().importPreview(
                new RequirementConnectorContracts.ImportRequest(consumed.previewToken(),
                        List.of(selection(consumed.items().get(0))))));
        for (int index = 0; index < 20; index++) {
            int id = index;
            AccessContext.callAs(user(), null,
                    () -> context.connectors().previewNormalized(normalized("Q-" + id)));
        }
        assertThrows(ApiException.class, () -> AccessContext.callAs(user(), null,
                () -> context.connectors().previewNormalized(normalized("Q-OVER"))));
        assertEquals(20, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_connector_previews where owner_user_id=1", Integer.class));
    }

    @Test
    void nullNormalizedItemIsRejectedWithoutPreviewOrLease() {
        Context context = context();
        assertThrows(ApiException.class, () -> AccessContext.callAs(user(), null,
                () -> context.connectors().previewNormalized(
                        new RequirementConnectorContracts.NormalizedImportPreviewRequest(
                                java.util.Collections.singletonList(null)))));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_connector_previews", Integer.class));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_connector_preview_leases", Integer.class));
    }

    @Test
    void groupConnectorRequiresCurrentMembershipAndMultiGroupCreationFallsBackToPrivate() throws Exception {
        Context context = context();
        configureJira(context);
        long groupConnector = AccessContext.callAs(manager(), null, () -> context.connectors().create(
                jiraInput()).id());
        assertEquals("GROUP", context.jdbc().queryForObject(
                "select visibility from forge_ai_requirement_connector_configs where id=?",
                String.class, groupConnector));
        clearInvocations(context.endpoints(), context.credentials(), context.adapter());
        assertTrue(AccessContext.callAs(sameUserAfterGroupRemoval(), null,
                () -> context.connectors().list()).isEmpty());
        assertThrows(ApiException.class, () -> AccessContext.callAs(sameUserAfterGroupRemoval(), null,
                () -> context.connectors().preview(groupConnector,
                        new RequirementConnectorContracts.PreviewRequest(
                                new RequirementConnectorContracts.Selector("RET", "RET-1", null, "Story", 1)))));
        verify(context.endpoints(), never()).approveBase(anyString(), anyString());
        verify(context.credentials(), never()).resolve(anyString(), anyString());

        long privateConnector = AccessContext.callAs(multiGroupManager(), null, () -> context.connectors().create(
                jiraInput()).id());
        assertEquals("PRIVATE", context.jdbc().queryForObject(
                "select visibility from forge_ai_requirement_connector_configs where id=?",
                String.class, privateConnector));
    }

    @Test
    void remoteImportInheritsConnectorGroupScope() throws Exception {
        Context context = context();
        configureJira(context);
        long connectorId = AccessContext.callAs(manager(), null,
                () -> context.connectors().create(jiraInput()).id());
        when(context.credentials().resolve("JIRA_READ", "JIRA_CLOUD")).thenReturn("secret");
        when(context.adapter().fetch(any(), any(), any(), any(), any())).thenReturn(
                new RequirementConnectorAdapter.FetchResult(List.of(
                        new RequirementConnectorAdapter.FetchedItem("RET", "RET-1", null, "Story",
                                "Customer story", "Create customer data for representative testing.",
                                List.of("Valid customer accepted"), "9", "Ready", Instant.now(),
                                "a".repeat(64))), 1, false, List.of()));
        var preview = AccessContext.callAs(manager(), null, () -> context.connectors().preview(connectorId,
                new RequirementConnectorContracts.PreviewRequest(
                        new RequirementConnectorContracts.Selector("RET", "RET-1", null, "Story", 1))));
        AccessContext.callAs(manager(), null, () -> context.connectors().importPreview(
                new RequirementConnectorContracts.ImportRequest(preview.previewToken(),
                        List.of(selection(preview.items().get(0))))));
        assertEquals("GROUP:10", context.jdbc().queryForObject(
                "select visibility || ':' || owner_group_id from forge_ai_requirement_requests",
                String.class));
    }

    @Test
    void deploymentPolicyRevocationBlocksImportOfExistingVerifiedPreview() throws Exception {
        Context context = context();
        configureJira(context);
        long connectorId = AccessContext.callAs(manager(), null,
                () -> context.connectors().create(jiraInput()).id());
        when(context.credentials().resolve("JIRA_READ", "JIRA_CLOUD")).thenReturn("secret");
        when(context.adapter().fetch(any(), any(), any(), any(), any())).thenReturn(
                new RequirementConnectorAdapter.FetchResult(List.of(
                        new RequirementConnectorAdapter.FetchedItem("RET", "RET-2", null, "Story",
                                "Customer story", "Create customer data for representative testing.",
                                List.of(), "10", "Ready", Instant.now(), "b".repeat(64))),
                        1, false, List.of()));
        var preview = AccessContext.callAs(manager(), null, () -> context.connectors().preview(connectorId,
                new RequirementConnectorContracts.PreviewRequest(
                        new RequirementConnectorContracts.Selector("RET", "RET-2", null, "Story", 1))));
        when(context.endpoints().requireAllowlistedBaseNoNetwork("JIRA_CLOUD", "https://jira.example.com"))
                .thenThrow(ApiException.conflict("revoked"));
        assertThrows(ApiException.class, () -> AccessContext.callAs(manager(), null,
                () -> context.connectors().importPreview(new RequirementConnectorContracts.ImportRequest(
                        preview.previewToken(), List.of(selection(preview.items().get(0)))))));
        assertEquals(0, context.jdbc().queryForObject(
                "select count(*) from forge_ai_requirement_requests", Integer.class));
    }

    private static Context context() {
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_connectors_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.update("insert into forge_users(id) values (1),(2),(3)");
        jdbc.update("insert into forge_groups(id) values (10),(20)");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V99__agent_requirement_studio.sql"),
                new ClassPathResource("db/migration/V100__agent_requirement_connectors.sql"),
                new ClassPathResource("db/migration/V101__requirement_hosted_ai_evidence.sql")).execute(source);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        AuditService audit = mock(AuditService.class);
        OwnershipGuard ownership = new OwnershipGuard(audit);
        RequirementAnalysisEngine engine = mock(RequirementAnalysisEngine.class);
        RequirementAnalysisRepository analysisRepository = new RequirementAnalysisRepository(jdbc, json);
        DataSourceTransactionManager tx = new DataSourceTransactionManager(source);
        RequirementAnalysisService requirements = new RequirementAnalysisService(analysisRepository, engine,
                ownership, audit, json, tx);
        RequirementConnectorRepository connectorRepository = new RequirementConnectorRepository(jdbc, json);
        RequirementConnectorAdapter adapter = mock(RequirementConnectorAdapter.class);
        when(adapter.provider()).thenReturn("JIRA_CLOUD");
        RequirementConnectorRegistry registry = new RequirementConnectorRegistry(List.of(adapter));
        RequirementConnectorEndpointPolicy endpoints = mock(RequirementConnectorEndpointPolicy.class);
        RequirementConnectorCredentialResolver credentials = mock(RequirementConnectorCredentialResolver.class);
        RequirementConnectorProperties properties = new RequirementConnectorProperties();
        properties.setMaxItems(20); properties.setMaxPages(5); properties.setMaxItemChars(50_000);
        properties.setProviders(Map.of("JIRA_CLOUD", jiraPolicy()));
        RequirementConnectorService connectors = new RequirementConnectorService(connectorRepository, registry,
                endpoints, credentials, properties, requirements, ownership, audit, json, tx);
        return new Context(jdbc, connectors, requirements, engine, adapter, endpoints, credentials);
    }

    private static RequirementConnectorProperties.ProviderPolicy jiraPolicy() {
        RequirementConnectorProperties.ProviderPolicy value = new RequirementConnectorProperties.ProviderPolicy();
        value.setEnabled(true); value.setAllowedBaseUrls(List.of("https://jira.example.com"));
        value.setAllowedProjects(List.of("RET")); value.setAllowedItemTypes(List.of("Story"));
        return value;
    }

    private static void configureJira(Context context) throws Exception {
        RequirementConnectorProperties.ProviderPolicy policy = jiraPolicy();
        when(context.endpoints().providerPolicy("JIRA_CLOUD")).thenReturn(policy);
        when(context.endpoints().requireAllowlistedBaseNoNetwork("JIRA_CLOUD", "https://jira.example.com"))
                .thenReturn(policy);
        when(context.endpoints().approveBase(eq("JIRA_CLOUD"), anyString())).thenReturn(
                new RequirementConnectorEndpointPolicy.ApprovedEndpoint(URI.create("https://jira.example.com"),
                        "jira.example.com", new InetAddress[]{InetAddress.getByName("8.8.8.8")}));
        when(context.credentials().configured("JIRA_READ", "JIRA_CLOUD")).thenReturn(true);
    }

    private static RequirementConnectorContracts.ConfigInput jiraInput() {
        return new RequirementConnectorContracts.ConfigInput(null, "Jira Retail", "JIRA_CLOUD",
                "https://jira.example.com", List.of("RET"), List.of("Story"), Map.of(),
                "BEARER", null, "JIRA_READ");
    }

    private static RequirementConnectorContracts.NormalizedImportPreviewRequest normalized(String... ids) {
        List<RequirementConnectorContracts.NormalizedImportItem> items = java.util.Arrays.stream(ids)
                .map(id -> new RequirementConnectorContracts.NormalizedImportItem("Retail", id, "Story",
                        "Customer requirement " + id, "Create representative Customer data\r\nfor testing.",
                        List.of("Valid Customer is accepted"), "revision-" + id, "Ready",
                        Instant.parse("2026-08-23T12:00:00Z"))).toList();
        return new RequirementConnectorContracts.NormalizedImportPreviewRequest(items);
    }

    private static RequirementConnectorContracts.ImportSelection selection(
            RequirementConnectorContracts.NormalizedRequirement item) {
        return new RequirementConnectorContracts.ImportSelection(
                item.externalId(), item.sourceRevision(), item.contentHash());
    }

    private static RequirementContracts.Analysis emptyAnalysis() {
        var manifest = new RequirementContracts.Manifest("Needs review", List.of(), null, null, null,
                null, null, null, null, List.of(), List.of("Unverified source"));
        return new RequirementContracts.Analysis(List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), manifest, List.of(), RequirementContracts.SCHEMA_VERSION,
                RequirementContracts.COMPILER_VERSION, Instant.now());
    }

    private static AccessPrincipal user() { return principal(1L, "user", Set.of("assistant.use"), 10L); }
    private static AccessPrincipal manager() {
        return principal(1L, "manager", Set.of("assistant.use", "assistant.manage"), 10L);
    }
    private static AccessPrincipal outsider() { return principal(2L, "outsider", Set.of("assistant.use"), 20L); }
    private static AccessPrincipal sameUserAfterGroupRemoval() {
        return principal(1L, "manager", Set.of("assistant.use", "assistant.manage"), 20L);
    }
    private static AccessPrincipal multiGroupManager() {
        return new AccessPrincipal(1L, "manager", "manager", Set.of(),
                Set.of("assistant.use", "assistant.manage"), List.of(
                new AccessControlService.GroupLite(10L, "group-10"),
                new AccessControlService.GroupLite(20L, "group-20")));
    }
    private static AccessPrincipal principal(long id, String name, Set<String> permissions, long groupId) {
        return new AccessPrincipal(id, name, name, Set.of(), permissions,
                List.of(new AccessControlService.GroupLite(groupId, "group-" + groupId)));
    }

    private record Context(JdbcTemplate jdbc, RequirementConnectorService connectors,
                           RequirementAnalysisService requirements, RequirementAnalysisEngine engine,
                           RequirementConnectorAdapter adapter,
                           RequirementConnectorEndpointPolicy endpoints,
                           RequirementConnectorCredentialResolver credentials) {}
}
