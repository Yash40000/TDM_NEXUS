package io.forgetdm.apiflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.businessentity.BusinessEntityService;
import io.forgetdm.businessentity.EntityParameterIndexService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.environment.EnvironmentService;
import io.forgetdm.environment.EnvironmentService.Route;
import io.forgetdm.environment.EnvironmentService.SaveRequest;
import io.forgetdm.security.AccessContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Opt-in, fictional QA environment and reviewed near-match application adjustment. */
@Service
public class ArchitectureFindFillDemoInstaller {
    private final ArchitectureFlowDemoInstaller architectureInstaller;
    private final ArchitectureDemoBank bank;
    private final DataSourceService sources;
    private final EnvironmentService environments;
    private final BusinessEntityService entities;
    private final EntityParameterIndexService parameters;
    private final FlowStudioService flows;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ArchitectureFindFillDemoInstaller(ArchitectureFlowDemoInstaller architectureInstaller,
            ArchitectureDemoBank bank, DataSourceService sources, EnvironmentService environments,
            BusinessEntityService entities, EntityParameterIndexService parameters,
            FlowStudioService flows, JdbcTemplate jdbc, ObjectMapper json) {
        this.architectureInstaller = architectureInstaller;
        this.bank = bank;
        this.sources = sources;
        this.environments = environments;
        this.entities = entities;
        this.parameters = parameters;
        this.flows = flows;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public synchronized Map<String, Object> install() {
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!actor.isAdmin() || !actor.hasPermission("datascope.manage"))
            throw ApiException.forbidden("Administrator design permission is required for the fictional QA demo");
        Map<String, Object> base = architectureInstaller.install();
        long entityId = ((Number) base.get("entityId")).longValue();
        if (parameters.fields(entityId).isEmpty()) {
            var card = entities.getDetail(entityId).members().stream()
                    .filter(member -> "api_flow_demo_card".equalsIgnoreCase(member.getTableName()))
                    .findFirst().orElseThrow(() -> ApiException.conflict("Demo card member is missing"));
            parameters.configure(entityId, List.of(new EntityParameterIndexService.Field(
                    card.getId(), "status", "Card status", true)));
        }
        Long statusMemberId = parameters.fields(entityId).stream()
                .filter(field -> "status".equalsIgnoreCase(field.column()))
                .findFirst().map(EntityParameterIndexService.Field::memberId)
                .orElseThrow(() -> ApiException.conflict(
                        "Review the fictional card status as a non-PII search field before using this demo"));
        String suffix = " - demo " + actor.userId();
        String targetName = "Architecture API bank QA" + suffix;
        DataSourceEntity target = sources.list().stream().filter(ds -> targetName.equals(ds.getName()))
                .findFirst().orElse(null);
        if (target == null) {
            target = new DataSourceEntity();
            target.setName(targetName);
            target.setKind("H2");
            target.setJdbcUrl(bank.jdbcUrl());
            target.setUsername(ArchitectureDemoBank.READER);
            target.setPassword(ArchitectureDemoBank.READER_PASSWORD);
            target.setRole("TARGET");
            target.setEnvironment("QA");
            target.setTags("fictional,find-fill,qa,v1");
            target.setVisibility("PRIVATE");
            target = sources.create(target);
        } else if (!bank.jdbcUrl().equals(target.getJdbcUrl())
                || !ArchitectureDemoBank.READER.equals(target.getUsername())
                || !List.of("TARGET", "BOTH").contains(target.getRole())) {
            throw ApiException.conflict("The fictional QA connection was changed. It was not overwritten.");
        }

        String writerName = "Architecture API bank QA generation" + suffix;
        DataSourceEntity writer = sources.list().stream().filter(ds -> writerName.equals(ds.getName()))
                .findFirst().orElse(null);
        if (writer == null) {
            writer = new DataSourceEntity();
            writer.setName(writerName);
            writer.setKind("H2");
            writer.setJdbcUrl(bank.jdbcUrl());
            writer.setUsername(ArchitectureDemoBank.WRITER);
            writer.setPassword(ArchitectureDemoBank.WRITER_PASSWORD);
            writer.setRole("TARGET");
            writer.setEnvironment("QA");
            writer.setTags("fictional,find-fill,qa,generation,v1");
            writer.setVisibility("PRIVATE");
            writer = sources.create(writer);
        } else if (!bank.jdbcUrl().equals(writer.getJdbcUrl())
                || !ArchitectureDemoBank.WRITER.equals(writer.getUsername())
                || !List.of("TARGET", "BOTH").contains(writer.getRole())) {
            throw ApiException.conflict("The fictional QA generation connection was changed. It was not overwritten.");
        }

        String environmentName = "Architecture API bank QA" + suffix;
        final Long targetId = target.getId();
        final Long writerId = writer.getId();
        var environment = environments.list().stream().filter(item -> environmentName.equals(item.name()))
                .findFirst().orElse(null);
        if (environment == null) {
            environment = environments.save(null, new SaveRequest(environmentName,
                    "Fictional QA records for architecture Find & fill and approved API adjustment.",
                    100, 7, null, true, null, List.of(),
                    List.of(new Route("demo-bank", writerId, "public"))));
        } else {
            boolean original = environment.connections().size() == 1
                    && environment.connections().stream().anyMatch(route ->
                    "demo-bank".equals(route.applicationKey())
                            && Objects.equals(route.dataSourceId(), targetId)
                            && "public".equalsIgnoreCase(route.schemaName()));
            boolean upgraded = environment.connections().stream().anyMatch(route ->
                    "demo-bank".equals(route.applicationKey())
                            && Objects.equals(route.dataSourceId(), writerId)
                            && "public".equalsIgnoreCase(route.schemaName()));
            if (original) {
                environment = environments.save(environment.id(), new SaveRequest(environment.name(),
                        environment.description(), environment.maxEntitiesPerTask(),
                        environment.maxReservationDays(), environment.defaultPolicyId(),
                        environment.active(), environment.revision(), environment.members(),
                        List.of(new Route("demo-bank", writerId, "public"))));
            } else if (!upgraded) {
                throw ApiException.conflict("The fictional QA environment route was changed. It was not overwritten.");
            }
        }

        String flowName = "Architecture API demo - adjust connected QA card" + suffix;
        var ids = jdbc.query("SELECT id FROM api_flow_definition WHERE owner_user_id=? AND name=? ORDER BY created_at",
                (rs, n) -> rs.getString(1), actor.userId(), flowName);
        Map<String, Object> flow;
        if (!ids.isEmpty()) flow = flows.get(ids.get(0));
        else {
            ObjectNode definition = definition();
            flow = flows.save(new FlowStudioService.SaveRequest(null, null, flowName,
                    "A selected, unreserved fictional QA customer and environment are bound to one "
                            + "idempotent card-status adjustment. Review and approve its frozen run before launch.",
                    "GENERATE", entityId, definition));
            flow = flows.publish((String) flow.get("id"), ((Number) flow.get("version")).intValue());
        }
        return Map.of("entityId", entityId, "environmentId", environment.id(),
                "statusFieldMemberId", statusMemberId,
                "suggestedCount", Math.min(100, bank.activeCardCount() + 1),
                "targetDataSourceId", writer.getId(), "adjustmentFlow", flow,
                "fixtureOnly", true);
    }

