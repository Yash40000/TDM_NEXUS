package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.businessentity.EntityArchitectureService.*;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import jakarta.transaction.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Explicit portable setup. Existing user-edited definitions are never overwritten. */
@Service
public class ArchitectureFlowDemoInstaller {
    private final ArchitectureDemoBank bank;
    private final DataSourceService sources;
    private final EntityArchitectureService architectures;
    private final FlowStudioService flows;
    private final FlowDemoInstaller templates;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public ArchitectureFlowDemoInstaller(ArchitectureDemoBank bank, DataSourceService sources,
            EntityArchitectureService architectures, FlowStudioService flows, FlowDemoInstaller templates,
            JdbcTemplate jdbc, ObjectMapper json) {
        this.bank=bank; this.sources=sources; this.architectures=architectures; this.flows=flows;
        this.templates=templates; this.jdbc=jdbc; this.json=json;
    }

    @Transactional
    public synchronized Map<String,Object> install() {
        var user=AccessContext.current().orElseThrow(()->ApiException.forbidden("Authentication required"));
        if (!user.isAdmin() || !user.hasPermission("datascope.manage"))
            throw ApiException.forbidden("Administrator design permission is required to install demo infrastructure");
        bank.requireEnabled();
        // Names are per installer account; numeric IDs are resolved on this installation, never shipped.
        String suffix=" - demo " + user.userId();
        String sourceName="Architecture API bank"+suffix;
        DataSourceEntity source=sources.list().stream().filter(s->sourceName.equals(s.getName())).findFirst().orElse(null);
        if (source==null) {
            source=new DataSourceEntity(); source.setName(sourceName); source.setKind("H2");
            source.setJdbcUrl(bank.jdbcUrl()); source.setUsername(ArchitectureDemoBank.READER);
            source.setPassword(ArchitectureDemoBank.READER_PASSWORD); source.setRole("SOURCE");
            source.setEnvironment("DEV"); source.setTags("fictional,architecture-api-demo,v1"); source.setVisibility("PRIVATE");
            source=sources.create(source);
        } else if (!bank.jdbcUrl().equals(source.getJdbcUrl()) || !ArchitectureDemoBank.READER.equals(source.getUsername())) {
            throw ApiException.conflict("The demo connection was changed or moved. Restore its isolated database path or rename it before reinstalling; no connection was overwritten.");
        }
        String entityName="API Banking - Customer Account Card"+suffix;
        var existing=architectures.listArchitectures().stream().filter(a->entityName.equals(a.name())).findFirst();
        WorkspaceResponse entity;
        if (existing.isPresent()) entity=architectures.getWorkspace(existing.get().entityId());
        else {
            entity=architectures.createDraft(workspace(source,entityName));
            entity=architectures.publish(entity.entityId(),new PublishRequest("PRIVATE"));
        }
        if (entity.publishedVersionNo()==null) throw ApiException.conflict("Publish the existing demo architecture before installing linked flows. Its draft was preserved.");
        List<Map<String,Object>> result=new ArrayList<>();
        List<String> runEligible=new ArrayList<>();
        for (String kind:List.of("GENERATE","MINE")) {
            String name=(kind.equals("GENERATE")?"Architecture API demo - onboard linked banking customers":"Architecture API demo - find 50 failed cards")+suffix;
            ObjectNode definition=templates.definition(kind);
            definition.put("connectionId",ArchitectureDemoBank.CONNECTION_ID);
            // A fixed fixture boundary makes the saved mine demo repeatable months after installation.
            // Real last-seven-days scenarios override 'since' at run time.
            if (kind.equals("MINE")) ((ObjectNode)definition.path("inputs")).put("since","2020-01-01T00:00:00Z");
            addGraph(definition);
            var ids=jdbc.query("SELECT id FROM api_flow_definition WHERE owner_user_id=? AND name=? ORDER BY created_at",
                    (rs,n)->rs.getString(1),user.userId(),name);
            if (!ids.isEmpty()) {
                var saved=flows.get(ids.get(0)); result.add(saved);
                if (Objects.equals(saved.get("entityId"),entity.entityId()) && kind.equals(saved.get("kind"))
                        && definition.equals(saved.get("definition"))) runEligible.add(ids.get(0));
                continue;
            }
            var saved=flows.save(new FlowStudioService.SaveRequest(null,null,name,
                    "Portable fictional bank. The linked architecture describes the SAME tables served by this API. "
                    +"Follow returned customer/account/card IDs, verify response relationships, and download CSV, JSON or XLSX. "
                    +"Architecture linking supplies governed context; HTTP steps perform the actual reads/writes.",kind,entity.entityId(),definition));
            result.add(flows.publish((String)saved.get("id"),((Number)saved.get("version")).intValue()));
            runEligible.add((String)saved.get("id"));
        }
        return Map.of("entityId",entity.entityId(),"entityName",entity.name(),"dataSourceId",source.getId(),
                "flows",result,"schema","public","fixtureOnly",true,"runEligibleFlowIds",runEligible);
    }

