package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.MaskingEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in integration test: creates and RETAINS a fictional demo for manual inspection. */
@EnabledIfEnvironmentVariable(named="FORGE_TEMENOS_DEMO_TEST_URL",matches=".+")
class TemenosConnectedDatabaseTest {
    @Test void installInspectExtractAndRejectOverwrite() throws Exception {
        try(var c=DriverManager.getConnection(System.getenv("FORGE_TEMENOS_DEMO_TEST_URL"),System.getenv("FORGE_TEMENOS_DEMO_TEST_USER"),System.getenv("FORGE_TEMENOS_DEMO_TEST_PASSWORD"))){
            var d=TemenosDemoDatabase.install(c,1L,System.getenv("FORGE_TEMENOS_DEMO_TEST_SCHEMA"),System.getenv("FORGE_TEMENOS_DEMO_TEST_PREFIX"));
            for(var t:d.tables()) {
                var inspection=TemenosWorkspaceJdbc.inspect(c,t);
                assertEquals(64,inspection.fingerprint().length());
                assertEquals(3,inspection.candidates().stream().filter(f->"CANDIDATE".equals(f.kind())).count(),inspection.toString());
            }
            var result=TemenosWorkspace.execute(d,TemenosWorkspaceJdbc.read(c,d),new MaskingEngine("fictional-integration-test-secret"));
            assertEquals(Map.of("CUSTOMER",1,"ACCOUNT",2,"TRANSACTION",2),result.counts());
            assertFalse(result.sourceModified());
            assertThrows(IllegalArgumentException.class,()->TemenosDemoDatabase.install(c,1L,System.getenv("FORGE_TEMENOS_DEMO_TEST_SCHEMA"),System.getenv("FORGE_TEMENOS_DEMO_TEST_PREFIX")));
        }
    }
}
