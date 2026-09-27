'use client';

import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { ActionIcon, Badge, Button, Group, Input, Menu, Paper, Stack, Text, TextInput, Textarea, Tooltip } from '@mantine/core';
import { IconBraces, IconCursorText, IconMathFunction, IconX } from '@tabler/icons-react';

/**
 * Builder for the shared template language used by synthetic TEMPLATE and masking DERIVED:
 * literal text plus ${field} references, each optionally piped through functions,
 * e.g. ${first_name | left(1) | upper}. ${last_name}.
 */

type Arg = { name: string; kind: 'number' | 'text'; defaultValue?: string; optional?: boolean; allowEmpty?: boolean };
export type TemplateFunction = { name: string; label: string; group: string; example: string; args: Arg[] };

export const TEMPLATE_FUNCTIONS: TemplateFunction[] = [
  { name: 'upper', label: 'UPPER CASE', group: 'Case', example: 'Maria → MARIA', args: [] },
  { name: 'lower', label: 'lower case', group: 'Case', example: 'Maria → maria', args: [] },
  { name: 'title', label: 'Title Case', group: 'Case', example: 'maria lopez → Maria Lopez', args: [] },
  { name: 'left', label: 'First N characters', group: 'Cut', example: 'left(1): Maria → M', args: [{ name: 'N', kind: 'number', defaultValue: '1' }] },
  { name: 'right', label: 'Last N characters', group: 'Cut', example: 'right(4): 4111…1234 → 1234', args: [{ name: 'N', kind: 'number', defaultValue: '4' }] },
  { name: 'substr', label: 'Substring', group: 'Cut', example: 'substr(2, 3): Maria → ari', args: [{ name: 'Start (1 = first character)', kind: 'number', defaultValue: '1' }, { name: 'Length', kind: 'number', optional: true }] },
  { name: 'first', label: 'First word', group: 'Cut', example: 'Maria Jose → Maria', args: [] },
  { name: 'last', label: 'Last word', group: 'Cut', example: 'Maria Jose Lopez → Lopez', args: [] },
  { name: 'rest', label: 'All but the first word', group: 'Cut', example: 'Maria Jose Lopez → Jose Lopez', args: [] },
  { name: 'initial', label: 'Initial', group: 'Cut', example: 'maria → M', args: [] },
  { name: 'trim', label: 'Trim spaces', group: 'Clean', example: '" Maria " → Maria', args: [] },
  { name: 'digits', label: 'Digits only', group: 'Clean', example: '4111-1111 → 41111111', args: [] },
  { name: 'letters', label: 'Letters only', group: 'Clean', example: "O'Neil-2 → ONeil", args: [] },
  { name: 'nospace', label: 'Remove spaces', group: 'Clean', example: 'San Jose → SanJose', args: [] },
  { name: 'slug', label: 'Slug', group: 'Clean', example: 'Maria Lopez → maria.lopez', args: [] },
  { name: 'replace', label: 'Replace text', group: 'Clean', example: "replace('-', '') : 555-0142 → 5550142", args: [{ name: 'Find', kind: 'text' }, { name: 'Replace with', kind: 'text', allowEmpty: true }] },
  { name: 'pad', label: 'Pad on the left', group: 'Format', example: 'pad(6): 42 → 000042', args: [{ name: 'Width', kind: 'number', defaultValue: '6' }, { name: 'Character', kind: 'text', defaultValue: '0', optional: true }] },
  { name: 'padright', label: 'Pad on the right', group: 'Format', example: "padright(6, '.'): 42 → 42....", args: [{ name: 'Width', kind: 'number', defaultValue: '6' }, { name: 'Character', kind: 'text', defaultValue: ' ', optional: true }] },
  { name: 'mask', label: 'Hide all but the last N', group: 'Format', example: 'mask(4): 4111 1111 1111 1234 → **** **** **** 1234', args: [{ name: 'Keep last', kind: 'number', defaultValue: '4' }, { name: 'Character', kind: 'text', defaultValue: '*', optional: true }] },
  { name: 'date', label: 'Date format', group: 'Format', example: "date('dd/MM/yyyy'): 1990-04-12 → 12/04/1990", args: [{ name: 'Pattern', kind: 'text', defaultValue: 'dd/MM/yyyy' }] },
  { name: 'age', label: 'Age from a date of birth', group: 'Format', example: '1990-04-12 → 36', args: [] },
  { name: 'cardbrand', label: 'Card brand from a card number', group: 'Format', example: '4111 1111 1111 1111 → VISA', args: [] },
  { name: 'sha256', label: 'SHA-256 hash (hex)', group: 'Format', example: 'maria → 94aec9fbed98…', args: [] },
  { name: 'default', label: 'Fallback when empty', group: 'Fallback', example: "default('N/A')", args: [{ name: 'Text', kind: 'text', allowEmpty: true }] }
];

