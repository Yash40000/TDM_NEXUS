'use client';

import { useMemo, useRef, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, Modal, NumberInput, Radio, Select, Stack, Table, Text, Textarea, TextInput } from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { IconAlertTriangle, IconCopy, IconHistory, IconTrash } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';

import { apiFetch, apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { DataSource } from '@/lib/types';
import { formatDate, parseBusinessKeyInput, technicalInputProps } from '../utils';

/** Result of a clone, reload or delete task (dry run or real). */
export type EntityTaskResult = {
  runId: number;
  taskType: 'CLONE' | 'RELOAD' | 'DELETE';
  status: string;
  dryRun: boolean;
  message: string;
  tables: Array<{
    table: string;
    role?: string | null;
    joinsOn?: string;
    skipped?: string;
    rowsFound?: number;
    rowsDeleted?: number;
    rowsInserted?: number;
    rowsPerCopy?: number;
    rowsToInsert?: number;
    versionRows?: number;
  }>;
  keyGroups: Array<{ group: string; origin: string; columns: string[]; distinctValues: number; nextValueFrom?: string | number | null }>;
  warnings: string[];
  /** Why a preview cannot be run (status BLOCKED). */
  blockers?: string[];
};

type EntityTaskRun = {
  id: number;
  instanceId?: number | null;
  taskType: string;
  status: string;
  dryRun: boolean;
  targetDataSourceId?: number | null;
  versionNo?: number | null;
  copies?: number | null;
  message?: string | null;
  requestedBy: string;
  startedAt: string;
  reconciledOutcome?: string | null;
  reconciledBy?: string | null;
  reconcileNote?: string | null;
};

type KeyMappingReport = {
  runId: number;
  mappings: Array<{ group: string; copy: number; oldValue: string; newValue: string }>;
};

export type EntityTask =
  | { kind: 'CLONE'; instanceId: number; label: string }
  | { kind: 'RELOAD'; instanceId: number; versionNo: number; label: string }
  | { kind: 'DELETE'; entityId: number; keyColumns: string[] };

/** Targets a task may write to: target-capable and not marked PROD. */
export function taskTargets(dataSources: DataSource[]) {
  return dataSources
    .filter((source) => ['TARGET', 'BOTH'].includes(String(source.role || '').toUpperCase()))
    .filter((source) => String(source.environment || '').toUpperCase() !== 'PROD')
    .map((source) => ({ value: String(source.id), label: source.environment ? `${source.name} · ${source.environment}` : source.name }));
}

const TITLES = {
  CLONE: 'Clone with new keys',
  RELOAD: 'Reload a stored version',
  DELETE: 'Delete entity data from a test environment'
};

/** Identity of a task: a preview of one task never enables another (other capsule, version or entity). */
function taskIdentity(task: EntityTask | null) {
  if (!task) return '';
  return task.kind === 'DELETE' ? `DELETE:${task.entityId}`
    : task.kind === 'RELOAD' ? `RELOAD:${task.instanceId}:${task.versionNo}` : `CLONE:${task.instanceId}`;
}

const STATUS_COLOR: Record<string, string> = {
  SUCCEEDED: 'green', COMMITTED: 'yellow', UNCERTAIN: 'orange', COMMITTING: 'orange', RECONCILED: 'gray', FAILED: 'red', BLOCKED: 'red'
};

/** Runs whose commit did not confirm: the target may or may not hold their changes. */
const UNRESOLVED = ['UNCERTAIN', 'COMMITTING'];

/**
 * One dialog for the three entity tasks. Every task is previewed first (a dry run that reads the
 * target and changes nothing); the run button is enabled only for the task and settings that were
 * previewed, and the run names that preview so the server checks it too.
 */
export function EntityTaskDialog({
  task,
  dataSources,
  entityId,
  onClose
}: {
  task: EntityTask | null;
  dataSources: DataSource[];
  entityId: number;
  onClose: () => void;
}) {
  const queryClient = useQueryClient();
  const [targetId, setTargetId] = useState('');
  const [schema, setSchema] = useState('');
  const [copies, setCopies] = useState<number>(1);
  const [allowTruncated, setAllowTruncated] = useState(false);
  const [keysText, setKeysText] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [preview, setPreview] = useState<{ settings: string; result: EntityTaskResult } | null>(null);
  const [finished, setDone] = useState<{ identity: string; result: EntityTaskResult } | null>(null);
  const targets = useMemo(() => taskTargets(dataSources), [dataSources]);

  const businessKeys = useMemo(() => {
    if (task?.kind !== 'DELETE') return [];
    return keysText.split('\n').map((line) => line.trim()).filter(Boolean).map((line) => parseBusinessKeyInput(line));
  }, [keysText, task]);
  const keyError = task?.kind === 'DELETE' && businessKeys.some((key) => key === null)
    ? `Write one key per line as ${task.keyColumns.map((column) => `${column}=value`).join(', ')}`
    : null;

  const identity = taskIdentity(task);
  const settings = JSON.stringify({ identity, targetId, schema, copies, allowTruncated, keysText });
  const previewCurrent = preview?.settings === settings;
  const blocked = previewCurrent && preview?.result.status === 'BLOCKED';

  // Responses that arrive after the dialog was closed (and perhaps reopened for another task) are ignored.
  const generation = useRef(0);
  const done = finished?.identity === identity ? finished.result : null;

  if (!task) return null;

  const close = () => {
    generation.current += 1;
    setPreview(null);
    setDone(null);
    setError(null);
    setBusy(false);
    onClose();
  };

  const request = (dryRun: boolean) => {
    const previewRunId = dryRun ? null : preview?.result.runId ?? null;
    const common = { targetDataSourceId: Number(targetId), targetSchema: schema.trim() || null, dryRun, previewRunId };
    switch (task.kind) {
      case 'CLONE':
        return apiPost<EntityTaskResult>(`/api/business-entities/capsules/${task.instanceId}/clone`,
          { ...common, copies, allowTruncated });
      case 'RELOAD':
        return apiPost<EntityTaskResult>(`/api/business-entities/capsules/${task.instanceId}/versions/${task.versionNo}/reload`, common);
      default:
        return apiPost<EntityTaskResult>(`/api/business-entities/${task.entityId}/footprint/delete`, { ...common, businessKeys });
    }
  };

  const run = async (dryRun: boolean) => {
    if (!targetId) { setError('Choose a target environment.'); return; }
    if (task.kind === 'DELETE' && (!businessKeys.length || keyError)) { setError(keyError || 'Enter at least one business key.'); return; }
    if (!dryRun && (!previewCurrent || blocked)) return;
    const mine = generation.current;
    const previewedSettings = settings;
    const previewedIdentity = identity;
    setBusy(true);
    setError(null);
    try {
      const result = await request(dryRun);
      if (mine !== generation.current) return;
      if (dryRun) {
        setPreview({ settings: previewedSettings, result });
      } else {
        setDone({ identity: previewedIdentity, result });
        notifications.show({ color: STATUS_COLOR[result.status] || 'green', title: TITLES[task.kind], message: result.message });
        await queryClient.invalidateQueries({ queryKey: keys.businessEntity.entityTasks(entityId) });
        if (task.kind !== 'DELETE') {
          await queryClient.invalidateQueries({ queryKey: keys.businessEntity.capsuleDetail(task.instanceId) });
        }
      }
    } catch (failure) {
      if (mine !== generation.current) return;
      setError(failure instanceof Error ? failure.message : 'The task failed.');
      // A used or refused preview cannot be run again: preview again.
      if (!dryRun) setPreview(null);
      await queryClient.invalidateQueries({ queryKey: keys.businessEntity.entityTasks(entityId) });
    } finally {
      if (mine === generation.current) setBusy(false);
    }
  };

  const shown = done || (previewCurrent ? preview?.result : null);
  const runLabel = task.kind === 'CLONE' ? `Clone ${copies} ${copies === 1 ? 'copy' : 'copies'}`
    : task.kind === 'RELOAD' ? `Reload v${task.versionNo}` : 'Delete these rows';

  return (
    <Modal opened onClose={close} size="xl" title={<Text fw={800}>{TITLES[task.kind]}</Text>}>
      <Stack gap="md">
        <Text size="sm" c="dimmed">
          {task.kind === 'CLONE' ? `Loads ${task.label} into the target as new entities. Every key (the business key, the keys that join its tables and each table's own primary key) gets a new value, the same new value in every table of a copy. Values keep their shape, e.g. CUST-00042 becomes CUST-00107.`
            : task.kind === 'RELOAD' ? `Deletes what ${task.label} has in the target today, children first, then loads the stored version. Other entities are not touched.`
              : 'Deletes the rows that belong to these business keys in the target, children first. Preview shows the row counts before anything is deleted.'}
        </Text>
        <Group grow align="flex-start">
          <Select label="Target environment" placeholder="Choose a target" data={targets} value={targetId || null} searchable
            onChange={(value) => setTargetId(value || '')} disabled={Boolean(done)}
            description="Targets marked PROD are not offered." />
          <TextInput {...technicalInputProps} label="Target schema" placeholder="Same as the entity's tables" value={schema}
            onChange={(event) => setSchema(event.currentTarget.value)} disabled={Boolean(done)} />
          {task.kind === 'CLONE' ? (
            <NumberInput label="Copies" min={1} max={1000} value={copies} allowDecimal={false} disabled={Boolean(done)}
              onChange={(value) => setCopies(Math.max(1, Math.min(1000, Number(value) || 1)))} />
          ) : null}
        </Group>
        {task.kind === 'CLONE' ? (
          <Checkbox label="Allow incomplete: clone even if a table was cut off at the capture limit" checked={allowTruncated}
            onChange={(event) => setAllowTruncated(event.currentTarget.checked)} disabled={Boolean(done)} />
        ) : null}
        {task.kind === 'DELETE' ? (
          <Textarea {...technicalInputProps} label="Business keys" autosize minRows={3} maxRows={10} disabled={Boolean(done)}
            placeholder={task.keyColumns.map((column) => `${column}=`).join(', ') + '   (one entity per line)'}
            value={keysText} error={keyError} onChange={(event) => setKeysText(event.currentTarget.value)} />
        ) : null}

        {error ? <Alert color="red" icon={<IconAlertTriangle size={16} />}>{error}</Alert> : null}
        {shown ? <TaskResultView result={shown} /> : null}
        {done && done.taskType === 'CLONE' ? <KeyMappingView runId={done.runId} /> : null}

        <Group justify="space-between">
          <Text size="xs" c="dimmed">{done ? `Run #${done.runId} recorded in the task history.` : blocked ? 'Fix the problems above, then preview again.' : previewCurrent ? `Preview #${preview?.result.runId} is current; it can be run once within 30 minutes.` : 'Preview first; it changes nothing.'}</Text>
          <Group gap="xs">
            <Button variant="default" onClick={close}>{done ? 'Close' : 'Cancel'}</Button>
            {!done ? <Button variant="light" loading={busy && !previewCurrent} onClick={() => void run(true)}>Preview</Button> : null}
            {!done ? (
              <Button color={task.kind === 'CLONE' ? 'blue' : 'red'} disabled={!previewCurrent || blocked || busy} loading={busy && previewCurrent}
                leftSection={task.kind === 'CLONE' ? <IconCopy size={15} /> : <IconTrash size={15} />} onClick={() => void run(false)}>
                {runLabel}
              </Button>
            ) : null}
          </Group>
        </Group>
      </Stack>
    </Modal>
  );
}

function TaskResultView({ result }: { result: EntityTaskResult }) {
  const clone = result.taskType === 'CLONE';
  const reload = result.taskType === 'RELOAD';
  return (
    <Stack gap="xs">
      <Alert color={result.status === 'BLOCKED' ? 'red' : result.dryRun ? 'blue' : STATUS_COLOR[result.status] || 'green'} variant="light">
        {result.message}
      </Alert>
      {result.blockers?.length ? (
        <Alert color="red" icon={<IconAlertTriangle size={16} />} title="This task cannot run">
          <Stack gap={4}>
            {result.blockers.map((blocker) => <Text key={blocker} size="sm">{blocker}</Text>)}
          </Stack>
        </Alert>
      ) : null}
      <Table striped withTableBorder fz="sm">
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Table</Table.Th>
            <Table.Th>Joins on</Table.Th>
            {clone ? <Table.Th ta="right">Rows per copy</Table.Th> : <Table.Th ta="right">Rows in target</Table.Th>}
            {reload ? <Table.Th ta="right">Rows in version</Table.Th> : null}
            {clone ? <Table.Th ta="right">{result.dryRun ? 'Rows to insert' : 'Inserted'}</Table.Th> : null}
            {!clone && !result.dryRun ? <Table.Th ta="right">Deleted</Table.Th> : null}
            {reload && !result.dryRun ? <Table.Th ta="right">Inserted</Table.Th> : null}
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {result.tables.map((line) => (
            <Table.Tr key={line.table}>
              <Table.Td>
                <Text size="sm" fw={600}>{line.table}</Text>
                {line.skipped ? <Text size="xs" c="orange">Left out: {line.skipped}</Text> : null}
              </Table.Td>
              <Table.Td><Text size="xs" ff="monospace">{line.joinsOn || 'business key'}</Text></Table.Td>
              <Table.Td ta="right">{clone ? line.rowsPerCopy ?? 0 : line.rowsFound ?? 0}</Table.Td>
              {reload ? <Table.Td ta="right">{line.versionRows ?? 0}</Table.Td> : null}
              {clone ? <Table.Td ta="right">{result.dryRun ? line.rowsToInsert ?? 0 : line.rowsInserted ?? 0}</Table.Td> : null}
              {!clone && !result.dryRun ? <Table.Td ta="right">{line.rowsDeleted ?? 0}</Table.Td> : null}
              {reload && !result.dryRun ? <Table.Td ta="right">{line.rowsInserted ?? 0}</Table.Td> : null}
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
      {result.keyGroups.length ? (
        <div>
          <Text size="sm" fw={700} mb={4}>Keys that get new values</Text>
          <Table withTableBorder fz="sm">
            <Table.Thead>
              <Table.Tr>
                <Table.Th>Key group</Table.Th>
                <Table.Th>Columns</Table.Th>
                <Table.Th ta="right">Values per copy</Table.Th>
                {result.dryRun ? <Table.Th>First new value</Table.Th> : null}
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              {result.keyGroups.map((group) => (
                <Table.Tr key={group.group}>
                  <Table.Td><Text size="sm" fw={600}>{group.group}</Text><Text size="xs" c="dimmed">{group.origin}</Text></Table.Td>
                  <Table.Td><Text size="xs" ff="monospace">{group.columns.join(', ')}</Text></Table.Td>
                  <Table.Td ta="right">{group.distinctValues}</Table.Td>
                  {result.dryRun ? <Table.Td><Text size="xs" ff="monospace">{String(group.nextValueFrom ?? '-')}</Text></Table.Td> : null}
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </div>
      ) : null}
      {result.warnings.map((warning) => <Text key={warning} size="xs" c="orange">{warning}</Text>)}
    </Stack>
  );
}

/** The ID-replacement report of a clone run: old key → new key per copy. */
export function KeyMappingView({ runId }: { runId: number }) {
  const report = useQuery({
    queryKey: keys.businessEntity.keyMappings(runId),
    queryFn: () => apiFetch<KeyMappingReport>(`/api/business-entities/entity-tasks/${runId}/key-mappings`)
  });
  const [group, setGroup] = useState<string | null>(null);
  const groups = useMemo(() => Array.from(new Set((report.data?.mappings || []).map((m) => m.group))), [report.data]);
  const active = group || groups[0] || null;
  const rows = (report.data?.mappings || []).filter((m) => m.group === active);
  if (report.isPending) return <Text size="sm" c="dimmed">Loading the key report…</Text>;
  if (report.isError) return <Text size="sm" c="red">Could not load the key report.</Text>;
  if (!groups.length) return <Text size="sm" c="dimmed">No keys were replaced in this run.</Text>;
  return (
    <Stack gap={6}>
      <Group justify="space-between">
        <Text size="sm" fw={700}>ID replacement report</Text>
        <Select size="xs" data={groups} value={active} onChange={setGroup} w={260} aria-label="Key group" />
      </Group>
      <div style={{ maxHeight: 260, overflow: 'auto' }}>
        <Table striped withTableBorder fz="sm">
          <Table.Thead>
            <Table.Tr><Table.Th>Copy</Table.Th><Table.Th>Old value</Table.Th><Table.Th>New value</Table.Th></Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {rows.slice(0, 500).map((m, index) => (
              <Table.Tr key={`${m.copy}-${m.oldValue}-${index}`}>
                <Table.Td>{m.copy}</Table.Td>
                <Table.Td><Text size="xs" ff="monospace">{m.oldValue}</Text></Table.Td>
                <Table.Td><Text size="xs" ff="monospace">{m.newValue}</Text></Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      </div>
      {rows.length > 500 ? <Text size="xs" c="dimmed">Showing 500 of {rows.length} rows.</Text> : null}
    </Stack>
  );
}

/** Entity-level tasks: delete by business key, and the history of clone / reload / delete runs. */
export function EntityTasksPanel({
  entityId,
  keyColumns,
  dataSources,
  canManage
}: {
  entityId: number;
  keyColumns: string[];
  dataSources: DataSource[];
  canManage: boolean;
}) {
  const [task, setTask] = useState<EntityTask | null>(null);
  const [reportRun, setReportRun] = useState<number | null>(null);
  const [reconcileRun, setReconcileRun] = useState<EntityTaskRun | null>(null);
  const history = useQuery({
    queryKey: keys.businessEntity.entityTasks(entityId),
    queryFn: () => apiFetch<EntityTaskRun[]>(`/api/business-entities/${entityId}/entity-tasks`)
  });
  const names = useMemo(() => new Map(dataSources.map((source) => [source.id, source.name])), [dataSources]);
  const runs = (history.data || []).filter((run) => !run.dryRun).slice(0, 15);

  return (
    <div>
      <Group justify="space-between" mb={6}>
        <div>
          <Text fw={650} size="sm">Test environment tasks</Text>
          <Text size="xs" c="dimmed">Clone a capsule with new keys or reload one of its versions from the capsule below; delete an entity&apos;s rows here.</Text>
        </div>
        {canManage ? (
          <Button size="xs" variant="light" color="red" leftSection={<IconTrash size={14} />}
            onClick={() => setTask({ kind: 'DELETE', entityId, keyColumns })}>
            Delete entity data…
          </Button>
        ) : null}
      </Group>
      {runs.length ? runs.map((run) => (
        <div className="be-line-row" key={run.id}>
          <span className="be-dot" style={{ background: run.status === 'SUCCEEDED' ? '#16a34a' : run.status === 'FAILED' ? '#dc2626'
            : [...UNRESOLVED, 'COMMITTED'].includes(run.status) ? '#ea580c' : '#94a3b8' }} aria-hidden />
          <div className="be-line-body">
            <Group gap={6} wrap="nowrap">
              <Text size="sm" fw={600}>
                {run.taskType === 'CLONE' ? `Clone × ${run.copies ?? 1}` : run.taskType === 'RELOAD' ? `Reload v${run.versionNo}` : 'Delete'}
              </Text>
              <Badge size="xs" variant="light" color={STATUS_COLOR[run.status] || 'gray'}
                title={run.status === 'COMMITTING' ? 'The worker may still commit. Reconciliation is disabled until worker termination is verified by an operator.'
                  : run.status === 'UNCERTAIN' ? 'The commit did not confirm: the target may or may not hold these changes. Check it, then reconcile.' : undefined}>
                {run.status}
              </Badge>
              {run.reconciledOutcome ? (
                <Badge size="xs" variant="outline" color="gray" title={run.reconcileNote || undefined}>
                  {run.reconciledOutcome === 'COMMITTED' ? 'checked: committed' : 'checked: not committed'}{run.reconciledBy ? ` · ${run.reconciledBy}` : ''}
                </Badge>
              ) : null}
              {run.targetDataSourceId ? <Badge size="xs" variant="outline" color="gray">{names.get(run.targetDataSourceId) || `target #${run.targetDataSourceId}`}</Badge> : null}
            </Group>
            <Text size="xs" c="dimmed" lineClamp={2}>
              #{run.id} · {run.requestedBy} · {formatDate(run.startedAt)}{run.message ? ` · ${run.message}` : ''}
            </Text>
          </div>
          {canManage && run.status === 'UNCERTAIN' ? (
            <Button size="compact-xs" variant="light" color="orange" onClick={() => setReconcileRun(run)}>Reconcile…</Button>
          ) : null}
          {run.taskType === 'CLONE' && ['SUCCEEDED', 'COMMITTED', 'RECONCILED', ...UNRESOLVED].includes(run.status) ? (
            <Button size="compact-xs" variant="subtle" leftSection={<IconHistory size={13} />} onClick={() => setReportRun(run.id)}>
              Key report
            </Button>
          ) : null}
        </div>
      )) : (
        <Text size="sm" c="dimmed">{history.isPending ? 'Loading task history…' : 'No clone, reload or delete has run for this entity yet.'}</Text>
      )}
      <EntityTaskDialog task={task} dataSources={dataSources} entityId={entityId} onClose={() => setTask(null)} />
      <Modal opened={reportRun !== null} onClose={() => setReportRun(null)} size="lg" title={<Text fw={800}>Run #{reportRun}</Text>}>
        {reportRun !== null ? <KeyMappingView runId={reportRun} /> : null}
      </Modal>
      {reconcileRun ? <ReconcileDialog run={reconcileRun} entityId={entityId} onClose={() => setReconcileRun(null)} /> : null}
    </div>
  );
}

/**
 * Record what an UNCERTAIN run actually did. Until then, further clone, reload or delete runs on the
 * entity in that target are blocked, because another run could duplicate or undo its changes.
 */
function ReconcileDialog({ run, entityId, onClose }: { run: EntityTaskRun; entityId: number; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [outcome, setOutcome] = useState<string>('');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      await apiPost(`/api/business-entities/entity-tasks/${run.id}/reconcile`, { outcome, note });
      await queryClient.invalidateQueries({ queryKey: keys.businessEntity.entityTasks(entityId) });
      notifications.show({ color: 'green', title: `Run #${run.id}`, message: 'Outcome recorded.' });
      onClose();
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Could not record the outcome.');
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal opened onClose={onClose} size="lg" title={<Text fw={800}>Reconcile run #{run.id}</Text>}>
      <Stack gap="md">
        <Text size="sm">{run.message}</Text>
        <Text size="sm" c="dimmed">
          Check the target first (for a clone, look for the new keys in the key report). Other runs on this entity in that
          target stay blocked until the outcome is recorded.
        </Text>
        <Radio.Group label="What does the target hold?" value={outcome} onChange={setOutcome}>
          <Stack gap={6} mt={6}>
            <Radio value="COMMITTED" label="The run's changes are in the target" />
            <Radio value="NOT_COMMITTED" label="The target does not have the run's changes" />
          </Stack>
        </Radio.Group>
        <Textarea label="How was it checked?" autosize minRows={2} value={note} onChange={(event) => setNote(event.currentTarget.value)}
          placeholder="e.g. customers 1210-1212 and their accounts are present" />
        {error ? <Alert color="red" icon={<IconAlertTriangle size={16} />}>{error}</Alert> : null}
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>Cancel</Button>
          <Button color="orange" loading={busy} disabled={!outcome || !note.trim()} onClick={() => void submit()}>Record outcome</Button>
        </Group>
      </Stack>
    </Modal>
  );
}
