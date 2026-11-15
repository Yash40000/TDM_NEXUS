package io.forgetdm.unstructured;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.util.PiiPatterns;
import io.forgetdm.discovery.DiscoveryService;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discovery for supported uploaded files, so a file is reviewed like a table: columns or paths are
 * classified with the table discovery rules, the analyst approves columns and their masking
 * functions, and the approval is saved as a masking profile whose rules apply to exactly those
 * columns. Files are read for sampling only and are not stored.
 */
@Service
public class FileColumnDiscoveryService {

    /** Function value meaning "apply the baseline text rules inside this column" (free-text columns). */
    public static final String TEXT_RULES = "TEXT_RULES";
    /** Whole cell value, keeping surrounding whitespace. */
    static final String WHOLE_VALUE = "(?s)\\S(?:.*\\S)?";
    private static final double FREE_TEXT_SHARE = 0.2;
    private static final int MAX_PATHS = 500;
    private static final int MAX_HTML_SCAN_BYTES = 8 * 1024 * 1024;
    private static final int MAX_EXTRACTED_SAMPLE_CHARS = 250_000;

    @FunctionalInterface
    public interface Classifier {
        List<DiscoveryService.FileColumnSuggestion> classify(List<DiscoveryService.FileColumnSample> columns);
    }

    public record ScannedColumn(int index, String name, String selector, String piiType, Double confidence,
                                String function, String param1, String param2, String sample, List<String> textFindings) {}
    public record ScannedSheet(String name, boolean hidden, int sampledRows, List<ScannedColumn> columns) {}
    public record ScanResult(String fileName, String format, String mediaType, int sampleRowLimit, List<ScannedSheet> sheets) {}

    public record ApprovedColumn(String selector, String piiType, String function, String param1, String param2) {}
    public record ApprovalRequest(String name, String description, String visibility, List<ApprovedColumn> columns) {}

    private final Classifier classifier;
    private final UnstructuredMaskingService masking;
    private final AuditService audit;
    private final ObjectMapper json;
    private final int sampleRows;
    private final long maxUploadBytes;
    private final Tika tika = new Tika();

    @Autowired
    public FileColumnDiscoveryService(DiscoveryService discovery, UnstructuredMaskingService masking, AuditService audit,
                                      ObjectMapper json, ForgeProps props,
                                      @Value("${forgetdm.file-vault.max-upload-bytes:104857600}") long maxUploadBytes) {
        this(discovery::classifyFileColumns, masking, audit, json, props.getDiscovery().getSampleRows(), maxUploadBytes);
    }

    FileColumnDiscoveryService(Classifier classifier, UnstructuredMaskingService masking, AuditService audit,
                               ObjectMapper json, int sampleRows, long maxUploadBytes) {
        this.classifier = classifier;
        this.masking = masking;
        this.audit = audit;
        this.json = json;
        this.sampleRows = Math.max(1, sampleRows);
        this.maxUploadBytes = maxUploadBytes;
    }

    public ScanResult scan(MultipartFile file) {
        if (file == null || file.isEmpty()) throw ApiException.bad("Choose a non-empty file");
        if (file.getSize() > maxUploadBytes) throw ApiException.bad("File exceeds the managed upload limit of " + maxUploadBytes + " bytes");
        String fileName = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank() ? "file" : file.getOriginalFilename();
        String lower = fileName.toLowerCase(Locale.ROOT);
        try {
            String mediaType;
            try (InputStream in = file.getInputStream()) { mediaType = tika.detect(in.readNBytes(64 * 1024), fileName); }
            String format;
            List<ScannedSheet> sheets;
            if (ExcelWorkbookMasker.isExcel(mediaType)) {
                format = "EXCEL";
                List<ExcelWorkbookMasker.SheetSample> samples;
                try (InputStream in = file.getInputStream()) { samples = ExcelWorkbookMasker.sample(in, sampleRows); }
                sheets = new ArrayList<>();
                for (ExcelWorkbookMasker.SheetSample sheet : samples) {
                    sheets.add(new ScannedSheet(sheet.name(), sheet.hidden(), sheet.sampledRows(), classify(sheet.columns())));
                }
            } else if (mediaType.contains("csv") || mediaType.contains("tab-separated") || lower.endsWith(".csv") || lower.endsWith(".tsv")) {
                format = lower.endsWith(".tsv") ? "TSV" : "CSV";
                sheets = List.of(scanDelimited(file, lower.endsWith(".tsv") ? '\t' : ','));
            } else if (mediaType.contains("json") || lower.endsWith(".json")) {
                format = "JSON"; sheets = List.of(scanJson(file));
            } else if (UnstructuredMaskingService.isXml(mediaType, lower)) {
                format = "XML"; sheets = List.of(scanXml(file));
            } else if (mediaType.contains("html") || lower.endsWith(".html") || lower.endsWith(".htm")) {
                format = "HTML"; sheets = List.of(scanHtml(file));
            } else if (mediaType.startsWith("text/") || lower.endsWith(".txt") || lower.endsWith(".log")) {
                format = "TEXT"; sheets = List.of(scanExtracted(file, "Text content", false));
            } else if (mediaType.startsWith("image/") || mediaType.startsWith("audio/") || mediaType.startsWith("video/")) {
                throw ApiException.bad("Image, audio and video discovery require an approved OCR or transcription adapter");
            } else {
                format = "DOCUMENT"; sheets = List.of(scanExtracted(file, "Extracted document text", true));
            }
            long columns = sheets.stream().mapToLong(sheet -> sheet.columns().size()).sum();
            long suggested = sheets.stream().flatMap(sheet -> sheet.columns().stream()).filter(c -> c.piiType() != null).count();
            audit.record(null, "UNSTRUCTURED_FILE_COLUMNS_DISCOVERED", "MASKING", "UNSTRUCTURED_FILE", null,
                    fileName.length() > 200 ? fileName.substring(0, 200) : fileName, "SUCCESS",
                    "format=" + format + " sheets=" + sheets.size() + " columns=" + columns + " suggested=" + suggested, null);
            return new ScanResult(fileName, format, mediaType, sampleRows, sheets);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.bad("The file could not be read for field discovery: " + e.getMessage());
        }
    }

