package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.businessentity.*;
import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IndexedExtractServiceTest {
    EntityParameterIndexService index;BusinessEntityCapsuleService capsules;BusinessEntityService entities;IndexedExtractService service;
    ObjectMapper json=new ObjectMapper();List<BeEntityFragmentEntity> fragments;BeEntityInstanceEntity instance;
    @BeforeEach void setup() {
        index=mock(EntityParameterIndexService.class);capsules=mock(BusinessEntityCapsuleService.class);entities=mock(BusinessEntityService.class);
        service=new IndexedExtractService(index,capsules,entities);
        when(index.select(eq(1L),any())).thenReturn(Map.of("matches",List.of(new EntityParameterIndexService.Match(100L,1),new EntityParameterIndexService.Match(101L,1))));
        var root=new BusinessEntityMemberEntity();root.setId(10L);var child=new BusinessEntityMemberEntity();child.setId(11L);
        when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(new BusinessEntityDefinitionEntity(),List.of(root,child),null,Map.of()));
        instance=new BeEntityInstanceEntity();instance.setId(100L);instance.setEntityId(1L);instance.setCurrentVersion(1);instance.setStatus("ACTIVE");
        fragments=List.of(fragment(10L,"customers","[{\"id\":\"001\",\"balance\":12345678901234567890.123456789}]"),fragment(11L,"accounts","[{\"id\":\"002\",\"customer_id\":\"001\"}]"));
        when(capsules.detail(100L)).thenReturn(new BusinessEntityCapsuleService.CapsuleDetail(instance,fragments,List.of(),List.of(),List.of(),List.of()));
        when(capsules.versionFragments(100L,1)).thenReturn(fragments);
    }
    BeEntityFragmentEntity fragment(Long member,String table,String payload) {var f=new BeEntityFragmentEntity();f.setMemberId(member);f.setTableName(table);f.setSchemaName("bank");f.setSystemName("core");f.setFragmentType("MASKED");f.setVersionNo(1);f.setPayloadJson(payload);f.setRowCount(1);return f;}
    com.fasterxml.jackson.databind.node.ObjectNode params() {var p=json.createObjectNode().put("count",1);p.putObject("selection").putArray("conditions");return p;}
    @Test void freezesLimitedExactVersionsAndPreservesIdentifiersDecimalsAndRelations() {
        var manifest=service.freeze(1L,params());assertEquals(2,manifest.matchedEntities());assertEquals(1,manifest.capsules().size());assertEquals(2,manifest.rows());
        instance.setCurrentVersion(2);String output=new String(service.download(manifest,"run"),StandardCharsets.UTF_8);
        assertTrue(output.contains("\"versionNo\":1"));assertTrue(output.contains("\"customer_id\":\"001\""));assertTrue(output.contains("12345678901234567890.123456789"));
        verify(capsules,never()).detailWithSync(anyLong());verify(capsules,never()).materialize(anyLong(),any());
    }
    @Test void manifestStoresOnlyReferencesAndHashesNotRows()throws Exception {
        String manifest=json.writeValueAsString(service.freeze(1L,params()));assertFalse(manifest.contains("balance"));assertFalse(manifest.contains("001"));assertTrue(manifest.contains("hash"));
    }
    @Test void currentVersionRaceRefusesInsteadOfExportingDifferentRows() {
        instance.setCurrentVersion(2);assertThrows(ApiException.class,()->service.freeze(1L,params()));
    }
    @Test void emptySelectionCannotSilentlyBecomeAllSourceRows() {
        when(index.select(eq(1L),any())).thenReturn(Map.of("matches",List.of()));assertThrows(ApiException.class,()->service.freeze(1L,params()));
    }
    @Test void missingMemberAndReferenceOnlyAndTruncatedDataAreRefused() {
        when(capsules.versionFragments(100L,1)).thenReturn(List.of(fragments.get(0)));assertThrows(ApiException.class,()->service.freeze(1L,params()));
        when(capsules.versionFragments(100L,1)).thenReturn(fragments);fragments.get(1).setFragmentType("RAW_REF");assertThrows(ApiException.class,()->service.freeze(1L,params()));
        fragments.get(1).setFragmentType("MASKED");fragments.get(1).setTruncated(true);assertThrows(ApiException.class,()->service.freeze(1L,params()));
    }
    @Test void revokedAccessAndRetirementBlockOldRunDownloads() {
        var frozen=service.freeze(1L,params());instance.setStatus("RETIRED");assertThrows(ApiException.class,()->service.download(frozen,"run"));
        when(capsules.detail(100L)).thenThrow(ApiException.forbidden("Revoked"));assertThrows(ApiException.class,()->service.download(frozen,"run"));
    }
    @Test void changedHistoricalPayloadFailsClosed() {
        var frozen=service.freeze(1L,params());fragments.get(0).setPayloadJson("[{\"id\":\"different\"}]");assertThrows(ApiException.class,()->service.download(frozen,"run"));
    }
    @Test void boundsAreEnforcedBeforeReadingCapsules() {
        assertThrows(ApiException.class,()->service.freeze(1L,params().put("count",1001)));verify(capsules,never()).detail(anyLong());
    }
}
