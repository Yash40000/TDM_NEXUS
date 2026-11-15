package io.forgetdm.apiflow;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ArchitectureDemoBankPrivilegesTest {
    @Test
    void fictionalQaWriterCanAppendButReaderCannot() {
        String url = "jdbc:h2:mem:bank-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
        var owner = new DriverManagerDataSource(url + ";DB_CLOSE_DELAY=-1", "sa", "fictional-demo-database-only");
        new ResourceDatabasePopulator(new ClassPathResource("demo/architecture-api-bank.sql")).execute(owner);
        var writer = new JdbcTemplate(new DriverManagerDataSource(url,
                ArchitectureDemoBank.WRITER, ArchitectureDemoBank.WRITER_PASSWORD));
        var reader = new JdbcTemplate(new DriverManagerDataSource(url,
                ArchitectureDemoBank.READER, ArchitectureDemoBank.READER_PASSWORD));
        writer.update("INSERT INTO api_flow_demo_customer(id, external_ref, name, created_at) "
                        + "VALUES (?, ?, ?, CURRENT_TIMESTAMP)", "QA-CUS-1", "QA-REF-1", "Fictional Test");
        assertEquals(1, reader.queryForObject("SELECT COUNT(*) FROM api_flow_demo_customer", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> reader.update(
                "INSERT INTO api_flow_demo_customer(id, external_ref, name, created_at) "
                        + "VALUES (?, ?, ?, CURRENT_TIMESTAMP)", "QA-CUS-2", "QA-REF-2", "Fictional Test"));
    }
}
