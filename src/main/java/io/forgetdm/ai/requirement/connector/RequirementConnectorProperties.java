package io.forgetdm.ai.requirement.connector;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Deployment-owned connector allowlists and hard resource ceilings. Empty policy fails closed. */
@ConfigurationProperties(prefix = "forgetdm.requirement-connectors")
public class RequirementConnectorProperties {
    private int connectTimeoutSeconds = 8;
    private int requestTimeoutSeconds = 20;
    private int maxResponseBytes = 2_000_000;
    private int maxPages = 5;
    private int maxItems = 50;
    private int maxItemChars = 50_000;
    private int previewTtlSeconds = 900;
    private int maxConcurrentPreviewsPerUser = 2;
    private int maxConcurrentPreviewsGlobal = 20;
    private int maxConcurrentPreviewsPerConnector = 4;
    private int dnsTimeoutSeconds = 3;
    private Map<String, ProviderPolicy> providers = new LinkedHashMap<>();
    private Map<String, CredentialAlias> credentials = new LinkedHashMap<>();

    public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
    public void setConnectTimeoutSeconds(int value) { this.connectTimeoutSeconds = value; }
    public int getRequestTimeoutSeconds() { return requestTimeoutSeconds; }
    public void setRequestTimeoutSeconds(int value) { this.requestTimeoutSeconds = value; }
    public int getMaxResponseBytes() { return maxResponseBytes; }
    public void setMaxResponseBytes(int value) { this.maxResponseBytes = value; }
    public int getMaxPages() { return maxPages; }
    public void setMaxPages(int value) { this.maxPages = value; }
    public int getMaxItems() { return maxItems; }
    public void setMaxItems(int value) { this.maxItems = value; }
    public int getMaxItemChars() { return maxItemChars; }
    public void setMaxItemChars(int value) { this.maxItemChars = value; }
    public int getPreviewTtlSeconds() { return previewTtlSeconds; }
    public void setPreviewTtlSeconds(int value) { this.previewTtlSeconds = value; }
    public int getMaxConcurrentPreviewsPerUser() { return maxConcurrentPreviewsPerUser; }
    public void setMaxConcurrentPreviewsPerUser(int value) { this.maxConcurrentPreviewsPerUser = value; }
    public int getMaxConcurrentPreviewsGlobal() { return maxConcurrentPreviewsGlobal; }
    public void setMaxConcurrentPreviewsGlobal(int value) { this.maxConcurrentPreviewsGlobal = value; }
    public int getMaxConcurrentPreviewsPerConnector() { return maxConcurrentPreviewsPerConnector; }
    public void setMaxConcurrentPreviewsPerConnector(int value) { this.maxConcurrentPreviewsPerConnector = value; }
    public int getDnsTimeoutSeconds() { return dnsTimeoutSeconds; }
    public void setDnsTimeoutSeconds(int value) { this.dnsTimeoutSeconds = value; }
    public Map<String, ProviderPolicy> getProviders() { return providers; }
    public void setProviders(Map<String, ProviderPolicy> value) {
        this.providers = value == null ? new LinkedHashMap<>() : new LinkedHashMap<>(value);
    }
    public Map<String, CredentialAlias> getCredentials() { return credentials; }
    public void setCredentials(Map<String, CredentialAlias> value) {
        this.credentials = value == null ? new LinkedHashMap<>() : new LinkedHashMap<>(value);
    }

    public static class ProviderPolicy {
        private boolean enabled;
        private List<String> allowedBaseUrls = new ArrayList<>();
        private List<String> allowedProjects = new ArrayList<>();
        private List<String> allowedItemTypes = new ArrayList<>();
        private String normalizedPath = "/requirements";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean value) { this.enabled = value; }
        public List<String> getAllowedBaseUrls() { return allowedBaseUrls; }
        public void setAllowedBaseUrls(List<String> value) {
            this.allowedBaseUrls = value == null ? new ArrayList<>() : new ArrayList<>(value);
        }
        public List<String> getAllowedProjects() { return allowedProjects; }
        public void setAllowedProjects(List<String> value) {
            this.allowedProjects = value == null ? new ArrayList<>() : new ArrayList<>(value);
        }
        public List<String> getAllowedItemTypes() { return allowedItemTypes; }
        public void setAllowedItemTypes(List<String> value) {
            this.allowedItemTypes = value == null ? new ArrayList<>() : new ArrayList<>(value);
        }
        public String getNormalizedPath() { return normalizedPath; }
        public void setNormalizedPath(String value) { this.normalizedPath = value; }
    }

    public static class CredentialAlias {
        private String environmentVariable;
        private List<String> providers = new ArrayList<>();

        public String getEnvironmentVariable() { return environmentVariable; }
        public void setEnvironmentVariable(String value) { this.environmentVariable = value; }
        public List<String> getProviders() { return providers; }
        public void setProviders(List<String> value) {
            this.providers = value == null ? new ArrayList<>() : new ArrayList<>(value);
        }
    }
}
