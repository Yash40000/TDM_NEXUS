'use client';
import { useMemo, useState } from 'react';
import { Alert, Button, Checkbox, Group, Paper, Select, Text, TextInput } from '@mantine/core';
import { IconListSearch, IconSearch, IconShieldCheck } from '@tabler/icons-react';
import { apiFetch, apiFormPost } from '@/lib/api';
import { FindingsWorkspaceTable } from '@/features/pii-discovery/components';
import { defaultFunctionForPii } from '@/features/pii-discovery/utils';
import type { DiscoveryFinding } from '@/features/pii-discovery/types';
import reviewStyles from '@/features/pii-discovery/discovery-review.module.css';
import { useUnstructuredFunctions } from './hooks';
import type { FileColumnScan, UnstructuredProfile } from './types';

const TEXT_RULES = 'TEXT_RULES';
const NOT_DETECTED = 'NOT_DETECTED';

/** Every text-extractable file can be reviewed; unsupported media fails closed on the server. */
export const discoverable = (file: File | null) => !!file;

type FileFinding = DiscoveryFinding & { selector: string };

/**
 * File findings use the database discovery review table itself: the same rows, classification and
 * confidence, Configure dialog (function library, parameters) and approve / not-PII decisions.
 * Detected columns start as SUGGESTED; columns discovery found nothing in start as not PII and can
 * still be approved. Only APPROVED columns are saved into the masking profile.
 */
