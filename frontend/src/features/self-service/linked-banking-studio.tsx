'use client';

import { useEffect, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, Group, NumberInput, Paper, ScrollArea, SegmentedControl, Select, SimpleGrid, Stack, Text, TextInput, Title } from '@mantine/core';
import { IconDownload, IconRefresh } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, apiFetch, apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import { usePermissions, type AuthMe } from '@/lib/use-permissions';

type Configuration = { customers: number; accountsPerCustomer: number; cardsPerAccount: number; transactionsPerAccount: number; asOfDate: string; currency: string };
type Request = { name: string; configuration: Configuration; seed: string; requestKey: string; reviewed: boolean };
type Run = { runId: string; name: string; configuration: Configuration; seed: string; firstCustomer: number; lastCustomer: number; sha256: string; createdAt: string; replayed?: boolean; evidence?: Record<string, string | number>; preview?: unknown[]; note?: string };
const BASE = '/api/self-service/banking-data/runs';
const DEFAULT: Configuration = { customers: 1000, accountsPerCustomer: 2, cardsPerAccount: 1, transactionsPerAccount: 4, asOfDate: new Date().toISOString().slice(0, 10), currency: 'USD' };

export function LinkedBankingStudio() {
  const { can } = usePermissions();
  const client = useQueryClient();
  const userId = client.getQueryData<AuthMe>(keys.auth.me)?.user?.userId;
  const storageKey = userId ? `forge-banking-pending-${userId}` : null;
  const history = useQuery({ queryKey: ['linked-banking-runs', userId], queryFn: () => apiFetch<Run[]>(BASE), enabled: can('provision.read') });
  const [configuration, setConfiguration] = useState<Configuration>(DEFAULT);
  const [name, setName] = useState('Linked banking customers');
  const [seed, setSeed] = useState('');
  const [mode, setMode] = useState('NEW');
  const [reviewed, setReviewed] = useState(false);
  const [selected, setSelected] = useState<string | null>(null);
  const [result, setResult] = useState<Run | null>(null);
  const [pending, setPending] = useState<Request | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [restored, setRestored] = useState(false);
  useEffect(() => {
    setPending(null); setResult(null); setRestored(false);
    if (!storageKey) return;
    try {
      const raw = sessionStorage.getItem(storageKey);
      if (raw) {
        const saved = JSON.parse(raw) as Request;
        if (!saved.requestKey || !saved.configuration || !saved.name) throw new Error('Invalid retry state');
        setPending(saved); setName(saved.name); setConfiguration(saved.configuration); setSeed(saved.seed); setReviewed(true); setMode('NEW');
      }
    } catch { setError('Saved retry state could not be read. Check saved runs before starting another request.'); return; }
    setRestored(true);
  }, [storageKey]);
  const total = configuration.customers * (1 + configuration.accountsPerCustomer * (1 + configuration.cardsPerAccount + configuration.transactionsPerAccount));
  const frozen = busy || !!pending;
  function change(patch: Partial<Configuration>) { setConfiguration(c => ({ ...c, ...patch })); setReviewed(false); setResult(null); }
  async function run() {
    if (!storageKey || !restored) return;
    const request = pending || { name, configuration, seed, requestKey: crypto.randomUUID(), reviewed };
    setBusy(true); setError('');
    try {
      // Persist before sending: refresh/network failure must not silently create a new logical run.
      sessionStorage.setItem(storageKey, JSON.stringify(request)); setPending(request);
      const output = await apiPost<Run>(BASE, request);
      setResult(output); sessionStorage.removeItem(storageKey); setPending(null); setReviewed(false);
      await client.invalidateQueries({ queryKey: ['linked-banking-runs', userId] });
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Generation could not be confirmed');
      if (e instanceof ApiError && [400, 401, 403, 404].includes(e.status)) { sessionStorage.removeItem(storageKey); setPending(null); }
    } finally { setBusy(false); }
  }
  async function replay() {
    if (!selected) return;
    setBusy(true); setError('');
    try { setResult(await apiFetch<Run>(`${BASE}/${selected}`)); }
    catch (e) { setError(e instanceof Error ? e.message : 'Saved dataset could not be read'); }
    finally { setBusy(false); }
  }
  async function download() {
    if (!result) return;
    setBusy(true); setError('');
    try {
      const response = await fetch(`${BASE}/${result.runId}/download`, { credentials: 'include', cache: 'no-store' });
      if (!response.ok || !response.headers.get('content-type')?.includes('application/json')) throw new Error(`Download failed (${response.status}); no file was saved.`);
      const bytes = await response.arrayBuffer();
      const digest = await crypto.subtle.digest('SHA-256', bytes);
      const hash = Array.from(new Uint8Array(digest)).map(b => b.toString(16).padStart(2, '0')).join('');
      if (hash !== result.sha256) throw new Error('Download checksum differs from the saved receipt; no file was saved.');
      const url = URL.createObjectURL(new Blob([bytes], { type: 'application/json' }));
      const anchor = document.createElement('a'); anchor.href = url; anchor.download = `banking-${result.runId}.json`; anchor.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (e) { setError(e instanceof Error ? e.message : 'Download failed'); }
    finally { setBusy(false); }
  }
  return <Stack gap="md">
    <Group justify="space-between"><div><Title order={3}>Linked banking data</Title><Text c="dimmed" size="sm">Customers → accounts → cards → transactions. Nested JSON, verified relationships, saved replay.</Text></div><Badge variant="light">No source database or AI required</Badge></Group>
    {error && <Alert color="red" withCloseButton onClose={() => setError('')} title="Request needs attention">{error}</Alert>}
    {history.error && <Alert color="orange" title="Saved runs unavailable">{history.error.message}<Button size="compact-xs" variant="subtle" onClick={() => history.refetch()}>Retry history</Button></Alert>}
    <SegmentedControl aria-label="Dataset mode" disabled={frozen} value={mode} onChange={v => { setMode(v); setResult(null); }} data={[{ value: 'NEW', label: 'Generate new records' }, { value: 'REPLAY', label: 'Repeat a saved dataset' }]} />
    {mode === 'NEW' ? <Paper withBorder p="md"><Stack>
      <SimpleGrid cols={{ base: 1, sm: 2 }}><TextInput label="Dataset name" maxLength={160} value={name} disabled={frozen} onChange={e => { setName(e.currentTarget.value); setReviewed(false); }} /><TextInput label="Optional value seed" description="New runs always receive new IDs—even with the same seed. To repeat exactly, select a saved dataset." maxLength={128} value={seed} disabled={frozen} onChange={e => { setSeed(e.currentTarget.value); setReviewed(false); }} /></SimpleGrid>
      <SimpleGrid cols={{ base: 1, sm: 2, lg: 4 }}>
        <NumberInput label="Customers" min={1} max={1000} allowDecimal={false} value={configuration.customers} disabled={frozen} onChange={v => change({ customers: Number(v) })} />
        <NumberInput label="Accounts per customer" min={1} max={3} allowDecimal={false} value={configuration.accountsPerCustomer} disabled={frozen} onChange={v => change({ accountsPerCustomer: Number(v) })} />
        <NumberInput label="Cards per account" min={1} max={2} allowDecimal={false} value={configuration.cardsPerAccount} disabled={frozen} onChange={v => change({ cardsPerAccount: Number(v) })} />
        <NumberInput label="Transactions per account" min={1} max={20} allowDecimal={false} value={configuration.transactionsPerAccount} disabled={frozen} onChange={v => change({ transactionsPerAccount: Number(v) })} />
      </SimpleGrid>
      <Group align="start"><TextInput label="Reference date (UTC)" type="date" min="1970-01-01" max="2099-12-31" value={configuration.asOfDate} disabled={frozen} onChange={e => change({ asOfDate: e.currentTarget.value })} /><Select searchable label="Currency" data={['USD', 'GBP', 'EUR', 'INR', 'AED', 'QAR', 'CAD', 'AUD']} value={configuration.currency} disabled={frozen} onChange={v => v && change({ currency: v })} /></Group>
      <Text size="sm" c={total > 30000 ? 'red' : 'dimmed'}>{configuration.customers.toLocaleString()} customers · {total.toLocaleString()} total linked records (limit 30,000)</Text>
      <details><summary>Review the banking rules</summary><Text size="sm" mt="xs">All customers/accounts/cards are active. Two-decimal opening balances are 1,000–5,000. Transactions are chronological credits/debits; roughly one in five is a simulated failure and does not change the balance (small runs vary). Posted debits never overdraw the account. Shared identities, valid card checksums, dates and closing balances are checked before saving. This is a banking test template, not proof of compliance with your application’s rules.</Text></details>
      <Alert color="blue">New IDs and card numbers are allocated within this TDM Nexus installation. Existing external databases are not inspected or written. Restoring an older TDM Nexus database can rewind its allocator; coordinate restores before appending to external targets.</Alert>
      <Checkbox label="I reviewed the banking rules and want synthetic JSON only." checked={reviewed} disabled={frozen} onChange={e => setReviewed(e.currentTarget.checked)} />
      {pending && <Text size="sm" c="orange">This request is frozen until confirmed. Retry uses the same request key and cannot allocate twice. It is retained in this browser tab across refresh.</Text>}
      <Group><Button loading={busy} disabled={!can('provision.run') || !restored || (!pending && (!reviewed || !name.trim() || total > 30000 || configuration.customers < 1))} onClick={run}>{pending ? 'Retry same request' : 'Generate new linked dataset'}</Button><Text size="xs" c="dimmed">Successful datasets and their settings are saved automatically.</Text></Group>
    </Stack></Paper> : <Paper withBorder p="md"><Stack>
      <Select searchable label="Saved banking dataset" placeholder="Search by name or customer range" nothingFoundMessage="No saved datasets" value={selected} onChange={v => { setSelected(v); setResult(null); }} data={(history.data || []).map(r => ({ value: r.runId, label: `${r.name} · customers ${r.firstCustomer}–${r.lastCustomer} · ${new Date(r.createdAt).toLocaleString()}` }))} />
      <Text size="sm" c="dimmed">Reads the immutable JSON snapshot and verifies its checksum. No new IDs, generation or application writes.</Text>
      <Group><Button disabled={!selected} loading={busy} onClick={replay}>Load exact saved dataset</Button><Button variant="subtle" leftSection={<IconRefresh size={14} />} onClick={() => history.refetch()}>Refresh saved runs</Button></Group>
    </Stack></Paper>}
    {result && <Paper withBorder p="md"><Stack>
      <Group justify="space-between"><div><Text fw={700}>{result.name}</Text><Text size="sm" c="dimmed">Customer allocation {result.firstCustomer}–{result.lastCustomer} · {result.replayed ? 'Saved dataset replay' : 'New dataset saved'}</Text></div><Badge color="green">{result.evidence?.status || 'Saved'}</Badge></Group>
      <Group gap="xs">{['customers', 'accounts', 'cards', 'transactions'].map(key => <Badge key={key} variant="light">{result.evidence?.[key]} {key}</Badge>)}</Group>
      <Text size="sm">Relationships: {result.evidence?.relationships} · Dates: {result.evidence?.dates} · Ledger balances: {result.evidence?.ledgerBalances}</Text>
      <Text size="xs" style={{ overflowWrap: 'anywhere' }}>SHA-256: {result.sha256}</Text>
      <Group><Button leftSection={<IconDownload size={16} />} loading={busy} onClick={download}>Download exact JSON</Button><Button variant="default" disabled={frozen} onClick={() => { setConfiguration(result.configuration); setSeed(result.seed); setName(result.name); setMode('NEW'); setReviewed(false); setResult(null); }}>Reuse settings for new records</Button></Group>
      <details><summary>Preview one customer and linked records</summary><ScrollArea h={320} mt="sm"><Code block>{JSON.stringify(result.preview, null, 2)}</Code></ScrollArea></details>
      <Text size="xs" c="dimmed">{result.note}</Text>
    </Stack></Paper>}
  </Stack>;
}
