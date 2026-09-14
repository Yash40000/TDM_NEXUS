'use client';

import { useState } from 'react';
import { ActionIcon, Alert, Autocomplete, Badge, Button, Checkbox, Code, Drawer, Group, NumberInput, Select, Stack, Tabs, Text, Textarea, TextInput, UnstyledButton } from '@mantine/core';
import { IconApi, IconArrowLeft, IconCheck, IconPlus, IconSearch, IconSparkles, IconTrash } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import type { AgentProvider, AgentTool, AiAgentFlowStep, FlowDefinition, FlowConnection, RunEvidence, ScalarFieldType } from './types';
import { BindingPicker, DataFieldsView, ObjectFieldsEditor, bindingOptions, objectDraft, readJsonObjectOrValue, readObject, responseOptions } from './flow-editor-fields';
import { FlowInspectorLayout } from './flow-inspector-layout';

const identifier = /^[A-Za-z][A-Za-z0-9_]{0,63}$/;
const fieldPath = /^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*$/;
type SchemaRow = { id: string; name: string; type: ScalarFieldType };
const schemaRows = (schema: Record<string, ScalarFieldType>): SchemaRow[] => Object.entries(schema).map(([name, type], index) => ({ id: `field-${index}`, name, type }));
function readSchema(rows: SchemaRow[], label: string, requireReview = false) {
  const schema: Record<string, ScalarFieldType> = Object.create(null);
  if (rows.length > 20) throw new Error(`${label} supports at most 20 fields.`);
  for (const row of rows) {
    if (!identifier.test(row.name) || Object.hasOwn(schema, row.name)) throw new Error(`${label} needs unique field names beginning with a letter.`);
    schema[row.name] = row.type;
  }
  if (requireReview && schema.needsReview !== 'boolean') throw new Error('Agent output must include needsReview with type boolean.');
  return schema;
}

function SchemaEditor({ label, rows, onChange, readOnly }: { label: string; rows: SchemaRow[]; onChange: (rows: SchemaRow[]) => void; readOnly: boolean }) {
  return <section className="flow-field-section"><Text fw={650} size="sm" mb="sm">{label}</Text><Stack gap="xs">{rows.map((row, index) => <Group key={row.id} align="flex-end" wrap="nowrap"><TextInput label="Field name" aria-label={`${label} field ${index + 1} name`} value={row.name} readOnly={readOnly} style={{ flex: 1 }} onChange={(event) => onChange(rows.map((item) => item.id === row.id ? { ...item, name: event.currentTarget.value } : item))} /><Select label="Type" aria-label={`${label} field ${index + 1} type`} w={120} data={['string', 'number', 'boolean']} value={row.type} disabled={readOnly} allowDeselect={false} onChange={(value) => onChange(rows.map((item) => item.id === row.id ? { ...item, type: value as ScalarFieldType } : item))} />{!readOnly ? <ActionIcon variant="subtle" color="gray" aria-label={`Remove ${label} field ${index + 1}`} onClick={() => onChange(rows.filter((item) => item.id !== row.id))}><IconTrash size={15} /></ActionIcon> : null}</Group>)}{!readOnly ? <Button size="xs" variant="light" leftSection={<IconPlus size={14} />} disabled={rows.length >= 20} onClick={() => onChange([...rows, { id: crypto.randomUUID(), name: '', type: 'string' }])}>Add {label.toLowerCase()} field</Button> : null}</Stack></section>;
}

