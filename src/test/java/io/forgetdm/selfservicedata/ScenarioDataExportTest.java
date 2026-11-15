package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioDataExportTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void exportsNestedRowsAndNeutralizesSpreadsheetFormulas() throws Exception {
        var receipt = json.readTree("""
                {"data":[{"customer":{"id":"00012","name":"=SUM(1,2)"},"amount":125.5},
                         {"customer":{"id":"00013","name":"+cmd"},"amount":-5}]}
                """);
        String csv = new String(ScenarioDataExport.render(receipt, "csv"), StandardCharsets.UTF_8);
        assertTrue(csv.contains("customer.id"));
        assertTrue(csv.contains("'=SUM"));
        assertTrue(csv.contains("'+cmd"));
        assertTrue(csv.contains("\"-5\""));

        try (var book = new XSSFWorkbook(new ByteArrayInputStream(ScenarioDataExport.render(receipt, "xlsx")))) {
            var sheet = book.getSheetAt(0);
            assertEquals("customer.id", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("00012", sheet.getRow(1).getCell(0).getStringCellValue());
            assertTrue(sheet.getRow(1).getCell(1).getStringCellValue().startsWith("'="));
            assertEquals(-5, sheet.getRow(2).getCell(2).getNumericCellValue());
        }
    }
}
