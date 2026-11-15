package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.OwnershipGuard;
import org.apache.tika.Tika;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A file-specific review is bound to the exact bytes and saved profile version used by a job. */
@Service
public class FileRuleReviewService {
    public record RuleView(int index, String name, String piiType, String selector, String function, String pattern) {}
    public record ReviewView(String id, String fileName, String mediaType, String outputStrategy,
                             String outputExtension, long size, String sourceSha256, int profileVersion,
                             List<RuleView> rules, Instant expiresAt) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final UnstructuredProfileRepository profiles;
    private final OwnershipGuard ownership;
    private final long maxUploadBytes;
    private final Tika tika = new Tika();

    public FileRuleReviewService(JdbcTemplate jdbc, ObjectMapper json, UnstructuredProfileRepository profiles,
                                 OwnershipGuard ownership,
                                 @Value("${forgetdm.file-vault.max-upload-bytes:104857600}") long maxUploadBytes) {
        this.jdbc = jdbc; this.json = json; this.profiles = profiles; this.ownership = ownership;
        this.maxUploadBytes = maxUploadBytes;
    }

    public ReviewView inspect(Long profileId, MultipartFile file) {
        UnstructuredProfileEntity profile = profiles.findById(profileId)
                .orElseThrow(() -> ApiException.notFound("Masking profile not found"));
        ownership.assertCanSee("unstructured masking profile", profileId,
                profile.getOwnerUserId(), profile.getOwnerGroupId(), profile.getVisibility());
        if (!"ACTIVE".equals(profile.getStatus())) throw ApiException.bad("Activate the saved profile before reviewing a file");
        if (file == null || file.isEmpty()) throw ApiException.bad("Choose a non-empty file");
        if (file.getSize() > maxUploadBytes) throw ApiException.bad("File exceeds the managed upload limit");
        List<RuleView> rules = enabledRules(profile.getRulesJson());
        if (rules.isEmpty()) throw ApiException.bad("The profile has no enabled masking rules");
        String filename = safeFilename(file.getOriginalFilename());
        String media;
        try (InputStream in = file.getInputStream()) { media = tika.detect(in.readNBytes(65536), filename); }
        catch (Exception e) { throw ApiException.bad("Could not inspect the file format"); }
        if (media.startsWith("image/") || media.startsWith("audio/") || media.startsWith("video/"))
            throw ApiException.bad("This file needs an approved OCR or transcription adapter before masking");
        String strategy = strategy(media, filename);
        String extension = "SAFE_TEXT_REBUILD".equals(strategy) ? "txt" :
                "NATIVE_XLSX".equals(strategy) ? "xlsx" :
                "NATIVE_DELIMITED".equals(strategy) ? filename.toLowerCase(Locale.ROOT).endsWith(".tsv") ? "tsv" : "csv" :
                "NATIVE_JSON".equals(strategy) ? "json" : "NATIVE_XML".equals(strategy) ? "xml" :
                "NATIVE_HTML".equals(strategy) ? "html" : "txt";
        String digest = sha256(file);
        String id = UUID.randomUUID().toString();
        Instant expires = Instant.now().plus(30, ChronoUnit.MINUTES);
        jdbc.update("INSERT INTO unstructured_file_reviews(id,owner_user_id,profile_id,profile_version,rules_sha256,source_sha256,original_filename,detected_format,output_strategy,expires_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id, actorId(), profileId, profile.getVersionNo(), hash(profile.getRulesJson()), digest,
                filename, media, strategy, Timestamp.from(expires));
        return new ReviewView(id, filename, media, strategy, extension, file.getSize(), digest,
                profile.getVersionNo(), rules, expires);
    }

