package io.forgetdm.provision;

import io.forgetdm.core.mask.*;
import io.forgetdm.policy.MaskingRuleEntity;
import io.forgetdm.businessentity.BusinessEntityCapsuleService;
import io.forgetdm.businessentity.EntityRuleCatalogService;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AddressGroupSampleTableTest {
    private final MaskingEngine engine = new MaskingEngine("fictional-address-test-only").withSeed("address-demo-v1");

    private String salt(String function, String table, String col, boolean architecture) throws Exception {
        MaskingRuleEntity rule = new MaskingRuleEntity();
        rule.setFunction(function);
        if (!architecture) return ProvisioningService.saltFor(rule, table, col, Map.of());
        var method = BusinessEntityCapsuleService.class.getDeclaredMethod("saltFor", MaskingRuleEntity.class, String.class, String.class);
        method.setAccessible(true);
        return (String)method.invoke(null, rule, table, col);
    }

    @Test void fullAndSplitSampleTablesMatchInBothAdaptersForIndiaAndUs() throws Exception {
        for (boolean architecture : new boolean[]{false, true}) for (MaskFunction fn : List.of(MaskFunction.ADDRESS_IN, MaskFunction.ADDRESS_US)) {
            try (Connection db = DriverManager.getConnection("jdbc:h2:mem:address_" + fn + architecture)) {
                db.createStatement().execute("CREATE TABLE full_addresses (address_id VARCHAR PRIMARY KEY, full_address VARCHAR(1000))");
                db.createStatement().execute("CREATE TABLE split_addresses (party_address_id VARCHAR PRIMARY KEY, line1 VARCHAR(300), line2 VARCHAR(300), city VARCHAR(300), state VARCHAR(100), pin VARCHAR(10), country VARCHAR(20))");
                Set<String> unique = new HashSet<>();
                for (int i = 0; i < 1000; i++) {
                    String id = "ADDR-" + i;
                    MaskContext a = new MaskContext(i), b = new MaskContext(9999 - i);
                    a.row.put("address_id", id); b.row.put("party_address_id", id);
                    String full = engine.mask(fn, salt(fn.name(), "full_addresses", "full_address", architecture), "Fictional original full address", "FULL", "KEY=address_id", a);
                    String[] parts = new String[6];
                    String[] roles = {"LINE1", "LINE2", "CITY", "STATE", "ZIP", "COUNTRY"};
                    for (int j = 0; j < roles.length; j++) parts[j] = engine.mask(fn, salt(fn.name(), "split_addresses", roles[j], architecture), j == 1 ? null : "Different source text", roles[j], "KEY=party_address_id", b);
                    assertEquals(full, parts[0] + ", " + parts[1] + ", " + parts[2] + ", " + parts[3] + " " + parts[4] + ", " + parts[5]);
                    assertTrue(parts[4].matches(fn == MaskFunction.ADDRESS_IN ? "[1-9][0-9]{5}" : "[0-9]{5}"));
                    assertEquals(full, engine.mask(fn, salt(fn.name(), "full_addresses", "full_address", architecture), null, "FULL", "KEY=address_id", a));
                    unique.add(full);
                    try (PreparedStatement ps = db.prepareStatement("INSERT INTO full_addresses VALUES (?,?)")) { ps.setString(1,id); ps.setString(2,full); ps.executeUpdate(); }
                    try (PreparedStatement ps = db.prepareStatement("INSERT INTO split_addresses VALUES (?,?,?,?,?,?,?)")) { ps.setString(1,id); for(int j=0;j<6;j++) ps.setString(j+2,parts[j]); ps.executeUpdate(); }
                }
                assertTrue(unique.size() > 990, "sample variety, not a general uniqueness guarantee");
                try (ResultSet rs = db.createStatement().executeQuery("SELECT COUNT(*) FROM full_addresses f JOIN split_addresses s ON f.address_id=s.party_address_id WHERE f.full_address = CONCAT(s.line1, ', ', s.line2, ', ', s.city, ', ', s.state, ' ', s.pin, ', ', s.country)")) { rs.next(); assertEquals(1000, rs.getInt(1)); }
            }
        }
    }

    @Test void missingKeyFailsAndGroupsAreIndependent() {
        for (MaskFunction fn : List.of(MaskFunction.ADDRESS_IN, MaskFunction.ADDRESS_US))
            assertThrows(IllegalArgumentException.class, () -> engine.mask(fn,"addr",null,"FULL","KEY=missing",new MaskContext(1)));
        MaskContext row = new MaskContext(1); row.row.put("id","A1");
        String home = engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"FULL","KEY=id;GROUP=home;STATE=Karnataka",row);
        assertTrue(home.contains("Karnataka"));
        assertNotEquals(home, engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"FULL","KEY=id;GROUP=work;STATE=Karnataka",row));
        assertThrows(IllegalArgumentException.class, () -> engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"FULL","KEY=id;STATE=Unknown",row));
        assertThrows(RuntimeException.class, () -> MaskingRuleValidator.validate(MaskFunction.ADDRESS_IN,"FULL",null));
        assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.ADDRESS_IN,"PIN","KEY=id;GROUP=home"));
        assertTrue(new EntityRuleCatalogService().catalog("MASK","ADDRESS_IN","VARCHAR",false).items().stream().anyMatch(x -> x.name().equals("ADDRESS_IN")));
    }

    @Test void capsulePathFillsNullPartsAndDoesNotSwallowAddressErrors() throws Exception {
        BusinessEntityCapsuleService service = org.mockito.Mockito.mock(BusinessEntityCapsuleService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var field = BusinessEntityCapsuleService.class.getDeclaredField("maskingEngine"); field.setAccessible(true); field.set(service, engine);
        var method = BusinessEntityCapsuleService.class.getDeclaredMethod("maskRows", List.class, List.class, List.class, String.class); method.setAccessible(true);
        for (String fn : List.of("ADDRESS_IN", "ADDRESS_US")) {
            MaskingRuleEntity rule = new MaskingRuleEntity(); rule.setFunction(fn); rule.setColumnName("line2"); rule.setParam1("LINE2"); rule.setParam2("KEY=id");
            Map<String,String> text = new HashMap<>(); text.put("id","A1"); text.put("line2",null);
            Object result = method.invoke(service, List.of(new HashMap<String,Object>(text)), List.of(text), List.of(rule), "demo");
            assertTrue(result.toString().contains("line2=")); assertFalse(result.toString().contains("line2=null"));
            text.remove("id");
            var failure = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> method.invoke(service, List.of(new HashMap<String,Object>(text)), List.of(text), List.of(rule), "demo"));
            assertInstanceOf(io.forgetdm.common.ApiException.class, failure.getCause());
        }
    }
}
