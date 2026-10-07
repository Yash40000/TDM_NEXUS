'use client';

import { useEffect, useRef, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, Group, Paper, SimpleGrid, Stack, Table, Text, TextInput } from '@mantine/core';
import { IconDownload, IconSearch, IconShieldCheck } from '@tabler/icons-react';
import { apiPost } from '@/lib/api';
import type { DataSource } from '@/lib/types';
import { BrowseModal } from './components';
import { OracleNativeExecutionPanel } from './oracle-native-execution-panel';

type Readiness = {
  sourceId: number; sourceName: string; status: string; sourceEligible: boolean; executionEnabled: boolean;
  inventory?: { majorVersion: number; databaseName?: string; dbid?: string; currentScn?: string; cdb?: string } | null;
  checks: { code: string; status: string; detail: string }[];
};
type NativePlan = {
  mode: string; status: string; executionEnabled: boolean; readiness: Readiness;
  parameters: Record<string, string>; artifacts: { name: string; content: string }[];
  steps: string[]; executionBlockers: string[];
};
type Settings = {
  stagingHost: string; stagingDatabaseName: string; stagingRoot: string; backupDirectory: string;
  oracleHome: string; zfsDataset: string; untilScn: string;
};
const emptySettings: Settings = { stagingHost: '', stagingDatabaseName: '', stagingRoot: '', backupDirectory: '', oracleHome: '', zfsDataset: '', untilScn: '' };
const fields: { key: keyof Settings; label: string; placeholder: string }[] = [
  { key: 'stagingHost', label: 'Dedicated Linux staging host', placeholder: 'oracle-stage.example.test' },
  { key: 'stagingDatabaseName', label: 'New staging database name', placeholder: 'STAGE1' },
  { key: 'stagingRoot', label: 'Dedicated staging mount path', placeholder: '/scenara/oracle/demo' },
  { key: 'zfsDataset', label: 'Dedicated child ZFS dataset', placeholder: 'tank/scenara/oracle-demo' },
  { key: 'backupDirectory', label: 'Read-only backup directory', placeholder: '/backup/native' },
  { key: 'oracleHome', label: 'Oracle 19c home on staging host', placeholder: '/u01/oracle/home' },
  { key: 'untilScn', label: 'Recovery stop SCN (exclusive)', placeholder: 'SCN from the DBA-verified recovery range' }
];