    ObjectNode definition() {
        ObjectNode flow = json.createObjectNode();
        flow.put("connectionId", ArchitectureDemoBank.CONNECTION_ID);
        flow.put("maxRecords", 1);
        flow.putObject("inputs").put("environmentId", 1).put("id", "DEMO-CUS-SEED-001")
                .put("cardId", "DEMO-CARD-SEED-001").put("status", "ACTIVE");
        flow.putObject("candidateBindings").putObject("cardId")
                .put("applicationId", "demo-bank")
                .put("table", "api_flow_demo_card")
                .put("column", "id");
        flow.putObject("generators");
        var steps = flow.putArray("steps");
        var adjust = steps.addObject().put("key", "adjust").put("label", "Adjust selected QA card")
                .put("method", "PUT")
                .put("path", "/environments/{{input.environmentId}}/customers/{{input.id}}/cards/{{input.cardId}}")
                .put("expectedStatus", 200);
        adjust.putObject("query");
        adjust.putObject("body").put("status", "{{input.status}}");
        adjust.putArray("assertions").addObject().put("path", "status").put("equals", "{{input.status}}");
        var verify = steps.addObject().put("key", "verify").put("label", "Read card back")
                .put("method", "GET").put("path", "/cards/{{input.cardId}}")
                .put("expectedStatus", 200);
        verify.putObject("query");
        verify.putNull("body");
        verify.putArray("assertions").addObject().put("path", "status").put("equals", "{{input.status}}");
        flow.putObject("output").put("customerId", "{{steps.verify.customerId}}")
                .put("cardId", "{{steps.verify.id}}")
                .put("status", "{{steps.verify.status}}")
                .put("environmentId", "{{input.environmentId}}");
        ObjectNode graph = flow.putObject("graph");
        graph.put("version", 1);
        var positions = graph.putObject("positions");
        positions.putObject("start").put("x", 0).put("y", 140);
        positions.putObject("adjust").put("x", 280).put("y", 140);
        positions.putObject("verify").put("x", 560).put("y", 140);
        positions.putObject("output").put("x", 840).put("y", 140);
        var edges = graph.putArray("edges");
        edges.addObject().put("source", "start").put("target", "adjust").put("port", "next");
        edges.addObject().put("source", "adjust").put("target", "verify").put("port", "next");
        edges.addObject().put("source", "verify").put("target", "output").put("port", "next");
        return flow;
    }
}
