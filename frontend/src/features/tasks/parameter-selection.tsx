'use client';
import { useMemo, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, NumberInput, Stack, Text, TextInput } from '@mantine/core';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useDebouncedValue } from '@mantine/hooks';
import { apiFetch, apiPost } from '@/lib/api';
import { ArchitectureSearchChoice } from '@/features/entity-architecture/architecture-search-choice';
type Field = { memberId: number; column: string; label: string; reviewedNonPii: boolean };
type Condition = { memberId: number; column: string; operator: string; value: string };
export type IndexedSelection = { conditions: Condition[]; minimumMatchingRows: Record<number, number> };
export type ChosenSelection = { entityId: number; entityName: string; selection: IndexedSelection; matchedCount: number };
type Member = { id: number; logicalRole: string; tableName: string; dataSourceId: number; schemaName: string };
export function ParameterSelection({ initialEntityId, initialSelection, onUseSelection }: { initialEntityId?: number | null; initialSelection?: IndexedSelection; onUseSelection?: (value: ChosenSelection) => void }) {
  const client = useQueryClient(); const [entity, setEntity] = useState(initialEntityId ? String(initialEntityId) : ''); const [conditions, setConditions] = useState<Condition[]>(initialSelection?.conditions || []); const [minimum, setMinimum] = useState<Record<number, number>>(initialSelection?.minimumMatchingRows || {});
  const [member, setMember] = useState(''); const [column, setColumn] = useState(''); const [label, setLabel] = useState(''); const [reviewed, setReviewed] = useState(false);
  const [captureOpen, setCaptureOpen] = useState(false); const [policy, setPolicy] = useState(''); const [captureLimit, setCaptureLimit] = useState(100); const [confirmSource, setConfirmSource] = useState(false);
  const policies = useQuery({ queryKey: ['task-capture-policies'], queryFn: () => apiFetch<{ id: number; name: string }[]>('/api/policies'), enabled: captureOpen });
  const acquisitions = useQuery({ queryKey: ['parameter-acquisitions', entity], queryFn: () => apiFetch<{ id: string; status: string; captured_count: number; message?: string }[]>(`/api/business-entities/${entity}/parameter-index/acquisitions`), enabled: !!entity && captureOpen, refetchInterval: captureOpen ? 5000 : false });
  const capture = useMutation({ mutationFn: () => apiPost(`/api/business-entities/${entity}/parameter-index/acquisitions`, { policyId: Number(policy), limit: captureLimit, confirmSourceRead: confirmSource }), onSuccess: () => client.invalidateQueries({ queryKey: ['parameter-acquisitions', entity] }) });
  const entities = useQuery({ queryKey: ['task-entities'], queryFn: () => apiFetch<{ id: number; name: string }[]>('/api/business-entities') });
  const detail = useQuery({ queryKey: ['task-entity', entity], queryFn: () => apiFetch<{ members: Member[] }>(`/api/business-entities/${entity}`), enabled: !!entity });
  const index = useQuery({ queryKey: ['parameter-index', entity], queryFn: () => apiFetch<{ fields: Field[]; values: Record<string, string[]>; coverage: string }>(`/api/business-entities/${entity}/parameter-index`), enabled: !!entity, retry: false });
  const selectedMember = detail.data?.members.find(m => String(m.id) === member);
  const columns = useQuery({ queryKey: ['parameter-columns', member], queryFn: () => apiFetch<{ name: string; columnName?: string }[]>(`/api/datasources/${selectedMember?.dataSourceId}/tables/${encodeURIComponent(selectedMember?.tableName || '')}/columns?schema=${encodeURIComponent(selectedMember?.schemaName || '')}`), enabled: !!selectedMember });
  const criteria = useMemo(() => ({ conditions, minimumMatchingRows: minimum }), [conditions, minimum]);
  const [selection] = useDebouncedValue(criteria, 300);
  const count = useQuery({ queryKey: ['parameter-count', entity, selection], queryFn: () => apiPost<{ count: number; instanceIds: number[]; coverage: string }>(`/api/business-entities/${entity}/parameter-index/count`, selection), enabled: !!entity && !!index.data?.fields.length, retry: false });
  const refresh = useMutation({ mutationFn: () => apiPost<{ indexedValues: number; skippedCapsules: number }>(`/api/business-entities/${entity}/parameter-index/refresh`, {}), onSuccess: async () => { await client.invalidateQueries({ queryKey: ['parameter-index', entity] }); await client.invalidateQueries({ queryKey: ['parameter-count', entity] }); } });
  const configure = useMutation({ mutationFn: (fields: Field[]) => apiFetch(`/api/business-entities/${entity}/parameter-index`, { method: 'PUT', body: JSON.stringify(fields) }), onSuccess: async () => { setColumn(''); setLabel(''); setReviewed(false); setConditions([]); setMinimum({}); await client.invalidateQueries({ queryKey: ['parameter-index', entity] }); await client.invalidateQueries({ queryKey: ['parameter-count', entity] }); } });
  const error = entities.error || detail.error || index.error || columns.error || configure.error || refresh.error || count.error;
  return <Stack>
    <Text c="dimmed">Select business parameters from the index. Counts cover accessible, complete captured entities—not all records in production. Refreshing reads saved capsules only.</Text>
    <ArchitectureSearchChoice label="Entity architecture" value={entity} options={(entities.data || []).map(e => ({ value: String(e.id), label: e.name }))} modalTitle="Choose an entity" searchPlaceholder="Search entities" onChange={v => { setEntity(v || ''); setMember(''); setConditions([]); setMinimum({}); }} />
    {error && <Alert color="red">{error.message}</Alert>}
    {entity && <>
      <Group justify="space-between"><Text fw={700}>Business selection</Text><Button size="xs" variant="light" disabled={!index.data?.fields.length} onClick={() => { const f = index.data!.fields[0]; setConditions([...conditions, { memberId: f.memberId, column: f.column, operator: 'EQ', value: '' }]); }}>Add condition</Button></Group>
      {conditions.map((condition, i) => <Group key={i} align="end" grow>
        <ArchitectureSearchChoice label="Parameter" value={`${condition.memberId}:${condition.column}`} options={(index.data?.fields || []).map(f => ({ value: `${f.memberId}:${f.column}`, label: f.label }))} modalTitle="Choose indexed parameter" searchPlaceholder="Search parameters" onChange={v => { const f = index.data?.fields.find(f => `${f.memberId}:${f.column}` === v); if (f) { setConditions(conditions.map((c, n) => n === i ? { ...c, memberId: f.memberId, column: f.column, value: '' } : c)); setMinimum({}); } }} />
        <ArchitectureSearchChoice label="Value equals" value={condition.value} options={(index.data?.values[`${condition.memberId}:${condition.column}`] || []).map(v => ({ value: v, label: v || '(empty)' }))} modalTitle="Choose a value" searchPlaceholder="Search indexed values" onChange={v => { setConditions(conditions.map((c, n) => n === i ? { ...c, value: v || '' } : c)); }} />
        <NumberInput label="At least matching rows" min={1} max={500} value={minimum[condition.memberId] || 1} onChange={v => { setMinimum({ ...minimum, [condition.memberId]: Number(v) }); }} />
        <Button variant="subtle" color="red" onClick={() => { setConditions(conditions.filter((_, n) => i !== n)); setMinimum({}); }}>Remove</Button>
      </Group>)}
      <Group><Button loading={count.isFetching} disabled={!index.data?.fields.length} onClick={() => count.refetch()}>Count matching entities</Button><Button variant="default" loading={refresh.isPending} onClick={() => refresh.mutate()}>Refresh captured data index</Button></Group>
      {onUseSelection && <Button disabled={selection !== criteria || count.isFetching || !!count.error || !count.data?.count} onClick={() => onUseSelection({ entityId: Number(entity), entityName: entities.data?.find(e => String(e.id) === entity)?.name || 'Business data', selection: structuredClone(selection), matchedCount: count.data!.count })}>Use selection for extract task</Button>}
      {selection !== criteria || count.isFetching ? <Text c="dimmed">Updating indexed count…</Text> : count.data && <Alert color="teal"><Text fw={700}>{count.data.count.toLocaleString()} matching captured entities</Text><Text size="sm">{count.data.coverage}</Text><Text size="sm">Capsule IDs: {count.data.instanceIds.slice(0, 30).join(', ') || 'None'}</Text></Alert>}
      {refresh.data && <Text size="sm">Indexed {refresh.data.indexedValues} values; {refresh.data.skippedCapsules} capsules skipped.</Text>}
      <details><summary>Configure reviewed non-PII parameters</summary><Stack mt="md">
        <Alert color="yellow">Only chosen, reviewed non-PII columns may be stored here. Changing the selection clears the old index; refresh afterwards. Known PII and identifier fields are rejected by the server.</Alert>
        <Group>{index.data?.fields.map(f => <Badge key={`${f.memberId}:${f.column}`}>{f.label}</Badge>)}</Group>
        <ArchitectureSearchChoice label="Member table" value={member} options={(detail.data?.members || []).map(m => ({ value: String(m.id), label: `${m.logicalRole} · ${m.tableName}` }))} modalTitle="Choose member" searchPlaceholder="Search tables" onChange={v => { setMember(v || ''); setColumn(''); }} />
        <ArchitectureSearchChoice label="Column" value={column} options={(columns.data || []).map(c => ({ value: c.name || c.columnName || '', label: c.name || c.columnName || '' }))} modalTitle="Choose column" searchPlaceholder="Search columns" onChange={v => setColumn(v || '')} />
        <TextInput label="Business label" placeholder="Customer state" value={label} onChange={e => setLabel(e.currentTarget.value)} />
        <Checkbox label="I have reviewed this column and confirm it does not contain PII or business identifiers." checked={reviewed} onChange={e => setReviewed(e.currentTarget.checked)} />
        <Group><Button disabled={!member || !column || !label || !reviewed} loading={configure.isPending} onClick={() => configure.mutate([...(index.data?.fields || []), { memberId: Number(member), column, label, reviewedNonPii: true }])}>Add reviewed parameter</Button><Button color="red" variant="subtle" disabled={!entity} onClick={() => { if (window.confirm('Clear the selected parameters and their stored index values?')) configure.mutate([]); }}>Clear parameter index</Button></Group>
      </Stack></details>
      <details onToggle={e => setCaptureOpen(e.currentTarget.open)}><summary>Acquire more captured entities from the source</summary><Stack mt="md">
        <Alert color="yellow">This is a separate, explicit source read. TDM Nexus captures up to the chosen number of ordered root keys using the selected masking policy and the entity traversal, then updates the non-PII index. Source data is not changed. Existing capsules may receive a new version.</Alert>
        {(capture.error || acquisitions.error || policies.error) && <Alert color="red">{(capture.error || acquisitions.error || policies.error)?.message}</Alert>}
        <ArchitectureSearchChoice label="Capture masking policy" value={policy} options={(policies.data || []).map(p => ({ value: String(p.id), label: p.name }))} modalTitle="Choose capture policy" searchPlaceholder="Search policies" onChange={v => setPolicy(v || '')} />
        <NumberInput label="Maximum source entities" min={1} max={5000} value={captureLimit} onChange={v => setCaptureLimit(Number(v))} />
        <Checkbox label="I authorize this bounded source read and have reviewed the capture masking policy." checked={confirmSource} onChange={e => setConfirmSource(e.currentTarget.checked)} />
        <Button disabled={!confirmSource || !policy || !index.data?.fields.length} loading={capture.isPending} onClick={() => capture.mutate()}>Queue source capture</Button>
        {acquisitions.data?.map(a => <Text key={a.id} size="sm">{a.status} · {a.captured_count} captured {a.message ? `· ${a.message}` : ''}</Text>)}
      </Stack></details>
    </>}
  </Stack>;
}
