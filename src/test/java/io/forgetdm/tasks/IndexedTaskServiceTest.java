package io.forgetdm.tasks;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.businessentity.BusinessEntityLifecycleService;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IndexedTaskServiceTest {
 JdbcTemplate jdbc;IndexedExtractService extracts;BusinessEntityLifecycleService lifecycle;IndexedTaskService service;ObjectMapper json=new ObjectMapper();
 @BeforeEach void setup(){jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:indexwrite"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa",""));jdbc.execute("CREATE TABLE tdm_indexed_task_steps(task_run_id VARCHAR,instance_id BIGINT,version_no INT,preview_run_id BIGINT,engine_run_id BIGINT,status VARCHAR,PRIMARY KEY(task_run_id,instance_id))");extracts=mock(IndexedExtractService.class);lifecycle=mock(BusinessEntityLifecycleService.class);service=new IndexedTaskService(extracts,lifecycle,jdbc);}
 com.fasterxml.jackson.databind.node.ObjectNode params(){var p=json.createObjectNode().put("targetDataSourceId",9).put("targetSchema","qa");p.set("extractManifest",json.valueToTree(new IndexedExtractService.Manifest(1L,1,List.of(new IndexedExtractService.Captured(7L,2,List.of())),0)));return p;}
 @Test void targetWritesRequireEveryCapturedPreview(){assertThrows(ApiException.class,()->service.dispatch("INDEX_CLONE",1L,params(),false,"missing","run"));verifyNoInteractions(lifecycle);}
 @Test void frozenHashOrAccessFailurePrecedesTargetWrites(){when(extracts.download(any(),anyString())).thenThrow(ApiException.forbidden("Revoked"));assertThrows(ApiException.class,()->service.dispatch("INDEX_CLONE",1L,params(),true,null,"preview"));verifyNoInteractions(lifecycle);}
 @Test void differentVersionCannotReusePreview(){jdbc.update("INSERT INTO tdm_indexed_task_steps VALUES('preview',7,1,123,NULL,'PLANNED')");assertThrows(ApiException.class,()->service.dispatch("INDEX_CLONE",1L,params(),false,"preview","run"));verifyNoInteractions(lifecycle);}
 @Test void unknownChildOutcomeIsNeverReplayedAutomatically(){jdbc.update("INSERT INTO tdm_indexed_task_steps VALUES('preview',7,2,123,NULL,'PLANNED')");when(lifecycle.clone(eq(7L),any())).thenThrow(new IllegalStateException("Lost acknowledgment"));assertEquals("UNCERTAIN",service.dispatch("INDEX_CLONE",1L,params(),false,"preview","run").get("status"));assertEquals("UNCERTAIN",service.steps("run").get(0).get("status"));verify(lifecycle,times(1)).clone(eq(7L),argThat(r->r.versionNo()==2 && r.previewRunId()==123 && r.environmentId()==1));}
}
