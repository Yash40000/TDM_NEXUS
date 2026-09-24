package io.forgetdm.teststudio;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.selfservicedata.ScenarioDataService;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController
@RequestMapping("/api/self-service/test-studio")
public class TestStudioController {
    private final TestStudioService service;
    public TestStudioController(TestStudioService service) { this.service=service; }
    @GetMapping public ResponseEntity<?> list(){return ok(service.list());}
    @PostMapping("/import") public ResponseEntity<?> importFeature(@RequestBody TestStudioService.Import r){return ok(service.importFeature(r));}
    @PostMapping("/analyze") public ResponseEntity<?> analyze(@RequestBody TestStudioService.Analyze r){return ok(service.analyze(r));}
    @PostMapping public ResponseEntity<?> save(@RequestBody TestStudioService.Save r){return ok(service.save(r));}
    @GetMapping("/{id}") public ResponseEntity<?> get(@PathVariable String id){return ok(service.get(id));}
    @GetMapping("/{id}/history") public ResponseEntity<?> history(@PathVariable String id){return ok(service.history(id));}
    @GetMapping("/{id}/cases/{caseId}/evidence") public ResponseEntity<?> evidence(@PathVariable String id,@PathVariable String caseId){return ok(service.evidence(id,caseId));}
    @PostMapping("/{id}/cases/{caseId}/data-runs") public ResponseEntity<?> generate(@PathVariable String id,@PathVariable String caseId,@RequestBody ScenarioDataService.Run r){return ok(service.generateData(id,caseId,r));}
    @GetMapping("/{id}/export") public ResponseEntity<?> export(@PathVariable String id,@RequestParam(defaultValue="json") String format){
        var suite=service.get(id); String value,type,extension;
        switch(format){
            case "json" -> {value=suite.definition().toPrettyString();type="application/json";extension="json";}
            case "csv" -> {value=service.csv(id);type="text/csv";extension="csv";}
            case "source" -> {value=suite.definition().path("source").path("text").asText();type="text/plain";extension=suite.definition().path("source").path("kind").asText().equals("GHERKIN")?"feature":"txt";}
            default -> throw ApiException.bad("Choose json, csv or source");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"scenara-suite-v"+suite.version()+"."+extension+"\"").contentType(MediaType.parseMediaType(type+";charset=UTF-8")).body(value.getBytes(StandardCharsets.UTF_8));
    }
    @PostMapping(value="/document",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> document(@RequestParam("file") MultipartFile file) {
        var actor=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));
        if(!actor.hasPermission("provision.run")) throw ApiException.forbidden("Permission required: provision.run");
        String name=Objects.toString(file.getOriginalFilename(),"document").replace('\\','/'); name=name.substring(name.lastIndexOf('/')+1);
        if(name.length()>200 || file.isEmpty() || file.getSize()>2_000_000) throw ApiException.bad("Upload a nonempty file up to 2 MB");
        String lower=name.toLowerCase(Locale.ROOT); String text;
        try(var input=file.getInputStream()) {
            if(lower.endsWith(".feature") || lower.endsWith(".txt") || lower.endsWith(".md")) text=new String(input.readAllBytes(),StandardCharsets.UTF_8);
            else if(lower.endsWith(".pdf") || lower.endsWith(".docx")) {
                var handler=new BodyContentHandler(100_000); var metadata=new Metadata(); metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY,name);
                var context=new ParseContext();
                var pdfConfig=new PDFParserConfig(); pdfConfig.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
                context.set(PDFParserConfig.class,pdfConfig);
                context.set(EmbeddedDocumentExtractor.class,new EmbeddedDocumentExtractor(){
                    public boolean shouldParseEmbedded(Metadata m){return false;}
                    public void parseEmbedded(java.io.InputStream in,org.xml.sax.ContentHandler h,Metadata m,boolean html){}
                });
                new AutoDetectParser().parse(input,handler,metadata,context); text=handler.toString();
            } else throw ApiException.bad("Supported files: .feature, .txt, .md, .pdf and .docx");
        } catch(ApiException e){throw e;} catch(Exception e){throw ApiException.bad("Document could not be extracted safely. Use a smaller text document; encrypted/scanned documents need text extraction first.");}
        TestSuiteDesign.bounded(text,100_000,"Extracted document text");
        return ok(Map.of("name",name,"text",text,"kind",lower.endsWith(".feature")?"GHERKIN":"DOCUMENT","note","Extracted text only; not sent to AI. Check tables and formatting before analysis. AI analysis accepts a section up to 10,000 characters."));
    }
    private ResponseEntity<?> ok(Object body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
