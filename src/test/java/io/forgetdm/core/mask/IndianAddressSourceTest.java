package io.forgetdm.core.mask;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndianAddressSourceTest {
    final MaskingEngine engine = new MaskingEngine("fictional-address-source-test");
    String mask(String part, String options, MaskContext row) {
        return engine.mask(MaskFunction.ADDRESS_IN,"addr.in","old",part,options,row);
    }
    @Test void fullAndSplitAcrossTablesWithoutAnyIdProduceTheSameAddress() {
        MaskContext full = new MaskContext(1);
        full.row.put("address","12 Lotus Road, Flat 3, Pune, Maharashtra 411001, India");
        MaskContext split = new MaskContext(999);
        split.row.put("line1","12 LOTUS ROAD"); split.row.put("line2","Flat 3");
        split.row.put("city","Pune"); split.row.put("state","Maharashtra");
        split.row.put("pin","411001"); split.row.put("country","India");
        String options="PARTS=line1,line2,city,state,pin,country";
        String expected=mask("FULL","SOURCE=address",full);
        assertEquals(expected,mask("FULL",options,split));
        assertEquals(expected,mask("LINE1",options,split)+", "+mask("LINE2",options,split)+", "+mask("CITY",options,split)+", "+mask("STATE",options,split)+" "+mask("PIN",options,split)+", "+mask("COUNTRY",options,split));
        assertEquals(expected,mask("LINE1","SOURCE=address",full)+", "+mask("LINE2","SOURCE=address",full)+", "+mask("CITY","SOURCE=address",full)+", "+mask("STATE","SOURCE=address",full)+" "+mask("PIN","SOURCE=address",full)+", "+mask("COUNTRY","SOURCE=address",full));
    }
    @Test void lineOneAloneControlsEveryComponentAcrossTablesAndIgnoresOtherFields() {
        MaskContext first = new MaskContext(1);
        first.row.put("line1", "12 Lotus Road");
        first.row.put("city", "Pune");
        MaskContext second = new MaskContext(99);
        second.row.put("street", "  12 LOTUS, ROAD  ");
        second.row.put("city", "Mumbai");
        String a = "SOURCE=line1;GROUP=home", b = "SOURCE=street;GROUP=home";
        for (String part : new String[]{"FULL","LINE1","LINE2","CITY","STATE","PIN","COUNTRY"})
            assertEquals(mask(part,a,first),mask(part,b,second),part);
        assertEquals(mask("FULL",a,first),mask("LINE1",a,first)+", "+mask("LINE2",a,first)+", "+mask("CITY",a,first)+", "+mask("STATE",a,first)+" "+mask("PIN",a,first)+", "+mask("COUNTRY",a,first));
        assertEquals("12 Lotus Road",first.original("line1"));
        assertNotEquals(mask("FULL",a,first),mask("FULL","SOURCE=line1;GROUP=work",first));
    }
    @Test void rejectsMissingColumnsBlankAddressesAndConflictingMethods() {
        MaskContext row = new MaskContext(1); row.row.put("address","");
        assertThrows(IllegalArgumentException.class,()->mask("FULL","SOURCE=missing",row));
        assertThrows(IllegalArgumentException.class,()->mask("FULL","SOURCE=address",row));
        assertThrows(IllegalArgumentException.class,()->mask("FULL","SOURCE=address;KEY=id",row));
        assertThrows(IllegalArgumentException.class,()->mask("FULL","PARTS=a,",row));
        assertThrows(IllegalArgumentException.class,()->mask("FULL","PARTS=a,a",row));
    }
}
