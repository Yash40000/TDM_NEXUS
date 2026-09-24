package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import org.springframework.stereotype.Service;
import java.util.*;

/** Explicitly opted-in, scoped metadata discovery. Never samples business rows. */
@Service
public class ScenarioDataDiscovery {
    public record Scope(Long dataSourceId, String schema, List<String> tables) {}
    public record Request(boolean enabled, List<Scope> sources) {}
    private final DataSourceService sources;
    private final ObjectMapper json;
    public ScenarioDataDiscovery(DataSourceService sources, ObjectMapper json) { this.sources = sources; this.json = json; }

    public ObjectNode discover(Request request) {
        ObjectNode evidence = json.createObjectNode().put("enabled", request != null && request.enabled());
        var tables = evidence.putArray("tables");
        if (request == null || !request.enabled()) {
            if (request != null && request.sources() != null && !request.sources().isEmpty()) throw ApiException.bad("Discovery is disabled: remove sources or explicitly enable discovery");
            return evidence;
        }
        var caller = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!caller.hasPermission("datasource.read")) throw ApiException.forbidden("Architecture discovery requires datasource.read");
        if (request.sources() == null || request.sources().isEmpty() || request.sources().size() > 3) throw ApiException.bad("Choose 1 to 3 database/schema scopes for discovery");
        Set<String> seen = new HashSet<>(); int columns = 0;
        for (Scope scope : request.sources()) {
            if (scope == null || scope.dataSourceId() == null || scope.schema() == null || scope.schema().isBlank() || scope.schema().length() > 128)
                throw ApiException.bad("Each discovery scope needs an authorized data source and explicit schema");
            sources.getSourceCapable(scope.dataSourceId()); // Object ownership + source capability; never use client credentials.
            var candidates = sources.tables(scope.dataSourceId(), scope.schema());
            List<String> names = scope.tables() == null || scope.tables().isEmpty()
                    ? candidates.stream().map(t -> String.valueOf(t.get("table"))).toList() : scope.tables();
            if (names.isEmpty() || names.size() + tables.size() > 6) throw ApiException.bad("Discovery supports 1 to 6 tables; narrow the selected schema using table selection");
            for (String name : names) {
                if (name == null || candidates.stream().noneMatch(t -> name.equals(t.get("table")))) throw ApiException.bad("Selected discovery table does not exist in the chosen schema");
                String key = scope.dataSourceId() + ":" + scope.schema() + ":" + name;
                if (!seen.add(key)) throw ApiException.bad("Duplicate discovery table scope");
                ObjectNode table = tables.addObject().put("dataSourceId", scope.dataSourceId()).put("schema", scope.schema()).put("table", name);
                var cols = table.putArray("columns");
                for (var column : sources.columns(scope.dataSourceId(), scope.schema(), name)) {
                    if (++columns > 80) throw ApiException.bad("Discovery exceeds 80 columns; narrow the selected tables");
                    cols.add(json.valueToTree(whitelist(column, Set.of("column", "type", "jdbcType", "size", "scale", "nullable", "autoIncrement", "generated"))));
                }
                if (cols.isEmpty()) throw ApiException.bad("No visible columns for selected table; check source metadata privileges");
                var links = table.putArray("relationships");
                for (var fk : sources.foreignKeys(scope.dataSourceId(), scope.schema(), name)) {
                    links.add(json.valueToTree(whitelist(fk, Set.of("column", "refTable", "refColumn", "refSchema", "sequence", "fkName"))));
                }
            }
        }
        if (evidence.toString().length() > 6500) throw ApiException.bad("Metadata context exceeds the planning limit; select fewer tables");
        evidence.put("metadataOnly", true);
        evidence.put("fingerprint", ScenarioDataEngine.hash(tables.toString()));
        return evidence;
    }
    private Map<String, Object> whitelist(Map<String, Object> source, Set<String> keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        source.forEach((k, v) -> { if (keys.contains(k) && v != null) out.put(k, v); });
        return out;
    }
}
