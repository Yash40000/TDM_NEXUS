'use client';

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { apiFetch, apiPost, apiPut } from '@/lib/api';
import { keys } from '@/lib/keys';
import type {
  RequirementAiMode,
  RequirementAiOption,
  RequirementAnalysisRequest,
  RequirementClarificationRequest,
  RequirementConnectorCapability,
  RequirementConnectorCatalog,
  RequirementConnectorConfiguration,
  RequirementConnectorImportRequest,
  RequirementConnectorPreview,
  RequirementConnectorPreviewItem,
  RequirementConnectorProvider,
  RequirementConnectorSummary,
  RequirementConnectorValidation,
  RequirementCreateRequest,
  RequirementDetail,
  RequirementFeedbackRequest,
  RequirementFulfillment,
  RequirementFulfillmentArtifact,
  RequirementFulfillmentCreateRequest,
  RequirementNormalizedImportItem,
  RequirementSummary
} from './requirement-types';
import { DETERMINISTIC_REQUIREMENT_AI_OPTION } from './requirement-types';

const BASE = '/api/agent/requirements';
const CONNECTOR_BASE = `${BASE}/connectors`;

const fulfillmentKeys = {
  list: (requirementId: number | null) => ['agent', 'requirements', requirementId, 'fulfillments'] as const,
  detail: (requirementId: number | null, fulfillmentId: string | number | null) =>
    ['agent', 'requirements', requirementId, 'fulfillments', fulfillmentId] as const,
  artifacts: (requirementId: number | null, fulfillmentId: string | number | null) =>
    ['agent', 'requirements', requirementId, 'fulfillments', fulfillmentId, 'artifacts'] as const
};

export function useRequirementList(enabled: boolean) {
  return useQuery({
    queryKey: keys.ai.requirements,
    queryFn: () => apiFetch<RequirementSummary[]>(BASE),
    enabled,
    refetchInterval: 10_000
  });
}

export function useRequirementDetail(id: number | null, enabled: boolean) {
  return useQuery({
    queryKey: keys.ai.requirement(id),
    queryFn: () => apiFetch<RequirementDetail>(`${BASE}/${id}`),
    enabled: enabled && Boolean(id),
    refetchInterval: (query) => String((query.state.data as RequirementDetail | undefined)?.status || '').toUpperCase() === 'ANALYZING' ? 2_000 : false
  });
}

export function useRequirementFulfillments(requirementId: number | null, enabled: boolean) {
  return useQuery({
    queryKey: fulfillmentKeys.list(requirementId),
    queryFn: () => apiFetch<RequirementFulfillment[]>(`${BASE}/${requirementId}/fulfillments`),
    enabled: enabled && Boolean(requirementId)
  });
}

export function useRequirementFulfillment(
  requirementId: number | null,
  fulfillmentId: string | number | null,
  enabled: boolean
) {
  return useQuery({
    queryKey: fulfillmentKeys.detail(requirementId, fulfillmentId),
    queryFn: () => apiFetch<RequirementFulfillment>(`${BASE}/${requirementId}/fulfillments/${encodeURIComponent(String(fulfillmentId))}`),
    enabled: enabled && Boolean(requirementId) && fulfillmentId != null,
    refetchInterval: (query) => fulfillmentIsLive((query.state.data as RequirementFulfillment | undefined)?.status) ? 2_000 : false
  });
}

export function useRequirementFulfillmentArtifacts(
  requirementId: number | null,
  fulfillmentId: string | number | null,
  enabled: boolean,
  fulfillmentStatus?: string | null
) {
  return useQuery({
    queryKey: fulfillmentKeys.artifacts(requirementId, fulfillmentId),
    queryFn: async () => normalizeFulfillmentArtifacts(await apiFetch<unknown>(
      `${BASE}/${requirementId}/fulfillments/${encodeURIComponent(String(fulfillmentId))}/artifacts`
    )),
    enabled: enabled && Boolean(requirementId) && fulfillmentId != null,
    refetchInterval: (query) => query.state.data?.length || fulfillmentIsTerminal(fulfillmentStatus) ? false : 2_000,
    retry: false
  });
}