    /** Called inside the job creation transaction. A review is single-use even under concurrent submissions. */
    public void consume(String reviewId, Long profileId, MultipartFile file, String approvedRules) {
        if (reviewId == null || !reviewId.matches("[a-f0-9-]{36}"))
            throw ApiException.bad("Review and approve this exact file and its masking rules before starting");
        Map<String, Object> row = jdbc.queryForList("SELECT * FROM unstructured_file_reviews WHERE id=? AND owner_user_id=? FOR UPDATE",
                reviewId, actorId()).stream().findFirst().orElseThrow(() -> ApiException.bad("File rule review is missing; review the file again"));
        if (row.get("consumed_job_id") != null) throw ApiException.conflict("This file review was already used; inspect run history before retrying");
        if (((Timestamp) row.get("expires_at")).toInstant().isBefore(Instant.now()))
            throw ApiException.conflict("File rule review expired; review again");
        Map<String, Object> profile = jdbc.queryForList("SELECT version_no,rules_json,status FROM unstructured_masking_profiles WHERE id=? FOR UPDATE",
                profileId).stream().findFirst().orElseThrow(() -> ApiException.conflict("Masking profile is unavailable; review again"));
        String rulesJson = String.valueOf(profile.get("rules_json"));
        if (!profileId.equals(((Number) row.get("profile_id")).longValue())
                || !"ACTIVE".equals(profile.get("status"))
                || ((Number) profile.get("version_no")).intValue() != ((Number) row.get("profile_version")).intValue()
                || !hash(rulesJson).equals(row.get("rules_sha256")))
            throw ApiException.conflict("Masking profile changed after review; review the file again");
        if (file == null || file.isEmpty() || !safeFilename(file.getOriginalFilename()).equals(row.get("original_filename"))
                || !sha256(file).equals(row.get("source_sha256")))
            throw ApiException.conflict("File bytes changed after review; review the new file");
        List<Integer> required = enabledRules(rulesJson).stream().map(RuleView::index).toList();
        List<Integer> approved = new ArrayList<>();
        try {
            for (String part : approvedRules.split(",", -1)) approved.add(Integer.parseInt(part.trim()));
        } catch (Exception invalid) { throw ApiException.bad("Approve each enabled masking rule before starting"); }
        if (approved.size() != Set.copyOf(approved).size() || !Set.copyOf(approved).equals(Set.copyOf(required)))
            throw ApiException.bad("Approve every enabled rule or edit the profile to disable an unwanted rule");
        jdbc.update("UPDATE unstructured_file_reviews SET consumed_job_id=0 WHERE id=? AND consumed_job_id IS NULL", reviewId);
    }

    public void bindJob(String reviewId, Long jobId) {
        jdbc.update("UPDATE unstructured_file_reviews SET consumed_job_id=? WHERE id=? AND owner_user_id=? AND consumed_job_id=0",
                jobId, reviewId, actorId());
    }

    private List<RuleView> enabledRules(String raw) {
        try {
            JsonNode array = json.readTree(raw);
            if (!array.isArray()) throw new IllegalArgumentException();
            List<RuleView> out = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                JsonNode rule = array.get(i);
                if (rule.path("enabled").asBoolean(true)) out.add(new RuleView(i, rule.path("name").asText(),
                        rule.path("piiType").asText(), rule.path("selector").asText(),
                        rule.path("function").asText(), rule.path("pattern").asText()));
            }
            return out;
        } catch (Exception invalid) { throw ApiException.conflict("Saved masking rules could not be reviewed"); }
    }

    private String strategy(String media, String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        if (media.contains("json") || lower.endsWith(".json")) return "NATIVE_JSON";
        if (ExcelWorkbookMasker.isExcel(media)) return "NATIVE_XLSX";
        if (media.contains("csv") || media.contains("tab-separated") || lower.endsWith(".csv") || lower.endsWith(".tsv")) return "NATIVE_DELIMITED";
        if (UnstructuredMaskingService.isXml(media, lower)) return "NATIVE_XML";
        if (media.contains("html") || lower.endsWith(".html") || lower.endsWith(".htm")) return "NATIVE_HTML";
        if (media.startsWith("text/") || lower.endsWith(".log") || lower.endsWith(".txt")) return "NATIVE_TEXT";
        return "SAFE_TEXT_REBUILD";
    }

    private String sha256(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192]; int count;
            while ((count = in.read(buffer)) >= 0) digest.update(buffer, 0, count);
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception e) { throw ApiException.bad("Could not verify the file bytes"); }
    }

    private String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }

    private long actorId() {
        return AccessContext.current().filter(p -> p.userId() != null).map(p -> p.userId())
                .orElseThrow(() -> ApiException.forbidden("Authentication required"));
    }

    private String safeFilename(String value) {
        String name = value == null ? "file" : value.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\r\\n\\t]", "_");
        return name.isBlank() ? "file" : name.substring(0, Math.min(name.length(), 500));
    }
}
