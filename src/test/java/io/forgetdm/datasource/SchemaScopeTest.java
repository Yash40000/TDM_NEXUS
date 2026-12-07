package io.forgetdm.datasource;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import static org.junit.jupiter.api.Assertions.*;

class SchemaScopeTest {
    @Test void scopeSelectsDefaultAndRejectsOtherSchemaWithoutAffectingUnscopedConnections() throws Exception {
        try (var scoped = DriverManager.getConnection("jdbc:h2:mem:scope1");
             var ordinary = DriverManager.getConnection("jdbc:h2:mem:scope2")) {
            scoped.createStatement().execute("CREATE SCHEMA CLIENT_A");
            SchemaScope.attach(scoped, "CLIENT_A");
            assertEquals("CLIENT_A", DataSourceService.normalizeSchema(scoped, null));
            assertEquals("CLIENT_A", DataSourceService.normalizeSchema(scoped, "client_a"));
            assertEquals("CLIENT_A", DataSourceService.schemaOf(scoped));
            assertThrows(ApiException.class, () -> DataSourceService.normalizeSchema(scoped, "PUBLIC"));
            assertEquals("PUBLIC", DataSourceService.normalizeSchema(ordinary, null));
        }
    }
    @Test void omittedScopeAndExplicitClearRemainDistinctOnUpdate() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertFalse(mapper.readValue("{}", DataSourceEntity.class).isSchemaScopeProvided());
        var cleared = mapper.readValue("{\"schemaScope\":null}", DataSourceEntity.class);
        assertTrue(cleared.isSchemaScopeProvided());
        assertNull(cleared.getSchemaScope());
    }
}
