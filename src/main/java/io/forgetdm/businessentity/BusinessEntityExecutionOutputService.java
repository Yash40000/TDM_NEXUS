package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.filevault.ManagedFileVault;
import io.forgetdm.security.AccessContext;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Durable, encrypted receivers for Entity Architecture execution output. Payload bytes live in the
 * managed AES-GCM vault; execution-plan and run JSON contain metadata only.
 */
@Service
public class BusinessEntityExecutionOutputService {
    public static final int RETENTION_DAYS = 45;
    private static final long MAX_OUTPUT_ROWS = 500_000L;
    private static final long MAX_API_BYTES = 50L * 1024 * 1024;
    private static final Set<String> TARGET_TYPES = Set.of(
            "DATABASE", "CSV", "XLSX", "JSON", "SQL_SCRIPT", "HTTP_API");
    private static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization", "cookie", "set-cookie", "proxy-authorization", "x-api-key", "api-key");
    private static final Set<String> OUTPUT_KEYS = Set.of(
            "fileName", "compression", "includeHeader", "delimiter", "quoteCharacter", "encoding",
            "jsonLayout", "prettyPrint", "sqlDialect", "includeDdl", "insertBatchSize",
            "endpointUrl", "httpMethod", "contentType", "deliveryMode", "batchSize", "timeoutSeconds",
            "idempotencyHeader", "secretRef", "headers", "retentionDays");

    private final JdbcTemplate jdbc;
    private final ManagedFileVault vault;
    private final AuditService audit;
    private final ObjectMapper json;
    private final boolean allowHttp;
    private final Set<String> allowedApiHosts;
    private final HttpClient http;
    private int retentionDays = RETENTION_DAYS;

    public record ValidatedTarget(String targetType, Map<String, Object> configuration) {}
    public record OutputColumn(String name, String sqlType) {}
    public record OutputTable(String name, List<OutputColumn> columns,
                              List<? extends Map<String, String>> rows) {}
    public record ExecutionContext(Long entityId, Long planId, String engineRunId,
                                   String applicationSlice, String applicationLabel) {}
    public record Download(String filename, String contentType, long sizeBytes, InputStream stream) {}

    @FunctionalInterface
    private interface OutputWriter { void write(OutputStream out) throws Exception; }

