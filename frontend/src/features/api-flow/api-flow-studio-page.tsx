'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Drawer, Group, Loader, Modal, NumberInput, Stack, Tabs, Text, TextInput, Tooltip, UnstyledButton } from '@mantine/core';
import { IconApi, IconArrowRight, IconCheck, IconDownload, IconEdit, IconExternalLink, IconFlask, IconFolder, IconLock, IconPlayerPlay, IconPlus, IconSearch, IconSettings, IconShieldCheck, IconSparkles, IconTopologyComplex, IconMaximize, IconMinimize } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { useConfirm } from '@/components/confirm';
import { FlowStepDrawer } from './flow-step-drawer';
import { ObjectFieldsEditor, objectDraft, readObject } from './flow-editor-fields';
import { FlowCanvas } from './flow-canvas';
import { addFlowStep, removeFlowStep } from './flow-graph';
import { FlowSettingsDrawer } from './flow-settings-drawer';
import { FlowAgentRunInputs } from './flow-agent-run-inputs';
import { FlowAgentLaunchDrawer } from './flow-agent-launch';
import { FlowRunsWorkspace, runKey, runKeys } from './flow-runs-workspace';
import { isAiAgentStep, isHttpStep, type ApiFlow, type FlowConnection, type FlowDefinition, type FlowDraft, type FlowRun, type FlowValidation } from './types';
import './flow-studio.css';
import { attachmentDefinition, configuredAgent, workflowAgents } from './flow-attachments';
import { FlowCapabilityEditor } from './flow-capability-editor';
import { FlowLiveChat } from './flow-live-chat';
import { FlowTestingKeysProvider, ClearFlowTestingKeys } from './flow-testing-keys';
import { FlowDesignAssistant, type DesignProposal } from './flow-design-assistant';
import { keys as authKeys } from '@/lib/keys';
import type { AuthMe } from '@/lib/use-permissions';

const flowsKey = ['api-flows', 'definitions'];
const connectionsKey = ['api-flows', 'connections'];
const clone = <T,>(value: T): T => structuredClone(value);
const message = (issue: unknown) => issue instanceof Error ? issue.message : 'The request could not complete.';

export function ApiFlowStudioPage({ studio = 'api' }: { studio?: 'api' | 'agent' }) {
  const identity = useQuery({ queryKey: authKeys.auth.me, queryFn: () => apiFetch<AuthMe>('/api/auth/me'), staleTime: 60_000 });
  const user = identity.data?.authenticated ? identity.data.user : undefined;
  return <FlowTestingKeysProvider key={`${studio}:${user?.userId ?? user?.username ?? 'anonymous'}`}><StudioPage studio={studio} /></FlowTestingKeysProvider>;
}

