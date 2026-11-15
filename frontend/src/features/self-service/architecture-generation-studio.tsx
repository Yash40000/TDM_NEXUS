'use client';

import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Accordion, Alert, Badge, Button, Checkbox, Divider, Group, NumberInput, Paper, Progress,
  Select, SimpleGrid, Stack, Text, Textarea, TextInput, Title,
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { IconArrowRight, IconDatabase, IconPlayerPlay, IconRefresh, IconSparkles } from '@tabler/icons-react';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';

const BASE = '/api/self-service/architecture-generation';
type Architecture = { entityId: number; name: string; domain: string; currentVersionNo: number; applicationCount: number; tableCount: number };
type TargetOption = { id: number; name: string; engine: string; environment?: string };
type QaEnvironment = { id: number; name: string; active: boolean; connections: { applicationKey: string; dataSourceId: number; schemaName: string }[] };
type Generator = { name: string; label: string; description: string; readiness: string };
type TableChoice = { tableKey: string; applicationId: string; applicationLabel: string; table: string; rows: number; included: boolean };
type ColumnChoice = { tableKey: string; column: string; dataType: string; length: number; scale: number; nullable: boolean; relationshipKey: boolean; generator: string | null; param1: string | null; param2: string | null; reason: string; needsReview: boolean };
type TargetChoice = { applicationId: string; datasetId: number | null; targetDataSourceId: number | null; targetSchema: string | null; loadAction: string };
type IdentityLink = { parentTableKey: string; parentColumn: string; childTableKey: string; childColumn: string; parentAttribute: string; childAttribute: string };
type Design = { id: string; entityId: number; entityName: string; architectureVersion: number; scenario: string; rootCount: number; rootTableKey: string; status: string; designSource: string; tables: TableChoice[]; columns: ColumnChoice[]; targets: TargetChoice[]; identityLinks: IdentityLink[]; warnings: string[]; planId: number | null; runId: string | null; environmentId: number | null };
type RunApplication = { applicationSliceLabel?: string; name?: string; status?: string; targetType?: string; targetSchema?: string; targetDataSourceName?: string; rowsProcessed?: number; message?: string; tableStates?: { table?: string; rowsProcessed?: number; plannedRows?: number; state?: string }[]; executionMetrics?: { rowsTotal?: number; percent?: number }; outputEvidence?: { fileName?: string; downloadUrl?: string; rowCount?: number; expiresAt?: string; artifactStatus?: string } };
type RunStatus = { status: string; applications?: RunApplication[] };
const FINISHED = new Set(['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED', 'PARTIAL_FAILED', 'CANCELLED', 'RECONCILED', 'RECONCILIATION_FAILED', 'CERTIFIED']);

function statusColor(value: string) {
  if (['COMPLETED', 'RECONCILED', 'CERTIFIED'].includes(value)) return 'green';
  if (value.includes('FAILED') || value === 'CANCELLED') return 'red';
  if (value === 'RUNNING') return 'blue';
  if (value === 'AWAITING_APPROVAL' || value === 'COMPLETED_WITH_WARNINGS') return 'yellow';
  return 'gray';
}
function statusLabel(value: string) { return value.replaceAll('_', ' ').toLowerCase().replace(/^./, (letter) => letter.toUpperCase()); }

function message(error: unknown) { return error instanceof Error ? error.message : 'Please review the request and try again.'; }

