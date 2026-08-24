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
    void v99CreatesImmutableRevisionDecisionAndSameRequestEvidenceContracts() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:requirement_v99_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table forge_users(id bigint primary key)");
        jdbc.execute("create table forge_groups(id bigint primary key)");
        jdbc.update("insert into forge_users(id) values (1),(2),(3)");
        jdbc.update("insert into forge_groups(id) values (10)");

        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V99__agent_requirement_studio.sql")).execute(dataSource);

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
}