export function FlowAgentEditor({ step, index, definition, evidence = [], readOnly, onClose, onApply, onRemove }: {
  step: AiAgentFlowStep; index: number; definition?: FlowDefinition; evidence?: RunEvidence[]; readOnly: boolean;
  onClose: () => void; onApply: (step: AiAgentFlowStep) => void; onRemove: () => void;
}) {
  const [editing, setEditing] = useState(step);
  const hasStructuredMessage = step.input.message !== undefined && typeof step.input.message !== 'string';
  const [userPrompt, setUserPrompt] = useState(typeof step.input.message === 'string' ? step.input.message : '');
  const [input, setInput] = useState(() => objectDraft(Object.fromEntries(Object.entries(step.input).filter(([key]) => key !== 'message' || hasStructuredMessage))));
  const [fields, setFields] = useState(() => schemaRows(step.responseFields));
  const [tab, setTab] = useState<string | null>('parameters');
  const [toolSearch, setToolSearch] = useState('');
  const [toolDraft, setToolDraft] = useState<AgentTool | null>(null);
  const [error, setError] = useState<string | null>(null);
  const providers = useQuery({ queryKey: ['api-flows', 'agent-providers'], queryFn: () => apiFetch<{ providers: AgentProvider[]; keyPolicy: string }>('/api/api-flows/agent-providers') });
  const provider = providers.data?.providers.find((item) => item.id === editing.providerId);
  const options = bindingOptions(definition, index, evidence);
  const ownEvents = evidence.filter((event) => event.stepKey === step.key || event.parentStepKey === step.key);
  const completed = [...ownEvents].reverse().find((event) => event.stepKey === step.key && event.type === 'AI_AGENT');
  const apply = () => {
    setError(null);
    try {
      if (!editing.label.trim()) throw new Error('Enter an agent label.');
      if (!definition?.resources && (!editing.model.trim() || !editing.providerId)) throw new Error('Choose a provider and enter a model ID.');
      if (!editing.prompt.trim() || editing.prompt.length > 4000) throw new Error('Write an agent instruction between 1 and 4,000 characters.');
      if (/\{\{|}}/.test(editing.prompt)) throw new Error('Keep system instructions fixed. Use workflow data in the user prompt or additional context.');
      if (!Number.isInteger(editing.maxIterations) || editing.maxIterations < 1 || editing.maxIterations > 8) throw new Error('Set the maximum model iterations between 1 and 8.');
      const inputs = readObject(input, 'Agent input', { identifiers: true });
      if (!hasStructuredMessage) {
        if (Object.hasOwn(inputs, 'message')) throw new Error('Use the User prompt field for message; remove the duplicate message field from additional context.');
        if (userPrompt.trim()) inputs.message = userPrompt;
      }
      if (Object.keys(inputs).length > 20) throw new Error('Map at most 20 agent input fields.');
      if (!editing.allowWrites && editing.tools.some((tool) => tool.method !== 'GET')) throw new Error('Enable write tools explicitly, or remove POST/PUT tools.');
      onApply({ ...editing, label: editing.label.trim(), model: editing.model.trim(), prompt: editing.prompt.trim(), input: inputs, responseFields: readSchema(fields, 'Agent output', true) });
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Check the agent configuration.'); setTab('parameters'); }
  };
  const addTool = () => {
    const used = new Set(editing.tools.map((tool) => tool.key));
    let index = 1;
    while (used.has(`tool_${index}`)) index += 1;
    setToolDraft({ key: `tool_${index}`, label: 'HTTP tool', description: '', method: 'GET', path: '/', query: {}, body: null, expectedStatus: 200, arguments: {}, responseFields: { id: 'id' } });
  };
  return <Drawer opened onClose={onClose} position="right" size="min(1500px, 96vw)" className="flow-node-editor flow-wide-inspector" title={<Group gap="sm"><IconSparkles size={22} /><div><Text size="xs" c="dimmed">NODE {index + 1} · AI AGENT</Text><Text fw={750}>{readOnly ? 'Inspect agent' : 'Configure agent'}</Text></div></Group>}>
    <FlowInspectorLayout inputs={options} stepKey={step.key} result={completed} showData={tab !== 'input' && tab !== 'output'}>
    <Stack gap="md"><div className="flow-node-reference"><Text fw={650}>{editing.label}</Text><Text size="xs" c="dimmed">Reference <Code>{editing.key}</Code> · independent prompts, model and tools</Text></div>
      {definition?.resources ? <Text size="sm" c="dimmed">Configure models, memory and tools through their connected canvas nodes.</Text> : null}
      <Tabs value={tab} onChange={setTab}><Tabs.List grow><Tabs.Tab value="parameters">Prompts</Tabs.Tab>{!definition?.resources ? <><Tabs.Tab value="model">Model</Tabs.Tab><Tabs.Tab value="tools">Tools ({editing.tools.length})</Tabs.Tab></> : null}<Tabs.Tab value="input">Input data</Tabs.Tab><Tabs.Tab value="output">Result</Tabs.Tab></Tabs.List>
        <Tabs.Panel value="parameters" pt="md"><Stack gap="md">
          {error ? <Alert color="red" title="Unable to apply agent">{error}</Alert> : null}
          <TextInput label="Agent label" value={editing.label} readOnly={readOnly} onChange={(event) => setEditing({ ...editing, label: event.currentTarget.value })} />
          <Textarea label="System prompt" description="The agent’s role, rules, and boundaries. Fixed designer instructions; never put credentials here." autosize minRows={4} maxRows={12} maxLength={4000} value={editing.prompt} readOnly={readOnly} onChange={(event) => setEditing({ ...editing, prompt: event.currentTarget.value })} />
          {hasStructuredMessage ? <Text size="sm" c="dimmed">This saved agent uses a structured message. Edit it under Additional context; its mapping is preserved.</Text> : <div><Group justify="space-between" mb={5}><Text fw={500} size="sm">User prompt</Text><BindingPicker label="User prompt" options={options} disabled={readOnly} onPick={setUserPrompt} /></Group><Textarea aria-label="User prompt" description="Type a message, or use data from Start’s user input fields or an earlier node. {{input.message}} uses the message entered for each run." placeholder="{{input.message}}" autosize minRows={3} maxRows={10} maxLength={12000} value={userPrompt} readOnly={readOnly} onChange={(event) => setUserPrompt(event.currentTarget.value)} /><Text size="xs" c="dimmed" mt={6}>User fields are defined on Start → User inputs. This message and any additional context are sent as user-role data, separate from the system prompt.</Text></div>}
          <details className="flow-settings-advanced"><summary>Additional context {input.rows.length ? `(${input.rows.length} fields)` : '(optional)'}</summary><div style={{ marginTop: 12 }}><ObjectFieldsEditor label="Agent context mappings" description="Only these selected values are shared with the model, alongside the user prompt." value={input} onChange={setInput} readOnly={readOnly} options={options} validateNames max={20} /></div></details>
          <details className="flow-settings-advanced"><summary>Execution limits & write permissions</summary><Stack gap="md" mt="sm"><NumberInput label="Maximum model iterations" min={1} max={8} allowDecimal={false} value={editing.maxIterations} disabled={readOnly} onChange={(value) => setEditing({ ...editing, maxIterations: Number(value) })} /><Checkbox label="Allow attached POST / PUT tools to change data" checked={editing.allowWrites} disabled={readOnly} onChange={(event) => setEditing({ ...editing, allowWrites: event.currentTarget.checked })} />{editing.allowWrites ? <Alert color="orange">Attached write tools can change data after explicit run approval. An uncertain write outcome is not replayed automatically.</Alert> : null}</Stack></details>
        </Stack></Tabs.Panel>
        <Tabs.Panel value="model" pt="md"><Stack gap="md">
          {providers.isError ? <Alert color="orange">Provider presets could not load. Your saved provider and model are unchanged.</Alert> : null}
          <Select label="Model provider" searchable data={(providers.data?.providers || [{ id: 'openai', label: 'OpenAI' }, { id: 'groq', label: 'Groq' }]).map((item) => ({ value: item.id, label: item.label }))} value={editing.providerId} disabled={readOnly} allowDeselect={false} onChange={(value) => setEditing({ ...editing, providerId: value as AiAgentFlowStep['providerId'], model: '' })} />
          <Autocomplete label="Model ID" placeholder="Choose a preset or enter a model ID" data={provider?.models || []} value={editing.model} readOnly={readOnly} onChange={(model) => setEditing({ ...editing, model })} />
          <Text size="xs" c="dimmed">{provider?.endpoint ? `Provider endpoint: ${provider.endpoint}. ` : ''}API keys are requested only when launching an approved run. Keys are never part of this saved configuration.</Text>
        </Stack></Tabs.Panel>
        <Tabs.Panel value="tools" pt="md">{toolDraft ? <AgentToolEditor key={toolDraft.key} tool={toolDraft} definition={definition} readOnly={readOnly} onCancel={() => setToolDraft(null)} onApply={(tool) => { setEditing((current) => ({ ...current, tools: current.tools.some((item) => item.key === tool.key) ? current.tools.map((item) => item.key === tool.key ? tool : item) : [...current.tools, tool] })); setToolDraft(null); }} /> : <Stack gap="md">
          <Text size="sm" c="dimmed">Attach up to six HTTP tools. These are model-callable capabilities, not automatic execution steps. Only configured response projections return to the model.</Text>
          {!definition?.connectionId ? <Text size="sm" c="dimmed">Tools are optional. After attaching an HTTP tool, choose its managed connection in Flow settings before publishing.</Text> : null}
          <TextInput aria-label="Search attached tools" placeholder="Search tools" leftSection={<IconSearch size={15} />} value={toolSearch} onChange={(event) => setToolSearch(event.currentTarget.value)} />
          {editing.tools.filter((tool) => `${tool.label} ${tool.key} ${tool.description}`.toLowerCase().includes(toolSearch.toLowerCase())).map((tool) => <Group key={tool.key} wrap="nowrap"><UnstyledButton className="api-flow-connection-choice" style={{ flex: 1 }} onClick={() => setToolDraft(tool)} aria-label={`Configure attached tool ${tool.label}`}><Group gap="sm"><IconApi size={20} /><div><Text fw={650} size="sm">{tool.label}</Text><Text size="xs" c="dimmed">{tool.method} {tool.path} · {Object.keys(tool.arguments).length} arguments</Text></div></Group></UnstyledButton>{!readOnly ? <ActionIcon color="red" variant="subtle" aria-label={`Remove attached tool ${tool.label}`} onClick={() => setEditing({ ...editing, tools: editing.tools.filter((item) => item.key !== tool.key) })}><IconTrash size={16} /></ActionIcon> : null}</Group>)}
          {!editing.tools.length ? <Text size="sm" c="dimmed">No tools attached. This agent uses only its mapped inputs and model.</Text> : null}
          {!readOnly ? <Button variant="light" leftSection={<IconPlus size={15} />} disabled={editing.tools.length >= 6} onClick={addTool}>Attach HTTP tool</Button> : null}
        </Stack>}</Tabs.Panel>
        <Tabs.Panel value="input" pt="md"><DataFieldsView options={options} empty="Declare manual inputs or connect an earlier node to make fields available." /></Tabs.Panel>
        <Tabs.Panel value="output" pt="md"><Stack gap="md"><SchemaEditor label="Agent output" rows={fields} onChange={setFields} readOnly={readOnly} /><Text size="xs" c="dimmed">Keep needsReview as a boolean. A true result stops downstream execution for human review.</Text><DataFieldsView options={responseOptions(step.key, completed?.response)} empty="No recorded agent output yet. Run an approved version to inspect its result." /><Text size="sm" c="dimmed">Recorded model/tool activity only. Private model reasoning is not shown.</Text>{ownEvents.map((event, i) => <div key={i} className="flow-field-section"><Group justify="space-between"><Text fw={650} size="sm">{event.label || event.toolKey || event.type}</Text><Badge color={event.status === 'PASSED' ? 'teal' : 'orange'}>{event.status}</Badge></Group><Text size="xs" c="dimmed">{event.type} {event.iteration ? `· iteration ${event.iteration}` : ''}</Text><DataFieldsView options={responseOptions(event.stepKey, event.response)} empty="No projected response recorded." /></div>)}</Stack></Tabs.Panel>
      </Tabs>
      <Group justify="space-between" className="flow-editor-footer">{!readOnly ? <Button variant="subtle" color="red" onClick={onRemove}>Remove agent</Button> : <span />}<Group><Button variant="default" onClick={onClose}>{readOnly ? 'Close' : 'Cancel'}</Button>{!readOnly ? <Button leftSection={<IconCheck size={16} />} disabled={!!toolDraft} onClick={apply}>Apply node changes</Button> : null}</Group></Group>
    </Stack>
    </FlowInspectorLayout>
  </Drawer>;
}

export function AgentToolEditor({ tool, definition, readOnly, onCancel, onApply }: { tool: AgentTool; definition?: FlowDefinition; readOnly: boolean; onCancel: () => void; onApply: (tool: AgentTool) => void }) {
  const connections = useQuery({ queryKey: ['api-flows', 'connections'], queryFn: () => apiFetch<FlowConnection[]>('/api/api-flows/connections') });
  const [editing, setEditing] = useState(tool);
  const [args, setArgs] = useState(() => schemaRows(tool.arguments));
  const [query, setQuery] = useState(() => objectDraft(tool.query));
  const [body, setBody] = useState(() => objectDraft(tool.body ?? {}));
  const [projection, setProjection] = useState(() => objectDraft(tool.responseFields));
  const [error, setError] = useState<string | null>(null);
  const options = [...bindingOptions(definition, 0).filter((item) => item.path.startsWith('input.')), ...args.filter((arg) => identifier.test(arg.name)).map((arg) => ({ path: `args.${arg.name}`, label: arg.name, source: 'Model-supplied tool argument' }))];
  const apply = () => {
    setError(null);
    try {
      if (!editing.label.trim() || !editing.description.trim()) throw new Error('Give this tool a label and a description so the model knows when to use it.');
      if (!editing.path.startsWith('/') || editing.path.startsWith('//') || /[?#\\]/.test(editing.path) || editing.path.includes('..')) throw new Error('Use a relative API path beginning with one slash.');
      if (!Number.isInteger(editing.expectedStatus) || editing.expectedStatus < 200 || editing.expectedStatus > 299) throw new Error('Expected HTTP status must be between 200 and 299.');
      const projected = readObject(projection, 'Tool response projection', { identifiers: true });
      if (!Object.keys(projected).length || Object.keys(projected).length > 20 || Object.values(projected).some((path) => typeof path !== 'string' || !fieldPath.test(path))) throw new Error('Map 1–20 response fields to dot-separated JSON paths, for example customer.id.');
      onApply({ ...editing, arguments: readSchema(args, 'Tool arguments'), query: readObject(query, 'Tool query', { scalar: true }), body: editing.method === 'GET' ? null : readJsonObjectOrValue(body, 'Tool body'), responseFields: projected as Record<string, string> });
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Check the tool configuration.'); }
  };
  return <Stack gap="md"><Button variant="subtle" leftSection={<IconArrowLeft size={15} />} onClick={onCancel}>Back to attached tools</Button>{error ? <Alert color="red">{error}</Alert> : null}<Text size="xs" c="dimmed">Tool reference <Code>{editing.key}</Code></Text><TextInput label="Tool label" value={editing.label} readOnly={readOnly} onChange={(event) => setEditing({ ...editing, label: event.currentTarget.value })} /><Textarea label="Tool description" description="Explain precisely what it does and when it should be called." value={editing.description} readOnly={readOnly} onChange={(event) => setEditing({ ...editing, description: event.currentTarget.value })} /><Select label="Tool connection" description="This tool can use a different service from the rest of the flow. Credentials stay in the managed connection." placeholder="Use workflow default" searchable clearable data={(connections.data || []).map(connection => ({ value: connection.id, label: `${connection.label}${connection.ready ? '' : ' · credential missing'}` }))} value={editing.connectionId || null} disabled={readOnly} onChange={value => { const next = { ...editing }; if (value) next.connectionId = value; else delete next.connectionId; setEditing(next); }} /><SchemaEditor label="Tool arguments" rows={args} onChange={setArgs} readOnly={readOnly} /><Select label="Tool HTTP method" data={['GET', 'POST', 'PUT']} value={editing.method} disabled={readOnly} allowDeselect={false} onChange={(method) => setEditing({ ...editing, method: method as AgentTool['method'] })} /><TextInput label="Tool request path" description="Bind safe path segments with {{args.id}}. Arguments cannot inject slashes or query syntax." value={editing.path} readOnly={readOnly} onChange={(event) => setEditing({ ...editing, path: event.currentTarget.value })} /><ObjectFieldsEditor label="Tool query parameters" value={query} onChange={setQuery} readOnly={readOnly} options={options} max={64} />{editing.method !== 'GET' ? <ObjectFieldsEditor label="Tool request body" value={body} onChange={setBody} readOnly={readOnly} options={options} allowAnyJson /> : null}<NumberInput label="Tool expected HTTP status" value={editing.expectedStatus} min={200} max={299} allowDecimal={false} disabled={readOnly} onChange={(value) => setEditing({ ...editing, expectedStatus: Number(value) })} /><Checkbox label="Allow bounded lists and objects in selected results" description="Only projected fields; maximum 4,096 characters per field. Privacy and secret checks still apply." checked={editing.allowStructuredResponse === true} disabled={readOnly} onChange={event => setEditing({ ...editing, allowStructuredResponse: event.currentTarget.checked })} /><ObjectFieldsEditor label="Tool response projection" description="Field values are response JSON paths, not templates. Only these selected fields return to the model." value={projection} onChange={setProjection} readOnly={readOnly} validateNames max={20} />{!readOnly ? <Button leftSection={<IconCheck size={15} />} onClick={apply}>Apply attached tool</Button> : null}</Stack>;
}
