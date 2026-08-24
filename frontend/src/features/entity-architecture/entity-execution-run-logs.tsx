'use client';

import { useMemo, useState } from 'react';
import {
  Alert,
  Badge,
  Button,
  Group,
  Loader,
  ScrollArea,
  SegmentedControl,
  Stack,
  Table,
  Text,
  TextInput
} from '@mantine/core';
import { useDebouncedValue } from '@mantine/hooks';
import { IconAlertTriangle, IconArrowUp, IconFileText, IconRefresh, IconSearch } from '@tabler/icons-react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { apiFetch } from '@/lib/api';
import { ArchitectureSearchChoice, type ArchitectureSearchChoiceOption } from './architecture-search-choice';

export type ExecutionRunLogFocus = {
  applicationSlice?: string | null;
  table?: string | null;
};

export type ExecutionRunLogApplication = {
  applicationSlice: string;
  label: string;
};

type ExecutionLogLevel = '' | 'ERROR' | 'WARN' | 'INFO' | 'DEBUG';

type ExecutionLogEvent = {
  id: string | number;
  cursor?: string | number | null;
  at?: string | null;
  occurredAt?: string | null;
  level?: string | null;
  scope?: string | null;
  eventType?: string | null;
  phase?: string | null;
  status?: string | null;
  applicationSlice?: string | null;
  applicationLabel?: string | null;
  runKey?: string | null;
  engineRunId?: string | number | null;
  jobId?: string | number | null;
  attempt?: number | null;
  engine?: string | null;
  table?: string | null;
  chunk?: number | null;
  loaderStrategy?: string | null;
  rowsRead?: number | null;
  rowsWritten?: number | null;
  rowsRejected?: number | null;
  errorCode?: string | null;
  errorReference?: string | null;
  retryable?: boolean | null;
  message?: string | null;
  detail?: string | null;
};

type FacetValue = string | {
  value?: string | null;
  label?: string | null;
  applicationSlice?: string | null;
  table?: string | null;
  runKey?: string | null;
  attempt?: number | null;
  status?: string | null;
};

type ExecutionLogFacets = {
  applications?: FacetValue[];
  applicationSlices?: FacetValue[];
  tables?: FacetValue[];
  attempts?: FacetValue[];
  levels?: FacetValue[] | Record<string, number>;
  engines?: FacetValue[];
  statuses?: FacetValue[];
};

type ExecutionLogResponse = {
  planId?: number;
  status?: string | null;
  terminal?: boolean;
  generatedAt?: string | null;
  retentionDays?: number | null;
  cursor?: string | number | null;
  events?: ExecutionLogEvent[];
  page?: {
    nextAfter?: string | number | null;
    olderBefore?: string | number | null;
    hasMore?: boolean;
    hasOlder?: boolean;
    limit?: number;
  };
  facets?: ExecutionLogFacets;
};

type Props = {
  planId: number;
  visible: boolean;
  terminal: boolean;
  status?: string | null;
  focus?: ExecutionRunLogFocus | null;
  applications?: ExecutionRunLogApplication[];
};

const EMPTY_LOG_EVENTS: ExecutionLogEvent[] = [];
const EMPTY_LOG_FACETS: ExecutionLogFacets = {};

