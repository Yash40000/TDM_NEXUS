package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Runs a real single-node KRaft broker in the test JVM; no Docker installation is needed. */
class ScenarioKafkaEmbeddedBrokerTest {
    @Test
    void recordedRowsAreAcknowledgedAndConsumableWithoutDuplicateReplay() throws Exception {
        EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(1, 1, "scenara.recipe.test");
        broker.afterPropertiesSet();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:kafka_recipe_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
            jdbc.execute("CREATE TABLE data_recipe_kafka_deliveries (id VARCHAR(36) PRIMARY KEY,owner_user_id BIGINT NOT NULL,spec_id VARCHAR(36) NOT NULL,run_id VARCHAR(36) NOT NULL,request_key VARCHAR(100) NOT NULL,request_hash VARCHAR(64) NOT NULL,topic VARCHAR(249) NOT NULL,status VARCHAR(24) NOT NULL,record_count INTEGER NOT NULL,acknowledged_count INTEGER NOT NULL,receipt_json VARCHAR(100000),created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,UNIQUE(owner_user_id,request_key),UNIQUE(owner_user_id,run_id,topic))");
            ObjectMapper json = new ObjectMapper();
            ScenarioDataService source = mock(ScenarioDataService.class);
            when(source.receipt("spec", "generated-run")).thenReturn((com.fasterxml.jackson.databind.node.ObjectNode)
                    json.readTree("{\"count\":2,\"sha256\":\"test-hash\",\"data\":[{\"id\":1},{\"id\":2}]}"));
            var service = new ScenarioKafkaDeliveryService(jdbc, source, mock(AuditService.class), json,
                    broker.getBrokersAsString(), "scenara.recipe.test", "PLAINTEXT", "", "");
            var actor = new AccessPrincipal(7L, "tester", "Tester", Set.of(), Set.of("provision.read", "provision.run"));
            Map<String, Object> delivered = AccessContext.callAs(actor, null,
                    () -> service.deliver("spec", "generated-run", "scenara.recipe.test", "recipe_run_01"));
            assertEquals("DELIVERED", delivered.get("status"));
            assertEquals(2, ((Number) delivered.get("acknowledged_count")).intValue());
            Map<String, Object> repeated = AccessContext.callAs(actor, null,
                    () -> service.deliver("spec", "generated-run", "scenara.recipe.test", "recipe_run_02"));
            assertEquals(delivered.get("id"), repeated.get("id"));
            Properties config = new Properties();
            config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString());
            config.put(ConsumerConfig.GROUP_ID_CONFIG, "recipe-test-" + UUID.randomUUID());
            config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config)) {
                consumer.subscribe(List.of("scenara.recipe.test"));
                var messages = consumer.poll(Duration.ofSeconds(10));
                assertEquals(2, messages.count());
                assertEquals(List.of("{\"id\":1}", "{\"id\":2}"),
                        java.util.stream.StreamSupport.stream(messages.spliterator(), false).map(message -> message.value()).toList());
            }
            service.close();
        } finally { broker.destroy(); }
    }
}
