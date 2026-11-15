package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.util.PiiPatterns;
import io.forgetdm.discovery.DiscoveryService;
import io.forgetdm.discovery.PiiPatternService;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Files are reviewed like tables: discover columns, approve some, mask only those. */
class FileColumnDiscoveryServiceTest {

    private static final String BAD_CARD = "4000001234567891";
    private static final String[] HEADER = {"customer_id", "full_name", "ssn", "email", "card_number", "notes"};
    private static final String[][] ROWS = {
            {"CUST1", "Jane Doe", "912-34-5678", "jane.doe@example.com", "4111111111111111", "Customer called from (513) 555-0142 about SSN 912-34-5678"},
            {"CUST2", "John Roe", "923-45-6789", "john.roe@example.com", BAD_CARD, "Email john.roe@example.com, callback requested"},
            {"CUST3", "Ann Lee", "934-56-7890", "ann.lee@example.com", "5555555555554444", "Routine balance inquiry"},
            {"CUST4", "Raj Patel", "945-67-8901", "raj.patel@example.com", "378282246310005", "Card 4111 1111 1111 1111 reported lost"}};

    @Test
    void csvIsDiscoveredApprovedAndMaskedOnlyInApprovedColumns() throws Exception {
        assertFalse(PiiPatterns.looksLikeCard(BAD_CARD), "fixture: one card number fails Luhn");
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            byte[] csv = csv();

            FileColumnDiscoveryService.ScanResult scan = discovery.scan(UnstructuredTestSupport.file("customers.csv", csv));

            assertEquals("CSV", scan.format());
            Map<String, FileColumnDiscoveryService.ScannedColumn> columns = byName(scan.sheets().get(0));
            assertEquals("ssn", columns.get("ssn").selector());
            assertEquals("SSN", columns.get("ssn").piiType());
            assertEquals("SSN", columns.get("ssn").function());
            assertEquals("FULL_NAME", columns.get("full_name").piiType());
            assertEquals("EMAIL", columns.get("email").piiType());
            assertEquals("CREDIT_CARD", columns.get("card_number").piiType());
            assertEquals("FREE_TEXT", columns.get("notes").piiType());
            assertEquals(FileColumnDiscoveryService.TEXT_RULES, columns.get("notes").function());
            assertTrue(columns.get("notes").textFindings().containsAll(List.of("SSN", "EMAIL", "PHONE", "CREDIT_CARD")),
                    columns.get("notes").textFindings().toString());
            assertNull(columns.get("customer_id").piiType());
            assertFalse(String.valueOf(columns.get("ssn").sample()).contains("912-34-5678"), "samples are redacted");

            // Approve everything except email, as an analyst might for a table.
            UnstructuredProfileEntity profile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest(
                    "customers.csv columns", null, null, approve(columns, "full_name", "ssn", "card_number", "notes")));
            assertEquals("ACTIVE", profile.getStatus());
            assertTrue(profile.getRulesJson().contains("\"selector\":\"=ssn\""), profile.getRulesJson());

            UnstructuredJobEntity job = support.run(profile.getId(), "customers.csv", csv);
            assertEquals("COMPLETED", job.getStatus(), job.getErrorMessage());
            assertEquals("customers.masked.csv", job.getOutputName());
            List<CSVRecord> masked = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get()
                    .parse(new StringReader(new String(support.output(job.getId()), StandardCharsets.UTF_8))).getRecords();

