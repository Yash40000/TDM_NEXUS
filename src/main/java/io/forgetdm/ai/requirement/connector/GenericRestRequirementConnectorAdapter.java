package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Fixed-path normalized REST contract; callers cannot supply paths, methods, headers, or bodies. */
@Component
public class GenericRestRequirementConnectorAdapter extends RequirementConnectorAdapterSupport {
    public GenericRestRequirementConnectorAdapter(RequirementConnectorTransport transport, ObjectMapper json) {
        super(transport, json);
    }

    @Override public String provider() { return "GENERIC_REST"; }

    @Override
    public RequirementConnectorContracts.CatalogEntry catalog(boolean configured, List<String> aliases, int max) {
        return new RequirementConnectorContracts.CatalogEntry(provider(), "Normalized REST",
                "Imports a strict ForgeTDM normalized requirement schema from a fixed deployment-approved path",
                true, configured, true, true, false, true,
                List.of("BEARER", "BASIC", "NONE"),
                List.of("project", "externalId", "query", "itemType", "maxItems"), aliases, max, null);
    }

    @Override
    public FetchResult fetch(Configuration config, RequirementConnectorContracts.Selector selector,
                             RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                             Map<String, String> headers, Bounds bounds) {
        String selectedExternalId = text(selector.externalId());
        int maximum = selectedExternalId == null ? maxItems(selector, bounds) : 1;
        String selectedProject = scoped(selector.project(), config.allowedProjects(), "project");
        String selectedType = scoped(selector.itemType(), config.allowedItemTypes(), "itemType");
        String searchText = opaqueSearch(selector.query());
        String path = text(config.genericPath());
        if (path == null || !path.matches("/[A-Za-z0-9/_-]{1,239}") || path.contains(".."))
            throw ApiException.bad("Generic connector path is not a safe deployment-owned relative path");
        List<String> segments = List.of(path.substring(1).split("/"));
        List<FetchedItem> output = new ArrayList<>(); Set<String> tokens = new LinkedHashSet<>();
        String cursor = null; int pages = 0; boolean more = true;
        while (more && pages < bounds.maxPages() && output.size() < maximum) {
            Map<String, Object> query = new java.util.LinkedHashMap<>();
            put(query, "project", boundedSelector(selectedProject, "project", 160));
            put(query, "externalId", boundedSelector(selectedExternalId, "externalId", 240));
            put(query, "query", searchText);
            put(query, "itemType", boundedSelector(selectedType, "itemType", 80));
            query.put("limit", Math.min(100, maximum - output.size()));
            put(query, "cursor", cursor);
            JsonNode response = get(endpoint, uri(endpoint.baseUri(), segments, query), headers); pages++;
            JsonNode items = response.path("items"); int received = 0;
            if (!items.isArray())
                throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                        "Normalized REST response requires items[]");
            for (JsonNode item : items) {
                if (output.size() >= maximum) break;
                FetchedItem normalized = item(config, item, bounds.maxItemChars());
                if (selectedProject != null && !selectedProject.equals(normalized.project()))
                    throw ApiException.bad("Normalized REST item belongs to a different approved project");
                if (selectedExternalId != null && !selectedExternalId.equals(normalized.externalId()))
                    throw ApiException.bad("Normalized REST returned an item other than the selected externalId");
                if (selectedType != null && !selectedType.equals(normalized.itemType()))
                    throw ApiException.bad("Normalized REST returned an item outside the selected item type");
                output.add(normalized); received++;
            }
            String next = clip(scalar(response.get("nextPageToken")), 2000);
            if (next == null) more = false;
            else if (!tokens.add(next))
                throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                        "Normalized REST pagination token repeated");
            else { cursor = next; more = true; }
            if (received == 0 && next == null) more = false;
        }
        return new FetchResult(List.copyOf(output), pages, more || output.size() >= maximum,
                List.of("Only the strict normalized requirement schema is accepted; provider extras are discarded"));
    }

    private FetchedItem item(Configuration config, JsonNode item, int maxChars) {
        String remoteHash = remoteHash(item);
        String externalId = required(scalar(item.get("externalId")), "Normalized externalId", 240);
        String title = required(scalar(item.get("title")), "Normalized title", 240);
        String description = clip(scalar(item.get("description")), maxChars);
        List<String> acceptance = strings(item.get("acceptanceCriteria"), 50, 2000);
        String sourceRevision = scalar(item.get("sourceRevision"));
        String updated = scalar(item.get("updatedAt"));
        return new FetchedItem(clip(scalar(item.get("project")), 160), externalId, null,
                clip(scalar(item.get("itemType")), 80), title, description, acceptance,
                revision(sourceRevision == null ? updated : sourceRevision, remoteHash),
                clip(scalar(item.get("status")), 120), instant(updated), remoteHash);
    }

    private static String boundedSelector(String value, String field, int max) {
        String clean = text(value);
        if (clean != null && (clean.length() > max || clean.matches("(?s).*[\\r\\n\\u0000].*")))
            throw ApiException.bad("selector." + field + " is invalid");
        return clean;
    }
    private static String scoped(String raw, List<String> allowed, String field) {
        String value = text(raw); List<String> scope = safe(allowed);
        if (value == null && scope.size() == 1) value = scope.get(0);
        if (!scope.isEmpty() && (value == null || !scope.contains(value)))
            throw ApiException.bad("selector." + field + " must be one of the connector's approved values");
        return value;
    }
    private static String opaqueSearch(String raw) {
        String value = text(raw);
        if (value == null) return null;
        if (value.length() > 1000 || !value.matches("[\\p{L}\\p{N} _.,'-]{1,1000}"))
            throw ApiException.bad("selector.query must be bounded opaque search text, not provider query syntax");
        return value;
    }
    private static void put(Map<String, Object> values, String key, Object value) {
        if (value != null) values.put(key, value);
    }
}
