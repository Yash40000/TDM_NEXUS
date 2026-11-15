package io.forgetdm.apiflow;

import io.forgetdm.common.ApiException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FlowDesignDocumentsTest {
    static final String OPENAPI = """
            {"openapi":"3.0.3","info":{"title":"Bank API"},"servers":[{"url":"https://bank.example.test/v1"}],
             "paths":{
              "/customers":{"post":{"operationId":"createCustomer","summary":"Create a customer",
                 "requestBody":{"content":{"application/json":{"schema":{"$ref":"#/components/schemas/NewCustomer"}}}},
                 "responses":{"201":{"content":{"application/json":{"schema":{"$ref":"#/components/schemas/Customer"}}}}}},
               "get":{"operationId":"listCustomers","summary":"List customers","parameters":[{"name":"status","in":"query","schema":{"type":"string"}},{"name":"cursor","in":"query"}],
                 "responses":{"200":{"content":{"application/json":{"schema":{"type":"object","properties":{"items":{"type":"array"},"nextCursor":{"type":"string"}}}}}}}}},
              "/customers/{customerId}":{"parameters":[{"$ref":"#/components/parameters/CustomerId"}],
               "get":{"operationId":"getCustomer","summary":"Read one customer","responses":{"200":{"content":{"application/json":{"schema":{"$ref":"#/components/schemas/Customer"}}}}}}},
              "/accounts":{"post":{"operationId":"openAccount","summary":"Open an account",
                 "requestBody":{"content":{"application/json":{"schema":{"type":"object","properties":{"customerId":{"type":"string"},"currency":{"type":"string"}}}}}},
                 "responses":{"201":{"content":{"application/json":{"schema":{"type":"object","properties":{"id":{"type":"string"},"customerId":{"type":"string"}}}}}}}}}
             },
             "components":{"parameters":{"CustomerId":{"name":"customerId","in":"path","required":true,"schema":{"type":"string"}}},
              "schemas":{"NewCustomer":{"type":"object","properties":{"firstName":{"type":"string"},"lastName":{"type":"string"},"email":{"type":"string"}}},
                         "Customer":{"allOf":[{"$ref":"#/components/schemas/NewCustomer"},{"type":"object","properties":{"id":{"type":"string"},"status":{"type":"string"}}}]}}}}
            """;

    @Test void openApiEndpointsAreReadWithReferencesResolved() {
        var doc = FlowDesignDocuments.extract("bank.json", OPENAPI.getBytes(StandardCharsets.UTF_8));
        assertEquals("OPENAPI_3", doc.format());
        assertEquals("Bank API", doc.inventory().title());
        assertEquals("https://bank.example.test/v1", doc.inventory().serverUrl());
        assertEquals(4, doc.inventory().endpoints().size());
        var create = doc.inventory().endpoints().stream().filter(e -> "createCustomer".equals(e.operationId())).findFirst().orElseThrow();
        assertEquals("POST", create.method());
        assertEquals(List.of("firstName", "lastName", "email"), create.requestFields());
        assertTrue(create.responseFields().containsAll(List.of("id", "status", "email")));
        var get = doc.inventory().endpoints().stream().filter(e -> "getCustomer".equals(e.operationId())).findFirst().orElseThrow();
        assertEquals("customerId", get.parameters().get(0).name());
        assertEquals("path", get.parameters().get(0).in());
        assertTrue(get.parameters().get(0).required());
    }

    @Test void swaggerYamlAndPostmanCollectionsAreRecognized() {
        String yaml = """
                # legacy description
                swagger: "2.0"
                info: {title: Cards}
                host: cards.example.test
                basePath: /api
                paths:
                  /cards/{id}:
                    get:
                      operationId: getCard
                      parameters:
                        - {name: id, in: path, required: true, type: string}
                      responses:
                        "200": {schema: {type: object, properties: {id: {type: string}, status: {type: string}}}}
                """;
        var swagger = FlowDesignDocuments.extract("cards.yaml", yaml.getBytes(StandardCharsets.UTF_8));
        assertEquals("SWAGGER_2", swagger.format());
        assertEquals("https://cards.example.test/api", swagger.inventory().serverUrl());
        assertEquals(List.of("id", "status"), swagger.inventory().endpoints().get(0).responseFields());

        String postman = """
                {"info":{"name":"Orders","_postman_id":"x","schema":"https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
                 "item":[{"name":"Orders","item":[
                   {"name":"Create order","request":{"method":"POST","url":{"raw":"{{base}}/orders","path":["orders"]},"body":{"mode":"raw","raw":"{\\"sku\\":\\"A1\\",\\"qty\\":2}"}}},
                   {"name":"Get order","request":{"method":"GET","url":"{{base}}/orders/:orderId?expand=lines"}}]}]}
                """;
        var collection = FlowDesignDocuments.extract("orders.postman_collection.json", postman.getBytes(StandardCharsets.UTF_8));
        assertEquals("POSTMAN", collection.format());
        assertEquals(2, collection.inventory().endpoints().size());
        assertEquals(List.of("sku", "qty"), collection.inventory().endpoints().get(0).requestFields());
        assertEquals("/orders/{orderId}", collection.inventory().endpoints().get(1).path());
    }

    @Test void plainTextAndWordDocumentsKeepTheirText() throws Exception {
        var text = FlowDesignDocuments.extract("requirement.md", "# Onboarding\nCreate a customer then open an account.".getBytes(StandardCharsets.UTF_8));
        assertEquals("TEXT", text.format());
        assertFalse(text.inventory().api());
        assertTrue(text.text().contains("open an account"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XWPFDocument word = new XWPFDocument()) {
            word.createParagraph().createRun().setText("Agents must check the refund policy before answering.");
            word.write(out);
        }
        var docx = FlowDesignDocuments.extract("policy.docx", out.toByteArray());
        assertTrue(docx.text().contains("refund policy"));
    }

    @Test void unsupportedOrBinaryUploadsAreRejected() {
        assertThrows(ApiException.class, () -> FlowDesignDocuments.extract("run.exe", new byte[]{1, 2, 3}));
        assertThrows(ApiException.class, () -> FlowDesignDocuments.extract("notes.txt", "abc\0def".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ApiException.class, () -> FlowDesignDocuments.extract("notes.txt", "   ".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ApiException.class, () -> FlowDesignDocuments.extract("notes.txt", new byte[]{(byte) 0xC3, (byte) 0x28}));
        assertThrows(ApiException.class, () -> FlowDesignDocuments.extract("big.txt", new byte[FlowDesignDocuments.MAX_FILE_BYTES + 1]));
    }

    @Test void longTextIsTruncatedAndMalformedSpecsFallBackToText() {
        var doc = FlowDesignDocuments.fromText("long.txt", "a".repeat(FlowDesignDocuments.MAX_TEXT + 10));
        assertTrue(doc.truncated());
        assertEquals(FlowDesignDocuments.MAX_TEXT, doc.text().length());
        assertEquals("TEXT", FlowDesignDocuments.fromText("broken.json", "{\"openapi\":\"3.0.0\",\"paths\":").format());
        assertEquals("passwd", FlowDesignDocuments.safeName("../../etc/passwd"));
    }

    @Test void endpointsSentBackByTheBrowserAreBounded() {
        List<FlowDesignDocuments.Endpoint> raw = new ArrayList<>();
        raw.add(new FlowDesignDocuments.Endpoint("get", "/ok", "bad id!", "x".repeat(500),
                List.of(new FlowDesignDocuments.Param("id", "header", true, "string"), new FlowDesignDocuments.Param("q", "query", false, null)),
                List.of("good", "bad field"), null));
        raw.add(new FlowDesignDocuments.Endpoint("TRACE", "/nope", null, null, null, null, null));
        raw.add(new FlowDesignDocuments.Endpoint("GET", "relative", null, null, null, null, null));
        for (int i = 0; i < 100; i++) raw.add(new FlowDesignDocuments.Endpoint("GET", "/r" + i, null, null, null, null, null));
        var clean = FlowDesignDocuments.clean(raw);
        assertEquals(FlowDesignDocuments.MAX_ENDPOINTS, clean.size());
        var first = clean.get(0);
        assertEquals("GET", first.method());
        assertNull(first.operationId());
        assertEquals(200, first.summary().length());
        assertEquals(1, first.parameters().size());
        assertEquals(List.of("good"), first.requestFields());
    }
}
