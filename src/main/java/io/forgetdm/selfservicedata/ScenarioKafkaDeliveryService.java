package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Optional, allowlisted JSON message destination for a recorded synthetic run. */
@Service
public class ScenarioKafkaDeliveryService {
    private final JdbcTemplate jdbc;
    private final ScenarioDataService data;
    private final AuditService audit;
    private final ObjectMapper json;
    private final String bootstrap;
    private final Set<String> allowedTopics;
    private final String protocol;
    private final String mechanism;
    private final String jaas;
    private volatile Producer<String, String> producer;

    public ScenarioKafkaDeliveryService(JdbcTemplate jdbc, ScenarioDataService data, AuditService audit, ObjectMapper json,
            @Value("${FORGETDM_RECIPE_KAFKA_BOOTSTRAP:}") String bootstrap,
            @Value("${FORGETDM_RECIPE_KAFKA_TOPICS:}") String topics,
            @Value("${FORGETDM_RECIPE_KAFKA_SECURITY_PROTOCOL:PLAINTEXT}") String protocol,
            @Value("${FORGETDM_RECIPE_KAFKA_SASL_MECHANISM:}") String mechanism,
            @Value("${FORGETDM_RECIPE_KAFKA_SASL_JAAS_CONFIG:}") String jaas) {
        this.jdbc = jdbc; this.data = data; this.audit = audit; this.json = json;
        this.bootstrap = bootstrap == null ? "" : bootstrap.trim();
        this.allowedTopics = Arrays.stream(Objects.toString(topics, "").split(","))
                .map(String::trim).filter(s -> s.matches("[A-Za-z0-9._-]{1,249}"))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.protocol = Objects.toString(protocol, "PLAINTEXT").trim().toUpperCase(java.util.Locale.ROOT);
        this.mechanism = Objects.toString(mechanism, "").trim();
        this.jaas = Objects.toString(jaas, "");
    }

    public boolean available() {
        boolean safeTransport = !"PLAINTEXT".equals(protocol) || Arrays.stream(bootstrap.split(","))
                .allMatch(endpoint -> endpoint.trim().matches("(?:localhost|127\\.0\\.0\\.1|\\[::1\\]):[0-9]{1,5}"));
        return !bootstrap.isBlank() && !allowedTopics.isEmpty()
                && Set.of("PLAINTEXT", "SSL", "SASL_SSL").contains(protocol)
                && safeTransport
                && (!"SASL_SSL".equals(protocol) || (!mechanism.isBlank() && !jaas.isBlank()));
    }

    public List<String> topics() {
        caller("provision.read");
        return available() ? allowedTopics.stream().sorted().toList() : List.of();
    }

    public Map<String, Object> preview(String specId, String runId, String topic) {
        caller("provision.run");
        validateTopic(topic);
        JsonNode receipt = data.receipt(specId, runId);
        return Map.of("specId", specId, "runId", runId, "topic", topic,
                "records", receipt.path("count").asInt(), "outputSha256", receipt.path("sha256").asText(),
                "note", "One JSON message per recorded output row. Sending may create application-visible events.");
    }