export function EntityExecutionRunLogs({ planId, visible, terminal, status, focus, applications = [] }: Props) {
  const [applicationSlice, setApplicationSlice] = useState(focus?.applicationSlice || '');
  const [table, setTable] = useState(focus?.table || '');
  const [level, setLevel] = useState<ExecutionLogLevel>('');
  const [search, setSearch] = useState('');
  const [debouncedSearch] = useDebouncedValue(search.trim(), 300);
  const queryClient = useQueryClient();
  const filterKey = JSON.stringify({ planId, applicationSlice, table, level, q: debouncedSearch });
  const queryKey = ['entity-execution-logs', planId, filterKey] as const;

  const logsQuery = useQuery({
    queryKey,
    queryFn: async () => {
      const current = queryClient.getQueryData<ExecutionLogResponse>(queryKey);
      const params = new URLSearchParams({ limit: '200' });
      const afterId = current?.page?.nextAfter ?? current?.cursor ?? lastEventCursor(current?.events || []);
      if (afterId != null) params.set('afterId', String(afterId));
      if (applicationSlice) params.set('applicationSlice', applicationSlice);
      if (table) params.set('table', table);
      if (level) params.set('level', level);
      if (debouncedSearch) params.set('q', debouncedSearch);
      const response = await apiFetch<ExecutionLogResponse>(
        `/api/business-entities/execution-plans/${planId}/logs?${params.toString()}`
      );
      if (response.planId != null && Number(response.planId) !== Number(planId)) {
        throw new Error('The run-log response did not match the selected execution plan.');
      }
      return mergeLogResponse(current, response, 'newer');
    },
    enabled: visible && planId > 0,
    retry: false,
    refetchInterval: (query) => {
      const response = query.state.data as ExecutionLogResponse | undefined;
      return visible && !terminal && !response?.terminal ? 2_000 : false;
    }
  });

  const olderQuery = useMutation({
    mutationFn: async () => {
      const current = queryClient.getQueryData<ExecutionLogResponse>(queryKey);
      const beforeId = current?.page?.olderBefore;
      if (!current?.page?.hasOlder || beforeId == null) throw new Error('No older retained run events are available.');
      const params = new URLSearchParams({ limit: '200', beforeId: String(beforeId) });
      if (applicationSlice) params.set('applicationSlice', applicationSlice);
      if (table) params.set('table', table);
      if (level) params.set('level', level);
      if (debouncedSearch) params.set('q', debouncedSearch);
      return apiFetch<ExecutionLogResponse>(
        `/api/business-entities/execution-plans/${planId}/logs?${params.toString()}`
      );
    },
    onSuccess: (response) => {
      queryClient.setQueryData<ExecutionLogResponse>(queryKey, (current) => mergeLogResponse(current, response, 'older'));
    }
  });

  const events = logsQuery.data?.events ?? EMPTY_LOG_EVENTS;
  const facets = logsQuery.data?.facets ?? EMPTY_LOG_FACETS;

  const applicationOptions = useMemo(
    () => logApplicationOptions(applications, facets, events),
    [applications, events, facets]
  );
  const tableOptions = useMemo(
    () => logTableOptions(applicationSlice, facets, events),
    [applicationSlice, events, facets]
  );
  const displayedEvents = useMemo(() => newestFirst(events), [events]);
  const errorCount = displayedEvents.filter((event) => normalizedLevel(event.level) === 'ERROR').length;
  const warningCount = displayedEvents.filter((event) => normalizedLevel(event.level) === 'WARN').length;
  const effectiveStatus = String(logsQuery.data?.status || status || 'STARTING').toUpperCase();
  const effectiveTerminal = terminal || Boolean(logsQuery.data?.terminal);
  const initialLoading = logsQuery.isPending && !displayedEvents.length;

  return (
    <Stack gap="sm" className="entity-run-log-panel">
      <div className="entity-run-log-filters">
        <TextInput
          label="Search run events"
          leftSection={<IconSearch size={15} />}
          placeholder="Search phase, status, error, application, or table"
          value={search}
          onChange={(event) => {
            olderQuery.reset();
            setSearch(event.currentTarget.value);
          }}
          spellCheck={false}
        />
        <ArchitectureSearchChoice
          label="Application"
          value={applicationSlice || null}
          options={applicationOptions}
          placeholder="All applications"
          modalTitle="Filter run logs by application"
          searchPlaceholder="Search application or slice"
          emptyMessage="No application scopes have registered yet."
          clearable
          onChange={(value) => {
            olderQuery.reset();
            setApplicationSlice(value || '');
            setTable('');
          }}
        />
        <ArchitectureSearchChoice
          label="Table"
          value={table || null}
          options={tableOptions}
          placeholder="All tables"
          modalTitle="Filter run logs by table"
          searchPlaceholder="Search table"
          emptyMessage="No table scopes match the selected application."
          clearable
          onChange={(value) => {
            olderQuery.reset();
            setTable(value || '');
          }}
        />
        <div className="entity-run-log-level-filter">
          <Text size="xs" fw={750}>Level</Text>
          <SegmentedControl
            aria-label="Run log level"
            size="xs"
            fullWidth
            value={level}
            data={[
              { value: '', label: 'All' },
              { value: 'ERROR', label: 'Errors' },
              { value: 'WARN', label: 'Warnings' },
              { value: 'INFO', label: 'Info' }
            ]}
            onChange={(value) => {
              olderQuery.reset();
              setLevel(value as ExecutionLogLevel);
            }}
          />
        </div>
      </div>

      <Group justify="space-between" align="center" gap="xs" wrap="wrap" className="entity-run-log-statusbar">
        <Group gap="xs" wrap="wrap">
          <Badge color={statusColor(effectiveStatus)} variant="light">{effectiveStatus.replaceAll('_', ' ')}</Badge>
          <Badge color="gray" variant="light">{displayedEvents.length.toLocaleString()} loaded</Badge>
          {Number(logsQuery.data?.retentionDays || 0) > 0 ? <Badge color="gray" variant="outline">Retained {Number(logsQuery.data?.retentionDays).toLocaleString()} days</Badge> : null}
          {errorCount ? <Badge color="red" variant="light">{errorCount} error{errorCount === 1 ? '' : 's'}</Badge> : null}
          {warningCount ? <Badge color="yellow" variant="light">{warningCount} warning{warningCount === 1 ? '' : 's'}</Badge> : null}
          <Text size="xs" c="dimmed" aria-live="polite">
            {effectiveTerminal ? 'Retained execution evidence' : logsQuery.isFetching ? 'Checking for new events…' : 'Live polling every 2 seconds'}
          </Text>
        </Group>
        <Group gap="xs">
          {logsQuery.data?.page?.hasOlder ? (
            <Button
              size="xs"
              variant="subtle"
              leftSection={<IconArrowUp size={14} />}
              loading={olderQuery.isPending}
              onClick={() => olderQuery.mutate()}
            >
              Load older
            </Button>
          ) : null}
          <Button
            size="xs"
            variant="default"
            leftSection={<IconRefresh size={14} />}
            loading={logsQuery.isFetching && !initialLoading}
            onClick={() => void logsQuery.refetch()}
          >
            Refresh
          </Button>
        </Group>
      </Group>

      {olderQuery.isError ? (
        <Alert color="red" icon={<IconAlertTriangle size={17} />} title="Older run events could not be loaded" role="alert">
          <Group justify="space-between" align="center" gap="sm" wrap="wrap">
            <Text size="sm">{diagnosticText(olderQuery.error instanceof Error ? olderQuery.error.message : 'Older run events could not be loaded.')}</Text>
            <Button size="xs" variant="light" onClick={() => olderQuery.mutate()}>Retry older events</Button>
          </Group>
        </Alert>
      ) : null}

      {logsQuery.isError ? (
        <Alert color="red" icon={<IconAlertTriangle size={17} />} title="Run logs could not be loaded" role="alert">
          <Group justify="space-between" align="center" gap="sm" wrap="wrap">
            <Text size="sm">{diagnosticText(logsQuery.error instanceof Error ? logsQuery.error.message : 'The execution-log endpoint returned an unexpected error.')}</Text>
            <Button size="xs" variant="light" onClick={() => void logsQuery.refetch()}>Retry logs</Button>
          </Group>
        </Alert>
      ) : null}

      {initialLoading ? (
        <div className="entity-operation-empty entity-run-log-empty" role="status">
          <Loader size="sm" />
          <Text fw={800}>Loading retained run events…</Text>
          <Text size="sm" c="dimmed">Coordinator, application, and table evidence will appear here.</Text>
        </div>
      ) : displayedEvents.length ? (
        <div className="forge-grid-panel entity-run-log-table-wrap">
          <ScrollArea type="auto" offsetScrollbars>
            <Table striped highlightOnHover verticalSpacing="xs" horizontalSpacing="sm" miw={1040}>
              <Table.Thead>
                <Table.Tr>
                  <Table.Th>Time</Table.Th>
                  <Table.Th>Level</Table.Th>
                  <Table.Th>Application / run</Table.Th>
                  <Table.Th>Table</Table.Th>
                  <Table.Th>Phase</Table.Th>
                  <Table.Th>Event</Table.Th>
                </Table.Tr>
              </Table.Thead>
              <Table.Tbody>
                {displayedEvents.map((event) => <RunLogRow key={eventKey(event)} event={event} />)}
              </Table.Tbody>
            </Table>
          </ScrollArea>
        </div>
      ) : !logsQuery.isError ? (
        <div className="entity-operation-empty entity-run-log-empty">
          <IconFileText size={32} />
          <Text fw={800}>{applicationSlice || table || level || debouncedSearch ? 'No events match these filters' : 'Waiting for retained run events'}</Text>
          <Text size="sm" c="dimmed" maw={680} ta="center">
            {applicationSlice || table || level || debouncedSearch
              ? 'Clear or change the search, application, table, or level filter.'
              : effectiveTerminal
                ? 'No execution events were retained for this plan.'
                : 'The run is registered. New coordinator and engine events will appear automatically.'}
          </Text>
        </div>
      ) : null}
    </Stack>
  );
}

