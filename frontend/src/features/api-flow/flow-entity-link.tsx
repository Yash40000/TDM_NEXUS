'use client';

import { useState } from 'react';
import Link from 'next/link';
import { Alert, Badge, Button, Group, Loader, Modal, Stack, Text, TextInput, UnstyledButton } from '@mantine/core';
import { IconExternalLink, IconSearch, IconTopologyComplex } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import type { EntityArchitectureSummary } from '@/features/entity-architecture/types';

type ArchitectureChoice = EntityArchitectureSummary & { description?: string | null };

export function FlowEntityLink({ value, onChange, readOnly }: {
  value?: number | null; onChange: (id: number | null) => void; readOnly: boolean;
}) {
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  // Reuse the permission-filtered architecture API. Never expose another user's
  // entity by resolving arbitrary IDs or bypassing the architecture service.
  const catalog = useQuery({
    queryKey: ['api-flows', 'entity-architecture-choices'],
    queryFn: () => apiFetch<ArchitectureChoice[]>('/api/entity-architectures'),
    enabled: opened || !!value, staleTime: 0
  });
  const rows = Array.isArray(catalog.data) ? catalog.data : [];
  const selected = rows.find(row => row.entityId === value);
  const query = search.trim().toLocaleLowerCase();
  const filtered = rows.filter(row => `${row.name} ${row.description || ''} ${row.domain || ''} ${row.entityId}`.toLocaleLowerCase().includes(query));
  const published = (row: ArchitectureChoice) => (row.publishedVersionNo ?? 0) > 0;
  return <section className="flow-field-section" aria-label="Linked Entity Architecture">
    <Group justify="space-between" gap="xs"><Text fw={650} size="sm">Entity Architecture</Text>{value && !readOnly ? <Button size="compact-xs" variant="subtle" color="red" onClick={() => onChange(null)}>Unlink architecture</Button> : null}</Group>
    <Text size="xs" c="dimmed" mt={4} mb="sm">Link a saved architecture for governed context and version checks. API steps still use their configured connection; linking alone does not extract or provision database rows.</Text>
    {value ? <Stack gap={5} mb="sm"><Text fw={650}>{selected?.name || `Linked architecture #${value}`}</Text>{selected ? <Group gap={6}><Badge size="xs" color={published(selected) ? 'teal' : 'orange'}>{published(selected) ? `Published v${selected.publishedVersionNo}` : 'Draft · publish before running'}</Badge><Text size="xs" c="dimmed">{selected.applicationCount ?? 0} applications · {selected.tableCount ?? 0} tables</Text></Group> : catalog.isPending ? <Text size="xs">Loading linked architecture…</Text> : catalog.isSuccess ? <Alert color="orange">This architecture is no longer in your accessible list. Check access or choose another architecture; the existing link has not been changed.</Alert> : null}</Stack> : null}
    {catalog.isError ? <Alert color="red">Could not load Entity Architectures. <Button variant="subtle" size="compact-xs" onClick={() => void catalog.refetch()}>Retry architecture list</Button></Alert> : null}
    <Group gap="xs"><Button variant="default" leftSection={<IconSearch size={15} />} disabled={readOnly} onClick={() => { setSearch(''); setOpened(true); }}>{value ? 'Change Entity Architecture' : 'Browse Entity Architectures'}</Button>{value ? <Button component={Link} href={`/entity-architecture?entityId=${value}`} target="_blank" rel="noopener noreferrer" size="xs" variant="subtle" rightSection={<IconExternalLink size={13} />}>Open architecture</Button> : null}</Group>
    {readOnly ? <Text size="xs" c="dimmed" mt={6}>Choose Edit draft to change the link on a published workflow.</Text> : null}
    <Modal opened={opened} onClose={() => setOpened(false)} title="Link an Entity Architecture" size="lg" centered>
      <Stack gap="sm"><TextInput data-autofocus label="Search saved architectures" placeholder="Search by name, domain or description" leftSection={<IconSearch size={16} />} value={search} onChange={event => setSearch(event.currentTarget.value)} />
        <Group justify="space-between"><Text size="xs" c="dimmed">Only architectures you can access are listed. Drafts can be linked now but must be published before the flow.</Text><Button size="compact-xs" variant="subtle" loading={catalog.isFetching} onClick={() => void catalog.refetch()}>Refresh list</Button></Group>
        {catalog.isPending ? <Group role="status"><Loader size="sm" /><Text size="sm">Loading saved architectures…</Text></Group> : catalog.isError ? <Alert color="red">Unable to load the list. Use Refresh list to retry.</Alert> : <div style={{ maxHeight: '50vh', overflowY: 'auto' }}><Stack gap="xs">{filtered.map(row => <UnstyledButton key={row.entityId} className={`api-flow-connection-choice ${row.entityId === value ? 'is-active' : ''}`} aria-label={`Link architecture ${row.name}`} aria-pressed={row.entityId === value} disabled={readOnly} onClick={() => { onChange(row.entityId); setOpened(false); }}><Group wrap="nowrap" gap="sm"><IconTopologyComplex size={22} /><div><Text fw={650}>{row.name}</Text>{row.description ? <Text size="xs" c="dimmed" lineClamp={2}>{row.description}</Text> : null}<Group gap={6} mt={6}><Badge size="xs" color={published(row) ? 'teal' : 'orange'}>{published(row) ? `Published v${row.publishedVersionNo}` : 'Draft'}</Badge><Text size="xs" c="dimmed">{row.domain ? `${row.domain} · ` : ''}{row.applicationCount ?? 0} applications · {row.tableCount ?? 0} tables</Text></Group></div></Group></UnstyledButton>)}{!filtered.length ? <Text size="sm" c="dimmed">{rows.length ? 'No architectures match your search.' : 'No saved Entity Architectures are available. Save an architecture first, or ask its owner to share access.'}</Text> : null}</Stack></div>}
        <Group justify="flex-end"><Button variant="default" onClick={() => setOpened(false)}>Cancel</Button></Group>
      </Stack>
    </Modal>
  </section>;
}
