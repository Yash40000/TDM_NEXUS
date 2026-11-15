'use client';

import { useEffect, useMemo, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, Divider, Group, NumberInput, Paper, Select, SimpleGrid, Stack, Table, Text, TextInput, Title } from '@mantine/core';
import { IconArrowRight, IconCopy, IconDatabase, IconDownload, IconFileSpreadsheet, IconPlayerPlay, IconRefresh, IconSearch, IconSparkles } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';

type Choice = { id: string; label: string; description: string; available: boolean; reason: string; destinations: string[] };
type Catalog = { sources: Choice[]; destinations: Choice[] };
type Spec = { id: string; name: string; plan: { count: number; scenario?: string; setup?: { flowId: string; version: number; inputName: string } } };
type Architecture = { entityId: number; name: string; status: string };
type Environment = { id: number; name: string; active: boolean };
type Field = { memberId: number; column: string; label: string };
type Capsule = { id: number; canonicalKey: string; currentVersion: number; totalRows: number; status: string };
type Source = { id: number; name: string; role?: string; environment?: string };
type Snapshot = { id: number; name: string; provider: string; tableCount: number; rowCount: number; createdAt?: string };
type VirtualTarget = { id: number; name: string };
type EngineReadiness = { ready?: boolean; message?: string };
type CloneResult = { runId: number; status: string; message: string; tables: Array<{ table: string; rowsPerCopy?: number; rowsToInsert?: number; rowsInserted?: number; skipped?: string }>; blockers: string[]; warnings: string[] };
type SearchResult = { id: string; status: string; availableCount: number; requestedCount: number; matchingCount: number; shortfall: number; coverage: string; reservationId?: number | null };
type ExtractResult = { taskId: string; runId: string; status: string; message?: string };
type GenerationResult = { specId: string; runId: string; count: number; sha256: string; data: Record<string, unknown>[]; note: string };
type SetupRun = { id: string; status: string; message?: string };
type Operation = { id: string; status: string; message: string; error?: string; result?: unknown };
type CompiledRecipe = { id: string; status: string; preview: unknown; fingerprint: string; expiresAt: string };
type RecipeRun = { id: string; status: string; origin: string; destination: string; requestedCount: number; completedCount: number; message: string; result: Record<string, unknown> };

const ROOT = '/api/self-service';
const errorMessage = (error: unknown) => error instanceof Error ? error.message : 'The action could not complete.';
const selectItems = (choices: Array<{ value: string; label: string }>) => choices;

