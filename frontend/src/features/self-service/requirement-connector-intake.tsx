'use client';

import { useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import {
  Accordion, Alert, Badge, Button, Checkbox, Code, Divider, Group, Modal, NumberInput, Paper,
  ScrollArea, Select, SimpleGrid, Stack, TagsInput, Text, Textarea, TextInput,
  ThemeIcon, UnstyledButton
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconApi, IconArrowLeft, IconBraces, IconCheck, IconCloud, IconDownload,
  IconEdit, IconEye, IconLock, IconPlugConnected, IconSearch,
  IconSettings, IconShieldCheck
} from '@tabler/icons-react';

import { QueryErrorBanner } from '@/components/query-error-banner';
import {
  useRequirementConnectorActions,
  useRequirementConnectorCatalog,
  useRequirementConnectors
} from './requirement-hooks';
import type {
  RequirementConnectorCapability,
  RequirementConnectorConfiguration,
  RequirementConnectorPreview,
  RequirementConnectorPreviewItem,
  RequirementConnectorProvider,
  RequirementConnectorSelector,
  RequirementConnectorSummary,
  RequirementConnectorValidation,
  RequirementDetail,
  RequirementNormalizedImportItem
} from './requirement-types';

type PickerStep = 'providers' | 'connections' | 'selector' | 'normalized' | 'preview' | 'configure';

type ConnectorIntakeProps = {
  enabled: boolean;
  canManage: boolean;
  onManual?: () => void;
  onImported: (requirements: RequirementDetail[]) => void;
};

const PROVIDERS: RequirementConnectorCapability[] = [
  {
    provider: 'JIRA_CLOUD', label: 'Jira Cloud', remote: true, configured: false,
    supportsExternalId: true, supportsQuery: true, requiresProject: true, supportsItemType: true,
    authModes: ['BEARER', 'BASIC'], selectorFields: ['project', 'externalId', 'query', 'itemType'], credentialAliases: [], maxPreviewItems: 25,
    description: 'Import bounded epics and stories from a managed Jira Cloud connection.'
  },
  {
    provider: 'AZURE_DEVOPS', label: 'Azure DevOps', remote: true, configured: false,
    supportsExternalId: true, supportsQuery: true, requiresProject: true, supportsItemType: true,
    authModes: ['BEARER', 'PAT'], selectorFields: ['project', 'externalId', 'query', 'itemType'], credentialAliases: [], maxPreviewItems: 25,
    description: 'Preview work items from an allowlisted organization and project.'
  },
  {
    provider: 'SERVICENOW', label: 'ServiceNow', remote: true, configured: false,
    supportsExternalId: true, supportsQuery: true, requiresProject: false, supportsItemType: true,
    authModes: ['BASIC', 'BEARER'], selectorFields: ['externalId', 'query', 'itemType'], credentialAliases: [], maxPreviewItems: 25,
    description: 'Read requirements from an approved table with a bounded encoded query.'
  },
  {
    provider: 'GENERIC_REST', label: 'Generic REST API', remote: true, configured: false,
    supportsExternalId: true, supportsQuery: true, requiresProject: false, supportsItemType: true,
    authModes: ['BEARER', 'BASIC', 'NONE'], selectorFields: ['project', 'externalId', 'query', 'itemType'], credentialAliases: [], maxPreviewItems: 25,
    description: 'Import normalized requirements from a managed, allowlisted REST endpoint.'
  },
  {
    provider: 'NORMALIZED_IMPORT', label: 'Normalized JSON import', remote: false, configured: true,
    supportsExternalId: true, supportsQuery: false, requiresProject: false, supportsItemType: true,
    authModes: [], selectorFields: ['items'], credentialAliases: [], maxPreviewItems: 25,
    description: 'Preview provider-neutral JSON locally. It remains explicitly unverified.'
  }
];

export function RequirementConnectorIntake(props: ConnectorIntakeProps) {
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const [step, setStep] = useState<PickerStep>('providers');
  const [provider, setProvider] = useState<RequirementConnectorProvider | null>(null);
  const [connection, setConnection] = useState<RequirementConnectorSummary | null>(null);
  const [selector, setSelector] = useState<RequirementConnectorSelector>({ maxItems: 10 });
  const [preview, setPreview] = useState<RequirementConnectorPreview | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [configuration, setConfiguration] = useState<RequirementConnectorConfiguration>(() => emptyConfiguration('JIRA_CLOUD'));
  const [validation, setValidation] = useState<RequirementConnectorValidation | null>(null);
  const [normalizedJson, setNormalizedJson] = useState('');
  const [normalizedError, setNormalizedError] = useState<string | null>(null);

  const catalogQuery = useRequirementConnectorCatalog(props.enabled && opened);
  const connectorsQuery = useRequirementConnectors(props.enabled && opened);
  const actions = useRequirementConnectorActions();
  const capabilities = useMemo(() => PROVIDERS.map((fallback) => ({
    ...fallback,
    ...(catalogQuery.data?.providers.find((item) => item.provider === fallback.provider) || {})
  })), [catalogQuery.data?.providers]);
  const visibleProviders = capabilities.filter((item) => {
    const needle = search.trim().toLowerCase();
    return !needle || `${item.label} ${item.description || ''} ${item.selectorFields.join(' ')}`.toLowerCase().includes(needle);
  });
  const providerConnections = (connectorsQuery.data || []).filter((item) => item.provider === provider && item.enabled);
  const capability = capabilities.find((item) => item.provider === provider) || null;

  const openPicker = () => {
    resetPicker();
    setOpened(true);
  };
  const closePicker = () => {
    setOpened(false);
    resetPicker();
  };
  const resetPicker = () => {
    setSearch('');
    setStep('providers');
    setProvider(null);
    setConnection(null);
    setSelector({ maxItems: 10 });
    setPreview(null);
    setSelected([]);
    setValidation(null);
    setNormalizedJson('');
    setNormalizedError(null);
    actions.preview.reset();
    actions.normalizedPreview.reset();
    actions.validate.reset();
    actions.importRequirements.reset();
  };
  const chooseProvider = (next: RequirementConnectorProvider) => {
    setProvider(next);
    setConnection(null);
    setSelector({ maxItems: Math.min(10, capabilityFor(capabilities, next).maxPreviewItems || 10) });
    setStep(next === 'NORMALIZED_IMPORT' ? 'normalized' : 'connections');
  };
  const chooseConnection = (next: RequirementConnectorSummary) => {
    setConnection(next);
    setSelector({ project: next.allowedProjects[0] || undefined, itemType: next.allowedItemTypes[0] || undefined, maxItems: Math.min(10, capability?.maxPreviewItems || 10) });
    setPreview(null);
    setSelected([]);
    actions.preview.reset();
    setStep('selector');
  };
  const startConfiguration = () => {
    if (!provider || !props.canManage) return;
    setConfiguration(emptyConfiguration(provider));
    setValidation(null);
    actions.validate.reset();
    setStep('configure');
  };
  const validateConfiguration = async () => {
    if (!configurationReady(configuration)) return;
    try {
      const result = await actions.validate.mutateAsync(cleanConfiguration(configuration));
      setValidation(result);
      if (result.valid) notifications.show({ color: 'teal', title: 'Configuration is valid', message: 'The allowlist, provider fields, and credential reference passed validation.' });
    } catch (error) { notifyError('Configuration validation failed', error); }
  };
  const saveConfiguration = async () => {
    if (!validation?.valid || !configurationReady(configuration)) return;
    try {
      const created = await actions.create.mutateAsync(cleanConfiguration(configuration));
      notifications.show({ color: 'green', title: 'Managed connection saved', message: 'The credential value was not stored in or returned to the browser.' });
      setProvider(created.provider);
      chooseConnection(created);
    } catch (error) { notifyError('Managed connection could not be saved', error); }
  };
  const loadPreview = async () => {
    if (!connection || !capability || !selectorReady(selector, capability)) return;
    try {
      const result = await actions.preview.mutateAsync({ id: connection.id, selector: cleanSelector(selector) });
      setPreview(result);
      setSelected([]);
      setStep('preview');
    } catch (error) { notifyError('Requirement preview failed', error); }
  };
  const loadNormalizedPreview = async () => {
    try {
      const items = parseNormalizedItems(normalizedJson, capabilityFor(capabilities, 'NORMALIZED_IMPORT').maxPreviewItems);
      setNormalizedError(null);
      const result = await actions.normalizedPreview.mutateAsync(items);
      setPreview(result);
      setSelected([]);
      setStep('preview');
    } catch (error) {
      setNormalizedError(error instanceof Error ? error.message : String(error));
    }
  };
  const importSelected = async () => {
    if (!preview) return;
    const selections = preview.items.filter((item) => selected.includes(itemKey(item))).map((item) => ({
      externalId: item.externalId,
      sourceRevision: item.sourceRevision,
      contentHash: item.contentHash
    }));
    if (!selections.length) return;
    const request = {
      previewToken: preview.previewToken,
      selections
    };
    try {
      const requirements = await actions.importRequirements.mutateAsync(request);
      if (!requirements.length) throw new Error('The import completed without creating a requirement.');
      notifications.show({
        color: 'green',
        title: `${requirements.length} requirement${requirements.length === 1 ? '' : 's'} imported as Draft`,
        message: 'The atomic import pins every provider revision and content hash. No test-data execution was started.'
      });
      closePicker();
      props.onImported(requirements);
    } catch (error) { notifyError('Selected requirements could not be imported', error); }
  };

  return <>
    <Paper withBorder p="md" className="reqx-source-launch">
      <Group justify="space-between" align="center" wrap="wrap">
        <Group gap="sm"><ThemeIcon variant="light" size={38}><IconEdit size={19} /></ThemeIcon><div><Text fw={800}>Manual entry</Text><Text size="sm" c="dimmed">Type a new requirement below, or choose a managed work-system connection.</Text></div></Group>
        <Button variant="default" leftSection={<IconPlugConnected size={16} />} onClick={openPicker}>Browse requirement sources</Button>
      </Group>
    </Paper>

    <Modal opened={opened} onClose={closePicker} title="Choose a requirement source" size="xl" centered scrollAreaComponent={ScrollArea.Autosize}>
      <Stack gap="md">
        <QueryErrorBanner errors={[catalogQuery.error, connectorsQuery.error]} onRetry={() => Promise.all([catalogQuery.refetch(), connectorsQuery.refetch()])} title="Managed connector catalog could not be loaded" />
        {step !== 'providers' ? <Group justify="space-between"><Button variant="subtle" leftSection={<IconArrowLeft size={15} />} onClick={() => setStep(previousStep(step, provider))}>Back</Button>{provider ? <Badge variant="light">{providerLabel(provider)}</Badge> : null}</Group> : null}

        {step === 'providers' ? <ProviderPicker
          search={search}
          setSearch={setSearch}
          providers={visibleProviders}
          connections={connectorsQuery.data || []}
          onManual={() => { props.onManual?.(); closePicker(); }}
          onProvider={chooseProvider}
        /> : null}
        {step === 'connections' && provider ? <ConnectionPicker
          provider={provider}
          connections={providerConnections}
          loading={connectorsQuery.isLoading}
          canManage={props.canManage}
          onConfigure={startConfiguration}
          onChoose={chooseConnection}
        /> : null}
        {step === 'selector' && provider && connection ? <SelectorPanel
          provider={provider}
          connection={connection}
          capability={capabilityFor(capabilities, provider)}
          selector={selector}
          setSelector={setSelector}
          busy={actions.preview.isPending}
          error={actions.preview.error}
          onPreview={loadPreview}
        /> : null}
        {step === 'normalized' ? <NormalizedImportPanel
          value={normalizedJson}
          maxItems={capabilityFor(capabilities, 'NORMALIZED_IMPORT').maxPreviewItems}
          setValue={(value) => { setNormalizedJson(value); setNormalizedError(null); actions.normalizedPreview.reset(); }}
          error={normalizedError || actions.normalizedPreview.error?.message || null}
          busy={actions.normalizedPreview.isPending}
          onPreview={loadNormalizedPreview}
        /> : null}
        {step === 'preview' && preview ? <PreviewPanel
          preview={preview}
          selected={selected}
          setSelected={setSelected}
          busy={actions.importRequirements.isPending}
          error={actions.importRequirements.error}
          onImport={importSelected}
        /> : null}
        {step === 'configure' && provider ? <ConfigurationPanel
          provider={provider}
          capability={capabilityFor(capabilities, provider)}
          value={configuration}
          setValue={(next) => { setConfiguration(next); setValidation(null); actions.validate.reset(); }}
          validation={validation}
          validating={actions.validate.isPending}
          saving={actions.create.isPending}
          validateError={actions.validate.error}
          saveError={actions.create.error}
          onValidate={validateConfiguration}
          onSave={saveConfiguration}
        /> : null}
      </Stack>
    </Modal>
  </>;
}

function ProviderPicker({ search, setSearch, providers, connections, onManual, onProvider }: {
  search: string;
  setSearch: (value: string) => void;
  providers: RequirementConnectorCapability[];
  connections: RequirementConnectorSummary[];
  onManual: () => void;
  onProvider: (provider: RequirementConnectorProvider) => void;
}) {
  return <Stack gap="md">
    <TextInput autoFocus leftSection={<IconSearch size={16} />} placeholder="Search Jira, Azure DevOps, ServiceNow, generic API..." value={search} onChange={(event) => setSearch(event.currentTarget.value)} />
    <SimpleGrid cols={{ base: 1, sm: 2 }}>
      {!search.trim() || 'manual entry type paste'.includes(search.trim().toLowerCase()) ? <SourceOption icon={<IconEdit size={21} />} label="Manual entry" description="Always available. Type or paste a requirement without contacting an external system." badge="Available" onClick={onManual} /> : null}
      {providers.map((item) => {
        const configured = connections.filter((connection) => connection.provider === item.provider && connection.enabled).length;
        const badge = !item.remote ? 'Available' : configured ? `${configured} configured` : 'Setup required';
        return <SourceOption key={item.provider} icon={providerIcon(item.provider)} label={item.label} description={item.description || 'Managed requirement connector'} badge={badge} badgeColor={!item.remote || configured ? 'teal' : 'gray'} onClick={() => onProvider(item.provider)} />;
      })}
    </SimpleGrid>
    {!providers.length ? <Alert color="blue">No managed provider matches this search. Manual entry remains available.</Alert> : null}
    <Alert color="blue" icon={<IconShieldCheck size={17} />}>External content is treated as untrusted data. Preview is bounded and read-only; import revalidates its short-lived token, provider revision, and content hash before it creates a Draft requirement.</Alert>
  </Stack>;
}

function SourceOption({ icon, label, description, badge, badgeColor = 'blue', onClick }: { icon: ReactNode; label: string; description: string; badge: string; badgeColor?: string; onClick: () => void }) {
  return <UnstyledButton className="reqx-source-option" onClick={onClick}><Group align="flex-start" wrap="nowrap"><ThemeIcon variant="light" size={38}>{icon}</ThemeIcon><div><Group justify="space-between" gap="xs" wrap="nowrap"><Text fw={800}>{label}</Text><Badge size="xs" color={badgeColor} variant="light">{badge}</Badge></Group><Text size="sm" c="dimmed" mt={4}>{description}</Text></div></Group></UnstyledButton>;
}

function ConnectionPicker({ provider, connections, loading, canManage, onConfigure, onChoose }: { provider: RequirementConnectorProvider; connections: RequirementConnectorSummary[]; loading: boolean; canManage: boolean; onConfigure: () => void; onChoose: (connection: RequirementConnectorSummary) => void }) {
  return <Stack>
    <Group justify="space-between" align="flex-start"><div><Text fw={850}>{providerLabel(provider)} connections</Text><Text size="sm" c="dimmed">Only server-managed, owner/group-visible and allowlisted connections are shown.</Text></div>{canManage ? <Button variant="light" leftSection={<IconSettings size={15} />} onClick={onConfigure}>Configure connection</Button> : null}</Group>
    {loading ? <Text c="dimmed">Loading managed connections...</Text> : null}
    {connections.map((item) => <UnstyledButton className="reqx-connection-option" key={String(item.id)} disabled={!item.credentialConfigured} onClick={() => onChoose(item)}><Group justify="space-between" align="flex-start"><Group gap="sm" wrap="nowrap"><ThemeIcon color={item.credentialConfigured ? 'teal' : 'gray'} variant="light"><IconPlugConnected size={17} /></ThemeIcon><div><Text fw={800}>{item.name}</Text><Text size="xs" c="dimmed">{[item.endpointHost, item.allowedProjects.join(', '), item.allowedItemTypes.join(', ')].filter(Boolean).join(' · ') || 'Sanitized connection metadata'}</Text><Text size="xs" c="dimmed">Version {item.version} · updated {formatWhen(item.updatedAt)}</Text></div></Group><Badge color={item.credentialConfigured ? 'teal' : 'red'} variant="light">{item.credentialConfigured ? 'Managed' : 'Credential unavailable'}</Badge></Group></UnstyledButton>)}
    {!loading && !connections.length ? <Alert color="yellow" title="No managed connection is available">{canManage ? 'Configure this provider with an allowlisted endpoint and a server-owned credential reference, or return to Manual entry.' : 'Ask a connector manager to configure access, or return to Manual entry.'}</Alert> : null}
  </Stack>;
}

function SelectorPanel({ provider, connection, capability, selector, setSelector, busy, error, onPreview }: { provider: RequirementConnectorProvider; connection: RequirementConnectorSummary; capability: RequirementConnectorCapability; selector: RequirementConnectorSelector; setSelector: (value: RequirementConnectorSelector) => void; busy: boolean; error: Error | null; onPreview: () => Promise<void> }) {
  const max = capability.maxPreviewItems || 50;
  return <Stack>
    <Paper withBorder p="md"><Group justify="space-between"><div><Text fw={850}>{connection.name}</Text><Text size="sm" c="dimmed">{[connection.endpointHost, connection.allowedProjects.join(', '), connection.allowedItemTypes.join(', ')].filter(Boolean).join(' · ') || providerLabel(provider)}</Text></div><Badge color="teal" variant="light">Managed connection v{connection.version}</Badge></Group></Paper>
    <Alert color="blue" icon={<IconEye size={17} />}>Preview reads bounded metadata and requirement text only. It does not create a requirement, update the provider, or run test-data provisioning. Never put credentials in a selector or query.</Alert>
    <SimpleGrid cols={{ base: 1, sm: 2 }}>
      {capability.requiresProject || connection.allowedProjects.length ? <Select label={provider === 'AZURE_DEVOPS' ? 'Azure DevOps project' : 'Project'} required={capability.requiresProject} searchable allowDeselect={!capability.requiresProject} data={connection.allowedProjects} value={selector.project || null} onChange={(value) => setSelector({ ...selector, project: value || undefined })} placeholder={connection.allowedProjects.length ? 'Choose an allowed project' : 'No project allowlist configured'} disabled={!connection.allowedProjects.length} /> : null}
      <TextInput label={externalIdLabel(provider)} description="Use an exact item key for the narrowest preview." value={selector.externalId || ''} onChange={(event) => setSelector({ ...selector, externalId: event.currentTarget.value })} placeholder={externalIdPlaceholder(provider)} />
      {capability.supportsQuery ? <TextInput label={`${queryLanguage(provider)} query`} description={queryDescription(provider)} value={selector.query || ''} onChange={(event) => setSelector({ ...selector, query: event.currentTarget.value })} placeholder={queryPlaceholder(provider)} /> : null}
      {capability.supportsItemType ? <Select label={provider === 'SERVICENOW' ? 'ServiceNow table' : 'Item type'} searchable allowDeselect data={connection.allowedItemTypes} value={selector.itemType || null} onChange={(value) => setSelector({ ...selector, itemType: value || undefined })} placeholder={connection.allowedItemTypes.length ? 'Choose an allowed type' : 'All allowed types'} disabled={!connection.allowedItemTypes.length} /> : null}
      <NumberInput label="Maximum preview items" description={`Server limit: ${max}`} min={1} max={max} value={selector.maxItems || 10} onChange={(value) => setSelector({ ...selector, maxItems: typeof value === 'number' ? value : 10 })} />
    </SimpleGrid>
    {capability.requiresProject && !connection.allowedProjects.length ? <Alert color="red">This connection has no allowed project and cannot be previewed. A connector manager must update its project allowlist.</Alert> : null}
    {provider === 'SERVICENOW' ? <Alert color="yellow">ServiceNow encoded-query fragments unsupported by the remote table API may be ignored remotely. Always review the returned item count and provenance before import.</Alert> : null}
    {error ? <Alert color="red" title="Preview failed">{error.message}</Alert> : null}
    <Group justify="flex-end"><Button leftSection={<IconEye size={16} />} disabled={!selectorReady(selector, capability)} loading={busy} onClick={() => void onPreview()}>Preview requirements</Button></Group>
  </Stack>;
}

function NormalizedImportPanel({ value, setValue, maxItems, error, busy, onPreview }: { value: string; setValue: (value: string) => void; maxItems: number; error: string | null; busy: boolean; onPreview: () => Promise<void> }) {
  return <Stack>
    <Group justify="space-between" align="flex-start"><div><Text fw={850}>Generic normalized JSON import</Text><Text size="sm" c="dimmed">Paste provider-neutral requirement objects for server-side shape validation and a bounded preview.</Text></div><Badge color="yellow" variant="light">Unverified source</Badge></Group>
    <Alert color="yellow" title="Approval remains blocked until provenance is verified">This path does not contact or authenticate a source system. TDM Nexus fingerprints the submitted content, but labels imported Drafts API Unverified. Do not include credentials, tokens, or real customer values.</Alert>
    <Textarea label="Normalized JSON requirements" description={`Maximum ${maxItems} items. Required per item: externalId, title, and sourceRevision.`} required minRows={12} maxLength={100_000} value={value} onChange={(event) => setValue(event.currentTarget.value)} placeholder='[{"externalId":"REQ-42","title":"Replace an active card","description":"...","sourceRevision":"2026-08-23T14:00:00Z"}]' spellCheck={false} />
    <Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">ACCEPTED FIELDS</Text><Code block mt={5}>{'{ "project"?, "externalId", "itemType"?, "title", "description"?, "acceptanceCriteria"?, "sourceRevision", "status"?, "updatedAt"? }'}</Code></Paper>
    {error ? <Alert color="red" title="Normalized preview failed">{error}</Alert> : null}
    <Group justify="flex-end"><Button leftSection={<IconEye size={16} />} disabled={!value.trim()} loading={busy} onClick={() => void onPreview()}>Validate and preview JSON</Button></Group>
  </Stack>;
}

function PreviewPanel({ preview, selected, setSelected, busy, error, onImport }: { preview: RequirementConnectorPreview; selected: string[]; setSelected: (value: string[]) => void; busy: boolean; error: Error | null; onImport: () => Promise<void> }) {
  const verified = isVerified(preview.verification.status);
  const connector = preview.connector;
  const previewProvider = connector?.provider || connectorProviderFromPreview(preview);
  return <Stack>
    <Paper withBorder p="md" className="reqx-preview-provenance"><Group justify="space-between" align="flex-start"><div><Text fw={850}>Preview from {connector?.name || 'normalized JSON import'}</Text><Text size="sm" c="dimmed">{preview.items.length} item{preview.items.length === 1 ? '' : 's'} · {connector ? `${preview.pagesFetched} remote page${preview.pagesFetched === 1 ? '' : 's'}` : 'offline normalized preview'} · expires {formatWhen(preview.expiresAt)}</Text></div><Badge color={verified ? 'teal' : 'yellow'} leftSection={verified ? <IconCheck size={12} /> : <IconLock size={12} />}>{human(preview.verification.status)}</Badge></Group><SimpleGrid cols={{ base: 1, sm: 3 }} mt="md"><ProvenanceFact label="Provider" value={providerLabel(previewProvider)} /><ProvenanceFact label="Scope" value={connector?.allowedProjects.join(' / ') || preview.items[0]?.project || 'Provider-neutral import'} /><ProvenanceFact label="Revision proof" value={preview.verification.revisionProof || 'Bound to the preview token'} /></SimpleGrid></Paper>
    {!verified ? <Alert color="yellow" title="This preview is not provider-verified">Import may remain blocked from approval. Review the verification message and use a managed connector when provider revision proof is required.</Alert> : null}
    {preview.truncated ? <Alert color="yellow" title="Preview limit reached">The provider returned more results than this bounded preview. Narrow the exact key or query before import.</Alert> : null}
    {preview.verification.endpointPolicy ? <Alert color="blue">Endpoint policy: {preview.verification.endpointPolicy}</Alert> : null}
    {preview.verification.warnings.map((message) => <Alert color="yellow" key={message}>{message}</Alert>)}
    <Group justify="space-between"><Checkbox checked={preview.items.length > 0 && selected.length === preview.items.length} indeterminate={selected.length > 0 && selected.length < preview.items.length} label="Select all previewed items" onChange={(event) => setSelected(event.currentTarget.checked ? preview.items.map(itemKey) : [])} /><Badge variant="light">{selected.length} selected</Badge></Group>
    <Stack gap="sm">{preview.items.map((item) => <PreviewItem key={itemKey(item)} item={item} checked={selected.includes(itemKey(item))} onChange={(checked) => setSelected(checked ? [...selected, itemKey(item)] : selected.filter((key) => key !== itemKey(item)))} />)}{!preview.items.length ? <Alert color="blue">No requirements matched this bounded selector.</Alert> : null}</Stack>
    {error ? <Alert color="red" title="Import failed">{error.message}</Alert> : null}
    <Divider />
    <Group justify="space-between"><Text size="xs" c="dimmed">One atomic import revalidates the token, revision, and hash for every selection. Any stale item rolls back the full batch; successful items become Draft requirements only.</Text><Button leftSection={<IconDownload size={16} />} disabled={!selected.length} loading={busy} onClick={() => void onImport()}>Import {selected.length || ''} selected</Button></Group>
  </Stack>;
}

function PreviewItem({ item, checked, onChange }: { item: RequirementConnectorPreviewItem; checked: boolean; onChange: (checked: boolean) => void }) {
  const provenance = item.provenance;
  return <Paper withBorder p="md" className="reqx-preview-item"><Group align="flex-start" wrap="nowrap"><Checkbox mt={4} aria-label={`Select ${item.title}`} checked={checked} onChange={(event) => onChange(event.currentTarget.checked)} /><div><Group gap="xs"><Text fw={850}>{item.title}</Text><Badge size="xs" variant="outline">{item.externalId}</Badge>{item.status ? <Badge size="xs" variant="light">{human(item.status)}</Badge> : null}</Group><Text size="sm" c="dimmed" lineClamp={3} mt={5}>{item.content || 'No normalized description returned.'}</Text><Group gap="xs" mt="sm"><Badge size="xs" variant="outline">Revision {item.sourceRevision || 'not supplied'}</Badge><Code>{shortHash(item.contentHash)}</Code>{item.updatedAt ? <Text size="xs" c="dimmed">Updated {formatWhen(item.updatedAt)}</Text> : null}</Group>{provenance ? <Text size="xs" c="dimmed" mt={5}>{[provenance.connectorVersion != null ? `Connector v${provenance.connectorVersion}` : null, provenance.retrievedAt ? `retrieved ${formatWhen(provenance.retrievedAt)}` : 'client-supplied snapshot', provenance.normalizationSchema].filter(Boolean).join(' · ')}</Text> : null}{item.acceptanceCriteria.length ? <Text size="xs" mt="sm">Acceptance criteria: {item.acceptanceCriteria.join(' · ')}</Text> : null}</div></Group></Paper>;
}

function ConfigurationPanel({ provider, capability, value, setValue, validation, validating, saving, validateError, saveError, onValidate, onSave }: {
  provider: RequirementConnectorProvider;
  capability: RequirementConnectorCapability;
  value: RequirementConnectorConfiguration;
  setValue: (value: RequirementConnectorConfiguration) => void;
  validation: RequirementConnectorValidation | null;
  validating: boolean;
  saving: boolean;
  validateError: Error | null;
  saveError: Error | null;
  onValidate: () => Promise<void>;
  onSave: () => Promise<void>;
}) {
  const credentialAliases = capability.credentialAliases || [];
  const authModes = capability.authModes.length ? capability.authModes : ['NONE'];
  const credentialRequired = value.authMode !== 'NONE';
  const urlError = endpointError(value.baseUrl);
  return <Stack>
    <Group justify="space-between" align="flex-start"><div><Text fw={850}>Configure {providerLabel(provider)}</Text><Text size="sm" c="dimmed">Managers define a server-owned connection once. Requirement users only see its sanitized name and scope.</Text></div><Badge color="orange" variant="light">Manager only</Badge></Group>
    <Alert color="blue" icon={<IconLock size={17} />}>Choose a server-managed credential reference. Raw tokens, passwords, authorization headers, URL credentials, query strings, and fragments are never accepted or echoed.</Alert>
    <SimpleGrid cols={{ base: 1, sm: 2 }}>
      <TextInput label="Connection name" required value={value.name} onChange={(event) => setValue({ ...value, name: event.currentTarget.value })} placeholder={`${providerLabel(provider)} requirements`} />
      <TextInput label="Allowlisted HTTPS base URL" required value={value.baseUrl} onChange={(event) => setValue({ ...value, baseUrl: event.currentTarget.value })} error={urlError || undefined} placeholder={baseUrlPlaceholder(provider)} />
      <TagsInput label={provider === 'SERVICENOW' ? 'Allowed scopes' : 'Allowed projects'} required={capability.requiresProject} description="Press Enter after each bounded value." value={value.allowedProjects} onChange={(items) => setValue({ ...value, allowedProjects: items })} placeholder={provider === 'JIRA_CLOUD' ? 'PAY' : 'Payments'} clearable />
      <TagsInput label={provider === 'SERVICENOW' ? 'Allowed tables' : 'Allowed item types'} description="Leave empty only when the provider policy supplies the restriction." value={value.allowedItemTypes} onChange={(items) => setValue({ ...value, allowedItemTypes: items })} placeholder={provider === 'SERVICENOW' ? 'rm_story' : 'Epic, Story'} clearable />
      <Select label="Authentication mode" required data={authModes} allowDeselect={false} value={value.authMode} onChange={(next) => setValue({ ...value, authMode: next || authModes[0] })} />
      {value.authMode === 'BASIC' ? <TextInput label="Authentication username" required value={value.authUsername || ''} onChange={(event) => setValue({ ...value, authUsername: event.currentTarget.value })} placeholder="Service account username" /> : null}
      <Select label="Credential alias" required={credentialRequired} searchable allowDeselect={!credentialRequired} data={credentialAliases} value={value.credentialAlias || null} onChange={(next) => setValue({ ...value, credentialAlias: next || undefined })} placeholder={credentialAliases.length ? 'Choose a deployment alias' : 'No deployment alias available'} disabled={!credentialAliases.length || !credentialRequired} nothingFoundMessage="No managed credential alias matches" />
    </SimpleGrid>
    {fieldMappings(provider).length ? <Accordion variant="contained">
      <Accordion.Item value="provider-field-map">
        <Accordion.Control>Advanced provider field mappings</Accordion.Control>
        <Accordion.Panel>
          <Stack gap="sm">
            <Text size="sm" c="dimmed">Override only fields whose provider-native name differs in this tenant. Project and item-type authorization still use native provider fields and cannot be remapped.</Text>
            <SimpleGrid cols={{ base: 1, sm: 2 }}>
              {fieldMappings(provider).map((field) => <TextInput
                key={field.key}
                label={field.label}
                value={value.fieldMap[field.key] || ''}
                placeholder={field.placeholder}
                onChange={(event) => {
                  const fieldMap = { ...value.fieldMap };
                  const next = event.currentTarget.value;
                  if (next) fieldMap[field.key] = next;
                  else delete fieldMap[field.key];
                  setValue({ ...value, fieldMap });
                }}
              />)}
            </SimpleGrid>
          </Stack>
        </Accordion.Panel>
      </Accordion.Item>
    </Accordion> : null}
    {credentialRequired && !credentialAliases.length ? <Alert color="yellow" title="No credential alias is available">Add an approved alias through secure deployment configuration. This screen never accepts a raw credential, environment-variable name, or invented reference.</Alert> : null}
    {validateError ? <Alert color="red" title="Validation failed">{validateError.message}</Alert> : null}
    {saveError ? <Alert color="red" title="Save failed">{saveError.message}</Alert> : null}
    {validation ? <ValidationResult value={validation} /> : null}
    <Group justify="flex-end"><Button variant="default" leftSection={<IconShieldCheck size={15} />} disabled={!configurationReady(value)} loading={validating} onClick={() => void onValidate()}>Validate configuration</Button><Button leftSection={<IconPlugConnected size={15} />} disabled={!validation?.valid} loading={saving} onClick={() => void onSave()}>Save managed connection</Button></Group>
  </Stack>;
}

function ValidationResult({ value }: { value: RequirementConnectorValidation }) {
  return <Stack gap="xs"><Alert color={value.valid ? 'teal' : 'red'} title={value.valid ? 'Configuration is valid' : 'Configuration is blocked'}>{value.valid ? `The endpoint policy and provider fields are valid${value.normalizedEndpointHost ? ` for ${value.normalizedEndpointHost}` : ''}. Preview performs the bounded remote read.` : 'Correct every error before saving.'}</Alert>{value.errors.map((message) => <Alert color="red" key={message}>{message}</Alert>)}{value.warnings.map((message) => <Alert color="yellow" key={message}>{message}</Alert>)}</Stack>;
}

function ProvenanceFact({ label, value }: { label: string; value: string }) { return <div><Text size="xs" fw={800} c="dimmed">{label.toUpperCase()}</Text><Text size="sm" fw={750}>{value}</Text></div>; }
function capabilityFor(values: RequirementConnectorCapability[], provider: RequirementConnectorProvider) { return values.find((item) => item.provider === provider) || PROVIDERS.find((item) => item.provider === provider)!; }
function itemKey(item: RequirementConnectorPreviewItem) {
  return JSON.stringify([item.externalId, item.sourceRevision, item.contentHash]);
}
function selectorReady(value: RequirementConnectorSelector, capability: RequirementConnectorCapability) { return Boolean((value.externalId || '').trim() || capability.supportsQuery && (value.query || '').trim()) && (!capability.requiresProject || Boolean(value.project?.trim())) && (capability.provider !== 'SERVICENOW' || Boolean(value.itemType?.trim())); }
function cleanSelector(value: RequirementConnectorSelector) { return { project: value.project?.trim() || undefined, externalId: value.externalId?.trim() || undefined, query: value.query?.trim() || undefined, itemType: value.itemType?.trim() || undefined, maxItems: Math.max(1, Number(value.maxItems || 10)) }; }
function emptyConfiguration(provider: RequirementConnectorProvider): RequirementConnectorConfiguration { const capability = capabilityFor(PROVIDERS, provider); return { provider, name: '', baseUrl: '', allowedProjects: [], allowedItemTypes: provider === 'SERVICENOW' ? ['rm_story'] : [], fieldMap: {}, authMode: capability.authModes[0] || 'NONE', authUsername: '', credentialAlias: undefined }; }
function cleanConfiguration(value: RequirementConnectorConfiguration): RequirementConnectorConfiguration { return { ...value, name: value.name.trim(), baseUrl: value.baseUrl.trim(), allowedProjects: value.allowedProjects.map((item) => item.trim()).filter(Boolean), allowedItemTypes: value.allowedItemTypes.map((item) => item.trim()).filter(Boolean), fieldMap: Object.fromEntries(Object.entries(value.fieldMap).map(([key, entry]) => [key.trim(), entry.trim()]).filter(([key, entry]) => key && entry)), authMode: value.authMode.trim(), authUsername: value.authUsername?.trim() || undefined, credentialAlias: value.credentialAlias?.trim() || undefined }; }
function configurationReady(value: RequirementConnectorConfiguration) { const capability = capabilityFor(PROVIDERS, value.provider); const credentialReady = value.authMode === 'NONE' || Boolean(value.credentialAlias?.trim()); const usernameReady = value.authMode !== 'BASIC' || Boolean(value.authUsername?.trim()); return Boolean(value.name.trim() && !endpointError(value.baseUrl) && credentialReady && usernameReady && (!capability.requiresProject || value.allowedProjects.length)); }
function endpointError(value: string) { try { const parsed = new URL(value.trim()); return parsed.protocol === 'https:' && parsed.host && !parsed.username && !parsed.password && !parsed.search && !parsed.hash ? null : 'Use an HTTPS base URL without credentials, query parameters, or fragments'; } catch { return value.trim() ? 'Enter a valid absolute HTTPS base URL' : 'HTTPS base URL is required'; } }
function isVerified(value: string) { const status = value.toUpperCase(); return status.includes('VERIFIED') && !status.includes('UNVERIFIED') && !status.includes('FAILED'); }
function providerLabel(value: RequirementConnectorProvider) { return PROVIDERS.find((item) => item.provider === value)?.label || human(value); }
function providerIcon(value: RequirementConnectorProvider) { if (value === 'GENERIC_REST' || value === 'NORMALIZED_IMPORT') return <IconBraces size={21} />; if (value === 'SERVICENOW') return <IconCloud size={21} />; return <IconApi size={21} />; }
function fieldMappings(value: RequirementConnectorProvider) {
  const common = [
    { key: 'title', label: 'Title field', placeholder: value === 'AZURE_DEVOPS' ? 'System.Title' : value === 'JIRA_CLOUD' ? 'summary' : 'short_description' },
    { key: 'description', label: 'Description field', placeholder: value === 'AZURE_DEVOPS' ? 'System.Description' : 'description' },
    { key: 'acceptanceCriteria', label: 'Acceptance criteria field', placeholder: value === 'AZURE_DEVOPS' ? 'Microsoft.VSTS.Common.AcceptanceCriteria' : value === 'JIRA_CLOUD' ? 'customfield_10042' : 'acceptance_criteria' },
    { key: 'status', label: 'Status field', placeholder: value === 'AZURE_DEVOPS' ? 'System.State' : value === 'JIRA_CLOUD' ? 'status' : 'state' },
    { key: 'updatedAt', label: 'Updated timestamp field', placeholder: value === 'AZURE_DEVOPS' ? 'System.ChangedDate' : value === 'JIRA_CLOUD' ? 'updated' : 'sys_updated_on' }
  ];
  if (value === 'SERVICENOW') return [
    { key: 'externalId', label: 'Record number field', placeholder: 'number' },
    { key: 'project', label: 'Project field', placeholder: 'project' },
    ...common,
    { key: 'revision', label: 'Revision field', placeholder: 'sys_mod_count' }
  ];
  if (value === 'AZURE_DEVOPS') return [...common, { key: 'revision', label: 'Revision field', placeholder: 'System.Rev' }];
  return value === 'JIRA_CLOUD' ? common : [];
}
function queryLanguage(value: RequirementConnectorProvider) { return value === 'JIRA_CLOUD' ? 'JQL' : value === 'AZURE_DEVOPS' ? 'WIQL' : value === 'SERVICENOW' ? 'Encoded query' : 'Bounded selector'; }
function queryDescription(value: RequirementConnectorProvider) { return value === 'JIRA_CLOUD' || value === 'AZURE_DEVOPS' ? 'Enter only the item predicate. The selected project scope and response limit are forced server-side.' : 'A bounded provider query; response limits remain server-enforced.'; }
function externalIdLabel(value: RequirementConnectorProvider) { return value === 'JIRA_CLOUD' ? 'Issue key' : value === 'AZURE_DEVOPS' ? 'Work item ID' : value === 'SERVICENOW' ? 'Record sys_id or number' : 'External item ID'; }
function externalIdPlaceholder(value: RequirementConnectorProvider) { return value === 'JIRA_CLOUD' ? 'PAY-1842' : value === 'AZURE_DEVOPS' ? '8421' : value === 'SERVICENOW' ? 'STRY0010421' : 'requirement-1842'; }
function queryPlaceholder(value: RequirementConnectorProvider) { return value === 'JIRA_CLOUD' ? 'issuetype in (Epic, Story) AND status != Done' : value === 'AZURE_DEVOPS' ? "[System.WorkItemType] IN ('Epic','User Story') AND [System.State] <> 'Closed'" : value === 'SERVICENOW' ? 'active=true^sys_class_name=rm_story' : 'type=story&status=ready'; }
function baseUrlPlaceholder(value: RequirementConnectorProvider) { return value === 'JIRA_CLOUD' ? 'https://company.atlassian.net' : value === 'AZURE_DEVOPS' ? 'https://dev.azure.com/company' : value === 'SERVICENOW' ? 'https://company.service-now.com' : 'https://requirements.example.com/api'; }
function previousStep(step: PickerStep, provider: RequirementConnectorProvider | null): PickerStep { if (step === 'connections' || step === 'normalized') return 'providers'; if (step === 'preview') return provider === 'NORMALIZED_IMPORT' ? 'normalized' : 'selector'; return 'connections'; }
function connectorProviderFromPreview(preview: RequirementConnectorPreview): RequirementConnectorProvider { const value = String(preview.items[0]?.provider || 'NORMALIZED_IMPORT').toUpperCase() as RequirementConnectorProvider; return ['JIRA_CLOUD', 'AZURE_DEVOPS', 'SERVICENOW', 'GENERIC_REST', 'NORMALIZED_IMPORT', 'MANUAL'].includes(value) ? value : 'NORMALIZED_IMPORT'; }
function parseNormalizedItems(value: string, maxItems: number): RequirementNormalizedImportItem[] {
  let parsed: unknown;
  try { parsed = JSON.parse(value); } catch { throw new Error('Enter valid JSON before previewing.'); }
  const root = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {};
  const values = Array.isArray(parsed) ? parsed : Array.isArray(root.items) ? root.items : [];
  if (!values.length) throw new Error('Provide a non-empty JSON array or an object with an items array.');
  if (values.length > maxItems) throw new Error(`This preview accepts at most ${maxItems} requirements. Split the import into smaller batches.`);
  return values.map((entry, index) => {
    if (!entry || typeof entry !== 'object' || Array.isArray(entry)) throw new Error(`Item ${index + 1} must be a JSON object.`);
    const item = entry as Record<string, unknown>;
    const externalId = String(item.externalId || '').trim();
    const title = String(item.title || '').trim();
    const sourceRevision = String(item.sourceRevision || '').trim();
    if (!externalId || !title || !sourceRevision) throw new Error(`Item ${index + 1} requires externalId, title, and sourceRevision.`);
    return {
      project: optionalString(item.project), externalId, itemType: optionalString(item.itemType), title,
      description: optionalString(item.description), acceptanceCriteria: stringValues(item.acceptanceCriteria),
      sourceRevision, status: optionalString(item.status), updatedAt: optionalString(item.updatedAt)
    };
  });
}
function optionalString(value: unknown) { return typeof value === 'string' && value.trim() ? value.trim() : undefined; }
function stringValues(value: unknown) { return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string').map((item) => item.trim()).filter(Boolean) : undefined; }
function shortHash(value?: string | null) { return value ? `${value.slice(0, 12)}${value.length > 12 ? '…' : ''}` : 'not supplied'; }
function formatWhen(value?: string | null) { if (!value) return 'not recorded'; try { return new Date(value).toLocaleString(); } catch { return value; } }
function human(value: string) { return String(value || '').replace(/([a-z])([A-Z])/g, '$1 $2').replaceAll('_', ' ').toLowerCase().replace(/(^|\s)\S/g, (letter) => letter.toUpperCase()); }
function notifyError(title: string, error: unknown) { notifications.show({ color: 'red', title, message: error instanceof Error ? error.message : String(error) }); }