    private ScannedSheet scanDelimited(MultipartFile file, char delimiter) throws IOException {
        // Same parser settings as the masking job, so selectors are the exact header text the job sees.
        CSVFormat format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).setHeader().setSkipHeaderRecord(true).get();
        TreeMap<Integer, List<String>> values = new TreeMap<>();
        List<String> headers;
        int sampled = 0;
        try (InputStream in = file.getInputStream(); Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8);
             CSVParser parser = format.parse(reader)) {
            headers = parser.getHeaderNames();
            for (int i = 0; i < headers.size(); i++) values.put(i, new ArrayList<>());
            for (CSVRecord record : parser) {
                if (sampled >= sampleRows) break;
                sampled++;
                for (int i = 0; i < record.size(); i++) {
                    String value = record.get(i);
                    if (value != null && !value.isBlank()) values.computeIfAbsent(i, k -> new ArrayList<>()).add(value);
                }
            }
        }
        List<ExcelWorkbookMasker.ColumnSample> columns = new ArrayList<>();
        for (Map.Entry<Integer, List<String>> column : values.entrySet()) {
            int index = column.getKey();
            String name = index < headers.size() && !headers.get(index).isBlank() ? headers.get(index) : "column_" + (index + 1);
            columns.add(new ExcelWorkbookMasker.ColumnSample(index, name, name, column.getValue()));
        }
        return new ScannedSheet("", false, sampled, classify(columns));
    }

    private ScannedSheet scanJson(MultipartFile file) throws IOException {
        Map<String, List<String>> values = new LinkedHashMap<>();
        try (InputStream in = file.getInputStream(); JsonParser parser = json.getFactory().createParser(in)) {
            if (parser.nextToken() == null) throw ApiException.bad("JSON file is empty");
            walkJson(parser, "$", values);
            if (parser.nextToken() != null) throw ApiException.bad("JSON contains more than one root value");
        }
        return new ScannedSheet("JSON paths", false, sampleRows, classifyPaths(values));
    }

    private void walkJson(JsonParser parser, String path, Map<String, List<String>> values) throws IOException {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.START_OBJECT) {
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw ApiException.bad("Invalid JSON object");
                String field = parser.currentName();
                if (parser.nextToken() == null) throw ApiException.bad("Incomplete JSON value");
                walkJson(parser, path + "." + field, values);
            }
        } else if (token == JsonToken.START_ARRAY) {
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() == null) throw ApiException.bad("Incomplete JSON array");
                walkJson(parser, path + "[]", values);
            }
        } else if (token == JsonToken.VALUE_STRING || token.isNumeric()) {
            addSample(values, path, parser.getText());
        }
    }

    private ScannedSheet scanXml(MultipartFile file) throws Exception {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        factory.setXMLResolver((publicId, systemId, baseUri, namespace) -> {
            throw new javax.xml.stream.XMLStreamException("External XML entities are disabled");
        });
        Map<String, List<String>> values = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        try (InputStream in = file.getInputStream()) {
            XMLStreamReader reader = factory.createXMLStreamReader(in);
            try {
                while (reader.hasNext()) {
                    int event = reader.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        names.add(qualified(reader.getPrefix(), reader.getLocalName()));
                        String path = "$" + names.stream().map(name -> "." + name).collect(java.util.stream.Collectors.joining());
                        for (int i = 0; i < reader.getAttributeCount(); i++)
                            addSample(values, path + "@" + qualified(reader.getAttributePrefix(i), reader.getAttributeLocalName(i)),
                                    reader.getAttributeValue(i));
                    } else if ((event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)
                            && !reader.isWhiteSpace() && !names.isEmpty()) {
                        String path = "$" + names.stream().map(name -> "." + name).collect(java.util.stream.Collectors.joining());
                        addSample(values, path, reader.getText());
                    } else if (event == XMLStreamConstants.END_ELEMENT && !names.isEmpty()) names.remove(names.size() - 1);
                }
            } finally { reader.close(); }
        }
        return new ScannedSheet("XML paths", false, sampleRows, classifyPaths(values));
    }

    private ScannedSheet scanHtml(MultipartFile file) throws IOException {
        if (file.getSize() > MAX_HTML_SCAN_BYTES)
            throw ApiException.bad("HTML discovery is limited to 8 MB. Split the file before approving path rules");
        Map<String, List<String>> values = new LinkedHashMap<>();
        Document doc;
        try (InputStream in = file.getInputStream()) { doc = Jsoup.parse(in, "UTF-8", ""); }
        for (Element element : doc.getAllElements()) {
            String tag = element.normalName();
            for (org.jsoup.nodes.Attribute attribute : element.attributes())
                addSample(values, tag + "@" + attribute.getKey(), attribute.getValue());
            for (TextNode text : element.textNodes()) addSample(values, tag, text.getWholeText());
            for (org.jsoup.nodes.DataNode data : element.dataNodes()) addSample(values, tag, data.getWholeData());
        }
        return new ScannedSheet("HTML elements", false, sampleRows, classifyPaths(values));
    }

    private ScannedSheet scanExtracted(MultipartFile file, String name, boolean parseDocument) throws Exception {
        String text;
        if (parseDocument) {
            BodyContentHandler handler = new BodyContentHandler(MAX_EXTRACTED_SAMPLE_CHARS);
            Metadata metadata = new Metadata(); metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, file.getOriginalFilename());
            try (InputStream in = file.getInputStream()) {
                new AutoDetectParser().parse(in, handler, metadata, new ParseContext());
            }
            text = handler.toString();
        } else {
            try (InputStream in = file.getInputStream()) {
                byte[] bytes = in.readNBytes(MAX_EXTRACTED_SAMPLE_CHARS * 4 + 1);
                if (bytes.length > MAX_EXTRACTED_SAMPLE_CHARS * 4)
                    throw ApiException.bad("Text discovery exceeds the safety limit; split the file for review");
                text = new String(bytes, StandardCharsets.UTF_8);
            }
        }
        if (text.isBlank()) throw ApiException.bad("No text could be extracted for discovery. Image-only files need approved OCR");
        if (text.length() > MAX_EXTRACTED_SAMPLE_CHARS)
            throw ApiException.bad("Extracted text exceeds the discovery safety limit; split the document for review");
        return new ScannedSheet(name, false, 1, classifyPaths(Map.of("$", List.of(text))));
    }

    private void addSample(Map<String, List<String>> values, String path, String value) {
        if (value == null || value.isBlank()) return;
        List<String> samples = values.get(path);
        if (samples == null) {
            if (values.size() >= MAX_PATHS) throw ApiException.bad("File has more than 500 distinct paths; split it before approving rules");
            samples = new ArrayList<>(); values.put(path, samples);
        }
        if (samples.size() < sampleRows) samples.add(value.length() > 1000 ? value.substring(0, 1000) : value);
    }

    private List<ScannedColumn> classifyPaths(Map<String, List<String>> values) {
        List<ExcelWorkbookMasker.ColumnSample> columns = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : values.entrySet()) {
            String path = entry.getKey();
            String name = path.equals("$") ? "Document text" : path.substring(Math.max(path.lastIndexOf('.'), path.lastIndexOf('@')) + 1);
            columns.add(new ExcelWorkbookMasker.ColumnSample(columns.size(), name, path, entry.getValue()));
        }
        return classify(columns);
    }

    private static String qualified(String prefix, String local) { return prefix == null || prefix.isEmpty() ? local : prefix + ":" + local; }

    private List<ScannedColumn> classify(List<ExcelWorkbookMasker.ColumnSample> columns) {
        List<DiscoveryService.FileColumnSample> samples = columns.stream()
                .map(c -> new DiscoveryService.FileColumnSample(c.name(), c.values())).toList();
        List<DiscoveryService.FileColumnSuggestion> suggestions = samples.isEmpty() ? List.of() : classifier.classify(samples);
        List<ScannedColumn> out = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            ExcelWorkbookMasker.ColumnSample column = columns.get(i);
            DiscoveryService.FileColumnSuggestion suggestion = i < suggestions.size() ? suggestions.get(i) : null;
            if (suggestion != null) {
                out.add(new ScannedColumn(column.index(), column.name(), column.selector(), suggestion.piiType(),
                        suggestion.confidence(), suggestion.function(), suggestion.param1(), suggestion.param2(),
                        suggestion.sample(), List.of()));
                continue;
            }
            TextFindings text = textFindings(column.values());
            if (text.share() >= FREE_TEXT_SHARE) {
                out.add(new ScannedColumn(column.index(), column.name(), column.selector(), "FREE_TEXT",
                        Math.round(text.share() * 100.0) / 100.0, TEXT_RULES, null, null, null, text.types()));
            } else {
                out.add(new ScannedColumn(column.index(), column.name(), column.selector(), null, null, null, null, null,
                        null, text.types()));
            }
        }
        return out;
    }

    private record TextFindings(double share, List<String> types) {}

    /** Share of sampled values in which the baseline text rules find something, and what they find. */
    static TextFindings textFindings(List<String> values) {
        if (values.isEmpty()) return new TextFindings(0, List.of());
        Set<String> types = new TreeSet<>();
        int withFinding = 0;
        List<UnstructuredMaskingService.Rule> rules = UnstructuredMaskingService.baselineRules();
        for (String value : values) {
            boolean found = false;
            for (UnstructuredMaskingService.Rule rule : rules) {
                Matcher matcher = Pattern.compile(rule.pattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(value);
                while (matcher.find()) {
                    String match = matcher.group(rule.valueGroup());
                    if ("CREDIT_CARD".equals(rule.piiType()) && !PiiPatterns.looksLikeCard(match)) continue;
                    types.add(rule.piiType());
                    found = true;
                    break;
                }
            }
            if (found) withFinding++;
        }
        return new TextFindings(withFinding / (double) values.size(), List.copyOf(types));
    }

    /**
     * Saves approved columns as an active masking profile. Each approved column gets one rule that
     * masks the whole cell with the chosen function; a free-text column gets the baseline text rules.
     * Every rule is limited to its exact column ("=Sheet.column", or "=column" for CSV), so columns that
     * were not approved are left unchanged, as for a table.
     */
    public UnstructuredProfileEntity saveApproved(ApprovalRequest request) {
        if (request == null || request.columns() == null || request.columns().isEmpty()) {
            throw ApiException.bad("Approve at least one column");
        }
        List<UnstructuredMaskingService.Rule> rules = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ApprovedColumn column : request.columns()) {
            String selector = column.selector() == null ? "" : column.selector().trim();
            if (selector.isEmpty()) throw ApiException.bad("Each approved column needs its column selector");
            if (!seen.add(selector.toLowerCase(Locale.ROOT))) throw ApiException.bad("Column " + selector + " is approved twice");
            String function = column.function() == null ? "" : column.function().trim().toUpperCase(Locale.ROOT);
            if (function.isEmpty()) throw ApiException.bad("Choose a masking function for " + selector);
            if (TEXT_RULES.equals(function)) {
                for (UnstructuredMaskingService.Rule base : UnstructuredMaskingService.baselineRules()) {
                    rules.add(new UnstructuredMaskingService.Rule(selector + " · " + base.name(), base.piiType(), base.pattern(),
                            base.function(), base.param1(), base.param2(), "=" + selector, true, base.valueGroup()));
                }
            } else {
                String piiType = column.piiType() == null || column.piiType().isBlank()
                        ? "CUSTOM" : column.piiType().trim().toUpperCase(Locale.ROOT);
                rules.add(new UnstructuredMaskingService.Rule(selector, piiType, WHOLE_VALUE, function,
                        column.param1() == null ? "" : column.param1(), column.param2() == null ? "" : column.param2(),
                        "=" + selector, true, 0));
            }
        }
        UnstructuredProfileEntity profile = new UnstructuredProfileEntity();
        profile.setName(request.name() == null || request.name().isBlank() ? "Approved file columns" : request.name().trim());
        profile.setDescription(request.description() == null || request.description().isBlank()
                ? "Approved columns from file discovery; columns that were not approved are left unchanged."
                : request.description());
        profile.setStatus("ACTIVE");
        profile.setVisibility(request.visibility());
        try {
            profile.setRulesJson(json.writeValueAsString(rules));
        } catch (Exception e) {
            throw ApiException.bad("Could not save the approved column rules");
        }
        return masking.saveProfile(profile);
    }
}
