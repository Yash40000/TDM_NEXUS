'use client';

import { useMemo, useState, type ReactNode } from 'react';
import { ActionIcon, Autocomplete, Badge, Button, Collapse, Divider, Group, Input, Modal, Paper, SegmentedControl, Select, SimpleGrid, Stack, Switch, Text, TextInput, ThemeIcon, Tooltip } from '@mantine/core';
import { IconArrowRight, IconBraces, IconPlus, IconSearch, IconShieldCheck, IconSparkles, IconTrash } from '@tabler/icons-react';

import { TemplateBuilder, type TemplatePreview } from '@/components/template-builder';
import { apiPost } from '@/lib/api';
import type { MaskingScript } from '@/lib/types';
import { composeAddressOptions, displayParam, functionCategory, functionSummary, maskParamLabel, normalizeParam, optionDataForParam, parseAddressOptions, safeInputValue, technicalInputProps } from './utils';

export function MaskingHeader({
  title,
  eyebrow,
  description,
  action,
  compact = false
}: {
  title: string;
  eyebrow: string;
  description: string;
  action?: ReactNode;
  compact?: boolean;
}) {
  return (
    <div className="masking-page-head" style={compact ? { marginBottom: 12, padding: 0 } : undefined}>
      <div>
        {!compact && <Text size="xs" tt="uppercase" fw={850} c="dimmed">
          {eyebrow}
        </Text>}
        {compact ? <h2 style={{ fontSize: 18, margin: 0 }}>{title}</h2> : <h1>{title}</h1>}
        <Text c="dimmed" maw={820} size={compact ? 'sm' : undefined}>
          {description}
        </Text>
      </div>
      {action}
    </div>
  );
}

export function MaskingMetric({ label, value, detail }: { label: string; value: string | number; detail: string }) {
  return (
    <Paper className="masking-metric" p="md">
      <Text size="xs" tt="uppercase" fw={850} c="dimmed">
        {label}
      </Text>
      <Text className="masking-metric-value">{value}</Text>
      <Text size="sm" c="dimmed">
        {detail}
      </Text>
    </Paper>
  );
}