export function ArchitectureGenerationStudio({ initialDesignId }: { initialDesignId?: string | null }) {
  const { can } = usePermissions();
  const architectures = useQuery({ queryKey: ['self-service-generation-architectures'], queryFn: () => apiFetch<Architecture[]>(`${BASE}/architectures`) });
  const targets = useQuery({ queryKey: ['self-service-generation-targets'], queryFn: () => apiFetch<TargetOption[]>(`${BASE}/targets`) });
  const environments = useQuery({ queryKey: ['self-service-generation-environments'], queryFn: () => apiFetch<QaEnvironment[]>('/api/environments') });
  const generators = useQuery({ queryKey: ['self-service-generation-generators'], queryFn: () => apiFetch<Generator[]>(`${BASE}/generators`) });
  const history = useQuery({ queryKey: ['self-service-generation-history'], queryFn: () => apiFetch<Design[]>(BASE) });
  const [scenario, setScenario] = useState('Create 1000 new insurance customers with linked policies and billing accounts for QA.');
  const [rootCount, setRootCount] = useState<number | string>(1000);
  const [entityId, setEntityId] = useState<string | null>(null);
  const [environmentId, setEnvironmentId] = useState<string | null>(null);
  const [provider, setProvider] = useState<string | null>(null);
  const [modelId, setModelId] = useState('openai/gpt-oss-20b');
  const [apiKey, setApiKey] = useState('');
  const [hostedConsent, setHostedConsent] = useState(false);
  const [design, setDesign] = useState<Design | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const status = useQuery({
    queryKey: ['self-service-generation-status', design?.id],
    queryFn: () => apiFetch<RunStatus>(`${BASE}/${design?.id}/status`),
    enabled: Boolean(design?.id && design.runId),
    refetchInterval: (query) => FINISHED.has((query.state.data as RunStatus | undefined)?.status || '') ? false : 3000,
  });
  const liveStatus = design?.runId ? (status.data?.status || design.status) : (design?.status || 'PREVIEW');
  const selectedApplications = useMemo(() => new Set(design?.tables.filter((table) => table.included).map((table) => table.applicationId) || []), [design?.tables]);
  const selectedTables = design?.tables.filter((table) => table.included) || [];
  const totalRows = selectedTables.reduce((sum, table) => sum + Number(table.rows || 0), 0);

  const updateTable = (tableKey: string, change: Partial<TableChoice>) => setDesign((current) => current && ({
    ...current, tables: current.tables.map((table) => table.tableKey === tableKey ? { ...table, ...change } : table),
  }));
  const updateColumn = (tableKey: string, columnName: string, change: Partial<ColumnChoice>) => setDesign((current) => current && ({
    ...current, columns: current.columns.map((column) => column.tableKey === tableKey && column.column === columnName ? { ...column, ...change } : column),
  }));
  const updateTarget = (applicationId: string, change: Partial<TargetChoice>) => setDesign((current) => current && ({
    ...current, targets: current.targets.map((target) => target.applicationId === applicationId ? { ...target, ...change } : target),
  }));

  const preview = async () => {
    setBusy(true); setError(null);
    try {
      const result = await apiPost<Design>(`${BASE}/preview`, {
        scenario, entityId: entityId ? Number(entityId) : null, rootCount: Number(rootCount),
        environmentId: environmentId ? Number(environmentId) : null,
        providerId: provider, modelId: provider ? modelId : null,
        apiKey: provider ? apiKey : null, hostedConsent: provider ? hostedConsent : false,
      });
      setDesign(result); history.refetch();
      notifications.show({ color: 'green', title: 'Generation proposal ready', message: 'Review table counts, every rule and target routes before launch.' });
    } catch (failure) { setError(message(failure)); }
    finally { setApiKey(''); setBusy(false); }
  };
  const review = async () => {
    if (!design) return;
    setBusy(true); setError(null);
    try {
      const result = await apiPost<Design>(`${BASE}/${design.id}/review`, {
        tables: design.tables, columns: design.columns,
        targets: design.targets.filter((target) => selectedApplications.has(target.applicationId)),
        environmentId: design.environmentId,
      });
      setDesign(result); history.refetch();
      notifications.show({ color: 'green', title: 'Design reviewed', message: 'The frozen request is ready for governed planning.' });
    } catch (failure) { setError(message(failure)); }
    finally { setBusy(false); }
  };
  const launch = async () => {
    if (!design) return;
    setBusy(true); setError(null);
    try {
      const result = await apiPost<Design>(`${BASE}/${design.id}/launch`, {});
      setDesign(result); history.refetch();
      if (result.runId) status.refetch();
      notifications.show({ color: result.status === 'SUBMITTED' ? 'green' : 'yellow',
        title: result.status === 'SUBMITTED' ? 'Generation submitted' : 'Plan needs approval',
        message: result.status === 'SUBMITTED' ? `Run ${result.runId || ''} is tracked below.` : `Execution plan ${result.planId} awaits governance approval.` });
    } catch (failure) { setError(message(failure)); history.refetch(); }
    finally { setBusy(false); }
  };
  const open = async (id: string) => {
    setError(null);
    try { setDesign(await apiFetch<Design>(`${BASE}/${id}`)); }
    catch (failure) { setError(message(failure)); }
  };

  useEffect(() => { if (initialDesignId) void open(initialDesignId); }, [initialDesignId]);

  return <Stack gap="md" maw={1280}>
    <Paper withBorder radius="lg" p="lg">
      <Group justify="space-between" align="flex-start" mb="md">
        <div><Title order={2}>Describe the data you need</Title><Text size="sm" c="dimmed">One request creates a reviewed, request-specific generation plan from a published Entity Architecture.</Text></div>
        <Badge color="blue" variant="light">Review before provision</Badge>
      </Group>
      <Stack gap="sm">
        <Textarea label="QA request" minRows={2} autosize maxRows={5} value={scenario} onChange={(event) => { const next = event.currentTarget.value; setScenario(next); const found = next.match(/\b([1-9][0-9]{0,4}(?:,[0-9]{3})?)\b(?:\s+[A-Za-z]+){0,5}\s+(?:customers?|records?|rows?|polic(?:y|ies)|accounts?|claims?)\b/i); if (found) setRootCount(Number(found[1].replace(',', ''))); }} placeholder="Create 1000 new customers with linked policies and billing accounts for QA" />
        <SimpleGrid cols={{ base: 1, md: 3 }}>
          <NumberInput label="Root records" min={1} max={50000} allowDecimal={false} thousandSeparator="," value={rootCount} onChange={setRootCount} description="Exactly this many customers or other root entities" />
          <Select searchable clearable label="Published architecture" placeholder="Find automatically, or choose" data={(architectures.data || []).map((item) => ({ value: String(item.entityId), label: `${item.name} · v${item.currentVersionNo}` }))} value={entityId} onChange={setEntityId} />
          <Select searchable clearable label="QA environment" placeholder="Choose a managed QA environment" data={(environments.data || []).filter((item) => item.active).map((item) => ({ value: String(item.id), label: item.name }))} value={environmentId} onChange={setEnvironmentId} />
          <Select label="AI rule assistant" data={[{ value: 'none', label: 'Catalog proposal (no model key)' }, { value: 'groq', label: 'Groq session model' }, { value: 'openai', label: 'OpenAI session model' }]} value={provider || 'none'} onChange={(value) => { setProvider(value === 'none' ? null : value); setModelId(value === 'openai' ? 'gpt-4.1-mini' : 'openai/gpt-oss-20b'); setHostedConsent(false); }} />
        </SimpleGrid>
        {provider ? <SimpleGrid cols={{ base: 1, md: 2 }}><TextInput label="Model ID" value={modelId} onChange={(event) => setModelId(event.currentTarget.value)} /><TextInput label="Session API key" type="password" autoComplete="off" value={apiKey} onChange={(event) => setApiKey(event.currentTarget.value)} description="Used once for this proposal; cleared from the form after the request" /></SimpleGrid> : null}
        {provider ? <Checkbox label="I approve sending this scenario and column metadata to the selected hosted model. Source record values are not sent." checked={hostedConsent} onChange={(event) => setHostedConsent(event.currentTarget.checked)} /> : null}
        <Group justify="flex-end"><Button leftSection={<IconSparkles size={16} />} loading={busy} disabled={!can('provision.run') || scenario.trim().length < 12 || !Number(rootCount) || Boolean(provider && (!apiKey || !hostedConsent))} onClick={preview}>Prepare proposal</Button></Group>
      </Stack>
    </Paper>
    {error ? <Alert color="red" title="Request needs attention" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
    {design ? <>
      <Paper withBorder radius="lg" p="lg">
        <Group justify="space-between" align="flex-start" mb="xs"><div><Text fw={750} size="lg">{design.entityName}</Text><Text size="sm" c="dimmed">Published architecture v{design.architectureVersion} · request {design.id}</Text></div><Badge color={statusColor(liveStatus)}>{statusLabel(liveStatus)}</Badge></Group>
        <SimpleGrid cols={{ base: 1, sm: 3 }} mb="sm"><Text><b>{design.rootCount.toLocaleString()}</b> root records</Text><Text><b>{selectedTables.length}</b> tables · {totalRows.toLocaleString()} total rows</Text><Text><b>{selectedApplications.size}</b> application targets</Text></SimpleGrid>
        <Text size="sm" c="dimmed">{design.designSource === 'RULE_CATALOG' ? 'Catalog proposal; AI was not used.' : 'AI suggestions validated against the generator catalog.'} Published rules remain unchanged.</Text>
        {(design.identityLinks || []).filter((link) => selectedTables.some((table) => table.tableKey === link.childTableKey)).map((link) => <Text key={`${link.childTableKey}.${link.childColumn}`} size="sm" c="teal">Shared identity: {link.parentTableKey}.{link.parentColumn} → {link.childTableKey}.{link.childColumn}; {link.childAttribute} follows {link.parentAttribute}.</Text>)}
        {design.warnings.map((warning) => <Text key={warning} size="xs" c="dimmed">{warning}</Text>)}
      </Paper>
      {design.status === 'PREVIEW' ? <>
        <Paper withBorder radius="lg" p="lg"><Title order={3} mb="xs">1. Review linked tables and counts</Title><Text size="sm" c="dimmed" mb="sm">The root count is fixed. Each linked table has its own exact row count; exclude branches the scenario does not need.</Text>
          <Stack gap={6}>{design.tables.map((table) => <Group key={table.tableKey} justify="space-between" wrap="nowrap"><Checkbox checked={table.included} disabled={table.tableKey === design.rootTableKey} onChange={(event) => updateTable(table.tableKey, { included: event.currentTarget.checked })} label={`${table.applicationLabel} / ${table.table}${table.tableKey === design.rootTableKey ? ' · root' : ''}`} /><NumberInput aria-label={`${table.table} rows`} w={150} min={1} max={50000} allowDecimal={false} value={table.rows} disabled={!table.included || table.tableKey === design.rootTableKey} onChange={(value) => updateTable(table.tableKey, { rows: Number(value) })} /></Group>)}</Stack>
        </Paper>
        <Paper withBorder radius="lg" p="lg"><Title order={3} mb="xs">2. Review field rules</Title><Text size="sm" c="dimmed" mb="sm">Search the generator library in each field. Relationship values are linked by the deterministic compiler.</Text>
          <Accordion multiple variant="separated">{selectedTables.map((table) => <Accordion.Item key={table.tableKey} value={table.tableKey}><Accordion.Control>{table.table} <Badge ml="xs" size="sm" color={design.columns.some((column) => column.tableKey === table.tableKey && column.needsReview) ? 'yellow' : 'gray'}>{design.columns.filter((column) => column.tableKey === table.tableKey).length} fields</Badge></Accordion.Control><Accordion.Panel><Stack gap="sm">{design.columns.filter((column) => column.tableKey === table.tableKey).map((column) => <SimpleGrid key={column.column} cols={{ base: 1, md: 4 }} spacing="xs" style={{ alignItems: 'end' }}><div><Text fw={650} size="sm">{column.column} {column.relationshipKey ? <Badge size="xs">LINK</Badge> : null}</Text><Text size="xs" c="dimmed">{column.dataType}{column.length > 0 ? `(${column.length}${column.scale ? `,${column.scale}` : ''})` : ''} · {column.reason}</Text></div><Select searchable disabled={column.generator === 'LOOKUP'} label="Generator" data={column.generator === 'LOOKUP' ? [{ value: 'LOOKUP', label: 'Linked customer identity' }] : (generators.data || []).map((item) => ({ value: item.name, label: item.label || item.name }))} value={column.generator} onChange={(value) => updateColumn(table.tableKey, column.column, { generator: value })} /><TextInput disabled={column.generator === 'LOOKUP'} label="Parameter 1" value={column.param1 || ''} onChange={(event) => updateColumn(table.tableKey, column.column, { param1: event.currentTarget.value || null })} /><TextInput disabled={column.generator === 'LOOKUP'} label="Parameter 2" value={column.param2 || ''} onChange={(event) => updateColumn(table.tableKey, column.column, { param2: event.currentTarget.value || null })} /></SimpleGrid>)}</Stack></Accordion.Panel></Accordion.Item>)}</Accordion>
        </Paper>
        <Paper withBorder radius="lg" p="lg"><Title order={3} mb="xs">3. Route the result</Title><Text size="sm" c="dimmed" mb="sm">INSERT appends fresh records. Choose each authorized QA database and schema; no source schema is written.</Text>
          <Select searchable clearable label="Managed QA environment" placeholder="Choose the environment that owns these targets" mb="md" data={(environments.data || []).filter((item) => item.active).map((item) => ({ value: String(item.id), label: item.name }))} value={design.environmentId ? String(design.environmentId) : null} onChange={(value) => setDesign((current) => current && ({ ...current, environmentId: value ? Number(value) : null }))} />
          <Stack gap="sm">{design.targets.filter((target) => selectedApplications.has(target.applicationId)).map((target) => <SimpleGrid key={target.applicationId} cols={{ base: 1, md: 3 }} style={{ alignItems: 'end' }}><Text fw={650}>{design.tables.find((table) => table.applicationId === target.applicationId)?.applicationLabel || target.applicationId}</Text><Select searchable label="Target database" placeholder="Search target" data={(targets.data || []).map((option) => ({ value: String(option.id), label: `${option.name} · ${option.engine}` }))} value={target.targetDataSourceId ? String(target.targetDataSourceId) : null} onChange={(value) => updateTarget(target.applicationId, { targetDataSourceId: value ? Number(value) : null })} /><TextInput label="Target schema" placeholder="qa_schema" value={target.targetSchema || ''} onChange={(event) => updateTarget(target.applicationId, { targetSchema: event.currentTarget.value })} /></SimpleGrid>)}</Stack>
          <Divider my="md" /><Group justify="flex-end"><Button loading={busy} onClick={review} disabled={!selectedApplications.size || design.targets.filter((target) => selectedApplications.has(target.applicationId)).some((target) => !target.targetDataSourceId || !target.targetSchema)}>Approve this design for planning <IconArrowRight size={15} style={{ marginLeft: 6 }} /></Button></Group>
        </Paper>
      </> : null}
      {design.status === 'REVIEWED' ? <Paper withBorder radius="lg" p="lg"><Title order={3}>Ready to provision</Title><Text size="sm" c="dimmed" mb="md">{design.rootCount.toLocaleString()} root records, {totalRows.toLocaleString()} total rows, {selectedApplications.size} independently routed application targets. The published architecture remains unchanged.</Text><Button leftSection={<IconPlayerPlay size={16} />} loading={busy} onClick={launch}>Create plan and launch reviewed data</Button></Paper> : null}
      {design.status === 'AWAITING_APPROVAL' ? <Paper withBorder radius="lg" p="lg"><Text fw={700}>Approval requested for plan #{design.planId}</Text><Text size="sm" c="dimmed" mb="sm">A different authorized reviewer must approve this plan. Then launch the same frozen design here.</Text><Button loading={busy} variant="light" onClick={launch}>Launch approved plan</Button></Paper> : null}
      {design.planId ? <Paper withBorder radius="lg" p="lg">
        <Group justify="space-between" align="flex-start"><div><Text fw={750}>Delivery status</Text><Text size="sm" c="dimmed">Plan #{design.planId} · Run {design.runId || 'awaiting approval'}</Text></div><Group><Badge color={statusColor(liveStatus)} size="lg">{statusLabel(liveStatus)}</Badge><Button variant="subtle" leftSection={<IconRefresh size={15} />} onClick={() => { status.refetch(); history.refetch(); }}>Refresh</Button>{design.runId && ['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'RECONCILED', 'CERTIFIED'].includes(liveStatus) && design.entityName.startsWith('Insurance demo -') ? <Button component="a" href="/insurance-sim" variant="light">Open QA insurance app</Button> : null}</Group></Group>
        {design.runId && !status.data && !status.isError ? <Text size="sm" mt="sm">Checking the run status…</Text> : null}
        {status.isError ? <Alert color="red" title="Run status could not load" mt="md">{message(status.error)} Refresh to try again.</Alert> : null}
        {status.data?.applications?.some((application) => application.targetType === 'XLSX' && application.outputEvidence?.downloadUrl) ? <Paper withBorder radius="md" p="md" mt="md">
          <Text fw={700}>Your generated data</Text>
          <Text size="sm" c="dimmed" mb="sm">Download the generated rows used in this run. Each workbook contains a sheet for every table in that application.</Text>
          <Group gap="sm">{status.data.applications.filter((application) => application.targetType === 'XLSX' && application.outputEvidence?.downloadUrl).map((application, index) => <Button key={`${application.applicationSliceLabel || application.name || index}-download`} component="a" href={application.outputEvidence?.downloadUrl || '#'} variant="light" download={application.outputEvidence?.fileName || undefined}>Download {application.applicationSliceLabel || application.name || `application ${index + 1}`} XLSX</Button>)}</Group>
        </Paper> : null}
        {status.data?.applications?.some((application) => application.targetType !== 'XLSX') ? <SimpleGrid cols={{ base: 1, md: 2 }} mt="md">{status.data.applications.filter((application) => application.targetType !== 'XLSX').map((application, index) => {
          const rows = Number(application.rowsProcessed || 0);
          const planned = Number(application.executionMetrics?.rowsTotal || 0);
          const progress = planned > 0 ? Math.min(100, Math.round(rows / planned * 100)) : 0;
          return <Paper key={`${application.applicationSliceLabel || application.name || index}-${index}`} withBorder radius="md" p="md">
            <Group justify="space-between"><Text fw={700}>{application.applicationSliceLabel || application.name || `Application ${index + 1}`}</Text><Badge color={statusColor(application.status || liveStatus)}>{statusLabel(application.status || liveStatus)}</Badge></Group>
            <Text size="xs" c="dimmed">{[application.targetDataSourceName, application.targetSchema].filter(Boolean).join(' / ')}</Text>
            <Text size="sm" mt="xs">{rows.toLocaleString()}{planned ? ` / ${planned.toLocaleString()}` : ''} rows {application.targetType === 'XLSX' ? 'in workbook' : 'delivered'}</Text>
            {planned ? <Progress value={progress} color={statusColor(application.status || liveStatus)} mt={6} /> : null}
            {application.tableStates?.length ? <Stack gap={3} mt="sm">{application.tableStates.map((table, tableIndex) => <Group key={`${table.table}-${tableIndex}`} justify="space-between"><Text size="xs">{table.table}</Text><Text size="xs" c="dimmed">{Number(table.rowsProcessed || 0).toLocaleString()} / {Number(table.plannedRows || 0).toLocaleString()}</Text></Group>)}</Stack> : null}
            {application.message && (application.status || '').includes('FAIL') ? <Text size="xs" c="red" mt="xs">{application.message}</Text> : null}
          </Paper>;
        })}</SimpleGrid> : null}
      </Paper> : null}
    </> : null}
    {history.data?.length ? <Paper withBorder radius="lg" p="md"><Text fw={700} mb="xs">Recent requests</Text><Group gap="xs">{history.data.slice(0, 8).map((item) => <Button key={item.id} size="xs" variant="light" leftSection={<IconDatabase size={13} />} onClick={() => open(item.id)}>{item.rootCount} roots · {statusLabel(item.id === design?.id ? liveStatus : item.status)}</Button>)}</Group></Paper> : null}
  </Stack>;
}
