package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Jira Cloud REST v3 adapter using the enhanced search/jql contract. */
@Component
public class JiraCloudRequirementConnectorAdapter extends RequirementConnectorAdapterSupport {
    private static final List<Pattern> FORBIDDEN_FILTER_TOKENS = List.of(
            Pattern.compile("(?i)\\bproject\\b"),
            Pattern.compile("(?i)\\border\\s+by\\b"),
            Pattern.compile("(?i)\\b(select|from|asof)\\b"));
    public JiraCloudRequirementConnectorAdapter(RequirementConnectorTransport transport, ObjectMapper json) {
        super(transport, json);
    }

    @Override public String provider() { return "JIRA_CLOUD"; }

    @Override
    public RequirementConnectorContracts.CatalogEntry catalog(boolean configured, List<String> aliases, int max) {
        return new RequirementConnectorContracts.CatalogEntry(provider(), "Jira Cloud",
                "Imports Jira Cloud issues through REST v3 using a deployment-approved site and project scope",
                true, configured, true, true, true, true,
                List.of("BEARER", "BASIC"), List.of("project", "externalId", "query", "itemType", "maxItems"),
                aliases, max, null);
    }

    @Override
    public FetchResult fetch(Configuration config, RequirementConnectorContracts.Selector selector,
                             RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                             Map<String, String> headers, Bounds bounds) {
        return search(config, selector, endpoint, headers, bounds);
    }

