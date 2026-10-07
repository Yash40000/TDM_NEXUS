'use client';

import { useState } from 'react';
import Link from 'next/link';
import { Alert, Badge, Button, Group, Loader, Paper, SegmentedControl, Select, Stack, Table, Tabs, Text, TextInput, Title, UnstyledButton } from '@mantine/core';
import { useDebouncedValue } from '@mantine/hooks';
import { useQueries, useQuery } from '@tanstack/react-query';
import { IconActivity, IconAlertTriangle, IconArrowRight, IconCheck, IconClock, IconDatabase, IconGitMerge, IconPlayerPause, IconPlayerPlay, IconRefresh, IconSearch, IconSparkles } from '@tabler/icons-react';
import { apiFetch } from '@/lib/api';
import { keys } from '@/lib/keys';
import styles from './dashboard.module.css';
import { ExecutiveOverviewPanel } from './executive-overview';

type Auth = { authenticated: boolean; user?: { permissions: string[] } };
type Category = 'ALL' | 'ACTIVE' | 'ATTENTION' | 'APPROVAL' | 'COMPLETED' | 'OTHER';
type Run = { id: string; module: string; native_run_id: string; observed_status: string; category: Category; updated_at: string; stale: boolean; event_count: number; suppressed_count: number; latestEvent?: { message: string; error_reference?: string; context: Record<string, unknown> } };
type Overview = { counts: Record<Exclude<Category, 'ALL'>, number>; total: number; runs: Run[]; hasMore: boolean; checkedAt: string; scope: string; logging?: { writeFailuresSinceStartup: number; storeReadable: boolean } };
const modules: Record<string, string> = { ENTITY: 'Entity activity', PROVISION: 'Provisioning', GENERATION: 'Generation', API_FLOW: 'API flows', AGENT: 'Agent flows', MAINFRAME: 'Mainframe', VIRTUALIZATION: 'Virtualization', TEMENOS: 'Temenos' };
const tiles = [
  { key: 'ACTIVE', label: 'In progress', detail: 'Last reported active', icon: IconActivity, color: 'blue' },
  { key: 'ATTENTION', label: 'Needs attention', detail: 'Failed, uncertain or stale', icon: IconAlertTriangle, color: 'orange' },
  { key: 'APPROVAL', label: 'Awaiting approval', detail: 'Recorded pending requests', icon: IconClock, color: 'yellow' },
  { key: 'COMPLETED', label: 'Reported complete', detail: 'Not a delivery certification', icon: IconCheck, color: 'teal' }
] as const;