export function useRequirementFulfillmentActions() {
  const client = useQueryClient();
  const refresh = async (requirementId: number, fulfillment?: RequirementFulfillment) => {
    await client.invalidateQueries({ queryKey: fulfillmentKeys.list(requirementId) });
    if (fulfillment?.id != null) {
      client.setQueryData(fulfillmentKeys.detail(requirementId, fulfillment.id), fulfillment);
      await client.invalidateQueries({ queryKey: fulfillmentKeys.artifacts(requirementId, fulfillment.id) });
    }
    await client.invalidateQueries({ queryKey: keys.ai.requirement(requirementId) });
  };
  const create = useMutation({
    mutationFn: ({ requirementId, body }: { requirementId: number; body: RequirementFulfillmentCreateRequest }) =>
      apiPost<RequirementFulfillment>(`${BASE}/${requirementId}/fulfillments`, body),
    onSuccess: (fulfillment, variables) => refresh(variables.requirementId, fulfillment)
  });
  const launch = useMutation({
    mutationFn: ({ requirementId, fulfillmentId }: { requirementId: number; fulfillmentId: string | number }) =>
      apiPost<RequirementFulfillment>(
        `${BASE}/${requirementId}/fulfillments/${encodeURIComponent(String(fulfillmentId))}/launch`,
        {}
      ),
    onSuccess: (fulfillment, variables) => refresh(variables.requirementId, fulfillment)
  });
  return { create, launch };
}

function fulfillmentIsLive(status?: string | null) {
  return ['SUBMITTED', 'RUNNING'].includes(String(status || '').toUpperCase());
}

function fulfillmentIsTerminal(status?: string | null) {
  return ['COMPLETED', 'FAILED'].includes(String(status || '').toUpperCase());
}

function normalizeFulfillmentArtifacts(value: unknown): RequirementFulfillmentArtifact[] {
  if (Array.isArray(value)) return value.filter(isObject) as RequirementFulfillmentArtifact[];
  const root = objectValue(value);
  return arrayValue(root.items || root.artifacts).filter(isObject) as RequirementFulfillmentArtifact[];
}

export function useRequirementAiOptions(enabled: boolean) {
  return useQuery({
    queryKey: keys.ai.requirementAiOptions,
    queryFn: async () => normalizeAiOptions(await apiFetch<unknown>(`${BASE}/ai-options`)),
    enabled,
    staleTime: 60_000,
    placeholderData: [DETERMINISTIC_REQUIREMENT_AI_OPTION]
  });
}

export function useRequirementConnectorCatalog(enabled: boolean) {
  return useQuery({
    queryKey: keys.ai.requirementConnectorCatalog,
    queryFn: async () => normalizeConnectorCatalog(await apiFetch<unknown>(`${CONNECTOR_BASE}/catalog`)),
    enabled,
    staleTime: 60_000
  });
}

export function useRequirementConnectors(enabled: boolean) {
  return useQuery({
    queryKey: keys.ai.requirementConnectors,
    queryFn: async () => normalizeConnectorList(await apiFetch<unknown>(CONNECTOR_BASE)),
    enabled,
    staleTime: 30_000
  });
}

export function useRequirementActions() {
  const client = useQueryClient();
  const refresh = async (detail?: RequirementDetail) => {
    await client.invalidateQueries({ queryKey: keys.ai.requirements });
    if (detail?.id) await client.invalidateQueries({ queryKey: keys.ai.requirement(detail.id) });
  };

  const create = useMutation({
    mutationFn: (body: RequirementCreateRequest) => apiPost<RequirementDetail>(BASE, body),
    onSuccess: refresh
  });
  const analyze = useMutation({
    mutationFn: ({ id, body }: { id: number; body: RequirementAnalysisRequest }) =>
      apiPost<RequirementDetail>(`${BASE}/${id}/analyze`, body),
    onSuccess: refresh
  });
  const clarify = useMutation({
    mutationFn: ({ id, body }: { id: number; body: RequirementClarificationRequest }) =>
      apiPost<RequirementDetail>(`${BASE}/${id}/clarify`, body),
    onSuccess: refresh
  });
  const approve = useMutation({
    mutationFn: ({ id, expectedRevisionNo }: { id: number; expectedRevisionNo: number }) =>
      apiPost<RequirementDetail>(`${BASE}/${id}/approve`, { expectedRevisionNo }),
    onSuccess: refresh
  });
  const reject = useMutation({
    mutationFn: ({ id, expectedRevisionNo, reason }: { id: number; expectedRevisionNo: number; reason: string }) =>
      apiPost<RequirementDetail>(`${BASE}/${id}/reject`, { expectedRevisionNo, reason }),
    onSuccess: refresh
  });
  const feedback = useMutation({
    mutationFn: ({ id, body }: { id: number; body: RequirementFeedbackRequest }) =>
      apiPost<unknown>(`${BASE}/${id}/feedback`, body),
    onSuccess: async (_, variables) => {
      await client.invalidateQueries({ queryKey: keys.ai.requirements });
      await client.invalidateQueries({ queryKey: keys.ai.requirement(variables.id) });
    }
  });

  return { create, analyze, clarify, approve, reject, feedback };
}

