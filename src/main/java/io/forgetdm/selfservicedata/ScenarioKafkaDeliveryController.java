package io.forgetdm.selfservicedata;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/self-service/data-recipes/kafka")
public class ScenarioKafkaDeliveryController {
    public record PreviewRequest(String specId, String runId, String topic) {}
    public record DeliveryRequest(String specId, String runId, String topic, String requestKey) {}

    private final ScenarioKafkaDeliveryService service;
    public ScenarioKafkaDeliveryController(ScenarioKafkaDeliveryService service) { this.service = service; }

    @GetMapping("/topics") public ResponseEntity<?> topics() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.topics());
    }
    @PostMapping("/preview") public ResponseEntity<?> preview(@RequestBody PreviewRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.preview(request.specId(), request.runId(), request.topic()));
    }
    @PostMapping("/deliveries") public ResponseEntity<?> deliver(@RequestBody DeliveryRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.deliver(request.specId(), request.runId(), request.topic(), request.requestKey()));
    }
    @GetMapping("/deliveries/{id}") public ResponseEntity<?> delivery(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(id));
    }
    @GetMapping("/deliveries/by-run") public ResponseEntity<?> deliveryForRun(@RequestParam String specId,
            @RequestParam String runId, @RequestParam String topic) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.getForRun(specId, runId, topic));
    }
}
