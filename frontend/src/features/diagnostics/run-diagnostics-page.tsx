'use client';

import { useEffect, useState } from 'react';
import { Alert, Badge, Button, Code, Group, NumberInput, Paper, ScrollArea, SegmentedControl, Stack, Table, Text, TextInput, Title } from '@mantine/core';
import { useDebouncedValue } from '@mantine/hooks';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { IconDownload, IconPlayerPause, IconPlayerPlay, IconRefresh, IconSearch } from '@tabler/icons-react';
import { apiFetch } from '@/lib/api';

type Run = { id: string; module: string; native_run_id: string; observed_status: string; updated_at: string; suppressed_count: number };
type Event = { id: number; occurred_at: string; severity: string; event_type: string; observed_status: string; message: string; error_reference?: string; context: Record<string, unknown>; developer?: Record<string, unknown> };
type Page = { run: Run; events: Event[]; hasMore: boolean; nextAfter: number; effectiveLevel: string; retentionDays: number };
type Runs = { runs: Run[]; hasMore: boolean; writeFailuresSinceStartup: number; canConfigureTrace: boolean };
const modules = ['All', 'ENTITY', 'PROVISION', 'GENERATION', 'MAINFRAME', 'API_FLOW', 'AGENT', 'VIRTUALIZATION', 'TEMENOS'];

export function RunDiagnosticsPage() {
  const [module, setModule] = useState('All');
  const [offset, setOffset] = useState(0);
  const [selected, select] = useState('');
  useEffect(() => {
    const runId = new URLSearchParams(window.location.search).get('runId');
    if (runId && /^[a-zA-Z0-9-]{1,80}$/.test(runId)) select(runId);
  }, []);
  const [paused, pause] = useState(false);
  const runs = useQuery({ queryKey: ['diagnostic-runs', module, offset], queryFn: () => apiFetch<Runs>(`/api/diagnostics/runs?offset=${offset}${module === 'All' ? '' : `&module=${module}`}`), refetchInterval: paused ? false : 5000 });
  return <Stack gap="sm">
    <Group justify="space-between"><div><Title order={2}>Run diagnostics</Title><Text size="sm" c="dimmed">Persistent operational history · 45 days · no record payloads or credentials</Text></div>
      <Group><Button variant="default" leftSection={paused ? <IconPlayerPlay size={16}/> : <IconPlayerPause size={16}/>} onClick={() => pause(!paused)}>{paused ? 'Resume live' : 'Pause live'}</Button><Button variant="subtle" aria-label="Refresh diagnostics" onClick={() => void runs.refetch()}><IconRefresh size={16}/></Button></Group></Group>
    <Text size="xs" c="dimmed">Newly recorded events only. Observed status is not proof of commit or safe replay; use the engine’s reconciliation before retrying uncertain operations.</Text>
    <Group gap={6}>{modules.map(m => <Button key={m} size="compact-xs" variant={module === m ? 'filled' : 'light'} onClick={() => { setModule(m); setOffset(0); }}>{m.replaceAll('_', ' ')}</Button>)}</Group>
    {runs.isError && <Alert color="red" title="Diagnostics unavailable">{runs.error.message}</Alert>}
    {!!runs.data?.writeFailuresSinceStartup && <Alert color="orange">Logging is degraded: {runs.data.writeFailuresSinceStartup} writes failed on this backend process. History may have gaps.</Alert>}
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(220px, 28%) minmax(0, 1fr)', gap: 12 }}>
      <Paper withBorder p="xs"><ScrollArea h="65vh"><Stack gap={6}>
        {runs.isPending && <Text>Loading run history…</Text>}
        {runs.data?.runs.length === 0 && <Text size="sm">No retained runs in this scope. Run a supported operation after the updated backend is deployed.</Text>}
        {runs.data?.runs.map(run => <Button key={run.id} variant={selected === run.id ? 'light' : 'subtle'} h="auto" styles={{ label: { display: 'block', width: '100%', textAlign: 'left', whiteSpace: 'normal' } }} py="xs" onClick={() => select(run.id)}>
          <Group justify="space-between"><Text size="xs" fw={700}>{run.module}</Text><Badge size="xs" color={run.observed_status.includes('FAIL') ? 'red' : 'gray'}>{run.observed_status}</Badge></Group>
          <Text size="xs" style={{ overflowWrap: 'anywhere' }}>{run.native_run_id}</Text><Text size="xs" c="dimmed">{new Date(run.updated_at).toLocaleString()}</Text>
        </Button>)}
      </Stack></ScrollArea><Group justify="space-between" mt="xs"><Button size="compact-xs" disabled={!offset} onClick={() => setOffset(Math.max(0, offset - 100))}>Previous</Button><Button size="compact-xs" disabled={!runs.data?.hasMore} onClick={() => setOffset(offset + 100)}>Next</Button></Group></Paper>
      {selected ? <RunEvents key={selected} id={selected} paused={paused} canConfigure={!!runs.data?.canConfigureTrace}/> : <Paper withBorder p="lg"><Text>Select a run to inspect its timeline, error references and diagnostic details.</Text></Paper>}
    </div>
  </Stack>;
}

