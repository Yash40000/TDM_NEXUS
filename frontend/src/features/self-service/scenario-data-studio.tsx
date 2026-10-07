'use client';

import { useRef, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Code, FileButton, Group, Modal, NumberInput, Paper,
  ScrollArea, SegmentedControl, Select, MultiSelect, SimpleGrid, Stack, Text, Textarea, TextInput, Title } from '@mantine/core';
import { IconArrowRight, IconCheck, IconDownload, IconFileImport, IconFolder, IconPlus, IconSparkles, IconTrash } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import styles from './scenario-data-studio.module.css';
import { ScenarioDataDiscovery, type DiscoveryChoice } from './scenario-data-discovery';

type Field = { path: string; type: string; generator: string; param1: string; param2: string; reference: string; unique: boolean };
type Check = { left: string; operator: string; rightField: string; value: string | number | boolean | null };
type Plan = { name: string; scenario: string; count: number; asOfDate: string; fields: Field[]; checks: Check[]; questions: string[]; assumptions: string[]; discovery?: { enabled: boolean; tables?: unknown[]; fingerprint?: string }; contract?: Record<string, unknown>; setup?: { flowId: string; version: number; inputName: string } };
type Spec = { id: string; name: string; fingerprint: string; engineVersion: string; plan: Plan; createdAt: string };
type Model = { providerId: string; model: string; label: string; mode: string; available: boolean; reason: string };
type GeneratorEntry = { name: string; category: string; description: string; param1: string; param2: string; example: string; types: string[]; available: boolean; reason: string; kind?: 'GENERATOR' | 'PRESET' | 'ALIAS' | 'SCENARIO_CONTROL' };
type Output = { runId: string; count: number; seed: string; sha256: string; data: Record<string, unknown>[]; note: string; replayed: boolean };
const BASE = '/api/self-service/data-specs';
const blankField = (): Field => ({ path: '', type: 'string', generator: 'UUID', param1: '', param2: '', reference: '', unique: true });

