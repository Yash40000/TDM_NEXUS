package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.audit.AuditService;
import io.forgetdm.businessentity.CapsuleCrypto;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.synth.Generators;
import io.forgetdm.security.*;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Bounded single-path graph execution with immutable approvals and no blind replay of writes. */
@Service
public class FlowStudioService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CapsuleCrypto crypto;
    private final FlowConnectionCatalog connections;
    private final FlowHttpTransport transport;
    private final FlowDefinitionValidator validator;
    private final AccessControlService access;
    private final EntityArchitectureService architectures;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final FlowAiTaskService aiTasks;
    private final FlowAgentService agents;
    @Autowired(required = false)
    private io.forgetdm.diagnostics.RunDiagnostics diagnostics;
    @Value("${forgetdm.api-flow.agent-admin-approval-required:${FORGETDM_FLOW_AGENT_ADMIN_APPROVAL_REQUIRED:false}}")
    private boolean agentAdminApprovalRequired;
    private final String workerId = UUID.randomUUID().toString();
    private final ThreadLocal<Runnable> childHeartbeat = new ThreadLocal<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> { Thread t = new Thread(r, "api-flow-worker"); t.setDaemon(true); return t; });

    public FlowStudioService(JdbcTemplate jdbc, ObjectMapper json, CapsuleCrypto crypto,
                             FlowConnectionCatalog connections, FlowHttpTransport transport,
                             FlowDefinitionValidator validator, AccessControlService access,
                             EntityArchitectureService architectures, AuditService audit,
                             PlatformTransactionManager transactions) {
        this(jdbc, json, crypto, connections, transport, validator, access, architectures, audit, transactions, null);
    }
    public FlowStudioService(JdbcTemplate jdbc, ObjectMapper json, CapsuleCrypto crypto,
                             FlowConnectionCatalog connections, FlowHttpTransport transport,
                             FlowDefinitionValidator validator, AccessControlService access,
                             EntityArchitectureService architectures, AuditService audit,
                             PlatformTransactionManager transactions, FlowAiTaskService aiTasks) {
        this(jdbc, json, crypto, connections, transport, validator, access, architectures, audit, transactions, aiTasks, null);
    }
    @Autowired
    public FlowStudioService(JdbcTemplate jdbc, ObjectMapper json, CapsuleCrypto crypto,
                             FlowConnectionCatalog connections, FlowHttpTransport transport,
                             FlowDefinitionValidator validator, AccessControlService access,
                             EntityArchitectureService architectures, AuditService audit,
                             PlatformTransactionManager transactions, FlowAiTaskService aiTasks, FlowAgentService agents) {
        this.jdbc = jdbc; this.json = json; this.crypto = crypto; this.connections = connections;
        this.transport = transport; this.validator = validator; this.access = access;
        this.architectures = architectures; this.audit = audit; this.tx = new TransactionTemplate(transactions);
        this.aiTasks = aiTasks;
        this.agents = agents;
    }
    public record SaveRequest(String id, Integer version, String name, String description, String kind, Long entityId, JsonNode definition) {}
    public record RunRequest(int count, JsonNode inputs, String clientRequestId, boolean hostedAiConsent, String previousRunId) {
        public RunRequest(int count, JsonNode inputs, String clientRequestId) { this(count, inputs, clientRequestId, false, null); }
        public RunRequest(int count, JsonNode inputs, String clientRequestId, boolean consent) { this(count, inputs, clientRequestId, consent, null); }
    }
    private record Flow(String id, String name, String description, String kind, Long entityId, long owner, Long group,
                        int version, Integer published, String status, JsonNode definition, Instant created, Instant updated) {}
    private record Run(String id, String flowId, String flowName, int version, String kind, long owner, Long group,
                       String requestHash, String status, int count, int completed, String approvedName, String message,
                       String salt, String iv, String cipher, Instant created, Instant finished, Instant expires) {}

    public List<Map<String,Object>> list() {
        AccessPrincipal p = require("datascope.read");
        return jdbc.query("SELECT * FROM api_flow_definition ORDER BY updated_at DESC", this::flow)
                .stream().filter(f -> visible(p, f.owner, f.group)).map(f -> view(f, p)).toList();
    }
    public Map<String,Object> get(String id) { AccessPrincipal p = require("datascope.read"); return view(visibleFlow(id,p),p); }
    public List<Map<String,Object>> connectionViews() {
        require("datascope.read");
        return connections.connections().stream().map(c -> {
            Map<String,Object> out = new LinkedHashMap<>();
            out.put("id",c.id()); out.put("label",c.label()); out.put("baseUrl",c.baseUrl()); out.put("demo",c.demo());
            boolean ready; try { connections.authentication(c); ready=true; } catch(RuntimeException ex) { ready=false; }
            out.put("ready",ready); return out;
        }).toList();
    }
    public Map<String,Object> save(SaveRequest r) {
        AccessPrincipal p = require("datascope.manage");
        if(r == null || r.name == null || r.name.isBlank() || r.name.length()>180) throw ApiException.bad("Flow name is required (maximum 180 characters)");
        if(r.description != null && r.description.length()>2000) throw ApiException.bad("Description is too long");
        if(r.definition == null || r.definition.toString().length()>200_000) throw ApiException.bad("A bounded flow definition is required");
        if(r.kind==null||!Set.of("MINE","GENERATE","AGENT").contains(r.kind)) throw ApiException.bad("Choose GENERATE, MINE or AGENT");
        FlowDefinitionValidator.rejectSecrets(r.definition);
        if(r.entityId != null) architectures.getWorkspace(r.entityId);
        for (JsonNode step : r.definition.path("steps")) if (step.path("type").asText().equals("RETRIEVE") && step.path("source").asText().equals("ENTITY") && r.entityId == null)
            throw ApiException.bad("Link an Entity Architecture in Flow settings before saving an entity retrieval node");
        String id = r.id == null ? UUID.randomUUID().toString() : r.id;
        tx.executeWithoutResult(s -> {
            Instant now=Instant.now();
            if(r.id == null) {
                jdbc.update("INSERT INTO api_flow_definition(id,name,description,kind,entity_id,owner_user_id,owner_group_id,version_no,status,definition_json,created_at,updated_at) VALUES (?,?,?,?,?,?,?,1,'DRAFT',?,?,?)",
                        id,r.name.trim(),r.description,r.kind,r.entityId,p.userId(),firstGroup(p),r.definition.toString(),ts(now),ts(now));
            } else {
                Flow old = visibleFlow(id,p);
                if(!p.isAdmin() && old.owner!=p.userId()) throw ApiException.forbidden("Only the owner can edit this flow");
                if(r.version==null || r.version!=old.version) throw ApiException.conflict("Flow changed; reload before saving");
                int changed=jdbc.update("UPDATE api_flow_definition SET name=?,description=?,kind=?,entity_id=?,version_no=version_no+1,status='DRAFT',definition_json=?,updated_at=? WHERE id=? AND version_no=?",
                        r.name.trim(),r.description,r.kind,r.entityId,r.definition.toString(),ts(now),id,r.version);
                if(changed!=1) throw ApiException.conflict("Flow changed; reload before saving");
            }
            Flow f = rawFlow(id);
            jdbc.update("INSERT INTO api_flow_version(flow_id,version_no,definition_json,created_at) VALUES (?,?,?,?)",id,f.version,f.definition.toString(),ts(now));
        });
        audit.log(p.username(),"API_FLOW_SAVED","Saved API flow " + id); return get(id);
    }
    public Map<String,Object> validate(String id) {
        Flow f=visibleFlow(id,require("datascope.read")); List<String> issues=validator.issues(f.kind,f.definition);
        return Map.of("valid",issues.isEmpty(),"issues",issues,"capabilities",List.of("Connected REST graphs", "Typed maps and conditions", "Run-scoped AI preparation", "Guaranteed response bindings", "Bounded cursor pagination", "Exact distinct record counts", "Immutable run approval", "CSV / JSON / XLSX output"));
    }
    public Map<String,Object> publish(String id, int version) {
        AccessPrincipal p=require("datascope.manage"); Flow f=visibleFlow(id,p);
        if(!p.isAdmin() && f.owner!=p.userId()) throw ApiException.forbidden("Only the owner can publish this flow");
        if(version!=f.version) throw ApiException.conflict("Flow changed; reload before publishing");
        validator.validate(f.kind,f.definition);
        freezeNativeScopes(f.definition,p);
        if(f.entityId!=null && architectures.getWorkspace(f.entityId).publishedVersionNo()==null) throw ApiException.bad("Publish the linked Entity Architecture first");
        if(jdbc.update("UPDATE api_flow_definition SET status='PUBLISHED',published_version=version_no,updated_at=? WHERE id=? AND version_no=?",ts(Instant.now()),id,f.version)!=1)
            throw ApiException.conflict("Flow changed; reload before publishing");
        audit.log(p.username(),"API_FLOW_PUBLISHED","Published API flow " + id + " version " + version); return get(id);
    }
    public Map<String,Object> requestRun(String flowId, RunRequest r) {
        AccessPrincipal p=require("provision.run"); Flow f=visibleFlow(flowId,p);
        if(!f.status.equals("PUBLISHED")) throw ApiException.bad("Publish the flow before requesting execution");
        validator.validate(f.kind,f.definition);
        if(r==null || r.count<1 || r.count>f.definition.path("maxRecords").asInt()) throw ApiException.bad("Requested count exceeds this flow's approved bound");
        if(r.clientRequestId==null || !r.clientRequestId.matches("[A-Za-z0-9_-]{8,80}")) throw ApiException.bad("A unique clientRequestId is required");
        ObjectNode inputs=(ObjectNode)f.definition.path("inputs").deepCopy();
        if(r.inputs!=null && !r.inputs.isNull()) {
            if(!r.inputs.isObject() || r.inputs.toString().length()>20_000) throw ApiException.bad("Run inputs must be a bounded object");
            r.inputs.fields().forEachRemaining(e -> {
                if(!inputs.has(e.getKey())) throw ApiException.bad("Undeclared run input: " + e.getKey());
                JsonNode prior=inputs.get(e.getKey());
                if(!prior.isNull() && prior.getNodeType()!=e.getValue().getNodeType() && !(prior.isNumber()&&e.getValue().isNumber())) throw ApiException.bad("Run input type does not match its declared default: " + e.getKey());
                inputs.set(e.getKey(),e.getValue());
            });
        }
        FlowDefinitionValidator.rejectSecrets(inputs);
        FlowConnectionCatalog.Connection c=connection(f.definition);
        authorizeExecution(p,c,f.kind,f.definition);
        Integer entityVersion=f.entityId==null?null:architectures.getWorkspace(f.entityId).publishedVersionNo();
        if(f.entityId!=null && entityVersion==null) throw ApiException.bad("Linked entity must remain published");
        validateAiAvailability(f.definition,r.hostedAiConsent);
        String hash=sha(f.id+":"+f.version+":"+r.count+":"+inputs+(r.hostedAiConsent?":hosted-ai-consent=true":"")+(r.previousRunId==null?"":":previous="+r.previousRunId));
        List<Run> previous=jdbc.query("SELECT * FROM api_flow_run WHERE owner_user_id=? AND client_request_id=?",this::run,p.userId(),r.clientRequestId);
        if(!previous.isEmpty()) { if(!previous.get(0).requestHash.equals(hash)) throw ApiException.conflict("clientRequestId was already used for a different request"); return getRun(previous.get(0).id); }
        String id=UUID.randomUUID().toString(); ObjectNode state=json.createObjectNode();
        boolean directAdmin=adminDirectRun(p,f.kind);
        state.put("approvalMode",directAdmin?"ADMIN_DIRECT":"REQUIRED");
        state.set("definition",f.definition); state.set("inputs",inputs); state.put("connectionFingerprint",fingerprint(c));
        state.set("toolConnectionFingerprints",toolConnectionFingerprints(f.definition));
        state.set("nativeFlowScopes",freezeNativeScopes(f.definition,p));
        state.put("hostedAiConsent",r.hostedAiConsent);
        if(r.previousRunId!=null) {
            state.put("previousRunId",r.previousRunId);
            state.set("memoryByAgent",conversationMemory(f,p,r.previousRunId));
        }
        state.put("entityId",f.entityId); state.put("entityVersion",entityVersion);
        state.putArray("steps"); state.putArray("rows"); state.put("demo",c!=null&&c.demo());
        String salt=crypto.newKeySalt(); CapsuleCrypto.Encrypted encrypted=crypto.encrypt(state.toString(),salt); Instant now=Instant.now();
        try {
            jdbc.update("INSERT INTO api_flow_run(id,flow_id,flow_name,flow_version,kind,owner_user_id,owner_group_id,client_request_id,request_hash,status,record_count,key_salt,state_iv,state_cipher,created_at,updated_at,expires_at,approved_by,approved_name) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id,f.id,f.name,f.version,f.kind,p.userId(),f.group,r.clientRequestId,hash,directAdmin?"APPROVED":"PENDING_APPROVAL",r.count,salt,encrypted.ivHex(),encrypted.cipherTextBase64(),ts(now),ts(now),ts(now.plus(45,java.time.temporal.ChronoUnit.DAYS)),directAdmin?p.userId():null,directAdmin?p.username():null);
        } catch(org.springframework.dao.DuplicateKeyException ex) {
            Run existing=jdbc.query("SELECT * FROM api_flow_run WHERE owner_user_id=? AND client_request_id=?",this::run,p.userId(),r.clientRequestId).get(0);
            if(!existing.requestHash.equals(hash)) throw ApiException.conflict("clientRequestId was already used for a different request"); return getRun(existing.id);
        }
        audit.log(p.username(),"API_FLOW_RUN_REQUESTED","Requested immutable API flow run " + id);
        if(directAdmin) audit.log(p.username(),"API_FLOW_RUN_ADMIN_DIRECT","Administrator authorized agent workflow run " + id + " without a separate approval step");
        return getRun(id);
    }
    private ObjectNode conversationMemory(Flow f,AccessPrincipal p,String previousId) {
        if(!f.kind.equals("AGENT") || !p.hasPermission("provision.read")) throw ApiException.forbidden("Only agent conversations with run-read access can reuse memory");
        Map<String,Integer> windows=new HashMap<>();
        for(JsonNode a:FlowAttachments.agents(f.definition)) if(a.has("memory")) windows.put(a.path("key").asText(),a.path("memory").path("window").asInt());
        if(windows.isEmpty()) throw ApiException.bad("Attach memory to an agent before continuing a conversation");
        ObjectNode memory=json.createObjectNode(); windows.keySet().forEach(key -> memory.putArray(key));
        Set<String> visited=new HashSet<>(); String cursor=previousId;
        for(int turn=0; cursor!=null && turn<6; turn++) {
            if(!cursor.matches("[A-Fa-f0-9-]{36}") || !visited.add(cursor)) throw ApiException.bad("Invalid conversation history link");
            Run prior=rawRun(cursor);
            if(prior.owner!=p.userId() || !prior.flowId.equals(f.id) || prior.version!=f.version) throw ApiException.forbidden("Memory belongs to the same requester and exact published workflow version only");
            if(!Set.of("COMPLETED","NEEDS_REVIEW").contains(prior.status) || prior.created.isBefore(Instant.now().minus(Duration.ofHours(24))))
                throw ApiException.bad("Continue only a completed conversation from the last 24 hours, or start a new chat");
            ObjectNode previous=state(prior);
            List<JsonNode> events=new ArrayList<>(); previous.path("steps").forEach(events::add); Collections.reverse(events);
            for(JsonNode event:events) {
                String key=event.path("stepKey").asText();
                if(!windows.containsKey(key) || !event.path("type").asText().equals("AI_AGENT") || !event.path("status").asText().equals("PASSED")) continue;
                ArrayNode history=(ArrayNode)memory.path(key);
                if(history.size()<windows.get(key)) {
                    ObjectNode pair=json.createObjectNode(); pair.set("input",event.path("input")); pair.set("output",event.path("response"));
                    history.insert(0,json.createObjectNode().put("runId",prior.id).set("turn",pair));
                }
            }
            cursor=previous.path("previousRunId").asText(null);
        }
        if(memory.toString().getBytes(StandardCharsets.UTF_8).length>64000) throw ApiException.bad("Conversation memory exceeds 64 KB; start a new chat or reduce the memory window");
        return memory;
    }
    public Map<String,Object> approve(String id) {
        AccessPrincipal p=require("provision.approve"); Run r=visibleRun(id,p);
        if(r.expires.isBefore(Instant.now())) throw ApiException.bad("This run request has expired; request a new run");
        if(r.owner==p.userId() && !p.isAdmin()) throw ApiException.forbidden("A different checker must approve this run");
        if(jdbc.update("UPDATE api_flow_run SET status='APPROVED',approved_by=?,approved_name=?,updated_at=? WHERE id=? AND status='PENDING_APPROVAL'",
                p.userId(),p.username(),ts(Instant.now()),id)!=1) throw ApiException.conflict("Run is not pending approval");
        audit.log(p.username(),"API_FLOW_RUN_APPROVED","Approved frozen API flow run " + id + (r.owner==p.userId()?" using explicit administrator approval":"")); return getRun(id);
    }
    public Map<String,Object> launch(String id) {
        return launch(id,new FlowSessionCredentials(Map.of()));
    }
    /** Takes ownership of launch-only credentials, including duplicate/rejected/error paths. */
    public Map<String,Object> launch(String id,FlowSessionCredentials credentials) {
        FlowSessionCredentials session=credentials==null?new FlowSessionCredentials(Map.of()):credentials;
        boolean transferred=false;
        try {
        AccessPrincipal p=require("provision.run"); Run r=visibleRun(id,p);
        if(r.expires.isBefore(Instant.now())) throw ApiException.bad("This run request has expired; request a new run");
        if(r.owner!=p.userId() && !p.isAdmin()) throw ApiException.forbidden("Only the requester can launch this run");
        boolean pendingAdminDirect=r.status.equals("PENDING_APPROVAL")&&adminDirectRun(p,r.kind);
        if(!r.status.equals("APPROVED")&&!pendingAdminDirect) {
            if(Set.of("RUNNING","COMPLETED","FAILED","SHORTFALL","UNKNOWN_OUTCOME","RECOVERY_REQUIRED","NEEDS_REVIEW").contains(r.status)) return getRun(id);
            throw ApiException.bad("This exact run must be approved before launch");
        }
        ObjectNode state=state(r); FlowConnectionCatalog.Connection c=connection(state.path("definition"));
        authorizeExecution(p,c,r.kind,state.path("definition")); verifyFrozen(r.kind,state,c); if(c!=null) connections.authentication(c);
        validateAiAvailability(state.path("definition"),state.path("hostedAiConsent").asBoolean(false));
        Set<String> expectedKeys=new HashSet<>();
        for(JsonNode step:FlowAttachments.agents(state.path("definition"))) expectedKeys.add(step.path("key").asText());
        if(!session.nodeKeys().equals(expectedKeys)) throw ApiException.bad("Provide launch-only session keys for exactly the frozen agent nodes");
        // Existing pending requests can also be run by an administrator. Freeze
        // that authorization only after all safety and credential checks pass.
        if(pendingAdminDirect) {
            state.put("approvalMode","ADMIN_DIRECT");
            CapsuleCrypto.Encrypted encrypted=crypto.encrypt(state.toString(),r.salt);
            if(jdbc.update("UPDATE api_flow_run SET status='APPROVED',approved_by=?,approved_name=?,state_iv=?,state_cipher=?,updated_at=? WHERE id=? AND status='PENDING_APPROVAL'",
                    p.userId(),p.username(),encrypted.ivHex(),encrypted.cipherTextBase64(),ts(Instant.now()),id)!=1) return getRun(id);
            audit.log(p.username(),"API_FLOW_RUN_ADMIN_DIRECT","Administrator authorized pending agent workflow run " + id + " without a separate approval step");
        }
        if(jdbc.update("UPDATE api_flow_run SET status='RUNNING',worker_id=?,lease_until=?,updated_at=? WHERE id=? AND status='APPROVED'",workerId,ts(Instant.now().plusSeconds(120)),ts(Instant.now()),id)!=1) return getRun(id);
        try { workers.execute(() -> { try { execute(id,session); } finally { session.close(); } }); transferred=true; }
        catch(RejectedExecutionException ex) {
            jdbc.update("UPDATE api_flow_run SET status='APPROVED',worker_id=NULL,lease_until=NULL WHERE id=? AND status='RUNNING' AND worker_id=?",id,workerId);
            throw ApiException.conflict("API worker capacity is full. This approved run has not been sent; try Launch again later.");
        }
        audit.log(p.username(),"API_FLOW_RUN_LAUNCHED","Launched API flow run " + id); return getRun(id);
        } finally { if(!transferred) session.close(); }
    }
    public Map<String,Object> cancel(String id) {
        AccessPrincipal p=require("provision.run"); Run r=visibleRun(id,p);
        if(r.owner!=p.userId()&&!p.isAdmin()) throw ApiException.forbidden("Only the requester can cancel this run");
        if(jdbc.update("UPDATE api_flow_run SET status='CANCELLED',finished_at=?,updated_at=? WHERE id=? AND status IN ('PENDING_APPROVAL','APPROVED')",ts(Instant.now()),ts(Instant.now()),id)!=1)
            throw ApiException.conflict("Only an unlaunched run can be cancelled; an in-flight application operation cannot be safely undone");
        return getRun(id);
    }
    public record ReviewRequest(String interruptId, String decision, JsonNode values, String comment) {}

    /** Only a completed boundary can resume; unknown in-flight effects cannot be overridden here. */
    public Map<String,Object> prepareResume(String id) {
        AccessPrincipal p=require("provision.run"); Run r=visibleRun(id,p);
        if(r.owner!=p.userId()&&!p.isAdmin()) throw ApiException.forbidden("Only the requester can resume this run");
        if(r.expires.isBefore(Instant.now())) throw ApiException.bad("This retained run has expired");
        ObjectNode state=state(r);
        if(!state.path("cursor").path("phase").asText().equals("READY")) throw ApiException.conflict("No safe checkpoint is available; reconcile uncertain effects instead");
        if(r.status.equals("APPROVED")) return getRun(id);
        if(!r.status.equals("RECOVERY_REQUIRED")) throw ApiException.conflict("Only a recovered safe checkpoint can be prepared for continuation");
        FlowConnectionCatalog.Connection c=connection(state.path("definition")); verifyFrozen(r.kind,state,c);
        authorizeExecution(p,c,r.kind,state.path("definition"));
        if(jdbc.update("UPDATE api_flow_run SET status='APPROVED',message='Safe checkpoint ready for launch; completed nodes will not repeat',updated_at=? WHERE id=? AND status='RECOVERY_REQUIRED' AND state_cipher=?",ts(Instant.now()),id,r.cipher)!=1)
            throw ApiException.conflict("Run state changed while preparing continuation");
        audit.log(p.username(),"API_FLOW_RUN_RESUME_PREPARED","Prepared safe continuation for run " + id); return getRun(id);
    }

    /** Review a frozen agent output; never replay its completed model or tool calls. */
    public Map<String,Object> review(String id, ReviewRequest request) {
        AccessPrincipal p=require("provision.approve"); Run r=visibleRun(id,p);
        if(!p.hasPermission("provision.read")) throw ApiException.forbidden("Reviewing output requires provision.read");
        if(r.owner==p.userId()&&!p.isAdmin()) throw ApiException.forbidden("A different checker must review this run");
        if(r.expires.isBefore(Instant.now())) throw ApiException.bad("This retained run has expired");
        if(request==null||request.interruptId()==null||request.decision()==null||!Set.of("APPROVE","REJECT").contains(request.decision())||request.comment()==null||request.comment().isBlank()||request.comment().length()>1000)
            throw ApiException.bad("Choose approve or reject and provide a review comment of at most 1000 characters");
        ObjectNode state=state(r); JsonNode interruption=state.path("interrupt");
        String requestHash=sha(json.valueToTree(request).toString());
        if(!r.status.equals("NEEDS_REVIEW")) {
            if(state.path("reviewReceipt").path("hash").asText().equals(requestHash)) return getRun(id);
            throw ApiException.conflict("This run is not waiting for a review decision");
        }
        if(!interruption.path("id").asText().equals(request.interruptId())||!state.path("cursor").path("phase").asText().equals("WAITING_REVIEW"))
            throw ApiException.conflict("Review is stale or this run has no resumable agent interruption");
        FlowConnectionCatalog.Connection c=connection(state.path("definition")); verifyFrozen(r.kind,state,c);
        authorizeExecution(access.principal(r.owner),c,r.kind,state.path("definition"));
        JsonNode fields=interruption.path("fields"), values=request.values();
        if(request.decision().equals("APPROVE")) {
            if(values==null||!values.isObject()||values.size()!=fields.size()||values.toString().length()>32000) throw ApiException.bad("Supply exactly the declared review fields");
            fields.fields().forEachRemaining(field -> {
                JsonNode value=values.path(field.getKey());
                boolean valid=switch(field.getValue().asText()) {case "string" -> value.isTextual()&&value.asText().length()<=8000;case "number" -> value.isNumber()&&Double.isFinite(value.doubleValue());case "boolean" -> value.isBoolean();default -> false;};
                if(!valid) throw ApiException.bad("Invalid review value for " + field.getKey());
            });
            if(!values.path("needsReview").isBoolean()||values.path("needsReview").asBoolean()) throw ApiException.bad("Approved output must set needsReview to false");
            ((ObjectNode)state.path("cursor").path("context").path("steps")).set(interruption.path("node").asText(),values.deepCopy());
            ((ObjectNode)state.path("cursor")).put("phase","READY");
        }
        ObjectNode receipt=state.putObject("reviewReceipt").put("hash",requestHash).put("interruptId",request.interruptId()).put("decision",request.decision()).put("reviewer",p.username()).put("comment",request.comment()).put("at",Instant.now().toString());
        ObjectNode event=json.createObjectNode().put("type","HUMAN_REVIEW").put("stepKey",interruption.path("node").asText()).put("recordIndex",state.path("cursor").path("index").asInt()).put("status",request.decision().equals("APPROVE")?"PASSED":"REJECTED").put("message",request.comment());
        event.set("response",receipt.deepCopy()); ((ArrayNode)state.path("steps")).add(event);
        state.remove("interrupt"); CapsuleCrypto.Encrypted encrypted=crypto.encrypt(state.toString(),r.salt);
        String status=request.decision().equals("APPROVE")?"APPROVED":"CANCELLED";
        if(jdbc.update("UPDATE api_flow_run SET status=?,state_cipher=?,state_iv=?,message=?,updated_at=? WHERE id=? AND status='NEEDS_REVIEW' AND state_cipher=?",status,encrypted.cipherTextBase64(),encrypted.ivHex(),"Human review " + request.decision().toLowerCase() + (status.equals("APPROVED")?"; ready to resume from the next node":"; downstream execution cancelled"),ts(Instant.now()),r.id,r.cipher)!=1)
            throw ApiException.conflict("Another reviewer already changed this run");
        audit.log(p.username(),"API_FLOW_RUN_REVIEWED","Reviewed run " + id + " at " + request.interruptId() + ": " + request.decision()); return getRun(id);
    }
    public List<Map<String,Object>> runs(String flowId) {
        return taskHistory(flowId).stream().limit(100).toList();
    }
    /** Full authorized metadata history for task adoption; no decrypted output rows. */
    public List<Map<String,Object>> taskHistory(String flowId) {
        AccessPrincipal p=require("datascope.read"); visibleFlow(flowId,p);
        return jdbc.query("SELECT * FROM api_flow_run WHERE flow_id=? ORDER BY created_at DESC",this::run,flowId)
                .stream().filter(r -> visible(p,r.owner,r.group)).map(r -> runView(r,false)).toList();
    }
    public Map<String,Object> getRun(String id) { return runView(visibleRun(id,require("datascope.read")),true); }
    public JsonNode output(String id) {
        AccessPrincipal p=require("provision.read"); Run r=visibleRun(id,p);
        if(!r.status.equals("COMPLETED")) throw ApiException.bad("A complete, validated run is required for download");
        if(r.expires.isBefore(Instant.now())) throw ApiException.bad("This output has expired after 45 days");
        audit.log(p.username(),"API_FLOW_OUTPUT_DOWNLOADED","Downloaded API flow run " + id); return state(r).path("rows");
    }

    private void execute(String id,FlowSessionCredentials session) {
        Run r=rawRun(id); ObjectNode state=state(r); JsonNode d=state.path("definition");
        Instant deadline=Instant.now().plusMillis(Math.max(0,Math.min(600000,state.path("remainingMillis").asLong(600000))));
        state.put("activeSegmentDeadline",deadline.toString());
        try {
            FlowConnectionCatalog.Connection c=connection(d);
            verifyFrozen(r.kind,state,c);
            FlowGraphCompiler.Plan plan=FlowGraphCompiler.compile(d);
            FlowAgentService.Budget agentBudget=FlowAgentService.Budget.restore(state.path("agentBudget"));
            boolean continuing=state.has("cursor");
            ObjectNode prepared=json.createObjectNode(), preparationContext=json.createObjectNode();
            if(continuing&&state.path("cursor").path("prepared").isObject()) prepared=(ObjectNode)state.path("cursor").path("prepared").deepCopy();
            preparationContext.set("input",state.path("inputs"));
            preparationContext.putObject("run").put("id",r.id).put("startedAt",r.created.toString());
            preparationContext.set("steps",prepared);
            for(String key:continuing?List.<String>of():plan.preparation()) {
                JsonNode result=local(r,state,c,plan.step(key),preparationContext,-2,deadline);
                if(result.path("needsReview").isBoolean()&&result.path("needsReview").booleanValue()) {
                    finish(r,state,"NEEDS_REVIEW","AI preparation requires human review. Inspect its response, clarify the manual inputs, and request a new approved run. No application API calls were made.");
                    return;
                }
            }
            List<JsonNode> records=new ArrayList<>();
            if(continuing) state.path("cursor").path("records").forEach(records::add);
            else if(r.kind.equals("MINE")) records=mine(r,state,c,deadline,plan.step(plan.firstRecord()),prepared);
            else for(int i=0;i<r.count;i++) records.add(json.createObjectNode());
            int index=0;
            for(JsonNode record:records) {
                if(index<state.path("rows").size()) { index++; continue; }
                ObjectNode context=context(r,state,record,index,prepared);
                int first=r.kind.equals("MINE")?1:0;
                if(first==1) ((ObjectNode)context.path("steps")).set(plan.firstRecord(), record);
                if(plan.graph()) {
                    String node=first==1?plan.next(plan.firstRecord(),"next"):plan.firstRecord(); int traversed=0;
                    ObjectNode cursor;
                    if(continuing&&state.path("cursor").path("index").asInt()==index) {
                        cursor=(ObjectNode)state.path("cursor");
                        if(!cursor.path("phase").asText().equals("READY")) throw ApiException.conflict("Checkpoint is not safe to resume");
                        context=(ObjectNode)cursor.path("context").deepCopy(); node=cursor.path("node").asText(); traversed=cursor.path("traversed").asInt();
                    } else {
                        cursor=state.putObject("cursor").put("version",1).put("index",index).put("node",node).put("traversed",0).put("phase","READY");
                        cursor.set("records",json.valueToTree(records)); cursor.set("prepared",prepared); cursor.set("context",context); checkpoint(r,state,index);
                    }
                    cursor.set("context",context);
                    while(!node.equals("output")) {
                        if(++traversed>d.path("steps").size()*8) throw ApiException.bad("Flow graph exceeded its bounded traversal budget");
                        if(plan.steps().values().stream().anyMatch(candidate -> FlowGraphCompiler.type(candidate).equals("LOOP"))) context.put("_traversal",traversed);
                        JsonNode step=plan.step(node); String type=FlowGraphCompiler.type(step),port="next";
                        cursor.put("phase","IN_FLIGHT").put("traversed",traversed); checkpoint(r,state,index);
                        if(type.equals("HTTP")) call(r,state,c,step,context,index,null,deadline);
                        else {
                            if(type.equals("AI_TASK")) throw ApiException.bad("AI preparation cannot execute inside the record loop");
                            JsonNode result=type.equals("AI_AGENT")?agent(r,state,c,step,context,index,deadline,session,agentBudget)
                                    :local(r,state,c,step,context,index,deadline);
                            if((type.equals("AI_AGENT")||type.equals("LOOP"))&&result.path("needsReview").asBoolean(false)) {
                                if(type.equals("AI_AGENT")) {
                                    cursor.put("node",plan.next(node,"next")).put("phase","WAITING_REVIEW");
                                    ObjectNode interruption=state.putObject("interrupt").put("id",UUID.randomUUID().toString()).put("node",node).put("label",step.path("label").asText(node));
                                    interruption.set("fields",step.path("responseFields")); interruption.set("proposed",result.deepCopy());
                                    state.set("agentBudget",agentBudget.snapshot(json));
                                }
                                finish(r,state,"NEEDS_REVIEW",type.equals("LOOP") ? "Loop condition was not satisfied within its maximum iterations. No downstream nodes were executed. Review completed effects before another run." : "Agent requested human review. Inspect its response and recorded tool effects, clarify inputs, and request a new approved run. No downstream nodes were executed; completed tools were not rolled back.");
                                return;
                            }
                            if(type.equals("CONDITION")||type.equals("LOOP")) port=result.path("port").asText();
                        }
                        node=plan.next(node,port);
                        cursor.put("node",node).put("phase","READY"); state.set("agentBudget",agentBudget.snapshot(json));
                        session.assertNoSecrets(cursor.toString()); checkpoint(r,state,index);
                    }
                } else for(int s=first;s<d.path("steps").size();s++) call(r,state,c,d.path("steps").get(s),context,index,null,deadline);
                JsonNode row=FlowBindings.resolve(d.path("output"),context);
                row.fields().forEachRemaining(e -> { if(e.getValue().isContainerNode()||e.getValue().asText().length()>4096) throw ApiException.bad("Output columns must resolve to scalar values of at most 4096 characters"); });
                ((ArrayNode)state.path("rows")).add(row); checkpoint(r,state,++index);
            }
            boolean complete=index==r.count;
            state.remove("cursor");
            finish(r,state,complete?"COMPLETED":"SHORTFALL", complete?"Requested records and configured response assertions verified":"Only " + index + " distinct matching records were available; no replacement records were generated");
        } catch(FlowHttpTransport.TransportFailure ex) {
            if(diagnostics!=null) diagnostics.emit(r.kind.equals("AGENT")?"AGENT":"API_FLOW", r.id, r.owner,
                    "TRANSPORT_EXCEPTION", "ERROR", ex.uncertain()?"UNKNOWN_OUTCOME":"FAILED", Map.of(), ex);
            finish(r,state,ex.uncertain()?"UNKNOWN_OUTCOME":"FAILED",ex.uncertain()?"The API outcome is uncertain. Do not replay this write; reconcile it with the application using this run ID.":"The API request failed its bounded transport policy. Review the connection and evidence.");
        } catch(RuntimeException ex) {
            finish(r,state,"FAILED",ex instanceof ApiException ? bounded(ex.getMessage(),800)+". Completed application operations were not rolled back.":"Execution stopped safely. Review the last step; completed application operations were not rolled back.");
            if(diagnostics!=null) diagnostics.emit(r.kind.equals("AGENT")?"AGENT":"API_FLOW", r.id, r.owner,
                    "RUN_EXCEPTION", "ERROR", "FAILED", Map.of(), ex);
        }
    }
    private List<JsonNode> mine(Run r,ObjectNode state,FlowConnectionCatalog.Connection c,Instant deadline,JsonNode step,ObjectNode prepared) {
        JsonNode p=step.path("pagination");
        LinkedHashMap<String,JsonNode> selected=new LinkedHashMap<>(); Set<String> cursors=new HashSet<>(); String cursor=null;
        for(int page=0;page<p.path("maxPages").asInt();page++) {
            ObjectNode context=context(r,state,json.createObjectNode(),page,prepared);
            Map<String,String> extra=new LinkedHashMap<>();
            extra.put(p.path("pageSizeParam").asText(),String.valueOf(p.path("pageSize").asInt()));
            if(cursor!=null) extra.put(p.path("cursorParam").asText(),cursor);
            JsonNode response=call(r,state,c,step,context,-1,extra,deadline);
            JsonNode items=FlowBindings.at(response,p.path("itemsPath").asText());
            if(!items.isArray()) throw ApiException.bad("Mining response does not contain the configured items array");
            for(JsonNode item:items) {
                JsonNode identity=FlowBindings.at(item,p.path("identityPath").asText());
                if(!item.isObject()||identity.isMissingNode()||identity.isNull()||identity.isContainerNode()||identity.asText().isBlank()) throw ApiException.bad("Every mined record needs a non-null scalar business identity");
                String key=identity.toString(); JsonNode old=selected.putIfAbsent(key,item);
                if(old!=null&&!old.equals(item)) throw ApiException.bad("The API changed a duplicate identity during pagination; a consistent extract cannot be claimed");
                if(selected.size()>=r.count) return new ArrayList<>(selected.values());
            }
            JsonNode next=FlowBindings.at(response,p.path("nextCursorPath").asText());
            if(next.isContainerNode()) throw ApiException.bad("Invalid pagination cursor: expected a scalar token");
            if(next.isMissingNode()||next.isNull()||next.asText().isBlank()) return new ArrayList<>(selected.values());
            if(next.asText().length()>2000||!cursors.add(next.asText())) throw ApiException.bad("Invalid or repeated pagination cursor");
            cursor=next.asText();
        }
        throw ApiException.bad("Pagination budget reached before satisfying the requested count; narrow the criteria or review the flow limits");
    }
    private JsonNode call(Run r,ObjectNode state,FlowConnectionCatalog.Connection c,JsonNode step,ObjectNode context,int recordIndex,Map<String,String> extra,Instant deadline) {
        beforeStep(r,state,c,deadline);
        String path=(step.path("_resolved").asBoolean(false)?step.path("path"):FlowBindings.resolve(step.path("path"),context)).asText();
        JsonNode query=step.path("_resolved").asBoolean(false)?step.path("query"):FlowBindings.resolve(step.path("query"),context); Map<String,String> params=new LinkedHashMap<>();
        query.fields().forEachRemaining(e -> { if(e.getValue().isContainerNode()||e.getValue().isNull()) throw ApiException.bad("Query parameters must be scalar non-null values"); params.put(e.getKey(),e.getValue().asText()); });
        if(extra!=null) params.putAll(extra);
        JsonNode body=step.hasNonNull("body")?(step.path("_resolved").asBoolean(false)?step.path("body"):FlowBindings.resolve(step.path("body"),context)):null;
        ObjectNode event=json.createObjectNode(); event.put("recordIndex",recordIndex); event.put("stepKey",step.path("key").asText());
        event.put("label",step.path("label").asText(step.path("key").asText())); event.put("type",step.has("_parentStepKey")?"AGENT_TOOL":"HTTP"); event.put("status","SENDING"); event.put("attempt",1);
        if(step.has("_parentStepKey")) {
            event.put("parentStepKey",step.path("_parentStepKey").asText()); event.put("toolKey",step.path("_toolKey").asText()); event.put("iteration",step.path("_iteration").asInt());
        }
        event.put("message","Request intent persisted before HTTP call"); ((ArrayNode)state.path("steps")).add(event);
        checkpoint(r,state,state.path("rows").size()); long started=System.nanoTime();
        try {
            FlowHttpTransport.Response response=transport.exchange(c,step.path("method").asText(),path,params,body,
                    r.id+"-"+recordIndex+"-"+step.path("key").asText()+(context.has("_traversal")?"-"+context.path("_traversal").asInt():""));
            event.put("httpStatus",response.status()); event.put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            if(c.demo()&&!step.has("_parentStepKey")) event.set("response",response.body()); else event.put("response","Protected response; only explicitly mapped output columns are exposed");
            if(response.status()!=step.path("expectedStatus").asInt()) throw ApiException.bad("Step " + step.path("key").asText() + " returned HTTP " + response.status() + "; expected " + step.path("expectedStatus").asInt());
            for(JsonNode a:step.path("assertions")) {
                JsonNode actual=FlowBindings.at(response.body(),a.path("path").asText()), expected=FlowBindings.resolve(a.path("equals"),context);
                if(!FlowBindings.assertMatches(actual,expected,a.path("operator").asText("EQUALS"))) throw ApiException.bad("Response assertion failed at step " + step.path("key").asText() + " field " + a.path("path").asText());
            }
            if(!step.has("_parentStepKey")) ((ObjectNode)context.path("steps")).set(step.path("key").asText(),response.body());
            event.put("status","PASSED"); event.put("message","HTTP status and configured response assertions passed"); checkpoint(r,state,state.path("rows").size());
            return response.body();
        } catch(RuntimeException ex) {
            event.put("status",ex instanceof FlowHttpTransport.TransportFailure f && f.uncertain()?"UNKNOWN_OUTCOME":"FAILED");
            event.put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            event.put("message","Step stopped; no automatic HTTP replay was attempted");
            throw ex;
        }
    }
    private JsonNode local(Run r,ObjectNode state,FlowConnectionCatalog.Connection c,JsonNode step,ObjectNode context,int recordIndex,Instant deadline) {
        beforeStep(r,state,c,deadline);
        String type=FlowGraphCompiler.type(step);
        ObjectNode event=json.createObjectNode(); event.put("recordIndex",recordIndex); event.put("stepKey",step.path("key").asText());
        event.put("label",step.path("label").asText(step.path("key").asText())); event.put("type",type); event.put("status","INTENT"); event.put("attempt",1);
        if(type.equals("AI_TASK")) { event.put("providerId",step.path("providerId").asText()); event.put("model",step.path("model").asText()); }
        event.put("message",type.equals("AI_TASK")?"Run preparation intent persisted before model call":"Local node evaluation intent persisted");
        ((ArrayNode)state.path("steps")).add(event); checkpoint(r,state,state.path("rows").size()); long started=System.nanoTime();
        try {
            JsonNode result;
            if(type.equals("MAP")) {
                result=FlowBindings.resolve(step.path("values"),context);
                if(result.toString().getBytes(StandardCharsets.UTF_8).length>256*1024) throw ApiException.bad("Map output exceeds its 256 KB safety budget");
            } else if(type.equals("CONDITION")||type.equals("LOOP")) {
                JsonNode rule=step.path("condition"),left=FlowBindings.resolve(rule.path("left"),context);
                JsonNode right=rule.has("right")?FlowBindings.resolve(rule.path("right"),context):null;
                boolean match=FlowBindings.conditionMatches(left,right,rule.path("operator").asText());
                String port=type.equals("LOOP")?(match?"next":"repeat"):(match?"true":"false");
                ObjectNode outcome=json.createObjectNode().put("result",match).put("port",port);
                if(type.equals("LOOP")) {
                    int iteration=context.path("steps").path(step.path("key").asText()).path("iteration").asInt(0)+1;
                    outcome.put("iteration",iteration).put("needsReview",!match&&iteration>=step.path("maxIterations").asInt()); event.put("iteration",iteration);
                    if (!match && !outcome.path("needsReview").asBoolean()) {
                        JsonNode feedback=step.has("feedback")?FlowBindings.resolve(step.path("feedback"),context):json.getNodeFactory().textNode("");
                        if (!feedback.isTextual() || feedback.asText().length()>8000) throw ApiException.bad("Loop feedback must resolve to text up to 8000 characters");
                        context.putObject("loop").put("iteration",iteration+1).put("feedback",feedback.asText());
                    }
                }
                result=outcome; event.put("branch",port); event.put("port",port);
            } else if(type.equals("AI_TASK")) {
                if(aiTasks==null) throw ApiException.bad("AI task execution is unavailable");
                result=aiTasks.execute(step,context,state.path("hostedAiConsent").asBoolean(false));
            } else if(type.equals("RETRIEVE")) {
                JsonNode documents;
                if (step.path("source").asText().equals("ENTITY")) {
                    if (!state.hasNonNull("entityId") || !state.hasNonNull("entityVersion")) throw ApiException.bad("Retrieval requires a linked published Entity Architecture");
                    documents = AccessContext.callAs(access.principal(r.owner), null, () -> {
                        var version = architectures.getVersion(state.path("entityId").asLong(), state.path("entityVersion").asInt());
                        var workspace = version.workspace(); var docs = json.createArrayNode();
                        // Expose structural metadata only: never criteria, masking parameters, credentials or sample values.
                        for (var app : workspace.applications()) for (String table : app.tables()) {
                            StringBuilder text = new StringBuilder(workspace.name()).append(" / ").append(app.label()).append(" / ").append(app.schema()).append(" / ").append(table);
                            if (workspace.fieldRules() != null) for (var field : workspace.fieldRules()) if (Objects.equals(field.sliceId(), app.id()) && Objects.equals(field.table(), table)) text.append("\nColumn ").append(field.column()).append(" ").append(field.dataType());
                            docs.addObject().put("source", "entity:" + state.path("entityId").asLong() + ":v" + version.versionNo() + ":" + app.id() + ":" + table).put("text", text.toString());
                        }
                        return docs;
                    });
                } else documents = FlowBindings.resolve(step.path("documents"), context);
                JsonNode query = FlowBindings.resolve(step.path("query"), context);
                if (!query.isTextual()) throw ApiException.bad("Retrieval query must resolve to text");
                result = FlowRetrieval.retrieve(json, query.asText(), documents, step.path("source").asText().equals("ENTITY") ? "text" : step.path("textPath").asText(), step.path("source").asText().equals("ENTITY") ? "source" : step.path("sourcePath").asText(), step.path("topK").asInt());
            } else throw ApiException.bad("Unsupported local flow node");
            ((ObjectNode)context.path("steps")).set(step.path("key").asText(),result);
            if(type.equals("RETRIEVE")) event.set("response",json.createObjectNode().put("count",result.path("count").asInt()).put("needsReview",result.path("needsReview").asBoolean()).put("method","LEXICAL"));
            else if(c==null||c.demo()||type.equals("CONDITION")||type.equals("LOOP")||type.equals("AI_TASK")) event.set("response",result);
            else event.put("response","Protected mapped response; only explicitly mapped output columns are exposed");
            event.put("status",type.equals("LOOP")&&result.path("needsReview").asBoolean(false)?"NEEDS_REVIEW":"PASSED"); event.put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            event.put("message",type.equals("CONDITION")?"Condition selected the "+result.path("port").asText()+" route":type.equals("AI_TASK")?"Run preparation returned the declared typed output":"Mapped values are available to connected downstream nodes");
            checkpoint(r,state,state.path("rows").size()); return result;
        } catch(RuntimeException failure) {
            event.put("status","FAILED"); event.put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            event.put("message","Node failed; no downstream branch was executed"); throw failure;
        }
    }
    private JsonNode agent(Run r,ObjectNode state,FlowConnectionCatalog.Connection c,JsonNode step,ObjectNode context,
                           int recordIndex,Instant deadline,FlowSessionCredentials session,FlowAgentService.Budget budget) {
        beforeStep(r,state,c,deadline);
        if(!r.kind.equals("AGENT")||r.count!=1||agents==null) throw ApiException.bad("Agent execution requires one approved conversation");
        ObjectNode event=json.createObjectNode().put("recordIndex",recordIndex).put("stepKey",step.path("key").asText())
                .put("label",step.path("label").asText(step.path("key").asText())).put("type","AI_AGENT")
                .put("providerId",step.path("providerId").asText()).put("model",step.path("model").asText())
                .put("status","INTENT").put("attempt",1).put("message","Agent intent persisted before any model or tool call");
        if(context.hasNonNull("_parentAgent")) event.put("parentStepKey",context.path("_parentAgent").asText());
        ((ArrayNode)state.path("steps")).add(event); checkpoint(r,state,state.path("rows").size());
        JsonNode mappedInput=FlowBindings.resolve(step.path("input"),context);
        session.assertNoSecrets(mappedInput.toString()); event.set("input",mappedInput);
        context.set("_memory",state.path("memoryByAgent").path(step.path("key").asText()));
        long started=System.nanoTime(); int[] rounds={0}; ObjectNode[] modelEvent={null}; long[] modelStarted={0};
        try {
            JsonNode result=agents.execute(step,context,session,state.path("hostedAiConsent").asBoolean(false),
                    (tool,arguments,iteration) -> {
                        beforeStep(r,state,c,deadline);
                        if (FlowNativeTools.nativeTool(tool)) {
                            ObjectNode nativeEvent=json.createObjectNode().put("recordIndex",recordIndex).put("stepKey",tool.path("key").asText())
                                .put("parentStepKey",step.path("key").asText()).put("toolKey",tool.path("key").asText()).put("label",tool.path("label").asText())
                                .put("type","AGENT_TOOL").put("status","RUNNING").put("attempt",1).put("iteration",iteration);
                            ((ArrayNode)state.path("steps")).add(nativeEvent); checkpoint(r,state,state.path("rows").size());
                            long nativeStarted=System.nanoTime();
                            try {
                                JsonNode response=nativeTool(r,state,step,tool,arguments,deadline);
                                nativeEvent.set("response",response); nativeEvent.put("status","PASSED").put("durationMs",(System.nanoTime()-nativeStarted)/1_000_000);
                                checkpoint(r,state,state.path("rows").size()); return response;
                            } catch(RuntimeException failure) { nativeEvent.put("status","FAILED").put("durationMs",(System.nanoTime()-nativeStarted)/1_000_000); checkpoint(r,state,state.path("rows").size()); throw failure; }
                        }
                        if(tool.path("type").asText().equals("DOCUMENT")) {
                            long documentStarted=System.nanoTime();
                            ObjectNode documentEvent=json.createObjectNode().put("recordIndex",recordIndex).put("stepKey",tool.path("key").asText()).put("parentStepKey",step.path("key").asText()).put("toolKey",tool.path("key").asText()).put("label",tool.path("label").asText()).put("type","AGENT_TOOL").put("status","RUNNING").put("attempt",1).put("iteration",iteration);
                            ((ArrayNode)state.path("steps")).add(documentEvent); checkpoint(r,state,state.path("rows").size());
                            try {
                                ObjectNode found=FlowDocumentTool.search(json,tool,arguments,context.path("input"));
                                ObjectNode projected=agents.projectForModel(found,tool.path("responseFields"),true); session.assertNoSecrets(projected.toString());
                                documentEvent.set("response",projected); documentEvent.put("status","PASSED").put("durationMs",(System.nanoTime()-documentStarted)/1_000_000); checkpoint(r,state,state.path("rows").size()); return found;
                            } catch(RuntimeException failure) { documentEvent.put("status","FAILED").put("durationMs",(System.nanoTime()-documentStarted)/1_000_000); checkpoint(r,state,state.path("rows").size()); throw failure; }
                        }
                        if(tool.path("type").asText().equals("AGENT")) {
                            ObjectNode childContext=json.createObjectNode(); childContext.set("input",arguments); childContext.putObject("steps"); childContext.put("_parentAgent",step.path("key").asText());
                            int childIndex=state.path("steps").size();
                            try { return agent(r,state,c,tool.path("agent"),childContext,recordIndex,deadline,session,budget); }
                            finally {
                                if(state.path("steps").size()>childIndex) {
                                    ((ObjectNode)state.path("steps").get(childIndex)).put("parentStepKey",step.path("key").asText())
                                        .put("toolKey",tool.path("key").asText()).put("iteration",iteration);
                                    checkpoint(r,state,state.path("rows").size());
                                }
                            }
                        }
                        var toolConnection=tool.hasNonNull("connectionId")?connections.require(tool.path("connectionId").asText()):c;
                        if(toolConnection==null) throw ApiException.bad("Agent tools require an approved deployment connection");
                        boolean write=!tool.path("method").asText().equals("GET");
                        if(write&&(!step.path("allowWrites").asBoolean()||!access.principal(r.owner).hasPermission("synthetic.run")))
                            throw ApiException.forbidden("Agent application writes require designer opt-in and current write permission");
                        ObjectNode toolContext=json.createObjectNode(); toolContext.set("args",arguments);
                        toolContext.set("input",context.path("input")); toolContext.putObject("steps");
                        ObjectNode request=(ObjectNode)tool.deepCopy();
                        request.put("key",step.path("key").asText()+"_tool_"+iteration+"_"+state.path("steps").size());
                        request.put("path",FlowBindings.resolveToolPath(tool.path("path"),toolContext));
                        request.set("query",FlowBindings.resolve(tool.path("query"),toolContext));
                        request.set("body",FlowBindings.resolve(tool.path("body"),toolContext));
                        request.put("_resolved",true);
                        request.putArray("assertions");
                        request.put("_parentStepKey",step.path("key").asText()).put("_toolKey",tool.path("key").asText()).put("_iteration",iteration);
                        session.assertNoSecrets(request.toString());
                        if(write) budget.write("request:"+sha(toolConnection.id()+":"+tool.path("method").asText()+":"+request.path("path")+":"+request.path("query")+":"+request.path("body")));
                        // Templates are resolved once; model strings never introduce a second binding pass.
                        JsonNode response=call(r,state,toolConnection,request,toolContext,recordIndex,null,deadline);
                        ObjectNode projection=agents.projectForModel(response,tool.path("responseFields"),tool.path("allowStructuredResponse").asBoolean(false));
                        session.assertNoSecrets(projection.toString());
                        ((ObjectNode)state.path("steps").get(state.path("steps").size()-1)).set("response",projection);
                        checkpoint(r,state,state.path("rows").size());
                        return response;
                    }, () -> {
                        beforeStep(r,state,c,deadline); event.put("iteration",++rounds[0]);
                        event.put("message","Agent model call intent persisted");
                        modelEvent[0]=json.createObjectNode().put("recordIndex",recordIndex)
                                .put("stepKey",step.path("key").asText()+"_model_"+rounds[0]).put("parentStepKey",step.path("key").asText())
                                .put("label","Agent model turn "+rounds[0]).put("type","AGENT_MODEL").put("status","INTENT")
                                .put("providerId",step.path("providerId").asText()).put("model",step.path("model").asText())
                                .put("iteration",rounds[0]).put("attempt",1).put("message","Model intent persisted before hosted request");
                        ((ArrayNode)state.path("steps")).add(modelEvent[0]); modelStarted[0]=System.nanoTime();
                        checkpoint(r,state,state.path("rows").size());
                    },budget,(iteration,toolKey,review) -> {
                        modelEvent[0].put("status","PASSED").put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-modelStarted[0]));
                        ObjectNode outcome=modelEvent[0].putObject("response").put("action",toolKey==null?"FINAL_RESPONSE":"TOOL_CALL");
                        if(toolKey==null) outcome.put("needsReview",review); else outcome.put("toolKey",toolKey);
                        modelEvent[0].put("message",toolKey==null?"Model returned a valid typed final response":"Model selected a declared tool with valid typed arguments");
                        checkpoint(r,state,state.path("rows").size());
                    });
            boolean fulfillmentAgent=false;
            for(JsonNode declared:step.path("tools")) if(declared.path("type").asText().equals("RUN_SAVED_FLOW")) fulfillmentAgent=true;
            if(fulfillmentAgent && state.path("childRuns").isEmpty() && !result.path("needsReview").asBoolean()) {
                ObjectNode review=(ObjectNode)result.deepCopy(); review.put("needsReview",true);
                if(review.has("answer")) review.put("answer","No child extract was executed. Clarify the requirement or review the selected flows; no data delivery can be claimed.");
                result=review;
            }
            session.assertNoSecrets(result.toString());
            ((ObjectNode)context.path("steps")).set(step.path("key").asText(),result);
            event.set("response",result); event.put("status","PASSED");
            event.put("message",result.path("needsReview").asBoolean(false)?"Agent requested human review; downstream execution is blocked":"Agent returned the declared typed result");
            event.put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            checkpoint(r,state,state.path("rows").size()); return result;
        } catch(RuntimeException failure) {
            if(modelEvent[0]!=null&&modelEvent[0].path("status").asText().equals("INTENT"))
                modelEvent[0].put("status","FAILED").put("message","Model turn failed validation or transport; no retry was attempted")
                        .put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-modelStarted[0]));
            event.put("status",failure instanceof FlowHttpTransport.TransportFailure f&&f.uncertain()?"UNKNOWN_OUTCOME":"FAILED");
            event.put("durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            event.put("message","Agent stopped; no automatic model or tool replay was attempted"); throw failure;
        }
    }
    /** Freeze the designer's allow-list before approval, without disclosing credentials or row data to AI. */
    private ObjectNode freezeNativeScopes(JsonNode definition,AccessPrincipal principal) {
        ObjectNode scopes=json.createObjectNode();
        for(JsonNode agent:FlowAttachments.agents(definition)) for(JsonNode tool:agent.path("tools")) if(FlowNativeTools.nativeTool(tool)) {
            FlowNativeTools.validate(tool);
            if(!principal.hasPermission("datascope.read") || !principal.hasPermission("provision.read")) throw ApiException.forbidden("Forge tools require architecture and run read permission");
            ArrayNode entries=scopes.putArray(agent.path("key").asText()+":"+tool.path("key").asText());
            for(JsonNode id:tool.path("flowIds")) {
                Flow flow=visibleFlow(id.asText(),principal);
                validateReusableFlow(flow);
                var entity=architectures.getWorkspace(flow.entityId);
                if(entity.publishedVersionNo()==null) throw ApiException.bad("Publish each reusable flow's Entity Architecture first");
                authorizeExecution(principal,connection(flow.definition),flow.kind,flow.definition);
                ObjectNode entry=entries.addObject().put("flowId",flow.id).put("flowVersion",flow.version).put("entityId",flow.entityId)
                    .put("entityVersion",entity.publishedVersionNo()).put("definitionHash",sha(flow.definition.toString()))
                    .put("connectionFingerprint",fingerprint(connection(flow.definition)));
                var version=architectures.getVersion(flow.entityId,entity.publishedVersionNo()).workspace();
                ObjectNode descriptor=entry.putObject("descriptor").put("flowId",flow.id).put("flowName",bounded(flow.name,120))
                    .put("entityId",flow.entityId).put("entityName",bounded(version.name(),120)).put("entityVersion",entity.publishedVersionNo())
                    .put("maxRecords",Math.min(tool.path("maxRecords").asInt(),flow.definition.path("maxRecords").asInt()));
                List<String> tables=new ArrayList<>();
                for(var app:version.applications()) for(String table:app.tables()) tables.add(table);
                descriptor.put("tables",bounded(String.join(", ",tables),180));
                ObjectNode inputs=descriptor.putObject("inputs");
                flow.definition.path("inputs").fields().forEachRemaining(e->inputs.put(e.getKey(),e.getValue().getNodeType().name()));
                if(descriptor.toString().length()>1200) throw ApiException.bad("Reusable flow metadata is too large for bounded discovery");
            }
        }
        return scopes;
    }
    private void validateReusableFlow(Flow flow) {
        if(!flow.status.equals("PUBLISHED") || !flow.kind.equals("MINE") || flow.entityId==null)
            throw ApiException.bad("Choose a published read-only mining flow linked to a published Entity Architecture");
        validator.validate(flow.kind,flow.definition);
        if(FlowDefinitionValidator.hasWrites(flow.definition) || !FlowAttachments.agents(flow.definition).isEmpty()
                || !FlowGraphCompiler.compile(flow.definition).preparation().isEmpty())
            throw ApiException.bad("Reusable mining flows must not contain AI calls, writes, or recursive delegation");
    }
    private void verifyNativeScope(JsonNode scope,AccessPrincipal principal) {
        Flow current=visibleFlow(scope.path("flowId").asText(),principal); validateReusableFlow(current);
        if(current.version!=scope.path("flowVersion").asInt() || !Objects.equals(current.entityId,scope.path("entityId").asLong())
                || !sha(current.definition.toString()).equals(scope.path("definitionHash").asText())
                || !fingerprint(connection(current.definition)).equals(scope.path("connectionFingerprint").asText()))
            throw ApiException.conflict("A reusable flow changed after approval; request a new parent run");
        var entity=architectures.getWorkspace(current.entityId);
        if(!Objects.equals(entity.publishedVersionNo(),scope.path("entityVersion").asInt())) throw ApiException.conflict("A candidate architecture changed after approval; request a new parent run");
        authorizeExecution(principal,connection(current.definition),current.kind,current.definition);
    }
    private JsonNode nativeTool(Run parent,ObjectNode state,JsonNode agent,JsonNode tool,ObjectNode arguments,Instant deadline) {
        AccessPrincipal principal=access.principal(parent.owner);
        return AccessContext.callAs(principal,null,()-> {
            require("datascope.read"); require("provision.read");
            JsonNode scopes=state.path("nativeFlowScopes").path(agent.path("key").asText()+":"+tool.path("key").asText());
            if(!scopes.isArray() || scopes.isEmpty()) throw ApiException.bad("This run has no frozen Forge tool scope; request a new run");
            for(JsonNode scope:scopes) verifyNativeScope(scope,principal);
            if(tool.path("type").asText().equals("FIND_ARCHITECTURE")) {
                String query=arguments.path("query").asText();
                if(query.isBlank() || query.length()>2000) throw ApiException.bad("Use a discovery query from 1 to 2000 characters");
                Set<String> terms=new HashSet<>(Arrays.asList(query.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")));
                terms.removeIf(term->term.length()<3 || Set.of("the","from","with","give","find","last","days","records","need","please","for").contains(term));
                List<JsonNode> ranked=new ArrayList<>(); scopes.forEach(ranked::add);
                java.util.function.ToIntFunction<JsonNode> score=scope -> { String text=scope.path("descriptor").toString().toLowerCase(Locale.ROOT); return (int)terms.stream().filter(text::contains).count(); };
                ranked.sort(Comparator.comparingInt(score).reversed());
                ObjectNode result=json.createObjectNode(); ArrayNode candidates=result.putArray("candidates");
                ArrayNode discovered=state.withArray("discoveredFlows");
                for(JsonNode scope:ranked) if(score.applyAsInt(scope)>0 && candidates.size()<3) {
                    candidates.add(scope.path("descriptor")); discovered.add(scope.path("flowId").asText());
                }
                // Ranking supplies evidence, not authorization or a claim that semantic matching is certain.
                result.put("needsReview",candidates.isEmpty()).put("message",candidates.isEmpty()?"No matching approved architecture/flow. Ask the user to clarify.":"Compare these authorized candidates against the requirement. If ambiguous, ask the user. Only the linked saved APIs execute; architecture metadata itself is not a database extraction plan.");
                if(candidates.toString().length()>4096) throw ApiException.bad("Candidate metadata exceeds the model response budget; narrow the tool's flow selection");
                return result;
            }
            JsonNode scope=null;
            for(JsonNode item:scopes) if(item.path("flowId").asText().equals(arguments.path("flowId").asText())) scope=item;
            if(scope==null || !arguments.path("entityId").isIntegralNumber() || scope.path("entityId").asLong()!=arguments.path("entityId").asLong())
                throw ApiException.bad("Choose an allowed flow and its exact linked architecture");
            boolean discovered=false; for(JsonNode id:state.path("discoveredFlows")) if(id.asText().equals(scope.path("flowId").asText())) discovered=true;
            if(!discovered) throw ApiException.bad("Discover the architecture before selecting its saved flow");
            if(!arguments.path("count").isIntegralNumber() || arguments.path("count").asInt()<1
                    || arguments.path("count").asInt()>scope.path("descriptor").path("maxRecords").asInt()) throw ApiException.bad("Requested child count exceeds the designer's approved limit");
            String inputText=arguments.path("inputsJson").asText();
            if(inputText.length()>16000) throw ApiException.bad("Child inputs exceed their size limit");
            JsonNode inputs=parse(inputText);
            if(!inputs.isObject()) throw ApiException.bad("Child inputs must be a JSON object containing only declared inputs");
            FlowDefinitionValidator.rejectSecrets(inputs);
            int count=arguments.path("count").asInt();
            ArrayNode children=state.withArray("childRuns");
            String requestKey=sha(scope.path("flowId").asText()+":"+count+":"+inputs);
            for(JsonNode child:children) if(child.path("requestKey").asText().equals(requestKey)) return child.path("result");
            int total=count; for(JsonNode child:children) total+=child.path("requestedCount").asInt();
            if(children.size()>=4 || total>100) throw ApiException.bad("Parent run is limited to four child runs and 100 total requested records");
            if(Instant.now().isAfter(deadline)) throw ApiException.bad("Parent execution deadline exceeded");
            Map<String,Object> created=requestRun(scope.path("flowId").asText(),new RunRequest(count,inputs,"child_"+parent.id+"_"+children.size()));
            String childId=(String)created.get("id"); Run child=rawRun(childId); ObjectNode childState=state(child);
            if(child.version!=scope.path("flowVersion").asInt() || !sha(childState.path("definition").toString()).equals(scope.path("definitionHash").asText())
                    || childState.path("entityId").asLong()!=scope.path("entityId").asLong()
                    || childState.path("entityVersion").asInt()!=scope.path("entityVersion").asInt()
                    || !childState.path("connectionFingerprint").equals(scope.path("connectionFingerprint")))
                throw ApiException.conflict("Child flow changed while preparing execution; no API call was sent");
            childState.put("parentRunId",parent.id).put("parentToolKey",tool.path("key").asText()).put("approvalMode","PARENT_SCOPE");
            childState.put("remainingMillis",Math.max(1,Duration.between(Instant.now(),deadline).toMillis()));
            childState.set("parentScope",scope.deepCopy());
            CapsuleCrypto.Encrypted encrypted=crypto.encrypt(childState.toString(),child.salt);
            // Parent approval covers only frozen, bounded read-only subflows. This path never accepts writes or nested agents.
            int changed=jdbc.update("UPDATE api_flow_run SET status='RUNNING',approved_by=(SELECT approved_by FROM api_flow_run WHERE id=?),approved_name=?,worker_id=?,lease_until=?,state_iv=?,state_cipher=? WHERE id=? AND status='PENDING_APPROVAL'",
                    parent.id,parent.approvedName,workerId,ts(Instant.now().plusSeconds(120)),encrypted.ivHex(),encrypted.cipherTextBase64(),childId);
            if(changed!=1) throw ApiException.conflict("Child request is not available for delegated execution");
            ObjectNode link=children.addObject().put("requestKey",requestKey).put("requestedCount",count).put("runId",childId);
            link.set("result",json.createObjectNode().put("runId",childId).put("flowId",child.flowId).put("entityId",scope.path("entityId").asLong())
                    .put("status","RUNNING").put("completedRecords",0).put("downloadPath","").put("needsReview",true));
            checkpoint(parent,state,state.path("rows").size());
            Runnable oldHeartbeat=childHeartbeat.get();
            childHeartbeat.set(()-> {
                if(Instant.now().isAfter(deadline) || jdbc.update("UPDATE api_flow_run SET lease_until=? WHERE id=? AND status='RUNNING' AND worker_id=?",ts(Instant.now().plusSeconds(120)),parent.id,workerId)!=1)
                    throw ApiException.conflict("Parent run no longer owns this execution");
            });
            try(FlowSessionCredentials noKeys=new FlowSessionCredentials(Map.of())) { execute(childId,noKeys); }
            finally { if(oldHeartbeat==null) childHeartbeat.remove(); else childHeartbeat.set(oldHeartbeat); }
            child=rawRun(childId);
            ObjectNode result=json.createObjectNode().put("runId",childId).put("flowId",child.flowId).put("entityId",scope.path("entityId").asLong())
                .put("status",child.status).put("completedRecords",child.completed).put("downloadPath",child.status.equals("COMPLETED")?"/api/api-flows/runs/"+childId+"/download?format=xlsx":"")
                .put("needsReview",!child.status.equals("COMPLETED"));
            link.set("result",result); audit.log(principal.username(),"API_FLOW_CHILD_RUN","Parent "+parent.id+" invoked read-only child "+childId);
            return result;
        });
    }
    private void beforeStep(Run r,ObjectNode state,FlowConnectionCatalog.Connection c,Instant deadline) {
        if(state.path("steps").size()>=2000) throw ApiException.bad("Run reached its 2000 recorded-step budget");
        if(Instant.now().isAfter(deadline)) throw ApiException.bad("Run exceeded the 10 minute execution budget");
        AccessPrincipal current=access.principal(r.owner); authorizeExecution(current,c,r.kind,state.path("definition")); verifyEntityAs(current,state);
        if(state.has("parentScope")) AccessContext.callAs(current,null,()-> { verifyNativeScope(state.path("parentScope"),current); return null; });
        if(state.hasNonNull("previousRunId") && !current.hasPermission("provision.read")) throw ApiException.forbidden("Conversation memory requires current run-read permission");
    }
    private void validateAiAvailability(JsonNode definition,boolean consent) {
        FlowGraphCompiler.Plan plan=FlowGraphCompiler.compile(definition);
        for(String key:plan.preparation()) {
            if(aiTasks==null) throw ApiException.bad("AI task execution is unavailable");
            aiTasks.validateAvailability(plan.step(key),consent);
        }
        for(JsonNode step:FlowAttachments.agents(definition)) {
            if(agents==null) throw ApiException.bad("Agent execution is unavailable");
            agents.validateAvailability(step,consent);
        }
    }
    private ObjectNode context(Run r,ObjectNode state,JsonNode record,int index,ObjectNode prepared) {
        ObjectNode out=json.createObjectNode(); out.set("input",state.path("inputs"));
        out.putObject("loop").put("iteration",1).put("feedback","");
        ObjectNode rec=record.isObject()?(ObjectNode)record.deepCopy():json.createObjectNode();
        if(r.kind.equals("GENERATE")) {rec.put("index",index+1); rec.put("key",r.id+"-"+(index+1));}
        out.set("record",rec);
        out.putObject("run").put("id",r.id).put("startedAt",r.created.toString()); out.set("steps",prepared.deepCopy()); ObjectNode generated=out.putObject("generated");
        state.path("definition").path("generators").fields().forEachRemaining(e -> {
            JsonNode g=e.getValue(); generated.put(e.getKey(),Generators.of(g.path("function").asText(),g.path("param1").asText(null),g.path("param2").asText(null))
                    .apply((long)index+1,new Random(Objects.hash(r.id,index,e.getKey()))));
        }); return out;
    }
    private void checkpoint(Run r,ObjectNode state,int count) {
        Runnable heartbeat=childHeartbeat.get(); if(heartbeat!=null) heartbeat.run();
        if(state.hasNonNull("activeSegmentDeadline")) state.put("remainingMillis",Math.max(0,Duration.between(Instant.now(),Instant.parse(state.path("activeSegmentDeadline").asText())).toMillis()));
        String clear=state.toString(); if(clear.length()>8_000_000) throw ApiException.bad("Run evidence exceeds the 8 MB safety budget");
        CapsuleCrypto.Encrypted encrypted=crypto.encrypt(clear,r.salt);
        if(jdbc.update("UPDATE api_flow_run SET state_cipher=?,state_iv=?,completed_records=?,lease_until=?,updated_at=? WHERE id=? AND status='RUNNING' AND worker_id=?",
                encrypted.cipherTextBase64(),encrypted.ivHex(),count,ts(Instant.now().plusSeconds(120)),ts(Instant.now()),r.id,workerId)!=1)
            throw ApiException.conflict("Run ownership was lost; further API calls are blocked");
        if (diagnostics != null) {
            JsonNode steps = state.path("steps");
            JsonNode last = steps.isEmpty() ? json.createObjectNode() : steps.get(steps.size()-1);
            String signature = steps.size() + ":" + last.path("status").asText();
            Map<String,Object> detail = new LinkedHashMap<>();
            detail.put("nodeId", last.path("stepKey").asText());
            detail.put("phase", last.path("type").asText());
            detail.put("nodeStatus", last.path("status").asText());
            detail.put("rowsProcessed", count);
            detail.put("eventCount", steps.size());
            detail.put("attempt", last.path("attempt").asInt());
            detail.put("elapsedMs", last.path("durationMs").asLong());
            String module = r.kind.equals("AGENT") ? "AGENT" : "API_FLOW";
            if (!signature.equals(state.path("diagnosticCursor").asText())) {
                diagnostics.emit(module, r.id, r.owner, "NODE_ACTIVITY", last.path("status").asText().equals("FAILED") ? "ERROR" : "INFO", "RUNNING", detail, null);
                state.put("diagnosticCursor", signature);
            }
            diagnostics.emit(module, r.id, r.owner, "CHECKPOINT", "DEBUG", "RUNNING", detail, null);
            diagnostics.emit(module, r.id, r.owner, "CHECKPOINT_TRACE", "TRACE", "RUNNING", detail, null);
        }
    }
    private void finish(Run r,ObjectNode state,String status,String message) {
        CapsuleCrypto.Encrypted encrypted=crypto.encrypt(state.toString(),r.salt);
        int changed=jdbc.update("UPDATE api_flow_run SET state_cipher=?,state_iv=?,completed_records=?,status=?,message=?,finished_at=?,updated_at=?,lease_until=NULL WHERE id=? AND status='RUNNING' AND worker_id=?",
                encrypted.cipherTextBase64(),encrypted.ivHex(),state.path("rows").size(),status,bounded(message,1000),ts(Instant.now()),ts(Instant.now()),r.id,workerId);
        if(changed==1) audit.log("api-flow-worker","API_FLOW_RUN_"+status,"API flow run " + r.id + ": " + status);
        if(changed==1 && diagnostics!=null) diagnostics.emit(r.kind.equals("AGENT")?"AGENT":"API_FLOW", r.id, r.owner,
                "RUN_FINISHED", status.equals("FAILED")||status.equals("UNKNOWN_OUTCOME")?"ERROR":"INFO", status,
                Map.of("rowsProcessed", state.path("rows").size(), "plannedRows", r.count), null);
    }
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void recoverExpiredLeases() {
        for(Run run:jdbc.query("SELECT * FROM api_flow_run WHERE status='RUNNING' AND lease_until<?",this::run,ts(Instant.now()))) {
            boolean safe=false;
            try { safe=state(run).path("cursor").path("phase").asText().equals("READY"); } catch(RuntimeException ignored) { /* Missing or unreadable state cannot authorize replay. */ }
            jdbc.update("UPDATE api_flow_run SET status=?,message=?,finished_at=?,updated_at=? WHERE id=? AND status='RUNNING' AND lease_until<? AND state_cipher=?",
                    safe?"RECOVERY_REQUIRED":"UNKNOWN_OUTCOME",safe?"Worker stopped at a durable boundary. Prepare continuation to resume the saved next node.":"Worker lease expired with no safe boundary. Reconcile application effects; automatic replay is disabled.",ts(Instant.now()),ts(Instant.now()),run.id,ts(Instant.now()),run.cipher);
        }
        // Run metadata remains for audit; expired encrypted inputs/responses are removed in place.
        jdbc.update("UPDATE api_flow_run SET state_cipher='',state_iv='' WHERE expires_at<? AND status<>'RUNNING' AND state_cipher<>''",ts(Instant.now()));
    }
    private void verifyFrozen(String kind,ObjectNode state,FlowConnectionCatalog.Connection c) {
        if(!fingerprint(c).equals(state.path("connectionFingerprint").asText())) throw ApiException.conflict("Connection configuration changed after approval; create a new run");
        ObjectNode toolFingerprints=toolConnectionFingerprints(state.path("definition"));
        if(!toolFingerprints.isEmpty() && !toolFingerprints.equals(state.path("toolConnectionFingerprints"))) throw ApiException.conflict("Tool connection configuration changed after approval; create a new run");
        validator.validate(kind,state.path("definition"));
    }
    private ObjectNode toolConnectionFingerprints(JsonNode definition) {
        ObjectNode result=json.createObjectNode();
        for(JsonNode agent:FlowAttachments.agents(definition)) for(JsonNode tool:agent.path("tools"))
            if(!tool.path("type").asText().equals("AGENT") && tool.hasNonNull("connectionId")) {
                var target=connections.require(tool.path("connectionId").asText()); result.put(target.id(),fingerprint(target));
            }
        return result;
    }
    private void verifyEntityAs(AccessPrincipal p,ObjectNode state) {
        if(state.path("entityId").isNull()||state.path("entityId").isMissingNode()) return;
        AccessContext.callAs(p,null,() -> {
            var entity=architectures.getWorkspace(state.path("entityId").asLong());
            if(!Objects.equals(entity.publishedVersionNo(),state.path("entityVersion").asInt())) throw ApiException.conflict("Linked Entity Architecture changed after approval");
            return null;
        });
    }
    private void authorizeExecution(AccessPrincipal p,FlowConnectionCatalog.Connection c,String kind,JsonNode definition) {
        if(p==null||!p.hasPermission("provision.run")) throw ApiException.forbidden("Provision run permission is required");
        if(kind.equals("GENERATE")&&!p.hasPermission("synthetic.run")) throw ApiException.forbidden("Generation permission is required");
        if(FlowDefinitionValidator.hasWrites(definition)&&!p.hasPermission("synthetic.run")) throw ApiException.forbidden("Application write permission is required");
        if(c!=null&&!c.demo()&&!p.isAdmin()) throw ApiException.forbidden("External API execution is administrator-only in this first milestone");
        var toolIds=toolConnectionFingerprints(definition).fieldNames();
        while(toolIds.hasNext()) if(!connections.require(toolIds.next()).demo()&&!p.isAdmin()) throw ApiException.forbidden("External tool execution is administrator-only");
    }
    private Map<String,Object> runView(Run r,boolean detail) {
        AccessPrincipal caller=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authenticated caller required"));
        boolean dataAllowed=caller.hasPermission("provision.read");
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("id",r.id);out.put("flowId",r.flowId);out.put("flowName",r.flowName);out.put("flowVersion",r.version);out.put("kind",r.kind);
        out.put("status",r.status);out.put("count",r.count);out.put("completedRecords",r.completed);out.put("approvedBy",r.approvedName);
        out.put("adminDirectRun",adminDirectRun(caller,r.kind));
        out.put("message",r.message);out.put("createdAt",r.created);out.put("finishedAt",r.finished);out.put("expiresAt",r.expires);
        boolean expired=r.expires.isBefore(Instant.now())||r.cipher.isEmpty(); out.put("outputAvailable",r.status.equals("COMPLETED")&&!expired&&dataAllowed);
        if(!expired) { ObjectNode state=state(r);out.put("inputs",dataAllowed||caller.hasPermission("provision.approve")?state.path("inputs"):Map.of());out.put("demo",state.path("demo").asBoolean());
            if(dataAllowed) {
                out.put("parentRunId",state.path("parentRunId").asText(null));
                if(detail) { out.put("childRuns",state.path("childRuns").isArray()?state.path("childRuns"):List.of()); out.put("nativeFlowScopes",state.path("nativeFlowScopes")); }
            }
            out.put("hostedAiConsent",state.path("hostedAiConsent").asBoolean(false));
            out.put("approvalMode",state.path("approvalMode").asText("REQUIRED"));
            if(detail){out.put("steps",dataAllowed?state.path("steps"):List.of());out.put("rows",dataAllowed&&r.status.equals("COMPLETED")?state.path("rows"):List.of());
                if(dataAllowed&&r.status.equals("NEEDS_REVIEW")&&state.has("interrupt")) out.put("interrupt",state.path("interrupt"));
                out.put("resumeReady",r.status.equals("APPROVED")&&state.has("cursor")&&state.path("cursor").path("phase").asText().equals("READY"));
                out.put("canResume",r.status.equals("RECOVERY_REQUIRED")&&state.path("cursor").path("phase").asText().equals("READY"));
                if(dataAllowed||caller.hasPermission("provision.approve"))out.put("definition",state.path("definition"));} }
        else {out.put("inputs",Map.of());out.put("steps",List.of());out.put("rows",List.of());}
        return out;
    }
    private Map<String,Object> view(Flow f,AccessPrincipal p) {
        Map<String,Object> out=new LinkedHashMap<>();out.put("id",f.id);out.put("name",f.name);out.put("description",f.description);out.put("kind",f.kind);
        out.put("entityId",f.entityId);out.put("version",f.version);out.put("publishedVersion",f.published);out.put("status",f.status);
        out.put("adminDirectRun",adminDirectRun(p,f.kind));
        out.put("definition",f.definition);out.put("createdAt",f.created);out.put("updatedAt",f.updated);out.put("editable",p.isAdmin()||p.userId()==f.owner);return out;
    }
    private Flow visibleFlow(String id,AccessPrincipal p) { Flow f=rawFlow(id);if(!visible(p,f.owner,f.group))throw ApiException.notFound("Flow not found");return f; }
    private Run visibleRun(String id,AccessPrincipal p) { Run r=rawRun(id);if(!visible(p,r.owner,r.group))throw ApiException.notFound("Run not found");return r; }
    private Flow rawFlow(String id) { return jdbc.query("SELECT * FROM api_flow_definition WHERE id=?",this::flow,id).stream().findFirst().orElseThrow(()->ApiException.notFound("Flow not found")); }
    private Run rawRun(String id) { return jdbc.query("SELECT * FROM api_flow_run WHERE id=?",this::run,id).stream().findFirst().orElseThrow(()->ApiException.notFound("Run not found")); }
    private Flow flow(ResultSet rs,int n)throws SQLException { return new Flow(rs.getString("id"),rs.getString("name"),rs.getString("description"),rs.getString("kind"),number(rs,"entity_id"),rs.getLong("owner_user_id"),number(rs,"owner_group_id"),rs.getInt("version_no"),(Integer)rs.getObject("published_version"),rs.getString("status"),parse(rs.getString("definition_json")),instant(rs,"created_at"),instant(rs,"updated_at")); }
    private Run run(ResultSet rs,int n)throws SQLException {return new Run(rs.getString("id"),rs.getString("flow_id"),rs.getString("flow_name"),rs.getInt("flow_version"),rs.getString("kind"),rs.getLong("owner_user_id"),number(rs,"owner_group_id"),rs.getString("request_hash"),rs.getString("status"),rs.getInt("record_count"),rs.getInt("completed_records"),rs.getString("approved_name"),rs.getString("message"),rs.getString("key_salt"),rs.getString("state_iv"),rs.getString("state_cipher"),instant(rs,"created_at"),instant(rs,"finished_at"),instant(rs,"expires_at"));}
    private ObjectNode state(Run r) { if(r.cipher.isEmpty())throw ApiException.bad("Run evidence expired");return (ObjectNode)parse(crypto.decrypt(r.cipher,r.iv,r.salt)); }
    private JsonNode parse(String text) {try{return json.readTree(text);}catch(Exception ex){throw ApiException.bad("Stored API flow JSON is invalid");}}
    private static AccessPrincipal require(String permission) {AccessPrincipal p=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authenticated caller required"));if(!p.hasPermission(permission))throw ApiException.forbidden("Permission required: "+permission);return p;}
    private static boolean visible(AccessPrincipal p,long owner,Long group){return p.isAdmin()||p.userId()==owner||(group!=null&&p.groupIds().contains(group));}
    private boolean adminDirectRun(AccessPrincipal p,String kind){return !agentAdminApprovalRequired&&p.isAdmin()&&kind.equals("AGENT");}
    private static Long firstGroup(AccessPrincipal p){return p.groupIds().stream().sorted().findFirst().orElse(null);}
    private static Long number(ResultSet rs,String key)throws SQLException{Object o=rs.getObject(key);return o==null?null:((Number)o).longValue();}
    private static Timestamp ts(Instant i){return Timestamp.from(i);}
    private static Instant instant(ResultSet rs,String key)throws SQLException{Timestamp t=rs.getTimestamp(key);return t==null?null:t.toInstant();}
    private static String bounded(String s,int n){return s==null?"":s.substring(0,Math.min(n,s.length()));}
    private FlowConnectionCatalog.Connection connection(JsonNode definition) {
        String id=definition.path("connectionId").asText();
        return id.isBlank()&&!FlowDefinitionValidator.requiresConnection(definition)?null:connections.require(id);
    }
    private static String fingerprint(FlowConnectionCatalog.Connection c){return c==null?"NO_CONNECTION":sha(c.id()+"|"+c.baseUrl()+"|"+c.credentialRef()+"|"+c.allowPrivate()+"|"+c.demo());}
    private static String sha(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception ex){throw new IllegalStateException(ex);}}
    @PreDestroy public void close(){workers.shutdownNow();}
}
