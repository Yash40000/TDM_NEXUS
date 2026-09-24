'use client';

import { useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, Group, NumberInput, Paper, Select, SimpleGrid, Stack, Text, TextInput, Textarea } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { DatabaseObjectInput } from './database-object-input';
import { TemenosExecutionWorkspace } from './temenos-execution-workspace';

type Field = { name: string; selector: string; function: string; domain: string; param1: string | null; param2: string | null };
type XmlTable = { name: string; schema: string; physical: string; key: string; payload: string; view: string | null; fingerprint: string | null; fields: Field[]; recordKeyRule?: Field | null };
type Relation = { parent: string; parentField: string; child: string; childField: string; q1: boolean; q2: boolean; required: boolean; parentFields?: string[] | null; childFields?: string[] | null; childValueMode?: 'SCALAR' | 'EACH_VALUE' | 'ALIGNED_MV' | null };
type Definition = { name: string; dataSourceId: number | null; tables: XmlTable[]; relationships: Relation[]; root: string; filterField: string; operator: string; value: string; rootLimit: number };
type Saved = { id: string; definition: Definition; createdAt: string };
type Inspection = { fingerprint: string; candidates: { column: string; selector: string | null; kind: string }[]; issues: string[]; views: string[] };
type Result = { status: string; counts: Record<string, number>; loadOrder: string[]; steps: string[]; records: { table: string; recid: string; maskedXml: string }[]; sourceModified: boolean; coverage: string; checks?: Record<string, string>; warnings?: string[] };
type Source = { id: number; name: string; kind: string; role: string };
const base = '/api/discovery/temenos/workspaces';
const functions = ['PRESERVE', 'FULL_NAME', 'FIRST_NAME', 'LAST_NAME', 'EMAIL', 'PHONE', 'FIXED', 'TOKENIZE', 'REDACT', 'FORMAT_PRESERVE', 'IBAN', 'BANK_ACCOUNT'];
const empty = (): Definition => ({ name: '', dataSourceId: null, tables: [], relationships: [], root: '', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 10 });
const field = (): Field => ({ name: '', selector: '', function: 'PRESERVE', domain: '', param1: null, param2: null });

