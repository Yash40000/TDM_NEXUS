'use client';

import { useCallback, useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { ActionIcon, Alert, Badge, Button, Drawer, Group, Modal, SegmentedControl, Select, Stack, Text, TextInput, Tooltip, UnstyledButton, useComputedColorScheme } from '@mantine/core';
import { IconAlertTriangle, IconApi, IconBraces, IconCheck, IconDatabase, IconFocusCentered, IconGitBranch, IconLayoutGrid, IconLink, IconPlayerPlay, IconPlus, IconSearch, IconSettings, IconSparkles, IconTrash, IconZoomIn, IconZoomOut } from '@tabler/icons-react';
import { Background, BackgroundVariant, ConnectionLineType, Handle, MarkerType, MiniMap, Position, ReactFlow, useEdgesState, useNodesState, type Connection, type Edge, type Node, type NodeProps, type ReactFlowInstance } from '@xyflow/react';
import { addFlowStep, autoLayoutFlow, connectFlowNodes, connectionIssue, disconnectedFlowSteps, FLOW_NODE_WIDTH, FLOW_OUTPUT, FLOW_START, flowEdgeId, flowPorts, graphForDefinition, removeFlowEdge, resolveFlowPositions } from './flow-graph';
import { isAiAgentStep, isAiTaskStep, isConditionStep, isHttpStep, isMapStep, type FlowDefinition, type FlowGraphEdge, type FlowKind, type FlowPort, type FlowPosition, type FlowStepKind, type RunEvidence } from './types';
import './flow-canvas.css';
import './flow-studio-workbench.css';
import { IconBrain, IconRepeat, IconRobot } from '@tabler/icons-react';
import { addCapability, attachmentDefinition, attachmentIssue, capabilityPort, connectAttachment } from './flow-attachments';
import type { AttachmentPort, CapabilityKind } from './types';
import { FlowModelBrowser, ModelProviderIcon } from './flow-model-browser';
import { FlowToolLibrary, IntegrationIcon, toolPresets } from './flow-tool-library';

export type FlowCanvasProps = {
  definition: FlowDefinition;
  readOnly: boolean;
  onChange: (definition: FlowDefinition) => void;
  onConfigure: (key: string) => void;
  onDeleteStep?: (key: string) => void;
  evidence?: RunEvidence[];
  runStatus?: string;
  recordIndex?: number;
  kind?: FlowKind;
  onRun?: () => void;
  runDisabledReason?: string;
  runLabel?: string;
  fitOnOpen?: boolean;
  followExecution?: boolean;
};

type CanvasKind = 'START' | 'OUTPUT' | 'MODEL' | 'MEMORY' | FlowStepKind;
type CanvasData = Record<string, unknown> & {
  kind: CanvasKind;
  categoryLabel?: string;
  resourcePort?: AttachmentPort;
  providerId?: string;
  integration?: string;
  title: string;
  subtitle: string;
  detail: string;
  method?: string;
  readOnly: boolean;
  disconnected: boolean;
  evidenceCount: number;
  runMode: boolean;
  passedCount: number;
  activeCount: number;
  failedCount: number;
  reviewCount: number;
  executionLabel?: string;
  status?: string;
  onConfigure: () => void;
  onAddCapability?: (port: AttachmentPort) => void;
  onRun?: () => void;
  runDisabledReason?: string;
  runLabel?: string;
  attachments?: Array<{ key: string; kind: 'model' | 'tool'; label: string; detail: string; passed: number; active: number; failed: number }>;
};
type CanvasNode = Node<CanvasData, 'flow-node'>;
type CanvasEdge = Edge<{ port: FlowPort | AttachmentPort; attachment?: boolean }>;
const nodeTypes = { 'flow-node': FlowCanvasNode };
const nodeIcons = { START: IconPlayerPlay, HTTP: IconApi, MAP: IconBraces, CONDITION: IconGitBranch, LOOP: IconRepeat, AI_TASK: IconSparkles, AI_AGENT: IconRobot, MODEL: IconSparkles, MEMORY: IconBrain, RETRIEVE: IconDatabase, OUTPUT: IconDatabase };
const nodeLabels = { START: 'Start', HTTP: 'HTTP request', MAP: 'Map fields', CONDITION: 'Condition', LOOP: 'Repeat until', AI_TASK: 'AI task', AI_AGENT: 'AI agent', MODEL: 'Chat model', MEMORY: 'Memory', RETRIEVE: 'Retrieve knowledge', OUTPUT: 'Output' };
const nodeColors = { START: '#0b9b81', HTTP: '#4782ec', MAP: '#7960d4', CONDITION: '#d59526', LOOP: '#c47a28', AI_TASK: '#b45ac7', AI_AGENT: '#a34ecc', MODEL: '#9368c5', MEMORY: '#b77830', RETRIEVE: '#168579', OUTPUT: '#0e9e9d' };
const NO_EVIDENCE: RunEvidence[] = [];
const INITIAL_ZOOM = 0.9;
const palette: Array<{ kind: FlowStepKind; label: string; description: string; search: string }> = [
  { kind: 'LOOP', label: 'Repeat until', description: 'Repeat a region until a condition is met', search: 'loop repeat until while iteration retry poll' },
  { kind: 'RETRIEVE', label: 'Retrieve knowledge', description: 'Documents, metadata or API evidence', search: 'rag retrieval document knowledge vector search database context' },
  { kind: 'HTTP', label: 'HTTP request', description: 'Call a connected API', search: 'rest api get post put request' },
  { kind: 'MAP', label: 'Map fields', description: 'Shape and bind values', search: 'transform mapping fields input values' },
  { kind: 'CONDITION', label: 'Condition', description: 'Choose a true or false path', search: 'if filter branch decision route condition' },
  { kind: 'AI_TASK', label: 'AI task', description: 'Analyze a requirement', search: 'ai model agent analyze requirement language prompt task' },
  { kind: 'AI_AGENT', label: 'AI agent', description: 'Model + optional tools', search: 'agent model chat conversation tools ai' }
];

export function FlowCanvas(props: FlowCanvasProps) {
  const { definition, readOnly, evidence = NO_EVIDENCE, runStatus, recordIndex, kind = 'GENERATE', runDisabledReason, runLabel = 'Run / Test' } = props;
  const colorScheme = useComputedColorScheme('light', { getInitialValueInEffect: true });
  const callbacks = useRef(props);
  const instance = useRef<ReactFlowInstance<CanvasNode, CanvasEdge> | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const pendingFinderNavigation = useRef(false);
  const [paletteSearch, setPaletteSearch] = useState('');
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [capabilityTarget, setCapabilityTarget] = useState<string | undefined>();
  const [capabilityFilter, setCapabilityFilter] = useState<AttachmentPort | undefined>();
  const [showOverview, setShowOverview] = useState(false);
  const [connectionOpen, setConnectionOpen] = useState(false);
  const [source, setSource] = useState<string | null>(FLOW_START);
  const [target, setTarget] = useState<string | null>(null);
  const [port, setPort] = useState<FlowPort>('next');
  const [connectionError, setConnectionError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [finderOpen, setFinderOpen] = useState(false);
  const [nodeSearch, setNodeSearch] = useState('');
  const [zoom, setZoom] = useState(INITIAL_ZOOM);
  const executingKey = props.followExecution && runStatus === 'RUNNING'
    ? evidence.filter(event => isActive(event.status)).at(-1)?.stepKey : undefined;
  useEffect(() => {
    if (!executingKey || !instance.current || !stageRef.current) return;
    const node = instance.current.getNode(executingKey);
    if (!node) return;
    const viewport = instance.current.getViewport();
    const x = node.position.x * viewport.zoom + viewport.x;
    const y = node.position.y * viewport.zoom + viewport.y;
    const width = (node.measured?.width || 240) * viewport.zoom;
    const height = (node.measured?.height || 160) * viewport.zoom;
    if (x < 24 || y < 45 || x + width > stageRef.current.clientWidth - 24 || y + height > stageRef.current.clientHeight - 55) {
      void instance.current.fitView({ nodes: [{ id: executingKey }], padding: 0.65, maxZoom: 0.9, duration: 250 });
    }
  }, [executingKey]);
  // Keep the first nodes readable on opening a flow. Fitting every node can shrink
  // long workflows too far; only the explicit Fit action changes to an overview.
  const [initialViewport] = useState(() => {
    const start = resolveFlowPositions(definition)[FLOW_START];
    return { x: 36 - start.x * INITIAL_ZOOM, y: 128 - start.y * INITIAL_ZOOM, zoom: INITIAL_ZOOM };
  });
  const configure = useCallback((key: string) => {
    if (key.startsWith('add:')) {
      const [, port, target] = key.split(':'); setCapabilityTarget(target); setCapabilityFilter(port as AttachmentPort); setPaletteSearch(''); setPaletteOpen(true);
    } else callbacks.current.onConfigure(key);
  }, []);
  const triggerRun = useCallback(() => callbacks.current.onRun?.(), []);
  const hasRunAction = !!props.onRun;
  // The model stores this callback for node click handlers; it never invokes it while rendering.
  // eslint-disable-next-line react-hooks/refs
  const model = useMemo(() => canvasModel(definition, readOnly, evidence, configure, runStatus, recordIndex, hasRunAction ? triggerRun : undefined, runDisabledReason, runLabel), [definition, readOnly, evidence, configure, runStatus, recordIndex, hasRunAction, triggerRun, runDisabledReason, runLabel]);
  const modelRef = useRef(model);
  const [nodes, setNodes, onNodesChange] = useNodesState<CanvasNode>(model.nodes);
  const [edges, setEdges, onEdgesChange] = useEdgesState<CanvasEdge>(model.edges);
  const nodesMeasured = nodes.length > 0 && nodes.every(node => !!node.measured?.width && !!node.measured?.height);
  useEffect(() => {
    if (!props.fitOnOpen || !nodesMeasured || !stageRef.current) return;
    let frame = 0;
    const fit = () => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(() => { void instance.current?.fitView({ padding: 0.16, maxZoom: 0.9, duration: 0 }); });
    };
    const resize = new ResizeObserver(fit);
    resize.observe(stageRef.current);
    fit();
    return () => { cancelAnimationFrame(frame); resize.disconnect(); };
  }, [props.fitOnOpen, nodesMeasured]);
  // React Flow emits selection and measurement updates of its own. Only model changes
  // replace this local interaction state, and they never notify the saved definition.
  const modelSignature = useMemo(() => JSON.stringify({ definition, readOnly, evidence, runStatus, recordIndex, hasRunAction, runDisabledReason, runLabel }), [definition, readOnly, evidence, runStatus, recordIndex, hasRunAction, runDisabledReason, runLabel]);
  useEffect(() => { callbacks.current = props; modelRef.current = model; }, [props, model]);
  useEffect(() => {
    setNodes((current) => {
      const prior = new Map(current.map((node) => [node.id, node]));
      return modelRef.current.nodes.map((node) => ({ ...node, selected: prior.get(node.id)?.selected || false, measured: prior.get(node.id)?.measured }));
    });
    setEdges((current) => {
      const prior = new Map(current.map((edge) => [edge.id, edge]));
      return modelRef.current.edges.map((edge) => ({ ...edge, selected: prior.get(edge.id)?.selected || false }));
    });
  }, [modelSignature, setNodes, setEdges]);

  const selectedNode = nodes.find((node) => node.selected);
  const selectedEdge = edges.find((edge) => edge.selected);
  const disconnected = disconnectedFlowSteps(definition);
  const visiblePalette = palette.filter((item) => !capabilityFilter && (item.kind !== 'AI_AGENT' || kind === 'AGENT') && (item.kind !== 'AI_TASK' || kind !== 'AGENT') && `${item.label} ${item.description} ${item.search}`.toLowerCase().includes(paletteSearch.toLowerCase()));
  const nodeChoices = [{ value: FLOW_START, label: 'Start · Run inputs' }, ...definition.steps.map((step) => ({ value: step.key, label: `${step.label || step.key} · ${step.key}` })), { value: FLOW_OUTPUT, label: 'Output · Collected results' }];
  const availablePorts = source ? flowPorts(definition, source) : ['next' as const];
  const effectivePort = availablePorts.includes(port) ? port : availablePorts[0] || 'next';
  const existingLink = graphForDefinition(definition).edges.find((edge) => edge.source === source && edge.port === effectivePort);
  const matchingNodes = nodes.filter((node) => `${node.data.title} ${node.id} ${node.data.kind} ${node.data.subtitle}`.toLowerCase().includes(nodeSearch.toLowerCase()));

  const updateGraph = (next: FlowDefinition) => {
    if (readOnly) return;
    setConnectionError(null);
    callbacks.current.onChange(next);
  };
  const connect = (link: FlowGraphEdge) => {
    if (readOnly) return false;
    const issue = connectionIssue(definition, link);
    if (issue) { setConnectionError(issue); return false; }
    const already = graphForDefinition(definition).edges.find((edge) => edge.source === link.source && edge.port === link.port);
    if (already?.target === link.target) return true;
    updateGraph(connectFlowNodes(definition, link));
    setNotice(`${nodeTitle(definition, link.source)} → ${nodeTitle(definition, link.target)} connected${link.port === 'next' ? '' : ` on ${link.port}`}.`);
    return true;
  };
  const onConnect = (connection: Connection) => {
    if (!connection.source || !connection.target) return;
    if (connection.sourceHandle?.startsWith('cap:')) {
      const link = { source: connection.source, target: connection.target, port: connection.sourceHandle.slice(4) as AttachmentPort };
      const issue = connection.targetHandle !== connection.sourceHandle ? 'Use the matching model, memory or tool port.' : attachmentIssue(definition, link);
      if (issue) { setConnectionError(issue); return; }
      updateGraph(connectAttachment(definition, link)); return;
    }
    connect({ source: connection.source, target: connection.target, port: asPort(connection.sourceHandle) });
  };
  const addResource = (resourceKind: CapabilityKind, model?: { providerId: string; model: string }) => {
    try {
      const agentKey = capabilityTarget || nodes.find(node => node.selected && node.data.kind === 'AI_AGENT')?.id || definition.steps.find(isAiAgentStep)?.key;
      const result = addCapability(definition, resourceKind, agentKey);
      if (model) result.definition = { ...result.definition, resources: result.definition.resources?.map(resource => resource.key === result.key ? { ...resource, config: { ...resource.config, ...model } } : resource) };
      updateGraph(result.definition); setPaletteOpen(false); callbacks.current.onConfigure(result.key);
    } catch (error) { setConnectionError(error instanceof Error ? error.message : 'Cannot add capability'); }
  };
  const addAppTool = (preset: typeof toolPresets[number], connectionId: string) => {
    try {
      const target = capabilityTarget || nodes.find(node => node.selected && node.data.kind === 'AI_AGENT')?.id || definition.steps.find(isAiAgentStep)?.key;
      const added = addCapability(definition, 'HTTP_TOOL', target);
      added.definition.resources = added.definition.resources?.map(resource => resource.key === added.key ? { ...resource, label: preset.tool.label, integration: preset.id, config: { ...preset.tool, allowStructuredResponse: true, key: resource.key, connectionId } } : resource);
      updateGraph(added.definition); setPaletteOpen(false); callbacks.current.onConfigure(added.key);
    } catch(error) { setConnectionError(error instanceof Error ? error.message : 'Cannot add tool'); }
  };
  const add = (kind: FlowStepKind) => {
    if (readOnly || definition.steps.length >= 12 || (kind === 'AI_TASK' && definition.steps.filter(isAiTaskStep).length >= 5)) return;
    if (kind === 'LOOP' && definition.steps.some(step => step.type === 'LOOP')) { setConnectionError('One bounded repeat region is supported per workflow.'); return; }
    let next = addFlowStep(definition, kind);
    const step = next.steps.at(-1)!;
    if (kind === 'AI_AGENT' && next.resources) next = addCapability(next, 'MODEL', step.key).definition;
    updateGraph(next);
    setPaletteOpen(false);
    setNotice(disconnectedFlowSteps(next).includes(step.key) ? `${step.label} added. Connect an incoming path to include it in execution.` : `${step.label} added ${kind === 'AI_TASK' ? 'at the start of the flow' : 'before Output'}.`);
    callbacks.current.onConfigure(step.key);
  };
  const persistPositions = (current: CanvasNode[]) => {
    if (readOnly) return;
    const graph = graphForDefinition(definition);
    const original = resolveFlowPositions(definition);
    const positions: Record<string, FlowPosition> = {};
    let changed = false;
    current.forEach((node) => {
      positions[node.id] = { x: Math.round(node.position.x), y: Math.round(node.position.y) };
      if (positions[node.id].x !== original[node.id]?.x || positions[node.id].y !== original[node.id]?.y) changed = true;
    });
    if (changed) updateGraph({ ...attachmentDefinition(definition), graph: { ...graph, positions } });
  };
  const autoLayout = () => {
    if (readOnly) return;
    const graph = graphForDefinition(definition);
    updateGraph({ ...definition, graph: { ...graph, positions: autoLayoutFlow(definition) } });
    requestAnimationFrame(() => { void instance.current?.fitView({ padding: 0.22, maxZoom: 1, duration: 280 }); });
    setNotice('Nodes arranged in execution order. Save the draft to keep this layout.');
  };
  const deleteSelection = () => {
    if (readOnly) return;
    if (selectedEdge) {
      updateGraph(selectedEdge.data?.attachment ? { ...attachmentDefinition(definition), attachments: attachmentDefinition(definition).attachments?.filter(edge => !(edge.source === selectedEdge.source && edge.target === selectedEdge.target)) } : removeFlowEdge(definition, selectedEdge.id));
      setNotice('Connection removed from the draft. Reconnect the path before publishing.');
    } else if (selectedNode && selectedNode.id !== FLOW_START && selectedNode.id !== FLOW_OUTPUT) callbacks.current.onDeleteStep?.(selectedNode.id);
  };
  const keyboard = (event: KeyboardEvent<HTMLDivElement>) => {
    if (isInputTarget(event.target)) return;
    if ((event.key === 'Delete' || event.key === 'Backspace') && !readOnly && (selectedEdge || selectedNode)) { event.preventDefault(); deleteSelection(); }
    if (event.key === 'Enter' && selectedNode) { event.preventDefault(); configure(selectedNode.id); }
  };
  const findNode = (node: CanvasNode) => {
    setNodes((current) => current.map((item) => ({ ...item, selected: item.id === node.id })));
    setEdges((current) => current.map((edge) => ({ ...edge, selected: false })));
    void instance.current?.fitView({ nodes: [{ id: node.id }], padding: 0.65, maxZoom: 1.15, duration: 280 });
    pendingFinderNavigation.current = true;
    setFinderOpen(false);
  };
  const finishFinderNavigation = () => {
    if (!pendingFinderNavigation.current) return;
    pendingFinderNavigation.current = false;
    // Let the modal release its scroll lock before bringing the focused graph into view.
    requestAnimationFrame(() => stageRef.current?.scrollIntoView({ block: 'center', inline: 'nearest' }));
  };

  return <section className="api-flow-builder" aria-label="Visual flow builder">
    <div className="api-flow-builder-toolbar">
      <div><Group gap={8}><Text fw={750} size="sm">{runStatus ? 'Execution graph' : 'Workflow canvas'}</Text><Badge variant="light" size="xs" color="gray">{definition.steps.length} nodes</Badge></Group><Text size="xs" c="dimmed">{runStatus ? `Recorded execution${recordIndex === undefined ? ' across this run' : ` for record ${recordIndex + 1}`}. Select a node to inspect its inputs and output.` : kind === 'AGENT' ? 'Connect agents in execution order. Use data in each agent to map the previous agent’s result.' : 'Connect nodes to define the path each record follows.'}</Text></div>
      <Group gap={6}>
        {!readOnly ? <Button size="xs" variant="light" leftSection={<IconPlus size={14} />} onClick={() => { setCapabilityTarget(undefined); setCapabilityFilter(undefined); setPaletteSearch(''); setPaletteOpen(true); }}>Add node</Button> : null}
        <Button size="xs" variant="default" leftSection={<IconSearch size={14} />} onClick={() => { setNodeSearch(''); setFinderOpen(true); }}>Find node</Button>
        {!readOnly ? <Button size="xs" variant="default" leftSection={<IconLink size={14} />} onClick={() => { setSource(selectedNode?.id !== FLOW_OUTPUT ? selectedNode?.id || FLOW_START : FLOW_START); setTarget(null); setConnectionError(null); setConnectionOpen(true); }}>Connect nodes</Button> : null}
        <Tooltip label="Fit all nodes"><ActionIcon variant="default" size={30} aria-label="Fit workflow canvas" onClick={() => void instance.current?.fitView({ padding: 0.22, maxZoom: 1, duration: 280 })}><IconFocusCentered size={17} /></ActionIcon></Tooltip>
        {!readOnly ? <Tooltip label="Arrange nodes in execution order"><ActionIcon variant="default" size={30} aria-label="Auto-layout flow nodes" onClick={autoLayout}><IconLayoutGrid size={17} /></ActionIcon></Tooltip> : null}
        <Tooltip label={showOverview ? 'Hide overview' : 'Show overview'}><ActionIcon variant={showOverview ? 'light' : 'default'} size={30} aria-label="Toggle canvas overview" aria-pressed={showOverview} onClick={() => setShowOverview(!showOverview)}><IconDatabase size={16} /></ActionIcon></Tooltip>
      </Group>
    </div>
    {connectionError && !connectionOpen ? <Alert color="orange" title="Connection not added" m="sm" withCloseButton onClose={() => setConnectionError(null)}>{connectionError}</Alert> : null}
    <div className={`api-flow-builder-body ${readOnly ? 'is-readonly' : ''}`}>
      <Drawer opened={paletteOpen && !readOnly} onClose={() => setPaletteOpen(false)} title="Add a workflow node" position="right" closeButtonProps={{ 'aria-label': 'Close node browser' }} size={380} className="flow-node-browser">
      <aside className="api-flow-palette" aria-label="Node palette">
        <Text size="xs" fw={750} tt="uppercase" c="dimmed" mb={10}>{capabilityFilter ? `Attach ${capabilityFilter}` : 'Add a node'}</Text>
        {capabilityTarget ? <Text size="sm" mb="sm">Connects to {nodes.find(node => node.id === capabilityTarget)?.data.title || capabilityTarget}</Text> : null}
        {kind === 'AGENT' && capabilityFilter === 'model' ? <Text size="xs" c="dimmed" mb="sm">Choose a model to add its configured node.</Text> : null}
        <TextInput data-autofocus aria-label="Search node types" placeholder="Search API, condition, mapping, agent, knowledge…" leftSection={<IconSearch size={14} />} size="sm" value={paletteSearch} onChange={(event) => setPaletteSearch(event.currentTarget.value)} mb="sm" />
        <Stack gap={7}>{visiblePalette.map((item) => { const Icon = nodeIcons[item.kind]; const disabled = definition.steps.length >= 12 || (item.kind === 'AI_TASK' && definition.steps.filter(isAiTaskStep).length >= 5); return <UnstyledButton key={item.kind} className={`api-flow-palette-node is-${item.kind.toLowerCase()}`} aria-label={`Add ${item.label} node`} disabled={disabled} onClick={() => add(item.kind)}><span className="api-flow-palette-icon"><Icon size={18} /></span><span><strong>{item.label}</strong><small>{item.description}</small></span><IconPlus size={14} className="api-flow-palette-plus" /></UnstyledButton>; })}</Stack>
        {!visiblePalette.length && !capabilityFilter && kind !== 'AGENT' ? <Text size="xs" c="dimmed">No node types match that search.</Text> : null}
        {kind === 'AGENT' && capabilityFilter !== 'model' ? <Stack gap={7} mt="lg"><Text size="xs" c="dimmed" fw={700}>AGENT CAPABILITIES</Text>{([{ kind: 'MODEL', label: 'Chat model', description: 'Provider and model for an agent', icon: IconSparkles }, { kind: 'MEMORY', label: 'Memory', description: 'Continue a bounded conversation', icon: IconBrain }, { kind: 'DOCUMENT_TOOL', label: 'Document knowledge', description: 'Search uploaded Markdown .md and text files', icon: IconDatabase }, { kind: 'HTTP_TOOL', label: 'HTTP tool', description: 'Let an agent call an API', icon: IconApi }, { kind: 'ARCHITECTURE_TOOL', label: 'Find Entity Architecture', description: 'Discover authorized architectures and saved extracts', icon: IconDatabase }, { kind: 'SAVED_FLOW_TOOL', label: 'Run Saved Flow', description: 'Execute a bounded read-only child flow', icon: IconApi }, { kind: 'AGENT', label: 'Sub-agent', description: 'Delegate a task to a specialist', icon: IconRobot }] as const).filter(item => (!capabilityFilter || capabilityPort(item.kind) === capabilityFilter) && `${item.label} ${item.description}`.toLowerCase().includes(paletteSearch.toLowerCase())).map(item => <UnstyledButton key={item.kind} className="api-flow-palette-node" aria-label={`Add ${item.label} node`} onClick={() => { if (item.kind === 'MODEL') { setCapabilityFilter('model'); setPaletteSearch(''); } else addResource(item.kind); }}><span className="api-flow-palette-icon"><item.icon size={22} /></span><span><strong>{item.label}</strong><small>{item.description}</small></span><IconPlus size={16} /></UnstyledButton>)}</Stack> : null}
        {kind === 'AGENT' && capabilityFilter === 'model' ? <FlowModelBrowser search={paletteSearch} onChoose={(providerId, model) => addResource('MODEL', { providerId, model })} /> : null}
        {kind === 'AGENT' && (!capabilityFilter || capabilityFilter === 'tool') ? <FlowToolLibrary search={paletteSearch} onChoose={addAppTool} /> : null}
        <div className="api-flow-palette-context"><Text size="xs" fw={650}>Workflow settings</Text><Button variant="subtle" color="gray" size="compact-xs" leftSection={<IconPlayerPlay size={13} />} onClick={() => configure(FLOW_START)}>{kind === 'AGENT' ? 'Configure user inputs' : 'Configure run inputs'}</Button><Button variant="subtle" color="gray" size="compact-xs" leftSection={<IconDatabase size={13} />} onClick={() => configure(FLOW_OUTPUT)}>Configure output</Button></div>
        <div className="api-flow-palette-help"><IconLink size={15} /><Text size="xs" c="dimmed">Drag between ports or use Connect nodes. Conditions choose one branch; joined paths continue together.</Text></div>
        <Text size="xs" c="dimmed" mt="sm">{kind === 'AGENT' ? 'Agents choose among attached tools within a fixed iteration limit. Dashed capability cards are not execution branches.' : 'AI tasks run once before record processing, with up to five model calls per run.'}</Text>
      </aside></Drawer>
      <div className="api-flow-canvas-stage" ref={stageRef}>
        <div className="flow-canvas-side-rail">{!readOnly ? <Tooltip label="Add node"><ActionIcon variant="default" size={40} aria-label="Open node sidebar" onClick={() => { setCapabilityTarget(undefined); setCapabilityFilter(undefined); setPaletteSearch(''); setPaletteOpen(true); }}><IconPlus size={23} /></ActionIcon></Tooltip> : null}<Tooltip label="Search canvas"><ActionIcon variant="default" size={40} aria-label="Search canvas nodes" onClick={() => { setNodeSearch(''); setFinderOpen(true); }}><IconSearch size={21} /></ActionIcon></Tooltip></div>
        <ReactFlow<CanvasNode, CanvasEdge>
          nodes={nodes} edges={edges} nodeTypes={nodeTypes} onNodesChange={onNodesChange} onEdgesChange={onEdgesChange}
          onInit={(value) => { instance.current = value; }} onConnect={onConnect}
          onNodeDoubleClick={(_, node) => configure(node.id)}
          onNodeDragStop={(_, node, selected) => { const changed = new Map([node, ...selected].map((item) => [item.id, item])); persistPositions((instance.current?.getNodes() || nodes).map((item) => changed.get(item.id) || item)); }}
          onKeyDown={keyboard} onKeyUp={(event) => { if (event.key.startsWith('Arrow') && !isInputTarget(event.target)) persistPositions(instance.current?.getNodes() || nodes); }}
          onMove={(_, viewport) => setZoom(viewport.zoom)}
          isValidConnection={(connection) => !readOnly && (connection.sourceHandle?.startsWith('cap:') ? connection.targetHandle === connection.sourceHandle && !attachmentIssue(definition, { source: connection.source, target: connection.target, port: connection.sourceHandle.slice(4) as AttachmentPort }) : !connection.targetHandle?.startsWith('cap:') && !connectionIssue(definition, { source: connection.source, target: connection.target, port: asPort(connection.sourceHandle) }))}
          nodesDraggable={!readOnly} nodesConnectable={!readOnly} nodesFocusable edgesFocusable elementsSelectable
          deleteKeyCode={null} multiSelectionKeyCode={['Control', 'Meta']} selectionKeyCode="Shift"
          defaultViewport={initialViewport} fitView={props.fitOnOpen} fitViewOptions={{ padding: 0.16, maxZoom: 0.9 }} minZoom={0.22} maxZoom={1.7}
          connectionLineType={ConnectionLineType.SmoothStep} snapToGrid snapGrid={[12, 12]}
          attributionPosition="bottom-right" aria-label="Flow graph canvas"
        >
          <Background variant={BackgroundVariant.Dots} gap={22} size={1.2} color="var(--flow-canvas-dot)" />
          {showOverview ? <MiniMap pannable zoomable style={{ width: 146, height: 94 }} nodeColor={(node) => nodeColors[node.data.kind as CanvasKind]} nodeStrokeWidth={0} maskColor={colorScheme === 'dark' ? 'rgba(17, 27, 40, 0.62)' : 'rgba(237, 242, 248, 0.65)'} className="api-flow-canvas-minimap" /> : null}
        </ReactFlow>
        <div className="api-flow-canvas-topline"><span className="api-flow-live-dot" />{runStatus ? runStatus.toLowerCase().replaceAll('_', ' ') : readOnly ? 'Read-only view' : 'Draft workspace'}<span>·</span>{graphForDefinition(definition).edges.length} connections{disconnected.length ? <span className="api-flow-unconnected"><IconAlertTriangle size={12} />{disconnected.length} unconnected</span> : null}</div>
        {runStatus ? <div className="api-flow-canvas-legend" aria-label="Execution status legend"><span><i className="is-passed" />Passed</span><span><i className="is-active" />Active</span><span><i className="is-failed" />Failed</span><span><i className="is-unrun" />No evidence</span></div> : null}
        <div className="api-flow-canvas-zoom"><ActionIcon variant="subtle" color="gray" aria-label="Zoom out flow canvas" onClick={() => void instance.current?.zoomOut({ duration: 180 })}><IconZoomOut size={17} /></ActionIcon><span>{Math.round(zoom * 100)}%</span><ActionIcon variant="subtle" color="gray" aria-label="Zoom in flow canvas" onClick={() => void instance.current?.zoomIn({ duration: 180 })}><IconZoomIn size={17} /></ActionIcon></div>
        <div className={`api-flow-canvas-selection ${!selectedEdge && !selectedNode ? 'is-empty' : ''}`} aria-live="polite">{selectedEdge ? <><IconLink size={15} /><span>{nodeTitle(definition, selectedEdge.source)} <span className="api-flow-selection-port">{selectedEdge.data?.port === 'next' ? '→' : `· ${selectedEdge.data?.port} →`}</span> {nodeTitle(definition, selectedEdge.target)}</span>{!readOnly ? <Button color="red" variant="subtle" size="compact-xs" leftSection={<IconTrash size={13} />} onClick={deleteSelection}>Remove connection</Button> : null}</> : selectedNode ? <><span className={`api-flow-selected-dot is-${selectedNode.data.kind.toLowerCase()}`} /><span>{selectedNode.data.title}</span><Button size="compact-xs" variant="subtle" leftSection={<IconSettings size={13} />} onClick={() => configure(selectedNode.id)}>{readOnly ? 'Inspect node' : 'Configure node'}</Button>{!readOnly && selectedNode.id !== FLOW_START && selectedNode.id !== FLOW_OUTPUT && props.onDeleteStep ? <ActionIcon size="sm" color="red" variant="subtle" aria-label={`Delete node ${selectedNode.data.title}`} onClick={deleteSelection}><IconTrash size={14} /></ActionIcon> : null}</> : <Text size="xs" c="dimmed">Double-click a node to configure · Drag the canvas to pan</Text>}</div>
      </div>
    </div>
    <div className={`api-flow-builder-status ${!notice && !disconnected.length ? 'is-quiet' : ''}`}><Text size="xs" c={disconnected.length ? 'orange' : 'dimmed'} role="status">{notice || (runStatus ? 'Execution uses the frozen definition. Inspect any node to review its recorded inputs and output.' : disconnected.length ? `${disconnected.length} node${disconnected.length > 1 ? 's need' : ' needs'} an incoming connection before publishing.` : readOnly ? 'Inspect nodes and recorded evidence. Choose Edit draft to change this workflow.' : 'Layout changes stay in this draft until you save. Use Tab and Enter to inspect nodes; arrow keys move selected nodes.')} </Text></div>
    <Modal opened={connectionOpen && !readOnly} onClose={() => setConnectionOpen(false)} title="Connect workflow nodes" size="md">
      <Stack gap="md"><Text size="sm" c="dimmed">Choose a source output and a destination. Each output port connects to one next node; several paths can join at the same destination.</Text>{connectionError ? <Alert color="orange">{connectionError}</Alert> : null}<Select label="Source node" searchable data={nodeChoices.filter((item) => item.value !== FLOW_OUTPUT)} value={source} onChange={(value) => { setSource(value); setPort(value ? flowPorts(definition, value)[0] || 'next' : 'next'); setConnectionError(null); }} /><div><Text size="sm" fw={500} mb={6}>Output port</Text><SegmentedControl fullWidth aria-label="Source output port" data={availablePorts.map((value) => ({ value, label: value === 'next' ? 'Next' : value === 'true' ? 'True' : value === 'repeat' ? 'Repeat' : 'False' }))} value={effectivePort} onChange={(value) => setPort(value as FlowPort)} /></div><Select label="Target node" searchable data={nodeChoices.filter((item) => item.value !== FLOW_START && item.value !== source)} value={target} onChange={setTarget} />{existingLink ? <Text size="xs" c="dimmed">This replaces the current {effectivePort} connection to {nodeTitle(definition, existingLink.target)}.</Text> : null}<Group justify="flex-end"><Button variant="default" onClick={() => setConnectionOpen(false)}>Cancel</Button><Button leftSection={<IconLink size={15} />} disabled={!source || !target} onClick={() => { if (source && target && connect({ source, target, port: effectivePort })) setConnectionOpen(false); }}>Connect</Button></Group></Stack>
    </Modal>
    <Modal opened={finderOpen} onClose={() => setFinderOpen(false)} onExitTransitionEnd={finishFinderNavigation} title="Find a workflow node" size="md"><TextInput aria-label="Search workflow nodes" placeholder="Search name, key, path, or node type" leftSection={<IconSearch size={16} />} value={nodeSearch} onChange={(event) => setNodeSearch(event.currentTarget.value)} mb="md" /><Stack gap={7}>{matchingNodes.map((node) => { const Icon = nodeIcons[node.data.kind]; return <UnstyledButton key={node.id} className="api-flow-node-search-result" aria-label={`Locate node ${node.data.title}`} onClick={() => findNode(node)}><Icon size={19} /><span><strong>{node.data.title}</strong><small>{nodeLabels[node.data.kind]} · {node.id}</small></span><IconFocusCentered size={16} /></UnstyledButton>; })}</Stack>{!matchingNodes.length ? <Text size="sm" c="dimmed">No nodes match your search.</Text> : null}</Modal>
  </section>;
}

function FlowCanvasNode({ id, data, selected }: NodeProps<CanvasNode>) {
  const Icon = nodeIcons[data.kind];
  const failed = data.failedCount > 0;
  const awaitingReview = !failed && data.reviewCount > 0;
  return <article className={`api-flow-graph-node is-${data.kind.toLowerCase()} ${data.resourcePort ? 'is-capability' : ''} ${selected ? 'is-selected' : ''} ${data.disconnected ? 'is-disconnected' : ''} ${data.runMode && data.activeCount ? 'is-executing' : ''} ${data.runMode && data.passedCount ? 'has-passed' : ''} ${data.runMode && data.failedCount ? 'has-failure' : ''} ${awaitingReview ? 'needs-review' : ''}`} data-node-key={id}>
    {data.kind !== 'START' && !data.resourcePort ? <Handle type="target" position={Position.Left} id="input" isConnectable={!data.readOnly} aria-label={`${data.title} input`} title={`Connect to ${data.title}`} /> : null}
    {data.kind === 'LOOP' ? <><Handle type="source" position={Position.Bottom} id="repeat" isConnectable={!data.readOnly} aria-label={`${data.title} repeat output`} title="Repeat region" /><span className="flow-repeat-label">Repeat</span></> : null}
    {data.resourcePort ? <Handle type="source" position={Position.Top} id={`cap:${data.resourcePort}`} isConnectable={!data.readOnly} aria-label={`${data.title} ${data.resourcePort} capability`} /> : null}
    {data.kind === 'AI_AGENT' ? <div className="flow-agent-ports">{(['model', 'memory', 'tool'] as const).map((port, index) => <span key={port} style={{ left: `${20 + index * 30}%` }}><Handle type="target" position={Position.Bottom} id={`cap:${port}`} isConnectable={!data.readOnly} aria-label={`${data.title} ${port} port`} /><small>{port}</small>{!data.readOnly ? <button className="nodrag nopan" type="button" aria-label={`Add ${port} to ${data.title}`} onClick={event => { event.stopPropagation(); data.onAddCapability?.(port); }}><IconPlus size={13} /></button> : null}</span>)}</div> : null}
    <header><span className="api-flow-graph-node-icon">{data.integration ? <IntegrationIcon id={data.integration} /> : data.kind === 'MODEL' && data.providerId ? <ModelProviderIcon provider={data.providerId} /> : <Icon size={21} stroke={1.65} />}</span><div><small>{data.categoryLabel || nodeLabels[data.kind]}</small><strong title={data.title}>{data.title}</strong></div><button type="button" className="api-flow-node-configure nodrag nopan" aria-label={`${data.readOnly ? 'Inspect' : 'Configure'} node ${data.title}`} onClick={(event) => { event.stopPropagation(); data.onConfigure(); }}><IconSettings size={15} /></button></header>
    <div className="api-flow-graph-node-description">{data.method ? <span className="api-flow-node-method">{data.method}</span> : null}<span title={data.subtitle}>{data.subtitle}</span></div>
    <footer><span>{data.runMode ? data.executionLabel : data.detail}</span>{data.runMode && data.activeCount ? <span className="api-flow-node-running" aria-label="Node is executing" /> : data.evidenceCount ? <span className={`api-flow-node-evidence ${failed ? 'is-failed' : awaitingReview ? 'is-review' : ''}`} title={data.status}>{failed || awaitingReview ? <IconAlertTriangle size={11} /> : <IconCheck size={11} />}{data.evidenceCount}</span> : data.disconnected ? <IconAlertTriangle size={13} aria-label="Node is not connected from Start" /> : null}</footer>
    {data.kind === 'START' && data.onRun ? <div className="api-flow-start-action nodrag nopan" title={data.runDisabledReason}><Button size="compact-xs" variant="light" color="teal" leftSection={<IconPlayerPlay size={13} />} disabled={!!data.runDisabledReason} onClick={(event) => { event.stopPropagation(); data.onRun?.(); }}>{data.runLabel}</Button>{data.runDisabledReason ? <small>{data.runDisabledReason}</small> : null}</div> : null}
    {data.attachments ? <section className="api-flow-agent-attachments" aria-label={`${data.title} attached capabilities`}><small>ATTACHED CAPABILITIES · NOT FLOW EDGES</small>{data.attachments.map((attachment) => <button type="button" key={attachment.key} className={`api-flow-agent-attachment nodrag nopan ${attachment.active ? 'is-active' : attachment.failed ? 'is-failed' : attachment.passed ? 'is-passed' : ''}`} data-attachment-key={attachment.key} aria-label={`${data.readOnly ? 'Inspect' : 'Configure'} ${attachment.kind === 'model' ? 'attached model' : 'attached tool'} ${attachment.label}`} onClick={(event) => { event.stopPropagation(); data.onConfigure(); }}>{attachment.kind === 'model' ? <IconSparkles size={17} /> : <IconApi size={17} />}<span><strong>{attachment.label}</strong><small>{attachment.detail}</small>{data.runMode ? <small>{attachment.passed ? `${attachment.passed} passed` : ''}{attachment.active ? `${attachment.passed ? ' · ' : ''}${attachment.active} active` : ''}{attachment.failed ? `${attachment.passed || attachment.active ? ' · ' : ''}${attachment.failed} failed` : ''}{!attachment.passed && !attachment.active && !attachment.failed ? 'No recorded call' : ''}</small> : null}</span></button>)}</section> : null}
    {data.kind === 'CONDITION' ? <><Handle type="source" position={Position.Right} id="true" style={{ top: 52 }} isConnectable={!data.readOnly} aria-label={`${data.title} true output`} title="True path" /><span className="api-flow-port-label is-true">true</span><Handle type="source" position={Position.Right} id="false" style={{ top: 112 }} isConnectable={!data.readOnly} aria-label={`${data.title} false output`} title="False path" /><span className="api-flow-port-label is-false">false</span></> : data.kind !== 'OUTPUT' && !data.resourcePort ? <Handle type="source" position={Position.Right} id="next" isConnectable={!data.readOnly} aria-label={`${data.title} next output`} title="Next node" /> : null}
  </article>;
}

function canvasModel(definition: FlowDefinition, readOnly: boolean, allEvidence: RunEvidence[], configure: (key: string) => void, runStatus?: string, recordIndex?: number, onRun?: () => void, runDisabledReason?: string, runLabel?: string): { nodes: CanvasNode[]; edges: CanvasEdge[] } {
  definition = attachmentDefinition(definition);
  const evidence = recordIndex === undefined ? allEvidence : allEvidence.filter((event) => event.recordIndex === recordIndex || event.recordIndex < 0);
  const positions = resolveFlowPositions(definition);
  const disconnected = new Set(disconnectedFlowSteps(definition));
  const make = (id: string, data: Pick<CanvasData, 'kind' | 'title' | 'subtitle' | 'detail' | 'method'>): CanvasNode => {
    const events = evidence.filter((event) => event.stepKey === id || event.parentStepKey === id && isFailure(event.status));
    const passedCount = events.filter((event) => isPassed(event.status)).length;
    const activeCount = events.filter((event) => isActive(event.status)).length;
    const failedCount = events.filter((event) => isFailure(event.status)).length;
    const reviewCount = ['AI_TASK', 'AI_AGENT', 'LOOP'].includes(data.kind) ? events.filter(requestsReview).length : 0;
    const uncertainCount = events.filter((event) => /UNKNOWN|RECOVERY/.test(event.status)).length;
    const status = uncertainCount ? 'UNKNOWN_OUTCOME' : failedCount ? 'FAILED' : reviewCount ? 'NEEDS_REVIEW' : activeCount ? 'RUNNING' : passedCount ? 'PASSED' : undefined;
    const executionLabel = !runStatus ? undefined : reviewCount ? 'Human review requested' : events.length ? `${passedCount} passed${activeCount ? ` · ${activeCount} active` : ''}${failedCount > uncertainCount ? ` · ${failedCount - uncertainCount} failed` : ''}${uncertainCount ? ` · ${uncertainCount} uncertain` : ''}` : id === FLOW_START ? evidence.length ? 'Run started' : runStatus === 'RUNNING' ? 'Starting' : ['PENDING_APPROVAL', 'APPROVED'].includes(runStatus) ? 'Awaiting launch' : 'Run stopped' : id === FLOW_OUTPUT ? runStatus === 'COMPLETED' ? 'Output completed' : runStatus === 'RUNNING' ? 'Collecting results' : ['PENDING_APPROVAL', 'APPROVED'].includes(runStatus) ? 'Output pending' : 'No completed output' : runStatus === 'RUNNING' ? 'Waiting for execution' : ['PENDING_APPROVAL', 'APPROVED'].includes(runStatus) ? 'Awaiting launch' : 'No recorded execution';
    return { id, type: 'flow-node', position: positions[id] || { x: 60, y: 90 }, width: FLOW_NODE_WIDTH, draggable: !readOnly, connectable: !readOnly, deletable: false, ariaLabel: `${data.title}, ${nodeLabels[data.kind]} node${executionLabel ? `, ${executionLabel}` : ''}`, data: { ...data, readOnly, disconnected: disconnected.has(id), evidenceCount: events.length, passedCount, activeCount, failedCount, reviewCount, runMode: !!runStatus, executionLabel, status, onConfigure: () => configure(id), onAddCapability: port => configure(`add:${port}:${id}`), ...(id === FLOW_START ? { onRun, runDisabledReason, runLabel } : {}) } };
  };
  const agentFlow = definition.steps.some(isAiAgentStep);
  const nodes = [make(FLOW_START, { kind: 'START', title: 'Start', subtitle: agentFlow ? 'User inputs' : 'Run inputs & generators', detail: agentFlow ? `${Object.keys(definition.inputs).length} user fields · shared across agents` : `${Object.keys(definition.inputs).length} inputs · ${Object.keys(definition.generators).length} generators` }), ...definition.steps.map((step) => {
    if (step.type === 'LOOP') return make(step.key, { kind: 'LOOP', title: step.label, subtitle: 'Continue when condition is met', detail: `Maximum ${step.maxIterations} body executions` });
    if (step.type === 'RETRIEVE') return make(step.key, { kind: 'RETRIEVE', title: step.label || 'Retrieve knowledge', subtitle: step.source === 'ENTITY' ? 'Linked entity metadata' : step.source === 'API' ? 'API search results' : 'Run documents', detail: `Up to ${step.topK} passages · source citations` });
    if (isHttpStep(step)) return make(step.key, { kind: 'HTTP', title: step.label || 'HTTP request', subtitle: step.path || 'Configure request path', method: step.method, detail: `${step.pagination ? 'Paginated · ' : ''}HTTP ${step.expectedStatus} · ${step.assertions.length} assertions` });
    if (isMapStep(step)) return make(step.key, { kind: 'MAP', title: step.label || 'Map fields', subtitle: Object.keys(step.values).join(', ') || 'Configure field mappings', detail: `${Object.keys(step.values).length} mapped fields` });
    if (isConditionStep(step)) return make(step.key, { kind: 'CONDITION', title: step.label || 'Condition', subtitle: `${shortValue(step.condition.left)} ${conditionSymbol(step.condition.operator)}${step.condition.operator === 'IS_EMPTY' ? '' : ` ${shortValue(step.condition.right)}`}`, detail: 'Routes one active branch' });
    if (isAiAgentStep(step)) {
      const node = make(step.key, { kind: 'AI_AGENT', title: step.label || 'AI agent', subtitle: 'Model-led conversation', detail: `Up to ${step.maxIterations} iterations · ${step.tools.length} tools` });
      node.data.detail = `${definition.attachments?.filter(edge => edge.target === step.key).length || 0} capabilities · ${step.maxIterations} iterations`;
      return node;
    }
    return make(step.key, { kind: 'AI_TASK', title: step.label || 'Analyze requirement', subtitle: step.model || 'Choose a provider & model', detail: `${Object.keys(step.responseFields).length} structured outputs · once per run` });
  }), make(FLOW_OUTPUT, { kind: 'OUTPUT', title: 'Output', subtitle: 'Collect typed results', detail: `${Object.keys(definition.output).length} fields · CSV / JSON / XLSX` })];
  const edges = graphForDefinition(definition).edges.map((edge): CanvasEdge => {
    const sourceIsAi = ['AI_TASK', 'AI_AGENT', 'LOOP'].includes(definition.steps.find((step) => step.key === edge.source)?.type || '');
    const traversals = edge.source === FLOW_START ? evidence.filter((event) => event.stepKey === edge.target).length : evidence.filter((event) => event.stepKey === edge.source && isPassed(event.status) && !(sourceIsAi && requestsReview(event)) && ((edge.port === 'next' && !evidencePort(event)) || evidencePort(event) === edge.port)).length;
    const inProgress = runStatus === 'RUNNING' && traversals > 0 && evidence.some((event) => event.stepKey === edge.target && isActive(event.status));
    const color = runStatus ? inProgress ? '#4782ec' : traversals ? edge.port === 'false' ? '#d29730' : '#159d81' : '#c3cdd9' : edge.port === 'true' ? '#159d81' : edge.port === 'false' ? '#d29730' : '#859ab2';
    const branchLabel = edge.port === 'next' ? '' : edge.port === 'true' ? 'True' : edge.port === 'repeat' ? 'Repeat' : 'False';
    const label = runStatus && traversals ? `${branchLabel ? `${branchLabel} · ` : ''}${traversals}` : branchLabel || undefined;
    return { id: flowEdgeId(edge), source: edge.source, target: edge.target, sourceHandle: edge.port, targetHandle: 'input', type: 'smoothstep', data: { port: edge.port }, animated: inProgress, style: { stroke: color, strokeWidth: traversals || inProgress ? 2.8 : 1.8, opacity: runStatus && !traversals && !inProgress ? 0.7 : 1 }, markerEnd: { type: MarkerType.ArrowClosed, color, width: 17, height: 17 }, label, labelStyle: { fill: color, fontSize: 11, fontWeight: 700 }, labelBgStyle: { fill: 'var(--mantine-color-body)' }, labelBgPadding: [7, 4], labelBgBorderRadius: 5, interactionWidth: 24, ariaLabel: `${nodeTitle(definition, edge.source)} ${edge.port} to ${nodeTitle(definition, edge.target)}${runStatus ? `, ${traversals} recorded traversals` : ''}`, deletable: false };
  });
  const placed = new Map(nodes.map(node => [node.id, node.position]));
  const pending = [...(definition.resources || [])];
  let row = 0;
  while (pending.length) {
    const index = pending.findIndex(resource => definition.attachments?.some(edge => edge.source === resource.key && placed.has(edge.target)));
    const resource = pending.splice(index < 0 ? 0 : index, 1)[0];
    const owner = definition.attachments?.find(edge => edge.source === resource.key && placed.has(edge.target));
    const anchor = owner ? placed.get(owner.target)! : { x: 60, y: 120 };
    const siblings = definition.attachments?.filter(edge => edge.target === owner?.target) || [];
    const slot = Math.max(0, siblings.findIndex(edge => edge.source === resource.key));
    const position = definition.graph?.positions?.[resource.key] || { x: anchor.x + slot * (FLOW_NODE_WIDTH + 50), y: anchor.y + 270 + (owner ? 0 : row++ * 200) };
    if (!definition.graph?.positions?.[resource.key]) while ([...placed.values()].some(point => Math.abs(point.x - position.x) < FLOW_NODE_WIDTH + 30 && Math.abs(point.y - position.y) < 190)) position.y += 220;
    const nodeKind: CanvasKind = resource.kind === 'AGENT' ? 'AI_AGENT' : resource.kind === 'HTTP_TOOL' ? 'HTTP' : resource.kind === 'DOCUMENT_TOOL' || resource.kind === 'ARCHITECTURE_TOOL' ? 'RETRIEVE' : resource.kind === 'SAVED_FLOW_TOOL' ? 'HTTP' : resource.kind;
    const node = make(resource.key, { kind: nodeKind, title: resource.label, subtitle: resource.kind === 'MODEL' ? String(resource.config.model || 'Choose model') : resource.kind === 'MEMORY' ? `${resource.config.window || 3} previous exchanges` : resource.kind === 'HTTP_TOOL' ? `${resource.config.method} ${resource.config.path}` : resource.kind === 'DOCUMENT_TOOL' ? `Run input: ${resource.config.documentInput}` : resource.kind === 'ARCHITECTURE_TOOL' || resource.kind === 'SAVED_FLOW_TOOL' ? `${Array.isArray(resource.config.flowIds) ? resource.config.flowIds.length : 0} approved flows` : 'Delegated specialist', detail: owner ? `Connected ${capabilityPort(resource.kind)}` : 'Not connected' });
    node.position = position; node.data.resourcePort = capabilityPort(resource.kind); node.data.disconnected = !owner;
    if (resource.kind === 'MODEL') node.data.providerId = String(resource.config.providerId || '');
    node.data.integration = resource.integration;
    if (resource.kind === 'ARCHITECTURE_TOOL') node.data.categoryLabel = 'Architecture discovery';
    if (resource.kind === 'SAVED_FLOW_TOOL') node.data.categoryLabel = 'Saved flow execution';
    // Capability activity is derived from recorded runtime events, never simulated.
    const activity = evidence.filter(event => event.stepKey === resource.key || (resource.kind === 'AGENT' ? event.parentStepKey === resource.key && isFailure(event.status) : definition.attachments?.some(edge => edge.source === resource.key && edge.target === event.parentStepKey) && (resource.kind === 'MODEL' ? /MODEL/.test(event.type || '') : resource.kind === 'HTTP_TOOL' ? event.toolKey === resource.key || event.toolKey === resource.config.key : false)));
    node.data.passedCount = activity.filter(event => isPassed(event.status)).length;
    node.data.activeCount = activity.filter(event => isActive(event.status)).length;
    node.data.failedCount = activity.filter(event => isFailure(event.status)).length;
    node.data.evidenceCount = activity.length;
    node.data.status = node.data.failedCount ? 'FAILED' : node.data.activeCount ? 'RUNNING' : node.data.passedCount ? 'PASSED' : undefined;
    node.data.executionLabel = resource.kind === 'MEMORY' ? 'Bounded conversation context' : `${node.data.passedCount} completed calls${node.data.failedCount ? ` · ${node.data.failedCount} failed` : ''}${node.data.activeCount ? ' · running' : ''}`;
    nodes.push(node); placed.set(resource.key, position);
  }
  for (const edge of definition.attachments || []) {
    const node = nodes.find(item => item.id === edge.source);
    edges.push({ id: `cap:${edge.source}:${edge.target}`, source: edge.source, target: edge.target, sourceHandle: `cap:${edge.port}`, targetHandle: `cap:${edge.port}`, type: 'default', data: { port: edge.port, attachment: true }, animated: !!node?.data.activeCount, style: { stroke: node?.data.failedCount ? '#d26262' : node?.data.passedCount ? '#159d81' : '#9988ae', strokeDasharray: '5 5', strokeWidth: 1.8 }, label: edge.port, labelStyle: { fontSize: 10 }, labelBgStyle: { fill: 'var(--mantine-color-body)' }, interactionWidth: 24, deletable: false, ariaLabel: `${edge.source} ${edge.port} attachment to ${edge.target}` });
  }
  return { nodes, edges };
}

function nodeTitle(definition: FlowDefinition, key: string) { return key === FLOW_START ? 'Start' : key === FLOW_OUTPUT ? 'Output' : definition.steps.find((step) => step.key === key)?.label || key; }
function asPort(value: string | null | undefined): FlowPort { return value === 'true' || value === 'false' || value === 'repeat' ? value : 'next'; }
function shortValue(value: unknown): string { const text = typeof value === 'string' ? value || '…' : JSON.stringify(value) ?? '…'; return text.length > 60 ? `${text.slice(0, 57)}…` : text; }
function conditionSymbol(operator: string): string { return ({ EQUALS: '=', NOT_EQUALS: '≠', GREATER_THAN: '>', LESS_THAN: '<', IS_EMPTY: 'is empty' } as Record<string, string>)[operator] || operator; }
function isInputTarget(target: EventTarget | null): boolean { return target instanceof Element && !!target.closest('input,textarea,select,[contenteditable="true"]'); }
function isPassed(status: string) { return ['PASSED', 'COMPLETED', 'SUCCEEDED', 'SUCCESS'].includes(status); }
function isActive(status: string) { return ['INTENT', 'SENDING', 'REQUESTED', 'RUNNING'].includes(status); }
function isFailure(status: string) { return /FAILED|UNKNOWN|RECOVERY|ERROR/.test(status); }
function evidencePort(event: RunEvidence): string | undefined { return event.branch || event.port || (event.response && typeof event.response === 'object' && !Array.isArray(event.response) && typeof event.response.port === 'string' ? event.response.port : undefined); }
function requestsReview(event: RunEvidence): boolean { return !!event.response && typeof event.response === 'object' && !Array.isArray(event.response) && event.response.needsReview === true; }
