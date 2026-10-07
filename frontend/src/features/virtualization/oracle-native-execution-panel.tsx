'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, Paper, Stack, Text, TextInput } from '@mantine/core';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { BrowseModal } from './components';
import { OracleNativeLifecyclePanel } from './oracle-native-lifecycle-panel';

type Worker = { id: string; label: string; sourceId: number };
type Configuration = { enabled: boolean; lifecycleEnabled?: boolean; workers: Worker[] };
type Run = { id: string; status: string; stage: string; worker_id: string; expires_at: string; operation?: string;
  evidence: Record<string, string | number>; events: { status: string; stage: string; recorded_at: string }[] };
const base = '/api/virtualization/oracle-native/execution';

export function OracleNativeExecutionPanel() {
  const { can } = usePermissions();
  const admin = can('admin.all');
  const [config, setConfig] = useState<Configuration | null>(null);
  const [runs, setRuns] = useState<Run[]>([]);
  const [worker, setWorker] = useState<Worker | null>(null);
  const [browse, setBrowse] = useState(false);
  const [scn, setScn] = useState('');
  const [scope, setScope] = useState(false);
  const [consent, setConsent] = useState(false);
  const [preview, setPreview] = useState<Run | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [releasing, setReleasing] = useState<string | null>(null);
  const [cleaned, setCleaned] = useState(false);
  const generation = useRef(0);
  const invalidate = () => { generation.current++; setPreview(null); setConsent(false); };
  const refresh = useCallback(async () => { setRuns(await apiFetch<Run[]>(`${base}/runs`)); }, []);
  useEffect(() => {
    if (!admin) return;
    let active = true;
    const counter = generation;
    void Promise.all([apiFetch<Configuration>(`${base}/configuration`), apiFetch<Run[]>(`${base}/runs`)]).then(([configuration, history]) => {
      if (active) { setConfig(configuration); setRuns(history); }
    }).catch(e => { if (active) setError(e instanceof Error ? e.message : 'Native worker configuration unavailable.'); });
    return () => { active = false; counter.current++; };
  }, [admin]);
  const action = async (work: () => Promise<void>) => {
    setBusy(true); setError(null);
    try { await work(); } catch (e) { setError(e instanceof Error ? e.message : 'Check saved run status before trying again.'); }
    finally { setBusy(false); }
  };
  if (!admin) return null;
  return <Paper withBorder p="md" data-testid="oracle-native-execution">
    <Group justify="space-between"><Text fw={750}>Isolated native execution</Text><Badge color="yellow">Experimental · not a usable VDB</Badge></Group>
    <Text size="sm" c="dimmed" mt="xs">The restore action captures an unopened auxiliary. Separate, disabled-by-default lifecycle actions below handle restricted opening, thin clones, bookmarks and recovery images. Real Oracle/ZFS qualification is still required.</Text>
    {error && <Alert mt="sm" color="red" withCloseButton onClose={() => setError(null)} title="Native execution needs attention">{error}</Alert>}
    {config && !config.enabled && <Alert mt="sm" color="blue">Disabled by default. Configure a dedicated Linux/Oracle 19c/ZFS worker, pinned SSH identity and read-only backup inventory before execution is available.</Alert>}
    {config?.enabled && <Stack mt="md" gap="sm">
      <Button variant="default" disabled={busy} onClick={() => setBrowse(true)}>{worker?.label || 'Choose isolated worker'}</Button>
      {config.workers.length === 0 && <Text size="sm">No configured workers are visible for your sources.</Text>}
      <TextInput label="Native execution recovery SCN (exclusive)" value={scn} disabled={busy} onChange={e => { invalidate(); setScn(e.currentTarget.value); }} />
      <Checkbox label="I acknowledge whole-database scope, including all PDBs." checked={scope} disabled={busy} onChange={e => { invalidate(); setScope(e.currentTarget.checked); }} />
      <Button variant="light" disabled={busy || !worker || !scope || !/^[1-9][0-9]{0,37}$/.test(scn)} onClick={() => void action(async () => {
        const token = ++generation.current; setPreview(null); setConsent(false);
        const result = await apiPost<Run>(`${base}/previews`, { workerId: worker?.id, untilScn: scn, wholeDatabaseAcknowledged: scope });
        if (token === generation.current) setPreview(result); await refresh();
      })}>Check worker and create execution preview</Button>
    </Stack>}
    {preview && <Alert mt="md" color="yellow" title="Single-use restore approval">
      <Text size="sm">Preview {preview.id}. Expires {new Date(preview.expires_at).toLocaleString()}. No restore has started.</Text>
      <Checkbox mt="sm" label="I approve writing only this isolated auxiliary dataset and capturing a closed snapshot. This does not publish a usable database." checked={consent} disabled={busy} onChange={e => setConsent(e.currentTarget.checked)} />
      <Button mt="sm" color="orange" disabled={!consent || busy} onClick={() => void action(async () => {
        const id = preview.id; invalidate(); // A lost response must never offer blind retry.
        try { await apiPost(`${base}/runs/${id}/execute`, { isolatedRestoreAcknowledged: true }); }
        finally { await refresh(); }
      })}>Execute isolated restore</Button>
    </Alert>}
    <div style={{ marginTop: 16 }}><OracleNativeLifecyclePanel enabled={!!config?.lifecycleEnabled} workers={config?.workers || []} runs={runs} refresh={refresh} /></div>
    <Group justify="space-between" mt="md"><Text fw={650}>Durable run history</Text><Button size="compact-sm" variant="subtle" disabled={busy} onClick={() => void action(refresh)}>Refresh native history</Button></Group>
    <Stack gap="xs" mt="xs">{runs.map(run => <Paper key={run.id} withBorder p="sm">
      <Group justify="space-between"><Text size="sm" fw={600}>{run.worker_id} · {run.id.slice(0, 8)}</Text><Badge color={run.status === 'SNAPSHOT_CAPTURED' ? 'blue' : run.status === 'RECOVERY_REQUIRED' ? 'red' : 'gray'}>{run.status.replaceAll('_', ' ')}</Badge></Group>
      <Text size="sm">Stage: {run.stage.replaceAll('_', ' ')}</Text>
      {run.operation && <Text size="sm">Operation: {run.operation.replaceAll('_', ' ')}</Text>}
      {run.status === 'OPEN_RESTRICTED' && <Text size="sm" c="orange">Quarantined / restricted only. CDB PDBs remain closed. No application cutover.</Text>}
      {['BOOKMARK_CAPTURED', 'IMAGE_CAPTURED'].includes(run.status) && <Text size="sm" c="dimmed">Closed, sealed image. Use a fresh branch; the original dataset remains unmounted.</Text>}
      {run.status === 'SUPERSEDED' && <Text size="sm" c="dimmed">A later lifecycle operation consumed this database state. Refer to the newer run.</Text>}
      {run.evidence.errorCode && <Text size="sm" c="red">{run.evidence.errorCode}</Text>}
      {run.evidence.snapshot && <Text size="sm">Closed snapshot: {run.evidence.snapshot}</Text>}
      {run.status === 'SNAPSHOT_CAPTURED' && <Text size="sm" c="dimmed">Not application-ready. No database was opened or published.</Text>}
      {run.status === 'RELEASED' && <Text size="sm" c="dimmed">Dataset slot released after DBA cleanup. Kept for history only.</Text>}
      {!['PREVIEW', 'RELEASED'].includes(run.status) && <Button mt="xs" size="compact-sm" variant="light" disabled={busy} onClick={() => void action(async () => { await apiPost(`${base}/runs/${run.id}/reconcile`, {}); await refresh(); })}>Check worker status · no replay</Button>}
      {(run.operation || 'RESTORE') === 'RESTORE' && ['SNAPSHOT_CAPTURED', 'RECOVERY_REQUIRED'].includes(run.status) && (releasing === run.id
        ? <Alert mt="xs" color="orange" title="Release this dataset slot">
            <Text size="sm">TDM Nexus deletes nothing. The worker checks that no operation holds the dataset, the auxiliary is shut down and the staging directory is empty.</Text>
            <Checkbox mt="xs" label="A DBA has shut down the auxiliary and emptied the staging directory." checked={cleaned} disabled={busy} onChange={e => setCleaned(e.currentTarget.checked)} />
            <Group mt="xs" gap="xs">
              <Button size="compact-sm" color="orange" disabled={!cleaned || busy} onClick={() => void action(async () => {
                try { await apiPost(`${base}/runs/${run.id}/release`, { operatorCleanupConfirmed: true }); setReleasing(null); setCleaned(false); }
                finally { await refresh(); }
              })}>Release slot</Button>
              <Button size="compact-sm" variant="default" disabled={busy} onClick={() => { setReleasing(null); setCleaned(false); }}>Cancel</Button>
            </Group>
          </Alert>
        : <Button mt="xs" ml="xs" size="compact-sm" variant="subtle" color="orange" disabled={busy} onClick={() => { setReleasing(run.id); setCleaned(false); }}>Release dataset slot…</Button>)}
      <details><summary>Run evidence</summary>{run.events.map((event, index) => <Text key={index} size="xs">{event.recorded_at} · {event.status} · {event.stage}</Text>)}</details>
    </Paper>)}{runs.length === 0 && <Text size="sm" c="dimmed">No native execution previews or runs yet.</Text>}</Stack>
    <BrowseModal opened={browse} onClose={() => setBrowse(false)} title="Choose isolated native worker" items={(config?.workers || []).map(w => ({ value: w.id, label: w.label, detail: `Oracle source #${w.sourceId}` }))} emptyText="No workers configured." onPick={id => { invalidate(); setWorker(config?.workers.find(w => w.id === id) || null); }} />
  </Paper>;
}
