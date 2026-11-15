'use client';

import { useEffect, useRef, useState } from 'react';
import { Alert, Autocomplete, Badge, Button, Checkbox, CloseButton, Collapse, Drawer, FileButton, Group, Loader, PasswordInput, Select, Stack, Switch, Text, Textarea, Tooltip, UnstyledButton } from '@mantine/core';
import { IconAlertTriangle, IconCheck, IconChevronDown, IconChevronRight, IconFileText, IconPaperclip, IconRobot, IconSend, IconSparkles, IconTopologyComplex } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import type { EntityArchitectureSummary } from '@/features/entity-architecture/types';
import type { FlowConnection, FlowDefinition, FlowDraft, FlowKind } from './types';
import './flow-design-assistant.css';

export type DesignEndpoint = { method: string; path: string; operationId?: string | null; summary?: string | null; parameters: { name: string; in: string; required: boolean; type: string }[]; requestFields: string[]; responseFields: string[] };
export type DesignDocument = { source: string; format: string; title?: string | null; text?: string | null; truncated: boolean; endpoints: DesignEndpoint[] };
export type DesignModelOption = { id: string; label: string; connectionMode: 'NONE' | 'SESSION' | 'CONFIGURED'; providerId: string | null; models: string[]; hosted: boolean; available: boolean; reason: string };
export type DesignDecision = { topic: string; decision: string; reason: string };
export type DesignAgent = { key: string; label: string; role: 'STEP' | 'SPECIALIST'; parent?: string | null; prompt: string; input: Record<string, string>; outputs: Record<string, string>; memoryWindow: number; maxIterations: number; allowWrites: boolean; tools: string[] };
export type DesignProposal = {
  mode: 'NONE' | 'SESSION' | 'CONFIGURED'; reply: string; kind: FlowKind; name: string; description: string; entityId: number | null;
  definition: FlowDefinition; decisions: DesignDecision[]; questions: string[]; agents: DesignAgent[];
  valid: boolean; issues: string[]; warnings: string[]; redactions: number; repaired: boolean; runtimeModel: string;
};
type Turn = { id: number; role: 'user' | 'assistant'; text: string; proposal?: DesignProposal; refine?: boolean; error?: boolean };

const RUNTIME_MODELS: Record<string, string[]> = { groq: ['openai/gpt-oss-20b', 'llama-3.3-70b-versatile'], openai: ['gpt-4.1-mini', 'gpt-4.1'] };
const ACCEPT = '.pdf,.docx,.txt,.md,.csv,.json,.xml,.yaml,.yml';
const message = (issue: unknown) => issue instanceof Error ? issue.message : 'The request could not complete.';

/**
 * "Design with AI" side panel. Proposals are never saved here: the studio opens them as an unsaved
 * draft and the user saves, validates and publishes as usual.
 */
