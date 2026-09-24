package io.forgetdm.teststudio;

import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TestSuiteDesignTest {
    static final String FEATURE = """
            @regression
            Feature: Withdrawals
              Background:
                Given an active account
              Rule: No overdraft
                Background:
                  Given balance is 1000
                @positive
                Scenario Outline: Withdraw <amount>
                  When I withdraw <amount>
                  Then balance is <balance>
                  Examples:
                    | amount | balance |
                    | 200    | 800     |
                    | 1000   | 0       |
            """;
    static ObjectNode suite(){return TestSuiteDesign.gherkin("Withdrawal tests","withdrawals.feature",FEATURE);}
    @Test void officialCompilerExpandsExamplesAndBothBackgroundsWithTraceability(){
        var suite=suite(); assertEquals(2,suite.path("cases").size()); var c=suite.path("cases").get(0);
        assertEquals("Withdraw 200",c.path("title").asText()); assertEquals(4,c.path("steps").size());
        assertEquals("an active account",c.path("steps").get(0).path("text").asText());
        assertEquals("balance is 1000",c.path("steps").get(1).path("text").asText());
        assertEquals("balance is 800",c.path("steps").get(3).path("text").asText());
        assertEquals("OUTCOME",c.path("steps").get(3).path("kind").asText());
        assertEquals("POSITIVE",c.path("polarity").asText()); assertEquals("REGRESSION",c.path("purposes").get(0).asText());
        assertEquals(2,c.path("sourceLines").size()); assertEquals(FEATURE,suite.path("source").path("text").asText());
        assertEquals(suite,suite());
    }
    @Test void preservesDataTableAndDocStringAndExpandsParameters(){
        String text="Feature: Payload\nScenario Outline: Request\n Given payload\n  \"\"\"json\n  {\"id\":\"<id>\"}\n  \"\"\"\n When attributes are\n  | id | <id> |\n Then accepted\n Examples:\n | id |\n | 42 |\n";
        var steps=TestSuiteDesign.gherkin("Payload","payload.feature",text).path("cases").get(0).path("steps");
        assertEquals("{\"id\":\"42\"}",steps.get(0).path("docString").asText());
        assertEquals("42",steps.get(1).path("table").get(0).get(1).asText());
    }
    @Test void rejectsBrokenAndEmptyFeatures(){
        assertThrows(ApiException.class,()->TestSuiteDesign.gherkin("x","x.feature","Scenario: missing feature\nGiven a thing"));
        assertThrows(ApiException.class,()->TestSuiteDesign.gherkin("x","x.feature","Feature: empty"));
        assertThrows(ApiException.class,()->TestSuiteDesign.gherkin("x","x.feature","Feature: x\nScenario Outline: empty\n Given <x>\n Then okay"));
    }
    @Test void missingOutcomeCannotBeReviewed(){
        var d=TestSuiteDesign.gherkin("x","x.feature","Feature: x\nScenario: incomplete\n Given state\n When action");
        assertFalse(d.path("cases").get(0).path("questions").isEmpty());
        ((ObjectNode)d.path("cases").get(0)).put("reviewStatus","REVIEWED"); assertThrows(ApiException.class,()->TestSuiteDesign.validate(d));
    }
    @Test void duplicateIdsAndOutOfRangeTraceReferencesFail(){
        var d=suite(); ((ObjectNode)d.path("cases").get(1)).put("id","TC-1"); assertThrows(ApiException.class,()->TestSuiteDesign.validate(d));
        var invalid=suite(); ((ObjectNode)invalid.path("cases").get(0)).putArray("sourceLines").add(9999); assertThrows(ApiException.class,()->TestSuiteDesign.validate(invalid));
    }
    @Test void overlappingClassificationsAreAllowedButUnknownOnesFail(){
        var d=suite(); var c=(ObjectNode)d.path("cases").get(0); c.putArray("objectives").add("API").add("PERFORMANCE");
        c.putArray("purposes").add("SMOKE").add("REGRESSION"); c.put("polarity","NEGATIVE"); assertDoesNotThrow(()->TestSuiteDesign.validate(d));
        c.put("reviewStatus","PASSED"); assertThrows(ApiException.class,()->TestSuiteDesign.validate(d));
    }
    @Test void suiteQuestionsBlockReview(){
        var d=suite(); ((ArrayNode)d.get("questions")).add("Which limit applies?"); ((ObjectNode)d.path("cases").get(0)).put("reviewStatus","REVIEWED");
        assertThrows(ApiException.class,()->TestSuiteDesign.validate(d));
    }
    @Test void supportsNonEnglishGherkin(){
        var d=TestSuiteDesign.gherkin("French","french.feature","# language: fr\nFonctionnalité: Compte\n Scénario: Solde\n  Soit un compte\n  Quand je consulte\n  Alors le solde est visible\n");
        assertEquals("fr",d.path("language").asText()); assertEquals("OUTCOME",d.path("cases").get(0).path("steps").get(2).path("kind").asText());
    }
}
