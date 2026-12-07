package io.forgetdm.discovery;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DiscoveryReviewWorkbookTest {
    ClassificationRepository repo=mock(ClassificationRepository.class);
    DiscoveryService discovery=mock(DiscoveryService.class);
    DataSourceService sources=mock(DataSourceService.class);
    AuditService audit=mock(AuditService.class);
    DiscoveryReviewWorkbookService service=new DiscoveryReviewWorkbookService(repo,discovery,sources,audit);
    ClassificationEntity finding;
    @BeforeEach void setup() {
        finding=new ClassificationEntity();ReflectionTestUtils.setField(finding,"id",11L);
        finding.setDataSourceId(7L);finding.setSchemaName("demo");finding.setTableName("people");finding.setColumnName("ref_num");
        finding.setPiiType("EMAIL");finding.setDataType("VARCHAR");finding.setSampleValue("private@example.test");
        when(repo.findAllById(any())).thenAnswer(i->new ArrayList<>(List.of(finding)));
        when(repo.findById(11L)).thenReturn(Optional.of(finding));
        when(repo.findByDataSourceIdAndSchemaName(7L,"demo")).thenReturn(List.of(finding));
        when(sources.columns(7L,"demo","people")).thenReturn(List.of(
                Map.of("column","ref_num","type","VARCHAR","size",120),
                Map.of("column","opaque_value","type","VARCHAR","size",80)));
        when(discovery.piiTypeCatalog()).thenReturn(List.of("EMAIL","PHONE","FULL_NAME"));
        when(discovery.updateClassification(anyLong(),anyString(),nullable(String.class),nullable(String.class),nullable(String.class)))
                .thenAnswer(i->{finding.setStatus(i.getArgument(1));return finding;});
    }
    byte[] workbook(Consumer<Row> edit)throws Exception {
        byte[] exported=Base64.getDecoder().decode(service.export(7L,"demo",List.of(11L)).contentBase64());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(exported));var out=new ByteArrayOutputStream()) {
            edit.accept(book.getSheet("PII review").getRow(1));book.write(out);return out.toByteArray();
        }
    }
    @Test void exportExcludesSourceSamplesAndHasDecisionDropdown()throws Exception {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(workbook(r->{})))) {
            assertEquals(1,book.getSheet("PII review").getDataValidations().size());
            for(var sheet:book)for(var row:sheet)for(var cell:row)assertFalse(cell.toString().contains("private@example.test"));
        }
    }
    @Test void previewDoesNotWriteAndApplyRecordsDecisionAndComment()throws Exception {
        byte[] bytes=workbook(r->{r.getCell(11).setCellValue("PII");r.getCell(13).setCellValue("Team verified");});
        var preview=service.importWorkbook(7L,"demo",bytes,false,null);
        assertTrue(preview.errors().isEmpty());assertEquals(1,preview.changes().size());
        verify(discovery,never()).updateClassification(anyLong(),any(),any(),any(),any());
        assertEquals("SUGGESTED",finding.getStatus());
        assertTrue(service.importWorkbook(7L,"demo",bytes,true,preview.digest()).applied());
        assertEquals("APPROVED",finding.getStatus());assertEquals("Team verified",finding.getReviewNote());
        assertNotNull(finding.getReviewedAt());verify(repo).flush();
    }
    @Test void inventoryIncludesUnclassifiedColumnsWithoutClaimingTheyAreSafe()throws Exception {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(workbook(r->{})))) {
            Row reviewed=book.getSheet("PII review").getRow(1);
            assertEquals("VARCHAR",reviewed.getCell(14).getStringCellValue());
            assertEquals("120",reviewed.getCell(15).getStringCellValue());
            assertEquals("REVIEW",reviewed.getCell(16).getStringCellValue());
            var inventory=book.getSheet("Table column inventory");
            assertEquals(2,inventory.getLastRowNum());
            assertEquals("NOT CLASSIFIED",inventory.getRow(2).getCell(5).getStringCellValue());
            assertEquals("NO FINDING",inventory.getRow(2).getCell(7).getStringCellValue());
        }
    }
    @Test void olderFourteenColumnWorkbookStillImports()throws Exception {
        byte[] bytes=workbook(row->{row.getCell(11).setCellValue("PII");
            for(int col=14;col<=16;col++){row.removeCell(row.getCell(col));var head=row.getSheet().getRow(0);head.removeCell(head.getCell(col));}});
        assertTrue(service.importWorkbook(7L,"demo",bytes,false,null).errors().isEmpty());
    }
    @Test void changedWorkbookCannotApplyAgainstOldPreview()throws Exception {
        byte[] bytes=workbook(r->r.getCell(11).setCellValue("PII"));
        assertThrows(ApiException.class,()->service.importWorkbook(7L,"demo",bytes,true,"wrong"));
        verify(repo,never()).save(any());
    }
    @Test void staleReviewBlocksAllWrites()throws Exception {
        byte[] bytes=workbook(r->r.getCell(11).setCellValue("NOT_PII"));
        var preview=service.importWorkbook(7L,"demo",bytes,false,null);finding.setStatus("APPROVED");
        assertThrows(ApiException.class,()->service.importWorkbook(7L,"demo",bytes,true,preview.digest()));
        verify(discovery,never()).updateClassification(anyLong(),any(),any(),any(),any());
    }
    @Test void scopeAndIdentityTamperingRejected()throws Exception {
        byte[] bytes=workbook(r->{r.getCell(11).setCellValue("PII");r.getCell(4).setCellValue("another_column");});
        assertFalse(service.importWorkbook(7L,"demo",bytes,false,null).errors().isEmpty());
        assertFalse(service.importWorkbook(8L,"demo",bytes,false,null).errors().isEmpty());
        assertThrows(ApiException.class,()->service.export(7L,"other",List.of(11L)));
    }
    @Test void formulaRejected()throws Exception {
        byte[] bytes=workbook(r->r.getCell(13).setCellFormula("1+1"));
        assertFalse(service.importWorkbook(7L,"demo",bytes,false,null).errors().isEmpty());
    }
    @Test void typeCorrectionAndStructuredTypeLock()throws Exception {
        byte[] bytes=workbook(r->{r.getCell(11).setCellValue("PII");r.getCell(12).setCellValue("PHONE");});
        var preview=service.importWorkbook(7L,"demo",bytes,false,null);
        service.importWorkbook(7L,"demo",bytes,true,preview.digest());assertEquals("PHONE",finding.getPiiType());
        finding.setPathReviewRequired(true);
        byte[] structured=workbook(r->{r.getCell(11).setCellValue("PII");r.getCell(12).setCellValue("EMAIL");});
        assertFalse(service.importWorkbook(7L,"demo",structured,false,null).errors().isEmpty());
    }
    @Test void unknownTypeAndInvalidArchiveRejected()throws Exception {
        byte[] bytes=workbook(r->{r.getCell(11).setCellValue("PII");r.getCell(12).setCellValue("NO_SUCH_TYPE");});
        assertFalse(service.importWorkbook(7L,"demo",bytes,false,null).errors().isEmpty());
        assertThrows(ApiException.class,()->service.importWorkbook(7L,"demo",new byte[]{1,2},false,null));
        assertThrows(ApiException.class,()->service.importWorkbook(7L,"demo",new byte[2097153],false,null));
    }
}
