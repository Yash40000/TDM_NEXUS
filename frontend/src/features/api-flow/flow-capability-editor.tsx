'use client';

import { useState } from 'react';
import { Alert, Autocomplete, Button, Drawer, Group, MultiSelect, NumberInput, Select, Stack, Text, TextInput } from '@mantine/core';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import { AgentToolEditor, FlowAgentEditor } from './flow-agent-editor';
import { configuredAgent } from './flow-attachments';
import type { AgentProvider, AgentTool, AiAgentFlowStep, ApiFlow, FlowCapability, FlowDefinition, Json, RunEvidence } from './types';

export function FlowCapabilityEditor({ resource, definition, evidence, readOnly, onClose, onApply, onRemove }: {
  resource: FlowCapability; definition: FlowDefinition; evidence?: RunEvidence[]; readOnly: boolean;
  onClose: () => void; onApply: (resource: FlowCapability) => void; onRemove: () => void;
}) {
  const [editing, setEditing] = useState(() => structuredClone(resource));
  const providers = useQuery({ queryKey: ['api-flows', 'agent-providers'], queryFn: () => apiFetch<{ providers: AgentProvider[] }>('/api/api-flows/agent-providers'), enabled: resource.kind === 'MODEL' });
  const config = editing.config;
  const nativeTool = resource.kind === 'ARCHITECTURE_TOOL' || resource.kind === 'SAVED_FLOW_TOOL';
  const savedFlows = useQuery({ queryKey: ['api-flows', 'native-tool-choices'], queryFn: () => apiFetch<ApiFlow[]>('/api/api-flows'), enabled: nativeTool });
  const patch = (value: Record<string, Json>) => setEditing({ ...editing, config: { ...config, ...value } });
  if (resource.kind === 'AGENT') {
    const agent = configuredAgent(definition, { ...resource.config, key: resource.key, label: resource.label, type: 'AI_AGENT' } as AiAgentFlowStep);
    const localDefinition = { ...definition, inputs: { request: '' }, steps: [agent], graph: undefined };
    return <FlowAgentEditor step={agent} index={0} definition={localDefinition} evidence={evidence} readOnly={readOnly} onClose={onClose} onRemove={onRemove} onApply={value => onApply({ ...resource, label: value.label, config: { ...value, description: resource.config.description || `Delegate a request to ${value.label}` } as unknown as Record<string, Json> })} />;
  }
  const provider = providers.data?.providers.find(item => item.id === config.providerId);
  return <Drawer opened onClose={onClose} position="right" size={600} title={nativeTool ? resource.label : resource.kind === 'MODEL' ? 'Chat model' : resource.kind === 'MEMORY' ? 'Conversation memory' : resource.kind === 'DOCUMENT_TOOL' ? 'Document knowledge' : 'HTTP tool'} className="flow-node-editor">
    <Stack gap="lg">
      <TextInput label="Node name" value={editing.label} readOnly={readOnly} onChange={event => setEditing({ ...editing, label: event.currentTarget.value })} />
      {nativeTool ? <>
        <Text size="sm">Choose the published mining flows this agent may use. Discovery searches their linked architectures; execution uses their saved API steps. Writes and nested agent flows are blocked.</Text>
        {savedFlows.isError ? <Alert color="red">Unable to load saved flows. Try again after checking your connection.</Alert> : null}
        <MultiSelect label="Search approved flows" placeholder={savedFlows.isLoading ? 'Loading flows...' : 'Type a flow or architecture name'} searchable clearable maxValues={8} disabled={readOnly || savedFlows.isLoading}
          data={(savedFlows.data || []).filter(flow => flow.kind === 'MINE' && flow.status === 'PUBLISHED' && !!flow.entityId).map(flow => ({ value: flow.id, label: `${flow.name} · Entity #${flow.entityId}` }))}
          value={Array.isArray(config.flowIds) ? config.flowIds.map(String) : []} onChange={flowIds => patch({ flowIds })} nothingFoundMessage="No published architecture-linked mining flows" />
        <NumberInput label="Maximum records per child flow" min={1} max={100} allowDecimal={false} value={Number(config.maxRecords || 100)} disabled={readOnly} onChange={value => patch({ maxRecords: Number(value) })} />
        <TextInput label="When should the agent use this tool?" value={String(config.description || '')} readOnly={readOnly} onChange={event => patch({ description: event.currentTarget.value })} />
        <Text size="xs" c="dimmed">Versions and connection scope are frozen before approval. Each parent may run up to four children and request at most 100 records total. Extracts stay in TDM Nexus; only metadata and execution summaries reach the model. Standalone Python export is not yet supported for these TDM Nexus tools.</Text>
      </> : resource.kind === 'MODEL' ? <>
        <Select label="Search provider" searchable allowDeselect={false} data={(providers.data?.providers || [{ id: 'groq', label: 'Groq' }, { id: 'openai', label: 'OpenAI' }]).map(item => ({ value: item.id, label: item.label }))} value={String(config.providerId || 'groq')} disabled={readOnly} onChange={value => patch({ providerId: value || 'groq', model: '' })} />
        <Autocomplete label="Model ID" placeholder="Search presets or enter model ID" data={provider?.models || []} value={String(config.model || '')} readOnly={readOnly} onChange={model => patch({ model })} />
        <Alert color="blue">Enter your API key only when launching. Credentials are never saved in this node or downloaded code.</Alert>
      </> : resource.kind === 'MEMORY' ? <>
        <NumberInput label="Previous exchanges" description="Per connected agent" min={1} max={6} allowDecimal={false} value={Number(config.window || 3)} disabled={readOnly} onChange={value => patch({ window: Number(value) })} />
        <Text size="sm">Continue a chat to include bounded input and output from earlier successful turns. History is limited to the same user, flow and published version within 24 hours. New chat starts without prior memory.</Text>
      </> : resource.kind === 'DOCUMENT_TOOL' ? <>
        <Alert color="blue">Upload your .md or text document in Run / Test → Documents. The agent searches it only when needed; file contents are not saved in this tool or treated as system instructions.</Alert>
        <Select label="Document input" searchable allowDeselect={false} data={Object.entries(definition.inputs).filter(([,value]) => typeof value === 'string').map(([name]) => name)} value={String(config.documentInput || 'documents')} disabled={readOnly} onChange={value => value && patch({ documentInput: value })} />
        <TextInput label="When should the agent use this knowledge?" value={String(config.description || '')} readOnly={readOnly} onChange={event => patch({ description: event.currentTarget.value })} />
        <NumberInput label="Maximum matching passages" min={1} max={3} allowDecimal={false} value={Number(config.topK || 2)} disabled={readOnly} onChange={value => patch({ topK: Number(value) })} />
        <Text size="xs" c="dimmed">Local keyword retrieval, with source references. No match returns empty evidence. Only retrieved passages may be sent to the model, subject to data-sharing consent and privacy checks.</Text>
      </> : <AgentToolEditor tool={{ ...config, key: resource.key, label: editing.label } as unknown as AgentTool} definition={definition} readOnly={readOnly} onCancel={onClose} onApply={tool => onApply({ ...editing, label: tool.label, config: tool as unknown as Record<string, Json> })} />}
      <Group justify="space-between"><Button color="red" variant="subtle" disabled={readOnly} onClick={onRemove}>Remove node</Button>{resource.kind !== 'HTTP_TOOL' ? <Button disabled={readOnly || !editing.label.trim() || (resource.kind === 'MODEL' && !String(config.model || '').trim())} onClick={() => onApply(editing)}>Apply changes</Button> : null}</Group>
    </Stack>
  </Drawer>;
}
