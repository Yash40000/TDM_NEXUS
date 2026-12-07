package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class DiscoveryRunHistoryTest {
    @Test void terminalHistorySurvivesServiceRecreationAndEnforcesOwnerVisibility() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:history"+System.nanoTime()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE data_sources(id BIGINT PRIMARY KEY)");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V138__source_schema_scope_and_scan_history.sql"))
                .execute(jdbc.getDataSource());
        var mapper = new ObjectMapper().findAndRegisterModules();
        var history = new DiscoveryRunHistory(jdbc, mapper);
        var snapshot = new DiscoveryJobService.JobSnapshot("disc-one", 1L,"APP","APP", Set.of("EMAIL"),Set.of("CLIENT"),"alice","FAILED",Instant.now(),Instant.now(),1,1,null,null,2,100,"driver exposed source","secret-original-value", List.of(),false,0,List.of());
        history.save(snapshot);
        history.save(snapshot);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM discovery_run_history", Integer.class));
        assertFalse(jdbc.queryForObject("SELECT snapshot_json FROM discovery_run_history",String.class).contains("secret-original-value"));
        var restarted = new DiscoveryRunHistory(jdbc,mapper);
        assertTrue(restarted.list().isEmpty());
        var alice = new AccessPrincipal(1L,"alice","Alice",Set.of(),Set.of());
        AccessContext.callAs(alice,null,()->{
            assertEquals(2,restarted.find("disc-one").orElseThrow().findings());
            assertEquals(1,restarted.list(1L,"app").size());
            assertTrue(restarted.list(2L,null).isEmpty());
            assertNull(restarted.find("disc-one").orElseThrow().error());
            return null;
        });
        var admin = new AccessPrincipal(2L,"admin","Admin",Set.of(),Set.of("admin.all"));
        AccessContext.callAs(admin,null,()->{assertEquals(1,restarted.list().size());return null;});
    }
}
