package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.businessentity.BusinessEntityCapsuleService;
import io.forgetdm.businessentity.BusinessEntityLifecycleService;
import io.forgetdm.businessentity.EntityParameterIndexService;
import io.forgetdm.businessentity.SelfServiceFindFillService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.tasks.UnifiedTaskService;
import io.forgetdm.virtualization.VirtualSnapshotEntity;
import io.forgetdm.virtualization.VirtualizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DataRecipeServiceTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private ScenarioDataService generation;
    private SelfServiceFindFillService findFill;
    private BusinessEntityLifecycleService lifecycle;
    private VirtualizationService virtualization;
    private DataRecipeService service;
    private AccessPrincipal actor;

    @BeforeEach
    void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:recipe_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO forge_users(id) VALUES(7)");
        String migration;
        try (var resource = getClass().getResourceAsStream("/db/migration/V134__compiled_data_recipes.sql")) {
            assertNotNull(resource);
            migration = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String statement : migration.split(";")) if (!statement.isBlank()) jdbc.execute(statement);
        generation = mock(ScenarioDataService.class);
        findFill = mock(SelfServiceFindFillService.class);
        lifecycle = mock(BusinessEntityLifecycleService.class);
        virtualization = mock(VirtualizationService.class);
        service = new DataRecipeService(jdbc, new DataSourceTransactionManager(source), json, generation,
                mock(ScenarioDataSetup.class), findFill, mock(EntityParameterIndexService.class), lifecycle,
                mock(BusinessEntityCapsuleService.class), mock(UnifiedTaskService.class), virtualization,
                mock(ScenarioKafkaDeliveryService.class), List.of());
        actor = new AccessPrincipal(7L, "tester", "Tester", Set.of(), Set.of(
                "provision.read", "provision.run", "datascope.read", "datascope.manage",
                "reservation.manage", "virtualization.manage"));
    }

    @Test
    void generatedRequestHasOneDurableReceiptAndCannotConsumePreviewTwice() throws Exception {
        ObjectNode plan = (ObjectNode) json.readTree("{\"name\":\"Demo\",\"count\":2}");
        when(generation.get("spec")).thenReturn(new ScenarioDataService.Spec("spec", "Demo", "hash", "v1", plan, "now"));
        when(generation.preview(any())).thenReturn(Map.of("data", List.of(Map.of("id", 1)), "note", "Preview"));
        when(generation.run(eq("spec"), any())).thenReturn((ObjectNode) json.readTree(
                "{\"specId\":\"spec\",\"runId\":\"generated\",\"count\":2,\"sha256\":\"abc\",\"data\":[{\"id\":1},{\"id\":2}]}"));
        AccessContext.callAs(actor, null, () -> {
            var compiled = service.compile(request("GENERATE", "JSON", "spec", null, null, null, null, null, null, null, null, null, null, null, null, null, 2, null, null));
            assertEquals("READY", compiled.status());
            var run = service.run(compiled.id(), "request_one");
            assertEquals("COMPLETED", run.status());
            assertEquals(2, run.completedCount());
            assertEquals("generated", run.result().path("runId").asText());
            assertEquals(run.id(), service.run(compiled.id(), "request_one").id());
            assertThrows(RuntimeException.class, () -> service.run(compiled.id(), "request_two"));
            assertEquals(run.id(), service.runForCompilation(compiled.id()).id());
            return null;
        });
        verify(generation, times(1)).run(eq("spec"), any());
    }

    @Test
    void indexedReservationAndEntityCloneShareTheReceiptContract() {
        when(findFill.search(any())).thenReturn(new SelfServiceFindFillService.SearchPreview("search-id", 11L, 2L,
                1, 1, 1, 0, 1, 0, "READY", "QA index", null, null, null, List.of()));
        when(findFill.reserve("search-id")).thenReturn(new SelfServiceFindFillService.SearchPreview("search-id", 11L, 2L,
                1, 1, 1, 0, 1, 0, "RESERVED", "QA index", 77L, null, null, List.of()));
        when(lifecycle.clone(eq(55L), any())).thenAnswer(invocation -> {
            BusinessEntityLifecycleService.CloneRequest request = invocation.getArgument(1);
            return new BusinessEntityLifecycleService.TaskResult(Boolean.TRUE.equals(request.dryRun()) ? 91L : 92L,
                    "CLONE", Boolean.TRUE.equals(request.dryRun()) ? "PLANNED" : "SUCCEEDED",
                    Boolean.TRUE.equals(request.dryRun()), "Ready", List.of(), List.of(), List.of(), List.of());
        });
        AccessContext.callAs(actor, null, () -> {
            var query = service.compile(request("QUERY", "RESERVATION_MANIFEST", null, 11L, 2L, 4L,
                    "status", "FAILED", null, null, null, null, null, null, null, null, 1, 72, null));
            assertEquals("COMPLETED", service.run(query.id(), "reserve_001").status());
            var clone = service.compile(request("ENTITY_CLONE", "DATABASE", null, 11L, null, null,
                    null, null, 55L, 3, 70L, "qa", null, null, null, null, 1, null, null));
            var cloned = service.run(clone.id(), "clone_0001");
            assertEquals("COMPLETED", cloned.status());
            assertEquals(92L, cloned.result().path("runId").asLong());
            return null;
        });
        verify(findFill, times(1)).reserve("search-id");
        verify(lifecycle, times(2)).clone(eq(55L), any());
    }

    @Test
    void environmentCloneReceiptTracksProviderCompletion() {
        var snapshot = new VirtualSnapshotEntity();
        snapshot.setId(19L); snapshot.setName("QA baseline"); snapshot.setProvider("POOL");
        snapshot.setTableCount(4); snapshot.setRowCount(80);
        when(virtualization.getSnapshot(19L)).thenReturn(snapshot);
        when(virtualization.startProvision(19L, "qa-copy", null, null, null)).thenReturn(Map.of("opId", "operation-1"));
        when(virtualization.operation("operation-1")).thenReturn(Map.of("id", "operation-1", "status", "DONE", "message", "Completed"));
        AccessContext.callAs(actor, null, () -> {
            var compiled = service.compile(request("ENVIRONMENT_CLONE", "VIRTUAL_DATABASE", null, null, null,
                    null, null, null, null, null, null, null, 19L, "qa-copy", null, "EMBEDDED", 10, null, null));
            var run = service.run(compiled.id(), "snapshot_01");
            assertEquals("COMPLETED", run.status());
            assertEquals(1, run.completedCount());
            assertEquals("operation-1", run.result().path("id").asText());
            return null;
        });
    }

    private DataRecipeService.Request request(String origin, String destination, String specId, Long entityId,
            Long environmentId, Long fieldMemberId, String fieldColumn, String fieldValue, Long capsuleId,
            Integer versionNo, Long targetDataSourceId, String targetSchema, Long snapshotId, String copyName,
            Long virtualEnvironmentId, String vdbTargetId, Integer count, Integer holdHours, String deliveryTarget) {
        return new DataRecipeService.Request(origin, destination, specId, entityId, environmentId, fieldMemberId,
                fieldColumn, fieldValue, capsuleId, versionNo, targetDataSourceId, targetSchema, snapshotId,
                copyName, virtualEnvironmentId, vdbTargetId, count, holdHours, deliveryTarget);
    }
}
