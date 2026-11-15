package io.forgetdm.selfservicedata;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioKafkaDeliveryServiceTest {
    @Test
    void requiresAnAllowlistedTopicAndSafeTransport() {
        assertFalse(service("", "test.events", "PLAINTEXT", "", "").available());
        assertFalse(service("broker.example:9092", "test.events", "PLAINTEXT", "", "").available());
        assertTrue(service("localhost:9092", "test.events", "PLAINTEXT", "", "").available());
        assertTrue(service("broker.example:9093", "test.events", "SSL", "", "").available());
        assertFalse(service("broker.example:9093", "test.events", "SASL_SSL", "", "").available());
        assertTrue(service("broker.example:9093", "test.events", "SASL_SSL", "PLAIN", "test-jaas").available());
        assertFalse(service("localhost:9092", "bad/topic", "PLAINTEXT", "", "").available());
    }

    private ScenarioKafkaDeliveryService service(String bootstrap, String topics, String protocol, String mechanism, String jaas) {
        return new ScenarioKafkaDeliveryService(null, null, null, null, bootstrap, topics, protocol, mechanism, jaas);
    }
}
