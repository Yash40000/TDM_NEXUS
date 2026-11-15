package io.forgetdm.guidewire;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class InsuranceLifecycleServiceTest {
    @TempDir Path temporary;

    @Test
    void savedApplicationRunSurvivesReloadAndDoesNotChangeTdmQaTables() {
        var database = new GuidewireDemoDatabase(temporary.resolve("insurance").toString());
        var service = new InsuranceLifecycleService(database, new ObjectMapper().findAndRegisterModules());
        assertEquals(false, service.catalog().get("installed"));
        service.install();
        assertEquals(0, database.jdbc().queryForObject("SELECT COUNT(*) FROM qa_cc.cc_form_request", Integer.class));
        var prepared = service.prepare("2");
        var executed = service.execute(prepared.id());
        assertEquals("COMPLETED", executed.status());
        var continuation = service.continueFrom(executed.id(), "3");
        assertEquals(executed.id(), continuation.parentRunId());
        assertEquals("COMPLETED", service.execute(continuation.id()).status());
        assertEquals(executed, service.execute(prepared.id()));
        assertEquals(executed, service.run(prepared.id()));
        assertEquals(2, service.history().size());
        assertEquals(0, database.jdbc().queryForObject("SELECT COUNT(*) FROM qa_pc.pc_policy", Integer.class));
        database.install();
        assertEquals(executed, service.run(prepared.id()));
    }

    @Test
    void fullCatalogueHasStoredIndividualRunsWithNoFailedValidation() {
        var database = new GuidewireDemoDatabase(temporary.resolve("all").toString());
        var service = new InsuranceLifecycleService(database, new ObjectMapper().findAndRegisterModules());
        service.install();
        var outcome = service.runCatalog();
        assertEquals(33, outcome.get("total"));
        assertEquals(33L, outcome.get("passed"));
        assertEquals(0L, outcome.get("failed"));
        assertEquals(33, database.jdbc().queryForObject("SELECT COUNT(*) FROM guidewire_lifecycle_run", Integer.class));
        assertEquals(0, database.jdbc().queryForObject("SELECT COUNT(*) FROM pc.pc_policy WHERE scenario_code LIKE 'LIFECYCLE%'", Integer.class));
    }
}
