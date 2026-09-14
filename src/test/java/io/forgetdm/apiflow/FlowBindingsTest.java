package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class FlowBindingsTest {
    @Test
    void equalityRetainsJsonTypesAndMissingFieldsNeverPass() {
        assertTrue(FlowBindings.assertMatches(IntNode.valueOf(3), IntNode.valueOf(3), null));
        assertTrue(FlowBindings.assertMatches(NullNode.instance, NullNode.instance, "EQUALS"));
        assertFalse(FlowBindings.assertMatches(IntNode.valueOf(3), TextNode.valueOf("3"), "EQUALS"));
        assertFalse(FlowBindings.assertMatches(MissingNode.getInstance(), MissingNode.getInstance(), "EQUALS"));
        assertFalse(FlowBindings.assertMatches(TextNode.valueOf("same"), TextNode.valueOf("same"), "UNKNOWN"));
    }

    @Test
    void dateCutoffIsInclusiveAndComparesInstantsRatherThanText() {
        TextNode cutoff = TextNode.valueOf("2026-09-02T00:00:00Z");
        assertTrue(FlowBindings.assertMatches(cutoff, cutoff, "AT_OR_AFTER"));
        assertTrue(FlowBindings.assertMatches(TextNode.valueOf("2026-09-02T00:00:00.000000001Z"), cutoff, "AT_OR_AFTER"));
        assertTrue(FlowBindings.assertMatches(TextNode.valueOf("2026-09-02T03:00:00+02:00"), cutoff, "AT_OR_AFTER"));
        assertFalse(FlowBindings.assertMatches(TextNode.valueOf("2026-09-02T00:59:59+01:00"), cutoff, "AT_OR_AFTER"));
        assertFalse(FlowBindings.assertMatches(TextNode.valueOf("2026-09-01T23:59:59.999999999Z"), cutoff, "AT_OR_AFTER"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "", "2026-09-02", "2026-09-02T00:00:00", "2026-99-99T00:00:00Z"})
    void invalidInstantStringsFailClosedWithoutThrowingProviderData(String invalid) {
        TextNode valid = TextNode.valueOf("2026-09-02T00:00:00Z"), bad = TextNode.valueOf(invalid);
        assertFalse(FlowBindings.assertMatches(bad, valid, "AT_OR_AFTER"));
        assertFalse(FlowBindings.assertMatches(valid, bad, "AT_OR_AFTER"));
    }

    @Test
    void nullOrNumericDatesCannotBeCoercedToInstants() {
        TextNode valid = TextNode.valueOf("2026-09-02T00:00:00Z");
        assertFalse(FlowBindings.assertMatches(null, valid, "AT_OR_AFTER"));
        assertFalse(FlowBindings.assertMatches(NullNode.instance, valid, "AT_OR_AFTER"));
        assertFalse(FlowBindings.assertMatches(IntNode.valueOf(123), valid, "AT_OR_AFTER"));
        assertFalse(FlowBindings.assertMatches(valid, IntNode.valueOf(123), "AT_OR_AFTER"));
    }

    @Test
    void cutoffBindingUsesTheFrozenInputValue() throws Exception {
        ObjectMapper json = new ObjectMapper();
        var context = json.readTree("{\"input\":{\"since\":\"2026-09-02T00:00:00Z\"}}");
        var cutoff = FlowBindings.resolve(TextNode.valueOf("{{input.since}}"), context);
        assertFalse(FlowBindings.assertMatches(TextNode.valueOf("2026-09-01T00:00:00Z"), cutoff, "AT_OR_AFTER"));
        assertTrue(FlowBindings.assertMatches(TextNode.valueOf("2026-09-03T00:00:00Z"), cutoff, "AT_OR_AFTER"));
    }
}
