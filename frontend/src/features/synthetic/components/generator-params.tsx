'use client';

import { useEffect, useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import {
  ActionIcon,
  Alert,
  Badge,
  Button,
  Group,
  Input,
  Modal,
  MultiSelect,
  NumberInput,
  Select,
  Stack,
  TagsInput,
  Text,
  TextInput,
  Tooltip
} from '@mantine/core';
import { IconAdjustments, IconAlertTriangle, IconPlus, IconRefresh, IconTrash } from '@tabler/icons-react';

import { TemplateBuilder, type TemplatePreview } from '@/components/template-builder';
import { apiPost } from '@/lib/api';
import type { GeneratorParamField, GeneratorSpec } from '../types';
import { generatorName, technicalInputProps } from '../utils';

/** Fields of the table being edited, used by generators that read other fields of the row. */
export type ParamColumn = { name: string; fkTable?: string | null; fkColumn?: string | null };
export type ParamContext = {
  columns?: ParamColumn[];
  currentColumn?: string;
  tables?: Array<{ name: string; columns: string[] }>;
};
type Patch = { param1?: string; param2?: string };

const SYNTHETIC_TEMPLATE_SPECIALS = [
  { token: '${row}', label: 'Row number (1, 2, 3 …) for unique values' },
  { token: '${domain}', label: 'Test email domain' },
  { token: '${rand:A|B|C}', label: 'Random pick from a list' }
];

/** The same template engine as a run, with example values for the fields it reads. */
const previewSyntheticTemplate: TemplatePreview = (template, samples) =>
  apiPost<{ output?: string | null; error?: string | null }>('/api/synthetic/template/preview', { template, values: samples });

/** Generators that read other fields of the row or call an API: no standalone preview. */
const DERIVED = new Set(['TEMPLATE', 'COPY', 'LOOKUP', 'CASE', 'DATE_AFTER', 'API']);

export function findSpec(generators: GeneratorSpec[], name?: string | null) {
  const wanted = String(name || '').trim().toUpperCase();
  return generators.find((spec) => generatorName(spec).toUpperCase() === wanted) || null;
}

/** Typed fields for a generator; an older backend without typed fields gets labelled text boxes. */
export function paramFields(spec?: GeneratorSpec | null): GeneratorParamField[] {
  if (!spec) return [];
  if (Array.isArray(spec.params)) return [...spec.params].sort((a, b) => a.slot - b.slot);
  const out: GeneratorParamField[] = [];
  if (spec.param1) out.push({ slot: 1, label: spec.param1, kind: 'text', placeholder: spec.param1 });
  if (spec.param2) out.push({ slot: 2, label: spec.param2, kind: 'text', placeholder: spec.param2 });
  return out;
}

/** Stored value → the number the form shows (SEQUENCE keeps an offset but asks for the first number). */
function shown(field: GeneratorParamField, raw: string) {
  const value = raw.trim();
  if (!field.shift || !/^-?\d+$/.test(value)) return raw;
  return String(Number(value) + field.shift);
}

/** Entered number → stored value. */
function stored(field: GeneratorParamField, entered: string) {
  const value = entered.trim();
  if (!field.shift || !/^-?\d+$/.test(value)) return entered;
  return String(Number(value) - field.shift);
}

const splitList = (raw: string, commas = false) =>
  raw.split(commas ? /[|,]/ : /\|/).map((part) => part.trim()).filter(Boolean);
const valueOf = (slot: 1 | 2, p1?: string | null, p2?: string | null) => String((slot === 1 ? p1 : p2) ?? '');

type Weight = { label: string; weight: string };
function parseWeights(raw: string): Weight[] {
  return raw.split('|').map((part) => part.trim()).filter(Boolean).map((part) => {
    const at = part.lastIndexOf(':');
    return at < 0 ? { label: part, weight: '' } : { label: part.slice(0, at).trim(), weight: part.slice(at + 1).trim() };
  });
}
const joinWeights = (rows: Weight[]) => rows.filter((row) => row.label.trim()).map((row) => `${row.label.trim()}:${row.weight.trim() || '0'}`).join('|');

type Mapping = { when: string; write: string };
function parseMapping(raw: string): { rows: Mapping[]; otherwise: string | null } {
  let otherwise: string | null = null;
  const rows: Mapping[] = [];
  for (const part of raw.split('|')) {
    if (!part.trim()) continue;
    const at = part.indexOf('=');
    const when = (at < 0 ? part : part.slice(0, at)).trim();
    const write = at < 0 ? '' : part.slice(at + 1);
    if (when === '*') otherwise = write;
    else rows.push({ when, write });
  }
  return { rows, otherwise };
}
const joinMapping = (rows: Mapping[], otherwise: string | null) =>
  [...rows.filter((row) => row.when.trim()).map((row) => `${row.when.trim()}=${row.write}`), ...(otherwise == null ? [] : [`*=${otherwise}`])].join('|');

function display(field: GeneratorParamField, raw: string) {
  const short = (items: string[]) => (items.length > 3 ? `${items.slice(0, 3).join(', ')} +${items.length - 3}` : items.join(', '));
  switch (field.kind) {
    case 'values': return short(splitList(raw));
    case 'multi': return short(splitList(raw, true));
    case 'weights': return short(parseWeights(raw).map((row) => `${row.label} ${row.weight}`));
    case 'mapping': {
      const { rows, otherwise } = parseMapping(raw);
      return short([...rows.map((row) => `${row.when}→${row.write || '(empty)'}`), ...(otherwise == null ? [] : [`else→${otherwise || '(empty)'}`])]);
    }
    case 'integer': return shown(field, raw);
    default: return raw.length > 40 ? `${raw.slice(0, 40)}…` : raw;
  }
}

/** One-line summary for a grid cell: what is set, or what is still missing. */
export function summarizeParams(fields: GeneratorParamField[], param1?: string | null, param2?: string | null) {
  const parts: string[] = [];
  const missing: string[] = [];
  for (const field of fields) {
    const raw = valueOf(field.slot, param1, param2).trim();
    if (!raw) {
      if (field.required) missing.push(field.label);
      continue;
    }
    parts.push(`${field.label}: ${display(field, raw)}`);
  }
  const text = !fields.length ? 'No settings'
    : missing.length ? `Set ${missing.join(' and ')}`
      : parts.length ? parts.join(' · ') : 'Defaults';
  return { text, missing, parts };
}

/** Quick checks that mirror the backend rules, so obvious mistakes show before a preview or run. */
export function fieldError(field: GeneratorParamField, raw: string): string | null {
  const value = shown(field, raw).trim();
  if (!value) return field.required ? 'Required' : null;
  const bounds = (n: number) => {
    if (field.min != null && n < field.min) return `Must be at least ${field.min}`;
    if (field.max != null && n > field.max) return `Must be at most ${field.max}`;
    return null;
  };
  switch (field.kind) {
    case 'integer':
      return /^-?\d+$/.test(value) ? bounds(Number(value)) : 'Enter a whole number';
    case 'decimal':
      return Number.isFinite(Number(value)) ? bounds(Number(value)) : 'Enter a number';
    case 'date':
      return /^\d{4}-\d{2}-\d{2}$/.test(value) && !Number.isNaN(Date.parse(value)) ? null : 'Use yyyy-MM-dd';
    case 'instant':
      return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(value) ? null : 'Use yyyy-MM-ddTHH:mm:ssZ';
    case 'weights': {
      const rows = parseWeights(value);
      if (rows.some((row) => !/^\d+$/.test(row.weight))) return 'Each weight must be a whole number of 0 or more';
      if (new Set(rows.map((row) => row.label)).size !== rows.length) return 'Each value may appear once';
      return rows.some((row) => Number(row.weight) > 0) ? null : 'At least one weight must be above 0';
    }
    case 'mapping': {
      const { rows } = parseMapping(value);
      return new Set(rows.map((row) => row.when)).size === rows.length ? null : 'Each value may be mapped once';
    }
    case 'values':
      return splitList(value).length ? null : 'Add at least one value';
    default:
      return null;
  }
}

export function paramErrors(fields: GeneratorParamField[], param1?: string | null, param2?: string | null) {
  const errors: Record<number, string> = {};
  for (const field of fields) {
    const error = fieldError(field, valueOf(field.slot, param1, param2));
    if (error) errors[field.slot] = error;
  }
  return errors;
}

/** Labelled inputs for a generator's parameters (choices, numbers, dates, lists, field pickers). */
export function GeneratorParamFields({
  fields,
  param1,
  param2,
  onChange,
  context,
  disabled,
  showErrors = true
}: {
  fields: GeneratorParamField[];
  param1?: string | null;
  param2?: string | null;
  onChange: (patch: Patch) => void;
  context?: ParamContext;
  disabled?: boolean;
  showErrors?: boolean;
}) {
  if (!fields.length) return <Text size="sm" c="dimmed">This generator has no settings.</Text>;
  const set = (field: GeneratorParamField, value: string) => {
    const patch: Patch = field.slot === 1 ? { param1: value } : { param2: value };
    // Dependent choices (states of a country) drop values the new parent does not offer.
    for (const dependent of fields) {
      if (dependent.dependsOn !== field.slot || !dependent.optionsBy) continue;
      const allowed = dependent.optionsBy[value.trim().toUpperCase() || String(field.defaultValue || '')];
      if (!allowed) continue;
      const current = splitList(valueOf(dependent.slot, param1, param2), true);
      const kept = current.filter((item) => allowed.includes(item.toUpperCase()));
      if (kept.length !== current.length) {
        if (dependent.slot === 1) patch.param1 = kept.join('|');
        else patch.param2 = kept.join('|');
      }
    }
    onChange(patch);
  };
  return (
    <Stack gap="sm">
      {fields.map((field) => {
        const raw = valueOf(field.slot, param1, param2);
        const other = fields.find((item) => item.slot !== field.slot);
        const otherRaw = other ? valueOf(other.slot, param1, param2) : '';
        return (
          <ParamInput
            key={field.slot}
            field={field}
            raw={raw}
            otherRaw={otherRaw.trim() ? otherRaw : String(other?.defaultValue || '')}
            error={showErrors ? fieldError(field, raw) : null}
            context={context}
            disabled={disabled}
            onChange={(value) => set(field, value)}
          />
        );
      })}
    </Stack>
  );
}

function ParamInput({
  field,
  raw,
  otherRaw,
  error,
  context,
  disabled,
  onChange
}: {
  field: GeneratorParamField;
  raw: string;
  otherRaw: string;
  error: string | null;
  context?: ParamContext;
  disabled?: boolean;
  onChange: (value: string) => void;
}) {
  const label = (
    <Group gap={6} component="span">
      <span>{field.label}</span>
      {field.required ? <Badge size="xs" variant="light" color="red">required</Badge> : null}
      {!field.required && field.defaultValue ? <Text span size="xs" c="dimmed">default {field.defaultValue.split('|').join(', ')}</Text> : null}
    </Group>
  );
  const common = { label, description: field.help || undefined, error: error || undefined, disabled };
  const others = (context?.columns || []).map((column) => column.name).filter((name) => name && name !== context?.currentColumn);
  const withValue = (options: string[], values: string[]) => Array.from(new Set([...options, ...values.filter(Boolean)]));

  switch (field.kind) {
    case 'choice':
      return (
        <Select
          {...common}
          data={withValue(field.options || [], [raw.trim()])}
          value={raw.trim() || null}
          placeholder={field.defaultValue ? `Default: ${field.defaultValue}` : 'Choose'}
          clearable
          searchable={(field.options || []).length > 8}
          onChange={(value) => onChange(value || '')}
        />
      );
    case 'multi': {
      const values = splitList(raw, true);
      const options = field.optionsBy?.[otherRaw.trim().toUpperCase()]
        || Array.from(new Set(Object.values(field.optionsBy || {}).flat().concat(field.options || [])));
      return (
        <MultiSelect
          {...common}
          data={withValue(options, values)}
          value={values}
          placeholder={values.length ? undefined : field.placeholder || 'Any'}
          searchable
          clearable
          onChange={(next) => onChange(next.join('|'))}
        />
      );
    }
    case 'integer':
    case 'decimal':
      return (
        <NumberInput
          {...common}
          value={shown(field, raw)}
          min={field.min ?? undefined}
          max={field.max ?? undefined}
          allowDecimal={field.kind === 'decimal'}
          placeholder={field.defaultValue ? `Default: ${field.defaultValue}` : undefined}
          onChange={(value) => onChange(value === '' || value == null ? '' : stored(field, String(value)))}
        />
      );
    case 'date':
      return (
        <TextInput
          {...common}
          type="date"
          value={raw}
          placeholder={field.placeholder || 'yyyy-MM-dd'}
          onChange={(event) => onChange(event.currentTarget.value)}
        />
      );
    case 'values':
      return (
        <TagsInput
          {...common}
          data={field.options || []}
          value={splitList(raw)}
          splitChars={[',', '|']}
          clearable
          acceptValueOnBlur
          placeholder={splitList(raw).length ? undefined : field.placeholder || 'Type a value and press Enter'}
          onChange={(next) => onChange(next.map((item) => item.trim()).filter(Boolean).join('|'))}
        />
      );
    case 'weights':
      return <WeightsInput field={field} raw={raw} error={error} disabled={disabled} label={label} onChange={onChange} />;
    case 'mapping':
      return <MappingInput field={field} raw={raw} error={error} disabled={disabled} label={label} onChange={onChange} />;
    case 'column':
      return others.length ? (
        <Select
          {...common}
          data={withValue(others, [raw.trim()])}
          value={raw.trim() || null}
          placeholder={field.placeholder || 'Choose a field'}
          searchable
          clearable
          onChange={(value) => onChange(value || '')}
        />
      ) : (
        <TextInput {...common} {...technicalInputProps} value={raw} placeholder="Field name in this table" onChange={(event) => onChange(event.currentTarget.value)} />
      );
    case 'fkColumn': {
      const fks = (context?.columns || []).filter((column) => column.fkTable && column.name !== context?.currentColumn).map((column) => column.name);
      return fks.length ? (
        <Select
          {...common}
          data={withValue(fks, [raw.trim()])}
          value={raw.trim() || null}
          placeholder={fks.length === 1 ? `${fks[0]} (only foreign key)` : 'Choose the foreign key field'}
          clearable
          onChange={(value) => onChange(value || '')}
        />
      ) : (
        <TextInput {...common} {...technicalInputProps} value={raw} placeholder="Foreign key field in this table" onChange={(event) => onChange(event.currentTarget.value)} />
      );
    }
    case 'parentColumn':
      return <ParentColumnInput field={field} raw={raw} fkRaw={otherRaw} context={context} common={common} onChange={onChange} />;
    case 'template':
      return (
        <TemplateBuilder
          label={label}
          description={field.help || undefined}
          error={error}
          disabled={disabled}
          value={raw}
          placeholder={field.placeholder || undefined}
          fields={others}
          specials={SYNTHETIC_TEMPLATE_SPECIALS}
          specialNames={['row', 'domain']}
          preview={previewSyntheticTemplate}
          onChange={onChange}
        />
      );
    default:
      return (
        <TextInput
          {...common}
          {...technicalInputProps}
          value={raw}
          placeholder={field.placeholder || undefined}
          onChange={(event) => onChange(event.currentTarget.value)}
        />
      );
  }
}

type Common = { label: ReactNode; description?: string; error?: string; disabled?: boolean };

function ParentColumnInput({ field, raw, fkRaw, context, common, onChange }: {
  field: GeneratorParamField; raw: string; fkRaw: string; context?: ParamContext; common: Common; onChange: (value: string) => void;
}) {
  const at = raw.indexOf(':');
  const column = (at < 0 ? raw : raw.slice(0, at)).trim();
  const modifier = at < 0 ? '' : raw.slice(at + 1).trim();
  const fks = (context?.columns || []).filter((item) => item.fkTable && item.name !== context?.currentColumn);
  const fk = fks.find((item) => item.name.toLowerCase() === fkRaw.trim().toLowerCase()) || (fks.length === 1 ? fks[0] : null);
  const parent = fk ? context?.tables?.find((table) => table.name.toLowerCase() === String(fk.fkTable).toLowerCase()) : null;
  const write = (nextColumn: string, nextModifier: string) => onChange(nextColumn ? nextColumn + (nextModifier ? `:${nextModifier}` : '') : '');
  return (
    <Stack gap={4}>
      <Group grow align="flex-start" wrap="nowrap">
        {parent?.columns.length ? (
          <Select {...common} data={Array.from(new Set([...parent.columns, column].filter(Boolean)))} value={column || null} searchable clearable
            placeholder={`Field of ${parent.name}`} onChange={(value) => write(value || '', modifier)} />
        ) : (
          <TextInput {...common} {...technicalInputProps} value={column} placeholder="Field of the parent table" onChange={(event) => write(event.currentTarget.value, modifier)} />
        )}
        <Select label="Use" description="Part or form of the value" disabled={common.disabled || !column} data={field.options || []}
          value={modifier || null} clearable placeholder="Whole value" onChange={(value) => write(column, value || '')} />
      </Group>
      {!fk ? <Text size="xs" c="orange">Add a foreign key on this table first; the value is read from the parent row it points to.</Text> : null}
    </Stack>
  );
}

function WeightsInput({ field, raw, error, disabled, label, onChange }: {
  field: GeneratorParamField; raw: string; error: string | null; disabled?: boolean; label: ReactNode; onChange: (value: string) => void;
}) {
  const rows = parseWeights(raw);
  const [draft, setDraft] = useState<Weight>({ label: '', weight: '1' });
  const total = rows.reduce((sum, row) => sum + (Number(row.weight) || 0), 0);
  const update = (index: number, patch: Partial<Weight>) => onChange(joinWeights(rows.map((row, i) => (i === index ? { ...row, ...patch } : row))));
  const add = (item: Weight) => {
    if (!item.label.trim() || rows.some((row) => row.label === item.label.trim())) return;
    onChange(joinWeights([...rows, { label: item.label.trim(), weight: item.weight || '1' }]));
    setDraft({ label: '', weight: '1' });
  };
  const suggestions = (field.options || []).filter((option) => !rows.some((row) => row.label === option));
  return (
    <Input.Wrapper label={label} description={field.help || undefined} error={error || undefined}>
    <Stack gap={6} mt={6}>
      {rows.map((row, index) => (
        <Group key={`${row.label}-${index}`} gap="xs" wrap="nowrap">
          <TextInput {...technicalInputProps} aria-label="Value" defaultValue={row.label} disabled={disabled} style={{ flex: 1 }}
            onBlur={(event) => { const next = event.currentTarget.value.trim(); if (next !== row.label) onChange(joinWeights(next ? rows.map((item, i) => (i === index ? { ...item, label: next } : item)) : rows.filter((_, i) => i !== index))); }} />
          <NumberInput aria-label={`Weight of ${row.label}`} value={row.weight} min={0} allowDecimal={false} w={110} disabled={disabled}
            onChange={(value) => update(index, { weight: value === '' || value == null ? '0' : String(value) })} />
          <Text size="xs" c="dimmed" w={48} ta="right">{total > 0 ? `${Math.round(((Number(row.weight) || 0) / total) * 100)}%` : '-'}</Text>
          <ActionIcon variant="subtle" color="red" aria-label={`Remove ${row.label}`} disabled={disabled} onClick={() => onChange(joinWeights(rows.filter((_, i) => i !== index)))}><IconTrash size={14} /></ActionIcon>
        </Group>
      ))}
      <Group gap="xs" wrap="nowrap">
        <TextInput {...technicalInputProps} aria-label="New value" placeholder="Value, e.g. ACTIVE" value={draft.label} disabled={disabled} style={{ flex: 1 }}
          onChange={(event) => setDraft({ ...draft, label: event.currentTarget.value })}
          onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); add(draft); } }} />
        <NumberInput aria-label="New weight" value={draft.weight} min={0} allowDecimal={false} w={110} disabled={disabled}
          onChange={(value) => setDraft({ ...draft, weight: value === '' || value == null ? '' : String(value) })} />
        <Button size="xs" variant="light" leftSection={<IconPlus size={14} />} disabled={disabled || !draft.label.trim()} onClick={() => add(draft)}>Add</Button>
      </Group>
      {suggestions.length ? (
        <Group gap={4}>
          <Text size="xs" c="dimmed">Add:</Text>
          {suggestions.map((option) => (
            <Button key={option} size="compact-xs" variant="default" disabled={disabled} onClick={() => add({ label: option, weight: '1' })}>{option}</Button>
          ))}
        </Group>
      ) : null}
    </Stack>
    </Input.Wrapper>
  );
}