    @Transactional
    public synchronized Map<String,Object> installAgentDemo() {
        Map<String,Object> base=install();
        long entityId=((Number)base.get("entityId")).longValue();
        var user=AccessContext.current().orElseThrow(); String suffix=" - demo "+user.userId();
        @SuppressWarnings("unchecked") List<Map<String,Object>> installed=(List<Map<String,Object>>)base.get("flows");
        String mineId=(String)installed.stream().filter(f->"MINE".equals(f.get("kind"))).findFirst().orElseThrow().get("id");
        String activeName="Architecture API demo - find active cards"+suffix;
        ObjectNode active=templates.definition("MINE"); active.put("connectionId",ArchitectureDemoBank.CONNECTION_ID);
        ((ObjectNode)active.path("inputs")).put("status","ACTIVE").put("since","2020-01-01T00:00:00Z");
        ((ObjectNode)active.path("steps").get(0)).put("label","Find distinct active cards with cursor pagination"); addGraph(active);
        var activeFlow=installNamed(activeName,"Read-only active-card extract from the fictional demo architecture.","MINE",entityId,active);
        List<String> childIds=List.of(mineId,(String)activeFlow.get("id"));
        ObjectNode agent=agentDefinition(childIds);
        var parent=installNamed("Architecture agent demo - discover and run saved extracts"+suffix,
                "Discover an authorized Entity Architecture, select saved read-only API flows, apply count/status/date inputs, and retain child runs with downloadable spreadsheets. No record payloads are sent to the model.","AGENT",null,agent);
        return Map.of("agentFlow",parent,"flows",List.of(flows.get(mineId),activeFlow),"entityId",entityId,"fixtureOnly",true);
    }
    private Map<String,Object> installNamed(String name,String description,String kind,Long entityId,ObjectNode definition) {
        var user=AccessContext.current().orElseThrow();
        var ids=jdbc.query("SELECT id FROM api_flow_definition WHERE owner_user_id=? AND name=? ORDER BY created_at",(rs,n)->rs.getString(1),user.userId(),name);
        if(!ids.isEmpty()) return flows.get(ids.get(0));
        var saved=flows.save(new FlowStudioService.SaveRequest(null,null,name,description,kind,entityId,definition));
        return flows.publish((String)saved.get("id"),((Number)saved.get("version")).intValue());
    }
    ObjectNode agentDefinition(List<String> flowIds) {
        ObjectNode definition=json.createObjectNode().put("maxRecords",1);
        definition.putObject("inputs").put("request","Find 50 FAILED cards and 5 ACTIVE cards created since 2020-01-01T00:00:00Z. Use the matching saved architecture flows and provide a spreadsheet for each extract.");
        definition.putObject("generators");
        var steps=definition.putArray("steps");
        steps.addObject().put("key","clock").put("label","Run time context").put("type","MAP").putObject("values").put("referenceTime","{{run.startedAt}}");
        ObjectNode agent=steps.addObject().put("key","coordinator").put("label","Discover architecture and fulfill request").put("type","AI_AGENT")
            .put("providerId","groq").put("model","openai/gpt-oss-20b").put("maxIterations",8).put("allowWrites",false)
            .put("prompt","Understand the user's data requirement. First call find_architecture to discover permitted architecture-linked saved flows. Compare flow names and input contracts. Do not guess IDs. For each distinct requested case choose its matching flow and exact returned entityId, then call run_saved_flow with the requested count and inputsJson containing only declared inputs (status and since). Use ISO-8601 UTC dates; if the user says last N days compute from referenceTime in your input. Never broaden criteria, increase counts, substitute generated rows or ignore a shortfall. Ask for human review if ambiguous or unsupported. Never say data is ready unless child status is COMPLETED. Return a concise answer listing child run references and counts; downloads are available in Child extracts. Do not call the same case twice. The fixed 2020 boundary in the default request is intentional for this fictional portable fixture.");
        agent.putObject("input").put("request","{{input.request}}").put("referenceTime","{{steps.clock.referenceTime}}");
        agent.putObject("responseFields").put("answer","string").put("needsReview","boolean"); agent.putArray("tools");
        var resources=definition.putArray("resources");
        resources.addObject().put("key","groq_model").put("label","Groq chat model").put("kind","MODEL").putObject("config").put("providerId","groq").put("model","openai/gpt-oss-20b");
        for(String kind:List.of("ARCHITECTURE_TOOL","SAVED_FLOW_TOOL")) {
            ObjectNode resource=resources.addObject().put("key",kind.equals("ARCHITECTURE_TOOL")?"find_architecture":"run_saved_flow")
                .put("label",kind.equals("ARCHITECTURE_TOOL")?"Find Entity Architecture":"Run Saved Flow").put("kind",kind);
            ObjectNode config=resource.putObject("config").put("maxRecords",100).put("description",kind.equals("ARCHITECTURE_TOOL")
                ?"Find authorized published architectures and their matching saved mining flows for the requirement. Returns metadata only, not row values."
                :"Run a discovered read-only flow. Use its exact flowId/entityId, requested count and JSON text with declared inputs. Returns verified count and child download reference, never raw records.");
            config.set("flowIds",json.valueToTree(flowIds));
        }
        var attachments=definition.putArray("attachments");
        for(String key:List.of("groq_model","find_architecture","run_saved_flow")) attachments.addObject().put("source",key).put("target","coordinator").put("port",key.equals("groq_model")?"model":"tool");
        definition.putObject("output").put("answer","{{steps.coordinator.answer}}").put("needsReview","{{steps.coordinator.needsReview}}"); addGraph(definition);
        ObjectNode positions=(ObjectNode)definition.path("graph").path("positions");
        positions.putObject("groq_model").put("x",40).put("y",380);
        positions.putObject("find_architecture").put("x",280).put("y",380);
        positions.putObject("run_saved_flow").put("x",550).put("y",380);
        return definition;
    }
    WorkspaceRequest workspace(DataSourceEntity source,String name) {
        String slice="demo-bank";
        var tables=List.of("api_flow_demo_customer","api_flow_demo_account","api_flow_demo_card");
        var relationships=List.of(
                relation("customer-accounts",tables.get(0),"id",tables.get(1),"customer_id"),
                relation("customer-cards",tables.get(0),"id",tables.get(2),"customer_id"),
                relation("account-cards",tables.get(1),"id",tables.get(2),"account_id"));
        ObjectNode layout=json.createObjectNode(); layout.putObject("nodes"); layout.putObject("groups");
        return new WorkspaceRequest(name,"Fictional customer -> account -> card lifecycle, shared with the isolated HTTP demo service.",
                "Banking",new RootAnchor(slice,tables.get(0),"id"),
                List.of(new ApplicationSlice(slice,"Demo Banking API",source.getId(),source.getName(),"public",tables)),
                relationships,List.of(),List.of(),layout,List.of(),"PASSTHROUGH","Installed portable architecture/API demo v1");
    }
    private Relationship relation(String id,String parent,String parentColumn,String child,String childColumn) {
        return new Relationship(id,"demo-bank",parent,parentColumn,"demo-bank",child,childColumn,
                "PARENT_CHILD","DB_CATALOG","DB",true,true,true);
    }
    private void addGraph(ObjectNode definition) {
        ObjectNode graph=definition.putObject("graph"); graph.put("version",1);
        var positions=graph.putObject("positions"); var edges=graph.putArray("edges");
        String previous="start"; int index=0;
        positions.putObject(previous).put("x",0).put("y",140);
        for (var step:definition.path("steps")) {
            String key=step.path("key").asText();
            edges.addObject().put("source",previous).put("target",key).put("port","next");
            positions.putObject(key).put("x",++index*280).put("y",140); previous=key;
        }
        edges.addObject().put("source",previous).put("target","output").put("port","next");
        positions.putObject("output").put("x",++index*280).put("y",140);
    }
}
