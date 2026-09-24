package io.forgetdm.teststudio;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.apiflow.FlowAiTaskService;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import io.forgetdm.selfservicedata.ScenarioDataService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TestStudioServiceTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private record Context(TestStudioService studio,ScenarioDataService data,FlowAiTaskService ai,JdbcTemplate jdbc){}
    private Context context(){
        var ds=new DriverManagerDataSource("jdbc:h2:mem:studio"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V107__scenario_data_specs.sql"),new ClassPathResource("db/migration/V111__test_studio.sql")).execute(ds);
        var jdbc=new JdbcTemplate(ds);var ai=mock(FlowAiTaskService.class);var audit=mock(AuditService.class);var data=new ScenarioDataService(jdbc,JSON,ai,audit);
        return new Context(new TestStudioService(jdbc,JSON,ai,data,audit),data,ai,jdbc);
    }
    private AccessPrincipal actor(long id,String...p){return new AccessPrincipal(id,"tester"+id,"Tester",Set.of(),Set.of(p));}
    private AccessPrincipal owner(){return actor(1,"provision.read","provision.run","assistant.use");}
    @Test void persistsImmutableRevisionsAndRejectsStaleSaves(){var c=context();AccessContext.callAs(owner(),null,()->{
        var first=c.studio.save(new TestStudioService.Save(null,TestSuiteDesignTest.suite()));
        var changed=first.definition().deepCopy(); ((ObjectNode)changed).put("name","Changed suite");
        var second=c.studio.save(new TestStudioService.Save(first.id(),changed));
        assertEquals(2,second.version()); assertEquals(1,c.studio.list().size()); assertEquals(second.id(),c.studio.list().get(0).id());
        assertEquals("Withdrawal tests",c.studio.get(first.id()).definition().path("name").asText()); assertEquals(2,c.studio.history(second.id()).size());
        assertThrows(ApiException.class,()->c.studio.save(new TestStudioService.Save(first.id(),changed)));return null;
    });verifyNoInteractions(c.ai);}
    @Test void ownerIsolationAppliesToReadExportHistoryAndWrite(){var c=context();var first=AccessContext.callAs(owner(),null,()->c.studio.save(new TestStudioService.Save(null,TestSuiteDesignTest.suite())));
        AccessContext.callAs(actor(2,"provision.read","provision.run"),null,()->{assertTrue(c.studio.list().isEmpty());assertThrows(ApiException.class,()->c.studio.get(first.id()));assertThrows(ApiException.class,()->c.studio.csv(first.id()));assertThrows(ApiException.class,()->c.studio.history(first.id()));assertThrows(ApiException.class,()->c.studio.save(new TestStudioService.Save(first.id(),TestSuiteDesignTest.suite())));return null;});
        AccessContext.callAs(actor(1,"provision.read"),null,()->{assertThrows(ApiException.class,()->c.studio.importFeature(new TestStudioService.Import("Test","x.feature",TestSuiteDesignTest.FEATURE)));return null;});
        assertThrows(ApiException.class,()->c.studio.list());
    }
    private ObjectNode plan(){
        var p=JSON.createObjectNode().put("name","Withdrawal data").put("scenario","Fictional active account with balance 1000").put("count",20).put("asOfDate","2026-09-23");
        var fields=p.putArray("fields"); fields.addObject().put("path","balance").put("type","number").put("generator","LITERAL").put("param1","1000").put("param2","").put("reference","").put("unique",false);
        p.putArray("checks");p.putArray("questions");p.putArray("assumptions").add("JSON only");return p;
    }
    @Test void fullReviewedCaseToDataGenerationReplayAndEvidenceWithoutClaimingTestPass(){var c=context();AccessContext.callAs(owner(),null,()->{
        var spec=c.data.save(new ScenarioDataService.Save(plan(),true));var draft=TestSuiteDesignTest.suite();var tc=(ObjectNode)draft.path("cases").get(0);
        tc.put("dataSpecId",spec.id());var unreviewed=c.studio.save(new TestStudioService.Save(null,draft));var request=new ScenarioDataService.Run("fixture-request-1","REPEATABLE","demo",10);
        assertThrows(ApiException.class,()->c.studio.generateData(unreviewed.id(),"TC-1",request));
        tc.put("reviewStatus","REVIEWED");var suite=c.studio.save(new TestStudioService.Save(unreviewed.id(),draft));
        var output=c.studio.generateData(suite.id(),"TC-1",request);assertEquals(10,output.path("data").size());assertEquals(1000,output.path("data").get(0).path("balance").asInt());assertEquals("NOT_RUN",output.path("testExecutionStatus").asText());
        var replay=c.studio.generateData(suite.id(),"TC-1",request);assertEquals(output.path("runId"),replay.path("runId"));assertEquals(1,c.studio.evidence(suite.id(),"TC-1").size());
        assertTrue(c.studio.evidence(unreviewed.id(),"TC-1").isEmpty());return null;
    });verifyNoInteractions(c.ai);}
    @Test void cannotLinkAnotherOwnersData(){var c=context();var spec=AccessContext.callAs(owner(),null,()->c.data.save(new ScenarioDataService.Save(plan(),true)));
        AccessContext.callAs(actor(2,"provision.read","provision.run"),null,()->{var draft=TestSuiteDesignTest.suite();((ObjectNode)draft.path("cases").get(0)).put("dataSpecId",spec.id());assertThrows(ApiException.class,()->c.studio.save(new TestStudioService.Save(null,draft)));return null;});
    }
    @Test void tamperedStoredSuiteIsRejected(){var c=context();AccessContext.callAs(owner(),null,()->{var suite=c.studio.save(new TestStudioService.Save(null,TestSuiteDesignTest.suite()));c.jdbc.update("UPDATE test_studio_suite SET fingerprint='changed' WHERE id=?",suite.id());assertThrows(ApiException.class,()->c.studio.get(suite.id()));return null;});}
    @Test void businessProposalIsDraftAndAiReceivesOnlyOptedInRequirement()throws Exception{var c=context();var proposal=JSON.readTree("""
        [{"title":"Allowed withdrawal","given":["balance 1000"],"when":["withdraw 200"],"then":["balance 800"],"sourceLines":[1],"dataNeeds":"active account","questions":[],"polarity":"POSITIVE"}]
        """);when(c.ai.execute(any(),any(),eq(true))).thenReturn(JSON.createObjectNode().put("casesJson",proposal.toString()).put("needsReview",false));
        AccessContext.callAs(owner(),null,()->{var result=c.studio.analyze(new TestStudioService.Analyze("BRD","requirements.md","Withdrawing 200 from 1000 leaves 800","groq","configured-model",true,true));assertEquals("DRAFT",result.path("cases").get(0).path("reviewStatus").asText());assertTrue(c.studio.list().isEmpty());return null;});
        var definition=org.mockito.ArgumentCaptor.forClass(JsonNode.class);verify(c.ai).execute(definition.capture(),any(),eq(true));assertDoesNotThrow(()->FlowAiTaskService.validateDefinition(definition.getValue()));assertFalse(definition.getValue().path("input").has("data"));
    }
    @Test void unsafeOrOversizedAiInputNeverCallsModel(){var c=context();AccessContext.callAs(owner(),null,()->{assertThrows(ApiException.class,()->c.studio.analyze(new TestStudioService.Analyze("BRD","x.txt","Text","p","m",false,false)));assertThrows(ApiException.class,()->c.studio.analyze(new TestStudioService.Analyze("BRD","x.txt","x".repeat(10001),"p","m",true,true)));return null;});verifyNoInteractions(c.ai);}
    @Test void formulaCellsAreEscapedInCsv(){assertEquals("\"'=cmd()\"",TestStudioService.csvCell("=cmd()"));assertEquals("\"'  @SUM(A1)\"",TestStudioService.csvCell("  @SUM(A1)"));}
}