function MappingInput({ field, raw, error, disabled, label, onChange }: {
  field: GeneratorParamField; raw: string; error: string | null; disabled?: boolean; label: ReactNode; onChange: (value: string) => void;
}) {
  const { rows, otherwise } = parseMapping(raw);
  const [draft, setDraft] = useState<Mapping>({ when: '', write: '' });
  const add = () => {
    if (!draft.when.trim() || rows.some((row) => row.when === draft.when.trim())) return;
    onChange(joinMapping([...rows, { when: draft.when.trim(), write: draft.write }], otherwise));
    setDraft({ when: '', write: '' });
  };
  return (
    <Input.Wrapper label={label} description={field.help || undefined} error={error || undefined}>
    <Stack gap={6} mt={6}>
      {rows.map((row, index) => (
        <Group key={`${row.when}-${index}`} gap="xs" wrap="nowrap">
          <Text size="xs" c="dimmed" w={40}>When</Text>
          <TextInput {...technicalInputProps} aria-label="When the field equals" defaultValue={row.when} disabled={disabled} style={{ flex: 1 }}
            onBlur={(event) => { const next = event.currentTarget.value.trim(); if (next !== row.when) onChange(joinMapping(next ? rows.map((item, i) => (i === index ? { ...item, when: next } : item)) : rows.filter((_, i) => i !== index), otherwise)); }} />
          <Text size="xs" c="dimmed">write</Text>
          <TextInput {...technicalInputProps} aria-label={`Value written for ${row.when}`} value={row.write} disabled={disabled} style={{ flex: 1 }}
            onChange={(event) => onChange(joinMapping(rows.map((item, i) => (i === index ? { ...item, write: event.currentTarget.value } : item)), otherwise))} />
          <ActionIcon variant="subtle" color="red" aria-label={`Remove mapping for ${row.when}`} disabled={disabled} onClick={() => onChange(joinMapping(rows.filter((_, i) => i !== index), otherwise))}><IconTrash size={14} /></ActionIcon>
        </Group>
      ))}
      <Group gap="xs" wrap="nowrap">
        <Text size="xs" c="dimmed" w={40}>When</Text>
        <TextInput {...technicalInputProps} aria-label="New value to map" placeholder="e.g. CANCELLED" value={draft.when} disabled={disabled} style={{ flex: 1 }}
          onChange={(event) => setDraft({ ...draft, when: event.currentTarget.value })}
          onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); add(); } }} />
        <Text size="xs" c="dimmed">write</Text>
        <TextInput {...technicalInputProps} aria-label="New replacement" placeholder="e.g. Y" value={draft.write} disabled={disabled} style={{ flex: 1 }}
          onChange={(event) => setDraft({ ...draft, write: event.currentTarget.value })}
          onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); add(); } }} />
        <Button size="xs" variant="light" leftSection={<IconPlus size={14} />} disabled={disabled || !draft.when.trim()} onClick={add}>Add</Button>
      </Group>
      <Group gap="xs" wrap="nowrap">
        <Text size="xs" c="dimmed" w={96}>Anything else</Text>
        <TextInput {...technicalInputProps} aria-label="Value for anything else" style={{ flex: 1 }} disabled={disabled}
          placeholder="Leave empty to keep the original value" value={otherwise ?? ''}
          onChange={(event) => onChange(joinMapping(rows, event.currentTarget.value === '' ? null : event.currentTarget.value))} />
      </Group>
    </Stack>
    </Input.Wrapper>
  );
}

