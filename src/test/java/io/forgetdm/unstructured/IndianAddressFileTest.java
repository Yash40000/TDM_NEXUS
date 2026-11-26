package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.core.mask.*;
import io.forgetdm.filevault.ManagedFileVault;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IndianAddressFileTest {
    @Test void explicitIdentityCaptureMatchesDatabaseAddressForBothCountries() throws Exception {
        for (String fn : List.of("ADDRESS_IN", "ADDRESS_US")) {
            ObjectMapper json = new ObjectMapper();
            var profiles = mock(UnstructuredProfileRepository.class);
            var profile = new UnstructuredProfileEntity(); profile.setId(71L); profile.setName("Fictional address fixture");
            profile.setRulesJson(json.writeValueAsString(List.of(Map.of("name","Address", "piiType","ADDRESS", "pattern","id=(?<addressid>[A-Z0-9-]+); address=([^;]+)","function",fn,"param1","FULL","param2","KEY=addressid","selector","","enabled",true,"valueGroup",2))));
            when(profiles.findById(71L)).thenReturn(Optional.of(profile));
            var engine = new MaskingEngine("fictional-file-test");
            var service = new UnstructuredMaskingService(profiles,mock(UnstructuredJobRepository.class),mock(ManagedFileVault.class),engine,json,mock(AuditService.class),mock(OwnershipGuard.class),10000000,1000000,72);
            var output = service.preview(71L,"id=A-1; address=Fictional old address;","same-seed");
            var ctx = new MaskContext(1); ctx.row.put("addressid","A-1");
            String expected = engine.withSeed("same-seed").mask(MaskFunction.valueOf(fn), fn.equals("ADDRESS_IN") ? "addr.in" : "addr.us", "Fictional old address","FULL","KEY=addressid",ctx);
            assertEquals("id=A-1; address="+expected+";",output.get("masked"));
        }
    }
}
