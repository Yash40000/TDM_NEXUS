package io.forgetdm.ai.requirement.connector;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A bounded deterministic normalizer. Adapters cannot persist, execute data, or choose endpoints. */
public interface RequirementConnectorAdapter {
    String provider();
    RequirementConnectorContracts.CatalogEntry catalog(boolean configured, List<String> credentialAliases,
                                                        int maxPreviewItems);
    FetchResult fetch(Configuration configuration, RequirementConnectorContracts.Selector selector,
                      RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                      Map<String, String> controlledHeaders, Bounds bounds);

    record Configuration(long id, int version, String name, String provider, String baseUrl,
                         List<String> allowedProjects, List<String> allowedItemTypes,
                         Map<String, String> fieldMap, String authMode, String authUsername,
                         String credentialAlias, String genericPath) {}

    record Bounds(int maxResponseBytes, int maxPages, int maxItems, int maxItemChars) {}

    record FetchedItem(String project, String externalId, String externalUrl, String itemType,
                       String title, String description, List<String> acceptanceCriteria,
                       String sourceRevision, String status, Instant updatedAt,
                       String remoteItemHash) {}

    record FetchResult(List<FetchedItem> items, int pagesFetched, boolean truncated,
                       List<String> warnings) {}
}