function RunEvents({ id, paused, canConfigure }: { id: string; paused: boolean; canConfigure: boolean }) {
  const client = useQueryClient();
  const [level, setLevel] = useState('');
  const [search, setSearch] = useState('');
  const [query] = useDebouncedValue(search, 300);
  const [after, setAfter] = useState(0);
  const [mode, setMode] = useState('DEBUG');
  const [minutes, setMinutes] = useState<number | string>(15);
  const events = useQuery({ queryKey: ['diagnostic-events', id, level, query, after], queryFn: () => apiFetch<Page>(`/api/diagnostics/runs/${id}/events?${new URLSearchParams({ after: String(after), level, q: query })}`), refetchInterval: paused ? false : 2000 });
  const settings = useMutation({ mutationFn: (chosen: string) => apiFetch(`/api/diagnostics/runs/${id}/settings`, { method: 'PUT', body: JSON.stringify({ level: chosen, minutes: Number(minutes) }) }), onSuccess: () => client.invalidateQueries({ queryKey: ['diagnostic-events', id] }) });
  const download = useMutation({ mutationFn: async () => {
    const collected: Event[] = []; let cursor = 0; let more = true;
    // Explicit bounded export; never silently call a partial download complete.
    while (more && collected.length < 20000) {
      const page = await apiFetch<Page>(`/api/diagnostics/runs/${id}/events?after=${cursor}`);
      collected.push(...page.events); more = page.hasMore;
      if (page.nextAfter <= cursor) break;
      cursor = page.nextAfter;
    }
    const url = URL.createObjectURL(new Blob([JSON.stringify({ run: events.data?.run, exportedAt: new Date().toISOString(), truncated: more, events: collected }, null, 2)], { type: 'application/json' }));
    const a = document.createElement('a'); a.href = url; a.download = `run-diagnostics-${id}.json`; a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
  } });
  return <Paper withBorder p="sm"><Stack gap="xs">
    <Group justify="space-between"><Group><Text fw={700}>Execution timeline</Text><Badge color={events.data?.effectiveLevel === 'STANDARD' ? 'gray' : 'orange'}>{events.data?.effectiveLevel || 'STANDARD'}</Badge></Group><Button size="compact-xs" variant="light" leftSection={<IconDownload size={14}/>} loading={download.isPending} onClick={() => download.mutate()}>Download diagnostics</Button></Group>
    <Group grow><TextInput aria-label="Search logs" placeholder="Search table, node or error reference" leftSection={<IconSearch size={14}/>} value={search} onChange={e => { setSearch(e.currentTarget.value); setAfter(0); }}/><SegmentedControl aria-label="Log severity" value={level} onChange={v => { setLevel(v); setAfter(0); }} data={[{ value: '', label: 'All' }, 'INFO', 'WARN', 'ERROR', 'DEBUG', 'TRACE']}/></Group>
    {canConfigure && <details><summary style={{ cursor: 'pointer' }}>Temporary diagnostics settings</summary><Stack gap="xs" mt="xs"><Text size="xs">Captures subsequent instrumented events only. Automatically expires; no replay and no raw payload capture. Verbose events may increase overhead.</Text><Group><SegmentedControl value={mode} onChange={setMode} data={['DEBUG', 'TRACE']}/><NumberInput label="Minutes" min={1} max={60} value={minutes} onChange={setMinutes} w={95}/><Button size="xs" loading={settings.isPending} onClick={() => settings.mutate(mode)}>Enable</Button><Button size="xs" variant="default" disabled={settings.isPending} onClick={() => settings.mutate('STANDARD')}>Stop trace</Button></Group></Stack></details>}
    {[events.error, settings.error, download.error].filter(Boolean).map((e, i) => <Alert key={i} color="red">{e?.message}</Alert>)}
    {!!events.data?.run.suppressed_count && <Alert color="orange">{events.data.run.suppressed_count} events suppressed by the run event budget. Errors and lifecycle completion remain recorded.</Alert>}
    <ScrollArea h="48vh"><Stack gap="xs">
      {events.isPending && <Text>Loading retained events…</Text>}
      {events.data?.events.length === 0 && <Text size="sm">No retained events match this page and filter. Clear filters or return to the first page.</Text>}
      {events.data?.events.map(e => <Paper key={e.id} withBorder p="xs"><Group justify="space-between"><Group gap={6}><Badge size="xs" color={e.severity === 'ERROR' ? 'red' : e.severity === 'WARN' ? 'orange' : 'blue'}>{e.severity}</Badge><Text size="xs">{new Date(e.occurred_at).toLocaleString()}</Text></Group><Text size="xs" c="dimmed">{e.observed_status}</Text></Group><Text size="sm" fw={600} mt={4}>{e.message}</Text>
        {!!Object.keys(e.context).length && <Table withRowBorders={false} verticalSpacing={1}><Table.Tbody>{Object.entries(e.context).map(([k, v]) => <Table.Tr key={k}><Table.Td w="35%"><Text size="xs" c="dimmed">{k}</Text></Table.Td><Table.Td><Text size="xs" style={{ overflowWrap: 'anywhere' }}>{String(v)}</Text></Table.Td></Table.Tr>)}</Table.Tbody></Table>}
        {e.error_reference && <Text size="xs" c="red">Reference: {e.error_reference}. Verify the engine outcome before retrying.</Text>}
        {!!e.developer && Object.keys(e.developer).length > 0 && <details><summary>Developer details</summary><Code block>{JSON.stringify(e.developer, null, 2)}</Code></details>}
      </Paper>)}
    </Stack></ScrollArea>
    <Group justify="space-between"><Button size="compact-xs" variant="subtle" disabled={!after} onClick={() => setAfter(0)}>First events</Button><Text size="xs" c="dimmed">{events.data?.events.length || 0} events on this page · chronological</Text><Button size="compact-xs" disabled={!events.data?.hasMore} onClick={() => setAfter(events.data?.nextAfter || 0)}>Next events</Button></Group>
  </Stack></Paper>;
}
