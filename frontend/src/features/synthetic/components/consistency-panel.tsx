'use client';

import { useEffect, useMemo, useState } from 'react';
import { Alert, Badge, Button, Group, Stack, Text } from '@mantine/core';
import { IconArrowsJoin, IconCheck, IconX } from '@tabler/icons-react';

import { apiPost } from '@/lib/api';
import type { SyntheticTable } from '../types';

export type ConsistencyFix = { generator: string; param1: string; param2: string };
export type ConsistencyFinding = { table: string; column: string; kind: string; message: string; fix: ConsistencyFix };

const KIND_LABEL: Record<string, string> = {
  NAME: 'Full name',
  EMAIL: 'Email',
  USERNAME: 'Username',
  LOCATION: 'City / state / postcode',
  ADDRESS: 'Full address',
  AGE: 'Age',
  CARD_LAST4: 'Card last four',
  CARD_BRAND: 'Card brand'
};

/** The table as the check endpoint expects it (a one-table plan). */
function checkPlan(table: SyntheticTable) {
  return {
    dataset: 'consistency-check',
    tables: [{
      name: table.name.trim() || 'table',
      rowCount: 1,
      columns: table.columns.filter((column) => column.name.trim()).map((column) => ({
        name: column.name.trim(),
        generator: column.generator || 'ALPHANUMERIC',
        param1: column.param1 || null,
        param2: column.param2 || null,
        primaryKey: Boolean(column.primaryKey),
        fkTable: column.fkTable || null,
        fkColumn: column.fkColumn || null
      }))
    }]
  };
}

function fixText(fix: ConsistencyFix) {
  if (fix.generator === 'TEMPLATE') return `TEMPLATE ${fix.param1}`;
  return [fix.generator, fix.param1, fix.param2].filter(Boolean).join(' · ');
}

/**
 * Fields of one row that describe the same person, address or card but are generated independently
 * (full name next to first/last name, a full address next to its parts, age next to date of birth).
 * Nothing is linked automatically: each suggestion is applied only when the user chooses it.
 */
export function ConsistencyPanel({ table, onApply }: {
  table: SyntheticTable;
  onApply: (fixes: Array<{ column: string; fix: ConsistencyFix }>) => void;
}) {
  const plan = useMemo(() => checkPlan(table), [table]);
  const key = JSON.stringify(plan);
  const [state, setState] = useState<{ key: string; findings: ConsistencyFinding[]; error: string | null }>({ key: '', findings: [], error: null });
  const [ignored, setIgnored] = useState<string[]>([]);

  useEffect(() => {
    let cancelled = false;
    const timer = window.setTimeout(() => {
      apiPost<{ findings?: ConsistencyFinding[] }>('/api/synthetic/consistency-check', JSON.parse(key))
        .then((result) => { if (!cancelled) setState({ key, findings: result.findings || [], error: null }); })
        .catch((failure: unknown) => { if (!cancelled) setState({ key, findings: [], error: failure instanceof Error ? failure.message : 'Check failed' }); });
    }, 500);
    return () => { cancelled = true; window.clearTimeout(timer); };
  }, [key]);

  const id = (finding: ConsistencyFinding) => `${finding.column.toLowerCase()}|${finding.kind}`;
  const visible = state.findings.filter((finding) => !ignored.includes(id(finding)));
  if (state.error || !visible.length) return null;

  return (
    <Alert color="yellow" variant="light" icon={<IconArrowsJoin size={18} />} p="sm"
      title={`${visible.length} field${visible.length === 1 ? '' : 's'} will not agree with the rest of the row`}>
      <Stack gap={6}>
        <Text size="xs" c="dimmed">
          These fields describe the same person, address or card but are generated on their own. Apply a suggestion to build them from the other fields; nothing changes until you do.
        </Text>
        <Stack gap={6} mah={190} style={{ overflowY: 'auto' }}>
        {visible.map((finding) => (
          <Group key={id(finding)} gap="xs" wrap="nowrap" align="flex-start" justify="space-between">
            <Stack gap={2} style={{ minWidth: 0, flex: 1 }}>
              <Group gap={6} wrap="wrap">
                <Badge size="sm" variant="light" color="yellow" tt="none" ff="monospace">{finding.column}</Badge>
                <Badge size="xs" variant="outline" color="gray">{KIND_LABEL[finding.kind] || finding.kind}</Badge>
              </Group>
              <Text size="xs">{finding.message}</Text>
              <Text size="xs" c="dimmed" ff="monospace" style={{ wordBreak: 'break-all' }}>Suggested: {fixText(finding.fix)}</Text>
            </Stack>
            <Group gap={4} wrap="nowrap">
              <Button size="compact-xs" leftSection={<IconCheck size={13} />} onClick={() => onApply([{ column: finding.column, fix: finding.fix }])}
                aria-label={`Apply suggestion for ${finding.column}`}>Apply</Button>
              <Button size="compact-xs" variant="subtle" color="gray" leftSection={<IconX size={13} />} onClick={() => setIgnored((current) => [...current, id(finding)])}
                aria-label={`Keep ${finding.column} as it is`}>Keep</Button>
            </Group>
          </Group>
        ))}
        </Stack>
        {visible.length > 1 ? (
          <Group justify="flex-end">
            <Button size="compact-xs" variant="light" onClick={() => onApply(visible.map((finding) => ({ column: finding.column, fix: finding.fix })))}>Apply all {visible.length}</Button>
          </Group>
        ) : null}
      </Stack>
    </Alert>
  );
}