const SEPARATORS: Array<[string, string]> = [[' ', 'space'], [', ', ','], ['-', '-'], ['.', '.'], ['@', '@'], ['_', '_'], ['/', '/']];

type Token = { start: number; end: number; body: string };

/** ${...} references in a template (end is exclusive), skipping $$ escapes and braces inside quotes. */
export function templateTokens(template: string): Token[] {
  const out: Token[] = [];
  let i = 0;
  while (i < template.length) {
    if (template[i] === '$' && template[i + 1] === '$') { i += 2; continue; }
    if (template[i] === '$' && template[i + 1] === '{') {
      let quote = '';
      let end = -1;
      for (let j = i + 2; j < template.length; j++) {
        const c = template[j];
        if (quote) { if (c === quote) quote = ''; continue; }
        if (c === '"' || c === "'") quote = c;
        else if (c === '}') { end = j; break; }
      }
      if (end < 0) break;
      out.push({ start: i, end: end + 1, body: template.slice(i + 2, end) });
      i = end + 1;
      continue;
    }
    i++;
  }
  return out;
}

function isSpecialBody(body: string) {
  return /^\s*(rand|pick):/i.test(body);
}

/** Field names a template reads, in order of first use (special tokens such as rand: are skipped). */
export function templateFields(template: string): string[] {
  const out: string[] = [];
  for (const token of templateTokens(template)) {
    if (isSpecialBody(token.body)) continue;
    const head = token.body.split('|')[0].trim();
    const name = (head.includes(':') ? head.slice(0, head.indexOf(':')) : head).trim();
    if (name && !out.includes(name)) out.push(name);
  }
  return out;
}

const SAMPLES: Array<[RegExp, string]> = [
  [/middle/i, 'Ann'],
  [/(^|_)(first|given)_?name$|^f_?name$|first_?nm$/i, 'Maria'],
  [/(^|_)(last|family)_?name$|surname|^l_?name$|last_?nm$/i, 'Lopez'],
  [/full_?name|^name$|display_?name|customer_?name|party_?name|holder_?name/i, 'Maria Lopez'],
  [/e_?mail/i, 'maria.lopez@example.test'],
  [/user_?name|login/i, 'mlopez'],
  [/phone|mobile|(^|_)tel/i, '+1 202 555 0142'],
  [/dob|birth/i, '1990-04-12'],
  [/card|(^|_)pan($|_)|ccn/i, '4111 1111 1111 1234'],
  [/street|line_?1|addr(ess)?_?1/i, '12 Oak Street'],
  [/line_?2|addr(ess)?_?2/i, 'Apt 4'],
  [/city|town/i, 'Austin'],
  [/state|province|region/i, 'TX'],
  [/zip|postal|post_?code|pin_?code/i, '78701'],
  [/country/i, 'US'],
  [/address/i, '12 Oak Street, Austin, TX 78701'],
  [/ssn|national_?id|tax_?id/i, '123-45-6789'],
  [/iban|account|acct/i, '000123456789'],
  [/date|(^|_)(created|updated)|_at$|_on$/i, '2024-03-15'],
  [/gender|(^|_)sex$/i, 'F'],
  [/company|employer|(^|_)org/i, 'Acme Ltd'],
  [/(^|_)id$|_key$|number|_no$/i, '10042']
];