function RunLogRow({ event }: { event: ExecutionLogEvent }) {
  const level = normalizedLevel(event.level);
  const application = diagnosticText(event.applicationLabel || event.applicationSlice || coordinatorLabel(event.scope));
  const run = diagnosticText(event.runKey || event.engineRunId || event.jobId || event.engine);
  const detail = diagnosticText(event.detail);
  const metrics = eventMetrics(event);
  return (
    <Table.Tr className={`entity-run-log-row is-${level.toLowerCase()}`}>
      <Table.Td><Text size="xs" ff="monospace" className="entity-run-log-time">{formatEventTime(eventTimestamp(event))}</Text></Table.Td>
      <Table.Td><Badge size="xs" color={levelColor(level)} variant="light">{level}</Badge></Table.Td>
      <Table.Td>
        <Text size="xs" fw={750}>{application || 'Coordinator'}</Text>
        {run || event.attempt != null ? <Text size="xs" c="dimmed" ff="monospace">{run || 'Run'}{event.attempt != null ? ` / attempt ${event.attempt}` : ''}</Text> : null}
      </Table.Td>
      <Table.Td><Text size="xs" ff="monospace">{diagnosticText(event.table) || '—'}{event.chunk != null ? ` #${event.chunk}` : ''}</Text></Table.Td>
      <Table.Td>
        <Stack gap={3}>
          <Text size="xs" fw={750}>{diagnosticText(event.phase || event.scope) || '—'}</Text>
          {event.status ? <Badge size="xs" color={statusColor(event.status)} variant="outline">{diagnosticText(event.status)}</Badge> : null}
        </Stack>
      </Table.Td>
      <Table.Td className="entity-run-log-event-cell">
        <Text size="sm" fw={level === 'ERROR' ? 750 : 600}>{diagnosticText(event.message || event.eventType) || 'Execution event'}</Text>
        <Group gap={5} mt={3} wrap="wrap">
          {event.eventType ? <Badge size="xs" color="gray" variant="outline">{diagnosticText(event.eventType)}</Badge> : null}
          {event.errorCode ? <Badge size="xs" color="red" variant="outline">{diagnosticText(event.errorCode)}</Badge> : null}
          {event.errorReference ? <Badge size="xs" color="red" variant="outline">REF {diagnosticText(event.errorReference)}</Badge> : null}
          {event.loaderStrategy ? <Badge size="xs" color="blue" variant="outline">{diagnosticText(event.loaderStrategy)}</Badge> : null}
          {event.retryable === true ? <Badge size="xs" color="yellow" variant="outline">RETRYABLE</Badge> : null}
          {metrics ? <Text size="xs" c="dimmed">{metrics}</Text> : null}
        </Group>
        {detail ? <details className="entity-run-log-detail"><summary>Diagnostic detail</summary><Text size="xs" ff="monospace">{detail}</Text></details> : null}
      </Table.Td>
    </Table.Tr>
  );
}

