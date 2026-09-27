'use client';

import { useRef, useState } from 'react';
import { Alert, Button, Checkbox, Group, Stack, Text, TextInput } from '@mantine/core';
import { apiPost } from '@/lib/api';
import { BrowseModal } from './components';

type Worker = { id: string; label: string; sourceId: number };
type Run = { id: string; worker_id: string; status: string; operation?: string; expires_at: string; recoveryScnExclusive?: string };
const operations = [
  { value: 'OPEN', label: 'Open recovered auxiliary', detail: 'Restricted access only. No application release; CDB PDBs remain closed.' },
  { value: 'BOOKMARK', label: 'Capture a closed bookmark', detail: 'Stops this quarantined database and unmounts its dataset. This causes downtime.' },
  { value: 'PROVISION', label: 'Create a thin-clone branch', detail: 'New dataset, SID and database ID from a sealed bookmark or recovery image.' },
  { value: 'REFRESH', label: 'Refresh into a new branch', detail: 'Use a newer image. Retain the previous database; no automatic connection switch.' },
  { value: 'REWIND', label: 'Rewind into a new branch', detail: 'Use a saved bookmark/image. Retain the previous database and later snapshots.' },
  { value: 'CAPTURE_IMAGE', label: 'Capture a prepared recovery image', detail: 'Advanced: DBA-restored, mounted source-identity image on the isolated host. Not the source database.' },
  { value: 'INCREMENTAL_REFRESH', label: 'Recover an image with incrementals', detail: 'New source-identity branch; verify backup checksums and recover to an exclusive SCN. No opening.' },
];

