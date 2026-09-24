package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.GlobalExceptionHandler;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BankingDataControllerTest {
    @Test void realHttpSerializationDownloadHashReplayAndAuthorization() throws Exception {
        var db=new DriverManagerDataSource("jdbc:h2:mem:bankingHttp"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V109__linked_banking_data.sql")).execute(db);
        var json=new ObjectMapper();var audit=mock(AuditService.class);
        var service=new BankingDataService(new JdbcTemplate(db),json,audit,new DataSourceTransactionManager(db));
        var mvc=MockMvcBuilders.standaloneSetup(new BankingDataController(service)).setControllerAdvice(new GlobalExceptionHandler(audit)).build();
        String base="/api/self-service/banking-data/runs";
        var user=new AccessPrincipal(1L,"tester","Tester",Set.of(),Set.of("provision.read","provision.run"));
        AccessContext.callAs(user,null,()->{
            try {
                String payload="""
                    {"name":"HTTP banking demo","configuration":{"customers":5,"accountsPerCustomer":2,"cardsPerAccount":1,"transactionsPerAccount":4,"asOfDate":"2026-09-23","currency":"USD"},"seed":"unicode-₹","requestKey":"http-banking-demo","reviewed":true}
                    """;
                var created=mvc.perform(post(base).contentType("application/json;charset=UTF-8").content(payload)).andExpect(status().isOk()).andExpect(jsonPath("$.evidence.status").value("PASSED")).andReturn();
                var receipt=json.readTree(created.getResponse().getContentAsByteArray());String id=receipt.path("runId").asText();
                var file=mvc.perform(get(base+"/"+id+"/download")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                        .andExpect(header().exists("Content-Disposition")).andReturn().getResponse().getContentAsByteArray();
                assertEquals(receipt.path("sha256").asText(),ScenarioDataEngine.hash(new String(file,StandardCharsets.UTF_8)));
                assertArrayEquals(file,mvc.perform(get(base+"/"+id+"/download")).andReturn().getResponse().getContentAsByteArray());
                mvc.perform(post(base).contentType("application/json;charset=UTF-8").content(payload)).andExpect(status().isOk()).andExpect(jsonPath("$.runId").value(id)).andExpect(jsonPath("$.replayed").value(true));
                mvc.perform(post(base).contentType("application/json").content(payload.replace("true","false"))).andExpect(status().isBadRequest());
                var other=new AccessPrincipal(2L,"other","Other",Set.of(),Set.of("provision.read"));
                AccessContext.callAs(other,null,()->{try{mvc.perform(get(base+"/"+id+"/download")).andExpect(status().isNotFound());}catch(Exception e){throw new AssertionError(e);}return null;});
            }catch(Exception e){throw new AssertionError(e);}
            return null;
        });
        mvc.perform(get(base)).andExpect(status().isForbidden());
    }
}
