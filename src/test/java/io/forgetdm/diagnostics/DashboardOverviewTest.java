package io.forgetdm.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DashboardOverviewTest {
    JdbcTemplate jdbc;
    RunDiagnostics logs;
    final AccessPrincipal admin = new AccessPrincipal(1L, "admin", "Admin", Set.of(), Set.of("admin.all"));
    final AccessPrincipal owner = new AccessPrincipal(2L, "owner", "Owner", Set.of(), Set.of("audit.read", "provision.read"));
    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:dashboard_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", "sa", "");
        ds.setUrl(ds.getUrl() + ";DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V116__persistent_run_diagnostics.sql")).execute(ds);
        jdbc = new JdbcTemplate(ds); logs = new RunDiagnostics(jdbc, new ObjectMapper(), new DataSourceTransactionManager(ds));
    }
    void run(String module, String id, Long user, String status) { logs.emit(module, id, user, "RUN_ACTIVITY", "INFO", status, Map.of("table", "CUSTOMER"), null); }
    Map<String,Object> overview(AccessPrincipal user, int days, String module, String search, String category, int offset) {
        return AccessContext.callAs(user, null, () -> logs.overview(days, module, search, category, offset));
    }
    @Test void fullWindowCountsNotPageCountsAndNoRepeatedEventCounting() {
        for (int i = 0; i < 31; i++) run("PROVISION", "job-"+i, 2L, "COMPLETED");
        run("PROVISION", "job-0", 2L, "COMPLETED");
        var result = overview(owner, 7, null, null, "ALL", 0);
        assertEquals(31L, result.get("total"));
        assertEquals(31L, ((Map<?,?>)result.get("counts")).get("COMPLETED"));
        assertEquals(25, ((List<?>)result.get("runs")).size());
        assertEquals(true, result.get("hasMore"));
        var second = overview(owner,7,null,null,"ALL",25);
        assertEquals(6, ((List<?>)second.get("runs")).size()); assertEquals(false,second.get("hasMore"));
    }
    @Test void scopesCountsAndEvidenceByOwnerAndModulePermission() {
        run("PROVISION","mine",2L,"FAILED"); run("PROVISION","other",3L,"FAILED"); run("GENERATION","hidden",2L,"COMPLETED"); run("TEMENOS","admin-only",null,"FAILED");
        var result=overview(owner,7,null,null,"ALL",0);
        assertEquals(1L,result.get("total")); assertFalse(result.toString().contains("hidden")); assertFalse(result.containsKey("logging"));
        assertEquals(4L,overview(admin,7,null,null,"ALL",0).get("total"));
        assertEquals(0L,overview(owner,7,"GENERATION",null,"ALL",0).get("total"));
    }
    @Test void staleUncertainAndPartialOutcomesNeverBecomeSuccess() {
        run("PROVISION","stale",2L,"RUNNING");
        jdbc.update("UPDATE diagnostic_run SET updated_at=?",Timestamp.from(Instant.now().minusSeconds(1000)));
        run("PROVISION","fresh",2L,"RUNNING"); run("PROVISION","uncertain",2L,"UNKNOWN_OUTCOME"); run("PROVISION","partial",2L,"PARTIAL_FAILED");
        run("PROVISION","approval",2L,"AWAITING_APPROVAL"); run("PROVISION","unrecognized",2L,"SURPRISE");
        var result=overview(owner,7,null,null,"ATTENTION",0);
        assertEquals(3L,((Map<?,?>)result.get("counts")).get("ATTENTION"));
        assertEquals(1L,((Map<?,?>)result.get("counts")).get("ACTIVE"));
        assertEquals(1L,((Map<?,?>)result.get("counts")).get("APPROVAL"));
        assertEquals(0L,((Map<?,?>)result.get("counts")).get("COMPLETED"));
        assertTrue(result.toString().contains("stale=true"));
    }
    @Test void entityPlanActivityIsNotACertifiedRelease() {
        run("ENTITY","plan-1",null,"COMPLETED");
        var result=overview(admin,7,null,null,"ALL",0);
        assertEquals(1L,((Map<?,?>)result.get("counts")).get("OTHER"));
        assertEquals(0L,((Map<?,?>)result.get("counts")).get("COMPLETED"));
        run("ENTITY","plan-2",null,"PARTIAL_FAILED");
        assertEquals(1L,((Map<?,?>)overview(admin,7,null,null,"ALL",0).get("counts")).get("ATTENTION"));
    }
    @Test void timeWindowLiteralSearchAndInvalidInputs() {
        run("PROVISION","old",2L,"COMPLETED");
        jdbc.update("UPDATE diagnostic_run SET updated_at=?",Timestamp.from(Instant.now().minusSeconds(9*86400)));
        run("PROVISION","new_100%",2L,"COMPLETED"); run("PROVISION","new_other",2L,"FAILED");
        assertEquals(2L,overview(owner,7,null,null,"ALL",0).get("total"));
        assertEquals(3L,overview(owner,30,null,null,"ALL",0).get("total"));
        assertEquals(1L,overview(owner,30,null,"_100%","ALL",0).get("total"));
        assertThrows(ApiException.class,()->overview(owner,365,null,null,"ALL",0));
        assertThrows(ApiException.class,()->overview(owner,7,null,null,"SUCCESS",0));
        var unauthorized=new AccessPrincipal(2L,"owner","Owner",Set.of(),Set.of("dashboard.read"));
        assertThrows(ApiException.class,()->overview(unauthorized,7,null,null,"ALL",0));
    }
    @Test void payloadAndDeveloperDetailsAreNotReturnedInOverview() {
        logs.emit("PROVISION","failed",2L,"RUN_FAILED","ERROR","FAILED",Map.of("payload","private-data","password","secret"),new IllegalStateException("secret exception"));
        String result=overview(admin,7,null,null,"ALL",0).toString();
        assertFalse(result.contains("secret")); assertFalse(result.contains("private-data")); assertFalse(result.contains("diagnostic_json"));
        assertTrue(result.contains("error_reference"));
    }
}
