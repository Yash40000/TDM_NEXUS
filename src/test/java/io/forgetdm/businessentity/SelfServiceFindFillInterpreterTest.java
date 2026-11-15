package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.apiflow.FlowEphemeralModelClient;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SelfServiceFindFillInterpreterTest {
    private final ObjectMapper json = new ObjectMapper();
    private final EntityArchitectureService architectures = mock(EntityArchitectureService.class);
    private final EntityParameterIndexService parameters = mock(EntityParameterIndexService.class);
    private final FlowEphemeralModelClient model = mock(FlowEphemeralModelClient.class);
    private final SelfServiceFindFillInterpreter service =
            new SelfServiceFindFillInterpreter(architectures, parameters, model, json,
                    mock(io.forgetdm.audit.AuditService.class));
    private final AccessPrincipal user = new AccessPrincipal(7L, "tester", "Tester", Set.of(),
            Set.of("assistant.use", "datascope.read"));

    private void catalog() {
        when(architectures.listArchitectures()).thenReturn(List.of(
                new EntityArchitectureService.ArchitectureSummary(1L, "Customer 360", "", "Banking",
                        "PUBLISHED", 1, 1, 2, 3, null, null)));
        when(parameters.reviewedFields(1L)).thenReturn(List.of(
                new EntityParameterIndexService.Field(10L, "state", "State", true),
                new EntityParameterIndexService.Field(11L, "status", "Account status", true)));
    }

    @Test void modelMaySuggestOnlyVisibleReviewedFieldsAndNeverLaunchesSearch() {
        catalog();
        var response = json.createObjectNode().put("content", "{\"entityId\":1,\"count\":50,"
                + "\"conditions\":[{\"memberId\":10,\"column\":\"state\",\"operator\":\"EQ\",\"value\":\"NY\"}],"
                + "\"minimumMatchingRows\":{},\"unresolved\":[\"Card status needs review\"],\"explanation\":\"Matched Customer 360\"}");
        when(model.completeDesign(eq("groq"), eq("openai/gpt-oss-20b"), any(), any(), eq("interpreter")))
                .thenReturn(response);
        AccessContext.callAs(user, null, () -> {
            var result = service.suggest(new SelfServiceFindFillInterpreter.Request(
                    "Find 50 customers in NY with cards", null, "groq", "openai/gpt-oss-20b",
                    "test-key", true));
            assertEquals(1L, result.entityId());
            assertEquals(50, result.count());
            assertEquals("state", result.conditions().get(0).column());
            assertEquals(List.of("Card status needs review"), result.unresolved());
            return null;
        });
    }

    @Test void hallucinatedColumnFailsClosed() {
        catalog();
        var response = json.createObjectNode().put("content", "{\"entityId\":1,\"count\":50,"
                + "\"conditions\":[{\"memberId\":10,\"column\":\"ssn\",\"operator\":\"EQ\",\"value\":\"123\"}],"
                + "\"minimumMatchingRows\":{},\"unresolved\":[]}");
        when(model.completeDesign(eq("groq"), eq("openai/gpt-oss-20b"), any(), any(), eq("interpreter")))
                .thenReturn(response);
        AccessContext.callAs(user, null, () -> {
            assertThrows(ApiException.class, () -> service.suggest(new SelfServiceFindFillInterpreter.Request(
                    "Find 50 customers with private IDs", null, "groq", "openai/gpt-oss-20b",
                    "test-key", true)));
            return null;
        });
    }
}
