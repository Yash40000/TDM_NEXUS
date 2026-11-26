package io.forgetdm.core.mask;

import io.forgetdm.core.synth.GeneratorPacks;
import io.forgetdm.core.synth.IndianIdentifiers;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class IndianExtendedMaskingTest {
    final MaskingEngine engine = new MaskingEngine("extended-fictional-fixture");
    @Test void indianLocaleFullAndSplitNamesUseTheSameCatalogue() {
        MaskContext context = new MaskContext(1);
        context.masked.put("first_name",engine.mask(MaskFunction.FIRST_NAME,"name.first","Asha",null,"LOCALE_IN",context));
        context.masked.put("middle_name",engine.mask(MaskFunction.MIDDLE_NAME,"name.middle","Anand",null,"LOCALE_IN",context));
        context.masked.put("last_name",engine.mask(MaskFunction.LAST_NAME,"name.last","Rao",null,"LOCALE_IN",context));
        String full=engine.mask(MaskFunction.FULL_NAME,"name.full","Asha Anand Rao","FIRST MIDDLE LAST","LOCALE_IN",context);
        assertEquals(context.maskedOf("first_name")+" "+context.maskedOf("middle_name")+" "+context.maskedOf("last_name"),full);
        assertEquals(full,engine.mask(MaskFunction.FULL_NAME,"name.full","Asha Anand Rao","FIRST MIDDLE LAST","LOCALE_IN",new MaskContext(2)));
        MaskingRuleValidator.validate(MaskFunction.FULL_NAME,"FIRST MIDDLE LAST","LOCALE_IN");
    }
    @Test void gstinReusesPanAndIndividualSurname() {
        assertEquals("27AAPFU0939F1ZV", IndianIdentifiers.gstin("27", "AAPFU0939F", "1"));
        MaskContext context = new MaskContext(1);
        context.masked.put("surname", "Sharma");
        String originalPan = "ABCPR1234K";
        String originalGst = IndianIdentifiers.gstin("27", originalPan, "1");
        String pan = engine.mask(MaskFunction.NATIONAL_ID,"national.id",originalPan,"IN_PAN","SURNAME=surname",context);
        String gst = engine.mask(MaskFunction.NATIONAL_ID,"national.id",originalGst,"IN_GSTIN","SURNAME=surname",context);
        assertEquals('S', pan.charAt(4));
        assertEquals(pan, gst.substring(2,12));
        assertEquals(IndianIdentifiers.gstin("27",pan,"1"),gst);
        assertThrows(IllegalArgumentException.class, () -> engine.mask(MaskFunction.NATIONAL_ID,"national.id",originalPan,"IN_PAN","SURNAME=surname",new MaskContext(1)));
        assertThrows(IllegalArgumentException.class, () -> engine.mask(MaskFunction.NATIONAL_ID,"national.id","malformed","IN_GSTIN",null,null));
    }
    @Test void gstinCanFollowReviewedMaskedStateAndLinkedDependenciesRunFirst() {
        MaskContext context=new MaskContext(1);
        context.masked.put("surname","Sharma"); context.masked.put("state_code","09");
        String source=IndianIdentifiers.gstin("27","ABCPR1234K","1");
        String masked=engine.mask(MaskFunction.NATIONAL_ID,"national.id",source,"IN_GSTIN","SURNAME=surname;GST_STATE=state_code",context);
        assertTrue(masked.startsWith("09")); assertEquals('S',masked.charAt(6));
        assertEquals(masked,IndianIdentifiers.gstin("09",masked.substring(2,12),"1"));
        context.masked.put("state_code","Maharashtra");
        assertThrows(IllegalArgumentException.class,()->engine.mask(MaskFunction.NATIONAL_ID,"national.id",source,"IN_GSTIN","GST_STATE=state_code",context));
        record Column(String name,String function,String p1,String p2) {}
        var gst=new Column("gstin","NATIONAL_ID","IN_GSTIN","SURNAME=surname;GST_STATE=state_code");
        var state=new Column("state_code","DERIVED","${reviewed_code}",null);
        var surname=new Column("surname","LAST_NAME",null,null);
        var code=new Column("reviewed_code","FIXED","09",null);
        var order=MaskingSemantics.evaluationOrder(List.of(gst,state,surname,code),Column::function,Column::name,Column::p1,Column::p2);
        assertTrue(order.indexOf(code)<order.indexOf(state));
        assertTrue(order.indexOf(state)<order.indexOf(gst));
        assertTrue(order.indexOf(surname)<order.indexOf(gst));
        MaskingRuleValidator.validate(MaskFunction.NATIONAL_ID,"IN_GSTIN","SURNAME=surname;GST_STATE=state_code");
        assertThrows(RuntimeException.class,()->MaskingRuleValidator.validate(MaskFunction.NATIONAL_ID,"IN_PAN","GST_STATE=state_code"));
    }
    @Test void localAndInternationalIndianPhoneFormsAgreeAndFaxStaysLandline() {
        String local = engine.mask(MaskFunction.PHONE,"phone","9876543210","FORMAT_PRESERVE","COUNTRY_IN",null);
        String international = engine.mask(MaskFunction.PHONE,"phone","+91 98765 43210","FORMAT_PRESERVE","COUNTRY_IN",null);
        assertTrue(local.matches("[6-9][0-9]{9}"));
        assertEquals("91"+local,international.replaceAll("\\D",""));
        assertNotEquals("9876543210",local);
        assertTrue(engine.mask(MaskFunction.PHONE,"phone","08023456789","PRESERVE_AREA","COUNTRY_IN_FAX",null).matches("0802[0-9]{7}"));
        assertThrows(IllegalArgumentException.class, () -> engine.mask(MaskFunction.PHONE,"phone","+44 9876543210","FORMAT_PRESERVE","COUNTRY_IN",null));
    }
    @Test void allAdditionalIdentifierModesAreDeterministicInGeneratorAndMasking() {
        Map<String,String> shapes = Map.of("IN_GSTIN","[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]",
            "IN_UPI","test[0-9]{12}@scenara\\.test", "IN_MICR","[0-9]{9}", "IN_VID","[1-9][0-9]{15}",
            "IN_PASSPORT","[A-Z][0-9]{7}", "IN_VOTER_ID","[A-Z]{3}[0-9]{7}", "IN_DRIVING_LICENCE","DL012020[0-9]{7}");
        for (var entry : shapes.entrySet()) for (int i=0;i<100;i++) {
            String generated=GeneratorPacks.compile("NATIONAL_ID",entry.getKey(),"PLAIN").apply((long)i,new Random(i));
            assertTrue(generated.matches(entry.getValue()),entry.getKey());
            String masked=engine.mask(MaskFunction.NATIONAL_ID,"national.id",generated,entry.getKey(),null,null);
            assertTrue(masked.matches(entry.getValue()),entry.getKey());
            assertEquals(masked,engine.mask(MaskFunction.NATIONAL_ID,"national.id",generated,entry.getKey(),null,null));
            MaskingRuleValidator.validate(MaskFunction.NATIONAL_ID,entry.getKey(),null);
        }
    }
}
