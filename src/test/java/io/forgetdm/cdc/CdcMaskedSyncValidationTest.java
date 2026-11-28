package io.forgetdm.cdc;
import io.forgetdm.common.ApiException;
import io.forgetdm.policy.MaskingRuleEntity;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.forgetdm.cdc.CdcMaskedSyncRunner.*;
class CdcMaskedSyncValidationTest {
    @Test void unsafeOrUnfrozenRulesAreRejected(){for(String fn:List.of("SCRIPT","SEQUENCE","DOB_AGE_BAND","DATE_SPLIT","BY_INDICATOR","PARTIAL_MASK")){
        var r=new MaskingRuleEntity();r.setFunction(fn);assertThrows(ApiException.class,()->CdcMaskedSyncService.validateRule(r));
    }}
    @Test void literalEmailsAreNotDynamicCatalogueReferences(){
        var r=new MaskingRuleEntity();r.setDeterministic(true);r.setFunction("FIXED");r.setParam1("masked@example.test");
        assertDoesNotThrow(()->CdcMaskedSyncService.validateRule(r));
        r.setFunction("DIRECT_LOOKUP");r.setParam1("old@example.test=>masked@example.test");
        assertDoesNotThrow(()->CdcMaskedSyncService.validateRule(r));
        r.setParam1(" @contacts");assertThrows(ApiException.class,()->CdcMaskedSyncService.validateRule(r));
    }
    @Test void dependencyOrderAndMissingParents(){
        Metadata parent=new Metadata(List.of(),List.of("id"),List.of());Metadata child=new Metadata(List.of(),List.of("id"),List.of(new ForeignKey("s","parent",List.of("parent_id"),List.of("id"))));
        var p=new TablePlan("parent","p",parent,parent,List.of());var c=new TablePlan("child","c",child,child,List.of());
        assertEquals(List.of(p,c),order(List.of(c,p),"s"));assertThrows(ApiException.class,()->order(List.of(c),"s"));
        var self=new Metadata(List.of(),List.of("id"),List.of(new ForeignKey("s","parent",List.of("parent_id"),List.of("id"))));
        assertThrows(ApiException.class,()->order(List.of(new TablePlan("parent","p",self,self,List.of())),"s"));
    }
}