function StudioPage({ studio = 'api' }: { studio?: 'api' | 'agent' }) {
  const agentStudio = studio === 'agent';
  const studioPath = agentStudio ? '/agent-studio' : '/flow-studio';
  const [directLaunch, setDirectLaunch] = useState<FlowRun | null>(null);
  const client = useQueryClient();
  const router = useRouter();
  const { can, isAdmin } = usePermissions();
  const canRead = can('datascope.read');
  const canManage = can('datascope.manage');
  const canRun = can('provision.run');
  const canApprove = can('provision.approve');
  const canReadData = can('provision.read');
  const canGenerate = can('synthetic.run');
  const { confirm, confirmElement } = useConfirm();
  const [search, setSearch] = useState('');
  const [saved, setSaved] = useState<ApiFlow | null>(null);
  const [draft, setDraft] = useState<FlowDraft | null>(null);
  const [canvasRevision, setCanvasRevision] = useState(0);
  const [dirty, setDirty] = useState(false);
  const [editingPublished, setEditingPublished] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  useEffect(() => { if (!notice) return; const timer = window.setTimeout(() => setNotice(null), 6000); return () => window.clearTimeout(timer); }, [notice]);
  const [validation, setValidation] = useState<FlowValidation | null>(null);
  const [validationHidden, setValidationHidden] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsTab, setSettingsTab] = useState<'settings' | 'inputs' | 'output'>('settings');
  const [stepKey, setStepKey] = useState<string | null>(null);
  const [libraryOpen, setLibraryOpen] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const pageRef = useRef<HTMLElement>(null);
  useEffect(() => {
    const resize = () => { const node = pageRef.current; if (node) node.style.setProperty('--flow-available-height', `${Math.max(380, window.innerHeight - node.getBoundingClientRect().top - 6)}px`); };
    resize(); window.addEventListener('resize', resize); return () => window.removeEventListener('resize', resize);
  }, [expanded]);
  const [tab, setTab] = useState<string | null>('design');
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [runOpen, setRunOpen] = useState(false);
  const [runCount, setRunCount] = useState<number | string>(3);
  const [runInputs, setRunInputs] = useState(() => objectDraft({}));
  const [hostedAiConsent, setHostedAiConsent] = useState(false);
  const [runError, setRunError] = useState<string | null>(null);
  const [runRequestId, setRunRequestId] = useState('');
  const [newFlowOpen, setNewFlowOpen] = useState(false);
  const [designOpen, setDesignOpen] = useState(false);
  const [chatOpen, setChatOpen] = useState(false);
  const [chatRunIds, setChatRunIds] = useState<string[]>([]);
  const [previousRunId, setPreviousRunId] = useState<string | null>(null);
  const flows = useQuery({ queryKey: flowsKey, enabled: canRead, queryFn: () => apiFetch<ApiFlow[]>('/api/api-flows') });
  const connections = useQuery({ queryKey: connectionsKey, enabled: canRead, queryFn: () => apiFetch<FlowConnection[]>('/api/api-flows/connections') });
  const editable = canManage && saved?.editable !== false;
  const readOnly = !editable || (saved?.status === 'PUBLISHED' && !editingPublished);
  const connection = connections.data?.find((item) => item.id === draft?.definition.connectionId);
  const requiresConnection = draft?.kind !== 'AGENT' || draft.definition.steps.some(isHttpStep) || workflowAgents(draft?.definition).some(agent => agent.tools.some(tool => !tool.connectionId));
  const canExecute = canRun && (saved?.kind !== 'GENERATE' || canGenerate) && (!requiresConnection || connection?.demo || isAdmin);
  const runDisabledReason = !canRun ? 'Running workflows requires provision.run access.' : !saved || dirty || editingPublished || saved.status !== 'PUBLISHED' ? 'Save, validate, and publish this workflow before testing a governed run.' : !canExecute ? 'You do not have permission to execute this workflow or its connection.' : busy ? 'Wait for the current action to finish.' : undefined;
  const history = useQuery({ queryKey: runKeys(saved?.id || ''), enabled: !!saved && canReadData, queryFn: () => apiFetch<FlowRun[]>('/api/api-flows/' + saved!.id + '/runs') });
  const sampleRunId = selectedRunId || history.data?.[0]?.id;
  const sample = useQuery({ queryKey: runKey(sampleRunId || ''), enabled: !!sampleRunId && canReadData, queryFn: () => apiFetch<FlowRun>('/api/api-flows/runs/' + sampleRunId), refetchInterval: (query) => query.state.data?.status === 'RUNNING' ? 2000 : false });
  const sampleMatches = sample.data?.flowVersion === saved?.version && !dirty && !editingPublished;
  const selectedStepIndex = draft?.definition.steps.findIndex((step) => step.key === stepKey) ?? -1;
  const selectedResource = draft ? attachmentDefinition(draft.definition).resources?.find(resource => resource.key === stepKey) : undefined;
  const hydrate = useCallback((flow: ApiFlow) => {
    setChatRunIds([]); setChatOpen(false); setPreviousRunId(null);
    setCanvasRevision((value) => value + 1);
    setDirectLaunch(null); setRunOpen(false); setRunError(null); setRunInputs(objectDraft({})); setHostedAiConsent(false); setRunRequestId('');
    setSaved(flow); setDraft(clone(flow)); setDirty(false); setValidation(null); setEditingPublished(false); setStepKey(null); setSettingsOpen(false); setLibraryOpen(false); setSelectedRunId(null); setError(null); setNotice(null); setTab('design');
  }, []);
  useEffect(() => {
    if (draft || !flows.data?.length) return;
    const requested = new URLSearchParams(window.location.search).get('flowId');
    // This editable snapshot is initialized once from the server; later refetches must preserve local changes.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    const available = flows.data.filter((flow) => !agentStudio || flow.kind === 'AGENT');
    const initial = available.find((flow) => flow.id === requested) || available[0];
    if (initial) {
      hydrate(initial);
      const requestedRun = new URLSearchParams(window.location.search).get('runId');
      if (initial.id === requested && requestedRun && /^[a-f0-9-]{36}$/i.test(requestedRun)) { setSelectedRunId(requestedRun); setTab('runs'); }
    }
  }, [draft, flows.data, hydrate, agentStudio]);
  useEffect(() => {
    if (!dirty) return;
    const beforeUnload = (event: BeforeUnloadEvent) => event.preventDefault();
    const navigate = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
      const anchor = (event.target as Element | null)?.closest('a');
      if (!anchor || anchor.target === '_blank' || anchor.hasAttribute('download')) return;
      const destination = new URL(anchor.href, window.location.href);
      if (destination.origin !== window.location.origin || destination.pathname + destination.search === window.location.pathname + window.location.search) return;
      event.preventDefault(); event.stopPropagation();
      void confirm({ title: 'Leave unsaved API flow?', message: 'Your draft has changes that have not been saved.', okText: 'Discard changes', danger: true }).then((discard) => { if (discard) { setDirty(false); router.push(destination.pathname + destination.search + destination.hash); } });
    };
    window.addEventListener('beforeunload', beforeUnload);
    document.addEventListener('click', navigate, true);
    return () => { window.removeEventListener('beforeunload', beforeUnload); document.removeEventListener('click', navigate, true); };
  }, [dirty, confirm, router]);
  const mayDiscard = async () => !dirty || await confirm({ title: 'Discard unsaved flow changes?', message: 'Save this draft first to keep your changes.', okText: 'Discard changes', danger: true });
  const updateDraft = (value: FlowDraft) => { setDraft(value); setDirty(true); setValidation(null); setNotice(null); };
  const remember = (flow: ApiFlow) => {
    client.setQueryData<ApiFlow[]>(flowsKey, (current) => [flow, ...(current || []).filter((item) => item.id !== flow.id)]);
    setSaved(flow); setDraft(clone(flow)); setDirty(false); setEditingPublished(false);
    window.history.replaceState(window.history.state, '', `${studioPath}?flowId=${encodeURIComponent(flow.id)}`);
  };
  const act = async (action: string, work: () => Promise<void>) => {
    if (busy) return;
    setBusy(action); setError(null); setNotice(null);
    try { await work(); } catch (issue) { setError(message(issue)); } finally { setBusy(null); }
  };
  const choose = async (flow: ApiFlow) => {
    if (flow.id === saved?.id || !await mayDiscard()) return;
    hydrate(flow);
    window.history.replaceState(window.history.state, '', `${studioPath}?flowId=${encodeURIComponent(flow.id)}`);
  };
  const create = async () => {
    if (!canManage || !await mayDiscard()) return;
    if (agentStudio) { createWorkflow(true); return; }
    setNewFlowOpen(true);
  };
  const createWorkflow = (agent: boolean) => {
    setChatRunIds([]); setChatOpen(false); setPreviousRunId(null);
    // A new draft owns a fresh React Flow instance, viewport, selection and run state.
    // Reusing the kind as its key preserves the previous unsaved workflow's canvas.
    setCanvasRevision((value) => value + 1);
    setDirectLaunch(null); setRunOpen(false); setRunError(null); setRunInputs(objectDraft({})); setHostedAiConsent(false); setRunRequestId('');
    window.history.replaceState(window.history.state, '', studioPath);
    let definition: FlowDefinition = { ...(agent ? {} : { connectionId: connections.data?.find((item) => item.ready)?.id || '' }), inputs: agent ? { message: '' } : {}, generators: {}, steps: [], output: {}, maxRecords: agent ? 1 : 100, graph: { version: 1, edges: [{ source: 'start', target: 'output', port: 'next' }], positions: {} } };
    if (agent) { definition = addFlowStep(definition, 'AI_AGENT'); definition.output = { answer: '{{steps.agent.answer}}', needsReview: '{{steps.agent.needsReview}}' }; }
    setSaved(null); setDraft({ name: '', description: '', kind: agent ? 'AGENT' : 'GENERATE', entityId: null, definition }); setNewFlowOpen(false);
    setDirty(true); setValidation(null); setEditingPublished(false); setSettingsTab('settings'); setSettingsOpen(true); setStepKey(null); setLibraryOpen(false); setSelectedRunId(null); setTab('design'); setError(null); setNotice(null);
  };
  // An AI proposal is only ever an unsaved draft: the usual Save, Validate and Publish steps still apply.
  const applyDesign = async (proposal: DesignProposal, refine: boolean) => {
    if (!canManage) return false;
    const base = refine && draft ? draft : null;
    if (!base && !await mayDiscard()) return false;
    if (base && !editable) return false;
    setChatRunIds([]); setChatOpen(false); setPreviousRunId(null);
    setCanvasRevision((value) => value + 1);
    setDirectLaunch(null); setRunOpen(false); setRunError(null); setRunInputs(objectDraft({})); setHostedAiConsent(false); setRunRequestId('');
    const content = { name: proposal.name || base?.name || '', description: proposal.description || base?.description || '', kind: proposal.kind, entityId: proposal.entityId ?? base?.entityId ?? null, definition: proposal.definition };
    if (base) setDraft({ ...base, ...content });
    else { setSaved(null); setDraft(content); window.history.replaceState(window.history.state, '', studioPath); }
    setDirty(true); setValidation(null); setEditingPublished(!!base && saved?.status === 'PUBLISHED');
    setStepKey(null); setLibraryOpen(false); setSettingsOpen(false); setNewFlowOpen(false); setTab('design'); setError(null);
    setNotice(`AI proposal opened as an unsaved draft${proposal.valid ? '' : ' with issues to fix'}.${agentStudio || proposal.kind !== 'AGENT' ? '' : ' Agent workflows are also listed in Agent Studio.'} Review it, then Save draft and Validate.`);
    return true;
  };
  const installDemos = async () => {
    if (!canManage || !await mayDiscard()) return;
    await act('demo', async () => {
      const result = await apiPost<{ flows: ApiFlow[] }>('/api/api-flows/demo', {});
      await Promise.all([client.invalidateQueries({ queryKey: flowsKey }), client.invalidateQueries({ queryKey: connectionsKey })]);
      if (result.flows[0]) hydrate(result.flows[0]);
      setNotice(result.flows.every((flow) => flow.status === 'PUBLISHED') ? 'Published banking demos are ready. They call isolated fixture APIs with generated records. Review the request sequence, then request and approve a run.' : 'Banking demo flows are saved. They call isolated fixture APIs with generated records. Review, validate, and publish a flow before requesting a run.');
    });
  };
  const installAgentArchitectureDemo = async () => {
    if (!isAdmin || !canManage || !await mayDiscard()) return;
    await act('agent-architecture-demo', async () => {
      const result = await apiPost<{ agentFlow: ApiFlow }>('/api/api-flows/demo/architecture/agent', {});
      await Promise.all([client.invalidateQueries({ queryKey: flowsKey }), client.invalidateQueries({ queryKey: connectionsKey })]);
      hydrate(result.agentFlow);
      setNotice('Architecture discovery demo is ready. The agent can choose saved read-only extracts and return child-run spreadsheets. Enter your Groq session key in Run / Test. No run has been launched.');
    });
  };
  const installPerformanceDemo = async () => {
    if (!isAdmin || !canManage || !await mayDiscard()) return;
    await act('performance-demo', async () => {
      const result = await apiPost<{ agentFlow: ApiFlow; preserved: boolean }>('/api/api-flows/demo/performance', {});
      await Promise.all([client.invalidateQueries({ queryKey: flowsKey }), client.invalidateQueries({ queryKey: connectionsKey })]);
      hydrate(result.agentFlow);
      setNotice(result.preserved ? 'Opened your existing performance demo; your edits were preserved.' : 'Six-agent performance demo saved and published. Run one conversation with your session model key. Only a fixed 10-request local fictional-bank smoke test can execute; larger performance tests need separate authorization.');
    });
  };
  const installArchitectureDemo = async () => {
    if (!isAdmin || !canManage || !await mayDiscard()) return;
    await act('architecture-demo', async () => {
      const result = await apiPost<{ flows: ApiFlow[]; entityId: number }>('/api/api-flows/demo/architecture', {});
      await Promise.all([client.invalidateQueries({ queryKey: flowsKey }), client.invalidateQueries({ queryKey: connectionsKey }), client.invalidateQueries({ queryKey: ['api-flows', 'entity-architecture-choices'] })]);
      if (result.flows[0]) hydrate(result.flows[0]);
      setNotice('Architecture-linked demos installed. Both flows use the same isolated customer, account and card tables shown in the linked architecture. Run onboarding with 3 records or mining with 50; inspect results and download CSV, JSON or Excel. Existing edited demos were preserved.');
    });
  };
  const save = () => act('save', async () => {
    if (!draft || !editable || !draft.name.trim()) throw new Error('Name your flow in Flow settings before saving.');
    const updated = await apiPost<ApiFlow>('/api/api-flows', { id: draft.id, version: draft.version, name: draft.name, description: draft.description, kind: draft.kind, entityId: draft.entityId, definition: draft.definition });
    remember(updated); setValidation(null); setNotice(`Draft version ${updated.version} saved. Validate it before publishing.`);
  });
  const validate = () => act('validate', async () => {
    if (!saved || dirty) return;
    const result = await apiPost<FlowValidation>(`/api/api-flows/${saved.id}/validate`, {});
    setValidation(result); setValidationHidden(false);
    if (result.valid) setNotice('Validation passed. The saved request sequence is ready to publish.');
  });
  const publish = () => act('publish', async () => {
    if (!saved || dirty || !validation?.valid) return;
    const updated = await apiPost<ApiFlow>(`/api/api-flows/${saved.id}/publish`, { version: saved.version });
    remember(updated); setNotice(`Version ${updated.version} published. ${updated.adminDirectRun ? 'Admins can run this agent workflow without a separate approval.' : 'Each run requires explicit approval.'}`);
  });
  const downloadPython = () => act('python', async () => {
    if (!saved || saved.status !== 'PUBLISHED' || dirty || editingPublished) return;
    const response = await fetch(`/api/api-flows/${encodeURIComponent(saved.id)}/export/python`, { credentials: 'include' });
    if (!response.ok) throw new Error(`Python export could not complete (${response.status}).`);
    const url = URL.createObjectURL(await response.blob());
    const anchor = document.createElement('a');
    anchor.href = url; anchor.download = `${saved.name.replace(/[^a-z0-9_-]+/gi, '-')}-v${saved.version}-python.zip`; anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 3000);
    setNotice('Python bundle downloaded for the published version. Credentials are supplied separately at execution time; review the bundled usage and safety notes.');
  });
  const openRun = () => {
    if (!saved || saved.status !== 'PUBLISHED' || dirty || editingPublished || !canExecute) return;
    setPreviousRunId(null);
    setRunCount(saved.kind === 'AGENT' ? 1 : Math.min(saved.definition.maxRecords, saved.kind === 'MINE' ? 50 : 3)); setRunInputs(objectDraft(saved.definition.inputs)); if (!isAdmin || !saved.adminDirectRun) setHostedAiConsent(false); setRunError(null); setRunRequestId(crypto.randomUUID()); setRunOpen(true);
  };
  const requestRun = async () => {
    if (!saved || !canRun || busy) return;
    setRunError(null);
    try {
      const count = Number(runCount);
      if (!Number.isInteger(count) || count < 1 || count > saved.definition.maxRecords) throw new Error(`Request between 1 and ${saved.definition.maxRecords} records.`);
      const inputs = readObject(runInputs, 'Run inputs', { identifiers: true });
      if (saved.definition.steps.some(isAiAgentStep) && !hostedAiConsent) throw new Error('Allow data sharing with the model provider using the checkbox below before continuing. This consent is separate from run approval.');
      setBusy('request');
      const run = await apiPost<FlowRun>(`/api/api-flows/${saved.id}/runs`, { count, inputs, clientRequestId: runRequestId, hostedAiConsent, previousRunId });
      client.setQueryData(runKey(run.id), run);
      await client.invalidateQueries({ queryKey: runKeys(saved.id) });
      setSelectedRunId(run.id); setRunOpen(false); setTab(saved.kind === 'AGENT' && isAdmin && run.adminDirectRun ? 'design' : 'runs');
      if (saved.kind === 'AGENT') { setChatOpen(true); setChatRunIds(ids => [...ids, run.id]); }
      if (isAdmin && run.adminDirectRun && ['APPROVED', 'PENDING_APPROVAL'].includes(run.status)) setDirectLaunch(run);
    } catch (issue) { setRunError(message(issue)); } finally { setBusy(null); }
  };
  const studioFlows = (flows.data || []).filter((flow) => !agentStudio || flow.kind === 'AGENT');
  const filtered = studioFlows.filter((flow) => (flow.name + ' ' + flow.description + ' ' + flow.kind).toLowerCase().includes(search.toLowerCase()));
  const aiSteps = saved?.definition.steps.filter((step) => step.type === 'AI_TASK' || step.type === 'AI_AGENT') || [];
  const agentSteps = aiSteps.filter(isAiAgentStep);
  const draftAgentCount = workflowAgents(draft?.definition).length;
  const configure = (key: string) => {
    if (key === 'start' || key === 'output') { setSettingsTab(key === 'start' ? 'inputs' : 'output'); setSettingsOpen(true); }
    else { if (draft && !readOnly && !draft.definition.resources && attachmentDefinition(draft.definition).resources?.some(resource => resource.key === key)) updateDraft({ ...draft, definition: attachmentDefinition(draft.definition) }); setStepKey(key); }
  };
  const removeStep = async (key: string) => {
    if (!draft || readOnly) return;
    if (!await confirm({ title: 'Remove this step?', message: 'Its connections will be removed. Review downstream mappings before publishing.', okText: 'Remove step', danger: true })) return;
    const definition = attachmentDefinition(draft.definition);
    if (definition.resources?.some(resource => resource.key === key)) {
      const positions = { ...definition.graph?.positions }; delete positions[key];
      updateDraft({ ...draft, definition: { ...definition, resources: definition.resources.filter(resource => resource.key !== key), attachments: definition.attachments?.filter(edge => edge.source !== key && edge.target !== key), graph: definition.graph ? { ...definition.graph, positions } : undefined } });
    } else updateDraft({ ...draft, definition: { ...removeFlowStep(definition, key), attachments: definition.attachments?.filter(edge => edge.target !== key) } });
    setStepKey(null);
  };
  return <main ref={pageRef} className={'api-flow-page api-flow-visual-page' + (expanded ? ' is-expanded' : '')}>
      {confirmElement}
    <header className="api-flow-visual-header">
      <div className="api-flow-visual-brand"><span>{agentStudio ? <IconSparkles size={23} /> : <IconTopologyComplex size={23} />}</span><div><h1>{agentStudio ? 'Agent Studio' : 'API Flow Studio'}</h1><Text size="xs" c="dimmed">{agentStudio ? 'Connect agents. Inspect every step.' : 'Connect steps. Follow the data.'}</Text></div></div>
      <Group gap={7}>
        <Button component={Link} href={agentStudio ? '/flow-studio' : '/agent-studio'} variant="subtle" size="xs">{agentStudio ? 'API Flow Studio' : 'Agent Studio'}</Button>
        <Button variant="default" size="xs" leftSection={<IconFolder size={15} />} onClick={() => setLibraryOpen(true)}>Saved flows <Badge size="xs" ml={6} color="gray">{studioFlows.length}</Badge></Button>
        {canManage && isAdmin ? <Button variant="subtle" size="xs" loading={busy === 'agent-architecture-demo'} disabled={!!busy} onClick={() => void installAgentArchitectureDemo()}>Agent architecture demo</Button> : null}
        {agentStudio && canManage && isAdmin ? <Button variant="subtle" size="xs" leftSection={<IconFlask size={15} />} loading={busy === 'performance-demo'} disabled={!!busy} onClick={() => void installPerformanceDemo()}>Performance demo</Button> : null}
        {canManage ? <>{!agentStudio ? <><Button variant="subtle" size="xs" leftSection={<IconFlask size={15} />} loading={busy === 'demo'} disabled={!!busy} onClick={() => void installDemos()}>Install banking demos</Button>{isAdmin ? <Button variant="subtle" size="xs" leftSection={<IconTopologyComplex size={15} />} loading={busy === 'architecture-demo'} disabled={!!busy} onClick={() => void installArchitectureDemo()}>Architecture demo</Button> : null}</> : null}<Button size="xs" variant={designOpen ? 'light' : 'default'} leftSection={<IconSparkles size={15} />} aria-pressed={designOpen} onClick={() => setDesignOpen(!designOpen)}>Design with AI</Button><Button size="xs" leftSection={<IconPlus size={15} />} disabled={!!busy} onClick={() => void create()}>New flow</Button></> : null}
        <Tooltip label={expanded ? 'Exit focus mode' : 'Focus on workflow'}><Button variant="default" size="xs" aria-label={expanded ? 'Exit focus mode' : 'Focus on workflow'} onClick={() => setExpanded(!expanded)}>{expanded ? <IconMinimize size={15} /> : <IconMaximize size={15} />}</Button></Tooltip>
      </Group>
    </header>
    {error ? <Alert color="red" title="API flow action could not complete" mb="sm" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
    {notice ? <Alert color="teal" mb="sm" withCloseButton onClose={() => setNotice(null)}>{notice}</Alert> : null}
    {flows.isError ? <Alert color="red" title="Could not load saved flows" mb="sm">{flows.error.message}<Button size="xs" variant="subtle" onClick={() => void flows.refetch()}>Retry</Button></Alert> : null}
    {!canRead ? <Alert color="blue">Viewing API workflows requires datascope.read access.</Alert> : flows.isPending ? <div className="api-flow-empty"><Loader size="sm" /><Text mt="md">Loading workflows…</Text></div> : !draft ? <div className="api-flow-visual-empty">
      <IconTopologyComplex size={45} stroke={1.3} /><h2>{agentStudio ? 'Build an agent workflow' : 'Build your application flow'}</h2><Text c="dimmed">{agentStudio ? 'Start with user input, configure agents and tools, then inspect the results.' : 'Start from the banking demo or add your own connected steps.'}</Text>
      <div className="api-flow-empty-journey"><span>{agentStudio ? 'User input' : 'Start'}</span><IconArrowRight size={17} /><span>{agentStudio ? 'Agent + tools' : 'Call API'}</span><IconArrowRight size={17} /><span>{agentStudio ? 'Review result' : 'Map fields'}</span><IconArrowRight size={17} /><span>Output</span></div>
      {canManage ? <Group justify="center" gap="sm">{agentStudio ? <Button leftSection={<IconPlus size={16} />} onClick={() => void create()}>Create agent workflow</Button> : <Button leftSection={<IconFlask size={16} />} loading={busy === 'demo'} onClick={() => void installDemos()}>Install banking demos</Button>}<Button variant="default" leftSection={<IconSparkles size={16} />} onClick={() => setDesignOpen(true)}>Design with AI</Button></Group> : null}
    </div> : <section className="api-flow-visual-workspace">
      <div className="api-flow-visual-document">
        <div className="api-flow-visual-title"><h2>{draft.name || 'Untitled workflow'}</h2><Group gap={6}>
          <Badge size="xs" color={draft.kind === 'GENERATE' ? 'blue' : 'grape'} variant="light">{draft.kind === 'AGENT' ? 'AI agent workflow' : draft.kind === 'MINE' ? 'Mine data' : 'Generate data'}</Badge>
          <Badge size="xs" color={saved?.status === 'PUBLISHED' && !editingPublished ? 'teal' : 'gray'} variant="outline">{saved?.status === 'PUBLISHED' && !editingPublished ? 'Published' : 'Draft'}{saved ? ' · v' + saved.version : ''}</Badge>
          {dirty ? <Text size="xs" c="orange" role="status">Unsaved changes</Text> : null}
<Text size="xs" c="dimmed">{connection?.label || (requiresConnection ? 'Choose an API connection' : `${draftAgentCount} agent nodes · no API connection needed`)}</Text>
          {draft.entityId ? <Button component={Link} href={'/entity-architecture?entityId=' + draft.entityId} variant="subtle" size="compact-xs" rightSection={<IconExternalLink size={12} />}>Entity #{draft.entityId}</Button> : null}
        </Group></div>
        <Group gap={6} className="api-flow-visual-actions">
          <ClearFlowTestingKeys />
          {!draft.entityId ? <Button variant="subtle" size="xs" leftSection={<IconTopologyComplex size={14} />} onClick={() => { setSettingsTab('settings'); setSettingsOpen(true); }}>Link architecture</Button> : null}
          <Button variant="subtle" size="xs" leftSection={<IconSettings size={14} />} onClick={() => { setSettingsTab('settings'); setSettingsOpen(true); }}>Flow settings</Button>
          <Tooltip label="Download the current published workflow as a Python ZIP, without credentials"><span><Button variant="subtle" size="xs" leftSection={<IconDownload size={14} />} loading={busy === 'python'} disabled={!!busy || !saved || saved.status !== 'PUBLISHED' || dirty || editingPublished} onClick={() => void downloadPython()}>Download Python</Button></span></Tooltip>
          {editable ? <>
            {saved?.status === 'PUBLISHED' && !editingPublished ? <Button size="xs" variant="default" leftSection={<IconEdit size={14} />} disabled={!!busy} onClick={() => { setEditingPublished(true); setValidation(null); setNotice(null); }}>Edit draft</Button> :
              <Button size="xs" variant="default" leftSection={<IconCheck size={14} />} loading={busy === 'save'} disabled={!!busy || !draft.name.trim() || (!dirty && !editingPublished)} onClick={() => void save()}>Save draft</Button>}
            <Button size="xs" variant="default" loading={busy === 'validate'} disabled={!!busy || !saved || dirty || editingPublished} onClick={() => void validate()}>Validate</Button>
            <Button size="xs" variant="default" leftSection={<IconLock size={13} />} loading={busy === 'publish'} disabled={!!busy || !saved || saved.status === 'PUBLISHED' || dirty || !validation?.valid} onClick={() => void publish()}>Publish</Button>
          </> : <Text size="sm" c="dimmed">Read-only flow</Text>}
          <Tooltip label={runDisabledReason || (saved?.adminDirectRun ? 'Review inputs and supply session-only model keys to run.' : 'Review inputs, request approval, then launch one governed run.')}><span><Button size="xs" leftSection={<IconPlayerPlay size={15} />} disabled={!!runDisabledReason} onClick={openRun}>Run / Test</Button></span></Tooltip>
        </Group>
      </div>
      {validation && !validation.valid && !validationHidden ? <Alert color="orange" title="Validation needs attention" m="sm" className="flow-validation-alert" withCloseButton closeButtonLabel="Hide validation issues" onClose={() => setValidationHidden(true)}><ul>{validation.issues.map((issue, index) => <li key={index}>{issue}</li>)}</ul></Alert> : null}
      <Tabs value={tab} onChange={setTab} className="api-flow-main-tabs" keepMounted={false}>
        <Tabs.List><Tabs.Tab value="design" leftSection={<IconTopologyComplex size={15} />}>Workflow canvas</Tabs.Tab><Tabs.Tab value="runs" disabled={!saved} leftSection={<IconPlayerPlay size={15} />}>Runs & output</Tabs.Tab>
          {validation && !validation.valid && validationHidden ? <Button color="orange" variant="subtle" size="compact-xs" className="flow-issues-toggle" onClick={() => setValidationHidden(false)}>Show issues ({validation.issues.length})</Button> : null}
          {draft.kind === 'AGENT' && tab === 'design' ? <Button variant="subtle" size="compact-xs" className="flow-chat-toggle" aria-pressed={chatOpen} onClick={() => setChatOpen(!chatOpen)}>{chatOpen ? 'Hide test chat' : 'Open test chat'}</Button> : null}
        </Tabs.List>
        <Tabs.Panel value="design" keepMounted>
          <div className="api-flow-canvas-caption"><Text size="xs" c="dimmed">{readOnly ? 'Published workflow · choose Edit draft to change connections' : 'Add a step, connect the ports, then click a step to configure it.'}</Text>
            {sampleMatches && sample.data ? <Button size="compact-xs" variant="subtle" onClick={() => setTab('runs')}>View saved run · {sample.data.status.toLowerCase().replaceAll('_', ' ')}</Button> : <Text size="xs" c="dimmed">{draft.kind === 'AGENT' ? `${draftAgentCount} agents · ${draft.definition.steps.length} steps · 1 workflow request` : `${draft.definition.steps.length} steps · up to ${draft.definition.maxRecords} records`}</Text>}
          </div>
          <FlowCanvas key={canvasRevision} definition={draft.definition} kind={draft.kind} readOnly={readOnly || !!busy} onChange={(definition) => updateDraft({ ...draft, definition })} onConfigure={configure} onDeleteStep={(key) => void removeStep(key)} onRun={openRun} runDisabledReason={runDisabledReason} evidence={sampleMatches ? sample.data?.steps : undefined} runStatus={sampleMatches ? sample.data?.status : undefined} />
          {draft.kind === 'AGENT' ? <FlowLiveChat hidden={!chatOpen} key={`${canvasRevision}-chat`} definition={draft.definition} runIds={chatRunIds} activeRun={sample.data} disabledReason={runDisabledReason} onInspect={configure} onClose={() => setChatOpen(false)} onNewChat={() => { setChatRunIds([]); setPreviousRunId(null); setSelectedRunId(null); }} onSend={(message, field, previous) => { openRun(); setRunInputs(objectDraft({ ...saved!.definition.inputs, [field]: message })); setPreviousRunId(previous); }} /> : null}
        </Tabs.Panel>
        <Tabs.Panel value="runs" className="api-flow-runs-panel">{saved ? <FlowRunsWorkspace key={saved.id} flow={saved} selectedRunId={selectedRunId} onSelectRun={setSelectedRunId} canRun={canRun} canApprove={canApprove} canReadData={canReadData} canGenerate={canGenerate} isAdmin={isAdmin} onNewRun={openRun} /> : null}</Tabs.Panel>
      </Tabs>
    </section>}
    <Drawer opened={libraryOpen} onClose={() => setLibraryOpen(false)} position="left" size={380} title={<Text fw={750}>Saved workflows</Text>}>
      <div className="api-flow-library"><TextInput aria-label="Search saved API flows" placeholder="Search flows…" leftSection={<IconSearch size={15} />} value={search} onChange={(event) => setSearch(event.currentTarget.value)} mb="md" />
        <Stack gap={7}>{filtered.map((flow) => <UnstyledButton key={flow.id} className={'api-flow-library-item ' + (saved?.id === flow.id ? 'is-active' : '')} aria-label={'Open flow ' + flow.name} aria-pressed={saved?.id === flow.id} disabled={!!busy} onClick={() => { if (flow.id === saved?.id) setLibraryOpen(false); else void choose(flow); }}>
          <Text fw={650} size="sm">{flow.name}</Text><Text size="xs" c="dimmed" lineClamp={2} mt={5}>{flow.description}</Text><Group mt={8} gap={6}><Badge size="xs" variant="light" color={flow.status === 'PUBLISHED' ? 'teal' : 'gray'}>{flow.status}</Badge><Text size="xs" c="dimmed">v{flow.version} · {flow.definition.steps.length} steps</Text></Group>
        </UnstyledButton>)}</Stack>
        {!filtered.length ? <Text size="sm" c="dimmed">{search ? 'No saved flows match your search.' : 'No saved workflows yet.'}</Text> : null}
      </div>
    </Drawer>
    <Modal opened={newFlowOpen} onClose={() => setNewFlowOpen(false)} title="Choose a workflow type" size="lg"><Stack gap="md"><Text size="sm" c="dimmed">Choose how this workflow executes. Both options support saved versions, explicit approval, and recorded runs.</Text><UnstyledButton className="api-flow-new-type" aria-label="Create API workflow" onClick={() => createWorkflow(false)}><IconApi size={30} /><div><Text fw={750}>API workflow</Text><Text size="sm" c="dimmed">Generate or mine records through connected HTTP steps, maps, and conditions.</Text></div><IconArrowRight size={20} /></UnstyledButton><UnstyledButton className="api-flow-new-type" aria-label="Create AI agent workflow" onClick={() => createWorkflow(true)}><IconSparkles size={30} /><div><Text fw={750}>Multi-agent workflow</Text><Text size="sm" c="dimmed">Connect agents with their own prompts, models and optional tools. Collect user input once, then map results between agents.</Text></div><IconArrowRight size={20} /></UnstyledButton><UnstyledButton className="api-flow-new-type" aria-label="Start with AI" onClick={() => { setNewFlowOpen(false); setDesignOpen(true); }}><IconSparkles size={30} /><div><Text fw={750}>Start with AI</Text><Text size="sm" c="dimmed">Describe the workflow and attach requirement notes or an OpenAPI, Swagger or Postman file. The proposal opens as an unsaved draft.</Text></div><IconArrowRight size={20} /></UnstyledButton><Text size="xs" c="dimmed">Execution follows the connected graph with bounded model calls and explicit approval. No API connection is needed unless you attach API steps or tools.</Text></Stack></Modal>
    {canManage ? <FlowDesignAssistant opened={designOpen} studio={agentStudio ? 'agent' : 'api'} draft={draft} connections={connections.data || []} readOnly={!editable} onClose={() => setDesignOpen(false)} onApply={applyDesign} /> : null}
    {draft && settingsOpen ? <FlowSettingsDrawer key={settingsTab} draft={draft} connections={connections.data || []} readOnly={readOnly} initialTab={settingsTab} evidence={sample.data?.steps} onClose={() => setSettingsOpen(false)} onApply={(value) => { updateDraft(value); setSettingsOpen(false); }} /> : null}
    {directLaunch ? <FlowAgentLaunchDrawer key={`direct-launch-${directLaunch.id}`} run={directLaunch} onClose={() => setDirectLaunch(null)} onLaunched={(run) => { client.setQueryData(runKey(run.id), run); void client.invalidateQueries({ queryKey: runKeys(run.flowId) }); }} /> : null}
    {draft && selectedResource ? <FlowCapabilityEditor key={selectedResource.key} resource={selectedResource} definition={attachmentDefinition(draft.definition)} evidence={sample.data?.steps} readOnly={readOnly} onClose={() => setStepKey(null)} onRemove={() => void removeStep(selectedResource.key)} onApply={resource => { const definition = attachmentDefinition(draft.definition); updateDraft({ ...draft, definition: { ...definition, resources: definition.resources!.map(item => item.key === resource.key ? resource : item) } }); setStepKey(null); }} /> : null}
    {draft && selectedStepIndex >= 0 ? <FlowStepDrawer key={(saved?.id || 'new') + '-' + stepKey} step={isAiAgentStep(draft.definition.steps[selectedStepIndex]) ? configuredAgent(draft.definition, draft.definition.steps[selectedStepIndex]) : draft.definition.steps[selectedStepIndex]} index={selectedStepIndex} definition={draft.definition} evidence={sample.data?.steps} readOnly={readOnly} onClose={() => setStepKey(null)} onApply={(step) => { updateDraft({ ...draft, definition: { ...draft.definition, steps: draft.definition.steps.map((item, index) => index === selectedStepIndex ? step : item) } }); setStepKey(null); }} onRemove={() => void removeStep(draft.definition.steps[selectedStepIndex].key)} /> : null}
    {runOpen && saved?.kind === 'AGENT' && isAdmin && saved.adminDirectRun ? <FlowAgentLaunchDrawer
      run={{ id: '', definition: saved.definition, status: 'APPROVED', adminDirectRun: true, approvalMode: 'ADMIN_DIRECT', flowName: saved.name, flowVersion: saved.version }}
      onClose={() => setRunOpen(false)} disabled={!hostedAiConsent}
      onPrepare={async () => {
        const inputs = readObject(runInputs, 'Run inputs', { identifiers: true });
        if (!hostedAiConsent) throw new Error('Data-sharing consent is required.');
        const run = await apiPost<FlowRun>(`/api/api-flows/${saved.id}/runs`, { count: 1, inputs, clientRequestId: runRequestId, hostedAiConsent, previousRunId });
        client.setQueryData(runKey(run.id), run);
        setSelectedRunId(run.id); setChatOpen(true); setTab('design');
        setChatRunIds(ids => ids.includes(run.id) ? ids : [...ids, run.id]);
        void client.invalidateQueries({ queryKey: runKeys(saved.id) });
        return run;
      }}
      onLaunched={run => { client.setQueryData(runKey(run.id), run); void client.invalidateQueries({ queryKey: runKeys(run.flowId) }); }}>
      <FlowAgentRunInputs value={runInputs} disabled={false} onChange={value => { setRunInputs(value); setRunRequestId(crypto.randomUUID()); }} />
      <Checkbox checked={hostedAiConsent} onChange={event => { setHostedAiConsent(event.currentTarget.checked); setRunRequestId(crypto.randomUUID()); }} label="Allow this workflow to send mapped inputs, prompts and selected tool results to its model providers while testing." description="Remembered for this workflow while open. Tool write permissions and execution limits still apply." />
    </FlowAgentLaunchDrawer> : null}
    <Drawer opened={runOpen && !(saved?.kind === 'AGENT' && isAdmin && saved.adminDirectRun)} onClose={() => { if (busy !== 'request') setRunOpen(false); }} position="right" size="lg" className="flow-node-editor" title={<Text fw={750}>Request a governed run</Text>}>
      <Stack gap="md">
        <Alert color="blue" icon={<IconShieldCheck size={18} />}>{isAdmin && saved?.adminDirectRun ? `Admin direct run: version ${saved.version} and these inputs are frozen for execution. No separate approval is needed. Enter your provider keys next.` : `This freezes version ${saved?.version}, its graph and the values below. Approval and launch remain separate.`}</Alert>
        {runError ? <Alert color="red" title="Unable to request run" withCloseButton onClose={() => setRunError(null)}>{runError}</Alert> : null}
        <div><Text fw={700}>{saved?.name}</Text><Text size="sm" c="dimmed">{connection?.label}{connection?.demo ? ' · isolated fixture API' : ''}</Text></div>
        {saved?.kind === 'AGENT' ? <><Badge variant="light" color="violet">{agentSteps.length} agent nodes · 1 workflow request</Badge><FlowAgentRunInputs value={runInputs} onChange={(value) => { setRunInputs(value); setRunRequestId(crypto.randomUUID()); }} disabled={busy === 'request'} /></> : <><NumberInput label="Requested records" min={1} max={saved?.definition.maxRecords || 100} allowDecimal={false} value={runCount} disabled={busy === 'request'} onChange={(value) => { setRunCount(value); setRunRequestId(crypto.randomUUID()); }} description={'Maximum ' + (saved?.definition.maxRecords || 100) + ' records for this flow.'} /><ObjectFieldsEditor label="Run inputs" value={runInputs} onChange={(value) => { setRunInputs(value); setRunRequestId(crypto.randomUUID()); }} readOnly={busy === 'request'} validateNames description="Manual inputs are frozen with this request." /></>}
        {aiSteps.length ? <Alert color="violet" title={agentSteps.length ? 'Allow sharing with the AI provider' : 'AI planning before application calls'}><Text size="sm">{agentSteps.length ? 'The selected provider receives fixed instructions, mapped inputs (including configured earlier step values), and only the selected response fields from tools it calls. Each agent has a bounded iteration limit. Attached write tools may change data if explicitly enabled.' : `${aiSteps.length} AI task(s) run once per workflow, not once per record. Only mapped manual inputs are sent to the chosen model; API response data is not sent.`}</Text><Checkbox mt="sm" checked={hostedAiConsent} onChange={(event) => { setHostedAiConsent(event.currentTarget.checked); setRunError(null); setRunRequestId(crypto.randomUUID()); }} label={agentSteps.length ? 'I approve sending mapped inputs, instructions, and selected tool-result fields to the chosen hosted model provider for this run.' : 'I approve sending the mapped manual inputs and fixed task instructions to the configured hosted AI provider, if this flow uses one.'} /><Text size="xs" mt="xs" c="dimmed">Required for agent runs, including admin direct runs. This is data-sharing consent, not approval. Do not enter secrets or real customer data. Keys are entered separately at launch.</Text></Alert> : null}
        <Group justify="flex-end" className="flow-editor-footer"><Button variant="default" disabled={busy === 'request'} onClick={() => setRunOpen(false)}>Cancel</Button><Button leftSection={isAdmin && saved?.adminDirectRun ? <IconPlayerPlay size={16} /> : <IconShieldCheck size={16} />} loading={busy === 'request'} disabled={agentSteps.length > 0 && !hostedAiConsent} onClick={() => void requestRun()}>{isAdmin && saved?.adminDirectRun ? 'Continue to run' : 'Submit for approval'}</Button></Group>
      </Stack>
    </Drawer>
  </main>;
}
