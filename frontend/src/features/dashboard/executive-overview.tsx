'use client';

import { useState } from 'react';
import Link from 'next/link';
import { ActionIcon, Alert, Badge, Button, Group, Loader, SegmentedControl, Select, Table, Text, ThemeIcon, Tooltip } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { IconAlertTriangle, IconArrowRight, IconCircleCheck, IconDownload, IconExclamationMark, IconInfoCircle, IconRefresh } from '@tabler/icons-react';

import { apiFetch } from '@/lib/api';
import styles from './executive.module.css';

type SourceRow = { id: number; name: string; kind?: string; role?: string; environment?: string | null; scanned?: boolean; lastScanAt?: string | null; findings?: number; awaitingReview?: number; unprotected?: number };
type TrendRow = { month: string; discovery: number | null; masking: number | null; synthetic: number | null; failed: number; durationMinutes: number };
type ActionRow = { kind: string; severity: 'high' | 'medium' | 'info'; count: number; title: string; detail: string; href: string };
type EventRow = { id: number; at: string | null; action: string; category: string; outcome: string; severity: string; actor: string; summary: string };
export type ExecutiveOverview = {
  range: { from: string; to: string; months: number };
  generatedAt: string;
  visible: { pii: boolean; audit: boolean; provisioning: boolean; synthetic: boolean };
  kpis: { dataSources: number; sourcesWithPii?: number; unprotectedPii?: number; piiFindings?: number; approved?: number; awaitingReview?: number; notPii?: number };
  piiByType: Array<{ type: string; count: number }> | null;
  scanStatus: { scanned?: number; notScanned?: number; sources: SourceRow[] };
  trend: TrendRow[];
  actions: ActionRow[];
  events: EventRow[] | null;
};

const SEGMENT_COLORS = ['grape', 'pink', 'violet', 'teal', 'indigo', 'cyan', 'green', 'orange', 'blue', 'lime', 'red', 'yellow'];
const SERIES = [
  { key: 'discovery', label: 'PII scans', color: 'var(--mantine-color-blue-6)' },
  { key: 'masking', label: 'Masking & provisioning', color: 'var(--mantine-color-violet-6)' },
  { key: 'synthetic', label: 'Synthetic', color: 'var(--mantine-color-teal-6)' }
] as const;
const MAX_SEGMENTS = 10;

