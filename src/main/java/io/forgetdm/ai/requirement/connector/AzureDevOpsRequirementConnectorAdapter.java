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
import java.util.Set;
import java.util.regex.Pattern;

/** Azure DevOps WIQL adapter; WIQL IDs are resolved in provider-capped batches of 200. */
@Component
public class AzureDevOpsRequirementConnectorAdapter extends RequirementConnectorAdapterSupport {
    private static final List<Pattern> FORBIDDEN_FILTER_TOKENS = List.of(
            Pattern.compile("(?i)\\b(select|from|asof)\\b"),
            Pattern.compile("(?i)\\border\\s+by\\b"),
            Pattern.compile("(?i)@project\\b"),
            Pattern.compile("(?i)system\\s*\\.\\s*teamproject"));
    public AzureDevOpsRequirementConnectorAdapter(RequirementConnectorTransport transport, ObjectMapper json) {
        super(transport, json);
    }

    @Override public String provider() { return "AZURE_DEVOPS"; }

    @Override
    public RequirementConnectorContracts.CatalogEntry catalog(boolean configured, List<String> aliases, int max) {
        return new RequirementConnectorContracts.CatalogEntry(provider(), "Azure DevOps",
                "Imports Azure Boards work items using an approved unreserved project display name, project-scoped WIQL, and work-item batches",
                true, configured, true, true, true, true,
                List.of("BEARER", "PAT"), List.of("project", "externalId", "query", "itemType", "maxItems"),
                aliases, max, null);
    }

