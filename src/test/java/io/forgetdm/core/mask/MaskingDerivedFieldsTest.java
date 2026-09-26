package io.forgetdm.core.mask;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.expr.FieldTemplate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DERIVED columns are built from the masked row; KEY=column keeps address parts and full addresses on one fake address. */
class MaskingDerivedFieldsTest {
    private final MaskingEngine engine = new MaskingEngine("derived-fields-test-key");

    private static MaskContext row(String... pairs) {
        MaskContext ctx = new MaskContext(1);
        for (int i = 0; i < pairs.length; i += 2) ctx.row.put(pairs[i], pairs[i + 1]);
        return ctx;
    }

    @Test
    void fullNameAndLast4AreRebuiltFromTheMaskedRow() {
        MaskContext ctx = row("first_name", "Asha", "last_name", "Rao", "full_name", "Asha Rao", "card", "4111 1111 1111 1234");
        ctx.masked.put("first_name", "Maria");
        ctx.masked.put("last_name", "Lopez");
        ctx.masked.put("card", "4929-0000-1111-9876");
        assertEquals("Maria Lopez", engine.mask(MaskFunction.DERIVED, "t.full_name", "Asha Rao", "${first_name} ${last_name}", null, ctx));
        assertEquals("LOPEZ, Maria", engine.mask(MaskFunction.DERIVED, "t.x", "whatever", "${last_name | upper}, ${first_name}", null, ctx));
        assertEquals("9876", engine.mask(MaskFunction.DERIVED, "t.last4", "1234", "${card | digits | right(4)}", null, ctx));
        assertEquals("M.L.", engine.mask(MaskFunction.DERIVED, "t.i", null, "${first_name | left(1)}.${last_name | left(1)}.", null, ctx),
                "an empty source column is still filled");
    }

    @Test
    void derivedNeverReadsTheOriginalOfAMaskedColumn() {
        MaskContext ctx = row("first_name", "Asha", "last_name", "Rao");
        ctx.masked.put("last_name", "Lopez");
        FieldTemplate.MissingFieldException missing = assertThrows(FieldTemplate.MissingFieldException.class,
                () -> engine.mask(MaskFunction.DERIVED, "t.full", "Asha Rao", "${first_name} ${last_name}", null, ctx));
        assertTrue(missing.getMessage().contains("first_name"));
        assertFalse(missing.getMessage().contains("Asha"), "errors must not leak source values");
        assertEquals(" Lopez", engine.mask(MaskFunction.DERIVED, "t.full", "Asha Rao", "${first_name} ${last_name}", "EMPTY", ctx));
        assertEquals("Lopez", engine.mask(MaskFunction.DERIVED, "t.full", "Asha Rao", "${first_name | default(\"\")}${last_name}", "EMPTY", ctx));
    }

    @Test
    void derivedNeedsARowContext() {
        assertThrows(IllegalArgumentException.class,
                () -> engine.mask(MaskFunction.DERIVED, "t.full", "Asha Rao", "${first_name}", null, null));
    }

