package io.forgetdm.subset;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Seeded (linked-application) subset planning against an in-memory H2 database. */
class SubsetSeededPlanTest {

    private static SubsetService service(String url) {
        DataSourceEntity source = new DataSourceEntity();
        source.setId(1L);
        source.setKind("H2");
        source.setJdbcUrl(url);
        DataSourceService dataSources = new DataSourceService(null, null, null, null, null) {
            @Override
            public DataSourceEntity get(Long id) {
                return source;
            }
        };
        ConnectionFactory connections = new ConnectionFactory() {
            @Override
            public Connection open(DataSourceEntity ds) {
                try {
                    return DriverManager.getConnection(url);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        return new SubsetService(connections, dataSources);
    }

    private static void cardsSchema(String url) throws SQLException {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE CARDHOLDERS (ID INT PRIMARY KEY, CORE_CUSTOMER_NO VARCHAR(20) NOT NULL)");
            st.execute("CREATE TABLE CARDS (ID INT PRIMARY KEY, CARDHOLDER_ID INT NOT NULL REFERENCES CARDHOLDERS(ID))");
            st.execute("INSERT INTO CARDHOLDERS VALUES (1,'000123'),(2,'123'),(3,'000456')");
            st.execute("INSERT INTO CARDS VALUES (10,1),(11,1),(20,2),(30,3)");
        }
    }

    private static List<SubsetService.TableDirective> cardsDirectives(Integer cardsRowLimit) {
        return List.of(
                new SubsetService.TableDirective("CARDHOLDERS", true, null, "INHERIT", "YES", "YES", null),
                new SubsetService.TableDirective("CARDS", true, null, "INHERIT", "YES", "YES", cardsRowLimit));
    }

    @Test
    void seededPlanStartsFromLinkedValuesAndRunsTheClosure() throws Exception {
        String url = "jdbc:h2:mem:seeded_closure;DB_CLOSE_DELAY=-1";
        cardsSchema(url);

        SubsetService.SubsetPlan plan = service(url).planWithSeeds(1L, "PUBLIC",
                List.of(new SubsetService.SeedKeys("CARDHOLDERS", "CORE_CUSTOMER_NO", Set.of("000123", "000456"), "core")),
                true, true, cardsDirectives(null), List.of(), Map.of());

        assertTrue(plan.seeded);
        assertEquals(Set.of("1", "3"), plan.slices.get("CARDHOLDERS").pkValues());
        assertEquals(Set.of("10", "11", "30"), plan.slices.get("CARDS").pkValues());
        assertEquals(5L, plan.totalRows);
        assertEquals("CARDHOLDERS", plan.loadOrder.get(0));
    }

    @Test
    void characterKeysKeepLeadingZerosWhenMatched() throws Exception {
        String url = "jdbc:h2:mem:seeded_leading_zero;DB_CLOSE_DELAY=-1";
        cardsSchema(url);

        SubsetService.SubsetPlan plan = service(url).planWithSeeds(1L, "PUBLIC",
                List.of(new SubsetService.SeedKeys("CARDHOLDERS", "CORE_CUSTOMER_NO", Set.of("000123"), "core")),
                true, true, cardsDirectives(null), List.of(), Map.of());

        // '000123' must not also match the different business key '123'.
        assertEquals(Set.of("1"), plan.slices.get("CARDHOLDERS").pkValues());
    }

    @Test
    void perTableRowLimitThatDropsLinkedRowsIsReported() throws Exception {
        String url = "jdbc:h2:mem:seeded_row_limit;DB_CLOSE_DELAY=-1";
        cardsSchema(url);

        SubsetService.SubsetPlan plan = service(url).planWithSeeds(1L, "PUBLIC",
                List.of(new SubsetService.SeedKeys("CARDHOLDERS", "CORE_CUSTOMER_NO", Set.of("000123"), "core")),
                true, true, cardsDirectives(1), List.of(), Map.of());

        assertEquals(1, plan.slices.get("CARDS").pkValues().size());
        assertTrue(plan.warnings.stream().anyMatch(w -> w.contains("linked application keys")));
    }

    @Test
    void seedIntoATableOutsideTheDataScopeIsRefused() throws Exception {
        String url = "jdbc:h2:mem:seeded_excluded;DB_CLOSE_DELAY=-1";
        cardsSchema(url);
        List<SubsetService.TableDirective> onlyCards = List.of(
                new SubsetService.TableDirective("CARDS", true, null, "INHERIT", "YES", "YES", null));

        ApiException refused = assertThrows(ApiException.class, () -> service(url).planWithSeeds(1L, "PUBLIC",
                List.of(new SubsetService.SeedKeys("CARDHOLDERS", "CORE_CUSTOMER_NO", Set.of("000123"), "core")),
                true, true, onlyCards, List.of(), Map.of()));

        assertTrue(refused.getMessage().contains("not included"));
    }

    @Test
    void emptySeedValuesSelectNothingButStillPlan() throws Exception {
        String url = "jdbc:h2:mem:seeded_empty;DB_CLOSE_DELAY=-1";
        cardsSchema(url);

        SubsetService.SubsetPlan plan = service(url).planWithSeeds(1L, "PUBLIC",
                List.of(new SubsetService.SeedKeys("CARDHOLDERS", "CORE_CUSTOMER_NO", Set.of(), "core")),
                true, true, cardsDirectives(null), List.of(), Map.of());

        assertEquals(0L, plan.totalRows);
        assertFalse(plan.slices.containsKey("CARDS"));
    }

    @Test
    void columnValuesReturnsTheLinkedColumnForSelectedRows() throws Exception {
        String url = "jdbc:h2:mem:seeded_column_values;DB_CLOSE_DELAY=-1";
        cardsSchema(url);
        SubsetService service = service(url);
        SubsetService.SubsetPlan plan = service.planWithSeeds(1L, "PUBLIC",
                List.of(new SubsetService.SeedKeys("CARDHOLDERS", "CORE_CUSTOMER_NO", Set.of("000123", "000456"), "core")),
                true, true, cardsDirectives(null), List.of(), Map.of());

        assertEquals(Set.of("000123", "000456"),
                service.columnValues(1L, "PUBLIC", plan, "cardholders", "CORE_CUSTOMER_NO"));
        assertEquals(Set.of("1", "3"), service.columnValues(1L, "PUBLIC", plan, "CARDHOLDERS", "ID"));
        assertTrue(service.columnValues(1L, "PUBLIC", plan, "UNKNOWN", "ID").isEmpty());
    }
}
