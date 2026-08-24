package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Public, provider-neutral contracts for governed Requirement Studio intake. */
public final class RequirementConnectorContracts {
    public static final String NORMALIZATION_SCHEMA = "requirement-connector.v1";

    private RequirementConnectorContracts() {}

    public enum Provider {
        JIRA_CLOUD, AZURE_DEVOPS, SERVICENOW, GENERIC_REST, NORMALIZED_IMPORT, MANUAL
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CatalogEntry(String provider, String label, String description, boolean remote,
                               boolean configured, boolean supportsExternalId, boolean supportsQuery,
                               boolean requiresProject, boolean supportsItemType,
                               List<String> authModes, List<String> selectorFields,
                               List<String> credentialAliases, int maxPreviewItems,
                               String manualCreatePath) {}

    /**
     * Strict configuration input. credentialAlias is an administrator-defined selector, never a
     * token/password or an operating-system environment variable name.
     */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ConfigInput(Integer expectedVersion, String name, String provider, String baseUrl,
                              List<String> allowedProjects, List<String> allowedItemTypes,
                              Map<String, String> fieldMap, String authMode, String authUsername,
                              String credentialAlias) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record DisableRequest(Integer expectedVersion) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Connection(long id, String name, String provider, boolean enabled, int version,
                             List<String> allowedProjects, List<String> allowedItemTypes,
                             Map<String, String> fieldMap, String authMode,
                             boolean credentialConfigured, String credentialAlias,
                             String endpointHost, String visibility, Instant createdAt,
                             Instant updatedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Validation(boolean valid, String provider, String normalizedEndpointHost,
                             boolean credentialConfigured, List<String> errors,
                             List<String> warnings, CatalogEntry capabilities) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Selector(String project, String externalId, String query, String itemType,
                           Integer maxItems) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record PreviewRequest(Selector selector) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record NormalizedImportPreviewRequest(List<NormalizedImportItem> items) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record NormalizedImportItem(String project, String externalId, String itemType,
                                       String title, String description,
                                       List<String> acceptanceCriteria, String sourceRevision,
                                       String status, Instant updatedAt) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ImportRequest(String previewToken, List<ImportSelection> selections) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ImportSelection(String externalId, String sourceRevision, String contentHash) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Preview(String previewToken, Instant expiresAt, Connection connector,
                          List<NormalizedRequirement> items, int pagesFetched,
                          boolean truncated, Verification verification) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record NormalizedRequirement(String provider, String project, String externalId,
                                        String itemType, String title, String content,
                                        String sourceRevision, String contentHash,
                                        Instant updatedAt, String status,
                                        List<String> acceptanceCriteria,
                                        Provenance provenance) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Provenance(Long connectorId, Integer connectorVersion, String provider,
                             String project, String externalId, String sourceRevision,
                             String remoteItemHash, Instant retrievedAt,
                             String normalizationSchema, String verificationStatus) {}

    public record Verification(String status, String endpointPolicy, String revisionProof,
                               String normalizationSchema, List<String> warnings) {}
}
