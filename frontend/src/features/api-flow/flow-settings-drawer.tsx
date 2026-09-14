'use client';

import { useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Code, Drawer, Group, Modal, NumberInput, SegmentedControl, Select, Stack, Tabs, Text, Textarea, TextInput, UnstyledButton } from '@mantine/core';
import { IconArrowRight, IconCheck, IconPlayerPlay, IconPlugConnected, IconPlus, IconSearch, IconSparkles, IconTrash } from '@tabler/icons-react';
import type { FlowConnection, FlowDefinition, FlowDraft, FlowKind, RunEvidence } from './types';
import { isAiAgentStep, isHttpStep } from './types';
import { workflowAgents } from './flow-attachments';
import { ObjectFieldsEditor, bindingOptions, objectDraft, parseObject, pretty, readObject } from './flow-editor-fields';
import { FlowEntityLink } from './flow-entity-link';

type GeneratorDraft = { id: string; name: string; function: string; param1: string; param2: string };
const generatorsAvailable = [
  { value: 'FULL_NAME', label: 'Full name', first: 'Locale (US, IN, UK or GLOBAL)', second: 'Gender (ANY, M or F)' },
  { value: 'FIRST_NAME', label: 'First name', first: 'Locale', second: 'Gender (ANY, M or F)' },
  { value: 'LAST_NAME', label: 'Last name', first: 'Locale', second: '' },
  { value: 'EMAIL', label: 'Email address', first: 'Locale', second: 'Gender (ANY, M or F)' },
  { value: 'UUID', label: 'Unique ID (UUID)', first: '', second: '' },
  { value: 'LITERAL', label: 'Fixed value', first: 'Value', second: '' },
  { value: 'SEQUENCE', label: 'Sequential record number', first: 'Prefix', second: '' },
  { value: 'PATTERN', label: 'Pattern template', first: 'Pattern (# digit, A uppercase, a lowercase, * alphanumeric)', second: '' },
  { value: 'INT_RANGE', label: 'Whole number range', first: 'Minimum', second: 'Maximum' },
  { value: 'DECIMAL_RANGE', label: 'Decimal number range', first: 'Minimum', second: 'Maximum' },
  { value: 'ENUM', label: 'Pick from values', first: 'Values separated by |', second: '' },
  { value: 'STATUS', label: 'Status', first: 'Values (for example ACTIVE|FAILED)', second: '' },
  { value: 'ALPHANUMERIC', label: 'Letters and numbers', first: 'Length', second: '' },
  { value: 'NUMERIC_STRING', label: 'Numeric text', first: 'Length', second: '' },
];
const generatorRows = (value: FlowDefinition['generators']): GeneratorDraft[] => Object.entries(value).map(([name, config], index) => ({ id: `generator-${index}`, name, function: config.function, param1: config.param1 || '', param2: config.param2 || '' }));

