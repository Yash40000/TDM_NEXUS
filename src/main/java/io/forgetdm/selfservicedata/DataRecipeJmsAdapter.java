package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.common.ApiException;
import jakarta.jms.Connection;
import jakarta.jms.DeliveryMode;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Durable, transacted Artemis JMS queue delivery. A failed commit is uncertain. */
@Service
public class DataRecipeJmsAdapter implements DataRecipeDeliveryAdapter {
    private final String broker;
    private final String username;
    private final String password;
    private final List<String> destinations;

    public DataRecipeJmsAdapter(
            @Value("${FORGETDM_RECIPE_JMS_BROKER_URL:}") String broker,
            @Value("${FORGETDM_RECIPE_JMS_QUEUES:}") String queues,
            @Value("${FORGETDM_RECIPE_JMS_USER:}") String username,
            @Value("${FORGETDM_RECIPE_JMS_PASSWORD:}") String password) {
        this.broker = broker == null ? "" : broker.trim();
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
        this.destinations = Arrays.stream((queues == null ? "" : queues).split(","))
                .map(String::trim).filter(s -> s.matches("[A-Za-z0-9._-]{1,249}"))
                .distinct().sorted().toList();
    }

    @Override public String destination() { return "JMS"; }
    @Override public boolean available() {
        if (broker.isBlank() || destinations.isEmpty()) return false;
        try {
            URI uri = URI.create(broker);
            if ("vm".equalsIgnoreCase(uri.getScheme())) return uri.getHost() != null;
            if (!"tcp".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getPort() < 1) return false;
            boolean local = Set.of("localhost", "127.0.0.1", "::1").contains(uri.getHost().toLowerCase());
            return local || broker.matches("(?i).*([?&])sslEnabled=true([&].*)?")
                    && !broker.matches("(?i).*([?&])trustAll=true([&].*)?")
                    && !broker.matches("(?i).*([?&])verifyHost=false([&].*)?");
        } catch (RuntimeException invalid) { return false; }
    }
    @Override public List<String> targets() { return available() ? destinations : List.of(); }

    @Override
    public DeliveryResult deliver(JsonNode receipt, String target, String runId) {
        if (!available() || !destinations.contains(target)) throw ApiException.bad("Choose an approved JMS queue");
        JsonNode rows = receipt.path("data");
        if (!rows.isArray() || rows.isEmpty() || rows.size() > 1000)
            throw ApiException.bad("JMS delivery requires 1 to 1,000 recorded rows");
        List<Map<String, Object>> evidence = new ArrayList<>();
        int acknowledged = 0;
        try (ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(broker);
             Connection connection = username.isBlank() ? factory.createConnection() : factory.createConnection(username, password);
             Session session = connection.createSession(true, Session.SESSION_TRANSACTED);
             MessageProducer producer = session.createProducer(session.createQueue(target))) {
            producer.setDeliveryMode(DeliveryMode.PERSISTENT);
            for (int from = 0; from < rows.size(); from += 100) {
                int end = Math.min(rows.size(), from + 100);
                List<TextMessage> batch = new ArrayList<>();
                for (int index = from; index < end; index++) {
                    TextMessage message = session.createTextMessage(rows.get(index).toString());
                    message.setJMSCorrelationID(runId + ":" + index);
                    message.setStringProperty("scenaraRunId", runId);
                    message.setIntProperty("scenaraRecordIndex", index);
                    producer.send(message);
                    batch.add(message);
                }
                session.commit();
                for (int index = from; index < end; index++) {
                    evidence.add(Map.of("index", index, "messageId", batch.get(index - from).getJMSMessageID()));
                    acknowledged++;
                }
            }
            return new DeliveryResult("DELIVERED", acknowledged, rows.size(), evidence, "All JMS batches committed.");
        } catch (Exception uncertain) {
            return new DeliveryResult("UNCERTAIN", acknowledged, rows.size(), evidence,
                    "JMS delivery or commit was not confirmed. Check queue correlation IDs before any retry.");
        }
    }
}
