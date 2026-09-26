'use client';

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Badge, Button, Group, Loader, ScrollArea, SegmentedControl, Stack, Text, TextInput } from '@mantine/core';
import { IconDownload, IconInfoCircle, IconRefresh, IconSearch } from '@tabler/icons-react';

import { apiFetch } from '@/lib/api';
import type { SyntheticJob, SyntheticLogEvent, SyntheticRunLog } from '../types';
import { downloadTextFile, formatRows, formatTime, isJobDone, jobTone } from '../utils';

type Level = 'INFO' | 'SUCCESS' | 'WARN' | 'ERROR';

type LogRow = {
  key: string;
  time?: string | null;
  level: Level;
  kind: 'RUN' | 'PHASE' | 'TRANSACTION' | 'TARGET';
  title: string;
  table?: string;
  target?: string;
  detail?: string;
  reference?: string | null;
};

type TableTotals = {
  key: string;
  target?: string;
  table: string;
  committed: number;
  commits: number;
  rejected: number;
  rolledBack: number;
  written: number;
  loader?: string;
  outcome: 'COMMITTED' | 'ROLLED_BACK' | 'FAILED' | 'IN_PROGRESS';
};

const MAX_RENDERED = 2000;
const MAX_PAGES_PER_PULL = 40;

/** Transaction log of one synthetic run, read from the persisted run diagnostics. */
export function RunLogPanel({ job, canExport }: { job?: SyntheticJob | null; canExport: boolean }) {
  const running = Boolean(job && !isJobDone(job.status));
  const log = useRunLog(job?.id, running);
  const [level, setLevel] = useState<'ALL' | 'PROBLEMS'>('ALL');
  const [kind, setKind] = useState<'ALL' | 'TRANSACTION' | 'TARGET' | 'PHASE'>('ALL');
  const [search, setSearch] = useState('');

  const rows = useMemo(() => log.events.map(toRow), [log.events]);
  const fallback = useMemo(() => (job && !log.loading && !rows.length ? buildFallbackLog(job) : []), [job, log.loading, rows.length]);
  const tables = useMemo(() => tableTotals(log.events), [log.events]);
  const totals = useMemo(() => tables.reduce((sum, t) => ({
    committed: sum.committed + t.committed,
    commits: sum.commits + t.commits,
    rejected: sum.rejected + t.rejected,
    rolledBack: sum.rolledBack + t.rolledBack
  }), { committed: 0, commits: 0, rejected: 0, rolledBack: 0 }), [tables]);

  const source = rows.length ? rows : fallback;
  const visible = useMemo(() => {
    const query = search.trim().toLowerCase();
    return source.filter((row) => (level === 'ALL' || row.level === 'WARN' || row.level === 'ERROR')
      && (kind === 'ALL' || row.kind === kind || (kind === 'PHASE' && row.kind === 'RUN'))
      && (!query || [row.title, row.table, row.target, row.detail, row.reference].filter(Boolean).join(' ').toLowerCase().includes(query)));
  }, [kind, level, search, source]);
  const rendered = visible.length > MAX_RENDERED ? visible.slice(visible.length - MAX_RENDERED) : visible;

  if (!job) return <Text c="dimmed">Select a run to inspect its log.</Text>;

  const logText = () => [
    `# ${job.dataset || 'synthetic'} run ${job.id} (${job.receiver || 'DB'} / ${job.executionMode || 'SINGLE'}) — ${job.status || 'UNKNOWN'}`,
    `# Started ${job.startedAt || '-'}; finished ${job.finishedAt || '-'}`,
    ...(tables.length ? ['# Table\tcommitted\tcommits\trejected\trolled back\toutcome',
      ...tables.map((t) => `# ${t.target ? t.target + ' / ' : ''}${t.table}\t${t.committed}\t${t.commits}\t${t.rejected}\t${t.rolledBack}\t${t.outcome}`)] : []),
    ...source.map((row) => [row.time || '-', `[${row.level}]`, row.title, row.table ? `table=${row.table}` : '', row.target ? `target=${row.target}` : '',
      row.detail || '', row.reference ? `ref=${row.reference}` : ''].filter(Boolean).join(' '))
  ].join('\n');

  return (
    <Stack gap="md" className="syn-run-log-workspace">
      <Group justify="space-between" align="flex-start">
        <div>
          <Group gap="xs">
            <Text fw={900} size="lg">{job.dataset || 'Synthetic run'}</Text>
            <Badge color={jobTone(job.status)} variant="light">{job.status || 'UNKNOWN'}</Badge>
            {running ? <Badge variant="dot" color="blue">Live</Badge> : null}
          </Group>
          <Text size="sm" c="dimmed">
            Transaction log for run {job.id}: phases, target connections, every commit and rollback with the rows it
            covered, and target preparation. Object names and counts only — no SQL or data values.
          </Text>
        </div>
        <Group gap="xs">
          <Button variant="default" leftSection={<IconRefresh size={16} />} loading={log.loading} onClick={log.reload}>Reload</Button>
          {canExport ? (
            <Button variant="light" leftSection={<IconDownload size={16} />} disabled={!source.length}
              onClick={() => downloadTextFile(`${job.dataset || 'synthetic'}-${job.id}-transaction.log`, logText())}>
              Download log
            </Button>
          ) : null}
        </Group>
      </Group>

      <div className="syn-run-log-summary" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))' }}>
        <LogMetric label="Started" value={formatTime(job.startedAt)} />
        <LogMetric label="Finished" value={formatTime(job.finishedAt) || (running ? 'Running' : '')} />
        <LogMetric label="Rows" value={`${formatRows(job.rowsDone)} / ${formatRows(job.rowsTotal || job.plannedRows)}`} />
        <LogMetric label="Rows committed" value={tables.length ? formatRows(totals.committed) : '-'} />
        <LogMetric label="Commits" value={tables.length ? formatRows(totals.commits) : '-'} />
        <LogMetric label="Rejected rows" value={tables.length ? formatRows(totals.rejected) : '-'} tone={totals.rejected ? 'warn' : undefined} />
        <LogMetric label="Rolled back" value={tables.length ? formatRows(totals.rolledBack) : '-'} tone={totals.rolledBack ? 'error' : undefined} />
      </div>

      {log.error ? <Alert color="red" title="Transaction log unavailable">{log.error}</Alert> : null}
      {!log.loading && !rows.length && !log.error ? (
        <Alert color="gray" icon={<IconInfoCircle size={16} />}>
          {String(job.receiver || 'DB').toUpperCase() === 'DB'
            ? 'No transaction events were recorded for this run (it ran before transaction logging was enabled, or its events are past the 45-day retention). Showing the persisted run summary instead.'
            : 'No events recorded for this run yet. Showing the persisted run summary.'}
        </Alert>
      ) : null}
      {log.suppressed > 0 ? (
        <Alert color="yellow">{formatRows(log.suppressed)} routine events were not stored because this run reached the 20,000-event limit. Warnings, errors, rollbacks and phase changes are always kept.</Alert>
      ) : null}

      {tables.length ? (
        <div className="forge-grid-panel">
          <table className="forge-table">
            <thead>
              <tr>
                <th>Target table</th>
                <th style={{ textAlign: 'right' }}>Rows committed</th>
                <th style={{ textAlign: 'right' }}>Commits</th>
                <th style={{ textAlign: 'right' }}>Rejected</th>
                <th style={{ textAlign: 'right' }}>Rolled back</th>
                <th>Outcome</th>
              </tr>
            </thead>
            <tbody>
              {tables.map((t) => (
                <tr key={t.key}>
                  <td>
                    <Text size="sm" fw={750}>{t.table}</Text>
                    <Text size="xs" c="dimmed">{[t.target, t.loader ? `loader ${t.loader}` : null].filter(Boolean).join(' · ')}</Text>
                  </td>
                  <td style={{ textAlign: 'right' }}>{formatRows(t.committed)}</td>
                  <td style={{ textAlign: 'right' }}>{formatRows(t.commits)}</td>
                  <td style={{ textAlign: 'right' }}>{t.rejected ? <Text span c="yellow" fw={700}>{formatRows(t.rejected)}</Text> : '0'}</td>
                  <td style={{ textAlign: 'right' }}>{t.rolledBack ? <Text span c="red" fw={700}>{formatRows(t.rolledBack)}</Text> : '0'}</td>
                  <td><Badge size="sm" variant="light" color={outcomeTone(t.outcome)}>{t.outcome.replace('_', ' ')}</Badge></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : null}

      <Group gap="sm" align="flex-end" wrap="wrap">
        <SegmentedControl size="xs" value={level} onChange={(value) => setLevel(value as typeof level)}
          data={[{ value: 'ALL', label: 'All levels' }, { value: 'PROBLEMS', label: 'Warnings & errors' }]} />
        <SegmentedControl size="xs" value={kind} onChange={(value) => setKind(value as typeof kind)}
          data={[{ value: 'ALL', label: 'All events' }, { value: 'TRANSACTION', label: 'Commits & rollbacks' }, { value: 'TARGET', label: 'Target' }, { value: 'PHASE', label: 'Phases' }]} />
        <TextInput size="xs" leftSection={<IconSearch size={14} />} placeholder="Search table, event or reference" aria-label="Search the run log"
          value={search} onChange={(event) => setSearch(event.currentTarget.value)} style={{ flex: 1, minWidth: 200 }} />
        <Text size="xs" c="dimmed">
          {log.loading && !source.length ? <Loader size="xs" /> : `${formatRows(visible.length)} of ${formatRows(source.length)} events`}
          {log.truncated ? ' · more events exist; reload to continue' : ''}
        </Text>
      </Group>

      <div className="forge-grid-panel syn-run-log-table-wrap">
        <ScrollArea h="calc(100vh - 470px)" mih={260}>
          <table className="forge-table syn-run-log-table">
            <thead>
              <tr>
                <th>Time</th>
                <th>Level</th>
                <th>Event</th>
                <th>Table</th>
                <th>Detail</th>
              </tr>
            </thead>
            <tbody>
              {visible.length > MAX_RENDERED ? (
                <tr><td colSpan={5}><Text size="xs" c="dimmed">Showing the latest {formatRows(MAX_RENDERED)} matching events. Download the log for all of them.</Text></td></tr>
              ) : null}
              {rendered.map((row) => (
                <tr key={row.key}>
                  <td>{formatTime(row.time)}</td>
                  <td><Badge size="xs" color={logTone(row.level)} variant="light">{row.level}</Badge></td>
                  <td><Text size="sm" fw={750}>{row.title}</Text></td>
                  <td><Text size="sm">{row.table || '-'}</Text>{row.target ? <Text size="xs" c="dimmed">{row.target}</Text> : null}</td>
                  <td>
                    <Text size="sm" c={row.level === 'ERROR' ? 'red' : 'dimmed'}>{row.detail || '-'}</Text>
                    {row.reference ? <Text size="xs" c="dimmed" ff="monospace">ref {row.reference}</Text> : null}
                  </td>
                </tr>
              ))}
              {!rendered.length ? (
                <tr><td colSpan={5}><Text c="dimmed" size="sm">{log.loading ? 'Loading the transaction log…' : 'No events match these filters.'}</Text></td></tr>
              ) : null}
            </tbody>
          </table>
        </ScrollArea>
      </div>
    </Stack>
  );
}

function LogMetric({ label, value, tone }: { label: string; value: string; tone?: 'warn' | 'error' }) {
  return (
    <div>
      <span>{label}</span>
      <b style={tone ? { color: tone === 'error' ? 'var(--mantine-color-red-5)' : 'var(--mantine-color-yellow-5)' } : undefined}>{value || '-'}</b>
    </div>
  );
}

type LogState = {
  key: string;
  events: SyntheticLogEvent[];
  loading: boolean;
  error: string | null;
  suppressed: number;
  truncated: boolean;
};

/** Loads every stored event once, then follows new ones every 2 s while the run is active. */
function useRunLog(jobId: string | undefined, running: boolean) {
  const [generation, setGeneration] = useState(0);
  const key = `${jobId || ''}#${generation}`;
  const [state, setState] = useState<LogState>({ key: '', events: [], loading: false, error: null, suppressed: 0, truncated: false });
  const cursor = useRef(0);
  const inFlight = useRef(false);
  const activeKey = useRef('');

  const pull = useCallback(async (id: string, forKey: string) => {
    if (inFlight.current && activeKey.current === forKey) return;
    if (activeKey.current !== forKey) {
      // Another run was selected, or the log was reloaded: start from the first event.
      activeKey.current = forKey;
      cursor.current = 0;
    }
    inFlight.current = true;
    const merge = (patch: Partial<LogState>, batch: SyntheticLogEvent[] = []) => setState((previous) => {
      const base = previous.key === forKey ? previous
        : { key: forKey, events: [], loading: false, error: null, suppressed: 0, truncated: false };
      const last = base.events.length ? base.events[base.events.length - 1].id : 0;
      const fresh = batch.filter((event) => event.id > last);
      return { ...base, ...patch, events: fresh.length ? [...base.events, ...fresh] : base.events };
    });
    try {
      const batch: SyntheticLogEvent[] = [];
      let more = true;
      let pages = 0;
      let dropped = 0;
      while (more && pages < MAX_PAGES_PER_PULL) {
        const page = await apiFetch<SyntheticRunLog>(`/api/synthetic/jobs/${encodeURIComponent(id)}/log?after=${cursor.current}`);
        if (activeKey.current !== forKey) return;
        batch.push(...(page.events || []));
        cursor.current = Number(page.nextAfter || cursor.current);
        dropped = Number(page.suppressedCount || 0);
        more = Boolean(page.hasMore);
        pages += 1;
      }
      merge({ loading: false, error: null, suppressed: dropped, truncated: more }, batch);
    } catch (failure) {
      if (activeKey.current === forKey) merge({ loading: false, error: failure instanceof Error ? failure.message : 'Could not load the run log.' });
    } finally {
      if (activeKey.current === forKey) inFlight.current = false;
    }
  }, []);

  useEffect(() => {
    if (!jobId) return;
    inFlight.current = false;
    void pull(jobId, key);
  }, [jobId, key, pull]);

  useEffect(() => {
    if (!jobId) return;
    if (!running) {
      // Pick up the final commit / release / finish events written as the run ended.
      const last = window.setTimeout(() => void pull(jobId, key), 600);
      return () => window.clearTimeout(last);
    }
    const timer = window.setInterval(() => void pull(jobId, key), 2000);
    return () => window.clearInterval(timer);
  }, [jobId, key, running, pull]);

  const current = state.key === key ? state
    : { key, events: [], loading: Boolean(jobId), error: null, suppressed: 0, truncated: false };
  return { ...current, reload: () => setGeneration((n) => n + 1) };
}

const num = (value: unknown) => {
  const n = Number(value);
  return Number.isFinite(n) ? n : 0;
};
const text = (value: unknown) => (value == null || value === '' ? undefined : String(value));
const plural = (n: number, word: string) => `${formatRows(n)} ${word}${n === 1 ? '' : 's'}`;

function toRow(event: SyntheticLogEvent): LogRow {
  const c = event.context || {};
  const table = text(c.table);
  const target = [text(c.target), c.chunk != null ? `chunk ${c.chunk}` : undefined].filter(Boolean).join(' · ') || undefined;
  const severity = String(event.severity || 'INFO').toUpperCase();
  const base: LogRow = {
    key: String(event.id),
    time: event.occurredAt,
    level: severity === 'ERROR' ? 'ERROR' : severity === 'WARN' ? 'WARN' : 'INFO',
    kind: 'RUN',
    title: event.message || event.type,
    table,
    target,
    reference: event.errorReference
  };
  const elapsed = c.elapsedMs != null ? `${formatRows(num(c.elapsedMs))} ms` : undefined;
  switch (event.type) {
    case 'RUN_STARTED':
      return { ...base, title: 'Run started', detail: c.plannedRows != null ? `${formatRows(num(c.plannedRows))} rows planned` : undefined };
    case 'PREFLIGHT_STARTED':
      return { ...base, title: 'Preflight started' };
    case 'PHASE_STARTED':
      return { ...base, kind: 'PHASE', title: text(c.phase) || 'Phase started',
        detail: c.rowsProcessed != null ? `${formatRows(num(c.rowsProcessed))} of ${formatRows(num(c.plannedRows))} rows so far` : undefined };
    case 'RUN_FINISHED': {
      const status = String(event.status || '').toUpperCase();
      return { ...base, level: status === 'COMPLETED' ? 'SUCCESS' : base.level, title: `Run ${status.toLowerCase() || 'finished'}`,
        detail: c.rowsProcessed != null ? `${formatRows(num(c.rowsProcessed))} of ${formatRows(num(c.plannedRows))} rows processed` : undefined };
    }
    case 'RUN_EXCEPTION':
      return { ...base, level: 'ERROR', title: 'Run failed', detail: [text(c.phase) ? `during ${c.phase}` : undefined, event.message].filter(Boolean).join(' — ') };
    case 'TARGET_CONNECTED':
      return { ...base, kind: 'TARGET', title: 'Connected to target', detail: text(c.engine) };
    case 'TARGET_RELEASED':
      return { ...base, kind: 'TARGET', title: 'Target connection released',
        detail: `${plural(num(c.rowsCommitted), 'row')} committed in ${plural(num(c.commit), 'commit')}` };
    case 'TARGET_STATEMENT':
      return { ...base, kind: 'TARGET', title: `${text(c.operation) || 'Statement'} ${table || ''}`.trim(),
        detail: c.operation === 'DELETE' && c.rowsWritten != null ? `${plural(num(c.rowsWritten), 'row')} removed` : 'Target preparation' };
    case 'TARGET_STATEMENT_FAILED':
      return { ...base, kind: 'TARGET', title: `${text(c.operation) || 'Statement'} ${table || ''} failed`.trim(), detail: event.message || undefined };
    case 'TRANSACTION_COMMITTED': {
      if (c.phase === 'TARGET_PREPARATION') {
        return { ...base, kind: 'TRANSACTION', level: 'SUCCESS', title: `Commit #${num(c.commit)} · target preparation`, detail: elapsed };
      }
      const commits = num(c.commits) || 1;
      const last = num(c.commit);
      const title = commits > 1 ? `Commits #${formatRows(last - commits + 1)}–${formatRows(last)}` : `Commit #${formatRows(last)}`;
      const parts = [
        `${plural(num(c.rowsCommitted), 'row')} committed`,
        c.rowsWritten != null ? `${formatRows(num(c.rowsWritten))} written so far` : undefined,
        num(c.rowsRejected) ? `${plural(num(c.rowsRejected), 'row')} rejected` : undefined,
        commits > 1 ? `${formatRows(commits)} checkpoints summarised` : undefined,
        elapsed
      ];
      return { ...base, kind: 'TRANSACTION', level: base.level === 'WARN' ? 'WARN' : 'SUCCESS', title, detail: parts.filter(Boolean).join(' · ') };
    }
    case 'TRANSACTION_ROLLED_BACK': {
      const outcome = String(c.outcome || 'ROLLED_BACK');
      const title = outcome === 'ROLLED_BACK_ON_CLOSE' ? 'Rolled back — load did not finish'
        : outcome === 'UNKNOWN_ON_CLOSE' ? 'Outcome unknown — connection closed with an error' : 'Rolled back';
      return { ...base, kind: 'TRANSACTION', level: outcome === 'UNKNOWN_ON_CLOSE' ? 'ERROR' : 'WARN', title,
        detail: [`${plural(num(c.rowsRolledBack), 'row')} not kept`, elapsed, outcome === 'UNKNOWN_ON_CLOSE' ? event.message : undefined].filter(Boolean).join(' · ') };
    }
    case 'EXTERNAL_LOAD_COMMITTED':
      return { ...base, kind: 'TRANSACTION', level: 'SUCCESS', title: `Native load committed${c.loaderStrategy ? ` (${c.loaderStrategy})` : ''}`,
        detail: [`${plural(num(c.rowsCommitted), 'row')} loaded`, num(c.rowsRejected) ? `${plural(num(c.rowsRejected), 'row')} rejected` : undefined].filter(Boolean).join(' · ') };
    case 'EXTERNAL_LOAD_FAILED':
      return { ...base, kind: 'TRANSACTION', level: 'ERROR', title: `Native load failed${c.loaderStrategy ? ` (${c.loaderStrategy})` : ''}`,
        detail: 'The loader did not commit this table. See the run error for the loader message.' };
    default:
      return base;
  }
}

function tableTotals(events: SyntheticLogEvent[]): TableTotals[] {
  const byKey = new Map<string, TableTotals>();
  const get = (event: SyntheticLogEvent) => {
    const table = text(event.context?.table);
    if (!table) return null;
    const target = text(event.context?.target);
    const key = `${target || ''}|${table.toLowerCase()}`;
    let entry = byKey.get(key);
    if (!entry) {
      entry = { key, target, table, committed: 0, commits: 0, rejected: 0, rolledBack: 0, written: 0, outcome: 'IN_PROGRESS' };
      byKey.set(key, entry);
    }
    return entry;
  };
  for (const event of events) {
    const c = event.context || {};
    if (event.type === 'TRANSACTION_COMMITTED' && c.phase !== 'TARGET_PREPARATION') {
      const entry = get(event);
      if (!entry) continue;
      entry.committed += num(c.rowsCommitted);
      entry.commits += num(c.commits) || 1;
      entry.rejected += num(c.rowsRejected);
      entry.written = Math.max(entry.written, num(c.rowsWritten));
      if (entry.outcome !== 'ROLLED_BACK') entry.outcome = 'COMMITTED';
    } else if (event.type === 'TRANSACTION_ROLLED_BACK') {
      const entry = get(event);
      if (!entry) continue;
      entry.rolledBack += num(c.rowsRolledBack);
      entry.outcome = 'ROLLED_BACK';
    } else if (event.type === 'EXTERNAL_LOAD_COMMITTED' || event.type === 'EXTERNAL_LOAD_FAILED') {
      const entry = get(event);
      if (!entry) continue;
      entry.loader = text(c.loaderStrategy);
      if (event.type === 'EXTERNAL_LOAD_COMMITTED') {
        entry.committed += num(c.rowsCommitted);
        entry.commits += 1;
        entry.rejected += num(c.rowsRejected);
        entry.outcome = 'COMMITTED';
      } else {
        entry.rolledBack += num(c.rowsRolledBack);
        entry.outcome = 'FAILED';
      }
    }
  }
  return [...byKey.values()];
}

/** Older runs (before transaction logging) still get a summary from the persisted job record. */
function buildFallbackLog(job: SyntheticJob): LogRow[] {
  const rows: LogRow[] = [{
    key: 'start', time: job.startedAt, level: 'INFO', kind: 'RUN', title: 'Run started',
    detail: `${job.tableCount || 0} table(s) · ${formatRows(job.plannedRows)} planned rows · ${job.executionMode || 'SINGLE'}`
  }];
  if (job.stage || job.message) {
    rows.push({
      key: 'stage', time: job.updatedAt, level: job.error ? 'ERROR' : isJobDone(job.status) ? 'SUCCESS' : 'INFO', kind: 'PHASE',
      title: job.stage || job.status || 'Progress update', table: job.currentTable || undefined, detail: job.message || job.detail || undefined
    });
  }
  for (const partition of job.partitions || []) {
    const status = String(partition.status || 'QUEUED').toUpperCase();
    rows.push({
      key: `partition-${partition.id}`,
      time: partition.finishedAt || partition.startedAt || job.updatedAt,
      level: status === 'FAILED' ? 'ERROR' : ['CANCELLED', 'CANCELED'].includes(status) ? 'WARN' : status === 'COMPLETED' ? 'SUCCESS' : 'INFO',
      kind: 'TRANSACTION',
      title: `Partition #${partition.number ?? '-'} ${status.toLowerCase()}`,
      table: partition.table,
      detail: partition.error || `${formatRows(partition.rowsCompleted)} / ${formatRows(partition.plannedRows)} rows · worker ${partition.workerId || 'unassigned'} · attempt ${partition.attemptCount || 0}`
    });
  }
  if (job.error) {
    rows.push({ key: 'error', time: job.finishedAt || job.updatedAt, level: 'ERROR', kind: 'RUN', title: 'Run failed', detail: job.error });
  } else if (isJobDone(job.status)) {
    rows.push({
      key: 'end', time: job.finishedAt || job.updatedAt, level: String(job.status || '').toUpperCase() === 'COMPLETED' ? 'SUCCESS' : 'WARN', kind: 'RUN',
      title: `Run ${String(job.status || 'finished').toLowerCase()}`, detail: `${formatRows(job.rowsDone || job.rowsTotal)} rows processed`
    });
  }
  return rows.sort((a, b) => (a.time ? Date.parse(a.time) : 0) - (b.time ? Date.parse(b.time) : 0));
}

function logTone(level: Level) {
  if (level === 'ERROR') return 'red';
  if (level === 'WARN') return 'yellow';
  if (level === 'SUCCESS') return 'green';
  return 'blue';
}

function outcomeTone(outcome: TableTotals['outcome']) {
  if (outcome === 'COMMITTED') return 'green';
  if (outcome === 'ROLLED_BACK') return 'yellow';
  if (outcome === 'FAILED') return 'red';
  return 'blue';
}