export function FlowSettingsDrawer({ draft, connections, onClose, onApply, readOnly, initialTab = 'settings', evidence = [] }: {
  draft: FlowDraft;
  connections: FlowConnection[];
  onClose: () => void;
  onApply: (draft: FlowDraft) => void;
  readOnly: boolean;
  initialTab?: 'settings' | 'inputs' | 'output';
  evidence?: RunEvidence[];
}) {
  const [editing, setEditing] = useState(draft);
  const [inputs, setInputs] = useState(() => objectDraft(draft.definition.inputs));
  const [generators, setGenerators] = useState(() => generatorRows(draft.definition.generators));
  const [generatorMode, setGeneratorMode] = useState('fields');
  const [generatorJson, setGeneratorJson] = useState(pretty(draft.definition.generators));
  const [output, setOutput] = useState(() => objectDraft(draft.definition.output));
  const [tab, setTab] = useState<string | null>(initialTab);
  const [submitted, setSubmitted] = useState(false);
  const [connectionSearch, setConnectionSearch] = useState('');
  const [error, setError] = useState<string | null>(null);
  const creating = !draft.id && !draft.name.trim() && initialTab === 'settings' && !readOnly;
  const requiresConnection = editing.kind !== 'AGENT' || editing.definition.steps.some(isHttpStep) || workflowAgents(editing.definition).some(agent => agent.tools.length > 0);
  const readGenerators = (): FlowDefinition['generators'] => {
    const result = generatorMode === 'advanced' ? parseObject(generatorJson, 'Generators') : Object.create(null) as FlowDefinition['generators'];
    if (generatorMode !== 'advanced') for (const row of generators) {
      if (!/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(row.name)) throw new Error('Give every generator a field name beginning with a letter.');
      if (Object.hasOwn(result, row.name)) throw new Error(`Generator field “${row.name}” is duplicated.`);
      result[row.name] = { function: row.function, ...(row.param1 ? { param1: row.param1 } : {}), ...(row.param2 ? { param2: row.param2 } : {}) };
    }
    for (const [name, config] of Object.entries(result)) {
      if (!/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(name) || !config || typeof config !== 'object' || Array.isArray(config) || typeof config.function !== 'string' || !generatorsAvailable.some((item) => item.value === config.function)) throw new Error(`Choose a supported generator for “${name}”.`);
      if (config.param1 !== undefined && typeof config.param1 !== 'string' || config.param2 !== undefined && typeof config.param2 !== 'string') throw new Error(`Generator “${name}” parameters must be text.`);
    }
    if (Object.keys(result).length > 30) throw new Error('Use at most 30 generated fields.');
    return result as FlowDefinition['generators'];
  };
  const currentDefinition = (): FlowDefinition => {
    try { return { ...editing.definition, inputs: readObject(inputs, 'Inputs'), generators: readGenerators() }; }
    catch { return editing.definition; }
  };
  const options = bindingOptions(currentDefinition(), editing.definition.steps.length, evidence);
  const apply = () => {
    setSubmitted(true); setError(null);
    try {
      if (!editing.name.trim()) throw new Error('Enter a name for this flow.');
      if (requiresConnection && !editing.definition.connectionId) throw new Error('Choose a managed API connection for HTTP steps or attached tools.');
      if (!Number.isInteger(editing.definition.maxRecords) || editing.definition.maxRecords < 1 || editing.definition.maxRecords > 100) throw new Error('Set the record limit between 1 and 100.');
      const nextGenerators = readGenerators();
      if (editing.kind === 'MINE' && Object.keys(nextGenerators).length) throw new Error('Mining reads existing data. Remove generated fields in the Inputs tab before applying this operation.');
      if (editing.kind === 'AGENT' && Object.keys(nextGenerators).length) throw new Error('Agent workflows use one conversation, without generated records. Remove generated fields.');
      const nextInputs = readObject(inputs, 'Default inputs', { identifiers: true });
      const nextOutput = readObject(output, 'Output mapping', { identifiers: true });
      if (Object.keys(nextInputs).length > 30) throw new Error('Use at most 30 run inputs.');
      if (!Object.keys(nextOutput).length || Object.keys(nextOutput).length > 50) throw new Error('Map between 1 and 50 output columns.');
      onApply({ ...editing, name: editing.name.trim(), definition: { ...editing.definition, maxRecords: editing.kind === 'AGENT' ? 1 : editing.definition.maxRecords, inputs: nextInputs, generators: nextGenerators, output: nextOutput } });
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Check the flow settings.'); }
  };
  const filtered = connections.filter((connection) => `${connection.label} ${connection.baseUrl}`.toLowerCase().includes(connectionSearch.toLowerCase()));
  if (creating) return <Modal opened centered size={520} onClose={onClose} classNames={{ content: 'flow-create-content', header: 'flow-create-header', body: 'flow-create-body' }} title={<Text fw={750}>{draft.kind === 'AGENT' ? 'New AI agent workflow' : 'New API flow'}</Text>}>
    <form onSubmit={(event) => {
      event.preventDefault();
      if (!editing.name.trim()) return;
      // Naming creates a local draft only. Full validation and run approval still
      // happen after the user configures the nodes, inputs, and output.
      onApply({ ...editing, name: editing.name.trim() });
    }}>
      <Stack gap="md">
        <Text size="sm" c="dimmed">{draft.kind === 'AGENT' ? 'Start with an agent, then add more agents and connect their handoffs on the canvas.' : 'Name your workflow, then connect and configure API steps on the canvas.'}</Text>
        <div className="flow-create-preview" aria-hidden="true"><span><IconPlayerPlay size={15} />Start</span><IconArrowRight size={15} /><span className={draft.kind === 'AGENT' ? 'flow-create-agent' : undefined}>{draft.kind === 'AGENT' ? <IconSparkles size={16} /> : <IconPlugConnected size={16} />}{draft.kind === 'AGENT' ? 'AI agent' : 'API steps'}</span><IconArrowRight size={15} /><span><IconCheck size={15} />Result</span></div>
        <TextInput data-autofocus label="Flow name" required placeholder={draft.kind === 'AGENT' ? 'e.g. Banking support assistant' : 'e.g. Find failed card payments'} value={editing.name} onChange={(event) => setEditing({ ...editing, name: event.currentTarget.value })} />
        <Textarea label="Description (optional)" placeholder="What should this workflow do?" autosize minRows={2} maxRows={4} value={editing.description} onChange={(event) => setEditing({ ...editing, description: event.currentTarget.value })} />
        <Text size="xs" c="dimmed">{draft.kind === 'AGENT' ? 'Choose a model and optional tools in the agent node. API keys are requested only when you launch a run.' : 'Choose your managed connection in Flow settings. Nothing executes until you request and approve a run.'}</Text>
        <Group justify="space-between" className="flow-create-actions"><Button variant="default" onClick={onClose}>Cancel</Button><Button type="submit" disabled={!editing.name.trim()} rightSection={<IconArrowRight size={16} />}>Continue to canvas</Button></Group>
      </Stack>
    </form>
  </Modal>;
  return <Drawer opened position="right" size={620} className="flow-node-editor" onClose={onClose} title={<Text fw={750}>{readOnly ? 'Flow settings' : 'Edit flow settings'}</Text>}>
    <Stack gap="md">
      {error ? <Alert color="red" title="Unable to apply settings">{error}</Alert> : null}
      <Tabs value={tab} onChange={setTab}><Tabs.List grow><Tabs.Tab value="settings">{editing.kind === 'AGENT' ? 'General' : 'Flow & connection'}</Tabs.Tab><Tabs.Tab value="inputs">{editing.kind === 'AGENT' ? 'User inputs' : 'Inputs'}</Tabs.Tab><Tabs.Tab value="output">Output</Tabs.Tab></Tabs.List>
        <Tabs.Panel value="settings" pt="md"><Stack gap="md">
          <TextInput label="Flow name" placeholder="Create linked banking customers" value={editing.name} readOnly={readOnly} error={submitted && !editing.name.trim() ? 'Enter a flow name' : undefined} onChange={(event) => setEditing({ ...editing, name: event.currentTarget.value })} />
          <Textarea label="Description" autosize minRows={2} value={editing.description} readOnly={readOnly} onChange={(event) => setEditing({ ...editing, description: event.currentTarget.value })} />
          <FlowEntityLink value={editing.entityId} readOnly={readOnly} onChange={entityId => setEditing(current => ({ ...current, entityId }))} />
          {editing.kind === 'AGENT' ? <Group gap="sm"><Badge color="violet" variant="light">{editing.definition.steps.filter(isAiAgentStep).length} agent nodes · 1 request per run</Badge><Text size="xs" c="dimmed">Each agent has its own prompts, model and tools.</Text></Group> : <div><Text fw={500} size="sm" mb={6}>Operation</Text><SegmentedControl aria-label="Flow operation" fullWidth value={editing.kind} disabled={readOnly} data={[{ value: 'GENERATE', label: 'Generate data' }, { value: 'MINE', label: 'Mine matching data' }]} onChange={(kind) => setEditing({ ...editing, kind: kind as FlowKind })} /><Text size="xs" c="dimmed" mt={6}>{editing.kind === 'GENERATE' ? 'Execute the request sequence once per requested record.' : 'Read pages from the first GET request, then enrich each matching record through subsequent requests.'}</Text></div>}
          {editing.kind !== 'AGENT' ? <NumberInput label="Maximum records per run" value={editing.definition.maxRecords} min={1} max={100} allowDecimal={false} disabled={readOnly} onChange={(value) => setEditing({ ...editing, definition: { ...editing.definition, maxRecords: Number(value) } })} /> : null}
          {requiresConnection || editing.definition.connectionId ? <div><Text fw={650} size="sm">Managed API connection</Text><Text size="xs" c="dimmed" mt={3} mb="sm">Connection endpoints and credentials are managed by administrators.</Text><TextInput aria-label="Search API connections" placeholder="Search connections" leftSection={<IconSearch size={15} />} value={connectionSearch} onChange={(event) => setConnectionSearch(event.currentTarget.value)} />
            {editing.kind === 'AGENT' ? <Group mt="sm"><Text size="xs" c="dimmed">{requiresConnection ? 'Required by this workflow’s HTTP steps or tools.' : 'Optional: no HTTP steps or tools are attached.'}</Text>{!readOnly && !requiresConnection ? <Button variant="subtle" size="compact-xs" onClick={() => setEditing({ ...editing, definition: { ...editing.definition, connectionId: undefined } })}>Use no API connection</Button> : null}</Group> : null}
            <Stack gap="xs" mt="sm">{filtered.map((connection) => <UnstyledButton key={connection.id} disabled={readOnly || !connection.ready} aria-pressed={editing.definition.connectionId === connection.id} onClick={() => setEditing({ ...editing, definition: { ...editing.definition, connectionId: connection.id } })} className={`api-flow-connection-choice ${editing.definition.connectionId === connection.id ? 'is-active' : ''}`}><Group wrap="nowrap" justify="space-between"><Group gap="xs" wrap="nowrap"><IconPlugConnected size={18} /><div><Text fw={650} size="sm">{connection.label}</Text><Text size="xs" c="dimmed" style={{ overflowWrap: 'anywhere' }}>{connection.baseUrl}</Text></div></Group>{editing.definition.connectionId === connection.id ? <IconCheck size={17} /> : null}</Group><Badge mt={8} size="xs" color={connection.demo ? 'teal' : connection.ready ? 'blue' : 'gray'} variant="light">{connection.demo ? 'Isolated fixture API' : connection.ready ? 'Managed REST API' : 'Unavailable'}</Badge></UnstyledButton>)}</Stack>
            {!filtered.length ? <Text size="sm" c="dimmed" mt="sm">{connections.length ? 'No connections match your search.' : 'No managed API connections are available.'}</Text> : null}
          </div> : null}
        </Stack></Tabs.Panel>
        <Tabs.Panel value="inputs" pt="md"><Stack gap="md">
          <ObjectFieldsEditor label={editing.kind === 'AGENT' ? 'User input form' : 'Default run inputs'} description={editing.kind === 'AGENT' ? 'Define the fields a user fills in Run / Test. Use message for the main question; add your own text, number or boolean fields. Map them into the agent’s user prompt or context with Use data.' : 'Values can be reviewed or overridden before requesting a run.'} value={inputs} onChange={setInputs} readOnly={readOnly} validateNames max={30} submitted={submitted} emptyText="Add the values a person should provide when running this flow." addLabel={editing.kind === 'AGENT' ? 'Add user input' : 'Add run input'} />
          {editing.kind === 'GENERATE' || generators.length > 0 || generatorMode === 'advanced' ? <section className="flow-field-section"><Group justify="space-between" mb="sm"><Text fw={650} size="sm">Generated fields</Text><SegmentedControl size="xs" aria-label="Generators editor mode" value={generatorMode} data={[{ value: 'fields', label: 'Fields' }, { value: 'advanced', label: 'Advanced JSON' }]} onChange={(mode) => {
            try { if (mode === 'advanced') setGeneratorJson(pretty(readGenerators())); else setGenerators(generatorRows(readGenerators())); setGeneratorMode(mode); setError(null); }
            catch (issue) { setError(issue instanceof Error ? issue.message : 'Correct the generator JSON before changing editors.'); }
          }} /></Group><Text size="xs" c="dimmed" mb="sm">Generate a value for each record and reference it in a node using <Code>{'{{generated.fieldName}}'}</Code>.</Text>
          {editing.kind === 'MINE' ? <Alert color="blue" mb="sm">Mining does not generate replacement values. Leave this section empty.</Alert> : null}
          {editing.kind === 'AGENT' ? <Alert color="blue" mb="sm">Agent conversations use manual inputs and do not generate records. Leave generated fields empty.</Alert> : null}
          {generatorMode === 'advanced' ? <Textarea label="Generators (JSON)" autosize minRows={5} maxRows={15} value={generatorJson} readOnly={readOnly} onChange={(event) => setGeneratorJson(event.currentTarget.value)} className="api-flow-json" spellCheck={false} /> : <Stack gap="sm">{generators.map((generator, index) => {
            const spec = generatorsAvailable.find((item) => item.value === generator.function);
            const update = (patch: Partial<GeneratorDraft>) => setGenerators((current) => current.map((item) => item.id === generator.id ? { ...item, ...patch } : item));
            return <div key={generator.id} className="flow-generator-row"><Group justify="space-between" mb="xs"><Text size="xs" fw={650}>Generated field {index + 1}</Text>{!readOnly ? <ActionIcon variant="subtle" color="gray" aria-label={`Remove generator ${generator.name || index + 1}`} onClick={() => setGenerators((current) => current.filter((item) => item.id !== generator.id))}><IconTrash size={14} /></ActionIcon> : null}</Group><div className="flow-editor-two-cols"><TextInput label="Field name" aria-label={`Generator ${index + 1} field name`} value={generator.name} placeholder="customerName" readOnly={readOnly} error={submitted && !/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(generator.name) ? 'Enter a field name' : undefined} onChange={(event) => update({ name: event.currentTarget.value })} /><Select label="Generate value with" aria-label={`Generator ${index + 1} function`} data={generatorsAvailable.map(({ value, label }) => ({ value, label: `${label} · ${value}` }))} searchable value={generator.function || null} placeholder="Search generators" disabled={readOnly} allowDeselect={false} error={submitted && !spec ? 'Choose a generator' : undefined} onChange={(fn) => update({ function: fn || '', param1: '', param2: '' })} />{spec?.first ? <TextInput label={spec.first} value={generator.param1} readOnly={readOnly} onChange={(event) => update({ param1: event.currentTarget.value })} /> : null}{spec?.second ? <TextInput label={spec.second} value={generator.param2} readOnly={readOnly} onChange={(event) => update({ param2: event.currentTarget.value })} /> : null}</div></div>;
          })}{!generators.length ? <Text size="sm" c="dimmed" className="flow-fields-empty">No generated fields.</Text> : null}{!readOnly ? <Button size="xs" variant="light" leftSection={<IconPlus size={13} />} disabled={editing.kind !== 'GENERATE' || generators.length >= 30} onClick={() => setGenerators((current) => [...current, { id: crypto.randomUUID(), name: '', function: '', param1: '', param2: '' }])}>Add generated field</Button> : null}</Stack>}</section> : null}
        </Stack></Tabs.Panel>
        <Tabs.Panel value="output" pt="md"><Stack gap="md">
          <Text size="sm" c="dimmed">Choose the columns to include in the results and downloads. Use data to map values from completed nodes.</Text>
          <ObjectFieldsEditor label="Output field mappings" description="Every field becomes one output column." nameLabel="Column name" value={output} onChange={setOutput} readOnly={readOnly} options={options} validateNames max={50} submitted={submitted} addLabel="Add output column" emptyText="Add a column and choose the value it should contain." />
        </Stack></Tabs.Panel>
      </Tabs>
      <Group justify="flex-end" className="flow-editor-footer"><Button variant="default" onClick={onClose}>{readOnly ? 'Close' : 'Cancel'}</Button>{!readOnly ? <Button leftSection={<IconCheck size={16} />} onClick={apply}>Apply settings</Button> : null}</Group>
    </Stack>
  </Drawer>;
}
