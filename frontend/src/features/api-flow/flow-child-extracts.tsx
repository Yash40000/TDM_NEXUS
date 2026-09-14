'use client';
import { Alert, Badge, Button, Group, Stack, Text } from '@mantine/core';
import { useState } from 'react';
import type { FlowRun } from './types';

/** Links come from backend child evidence, never model-authored URLs. */
export function FlowChildExtracts({ run }: { run: FlowRun }) {
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState('');
  if (!run.childRuns?.length) return null;
  const download = async (id: string, format: string) => {
    setError(null); setBusy(`${id}:${format}`);
    try {
      const response = await fetch(`/api/api-flows/runs/${encodeURIComponent(id)}/download?format=${format}`, { credentials: 'include' });
      if (!response.ok) throw new Error(`Download unavailable (${response.status}). Check the child run status and your access.`);
      const url = URL.createObjectURL(await response.blob());
      const link = document.createElement('a'); link.href = url; link.download = `extract-${id}.${format}`; link.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 3000);
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Unable to download extract'); }
    finally { setBusy(''); }
  };
  return <Stack gap="xs" aria-label="Child extracts">
    {error ? <Alert color="red" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
    {run.childRuns.map(child => <Group key={child.runId} justify="space-between" gap="xs">
      <div><Group gap={6}><Badge size="xs" color={child.result.status === 'COMPLETED' ? 'teal' : 'orange'}>{child.result.status}</Badge><Text size="sm">{child.result.completedRecords} / {child.requestedCount} records</Text></Group>
        <Text size="xs" c="dimmed">Entity #{child.result.entityId} · Run {child.runId.slice(0, 8)}</Text></div>
      <Group gap={4}><Button component="a" href={`/flow-studio?flowId=${encodeURIComponent(child.result.flowId)}&runId=${encodeURIComponent(child.runId)}`} size="compact-xs" variant="subtle">Open child flow</Button>
        {child.result.status === 'COMPLETED' ? ['xlsx', 'csv', 'json'].map(format => <Button key={format} size="compact-xs" variant="light" disabled={!!busy} loading={busy === `${child.runId}:${format}`} onClick={() => void download(child.runId, format)}>{format === 'xlsx' ? 'Excel' : format.toUpperCase()}</Button>) : null}</Group>
    </Group>)}
  </Stack>;
}
