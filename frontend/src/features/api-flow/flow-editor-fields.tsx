'use client';

import { useMemo, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Code, Group, Popover, ScrollArea, SegmentedControl, Select, Stack, Text, Textarea, TextInput, UnstyledButton } from '@mantine/core';
import { IconLink, IconPlus, IconSearch, IconTrash } from '@tabler/icons-react';
import type { FlowDefinition, Json, RunEvidence } from './types';
import { FLOW_OUTPUT, FLOW_START, graphForDefinition } from './flow-graph';
import './flow-editor.css';

export const pretty = (value: unknown): string => JSON.stringify(value ?? null, null, 2);
export function parseObject(text: string, label: string): Record<string, Json> {
  const value: unknown = JSON.parse(text);
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error(`${label} must be a JSON object.`);
  return value as Record<string, Json>;
}

export type ValueKind = 'text' | 'number' | 'boolean' | 'null' | 'binding' | 'json';
export type ValueDraft = { kind: ValueKind; text: string };
export type FieldDraft = { id: string; name: string; value: ValueDraft };
export type ObjectDraft = { mode: 'fields' | 'advanced'; rows: FieldDraft[]; raw: string };
export type BindingOption = { path: string; label: string; source: string; sample?: Json };
let fieldSequence = 0;
const nextId = () => `flow-field-${++fieldSequence}`;
const isObject = (value: Json | undefined): value is Record<string, Json> => !!value && typeof value === 'object' && !Array.isArray(value);

export function valueDraft(value: Json): ValueDraft {
  if (value === null) return { kind: 'null', text: '' };
  if (typeof value === 'string') return { kind: /^\{\{\s*[A-Za-z0-9_.-]+\s*}}$/.test(value) ? 'binding' : 'text', text: value };
  if (typeof value === 'number') return { kind: 'number', text: String(value) };
  if (typeof value === 'boolean') return { kind: 'boolean', text: String(value) };
  return { kind: 'json', text: pretty(value) };
}

