'use client';

import { useRef, useState } from 'react';
import { Alert, Badge, Button, Code, Collapse, Group, Modal, ScrollArea, SegmentedControl, Select, Stack, Text, Textarea, TextInput } from '@mantine/core';
import { useColumns } from '../hooks';

export function normalizeTableCondition(value: string) {
  const trimmed = value.trim();
  return trimmed.replace(/^where\b\s*/i, '').trim();
}

function quoteColumn(column: string, kind: string) {
  if (['MYSQL', 'MARIADB'].includes(kind)) return '`' + column.replaceAll('`', '``') + '`';
  if (['SQLSERVER', 'MSSQL', 'SQL_SERVER'].includes(kind)) return '[' + column.replaceAll(']', ']]') + ']';
  return '"' + column.replaceAll('"', '""') + '"';
}

export function textCondition(column: string, operator: string, value: string, kind: string) {
  if (!column) return '';
  const name = quoteColumn(column, kind);
  if (operator === 'null' || operator === 'not-null') return `${name} IS ${operator === 'not-null' ? 'NOT ' : ''}NULL`;
  const literal = value.replaceAll("'", "''");
  if (operator === 'equals' || operator === 'not-equals') return `${name} ${operator === 'equals' ? '=' : '<>'} '${literal}'`;
  const pattern = literal.replaceAll('!', '!!').replaceAll('%', '!%').replaceAll('_', '!_');
  return `${name} LIKE '${operator !== 'starts' ? '%' : ''}${pattern}${operator !== 'ends' ? '%' : ''}' ESCAPE '!'`;
}