    public Map<String, Object> deliver(String specId, String runId, String topic, String requestKey) {
        AccessPrincipal actor = caller("provision.run");
        caller("provision.read");
        if (requestKey == null || !requestKey.matches("[A-Za-z0-9_-]{8,100}"))
            throw ApiException.bad("Choose a unique request key of 8 to 100 safe characters");
        validateTopic(topic);
        JsonNode receipt = data.receipt(specId, runId);
        JsonNode rows = receipt.path("data");
        if (!rows.isArray() || rows.isEmpty() || rows.size() > 1000)
            throw ApiException.bad("Kafka delivery supports 1 to 1,000 recorded rows");
        if (rows.toString().getBytes(StandardCharsets.UTF_8).length > 20 * 1024 * 1024)
            throw ApiException.bad("Kafka delivery exceeds 20 MB; use a smaller run");
        String requestHash = sha256(specId + "|" + runId + "|" + topic + "|" + receipt.path("sha256").asText());
        List<Map<String, Object>> previous = jdbc.queryForList(
                "SELECT * FROM data_recipe_kafka_deliveries WHERE owner_user_id=? AND request_key=?", actor.userId(), requestKey);
        if (!previous.isEmpty()) return sameRequest(previous.get(0), requestHash);
        previous = jdbc.queryForList("SELECT * FROM data_recipe_kafka_deliveries WHERE owner_user_id=? AND run_id=? AND topic=?",
                actor.userId(), runId, topic);
        if (!previous.isEmpty()) return sameRequest(previous.get(0), requestHash);
        String deliveryId = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO data_recipe_kafka_deliveries(id,owner_user_id,spec_id,run_id,request_key,request_hash,topic,status,record_count,acknowledged_count) VALUES(?,?,?,?,?,?,?,?,?,0)",
                    deliveryId, actor.userId(), specId, runId, requestKey, requestHash, topic, "IN_FLIGHT", rows.size());
        } catch (DuplicateKeyException raced) {
            List<Map<String, Object>> winner = jdbc.queryForList(
                    "SELECT * FROM data_recipe_kafka_deliveries WHERE owner_user_id=? AND (request_key=? OR (run_id=? AND topic=?))",
                    actor.userId(), requestKey, runId, topic);
            if (winner.isEmpty()) throw ApiException.conflict("Delivery was submitted concurrently; check history before retrying");
            return sameRequest(winner.get(0), requestHash);
        }
        ArrayNode acknowledgements = json.createArrayNode();
        int acknowledged = 0;
        try {
            Producer<String, String> sender = producer();
            for (int from = 0; from < rows.size(); from += 100) {
                List<Future<RecordMetadata>> pending = new ArrayList<>();
                int to = Math.min(rows.size(), from + 100);
                for (int i = from; i < to; i++) {
                    ProducerRecord<String, String> message = new ProducerRecord<>(topic, runId, rows.get(i).toString());
                    message.headers().add("scenara-run-id", runId.getBytes(StandardCharsets.UTF_8));
                    message.headers().add("scenara-record-index", Integer.toString(i).getBytes(StandardCharsets.UTF_8));
                    pending.add(sender.send(message));
                }
                for (int i = 0; i < pending.size(); i++) {
                    RecordMetadata ack = pending.get(i).get(35, TimeUnit.SECONDS);
                    acknowledgements.addObject().put("index", from + i).put("partition", ack.partition()).put("offset", ack.offset());
                    acknowledged++;
                }
                update(deliveryId, "IN_FLIGHT", acknowledged, acknowledgements);
            }
            update(deliveryId, "DELIVERED", acknowledged, acknowledgements);
        } catch (Exception uncertain) {
            // A broker may have accepted messages even when the acknowledgement is missing.
            update(deliveryId, "UNCERTAIN", acknowledged, acknowledgements);
            if (uncertain instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        try { audit.log(actor.username(), "DATA_RECIPE_KAFKA_DELIVERY", "delivery=" + deliveryId + "; status=" + get(deliveryId).get("status")); }
        catch (RuntimeException ignored) { /* The delivery ledger remains authoritative if audit is unavailable. */ }
        return get(deliveryId);
    }

    public Map<String, Object> get(String deliveryId) {
        AccessPrincipal actor = caller("provision.read");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id,spec_id,run_id,topic,status,record_count,acknowledged_count,receipt_json,created_at,updated_at FROM data_recipe_kafka_deliveries WHERE id=? AND owner_user_id=?",
                deliveryId, actor.userId());
        if (rows.isEmpty()) throw ApiException.notFound("Delivery not found");
        Map<String, Object> result = rows.get(0);
        if ("IN_FLIGHT".equals(result.get("status"))) {
            int stale = jdbc.update("UPDATE data_recipe_kafka_deliveries SET status='UNCERTAIN',updated_at=CURRENT_TIMESTAMP WHERE id=? AND owner_user_id=? AND status='IN_FLIGHT' AND updated_at<?",
                    deliveryId, actor.userId(), Timestamp.from(Instant.now().minus(Duration.ofMinutes(5))));
            if (stale > 0) result.put("status", "UNCERTAIN");
        }
        result.put("receipts", parse(Objects.toString(result.remove("receipt_json"), "[]")));
        return result;
    }

    public Map<String, Object> getForRun(String specId, String runId, String topic) {
        AccessPrincipal actor = caller("provision.read");
        data.receipt(specId, runId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id FROM data_recipe_kafka_deliveries WHERE owner_user_id=? AND spec_id=? AND run_id=? AND topic=?",
                actor.userId(), specId, runId, topic);
        if (rows.isEmpty()) throw ApiException.notFound("No delivery for this recorded run and topic");
        return get(String.valueOf(rows.get(0).get("id")));
    }

    private Map<String, Object> sameRequest(Map<String, Object> previous, String requestHash) {
        if (!requestHash.equals(previous.get("request_hash")))
            throw ApiException.conflict("This request key belongs to different delivery settings");
        return get(String.valueOf(previous.get("id")));
    }

    private void update(String id, String status, int count, ArrayNode receipts) {
        jdbc.update("UPDATE data_recipe_kafka_deliveries SET status=?,acknowledged_count=?,receipt_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                status, count, receipts.toString(), id);
    }

    private JsonNode parse(String raw) {
        try { return json.readTree(raw); } catch (Exception ignored) { return json.createArrayNode(); }
    }

    private void validateTopic(String topic) {
        if (!available()) throw ApiException.conflict("Kafka delivery is not configured on this server");
        if (topic == null || !allowedTopics.contains(topic)) throw ApiException.bad("Choose an approved Kafka topic");
    }

    private synchronized Producer<String, String> producer() {
        if (producer != null) return producer;
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        properties.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        properties.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
        properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
        properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 30_000);
        properties.put(ProducerConfig.LINGER_MS_CONFIG, 5);
        properties.put("security.protocol", protocol);
        if ("SASL_SSL".equals(protocol)) {
            properties.put("sasl.mechanism", mechanism);
            properties.put("sasl.jaas.config", jaas);
        }
        producer = new KafkaProducer<>(properties);
        return producer;
    }

    @PreDestroy
    void close() { if (producer != null) producer.close(Duration.ofSeconds(2)); }

    private AccessPrincipal caller(String permission) {
        AccessPrincipal actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (actor.userId() == null || !actor.hasPermission(permission)) throw ApiException.forbidden("Permission required: " + permission);
        return actor;
    }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