function mergeLogResponse(
  current: ExecutionLogResponse | undefined,
  incoming: ExecutionLogResponse,
  direction: 'newer' | 'older'
): ExecutionLogResponse {
  const incomingEvents = incoming.events || [];
  const events = mergeEvents(current?.events || [], incomingEvents);
  const currentHighWatermark = current?.page?.nextAfter ?? current?.cursor ?? lastEventCursor(current?.events || []);
  const incomingHighWatermark = incoming.page?.nextAfter ?? incoming.cursor ?? lastEventCursor(incomingEvents);
  const nextAfter = direction === 'older'
    ? currentHighWatermark ?? incomingHighWatermark
    : incomingHighWatermark ?? currentHighWatermark;
  const olderBefore = direction === 'older'
    ? incoming.page?.olderBefore ?? firstEventCursor(incomingEvents) ?? current?.page?.olderBefore
    : current?.page?.olderBefore ?? incoming.page?.olderBefore ?? firstEventCursor(events);
  const hasOlder = direction === 'older'
    ? Boolean(incoming.page?.hasOlder)
    : current?.page?.hasOlder ?? Boolean(incoming.page?.hasOlder);

  return {
    ...current,
    ...incoming,
    cursor: direction === 'older' ? current?.cursor ?? incoming.cursor : incoming.cursor ?? current?.cursor,
    events,
    facets: incoming.facets ?? current?.facets,
    page: {
      ...current?.page,
      ...incoming.page,
      nextAfter,
      olderBefore,
      hasOlder
    }
  };
}