function download(name: string, content: string, type = 'text/plain') {
  const url = URL.createObjectURL(new Blob([content], { type }));
  const link = document.createElement('a'); link.href = url; link.download = name; link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export function OracleNativePanel({ dataSources, canManage }: { dataSources: DataSource[]; canManage: boolean }) {
  const [sourceId, setSourceId] = useState<number | null>(null);
  const [browse, setBrowse] = useState(false);
  const [readiness, setReadiness] = useState<Readiness | null>(null);
  const [plan, setPlan] = useState<NativePlan | null>(null);
  const [settings, setSettings] = useState<Settings>(emptySettings);
  const [acknowledged, setAcknowledged] = useState(false);
  const [busy, setBusy] = useState<'inspect' | 'plan' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const version = useRef(0);
  useEffect(() => () => { version.current++; }, []);
  const sources = dataSources.filter(s => (s.kind || '').toUpperCase().includes('ORACLE') && s.role !== 'TARGET');
  const source = sources.find(s => s.id === sourceId);
  const invalidate = () => { version.current++; setPlan(null); setError(null); setBusy(null); };
  const inspect = async () => {
    if (!canManage || !sourceId) return;
    const requestVersion = ++version.current;
    setBusy('inspect'); setError(null); setReadiness(null); setPlan(null);
    try {
      const result = await apiPost<Readiness>(`/api/virtualization/oracle-native/sources/${sourceId}/inspect`, {});
      if (requestVersion === version.current) setReadiness(result);
    } catch (e) {
      if (requestVersion === version.current) setError(e instanceof Error ? e.message : 'Oracle inspection failed.');
    } finally { if (requestVersion === version.current) setBusy(null); }
  };
  const build = async () => {
    if (!canManage || !sourceId || !readiness?.sourceEligible || !acknowledged) return;
    const requestVersion = ++version.current;
    setBusy('plan'); setError(null); setPlan(null);
    try {
      const result = await apiPost<NativePlan>('/api/virtualization/oracle-native/plans', {
        dataSourceId: sourceId, ...settings, wholeDatabaseAcknowledged: acknowledged
      });
      if (requestVersion === version.current) { setPlan(result); setReadiness(result.readiness); }
    } catch (e) {
      if (requestVersion === version.current) setError(e instanceof Error ? e.message : 'Oracle plan could not be prepared.');
    } finally { if (requestVersion === version.current) setBusy(null); }
  };

  return <Stack gap="md" data-testid="oracle-native-panel">
    <OracleNativeExecutionPanel />
    <Paper withBorder p="md">
      <Group justify="space-between" mb="xs"><Text fw={750}>Native Oracle · RMAN + ZFS</Text><Badge color="yellow">Planning only · not executable</Badge></Group>
      <Text size="sm" c="dimmed">Inspect a source and prepare a DBA-review plan for native physical recovery. This does not copy rows, run RMAN, create a ZFS snapshot, or change a database.</Text>
      <Alert color="blue" mt="sm">Native scope is the whole database, including every PDB in a CDB—not a selected schema. The existing Oracle POOL/ZFS options remain logical JDBC copies.</Alert>
      {!canManage ? <Alert color="yellow" mt="sm">Virtualization management permission is required to inspect a source or prepare a plan.</Alert> :
        <Group mt="md">
          <Button variant="default" leftSection={<IconSearch size={16} />} onClick={() => setBrowse(true)}>{source ? `Oracle source: ${source.name}` : 'Choose Oracle source'}</Button>
          <Button leftSection={<IconShieldCheck size={16} />} disabled={!sourceId || busy !== null} loading={busy === 'inspect'} onClick={() => void inspect()}>Inspect source readiness</Button>
        </Group>}
    </Paper>
    {error && <Alert color="red" title="Action could not complete" withCloseButton onClose={() => setError(null)}>{error}</Alert>}
    {readiness && <Paper withBorder p="md">
      <Group justify="space-between" mb="sm"><Text fw={700}>Readiness · {readiness.sourceName}</Text><Badge color={readiness.sourceEligible ? 'blue' : 'red'}>{readiness.sourceEligible ? 'Source eligible · execution unverified' : 'Source blocked'}</Badge></Group>
      {readiness.inventory && <Text size="sm" mb="sm">Oracle {readiness.inventory.majorVersion} · {readiness.inventory.databaseName || 'Database metadata not inspected'}{readiness.inventory.currentScn ? ` · Observed SCN ${readiness.inventory.currentScn}` : ''}</Text>}
      <Table><Table.Thead><Table.Tr><Table.Th>Check</Table.Th><Table.Th>Result</Table.Th><Table.Th>Detail</Table.Th></Table.Tr></Table.Thead>
        <Table.Tbody>{readiness.checks.map(check => <Table.Tr key={check.code}><Table.Td>{check.code.replaceAll('_', ' ')}</Table.Td><Table.Td><Badge color={check.status === 'PASS' ? 'green' : check.status === 'BLOCKED' ? 'red' : 'gray'}>{check.status}</Badge></Table.Td><Table.Td>{check.detail}</Table.Td></Table.Tr>)}</Table.Tbody>
      </Table>
    </Paper>}
    {canManage && readiness?.sourceEligible && <Paper withBorder p="md">
      <Text fw={700} mb="xs">Isolated staging plan</Text>
      <Text size="sm" c="dimmed" mb="md">These are proposed settings, not verified infrastructure. Supply the recovery SCN from your DBA; the observed current SCN is not proof that backups and redo cover it.</Text>
      <SimpleGrid cols={{ base: 1, sm: 2 }}>{fields.map(field => <TextInput key={field.key} label={field.label} placeholder={field.placeholder} value={settings[field.key]} onChange={event => {
        const value = event.currentTarget.value; invalidate(); setSettings(current => ({ ...current, [field.key]: value }));
      }} />)}</SimpleGrid>
      <Checkbox mt="md" label="I confirm this plan covers the entire database and all PDBs, not only my schema." checked={acknowledged} onChange={event => { invalidate(); setAcknowledged(event.currentTarget.checked); }} />
      <Group justify="flex-end" mt="md"><Button onClick={() => void build()} loading={busy === 'plan'} disabled={!acknowledged || busy !== null || Object.values(settings).some(value => !value.trim())}>Prepare DBA-review plan</Button></Group>
    </Paper>}
    {plan && <Paper withBorder p="md">
      <Group justify="space-between"><Text fw={700}>DBA-review plan · no execution performed</Text><Button variant="light" leftSection={<IconDownload size={16} />} onClick={() => download('tdm-nexus-oracle-native-plan.json', JSON.stringify(plan, null, 2), 'application/json')}>Download plan</Button></Group>
      <Alert color="yellow" mt="sm" title="Not a usable snapshot or VDB">This downloaded review plan cannot be executed. The separate experimental worker requires its own single-use preview and isolated infrastructure; there is no automatic JDBC fallback.</Alert>
      <ol>{plan.steps.map((step, index) => <li key={index}><Text size="sm" mb="xs">{step}</Text></li>)}</ol>
      <Stack gap="sm">{plan.artifacts.map(artifact => <Paper key={artifact.name} withBorder p="sm"><Group justify="space-between"><Text fw={600}>{artifact.name}</Text><Button size="compact-sm" variant="subtle" onClick={() => download(artifact.name, artifact.content)}>Download review file</Button></Group><details><summary>Inspect file</summary><Code block mt="sm">{artifact.content}</Code></details></Paper>)}</Stack>
      <Text fw={700} mt="md">Before native execution can be enabled</Text><ul>{plan.executionBlockers.map((blocker, index) => <li key={index}><Text size="sm">{blocker}</Text></li>)}</ul>
    </Paper>}
    <BrowseModal opened={browse} onClose={() => setBrowse(false)} title="Choose Oracle source" items={sources.map(s => ({ value: String(s.id), label: s.name, detail: s.kind }))} emptyText="No source-capable Oracle connections are visible." onPick={value => {
      invalidate(); setSourceId(Number(value)); setReadiness(null); setSettings(emptySettings); setAcknowledged(false);
    }} />
  </Stack>;
}
