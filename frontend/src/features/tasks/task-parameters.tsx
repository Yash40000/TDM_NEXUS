'use client';
import { Alert, Checkbox, NumberInput, Stack, Text, TextInput } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import { ArchitectureSearchChoice } from '@/features/entity-architecture/architecture-search-choice';
import type { ManagedEnvironment } from '@/features/environments/environment-page';
import { ParameterSelection, type IndexedSelection } from './parameter-selection';

export type TaskParameters = {
  count: number; ttlHours?: number; instanceId?: number; versionNo?: number;
  targetDataSourceId?: number; targetSchema?: string;
  businessKeys?: Record<string, unknown>[]; inputs?: Record<string, unknown>;
  selection?: IndexedSelection;
};
type Capsule = { id: number; currentVersion: number; status: string; businessKeyJson: string };
export const lifecycleEngines = ['CLONE', 'RELOAD', 'DELETE', 'INDEX_CLONE', 'INDEX_RELOAD'];

export function TaskParametersEditor({ engine, entityId, referenceId, environment, parameters, onChange, onEntityChange }: {
  engine: string; entityId: number | null; referenceId: string; environment?: ManagedEnvironment;
  parameters: TaskParameters; onChange: (value: TaskParameters) => void; onEntityChange: (id: number | null) => void;
}) {
  const lifecycle = lifecycleEngines.includes(engine);
  const indexed = engine.startsWith('INDEX_');
  const entities = useQuery({ queryKey: ['task-entities'], queryFn: () => apiFetch<{ id: number; name: string }[]>('/api/business-entities'), enabled: lifecycle || engine === 'RESERVE' });
  const capsules = useQuery({ queryKey: ['task-capsules', entityId], queryFn: () => apiFetch<Capsule[]>(`/api/business-entities/${entityId}/capsules`), enabled: lifecycle && !!entityId });
  const flow = useQuery({ queryKey: ['task-flow-inputs', referenceId], queryFn: () => apiFetch<{ definition: { inputs: Record<string, unknown> } }>(`/api/api-flows/${referenceId}`), enabled: engine === 'API_FLOW' && !!referenceId });
  const error = entities.error || capsules.error || flow.error;
  return <Stack>
    {error && <Alert color="red">{error.message}</Alert>}
    {indexed && <>
      <Alert>{engine === 'INDEX_EXTRACT' ? 'Extracts download complete saved masked entities as JSON. No source query or target write is performed.' : 'Use a preview to freeze matching captured versions. Clone allocates new keys; reload restores the captured footprint. Each capsule uses the existing governed lifecycle checks.'} Each preview/run evaluates the saved criteria against the index.</Alert>
      <details><summary>{parameters.selection ? 'Review or change business selection' : 'Choose business selection'}</summary><Stack mt="sm"><ParameterSelection initialEntityId={entityId} initialSelection={parameters.selection} onUseSelection={chosen => { onEntityChange(chosen.entityId); onChange({ ...parameters, selection: chosen.selection }); }} /></Stack></details>
      {parameters.selection && <Text size="sm">Entity #{entityId}: {parameters.selection.conditions.length} saved conditions. Change filters above and click Use selection to update the task.</Text>}
      <NumberInput label="Maximum captured entities" min={1} max={Math.min(environment?.maxEntitiesPerTask || 1000, 1000)} value={parameters.count} onChange={v => onChange({ ...parameters, count: Number(v) })} />
    </>}
    {(!indexed && lifecycle || engine === 'RESERVE') && <ArchitectureSearchChoice label="Business entity" value={entityId ? String(entityId) : ''} options={(entities.data || []).map(e => ({ value: String(e.id), label: e.name }))} modalTitle="Choose business entity" searchPlaceholder="Search entities" onChange={v => { onEntityChange(v ? Number(v) : null); onChange({ count: 1 }); }} />}
    {lifecycle && <>
      {!indexed && <ArchitectureSearchChoice label="Captured entity" value={parameters.instanceId ? String(parameters.instanceId) : ''} options={(capsules.data || []).filter(c => c.status === 'ACTIVE').map(c => ({ value: String(c.id), label: `Capsule ${c.id} · version ${c.currentVersion}` }))} modalTitle="Choose captured entity" searchPlaceholder="Search capsule ID" onChange={v => {
        const capsule = capsules.data?.find(c => String(c.id) === v);
        if (capsule) onChange({ ...parameters, instanceId: capsule.id, versionNo: engine === 'DELETE' ? undefined : capsule.currentVersion, businessKeys: engine === 'DELETE' ? [JSON.parse(capsule.businessKeyJson)] : undefined });
      }} />}
      {!indexed && engine !== 'DELETE' && <NumberInput label="Saved version" min={1} value={parameters.versionNo || 1} onChange={v => onChange({ ...parameters, versionNo: Number(v) })} />}
      <ArchitectureSearchChoice label="Destination" value={parameters.targetDataSourceId ? `${parameters.targetDataSourceId}:${parameters.targetSchema}` : ''} options={(environment?.connections || []).map(r => ({ value: `${r.dataSourceId}:${r.schemaName}`, label: `${r.applicationKey} · ${r.schemaName}` })).filter((r, i, all) => all.findIndex(v => v.value === r.value) === i)} modalTitle="Choose registered destination" searchPlaceholder="Search environment destinations" onChange={v => {
        const route = environment?.connections.find(r => `${r.dataSourceId}:${r.schemaName}` === v);
        if (route) onChange({ ...parameters, targetDataSourceId: route.dataSourceId, targetSchema: route.schemaName });
      }} />
      <Text size="sm" c="dimmed">Preview checks the target footprint first. Execution requires that exact, unexpired preview. This form routes all member tables to one registered destination.</Text>
    </>}
    {['DATASCOPE', 'API_FLOW', 'CLONE', 'RESERVE', 'ENTITY_TEMPLATE', 'PIPELINE'].includes(engine) && <NumberInput label={engine === 'PIPELINE' ? 'Maximum inserted rows across steps' : engine === 'CLONE' ? 'Copies to create' : engine === 'API_FLOW' ? 'Flow record count' : 'Maximum root entities'} min={1} max={engine === 'CLONE' ? 1000 : undefined} value={parameters.count} onChange={v => onChange({ ...parameters, count: Number(v) })} />}
    {engine === 'RESERVE' && <NumberInput label="Reservation hours" min={1} max={environment ? environment.maxReservationDays * 24 : undefined} value={parameters.ttlHours || 24} onChange={v => onChange({ ...parameters, ttlHours: Number(v) })} />}
    {['SYNTHETIC', 'ENTITY_PLAN'].includes(engine) && <Text size="sm" c="dimmed">The saved job or approved plan controls its volume. Its actual volume is checked against the environment quota.</Text>}
    {engine === 'API_FLOW' && Object.entries(flow.data?.definition.inputs || {}).map(([key, initial]) => {
      const value = parameters.inputs?.[key] ?? initial;
      const update = (next: unknown) => onChange({ ...parameters, inputs: { ...parameters.inputs, [key]: next } });
      return typeof initial === 'boolean' ? <Checkbox key={key} label={key} checked={Boolean(value)} onChange={e => update(e.currentTarget.checked)} />
        : typeof initial === 'number' ? <NumberInput key={key} label={key} value={Number(value)} onChange={v => update(Number(v))} />
        : typeof initial === 'string' || initial === null ? <TextInput key={key} label={key} value={String(value ?? '')} onChange={e => update(e.currentTarget.value)} />
        : <Text key={key} size="sm">{key}: uses the structured default in Flow settings.</Text>;
    })}
  </Stack>;
}
