package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.*;
import io.forgetdm.audit.AuditService;
import io.forgetdm.core.mask.*;
import io.forgetdm.filevault.ManagedFileVault;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StructuredAddressContextTest {
    final ObjectMapper json = new ObjectMapper();
    final MaskingEngine engine = new MaskingEngine("structured-fixture");
    final UnstructuredMaskingService service = new UnstructuredMaskingService(mock(UnstructuredProfileRepository.class),
        mock(UnstructuredJobRepository.class),mock(ManagedFileVault.class),engine,json,mock(AuditService.class),mock(OwnershipGuard.class),10000000,1000000,72);
    List<UnstructuredMaskingService.Rule> rules(String selector) {
        return List.of(new UnstructuredMaskingService.Rule("address","ADDRESS",".+","ADDRESS_IN","FULL","KEY=addressid",selector,true,0));
    }
    String expected(String id) {
        MaskContext ctx = new MaskContext(1); ctx.row.put("addressid",id);
        return engine.mask(MaskFunction.ADDRESS_IN,"addr.in","old","FULL","KEY=addressid",ctx);
    }
    List<UnstructuredMaskingService.Rule> identityRules(String prefix) {
        return List.of(
            new UnstructuredMaskingService.Rule("GSTIN","IN_GSTIN",".+","NATIONAL_ID","IN_GSTIN","SURNAME=surname","="+prefix+"gstin",true,0),
            new UnstructuredMaskingService.Rule("PAN","IN_PAN",".+","NATIONAL_ID","IN_PAN","SURNAME=surname","="+prefix+"pan",true,0),
            new UnstructuredMaskingService.Rule("Surname","LAST_NAME",".+","LAST_NAME","","PERSON_IN_LATIN;KEY=personid","="+prefix+"surname",true,0));
    }
    @Test void jsonMasksSurnameBeforePanAndGstinRegardlessOfDocumentAndRuleOrder() throws Exception {
        JsonNode root=json.readTree("[{\"gstin\":\"27ABCPR1234K1Z0\",\"pan\":\"ABCPR1234K\",\"surname\":\"Old\",\"personid\":\"A\"},{\"gstin\":\"27ABCPR1234K1Z0\",\"pan\":\"ABCPR1234K\",\"surname\":\"Other\",\"personid\":\"B\"}]");
        var method=UnstructuredMaskingService.class.getDeclaredMethod("maskJson",JsonNode.class,String.class,List.class,MaskingEngine.class,Map.class,long[].class);
        method.setAccessible(true);
        method.invoke(service,root,"$",identityRules("$[]."),engine,new LinkedHashMap<String,Long>(),new long[]{0});
        for (JsonNode row:root) {
            assertEquals(row.get("surname").asText().charAt(0),row.get("pan").asText().charAt(4));
            assertEquals(row.get("pan").asText(),row.get("gstin").asText().substring(2,12));
        }
    }
    @Test void xmlIdentityDependenciesWorkWithFragmentedCdataValues() throws Exception {
        var doc=DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(
            "<row><gstin>27ABCPR1234K1Z0</gstin><pan>ABCPR1234K</pan><surname>O<![CDATA[ld]]></surname><personid>A</personid></row>".getBytes(StandardCharsets.UTF_8)));
        var method=UnstructuredMaskingService.class.getDeclaredMethod("maskXmlNode",org.w3c.dom.Node.class,String.class,List.class,MaskingEngine.class,Map.class,long[].class);
        method.setAccessible(true);
        method.invoke(service,doc.getDocumentElement(),"$",identityRules("$.row."),engine,new LinkedHashMap<String,Long>(),new long[]{0});
        String pan=doc.getElementsByTagName("pan").item(0).getTextContent();
        assertEquals(doc.getElementsByTagName("surname").item(0).getTextContent().charAt(0),pan.charAt(4));
        assertEquals(pan,doc.getElementsByTagName("gstin").item(0).getTextContent().substring(2,12));
    }
    @Test void missingMaskedSurnameAndDependencyCyclesFailClosed() throws Exception {
        var method=UnstructuredMaskingService.class.getDeclaredMethod("maskJson",JsonNode.class,String.class,List.class,MaskingEngine.class,Map.class,long[].class);
        method.setAccessible(true);
        var rule=new UnstructuredMaskingService.Rule("PAN","IN_PAN",".+","NATIONAL_ID","IN_PAN","SURNAME=surname","=$.pan",true,0);
        assertThrows(java.lang.reflect.InvocationTargetException.class,()->method.invoke(service,json.readTree("{\"pan\":\"ABCPR1234K\",\"surname\":\"Unmasked\"}"),"$",List.of(rule),engine,new LinkedHashMap<String,Long>(),new long[]{0}));
        var cycle=new UnstructuredMaskingService.Rule("Name","IN_PAN",".+","NATIONAL_ID","IN_PAN","SURNAME=pan","=$.surname",true,0);
        assertThrows(java.lang.reflect.InvocationTargetException.class,()->method.invoke(service,json.readTree("{\"pan\":\"ABCPR1234K\",\"surname\":\"ABCPR1234K\"}"),"$",List.of(rule,cycle),engine,new LinkedHashMap<String,Long>(),new long[]{0}));
    }
    @Test void jsonArrayUsesEachObjectsOriginalIdentityWithoutLeakingAcrossObjects() throws Exception {
        JsonNode root=json.readTree("[{\"addressid\":\"A\",\"address\":\"old\"},{\"addressid\":\"B\",\"address\":\"old\"}]");
        var method=UnstructuredMaskingService.class.getDeclaredMethod("maskJson",JsonNode.class,String.class,List.class,MaskingEngine.class,Map.class,long[].class);
        method.setAccessible(true);
        method.invoke(service,root,"$",rules("=$[].address"),engine,new LinkedHashMap<String,Long>(),new long[]{0});
        assertEquals(expected("A"),root.get(0).get("address").asText());
        assertEquals(expected("B"),root.get(1).get("address").asText());
        assertEquals("A",root.get(0).get("addressid").asText());
    }
    @Test void xmlSiblingContextSupportsCdataAndDoesNotDependOnFieldOrder() throws Exception {
        var doc=DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(
            "<rows><row><address><![CDATA[old]]></address><addressid>A</addressid></row><row><addressid>B</addressid><address>old</address></row></rows>".getBytes(StandardCharsets.UTF_8)));
        var method=UnstructuredMaskingService.class.getDeclaredMethod("maskXmlNode",org.w3c.dom.Node.class,String.class,List.class,MaskingEngine.class,Map.class,long[].class);
        method.setAccessible(true);
        method.invoke(service,doc.getDocumentElement(),"$",rules("=$.rows.row.address"),engine,new LinkedHashMap<String,Long>(),new long[]{0});
        assertEquals(expected("A"),doc.getElementsByTagName("address").item(0).getTextContent());
        assertEquals(expected("B"),doc.getElementsByTagName("address").item(1).getTextContent());
    }
    @Test void missingJsonIdentityFailsInsteadOfMaskingWithAnUnrelatedValue() throws Exception {
        var method=UnstructuredMaskingService.class.getDeclaredMethod("maskJson",JsonNode.class,String.class,List.class,MaskingEngine.class,Map.class,long[].class);
        method.setAccessible(true);
        var error=assertThrows(java.lang.reflect.InvocationTargetException.class, () -> method.invoke(service,json.readTree("{\"address\":\"old\"}"),"$",rules("=$.address"),engine,new LinkedHashMap<String,Long>(),new long[]{0}));
        assertInstanceOf(IllegalArgumentException.class,error.getCause());
    }
}