export function ExecutiveOverviewPanel() {
  const [months, setMonths] = useState('6');
  const query = useQuery({
    queryKey: ['dashboard-executive', months],
    queryFn: () => apiFetch<ExecutiveOverview>(`/api/dashboard/executive?months=${months}`),
    retry: false,
    refetchInterval: 60_000
  });
  const data = query.isError ? undefined : query.data;

  if (query.isPending) return <div className={styles.empty}><Loader size="sm" /><Text size="sm" mt="sm">Loading the overview…</Text></div>;
  if (!data) {
    return <Alert color="red" title="Overview unavailable" icon={<IconAlertTriangle size={18} />}>
      <Text size="sm">The overview could not be loaded, so its numbers are unknown, not zero. Check that the updated backend is running.</Text>
      {query.error ? <Text size="xs" mt={4}>{query.error.message}</Text> : null}
      <Button size="compact-xs" variant="light" mt="xs" onClick={() => void query.refetch()}>Retry</Button>
    </Alert>;
  }

  return <div className={styles.overview}>
    <section className={styles.panel} aria-label="PII by type">
      <div className={styles.panelHead}>
        <div><Text fw={750}>PII across your data sources</Text><Text size="xs" c="dimmed">Approved and awaiting-review findings by PII type. Not PII is left out.</Text></div>
        <Group gap={6}>
          <Text size="xs" c="dimmed">Updated {when(data.generatedAt)}</Text>
          <Tooltip label="Refresh" withinPortal><ActionIcon variant="default" aria-label="Refresh overview" loading={query.isFetching} onClick={() => void query.refetch()}><IconRefresh size={15} /></ActionIcon></Tooltip>
        </Group>
      </div>
      <div className={styles.panelBody}>
        {data.visible.pii ? <PiiStrip types={data.piiByType || []} /> : <div className={styles.stripEmpty}>PII figures need discovery access (discovery.read).</div>}
        <Kpis data={data} />
      </div>
    </section>

    <div className={styles.twoCol}>
      <ScanStatus data={data} onRefresh={() => void query.refetch()} refreshing={query.isFetching} />
      <section className={styles.panel} aria-label="Run trend">
        <div className={styles.panelHead}>
          <div><Text fw={750}>Runs by month</Text><Text size="xs" c="dimmed">Runs you can see, by the month they started · line: total run time</Text></div>
          <Select size="xs" w={150} aria-label="Period" allowDeselect={false} value={months} onChange={(value) => setMonths(value || '6')}
            data={[{ value: '3', label: 'Last 3 months' }, { value: '6', label: 'Last 6 months' }, { value: '12', label: 'Last 12 months' }, { value: '24', label: 'Last 24 months' }]} />
        </div>
        <div className={styles.panelBody}><TrendChart rows={data.trend} visible={data.visible} /></div>
      </section>
    </div>

    <div className={styles.twoCol}>
      <section className={styles.panel} aria-label="Action required">
        <div className={styles.panelHead}><Text fw={750}>Action required</Text>{data.actions.length ? <Badge color="orange" variant="light">{data.actions.length}</Badge> : null}</div>
        {data.actions.length ? <div className={styles.list}>{data.actions.map((action) => <div key={action.kind} className={styles.row}>
          <ThemeIcon variant="light" size={30} color={action.severity === 'high' ? 'red' : action.severity === 'medium' ? 'orange' : 'blue'}>
            {action.severity === 'info' ? <IconInfoCircle size={17} /> : <IconAlertTriangle size={17} />}
          </ThemeIcon>
          <div><Text size="sm" fw={650}>{action.title}</Text><Text size="xs" c="dimmed">{action.detail}</Text></div>
          <Button component={Link} href={action.href} size="compact-xs" variant="subtle" rightSection={<IconArrowRight size={13} />}>View details</Button>
        </div>)}</div> : <div className={styles.empty}>Nothing needs action in what you can see. This is not a certification that all data is protected.</div>}
      </section>
      <section className={styles.panel} aria-label="Recent events">
        <div className={styles.panelHead}><Text fw={750}>Recent events</Text>{data.visible.audit ? <Button component={Link} href="/audit" size="compact-xs" variant="subtle" rightSection={<IconArrowRight size={13} />}>Audit log</Button> : null}</div>
        {!data.visible.audit ? <div className={styles.empty}>Events need audit access (audit.read).</div>
          : data.events?.length ? <div className={styles.list}>{data.events.map((event) => <div key={event.id} className={styles.row}>
            <ThemeIcon variant="light" size={30} color={event.outcome === 'FAILURE' ? 'red' : 'teal'}>
              {event.outcome === 'FAILURE' ? <IconExclamationMark size={17} /> : <IconCircleCheck size={17} />}
            </ThemeIcon>
            <div><Text size="sm" fw={600}>{event.summary}</Text><Text size="xs" c="dimmed">{when(event.at)} · {event.actor}</Text></div>
            <Badge size="xs" variant="light" color="gray">{words(event.category)}</Badge>
          </div>)}</div> : <div className={styles.empty}>No discovery, masking, provisioning or synthetic events recorded yet.</div>}
      </section>
    </div>
  </div>;
}