type PreviewState = { key: string; values: Array<string | null>; error: string | null };

/** Five sample values for the settings being edited, from the same engine the runs use. */
export function useGeneratorPreview(generator: string, param1: string, param2: string, enabled: boolean) {
  const key = `${generator}\u0000${param1}\u0000${param2}`;
  const [state, setState] = useState<PreviewState>({ key: '', values: [], error: null });
  useEffect(() => {
    if (!enabled || !generator) return;
    let cancelled = false;
    const timer = window.setTimeout(() => {
      apiPost<{ values?: Array<string | null> }>('/api/synthetic/preview', { generator, param1, param2, rows: 5, seed: 42 })
        .then((result) => { if (!cancelled) setState({ key, values: result.values || [], error: null }); })
        .catch((failure: unknown) => { if (!cancelled) setState({ key, values: [], error: failure instanceof Error ? failure.message : 'Preview failed' }); });
    }, 350);
    return () => { cancelled = true; window.clearTimeout(timer); };
  }, [enabled, generator, key, param1, param2]);
  return { loading: enabled && state.key !== key, values: state.key === key ? state.values : [], error: state.key === key ? state.error : null };
}

/**
 * Grid cell for a generator's settings: a one-line summary that opens a dialog with labelled inputs,
 * help, and a live sample. Changes apply when the user presses Apply.
 */