function normalizeAiOptions(value: unknown): RequirementAiOption[] {
  const root = objectValue(value);
  const values = Array.isArray(value) ? value : arrayValue(root.options || root.providers || root.items);
  const normalized = values.map(normalizeAiOption).filter((item): item is RequirementAiOption => Boolean(item));
  const deduplicated = normalized.filter((item, index) => normalized.findIndex((candidate) => candidate.id === item.id) === index);
  const hasDeterministic = deduplicated.some((item) => item.mode === 'DETERMINISTIC');
  return hasDeterministic ? deduplicated : [DETERMINISTIC_REQUIREMENT_AI_OPTION, ...deduplicated];
}

function normalizeAiOption(value: unknown): RequirementAiOption | null {
  const item = objectValue(value);
  const id = textValue(item.id || item.providerId || item.provider);
  const mode = aiMode(item.mode || item.type);
  if (!id || !mode) return null;
  const model = optionalText(item.model || item.modelName);
  return {
    id,
    label: textValue(item.label || item.name) || id,
    model,
    mode,
    available: item.available !== false && item.selectable !== false && item.enabled !== false && item.reachable !== false,
    requiresEgressConsent: mode === 'HOSTED_TEST' || item.requiresEgressConsent === true || item.consentRequired === true,
    description: optionalText(item.description || item.detail)
  };
}

function aiMode(value: unknown): RequirementAiMode | null {
  const mode = textValue(value).toUpperCase().replaceAll('-', '_').replaceAll(' ', '_');
  if (mode === 'DETERMINISTIC' || mode === 'NONE') return 'DETERMINISTIC';
  if (mode === 'LOCAL_PRIVATE' || mode === 'LOCAL') return 'LOCAL_PRIVATE';
  if (mode === 'HOSTED_TEST' || mode === 'HOSTED' || mode === 'ONLINE') return 'HOSTED_TEST';
  return null;
}

export function useRequirementConnectorActions() {
  const client = useQueryClient();
  const refreshConnectors = async () => {
    await client.invalidateQueries({ queryKey: keys.ai.requirementConnectors });
    await client.invalidateQueries({ queryKey: keys.ai.requirementConnectorCatalog });
  };

  const validate = useMutation({
    mutationFn: async (body: RequirementConnectorConfiguration) =>
      normalizeConnectorValidation(await apiPost<unknown>(`${CONNECTOR_BASE}/validate`, body))
  });
  const create = useMutation({
    mutationFn: async (body: RequirementConnectorConfiguration) =>
      normalizeConnectorSummary(await apiPost<unknown>(CONNECTOR_BASE, body)),
    onSuccess: refreshConnectors
  });
  const update = useMutation({
    mutationFn: async ({ id, body }: { id: string | number; body: RequirementConnectorConfiguration }) =>
      normalizeConnectorSummary(await apiPut<unknown>(`${CONNECTOR_BASE}/${encodeURIComponent(String(id))}`, body)),
    onSuccess: refreshConnectors
  });
  const disable = useMutation({
    mutationFn: async ({ id, expectedVersion }: { id: string | number; expectedVersion: number }) =>
      normalizeConnectorSummary(await apiPost<unknown>(`${CONNECTOR_BASE}/${encodeURIComponent(String(id))}/disable`, { expectedVersion })),
    onSuccess: refreshConnectors
  });
  const preview = useMutation({
    mutationFn: async ({ id, selector }: { id: string | number; selector: Record<string, unknown> }) =>
      normalizeConnectorPreview(await apiPost<unknown>(`${CONNECTOR_BASE}/${encodeURIComponent(String(id))}/preview`, { selector }))
  });
  const normalizedPreview = useMutation({
    mutationFn: async (items: RequirementNormalizedImportItem[]) =>
      normalizeConnectorPreview(await apiPost<unknown>(`${CONNECTOR_BASE}/normalized/preview`, { items }))
  });
  const importRequirement = useMutation({
    mutationFn: (request: RequirementConnectorImportRequest) =>
      apiPost<RequirementDetail[]>(`${CONNECTOR_BASE}/import`, request),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: keys.ai.requirements });
    }
  });

  return { validate, create, update, disable, preview, normalizedPreview, importRequirements: importRequirement };
}

