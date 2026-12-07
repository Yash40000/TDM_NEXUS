'use client';

import { Fragment, useMemo, useState, type ReactNode } from 'react';
import { catalogCycleLabel, coverageColumns, coverageCounts, coverageLabel } from './coverage';
import { apiFetch, apiPost } from '@/lib/api';
import { useQueryClient } from '@tanstack/react-query';
import {
  ActionIcon,
  Badge,
  Button,
  Checkbox,
  Group,
  Loader,
  Modal,
  Paper,
  Progress,
  Select,
  Stack,
  Table,
  Text,
  TextInput,
  ThemeIcon,
  Tooltip
} from '@mantine/core';
import {
  IconAlertTriangle,
  IconChevronDown,
  IconChevronRight,
  IconCircleCheck,
  IconDatabase,
  IconLoader2,
  IconRegex,
  IconSearch,
  IconShieldSearch,
  IconTrash,
  IconX,
  IconZoomIn,
  IconZoomOut
} from '@tabler/icons-react';

import type {
  DiscoveryColumnReviewRow,
  DiscoveryFinding,
  DiscoveryGraph,
  DiscoveryGraphEdge,
  DiscoveryGraphNode,
  DiscoveryJob,
  ManualDraft,
  PiiPattern
} from './types';
import type { MaskingPolicy, MaskingRule } from '@/lib/types';
import {
  compatibleFunctions,
  defaultFunctionForPii,
  discoveryJobLive,
  paramLabels,
  paramOptions,
  shortParamLabel,
  statusTone
} from './utils';
import {
  defaultMaskParamsForMap,
  functionCategory,
  functionSummary,
  maskParamLabel,
  siblingColumns
} from '@/features/masking/utils';
import { AddressOptionsControl, DerivedTemplateControl, isLookupOptionsFunction, LookupOptionsBuilder, ParamControl, suggestIndianAddressPart, IndianAddressPreview, IndianAddressOptionsControl, indianAddressParts } from '@/features/masking/components';

function MaskingFunctionPicker({
  functions,
  dataType,
  piiType,
  value,
  onChange
}: {
  functions: string[];
  dataType?: string | null;
  piiType?: string | null;
  value: string;
  onChange: (value: string) => void;
}) {
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const [category, setCategory] = useState('ALL');
  const options = useMemo(
    () => compatibleFunctions(functions, dataType, value),
    [dataType, functions, value]
  );
  const names = useMemo(() => options.map((option) => option.value), [options]);
  const categories = useMemo(
    () => ['ALL', ...Array.from(new Set(names.map(functionCategory))).sort()],
    [names]
  );
  const visibleFunctions = useMemo(() => {
    const query = search.trim().toLowerCase();
    return names.filter((name) => {
      const inCategory = category === 'ALL' || functionCategory(name) === category;
      const matches = !query || `${name} ${functionCategory(name)} ${functionSummary(name)}`.toLowerCase().includes(query);
      return inCategory && matches;
    });
  }, [category, names, search]);

  const selectFunction = (name: string) => {
    onChange(name);
    setOpened(false);
  };

  return <>
    <Stack gap={5}>
      <Text size="sm" fw={500}>Masking function</Text>
      <Group gap="xs" wrap="nowrap" align="flex-start">
        <Select
          aria-label="Masking function"
          data={options}
          value={value || null}
          searchable
          onChange={(next) => { if (next) onChange(next); }}
          style={{ flex: 1 }}
        />
        <Button
          variant="light"
          leftSection={<IconShieldSearch size={16} />}
          onClick={() => setOpened(true)}
        >
          Browse library
        </Button>
      </Group>
      {value ? <Text size="xs" c="dimmed">{functionSummary(value)}</Text> : null}
    </Stack>

    <Modal
      opened={opened}
      onClose={() => setOpened(false)}
      title="Choose from the masking library"
      size="xl"
      centered
      zIndex={520}
      styles={{ content: { maxHeight: '88vh' }, body: { overflowY: 'auto' } }}
    >
      <Group gap="sm" align="end" wrap="nowrap" className="masking-catalog-filters">
        <TextInput
          label="Search functions"
          leftSection={<IconSearch size={15} />}
          placeholder="Name, category, or behavior"
          value={search}
          onChange={(event) => setSearch(event.currentTarget?.value || '')}
          style={{ flex: 1 }}
        />
        <Select
          label="Category"
          data={categories.map((item) => ({ value: item, label: item === 'ALL' ? 'All categories' : item }))}
          value={category}
          onChange={(next) => setCategory(next || 'ALL')}
          allowDeselect={false}
          w={190}
        />
        <Badge variant="light" mb={9}>{visibleFunctions.length} compatible</Badge>
      </Group>
      <Text size="xs" c="dimmed" mt="sm">
        Compatible with {dataType || 'this column type'}{piiType ? ` and the ${piiType} classification` : ''}.
      </Text>
      <div className="masking-function-grid">
        {visibleFunctions.map((name) => {
          const active = name === value;
          return <button
            key={name}
            type="button"
            className={`masking-function-card ${active ? 'is-active' : ''}`}
            onClick={() => selectFunction(name)}
          >
            <Group justify="space-between" align="flex-start" gap="sm" wrap="nowrap">
              <div>
                <Text fw={780}>{name}</Text>
                <Text size="xs" c="dimmed">{functionSummary(name)}</Text>
              </div>
              <ThemeIcon variant="light" color={active ? 'blue' : 'gray'} size={30}>
                <IconShieldSearch size={16} />
              </ThemeIcon>
            </Group>
            <Group gap={6} mt={8}>
              <Badge variant="light" color="gray">{functionCategory(name)}</Badge>
              {maskParamLabel(name, 1) ? <Badge variant="light">param1</Badge> : null}
              {maskParamLabel(name, 2) ? <Badge variant="light">param2</Badge> : null}
              {!maskParamLabel(name, 1) && !maskParamLabel(name, 2) ? <Badge variant="light" color="gray">no params</Badge> : null}
              <span className="masking-function-try">{active ? 'Selected' : 'Select'}</span>
            </Group>
          </button>;
        })}
        {!visibleFunctions.length ? <Text c="dimmed" size="sm">No compatible functions match this search.</Text> : null}
      </div>
    </Modal>
  </>;
}

export function MetricCard({
  label,
  value,
  detail,
  tone
}: {
  label: string;
  value: string | number;
  detail: string;
  tone?: 'good' | 'warn';
}) {
  return (
    <Paper className={`pii-metric-card ${tone ? `is-${tone}` : ''}`} p="md">
      <Text size="xs" tt="uppercase" fw={850} c="dimmed">
        {label}
      </Text>
      <Text className="pii-metric-value">{value}</Text>
      <Text size="sm" c="dimmed">
        {detail}
      </Text>
    </Paper>
  );
}

export function liveScanPresentation(job: DiscoveryJob) {
  const tables = job.tables || [];
  const status = String(job.status || 'PENDING').toUpperCase();
  const invalidZeroTableCompletion = status === 'COMPLETED' && Number(job.totalTables || tables.length || 0) === 0;
  const displayStatus = invalidZeroTableCompletion ? 'FAILED' : status;
  return {
    tables,
    invalidZeroTableCompletion,
    displayStatus,
    percent: invalidZeroTableCompletion ? 0 : clamp(job.percent || 0),
    running: discoveryJobLive(displayStatus)
  };
}

export function LiveScanPanel({ job, actions }: { job: DiscoveryJob | null; actions?: ReactNode }) {
  if (!job) {
    return (
      <Paper className="pii-live-empty" p="xl">
        <ThemeIcon variant="light" color="gray" size={44}>
          <IconShieldSearch size={24} />
        </ThemeIcon>
        <div>
          <Text fw={760}>No active scan yet</Text>
          <Text c="dimmed" size="sm">
            Select a data source and schema, then start a scan to watch table-by-table progress here.
          </Text>
        </div>
        {actions ? <Group gap={6} wrap="wrap" className="pii-live-board-actions">{actions}</Group> : null}
      </Paper>
    );
  }

  const { tables, invalidZeroTableCompletion, displayStatus, percent, running } = liveScanPresentation(job);

  return (
    <Paper className="pii-live-board" p="md">
        <div className="pii-live-board-head">
          <div>
            <Group gap="xs">
              <StatusBadge status={displayStatus} />
              <Text fw={780}>{invalidZeroTableCompletion ? 'Scan rejected' : running ? 'Scan in progress' : displayStatus === 'COMPLETED' ? 'Scan complete' : 'Scan status'}</Text>
            </Group>
            <Text size="sm" c="dimmed" mt={4}>
              {invalidZeroTableCompletion
                ? 'This scan had no scannable tables and cannot be treated as complete. Choose another schema and run again.'
                : job.message || 'Discovery job is queued.'}
            </Text>
          </div>
          <div className="pii-live-board-controls">
            {actions ? <Group gap={6} wrap="wrap" justify="flex-end" className="pii-live-board-actions">{actions}</Group> : null}
            <Text className="pii-live-percent">{percent}%</Text>
          </div>
        </div>
        <Progress value={percent} mt="md" radius="xl" size="lg" />
        <Group grow mt="md" gap="sm">
          <LiveStat label="Tables" value={`${job.completedTables || 0}/${job.totalTables || tables.length || 0}`} />
          <LiveStat label="Findings" value={job.findings || 0} />
          <LiveStat label="Current table" value={job.currentTable || 'None'} mono />
          <LiveStat label="Current column" value={job.currentColumn || 'None'} mono />
        </Group>
        {job.error ? <div className="pii-live-error">{job.error}</div> : null}
        <SkippedColumnsNote job={job} />
        <div className="pii-table-progress-grid">
          {tables.length ? (
            tables.map((table) => (
              <div key={table.tableName} className={`pii-table-progress-card is-${String(table.status || '').toLowerCase()}`}>
                <Group justify="space-between" gap="xs" wrap="nowrap">
                  <Text fw={760} className="pii-truncate">
                    {table.tableName}
                  </Text>
                  <StatusBadge status={table.status} />
                </Group>
                <Progress value={clamp(table.percent || 0)} size="sm" mt={8} />
                <Group justify="space-between" mt={6} gap="xs">
                  <Text size="xs" c="dimmed">
                    {table.scannedColumns || 0}/{table.totalColumns || 0} columns
                  </Text>
                  <Text size="xs" fw={760}>
                    {table.findings || 0} finding{table.findings === 1 ? '' : 's'}
                  </Text>
                </Group>
                {table.currentColumn ? (
                  <Text size="xs" c="dimmed" mt={4} className="pii-mono-line">
                    {table.currentColumn}
                  </Text>
                ) : null}
              </div>
            ))
          ) : (
            <div className="pii-live-preparing">Preparing table list...</div>
          )}
        </div>
    </Paper>
  );
}

/** Columns the scan could not read. They were checked by name only, so no finding there is not proof of no PII. */
function SkippedColumnsNote({ job }: { job: DiscoveryJob }) {
  const [open, setOpen] = useState(false);
  const count = job.skippedColumnCount || 0;
  if (!count) return null;
  const listed = job.skippedColumns || [];
  return <div className="pii-live-skipped" role="status">
    <Group justify="space-between" gap="xs" wrap="nowrap">
      <Group gap={6} wrap="nowrap">
        <IconAlertTriangle size={16} />
        <Text size="sm" c="inherit">{count} column{count === 1 ? '' : 's'} could not be sampled and {count === 1 ? 'was' : 'were'} checked by name only. Review {count === 1 ? 'it' : 'them'} by hand.</Text>
      </Group>
      {listed.length ? <Button size="compact-xs" variant="subtle" color="yellow" onClick={() => setOpen((v) => !v)}>{open ? 'Hide' : 'Show'} columns</Button> : null}
    </Group>
    {open ? <ul className="pii-live-skipped-list">
      {listed.map((c) => <li key={`${c.tableName}.${c.columnName}`}><span className="pii-mono-line">{c.tableName}.{c.columnName}</span> <span>{c.reason || 'not readable'}</span></li>)}
      {count > listed.length ? <li>and {count - listed.length} more</li> : null}
    </ul> : null}
  </div>;
}

