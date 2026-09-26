package io.forgetdm.businessentity;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossApplicationTopologyTest {

    private static final Map<String, String> APP_TO_UNIT = Map.of("core", "u-core", "cards", "u-cards", "loans", "u-loans");

    private static CrossApplicationTopology.Link link(String id, String kind, String parentApp, String parentTable,
                                                      String parentColumn, String childApp, String childTable,
                                                      String childColumn, boolean q1, boolean q2) {
        return new CrossApplicationTopology.Link(id, kind, "ENTITY_ARCHITECTURE", "AUTO", true,
                parentApp, parentTable, parentColumn, childApp, childTable, childColumn, q1, q2);
    }

    @Test
    void rootReachesLinkedApplicationsInBothDirectionsWhenQ1AndQ2AreOn() {
        var links = List.of(
                link("cust-cardholder", "PARENT_CHILD", "core", "customers", "customer_id",
                        "cards", "cardholders", "core_customer_id", true, true),
                link("cust-loan", "PARENT_CHILD", "core", "customers", "customer_id",
                        "loans", "loan_parties", "customer_ref", true, true));

        var analysis = CrossApplicationTopology.analyze("core", APP_TO_UNIT,
                List.of("u-core", "u-cards", "u-loans"), links, Map.of());

        assertTrue(analysis.ready());
        assertTrue(analysis.linked());
        assertEquals(List.of("u-core", "u-cards", "u-loans"), analysis.order());
        assertEquals(4, analysis.propagations().size());
        assertEquals("u-core", analysis.propagations().get(0).fromUnit());
    }

    @Test
    void applicationWithoutAPathFromTheRootBlocksCoordination() {
        var links = List.of(link("cust-cardholder", "PARENT_CHILD", "core", "customers", "customer_id",
                "cards", "cardholders", "core_customer_id", true, true));

        var analysis = CrossApplicationTopology.analyze("core", APP_TO_UNIT,
                List.of("u-core", "u-cards", "u-loans"), links, Map.of("u-loans", "Loans"));

        assertFalse(analysis.ready());
        assertEquals(Set.of("u-loans"), analysis.unreachable());
        assertTrue(analysis.blockers().get(0).contains("Loans"));
    }

    @Test
    void q2OffMeansTheParentCannotPushKeysToTheChildApplication() {
        var links = List.of(link("cust-cardholder", "PARENT_CHILD", "core", "customers", "customer_id",
                "cards", "cardholders", "core_customer_id", true, false));

        var analysis = CrossApplicationTopology.analyze("core", APP_TO_UNIT, List.of("u-core", "u-cards"), links, Map.of());

        assertFalse(analysis.ready());
        assertEquals(Set.of("u-cards"), analysis.unreachable());
        assertEquals(1, analysis.propagations().size());
        assertFalse(analysis.propagations().get(0).parentToChild());
    }

    @Test
    void referenceLinksOnlyPullReferencedRowsAndSameAsFlowsBothWays() {
        var reference = List.of(link("branch-ref", "REFERENCE", "cards", "branches", "branch_code",
                "core", "accounts", "branch_code", true, true));
        var fromRoot = CrossApplicationTopology.analyze("core", APP_TO_UNIT, List.of("u-core", "u-cards"), reference, Map.of());
        assertTrue(fromRoot.ready());
        assertEquals(1, fromRoot.propagations().size());
        assertEquals("u-cards", fromRoot.propagations().get(0).toUnit());

        var sameAs = List.of(link("same-customer", "SAME_AS", "cards", "cardholders", "core_customer_id",
                "core", "customers", "customer_id", false, false));
        var both = CrossApplicationTopology.analyze("core", APP_TO_UNIT, List.of("u-core", "u-cards"), sameAs, Map.of());
        assertTrue(both.ready());
        assertEquals(2, both.propagations().size());
    }

    @Test
    void compositeKeysAndCrosswalkTranslationAreReportedAsBlockers() {
        var links = List.of(
                link("composite", "PARENT_CHILD", "core", "accounts", "bank_id,account_no",
                        "cards", "card_accounts", "bank_id,core_account_no", true, true),
                new CrossApplicationTopology.Link("crosswalk", "SAME_AS", "ENTITY_CROSSWALK", "AUTO", true,
                        "core", "customers", "customer_id", "loans", "loan_parties", "party_no", true, true));

        var analysis = CrossApplicationTopology.analyze("core", APP_TO_UNIT,
                List.of("u-core", "u-cards", "u-loans"), links, Map.of());

        assertFalse(analysis.ready());
        assertTrue(analysis.blockers().stream().anyMatch(b -> b.contains("composite keys")));
        assertTrue(analysis.blockers().stream().anyMatch(b -> b.contains("identity-crosswalk")));
    }

    @Test
    void disabledAndNoneRelationshipsCarryNoKeys() {
        var links = List.of(
                new CrossApplicationTopology.Link("off", "PARENT_CHILD", "ENTITY_ARCHITECTURE", "AUTO", false,
                        "core", "customers", "customer_id", "cards", "cardholders", "core_customer_id", true, true),
                new CrossApplicationTopology.Link("none", "PARENT_CHILD", "ENTITY_ARCHITECTURE", "NONE", true,
                        "core", "customers", "customer_id", "cards", "cardholders", "core_customer_id", true, true));

        var analysis = CrossApplicationTopology.analyze("core", APP_TO_UNIT, List.of("u-core", "u-cards"), links, Map.of());

        assertFalse(analysis.linked());
        assertFalse(analysis.ready());
    }

    @Test
    void singleApplicationRunIsNotCrossApplication() {
        var analysis = CrossApplicationTopology.analyze("core", APP_TO_UNIT, List.of("u-core"), List.of(), Map.of());

        assertFalse(analysis.crossApplication());
        assertTrue(analysis.ready());
    }

    @Test
    void linkedKeyColumnsShareOneSaltAcrossApplicationsIncludingTheirLocalJoins() {
        var links = List.of(
                link("cust-cardholder", "PARENT_CHILD", "core", "customers", "customer_id",
                        "cards", "cardholders", "core_customer_id", true, true),
                link("cust-account", "PARENT_CHILD", "core", "customers", "customer_id",
                        "core", "accounts", "customer_id", true, true),
                link("card-holder", "PARENT_CHILD", "cards", "cardholders", "cardholder_id",
                        "cards", "cards", "cardholder_id", true, true));

        var salts = CrossApplicationTopology.keySalts(APP_TO_UNIT, List.of("u-core", "u-cards"), links);

        String coreSalt = salts.get("u-core").get("customers.customer_id");
        assertEquals(coreSalt, salts.get("u-core").get("accounts.customer_id"));
        assertEquals(coreSalt, salts.get("u-cards").get("cardholders.core_customer_id"));
        assertTrue(coreSalt.startsWith("ri:x:"));
        // cardholder_id is joined only inside cards; it keeps the job's own salt grouping.
        assertFalse(salts.get("u-cards").containsKey("cards.cardholder_id"));
    }

    @Test
    void saltDoesNotDependOnRelationshipOrderOrUnitNames() {
        var first = link("a", "PARENT_CHILD", "core", "customers", "customer_id",
                "cards", "cardholders", "core_customer_id", true, true);
        var second = link("b", "PARENT_CHILD", "core", "customers", "customer_id",
                "loans", "loan_parties", "customer_ref", true, true);
        var units = List.of("u-core", "u-cards", "u-loans");

        var forward = CrossApplicationTopology.keySalts(APP_TO_UNIT, units, List.of(first, second));
        var reverse = CrossApplicationTopology.keySalts(APP_TO_UNIT, units, List.of(second, first));
        var renamed = CrossApplicationTopology.keySalts(
                Map.of("core", "x1", "cards", "x2", "loans", "x3"), List.of("x1", "x2", "x3"), List.of(first, second));

        assertEquals(forward, reverse);
        assertEquals(forward.get("u-cards").get("cardholders.core_customer_id"),
                renamed.get("x2").get("cardholders.core_customer_id"));
    }

    @Test
    void differentTransformationsOnLinkedKeysAreConflicts() {
        var crossLink = link("cust-cardholder", "PARENT_CHILD", "core", "customers", "customer_id",
                "cards", "cardholders", "core_customer_id", true, true);
        List<Map<String, Object>> rules = List.of(
                Map.of("sliceId", "core", "table", "customers", "column", "customer_id",
                        "executionAction", "MASK", "maskFunction", "TOKENIZE", "maskParam1", "C"),
                Map.of("sliceId", "cards", "table", "cardholders", "column", "core_customer_id",
                        "executionAction", "MASK", "maskFunction", "TOKENIZE", "maskParam1", "C"));

        assertTrue(CrossApplicationTopology.maskingConflicts(List.of(crossLink), rules).isEmpty());

        List<Map<String, Object>> oneSided = List.of(rules.get(0));
        List<String> conflicts = CrossApplicationTopology.maskingConflicts(List.of(crossLink), oneSided);
        assertEquals(1, conflicts.size());
        assertTrue(conflicts.get(0).contains("PASSTHROUGH"));

        List<Map<String, Object>> differentParam = List.of(rules.get(0),
                Map.of("sliceId", "cards", "table", "cardholders", "column", "core_customer_id",
                        "executionAction", "MASK", "maskFunction", "TOKENIZE", "maskParam1", "K"));
        assertNotEquals(List.of(), CrossApplicationTopology.maskingConflicts(List.of(crossLink), differentParam));
    }

    @Test
    void linksReadFromFrozenPlanMapsDefaultToEnabledWithBothDirections() {
        List<Map<String, Object>> raw = List.of(Map.of(
                "id", "r1", "parentSliceId", "core", "parentTable", "customers", "parentColumn", "customer_id",
                "childSliceId", "cards", "childTable", "cardholders", "childColumn", "core_customer_id"));

        var links = CrossApplicationTopology.linksFromMaps(raw);

        assertEquals(1, links.size());
        assertTrue(links.get(0).enabled());
        assertTrue(links.get(0).q1());
        assertTrue(links.get(0).q2());
        assertEquals("PARENT_CHILD", links.get(0).kind());
    }
}
