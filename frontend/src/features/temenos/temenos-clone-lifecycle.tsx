'use client';

import { useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, Paper, Select, Stack, Text, TextInput } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';

type Bookmark = { id: string; name: string; executionId: string };
type Operation = { id: string; kind: string; status: string; beforeExecutionId: string; afterExecutionId: string; message: string };
type Clone = { id: string; name: string; status: string; currentExecutionId: string; activeOperationId: string | null; bookmarks: Bookmark[]; operations: Operation[] };
const base = '/api/discovery/temenos/clones';

export function TemenosCloneLifecycle({ workspaceId, snapshots, plans }: {
  workspaceId: string;
  snapshots: { id: string; status: string; createdAt: string; recordCount: number }[];
  plans: { id: string; status: string; targetDataSourceId: number }[];
}) {
  const [selected, setSelected] = useState<string | null>(null);
  const [reservePlan, setReservePlan] = useState<string | null>(null);
  const [name, setName] = useState('');
  const [bookmarkName, setBookmarkName] = useState('');
  const [refreshId, setRefreshId] = useState<string | null>(null);
  const [bookmarkId, setBookmarkId] = useState<string | null>(null);
  const [confirmation, setConfirmation] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const history = useQuery({ queryKey: ['temenos-clones', workspaceId], queryFn: () => apiFetch<Clone[]>(`${base}?workspaceId=${encodeURIComponent(workspaceId)}`), retry: false });
  const clone = history.data?.find(c => c.id === selected);
  const idle = clone?.status === 'RESERVED' && !clone.activeOperationId;
  async function action(work: () => Promise<Clone>) {
    setBusy(true); setError(''); setConfirmation(null);
    try { const next = await work(); setSelected(next.id); await history.refetch(); }
    catch (e) { setError(e instanceof Error ? e.message : 'Operation failed. Refresh history and reconcile before retrying.'); await history.refetch(); }
    finally { setBusy(false); }
  }
  return <Paper p="sm" withBorder><Stack gap="sm">
    <Group justify="space-between"><Text fw={700}>5. Reserved clones & bookmarks</Text><Button variant="subtle" size="xs" onClick={() => void history.refetch()}>Refresh clone history</Button></Group>
    <Text size="sm">Reserve a verified nonproduction clone, bookmark its masked snapshot, then plan a refresh or rewind. XML-only changes preserve the exact record-key set. Drift blocks overwrites; keys and other columns are never changed.</Text>
    {error && <Alert color="red" withCloseButton onClose={() => setError('')}>{error}</Alert>}
    {history.isError && <Alert color="red">Clone history could not load. Refresh before attempting an operation.</Alert>}
    <details><summary>Reserve a committed clone delivery</summary><Stack mt="sm">
      <Text size="xs">Select a completed extraction above to see its committed plans. Reservation covers entire mapped tables, not individual rows. Identical schema/table names conflict even across connection aliases. Snapshot holds extend beyond 45 days until you release the clone.</Text>
      <Select searchable label="Committed delivery to reserve" placeholder="Choose a committed plan from the selected extraction" value={reservePlan} data={plans.filter(p => p.status === 'COMMITTED').map(p => ({ value: p.id, label: `Target ${p.targetDataSourceId} · ${p.id}` }))} onChange={v => { setReservePlan(v); setConfirmation(null); }} disabled={busy} />
      <TextInput label="Reserved clone name" value={name} maxLength={120} onChange={e => { setName(e.currentTarget.value); setConfirmation(null); }} disabled={busy} />
      <Checkbox label="Reserve these target tables and retain their frozen snapshot evidence until release" checked={confirmation === `reserve:${reservePlan}`} onChange={e => setConfirmation(e.currentTarget.checked ? `reserve:${reservePlan}` : null)} disabled={busy || !reservePlan} />
      <Button disabled={busy || !reservePlan || !plans.some(p => p.id === reservePlan && p.status === 'COMMITTED') || !name.trim() || confirmation !== `reserve:${reservePlan}`} onClick={() => action(() => apiPost<Clone>(base, { deliveryPlanId: reservePlan, name, confirmed: true }))}>Verify baseline & reserve clone</Button>
    </Stack></details>
    <Select searchable label="Reserved clone" placeholder="Search retained environments" value={selected} data={(history.data || []).map(c => ({ value: c.id, label: `${c.name} · ${c.status}` }))} onChange={v => { setSelected(v); setRefreshId(null); setBookmarkId(null); setConfirmation(null); }} disabled={busy} />
    {clone && <Stack gap="sm">
      <Group><Badge color={clone.status === 'UNCERTAIN' ? 'orange' : 'blue'}>{clone.status}</Badge><Text size="xs">Verified baseline: {clone.currentExecutionId}</Text></Group>
      {['UNCERTAIN', 'BUSY'].includes(clone.status) && <Alert color="orange">An operation is unresolved. Its before/after snapshots remain pinned; new changes and release are blocked. Reconcile below—do not replay.</Alert>}
      {clone.status === 'RELEASED' && <Text size="sm">Reservation released. Target data was left untouched; frozen payloads return to their normal retention schedule.</Text>}
      {idle && <>
        <Group align="end"><TextInput label="Bookmark name" value={bookmarkName} onChange={e => setBookmarkName(e.currentTarget.value)} maxLength={120} disabled={busy} style={{ flex: 1 }} /><Button disabled={busy || !bookmarkName.trim()} onClick={() => action(() => apiPost<Clone>(`${base}/${clone.id}/bookmarks`, { name: bookmarkName }))}>Verify & bookmark</Button></Group>
        <Group align="end"><Select label="Fresh snapshot for refresh" searchable value={refreshId} data={snapshots.filter(s => s.status === 'READY' && s.id !== clone.currentExecutionId).map(s => ({ value: s.id, label: `${s.createdAt} · ${s.recordCount} rows · ${s.id}` }))} onChange={setRefreshId} disabled={busy} style={{ flex: 1 }} /><Button variant="light" disabled={busy || !refreshId} onClick={() => action(() => apiPost<Clone>(`${base}/${clone.id}/changes`, { executionId: refreshId }))}>Plan refresh</Button></Group>
        <Group align="end"><Select label="Bookmark to rewind" searchable value={bookmarkId} data={clone.bookmarks.filter(b => b.executionId !== clone.currentExecutionId).map(b => ({ value: b.id, label: b.name }))} onChange={setBookmarkId} disabled={busy} style={{ flex: 1 }} /><Button variant="light" disabled={busy || !bookmarkId} onClick={() => action(() => apiPost<Clone>(`${base}/${clone.id}/changes`, { bookmarkId }))}>Plan rewind</Button></Group>
      </>}
      {clone.operations.map(op => <Paper key={op.id} withBorder p="xs"><Stack gap="xs">
        <Group justify="space-between"><Text size="sm" fw={600}>{op.kind}</Text><Badge>{op.status}</Badge></Group><Text size="sm">{op.message}</Text>
        <Text size="xs">{op.beforeExecutionId} → {op.afterExecutionId}</Text>
        {idle && ['READY', 'ROLLED_BACK'].includes(op.status) && op.beforeExecutionId === clone.currentExecutionId && <>
          <Checkbox label={`Confirm ${op.kind.toLowerCase()} of XML only (${op.id.slice(0, 8)})`} checked={confirmation === op.id} onChange={e => setConfirmation(e.currentTarget.checked ? op.id : null)} disabled={busy} />
          <Button disabled={busy || confirmation !== op.id} onClick={() => action(() => apiPost<Clone>(`${base}/${clone.id}/changes/${op.id}/apply`, { confirmed: true }))}>Apply reviewed {op.kind.toLowerCase()}</Button>
        </>}
        {clone.activeOperationId === op.id && ['APPLYING', 'UNCERTAIN'].includes(op.status) && <Button variant="light" disabled={busy} onClick={() => action(() => apiPost<Clone>(`${base}/${clone.id}/changes/${op.id}/reconcile`, {}))}>Reconcile frozen states · read only</Button>}
      </Stack></Paper>)}
      {idle && <details><summary>Release reservation (keep target data)</summary><Stack mt="sm">
        <Checkbox label="Release the table reservation and retention holds; do not delete target records" checked={confirmation === `release:${clone.id}`} disabled={busy} onChange={e => setConfirmation(e.currentTarget.checked ? `release:${clone.id}` : null)} />
        <Button color="orange" variant="light" disabled={busy || confirmation !== `release:${clone.id}`} onClick={() => action(() => apiPost<Clone>(`${base}/${clone.id}/release`, { confirmed: true }))}>Release clone reservation</Button>
      </Stack></details>}
    </Stack>}
  </Stack></Paper>;
}
