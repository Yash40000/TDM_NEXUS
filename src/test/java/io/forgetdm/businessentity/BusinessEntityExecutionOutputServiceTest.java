package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.filevault.ManagedFileVault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class BusinessEntityExecutionOutputServiceTest {
    @TempDir Path vaultRoot;

    private JdbcTemplate jdbc;
    private ManagedFileVault vault;
    private BusinessEntityExecutionOutputService service;

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:be_output_service_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table business_entities (id bigint primary key)");
        jdbc.execute("create table be_entity_execution_plans (id bigint primary key)");
        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V98__business_entity_output_artifacts.sql")).execute(dataSource);
        jdbc.update("insert into business_entities(id) values (1)");
        jdbc.update("insert into be_entity_execution_plans(id) values (10)");

        ForgeProps props = new ForgeProps();
        props.setCapsuleSecret("unit-test-output-vault-secret");
        vault = new ManagedFileVault(props, vaultRoot.toString());
        ReflectionTestUtils.invokeMethod(vault, "init");
        service = outputService(false, "");
    }

    @Test
    void canonicalizesLegacyDefaultsAndSqlAlias() {
        BusinessEntityExecutionOutputService.ValidatedTarget legacy = service.validateTarget(null, null);
        assertEquals("DATABASE", legacy.targetType());
        assertEquals(Map.of(), legacy.configuration());

        BusinessEntityExecutionOutputService.ValidatedTarget sql = service.validateTarget(
                " sql ", Map.of("fileName", "banking-export.sql", "sqlDialect", "postgres"));
        assertEquals("SQL_SCRIPT", sql.targetType());
        assertEquals("POSTGRES", sql.configuration().get("sqlDialect"));

        ApiException unsupported = assertThrows(ApiException.class,
                () -> service.validateTarget("PARQUET", Map.of()));
        assertEquals(HttpStatus.BAD_REQUEST, unsupported.getStatus());
        assertTrue(unsupported.getMessage().contains("targetType"));
    }

    @Test
    void enforcesPerArtifactRetentionWithoutExceedingPlatformMaximum() {
        BusinessEntityExecutionOutputService.ValidatedTarget target = service.validateTarget(
                "XLSX", Map.of("fileName", "seven-day.xlsx", "retentionDays", 7));
        assertEquals(7, target.configuration().get("retentionDays"));

        ApiException tooLong = assertThrows(ApiException.class,
                () -> service.validateTarget("XLSX", Map.of("retentionDays", 46)));
        assertTrue(tooLong.getMessage().contains("between 1 and 45"));

        Map<String, Object> created = service.materializeSyntheticTarget(
                new BusinessEntityExecutionOutputService.ExecutionContext(
                        1L, 10L, "run-retention", "core", "Core Banking"),
                "XLSX", Map.of("fileName", "seven-day.xlsx", "retentionDays", 7),
                List.of(new BusinessEntityExecutionOutputService.OutputTable(
                        "customers",
                        List.of(new BusinessEntityExecutionOutputService.OutputColumn("customer_id", "BIGINT")),
                        List.of(Map.of("customer_id", "1")))));

        Map<String, Object> stored = jdbc.queryForMap(
                "select created_at as \"createdAt\", expires_at as \"expiresAt\" "
                        + "from be_execution_output_artifacts where id = ?", created.get("artifactId"));
        Instant createdAt = ((Timestamp) stored.get("createdAt")).toInstant();
        Instant expiresAt = ((Timestamp) stored.get("expiresAt")).toInstant();
        assertEquals(7, java.time.temporal.ChronoUnit.DAYS.between(createdAt, expiresAt));
        assertEquals(7, service.list(10L).get("retentionDays"));
    }

    @Test
    void httpApiConfigurationIsFailClosedAndNeverStoresRawAuthorization() {
        ApiException noAllowList = assertThrows(ApiException.class, () -> service.validateTarget(
                "HTTP_API", Map.of("endpointUrl", "https://example.com/ingest")));
        assertTrue(noAllowList.getMessage().toLowerCase().contains("allowed-api-hosts")
                || noAllowList.getMessage().toLowerCase().contains("allow-list"));

        // A public numeric address keeps this validation contract deterministic and offline.
        BusinessEntityExecutionOutputService allowListed = outputService(false, "93.184.216.34");
        ApiException wrongHost = assertThrows(ApiException.class, () -> allowListed.validateTarget(
                "HTTP_API", Map.of("endpointUrl", "https://93.184.216.35/ingest")));
        assertTrue(wrongHost.getMessage().toLowerCase().contains("allow-list"));

        ApiException localNetwork = assertThrows(ApiException.class, () -> allowListed.validateTarget(
                "HTTP_API", Map.of("endpointUrl", "https://127.0.0.1/ingest")));
        assertTrue(localNetwork.getMessage().toLowerCase().contains("private")
                || localNetwork.getMessage().toLowerCase().contains("reserved")
                || localNetwork.getMessage().toLowerCase().contains("allow-list"));

        ApiException rawAuthorization = assertThrows(ApiException.class, () -> allowListed.validateTarget(
                "HTTP_API", Map.of(
                        "endpointUrl", "https://93.184.216.34/ingest",
                        "headers", Map.of("Authorization", "Bearer must-not-be-persisted"))));
        assertTrue(rawAuthorization.getMessage().contains("secretRef"));
    }

    @Test
    void materializedArtifactListsOnlySafeMetadataAndDownloadsExactClearBytes() throws Exception {
        Map<String, Object> created = createCsvArtifact("customer/export.csv");
        long artifactId = ((Number) created.get("artifactId")).longValue();

        assertEquals("CSV", created.get("targetType"));
        assertEquals("customer-export.csv", created.get("fileName"));
        assertEquals(2L, ((Number) created.get("rowCount")).longValue());
        assertSensitiveVaultMetadataAbsent(created);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) service.list(10L).get("items");
        assertEquals(1, items.size());
        assertSensitiveVaultMetadataAbsent(items.get(0));

        byte[] clear;
        BusinessEntityExecutionOutputService.Download download = service.download(10L, artifactId);
        try (InputStream stream = download.stream()) {
            clear = stream.readAllBytes();
        }
        assertEquals(clear.length, download.sizeBytes());
        assertArrayEquals("customer_id,email\r\n1,jane@example.test\r\n2,'=cmd()\r\n"
                        .getBytes(StandardCharsets.UTF_8), clear,
                "CSV must preserve the projected values while neutralizing spreadsheet formulas");
        assertEquals(created.get("sha256"), sha256(clear));
    }

    @Test
    void xlsxPreservesLongIdentifiersAndHighPrecisionDecimalsExactly() throws Exception {
        Map<String, Object> created = service.materializeSyntheticTarget(
                new BusinessEntityExecutionOutputService.ExecutionContext(
                        1L, 10L, "run-10", "core", "Core Banking"),
                "XLSX",
                Map.of("fileName", "account-balances.xlsx"),
                List.of(new BusinessEntityExecutionOutputService.OutputTable(
                        "accounts",
                        List.of(
                                new BusinessEntityExecutionOutputService.OutputColumn("account_id", "BIGINT"),
                                new BusinessEntityExecutionOutputService.OutputColumn("balance", "DECIMAL(38,12)")),
                        List.of(Map.of(
                                "account_id", "12345678901234567890",
                                "balance", "12345678901234567890.123456789012")))));

        BusinessEntityExecutionOutputService.Download download = service.download(
                10L, ((Number) created.get("artifactId")).longValue());
        try (InputStream clear = download.stream(); XSSFWorkbook workbook = new XSSFWorkbook(clear)) {
            var row = workbook.getSheetAt(0).getRow(1);
            assertEquals(CellType.STRING, row.getCell(0).getCellType(),
                    "Excel numeric cells cannot exactly represent 16+ digit business identifiers");
            assertEquals("12345678901234567890", row.getCell(0).getStringCellValue());
            assertEquals(CellType.STRING, row.getCell(1).getCellType(),
                    "high-precision decimals must not be rounded through doubleValue()");
            assertEquals("12345678901234567890.123456789012", row.getCell(1).getStringCellValue());
        }
    }

    @Test
    void rejectsDuplicateLogicalAndSanitizedArchiveTableNamesBeforeWriting() {
        BusinessEntityExecutionOutputService.ExecutionContext context =
                new BusinessEntityExecutionOutputService.ExecutionContext(
                        1L, 10L, "run-10", "core", "Core Banking");
        BusinessEntityExecutionOutputService.OutputColumn id =
                new BusinessEntityExecutionOutputService.OutputColumn("id", "BIGINT");

        ApiException duplicateDocumentKey = assertThrows(ApiException.class,
                () -> service.materializeSyntheticTarget(
                        context, "JSON",
                        Map.of("fileName", "customers.json", "jsonLayout", "DOCUMENT", "compression", "NONE"),
                        List.of(
                                new BusinessEntityExecutionOutputService.OutputTable(
                                        "Customers", List.of(id), List.of(Map.of("id", "1"))),
                                new BusinessEntityExecutionOutputService.OutputTable(
                                        "customers", List.of(id), List.of(Map.of("id", "2"))))));
        assertTrue(duplicateDocumentKey.getMessage().toLowerCase().contains("duplicate"));

        ApiException duplicateZipEntry = assertThrows(ApiException.class,
                () -> service.materializeSyntheticTarget(
                        context, "CSV", Map.of("fileName", "tables.zip", "compression", "ZIP"),
                        List.of(
                                new BusinessEntityExecutionOutputService.OutputTable(
                                        "a/b", List.of(id), List.of(Map.of("id", "1"))),
                                new BusinessEntityExecutionOutputService.OutputTable(
                                        "a:b", List.of(id), List.of(Map.of("id", "2"))))));
        assertTrue(duplicateZipEntry.getMessage().toLowerCase().contains("duplicate")
                        || duplicateZipEntry.getMessage().toLowerCase().contains("collision"),
                "sanitized ZIP entry collisions must fail clearly");
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from be_execution_output_artifacts", Integer.class));
    }

    @Test
    void downloadIsPlanScopedRejectsExpiredArtifactsAndVerifiesStoredDigest() throws Exception {
        Map<String, Object> created = createCsvArtifact("customers.csv");
        long artifactId = ((Number) created.get("artifactId")).longValue();

        ApiException wrongPlan = assertThrows(ApiException.class, () -> service.download(99L, artifactId));
        assertEquals(HttpStatus.NOT_FOUND, wrongPlan.getStatus());

        jdbc.update("update be_execution_output_artifacts set expires_at = ? where id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), artifactId);
        ApiException expired = assertThrows(ApiException.class, () -> service.download(10L, artifactId));
        assertEquals(HttpStatus.GONE, expired.getStatus());

        jdbc.update("update be_execution_output_artifacts set expires_at = ?, sha256 = ? where id = ?",
                Timestamp.from(Instant.now().plusSeconds(3600)), "0".repeat(64), artifactId);
        Exception integrityFailure = assertThrows(Exception.class, () -> {
            BusinessEntityExecutionOutputService.Download download = service.download(10L, artifactId);
            try (InputStream stream = download.stream()) {
                stream.readAllBytes();
            }
        });
        String message = rootMessage(integrityFailure).toLowerCase();
        assertTrue(message.contains("integrity") || message.contains("checksum") || message.contains("digest"),
                "digest mismatch must fail explicitly, but was: " + message);
    }

    @Test
    void purgeRemovesExpiredPayloadAndMetadataWithoutTouchingReadyArtifact() throws Exception {
        long expiredId = ((Number) createCsvArtifact("expired.csv").get("artifactId")).longValue();
        long readyId = ((Number) createCsvArtifact("ready.csv").get("artifactId")).longValue();
        Map<String, Object> expiredVault = jdbc.queryForMap(
                "select storage_key as \"storageKey\", key_salt as \"keySalt\", payload_iv as \"payloadIv\" "
                        + "from be_execution_output_artifacts where id = ?", expiredId);
        jdbc.update("update be_execution_output_artifacts set expires_at = ? where id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), expiredId);

        service.purgeExpired();

        assertEquals(0, jdbc.queryForObject(
                "select count(*) from be_execution_output_artifacts where id = ?", Integer.class, expiredId));
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from be_execution_output_artifacts where id = ?", Integer.class, readyId));
        assertThrows(ApiException.class, () -> vault.open(
                String.valueOf(expiredVault.get("storageKey")),
                String.valueOf(expiredVault.get("keySalt")),
                String.valueOf(expiredVault.get("payloadIv"))));
    }

    private BusinessEntityExecutionOutputService outputService(boolean allowHttp, String allowedHosts) {
        return new BusinessEntityExecutionOutputService(
                jdbc, vault, mock(AuditService.class), new ObjectMapper(), allowHttp, allowedHosts);
    }

    private Map<String, Object> createCsvArtifact(String fileName) {
        return service.materializeSyntheticTarget(
                new BusinessEntityExecutionOutputService.ExecutionContext(
                        1L, 10L, "run-10", "core", "Core Banking"),
                "CSV",
                Map.of("fileName", fileName, "compression", "NONE"),
                List.of(new BusinessEntityExecutionOutputService.OutputTable(
                        "customers",
                        List.of(
                                new BusinessEntityExecutionOutputService.OutputColumn("customer_id", "BIGINT"),
                                new BusinessEntityExecutionOutputService.OutputColumn("email", "VARCHAR(255)")),
                        List.of(
                                Map.of("customer_id", "1", "email", "jane@example.test"),
                                Map.of("customer_id", "2", "email", "=cmd()")))));
    }

    private static void assertSensitiveVaultMetadataAbsent(Map<String, Object> metadata) {
        for (String key : List.of("storageKey", "storage_key", "keySalt", "key_salt",
                "payloadIv", "payload_iv", "content", "payload", "rows")) {
            assertFalse(metadata.containsKey(key), "must not expose " + key);
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String rootMessage(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
    }
}
