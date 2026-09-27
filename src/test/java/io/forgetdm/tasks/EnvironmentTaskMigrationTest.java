package io.forgetdm.tasks;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

/** Run only against a dedicated disposable database supplied by the test operator. */
class EnvironmentTaskMigrationTest {
 @Test void fullPostgresMigrationChainSupportsNewTables() {
  String url=System.getenv("SCENARA_TASK_TEST_PG_URL");
  Assumptions.assumeTrue(url!=null && url.contains("/scenara_task_test"),"Requires an explicitly named disposable scenara_task_test database");
  var flyway=Flyway.configure().dataSource(url,"postgres","").locations("classpath:db/migration").load();
  flyway.migrate();flyway.validate();
  var jdbc=new JdbcTemplate(new DriverManagerDataSource(url,"postgres",""));
  for(String table:new String[]{"tdm_environments","tdm_environment_members","tdm_environment_connections","be_parameter_fields","be_parameter_values","tdm_tasks","tdm_task_runs","tdm_task_hook_runs"})
   assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class));
 }
}
