package io.forgetdm.discovery;

import io.forgetdm.common.ApiException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/discovery/review-workbook")
public class DiscoveryReviewWorkbookController {
    private final DiscoveryReviewWorkbookService service;
    public DiscoveryReviewWorkbookController(DiscoveryReviewWorkbookService service){this.service=service;}
    public record ExportRequest(String schema,List<Long> ids) {}
    @PostMapping("/{source}/export")
    public DiscoveryReviewWorkbookService.Export export(@PathVariable Long source,@RequestBody ExportRequest body) {
        return service.export(source,body.schema(),body.ids());
    }
    @PostMapping(value="/{source}/import",consumes="multipart/form-data")
    public DiscoveryReviewWorkbookService.Preview upload(@PathVariable Long source,@RequestParam(required=false) String schema,
            @RequestParam(defaultValue="false") boolean apply,@RequestParam(required=false) String previewDigest,
            @RequestPart("file") MultipartFile file) throws IOException {
        if(file.getSize()>DiscoveryReviewWorkbookService.MAX_BYTES)throw ApiException.bad("Workbook must be at most 2 MB.");
        return service.importWorkbook(source,schema,file.getBytes(),apply,previewDigest);
    }
}
