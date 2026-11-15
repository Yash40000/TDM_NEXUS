package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.annotation.Propagation;
import java.util.*;

/** Off-source index: only reviewed scalar fields from complete, access-controlled capsules. */
@Service
public class EntityParameterIndexService {
    public record Field(Long memberId,String column,String label,boolean reviewedNonPii) {}
    public record Condition(Long memberId,String column,String operator,String value) {}
    public record Selection(List<Condition> conditions,Map<Long,Integer> minimumMatchingRows) {}
    public record Match(Long instanceId, int versionNo) {}
    public record CapsuleChanged(Long instanceId) {}
    private final JdbcTemplate jdbc;
    private final BusinessEntityService entities;
    private final BusinessEntityCapsuleService capsules;
    private final ObjectMapper json = new ObjectMapper();
    public EntityParameterIndexService(JdbcTemplate jdbc,BusinessEntityService entities,BusinessEntityCapsuleService capsules) {
        this.jdbc=jdbc;this.entities=entities;this.capsules=capsules;
    }
    private void permission(String name) {
        if(!AccessContext.current().orElseThrow(()->ApiException.forbidden("Sign in first")).hasPermission(name))
            throw ApiException.forbidden("Missing permission: "+name);
    }
    public List<Field> fields(Long entityId) {
        permission("datascope.read");entities.getDetail(entityId);
        return jdbc.query("SELECT member_id,column_name,label FROM be_parameter_fields WHERE entity_id=? ORDER BY member_id,column_name",
                (rs,n)->new Field(rs.getLong(1),rs.getString(2),rs.getString(3),true),entityId);
    }
    @Transactional
    public List<Field> configure(Long entityId,List<Field> fields) {
        permission("datascope.manage"); var detail=entities.getDetail(entityId);
        jdbc.queryForObject("SELECT id FROM business_entities WHERE id=? FOR UPDATE",Long.class,entityId);
        if(fields==null || fields.size()>30) throw ApiException.bad("Choose at most 30 reviewed non-PII fields");
        Set<String> seen=new HashSet<>();
        for(var f:fields) {
            if(f==null || f.memberId()==null || f.column()==null || !f.column().matches("[A-Za-z_][A-Za-z0-9_]{0,199}")
                    || f.label()==null || f.label().isBlank() || f.label().length()>200 || !f.reviewedNonPii()
                    || !seen.add(f.memberId()+":"+f.column().toLowerCase(Locale.ROOT)))
                throw ApiException.bad("Each unique index field needs a label and explicit non-PII review");
            var member=detail.members().stream().filter(m->Objects.equals(m.getId(),f.memberId())).findFirst()
                    .orElseThrow(()->ApiException.bad("Index field is not an entity member"));
            checkNonPii(member,f.column());
        }
        jdbc.update("DELETE FROM be_parameter_values WHERE entity_id=?",entityId);
        jdbc.update("DELETE FROM be_parameter_fields WHERE entity_id=?",entityId);
        for(var f:fields) jdbc.update("INSERT INTO be_parameter_fields VALUES (?,?,?,?,?)",entityId,f.memberId(),f.column(),f.label(),AccessContext.current().orElseThrow().username());
        return fields(entityId);
    }
    private void checkNonPii(BusinessEntityMemberEntity member,String column) {
        if(member.getFieldRulesJson()!=null && !member.getFieldRulesJson().isBlank()) {
            JsonNode rules;
            try {rules=json.readTree(member.getFieldRulesJson());}
            catch(Exception invalid){throw ApiException.bad("Repair the member's field rules before indexing it");}
            if(!rules.isArray())throw ApiException.bad("Member field rules must be an array before indexing");
            for(var rule:rules)if(column.equalsIgnoreCase(rule.path("column").asText())) {
                String pii=rule.path("piiType").asText("");
                if((!pii.isBlank() && !Set.of("NONE","NON_PII").contains(pii.toUpperCase(Locale.ROOT)))
                        || "MASK".equalsIgnoreCase(rule.path("executionAction").asText())
                        || !rule.path("maskFunction").asText("").isBlank()) {
                    jdbc.update("DELETE FROM be_parameter_values WHERE member_id=? AND LOWER(column_name)=LOWER(?)",member.getId(),column);
                    throw ApiException.bad("Governed sensitive/masked field cannot be indexed: "+column);
                }
            }
        }
        // Unknown classifications require the review above; known PII cannot be overridden here.
        Long findings=jdbc.queryForObject("SELECT COUNT(*) FROM classifications WHERE data_source_id=? AND LOWER(table_name)=LOWER(?) AND (LOWER(schema_name)=LOWER(?) OR (schema_name IS NULL AND ? IS NULL)) AND LOWER(column_name)=LOWER(?) AND COALESCE(status,'DETECTED')<>'REJECTED' AND pii_type NOT IN ('NONE','NON_PII')",
                Long.class,member.getDataSourceId(),member.getTableName(),member.getSchemaName(),member.getSchemaName(),column);
        if(findings!=null && findings>0) {
            jdbc.update("DELETE FROM be_parameter_values WHERE member_id=? AND LOWER(column_name)=LOWER(?)",member.getId(),column);
            throw ApiException.bad("Known PII cannot be indexed: "+column);
        }
        // Identity columns and free text are inappropriate dropdown dimensions even if discovery missed them.
        if(column.toLowerCase(Locale.ROOT).matches(".*(email|phone|mobile|address|password|secret|token|ssn|iban|name|remark|comment).*"))
            throw ApiException.bad("Sensitive/free-text field is not suitable for a business parameter index: "+column);
        String keys=Objects.toString(member.getKeyColumns(),"");
        if(Arrays.stream(keys.split(",")).anyMatch(k->k.trim().equalsIgnoreCase(column)))
            throw ApiException.bad("Business identifiers must not be stored in the parameter index");
    }
    @Transactional
    public Map<String,Object> refresh(Long entityId) {
        permission("datascope.manage");entities.getDetail(entityId);
        int indexed=0,skipped=0;
        for(var instance:capsules.list(entityId)) {
            try { indexed+=refreshCapsule(instance.getId()); }
            catch(ApiException denied) { skipped++; }
        }
        return Map.of("indexedValues",indexed,"skippedCapsules",skipped,"coverage","Accessible complete captured entities only; not a production-wide count");
    }
    @TransactionalEventListener(fallbackExecution=true)
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void changed(CapsuleChanged event) {
        try { refreshCapsule(event.instanceId()); }
        catch(Exception ignored) {
            // A failed refresh must never leave an old generation eligible for selection.
            jdbc.update("DELETE FROM be_parameter_values WHERE instance_id=?",event.instanceId());
        }
    }
    int refreshCapsule(Long instanceId) {
        var detail=capsules.detail(instanceId); var instance=detail.instance();
        Long entityId=instance.getEntityId();
        jdbc.queryForObject("SELECT id FROM business_entities WHERE id=? FOR UPDATE",Long.class,entityId);
        var config=fields(entityId);
        var members=entities.getDetail(entityId).members();
        jdbc.update("DELETE FROM be_parameter_values WHERE instance_id=?",instanceId);
        if(!"ACTIVE".equals(instance.getStatus())) return 0;
        int count=0;
        for(var field:config) {
            var member=members.stream().filter(m->Objects.equals(m.getId(),field.memberId())).findFirst().orElseThrow();
            checkNonPii(member,field.column());
            var fragment=detail.fragments().stream().filter(f->Objects.equals(f.getMemberId(),field.memberId())).findFirst().orElse(null);
            if(fragment==null || fragment.isTruncated() || !"MASKED".equals(fragment.getFragmentType())) {
                jdbc.update("DELETE FROM be_parameter_values WHERE instance_id=?",instanceId);return 0;
            }
            try {
                JsonNode rows=json.readTree(fragment.getPayloadJson());
                if(rows.isObject()) rows=rows.path("rows");
                if(!rows.isArray()) continue;
                int rowNo=0;
                for(JsonNode row:rows) {
                    int index=rowNo++; JsonNode value=row.get(field.column());
                    if(value==null) { var it=row.fields();while(it.hasNext()){var v=it.next();if(v.getKey().equalsIgnoreCase(field.column()))value=v.getValue();} }
                    if(value==null || !value.isValueNode() || value.isNull() || value.asText().length()>200) continue;
                    jdbc.update("INSERT INTO be_parameter_values(entity_id,instance_id,version_no,member_id,row_no,column_name,value_text) VALUES (?,?,?,?,?,?,?)",
                            entityId,instanceId,instance.getCurrentVersion(),field.memberId(),index,field.column(),value.asText());count++;
                }
            } catch(com.fasterxml.jackson.core.JsonProcessingException malformed) { throw ApiException.bad("Stored capsule is not indexable"); }
        }
        return count;
    }
    private void validateFields(Long entityId) {
        var config=fields(entityId); var members=entities.getDetail(entityId).members();
        for(var f:config) checkNonPii(members.stream().filter(m->Objects.equals(m.getId(),f.memberId())).findFirst().orElseThrow(),f.column());
    }
    /** Recheck classification at use time, including fields previously configured as non-PII. */
    public List<Field> reviewedFields(Long entityId) {
        validateFields(entityId);
        return fields(entityId);
    }
    private static final String ELIGIBLE = " FROM be_parameter_values v JOIN be_entity_instances i ON i.id=v.instance_id AND i.current_version=v.version_no JOIN be_parameter_fields f ON f.entity_id=v.entity_id AND f.member_id=v.member_id AND f.column_name=v.column_name WHERE v.entity_id=? AND i.status='ACTIVE' AND NOT EXISTS (SELECT 1 FROM be_entity_watermarks w WHERE w.instance_id=i.id AND w.status IN ('STALE','FAILED','DRIFTED'))";
    private List<Match> accessible(List<Map<String,Object>> candidates) {
        List<Match> allowed=new ArrayList<>();
        for(var candidate:candidates) {
            Long id=((Number)candidate.get("instance_id")).longValue();
            try {
                var instance=capsules.detail(id).instance();
                if(instance.getStaleAfterMinutes()!=null && (instance.getLastMaterializedAt()==null || instance.getLastMaterializedAt().plusSeconds(instance.getStaleAfterMinutes()*60L).isBefore(java.time.Instant.now()))) continue;
                int version=((Number)candidate.get("version_no")).intValue();
                if(instance.getCurrentVersion()==version && "ACTIVE".equals(instance.getStatus())) allowed.add(new Match(id,version));
            } catch(ApiException denied) { /* no aggregate leakage */ }
        }
        return allowed;
    }
    public Map<String,Object> options(Long entityId) {
        validateFields(entityId);
        var allowed=accessible(jdbc.queryForList("SELECT DISTINCT v.instance_id,v.version_no"+ELIGIBLE+" ORDER BY v.instance_id",entityId));
        Map<String,Set<String>> options=new LinkedHashMap<>();
        // Bounded bind batches, SQL DISTINCT: do not materialize every indexed row in the JVM.
        for(int from=0;from<allowed.size();from+=200) {
            var batch=allowed.subList(from,Math.min(from+200,allowed.size()));
            List<Object> args=new ArrayList<>();args.add(entityId);
            StringJoiner predicates=new StringJoiner(" OR ");
            for(var match:batch){predicates.add("(v.instance_id=? AND v.version_no=?)");args.add(match.instanceId());args.add(match.versionNo());}
            for(var v:jdbc.queryForList("SELECT DISTINCT v.member_id,v.column_name,v.value_text"+ELIGIBLE+" AND ("+predicates+")",args.toArray()))
                options.computeIfAbsent(v.get("member_id")+":"+v.get("column_name"),k->new TreeSet<>()).add((String)v.get("value_text"));
        }
        return Map.of("fields",fields(entityId),"values",options,"coverage","Accessible, current captured entities only");
    }
    public Map<String,Object> select(Long entityId,Selection request) {
        var config=fields(entityId);
        if(request==null || request.conditions()==null || request.conditions().size()>30) throw ApiException.bad("Provide up to 30 conditions");
        for(var c:request.conditions()) if(c==null || c.operator()==null || c.value()==null || c.value().length()>200 || !Set.of("EQ","NE").contains(c.operator()) || config.stream().noneMatch(f->Objects.equals(f.memberId(),c.memberId()) && f.column().equals(c.column())))
            throw ApiException.bad("Select an indexed field and EQ or NE operator");
        Map<Long,Integer> minimum=request.minimumMatchingRows()==null?Map.of():request.minimumMatchingRows();
        for(var e:minimum.entrySet()) if(e.getValue()==null || e.getValue()<1 || e.getValue()>500 || request.conditions().stream().noneMatch(c->Objects.equals(c.memberId(),e.getKey())))
            throw ApiException.bad("A row threshold needs conditions on that member and must be 1 to 500");
        validateFields(entityId);
        Map<Long,List<Condition>> grouped=new HashMap<>(); for(var c:request.conditions()) grouped.computeIfAbsent(c.memberId(),k->new ArrayList<>()).add(c);
        StringBuilder sql=new StringBuilder("SELECT DISTINCT v.instance_id,v.version_no"+ELIGIBLE);
        List<Object> args=new ArrayList<>();args.add(entityId);
        for(var group:grouped.entrySet()) {
            sql.append(" AND (SELECT COUNT(DISTINCT r.row_no) FROM be_parameter_values r WHERE r.instance_id=v.instance_id AND r.version_no=v.version_no AND r.member_id=?");
            args.add(group.getKey());
            for(var c:group.getValue()) {
                sql.append(" AND EXISTS (SELECT 1 FROM be_parameter_values c WHERE c.instance_id=r.instance_id AND c.version_no=r.version_no AND c.member_id=r.member_id AND c.row_no=r.row_no AND c.column_name=? AND c.value_text ")
                    .append("EQ".equals(c.operator())?"=":"<>").append(" ?)");
                args.add(c.column());args.add(c.value());
            }
            sql.append(")>=?");args.add(minimum.getOrDefault(group.getKey(),1));
        }
        sql.append(" ORDER BY v.instance_id");
        var matches=accessible(jdbc.queryForList(sql.toString(),args.toArray()));
        return Map.of("count",matches.size(),"instanceIds",matches.stream().map(Match::instanceId).collect(java.util.stream.Collectors.toCollection(TreeSet::new)),"matches",matches,
                "coverage","Current accessible captured entities; no source query was run");
    }
}
