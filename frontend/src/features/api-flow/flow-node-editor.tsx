'use client';

import { useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Checkbox, Code, Drawer, Group, NumberInput, SegmentedControl, Select, Stack, Tabs, Text, Textarea, TextInput } from '@mantine/core';
import { IconApi, IconCheck, IconGitBranch, IconPlus, IconSparkles, IconTransform, IconTrash } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import { isAiAgentStep, isAiTaskStep, isConditionStep, isHttpStep, isMapStep } from './types';
import type { AiAgentFlowStep, FlowDefinition, FlowHttpStep, FlowStep, RunEvidence } from './types';
import { FlowAgentEditor } from './flow-agent-editor';
import { FlowInspectorLayout } from './flow-inspector-layout';
import { FlowRetrievalEditor } from './flow-retrieval-editor';
import { FlowLoopEditor } from './flow-loop-editor';
import { FLOW_OUTPUT, FLOW_START, graphForDefinition } from './flow-graph';
import { BindingPicker, DataFieldsView, ObjectFieldsEditor, ValueField, bindingOptions, objectDraft, pretty, readJsonObjectOrValue, readObject, readValue, responseOptions, valueDraft } from './flow-editor-fields';
import type { ValueDraft } from './flow-editor-fields';

type CheckDraft = { id: string; path: string; operator: 'EQUALS' | 'AT_OR_AFTER'; equals: ValueDraft };
type ModelChoice = { providerId: string; model: string; label: string; mode: 'LOCAL' | 'HOSTED'; available: boolean; reason?: string };
type AiField = { id: string; name: string; type: 'string' | 'number' | 'boolean' };
const fieldPath = /^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*$/;
const identifier = /^[A-Za-z][A-Za-z0-9_]{0,63}$/;
const paginationDefault = { itemsPath: 'items', nextCursorPath: 'nextCursor', cursorParam: 'cursor', pageSizeParam: 'limit', pageSize: 20, maxPages: 10, identityPath: 'id' };

/** AI preparation runs once; pagination belongs to the first node in record processing. */
function firstRecordKey(definition: FlowDefinition): string | undefined {
  const graph = graphForDefinition(definition);
  const visited = new Set<string>();
  let source = FLOW_START;
  while (!visited.has(source)) {
    visited.add(source);
    const target = graph.edges.find((edge) => edge.source === source && edge.port === 'next')?.target;
    if (!target || target === FLOW_OUTPUT) return undefined;
    const candidate = definition.steps.find((item) => item.key === target);
    if (!candidate) return undefined;
    if (!isAiTaskStep(candidate)) return candidate.key;
    source = target;
  }
  return undefined;
}