export function DashboardPage() {
  const auth = useQuery({ queryKey: keys.auth.me, queryFn: () => apiFetch<Auth>('/api/auth/me'), retry: false });
  const permissions = auth.data?.authenticated ? auth.data.user?.permissions || [] : [];
  const admin = permissions.includes('admin.all');
  const can = (permission: string) => admin || permissions.includes(permission);
  const [tab, setTab] = useState<string | null>('overview');
  const [days, setDays] = useState('7');
  const [module, setModule] = useState('');
  const [search, setSearch] = useState('');
  const [query] = useDebouncedValue(search, 300);
  const [category, setCategory] = useState<Category>('ALL');
  const [offset, setOffset] = useState(0);
  const [paused, setPaused] = useState(false);
  const overview = useQuery({
    queryKey: ['dashboard-operations', days, module, query, category, offset],
    queryFn: () => apiFetch<Overview>(`/api/diagnostics/overview?${new URLSearchParams({ days, module, q: query, category, offset: String(offset) })}`),
    enabled: can('audit.read') && (tab === 'operations' || tab === 'health'), refetchInterval: paused ? false : 10000, retry: false
  });
  const choose = (value: Category) => { setCategory(value); setOffset(0); };
  const quickActions = [
    { label: 'Request data', href: '/self-service', allowed: can('provision.read') || can('datascope.manage') || can('assistant.use'), icon: IconDatabase },
    { label: 'Design architecture', href: '/entity-architecture', allowed: can('datascope.read'), icon: IconGitMerge },
    { label: 'Build a flow', href: '/flow-studio', allowed: can('datascope.read'), icon: IconSparkles }
  ].filter(a => a.allowed);
  // Never present cached evidence as healthy after a failed refresh.
  const data = overview.isError ? undefined : overview.data;
  return <main className={styles.page}>
    <Group justify="space-between" gap="sm" className={styles.header}>
      <div><Text size="xs" fw={700} c="dimmed" tt="uppercase">TDM Nexus workspace</Text><Title order={1} size="h2">Your work, at a glance</Title></div>
      <Group gap={6}>{quickActions.map(a => <Button key={a.href} component={Link} href={a.href} variant={a.href === '/self-service' ? 'filled' : 'default'} size="xs" leftSection={<a.icon size={15}/>}>{a.label}</Button>)}</Group>
    </Group>
    <Tabs value={tab} onChange={setTab} keepMounted={false}>
      <Tabs.List mb="md"><Tabs.Tab value="overview">Overview</Tabs.Tab><Tabs.Tab value="operations">Operations</Tabs.Tab><Tabs.Tab value="workspace">Saved work</Tabs.Tab>{admin && <Tabs.Tab value="health">Diagnostics health</Tabs.Tab>}</Tabs.List>
      <Tabs.Panel value="overview"><ExecutiveOverviewPanel /></Tabs.Panel>
      <Tabs.Panel value="operations">
        {!can('audit.read') ? <Paper withBorder p="lg"><Title order={3} size="h4">Run history needs diagnostics access</Title><Text c="dimmed" size="sm" mt="xs">Ask your administrator for audit.read and the relevant module permission. You can still open the work available to you.</Text><Button mt="md" variant="light" onClick={() => setTab('workspace')}>Browse saved work</Button></Paper> : <Stack gap="sm">
          <div className={styles.filters}>
            <TextInput aria-label="Search operations" placeholder="Search run ID or module" value={search} leftSection={<IconSearch size={16}/>} onChange={e => { setSearch(e.currentTarget.value); setOffset(0); }}/>
            <Select aria-label="Module" placeholder="All modules" searchable clearable value={module || null} onChange={v => { setModule(v || ''); setOffset(0); }} data={Object.entries(modules).map(([value, label]) => ({ value, label }))}/>
            <SegmentedControl aria-label="Time range" value={days} onChange={v => { setDays(v); setOffset(0); }} data={[{ value: '1', label: '24h' }, { value: '7', label: '7 days' }, { value: '30', label: '30 days' }, { value: '45', label: '45 days' }]}/>
            <Group gap={4} wrap="nowrap"><Button variant="subtle" size="xs" leftSection={paused ? <IconPlayerPlay size={14}/> : <IconPlayerPause size={14}/>} onClick={() => setPaused(!paused)}>{paused ? 'Resume live' : 'Pause live'}</Button><Button variant="default" aria-label="Refresh operations" size="xs" loading={overview.isFetching} onClick={() => void overview.refetch()}><IconRefresh size={15}/></Button></Group>
          </div>
          {overview.isError && <Alert color="red" title="Operations unavailable" icon={<IconAlertTriangle size={18}/>}><Text size="sm">We could not load run evidence. Counts are unavailable, not zero. Check that the updated backend is running.</Text><Text size="xs" mt={4}>{overview.error.message}</Text><Button size="compact-xs" variant="light" mt="xs" onClick={() => void overview.refetch()}>Retry</Button></Alert>}
          {!!data?.logging?.writeFailuresSinceStartup && <Alert color="orange" title="Run history has gaps">{data.logging.writeFailuresSinceStartup} diagnostic writes failed since backend startup. Check the engine before relying on a recorded outcome.</Alert>}
          <div className={styles.metrics}>{tiles.map(tile => <UnstyledButton key={tile.key} className={styles.metric} data-selected={category === tile.key} aria-pressed={category === tile.key} aria-label={`Filter ${tile.label}`} onClick={() => choose(category === tile.key ? 'ALL' : tile.key)}>
            <Group justify="space-between" gap={4}><Text size="sm" fw={600}>{tile.label}</Text><tile.icon size={18} color={`var(--mantine-color-${tile.color}-6)`}/></Group>
            <Text className={styles.number}>{data ? data.counts[tile.key].toLocaleString() : '—'}</Text><Text size="xs" c="dimmed">{tile.detail}</Text>
          </UnstyledButton>)}</div>
          <Group justify="space-between" gap={4}><Text size="xs" c="dimmed">{data?.scope || 'Recorded operations'} · updated within selected period · engine operations, not unique releases</Text><Text size="xs" c="dimmed">{paused ? 'Live updates paused' : 'Refreshes every 10 seconds'}{data ? ` · checked ${when(data.checkedAt)}` : ''}</Text></Group>
          <div className={styles.operations}>
            <Paper withBorder radius="md" className={styles.runPanel}>
              <Group justify="space-between" p="sm" className={styles.panelHeader}><Group gap="xs"><Text fw={700}>Run activity</Text>{data && <Badge variant="light" color="gray">{data.total} recorded</Badge>}</Group><Group gap={4}><Button size="compact-xs" variant={category === 'ALL' ? 'light' : 'subtle'} onClick={() => choose('ALL')}>All activity</Button><Button size="compact-xs" variant={category === 'OTHER' ? 'light' : 'subtle'} onClick={() => choose('OTHER')}>Other activity{data ? ` (${data.counts.OTHER})` : ''}</Button></Group></Group>
              {overview.isPending ? <div className={styles.empty}><Loader size="sm"/><Text size="sm" mt="sm">Loading recorded operations…</Text></div> : !data ? <div className={styles.empty}><Text c="dimmed">Run evidence is unavailable.</Text></div> : !data.runs.length ? <div className={styles.empty}><IconActivity size={28}/><Title order={3} size="h4" mt="sm">{data.total ? 'No operations match this status' : 'No recorded operations in this view'}</Title><Text size="sm" c="dimmed" mt={6}>Try a wider time range or clear the filters. Older runs are not backfilled into diagnostics.</Text><Button variant="light" size="xs" mt="md" onClick={() => { setSearch(''); setModule(''); setDays('45'); choose('ALL'); }}>Show all retained activity</Button></div> : <div className={styles.tableScroll} role="region" aria-label="Recorded operations" tabIndex={0}>
                <Table verticalSpacing="sm" highlightOnHover><Table.Thead><Table.Tr><Table.Th>Operation</Table.Th><Table.Th>Last reported state</Table.Th><Table.Th>Latest evidence</Table.Th><Table.Th>Updated</Table.Th><Table.Th><span className={styles.srOnly}>Details</span></Table.Th></Table.Tr></Table.Thead><Table.Tbody>
                  {data.runs.map(run => <Table.Tr key={run.id}><Table.Td><Text size="sm" fw={650}>{modules[run.module] || run.module}</Text><Text size="xs" c="dimmed" className={styles.runId} title={run.native_run_id}>{run.native_run_id}</Text></Table.Td><Table.Td><Badge variant="light" color={tone(run)} size="sm">{run.stale ? 'Check status' : run.module === 'ENTITY' && run.category !== 'ATTENTION' ? 'Plan activity' : words(run.observed_status)}</Badge>{run.stale && <Text size="xs" c="dimmed" mt={3}>No event for 15+ minutes</Text>}</Table.Td><Table.Td><Text size="xs" lineClamp={2}>{run.latestEvent?.message || 'No retained event details'}</Text><Text size="xs" c="dimmed">{contextLabel(run)}{run.suppressed_count > 0 ? ' · Some events suppressed' : ''}</Text></Table.Td><Table.Td><Text size="xs" c="dimmed" style={{ whiteSpace: 'nowrap' }}>{when(run.updated_at)}</Text></Table.Td><Table.Td><Button component={Link} href={`/run-diagnostics?runId=${encodeURIComponent(run.id)}`} variant="subtle" size="compact-xs" aria-label={`Inspect ${run.native_run_id}`} rightSection={<IconArrowRight size={13}/>}>Inspect</Button></Table.Td></Table.Tr>)}
                </Table.Tbody></Table>
              </div>}
              <Group justify="space-between" p="xs" className={styles.panelFooter}><Button size="compact-xs" variant="subtle" disabled={!offset || !data} onClick={() => setOffset(Math.max(0, offset - 25))}>Previous</Button><Text size="xs" c="dimmed">{data?.runs.length ? `${offset + 1}–${offset + data.runs.length} shown` : 'No rows to display'}</Text><Button size="compact-xs" variant="subtle" disabled={!data?.hasMore} onClick={() => setOffset(offset + 25)}>Next</Button></Group>
            </Paper>
            <Stack gap="sm">
              <Paper withBorder p="md" radius="md"><Group gap={6}><IconAlertTriangle size={17}/><Text fw={700} size="sm">What needs your attention?</Text></Group><Text size="sm" c="dimmed" mt="sm">{!data ? 'Load run evidence to see attention counts.' : data.counts.ATTENTION ? `${data.counts.ATTENTION} operation(s) need inspection. Start with the latest evidence, then verify the outcome in the engine.` : 'No attention states recorded in this scope. This is not a platform health check.'}</Text><Button fullWidth mt="md" size="xs" variant="light" disabled={!data?.counts.ATTENTION} onClick={() => choose('ATTENTION')}>Review attention items</Button><Text size="xs" c="dimmed" mt="sm">An uncertain write is not safe to retry automatically.</Text></Paper>
              <Paper withBorder p="md" radius="md"><Text fw={700} size="sm">Continue your work</Text><Text size="sm" c="dimmed" mt={6}>Find an architecture, API flow, agent flow or reusable job without rebuilding it.</Text><Button variant="subtle" size="xs" mt="xs" px={0} rightSection={<IconArrowRight size={14}/>} onClick={() => setTab('workspace')}>Browse saved work</Button></Paper>
            </Stack>
          </div>
          <details className={styles.coverage}><summary>What this dashboard covers</summary><Text size="xs" c="dimmed" mt="xs">This view uses retained diagnostics from instrumented engines, not an authoritative list of every job or approval. Each module/native ID is counted once; a release and its application jobs are separate operations. Entity activity is plan-level evidence and is excluded from success counts. No event for 15 minutes means check status, not failure. Delivery downloads, certification and recovery remain in their owning modules. History is retained for 45 days.</Text></details>
        </Stack>}
      </Tabs.Panel>
      <Tabs.Panel value="workspace"><SavedWork permissions={permissions}/></Tabs.Panel>
      {admin && <Tabs.Panel value="health"><Stack gap="md"><Title order={2} size="h3">Diagnostics health</Title><Text size="sm" c="dimmed">Measured signals only. No connection tests, database writes or recovery actions are run from this dashboard.</Text>{overview.isError && <Alert color="red" title="Health evidence unavailable">The diagnostics store could not be read. Check the backend and Run Diagnostics.</Alert>}<div className={styles.health}><Health label="Diagnostic store" value={data?.logging?.storeReadable ? 'Readable' : overview.isPending ? 'Checking…' : 'Unavailable'} detail={data ? `Checked ${when(data.checkedAt)}` : 'No successful current check'}/><Health label="Failed diagnostic writes" value={data?.logging ? String(data.logging.writeFailuresSinceStartup) : '—'} detail="This backend process only; resets on restart"/><Health label="History retention" value="45 days" detail="Configured retention, not proof of cleanup completion"/></div><Paper p="md" withBorder><Text fw={650}>Not measured here</Text><Text size="sm" c="dimmed" mt="xs">Database connectivity, worker heartbeats, queue depth, snapshot freshness and storage capacity are not aggregated yet. A readable log store does not mean those systems are healthy.</Text><Button component={Link} href="/run-diagnostics" variant="light" size="xs" mt="md">Open run diagnostics</Button></Paper></Stack></Tabs.Panel>}
    </Tabs>
  </main>;
}

