package io.forgetdm.core.mask;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HindiPersonMaskTest {
    final MaskingEngine engine=new MaskingEngine("hindi-fixture");
    @Test void pairedPersonNamesAreConsistentAcrossFullAndSplitFieldsAndOriginalScripts() {
        for (int i=0;i<300;i++) {
            MaskContext ctx=new MaskContext(i); ctx.row.put("person_id","person-"+i);
            for (String script:new String[]{"HI","LATIN"}) {
                String options="PERSON_IN_"+script+";KEY=person_id";
                String first=engine.mask(MaskFunction.FIRST_NAME,"name.first","irrelevant",null,options,ctx);
                String middle=engine.mask(MaskFunction.MIDDLE_NAME,"name.middle","अन्य",null,options,ctx);
                String last=engine.mask(MaskFunction.LAST_NAME,"name.last",null,null,options,ctx);
                String full=engine.mask(MaskFunction.FULL_NAME,"name.full","unrelated input","FIRST MIDDLE LAST",options,ctx);
                assertEquals(first+" "+middle+" "+last,full);
                assertTrue(full.matches(script.equals("HI")?"[\\p{InDevanagari} ]+":"[A-Za-z ]+"));
                MaskContext otherTable=new MaskContext(i+900); otherTable.row.put("party_id","person-"+i);
                assertEquals(full,engine.mask(MaskFunction.FULL_NAME,"name.full","different source","FIRST MIDDLE LAST",options.replace("person_id","party_id"),otherTable));
                MaskingRuleValidator.validate(MaskFunction.FULL_NAME,"FIRST MIDDLE LAST",options);
            }
        }
    }
    @Test void missingIdentityFailsAndHindiInitialRetainsVowelMark() {
        assertThrows(IllegalArgumentException.class,()->engine.mask(MaskFunction.FIRST_NAME,"name.first","Asha",null,"PERSON_IN_HI;KEY=id",new MaskContext(1)));
        MaskContext ctx=new MaskContext(1);ctx.masked.put("middle_name","किरण");
        assertEquals("कि",engine.mask(MaskFunction.DERIVED,"initial",null,"${middle_name | initial}",null,ctx));
    }
    @Test void hindiAddressFullAndPartsAgreeAndLatinCompanionSharesPinAndPremisesNumbers() {
        for (int i=0;i<100;i++) {
            MaskContext ctx=new MaskContext(i); ctx.row.put("addressid","DEMO-"+i);
            String options="KEY=addressid;SCRIPT=HI";
            String line1=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"LINE1",options,ctx);
            String line2=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"LINE2",options,ctx);
            String city=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"CITY",options,ctx);
            String state=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"STATE",options,ctx);
            String pin=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"PIN",options,ctx);
            String full=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"FULL",options,ctx);
            assertEquals(line1+", "+line2+", "+city+", "+state+" "+pin+", भारत",full);
            String latin=engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"FULL","KEY=addressid;SCRIPT=LATIN_PAIRED",ctx);
            assertEquals(latin.replaceAll("\\D",""),full.replaceAll("\\D",""));
            assertTrue(full.contains("प्रधान डाकघर"));
        }
        assertThrows(IllegalArgumentException.class,()->engine.mask(MaskFunction.ADDRESS_IN,"addr.in",null,"FULL","KEY=id;SCRIPT=HI;STATE=Maharashtra",new MaskContext(1)));
    }
}
