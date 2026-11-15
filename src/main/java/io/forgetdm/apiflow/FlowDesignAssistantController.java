package io.forgetdm.apiflow;

import io.forgetdm.common.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** Proposal-only workflow designer for both studios. Nothing here saves, publishes or runs a flow. */
@RestController
@RequestMapping("/api/api-flows/design-assistant")
public class FlowDesignAssistantController {
    private final FlowDesignAssistantService designer;
    public FlowDesignAssistantController(FlowDesignAssistantService designer) { this.designer = designer; }

    @GetMapping("/models")
    public List<FlowDesignAssistantService.ModelOption> models() { return designer.modelOptions(); }

    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<FlowDesignAssistantService.DocumentView> document(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty() || file.getSize() > FlowDesignDocuments.MAX_FILE_BYTES) throw ApiException.bad("Upload a document of at most 4 MB");
        byte[] bytes;
        try { bytes = file.getBytes(); } catch (java.io.IOException e) { throw ApiException.bad("The upload could not be read"); }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(designer.read(file.getOriginalFilename(), bytes));
    }

    @PostMapping("/propose")
    public ResponseEntity<FlowDesignAssistantService.Response> propose(@RequestBody FlowDesignAssistantService.Request request) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(designer.propose(request));
    }
}