/** A readable stand-in value for a field, chosen from its name, for template examples. */
export function sampleValue(field: string) {
  const lower = field.toLowerCase();
  if (lower === 'row') return '1';
  if (lower === 'domain') return 'example.test';
  for (const [pattern, value] of SAMPLES) if (pattern.test(field)) return value;
  return `[${field}]`;
}

function quoteArg(value: string) {
  if (!value.includes('"')) return `"${value}"`;
  if (!value.includes("'")) return `'${value}'`;
  return null;
}

/** "left(1)", "replace('-', '')" … or an error message when the arguments cannot be used. */
export function functionCall(fn: TemplateFunction, values: string[]): { call?: string; error?: string } {
  const args: string[] = [];
  for (let index = 0; index < fn.args.length; index++) {
    const arg = fn.args[index];
    const raw = values[index] ?? '';
    if (arg.kind === 'number') {
      if (!raw.trim()) {
        if (arg.optional) break;
        return { error: `${arg.name} is required` };
      }
      if (!/^-?\d{1,6}$/.test(raw.trim())) return { error: `${arg.name} must be a whole number` };
      args.push(raw.trim());
    } else {
      if (!raw && !arg.allowEmpty) {
        if (arg.optional) break;
        return { error: `${arg.name} is required` };
      }
      const quoted = quoteArg(raw);
      if (!quoted) return { error: `${arg.name} cannot contain both ' and "` };
      args.push(quoted);
    }
  }
  return { call: args.length ? `${fn.name}(${args.join(', ')})` : fn.name };
}

/** Pipe a function into the reference at (or just before) the cursor; the last reference otherwise. */
export function addFunctionToTemplate(template: string, cursor: number, call: string): { value: string; cursor: number } | null {
  const tokens = templateTokens(template).filter((token) => !isSpecialBody(token.body));
  if (!tokens.length) return null;
  const inside = tokens.find((token) => cursor > token.start && cursor < token.end);
  const before = [...tokens].reverse().find((token) => token.end <= cursor);
  const target = inside || before || tokens[tokens.length - 1];
  const at = target.end - 1;
  const insert = ` | ${call}`;
  return { value: template.slice(0, at) + insert + template.slice(at), cursor: target.end + insert.length };
}

export type TemplatePreview = (template: string, samples: Record<string, string>) => Promise<{ output?: string | null; error?: string | null }>;

