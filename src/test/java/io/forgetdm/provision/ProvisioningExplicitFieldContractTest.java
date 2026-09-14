package io.forgetdm.provision;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.BusinessEntityExecutionOutputService;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.dataset.DataSetService;
import io.forgetdm.dataset.SchemaDriftService;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.policy.MaskingRuleEntity;
import io.forgetdm.policy.MaskingRuleRepository;
import io.forgetdm.ri.RiRegistryService;
import io.forgetdm.security.AccessControlService;
import io.forgetdm.security.GovernedReferenceGuard;
import io.forgetdm.security.OwnershipGuard;
import io.forgetdm.subset.SubsetService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyList;

class ProvisioningExplicitFieldContractTest {

    @Test
    @SuppressWarnings("unchecked")
    void publishedFieldContractOverridesPolicyAndInstallsAttemptActions() throws Exception {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        ReflectionTestUtils.setField(job, "id", 91L);

        MaskingRuleEntity policyRule = new MaskingRuleEntity();
        policyRule.setTableName("customers");
        policyRule.setColumnName("full_name");
        policyRule.setFunction("FULL_NAME");
        Map<String, List<MaskingRuleEntity>> policyRules = Map.of("customers", List.of(policyRule));

        JsonNode spec = new ObjectMapper().readTree("""
                {
                  "explicitFieldActionContract": true,
                  "fieldRules": [
                    {"table":"customers","column":"full_name","executionAction":"PASSTHROUGH"},
                    {"table":"customers","column":"email","executionAction":"MASK","maskFunction":"EMAIL"},
                    {"table":"customers","column":"legacy_code","executionAction":"SUPPRESS"},
                    {"table":"customers","column":"customer_id","executionAction":"GENERATE","generator":"SEQUENCE","generatorParam1":"C-","dependencyGroup":"customer-key"},
                    {"table":"orders","column":"customer_id","executionAction":"GENERATE","generator":"SEQUENCE","generatorParam1":"C-","dependencyGroup":"customer-key"}
                  ]
                }
                """);

        Map<String, List<MaskingRuleEntity>> resolved = ReflectionTestUtils.invokeMethod(
                service, "fieldRulesForAttempt", job, spec, policyRules);

        assertEquals(1, resolved.get("customers").size());
        assertEquals("email", resolved.get("customers").get(0).getColumnName());
        assertEquals("EMAIL", resolved.get("customers").get(0).getFunction());
        Map<Long, ?> attempts = (Map<Long, ?>) ReflectionTestUtils.getField(service, "entityFieldActions");
        assertTrue(attempts.containsKey(91L));

        Map<?, ?> byTable = (Map<?, ?>) attempts.get(91L);
        Object parent = ((List<?>) ((Map<?, ?>) byTable.get("customers")).get("customer_id")).get(0);
        Object child = ((List<?>) ((Map<?, ?>) byTable.get("orders")).get("customer_id")).get(0);
        String parentValue = ReflectionTestUtils.invokeMethod(service, "generateEntityValue", parent, 1L, "42");
        String reorderedChildValue = ReflectionTestUtils.invokeMethod(service, "generateEntityValue", child, 999L, "42");
        String differentIdentity = ReflectionTestUtils.invokeMethod(service, "generateEntityValue", child, 1L, "43");
        assertEquals(parentValue, reorderedChildValue,
                "linked generation must use the business identity, not each table's row ordinal");
        assertNotEquals(parentValue, differentIdentity);
    }

    @Test
    void legacyJobKeepsItsPolicyRules() throws Exception {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        MaskingRuleEntity policyRule = new MaskingRuleEntity();
        Map<String, List<MaskingRuleEntity>> policyRules = Map.of("customers", List.of(policyRule));

        Map<String, List<MaskingRuleEntity>> resolved = ReflectionTestUtils.invokeMethod(
                service, "fieldRulesForAttempt", job, new ObjectMapper().readTree("{}"), policyRules);

        assertSame(policyRules, resolved);
    }

