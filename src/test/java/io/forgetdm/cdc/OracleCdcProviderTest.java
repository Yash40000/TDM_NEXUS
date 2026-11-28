package io.forgetdm.cdc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OracleCdcProviderTest {

    @Test
    void oracle11GuidanceDoesNotRecommendUnsupportedLogMiningPrivilege() {
        String guidance = OracleCdcProvider.logMinerGrantGuidance(11, "TEMENOS_TDM");

        assertTrue(guidance.contains("Oracle 11g does not support GRANT LOGMINING"));
        assertTrue(guidance.contains("GRANT SELECT ANY TRANSACTION TO TEMENOS_TDM"));
        assertTrue(guidance.contains("GRANT SELECT ON SYS.V_$LOGMNR_CONTENTS TO TEMENOS_TDM"));
        assertFalse(guidance.contains("GRANT LOGMINING TO TEMENOS_TDM"));
    }

    @Test
    void modernOracleGuidanceIncludesLogMiningPrivilege() {
        String guidance = OracleCdcProvider.logMinerGrantGuidance(19, "CDC_USER");

        assertTrue(guidance.contains("GRANT LOGMINING TO CDC_USER"));
        assertTrue(guidance.contains("GRANT EXECUTE ON SYS.DBMS_LOGMNR TO CDC_USER"));
    }

    @Test
    void guidanceSanitizesTheConfiguredUsername() {
        String guidance = OracleCdcProvider.logMinerGrantGuidance(11, "CDC_USER; DROP USER X");

        assertFalse(guidance.contains("DROP USER"));
        assertTrue(guidance.contains("CDC_USERDROPUSERX"));
    }
    @Test void refusesRedoGapsAndIncludesContiguousCoverage(){
        var a=new java.math.BigDecimal("100");var b=new java.math.BigDecimal("200");var d=new java.math.BigDecimal("300");
        var ranges=java.util.List.of(new OracleCdcProvider.RedoRange("a",a,b),new OracleCdcProvider.RedoRange("b",b,d));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("a","b"),OracleCdcProvider.coveringLogs(ranges,a,new java.math.BigDecimal("250")));
        org.junit.jupiter.api.Assertions.assertThrows(io.forgetdm.common.ApiException.class,()->OracleCdcProvider.coveringLogs(ranges,new java.math.BigDecimal("90"),b));
        org.junit.jupiter.api.Assertions.assertThrows(io.forgetdm.common.ApiException.class,()->OracleCdcProvider.coveringLogs(ranges,a,d));
    }
    @Test void transactionIdentityIncludesAllComponents(){
        org.junit.jupiter.api.Assertions.assertNotEquals(OracleCdcProvider.transactionId(1,2,3),OracleCdcProvider.transactionId(1,3,3));
        org.junit.jupiter.api.Assertions.assertNotEquals(OracleCdcProvider.transactionId(1,2,3),OracleCdcProvider.transactionId(2,2,3));
        org.junit.jupiter.api.Assertions.assertThrows(io.forgetdm.common.ApiException.class,()->OracleCdcProvider.transactionId(65536,0,0));
    }
}
