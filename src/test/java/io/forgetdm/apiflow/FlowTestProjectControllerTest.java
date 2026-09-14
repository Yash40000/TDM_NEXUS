package io.forgetdm.apiflow;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class FlowTestProjectControllerTest {
    private final FlowTestProjectController controller=new FlowTestProjectController();
    private final AccessPrincipal reader=new AccessPrincipal(1L,"reader","Reader",Set.of(),Set.of("datascope.read"));
    @Test void requiresReadPermissionAndCannotDownloadArbitraryPaths(){
        assertThrows(ApiException.class,controller::list);
        assertThrows(ApiException.class,()->AccessContext.callAs(reader,null,()->download("../../application.yml")));
    }
    @Test void everyRegisteredProjectIsCompleteAndExplicitlyDownloadOnly() throws Exception {
        var projects=AccessContext.callAs(reader,null,controller::list);assertEquals(4,projects.size());
        for(var project:projects){
            assertEquals("DOWNLOAD_ONLY",project.get("execution"));
            var response=AccessContext.callAs(reader,null,()->download((String)project.get("id")));
            assertEquals("no-store",response.getHeaders().getCacheControl());
            Set<String> paths=new HashSet<>();try(var zip=new ZipInputStream(new ByteArrayInputStream(response.getBody()))){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){assertFalse(entry.getName().contains(".."));assertFalse(entry.getName().startsWith("/"));assertTrue(paths.add(entry.getName()));assertTrue(zip.readAllBytes().length>0);}
            }
            assertTrue(paths.contains("README.md"));assertTrue(paths.contains(".gitignore"));assertTrue(paths.size()>=3);
        }
    }
    private org.springframework.http.ResponseEntity<byte[]> download(String id) {
        try{return controller.download(id);}catch(IOException failure){throw new UncheckedIOException(failure);}
    }
}
