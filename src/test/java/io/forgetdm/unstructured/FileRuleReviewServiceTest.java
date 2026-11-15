package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FileRuleReviewServiceTest {
    private JdbcTemplate jdbc;
    private FileRuleReviewService service;
    private UnstructuredProfileEntity profile;
    private final AccessPrincipal actor = new AccessPrincipal(7L, "reviewer", "Reviewer", Set.of(), Set.of("unstructured.run"));

    @BeforeEach
    void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:review_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE unstructured_masking_profiles(id BIGINT PRIMARY KEY,version_no INTEGER,rules_json TEXT,status VARCHAR(20))");
        jdbc.execute("CREATE TABLE unstructured_masking_jobs(id BIGINT PRIMARY KEY)");
        String sql;
        try (var resource = getClass().getResourceAsStream("/db/migration/V135__unstructured_file_rule_reviews.sql")) {
            assertNotNull(resource);
            sql = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String statement : sql.split(";")) if (!statement.isBlank()) jdbc.execute(statement);
        profile = new UnstructuredProfileEntity(); profile.setId(31L); profile.setName("Reviewed email");
        profile.setStatus("ACTIVE"); profile.setVersionNo(4);
        profile.setRulesJson("[{\"name\":\"Email\",\"piiType\":\"EMAIL\",\"pattern\":\"[A-Z]+@[A-Z]+\\\\.[A-Z]+\",\"function\":\"EMAIL\",\"selector\":\"\",\"enabled\":true}]");
        jdbc.update("INSERT INTO unstructured_masking_profiles(id,version_no,rules_json,status) VALUES(?,?,?,?)",
                31L, 4, profile.getRulesJson(), "ACTIVE");
        var profiles = mock(UnstructuredProfileRepository.class);
        when(profiles.findById(31L)).thenReturn(Optional.of(profile));
        service = new FileRuleReviewService(jdbc, new ObjectMapper(), profiles, mock(OwnershipGuard.class), 10000);
    }

    @Test
    void reviewRequiresEveryRuleAndCanBeConsumedOnlyOnce() {
        var file = upload("sample.json", "{\"email\":\"person@example.test\"}");
        AccessContext.callAs(actor, null, () -> {
            var review = service.inspect(31L, file);
            assertEquals("NATIVE_JSON", review.outputStrategy());
            assertEquals(1, review.rules().size());
            assertThrows(ApiException.class, () -> service.consume(review.id(), 31L, file, ""));
            service.consume(review.id(), 31L, file, "0");
            service.bindJob(review.id(), 99L);
            assertEquals(99L, jdbc.queryForObject("SELECT consumed_job_id FROM unstructured_file_reviews WHERE id=?",
                    Long.class, review.id()));
            assertThrows(ApiException.class, () -> service.consume(review.id(), 31L, file, "0"));
            return null;
        });
    }

    @Test
    void changedBytesFilenameOrProfileAreRejected() {
        var file = upload("sample.xml", "<root>person@example.test</root>");
        AccessContext.callAs(actor, null, () -> {
            var review = service.inspect(31L, file);
            assertEquals("NATIVE_XML", review.outputStrategy());
            assertThrows(ApiException.class, () -> service.consume(review.id(), 31L, upload("sample.xml", "<root>other@example.test</root>"), "0"));
            assertThrows(ApiException.class, () -> service.consume(review.id(), 31L, upload("renamed.txt", "<root>person@example.test</root>"), "0"));
            jdbc.update("UPDATE unstructured_masking_profiles SET version_no=5 WHERE id=31");
            assertThrows(ApiException.class, () -> service.consume(review.id(), 31L, file, "0"));
            return null;
        });
    }

    @Test
    void documentReviewDisclosesTextRebuildBeforeExecution() {
        AccessContext.callAs(actor, null, () -> {
            var review = service.inspect(31L, upload("note.pdf", "%PDF-1.4\nfictional sample"));
            assertEquals("SAFE_TEXT_REBUILD", review.outputStrategy());
            assertEquals("txt", review.outputExtension());
            return null;
        });
    }

    private MockMultipartFile upload(String name, String content) {
        return new MockMultipartFile("file", name, "application/octet-stream", content.getBytes(StandardCharsets.UTF_8));
    }
}