export function TemenosConnectedWorkspace() {
  const { can } = usePermissions();
  const sources = useQuery({ queryKey: ['temenos-workspace-sources'], queryFn: () => apiFetch<Source[]>('/api/datasources'), enabled: can('datasource.read') });
  const saved = useQuery({ queryKey: ['temenos-workspaces'], queryFn: () => apiFetch<Saved[]>(base), enabled: can('discovery.read'), retry: false });
  const capabilities = useQuery({ queryKey: ['temenos-workspace-capabilities'], queryFn: () => apiFetch<{ version: number }>(`${base}/capabilities`), enabled: can('discovery.read'), retry: false });
  const hardenedBackend = (capabilities.data?.version || 0) >= 2;
  const deliveryBackend = (capabilities.data?.version || 0) >= 3;
  const recoveryBackend = (capabilities.data?.version || 0) >= 4;
  const lifecycleBackend = (capabilities.data?.version || 0) >= 5;
  const [draft, setDraft] = useState<Definition>(empty);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [inspections, setInspections] = useState<Record<number, Inspection>>({});
  const [reviewed, setReviewed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [result, setResult] = useState<Result | null>(null);
  const [schema, setSchema] = useState('');
  const [prefix, setPrefix] = useState('FTDM_DEMO_BANK');
  const [installConfirmed, setInstallConfirmed] = useState(false);
  const source = sources.data?.find(s => s.id === draft.dataSourceId);
  const editable = can('discovery.manage') && can('datasource.read');
  const requiresHardenedBackend = draft.tables.some(t => t.recordKeyRule?.function === 'TOKENIZE') || !['ALL', 'EQUALS', 'NOT_EQUALS'].includes(draft.operator);
  const requiresAdvancedBackend = draft.relationships.some(r => (r.parentFields?.length || 0) > 1 || r.childValueMode === 'EACH_VALUE' || r.parent === r.child);
  const requiresAlignedBackend = draft.relationships.some(r => r.childValueMode === 'ALIGNED_MV');
  const unsupportedRelationships = (requiresAdvancedBackend && !deliveryBackend) || (requiresAlignedBackend && !recoveryBackend);
  function change(next: Definition) { setDraft(next); setActiveId(null); setReviewed(false); setResult(null); setError(''); }
  function tableChange(index: number, patch: Partial<XmlTable>, physical = false) {
    change({ ...draft, tables: draft.tables.map((t, i) => i === index ? { ...t, ...patch, ...(physical ? { fingerprint: null } : {}) } : t) });
    if (physical) setInspections(current => { const next = { ...current }; delete next[index]; return next; });
  }
  async function action(work: () => Promise<void>) { setBusy(true); setError(''); try { await work(); } catch (e) { setError(e instanceof Error ? e.message : 'Action failed'); } finally { setBusy(false); } }
  async function inspect(index: number) {
    await action(async () => {
      const inspection = await apiPost<Inspection>(`${base}/inspect`, { dataSourceId: draft.dataSourceId, table: draft.tables[index] });
      tableChange(index, { fingerprint: inspection.fingerprint });
      setInspections(current => ({ ...current, [index]: inspection }));
    });
  }
  function importFields(index: number) {
    const candidates = inspections[index]?.candidates.filter(c => c.kind === 'CANDIDATE' && c.selector) || [];
    // Ambiguous duplicate names/paths require selecting one view, never last-write-wins.
    if (!candidates.length || new Set(candidates.map(c => c.column)).size !== candidates.length || new Set(candidates.map(c => c.selector)).size !== candidates.length) {
      setError('No unambiguous candidates. Choose one view and inspect again, or enter dictionary mappings.'); return;
    }
    tableChange(index, { fields: candidates.map(c => ({ ...field(), name: c.column, selector: c.selector! })) });
  }
  function fields(table: string) { return ['RECID', ...(draft.tables.find(t => t.name === table)?.fields.map(f => f.name).filter(Boolean) || [])]; }
  const tables = [...new Set(draft.tables.map(t => t.name).filter(Boolean))];
  function maskLinkedIdentifiers() {
    // Connected key endpoints form one domain, even where several relationships converge.
    const parents = new Map<string, string>();
    const key = (table: string, field: string) => `${table}:${field}`;
    function root(id: string): string { const parent = parents.get(id); if (!parent) { parents.set(id, id); return id; } return parent === id ? id : root(parent); }
    for (const table of draft.tables) root(key(table.name, 'RECID'));
    for (const r of draft.relationships) {
      const parentFields = r.parentFields?.length ? r.parentFields : [r.parentField];
      const childFields = r.childFields?.length ? r.childFields : [r.childField];
      if (parentFields.length !== childFields.length || [...parentFields, ...childFields].some(f => !f)) { setError('Complete every ordered relationship key pair before masking linked identifiers.'); return; }
      parentFields.forEach((field, i) => {
        const a = root(key(r.parent, field)), b = root(key(r.child, childFields[i]));
        if (a !== b) parents.set(b, a);
      });
    }
    const policy = (table: string, name: string, selector: string): Field => ({ name, selector, function: 'TOKENIZE', domain: `temenos.key.${root(key(table, name))}`, param1: null, param2: null });
    change({ ...draft, tables: draft.tables.map(t => ({ ...t, recordKeyRule: policy(t.name, 'RECID', '$RECID'),
      fields: t.fields.map(f => parents.has(key(t.name, f.name)) ? policy(t.name, f.name, f.selector) : f) })) });
  }
  function download() {
    if (!result) return;
    const url = URL.createObjectURL(new Blob([JSON.stringify({ workspaceId: activeId, ...result }, null, 2)], { type: 'application/json' }));
    const a = document.createElement('a'); a.href = url; a.download = 'forge-temenos-connected-extract.json'; a.click(); window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  return <Stack>
    <Alert color="blue">Connect Oracle or PostgreSQL XML tables, review view-derived field meanings, and export a related masked subset. Extraction never updates source records. Demo installation is a separate, explicit write action.</Alert>
    {!capabilities.isFetching && !hardenedBackend && <Alert color="yellow">Deploy the updated backend to enable identifier masking, typed criteria and streamed source scans. Existing-schema browsing is available now. <Button size="compact-xs" variant="subtle" onClick={() => void capabilities.refetch()}>Check backend version</Button></Alert>}
    {!capabilities.isFetching && hardenedBackend && !deliveryBackend && <Alert color="yellow">Durable extraction, clone recovery and advanced relationship editing require the version 3 backend. Activate the updated backend JAR to enable these controls. <Button size="compact-xs" variant="subtle" onClick={() => void capabilities.refetch()}>Check delivery backend version</Button></Alert>}
    {(sources.isError || saved.isError) && <Alert color="red">Connections or saved workspaces could not load. <Button size="compact-xs" onClick={() => { void sources.refetch(); void saved.refetch(); }}>Retry</Button></Alert>}
    {requiresAdvancedBackend && !deliveryBackend && <Alert color="orange">Deploy backend version 3 before saving or running these advanced relationships. Their semantics must not be silently downgraded.</Alert>}
    {requiresAlignedBackend && !recoveryBackend && <Alert color="orange">Aligned m/s relationships require backend version 4. Activate the updated JAR before saving or extracting; these references must not be treated as scalar values. <Button size="compact-xs" onClick={() => void capabilities.refetch()}>Check backend version</Button></Alert>}
    {deliveryBackend && !lifecycleBackend && <Alert color="blue">Clone reservations, bookmarks and guarded refresh/rewind require backend version 5. Activate the updated JAR to enable these controls. <Button size="compact-xs" onClick={() => void capabilities.refetch()}>Check lifecycle backend</Button></Alert>}
    {error && <Alert color="red" title="Workspace needs attention" withCloseButton onClose={() => setError('')}>{error}</Alert>}
    <Group align="end">
      <Select label="Saved XML workspace" searchable placeholder="Search saved definitions" data={(saved.data || []).map(s => ({ value: s.id, label: `${s.definition.name} · ${s.createdAt}` }))} value={activeId} disabled={busy} style={{ flex: 1 }} onChange={id => { const item = saved.data?.find(s => s.id === id); if (item) { change(item.definition); setActiveId(item.id); setInspections({}); } }} />
      <Button variant="light" disabled={busy} onClick={() => { change(empty()); setInspections({}); }}>New XML workspace</Button>
    </Group>
    <fieldset disabled={busy || !editable} style={{ border: 0, padding: 0, margin: 0, minWidth: 0 }}><Stack>
      <SimpleGrid cols={{ base: 1, md: 2 }}>
        <TextInput label="Workspace name" value={draft.name} onChange={e => change({ ...draft, name: e.currentTarget.value })} />
        <Select label="XML database connection" searchable placeholder="Search Oracle / PostgreSQL" data={(sources.data || []).filter(s => ['ORACLE', 'POSTGRES', 'POSTGRESQL'].includes(s.kind) && ['SOURCE', 'BOTH'].includes(s.role)).map(s => ({ value: String(s.id), label: `${s.name} · ${s.kind}` }))} value={draft.dataSourceId ? String(draft.dataSourceId) : null} onChange={v => { change({ ...draft, dataSourceId: v ? Number(v) : null, tables: draft.tables.map(t => ({ ...t, schema: '', physical: '', view: '', fingerprint: null })) }); setSchema(''); setInspections({}); setInstallConfirmed(false); }} />
      </SimpleGrid>
      <Paper withBorder p="sm"><details><summary style={{ cursor: 'pointer' }}>Install fictional database demo · 3 tables + 3 views</summary><Stack mt="sm">
        <Text size="sm">Uses an existing schema and a new prefix. Creates 2 customers, 3 accounts and 3 transactions. Never overwrites existing objects. Requires a BOTH-role connection and schema creation privileges; Oracle must connect as the schema owner. Oracle DDL can leave partial objects if installation fails.</Text>
        <SimpleGrid cols={2}><DatabaseObjectInput sourceId={draft.dataSourceId} label="Demo schema" value={schema} disabled={busy || !editable} onChange={value => { setSchema(value); setInstallConfirmed(false); }} /><TextInput label="New demo prefix" value={prefix} onChange={e => { setPrefix(e.currentTarget.value); setInstallConfirmed(false); }} /></SimpleGrid>
        <Checkbox label="Create fictional demo objects in this database" checked={installConfirmed} onChange={e => setInstallConfirmed(e.currentTarget.checked)} />
        <Button disabled={!installConfirmed || !schema || !/^FTDM_DEMO_[A-Z0-9]{1,8}$/.test(prefix) || source?.role !== 'BOTH' || !can('datasource.manage')} onClick={() => action(async () => { const d = await apiPost<Definition>(`${base}/install-demo`, { dataSourceId: draft.dataSourceId, schema, prefix, confirmed: true }); change(d); setInspections({}); setInstallConfirmed(false); })}>Install database demo</Button>
      </Stack></details></Paper>
      <Group justify="space-between"><Text fw={700}>1. Tables & dictionary mappings</Text><Button size="xs" variant="light" disabled={draft.tables.length >= 10 || !draft.dataSourceId} onClick={() => change({ ...draft, tables: [...draft.tables, { name: '', schema, physical: '', key: source?.kind === 'ORACLE' ? 'RECID' : 'recid', payload: source?.kind === 'ORACLE' ? 'XMLRECORD' : 'xmlrecord', view: '', fingerprint: null, fields: [] }] })}>Add XML table</Button></Group>
      {draft.tables.map((t, index) => <Paper withBorder p="sm" key={index}><details open={draft.tables.length === 1 || undefined}><summary style={{ cursor: 'pointer' }}>{t.name || `Table ${index + 1}`} · {t.physical || 'Choose physical table'} · {t.fields.length} fields · {t.fingerprint ? 'inspected' : 'inspection required'}</summary><Stack mt="sm">
        <SimpleGrid cols={{ base: 2, md: 3 }}>
          <TextInput label="Application alias" value={t.name} onChange={e => tableChange(index, { name: e.currentTarget.value })} />
          <DatabaseObjectInput sourceId={draft.dataSourceId} label="Table schema" value={t.schema} disabled={busy || !editable} onChange={schema => tableChange(index, { schema, physical: '', view: '' }, true)} />
          <DatabaseObjectInput sourceId={draft.dataSourceId} schema={t.schema} kind="table" label="Physical XML table" value={t.physical} disabled={busy || !editable} onChange={physical => tableChange(index, { physical, view: '' }, true)} />
          {(['key', 'payload'] as const).map(prop => <TextInput key={prop} label={prop === 'key' ? 'Text key column' : 'XML payload column'} value={t[prop]} onChange={e => tableChange(index, { [prop]: e.currentTarget.value }, true)} />)}
          <Select searchable clearable label="Dictionary view (optional)" placeholder="Inspect to discover views" data={inspections[index]?.views || (t.view ? [t.view] : [])} value={t.view} onChange={v => tableChange(index, { view: v }, true)} /></SimpleGrid>
        <Group><Button size="xs" onClick={() => inspect(index)}>Inspect table & views</Button><Button size="xs" variant="light" disabled={!inspections[index]} onClick={() => importFields(index)}>Use view field mappings</Button><Button size="xs" color="red" variant="subtle" onClick={() => { change({ ...draft, tables: draft.tables.filter((_, i) => i !== index), relationships: draft.relationships.filter(r => r.parent !== t.name && r.child !== t.name) }); setInspections({}); }}>Remove table</Button></Group>
        {inspections[index] && <Alert color="yellow"><Text size="sm">View fields are proposals, not approved masking rules. Importing replaces this table’s field list with PRESERVE rules. Resolve unknown fields using your authorized dictionary.</Text>{inspections[index].issues.map((issue, i) => <Text size="xs" key={i}>{issue}</Text>)}</Alert>}
        {t.fields.map((f, fi) => <Paper withBorder p="xs" key={fi}><SimpleGrid cols={{ base: 2, md: 4 }}>
          <TextInput label="Dictionary field" value={f.name} onChange={e => { const value = e.currentTarget.value; tableChange(index, { fields: t.fields.map((v, i) => i === fi ? { ...v, name: value } : v) }); }} />
          <TextInput label="XML selector" placeholder="/row/c1" value={f.selector} onChange={e => { const value = e.currentTarget.value; tableChange(index, { fields: t.fields.map((v, i) => i === fi ? { ...v, selector: value } : v) }); }} />
          <Select searchable label="Field action" data={functions} value={f.function} onChange={v => tableChange(index, { fields: t.fields.map((old, i) => i === fi ? { ...old, function: v || 'PRESERVE', param1: null, param2: null } : old) })} />
          <TextInput label="Identity domain" disabled={f.function === 'PRESERVE'} value={f.domain} onChange={e => { const value = e.currentTarget.value; tableChange(index, { fields: t.fields.map((v, i) => i === fi ? { ...v, domain: value } : v) }); }} />
        </SimpleGrid>{f.function !== 'PRESERVE' && <SimpleGrid cols={2} mt="xs">{(['param1', 'param2'] as const).map(p => <TextInput key={p} label={p === 'param1' ? 'Function parameter 1 (optional)' : 'Function parameter 2 (optional)'} value={f[p] || ''} onChange={e => { const value = e.currentTarget.value; tableChange(index, { fields: t.fields.map((v, i) => i === fi ? { ...v, [p]: value || null } : v) }); }} />)}</SimpleGrid>}<Button size="compact-xs" variant="subtle" color="red" mt="xs" onClick={() => tableChange(index, { fields: t.fields.filter((_, i) => i !== fi) })}>Remove field</Button></Paper>)}
        <Button size="xs" variant="light" onClick={() => tableChange(index, { fields: [...t.fields, field()] })}>Add dictionary field</Button>
      </Stack></details></Paper>)}
      <Group justify="space-between"><Text fw={700}>2. Relationships & traversal</Text><Button size="xs" variant="light" disabled={tables.length < (deliveryBackend ? 1 : 2)} onClick={() => change({ ...draft, relationships: [...draft.relationships, { parent: tables[0], parentField: 'RECID', child: tables[1] || tables[0], childField: '', q1: true, q2: false, required: true }] })}>Add relationship</Button></Group>
      <Text size="sm" c="dimmed">Q1 includes required parents. Q2 includes related children, including rows outside the driver filter. Original and masked output are checked for orphaned references across all declared relationships.</Text>
      {draft.relationships.map((r, index) => {
        const update = (patch: Partial<Relation>) => change({ ...draft, relationships: draft.relationships.map((v, i) => i === index ? { ...v, ...patch } : v) });
        const parents = r.parentFields?.length ? r.parentFields : [r.parentField];
        const children = r.childFields?.length ? r.childFields : [r.childField];
        const pairs = (p: string[], c: string[]) => update({ parentField: p[0] || '', childField: c[0] || '', parentFields: p, childFields: c });
        return <Paper key={index} withBorder p="sm"><Stack gap="xs"><SimpleGrid cols={{ base: 2, md: 4 }}>
          <Select searchable label="Parent application" data={tables} value={r.parent} onChange={v => update({ parent: v || '', parentField: 'RECID', parentFields: null, childFields: null })} />
          <Select searchable label="Parent key" data={fields(r.parent)} value={parents[0]} onChange={v => pairs([v || '', ...parents.slice(1)], children)} />
          <Select searchable label="Child application" data={tables} value={r.child} onChange={v => update({ child: v || '', childField: '', parentFields: null, childFields: null })} />
          <Select searchable label="Child reference" data={fields(r.child)} value={children[0]} onChange={v => pairs(parents, [v || '', ...children.slice(1)])} />
        </SimpleGrid>
        {parents.slice(1).map((p, offset) => <Group key={offset} align="end"><Select searchable label={`Parent key component ${offset + 2}`} data={fields(r.parent)} value={p} onChange={v => pairs(parents.map((f, i) => i === offset + 1 ? v || '' : f), children)} /><Select searchable label={`Child key component ${offset + 2}`} data={fields(r.child)} value={children[offset + 1] || ''} onChange={v => pairs(parents, children.map((f, i) => i === offset + 1 ? v || '' : f))} /><Button size="xs" variant="subtle" onClick={() => pairs(parents.filter((_, i) => i !== offset + 1), children.filter((_, i) => i !== offset + 1))}>Remove key pair</Button></Group>)}
        {deliveryBackend && <Group align="end"><Button size="xs" variant="light" disabled={parents.length >= 8 || r.childValueMode === 'EACH_VALUE'} onClick={() => pairs([...parents, ''], [...children, ''])}>Add composite key pair</Button><Select searchable label="Child reference values" data={[{ value: 'SCALAR', label: 'One value per key component' }, { value: 'EACH_VALUE', label: 'Every repeated XML value', disabled: parents.length > 1 }, ...(recoveryBackend || r.childValueMode === 'ALIGNED_MV' ? [{ value: 'ALIGNED_MV', label: 'Match explicit multivalue / subvalue coordinates', disabled: !recoveryBackend }] : [])]} value={r.childValueMode || 'SCALAR'} onChange={v => update({ childValueMode: v === 'EACH_VALUE' || v === 'ALIGNED_MV' ? v : 'SCALAR' })} /></Group>}
        {r.childValueMode === 'EACH_VALUE' && <Text size="xs">Every repeated value must resolve independently. Composite multivalue associations are not inferred.</Text>}
        {r.childValueMode === 'ALIGNED_MV' && <Text size="xs">Use only a reviewed association: every child key component needs matching explicit m and, when present, s coordinates. XML order does not matter. Missing coordinates, duplicate coordinates, partial tuples and scalar broadcasting are rejected. Parent keys remain scalar.</Text>}
        <Group><Checkbox label="Q1 · parents" checked={r.q1} onChange={e => update({ q1: e.currentTarget.checked })} /><Checkbox label="Q2 · children" checked={r.q2} onChange={e => update({ q2: e.currentTarget.checked })} /><Checkbox label="Reference required" checked={r.required} onChange={e => update({ required: e.currentTarget.checked })} /><Button size="compact-xs" variant="subtle" color="red" onClick={() => change({ ...draft, relationships: draft.relationships.filter((_, i) => i !== index) })}>Remove relationship</Button></Group></Stack></Paper>;
      })}
      <Paper withBorder p="sm"><Stack gap="xs"><Group justify="space-between"><Text fw={700}>Identifier privacy</Text><Button size="xs" variant="light" disabled={!hardenedBackend || !tables.length || tables.length !== draft.tables.length || draft.relationships.some(r => !r.parentField || !r.childField)} onClick={maskLinkedIdentifiers}>Mask linked identifiers</Button></Group>
        <Text size="sm">Apply TOKENIZE to record IDs and every declared relationship endpoint with shared domains. Tokens are 36 characters; they are for the exported subset, not yet validated for your Temenos application. Review the resulting rules before saving.</Text>
        {draft.tables.map((t, i) => <Group key={i} align="end"><Select disabled={!hardenedBackend} label={`${t.name || `Table ${i + 1}`} record ID`} data={['PRESERVE', 'TOKENIZE']} value={t.recordKeyRule?.function || 'PRESERVE'} onChange={value => tableChange(i, { recordKeyRule: value === 'TOKENIZE' ? { name: 'RECID', selector: '$RECID', function: 'TOKENIZE', domain: t.recordKeyRule?.domain || `temenos.key.${t.name}:RECID`, param1: null, param2: null } : null })} />
          {t.recordKeyRule?.function === 'TOKENIZE' && <TextInput label={`${t.name} key domain`} value={t.recordKeyRule.domain} onChange={e => tableChange(i, { recordKeyRule: { ...t.recordKeyRule!, domain: e.currentTarget.value } })} />}</Group>)}
        {draft.tables.some(t => t.recordKeyRule?.function !== 'TOKENIZE') && <Text size="sm" c="orange">Some record IDs are preserved. These can contain sensitive identifiers; referential integrity alone is not anonymisation.</Text>}
      </Stack></Paper>
      <Text fw={700}>3. Select driver records</Text>
      <SimpleGrid cols={{ base: 2, md: 5 }}>
        <Select searchable label="Driver application" data={tables} value={draft.root} onChange={v => change({ ...draft, root: v || '', filterField: 'RECID' })} />
        <Select searchable label="Filter field" data={fields(draft.root)} value={draft.filterField} disabled={draft.operator === 'ALL'} onChange={v => change({ ...draft, filterField: v || '' })} />
        <Select searchable label="Match" data={[{ value: 'ALL', label: 'All records' }, { value: 'EQUALS', label: 'Equals (text)' }, { value: 'NOT_EQUALS', label: 'Not equals (text)' }, { value: 'IN', label: 'In list (exact text)' }, { value: 'NOT_IN', label: 'Not in list (exact text)' }, { value: 'IS_EMPTY', label: 'Missing or empty' }, { value: 'NOT_EMPTY', label: 'Present and not empty' }, { value: 'NUM_GT', label: 'Number >' }, { value: 'NUM_GE', label: 'Number ≥' }, { value: 'NUM_LT', label: 'Number <' }, { value: 'NUM_LE', label: 'Number ≤' }, { value: 'NUM_BETWEEN', label: 'Number between (inclusive)' }, { value: 'DATE_BEFORE', label: 'Date before' }, { value: 'DATE_AFTER', label: 'Date after' }, { value: 'DATE_BETWEEN', label: 'Date between (inclusive)' }]} value={draft.operator} onChange={v => change({ ...draft, operator: v || 'ALL', value: '' })} />
        <Textarea label="Filter value" minRows={1} autosize maxRows={4} description={draft.operator.endsWith('BETWEEN') ? 'Lower and upper bounds on separate lines' : ['IN', 'NOT_IN'].includes(draft.operator) ? 'One exact value per line' : draft.operator.startsWith('DATE_') ? 'YYYY-MM-DD' : undefined} value={draft.value} disabled={['ALL', 'IS_EMPTY', 'NOT_EMPTY'].includes(draft.operator)} onChange={e => change({ ...draft, value: e.currentTarget.value })} />
        <NumberInput label="Driver record limit" min={1} max={500} value={draft.rootLimit} onChange={v => change({ ...draft, rootLimit: Number(v) })} />
      </SimpleGrid>
      <Text size="xs" c="dimmed">Bounded extract: up to 10 tables, 1,000 selected rows per table / 5,000 total. Larger source tables are scanned without retaining every row; scan/time limits still apply. Related rows may exceed the driver limit. Version 3 supports ordered composite keys, single-key repeated references, self references and cyclic export. Cyclic clone loading is blocked.</Text>
      <Checkbox label="I reviewed field meanings, masking rules and relationships for this database" checked={reviewed} onChange={e => setReviewed(e.currentTarget.checked)} />
      <Group><Button disabled={!reviewed || !draft.tables.length || draft.tables.some(t => !t.fingerprint) || (requiresHardenedBackend && !hardenedBackend) || unsupportedRelationships} onClick={() => action(async () => { const item = await apiPost<Saved>(base, { definition: draft, reviewed: true }); setActiveId(item.id); setResult(null); await saved.refetch(); })}>Save reviewed workspace</Button><Text size="xs" c="dimmed">Saves a new immutable definition; any edit requires a new review.</Text></Group>
    </Stack></fieldset>
    <Group><Button loading={busy} disabled={!activeId || !editable || !can('provision.run') || (requiresHardenedBackend && !hardenedBackend) || unsupportedRelationships} onClick={() => action(async () => { setResult(null); setResult(await apiPost<Result>(`${base}/${activeId}/extract`, {})); })}>Extract & mask saved workspace</Button>{activeId && <Badge>Saved definition</Badge>}</Group>
    {activeId && deliveryBackend && <TemenosExecutionWorkspace key={activeId} workspaceId={activeId} tables={draft.tables} sources={sources.data || []} recoveryEnabled={recoveryBackend} lifecycleEnabled={lifecycleBackend} enabled={editable && can('provision.run') && !unsupportedRelationships} />}
    {result && <Paper withBorder p="md"><Stack><Group justify="space-between"><Badge color="teal">Declared RI validated</Badge><Button onClick={download}>Download masked extract</Button></Group><Text>{Object.entries(result.counts).map(([name, count]) => `${name}: ${count}`).join(' · ')}</Text><Text size="sm">Parent-first order: {result.loadOrder.join(' → ')}</Text>{result.steps.map((step, i) => <Text size="sm" key={i}>{step}</Text>)}<Text size="sm">{result.coverage}. Source records unchanged.</Text>
      {!!result.warnings?.length && <Alert color="yellow" title="Before using this extract">{result.warnings.map(warning => <Text size="sm" key={warning}>{warning}</Text>)}</Alert>}
      {result.checks && <details><summary>Validation evidence</summary><Stack gap="xs" mt="sm">{Object.entries(result.checks).map(([name, status]) => <Group key={name} justify="space-between"><Text size="sm">{name}</Text><Badge color={status.startsWith('PASSED') ? 'teal' : 'orange'}>{status.replaceAll('_', ' ')}</Badge></Group>)}</Stack></details>}
      <details><summary>Inspect exported XML ({result.records.length} records)</summary>{result.records.slice(0, 20).map(r => <div key={`${r.table}:${r.recid}`}><Text size="sm" mt="sm">{r.table} · {r.recid}</Text><Code block style={{ whiteSpace: 'pre-wrap' }}>{r.maskedXml}</Code></div>)}{result.records.length > 20 && <Text>Download contains the remaining records.</Text>}</details></Stack></Paper>}
  </Stack>;
}
