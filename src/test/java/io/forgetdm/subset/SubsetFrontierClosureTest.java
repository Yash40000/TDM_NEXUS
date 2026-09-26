package io.forgetdm.subset;

import io.forgetdm.core.JdbcKeyBinder;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.subset.bench.SubsetScaleBenchmark;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Frontier closure, plan extension, temp-table key joins and catalog caching on H2. */
class SubsetFrontierClosureTest {

    private static String url() {
        return "jdbc:h2:mem:frontier_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
    }

    private static SubsetService service(String url, SubsetScaleBenchmark.Counters counters) {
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
                    return SubsetScaleBenchmark.counting(DriverManager.getConnection(url), counters);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        return new SubsetService(connections, dataSources);
    }

    private static void run(String url, String... statements) throws SQLException {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            for (String sql : statements) st.execute(sql);
        }
    }

    private static Map<String, Set<String>> keys(SubsetService.SubsetPlan plan) {
        Map<String, Set<String>> out = new TreeMap<>();
        plan.slices.forEach((t, s) -> out.put(t.toUpperCase(), new TreeSet<>(s.pkValues())));
        return out;
    }

    /** Customers, their accounts, and a self-referencing employee chain that manages accounts. */
    private static String bank() throws SQLException {
        String url = url();
        run(url,
                "CREATE TABLE EMPLOYEES (ID INT PRIMARY KEY, MANAGER_ID INT REFERENCES EMPLOYEES(ID))",
                "CREATE TABLE CUSTOMERS (ID INT PRIMARY KEY, NAME VARCHAR(20))",
                "CREATE TABLE ACCOUNTS (ID INT PRIMARY KEY, CUSTOMER_ID INT NOT NULL REFERENCES CUSTOMERS(ID), "
                        + "OFFICER_ID INT REFERENCES EMPLOYEES(ID))",
                "INSERT INTO EMPLOYEES VALUES (1, NULL), (2, 1), (3, 2), (4, 3), (5, 1)",
                "INSERT INTO CUSTOMERS VALUES (10,'A'), (11,'B'), (12,'C')",
                "INSERT INTO ACCOUNTS VALUES (100,10,4), (101,11,5), (102,12,NULL)");
        return url;
    }

    /** Customers pull their accounts; accounts and employees only pull parents (no fan-out through employees). */
    private static final List<SubsetService.TableDirective> DIRECTIVES = List.of(
            new SubsetService.TableDirective("CUSTOMERS", true, null, "INHERIT", "YES", "YES", null),
            new SubsetService.TableDirective("ACCOUNTS", true, null, "INHERIT", "YES", "NO", null),
            new SubsetService.TableDirective("EMPLOYEES", true, null, "INHERIT", "YES", "NO", null));

    @Test
    void closureFollowsASelfReferencingChainToTheTop() throws Exception {
        String url = bank();

        SubsetService.SubsetPlan plan = service(url, new SubsetScaleBenchmark.Counters())
                .planWithDirectives(1L, "PUBLIC", "CUSTOMERS", "ID = 10", 0, true, true, DIRECTIVES, List.of(), Map.of());

        // Account 100's officer is employee 4, whose managers are 3, 2 and 1.
        assertEquals(Set.of("100"), plan.slices.get("ACCOUNTS").pkValues());
        assertEquals(Set.of("1", "2", "3", "4"), new TreeSet<>(plan.slices.get("EMPLOYEES").pkValues()));
    }

    @Test
    void extendingAPlanEqualsPlanningWithAllSeedsAtOnce() throws Exception {
        String url = bank();
        SubsetService service = service(url, new SubsetScaleBenchmark.Counters());
        var first = List.of(new SubsetService.SeedKeys("CUSTOMERS", "ID", Set.of("10"), "test"));
        var second = List.of(new SubsetService.SeedKeys("CUSTOMERS", "ID", Set.of("11"), "test"));
        var both = List.of(new SubsetService.SeedKeys("CUSTOMERS", "ID", Set.of("10", "11"), "test"));

        SubsetService.SubsetPlan base = service.planWithSeeds(1L, "PUBLIC", first, true, true, DIRECTIVES, List.of(), Map.of());
        SubsetService.SubsetPlan extended = service.extendWithSeeds(1L, "PUBLIC", base, second, true, true,
                DIRECTIVES, List.of(), Map.of());
        SubsetService.SubsetPlan fresh = service.planWithSeeds(1L, "PUBLIC", both, true, true, DIRECTIVES, List.of(), Map.of());

        assertEquals(keys(fresh), keys(extended));
        assertEquals(fresh.totalRows, extended.totalRows);
        assertEquals(Set.of("10"), base.slices.get("CUSTOMERS").pkValues());   // the base plan is not modified
    }

    @Test
    void temporaryKeyTableGivesTheSameSelectionAsInLists() throws Exception {
        String url = bank();
        SubsetScaleBenchmark.Counters counters = new SubsetScaleBenchmark.Counters();
        SubsetService inLists = service(url, new SubsetScaleBenchmark.Counters());
        SubsetService keyTable = service(url, counters);
        keyTable.setKeyTableThreshold(1);

        SubsetService.SubsetPlan a = inLists.plan(1L, "PUBLIC", "CUSTOMERS", null, 0, true, true, true, List.of());
        SubsetService.SubsetPlan b = keyTable.plan(1L, "PUBLIC", "CUSTOMERS", null, 0, true, true, true, List.of());

        assertEquals(keys(a), keys(b));
        assertTrue(counters.sql.stream().anyMatch(sql -> sql.startsWith("CREATE LOCAL TEMPORARY TABLE fdm_keys_")));
        assertTrue(counters.sql.stream().anyMatch(sql -> sql.startsWith("DROP TABLE IF EXISTS fdm_keys_")));
    }

    @Test
    void catalogFactsAreReadOnceAndCanBeInvalidated() throws Exception {
        String url = bank();
        SubsetScaleBenchmark.Counters counters = new SubsetScaleBenchmark.Counters();
        SubsetService service = service(url, counters);
        List<SubsetService.TableDirective> directives = DIRECTIVES;

        service.planWithDirectives(1L, "PUBLIC", "CUSTOMERS", "ID = 10", 0, true, true, directives, List.of(), Map.of());
        long cold = counters.metadataCalls.get();
        service.planWithDirectives(1L, "PUBLIC", "CUSTOMERS", "ID = 10", 0, true, true, directives, List.of(), Map.of());
        long warm = counters.metadataCalls.get() - cold;
        service.invalidateCatalog(1L);
        service.planWithDirectives(1L, "PUBLIC", "CUSTOMERS", "ID = 10", 0, true, true, directives, List.of(), Map.of());
        long afterInvalidate = counters.metadataCalls.get() - cold - warm;

        assertTrue(cold > 0);
        assertTrue(warm < cold, "warm plan should reuse cached catalog facts: cold=" + cold + " warm=" + warm);
        assertEquals(cold, afterInvalidate);
    }

    @Test
    void failedKeyTableSetupLeavesTheTransactionUsable() throws Exception {
        String url = bank();
        try (Connection c = DriverManager.getConnection(url)) {
            c.setAutoCommit(false);
            JdbcKeyBinder.KeyType type = JdbcKeyBinder.column(c, "PUBLIC", "CUSTOMERS", "ID");

            assertNull(KeyTempTable.open(c, "\"PUBLIC\".\"NO_SUCH_TABLE\"", "\"ID\"", type, Set.of("10")));
            try (KeyTempTable keys = KeyTempTable.open(c, "\"PUBLIC\".\"CUSTOMERS\"", "\"ID\"", type,
                    new LinkedHashSet<>(List.of("10", "12")))) {
                assertNotNull(keys);
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM CUSTOMERS WHERE ID IN " + keys.inSubquery())) {
                    rs.next();
                    assertEquals(2, rs.getInt(1));
                }
            }
            c.commit();
        }
    }
}
