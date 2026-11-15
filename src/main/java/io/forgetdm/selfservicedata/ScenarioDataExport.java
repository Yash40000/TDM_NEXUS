package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Formats a previously recorded synthetic run. This never runs generation or delivery again. */
final class ScenarioDataExport {
    private ScenarioDataExport() {}

    static byte[] render(JsonNode receipt, String format) {
        JsonNode data = receipt.path("data");
        if (!data.isArray()) throw new IllegalArgumentException("Run has no tabular output");
        return switch (format) {
            case "json" -> data.toPrettyString().getBytes(StandardCharsets.UTF_8);
            case "csv" -> csv(data);
            case "xlsx" -> xlsx(data);
            default -> throw new IllegalArgumentException("Choose JSON, CSV or XLSX");
        };
    }

    private static List<Map<String, JsonNode>> rows(JsonNode data) {
        List<Map<String, JsonNode>> rows = new ArrayList<>();
        for (JsonNode item : data) {
            Map<String, JsonNode> row = new LinkedHashMap<>();
            flatten("", item, row);
            rows.add(row);
        }
        return rows;
    }

    private static void flatten(String prefix, JsonNode node, Map<String, JsonNode> row) {
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> flatten(prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey(), field.getValue(), row));
        } else {
            // Arrays remain JSON in one cell so repeated items cannot silently shift columns.
            row.put(prefix.isEmpty() ? "value" : prefix, node);
        }
    }

    private static List<String> headers(List<Map<String, JsonNode>> rows) {
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (Map<String, JsonNode> row : rows) row.keySet().forEach(key -> seen.put(key, true));
        return new ArrayList<>(seen.keySet());
    }

    private static String display(JsonNode value) {
        if (value == null || value.isNull()) return "";
        return value.isContainerNode() ? value.toString() : value.asText();
    }

    private static String safeText(String value) {
        if (value.isEmpty()) return value;
        char first = value.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r' || first == '\n'
                ? "'" + value : value;
    }

    private static String csvCell(String value) {
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private static byte[] csv(JsonNode data) {
        List<Map<String, JsonNode>> rows = rows(data);
        List<String> headers = headers(rows);
        StringBuilder out = new StringBuilder();
        out.append(String.join(",", headers.stream().map(ScenarioDataExport::csvCell).toList())).append("\r\n");
        for (Map<String, JsonNode> row : rows) {
            for (int i = 0; i < headers.size(); i++) {
                if (i > 0) out.append(',');
                JsonNode value = row.get(headers.get(i));
                out.append(csvCell(value != null && value.isTextual() ? safeText(display(value)) : display(value)));
            }
            out.append("\r\n");
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] xlsx(JsonNode data) {
        List<Map<String, JsonNode>> rows = rows(data);
        List<String> headers = headers(rows);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Generated data");
            Row head = sheet.createRow(0);
            for (int col = 0; col < headers.size(); col++) head.createCell(col).setCellValue(headers.get(col));
            for (int index = 0; index < rows.size(); index++) {
                Row line = sheet.createRow(index + 1);
                Map<String, JsonNode> row = rows.get(index);
                for (int col = 0; col < headers.size(); col++) {
                    JsonNode value = row.get(headers.get(col));
                    Cell cell = line.createCell(col);
                    if (value == null || value.isNull()) continue;
                    // Excel stores only about 15 significant digits. Keep large IDs and precise decimals as text.
                    if (value.isNumber() && value.asText().replace("-", "").replace(".", "").length() <= 15
                            && Double.isFinite(value.asDouble())) cell.setCellValue(value.asDouble());
                    else if (value.isBoolean()) cell.setCellValue(value.asBoolean());
                    else cell.setCellValue(safeText(display(value)));
                }
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to format generated data", e);
        }
    }
}
