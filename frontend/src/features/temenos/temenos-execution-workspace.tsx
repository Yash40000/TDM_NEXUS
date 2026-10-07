'use client';

import { useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, Group, Paper, Select, SimpleGrid, Stack, Text, TextInput } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import { DatabaseObjectInput } from './database-object-input';
import { usePermissions } from '@/lib/use-permissions';
import { TemenosCloneLifecycle } from './temenos-clone-lifecycle';

type Run = { id: string; status: string; deliveryState: string; recordCount: number; stagedRecords: number; chunkCount: number; attempt: number; createdAt: string; expiresAt: string; message: string; failureCode?: string | null };
type Target = { application: string; schema: string; table: string; key: string; payload: string };
type Plan = { id: string; executionId: string; targetDataSourceId: number; status: string; message: string; tables: Target[]; checks: string[] };
type Output = { table: string; recid: string; maskedXml: string };
const executions = '/api/discovery/temenos/executions';
const deliveries = '/api/discovery/temenos/deliveries';
const active = (run?: Run) => !!run && ['QUEUED', 'RUNNING', 'STAGING'].includes(run.status);

/** A completed encrypted snapshot is reused for delivery; errors never auto-replay writes. */
export function TemenosExecutionWorkspace({ workspaceId, tables, sources, enabled, recoveryEnabled = false, lifecycleEnabled = false }: {
  workspaceId: string;
  tables: { name: string; physical: string; key: string; payload: string }[];
  sources: { id: number; name: string; kind: string; role: string; environment?: string }[];
  enabled: boolean;
  recoveryEnabled?: boolean;
  lifecycleEnabled?: boolean;
}) {
  const { can } = usePermissions();
  const canDeliver = can('admin.all');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [offset, setOffset] = useState(0);
  const [targetId, setTargetId] = useState<number | null>(null);
  const [mappings, setMappings] = useState<Target[]>(() => tables.map(t => ({ application: t.name, schema: '', table: t.physical, key: t.key, payload: t.payload })));
  const [confirmed, setConfirmed] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const history = useQuery({ queryKey: ['temenos-executions', workspaceId], queryFn: () => apiFetch<Run[]>(`${executions}?workspaceId=${encodeURIComponent(workspaceId)}`), enabled, retry: false,
    refetchInterval: q => q.state.data?.some(active) ? 2000 : false });
  const selected = history.data?.find(r => r.id === selectedId);
  const ready = selected?.status === 'READY';
  const records = useQuery({ queryKey: ['temenos-execution-records', selectedId, offset], queryFn: () => apiFetch<{ total: number; records: Output[] }>(`${executions}/${selectedId}/records?offset=${offset}&limit=10`), enabled: enabled && ready, retry: false });
  const plans = useQuery({ queryKey: ['temenos-deliveries', selectedId], queryFn: () => apiFetch<Plan[]>(`${deliveries}?executionId=${selectedId}`), enabled: enabled && ready && canDeliver, retry: false,
    refetchInterval: q => q.state.data?.some(p => p.status === 'LOADING') ? 2000 : false });
  async function action(work: () => Promise<void>) {
    setBusy(true); setError('');
    try { await work(); }
    catch (e) { setError(e instanceof Error ? e.message : 'Operation failed. Refresh status before retrying a write.'); }
    finally { setBusy(false); void history.refetch(); if (ready && canDeliver) void plans.refetch(); }
  }
  function select(id: string | null) { setSelectedId(id); setOffset(0); setConfirmed(null); }
  function patch(index: number, patch: Partial<Target>) { setMappings(current => current.map((m, i) => i === index ? { ...m, ...patch } : m)); setConfirmed(null); }
  const targetSources = sources.filter(s => ['TARGET', 'BOTH'].includes(s.role) && ['ORACLE', 'POSTGRES', 'POSTGRESQL'].includes(s.kind));
  return <Paper withBorder p="md"><Stack gap="sm">
    <Group justify="space-between"><Text fw={700}>4. Durable extract & clone delivery</Text><Badge variant="light">Encrypted · 45-day retention</Badge></Group>
    <Text size="sm">Keep a validated masked snapshot for download and explicit clone loading. {recoveryEnabled ? 'Interrupted output staging can recover its encrypted frozen records without rereading the source. Failure before that checkpoint needs a new source snapshot.' : 'Interrupted extraction starts a new source snapshot on retry.'} This is not a resumable large-volume source scan.</Text>
    {error && <Alert color="red" withCloseButton onClose={() => setError('')}>{error}</Alert>}
    {history.isError && <Alert color="red">Run history could not load. <Button size="compact-xs" onClick={() => void history.refetch()}>Refresh run history</Button></Alert>}
    <Group align="end">
      <Select label="Saved extraction" searchable placeholder="Search retained runs" style={{ flex: 1 }} value={selectedId} disabled={busy} data={(history.data || []).map(r => ({ value: r.id, label: `${r.createdAt} · ${r.status} · ${r.recordCount} records · attempt ${r.attempt}` }))} onChange={select} />
      <Button loading={busy} disabled={!enabled || history.isError || history.isLoading || history.data?.some(active)} onClick={() => action(async () => { const run = await apiPost<Run>(executions, { workspaceId }); select(run.id); })}>Start durable extraction</Button>
      <Button variant="subtle" onClick={() => { void history.refetch(); if (ready && canDeliver) void plans.refetch(); }}>Refresh status</Button>
    </Group>
    {selected && <Stack gap="xs">
      <Group><Badge color={selected.status === 'FAILED' ? 'red' : ready ? 'teal' : 'blue'}>{selected.status}</Badge><Text size="sm">{selected.stagedRecords} staged / {selected.recordCount} records · {selected.chunkCount} encrypted chunks · delivery {selected.deliveryState}</Text></Group>
      <Text size="sm">{selected.message}</Text>
      {['LOADING', 'UNCERTAIN'].includes(selected.deliveryState) && <Alert color="orange">Recovery hold: this snapshot is retained beyond 45 days until the target outcome is resolved. Do not replay insertion.</Alert>}
      <Group>
        {active(selected) && <Button color="red" variant="light" disabled={busy} onClick={() => action(async () => { await apiPost(`${executions}/${selected.id}/cancel`, {}); })}>Cancel extraction</Button>}
        {selected.status === 'FAILED' && <Button disabled={busy} onClick={() => action(async () => { const run = await apiPost<Run>(`${executions}/${selected.id}/retry`, {}); select(run.id); })}>Retry with new source snapshot</Button>}
        {selected.status === 'FAILED' && selected.failureCode === 'STAGING_INTERRUPTED' && recoveryEnabled && <Button variant="light" disabled={busy} onClick={() => action(async () => { const run = await apiPost<Run>(`${executions}/${selected.id}/recover-staging`, {}); select(run.id); })}>Recover frozen output · no source reread</Button>}
        {ready && <Button variant="light" disabled={busy} onClick={() => action(async () => {
          const payload = await apiFetch<unknown>(`${executions}/${selected.id}/download`);
          const url = URL.createObjectURL(new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' }));
          const anchor = document.createElement('a'); anchor.href = url; anchor.download = `tdm-nexus-temenos-${selected.id}.json`; anchor.click(); window.setTimeout(() => URL.revokeObjectURL(url), 1000);
        })}>Download frozen masked snapshot</Button>}
      </Group>
    </Stack>}
    {ready && <>
      <details><summary>Inspect retained XML records</summary><Stack mt="sm">
        {records.isError ? <Alert color="red">Snapshot page could not be verified or loaded. <Button size="compact-xs" onClick={() => void records.refetch()}>Retry page</Button></Alert> : records.isFetching ? <Text>Loading verified records…</Text> : records.data?.records.map(r => <div key={`${r.table}:${r.recid}`}><Text size="sm">{r.table} · {r.recid}</Text><Code block style={{ whiteSpace: 'pre-wrap' }}>{r.maskedXml}</Code></div>)}
        <Group><Button size="xs" disabled={offset === 0 || records.isFetching} onClick={() => setOffset(v => Math.max(0, v - 10))}>Previous records</Button><Text size="sm">{offset + 1}–{Math.min(offset + 10, selected?.recordCount || 0)} / {selected?.recordCount}</Text><Button size="xs" disabled={offset + 10 >= (selected?.recordCount || 0) || records.isFetching} onClick={() => setOffset(v => v + 10)}>Next records</Button></Group>
      </Stack></details>
      {!canDeliver && <Alert color="blue">Clone loading is an administrator-only nonproduction pilot. You can still inspect and download your permitted extracts.</Alert>}
      {canDeliver && <details><summary>Plan loading into an existing nonproduction clone</summary><Stack mt="sm">
        <Alert color="blue">Administrator pilot: source and target must both be explicitly nonproduction. Insert-only, empty target tables. No DDL, overwrite, delete or truncate. Source objects, triggers, unsafe constraints and cyclic load graphs are blocked. Metadata preflight does not insert anything.</Alert>
        <Select label="Clone target connection" searchable clearable value={targetId ? String(targetId) : null} data={targetSources.map(s => ({ value: String(s.id), label: `${s.name} · ${s.kind} · ${s.environment || 'environment not set'}` }))} disabled={busy} onChange={v => { setTargetId(v ? Number(v) : null); setConfirmed(null); setMappings(current => current.map(m => ({ ...m, schema: '' }))); }} />
        {mappings.map((m, index) => <Paper key={m.application} p="xs" withBorder><Text size="sm" fw={600}>{m.application}</Text><SimpleGrid cols={{ base: 1, md: 4 }}>
          <DatabaseObjectInput sourceId={targetId} label={`${m.application} target schema`} value={m.schema} onChange={schema => patch(index, { schema })} disabled={busy} />
          <DatabaseObjectInput sourceId={targetId} schema={m.schema} kind="table" label={`${m.application} target table`} value={m.table} onChange={table => patch(index, { table })} disabled={busy} />
          <TextInput label={`${m.application} target key column`} value={m.key} onChange={e => patch(index, { key: e.currentTarget.value })} disabled={busy} />
          <TextInput label={`${m.application} target XML column`} value={m.payload} onChange={e => patch(index, { payload: e.currentTarget.value })} disabled={busy} />
        </SimpleGrid></Paper>)}
        <Button disabled={busy || !targetId || mappings.some(m => !m.schema || !m.table || !m.key || !m.payload) || selected?.deliveryState === 'COMMITTED' || ['LOADING', 'UNCERTAIN'].includes(selected?.deliveryState || '')} onClick={() => action(async () => { await apiPost<Plan>(deliveries, { executionId: selectedId, targetDataSourceId: targetId, tables: mappings }); setConfirmed(null); })}>Check target & save clone plan</Button>
      </Stack></details>}
      {plans.isError && <Alert color="red">Clone plans could not load. Refresh status; do not replay an uncertain write.</Alert>}
      {plans.data?.map(plan => <Paper key={plan.id} withBorder p="sm"><Stack gap="xs">
        <Group justify="space-between"><Text fw={600}>Clone plan · {sources.find(s => s.id === plan.targetDataSourceId)?.name || `connection ${plan.targetDataSourceId}`}</Text><Badge color={['UNCERTAIN', 'LOADING'].includes(plan.status) ? 'orange' : plan.status === 'COMMITTED' ? 'teal' : 'blue'}>{plan.status}</Badge></Group>
        <Text size="sm">{plan.message}</Text>
        <Text size="xs">Frozen destination: {plan.tables.map(t => `${t.application} → ${t.schema}.${t.table}`).join(' · ')}</Text>
        <details><summary>Target preflight evidence</summary>{plan.checks.map((check, i) => <Text size="sm" key={i}>{check}</Text>)}</details>
        {['READY', 'ROLLED_BACK'].includes(plan.status) && !['COMMITTED', 'LOADING', 'UNCERTAIN'].includes(selected?.deliveryState || '') && <>
          <Checkbox label={`I confirm insertion into this plan's reviewed nonproduction targets (${plan.id.slice(0, 8)})`} checked={confirmed === plan.id} disabled={busy} onChange={e => setConfirmed(e.currentTarget.checked ? plan.id : null)} />
          <Button disabled={busy || confirmed !== plan.id} onClick={() => action(async () => { setConfirmed(null); await apiPost(`${deliveries}/${plan.id}/load`, { confirmed: true }); })}>Insert frozen snapshot into clone</Button>
        </>}
        {['UNCERTAIN', 'LOADING'].includes(plan.status) && <Button variant="light" disabled={busy} onClick={() => action(async () => { await apiPost(`${deliveries}/${plan.id}/reconcile`, {}); })}>Reconcile target · read only</Button>}
      </Stack></Paper>)}
      <Text size="xs" c="dimmed">Successful clone loading verifies stored keys, XML and counts; it is not Temenos application or COB certification.</Text>
    </>}
    {enabled && canDeliver && lifecycleEnabled && <TemenosCloneLifecycle workspaceId={workspaceId} snapshots={history.data || []} plans={plans.data || []} />}
  </Stack></Paper>;
}
