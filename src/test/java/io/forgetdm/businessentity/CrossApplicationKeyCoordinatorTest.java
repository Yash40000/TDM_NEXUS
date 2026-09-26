package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.JsonNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.provision.CoordinatedKeyManifestRegistry;
import io.forgetdm.subset.SubsetService;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Coordinated extraction across two applications held in two separate H2 databases:
 * core banking (CUSTOMERS, ACCOUNTS) and cards (CARDHOLDERS, CARDS, CARD_TXN).
 */
class CrossApplicationKeyCoordinatorTest {

    private static final long CORE = 1L;
    private static final long CARDS = 2L;
    private static final Map<String, String> APP_TO_UNIT = Map.of("core", "slice-core", "cards", "slice-cards");

    /** Plans each application with the real SubsetService against its own H2 database. */
    private static final class H2Planner implements CrossApplicationKeyCoordinator.ApplicationPlanner {
        final Map<Long, SubsetService> services = new LinkedHashMap<>();
        int plans;

        @Override
        public SubsetService.SubsetPlan plan(Long datasetId, JsonNode spec, List<SubsetService.SeedKeys> seeds) {
            plans++;
            SubsetService service = services.get(datasetId);
            if (seeds.isEmpty()) {
                return service.planWithDirectives(datasetId, "PUBLIC", spec.path("driverTable").asText(),
                        spec.path("filter").asText(null), spec.path("maxDriverRows").asInt(0), true, true,
                        List.of(), List.of(), Map.of());
            }
            return service.planWithSeeds(datasetId, "PUBLIC", seeds, true, true, List.of(), List.of(), Map.of());
        }

        @Override
        public SubsetService.SubsetPlan extend(Long datasetId, JsonNode spec, SubsetService.SubsetPlan base,
                                               List<SubsetService.SeedKeys> newSeeds) {
            plans++;
            return services.get(datasetId).extendWithSeeds(datasetId, "PUBLIC", base, newSeeds, true, true,
                    List.of(), List.of(), Map.of());
        }

        @Override
        public Set<String> columnValues(Long datasetId, JsonNode spec, SubsetService.SubsetPlan plan,
                                        String table, String column) {
            return services.get(datasetId).columnValues(datasetId, "PUBLIC", plan, table, column);
        }
    }

