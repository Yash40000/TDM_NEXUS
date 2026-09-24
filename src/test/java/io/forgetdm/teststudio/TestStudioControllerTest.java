package io.forgetdm.teststudio;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TestStudioControllerTest {
    private AccessPrincipal owner(){return new AccessPrincipal(1L,"tester","Tester",Set.of(),Set.of("provision.run"));}
    @Test void documentUploadExtractsTextWithoutAiAndDropsDirectoryName(){
        var service=mock(TestStudioService.class);var controller=new TestStudioController(service);
        AccessContext.callAs(owner(),null,()->{
            var response=controller.document(new MockMultipartFile("file","C:\\private\\requirements.md","text/markdown","# Withdrawal\nBalance must be positive.".getBytes(StandardCharsets.UTF_8)));
            var body=(Map<?,?>)response.getBody();assertEquals("requirements.md",body.get("name"));assertEquals("DOCUMENT",body.get("kind"));assertTrue(body.get("text").toString().contains("Balance"));assertEquals("no-store",response.getHeaders().getCacheControl());return null;
        });verifyNoInteractions(service);
    }
    @Test void rejectsBinaryCodeEmptyAndOversizedUploads(){
        var controller=new TestStudioController(mock(TestStudioService.class));AccessContext.callAs(owner(),null,()->{
            for(var file:List.of(new MockMultipartFile("file","script.exe","application/octet-stream",new byte[]{1}),new MockMultipartFile("file","empty.txt","text/plain",new byte[0]),new MockMultipartFile("file","big.txt","text/plain",new byte[2_000_001])))
                assertThrows(ApiException.class,()->controller.document(file));return null;
        });
    }
    @Test void uploadRequiresWritePermission(){
        var controller=new TestStudioController(mock(TestStudioService.class));var file=new MockMultipartFile("file","x.feature","text/plain",TestSuiteDesignTest.FEATURE.getBytes(StandardCharsets.UTF_8));
        assertThrows(ApiException.class,()->controller.document(file));
        AccessContext.callAs(new AccessPrincipal(2L,"reader","Reader",Set.of(),Set.of("provision.read")),null,()->{assertThrows(ApiException.class,()->controller.document(file));return null;});
    }
    @Test void featureUploadIsNotAutomaticallyInterpretedOrSaved(){
        var service=mock(TestStudioService.class);var controller=new TestStudioController(service);AccessContext.callAs(owner(),null,()->{
            var response=controller.document(new MockMultipartFile("file","test.feature","text/plain",TestSuiteDesignTest.FEATURE.getBytes(StandardCharsets.UTF_8)));
            assertEquals("GHERKIN",((Map<?,?>)response.getBody()).get("kind"));return null;
        });verifyNoInteractions(service);
    }
}