export function ScanHistoryPanel({ history }: { history: DiscoveryJob[] }) {
  return <Paper className="pii-panel pii-history-panel" p={0}>
    <div className="pii-panel-head">
      <div><Text fw={760}>Discovery run history</Text><Text size="sm" c="dimmed">Completed and attempted scans for this source context.</Text></div>
      <Badge variant="light">{history.length} run{history.length === 1 ? '' : 's'}</Badge>
    </div>
    <div className="pii-history-list pii-history-workspace-list">
      {history.map((item) => (
        <div key={item.jobId} className="pii-history-row">
          <div className="pii-history-run-copy">
            <Text fw={720} size="sm" className="pii-mono-line">{item.jobId}</Text>
            <Text size="xs" c="dimmed">{dateTime(item.startedAt)}</Text>
          </div>
          <Text size="sm">{item.selectedTypes?.length ? `${item.selectedTypes.length} selected types` : 'All PII types'}</Text>
          <Text size="sm">{item.selectedTables?.length ? `${item.selectedTables.length} focused tables` : 'All tables'}</Text>
          <div><StatusBadge status={item.status} /><Progress value={clamp(item.percent || 0)} size="xs" mt={6} /></div>
          <Text size="sm" fw={700}>{item.findings || 0} findings</Text>
          <Text size="sm" c="dimmed">{item.completedTables || 0}/{item.totalTables || 0} tables</Text>
        </div>
      ))}
      {!history.length ? <div className="pii-empty-small">No scan history for this context.</div> : null}
    </div>
  </Paper>;
}

export function PolicyRulesWorkspace({ policy, rules, loading }: { policy: MaskingPolicy; rules: MaskingRule[]; loading: boolean }) {
  return <Paper className="pii-panel" p={0}>
    <div className="pii-panel-head">
      <div><Group gap="xs"><Text fw={780}>{policy.name}</Text><Badge variant="light">Existing policy</Badge></Group><Text size="sm" c="dimmed">Read-only policy evidence. Edit the rule set in Masking Policies.</Text></div>
      <Badge variant="light">{rules.length} rule{rules.length === 1 ? '' : 's'}</Badge>
    </div>
    {loading ? <div className="pii-empty-state"><Loader size="sm" /><Text>Loading policy rules...</Text></div> : rules.length ? <div className="pii-policy-rule-list">
      <div className="pii-policy-rule-head"><span>Table</span><span>Column</span><span>Mask function</span><span>Parameters</span></div>
      {rules.map((rule) => <div className="pii-policy-rule-row" key={rule.id}>
        <Text size="sm" fw={700} className="pii-mono-line">{rule.tableName}</Text>
        <Text size="sm" fw={760} className="pii-mono-line">{rule.columnName}</Text>
        <Badge variant="light">{rule.function}</Badge>
        <Text size="xs" c="dimmed" className="pii-mono-line">{[rule.param1, rule.param2].filter(Boolean).join(' / ') || 'No parameters'}</Text>
      </div>)}
    </div> : <div className="pii-empty-state"><ThemeIcon variant="light" color="gray" size={40}><IconShieldSearch size={22} /></ThemeIcon><div><Text fw={760}>Policy has no rules</Text><Text size="sm" c="dimmed">Add rules in Masking Policies or select another policy.</Text></div></div>}
  </Paper>;
}

