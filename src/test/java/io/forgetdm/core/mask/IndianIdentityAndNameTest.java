package io.forgetdm.core.mask;

import io.forgetdm.core.synth.GeneratorPacks;
import io.forgetdm.core.util.PiiPatterns;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class IndianIdentityAndNameTest {
    private final MaskingEngine engine = new MaskingEngine("fictional-identity-test-only");
    @Test void firstMiddleLastFullAndInitialAreCoherent() {
        MaskContext ctx = new MaskContext(1);
        ctx.masked.put("first_name", engine.mask(MaskFunction.FIRST_NAME,"name.first","Asha",null,null,ctx));
        ctx.masked.put("middle_name", engine.mask(MaskFunction.MIDDLE_NAME,"name.middle","Anand",null,null,ctx));
        ctx.masked.put("last_name", engine.mask(MaskFunction.LAST_NAME,"name.last","Rao",null,null,ctx));
        String full = engine.mask(MaskFunction.FULL_NAME,"name.full","Asha Anand Rao","FIRST MIDDLE LAST",null,ctx);
        assertEquals(ctx.maskedOf("first_name") + " " + ctx.maskedOf("middle_name") + " " + ctx.maskedOf("last_name"),full);
        assertEquals(full, engine.mask(MaskFunction.FULL_NAME,"name.full","Asha Anand Rao","FIRST MIDDLE LAST",null,new MaskContext(2)));
        assertEquals(ctx.maskedOf("middle_name").substring(0,1),engine.mask(MaskFunction.DERIVED,"initial",null,"${middle_name | left(1)}",null,ctx));
        assertEquals(0, MaskingSemantics.evaluationPriority("MIDDLE_NAME"));
    }
    @Test void indianIdentifiersHaveExplicitShapesAndChecksumsNotIssuanceClaims() {
        assertTrue(PiiPatterns.verhoeffValid("12340")); // python-stdnum published example
        assertFalse(PiiPatterns.verhoeffValid("1234"));
        for (int i=0;i<1000;i++) {
            String source="fictional-invalid-source-"+i;
            String aadhaar=engine.mask(MaskFunction.NATIONAL_ID,"national.id",source,"IN_AADHAAR","DIGITS_ONLY",null);
            assertTrue(aadhaar.matches("[2-9][0-9]{11}")); assertTrue(PiiPatterns.verhoeffValid(aadhaar));
            assertEquals(aadhaar,engine.mask(MaskFunction.NATIONAL_ID,"national.id",source,"IN_AADHAAR","DIGITS_ONLY",null));
            String pan=engine.mask(MaskFunction.NATIONAL_ID,"national.id",source,"IN_PAN",null,null);
            assertTrue(pan.matches("[A-Z]{3}P[A-Z][0-9]{4}[A-Z]"));
            String ifsc=engine.mask(MaskFunction.NATIONAL_ID,"national.id",source,"IN_IFSC",null,null);
            assertTrue(ifsc.matches("[A-Z]{4}0[A-Z0-9]{6}"));
            String generated=GeneratorPacks.compile("NATIONAL_ID","IN_AADHAAR","PLAIN").apply((long)i,new Random(i));
            // Discovery also uses entropy heuristics; generation promises shape/checksum, not discovery confidence.
            assertTrue(generated.matches("[2-9][0-9]{11}"));
            assertTrue(PiiPatterns.verhoeffValid(generated));
            assertTrue(GeneratorPacks.compile("NATIONAL_ID","IN_PAN","PLAIN").apply((long)i,new Random(i)).matches("[A-Z]{3}P[A-Z][0-9]{4}[A-Z]"));
        }
        for(String type: List.of("IN_PAN","IN_AADHAAR","IN_IFSC")) {
            assertDoesNotThrow(() -> MaskingRuleValidator.validate(MaskFunction.NATIONAL_ID,type,null));
            assertNull(engine.mask(MaskFunction.NATIONAL_ID,"national.id",null,type,null,null));
        }
    }
    @Test void faxGenerationAndMaskingRetainEndpointShape() {
        for(String country: List.of("US","IN")) for(int i=0;i<100;i++) {
            String fax=GeneratorPacks.compile("FAX",country,"E164").apply((long)i,new Random(i));
            assertTrue(fax.matches(country.equals("IN") ? "\\+91[0-9]{10}" : "\\+1[0-9]{3}55501[0-9]{2}"));
            String masked=engine.mask(MaskFunction.PHONE,"phone",fax,"FORMAT_PRESERVE","PRESERVE_COUNTRY",null);
            assertEquals(fax.length(),masked.length());
            assertTrue(masked.startsWith(country.equals("IN") ? "+91" : "+1"));
            assertEquals(masked,engine.mask(MaskFunction.PHONE,"phone",fax,"FORMAT_PRESERVE","PRESERVE_COUNTRY",null));
        }
        assertThrows(RuntimeException.class, () -> GeneratorPacks.compile("FAX","UNKNOWN","E164"));
    }
}