export function OracleNativeLifecyclePanel({ enabled, workers, runs, refresh }: {
  enabled: boolean; workers: Worker[]; runs: Run[]; refresh: () => Promise<void>;
}) {
  const [operation, setOperation] = useState('OPEN');
  const [worker, setWorker] = useState('');
  const [parent, setParent] = useState('');
  const [previous, setPrevious] = useState('');
  const [scn, setScn] = useState('');
  const [ack, setAck] = useState(false);
  const [approve, setApprove] = useState(false);
  const [picker, setPicker] = useState<string | null>(null);
  const [preview, setPreview] = useState<Run | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const version = useRef(0);
  const invalidate = () => { version.current++; setPreview(null); setApprove(false); };
  const choice = operations.find(o => o.value === operation)!;
  const branchReplacement = operation === 'REFRESH' || operation === 'REWIND';
  const parentStates = operation === 'OPEN' ? ['SNAPSHOT_CAPTURED'] : operation === 'BOOKMARK' ? ['OPEN_RESTRICTED'] : ['BOOKMARK_CAPTURED', 'IMAGE_CAPTURED'];
  const parentRuns = runs.filter(r => parentStates.includes(r.status));
  const previousRuns = runs.filter(r => r.status === 'OPEN_RESTRICTED');
  const label = (id: string) => { const r = runs.find(item => item.id === id); return r ? `${r.worker_id} / ${r.operation || 'restore'} / ${id.slice(0, 8)}` : 'Choose saved native run'; };
  const act = async (work: () => Promise<void>) => {
    setBusy(true); setError(null);
    try { await work(); } catch (e) { setError(e instanceof Error ? e.message : 'Check worker status before retrying.'); }
    finally { setBusy(false); }
  };
  return <details data-testid="oracle-native-lifecycle">
    <summary>Native database lifecycle - isolated lab</summary>
    <Stack gap="sm" mt="sm">
      <Text size="sm">Thin clones, restricted opening, bookmarks and recovery images. Refresh/rewind create new branches; they do not overwrite an existing database or switch application connections.</Text>
      {!enabled && <Alert color="blue">Lifecycle execution is disabled. Real Oracle/Linux/ZFS acceptance is still required. A separate administrator-managed lifecycle flag and quarantined worker profiles are required.</Alert>}
      {error && <Alert color="red" title="Lifecycle needs attention" withCloseButton onClose={() => setError(null)}>{error}</Alert>}
      <Group grow><Button variant="default" disabled={busy || !enabled} onClick={() => setPicker('operation')}>{choice.label}</Button>
        <Button variant="default" disabled={busy || !enabled} onClick={() => setPicker('worker')}>{workers.find(w => w.id === worker)?.label || 'Choose target worker profile'}</Button></Group>
      <Text size="sm" c={operation === 'BOOKMARK' ? 'orange' : 'dimmed'}>{choice.detail}</Text>
      {operation !== 'CAPTURE_IMAGE' && <Button variant="default" disabled={busy || !enabled} onClick={() => setPicker('parent')}>Parent: {label(parent)}</Button>}
      {branchReplacement && <Button variant="default" disabled={busy || !enabled} onClick={() => setPicker('previous')}>Retain previous branch: {label(previous)}</Button>}
      <TextInput label="Recovery SCN (exclusive, decimal string)" description={operation === 'CAPTURE_IMAGE' ? 'Prepared image checkpoint + 1; source DBID and incarnation must match.' : 'For opening/bookmarking, use the recovery boundary of the parent. Incremental recovery must advance it.'}
        value={scn} disabled={busy || !enabled} onChange={e => { invalidate(); setScn(e.currentTarget.value); }} />
      <Checkbox label="I acknowledge isolated-lab writes and the stated downtime. This is not an application-ready database release." checked={ack} disabled={busy || !enabled}
        onChange={e => { invalidate(); setAck(e.currentTarget.checked); }} />
      <Button variant="light" disabled={busy || !enabled || !ack || !worker || !/^[1-9][0-9]{0,37}$/.test(scn) || (operation !== 'CAPTURE_IMAGE' && !parent) || (branchReplacement && !previous)}
        onClick={() => void act(async () => {
          invalidate(); const current = version.current;
          const result = await apiPost<Run>('/api/virtualization/oracle-native/execution/lifecycle-previews', {
            workerId: worker, operation, parentRunId: parent || null, previousRunId: previous || null, untilScn: scn, isolatedLifecycleAcknowledged: ack,
          });
          if (version.current === current) setPreview(result);
          await refresh();
        })}>Check lifecycle prerequisites</Button>
      {preview && <Alert color="yellow" title={`Single-use approval: ${choice.label}`}>
        <Text size="sm">{choice.detail} Preview expires {new Date(preview.expires_at).toLocaleString()}.</Text>
        <Checkbox mt="xs" label={`I approve: ${choice.label}`} checked={approve} disabled={busy} onChange={e => setApprove(e.currentTarget.checked)} />
        <Button mt="sm" color="orange" disabled={busy || !approve} onClick={() => void act(async () => {
          const id = preview.id; invalidate();
          try { await apiPost(`/api/virtualization/oracle-native/execution/runs/${id}/execute`, { isolatedRestoreAcknowledged: true }); }
          finally { await refresh(); }
        })}>Execute approved lifecycle operation</Button>
      </Alert>}
    </Stack>
    <BrowseModal opened={picker !== null} onClose={() => setPicker(null)} title={picker === 'operation' ? 'Choose native lifecycle action' : picker === 'worker' ? 'Choose configured worker' : 'Choose native run'}
      items={picker === 'operation' ? operations : picker === 'worker' ? workers.map(w => ({ value: w.id, label: w.label, detail: `Oracle source #${w.sourceId}` }))
        : (picker === 'previous' ? previousRuns : parentRuns).map(r => ({ value: r.id, label: label(r.id), detail: r.status.replaceAll('_', ' ') }))}
      emptyText="No eligible configured workers or saved runs. Refresh native history after checking worker status."
      onPick={id => { invalidate(); if (picker === 'operation') { setOperation(id); setParent(''); setPrevious(''); setAck(false); }
        else if (picker === 'worker') setWorker(id); else if (picker === 'previous') setPrevious(id); else {
          setParent(id); const selected = runs.find(r => r.id === id);
          if (operation !== 'INCREMENTAL_REFRESH' && selected?.recoveryScnExclusive) setScn(selected.recoveryScnExclusive);
        } setPicker(null); }} />
  </details>;
}