export function ColumnDiscovery({ file, canScan, canSave, onSaved }: {
  file: File;
  canScan: boolean;
  canSave: boolean;
  onSaved: (profile: UnstructuredProfile) => void;
}) {
  const functionsQuery = useUnstructuredFunctions();
  const [scan, setScan] = useState<{ file: File; result: FileColumnScan } | null>(null);
  const [findings, setFindings] = useState<FileFinding[]>([]);
  const [selectedIds, setSelectedIds] = useState<number[]>([]);
  const [sheetFilter, setSheetFilter] = useState<string | null>(null);
  const [typeFilter, setTypeFilter] = useState<string | null>(null);
  const [statusFilter, setStatusFilter] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [name, setName] = useState('');
  const [busy, setBusy] = useState<'scan' | 'save' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [savedName, setSavedName] = useState<string | null>(null);
  const current = scan?.file === file ? scan.result : null;
  const functions = useMemo(() => [TEXT_RULES, ...(functionsQuery.data?.functions || [])], [functionsQuery.data]);

  const visible = useMemo(() => {
    const query = search.trim().toLowerCase();
    return findings.filter(row => (!sheetFilter || row.tableName === sheetFilter)
      && (!typeFilter || row.piiType === typeFilter)
      && (!statusFilter || row.status === statusFilter)
      && (!query || [row.tableName, row.columnName, row.piiType, row.suggestedFunction, row.suggestedParam1, row.suggestedParam2]
        .filter(Boolean).join(' ').toLowerCase().includes(query)));
  }, [findings, search, sheetFilter, statusFilter, typeFilter]);
  const visibleIds = new Set(visible.map(row => row.id));
  const selected = selectedIds.filter(id => visibleIds.has(id));
  const approved = findings.filter(row => row.status === 'APPROVED');
  const sheets = [...new Set(findings.map(row => row.tableName))];
  const types = [...new Set(findings.map(row => row.piiType))].sort();
  const statuses = [...new Set(findings.map(row => row.status))].sort();

  const discover = async () => {
    if (!canScan || busy) return;
    setBusy('scan'); setError(null); setSavedName(null);
    try {
      const form = new FormData(); form.append('file', file);
      const result = await apiFormPost<FileColumnScan>('/api/unstructured/scan', form);
      let id = 0;
      const rows: FileFinding[] = result.sheets.flatMap(sheet => sheet.columns.map(column => {
        const piiType = column.piiType || NOT_DETECTED;
        return {
          id: ++id,
          dataSourceId: 0,
          tableName: sheet.name || result.fileName,
          columnName: column.name,
          dataType: sheet.hidden ? 'text · hidden sheet' : 'text',
          piiType,
          confidence: column.confidence ?? 0,
          suggestedFunction: column.function || (column.piiType ? defaultFunctionForPii(piiType) : null),
          suggestedParam1: column.param1 || null,
          suggestedParam2: column.param2 || null,
          status: column.piiType ? 'SUGGESTED' : 'REJECTED',
          sampleValue: column.sample || (column.textFindings.length ? 'Contains ' + column.textFindings.join(', ') : null),
          selector: column.selector
        };
      }));
      setScan({ file, result }); setFindings(rows); setSelectedIds([]);
      setSheetFilter(null); setTypeFilter(null); setStatusFilter(null); setSearch('');
      setName(file.name.replace(/\.[^.]+$/, '') + ' · approved file fields');
    } catch (failure) { setError(failure instanceof Error ? failure.message : 'Column discovery failed.'); }
    finally { setBusy(null); }
  };

  const update = (id: number, body: Record<string, string | null>) => {
    setSavedName(null);
    setFindings(rows => rows.map(row => {
      if (row.id !== id) return row;
      const next = { ...row };
      if (body.status) next.status = body.status;
      if ('suggestedFunction' in body) next.suggestedFunction = body.suggestedFunction;
      if ('suggestedParam1' in body) next.suggestedParam1 = body.suggestedParam1;
      if ('suggestedParam2' in body) next.suggestedParam2 = body.suggestedParam2;
      // Approving a column discovery missed needs a function; start from the safe default.
      if (next.status === 'APPROVED' && !next.suggestedFunction) next.suggestedFunction = defaultFunctionForPii(next.piiType);
      return next;
    }));
  };
  const bulk = (status: 'APPROVED' | 'REJECTED') => {
    selected.forEach(id => update(id, { status }));
    setSelectedIds([]);
  };

  const save = async () => {
    if (!canSave || busy || !approved.length || !name.trim()) return;
    setBusy('save'); setError(null);
    try {
      const profile = await apiFetch<UnstructuredProfile>('/api/unstructured/scan/profile', {
        method: 'POST',
        body: JSON.stringify({
          name: name.trim(),
          columns: approved.map(row => ({
            selector: row.selector,
            piiType: row.piiType === NOT_DETECTED ? 'CUSTOM' : row.piiType,
            function: row.suggestedFunction || defaultFunctionForPii(row.piiType),
            param1: row.suggestedParam1 || '',
            param2: row.suggestedParam2 || ''
          }))
        })
      });
      setSavedName(profile.name);
      onSaved(profile);
    } catch (failure) { setError(failure instanceof Error ? failure.message : 'The approved columns could not be saved.'); }
    finally { setBusy(null); }
  };

  return <Paper className="pii-panel pii-findings-panel" p={0} mt="sm">
    <div className="pii-panel-head">
      <div>
        <Text fw={760}>{current ? `${visible.length} matching findings · ${selected.length} selected` : 'Discover fields and content paths'}</Text>
        <Text size="sm" c="dimmed">{current
          ? 'Review each sampled field or path: configure its masking rule, then approve it or mark it not PII. Only approved selectors are saved.'
          : 'Inspect this file’s columns, JSON/XML paths, HTML elements or extractable text. Approve the suggested rules and review any paths discovery could not classify.'}</Text>
      </div>
      <Group gap="xs">
        {current && canSave ? <>
          <Button size="xs" variant="default" disabled={!selected.length} onClick={() => bulk('APPROVED')}>Approve selected ({selected.length})</Button>
          <Button size="xs" variant="light" color="red" disabled={!selected.length} onClick={() => bulk('REJECTED')}>Mark selected not PII ({selected.length})</Button>
        </> : null}
        <Button size="xs" variant={current ? 'subtle' : 'filled'} leftSection={<IconListSearch size={15} />} loading={busy === 'scan'} disabled={!canScan || busy !== null} onClick={() => void discover()}>{current ? 'Discover again' : 'Discover fields'}</Button>
      </Group>
    </div>
    {!canScan && <Text size="xs" c="dimmed" px="md" pb="sm">File discovery needs permission to run file masking.</Text>}
    {error && <Alert mx="md" mb="sm" color="red" withCloseButton onClose={() => setError(null)}>{error}</Alert>}
    {current && <>
      {current.format === 'DOCUMENT' && <Alert color="yellow" mx="md" mt="sm">Document discovery examines extracted text. Masking produces a text file, so layout and embedded objects are not preserved. Image-only pages need OCR.</Alert>}
      <div className={reviewStyles.filters}>
        <Select aria-label="Filter findings by section" placeholder={current.format === 'EXCEL' ? 'All sheets' : 'All sections'} data={sheets} value={sheetFilter} onChange={setSheetFilter} searchable clearable nothingFoundMessage="No matching section" disabled={sheets.length < 2} />
        <TextInput leftSection={<IconSearch size={15} />} aria-label="Search findings" placeholder="Search field, type or masking rule" value={search} onChange={event => setSearch(event.currentTarget?.value || '')} spellCheck={false} />
        <Select aria-label="Filter findings by PII type" placeholder="Any PII type" data={types} value={typeFilter} onChange={setTypeFilter} clearable searchable />
        <Select aria-label="Filter findings by status" placeholder="Any status" data={statuses} value={statusFilter} onChange={setStatusFilter} clearable />
        <Button size="xs" variant="subtle" onClick={() => { setSheetFilter(null); setSearch(''); setTypeFilter(null); setStatusFilter(null); setSelectedIds([]); }}>Reset filters</Button>
      </div>
      {canSave && visible.length ? <Group px="md" py="xs" justify="space-between">
        <Checkbox label={`Select all ${visible.length} matching findings`} checked={selected.length === visible.length} indeterminate={selected.length > 0 && selected.length < visible.length} onChange={event => setSelectedIds(event.currentTarget.checked ? visible.map(row => row.id) : [])} />
        {selected.length ? <Button size="compact-xs" variant="subtle" onClick={() => setSelectedIds([])}>Clear selection</Button> : null}
      </Group> : null}
      <FindingsWorkspaceTable
        key={file.name + ':' + file.size + ':' + file.lastModified}
        rows={visible}
        functions={functions}
        updating={busy !== null}
        canManage={canSave}
        onUpdate={update}
        selectedIds={selected}
        onSelect={(id, checked) => setSelectedIds(ids => checked ? [...new Set([...ids, id])] : ids.filter(value => value !== id))}
      />
      <Group align="flex-end" p="md">
        <TextInput label="Save approved fields as a masking profile" value={name} maxLength={200} disabled={!canSave || busy !== null} onChange={event => setName(event.currentTarget.value)} style={{ flex: 1 }} />
        <Button leftSection={<IconShieldCheck size={16} />} loading={busy === 'save'} disabled={!canSave || !approved.length || !name.trim() || busy !== null} onClick={() => void save()}>Save {approved.length} approved field{approved.length === 1 ? '' : 's'}</Button>
      </Group>
      <Text size="xs" c="dimmed" px="md" pb="md">{!canSave ? 'Approving columns needs masking-profile management permission.'
        : savedName ? 'Saved as "' + savedName + '" and selected for this run. Start masking when ready.'
          : !approved.length ? 'Approve at least one column. Suggested columns are not masked until approved, as in PII Discovery.'
            : 'Text rules (free text) applies the baseline text patterns inside the column. The profile masks exactly these columns in files with the same layout.'}</Text>
    </>}
  </Paper>;
}
