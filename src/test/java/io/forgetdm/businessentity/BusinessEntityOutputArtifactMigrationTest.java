package io.forgetdm.businessentity;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Durable-output contract for Entity Architecture file targets. */
class BusinessEntityOutputArtifactMigrationTest {

    @Test
    void appliesV98WithEncryptedVaultMetadataExpiryAndParentLifecycle() {
        String url = "jdbc:h2:mem:be_output_artifacts_v98_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table business_entities (id bigint primary key)");
        jdbc.execute("create table be_entity_execution_plans (id bigint primary key)");
        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V98__business_entity_output_artifacts.sql")).execute(dataSource);

        Map<String, Boolean> columns = jdbc.query(
                "select column_name, is_nullable from information_schema.columns "
                        + "where table_name = 'be_execution_output_artifacts'",
                rs -> {
                    Map<String, Boolean> result = new java.util.LinkedHashMap<>();
                    while (rs.next()) result.put(rs.getString(1), "YES".equalsIgnoreCase(rs.getString(2)));
                    return result;
                });
        assertTrue(columns.keySet().containsAll(Set.of(
                "id", "entity_id", "execution_plan_id", "engine_run_id",
                "application_slice", "application_label", "target_type",
                "file_name", "content_type", "storage_key", "key_salt", "payload_iv",
                "sha256", "size_bytes", "row_count", "status", "expires_at",
                "created_by", "created_at", "delivery_status", "http_status",
                "delivered_rows", "delivery_attempts", "endpoint_host", "error_reference")));

        // The API may expose these values, but never raw payload bytes or cleartext rows from the DB.
        assertTrue(columns.keySet().stream().noneMatch(name -> Set.of(
                "content", "payload", "payload_bytes", "cleartext").contains(name)));
        for (String required : List.of("entity_id", "execution_plan_id", "target_type",
                "file_name", "content_type", "storage_key", "key_salt", "payload_iv",
                "sha256", "size_bytes", "status", "expires_at", "created_by", "created_at")) {
            assertEquals(Boolean.FALSE, columns.get(required), required + " must be required");
        }

        Set<String> indexedColumns = Set.copyOf(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'be_execution_output_artifacts'",
                String.class));
        assertTrue(indexedColumns.contains("execution_plan_id"), "artifact lookup must be indexed by plan");
        assertTrue(indexedColumns.contains("expires_at"), "expiry cleanup must not scan the full table");

        jdbc.update("insert into business_entities(id) values (1)");
        jdbc.update("insert into be_entity_execution_plans(id) values (10)");
        jdbc.update("insert into be_execution_output_artifacts "
                        + "(entity_id, execution_plan_id, engine_run_id, application_slice, "
                        + "target_type, file_name, content_type, storage_key, key_salt, payload_iv, "
                        + "sha256, size_bytes, row_count, status, expires_at, created_by) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, dateadd('DAY', 7, current_timestamp), ?)",
                1L, 10L, "run-100", "core-banking", "CSV",
                "customers.csv", "text/csv", "opaque-output-100.vault", "00".repeat(16),
                "11".repeat(12), "22".repeat(32), 128L, 3L, "READY", "architect");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into be_execution_output_artifacts "
                        + "(entity_id, execution_plan_id, target_type, file_name, content_type, storage_key, "
                        + "key_salt, payload_iv, sha256, size_bytes, status, expires_at, created_by) "
                        + "values (1, 10, 'CSV', 'duplicate.csv', 'text/csv', 'opaque-output-100.vault', "
                        + "?, ?, ?, 1, 'READY', dateadd('DAY', 7, current_timestamp), 'architect')",
                "00".repeat(16), "11".repeat(12), "22".repeat(32)),
                "one encrypted vault object must not have ambiguous artifact metadata");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into be_execution_output_artifacts "
                        + "(entity_id, execution_plan_id, target_type, file_name, content_type, storage_key, "
                        + "key_salt, payload_iv, sha256, size_bytes, status, expires_at, created_by) "
                        + "values (1, 10, 'DATABASE', 'not-an-artifact.bin', 'application/octet-stream', "
                        + "'opaque-database.vault', ?, ?, ?, 1, 'READY', "
                        + "dateadd('DAY', 7, current_timestamp), 'architect')",
                "00".repeat(16), "11".repeat(12), "22".repeat(32)),
                "database routes must not masquerade as downloadable artifacts");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into be_execution_output_artifacts "
                        + "(entity_id, execution_plan_id, target_type, file_name, content_type, storage_key, "
                        + "key_salt, payload_iv, sha256, size_bytes, row_count, status, expires_at, created_by) "
                        + "values (1, 10, 'CSV', 'negative.csv', 'text/csv', 'opaque-negative.vault', "
                        + "?, ?, ?, 1, -1, 'READY', dateadd('DAY', 7, current_timestamp), 'architect')",
                "00".repeat(16), "11".repeat(12), "22".repeat(32)),
                "row-count evidence cannot be negative");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into be_execution_output_artifacts "
                        + "(entity_id, execution_plan_id, target_type, file_name, content_type, "
                        + "storage_key, key_salt, payload_iv, sha256, size_bytes, status, expires_at, created_by) "
                        + "values (999, 10, 'CSV', 'bad.csv', 'text/csv', 'opaque-bad.vault', "
                        + "?, ?, ?, 1, 'READY', dateadd('DAY', 7, current_timestamp), 'architect')",
                "00".repeat(16), "11".repeat(12), "22".repeat(32)));

        jdbc.update("delete from be_entity_execution_plans where id = 10");
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from be_execution_output_artifacts", Integer.class));
    }
}
