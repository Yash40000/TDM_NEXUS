package io.forgetdm.unstructured;

import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.hssf.usermodel.HSSFCellStyle;
import org.apache.poi.hssf.usermodel.HSSFFont;
import org.apache.poi.hssf.usermodel.HSSFRow;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFHyperlink;
import org.apache.poi.xssf.usermodel.XSSFName;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExcelWorkbookMaskerTest {

    /** Values that must not appear anywhere in the masked package. */
    private static final List<String> SOURCE_VALUES = List.of("Jane Doe", "John Roe", "912-34-5678", "923-45-6789",
            "jane.doe@example.com", "john.roe@example.com", "5135550142", "Jane Reviewer", "Contoso Bank", "jdoe");

    private static final Map<String, String> TOKENS = Map.of(
            "Jane Doe", "MASKED-P1", "John Roe", "MASKED-P2", "912-34-5678", "MASKED-S1", "923-45-6789", "MASKED-S2",
            "jane.doe@example.com", "masked1@example.test", "john.roe@example.com", "masked2@example.test");

    /** Stands in for profile rules: column rules for full_name, phone and dob, value rules everywhere. */
    private static final ExcelWorkbookMasker.TextMasker MASKER = (text, selector) -> {
        if (selector.endsWith(".full_name")) return "Masked Person";
        if (selector.endsWith(".phone")) return "PHONE-MASKED";
        if (selector.endsWith(".dob")) return LocalDate.parse(text).plusDays(10).toString();
        String out = text;
        for (Map.Entry<String, String> token : TOKENS.entrySet()) out = out.replace(token.getKey(), token.getValue());
        return out;
    };

    @Test
    void workbookIsRebuiltWithMaskedValuesAndNoSourceValueAnywhereInThePackage() throws Exception {
        byte[] source = richWorkbook();
        assertTrue(UnstructuredTestSupport.allPackageText(source).contains("Jane Doe"), "fixture must contain the values");

        ExcelWorkbookMasker.Result result = new ExcelWorkbookMasker(MASKER, 1_000_000, null).mask(new ByteArrayInputStream(source));

        String everything = UnstructuredTestSupport.allPackageText(result.bytes());
        for (String value : SOURCE_VALUES) assertFalse(everything.contains(value), value + " survived in the masked package");
        List<String> parts = UnstructuredTestSupport.partNames(result.bytes());
        assertTrue(parts.stream().noneMatch(p -> p.contains("pivot")), "pivot caches are not copied: " + parts);
        assertTrue(parts.stream().noneMatch(p -> p.contains("custom.xml")), "custom properties are not copied: " + parts);

        try (XSSFWorkbook masked = new XSSFWorkbook(new ByteArrayInputStream(result.bytes()))) {
            XSSFSheet customers = masked.getSheet("Customers");
            assertEquals("customer_id", customers.getRow(0).getCell(0).getStringCellValue(), "headers are kept");
            assertEquals("CUST1", customers.getRow(1).getCell(0).getStringCellValue());
            assertEquals("Masked Person", customers.getRow(1).getCell(1).getStringCellValue());
            assertEquals("MASKED-S1", customers.getRow(1).getCell(2).getStringCellValue());
            assertEquals("PHONE-MASKED", customers.getRow(1).getCell(4).getStringCellValue(), "numeric phone masked by its column rule");

            Cell dob = customers.getRow(1).getCell(5);
            assertEquals(CellType.NUMERIC, dob.getCellType());
            assertTrue(DateUtil.isCellDateFormatted(dob), "a masked date stays a date cell with its format");
            assertEquals(LocalDateTime.of(1980, 2, 13, 0, 0), dob.getLocalDateTimeCellValue());

            Cell salary = customers.getRow(1).getCell(6);
            assertEquals(55000.0, salary.getNumericCellValue());
            assertEquals("#,##0", salary.getCellStyle().getDataFormatString());

            Cell display = customers.getRow(1).getCell(7);
            assertEquals(CellType.STRING, display.getCellType(), "a formula with a text literal becomes its value");
            assertEquals("Masked Person (VIP)", display.getStringCellValue(), "evaluated on masked inputs");

            Cell withName = customers.getRow(1).getCell(8);
            assertEquals(CellType.FORMULA, withName.getCellType());
            assertEquals("G2*Rate", withName.getCellFormula());
            assertEquals(5500.0, withName.getNumericCellValue(), 0.0001);

            Cell total = customers.getRow(3).getCell(6);
            assertEquals("SUM(G2:G3)", total.getCellFormula());
            assertEquals(115000.0, total.getNumericCellValue());

            Cell renamedSheetReference = customers.getRow(1).getCell(9);
            assertEquals(CellType.STRING, renamedSheetReference.getCellType(), "reference to a masked sheet name becomes a value");
            assertEquals("lookup", renamedSheetReference.getStringCellValue());

            assertEquals(30 * 256, customers.getColumnWidth(1));
            assertTrue(customers.getMergedRegions().contains(CellRangeAddress.valueOf("A6:C6")));
            assertEquals("Prepared by MASKED-P1", customers.getRow(5).getCell(0).getStringCellValue());
            assertNotNull(customers.getPaneInformation());
            assertEquals(1, customers.getPaneInformation().getHorizontalSplitPosition());
            assertEquals("A1:J3", customers.getCTWorksheet().getAutoFilter().getRef());
            assertEquals("Owner: MASKED-P1", customers.getHeader().getCenter());

            XSSFComment note = customers.getCellComment(new org.apache.poi.ss.util.CellAddress("B2"));
            assertEquals("ForgeTDM", note.getAuthor());
            assertEquals("Reviewer:\nCall about SSN MASKED-S1", note.getString().getString());

            List<XSSFHyperlink> links = customers.getHyperlinkList();
            assertEquals(1, links.size(), "the link to a local file is dropped");
            assertEquals("mailto:masked1@example.test", links.get(0).getAddress());

            XSSFSheet archive = masked.getSheet("Archive");
            assertEquals(SheetVisibility.VERY_HIDDEN, masked.getSheetVisibility(masked.getSheetIndex(archive)));
            assertEquals("MASKED-S1", archive.getRow(1).getCell(0).getStringCellValue(), "hidden sheets are masked too");
            assertNull(masked.getSheet("Jane Doe"));
            assertNotNull(masked.getSheet("MASKED-P1"), "sheet names are masked");

            XSSFName rate = masked.getName("Rate");
            assertEquals("Customers!$K$2", rate.getRefersToFormula());
            assertNull(masked.getName("Owner"), "a defined name holding a literal is not copied");
            assertEquals("ForgeTDM", masked.getProperties().getCoreProperties().getCreator());
            assertNull(masked.getProperties().getExtendedProperties().getUnderlyingProperties().getCompany());
        }

        assertEquals(3, result.formulasKept());
        assertEquals(3, result.formulasReplacedByValues());
        assertTrue(result.note().contains("pivot tables"), result.note());
        assertTrue(result.note().contains("data validation"), result.note());
        assertTrue(result.note().contains("custom document properties"), result.note());
        assertTrue(result.note().contains("1 link(s) to local files removed"), result.note());
        assertTrue(result.note().contains("1 defined name(s) not copied"), result.note());
        assertTrue(result.note().contains("1 sheet name(s) masked"), result.note());
    }

    @Test
    void legacyXlsWorkbookComesBackAsXlsxWithValuesTypesAndFonts() throws Exception {
        byte[] xls;
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            HSSFSheet sheet = wb.createSheet("People");
            HSSFRow header = sheet.createRow(0);
            header.createCell(0).setCellValue("full_name"); header.createCell(1).setCellValue("dob"); header.createCell(2).setCellValue("amount");
            HSSFRow row = sheet.createRow(1);
            row.createCell(0).setCellValue("Jane Doe");
            HSSFCellStyle date = wb.createCellStyle(); date.setDataFormat(wb.createDataFormat().getFormat("dd/mm/yyyy"));
            row.createCell(1).setCellValue(LocalDate.of(1980, 2, 3)); row.getCell(1).setCellStyle(date);
            HSSFCellStyle bold = wb.createCellStyle(); HSSFFont font = wb.createFont(); font.setBold(true); bold.setFont(font);
            row.createCell(2).setCellValue(12.5); row.getCell(2).setCellStyle(bold);
            wb.write(out);
            xls = out.toByteArray();
        }
        assertTrue(ExcelWorkbookMasker.isExcel(new org.apache.tika.Tika().detect(xls, "people.xls")));

        ExcelWorkbookMasker.Result result = new ExcelWorkbookMasker(MASKER, 1_000_000, null).mask(new ByteArrayInputStream(xls));

        assertFalse(UnstructuredTestSupport.allPackageText(result.bytes()).contains("Jane Doe"));
        try (XSSFWorkbook masked = new XSSFWorkbook(new ByteArrayInputStream(result.bytes()))) {
            XSSFRow row = masked.getSheet("People").getRow(1);
            assertEquals("Masked Person", row.getCell(0).getStringCellValue());
            assertTrue(DateUtil.isCellDateFormatted(row.getCell(1)));
            assertEquals("dd/mm/yyyy", row.getCell(1).getCellStyle().getDataFormatString());
            assertEquals(LocalDateTime.of(1980, 2, 13, 0, 0), row.getCell(1).getLocalDateTimeCellValue());
            assertEquals(12.5, row.getCell(2).getNumericCellValue());
            assertTrue(masked.getFontAt(row.getCell(2).getCellStyle().getFontIndex()).getBold());
        }
    }

    @Test
    void samplingUsesTheSameSelectorsAndValueTextAsMasking() throws Exception {
        List<ExcelWorkbookMasker.SheetSample> sheets = ExcelWorkbookMasker.sample(new ByteArrayInputStream(richWorkbook()), 50);

        ExcelWorkbookMasker.SheetSample customers = sheets.stream().filter(s -> s.name().equals("Customers")).findFirst().orElseThrow();
        ExcelWorkbookMasker.ColumnSample phone = customers.columns().stream().filter(c -> c.name().equals("phone")).findFirst().orElseThrow();
        assertEquals("Customers.phone", phone.selector());
        assertEquals(List.of("5135550142", "6145550101"), phone.values());
        ExcelWorkbookMasker.ColumnSample dob = customers.columns().stream().filter(c -> c.name().equals("dob")).findFirst().orElseThrow();
        assertEquals("1980-02-03", dob.values().get(0));
        assertTrue(sheets.stream().anyMatch(s -> s.name().equals("Archive") && s.hidden()));
    }

    @Test
    void formulasWithLiteralsOrExternalReferencesAreNotReused() {
        assertTrue(ExcelWorkbookMasker.reusableFormula("SUM(G2:G3)*Rate"));
        assertFalse(ExcelWorkbookMasker.reusableFormula("B2&\" (VIP)\""));
        assertFalse(ExcelWorkbookMasker.reusableFormula("[1]Sheet1!A1"));
        assertFalse(ExcelWorkbookMasker.reusableFormula("Table1[Name]"));
        assertFalse(ExcelWorkbookMasker.reusableFormula("A1=912345678"));
        assertEquals("5135550142", ExcelWorkbookMasker.numberText(5135550142d));
        assertEquals("0.1", ExcelWorkbookMasker.numberText(0.1));
    }

    static byte[] richWorkbook() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.getProperties().getCoreProperties().setCreator("Jane Reviewer");
            wb.getProperties().getExtendedProperties().getUnderlyingProperties().setCompany("Contoso Bank");
            wb.getProperties().getCustomProperties().addProperty("Owner", "Jane Doe");

            XSSFSheet customers = wb.createSheet("Customers");
            XSSFName rate = wb.createName(); rate.setNameName("Rate"); rate.setRefersToFormula("Customers!$K$2");
            XSSFName owner = wb.createName(); owner.setNameName("Owner"); owner.setRefersToFormula("\"Jane Doe\"");
            String[] headers = {"customer_id", "full_name", "ssn", "email", "phone", "dob", "salary", "display", "rate_total", "archive_ref", "rate"};
            XSSFRow head = customers.createRow(0);
            for (int i = 0; i < headers.length; i++) head.createCell(i).setCellValue(headers[i]);
            XSSFCellStyle dateStyle = wb.createCellStyle(); dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd"));
            XSSFCellStyle money = wb.createCellStyle(); money.setDataFormat(wb.createDataFormat().getFormat("#,##0"));
            Object[][] rows = {
                    {"CUST1", "Jane Doe", "912-34-5678", "jane.doe@example.com", 5135550142d, LocalDate.of(1980, 2, 3), 55000d},
                    {"CUST2", "John Roe", "923-45-6789", "john.roe@example.com", 6145550101d, LocalDate.of(1975, 7, 9), 60000d}};
            for (int r = 0; r < rows.length; r++) {
                XSSFRow row = customers.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    Object v = rows[r][c];
                    if (v instanceof String s) row.createCell(c).setCellValue(s);
                    else if (v instanceof Double d) row.createCell(c).setCellValue(d);
                    else if (v instanceof LocalDate d) { row.createCell(c).setCellValue(d); row.getCell(c).setCellStyle(dateStyle); }
                }
                row.getCell(6).setCellStyle(money);
                row.createCell(7).setCellFormula("B" + (r + 2) + "&\" (VIP)\"");
                row.createCell(8).setCellFormula("G" + (r + 2) + "*Rate");
            }
            customers.getRow(1).createCell(10).setCellValue(0.1);
            customers.createRow(3).createCell(6).setCellFormula("SUM(G2:G3)");
            customers.setColumnWidth(1, 30 * 256);
            customers.createRow(5).createCell(0).setCellValue("Prepared by Jane Doe");
            customers.addMergedRegion(CellRangeAddress.valueOf("A6:C6"));
            customers.createFreezePane(0, 1);
            customers.setAutoFilter(CellRangeAddress.valueOf("A1:J3"));
            customers.getHeader().setCenter("Owner: Jane Doe");

            XSSFDrawing drawing = customers.createDrawingPatriarch();
            ClientAnchor anchor = wb.getCreationHelper().createClientAnchor();
            anchor.setCol1(2); anchor.setCol2(5); anchor.setRow1(1); anchor.setRow2(5);
            XSSFComment comment = drawing.createCellComment(anchor);
            comment.setAuthor("Jane Reviewer");
            comment.setString(wb.getCreationHelper().createRichTextString("Jane Reviewer:\nCall about SSN 912-34-5678"));
            customers.getRow(1).getCell(1).setCellComment(comment);

            XSSFHyperlink mail = wb.getCreationHelper().createHyperlink(HyperlinkType.EMAIL);
            mail.setAddress("mailto:jane.doe@example.com");
            customers.getRow(1).getCell(3).setHyperlink(mail);
            XSSFHyperlink local = wb.getCreationHelper().createHyperlink(HyperlinkType.FILE);
            local.setAddress("file:///C:/Users/jdoe/secret.xlsx");
            customers.getRow(1).getCell(0).setHyperlink(local);

            DataValidationHelper validation = customers.getDataValidationHelper();
            customers.addValidationData(validation.createValidation(
                    validation.createExplicitListConstraint(new String[]{"Jane Doe", "John Roe"}), new CellRangeAddressList(6, 6, 1, 1)));

            XSSFSheet archive = wb.createSheet("Archive");
            archive.createRow(0).createCell(0).setCellValue("ssn");
            archive.createRow(1).createCell(0).setCellValue("912-34-5678");
            wb.setSheetVisibility(wb.getSheetIndex(archive), SheetVisibility.VERY_HIDDEN);

            XSSFSheet named = wb.createSheet("Jane Doe");
            named.createRow(0).createCell(0).setCellValue("lookup");
            customers.getRow(1).createCell(9).setCellFormula("'Jane Doe'!A1");


            XSSFSheet pivot = wb.createSheet("Pivot");
            pivot.createPivotTable(new AreaReference("A1:G3", SpreadsheetVersion.EXCEL2007), new CellReference("A3"), customers)
                    .addRowLabel(1);

            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            wb.write(out);
            return out.toByteArray();
        }
    }
}
