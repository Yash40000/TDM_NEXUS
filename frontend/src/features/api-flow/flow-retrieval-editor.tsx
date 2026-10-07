'use client';

import { useState } from 'react';
import { Alert, Button, Drawer, Group, NumberInput, Stack, Text, TextInput } from '@mantine/core';
import { BindingPicker, bindingOptions } from './flow-editor-fields';
import type { FlowDefinition, RetrievalFlowStep, RunEvidence } from './types';

export function FlowRetrievalEditor({ step, index, definition, evidence, readOnly, onClose, onApply, onRemove }: {
  step: RetrievalFlowStep; index: number; definition?: FlowDefinition; evidence?: RunEvidence[]; readOnly: boolean;
  onClose: () => void; onApply: (step: RetrievalFlowStep) => void; onRemove: () => void;
}) {
  const [draft, setDraft] = useState(step);
  const [error, setError] = useState('');
  const options = bindingOptions(definition, index, evidence);
  const apply = () => {
    if (!draft.label.trim() || !draft.query.trim()) return setError('Enter a node label and retrieval query.');
    if (draft.source !== 'ENTITY' && !/^\{\{\s*(input|steps)\.[A-Za-z0-9_.]+\s*}}$/.test(draft.documents)) return setError('Use a data binding for documents, for example {{input.documents}} or {{steps.request_1.items}}.');
    if (![draft.textPath, draft.sourcePath].every((path) => /^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)*$/.test(path))) return setError('Use dot-separated text and source field names.');
    onApply(draft);
  };
  return <Drawer opened onClose={onClose} position="right" size={600} className="flow-node-editor" title="Retrieve knowledge · RAG">
    <Stack gap="md">
      {error ? <Alert color="red">{error}</Alert> : null}
      <TextInput label="Node label" value={draft.label} readOnly={readOnly} onChange={(e) => setDraft({ ...draft, label: e.currentTarget.value })} />
      <Text fw={600}>Knowledge source</Text>
      <Group grow>{([{ value: 'DOCUMENTS', label: 'Documents' }, { value: 'ENTITY', label: 'TDM Nexus metadata' }, { value: 'API', label: 'API / vector search' }] as const).map((source) => <Button key={source.value} variant={draft.source === source.value ? 'filled' : 'default'} disabled={readOnly} aria-pressed={draft.source === source.value} onClick={() => setDraft({ ...draft, source: source.value })}>{source.label}</Button>)}</Group>
      <Text size="sm" c="dimmed">{draft.source === 'DOCUMENTS' ? 'Declare a documents text input in Start. At run time, paste text or upload a PDF/text document. Contents belong to the encrypted run, not the saved workflow.' : draft.source === 'ENTITY' ? 'Search table and column metadata from the published Entity Architecture linked in Flow settings. Access and the frozen version are checked at execution. No source rows or masking settings are exposed.' : 'Connect an HTTP node to your managed search API first. Bind its returned document array here. The HTTP node owns the query, authentication and vector-search options; retrieval does not invent endpoints or fetch arbitrary URLs.'}</Text>
      <Group justify="space-between"><Text size="sm" fw={500}>Search query</Text><BindingPicker options={options} label="Retrieval query" disabled={readOnly} onPick={(query) => setDraft({ ...draft, query })} /></Group>
      <TextInput aria-label="Retrieval query" value={draft.query} readOnly={readOnly} onChange={(e) => setDraft({ ...draft, query: e.currentTarget.value })} />
      {draft.source !== 'ENTITY' ? <>
        <Group justify="space-between"><Text size="sm" fw={500}>Documents binding</Text><BindingPicker options={options} label="Retrieval documents" disabled={readOnly} onPick={(documents) => setDraft({ ...draft, documents })} /></Group>
        <TextInput aria-label="Documents binding" value={draft.documents} readOnly={readOnly} placeholder="{{steps.request_1.items}}" onChange={(e) => setDraft({ ...draft, documents: e.currentTarget.value })} />
        <Group grow><TextInput label="Document text field" value={draft.textPath} readOnly={readOnly} onChange={(e) => setDraft({ ...draft, textPath: e.currentTarget.value })} /><TextInput label="Source reference field" value={draft.sourcePath} readOnly={readOnly} onChange={(e) => setDraft({ ...draft, sourcePath: e.currentTarget.value })} /></Group>
      </> : null}
      <NumberInput label="Maximum evidence passages" min={1} max={8} allowDecimal={false} value={draft.topK} disabled={readOnly} onChange={(value) => setDraft({ ...draft, topK: Number(value) })} />
      <Alert color="teal" title="Connect evidence to your agent">Map <code>{`{{steps.${draft.key}.context}}`}</code> to the next agent’s input and ask it to cite [R1], [R2], etc. Check <code>needsReview</code> with a Condition node to route empty results to review. Retrieval uses local keyword ranking, not embeddings; passages remain untrusted data.</Alert>
      <Text size="xs" c="dimmed">Outputs: context, citations, count, needsReview. No match returns empty evidence—not a fabricated answer. API responses are bounded to 100 documents / 100 KB. Python export uses the same ranking; linked metadata requires a separately supplied authorized snapshot.</Text>
      <Group justify="space-between">{!readOnly ? <><Button variant="subtle" color="red" onClick={onRemove}>Remove node</Button><Button onClick={apply}>Apply node</Button></> : <Button onClick={onClose}>Close node</Button>}</Group>
    </Stack>
  </Drawer>;
}
