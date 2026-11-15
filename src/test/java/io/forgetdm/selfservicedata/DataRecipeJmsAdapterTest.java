package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.jms.Connection;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.artemis.core.config.impl.ConfigurationImpl;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DataRecipeJmsAdapterTest {
    @Test
    void commitsDurableMessagesToEmbeddedBroker() throws Exception {
        var configuration = new ConfigurationImpl().setPersistenceEnabled(false).setSecurityEnabled(false);
        configuration.addAcceptorConfiguration("test-vm", "vm://0");
        EmbeddedActiveMQ broker = new EmbeddedActiveMQ();
        broker.setConfiguration(configuration);
        broker.start();
        try {
            var adapter = new DataRecipeJmsAdapter("vm://0", "scenara.demo", "", "");
            var result = adapter.deliver(new ObjectMapper().readTree("{\"data\":[{\"id\":1},{\"id\":2}]}"),
                    "scenara.demo", "recipe-run");
            assertEquals("DELIVERED", result.status());
            assertEquals(2, result.acknowledged());
            try (ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory("vm://0");
                 Connection connection = factory.createConnection();
                 Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
                 MessageConsumer consumer = session.createConsumer(session.createQueue("scenara.demo"))) {
                connection.start();
                TextMessage first = (TextMessage) consumer.receive(3000);
                TextMessage second = (TextMessage) consumer.receive(3000);
                assertNotNull(first); assertNotNull(second);
                assertEquals("recipe-run:0", first.getJMSCorrelationID());
                assertEquals("recipe-run:1", second.getJMSCorrelationID());
                assertEquals("{\"id\":1}", first.getText());
                assertEquals("{\"id\":2}", second.getText());
            }
        } finally { broker.stop(); }
    }
}