export function FlowDesignAssistant({ opened, studio, draft, connections, readOnly, onClose, onApply }: {
  opened: boolean; studio: 'api' | 'agent'; draft: FlowDraft | null; connections: FlowConnection[]; readOnly: boolean;
  onClose: () => void; onApply: (proposal: DesignProposal, refine: boolean) => Promise<boolean> | boolean;
}) {
  const models = useQuery({ queryKey: ['api-flows', 'design-assistant', 'models'], enabled: opened, staleTime: 60_000, queryFn: () => apiFetch<DesignModelOption[]>('/api/api-flows/design-assistant/models') });
  const architectures = useQuery({ queryKey: ['api-flows', 'entity-architecture-choices'], enabled: opened, staleTime: 30_000, queryFn: () => apiFetch<EntityArchitectureSummary[]>('/api/entity-architectures') });
  const [optionId, setOptionId] = useState<string>('NONE');
  const [model, setModel] = useState('');
  const [apiKey, setApiKey] = useState('');
  const [consent, setConsent] = useState(false);
  const [runtimeProvider, setRuntimeProvider] = useState('groq');
  const [runtimeModel, setRuntimeModel] = useState('openai/gpt-oss-20b');
  const [connectionId, setConnectionId] = useState<string | null>(null);
  const [entityId, setEntityId] = useState<string | null>(null);
  const [optionsOpen, setOptionsOpen] = useState(false);
  const [documents, setDocuments] = useState<DesignDocument[]>([]);
  const [uploading, setUploading] = useState(0);
  const [turns, setTurns] = useState<Turn[]>([]);
  const [text, setText] = useState('');
  const [busy, setBusy] = useState(false);
  const [applied, setApplied] = useState<number | null>(null);
  const hasWorkflow = !!draft && draft.definition.steps.length > 0;
  // Start new by default so a description never silently replaces the workflow that happens to be open.
  const [refine, setRefine] = useState(false);
  const nextId = useRef(1);
  const transcript = useRef<HTMLDivElement>(null);
  useEffect(() => { transcript.current?.scrollTo({ top: transcript.current.scrollHeight, behavior: 'smooth' }); }, [turns, busy]);
  // A different open workflow changes what "refine" refers to.
  const draftIdentity = draft ? `${draft.id ?? 'new'}` : 'none';
  const [seenDraft, setSeenDraft] = useState(draftIdentity);
  if (seenDraft !== draftIdentity) { setSeenDraft(draftIdentity); setRefine(false); }

  const options = models.data || [];
  const option = options.find(item => item.id === optionId) || options[0];
  const mode = option?.connectionMode || 'NONE';
  const modelChoices = option?.models || [];
  const chosenModel = mode === 'SESSION' ? (model || modelChoices[0] || '') : mode === 'CONFIGURED' ? modelChoices[0] || '' : '';
  const needsConsent = mode === 'SESSION' || (mode === 'CONFIGURED' && !!option?.hosted);
  const readyReason = !option ? 'Loading model choices…' : option.available === false ? option.reason || 'This model is not available.'
    : mode === 'SESSION' && !apiKey.trim() ? 'Enter your provider key.' : mode === 'SESSION' && !chosenModel.trim() ? 'Enter a model ID.'
    : needsConsent && !consent ? 'Allow sending the request and document excerpts to the model provider.' : !text.trim() && !documents.length ? 'Describe the workflow or attach a document.' : null;

  const upload = async (files: File[]) => {
    const room = Math.max(0, 6 - documents.length);
    if (files.length > room) setTurns(current => [...current, { id: nextId.current++, role: 'assistant', text: `Only ${room} more document${room === 1 ? '' : 's'} can be attached (6 at most).`, error: true }]);
    for (const file of files.slice(0, room)) {
      setUploading(count => count + 1);
      try {
        const form = new FormData(); form.append('file', file);
        const document = await apiFetch<DesignDocument>('/api/api-flows/design-assistant/documents', { method: 'POST', body: form });
        setDocuments(current => [...current.filter(item => item.source !== document.source), document]);
      } catch (issue) {
        setTurns(current => [...current, { id: nextId.current++, role: 'assistant', text: `${file.name}: ${message(issue)}`, error: true }]);
      } finally { setUploading(count => count - 1); }
    }
  };

  const send = async () => {
    if (busy || readyReason) return;
    const request = text.trim();
    const useCurrent = refine && hasWorkflow && mode !== 'NONE';
    const history = turns.filter(turn => !turn.error).slice(-8).map(turn => ({ role: turn.role, text: turn.role === 'assistant' && turn.proposal ? turn.proposal.reply : turn.text }));
    const id = nextId.current++;
    setTurns(current => [...current, { id, role: 'user', text: request || `Design from ${documents.map(d => d.source).join(', ')}` }]);
    setText(''); setBusy(true);
    try {
      const proposal = await apiPost<DesignProposal>('/api/api-flows/design-assistant/propose', {
        studio, message: request, history,
        documents: documents.map(d => ({ source: d.source, format: d.format, title: d.title, text: d.endpoints.length ? null : d.text, endpoints: d.endpoints })),
        connectionMode: mode, providerId: mode === 'NONE' ? null : option?.providerId, modelId: mode === 'NONE' ? null : chosenModel.trim(),
        apiKey: mode === 'SESSION' ? apiKey.trim() : null, consent: needsConsent ? consent : false,
        runtimeProviderId: runtimeProvider, runtimeModel: runtimeModel.trim() || null,
        connectionId: connectionId || draft?.definition.connectionId || null,
        entityId: entityId ? Number(entityId) : draft?.entityId ?? null,
        kind: useCurrent ? draft!.kind : null, name: useCurrent ? draft!.name : null, description: useCurrent ? draft!.description : null,
        current: useCurrent ? draft!.definition : null
      });
      setTurns(current => [...current, { id: nextId.current++, role: 'assistant', text: proposal.reply, proposal, refine: useCurrent }]);
    } catch (issue) {
      setTurns(current => [...current, { id: nextId.current++, role: 'assistant', text: message(issue), error: true }]);
    } finally { setBusy(false); }
  };

  const apply = async (turn: Turn) => {
    if (!turn.proposal) return;
    // Keep iterating on what was just opened: the next message changes it instead of starting over.
    if (await onApply(turn.proposal, !!turn.refine)) { setApplied(turn.id); setSeenDraft(turn.refine ? draftIdentity : 'new'); setRefine(true); }
  };

  return <Drawer opened={opened} onClose={onClose} position="right" size={500} withOverlay={false} lockScroll={false} trapFocus={false} closeOnClickOutside={false} keepMounted
    className="flow-design-assistant" title={<Group gap={8}><IconSparkles size={18} /><Text fw={750}>Design with AI</Text></Group>}>
    <div className="flow-design-body">
      <section className="flow-design-settings" aria-label="Design assistant settings">
        <Group grow gap="xs" align="flex-start">
          <Select size="xs" label="Designer" data={options.map(item => ({ value: item.id, label: item.label, disabled: item.available === false }))} value={option?.id || null} allowDeselect={false}
            onChange={value => { setOptionId(value || 'NONE'); setModel(''); setConsent(false); }} rightSection={models.isFetching ? <Loader size={12} /> : undefined} />
          {mode === 'SESSION' ? <Autocomplete size="xs" label="Model" placeholder={modelChoices[0]} data={modelChoices} value={model} onChange={setModel} /> : null}
        </Group>
        {mode === 'SESSION' ? <PasswordInput size="xs" mt={6} label={`${option?.label.split(' · ')[0]} key`} description="Used for this request only. Not stored or saved with the workflow." value={apiKey} onChange={event => setApiKey(event.currentTarget.value)} autoComplete="off" /> : null}
        {option?.reason ? <Text size="xs" c="dimmed" mt={4}>{option.reason}</Text> : null}
        {needsConsent ? <Checkbox size="xs" mt={8} checked={consent} onChange={event => setConsent(event.currentTarget.checked)} label="Send my request, document excerpts and the endpoint list to this provider. Emails, card numbers, keys and similar values are removed first." /> : null}
        <UnstyledButton className="flow-design-options-toggle" onClick={() => setOptionsOpen(!optionsOpen)} aria-expanded={optionsOpen}>{optionsOpen ? <IconChevronDown size={14} /> : <IconChevronRight size={14} />}<Text size="xs" fw={650}>Workflow options</Text><Text size="xs" c="dimmed">Agents run on {runtimeProvider}: {runtimeModel || '—'}</Text></UnstyledButton>
        <Collapse in={optionsOpen}><Stack gap={6} pt={4}>
          <Group grow gap="xs">
            <Select size="xs" label="Agent model provider" data={[{ value: 'groq', label: 'Groq' }, { value: 'openai', label: 'OpenAI' }]} value={runtimeProvider} allowDeselect={false} onChange={value => { setRuntimeProvider(value || 'groq'); setRuntimeModel(RUNTIME_MODELS[value || 'groq'][0]); }} />
            <Autocomplete size="xs" label="Agent model" data={RUNTIME_MODELS[runtimeProvider]} value={runtimeModel} onChange={setRuntimeModel} />
          </Group>
          <Select size="xs" label="API connection" placeholder="Let the designer choose" clearable data={connections.map(c => ({ value: c.id, label: c.label + (c.demo ? ' · demo' : '') }))} value={connectionId} onChange={setConnectionId} />
          <Select size="xs" label="Entity Architecture" placeholder="Let the designer decide" clearable searchable data={(architectures.data || []).map(a => ({ value: String(a.entityId), label: a.name }))} value={entityId} onChange={setEntityId} nothingFoundMessage="No accessible architectures" />
          <Text size="xs" c="dimmed">Agents in the proposal use this model. You enter its key when you run the workflow.</Text>
        </Stack></Collapse>
      </section>

      <div className="flow-design-transcript" ref={transcript} aria-live="polite">
        {!turns.length ? <div className="flow-design-intro">
          <IconRobot size={28} stroke={1.4} />
          <Text fw={650}>Describe what the workflow should do</Text>
          <Text size="sm" c="dimmed">{studio === 'agent'
            ? 'For example: "A support agent that looks up the customer and their cards, checks the refund policy document, and asks a reviewer agent to approve refunds over 500."'
            : 'For example: "Create a customer, open an account for them and issue a card. Use the attached OpenAPI file."'}</Text>
          <Text size="xs" c="dimmed">Attach requirement notes (PDF, Word, text) or API descriptions (OpenAPI, Swagger, Postman). The designer decides on agents, prompts, input and output mapping, memory, tools and the Entity Architecture link, and explains each choice.</Text>
        </div> : null}
        {turns.map(turn => turn.role === 'user'
          ? <div key={turn.id} className="flow-design-turn is-user"><Text size="sm" style={{ whiteSpace: 'pre-wrap' }}>{turn.text}</Text></div>
          : turn.error ? <Alert key={turn.id} color="red" variant="light" className="flow-design-turn" icon={<IconAlertTriangle size={16} />}>{turn.text}</Alert>
          : <ProposalCard key={turn.id} turn={turn} applied={applied === turn.id} readOnly={readOnly} onApply={() => void apply(turn)} />)}
        {busy ? <Group gap={8} className="flow-design-turn"><Loader size="xs" /><Text size="sm" c="dimmed">{mode === 'NONE' ? 'Building a starter draft…' : 'Designing… this can take up to a minute.'}</Text></Group> : null}
      </div>

      <section className="flow-design-composer" aria-label="Message the design assistant">
        {documents.length || uploading ? <Group gap={6} mb={6}>{documents.map(d => <Badge key={d.source} variant="light" color={d.endpoints.length ? 'grape' : 'gray'} leftSection={<IconFileText size={12} />} rightSection={<CloseButton size="xs" aria-label={`Remove ${d.source}`} onClick={() => setDocuments(current => current.filter(item => item.source !== d.source))} />}
          title={d.endpoints.length ? `${d.format.replace('_', ' ')} · ${d.endpoints.length} endpoints${d.truncated ? ' (first 80)' : ''}` : d.truncated ? 'Long document: the first part is used' : 'Text document'}>{d.source}{d.endpoints.length ? ` · ${d.endpoints.length} endpoints` : ''}</Badge>)}{uploading ? <Loader size="xs" /> : null}</Group> : null}
        {hasWorkflow && mode !== 'NONE' ? <Switch size="xs" mb={6} checked={refine} onChange={event => setRefine(event.currentTarget.checked)} label={refine ? `Change the open workflow (${draft?.name || 'untitled'})` : `Design a new workflow (turn on to change ${draft?.name || 'the open workflow'})`} /> : null}
        <Textarea aria-label="Describe the workflow" placeholder={refine && hasWorkflow && mode !== 'NONE' ? 'Ask for a change, e.g. "add a reviewer agent and loop until it approves"' : 'Describe the workflow you need…'} autosize minRows={2} maxRows={8} maxLength={6000}
          value={text} onChange={event => setText(event.currentTarget.value)} onKeyDown={event => { if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) { event.preventDefault(); void send(); } }} />
        <Group justify="space-between" mt={6}>
          <FileButton multiple accept={ACCEPT} onChange={files => void upload(files)}>{props => <Button {...props} size="xs" variant="subtle" leftSection={<IconPaperclip size={14} />} disabled={busy || documents.length >= 6}>Attach</Button>}</FileButton>
          <Tooltip label={readyReason} disabled={!readyReason || busy}><span><Button size="xs" leftSection={<IconSend size={14} />} loading={busy} disabled={!!readyReason} onClick={() => void send()}>{mode === 'NONE' ? 'Build draft' : 'Send'}</Button></span></Tooltip>
        </Group>
      </section>
    </div>
  </Drawer>;
}

