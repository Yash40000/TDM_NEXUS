package io.forgetdm.tasks;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.businessentity.*;
import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** A bounded read-only extract from immutable capsule versions, never a production query. */
@Service
public class IndexedExtractService {
    private static final int MAX_ENTITIES=1000, MAX_ROWS=50000, MAX_BYTES=32*1024*1024;
    private final EntityParameterIndexService index;
    private final BusinessEntityCapsuleService capsules;
    private final BusinessEntityService entities;
    private final ObjectMapper json=new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    public record Part(Long memberId,String hash,int rows) {}
    public record Captured(Long instanceId,int versionNo,List<Part> parts) {}
    public record Manifest(Long entityId,int matchedEntities,List<Captured> capsules,long rows) {}
    public IndexedExtractService(EntityParameterIndexService index,BusinessEntityCapsuleService capsules,BusinessEntityService entities) {
        this.index=index;this.capsules=capsules;this.entities=entities;
    }
    public EntityParameterIndexService.Selection validate(Long entityId,ObjectNode params) {
        int limit=params.path("count").asInt();
        if(entityId==null || limit<1 || limit>MAX_ENTITIES)throw ApiException.bad("Choose an entity and 1 to 1000 captured entities per extract");
        if(!params.path("selection").isObject())throw ApiException.bad("Choose business parameters before saving this extract");
        var selection=convert(params.get("selection"),EntityParameterIndexService.Selection.class);
        index.select(entityId,selection); // Checks field configuration, privacy, membership and all operators.
        return selection;
    }
    public Manifest freeze(Long entityId,ObjectNode params) {
        var selection=validate(entityId,params);
        var result=index.select(entityId,selection);
        var matches=json.convertValue(result.get("matches"),EntityParameterIndexService.Match[].class);
        int limit=params.path("count").asInt();
        if(matches.length==0)throw ApiException.conflict("No accessible current captured entities match these business parameters; refresh or change the selection");
        var members=entities.getDetail(entityId).members().stream().map(BusinessEntityMemberEntity::getId).collect(java.util.stream.Collectors.toSet());
        List<Captured> captured=new ArrayList<>();long rows=0,bytes=0;
        for(var match:Arrays.stream(matches).limit(limit).toList()) {
            var current=capsules.detail(match.instanceId()); // Rechecks READ, without on-demand sync.
            if(!Objects.equals(current.instance().getEntityId(),entityId) || !"ACTIVE".equals(current.instance().getStatus())
                    || current.instance().getCurrentVersion()!=match.versionNo())
                throw ApiException.conflict("Captured data changed after index selection; refresh the index and retry");
            List<Part> parts=new ArrayList<>();Set<Long> seen=new HashSet<>();
            for(var fragment:capsules.versionFragments(match.instanceId(),match.versionNo())) {
                var data=rows(fragment);
                if(fragment.getMemberId()==null || !seen.add(fragment.getMemberId()) || !members.contains(fragment.getMemberId()))
                    throw ApiException.conflict("Captured member layout is inconsistent with the entity");
                rows+=data.size();bytes+=fragment.getPayloadJson().getBytes(StandardCharsets.UTF_8).length;
                bounded(rows,bytes);
                parts.add(new Part(fragment.getMemberId(),hash(fragment.getPayloadJson()),data.size()));
            }
            if(members.isEmpty() || !seen.equals(members))throw ApiException.conflict("Capture every entity member before extracting a complete entity");
            captured.add(new Captured(match.instanceId(),match.versionNo(),List.copyOf(parts)));
        }
        return new Manifest(entityId,matches.length,List.copyOf(captured),rows);
    }
    public byte[] download(Manifest manifest,String runId) {
        if(manifest==null || manifest.capsules()==null || manifest.capsules().isEmpty() || manifest.capsules().size()>MAX_ENTITIES)
            throw ApiException.conflict("This run has no complete frozen extract");
        entities.getDetail(manifest.entityId());
        ObjectNode output=json.createObjectNode().put("taskRunId",runId).put("entityId",manifest.entityId())
                .put("entityCount",manifest.capsules().size()).put("rowCount",manifest.rows());
        var instances=output.putArray("entities");long rows=0,bytes=0;
        for(var captured:manifest.capsules()) {
            var detail=capsules.detail(captured.instanceId()); // Current grants and data-source visibility, even for history.
            if(!Objects.equals(detail.instance().getEntityId(),manifest.entityId()) || !"ACTIVE".equals(detail.instance().getStatus()))
                throw ApiException.conflict("The captured entity is no longer available");
            var fragments=capsules.versionFragments(captured.instanceId(),captured.versionNo());
            if(fragments.size()!=captured.parts().size())throw ApiException.conflict("Frozen captured version is incomplete");
            var instance=instances.addObject().put("instanceId",captured.instanceId()).put("versionNo",captured.versionNo());
            var tables=instance.putArray("tables");
            for(var part:captured.parts()) {
                var fragment=fragments.stream().filter(f->Objects.equals(f.getMemberId(),part.memberId())).findFirst()
                        .orElseThrow(()->ApiException.conflict("Frozen member was removed"));
                var data=rows(fragment);
                if(!hash(fragment.getPayloadJson()).equals(part.hash()) || part.rows()!=data.size())
                    throw ApiException.conflict("Frozen captured content changed; no data was downloaded");
                rows+=data.size();bytes+=fragment.getPayloadJson().getBytes(StandardCharsets.UTF_8).length;bounded(rows,bytes);
                var table=tables.addObject().put("memberId",part.memberId()).put("application",fragment.getSystemName())
                        .put("schema",fragment.getSchemaName()).put("table",fragment.getTableName());
                table.set("rows",data);
            }
        }
        if(rows!=manifest.rows())throw ApiException.conflict("Frozen row count changed");
        try {byte[] result=json.writeValueAsBytes(output);bounded(rows,result.length);return result;}
        catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}
    }
    private JsonNode rows(BeEntityFragmentEntity fragment) {
        if(fragment.isTruncated() || !"MASKED".equals(fragment.getFragmentType()) || fragment.getPayloadJson()==null)
            throw ApiException.conflict("Extract requires complete masked captured rows for every member; reference-only data cannot be downloaded");
        bounded(fragment.getRowCount(),fragment.getPayloadJson().length());
        JsonNode rows;
        try {rows=json.readTree(fragment.getPayloadJson());if(rows.isObject())rows=rows.path("rows");}
        catch(Exception malformed){throw ApiException.conflict("Stored captured rows cannot be decoded");}
        if(!rows.isArray() || rows.size()!=fragment.getRowCount())throw ApiException.conflict("Captured row evidence is incomplete");
        for(var row:rows)if(!row.isObject())throw ApiException.conflict("Captured rows must be objects");
        return rows;
    }
    private static void bounded(long rows,long bytes) {
        if(rows>MAX_ROWS || bytes>MAX_BYTES)throw ApiException.bad("This extract exceeds 50,000 member rows or 32 MB; lower the entity count");
    }
    private static String hash(String text) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private <T>T convert(JsonNode node,Class<T> type) {
        try {return json.treeToValue(node,type);}catch(Exception e){throw ApiException.bad("Invalid indexed selection");}
    }
}
