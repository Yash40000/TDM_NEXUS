'use client';

import { useState } from 'react';
import { Alert, Badge, Button, Code, Group, Paper, Stack, Table, Text, Textarea, TextInput, SimpleGrid } from '@mantine/core';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';

export type ViewProposal = { fingerprint: string | null; status: string; executable: boolean; fields: { column: string; sourceColumn: string | null; selector: string | null; kind: string; reason: string }[]; issues: string[] };
export type ViewInventory = { views: { owner: string; name: string; proposal: ViewProposal }[]; limitations: string[] };
type Definition = { owner: string; table: string; payloadColumn: string; keyColumn: string; definition: string };

export function ViewProposalResult({ result }: { result: ViewProposal }) {
  return <Stack gap="xs"><Group><Badge color="orange">{result.status.replaceAll('_', ' ')}</Badge><Text size="xs">Not executable · not approved</Text></Group>
    <Table.ScrollContainer minWidth={700}><Table><Table.Thead><Table.Tr><Table.Th>View column</Table.Th><Table.Th>Source column</Table.Th><Table.Th>Proposed XML selector</Table.Th><Table.Th>Result</Table.Th><Table.Th>Review reason</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{result.fields.map((field, index) => <Table.Tr key={`${field.column}:${index}`}><Table.Td>{field.column}</Table.Td><Table.Td>{field.sourceColumn || 'Unresolved'}</Table.Td><Table.Td>{field.selector ? <Code>{field.selector}</Code> : '—'}</Table.Td><Table.Td><Badge color={field.kind === 'UNRESOLVED' ? 'red' : 'blue'}>{field.kind}</Badge></Table.Td><Table.Td>{field.reason}</Table.Td></Table.Tr>)}</Table.Tbody></Table></Table.ScrollContainer>
    {result.issues.map(issue => <Text size="sm" key={issue}>{issue}</Text>)}
    {result.fingerprint && <Text size="xs" c="dimmed" style={{ overflowWrap: 'anywhere' }}>Definition fingerprint: {result.fingerprint}</Text>}
  </Stack>;
}

export function TemenosViewMappings() {
  const { can } = usePermissions();
  const [input, setInput] = useState<Definition>({ owner: '', table: '', payloadColumn: 'XMLRECORD', keyColumn: 'RECID', definition: '' });
  const [result, setResult] = useState<ViewProposal | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  function change(patch: Partial<Definition>) { setInput(current => ({ ...current, ...patch })); setResult(null); setError(''); }
  async function example() {
    setBusy(true); setResult(null); setError('');
    try { setInput(await apiFetch<Definition>('/api/discovery/temenos/view-example')); }
    catch (e) { setError(e instanceof Error ? e.message : 'Example could not load'); }
    finally { setBusy(false); }
  }
  async function analyze() {
    setBusy(true); setResult(null); setError('');
    try { setResult(await apiPost<ViewProposal>('/api/discovery/temenos/view-analysis', input)); }
    catch (e) { setError(e instanceof Error ? e.message : 'Analysis failed'); }
    finally { setBusy(false); }
  }
  function download() {
    if (!result) return;
    const url = URL.createObjectURL(new Blob([JSON.stringify({ source: input, proposal: result }, null, 2)], { type: 'application/json' }));
    const a = document.createElement('a'); a.href = url; a.download = 'forge-temenos-view-proposal.json'; a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  return <Stack><Alert color="blue">Try the fictional view without an Oracle connection. Definitions are parsed as text only—never executed. Do not paste customer records or secrets. Real view definitions are not substitutes for dictionary and multivalue validation.</Alert>
    {error && <Alert color="red" withCloseButton onClose={() => setError('')}>{error}</Alert>}
    <Group><Button variant="light" onClick={example} disabled={busy || !can('discovery.read')}>Load fictional view example</Button><Text size="xs" c="dimmed">Includes an unresolved custom function to demonstrate safe rejection.</Text></Group>
    <Paper withBorder p="md"><Stack><SimpleGrid cols={{ base: 1, md: 2 }}>
      {([['owner', 'Source owner'], ['table', 'Source table'], ['payloadColumn', 'XML payload column'], ['keyColumn', 'Key column']] as const).map(([field, label]) => <TextInput key={field} label={label} value={input[field]} disabled={busy} onChange={e => change({ [field]: e.currentTarget.value })} />)}
    </SimpleGrid><Textarea label="View SELECT definition" description="Paste the SELECT body from the view definition, not CREATE VIEW DDL. Simple single-table projections are supported; complex SQL stays unresolved." autosize minRows={6} maxRows={14} maxLength={65536} value={input.definition} disabled={busy} onChange={e => change({ definition: e.currentTarget.value })} />
    <Group><Button onClick={analyze} loading={busy} disabled={!can('discovery.manage') || Object.values(input).some(v => !v.trim())}>Analyze mapping proposals</Button>{result && <Button variant="subtle" onClick={download}>Download mapping proposal</Button>}</Group></Stack></Paper>
    {result && <Paper withBorder p="md"><ViewProposalResult result={result} /></Paper>}
  </Stack>;
}
