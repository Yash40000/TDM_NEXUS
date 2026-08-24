package io.forgetdm.businessentity;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EntityArchitectureMigrationTest {
    @Test
    void createsDurableWorkspaceColumnsAndImmutableVersionStore() {
        String url = "jdbc:h2:mem:be_architecture_v96_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table business_entities (id bigint primary key, status varchar(40))");
        jdbc.execute("create table business_entity_members (id bigint primary key, entity_id bigint not null, "
                + "schema_name varchar(200), table_name varchar(300), "
                + "constraint fk_v96_member_entity foreign key(entity_id) references business_entities(id) on delete cascade)");

        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V96__entity_architecture_durability.sql")).execute(dataSource);

        assertEquals(1, column(jdbc, "business_entities", "architecture_json"));
        assertEquals(1, column(jdbc, "business_entities", "published_version_no"));
        assertEquals(1, column(jdbc, "business_entity_members", "application_id"));
        assertEquals(1, column(jdbc, "business_entity_members", "compiled_filter_expr"));
        assertEquals(1, table(jdbc, "business_entity_architecture_versions"));

        jdbc.update("insert into business_entities(id,status) values (1,'DRAFT')");
        jdbc.update("insert into business_entity_architecture_versions "
                        + "(entity_id,version_no,lifecycle_status,definition_json,graph_json,layout_json,expanded_state_json,plan_mode) "
                        + "values (1,1,'DRAFT','{}','[]','{}','[]','PASSTHROUGH')");
        assertThrows(RuntimeException.class, () -> jdbc.update("insert into business_entity_architecture_versions "
                + "(entity_id,version_no,lifecycle_status,definition_json,graph_json,layout_json,expanded_state_json,plan_mode) "
                + "values (1,1,'DRAFT','{}','[]','{}','[]','PASSTHROUGH')"));
    }

    private static int table(JdbcTemplate jdbc, String name) {
        return jdbc.queryForObject("select count(*) from information_schema.tables where table_name=?",
                Integer.class, name);
    }

    private static int column(JdbcTemplate jdbc, String table, String column) {
        return jdbc.queryForObject("select count(*) from information_schema.columns where table_name=? and column_name=?",
                Integer.class, table, column);
    }
}
