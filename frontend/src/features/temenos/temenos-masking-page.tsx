'use client';

import { useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, Group, Paper, ScrollArea, Select, SimpleGrid, Stack, Table, Tabs, Text, TextInput, Title } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { IconDatabaseSearch, IconFlask, IconDownload, IconShieldCheck } from '@tabler/icons-react';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { TemenosViewMappings, ViewProposalResult, type ViewInventory } from './temenos-view-mappings';
import { TemenosConnectedWorkspace } from './temenos-connected-workspace';
import { DatabaseObjectInput } from './database-object-input';

type Source = { id: number; name: string; kind: string; role: string };
type Demo = { name: string; version: string; dictionaryNotice: string; dictionary: { application: string; logicalField: string; selector: string; action: string; domain: string }[]; samples: { application: string; recid: string; xml: string }[] };
type Profile = { fingerprint: string; physicalReady: boolean; applicationCertified: boolean; databaseVersion: string; storage: string; blockers: string[]; columns: { name: string; type: string; nullable: boolean; virtual: boolean; hidden: boolean }[] };
type Pilot = { status: string; customers: number; accounts: number; checks: Record<string, string>; limitations: string[]; records: { application: string; recid: string; before: string; after: string; evidence: { field: string; matched: number; changed: number }[] }[] };