function ProposalCard({ turn, applied, readOnly, onApply }: { turn: Turn; applied: boolean; readOnly: boolean; onApply: () => void }) {
  const p = turn.proposal!;
  const [details, setDetails] = useState(false);
  const steps = p.definition.steps.length;
  return <article className="flow-design-turn is-assistant" aria-label="Workflow proposal">
    <Text size="sm" style={{ whiteSpace: 'pre-wrap' }}>{p.reply}</Text>
    <Group gap={6} mt={8}>
      <Badge size="xs" variant="light" color="grape">{p.kind === 'AGENT' ? 'Agent workflow' : p.kind === 'MINE' ? 'Mine data' : 'Generate data'}</Badge>
      <Badge size="xs" variant="outline" color="gray">{steps} step{steps === 1 ? '' : 's'}{p.agents.length ? ` · ${p.agents.length} agent${p.agents.length === 1 ? '' : 's'}` : ''}</Badge>
      {p.entityId ? <Badge size="xs" variant="outline" color="blue" leftSection={<IconTopologyComplex size={11} />}>Entity #{p.entityId}</Badge> : null}
      <Badge size="xs" color={p.valid ? 'teal' : 'orange'} leftSection={p.valid ? <IconCheck size={11} /> : <IconAlertTriangle size={11} />}>{p.valid ? 'Checks passed' : 'Needs fixes'}</Badge>
      {p.mode === 'NONE' ? <Badge size="xs" variant="light" color="gray">No AI</Badge> : null}
    </Group>
    {!p.valid && p.issues.length ? <Alert color="orange" variant="light" mt={8} p="xs"><Text size="xs">{p.issues[0]}</Text><Text size="xs" c="dimmed" mt={2}>You can open it anyway and fix this on the canvas, or ask for a change.</Text></Alert> : null}
    {p.decisions.length ? <div className="flow-design-section"><Text size="xs" fw={700} c="dimmed" tt="uppercase">Why it looks like this</Text>
      <ul className="flow-design-decisions">{p.decisions.map((d, i) => <li key={i}><Text size="xs"><b>{d.topic}:</b> {d.decision}</Text>{d.reason ? <Text size="xs" c="dimmed">{d.reason}</Text> : null}</li>)}</ul></div> : null}
    {p.agents.length ? <div className="flow-design-section"><Text size="xs" fw={700} c="dimmed" tt="uppercase">Agents</Text>
      <Stack gap={6} mt={4}>{p.agents.map(agent => <AgentCard key={agent.key} agent={agent} />)}</Stack></div> : null}
    {p.questions.length ? <div className="flow-design-section"><Text size="xs" fw={700} c="dimmed" tt="uppercase">Please confirm</Text>
      <ul className="flow-design-decisions">{p.questions.map((q, i) => <li key={i}><Text size="xs">{q}</Text></li>)}</ul></div> : null}
    {p.warnings.length || p.redactions ? <>
      <UnstyledButton className="flow-design-options-toggle" onClick={() => setDetails(!details)} aria-expanded={details}>{details ? <IconChevronDown size={13} /> : <IconChevronRight size={13} />}<Text size="xs" c="dimmed">{p.warnings.length} adjustment{p.warnings.length === 1 ? '' : 's'}{p.redactions ? ` · ${p.redactions} value${p.redactions === 1 ? '' : 's'} removed before sending` : ''}{p.repaired ? ' · corrected once' : ''}</Text></UnstyledButton>
      <Collapse in={details}><ul className="flow-design-decisions">{p.warnings.map((w, i) => <li key={i}><Text size="xs" c="dimmed">{w}</Text></li>)}</ul></Collapse>
    </> : null}
    <Group justify="space-between" mt={10}>
      <Text size="xs" c="dimmed">{turn.refine ? 'Replaces the open workflow (unsaved)' : 'Opens as a new unsaved draft'}</Text>
      <Button size="xs" variant={applied ? 'light' : 'filled'} color={applied ? 'teal' : undefined} leftSection={applied ? <IconCheck size={14} /> : <IconTopologyComplex size={14} />} disabled={readOnly && !!turn.refine} onClick={onApply}>{applied ? 'Opened on canvas' : 'Open on canvas'}</Button>
    </Group>
  </article>;
}

function AgentCard({ agent }: { agent: DesignAgent }) {
  const [open, setOpen] = useState(false);
  return <div className="flow-design-agent">
    <UnstyledButton className="flow-design-agent-head" onClick={() => setOpen(!open)} aria-expanded={open}>
      {open ? <IconChevronDown size={13} /> : <IconChevronRight size={13} />}
      <Text size="sm" fw={650}>{agent.label}</Text>
      <Badge size="xs" variant="light" color={agent.role === 'STEP' ? 'violet' : 'cyan'}>{agent.role === 'STEP' ? 'Step' : `Specialist of ${agent.parent}`}</Badge>
      {agent.memoryWindow ? <Badge size="xs" variant="outline">Memory {agent.memoryWindow}</Badge> : null}
      {agent.tools.length ? <Badge size="xs" variant="outline">{agent.tools.length} tool{agent.tools.length === 1 ? '' : 's'}</Badge> : null}
      {agent.allowWrites ? <Badge size="xs" color="red" variant="light">Writes</Badge> : null}
    </UnstyledButton>
    <Collapse in={open}><div className="flow-design-agent-body">
      <Text size="xs" fw={650}>System prompt</Text>
      <Text size="xs" className="flow-design-prompt">{agent.prompt}</Text>
      <Text size="xs" fw={650} mt={6}>User prompt (input mapping)</Text>
      <dl className="flow-design-mapping">{Object.entries(agent.input).map(([field, binding]) => <div key={field}><dt>{field}</dt><dd>{binding}</dd></div>)}</dl>
      <Text size="xs" fw={650} mt={6}>Returns</Text>
      <Text size="xs" c="dimmed">{Object.entries(agent.outputs).map(([field, type]) => `${field}: ${type}`).join(' · ')}</Text>
      {agent.tools.length ? <><Text size="xs" fw={650} mt={6}>Tools</Text><Text size="xs" c="dimmed">{agent.tools.join(' · ')}</Text></> : null}
      <Text size="xs" c="dimmed" mt={6}>Up to {agent.maxIterations} model turn{agent.maxIterations === 1 ? '' : 's'}{agent.memoryWindow ? ` · remembers ${agent.memoryWindow} earlier turn${agent.memoryWindow === 1 ? '' : 's'}` : ' · no memory'}</Text>
    </div></Collapse>
  </div>;
}
