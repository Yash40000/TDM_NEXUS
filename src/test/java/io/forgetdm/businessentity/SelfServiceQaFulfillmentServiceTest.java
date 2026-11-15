package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowStudioService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SelfServiceQaFulfillmentServiceTest {
    private final AccessPrincipal user = new AccessPrincipal(7L, "tester", "Tester", Set.of(),
            Set.of("datascope.read", "provision.run", "reservation.manage", "synthetic.run"));

    @Test void adjustmentIsNotReplayedAndGenerationUsesTheFreshRemainingGap() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:qa_fulfillment_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO forge_users VALUES(7)");
        jdbc.update("INSERT INTO business_entities VALUES(1)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V132__self_service_qa_fulfillments.sql"))
                .execute(db);
        var mapper = new ObjectMapper().findAndRegisterModules();
        var findFill = mock(SelfServiceFindFillService.class);
        var generation = mock(SelfServiceArchitectureGenerationService.class);
        var flows = mock(FlowStudioService.class);
        var parameters = mock(EntityParameterIndexService.class);
        var service = new SelfServiceQaFulfillmentService(jdbc, mapper, findFill, generation,
                flows, parameters);
        var request = new SelfServiceFindFillService.SearchRequest(1L, 5L, 3, 72,
                "Three active connected card customers", new EntityParameterIndexService.Selection(
                List.of(new EntityParameterIndexService.Condition(11L, "status", "EQ", "ACTIVE")), Map.of()));
        var near = new SelfServiceFindFillService.NearMatch("candidate-1", Map.of("id", "CUS-2"),
                0, 1, List.of("status needs 1 matching row"));
        when(findFill.requestForPreview("original")).thenReturn(request);
        when(findFill.searchLive(request)).thenReturn(
                preview("fresh-1", 1, 2, List.of(near)),
                preview("fresh-2", 1, 2, List.of(near)),
                preview("fresh-3", 2, 1, List.of()),
                preview("fresh-4", 2, 1, List.of()),
                preview("fresh-5", 2, 1, List.of()),
                preview("fresh-6", 3, 0, List.of()));
        when(findFill.candidateDetails("fresh-1", "candidate-1")).thenReturn(
                new SelfServiceFindFillService.CandidateDetails("candidate-1", Map.of("id", "CUS-2"),
                        List.of(new SelfServiceFindFillService.CandidateRecord(11L, "cards", "card",
                                Map.of("id", "CARD-2"), Map.of("Card status", "FAILED")))));
        when(parameters.reviewedFields(1L)).thenReturn(List.of(
                new EntityParameterIndexService.Field(11L, "status", "Card status", true)));
        var definition = mapper.createObjectNode();
        definition.putObject("inputs").put("environmentId", 0).put("id", "CUS-1")
                .put("cardId", "CARD-1").put("status", "ACTIVE");
        definition.putObject("candidateBindings").putObject("cardId")
                .put("applicationId", "cards").put("table", "card").put("column", "id");
        when(flows.get("flow-1")).thenReturn(Map.of("entityId", 1L, "kind", "GENERATE",
                "status", "PUBLISHED", "version", 1, "publishedVersion", 1,
                "definition", definition));
        when(findFill.requestAdjustment(eq("fresh-2"), any())).thenReturn(
                new SelfServiceFindFillService.AdjustmentPlan("adjustment-1", "fresh-2",
                        "candidate-1", "flow-1", "run-1", "PENDING_APPROVAL", 1));
        when(flows.getRun("run-1")).thenReturn(Map.of("status", "PENDING_APPROVAL"),
                Map.of("status", "COMPLETED"));
        when(findFill.proposeGeneration("fresh-3")).thenReturn(Map.of("generationId", "design-1"));
        when(generation.status("design-1")).thenReturn(Map.of("status", "PREVIEW"),
                Map.of("status", "COMPLETED"));
        when(findFill.reserve("fresh-6")).thenReturn(new SelfServiceFindFillService.SearchPreview(
                "fresh-6", 1L, 5L, 1, 3, 3, 0, 3, 0, "RESERVED", "Live", 77L,
                null, null, List.of()));

        AccessContext.callAs(user, null, () -> {
            var plan = service.create(new SelfServiceQaFulfillmentService.CreateRequest("original", "flow-1"));
            assertEquals(2, plan.remaining());
            assertEquals(1, plan.proposals().size());
            assertEquals("CARD-2", plan.proposals().get(0).inputs().get("cardId"));
            assertEquals("ACTIVE", plan.proposals().get(0).inputs().get("status"));
            plan = service.review(plan.id(), new SelfServiceQaFulfillmentService.ReviewRequest(
                    List.of("candidate-1"), true));
            assertEquals("WAITING_FOR_ADJUSTMENT", service.advance(plan.id()).status());
            assertEquals("WAITING_FOR_ADJUSTMENT", service.advance(plan.id()).status());
            verify(findFill, times(1)).requestAdjustment(eq("fresh-2"), any());
            plan = service.advance(plan.id());
            assertEquals("WAITING_FOR_GENERATION", plan.status());
            assertEquals(1, plan.remaining());
            verify(findFill).proposeGeneration("fresh-3");
            assertEquals("WAITING_FOR_GENERATION", service.advance(plan.id()).status());
            var design = new SelfServiceArchitectureGenerationService.Design("design-1", 1L,
                    "Customer", 1, "Three active card customers", 1, "cards.card", "REVIEWED",
                    "RULE_CATALOG", List.of(), List.of(), List.of(), List.of(), List.of(),
                    null, null, 5L);
            service.validateGenerationLaunch("design-1", design);
            plan = service.advance(plan.id());
            assertEquals("COMPLETED", plan.status());
            assertEquals(77L, plan.reservationId());
            assertEquals(0, plan.remaining());
            return null;
        });
        verify(findFill, times(1)).requestAdjustment(eq("fresh-2"), any());
        verify(findFill, times(1)).proposeGeneration("fresh-3");
    }

    @Test void generationLaunchIsBlockedWhenQaGapChangesAfterReview() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:qa_guard_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO forge_users VALUES(7)");
        jdbc.update("INSERT INTO business_entities VALUES(1)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V132__self_service_qa_fulfillments.sql"))
                .execute(db);
        var mapper = new ObjectMapper().findAndRegisterModules();
        var findFill = mock(SelfServiceFindFillService.class);
        var generation = mock(SelfServiceArchitectureGenerationService.class);
        var service = new SelfServiceQaFulfillmentService(jdbc, mapper, findFill, generation,
                mock(FlowStudioService.class), mock(EntityParameterIndexService.class));
        var request = new SelfServiceFindFillService.SearchRequest(1L, 5L, 2, 72,
                "Two active card customers", new EntityParameterIndexService.Selection(List.of(), Map.of()));
        when(findFill.requestForPreview("original")).thenReturn(request);
        when(findFill.searchLive(request)).thenReturn(preview("first", 0, 2, List.of()),
                preview("second", 0, 2, List.of()), preview("changed", 1, 1, List.of()));
        when(findFill.proposeGeneration("second")).thenReturn(Map.of("generationId", "design-2"));
        AccessContext.callAs(user, null, () -> {
            var plan = service.create(new SelfServiceQaFulfillmentService.CreateRequest("original", null));
            service.review(plan.id(), new SelfServiceQaFulfillmentService.ReviewRequest(List.of(), true));
            service.advance(plan.id());
            var design = new SelfServiceArchitectureGenerationService.Design("design-2", 1L,
                    "Customer", 1, "Two active card customers", 2, "cards.card", "REVIEWED",
                    "RULE_CATALOG", List.of(), List.of(), List.of(), List.of(), List.of(),
                    null, null, 5L);
            assertThrows(ApiException.class, () -> service.validateGenerationLaunch("design-2", design));
            return null;
        });
    }

    private static SelfServiceFindFillService.SearchPreview preview(String id, int available,
            int shortage, List<SelfServiceFindFillService.NearMatch> near) {
        return new SelfServiceFindFillService.SearchPreview(id, 1L, 5L, 1,
                available + shortage, available, shortage, available, 0, "PREVIEW",
                "Live", null, null, null, near);
    }
}
