package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.util.PiiPatterns;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipInputStream;

/** Offline decisions on existing findings only; no source samples or source/target writes. */
@Service
public class DiscoveryReviewWorkbookService {
    static final int MAX_ROWS = 5000, MAX_BYTES = 2 * 1024 * 1024;
    static final List<String> HEADERS = List.of("Finding ID", "Source ID", "Schema", "Table", "Column",
            "Revision", "Detected PII type", "Current status", "Confidence", "Evidence", "Review scope",
            "Decision", "Reviewed PII type", "Reviewer comment");
    private final ClassificationRepository repo;
    private final DiscoveryService discovery;
    private final DataSourceService sources;
    private final AuditService audit;
    private final ObjectMapper json = new ObjectMapper();
    public DiscoveryReviewWorkbookService(ClassificationRepository repo, DiscoveryService discovery,
                                         DataSourceService sources, AuditService audit) {
        this.repo=repo; this.discovery=discovery; this.sources=sources; this.audit=audit;
    }
    public record Export(String fileName, String contentBase64, int rows) {}
    public record Change(int row, long id, String table, String column, String fromStatus, String toStatus,
                         String fromType, String toType, String comment, String revision) {}
    public record Preview(String digest, int rows, List<Change> changes, List<String> errors, boolean applied) {}

