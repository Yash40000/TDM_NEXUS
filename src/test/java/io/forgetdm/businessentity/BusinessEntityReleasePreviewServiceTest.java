package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.vault.MaskingSecretResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessEntityReleasePreviewServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final String url = "jdbc:h2:mem:release_preview_" + System.nanoTime()
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    private BusinessEntityEnterpriseService enterprise;
    private DataSourceService dataSources;
    private ConnectionFactory connections;
    private AuditService audit;
    private MaskingSecretResolver secrets;
    private BusinessEntityReleasePreviewService service;
    private DataSourceEntity target;

    @BeforeEach
    void setUp() throws Exception {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA \"TGT_A\"");
            statement.execute("CREATE SCHEMA \"TGT_B\"");
            statement.execute("""
                    CREATE TABLE "TGT_A"."CUSTOMER_COPY" (
                        "CUSTOMER_ID" BIGINT PRIMARY KEY,
                        "EMAIL" VARCHAR(160),
                        "SSN" VARCHAR(20),
                        "SECRET_NOTE" VARCHAR(80))
                    """);
            statement.execute("""
                    INSERT INTO "TGT_A"."CUSTOMER_COPY" VALUES
                        (2, 'second@example.test', '222-22-2222', 'never-two'),
                        (1, 'first@example.test', '111-11-1111', 'never-one')
                    """);
            statement.execute("""
                    CREATE TABLE "TGT_B"."CARD_CUSTOMER" (
                        "CUSTOMER_ID" BIGINT PRIMARY KEY,
                        "CARD_STATUS" VARCHAR(20))
                    """);
            statement.execute("INSERT INTO \"TGT_B\".\"CARD_CUSTOMER\" VALUES (1, 'first@example.test')");
        }

        enterprise = mock(BusinessEntityEnterpriseService.class);
        dataSources = mock(DataSourceService.class);
        connections = new ConnectionFactory();
        audit = mock(AuditService.class);
        secrets = mock(MaskingSecretResolver.class);
        when(secrets.resolve()).thenReturn(new MaskingSecretResolver.Resolved(
                "release-preview-test-secret", MaskingSecretResolver.Source.LOCAL, "test"));

        target = new DataSourceEntity();
        target.setId(7L);
        target.setName("Shared target");
        target.setKind("H2");
        target.setRole("BOTH");
        target.setJdbcUrl(url);
        target.setUsername("sa");
        target.setPassword("");
        when(dataSources.getTargetCapable(7L)).thenReturn(target);
        service = new BusinessEntityReleasePreviewService(enterprise, dataSources, connections, secrets, audit);
    }

    @AfterEach
    void closePools() {
        connections.destroy();
    }

    @Test
    void readsOnlyFrozenMappedTargetRowsInPkOrderAndProtectsPii() throws Exception {
        when(enterprise.executionPlan(42L)).thenReturn(Map.of(
                "id", 42L,
                "name", "Customer release",
                "planJson", frozenPlan()));
        when(enterprise.executionStatus(42L)).thenReturn(Map.of(
                "status", "COMPLETED",
                "operationalStatus", "COMPLETED",
                "applications", List.of(application("core", "TGT_A", "customers", "CUSTOMER_COPY"))));
        metadata("TGT_A", "CUSTOMER_COPY", List.of(
                column("CUSTOMER_ID", "BIGINT", Types.BIGINT, 1),
                column("EMAIL", "VARCHAR", Types.VARCHAR, 2),
                column("SSN", "VARCHAR", Types.VARCHAR, 3),
                column("SECRET_NOTE", "VARCHAR", Types.VARCHAR, 4)));

        Map<String, Object> result = service.samples(42L, 999);

        assertEquals(20, result.get("limit")); // caller input is clamped, never used as SQL text
        assertEquals("TARGET_ONLY", result.get("source"));
        Map<String, Object> application = maps(result.get("applications")).get(0);
        assertEquals("TGT_A", application.get("targetSchema"));
        assertEquals("RELEASE_ISOLATED", application.get("evidenceScope"));
        Map<String, Object> table = maps(application.get("tables")).get(0);
        assertEquals("customers", table.get("sourceTable"));
        assertEquals("CUSTOMER_COPY", table.get("targetTable"));
        assertEquals("READY", table.get("status"));

        List<Map<String, Object>> columns = maps(table.get("columns"));
        assertEquals(List.of("CUSTOMER_ID", "EMAIL", "SSN"),
                columns.stream().map(column -> String.valueOf(column.get("name"))).toList());
        assertFalse(columns.stream().anyMatch(column -> "SECRET_NOTE".equals(column.get("name"))));

        List<Map<String, Object>> rows = maps(table.get("rows"));
        assertEquals(2, rows.size());
        Map<String, Object> firstId = map(rows.get(0).get("CUSTOMER_ID"));
        assertEquals("1", firstId.get("displayValue")); // deterministic physical-PK order
        assertNotNull(firstId.get("correlationToken"));
        Map<String, Object> protectedEmail = map(rows.get(0).get("EMAIL"));
        assertEquals("PROTECTED", protectedEmail.get("state"));
        assertEquals("first@example.test", protectedEmail.get("displayValue"));
        assertNotNull(protectedEmail.get("correlationToken"));
        Map<String, Object> redactedSsn = map(rows.get(0).get("SSN"));
        assertEquals("REDACTED", redactedSsn.get("state"));
        assertFalse(redactedSsn.containsKey("displayValue"));
        assertNotNull(redactedSsn.get("correlationToken"));
        assertEquals("MIXED", columns.stream().filter(column -> "SSN".equals(column.get("name")))
                .findFirst().orElseThrow().get("action"));

        String serialized = JSON.writeValueAsString(result);
        assertFalse(serialized.contains("111-11-1111"));
        assertFalse(serialized.contains("never-one"));
        verify(audit).record(any(), eq("BUSINESS_ENTITY_RELEASE_SAMPLE_VIEWED"), any(), any(),
                eq("42"), any(), eq("SUCCESS"), any(),
                org.mockito.ArgumentMatchers.argThat(metadata -> !metadata.contains("example.test")
                        && !metadata.contains("111-11-1111")));
    }

    @Test
    void keepsTheSameTargetConnectionSeparatedByFrozenSchema() {
        String plan = """
                {"architectureConfigured":true,"operationType":"SYNTHETIC","relationships":[
                   {"id":"customer-link","parentSliceId":"core","parentTable":"customers","parentColumn":"CUSTOMER_ID",
                    "childSliceId":"cards","childTable":"card_customer","childColumn":"CUSTOMER_ID","enabled":true}],
                 "fieldRules":[
                   {"sliceId":"core","table":"customers","column":"CUSTOMER_ID","executionAction":"GENERATE","dependencyGroup":"core-customer"},
                   {"sliceId":"cards","table":"card_customer","column":"CUSTOMER_ID","executionAction":"GENERATE","dependencyGroup":"cards-customer"},
                   {"sliceId":"cards","table":"card_customer","column":"CARD_STATUS","executionAction":"GENERATE"}],
                 "members":[
                   {"memberId":1,"applicationId":"core","table":"customers","keyColumns":"CUSTOMER_ID"},
                   {"memberId":2,"applicationId":"cards","table":"card_customer","keyColumns":"CUSTOMER_ID"}],
                 "applicationSlices":[
                   {"sliceKey":"core","targetSchema":"TGT_A","members":[{"memberId":1}],"targetTableMappings":{"customers":"CUSTOMER_COPY"}},
                   {"sliceKey":"cards","targetSchema":"TGT_B","members":[{"memberId":2}],"targetTableMappings":{"card_customer":"CARD_CUSTOMER"}}]}
                """;
        when(enterprise.executionPlan(43L)).thenReturn(Map.of("id", 43L, "name", "multi schema", "planJson", plan));
        when(enterprise.executionStatus(43L)).thenReturn(Map.of(
                "status", "RECONCILED",
                "operationalStatus", "COMPLETED",
                "applications", List.of(
                        application("core", "TGT_A", "customers", "CUSTOMER_COPY"),
                        application("cards", "TGT_B", "card_customer", "CARD_CUSTOMER"))));
        metadata("TGT_A", "CUSTOMER_COPY", List.of(
                column("CUSTOMER_ID", "BIGINT", Types.BIGINT, 1),
                column("EMAIL", "VARCHAR", Types.VARCHAR, 2),
                column("SSN", "VARCHAR", Types.VARCHAR, 3),
                column("SECRET_NOTE", "VARCHAR", Types.VARCHAR, 4)));
        metadata("TGT_B", "CARD_CUSTOMER", List.of(
                column("CUSTOMER_ID", "BIGINT", Types.BIGINT, 1),
                column("CARD_STATUS", "VARCHAR", Types.VARCHAR, 2)));

        Map<String, Object> result = service.samples(43L, 1);

        List<Map<String, Object>> applications = maps(result.get("applications"));
        assertEquals(List.of("TGT_A", "TGT_B"), applications.stream()
                .map(application -> String.valueOf(application.get("targetSchema"))).toList());
        assertEquals("CUSTOMER_COPY", maps(applications.get(0).get("tables")).get(0).get("targetTable"));
        assertEquals("CARD_CUSTOMER", maps(applications.get(1).get("tables")).get(0).get("targetTable"));
        Map<String, Object> coreId = map(maps(maps(applications.get(0).get("tables")).get(0).get("rows"))
                .get(0).get("CUSTOMER_ID"));
        Map<String, Object> cardId = map(maps(maps(applications.get(1).get("tables")).get(0).get("rows"))
                .get(0).get("CUSTOMER_ID"));
        assertEquals(coreId.get("correlationToken"), cardId.get("correlationToken"));
        assertNotNull(coreId.get("correlationToken"));
        Map<String, Object> unrelatedEmail = map(maps(maps(applications.get(0).get("tables")).get(0).get("rows"))
                .get(0).get("EMAIL"));
        Map<String, Object> unrelatedStatus = map(maps(maps(applications.get(1).get("tables")).get(0).get("rows"))
                .get(0).get("CARD_STATUS"));
        assertEquals(unrelatedEmail.get("displayValue"), unrelatedStatus.get("displayValue"));
        assertFalse(unrelatedEmail.containsKey("correlationToken"));
        assertFalse(unrelatedStatus.containsKey("correlationToken"));
        verify(dataSources, org.mockito.Mockito.times(2)).getTargetCapable(7L);
    }

    @Test
    void issuesReviewTokenOnlyForCurrentReconciliationAndRejectsMissingExpiredOrChangedAttempts() {
        when(enterprise.executionPlan(45L)).thenReturn(Map.of(
                "id", 45L, "name", "Customer release", "planJson", frozenPlan()));
        Map<String, Object> initialApplication = application("core", "TGT_A", "customers", "CUSTOMER_COPY");
        AtomicReference<Map<String, Object>> current = new AtomicReference<>(reconciledStatus(initialApplication));
        when(enterprise.executionStatus(45L)).thenAnswer(ignored -> current.get());
        metadata("TGT_A", "CUSTOMER_COPY", List.of(
                column("CUSTOMER_ID", "BIGINT", Types.BIGINT, 1),
                column("EMAIL", "VARCHAR", Types.VARCHAR, 2),
                column("SSN", "VARCHAR", Types.VARCHAR, 3),
                column("SECRET_NOTE", "VARCHAR", Types.VARCHAR, 4)));

        Map<String, Object> sample = service.samples(45L, 2);
        String token = String.valueOf(sample.get("reviewToken"));
        assertNotNull(sample.get("reviewToken"));
        assertFalse(Boolean.TRUE.equals(sample.get("truncated")));
        assertTrue(Boolean.TRUE.equals(map(maps(sample.get("applications")).get(0).get("coverage")).get("complete")));
        verify(secrets, org.mockito.Mockito.times(1)).resolve();
        service.assertCertificationReview(45L, token);

        assertThrows(ApiException.class, () -> service.assertCertificationReview(45L, null));
        assertThrows(ApiException.class, () -> service.assertCertificationReview(45L, "not-a-token"));
        String expired = service.issueReviewToken(45L, List.of("SYNTHETIC:run-core"), "a".repeat(64),
                Instant.now().minusSeconds(601).getEpochSecond());
        assertThrows(ApiException.class, () -> service.assertCertificationReview(45L, expired));

        Map<String, Object> changedApplication = application("core", "TGT_A", "customers", "CUSTOMER_COPY");
        changedApplication.put("runId", "run-core-retry");
        changedApplication.put("runKey", "SYNTHETIC:run-core-retry");
        current.set(reconciledStatus(changedApplication)); // evidence intentionally still names the old attempt
        assertThrows(ApiException.class, () -> service.assertCertificationReview(45L, token));
    }

    @Test
    void supportsLegacyJobIdReconciliationOnlyForFullyJobBackedApplications() {
        when(enterprise.executionPlan(46L)).thenReturn(Map.of(
                "id", 46L, "name", "legacy reconciliation", "planJson", frozenPlan()));
        Map<String, Object> application = application("core", "TGT_A", "customers", "CUSTOMER_COPY");
        application.put("jobId", 901L);
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("status", "RECONCILED");
        status.put("operationalStatus", "COMPLETED");
        status.put("applications", List.of(application));
        status.put("reconciliation", Map.of("status", "PASSED", "runJobIds", List.of(901L)));
        when(enterprise.executionStatus(46L)).thenReturn(status);
        metadata("TGT_A", "CUSTOMER_COPY", List.of(
                column("CUSTOMER_ID", "BIGINT", Types.BIGINT, 1),
                column("EMAIL", "VARCHAR", Types.VARCHAR, 2),
                column("SSN", "VARCHAR", Types.VARCHAR, 3),
                column("SECRET_NOTE", "VARCHAR", Types.VARCHAR, 4)));

        Map<String, Object> sample = service.samples(46L, 1);
        assertNotNull(sample.get("reviewToken"));
        service.assertCertificationReview(46L, String.valueOf(sample.get("reviewToken")));
    }

    @Test
    void rowsDoneIsActualEvidenceWhileRowsTotalIsOnlyPlannedEvidence() throws Exception {
        when(enterprise.executionPlan(47L)).thenReturn(Map.of(
                "id", 47L, "name", "DataScope row evidence", "planJson", frozenPlan()));
        Map<String, Object> application = application("core", "TGT_A", "customers", "CUSTOMER_COPY");
        application.put("tableStates", List.of(
                Map.of("table", "CUSTOMER_COPY", "state", "DONE",
                        "rowsDone", 2, "rowsProcessed", 0, "rowsTotal", 2),
                Map.of("table", "__meta__", "rowsDone", 999, "rowsTotal", 999)));
        Map<String, Object> status = reconciledStatus(application);
        when(enterprise.executionStatus(47L)).thenReturn(status);
        metadata("TGT_A", "CUSTOMER_COPY", List.of(
                column("CUSTOMER_ID", "BIGINT", Types.BIGINT, 1),
                column("EMAIL", "VARCHAR", Types.VARCHAR, 2),
                column("SSN", "VARCHAR", Types.VARCHAR, 3),
                column("SECRET_NOTE", "VARCHAR", Types.VARCHAR, 4)));
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM \"TGT_A\".\"CUSTOMER_COPY\"");
        }

        Map<String, Object> actualRowsMissing = service.samples(47L, 2);
        Map<String, Object> failedApplication = maps(actualRowsMissing.get("applications")).get(0);
        Map<String, Object> failedTable = maps(failedApplication.get("tables")).get(0);
        assertEquals("ERROR", failedTable.get("status"));
        assertEquals("ERROR", failedApplication.get("status"));
        assertFalse(Boolean.TRUE.equals(map(failedApplication.get("coverage")).get("complete")));
        assertFalse(actualRowsMissing.containsKey("reviewToken"));

        application.put("tableStates", List.of(
                Map.of("table", "CUSTOMER_COPY", "state", "DONE", "rowsTotal", 2),
                Map.of("table", "__meta__", "rowsDone", 999, "rowsTotal", 999)));
        Map<String, Object> plannedOnly = service.samples(47L, 2);
        Map<String, Object> plannedApplication = maps(plannedOnly.get("applications")).get(0);
        assertEquals("EMPTY", maps(plannedApplication.get("tables")).get(0).get("status"));
        assertEquals(1, map(plannedApplication.get("coverage")).get("expectedTables"));
        assertTrue(Boolean.TRUE.equals(map(plannedApplication.get("coverage")).get("complete")));
        assertNotNull(plannedOnly.get("reviewToken"));
    }

    @Test
    void fileTargetReviewUsesReadyArtifactEvidenceAndCertificationBindsItsDigestRowsAndExpiry() {
        String filePlan = """
                {"architectureConfigured":true,"operationType":"SYNTHETIC","relationships":[],
                 "fieldRules":[{"sliceId":"core","table":"customers","column":"CUSTOMER_ID",
                   "dataType":"BIGINT","executionAction":"GENERATE"}],
                 "members":[{"memberId":1,"applicationId":"core","table":"customers","keyColumns":"CUSTOMER_ID"}],
                 "applicationSlices":[{"sliceKey":"core","targetType":"CSV","members":[{"memberId":1}],
                   "outputConfiguration":{"fileName":"customers.csv"}}]}
                """;
        when(enterprise.executionPlan(50L)).thenReturn(Map.of(
                "id", 50L, "name", "CSV customer release", "planJson", filePlan));
        Map<String, Object> application = fileApplication("core", "CSV");
        when(enterprise.executionStatus(50L)).thenReturn(reconciledStatus(application));
        AtomicReference<Map<String, Object>> artifacts = new AtomicReference<>(artifactList(
                outputArtifact(81L, "a".repeat(64), 1_000L, Instant.now().plusSeconds(3_600))));
        when(enterprise.executionArtifacts(50L)).thenAnswer(ignored -> artifacts.get());

        Map<String, Object> reviewed = service.samples(50L, 5);

        Map<String, Object> previewApplication = maps(reviewed.get("applications")).get(0);
        assertFalse("ERROR".equals(previewApplication.get("status")), previewApplication.toString());
        assertTrue(Boolean.TRUE.equals(map(previewApplication.get("coverage")).get("complete")));
        Map<String, Object> evidence = maps(previewApplication.get("artifacts")).get(0);
        assertEquals(81L, ((Number) evidence.get("artifactId")).longValue());
        assertEquals("a".repeat(64), evidence.get("sha256"));
        assertEquals(1_000L, ((Number) evidence.get("rowCount")).longValue());
        String token = String.valueOf(reviewed.get("reviewToken"));
        assertNotNull(reviewed.get("reviewToken"));
        service.assertCertificationReview(50L, token);
        verify(dataSources, never()).getTargetCapable(any());

        artifacts.set(artifactList(outputArtifact(
                81L, "b".repeat(64), 1_000L, Instant.now().plusSeconds(3_600))));
        assertThrows(ApiException.class, () -> service.assertCertificationReview(50L, token),
                "certification must reject output changed after review");

        artifacts.set(artifactList(outputArtifact(
                81L, "a".repeat(64), 1_000L, Instant.now().plusSeconds(3_600))));
        String freshToken = String.valueOf(service.samples(50L, 5).get("reviewToken"));
        artifacts.set(artifactList(outputArtifact(
                81L, "a".repeat(64), 1_000L, Instant.now().minusSeconds(1))));
        assertThrows(ApiException.class, () -> service.assertCertificationReview(50L, freshToken),
                "expired output can no longer support certification");
    }

    @Test
    void httpApiReviewRequiresACompleteDeliveredReceiptAndBindsDeliveredRows() {
        String apiPlan = """
                {"architectureConfigured":true,"operationType":"SYNTHETIC","relationships":[],
                 "fieldRules":[{"sliceId":"core","table":"customers","column":"CUSTOMER_ID",
                   "dataType":"BIGINT","executionAction":"GENERATE"}],
                 "members":[{"memberId":1,"applicationId":"core","table":"customers","keyColumns":"CUSTOMER_ID"}],
                 "applicationSlices":[{"sliceKey":"core","targetType":"HTTP_API","members":[{"memberId":1}],
                   "outputConfiguration":{"endpointUrl":"https://receiver.example.test/ingest"}}]}
                """;
        when(enterprise.executionPlan(50L)).thenReturn(Map.of(
                "id", 50L, "name", "API customer release", "planJson", apiPlan));
        Map<String, Object> application = fileApplication("core", "HTTP_API");
        when(enterprise.executionStatus(50L)).thenReturn(reconciledStatus(application));
        AtomicReference<Map<String, Object>> artifacts = new AtomicReference<>(artifactList(
                apiArtifact(82L, 1_000L, 1_000L, 202, Instant.now().plusSeconds(3_600))));
        when(enterprise.executionArtifacts(50L)).thenAnswer(ignored -> artifacts.get());

        Map<String, Object> reviewed = service.samples(50L, 5);

        Map<String, Object> previewApplication = maps(reviewed.get("applications")).get(0);
        assertTrue(Boolean.TRUE.equals(map(previewApplication.get("coverage")).get("complete")));
        Map<String, Object> receipt = maps(previewApplication.get("artifacts")).get(0);
        assertEquals("DELIVERED", receipt.get("deliveryStatus"));
        assertEquals(202, ((Number) receipt.get("httpStatus")).intValue());
        assertEquals(1_000L, ((Number) receipt.get("deliveredRows")).longValue());
        String token = String.valueOf(reviewed.get("reviewToken"));
        assertNotNull(reviewed.get("reviewToken"));
        service.assertCertificationReview(50L, token);

        artifacts.set(artifactList(apiArtifact(
                82L, 1_000L, 999L, 202, Instant.now().plusSeconds(3_600))));
        assertThrows(ApiException.class, () -> service.assertCertificationReview(50L, token),
                "an incomplete delivery receipt cannot be certified");
        verify(dataSources, never()).getTargetCapable(any());
    }

    @Test
    void stalledMetadataCannotHoldCallerPastBoundAndWorkerKeepsAccessContext() throws Exception {
        when(enterprise.executionPlan(48L)).thenReturn(Map.of(
                "id", 48L, "name", "stalled metadata", "planJson", frozenPlan()));
        Map<String, Object> application = application("core", "TGT_A", "customers", "CUSTOMER_COPY");
        when(enterprise.executionStatus(48L)).thenReturn(reconciledStatus(application));

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<AccessPrincipal> workerPrincipal = new AtomicReference<>();
        AtomicReference<String> workerToken = new AtomicReference<>();
        when(dataSources.resolveTableMetadata(eq(7L), any(Connection.class),
                eq("TGT_A"), eq("CUSTOMER_COPY")))
                .thenAnswer(ignored -> {
                    workerPrincipal.set(AccessContext.current().orElse(null));
                    workerToken.set(AccessContext.currentToken().orElse(null));
                    entered.countDown();
                    boolean released = false;
                    while (!released) {
                        try { released = release.await(5, TimeUnit.SECONDS); }
                        catch (InterruptedException deliberatelyIgnored) { /* emulate a non-interruptible helper */ }
                    }
                    return new DataSourceService.ResolvedTableMetadata(
                            Map.of("schema", "TGT_A", "table", "CUSTOMER_COPY"), List.of());
                });
        BusinessEntityReleasePreviewService shortDeadline = new BusinessEntityReleasePreviewService(
                enterprise, dataSources, connections, secrets, audit, 150);
        AccessPrincipal principal = new AccessPrincipal(9L, "preview-user", "Preview User",
                Set.of("tester"), Set.of("provision.read", "query.run"));

        long started = System.nanoTime();
        Map<String, Object> result;
        try {
            result = AccessContext.callAs(principal, "preview-session-token",
                    () -> shortDeadline.samples(48L, 2));
        } finally {
            release.countDown();
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertTrue(entered.await(1, TimeUnit.SECONDS));
        assertTrue(elapsedMillis < 2_000, "caller elapsed " + elapsedMillis + " ms");
        assertEquals(principal, workerPrincipal.get());
        assertEquals("preview-session-token", workerToken.get());
        assertTrue(Boolean.TRUE.equals(result.get("truncated")));
        Map<String, Object> failedApplication = maps(result.get("applications")).get(0);
        assertEquals("ERROR", failedApplication.get("status"));
        assertEquals("ERROR", maps(failedApplication.get("tables")).get(0).get("status"));
        assertFalse(result.containsKey("reviewToken"));
    }

    @Test
    void rejectsIncompleteRequiredApplicationsBeforeTargetAuthorization() {
        when(enterprise.executionPlan(44L)).thenReturn(Map.of("id", 44L, "planJson", frozenPlan()));
        Map<String, Object> running = application("core", "TGT_A", "customers", "CUSTOMER_COPY");
        running.put("status", "RUNNING");
        when(enterprise.executionStatus(44L)).thenReturn(Map.of(
                "status", "RUNNING", "applications", List.of(running)));

        ApiException error = assertThrows(ApiException.class, () -> service.samples(44L, 5));

        assertTrue(error.getMessage().contains("after every required application run completes"));
        verify(dataSources, never()).getTargetCapable(any());
    }

    @Test
    void rejectsInvalidFrozenTargetIdentifiersBeforeOpeningTargetConnection() {
        String invalidTable = "CUSTOMER_COPY;DROP";
        when(enterprise.executionPlan(49L)).thenReturn(Map.of(
                "id", 49L, "planJson", frozenPlan().replace("CUSTOMER_COPY", invalidTable)));
        Map<String, Object> application = application("core", "TGT_A", "customers", invalidTable);
        when(enterprise.executionStatus(49L)).thenReturn(reconciledStatus(application));
        ConnectionFactory unopenedConnections = mock(ConnectionFactory.class);
        BusinessEntityReleasePreviewService preflightService = new BusinessEntityReleasePreviewService(
                enterprise, dataSources, unopenedConnections, secrets, audit);

        Map<String, Object> result = preflightService.samples(49L, 2);

        assertEquals("ERROR", maps(maps(result.get("applications")).get(0).get("tables")).get(0).get("status"));
        assertFalse(result.containsKey("reviewToken"));
        verify(unopenedConnections, never()).openPooled(any());
        verify(dataSources, never()).resolveTableMetadata(eq(7L), any(Connection.class), any(), any());
    }

    private String frozenPlan() {
        return """
                {"architectureConfigured":true,"operationType":"SYNTHETIC","relationships":[],
                 "fieldRules":[
                   {"sliceId":"core","table":"customers","column":"CUSTOMER_ID","dataType":"BIGINT","executionAction":"GENERATE","dependencyGroup":"customer-id"},
                   {"sliceId":"core","table":"customers","column":"EMAIL","dataType":"VARCHAR(160)","piiType":"EMAIL","piiStatus":"APPROVED","executionAction":"GENERATE","dependencyGroup":"email"},
                   {"sliceId":"core","table":"customers","column":"SSN","fieldPath":"$.protected","dataType":"VARCHAR(20)","piiType":"SSN","piiStatus":"APPROVED","executionAction":"MASK","dependencyGroup":"ssn"},
                   {"sliceId":"core","table":"customers","column":"SSN","fieldPath":"$.raw","dataType":"VARCHAR(20)","piiType":"SSN","piiStatus":"APPROVED","executionAction":"PASSTHROUGH","dependencyGroup":"ssn"},
                   {"sliceId":"core","table":"customers","column":"SSN","fieldPath":"$.hidden","dataType":"VARCHAR(20)","piiType":"SSN","piiStatus":"APPROVED","executionAction":"SUPPRESS","dependencyGroup":"ssn"},
                   {"sliceId":"core","table":"customers","column":"SECRET_NOTE","dataType":"VARCHAR(80)","executionAction":"SUPPRESS"}],
                 "members":[{"memberId":1,"applicationId":"core","table":"customers","keyColumns":"CUSTOMER_ID"}],
                 "applicationSlices":[{"sliceKey":"core","targetSchema":"TGT_A","members":[{"memberId":1}],
                   "targetTableMappings":{"customers":"CUSTOMER_COPY"}}]}
                """;
    }

    private Map<String, Object> application(String slice, String schema, String sourceTable, String targetTable) {
        Map<String, Object> application = new java.util.LinkedHashMap<>();
        application.put("engine", "SYNTHETIC");
        application.put("runId", "run-" + slice);
        application.put("runKey", "SYNTHETIC:run-" + slice);
        application.put("applicationSlice", slice);
        application.put("applicationSliceLabel", slice);
        application.put("required", true);
        application.put("status", "COMPLETED");
        application.put("targetDataSourceId", 7L);
        application.put("targetSchema", schema);
        application.put("loadAction", "REPLACE");
        application.put("targetPrep", "DELETE");
        application.put("explicitFieldActionContract", true);
        application.put("tableStates", List.of(Map.of("table", targetTable, "state", "COMPLETED")));
        application.put("specJson", "{\"applicationSliceMembers\":[],\"targetSchema\":\"" + schema
                + "\",\"targetTableMappings\":{\"" + sourceTable + "\":\"" + targetTable + "\"}}");
        return application;
    }

    private static Map<String, Object> fileApplication(String slice, String targetType) {
        Map<String, Object> application = new LinkedHashMap<>();
        application.put("engine", "SYNTHETIC");
        application.put("runId", "run-" + slice);
        application.put("runKey", "SYNTHETIC:run-" + slice);
        application.put("applicationSlice", slice);
        application.put("applicationSliceLabel", slice);
        application.put("required", true);
        application.put("status", "COMPLETED");
        application.put("targetType", targetType);
        application.put("targetDataSourceId", null);
        application.put("tableStates", List.of(
                Map.of("table", "customers", "state", "COMPLETED", "rowsDone", 1_000L)));
        return application;
    }

    private static Map<String, Object> artifactList(Map<String, Object> artifact) {
        return Map.of("planId", 50L, "retentionDays", 45, "items", List.of(artifact));
    }

    private static Map<String, Object> outputArtifact(long id, String sha, long rows, Instant expiry) {
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("artifactId", id);
        artifact.put("executionPlanId", 50L);
        artifact.put("engineRunId", "run-core");
        artifact.put("applicationSlice", "core");
        artifact.put("targetType", "CSV");
        artifact.put("fileName", "customers.csv");
        artifact.put("contentType", "text/csv");
        artifact.put("sizeBytes", 24_576L);
        artifact.put("sha256", sha);
        artifact.put("rowCount", rows);
        artifact.put("status", "READY");
        artifact.put("expiresAt", expiry.toString());
        artifact.put("downloadUrl", "/api/business-entities/execution-plans/50/artifacts/" + id + "/download");
        return artifact;
    }

    private static Map<String, Object> apiArtifact(long id, long rows, long deliveredRows,
                                                    int httpStatus, Instant expiry) {
        Map<String, Object> artifact = outputArtifact(id, "c".repeat(64), rows, expiry);
        artifact.put("targetType", "HTTP_API");
        artifact.put("fileName", "customers.json");
        artifact.put("contentType", "application/json");
        artifact.put("status", "DELIVERED");
        artifact.put("deliveryStatus", "DELIVERED");
        artifact.put("httpStatus", httpStatus);
        artifact.put("deliveredRows", deliveredRows);
        artifact.put("endpointHost", "receiver.example.test");
        return artifact;
    }

    private Map<String, Object> reconciledStatus(Map<String, Object> application) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("status", "RECONCILED");
        status.put("operationalStatus", "COMPLETED");
        status.put("applications", List.of(application));
        status.put("reconciliation", Map.of(
                "status", "PASSED",
                "runKeys", List.of("SYNTHETIC:run-core")));
        return status;
    }

    private void metadata(String schema, String table, List<Map<String, Object>> columns) {
        when(dataSources.resolveTableMetadata(eq(7L), any(Connection.class), eq(schema), eq(table)))
                .thenReturn(new DataSourceService.ResolvedTableMetadata(
                        Map.of("schema", schema, "table", table), columns));
    }

    private static Map<String, Object> column(String name, String type, int jdbcType, int ordinal) {
        return Map.of("column", name, "type", type, "jdbcType", jdbcType, "ordinal", ordinal);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }
}