function mergeEvents(current: ExecutionLogEvent[], incoming: ExecutionLogEvent[]) {
  const merged = new Map<string, ExecutionLogEvent>();
  current.forEach((event) => merged.set(eventKey(event), event));
  incoming.forEach((event) => merged.set(eventKey(event), event));
  return Array.from(merged.values()).sort(compareEventsAscending);
}

function newestFirst(events: ExecutionLogEvent[]) {
  return [...events].sort((left, right) => compareEventsAscending(right, left));
}

function compareEventsAscending(left: ExecutionLogEvent, right: ExecutionLogEvent) {
  const leftAt = eventTimestamp(left);
  const rightAt = eventTimestamp(right);
  const leftTime = leftAt ? Date.parse(leftAt) : Number.NaN;
  const rightTime = rightAt ? Date.parse(rightAt) : Number.NaN;
  if (Number.isFinite(leftTime) && Number.isFinite(rightTime) && leftTime !== rightTime) return leftTime - rightTime;
  return eventKey(left).localeCompare(eventKey(right), undefined, { numeric: true });
}

function eventKey(event: ExecutionLogEvent) {
  return String(event.id ?? event.cursor ?? `${eventTimestamp(event) || ''}:${event.eventType || ''}:${event.message || ''}`);
}

function lastEventCursor(events: ExecutionLogEvent[]) {
  const event = events[events.length - 1];
  return event?.cursor ?? event?.id ?? null;
}

function firstEventCursor(events: ExecutionLogEvent[]) {
  const event = events[0];
  return event?.cursor ?? event?.id ?? null;
}

function eventTimestamp(event: ExecutionLogEvent) {
  return event.at || event.occurredAt || null;
}

function logApplicationOptions(
  applications: ExecutionRunLogApplication[],
  facets: ExecutionLogFacets,
  events: ExecutionLogEvent[]
): ArchitectureSearchChoiceOption[] {
  const labels = new Map<string, string>();
  applications.forEach((application) => labels.set(application.applicationSlice, application.label));
  [...(facets.applications || []), ...(facets.applicationSlices || [])].forEach((facet) => {
    const value = facetValue(facet, 'applicationSlice');
    if (value) labels.set(value, facetLabel(facet) || labels.get(value) || value);
  });
  events.forEach((event) => {
    const value = String(event.applicationSlice || '').trim();
    if (value) labels.set(value, String(event.applicationLabel || labels.get(value) || value));
  });
  return Array.from(labels.entries()).map(([value, label]) => ({
    value,
    label,
    description: value === label ? 'Application execution scope' : value,
    keywords: value
  })).sort((left, right) => left.label.localeCompare(right.label));
}