export function TemenosMaskingPage() {
  const { can } = usePermissions();
  const [tab, setTab] = useState<string | null>('pilot');
  const [reviewed, setReviewed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [pilot, setPilot] = useState<Pilot | null>(null);
  const [profile, setProfile] = useState<Profile | null>(null);
  const [views, setViews] = useState<ViewInventory | null>(null);
  const [sampleIndex, setSampleIndex] = useState(0);
  const demo = useQuery({ queryKey: ['temenos-bundled-demo'], queryFn: () => apiFetch<Demo>('/api/discovery/temenos/demo'), enabled: tab === 'pilot' && can('discovery.read'), retry: false });
  const [request, setRequest] = useState({ dataSourceId: '', release: '24', owner: '', table: '', keyColumn: 'RECID', payloadColumn: 'XMLRECORD' });
  const sources = useQuery({ queryKey: ['temenos-oracle-sources'], queryFn: () => apiFetch<Source[]>('/api/datasources'), enabled: tab === 'oracle' && can('datasource.read') });
  const options = (sources.data || []).filter(s => s.kind === 'ORACLE' && ['SOURCE', 'BOTH'].includes(s.role)).map(s => ({ value: String(s.id), label: s.name }));
  function change(patch: Partial<typeof request>) { setRequest(r => ({ ...r, ...patch })); setProfile(null); setViews(null); setError(''); }
  async function inspectViews() {
    setBusy(true); setViews(null); setError('');
    try { setViews(await apiPost<ViewInventory>('/api/discovery/temenos/oracle-views', { ...request, dataSourceId: Number(request.dataSourceId) })); }
    catch (e) { setError(e instanceof Error ? e.message : 'View inspection failed'); }
    finally { setBusy(false); }
  }
  async function run() {
    setBusy(true); setError(''); setPilot(null);
    try { setPilot(await apiPost<Pilot>('/api/discovery/temenos/pilot', {})); }
    catch (e) { setError(e instanceof Error ? e.message : 'Pilot failed'); }
    finally { setBusy(false); }
  }
  async function inspect() {
    setBusy(true); setError(''); setProfile(null);
    try { setProfile(await apiPost<Profile>('/api/discovery/temenos/oracle-profile', { ...request, dataSourceId: Number(request.dataSourceId) })); }
    catch (e) { setError(e instanceof Error ? e.message : 'Metadata inspection failed'); }
    finally { setBusy(false); }
  }
  function downloadJson(value: unknown, filename: string) {
    const url = URL.createObjectURL(new Blob([JSON.stringify(value, null, 2)], { type: 'application/json' }));
    const a = document.createElement('a'); a.href = url; a.download = filename; a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  function download() { if (pilot) downloadJson(pilot, 'forge-temenos-synthetic-pilot.json'); }
  return <Stack gap="md">
    <Group justify="space-between"><div><Title order={2}>Temenos masking</Title><Text c="dimmed" size="sm">Oracle onboarding and Customer / Account correctness pilot</Text></div><Badge color="orange">Pilot · not application certified</Badge></Group>
    <Alert color="blue">Releases 20–24 require individual validation. The synthetic pilot uses fictional records. Extraction leaves source records unchanged. Demo installation and nonproduction clone loading are separate, explicitly confirmed write actions.</Alert>
    {!can('discovery.manage') && <Alert color="yellow">Discovery management permission is required to run the pilot or inspect metadata.</Alert>}
    {error && <Alert color="red" withCloseButton onClose={() => setError('')} title="Action could not complete">{error}</Alert>}
    <Tabs value={tab} onChange={v => { if (!busy) { setTab(v); setError(''); } }}>
      <Tabs.List><Tabs.Tab value="pilot" leftSection={<IconFlask size={16} />}>Customer / Account pilot</Tabs.Tab><Tabs.Tab value="connected">Connected workspace</Tabs.Tab><Tabs.Tab value="oracle" leftSection={<IconDatabaseSearch size={16} />}>Oracle profile</Tabs.Tab><Tabs.Tab value="views">View mapping lab</Tabs.Tab></Tabs.List>
      <Tabs.Panel value="connected" pt="md">{tab === 'connected' && <TemenosConnectedWorkspace />}</Tabs.Panel>
      <Tabs.Panel value="views" pt="md"><TemenosViewMappings /></Tabs.Panel>
      <Tabs.Panel value="pilot" pt="md"><Stack>
        {demo.isLoading && <Text size="sm">Loading bundled sample...</Text>}
        {demo.isError && <Alert color="red" title="Sample could not load">The updated backend is required for this demo. <Button size="compact-xs" onClick={() => demo.refetch()}>Retry sample</Button></Alert>}
        {demo.data && <Paper withBorder p="md"><Stack gap="sm">
          <Group justify="space-between"><div><Text fw={700}>{demo.data.name}</Text><Text size="xs" c="dimmed">{demo.data.version} · Bundled with TDM Nexus · No database connection needed</Text></div><Button variant="subtle" size="xs" leftSection={<IconDownload size={14} />} onClick={() => downloadJson(demo.data, 'forge-temenos-demo-inputs.json')}>Download sample pack</Button></Group>
          <Text size="sm" c="dimmed">{demo.data.dictionaryNotice}</Text>
          <details><summary style={{ cursor: 'pointer' }}>Review positional XML and separate dictionary</summary><Stack mt="sm" gap="sm">
            <Group gap="xs">{demo.data.samples.map((sample, index) => <Button key={`${sample.application}:${sample.recid}`} size="compact-xs" variant={sampleIndex === index ? 'filled' : 'light'} onClick={() => setSampleIndex(index)}>{sample.application} {sample.recid}</Button>)}</Group>
            <Code block style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{demo.data.samples[sampleIndex]?.xml.replaceAll('><', '>\n<')}</Code>
            <Table.ScrollContainer minWidth={620}><Table><Table.Thead><Table.Tr><Table.Th>Application</Table.Th><Table.Th>XML position</Table.Th><Table.Th>Dictionary field</Table.Th><Table.Th>Action</Table.Th><Table.Th>Identity domain</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{demo.data.dictionary.map(field => <Table.Tr key={`${field.application}:${field.logicalField}`}><Table.Td>{field.application}</Table.Td><Table.Td><Code>{field.selector}</Code></Table.Td><Table.Td>{field.logicalField}</Table.Td><Table.Td>{field.action}</Table.Td><Table.Td>{field.domain || 'Unchanged'}</Table.Td></Table.Tr>)}</Table.Tbody></Table></Table.ScrollContainer>
            <Text size="xs" c="dimmed">The same c1 tag means a name in the fictional Customer dictionary and a customer reference in the Account dictionary. Business names are not stored in the XML.</Text>
          </Stack></details>
        </Stack></Paper>}
        <Paper withBorder p="md"><Stack gap="sm"><Group justify="space-between"><div><Text fw={700}>Validate before touching a database</Text><Text size="sm" c="dimmed">2 customers · 3 accounts · linked names · repeated addresses · preserved balances and text IDs</Text></div><Button leftSection={<IconShieldCheck size={16} />} disabled={!can('discovery.manage') || !reviewed} loading={busy} onClick={run}>Run synthetic pilot</Button></Group>
          <Checkbox label="I understand this runs fictional fixtures, not my Temenos database." checked={reviewed} disabled={busy} onChange={e => setReviewed(e.currentTarget.checked)} /></Stack></Paper>
        {pilot && <><Group justify="space-between"><Badge color="teal">Synthetic pilot passed</Badge><Button variant="light" leftSection={<IconDownload size={16} />} onClick={download}>Download pilot evidence</Button></Group>
          <SimpleGrid cols={{ base: 1, md: 3 }}>{Object.entries(pilot.checks).map(([name, result]) => <Paper withBorder p="sm" key={name}><Text size="sm" c="dimmed">{name}</Text><Text size="sm" fw={600}>{result.replaceAll('_', ' ')}</Text></Paper>)}</SimpleGrid>
          {pilot.records.map(record => <Paper withBorder p="md" key={`${record.application}:${record.recid}`}><details><summary style={{ cursor: 'pointer' }}>{record.application} · {record.recid} · {record.evidence.length} reviewed rules</summary><Stack mt="sm"><SimpleGrid cols={{ base: 1, md: 2 }}><div><Text fw={600}>Fictional input</Text><ScrollArea h={140}><Code block>{record.before}</Code></ScrollArea></div><div><Text fw={600}>Masked output</Text><ScrollArea h={140}><Code block>{record.after}</Code></ScrollArea></div></SimpleGrid><Text size="sm">{record.evidence.map(e => `${e.field}: ${e.matched} matched / ${e.changed} changed`).join(' · ')}</Text></Stack></details></Paper>)}
          <Alert color="yellow" title="Scope of this evidence">{pilot.limitations.map(line => <Text size="sm" key={line}>{line}</Text>)}</Alert></>}
      </Stack></Tabs.Panel>
      <Tabs.Panel value="oracle" pt="md"><Stack>
        <Alert color="yellow" title="Dictionary mapping is required">Native positional XML does not expose business field names. Field meanings must come from your installation's authorized dictionary and views, not guesses from tags or sample values. Use Connected workspace to review mappings and extract a bounded masked subset.</Alert>
        <Text size="sm">Select an existing Oracle source. Enter identifiers exactly as recorded in Oracle; this does not read customer payloads or request extra privileges.</Text>
        {sources.isError && <Alert color="red">Connections could not be loaded. <Button size="compact-xs" onClick={() => sources.refetch()}>Retry connections</Button></Alert>}
        {!can('datasource.read') && <Alert color="yellow">Data source read permission is required.</Alert>}
        <SimpleGrid cols={{ base: 1, md: 2 }}>
          <Select label="Oracle source" searchable nothingFoundMessage="No matching Oracle source" placeholder="Search connections" data={options} value={request.dataSourceId || null} disabled={busy || sources.isLoading} onChange={v => change({ dataSourceId: v || '', owner: '', table: '' })} />
          <Select label="Transact release" searchable data={['20', '21', '22', '23', '24']} value={request.release} disabled={busy} onChange={v => change({ release: v || '24' })} />
          <DatabaseObjectInput sourceId={Number(request.dataSourceId) || null} label="Oracle schema / owner" value={request.owner} disabled={busy || !can('datasource.read')} onChange={owner => change({ owner, table: '' })} />
          <DatabaseObjectInput sourceId={Number(request.dataSourceId) || null} schema={request.owner} kind="table" label="Physical table" value={request.table} disabled={busy || !can('datasource.read')} onChange={table => change({ table })} />
          <TextInput label="Record key column" value={request.keyColumn} disabled={busy} onChange={e => change({ keyColumn: e.currentTarget.value })} />
          <TextInput label="Record payload column" value={request.payloadColumn} disabled={busy} onChange={e => change({ payloadColumn: e.currentTarget.value })} />
        </SimpleGrid>
        <Group><Button onClick={inspect} loading={busy} disabled={!can('discovery.manage') || !can('datasource.read') || Object.values(request).some(v => !v.trim())}>Inspect metadata only</Button></Group>
        <Group><Button variant="light" onClick={inspectViews} loading={busy} disabled={!can('discovery.manage') || !can('datasource.read') || Object.values(request).some(v => !v.trim())}>Discover view mappings</Button></Group>
        {views && <Stack>{views.limitations.map(line => <Text size="sm" key={line}>{line}</Text>)}{views.views.map(view => <Paper withBorder p="md" key={`${view.owner}.${view.name}`}><Text fw={700} mb="sm">{view.owner}.{view.name}</Text><ViewProposalResult result={view.proposal} /></Paper>)}</Stack>}
        {profile && <><Group><Badge color={profile.physicalReady ? 'blue' : 'red'}>{profile.physicalReady ? 'Physical shape recognized' : 'Physical blockers found'}</Badge><Badge color="orange">Application validation pending</Badge></Group>
          <Text size="sm">{profile.databaseVersion} · {profile.storage}</Text><Text size="xs" style={{ overflowWrap: 'anywhere' }}>Metadata fingerprint: {profile.fingerprint}</Text>
          <Table.ScrollContainer minWidth={600}><Table><Table.Thead><Table.Tr><Table.Th>Column</Table.Th><Table.Th>Oracle type</Table.Th><Table.Th>Nullable</Table.Th><Table.Th>Derived / hidden</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{profile.columns.map(c => <Table.Tr key={c.name}><Table.Td>{c.name}</Table.Td><Table.Td>{c.type}</Table.Td><Table.Td>{c.nullable ? 'Yes' : 'No'}</Table.Td><Table.Td>{c.virtual || c.hidden ? 'Yes' : 'No'}</Table.Td></Table.Tr>)}</Table.Tbody></Table></Table.ScrollContainer>
          <Alert color="yellow" title="Required before a real masking run">{profile.blockers.map(b => <Text size="sm" key={b}>{b}</Text>)}</Alert></>}
      </Stack></Tabs.Panel>
    </Tabs>
  </Stack>;
}