function normalizeConnectorCatalog(value: unknown): RequirementConnectorCatalog {
  const root = objectValue(value);
  const providerValues = Array.isArray(value) ? value : arrayValue(root.providers || root.items || root.catalog);
  return {
    providers: providerValues.map(normalizeConnectorCapability).filter((item): item is RequirementConnectorCapability => Boolean(item))
  };
}

function normalizeConnectorList(value: unknown): RequirementConnectorSummary[] {
  const root = objectValue(value);
  const values = Array.isArray(value) ? value : arrayValue(root.connectors || root.items || root.content);
  return values.map(normalizeConnectorSummary).filter((item): item is RequirementConnectorSummary => Boolean(item));
}

function normalizeConnectorSummary(value: unknown): RequirementConnectorSummary {
  const item = objectValue(value);
  const provider = connectorProvider(item.provider || item.type || item.providerType);
  const id = stringOrNumber(item.id || item.connectorId);
  if (!provider || id == null) throw new Error('The connector response did not include a supported provider and identifier.');
  return {
    id,
    provider,
    name: textValue(item.name || item.label) || `${providerLabel(provider)} connection`,
    enabled: item.enabled !== false,
    version: optionalNumber(item.version) || 0,
    allowedProjects: stringArray(item.allowedProjects),
    allowedItemTypes: stringArray(item.allowedItemTypes),
    fieldMap: stringMap(item.fieldMap),
    authMode: textValue(item.authMode) || 'NONE',
    credentialConfigured: item.credentialConfigured === true,
    credentialAlias: optionalText(item.credentialAlias),
    endpointHost: optionalText(item.endpointHost),
    visibility: optionalText(item.visibility),
    createdAt: optionalText(item.createdAt),
    updatedAt: optionalText(item.updatedAt)
  };
}

function normalizeConnectorCapability(value: unknown): RequirementConnectorCapability | null {
  const item = objectValue(value);
  const provider = connectorProvider(item.provider || item.type || item.id || item.value);
  if (!provider) return null;
  return {
    provider,
    label: textValue(item.label || item.name) || providerLabel(provider),
    description: textValue(item.description),
    remote: item.remote === true,
    configured: Boolean(item.configured),
    supportsExternalId: item.supportsExternalId === true,
    supportsQuery: item.supportsQuery === true,
    requiresProject: item.requiresProject === true,
    supportsItemType: item.supportsItemType === true,
    authModes: stringArray(item.authModes),
    selectorFields: stringArray(item.selectorFields),
    credentialAliases: stringArray(item.credentialAliases),
    maxPreviewItems: optionalNumber(item.maxPreviewItems) || 10,
    manualCreatePath: optionalText(item.manualCreatePath)
  };
}

function normalizeConnectorValidation(value: unknown): RequirementConnectorValidation {
  const item = objectValue(value);
  const errors = stringArray(item.errors || item.blockers);
  return {
    valid: item.valid === true,
    provider: textValue(item.provider),
    normalizedEndpointHost: optionalText(item.normalizedEndpointHost),
    credentialConfigured: item.credentialConfigured === true,
    errors,
    warnings: stringArray(item.warnings),
    capabilities: Object.keys(objectValue(item.capabilities)).length ? normalizeConnectorCapability(item.capabilities) : null
  };
}