export function TemplateBuilder({
  label,
  description,
  error,
  value,
  onChange,
  fields,
  specials = [],
  specialNames = [],
  preview,
  disabled,
  placeholder
}: {
  label?: ReactNode;
  description?: ReactNode;
  error?: string | null;
  value: string;
  onChange: (value: string) => void;
  /** Fields that can be referenced (other columns of the row). */
  fields: string[];
  /** Extra insertable tokens, e.g. { token: '${row}', label: 'Row number' }. */
  specials?: Array<{ token: string; label: string }>;
  /** Names that are valid without being a field (row, domain). */
  specialNames?: string[];
  preview?: TemplatePreview;
  disabled?: boolean;
  placeholder?: string;
}) {
  const area = useRef<HTMLTextAreaElement | null>(null);
  const caret = useRef<number>(value.length);
  const pendingCaret = useRef<number | null>(null);
  const [fn, setFn] = useState<{ spec: TemplateFunction; values: string[] } | null>(null);
  const [text, setText] = useState('');
  const used = templateFields(value);
  const known = new Set([...fields, ...specialNames].map((name) => name.toLowerCase()));
  const unknown = used.filter((name) => !known.has(name.toLowerCase()));
  const hasReference = templateTokens(value).some((token) => !isSpecialBody(token.body));
  const example = useTemplateExample(value, used, preview);

  useEffect(() => {
    if (pendingCaret.current == null || !area.current) return;
    const at = pendingCaret.current;
    pendingCaret.current = null;
    area.current.focus();
    area.current.setSelectionRange(at, at);
    caret.current = at;
  }, [value]);

  const remember = () => { if (area.current) caret.current = area.current.selectionStart ?? value.length; };
  const insert = (snippet: string) => {
    const at = Math.min(Math.max(caret.current, 0), value.length);
    pendingCaret.current = at + snippet.length;
    onChange(value.slice(0, at) + snippet + value.slice(at));
  };
  const chooseFunction = (spec: TemplateFunction) => {
    if (!spec.args.length) {
      applyFunction(spec, []);
      return;
    }
    setFn({ spec, values: spec.args.map((arg) => arg.defaultValue ?? '') });
  };
  const applyFunction = (spec: TemplateFunction, values: string[]) => {
    const built = functionCall(spec, values);
    if (!built.call) return;
    const next = addFunctionToTemplate(value, caret.current, built.call);
    if (!next) return;
    pendingCaret.current = next.cursor;
    onChange(next.value);
    setFn(null);
  };
  const pending = fn ? functionCall(fn.spec, fn.values) : null;
  const groups = Array.from(new Set(TEMPLATE_FUNCTIONS.map((item) => item.group)));

  return (
    <Input.Wrapper label={label} description={description} error={error || undefined}>
      <Stack gap={6} mt={label || description ? 6 : 0}>
        <Textarea
          ref={area}
          value={value}
          autosize
          minRows={2}
          maxRows={6}
          placeholder={placeholder}
          disabled={disabled}
          aria-label={typeof label === 'string' ? label : 'Template'}
          styles={{ input: { fontFamily: 'var(--mantine-font-family-monospace)' } }}
          autoCapitalize="none"
          autoCorrect="off"
          spellCheck={false}
          onChange={(event) => { caret.current = event.currentTarget.selectionStart ?? event.currentTarget.value.length; onChange(event.currentTarget.value); }}
          onSelect={remember}
          onKeyUp={remember}
          onClick={remember}
          onBlur={remember}
        />
        <Group gap={4} wrap="wrap">
          <Menu withinPortal position="bottom-start" shadow="md" zIndex={600}>
            <Menu.Target>
              <Button size="compact-xs" variant="light" leftSection={<IconBraces size={13} />} disabled={disabled}>Add field</Button>
            </Menu.Target>
            <Menu.Dropdown mah={280} style={{ overflowY: 'auto' }}>
              {fields.length ? fields.map((name) => (
                <Menu.Item key={name} onClick={() => insert(`\${${name}}`)} ff="monospace">{name}</Menu.Item>
              )) : <Menu.Label>No other fields yet: type ${'{'}field_name{'}'}</Menu.Label>}
              {specials.length ? <Menu.Divider /> : null}
              {specials.map((special) => (
                <Menu.Item key={special.token} onClick={() => insert(special.token)}>{special.label}</Menu.Item>
              ))}
            </Menu.Dropdown>
          </Menu>
          <Menu withinPortal position="bottom-start" shadow="md" zIndex={600}>
            <Menu.Target>
              <Button size="compact-xs" variant="light" leftSection={<IconMathFunction size={13} />} disabled={disabled || !hasReference}
                title={hasReference ? 'Applies to the field at the cursor (or the one before it)' : 'Add a field first'}>Apply function</Button>
            </Menu.Target>
            <Menu.Dropdown mah={320} style={{ overflowY: 'auto' }}>
              {groups.map((group) => (
                <div key={group}>
                  <Menu.Label>{group}</Menu.Label>
                  {TEMPLATE_FUNCTIONS.filter((item) => item.group === group).map((item) => (
                    <Menu.Item key={item.name} onClick={() => chooseFunction(item)}>
                      <Text size="sm">{item.label}</Text>
                      <Text size="xs" c="dimmed" ff="monospace">{item.example}</Text>
                    </Menu.Item>
                  ))}
                </div>
              ))}
            </Menu.Dropdown>
          </Menu>
          <Text size="xs" c="dimmed" ml={4}>Add:</Text>
          {SEPARATORS.map(([snippet, name]) => (
            <Button key={name} size="compact-xs" variant="default" disabled={disabled} onClick={() => insert(snippet)} aria-label={`Add ${name === 'space' ? 'a space' : `"${snippet}"`}`}
              styles={{ label: { fontFamily: 'var(--mantine-font-family-monospace)' } }}>{name}</Button>
          ))}
          <TextInput
            size="xs"
            w={130}
            value={text}
            disabled={disabled}
            placeholder="Text, e.g. Mr. "
            aria-label="Text to add"
            leftSection={<IconCursorText size={13} />}
            onChange={(event) => setText(event.currentTarget.value)}
            onKeyDown={(event) => { if (event.key === 'Enter' && text) { event.preventDefault(); insert(text.replace(/\$/g, '$$$$')); setText(''); } }}
          />
          <Button size="compact-xs" variant="default" disabled={disabled || !text} onClick={() => { insert(text.replace(/\$/g, '$$$$')); setText(''); }}>Add text</Button>
        </Group>
        {fn ? (
          <Paper withBorder p="xs" radius="sm">
            <Group gap="xs" align="flex-end" wrap="wrap">
              <Text size="sm" fw={600}>{fn.spec.label}</Text>
              {fn.spec.args.map((arg, index) => (
                <TextInput
                  key={arg.name}
                  size="xs"
                  w={arg.kind === 'number' ? 110 : 150}
                  label={arg.optional ? `${arg.name} (optional)` : arg.name}
                  value={fn.values[index] ?? ''}
                  inputMode={arg.kind === 'number' ? 'numeric' : undefined}
                  onChange={(event) => { const next = [...fn.values]; next[index] = event.currentTarget.value; setFn({ ...fn, values: next }); }}
                  onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); applyFunction(fn.spec, fn.values); } }}
                />
              ))}
              <Button size="xs" disabled={Boolean(pending?.error)} onClick={() => applyFunction(fn.spec, fn.values)}>Apply</Button>
              <ActionIcon variant="subtle" aria-label="Cancel function" onClick={() => setFn(null)}><IconX size={14} /></ActionIcon>
            </Group>
            {pending?.error ? <Text size="xs" c="red" mt={4}>{pending.error}</Text> : <Text size="xs" c="dimmed" mt={4} ff="monospace">{pending?.call} · {fn.spec.example}</Text>}
          </Paper>
        ) : null}
        {used.length ? (
          <Group gap={4}>
            <Text size="xs" c="dimmed">Uses</Text>
            {used.map((name) => (
              <Tooltip key={name} label={unknown.includes(name) ? 'Not a field of this table: it will be empty' : `Example value: ${sampleValue(name)}`} withinPortal>
                <Badge size="sm" variant="light" color={unknown.includes(name) ? 'orange' : 'gray'} tt="none" ff="monospace">{name}</Badge>
              </Tooltip>
            ))}
          </Group>
        ) : null}
        {preview && value.trim() ? (
          <Group gap={6} wrap="nowrap" align="baseline">
            <Text size="xs" c="dimmed" style={{ whiteSpace: 'nowrap' }}>Example</Text>
            {example.error ? <Text size="xs" c="red">{example.error}</Text>
              : example.loading ? <Text size="xs" c="dimmed">…</Text>
                : <Text size="sm" ff="monospace" style={{ wordBreak: 'break-all' }}>{example.output === '' ? '(empty)' : example.output}</Text>}
          </Group>
        ) : null}
      </Stack>
    </Input.Wrapper>
  );
}

type ExampleState = { key: string; output: string | null; error: string | null };

function useTemplateExample(template: string, used: string[], preview?: TemplatePreview) {
  const key = template;
  const [state, setState] = useState<ExampleState>({ key: '', output: null, error: null });
  const usedKey = used.join('\u0000');
  useEffect(() => {
    if (!preview || !template.trim()) return;
    let cancelled = false;
    const samples: Record<string, string> = {};
    for (const name of usedKey ? usedKey.split('\u0000') : []) samples[name] = sampleValue(name);
    const timer = window.setTimeout(() => {
      preview(template, samples)
        .then((result) => { if (!cancelled) setState({ key: template, output: result.output ?? null, error: result.error ?? null }); })
        .catch((failure: unknown) => { if (!cancelled) setState({ key: template, output: null, error: failure instanceof Error ? failure.message : 'Preview failed' }); });
    }, 350);
    return () => { cancelled = true; window.clearTimeout(timer); };
  }, [preview, template, usedKey]);
  const current = state.key === key;
  return { loading: !current, output: current ? state.output : null, error: current ? state.error : null };
}