type FlowStepDrawerProps = {
  step: FlowStep; index: number; readOnly: boolean; onClose: () => void; onApply: (step: FlowStep) => void; onRemove: () => void;
  definition?: FlowDefinition; evidence?: RunEvidence[];
};
export function FlowStepDrawer(props: FlowStepDrawerProps) {
  return props.step.type === 'LOOP' ? <FlowLoopEditor {...props} step={props.step} /> : props.step.type === 'RETRIEVE' ? <FlowRetrievalEditor {...props} step={props.step} /> : isAiAgentStep(props.step) ? <FlowAgentEditor {...props} step={props.step} /> : <StandardFlowStepDrawer {...props} step={props.step} />;
}
function StandardFlowStepDrawer({ step, index, readOnly, onClose, onApply, onRemove, definition, evidence = [] }: Omit<FlowStepDrawerProps, 'step'> & { step: Exclude<FlowStep, AiAgentFlowStep | { type: 'RETRIEVE' | 'LOOP' }> }) {
  const [editing, setEditing] = useState(step);
  const [query, setQuery] = useState(() => objectDraft(isHttpStep(step) ? step.query : {}));
  const [body, setBody] = useState(() => objectDraft(isHttpStep(step) && step.body !== null ? step.body : {}));
  const [bodyEnabled, setBodyEnabled] = useState(isHttpStep(step) && step.body !== null);
  const [values, setValues] = useState(() => objectDraft(isMapStep(step) ? step.values : {}));
  const [aiInput, setAiInput] = useState(() => objectDraft(isAiTaskStep(step) ? step.input : {}));
  const [aiFields, setAiFields] = useState<AiField[]>(isAiTaskStep(step) ? Object.entries(step.responseFields).map(([name, type], i) => ({ id: `ai-${i}`, name, type })) : []);
  const [left, setLeft] = useState(() => valueDraft(isConditionStep(step) ? step.condition.left : ''));
  const [right, setRight] = useState(() => valueDraft(isConditionStep(step) ? step.condition.right ?? '' : ''));
  const [checks, setChecks] = useState<CheckDraft[]>(isHttpStep(step) ? step.assertions.map((check, i) => ({ id: `check-${i}`, path: check.path, operator: check.operator || 'EQUALS', equals: valueDraft(check.equals) })) : []);
  const [checksMode, setChecksMode] = useState('fields');
  const [checksRaw, setChecksRaw] = useState(pretty(isHttpStep(step) ? step.assertions : []));
  const [paginationEnabled, setPaginationEnabled] = useState(isHttpStep(step) && !!step.pagination);
  const [pagination, setPagination] = useState(isHttpStep(step) && step.pagination ? step.pagination : paginationDefault);
  const [submitted, setSubmitted] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<string | null>('parameters');
  const firstRecord = definition ? firstRecordKey(definition) : index === 0 ? step.key : undefined;
  const paginationEligible = editing.key === firstRecord && isHttpStep(editing) && editing.method === 'GET';
  const options = bindingOptions(definition, index, evidence);
  const aiOptions = options.filter((option) => option.path.startsWith('input.'));
  const currentEvidence = [...evidence].reverse().find((event) => event.stepKey === editing.key);
  const modelQuery = useQuery({ queryKey: ['api-flows', 'ai-models'], enabled: isAiTaskStep(step), queryFn: () => apiFetch<{ models: ModelChoice[]; maxCallsPerRun: number }>('/api/api-flows/ai-models') });
  const nodeType = isHttpStep(editing) ? 'HTTP request' : isMapStep(editing) ? 'Field mapping' : isAiTaskStep(editing) ? 'AI task' : 'Condition';
  const nodeIcon = isHttpStep(editing) ? <IconApi size={20} /> : isMapStep(editing) ? <IconTransform size={20} /> : isAiTaskStep(editing) ? <IconSparkles size={20} /> : <IconGitBranch size={20} />;
  const httpPatch = (patch: Partial<FlowHttpStep>) => setEditing((current) => isHttpStep(current) ? { ...current, ...patch } : current);
  const updateCheck = (id: string, patch: Partial<CheckDraft>) => setChecks((current) => current.map((check) => check.id === id ? { ...check, ...patch } : check));
  const readChecks = () => {
    const result: unknown = checksMode === 'advanced' ? JSON.parse(checksRaw) : checks.map((check) => ({ path: check.path, operator: check.operator, equals: readValue(check.equals, `Check ${check.path || 'value'}`) }));
    if (!Array.isArray(result) || result.length > 20) throw new Error('Use at most 20 response checks.');
    for (const check of result) if (!check || typeof check !== 'object' || typeof check.path !== 'string' || !fieldPath.test(check.path) || !('equals' in check) || (check.operator && !['EQUALS', 'AT_OR_AFTER'].includes(check.operator))) throw new Error('Every check needs a response field, comparison and expected value.');
    return result as FlowHttpStep['assertions'];
  };
  const apply = () => {
    setSubmitted(true); setError(null);
    try {
      if (!editing.label.trim()) throw new Error('Enter a node label.');
      if (!identifier.test(editing.key)) throw new Error('The node reference must start with a letter and use letters, numbers or underscores.');
      let next: FlowStep;
      if (isHttpStep(editing)) {
        if (!editing.path.startsWith('/') || editing.path.startsWith('//') || /[:?#\\]/.test(editing.path) || editing.path.includes('..')) throw new Error('Request path must begin with one slash. Add URL parameters in the query fields.');
        if (!Number.isInteger(editing.expectedStatus) || editing.expectedStatus < 200 || editing.expectedStatus > 299) throw new Error('Expected status must be between 200 and 299.');
        next = { ...editing, query: readObject(query, 'Query parameters', { scalar: true }), body: editing.method === 'GET' || !bodyEnabled ? null : readJsonObjectOrValue(body, 'Request body'), assertions: readChecks() };
        if (paginationEnabled) {
          if (!paginationEligible) throw new Error('Pagination belongs on the first GET node after any AI preparation in a mining flow.');
          if (![pagination.itemsPath, pagination.nextCursorPath, pagination.identityPath].every((path) => fieldPath.test(path))) throw new Error('Pagination response paths must be dot-separated field names.');
          if (![pagination.cursorParam, pagination.pageSizeParam].every((name) => identifier.test(name))) throw new Error('Enter valid pagination parameter names.');
          if (!Number.isInteger(pagination.pageSize) || pagination.pageSize < 1 || pagination.pageSize > 100 || !Number.isInteger(pagination.maxPages) || pagination.maxPages < 1 || pagination.maxPages > 50) throw new Error('Use 1–100 records per page and 1–50 pages.');
          next.pagination = pagination;
        } else delete next.pagination;
      } else if (isMapStep(editing)) {
        const mapped = readObject(values, 'Mapped fields', { identifiers: true });
        if (!Object.keys(mapped).length) throw new Error('Add at least one mapped field.');
        next = { ...editing, values: mapped };
      } else if (isConditionStep(editing)) {
        next = { ...editing, condition: { left: readValue(left, 'Left value'), operator: editing.condition.operator, ...(editing.condition.operator === 'IS_EMPTY' ? {} : { right: readValue(right, 'Right value') }) } };
      } else {
        if (!editing.providerId || !editing.model) throw new Error('Choose an AI provider and model.');
        if (!editing.prompt.trim()) throw new Error('Describe what this AI task should do.');
        const input = readObject(aiInput, 'AI input fields', { identifiers: true });
        for (const item of Object.values(input)) if (typeof item !== 'string' || !/^\{\{\s*input\.[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)*\s*}}$/.test(item)) throw new Error('AI values must bind to declared run inputs, for example {{input.requirement}}.');
        const responseFields: Record<string, 'string' | 'number' | 'boolean'> = Object.create(null);
        for (const field of aiFields) {
          if (!identifier.test(field.name) || Object.hasOwn(responseFields, field.name)) throw new Error('Give each AI response field a unique name using letters, numbers or underscores.');
          responseFields[field.name] = field.type;
        }
        if (!aiFields.length) throw new Error('Define at least one AI response field.');
        if (responseFields.needsReview !== 'boolean') throw new Error('AI response fields must include needsReview with type boolean.');
        next = { ...editing, prompt: editing.prompt.trim(), input, responseFields };
      }
      onApply(next);
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Check the node fields.'); setTab('parameters'); }
  };
  const models = modelQuery.data?.models || [];
  const providerIds = [...new Set(models.map((model) => model.providerId))];
  const selectedModel = isAiTaskStep(editing) ? models.find((model) => model.providerId === editing.providerId && model.model === editing.model) : undefined;

  return <Drawer opened onClose={onClose} position="right" size="min(1500px, 96vw)" className="flow-node-editor flow-wide-inspector" title={<div className="flow-node-editor-header"><span className="flow-node-type-icon">{nodeIcon}</span><div><Text size="xs" c="dimmed">NODE {index + 1} · {nodeType.toUpperCase()}</Text><Text fw={750}>{readOnly ? 'Inspect node' : 'Configure node'}</Text></div></div>}>
    <FlowInspectorLayout inputs={isAiTaskStep(editing) ? aiOptions : options} stepKey={step.key} result={currentEvidence} showData={tab !== 'input' && tab !== 'output'}>
    <Stack gap="md"><div className="flow-node-reference"><Group justify="space-between"><Text fw={650} size="sm">{editing.label || nodeType}</Text><Badge variant="light" color="gray">{nodeType}</Badge></Group><Text size="xs" c="dimmed" mt={4}>Reference <Code>{editing.key}</Code> · used by later field bindings</Text></div>
      <Tabs value={tab} onChange={setTab}><Tabs.List grow><Tabs.Tab value="parameters">Parameters</Tabs.Tab><Tabs.Tab value="input">Input data</Tabs.Tab><Tabs.Tab value="output">Output data</Tabs.Tab></Tabs.List>
        <Tabs.Panel value="parameters" pt="md"><Stack gap="md">
          {error ? <Alert color="red" title="Unable to apply node">{error}</Alert> : null}
          <TextInput label="Node label" value={editing.label} readOnly={readOnly} error={submitted && !editing.label.trim() ? 'Enter a node label' : undefined} onChange={(event) => { const label = event.currentTarget.value; setEditing((current) => ({ ...current, label })); }} />
          {isHttpStep(editing) ? <>
            <div><Text size="sm" fw={500} mb={6}>HTTP method</Text><SegmentedControl fullWidth aria-label="HTTP method" data={['GET', 'POST', 'PUT']} value={editing.method} disabled={readOnly} onChange={(method) => httpPatch({ method: method as FlowHttpStep['method'] })} /></div>
            <div><Group justify="space-between" mb={5}><Text size="sm" fw={500}>Request path</Text><BindingPicker options={options} label="Request path" disabled={readOnly} onPick={(binding) => httpPatch({ path: editing.path + binding })} /></Group><TextInput aria-label="Request path" description="Relative to the selected connection, for example /customers" value={editing.path} readOnly={readOnly} error={submitted && !editing.path.startsWith('/') ? 'Start with /' : undefined} onChange={(event) => httpPatch({ path: event.currentTarget.value })} /></div>
            <ObjectFieldsEditor label="Query parameters" description="Fields are added to the URL automatically." value={query} onChange={setQuery} readOnly={readOnly} options={options} emptyText="This request has no query parameters." submitted={submitted} />
            {editing.method !== 'GET' ? <><Checkbox label="Send a request body" checked={bodyEnabled} disabled={readOnly} onChange={(event) => setBodyEnabled(event.currentTarget.checked)} />{bodyEnabled ? <ObjectFieldsEditor label="Request body" description="Build the payload one field at a time. Use data to connect earlier nodes." value={body} onChange={setBody} readOnly={readOnly} options={options} allowAnyJson submitted={submitted} /> : null}</> : <Text size="xs" c="dimmed">GET requests read data without a request body.</Text>}
            <NumberInput label="Expected HTTP status" min={200} max={299} allowDecimal={false} value={editing.expectedStatus} disabled={readOnly} onChange={(value) => httpPatch({ expectedStatus: Number(value) })} />
            <section className="flow-field-section"><Group justify="space-between" mb="sm"><Text fw={650} size="sm">Response checks</Text><SegmentedControl size="xs" aria-label="Response checks editor mode" data={[{ value: 'fields', label: 'Checks' }, { value: 'advanced', label: 'Advanced JSON' }]} value={checksMode} onChange={(mode) => {
              try { if (mode === 'advanced') setChecksRaw(pretty(readChecks())); else setChecks(readChecks().map((check, i) => ({ id: `check-${i}`, path: check.path, operator: check.operator || 'EQUALS', equals: valueDraft(check.equals) }))); setChecksMode(mode); setError(null); } catch (issue) { setError(issue instanceof Error ? issue.message : 'Correct the assertions before switching editors.'); }
            }} /></Group>
              {checksMode === 'advanced' ? <Textarea label="Response assertions (JSON)" autosize minRows={4} maxRows={14} value={checksRaw} readOnly={readOnly} onChange={(event) => setChecksRaw(event.currentTarget.value)} className="api-flow-json" /> : <Stack gap="sm">{checks.map((check, i) => <div key={check.id} className="flow-assertion"><Group justify="space-between" mb="xs"><Text size="xs" fw={650}>Check {i + 1}</Text>{!readOnly ? <ActionIcon variant="subtle" color="gray" aria-label={`Remove check ${i + 1}`} onClick={() => setChecks((current) => current.filter((item) => item.id !== check.id))}><IconTrash size={14} /></ActionIcon> : null}</Group><div className="flow-editor-two-cols"><TextInput label="Response field" aria-label={`Check ${i + 1} response field`} placeholder="customerId" value={check.path} readOnly={readOnly} error={submitted && !fieldPath.test(check.path) ? 'Enter a field path' : undefined} onChange={(event) => updateCheck(check.id, { path: event.currentTarget.value })} /><Select label="Comparison" data={[{ value: 'EQUALS', label: 'Equals' }, { value: 'AT_OR_AFTER', label: 'At or after (date)' }]} value={check.operator} disabled={readOnly} allowDeselect={false} onChange={(operator) => updateCheck(check.id, { operator: operator as CheckDraft['operator'] })} /></div><ValueField label={`Check ${i + 1} expected value`} value={check.equals} readOnly={readOnly} options={options} onChange={(equals) => updateCheck(check.id, { equals })} /></div>)}{!checks.length ? <Text size="xs" c="dimmed">Add checks to verify the returned values.</Text> : null}{!readOnly ? <Button size="xs" variant="light" leftSection={<IconPlus size={13} />} disabled={checks.length >= 20} onClick={() => setChecks((current) => [...current, { id: crypto.randomUUID(), path: '', operator: 'EQUALS', equals: valueDraft('') }])}>Add response check</Button> : null}</Stack>}
            </section>
            {paginationEligible || paginationEnabled ? <section className="flow-field-section"><Checkbox label="Read multiple pages (mining flows)" checked={paginationEnabled} disabled={readOnly} onChange={(event) => setPaginationEnabled(event.currentTarget.checked)} />{paginationEnabled ? <Stack gap="sm" mt="sm"><Text size="xs" c="dimmed">Use the API’s response field names and query parameters.</Text><div className="flow-editor-two-cols">{([{ key: 'itemsPath', label: 'Records array field' }, { key: 'identityPath', label: 'Unique record ID field' }, { key: 'nextCursorPath', label: 'Next cursor response field' }, { key: 'cursorParam', label: 'Cursor query parameter' }, { key: 'pageSizeParam', label: 'Page size query parameter' }] as const).map(({ key, label }) => <TextInput key={key} label={label} value={pagination[key]} readOnly={readOnly} error={submitted && !pagination[key] ? 'Required' : undefined} onChange={(event) => { const value = event.currentTarget.value; setPagination((current) => ({ ...current, [key]: value })); }} />)}<NumberInput label="Records per page" min={1} max={100} allowDecimal={false} value={pagination.pageSize} disabled={readOnly} onChange={(pageSize) => setPagination((current) => ({ ...current, pageSize: Number(pageSize) }))} /><NumberInput label="Maximum pages" min={1} max={50} allowDecimal={false} value={pagination.maxPages} disabled={readOnly} onChange={(maxPages) => setPagination((current) => ({ ...current, maxPages: Number(maxPages) }))} /></div></Stack> : null}</section> : null}
          </> : isMapStep(editing) ? <><Text size="sm" c="dimmed">Name the fields to pass to the next node. Choose earlier response fields or fixed values.</Text><ObjectFieldsEditor label="Mapped fields" value={values} onChange={setValues} readOnly={readOnly} options={options} validateNames submitted={submitted} /></> : isConditionStep(editing) ? <section className="flow-field-section"><Text size="sm" c="dimmed" mb="sm">Route this record through the matching True or False connection. Configure both paths on the canvas.</Text><ValueField label="Left value" value={left} onChange={setLeft} readOnly={readOnly} options={options} /><Select mt="md" label="Condition" value={editing.condition.operator} disabled={readOnly} allowDeselect={false} data={[{ value: 'EQUALS', label: 'Equals' }, { value: 'NOT_EQUALS', label: 'Does not equal' }, { value: 'GREATER_THAN', label: 'Is greater than' }, { value: 'LESS_THAN', label: 'Is less than' }, { value: 'IS_EMPTY', label: 'Is empty' }]} onChange={(operator) => setEditing((current) => isConditionStep(current) ? { ...current, condition: { ...current.condition, operator: operator as typeof current.condition.operator } } : current)} />{editing.condition.operator !== 'IS_EMPTY' ? <ValueField label="Right value" value={right} onChange={setRight} readOnly={readOnly} options={options} /> : null}</section> : <>
            <Alert color="violet" icon={<IconSparkles size={17} />} title="A bounded AI task">Only the run inputs mapped below are sent. This node has no autonomous tools or credentials. A reviewed run is required before a model is called; hosted models also require consent.</Alert>
            {modelQuery.isError ? <Alert color="red">Could not load AI models. <Button size="compact-xs" variant="subtle" onClick={() => void modelQuery.refetch()}>Retry</Button></Alert> : null}
            <div className="flow-editor-two-cols"><Select label="AI provider" placeholder={modelQuery.isLoading ? 'Loading providers…' : 'Choose provider'} searchable value={editing.providerId || null} data={[...new Set([...providerIds, ...(editing.providerId ? [editing.providerId] : [])])]} disabled={readOnly || modelQuery.isLoading} error={submitted && !editing.providerId ? 'Choose a provider' : undefined} onChange={(providerId) => setEditing((current) => isAiTaskStep(current) ? { ...current, providerId: providerId || '', model: '' } : current)} /><Select label="AI model" placeholder="Choose model" searchable value={editing.model || null} data={models.filter((model) => model.providerId === editing.providerId).map((model) => ({ value: model.model, label: `${model.label} · ${model.mode === 'LOCAL' ? 'Local' : 'Hosted'}`, disabled: !model.available }))} disabled={readOnly || !editing.providerId} error={submitted && !editing.model ? 'Choose a model' : undefined} onChange={(model) => setEditing((current) => isAiTaskStep(current) ? { ...current, model: model || '' } : current)} /></div>
            {selectedModel ? <Text size="xs" c={selectedModel.available ? 'dimmed' : 'red'}>{selectedModel.available ? `${selectedModel.mode === 'LOCAL' ? 'Local execution' : 'Hosted execution with explicit consent'} · Up to ${modelQuery.data?.maxCallsPerRun ?? 5} calls per run.` : selectedModel.reason || 'This model is unavailable.'}</Text> : null}
            <Textarea label="Task instructions" description="Describe the task. The response fields below define its result." autosize minRows={4} maxRows={12} value={editing.prompt} readOnly={readOnly} error={submitted && !editing.prompt.trim() ? 'Enter task instructions' : undefined} onChange={(event) => { const prompt = event.currentTarget.value; setEditing((current) => isAiTaskStep(current) ? { ...current, prompt } : current); }} />
            <ObjectFieldsEditor label="AI input fields" description="Bind each value to a run input. Earlier API responses are not available to AI tasks." value={aiInput} onChange={setAiInput} readOnly={readOnly} options={aiOptions} validateNames submitted={submitted} />
            <section className="flow-field-section"><Text fw={650} size="sm" mb={5}>Response fields</Text><Text size="xs" c="dimmed" mb="sm">Include a boolean needsReview field. AI can request human review; downstream calls will not run until a new corrected request is reviewed.</Text><Stack gap="sm">{aiFields.map((field, i) => <Group key={field.id} align="flex-start" wrap="nowrap" gap="xs"><TextInput className="flow-field-name" label="Field name" aria-label={`AI response field ${i + 1} name`} value={field.name} readOnly={readOnly} error={submitted && !field.name ? 'Required' : undefined} onChange={(event) => { const name = event.currentTarget.value; setAiFields((current) => current.map((item) => item.id === field.id ? { ...item, name } : item)); }} /><Select label="Type" w={125} data={['string', 'number', 'boolean']} allowDeselect={false} value={field.type} disabled={readOnly} onChange={(type) => setAiFields((current) => current.map((item) => item.id === field.id ? { ...item, type: type as AiField['type'] } : item))} />{!readOnly ? <ActionIcon mt={25} variant="subtle" color="gray" aria-label={`Remove AI response field ${field.name || i + 1}`} onClick={() => setAiFields((current) => current.filter((item) => item.id !== field.id))}><IconTrash size={14} /></ActionIcon> : null}</Group>)}{!readOnly ? <Button size="xs" variant="light" leftSection={<IconPlus size={13} />} disabled={aiFields.length >= 30} onClick={() => setAiFields((current) => [...current, { id: crypto.randomUUID(), name: '', type: 'string' }])}>Add response field</Button> : null}</Stack></section>
          </>}
        </Stack></Tabs.Panel>
        <Tabs.Panel value="input" pt="md"><Text size="sm" c="dimmed" mb="md">{isAiTaskStep(editing) ? 'Only declared run inputs can be mapped into this task.' : 'Available fields from declared inputs and nodes guaranteed to run before this one. Copy a binding or choose Use data beside a parameter.'}</Text><DataFieldsView options={isAiTaskStep(editing) ? aiOptions : options} empty="Run the flow to discover actual response fields." /></Tabs.Panel>
        <Tabs.Panel value="output" pt="md"><Text size="sm" c="dimmed" mb="md">{currentEvidence ? 'Actual output from the latest available run. Editing a node does not refresh this evidence.' : 'Output fields appear after a run. No response schema has been assumed.'}</Text>{currentEvidence ? <Group mb="sm"><Badge color={currentEvidence.status === 'PASSED' ? 'teal' : 'orange'}>{currentEvidence.status}</Badge>{currentEvidence.httpStatus ? <Text size="xs">HTTP {currentEvidence.httpStatus}</Text> : null}</Group> : null}<DataFieldsView options={responseOptions(editing.key, currentEvidence?.response)} empty="There is no recorded output for this node yet." />{currentEvidence ? <details className="flow-editor-json-details"><summary>Advanced: raw response</summary><pre className="api-flow-json-preview">{pretty(currentEvidence.response)}</pre></details> : null}</Tabs.Panel>
      </Tabs>
      <Group justify="space-between" className="flow-editor-footer">{!readOnly ? <><Button variant="subtle" color="red" leftSection={<IconTrash size={15} />} onClick={onRemove}>Remove node</Button><Button leftSection={<IconCheck size={16} />} onClick={apply}>Apply node</Button></> : <Button variant="default" onClick={onClose}>Close node</Button>}</Group>
    </Stack>
    </FlowInspectorLayout>
  </Drawer>;
}
