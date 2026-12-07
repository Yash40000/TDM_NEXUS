'use client';
import { useEffect, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Drawer, Group, NumberInput, Paper, Select, SimpleGrid, Stack, Switch, Text, TextInput, Textarea } from '@mantine/core';
import { IconEdit, IconPlus, IconSearch, IconTrash } from '@tabler/icons-react';
import { useConfirm } from '@/components/confirm';
import { apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { QueryErrorBanner } from '@/components/query-error-banner';
import { maskParamMeta } from '@/features/masking/utils';
import { ParamControl } from '@/features/masking/components';
import { useUnstructuredFunctions } from './hooks';
import type { UnstructuredProfile, UnstructuredRule } from './types';
import styles from './unstructured-workspace.module.css';
import { AddressGroupBuilder } from '@/features/masking/address-group-builder';
import { indianConsistencyDemoRules, downloadIndianConsistencyDemo } from './indian-consistency-demo';

const empty = (): UnstructuredProfile => ({ name: '', description: '', rulesJson: '[]', status: 'DRAFT', versionNo: 1 });
const newRule = (): UnstructuredRule => ({ name: 'New rule', piiType: 'CUSTOM', pattern: '', function: 'REDACT', param1: '', param2: '', selector: '', enabled: true, valueGroup: 0 });

export function ProfileEditor({ profiles, loading, editable, active, onSaved, onPreview }: {
  profiles: UnstructuredProfile[]; loading: boolean; editable: boolean; active: boolean;
  onSaved: () => void; onPreview: (profile: UnstructuredProfile) => void;
}) {
  const { confirm, confirmElement } = useConfirm();
  const { can } = usePermissions();
  const catalog = useUnstructuredFunctions();
  const [draft, setDraft] = useState(empty);
  const [rules, setRules] = useState<UnstructuredRule[]>([]);
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [search, setSearch] = useState('');
  const [ruleIndex, setRuleIndex] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  useEffect(() => {
    if (!dirty) return;
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ''; };
    const leave = (event: MouseEvent) => {
      const anchor = (event.target as Element)?.closest?.('a[href]');
      if (!anchor || anchor.getAttribute('target') === '_blank' || event.ctrlKey || event.metaKey || event.shiftKey) return;
      const href = anchor.getAttribute('href');
      if (href && !href.startsWith('#') && !window.confirm('Leave File & Text Masking and discard unsaved profile edits?')) {
        event.preventDefault(); event.stopPropagation();
      }
    };
    window.addEventListener('beforeunload', warn); document.addEventListener('click', leave, true);
    return () => { window.removeEventListener('beforeunload', warn); document.removeEventListener('click', leave, true); };
  }, [dirty]);
  const open = async (profile?: UnstructuredProfile) => {
    if (saving || (dirty && !(await confirm({ title: 'Discard profile edits?', message: 'These edits have not been saved. Switch profiles?', okText: 'Discard edits', danger: true })))) return;
    try {
      const parsed = profile ? readRules(profile.rulesJson) : [];
      setDraft(profile ? { ...profile } : empty()); setRules(parsed); setDirty(false);
      setRuleIndex(null); setError(null); setNotice(null);
    } catch (failure) { setError(message(failure)); }
  };
  const edit = (patch: Partial<UnstructuredProfile>) => {
    if (!editable || saving) return;
    setDraft(current => ({ ...current, ...patch })); setDirty(true); setNotice(null); setError(null);
  };
  const changeRules = (next: UnstructuredRule[]) => {
    if (!editable || saving) return;
    setRules(next); setDirty(true); setNotice(null); setError(null);
  };
  const save = async () => {
    if (!editable || saving) return;
    if (!draft.name.trim() || !rules.length || rules.some(rule => !rule.name.trim() || !rule.pattern.trim())) {
      setError('Enter a profile name and at least one rule. Each rule needs a name and a regular expression.'); return;
    }
    if (profiles.some(p => p.id !== draft.id && p.name.trim().toLowerCase() === draft.name.trim().toLowerCase())) {
      setError('That profile name already exists. Open it explicitly or choose another name.'); return;
    }
    if (!catalog.data || rules.some(r => !catalog.data.functions.includes(r.function) ||
        (r.function === 'SCRIPT' && !catalog.data.scripts.some(s => s.name === r.param1)))) {
      setError('Choose supported masking functions and a job-ready script for each SCRIPT rule. Refresh the function catalog if needed.'); return;
    }
    if (draft.status === 'ACTIVE' && !(await confirm({ title: 'Save an active profile?', message: 'This version will be available for new file masking runs. Review the rules and test fictional samples before using real files.', okText: 'Save active version' }))) return;
    setSaving(true); setError(null); setNotice(null);
    try {
      const saved = await apiPost<UnstructuredProfile>('/api/unstructured/profiles', { ...draft, name: draft.name.trim(), rulesJson: JSON.stringify(rules) });
      setDraft(saved); setRules(readRules(saved.rulesJson)); setDirty(false);
      setNotice('Saved ' + saved.name + ' · version ' + saved.versionNo + '.'); onSaved();
    } catch (failure) { setError(message(failure)); }
    finally { setSaving(false); }
  };
  const selectedRule = ruleIndex === null ? undefined : rules[ruleIndex];
  const patchRule = (patch: Partial<UnstructuredRule>) => changeRules(rules.map((rule, index) => index === ruleIndex ? { ...rule, ...patch } : rule));
  const visible = profiles.filter(p => (p.name + ' ' + (p.description || '')).toLowerCase().includes(search.toLowerCase().trim()));
  return <div className={styles.libraryGrid}>
    {confirmElement}
    <Paper withBorder p="sm" className={styles.panel}>
      <Group justify="space-between"><Text fw={700}>Saved profiles</Text>{editable && <Button size="compact-xs" variant="light" disabled={saving} onClick={() => void open()}>New profile</Button>}</Group>
      <TextInput mt="sm" aria-label="Search profiles" placeholder="Search profiles" leftSection={<IconSearch size={14} />} value={search} onChange={e => setSearch(e.currentTarget.value)} />
      <div className={styles.list}>
        {loading && <Text size="sm">Loading profiles…</Text>}
        {visible.map(profile => <button type="button" key={profile.id} className={styles.item} aria-pressed={profile.id === draft.id} disabled={saving} onClick={() => void open(profile)}>
          <Text fw={700} size="sm">{profile.name}</Text><Group gap={6} mt={4}><Badge size="xs" color={profile.status === 'ACTIVE' ? 'green' : 'gray'}>{profile.status}</Badge><Text size="xs">v{profile.versionNo}</Text></Group>
        </button>)}
        {!loading && !visible.length && <Text size="sm" c="dimmed">No matching profiles.</Text>}
      </div>
    </Paper>
    <Paper withBorder p="sm" className={styles.panel}>
      <Group justify="space-between" mb="sm">
        <Group gap={6}><Text fw={700}>{draft.id ? 'Profile configuration' : 'New profile'}</Text><Badge color={dirty ? 'yellow' : 'gray'}>{dirty ? 'Unsaved edits' : 'Saved rules only for preview'}</Badge></Group>
        <Group gap={6}>{draft.id && <Button size="xs" variant="default" disabled={dirty || saving} onClick={() => onPreview(draft)}>Preview saved profile</Button>}
          {editable && <Button size="xs" loading={saving} disabled={!draft.name.trim() || !rules.length || rules.some(r => !r.name.trim() || !r.pattern.trim())} onClick={() => void save()}>Save profile version</Button>}</Group>
      </Group>
      {error && <Alert color="red" title="Profile needs attention" withCloseButton onClose={() => setError(null)} mb="sm">{error}</Alert>}
      {notice && <Alert color="green" withCloseButton onClose={() => setNotice(null)} mb="sm">{notice}</Alert>}
      <SimpleGrid cols={{ base: 1, sm: 2 }}>
        <TextInput label="Profile name" value={draft.name} disabled={!editable || saving} onChange={e => edit({ name: e.currentTarget.value })} />
        <Select label="Lifecycle" description="Only Active profiles can mask uploaded files." data={['DRAFT', 'ACTIVE', 'RETIRED']} value={draft.status} disabled={!editable || saving} onChange={value => value && edit({ status: value as UnstructuredProfile['status'] })} />
      </SimpleGrid>
      <TextInput label="Description" my="sm" value={draft.description || ''} disabled={!editable || saving} onChange={e => edit({ description: e.currentTarget.value })} />
      <Group justify="space-between" my="sm"><div><Text fw={700}>Detection & masking rules</Text><Text size="xs" c="dimmed">Applied in order. Open a rule to edit its pattern, scope and masking function.</Text></div>
        {editable && <Button size="xs" variant="light" leftSection={<IconPlus size={14} />} disabled={saving} onClick={() => { changeRules([...rules, newRule()]); setRuleIndex(rules.length); }}>Add rule</Button>}
      </Group>
      {editable && <AddressGroupBuilder allowCustom columns={rules.map(rule=>rule.selector).filter((selector):selector is string=>Boolean(selector)&&/^[A-Za-z_][A-Za-z0-9_$#]*$/.test(selector!))} disabled={saving} context="For structured CSV columns or simple JSON/XML sibling field names. Enter exact selectors and original matching field names. This is not for arbitrary free text. Apply, then save the profile version." onApply={({options,columns})=>{
        if(Object.keys(columns).some(column=>!/^[A-Za-z_][A-Za-z0-9_$#]*$/.test(column)))throw new Error('Use simple field names here; configure nested paths individually.');
        const replacement=Object.entries(columns).map(([column,part]):UnstructuredRule=>({name:`Address ${part}: ${column}`,selector:column,function:'ADDRESS_IN',param1:part,param2:options,piiType:'FULL_ADDRESS',pattern:'^[\\s\\S]*$',enabled:true,valueGroup:0}));
        changeRules([...rules.filter(rule=>!Object.hasOwn(columns,rule.selector||'')),...replacement]);
      }}/>}
      {!rules.length && <Text className={styles.empty}>Open a saved profile or add your first detection rule.</Text>}
      {editable && !draft.id && !rules.length && <Button size="xs" variant="light" disabled={saving} onClick={() => {
        setDraft({ ...empty(), name: 'Scenara Indian consistency demo', description: 'Fictional two-person fixture: Hindi/Latin names, linked PAN/GSTIN and Maharashtra address. No issuance or deliverability certification.' });
        changeRules(indianConsistencyDemoRules.map(rule => ({ ...rule })));
      }}>Use Indian consistency demo</Button>}
      {draft.name.startsWith('Scenara Indian consistency demo') && <Button size="xs" variant="subtle" onClick={downloadIndianConsistencyDemo}>Download fictional demo JSON</Button>}
      {editable && <Button size="xs" variant="subtle" disabled={saving} onClick={() => changeRules([...rules,
        { ...newRule(), name: 'Indian PAN', piiType: 'IN_PAN', pattern: '\\b[A-Z]{3}[PCHABGJLFT][A-Z][0-9]{4}[A-Z]\\b', function: 'NATIONAL_ID', param1: 'IN_PAN' },
        { ...newRule(), name: 'Labelled Aadhaar', piiType: 'AADHAAR', pattern: '(?:aadhaar|aadhar)\\s*[:=]\\s*([2-9][0-9]{3}[ -]?[0-9]{4}[ -]?[0-9]{4})', valueGroup: 1, function: 'NATIONAL_ID', param1: 'IN_AADHAAR', param2: 'PRESERVE_FORMAT' },
        { ...newRule(), name: 'Indian IFSC', piiType: 'IN_IFSC', pattern: '\\b[A-Z]{4}0[A-Z0-9]{6}\\b', function: 'NATIONAL_ID', param1: 'IN_IFSC' }
      ])}>Add Indian identifier rules to draft</Button>}
      {rules.map((rule, index) => <div key={index} className={styles.rule}>
        <Switch aria-label={'Enable rule ' + (index + 1) + ': ' + rule.name} checked={rule.enabled} disabled={!editable || saving} onChange={e => { const enabled = e.currentTarget.checked; changeRules(rules.map((r, i) => i === index ? { ...r, enabled } : r)); }} />
        <div className={styles.ruleSummary}><Text size="sm" fw={600}>{index + 1}. {rule.name}</Text><Text size="xs" c="dimmed">{rule.piiType} → {rule.function} · {rule.selector || 'All content'}</Text></div>
        <Button size="compact-xs" variant="subtle" leftSection={<IconEdit size={14} />} disabled={saving} aria-label={'Configure rule ' + (index + 1) + ': ' + rule.name} onClick={() => setRuleIndex(index)}>{editable ? 'Configure' : 'View'}</Button>
        {editable && <ActionIcon variant="subtle" color="red" aria-label={'Remove rule ' + (index + 1) + ': ' + rule.name} disabled={saving} onClick={async () => {
          if (await confirm({ title: 'Remove this rule?', message: 'Remove "' + rule.name + '" from the draft? Save the profile to persist this change.', okText: 'Remove rule', danger: true })) changeRules(rules.filter((_, i) => i !== index));
        }}><IconTrash size={15} /></ActionIcon>}
      </div>)}
      {dirty && <Text size="xs" c="dimmed" mt="sm">Save this version before previewing it. Switching workspace tabs keeps your draft.</Text>}
    </Paper>
    <Drawer opened={active && !!selectedRule} onClose={() => setRuleIndex(null)} position="right" size="lg" title={editable ? 'Configure detection & masking rule' : 'View rule'} zIndex={300}>
      {selectedRule && <Stack gap="sm">
        <Text size="sm" c="dimmed">Changes stay in the profile draft until you save the profile version.</Text>
        <TextInput label="Rule name" value={selectedRule.name} disabled={!editable || saving} onChange={e => patchRule({ name: e.currentTarget.value })} />
        <TextInput label="PII type" description="Category used in findings, for example EMAIL or CUSTOM." value={selectedRule.piiType} disabled={!editable || saving} onChange={e => patchRule({ piiType: e.currentTarget.value })} />
        <Textarea label="Detection regular expression" description="Java regular expression; validated by the backend when saved." autosize minRows={2} maxRows={6} maxLength={1000} spellCheck={false} value={selectedRule.pattern} disabled={!editable || saving} onChange={e => patchRule({ pattern: e.currentTarget.value })} />
        <QueryErrorBanner title="Function catalog could not load" errors={[catalog.error]} onRetry={() => catalog.refetch()} />
        <Select label="Masking function" placeholder="Search a masking function" searchable nothingFoundMessage="No matching function" data={catalog.data?.functions || []} value={selectedRule.function} disabled={!editable || saving || !catalog.data} onChange={value => value && patchRule({ function: value, param1: '', param2: '' })} />
        <Text size="xs" c="dimmed">CSV columns, scalar fields in the same JSON object, and unique XML sibling elements provide original address context. Choose a full-address column or ordered split columns; no ID is required. Existing KEY-based profiles remain supported. Nested objects and repeated XML elements are not guessed. For free text, capture the identity in the same regex match, e.g. (?&lt;addressid&gt;...), and select only the address capture to mask. Text preview needs that explicit capture; it does not parse a structured file.</Text>
        {['ADDRESS_IN', 'ADDRESS_US', 'NATIONAL_ID', 'FIRST_NAME', 'MIDDLE_NAME', 'LAST_NAME', 'FULL_NAME', 'PHONE', 'COMPANY'].includes(selectedRule.function) && <fieldset disabled={!editable || saving} style={{ border: 0, padding: 0 }}><Stack gap="xs">{([1, 2] as const).map(index => <ParamControl key={index} functionName={selectedRule.function} index={index} value={index === 1 ? selectedRule.param1 : selectedRule.param2} columns={[]} onChange={value => patchRule(index === 1 ? { param1: value } : { param2: value })} />)}</Stack></fieldset>}
        {selectedRule.function === 'SCRIPT' ? <>
          <Select label="Job-ready custom script" searchable clearable placeholder="Search saved scripts" nothingFoundMessage="No job-ready scripts found" data={(catalog.data?.scripts || []).map(s => ({ value: s.name, label: s.name + (s.description ? ' — ' + s.description : '') }))} value={selectedRule.param1 || null} disabled={!editable || saving} onChange={value => patchRule({ param1: value || '' })} />
          <TextInput label="Script parameter (optional)" value={selectedRule.param2} disabled={!editable || saving} onChange={e => patchRule({ param2: e.currentTarget.value })} />
          <Text size="xs" c="dimmed">The script receives the matched value and parameter, not a database row. Nil removes the matched text. Save scripts as Job-ready (GLOBAL) before selecting them here.</Text>
          <Group gap={6}>{can('policy.manage') && can('policy.read') && <Button component="a" href="/masking?tab=scripts" target="_blank" rel="noopener noreferrer" size="xs" variant="light">Build or edit custom script ↗</Button>}<Button size="xs" variant="default" onClick={() => catalog.refetch()}>Refresh scripts</Button></Group>
        </> : !['ADDRESS_IN', 'ADDRESS_US', 'NATIONAL_ID', 'FIRST_NAME', 'MIDDLE_NAME', 'LAST_NAME', 'FULL_NAME', 'PHONE', 'COMPANY'].includes(selectedRule.function) && <SimpleGrid cols={{ base: 1, sm: 2 }}>{(maskParamMeta[selectedRule.function] || ['Parameter 1 (optional)', 'Parameter 2 (optional)']).map((label, index) => label && <TextInput key={index} label={label} value={index === 0 ? selectedRule.param1 : selectedRule.param2} disabled={!editable || saving} onChange={e => patchRule(index === 0 ? { param1: e.currentTarget.value } : { param2: e.currentTarget.value })} />)}</SimpleGrid>}
        {selectedRule.function !== 'SCRIPT' && can('policy.manage') && can('policy.read') && <Button size="xs" variant="subtle" onClick={() => patchRule({ function: 'SCRIPT', param1: '', param2: '' })}>Use or build a custom function</Button>}
        {['PASSTHROUGH', 'SEQUENCE', 'NULLIFY'].includes(selectedRule.function) && <Alert color="yellow">{selectedRule.function === 'PASSTHROUGH' ? 'Passthrough does not mask the matched value.' : selectedRule.function === 'SEQUENCE' ? 'The index restarts for each text value. Do not use it to guarantee unique identifiers across a file.' : 'Null output removes the matched text; it does not set the entire file field to database NULL.'}</Alert>}
        <TextInput label="Selector contains (optional)" description="Case-insensitive substring match against the column or path (CSV: header; Excel: Sheet.header). Start with = for an exact column, e.g. =Customers.ssn. Blank applies to all content." value={selectedRule.selector} disabled={!editable || saving} onChange={e => patchRule({ selector: e.currentTarget.value })} />
        <NumberInput label="Capture group to mask" description="0 masks the entire regex match; 1 or higher masks only that capture group." min={0} allowDecimal={false} value={selectedRule.valueGroup ?? 0} disabled={!editable || saving} onChange={value => patchRule({ valueGroup: Number(value) || 0 })} />
        <Button variant="default" onClick={() => setRuleIndex(null)}>Done editing rule</Button>
      </Stack>}
    </Drawer>
  </div>;
}
function readRules(raw: string): UnstructuredRule[] {
  const parsed: unknown = JSON.parse(raw);
  if (!Array.isArray(parsed) || parsed.some(r => !r || typeof r !== 'object' || Array.isArray(r) || typeof r.pattern !== 'string' || typeof r.function !== 'string')) {
    throw new Error('The saved profile contains invalid rules. It has not been opened or overwritten.');
  }
  return parsed.map(r => ({ ...newRule(), ...r }));
}
function message(error: unknown) { return error instanceof Error ? error.message : 'Profile request failed.'; }
