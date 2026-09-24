package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BankingDataEngineTest {
    private BankingDataEngine.Config config(){return new BankingDataEngine.Config(10,3,2,20,"2024-02-29","INR");}
    private BankingDataEngine.Result generate(){return BankingDataEngine.generate(config(),"00000000-0000-0000-0000-000000000001",1,"seed","00000000-0000-0000-0000-000000000002");}
    @Test void repeatabilityRelationshipsAndFailedTransactionsHaveEvidence(){
        var result=generate();assertEquals(result,generate());
        assertEquals("PASSED",result.snapshot().path("evidence").path("ledgerBalances").asText());
        assertEquals(120,result.snapshot().path("evidence").path("failedTransactions").asInt());
        assertEquals(result.sha256(),ScenarioDataEngine.hash(result.output()));
    }
    @Test void independentVerifierRejectsBadKeysDatesAndLedger(){
        var root=generate().snapshot();var account=(ObjectNode)root.path("customers").get(0).path("accounts").get(0);
        account.put("customerId","wrong");assertThrows(ApiException.class,()->BankingDataEngine.verify(root));
        var root2=generate().snapshot();((ObjectNode)root2.path("customers").get(0).path("accounts").get(0)).put("closingBalance",0);
        assertThrows(ApiException.class,()->BankingDataEngine.verify(root2));
        var root3=generate().snapshot();((ObjectNode)root3.path("customers").get(0).path("accounts").get(0).path("cards").get(0)).put("issuedOn","2090-01-01");
        assertThrows(ApiException.class,()->BankingDataEngine.verify(root3));
    }
    @Test void invalidCountsCurrencyAndCalendarFailBeforeGeneration(){
        assertThrows(ApiException.class,()->BankingDataEngine.validate(new BankingDataEngine.Config(1000,3,2,20,"2026-09-23","USD")));
        assertThrows(ApiException.class,()->BankingDataEngine.validate(new BankingDataEngine.Config(1,1,1,1,"2026-02-30","USD")));
        assertThrows(ApiException.class,()->BankingDataEngine.validate(new BankingDataEngine.Config(1,1,1,1,"2026-09-23","JPY")));
        assertThrows(ApiException.class,()->BankingDataEngine.generate(config(),"00000000-0000-0000-0000-000000000001",1_000_000_000,"seed","00000000-0000-0000-0000-000000000002"));
    }
}
