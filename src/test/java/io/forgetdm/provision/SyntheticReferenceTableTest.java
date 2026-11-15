package io.forgetdm.provision;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.synth.ReferenceTableSpec;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SyntheticReferenceTableTest {
    @Test
    void generatesOtherColumnsWhileCyclingUnchangedValuesFromSeparateTable() {
        Fixture fixture = new Fixture();
        var rows = fixture.generator.generateRows(new SyntheticGenService.GenTable("generated_orders", 5L, List.of(
                column("order_id", "SEQUENCE", null, true),
                column("valid_code", "REFERENCE_TABLE", "91|PUBLIC|REF_CODES|CODE", false),
                column("description", "STATUS", null, false))), 5, 42);
        assertEquals(List.of("A", "B", "A", "B", "A"), rows.stream().map(row -> row.get("valid_code")).toList());
        assertEquals(List.of("1", "2", "3", "4", "5"), rows.stream().map(row -> row.get("order_id")).toList());
        assertEquals(2, fixture.source.queryForObject("SELECT COUNT(*) FROM REF_CODES", Integer.class));
    }

    @Test
    void neverAltersOriginalValueToRepairUniqueCollision() {
        Fixture fixture = new Fixture();
        var table = new SyntheticGenService.GenTable("generated_orders", 3L, List.of(
                column("valid_code", "REFERENCE_TABLE", "91|PUBLIC|REF_CODES|CODE", true)));
        ApiException error = assertThrows(ApiException.class, () -> fixture.generator.generateRows(table, 3, 42));
        assertTrue(error.getMessage().contains("would repeat"));
    }

    @Test
    void refusesApprovedPiiAndMalformedBindings() {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class, () -> ReferenceTableSpec.parse("91|PUBLIC|REF_CODES|CODE;DELETE", "CYCLE"));
        fixture.metadata.update("INSERT INTO classifications(data_source_id,schema_name,table_name,column_name,status) VALUES (91,'PUBLIC','REF_CODES','CODE','APPROVED')");
        var table = new SyntheticGenService.GenTable("generated_orders", 1L, List.of(
                column("valid_code", "REFERENCE_TABLE", "91|PUBLIC|REF_CODES|CODE", false)));
        ApiException error = assertThrows(ApiException.class, () -> fixture.generator.generateRows(table, 1, 42));
        assertTrue(error.getMessage().contains("Approved PII"));
    }

    @Test
    void matchesOriginalValuesUsingAnotherGeneratedField() {
        Fixture fixture = new Fixture();
        for (String mode : List.of("MATCH_BEFORE", "MATCH_EACH")) {
            var rows = fixture.generator.generateRows(new SyntheticGenService.GenTable("generated_orders", 4L, List.of(
                    new SyntheticGenService.GenColumn("lookup_key", "ENUM", "x|y", null, false,
                            null, null, "VARCHAR", null, null),
                    new SyntheticGenService.GenColumn("valid_code", "REFERENCE_TABLE", "91|PUBLIC|REF_CODES|CODE|LOOKUP_KEY|lookup_key", mode,
                            false, null, null, "VARCHAR", null, null))), 4, 42);
            for (var row : rows) assertEquals(row.get("lookup_key").equals("x") ? "A" : "B", row.get("valid_code"));
        }
    }

    @Test
    void matchedReferenceFailsClosedForMissingOrConflictingSourceKey() {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class,
                () -> ReferenceTableSpec.parse("91|PUBLIC|REF_CODES|CODE", "MATCH_BEFORE"));
        var table = new SyntheticGenService.GenTable("generated_orders", 1L, List.of(
                new SyntheticGenService.GenColumn("lookup_key", "LITERAL", "missing", null, false,
                        null, null, "VARCHAR", null, null),
                new SyntheticGenService.GenColumn("valid_code", "REFERENCE_TABLE", "91|PUBLIC|REF_CODES|CODE|LOOKUP_KEY|lookup_key", "MATCH_EACH",
                        false, null, null, "VARCHAR", null, null)));
        assertTrue(assertThrows(ApiException.class, () -> fixture.generator.generateRows(table, 1, 42))
                .getMessage().contains("No original reference value"));
        fixture.source.update("INSERT INTO REF_CODES(LOOKUP_KEY,CODE) VALUES ('x','Z')");
        assertTrue(assertThrows(ApiException.class, () -> fixture.generator.generateRows(new SyntheticGenService.GenTable("generated_orders", 1L, List.of(
                new SyntheticGenService.GenColumn("lookup_key", "LITERAL", "x", null, false,
                        null, null, "VARCHAR", null, null),
                new SyntheticGenService.GenColumn("valid_code", "REFERENCE_TABLE", "91|PUBLIC|REF_CODES|CODE|LOOKUP_KEY|lookup_key", "MATCH_BEFORE",
                        false, null, null, "VARCHAR", null, null))), 1, 42)).getMessage().contains("conflicting values"));
    }

    private static SyntheticGenService.GenColumn column(String name, String generator, String param1, boolean primary) {
        return new SyntheticGenService.GenColumn(name, generator, param1,
                "REFERENCE_TABLE".equals(generator) ? "CYCLE" : null, primary,
                null, null, "VARCHAR", null, null);
    }

    private static final class Fixture {
        final JdbcTemplate source = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:reference_source_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1"));
        final JdbcTemplate metadata = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:reference_meta_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1"));
        final SyntheticGenService generator;

        Fixture() {
            source.execute("CREATE TABLE REF_CODES(LOOKUP_KEY VARCHAR(30) NOT NULL,CODE VARCHAR(30) NOT NULL)");
            source.update("INSERT INTO REF_CODES(LOOKUP_KEY,CODE) VALUES ('y','B'),('x','A')");
            metadata.execute("CREATE TABLE classifications(data_source_id BIGINT,schema_name VARCHAR(128),table_name VARCHAR(128),column_name VARCHAR(128),status VARCHAR(20))");
            DataSourceEntity ds = new DataSourceEntity();
            ds.setId(91L);
            ds.setKind("H2");
            ds.setJdbcUrl(((DriverManagerDataSource) source.getDataSource()).getUrl());
            ds.setRole("SOURCE");
            DataSourceService sources = mock(DataSourceService.class);
            when(sources.getSourceCapable(91L)).thenReturn(ds);
            generator = new SyntheticGenService(sources, new ConnectionFactory(), metadata, mock(AuditService.class), 1, 30);
        }
    }
}
