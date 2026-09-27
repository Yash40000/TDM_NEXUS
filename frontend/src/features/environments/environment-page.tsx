'use client';
import { useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, Modal, MultiSelect, NumberInput, Stack, Table, Text, TextInput, Title } from '@mantine/core';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import { ArchitectureSearchChoice } from '@/features/entity-architecture/architecture-search-choice';
import { usePermissions } from '@/lib/use-permissions';
import '@/features/entity-architecture/entity-architecture.css';

export type ManagedEnvironment = { id: number; name: string; description: string; active: boolean; revision: number; maxEntitiesPerTask: number; maxReservationDays: number; defaultPolicyId: number | null; members: { username: string; role: string; actions: string[] }[]; connections: { applicationKey: string; dataSourceId: number; schemaName: string }[] };
const empty: ManagedEnvironment = { id: 0, name: '', description: '', active: true, revision: 0, maxEntitiesPerTask: 1000, maxReservationDays: 7, defaultPolicyId: null, members: [], connections: [] };
const actions = ['LOAD', 'DELETE', 'RESERVE', 'GENERATE', 'CLONE', 'EXTRACT'];

export function EnvironmentPage() {
  const { can } = usePermissions(); const client = useQueryClient();
  const [draft, setDraft] = useState<ManagedEnvironment | null>(null);
  const [search, setSearch] = useState('');
  const list = useQuery({ queryKey: ['managed-environments'], queryFn: () => apiFetch<ManagedEnvironment[]>('/api/environments') });
  const sources = useQuery({ queryKey: ['environment-sources'], queryFn: () => apiFetch<{ id: number; name: string; environment?: string }[]>('/api/datasources'), enabled: !!draft && can('datasource.read') });
  const policies = useQuery({ queryKey: ['environment-policies'], queryFn: () => apiFetch<{ id: number; name: string }[]>('/api/policies'), enabled: !!draft && can('policy.read') });
  const save = useMutation({ mutationFn: () => apiFetch(`/api/environments${draft?.id ? `/${draft.id}` : ''}`, { method: draft?.id ? 'PUT' : 'POST', body: JSON.stringify(draft) }), onSuccess: async () => { setDraft(null); await client.invalidateQueries({ queryKey: ['managed-environments'] }); } });
  function patch(value: Partial<ManagedEnvironment>) { setDraft(current => current ? { ...current, ...value } : current); }
  return <Stack p="md">
    <Group justify="space-between"><div><Title order={2}>Environments</Title><Text c="dimmed">Application destinations, team access and limits in one place.</Text></div><Button disabled={!can('admin.all')} onClick={() => { save.reset(); setDraft(structuredClone(empty)); }}>New environment</Button></Group>
    {list.error && <Alert color="red">{list.error.message}</Alert>}
    <TextInput aria-label="Search environments" placeholder="Search environments" value={search} onChange={e => setSearch(e.currentTarget.value)} />
    {list.isPending && <Text>Loading environments…</Text>}
    {!list.isPending && !list.data?.length && <Text c="dimmed">No environments are assigned to you. An administrator can create one and add its owners and testers.</Text>}
    <Table><Table.Thead><Table.Tr><Table.Th>Environment</Table.Th><Table.Th>Applications</Table.Th><Table.Th>Entity limit</Table.Th><Table.Th>Reservation limit</Table.Th><Table.Th /></Table.Tr></Table.Thead><Table.Tbody>{list.data?.filter(e => e.name.toLowerCase().includes(search.toLowerCase())).map(e => <Table.Tr key={e.id}><Table.Td><Text fw={600}>{e.name}</Text><Badge color={e.active ? 'teal' : 'gray'}>{e.active ? 'Active' : 'Disabled'}</Badge></Table.Td><Table.Td>{e.connections.length}</Table.Td><Table.Td>{e.maxEntitiesPerTask.toLocaleString()}</Table.Td><Table.Td>{e.maxReservationDays} days</Table.Td><Table.Td><Button variant="subtle" onClick={() => { save.reset(); setDraft(structuredClone(e)); }}>View / edit</Button></Table.Td></Table.Tr>)}</Table.Tbody></Table>
    <Modal opened={!!draft} onClose={() => setDraft(null)} title={draft?.id ? 'Environment settings' : 'New environment'} size="xl">
      {draft && <Stack>
        {save.error && <Alert color="red" withCloseButton onClose={() => save.reset()}>{save.error.message}</Alert>}
        <TextInput label="Name" value={draft.name} onChange={e => patch({ name: e.currentTarget.value })} required />
        <TextInput label="Description" value={draft.description || ''} onChange={e => patch({ description: e.currentTarget.value })} />
        <Group grow><NumberInput label="Maximum entities per task" min={1} max={500000} value={draft.maxEntitiesPerTask} onChange={v => patch({ maxEntitiesPerTask: Number(v) })} /><NumberInput label="Maximum reservation days" min={1} max={365} value={draft.maxReservationDays} onChange={v => patch({ maxReservationDays: Number(v) })} /></Group>
        <ArchitectureSearchChoice label="Default masking policy" value={draft.defaultPolicyId ? String(draft.defaultPolicyId) : ''} options={[{ value: '', label: 'No default policy' }, ...(policies.data || []).map(p => ({ value: String(p.id), label: p.name }))]} modalTitle="Choose a masking policy" searchPlaceholder="Search policies" onChange={v => patch({ defaultPolicyId: v ? Number(v) : null })} />
        <Checkbox label="Environment is active" checked={draft.active} onChange={e => patch({ active: e.currentTarget.checked })} />
        <Group justify="space-between"><Text fw={700}>Application connections</Text><Button size="xs" variant="light" onClick={() => patch({ connections: [...draft.connections, { applicationKey: '', dataSourceId: 0, schemaName: '' }] })}>Add application</Button></Group>
        {draft.connections.map((route, i) => <Stack key={i} p="sm" style={{ border: '1px solid var(--mantine-color-default-border)', borderRadius: 8 }}>
          <TextInput label="Application name / key" description="Use the same application name as Entity Architecture." value={route.applicationKey} onChange={e => { const value = e.currentTarget.value; patch({ connections: draft.connections.map((r, n) => n === i ? { ...r, applicationKey: value } : r) }); }} />
          <ArchitectureSearchChoice label="Target database" value={String(route.dataSourceId || '')} options={(sources.data || []).filter(s => s.environment !== 'PROD').map(s => ({ value: String(s.id), label: s.name }))} modalTitle="Choose application target" searchPlaceholder="Search databases" onChange={v => patch({ connections: draft.connections.map((r, n) => n === i ? { ...r, dataSourceId: Number(v) } : r) })} />
          <TextInput label="Target schema" value={route.schemaName} onChange={e => { const value = e.currentTarget.value; patch({ connections: draft.connections.map((r, n) => n === i ? { ...r, schemaName: value } : r) }); }} />
          <Button size="xs" color="red" variant="subtle" onClick={() => patch({ connections: draft.connections.filter((_, n) => n !== i) })}>Remove route</Button>
        </Stack>)}
        <Group justify="space-between"><Text fw={700}>Owners and testers</Text><Button size="xs" variant="light" onClick={() => patch({ members: [...draft.members, { username: '', role: 'TESTER', actions: [] }] })}>Add member</Button></Group>
        <Text size="sm" c="dimmed">Creating an environment adds you as an owner. Both global permissions and this environment&apos;s role must allow each action—even for administrators.</Text>
        {draft.members.map((member, i) => <Stack key={i} p="sm" style={{ border: '1px solid var(--mantine-color-default-border)', borderRadius: 8 }}>
          <TextInput label="Registered username" value={member.username} onChange={e => { const value = e.currentTarget.value; patch({ members: draft.members.map((m, n) => n === i ? { ...m, username: value } : m) }); }} />
          <Checkbox label="Environment owner" checked={member.role === 'OWNER'} onChange={e => { const role = e.currentTarget.checked ? 'OWNER' : 'TESTER'; patch({ members: draft.members.map((m, n) => n === i ? { ...m, role } : m) }); }} />
          {member.role === 'TESTER' && <MultiSelect label="Allowed actions" searchable data={actions} value={member.actions} onChange={value => patch({ members: draft.members.map((m, n) => n === i ? { ...m, actions: value } : m) })} />}
          <Button size="xs" color="red" variant="subtle" onClick={() => patch({ members: draft.members.filter((_, n) => n !== i) })}>Remove member</Button>
        </Stack>)}
        <Group justify="flex-end"><Button variant="default" onClick={() => setDraft(null)}>Cancel</Button><Button loading={save.isPending} disabled={!can('datascope.manage')} onClick={() => save.mutate()}>Save environment</Button></Group>
      </Stack>}
    </Modal>
  </Stack>;
}
