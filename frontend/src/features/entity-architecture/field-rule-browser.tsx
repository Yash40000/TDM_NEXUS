'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, Loader, Modal, Select, Text, TextInput } from '@mantine/core';
import { IconAlertCircle, IconCheck, IconSearch } from '@tabler/icons-react';
import { useMutation, useQuery } from '@tanstack/react-query';

import { apiFetch, apiPost } from '@/lib/api';
import { ParamControl, suggestIndianAddressPart, IndianAddressPreview } from '@/features/masking/components';
import { findSpec, GeneratorParamFields, paramErrors, paramFields, summarizeParams } from '@/features/synthetic/components/generator-params';
import type { GeneratorSpec } from '@/features/synthetic/types';
import type { CatalogEntry } from '@/features/synthetic/types';
import { catalogName } from '@/features/synthetic/utils';
import './field-rule-browser.css';

/** Generators that read other fields of a generated row. Entity Architecture runs stop at preflight for them. */
export const ROW_DERIVED_GENERATORS = new Set(['TEMPLATE', 'COPY', 'CASE', 'DATE_AFTER', 'LOOKUP', 'API']);

export type FieldRuleCatalogItem = {
  id: string;
  kind: 'MASK' | 'GENERATE';
  name: string;
  label: string;
  category?: string;
  description?: string;
  parameters: { key: string; label: string; required?: boolean; placeholder?: string }[];
  compatibleTypes?: string[];
  compatibility: 'COMPATIBLE' | 'INCOMPATIBLE' | 'REVIEW';
  compatibilityReason?: string;
  readiness: 'AVAILABLE' | 'CONTEXT_REQUIRED' | 'REVIEW';
  readinessReason?: string;
  dependencies?: string[];
  example?: string;
};

type Props = {
  kind: 'MASK' | 'GENERATE';
  column: string;
  dataType: string;
  value: string | null;
  param1?: string | null;
  param2?: string | null;
  fallbackItems: FieldRuleCatalogItem[];
  registryPending?: boolean;
  registryError?: boolean;
  restrictedTo?: string[];
  contextNote?: string;
  disabled?: boolean;
  /** Synthetic generator registry with typed settings, so GENERATE uses the same inputs as Synthetic data. */
  generatorSpecs?: GeneratorSpec[];
  availableColumns?: string[];
  onApply: (selection: { name: string | null; param1: string | null; param2: string | null }) => void;
};