export function GeneratorSettingsButton({
  generator,
  spec,
  param1,
  param2,
  onChange,
  context,
  disabled,
  title
}: {
  generator: string;
  spec: GeneratorSpec | null;
  param1?: string | null;
  param2?: string | null;
  onChange: (patch: { param1: string; param2: string }) => void;
  context?: ParamContext;
  disabled?: boolean;
  title?: string;
}) {
  const fields = useMemo(() => paramFields(spec), [spec]);
  const [draft, setDraft] = useState<{ param1: string; param2: string } | null>(null);
  const summary = summarizeParams(fields, param1, param2);
  const current = draft || { param1: String(param1 ?? ''), param2: String(param2 ?? '') };
  const errors = paramErrors(fields, current.param1, current.param2);
  const hasErrors = Object.keys(errors).length > 0;
  const derived = DERIVED.has(generator.toUpperCase());
  const preview = useGeneratorPreview(generator, current.param1, current.param2, Boolean(draft) && !derived && !hasErrors);

  if (!fields.length) {
    return <Text size="xs" c="dimmed" px={4}>No settings</Text>;
  }
  const open = () => setDraft({ param1: String(param1 ?? ''), param2: String(param2 ?? '') });
  const apply = () => {
    if (!draft || hasErrors) return;
    onChange(draft);
    setDraft(null);
  };
  const invalid = Object.keys(paramErrors(fields, param1, param2)).length > 0;
  return (
    <>
      <Tooltip label={summary.text} disabled={summary.text.length < 28} multiline maw={360} withinPortal>
        <Button
          size="xs"
          variant={summary.missing.length || invalid ? 'light' : 'default'}
          color={summary.missing.length || invalid ? 'red' : undefined}
          leftSection={summary.missing.length || invalid ? <IconAlertTriangle size={14} /> : <IconAdjustments size={14} />}
          disabled={disabled}
          onClick={open}
          fullWidth
          justify="flex-start"
          styles={{ label: { minWidth: 0, overflow: 'hidden' } }}
          aria-label={`Settings for ${title || generator}: ${summary.text}`}
        >
          <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', fontWeight: summary.parts.length || summary.missing.length ? 600 : 400 }}>
            {summary.text}
          </span>
        </Button>
      </Tooltip>
      <Modal
        opened={Boolean(draft)}
        onClose={() => setDraft(null)}
        title={<Text fw={800}>{title ? `${title} · ` : ''}{generator} settings</Text>}
        size="lg"
        zIndex={460}
      >
        <Stack gap="md">
          {spec?.description ? <Text size="sm" c="dimmed">{spec.description}</Text> : null}
          <GeneratorParamFields fields={fields} param1={current.param1} param2={current.param2} context={context}
            onChange={(patch) => setDraft((state) => ({ ...(state || current), ...patch }))} />
          <div>
            <Text size="xs" fw={700} c="dimmed" tt="uppercase" mb={4}>Sample values</Text>
            {derived ? (
              <Text size="sm" c="dimmed">{generator.toUpperCase() === 'TEMPLATE'
                ? 'The example under the template uses stand-in values for the fields it reads; preview the plan to see real rows.'
                : `This generator reads other fields of the row${generator.toUpperCase() === 'API' ? ' or calls an API' : ''}; preview the plan to see its values.`}</Text>
            ) : hasErrors ? (
              <Text size="sm" c="dimmed">Fix the settings above to see sample values.</Text>
            ) : preview.error ? (
              <Alert color="red" variant="light" icon={<IconAlertTriangle size={16} />}>{preview.error}</Alert>
            ) : (
              <Group gap={6} mih={28}>
                {preview.loading ? <Text size="sm" c="dimmed">Generating…</Text> : preview.values.map((value, index) => (
                  <Badge key={index} variant="light" color="gray" tt="none" size="lg" radius="sm" style={{ fontFamily: 'var(--mantine-font-family-monospace)', fontWeight: 500 }}>
                    {value == null || value === '' ? '(empty)' : value}
                  </Badge>
                ))}
              </Group>
            )}
          </div>
          <Group justify="space-between">
            <Button variant="subtle" leftSection={<IconRefresh size={15} />} onClick={() => setDraft({ param1: '', param2: '' })}>Reset to defaults</Button>
            <Group gap="xs">
              <Button variant="default" onClick={() => setDraft(null)}>Cancel</Button>
              <Button onClick={apply} disabled={hasErrors || Boolean(preview.error)}>Apply</Button>
            </Group>
          </Group>
        </Stack>
      </Modal>
    </>
  );
}