    @Transactional
    public Export export(Long source, String schema, List<Long> ids) {
        sources.get(source);
        if (ids == null || ids.isEmpty() || ids.size()>MAX_ROWS || new HashSet<>(ids).size()!=ids.size())
            throw ApiException.bad("Select 1–5000 distinct findings for review.");
        List<ClassificationEntity> findings=repo.findAllById(ids);
        if(findings.size()!=ids.size()) throw ApiException.bad("Some findings no longer exist. Refresh first.");
        for(var e:findings) scope(e,source,schema);
        findings.sort(Comparator.comparing(ClassificationEntity::getTableName).thenComparing(ClassificationEntity::getColumnName));
        try(XSSFWorkbook book=new XSSFWorkbook(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            Sheet sheet=book.createSheet("PII review");
            CellStyle header=book.createCellStyle(); Font font=book.createFont(); font.setBold(true);header.setFont(font);
            CellStyle editable=book.createCellStyle(); editable.setFillForegroundColor(IndexedColors.LIGHT_YELLOW.getIndex());
            editable.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            Row head=sheet.createRow(0);
            for(int col=0;col<HEADERS.size();col++) { head.createCell(col).setCellValue(HEADERS.get(col));head.getCell(col).setCellStyle(header); }
            // Append informational columns without shifting the signed review/import fields.
            List<String> extraHeaders=List.of("Data type", "Declared size", "PII assessment");
            for(int col=0;col<extraHeaders.size();col++) {
                head.createCell(14+col).setCellValue(extraHeaders.get(col));head.getCell(14+col).setCellStyle(header);
            }
            Map<String,List<Map<String,Object>>> metadata=new LinkedHashMap<>();
            for(var e:findings) if(!metadata.containsKey(e.getTableName()))
                metadata.put(e.getTableName(),sources.columns(source,schema,e.getTableName()));
            int index=1;
            for(var e:findings) {
                Row row=sheet.createRow(index++);
                List<String> values=List.of(e.getId().toString(),source.toString(),nz(e.getSchemaName()),e.getTableName(),e.getColumnName(),
                        revision(e),e.getPiiType(),e.getStatus(),Double.toString(e.getConfidence()),nz(e.getEvidence()),
                        structured(e)?"WHOLE STRUCTURED COLUMN — type locked":"SCALAR COLUMN", "KEEP",e.getPiiType(),nz(e.getReviewNote()));
                for(int col=0;col<values.size();col++) {
                    row.createCell(col,CellType.STRING).setCellValue(values.get(col));
                    if(col>=11)row.getCell(col).setCellStyle(editable);
                }
                var column=metadata.get(e.getTableName()).stream()
                        .filter(c->e.getColumnName().equals(c.get("column"))).findFirst().orElse(Map.of());
                row.createCell(14).setCellValue(nz(e.getDataType()));
                row.createCell(15).setCellValue(Objects.toString(column.get("size"),"UNKNOWN"));
                row.createCell(16).setCellValue(assessment(e));
            }
            sheet.createFreezePane(5,1); sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0,index-1,0,16));
            for(int col=0;col<17;col++)sheet.setColumnWidth(col,(col==9||col==13?60:col==5?18:25)*256);
            Sheet inventory=book.createSheet("Table column inventory");
            List<String> inventoryHeaders=List.of("Schema","Table","Column","Data type","Declared size","PII assessment","PII category","Review status");
            Row inventoryHead=inventory.createRow(0);
            for(int col=0;col<inventoryHeaders.size();col++){inventoryHead.createCell(col).setCellValue(inventoryHeaders.get(col));inventoryHead.getCell(col).setCellStyle(header);inventory.setColumnWidth(col,28*256);}
            List<ClassificationEntity> allFindings=repo.findByDataSourceIdAndSchemaName(source,schema);
            int inventoryIndex=1;
            for(var table:metadata.entrySet()) for(var column:table.getValue()) {
                if(inventoryIndex>MAX_ROWS)throw ApiException.bad("Table inventory exceeds 5000 columns. Export fewer tables at a time.");
                String name=Objects.toString(column.get("column"),"");
                var finding=allFindings.stream().filter(e->table.getKey().equals(e.getTableName())&&name.equals(e.getColumnName())).findFirst().orElse(null);
                List<String> values=List.of(nz(schema),table.getKey(),name,Objects.toString(column.get("type"),"UNKNOWN"),
                        Objects.toString(column.get("size"),"UNKNOWN"),finding==null?"NOT CLASSIFIED":assessment(finding),
                        finding==null?"":finding.getPiiType(),finding==null?"NO FINDING":finding.getStatus());
                Row row=inventory.createRow(inventoryIndex++);for(int col=0;col<values.size();col++)row.createCell(col,CellType.STRING).setCellValue(values.get(col));
            }
            inventory.createFreezePane(3,1);
            var helper=sheet.getDataValidationHelper();
            var validation=helper.createValidation(helper.createExplicitListConstraint(new String[]{"KEEP","PII","NOT_PII","REVIEW"}),
                    new CellRangeAddressList(1,index-1,11,11));
            validation.setShowErrorBox(true);validation.createErrorBox("Choose a decision","KEEP, PII, NOT_PII or REVIEW");sheet.addValidationData(validation);
            Sheet instructions=book.createSheet("Instructions");
            String[] lines={"Edit yellow cells on PII review. Keep the ID, source, schema, table, column and revision unchanged.",
                    "KEEP: ignore row. PII: approve finding. NOT_PII: reject finding. REVIEW: return to suggested/unresolved.",
                    "Reviewed PII type: use an exact type from PII types. Correcting a type resets its suggested masking rule to the type default.",
                    "Structured columns: decision applies to every nested field. Type changes are blocked; use the online field review for individual paths.",
                    "Comments are optional. Do not put source values or credentials here. No source-data samples are exported.",
                    "Save as .xlsx, upload, inspect preview, then Apply. Existing policies and source/target data are not modified.",
                    "Stale or invalid rows block the entire import. Deleted rows are ignored; added findings are not supported. Refresh and re-export after a rescan.",
                    "Maximum 5000 findings and 2 MB uploaded XLSX. CSV reports are separate and cannot be imported here.",
                    "Rejected manual marks are removed, matching online review; their review event is recorded in the audit trail.",
                    "Data type, declared size and PII assessment are informational. Declared size is JDBC column size (characters or numeric precision), not observed value length.",
                    "Table column inventory includes every current column in the tables selected for this export, not every table in the schema. It uses current metadata and current findings, not a historical scan snapshot.",
                    "NOT CLASSIFIED means no finding exists; it does not prove the column was scanned or contains no PII. NO means a reviewer rejected the finding; REVIEW means it is unconfirmed.",
                    "Inventory edits are not imported. Mark previously unclassified columns in online column review, then export them for offline decisions."};
            for(int i=0;i<lines.length;i++)instructions.createRow(i).createCell(0).setCellValue(lines[i]);instructions.setColumnWidth(0,120*256);
            Sheet types=book.createSheet("PII types");int t=0;for(String type:discovery.piiTypeCatalog())types.createRow(t++).createCell(0).setCellValue(type);
            types.setColumnWidth(0,35*256);book.write(out);
            if(out.size()>MAX_BYTES)throw ApiException.bad("Workbook exceeds the 2 MB import limit. Export fewer tables or findings.");
            audit.log(actor(),"DISCOVERY_REVIEW_EXPORTED","source="+source+", findings="+findings.size());
            return new Export("pii-review-"+source+".xlsx",Base64.getEncoder().encodeToString(out.toByteArray()),findings.size());
        } catch(IOException e) { throw ApiException.bad("Could not create the review workbook."); }
    }
    private static String assessment(ClassificationEntity finding) {
        return switch(finding.getStatus()){case "APPROVED"->"YES";case "REJECTED"->"NO (REVIEWER DECISION)";default->"REVIEW";};
    }

    @Transactional
    public Preview importWorkbook(Long source,String schema,byte[] bytes,boolean apply,String previewDigest) {
        sources.get(source);
        checkZip(bytes);
        String digest=hash(bytes);
        if(apply&&!digest.equals(previewDigest))throw ApiException.bad("Preview this exact workbook before applying it.");
        List<Change> changes=new ArrayList<>(); List<String> errors=new ArrayList<>(); int count=0;
        Set<Long> seen=new HashSet<>();Set<String> allowed=new HashSet<>(discovery.piiTypeCatalog());
        try(XSSFWorkbook book=new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if(book.isMacroEnabled()||!book.getExternalLinksTable().isEmpty())throw ApiException.bad("Macros and external workbook links are not supported.");
            Sheet sheet=book.getSheet("PII review");
            if(sheet==null||sheet.getLastRowNum()>MAX_ROWS)throw ApiException.bad("Missing PII review sheet or more than 5000 rows.");
            for(int col=0;col<HEADERS.size();col++)if(!HEADERS.get(col).equals(cell(sheet.getRow(0),col)))throw ApiException.bad("Workbook headers changed. Download a new review workbook.");
            for(int rowNum=1;rowNum<=sheet.getLastRowNum();rowNum++) {
                Row row=sheet.getRow(rowNum);if(row==null)continue;
                try {
                    boolean blank=true;for(int col=0;col<14;col++)if(!cell(row,col).isBlank())blank=false;
                    if(blank)continue;count++;
                    long id=Long.parseLong(cell(row,0));
                    if(!seen.add(id))throw ApiException.bad("Duplicate finding ID");
                    String decision=cell(row,11).trim().toUpperCase(Locale.ROOT);
                    if(!Set.of("KEEP","PII","NOT_PII","REVIEW").contains(decision))throw ApiException.bad("Decision must be KEEP, PII, NOT_PII or REVIEW");
                    if("KEEP".equals(decision))continue;
                    var e=repo.findById(id).orElseThrow(()->ApiException.bad("Finding no longer exists"));
                    scope(e,source,schema);
                    if(!source.toString().equals(cell(row,1))||!nz(e.getSchemaName()).equals(cell(row,2))||!e.getTableName().equals(cell(row,3))||!e.getColumnName().equals(cell(row,4)))
                        throw ApiException.bad("Finding identity columns were changed or source/schema does not match");
                    if(!revision(e).equals(cell(row,5)))throw ApiException.bad("Finding changed since export; re-export and review it again");
                    String type=cell(row,12).trim().toUpperCase(Locale.ROOT);
                    if(structured(e)&&!type.equals(e.getPiiType()))throw ApiException.bad("Edit nested PII types in online field review");
                    if(!type.equals(e.getPiiType())&&!allowed.contains(type))throw ApiException.bad("Unknown PII type; see PII types sheet");
                    String status=switch(decision){case "PII"->"APPROVED";case "NOT_PII"->"REJECTED";default->"SUGGESTED";};
                    changes.add(new Change(rowNum+1,id,e.getTableName(),e.getColumnName(),e.getStatus(),status,e.getPiiType(),type,cell(row,13),cell(row,5)));
                }catch(Exception ex){errors.add("Row "+(rowNum+1)+": "+(ex instanceof NumberFormatException?"Invalid finding ID":ex.getMessage()));}
            }
        }catch(ApiException e){throw e;}
        catch(IOException | org.apache.poi.ooxml.POIXMLException | org.apache.poi.openxml4j.exceptions.InvalidOperationException e){throw ApiException.bad("Unreadable XLSX workbook. Save the exported file as .xlsx and retry.");}
        if(apply&&!errors.isEmpty())throw ApiException.bad("Nothing applied. "+String.join("; ",errors.subList(0,Math.min(10,errors.size()))));
        if(apply) {
            for(Change change:changes) {
                var e=repo.findById(change.id()).orElseThrow(()->ApiException.conflict("Finding was removed"));
                if(!revision(e).equals(change.revision()))throw ApiException.conflict("Finding changed; preview again");
                boolean typeChanged=!e.getPiiType().equals(change.toType());
                if(typeChanged)e.setPiiType(change.toType());
                String fn=typeChanged?DiscoveryService.typeSafeFunction(PiiPatterns.SUGGESTED.getOrDefault(change.toType(),"FORMAT_PRESERVE"),e.getDataType()):null;
                var saved=discovery.updateClassification(change.id(),change.toStatus(),fn,null,null);
                if(!"REMOVED".equals(saved.getStatus())) {
                    saved.setReviewNote(change.comment());saved.setReviewedBy(actor());saved.setReviewedAt(Instant.now());repo.save(saved);
                }
            }
            repo.flush(); // optimistic versions fail the entire transaction if another reviewer changed a finding
            String reviewer=actor();
            Runnable record=()-> {
                for(Change change:changes) audit.log(reviewer,"DISCOVERY_REVIEW_ROW_APPLIED",toJson(change));
                audit.log(reviewer,"DISCOVERY_REVIEW_IMPORTED","source="+source+", rows="+changes.size()+", sha256="+digest);
            };
            if(org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit(){record.run();}
                    });
            } else record.run();
        }
        return new Preview(digest,count,List.copyOf(changes),List.copyOf(errors),apply);
    }
    private static String cell(Row row,int col) {
        Cell c=row==null?null:row.getCell(col);if(c==null||c.getCellType()==CellType.BLANK)return "";
        if(c.getCellType()!=CellType.STRING)throw ApiException.bad("Cells must be text; formulas and numeric identity cells are not accepted");
        String value=c.getStringCellValue();if(value.length()>2000)throw ApiException.bad("Cell exceeds 2000 characters");return value;
    }
    private static void scope(ClassificationEntity e,Long source,String schema) {
        if(!Objects.equals(source,e.getDataSourceId())||!nz(schema).equals(nz(e.getSchemaName())))throw ApiException.bad("Finding is outside the selected source/schema");
    }
    static String revision(ClassificationEntity e) {
        return hash(String.join("\u0000",String.valueOf(e.getId()),String.valueOf(e.getReviewVersion()),String.valueOf(e.getDiscoveredAt()),
                nz(e.getPiiType()),nz(e.getStatus()),nz(e.getSuggestedFunction()),nz(e.getSuggestedParam1()),nz(e.getSuggestedParam2()),
                nz(e.getStructuredReview()),nz(e.getDataType()),nz(e.getEvidence()),nz(e.getReviewNote())).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static void checkZip(byte[] bytes) {
        if(bytes==null||bytes.length==0||bytes.length>MAX_BYTES)throw ApiException.bad("Upload an XLSX workbook of at most 2 MB.");
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer=new byte[8192];long total=0;int entries=0;
            while(zip.getNextEntry()!=null) { if(++entries>200)throw ApiException.bad("Workbook has too many ZIP entries");int n;
                while((n=zip.read(buffer))!=-1){total+=n;if(total>20*1024*1024)throw ApiException.bad("Workbook expands beyond 20 MB");} }
            if(entries==0)throw ApiException.bad("The uploaded file is not an XLSX workbook");
        }catch(IOException e){throw ApiException.bad("Invalid XLSX archive");}
    }
    private String toJson(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private static String hash(byte[] value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}catch(Exception e){throw new IllegalStateException(e);}}
    private static String nz(String value){return value==null?"":value;}
    private static boolean structured(ClassificationEntity e){return e.isPathReviewRequired()||!StructuredReviewCodec.decode(e.getStructuredReview()).isEmpty();}
    private static String actor(){return AccessContext.current().map(p->p.username()).orElse("system");}
}
