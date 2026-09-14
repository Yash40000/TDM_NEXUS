package io.forgetdm.ai.requirement;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequirementAnalysisMigrationTest {

    @Test
    void v102PersistsImmutableFulfillmentAttemptsAndEnforcesGovernedContract() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_v102_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.execute("create table business_entities(id bigint primary key)");
        jdbc.execute("create table be_entity_execution_plans(id bigint primary key)");
        jdbc.update("insert into forge_users(id) values (1),(2)");
        jdbc.update("insert into business_entities(id) values (50)");
        jdbc.update("insert into be_entity_execution_plans(id) values (70),(71)");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V99__agent_requirement_studio.sql"),
                new ClassPathResource("db/migration/V101__requirement_hosted_ai_evidence.sql"),
                new ClassPathResource("db/migration/V102__requirement_fulfillments.sql")).execute(dataSource);

        long requestId = request(jdbc, 1, "requester");
        long revisionId = revision(jdbc, requestId, 1, 1, "a".repeat(64));
        Object[] base = {requestId, revisionId, 1, "a".repeat(64), "DR-1", 50L, "Customer entity",
                3, "b".repeat(64), 25L, "{}", "[]", "XLSX", "{}", "c".repeat(64)};
        jdbc.update("""
                insert into forge_ai_requirement_fulfillments(
                    request_id,revision_id,revision_no,revision_fingerprint,data_requirement_id,
                    entity_id,entity_name,architecture_version,architecture_fingerprint,root_record_count,
                    criteria_overlay_json,table_criteria_json,output_format,output_contract_json,
                    contract_fingerprint,execution_plan_id,attempt_no,status,created_by_user_id,created_by)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,'FAILED',1,'requester')
                """, append(base, 70L));
        long failedId = jdbc.queryForObject(
                "select max(id) from forge_ai_requirement_fulfillments", Long.class);
        jdbc.update("""
                insert into forge_ai_requirement_fulfillments(
                    request_id,revision_id,revision_no,revision_fingerprint,data_requirement_id,
                    entity_id,entity_name,architecture_version,architecture_fingerprint,root_record_count,
                    criteria_overlay_json,table_criteria_json,output_format,output_contract_json,
                    contract_fingerprint,execution_plan_id,attempt_no,parent_fulfillment_id,status,
                    created_by_user_id,created_by)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,2,?,'READY',1,'requester')
                """, append(base, 71L, failedId));

        assertEquals(2, jdbc.queryForObject(
                "select max(attempt_no) from forge_ai_requirement_fulfillments where request_id=?",
                Integer.class, requestId));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                insert into forge_ai_requirement_fulfillments(
                    request_id,revision_id,revision_no,revision_fingerprint,data_requirement_id,
                    entity_id,entity_name,architecture_version,architecture_fingerprint,root_record_count,
                    criteria_overlay_json,table_criteria_json,output_format,output_contract_json,
                    contract_fingerprint,execution_plan_id,attempt_no,status,created_by_user_id,created_by)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,2,'READY',1,'requester')
                """, append(base, 71L)), "an attempt number cannot be duplicated for one contract");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "update forge_ai_requirement_fulfillments set operation_type='EXTRACT_ONLY' where id=?", failedId),
                "requester extraction must execute through the publisher-protected SUBSET_MASK operation");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "update forge_ai_requirement_fulfillments set operation_type='SYNTHETIC' where id=?", failedId));
        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V103__requirement_generation_fulfillments.sql")).execute(dataSource);
        assertEquals(2, jdbc.queryForObject("select count(*) from forge_ai_requirement_fulfillments "
                + "where operation_type='SUBSET_MASK'", Integer.class), "upgrade preserves prior extraction evidence");
        jdbc.update("update forge_ai_requirement_fulfillments set operation_type='SYNTHETIC' where id=?", failedId);
        assertEquals("SYNTHETIC", jdbc.queryForObject("select operation_type from forge_ai_requirement_fulfillments "
                + "where id=?", String.class, failedId));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "update forge_ai_requirement_fulfillments set operation_type='EXTRACT_ONLY' where id=?", failedId),
                "generation support must not enable unprotected passthrough execution");
    }

    @Test
    void v99CreatesImmutableRevisionDecisionAndSameRequestEvidenceContracts() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_v99_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.update("insert into forge_users(id) values (1),(2),(3)");
        jdbc.update("insert into forge_groups(id) values (10)");

        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V99__agent_requirement_studio.sql"),
                new ClassPathResource("db/migration/V101__requirement_hosted_ai_evidence.sql")).execute(dataSource);

        Set<String> tables = Set.copyOf(jdbc.queryForList(
                "select table_name from information_schema.tables where table_name like 'forge_ai_requirement%'",
                String.class));
        assertTrue(tables.containsAll(Set.of("forge_ai_requirement_requests", "forge_ai_requirement_revisions",
                "forge_ai_requirement_events", "forge_ai_requirement_decisions",
                "forge_ai_requirement_feedback", "forge_ai_requirement_learning_candidates")));

        long first = request(jdbc, 1, "first-owner");
        long firstRevision = revision(jdbc, first, 1, 1, "a".repeat(64));
        long second = request(jdbc, 2, "second-owner");
        long secondRevision = revision(jdbc, second, 2, 2, "b".repeat(64));

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "update forge_ai_requirement_revisions set ai_mode='HOSTED' where id=?", firstRevision),
                "hosted mode requires durable consent evidence");
        jdbc.update("update forge_ai_requirement_revisions set ai_mode='HOSTED'," +
                        "hosted_egress_approved=true,redaction_status='HOSTED_EGRESS_APPROVED'," +
                        "content_classification='CONFIDENTIAL' where id=?", firstRevision);
        assertEquals("HOSTED", jdbc.queryForObject(
                "select ai_mode from forge_ai_requirement_revisions where id=?", String.class, firstRevision));

        assertThrows(DataIntegrityViolationException.class,
                () -> revision(jdbc, first, 2, 1, "not-a-sha256"),
                "hashes must be lowercase SHA-256 hex");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                        "insert into forge_ai_requirement_feedback(" +
                                "request_id,revision_no,labels_json,submitted_by,submitted_by_user_id) values(?,2,'[]','owner',1)", first),
                "feedback must reference a revision from the same request");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                        "insert into forge_ai_requirement_learning_candidates(" +
                                "request_id,revision_id,candidate_json,proposed_by,proposed_by_user_id) values(?,?,'{}','owner',1)",
                        first, secondRevision),
                "a candidate cannot mix request and revision identities");

        jdbc.update("insert into forge_ai_requirement_decisions(" +
                        "request_id,revision_id,revision_no,expected_revision_no,plan_fingerprint," +
                        "decision,decided_by,decided_by_user_id) values(?,?,?,?,?,'APPROVE','checker',2)",
                first, firstRevision, 1, 1, "a".repeat(64));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                        "insert into forge_ai_requirement_decisions(" +
                                "request_id,revision_id,revision_no,expected_revision_no,plan_fingerprint," +
                                "decision,decided_by,decided_by_user_id) values(?,?,?,?,?,'REJECT','other',3)",
                        first, firstRevision, 1, 1, "a".repeat(64)),
                "one immutable revision can receive only one decision");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                        "insert into forge_ai_requirement_decisions(" +
                                "request_id,revision_id,revision_no,expected_revision_no,plan_fingerprint," +
                                "decision,decided_by,decided_by_user_id) values(?,?,?,?,?,'APPROVE','checker',2)",
                        second, secondRevision, 2, 1, "b".repeat(64)),
                "decision expectedRevisionNo must equal the reviewed revision");

        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("delete from forge_ai_requirement_requests where id=?", first),
                "immutable revision and decision history must not cascade away");
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from forge_ai_requirement_revisions where request_id=?", Integer.class, first));
    }

    private static long request(JdbcTemplate jdbc, long ownerId, String actor) {
        jdbc.update("insert into forge_ai_requirement_requests(" +
                        "title,source_type,source_verification_status,status,active_revision_no," +
                        "owner_user_id,visibility,created_by) values(?, 'MANUAL','MANUAL_ATTESTED','DRAFT',1,?,'PRIVATE',?)",
                "Requirement " + actor, ownerId, actor);
        return jdbc.queryForObject("select max(id) from forge_ai_requirement_requests", Long.class);
    }

    private static long revision(JdbcTemplate jdbc, long requestId, int revisionNo,
                                 long actorId, String hash) {
        jdbc.update("insert into forge_ai_requirement_revisions(" +
                        "request_id,revision_no,revision_status,source_hash,source_content,analysis_json," +
                        "plan_fingerprint,material_reason,created_by,created_by_user_id) " +
                        "values(?,?,'DRAFT',?,'bounded untrusted requirement content','{}',?,'test','owner',?)",
                requestId, revisionNo, hash, hash, actorId);
        return jdbc.queryForObject("select max(id) from forge_ai_requirement_revisions", Long.class);
    }

    private static Object[] append(Object[] base, Object... values) {
        Object[] out = java.util.Arrays.copyOf(base, base.length + values.length);
        System.arraycopy(values, 0, out, base.length, values.length);
        return out;
    }
}
