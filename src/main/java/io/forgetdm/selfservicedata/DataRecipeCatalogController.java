package io.forgetdm.selfservicedata;

import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Advertises only executable combinations; future delivery adapters register here. */
@RestController
@RequestMapping("/api/self-service/data-recipes")
public class DataRecipeCatalogController {
    private final ScenarioKafkaDeliveryService kafka;
    private final List<DataRecipeDeliveryAdapter> adapters;
    public DataRecipeCatalogController(ScenarioKafkaDeliveryService kafka, List<DataRecipeDeliveryAdapter> adapters) {
        this.kafka = kafka; this.adapters = adapters;
    }
    public record Choice(String id, String label, String description, boolean available, String reason,
                         List<String> destinations) {}

    @GetMapping("/capabilities")
    public ResponseEntity<Map<String, Object>> capabilities() {
        AccessPrincipal actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!actor.hasPermission("provision.read")) throw ApiException.forbidden("Permission required: provision.read");
        boolean generate = actor.hasPermission("provision.run");
        boolean kafkaReady = generate && kafka.available();
        boolean httpReady = generate && adapters.stream().anyMatch(a -> "HTTP".equals(a.destination()) && a.available());
        boolean jmsReady = generate && adapters.stream().anyMatch(a -> "JMS".equals(a.destination()) && a.available());
        boolean query = actor.hasPermission("datascope.read");
        boolean reserve = query && actor.hasPermission("reservation.manage");
        boolean maskedExtract = query && actor.hasPermission("datascope.manage") && actor.hasPermission("provision.run");
        boolean clone = actor.hasPermission("datascope.manage") && actor.hasPermission("provision.run");
        boolean environment = actor.hasPermission("virtualization.manage");
        List<Choice> sources = List.of(
                new Choice("GENERATE", "Generate records", "Use a reviewed synthetic data specification", generate,
                        generate ? "" : "Requires provision.run", List.of("JSON", "CSV", "XLSX", "APPROVED_API_FLOW", "KAFKA", "HTTP", "JMS")),
                new Choice("QUERY", "Find existing entities", "Search the governed parameter index, reserve or extract masked data", reserve || maskedExtract,
                        reserve || maskedExtract ? "" : "Requires reservation.manage or governed extract permissions", List.of("RESERVATION_MANIFEST", "MASKED_JSON")),
                new Choice("ENTITY_CLONE", "Clone an entity", "Copy a captured entity version with new keys", clone,
                        clone ? "" : "Requires datascope.manage and provision.run", List.of("DATABASE")),
                new Choice("ENVIRONMENT_CLONE", "Clone an environment", "Provision a virtual database from an existing snapshot", environment,
                        environment ? "" : "Requires virtualization.manage", List.of("VIRTUAL_DATABASE")));
        List<Choice> destinations = List.of(
                new Choice("JSON", "JSON download", "Synthetic run output", generate, generate ? "" : "Requires provision.run", List.of("GENERATE")),
                new Choice("CSV", "CSV download", "Flat file with nested paths as columns", generate, generate ? "" : "Requires provision.run", List.of("GENERATE")),
                new Choice("XLSX", "Excel download", "Workbook with nested paths as columns", generate, generate ? "" : "Requires provision.run", List.of("GENERATE")),
                new Choice("APPROVED_API_FLOW", "Approved API flow", "Bind a published API flow to a saved specification", generate && query,
                        generate && query ? "" : "Requires provision.run and datascope.read", List.of("GENERATE")),
                new Choice("RESERVATION_MANIFEST", "Reservation manifest", "Selected entity keys and reservation evidence", reserve,
                        reserve ? "" : "Requires reservation.manage", List.of("QUERY")),
                new Choice("MASKED_JSON", "Masked entity JSON", "Complete masked capsule rows through an indexed extract task", maskedExtract,
                        maskedExtract ? "" : "Requires datascope.manage and provision.run", List.of("QUERY")),
                new Choice("DATABASE", "Database target", "Business Entity clone loader", clone,
                        clone ? "" : "Requires datascope.manage", List.of("ENTITY_CLONE")),
                new Choice("VIRTUAL_DATABASE", "Virtual database", "Provider-backed snapshot provision", environment,
                        environment ? "" : "Requires virtualization.manage", List.of("ENVIRONMENT_CLONE")),
                new Choice("KAFKA", "Kafka topic", "Approved topic with per-batch broker acknowledgements", kafkaReady,
                        kafkaReady ? "" : "Configure an approved broker and topic list on the server", List.of("GENERATE")),
                new Choice("HTTP", "HTTP API", "Approved endpoint with per-record response evidence", httpReady,
                        httpReady ? "" : "Configure approved HTTP endpoints on the server", List.of("GENERATE")),
                new Choice("JMS", "JMS queue", "Approved Artemis queue with durable transactions", jmsReady,
                        jmsReady ? "" : "Configure an Artemis broker and approved queues on the server", List.of("GENERATE")));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("sources", sources, "destinations", destinations));
    }

    @GetMapping("/delivery-targets")
    public ResponseEntity<Map<String, List<String>>> targets() {
        AccessPrincipal actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!actor.hasPermission("provision.read")) throw ApiException.forbidden("Permission required: provision.read");
        Map<String, List<String>> available = new java.util.LinkedHashMap<>();
        available.put("KAFKA", kafka.topics());
        for (DataRecipeDeliveryAdapter adapter : adapters) available.put(adapter.destination(), adapter.targets());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(available);
    }
}