export function FieldRuleBrowser({ kind, column, dataType, value, param1, param2, fallbackItems, registryPending, registryError, restrictedTo, contextNote, disabled, generatorSpecs, availableColumns = [], onApply }: Props) {
  const label = kind === 'MASK' ? 'Masking function' : 'Generator';
  const title = `Choose ${label.toLowerCase()} for ${column}`;
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const [category, setCategory] = useState('All');
  const [compatibleOnly, setCompatibleOnly] = useState(true);
  const [candidate, setCandidate] = useState<string | null>(null);
  const [parameters, setParameters] = useState({ param1: '', param2: '' });
  const [reference, setReference] = useState(emptyReference());
  const detailRef = useRef<HTMLElement>(null);
  const samplesRef = useRef<HTMLDivElement>(null);
  const preview = useMutation({
    mutationFn: (request: { kind: string; name: string; param1: string; param2: string; dataType: string; count: number }) => apiPost<{
      status: 'PREVIEWED' | 'CONTEXT_REQUIRED' | 'REVIEW' | 'INCOMPATIBLE';
      message: string;
      samples: { input: string | null; output: string | null }[];
      warnings: string[];
    }>('/api/entity-architectures/rule-catalog/preview', request)
  });
  const catalog = useQuery({
    queryKey: ['entity-architecture', 'rule-catalog', kind, dataType],
    enabled: opened,
    staleTime: 60_000,
    retry: false,
    queryFn: async () => {
      const result = await apiFetch<{ items: FieldRuleCatalogItem[] }>(`/api/entity-architectures/rule-catalog?kind=${kind}&dataType=${encodeURIComponent(dataType)}&compatibleOnly=false`);
      if (!result || !Array.isArray(result.items)) throw new Error('Rule metadata is unavailable.');
      return result.items;
    }
  });
  const referenceMode = kind === 'GENERATE' && candidate === 'REFERENCE_TABLE';
  const sourceQuery = useQuery({
    queryKey: ['entity-reference-sources'],
    enabled: opened && referenceMode,
    queryFn: () => apiFetch<Array<{ id: number; name: string; kind?: string; role?: string }>>('/api/datasources')
  });
  const schemaQuery = useQuery({
    queryKey: ['entity-reference-schemas', reference.sourceId],
    enabled: opened && referenceMode && Boolean(reference.sourceId),
    queryFn: () => apiFetch<CatalogEntry[]>(`/api/datasources/${reference.sourceId}/schemas`)
  });
  const tableQuery = useQuery({
    queryKey: ['entity-reference-tables', reference.sourceId, reference.schema],
    enabled: opened && referenceMode && Boolean(reference.sourceId && reference.schema),
    queryFn: () => apiFetch<CatalogEntry[]>(`/api/datasources/${reference.sourceId}/tables?schema=${encodeURIComponent(reference.schema)}`)
  });
  const columnQuery = useQuery({
    queryKey: ['entity-reference-columns', reference.sourceId, reference.schema, reference.table],
    enabled: opened && referenceMode && Boolean(reference.sourceId && reference.schema && reference.table),
    queryFn: () => apiFetch<CatalogEntry[]>(`/api/datasources/${reference.sourceId}/tables/${encodeURIComponent(reference.table)}/columns?schema=${encodeURIComponent(reference.schema)}`)
  });
  const items = useMemo(() => {
    const unique = new Map<string, FieldRuleCatalogItem>();
    for (const item of catalog.data ?? fallbackItems) {
      if (item.name && (!restrictedTo || restrictedTo.includes(item.name))) unique.set(item.name, item);
    }
    return [...unique.values()].sort((a, b) => a.label.localeCompare(b.label));
  }, [catalog.data, fallbackItems, restrictedTo]);
  const categories = [...new Set(items.map((item) => item.category || 'Other'))].sort();
  const filtered = items.filter((item) => {
    const haystack = `${item.label} ${item.name} ${item.category || ''} ${item.description || ''} ${item.example || ''} ${item.parameters.map((parameter) => parameter.label).join(' ')}`.toLowerCase();
    return (category === 'All' || category === (item.category || 'Other'))
      && (!compatibleOnly || item.compatibility !== 'INCOMPATIBLE')
      && search.toLowerCase().trim().split(/\s+/).filter(Boolean).every((word) => haystack.includes(word));
  });
  const selected = items.find((item) => item.name === candidate);
  const stored = items.find((item) => item.name === value);
  const supportedParameters = selected?.parameters.filter((parameter) => parameter.key === 'param1' || parameter.key === 'param2') || [];
  // GENERATE: the Synthetic registry's typed settings (choices, numbers, dates, weights, Start at ...) when it has them.
  const typedSpec = kind === 'GENERATE' && selected ? findSpec(generatorSpecs || [], selected.name) : null;
  const typedFields = typedSpec && Array.isArray(typedSpec.params) ? paramFields(typedSpec) : null;
  const storedSpec = kind === 'GENERATE' && value ? findSpec(generatorSpecs || [], value) : null;
  const storedSummary = value === 'REFERENCE_TABLE'
    ? (() => { const binding = parseReferenceBinding(param1); return binding.column ? `${binding.schema}.${binding.table}.${binding.column} · ${param2 || 'CYCLE'}${binding.inputField ? ` by ${binding.inputField}` : ''}` : 'Choose a reference table and column'; })()
    : storedSpec && Array.isArray(storedSpec.params) ? summarizeParams(paramFields(storedSpec), param1, param2).text : null;
  const rowDerived = kind === 'GENERATE' && Boolean(selected && ROW_DERIVED_GENERATORS.has(selected.name.toUpperCase()));
  const missingRequired = referenceMode ? !reference.sourceId || !reference.schema || !reference.table || !reference.column
    || ((parameters.param2 || 'CYCLE').startsWith('MATCH_') && (!reference.matchColumn || !reference.inputField))
    : typedFields
    ? Object.keys(paramErrors(typedFields, parameters.param1, parameters.param2)).length > 0
    : selected?.parameters.some((parameter) => parameter.required && !String(parameters[parameter.key as keyof typeof parameters] || '').trim());
  const unsupportedRequired = selected?.parameters.filter((parameter) => parameter.required && parameter.key !== 'param1' && parameter.key !== 'param2') || [];
  const unavailable = Boolean(value && !stored && !catalog.isPending && !registryPending);
  const loading = catalog.isPending && opened;
  const previewCurrent = preview.variables?.name === candidate && preview.variables.param1 === parameters.param1 && preview.variables.param2 === parameters.param2;
  useEffect(() => {
    if (!previewCurrent || (!preview.data && !preview.error) || !detailRef.current || !samplesRef.current) return;
    const panel = detailRef.current;
    const top = samplesRef.current.getBoundingClientRect().top - panel.getBoundingClientRect().top + panel.scrollTop;
    panel.scrollTo({ top: Math.max(0, top - 8) });
  }, [previewCurrent, preview.data, preview.error]);

  function inspect(name: string) {
    preview.reset();
    setCandidate(name);
    setParameters(name === value ? { param1: param1 || (name === 'ADDRESS_IN' ? suggestIndianAddressPart(column) : ''), param2: param2 || (name === 'ADDRESS_IN' ? `SOURCE=${column}` : '') } : name === 'ADDRESS_IN' ? {param1:suggestIndianAddressPart(column),param2:`SOURCE=${column}`} : { param1: '', param2: '' });
    setReference(name === value && name === 'REFERENCE_TABLE' ? parseReferenceBinding(param1) : emptyReference());
  }

  function changeReference(next: ReturnType<typeof emptyReference>, mode = parameters.param2 || 'CYCLE') {
    setReference(next);
    setParameters({ param1: referenceBinding(next, mode), param2: mode });
  }

  return <div className="field-rule-choice">
    <Text component="span" size="sm" fw={500}>{label}</Text>
    <Button
      variant="default"
      fullWidth
      disabled={disabled}
      className="field-rule-choice-trigger"
      rightSection={<IconSearch size={16} />}
      aria-label={`${label}: ${value || `Choose ${label.toLowerCase()}`}`}
      onClick={() => {
        setSearch('');
        setCategory('All');
        setCompatibleOnly(true);
        setCandidate(value);
        setParameters({ param1: param1 || (value === 'ADDRESS_IN' ? suggestIndianAddressPart(column) : ''), param2: param2 || (value === 'ADDRESS_IN' ? `SOURCE=${column}` : '') });
        setReference(value === 'REFERENCE_TABLE' ? parseReferenceBinding(param1) : emptyReference());
        preview.reset();
        setOpened(true);
      }}
    ><span>{stored?.label || value || `Browse ${label.toLowerCase()} library`}</span></Button>
    {value ? <Text size="xs" c="dimmed" className="field-rule-choice-summary">{storedSummary || ([param1, param2].filter(Boolean).length ? 'Parameters configured · open to review or change' : 'Open to review compatibility and parameters')}</Text> : null}

    <Modal opened={opened} onClose={() => setOpened(false)} title={title} size="min(1060px, 96vw)" centered closeButtonProps={{ 'aria-label': `Close ${title}` }} classNames={{ body: 'field-rule-browser-body' }}>
      <div className="field-rule-browser">
        <div className="field-rule-browser-context">
          <div><Text fw={700}>{column}</Text><Text size="xs" c="dimmed">{dataType || 'Data type unavailable'}</Text></div>
          <Text size="xs" c="dimmed">Inspect a rule, configure it, then apply to this draft.</Text>
        </div>
        {contextNote ? <Alert color="blue" py="xs">{contextNote}</Alert> : null}
        {catalog.isError ? <Alert color="yellow" title="Detailed rule catalogue unavailable" icon={<IconAlertCircle size={16} />}>
          {registryError ? 'The rule registry also failed to load. Existing mappings are preserved; retry before choosing a rule.' : 'Showing names and available metadata from the rule registry. Compatibility and dependencies still need plan validation.'}
          <Button size="compact-xs" variant="subtle" onClick={() => void catalog.refetch()}>Retry catalogue</Button>
        </Alert> : null}
        {unavailable ? <Alert color="red" title="Current rule is not available for this field">{value} is not in this field&apos;s available catalogue. Your saved mapping is unchanged. Choose an available replacement or clear it explicitly.</Alert> : null}
        <div className="field-rule-browser-search">
          <TextInput leftSection={<IconSearch size={17} />} aria-label={`Search ${label.toLowerCase()} library`} placeholder="Search name, purpose, category or parameter" value={search} onChange={(event) => setSearch(event.currentTarget.value)} autoFocus />
          <Checkbox label="Hide incompatible types" checked={compatibleOnly} onChange={(event) => setCompatibleOnly(event.currentTarget.checked)} />
        </div>
        <Group gap={6} className="field-rule-browser-categories" role="group" aria-label="Rule categories">
          {['All', ...categories].map((name) => <Button key={name} size="compact-xs" variant={category === name ? 'filled' : 'default'} aria-pressed={category === name} onClick={() => setCategory(name)}>{name}</Button>)}
        </Group>
        <div className="field-rule-browser-panels">
          <section className="field-rule-browser-results" aria-label="Matching rules" aria-busy={loading}>
            <Text size="xs" c="dimmed" px="xs" py={6}>{filtered.length} matching {kind === 'MASK' ? 'functions' : 'generators'}</Text>
            {loading ? <div className="field-rule-browser-empty"><Loader size="sm" /><Text size="sm">Loading rule catalogue...</Text></div> : filtered.map((item) => <button type="button" key={item.id} aria-label={`Inspect ${item.label}`} aria-pressed={candidate === item.name} className={`field-rule-browser-result${candidate === item.name ? ' is-selected' : ''}`} onClick={() => inspect(item.name)}>
              <span><b>{item.label}</b><small>{item.description || item.name}</small></span>
              {value === item.name ? <Badge size="xs" variant="light">Current</Badge> : item.compatibility === 'INCOMPATIBLE' ? <Badge size="xs" color="red">Type mismatch</Badge> : kind === 'GENERATE' && ROW_DERIVED_GENERATORS.has(item.name.toUpperCase()) ? <Badge size="xs" color="gray" variant="light" style={{ flex: 'none' }}>Synthetic only</Badge> : null}
            </button>)}
            {!loading && !filtered.length ? <div className="field-rule-browser-empty"><IconSearch size={24} /><Text fw={600}>No matching rules</Text><Text size="sm" c="dimmed">Try a different search or category. Existing mappings are unchanged.</Text><Button variant="subtle" size="xs" onClick={() => { setSearch(''); setCategory('All'); }}>Clear search and category</Button></div> : null}
          </section>
          <section ref={detailRef} className="field-rule-browser-detail" aria-label="Rule details">
            {selected && !loading ? <>
              <Group justify="space-between" align="flex-start"><div><Text fw={750} size="lg">{selected.label}</Text><Text size="xs" c="dimmed">{selected.name} · {selected.category || 'Other'}</Text></div><Badge color={selected.compatibility === 'COMPATIBLE' ? 'green' : selected.compatibility === 'INCOMPATIBLE' ? 'red' : 'yellow'}>{selected.compatibility === 'COMPATIBLE' ? 'Type compatible' : selected.compatibility === 'INCOMPATIBLE' ? 'Type mismatch' : 'Review type'}</Badge></Group>
              <Text size="sm">{selected.description || 'No description supplied by the registry.'}</Text>
              {rowDerived ? null : <Alert color={selected.compatibility === 'INCOMPATIBLE' ? 'red' : selected.readiness === 'AVAILABLE' ? 'blue' : 'yellow'} py="xs" title={selected.readiness === 'AVAILABLE' ? 'Available in runtime' : selected.readiness === 'CONTEXT_REQUIRED' ? 'Additional configuration required' : 'Review before execution'}>
                {selected.compatibility === 'INCOMPATIBLE' ? selected.compatibilityReason || `This rule is not compatible with ${dataType}.` : selected.readinessReason || 'Execution-plan validation checks parameters, target constraints and linked-field dependencies.'}
              </Alert>}
              {rowDerived ? <Alert color="orange" py="xs" title="Not run by Entity Architecture operations yet">
                {selected.name} builds its value from other fields of a generated row. Entity copies and generation runs stop at preflight when a field uses it, so it cannot be applied here. Use it in a Synthetic data design, or pick a standalone generator.
              </Alert> : null}
              {selected.dependencies?.length ? <div><Text size="xs" fw={700}>Dependencies</Text>{selected.dependencies.map((dependency) => <Text key={dependency} size="sm">{dependency}</Text>)}</div> : null}
              {selected.example ? <div className="field-rule-browser-example"><Text size="xs" c="dimmed">Illustrative example · not a preview</Text><Text size="sm">{selected.example}</Text></div> : null}
              <div className="field-rule-browser-parameters"><Text fw={700} size="sm">Parameters</Text>
                {referenceMode ? <>
                  <Text size="sm" c="dimmed">Choose the separate table that owns the original value. The run reads up to 10,000 non-null rows and does not save their values in the plan.</Text>
                  {[sourceQuery, schemaQuery, tableQuery, columnQuery].some((query) => query.isError)
                    ? <Alert color="red" py="xs">Reference metadata could not be loaded. Check access to the source connection and retry opening this rule.</Alert> : null}
                  <Select label="Reference data source" searchable data={(sourceQuery.data || []).filter((source) => ['SOURCE', 'BOTH'].includes(String(source.role || '').toUpperCase())).map((source) => ({ value: String(source.id), label: source.name }))} value={reference.sourceId || null} onChange={(sourceId) => changeReference({ ...emptyReference(), sourceId: sourceId || '' })} />
                  <Select label="Schema" searchable data={(schemaQuery.data || []).map((item) => catalogName(item, 'schema')).filter(Boolean)} value={reference.schema || null} onChange={(schema) => changeReference({ ...reference, schema: schema || '', table: '', column: '', matchColumn: '' })} disabled={!reference.sourceId} />
                  <Select label="Lookup table" searchable data={(tableQuery.data || []).map((item) => catalogName(item, 'table')).filter(Boolean)} value={reference.table || null} onChange={(table) => changeReference({ ...reference, table: table || '', column: '', matchColumn: '' })} disabled={!reference.schema} />
                  <Select label="Original value column" searchable data={(columnQuery.data || []).map((item) => catalogName(item, 'column')).filter(Boolean)} value={reference.column || null} onChange={(column) => changeReference({ ...reference, column: column || '' })} disabled={!reference.table} />
                  <Select label="Selection or lookup mode" data={[{ value: 'CYCLE', label: 'Read once · cycle through values' }, { value: 'FIRST', label: 'Read once · first value' }, ...(availableColumns.length ? [{ value: 'MATCH_BEFORE', label: 'Read once · match each generated row' }, { value: 'MATCH_EACH', label: 'Query source for each generated row (up to 1,000)' }] : [])]} value={parameters.param2 || 'CYCLE'} allowDeselect={false} onChange={(mode) => changeReference(reference, mode || 'CYCLE')} />
                  {(parameters.param2 || 'CYCLE').startsWith('MATCH_') && <>
                    <Select label="Source match column" searchable data={(columnQuery.data || []).map((item) => catalogName(item, 'column')).filter(Boolean)} value={reference.matchColumn || null} onChange={(matchColumn) => changeReference({ ...reference, matchColumn: matchColumn || '' })} disabled={!reference.table} />
                    <Select label="Generated match field" description="This field is generated first; its value finds the matching source row." searchable data={availableColumns.filter((name) => name !== column)} value={reference.inputField || null} onChange={(inputField) => changeReference({ ...reference, inputField: inputField || '' })} />
                  </>}
                  <Text size="xs" c="dimmed">If this field is a foreign key, the referenced records must also exist in the destination database. A unique target column cannot repeat an original value.</Text>
                </> : rowDerived ? <Text size="sm" c="dimmed">Configured in a Synthetic data design, where the other fields of the row exist.</Text> : typedFields ? <GeneratorParamFields fields={typedFields} param1={parameters.param1} param2={parameters.param2}
                  onChange={(patch) => setParameters((current) => ({ ...current, ...patch }))} /> : <>
                  {supportedParameters.map((parameter) => kind === 'MASK' && ['ADDRESS_IN', 'ADDRESS_US', 'NATIONAL_ID', 'FIRST_NAME', 'MIDDLE_NAME', 'LAST_NAME', 'FULL_NAME', 'PHONE', 'COMPANY'].includes(selected.name)
                    ? <ParamControl key={parameter.key} functionName={selected.name} index={parameter.key === 'param1' ? 1 : 2} value={parameters[parameter.key as keyof typeof parameters]} columns={[...new Set([...availableColumns, column])]} onChange={next => setParameters(current => ({ ...current, [parameter.key]: next }))} />
                    : <TextInput key={parameter.key} label={parameter.label} required={parameter.required} description={parameter.required ? 'Required' : 'Optional'} placeholder={parameter.placeholder || ''} value={parameters[parameter.key as keyof typeof parameters]} onChange={(event) => { const next = event.currentTarget.value; setParameters((current) => ({ ...current, [parameter.key]: next })); }} />)}
                  {!supportedParameters.length ? <Text size="sm" c="dimmed">No configurable parameters are listed for this rule.</Text> : null}
                </>}
                {missingRequired && !rowDerived ? <Text size="xs" c="red">{typedFields ? 'Fix the settings above before applying.' : 'Complete the required parameters before applying.'}</Text> : null}
                {unsupportedRequired.length ? <Text size="xs" c="red">This rule requires configuration not supported in this field editor: {unsupportedRequired.map((parameter) => parameter.label).join(', ')}. Configure it through its governed design instead.</Text> : null}
              </div>
              <div ref={samplesRef} className="field-rule-browser-samples">
                {kind === 'MASK' && selected.name === 'ADDRESS_IN' ? <IndianAddressPreview part={parameters.param1} options={parameters.param2} /> : null}
                <Group justify="space-between"><Text fw={700} size="sm">Test the rule</Text><Button size="xs" variant="light" disabled={selected.name === 'ADDRESS_IN' || selected.compatibility === 'INCOMPATIBLE' || rowDerived || referenceMode || Boolean(missingRequired)} loading={preview.isPending && previewCurrent} onClick={() => preview.mutate({ kind, name: selected.name, ...parameters, dataType, count: 3 })}>Try with sample data</Button></Group>
                <Text size="xs" c="dimmed">Uses fabricated values only. No source database reads, hosted AI, or saved data changes.</Text>
                {previewCurrent && preview.isError ? <Alert color="yellow" py="xs">Preview is unavailable. Your mapping has not changed. {preview.error instanceof Error ? preview.error.message : 'Try again later.'}</Alert> : null}
                {previewCurrent && preview.data ? <div aria-live="polite">
                  <Text size="sm" fw={600}>{preview.data.message}</Text>
                  {preview.data.status === 'PREVIEWED' && preview.data.samples.length ? <div className="field-rule-browser-sample-values">{preview.data.samples.map((sample, index) => <div key={index}>{sample.input !== null ? <><span>{sample.input}</span><span aria-hidden="true">→</span></> : null}<code>{sample.output === null ? 'NULL' : sample.output}</code></div>)}</div> : null}
                  {preview.data.warnings.map((warning) => <Text key={warning} size="xs" c="yellow.8">{warning}</Text>)}
                </div> : null}
              </div>
            </> : <div className="field-rule-browser-empty"><IconSearch size={28} /><Text fw={600}>Choose a rule to inspect</Text><Text size="sm" c="dimmed">See its purpose, type compatibility, dependencies and parameters here before changing the field.</Text></div>}
          </section>
        </div>
        <footer className="field-rule-browser-footer">
          <Button variant="subtle" color="red" disabled={!value} onClick={() => { onApply({ name: null, param1: null, param2: null }); setOpened(false); }}>Clear selection</Button>
          <Group gap="xs"><Button variant="default" onClick={() => setOpened(false)}>Cancel</Button><Button leftSection={<IconCheck size={15} />} disabled={!selected || loading || selected.compatibility === 'INCOMPATIBLE' || rowDerived || Boolean(missingRequired)} onClick={() => {
            if (!selected) return;
            onApply({ name: selected.name, param1: parameters.param1 || null, param2: parameters.param2 || null });
            setOpened(false);
          }}>Apply {label.toLowerCase()}</Button></Group>
        </footer>
      </div>
    </Modal>
  </div>;
}

function parseReferenceBinding(binding?: string | null) {
  const parts = (binding || '').split('|');
  return parts.length === 4 || parts.length === 6
    ? { sourceId: parts[0], schema: parts[1], table: parts[2], column: parts[3], matchColumn: parts[4] || '', inputField: parts[5] || '' }
    : emptyReference();
}

function emptyReference() { return { sourceId: '', schema: '', table: '', column: '', matchColumn: '', inputField: '' }; }

function referenceBinding(reference: ReturnType<typeof emptyReference>, mode: string) {
  if (!reference.sourceId || !reference.schema || !reference.table || !reference.column) return '';
  const base = [reference.sourceId, reference.schema, reference.table, reference.column];
  return mode.startsWith('MATCH_') && reference.matchColumn && reference.inputField
    ? [...base, reference.matchColumn, reference.inputField].join('|') : base.join('|');
}