function normalizeConnectorPreview(value: unknown): RequirementConnectorPreview {
  const root = objectValue(value);
  const verificationValue = root.verification;
  const verification = typeof verificationValue === 'string'
    ? { status: verificationValue }
    : objectValue(verificationValue);
  return {
    previewToken: textValue(root.previewToken),
    expiresAt: textValue(root.expiresAt),
    connector: Object.keys(objectValue(root.connector)).length ? normalizeConnectorSummary(root.connector) : null,
    items: arrayValue(root.items || root.requirements).map(normalizePreviewItem),
    pagesFetched: optionalNumber(root.pagesFetched) || 0,
    truncated: Boolean(root.truncated),
    verification: {
      status: textValue(verification.status || root.verificationStatus) || 'UNVERIFIED',
      endpointPolicy: optionalText(verification.endpointPolicy),
      revisionProof: optionalText(verification.revisionProof),
      normalizationSchema: optionalText(verification.normalizationSchema),
      warnings: stringArray(verification.warnings)
    }
  };
}

function normalizePreviewItem(value: unknown): RequirementConnectorPreviewItem {
  const item = objectValue(value);
  return {
    provider: textValue(item.provider) || 'EXTERNAL',
    project: optionalText(item.project),
    externalId: textValue(item.externalId || item.id),
    itemType: optionalText(item.itemType || item.type),
    title: textValue(item.title) || 'Untitled external requirement',
    content: textValue(item.content || item.description),
    sourceRevision: textValue(item.sourceRevision || item.revision),
    contentHash: textValue(item.contentHash || item.hash),
    updatedAt: optionalText(item.updatedAt),
    status: optionalText(item.status),
    acceptanceCriteria: stringArray(item.acceptanceCriteria),
    provenance: Object.keys(objectValue(item.provenance)).length ? objectValue(item.provenance) : null
  };
}

function connectorProvider(value: unknown): RequirementConnectorProvider | null {
  const normalized = String(value || '').trim().toUpperCase().replaceAll('-', '_').replaceAll(' ', '_');
  if (normalized === 'JIRA' || normalized === 'JIRA_CLOUD') return 'JIRA_CLOUD';
  if (normalized === 'AZURE' || normalized === 'AZURE_DEVOPS' || normalized === 'ADO') return 'AZURE_DEVOPS';
  if (normalized === 'SERVICE_NOW' || normalized === 'SERVICENOW') return 'SERVICENOW';
  if (normalized === 'GENERIC' || normalized === 'GENERIC_API' || normalized === 'GENERIC_REST') return 'GENERIC_REST';
  if (normalized === 'NORMALIZED' || normalized === 'NORMALIZED_API' || normalized === 'NORMALIZED_IMPORT') return 'NORMALIZED_IMPORT';
  if (normalized === 'MANUAL') return 'MANUAL';
  return null;
}

function providerLabel(provider: RequirementConnectorProvider) {
  return ({ JIRA_CLOUD: 'Jira Cloud', AZURE_DEVOPS: 'Azure DevOps', SERVICENOW: 'ServiceNow', GENERIC_REST: 'Generic REST API', NORMALIZED_IMPORT: 'Normalized JSON import', MANUAL: 'Manual entry' } as const)[provider];
}

function objectValue(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
}
function isObject(value: unknown): value is Record<string, unknown> { return Boolean(value) && typeof value === 'object' && !Array.isArray(value); }
function arrayValue(value: unknown): unknown[] { return Array.isArray(value) ? value : []; }
function textValue(value: unknown): string { return typeof value === 'string' ? value.trim() : value == null ? '' : String(value); }
function optionalText(value: unknown): string | null { return textValue(value) || null; }
function optionalNumber(value: unknown): number | null { const parsed = Number(value); return Number.isFinite(parsed) ? parsed : null; }
function stringOrNumber(value: unknown): string | number | null { return typeof value === 'number' || typeof value === 'string' && value.trim() ? value as string | number : null; }
function stringArray(value: unknown): string[] { return arrayValue(value).map(textValue).filter(Boolean); }
function stringMap(value: unknown): Record<string, string> { return Object.fromEntries(Object.entries(objectValue(value)).map(([key, entry]) => [key, textValue(entry)])); }
