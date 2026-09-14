package io.forgetdm.ai.requirement.connector;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.Set;
import java.sql.Timestamp;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequirementConnectorMigrationTest {
    @Test
    void v100PinsConfigRevisionPreviewAndImportedSourceWithoutCascade() {
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_connector_v100_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.update("insert into forge_users(id) values (1),(2)");
        jdbc.update("insert into forge_groups(id) values (10)");
        ResourceDatabasePopulator migrations = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V99__agent_requirement_studio.sql"),
                new ClassPathResource("db/migration/V100__agent_requirement_connectors.sql"),
                new ClassPathResource("db/migration/V101__requirement_hosted_ai_evidence.sql"));
        migrations.execute(source);

        Set<String> tables = Set.copyOf(jdbc.queryForList(
                "select table_name from information_schema.tables where table_name like 'forge_ai_requirement%connector%' " +
                        "or table_name='forge_ai_requirement_source_snapshots'", String.class));
        assertTrue(tables.containsAll(Set.of("forge_ai_requirement_connector_configs",
                "forge_ai_requirement_connector_config_revisions", "forge_ai_requirement_connector_preview_leases",
                "forge_ai_requirement_connector_previews",
                "forge_ai_requirement_source_snapshots")));

        jdbc.update("insert into forge_ai_requirement_requests(title,source_type,source_provider," +
                        "source_external_id,source_verification_status,status,active_revision_no,owner_user_id," +
                        "visibility,created_by) values('Imported','API','JIRA_CLOUD','RET-1','API_VERIFIED'," +
                        "'DRAFT',1,1,'PRIVATE','owner')");
        long requestId = jdbc.queryForObject("select max(id) from forge_ai_requirement_requests", Long.class);
        jdbc.update("insert into forge_ai_requirement_revisions(request_id,revision_no,revision_status," +
                        "source_revision,source_hash,source_content,analysis_json,plan_fingerprint,material_reason," +
                        "created_by,created_by_user_id) values(?,1,'DRAFT','9',?,'bounded imported source content'," +
                        "'{}',?,'import','owner',1)", requestId, "a".repeat(64), "b".repeat(64));

        jdbc.update("insert into forge_ai_requirement_connector_configs(current_version,enabled,owner_user_id," +
                "visibility,created_by,created_by_user_id,updated_by,updated_by_user_id) " +
                "values(1,true,1,'PRIVATE','owner',1,'owner',1)");
        long connectorId = jdbc.queryForObject("select max(id) from forge_ai_requirement_connector_configs", Long.class);
        jdbc.update("insert into forge_ai_requirement_connector_config_revisions(connector_id,version_no," +
                        "connector_name,provider,base_url,auth_mode,credential_alias,config_fingerprint," +
                        "created_by,created_by_user_id) values(?,1,'Jira','JIRA_CLOUD','https://jira.example.com'," +
                        "'BEARER','JIRA_READ',?,'owner',1)", connectorId, "c".repeat(64));
        jdbc.update("insert into forge_ai_requirement_connector_previews(token_hash,connector_id,connector_version," +
                        "provider,selector_hash,config_fingerprint,normalized_items_json,item_count,pages_fetched," +
                        "truncated,verification_status,owner_user_id,owner_slot,visibility,created_by,created_by_user_id,expires_at) " +
                        "values(?,?,?,?,? ,?,'[{}]',1,1,false,'API_VERIFIED',1,1,'PRIVATE','owner',1,?)",
                "d".repeat(64), connectorId, 1, "JIRA_CLOUD", "e".repeat(64), "c".repeat(64),
                Timestamp.from(Instant.now().plusSeconds(900)));
        jdbc.update("insert into forge_ai_requirement_source_snapshots(request_id,revision_no,connector_id," +
                        "connector_version,provider,external_id,provider_revision,source_hash,remote_item_hash," +
                        "selector_hash,config_fingerprint,normalization_schema,verification_status,retrieved_at," +
                        "retrieved_by,retrieved_by_user_id) values(?,1,?,1,'JIRA_CLOUD','RET-1','9',?,?,?,? ," +
                        "'requirement-connector.v1','API_VERIFIED',CURRENT_TIMESTAMP,'owner',1)",
                requestId, connectorId, "a".repeat(64), "f".repeat(64), "e".repeat(64), "c".repeat(64));

        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("delete from forge_ai_requirement_connector_configs where id=?", connectorId));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("delete from forge_ai_requirement_requests where id=?", requestId));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into forge_ai_requirement_connector_previews(token_hash,provider,selector_hash," +
                        "normalized_items_json,item_count,pages_fetched,truncated,verification_status,owner_user_id," +
                        "owner_slot,visibility,created_by,created_by_user_id,expires_at) values(?, 'NORMALIZED_IMPORT', ?," +
                        "'[{}]',1,0,false,'API_VERIFIED',1,2,'PRIVATE','owner',1,CURRENT_TIMESTAMP)",
                "1".repeat(64), "2".repeat(64)));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into forge_ai_requirement_connector_previews(token_hash,provider,selector_hash," +
                        "normalized_items_json,item_count,pages_fetched,truncated,verification_status,owner_user_id," +
                        "owner_slot,visibility,created_by,created_by_user_id,expires_at) values(?, 'NORMALIZED_IMPORT', ?," +
                        "'[{}]',1,0,false,'API_UNVERIFIED',2,1,'PRIVATE','owner',2,?)",
                "z".repeat(64), "2".repeat(64), Timestamp.from(Instant.now().plusSeconds(900))));
        assertEquals("API_VERIFIED", jdbc.queryForObject(
                "select source_verification_status from forge_ai_requirement_requests where id=?",
                String.class, requestId));
    }
}