export function ScenarioDataStudio({ initialCase, onSpecificationSaved }: { initialCase?: { name: string; scenario: string; count: number }; onSpecificationSaved?: (id: string) => void } = {}) {
  const { can } = usePermissions();
  const client = useQueryClient();
  const catalog = useQuery({ queryKey: ['scenario-generator-catalog'], queryFn: () => apiFetch<{ generatorDetails: GeneratorEntry[] }>(`${BASE}/catalog`) });
  const generatorEntries = catalog.data?.generatorDetails || [];
  const models = useQuery({ queryKey: ['scenario-data-models'], queryFn: () => apiFetch<{ models: Model[] }>(`${BASE}/models`), enabled: can('assistant.use') });
  const saved = useQuery({ queryKey: ['scenario-data-specs'], queryFn: () => apiFetch<Spec[]>(BASE) });
  const [name, setName] = useState(initialCase?.name || '');
  const [scenario, setScenario] = useState(initialCase?.scenario || '');
  const [count, setCount] = useState<number | string>(initialCase?.count || 50);
  const [modelKey, setModelKey] = useState<string | null>(null);
  const [consent, setConsent] = useState(false);
  const [safeInput, setSafeInput] = useState(false);
  const [plan, setPlan] = useState<Plan | null>(null);
  const [spec, setSpec] = useState<Spec | null>(null);
  const [reviewed, setReviewed] = useState(false);
  const [preview, setPreview] = useState<Record<string, unknown>[] | null>(null);
  const [result, setResult] = useState<Output | null>(null);
  const [mode, setMode] = useState('FRESH');
  const [seed, setSeed] = useState('regression-1');
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [library, setLibrary] = useState(false);
  const [search, setSearch] = useState('');
  const [editing, setEditing] = useState<{ index: number; field: Field } | null>(null);
  const selectedGenerator = generatorEntries.find(g => g.name === editing?.field.generator);
  const [discovery, setDiscovery] = useState<DiscoveryChoice>({ enabled: false, sources: [] });
  const [metadata, setMetadata] = useState<unknown>(null);
  const [contractFile, setContractFile] = useState<Record<string, unknown> | null>(null);
  const [outputContract, setOutputContract] = useState<Record<string, unknown> | undefined>();
  const [operation, setOperation] = useState<string | null>(null);
  const [cases, setCases] = useState<{ name: string; scenario: string; count: number }[]>([]);
  const [casesNeedReview, setCasesNeedReview] = useState(false);
  const [batchIds, setBatchIds] = useState<string[]>([]);
  const [batchOutput, setBatchOutput] = useState<unknown>(null);
  const batchRequests = useRef<unknown>(null);
  const [setupEnabled, setSetupEnabled] = useState(false);
  const [setupRun, setSetupRun] = useState<{ id: string; status: string; message?: string; outputAvailable?: boolean } | null>(null);
  const setupFlows = useQuery({ queryKey: ['scenario-setup-flows'], queryFn: () => apiFetch<{ id: string; name: string; version: number; recordInputs: string[] }[]>(`${BASE}/setup-flows`), enabled: setupEnabled && can('datascope.read') });
  const setupStatus = useQuery({ queryKey: ['scenario-setup-status', spec?.id, result?.runId], queryFn: () => apiFetch<NonNullable<typeof setupRun>>(`${BASE}/${spec?.id}/runs/${result?.runId}/setup`), enabled: !!setupRun && !!spec && !!result,
    refetchInterval: q => ['PENDING_APPROVAL', 'APPROVED', 'RUNNING'].includes(q.state.data?.status || setupRun?.status || '') ? 2000 : false });
  const currentSetup = setupStatus.data || setupRun;
  const request = useRef<{ key: string; signature: string } | null>(null);
  const model = models.data?.models.find(m => `${m.providerId}:${m.model}` === modelKey);
  const hosted = model?.mode.startsWith('HOSTED');
  const canRun = can('provision.run');
  const changed = (next: Plan | null) => { setPlan(next); setSpec(null); setReviewed(false); setPreview(null); setResult(null); setSetupRun(null); request.current = null; };
  const resetInput = () => { changed(null); setConsent(false); setSafeInput(false); };
  async function work(label: string, action: () => Promise<void>) {
    setBusy(label); setError('');
    try { await action(); } catch (e) { setError(e instanceof Error ? e.message : 'The request failed.'); } finally { setBusy(null); }
  }
  function useSpec(value: Spec) {
    setPlan(value.plan); setSpec(value); setName(value.name); setScenario(value.plan.scenario); setCount(value.plan.count);
    setReviewed(true); setPreview(null); setResult(null); setError(''); setLibrary(false); request.current = null;
    setSetupEnabled(!!value.plan.setup); setSetupRun(null);
    setOutputContract(value.plan.contract);
  }
  function download() {
    if (!result) return;
    const url = URL.createObjectURL(new Blob([JSON.stringify(result.data, null, 2)], { type: 'application/json' }));
    const anchor = document.createElement('a'); anchor.href = url; anchor.download = `test-data-${result.runId}.json`; anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  const stage = result ? 3 : spec ? 2 : plan ? 1 : 0;
  return <Stack gap="md" className={styles.studio}>
    <Group justify="space-between">
      <div><Title order={2} size="h3">Data from test cases</Title><Text size="sm" c="dimmed">Synthetic JSON, with no database or architecture required.</Text></div>
      <Group gap="xs"><Badge variant="light">JSON only</Badge><Button variant="default" leftSection={<IconFolder size={16} />} onClick={() => setLibrary(true)}>Saved specifications</Button></Group>
    </Group>
    <nav className={styles.steps} aria-label="Data workflow">{['Describe', 'Review rules', 'Save & generate', 'Deliver'].map((label, i) => <div key={label} data-active={i <= stage}><span>{i < stage ? <IconCheck size={13} /> : i + 1}</span>{label}</div>)}</nav>
    {spec && onSpecificationSaved && <Button onClick={() => onSpecificationSaved(spec.id)}>Link this saved specification to the test case</Button>}
    {error && <Alert color="red" title="Request needs attention" withCloseButton onClose={() => setError('')}>{error}</Alert>}
    {(catalog.error || (catalog.isSuccess && !generatorEntries.length)) && <Alert color="orange" title="Generator catalog unavailable">The backend needs the shared-generator update, or the catalog request failed. Existing plans can still be viewed. <Button variant="subtle" onClick={() => catalog.refetch()}>Retry catalog</Button></Alert>}
    {saved.error && <Alert color="red">Saved specifications could not be loaded. <Button variant="subtle" onClick={() => saved.refetch()}>Retry</Button></Alert>}
    <fieldset disabled={busy !== null} className={styles.fieldset}>
      <div className={styles.layout}>
        <Paper withBorder p="md" radius="md" className={styles.requirements}>
          <Stack gap="sm">
            <Text fw={700}>1. Describe one test case</Text>
            <TextInput label="Data specification name" value={name} maxLength={160} onChange={e => { setName(e.currentTarget.value); resetInput(); }} placeholder="Payment exceeds available balance" />
            <Textarea label="Test case and data requirements" minRows={7} autosize maxRows={12} value={scenario} maxLength={8000}
              onChange={e => { setScenario(e.currentTarget.value); resetInput(); }} placeholder="Describe the fields, business conditions and expected result. Include the API field names if known." />
            <Group justify="space-between">
              <FileButton accept=".txt,.md,text/plain,text/markdown" onChange={file => { if (file) void work('import', async () => { if (file.size > 32000) throw new Error('Import a text or Markdown test case smaller than 32 KB.'); const text = await file.text(); if (text.length > 8000) throw new Error('One test case may contain up to 8,000 characters.'); setScenario(text); resetInput(); }); }}>{props => <Button {...props} variant="subtle" size="xs" leftSection={<IconFileImport size={15} />}>Import TXT / MD</Button>}</FileButton>
              <Button variant="subtle" size="xs" onClick={() => { const demo = examplePlan(); setName(demo.name); setScenario(demo.scenario); setCount(demo.count); setOutputContract(undefined); setSetupEnabled(false); changed(demo); }}>Try banking example</Button>
            </Group>
            <NumberInput label="Records per test case" value={count} min={1} max={1000} allowDecimal={false} onChange={v => { setCount(v); resetInput(); }} />
            <ScenarioDataDiscovery value={discovery} allowed={can('datasource.read')} onChange={v => { setDiscovery(v); setMetadata(null); resetInput(); }} />
            {discovery.enabled && <Button variant="default" size="xs" onClick={() => void work('discover', async () => { setMetadata(await apiPost(`${BASE}/discover`, discovery)); })}>Inspect selected metadata</Button>}
            {metadata !== null && <details><summary>Discovered metadata (no business rows)</summary><ScrollArea h={180}><Code block>{JSON.stringify(metadata, null, 2)}</Code></ScrollArea></details>}
            <FileButton accept=".json,application/json" onChange={file => { if (file) void work('contract-file', async () => { if (file.size > 100000) throw new Error('Contract file must be at most 100 KB.'); setContractFile(JSON.parse(await file.text())); setOperation(null); }); }}>{props => <Button {...props} size="xs" variant="default">Import JSON Schema / OpenAPI</Button>}</FileButton>
            {contractFile && <>
              {!!contractFile.openapi && <Select searchable label="OpenAPI request operation" value={operation} onChange={setOperation} data={Object.entries((contractFile.paths || {}) as Record<string, Record<string, unknown>>).flatMap(([path, methods]) => Object.keys(methods).filter(m => ['post', 'put', 'patch'].includes(m)).map(m => ({ value: `${m} ${path}`, label: `${m.toUpperCase()} ${path}` })))} />}
              <Button size="xs" disabled={!!contractFile.openapi && !operation} onClick={() => void work('contract', async () => { const value = await apiPost<Plan>(`${BASE}/import-contract`, { document: contractFile, name: name || 'Imported payload contract', scenario: scenario || 'Generate synthetic payloads matching the imported contract.', count: Number(count), method: operation?.split(' ')[0], operationPath: operation?.substring(operation.indexOf(' ') + 1) }); setName(value.name); setScenario(value.scenario); setOutputContract(value.contract); changed(value); setContractFile(null); })}>Build rules from contract</Button>
            </>}
            {outputContract && <Group gap="xs"><Text size="xs">Output contract attached</Text><Button size="compact-xs" variant="subtle" onClick={() => { setOutputContract(undefined); const next = plan ? { ...plan } : null; if (next) delete next.contract; changed(next); }}>Remove contract</Button></Group>}
            <Select searchable label="Planning model" placeholder="Search configured models" value={modelKey}
              data={(models.data?.models || []).map(m => ({ value: `${m.providerId}:${m.model}`, label: `${m.label} · ${m.model}`, disabled: !m.available }))}
              onChange={v => { setModelKey(v); setConsent(false); }} disabled={!can('assistant.use') || models.isLoading} />
            {models.error && <Text size="xs" c="red">Model catalog unavailable. Check model permissions and configuration, or use manual rules.</Text>}
            {!models.isLoading && !models.data?.models.some(m => m.available) && <Text size="xs" c="dimmed">No configured model is available. You can still use the example or define rules manually; no AI fallback is used.</Text>}
            <Checkbox label="This input contains synthetic requirements only, not credentials or real personal data" checked={safeInput} onChange={e => setSafeInput(e.currentTarget.checked)} />
            {hosted && <Checkbox label="Allow this requirement to be sent to the selected hosted model" checked={consent} onChange={e => setConsent(e.currentTarget.checked)} />}
            <Button leftSection={<IconSparkles size={16} />} loading={busy === 'analyze'} disabled={!canRun || !model?.available || !name.trim() || !scenario.trim() || !safeInput || (!!hosted && !consent)}
              onClick={() => void work('analyze', async () => { const value = await apiPost<Plan>(`${BASE}/analyze`, { name, scenario, count: Number(count), providerId: model?.providerId, model: model?.model, hostedConsent: consent, syntheticOnlyConfirmed: safeInput, discovery, contract: outputContract }); changed(value); })}>Propose data plan</Button>
            <Button variant="light" disabled={!canRun || !model?.available || !safeInput || !scenario.trim() || (!!hosted && !consent)} onClick={() => void work('decompose', async () => { const response = await apiPost<{ cases: typeof cases; needsReview: boolean }>(`${BASE}/decompose`, { name, scenario, count: Number(count), providerId: model?.providerId, model: model?.model, hostedConsent: consent, syntheticOnlyConfirmed: safeInput }); setCases(response.cases); setCasesNeedReview(response.needsReview); })}>Break requirement into test cases</Button>
            {!!cases.length && casesNeedReview && <Alert color="yellow">The model found missing details. Answer the questions in each proposed case before planning data.</Alert>}
            {!!cases.length && <Stack gap={4}><Text size="xs" c="dimmed">Proposed cases: open each, review requirements, then plan and save it. These are not exhaustive coverage or approval.</Text>{cases.map((c, i) => <Button variant="subtle" size="xs" key={i} onClick={() => { setName(c.name); setScenario(c.scenario); setCount(c.count); resetInput(); }}>{i + 1}. {c.name}</Button>)}</Stack>}
            <Button variant="subtle" disabled={!canRun || !name.trim() || !scenario.trim()} onClick={() => changed({ name, scenario, count: Number(count), asOfDate: new Date().toISOString().slice(0, 10), fields: [], checks: [], questions: [], assumptions: ['Manually defined synthetic payload. Application prerequisites are not created.'], ...(outputContract ? { contract: outputContract } : {}) })}>Define rules without AI</Button>
          </Stack>
        </Paper>
        <Paper withBorder p="md" radius="md" className={styles.review}>
          {!plan ? <div className={styles.empty}><IconSparkles size={32} /><Title order={3}>Start with the test, not a diagram</Title><Text c="dimmed" maw={500}>Review inferred fields and conditions before generating. Requests for existing records or application setup need a separate governed workflow.</Text><Text size="sm" c="dimmed">One test case · up to 20 fields · up to 1,000 JSON objects</Text></div> : <Stack gap="md">
            <Group justify="space-between"><Text fw={700}>2. Review the data specification</Text><Badge color={spec ? 'green' : 'blue'}>{spec ? 'Saved · immutable' : 'Draft'}</Badge></Group>
            {!!plan.questions.length && <Alert color="yellow" title="Clarification needed"><Stack gap="xs">{plan.questions.map((q, i) => <Text key={i} size="sm">{q}</Text>)}<Text size="xs">Add your answers to the requirement and propose a new plan. Generation is blocked until these questions are resolved.</Text></Stack></Alert>}
            {!!plan.assumptions.length && <details open><summary>Assumptions to review ({plan.assumptions.length})</summary><Stack gap={4} mt="xs">{plan.assumptions.map((a, i) => <Text size="sm" c="dimmed" key={i}>{a}</Text>)}</Stack></details>}
            <Group justify="space-between"><Text size="sm" c="dimmed">{plan.count} records · date anchor {plan.asOfDate} UTC</Text><Button size="xs" variant="light" leftSection={<IconPlus size={14} />} disabled={!canRun || plan.fields.length >= 20} onClick={() => setEditing({ index: -1, field: blankField() })}>Add field</Button></Group>
            {plan.discovery?.enabled && <Text size="xs" c="blue">Based on opted-in metadata from {plan.discovery.tables?.length || 0} tables. No architecture was automatically saved or published.</Text>}
            {plan.contract && <Badge variant="light">Imported contract enforced on every record</Badge>}
            <div className={styles.fields}>{plan.fields.map((f, i) => <button key={`${i}-${f.path}`} className={styles.field} onClick={() => setEditing({ index: i, field: { ...f } })} disabled={!canRun}><div><Text component="span" fw={600}>{f.path}</Text><Text size="xs" c="dimmed">{f.type}{f.unique ? ' · unique within run' : ''}</Text></div><div><Badge size="sm" variant="light">{f.generator}</Badge><Text size="xs" c="dimmed">{[f.reference, f.param1, f.param2].filter(Boolean).join(' · ') || 'Seeded synthetic value'}</Text></div><IconArrowRight size={15} /></button>)}</div>
            <Text size="xs" c="dimmed">Click a field to change its rule. Dotted paths create nested JSON objects. Reference rules keep values linked within each record.</Text>
            <AssertionEditor plan={plan} onChange={changed} disabled={!canRun} />
            <Checkbox label="Optional application setup through a published API flow" checked={setupEnabled} disabled={!canRun || !can('datascope.read')} onChange={e => { const enabled = e.currentTarget.checked; setSetupEnabled(enabled); if (!enabled && plan.setup) { const next = { ...plan }; delete next.setup; changed(next); } }} />
            {setupEnabled && <Stack gap="xs">
              <Text size="xs" c="dimmed">The selected flow receives the generated array in one declared input. Saving or generating JSON never launches setup. Existing flow approvals and endpoint permissions still apply.</Text>
              {setupFlows.error && <Text c="red" size="sm">Could not load authorized setup flows. Saving without a setup flow is still available.</Text>}
              <Select label="Published setup flow" searchable value={plan.setup?.flowId || null} data={(setupFlows.data || []).map(f => ({ value: f.id, label: `${f.name} · v${f.version}` }))} onChange={id => { const f = setupFlows.data?.find(f => f.id === id); if (f) changed({ ...plan, setup: { flowId: f.id, version: f.version, inputName: f.recordInputs[0] } }); }} />
              {plan.setup && <Select label="Generated-records input" searchable data={setupFlows.data?.find(f => f.id === plan.setup?.flowId)?.recordInputs || [plan.setup.inputName]} value={plan.setup.inputName} onChange={v => { if (v) changed({ ...plan, setup: { ...plan.setup!, inputName: v } }); }} />}
              {!plan.setup && <Text size="sm" c="dimmed" role="status">No API setup flow selected. Save and generate JSON without one; application setup will not be included.</Text>}
              {setupFlows.isSuccess && !setupFlows.data?.length && <Text size="xs">To add application setup later, publish an API flow with a declared array input (for example records) in API Flow Studio.</Text>}
            </Stack>}
            <Group><Button variant="default" disabled={!canRun || !!plan.questions.length || !plan.fields.length} loading={busy === 'preview'} onClick={() => void work('preview', async () => { const response = await apiPost<{ data: Record<string, unknown>[] }>(`${BASE}/preview`, plan); setPreview(response.data); })}>Preview 5 records</Button><Text size="xs" c="dimmed">Every generated record is checked; invalid output is withheld.</Text></Group>
            {preview && <ScrollArea h={220}><Code block>{JSON.stringify(preview, null, 2)}</Code></ScrollArea>}
            {!spec ? <><Checkbox checked={reviewed} onChange={e => setReviewed(e.currentTarget.checked)} label="I reviewed the fields, assumptions and checks. This is a JSON payload, not application setup." /><Button disabled={!canRun || !reviewed || !!plan.questions.length || !plan.fields.length} loading={busy === 'save'} onClick={() => void work('save', async () => { const stored = await apiPost<Spec>(BASE, { plan, reviewed }); setPlan(stored.plan); setSpec(stored); setSetupEnabled(!!stored.plan.setup); await client.invalidateQueries({ queryKey: ['scenario-data-specs'] }); })}>Save reviewed specification</Button></> : <>
              <Text fw={700}>3. Generate from the saved specification</Text>
              {!plan.setup && <Text size="sm" c="dimmed">Saved for JSON generation only. No API setup flow is attached.</Text>}
              <SegmentedControl value={mode} onChange={v => { setMode(v); request.current = null; setResult(null); }} data={[{ value: 'FRESH', label: 'Fresh seed' }, { value: 'REPEATABLE', label: 'Repeatable' }]} />
              {mode === 'REPEATABLE' && <TextInput label="Repeatable seed" maxLength={128} value={seed} onChange={e => { setSeed(e.currentTarget.value); request.current = null; setResult(null); }} />}
              <Text size="xs" c="dimmed">Fresh seeds vary random values; constants and sequences may repeat. No collision check against external databases. Relative dates remain anchored to {plan.asOfDate}.</Text>
              <Group><Button disabled={!canRun || (mode === 'REPEATABLE' && !seed.trim())} loading={busy === 'run'} onClick={() => void work('run', async () => {
                setResult(null); setSetupRun(null);
                const signature = `${spec.id}:${mode}:${seed}`;
                if (!request.current || request.current.signature !== signature) request.current = { signature, key: crypto.randomUUID() };
                const output = await apiPost<Output>(`${BASE}/${spec.id}/runs`, { requestKey: request.current.key, mode, seed: mode === 'REPEATABLE' ? seed : null });
                setResult(output); request.current = null;
              })}>{result ? 'Generate another run' : 'Generate JSON'}</Button>{result && <Button variant="light" leftSection={<IconDownload size={16} />} onClick={download}>Download JSON</Button>}</Group>
              {result && <><Alert color="green" title={`${result.count} records generated · validation passed`}>{result.note}</Alert><ScrollArea h={240}><Code block>{JSON.stringify(result.data.slice(0, 5), null, 2)}</Code></ScrollArea><Text size="xs" c="dimmed">Preview shows up to 5 records. Download contains all {result.count}. Run {result.runId}</Text></>}
              {result && plan.setup && <Paper withBorder p="sm"><Stack gap="xs"><Text fw={600}>Application setup — separate from JSON generation</Text>
                {!currentSetup && <Button color="orange" onClick={() => void work('setup', async () => { setSetupRun(await apiPost(`${BASE}/${spec.id}/runs/${result.runId}/setup`, { confirmed: true })); })}>Request selected API-flow setup</Button>}
                {currentSetup && <><Badge color={currentSetup.status === 'COMPLETED' ? 'green' : ['FAILED', 'UNKNOWN_OUTCOME', 'RECOVERY_REQUIRED'].includes(currentSetup.status) ? 'red' : 'orange'}>{currentSetup.status}</Badge><Text size="sm">{currentSetup.message}</Text>
                  <Button component="a" variant="subtle" href={`/flow-studio?flowId=${plan.setup.flowId}`}>Open flow for approval and evidence</Button>
                  {currentSetup.status === 'APPROVED' && <Button color="orange" onClick={() => void work('setup-launch', async () => { setSetupRun(await apiPost(`${BASE}/${spec.id}/runs/${result.runId}/setup/launch`, { confirmed: true })); await setupStatus.refetch(); })}>Launch approved application setup</Button>}
                  {currentSetup.outputAvailable && <Button component="a" href={`/api/api-flows/runs/${currentSetup.id}/download?format=json`}>Download actual setup response</Button>}
                </>}
              </Stack></Paper>}
              <details><summary>Use from Testsigma or another API client</summary><Text size="sm" mt="xs">Use an authenticated TDM Nexus service account with provision.read and provision.run. Capture the response&apos;s data array. Reuse requestKey only when retrying the same execution.</Text><Code block mt="xs">{`POST ${BASE}/${spec.id}/runs\nContent-Type: application/json\n\n${JSON.stringify({ requestKey: 'unique-test-execution-001', mode: 'REPEATABLE', seed: 'regression-1', count: plan.count }, null, 2)}`}</Code></details>
            </>}
          </Stack>}
        </Paper>
      </div>
    </fieldset>
    <Modal opened={library} onClose={() => setLibrary(false)} title="Saved data specifications" size="lg"><Stack><TextInput aria-label="Search saved specifications" placeholder="Search by name" value={search} onChange={e => setSearch(e.currentTarget.value)} />
      {!!saved.data?.length && <details><summary>Generate a multi-case JSON package</summary><Stack mt="sm"><MultiSelect label="Saved test cases (up to 8)" searchable data={saved.data.map(s => ({ value: s.id, label: s.name }))} value={batchIds} onChange={v => { setBatchIds(v); setBatchOutput(null); batchRequests.current = null; }} />
        <Button disabled={!canRun || !batchIds.length || batchIds.length > 8} loading={busy === 'batch'} onClick={() => void work('batch', async () => { setBatchOutput(null); if (!batchRequests.current) batchRequests.current = batchIds.map(id => ({ specId: id, run: { requestKey: crypto.randomUUID(), mode: 'REPEATABLE', seed: 'suite-regression-1' } })); setBatchOutput(await apiPost(`${BASE}/batch`, batchRequests.current)); batchRequests.current = null; })}>Generate saved test cases</Button>
        <Text size="xs" c="dimmed">Uses repeatable seed suite-regression-1. Generates JSON only; never launches application setup. Partial failures remain visible per case.</Text>
        {batchOutput !== null && <><ScrollArea h={180}><Code block>{JSON.stringify(batchOutput, null, 2)}</Code></ScrollArea><Button onClick={() => { const url = URL.createObjectURL(new Blob([JSON.stringify(batchOutput, null, 2)], { type: 'application/json' })); const a = document.createElement('a'); a.href = url; a.download = 'test-case-suite.json'; a.click(); window.setTimeout(() => URL.revokeObjectURL(url), 1000); }}>Download test-case package</Button></>}
      </Stack></details>}
      {saved.isLoading && <Text>Loading…</Text>}{saved.data?.filter(s => s.name.toLowerCase().includes(search.toLowerCase())).map(s => <Paper withBorder p="sm" key={s.id}><Group justify="space-between"><div><Text fw={600}>{s.name}</Text><Text size="xs" c="dimmed">{s.plan.count} records · {new Date(s.createdAt).toLocaleString()}</Text></div><Button variant="light" onClick={() => useSpec(s)}>Open</Button></Group></Paper>)}{!saved.isLoading && !saved.data?.length && <Text c="dimmed">Save a reviewed plan to reuse it here without another AI call.</Text>}</Stack></Modal>
    <Modal opened={!!editing} onClose={() => setEditing(null)} title="Field generation rule" size="lg">{editing && <Stack>
      <TextInput label="JSON field path" value={editing.field.path} onChange={e => setEditing({ ...editing, field: { ...editing.field, path: e.currentTarget.value } })} placeholder="request.accountId" />
      <Select searchable label="Generator" placeholder="Search TDM Nexus generators by name or category" nothingFoundMessage="No matching generator" disabled={!generatorEntries.length} data={Array.from(new Set(generatorEntries.map(g => g.category))).map(group => ({ group, items: generatorEntries.filter(g => g.category === group).map(g => ({ value: g.name, label: `${g.name} · ${g.category}${g.available ? '' : ' · unavailable here'}`, disabled: !g.available })) }))} value={editing.field.generator} onChange={v => { const next = generatorEntries.find(g => g.name === v); if (next) setEditing({ ...editing, field: { ...editing.field, generator: next.name, type: next.types.includes(editing.field.type) ? editing.field.type : next.types[0], param1: '', param2: '', reference: '', unique: next.name === 'UUID' || next.name.startsWith('CREDIT_CARD_') || next.name === 'PADDED_SEQUENCE' } }); }} />
      <Select searchable label="Value type" data={selectedGenerator?.types || [editing.field.type]} value={editing.field.type} onChange={v => { if (v) setEditing({ ...editing, field: { ...editing.field, type: v } }); }} />
        <Text size="sm" c="dimmed">{selectedGenerator?.description || ruleHelp(editing.field.generator)}</Text>
        {selectedGenerator?.kind === 'PRESET' && <Alert color="blue" title="Reusable vocabulary preset">This uses configured choices, not a separate generation algorithm. Adjust the choices to match your application; this alone does not model relationships or business rules.</Alert>}
        {generatorEntries.length > 0 && <Text size="xs" c="dimmed">{generatorEntries.filter(g => g.available).length} available entries · {generatorEntries.filter(g => g.kind === 'PRESET').length} vocabulary presets · {generatorEntries.filter(g => !g.available).length} require another workflow</Text>}
      {selectedGenerator?.example && <Text size="xs" c="dimmed">Example: {selectedGenerator.example}</Text>}
      {generatorEntries.some(g => !g.available) && <details><summary>Generators requiring another workflow</summary><Stack gap="xs" mt="xs">{generatorEntries.filter(g => !g.available).map(g => <Text key={g.name} size="sm"><strong>{g.name}:</strong> {g.reason}</Text>)}</Stack></details>}
      {['REFERENCE', 'NUMBER_OFFSET'].includes(editing.field.generator) && <Select searchable label="Reference field" data={(plan?.fields || []).filter((_, i) => i !== editing.index).map(f => f.path)} value={editing.field.reference || null} onChange={v => setEditing({ ...editing, field: { ...editing.field, reference: v || '' } })} />}
      {selectedGenerator?.param1 && (['COPY', 'CASE', 'DATE_AFTER'].includes(editing.field.generator) ? <Select searchable label="Source field" data={(plan?.fields || []).filter((_, i) => i !== editing.index).map(f => f.path)} value={editing.field.param1 || null} onChange={v => setEditing({ ...editing, field: { ...editing.field, param1: v || '' } })} /> : <TextInput label={`Parameter 1: ${selectedGenerator.param1}`} maxLength={512} value={editing.field.param1} onChange={e => setEditing({ ...editing, field: { ...editing.field, param1: e.currentTarget.value } })} />)}
      {selectedGenerator?.param2 && <TextInput label={`Parameter 2: ${selectedGenerator.param2}`} maxLength={512} value={editing.field.param2} onChange={e => setEditing({ ...editing, field: { ...editing.field, param2: e.currentTarget.value } })} />}
      <Checkbox label="Require unique values within this run" checked={editing.field.unique} onChange={e => setEditing({ ...editing, field: { ...editing.field, unique: e.currentTarget.checked } })} />
      <Group justify="space-between">{editing.index >= 0 && <Button color="red" variant="subtle" leftSection={<IconTrash size={14} />} onClick={() => { if (plan) changed({ ...plan, fields: plan.fields.filter((_, i) => i !== editing.index) }); setEditing(null); }}>Remove field</Button>}<Button disabled={!selectedGenerator?.available} onClick={() => { if (plan) changed({ ...plan, fields: editing.index < 0 ? [...plan.fields, editing.field] : plan.fields.map((f, i) => i === editing.index ? editing.field : f) }); setEditing(null); }}>Apply rule</Button></Group>
    </Stack>}</Modal>
  </Stack>;
}

function AssertionEditor({ plan, onChange, disabled }: { plan: Plan; onChange: (p: Plan) => void; disabled: boolean }) {
  const [left, setLeft] = useState<string | null>(null), [operator, setOperator] = useState<string | null>('GT'), [right, setRight] = useState<string | null>(null);
  return <details><summary>Scenario assertions ({plan.checks.length})</summary><Stack mt="sm" gap="xs">
    {plan.checks.map((c, i) => <Group key={i} justify="space-between"><Text size="sm">{c.left} {c.operator} {c.rightField || JSON.stringify(c.value)}</Text><Button disabled={disabled} size="compact-xs" color="red" variant="subtle" onClick={() => onChange({ ...plan, checks: plan.checks.filter((_, j) => i !== j) })}>Remove check</Button></Group>)}
    <Text size="xs" c="dimmed">Add a field-to-field assertion. To check a constant, add a literal field first. Checks validate generated data, not the application&apos;s response.</Text>
    <SimpleGrid cols={{ base: 1, sm: 3 }}><Select searchable label="Check field" data={plan.fields.map(f => f.path)} value={left} onChange={setLeft} /><Select label="Operator" data={['EQ', 'NE', 'GT', 'GE', 'LT', 'LE']} value={operator} onChange={setOperator} /><Select searchable label="Compared field" data={plan.fields.map(f => f.path)} value={right} onChange={setRight} /></SimpleGrid>
    <Button size="xs" variant="light" disabled={disabled || !left || !right || plan.checks.length >= 20} onClick={() => onChange({ ...plan, checks: [...plan.checks, { left: left!, operator: operator!, rightField: right!, value: null }] })}>Add assertion</Button>
  </Stack></details>;
}
function ruleHelp(rule: string) {
  if (rule === 'REFERENCE') return 'Copy another field from the same record, preserving linked identities.';
  if (rule === 'NUMBER_OFFSET') return 'Referenced numeric value plus a fixed offset. Use this for amount greater than balance.';
  if (rule === 'CHOICE') return 'Separate allowed values with |, for example ACTIVE|FAILED.';
  if (rule === 'DATE_OFFSET') return 'Minimum and maximum days from the frozen date anchor; -7 to -1 means the previous seven days.';
  if (rule === 'DATE_BETWEEN') return 'Inclusive start and end dates in YYYY-MM-DD format.';
  if (rule === 'INTEGER' || rule === 'DECIMAL') return 'Inclusive minimum and maximum. Decimal values have two decimal places.';
  if (rule === 'SEQUENCE') return 'Prefix plus record number. Sequences restart at 1 on every run.';
  return 'All rules run locally in the generation engine; no AI call is needed to generate records.';
}
function examplePlan(): Plan {
  const field = (path: string, type: string, generator: string, param1 = '', param2 = '', reference = '', unique = false): Field => ({ path, type, generator, param1, param2, reference, unique });
  return { name: 'Payment exceeds available balance', scenario: 'Generate payment request payloads for an insufficient-funds test. Use a synthetic account ID, balance 100, payment amount 50 greater than balance and currency USD. Do not create accounts in an application.', count: 50, asOfDate: new Date().toISOString().slice(0, 10),
    fields: [field('setup.accountId', 'string', 'UUID', '', '', '', true), field('setup.balance', 'number', 'LITERAL', '100'), field('request.accountId', 'string', 'REFERENCE', '', '', 'setup.accountId'), field('request.amount', 'number', 'NUMBER_OFFSET', '50', '', 'setup.balance'), field('request.currency', 'string', 'LITERAL', 'USD'), field('expected.errorCode', 'string', 'LITERAL', 'INSUFFICIENT_FUNDS')],
    checks: [{ left: 'request.amount', operator: 'GT', rightField: 'setup.balance', value: null }, { left: 'request.accountId', operator: 'EQ', rightField: 'setup.accountId', value: null }], questions: [], assumptions: ['Illustrative field names and error code: adapt them to your API contract.', 'Accounts are fictional. Use mocks or prepare accounts separately before sending these requests to a real application.'] };
}