export function ParamControl({
  functionName,
  index,
  value,
  onChange,
  scripts,
  valueLists,
  lookupReferences,
  columns,
  size = 'xs'
}: {
  functionName: string;
  index: 1 | 2;
  value: string;
  onChange: (value: string) => void;
  scripts?: MaskingScript[];
  valueLists?: Array<{ name: string }>;
  lookupReferences?: string[];
  /** Other columns of the same table, offered by the template and address-key editors. */
  columns?: string[];
  size?: 'xs' | 'sm';
}) {
  const label = maskParamLabel(functionName, index);
  if (functionName === 'COMPANY' && index === 1) {
    const [catalogue, ...settings] = value.split(';');
    const normalize = settings.some(setting => setting.trim().toUpperCase() === 'NORMALIZE=LEGAL_V1');
    const update = (nextCatalogue: string, enabled: boolean) => onChange(enabled ? `${nextCatalogue || 'LEGACY'};NORMALIZE=LEGAL_V1` : nextCatalogue);
    return <Stack gap="xs"><Select size={size} label="Company catalogue" clearable searchable value={catalogue === 'LEGACY' ? null : catalogue || null}
      placeholder="Original catalogue (keeps existing mappings)"
      data={[{ value: 'CATALOG_V2', label: 'Expanded fictional companies · version 2' }, ...['PROPER', 'UPPER', 'LOWER', 'AS_IS']]}
      description="Opt in for more variety. Repeated source values stay consistent; distinct sources can still collide. Changing catalogue changes mappings."
      onChange={next => update(next || '', normalize)} />
      <Switch label="Normalize common company suffixes" checked={normalize}
        onChange={event => update(catalogue === 'LEGACY' ? '' : catalogue, event.currentTarget.checked)} />
      <Text size="xs" c="dimmed">When enabled, “Capgemini LTD” and “Capgemini Limited” use the same input identity. Also handles Pvt/Private Ltd, Inc/Incorporated, Corp/Corporation and dotted LLC/LLP, with spacing and Unicode normalization.</Text>
      {normalize && <Text size="xs" c="orange">Legal forms are retained: Ltd and LLP remain different. This does not match typos, aliases or subsidiaries, or guarantee unique replacements. Enable the same option, catalogue and seed in every related rule; existing mappings can change.</Text>}
    </Stack>;
  }
  if (functionName === 'ADDRESS_IN' && index === 1) {
    return <Select size={size} label="Address component" placeholder="Choose the part stored in this column" searchable allowDeselect={false}
      data={indianAddressParts} value={value || 'FULL'} onChange={part => onChange(part || 'FULL')}
      description="Full address combines line 1, line 2, locality, state, PIN and country." />;
  }
  if (['FIRST_NAME', 'MIDDLE_NAME', 'LAST_NAME', 'FULL_NAME'].includes(functionName) && index === 2) {
    const parts = value.split(';');
    const mode = parts[0] || '';
    const settings = Object.fromEntries(parts.slice(1).map(part => part.split('=', 2)));
    const setPerson = (nextMode: string, key: string, group: string) => onChange(nextMode.startsWith('PERSON_IN_')
      ? `${nextMode};KEY=${key}${group ? `;GROUP=${group}` : ''}` : nextMode);
    return <Stack gap="xs"><Select size={size} searchable clearable label="Name locale / output case" value={mode || null}
      data={[{ value: 'PERSON_IN_HI', label: 'Hindi · shared person identity' }, { value: 'PERSON_IN_LATIN', label: 'Latin companion · shared person identity' },
        { value: 'LOCALE_IN', label: 'Indian Latin names · original catalogue' }, { value: 'LOCALE_IN_V2', label: 'Indian Latin names · expanded version 2' }, ...['PROPER', 'UPPER', 'LOWER', 'AS_IS']]}
      onChange={next => setPerson(next || '', settings.KEY || '', settings.GROUP || '')} />
      {mode.startsWith('PERSON_IN_') && <><Autocomplete size={size} label="Shared person identity column" value={settings.KEY || ''} data={columns || []}
        onChange={key => setPerson(mode, key, settings.GROUP || '')} />
        <TextInput size={size} label="Person group (optional)" value={settings.GROUP || ''} onChange={event => setPerson(mode, settings.KEY || '', event.currentTarget.value)} />
        <Text size="xs" c="dimmed">Hindi and Latin companion names use paired fictional spellings. Share the same identity, group and seed across tables. This does not transliterate arbitrary source names or guarantee unique names.</Text></>}
      {mode === 'LOCALE_IN_V2' && <Text size="xs" c="dimmed">Expanded fictional combinations include compound given names and surnames. Opting in changes mappings; this is not a uniqueness guarantee. Check destination lengths before loading.</Text>}
    </Stack>;
  }
  if (functionName === 'NATIONAL_ID' && index === 2) {
    const linked = value.includes('=');
    const links = Object.fromEntries(value.split(';').map(part => part.split('=', 2)));
    const updateLinks = (surname: string, state: string) => onChange([surname ? `SURNAME=${surname}` : '', state ? `GST_STATE=${state}` : ''].filter(Boolean).join(';') || 'SURNAME=');
    return <Stack gap="xs"><Select size={size} label="Identifier handling" value={linked ? 'LINKED' : value || 'PRESERVE_FORMAT'}
      data={['PRESERVE_FORMAT', 'DASHED', 'DIGITS_ONLY', { value: 'LINKED', label: 'Link masked surname / GST state' }]}
      onChange={next => onChange(next === 'LINKED' ? 'SURNAME=' : next || 'PRESERVE_FORMAT')} />
      {linked && <><Autocomplete size={size} label="Masked Latin surname column (PAN / GSTIN)" data={columns || []} value={links.SURNAME || ''}
        onChange={surname => updateLinks(surname, links.GST_STATE || '')} />
        <Autocomplete size={size} label="Masked two-digit state-code column (GSTIN only)" data={columns || []} value={links.GST_STATE || ''}
          onChange={state => updateLinks(links.SURNAME || '', state)} />
        <Text size="xs" c="dimmed">Linked columns run first. Derive the GST state code from the same masked address using a reviewed state-code lookup. Missing values fail the run.</Text></>}
    </Stack>;
  }
  if (functionName === 'ADDRESS_IN' && index === 2) {
    return <IndianAddressOptionsControl value={value} onChange={onChange} columns={columns || []} size={size} />;
  }
  if (label && label.startsWith('Template')) {
    return <DerivedTemplateControl label={shortLabel(label)} value={value} onChange={onChange} columns={columns || []} size={size} />;
  }
  if (label === 'Address options') {
    return <AddressOptionsControl value={value} onChange={onChange} columns={columns || []} size={size} />;
  }
  if (!label) {
    return (
      <TextInput
        size={size}
        label={`Param ${index}`}
        value=""
        disabled
        placeholder="Not used"
        {...technicalInputProps}
      />
    );
  }

  if (label.includes('@value-list')) {
    const references = [...new Set([...(valueLists || []).map((list) => `@${list.name}`), ...(lookupReferences || [])])];
    return (
      <Autocomplete
        size={size}
        label={shortLabel(label)}
        value={value}
        data={references}
        placeholder="Type inline values or choose @list"
        onChange={onChange}
        {...technicalInputProps}
      />
    );
  }

  const options = optionDataForParam(label, scripts || []);
  if (options.length) {
    const current = displayParam(value);
    const hasCurrent = !current || options.some((option) => option.value === current);
    const data = hasCurrent ? options : [{ value: current, label: `${current} (custom)` }, ...options];
    return (
      <Select
        size={size}
        label={shortLabel(label)}
        data={data}
        value={current || null}
        placeholder="Optional"
        searchable
        clearable
        onChange={(next) => onChange(normalizeParam(next) || '')}
      />
    );
  }

  return (
    <TextInput
      size={size}
      label={shortLabel(label)}
      value={value}
      placeholder="Optional"
      onChange={(event) => onChange(safeInputValue(event))}
      {...technicalInputProps}
    />
  );
}

/** Detect the lookup functions whose param2 is a free-form options string. */
export function isLookupOptionsFunction(functionName: string) {
  return functionName === 'HASH_LOOKUP' || functionName === 'DIRECT_LOOKUP';
}

function parseLookupOptions(value?: string): Record<string, string> {
  const map: Record<string, string> = {};
  for (const part of (value || '').split(';')) {
    const token = part.trim();
    if (!token) continue;
    const eq = token.indexOf('=');
    if (eq < 0) map[token.toUpperCase()] = '';
    else map[token.slice(0, eq).trim().toUpperCase()] = token.slice(eq + 1).trim();
  }
  return map;
}

function serializeLookupOptions(map: Record<string, string>): string {
  return Object.entries(map)
    .filter(([key]) => key)
    .map(([key, val]) => (val === '' ? key : `${key}=${val}`))
    .join(';');
}

const LOOKUP_ACTION_DATA = [
  { value: '', label: 'Error (fail closed)' },
  { value: 'PRESERVE', label: 'Keep source value' },
  { value: 'NULL', label: 'Null out' },
  { value: 'REDACT', label: 'Redact' },
  { value: 'DEFAULT', label: 'Default value' }
];

function stripLookupPrefix(param1: string) {
  return param1.replace(/^@lookup:(hash|direct):/i, '').replace(/^@/, '');
}

function splitCsv(value: string | null | undefined) {
  return (value || '').split(',').map((part) => part.trim()).filter(Boolean);
}