    @Test
    void validatorChecksTheTemplateAndMissingFieldMode() {
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.DERIVED, "${first_name} ${last_name | upper}", null));
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.DERIVED, "${a}-${b}", "EMPTY"));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.DERIVED, null, null));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.DERIVED, "${first_name | shout}", null));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.DERIVED, "${first_name", null));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.DERIVED, "${a}", "SKIP"));
    }

    @Test
    void keyedAddressPartsMatchTheKeyedFullAddress() {
        String opts = "KEY=customer_id";
        for (String id : new String[] { "C-1", "C-2", "C-3", "C-44", "C-981" }) {
            MaskContext ctx = row("customer_id", id, "street", "12 Old Rd", "city", "Dayton", "state", "OH",
                    "zip", "45402", "full_address", "99 Other St, Apt 4, Toledo, OH 43604, USA");
            String full = engine.mask(MaskFunction.ADDRESS_US, "addr.us", ctx.original("full_address"), "FULL", opts, ctx);
            String line1 = engine.mask(MaskFunction.ADDRESS_US, "addr.us", ctx.original("street"), "LINE1", opts, ctx);
            String city = engine.mask(MaskFunction.ADDRESS_US, "addr.us", ctx.original("city"), "CITY", opts, ctx);
            String state = engine.mask(MaskFunction.ADDRESS_US, "addr.us", ctx.original("state"), "STATE", opts, ctx);
            String zip = engine.mask(MaskFunction.ADDRESS_US, "addr.us", ctx.original("zip"), "ZIP", opts, ctx);
            assertTrue(full.startsWith(line1 + ", "), full + " / " + line1);
            assertTrue(full.endsWith(", " + city + ", " + state + " " + zip + ", USA"), full);
            // CITY_STATE_ZIP keyed on the same column lands on the same place.
            assertEquals(city + ", " + state + " " + zip,
                    engine.mask(MaskFunction.CITY_STATE_ZIP, "geo", "Dayton, OH 45402", "FULL", opts, ctx));
        }
    }

    @Test
    void theSameKeyGivesTheSameAddressInAnotherTableAndDifferentKeysDiffer() {
        MaskContext customers = row("customer_id", "C-77", "address", "1 Main St, Columbus, OH 43004");
        MaskContext orders = row("customer_id", "C-77", "ship_to", "500 Elm Ave, Austin, TX 73301");
        MaskContext other = row("customer_id", "C-78", "address", "1 Main St, Columbus, OH 43004");
        String a = engine.mask(MaskFunction.ADDRESS_US, "addr.us", customers.original("address"), "FULL", "KEY=customer_id", customers);
        String b = engine.mask(MaskFunction.ADDRESS_US, "addr.us", orders.original("ship_to"), "FULL", "KEY=customer_id", orders);
        String c = engine.mask(MaskFunction.ADDRESS_US, "addr.us", other.original("address"), "FULL", "KEY=customer_id", other);
        assertEquals(a, b);
        assertNotEquals(a, c);
        // Without a key, each column masks its own value and the two differ.
        assertNotEquals(engine.mask(MaskFunction.ADDRESS_US, "addr.us", customers.original("address"), "FULL", null, customers),
                engine.mask(MaskFunction.ADDRESS_US, "addr.us", orders.original("ship_to"), "FULL", null, orders));
    }

    @Test
    void keyedPreserveStateUsesTheRowsStateForEveryPart() {
        MaskContext ctx = row("customer_id", "C-9", "city", "La Crosse", "state", "WI", "full_address", "9 Oak St, La Crosse, WI 54601");
        String opts = "PRESERVE_STATE; KEY=customer_id";
        String city = engine.mask(MaskFunction.CITY_STATE_ZIP, "geo", "La Crosse", "STATE", opts, ctx);
        String full = engine.mask(MaskFunction.ADDRESS_US, "addr.us", ctx.original("full_address"), "STATE", opts, ctx);
        assertEquals("WI", city, "'La' in the city name is not read as Louisiana");
        assertEquals("WI", full);
    }

    @Test
    void addressOptionsParseAndValidate() {
        assertEquals(new MaskingEngine.AddressMode(true, "customer_id"), MaskingEngine.addressMode("PRESERVE_STATE,KEY=customer_id"));
        assertEquals(new MaskingEngine.AddressMode(false, "cust.id"), MaskingEngine.addressMode(" key: cust.id "));
        assertEquals(new MaskingEngine.AddressMode(false, null), MaskingEngine.addressMode(null));
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.ADDRESS_US, "CITY", "PRESERVE_STATE;KEY=customer_id"));
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.CITY_STATE_ZIP, "ZIP", "KEY=party_id"));
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.CITY_STATE_ZIP, "ZIP", "OBFUSCATE_ALL;KEY=party_id"));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.ADDRESS_US, "CITY", "KEY="));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.ADDRESS_US, "CITY", "KEEP_CITY"));
        assertThrows(ApiException.class, () -> MaskingRuleValidator.validate(MaskFunction.CITY_STATE_ZIP, "ZIP", "KEY=a b"));
    }

    @Test
    void derivedRunsAfterEverythingElse() {
        assertTrue(MaskingSemantics.evaluationPriority("DERIVED") > MaskingSemantics.evaluationPriority("SCRIPT"));
        assertTrue(MaskingSemantics.evaluationPriority("DERIVED") > MaskingSemantics.evaluationPriority("ADDRESS_US"));
    }
}