    public BusinessEntityExecutionOutputService(JdbcTemplate jdbc,
                                                ManagedFileVault vault,
                                                AuditService audit,
                                                ObjectMapper json,
                                                @Value("${forgetdm.execution-output.allow-http:false}") boolean allowHttp,
                                                @Value("${forgetdm.execution-output.allowed-api-hosts:}") String allowedApiHosts) {
        this.jdbc = jdbc;
        this.vault = vault;
        this.audit = audit;
        this.json = json.copy().findAndRegisterModules();
        this.allowHttp = allowHttp;
        this.allowedApiHosts = normalizedHosts(allowedApiHosts);
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Value("${forgetdm.execution-output.retention-days:45}")
    void configureRetentionDays(int configuredDays) {
        // Governance permits shorter local retention, but never longer than the agreed 45-day limit.
        retentionDays = Math.max(1, Math.min(RETENTION_DAYS, configuredDays));
    }

    /** Validate and canonicalize a frozen route without resolving any secret value. */
    public ValidatedTarget validateTarget(String rawType, Object rawConfiguration) {
        String type = rawType == null || rawType.isBlank() ? "DATABASE" : rawType.trim().toUpperCase(Locale.ROOT);
        if ("SQL".equals(type)) type = "SQL_SCRIPT";
        if (!TARGET_TYPES.contains(type)) {
            throw ApiException.bad("targetType must be DATABASE, CSV, XLSX, JSON, SQL_SCRIPT, or HTTP_API");
        }
        Map<String, Object> supplied = objectMap(rawConfiguration);
        List<String> unknown = supplied.keySet().stream().filter(key -> !OUTPUT_KEYS.contains(key)).sorted().toList();
        if (!unknown.isEmpty()) throw ApiException.bad("Unsupported outputConfiguration field(s): " + unknown);
        if ("DATABASE".equals(type)) {
            if (!supplied.isEmpty()) throw ApiException.bad("outputConfiguration is only valid for file or HTTP API targets");
            return new ValidatedTarget(type, Map.of());
        }

        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        out.put("retentionDays", integer(supplied.get("retentionDays"), 1, RETENTION_DAYS, retentionDays,
                "outputConfiguration.retentionDays"));
        putText(out, "fileName", supplied.get("fileName"));
        String compression = upper(supplied.get("compression"), "AUTO");
        if (!Set.of("AUTO", "NONE", "ZIP").contains(compression)) {
            throw ApiException.bad("outputConfiguration.compression must be AUTO, NONE, or ZIP");
        }
        if (Set.of("XLSX", "SQL_SCRIPT").contains(type)) {
            if ("ZIP".equals(compression)) {
                throw ApiException.bad(type + " output does not support ZIP compression");
            }
            compression = "NONE";
        }
        out.put("compression", compression);
        out.put("includeHeader", bool(supplied.get("includeHeader"), true));
        String delimiter = text(supplied.get("delimiter"));
        if (delimiter == null) delimiter = ",";
        if (delimiter.codePointCount(0, delimiter.length()) != 1 || delimiter.contains("\r") || delimiter.contains("\n")) {
            throw ApiException.bad("outputConfiguration.delimiter must be one character");
        }
        out.put("delimiter", delimiter);
        String quote = text(supplied.get("quoteCharacter"));
        if (quote == null) quote = "\"";
        if (quote.codePointCount(0, quote.length()) != 1 || quote.contains("\r") || quote.contains("\n")) {
            throw ApiException.bad("outputConfiguration.quoteCharacter must be one character");
        }
        out.put("quoteCharacter", quote);
        String encoding = upper(supplied.get("encoding"), "UTF-8").replace("_", "-");
        if (!"UTF-8".equals(encoding)) throw ApiException.bad("Only UTF-8 output encoding is supported");
        out.put("encoding", "UTF-8");
        String jsonLayout = upper(supplied.get("jsonLayout"), "DOCUMENT");
        if (!Set.of("DOCUMENT", "ARRAY", "NDJSON").contains(jsonLayout)) {
            throw ApiException.bad("outputConfiguration.jsonLayout must be DOCUMENT, ARRAY, or NDJSON");
        }
        out.put("jsonLayout", jsonLayout);
        out.put("prettyPrint", bool(supplied.get("prettyPrint"), true));
        String dialect = upper(supplied.get("sqlDialect"), "ANSI");
        if (!Set.of("ANSI", "POSTGRES", "ORACLE", "SQL_SERVER", "DB2").contains(dialect)) {
            throw ApiException.bad("outputConfiguration.sqlDialect must be ANSI, POSTGRES, ORACLE, SQL_SERVER, or DB2");
        }
        out.put("sqlDialect", dialect);
        out.put("includeDdl", bool(supplied.get("includeDdl"), true));
        out.put("insertBatchSize", integer(supplied.get("insertBatchSize"), 1, 10_000, 1000,
                "outputConfiguration.insertBatchSize"));

        if ("HTTP_API".equals(type)) {
            if ("ZIP".equals(compression)) {
                throw ApiException.bad("HTTP API delivery does not support ZIP compression");
            }
            out.put("compression", "NONE");
            URI endpoint = validateEndpoint(requiredText(supplied.get("endpointUrl"), "outputConfiguration.endpointUrl"));
            out.put("endpointUrl", endpoint.toASCIIString());
            String method = upper(supplied.get("httpMethod"), "POST");
            if (!Set.of("POST", "PUT").contains(method)) {
                throw ApiException.bad("outputConfiguration.httpMethod must be POST or PUT");
            }
            out.put("httpMethod", method);
            String contentType = Optional.ofNullable(text(supplied.get("contentType"))).orElse("application/json");
            if (!Set.of("application/json", "text/csv", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/sql", "text/plain").contains(contentType.toLowerCase(Locale.ROOT))) {
                throw ApiException.bad("HTTP API contentType must be JSON, CSV, XLSX, or SQL");
            }
            out.put("contentType", contentType);
            String deliveryMode = upper(supplied.get("deliveryMode"), "SINGLE_REQUEST");
            if (!Set.of("SINGLE_REQUEST", "BATCHED").contains(deliveryMode)) {
                throw ApiException.bad("outputConfiguration.deliveryMode must be SINGLE_REQUEST or BATCHED");
            }
            if ("BATCHED".equals(deliveryMode) && !"application/json".equalsIgnoreCase(contentType)) {
                throw ApiException.bad("BATCHED HTTP API delivery currently requires application/json contentType");
            }
            out.put("deliveryMode", deliveryMode);
            out.put("batchSize", integer(supplied.get("batchSize"), 1, 10_000, 1000,
                    "outputConfiguration.batchSize"));
            out.put("timeoutSeconds", integer(supplied.get("timeoutSeconds"), 1, 60, 20,
                    "outputConfiguration.timeoutSeconds"));
            String idempotency = Optional.ofNullable(text(supplied.get("idempotencyHeader"))).orElse("Idempotency-Key");
            validateHeaderName(idempotency, "outputConfiguration.idempotencyHeader");
            if (SENSITIVE_HEADERS.contains(idempotency.toLowerCase(Locale.ROOT))) {
                throw ApiException.bad("A sensitive header cannot be used as idempotencyHeader");
            }
            out.put("idempotencyHeader", idempotency);
            String secretRef = text(supplied.get("secretRef"));
            if (secretRef != null && !secretRef.matches("[A-Z][A-Z0-9_]{2,100}")) {
                throw ApiException.bad("outputConfiguration.secretRef must be an environment-variable name, not a secret value");
            }
            if (secretRef != null) out.put("secretRef", secretRef);
            out.put("headers", safeHeaders(supplied.get("headers")));
        } else {
            rejectApiOnlyFields(supplied);
        }
        return new ValidatedTarget(type, Map.copyOf(out));
    }

    /** Persist one projected application target and optionally deliver it to a configured HTTP endpoint. */
    public Map<String, Object> materializeSyntheticTarget(ExecutionContext context,
                                                          String rawTargetType,
                                                          Object rawConfiguration,
                                                          List<OutputTable> rawTables) {
        if (context == null || context.entityId() == null || context.planId() == null) {
            throw ApiException.bad("Output artifact requires governed execution correlation");
        }
        ValidatedTarget target = validateTarget(rawTargetType, rawConfiguration);
        if ("DATABASE".equals(target.targetType())) throw ApiException.bad("Database targets are handled by the database loader");
        List<OutputTable> tables = rawTables == null ? List.of() : rawTables.stream().filter(Objects::nonNull).toList();
        if (tables.isEmpty()) throw ApiException.bad("Output target has no projected tables");
        validateUniqueOutputTables(tables);
        long rowCount = tables.stream().mapToLong(table -> table.rows() == null ? 0 : table.rows().size()).sum();
        if (rowCount > MAX_OUTPUT_ROWS) {
            throw ApiException.bad("File and HTTP API targets are limited to " + MAX_OUTPUT_ROWS
                    + " projected rows per coordinated application target");
        }

        ArtifactFormat format = artifactFormat(target, tables.size());
        if (format.zipped()) validateUniqueArchiveEntries(tables, format.kind());
        if ("HTTP_API".equals(target.targetType()) && format.zipped()) {
            throw ApiException.bad("HTTP CSV/JSON delivery cannot package multiple tables as ZIP; use application/json DOCUMENT layout");
        }
        String filename = safeFilename(text(target.configuration().get("fileName")), context, format.extension());
        int artifactRetentionDays = integer(target.configuration().get("retentionDays"), 1, RETENTION_DAYS,
                retentionDays, "outputConfiguration.retentionDays");
        ManagedFileVault.OutputHandle handle = vault.createOutput();
        boolean stored = false;
        try {
            writePayload(handle.stream(), target, format, tables);
            handle.close();
            if (handle.clearSize() > MAX_API_BYTES && "HTTP_API".equals(target.targetType())) {
                throw ApiException.bad("HTTP API artifact exceeds the 50 MiB delivery limit; choose a downloadable file target");
            }
            long artifactId = insertArtifact(context, target.targetType(), filename, format.contentType(), handle,
                    rowCount, "HTTP_API".equals(target.targetType()) ? "STORED" : "READY",
                    "HTTP_API".equals(target.targetType()) ? "PENDING" : null,
                    endpointHost(target), artifactRetentionDays);
            stored = true;
            Map<String, Object> metadata;
            if ("HTTP_API".equals(target.targetType())) {
                metadata = deliverApi(artifactId, context, target, tables, handle, rowCount);
            } else {
                metadata = artifactMetadata(context.planId(), artifactId);
            }
            audit.record(actor(), "BUSINESS_ENTITY_OUTPUT_CREATED", "PROVISIONING", "business-entity-output-artifact",
                    String.valueOf(artifactId), filename, "SUCCESS", "Created governed execution output artifact",
                    "{\"targetType\":\"" + target.targetType() + "\",\"rowCount\":" + rowCount + "}");
            return metadata;
        } catch (RuntimeException failure) {
            if (!stored) vault.delete(handle.storageKey());
            throw failure;
        } catch (Exception failure) {
            if (!stored) vault.delete(handle.storageKey());
            throw ApiException.bad("Could not create governed output artifact: " + failure.getClass().getSimpleName());
        } finally {
            try { handle.close(); } catch (Exception ignore) { }
        }
    }

    public Map<String, Object> list(Long planId) {
        List<Map<String, Object>> items = jdbc.query("""
                SELECT id, execution_plan_id AS "executionPlanId", engine_run_id AS "engineRunId",
                       application_slice AS "applicationSlice", application_label AS "applicationLabel",
                       target_type AS "targetType", file_name AS "fileName", content_type AS "contentType",
                       size_bytes AS "sizeBytes", sha256, row_count AS "rowCount", status,
                       delivery_status AS "deliveryStatus", http_status AS "httpStatus",
                       delivered_rows AS "deliveredRows", delivery_attempts AS attempts,
                       endpoint_host AS "endpointHost", error_reference AS "errorReference",
                       created_at AS "createdAt", expires_at AS "expiresAt"
                  FROM be_execution_output_artifacts
                 WHERE execution_plan_id = ? AND expires_at > ?
                 ORDER BY created_at DESC, id DESC
                """, (rs, rowNum) -> {
            LinkedHashMap<String, Object> row = new LinkedHashMap<>();
            long id = rs.getLong("id");
            row.put("artifactId", id);
            row.put("executionPlanId", rs.getLong("executionPlanId"));
            put(row, "engineRunId", rs.getString("engineRunId"));
            put(row, "applicationSlice", rs.getString("applicationSlice"));
            put(row, "applicationLabel", rs.getString("applicationLabel"));
            row.put("targetType", rs.getString("targetType"));
            row.put("fileName", rs.getString("fileName"));
            row.put("contentType", rs.getString("contentType"));
            row.put("sizeBytes", rs.getLong("sizeBytes"));
            row.put("sha256", rs.getString("sha256"));
            row.put("rowCount", rs.getLong("rowCount"));
            row.put("status", rs.getString("status"));
            put(row, "deliveryStatus", rs.getString("deliveryStatus"));
            Integer httpStatus = (Integer) rs.getObject("httpStatus");
            put(row, "httpStatus", httpStatus);
            Long delivered = (Long) rs.getObject("deliveredRows");
            put(row, "deliveredRows", delivered);
            row.put("attempts", rs.getInt("attempts"));
            put(row, "endpointHost", rs.getString("endpointHost"));
            put(row, "errorReference", rs.getString("errorReference"));
            Instant created = rs.getTimestamp("createdAt").toInstant();
            Instant expires = rs.getTimestamp("expiresAt").toInstant();
            row.put("createdAt", created.toString());
            row.put("expiresAt", expires.toString());
            row.put("retentionDays", Math.toIntExact(ChronoUnit.DAYS.between(created, expires)));
            row.put("downloadUrl", "/api/business-entities/execution-plans/" + planId
                    + "/artifacts/" + id + "/download");
            return row;
        }, planId, Timestamp.from(Instant.now()));
        Integer planRetentionDays = items.isEmpty() ? retentionDays : items.stream()
                .map(item -> (Integer) item.get("retentionDays")).distinct().limit(2).count() == 1
                ? (Integer) items.get(0).get("retentionDays") : null;
        LinkedHashMap<String, Object> response = new LinkedHashMap<>();
        response.put("planId", planId);
        response.put("retentionDays", planRetentionDays);
        response.put("items", items);
        return java.util.Collections.unmodifiableMap(response);
    }

    public Download download(Long planId, Long artifactId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT file_name AS "fileName", content_type AS "contentType", size_bytes AS "sizeBytes",
                       storage_key AS "storageKey", key_salt AS "keySalt", payload_iv AS "payloadIv", sha256,
                       expires_at AS "expiresAt"
                  FROM be_execution_output_artifacts WHERE id = ? AND execution_plan_id = ?
                """, artifactId, planId);
        if (rows.isEmpty()) throw ApiException.notFound("Execution output artifact " + artifactId + " not found");
        Map<String, Object> row = rows.get(0);
        Instant expiresAt = ((Timestamp) row.get("expiresAt")).toInstant();
        if (!expiresAt.isAfter(Instant.now())) {
            throw new ApiException(HttpStatus.GONE, "Execution output artifact " + artifactId + " has expired");
        }
        try {
            InputStream clear = vault.open(String.valueOf(row.get("storageKey")), String.valueOf(row.get("keySalt")),
                    String.valueOf(row.get("payloadIv")));
            InputStream stream = new VerifyingInputStream(clear,
                    ((Number) row.get("sizeBytes")).longValue(), String.valueOf(row.get("sha256")));
            audit.record(actor(), "BUSINESS_ENTITY_OUTPUT_DOWNLOADED", "PROVISIONING",
                    "business-entity-output-artifact", String.valueOf(artifactId), String.valueOf(row.get("fileName")),
                    "SUCCESS", "Prepared governed execution output download", null);
            return new Download(String.valueOf(row.get("fileName")), String.valueOf(row.get("contentType")),
                    ((Number) row.get("sizeBytes")).longValue(), stream);
        } catch (ApiException missing) {
            throw new ApiException(HttpStatus.GONE, "Execution output artifact payload is no longer available");
        }
    }

    @Scheduled(cron = "${forgetdm.execution-output.purge-cron:0 35 2 * * *}")
    public void purgeExpired() {
        Instant now = Instant.now();
        List<Map<String, Object>> expired = jdbc.queryForList(
                "SELECT id, storage_key AS \"storageKey\" FROM be_execution_output_artifacts WHERE expires_at <= ? ORDER BY id",
                Timestamp.from(now));
        for (Map<String, Object> row : expired) {
            String key = String.valueOf(row.get("storageKey"));
            try {
                vault.delete(key); // payload first: never orphan clear metadata pointing at deleted data by accident
                jdbc.update("DELETE FROM be_execution_output_artifacts WHERE id = ? AND storage_key = ?",
                        row.get("id"), key);
            } catch (RuntimeException ignored) {
                // Keep metadata for the next purge attempt when vault deletion is temporarily unavailable.
            }
        }
    }

    private Map<String, Object> deliverApi(long artifactId, ExecutionContext context, ValidatedTarget target,
                                           List<OutputTable> tables, ManagedFileVault.OutputHandle artifact,
                                           long rowCount) {
        URI endpoint = validateEndpoint(String.valueOf(target.configuration().get("endpointUrl")));
        int timeout = ((Number) target.configuration().get("timeoutSeconds")).intValue();
        String mode = String.valueOf(target.configuration().get("deliveryMode"));
        int attempts = 0;
        long deliveredRows = 0;
        Integer lastStatus = null;
        String errorReference = null;
        try {
            if ("BATCHED".equals(mode)) {
                int batchSize = ((Number) target.configuration().get("batchSize")).intValue();
                int ordinal = 0;
                for (OutputTable table : tables) {
                    List<? extends Map<String, String>> rows = table.rows() == null ? List.of() : table.rows();
                    for (int start = 0; start < rows.size(); start += batchSize) {
                        int end = Math.min(rows.size(), start + batchSize);
                        byte[] payload = json.writeValueAsBytes(Map.of(
                                "entityId", context.entityId(), "executionPlanId", context.planId(),
                                "applicationSlice", Objects.toString(context.applicationSlice(), ""),
                                "table", table.name(), "batch", ++ordinal,
                                "rows", rows.subList(start, end)));
                        int[] requestAttempts = {0};
                        lastStatus = sendWithRetries(endpoint, target.configuration(), timeout,
                                () -> new java.io.ByteArrayInputStream(payload),
                                context.planId() + "-" + artifactId + "-" + ordinal, requestAttempts);
                        attempts += requestAttempts[0];
                        if (lastStatus < 200 || lastStatus >= 300) {
                            throw new IllegalStateException("HTTP status " + lastStatus);
                        }
                        deliveredRows += end - start;
                    }
                }
            } else {
                int[] requestAttempts = {0};
                lastStatus = sendWithRetries(endpoint, target.configuration(), timeout,
                        () -> vault.open(artifact.storageKey(), artifact.keySalt(), artifact.iv()),
                        context.planId() + "-" + artifactId, requestAttempts);
                attempts += requestAttempts[0];
                if (lastStatus < 200 || lastStatus >= 300) {
                    throw new IllegalStateException("HTTP status " + lastStatus);
                }
                deliveredRows = rowCount;
            }
            jdbc.update("""
                    UPDATE be_execution_output_artifacts
                       SET status = 'DELIVERED', delivery_status = 'DELIVERED', http_status = ?,
                           delivered_rows = ?, delivery_attempts = ? WHERE id = ?
                    """, lastStatus, deliveredRows, attempts, artifactId);
            return artifactMetadata(context.planId(), artifactId);
        } catch (Exception failure) {
            errorReference = UUID.randomUUID().toString().substring(0, 12).toUpperCase(Locale.ROOT);
            jdbc.update("""
                    UPDATE be_execution_output_artifacts
                       SET status = 'DELIVERY_FAILED', delivery_status = 'FAILED', http_status = ?,
                           delivered_rows = ?, delivery_attempts = ?, error_reference = ? WHERE id = ?
                    """, lastStatus, deliveredRows, attempts, errorReference, artifactId);
            audit.record(actor(), "BUSINESS_ENTITY_OUTPUT_DELIVERY_FAILED", "PROVISIONING",
                    "business-entity-output-artifact", String.valueOf(artifactId), endpoint.getHost(), "FAILURE",
                    "HTTP API output delivery failed; reference " + errorReference,
                    "{\"httpStatus\":" + (lastStatus == null ? "null" : lastStatus)
                            + ",\"attempts\":" + attempts + ",\"deliveredRows\":" + deliveredRows + "}");
            throw ApiException.bad("HTTP API output delivery failed (reference " + errorReference + ")");
        }
    }

    private int send(URI endpoint, Map<String, Object> config, int timeout,
                     java.util.function.Supplier<InputStream> body, String idempotencyKey) throws Exception {
        validateResolvedHost(endpoint.getHost());
        String method = String.valueOf(config.get("httpMethod"));
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(timeout))
                .header("Content-Type", String.valueOf(config.get("contentType")))
                .header(String.valueOf(config.get("idempotencyHeader")), idempotencyKey);
        @SuppressWarnings("unchecked") Map<String, Object> headers = (Map<String, Object>) config.getOrDefault("headers", Map.of());
        headers.forEach((name, value) -> builder.header(name, String.valueOf(value)));
        String secretRef = text(config.get("secretRef"));
        if (secretRef != null) {
            String secret = System.getenv(secretRef);
            if (secret == null || secret.isBlank()) {
                throw ApiException.bad("HTTP API secretRef " + secretRef + " is not configured on the server");
            }
            builder.header("Authorization", secret.matches("(?i)^(Bearer|Basic)\\s+.+") ? secret : "Bearer " + secret);
        }
        HttpRequest request = builder.method(method, HttpRequest.BodyPublishers.ofInputStream(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private int sendWithRetries(URI endpoint, Map<String, Object> config, int timeout,
                                java.util.function.Supplier<InputStream> body, String idempotencyKey,
                                int[] attempts) throws Exception {
        Exception lastFailure = null;
        int status = 0;
        for (int attempt = 1; attempt <= 3; attempt++) {
            attempts[0]++;
            try {
                status = send(endpoint, config, timeout, body, idempotencyKey);
                if (!(status == 408 || status == 429 || status >= 500) || attempt == 3) return status;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            } catch (Exception failure) {
                lastFailure = failure;
                if (attempt == 3) throw failure;
            }
        }
        if (lastFailure != null) throw lastFailure;
        return status;
    }

    private void writePayload(OutputStream out, ValidatedTarget target, ArtifactFormat format,
                              List<OutputTable> tables) throws Exception {
        switch (format.kind()) {
            case CSV -> writeCsv(out, target.configuration(), tables, format.zipped());
            case XLSX -> writeXlsx(out, target.configuration(), tables);
            case JSON -> writeJson(out, target.configuration(), tables, format.zipped());
            case SQL -> writeSql(out, target.configuration(), tables);
        }
    }

    private void writeCsv(OutputStream out, Map<String, Object> config, List<OutputTable> tables, boolean zipped)
            throws Exception {
        if (zipped) {
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                for (OutputTable table : tables) {
                    zip.putNextEntry(new ZipEntry(safeComponent(table.name()) + ".csv"));
                    writeCsvTable(zip, config, table);
                    zip.closeEntry();
                }
                zip.finish();
            }
        } else {
            writeCsvTable(out, config, tables.get(0));
        }
    }

    private void writeCsvTable(OutputStream out, Map<String, Object> config, OutputTable table) throws Exception {
        char delimiter = String.valueOf(config.get("delimiter")).charAt(0);
        char quote = String.valueOf(config.get("quoteCharacter")).charAt(0);
        CSVFormat format = CSVFormat.RFC4180.builder().setDelimiter(delimiter).setQuote(quote)
                .setRecordSeparator("\r\n").get();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new NonClosingOutputStream(out), StandardCharsets.UTF_8));
        try (CSVPrinter printer = new CSVPrinter(writer, format)) {
            List<OutputColumn> columns = safeColumns(table);
            if (Boolean.TRUE.equals(config.get("includeHeader"))) {
                printer.printRecord(columns.stream().map(OutputColumn::name).toList());
            }
            for (Map<String, String> row : safeRows(table)) {
                List<String> values = new ArrayList<>(columns.size());
                for (OutputColumn column : columns) {
                    String raw = value(row, column.name());
                    values.add(numeric(column.sqlType()) && validNumber(raw) ? raw : spreadsheetSafe(raw));
                }
                printer.printRecord(values);
            }
            printer.flush();
        }
    }

    private void writeJson(OutputStream out, Map<String, Object> config, List<OutputTable> tables, boolean zipped)
            throws Exception {
        if (zipped) {
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                for (OutputTable table : tables) {
                    zip.putNextEntry(new ZipEntry(safeComponent(table.name()) + ".json"));
                    writeJsonTables(zip, config, List.of(table));
                    zip.closeEntry();
                }
                zip.finish();
            }
        } else {
            writeJsonTables(out, config, tables);
        }
    }

    private void writeJsonTables(OutputStream out, Map<String, Object> config, List<OutputTable> tables) throws Exception {
        String layout = String.valueOf(config.get("jsonLayout"));
        if ("ARRAY".equals(layout)) {
            if (tables.size() != 1) throw ApiException.bad("JSON ARRAY layout requires exactly one projected table");
            writer(config).writeValue(new NonClosingOutputStream(out), safeRows(tables.get(0)));
        } else if ("NDJSON".equals(layout)) {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new NonClosingOutputStream(out), StandardCharsets.UTF_8));
            for (OutputTable table : tables) {
                for (Map<String, String> row : safeRows(table)) {
                    writer.write(json.writeValueAsString(Map.of("table", table.name(), "row", row)));
                    writer.newLine();
                }
            }
            writer.flush();
        } else {
            LinkedHashMap<String, Object> document = new LinkedHashMap<>();
            for (OutputTable table : tables) document.put(table.name(), safeRows(table));
            writer(config).writeValue(new NonClosingOutputStream(out), document);
        }
    }

    private com.fasterxml.jackson.databind.ObjectWriter writer(Map<String, Object> config) {
        return Boolean.TRUE.equals(config.get("prettyPrint")) ? json.writerWithDefaultPrettyPrinter() : json.writer();
    }

    private void writeXlsx(OutputStream out, Map<String, Object> config, List<OutputTable> tables) throws Exception {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(100)) {
            workbook.setCompressTempFiles(true);
            Set<String> usedSheets = new HashSet<>();
            for (OutputTable table : tables) {
                List<OutputColumn> columns = safeColumns(table);
                if (columns.size() > 16_384) throw ApiException.bad("XLSX table " + table.name() + " exceeds 16,384 columns");
                boolean includeHeader = Boolean.TRUE.equals(config.get("includeHeader"));
                if ((long) safeRows(table).size() + (includeHeader ? 1 : 0) > 1_048_576L) {
                    throw ApiException.bad("XLSX table " + table.name() + " exceeds 1,048,576 rows including its header");
                }
                SXSSFSheet sheet = workbook.createSheet(uniqueSheetName(table.name(), usedSheets));
                int rowIndex = 0;
                if (includeHeader) {
                    Row header = sheet.createRow(rowIndex++);
                    for (int i = 0; i < columns.size(); i++) header.createCell(i, CellType.STRING).setCellValue(columns.get(i).name());
                }
                for (Map<String, String> valueRow : safeRows(table)) {
                    Row row = sheet.createRow(rowIndex++);
                    for (int i = 0; i < columns.size(); i++) {
                        OutputColumn column = columns.get(i);
                        String value = value(valueRow, column.name());
                        Cell cell = row.createCell(i);
                        if (value == null) {
                            cell.setBlank();
                        } else if (numeric(column.sqlType())) {
                            Double exact = excelNumericValue(value);
                            if (exact != null) cell.setCellValue(exact);
                            else if (validNumber(value)) cell.setCellValue(value);
                            else cell.setCellValue(spreadsheetSafe(value));
                        } else {
                            cell.setCellValue(spreadsheetSafe(value));
                        }
                    }
                }
            }
            workbook.write(out);
            workbook.dispose();
        }
    }

    private void writeSql(OutputStream out, Map<String, Object> config, List<OutputTable> tables) throws Exception {
        String dialect = String.valueOf(config.get("sqlDialect"));
        int batchSize = ((Number) config.get("insertBatchSize")).intValue();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new NonClosingOutputStream(out), StandardCharsets.UTF_8));
        writer.write("-- ForgeTDM governed Entity Architecture output\n");
        writer.write("-- Dialect: " + dialect + "\n\n");
        for (OutputTable table : tables) {
            List<OutputColumn> columns = safeColumns(table);
            if (Boolean.TRUE.equals(config.get("includeDdl"))) {
                writer.write("CREATE TABLE " + quoteIdentifier(table.name(), dialect) + " (");
                for (int i = 0; i < columns.size(); i++) {
                    if (i > 0) writer.write(", ");
                    OutputColumn column = columns.get(i);
                    writer.write(quoteIdentifier(column.name(), dialect) + " " + sqlType(column.sqlType(), dialect));
                }
                writer.write(");\n");
            }
            int count = 0;
            for (Map<String, String> row : safeRows(table)) {
                writer.write("INSERT INTO " + quoteIdentifier(table.name(), dialect) + " (");
                writer.write(String.join(", ", columns.stream().map(c -> quoteIdentifier(c.name(), dialect)).toList()));
                writer.write(") VALUES (");
                List<String> values = new ArrayList<>(columns.size());
                for (OutputColumn column : columns) values.add(sqlLiteral(value(row, column.name()), column.sqlType(), dialect));
                writer.write(String.join(", ", values));
                writer.write(");\n");
                if (++count % batchSize == 0) writer.write("COMMIT;\n");
            }
            if (count % batchSize != 0) writer.write("COMMIT;\n");
            writer.write("\n");
        }
        writer.flush();
    }

    private long insertArtifact(ExecutionContext context, String targetType, String filename, String contentType,
                                ManagedFileVault.OutputHandle handle, long rows, String status,
                                String deliveryStatus, String endpointHost, int artifactRetentionDays) {
        Instant now = Instant.now();
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO be_execution_output_artifacts(
                        entity_id, execution_plan_id, engine_run_id, application_slice, application_label,
                        target_type, file_name, content_type, storage_key, key_salt, payload_iv,
                        size_bytes, sha256, row_count, status, delivery_status, endpoint_host,
                        created_by, created_at, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            int i = 0;
            ps.setObject(++i, context.entityId());
            ps.setObject(++i, context.planId());
            ps.setString(++i, context.engineRunId());
            ps.setString(++i, context.applicationSlice());
            ps.setString(++i, context.applicationLabel());
            ps.setString(++i, targetType);
            ps.setString(++i, filename);
            ps.setString(++i, contentType);
            ps.setString(++i, handle.storageKey());
            ps.setString(++i, handle.keySalt());
            ps.setString(++i, handle.iv());
            ps.setLong(++i, handle.clearSize());
            ps.setString(++i, handle.sha256());
            ps.setLong(++i, rows);
            ps.setString(++i, status);
            ps.setString(++i, deliveryStatus);
            ps.setString(++i, endpointHost);
            ps.setString(++i, actor());
            ps.setTimestamp(++i, Timestamp.from(now));
            ps.setTimestamp(++i, Timestamp.from(now.plus(artifactRetentionDays, ChronoUnit.DAYS)));
            return ps;
        }, key);
        Number id = key.getKey();
        if (id == null) throw ApiException.bad("Could not persist output artifact metadata");
        return id.longValue();
    }

    private Map<String, Object> artifactMetadata(Long planId, Long artifactId) {
        @SuppressWarnings("unchecked") List<Map<String, Object>> items = (List<Map<String, Object>>) list(planId).get("items");
        return items.stream().filter(item -> Objects.equals(((Number) item.get("artifactId")).longValue(), artifactId))
                .findFirst().orElseThrow(() -> ApiException.notFound("Execution output artifact " + artifactId + " not found"));
    }

    private ArtifactFormat artifactFormat(ValidatedTarget target, int tableCount) {
        String type = target.targetType();
        if ("HTTP_API".equals(type)) {
            String contentType = String.valueOf(target.configuration().get("contentType")).toLowerCase(Locale.ROOT);
            if (contentType.equals("text/csv")) type = "CSV";
            else if (contentType.contains("spreadsheetml")) type = "XLSX";
            else if (contentType.contains("sql") || contentType.equals("text/plain")) type = "SQL_SCRIPT";
            else type = "JSON";
        }
        String compression = String.valueOf(target.configuration().get("compression"));
        boolean zip = ("CSV".equals(type) || "JSON".equals(type))
                && ("ZIP".equals(compression) || ("AUTO".equals(compression) && tableCount > 1));
        if ("NONE".equals(compression) && tableCount > 1 && "CSV".equals(type)) {
            throw ApiException.bad("CSV output with multiple tables requires ZIP compression");
        }
        if ("NONE".equals(compression) && tableCount > 1 && "JSON".equals(type)
                && !"DOCUMENT".equals(target.configuration().get("jsonLayout"))
                && !"NDJSON".equals(target.configuration().get("jsonLayout"))) {
            throw ApiException.bad("Multi-table JSON ARRAY output requires ZIP compression");
        }
        return switch (type) {
            case "CSV" -> new ArtifactFormat(Kind.CSV, zip ? ".zip" : ".csv",
                    zip ? "application/zip" : "text/csv", zip);
            case "XLSX" -> new ArtifactFormat(Kind.XLSX, ".xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", false);
            case "SQL_SCRIPT" -> new ArtifactFormat(Kind.SQL, ".sql", "application/sql", false);
            default -> new ArtifactFormat(Kind.JSON, zip ? ".zip" : ".json",
                    zip ? "application/zip" : "application/json", zip);
        };
    }

    private URI validateEndpoint(String raw) {
        URI uri;
        try { uri = URI.create(raw); }
        catch (Exception failure) { throw ApiException.bad("outputConfiguration.endpointUrl is invalid"); }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!("https".equals(scheme) || (allowHttp && "http".equals(scheme)))) {
            throw ApiException.bad("HTTP API output endpoints must use HTTPS");
        }
        if (uri.getHost() == null || uri.getHost().isBlank() || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getRawQuery() != null) {
            throw ApiException.bad("HTTP API endpoint must have a host and cannot contain credentials, query parameters, or fragments");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (allowedApiHosts.isEmpty()) {
            throw ApiException.bad("HTTP API output is disabled until forgetdm.execution-output.allowed-api-hosts is configured");
        }
        if (!allowedApiHosts.contains(host)) {
            throw ApiException.bad("HTTP API endpoint host is not in the configured allow-list");
        }
        validateResolvedHost(host);
        return uri;
    }

    private void validateResolvedHost(String host) {
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress() || address.isMulticastAddress()
                        || privateOrReserved(address.getAddress())) {
                    throw ApiException.bad("HTTP API endpoint resolves to a private or reserved network");
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception failure) {
            throw ApiException.bad("HTTP API endpoint host could not be resolved");
        }
    }

    private static boolean privateOrReserved(byte[] address) {
        if (address.length == 4) {
            int a = Byte.toUnsignedInt(address[0]);
            int b = Byte.toUnsignedInt(address[1]);
            return a == 0 || a == 10 || a == 127 || a >= 224
                    || (a == 100 && b >= 64 && b <= 127)
                    || (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && (b == 0 || b == 168)) || (a == 198 && (b == 18 || b == 19));
        }
        // IPv6 unique-local, link-local, unspecified, loopback, multicast, and IPv4-mapped private ranges.
        int first = Byte.toUnsignedInt(address[0]);
        return (first & 0xfe) == 0xfc || first == 0xfe || first == 0xff;
    }

    private static Map<String, Object> safeHeaders(Object raw) {
        Map<String, Object> input = objectMap(raw);
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        input.forEach((name, value) -> {
            validateHeaderName(name, "outputConfiguration.headers");
            if (SENSITIVE_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw ApiException.bad("Sensitive HTTP headers must use secretRef and cannot be stored in outputConfiguration");
            }
            String clean = text(value);
            if (clean == null || clean.contains("\r") || clean.contains("\n") || clean.length() > 1000) {
                throw ApiException.bad("HTTP header values must be non-empty, single-line text up to 1000 characters");
            }
            out.put(name, clean);
        });
        return Map.copyOf(out);
    }

    private static void validateHeaderName(String name, String label) {
        if (name == null || !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,100}")) {
            throw ApiException.bad(label + " contains an invalid HTTP header name");
        }
    }

    private static void rejectApiOnlyFields(Map<String, Object> supplied) {
        List<String> used = List.of("endpointUrl", "httpMethod", "contentType", "deliveryMode", "batchSize",
                        "timeoutSeconds", "idempotencyHeader", "secretRef", "headers").stream()
                .filter(supplied::containsKey).toList();
        if (!used.isEmpty()) throw ApiException.bad("HTTP-only outputConfiguration field(s) cannot be used for a file target: " + used);
    }

    private static String endpointHost(ValidatedTarget target) {
        if (!"HTTP_API".equals(target.targetType())) return null;
        return URI.create(String.valueOf(target.configuration().get("endpointUrl"))).getHost().toLowerCase(Locale.ROOT);
    }

    private static String safeFilename(String requested, ExecutionContext context, String extension) {
        String base = requested;
        if (base == null) base = Optional.ofNullable(context.applicationLabel()).orElse("entity-output");
        base = base.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "-").replaceAll("\\s+", "-");
        base = base.replaceAll("(?i)\\.(csv|json|xlsx|sql|zip)$", "");
        if (base.isBlank()) base = "entity-output";
        if (base.length() > 180) base = base.substring(0, 180);
        return base + extension;
    }

    private static String safeComponent(String value) {
        String out = value == null ? "table" : value.replaceAll("[^A-Za-z0-9._-]", "-");
        return out.isBlank() ? "table" : out.substring(0, Math.min(120, out.length()));
    }

    private static void validateUniqueOutputTables(List<OutputTable> tables) {
        Set<String> names = new HashSet<>();
        for (OutputTable table : tables) {
            String name = text(table.name());
            if (name == null) throw ApiException.bad("Output target contains a table with no name");
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                throw ApiException.bad("Output target contains duplicate table name '" + name + "'");
            }
        }
    }

    private static void validateUniqueArchiveEntries(List<OutputTable> tables, Kind kind) {
        String extension = kind == Kind.CSV ? ".csv" : ".json";
        Set<String> entries = new HashSet<>();
        for (OutputTable table : tables) {
            String entry = (safeComponent(table.name()) + extension).toLowerCase(Locale.ROOT);
            if (!entries.add(entry)) {
                throw ApiException.bad("Output table name collision after archive filename sanitization: " + entry);
            }
        }
    }

    private static String uniqueSheetName(String raw, Set<String> used) {
        String base = raw == null ? "Table" : raw.replaceAll("[\\\\/?*\\[\\]:]", "-").trim();
        if (base.isBlank()) base = "Table";
        base = base.substring(0, Math.min(31, base.length()));
        String name = base;
        int n = 2;
        while (!used.add(name.toLowerCase(Locale.ROOT))) {
            String suffix = "-" + n++;
            name = base.substring(0, Math.min(base.length(), 31 - suffix.length())) + suffix;
        }
        return name;
    }

    private static String spreadsheetSafe(String value) {
        if (value == null || value.isEmpty()) return value;
        char first = value.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@' ? "'" + value : value;
    }

    private static String quoteIdentifier(String value, String dialect) {
        if (value == null || !value.matches("[A-Za-z_][A-Za-z0-9_$#]{0,127}")) {
            throw ApiException.bad("SQL output contains an unsupported identifier");
        }
        if ("SQL_SERVER".equals(dialect)) return "[" + value.replace("]", "]]" ) + "]";
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String sqlType(String raw, String dialect) {
        String type = raw == null ? "VARCHAR(4000)" : raw.trim().toUpperCase(Locale.ROOT);
        if (!type.matches("[A-Z][A-Z0-9_ ]*(\\([0-9]+(,[0-9]+)?\\))?")) type = "VARCHAR(4000)";
        if ("ORACLE".equals(dialect) && type.equals("BOOLEAN")) return "NUMBER(1)";
        if ("SQL_SERVER".equals(dialect) && type.equals("BOOLEAN")) return "BIT";
        return type;
    }

    private static String sqlLiteral(String value, String type, String dialect) {
        if (value == null) return "NULL";
        if (numeric(type)) {
            try { return new BigDecimal(value).toPlainString(); } catch (NumberFormatException ignored) { }
        }
        if (booleanType(type)) {
            boolean truth = Set.of("true", "t", "yes", "y", "1").contains(value.toLowerCase(Locale.ROOT));
            return Set.of("ORACLE", "SQL_SERVER").contains(dialect) ? (truth ? "1" : "0") : (truth ? "TRUE" : "FALSE");
        }
        return "'" + value.replace("'", "''") + "'";
    }

    private static boolean numeric(String type) {
        String value = type == null ? "" : type.toUpperCase(Locale.ROOT);
        return value.matches(".*(INT|DECIMAL|NUMERIC|NUMBER|FLOAT|DOUBLE|REAL|MONEY).*" );
    }

    private static boolean validNumber(String value) {
        if (value == null) return false;
        try { new BigDecimal(value); return true; }
        catch (NumberFormatException ignored) { return false; }
    }

    /**
     * Excel numeric cells are IEEE-754 doubles. Preserve identifiers and high-precision decimals as
     * text unless the decimal value survives the conversion exactly within Excel's 15-digit policy.
     */
    private static Double excelNumericValue(String value) {
        try {
            BigDecimal decimal = new BigDecimal(value).stripTrailingZeros();
            if (decimal.precision() > 15) return null;
            double encoded = decimal.doubleValue();
            if (!Double.isFinite(encoded)) return null;
            if (decimal.scale() <= 0
                    && decimal.abs().compareTo(BigDecimal.valueOf(9_007_199_254_740_991L)) > 0) return null;
            return decimal.compareTo(BigDecimal.valueOf(encoded).stripTrailingZeros()) == 0 ? encoded : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean booleanType(String type) {
        String value = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        return value.equals("BOOLEAN") || value.equals("BOOL") || value.equals("BIT");
    }

    private static String value(Map<String, String> row, String column) {
        if (row == null) return null;
        if (row.containsKey(column)) return row.get(column);
        for (Map.Entry<String, String> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(column)) return entry.getValue();
        }
        return null;
    }

    private static List<OutputColumn> safeColumns(OutputTable table) {
        return table.columns() == null ? List.of() : table.columns();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> safeRows(OutputTable table) {
        return table.rows() == null ? List.of() : (List<Map<String, String>>) (List<?>) table.rows();
    }

    private static Map<String, Object> objectMap(Object raw) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> map)) throw ApiException.bad("outputConfiguration must be an object");
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        map.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }

    private static void putText(Map<String, Object> out, String key, Object raw) {
        String value = text(raw);
        if (value != null) out.put(key, value);
    }

    private static String requiredText(Object raw, String label) {
        String value = text(raw);
        if (value == null) throw ApiException.bad(label + " is required");
        return value;
    }

    private static String text(Object raw) {
        if (raw == null) return null;
        String value = String.valueOf(raw).trim();
        return value.isEmpty() ? null : value;
    }

    private static String upper(Object raw, String fallback) {
        String value = text(raw);
        return value == null ? fallback : value.toUpperCase(Locale.ROOT);
    }

    private static boolean bool(Object raw, boolean fallback) {
        if (raw == null) return fallback;
        if (raw instanceof Boolean value) return value;
        String value = String.valueOf(raw).trim();
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw ApiException.bad("Boolean outputConfiguration values must be true or false");
    }

    private static int integer(Object raw, int min, int max, int fallback, String label) {
        if (raw == null) return fallback;
        try {
            int value = raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw));
            if (value < min || value > max) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException failure) {
            throw ApiException.bad(label + " must be between " + min + " and " + max);
        }
    }

    private static Set<String> normalizedHosts(String raw) {
        if (raw == null || raw.isBlank()) return Set.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String host : raw.split(",")) {
            String value = host.trim().toLowerCase(Locale.ROOT);
            if (!value.isEmpty()) out.add(value);
        }
        return Set.copyOf(out);
    }

    private static String actor() {
        return AccessContext.current().map(p -> p.username()).orElse("system");
    }

    private static void put(Map<String, Object> map, String key, Object value) {
        if (value != null) map.put(key, value);
    }

    private enum Kind { CSV, XLSX, JSON, SQL }
    private record ArtifactFormat(Kind kind, String extension, String contentType, boolean zipped) {}

    /** Prevent format writers from closing the vault/zip stream they do not own. */
    private static final class NonClosingOutputStream extends java.io.FilterOutputStream {
        private NonClosingOutputStream(OutputStream out) { super(out); }
        @Override public void close() throws java.io.IOException { flush(); }
    }

    /** Verify the immutable evidence hash/size as bytes are streamed to the caller. */
    private static final class VerifyingInputStream extends FilterInputStream {
        private final long expectedSize;
        private final String expectedSha;
        private final java.security.MessageDigest digest;
        private long count;
        private boolean verified;

        private VerifyingInputStream(InputStream in, long expectedSize, String expectedSha) {
            super(in);
            this.expectedSize = expectedSize;
            this.expectedSha = expectedSha;
            try { this.digest = java.security.MessageDigest.getInstance("SHA-256"); }
            catch (Exception impossible) { throw new IllegalStateException(impossible); }
        }

        @Override public int read() throws IOException {
            int value = super.read();
            if (value < 0) verify();
            else { digest.update((byte) value); count++; }
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = super.read(bytes, offset, length);
            if (read < 0) verify();
            else if (read > 0) { digest.update(bytes, offset, read); count += read; }
            return read;
        }

        @Override public void close() throws IOException {
            try {
                if (!verified) {
                    byte[] buffer = new byte[8192];
                    while (read(buffer) >= 0) { /* drain so partial consumers still verify */ }
                }
            } finally {
                super.close();
            }
        }

        private void verify() throws IOException {
            if (verified) return;
            verified = true;
            String actual = java.util.HexFormat.of().formatHex(digest.digest());
            if (count != expectedSize || !actual.equalsIgnoreCase(expectedSha)) {
                throw new IOException("Execution output artifact integrity verification failed");
            }
        }
    }
}
