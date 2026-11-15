package io.forgetdm.businessentity;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** A durable, reviewed request across QA search, application adjustment and exact-gap generation. */
@RestController
@RequestMapping("/api/self-service/find-fill/fulfillments")
public class SelfServiceQaFulfillmentController {
    private final SelfServiceQaFulfillmentService service;
    public SelfServiceQaFulfillmentController(SelfServiceQaFulfillmentService service) {
        this.service = service;
    }
    @GetMapping
    public ResponseEntity<?> mine() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.mine());
    }
    @PostMapping
    public ResponseEntity<?> create(@RequestBody SelfServiceQaFulfillmentService.CreateRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.create(request));
    }
    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(id));
    }
    @PostMapping("/{id}/review")
    public ResponseEntity<?> review(@PathVariable String id,
            @RequestBody SelfServiceQaFulfillmentService.ReviewRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.review(id, request));
    }
    @PostMapping("/{id}/advance")
    public ResponseEntity<?> advance(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.advance(id));
    }
}