function PiiStrip({ types }: { types: Array<{ type: string; count: number }> }) {
  if (!types.length) return <div className={styles.stripEmpty}>No PII findings yet. Run a PII scan to see what your data sources hold; no findings is not evidence of no PII.</div>;
  const shown = types.slice(0, types.length > MAX_SEGMENTS ? MAX_SEGMENTS - 1 : MAX_SEGMENTS);
  const rest = types.slice(shown.length);
  const segments = rest.length ? [...shown, { type: `${rest.length} more types`, count: rest.reduce((sum, item) => sum + item.count, 0), rest: rest.map((item) => `${label(item.type)}: ${item.count}`).join(', ') }] : shown;
  const total = types.reduce((sum, item) => sum + item.count, 0);
  return <div className={styles.strip} role="list" aria-label="PII findings by type">
    {segments.map((item, index) => {
      const color = rest.length && index === segments.length - 1 ? 'gray' : SEGMENT_COLORS[index % SEGMENT_COLORS.length];
      const detail = 'rest' in item ? item.rest : `${Math.round((item.count / total) * 100)}% of findings`;
      return <Tooltip key={item.type} label={detail} withinPortal multiline maw={320}>
        <Link href="/pii-discovery" role="listitem" className={styles.segment}
          style={{ flex: `${Math.max(item.count, 1)} 1 92px`, background: `var(--mantine-color-${color}-${color === 'gray' ? 6 : 7})` }}
          aria-label={`${label(item.type)}: ${item.count}`}>
          <span>{'rest' in item ? item.type : label(item.type)}: {item.count.toLocaleString()}</span>
        </Link>
      </Tooltip>;
    })}
  </div>;
}

function Kpis({ data }: { data: ExecutiveOverview }) {
  const [more, setMore] = useState(false);
  const k = data.kpis;
  const tiles = [
    { label: 'Data sources', value: k.dataSources, detail: 'You can see', color: 'var(--mantine-color-teal-6)' },
    ...(data.visible.pii ? [
      { label: 'Sources with PII', value: k.sourcesWithPii ?? 0, detail: `of ${k.dataSources}`, color: 'var(--mantine-color-blue-6)' },
      { label: 'Unprotected PII', value: k.unprotectedPii ?? 0, detail: 'Approved, no masking rule', color: (k.unprotectedPii ?? 0) > 0 ? 'var(--mantine-color-orange-6)' : 'var(--mantine-color-teal-6)' },
      { label: 'PII findings', value: k.piiFindings ?? 0, detail: 'Approved + to review', color: 'var(--mantine-color-pink-6)' }
    ] : [])
  ];
  return <>
    <div className={styles.kpis}>{tiles.map((tile, index) => <div key={tile.label} className={styles.kpi}>
      <span className={styles.kpiNumber} style={{ color: tile.color }}>{tile.value.toLocaleString()}</span>
      <div style={{ minWidth: 0, flex: 1 }}><div className={styles.kpiLabel}>{tile.label}</div><div className={styles.kpiDetail}>{tile.detail}</div></div>
      {index === tiles.length - 1 && data.visible.pii ? <Button size="compact-xs" variant="default" onClick={() => setMore(!more)} aria-expanded={more}>{more ? 'Less' : 'More'}</Button> : null}
    </div>)}</div>
    {more && data.visible.pii ? <div className={styles.more}>
      <Badge size="lg" variant="light" color="green" tt="none">{(k.approved ?? 0).toLocaleString()} approved</Badge>
      <Badge size="lg" variant="light" color="yellow" tt="none">{(k.awaitingReview ?? 0).toLocaleString()} awaiting review</Badge>
      <Badge size="lg" variant="light" color="gray" tt="none">{(k.notPii ?? 0).toLocaleString()} marked not PII</Badge>
    </div> : null}
  </>;
}