            for (int r = 0; r < ROWS.length; r++) {
                CSVRecord row = masked.get(r);
                assertEquals(ROWS[r][0], row.get("customer_id"), "not approved: unchanged");
                assertEquals(ROWS[r][3], row.get("email"), "not approved: unchanged, as for a table column");
                assertNotEquals(ROWS[r][1], row.get("full_name"));
                assertNotEquals(ROWS[r][2], row.get("ssn"));
                assertNotEquals(ROWS[r][4], row.get("card_number"), "approved card column masks every value, Luhn or not");
            }
            assertFalse(masked.get(0).get("notes").contains("912-34-5678"));
            assertFalse(masked.get(0).get("notes").contains("(513) 555-0142"));
            assertFalse(masked.get(1).get("notes").contains("john.roe@example.com"));
            assertFalse(masked.get(3).get("notes").contains("4111 1111 1111 1111"));
            assertEquals("Routine balance inquiry", masked.get(2).get("notes"));
        }
    }

    @Test
    void excelIsDiscoveredPerSheetAndComesBackAsExcel() throws Exception {
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            byte[] xlsx = workbook();

            FileColumnDiscoveryService.ScanResult scan = discovery.scan(UnstructuredTestSupport.file("customers.xlsx", xlsx));

            assertEquals("EXCEL", scan.format());
            assertEquals(List.of("Customers", "Archive"), scan.sheets().stream().map(FileColumnDiscoveryService.ScannedSheet::name).toList());
            assertTrue(scan.sheets().get(1).hidden());
            Map<String, FileColumnDiscoveryService.ScannedColumn> columns = byName(scan.sheets().get(0));
            assertEquals("Customers.ssn", columns.get("ssn").selector());
            assertEquals("SSN", columns.get("ssn").piiType());
            FileColumnDiscoveryService.ScannedColumn archivedSsn = scan.sheets().get(1).columns().get(0);
            assertEquals("Archive.ssn", archivedSsn.selector());

            List<FileColumnDiscoveryService.ApprovedColumn> approved = new java.util.ArrayList<>(
                    approve(columns, "full_name", "ssn", "card_number", "notes"));
            approved.add(new FileColumnDiscoveryService.ApprovedColumn(archivedSsn.selector(), archivedSsn.piiType(),
                    archivedSsn.function(), archivedSsn.param1(), archivedSsn.param2()));
            UnstructuredProfileEntity profile = discovery.saveApproved(
                    new FileColumnDiscoveryService.ApprovalRequest("customers.xlsx columns", null, null, approved));

            UnstructuredJobEntity job = support.run(profile.getId(), "customers.xlsx", xlsx);
            assertEquals("COMPLETED", job.getStatus(), job.getErrorMessage());
            assertEquals("NATIVE_XLSX", job.getOutputStrategy());
            assertEquals("customers.masked.xlsx", job.getOutputName());
            assertEquals(ExcelWorkbookMasker.XLSX, support.service.output(job.getId()).contentType());
            byte[] output = support.output(job.getId());
            String everything = UnstructuredTestSupport.allPackageText(output);
            for (String[] row : ROWS) {
                assertFalse(everything.contains(row[1]), row[1]);
                assertFalse(everything.contains(row[2]), row[2]);
            }
            try (XSSFWorkbook masked = new XSSFWorkbook(new ByteArrayInputStream(output))) {
                XSSFSheet sheet = masked.getSheet("Customers");
                for (int r = 0; r < ROWS.length; r++) {
                    XSSFRow row = sheet.getRow(r + 1);
                    assertEquals(ROWS[r][0], row.getCell(0).getStringCellValue());
                    assertEquals(ROWS[r][3], row.getCell(3).getStringCellValue(), "email was not approved");
                    assertNotEquals(ROWS[r][1], row.getCell(1).getStringCellValue());
                    assertNotEquals(ROWS[r][4], row.getCell(4).getStringCellValue());
                }
                assertNotEquals("912-34-5678", masked.getSheet("Archive").getRow(1).getCell(0).getStringCellValue());
            }
        }
    }

    @Test
    void sameValueMasksTheSameInCsvAndExcel() throws Exception {
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            UnstructuredProfileEntity profile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest("both",
                    null, null, List.of(new FileColumnDiscoveryService.ApprovedColumn("ssn", "SSN", "SSN", "", ""),
                    new FileColumnDiscoveryService.ApprovedColumn("Customers.ssn", "SSN", "SSN", "", ""))));
            UnstructuredJobEntity csvJob = support.run(profile.getId(), "a.csv", csv());
            UnstructuredJobEntity xlsxJob = support.run(profile.getId(), "a.xlsx", workbook());
            String csvSsn = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get()
                    .parse(new StringReader(new String(support.output(csvJob.getId()), StandardCharsets.UTF_8))).getRecords().get(0).get("ssn");
            try (XSSFWorkbook masked = new XSSFWorkbook(new ByteArrayInputStream(support.output(xlsxJob.getId())))) {
                assertEquals(csvSsn, masked.getSheet("Customers").getRow(1).getCell(2).getStringCellValue());
            }
        }
    }

    @Test
    void approvalNeedsColumnsAndFunctionsAndDiscoversText() throws Exception {
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            assertThrows(ApiException.class, () -> discovery.saveApproved(
                    new FileColumnDiscoveryService.ApprovalRequest("x", null, null, List.of())));
            assertThrows(ApiException.class, () -> discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest("x", null, null,
                    List.of(new FileColumnDiscoveryService.ApprovedColumn("ssn", "SSN", "", "", "")))));
            assertThrows(ApiException.class, () -> discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest("x", null, null,
                    List.of(new FileColumnDiscoveryService.ApprovedColumn("ssn", "SSN", "NOT_A_FUNCTION", "", "")))));
            FileColumnDiscoveryService.ScanResult text = discovery.scan(
                    UnstructuredTestSupport.file("note.txt", "Contact jane@example.test".getBytes(StandardCharsets.UTF_8)));
            assertEquals("TEXT", text.format());
            assertEquals("$", text.sheets().get(0).columns().get(0).selector());
            assertEquals("FREE_TEXT", text.sheets().get(0).columns().get(0).piiType());
        }
    }

    @Test
    void jsonXmlAndHtmlDiscoverExactSelectorsThatMaskTheApprovedValues() throws Exception {
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            String jsonInput = "{\"customer\":{\"email\":\"jane@example.test\",\"accountNumber\":123456},\"status\":\"ACTIVE\"}";
            FileColumnDiscoveryService.ScanResult jsonScan = discovery.scan(
                    UnstructuredTestSupport.file("case.json", jsonInput.getBytes(StandardCharsets.UTF_8)));
            assertEquals("JSON", jsonScan.format());
            assertTrue(jsonScan.sheets().get(0).columns().stream().anyMatch(c -> "$.customer.email".equals(c.selector())));
            assertTrue(jsonScan.sheets().get(0).columns().stream().anyMatch(c -> "$.customer.accountNumber".equals(c.selector())));
            UnstructuredProfileEntity jsonProfile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest(
                    "approved-json", null, null, List.of(
                    new FileColumnDiscoveryService.ApprovedColumn("$.customer.email", "EMAIL", "EMAIL", "", ""),
                    new FileColumnDiscoveryService.ApprovedColumn("$.customer.accountNumber", "CUSTOM", "FIXED", "987654", ""))));
            UnstructuredJobEntity jsonJob = support.run(jsonProfile.getId(), "case.json", jsonInput.getBytes(StandardCharsets.UTF_8));
            String jsonOutput = new String(support.output(jsonJob.getId()), StandardCharsets.UTF_8);
            assertFalse(jsonOutput.contains("jane@example.test"));
            assertEquals(987654, new ObjectMapper().readTree(jsonOutput).path("customer").path("accountNumber").asInt());
            assertTrue(jsonOutput.contains("ACTIVE"));

            String xmlInput = "<root reference=\"jane@example.test\"><email>jane@example.test</email><status>ACTIVE</status></root>";
            FileColumnDiscoveryService.ScanResult xmlScan = discovery.scan(
                    UnstructuredTestSupport.file("case.xml", xmlInput.getBytes(StandardCharsets.UTF_8)));
            assertEquals("XML", xmlScan.format());
            assertTrue(xmlScan.sheets().get(0).columns().stream().anyMatch(c -> "$.root.email".equals(c.selector())));
            assertTrue(xmlScan.sheets().get(0).columns().stream().anyMatch(c -> "$.root@reference".equals(c.selector())));
            UnstructuredProfileEntity xmlProfile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest(
                    "approved-xml", null, null, List.of(
                    new FileColumnDiscoveryService.ApprovedColumn("$.root.email", "EMAIL", "EMAIL", "", ""),
                    new FileColumnDiscoveryService.ApprovedColumn("$.root@reference", "EMAIL", "EMAIL", "", ""))));
            UnstructuredJobEntity xmlJob = support.run(xmlProfile.getId(), "case.xml", xmlInput.getBytes(StandardCharsets.UTF_8));
            String xmlOutput = new String(support.output(xmlJob.getId()), StandardCharsets.UTF_8);
            assertFalse(xmlOutput.contains("jane@example.test"));
            assertTrue(xmlOutput.contains("ACTIVE"));

            String htmlInput = "<html><body><p>jane@example.test</p><a href=\"mailto:jane@example.test\">Contact</a><script>const email='jane@example.test';</script></body></html>";
            FileColumnDiscoveryService.ScanResult htmlScan = discovery.scan(
                    UnstructuredTestSupport.file("case.html", htmlInput.getBytes(StandardCharsets.UTF_8)));
            assertEquals("HTML", htmlScan.format());
            assertTrue(htmlScan.sheets().get(0).columns().stream().anyMatch(c -> "p".equals(c.selector())));
            assertTrue(htmlScan.sheets().get(0).columns().stream().anyMatch(c -> "a@href".equals(c.selector())));
            assertTrue(htmlScan.sheets().get(0).columns().stream().anyMatch(c -> "script".equals(c.selector())));
            UnstructuredProfileEntity htmlProfile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest(
                    "approved-html", null, null, List.of(
                    new FileColumnDiscoveryService.ApprovedColumn("p", "FREE_TEXT", FileColumnDiscoveryService.TEXT_RULES, "", ""),
                    new FileColumnDiscoveryService.ApprovedColumn("a@href", "FREE_TEXT", FileColumnDiscoveryService.TEXT_RULES, "", ""),
                    new FileColumnDiscoveryService.ApprovedColumn("script", "FREE_TEXT", FileColumnDiscoveryService.TEXT_RULES, "", ""))));
            UnstructuredJobEntity htmlJob = support.run(htmlProfile.getId(), "case.html", htmlInput.getBytes(StandardCharsets.UTF_8));
            String htmlOutput = new String(support.output(htmlJob.getId()), StandardCharsets.UTF_8);
            assertFalse(htmlOutput.contains("jane@example.test"));
        }
    }

    @Test
    void wordDocumentDiscoveryProducesApprovedTextRuleAndTextOutput() throws Exception {
        byte[] docx;
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("Contact jane@example.test about claim 123");
            document.write(out); docx = out.toByteArray();
        }
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            FileColumnDiscoveryService.ScanResult scan = discovery.scan(UnstructuredTestSupport.file("letter.docx", docx));
            assertEquals("DOCUMENT", scan.format());
            assertEquals("$", scan.sheets().get(0).columns().get(0).selector());
            assertEquals("FREE_TEXT", scan.sheets().get(0).columns().get(0).piiType());
            UnstructuredProfileEntity profile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest(
                    "approved-docx", null, null, List.of(new FileColumnDiscoveryService.ApprovedColumn(
                    "$", "FREE_TEXT", FileColumnDiscoveryService.TEXT_RULES, "", ""))));
            UnstructuredJobEntity job = support.run(profile.getId(), "letter.docx", docx);
            assertEquals("SAFE_TEXT_REBUILD", job.getOutputStrategy());
            assertFalse(new String(support.output(job.getId()), StandardCharsets.UTF_8).contains("jane@example.test"));
        }
    }

    @Test
    void presentationAndPdfDiscoveryExposeExtractedTextForReview() throws Exception {
        byte[] pptx;
        try (XMLSlideShow slides = new XMLSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            slides.createSlide().createTextBox().setText("Contact jane@example.test");
            slides.write(out); pptx = out.toByteArray();
        }
        byte[] pdf;
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(); document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText(); content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700); content.showText("Contact jane@example.test"); content.endText();
            }
            document.save(out); pdf = out.toByteArray();
        }
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            for (Map.Entry<String, byte[]> document : Map.of("notice.pptx", pptx, "notice.pdf", pdf).entrySet()) {
                FileColumnDiscoveryService.ScanResult scan = discovery.scan(UnstructuredTestSupport.file(document.getKey(), document.getValue()));
                assertEquals("DOCUMENT", scan.format());
                assertEquals("$", scan.sheets().get(0).columns().get(0).selector());
                assertEquals("FREE_TEXT", scan.sheets().get(0).columns().get(0).piiType());
            }
        }
    }

    @Test
    void jsonNumericRuleCannotSilentlyChangeAFieldToText() throws Exception {
        try (UnstructuredTestSupport support = new UnstructuredTestSupport()) {
            FileColumnDiscoveryService discovery = discovery(support);
            UnstructuredProfileEntity profile = discovery.saveApproved(new FileColumnDiscoveryService.ApprovalRequest(
                    "bad-numeric-output", null, null, List.of(new FileColumnDiscoveryService.ApprovedColumn(
                    "$.accountNumber", "CUSTOM", "FIXED", "not-a-number", ""))));
            UnstructuredJobEntity job = support.run(profile.getId(), "account.json", "{\"accountNumber\":123456}".getBytes(StandardCharsets.UTF_8));
            assertEquals("FAILED", job.getStatus());
            assertNull(job.getOutputName());
        }
    }

    @Test
    void exactSelectorsMatchOneColumnAndPlainSelectorsKeepSubstringMatching() {
        assertTrue(UnstructuredMaskingService.selectorMatches("=ssn", "ssn"));
        assertTrue(UnstructuredMaskingService.selectorMatches("=Customers.SSN", "customers.ssn"));
        assertFalse(UnstructuredMaskingService.selectorMatches("=ssn", "ssn_last4"));
        assertFalse(UnstructuredMaskingService.selectorMatches("=ssn", "Customers.ssn"));
        assertTrue(UnstructuredMaskingService.selectorMatches("ssn", "ssn_last4"));
        assertTrue(UnstructuredMaskingService.selectorMatches("", "anything"));
    }

    private static FileColumnDiscoveryService discovery(UnstructuredTestSupport support) {
        PiiPatternService noCustomPatterns = new PiiPatternService(null, null) {
            @Override public Effective resolveEffective() { return new Effective(Map.of(), Map.of(), Map.of()); }
        };
        DiscoveryService tables = new DiscoveryService(null, null, null, null, null, null, new ForgeProps(), noCustomPatterns);
        return new FileColumnDiscoveryService(tables::classifyFileColumns, support.service, support.audit, new ObjectMapper(), 100, 10_000_000);
    }

    private static Map<String, FileColumnDiscoveryService.ScannedColumn> byName(FileColumnDiscoveryService.ScannedSheet sheet) {
        return sheet.columns().stream().collect(Collectors.toMap(FileColumnDiscoveryService.ScannedColumn::name, c -> c));
    }

    private static List<FileColumnDiscoveryService.ApprovedColumn> approve(Map<String, FileColumnDiscoveryService.ScannedColumn> columns,
                                                                           String... names) {
        return java.util.Arrays.stream(names).map(columns::get)
                .map(c -> new FileColumnDiscoveryService.ApprovedColumn(c.selector(), c.piiType(), c.function(), c.param1(), c.param2()))
                .toList();
    }

    private static byte[] csv() throws Exception {
        StringBuilder out = new StringBuilder();
        var printer = CSVFormat.DEFAULT.builder().setHeader(HEADER).get().print(out);
        for (String[] row : ROWS) printer.printRecord((Object[]) row);
        printer.flush();
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] workbook() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Customers");
            XSSFRow head = sheet.createRow(0);
            for (int c = 0; c < HEADER.length; c++) head.createCell(c).setCellValue(HEADER[c]);
            for (int r = 0; r < ROWS.length; r++) {
                XSSFRow row = sheet.createRow(r + 1);
                for (int c = 0; c < ROWS[r].length; c++) row.createCell(c).setCellValue(ROWS[r][c]);
            }
            XSSFSheet archive = wb.createSheet("Archive");
            archive.createRow(0).createCell(0).setCellValue("ssn");
            for (int r = 0; r < ROWS.length; r++) archive.createRow(r + 1).createCell(0).setCellValue(ROWS[r][2]);
            wb.setSheetHidden(1, true);
            wb.write(out);
            return out.toByteArray();
        }
    }
}
