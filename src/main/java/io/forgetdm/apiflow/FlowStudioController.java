package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController
@RequestMapping("/api/api-flows")
public class FlowStudioController {
    private final FlowStudioService flows;
    private final FlowDemoInstaller demos;
    private final FlowAiTaskService ai;
    private final FlowPythonExportService python;
    private final FlowConnectionCatalog catalog;
    public FlowStudioController(FlowStudioService flows,FlowDemoInstaller demos){this(flows,demos,null);}
    public FlowStudioController(FlowStudioService flows,FlowDemoInstaller demos,FlowAiTaskService ai){this(flows,demos,ai,null,null);}
    @org.springframework.beans.factory.annotation.Autowired
    public FlowStudioController(FlowStudioService flows,FlowDemoInstaller demos,FlowAiTaskService ai,FlowPythonExportService python,FlowConnectionCatalog catalog){this.flows=flows;this.demos=demos;this.ai=ai;this.python=python;this.catalog=catalog;}
    @GetMapping public List<Map<String,Object>> list(){return flows.list();}
    @GetMapping("/connections") public List<Map<String,Object>> connections(){return flows.connectionViews();}
    @GetMapping("/ai-models") public Map<String,Object> aiModels(){return ai.modelViews();}
    @GetMapping("/agent-providers") public Map<String,Object> agentProviders(){requireRead();return FlowEphemeralModelClient.providerViews();}
    @GetMapping("/{id}") public Map<String,Object> get(@PathVariable String id){return flows.get(id);}
    @PostMapping public Map<String,Object> save(@RequestBody FlowStudioService.SaveRequest request){return flows.save(request);}
    @PostMapping("/{id}/validate") public Map<String,Object> validate(@PathVariable String id){return flows.validate(id);}
    public record VersionRequest(int version){}
    @PostMapping("/{id}/publish") public Map<String,Object> publish(@PathVariable String id,@RequestBody VersionRequest r){return flows.publish(id,r.version);}
    @PostMapping("/{id}/runs") public Map<String,Object> request(@PathVariable String id,@RequestBody FlowStudioService.RunRequest r){return flows.requestRun(id,r);}
    @GetMapping("/{id}/runs") public List<Map<String,Object>> runs(@PathVariable String id){return flows.runs(id);}
    @GetMapping("/runs/{id}") public Map<String,Object> run(@PathVariable String id){return flows.getRun(id);}
    @PostMapping("/runs/{id}/approve") public Map<String,Object> approve(@PathVariable String id){return flows.approve(id);}
    @PostMapping("/runs/{id}/review") public Map<String,Object> review(@PathVariable String id,@RequestBody FlowStudioService.ReviewRequest request){return flows.review(id,request);}
    @PostMapping("/runs/{id}/resume") public Map<String,Object> resume(@PathVariable String id){return flows.prepareResume(id);}
    public Map<String,Object> launch(String id){return flows.launch(id);}
    @PostMapping("/runs/{id}/launch") public ResponseEntity<Map<String,Object>> launch(@PathVariable String id,@RequestBody(required=false) JsonNode body){
        Map<String,String> values=new LinkedHashMap<>();
        if(body!=null&&!body.isNull()) {
            if(!body.isObject()||body.size()>1||body.size()==1&&!body.has("modelKeys")) throw ApiException.bad("Launch accepts session model keys only");
            JsonNode keys=body.path("modelKeys");
            if(!keys.isMissingNode()) {
                if(!keys.isObject()||keys.size()>12) throw ApiException.bad("Provide a session key per agent node");
                keys.fields().forEachRemaining(entry->{
                    if(!entry.getValue().isTextual()) throw ApiException.bad("Session model keys must be text");
                    values.put(entry.getKey(),entry.getValue().asText());
                });
            }
        }
        FlowSessionCredentials credentials=new FlowSessionCredentials(values);
        values.clear();
        try {
            return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(flows.launch(id,credentials));
        } catch(RuntimeException failure) {credentials.close();throw failure;}
    }
    @PostMapping("/runs/{id}/cancel") public Map<String,Object> cancel(@PathVariable String id){return flows.cancel(id);}
    @PostMapping("/demo") public Map<String,Object> demo(){return demos.install();}
    @GetMapping("/{id}/export/python") public ResponseEntity<byte[]> exportPython(@PathVariable String id){
        Map<String,Object> flow=publishedExport(id);
        JsonNode definition=(JsonNode)flow.get("definition");
        String connectionId=definition.path("connectionId").asText("");
        byte[] bytes=python.build(definition,String.valueOf(flow.get("kind")),String.valueOf(flow.get("name")),
                connectionId.isBlank()?null:catalog.require(connectionId));
        return attachment(id,"zip","application/zip",bytes);
    }
    @GetMapping("/{id}/export/json") public ResponseEntity<byte[]> exportJson(@PathVariable String id){
        Map<String,Object> flow=publishedExport(id);
        JsonNode definition=(JsonNode)flow.get("definition");
        return attachment(id,"json","application/json",definition.toPrettyString().getBytes(StandardCharsets.UTF_8));
    }
    private Map<String,Object> publishedExport(String id){
        requireRead();
        Map<String,Object> flow=flows.get(id); // Enforces owner/group visibility, not just route access.
        if(!"PUBLISHED".equals(flow.get("status"))||!Objects.equals(flow.get("version"),flow.get("publishedVersion")))
            throw ApiException.conflict("Publish the current workflow version before exporting runnable code");
        return flow;
    }
    private static void requireRead(){
        if(!AccessContext.current().map(p->p.hasPermission("datascope.read")).orElse(false))
            throw ApiException.forbidden("Data scope read permission is required");
    }
    private static ResponseEntity<byte[]> attachment(String id,String extension,String type,byte[] bytes){
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type))
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("forge-flow-"+UUID.fromString(id)+"."+extension).build().toString())
                .header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Content-Type-Options","nosniff").body(bytes);
    }
    @GetMapping("/runs/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable String id,@RequestParam(defaultValue="csv") String format)throws IOException {
        if(!Set.of("csv","json","xlsx").contains(format)) throw ApiException.bad("Choose csv, json or xlsx");
        JsonNode rows=flows.output(id); byte[] bytes; String contentType;
        List<String> columns=new ArrayList<>(); if(!rows.isEmpty()) rows.get(0).fieldNames().forEachRemaining(columns::add);
        if(format.equals("json")){bytes=rows.toPrettyString().getBytes(StandardCharsets.UTF_8);contentType="application/json";}
        else if(format.equals("xlsx")) {
            try(XSSFWorkbook book=new XSSFWorkbook();ByteArrayOutputStream buffer=new ByteArrayOutputStream()) {
                var sheet=book.createSheet("Records");var header=sheet.createRow(0);
                for(int c=0;c<columns.size();c++)header.createCell(c).setCellValue(columns.get(c));
                for(int r=0;r<rows.size();r++){var row=sheet.createRow(r+1);for(int c=0;c<columns.size();c++)row.createCell(c).setCellValue(cell(rows.get(r).path(columns.get(c))));}
                sheet.createFreezePane(0,1);for(int c=0;c<columns.size();c++)sheet.setColumnWidth(c,28*256);
                book.write(buffer);bytes=buffer.toByteArray();contentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            }
        } else {
            StringWriter writer=new StringWriter();try(CSVPrinter csv=new CSVPrinter(writer,CSVFormat.DEFAULT)) {
                csv.printRecord(columns);for(JsonNode row:rows){List<String> values=new ArrayList<>();for(String c:columns)values.add(safeCsv(cell(row.path(c))));csv.printRecord(values);}
            }bytes=writer.toString().getBytes(StandardCharsets.UTF_8);contentType="text/csv;charset=UTF-8";
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(contentType))
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("api-flow-"+UUID.fromString(id)+"."+format).build().toString())
                .header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Content-Type-Options","nosniff").body(bytes);
    }
    private static String cell(JsonNode n){return n.isNull()||n.isMissingNode()?"":n.asText();}
    private static String safeCsv(String s){String stripped=s.stripLeading();return !stripped.isEmpty()&&"=+@-".indexOf(stripped.charAt(0))>=0?"'"+s:s;}
}
