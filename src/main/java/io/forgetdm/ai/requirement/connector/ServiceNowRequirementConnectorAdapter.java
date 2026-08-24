package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ServiceNow Table API adapter with administrator-approved table/field profiles. */
@Component
public class ServiceNowRequirementConnectorAdapter extends RequirementConnectorAdapterSupport {
    private static final Pattern CLAUSE = Pattern.compile(
            "^([A-Za-z][A-Za-z0-9_.]{0,79})(ISNOTEMPTY|ISEMPTY|STARTSWITH|ENDSWITH|NOT IN|LIKE|IN|!=|>=|<=|=|>|<)(.{0,500})$",
            Pattern.CASE_INSENSITIVE);

    public ServiceNowRequirementConnectorAdapter(RequirementConnectorTransport transport, ObjectMapper json) {
        super(transport, json);
    }

    @Override public String provider() { return "SERVICENOW"; }

    @Override
    public RequirementConnectorContracts.CatalogEntry catalog(boolean configured, List<String> aliases, int max) {
        return new RequirementConnectorContracts.CatalogEntry(provider(), "ServiceNow",
                "Imports records through an administrator-approved Table API profile; no Agile table is assumed",
                true, configured, true, true, false, true,
                List.of("BEARER", "BASIC"), List.of("project", "externalId", "query", "itemType", "maxItems"),
                aliases, max, null);
    }

    @Override
    public FetchResult fetch(Configuration config, RequirementConnectorContracts.Selector selector,
                             RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                             Map<String, String> headers, Bounds bounds) {
        String table = text(selector.itemType());
        if (table == null && config.allowedItemTypes().size() == 1) table = config.allowedItemTypes().get(0);
        if (table == null || !config.allowedItemTypes().contains(table) || !table.matches("[A-Za-z][A-Za-z0-9_]{0,79}"))
            throw io.forgetdm.common.ApiException.bad("selector.itemType must be an administrator-approved ServiceNow table");
        List<String> clauses = new ArrayList<>();
        String externalId = text(selector.externalId());
        int maximum = externalId == null ? maxItems(selector, bounds) : 1;
        if (externalId != null) {
            if (!externalId.matches("[A-Za-z0-9_.-]{1,240}"))
                throw io.forgetdm.common.ApiException.bad("ServiceNow externalId is invalid");
            String identifierField = externalId.matches("(?i)[0-9a-f]{32}")
                    ? "sys_id" : mapped(config, "externalId", "number");
            clauses.add(identifierField + "=" + externalId);
        }
        String project = text(selector.project());
        if (!config.allowedProjects().isEmpty()) {
            if (project == null && config.allowedProjects().size() == 1) project = config.allowedProjects().get(0);
            if (project == null || !config.allowedProjects().contains(project))
                throw io.forgetdm.common.ApiException.bad("selector.project must be one of the connector's approved projects");
            clauses.add(mapped(config, "project", "project") + "=" + project);
        }
        clauses.addAll(validatedClauses(selector.query()));
        clauses.add("ORDERBYDESC" + mapped(config, "updatedAt", "sys_updated_on"));
        String encoded = String.join("^", clauses);
        List<FetchedItem> output = new ArrayList<>(); int pages = 0; int offset = 0; boolean more = true;
        int pageSize = Math.min(100, maximum);
        while (more && pages < bounds.maxPages() && output.size() < maximum) {
            URI uri = uri(endpoint.baseUri(), List.of("api", "now", "v1", "table", table), Map.of(
                    "sysparm_query", encoded,
                    "sysparm_fields", String.join(",", fields(config)),
                    "sysparm_display_value", "all",
                    "sysparm_exclude_reference_link", "true",
                    "sysparm_limit", Math.min(pageSize, maximum - output.size()),
                    "sysparm_offset", offset));
            JsonNode response = get(endpoint, uri, headers); pages++;
            JsonNode results = response.path("result"); int received = 0;
            if (results.isArray()) {
                for (JsonNode row : results) {
                    if (output.size() >= maximum) break;
                    output.add(item(config, table, project, externalId, row, bounds.maxItemChars())); received++;
                }
            }
            offset += received;
            more = received >= Math.min(pageSize, maximum - Math.max(0, output.size() - received));
            if (received == 0) more = false;
        }
        return new FetchResult(List.copyOf(output), pages, more || output.size() >= maximum,
                List.of("ServiceNow selectors are locally parsed because an instance may ignore invalid encoded-query fragments"));
    }