    @Test
    void lookupConfigurationFailsBeforeWorkerSubmission() {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        job.setSpecJson("""
                {"explicitFieldActionContract":true,"fieldRules":[
                  {"table":"customers","column":"status","executionAction":"LOOKUP","maskFunction":"DIRECT_LOOKUP"}
                ]}
                """);

        ApiException error = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "validateExplicitFieldContract", job));

        assertTrue(error.getMessage().contains("Invalid LOOKUP configuration"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keylessManagedArtifactExtractionQueriesRowsAndAppliesPublisherProtection() throws Exception {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        ReflectionTestUtils.setField(job, "id", 92L);
        JsonNode spec = new ObjectMapper().readTree("""
                {"explicitFieldActionContract":true,"fieldRules":[
                  {"table":"CUSTOMERS","column":"EMAIL","executionAction":"MASK","maskFunction":"EMAIL"},
                  {"table":"CUSTOMERS","column":"SECRET_NOTE","executionAction":"SUPPRESS"}
                ]}
                """);
        Map<String, List<MaskingRuleEntity>> resolved = ReflectionTestUtils.invokeMethod(
                service, "fieldRulesForAttempt", job, spec, Map.of());

        try (Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:requirement_output;DB_CLOSE_DELAY=-1")) {
            connection.createStatement().execute("CREATE TABLE CUSTOMERS (ID INT, EMAIL VARCHAR(200), SECRET_NOTE VARCHAR(200))");
            connection.createStatement().execute("INSERT INTO CUSTOMERS VALUES "
                    + "(1,'alice@example.test','private-a'),(2,'bob@example.test','private-b'),(3,'carol@example.test','private-c')");
            SubsetService.TableSlice keyless = SubsetService.TableSlice.keyless("CUSTOMERS", "ID >= 1", 2);

            BusinessEntityExecutionOutputService.OutputTable output = ReflectionTestUtils.invokeMethod(
                    service, "extractOutputTable", job, connection, "PUBLIC", "CUSTOMERS", keyless,
                    new MaskingEngine("artifact-output-test-secret"), resolved.get("customers"), Map.of(),
                    new ConnectionFactory.BulkReadConfig("H2", "FORWARD_ONLY", 100, false));

            assertEquals(2, output.rows().size(), "keyless slices must query their filter/row limit");
            assertFalse(output.columns().stream().anyMatch(column -> "SECRET_NOTE".equalsIgnoreCase(column.name())));
            assertNotEquals("alice@example.test", output.rows().get(0).get("EMAIL"));
        }
    }

    @Test
    void approvedTableCriterionIsAndMergedWithPublishedDirective() {
        ProvisioningService service = service();
        List<SubsetService.TableDirective> merged = ReflectionTestUtils.invokeMethod(
                service, "mergeDirectiveCriteria",
                List.of(new SubsetService.TableDirective("customers", true, "STATUS = 'ACTIVE'",
                        "INHERIT", "YES", "YES", null)),
                List.of(new SubsetService.TableCriterion("customers", "REGION = 'US'", 25)));

        assertEquals(1, merged.size());
        assertEquals("(STATUS = 'ACTIVE') AND (REGION = 'US')", merged.get(0).filterExpr());
        assertEquals(25, merged.get(0).rowLimit());
    }

    @Test
    void approvedRequirementFailsClosedWhenTraversalPlannerWarnsOfIncompleteClosure() throws Exception {
        SubsetService.SubsetPlan plan = new SubsetService.SubsetPlan();
        plan.warnings.add("Skipping child 'PAYMENTS': no primary key.");
        JsonNode strict = new ObjectMapper().readTree("{\"requireCompleteTraversal\":true}");

        ApiException failure = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        ProvisioningService.class, "assertCompleteTraversal", strict, plan));
        assertTrue(failure.getMessage().contains("could not be completed safely"));
        assertTrue(failure.getMessage().contains("PAYMENTS"));
    }

    @Test
    void approvedRequirementFailsWhenExactRootCountIsUnavailable() throws Exception {
        JsonNode strict = new ObjectMapper().readTree("{\"requireExactRootRows\":true}");
        ApiException failure = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(
                        ProvisioningService.class, "assertExactRootRows",
                        strict, "CUSTOMERS", 1000L, 17L));
        assertTrue(failure.getMessage().contains("exactly 1000 root records"));
        assertTrue(failure.getMessage().contains("only 17 matched"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE FROM CUSTOMERS WHERE ID=2", "UPDATE CUSTOMERS SET ID=9 WHERE ID=2"})
    void changedSourceCannotPublishAnUnderfilledExactArtifact(String sourceMutation) throws Exception {
        OutputFixture fixture = outputFixture(true);
        // The approved subset really did contain two distinct root keys before the streaming read.
        ReflectionTestUtils.invokeMethod(ProvisioningService.class, "assertExactRootRows",
                fixture.spec(), fixture.plan().driverTable, 2L, 2L);
        try (Connection writer = DriverManager.getConnection(fixture.url())) {
            writer.createStatement().executeUpdate(sourceMutation);
        }

        ApiException failure = assertThrows(ApiException.class, () -> runOutput(fixture));

        assertTrue(failure.getMessage().contains("exactly 2 root records"));
        assertTrue(failure.getMessage().contains("output read produced 1"));
        assertTrue(failure.getMessage().contains("No artifact was published"));
        verify(fixture.outputs(), never()).materializeSyntheticTarget(any(), anyString(), anyMap(), anyList());
        JsonNode states = new ObjectMapper().readTree(fixture.job().getTableStatesJson());
        assertEquals("RUNNING", java.util.stream.StreamSupport.stream(states.spliterator(), false)
                .filter(state -> "CUSTOMERS".equals(state.path("table").asText()))
                .findFirst().orElseThrow().path("state").asText(),
                "The failed output count must be detected before the root table is marked DONE");
    }

    @Test
    @SuppressWarnings("unchecked")
    void exactArtifactCountsSourceRootsRatherThanRelatedRowsOrIdenticalProjections() throws Exception {
        OutputFixture fixture = outputFixture(true);
        JsonNode fieldContract = new ObjectMapper().readTree("""
                {"explicitFieldActionContract":true,"fieldRules":[
                  {"table":"CUSTOMERS","column":"ID","executionAction":"SUPPRESS"}
                ]}
                """);
        ReflectionTestUtils.invokeMethod(fixture.service(), "fieldRulesForAttempt", fixture.job(), fieldContract, Map.of());

        long rows = runOutput(fixture);

        assertEquals(5L, rows, "Two root rows plus three related rows must not be confused with the root quota");
        org.mockito.ArgumentCaptor<List<BusinessEntityExecutionOutputService.OutputTable>> tables =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(fixture.outputs()).materializeSyntheticTarget(any(), anyString(), anyMap(), tables.capture());
        var roots = tables.getValue().stream().filter(table -> "CUSTOMERS".equals(table.name())).findFirst().orElseThrow();
        assertEquals(2, roots.rows().size());
        assertEquals(roots.rows().get(0), roots.rows().get(1), "Suppressed keys may leave identical output projections");
    }

    @Test
    void ordinaryNonExactArtifactsStillAllowSourceShortfalls() throws Exception {
        OutputFixture fixture = outputFixture(false);
        try (Connection writer = DriverManager.getConnection(fixture.url())) {
            writer.createStatement().executeUpdate("DELETE FROM CUSTOMERS WHERE ID=2");
        }

        assertEquals(4L, runOutput(fixture));
        verify(fixture.outputs()).materializeSyntheticTarget(any(), anyString(), anyMap(), anyList());
    }

    @Test
    void exactRootReadRechecksFrozenCriteriaBeforePublisherProjection() throws Exception {
        OutputFixture fixture = outputFixture(true);
        fixture.plan().filter = "STATUS = 'ACTIVE'";
        ReflectionTestUtils.invokeMethod(ProvisioningService.class, "assertExactRootRows",
                fixture.spec(), fixture.plan().driverTable, 2L, 2L);
        try (Connection writer = DriverManager.getConnection(fixture.url())) {
            writer.createStatement().executeUpdate("UPDATE CUSTOMERS SET STATUS='INACTIVE' WHERE ID=2");
            try (var rows = writer.createStatement().executeQuery("SELECT COUNT(*) FROM CUSTOMERS")) {
                rows.next();
                assertEquals(2, rows.getInt(1), "The source still has the same two primary keys");
            }
        }

        ApiException failure = assertThrows(ApiException.class, () -> runOutput(fixture));

        assertTrue(failure.getMessage().contains("output read produced 1"));
        verify(fixture.outputs(), never()).materializeSyntheticTarget(any(), anyString(), anyMap(), anyList());
    }

    @Test
    void ordinaryKeyedOutputKeepsItsExistingFrozenKeySelectionSemantics() throws Exception {
        OutputFixture fixture = outputFixture(false);
        fixture.plan().filter = "STATUS = 'ACTIVE'";
        try (Connection writer = DriverManager.getConnection(fixture.url())) {
            writer.createStatement().executeUpdate("UPDATE CUSTOMERS SET STATUS='INACTIVE' WHERE ID=2");
        }

        assertEquals(5L, runOutput(fixture));
        verify(fixture.outputs()).materializeSyntheticTarget(any(), anyString(), anyMap(), anyList());
    }

    @Test
    void exactArtifactWithoutADriverSliceCannotPublishOnlyRelatedTables() throws Exception {
        OutputFixture fixture = outputFixture(true);
        fixture.plan().slices.remove("CUSTOMERS");

        ApiException failure = assertThrows(ApiException.class, () -> runOutput(fixture));

        assertTrue(failure.getMessage().contains("output read produced 0"));
        verify(fixture.outputs(), never()).materializeSyntheticTarget(any(), anyString(), anyMap(), anyList());
    }

    private static OutputFixture outputFixture(boolean exact) throws Exception {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        ReflectionTestUtils.setField(job, "id", 93L);
        String url = "jdbc:h2:mem:requirement_count_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (Connection seed = DriverManager.getConnection(url)) {
            seed.createStatement().execute("CREATE TABLE CUSTOMERS (ID INT PRIMARY KEY, STATUS VARCHAR(20))");
            seed.createStatement().execute("INSERT INTO CUSTOMERS VALUES (1,'ACTIVE'),(2,'ACTIVE')");
            seed.createStatement().execute("CREATE TABLE RELATED (ID INT PRIMARY KEY)");
            seed.createStatement().execute("INSERT INTO RELATED VALUES (1),(2),(3)");
        }
        DataSourceEntity source = new DataSourceEntity();
        source.setId(101L);
        ConnectionFactory connections = (ConnectionFactory) ReflectionTestUtils.getField(service, "connections");
        when(connections.openForBulk(source)).thenAnswer(ignored -> DriverManager.getConnection(url));
        when(connections.configureBulkRead(any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new ConnectionFactory.BulkReadConfig("H2", "FORWARD_ONLY", 100, false));
        var outputs = mock(BusinessEntityExecutionOutputService.class);
        ReflectionTestUtils.setField(service, "executionOutputs", outputs);
        JsonNode spec = new ObjectMapper().readTree("{\"businessEntityId\":12,\"executionPlanId\":34,"
                + "\"maxDriverRows\":2,\"requireExactRootRows\":" + exact + "}");
        job.setSpecJson(spec.toString());
        SubsetService.SubsetPlan plan = new SubsetService.SubsetPlan();
        plan.driverTable = "CUSTOMERS";
        plan.loadOrder = new ArrayList<>(List.of("RELATED", "CUSTOMERS"));
        plan.slices.put("CUSTOMERS", SubsetService.TableSlice.keyed("CUSTOMERS", "ID", new LinkedHashSet<>(List.of("1", "2"))));
        plan.slices.put("RELATED", SubsetService.TableSlice.keyed("RELATED", "ID", new LinkedHashSet<>(List.of("1", "2", "3"))));
        plan.rowCounts.putAll(Map.of("CUSTOMERS", 2, "RELATED", 3));
        plan.totalRows = 5;
        return new OutputFixture(service, job, source, spec, plan, outputs, url);
    }

    private static long runOutput(OutputFixture fixture) {
        return ReflectionTestUtils.invokeMethod(fixture.service(), "runSubsetOutput", fixture.job(), fixture.spec(),
                fixture.source(), "PUBLIC", "XLSX", new MaskingEngine("output-count-test-secret"), fixture.plan(),
                Map.of(), Map.of(), Map.of(), Map.of(), List.of());
    }

    private record OutputFixture(ProvisioningService service, ProvisionJobEntity job, DataSourceEntity source,
                                 JsonNode spec, SubsetService.SubsetPlan plan,
                                 BusinessEntityExecutionOutputService outputs, String url) {}

    private static ProvisioningService service() {
        AuditService audit = mock(AuditService.class);
        return new ProvisioningService(
                mock(ProvisionJobRepository.class),
                mock(ProvisionChunkRepository.class),
                mock(MaskingRuleRepository.class),
                mock(DataSourceService.class),
                mock(ConnectionFactory.class),
                new MaskingEngine("explicit-contract-test-secret"),
                mock(SubsetService.class),
                mock(DataSetService.class),
                audit,
                new ForgeProps(),
                mock(ExecutorService.class),
                mock(RiRegistryService.class),
                mock(DbMaskPushdown.class),
                mock(AccessControlService.class),
                new OwnershipGuard(audit),
                mock(GovernedReferenceGuard.class),
                mock(io.forgetdm.provision.loader.NativeLoadRegistry.class),
                mock(SchemaDriftService.class));
    }
}