function ScanStatus({ data, onRefresh, refreshing }: { data: ExecutiveOverview; onRefresh: () => void; refreshing: boolean }) {
  const [view, setView] = useState('chart');
  const sources = data.scanStatus.sources;
  const scanned = data.scanStatus.scanned ?? 0;
  const notScanned = data.scanStatus.notScanned ?? 0;
  const exportCsv = () => {
    const header = ['Data source', 'Kind', 'Role', 'Environment', 'Scanned', 'Last scan', 'Findings', 'Awaiting review', 'Unprotected'];
    const lines = sources.map((row) => [row.name, row.kind, row.role, row.environment, row.scanned ? 'yes' : 'no', row.lastScanAt || '', row.findings ?? '', row.awaitingReview ?? '', row.unprotected ?? '']);
    const csv = [header, ...lines].map((line) => line.map((cell) => `"${String(cell ?? '').replaceAll('"', '""')}"`).join(',')).join('\r\n');
    const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = 'data-source-scan-status.csv';
    link.click();
    URL.revokeObjectURL(url);
  };
  return <section className={styles.panel} aria-label="Data source scan status">
    <div className={styles.panelHead}>
      <div><Text fw={750}>Data source scan status</Text><Text size="xs" c="dimmed">Scanned: has PII findings or a recorded scan</Text></div>
      <Group gap={6}>
        <SegmentedControl size="xs" value={view} onChange={setView} data={[{ value: 'chart', label: 'Chart' }, { value: 'grid', label: 'Grid' }]} aria-label="Scan status view" />
        <Tooltip label="Download as CSV" withinPortal><ActionIcon variant="light" aria-label="Download scan status as CSV" disabled={!data.visible.pii || !sources.length} onClick={exportCsv}><IconDownload size={15} /></ActionIcon></Tooltip>
        <Tooltip label="Refresh" withinPortal><ActionIcon variant="default" aria-label="Refresh scan status" loading={refreshing} onClick={onRefresh}><IconRefresh size={15} /></ActionIcon></Tooltip>
      </Group>
    </div>
    <div className={styles.panelBody}>
      {!data.visible.pii ? <div className={styles.empty}>Scan status needs discovery access (discovery.read).</div>
        : !sources.length ? <div className={styles.empty}>No data sources yet. <Link href="/datasources">Add one</Link> to start.</div>
          : view === 'chart' ? <Donut scanned={scanned} notScanned={notScanned} />
            : <div className={styles.gridScroll}><Table verticalSpacing={6} highlightOnHover>
              <Table.Thead><Table.Tr><Table.Th>Data source</Table.Th><Table.Th>Status</Table.Th><Table.Th>Last scan</Table.Th><Table.Th ta="right">Findings</Table.Th><Table.Th ta="right">Unprotected</Table.Th></Table.Tr></Table.Thead>
              <Table.Tbody>{sources.map((row) => <Table.Tr key={row.id}>
                <Table.Td><Text size="sm" fw={600}>{row.name}</Text><Text size="xs" c="dimmed">{[row.kind, row.role, row.environment].filter(Boolean).join(' · ')}</Text></Table.Td>
                <Table.Td><Badge size="sm" variant="light" color={row.scanned ? 'green' : 'orange'}>{row.scanned ? 'Scanned' : 'Not scanned'}</Badge></Table.Td>
                <Table.Td><Text size="xs">{row.lastScanAt ? when(row.lastScanAt) : '—'}</Text></Table.Td>
                <Table.Td ta="right">{(row.findings ?? 0).toLocaleString()}</Table.Td>
                <Table.Td ta="right"><Text size="sm" c={(row.unprotected ?? 0) > 0 ? 'orange' : undefined} fw={(row.unprotected ?? 0) > 0 ? 700 : 400}>{(row.unprotected ?? 0).toLocaleString()}</Text></Table.Td>
              </Table.Tr>)}</Table.Tbody>
            </Table></div>}
    </div>
  </section>;
}