function joinCsv(values: string[]) {
  return values.map((value) => value.trim()).filter(Boolean).join(', ');
}

const COMMON_SOURCE_COLUMNS = [
  'customer_id',
  'customer_no',
  'party_id',
  'account_id',
  'first_name',
  'last_name',
  'full_name',
  'email',
  'phone',
  'ssn',
  'date_of_birth',
  'address_line1',
  'city',
  'state',
  'zip'
];

const COMMON_LOOKUP_VALUE_COLUMNS = [
  'value',
  'replacement_value',
  'first_name',
  'last_name',
  'full_name',
  'address_line1',
  'city',
  'state',
  'zip',
  'email',
  'phone',
  'account_type',
  'status'
];

/**
 * Single form for a lookup rule — the governed lookup table (or inline rows), the source column(s)
 * that are hashed/matched, the destination column(s) and value column, plus trim/case/cache/reserved
 * options. Table + rows live in param1; everything else compiles to the param2 options string. A raw
 * override stays available under Advanced so nothing is lost.
 */
export function LookupOptionsBuilder({
  functionName,
  param1,
  param2,
  onParam1Change,
  onParam2Change,
  lookupReferences
}: {
  functionName: string;
  param1: string;
  param2: string;
  onParam1Change: (value: string) => void;
  onParam2Change: (value: string) => void;
  lookupReferences?: string[];
}) {
  const isHash = functionName === 'HASH_LOOKUP';
  const mode = isHash ? 'hash' : 'direct';
  const governed = param1.trim().toLowerCase().startsWith('@lookup:');
  const [sourceMode, setSourceMode] = useState<'GOVERNED' | 'INLINE'>(governed || !param1.trim() ? 'GOVERNED' : 'INLINE');
  const [advanced, setAdvanced] = useState(false);
  const [browserOpen, setBrowserOpen] = useState(false);
  const [browserTarget, setBrowserTarget] = useState<{ kind: 'table' | 'source' | 'lookup'; index: number | 'new' } | null>(null);
  const [sourceRowCount, setSourceRowCount] = useState(1);
  const map = parseLookupOptions(param2);
  const setOpt = (key: string, val: string) => {
    const next = { ...map };
    if (!val) delete next[key];
    else next[key] = val;
    onParam2Change(serializeLookupOptions(next));
  };
  const cacheOn = map.CACHE !== 'OFF' && !('NOCACHE' in map);
  const setCache = (on: boolean) => {
    const next = { ...map };
    delete next.NOCACHE;
    if (on) delete next.CACHE;
    else next.CACHE = 'OFF';
    onParam2Change(serializeLookupOptions(next));
  };
  const caseValue = map.CASE && map.CASE.toUpperCase() !== 'SENSITIVE' ? map.CASE.toUpperCase() : '';
  const usesDefault = ['NOT_FOUND', 'NULL', 'SPACES', 'ZERO_LEN'].some((key) => map[key] === 'DEFAULT');
  const tableName = stripLookupPrefix(param1);
  const sourceColumns = splitCsv(map.SOURCE);
  const sourceRows = Array.from(
    { length: Math.max(sourceRowCount, sourceColumns.length || 1) },
    (_, index) => sourceColumns[index] || ''
  );
  const lookupValueNames = splitCsv(map.VALUE_NAMES);
  const columnChoices = useMemo(
    () => Array.from(new Set([...sourceRows, ...COMMON_SOURCE_COLUMNS].filter(Boolean))).sort(),
    [sourceRows]
  );
  const lookupColumnChoices = Array.from(
    new Set([...lookupValueNames, ...COMMON_LOOKUP_VALUE_COLUMNS].filter(Boolean))
  ).sort();
  const tableOptions = (lookupReferences || [])
    .filter((ref) => ref.toLowerCase().startsWith(`@lookup:${mode}:`))
    .map((ref) => stripLookupPrefix(ref));
  const tableChoices = useMemo(
    () => Array.from(new Set(tableOptions)).sort(),
    [tableOptions]
  );
  const setSourceColumn = (index: number, value: string) => {
    const next = [...sourceRows];
    next[index] = value;
    setOpt('SOURCE', joinCsv(next));
  };
  const addSourceColumn = (value = '') => {
    setSourceRowCount((count) => Math.max(count + 1, sourceRows.length + 1));
    if (value) setOpt('SOURCE', joinCsv([...sourceRows.filter(Boolean), value]));
  };
  const removeSourceColumn = (index: number) => {
    setSourceRowCount((count) => Math.max(1, count - 1));
    setOpt('SOURCE', joinCsv(sourceRows.filter((_, rowIndex) => rowIndex !== index)));
  };
  const chooseBrowserColumn = (value: string) => {
    if (!browserTarget) return;
    if (browserTarget.kind === 'table') {
      onParam1Change(value ? `@lookup:${mode}:${value.trim()}` : '');
    } else if (browserTarget.kind === 'source') {
      if (browserTarget.index === 'new') addSourceColumn(value);
      else setSourceColumn(browserTarget.index, value);
    } else if (typeof browserTarget.index === 'number') {
      setLookupValueName(browserTarget.index, value);
    }
    setBrowserOpen(false);
    setBrowserTarget(null);
  };
  const setLookupValueName = (index: number, value: string) => {
    const next = [...lookupValueNames];
    next[index] = value;
    setOpt('VALUE_NAMES', joinCsv(next));
  };
  const trimMode = map.TRIM || '';
  const setTrimMode = (modeValue: string, checked: boolean) => setOpt('TRIM', checked ? modeValue : '');

  return (
    <div className="masking-lookup-builder">
      <Group justify="space-between" align="flex-start" gap="xs">
        <div>
          <Text size="xs" fw={850} tt="uppercase" c="dimmed">
            {isHash ? 'Optim-style hash lookup' : 'Direct lookup'}
          </Text>
          <Text size="xs" c="dimmed">
            {isHash
              ? 'Hash one or more source columns to a governed lookup row; this rule may write a different target column.'
              : 'Match source columns to governed replacement values and fail closed when a key is missing.'}
          </Text>
        </div>
        <Badge variant="light">{isHash ? 'SOURCE HASH' : 'EXACT MATCH'}</Badge>
      </Group>

      <SegmentedControl
        size="xs"
        mt="sm"
        value={sourceMode}
        onChange={(next) => setSourceMode(next as 'GOVERNED' | 'INLINE')}
        data={[
          { label: 'Governed table', value: 'GOVERNED' },
          { label: 'Inline rows', value: 'INLINE' }
        ]}
      />

      {sourceMode === 'GOVERNED' ? (
        <SimpleGrid cols={{ base: 1, sm: isHash ? 2 : 1 }} spacing="xs" mt="xs">
          <div className="masking-lookup-field-with-browser">
            <Autocomplete
              size="xs"
              label="Lookup table name"
              description="Type a governed lookup table or browse"
              placeholder="demo.us-first-names"
              data={tableChoices}
              value={tableName}
              onChange={(next) => onParam1Change(next ? `@lookup:${mode}:${next.trim()}` : '')}
              {...technicalInputProps}
            />
            <Tooltip label="Browse lookup tables">
              <ActionIcon
                size="lg"
                variant="light"
                aria-label="Browse lookup tables"
                onClick={() => {
                  setBrowserTarget({ kind: 'table', index: 'new' });
                  setBrowserOpen(true);
                }}
              >
                <IconSearch size={16} />
              </ActionIcon>
            </Tooltip>
          </div>
          {isHash ? (
            <TextInput
              size="xs"
              label="Hash seed"
              description="Same seed + same source value picks the same lookup row"
              placeholder="0"
              value={map.SEED || ''}
              onChange={(event) => setOpt('SEED', safeInputValue(event))}
              {...technicalInputProps}
            />
          ) : null}
        </SimpleGrid>
      ) : (
        <TextInput
          size="xs"
          mt="xs"
          label={isHash ? 'Lookup rows' : 'Mappings'}
          description="key=>value pairs separated by |"
          placeholder={isHash ? '1=>Ava|2=>Liam|3=>Noah' : 'CHK=>EVERYDAY|SAV=>RESERVE'}
          value={param1}
          onChange={(event) => onParam1Change(safeInputValue(event))}
          {...technicalInputProps}
        />
      )}

      <Paper className="masking-lookup-section" p="sm" mt="sm">
        <Group justify="space-between" mb="xs" align="flex-start">
          <div>
            <Text size="sm" fw={800}>Source and lookup mapping</Text>
            <Text size="xs" c="dimmed">
              The source column drives the hash. Blank uses the current column being masked; add more source columns for composite Optim-style keys.
            </Text>
          </div>
          <Button
            size="compact-xs"
            variant="light"
            leftSection={<IconPlus size={13} />}
            onClick={() => addSourceColumn()}
          >
            Add source
          </Button>
        </Group>
        <Stack gap={6}>
          {sourceRows.map((column, index) => (
            <Group key={`source-${index}`} gap="xs" wrap="nowrap" align="end" className={`masking-source-map-row ${isHash ? 'is-hash' : 'is-direct'}`}>
              <Autocomplete
                size="xs"
                label={index === 0 ? 'Source column used for hash' : undefined}
                placeholder={index === 0 ? 'blank = current masked column' : 'customer_no'}
                value={column}
                data={columnChoices}
                onChange={(value) => setSourceColumn(index, value)}
                {...technicalInputProps}
              />
              <Tooltip label="Browse source columns">
                <ActionIcon
                  size="lg"
                  variant="light"
                  aria-label="Browse source columns"
                  onClick={() => {
                    setBrowserTarget({ kind: 'source', index });
                    setBrowserOpen(true);
                  }}
                >
                  <IconSearch size={16} />
                </ActionIcon>
              </Tooltip>
              <Text className="masking-map-arrow">{isHash ? 'hashes to' : 'maps to'}</Text>
              <TextInput
                size="xs"
                label={index === 0 ? (isHash ? 'Lookup value column' : 'Lookup replacement') : undefined}
                placeholder={isHash ? `first_name` : 'replacement'}
                value={isHash ? (lookupValueNames[index] || '') : ''}
                disabled={!isHash}
                onChange={(event) => setLookupValueName(index, safeInputValue(event))}
                {...technicalInputProps}
              />
              {isHash ? (
                <Tooltip label="Browse lookup value columns">
                  <ActionIcon
                    size="lg"
                    variant="light"
                    aria-label="Browse lookup value columns"
                    onClick={() => {
                      setBrowserTarget({ kind: 'lookup', index });
                      setBrowserOpen(true);
                    }}
                  >
                    <IconSearch size={16} />
                  </ActionIcon>
                </Tooltip>
              ) : null}
              {isHash ? (
                <Text className="masking-value-index" title={`Lookup row value ${index + 1}`}>
                  #{index + 1}
                </Text>
              ) : null}
              <Tooltip label="Remove source mapping">
                <ActionIcon
                  size="lg"
                  variant="subtle"
                  color="red"
                  aria-label="Remove source mapping"
                  disabled={sourceRows.length === 1 && !column}
                  onClick={() => removeSourceColumn(index)}
                >
                  <IconTrash size={15} />
                </ActionIcon>
              </Tooltip>
            </Group>
          ))}
        </Stack>
      </Paper>

      <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="xs" mt="sm">
        <TextInput
          size="xs"
          label="Destination column(s)"
          description="Target column(s) this rule feeds"
          placeholder="first_name, last_name"
          value={map.DEST || ''}
          onChange={(event) => setOpt('DEST', safeInputValue(event))}
          {...technicalInputProps}
        />
        {isHash ? (
          <TextInput
            size="xs"
            label="Value column #"
            description="Which lookup-row column this field takes"
            placeholder="1"
            value={map.VALUE || ''}
            onChange={(event) => setOpt('VALUE', safeInputValue(event))}
            {...technicalInputProps}
          />
        ) : null}
        {isHash ? (
          <TextInput
            size="xs"
            label="Column separator"
            placeholder="~"
            value={map.VCOLSEP || ''}
            onChange={(event) => setOpt('VCOLSEP', safeInputValue(event))}
            {...technicalInputProps}
          />
        ) : null}
      </SimpleGrid>

      <Text size="xs" fw={800} c="dimmed" mt="sm" mb={4}>
        Matching options
      </Text>
      <Paper className="masking-lookup-section" p="sm">
        <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="xs">
          <Switch
            size="xs"
            label="Uppercase before lookup"
            checked={caseValue === 'UPPER'}
            onChange={(event) => setOpt('CASE', event.currentTarget.checked ? 'UPPER' : '')}
          />
          <Switch
            size="xs"
            label="Trim leading and trailing spaces"
            checked={trimMode === 'BOTH' || trimMode === 'TRUE'}
            onChange={(event) => setTrimMode('BOTH', event.currentTarget.checked)}
          />
          <Switch
            size="xs"
            label="Trim trailing blanks only"
            checked={trimMode === 'RIGHT'}
            onChange={(event) => setTrimMode('RIGHT', event.currentTarget.checked)}
          />
          <Switch size="xs" label="Cache lookup values" checked={cacheOn} onChange={(event) => setCache(event.currentTarget.checked)} />
        </SimpleGrid>
        <Divider my="sm" />
        <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="xs">
          {isHash ? null : (
            <Select
              size="xs"
              label="If no match"
              data={LOOKUP_ACTION_DATA}
              value={map.NOT_FOUND || ''}
              onChange={(next) => setOpt('NOT_FOUND', next || '')}
            />
          )}
          <TextInput
            size="xs"
            label="Trim characters"
            placeholder="e.g. , -"
            value={map.TRIM_CHARS || ''}
            onChange={(event) => setOpt('TRIM_CHARS', safeInputValue(event))}
            {...technicalInputProps}
          />
          {isHash ? (
            <Select
              size="xs"
              label="If hash row is not found"
              data={LOOKUP_ACTION_DATA}
              value={map.NOT_FOUND || ''}
              onChange={(next) => setOpt('NOT_FOUND', next || '')}
            />
          ) : null}
        </SimpleGrid>
      </Paper>

      <Group justify="space-between" mt="sm">
        <Button size="compact-xs" variant="subtle" onClick={() => setAdvanced((open) => !open)}>
          {advanced ? 'Hide advanced' : 'Advanced'}
        </Button>
      </Group>

      <Collapse in={advanced}>
        <Stack gap="xs" mt="xs">
          {isHash ? (
            <SimpleGrid cols={{ base: 1, sm: 3 }} spacing="xs">
              <Select size="xs" label="NULL source" data={LOOKUP_ACTION_DATA} value={map.NULL || ''} onChange={(next) => setOpt('NULL', next || '')} />
              <Select size="xs" label="Spaces source" data={LOOKUP_ACTION_DATA} value={map.SPACES || ''} onChange={(next) => setOpt('SPACES', next || '')} />
              <Select size="xs" label="Zero-length" data={LOOKUP_ACTION_DATA} value={map.ZERO_LEN || ''} onChange={(next) => setOpt('ZERO_LEN', next || '')} />
            </SimpleGrid>
          ) : null}
          {usesDefault ? (
            <TextInput
              size="xs"
              label="Default value"
              description="Inserted for any option set to Default value"
              value={map.DEFAULT || ''}
              onChange={(event) => setOpt('DEFAULT', safeInputValue(event))}
              {...technicalInputProps}
            />
          ) : null}
          <TextInput
            size="xs"
            label="Raw options"
            description="Everything above compiles to this - edit directly if you prefer"
            value={param2}
            onChange={(event) => onParam2Change(safeInputValue(event))}
            {...technicalInputProps}
          />
        </Stack>
      </Collapse>
      <Modal
        opened={browserOpen}
        onClose={() => setBrowserOpen(false)}
        title={
          browserTarget?.kind === 'table'
            ? 'Choose lookup table'
            : browserTarget?.kind === 'lookup'
              ? 'Choose lookup value column'
              : 'Choose source column'
        }
        size="md"
      >
        <Text size="sm" c="dimmed" mb="sm">
          {browserTarget?.kind === 'table'
            ? 'Pick a governed lookup table. You can still type any lookup table name manually.'
            : browserTarget?.kind === 'lookup'
            ? 'Pick the value column from the lookup row. You can still type any lookup column manually.'
            : 'Pick a source column to drive the lookup hash. You can still type any column name manually.'}
        </Text>
        <div className="masking-column-browser">
          {(browserTarget?.kind === 'table' ? tableChoices : browserTarget?.kind === 'lookup' ? lookupColumnChoices : columnChoices).map((column) => (
            <button key={column} type="button" onClick={() => chooseBrowserColumn(column)}>
              <Text fw={750}>{column}</Text>
              <Text size="xs" c="dimmed">
                {browserTarget?.kind === 'table'
                  ? `${mode.toUpperCase()} lookup table`
                  : browserTarget?.kind === 'lookup'
                    ? 'Lookup table value column'
                    : 'Row-context source column'}
              </Text>
            </button>
          ))}
          {browserTarget?.kind === 'table' && !tableChoices.length ? (
            <Text c="dimmed" size="sm">No governed {mode} lookup tables were returned. Type the lookup table name manually.</Text>
          ) : null}
        </div>
      </Modal>
    </div>
  );
}

