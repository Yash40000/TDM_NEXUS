'use client';
import { useState } from 'react';
import { Badge, Button, Group, Select, Stack, Text, Textarea } from '@mantine/core';
import { IconMessage, IconPlayerPlay, IconPlus } from '@tabler/icons-react';
import { useQueries } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import { runKey } from './flow-runs-workspace';
import { FlowChildExtracts } from './flow-child-extracts';
import type { FlowDefinition, FlowRun, Json } from './types';

function Values({ value }: { value?: Json }) {
  if (value == null) return <Text size="sm" c="dimmed">No recorded value</Text>;
  if (Array.isArray(value)) return <Stack gap={4}>{value.slice(0, 20).map((item, index) => <Values key={index} value={item} />)}</Stack>;
  if (typeof value === 'object') return <dl className="flow-chat-values">{Object.entries(value).map(([key, item]) => <div key={key}><dt>{key}</dt><dd><Values value={item} /></dd></div>)}</dl>;
  return <Text size="sm" style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{String(value)}</Text>;
}

export function FlowLiveChat({ definition, runIds, activeRun, disabledReason, hidden = false, onSend, onNewChat, onClose, onInspect }: {
  definition: FlowDefinition; runIds: string[]; activeRun?: FlowRun; disabledReason?: string; hidden?: boolean;
  onSend: (message: string, field: string, previousRunId: string | null) => void; onNewChat: () => void; onClose: () => void; onInspect: (key: string) => void;
}) {
  const fields = Object.entries(definition.inputs).filter(([, value]) => typeof value === 'string').map(([key]) => key);
  const [selectedField, setField] = useState('message');
  // Inputs can be added or renamed after chat opens. Never retain a stale binding.
  const field = fields.includes(selectedField) ? selectedField : fields[0] || '';
  const [message, setMessage] = useState('');
  const [showTrace, setShowTrace] = useState(true);
  const queries = useQueries({ queries: runIds.map(id => ({ queryKey: runKey(id), queryFn: () => apiFetch<FlowRun>(`/api/api-flows/runs/${id}`), refetchInterval: (query: { state: { data?: FlowRun } }) => query.state.data?.status === 'RUNNING' ? 2000 : false })) });
  const runs = queries.map(query => query.data).filter((run): run is FlowRun => !!run);
  const last = runs.at(-1);
  const pending = last && !['COMPLETED', 'NEEDS_REVIEW', 'FAILED', 'CANCELLED', 'EXPIRED'].includes(last.status);
  const trace = activeRun && runIds.includes(activeRun.id) ? activeRun : last;
  const hasMemory = definition.resources?.some(resource => resource.kind === 'MEMORY' && definition.attachments?.some(edge => edge.source === resource.key));
  const send = () => { if (!message.trim() || !field || disabledReason || pending) return; onSend(message.trim(), field, hasMemory && last && ['COMPLETED', 'NEEDS_REVIEW'].includes(last.status) ? last.id : null); setMessage(''); };
  return <section className="flow-live-chat" hidden={hidden} aria-label="Workflow live chat">
    <div className="flow-chat-header"><span className="flow-chat-heading" title={hasMemory ? 'Bounded conversation memory' : 'Independent turns'}><IconMessage size={16} />Test chat</span>
      {fields.length > 1 ? <Select aria-label="Message input" size="xs" searchable data={fields} value={field} allowDeselect={false} onChange={value => setField(value || '')} /> : null}
      <div className="flow-chat-actions"><Button size="compact-xs" variant="subtle" aria-pressed={showTrace} onClick={() => setShowTrace(!showTrace)}>{showTrace ? 'Hide activity' : 'Show activity'}</Button><Button size="compact-xs" variant="subtle" leftSection={<IconPlus size={12} />} disabled={!!pending} onClick={() => { setMessage(''); onNewChat(); }}>New chat</Button><Button size="compact-xs" variant="subtle" onClick={onClose}>Hide chat</Button></div></div>
    <div className="flow-chat-columns"><div><div className="flow-chat-transcript" aria-live="polite">{!runs.length ? <Text c="dimmed" size="sm">Send a message to test this published workflow. Model and tool activity will appear beside the conversation and on the canvas.</Text> : runs.map(run => <section key={run.id} className="flow-chat-turn"><Text size="xs" c="dimmed">You</Text><Values value={run.inputs[field]} /><Group mt="md" mb="xs"><Text size="xs" fw={700}>Workflow</Text><Badge size="xs" color={run.status === 'COMPLETED' ? 'teal' : 'orange'}>{run.status}</Badge></Group>{run.rows?.length ? <Values value={run.rows} /> : run.status === 'RUNNING' ? <Text size="sm">Executing connected nodes…</Text> : <Text size="sm" c="dimmed">{run.message || 'Complete the run launch to receive a response.'}</Text>}<FlowChildExtracts run={run} /></section>)}</div>
    <div className="flow-chat-composer"><Textarea aria-label="Chat message" aria-describedby="flow-chat-send-hint" placeholder="Type your request…" minRows={2} maxLength={8000} value={message} onChange={event => setMessage(event.currentTarget.value)} onKeyDown={event => { if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) { event.preventDefault(); send(); } }} />
    <Button size="xs" leftSection={<IconPlayerPlay size={14} />} disabled={!message.trim() || !field || !!disabledReason || !!pending} onClick={send}>Send & test</Button></div>
    <Text id="flow-chat-send-hint" className="flow-chat-send-hint" size="xs" c="dimmed" title={!field ? 'Add a text input on Start before sending.' : disabledReason || undefined}>{!field ? 'Add a text input on Start before sending.' : disabledReason || (pending ? 'You can draft the next message while this run finishes.' : 'Ctrl/⌘ + Enter to send · Keys entered at launch')}</Text></div>
    {showTrace ? <aside className="flow-chat-trace" aria-label="Live execution"><Text fw={650} size="xs" mb={4}>Live execution</Text>{!trace?.steps?.length ? <Text c="dimmed" size="xs">Waiting for recorded activity</Text> : trace.steps.map((event, index) => <button type="button" key={`${event.stepKey}-${index}`} className={`flow-chat-trace-event ${/FAILED|ERROR|UNKNOWN|RECOVERY/.test(event.status) ? 'is-failed' : ''}`} style={{ marginLeft: event.parentStepKey ? 12 : 0 }} onClick={() => onInspect(event.parentStepKey || event.stepKey)}><Group justify="space-between"><Text fw={650} size="xs">{event.label || event.stepKey}</Text><Badge size="xs" color={/FAILED|ERROR|UNKNOWN|RECOVERY/.test(event.status) ? 'red' : event.status === 'PASSED' ? 'teal' : 'orange'}>{event.status}</Badge></Group><Text size="xs" c="dimmed">{event.type} {event.parentStepKey ? `· ${event.parentStepKey}` : ''} {event.durationMs ? `· ${event.durationMs} ms` : ''}</Text></button>)}</aside> : null}</div>
  </section>;
}