export function readValue(value: ValueDraft, label: string): Json {
  if (value.kind === 'null') return null;
  if (value.kind === 'text') return value.text;
  if (value.kind === 'binding') {
    if (!/^\{\{\s*[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+\s*}}$/.test(value.text)) throw new Error(`${label}: choose a data field or enter a complete {{source.field}} binding.`);
    return value.text;
  }
  if (value.kind === 'boolean') {
    if (!['true', 'false'].includes(value.text)) throw new Error(`${label}: choose true or false.`);
    return value.text === 'true';
  }
  if (value.kind === 'number') {
    const number = Number(value.text);
    if (!value.text.trim() || !Number.isFinite(number)) throw new Error(`${label}: enter a valid number.`);
    return number;
  }
  try { return JSON.parse(value.text) as Json; } catch { throw new Error(`${label}: the nested JSON value is invalid.`); }
}

export function objectDraft(value: Json | undefined): ObjectDraft {
  return {
    mode: isObject(value) ? 'fields' : 'advanced',
    rows: isObject(value) ? Object.entries(value).map(([name, item]) => ({ id: nextId(), name, value: valueDraft(item) })) : [],
    raw: pretty(value),
  };
}

export function readObject(draft: ObjectDraft, label: string, options?: { identifiers?: boolean; scalar?: boolean }): Record<string, Json> {
  let result: Record<string, Json>;
  if (draft.mode === 'advanced') result = parseObject(draft.raw, label);
  else {
    result = Object.create(null) as Record<string, Json>;
    for (const row of draft.rows) {
      if (!row.name.trim()) throw new Error(`${label}: every field needs a name.`);
      if (Object.hasOwn(result, row.name)) throw new Error(`${label}: field “${row.name}” is duplicated.`);
      result[row.name] = readValue(row.value, `${label}, ${row.name}`);
    }
  }
  for (const [name, value] of Object.entries(result)) {
    if (options?.identifiers && !/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(name)) throw new Error(`${label}: field “${name}” must start with a letter and use letters, numbers or underscores.`);
    if (options?.scalar && (value === null || typeof value === 'object')) throw new Error(`${label}: “${name}” must be a non-null text, number, boolean or binding value.`);
  }
  return result;
}

export function readJsonObjectOrValue(draft: ObjectDraft, label: string): Json {
  if (draft.mode === 'fields') return readObject(draft, label);
  try { return JSON.parse(draft.raw) as Json; } catch { throw new Error(`${label}: check the advanced JSON.`); }
}

function flatten(value: Json, prefix: string, source: string, options: BindingOption[], depth = 0) {
  if (options.length >= 250 || depth > 5) return;
  if (prefix) options.push({ path: prefix, label: prefix.split('.').slice(1).join('.'), source, sample: value });
  if (Array.isArray(value)) {
    if (value.length) flatten(value[0], `${prefix}.0`, source, options, depth + 1);
  } else if (isObject(value)) {
    Object.entries(value).forEach(([key, item]) => {
      if (/^[A-Za-z0-9_-]+$/.test(key)) flatten(item, prefix ? `${prefix}.${key}` : key, source, options, depth + 1);
    });
  }
}

/** A field is available only if its node runs on every path to the selected node. */
function guaranteedPredecessors(definition: FlowDefinition, target: string): Set<string> {
  const edges = graphForDefinition(definition).edges.filter(edge => edge.port !== 'repeat');
  const reachable = new Set<string>();
  const pending = [FLOW_START];
  while (pending.length) {
    const current = pending.shift()!;
    if (reachable.has(current)) continue;
    reachable.add(current);
    edges.filter((edge) => edge.source === current).forEach((edge) => pending.push(edge.target));
  }
  if (!reachable.has(target)) return new Set();
  const dominators = new Map<string, Set<string>>([...reachable].map((node) => [node, node === FLOW_START ? new Set([FLOW_START]) : new Set(reachable)]));
  for (let pass = 0; pass < reachable.size; pass++) {
    let changed = false;
    for (const node of reachable) {
      if (node === FLOW_START) continue;
      const parents = edges.filter((edge) => edge.target === node && reachable.has(edge.source)).map((edge) => dominators.get(edge.source)!);
      const common = new Set(parents.length ? [...parents[0]].filter((candidate) => parents.every((parent) => parent.has(candidate))) : []);
      common.add(node);
      const previous = dominators.get(node)!;
      if (common.size !== previous.size || [...common].some((candidate) => !previous.has(candidate))) { dominators.set(node, common); changed = true; }
    }
    if (!changed) break;
  }
  const result = new Set(dominators.get(target));
  result.delete(target); result.delete(FLOW_START);
  return result;
}

export function bindingOptions(definition?: FlowDefinition, index = definition?.steps.length ?? 0, evidence: RunEvidence[] = []): BindingOption[] {
  const options: BindingOption[] = [];
  if (!definition) return options;
  Object.entries(definition.inputs).forEach(([key, value]) => flatten(value, `input.${key}`, 'Run inputs', options));
  Object.keys(definition.generators).forEach((key) => options.push({ path: `generated.${key}`, label: key, source: 'Generated fields' }));
  options.push({ path: 'run.id', label: 'Run ID', source: 'Run context' }, { path: 'run.startedAt', label: 'Run timestamp', source: 'Run context' });
  const guaranteed = guaranteedPredecessors(definition, definition.steps[index]?.key || FLOW_OUTPUT);
  const selected = definition.steps[index];
  const loop = definition.steps.find(step => step.type === 'LOOP');
  const entry = loop && graphForDefinition(definition).edges.find(edge => edge.source === loop.key && edge.port === 'repeat')?.target;
  if (selected?.type === 'AI_AGENT' && loop && entry && guaranteedPredecessors(definition, loop.key).has(selected.key) && (selected.key === entry || guaranteed.has(entry))) {
    options.push({ path: 'loop.feedback', label: 'Reviewer feedback from previous round', source: 'Loop feedback', sample: '' }, { path: 'loop.iteration', label: 'Current round (starts at 1)', source: 'Loop round', sample: 1 });
  }
  const first = definition.steps.find((step) => 'pagination' in step && step.pagination);
  const pagination = first && 'pagination' in first ? first.pagination : undefined;
  if (!pagination) options.push({ path: 'record.index', label: 'Record number', source: 'Run context' }, { path: 'record.key', label: 'Unique record key', source: 'Run context' });
  if (pagination && first && guaranteed.has(first.key)) {
    const sample = [...evidence].reverse().find((event) => event.stepKey === first.key && isObject(event.response));
    let items: Json | undefined = sample?.response;
    for (const part of pagination.itemsPath.split('.')) items = isObject(items) ? items[part] : undefined;
    if (Array.isArray(items) && isObject(items[0])) Object.entries(items[0]).forEach(([key, value]) => flatten(value, `record.${key}`, 'Current mined record', options));
  }
  definition.steps.filter((step) => guaranteed.has(step.key)).forEach((step) => {
    const sample = [...evidence].reverse().find((event) => event.stepKey === step.key && isObject(event.response));
    if (sample && isObject(sample.response)) Object.entries(sample.response).forEach(([key, value]) => flatten(value, `steps.${step.key}.${key}`, step.label || step.key, options));
    else if ('values' in step) Object.entries(step.values).forEach(([key, value]) => flatten(value, `steps.${step.key}.${key}`, step.label || step.key, options));
    else if ('responseFields' in step) Object.keys(step.responseFields).forEach((key) => options.push({ path: `steps.${step.key}.${key}`, label: key, source: `${step.label || step.key} · declared response` }));
    if (step.type === 'RETRIEVE') ['context', 'citations', 'count', 'needsReview'].forEach((key) => options.push({ path: `steps.${step.key}.${key}`, label: key, source: `${step.label || step.key} · retrieval evidence` }));
  });
  return [...new Map(options.map((option) => [option.path, option])).values()];
}

const sampleText = (value: Json | undefined) => value === undefined ? 'Available at run time' : typeof value === 'object' ? Array.isArray(value) ? `${value.length} items` : value === null ? 'null' : 'Object' : String(value);

export function BindingPicker({ options, onPick, label, disabled }: { options: BindingOption[]; onPick: (binding: string) => void; label: string; disabled?: boolean }) {
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const filtered = useMemo(() => options.filter((option) => `${option.path} ${option.source} ${sampleText(option.sample)}`.toLowerCase().includes(search.toLowerCase())), [options, search]);
  return <Popover opened={opened} onChange={setOpened} width={350} position="bottom-end" shadow="md" withinPortal>
    <Popover.Target><Button size="compact-xs" variant="light" color="violet" disabled={disabled} leftSection={<IconLink size={13} />} aria-label={`Insert binding for ${label}`} onClick={() => setOpened(!opened)}>Use data</Button></Popover.Target>
    <Popover.Dropdown className="flow-binding-popover"><Text fw={650} size="sm" mb="xs">Choose a data field</Text><TextInput autoFocus aria-label="Search available data fields" placeholder="Search inputs or earlier responses" leftSection={<IconSearch size={14} />} value={search} onChange={(event) => setSearch(event.currentTarget.value)} />
      <ScrollArea.Autosize mah={320} mt="xs"><Stack gap={3}>{filtered.map((option) => <UnstyledButton key={option.path} className="flow-binding-option" onClick={() => { onPick(`{{${option.path}}}`); setOpened(false); }}>
        <Text size="xs" c="dimmed">{option.source}</Text><Code>{option.path}</Code><Text size="xs" truncate>{sampleText(option.sample)}</Text>
      </UnstyledButton>)}</Stack>{!filtered.length ? <Text size="sm" c="dimmed" p="sm">{options.length ? 'No matching fields.' : 'Connect an earlier node or run this flow to discover response fields.'}</Text> : null}</ScrollArea.Autosize>
    </Popover.Dropdown>
  </Popover>;
}

export function ValueField({ value, onChange, label, readOnly, options = [], error, compact = false }: {
  value: ValueDraft; onChange: (value: ValueDraft) => void; label: string; readOnly: boolean; options?: BindingOption[]; error?: string; compact?: boolean;
}) {
  const changeKind = (kind: string | null) => {
    if (!kind) return;
    onChange({ kind: kind as ValueKind, text: kind === 'null' ? '' : kind === 'boolean' ? (value.text === 'true' ? 'true' : 'false') : value.text });
  };
  return <div className={`flow-value-field ${compact ? 'is-compact' : ''}`}>
    <Group gap="xs" justify="space-between" mb={5}><Text size="xs" fw={600}>{label}</Text><BindingPicker options={options} label={label} disabled={readOnly} onPick={(text) => onChange({ kind: 'binding', text })} /></Group>
    <div className="flow-value-controls"><Select aria-label={`${label} type`} value={value.kind} disabled={readOnly} onChange={changeKind} data={[{ value: 'text', label: 'Text' }, { value: 'number', label: 'Number' }, { value: 'boolean', label: 'Boolean' }, { value: 'null', label: 'Null' }, { value: 'binding', label: 'Binding' }, { value: 'json', label: 'Nested JSON' }]} allowDeselect={false} />
      {value.kind === 'null' ? <TextInput aria-label={label} value="null" readOnly variant="filled" /> : value.kind === 'boolean' ? <Select aria-label={label} value={value.text} data={['true', 'false']} disabled={readOnly} allowDeselect={false} onChange={(text) => onChange({ ...value, text: text || 'false' })} error={error} /> : value.kind === 'json' ? <Textarea aria-label={label} autosize minRows={2} maxRows={8} value={value.text} readOnly={readOnly} error={error} onChange={(event) => onChange({ ...value, text: event.currentTarget.value })} className="api-flow-json" spellCheck={false} /> : <TextInput aria-label={label} value={value.text} placeholder={value.kind === 'binding' ? '{{steps.previous.field}}' : value.kind === 'number' ? '0' : 'Enter a value'} readOnly={readOnly} error={error} onChange={(event) => onChange({ ...value, text: event.currentTarget.value })} classNames={{ input: value.kind === 'binding' ? 'flow-binding-input' : undefined }} />}
    </div>
  </div>;
}

export function ObjectFieldsEditor({ value, onChange, label, description, readOnly, options = [], nameLabel = 'Field name', emptyText = 'No fields yet.', addLabel = 'Add field', max = 50, allowAnyJson = false, validateNames = false, submitted = false }: {
  value: ObjectDraft; onChange: (value: ObjectDraft) => void; label: string; description?: string; readOnly: boolean; options?: BindingOption[]; nameLabel?: string; emptyText?: string; addLabel?: string; max?: number; allowAnyJson?: boolean; validateNames?: boolean; submitted?: boolean;
}) {
  const [modeError, setModeError] = useState<string | null>(null);
  const mode = (next: string) => {
    if (next === value.mode) return;
    try {
      if (next === 'advanced') onChange({ ...value, mode: 'advanced', raw: pretty(readObject(value, label)) });
      else onChange(objectDraft(parseObject(value.raw, label)));
      setModeError(null);
    } catch (issue) { setModeError(issue instanceof Error ? issue.message : 'Correct the JSON before switching to fields.'); }
  };
  const update = (id: string, patch: Partial<FieldDraft>) => onChange({ ...value, rows: value.rows.map((row) => row.id === id ? { ...row, ...patch } : row) });
  let jsonError: string | undefined;
  if (submitted && value.mode === 'advanced') try {
    if (allowAnyJson) readJsonObjectOrValue(value, label);
    else readObject(value, label);
  } catch (issue) { jsonError = issue instanceof Error ? issue.message : 'Invalid JSON'; }
  return <section className="flow-field-section">
    <Group justify="space-between" gap="xs" mb={description ? 4 : 'sm'}><Text fw={650} size="sm">{label}</Text><SegmentedControl size="xs" aria-label={`${label} editor mode`} value={value.mode} onChange={mode} data={[{ value: 'fields', label: 'Fields' }, { value: 'advanced', label: 'Advanced JSON' }]} /></Group>
    {description ? <Text size="xs" c="dimmed" mb="sm">{description}</Text> : null}
    {modeError ? <Alert color="red" mb="sm" py="xs">{modeError} Your current text is preserved.</Alert> : null}
    {value.mode === 'advanced' ? <Textarea label={`${label} (JSON)`} autosize minRows={5} maxRows={18} value={value.raw} readOnly={readOnly} error={jsonError} onChange={(event) => onChange({ ...value, raw: event.currentTarget.value })} className="api-flow-json" spellCheck={false} /> : <Stack gap="sm">
      {value.rows.map((row, index) => {
        const duplicate = value.rows.some((other) => other.id !== row.id && other.name === row.name);
        const nameError = submitted && (!row.name.trim() ? 'Enter a field name' : duplicate ? 'Field name must be unique' : validateNames && !/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(row.name) ? 'Use a letter, then letters, numbers or underscores' : undefined);
        let valueError: string | undefined;
        if (submitted) try { readValue(row.value, row.name || `Field ${index + 1}`); } catch (issue) { valueError = issue instanceof Error ? issue.message : 'Invalid value'; }
        return <div className="flow-field-row" key={row.id}><Group align="flex-start" wrap="nowrap" gap="sm"><TextInput className="flow-field-name" label={nameLabel} aria-label={`${label} field ${index + 1} name`} value={row.name} readOnly={readOnly} error={nameError} placeholder="fieldName" onChange={(event) => { const name = event.currentTarget.value; update(row.id, { name }); }} />{!readOnly ? <ActionIcon variant="subtle" color="gray" mt={25} aria-label={`Remove ${label} field ${row.name || index + 1}`} onClick={() => onChange({ ...value, rows: value.rows.filter((item) => item.id !== row.id) })}><IconTrash size={15} /></ActionIcon> : null}</Group><ValueField label={`${row.name || `Field ${index + 1}`} value`} value={row.value} readOnly={readOnly} options={options} error={valueError} onChange={(item) => update(row.id, { value: item })} /></div>;
      })}
      {!value.rows.length ? <Text className="flow-fields-empty" size="sm" c="dimmed">{emptyText}</Text> : null}
      {!readOnly ? <Button size="xs" variant="light" leftSection={<IconPlus size={13} />} disabled={value.rows.length >= max} onClick={() => onChange({ ...value, rows: [...value.rows, { id: nextId(), name: '', value: { kind: 'text', text: '' } }] })}>{addLabel}</Button> : null}
    </Stack>}
  </section>;
}

export function DataFieldsView({ options, empty }: { options: BindingOption[]; empty: string }) {
  const [search, setSearch] = useState('');
  const [copied, setCopied] = useState<string | null>(null);
  const filtered = options.filter((option) => `${option.path} ${option.source}`.toLowerCase().includes(search.toLowerCase()));
  return <Stack gap="sm"><TextInput aria-label="Search data fields" placeholder="Search data fields" value={search} leftSection={<IconSearch size={14} />} onChange={(event) => setSearch(event.currentTarget.value)} />{copied ? <Text size="xs" c="teal">Copied {copied}</Text> : null}
    {filtered.map((option) => <div className="flow-data-row" key={option.path}><Group justify="space-between" wrap="nowrap" gap="xs"><div><Text size="xs" c="dimmed">{option.source}</Text><Code>{option.path}</Code></div><ActionIcon variant="light" color="violet" aria-label={`Copy binding ${option.path}`} onClick={() => { void navigator.clipboard.writeText(`{{${option.path}}}`).then(() => setCopied(option.path)).catch(() => setCopied(null)); }}><IconLink size={14} /></ActionIcon></Group><Group gap="xs" mt={7} wrap="nowrap"><Badge variant="light" color="gray" size="xs">{option.sample === undefined ? 'field' : option.sample === null ? 'null' : Array.isArray(option.sample) ? 'array' : typeof option.sample}</Badge><Text size="xs" truncate>{sampleText(option.sample)}</Text></Group></div>)}
    {!filtered.length ? <Text size="sm" c="dimmed" className="flow-fields-empty">{search ? 'No matching data fields.' : empty}</Text> : null}
  </Stack>;
}

export function responseOptions(stepKey: string, response: Json | undefined): BindingOption[] {
  const options: BindingOption[] = [];
  if (isObject(response)) Object.entries(response).forEach(([key, item]) => flatten(item, `steps.${stepKey}.${key}`, 'Latest available response', options));
  return options;
}