export function FunctionCard({
  name,
  active,
  onSelect
}: {
  name: string;
  active?: boolean;
  onSelect: (name: string) => void;
}) {
  return (
    <button className={`masking-function-card ${active ? 'is-active' : ''}`} onClick={() => onSelect(name)} type="button">
      <Group justify="space-between" align="flex-start" gap="sm" wrap="nowrap">
        <div>
          <Text fw={780}>{name}</Text>
          <Text size="xs" c="dimmed">
            {functionSummary(name)}
          </Text>
        </div>
        <ThemeIcon variant="light" color={active ? 'blue' : 'gray'} size={30}>
          {name === 'SCRIPT' ? <IconSparkles size={16} /> : <IconShieldCheck size={16} />}
        </ThemeIcon>
      </Group>
      <Group gap={6} mt={8}>
        <Badge variant="light" color="gray">{functionCategory(name)}</Badge>
        {maskParamLabel(name, 1) ? <Badge variant="light">param1</Badge> : null}
        {maskParamLabel(name, 2) ? <Badge variant="light">param2</Badge> : null}
        {!maskParamLabel(name, 1) && !maskParamLabel(name, 2) ? <Badge variant="light" color="gray">no params</Badge> : null}
        <span className="masking-function-try">Try</span>
      </Group>
    </button>
  );
}

