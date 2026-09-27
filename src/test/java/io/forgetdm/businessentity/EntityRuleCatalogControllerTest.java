package io.forgetdm.businessentity;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EntityRuleCatalogControllerTest {
    private final EntityArchitectureService architectures = mock(EntityArchitectureService.class);
    private final EntityRuleCatalogService catalog = new EntityRuleCatalogService();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
                    new EntityArchitectureController(architectures),
                    new EntityRuleCatalogController(catalog, new EntityRulePreviewService(catalog)))
            .setControllerAdvice(new GlobalExceptionHandler(mock(AuditService.class))).build();

    @Test
    void staticCatalogRouteDoesNotGetTreatedAsAnEntityIdentifier() throws Exception {
        mvc.perform(get("/api/entity-architectures/rule-catalog").param("kind", "GENERATE")
                        .param("q", "LUHN visa trillion").param("dataType", "VARCHAR(19)"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value("GENERATE:CREDIT_CARD_VISA"))
                .andExpect(jsonPath("$.items[0].compatibility").value("COMPATIBLE"));
        verifyNoInteractions(architectures);
    }

    @Test
    void previewUsesStructuredResultAndValidatesBeforeRunning() throws Exception {
        mvc.perform(post("/api/entity-architectures/rule-catalog/preview").contentType("application/json")
                        .content("{\"kind\":\"MASK\",\"name\":\"NUMERIC_BUCKET\",\"param1\":\"10\",\"dataType\":\"DECIMAL\",\"count\":3}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PREVIEWED"))
                .andExpect(jsonPath("$.samples", hasSize(3)))
                .andExpect(jsonPath("$.samples[0].output").value("120"));
        mvc.perform(post("/api/entity-architectures/rule-catalog/preview").contentType("application/json")
                        .content("{\"kind\":\"GENERATE\",\"name\":\"INT_RANGE\",\"param1\":\"8\",\"param2\":\"2\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        verifyNoInteractions(architectures);
    }
}
