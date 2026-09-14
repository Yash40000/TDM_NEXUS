package io.forgetdm.subset;

import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubsetDirectiveTraversalTest {

    @Test
    void q2RelationshipFromNonPkBusinessKeyUsesSelectedParentPrimaryKeys() throws Exception {
        String url = "jdbc:h2:mem:subset_non_pk_q2;DB_CLOSE_DELAY=-1";
        try (var connection = DriverManager.getConnection(url)) {
            connection.createStatement().execute(
                    "CREATE TABLE PARENT (ID INT PRIMARY KEY, BUSINESS_NO VARCHAR(30) UNIQUE NOT NULL)");
            connection.createStatement().execute(
                    "CREATE TABLE CHILD (ID INT PRIMARY KEY, PARENT_BUSINESS_NO VARCHAR(30) NOT NULL)");
            connection.createStatement().execute(
                    "INSERT INTO PARENT VALUES (1,'A-100'),(2,'B-200')");
            connection.createStatement().execute(
                    "INSERT INTO CHILD VALUES (10,'A-100'),(11,'A-100'),(20,'B-200')");
        }

        DataSourceEntity source = new DataSourceEntity();
        source.setId(1L);
        source.setKind("H2");
        source.setJdbcUrl(url);
        DataSourceService dataSources = mock(DataSourceService.class);
        when(dataSources.get(1L)).thenReturn(source);
        ConnectionFactory connections = mock(ConnectionFactory.class);
        when(connections.open(source)).thenAnswer(ignored -> DriverManager.getConnection(url));
        SubsetService service = new SubsetService(connections, dataSources);

        SubsetService.SubsetPlan plan = service.planWithDirectives(
                1L, "PUBLIC", "PARENT", "ID = 1", 1,
                false, true,
                List.of(
                        new SubsetService.TableDirective("PARENT", true, null, "INHERIT", "NO", "YES", null),
                        new SubsetService.TableDirective("CHILD", true, null, "INHERIT", "NO", "YES", null)),
                List.of(new SubsetService.UserRelEdge(
                        "PARENT", "BUSINESS_NO", "CHILD", "PARENT_BUSINESS_NO", "business-key-link")),
                Map.of("parent->child", "Q2_ONLY"));

        assertEquals(Set.of("10", "11"), plan.slices.get("CHILD").pkValues());
        assertEquals(2, plan.rowCounts.get("CHILD"));
    }
}