export function TableConditionEditor({ table, sourceId, schema, kind, initialValue, readOnly, onClose, onApply }: {
  table: string; sourceId: number | null; schema?: string | null; kind: string; initialValue: string; readOnly: boolean;
  onClose: () => void; onApply: (condition: string) => void;
}) {
  const [mode, setMode] = useState('sql');
  const [sql, setSql] = useState(initialValue);
  const [column, setColumn] = useState<string | null>(null);
  const [operator, setOperator] = useState('equals');
  const [value, setValue] = useState('');
  const [browseOpened, setBrowseOpened] = useState(false);
  const [columnSearch, setColumnSearch] = useState('');
  const sqlInput = useRef<HTMLTextAreaElement>(null);
  const columns = useColumns(sourceId, table, schema, mode === 'text' || browseOpened);
  const chooseColumn = (name: string) => {
    if (readOnly) return;
    if (mode === 'text') setColumn(name);
    else {
      const start = sqlInput.current?.selectionStart ?? sql.length;
      const end = sqlInput.current?.selectionEnd ?? start;
      const before = sql.slice(0, start), after = sql.slice(end);
      const token = `${/[\w"\]`]$/.test(before) ? ' ' : ''}${quoteColumn(name, kind)}${/^[\w"\[`]/.test(after) ? ' ' : ''}`;
      setSql(before + token + after);
      requestAnimationFrame(() => { sqlInput.current?.focus(); sqlInput.current?.setSelectionRange(start + token.length, start + token.length); });
    }
    setBrowseOpened(false);
  };
  const visibleColumns = (columns.data || []).filter(c => `${c.column} ${c.type || ''}`.toLowerCase().includes(columnSearch.trim().toLowerCase()));
  const condition = normalizeTableCondition(mode === 'sql' ? sql : textCondition(column || '', operator, value, kind));
  const error = /^\s*(select|with|insert|update|delete|drop|alter|create|truncate|exec|call)\b/i.test(condition)
    ? 'Enter a WHERE condition, not a complete SQL statement.'
    : /^where\s*$/i.test(sql.trim()) && mode === 'sql' ? 'Add a condition after WHERE, or clear it to remove the filter.'
      : condition.length > 8000 ? 'Use at most 8,000 characters.' : null;
  const columnOptions = (columns.data || []).map(c => ({ value: c.column, label: c.column }));
  return <Modal opened onClose={onClose} title={`Selection condition · ${table}`} size="lg" centered zIndex={350}>
    <Stack gap="md">
      <Text size="sm" c="dimmed">Narrow the subset for this table. Related rows still follow your traversal rules. Applying edits does not query or change database records.</Text>
      <SegmentedControl value={mode} onChange={setMode} data={[{ value: 'sql', label: 'SQL condition' }, { value: 'text', label: 'Text match builder' }]} />
      <Group justify="space-between" gap="xs">
        <Text size="xs" c="dimmed" style={{ overflowWrap: 'anywhere' }}>{[schema, table].filter(Boolean).join('.')}</Text>
        <Button size="xs" variant="light" aria-expanded={browseOpened} aria-controls="condition-column-browser" onClick={() => setBrowseOpened(open => !open)}>{browseOpened ? 'Hide columns' : 'Browse columns'}</Button>
      </Group>
      <Collapse in={browseOpened}>
        <Stack id="condition-column-browser" gap="xs" p="sm" style={{ border: '1px solid var(--mantine-color-default-border)', borderRadius: 8 }}>
          <TextInput label="Find a source column" placeholder="Search column name or data type" value={columnSearch} onChange={e => setColumnSearch(e.currentTarget.value)} />
          <Text size="xs" c="dimmed">{mode === 'sql' ? 'Select a column to insert its quoted name at the cursor, replacing selected text.' : 'Select a column to use in the text condition.'}</Text>
          {columns.isError ? <Alert color="red">Column metadata unavailable. <Button variant="subtle" size="compact-xs" onClick={() => void columns.refetch()}>Retry column browser</Button></Alert>
            : columns.isFetching ? <Text size="sm" role="status">Loading source columns…</Text>
              : !visibleColumns.length ? <Text size="sm" c="dimmed">{columns.data?.length ? 'No columns match your search.' : 'No source columns are visible. Check the source table and metadata access.'}</Text>
                : <ScrollArea.Autosize mah={220} type="auto"><Stack gap={4}>
                  {visibleColumns.map(c => <Group key={c.column} justify="space-between" wrap="nowrap" gap="xs">
                    <Button variant="subtle" size="sm" disabled={readOnly} aria-label={`Use column ${c.column}`} onClick={() => chooseColumn(c.column)} styles={{ inner: { justifyContent: 'flex-start' }, label: { whiteSpace: 'normal', overflowWrap: 'anywhere' } }} style={{ flex: 1, minWidth: 0, height: 'auto', paddingBlock: 8 }}>{c.column}</Button>
                    <Badge variant="light" color="gray" style={{ flexShrink: 0 }}>{c.type || 'Unknown type'}</Badge>
                  </Group>)}
                </Stack></ScrollArea.Autosize>}
        </Stack>
      </Collapse>
      {mode === 'sql' ? <Textarea ref={sqlInput} label="SQL / WHERE condition" description="WHERE is optional. Use AND, OR, IN, LIKE, comparisons, or database-supported expressions. Full SELECT statements are not supported."
        placeholder="WHERE status = 'ACTIVE' AND balance > 1000" minRows={7} maxRows={14} autosize value={sql} readOnly={readOnly} onChange={e => setSql(e.currentTarget.value)} error={error} styles={{ input: { fontFamily: 'monospace' } }} /> : <Stack gap="sm">
        {columns.isError ? <Alert color="red">Source columns could not load. <Button size="compact-xs" variant="subtle" onClick={() => void columns.refetch()}>Retry columns</Button></Alert> : null}
        <Select label="Text column" searchable comboboxProps={{ zIndex: 400 }} placeholder={columns.isFetching ? 'Loading columns…' : 'Search source columns'} data={columnOptions} value={column} onChange={setColumn} disabled={readOnly || columns.isFetching} />
        <Select label="Match" comboboxProps={{ zIndex: 400 }} data={[{ value: 'equals', label: 'Equals' }, { value: 'not-equals', label: 'Does not equal' }, { value: 'contains', label: 'Contains text' }, { value: 'starts', label: 'Starts with' }, { value: 'ends', label: 'Ends with' }, { value: 'null', label: 'Is null' }, { value: 'not-null', label: 'Is not null' }]} value={operator} onChange={v => setOperator(v || 'equals')} disabled={readOnly} />
        {!['null', 'not-null'].includes(operator) ? <TextInput label="Text to match" description="Text is treated literally, including quotes, % and _. Case sensitivity follows your database." value={value} onChange={e => setValue(e.currentTarget.value)} disabled={readOnly} /> : null}
        <Text size="xs" c="dimmed">For numeric or date comparisons, use SQL condition. Building a text match replaces the existing condition when applied.</Text>
        <Button variant="subtle" size="xs" disabled={!column} onClick={() => { setSql(condition); setMode('sql'); }}>Continue editing as SQL</Button>
      </Stack>}
      <div><Text fw={600} size="sm" mb={5}>Condition to save</Text><Code block style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{condition || 'No extra table condition'}</Code></div>
      <Text size="xs" c="dimmed">This is not a database syntax check. Save scope & mappings, then Preview plan to evaluate the saved selection.</Text>
      <Group justify="space-between">
        <Button variant="subtle" color="red" disabled={readOnly} onClick={() => { setSql(''); setMode('sql'); }}>Clear condition</Button>
        <Group gap="xs"><Button variant="default" onClick={onClose}>Cancel</Button><Button disabled={readOnly || !!error || (mode === 'text' && !column)} onClick={() => onApply(condition)}>Apply condition</Button></Group>
      </Group>
    </Stack>
  </Modal>;
}
