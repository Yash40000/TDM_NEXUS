package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.ai.requirement.RequirementAnalysisEngine;
import io.forgetdm.ai.requirement.RequirementAnalysisService;
import io.forgetdm.ai.requirement.RequirementContracts;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.OwnershipGuard;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DuplicateKeyException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static io.forgetdm.ai.requirement.connector.RequirementConnectorContracts.*;

/** Governed intake orchestration. It never executes test data or invokes an AI model. */
@Service
public class RequirementConnectorService {
    private static final Set<String> REMOTE_PROVIDERS = Set.of(
            "JIRA_CLOUD", "AZURE_DEVOPS", "SERVICENOW", "GENERIC_REST");
    private static final Set<String> FIELD_KEYS = Set.of("title", "description", "acceptanceCriteria",
            "itemType", "status", "updatedAt", "project", "externalId", "revision");
    private static final SecureRandom TOKENS = new SecureRandom();

    private final RequirementConnectorRepository repository;
    private final RequirementConnectorRegistry registry;
    private final RequirementConnectorEndpointPolicy endpoints;
    private final RequirementConnectorCredentialResolver credentials;
    private final RequirementConnectorProperties properties;
    private final RequirementAnalysisService requirements;
    private final OwnershipGuard ownership;
    private final AuditService audit;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public RequirementConnectorService(RequirementConnectorRepository repository,
                                       RequirementConnectorRegistry registry,
                                       RequirementConnectorEndpointPolicy endpoints,
                                       RequirementConnectorCredentialResolver credentials,
                                       RequirementConnectorProperties properties,
                                       RequirementAnalysisService requirements,
                                       OwnershipGuard ownership, AuditService audit,
                                       ObjectMapper json, PlatformTransactionManager transactionManager) {
        this.repository = repository; this.registry = registry; this.endpoints = endpoints;
        this.credentials = credentials; this.properties = properties; this.requirements = requirements;
        this.ownership = ownership; this.audit = audit; this.json = json.copy().findAndRegisterModules();
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public List<CatalogEntry> catalog() {
        AccessPrincipal principal = requireUse();
        boolean manager = principal.hasPermission("assistant.manage");
        List<CatalogEntry> result = new ArrayList<>();
        for (RequirementConnectorAdapter adapter : registry.all()) {
            String provider = adapter.provider();
            RequirementConnectorProperties.ProviderPolicy policy = properties.getProviders().get(provider);
            boolean configured = policy != null && policy.isEnabled() && !policy.getAllowedBaseUrls().isEmpty();
            result.add(adapter.catalog(configured,
                    manager ? credentials.aliasesFor(provider) : List.of(), maxItems()));
        }
        result.add(new CatalogEntry("NORMALIZED_IMPORT", "Normalized JSON import",
                "Previews a strict bounded user-supplied normalized schema; it remains unverified",
                false, true, true, false, false, true, List.of("NONE"), List.of("items"),
                List.of(), maxItems(), null));
        result.add(new CatalogEntry("MANUAL", "Manual requirement",
                "Creates a manually attested immutable snapshot through the existing Requirement Studio API",
                false, true, false, false, false, false, List.of("NONE"), List.of("title", "content"),
                List.of(), 1, "/api/agent/requirements"));
        return List.copyOf(result);
    }

    public List<Connection> list() {
        AccessPrincipal principal = requireUse();
        boolean manager = principal.hasPermission("assistant.manage");
        return repository.listVisible(scope(principal)).stream().map(row -> connection(row, manager)).toList();
    }

    public Validation validate(ConfigInput raw) {
        AccessPrincipal principal = requireManage();
        try {
            NormalizedConfig normalized = normalize(raw, false);
            audit("REQUIREMENT_CONNECTOR_CONFIG_VALIDATED", "connector-config", null,
                    "Validated a connector configuration without persisting it", Map.of(
                            "provider", normalized.input().provider(), "valid", true));
            return new Validation(true, normalized.input().provider(), normalized.endpoint().host(),
                    credentialConfigured(normalized.input()), List.of(),
                    List.of("Validation is local policy/DNS/credential availability; it does not call the provider"),
                    registry.require(normalized.input().provider()).catalog(true,
                            credentials.aliasesFor(normalized.input().provider()), maxItems()));
        } catch (ApiException exception) {
            audit("REQUIREMENT_CONNECTOR_CONFIG_VALIDATION_FAILED", "connector-config", null,
                    "Rejected a connector configuration", Map.of("valid", false,
                            "reasonCode", "CONNECTOR_CONFIG_INVALID"));
            return new Validation(false, safeProvider(raw == null ? null : raw.provider()), null,
                    false, List.of(exception.getMessage()), List.of(), null);
        }
    }

    public Connection create(ConfigInput raw) {
        AccessPrincipal principal = requireManage();
        NormalizedConfig normalized = normalize(raw, false);
        Long groupId = unambiguousGroup(principal);
        String visibility = groupId == null ? OwnershipGuard.PRIVATE : OwnershipGuard.GROUP;
        Long id = transactions.execute(status -> {
            long connectorId = repository.insertHead(requiredUserId(principal), groupId, visibility,
                    principal.username(), requiredUserId(principal));
            repository.insertRevision(connectorId, 1, normalized.input(), normalized.fingerprint(),
                    principal.username(), requiredUserId(principal));
            return connectorId;
        });
        audit("REQUIREMENT_CONNECTOR_CREATED", "requirement-connector", id,
                "Created an immutable connector configuration revision",
                Map.of("provider", normalized.input().provider(), "version", 1));
        return connection(repository.getVisible(Objects.requireNonNull(id), scope(principal)), true);
    }

    public Connection update(long id, ConfigInput raw) {
        AccessPrincipal principal = requireManage();
        if (raw == null || raw.expectedVersion() == null) throw ApiException.bad("expectedVersion is required");
        NormalizedConfig normalized = normalize(raw, true);
        transactions.executeWithoutResult(status -> {
            RequirementConnectorRepository.StoredConfig current = repository.lockVisible(id, scope(principal));
            ownership.assertCanSee("requirement connector", id, current.ownerUserId(),
                    current.ownerGroupId(), current.visibility());
            if (current.currentVersion() != raw.expectedVersion()) stale(raw.expectedVersion());
            if (!current.revision().provider().equals(normalized.input().provider()))
                throw ApiException.bad("Connector provider cannot change; create a separate connector");
            int next = current.currentVersion() + 1;
            repository.insertRevision(id, next, normalized.input(), normalized.fingerprint(),
                    principal.username(), requiredUserId(principal));
            if (!repository.activateRevision(id, current.currentVersion(), next,
                    principal.username(), requiredUserId(principal))) stale(current.currentVersion());
        });
        audit("REQUIREMENT_CONNECTOR_UPDATED", "requirement-connector", id,
                "Created and activated an immutable connector configuration revision",
                Map.of("provider", normalized.input().provider(), "expectedVersion", raw.expectedVersion(),
                        "newVersion", raw.expectedVersion() + 1));
        return connection(repository.getVisible(id, scope(principal)), true);
    }

    public Connection disable(long id, DisableRequest raw) {
        AccessPrincipal principal = requireManage();
        if (raw == null || raw.expectedVersion() == null) throw ApiException.bad("expectedVersion is required");
        transactions.executeWithoutResult(status -> {
            RequirementConnectorRepository.StoredConfig current = repository.lockVisible(id, scope(principal));
            ownership.assertCanSee("requirement connector", id, current.ownerUserId(),
                    current.ownerGroupId(), current.visibility());
            if (current.currentVersion() != raw.expectedVersion()) stale(raw.expectedVersion());
            if (!repository.disable(id, raw.expectedVersion(), principal.username(), requiredUserId(principal)))
                throw ApiException.conflict("Connector is already disabled or its version changed");
        });
        audit("REQUIREMENT_CONNECTOR_DISABLED", "requirement-connector", id,
                "Disabled future connector preview and import", Map.of("expectedVersion", raw.expectedVersion()));
        return connection(repository.getVisible(id, scope(principal)), true);
    }

    public Preview preview(long connectorId, PreviewRequest raw) {
        AccessPrincipal principal = requireUse();
        RequirementConnectorRepository.StoredConfig stored = repository.getVisible(connectorId, scope(principal));
        ownership.assertCanSee("requirement connector", connectorId, stored.ownerUserId(),
                stored.ownerGroupId(), stored.visibility());
        if (!stored.enabled()) throw ApiException.conflict("Requirement connector is disabled");
        Selector selector = normalizeSelector(raw == null ? null : raw.selector());
        RequirementConnectorAdapter adapter = registry.require(stored.revision().provider());
        RequirementConnectorAdapter.Configuration config = configuration(stored.revision());
        PreviewLease lease = reservePreview(principal, connectorId);
        boolean persisted = false;
        try {
            RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint =
                    endpoints.approveBase(config.provider(), config.baseUrl());
            Map<String, String> headers = authorization(config);
            RequirementConnectorAdapter.FetchResult fetched;
            long started = System.nanoTime();
            try {
                fetched = adapter.fetch(config, selector, endpoint, headers, bounds());
            } catch (RuntimeException exception) {
                audit("REQUIREMENT_CONNECTOR_PREVIEW_FAILED", "requirement-connector", connectorId,
                        "Connector preview failed without retaining remote content or credentials",
                        Map.of("provider", config.provider(), "reasonCode", "CONNECTOR_FETCH_FAILED"));
                throw exception;
            }
            List<NormalizedRequirement> items = normalizeFetched(config, fetched.items(), "API_VERIFIED");
            if (items.isEmpty()) throw ApiException.notFound("Connector selector returned no importable requirements");
            Preview preview = persistPreview(stored, selector, items, fetched.pagesFetched(), fetched.truncated(),
                    "API_VERIFIED", fetched.warnings(), principal, lease);
            persisted = true;
            audit("REQUIREMENT_CONNECTOR_PREVIEWED", "requirement-connector", connectorId,
                    "Previewed bounded normalized requirement metadata",
                    Map.of("provider", config.provider(), "connectorVersion", config.version(),
                            "itemCount", items.size(), "pagesFetched", fetched.pagesFetched(),
                            "truncated", fetched.truncated(), "durationMs", elapsedMs(started)));
            return preview;
        } finally {
            if (!persisted) releasePreview(lease);
        }
    }

    public Preview previewNormalized(NormalizedImportPreviewRequest raw) {
        AccessPrincipal principal = requireUse();
        if (raw == null || raw.items() == null || raw.items().isEmpty())
            throw ApiException.bad("At least one normalized import item is required");
        if (raw.items().size() > maxItems())
            throw ApiException.bad("Normalized import exceeds the maximum item count of " + maxItems());
        if (raw.items().stream().anyMatch(Objects::isNull))
            throw ApiException.bad("Normalized import items cannot be null");
        PreviewLease lease = reservePreview(principal, null);
        boolean persisted = false;
        try {
            List<RequirementConnectorAdapter.FetchedItem> fetched = new ArrayList<>();
            Set<String> identities = new LinkedHashSet<>();
            for (NormalizedImportItem item : raw.items()) {
                if (item == null) throw ApiException.bad("Normalized import items cannot be null");
                String externalId = bounded(item.externalId(), "externalId", 1, 240);
                if (!identities.add(externalId)) throw ApiException.bad("Normalized import externalId values must be unique");
                String title = bounded(item.title(), "title", 5, 240);
                String description = boundedOptional(item.description(), maxItemChars());
                List<String> acceptance = boundedList(item.acceptanceCriteria(), 50, 2000, "acceptanceCriteria");
                String project = boundedOptional(item.project(), 160);
                String itemType = boundedOptional(item.itemType(), 80);
                String status = boundedOptional(item.status(), 120);
                String suppliedRevision = boundedOptional(item.sourceRevision(), 240);
                JsonNode canonical = json.valueToTree(new NormalizedImportItem(project, externalId, itemType,
                        title, description, acceptance, suppliedRevision, status, item.updatedAt()));
                String remoteHash = RequirementAnalysisEngine.sha256(canonical.toString());
                fetched.add(new RequirementConnectorAdapter.FetchedItem(project, externalId, null, itemType,
                        title, description, acceptance,
                        suppliedRevision == null ? "payload-sha256:" + remoteHash : suppliedRevision,
                        status, item.updatedAt(), remoteHash));
            }
            if (fetched.isEmpty()) throw ApiException.bad("At least one normalized import item is required");
            List<NormalizedRequirement> items = normalizeFetched(new RequirementConnectorAdapter.Configuration(
                    0, 0, "Normalized JSON import", "NORMALIZED_IMPORT", "", List.of(), List.of(),
                    Map.of(), "NONE", null, null, null), fetched, "API_UNVERIFIED");
            Preview preview = persistPreview(null, null, items, 0, false, "API_UNVERIFIED",
                    List.of("User-supplied normalized JSON is unverified and cannot claim connected-provider provenance"),
                    principal, lease);
            persisted = true;
            audit("REQUIREMENT_NORMALIZED_IMPORT_PREVIEWED", "requirement-connector-preview", null,
                    "Previewed a bounded unverified normalized import",
                    Map.of("provider", "NORMALIZED_IMPORT", "itemCount", items.size()));
            return preview;
        } finally {
            if (!persisted) releasePreview(lease);
        }
    }

    public List<RequirementContracts.Detail> importPreview(ImportRequest raw) {
        AccessPrincipal principal = requireUse();
        if (raw == null) throw ApiException.bad("Import request is required");
        String token = bounded(raw.previewToken(), "previewToken", 43, 128);
        if (!token.matches("[A-Za-z0-9_-]+")) throw ApiException.bad("previewToken is invalid");
        String tokenHash = RequirementAnalysisEngine.sha256(token);
        if (raw.selections() == null || raw.selections().isEmpty())
            throw ApiException.bad("At least one preview selection is required");
        if (raw.selections().size() > maxItems())
            throw ApiException.bad("Import selections exceed the maximum item count of " + maxItems());
        List<ImportSelection> requested = new ArrayList<>(); Set<String> selectedIds = new LinkedHashSet<>();
        for (ImportSelection selection : raw.selections()) {
            if (selection == null) continue;
            String externalId = bounded(selection.externalId(), "externalId", 1, 240);
            if (!selectedIds.add(externalId)) throw ApiException.bad("Import selection externalId values must be unique");
            requested.add(new ImportSelection(externalId,
                    bounded(selection.sourceRevision(), "sourceRevision", 1, 240),
                    lowerHex(selection.contentHash(), "contentHash")));
        }
        if (requested.isEmpty()) throw ApiException.bad("At least one valid preview selection is required");

        List<RequirementContracts.Detail> imported = transactions.execute(status -> {
            RequirementConnectorRepository.StoredPreview preview = repository.lockPreview(tokenHash, scope(principal));
            ownership.assertCanSee("requirement connector preview", tokenHash.substring(0, 12),
                    preview.ownerUserId(), preview.ownerGroupId(), preview.visibility());
            Long importedGroupId = null;
            String importedVisibility = OwnershipGuard.PRIVATE;
            if (preview.connectorId() != null) {
                RequirementConnectorRepository.StoredConfig current =
                        repository.lockVisible(preview.connectorId(), scope(principal));
                if (!current.enabled() || current.currentVersion() != preview.connectorVersion())
                    throw ApiException.conflict("Connector changed or was disabled after preview; preview again");
                configuration(current.revision());
                importedGroupId = OwnershipGuard.GROUP.equals(current.visibility()) ? current.ownerGroupId() : null;
                importedVisibility = current.visibility();
            }
            List<NormalizedRequirement> items = previewItems(preview.items());
            Map<String, NormalizedRequirement> byId = items.stream().collect(java.util.stream.Collectors.toMap(
                    NormalizedRequirement::externalId, item -> item, (left, right) -> left));
            List<RequirementContracts.Detail> details = new ArrayList<>();
            for (ImportSelection selection : requested) {
                NormalizedRequirement selected = byId.get(selection.externalId());
                if (selected == null)
                    throw ApiException.bad("Selected externalId was not present in this preview");
                if (!constantTimeEquals(selection.sourceRevision(), selected.sourceRevision())
                        || !constantTimeEquals(selection.contentHash(), selected.contentHash()))
                    throw ApiException.conflict("Previewed source revision or content changed; preview again");
                RequirementAnalysisService.ConnectedSnapshot snapshot = new RequirementAnalysisService.ConnectedSnapshot(
                        selected.provider(), selected.project(), selected.externalId(), selected.sourceRevision(),
                        selected.title(), selected.content(), selected.contentHash(), preview.verificationStatus(),
                        importedGroupId, importedVisibility);
                RequirementContracts.Detail detail = requirements.createConnectedSnapshot(snapshot, false);
                repository.insertSourceSnapshot(detail.id(), 1, preview, selected, principal.username(),
                        requiredUserId(principal), json.valueToTree(selected.provenance()));
                details.add(detail);
            }
            if (!repository.consumePreview(tokenHash, requiredUserId(principal)))
                throw ApiException.conflict("Preview token was already consumed");
            return List.copyOf(details);
        });
        List<RequirementContracts.Detail> result = Objects.requireNonNull(imported);
        audit("REQUIREMENT_CONNECTOR_IMPORTED", "requirement-connector-preview", null,
                "Atomically created immutable Requirement Studio snapshots from a single-use preview",
                Map.of("provider", result.get(0).source().provider(), "verificationStatus",
                        result.get(0).source().verificationStatus(), "importCount", result.size(),
                        "externalIdsDigest", RequirementAnalysisEngine.sha256(String.join("|", selectedIds))));
        return result;
    }

    private Preview persistPreview(RequirementConnectorRepository.StoredConfig stored, Selector selector,
                                   List<NormalizedRequirement> items, int pages, boolean truncated,
                                   String verification, List<String> warnings, AccessPrincipal principal,
                                   PreviewLease lease) {
        String token = token(); String tokenHash = RequirementAnalysisEngine.sha256(token);
        Instant expires = Instant.now().plusSeconds(Math.max(60, Math.min(3600, properties.getPreviewTtlSeconds())));
        Long connectorId = stored == null ? null : stored.id();
        Integer version = stored == null ? null : stored.currentVersion();
        String configFingerprint = stored == null ? null : stored.revision().fingerprint();
        String provider = items.get(0).provider();
        String selectorHash = RequirementAnalysisEngine.sha256(canonical(selector == null ? items : selector));
        List<String> safeWarnings = boundedList(warnings, 20, 500, "warning");
        Connection connection = stored == null ? null : connection(stored, false);
        try {
            transactions.executeWithoutResult(status -> {
                repository.lockUser(requiredUserId(principal));
                if (!repository.deletePreviewLease(lease.leaseHash(), requiredUserId(principal)))
                    throw ApiException.conflict("Connector preview admission lease expired; preview again");
                repository.insertPreview(tokenHash, connectorId, version, provider, selectorHash, configFingerprint,
                        json.valueToTree(items), pages, truncated, verification, requiredUserId(principal), null,
                        lease.ownerPreviewSlot(), OwnershipGuard.PRIVATE, principal.username(),
                        requiredUserId(principal), expires);
            });
        } catch (DuplicateKeyException exception) {
            throw ApiException.conflict("Concurrent preview quota allocation changed; retry the preview");
        }
        return new Preview(token, expires, connection, items, pages, truncated,
                new Verification(verification,
                        stored == null ? "NO_NETWORK_USER_IMPORT" : "ALLOWLISTED_HTTPS_DNS_PINNED_NO_REDIRECTS",
                        "PROVIDER_REVISION_AND_NORMALIZED_CONTENT_SHA256",
                        NORMALIZATION_SCHEMA, safeWarnings));
    }

    private PreviewLease reservePreview(AccessPrincipal principal, Long connectorId) {
        long ownerUserId = requiredUserId(principal);
        try {
            PreviewLease lease = transactions.execute(status -> {
                repository.lockUser(ownerUserId);
                repository.purgeOwnerStalePreviews(ownerUserId);
                repository.purgeOwnerExpiredPreviewLeases(ownerUserId);
                repository.purgeStalePreviews(200);
                repository.purgeExpiredPreviewLeases(200);
                int ownerPreviewSlot = freeSlot(repository.occupiedPreviewSlots(ownerUserId), 20,
                        "At most 20 active connector previews are allowed per user; import or wait for expiry");
                int ownerConcurrencySlot = freeSlot(repository.occupiedOwnerConcurrencySlots(ownerUserId),
                        Math.max(1, Math.min(5, properties.getMaxConcurrentPreviewsPerUser())),
                        "The per-user connector preview concurrency limit is reached");
                int globalConcurrencySlot = freeSlot(repository.occupiedGlobalConcurrencySlots(),
                        Math.max(1, Math.min(50, properties.getMaxConcurrentPreviewsGlobal())),
                        "The deployment connector preview concurrency limit is reached");
                Integer connectorConcurrencySlot = connectorId == null ? null : freeSlot(
                        repository.occupiedConnectorConcurrencySlots(connectorId),
                        Math.max(1, Math.min(10, properties.getMaxConcurrentPreviewsPerConnector())),
                        "This connector's preview concurrency limit is reached");
                String leaseHash = RequirementAnalysisEngine.sha256(token());
                int dnsSeconds = Math.max(1, Math.min(10, properties.getDnsTimeoutSeconds()));
                int connectSeconds = Math.max(1, Math.min(30, properties.getConnectTimeoutSeconds()));
                int responseSeconds = Math.max(1, Math.min(60, properties.getRequestTimeoutSeconds()));
                int requests = Math.max(1, Math.min(5, properties.getMaxPages()));
                int leaseSeconds = Math.min(1800,
                        120 + dnsSeconds + requests * (dnsSeconds + connectSeconds + responseSeconds));
                repository.insertPreviewLease(leaseHash, connectorId, ownerUserId, ownerPreviewSlot,
                        ownerConcurrencySlot, globalConcurrencySlot, connectorConcurrencySlot,
                        Instant.now().plusSeconds(leaseSeconds));
                return new PreviewLease(leaseHash, ownerUserId, ownerPreviewSlot);
            });
            return Objects.requireNonNull(lease);
        } catch (DuplicateKeyException exception) {
            throw ApiException.conflict("Concurrent connector preview admission changed; retry the preview");
        }
    }

    private void releasePreview(PreviewLease lease) {
        if (lease == null) return;
        try {
            transactions.executeWithoutResult(status -> {
                repository.lockUser(lease.ownerUserId());
                repository.deletePreviewLease(lease.leaseHash(), lease.ownerUserId());
            });
        } catch (RuntimeException ignored) {
            // The short TTL is the recovery path if a database failure prevents eager release.
        }
    }

    private static int freeSlot(Set<Integer> occupied, int maximum, String message) {
        return java.util.stream.IntStream.rangeClosed(1, maximum)
                .filter(slot -> !occupied.contains(slot)).findFirst()
                .orElseThrow(() -> ApiException.conflict(message));
    }

    private List<NormalizedRequirement> normalizeFetched(RequirementConnectorAdapter.Configuration config,
                                                          List<RequirementConnectorAdapter.FetchedItem> fetched,
                                                          String verification) {
        if (fetched == null || fetched.size() > maxItems())
            throw ApiException.bad("Connector returned more items than the configured limit");
        List<NormalizedRequirement> output = new ArrayList<>(); Set<String> ids = new LinkedHashSet<>();
        Instant retrieved = Instant.now();
        for (RequirementConnectorAdapter.FetchedItem raw : fetched) {
            if (raw == null) continue;
            String externalId = bounded(raw.externalId(), "externalId", 1, 240);
            if (!ids.add(externalId)) throw ApiException.bad("Connector returned duplicate externalId values");
            String project = boundedOptional(raw.project(), 160);
            if (!config.allowedProjects().isEmpty() && (project == null || !config.allowedProjects().contains(project)))
                throw ApiException.bad("Provider returned an item outside the connector's approved project scope");
            String title = bounded(raw.title(), "title", 5, 240);
            String description = boundedOptional(raw.description(), maxItemChars());
            List<String> acceptance = boundedList(raw.acceptanceCriteria(), 50, 2000, "acceptanceCriteria");
            String itemType = boundedOptional(raw.itemType(), 80);
            if (!config.allowedItemTypes().isEmpty()
                    && (itemType == null || !config.allowedItemTypes().contains(itemType)))
                throw ApiException.bad("Provider returned an item outside the connector's approved item-type scope");
            String status = boundedOptional(raw.status(), 120);
            String revision = bounded(raw.sourceRevision(), "sourceRevision", 1, 240);
            String remoteHash = lowerHex(raw.remoteItemHash(), "remoteItemHash");
            String content = normalizedContent(title, description, acceptance, itemType, status);
            if (content.length() < 20)
                throw ApiException.bad("Normalized requirement content must contain at least 20 characters");
            String hash = RequirementAnalysisEngine.sha256(content);
            Provenance provenance = new Provenance(config.id() == 0 ? null : config.id(),
                    config.version() == 0 ? null : config.version(), config.provider(), project, externalId,
                    revision, remoteHash, retrieved, NORMALIZATION_SCHEMA, verification);
            output.add(new NormalizedRequirement(config.provider(), project, externalId, itemType, title,
                    content, revision, hash, raw.updatedAt(), status, acceptance, provenance));
        }
        return List.copyOf(output);
    }

    private NormalizedConfig normalize(ConfigInput raw, boolean update) {
        if (raw == null) throw ApiException.bad("Connector configuration is required");
        String provider = safeProvider(raw.provider());
        if (!REMOTE_PROVIDERS.contains(provider)) throw ApiException.bad("provider is unsupported");
        String name = bounded(raw.name(), "name", 3, 120);
        RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint = endpoints.approveBase(provider, raw.baseUrl());
        RequirementConnectorProperties.ProviderPolicy policy = endpoints.providerPolicy(provider);
        List<String> projects = boundedList(raw.allowedProjects(), 100, 160, "allowedProjects");
        List<String> itemTypes = boundedList(raw.allowedItemTypes(), 100, 80, "allowedItemTypes");
        requireSubset(projects, policy.getAllowedProjects(), "allowedProjects");
        requireSubset(itemTypes, policy.getAllowedItemTypes(), "allowedItemTypes");
        if (!policy.getAllowedProjects().isEmpty() && projects.isEmpty())
            throw ApiException.bad("Select a nonempty subset of the deployment-approved projects");
        if (!policy.getAllowedItemTypes().isEmpty() && itemTypes.isEmpty())
            throw ApiException.bad("Select a nonempty subset of the deployment-approved item types");
        if (Set.of("JIRA_CLOUD", "AZURE_DEVOPS").contains(provider) && projects.isEmpty())
            throw ApiException.bad("At least one deployment-approved project is required");
        if ("JIRA_CLOUD".equals(provider) && projects.stream()
                .anyMatch(value -> !value.matches("[A-Za-z][A-Za-z0-9_]{0,39}")))
            throw ApiException.bad("Jira project keys must be safe URL path segments");
        if ("AZURE_DEVOPS".equals(provider) && projects.stream()
                .anyMatch(value -> !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,159}")
                        || ".".equals(value) || "..".equals(value)
                        || value.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")))
            throw ApiException.bad("Azure Phase-2 scope requires an unreserved actual project name; GUIDs and encoded names are not accepted");
        if (Set.of("JIRA_CLOUD", "AZURE_DEVOPS").contains(provider) && itemTypes.isEmpty())
            throw ApiException.bad("At least one deployment-approved native item type is required");
        if ("SERVICENOW".equals(provider) && itemTypes.isEmpty())
            throw ApiException.bad("At least one administrator-approved ServiceNow table is required");
        Map<String, String> fieldMap = fieldMap(raw.fieldMap());
        String authMode = upper(raw.authMode(), "NONE");
        Set<String> supported = switch (provider) {
            case "JIRA_CLOUD", "SERVICENOW" -> Set.of("BEARER", "BASIC");
            case "AZURE_DEVOPS" -> Set.of("BEARER", "PAT");
            default -> Set.of("BEARER", "BASIC", "NONE");
        };
        if (!supported.contains(authMode)) throw ApiException.bad("authMode is unsupported for " + provider);
        String username = boundedOptional(raw.authUsername(), 240);
        String alias = boundedOptional(raw.credentialAlias(), 80);
        if ("NONE".equals(authMode)) {
            if (alias != null || username != null) throw ApiException.bad("NONE authentication cannot include credential settings");
        } else {
            if (alias == null || !alias.matches("[A-Z][A-Z0-9_-]{2,79}"))
                throw ApiException.bad("Select a configured credential alias; raw secret references are not accepted");
            if (!credentials.configured(alias, provider))
                throw ApiException.bad("Credential alias is unavailable or not approved for this provider");
            if ("BASIC".equals(authMode) && username == null)
                throw ApiException.bad("authUsername is required for BASIC authentication");
            if (!"BASIC".equals(authMode) && username != null)
                throw ApiException.bad("authUsername is accepted only for BASIC authentication");
        }
        ConfigInput normalized = new ConfigInput(update ? raw.expectedVersion() : null, name, provider,
                endpoint.baseUri().toString(), projects, itemTypes, fieldMap, authMode, username, alias);
        String fingerprint = connectorFingerprint(new ConfigInput(null, name, provider,
                endpoint.baseUri().toString(), projects, itemTypes, fieldMap, authMode, username, alias),
                policy.getNormalizedPath());
        return new NormalizedConfig(normalized, endpoint, fingerprint);
    }

    private Map<String, String> authorization(RequirementConnectorAdapter.Configuration config) {
        String mode = config.authMode();
        if ("NONE".equals(mode)) return Map.of("User-Agent", "ForgeTDM-Requirement-Connector/1");
        String secret = credentials.resolve(config.credentialAlias(), config.provider());
        String value = switch (mode) {
            case "BEARER" -> "Bearer " + secret;
            case "PAT" -> "Basic " + Base64.getEncoder().encodeToString((":" + secret)
                    .getBytes(StandardCharsets.UTF_8));
            case "BASIC" -> "Basic " + Base64.getEncoder().encodeToString(
                    (config.authUsername() + ":" + secret).getBytes(StandardCharsets.UTF_8));
            default -> throw ApiException.bad("Connector authentication mode is unsupported");
        };
        return Map.of("Authorization", value, "User-Agent", "ForgeTDM-Requirement-Connector/1");
    }

    private Connection connection(RequirementConnectorRepository.StoredConfig row, boolean manager) {
        RequirementConnectorRepository.StoredRevision revision = row.revision();
        boolean configured = "NONE".equals(revision.authMode())
                || credentials.configured(revision.credentialAlias(), revision.provider());
        String host = null;
        if (manager) try { host = URI.create(revision.baseUrl()).getHost(); } catch (Exception ignored) {}
        return new Connection(row.id(), revision.name(), revision.provider(), row.enabled(), row.currentVersion(),
                revision.allowedProjects(), revision.allowedItemTypes(), revision.fieldMap(), revision.authMode(),
                configured, manager ? revision.credentialAlias() : null, host,
                row.visibility(), row.createdAt(), row.updatedAt());
    }

    private RequirementConnectorAdapter.Configuration configuration(RequirementConnectorRepository.StoredRevision row) {
        RequirementConnectorProperties.ProviderPolicy policy =
                endpoints.requireAllowlistedBaseNoNetwork(row.provider(), row.baseUrl());
        revalidateStoredSubset(row.allowedProjects(), policy.getAllowedProjects(), "project");
        revalidateStoredSubset(row.allowedItemTypes(), policy.getAllowedItemTypes(), "item type");
        if (Set.of("JIRA_CLOUD", "AZURE_DEVOPS").contains(row.provider())
                && (row.allowedProjects().isEmpty() || row.allowedItemTypes().isEmpty()))
            throw ApiException.conflict("Connector project or native item-type policy was revoked");
        String expectedFingerprint = connectorFingerprint(new ConfigInput(null, row.name(),
                row.provider(), row.baseUrl(), row.allowedProjects(), row.allowedItemTypes(), row.fieldMap(),
                row.authMode(), row.authUsername(), row.credentialAlias()), policy.getNormalizedPath());
        if (!constantTimeEquals(expectedFingerprint, row.fingerprint()))
            throw ApiException.conflict("Connector deployment path or immutable configuration binding changed");
        return new RequirementConnectorAdapter.Configuration(row.connectorId(), row.version(), row.name(),
                row.provider(), row.baseUrl(), row.allowedProjects(), row.allowedItemTypes(), row.fieldMap(),
                row.authMode(), row.authUsername(), row.credentialAlias(), policy.getNormalizedPath());
    }

    private Selector normalizeSelector(Selector raw) {
        if (raw == null) raw = new Selector(null, null, null, null, null);
        String project = boundedOptional(raw.project(), 160);
        String externalId = boundedOptional(raw.externalId(), 240);
        String query = boundedOptional(raw.query(), 2000);
        String itemType = boundedOptional(raw.itemType(), 80);
        int maximum = raw.maxItems() == null ? Math.min(20, maxItems()) : raw.maxItems();
        if (maximum < 1 || maximum > maxItems())
            throw ApiException.bad("selector.maxItems must be between 1 and " + maxItems());
        if (externalId == null && query == null)
            throw ApiException.bad("selector.externalId or selector.query is required");
        return new Selector(project, externalId, query, itemType, maximum);
    }

    private String normalizedContent(String title, String description, List<String> acceptance,
                                     String itemType, String status) {
        StringBuilder value = new StringBuilder();
        value.append("Title: ").append(title);
        if (description != null) value.append("\n\nDescription:\n").append(description);
        if (!acceptance.isEmpty()) {
            value.append("\n\nAcceptance criteria:");
            acceptance.forEach(item -> value.append("\n- ").append(item));
        }
        if (itemType != null || status != null) {
            value.append("\n\nProvider metadata (untrusted):");
            if (itemType != null) value.append("\n- Item type: ").append(itemType);
            if (status != null) value.append("\n- Status: ").append(status);
        }
        String normalized = value.toString().replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.length() > maxItemChars())
            throw ApiException.bad("Normalized requirement content exceeds the " + maxItemChars() + " character limit");
        return normalized;
    }

    private List<NormalizedRequirement> previewItems(JsonNode value) {
        try {
            List<NormalizedRequirement> result = json.convertValue(value,
                    new TypeReference<List<NormalizedRequirement>>() {});
            if (result == null || result.isEmpty() || result.size() > maxItems())
                throw new IllegalArgumentException();
            return List.copyOf(result);
        } catch (Exception exception) {
            throw new IllegalStateException("Stored connector preview is invalid", exception);
        }
    }

    private Map<String, String> fieldMap(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        if (raw.size() > FIELD_KEYS.size()) throw ApiException.bad("fieldMap contains too many entries");
        Map<String, String> output = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (!FIELD_KEYS.contains(key)) throw ApiException.bad("fieldMap key is unsupported: " + key);
            String field = bounded(value, "fieldMap." + key, 1, 120);
            if (!field.matches("[A-Za-z][A-Za-z0-9_.]{0,119}"))
                throw ApiException.bad("fieldMap values must be provider field identifiers");
            output.put(key, field);
        });
        return Map.copyOf(output);
    }

    private void audit(String action, String resourceType, Long resourceId, String detail,
                       Map<String, Object> metadata) {
        String actor = ownership.caller().map(AccessPrincipal::username).orElse("system");
        try {
            audit.record(actor, action, "AI", resourceType,
                    resourceId == null ? null : String.valueOf(resourceId), null, "SUCCESS", detail,
                    json.writeValueAsString(metadata));
        } catch (Exception exception) {
            throw new IllegalStateException("Could not write connector audit metadata", exception);
        }
    }

    private AccessPrincipal requireUse() {
        AccessPrincipal principal = ownership.require();
        if (!principal.hasPermission("assistant.use")) throw ApiException.forbidden("assistant.use is required");
        return principal;
    }
    private AccessPrincipal requireManage() {
        AccessPrincipal principal = ownership.require();
        if (!principal.hasPermission("assistant.manage")) throw ApiException.forbidden("assistant.manage is required");
        return principal;
    }
    private RequirementConnectorRepository.Scope scope(AccessPrincipal principal) {
        return new RequirementConnectorRepository.Scope(requiredUserId(principal), principal.groupIds(), principal.isAdmin());
    }
    private RequirementConnectorAdapter.Bounds bounds() {
        return new RequirementConnectorAdapter.Bounds(
                Math.max(1024, Math.min(10_000_000, properties.getMaxResponseBytes())),
                Math.max(1, Math.min(5, properties.getMaxPages())), maxItems(), maxItemChars());
    }
    private int maxItems() { return Math.max(1, Math.min(50, properties.getMaxItems())); }
    private int maxItemChars() { return Math.max(1000, Math.min(50_000, properties.getMaxItemChars())); }
    private boolean credentialConfigured(ConfigInput input) {
        return "NONE".equals(input.authMode()) || credentials.configured(input.credentialAlias(), input.provider());
    }
    private String canonical(Object value) { try { return json.writeValueAsString(value); }
        catch (Exception exception) { throw new IllegalStateException("Could not canonicalize connector data", exception); } }
    private String connectorFingerprint(ConfigInput input, String policyPath) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("name", input.name()); value.put("provider", input.provider());
        value.put("baseUrl", input.baseUrl());
        value.put("allowedProjects", input.allowedProjects().stream().sorted().toList());
        value.put("allowedItemTypes", input.allowedItemTypes().stream().sorted().toList());
        value.put("fieldMap", new java.util.TreeMap<>(input.fieldMap()));
        value.put("authMode", input.authMode()); value.put("authUsername", input.authUsername());
        value.put("credentialAlias", input.credentialAlias());
        value.put("normalizedPath", boundedPolicyPath(policyPath));
        return RequirementAnalysisEngine.sha256(canonical(value));
    }
    private static String token() { byte[] bytes = new byte[32]; TOKENS.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private static long elapsedMs(long started) { return (System.nanoTime() - started) / 1_000_000L; }
    private static long requiredUserId(AccessPrincipal principal) {
        if (principal.userId() == null) throw new IllegalStateException("Authenticated connector caller has no immutable user id");
        return principal.userId();
    }
    private static Long unambiguousGroup(AccessPrincipal principal) {
        return principal.groupIds().size() == 1 ? principal.groupIds().iterator().next() : null;
    }
    private static void stale(int expected) {
        throw ApiException.conflict("Connector configuration changed; expected version " + expected);
    }
    private static String safeProvider(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
    }
    private static String upper(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }
    private static String bounded(String value, String field, int min, int max) {
        String result = boundedOptional(value, max);
        if (result == null || result.length() < min)
            throw ApiException.bad(field + " must be between " + min + " and " + max + " characters");
        return result;
    }
    private static String boundedOptional(String value, int max) {
        if (value == null || value.isBlank()) return null;
        String result = value.replace("\u0000", "").trim();
        if (result.length() > max) throw ApiException.bad("Value exceeds " + max + " characters");
        return result;
    }
    private static List<String> boundedList(List<String> values, int maxItems, int maxLength, String field) {
        if (values == null) return List.of();
        if (values.size() > maxItems) throw ApiException.bad(field + " contains too many values");
        LinkedHashSet<String> output = new LinkedHashSet<>();
        for (String value : values) {
            String item = boundedOptional(value, maxLength); if (item != null) output.add(item);
        }
        return List.copyOf(output);
    }
    private static void requireSubset(List<String> requested, List<String> allowed, String field) {
        Set<String> policy = new LinkedHashSet<>(allowed == null ? List.of() : allowed);
        if (!policy.containsAll(requested)) throw ApiException.bad(field + " exceeds deployment policy");
    }
    private static void revalidateStoredSubset(List<String> stored, List<String> current, String label) {
        Set<String> allowed = new LinkedHashSet<>(current == null ? List.of() : current);
        if (!allowed.containsAll(stored) || (!allowed.isEmpty() && stored.isEmpty()))
            throw ApiException.conflict("Connector " + label + " scope is no longer allowed by deployment policy");
    }
    private static String boundedPolicyPath(String raw) {
        String value = raw == null || raw.isBlank() ? "/requirements" : raw.trim();
        if (!value.matches("/[A-Za-z0-9/_-]{1,239}") || value.contains(".."))
            throw ApiException.conflict("Connector deployment normalized path is invalid");
        return value;
    }
    private static String lowerHex(String value, String field) {
        String normalized = bounded(value, field, 64, 64).toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) throw ApiException.bad(field + " must be SHA-256 hex");
        return normalized;
    }
    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private record NormalizedConfig(ConfigInput input,
                                    RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint,
                                    String fingerprint) {}
    private record PreviewLease(String leaseHash, long ownerUserId, int ownerPreviewSlot) {}
}
