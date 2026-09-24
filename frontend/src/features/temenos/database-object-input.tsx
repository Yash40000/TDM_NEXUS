'use client';

import { useState } from 'react';
import { ActionIcon, Alert, Button, Group, Loader, Modal, ScrollArea, Stack, Text, TextInput } from '@mantine/core';
import { IconSearch } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';

/** Shared, permission-checked metadata browser. Never guesses or normalizes identifier case. */
export function DatabaseObjectInput({ sourceId, schema, kind = 'schema', label, value, onChange, disabled = false }: {
  sourceId: number | null; schema?: string; kind?: 'schema' | 'table'; label: string;
  value: string; onChange: (value: string) => void; disabled?: boolean;
}) {
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const ready = !!sourceId && (kind === 'schema' || !!schema);
  const inventory = useQuery({
    queryKey: ['temenos-object-browser', sourceId, kind, kind === 'table' ? schema : null],
    queryFn: () => apiFetch<{ schema?: string; table?: string; current?: boolean; type?: string }[]>(
      `/api/datasources/${sourceId}/${kind === 'schema' ? 'schemas' : `tables?schema=${encodeURIComponent(schema || '')}`}`),
    enabled: opened && ready && !disabled,
    retry: false,
    staleTime: 0,
  });
  const names = new Map<string, { current?: boolean; type?: string }>();
  for (const row of inventory.data || []) {
    const name = kind === 'schema' ? row.schema : row.table;
    if (name) names.set(name, row);
  }
  const matches = [...names].filter(([name]) => name.toLocaleLowerCase().includes(search.toLocaleLowerCase()));
  return <>
    <TextInput label={label} value={value} disabled={disabled || !ready}
      placeholder={ready ? `Type an exact ${kind} or browse` : kind === 'schema' ? 'Choose a connection first' : 'Choose a schema first'}
      onChange={event => onChange(event.currentTarget.value)}
      rightSection={<ActionIcon variant="subtle" aria-label={`Browse ${label}`} disabled={disabled || !ready}
        onClick={() => { setSearch(''); setOpened(true); }}><IconSearch size={17} /></ActionIcon>} />
    <Modal opened={opened} onClose={() => setOpened(false)} title={`Choose existing ${kind}`} size="md">
      <Stack gap="sm">
        <Group wrap="nowrap"><TextInput data-autofocus aria-label={`Search ${kind}s`} placeholder={`Search ${kind}s`} value={search} onChange={e => setSearch(e.currentTarget.value)} style={{ flex: 1 }} />
          <Button variant="subtle" loading={inventory.isFetching} onClick={() => void inventory.refetch()}>Refresh</Button></Group>
        {inventory.isError ? <Alert color="red">Could not list {kind}s. Check connection access, then Refresh. No selection was changed.</Alert>
          : inventory.isFetching ? <Group><Loader size="sm" /><Text size="sm">Loading existing {kind}s…</Text></Group>
          : !matches.length ? <Alert color="yellow">{names.size ? 'No matching names.' : `No visible ${kind}s were returned. Verify database permissions. You may enter an exact name manually; inspection will validate access.`}</Alert>
          : <ScrollArea.Autosize mah={340}><Stack gap={4}>{matches.map(([name, row]) =>
            <Button key={name} variant={name === value ? 'light' : 'subtle'} justify="space-between" fullWidth
              onClick={() => { onChange(name); setOpened(false); }} rightSection={row.current ? <Text size="xs">Current</Text> : row.type ? <Text size="xs">{row.type}</Text> : undefined}>{name}</Button>)}</Stack></ScrollArea.Autosize>}
        <Text size="xs" c="dimmed">Only metadata is read. Names retain their exact database spelling.</Text>
      </Stack>
    </Modal>
  </>;
}
