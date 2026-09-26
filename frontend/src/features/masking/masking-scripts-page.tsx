'use client';

import { useEffect, useRef, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Checkbox, Group, Modal, NumberInput, Paper, SegmentedControl, Stack, Text, TextInput, Textarea, Title } from '@mantine/core';
import { IconCopy, IconPlayerPlay, IconPlus, IconSearch, IconTrash } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import { useConfirm } from '@/components/confirm';
import { usePermissions } from '@/lib/use-permissions';
import { QueryErrorBanner } from '@/components/query-error-banner';
import { keys } from '@/lib/keys';
import type { MaskPreview, MaskingScript } from '@/lib/types';
import { PreviewResult } from './components';
import { useMaskingScripts } from './hooks';
import type { ScriptDraft } from './types';
import { scriptSamples, technicalInputProps } from './utils';
import { LuaEditor } from './script-editor';
import styles from './masking-scripts.module.css';
import { useMaskingWorkspace } from './workspace-context';

const empty: ScriptDraft = { name: '', description: '', visibility: 'PRIVATE', luaSource: '' };
type ContextRow = { id: number; name: string; value: string; isNull: boolean; kind: 'row' | 'maskedRow' };
type Reference = { policyId: number; policyName: string; table: string; column: string };

export function MaskingScriptsPage({ embedded = false }: { embedded?: boolean }) {
  const workspace = useMaskingWorkspace();
  const active = !workspace || workspace.tab === 'scripts';
  const Container = embedded ? 'section' : 'main';
  const queryClient = useQueryClient();
  const { can } = usePermissions();
  const manage = can('policy.manage');
  const { confirm, confirmElement } = useConfirm();
  const scriptsQuery = useMaskingScripts();
  const [draft, setDraft] = useState<ScriptDraft>(empty);
  const [loaded, setLoaded] = useState<MaskingScript | null>(null);
  const [dirty, setDirty] = useState(false);
  const [search, setSearch] = useState('');
  const [library, setLibrary] = useState('saved');
  const [value, setValue] = useState('2025550123');
  const [isNull, setIsNull] = useState(false);
  const [param, setParam] = useState('');
  const [seed, setSeed] = useState('');
  const [rowIndex, setRowIndex] = useState<number | string>(1);
  const [rows, setRows] = useState<ContextRow[]>([]);
  const rowId = useRef(1);
  const [result, setResult] = useState<MaskPreview | null>(null);
  const [validated, setValidated] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [testing, setTesting] = useState(false);
  const [validating, setValidating] = useState(false);
  const [saving, setSaving] = useState(false);
  const [copyOpen, setCopyOpen] = useState(false);
  const [copyName, setCopyName] = useState('');
  const revision = useRef(0);
  const request = useRef<AbortController | null>(null);
  const saveLock = useRef(false);
  useEffect(() => () => { revision.current++; request.current?.abort(); }, []);
  useEffect(() => {
    if (!dirty) return;
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ''; };
    const leave = (event: MouseEvent) => {
      const anchor = (event.target as Element)?.closest?.('a[href]');
      if (!anchor || anchor.getAttribute('target') === '_blank' || event.ctrlKey || event.metaKey || event.shiftKey) return;
      const href = anchor.getAttribute('href');
      if (href && !href.startsWith('#') && !window.confirm('Leave Masking Scripts and discard unsaved changes?')) { event.preventDefault(); event.stopPropagation(); }
    };
    window.addEventListener('beforeunload', warn); document.addEventListener('click', leave, true);
    return () => { window.removeEventListener('beforeunload', warn); document.removeEventListener('click', leave, true); };
  }, [dirty]);
  const invalidate = () => {
    revision.current++; request.current?.abort(); request.current = null;
    setResult(null); setValidated(false); setTesting(false); setValidating(false); setError(null); setNotice(null);
  };
  const edit = (patch: Partial<ScriptDraft>) => {
    if (!manage || saveLock.current) return;
    invalidate(); setDirty(true); setDraft(current => ({ ...current, ...patch }));
  };
  const discard = () => !dirty ? Promise.resolve(true) : confirm({ title: 'Discard unsaved changes?', message: 'Your current script edits have not been saved.', okText: 'Discard changes', danger: true });
  const open = async (script?: MaskingScript, sample?: typeof scriptSamples[number]) => {
    if (saveLock.current || !(await discard())) return;
    invalidate(); setLoaded(script || null);
    setDraft(script ? { name: script.name, description: script.description || '', visibility: script.visibility === 'PRIVATE' ? 'PRIVATE' : 'GLOBAL', luaSource: script.luaSource || '' }
      : sample ? { name: `${sample.name}-copy`, description: sample.description, visibility: 'PRIVATE', luaSource: sample.luaSource } : { ...empty });
    setDirty(!!sample); setRows([]); setParam(''); setSeed(''); setIsNull(false); setRowIndex(1); setValue('2025550123');
  };
  const references = useQuery<Reference[]>({ queryKey: ['masking-script-references', loaded?.name], enabled: !!loaded,
    queryFn: () => apiFetch(`/api/policies/script-references?name=${encodeURIComponent(loaded!.name)}`) });
  const contextInput = () => {
    const context: { row: Record<string, string | null>; maskedRow: Record<string, string | null> } = { row: Object.create(null), maskedRow: Object.create(null) };
    for (const item of rows) {
      const name = item.name.trim().toLowerCase();
      if (!name) throw new Error('Enter a column name for each context row, or remove the empty row.');
      if (Object.hasOwn(context[item.kind], name)) throw new Error(`Duplicate ${item.kind} column: ${name}`);
      context[item.kind][name] = item.isNull ? null : item.value;
    }
    if (!Number.isInteger(Number(rowIndex)) || Number(rowIndex) < 1) throw new Error('Row index must be a positive whole number.');
    return { ...context, luaSource: draft.luaSource, value: isNull ? null : value, param, seed, rowIndex: Number(rowIndex) };
  };
  const test = async (syntaxOnly = false) => {
    if (saving || (syntaxOnly ? !manage : !can('policy.read')) || (!manage && !loaded)) return;
    invalidate(); const current = revision.current; const controller = new AbortController(); request.current = controller;
    if (syntaxOnly) setValidating(true); else setTesting(true);
    try {
      const body = syntaxOnly ? { luaSource: draft.luaSource } : contextInput();
      const response = await apiFetch<MaskPreview>('/api/policies/scripts/' + (syntaxOnly ? 'validate' : manage ? 'draft-preview' : 'saved/preview'), {
        method: 'POST', signal: controller.signal, body: JSON.stringify(!manage ? { name: loaded?.name, input: body } : body)
      });
      if (current !== revision.current) return;
      if (syntaxOnly) { setValidated(true); setNotice('Syntax valid. The script was compiled, not executed or saved.'); }
      else { if (!Object.hasOwn(response, 'masked')) throw new Error('Preview returned no masked result. Update the backend and retry.'); setResult(response); }
    } catch (failure) { if (current === revision.current) setError(failure instanceof Error ? failure.message : 'Script check failed.'); }
    finally { if (current === revision.current) { setTesting(false); setValidating(false); request.current = null; } }
  };
  const save = async (copy = false) => {
    if (!manage || saveLock.current) return;
    const name = (copy ? copyName : draft.name).trim().toLowerCase();
    const createOnly = copy || !loaded;
    if (!name || !draft.luaSource.trim()) { setError('Name and Lua source are required.'); return; }
    if (createOnly && (scriptsQuery.data || []).some(script => script.name.toLowerCase() === name)) { setError('That name already exists. Choose a new name, or open the saved script to update it.'); return; }
    if (!createOnly && !(await confirm({ title: 'Update saved script?', message: `Update "${loaded!.name}"? Existing jobs and policies resolve this name. Future executions may use the changed code. Review the visible policy references below; they are not a complete dependency inventory.`, okText: 'Update script' }))) return;
    if (saveLock.current) return;
    saveLock.current = true; setSaving(true); invalidate();
    try {
      const saved = await apiPost<MaskingScript>('/api/policies/scripts/reviewed-save', { script: { ...draft, name }, createOnly, expectedUpdatedAt: createOnly ? null : loaded?.updatedAt });
      setLoaded(saved); setDraft({ name: saved.name, description: saved.description || '', visibility: saved.visibility === 'PRIVATE' ? 'PRIVATE' : 'GLOBAL', luaSource: saved.luaSource || draft.luaSource });
      setDirty(false); setCopyOpen(false); setNotice(`Saved ${saved.name}. No masking job was launched.`);
      void queryClient.invalidateQueries({ queryKey: keys.policies.scripts }); void queryClient.invalidateQueries({ queryKey: ['masking-script-references'] });
    } catch (failure) { setError(failure instanceof Error ? failure.message : 'Save failed.'); }
    finally { saveLock.current = false; setSaving(false); }
  };
  const remove = async () => {
    if (!manage || !loaded || saveLock.current) return;
    if (!(await confirm({ title: 'Delete saved script?', message: `Delete "${loaded.name}"? References may break. Unsaved editor changes will also be discarded.`, okText: 'Delete script', danger: true }))) return;
    saveLock.current = true; setSaving(true); invalidate();
    try { await apiFetch(`/api/policies/scripts/${loaded.id}`, { method: 'DELETE' }); setDraft({ ...empty }); setLoaded(null); setDirty(false); setNotice('Script deleted. Update any rules that referenced it.'); void queryClient.invalidateQueries({ queryKey: keys.policies.scripts }); }
    catch (failure) { setError(failure instanceof Error ? failure.message : 'Delete failed.'); }
    finally { saveLock.current = false; setSaving(false); }
  };
  const updateRow = (id: number, patch: Partial<ContextRow>) => { invalidate(); setRows(current => current.map(row => row.id === id ? { ...row, ...patch } : row)); };
  const query = search.toLowerCase().trim();
  return <Container className={`${embedded ? '' : 'forge-page'} ${styles.page}`}>
    {confirmElement}
    <header className={styles.toolbar}>
      <div><Title order={embedded ? 2 : 1} size={embedded ? 'h4' : 'h3'}>{embedded ? 'Custom scripts' : 'Masking Scripts'}</Title><Text size="xs" c="dimmed">Edit Lua · test fictional data · save explicitly</Text></div>
      <Group gap={6}>
        <Badge color={dirty ? 'yellow' : 'gray'}>{dirty ? 'Unsaved edits' : loaded ? 'Saved script' : 'New draft'}</Badge>
        {manage && <><Button size="xs" variant="default" leftSection={<IconPlus size={14} />} disabled={saving} onClick={() => void open()}>New</Button><Button size="xs" variant="default" disabled={saving || !draft.luaSource.trim()} loading={validating} onClick={() => void test(true)}>Validate</Button></>}
        <Button size="xs" leftSection={<IconPlayerPlay size={14} />} disabled={saving || !draft.luaSource.trim() || !can('policy.read')} loading={testing} onClick={() => void test()}>{manage ? 'Test draft' : 'Test saved'}</Button>
        {manage && <><Button size="xs" variant="light" disabled={saving || !draft.luaSource.trim()} leftSection={<IconCopy size={14} />} onClick={() => { setCopyName(`${draft.name || 'script'}-copy`); setCopyOpen(true); }}>Save as copy</Button><Button size="xs" loading={saving} disabled={!draft.name.trim() || !draft.luaSource.trim()} onClick={() => void save()}>{loaded ? 'Update saved' : 'Save new'}</Button></>}
      </Group>
    </header>
    <QueryErrorBanner errors={[scriptsQuery.error]} onRetry={() => scriptsQuery.refetch()} />
    {error && <Alert color="red" title="Script needs attention" withCloseButton onClose={() => setError(null)}>{error}</Alert>}
    {notice && <Alert color="green" withCloseButton onClose={() => setNotice(null)}>{notice}</Alert>}
    <div className={styles.workbench}>
      <Paper withBorder p="sm" className={styles.library}>
        <Group justify="space-between"><Text fw={700} size="sm">Script library</Text><Button variant="subtle" size="compact-xs" onClick={() => scriptsQuery.refetch()}>Refresh</Button></Group>
        <TextInput mt="sm" aria-label="Search scripts and templates" placeholder="Search scripts or templates" leftSection={<IconSearch size={14} />} value={search} onChange={e => setSearch(e.currentTarget.value)} />
        <SegmentedControl my="sm" fullWidth value={library} onChange={setLibrary} data={[{ value: 'saved', label: 'Saved' }, { value: 'templates', label: 'Templates' }]} />
        <div className={styles.libraryList}>
          {library === 'saved' ? <>
            {scriptsQuery.isLoading && <Text size="sm">Loading scripts…</Text>}
            {(scriptsQuery.data || []).filter(s => `${s.name} ${s.description || ''}`.toLowerCase().includes(query)).map(script => <button key={script.id} type="button" className={styles.libraryItem} aria-pressed={loaded?.id === script.id} disabled={saving} onClick={() => void open(script)}><Text fw={700} size="sm">{script.name}</Text><Text size="xs" c="dimmed">{script.description || 'No description'}</Text><Badge size="xs" mt={5}>{script.visibility}</Badge></button>)}
            {!scriptsQuery.isLoading && !(scriptsQuery.data || []).some(s => `${s.name} ${s.description || ''}`.toLowerCase().includes(query)) && <Text size="sm" c="dimmed">No matching saved scripts.</Text>}
          </> : scriptSamples.filter(s => `${s.name} ${s.description}`.toLowerCase().includes(query)).map(sample => <button type="button" key={sample.name} className={styles.libraryItem} disabled={!manage || saving} onClick={() => void open(undefined, sample)}><Text fw={700} size="sm">{sample.name}</Text><Text size="xs" c="dimmed">{sample.description}</Text></button>)}
        </div>
      </Paper>
      <Paper withBorder p="sm" className={styles.editorPanel}>
        <Group justify="space-between"><Text fw={700}>Lua editor</Text><Badge color={validated ? 'green' : 'gray'}>{validated ? 'Syntax checked' : 'Draft source'}</Badge></Group>
        <Group align="end" mt="sm"><TextInput label="Script name" value={draft.name} readOnly={!manage || !!loaded} disabled={saving} onChange={e => edit({ name: e.currentTarget.value })} description={loaded ? 'Stable name. Use Save as copy for a new name.' : 'Lowercase letters, digits, dots, hyphens and underscores.'} style={{ flex: 1, minWidth: 180 }} /><div><Text size="sm" fw={500}>Availability</Text><SegmentedControl aria-label="Script availability" value={draft.visibility} disabled={!manage || saving} onChange={v => edit({ visibility: v as ScriptDraft['visibility'] })} data={[{ value: 'PRIVATE', label: 'Private draft' }, { value: 'GLOBAL', label: 'Job-ready' }]} /></div></Group>
        <TextInput my="sm" label="Description" value={draft.description} readOnly={!manage} disabled={saving} onChange={e => edit({ description: e.currentTarget.value })} />
        <LuaEditor active={active} value={draft.luaSource} readOnly={!manage || saving} onChange={luaSource => edit({ luaSource })}
          actions={<Group gap={6}>
            {manage && <Button size="xs" variant="default" disabled={saving || !draft.luaSource.trim()} loading={validating} onClick={() => void test(true)}>Validate</Button>}
            {manage && <><Button size="xs" variant="light" disabled={saving || !draft.luaSource.trim()} onClick={() => { setCopyName(`${draft.name || 'script'}-copy`); setCopyOpen(true); }}>Save as copy</Button><Button size="xs" loading={saving} disabled={!draft.name.trim() || !draft.luaSource.trim()} onClick={() => void save()}>{loaded ? 'Update saved' : 'Save new'}</Button></>}
          </Group>}
          feedback={<>
            {manage && !draft.name.trim() && <Text size="sm" c="dimmed">To save a new script, choose Save as copy and enter a name, or enter Script name in the workbench.</Text>}
            {error && <Alert color="red" withCloseButton onClose={() => setError(null)}>{error}</Alert>}
            {notice && <Alert color="green" withCloseButton onClose={() => setNotice(null)}>{notice}</Alert>}
          </>} />
        <Group className={styles.editorActions} gap={6}>
          <Button size="xs" aria-label="Test from editor" loading={testing} disabled={saving || !draft.luaSource.trim() || !can('policy.read')} onClick={() => void test()}>{manage ? 'Test draft' : 'Test saved'}</Button>
          {manage && <><Button size="xs" aria-label="Save from editor" loading={saving} disabled={!draft.name.trim() || !draft.luaSource.trim()} onClick={() => void save()}>{loaded ? 'Update saved' : 'Save new'}</Button><Button size="xs" aria-label="Copy from editor" variant="light" disabled={saving || !draft.luaSource.trim()} onClick={() => { setCopyName(`${draft.name || 'script'}-copy`); setCopyOpen(true); }}>Save as copy</Button></>}
        </Group>
        <Text size="xs" c="dimmed" mt="xs">{'value · param · rowIndex · row["column"] · forge.masked("column") · forge.mask / hash / pick / fpe. Nil returns SQL NULL. Only fictional samples.'}</Text>
        {loaded && <details className={styles.references}><summary>Visible scalar policy references {references.data ? `(${references.data.length})` : ''}</summary>
          {references.isPending && <Text size="sm">Loading references…</Text>}{references.isError && <Text size="sm" c="red">References could not load; do not assume this script is unused.</Text>}
          {references.data?.map((ref, index) => <Text size="sm" key={`${ref.policyId}-${index}`}>{ref.policyName}: {ref.table}.{ref.column}</Text>)}
          <Text size="xs" c="dimmed">Visible scalar rules only. Structured rules, saved jobs and other consumers may also reference this name.</Text>
          {manage && <Button mt="sm" color="red" variant="subtle" size="xs" disabled={saving} onClick={() => void remove()}>Delete saved script</Button>}
        </details>}
      </Paper>
      <Paper withBorder p="sm" className={styles.testPanel}>
        <Group justify="space-between"><Text fw={700}>Test bench</Text><Badge size="xs">No save / no data load</Badge></Group>
        <Text size="xs" c="dimmed" mt="xs">{manage ? 'Test draft runs exactly the Lua in this editor, including unsaved edits.' : 'Test saved runs the server’s saved source.'} Syntax validation does not run code. Tests do not prove production correctness.</Text>
        <Checkbox mt="sm" label="Input is null" checked={isNull} onChange={e => { invalidate(); setIsNull(e.currentTarget.checked); }} />
        <Textarea mt="sm" label="Fictional test value" description="Blank means empty string." value={value} disabled={isNull} minRows={2} maxRows={5} autosize maxLength={10000} onChange={e => { invalidate(); setValue(e.currentTarget.value); }} {...technicalInputProps} />
        <Group mt="xs" gap="xs"><Button size="sm" aria-label="Test input sample" leftSection={<IconPlayerPlay size={15} />} loading={testing} disabled={saving || !draft.luaSource.trim() || !can('policy.read')} onClick={() => void test()}>{manage ? 'Test draft' : 'Test saved'}</Button><Text size="xs" c="dimmed">Uses this input and the context below.</Text></Group>
        <TextInput mt="sm" label="Script parameter (param)" value={param} maxLength={2000} onChange={e => { invalidate(); setParam(e.currentTarget.value); }} />
        <Group grow mt="sm"><TextInput label="Preview seed" value={seed} maxLength={200} onChange={e => { invalidate(); setSeed(e.currentTarget.value); }} /><NumberInput label="Row index" value={rowIndex} min={1} max={1000000} allowDecimal={false} onChange={v => { invalidate(); setRowIndex(v); }} /></Group>
        <Group mt="md" justify="space-between"><Text fw={700} size="sm">Row context</Text><Button size="compact-xs" variant="light" disabled={rows.length >= 30} onClick={() => { invalidate(); setRows(current => [...current, { id: rowId.current++, name: '', value: '', isNull: false, kind: 'row' }]); }}>Add column</Button></Group>
        <Text size="xs" c="dimmed">Original values supply row[]. Already-masked values supply forge.masked(). Names are normalized to lowercase.</Text>
        {rows.map(item => <Paper key={item.id} withBorder p="xs" mt="xs">
          <Group justify="space-between"><SegmentedControl size="xs" value={item.kind} onChange={kind => updateRow(item.id, { kind: kind as ContextRow['kind'] })} data={[{ value: 'row', label: 'Original' }, { value: 'maskedRow', label: 'Already masked' }]} /><ActionIcon aria-label={`Remove context ${item.id}`} variant="subtle" onClick={() => { invalidate(); setRows(current => current.filter(row => row.id !== item.id)); }}><IconTrash size={14} /></ActionIcon></Group>
          <TextInput label="Column name" maxLength={128} value={item.name} onChange={e => updateRow(item.id, { name: e.currentTarget.value })} /><TextInput label="Column value" maxLength={2000} value={item.value} disabled={item.isNull} onChange={e => updateRow(item.id, { value: e.currentTarget.value })} /><Checkbox mt={5} label="Column is null" checked={item.isNull} onChange={e => updateRow(item.id, { isNull: e.currentTarget.checked })} />
        </Paper>)}
        <section aria-live="polite" className={styles.result}>
          {testing ? <Text size="sm">Testing current source…</Text> : result ? <><Badge color={result.original === result.masked ? 'yellow' : 'green'}>{result.original === result.masked ? 'Unchanged' : 'Changed'}</Badge><PreviewResult original={result.original} masked={result.masked} /><Text size="xs" c="dimmed">{result.masked == null ? 'Null output' : `${result.masked.length} output characters`}. Any edit clears this result.</Text></> : <Text size="sm" c="dimmed">Use {manage ? 'Test draft' : 'Test saved'} in the toolbar to inspect output here.</Text>}
        </section>
      </Paper>
    </div>
    <Modal opened={active && copyOpen} onClose={() => !saving && setCopyOpen(false)} title="Save a separate copy" centered zIndex={350}><Stack><Text size="sm">The existing script and its references stay unchanged. This saves your current editor content under a new name.</Text>{error && <Alert color="red">{error}</Alert>}<TextInput label="New script name" value={copyName} disabled={saving} onChange={e => setCopyName(e.currentTarget.value)} /><Button loading={saving} disabled={!copyName.trim()} onClick={() => void save(true)}>Create copy</Button></Stack></Modal>
  </Container>;
}
