package io.forgetdm.businessentity;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BusinessEntityExecutionLogMigrationTest {
    @Test
    void appliesV97WithQueryableColumnsIndexesAndForeignKeyLifecycle() {
        String url = "jdbc:h2:mem:be_execution_logs_v97_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table business_entities (id bigint primary key)");
        jdbc.execute("create table be_entity_execution_plans (id bigint primary key)");
        jdbc.execute("create table be_execution_plan_runs (id bigint primary key)");

        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V97__business_entity_execution_logs.sql")).execute(dataSource);

        Set<String> columns = Set.copyOf(jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'be_execution_log_events'",
                String.class));
        assertTrue(columns.containsAll(Set.of(
                "id", "entity_id", "execution_plan_id", "execution_run_id", "engine", "engine_run_id",
                "scope_type", "application_slice", "table_name", "event_type", "level", "status",
                "message", "error_code", "error_reference", "context_json", "occurred_at")));

        Set<String> indexes = Set.copyOf(jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'be_execution_log_events'",
                String.class));
        assertTrue(indexes.containsAll(Set.of(
                "idx_be_exec_log_plan_cursor", "idx_be_exec_log_plan_scope",
                "idx_be_exec_log_engine_run", "idx_be_exec_log_retention")));

        jdbc.update("insert into business_entities(id) values (1)");
        jdbc.update("insert into be_entity_execution_plans(id) values (10)");
        jdbc.update("insert into be_execution_plan_runs(id) values (100)");
        jdbc.update("insert into be_execution_log_events "
                        + "(entity_id, execution_plan_id, execution_run_id, engine, engine_run_id, scope_type, "
                        + "event_type, level, message) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                1L, 10L, 100L, "SYNTHETIC", "run-100", "APPLICATION",
                "APPLICATION_QUEUED", "INFO", "Queued");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into be_execution_log_events "
                        + "(entity_id, execution_plan_id, scope_type, event_type, level, message) "
                        + "values (999, 10, 'COORDINATOR', 'INVALID', 'ERROR', 'Invalid parent')"));

        jdbc.update("delete from be_execution_plan_runs where id = 100");
        assertNull(jdbc.queryForObject(
                "select execution_run_id from be_execution_log_events where engine_run_id = 'run-100'",
                Long.class));

        jdbc.update("delete from be_entity_execution_plans where id = 10");
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from be_execution_log_events", Integer.class));
    }
}