function Donut({ scanned, notScanned }: { scanned: number; notScanned: number }) {
  const total = scanned + notScanned;
  const radius = 70;
  const circumference = 2 * Math.PI * radius;
  const scannedLength = total ? (scanned / total) * circumference : 0;
  const percent = total ? Math.round((scanned / total) * 100) : 0;
  return <div className={styles.donutWrap}>
    <svg viewBox="0 0 220 220" className={styles.donut} role="img" aria-label={`${scanned} of ${total} data sources scanned`}>
      <circle cx="110" cy="110" r={radius} fill="none" stroke="var(--mantine-color-orange-5)" strokeWidth="34"><title>{`Not scanned: ${notScanned}`}</title></circle>
      {scannedLength > 0 ? <circle cx="110" cy="110" r={radius} fill="none" stroke="var(--mantine-color-green-6)" strokeWidth="34"
        strokeDasharray={`${scannedLength} ${circumference}`} transform="rotate(-90 110 110)"><title>{`Scanned: ${scanned}`}</title></circle> : null}
      <text x="110" y="106" textAnchor="middle" style={{ fontSize: 30, fontWeight: 750, fill: 'var(--forge-ink)' }}>{percent}%</text>
      <text x="110" y="128" textAnchor="middle" style={{ fontSize: 12, fill: 'var(--forge-muted)' }}>scanned</text>
    </svg>
    <div className={styles.legend}>
      <span className={styles.legendItem}><span className={styles.swatch} style={{ background: 'var(--mantine-color-green-6)' }} />Scanned {scanned}</span>
      <span className={styles.legendItem}><span className={styles.swatch} style={{ background: 'var(--mantine-color-orange-5)' }} />Not scanned {notScanned}</span>
    </div>
  </div>;
}

function TrendChart({ rows, visible }: { rows: TrendRow[]; visible: ExecutiveOverview['visible'] }) {
  const series = SERIES.filter((item) => (item.key === 'discovery' ? visible.pii : item.key === 'masking' ? visible.provisioning : visible.synthetic));
  const totals = rows.map((row) => series.reduce((sum, item) => sum + (row[item.key] ?? 0), 0));
  const layout = { totals, maxRuns: runAxisMax(Math.max(...totals, 0)), maxMinutes: minuteAxisMax(Math.max(...rows.map((row) => row.durationMinutes), 0)) };
  if (!series.length) return <div className={styles.empty}>Run history needs discovery, provisioning or synthetic access.</div>;
  const width = 640, height = 270, left = 42, right = 56, top = 14, bottom = 44;
  const plotW = width - left - right, plotH = height - top - bottom;
  const band = plotW / Math.max(rows.length, 1);
  const barW = Math.min(38, band * 0.55);
  const y = (value: number) => top + plotH - (value / layout.maxRuns) * plotH;
  const yMinutes = (value: number) => top + plotH - (value / layout.maxMinutes) * plotH;
  const ticks = [0, 0.25, 0.5, 0.75, 1];
  const points = rows.map((row, index) => `${left + band * index + band / 2},${yMinutes(row.durationMinutes)}`).join(' ');
  const anyRuns = layout.totals.some((total) => total > 0);
  return <>
    <svg viewBox={`0 0 ${width} ${height}`} className={styles.chart} role="img" aria-label="Runs per month and total run time">
      {ticks.map((tick) => <g key={tick}>
        <line className={styles.gridLine} x1={left} x2={width - right} y1={top + plotH - tick * plotH} y2={top + plotH - tick * plotH} />
        <text className={styles.axis} x={left - 8} y={top + plotH - tick * plotH + 4} textAnchor="end">{Math.round(layout.maxRuns * tick)}</text>
        <text className={styles.axis} x={width - right + 8} y={top + plotH - tick * plotH + 4}>{minutes(layout.maxMinutes * tick)}</text>
      </g>)}
      {rows.map((row, index) => {
        let base = 0;
        const x = left + band * index + (band - barW) / 2;
        const tip = [monthLabel(row.month), ...series.map((item) => `${item.label}: ${row[item.key] ?? 0}`), `Failed: ${row.failed}`, `Run time: ${minutes(row.durationMinutes)}`].join('\n');
        return <g key={row.month}>
          {series.map((item) => {
            const value = row[item.key] ?? 0;
            if (!value) return null;
            const y0 = y(base), y1 = y(base + value);
            base += value;
            return <rect key={item.key} x={x} y={y1} width={barW} height={Math.max(0, y0 - y1)} fill={item.color} rx={3}><title>{tip}</title></rect>;
          })}
          {row.failed > 0 ? <text x={x + barW / 2} y={y(base) - 5} textAnchor="middle" style={{ fontSize: 11, fontWeight: 700, fill: 'var(--mantine-color-red-6)' }}>{row.failed} failed</text> : null}
          <rect x={left + band * index} y={top} width={band} height={plotH} fill="transparent"><title>{tip}</title></rect>
          <text className={styles.axis} x={left + band * index + band / 2} y={height - bottom + 18} textAnchor="middle">{monthLabel(row.month)}</text>
        </g>;
      })}
      <polyline className={styles.durationLine} points={points} />
      {rows.map((row, index) => <circle key={row.month} cx={left + band * index + band / 2} cy={yMinutes(row.durationMinutes)} r={3.5} fill="var(--mantine-color-orange-6)"><title>{`${monthLabel(row.month)} run time: ${minutes(row.durationMinutes)}`}</title></circle>)}
      <text className={styles.axis} x={12} y={top + plotH / 2} transform={`rotate(-90 12 ${top + plotH / 2})`} textAnchor="middle">Runs</text>
      <text className={styles.axis} x={width - 10} y={top + plotH / 2} transform={`rotate(90 ${width - 10} ${top + plotH / 2})`} textAnchor="middle">Run time</text>
    </svg>
    <div className={styles.legend}>
      {series.map((item) => <span key={item.key} className={styles.legendItem}><span className={styles.swatch} style={{ background: item.color }} />{item.label}</span>)}
      <span className={styles.legendItem}><span className={styles.swatch} style={{ background: 'var(--mantine-color-orange-6)', height: 3 }} />Run time</span>
    </div>
    {!anyRuns ? <Text className={styles.note} ta="center" mt={6}>No runs recorded in this period.</Text> : null}
  </>;
}