type Saved = { id: string | number; name: string; kind?: string; status?: string; approvalStatus?: string; updatedAt?: string; createdAt?: string };
const collections = [
  { label: 'Entity architecture', permission: 'datascope.read', path: '/api/business-entities', href: '/entity-architecture', parameter: 'entityId' },
  { label: 'API / agent flow', permission: 'datascope.read', path: '/api/api-flows', href: '/flow-studio', parameter: 'flowId' },
  { label: 'DataScope job', permission: 'datascope.read', path: '/api/datascope/saved-jobs', href: '/datascope', parameter: '' },
  { label: 'Generation job', permission: 'synthetic.read', path: '/api/synthetic/saved-jobs', href: '/synthetic', parameter: '' }
];
function SavedWork({ permissions }: { permissions: string[] }) {
  const [search, setSearch] = useState('');
  const [limit, setLimit] = useState(24);
  const available = collections.filter(c => permissions.includes('admin.all') || permissions.includes(c.permission));
  const queries = useQueries({ queries: available.map(c => ({ queryKey: ['dashboard-saved-work', c.path], queryFn: () => apiFetch<Saved[]>(c.path), retry: false })) });
  const rows = queries.flatMap((q, index) => q.isError ? [] : (q.data || []).map(item => ({ ...item, collection: available[index] }))).filter(r => `${r.name} ${r.collection.label} ${r.kind || ''}`.toLowerCase().includes(search.toLowerCase())).sort((a, b) => time(b.updatedAt || b.createdAt) - time(a.updatedAt || a.createdAt) || (a.name || '').localeCompare(b.name || ''));
  return <Stack gap="sm"><Group justify="space-between"><div><Title order={2} size="h3">Pick up where you left off</Title><Text size="sm" c="dimmed">Saved definitions you can access. These are designs, not execution outcomes.</Text></div><TextInput aria-label="Search saved work" placeholder="Search architectures, flows, jobs" leftSection={<IconSearch size={16}/>} value={search} onChange={e => { setSearch(e.currentTarget.value); setLimit(24); }}/></Group>
    {queries.map((q, i) => q.isError && <Alert key={available[i].path} color="orange" title={`${available[i].label} unavailable`}><Text size="sm">{q.error.message}</Text><Button size="compact-xs" variant="light" onClick={() => void q.refetch()}>Retry {available[i].label}</Button></Alert>)}
    {queries.some(q => q.isPending) && <Group><Loader size="sm"/><Text size="sm">Loading saved work…</Text></Group>}
    {!rows.length && !queries.some(q => q.isPending) && <Paper withBorder p="xl"><Text fw={650}>{search ? 'No matching saved work' : queries.some(q => q.isError) ? 'Some saved work could not be loaded' : 'No saved work available'}</Text><Text c="dimmed" size="sm" mt="xs">{search ? 'Try a different name or clear your search.' : 'Use the actions above to start, or ask your administrator for access to existing designs.'}</Text></Paper>}
    <div className={styles.saved}>{rows.slice(0, limit).map(row => {
      const href = row.kind === 'AGENT' ? '/agent-studio' : row.collection.href;
      return <Paper key={`${row.collection.path}:${row.id}`} withBorder p="md" radius="md"><Group justify="space-between"><Text size="xs" fw={650} c="dimmed">{row.kind === 'AGENT' ? 'Agent flow' : row.collection.label}</Text><Badge color="gray" size="xs">{words(row.status || row.approvalStatus || 'SAVED')}</Badge></Group><Text fw={650} mt="xs" lineClamp={2}>{row.name || 'Untitled'}</Text><Text size="xs" c="dimmed" mt={4}>{when(row.updatedAt || row.createdAt)}</Text><Button component={Link} href={`${href}${row.collection.parameter ? `?${row.collection.parameter}=${encodeURIComponent(row.id)}` : ''}`} variant="subtle" size="xs" px={0} mt="sm" rightSection={<IconArrowRight size={14}/>}>{row.collection.parameter ? 'Open design' : 'Open job library'}</Button></Paper>;
    })}</div>{rows.length > limit && <Button variant="light" onClick={() => setLimit(limit + 24)}>Show more saved work</Button>}
  </Stack>;
}
function Health({ label, value, detail }: { label: string; value: string; detail: string }) { return <Paper withBorder p="md"><Text c="dimmed" size="sm">{label}</Text><Text fw={700} size="xl" mt={4}>{value}</Text><Text size="xs" c="dimmed" mt={6}>{detail}</Text></Paper>; }
function words(value: string) { return value.toLowerCase().replaceAll('_', ' ').replace(/^./, c => c.toUpperCase()); }
function tone(run: Run) { return ['FAILED', 'ERROR', 'PARTIAL_FAILED'].includes(run.observed_status) ? 'red' : run.category === 'ATTENTION' ? 'orange' : run.category === 'COMPLETED' ? 'teal' : run.category === 'ACTIVE' ? 'blue' : 'gray'; }
function time(value?: string) { return value && Number.isFinite(Date.parse(value)) ? Date.parse(value) : 0; }
function when(value?: string) { if (!time(value)) return 'Time unavailable'; return new Date(value!).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' }); }
function contextLabel(run: Run) { const c = run.latestEvent?.context; return [c?.table, c?.phase, c?.nodeId].filter(v => typeof v === 'string' && v).join(' · ') || `${run.event_count} evidence events`; }
