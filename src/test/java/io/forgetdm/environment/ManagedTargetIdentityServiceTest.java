package io.forgetdm.environment;
import io.forgetdm.datasource.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ManagedTargetIdentityServiceTest {
 @Test void alternateAliasForSamePhysicalH2DatabaseIsManaged(){
  var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:identity"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa",""));jdbc.execute("CREATE TABLE tdm_environment_connections(data_source_id BIGINT)");jdbc.update("INSERT INTO tdm_environment_connections VALUES(1)");
  var repo=mock(DataSourceRepository.class);var a=new DataSourceEntity();a.setId(1L);a.setKind("H2");a.setJdbcUrl("jdbc:h2:mem:physical;MODE=PostgreSQL");var b=new DataSourceEntity();b.setId(2L);b.setKind("H2");b.setJdbcUrl("jdbc:h2:mem:physical;DATABASE_TO_LOWER=TRUE");
  when(repo.findById(2L)).thenReturn(Optional.of(b));when(repo.findAllById(any())).thenReturn(List.of(a));var service=new ManagedTargetIdentityService(repo,mock(ConnectionFactory.class),jdbc);
  assertTrue(service.managed(1L));assertTrue(service.managed(2L));b.setJdbcUrl("jdbc:h2:mem:other");assertFalse(service.managed(2L));
 }
}
