package io.forgetdm.cdc;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class CdcMaskedSyncBatchTest {
    CdcChangeRepository changes=mock(CdcChangeRepository.class);
    CdcMaskedSyncService service=new CdcMaskedSyncService(null,null,null,null,changes,null,null,null,null,null,null,null,new com.fasterxml.jackson.databind.ObjectMapper());
    CdcMaskedSyncRunner.Plan plan=new CdcMaskedSyncRunner.Plan(1,"epoch","s","t",List.of(),30,2,100,"fingerprint");
    CdcChangeEntity event(long id,long xid){var e=new CdcChangeEntity();e.setId(id);e.setXid(xid);e.setSchemaName("s");e.setTableName("t");e.setOp("U");e.setPkJson("{\"id\":\"1\"}");return e;}
    @Test void doesNotSplitTrailingTransaction(){when(changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(eq(1L),eq(0L),any(Pageable.class))).thenReturn(List.of(event(1,10),event(2,11),event(3,11)));
        assertEquals(List.of(1L),service.events(plan,0).stream().map(CdcMaskedSyncRunner.Event::id).toList());}
    @Test void consumesWholeTransactionWhenBiggerThanPage(){when(changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(eq(1L),eq(0L),any(Pageable.class))).thenReturn(List.of(event(1,10),event(2,10),event(3,10)),List.of(event(1,10),event(2,10),event(3,10),event(4,11)));
        assertEquals(List.of(1L,2L,3L),service.events(plan,0).stream().map(CdcMaskedSyncRunner.Event::id).toList());}
    @Test void missingTransactionIdentityFailsClosed(){var e=event(1,10);e.setXid(null);when(changes.findByCaptureIdAndIdGreaterThanOrderByIdAsc(eq(1L),eq(0L),any(Pageable.class))).thenReturn(List.of(e));assertThrows(io.forgetdm.common.ApiException.class,()->service.events(plan,0));}
}
