'use client';
import { Alert, Button, Checkbox, Group, MultiSelect, Select, Stack, Text } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';

export type DiscoveryChoice = { enabled: boolean; sources: { dataSourceId: number; schema: string; tables: string[] }[] };
export function ScenarioDataDiscovery({ value, onChange, allowed }: { value: DiscoveryChoice; onChange: (v: DiscoveryChoice) => void; allowed: boolean }) {
  const databases = useQuery({ queryKey: ['scenario-discovery-sources'], queryFn: () => apiFetch<{ id: number; name: string; role?: string }[]>('/api/datasources'), enabled: value.enabled && allowed });
  return <Stack gap="xs">
    <Checkbox label="Discover architecture from database metadata" checked={value.enabled} disabled={!allowed} onChange={e => onChange({ enabled: e.currentTarget.checked, sources: [] })} />
    {value.enabled && <>
      <Text size="xs" c="dimmed">Read-only, selected scopes only. No business rows are sampled and no architecture is published. Metadata is included in the model request if you choose AI planning.</Text>
      {databases.error && <Alert color="red">Cannot load authorized data sources.</Alert>}
      {value.sources.map((scope, i) => <ScopePicker key={i} scope={scope} databases={(databases.data || []).filter(d => d.role !== 'TARGET')} change={s => onChange({ ...value, sources: value.sources.map((old, j) => i === j ? s : old) })} remove={() => onChange({ ...value, sources: value.sources.filter((_, j) => i !== j) })} />)}
      <Button variant="light" size="xs" disabled={value.sources.length >= 3} onClick={() => onChange({ ...value, sources: [...value.sources, { dataSourceId: 0, schema: '', tables: [] }] })}>Add database scope</Button>
    </>}
    {!allowed && <Text size="xs" c="dimmed">Database discovery requires datasource.read; JSON-only generation remains available.</Text>}
  </Stack>;
}
function ScopePicker({ scope, databases, change, remove }: { scope: DiscoveryChoice['sources'][number]; databases: { id: number; name: string }[]; change: (s: DiscoveryChoice['sources'][number]) => void; remove: () => void }) {
  const schemas = useQuery({ queryKey: ['scenario-schemas', scope.dataSourceId], queryFn: () => apiFetch<{ schema: string }[]>(`/api/datasources/${scope.dataSourceId}/schemas`), enabled: scope.dataSourceId > 0 });
  const tables = useQuery({ queryKey: ['scenario-tables', scope.dataSourceId, scope.schema], queryFn: () => apiFetch<{ table: string }[]>(`/api/datasources/${scope.dataSourceId}/tables?schema=${encodeURIComponent(scope.schema)}`), enabled: scope.dataSourceId > 0 && !!scope.schema });
  return <Stack gap={6} p="xs" style={{ border: '1px solid var(--mantine-color-default-border)', borderRadius: 6 }}>
    <Select label="Discovery database" searchable data={databases.map(d => ({ value: String(d.id), label: d.name }))} value={scope.dataSourceId ? String(scope.dataSourceId) : null} onChange={v => change({ dataSourceId: Number(v), schema: '', tables: [] })} />
    <Select label="Discovery schema" searchable disabled={!scope.dataSourceId} data={(schemas.data || []).map(s => s.schema)} value={scope.schema || null} onChange={v => change({ ...scope, schema: v || '', tables: [] })} />
    <MultiSelect label="Discovery tables (optional)" searchable disabled={!scope.schema} data={(tables.data || []).map(t => t.table)} value={scope.tables} onChange={v => change({ ...scope, tables: v })} description="Empty selects all tables in this schema; limit 6 tables total." />
    {(schemas.error || tables.error) && <Text c="red" size="xs">Metadata browsing failed; check scope and permissions.</Text>}
    <Group justify="flex-end"><Button variant="subtle" color="red" size="compact-xs" onClick={remove}>Remove scope</Button></Group>
  </Stack>;
}
