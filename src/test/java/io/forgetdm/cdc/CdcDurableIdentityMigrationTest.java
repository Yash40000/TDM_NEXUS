package io.forgetdm.cdc;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.junit.jupiter.api.Assertions.*;

class CdcDurableIdentityMigrationTest {
    @Test
    void migrationPreservesLegacyHistoryAndCheckpointAndEnforcesOnlyQualifiedEventUniqueness() {
        DriverManagerDataSource database = new DriverManagerDataSource("jdbc:h2:mem:cdc-v104-" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(database);
        // Existing relevant V71 columns: migration is additive and does not reconstruct old events.
        jdbc.execute("create table cdc_capture(id bigint primary key, confirmed_lsn varchar(32), rows_captured bigint)");
        jdbc.execute("create table cdc_change(id bigint primary key, capture_id bigint not null, change_json text)");
        jdbc.update("insert into cdc_capture values(1,'0/20',2),(2,'0/40',0)");
        jdbc.update("insert into cdc_change values(1,1,'legacy-first'),(2,1,'legacy-second')");

        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V104__cdc_durable_batch_identity.sql")).execute(database);

        assertEquals("0/20", jdbc.queryForObject("select confirmed_lsn from cdc_capture where id=1", String.class));
        assertEquals("legacy", jdbc.queryForObject("select capture_epoch from cdc_capture where id=1", String.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from cdc_change where source_event_key is null", Integer.class));
        assertEquals("legacy-first", jdbc.queryForObject("select change_json from cdc_change where id=1", String.class));
        jdbc.update("insert into cdc_change(id,capture_id,source_event_key) values(3,1,'epoch:0/22:8:1')");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into cdc_change(id,capture_id,source_event_key) values(4,1,'epoch:0/22:8:1')"));
        assertDoesNotThrow(() -> jdbc.update(
                "insert into cdc_change(id,capture_id,source_event_key) values(5,2,'epoch:0/22:8:1'),(6,1,null),(7,1,null)"));
    }
}