export function DataRecipeWorkspace({ onOpenAdvanced }: { onOpenAdvanced: (tab: string) => void }) {
  const catalog = useQuery({ queryKey: ['data-recipes-capabilities'], queryFn: () => apiFetch<Catalog>(`${ROOT}/data-recipes/capabilities`) });
  const [kind, setKind] = useState('GENERATE');
  const [destination, setDestination] = useState('JSON');
  const [specId, setSpecId] = useState<string | null>(null);
  const [entityId, setEntityId] = useState<string | null>(null);
  const [environmentId, setEnvironmentId] = useState<string | null>(null);
  const [fieldKey, setFieldKey] = useState<string | null>(null);
  const [fieldValue, setFieldValue] = useState('');
  const [capsuleId, setCapsuleId] = useState<string | null>(null);
  const [targetId, setTargetId] = useState<string | null>(null);
  const [schema, setSchema] = useState('');
  const [snapshotId, setSnapshotId] = useState<string | null>(null);
  const [vdbTargetId, setVdbTargetId] = useState<string | null>(null);
  const [virtualEnvironmentId, setVirtualEnvironmentId] = useState<string | null>(null);
  const [copyName, setCopyName] = useState('');
  const [deliveryTarget, setDeliveryTarget] = useState<string | null>(null);
  const [runReceipt, setRunReceipt] = useState<RecipeRun | null>(null);
  const [count, setCount] = useState<number | string>(10);
  const [holdHours, setHoldHours] = useState<number | string>(72);
  const [confirm, setConfirm] = useState(false);
  const [preview, setPreview] = useState<{ signature: string; data: unknown; id: string } | null>(null);
  const [result, setResult] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const specs = useQuery({ queryKey: ['data-recipes-specs'], queryFn: () => apiFetch<Spec[]>(`${ROOT}/data-specs`), enabled: kind === 'GENERATE' });
  const architectures = useQuery({ queryKey: ['data-recipes-architectures'], queryFn: () => apiFetch<Architecture[]>('/api/entity-architectures'), enabled: kind === 'QUERY' || kind === 'ENTITY_CLONE' });
  const environments = useQuery({ queryKey: ['data-recipes-environments'], queryFn: () => apiFetch<Environment[]>('/api/environments'), enabled: kind === 'QUERY' });
  const fields = useQuery({ queryKey: ['data-recipes-fields', entityId], queryFn: () => apiFetch<Field[]>(`${ROOT}/find-fill/fields/${entityId}`), enabled: kind === 'QUERY' && destination !== 'MASKED_JSON' && !!entityId });
  const capturedIndex = useQuery({ queryKey: ['data-recipes-captured-fields', entityId], queryFn: () => apiFetch<{ fields: Field[] }>(`/api/business-entities/${entityId}/parameter-index`), enabled: kind === 'QUERY' && destination === 'MASKED_JSON' && !!entityId });
  const capsules = useQuery({ queryKey: ['data-recipes-capsules', entityId], queryFn: () => apiFetch<Capsule[]>(`/api/business-entities/${entityId}/capsules`), enabled: kind === 'ENTITY_CLONE' && !!entityId });
  const targets = useQuery({ queryKey: ['data-recipes-targets'], queryFn: () => apiFetch<Source[]>('/api/datasources'), enabled: kind === 'ENTITY_CLONE' || kind === 'ENVIRONMENT_CLONE' });
  const snapshots = useQuery({ queryKey: ['data-recipes-snapshots'], queryFn: () => apiFetch<Snapshot[]>('/api/virtualization/snapshots'), enabled: kind === 'ENVIRONMENT_CLONE' });
  const deliveryTargets = useQuery({ queryKey: ['data-recipes-delivery-targets'], queryFn: () => apiFetch<Record<string, string[]>>(`${ROOT}/data-recipes/delivery-targets`), enabled: kind === 'GENERATE' && ['KAFKA', 'HTTP', 'JMS'].includes(destination) });
  const virtualTargets = useQuery({ queryKey: ['data-recipes-virtual-targets'], queryFn: () => apiFetch<VirtualTarget[]>('/api/virtualization/environments'), enabled: kind === 'ENVIRONMENT_CLONE' });

  const selectedSpec = specs.data?.find(item => item.id === specId);
  const selectedCapsule = capsules.data?.find(item => String(item.id) === capsuleId);
  const selectedSnapshot = snapshots.data?.find(item => String(item.id) === snapshotId);
  const engineReadiness = useQuery({ queryKey: ['data-recipes-zfs-readiness', selectedSnapshot?.id], queryFn: () => apiFetch<EngineReadiness>('/api/virtualization/engine-test'), enabled: kind === 'ENVIRONMENT_CLONE' && selectedSnapshot?.provider === 'ZFS' });
  const currentSource = catalog.data?.sources.find(item => item.id === kind);
  const allowed = (catalog.data?.destinations || []).filter(item => currentSource?.destinations.includes(item.id));
  const settings = JSON.stringify({ kind, destination, specId, entityId, environmentId, fieldKey, fieldValue, capsuleId, targetId, schema, snapshotId, vdbTargetId, virtualEnvironmentId, copyName, deliveryTarget, count, holdHours });
  const previewCurrent = preview?.signature === settings;
  const clonePreview = kind === 'ENTITY_CLONE' && previewCurrent ? preview.data as CloneResult : null;
  const searchPreview = kind === 'QUERY' && previewCurrent ? preview.data as SearchResult : null;
  const generationPreview = kind === 'GENERATE' && previewCurrent ? preview.data as { data: Record<string, unknown>[] } : null;
  const generationResult = kind === 'GENERATE' ? result as GenerationResult | null : null;
  const setupRun = (generationResult as (GenerationResult & { setup?: SetupRun }) | null)?.setup;
  const operation = kind === 'ENVIRONMENT_CLONE' ? result as Operation | null : null;
  const activeFields = destination === 'MASKED_JSON' ? capturedIndex.data?.fields : fields.data;
  const selectedField = activeFields?.find(item => `${item.memberId}:${item.column}` === fieldKey);

  useEffect(() => { if (kind === 'GENERATE') setDestination('JSON'); else if (kind === 'QUERY') setDestination('RESERVATION_MANIFEST'); else if (kind === 'ENTITY_CLONE') setDestination('DATABASE'); else setDestination('VIRTUAL_DATABASE'); setPreview(null); setResult(null); setRunReceipt(null); setError(''); setConfirm(false); }, [kind]);
  useEffect(() => { setCapsuleId(null); setFieldKey(null); setPreview(null); setResult(null); }, [entityId]);
  useEffect(() => { setPreview(null); setResult(null); setRunReceipt(null); setDeliveryTarget(null); setFieldKey(null); setFieldValue(''); setConfirm(false); }, [destination]);
  useEffect(() => {
    if (!generationResult?.specId || !generationResult.runId || !setupRun?.id || !['PENDING_APPROVAL', 'RUNNING'].includes(setupRun.status)) return;
    const timer = window.setInterval(() => void apiFetch<SetupRun>(`${ROOT}/data-specs/${generationResult.specId}/runs/${generationResult.runId}/setup`)
      .then(next => setResult((current: unknown) => ({ ...(current as GenerationResult), setup: next }))).catch(e => setError(errorMessage(e))), 2000);
    return () => window.clearInterval(timer);
  }, [generationResult?.specId, generationResult?.runId, setupRun?.id, setupRun?.status]);
  useEffect(() => {
    if (!runReceipt?.id || !['RUNNING', 'PENDING_APPROVAL'].includes(runReceipt.status)) return;
    const timer = window.setInterval(() => void apiFetch<RecipeRun>(`${ROOT}/data-recipes/runs/${runReceipt.id}`)
      .then(next => { setRunReceipt(next); if (next.origin === 'ENVIRONMENT_CLONE') setResult({ id: String(next.result.opId || next.result.id || ''), status: next.status, message: next.message }); else setResult(next.result); })
      .catch(e => setError(errorMessage(e))), 2500);
    return () => window.clearInterval(timer);
  }, [runReceipt?.id, runReceipt?.status]);

  const sourceOptions = useMemo(() => (architectures.data || []).filter(item => item.status === 'PUBLISHED').map(item => ({ value: String(item.entityId), label: item.name })), [architectures.data]);
  const targetOptions = (targets.data || []).filter(item => ['TARGET', 'BOTH'].includes((item.role || 'BOTH').toUpperCase()) && !['PROD', 'PRODUCTION'].includes((item.environment || '').trim().toUpperCase())).map(item => ({ value: String(item.id), label: `${item.name}${item.environment ? ` · ${item.environment}` : ''}` }));

  async function act(action: 'preview' | 'run') {
    setBusy(true); setError('');
    try {
      const requested = kind === 'ENVIRONMENT_CLONE' ? 1 : Number(count);
      if (!Number.isInteger(requested) || requested < 1 || requested > 1000) throw new Error('Choose 1 to 1,000 records or copies.');
      if (kind === 'GENERATE' && (!selectedSpec || requested > selectedSpec.plan.count)) throw new Error('Choose a reviewed specification and a count within its limit.');
      if (kind === 'QUERY' && (!entityId || !environmentId || !selectedField || !fieldValue.trim())) throw new Error('Choose an entity, environment, business parameter and value.');
      if (kind === 'ENTITY_CLONE' && (!selectedCapsule || !targetId)) throw new Error('Choose a captured entity and target database.');
      if (kind === 'ENVIRONMENT_CLONE' && (!selectedSnapshot || !copyName.trim())) throw new Error('Choose a snapshot and new virtual database name.');
      if (kind === 'GENERATE' && ['KAFKA', 'HTTP', 'JMS'].includes(destination) && !deliveryTarget) throw new Error('Choose an approved delivery target.');
      if (action === 'preview') {
        const compiled = await apiPost<CompiledRecipe>(`${ROOT}/data-recipes/compile`, {
          origin: kind, destination, specId, entityId: entityId ? Number(entityId) : null,
          environmentId: environmentId ? Number(environmentId) : null,
          fieldMemberId: selectedField?.memberId ?? null, fieldColumn: selectedField?.column ?? null,
          fieldValue: fieldValue.trim(), capsuleId: capsuleId ? Number(capsuleId) : null,
          versionNo: selectedCapsule?.currentVersion ?? null,
          targetDataSourceId: targetId ? Number(targetId) : null, targetSchema: schema.trim() || null,
          snapshotId: snapshotId ? Number(snapshotId) : null, copyName: copyName.trim(),
          virtualEnvironmentId: virtualEnvironmentId ? Number(virtualEnvironmentId) : null,
          vdbTargetId, count: requested, holdHours: Number(holdHours), deliveryTarget
        });
        setPreview({ signature: settings, data: compiled.preview, id: compiled.id });
        setResult(null); setRunReceipt(null); setConfirm(false);
      } else {
        if (!previewCurrent || !preview?.id) throw new Error('Preview these exact settings first.');
        if ((kind === 'ENVIRONMENT_CLONE' || ['HTTP', 'JMS', 'KAFKA'].includes(destination)) && !confirm)
          throw new Error('Confirm the selected destination before running.');
        let receipt: RecipeRun;
        try {
          receipt = await apiPost<RecipeRun>(`${ROOT}/data-recipes/compilations/${preview.id}/runs`,
            { requestKey: crypto.randomUUID().replaceAll('-', '') });
        } catch (failure) {
          try {
            receipt = await apiFetch<RecipeRun>(`${ROOT}/data-recipes/compilations/${preview.id}/run`);
          } catch { throw new Error(`Run outcome is uncertain. Check the compiled request ${preview.id} before retrying. ${errorMessage(failure)}`); }
        }
        setRunReceipt(receipt);
        setResult(kind === 'ENVIRONMENT_CLONE'
          ? { id: String(receipt.result?.opId || receipt.result?.id || ''), status: receipt.status, message: receipt.message }
          : receipt.result);
        setPreview(null); setConfirm(false);
      }
    } catch (failure) { setError(errorMessage(failure)); }
    finally { setBusy(false); }
  }

  const canProceed = currentSource?.available && allowed.some(item => item.id === destination && item.available);
  return <Stack gap="md">
    <Paper withBorder p="md"><Group justify="space-between" align="flex-start"><div><Text size="xs" tt="uppercase" fw={800} c="blue">One request · four data origins</Text><Title order={2}>Get test data</Title><Text size="sm" c="dimmed">Choose the data source, preview the exact request, then inspect the output or run receipt.</Text></div><Badge variant="light">Guided request</Badge></Group></Paper>
    {catalog.error ? <Alert color="red" title="Data request options could not load">{errorMessage(catalog.error)} <Button size="xs" variant="light" onClick={() => void catalog.refetch()}>Retry</Button></Alert> : null}
    <SimpleGrid cols={{ base: 1, md: 2, xl: 4 }} spacing="sm">{(catalog.data?.sources || []).map(item => <Paper key={item.id} withBorder p="md" onClick={() => item.available && setKind(item.id)} style={{ cursor: item.available ? 'pointer' : 'default', borderColor: kind === item.id ? 'var(--mantine-color-blue-6)' : undefined, opacity: item.available ? 1 : .55 }}><Group gap="xs">{item.id === 'GENERATE' ? <IconSparkles size={20} /> : item.id === 'QUERY' ? <IconSearch size={20} /> : item.id === 'ENTITY_CLONE' ? <IconCopy size={20} /> : <IconDatabase size={20} />}<Text fw={750}>{item.label}</Text></Group><Text size="xs" c="dimmed" mt={5}>{item.description}</Text>{!item.available ? <Text size="xs" c="orange">{item.reason}</Text> : null}</Paper>)}</SimpleGrid>
    <SimpleGrid cols={{ base: 1, lg: 2 }} spacing="md">
      <Paper withBorder p="md"><Stack gap="sm"><Text fw={800}>1 · Choose and shape the data</Text>
        {kind === 'GENERATE' ? <><Select searchable label="Reviewed specification" placeholder="Search saved specifications" data={selectItems((specs.data || []).map(item => ({ value: item.id, label: `${item.name} · up to ${item.plan.count} records` })))} value={specId} onChange={setSpecId} /><NumberInput label="Records" min={1} max={selectedSpec?.plan.count || 1000} value={count} onChange={setCount} allowDecimal={false} /><Text size="xs" c="dimmed">Generation uses the saved rules and produces a new seed for this run.</Text><Button variant="subtle" size="xs" onClick={() => onOpenAdvanced('test-data')}>Create or edit a specification <IconArrowRight size={14} /></Button></> : null}
        {kind === 'QUERY' ? <><Select searchable label="Published entity architecture" data={sourceOptions} value={entityId} onChange={setEntityId} /><Select searchable label={destination === 'MASKED_JSON' ? 'Authorized extract environment' : 'Target environment'} data={(environments.data || []).filter(item => item.active).map(item => ({ value: String(item.id), label: item.name }))} value={environmentId} onChange={setEnvironmentId} /><Select searchable label="Business parameter" data={(activeFields || []).map(item => ({ value: `${item.memberId}:${item.column}`, label: `${item.label || item.column} · ${item.column}` }))} value={fieldKey} onChange={setFieldKey} /><TextInput label="Equals" value={fieldValue} onChange={e => setFieldValue(e.currentTarget.value)} placeholder="Enter an approved non-PII value" /><SimpleGrid cols={2}><NumberInput label="Entities" min={1} max={1000} value={count} onChange={setCount} allowDecimal={false} />{destination !== 'MASKED_JSON' ? <NumberInput label="Reserve for hours" min={1} max={720} value={holdHours} onChange={setHoldHours} allowDecimal={false} /> : null}</SimpleGrid><Text size="xs" c="dimmed">{destination === 'MASKED_JSON' ? 'Searches complete masked capsule versions and returns frozen JSON rows through a governed extract task.' : 'Searches the QA environment, reserves matching entities, and downloads a key manifest.'}</Text><Button variant="subtle" size="xs" onClick={() => onOpenAdvanced('find-fill')}>More criteria and gap filling <IconArrowRight size={14} /></Button></> : null}
        {kind === 'ENTITY_CLONE' ? <><Select searchable label="Published entity architecture" data={sourceOptions} value={entityId} onChange={setEntityId} /><Select searchable label="Captured entity" data={(capsules.data || []).filter(item => item.status === 'ACTIVE').map(item => ({ value: String(item.id), label: `${item.canonicalKey} · v${item.currentVersion} · ${item.totalRows} rows` }))} value={capsuleId} onChange={setCapsuleId} /><Select searchable label="Target database" data={targetOptions} value={targetId} onChange={setTargetId} /><SimpleGrid cols={2}><NumberInput label="Copies" min={1} max={1000} value={count} onChange={setCount} allowDecimal={false} /><TextInput label="Target schema (optional)" value={schema} onChange={e => setSchema(e.currentTarget.value)} /></SimpleGrid><Text size="xs" c="dimmed">Every clone receives new keys. The preview checks target collisions, dependencies and incomplete captures.</Text></> : null}
        {kind === 'ENVIRONMENT_CLONE' ? <><Select searchable label="Available snapshot" data={(snapshots.data || []).map(item => ({ value: String(item.id), label: `${item.name} · ${item.provider} · ${item.tableCount} tables` }))} value={snapshotId} onChange={setSnapshotId} /><TextInput label="New virtual database name" value={copyName} onChange={e => setCopyName(e.currentTarget.value)} />
          {selectedSnapshot?.provider === 'POOL' ? <Select searchable label="Where to materialize" placeholder="Choose explicitly" data={[{ value: 'EMBEDDED', label: 'Embedded H2 workspace' }, ...targetOptions]} value={vdbTargetId} onChange={setVdbTargetId} /> : null}
          {selectedSnapshot?.provider === 'ZFS' ? <><Select searchable label="ZFS target environment" data={(virtualTargets.data || []).map(item => ({ value: String(item.id), label: item.name }))} value={virtualEnvironmentId} onChange={setVirtualEnvironmentId} />{engineReadiness.data?.ready !== true ? <Alert color="yellow" title="ZFS engine is not ready">{engineReadiness.data?.message || 'Waiting for engine checks.'}</Alert> : null}</> : null}
          {selectedSnapshot?.provider === 'CONTAINER' ? <Text size="xs" c="dimmed">This provider creates a container-backed copy in the configured local container runtime.</Text> : null}
          <Text size="xs" c="dimmed">The provider checks the snapshot and target before provisioning. A POOL snapshot materialized in H2 may not preserve every source-engine behavior.</Text></> : null}
      </Stack></Paper>
      <Paper withBorder p="md"><Stack gap="sm"><Text fw={800}>2 · Choose where it goes</Text><SimpleGrid cols={2} spacing="xs">{allowed.map(item => <Paper key={item.id} p="sm" withBorder onClick={() => item.available && setDestination(item.id)} style={{ cursor: item.available ? 'pointer' : 'default', borderColor: destination === item.id ? 'var(--mantine-color-blue-6)' : undefined, opacity: item.available ? 1 : .5 }}><Text fw={650} size="sm">{item.label}</Text><Text size="xs" c="dimmed">{item.description}</Text></Paper>)}</SimpleGrid>
        {kind === 'GENERATE' && destination === 'APPROVED_API_FLOW' ? <Alert color={selectedSpec?.plan.setup ? 'blue' : 'yellow'} title={selectedSpec?.plan.setup ? 'Published API flow selected' : 'Setup binding needed'}>{selectedSpec?.plan.setup ? `Flow ${selectedSpec.plan.setup.flowId} · input ${selectedSpec.plan.setup.inputName}. The flow may require its own approval before launch.` : 'Open Data from test cases, bind a published API flow to this specification, and save it.'}</Alert> : null}
        {kind === 'GENERATE' && ['KAFKA', 'HTTP', 'JMS'].includes(destination) ? <Select searchable label={destination === 'KAFKA' ? 'Approved Kafka topic' : destination === 'JMS' ? 'Approved JMS queue' : 'Approved HTTP endpoint'} placeholder="Choose a server-configured destination" data={deliveryTargets.data?.[destination] || []} value={deliveryTarget} onChange={setDeliveryTarget} description="Credentials and destination addresses stay on the server. A run sends only after preview and confirmation." /> : null}
        <Divider label="Connector availability" />
        <Group gap="xs">{(catalog.data?.destinations || []).filter(item => !item.available && ['KAFKA', 'HTTP', 'JMS'].includes(item.id)).map(item => <Badge key={item.id} color="gray" variant="outline">{item.label} · configuration needed</Badge>)}</Group>
        <Text size="xs" c="dimmed">Destination credentials stay in managed connections. A request never contains a broker password or API key.</Text>
      </Stack></Paper>
    </SimpleGrid>
    <Paper withBorder p="md"><Stack gap="sm"><Group justify="space-between"><Text fw={800}>3 · Preview and run</Text><Group gap="xs"><Button variant="light" leftSection={<IconSearch size={16} />} disabled={!canProceed || busy} loading={busy && !previewCurrent} onClick={() => void act('preview')}>Preview</Button><Button leftSection={<IconPlayerPlay size={16} />} disabled={!previewCurrent || !canProceed || busy || (kind === 'ENTITY_CLONE' && clonePreview?.status === 'BLOCKED') || ((kind === 'ENVIRONMENT_CLONE' || ['KAFKA', 'HTTP', 'JMS'].includes(destination)) && !confirm)} loading={busy && previewCurrent} onClick={() => void act('run')}>{kind === 'QUERY' ? destination === 'MASKED_JSON' ? 'Extract masked data' : 'Reserve matching data' : kind === 'ENTITY_CLONE' ? 'Clone entity' : kind === 'ENVIRONMENT_CLONE' ? 'Provision copy' : 'Generate data'}</Button></Group></Group>
        {error ? <Alert color="red" title="Request needs attention" withCloseButton onClose={() => setError('')}>{error}</Alert> : null}
        {preview && !previewCurrent ? <Alert color="yellow">The settings changed. Preview again before running.</Alert> : null}
        {generationPreview ? <><Text size="sm">Sample records from the reviewed specification</Text><Code block>{JSON.stringify(generationPreview.data.slice(0, 5), null, 2)}</Code></> : null}
        {searchPreview ? <Alert color={searchPreview.shortfall ? 'yellow' : 'green'} title={`${searchPreview.availableCount} of ${searchPreview.requestedCount} available`}>{searchPreview.matchingCount} match the index · {searchPreview.shortfall} short. {searchPreview.coverage}</Alert> : null}
        {clonePreview ? <><Badge color={clonePreview.status === 'BLOCKED' ? 'red' : 'blue'}>{clonePreview.status}</Badge><Text size="sm">{clonePreview.message}</Text>{clonePreview.blockers?.map((blocker, index) => <Alert key={index} color="red">{blocker}</Alert>)}<Table striped><Table.Thead><Table.Tr><Table.Th>Table</Table.Th><Table.Th>Rows per copy</Table.Th><Table.Th>Rows to insert</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{clonePreview.tables.map((item, index) => <Table.Tr key={`${item.table}-${index}`}><Table.Td>{item.table}</Table.Td><Table.Td>{item.rowsPerCopy ?? 0}</Table.Td><Table.Td>{item.rowsToInsert ?? 0}</Table.Td></Table.Tr>)}</Table.Tbody></Table></> : null}
        {kind === 'ENVIRONMENT_CLONE' && previewCurrent && selectedSnapshot ? <><Alert color="blue" title="Snapshot selected">{selectedSnapshot.name} · {selectedSnapshot.provider} · {selectedSnapshot.tableCount} tables · {selectedSnapshot.rowCount} rows. New copy: {copyName.trim()}. Target: {selectedSnapshot.provider === 'ZFS' ? virtualTargets.data?.find(item => String(item.id) === virtualEnvironmentId)?.name : selectedSnapshot.provider === 'POOL' ? vdbTargetId === 'EMBEDDED' ? 'Embedded H2' : targetOptions.find(item => item.value === vdbTargetId)?.label : 'Container runtime'}.</Alert><Checkbox label="I reviewed this snapshot and want to create a new writable virtual database" checked={confirm} onChange={e => setConfirm(e.currentTarget.checked)} /></> : null}
        {kind === 'GENERATE' && previewCurrent && ['KAFKA', 'HTTP', 'JMS'].includes(destination) ? <Checkbox label={`I reviewed this output and want to send it to ${deliveryTarget || 'the selected destination'}`} checked={confirm} onChange={e => setConfirm(e.currentTarget.checked)} /> : null}
        {runReceipt ? <Alert color={runReceipt.status === 'COMPLETED' ? 'green' : runReceipt.status === 'UNCERTAIN' || runReceipt.status === 'FAILED' ? 'red' : 'blue'} title={`Run ${runReceipt.status}`}>Receipt {runReceipt.id} · {runReceipt.completedCount} / {runReceipt.requestedCount} complete. {runReceipt.message}</Alert> : null}
        {generationResult?.runId ? <><Alert color="blue" title={`${generationResult.count} records generated`}>Run {generationResult.runId} · SHA-256 {generationResult.sha256}.</Alert><Group>{(['JSON', 'CSV', 'XLSX'] as const).map(format => <Button key={format} variant={format === destination ? 'filled' : 'light'} size="xs" leftSection={format === 'XLSX' ? <IconFileSpreadsheet size={15} /> : <IconDownload size={15} />} component="a" href={`${ROOT}/data-specs/${generationResult.specId}/runs/${generationResult.runId}/download?format=${format.toLowerCase()}`} download>Download {format}</Button>)}</Group>{destination === 'APPROVED_API_FLOW' ? <Alert color="blue" title={`API flow ${setupRun?.status || 'not prepared'}`}>{setupRun?.message || 'The generated records are bound to the approved flow.'}{setupRun?.status === 'APPROVED' && runReceipt ? <Button ml="sm" size="xs" onClick={() => void apiPost<RecipeRun>(`${ROOT}/data-recipes/runs/${runReceipt.id}/launch`, {}).then(next => { setRunReceipt(next); setResult(next.result); }).catch(e => setError(errorMessage(e)))}>Launch approved flow</Button> : null}</Alert> : null}</> : null}
        {generationResult?.runId && ['KAFKA', 'HTTP', 'JMS'].includes(destination) && runReceipt?.result.delivery ? <Alert color={runReceipt.status === 'COMPLETED' ? 'green' : 'orange'} title={`${destination} delivery ${runReceipt.status}`}>{runReceipt.completedCount} of {runReceipt.requestedCount} records acknowledged. Review the shared receipt before retrying any uncertain send.</Alert> : null}
        {kind === 'QUERY' && result && destination === 'RESERVATION_MANIFEST' ? <><Alert color="green" title="Reservation recorded">{(result as SearchResult).availableCount} matching entities reserved. Preview ID {(result as SearchResult).id}.</Alert><Button component="a" href={`${ROOT}/find-fill/${(result as SearchResult).id}/manifest.csv`} download size="xs" leftSection={<IconDownload size={15} />}>Download reservation manifest</Button></> : null}
        {kind === 'QUERY' && result && destination === 'MASKED_JSON' ? <><Alert color={(result as ExtractResult).status === 'SUCCEEDED' ? 'green' : 'yellow'} title={`Masked extract ${(result as ExtractResult).status}`}>{(result as ExtractResult).message || 'The indexed extract task checked current masked capsule versions.'}</Alert>{(result as ExtractResult).status === 'SUCCEEDED' ? <Button component="a" href={`/api/tasks/${(result as ExtractResult).taskId}/runs/${(result as ExtractResult).runId}/download`} download size="xs" leftSection={<IconDownload size={15} />}>Download masked entity JSON</Button> : null}</> : null}
        {kind === 'ENTITY_CLONE' && result ? <><Alert color={(result as CloneResult).status === 'SUCCEEDED' ? 'green' : 'yellow'} title={`Clone ${(result as CloneResult).status}`}>{(result as CloneResult).message} · run #{(result as CloneResult).runId}</Alert><Button component="a" href={`/api/business-entities/entity-tasks/${(result as CloneResult).runId}/key-mappings`} target="_blank" size="xs" variant="light">Open key mapping receipt</Button></> : null}
        {operation?.id ? <Alert color={operation.status === 'FAILED' ? 'red' : operation.status === 'COMPLETED' ? 'green' : 'blue'} title={`Virtual database ${operation.status}`}>{operation.error || operation.message} · operation {operation.id}</Alert> : null}
        {!preview && !result && !error ? <Text size="sm" c="dimmed">Preview reads or calculates only. The run button becomes available for the exact settings you reviewed.</Text> : null}
      </Stack></Paper>
    <Text size="xs" c="dimmed">Advanced generation, multi-condition search, mapping, and API-flow design remain available in their dedicated workspaces.</Text>
  </Stack>;
}