function logTableOptions(applicationSlice: string, facets: ExecutionLogFacets, events: ExecutionLogEvent[]): ArchitectureSearchChoiceOption[] {
  const values = new Map<string, string>();
  (facets.tables || []).forEach((facet) => {
    const facetApplication = typeof facet === 'string' ? '' : String(facet.applicationSlice || '').trim();
    if (applicationSlice && facetApplication && facetApplication !== applicationSlice) return;
    const value = facetValue(facet, 'table');
    if (value) values.set(value, facetLabel(facet) || value);
  });
  events.forEach((event) => {
    if (applicationSlice && String(event.applicationSlice || '') !== applicationSlice) return;
    const value = String(event.table || '').trim();
    if (value) values.set(value, value);
  });
  return Array.from(values.entries()).map(([value, label]) => ({ value, label, keywords: value }))
    .sort((left, right) => left.label.localeCompare(right.label));
}

function facetValue(facet: FacetValue, preferred: 'applicationSlice' | 'table') {
  if (typeof facet === 'string') return facet.trim();
  return String(facet.value || facet[preferred] || '').trim();
}

function facetLabel(facet: FacetValue) {
  return typeof facet === 'string' ? facet.trim() : String(facet.label || '').trim();
}

function normalizedLevel(value?: string | null): Exclude<ExecutionLogLevel, ''> {
  const level = String(value || 'INFO').toUpperCase();
  if (level === 'ERROR' || level === 'WARN' || level === 'DEBUG') return level;
  if (level === 'WARNING') return 'WARN';
  return 'INFO';
}

function levelColor(level: Exclude<ExecutionLogLevel, ''>) {
  if (level === 'ERROR') return 'red';
  if (level === 'WARN') return 'yellow';
  if (level === 'DEBUG') return 'gray';
  return 'blue';
}

function statusColor(status?: string | null) {
  const value = String(status || '').toUpperCase();
  if (['COMPLETED', 'RECONCILED', 'CERTIFIED', 'SUCCESS', 'READY', 'PASSED'].includes(value)) return 'green';
  if (['FAILED', 'ERROR', 'CANCELLED', 'CANCELED', 'PARTIAL_FAILED', 'RECONCILIATION_FAILED', 'LAUNCH_FAILED', 'REJECTED'].includes(value)) return 'red';
  if (['RUNNING', 'STARTED', 'LAUNCHING'].includes(value)) return 'blue';
  if (value === 'COMPLETED_WITH_WARNINGS') return 'yellow';
  return 'gray';
}

function eventMetrics(event: ExecutionLogEvent) {
  const parts: string[] = [];
  if (event.rowsRead != null) parts.push(`${Number(event.rowsRead).toLocaleString()} read`);
  if (event.rowsWritten != null) parts.push(`${Number(event.rowsWritten).toLocaleString()} written`);
  if (event.rowsRejected != null && Number(event.rowsRejected) > 0) parts.push(`${Number(event.rowsRejected).toLocaleString()} rejected`);
  return parts.join(' · ');
}

function coordinatorLabel(scope?: string | null) {
  return String(scope || '').toUpperCase() === 'COORDINATOR' ? 'Coordinator' : '';
}

function formatEventTime(value?: string | null) {
  if (!value) return '—';
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) return diagnosticText(value);
  return parsed.toLocaleString();
}

function diagnosticText(value?: unknown) {
  return String(value ?? '')
    .replace(/(https?:\/\/)([^\s/@:]+):([^\s/@]+)@/gi, '$1***:***@')
    .replace(/\b(authorization\s*:\s*bearer|bearer)\s+\S+/gi, '$1 ***')
    .replace(/\b(password|passwd|pwd|token|secret|api[_-]?key)\s*[:=]\s*[^\s;,]+/gi, '$1=***')
    .replace(/\bKey\s*\(([^)]*)\)\s*=\s*\([^)]*\)/gi, 'Key ($1)=(redacted)')
    .replace(/\bVALUES?\s*\([^)]*\)/gi, 'VALUES (redacted)')
    .trim()
    .slice(0, 4_000);
}
