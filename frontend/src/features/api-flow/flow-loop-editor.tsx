'use client';
import { useState } from 'react';
import { Alert, Button, Checkbox, Drawer, Group, NumberInput, Select, Stack, Text, TextInput } from '@mantine/core';
import { IconRepeat } from '@tabler/icons-react';
import { ValueField, bindingOptions, readValue, valueDraft } from './flow-editor-fields';
import type { FlowDefinition, LoopFlowStep, RunEvidence } from './types';
export function FlowLoopEditor({ step, index, definition, evidence, readOnly, onClose, onApply, onRemove }: {
  step: LoopFlowStep; index: number; definition?: FlowDefinition; evidence?: RunEvidence[]; readOnly: boolean; onClose: () => void; onApply: (step: LoopFlowStep) => void; onRemove: () => void;
}) {
  const [editing, setEditing] = useState(step), [left, setLeft] = useState(valueDraft(step.condition.left)), [right, setRight] = useState(valueDraft(step.condition.right ?? true)), [error, setError] = useState('');
  const options = bindingOptions(definition, index, evidence);
  const [feedback, setFeedback] = useState(valueDraft(step.feedback ?? ''));
  return <Drawer opened onClose={onClose} position="right" size={620} className="flow-node-editor" title={<Group><IconRepeat /><Text fw={700}>Repeat until</Text></Group>}><Stack>
    <TextInput label="Node name" value={editing.label} readOnly={readOnly} onChange={event => setEditing({ ...editing, label: event.currentTarget.value })} />
    <Text size="sm">The body runs first. When this condition is true, continue through Next. Otherwise follow Repeat back to the start of the region. Connect that return path on the canvas.</Text>
    <ValueField label="Stop when" value={left} onChange={setLeft} readOnly={readOnly} options={options} />
    <Select label="Comparison" searchable allowDeselect={false} disabled={readOnly} value={editing.condition.operator} data={[{ value: 'EQUALS', label: 'Equals' }, { value: 'NOT_EQUALS', label: 'Does not equal' }, { value: 'GREATER_THAN', label: 'Greater than' }, { value: 'LESS_THAN', label: 'Less than' }, { value: 'IS_EMPTY', label: 'Is empty' }]} onChange={value => setEditing({ ...editing, condition: { ...editing.condition, operator: value as LoopFlowStep['condition']['operator'] } })} />
    {editing.condition.operator !== 'IS_EMPTY' ? <ValueField label="Expected value" value={right} onChange={setRight} readOnly={readOnly} options={options} /> : null}
    <NumberInput label="Maximum body executions" min={1} max={8} allowDecimal={false} disabled={readOnly} value={editing.maxIterations} onChange={value => setEditing({ ...editing, maxIterations: Number(value) })} />
    <ValueField label="Feedback for the next round (optional text)" value={feedback} onChange={setFeedback} readOnly={readOnly} options={options} />
    <Text size="xs" c="dimmed">Agents inside this repeat region can use Loop feedback and Loop round as input values. The first round starts with empty feedback.</Text>
    <Checkbox label="Explicitly allow repeated write operations in this region" checked={editing.allowWrites} disabled={readOnly} onChange={event => setEditing({ ...editing, allowWrites: event.currentTarget.checked })} />
    <Alert color={editing.allowWrites ? 'orange' : 'blue'}>If the limit is reached before the condition is satisfied, the run stops for review. Completed API effects are not rolled back. Model/tool and time budgets still apply. One repeat region per workflow; nested loops are not enabled.</Alert>
    {error ? <Alert color="red">{error}</Alert> : null}
    <Group justify="space-between"><Button variant="subtle" color="red" disabled={readOnly} onClick={onRemove}>Remove loop</Button><Button disabled={readOnly} onClick={() => { try { const carry = readValue(feedback, 'Loop feedback'); if (typeof carry !== 'string') throw new Error('Feedback must be text or a binding to text.'); onApply({ ...editing, feedback: carry, condition: { ...editing.condition, left: readValue(left, 'Stop condition'), ...(editing.condition.operator !== 'IS_EMPTY' ? { right: readValue(right, 'Expected value') } : {}) } }); } catch (issue) { setError(issue instanceof Error ? issue.message : 'Invalid condition'); } }}>Apply loop</Button></Group>
  </Stack></Drawer>;
}
