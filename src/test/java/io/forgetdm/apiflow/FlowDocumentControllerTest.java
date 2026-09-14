package io.forgetdm.apiflow;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class FlowDocumentControllerTest {
    final FlowDocumentController controller = new FlowDocumentController();
    final AccessPrincipal runner = new AccessPrincipal(1L, "runner", "Runner", Set.of(), Set.of("datascope.read", "provision.run"));
    MockMultipartFile file(String name, String text) {
        return new MockMultipartFile("file", name, "text/plain", text.getBytes(StandardCharsets.UTF_8));
    }
    @Test void documentExtractionRequiresReadAndRunPermission() {
        assertThrows(ApiException.class, () -> controller.text(file("cards.txt", "cards")));
        var reader = new AccessPrincipal(2L, "reader", "Reader", Set.of(), Set.of("datascope.read"));
        assertThrows(ApiException.class, () -> AccessContext.callAs(reader, null, () -> controller.text(file("cards.txt", "cards"))));
    }
    @Test void textResponseIsUncacheableAndStripsClientDirectoryNames() {
        var result = AccessContext.callAs(runner, null, () -> controller.text(file("C:\\private\\cards.md", "Fictional cards")));
        assertEquals("no-store", result.getHeaders().getCacheControl());
        assertEquals("cards.md", result.getBody().get("source"));
        assertEquals("Fictional cards", result.getBody().get("text"));
    }
    @Test void rejectsUnsupportedEmptyOverBudgetAndInvalidUtf8Documents() {
        for (var document : new MockMultipartFile[]{file("cards.exe", "cards"), file("cards.txt", " "),
                file("cards.txt", "c".repeat(16001)), file("cards.txt", "a\0b"),
                new MockMultipartFile("file", "cards.txt", "text/plain", new byte[]{(byte) 0xc3, (byte) 0x28})}) {
            assertThrows(ApiException.class, () -> AccessContext.callAs(runner, null, () -> controller.text(document)));
        }
    }
}