    @Override
    public FetchResult fetch(Configuration config, RequirementConnectorContracts.Selector selector,
                             RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                             Map<String, String> headers, Bounds bounds) {
        String project = project(selector, config);
        String externalId = text(selector.externalId());
        int maximum = externalId == null ? maxItems(selector, bounds) : 1;
        String selectedType = selectedType(selector, config);
        List<Long> ids;
        boolean truncated = false;
        int pages = 0;
        if (externalId != null) {
            try {
                long id = Long.parseLong(externalId);
                if (id < 1) throw new NumberFormatException();
                ids = wiqlIds(config, selector, endpoint, headers, maximum, project, selectedType,
                        "[System.Id] = " + id);
                pages++;
            } catch (NumberFormatException exception) {
                throw io.forgetdm.common.ApiException.bad("Azure DevOps externalId must be a positive work-item ID");
            }
        } else {
            String filter = wiqlFilter(selector.query());
            List<Long> collected = wiqlIds(config, selector, endpoint, headers, maximum + 1,
                    project, selectedType, filter);
            pages++;
            truncated = collected.size() > maximum;
            ids = collected.stream().limit(maximum).toList();
        }

        List<FetchedItem> output = new ArrayList<>();
        Set<Long> returnedIds = new java.util.LinkedHashSet<>();
        for (int offset = 0; offset < ids.size(); offset += 200) {
            if (pages >= bounds.maxPages())
                throw new io.forgetdm.common.ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                        "Azure preview requires more outbound calls than the configured page limit");
            List<Long> batch = ids.subList(offset, Math.min(ids.size(), offset + 200));
            URI batchUri = uri(endpoint.baseUri(), List.of(project, "_apis", "wit", "workitemsbatch"),
                    Map.of("api-version", "7.1"));
            var request = json.createObjectNode();
            request.set("ids", json.valueToTree(batch)); request.set("fields", json.valueToTree(fields(config)));
            JsonNode response = post(endpoint, batchUri, headers, request); pages++;
            JsonNode values = response.path("value");
            if (values.isArray()) for (JsonNode item : values) {
                long returnedId = item.path("id").asLong(-1);
                if (!batch.contains(returnedId) || !returnedIds.add(returnedId))
                    throw io.forgetdm.common.ApiException.bad(
                            "Azure detail batch returned an unexpected or duplicate work-item ID");
                output.add(item(config, project, selectedType, item, bounds.maxItemChars()));
                if (output.size() > maximum)
                    throw io.forgetdm.common.ApiException.bad("Azure returned more items than the selector limit");
            }
        }
        if (externalId != null && output.stream().anyMatch(item -> !externalId.equals(item.externalId())))
            throw io.forgetdm.common.ApiException.bad(
                    "Azure returned a work item other than the selected externalId");
        return new FetchResult(List.copyOf(output), pages, truncated,
                List.of("Azure WIQL is forced to the approved Team Project; detail batches never exceed 200 IDs"));
    }

    private List<Long> wiqlIds(Configuration config, RequirementConnectorContracts.Selector selector,
                               RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                               Map<String, String> headers, int limit, String project,
                               String selectedType, String filter) {
        String types = (selectedType == null ? config.allowedItemTypes() : List.of(selectedType)).stream()
                .map(value -> "'" + value.replace("'", "''") + "'")
                .collect(java.util.stream.Collectors.joining(","));
        String wiql = "SELECT [System.Id] FROM WorkItems WHERE [System.TeamProject] = @project"
                + " AND [System.WorkItemType] IN (" + types + ")"
                + (filter == null ? "" : " AND (" + filter + ")")
                + " ORDER BY [System.ChangedDate] DESC";
        URI wiqlUri = uri(endpoint.baseUri(), List.of(project, "_apis", "wit", "wiql"),
                Map.of("api-version", "7.1", "$top", limit));
        JsonNode response = post(endpoint, wiqlUri, headers, json.createObjectNode().put("query", wiql));
        List<Long> collected = new ArrayList<>();
        JsonNode workItems = response.path("workItems");
        if (workItems.isArray()) for (JsonNode item : workItems) {
            long id = item.path("id").asLong(-1);
            if (id > 0) collected.add(id);
            if (collected.size() >= limit) break;
        }
        return List.copyOf(collected);
    }

    private FetchedItem item(Configuration config, String selectedProject, String selectedType,
                             JsonNode item, int maxChars) {
        String remoteHash = remoteHash(item);
        String id = required(scalar(item.get("id")), "Azure work-item ID", 240);
        JsonNode fields = item.path("fields");
        String title = required(scalar(fields.get(mapped(config, "title", "System.Title"))),
                "Azure work-item title", 240);
        String description = html(fields.get(mapped(config, "description", "System.Description")), maxChars);
        String acceptanceText = html(fields.get(mapped(config, "acceptanceCriteria",
                "Microsoft.VSTS.Common.AcceptanceCriteria")), Math.min(maxChars, 20_000));
        List<String> acceptance = acceptanceText == null ? List.of() : strings(json.valueToTree(acceptanceText), 50, 2000);
        // Scope enforcement is grounded in Azure's native field, never a remappable display field.
        String type = scalar(fields.get("System.WorkItemType"));
        if (type == null || !config.allowedItemTypes().contains(type)
                || (selectedType != null && !selectedType.equals(type)))
            throw io.forgetdm.common.ApiException.bad(
                    "Azure returned a work item outside the connector's native item-type scope");
        String status = scalar(fields.get(mapped(config, "status", "System.State")));
        String changed = scalar(fields.get(mapped(config, "updatedAt", "System.ChangedDate")));
        String project = scalar(fields.get("System.TeamProject"));
        if (!selectedProject.equals(project))
            throw io.forgetdm.common.ApiException.bad("Azure work item belongs to a different Team Project");
        String revision = scalar(fields.get(mapped(config, "revision", "System.Rev")));
        if (revision == null) revision = scalar(item.get("rev"));
        URI external = uri(URI.create(config.baseUrl()), List.of(selectedProject, "_workitems", "edit", id), Map.of());
        return new FetchedItem(project, id, external.toString(), clip(type, 80), title, description,
                acceptance, revision(revision == null ? changed : revision, remoteHash), clip(status, 120),
                instant(changed), remoteHash);
    }

    private String html(JsonNode node, int maxChars) {
        String value = scalar(node);
        if (value == null) return null;
        return clip(Jsoup.parse(value).text(), maxChars);
    }

    private List<String> fields(Configuration config) {
        LinkedHashSet<String> fields = new LinkedHashSet<>(List.of("System.Id", "System.Title",
                "System.Description", "System.WorkItemType", "System.State", "System.ChangedDate",
                "System.TeamProject", "System.Rev", "Microsoft.VSTS.Common.AcceptanceCriteria"));
        if (config.fieldMap() != null) fields.addAll(config.fieldMap().values());
        fields.removeIf(value -> text(value) == null);
        return fields.stream().limit(40).toList();
    }

    private static String project(RequirementConnectorContracts.Selector selector, Configuration config) {
        String project = text(selector.project());
        if (project == null && config.allowedProjects().size() == 1) project = config.allowedProjects().get(0);
        if (project == null || !config.allowedProjects().contains(project))
            throw io.forgetdm.common.ApiException.bad("selector.project must be one of the connector's approved projects");
        return project;
    }

    private static String wiqlFilter(String raw) {
        return relativeFilter(raw, "Azure query must be a bounded project-relative WIQL predicate",
                FORBIDDEN_FILTER_TOKENS);
    }

    private static String selectedType(RequirementConnectorContracts.Selector selector, Configuration config) {
        String selected = text(selector.itemType());
        if (selected != null && !config.allowedItemTypes().contains(selected))
            throw io.forgetdm.common.ApiException.bad(
                    "selector.itemType must be one of the connector's approved Azure work-item types");
        return selected;
    }
}