    private static SubsetService h2Service(String url, long id) {
        DataSourceEntity source = new DataSourceEntity();
        source.setId(id);
        source.setKind("H2");
        source.setJdbcUrl(url);
        DataSourceService dataSources = new DataSourceService(null, null, null, null, null) {
            @Override
            public DataSourceEntity get(Long requested) {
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

    private static void run(String url, String... statements) throws SQLException {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            for (String sql : statements) st.execute(sql);
        }
    }

    /** Customer 1's card pays from customer 2's account (a joint account) in transaction 31. */
    private static H2Planner bank() throws SQLException {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String coreUrl = "jdbc:h2:mem:core_" + suffix + ";DB_CLOSE_DELAY=-1";
        String cardsUrl = "jdbc:h2:mem:cards_" + suffix + ";DB_CLOSE_DELAY=-1";
        run(coreUrl,
                "CREATE TABLE CUSTOMERS (ID INT PRIMARY KEY, NAME VARCHAR(40))",
                "CREATE TABLE ACCOUNTS (ID INT PRIMARY KEY, CUSTOMER_ID INT NOT NULL REFERENCES CUSTOMERS(ID))",
                "INSERT INTO CUSTOMERS VALUES (1,'A'),(2,'B'),(3,'C')",
                "INSERT INTO ACCOUNTS VALUES (100,1),(101,2),(102,3)");
        run(cardsUrl,
                "CREATE TABLE CARDHOLDERS (ID INT PRIMARY KEY, CORE_CUSTOMER_ID INT NOT NULL)",
                "CREATE TABLE CARDS (ID INT PRIMARY KEY, CARDHOLDER_ID INT NOT NULL REFERENCES CARDHOLDERS(ID))",
                "CREATE TABLE CARD_TXN (ID INT PRIMARY KEY, CARD_ID INT NOT NULL REFERENCES CARDS(ID), CORE_ACCOUNT_ID INT)",
                "INSERT INTO CARDHOLDERS VALUES (10,1),(11,2),(12,3)",
                "INSERT INTO CARDS VALUES (20,10),(21,11),(22,12)",
                "INSERT INTO CARD_TXN VALUES (30,20,100),(31,20,101),(32,22,102)");
        H2Planner planner = new H2Planner();
        planner.services.put(CORE, h2Service(coreUrl, CORE));
        planner.services.put(CARDS, h2Service(cardsUrl, CARDS));
        return planner;
    }

    private static CrossApplicationTopology.Link customerLink(boolean q1, boolean q2) {
        return new CrossApplicationTopology.Link("customer-cardholder", "PARENT_CHILD", "ENTITY_ARCHITECTURE", "AUTO",
                true, "core", "CUSTOMERS", "ID", "cards", "CARDHOLDERS", "CORE_CUSTOMER_ID", q1, q2);
    }

    private static CrossApplicationTopology.Link accountLink(boolean q1, boolean q2) {
        return new CrossApplicationTopology.Link("account-txn", "PARENT_CHILD", "ENTITY_ARCHITECTURE", "AUTO",
                true, "core", "ACCOUNTS", "ID", "cards", "CARD_TXN", "CORE_ACCOUNT_ID", q1, q2);
    }

    private static List<CrossApplicationKeyCoordinator.Unit> units(boolean coreInPlace, boolean cardsInPlace) {
        Map<String, Object> coreSpec = new LinkedHashMap<>();
        coreSpec.put("driverTable", "CUSTOMERS");
        coreSpec.put("filter", "ID = 1");
        coreSpec.put("maxDriverRows", 1);
        coreSpec.put("requireExactRootRows", true);
        Map<String, Object> cardsSpec = new LinkedHashMap<>();
        cardsSpec.put("driverTable", "CARDHOLDERS");
        cardsSpec.put("maxDriverRows", 1);
        cardsSpec.put("requireExactRootRows", true);
        List<CrossApplicationKeyCoordinator.Unit> out = new ArrayList<>();
        out.add(new CrossApplicationKeyCoordinator.Unit("slice-core", CORE, "Core banking", coreSpec, coreInPlace));
        out.add(new CrossApplicationKeyCoordinator.Unit("slice-cards", CARDS, "Cards", cardsSpec, cardsInPlace));
        return out;
    }

    private static CrossApplicationKeyCoordinator coordinator(H2Planner planner, CoordinatedKeyManifestRegistry registry) {
        return new CrossApplicationKeyCoordinator(planner, registry, null, "test-secret");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> manifestRef(CrossApplicationKeyCoordinator.Unit unit) {
        return (Map<String, Object>) unit.spec().get("coordinatedKeyManifest");
    }

    @Test
    void rootSelectionIsPushedIntoTheLinkedApplicationAndFrozen() throws Exception {
        H2Planner planner = bank();
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);

        CrossApplicationKeyCoordinator.Outcome outcome = coordinator(planner, registry).coordinate(
                "core", APP_TO_UNIT, units, List.of(customerLink(true, true)), List.of());

        assertEquals(CrossApplicationKeyCoordinator.Mode.KEYS, outcome.mode());
        Map<String, Object> coreRef = manifestRef(units.get(0));
        Map<String, Object> cardsRef = manifestRef(units.get(1));
        SubsetService.SubsetPlan core = registry.take(outcome.manifestId(), "slice-core", (String) coreRef.get("planDigest"));
        SubsetService.SubsetPlan cards = registry.take(outcome.manifestId(), "slice-cards", (String) cardsRef.get("planDigest"));
        assertEquals(Set.of("1"), core.slices.get("CUSTOMERS").pkValues());
        assertEquals(Set.of("100"), core.slices.get("ACCOUNTS").pkValues());
        // Only customer 1's cardholder, card and transactions: not the linked application's own "first N".
        assertEquals(Set.of("10"), cards.slices.get("CARDHOLDERS").pkValues());
        assertEquals(Set.of("20"), cards.slices.get("CARDS").pkValues());
        assertEquals(Set.of("30", "31"), cards.slices.get("CARD_TXN").pkValues());
        // Linked application loses its own limit and exact-count assertion; the root keeps both.
        assertEquals(0, units.get(1).spec().get("maxDriverRows"));
        assertFalse(units.get(1).spec().containsKey("requireExactRootRows"));
        assertEquals(true, units.get(0).spec().get("requireExactRootRows"));
        assertEquals("ROOT", coreRef.get("role"));
        assertEquals("LINKED", cardsRef.get("role"));
        assertEquals(coreRef.get("manifestHash"), cardsRef.get("manifestHash"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void linkedKeysShareOneSaltInBothApplications() throws Exception {
        H2Planner planner = bank();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);

        coordinator(planner, new CoordinatedKeyManifestRegistry()).coordinate(
                "core", APP_TO_UNIT, units, List.of(customerLink(true, true)), List.of());

        Map<String, String> coreSalts = (Map<String, String>) units.get(0).spec().get("coordinatedKeySalts");
        Map<String, String> cardsSalts = (Map<String, String>) units.get(1).spec().get("coordinatedKeySalts");
        assertNotNull(coreSalts.get("customers.id"));
        assertEquals(coreSalts.get("customers.id"), cardsSalts.get("cardholders.core_customer_id"));
    }

    @Test
    void keysComingBackFromTheLinkedApplicationAreFollowedUntilNothingChanges() throws Exception {
        H2Planner planner = bank();
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);

        units.get(0).spec().remove("requireExactRootRows");   // a manual release may grow past its root limit

        CrossApplicationKeyCoordinator.Outcome outcome = coordinator(planner, registry).coordinate(
                "core", APP_TO_UNIT, units, List.of(customerLink(true, true), accountLink(true, false)), List.of());

        SubsetService.SubsetPlan core = registry.take(outcome.manifestId(), "slice-core", null);
        SubsetService.SubsetPlan cards = registry.take(outcome.manifestId(), "slice-cards", null);
        // Transaction 31 references account 101, whose owner is customer 2: both must be delivered, and customer 2's
        // own cards follow.
        assertEquals(Set.of("100", "101"), core.slices.get("ACCOUNTS").pkValues());
        assertEquals(Set.of("1", "2"), core.slices.get("CUSTOMERS").pkValues());
        assertEquals(Set.of("10", "11"), cards.slices.get("CARDHOLDERS").pkValues());
        assertTrue(cards.warnings.isEmpty());
        assertTrue((Integer) outcome.evidence().get("passes") > 1);
        assertEquals(1, outcome.evidence().get("rootRecordsSelected"));
        assertEquals(2, outcome.evidence().get("rootRecordsDelivered"));
    }

    @Test
    void referencesThatCannotBeFollowedAreReportedAsOrphans() throws Exception {
        H2Planner planner = bank();
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);

        CrossApplicationKeyCoordinator.Outcome outcome = coordinator(planner, registry).coordinate(
                "core", APP_TO_UNIT, units, List.of(customerLink(true, true), accountLink(false, false)), List.of());

        SubsetService.SubsetPlan cards = registry.take(outcome.manifestId(), "slice-cards", null);
        assertEquals(1, cards.warnings.size());
        assertTrue(cards.warnings.get(0).contains("1 value(s)"));
        assertTrue(cards.warnings.get(0).contains("account-txn"));
    }

    @Test
    void exactRootCountIsCheckedBeforeSubmissionWhenLinksPullInMoreRootRecords() throws Exception {
        H2Planner planner = bank();
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry();

        ApiException refused = assertThrows(ApiException.class, () -> coordinator(planner, registry).coordinate(
                "core", APP_TO_UNIT, units(false, false),
                List.of(customerLink(true, true), accountLink(true, false)), List.of()));

        assertTrue(refused.getMessage().contains("exactly 1 root records"));
        assertTrue(refused.getMessage().contains("delivers 2"));
    }

    @Test
    void incompleteLinkedSelectionIsRefusedForApprovedRequirements() throws Exception {
        H2Planner planner = bank();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);
        units.get(1).spec().put("requireCompleteTraversal", true);

        ApiException refused = assertThrows(ApiException.class, () -> coordinator(planner,
                new CoordinatedKeyManifestRegistry()).coordinate("core", APP_TO_UNIT, units,
                List.of(customerLink(true, true), accountLink(false, false)), List.of()));

        assertTrue(refused.getMessage().contains("incomplete"));
        assertTrue(refused.getMessage().contains("Cards"));
    }

    @Test
    void differentKeyTransformationsStopTheLaunchBeforeAnyPlanning() throws Exception {
        H2Planner planner = bank();
        List<Map<String, Object>> rules = List.of(Map.of("sliceId", "core", "table", "CUSTOMERS", "column", "ID",
                "executionAction", "MASK", "maskFunction", "TOKENIZE"));

        ApiException refused = assertThrows(ApiException.class, () -> coordinator(planner,
                new CoordinatedKeyManifestRegistry()).coordinate("core", APP_TO_UNIT, units(false, false),
                List.of(customerLink(true, true)), rules));

        assertTrue(refused.getMessage().contains("transformed inconsistently"));
        assertEquals(0, planner.plans);
    }

    @Test
    void unreachableApplicationStopsTheLaunch() throws Exception {
        H2Planner planner = bank();

        ApiException refused = assertThrows(ApiException.class, () -> coordinator(planner,
                new CoordinatedKeyManifestRegistry()).coordinate("core", APP_TO_UNIT, units(false, false),
                List.of(customerLink(true, false)), List.of()));

        assertTrue(refused.getMessage().contains("Cards"));
        assertEquals(0, planner.plans);
    }

    @Test
    void inPlaceRunsShareSaltsButNeverMixWithCopyRoutes() throws Exception {
        H2Planner planner = bank();
        assertThrows(ApiException.class, () -> coordinator(planner, new CoordinatedKeyManifestRegistry())
                .coordinate("core", APP_TO_UNIT, units(true, false), List.of(customerLink(true, true)), List.of()));

        List<CrossApplicationKeyCoordinator.Unit> allInPlace = units(true, true);
        CrossApplicationKeyCoordinator.Outcome outcome = coordinator(planner, new CoordinatedKeyManifestRegistry())
                .coordinate("core", APP_TO_UNIT, allInPlace, List.of(customerLink(true, true)), List.of());

        assertEquals(CrossApplicationKeyCoordinator.Mode.SALTS_ONLY, outcome.mode());
        assertEquals(true, allInPlace.get(1).spec().get("coordinatedInPlaceFullTableOnly"));
        assertFalse(allInPlace.get(1).spec().containsKey("coordinatedKeyManifest"));
        assertEquals(0, planner.plans);
    }

    @Test
    void runWithoutCrossApplicationLinksIsLeftAlone() throws Exception {
        H2Planner planner = bank();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);

        CrossApplicationKeyCoordinator.Outcome outcome = coordinator(planner, new CoordinatedKeyManifestRegistry())
                .coordinate("core", APP_TO_UNIT, units.subList(0, 1), List.of(), List.of());

        assertEquals(CrossApplicationKeyCoordinator.Mode.NOT_APPLICABLE, outcome.mode());
        assertFalse(units.get(0).spec().containsKey("coordinatedKeyManifest"));
        assertEquals(0, planner.plans);
    }

    @Test
    void evidenceCarriesCountsAndDigestsButNoKeyValues() throws Exception {
        H2Planner planner = bank();
        List<CrossApplicationKeyCoordinator.Unit> units = units(false, false);

        CrossApplicationKeyCoordinator.Outcome outcome = coordinator(planner, new CoordinatedKeyManifestRegistry())
                .coordinate("core", APP_TO_UNIT, units, List.of(customerLink(true, true)), List.of());

        String evidence = String.valueOf(outcome.evidence());
        assertTrue(evidence.contains("valuesDigest"));
        assertTrue(evidence.contains("plannedRows"));
        assertFalse(evidence.contains("pkValues"));
        assertNotNull(outcome.evidence().get("manifestHash"));
    }
}
