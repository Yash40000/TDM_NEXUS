package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.apiflow.*;
import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.*;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class EntityAiDesignServiceTest {
    ObjectMapper json=new ObjectMapper();
    EntityArchitectureService architectures=mock(EntityArchitectureService.class);
    BusinessEntityService entities=mock(BusinessEntityService.class);
    ConnectionFactory connections=mock(ConnectionFactory.class);
    FlowEphemeralModelClient model=mock(FlowEphemeralModelClient.class);
    FlowAiTaskService configured=mock(FlowAiTaskService.class);
    AuditService audit=mock(AuditService.class);
    AccessPrincipal admin=new AccessPrincipal(1L,"admin","Admin",Set.of(),Set.of("admin.all"));
    EntityAiDesignService service;
    DataSourceEntity source=new DataSourceEntity();
    Instant stamp=Instant.parse("2026-09-14T00:00:00Z");
    String url;
    List<String> payloads=new ArrayList<>();
    @BeforeEach void setup() throws Exception {
        url="jdbc:h2:mem:ai_design_"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1";
        try(var c=DriverManager.getConnection(url);var st=c.createStatement()) {
            st.execute("CREATE SCHEMA DEMO");
            st.execute("CREATE TABLE DEMO.CUSTOMERS (ID INT PRIMARY KEY, EMAIL VARCHAR(120), STATUS VARCHAR(20), PAYLOAD VARCHAR(100))");
            st.execute("INSERT INTO DEMO.CUSTOMERS VALUES (1,'private.person@company.test','FAILED','{\"secret\":\"private raw value\"}'),(2,NULL,'ACTIVE','{}')");
        }
        source.setId(10L); source.setKind("H2"); source.setName("Demo");
        when(connections.openPooled(source)).thenAnswer(call->DriverManager.getConnection(url));
        when(entities.requireAuthorizedDataSource(10L)).thenReturn(source);
        when(architectures.getWorkspace(9L)).thenReturn(workspace("DRAFT",List.of()));
        var catalog=new EntityRuleCatalogService();
        service=new EntityAiDesignService(architectures,entities,new BusinessEntityFilterValidator(json,connections),connections,catalog,new EntityRulePreviewService(catalog),model,configured,json,audit);
        when(model.completeStructured(anyString(),anyString(),any(),any(),anyString(),any())).thenAnswer(call->{
            var messages=(ArrayNode)call.getArgument(2); var payload=json.readTree(messages.get(1).path("content").asText());
            payloads.add(payload.toString()); var decisions=json.createArrayNode();
            if(payload.path("mode").asText().equals("SUBSET")) decisions.addObject().put("id","s1").put("column","STATUS").put("operator","EQ").put("value","FAILED").put("secondValue","");
            else for(var c:payload.path("columns")) decisions.addObject().put("id",c.path("id").asText()).put("function",c.path("column").asText().equals("EMAIL")?"EMAIL":"").put("param1","").put("param2","").put("piiType","EMAIL").put("confidence",0.95).put("reason","Email column and local signal");
            return json.createObjectNode().put("content",json.createObjectNode().put("decisions",decisions.toString()).put("needsReview",false).put("reason","Reviewed metadata").toString());
        });
    }
    EntityArchitectureService.WorkspaceResponse workspace(String status,List<EntityArchitectureService.FieldRule> rules) {
        return new EntityArchitectureService.WorkspaceResponse(9L,status,2,1,null,"Example customer architecture","","",new EntityArchitectureService.RootAnchor("app","CUSTOMERS","ID"),
                List.of(new EntityArchitectureService.ApplicationSlice("app","App",10L,"Demo","DEMO",List.of("CUSTOMERS"))),List.of(),rules,List.of(),json.createObjectNode(),List.of(),"PASSTHROUGH",stamp,stamp,null);
    }
    EntityAiDesignService.Request request(String mode) { return new EntityAiDesignService.Request(mode,"Select STATUS FAILED and design fictional EMAIL values",List.of(new EntityAiDesignService.TableRef("app","CUSTOMERS")),2,stamp.toString(),true,"fixture-session-key","SESSION","groq","openai/gpt-oss-20b"); }
    EntityAiDesignService.Response propose(String mode) {return AccessContext.callAs(admin,null,()->service.propose(9L,request(mode)));}
    @Test void readsRealMetadataAndSamplesButNeverSendsRowsOrWritesRules() throws Exception {
        var result=propose("MASK");
        assertEquals(4,result.evidence().size());
        assertEquals(2,result.evidence().get(1).sampled()); assertEquals(1,result.evidence().get(1).emailSignals());
        var email=result.changes().stream().filter(c->c.column().equals("EMAIL")).findFirst().orElseThrow();
        assertEquals("READY",email.status(),email.message()); assertEquals("MASK",email.rule().executionAction()); assertEquals("SUGGESTED",email.rule().piiStatus());
        assertTrue(result.changes().stream().anyMatch(c->c.column().equals("ID")&&c.status().equals("REVIEW")));
        assertTrue(result.changes().stream().anyMatch(c->c.column().equals("PAYLOAD")&&c.status().equals("REVIEW")));
        assertFalse(payloads.toString().contains("private.person")); assertFalse(payloads.toString().contains("private raw value"));
        assertFalse(payloads.toString().contains("fixture-session-key"));
        verify(architectures,never()).saveDraft(anyLong(),any()); verify(architectures,never()).publish(anyLong());
        try(var c=DriverManager.getConnection(url);var st=c.createStatement();var rows=st.executeQuery("SELECT COUNT(*) FROM DEMO.CUSTOMERS")) {rows.next();assertEquals(2,rows.getInt(1));}
    }
    @Test void generationNeverAddsMaskingRules() {
        var result=propose("GENERATE");
        var ready=result.changes().stream().filter(c->c.status().equals("READY")).toList();
        assertFalse(ready.isEmpty()); ready.forEach(c->{assertEquals("GENERATE",c.rule().executionAction()); assertNull(c.rule().maskFunction());});
    }
    @Test void subsetUsesTypedValidatedCriteriaAndDoesNotAddFieldRules() {
        var result=propose("SUBSET"); var change=result.changes().get(0);
        assertEquals("READY",change.status()); assertNull(change.rule()); assertEquals("EQ",change.tablePlan().criteria().get(0).operator());
    }
    @Test void hybridAndConflictingExistingRulesAreRejectedBeforeModel() {
        assertThrows(Exception.class,()->propose("HYBRID"));
        var rule=new EntityArchitectureService.FieldRule("r","app","CUSTOMERS","EMAIL",null,"VARCHAR",null,null,null,"GENERATE",null,null,null,"EMAIL",null,null,1d,"MANUAL",null,null,null);
        when(architectures.getWorkspace(9L)).thenReturn(workspace("DRAFT",List.of(rule)));
        assertThrows(Exception.class,()->propose("MASK")); assertThrows(Exception.class,()->propose("SUBSET"));
        verify(model,never()).completeStructured(anyString(),anyString(),any(),any(),anyString(),any());
        var preserved=propose("GENERATE"); assertTrue(preserved.changes().stream().anyMatch(c->c.column().equals("EMAIL")&&c.status().equals("PRESERVED")));
    }
    @Test void permissionsConsentStaleVersionAndPublishedStateFailBeforeSampling() {
        assertThrows(Exception.class,()->service.propose(9L,request("MASK")));
        when(architectures.getWorkspace(9L)).thenReturn(workspace("PUBLISHED",List.of())); assertThrows(Exception.class,()->propose("MASK"));
        var r=request("MASK");
        assertThrows(Exception.class,()->AccessContext.callAs(admin,null,()->service.propose(9L,new EntityAiDesignService.Request(r.mode(),r.requirement(),r.tables(),2,r.updatedAt(),false,r.apiKey(),r.connectionMode(),r.providerId(),r.modelId()))));
        when(architectures.getWorkspace(9L)).thenReturn(workspace("DRAFT",List.of()));
        assertThrows(Exception.class,()->AccessContext.callAs(admin,null,()->service.propose(9L,new EntityAiDesignService.Request(r.mode(),r.requirement(),r.tables(),1,r.updatedAt(),true,r.apiKey(),r.connectionMode(),r.providerId(),r.modelId()))));
        verifyNoInteractions(connections);
    }
    @Test void unsupportedFunctionsLowConfidenceAndOversizedOutputCannotBeApplied() throws Exception {
        var column=new EntityAiDesignService.Column("c","app","CUSTOMERS","EMAIL","VARCHAR",Types.VARCHAR,1,0,true,false,2,0,2,2,false);
        var decision=(ObjectNode)json.readTree("{\"function\":\"EMAIL\",\"piiType\":\"EMAIL\",\"confidence\":0.95}");
        assertEquals("REVIEW",service.validateDecision("MASK",column,decision,false).status());
        decision.put("function","SCRIPT"); assertEquals("REVIEW",service.validateDecision("MASK",column,decision,false).status());
        decision.put("function","EMAIL").put("confidence",0.5); assertEquals("REVIEW",service.validateDecision("MASK",column,decision,false).status());
    }
    @Test void missingOrDuplicateModelDecisionsCannotMutateTheArchitecture() {
        doReturn(json.createObjectNode().put("content","{\"decisions\":\"[]\",\"needsReview\":false,\"reason\":\"bad\"}")).when(model).completeStructured(anyString(),anyString(),any(),any(),anyString(),any());
        assertThrows(Exception.class,()->propose("MASK")); verify(architectures,never()).saveDraft(anyLong(),any());
    }
    @Test void sourceAuthorizationAndConcurrentDraftChangesFailClosed() throws Exception {
        when(entities.requireAuthorizedDataSource(10L)).thenThrow(io.forgetdm.common.ApiException.forbidden("Source not authorized"));
        assertThrows(Exception.class,()->propose("MASK")); verifyNoInteractions(connections);
        doReturn(source).when(entities).requireAuthorizedDataSource(10L);
        var changed=mock(EntityArchitectureService.WorkspaceResponse.class); when(changed.updatedAt()).thenReturn(stamp.plusSeconds(1));
        when(architectures.getWorkspace(9L)).thenReturn(workspace("DRAFT",List.of()),changed);
        assertThrows(Exception.class,()->propose("MASK")); verify(architectures,never()).saveDraft(anyLong(),any());
    }
    @Test void inventedSubsetValuesAndSqlOperatorsAreNotReady() {
        var invented=json.createArrayNode().addObject().put("id","s").put("column","STATUS").put("operator","EQ").put("value","SECRET_OTHER_STATUS");
        stubDecisions(json.createArrayNode().add(invented));
        assertEquals("REVIEW",propose("SUBSET").changes().get(0).status());
        invented.put("value","FAILED").put("operator","DROP"); stubDecisions(json.createArrayNode().add(invented));
        assertThrows(Exception.class,()->propose("SUBSET"));
    }
    @Test void apiKeyIsWriteOnlyAndNeverSerialized() throws Exception {
        assertFalse(json.writeValueAsString(request("MASK")).contains("fixture-session-key"));
        assertFalse(request("MASK").toString().contains("fixture-session-key"));
        assertEquals("fixture-key",json.readValue("{\"apiKey\":\"fixture-key\"}",EntityAiDesignService.Request.class).apiKey());
    }
    @Test void selectedSessionProviderAndCustomModelAreUsedWithoutGroqFallback() {
        var answer=json.createObjectNode().put("decisions","[]").put("needsReview",true).put("reason","Need clarification");
        when(model.complete(anyString(),anyString(),any(),isNull(),any(),anyString())).thenReturn(json.createObjectNode().put("content",answer.toString()));
        for(String provider:List.of("openai","groq")) {
            var r=selection("SESSION",provider,"custom-model-v2","fixture-session-key",true);
            var result=AccessContext.callAs(admin,null,()->service.propose(9L,r));
            assertEquals("REVIEW",result.changes().get(0).status());
            verify(model).complete(eq(provider),eq("custom-model-v2"),any(),isNull(),any(),eq("designer"));
        }
        verify(model,never()).completeStructured(anyString(),anyString(),any(),any(),anyString(),any());
        verifyNoInteractions(configured);
    }
    @Test void configuredLocalModelNeedsNoSessionKeyAndRetainsTypedValidation() {
        when(configured.execute(any(),any(),eq(false))).thenReturn(json.createObjectNode().put("decisions","[]").put("needsReview",true).put("reason","Clarify"));
        var r=selection("CONFIGURED","private-model","my-model",null,false);
        var result=AccessContext.callAs(admin,null,()->service.propose(9L,r));
        assertEquals("REVIEW",result.changes().get(0).status());
        verify(configured).validateAvailability(argThat(s->s.path("providerId").asText().equals("private-model")&&s.path("model").asText().equals("my-model")),eq(false));
        verify(configured).execute(argThat(s->s.path("input").path("mode").asText().equals("SUBSET")),any(),eq(false));
        verify(model,never()).completeStructured(anyString(),anyString(),any(),any(),anyString(),any());
        verify(model,never()).complete(anyString(),anyString(),any(),any(),any(),anyString());
    }
    @Test void configuredGenerationPayloadFitsTheSharedBoundedAiContract() throws Exception {
        try(var c=DriverManager.getConnection(url);var st=c.createStatement()) {
            st.execute("ALTER TABLE DEMO.CUSTOMERS ADD FIRST_NAME VARCHAR(120)");
            st.execute("ALTER TABLE DEMO.CUSTOMERS ADD LAST_NAME VARCHAR(120)");
        }
        when(configured.execute(any(),any(),eq(false))).thenAnswer(call->{
            ObjectNode step=call.getArgument(0); FlowAiTaskService.validateDefinition(step);
            var decisions=json.createArrayNode();
            for(var column:step.path("input").path("columns")) decisions.addObject().put("id",column.path("id").asText()).put("function","").put("confidence",0);
            return json.createObjectNode().put("decisions",decisions.toString()).put("needsReview",true).put("reason","Review");
        });
        var r=request("GENERATE");
        var selected=new EntityAiDesignService.Request(r.mode(),r.requirement(),r.tables(),r.version(),r.updatedAt(),false,null,"CONFIGURED","private","model");
        assertDoesNotThrow(()->AccessContext.callAs(admin,null,()->service.propose(9L,selected)));
    }
    @Test void unsupportedMissingOrUnavailableSelectionsFailBeforeSourceReads() {
        for(var r:List.of(selection("SESSION","unknown","model","fixture-key",true),selection(null,null,null,"fixture-key",true),selection("SESSION","groq","bad model id","fixture-key",true),selection("CONFIGURED","private","model","must-not-send",false)))
            assertThrows(Exception.class,()->AccessContext.callAs(admin,null,()->service.propose(9L,r)));
        doThrow(io.forgetdm.common.ApiException.bad("Selected model unavailable")).when(configured).validateAvailability(any(),anyBoolean());
        assertThrows(Exception.class,()->AccessContext.callAs(admin,null,()->service.propose(9L,selection("CONFIGURED","disabled","model",null,true))));
        verifyNoInteractions(connections); verifyNoInteractions(model);
    }
    @Test void catalogIncludesSessionAndConfiguredConnectionsWithoutCredentials() throws Exception {
        when(configured.modelViews()).thenReturn(Map.of("models",List.of(Map.of("providerId","private","model","local-model","label","Private AI","mode","LOCAL","available",true,"reason","Configured"))));
        var options=AccessContext.callAs(admin,null,()->service.modelOptions(9L));
        assertTrue(options.stream().anyMatch(o->o.providerId().equals("openai")&&o.connectionMode().equals("SESSION")));
        assertTrue(options.stream().anyMatch(o->o.providerId().equals("groq")&&o.connectionMode().equals("SESSION")));
        assertTrue(options.stream().anyMatch(o->o.providerId().equals("private")&&!o.hosted()&&o.models().equals(List.of("local-model"))));
        assertFalse(json.writeValueAsString(options).contains("apiKey"));
    }
    private EntityAiDesignService.Request selection(String connection,String provider,String modelId,String key,boolean consent) {
        var r=request("SUBSET");
        return new EntityAiDesignService.Request(r.mode(),r.requirement(),r.tables(),r.version(),r.updatedAt(),consent,key,connection,provider,modelId);
    }
    private void stubDecisions(JsonNode decisions) {
        var answer=json.createObjectNode().put("decisions",decisions.toString()).put("needsReview",false).put("reason","");
        doReturn(json.createObjectNode().put("content",answer.toString())).when(model).completeStructured(anyString(),anyString(),any(),any(),anyString(),any());
    }
}
