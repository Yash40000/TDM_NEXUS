package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import java.net.http.*;
import java.nio.file.Path;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ArchitectureDemoBankTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();

    @Test void apiRowsAreTheArchitectureRowsReaderCannotWriteAndRestartPreservesData() throws Exception {
        String path=directory.resolve("bank").toString();
        var bank=new ArchitectureDemoBank(json,true,path,0);
        try {
            bank.start(); bank.start();
            var reader=new JdbcTemplate(new DriverManagerDataSource(bank.jdbcUrl(),ArchitectureDemoBank.READER,ArchitectureDemoBank.READER_PASSWORD));
            assertEquals(70,reader.queryForObject("SELECT COUNT(*) FROM api_flow_demo_card",Integer.class));
            var request=HttpRequest.newBuilder(bank.api().baseUri().resolve(bank.api().baseUri().getPath()+"/customers"))
                    .header("Authorization","Bearer "+bank.api().token()).header("Content-Type","application/json")
                    .header("Idempotency-Key","architecture-fixture-test-customer")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("externalRef","DEMO-ARCH-TEST-1","name","Fictional Architecture Customer")))).build();
            var response=HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofString());
            assertEquals(201,response.statusCode(),response.body());
            String id=json.readTree(response.body()).path("id").asText();
            assertEquals("Fictional Architecture Customer",reader.queryForObject("SELECT name FROM api_flow_demo_customer WHERE id=?",String.class,id));
            assertThrows(Exception.class,()->reader.update("DELETE FROM api_flow_demo_customer"));
            assertThrows(Exception.class,()->reader.queryForObject("SELECT COUNT(*) FROM api_flow_demo_idempotency",Integer.class));
            bank.stop();
            var restarted=new ArchitectureDemoBank(json,true,path,0);
            try {
                restarted.start();
                assertEquals(71,reader.queryForObject("SELECT COUNT(*) FROM api_flow_demo_customer",Integer.class));
            } finally { restarted.stop(); }
        } finally { bank.stop(); }
    }

    @Test void catalogUsesOnlyRegisteredIsolatedServerAndNeverReturnsCredentials() throws Exception {
        var bank=new ArchitectureDemoBank(json,true,directory.resolve("catalog").toString(),0);
        try {
            bank.start();
            var legacy=org.mockito.Mockito.mock(BankingDemoApi.class);
            var catalog=new FlowConnectionCatalog(json,legacy,"[]");
            ReflectionTestUtils.setField(catalog,"architectureDemo",bank);
            var connection=catalog.require(ArchitectureDemoBank.CONNECTION_ID);
            assertTrue(connection.demo());
            assertEquals(bank.api().baseUri().toString(),connection.baseUrl());
            assertEquals("Bearer "+bank.api().token(),catalog.authentication(connection).get("Authorization"));
            assertFalse(json.writeValueAsString(catalog.connections()).contains(bank.api().token()));
            assertThrows(Exception.class,()->catalog.authentication(new FlowConnectionCatalog.Connection(connection.id(),connection.label(),"http://127.0.0.1:1",null,false,true)));
        } finally { bank.stop(); }
    }

    @Test void disabledDemoDoesNotCreateDatabase() throws Exception {
        var bank=new ArchitectureDemoBank(json,false,directory.resolve("disabled").toString(),0);
        bank.start(); assertFalse(bank.enabled()); assertThrows(Exception.class,bank::requireEnabled);
        assertEquals(0,java.util.Objects.requireNonNull(directory.toFile().list()).length);
    }
}