export function FindingsTable({
  rows,
  functions,
  updating,
  canManage,
  onUpdate
}: {
  rows: DiscoveryFinding[];
  functions: string[];
  updating: boolean;
  canManage: boolean;
  onUpdate: (id: number, body: Record<string, string | null>) => void;
}) {
  if (!rows.length) {
    return (
      <div className="pii-empty-state">
        <ThemeIcon variant="light" color="gray" size={40}>
          <IconSearch size={22} />
        </ThemeIcon>
        <div>
          <Text fw={760}>No findings match this view</Text>
          <Text c="dimmed" size="sm">
            Run a scan or loosen the current table, type, status, or search filters.
          </Text>
        </div>
      </div>
    );
  }
  return (
    <div className="pii-table-wrap">
      <Table verticalSpacing="sm" horizontalSpacing="md" highlightOnHover>
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Column</Table.Th>
            <Table.Th>Type</Table.Th>
            <Table.Th>PII</Table.Th>
            <Table.Th>Confidence</Table.Th>
            <Table.Th>Mask</Table.Th>
            <Table.Th>Params</Table.Th>
            <Table.Th>Sample</Table.Th>
            <Table.Th>Status</Table.Th>
            <Table.Th>Decision</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {rows.map((row) => (
            <Table.Tr key={row.id}>
              <Table.Td>
                <Text size="sm" fw={760}>
                  <span className="pii-mono-muted">{row.tableName}</span>.{row.columnName}
                </Text>
              </Table.Td>
              <Table.Td className="pii-mono-muted">{row.dataType || '-'}</Table.Td>
              <Table.Td>
                <Badge color="blue" variant="light">
                  {row.piiType}
                </Badge>
              </Table.Td>
              <Table.Td>
                <Confidence value={row.confidence} />
              </Table.Td>
              <Table.Td>
                {canManage ? (
                  <Select
                    size="xs"
                    data={compatibleFunctions(functions, row.dataType, row.suggestedFunction)}
                    value={row.suggestedFunction || null}
                    onChange={(value) => {
                      if (!canManage || !value) return;
                      const params = defaultMaskParamsForMap(value, row.piiType);
                      onUpdate(row.id, {
                        suggestedFunction: value,
                        suggestedParam1: params.param1,
                        suggestedParam2: params.param2
                      });
                    }}
                    searchable
                    disabled={updating}
                    w={170}
                  />
                ) : <Text size="sm">{row.suggestedFunction || 'Not configured'}</Text>}
              </Table.Td>
              <Table.Td>
                {canManage ? (
                  <ParamEditors
                    columns={siblingColumns(rows, row.tableName, row.columnName)}
                    fn={row.suggestedFunction}
                    param1={row.suggestedParam1 ?? ''}
                    param2={row.suggestedParam2 ?? ''}
                    onParam={(n, value) => {
                      if (!canManage) return;
                      onUpdate(row.id, n === 1 ? { suggestedParam1: value } : { suggestedParam2: value });
                    }}
                  />
                ) : <Text size="xs" c="dimmed">{[row.suggestedParam1, row.suggestedParam2].filter(Boolean).join(' / ') || 'No parameters'}</Text>}
              </Table.Td>
              <Table.Td className="pii-mono-muted"><SamplePreview available={row.sampleAvailable} label={`${row.tableName}.${row.columnName}`} load={canManage ? () => revealFindingSample(row.id) : undefined} /></Table.Td>
              <Table.Td>
                <StatusBadge status={row.status} />
              </Table.Td>
              <Table.Td>
                {canManage ? (
                  <Group gap={6} wrap="nowrap">
                    <Button size="xs" variant="light" onClick={() => { if (canManage) onUpdate(row.id, { status: 'APPROVED' }); }}>
                      Approve
                    </Button>
                    <Button size="xs" variant="subtle" color="red" onClick={() => { if (canManage) onUpdate(row.id, { status: 'REJECTED' }); }}>
                      Not PII
                    </Button>
                  </Group>
                ) : null}
              </Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </div>
  );
}

export function ColumnReviewPanel({
  selectedTable,
  tableOptions,
  onTableChange,
  rows,
  loading,
  piiTypes,
  functions,
  manualDrafts,
  setManualDrafts,
  onUpdate,
  onManual,
  manualPending,
  canManage,
  revealSample
}: {
  selectedTable: string | null;
  tableOptions: Array<{ value: string; label: string }>;
  onTableChange: (value: string | null) => void;
  rows: DiscoveryColumnReviewRow[];
  loading: boolean;
  piiTypes: string[];
  functions: string[];
  manualDrafts: Record<string, ManualDraft>;
  setManualDrafts: (updater: (current: Record<string, ManualDraft>) => Record<string, ManualDraft>) => void;
  onUpdate: (id: number, body: Record<string, string | null>) => void;
  onManual: (row: DiscoveryColumnReviewRow, draft: ManualDraft) => void;
  manualPending: boolean;
  canManage: boolean;
  /** Audited read of one redacted value for a column. */
  revealSample?: (tableName: string, columnName: string) => Promise<string | null>;
}) {
  const piiOptions = piiTypes.map((type) => ({ value: type, label: type }));
  return (
    <Paper className="pii-panel" p={0}>
      <div className="pii-panel-head">
        <div>
          <Text fw={760}>Full column review</Text>
          <Text size="sm" c="dimmed">
            Review every column in one table, including columns that were not automatically flagged.
          </Text>
        </div>
        <Select
          placeholder="Pick one table"
          data={tableOptions}
          value={selectedTable}
          onChange={onTableChange}
          searchable
          clearable
          w={260}
        />
      </div>
      {!selectedTable ? (
        <div className="pii-empty-state">
          <ThemeIcon variant="light" color="gray" size={40}>
            <IconDatabase size={22} />
          </ThemeIcon>
          <div>
            <Text fw={760}>Pick a table</Text>
            <Text c="dimmed" size="sm">
              Column review is intentionally table-level so manual PII decisions stay precise.
            </Text>
          </div>
        </div>
      ) : loading ? (
        <div className="pii-empty-state">
          <Loader size="sm" />
          <Text>Loading columns...</Text>
        </div>
      ) : (
        <div className="pii-table-wrap">
          <Table verticalSpacing="sm" horizontalSpacing="md" highlightOnHover>
            <Table.Thead>
              <Table.Tr>
                <Table.Th>Column</Table.Th>
                <Table.Th>Type</Table.Th>
                <Table.Th>PII type</Table.Th>
                <Table.Th>Mask</Table.Th>
                <Table.Th>Params</Table.Th>
                <Table.Th>Sample</Table.Th>
                <Table.Th>Status</Table.Th>
                <Table.Th>Action</Table.Th>
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              {rows.map((row, index) => {
                const key = reviewKey(row, index);
                const hasFinding = Boolean(row.classificationId);
                const initialFunction = row.suggestedFunction || defaultFunctionForPii(row.piiType || 'MANUAL_PII');
                const initialParams = defaultMaskParamsForMap(initialFunction, row.piiType || 'MANUAL_PII');
                const draft = manualDrafts[key] || {
                  piiType: row.piiType || 'MANUAL_PII',
                  suggestedFunction: initialFunction,
                  suggestedParam1: row.suggestedParam1 ?? initialParams.param1 ?? '',
                  suggestedParam2: row.suggestedParam2 ?? initialParams.param2 ?? ''
                };
                const setDraft = (patch: Partial<ManualDraft>) => {
                  if (!canManage) return;
                  setManualDrafts((current) => ({
                    ...current,
                    [key]: { ...draft, ...patch }
                  }));
                };
                return (
                  <Table.Tr key={key}>
                    <Table.Td>
                      <Text fw={760}>{row.columnName}</Text>
                      {row.nullable ? (
                        <Text size="xs" c="dimmed">
                          nullable
                        </Text>
                      ) : null}
                    </Table.Td>
                    <Table.Td className="pii-mono-muted">{row.dataType || '-'}</Table.Td>
                    <Table.Td>
                      {hasFinding ? (
                        <Badge color="blue" variant="light">
                          {row.piiType}
                        </Badge>
                      ) : canManage ? (
                        <Select
                          size="xs"
                          data={piiOptions}
                          value={draft.piiType}
                          onChange={(value) => {
                            const piiType = value || 'MANUAL_PII';
                            const suggestedFunction = defaultFunctionForPii(piiType);
                            const params = defaultMaskParamsForMap(suggestedFunction, piiType);
                            setDraft({
                              piiType,
                              suggestedFunction,
                              suggestedParam1: params.param1 || '',
                              suggestedParam2: params.param2 || ''
                            });
                          }}
                          searchable
                          w={160}
                        />
                      ) : <Text size="sm" c="dimmed">Not classified</Text>}
                    </Table.Td>
                    <Table.Td>
                      {canManage ? (
                        <Select
                          size="xs"
                          data={compatibleFunctions(functions, row.dataType, hasFinding ? row.suggestedFunction : draft.suggestedFunction)}
                          value={hasFinding ? row.suggestedFunction || null : draft.suggestedFunction}
                          onChange={(value) => {
                            if (!canManage || !value) return;
                            if (hasFinding && row.classificationId) {
                              const params = defaultMaskParamsForMap(value, row.piiType);
                              onUpdate(row.classificationId, {
                                suggestedFunction: value,
                                suggestedParam1: params.param1,
                                suggestedParam2: params.param2
                              });
                            }
                            else {
                              const params = defaultMaskParamsForMap(value, draft.piiType);
                              setDraft({ suggestedFunction: value, suggestedParam1: value === 'ADDRESS_IN' ? suggestIndianAddressPart(row.columnName) : params.param1 || '', suggestedParam2: value === 'ADDRESS_IN' ? `SOURCE=${row.columnName}` : params.param2 || '' });
                            }
                          }}
                          searchable
                          w={170}
                        />
                      ) : <Text size="sm">{row.suggestedFunction || 'Not configured'}</Text>}
                    </Table.Td>
                    <Table.Td>
                      {canManage ? (
                        hasFinding && row.classificationId ? (
                          <ParamEditors
                            columns={siblingColumns(rows, row.tableName, row.columnName)}
                            fn={row.suggestedFunction}
                            param1={row.suggestedParam1 || ''}
                            param2={row.suggestedParam2 || ''}
                            onParam={(n, value) => {
                              if (!canManage) return;
                              onUpdate(row.classificationId as number, n === 1 ? { suggestedParam1: value } : { suggestedParam2: value });
                            }}
                          />
                        ) : (
                          <ParamEditors
                            columns={siblingColumns(rows, row.tableName, row.columnName)}
                            fn={draft.suggestedFunction}
                            param1={draft.suggestedParam1}
                            param2={draft.suggestedParam2}
                            onParam={(n, value) => setDraft(n === 1 ? { suggestedParam1: value } : { suggestedParam2: value })}
                          />
                        )
                      ) : <Text size="xs" c="dimmed">{[row.suggestedParam1, row.suggestedParam2].filter(Boolean).join(' / ') || 'No parameters'}</Text>}
                    </Table.Td>
                    <Table.Td className="pii-mono-muted"><SamplePreview available={row.sampleAvailable} label={`${row.tableName}.${row.columnName}`} load={canManage && revealSample ? () => revealSample(row.tableName, row.columnName) : undefined} /></Table.Td>
                    <Table.Td>
                      <StatusBadge status={row.status || (hasFinding ? 'SUGGESTED' : 'NOT_PII')} />
                    </Table.Td>
                    <Table.Td>
                      {canManage && hasFinding && row.classificationId ? (
                        <Group gap={6} wrap="nowrap">
                          <Button size="xs" variant="light" onClick={() => { if (canManage) onUpdate(row.classificationId as number, { status: 'APPROVED' }); }}>
                            Approve
                          </Button>
                          <Button
                            size="xs"
                            variant="subtle"
                            color="red"
                            onClick={() => { if (canManage) onUpdate(row.classificationId as number, { status: 'REJECTED' }); }}
                          >
                            Not PII
                          </Button>
                        </Group>
                      ) : canManage ? (
                        <Button size="xs" loading={manualPending} onClick={() => { if (canManage) onManual(row, draft); }}>
                          Mark PII
                        </Button>
                      ) : null}
                    </Table.Td>
                  </Table.Tr>
                );
              })}
            </Table.Tbody>
          </Table>
        </div>
      )}
    </Paper>
  );
}

// Presentation privacy only: the existing discovery.read API still supplies samples.
// Never persist reveal state, and reset it when the sample or scope changes.
/** Reads the stored redacted sample of a finding. Every call is audited server-side. */
export function revealFindingSample(id: number) {
  return apiPost<{ sampleValue?: string | null }>(`/api/discovery/classifications/${id}/sample`, {}).then((r) => r.sampleValue ?? null);
}

/** Reads one live redacted value of a column. Every call is audited server-side. */
export function revealColumnSample(dataSourceId: number, schema: string | null | undefined, tableName: string, columnName: string) {
  const query = schema ? `?schema=${encodeURIComponent(schema)}` : '';
  return apiPost<{ sampleValue?: string | null }>(`/api/discovery/column-sample/${dataSourceId}${query}`, { tableName, columnName })
    .then((r) => r.sampleValue ?? null);
}

function SamplePreview({ available, label, load }: { available?: boolean | null; label: string; load?: () => Promise<string | null> }) {
  const [state, setState] = useState<{ open: boolean; loading: boolean; loaded: boolean; value: string | null; error: string | null }>(
    { open: false, loading: false, loaded: false, value: null, error: null });
  if (!available || !load) return null;
  const toggle = async () => {
    if (state.open) { setState((current) => ({ ...current, open: false })); return; }
    if (state.loaded) { setState((current) => ({ ...current, open: true })); return; }
    setState({ open: true, loading: true, loaded: false, value: null, error: null });
    try {
      const value = await load();
      setState({ open: true, loading: false, loaded: true, value, error: null });
    } catch (error) {
      setState({ open: true, loading: false, loaded: false, value: null, error: error instanceof Error ? error.message : 'Sample could not be read' });
    }
  };
  return <div>
    <Tooltip label="Samples are redacted, and each reveal is recorded in the audit log">
      <Button size="compact-xs" variant="subtle" color="gray" aria-label={`${state.open ? 'Hide' : 'Reveal'} sample for ${label}`} onClick={toggle}>{state.open ? 'Hide sample' : 'Reveal sample'}</Button>
    </Tooltip>
    {state.open ? <Text size="xs" c={state.error ? 'red' : 'dimmed'} style={{ overflowWrap: 'anywhere', maxHeight: 100, overflow: 'auto' }}>{state.loading ? 'Reading sample...' : state.error || state.value || 'No value'}</Text> : null}
  </div>;
}

/** Scanner evidence and object kind under a finding's type. */
function FindingEvidence({ evidence, objectType }: { evidence?: string | null; objectType?: string | null }) {
  const nonTable = objectType && objectType !== 'TABLE';
  if (!evidence && !nonTable) return null;
  return <Group gap={4} mt={2} wrap="wrap">
    {nonTable ? <Tooltip multiline w={260} label="Views and synonyms are reviewed but never get masking rules; mask the base table columns."><Badge size="xs" variant="outline" color="gray">{objectType?.toLowerCase().replace('_', ' ')}</Badge></Tooltip> : null}
    {evidence ? <Tooltip multiline w={320} label={evidence}><Text size="xs" c="dimmed" lineClamp={1} style={{ maxWidth: 260, cursor: 'help' }}>{evidence.split('; ')[0]}</Text></Tooltip> : null}
  </Group>;
}

export function FindingsWorkspaceTable({
  rows,
  functions,
  updating,
  canManage,
  onUpdate,
  selectedIds,
  onSelect
}: {
  rows: DiscoveryFinding[];
  functions: string[];
  updating: boolean;
  canManage: boolean;
  onUpdate: (id: number, body: Record<string, string | null>) => void;
  selectedIds: number[];
  onSelect: (id: number, checked: boolean) => void;
}) {
  const [expandedStructured, setExpandedStructured] = useState<Set<number>>(() => new Set());
  const [editing, setEditing] = useState<{
    row: DiscoveryFinding;
    structuredSelector?: string;
    logicalLabel?: string;
    piiType: string;
    fn: string;
    param1: string;
    param2: string;
  } | null>(null);

  if (!rows.length) {
    return <div className="pii-empty-state"><ThemeIcon variant="light" color="gray" size={40}><IconSearch size={22} /></ThemeIcon><div><Text fw={760}>No findings match this view</Text><Text c="dimmed" size="sm">Run a scan or loosen the current table, type, status, or search filters.</Text></div></div>;
  }

  const openEditor = (row: DiscoveryFinding) => {
    if (!canManage) return;
    setEditing({
      row,
      piiType: row.piiType,
      fn: row.suggestedFunction || defaultFunctionForPii(row.piiType),
      param1: row.suggestedParam1 || (row.suggestedFunction === 'ADDRESS_IN' ? suggestIndianAddressPart(row.columnName) : ''),
      param2: row.suggestedParam2 || (row.suggestedFunction === 'ADDRESS_IN' ? `SOURCE=${row.columnName}` : '')
    });
  };

  const openStructuredEditor = (row: DiscoveryFinding, field: StructuredReviewField) => {
    if (!canManage) return;
    setEditing({
      row,
      structuredSelector: field.selector,
      logicalLabel: field.label,
      piiType: field.piiType,
      fn: field.suggestedFunction || defaultFunctionForPii(field.piiType),
      param1: field.suggestedParam1 || '',
      param2: field.suggestedParam2 || ''
    });
  };

  const toggleStructured = (id: number) => {
    setExpandedStructured((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  return <>
    <div className="pii-review-list pii-findings-list">
      <div className="pii-review-list-head"><span>Table</span><span>Column</span><span>Classification</span><span>Masking</span><span>Status</span><span>Decision</span></div>
      {rows.map((row) => {
        const structuredFields = parseStructuredReview(row.structuredReview, row.logicalPaths, row.status);
        const isStructured = Boolean(row.contentFormat && structuredFields.length);
        const structuredOpen = expandedStructured.has(row.id);
        const structuredCounts = countStructuredStatuses(structuredFields);
        const rowStatus = String(row.status || '').toUpperCase();
        const manual = String(row.origin || '').toUpperCase() === 'MANUAL';
        return <Fragment key={row.id}>
        <div className="pii-review-list-row">
          <Group gap="xs" wrap="nowrap">
            {canManage && !row.contentFormat && !row.pathReviewRequired ? <Checkbox aria-label={`Select ${row.tableName}.${row.columnName}`} checked={selectedIds.includes(row.id)} disabled={updating} onChange={(event) => onSelect(row.id, event.currentTarget.checked)} /> : null}
            <Text size="sm" fw={700} className="pii-review-table" title={row.tableName}>{row.tableName}</Text>
          </Group>
          <div className="pii-review-primary">
            <Text size="sm" fw={760} className="pii-review-column" title={row.columnName}>{row.columnName}</Text>
            <Text size="xs" c="dimmed">{row.dataType || 'type unknown'}</Text>
            {row.reviewedAt && <Tooltip multiline w={320} label={`Imported by ${row.reviewedBy || 'reviewer'} at ${new Date(row.reviewedAt).toLocaleString()}${row.reviewNote ? ` — ${row.reviewNote}` : ''}`}><Text size="xs" c="dimmed">Spreadsheet reviewed{row.reviewNote ? `: ${row.reviewNote.slice(0, 60)}` : ''}</Text></Tooltip>}
            <SamplePreview key={`${row.id}:${row.discoveredAt || ''}`} available={row.sampleAvailable} label={`${row.tableName}.${row.columnName}`} load={canManage ? () => revealFindingSample(row.id) : undefined} />
            {row.contentFormat ? <Group gap={5} wrap="wrap" className="pii-structured-evidence">
              <Badge size="xs" variant="light" color={row.pathReviewRequired ? 'yellow' : 'teal'}>{row.contentFormat}</Badge>
              {structuredFields.length ? <Button
                size="compact-xs"
                variant="subtle"
                leftSection={structuredOpen ? <IconChevronDown size={13} /> : <IconChevronRight size={13} />}
                onClick={() => toggleStructured(row.id)}
              >
                {structuredFields.length} logical field{structuredFields.length === 1 ? '' : 's'}
              </Button> : <Text size="xs" c="dimmed">Structured leaves inspected</Text>}
            </Group> : null}
          </div>
          <div><Group gap={6} wrap="nowrap"><Badge color={rowStatus === 'REJECTED' && !isStructured ? 'gray' : isStructured ? 'teal' : 'blue'} variant="light" td={rowStatus === 'REJECTED' && !isStructured ? 'line-through' : undefined}>{isStructured ? 'STRUCTURED DATA' : row.piiType}</Badge>{manual ? <Tooltip label="Marked by a reviewer, not found by the scanner"><Badge size="xs" color="gray" variant="outline">manual</Badge></Tooltip> : null}</Group><Confidence value={row.confidence} /><FindingEvidence evidence={row.evidence} objectType={row.objectType} /></div>
          <div className="pii-review-mask">{isStructured ? <><Text size="sm" fw={700}>Configured by logical field</Text><Text size="xs" c="dimmed">Expand to review {structuredFields.length} independent rules</Text></> : rowStatus === 'REJECTED' ? <><Text size="sm" fw={700} c="dimmed">Not masked</Text><Text size="xs" c="dimmed">Approve to mask{row.suggestedFunction ? ` with ${row.suggestedFunction}` : ''}</Text></> : <><Text size="sm" fw={700}>{row.suggestedFunction || 'Not configured'}</Text><Text size="xs" c="dimmed" truncate="end">{[row.suggestedParam1, row.suggestedParam2].filter(Boolean).join(' / ') || 'No parameters'}</Text>{canManage ? <Button size="compact-xs" variant="subtle" onClick={() => openEditor(row)}>Configure</Button> : null}</>}</div>
          <div><StatusIcon status={row.status} />{row.pathReviewRequired ? <Tooltip label="Review the detected leaf paths. Approval compiles them into one path-aware masking rule."><Badge mt={4} size="xs" color="yellow" variant="light">Path review</Badge></Tooltip> : null}</div>
          {canManage && !row.contentFormat && !row.pathReviewRequired ? (
            <Group gap={5} wrap="nowrap" justify="flex-end">
              <Tooltip label={isStructured ? 'Approve every logical field' : rowStatus === 'APPROVED' ? 'Already approved' : 'Approve as PII'}><ActionIcon aria-label={`Approve ${row.tableName}.${row.columnName} as PII`} variant="light" color="green" disabled={updating || (!isStructured && rowStatus === 'APPROVED')} onClick={() => { if (canManage) onUpdate(row.id, { status: 'APPROVED' }); }}><IconCircleCheck size={17} /></ActionIcon></Tooltip>
              <Tooltip multiline w={240} label={isStructured ? 'Reject every logical field' : rowStatus === 'REJECTED' ? 'Already marked not PII' : manual ? 'Remove your PII mark; the column goes back to not classified' : 'Mark as not PII'}><ActionIcon aria-label={`Mark ${row.tableName}.${row.columnName} as not PII`} variant="subtle" color="red" disabled={updating || (!isStructured && rowStatus === 'REJECTED')} onClick={() => { if (canManage) onUpdate(row.id, { status: 'REJECTED' }); }}><IconX size={17} /></ActionIcon></Tooltip>
            </Group>
          ) : canManage && structuredFields.length ? <Button size="compact-xs" variant="light" aria-label="Review fields" onClick={() => toggleStructured(row.id)}>Review</Button> : <span />}
        </div>
        {structuredOpen && structuredFields.length ? <div className="pii-structured-path-panel">
          <div className="pii-structured-path-head">
            <div>
              <Text size="sm" fw={760}>Logical fields inside {row.columnName}</Text>
              <Text size="xs" c="dimmed">The physical column is only a container. Review and configure every logical field independently.</Text>
            </div>
            <Group gap={6}>
              <Badge color="green" variant="light">{structuredCounts.approved} approved</Badge>
              <Badge color="red" variant="light">{structuredCounts.rejected} not PII</Badge>
              <Badge color="yellow" variant="light">{structuredCounts.suggested} to review</Badge>
            </Group>
          </div>
          <div className="pii-structured-path-grid">
            {structuredFields.map((field) => {
              const fn = field.suggestedFunction || defaultFunctionForPii(field.piiType);
              return <div className="pii-structured-path-row" key={`${row.id}-${field.selector}-${field.piiType}`}>
                <div>
                  <Text size="sm" fw={720}>{field.label}</Text>
                  <Text size="xs" c="dimmed" className="pii-mono-muted" title={field.selector}>{field.selector}</Text>
                </div>
                <Badge size="sm" color="blue" variant="light">{field.piiType}</Badge>
                <div>
                  <Text size="sm" fw={700}>{fn}</Text>
                  <Text size="xs" c="dimmed">{[field.suggestedParam1, field.suggestedParam2].filter(Boolean).join(' / ') || 'Default parameters'}</Text>
                  {canManage ? <Button size="compact-xs" variant="subtle" onClick={() => openStructuredEditor(row, field)}>Configure</Button> : null}
                </div>
                <Group gap={5} wrap="nowrap">
                  <StatusIcon status={field.status} />
                  <Text size="xs" fw={650}>{field.status === 'REJECTED' ? 'NOT PII' : field.status}</Text>
                </Group>
                {canManage ? <Group gap={5} wrap="nowrap" justify="flex-end">
                  <Tooltip label={`Approve ${field.label} as PII`}><ActionIcon aria-label={`Approve ${field.label} as PII`} variant="light" color="green" disabled={updating} onClick={() => onUpdate(row.id, { structuredSelector: field.selector, status: 'APPROVED' })}><IconCircleCheck size={17} /></ActionIcon></Tooltip>
                  <Tooltip label={`Mark ${field.label} as not PII`}><ActionIcon aria-label={`Mark ${field.label} as not PII`} variant="subtle" color="red" disabled={updating} onClick={() => onUpdate(row.id, { structuredSelector: field.selector, status: 'REJECTED' })}><IconX size={17} /></ActionIcon></Tooltip>
                </Group> : <span />}
              </div>;
            })}
          </div>
        </div> : null}
        </Fragment>;
      })}
    </div>

    <Modal
      opened={canManage && Boolean(editing)}
      onClose={() => setEditing(null)}
      title={editing
        ? editing.structuredSelector
          ? `Configure ${editing.logicalLabel || editing.piiType}`
          : `Configure ${editing.row.tableName}.${editing.row.columnName}`
        : 'Configure masking'}
      size="md"
      centered
      zIndex={420}
    >
      {editing ? <Stack gap="sm">
        {editing.structuredSelector ? <div className="pii-structured-editor-context">
          <Text size="xs" c="dimmed">Logical field in {editing.row.tableName}.{editing.row.columnName}</Text>
          <Text size="sm" fw={700}>{editing.structuredSelector}</Text>
          <Badge mt={6} color="blue" variant="light">{editing.piiType}</Badge>
        </div> : null}
        <MaskingFunctionPicker
          functions={functions}
          dataType={editing.row.dataType}
          piiType={editing.piiType}
          value={editing.fn}
          onChange={(value) => {
            const params = defaultMaskParamsForMap(value, editing.piiType);
            setEditing((current) => current ? { ...current, fn: value, param1: value === 'ADDRESS_IN' ? suggestIndianAddressPart(current.row.columnName) : params.param1 || '', param2: value === 'ADDRESS_IN' ? `SOURCE=${current.row.columnName}` : params.param2 || '' } : current);
          }}
        />
        {editing.fn === 'ADDRESS_IN' && !editing.structuredSelector && <AddressGroupEditor anchor={editing.row} onSaved={()=>setEditing(null)} />}
        <ParamEditors
          columns={siblingColumns(rows, editing.row.tableName, editing.fn === 'ADDRESS_IN' ? undefined : editing.row.columnName)}
          fn={editing.fn}
          param1={editing.param1}
          param2={editing.param2}
          onParam={(n, value) => setEditing((current) => current ? { ...current, [n === 1 ? 'param1' : 'param2']: value } : current)}
        />
        <Group justify="flex-end"><Button variant="default" onClick={() => setEditing(null)}>Discard</Button><Button loading={updating} disabled={!canManage || invalidIndianAddressKey(editing.fn, editing.param2)} onClick={() => {
          if (!canManage) return;
          onUpdate(editing.row.id, {
            ...(editing.structuredSelector ? { structuredSelector: editing.structuredSelector } : {}),
            suggestedFunction: editing.fn,
            suggestedParam1: editing.param1 || (editing.fn === 'ADDRESS_IN' ? suggestIndianAddressPart(editing.row.columnName) : null),
            suggestedParam2: editing.param2 || null
          });
          setEditing(null);
        }}>Apply rule</Button></Group>
      </Stack> : null}
    </Modal>
  </>;
}

function parseStructuredPaths(logicalPaths?: string | null) {
  if (!logicalPaths) return [];
  const paths: Array<{ selector: string; piiType: string; label: string }> = [];
  const token = /(?:^|;\s*)(.+?)\s+\[([A-Z0-9_]+)](?=;|$)/g;
  for (const match of logicalPaths.matchAll(token)) {
    const selector = match[1].trim();
    const piiType = match[2].trim();
    const tail = selector.split('/').pop()?.replace(/\[(?:\d+|\*)]/g, '').replace(/^@/, '') || selector;
    paths.push({ selector, piiType, label: tail });
  }
  return paths;
}

type StructuredReviewField = {
  selector: string;
  piiType: string;
  confidence: number;
  sampleValue?: string | null;
  status: string;
  suggestedFunction: string;
  suggestedParam1?: string | null;
  suggestedParam2?: string | null;
  label: string;
};

function structuredFieldLabel(selector: string) {
  return selector.split('/').pop()?.replace(/\[(?:\d+|\*)]/g, '').replace(/^@/, '') || selector;
}

function parseStructuredReview(
  structuredReview?: string | null,
  logicalPaths?: string | null,
  inheritedStatus?: string | null
): StructuredReviewField[] {
  if (structuredReview) {
    try {
      const parsed = JSON.parse(structuredReview) as Array<Partial<StructuredReviewField>>;
      if (Array.isArray(parsed)) {
        return parsed
          .filter((field) => typeof field.selector === 'string' && typeof field.piiType === 'string')
          .map((field) => ({
            selector: field.selector as string,
            piiType: field.piiType as string,
            confidence: Number.isFinite(Number(field.confidence)) ? Number(field.confidence) : 0,
            sampleValue: field.sampleValue ?? null,
            status: String(field.status || 'SUGGESTED').toUpperCase(),
            suggestedFunction: String(field.suggestedFunction || defaultFunctionForPii(field.piiType as string)),
            suggestedParam1: field.suggestedParam1 ?? null,
            suggestedParam2: field.suggestedParam2 ?? null,
            label: structuredFieldLabel(field.selector as string)
          }));
      }
    } catch {
      // Older findings are upgraded by the backend; keep this fallback for an in-flight response.
    }
  }

  return parseStructuredPaths(logicalPaths).map((field) => {
    const fn = defaultFunctionForPii(field.piiType);
    const params = defaultMaskParamsForMap(fn, field.piiType);
    return {
      ...field,
      confidence: 0,
      status: String(inheritedStatus || 'SUGGESTED').toUpperCase(),
      suggestedFunction: fn,
      suggestedParam1: params.param1 ?? null,
      suggestedParam2: params.param2 ?? null,
      sampleValue: null
    };
  });
}

function countStructuredStatuses(fields: StructuredReviewField[]) {
  return fields.reduce((counts, field) => {
    if (field.status === 'APPROVED') counts.approved += 1;
    else if (field.status === 'REJECTED') counts.rejected += 1;
    else counts.suggested += 1;
    return counts;
  }, { approved: 0, rejected: 0, suggested: 0 });
}

export function ColumnReviewWorkspace({
  selectedTable,
  tableOptions,
  onTableChange,
  rows,
  loading,
  piiTypes,
  functions,
  manualDrafts,
  setManualDrafts,
  onUpdate,
  onManual,
  manualPending,
  onReviewStructured,
  canManage,
  revealSample
}: {
  selectedTable: string | null;
  tableOptions: Array<{ value: string; label: string }>;
  onTableChange: (value: string | null) => void;
  rows: DiscoveryColumnReviewRow[];
  loading: boolean;
  piiTypes: string[];
  functions: string[];
  manualDrafts: Record<string, ManualDraft>;
  setManualDrafts: (updater: (current: Record<string, ManualDraft>) => Record<string, ManualDraft>) => void;
  onUpdate: (id: number, body: Record<string, string | null>) => void;
  onManual: (row: DiscoveryColumnReviewRow, draft: ManualDraft) => void;
  manualPending: boolean;
  onReviewStructured: (row: DiscoveryColumnReviewRow) => void;
  canManage: boolean;
  /** Audited read of one redacted value for a column. */
  revealSample?: (tableName: string, columnName: string) => Promise<string | null>;
}) {
  const [editing, setEditing] = useState<{ key: string; row: DiscoveryColumnReviewRow; draft: ManualDraft; hasFinding: boolean } | null>(null);
  const [addressCountry, setAddressCountry] = useState<string | null>(null);
  const [addressKey, setAddressKey] = useState<string | null>(null);
  const addressSuggestions = rows.flatMap((row, index) => {
    if (row.contentFormat || row.pathReviewRequired) return [];
    const match = row.columnName.toLowerCase().match(/^(?:(home|billing|shipping|mailing|residential)_)?(full_address|fulladdress|address|address_line_?1|address_?line1|line1|street_address|address_line_?2|address_?line2|line2|city|state|pin|pincode|pin_code|zip|zipcode|postal_code|country)$/);
    if (!match) return [];
    const name = match[2];
    const part = /line_?2|line2/.test(name) ? 'LINE2' : /line_?1|line1|street/.test(name) ? 'LINE1'
      : /^(pin|zip|postal)/.test(name) ? (addressCountry === 'IN' ? 'PIN' : 'ZIP')
      : ['city', 'state', 'country'].includes(name) ? name.toUpperCase() : 'FULL';
    return [{ row, index, part, group: match[1] || 'address' }];
  });
  const piiOptions = piiTypes.map((type) => ({ value: type, label: type }));

  const openEditor = (row: DiscoveryColumnReviewRow, index: number) => {
    if (!canManage) return;
    const key = reviewKey(row, index);
    const hasFinding = Boolean(row.classificationId);
    const piiType = row.piiType || 'MANUAL_PII';
    const fn = row.suggestedFunction || defaultFunctionForPii(piiType);
    const params = defaultMaskParamsForMap(fn, piiType);
    setEditing({
      key,
      row,
      hasFinding,
      draft: manualDrafts[key] || {
        piiType,
        suggestedFunction: fn,
        suggestedParam1: row.suggestedParam1 || (fn === 'ADDRESS_IN' ? suggestIndianAddressPart(row.columnName) : params.param1 || ''),
        suggestedParam2: row.suggestedParam2 || (fn === 'ADDRESS_IN' ? `SOURCE=${row.columnName}` : params.param2 || '')
      }
    });
  };

  return <Paper className="pii-panel" p={0}>
    <div className="pii-panel-head">
      <div><Text fw={760}>Full column review</Text><Text size="sm" c="dimmed">Review every column in one table. Detailed PII and masking parameters open only when needed.</Text></div>
      <Select aria-label="Column review table" placeholder="Pick one table" data={tableOptions} value={selectedTable} onChange={onTableChange} searchable clearable w={280} />
    </div>
    {canManage && !loading && addressSuggestions.length > 0 && <details style={{ padding: '8px 16px' }}>
      <summary>Suggested address groups · {addressSuggestions.length} fields</summary>
      <Stack gap="xs" mt="xs">
        <Text size="xs" c="dimmed">Suggestions use column names only. Confirm the country and a shared address identity; customer ID is unsuitable when a customer has several addresses. Review each rule before saving. Use identical key values and group names in related tables.</Text>
        <Group grow><Select label="Address country" data={[{ value: 'IN', label: 'India' }, { value: 'US', label: 'United States' }]} value={addressCountry} onChange={setAddressCountry} />
          <Select label="Shared address identity" searchable clearable data={rows.map(row => row.columnName)} value={addressKey} onChange={setAddressKey} /></Group>
        <Group gap="xs">{addressSuggestions.map(({ row, index, part, group }) => <Button key={row.columnName} size="compact-xs" variant="light"
          disabled={!addressCountry || !addressKey || !rows.some(candidate => candidate.columnName === addressKey) || manualPending}
          onClick={() => setEditing({ key: reviewKey(row, index), row, hasFinding: Boolean(row.classificationId), draft: {
            piiType: row.piiType || 'ADDRESS', suggestedFunction: addressCountry === 'IN' ? 'ADDRESS_IN' : 'ADDRESS_US',
            suggestedParam1: part, suggestedParam2: `KEY=${addressKey}${addressCountry === 'IN' ? `;GROUP=${group}` : ''}`
          } })}>Review {row.columnName} · {part} · {group}</Button>)}</Group>
        {addressCountry === 'US' && <Text size="xs" c="dimmed">For separate US home/billing groups, choose distinct address identity values or configure separate policy salts.</Text>}
      </Stack>
    </details>}
    {!selectedTable ? <div className="pii-empty-state"><ThemeIcon variant="light" color="gray" size={40}><IconDatabase size={22} /></ThemeIcon><div><Text fw={760}>Pick a table</Text><Text c="dimmed" size="sm">Choose one table to review all columns and add precise manual classifications.</Text></div></div>
      : loading ? <div className="pii-empty-state"><Loader size="sm" /><Text>Loading columns...</Text></div>
        : <div className="pii-review-list pii-column-review-list">
          <div className="pii-review-list-head"><span>Column</span><span>Classification</span><span>Masking</span><span>Status</span><span>Action</span></div>
          {rows.map((row, index) => {
            const hasFinding = Boolean(row.classificationId);
            const structured = hasFinding && Boolean(row.contentFormat || row.pathReviewRequired);
            const rejected = hasFinding && String(row.status || '').toUpperCase() === 'REJECTED';
            const approved = hasFinding && String(row.status || '').toUpperCase() === 'APPROVED';
            const manual = String(row.origin || '').toUpperCase() === 'MANUAL';
            return <div className="pii-review-list-row" key={reviewKey(row, index)}>
              <div className="pii-review-primary"><Text size="sm" fw={760}>{row.columnName}</Text><Text size="xs" c="dimmed" className="pii-review-sample">{row.dataType || 'type unknown'}{row.nullable ? ' - nullable' : ''}</Text><SamplePreview key={`${row.tableName}:${row.columnName}`} available={row.sampleAvailable} label={`${row.tableName}.${row.columnName}`} load={canManage && revealSample ? () => revealSample(row.tableName, row.columnName) : undefined} /><FindingEvidence evidence={row.evidence} objectType={row.objectType} /></div>
              <div>{!hasFinding ? <Text size="sm" c="dimmed">Not classified</Text>
                : rejected ? <Group gap={6} wrap="nowrap"><Badge color="gray" variant="light" td="line-through">{structured ? 'STRUCTURED DATA' : row.piiType}</Badge><Text size="xs" c="dimmed">Reviewed: not PII</Text></Group>
                  : <Group gap={6} wrap="nowrap"><Badge color="blue" variant="light">{structured ? 'STRUCTURED DATA' : row.piiType}</Badge>{manual ? <Tooltip label="Marked by a reviewer, not found by the scanner"><Badge size="xs" color="gray" variant="outline">manual</Badge></Tooltip> : null}</Group>}</div>
              {/* A masking rule only applies to a column that is currently PII. */}
              <div className="pii-review-mask">{rejected && !structured
                ? <><Text size="sm" fw={700} c="dimmed">Not masked</Text><Text size="xs" c="dimmed">Mark PII again to mask{row.suggestedFunction ? ` with ${row.suggestedFunction}` : ''}</Text></>
                : <><Text size="sm" fw={700}>{structured ? 'Configured by logical field' : row.suggestedFunction || (hasFinding ? 'Not configured' : 'Configure to classify')}</Text>{canManage && !structured ? <Button size="compact-xs" variant="subtle" onClick={() => openEditor(row, index)}>Configure</Button> : null}</>}</div>
              <StatusBadge status={row.status || (hasFinding ? 'SUGGESTED' : 'UNCLASSIFIED')} />
              {structured ? <Button size="compact-xs" variant="light" onClick={() => onReviewStructured(row)}>Review fields</Button> : canManage ? <Group gap={5} wrap="nowrap" justify="flex-end">{hasFinding && row.classificationId
                ? rejected
                  ? <Tooltip label={`Restores ${row.piiType}${row.suggestedFunction ? ` masked with ${row.suggestedFunction}` : ''}`}><Button size="compact-xs" variant="light" onClick={() => { if (canManage) onUpdate(row.classificationId as number, { status: 'APPROVED' }); }}>Mark PII again</Button></Tooltip>
                  : <>{approved ? null : <Button size="compact-xs" variant="light" onClick={() => { if (canManage) onUpdate(row.classificationId as number, { status: 'APPROVED' }); }}>Approve</Button>}<Tooltip multiline w={260} label={manual ? 'Removes your PII mark. The column goes back to not classified with no masking rule.' : 'Keeps the scanner finding on record as not PII, so rescans do not suggest it again. It is not masked.'}><Button size="compact-xs" variant="subtle" color="red" onClick={() => { if (canManage) onUpdate(row.classificationId as number, { status: 'REJECTED' }); }}>Not PII</Button></Tooltip></>
                : <Button size="compact-xs" onClick={() => openEditor(row, index)}>Mark PII</Button>}</Group> : <span />}
            </div>;
          })}
        </div>}

    <Modal opened={canManage && Boolean(editing)} onClose={() => setEditing(null)} title={editing ? `Configure ${editing.row.columnName}` : 'Configure column'} size="md" centered zIndex={420}>
      {editing ? <Stack gap="sm">
        <Select
          label="PII type"
          data={piiOptions}
          value={editing.draft.piiType}
          searchable
          disabled={editing.hasFinding}
          onChange={(value) => {
            const piiType = value || 'MANUAL_PII';
            const suggestedFunction = defaultFunctionForPii(piiType);
            const params = defaultMaskParamsForMap(suggestedFunction, piiType);
            setEditing((current) => current ? { ...current, draft: { ...current.draft, piiType, suggestedFunction, suggestedParam1: params.param1 || '', suggestedParam2: params.param2 || '' } } : current);
          }}
        />
        <MaskingFunctionPicker
          functions={functions}
          dataType={editing.row.dataType}
          piiType={editing.draft.piiType}
          value={editing.draft.suggestedFunction}
          onChange={(value) => {
            const params = defaultMaskParamsForMap(value, editing.draft.piiType);
            setEditing((current) => current ? { ...current, draft: { ...current.draft, suggestedFunction: value, suggestedParam1: value === 'ADDRESS_IN' ? suggestIndianAddressPart(current.row.columnName) : params.param1 || '', suggestedParam2: value === 'ADDRESS_IN' ? `SOURCE=${current.row.columnName}` : params.param2 || '' } } : current);
          }}
        />
        <ParamEditors
          columns={siblingColumns(rows, editing.row.tableName, editing.draft.suggestedFunction === 'ADDRESS_IN' ? undefined : editing.row.columnName)}
          fn={editing.draft.suggestedFunction}
          param1={editing.draft.suggestedParam1}
          param2={editing.draft.suggestedParam2}
          onParam={(n, value) => setEditing((current) => current ? { ...current, draft: { ...current.draft, [n === 1 ? 'suggestedParam1' : 'suggestedParam2']: value } } : current)}
        />
        <Group justify="flex-end"><Button variant="default" onClick={() => setEditing(null)}>Discard</Button><Button loading={manualPending} disabled={!canManage || invalidIndianAddressKey(editing.draft.suggestedFunction, editing.draft.suggestedParam2)} onClick={() => {
          if (!canManage) return;
          if (editing.hasFinding && editing.row.classificationId) onUpdate(editing.row.classificationId, { suggestedFunction: editing.draft.suggestedFunction, suggestedParam1: editing.draft.suggestedParam1 || null, suggestedParam2: editing.draft.suggestedParam2 || null });
          else {
            setManualDrafts((current) => ({ ...current, [editing.key]: editing.draft }));
            onManual(editing.row, editing.draft);
          }
          setEditing(null);
        }}>{editing.hasFinding ? 'Apply configuration' : 'Mark as PII'}</Button></Group>
      </Stack> : null}
    </Modal>
  </Paper>;
}

export function ImpactMapPanel({
  graph,
  loading
}: {
  graph: DiscoveryGraph;
  loading: boolean;
}) {
  const nodes = graph.nodes || [];
  const edges = graph.edges || [];
  const piiNodes = nodes.filter((node) => (node.piiColumns || []).length > 0).sort((a, b) => coverageColumns(b).length - coverageColumns(a).length);
  if (loading) {
    return (
      <Paper className="pii-panel" p="xl">
        <Group>
          <Loader size="sm" />
          <Text>Loading catalog relationships...</Text>
        </Group>
      </Paper>
    );
  }
  return (
    <section className="pii-impact-grid">
      <Paper className="pii-panel" p="md">
        <Group justify="space-between" align="flex-start" mb="md">
          <div>
            <Text fw={760}>Table classification summary</Text>
            <Text size="sm" c="dimmed">
              {graph.coverageKind === 'policy' ? 'Saved rule counts, not evidence of masking execution.' : 'Sorted by approved and pending classifications. This is not a risk score.'}
            </Text>
          </div>
          <Badge variant="light" color={graph.traversalMode === 'CYCLE_GUARDED' ? 'yellow' : 'gray'}>
            {catalogCycleLabel(graph.traversalMode)}
          </Badge>
        </Group>
        <div className="pii-impact-node-grid">
          {piiNodes.length ? (
            piiNodes.map((node) => (
              <div key={node.id} className="pii-impact-node">
                <Group justify="space-between" gap="sm">
                  <Text fw={760}>{node.label || node.id}</Text>
                  <Badge color="blue" variant="light">
                    {coverageLabel(node, graph.coverageKind === 'policy')}
                  </Badge>
                </Group>
                {graph.coverageKind !== 'policy' ? <Text size="xs" c="dimmed">{coverageCounts(node).rejected} rejected classifications excluded from PII totals</Text> : null}
                <Stack gap={4} mt="sm">
                  {coverageColumns(node).slice(0, 6).map((column) => (
                    <Text key={`${node.id}-${column.column}-${column.piiType}`} size="xs" className="pii-mono-line">
                      {column.column} - {column.piiType} - {column.function || 'mask TBD'} - {column.status || 'Needs review'}
                    </Text>
                  ))}
                  {coverageColumns(node).length > 6 ? (
                    <Text size="xs" c="dimmed">
                      +{coverageColumns(node).length - 6} more
                    </Text>
                  ) : null}
                </Stack>
              </div>
            ))
          ) : (
            <div className="pii-empty-small">No classifications or rules returned. Scan coverage has not been established.</div>
          )}
        </div>
      </Paper>
      <Paper className="pii-panel" p={0}>
        <div className="pii-panel-head">
          <div>
            <Text fw={760}>Relationship edges</Text>
            <Text size="sm" c="dimmed">
              Database-declared parent-to-child foreign keys, not proven PII propagation.
            </Text>
          </div>
          <Badge variant="light" color="gray">
            {edges.length} edges
          </Badge>
        </div>
        <div className="pii-edge-list">
          {edges.slice(0, 80).map((edge, index) => (
            <div key={String(edge.id || index)} className="pii-edge-row">
              <Text size="sm" fw={720}>
                {String(edge.from || '?')} {'->'} {String(edge.to || '?')}
              </Text>
              <Text size="xs" c="dimmed" className="pii-mono-line">
                {String(edge.label || `${edge.fkColumn || ''} -> ${edge.pkColumn || ''}`)}
              </Text>
            </div>
          ))}
          {edges.length > 80 ? <div className="pii-empty-small">+{edges.length - 80} more edges</div> : null}
          {!edges.length ? <div className="pii-empty-small">No FK relationships returned for this schema.</div> : null}
        </div>
      </Paper>
    </section>
  );
}

/* ---- Interactive relationship / impact diagram (node-link ER view) ---- */

const ERD_NODE_W = 214;
const ERD_COL_GAP = 124;
const ERD_ROW_GAP = 28;
const ERD_PAD = 28;
const ERD_HDR = 56;
const ERD_LINE = 16;
const ERD_MAX_COLS = 5;

type ErdPos = { x: number; y: number; h: number };

function erdNodeHeight(node: DiscoveryGraphNode) {
  const count = coverageColumns(node).length;
  const shown = Math.min(count, ERD_MAX_COLS) + (count > ERD_MAX_COLS ? 1 : 0);
  return ERD_HDR + (shown === 0 ? 26 : shown * (ERD_LINE * 2 + 4) + 12);
}

/* longest-path layering: FK parents on the left, children to the right */
function erdLevels(nodes: DiscoveryGraphNode[], edges: DiscoveryGraphEdge[]) {
  const ids = nodes.map((node) => node.id);
  const level: Record<string, number> = Object.fromEntries(ids.map((id) => [id, 0]));
  const real = edges.filter((edge) => edge.from && edge.to && edge.from !== edge.to);
  for (let pass = 0; pass < ids.length; pass += 1) {
    let changed = false;
    for (const edge of real) {
      const from = edge.from as string;
      const to = edge.to as string;
      if (level[from] === undefined || level[to] === undefined) continue;
      if (level[to] < level[from] + 1 && level[from] + 1 < ids.length) {
        level[to] = level[from] + 1;
        changed = true;
      }
    }
    if (!changed) break;
  }
  return level;
}

function erdReachable(start: string, edges: DiscoveryGraphEdge[], direction: 'down' | 'up') {
  const seen = new Set<string>();
  const queue = [start];
  while (queue.length) {
    const current = queue.shift() as string;
    for (const edge of edges) {
      if (edge.from === edge.to) continue;
      const next = direction === 'down' ? (edge.from === current ? edge.to : null) : edge.to === current ? edge.from : null;
      if (next && !seen.has(next)) {
        seen.add(next);
        queue.push(next);
      }
    }
  }
  seen.delete(start);
  return seen;
}

export function ImpactDiagramPanel({ graph, loading }: { graph: DiscoveryGraph; loading: boolean }) {
  const nodes = useMemo(() => graph.nodes || [], [graph.nodes]);
  const edges = useMemo(() => graph.edges || [], [graph.edges]);
  const [selected, setSelected] = useState<string | null>(null);
  const [zoom, setZoom] = useState(1);

  const cycleEdgeIds = useMemo(() => new Set(graph.cycleEdgeIds || []), [graph.cycleEdgeIds]);
  const cycleTables = useMemo(() => {
    const tables = new Set<string>();
    for (const cycle of graph.cycles || []) {
      for (const table of ((cycle as { tables?: string[] }).tables || [])) tables.add(table);
    }
    return tables;
  }, [graph.cycles]);

  const layout = useMemo(() => {
    const levels = erdLevels(nodes, edges);
    const byLevel: Record<number, DiscoveryGraphNode[]> = {};
    for (const node of nodes) (byLevel[levels[node.id] ?? 0] ||= []).push(node);
    const levelKeys = Object.keys(byLevel).map(Number).sort((a, b) => a - b);
    const pos: Record<string, ErdPos> = {};
    let width = 0;
    let height = 0;
    levelKeys.forEach((lv, columnIndex) => {
      let y = ERD_PAD;
      const x = ERD_PAD + columnIndex * (ERD_NODE_W + ERD_COL_GAP);
      for (const node of byLevel[lv]) {
        const h = erdNodeHeight(node);
        pos[node.id] = { x, y, h };
        y += h + ERD_ROW_GAP;
      }
      width = Math.max(width, x + ERD_NODE_W);
      height = Math.max(height, y);
    });
    return { pos, width: width + ERD_PAD, height: height + ERD_PAD };
  }, [nodes, edges]);

  const descendants = useMemo(() => (selected ? erdReachable(selected, edges, 'down') : new Set<string>()), [selected, edges]);
  const ancestors = useMemo(() => (selected ? erdReachable(selected, edges, 'up') : new Set<string>()), [selected, edges]);

  if (loading) {
    return (
      <Paper className="pii-panel" p="xl">
        <Group>
          <Loader size="sm" />
          <Text>Building relationship diagram...</Text>
        </Group>
      </Paper>
    );
  }

  if (!nodes.length) {
    return (
      <Paper className="pii-panel" p="xl">
        <div className="pii-empty-small">No catalog tables returned. Check the selected source/schema and metadata access; this is not evidence that the schema has no PII.</div>
      </Paper>
    );
  }

  const inFocus = (id: string) => id === selected || descendants.has(id) || ancestors.has(id);
  const selectedNode = nodes.find((node) => node.id === selected) || null;
  const childrenOf = (table: string) => edges.filter((edge) => edge.from === table && edge.to !== table);
  const parentsOf = (table: string) => edges.filter((edge) => edge.to === table && edge.from !== table);
  const piiOf = (table: string) => coverageColumns(nodes.find((node) => node.id === table) || { id: table });

  return (
    <Paper className="pii-panel pii-diagram-panel" p="md">
      <Group justify="space-between" align="flex-start" mb="sm">
        <div>
          <Text fw={760}>Catalog relationship diagram</Text>
          <Text size="sm" c="dimmed">
            Click a table to highlight its catalog-connected parents and children. Highlighting does not mean those records will be masked.
          </Text>
        </div>
        <Badge variant="light" color={graph.traversalMode === 'CYCLE_GUARDED' ? 'yellow' : 'gray'}>
          {catalogCycleLabel(graph.traversalMode)}
        </Badge>
      </Group>

      <div className="pii-diagram-toolbar">
        <Group gap={6}>
          <Tooltip label="Zoom out" withArrow>
            <ActionIcon variant="default" onClick={() => setZoom((z) => Math.max(0.5, Math.round((z - 0.1) * 10) / 10))}>
              <IconZoomOut size={16} />
            </ActionIcon>
          </Tooltip>
          <Tooltip label="Zoom in" withArrow>
            <ActionIcon variant="default" onClick={() => setZoom((z) => Math.min(1.8, Math.round((z + 0.1) * 10) / 10))}>
              <IconZoomIn size={16} />
            </ActionIcon>
          </Tooltip>
          <Text size="xs" c="dimmed" ml={4}>
            {Math.round(zoom * 100)}%
          </Text>
        </Group>
        <Group gap="md" className="pii-diagram-legend">
          <span className="pii-legend-chip is-selected">Selected</span>
          <span className="pii-legend-chip is-ancestor">Parent chain</span>
          <span className="pii-legend-chip is-descendant">Child chain</span>
          <span className="pii-legend-chip is-cycle">In cycle</span>
        </Group>
      </div>

      <div className="pii-diagram-canvas">
        <svg
          role="img"
          aria-label="Table relationship diagram"
          width={layout.width * zoom}
          height={layout.height * zoom}
          viewBox={`0 0 ${layout.width} ${layout.height}`}
          xmlns="http://www.w3.org/2000/svg"
        >
          <defs>
            <marker id="pii-erd-arrow" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">
              <path d="M0,0 L9,4.5 L0,9 z" fill="var(--forge-border)" />
            </marker>
          </defs>

          {edges.map((edge, index) => {
            const a = layout.pos[edge.from || ''];
            const b = layout.pos[edge.to || ''];
            if (!a || !b) return null;
            const x1 = a.x + ERD_NODE_W;
            const y1 = a.y + Math.min(a.h / 2, 40);
            const x2 = b.x;
            const y2 = b.y + Math.min(b.h / 2, 40);
            const mx = (x1 + x2) / 2;
            const isCycle = edge.id ? cycleEdgeIds.has(edge.id) : false;
            const hot =
              Boolean(selected) &&
              inFocus(edge.from || '') &&
              inFocus(edge.to || '') &&
              !(ancestors.has(edge.from || '') && descendants.has(edge.to || ''));
            const cls = `pii-erd-edge${hot ? ' is-hot' : ''}${isCycle ? ' is-cycle' : ''}${selected && !hot ? ' is-dim' : ''}`;
            return (
              <g key={String(edge.id || index)}>
                <path className={cls} d={`M ${x1} ${y1} C ${mx} ${y1}, ${mx} ${y2}, ${x2 - 6} ${y2}`} markerEnd="url(#pii-erd-arrow)" />
                {edge.fkColumn || edge.label ? (
                  <text className={`pii-erd-edge-label${hot ? ' is-hot' : ''}`} x={mx} y={(y1 + y2) / 2 - 6} textAnchor="middle">
                    {edge.fkColumn || edge.label}
                  </text>
                ) : null}
              </g>
            );
          })}

          {nodes.map((node) => {
            const p = layout.pos[node.id];
            if (!p) return null;
            const cols = coverageColumns(node);
            const shown = cols.slice(0, ERD_MAX_COLS);
            const state = node.id === selected ? 'is-selected' : descendants.has(node.id) ? 'is-descendant' : ancestors.has(node.id) ? 'is-ancestor' : '';
            const dim = selected && !inFocus(node.id) ? ' is-dim' : '';
            const cycle = cycleTables.has(node.id) ? ' is-cycle' : '';
            return (
              <g
                key={node.id}
                className={`pii-erd-node ${state}${cycle}${dim}`}
                role="button"
                aria-label={`${node.label || node.id}: ${coverageLabel(node, graph.coverageKind === 'policy')}`}
                tabIndex={0}
                onClick={() => setSelected((prev) => (prev === node.id ? null : node.id))}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' || event.key === ' ') {
                    event.preventDefault();
                    setSelected((prev) => (prev === node.id ? null : node.id));
                  }
                }}
              >
                <rect className="pii-erd-box" x={p.x} y={p.y} width={ERD_NODE_W} height={p.h} rx={9} />
                <rect className="pii-erd-hdr" x={p.x + 1} y={p.y + 1} width={ERD_NODE_W - 2} height={ERD_HDR - 4} rx={8} />
                <text className="pii-erd-title" x={p.x + 12} y={p.y + 21}>
                  {node.label || node.id}
                </text>
                <text className="pii-erd-count" x={p.x + 12} y={p.y + 42}>
                  {coverageLabel(node, graph.coverageKind === 'policy')}
                </text>
                {cols.length === 0 ? (
                  <text className="pii-erd-nopii" x={p.x + 12} y={p.y + ERD_HDR + 18}>
                    {graph.coverageKind === 'policy' ? 'no rules in selected policy' : 'no active classifications'}
                  </text>
                ) : (
                  shown.map((column, i) => {
                    const cy = p.y + ERD_HDR + 10 + i * (ERD_LINE * 2 + 4);
                    const mark = graph.coverageKind === 'policy' ? ' · saved rule' : String(column.status || '').toUpperCase() === 'APPROVED' ? ' · approved' : ' · review';
                    return (
                      <g key={`${node.id}-${column.column}-${i}`}>
                        <text className="pii-erd-col" x={p.x + 12} y={cy + ERD_LINE - 4}>
                          {column.column} <tspan className="pii-erd-coltype">[{column.piiType}]</tspan>
                        </text>
                        <text className="pii-erd-colfn" x={p.x + 20} y={cy + ERD_LINE * 2 - 4}>
                          {(column.function || 'mask TBD') + mark}
                        </text>
                      </g>
                    );
                  })
                )}
                {cols.length > ERD_MAX_COLS ? (
                  <text className="pii-erd-colfn" x={p.x + 12} y={p.y + ERD_HDR + 10 + ERD_MAX_COLS * (ERD_LINE * 2 + 4) + ERD_LINE - 4}>
                    + {cols.length - ERD_MAX_COLS} more classification(s)
                  </text>
                ) : null}
              </g>
            );
          })}
        </svg>
      </div>

      {selectedNode ? (
        <div className="pii-diagram-detail">
          <Group justify="space-between" mb="xs">
            <Text fw={760}>Catalog connections — {selectedNode.label || selectedNode.id}</Text>
            <Button size="compact-xs" variant="subtle" onClick={() => setSelected(null)}>
              Clear
            </Button>
          </Group>
          <Text size="sm" c="dimmed" mb="sm">{coverageLabel(selectedNode, graph.coverageKind === 'policy')}{graph.coverageKind !== 'policy' ? ` · ${coverageCounts(selectedNode).rejected} rejected (excluded)` : ''}. This does not confirm masking execution or relationship integrity.</Text>
          <div className="pii-diagram-detail-grid">
            <div className="pii-impact-node">
              <Text size="xs" fw={800} tt="uppercase" c="dimmed" mb={6}>
                This table
              </Text>
              {piiOf(selectedNode.id).length ? (
                <Stack gap={4}>
                  {piiOf(selectedNode.id).map((column) => (
                    <Text key={`own-${column.column}`} size="xs" className="pii-mono-line">
                      {column.column} · {column.piiType} · {column.function || 'mask TBD'}
                    </Text>
                  ))}
                </Stack>
              ) : (
                <Text size="xs" c="dimmed">
                  No active classifications or rules returned. Scan coverage is unknown.
                </Text>
              )}
            </div>
            <div className="pii-impact-node">
              <Text size="xs" fw={800} tt="uppercase" c="dimmed" mb={6}>
                Catalog-linked child tables
              </Text>
              {childrenOf(selectedNode.id).length ? (
                <Stack gap={8}>
                  {childrenOf(selectedNode.id).map((edge) => (
                    <div key={`child-${edge.to}-${edge.fkColumn}`}>
                      <Text size="xs" fw={720}>
                        {edge.to} <Text span c="dimmed">via {edge.fkColumn || edge.label || 'FK'}</Text>
                      </Text>
                      {piiOf(edge.to || '').length ? (
                        piiOf(edge.to || '').slice(0, 4).map((column) => (
                          <Text key={`child-${edge.to}-${column.column}`} size="xs" c="dimmed" className="pii-mono-line">
                            {column.column} · {column.piiType}
                          </Text>
                        ))
                      ) : (
                        <Text size="xs" c="dimmed">
                          No active classifications returned; coverage is unknown.
                        </Text>
                      )}
                    </div>
                  ))}
                </Stack>
              ) : (
                <Text size="xs" c="dimmed">
                  No child tables reference this table.
                </Text>
              )}
            </div>
          </div>
          {parentsOf(selectedNode.id).length ? (
            <Text size="xs" c="dimmed" mt="xs">
              Parents: {parentsOf(selectedNode.id).map((edge) => `${edge.from} (via ${edge.fkColumn || 'FK'})`).join(', ')}
            </Text>
          ) : null}
        </div>
      ) : (
        <div className="pii-diagram-hint">Click any table to see the masking ripple across its parents and children.</div>
      )}
    </Paper>
  );
}

export function PatternsTable({ rows, canManage, onDelete }: { rows: PiiPattern[]; canManage: boolean; onDelete: (pattern: PiiPattern) => void }) {
  if (!rows.length) {
    return (
      <div className="pii-empty-state">
        <ThemeIcon variant="light" color="gray" size={40}>
          <IconRegex size={22} />
        </ThemeIcon>
        <div>
          <Text fw={760}>No custom patterns yet</Text>
          <Text c="dimmed" size="sm">
            Built-in patterns are still available. Add custom rules for client-specific identifiers.
          </Text>
        </div>
      </div>
    );
  }
  return (
    <div className="pii-table-wrap">
      <Table verticalSpacing="sm" horizontalSpacing="md" highlightOnHover>
        <Table.Thead>
          <Table.Tr>
            <Table.Th>PII type</Table.Th>
            <Table.Th>Match</Table.Th>
            <Table.Th>Regex</Table.Th>
            <Table.Th>Mask</Table.Th>
            <Table.Th>Scope</Table.Th>
            <Table.Th>Owner</Table.Th>
            {canManage ? <Table.Th /> : null}
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {rows.map((row) => (
            <Table.Tr key={row.id}>
              <Table.Td>
                <Text fw={760}>{row.piiType}</Text>
              </Table.Td>
              <Table.Td>{row.kind}</Table.Td>
              <Table.Td className="pii-mono-muted">{row.regex}</Table.Td>
              <Table.Td>{row.suggestedFunction || '-'}</Table.Td>
              <Table.Td>
                <Badge variant="light" color={row.visibility === 'GLOBAL' ? 'violet' : row.visibility === 'GROUP' ? 'blue' : 'gray'}>
                  {row.visibility || 'PRIVATE'}
                </Badge>
              </Table.Td>
              <Table.Td>{row.ownerUsername || '-'}</Table.Td>
              {canManage ? (
                <Table.Td>
                  <Tooltip label="Delete pattern">
                    <ActionIcon variant="subtle" color="red" onClick={() => { if (canManage) onDelete(row); }} aria-label={`Delete ${row.piiType} pattern`}>
                      <IconTrash size={16} />
                    </ActionIcon>
                  </Tooltip>
                </Table.Td>
              ) : null}
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </div>
  );
}

function LiveStat({ label, value, mono }: { label: string; value: string | number; mono?: boolean }) {
  return (
    <div className="pii-live-stat">
      <Text size="xs" tt="uppercase" fw={850} c="dimmed">
        {label}
      </Text>
      <Text fw={780} className={mono ? 'pii-mono-line' : undefined}>
        {value}
      </Text>
    </div>
  );
}

function invalidIndianAddressKey(fn: string | null | undefined, options: string) {
  if (fn !== 'ADDRESS_IN') return false;
  const parsed = Object.fromEntries(options.split(';').map(part => part.split('=',2)).map(([key,value])=>[key.trim().toUpperCase(),value?.trim() || '']));
  const sources = ['KEY','SOURCE','PARTS'].filter(key=>parsed[key]);
  if (sources.length !== 1) return true;
  const columns = sources[0] === 'PARTS' ? parsed.PARTS.split(',') : [parsed[sources[0]]];
  return columns.some(column=>!/^[A-Za-z_][A-Za-z0-9_$#.]{0,127}$/.test(column.trim())) || new Set(columns).size !== columns.length;
}

function ParamEditors({
  fn,
  param1,
  param2,
  onParam,
  columns = []
}: {
  fn?: string | null;
  param1: string;
  param2: string;
  onParam: (n: 1 | 2, value: string) => void;
  /** Other columns of the same table (template fields, address key). */
  columns?: string[];
}) {
  const [lookupOpen, setLookupOpen] = useState(false);
  if (fn && ['FIRST_NAME', 'MIDDLE_NAME', 'LAST_NAME', 'FULL_NAME', 'COMPANY'].includes(fn)) return <Stack gap="sm" style={{ width: '100%', minWidth: 240 }}>
    <ParamControl functionName={fn} index={1} value={param1} onChange={value => onParam(1, value)} columns={columns} size="sm" />
    <ParamControl functionName={fn} index={2} value={param2} onChange={value => onParam(2, value)} columns={columns} size="sm" />
  </Stack>;
  if (fn === 'ADDRESS_IN') return <Stack gap="sm" style={{ width: '100%', minWidth: 240 }}>
    <ParamControl functionName={fn} index={1} value={param1} onChange={value => onParam(1, value)} size="sm" />
    <ParamControl functionName={fn} index={2} value={param2} onChange={value => onParam(2, value)} columns={columns} size="sm" />
    <IndianAddressPreview part={param1} options={param2} />
  </Stack>;
  if (isLookupOptionsFunction(fn || '')) {
    const configured = Boolean(param1.trim() || param2.trim());
    const summary = param1.trim()
      ? param1.replace(/^@lookup:(hash|direct):/i, '').replace(/^@/, '') || 'inline rows'
      : 'not set';
    return (
      <>
        <Button
          size="compact-xs"
          variant="light"
          leftSection={<IconDatabase size={12} />}
          onClick={() => setLookupOpen(true)}
        >
          {configured ? 'Edit lookup parameters' : 'Add lookup parameters'}
        </Button>
        <Text size="xs" c="dimmed" mt={2} className="pii-mono-muted">
          {summary}
        </Text>
        <Modal
          opened={lookupOpen}
          onClose={() => setLookupOpen(false)}
          title={`${fn} parameters`}
          size="lg"
          zIndex={460}
        >
          <LookupOptionsBuilder
            functionName={fn as string}
            param1={param1}
            param2={param2}
            onParam1Change={(value) => onParam(1, value)}
            onParam2Change={(value) => onParam(2, value)}
          />
          <Group justify="flex-end" mt="md">
            <Button size="xs" onClick={() => setLookupOpen(false)}>
              Done
            </Button>
          </Group>
        </Modal>
      </>
    );
  }
  const labels = paramLabels(fn);
  if (!labels.length) return <Text size="xs" c="dimmed">No params</Text>;
  return (
    <Stack gap={4} className="pii-param-stack">
      {labels.map(({ label, n }) => {
        const value = n === 1 ? param1 : param2;
        if (label.startsWith('Template')) {
          return <div key={`${fn}-${label}-${n}`} style={{ width: 200 }}><DerivedTemplateControl label="Template" value={value} columns={columns} onChange={(next) => onParam(n, next)} /></div>;
        }
        if (label === 'Address options') {
          return <div key={`${fn}-${label}-${n}`} style={{ width: 170 }}><AddressOptionsControl value={value} columns={columns} onChange={(next) => onParam(n, next)} /></div>;
        }
        const options = paramOptions(label);
        return options.length ? (
          <Select
            key={`${fn}-${label}-${n}`}
            size="xs"
            label={shortParamLabel(label)}
            data={options.map((option) => ({ value: option, label: option || 'Auto-detect' }))}
            value={value}
            onChange={(next) => onParam(n, next || '')}
            w={160}
          />
        ) : (
          <TextInput
            key={`${fn}-${label}-${n}`}
            size="xs"
            label={shortParamLabel(label)}
            value={value}
            onChange={(event) => onParam(n, event.currentTarget?.value || '')}
            spellCheck={false}
            w={160}
          />
        );
      })}
    </Stack>
  );
}

function Confidence({ value }: { value?: number | null }) {
  const pct = Math.round(Number(value || 0) * 100);
  return (
    <Group gap={8} wrap="nowrap" className="pii-confidence">
      <Progress value={pct} size="sm" w={74} />
      <Text size="xs" c="dimmed">
        {pct}%
      </Text>
    </Group>
  );
}

function StatusBadge({ status }: { status?: string | null }) {
  const clean = String(status || 'UNKNOWN').toUpperCase();
  const icon =
    clean === 'FAILED' || clean === 'REJECTED' ? (
      <IconX size={11} />
    ) : clean === 'RUNNING' ? (
      <IconLoader2 size={11} className="pii-spin" />
    ) : clean === 'COMPLETED' || clean === 'APPROVED' ? (
      <IconCircleCheck size={11} />
    ) : clean === 'SUGGESTED' ? (
      <IconAlertTriangle size={11} />
    ) : undefined;
  return (
    <Badge color={statusTone(clean)} variant="light" leftSection={icon}>
      {clean}
    </Badge>
  );
}

function StatusIcon({ status }: { status?: string | null }) {
  const clean = String(status || 'UNKNOWN').toUpperCase();
  const icon =
    clean === 'FAILED' || clean === 'REJECTED' ? <IconX size={15} />
      : clean === 'RUNNING' ? <IconLoader2 size={15} className="pii-spin" />
        : clean === 'COMPLETED' || clean === 'APPROVED' ? <IconCircleCheck size={15} />
          : clean === 'SUGGESTED' ? <IconAlertTriangle size={15} />
            : <IconShieldSearch size={15} />;
  return <Tooltip label={clean.replaceAll('_', ' ')}><ThemeIcon aria-label={`Status ${clean}`} color={statusTone(clean)} variant="light" size={28}>{icon}</ThemeIcon></Tooltip>;
}

function reviewKey(row: DiscoveryColumnReviewRow, index: number) {
  return `${index}-${row.tableName || ''}-${row.columnName || ''}`.replace(/[^A-Za-z0-9_]+/g, '_');
}

function clamp(value: number) {
  return Math.max(0, Math.min(100, Math.round(Number(value || 0))));
}

function dateTime(value?: string | null) {
  if (!value) return 'not started';
  try {
    return new Date(value).toLocaleString();
  } catch {
    return value;
  }
}


function AddressGroupEditor({anchor,onSaved}:{anchor:DiscoveryFinding;onSaved:()=>void}) {
  const client=useQueryClient();
  const [opened,setOpened]=useState(false);
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState('');
  const [columns,setColumns]=useState<string[]>([]);
  const [mapping,setMapping]=useState<Record<string,string>>({});
  const [options,setOptions]=useState('');
  const load=async()=>{
    setOpened(true);setBusy(true);setError('');setColumns([]);setMapping({});
    try {
      const query=new URLSearchParams({table:anchor.tableName,...(anchor.schemaName?{schema:anchor.schemaName}:{})});
      const rows=await apiFetch<{columnName:string}[]>(`/api/discovery/table-columns/${anchor.dataSourceId}?${query}`);
      const names=rows.map(row=>row.columnName);setColumns(names);
      const suggested:Record<string,string>={};
      for(const name of names) {
        const part=suggestIndianAddressPart(name);
        if(part!=='FULL' || /full.*addr|addr.*full|^address$/i.test(name)) {
          if(!suggested[part]) suggested[part]=name;
        }
      }
      setMapping(suggested);
      setOptions(`SOURCE=${suggested.LINE1 || suggested.FULL || anchor.columnName}`);
    } catch(e) {setError(e instanceof Error?e.message:'Could not browse table columns');}
    finally {setBusy(false);}
  };
  const selected=Object.values(mapping).filter(Boolean);
  const duplicate=new Set(selected).size!==selected.length;
  return <>
    <Button variant="light" onClick={load}>Address multi-column lookup…</Button>
    <Modal opened={opened} onClose={()=>{if(!busy)setOpened(false);}} title="Address multi-column lookup" size="lg" zIndex={530}>
      <Stack gap="sm">
        <Text size="sm">One original value selects a complete fictional address. Map its components below; no primary key or lookup table is needed.</Text>
        {error && <Text c="red" role="alert">{error}</Text>}
        {!columns.length ? <Button loading={busy} onClick={load}>Browse table columns</Button> : <>
          <IndianAddressOptionsControl value={options} onChange={setOptions} columns={columns} size="sm" />
          <Text fw={700}>Map replacement components to {anchor.tableName}</Text>
          <Text size="xs" c="dimmed">Suggestions are based on column names. Review each mapping. Leave a component blank to keep that column&apos;s existing rule. Selected columns&apos; rules will be replaced.</Text>
          {indianAddressParts.map(part=><Select key={part.value} searchable clearable label={part.label} placeholder="Do not map" data={columns} value={mapping[part.value] || null} onChange={column=>setMapping({...mapping,[part.value]:column || ''})} comboboxProps={{withinPortal:true,zIndex:560}} />)}
          {duplicate && <Text c="red">Choose a different destination column for each component.</Text>}
          <IndianAddressPreview part="FULL" options={options}/>
          <Text size="xs">This saves rules only. Existing approval decisions stay unchanged; new findings require review. No source data is changed.</Text>
          <Group justify="flex-end"><Button variant="default" disabled={busy} onClick={()=>setOpened(false)}>Cancel</Button><Button loading={busy} disabled={!selected.length || duplicate || invalidIndianAddressKey('ADDRESS_IN',options)} onClick={async()=>{
            setBusy(true);setError('');
            try {
              await apiPost(`/api/discovery/classifications/${anchor.id}/address-group`,{options,columns:Object.fromEntries(Object.entries(mapping).filter(([,column])=>column).map(([part,column])=>[column,part]))});
              await client.invalidateQueries();setOpened(false);onSaved();
            } catch(e) {setError(e instanceof Error?e.message:'Address group could not be saved');}
            finally {setBusy(false);}
          }}>Save {selected.length} column rules together</Button></Group>
        </>}
      </Stack>
    </Modal>
  </>;
}