    private FetchResult search(Configuration config, RequirementConnectorContracts.Selector selector,
                               RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                               Map<String, String> headers, Bounds bounds) {
        String externalId = text(selector.externalId());
        if (externalId != null && !externalId.matches("[A-Za-z][A-Za-z0-9_]{0,39}-[1-9][0-9]{0,11}"))
            throw io.forgetdm.common.ApiException.bad("Jira externalId must be an issue key");
        int maximum = externalId == null ? maxItems(selector, bounds) : 1;
        String project = requiredSelectorProject(selector, config);
        String selectedType = selectedType(selector, config);
        String filter = externalId == null ? localJqlFilter(selector.query())
                : "key = \"" + externalId + "\"";
        String typeFilter = (selectedType == null ? config.allowedItemTypes() : List.of(selectedType)).stream()
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        String jql = "project = \"" + project.replace("\"", "\\\"") + "\""
                + " AND issuetype IN (" + typeFilter + ")"
                + (filter == null ? "" : " AND (" + filter + ")") + " ORDER BY updated DESC";
        URI uri = uri(endpoint.baseUri(), List.of("rest", "api", "3", "search", "jql"), Map.of());
        List<FetchedItem> items = new ArrayList<>();
        Set<String> tokens = new LinkedHashSet<>();
        String nextToken = null; int pages = 0; boolean more = true;
        while (more && pages < bounds.maxPages() && items.size() < maximum) {
            int pageSize = Math.min(100, maximum - items.size());
            var body = json.createObjectNode();
            body.put("jql", jql); body.put("maxResults", pageSize);
            body.set("fields", json.valueToTree(fields(config)));
            if (nextToken != null) body.put("nextPageToken", nextToken);
            JsonNode response = post(endpoint, uri, headers, body); pages++;
            JsonNode issues = response.path("issues");
            int received = 0;
            if (issues.isArray()) {
                for (JsonNode issue : issues) {
                    if (items.size() >= maximum) break;
                    FetchedItem normalized = item(config, issue, bounds.maxItemChars());
                    if (!project.equals(normalized.project()))
                        throw io.forgetdm.common.ApiException.bad(
                                "Jira search returned an issue outside the approved project selector");
                    if (selectedType != null && !selectedType.equals(normalized.itemType()))
                        throw io.forgetdm.common.ApiException.bad(
                                "Jira search returned an issue outside the selected item type");
                    if (externalId != null && !externalId.equalsIgnoreCase(normalized.externalId()))
                        throw io.forgetdm.common.ApiException.bad(
                                "Jira search returned an issue other than the selected externalId");
                    items.add(normalized); received++;
                }
            }
            String returnedToken = scalar(response.get("nextPageToken"));
            if (returnedToken != null) {
                if (!tokens.add(returnedToken))
                    throw new io.forgetdm.common.ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                            "Jira pagination token repeated");
                nextToken = clip(returnedToken, 2000); more = true;
            } else {
                if (!response.has("isLast"))
                    throw new io.forgetdm.common.ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                            "Jira enhanced search omitted both nextPageToken and terminal isLast");
                more = !response.path("isLast").asBoolean();
                if (more)
                    throw new io.forgetdm.common.ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                            "Jira enhanced search reported a nonterminal page without nextPageToken");
            }
        }
        return new FetchResult(List.copyOf(items), pages, more || items.size() >= maximum,
                List.of("Jira pagination and revision values are revalidated before immutable import"));
    }

    private FetchedItem item(Configuration config, JsonNode issue, int maxChars) {
        String remoteHash = remoteHash(issue);
        JsonNode fields = issue.path("fields");
        String externalId = required(scalar(issue.get("key")), "Jira issue key", 240);
        JsonNode nativeProject = fields.get("project");
        String project = scalar(nativeProject == null ? null : nativeProject.get("key"));
        String title = required(scalar(fields.get(mapped(config, "title", "summary"))), "Jira summary", 240);
        JsonNode descriptionNode = fields.get(mapped(config, "description", "description"));
        String description = descriptionNode != null && descriptionNode.isContainerNode()
                ? flatten(descriptionNode, maxChars) : clip(scalar(descriptionNode), maxChars);
        JsonNode acceptanceNode = fields.get(mapped(config, "acceptanceCriteria", ""));
        List<String> acceptance = acceptanceNode != null && acceptanceNode.isContainerNode()
                ? strings(json.valueToTree(flatten(acceptanceNode, Math.min(maxChars, 20_000))), 50, 2000)
                : strings(acceptanceNode, 50, 2000);
        // Scope enforcement is grounded in Jira's native field, never a remappable display field.
        String type = scalar(fields.get("issuetype"));
        if (type == null || !config.allowedItemTypes().contains(type))
            throw io.forgetdm.common.ApiException.bad(
                    "Jira returned an issue outside the connector's native item-type scope");
        String status = scalar(fields.get(mapped(config, "status", "status")));
        String updated = scalar(fields.get(mapped(config, "updatedAt", "updated")));
        URI external = uri(URI.create(config.baseUrl()), List.of("browse", externalId), Map.of());
        return new FetchedItem(project, externalId, external.toString(), clip(type, 80), title,
                description, acceptance, revision(updated, remoteHash), clip(status, 120), instant(updated), remoteHash);
    }

    private List<String> fields(Configuration config) {
        LinkedHashSet<String> values = new LinkedHashSet<>(List.of("summary", "description", "issuetype",
                "status", "project", "updated", "created", "labels", "components"));
        if (config.fieldMap() != null) values.addAll(config.fieldMap().values());
        values.removeIf(value -> text(value) == null);
        return values.stream().limit(30).toList();
    }

    private static String requiredSelectorProject(RequirementConnectorContracts.Selector selector,
                                                  Configuration config) {
        String project = text(selector.project());
        if (project == null && config.allowedProjects().size() == 1) project = config.allowedProjects().get(0);
        if (project == null || !config.allowedProjects().contains(project))
            throw io.forgetdm.common.ApiException.bad("selector.project must be one of the connector's approved projects");
        return project;
    }

    private static String localJqlFilter(String query) {
        return relativeFilter(query, "Jira query must be a bounded project-relative JQL filter",
                FORBIDDEN_FILTER_TOKENS);
    }

    private static String selectedType(RequirementConnectorContracts.Selector selector, Configuration config) {
        String selected = text(selector.itemType());
        if (selected != null && !config.allowedItemTypes().contains(selected))
            throw io.forgetdm.common.ApiException.bad(
                    "selector.itemType must be one of the connector's approved Jira issue types");
        return selected;
    }
}
