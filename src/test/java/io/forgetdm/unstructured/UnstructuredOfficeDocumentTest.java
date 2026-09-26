package io.forgetdm.unstructured;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.tika.Tika;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Office Open XML uploads (xlsx, docx, pptx) are zip packages, not XML documents. */
class UnstructuredOfficeDocumentTest {

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Test
    void officeOpenXmlPackagesAreNotRoutedToTheXmlAdapter() {
        assertFalse(UnstructuredMaskingService.isXml(XLSX, "customers.xlsx"));
        assertFalse(UnstructuredMaskingService.isXml(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "letter.docx"));
        assertFalse(UnstructuredMaskingService.isXml(
                "application/vnd.openxmlformats-officedocument.presentationml.presentation", "deck.pptx"));
        assertFalse(UnstructuredMaskingService.isXml("application/x-tika-ooxml", "unknown.bin"));
        assertFalse(UnstructuredMaskingService.isXml("application/xhtml+xml", "page.xhtml"));

        assertTrue(UnstructuredMaskingService.isXml("application/xml", "payload.dat"));
        assertTrue(UnstructuredMaskingService.isXml("text/xml; charset=UTF-8", "payload.dat"));
        assertTrue(UnstructuredMaskingService.isXml("image/svg+xml", "diagram.svg"));
        assertTrue(UnstructuredMaskingService.isXml("application/octet-stream", "export.xml"));
    }

    @Test
    void excelWorkbookIsMaskedIntoAnExcelWorkbookInsteadOfFailingAsXml() throws Exception {
        byte[] workbook = workbook();
        assertEquals(XLSX, new Tika().detect(workbook, "customers.xlsx"));
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            UnstructuredProfileEntity profile = support.profile("xlsx", """
                    [{"name":"Email","piiType":"EMAIL","pattern":"(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\\\.[A-Z]{2,}","function":"EMAIL","param1":"","param2":"","selector":"","enabled":true},
                     {"name":"SSN","piiType":"SSN","pattern":"(?<!\\\\d)\\\\d{3}-\\\\d{2}-\\\\d{4}(?!\\\\d)","function":"SSN","param1":"","param2":"","selector":"","enabled":true}]
                    """);

            UnstructuredJobEntity job = support.run(profile.getId(), "customers.xlsx", workbook);

            assertEquals("COMPLETED", job.getStatus(), job.getErrorMessage());
            assertEquals(XLSX, job.getDetectedFormat());
            assertEquals("NATIVE_XLSX", job.getOutputStrategy());
            assertEquals("customers.masked.xlsx", job.getOutputName());
            assertTrue(job.getMessage().contains("Rebuilt as a masked .xlsx workbook"), job.getMessage());
            byte[] output = support.output(job.getId());
            try (XSSFWorkbook masked = new XSSFWorkbook(new java.io.ByteArrayInputStream(output))) {
                var row = masked.getSheet("Customers").getRow(1);
                assertEquals("customer_id", masked.getSheet("Customers").getRow(0).getCell(0).getStringCellValue());
                assertEquals("CUST000001", row.getCell(0).getStringCellValue());
                assertFalse(row.getCell(2).getStringCellValue().contains("912-34-5678"));
                assertTrue(row.getCell(2).getStringCellValue().matches("\\d{3}-\\d{2}-\\d{4}"), "SSN keeps its format");
                assertFalse(row.getCell(3).getStringCellValue().contains("jane.doe@example.com"));
            }
            String everything = UnstructuredTestSupport.allPackageText(output);
            assertFalse(everything.contains("912-34-5678"));
            assertFalse(everything.contains("jane.doe@example.com"));
        }
    }

    private static byte[] workbook() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var sheet = wb.createSheet("Customers");
            String[][] rows = {{"customer_id", "full_name", "ssn", "email"},
                    {"CUST000001", "Jane Doe", "912-34-5678", "jane.doe@example.com"},
                    {"CUST000002", "José Álvarez-García", "923-01-0001", "jose.alvarez@example.net"}};
            for (int r = 0; r < rows.length; r++) {
                var row = sheet.createRow(r);
                for (int c = 0; c < rows[r].length; c++) row.createCell(c).setCellValue(rows[r][c]);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
