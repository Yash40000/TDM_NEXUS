package io.forgetdm.apiflow;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** Extracts bounded run input, never saves an upload or indexes its contents. */
@RestController
@RequestMapping("/api/api-flows/documents")
public class FlowDocumentController {
    @PostMapping(value="/text", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String,String>> text(@RequestParam("file") MultipartFile file) {
        var p = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!p.hasPermission("datascope.read") || !p.hasPermission("provision.run")) throw ApiException.forbidden("Flow read and run permission required");
        if (file.isEmpty() || file.getSize() > 2 * 1024 * 1024) throw ApiException.bad("Upload a document of at most 2 MB");
        String name = Objects.toString(file.getOriginalFilename(), "document").replace('\\', '/'); name = name.substring(name.lastIndexOf('/') + 1);
        String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!Set.of("pdf", "txt", "md", "csv", "json", "xml").contains(extension)) throw ApiException.bad("Choose PDF or UTF-8 text, Markdown, CSV, JSON or XML");
        String text;
        try {
            if (extension.equals("pdf")) {
                BodyContentHandler handler = new BodyContentHandler(16_000);
                ParseContext context = new ParseContext();
                context.set(org.apache.tika.extractor.EmbeddedDocumentExtractor.class, new org.apache.tika.extractor.EmbeddedDocumentExtractor() {
                    public boolean shouldParseEmbedded(Metadata metadata) { return false; }
                    public void parseEmbedded(java.io.InputStream input, org.xml.sax.ContentHandler handler, Metadata metadata, boolean outputHtml) { }
                });
                try (var stream = file.getInputStream()) { new PDFParser().parse(stream, handler, new Metadata(), context); }
                text = handler.toString();
            } else text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(file.getBytes())).toString();
        } catch (Exception e) { throw ApiException.bad("Could not extract this document within the 16,000-character limit. Use a smaller, unencrypted text PDF or UTF-8 file; scanned PDFs require OCR first."); }
        if (text.isBlank() || text.length() > 16_000 || text.indexOf('\0') >= 0) throw ApiException.bad("Document must contain 1 to 16,000 text characters; use a smaller excerpt or OCR scanned PDFs first");
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(Map.of("source",name.substring(0,Math.min(name.length(),200)),"text",text));
    }
}
