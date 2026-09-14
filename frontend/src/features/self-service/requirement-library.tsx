'use client';

import { useMemo, useState } from 'react';
import { Badge, Button, Group, Paper, SegmentedControl, Stack, Text, TextInput } from '@mantine/core';
import { IconArrowRight, IconSearch } from '@tabler/icons-react';

import type { RequirementSummary } from './requirement-types';

export function requirementResumeStage(item: RequirementSummary): number {
  if (item.status === 'APPROVED') return 4;
  if (item.status === 'READY_FOR_REVIEW' || item.status === 'REJECTED') return 3;
  return 0;
}

export function RequirementLibrary({ items, loading, title = 'Recent requirement contracts', onOpen, compact = false }: {
  items: RequirementSummary[];
  loading: boolean;
  title?: string;
  onOpen: (id: number, stage: number) => void;
  compact?: boolean;
}) {
  const [search, setSearch] = useState('');
  const [filter, setFilter] = useState('all');
  const visible = useMemo(() => items.filter((item) => {
    const query = search.trim().toLowerCase();
    const text = `${item.title} ${item.id} ${item.createdBy || ''} ${item.source.provider || ''} ${item.source.externalId || ''}`.toLowerCase();
    return (!query || text.includes(query))
      && (filter === 'all' || (filter === 'approved' ? item.status === 'APPROVED' : ['NEEDS_INPUT', 'READY_FOR_REVIEW', 'FAILED', 'REJECTED'].includes(item.status)));
  }).sort((left, right) => Date.parse(right.updatedAt || right.createdAt || '') - Date.parse(left.updatedAt || left.createdAt || '')), [items, search, filter]);

  return <Paper className={compact ? 'forge-card reqx-recent' : 'forge-card reqx-library'} p="lg">
    <Group justify="space-between" align="flex-start">
      <div><Text fw={850}>{title}</Text><Text size="sm" c="dimmed">Resume a request, review its scope, or retrieve an approved result.</Text></div>
      <Badge variant="light">{items.length}</Badge>
    </Group>
    <TextInput mt="md" label="Find a requirement" placeholder="Search title, request ID, owner or source" leftSection={<IconSearch size={15} />} value={search} onChange={(event) => setSearch(event.currentTarget.value)} />
    {!compact ? <SegmentedControl mt="sm" value={filter} onChange={setFilter} data={[{ value: 'all', label: 'All' }, { value: 'attention', label: 'Needs attention' }, { value: 'approved', label: 'Approved' }]} /> : null}
    <Stack gap="xs" mt="md">
      {visible.map((item) => <Paper key={item.id} withBorder p="sm">
        <Group justify="space-between" wrap="wrap" align="flex-start">
          <Stack gap={4} style={{ flex: '1 1 180px', minWidth: 0 }}>
            <Button variant="subtle" p={0} h="auto" justify="flex-start" styles={{ label: { whiteSpace: 'normal', textAlign: 'left' } }} onClick={() => onOpen(item.id, requirementResumeStage(item))}>{item.title}</Button>
            <Text size="xs" c="dimmed">#{item.id} · Revision {item.activeRevisionNo || 1}{item.createdBy ? ` · ${item.createdBy}` : ''}</Text>
            <Text size="xs" c="dimmed">{nextStep(item)}</Text>
          </Stack>
          <Badge size="xs" color={item.status === 'APPROVED' ? 'teal' : item.status === 'FAILED' || item.status === 'REJECTED' ? 'red' : 'blue'} variant="light">{item.status.replaceAll('_', ' ')}</Badge>
        </Group>
        {!compact ? <Group justify="space-between" mt="sm"><Text size="xs" c="dimmed">{item.testCaseCount || 0} test cases{item.blockerCount ? ` · ${item.blockerCount} blockers` : ''}</Text><Button size="compact-xs" variant="light" rightSection={<IconArrowRight size={13} />} onClick={() => onOpen(item.id, requirementResumeStage(item))}>{item.status === 'APPROVED' ? 'Open runs & downloads' : item.status === 'READY_FOR_REVIEW' ? 'Review request' : 'Continue request'}</Button></Group> : null}
      </Paper>)}
      {loading ? <Text size="sm" c="dimmed">Loading requirements...</Text> : !visible.length ? <Text size="sm" c="dimmed" ta="center" py="xl">{items.length ? 'No requirements match your search.' : 'No requirements in this view yet.'}</Text> : null}
    </Stack>
  </Paper>;
}

function nextStep(item: RequirementSummary) {
  if (item.status === 'APPROVED') return 'Approved scope · Open to compile, track or download the case results.';
  if (item.status === 'READY_FOR_REVIEW') return 'Review the proposed data and output before an independent approval.';
  if (item.status === 'NEEDS_INPUT') return 'Answer the open questions to complete the data scope.';
  if (item.status === 'FAILED' || item.status === 'REJECTED') return 'Review the findings before creating another revision.';
  if (item.status === 'ANALYZING') return 'Analysis is in progress.';
  return 'Continue the saved requirement.';
}