/** Four whole-number steps that fit the tallest bar (1, 2, 3, 5 × 10^n per step). */
function runAxisMax(value: number) {
  const raw = Math.max(value, 1) / 4;
  const power = Math.pow(10, Math.floor(Math.log10(raw)));
  for (const multiple of [1, 2, 3, 5, 10]) {
    const step = multiple * power;
    if (step >= raw && Number.isInteger(step)) return step * 4;
  }
  return Math.ceil(raw) * 4;
}

/** Four steps in clock units (minutes, then hours, then days). */
function minuteAxisMax(value: number) {
  const raw = Math.max(value, 1) / 4;
  const steps = [1, 2, 5, 10, 15, 30, 60, 120, 180, 240, 360, 480, 720, 1440, 2880, 7200, 14400];
  return (steps.find((step) => step >= raw) ?? Math.ceil(raw / 1440) * 1440) * 4;
}

function minutes(value: number) {
  if (value >= 2880) return `${Math.round(value / 1440)} d`;
  if (value >= 120) return `${Math.round(value / 60)} h`;
  if (value >= 10) return `${Math.round(value)} min`;
  return `${Math.round(value * 10) / 10} min`;
}

function monthLabel(month: string) {
  const [year, number] = month.split('-').map(Number);
  if (!year || !number) return month;
  return new Date(Date.UTC(year, number - 1, 1)).toLocaleString([], { month: 'short', year: '2-digit', timeZone: 'UTC' });
}

const ACRONYMS = new Set(['ABN', 'DOB', 'SSN', 'PAN', 'IBAN', 'BIC', 'IP', 'ID', 'PII', 'TFN', 'NHS', 'NI', 'VAT', 'GST', 'MAC', 'URL', 'ZIP', 'MRN', 'UK', 'US']);

/** EMAIL → Email, CREDIT_CARD → Credit card, DOB → DOB. */
function label(type: string) {
  return type.split('_').filter(Boolean).map((word, index) => {
    const upper = word.toUpperCase();
    if (ACRONYMS.has(upper)) return upper;
    const lower = word.toLowerCase();
    return index === 0 ? lower.charAt(0).toUpperCase() + lower.slice(1) : lower;
  }).join(' ');
}

function words(value: string) {
  return value.toLowerCase().replaceAll('_', ' ').replace(/^./, (c) => c.toUpperCase());
}

function when(value?: string | null) {
  if (!value || !Number.isFinite(Date.parse(value))) return 'time unavailable';
  return new Date(value).toLocaleString([], { month: 'short', day: 'numeric', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}
