package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskContext;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.core.util.PiiPatterns;
import io.forgetdm.filevault.ManagedFileVault;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.OwnershipGuard;
import jakarta.annotation.PreDestroy;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.TextNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class UnstructuredMaskingService {
    private static final int PREVIEW_CAP = 12_000;
    private final UnstructuredProfileRepository profiles;
    private final UnstructuredJobRepository jobs;
    private final ManagedFileVault vault;
    private final MaskingEngine masking;
    private final ObjectMapper json;
    private final AuditService audit;
    private final OwnershipGuard ownership;
    private final long maxUploadBytes;
    private final int maxExtractedChars;
    private final long retentionHours;
    private final Tika tika = new Tika();
    private final ExecutorService executor = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "forgetdm-unstructured-mask"); t.setDaemon(true); return t;
    });

    public UnstructuredMaskingService(UnstructuredProfileRepository profiles, UnstructuredJobRepository jobs,
                                      ManagedFileVault vault, MaskingEngine masking, ObjectMapper json,
                                      AuditService audit, OwnershipGuard ownership,
                                      @Value("${forgetdm.file-vault.max-upload-bytes:104857600}") long maxUploadBytes,
                                      @Value("${forgetdm.file-vault.max-extracted-chars:25000000}") int maxExtractedChars,
                                      @Value("${forgetdm.file-vault.output-retention-hours:72}") long retentionHours) {
        this.profiles = profiles; this.jobs = jobs; this.vault = vault; this.masking = masking;
        this.json = json; this.audit = audit; this.ownership = ownership; this.maxUploadBytes = maxUploadBytes;
        this.maxExtractedChars = maxExtractedChars; this.retentionHours = retentionHours;
    }

    @PreDestroy void shutdown() { executor.shutdownNow(); }

    public List<UnstructuredProfileEntity> listProfiles() {
        ensureDefaultProfile();
        List<UnstructuredProfileEntity> out = new ArrayList<>(profiles.findAll().stream()
                .filter(profile -> ownership.canSee(profile.getOwnerUserId(), profile.getOwnerGroupId(), profile.getVisibility()))
                .toList());
        out.sort(Comparator.comparing(UnstructuredProfileEntity::getName, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    public UnstructuredProfileEntity getProfile(Long id) {
        UnstructuredProfileEntity profile = findProfile(id);
        ownership.assertCanSee("unstructured masking profile", id,
                profile.getOwnerUserId(), profile.getOwnerGroupId(), profile.getVisibility());
        return profile;
    }

    @Transactional
    public UnstructuredProfileEntity saveProfile(UnstructuredProfileEntity input) {
        if (input == null || input.getName() == null || input.getName().isBlank()) throw ApiException.bad("Profile name is required");
        List<Rule> parsed = parseRules(input.getRulesJson());
        if (parsed.isEmpty()) throw ApiException.bad("Add at least one masking rule");
        validateRules(parsed);
        UnstructuredProfileEntity target;
        if (input.getId() == null) {
            target = profiles.findByNameIgnoreCase(input.getName().trim()).orElseGet(UnstructuredProfileEntity::new);
            if (target.getId() != null) {
                ownership.assertCanSee("unstructured masking profile", target.getId(),
                        target.getOwnerUserId(), target.getOwnerGroupId(), target.getVisibility());
            }
        } else {
            target = getProfile(input.getId());
        }
        boolean update = target.getId() != null;
        target.setName(input.getName().trim()); target.setDescription(input.getDescription());
        target.setRulesJson(canonicalRules(parsed));
        target.setStatus(normalizeStatus(input.getStatus()));
        if (!update) {
            target.setCreatedBy(actor());
            stampProfileOwnership(target, input.getVisibility());
        } else if (input.getVisibility() != null && !input.getVisibility().isBlank()) {
            target.setVisibility(normalizeVisibility(input.getVisibility()));
        }
        target.setUpdatedAt(Instant.now()); if (update) target.setVersionNo(target.getVersionNo() + 1);
        UnstructuredProfileEntity saved = profiles.save(target);
        audit.record(actor(), update ? "UNSTRUCTURED_PROFILE_UPDATED" : "UNSTRUCTURED_PROFILE_CREATED", "MASKING",
                "UNSTRUCTURED_PROFILE", String.valueOf(saved.getId()), saved.getName(), "SUCCESS",
                "version=" + saved.getVersionNo() + " rules=" + parsed.size(), null);
        return saved;
    }

    public void deleteProfile(Long id) {
        UnstructuredProfileEntity profile = getProfile(id);
        profiles.delete(profile);
        audit.record(actor(), "UNSTRUCTURED_PROFILE_DELETED", "MASKING", "UNSTRUCTURED_PROFILE",
                String.valueOf(id), profile.getName(), "SUCCESS", "Deleted unstructured masking profile",
                "{\"version\":" + profile.getVersionNo() + ",\"status\":\"" + jsonText(profile.getStatus()) + "\"}");
    }

    public Map<String, Object> preview(Long profileId, String text, String seed) {
        if (text == null || text.isBlank()) throw ApiException.bad("Enter sample text to preview");
        if (text.length() > PREVIEW_CAP) throw ApiException.bad("Preview text is limited to " + PREVIEW_CAP + " characters");
        UnstructuredProfileEntity profile = getProfile(profileId);
        MaskResult result = maskText(text, "preview", parseRules(profile.getRulesJson()), masking.withSeed(seed), new LinkedHashMap<>());
        return Map.of("original", text, "masked", result.text(), "findingsCount", result.count(), "findings", result.findings());
    }

    @Transactional
    public UnstructuredJobEntity start(Long profileId, MultipartFile file, String seed) {
        UnstructuredProfileEntity profile = getProfile(profileId);
        if (!"ACTIVE".equals(profile.getStatus())) throw ApiException.bad("Activate the masking profile before running it");
        if (file == null || file.isEmpty()) throw ApiException.bad("Choose a non-empty file");
        if (file.getSize() > maxUploadBytes) throw ApiException.bad("File exceeds the managed upload limit of " + maxUploadBytes + " bytes");
        ManagedFileVault.Stored stored;
        try { stored = vault.store(file.getInputStream(), file.getSize()); }
        catch (Exception e) { throw e instanceof ApiException a ? a : ApiException.bad("Upload failed: " + e.getMessage()); }
        UnstructuredJobEntity job = new UnstructuredJobEntity();
        job.setProfileId(profileId); job.setProfileVersion(profile.getVersionNo());
        job.setRulesSnapshotJson(profile.getRulesJson());
        job.setOriginalFilename(safeFilename(file.getOriginalFilename())); job.setBytesRead(file.getSize());
        job.setSourceSha256(stored.sha256()); job.setSourceStorageKey(stored.storageKey());
        job.setSourceKeySalt(stored.keySalt()); job.setSourceIv(stored.iv()); job.setCreatedBy(actor());
        stampJobOwnership(job);
        job.setMessage("Encrypted upload accepted; waiting for an available worker");
        job.setFindingsJson("{}");
        UnstructuredJobEntity saved = jobs.save(job);
        Long id = saved.getId(); String effectiveSeed = seed == null ? "" : seed;
        audit.record(actor(), "UNSTRUCTURED_JOB_QUEUED", "MASKING", "UNSTRUCTURED_JOB", String.valueOf(id),
                saved.getOriginalFilename(), "SUCCESS", "profile=" + profile.getName() + " sha256=" + stored.sha256(), null);
        submitAfterCommit(id, effectiveSeed);
        return saved;
    }

    private void submitAfterCommit(Long id, String seed) {
        Runnable submit = () -> executor.submit(() -> process(id, seed));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { submit.run(); }
            });
        } else {
            submit.run();
        }
    }

    public List<UnstructuredJobEntity> listJobs() {
        return jobs.findAll().stream()
                .filter(job -> ownership.canSee(job.getOwnerUserId(), job.getOwnerGroupId(), job.getVisibility()))
                .sorted(Comparator.comparing(UnstructuredJobEntity::getCreatedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .limit(100)
                .toList();
    }
    public UnstructuredJobEntity getJob(Long id) {
        UnstructuredJobEntity job = findJob(id);
        ownership.assertCanSee("unstructured masking job", id,
                job.getOwnerUserId(), job.getOwnerGroupId(), job.getVisibility());
        return job;
    }

    @Transactional
    public UnstructuredJobEntity cancel(Long id) {
        UnstructuredJobEntity job = getJob(id);
        if (Set.of("COMPLETED", "FAILED", "CANCELED").contains(job.getStatus())) return job;
        job.setCancelRequested(true); job.setMessage("Cancellation requested; the current extraction stage will stop at its safe boundary");
        UnstructuredJobEntity saved = jobs.save(job);
        audit.record(actor(), "UNSTRUCTURED_JOB_CANCEL_REQUESTED", "CANCEL", "UNSTRUCTURED_JOB", String.valueOf(id),
                job.getOriginalFilename(), "SUCCESS", "Cancellation requested", null);
        return saved;
    }

    public Download output(Long id) {
        UnstructuredJobEntity job = getJob(id);
        if (!"COMPLETED".equals(job.getStatus()) || job.getOutputStorageKey() == null)
            throw ApiException.bad("This job has no completed masked output");
        return new Download(job.getOutputName(), contentType(job.getOutputName()),
                vault.open(job.getOutputStorageKey(), job.getOutputKeySalt(), job.getOutputIv()));
    }
    public record Download(String filename, String contentType, InputStream stream) {}

    @Transactional
    public void deleteJob(Long id) {
        UnstructuredJobEntity job = getJob(id);
        if ("RUNNING".equals(job.getStatus()) || "QUEUED".equals(job.getStatus())) throw ApiException.bad("Cancel the job before deleting it");
        vault.delete(job.getSourceStorageKey()); vault.delete(job.getOutputStorageKey()); jobs.delete(job);
        audit.record(actor(), "UNSTRUCTURED_JOB_DELETED", "MASKING", "UNSTRUCTURED_JOB",
                String.valueOf(id), job.getOriginalFilename(), "SUCCESS", "Deleted unstructured masking job",
                "{\"previousStatus\":\"" + jsonText(job.getStatus()) + "\",\"profileId\":"
                        + job.getProfileId() + ",\"hadOutput\":" + (job.getOutputStorageKey() != null) + "}");
    }

    private static String jsonText(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void process(Long id, String seed) {
        try {
            UnstructuredJobEntity job = findJob(id);
            update(job, "RUNNING", "DETECT", 5, "Detecting content type without trusting the filename");
            job = findJob(id);
            audit.record(job.getCreatedBy(), "UNSTRUCTURED_JOB_STARTED", "MASKING", "UNSTRUCTURED_JOB", String.valueOf(id),
                    job.getOriginalFilename(), "SUCCESS", "Unstructured masking worker started", null);
            // The queued job must use exactly the version reviewed before upload, even if an editor saves later.
            String frozenRules = job.getRulesSnapshotJson();
            List<Rule> rules = parseRules(frozenRules == null ? findProfile(job.getProfileId()).getRulesJson() : frozenRules);
            checkCanceled(id);
            String mediaType = detectMediaType(job);
            job = findJob(id); job.setDetectedFormat(mediaType); jobs.save(job);
            checkCanceled(id);

            update(job, "RUNNING", "EXTRACT", 18, "Reading text through a bounded, fail-closed format adapter");
            Processed processed = processFormat(job, mediaType, rules, masking.withSeed(seed));
            checkCanceled(id);
            update(job, "RUNNING", "WRITE", 86, "Writing only masked content to encrypted managed storage");
            ManagedFileVault.OutputHandle output = vault.createOutput();
            try (output) { output.stream().write(processed.bytes()); }
            job = findJob(id); job.setOutputStorageKey(output.storageKey()); job.setOutputKeySalt(output.keySalt()); job.setOutputIv(output.iv());
            job.setOutputSha256(output.sha256()); job.setOutputName(maskedName(job.getOriginalFilename(), processed.extension()));
            job.setOutputStrategy(processed.strategy()); job.setFindingsCount(processed.findings().values().stream().mapToLong(Long::longValue).sum());
            job.setFindingsJson(json.writeValueAsString(processed.findings())); job.setCharsProcessed(processed.charsProcessed());
            job.setStatus("COMPLETED"); job.setStage("COMPLETED"); job.setProgress(100); job.setMessage(completionMessage(processed.note()));
            job.setFinishedAt(Instant.now()); jobs.save(job); vault.delete(job.getSourceStorageKey()); clearSource(job);
            audit.record(job.getCreatedBy(), "UNSTRUCTURED_JOB_COMPLETED", "MASKING", "UNSTRUCTURED_JOB", String.valueOf(id),
                    job.getOriginalFilename(), "SUCCESS", "findings=" + job.getFindingsCount() + " strategy=" + job.getOutputStrategy(), job.getFindingsJson());
        } catch (Canceled e) {
            UnstructuredJobEntity job = findJob(id); job.setStatus("CANCELED"); job.setStage("CANCELED"); job.setMessage("Canceled; encrypted source and incomplete output were destroyed");
            job.setFinishedAt(Instant.now()); jobs.save(job); vault.delete(job.getSourceStorageKey()); vault.delete(job.getOutputStorageKey()); clearSource(job);
            audit.record(job.getCreatedBy(), "UNSTRUCTURED_JOB_CANCELED", "CANCEL", "UNSTRUCTURED_JOB", String.valueOf(id),
                    job.getOriginalFilename(), "SUCCESS", "Encrypted payloads destroyed", null);
        } catch (Throwable e) {
            failJob(id, e, "Masking failed closed; no unmasked output was released");
        }
    }

    private static String completionMessage(String note) {
        String message = "Masked output is ready; the encrypted source copy was destroyed" + (note == null || note.isBlank() ? "" : ". " + note);
        return message.length() > 1000 ? message.substring(0, 997) + "..." : message;
    }

    private void failJob(Long id, Throwable error, String message) {
        jobs.findById(id).ifPresent(job -> {
            job.setStatus("FAILED"); job.setStage("FAILED"); job.setProgress(Math.min(job.getProgress(), 99));
            job.setMessage(message); job.setErrorMessage(safeError(error)); job.setFinishedAt(Instant.now()); jobs.save(job);
            vault.delete(job.getSourceStorageKey()); vault.delete(job.getOutputStorageKey()); clearSource(job);
            audit.record(job.getCreatedBy(), "UNSTRUCTURED_JOB_FAILED", "MASKING", "UNSTRUCTURED_JOB", String.valueOf(id),
                    job.getOriginalFilename(), "FAILURE", safeError(error), null);
        });
    }

    private Processed processFormat(UnstructuredJobEntity job, String mediaType, List<Rule> rules, MaskingEngine engine) throws Exception {
        String lowerName = job.getOriginalFilename().toLowerCase(Locale.ROOT);
        Map<String, Long> findings = new LinkedHashMap<>();
        if (isJson(mediaType, lowerName)) {
            update(job, "RUNNING", "EXTRACT", 30, "Reading structured JSON content");
            JsonNode root; try (InputStream in = source(job)) { root = json.readTree(in); }
            update(job, "RUNNING", "MASK", 58, "Masking JSON values while preserving keys and structure");
            maskJson(root, "$", rules, engine, findings, new long[]{0});
            byte[] bytes = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
            return new Processed(bytes, "json", "NATIVE_JSON", bytes.length, findings);
        }
        if (ExcelWorkbookMasker.isExcel(mediaType)) return processExcel(job, rules, engine, findings);
        if (isCsv(mediaType, lowerName)) return processCsv(job, rules, engine, findings, lowerName.endsWith(".tsv") ? '\t' : ',');
        if (isXml(mediaType, lowerName)) return processXml(job, rules, engine, findings);
        if (isHtml(mediaType, lowerName)) return processHtml(job, rules, engine, findings);
        if (mediaType.startsWith("text/") || lowerName.endsWith(".log") || lowerName.endsWith(".txt")) {
            update(job, "RUNNING", "EXTRACT", 34, "Reading plain text within the configured safety limit");
            String text; try (InputStream in = source(job)) { text = readBounded(in); }
            update(job, "RUNNING", "MASK", 66, "Applying contextual and profile masking rules");
            MaskResult result = maskText(text, "$", rules, engine, findings);
            return new Processed(result.text().getBytes(StandardCharsets.UTF_8), extension(lowerName, "txt"), "NATIVE_TEXT", text.length(), findings);
        }
        update(job, "RUNNING", "EXTRACT", 32, "Extracting text from " + mediaType + " and rebuilding a safe text-only output");
        String extracted = extractWithTika(job);
        if (extracted.isBlank()) throw ApiException.bad("No maskable text could be extracted. Image-only documents require an approved OCR service; the original file was not copied.");
        MaskResult result = maskText(extracted, "$", rules, engine, findings);
        return new Processed(result.text().getBytes(StandardCharsets.UTF_8), "txt", "SAFE_TEXT_REBUILD", extracted.length(), findings);
    }

    private Processed processCsv(UnstructuredJobEntity job, List<Rule> rules, MaskingEngine engine,
                                 Map<String, Long> findings, char delimiter) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); long chars = 0; long row = 0;
        CSVFormat format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).setHeader().setSkipHeaderRecord(true).get();
        try (InputStream in = source(job); Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8);
             CSVParser parser = format.parse(reader); Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
             CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT.builder().setDelimiter(delimiter).setHeader(parser.getHeaderNames().toArray(String[]::new)).get())) {
            List<String> headers = parser.getHeaderNames();
            for (CSVRecord record : parser) {
                checkCanceled(job.getId()); List<String> values = new ArrayList<>(); row++;
                Map<String, String> originalRow = new LinkedHashMap<>();
                for (int i = 0; i < headers.size() && i < record.size(); i++)
                    putContext(originalRow, headers.get(i), record.get(i));
                Map<String, String> selectors = new LinkedHashMap<>();
                for (String header : headers) selectors.put(header.toLowerCase(Locale.ROOT), header);
                Map<String, String> maskedRow = maskRecord(originalRow, selectors, rules, engine, findings);
                for (int i = 0; i < record.size(); i++) {
                    String selector = i < headers.size() ? headers.get(i) : "column_" + (i + 1);
                    String value = record.get(i); chars += value.length();
                    values.add(i < headers.size() ? maskedRow.get(selector.toLowerCase(Locale.ROOT))
                            : maskText(value, selector, rules, engine, findings).text());
                }
                printer.printRecord(values);
                if (row % 500 == 0) update(job, "RUNNING", "MASK", Math.min(80, 35 + (int) Math.log10(row + 1) * 12), "Masked " + row + " delimited records");
            }
        }
        return new Processed(out.toByteArray(), delimiter == '\t' ? "tsv" : "csv", "NATIVE_DELIMITED", chars, findings);
    }

    /** Excel in, Excel out: .xlsx, .xlsm, .xltx, .xltm and .xls are rebuilt as a masked .xlsx workbook. */
    private Processed processExcel(UnstructuredJobEntity job, List<Rule> rules, MaskingEngine engine,
                                   Map<String, Long> findings) throws Exception {
        update(job, "RUNNING", "EXTRACT", 28, "Reading workbook sheets, cells, notes and links");
        ExcelWorkbookMasker masker = new ExcelWorkbookMasker(
                (text, selector) -> maskText(text, selector, rules, engine, findings).text(), maxExtractedChars,
                rows -> {
                    if (rows % 200 == 0) checkCanceled(job.getId());
                    if (rows % 5000 == 0) update(job, "RUNNING", "MASK", Math.min(80, 35 + (int) Math.log10(rows + 1) * 10),
                            "Masked " + rows + " workbook rows");
                });
        ExcelWorkbookMasker.Result result;
        try (InputStream in = source(job)) { result = masker.mask(in); }
        return new Processed(result.bytes(), "xlsx", "NATIVE_XLSX", result.charsProcessed(), findings, result.note());
    }

    private Processed processXml(UnstructuredJobEntity job, List<Rule> rules, MaskingEngine engine, Map<String, Long> findings) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance(); f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false); f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        org.w3c.dom.Document doc; try (InputStream in = source(job)) { doc = f.newDocumentBuilder().parse(in); }
        long[] chars = {0}; maskXmlNode(doc.getDocumentElement(), "$", rules, engine, findings, chars);
        ByteArrayOutputStream out = new ByteArrayOutputStream(); TransformerFactory tf = TransformerFactory.newInstance();
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        var transformer = tf.newTransformer(); transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        transformer.transform(new DOMSource(doc), new StreamResult(out));
        return new Processed(out.toByteArray(), "xml", "NATIVE_XML", chars[0], findings);
    }

    private Processed processHtml(UnstructuredJobEntity job, List<Rule> rules, MaskingEngine engine, Map<String, Long> findings) throws Exception {
        String html; try (InputStream in = source(job)) { html = readBounded(in); }
        Document doc = Jsoup.parse(html); long[] chars = {0};
        for (org.jsoup.nodes.Element element : doc.getAllElements()) {
            String tag = element.normalName();
            for (org.jsoup.nodes.Attribute attribute : element.attributes()) {
                String value = attribute.getValue(); chars[0] += value.length();
                attribute.setValue(maskText(value, tag + "@" + attribute.getKey(), rules, engine, findings).text());
            }
            for (TextNode node : element.textNodes()) {
                String value = node.getWholeText(); chars[0] += value.length();
                node.text(maskText(value, tag, rules, engine, findings).text());
            }
            for (org.jsoup.nodes.DataNode node : element.dataNodes()) {
                String value = node.getWholeData(); chars[0] += value.length();
                node.setWholeData(maskText(value, tag, rules, engine, findings).text());
            }
        }
        return new Processed(doc.outerHtml().getBytes(StandardCharsets.UTF_8), "html", "NATIVE_HTML", chars[0], findings);
    }

    private void maskJson(JsonNode node, String path, List<Rule> rules, MaskingEngine engine, Map<String, Long> findings, long[] chars) {
        if (node == null) return;
        if (node.isObject()) {
            Map<String, String> originalRow = new LinkedHashMap<>();
            node.fields().forEachRemaining(e -> { if (e.getValue().isValueNode() && !e.getValue().isNull())
                putContext(originalRow, e.getKey(), e.getValue().asText()); });
            Map<String, String> selectors = new LinkedHashMap<>();
            node.fields().forEachRemaining(e -> { if (e.getValue().isTextual() || e.getValue().isNumber())
                selectors.put(e.getKey().toLowerCase(Locale.ROOT), path + "." + e.getKey()); });
            Map<String, String> maskedRow = maskRecord(originalRow, selectors, rules, engine, findings);
            node.fields().forEachRemaining(e -> {
            JsonNode value = e.getValue(); String child = path + "." + e.getKey();
            if (value.isTextual() || value.isNumber()) {
                chars[0] += value.asText().length();
                ((com.fasterxml.jackson.databind.node.ObjectNode) node).set(e.getKey(), jsonScalarResult(value, child, maskedRow.get(e.getKey().toLowerCase(Locale.ROOT))));
            }
            else maskJson(value, child, rules, engine, findings, chars);
            });
        }
        else if (node.isArray()) for (int i = 0; i < node.size(); i++) {
            JsonNode value = node.get(i); if (value.isTextual() || value.isNumber()) {
                chars[0] += value.asText().length();
                ((com.fasterxml.jackson.databind.node.ArrayNode) node).set(i, maskJsonScalar(value, path + "[]", rules, engine, findings));
            }
            else maskJson(value, path + "[]", rules, engine, findings, chars);
        }
    }

    private JsonNode maskJsonScalar(JsonNode value, String path, List<Rule> rules, MaskingEngine engine,
                                    Map<String, Long> findings) {
        return maskJsonScalar(value, path, rules, engine, findings, Map.of());
    }

    private JsonNode maskJsonScalar(JsonNode value, String path, List<Rule> rules, MaskingEngine engine,
                                    Map<String, Long> findings, Map<String, String> originalRow) {
        String original = value.asText();
        String masked = maskText(original, path, rules, engine, findings, originalRow).text();
        return jsonScalarResult(value, path, masked);
    }

    private JsonNode jsonScalarResult(JsonNode value, String path, String masked) {
        String original = value.asText();
        if (value.isTextual()) return json.getNodeFactory().textNode(masked);
        if (original.equals(masked)) return value;
        try { return json.getNodeFactory().numberNode(new java.math.BigDecimal(masked)); }
        catch (NumberFormatException invalid) {
            throw ApiException.bad("An approved rule produced non-numeric output for JSON number at " + path);
        }
    }

    private void maskXmlNode(Node node, String path, List<Rule> rules, MaskingEngine engine, Map<String, Long> findings, long[] chars) {
        maskXmlNode(node, path, rules, engine, findings, chars, Map.of());
    }

    private void maskXmlNode(Node node, String path, List<Rule> rules, MaskingEngine engine,
                             Map<String, Long> findings, long[] chars, Map<String, String> originalRow) {
        if (node.getNodeType() == Node.ELEMENT_NODE) {
            Element el = (Element) node; String next = path + "." + el.getTagName();
            Map<String, String> children = new LinkedHashMap<>();
            Map<String, Node> leaves = new LinkedHashMap<>();
            Set<String> ambiguous = new HashSet<>();
            for (Node child = el.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child.getNodeType() != Node.ELEMENT_NODE) continue;
                boolean leaf = true;
                for (Node nested = child.getFirstChild(); nested != null; nested = nested.getNextSibling())
                    if (nested.getNodeType() == Node.ELEMENT_NODE) { leaf = false; break; }
                if (!leaf) continue;
                String key = child.getNodeName().toLowerCase(Locale.ROOT);
                if (children.putIfAbsent(key, child.getTextContent()) != null) ambiguous.add(key);
                leaves.put(key, child);
            }
            // Repeated XML elements are not a unique identity. Never choose one silently.
            ambiguous.forEach(children::remove);
            ambiguous.forEach(leaves::remove);
            Map<String, String> childContext = children.isEmpty() ? Map.of() : children;
            Map<String, String> selectors = new LinkedHashMap<>();
            leaves.forEach((key, leaf) -> selectors.put(key, next + "." + leaf.getNodeName()));
            Map<String, String> maskedChildren = maskRecord(childContext, selectors, rules, engine, findings);
            for (int i = 0; i < el.getAttributes().getLength(); i++) {
                Node attr = el.getAttributes().item(i); String text = attr.getNodeValue(); chars[0] += text.length();
                attr.setNodeValue(maskText(text, next + "@" + attr.getNodeName(), rules, engine, findings, originalRow).text());
            }
            Node child = el.getFirstChild();
            while (child != null) {
                Node nextChild = child.getNextSibling();
                String key = child.getNodeName().toLowerCase(Locale.ROOT);
                if (child.getNodeType() == Node.ELEMENT_NODE && leaves.get(key) == child) {
                    chars[0] += child.getTextContent().length();
                    // Mask the logical scalar once, including adjacent text/CDATA fragments.
                    child.setTextContent(maskedChildren.get(key));
                    for (int i = 0; i < child.getAttributes().getLength(); i++) {
                        Node attr = child.getAttributes().item(i);
                        chars[0] += attr.getNodeValue().length();
                        attr.setNodeValue(maskText(attr.getNodeValue(), selectors.get(key) + "@" + attr.getNodeName(), rules, engine, findings, childContext).text());
                    }
                } else maskXmlNode(child, next, rules, engine, findings, chars,
                        child.getNodeType() == Node.ELEMENT_NODE ? childContext : originalRow);
                child = nextChild;
            }
        } else if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
            String text = node.getNodeValue(); chars[0] += text.length(); node.setNodeValue(maskText(text, path, rules, engine, findings, originalRow).text());
        }
    }

    private final Map<String, Pattern> compiledPatterns = new java.util.concurrent.ConcurrentHashMap<>();

    /** Workbooks and delimited files call maskText per cell; compile each rule pattern once. */
    private Pattern compiled(String pattern) {
        if (compiledPatterns.size() > 2_000) compiledPatterns.clear();
        return compiledPatterns.computeIfAbsent(pattern, p -> Pattern.compile(p, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    private MaskResult maskText(String text, String selector, List<Rule> rules, MaskingEngine engine, Map<String, Long> findings) {
        return maskText(text, selector, rules, engine, findings, Map.of());
    }

    /** Context is a snapshot of original siblings, never values changed by an earlier field rule. */
    private static void putContext(Map<String, String> row, String key, String value) {
        String normalized = key.toLowerCase(Locale.ROOT);
        if (row.containsKey(normalized)) throw ApiException.bad("Ambiguous case-insensitive sibling field: " + key);
        row.put(normalized, value);
    }

    private MaskResult maskText(String text, String selector, List<Rule> rules, MaskingEngine engine,
                                Map<String, Long> findings, Map<String, String> originalRow) {
        return maskText(text, selector, rules, engine, findings, originalRow, Map.of());
    }

    /** One bounded record only. Original identities and already-masked values are separate snapshots. */
    private Map<String, String> maskRecord(Map<String, String> originals, Map<String, String> selectors,
                                          List<Rule> rules, MaskingEngine engine, Map<String, Long> findings) {
        Map<String, String> output = new LinkedHashMap<>(originals), masked = new LinkedHashMap<>();
        List<String> pending = new ArrayList<>(selectors.keySet());
        pending.sort(Comparator.<String>comparingInt(key -> rules.stream()
                .filter(rule -> rule.enabled() && selectorMatches(rule.selector(), selectors.get(key)))
                .mapToInt(rule -> io.forgetdm.core.mask.MaskingSemantics.evaluationPriority(rule.function())).min().orElse(1))
                .thenComparing(Comparator.naturalOrder()));
        Set<String> done = new HashSet<>();
        while (!pending.isEmpty()) {
            String ready = null;
            for (String key : pending) {
                boolean dependenciesReady = true;
                for (Rule rule : rules) {
                    if (!rule.enabled() || !selectorMatches(rule.selector(), selectors.get(key)) || rule.param2() == null) continue;
                    if ("NATIONAL_ID".equalsIgnoreCase(rule.function())) for (String linkedColumn : io.forgetdm.core.synth.IndianIdentifiers.links(rule.param2()).values()) {
                        String dependency = linkedColumn.toLowerCase(Locale.ROOT);
                        if (!selectors.containsKey(dependency)) throw ApiException.bad("Required masked sibling is missing: " + dependency);
                        if (!done.contains(dependency)) dependenciesReady = false;
                    }
                }
                if (dependenciesReady) { ready = key; break; }
            }
            if (ready == null) throw ApiException.bad("Cyclic masked-sibling dependencies in structured record");
            String key = ready, selector = selectors.get(key);
            MaskResult result = maskText(originals.get(key), selector, rules, engine, findings, originals, masked);
            output.put(key, result.text());
            if (result.count() > 0) {
                masked.put(key, result.text());
                for (Rule rule : rules) if (rule.enabled() && selectorMatches(rule.selector(), selector)) {
                    String alias = io.forgetdm.core.mask.MaskingSemantics.contextAlias(rule.function());
                    if (alias != null) masked.put(alias, result.text());
                }
            }
            done.add(key); pending.remove(key);
        }
        return output;
    }

    private MaskResult maskText(String text, String selector, List<Rule> rules, MaskingEngine engine,
                                Map<String, Long> findings, Map<String, String> originalRow, Map<String, String> maskedRow) {
        String current = text == null ? "" : text; long total = 0; long rowIndex = 0;
        for (Rule rule : rules) {
            if (!rule.enabled() || !selectorMatches(rule.selector(), selector)) continue;
            Matcher matcher = compiled(rule.pattern()).matcher(current);
            StringBuffer out = new StringBuffer(); long count = 0;
            while (matcher.find()) {
                int valueGroup = rule.valueGroup();
                String value = matcher.group(valueGroup);
                // Found-by-pattern card numbers must pass Luhn; an approved card column is masked whatever its values.
                if ("CREDIT_CARD".equals(rule.piiType()) && !isColumnRule(rule) && !PiiPatterns.looksLikeCard(value)) continue;
                MaskContext context = new MaskContext(++rowIndex);
                context.row.putAll(originalRow);
                context.masked.putAll(maskedRow);
                // Explicit named captures provide identity context; never infer sibling fields from free text.
                Matcher names = Pattern.compile("\\(\\?<([A-Za-z][A-Za-z0-9]*)>").matcher(rule.pattern());
                while (names.find()) {
                    String name = names.group(1);
                    try {
                        String key = name.toLowerCase(Locale.ROOT), captured = matcher.group(name);
                        if (context.row.containsKey(key) && !java.util.Objects.equals(context.row.get(key), captured))
                            throw ApiException.bad("Identity capture conflicts with original sibling: " + name);
                        context.row.put(key, captured);
                    }
                    catch (IllegalArgumentException invalid) { throw ApiException.bad("Invalid identity capture in file rule"); }
                }
                String salt = "unstructured." + rule.piiType().toLowerCase(Locale.ROOT);
                if (("NATIONAL_ID".equalsIgnoreCase(rule.function()) && rule.param1() != null && rule.param1().startsWith("IN_"))
                        || "LOCALE_IN".equalsIgnoreCase(rule.param2()) || "LOCALE_IN_V2".equalsIgnoreCase(rule.param2()))
                    salt = io.forgetdm.core.mask.MaskingSemantics.canonicalSalt(rule.function(), null);
                if (rule.param2() != null && rule.param2().toUpperCase(Locale.ROOT).startsWith("PERSON_IN_"))
                    salt = io.forgetdm.core.mask.MaskingSemantics.canonicalSalt(rule.function(), null);
                if ("ADDRESS_IN".equalsIgnoreCase(rule.function())) salt = "addr.in";
                if ("ADDRESS_US".equalsIgnoreCase(rule.function()) && rule.param2() != null && rule.param2().toUpperCase(Locale.ROOT).contains("KEY=")) salt = "addr.us";
                String replacement = engine.mask(parseFunction(rule.function()), salt,
                        value, blankToNull(rule.param1()), blankToNull(rule.param2()), context);
                String replacementValue = replacement == null ? "" : replacement;
                if (valueGroup == 0) {
                    matcher.appendReplacement(out, Matcher.quoteReplacement(replacementValue));
                } else {
                    String match = matcher.group();
                    int relativeStart = matcher.start(valueGroup) - matcher.start();
                    int relativeEnd = matcher.end(valueGroup) - matcher.start();
                    String replacedMatch = match.substring(0, relativeStart) + replacementValue + match.substring(relativeEnd);
                    matcher.appendReplacement(out, Matcher.quoteReplacement(replacedMatch));
                }
                count++;
            }
            matcher.appendTail(out); current = out.toString();
            if (count > 0) findings.merge(rule.piiType(), count, Long::sum);
            total += count;
        }
        return new MaskResult(current, total, new LinkedHashMap<>(findings));
    }

    private String extractWithTika(UnstructuredJobEntity job) throws Exception {
        BodyContentHandler handler = new BodyContentHandler(maxExtractedChars);
        Metadata metadata = new Metadata(); metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, job.getOriginalFilename());
        try (InputStream in = source(job)) { new AutoDetectParser().parse(in, handler, metadata, new ParseContext()); }
        catch (org.xml.sax.SAXException e) {
            if (e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("write limit"))
                throw ApiException.bad("Extracted text exceeds the configured safety limit; split the document or raise the reviewed limit");
            throw e;
        }
        return handler.toString();
    }

    private String detectMediaType(UnstructuredJobEntity job) throws Exception {
        // Tika only needs a header sample for type detection. Bounding this read prevents a malformed
        // or very large upload from holding the worker indefinitely at the first progress stage.
        try (InputStream in = source(job)) {
            return tika.detect(in.readNBytes(64 * 1024), job.getOriginalFilename());
        }
    }

    private InputStream source(UnstructuredJobEntity job) { return vault.open(job.getSourceStorageKey(), job.getSourceKeySalt(), job.getSourceIv()); }
    private String readBounded(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n; long total = 0;
        while ((n = in.read(buf)) >= 0) { total += n; if (total > maxExtractedChars * 4L) throw ApiException.bad("Text file exceeds the configured extraction safety limit"); out.write(buf, 0, n); }
        String text = out.toString(StandardCharsets.UTF_8); if (text.length() > maxExtractedChars) throw ApiException.bad("Text exceeds the configured extraction safety limit"); return text;
    }

    private List<Rule> parseRules(String rulesJson) {
        try {
            JsonNode root = json.readTree(rulesJson == null || rulesJson.isBlank() ? "[]" : rulesJson);
            if (!root.isArray()) throw ApiException.bad("rulesJson must be an array");
            List<Rule> out = new ArrayList<>();
            for (JsonNode r : root) out.add(new Rule(r.path("name").asText(r.path("piiType").asText("Rule")),
                    r.path("piiType").asText("CUSTOM").toUpperCase(Locale.ROOT), r.path("pattern").asText(),
                    r.path("function").asText("REDACT").toUpperCase(Locale.ROOT), r.path("param1").asText(""),
                    r.path("param2").asText(""), r.path("selector").asText(""), r.path("enabled").asBoolean(true),
                    Math.max(0, r.path("valueGroup").asInt(0))));
            return out;
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Profile rules are not valid JSON: " + e.getMessage()); }
    }

    private void validateRules(List<Rule> rules) {
        for (Rule rule : rules) {
            if (rule.pattern() == null || rule.pattern().isBlank()) throw ApiException.bad(rule.name() + " needs a regular expression");
            if (rule.pattern().length() > 1000) throw ApiException.bad(rule.name() + " pattern is too long");
            if (rule.pattern().matches(".*(\\+|\\*|\\{[^}]+})\\)[+*].*")) throw ApiException.bad(rule.name() + " contains a nested quantifier that could stall document processing");
            try {
                Pattern pattern = Pattern.compile(rule.pattern());
                if (rule.valueGroup() > pattern.matcher("").groupCount())
                    throw ApiException.bad(rule.name() + " valueGroup " + rule.valueGroup() + " does not exist in its pattern");
            } catch (ApiException e) { throw e; }
            catch (Exception e) { throw ApiException.bad(rule.name() + " has an invalid pattern: " + e.getMessage()); }
            parseFunction(rule.function());
            if (Set.of("ADDRESS_IN", "ADDRESS_US", "NATIONAL_ID", "MIDDLE_NAME").contains(rule.function().toUpperCase(Locale.ROOT)))
                io.forgetdm.core.mask.MaskingRuleValidator.validate(parseFunction(rule.function()), blankToNull(rule.param1()), blankToNull(rule.param2()));
        }
    }

    private String canonicalRules(List<Rule> rules) { try { return json.writeValueAsString(rules); } catch (Exception e) { throw ApiException.bad("Could not save profile rules"); } }

    private synchronized void ensureDefaultProfile() {
        Optional<UnstructuredProfileEntity> baseline = profiles.findByNameIgnoreCase("Enterprise PII baseline");
        if (baseline.isPresent()) {
            UnstructuredProfileEntity profile = baseline.get();
            List<Rule> existing = parseRules(profile.getRulesJson());
            Set<String> names = new HashSet<>(); existing.forEach(rule -> names.add(rule.name()));
            List<Rule> additions = defaultRules().stream().filter(rule -> !names.contains(rule.name())).toList();
            if (!additions.isEmpty() && "system".equalsIgnoreCase(profile.getCreatedBy())) {
                List<Rule> upgraded = new ArrayList<>(existing); upgraded.addAll(additions);
                profile.setRulesJson(canonicalRules(upgraded)); profile.setVersionNo(profile.getVersionNo() + 1);
                profile.setUpdatedAt(Instant.now()); profiles.save(profile);
            }
            return;
        }
        if (profiles.count() > 0) return;
        UnstructuredProfileEntity profile = new UnstructuredProfileEntity(); profile.setName("Enterprise PII baseline");
        profile.setDescription("Format-aware deterministic masking for common personal, payment, banking, and network identifiers.");
        profile.setStatus("ACTIVE"); profile.setCreatedBy("system"); profile.setRulesJson(canonicalRules(defaultRules()));
        profile.setOwnerUsername("system"); profile.setVisibility(OwnershipGuard.SHARED); profiles.save(profile);
    }

    /** The "Enterprise PII baseline" text rules, also used for free-text columns in file discovery. */
    static List<Rule> baselineRules() { return defaultRules(); }

    private static List<Rule> defaultRules() {
        return List.of(
                new Rule("Contextual full name", "FULL_NAME", "(?:(?:my\\s+)?name\\s*(?:is|[:=])\\s*|(?:customer|client|patient)\\s+)([\\p{L}][\\p{L}'-]{1,49}(?:\\s+(?!my\\b|ssn\\b|social\\b|phone\\b|email\\b|card\\b|account\\b|dob\\b|address\\b)[\\p{L}][\\p{L}'-]{1,49}){0,3})(?=\\s*(?:[,;:]|\\bmy\\b|\\b(?:ssn|social|phone|email|card|account|dob|address)\\b|$))", "FULL_NAME", "", "", "", true, 1),
                new Rule("Compact SSN after label", "SSN", "(?:ssn|social\\s+security(?:\\s+number)?)\\s*(?:is|[:=#-])?\\s*(\\d{9})(?!\\d)", "SSN", "", "", "", true, 1),
                new Rule("Compact SSN before label", "SSN", "(?<!\\d)(\\d{9})\\s*(?:is\\s+)?(?:my\\s+)?(?:ssn|social\\s+security(?:\\s+number)?)", "SSN", "", "", "", true, 1),
                new Rule("Email address", "EMAIL", "(?<![A-Z0-9._%+-])[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}(?![A-Z0-9])", "EMAIL", "", "", "", true, 0),
                new Rule("US Social Security number", "SSN", "(?<!\\d)\\d{3}-\\d{2}-\\d{4}(?!\\d)", "SSN", "", "", "", true, 0),
                new Rule("Payment card", "CREDIT_CARD", "(?<!\\d)(?:\\d[ -]?){12,19}(?!\\d)", "CREDIT_CARD", "", "", "", true, 0),
                new Rule("IBAN", "IBAN", "(?<![A-Z0-9])[A-Z]{2}\\d{2}[A-Z0-9]{10,30}(?![A-Z0-9])", "IBAN", "", "", "", true, 0),
                new Rule("IPv4 address", "IP_ADDRESS", "(?<!\\d)(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}(?!\\d)", "IP_ADDRESS", "", "", "", true, 0),
                new Rule("MAC address", "MAC_ADDRESS", "(?<![0-9A-F])(?:[0-9A-F]{2}[:-]){5}[0-9A-F]{2}(?![0-9A-F])", "MAC_ADDRESS", "", "", "", true, 0),
                new Rule("Phone number", "PHONE", "(?<!\\w)(?:\\+?1[ .-]?)?\\(?[2-9]\\d{2}\\)?[ .-]?[2-9]\\d{2}[ .-]?\\d{4}(?!\\w)", "PHONE", "", "", "", true, 0)
        );
    }

    @EventListener(ApplicationReadyEvent.class)
    public void failOrphanedJobsAfterRestart() {
        for (UnstructuredJobEntity job : jobs.findByStatusIn(Set.of("QUEUED", "RUNNING"))) {
            failJob(job.getId(), new IllegalStateException("The masking worker was interrupted by an application restart"),
                    "Previous masking worker was interrupted; rerun the file to create a new governed output");
        }
    }

    private void update(UnstructuredJobEntity job, String status, String stage, int progress, String message) {
        UnstructuredJobEntity current = findJob(job.getId()); current.setStatus(status); current.setStage(stage);
        current.setProgress(progress); current.setMessage(message); if (current.getStartedAt() == null) current.setStartedAt(Instant.now()); jobs.save(current);
    }
    private void checkCanceled(Long id) { if (findJob(id).isCancelRequested()) throw new Canceled(); }
    private void clearSource(UnstructuredJobEntity job) { job.setSourceStorageKey(null); job.setSourceKeySalt(null); job.setSourceIv(null); jobs.save(job); }

    @Scheduled(cron = "0 17 * * * *")
    public void purgeExpiredOutputs() {
        Instant cutoff = Instant.now().minus(Math.max(1, retentionHours), ChronoUnit.HOURS);
        for (UnstructuredJobEntity job : jobs.findByFinishedAtBefore(cutoff)) if (job.getOutputStorageKey() != null) {
            vault.delete(job.getOutputStorageKey()); job.setOutputStorageKey(null); job.setOutputKeySalt(null); job.setOutputIv(null);
            job.setMessage("Masked output expired under the configured retention policy; audit evidence remains"); jobs.save(job);
        }
    }

    public Map<String, Object> capabilities() {
        return Map.of(
                "nativePreserving", List.of("TXT", "LOG", "CSV", "TSV", "JSON", "XML", "HTML",
                        "Excel XLSX/XLSM/XLS (masked .xlsx: cells, formulas, formatting, notes, links)"),
                "safeTextRebuild", List.of("PDF", "DOC/DOCX", "PPT/PPTX", "RTF", "EPUB", "email", "archives and other Tika-readable documents"),
                "blockedWithoutExtractor", List.of("image-only documents without approved OCR", "encrypted/password-protected documents", "audio/video without approved transcription"),
                "guarantee", "Unsupported content fails closed. ForgeTDM never labels an unchanged binary as masked.");
    }

    /**
     * Blank applies everywhere. "=Customers.ssn" (or "=ssn" for CSV) matches that column exactly; this is how
     * approved column rules from file discovery are stored. Anything else is a case-insensitive substring.
     */
    static boolean selectorMatches(String configured, String actual) {
        if (configured == null || configured.isBlank()) return true;
        if (actual == null) return false;
        if (configured.startsWith("=")) return actual.trim().equalsIgnoreCase(configured.substring(1).trim());
        return actual.toLowerCase(Locale.ROOT).contains(configured.toLowerCase(Locale.ROOT));
    }
    static boolean isColumnRule(Rule rule) { return rule.selector() != null && rule.selector().startsWith("="); }
    private static MaskFunction parseFunction(String value) { try { return MaskFunction.valueOf(value.toUpperCase(Locale.ROOT)); } catch (Exception e) { throw ApiException.bad("Unknown masking function: " + value); } }
    private static String normalizeStatus(String value) { String s = value == null ? "DRAFT" : value.toUpperCase(Locale.ROOT); if (!Set.of("DRAFT", "ACTIVE", "RETIRED").contains(s)) throw ApiException.bad("Profile status must be DRAFT, ACTIVE, or RETIRED"); return s; }
    private static String normalizeVisibility(String value) {
        String visibility = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!Set.of(OwnershipGuard.PRIVATE, OwnershipGuard.GROUP, OwnershipGuard.SHARED).contains(visibility))
            throw ApiException.bad("Visibility must be PRIVATE, GROUP, or SHARED");
        return visibility;
    }
    private static boolean isJson(String media, String name) { return media.contains("json") || name.endsWith(".json"); }
    private static boolean isCsv(String media, String name) { return media.contains("csv") || media.contains("tab-separated") || name.endsWith(".csv") || name.endsWith(".tsv"); }
    /**
     * Plain XML documents only. Office Open XML files (xlsx, docx, pptx) are zip packages whose media type
     * merely contains "xml" (application/vnd.openxmlformats-...); parsing them as XML failed with
     * "Content is not allowed in prolog". They go to text extraction instead.
     */
    static boolean isXml(String media, String name) {
        if (name != null && name.endsWith(".xml")) return true;
        String type = media == null ? "" : media.toLowerCase(Locale.ROOT);
        int parameters = type.indexOf(';');
        if (parameters >= 0) type = type.substring(0, parameters).trim();
        return type.equals("application/xml") || type.equals("text/xml")
                || (type.endsWith("+xml") && !type.contains("html"));
    }
    private static boolean isHtml(String media, String name) { return media.contains("html") || name.endsWith(".html") || name.endsWith(".htm"); }
    private static String extension(String name, String fallback) { int dot = name.lastIndexOf('.'); return dot >= 0 && dot + 1 < name.length() ? name.substring(dot + 1).replaceAll("[^a-z0-9]", "") : fallback; }
    private static String maskedName(String original, String extension) { String base = original.replaceAll("(?i)\\.[a-z0-9]{1,8}$", "").replaceAll("[^A-Za-z0-9._-]", "_"); return base + ".masked." + extension; }
    private static String contentType(String name) { String n = name == null ? "" : name.toLowerCase(Locale.ROOT); if (n.endsWith(".json")) return "application/json"; if (n.endsWith(".xml")) return "application/xml"; if (n.endsWith(".html")) return "text/html"; if (n.endsWith(".csv")) return "text/csv"; if (n.endsWith(".tsv")) return "text/tab-separated-values"; if (n.endsWith(".xlsx")) return ExcelWorkbookMasker.XLSX; return "text/plain"; }
    private static String safeFilename(String filename) { String s = filename == null ? "document" : filename.replace('\\', '/'); s = s.substring(s.lastIndexOf('/') + 1).replaceAll("[\\r\\n\\t]", "_"); return s.isBlank() ? "document" : s.substring(0, Math.min(500, s.length())); }
    private static String blankToNull(String v) { return v == null || v.isBlank() ? null : v; }
    private static String safeError(Throwable e) { String s = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); return s.length() > 4000 ? s.substring(0, 4000) : s; }
    private static String actor() { return AccessContext.current().map(p -> p.username()).orElse("system"); }

    private UnstructuredProfileEntity findProfile(Long id) {
        return profiles.findById(id)
                .orElseThrow(() -> ApiException.notFound("Unstructured masking profile " + id + " not found"));
    }

    private UnstructuredJobEntity findJob(Long id) {
        return jobs.findById(id)
                .orElseThrow(() -> ApiException.notFound("Unstructured masking job " + id + " not found"));
    }

    private void stampProfileOwnership(UnstructuredProfileEntity profile, String requestedVisibility) {
        profile.setOwnerUserId(ownership.defaultOwnerUserId());
        profile.setOwnerUsername(ownership.defaultOwnerUsername());
        profile.setOwnerGroupId(ownership.defaultOwnerGroupId());
        profile.setVisibility(requestedVisibility == null || requestedVisibility.isBlank()
                ? ownership.defaultVisibility() : normalizeVisibility(requestedVisibility));
    }

    private void stampJobOwnership(UnstructuredJobEntity job) {
        job.setOwnerUserId(ownership.defaultOwnerUserId());
        job.setOwnerUsername(ownership.defaultOwnerUsername());
        job.setOwnerGroupId(ownership.defaultOwnerGroupId());
        job.setVisibility(ownership.defaultVisibility());
    }

    public record Rule(String name, String piiType, String pattern, String function, String param1, String param2,
                       String selector, boolean enabled, int valueGroup) {}
    private record MaskResult(String text, long count, Map<String, Long> findings) {}
    private record Processed(byte[] bytes, String extension, String strategy, long charsProcessed, Map<String, Long> findings,
                             String note) {
        Processed(byte[] bytes, String extension, String strategy, long charsProcessed, Map<String, Long> findings) {
            this(bytes, extension, strategy, charsProcessed, findings, null);
        }
    }
    private static final class Canceled extends RuntimeException {}
}