    private FetchedItem item(Configuration config, String table, String selectedProject,
                             String selectedExternalId, JsonNode row, int maxChars) {
        String remoteHash = remoteHash(row);
        String sysId = scalar(row.get("sys_id"));
        boolean sysIdSelection = selectedExternalId != null
                && selectedExternalId.matches("(?i)[0-9a-f]{32}");
        String external = sysIdSelection ? sysId : scalar(row.get(mapped(config, "externalId", "number")));
        if (external == null) external = sysId;
        external = required(external, "ServiceNow record identifier", 240);
        if (selectedExternalId != null && !selectedExternalId.equalsIgnoreCase(external))
            throw io.forgetdm.common.ApiException.bad(
                    "ServiceNow returned a record other than the selected externalId");
        String title = required(scalar(row.get(mapped(config, "title", "short_description"))),
                "ServiceNow title", 240);
        String description = html(row.get(mapped(config, "description", "description")), maxChars);
        String acceptanceText = html(row.get(mapped(config, "acceptanceCriteria", "acceptance_criteria")),
                Math.min(maxChars, 20_000));
        List<String> acceptance = acceptanceText == null ? List.of()
                : strings(json.valueToTree(acceptanceText), 50, 2000);
        String status = scalar(row.get(mapped(config, "status", "state")));
        String updated = scalar(row.get(mapped(config, "updatedAt", "sys_updated_on")));
        String revision = scalar(row.get(mapped(config, "revision", "sys_mod_count")));
        JsonNode projectNode = row.get(mapped(config, "project", "project"));
        String project = scalar(projectNode);
        if (selectedProject != null) {
            String nativeValue = projectNode != null && projectNode.isObject()
                    ? scalar(projectNode.get("value")) : project;
            String displayValue = projectNode != null && projectNode.isObject()
                    ? scalar(projectNode.get("display_value")) : project;
            if (!selectedProject.equals(nativeValue) && !selectedProject.equals(displayValue))
                throw io.forgetdm.common.ApiException.bad("ServiceNow record belongs to a different approved project");
            project = selectedProject;
        }
        return new FetchedItem(project, external, null, table, title, description, acceptance,
                revision(revision == null ? updated : revision, remoteHash), clip(status, 120),
                instant(updated), remoteHash);
    }

    private static String html(JsonNode node, int maxChars) {
        String value = scalar(node);
        return value == null ? null : clip(Jsoup.parse(value).text(), maxChars);
    }

    private List<String> fields(Configuration config) {
        LinkedHashSet<String> values = new LinkedHashSet<>(List.of("sys_id", "number", "short_description",
                "description", "acceptance_criteria", "state", "sys_updated_on", "sys_mod_count", "project"));
        values.add(mapped(config, "externalId", "number"));
        values.add(mapped(config, "project", "project"));
        values.add(mapped(config, "updatedAt", "sys_updated_on"));
        values.add(mapped(config, "revision", "sys_mod_count"));
        if (config.fieldMap() != null) values.addAll(config.fieldMap().values());
        values.removeIf(value -> text(value) == null);
        return values.stream().limit(40).toList();
    }

    static List<String> validatedClauses(String query) {
        String value = text(query);
        if (value == null) return List.of();
        if (value.length() > 2000 || value.matches("(?s).*[\\r\\n\\u0000].*"))
            throw io.forgetdm.common.ApiException.bad("ServiceNow query exceeds the bounded selector grammar");
        List<String> output = new ArrayList<>();
        for (String raw : value.split("\\^", -1)) {
            String clause = raw.trim(); String lower = clause.toLowerCase(Locale.ROOT);
            if (clause.isEmpty() || lower.startsWith("or") || lower.startsWith("nq")
                    || lower.startsWith("orderby") || lower.contains("javascript:") || lower.contains("@"))
                throw io.forgetdm.common.ApiException.bad("ServiceNow query contains a prohibited encoded-query fragment");
            Matcher match = CLAUSE.matcher(clause);
            if (!match.matches())
                throw io.forgetdm.common.ApiException.bad("ServiceNow query contains an unsupported operator or field");
            String operator = match.group(2).toUpperCase(Locale.ROOT);
            String operand = match.group(3);
            if ((operator.equals("ISEMPTY") || operator.equals("ISNOTEMPTY")) && !operand.isBlank())
                throw io.forgetdm.common.ApiException.bad("ServiceNow empty-value operators cannot include an operand");
            if (!operator.equals("ISEMPTY") && !operator.equals("ISNOTEMPTY") && operand.isBlank())
                throw io.forgetdm.common.ApiException.bad("ServiceNow query operand is required");
            output.add(clause);
            if (output.size() > 20) throw io.forgetdm.common.ApiException.bad("At most 20 ServiceNow query clauses are allowed");
        }
        return List.copyOf(output);
    }
}
