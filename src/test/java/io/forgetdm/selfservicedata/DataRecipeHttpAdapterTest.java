package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DataRecipeHttpAdapterTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void sendsEachRecordedRowWithStableIdempotencyKey() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> keys = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        server.createContext("/events", exchange -> {
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        server.start();
        try {
            var adapter = new DataRecipeHttpAdapter(json,
                    "[{\"id\":\"test\",\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/events\"}]");
            var receipt = json.readTree("{\"data\":[{\"id\":1},{\"id\":2}]}");
            var delivered = adapter.deliver(receipt, "test", "recipe-run");
            assertEquals("DELIVERED", delivered.status());
            assertEquals(2, delivered.acknowledged());
            assertEquals(List.of("recipe-run:0", "recipe-run:1"), keys);
            assertEquals(List.of("{\"id\":1}", "{\"id\":2}"), bodies);
        } finally { server.stop(0); }
    }

    @Test
    void nonSuccessResponseIsUncertainAndDoesNotSendLaterRows() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> keys = new ArrayList<>();
        server.createContext("/reject", exchange -> {
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.sendResponseHeaders(409, -1);
            exchange.close();
        });
        server.start();
        try {
            var adapter = new DataRecipeHttpAdapter(json,
                    "[{\"id\":\"test\",\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/reject\"}]");
            var delivered = adapter.deliver(json.readTree("{\"data\":[1,2]}"), "test", "recipe-run");
            assertEquals("UNCERTAIN", delivered.status());
            assertEquals(0, delivered.acknowledged());
            assertEquals(List.of("recipe-run:0"), keys);
        } finally { server.stop(0); }
    }
}
