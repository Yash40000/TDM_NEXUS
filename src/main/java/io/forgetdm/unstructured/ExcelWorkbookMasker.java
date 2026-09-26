package io.forgetdm.unstructured;

import io.forgetdm.common.ApiException;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.hssf.usermodel.HSSFComment;
import org.apache.poi.hssf.usermodel.HSSFPatriarch;
import org.apache.poi.hssf.usermodel.HSSFShape;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.HeaderFooter;
import org.apache.poi.ss.usermodel.Hyperlink;
import org.apache.poi.ss.usermodel.Name;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.PaneInformation;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFChartSheet;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.apache.poi.xssf.usermodel.XSSFDialogsheet;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFHyperlink;
import org.apache.poi.xssf.usermodel.XSSFName;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTAutoFilter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Masks an Excel workbook (.xlsx, .xlsm, .xltx, .xltm or legacy .xls) into a new .xlsx workbook.
 *
 * <p>The workbook is rebuilt rather than edited in place. Only what this class copies reaches the
 * output: cell values (masked), formulas that can be re-evaluated on the masked data, cell
 * formatting and layout, notes and hyperlinks. Everything else in the source stays behind:
 * shared-string leftovers, document and custom properties, macros, pivot caches, charts, images,
 * external links, custom XML, embedded objects. Features that existed in the source and were not
 * copied are named in {@link Result#note()}.
 *
 * <p>Every worksheet is processed, including hidden and very hidden ones, and keeps its
 * visibility. The first row with content in a sheet is its header row; a cell's selector is
 * {@code <sheet>.<header>} (for example {@code Customers.ssn}), so profile rules select columns
 * the same way they do for CSV headers. Header cells use {@code <sheet>.$header}, notes
 * {@code <sheet>.comment}, links {@code <sheet>.hyperlink}, headers and footers
 * {@code <sheet>.header}/{@code <sheet>.footer}, and sheet names {@code $sheet}.
 */
final class ExcelWorkbookMasker {

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    /** Media types Tika reports for Excel workbooks this class can read. */
    static final Set<String> EXCEL_MEDIA_TYPES = Set.of(
            XLSX,
            "application/vnd.ms-excel.sheet.macroenabled.12",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
            "application/vnd.ms-excel.template.macroenabled.12",
            "application/vnd.ms-excel");

    @FunctionalInterface
    interface TextMasker { String mask(String text, String selector); }

    /** Called after every copied row; may throw to cancel. */
    @FunctionalInterface
    interface RowListener { void rowDone(long rows); }

    record Result(byte[] bytes, long charsProcessed, int formulasKept, int formulasReplacedByValues, String note) {}

    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{7,}");
    private static final String OUTPUT_AUTHOR = "ForgeTDM";
    private static final String NOTE_AUTHOR_REPLACEMENT = "Reviewer";

    private final TextMasker masker;
    private final long maxChars;
    private final RowListener rowListener;
    private final DataFormatter formatter = new DataFormatter(Locale.ROOT);

    private Workbook source;
    private XSSFWorkbook target;
    private final Map<Short, XSSFCellStyle> styles = new HashMap<>();
    private final Map<Integer, XSSFFont> fonts = new HashMap<>();
    private final List<PendingFormula> formulas = new ArrayList<>();
    private final Set<String> notCopied = new LinkedHashSet<>();
    /** Source sheet names that do not exist in the output (masked or not copied). */
    private final List<Pattern> droppedSheetReferences = new ArrayList<>();
    private long chars;
    private long rows;
    private int formulasKept;
    private int formulasReplaced;
    private int fileLinksRemoved;
    private int linksRemoved;
    private int namesSkipped;
    private int sheetsRenamed;

    private record PendingFormula(Cell source, XSSFCell target, String selector) {}

    ExcelWorkbookMasker(TextMasker masker, long maxChars, RowListener rowListener) {
        this.masker = masker;
        this.maxChars = maxChars;
        this.rowListener = rowListener == null ? rows -> { } : rowListener;
    }

    static boolean isExcel(String mediaType) {
        if (mediaType == null) return false;
        String type = mediaType.toLowerCase(Locale.ROOT);
        int parameters = type.indexOf(';');
        return EXCEL_MEDIA_TYPES.contains(parameters >= 0 ? type.substring(0, parameters).trim() : type.trim());
    }

    Result mask(InputStream in) throws IOException {
        Workbook opened;
        try {
            opened = WorkbookFactory.create(in);
        } catch (EncryptedDocumentException e) {
            throw ApiException.bad("Password-protected workbooks cannot be masked; remove the password and retry");
        }
        try (Workbook input = opened; XSSFWorkbook out = new XSSFWorkbook()) {
            source = input;
            target = out;
            inventory();

            // Sheets first, so defined names and formulas can resolve sheet references.
            Map<Integer, Integer> sheetIndex = new HashMap<>();
            List<Sheet> sources = new ArrayList<>();
            List<XSSFSheet> copies = new ArrayList<>();
            Set<String> usedNames = new HashSet<>();
            for (int i = 0; i < source.getNumberOfSheets(); i++) {
                Sheet sheet = source.getSheetAt(i);
                if (sheet instanceof XSSFChartSheet) { notCopied.add("chart sheets"); dropSheetName(sheet.getSheetName()); continue; }
                if (sheet instanceof XSSFDialogsheet) { notCopied.add("dialog sheets"); dropSheetName(sheet.getSheetName()); continue; }
                String copyName = sheetName(sheet.getSheetName(), usedNames);
                if (!copyName.equals(sheet.getSheetName())) dropSheetName(sheet.getSheetName());
                XSSFSheet copy = target.createSheet(copyName);
                int copyIndex = target.getSheetIndex(copy);
                target.setSheetVisibility(copyIndex, source.getSheetVisibility(i));
                sheetIndex.put(i, copyIndex);
                sources.add(sheet);
                copies.add(copy);
            }
            if (sources.isEmpty()) throw ApiException.bad("The workbook has no worksheets to mask");

            copyNames(sheetIndex);
            for (int i = 0; i < sources.size(); i++) copySheet(sources.get(i), copies.get(i));
            applyFormulas();

            for (int i = 0; i < target.getNumberOfSheets(); i++) {
                if (target.getSheetVisibility(i) == SheetVisibility.VISIBLE) {
                    target.setActiveSheet(i);
                    target.setSelectedTab(i);
                    break;
                }
            }
            target.setForceFormulaRecalculation(true);
            target.getProperties().getCoreProperties().setCreator(OUTPUT_AUTHOR);

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            target.write(bytes);
            return new Result(bytes.toByteArray(), chars, formulasKept, formulasReplaced, note());
        }
    }

    // ------------------------------------------------------------------------- column sampling

    record ColumnSample(int index, String name, String selector, List<String> values) {}
    record SheetSample(String name, boolean hidden, int sampledRows, List<ColumnSample> columns) {}

    /**
     * Headers and up to {@code maxRows} values per column for file discovery. Selectors and value
     * text are produced exactly as {@link #mask} produces them, so a rule approved on a sample
     * applies to the same column when the workbook is masked.
     */
    static List<SheetSample> sample(InputStream in, int maxRows) throws IOException {
        Workbook workbook;
        try {
            workbook = WorkbookFactory.create(in);
        } catch (EncryptedDocumentException e) {
            throw ApiException.bad("Password-protected workbooks cannot be scanned; remove the password and retry");
        }
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        List<SheetSample> sheets = new ArrayList<>();
        try (workbook) {
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                Sheet sheet = workbook.getSheetAt(i);
                if (sheet instanceof XSSFChartSheet || sheet instanceof XSSFDialogsheet) continue;
                boolean hidden = workbook.getSheetVisibility(i) != SheetVisibility.VISIBLE;
                Map<Integer, String> headers = new HashMap<>();
                int headerRow = -1;
                for (Row row : sheet) {
                    if (!hasContent(row)) continue;
                    headerRow = row.getRowNum();
                    for (Cell cell : row) headers.put(cell.getColumnIndex(), formatter.formatCellValue(cell).trim());
                    break;
                }
                java.util.TreeMap<Integer, List<String>> values = new java.util.TreeMap<>();
                headers.forEach((column, header) -> { if (!header.isEmpty()) values.put(column, new ArrayList<>()); });
                int sampled = 0;
                if (headerRow >= 0) {
                    for (Row row : sheet) {
                        if (row.getRowNum() <= headerRow) continue;
                        if (sampled >= maxRows) break;
                        sampled++;
                        for (Cell cell : row) {
                            String text = sampleText(cell);
                            if (text == null || text.isBlank()) continue;
                            values.computeIfAbsent(cell.getColumnIndex(), c -> new ArrayList<>()).add(text);
                        }
                    }
                }
                List<ColumnSample> columns = new ArrayList<>();
                String label = sheet.getSheetName();
                for (Map.Entry<Integer, List<String>> column : values.entrySet()) {
                    String name = columnName(headers, column.getKey());
                    columns.add(new ColumnSample(column.getKey(), name, label + "." + name, column.getValue()));
                }
                sheets.add(new SheetSample(label, hidden, sampled, columns));
            }
        }
        return sheets;
    }

    /** The text {@link #mask} passes to the rules for a cell, or null for blanks, booleans and errors. */
    private static String sampleText(Cell cell) {
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    LocalDateTime dateTime = cell.getLocalDateTimeCellValue();
                    yield dateTime.toLocalTime().equals(LocalTime.MIDNIGHT) ? dateTime.toLocalDate().toString() : dateTime.toString();
                }
                yield numberText(cell.getNumericCellValue());
            }
            default -> null;
        };
    }

    // ------------------------------------------------------------------ what the rebuild leaves out

    private void inventory() {
        if (source instanceof XSSFWorkbook xssf) {
            try {
                for (PackagePart part : xssf.getPackage().getParts()) {
                    String type = part.getContentType().toLowerCase(Locale.ROOT);
                    String name = part.getPartName().getName().toLowerCase(Locale.ROOT);
                    if (type.contains("pivot")) notCopied.add("pivot tables");
                    else if (type.contains("drawingml.chart") || type.contains("chartsheet")) notCopied.add("charts");
                    else if (type.startsWith("image/")) notCopied.add("images");
                    else if (type.contains("externallink")) notCopied.add("external links");
                    else if (type.contains("spreadsheetml.table+xml")) notCopied.add("table definitions (cell data kept)");
                    else if (type.contains("oleobject") || name.contains("/embeddings/")) notCopied.add("embedded objects");
                    else if (type.contains("activex") || type.contains("ms-excel.controlproperties")) notCopied.add("form controls");
                    else if (type.contains("connections") || type.contains("querytable")) notCopied.add("data connections");
                    else if (type.contains("slicer") || type.contains("timeline")) notCopied.add("slicers");
                    else if (type.contains("vbaproject")) notCopied.add("macros");
                    else if (name.startsWith("/customxml/")) notCopied.add("custom XML");
                    else if (type.contains("custom-properties")) notCopied.add("custom document properties");
                    else if (type.contains("threadedcomment") || type.contains("person+xml")) notCopied.add("threaded-comment metadata (note text kept)");
                }
            } catch (InvalidFormatException e) {
                throw ApiException.bad("The workbook package could not be read: " + e.getMessage());
            }
        } else if (source instanceof HSSFWorkbook hssf) {
            if (!hssf.getAllPictures().isEmpty()) notCopied.add("images");
            if (hssf.getDirectory().hasEntry("_VBA_PROJECT_CUR")) notCopied.add("macros");
        }
        for (int i = 0; i < source.getNumberOfSheets(); i++) {
            Sheet sheet = source.getSheetAt(i);
            if (sheet instanceof XSSFChartSheet) continue;
            if (!sheet.getDataValidations().isEmpty()) notCopied.add("data validation");
            if (sheet.getSheetConditionalFormatting().getNumConditionalFormattings() > 0) notCopied.add("conditional formatting");
            if (sheet instanceof XSSFSheet xssfSheet) {
                XSSFDrawing drawing = xssfSheet.getDrawingPatriarch();
                if (drawing != null && !drawing.getShapes().isEmpty()) notCopied.add("shapes and text boxes");
            } else if (sheet.getDrawingPatriarch() instanceof HSSFPatriarch patriarch) {
                for (HSSFShape shape : patriarch.getChildren()) {
                    if (!(shape instanceof HSSFComment)) { notCopied.add("charts, shapes and text boxes"); break; }
                }
            }
        }
    }

    private String note() {
        List<String> parts = new ArrayList<>();
        parts.add("Rebuilt as a masked .xlsx workbook (cells, formulas, formatting, notes, links); document properties reset");
        if (!notCopied.isEmpty()) parts.add("not copied: " + String.join(", ", notCopied));
        if (formulasReplaced > 0) parts.add(formulasReplaced + " formula(s) replaced by masked values");
        if (sheetsRenamed > 0) parts.add(sheetsRenamed + " sheet name(s) masked");
        if (namesSkipped > 0) parts.add(namesSkipped + " defined name(s) not copied");
        if (fileLinksRemoved > 0) parts.add(fileLinksRemoved + " link(s) to local files removed");
        if (linksRemoved > 0) parts.add(linksRemoved + " link(s) removed (invalid after masking or pointing at a masked sheet)");
        String note = String.join("; ", parts) + ".";
        return note.length() > 700 ? note.substring(0, 697) + "..." : note;
    }

    // ------------------------------------------------------------------------------- structure

    private String sheetName(String original, Set<String> used) {
        String masked = maskText(original, "$sheet");
        String name = masked.equals(original) ? original : WorkbookUtil.createSafeSheetName(masked);
        if (!name.equals(original)) sheetsRenamed++;
        String candidate = name;
        for (int n = 2; used.contains(candidate.toLowerCase(Locale.ROOT)); n++) {
            String suffix = " (" + n + ")";
            candidate = name.substring(0, Math.min(name.length(), 31 - suffix.length())) + suffix;
        }
        used.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }

    /**
     * The formula parser accepts a reference to a sheet that does not exist, so a formula, name or
     * link pointing at a masked or dropped sheet would keep the original sheet name in the output.
     */
    private void dropSheetName(String name) {
        String quoted = "'" + name.replace("'", "''") + "'";
        droppedSheetReferences.add(Pattern.compile("(?<![A-Za-z0-9_.])(?:" + Pattern.quote(name) + "|" + Pattern.quote(quoted) + ")[!:]",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    private boolean referencesDroppedSheet(String formula) {
        if (formula == null) return false;
        for (Pattern reference : droppedSheetReferences) if (reference.matcher(formula).find()) return true;
        return false;
    }

    private void copyNames(Map<Integer, Integer> sheetIndex) {
        for (Name name : source.getAllNames()) {
            String nameName = name.getNameName();
            if (nameName == null || nameName.startsWith("_xlnm.") || name.isFunctionName()) continue;
            String refersTo;
            try { refersTo = name.getRefersToFormula(); } catch (RuntimeException e) { refersTo = null; }
            if (name.isHidden() || refersTo == null || !reusableFormula(refersTo) || referencesDroppedSheet(refersTo)) {
                namesSkipped++;
                continue;
            }
            XSSFName copy = null;
            try {
                copy = target.createName();
                copy.setNameName(nameName);
                if (name.getSheetIndex() >= 0) {
                    Integer index = sheetIndex.get(name.getSheetIndex());
                    if (index == null) throw new IllegalStateException("sheet not copied");
                    copy.setSheetIndex(index);
                }
                copy.setRefersToFormula(refersTo);
            } catch (RuntimeException e) {
                if (copy != null) target.removeName(copy);
                namesSkipped++;
            }
        }
    }

    private void copySheet(Sheet sheet, XSSFSheet copy) {
        String label = sheet.getSheetName();
        copy.setDefaultColumnWidth(sheet.getDefaultColumnWidth());
        copy.setDefaultRowHeight(sheet.getDefaultRowHeight());
        copy.setDisplayGridlines(sheet.isDisplayGridlines());
        copy.setRightToLeft(sheet.isRightToLeft());

        int lastColumn = 0;
        for (Row row : sheet) lastColumn = Math.max(lastColumn, row.getLastCellNum());
        for (int c = 0; c < lastColumn; c++) {
            copy.setColumnWidth(c, sheet.getColumnWidth(c));
            if (sheet.isColumnHidden(c)) copy.setColumnHidden(c, true);
            CellStyle columnStyle = sheet.getColumnStyle(c);
            if (columnStyle != null) copy.setDefaultColumnStyle(c, style(columnStyle));
        }

        Map<Integer, String> headers = new HashMap<>();
        int headerRow = -1;
        for (Row row : sheet) {
            if (!hasContent(row)) continue;
            headerRow = row.getRowNum();
            for (Cell cell : row) headers.put(cell.getColumnIndex(), formatter.formatCellValue(cell).trim());
            break;
        }

        for (Row row : sheet) {
            XSSFRow targetRow = copy.createRow(row.getRowNum());
            boolean customHeight = row instanceof XSSFRow xssfRow
                    ? xssfRow.getCTRow().isSetHt() : row.getHeight() != sheet.getDefaultRowHeight();
            if (customHeight) targetRow.setHeight(row.getHeight());
            if (row.getZeroHeight()) targetRow.setZeroHeight(true);
            if (row.isFormatted() && row.getRowStyle() != null) targetRow.setRowStyle(style(row.getRowStyle()));
            for (Cell cell : row) {
                XSSFCell targetCell = targetRow.createCell(cell.getColumnIndex());
                if (cell.getCellStyle() != null) targetCell.setCellStyle(style(cell.getCellStyle()));
                String selector = row.getRowNum() == headerRow
                        ? label + ".$header" : label + "." + columnName(headers, cell.getColumnIndex());
                copyValue(cell, targetCell, selector);
            }
            rowListener.rowDone(++rows);
        }

        for (CellRangeAddress region : sheet.getMergedRegions()) copy.addMergedRegionUnsafe(region);
        PaneInformation pane = sheet.getPaneInformation();
        if (pane != null && pane.isFreezePane()) {
            copy.createFreezePane(pane.getVerticalSplitPosition(), pane.getHorizontalSplitPosition(),
                    pane.getVerticalSplitLeftColumn(), pane.getHorizontalSplitTopRow());
        }
        if (sheet instanceof XSSFSheet xssfSheet) {
            CTAutoFilter filter = xssfSheet.getCTWorksheet().getAutoFilter();
            if (filter != null && filter.getRef() != null) {
                try { copy.setAutoFilter(CellRangeAddress.valueOf(filter.getRef())); } catch (RuntimeException ignored) { }
            }
        }
        copyHeaderFooter(sheet.getHeader(), copy.getHeader(), label + ".header");
        copyHeaderFooter(sheet.getFooter(), copy.getFooter(), label + ".footer");
        copyComments(sheet, copy, label);
        copyHyperlinks(sheet, copy, label);
    }

    private XSSFCellStyle style(CellStyle from) {
        return styles.computeIfAbsent(from.getIndex(), index -> {
            XSSFCellStyle style = target.createCellStyle();
            if (from instanceof XSSFCellStyle) {
                style.cloneStyleFrom(from);
            } else {
                // Legacy .xls styles cannot be cloned across formats; copy the visible properties.
                style.setDataFormat(target.createDataFormat().getFormat(from.getDataFormatString()));
                style.setAlignment(from.getAlignment());
                style.setVerticalAlignment(from.getVerticalAlignment());
                style.setWrapText(from.getWrapText());
                style.setIndention(from.getIndention());
                style.setRotation(from.getRotation());
                style.setBorderTop(from.getBorderTop());
                style.setBorderBottom(from.getBorderBottom());
                style.setBorderLeft(from.getBorderLeft());
                style.setBorderRight(from.getBorderRight());
                style.setTopBorderColor(from.getTopBorderColor());
                style.setBottomBorderColor(from.getBottomBorderColor());
                style.setLeftBorderColor(from.getLeftBorderColor());
                style.setRightBorderColor(from.getRightBorderColor());
                style.setFillPattern(from.getFillPattern());
                style.setFillForegroundColor(from.getFillForegroundColor());
                style.setFillBackgroundColor(from.getFillBackgroundColor());
                style.setLocked(from.getLocked());
                style.setHidden(from.getHidden());
                style.setFont(font(from.getFontIndex()));
            }
            return style;
        });
    }

    private XSSFFont font(int index) {
        return fonts.computeIfAbsent(index, i -> {
            Font from = source.getFontAt(i);
            XSSFFont font = target.createFont();
            font.setFontName(from.getFontName());
            font.setFontHeight(from.getFontHeight());
            font.setBold(from.getBold());
            font.setItalic(from.getItalic());
            font.setUnderline(from.getUnderline());
            font.setStrikeout(from.getStrikeout());
            font.setTypeOffset(from.getTypeOffset());
            font.setColor(from.getColor());
            return font;
        });
    }

    private static boolean hasContent(Row row) {
        for (Cell cell : row) {
            if (cell.getCellType() == CellType.BLANK) continue;
            if (cell.getCellType() == CellType.STRING && cell.getStringCellValue().isBlank()) continue;
            return true;
        }
        return false;
    }

    private static String columnName(Map<Integer, String> headers, int column) {
        String header = headers.get(column);
        return header == null || header.isEmpty() ? "column_" + (column + 1) : header;
    }

    // ---------------------------------------------------------------------------------- values

    private void copyValue(Cell from, XSSFCell to, String selector) {
        switch (from.getCellType()) {
            case STRING -> to.setCellValue(maskText(from.getStringCellValue(), selector));
            case NUMERIC -> writeNumeric(from, to, selector);
            case BOOLEAN -> to.setCellValue(from.getBooleanCellValue());
            case ERROR -> to.setCellErrorValue(FormulaError.forInt(from.getErrorCellValue()));
            case FORMULA -> formulas.add(new PendingFormula(from, to, selector));
            default -> { }
        }
    }

    /** Numbers and dates are masked through their text form and written back with their type when possible. */
    private void writeNumeric(Cell from, XSSFCell to, String selector) {
        double value = from.getNumericCellValue();
        if (DateUtil.isCellDateFormatted(from)) {
            LocalDateTime dateTime = from.getLocalDateTimeCellValue();
            String text = dateTime.toLocalTime().equals(LocalTime.MIDNIGHT) ? dateTime.toLocalDate().toString() : dateTime.toString();
            String masked = maskText(text, selector);
            if (masked.equals(text)) to.setCellValue(value);
            else {
                LocalDateTime parsed = parseDate(masked.trim());
                if (parsed != null) to.setCellValue(parsed); else to.setCellValue(masked);
            }
            return;
        }
        writeNumber(value, to, selector);
    }

    private void writeNumber(double value, XSSFCell to, String selector) {
        String text = numberText(value);
        String masked = maskText(text, selector);
        if (masked.equals(text)) { to.setCellValue(value); return; }
        String trimmed = masked.trim();
        if (trimmed.matches("-?\\d{1,15}(\\.\\d+)?")) to.setCellValue(Double.parseDouble(trimmed));
        else to.setCellValue(masked);
    }

    static String numberText(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return Double.toString(value);
        if (value == Math.rint(value) && Math.abs(value) < 1e15) return Long.toString((long) value);
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static LocalDateTime parseDate(String text) {
        try {
            return text.length() <= 10 ? LocalDate.parse(text).atStartOfDay() : LocalDateTime.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private String maskText(String text, String selector) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        chars += text.length();
        if (chars > maxChars) {
            throw ApiException.bad("Workbook text exceeds the configured extraction safety limit; split the workbook or raise the reviewed limit");
        }
        String masked = masker.mask(text, selector);
        return masked == null ? "" : masked;
    }

    // -------------------------------------------------------------------------------- formulas

    /**
     * Formulas are set on the rebuilt workbook and evaluated against the masked cells, so cached
     * results never come from source data. A formula with text or long-number literals would carry
     * those literals into the output, so it is replaced by its result, masked with its column's
     * rules. Formulas that cannot be rebuilt (external workbooks, removed tables, sheets or names,
     * array formulas) are replaced by their cached source result, masked the same way.
     */
    private void applyFormulas() {
        if (formulas.isEmpty()) return;
        List<PendingFormula> reusable = new ArrayList<>();
        List<PendingFormula> literal = new ArrayList<>();
        for (PendingFormula pending : formulas) {
            if (pending.source().isPartOfArrayFormulaGroup()) { cachedResultAsValue(pending); continue; }
            String formula;
            try {
                formula = pending.source().getCellFormula();
                if (referencesDroppedSheet(formula)) throw new IllegalStateException("references a sheet that was not copied");
                pending.target().setCellFormula(formula);
            } catch (RuntimeException e) {
                cachedResultAsValue(pending);
                continue;
            }
            (reusableFormula(formula) ? reusable : literal).add(pending);
        }
        XSSFFormulaEvaluator evaluator = target.getCreationHelper().createFormulaEvaluator();
        for (PendingFormula pending : literal) {
            CellValue value;
            try { value = evaluator.evaluate(pending.target()); } catch (RuntimeException e) { value = null; }
            pending.target().removeFormula();
            if (value == null) cachedResultAsValue(pending);
            else { writeEvaluated(value, pending); formulasReplaced++; }
        }
        evaluator.clearAllCachedResultValues();
        for (PendingFormula pending : reusable) {
            try { evaluator.evaluateFormulaCell(pending.target()); } catch (RuntimeException ignored) {
                // Left without a cached result; the workbook is flagged for full recalculation on open.
            }
            formulasKept++;
        }
    }

    private void writeEvaluated(CellValue value, PendingFormula pending) {
        XSSFCell to = pending.target();
        switch (value.getCellType()) {
            case STRING -> to.setCellValue(maskText(value.getStringValue(), pending.selector()));
            case NUMERIC -> {
                to.setCellValue(value.getNumberValue());
                writeNumeric(to, to, pending.selector());
            }
            case BOOLEAN -> to.setCellValue(value.getBooleanValue());
            case ERROR -> to.setCellErrorValue(FormulaError.forInt(value.getErrorValue()));
            default -> to.setBlank();
        }
    }

    private void cachedResultAsValue(PendingFormula pending) {
        Cell from = pending.source();
        XSSFCell to = pending.target();
        if (to.getCellType() == CellType.FORMULA) to.removeFormula();
        switch (from.getCachedFormulaResultType()) {
            case STRING -> to.setCellValue(maskText(from.getStringCellValue(), pending.selector()));
            case NUMERIC -> writeNumeric(from, to, pending.selector());
            case BOOLEAN -> to.setCellValue(from.getBooleanCellValue());
            case ERROR -> to.setCellErrorValue(FormulaError.forInt(from.getErrorCellValue()));
            default -> to.setBlank();
        }
        formulasReplaced++;
    }

    /** No text literal, no external or structured reference, no long number that could be an identifier. */
    static boolean reusableFormula(String formula) {
        return formula.indexOf('"') < 0 && formula.indexOf('[') < 0 && !LONG_DIGITS.matcher(formula).find();
    }

    // ---------------------------------------------------------------- notes, links, header/footer

    private void copyComments(Sheet sheet, XSSFSheet copy, String label) {
        Map<CellAddress, ? extends Comment> comments = sheet.getCellComments();
        if (comments.isEmpty()) return;
        XSSFDrawing drawing = copy.createDrawingPatriarch();
        CreationHelper helper = target.getCreationHelper();
        for (Map.Entry<CellAddress, ? extends Comment> entry : comments.entrySet()) {
            Comment comment = entry.getValue();
            CellAddress at = entry.getKey();
            String text = comment.getString() == null ? "" : comment.getString().getString();
            String author = comment.getAuthor() == null ? "" : comment.getAuthor().strip();
            // Excel starts a note with "Author Name:"; the author is a person and no value rule would catch it.
            if (author.length() >= 2) text = text.replace(author, NOTE_AUTHOR_REPLACEMENT);
            String masked = maskText(text, label + ".comment");
            ClientAnchor anchor = helper.createClientAnchor();
            anchor.setCol1(at.getColumn() + 1); anchor.setCol2(at.getColumn() + 4);
            anchor.setRow1(at.getRow()); anchor.setRow2(at.getRow() + 4);
            XSSFComment note = drawing.createCellComment(anchor);
            note.setString(helper.createRichTextString(masked));
            note.setAuthor(OUTPUT_AUTHOR);
            note.setVisible(comment.isVisible());
            XSSFRow row = copy.getRow(at.getRow()) == null ? copy.createRow(at.getRow()) : copy.getRow(at.getRow());
            XSSFCell cell = row.getCell(at.getColumn()) == null ? row.createCell(at.getColumn()) : row.getCell(at.getColumn());
            cell.setCellComment(note);
        }
    }

    private void copyHyperlinks(Sheet sheet, XSSFSheet copy, String label) {
        for (Hyperlink link : sheet.getHyperlinkList()) {
            if (link.getType() == HyperlinkType.FILE) { fileLinksRemoved++; continue; }
            String address = link.getAddress();
            if (address == null || address.isBlank()) continue;
            if (link.getType() == HyperlinkType.DOCUMENT && referencesDroppedSheet(address)) { linksRemoved++; continue; }
            try {
                XSSFHyperlink masked = target.getCreationHelper().createHyperlink(link.getType());
                masked.setAddress(maskText(address, label + ".hyperlink"));
                if (link instanceof XSSFHyperlink xssfLink && xssfLink.getTooltip() != null) {
                    masked.setTooltip(maskText(xssfLink.getTooltip(), label + ".hyperlink"));
                }
                masked.setFirstRow(link.getFirstRow()); masked.setLastRow(link.getLastRow());
                masked.setFirstColumn(link.getFirstColumn()); masked.setLastColumn(link.getLastColumn());
                copy.addHyperlink(masked);
            } catch (IllegalArgumentException e) {
                linksRemoved++;
            }
        }
    }

    private void copyHeaderFooter(HeaderFooter from, HeaderFooter to, String selector) {
        if (from == null || to == null) return;
        if (!isBlank(from.getLeft())) to.setLeft(maskText(from.getLeft(), selector));
        if (!isBlank(from.getCenter())) to.setCenter(maskText(from.getCenter(), selector));
        if (!isBlank(from.getRight())) to.setRight(maskText(from.getRight(), selector));
    }

    private static boolean isBlank(String value) { return value == null || value.isBlank(); }
}