export function PreviewResult({ original, masked }: { original?: string | null; masked?: string | null }) {
  if (original === undefined && masked === undefined) return null;
  const display = (value: string | null | undefined) => value === undefined ? '(not returned)' : value === null ? '(null)' : value === '' ? '(empty string)' : JSON.stringify(value);
  return (
    <div className="masking-preview-result">
      <div style={{ minWidth: 0 }}><Text size="xs" fw={700}>Original</Text><code style={{ display: 'block', whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{display(original)}</code></div>
      <IconArrowRight size={18} />
      <div style={{ minWidth: 0 }}><Text size="xs" fw={700}>Masked</Text><code className="is-masked" style={{ display: 'block', whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{display(masked)}</code>
        {typeof original === 'string' && typeof masked === 'string' && <Text size="xs" c={Array.from(original).length === Array.from(masked).length ? 'dimmed' : 'orange'}>
          Characters: {Array.from(original).length} → {Array.from(masked).length}. {Array.from(original).length !== Array.from(masked).length ? 'Length changed; check target capacity. No silent truncation is applied by this preview.' : 'Character length preserved.'} Database byte limits can differ.
        </Text>}
      </div>
    </div>
  );
}

export function EmptyPanel({ title, detail, action }: { title: string; detail: string; action?: ReactNode }) {
  return (
    <Paper className="masking-empty" p="xl">
      <Text fw={780}>{title}</Text>
      <Text c="dimmed" size="sm" maw={560}>
        {detail}
      </Text>
      {action ? <div>{action}</div> : null}
    </Paper>
  );
}

export function InlineDanger({ children, onClick }: { children: ReactNode; onClick: () => void }) {
  return (
    <Button size="compact-xs" variant="subtle" color="red" onClick={onClick}>
      {children}
    </Button>
  );
}

/** Masking preview of a DERIVED template, with stand-in values for the fields it reads. */
const previewDerivedTemplate: TemplatePreview = async (template, samples) => {
  const body: Record<string, string | null> = { function: 'DERIVED', param1: template, param2: 'EMPTY', value: null };
  for (const [field, sample] of Object.entries(samples)) body[`field.${field}`] = sample;
  const result = await apiPost<{ masked?: string | null }>('/api/policies/preview', body);
  return { output: result.masked ?? '' };
};

/**
 * DERIVED template: a one-line summary that opens the template builder. Changes apply on Apply, so
 * editors that save on every change (policy rule rows) save the finished template once.
 */
export function DerivedTemplateControl({ label, value, onChange, columns, size = 'xs' }: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  columns: string[];
  size?: 'xs' | 'sm';
}) {
  const [draft, setDraft] = useState<string | null>(null);
  return (
    <>
      <Input.Wrapper size={size} label={label}>
        <Button
          size={size === 'xs' ? 'xs' : 'sm'}
          variant={value ? 'default' : 'light'}
          color={value ? undefined : 'red'}
          leftSection={<IconBraces size={14} />}
          onClick={() => setDraft(value || '')}
          fullWidth
          justify="flex-start"
          styles={{ label: { minWidth: 0, overflow: 'hidden' } }}
          aria-label={value ? `Edit template ${value}` : 'Set template'}
        >
          <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', lineHeight: 1.6, fontFamily: 'var(--mantine-font-family-monospace)' }}>{value || 'Set template'}</span>
        </Button>
      </Input.Wrapper>
      <Modal opened={draft !== null} onClose={() => setDraft(null)} title={<Text fw={800}>Build this column from other fields</Text>} size="lg" zIndex={520}>
        <Stack gap="md">
          <Text size="sm" c="dimmed">
            The template reads the other columns of the same row as they are written: the masked value of a masked column, the original value of a column without a rule. It never reads the original of a masked column.
          </Text>
          <TemplateBuilder
            label="Template"
            value={draft || ''}
            onChange={setDraft}
            fields={columns}
            placeholder="${first_name} ${last_name}"
            preview={previewDerivedTemplate}
          />
          <Group justify="flex-end">
            <Button variant="default" onClick={() => setDraft(null)}>Cancel</Button>
            <Button disabled={!draft?.trim()} onClick={() => { if (draft?.trim()) onChange(draft); setDraft(null); }}>Apply</Button>
          </Group>
        </Stack>
      </Modal>
    </>
  );
}

/**
 * ADDRESS_US / CITY_STATE_ZIP options: keep the source state, and a key column so that every address
 * column keyed on it (street, city, state, ZIP, full address, in any table) gets the same fake address.
 */
export const indianAddressParts = [
  { value: 'FULL', label: 'Full address' }, { value: 'LINE1', label: 'Address line 1' },
  { value: 'LINE2', label: 'Address line 2' }, { value: 'CITY', label: 'City / postal locality' },
  { value: 'STATE', label: 'State' }, { value: 'PIN', label: 'PIN code' }, { value: 'COUNTRY', label: 'Country' }
];

export function IndianAddressPreview({part, options}: {part:string; options:string}) {
  const [samples,setSamples] = useState<Record<string,string>>({});
  const [result,setResult] = useState<{config:string; rows?:{label:string; value:string}[]; error?:string} | null>(null);
  const [pending,setPending] = useState(false);
  const parsed: Record<string,string> = Object.fromEntries(options.split(';').map(token=>token.split('=',2)).map(([key,value])=>[key.trim().toUpperCase(),value?.trim() || '']));
  const columns = [...new Set((parsed.PARTS ? parsed.PARTS.split(',') : [parsed.SOURCE || parsed.KEY || '']).map(column=>column.trim()).filter(Boolean))];
  const config = JSON.stringify([part,options,samples]);
  return <details><summary>Preview the complete replacement address</summary><Stack gap="xs" mt="xs">
    <Text size="xs" c="dimmed">Only these fictional samples are sent to the backend. No database rows are read or changed.</Text>
    {columns.map(column=><TextInput key={column} size="sm" label={`Fictional value · ${column}`} value={samples[column] || ''} onChange={event=>setSamples({...samples,[column]:event.currentTarget.value})} />)}
    <Button size="xs" variant="light" loading={pending} disabled={!columns.length || !columns.some(column=>samples[column]?.trim())} onClick={async()=>{
      setPending(true); setResult(null);
      try {
        const rows=[];
        for (const component of indianAddressParts) {
          const response=await apiPost<{masked?:string}>('/api/policies/preview',{function:'ADDRESS_IN',param1:component.value,param2:options,value:'Fictional address',seed:'address-preview',...Object.fromEntries(columns.map(column=>[`field.${column}`,samples[column] || '']))});
          rows.push({label:component.label,value:response.masked || ''});
        }
        setResult({config,rows});
      } catch(error) { setResult({config,error:error instanceof Error ? error.message : 'Preview failed'}); }
      finally { setPending(false); }
    }}>Preview all address components</Button>
    {result?.config === config && (result.error ? <Text size="sm" c="red">{result.error}</Text> : <Stack gap={4}>
      {result.rows?.map(row=><div key={row.label}><Text size="xs" fw={600}>{row.label}</Text><Text size="sm">{row.value}</Text></div>)}
      <Text size="xs" c="dimmed">Preview only. Save the reviewed mappings before running masking. Actual runs use their configured seed.</Text>
    </Stack>)}
  </Stack></details>;
}

export function suggestIndianAddressPart(column = '') {
  const name = column.replace(/[^a-z0-9]/gi, '').toLowerCase();
  if (/line2|address2|addr2/.test(name)) return 'LINE2';
  if (/line1|address1|addr1|street/.test(name)) return 'LINE1';
  if (/pincode|postalcode|zipcode/.test(name) || name === 'pin' || name === 'zip') return 'PIN';
  if (/country/.test(name)) return 'COUNTRY';
  if (/state/.test(name)) return 'STATE';
  if (/city|locality|town/.test(name)) return 'CITY';
  return 'FULL';
}

export function IndianAddressOptionsControl({ value, onChange, columns, size }: {
  value: string; onChange: (value: string) => void; columns: string[]; size: 'xs' | 'sm';
}) {
  const options = Object.fromEntries(value.split(';').map(t => t.split('=')).filter(p => p.length === 2).map(([k, v]) => [k.trim().toUpperCase(), v.trim()]));
  const change = (key: string, next: string) => {
    const updated = { ...options, [key]: next };
    onChange(Object.entries(updated).filter(([, v]) => v.trim()).map(([k, v]) => `${k}=${v}`).join(';'));
  };
  const mode = options.SOURCE ? 'SOURCE' : options.PARTS !== undefined ? 'PARTS' : options.KEY ? 'KEY' : 'SOURCE';
  const [method, setMethod] = useState(mode);
  const activeMethod = options.KEY ? 'KEY' : options.SOURCE ? 'SOURCE' : options.PARTS ? 'PARTS' : method;
  const columnInput = (label: string, selected: string, update: (next: string) => void) => <Autocomplete size={size}
    label={label} data={[...new Set(columns)]} value={selected} onChange={update} placeholder="Search or enter the exact column name"
    comboboxProps={{ withinPortal: true, zIndex: 500 }} />;
  return <Stack gap="xs">
    <Select size={size} label="Match the original address using" value={activeMethod} allowDeselect={false}
      comboboxProps={{ withinPortal: true, zIndex: 500 }}
      data={[{value:'SOURCE',label:'One address column · no ID needed'}, {value:'PARTS',label:'Combine split columns · no ID needed'}, {value:'KEY',label:'Existing shared identifier'}]}
      onChange={next => { const selected = next || 'SOURCE'; setMethod(selected); const rest = Object.entries(options).filter(([key]) => !['KEY','SOURCE','PARTS'].includes(key)); onChange(rest.map(([key,val]) => `${key}=${val}`).join(';')); }} />
    {activeMethod === 'KEY' && <>
      {columnInput('Shared address identifier (not necessarily a primary key)', options.KEY || '', v => change('KEY',v))}
      <Text size="xs" c="dimmed">Use the same address identity values across tables. Customer ID works only when each customer has one address.</Text>
    </>}
    {activeMethod === 'SOURCE' && <>
      {columnInput('Matching column (for example ADDRESS_LINE1)', options.SOURCE || '', v => change('SOURCE',v))}
      <Text size="xs" c="dimmed">Use address line 1 or a full-address column. Equal original values get the same complete replacement address.</Text>
    </>}
    <details><summary>How matching works</summary><Stack gap="xs" mt="xs">
    {activeMethod === 'SOURCE' && <Text size="xs">Example: every original “12 Lotus Road” gets the same replacement line 1, line 2, city, state and PIN. Matching on line 1 alone also groups identical streets in different cities. Choose combined columns if city should distinguish them.</Text>}
    <Text size="xs" c="dimmed">Available columns come from the current review. You can enter an exact column name if it is not listed. Across tables, use identical address content and component order. Case, commas and spaces are normalized; abbreviations, missing parts and different ordering are not automatically matched.</Text>
    </Stack></details>
    {activeMethod === 'PARTS' && <AddressSourceParts value={options.PARTS || ''} columns={columns} size={size} onChange={v => change('PARTS',v)} />}
    <details><summary>Advanced: consistency group, state and language</summary><Stack gap="xs" mt="xs">
    <TextInput size={size} label="Consistency group (optional)" value={options.GROUP || ''} onChange={e => change('GROUP', e.currentTarget.value)} placeholder="Default group — or enter home / work" />
    <TextInput size={size} label="Restrict to state (optional full name)" value={options.STATE || ''} onChange={e => change('STATE', e.currentTarget.value)} placeholder="Karnataka" />
    <Select size={size} label="Address language / catalogue" value={options.SCRIPT || 'LATIN'} onChange={script => change('SCRIPT', script || 'LATIN')}
      data={[{ value: 'LATIN', label: 'Latin · broad postal catalogue' }, { value: 'HI', label: 'Hindi · paired demo geography' }, { value: 'LATIN_PAIRED', label: 'Latin companion · paired demo geography' }]} />
    {options.SCRIPT && options.SCRIPT !== 'LATIN' && <Text size="xs" c="dimmed">Paired geography currently covers New Delhi GPO, Lucknow GPO and Jaipur GPO. Use HI and LATIN_PAIRED with the same key, group and seed. Premises are fictional; no all-India Hindi coverage or delivery certification is claimed.</Text>}
    </Stack></details>
    <Text size="xs" c="dimmed">Use the same matching settings and seed across tables. Missing or entirely blank matching values stop the run.</Text>
  </Stack>;
}

function AddressSourceParts({value, onChange, columns, size}: {value:string; onChange:(value:string)=>void; columns:string[]; size:'xs'|'sm'}) {
  const parts = value ? value.split(',') : [''];
  return <Stack gap={4}>
    <Text size="xs">Add source columns in the order they appear in the full address, for example line 1 → line 2 → city → state → PIN → country. Omit a part only if it is also absent in the full address.</Text>
    {parts.map((part,index) => <Group key={index} wrap="nowrap" align="end">
      <Autocomplete style={{flex:1}} size={size} label={`Source part ${index+1}`} value={part} data={[...new Set(columns)]}
        comboboxProps={{withinPortal:true,zIndex:500}} onChange={next => onChange(parts.map((old,i)=>i===index?next:old).join(','))} />
      <ActionIcon aria-label={`Remove source part ${index+1}`} onClick={()=>onChange(parts.filter((_,i)=>i!==index).join(','))}><IconTrash size={14}/></ActionIcon>
    </Group>)}
    <Button size="compact-xs" variant="light" onClick={()=>onChange(parts.join(',')+',')}>Add source column</Button>
  </Stack>;
}

export function AddressOptionsControl({ value, onChange, columns, size = 'xs' }: {
  value: string;
  onChange: (value: string) => void;
  columns: string[];
  size?: 'xs' | 'sm';
}) {
  const options = parseAddressOptions(value);
  const [keyDraft, setKeyDraft] = useState<string | null>(null);
  const keyValue = keyDraft ?? options.key;
  const commitKey = (next: string) => {
    setKeyDraft(null);
    const clean = next.trim();
    if (clean === options.key) return;
    if (clean && !/^[A-Za-z_][A-Za-z0-9_$#.]{0,127}$/.test(clean)) return;
    onChange(composeAddressOptions(options.preserveState, clean));
  };
  const keyInvalid = Boolean(keyValue.trim()) && !/^[A-Za-z_][A-Za-z0-9_$#.]{0,127}$/.test(keyValue.trim());
  return (
    <Stack gap={4}>
      <Select
        size={size}
        label="State"
        data={[{ value: 'NEW', label: 'New state' }, { value: 'PRESERVE', label: 'Keep source state' }]}
        value={options.preserveState ? 'PRESERVE' : 'NEW'}
        allowDeselect={false}
        onChange={(next) => onChange(composeAddressOptions(next === 'PRESERVE', options.key))}
      />
      <Tooltip
        multiline
        w={300}
        withinPortal
        label="Every address column keyed on the same column gets one fake address: street, city, state, ZIP and full address agree, also across tables. Leave empty to mask each column from its own value."
      >
        <Autocomplete
          size={size}
          label="Same address as key"
          placeholder="e.g. customer_id"
          data={columns}
          value={keyValue}
          error={keyInvalid ? 'Column name only' : undefined}
          onChange={setKeyDraft}
          onOptionSubmit={commitKey}
          onBlur={() => { if (keyDraft != null) commitKey(keyDraft); }}
          onKeyDown={(event) => { if (event.key === 'Enter' && keyDraft != null) { event.preventDefault(); commitKey(keyDraft); } }}
          {...technicalInputProps}
        />
      </Tooltip>
    </Stack>
  );
}

function shortLabel(label: string) {
  if (label === 'Part: CITY/STATE/ZIP/FULL') return 'Part';
  if (label.startsWith('Template')) return 'Template';
  if (label.startsWith('Script name')) return 'Script';
  return label.replace('Output ', '').replace(' handling', '');
}
