package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

/** A separate, fictional database: never expose the platform metadata datasource to a demo. */
@Component
public class ArchitectureDemoBank {
    static final String CONNECTION_ID = "architecture-banking-demo";
    static final String READER = "demo_reader";
    // Public fixture credential, read-only and valid only inside this isolated embedded database.
    static final String READER_PASSWORD = "fictional-demo-read-only";
    static final String WRITER = "demo_writer";
    static final String WRITER_PASSWORD = "fictional-demo-reviewed-writes";
    private final boolean configured;
    private final String jdbcUrl;
    private final BankingDemoApi api;
    private final DriverManagerDataSource database;

    public ArchitectureDemoBank(ObjectMapper json,
            @Value("${FORGETDM_ARCHITECTURE_API_DEMO_ENABLED:${FORGETDM_API_FLOW_DEMO_ENABLED:false}}") boolean enabled,
            @Value("${FORGETDM_ARCHITECTURE_API_DEMO_PATH:./data/architecture-api-demo/bank}") String path,
            @Value("${FORGETDM_ARCHITECTURE_API_DEMO_PORT:18091}") int port) {
        this.configured = enabled;
        if (path == null || path.isBlank() || path.contains(";") || path.contains("\n"))
            throw new IllegalArgumentException("Invalid architecture demo database path");
        this.jdbcUrl = "jdbc:h2:file:" + java.nio.file.Path.of(path).toAbsolutePath().normalize().toString().replace('\\', '/')
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_ON_EXIT=FALSE";
        this.database = new DriverManagerDataSource(jdbcUrl, "sa", "fictional-demo-database-only");
        this.api = new BankingDemoApi(new JdbcTemplate(database), json, enabled, port);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() throws java.io.IOException {
        if (!configured || api.enabled()) return;
        new ResourceDatabasePopulator(new ClassPathResource("demo/architecture-api-bank.sql")).execute(database);
        api.start();
    }

    public void requireEnabled() {
        if (!api.enabled()) throw ApiException.bad("Enable FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true and restart the backend to install the isolated architecture/API demo.");
    }
    public boolean enabled() { return api.enabled(); }
    int activeCardCount() {
        requireEnabled();
        return new JdbcTemplate(database).queryForObject(
                "SELECT COUNT(*) FROM api_flow_demo_card WHERE status='ACTIVE'", Integer.class);
    }
    String jdbcUrl() { return jdbcUrl; }
    BankingDemoApi api() { return api; }
    @PreDestroy public void stop() { api.stop(); }
}
