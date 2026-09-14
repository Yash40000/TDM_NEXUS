'use client';

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Group, Modal, ScrollArea, Stack, Text, TextInput, Tooltip, UnstyledButton } from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconAlertTriangle,
  IconArrowsMaximize,
  IconArrowsMinimize,
  IconChevronDown,
  IconChevronRight,
  IconDatabase,
  IconFilter,
  IconFocusCentered,
  IconLayoutGrid,
  IconListDetails,
  IconSearch,
  IconShieldSearch,
  IconTable,
  IconTrash,
  IconZoomIn,
  IconZoomOut
} from '@tabler/icons-react';
import { useQueries } from '@tanstack/react-query';
import {
  Background,
  BackgroundVariant,
  ConnectionMode,
  ConnectionLineType,
  Handle,
  MarkerType,
  MiniMap,
  Position,
  ReactFlow,
  SelectionMode,
  type Connection,
  type Edge,
  type Node,
  type NodeMouseHandler,
  type NodeProps,
  type ReactFlowInstance,
  useEdgesState,
  useNodesState
} from '@xyflow/react';

import { fetchColumns } from '@/features/synthetic/hooks';
import type { DiscoveryGraphEdge, DiscoveryGraphNode } from '@/features/pii-discovery/types';
import type { DataColumn } from '@/lib/types';
import { keys } from '@/lib/keys';
import type { ArchitectureFieldRule, ArchitectureLayout, CrossDatabaseLink, EntityTablePlan, IdentityAnchor, LoadedApplication, RelationshipPreference } from './types';

type Props = {
  applications: LoadedApplication[];
  anchors: IdentityAnchor[];
  crossLinks: CrossDatabaseLink[];
  fieldRules: ArchitectureFieldRule[];
  tablePlans: EntityTablePlan[];
  layout: ArchitectureLayout;
  expandedTableIds: string[];
  entityName?: string | null;
  readOnly: boolean;
  focusRequest?: { applicationId: string; sequence: number } | null;
  onCrossLinksChange: (links: CrossDatabaseLink[]) => void;
  onRemoveTables: (tables: Array<{ applicationId: string; table: string }>) => void;
  onOpenFields: (applicationId: string, table: string) => void;
  onOpenPlan: (applicationId: string, table: string) => void;
  onTablePlansChange: (plans: EntityTablePlan[]) => void;
  onLayoutChange: (layout: ArchitectureLayout) => void;
  onExpandedTableIdsChange: (ids: string[]) => void;
};

type ArchitectureRow = {
  key: string;
  column: string;
  type: string;
  detail?: string;
  badges: Array<'PK' | 'FK' | 'LINK' | 'PII' | 'NULL' | 'REQUIRED'>;
  input: boolean;
  output: boolean;
};

type ArchitectureNodeData = Record<string, unknown> & {
  kind: 'APPLICATION' | 'TABLE' | 'ENTITY';
  title: string;
  subtitle?: string;
  applicationId?: string;
  table?: string;
  tone?: number;
  piiCount?: number;
  rows?: ArchitectureRow[];
  expanded?: boolean;
  loadingColumns?: boolean;
  columnsError?: string | null;
  focus?: 'selected' | 'parent' | 'child' | 'related' | 'dim' | null;
  onToggle?: () => void;
  onRemove?: () => void;
  onOpenFields?: () => void;
  onOpenPlan?: () => void;
  onTraversalChange?: (direction: 'parents' | 'children', enabled: boolean) => void;
  plan?: EntityTablePlan;
  readOnly?: boolean;
};

type ArchitectureFlowNode = Node<ArchitectureNodeData, 'architecture'>;
type PositionMap = Record<string, { x: number; y: number }>;
type ApplicationDragState = {
  applicationId: string;
  origin: { x: number; y: number };
  positions: PositionMap;
};

const TABLE_WIDTH = 330;
const TABLE_HEADER_HEIGHT = 78;
const APP_GAP = 96;
const LEVEL_GAP = 92;
const ROW_GAP = 34;
const DEFAULT_ZOOM = 0.82;
const MIN_ZOOM = 0.08;
const nodeTypes = { architecture: ArchitectureObjectNode };
const defaultEdgeOptions = {
  type: 'default',
  interactionWidth: 24
};
const multiSelectionKeys = ['Control', 'Meta', 'Shift'];
const deleteKeys = ['Backspace', 'Delete'];
const panButtons = [1, 2];
const defaultViewport = { x: 20, y: 20, zoom: DEFAULT_ZOOM };

export function ArchitectureCanvas({
  applications,
  anchors,
  crossLinks,
  fieldRules,
  tablePlans,
  layout,
  expandedTableIds,
  entityName,
  readOnly,
  focusRequest,
  onCrossLinksChange,
  onRemoveTables,
  onOpenFields,
  onOpenPlan,
  onTablePlansChange,
  onLayoutChange,
  onExpandedTableIdsChange
}: Props) {
  const expandedTables = useMemo(() => new Set(expandedTableIds), [expandedTableIds]);
  const positionOverrides = useMemo(() => ({ ...(layout.nodes || {}), ...(layout.groups || {}) }), [layout]);
  const [focusNodeId, setFocusNodeId] = useState<string | null>(null);
  const flowRef = useRef<ReactFlowInstance<ArchitectureFlowNode, Edge> | null>(null);
  const viewportRef = useRef<HTMLDivElement | null>(null);
  // Start empty so restored applications enter the same pending-reveal lifecycle
  // as newly added ones. Discovery can materially reshape an initially provisional
  // layout, so keep them pending until their graph metadata has settled and refit.
  const knownStructureIdsRef = useRef(new Set<string>());
  const pendingRevealIdsRef = useRef(new Set<string>());
  const applicationDragRef = useRef<ApplicationDragState | null>(null);
  const [zoom, setZoom] = useState(DEFAULT_ZOOM);
  const [expandedWorkspace, setExpandedWorkspace] = useState(false);
  const [showSteps, setShowSteps] = useState(false);
  const [navigatorOpened, setNavigatorOpened] = useState(false);
  const [navigatorSearch, setNavigatorSearch] = useState('');

  const tableRefs = useMemo(() => applications.flatMap((application) => application.tables.map((table) => ({
    id: tableNodeId(application.id, table), application, table
  }))), [applications]);
  const columnQueries = useQueries({
    queries: tableRefs.map((reference) => ({
      queryKey: keys.dataSources.columns(reference.application.dataSourceId, reference.table, reference.application.schema),
      enabled: expandedTables.has(reference.id),
      queryFn: () => fetchColumns(reference.application.dataSourceId, reference.application.schema, reference.table),
      staleTime: 60_000
    }))
  });
  const columnVersion = columnQueries.map((query) => `${query.dataUpdatedAt}:${query.errorUpdatedAt}:${query.fetchStatus}`).join('|');
  const columnsByNode = useMemo(() => new Map(tableRefs.map((reference, index) => [reference.id, {
    columns: (columnQueries[index]?.data || []) as DataColumn[],
    loading: Boolean(columnQueries[index]?.isPending && expandedTables.has(reference.id)),
    error: columnQueries[index]?.error instanceof Error ? columnQueries[index].error.message : null
  }])), [columnVersion, expandedTables, tableRefs]);

  const baseModel = useMemo(() => buildFlowModel(applications, anchors, crossLinks, fieldRules, tablePlans, entityName, expandedTables, columnsByNode),
    [applications, anchors, columnsByNode, crossLinks, entityName, expandedTables, fieldRules, tablePlans]);
  const traced = useMemo(() => focusNodeId ? traceNodes(focusNodeId, baseModel.edges) : null, [baseModel.edges, focusNodeId]);

  const toggleTable = useCallback((nodeId: string) => {
    const next = new Set(expandedTableIds);
    if (next.has(nodeId)) next.delete(nodeId); else next.add(nodeId);
    onExpandedTableIdsChange([...next]);
  }, [expandedTableIds, onExpandedTableIdsChange]);

  const persistPositions = useCallback((next: PositionMap | ((current: PositionMap) => PositionMap)) => {
    if (readOnly) return;
    const merged = { ...(layout.nodes || {}), ...(layout.groups || {}) };
    const resolved = typeof next === 'function' ? next(merged) : next;
    onLayoutChange({
      nodes: Object.fromEntries(Object.entries(resolved).filter(([id]) => !id.startsWith('app:'))),
      groups: Object.fromEntries(Object.entries(resolved).filter(([id]) => id.startsWith('app:')))
    });
  }, [layout, onLayoutChange, readOnly]);

  const updateTraversal = useCallback((sliceId: string, table: string, direction: 'parents' | 'children', enabled: boolean) => {
    const existing = tablePlans.find((plan) => plan.sliceId === sliceId && normalize(plan.table) === normalize(table));
    const next = existing || defaultTablePlan(sliceId, table);
    onTablePlansChange([
      ...tablePlans.filter((plan) => plan.sliceId !== sliceId || normalize(plan.table) !== normalize(table)),
      { ...next, [direction === 'parents' ? 'traverseParents' : 'traverseChildren']: enabled }
    ]);
  }, [onTablePlansChange, tablePlans]);

  const positionedModelNodes = useMemo(
    () => resolveApplicationPositions(baseModel.nodes, positionOverrides),
    [baseModel.nodes, positionOverrides]
  );
  const modelNodes = useMemo<ArchitectureFlowNode[]>(() => positionedModelNodes.map((node) => {
    const focus = !focusNodeId || node.data.kind !== 'TABLE'
      ? null
      : node.id === focusNodeId ? 'selected'
        : traced?.parents.has(node.id) ? 'parent'
          : traced?.children.has(node.id) ? 'child'
            : traced?.all.has(node.id) ? 'related' : 'dim';
    return {
      ...node,
      draggable: !readOnly && node.draggable !== false,
      className: `${node.className || ''}${focus ? ` is-${focus}` : ''}`,
      data: {
        ...node.data,
        focus,
        onToggle: node.data.kind === 'TABLE' ? () => toggleTable(node.id) : undefined,
        onRemove: !readOnly && node.data.kind === 'TABLE' && node.data.applicationId && node.data.table
          ? () => onRemoveTables([{ applicationId: node.data.applicationId as string, table: node.data.table as string }]) : undefined,
        onOpenFields: node.data.kind === 'TABLE' && node.data.applicationId && node.data.table
          ? () => onOpenFields(node.data.applicationId as string, node.data.table as string) : undefined,
        onOpenPlan: node.data.kind === 'TABLE' && node.data.applicationId && node.data.table
          ? () => onOpenPlan(node.data.applicationId as string, node.data.table as string) : undefined,
        onTraversalChange: !readOnly && node.data.kind === 'TABLE' && node.data.applicationId && node.data.table
          ? (direction, enabled) => updateTraversal(node.data.applicationId as string, node.data.table as string, direction, enabled) : undefined,
        readOnly
      }
    };
  }), [focusNodeId, onOpenFields, onOpenPlan, onRemoveTables, positionedModelNodes, readOnly, toggleTable, traced, updateTraversal]);
  const modelEdges = useMemo<Edge[]>(() => baseModel.edges.map((edge) => ({
    ...edge,
    className: `${edge.className || ''}${focusNodeId && traced && !(traced.all.has(edge.source) && traced.all.has(edge.target)) ? ' is-dim' : ''}`
  })), [baseModel.edges, focusNodeId, traced]);

  // React Flow publishes selection and measurement updates into the controlled
  // node store. Synchronize only when our architecture model actually changes;
  // replacing the store on every render can recursively trigger that publisher.
  const nodeModelVersion = useMemo(() => JSON.stringify(modelNodes), [modelNodes]);
  const edgeModelVersion = useMemo(() => JSON.stringify(modelEdges), [modelEdges]);
  const modelNodesRef = useRef(modelNodes);
  const modelEdgesRef = useRef(modelEdges);

  const [nodes, setNodes, onNodesChange] = useNodesState<ArchitectureFlowNode>(modelNodes);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>(modelEdges);
  const selectedTables = useMemo(() => nodes.filter((node) => node.selected && node.data.kind === 'TABLE'), [nodes]);
  const selectedEdge = useMemo(() => edges.find((edge) => edge.selected) || null, [edges]);
  const selectedRelationship = selectedEdge?.data?.relationship as CrossDatabaseLink | undefined;
  const selectedPreferenceOptions = useMemo(
    () => relationshipPreferenceOptions(selectedRelationship, crossLinks, applications),
    [applications, crossLinks, selectedRelationship]
  );
  const steps = useMemo(() => traversalSteps(baseModel.edges, nodes), [baseModel.edges, nodes]);
  const navigationResults = useMemo(() => {
    const terms = navigatorSearch.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean);
    return modelNodes.filter((node) => {
      if (node.data.kind === 'ENTITY') return false;
      const application = applications.find((item) => item.id === node.data.applicationId);
      const searchable = [node.data.title, node.data.table, application?.label, application?.dataSourceName, application?.schema].join(' ').toLocaleLowerCase();
      return terms.every((term) => searchable.includes(term));
    });
  }, [applications, modelNodes, navigatorSearch]);
  useEffect(() => {
    modelNodesRef.current = modelNodes;
    modelEdgesRef.current = modelEdges;
  }, [modelEdges, modelNodes]);
  useEffect(() => {
    setNodes((current) => reconcileModelNodes(current, modelNodesRef.current));
  }, [nodeModelVersion, setNodes]);
  useEffect(() => {
    setEdges((current) => reconcileModelEdges(current, modelEdgesRef.current));
  }, [edgeModelVersion, setEdges]);
  useEffect(() => {
    if (!expandedWorkspace) return;
    const previous = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => { document.body.style.overflow = previous; };
  }, [expandedWorkspace]);

  const fitVisibleCanvas = useCallback((targetNodes: ArchitectureFlowNode[], duration = 240) => {
    const instance = flowRef.current;
    const viewport = viewportRef.current;
    if (!instance || !viewport || !targetNodes.length) return false;
    const bounds = canvasNodeBounds(targetNodes);
    if (!bounds) return false;
    const padding = 34;
    const availableWidth = Math.max(1, viewport.clientWidth - padding * 2);
    const availableHeight = Math.max(1, viewport.clientHeight - padding * 2);
    const zoom = Math.max(MIN_ZOOM, Math.min(DEFAULT_ZOOM, availableWidth / bounds.width, availableHeight / bounds.height));
    viewport.scrollTo({ left: 0, top: 0, behavior: 'auto' });
    void instance.setViewport({
      x: padding - bounds.left * zoom,
      y: padding - bounds.top * zoom,
      zoom
    }, { duration });
    return true;
  }, []);

  const fitArchitecture = useCallback((duration = 240) => {
    fitVisibleCanvas(modelNodesRef.current, duration);
  }, [fitVisibleCanvas]);

  useEffect(() => {
    if (!focusRequest) return;
    const applicationNodes = modelNodesRef.current.filter((node) => node.data.applicationId === focusRequest.applicationId);
    setFocusNodeId(null);
    setNodes((current) => current.map((node) => node.selected ? { ...node, selected: false } : node));
    fitVisibleCanvas(applicationNodes);
  }, [fitVisibleCanvas, focusRequest, setNodes]);

  const locateNode = (node: ArchitectureFlowNode) => {
    const isTable = node.data.kind === 'TABLE';
    const targets = modelNodesRef.current.filter((candidate) => isTable
      ? candidate.id === node.id
      : candidate.data.applicationId === node.data.applicationId);
    setFocusNodeId(isTable ? node.id : null);
    setNodes((current) => current.map((candidate) => ({ ...candidate, selected: isTable && candidate.id === node.id })));
    setEdges((current) => current.map((edge) => edge.selected ? { ...edge, selected: false } : edge));
    fitVisibleCanvas(targets);
    setNavigatorOpened(false);
  };

  const applicationStructureVersion = useMemo(
    () => canvasStructureIds(applications).join('|'),
    [applications]
  );
  useEffect(() => {
    const currentIds = new Set(canvasStructureIds(applications));
    const addedIds = [...currentIds].filter((id) => !knownStructureIdsRef.current.has(id));
    knownStructureIdsRef.current = currentIds;
    addedIds.forEach((id) => pendingRevealIdsRef.current.add(id));
    pendingRevealIdsRef.current.forEach((id) => {
      if (!currentIds.has(id)) pendingRevealIdsRef.current.delete(id);
    });
    const pendingIds = [...pendingRevealIdsRef.current];
    if (!pendingIds.length) return;
    const pendingApplications = applications.filter((application) =>
      canvasStructureIds([application]).some((id) => pendingRevealIdsRef.current.has(id))
    );
    const waitingForGraph = pendingApplications.some((application) => application.graphLoading);

    let animationFrame = 0;
    let attempts = 0;
    const revealAddedApplications = () => {
      attempts += 1;
      const allNodes = modelNodesRef.current;
      if (flowRef.current && viewportRef.current && allNodes.some((node) => pendingIds.includes(node.id))) {
        fitVisibleCanvas(allNodes, 320);
        if (!waitingForGraph) pendingIds.forEach((id) => pendingRevealIdsRef.current.delete(id));
        return;
      }
      if (attempts < 12) animationFrame = requestAnimationFrame(revealAddedApplications);
    };
    animationFrame = requestAnimationFrame(revealAddedApplications);
    return () => cancelAnimationFrame(animationFrame);
  }, [applicationStructureVersion, applications, fitVisibleCanvas]);

  const autoLayout = () => {
    if (readOnly) return;
    persistPositions({});
    setNodes(modelNodesRef.current.map((node) => ({ ...node, position: baseModel.nodes.find((candidate) => candidate.id === node.id)?.position || node.position })));
    requestAnimationFrame(() => fitArchitecture(320));
  };
  const removeSelectedLink = useCallback(() => {
    if (readOnly) return;
    if (!selectedEdge?.id.startsWith('cross:')) return;
    const id = selectedEdge.id.slice('cross:'.length);
    onCrossLinksChange(crossLinks.filter((link) => link.id !== id));
  }, [crossLinks, onCrossLinksChange, readOnly, selectedEdge]);
  const removeSelectedTables = useCallback(() => {
    if (readOnly) return;
    const selected = selectedTables.flatMap((node) => {
      const reference = tableReference(node.id, applications);
      return reference ? [reference] : [];
    });
    onRemoveTables(selected.map((reference) => ({ applicationId: reference.application.id, table: reference.table })));
    setFocusNodeId(null);
  }, [applications, onRemoveTables, readOnly, selectedTables]);

  const updateSelectedRelationship = useCallback((patch: Partial<CrossDatabaseLink>) => {
    if (readOnly || !selectedRelationship) return;
    const next = { ...selectedRelationship, ...patch };
    if (patch.preference === 'NONE') next.enabled = false;
    if (patch.preference && patch.preference !== 'NONE') next.enabled = true;
    const exists = crossLinks.some((link) => link.id === selectedRelationship.id);
    onCrossLinksChange(exists
      ? crossLinks.map((link) => link.id === selectedRelationship.id ? next : link)
      : [...crossLinks, next]);
  }, [crossLinks, onCrossLinksChange, readOnly, selectedRelationship]);

  const connect = useCallback((connection: Connection) => {
    if (readOnly) {
      notifications.show({ color: 'blue', title: 'Entity application is read-only', message: 'Choose Edit entity application before changing relationships.' });
      return;
    }
    if (!connection.source || !connection.target || !connection.sourceHandle || !connection.targetHandle) {
      notifications.show({ color: 'yellow', title: 'Relationship not created', message: 'Drop the connector directly on a column port.' });
      return;
    }

    // Relationship direction follows the user's drag origin and destination.
    // Left/right ports are routing aids only and never reverse semantics.
    const parentNodeId = connection.source;
    const childNodeId = connection.target;
    const parentHandle = connection.sourceHandle;
    const childHandle = connection.targetHandle;
    const parent = tableReference(parentNodeId, applications);
    const child = tableReference(childNodeId, applications);
    if (!parent || !child) {
      notifications.show({ color: 'red', title: 'Relationship not created', message: 'Both connector ends must belong to tables currently on this canvas.' });
      return;
    }
    if (parentNodeId === childNodeId) {
      notifications.show({ color: 'yellow', title: 'Self-link is not allowed', message: 'Choose a column on a different table.' });
      return;
    }
    const parentColumn = decodeAnyHandle(parentHandle);
    const childColumn = decodeAnyHandle(childHandle);
    if (!parentColumn || !childColumn) {
      notifications.show({ color: 'yellow', title: 'Relationship not created', message: 'The selected column ports could not be resolved. Expand both tables and try again.' });
      return;
    }

    const duplicate = crossLinks.some((link) => link.parentSliceId === parent.application.id
      && link.source !== 'DB_CATALOG'
      && normalize(link.parentTable) === normalize(parent.table)
      && normalize(link.parentColumn) === normalize(parentColumn)
      && link.childSliceId === child.application.id
      && normalize(link.childTable) === normalize(child.table)
      && normalize(link.childColumn) === normalize(childColumn));
    if (duplicate) {
      notifications.show({ color: 'yellow', title: 'Relationship already exists', message: `${parentColumn} is already connected to ${childColumn}.` });
      return;
    }
    onCrossLinksChange([...crossLinks, {
      id: globalThis.crypto?.randomUUID?.() || `cross-${Date.now()}`,
      parentSliceId: parent.application.id,
      parentTable: parent.table,
      parentColumn,
      childSliceId: child.application.id,
      childTable: child.table,
      childColumn,
      kind: 'PARENT_CHILD',
      source: 'TOOL_DEFINED',
      preference: 'AUTO',
      q1: true,
      q2: true,
      enabled: true
    }]);
    notifications.show({
      color: 'green',
      title: parent.application.id === child.application.id ? 'Manual relationship added' : 'Cross-application relationship added',
      message: `${parent.application.label}.${parent.table}.${parentColumn} -> ${child.application.label}.${child.table}.${childColumn}`
    });
  }, [applications, crossLinks, onCrossLinksChange, readOnly]);
  const deleteEdges = useCallback((deleted: Edge[]) => {
    if (readOnly) return;
    const ids = new Set(deleted.filter((edge) => edge.id.startsWith('cross:')).map((edge) => edge.id.slice('cross:'.length)));
    if (ids.size) onCrossLinksChange(crossLinks.filter((link) => !ids.has(link.id)));
  }, [crossLinks, onCrossLinksChange, readOnly]);

  const startNodeDrag = useCallback<NodeMouseHandler<ArchitectureFlowNode>>((_, node) => {
    if (node.data.kind !== 'APPLICATION' || !node.data.applicationId) return;
    const applicationId = node.data.applicationId;
    const positions = Object.fromEntries(nodes
      .filter((candidate) => candidate.id === node.id || (candidate.data.kind === 'TABLE' && candidate.data.applicationId === applicationId))
      .map((candidate) => [candidate.id, { ...candidate.position }]));
    applicationDragRef.current = { applicationId, origin: { ...node.position }, positions };
  }, [nodes]);

  const dragNode = useCallback<NodeMouseHandler<ArchitectureFlowNode>>((_, node) => {
    const drag = applicationDragRef.current;
    if (!drag || node.data.kind !== 'APPLICATION' || node.data.applicationId !== drag.applicationId) return;
    const dx = node.position.x - drag.origin.x;
    const dy = node.position.y - drag.origin.y;
    setNodes((current) => current.map((candidate) => {
      const start = drag.positions[candidate.id];
      return start ? { ...candidate, position: { x: start.x + dx, y: start.y + dy } } : candidate;
    }));
  }, [setNodes]);

  const stopNodeDrag = useCallback<NodeMouseHandler<ArchitectureFlowNode>>((_, node) => {
    const drag = applicationDragRef.current;
    if (!drag || node.data.kind !== 'APPLICATION' || node.data.applicationId !== drag.applicationId) {
      persistPositions((current) => ({ ...current, [node.id]: node.position }));
      return;
    }

    const dx = node.position.x - drag.origin.x;
    const dy = node.position.y - drag.origin.y;
    const moved = Object.fromEntries(Object.entries(drag.positions).map(([id, start]) => [id, { x: start.x + dx, y: start.y + dy }]));
    setNodes((current) => current.map((candidate) => moved[candidate.id] ? { ...candidate, position: moved[candidate.id] } : candidate));
    persistPositions((current) => ({ ...current, ...moved }));
    applicationDragRef.current = null;
  }, [persistPositions, setNodes]);

  if (!applications.length) {
    return <div className="entity-architecture-empty"><IconDatabase size={34} stroke={1.4} /><Text fw={700}>Add the first application</Text><Text c="dimmed" size="sm">Choose a source, schema, and only the tables that belong in this architecture.</Text></div>;
  }

  const boardSize = flowBoardSize(nodes, baseModel.width, baseModel.height);
  return (
    <section className={`entity-architecture-canvas${expandedWorkspace ? ' is-expanded' : ''}`}>
      {applications.some((application) => application.graphError) ? <Alert className="entity-architecture-canvas-alert" color="yellow" icon={<IconAlertTriangle size={16} />}>Tables are shown from your selection. Some relationship metadata could not be loaded, so affected catalog links are omitted.</Alert> : null}
      <div className="entity-architecture-diagram-head">
        <Text fw={760}>{readOnly ? 'Published architecture' : 'Architecture canvas'}</Text>
        <Group gap="xs"><Badge variant="light">{applications.length} application{applications.length === 1 ? '' : 's'}</Badge><Badge variant="light" color="gray">{tableRefs.length} tables</Badge><Badge variant="light" color="teal">{baseModel.edges.filter((edge) => edge.id.startsWith('db:')).length} catalog relationships</Badge>{crossLinks.some((link) => link.source !== 'DB_CATALOG') ? <Badge variant="light" color="violet">{crossLinks.filter((link) => link.source !== 'DB_CATALOG').length} manual relationship{crossLinks.filter((link) => link.source !== 'DB_CATALOG').length === 1 ? '' : 's'}</Badge> : null}</Group>
      </div>
      <div className="entity-architecture-diagram-toolbar">
        <Group gap={6}>
          <Button size="compact-sm" variant="default" leftSection={<IconSearch size={15} />} onClick={() => { setNavigatorSearch(''); setNavigatorOpened(true); }}>Find on canvas</Button>
          <Tooltip label="Zoom out" withArrow><ActionIcon variant="default" aria-label="Zoom out" onClick={() => void flowRef.current?.zoomOut({ duration: 180 })}><IconZoomOut size={16} /></ActionIcon></Tooltip>
          <Tooltip label="Zoom in" withArrow><ActionIcon variant="default" aria-label="Zoom in" onClick={() => void flowRef.current?.zoomIn({ duration: 180 })}><IconZoomIn size={16} /></ActionIcon></Tooltip>
          <Tooltip label="Fit architecture" withArrow><ActionIcon variant="default" aria-label="Fit architecture" onClick={() => fitArchitecture()}><IconFocusCentered size={16} /></ActionIcon></Tooltip>
          <Tooltip label={readOnly ? 'Choose Edit to change the saved layout' : 'Auto-layout tables'} withArrow><ActionIcon variant="default" aria-label="Auto-layout tables" disabled={readOnly} onClick={autoLayout}><IconLayoutGrid size={16} /></ActionIcon></Tooltip>
          <Tooltip label="Explain traversal" withArrow><ActionIcon variant={showSteps ? 'filled' : 'default'} aria-label="Show traversal steps" onClick={() => setShowSteps((value) => !value)}><IconListDetails size={16} /></ActionIcon></Tooltip>
          <Tooltip label={expandedWorkspace ? 'Exit expanded workspace' : 'Expand workspace'} withArrow><ActionIcon variant="default" aria-label={expandedWorkspace ? 'Exit expanded workspace' : 'Expand architecture workspace'} onClick={() => setExpandedWorkspace((value) => !value)}>{expandedWorkspace ? <IconArrowsMinimize size={16} /> : <IconArrowsMaximize size={16} />}</ActionIcon></Tooltip>
          <Text size="xs" c="dimmed" ml={4}>{Math.round(zoom * 100)}%</Text>
        </Group>
        <Group gap="sm">
          {!readOnly && selectedEdge?.id.startsWith('cross:') ? <button className="entity-architecture-delete-link" type="button" onClick={removeSelectedLink}><IconTrash size={14} /> Delete selected link</button> : null}
          <details className="entity-architecture-canvas-guide">
            <summary>Legend &amp; help</summary>
            <div>
              <Text size="sm">Select a table to highlight its connected chain. Q1 includes required parents; Q2 includes dependent children.</Text>
              <Group gap="sm" className="entity-architecture-legend"><span className="entity-architecture-legend-chip is-parent">Upstream chain</span><span className="entity-architecture-legend-chip is-child">Downstream chain</span><span className="entity-architecture-legend-chip is-related">Connected chain</span><span className="entity-architecture-legend-chip is-cross">Manual relationship</span></Group>
              <Text size="xs" c="dimmed">Expand a table to connect any column. Left and right ports only change the visual route.</Text>
            </div>
          </details>
        </Group>
      </div>
      <div className="entity-architecture-viewport-shell">
        {selectedEdge || selectedTables.length ? (
          <div className="entity-architecture-canvas-actions" role="toolbar" aria-label="Canvas selection actions">
            {selectedEdge ? (
              <div className="entity-architecture-canvas-selection-copy">
                <b>{selectedEdge.id.startsWith('cross:') ? 'Manual relationship' : 'Catalog relationship'}</b>
                <small>{String(selectedEdge.label || 'Selected link')}</small>
              </div>
            ) : null}
            {selectedRelationship ? <div className="entity-architecture-edge-controls">
              <button
                className={selectedRelationship.q1 !== false && selectedRelationship.enabled !== false ? 'is-active is-q1' : ''}
                type="button"
                disabled={readOnly || selectedRelationship.enabled === false}
                aria-pressed={selectedRelationship.q1 !== false}
                title="Q1: include required parent rows"
                onClick={() => updateSelectedRelationship({ q1: selectedRelationship.q1 === false })}
              >Q1</button>
              <button
                className={selectedRelationship.q2 !== false && selectedRelationship.enabled !== false ? 'is-active is-q2' : ''}
                type="button"
                disabled={readOnly || selectedRelationship.enabled === false}
                aria-pressed={selectedRelationship.q2 !== false}
                title="Q2: include dependent child rows"
                onClick={() => updateSelectedRelationship({ q2: selectedRelationship.q2 === false })}
              >Q2</button>
              <select
                aria-label="Relationship source preference"
                disabled={readOnly}
                value={selectedRelationship.preference || 'AUTO'}
                onChange={(event) => updateSelectedRelationship({ preference: event.currentTarget.value as RelationshipPreference })}
              >
                {selectedPreferenceOptions.map((option) => <option value={option.value} key={option.value}>{option.label}</option>)}
              </select>
            </div> : null}
            {!readOnly && selectedEdge?.id.startsWith('cross:') ? <button className="is-danger" type="button" onClick={removeSelectedLink}><IconTrash size={14} /> Delete link</button> : null}
            {selectedEdge && !selectedEdge.id.startsWith('cross:') ? <Badge variant="light" color="gray">Source-defined</Badge> : null}
            {selectedTables.length ? (
              <>
                <div className="entity-architecture-canvas-selection-copy"><b>{selectedTables.length} table{selectedTables.length === 1 ? '' : 's'} selected</b><small>{selectedTables.map((node) => node.data.title).join(', ')}</small></div>
                {!readOnly ? <button className="is-danger" type="button" onClick={removeSelectedTables}><IconTrash size={14} /> Remove table{selectedTables.length === 1 ? '' : 's'}</button> : null}
              </>
            ) : null}
          </div>
        ) : null}
        {showSteps ? <div className="entity-architecture-traversal-steps" role="region" aria-label="Traversal steps">
          <Group justify="space-between"><div><b>Traversal steps</b><small>Execution order follows the active governed relationships.</small></div><button type="button" onClick={() => setShowSteps(false)}>Close</button></Group>
          {steps.length ? <ol>{steps.map((step) => <li key={step.id}><b>{step.title}</b><span>{step.description}</span></li>)}</ol> : <Text size="sm" c="dimmed">No Q1 or Q2 relationship traversal is active. Root criteria will select rows independently.</Text>}
        </div> : null}
        <div className="entity-architecture-viewport" ref={viewportRef}>
          <div className="entity-architecture-flow-board" style={{ width: boardSize.width, height: boardSize.height }}>
            <ReactFlow<ArchitectureFlowNode, Edge>
              nodes={nodes} edges={edges} nodeTypes={nodeTypes} onNodesChange={onNodesChange} onEdgesChange={onEdgesChange}
              onNodeClick={(event, node) => { event.stopPropagation(); if (node.data.kind === 'TABLE') setFocusNodeId((current) => current === node.id ? null : node.id); }}
              onNodeDragStart={startNodeDrag} onNodeDrag={dragNode} onNodeDragStop={stopNodeDrag}
              onConnect={connect} onEdgesDelete={deleteEdges}
              onPaneClick={() => setFocusNodeId(null)}
              onInit={(instance) => {
                flowRef.current = instance;
                setZoom(instance.getZoom());
                requestAnimationFrame(() => fitVisibleCanvas(modelNodesRef.current, 0));
              }} onMoveEnd={(_, viewport) => setZoom(viewport.zoom)}
              connectionMode={ConnectionMode.Loose} connectionRadius={26} connectionLineType={ConnectionLineType.Bezier} defaultEdgeOptions={defaultEdgeOptions}
              selectionOnDrag selectionMode={SelectionMode.Partial} panOnDrag={panButtons} multiSelectionKeyCode={multiSelectionKeys}
              nodesDraggable={!readOnly}
              deleteKeyCode={readOnly ? null : deleteKeys} minZoom={MIN_ZOOM} maxZoom={1.6} defaultViewport={defaultViewport} zoomOnScroll={false}
            >
              <Background variant={BackgroundVariant.Dots} gap={20} size={1.1} /><MiniMap pannable zoomable nodeColor={(node) => node.data?.kind === 'APPLICATION' ? '#dbeafe' : node.data?.tone === 1 ? '#0ca678' : node.data?.tone === 2 ? '#f59f00' : '#228be6'} />
            </ReactFlow>
          </div>
        </div>
      </div>
      <div className="entity-architecture-diagram-foot">
        {focusNodeId ? <Group justify="space-between" gap="md"><Text size="xs"><b>{nodes.find((node) => node.id === focusNodeId)?.data.title}</b> connects to {traced?.parents.size || 0} parent and {traced?.children.size || 0} child table{traced?.children.size === 1 ? '' : 's'}.</Text><button type="button" onClick={() => setFocusNodeId(null)}>Clear focus</button></Group>
          : <Text size="xs" c="dimmed">{readOnly ? 'Review mode. Search or locate an application to explore it; choose Edit entity application to change the design.' : 'Drag tables or an application header to move them. Ctrl/Shift selects several tables; middle/right drag pans. Expand a table to connect any column.'}</Text>}
      </div>
      <Modal opened={navigatorOpened} onClose={() => setNavigatorOpened(false)} title="Find on canvas" size="lg" centered zIndex={600} closeButtonProps={{ 'aria-label': 'Close canvas search' }}>
        <Stack gap="sm">
          <TextInput data-autofocus aria-label="Search canvas tables and applications" placeholder="Search table, application, database, or schema" leftSection={<IconSearch size={16} />} value={navigatorSearch} onChange={(event) => setNavigatorSearch(event.currentTarget.value)} />
          <Text size="xs" c="dimmed" aria-live="polite">{navigationResults.length} result{navigationResults.length === 1 ? '' : 's'} · Select a result to bring it into view.</Text>
          <ScrollArea.Autosize mah={420}>
            <Stack gap={6}>
              {navigationResults.slice(0, 100).map((node) => {
                const application = applications.find((item) => item.id === node.data.applicationId);
                return <UnstyledButton key={node.id} className="entity-architecture-navigator-result" aria-label={`Locate ${node.data.kind === 'APPLICATION' ? 'application' : 'table'} ${node.data.title} in ${application?.label || 'architecture'}`} onClick={() => locateNode(node)}>
                  {node.data.kind === 'APPLICATION' ? <IconDatabase size={19} /> : <IconTable size={19} />}
                  <div><Text fw={650} size="sm">{node.data.title}</Text><Text size="xs" c="dimmed">{[application?.label, application?.dataSourceName, application?.schema].filter(Boolean).join(' / ')}</Text></div>
                  <Badge variant="light" color={node.data.kind === 'APPLICATION' ? 'blue' : 'gray'} size="xs">{node.data.kind === 'APPLICATION' ? 'Application' : 'Table'}</Badge>
                </UnstyledButton>;
              })}
              {!navigationResults.length ? <Text size="sm" c="dimmed" py="lg" ta="center">No matching tables or applications. Try a table name, database, or schema.</Text> : null}
              {navigationResults.length > 100 ? <Text size="xs" c="dimmed">Showing the first 100 results. Refine your search to find a specific table.</Text> : null}
            </Stack>
          </ScrollArea.Autosize>
        </Stack>
      </Modal>
    </section>
  );
}

function ArchitectureObjectNode({ data, selected }: NodeProps<ArchitectureFlowNode>) {
  if (data.kind === 'APPLICATION') return <div className={`entity-architecture-flow-app tone-${data.tone || 0}`} data-application-id={data.applicationId}><div className="entity-architecture-flow-app-icon"><IconDatabase size={18} /></div><div><b>{data.title}</b><small>{data.subtitle}</small></div></div>;
  if (data.kind === 'ENTITY') return <div className="entity-architecture-flow-entity"><small>GOVERNED BUSINESS ENTITY</small><b>{data.title}</b><Handle type="source" position={Position.Bottom} id="identity:out" isConnectable={false} /></div>;
  return (
    <div className={`entity-architecture-flow-table tone-${data.tone || 0}${data.piiCount ? ' has-pii' : ''}${selected ? ' is-selected' : ''}${data.focus ? ` is-${data.focus}` : ''}`} data-application-id={data.applicationId}>
      <div className="entity-architecture-flow-table-head">
        <IconTable size={15} /><div><b className="entity-architecture-table-title" title={data.title}>{data.title}</b><small title={data.subtitle}>{data.subtitle}</small></div>
        <Badge size="xs" variant="light" color={data.piiCount ? 'red' : 'gray'}>{data.piiCount || 0} PII</Badge>
        <div className="entity-architecture-table-actions">
          <button
            className={`nodrag nopan is-traversal${data.plan?.traverseParents ? ' is-active is-q1' : ''}`}
            type="button"
            title={data.plan?.strategy === 'INDEPENDENT' ? 'Independent strategy disables relationship traversal' : 'Q1: include required parent rows'}
            aria-label={`Q1 parent traversal for ${data.title}`}
            aria-pressed={Boolean(data.plan?.traverseParents)}
            disabled={data.readOnly || data.plan?.strategy === 'INDEPENDENT'}
            onClick={(event) => { event.stopPropagation(); data.onTraversalChange?.('parents', !data.plan?.traverseParents); }}
          >Q1</button>
          <button
            className={`nodrag nopan is-traversal${data.plan?.traverseChildren ? ' is-active is-q2' : ''}`}
            type="button"
            title={data.plan?.strategy === 'INDEPENDENT' ? 'Independent strategy disables relationship traversal' : 'Q2: include dependent child rows'}
            aria-label={`Q2 child traversal for ${data.title}`}
            aria-pressed={Boolean(data.plan?.traverseChildren)}
            disabled={data.readOnly || data.plan?.strategy === 'INDEPENDENT'}
            onClick={(event) => { event.stopPropagation(); data.onTraversalChange?.('children', !data.plan?.traverseChildren); }}
          >Q2</button>
          <button
            className={`nodrag nopan is-plan${data.plan?.criteria.length || data.plan?.subsetWhereClause ? ' has-filter' : ''}`}
            type="button"
            title="Configure row selection"
            aria-label={`Configure row selection for ${data.title}`}
            onClick={(event) => { event.stopPropagation(); data.onOpenPlan?.(); }}
          ><IconFilter size={14} /></button>
          <button className="nodrag nopan" type="button" aria-label={`${data.expanded ? 'Collapse' : 'Expand'} ${data.title}`} onClick={(event) => { event.stopPropagation(); data.onToggle?.(); }}>{data.expanded ? <IconChevronDown size={15} /> : <IconChevronRight size={15} />}</button>
          <button className="nodrag nopan is-govern" type="button" aria-label={`Configure fields for ${data.title}`} onClick={(event) => { event.stopPropagation(); data.onOpenFields?.(); }}><IconShieldSearch size={14} /></button>
          {!data.readOnly ? <button className="nodrag nopan is-delete" type="button" aria-label={`Remove ${data.title}`} onClick={(event) => { event.stopPropagation(); data.onRemove?.(); }}><IconTrash size={14} /></button> : null}
        </div>
      </div>
      <div className="entity-architecture-flow-columns">
        {data.loadingColumns ? <div className="entity-architecture-flow-empty">Loading columns...</div> : null}
        {data.columnsError ? <div className="entity-architecture-flow-empty is-error">Could not load columns</div> : null}
        {!data.loadingColumns && !data.columnsError && (data.rows || []).map((row) => <div className="entity-architecture-flow-column" key={row.key}>
          {row.input ? <Handle type="target" position={Position.Left} id={encodeHandle('in:', row.column)} className="entity-architecture-key-port is-input" title={`Relationship port: ${row.column}`} /> : null}
          <span className="entity-architecture-column-name" title={row.column}>{row.column}</span>
          <div className="entity-architecture-column-meta">
            <small className="entity-architecture-column-type" title={row.type}>{row.type}</small>
            {row.badges.length ? <span className="entity-architecture-column-badges" aria-label={`Column attributes: ${row.badges.join(', ')}`}>
              {row.badges.map((badge) => <span className={`entity-architecture-column-badge is-${badge.toLowerCase()}`} title={badge === 'PII' ? row.detail || 'PII' : columnBadgeTitle(badge)} key={badge}>{badge}</span>)}
            </span> : null}
          </div>
          {row.output ? <Handle type="source" position={Position.Right} id={encodeHandle('out:', row.column)} className="entity-architecture-key-port is-output" title={`Relationship port: ${row.column}`} /> : null}
        </div>)}
        {!data.loadingColumns && !data.columnsError && !(data.rows || []).length ? <div className="entity-architecture-flow-empty">Expand to load all columns</div> : null}
      </div>
    </div>
  );
}

function buildFlowModel(applications: LoadedApplication[], anchors: IdentityAnchor[], crossLinks: CrossDatabaseLink[], fieldRules: ArchitectureFieldRule[], tablePlans: EntityTablePlan[], entityName: string | null | undefined, expanded: Set<string>, columnsByNode: Map<string, { columns: DataColumn[]; loading: boolean; error: string | null }>) {
  const nodes: ArchitectureFlowNode[] = [];
  const edges: Edge[] = [];
  let appStartX = 28;
  let maxHeight = 720;
  applications.forEach((application, appIndex) => {
    const selected = new Map(application.tables.map((table) => [normalize(table), table]));
    const graphNodes = new Map((application.graph?.nodes || []).map((node) => [normalize(node.id), node]));
    const selectedEdges = (application.graph?.edges || []).flatMap((edge, index) => {
      const parent = selected.get(normalize(edge.from)); const child = selected.get(normalize(edge.to));
      return !parent || !child || normalize(parent) === normalize(child) ? [] : [{ edge, index, parent, child }];
    });
    const ids = application.tables.map((table) => tableNodeId(application.id, table));
    const relationEdges = selectedEdges.map(({ edge, parent, child }) => ({ source: tableNodeId(application.id, parent), target: tableNodeId(application.id, child), raw: edge }));
    const levels = relationshipLevels(ids, relationEdges);
    const byLevel = new Map<number, string[]>();
    ids.forEach((id) => { const level = levels.get(id) || 0; byLevel.set(level, [...(byLevel.get(level) || []), id]); });
    const maxLevel = Math.max(0, ...byLevel.keys());
    const appWidth = Math.max(500, (maxLevel + 1) * TABLE_WIDTH + maxLevel * LEVEL_GAP);
    nodes.push({ id: `app:${application.id}`, type: 'architecture', position: { x: appStartX, y: 24 }, draggable: true, selectable: false, deletable: false, className: 'entity-architecture-application-node', data: { kind: 'APPLICATION', title: application.label, subtitle: `${application.dataSourceName} / ${application.schema} / ${application.tables.length} tables`, applicationId: application.id, tone: appIndex % 4 } });
    let appBottom = 120;
    [...byLevel.entries()].sort(([a], [b]) => a - b).forEach(([level, levelIds]) => {
      let y = 122;
      levelIds.sort((a, b) => a.localeCompare(b)).forEach((id) => {
        const table = application.tables.find((candidate) => tableNodeId(application.id, candidate) === id) || shortTable(id);
        const graphNode = graphNodes.get(normalize(table));
        const columnState = columnsByNode.get(id) || { columns: [], loading: false, error: null };
        const rows = architectureRows(application, table, graphNode, crossLinks, fieldRules, expanded.has(id) ? columnState.columns : []);
        anchors.filter((anchor) => anchor.sliceId === application.id && normalize(anchor.table) === normalize(table)).forEach((anchor) => {
          const existing = rows.find((row) => normalize(row.column) === normalize(anchor.column));
          if (existing) {
            existing.input = true;
            if (!existing.badges.includes('LINK')) existing.badges.push('LINK');
          } else if (!expanded.has(id) || !columnState.columns.length) {
            rows.push({ key: `identity:${normalize(anchor.column)}`, column: anchor.column, type: 'EXPAND FOR TYPE', badges: ['LINK'], input: true, output: true });
          }
        });
        const plan = findTablePlan(tablePlans, application.id, table);
        const governedPiiCount = fieldRules.filter((rule) => rule.sliceId === application.id && normalize(rule.table) === normalize(table) && normalize(rule.piiStatus) === 'approved' && rule.piiType).length;
        const estimatedHeight = TABLE_HEADER_HEIGHT + Math.max(1, rows.length) * 36;
        nodes.push({ id, type: 'architecture', position: { x: appStartX + level * (TABLE_WIDTH + LEVEL_GAP), y }, className: 'entity-architecture-table-node', dragHandle: '.entity-architecture-flow-table-head', deletable: false, data: { kind: 'TABLE', title: graphNode?.label || table, subtitle: `${application.label} / ${application.schema}`, applicationId: application.id, table, tone: appIndex % 4, piiCount: Math.max(governedPiiCount, Number(graphNode?.piiCount || graphNode?.piiColumns?.length || 0)), rows, expanded: expanded.has(id), loadingColumns: columnState.loading, columnsError: columnState.error, plan } });
        y += estimatedHeight + ROW_GAP; appBottom = Math.max(appBottom, y);
      });
    });
    selectedEdges.forEach(({ edge, index, parent, child }) => {
      const relationship = catalogRelationship(application.id, edge, index, parent, child, crossLinks);
      const enabled = relationship.enabled !== false && relationship.preference !== 'NONE' && relationship.preference !== 'TOOL';
      const source = tableNodeId(application.id, parent);
      const target = tableNodeId(application.id, child);
      const sourceColumn = renderedColumn(nodes, source, edge.pkColumn);
      const targetColumn = renderedColumn(nodes, target, edge.fkColumn);
      edges.push(traversalEdge({
        id: `db:${application.id}:${edge.id || index}`,
        source,
        target,
        sourceHandle: sourceColumn ? encodeHandle('out:', sourceColumn) : undefined,
        targetHandle: targetColumn ? encodeHandle('in:', targetColumn) : undefined,
        label: relationshipLabel(edge),
        className: 'entity-architecture-edge is-catalog',
        q1: enabled && (relationship.q1 ?? findTablePlan(tablePlans, application.id, child).traverseParents),
        q2: enabled && (relationship.q2 ?? findTablePlan(tablePlans, application.id, parent).traverseChildren),
        deletable: false,
        manual: false,
        relationship
      }));
    });
    maxHeight = Math.max(maxHeight, appBottom + 80); appStartX += appWidth + APP_GAP;
  });
  crossLinks.filter((link) => link.source !== 'DB_CATALOG').forEach((link) => {
    const source = tableNodeId(link.parentSliceId, link.parentTable); const target = tableNodeId(link.childSliceId, link.childTable);
    if (!nodes.some((node) => node.id === source) || !nodes.some((node) => node.id === target)) return;
    const enabled = link.enabled !== false && link.preference !== 'NONE' && link.preference !== 'DB';
    const sourceColumn = renderedColumn(nodes, source, link.parentColumn);
    const targetColumn = renderedColumn(nodes, target, link.childColumn);
    edges.push(traversalEdge({
      id: `cross:${link.id}`,
      source,
      target,
      sourceHandle: sourceColumn ? encodeHandle('out:', sourceColumn) : undefined,
      targetHandle: targetColumn ? encodeHandle('in:', targetColumn) : undefined,
      label: `${link.parentColumn} -> ${link.childColumn}`,
      className: 'entity-architecture-edge is-cross',
      q1: enabled && (link.q1 ?? findTablePlan(tablePlans, link.childSliceId, link.childTable).traverseParents),
      q2: enabled && (link.q2 ?? findTablePlan(tablePlans, link.parentSliceId, link.parentTable).traverseChildren),
      deletable: true,
      manual: true,
      relationship: { ...link, enabled }
    }));
  });
  if (anchors.length) {
    const entityId = 'entity:governed';
    nodes.push({ id: entityId, type: 'architecture', position: { x: Math.max(28, (appStartX - APP_GAP) / 2 - 130), y: -86 }, draggable: true, deletable: false, className: 'entity-architecture-entity-node', data: { kind: 'ENTITY', title: entityName || 'Identity crosswalk' } });
    anchors.forEach((anchor) => {
      const target = tableNodeId(anchor.sliceId, anchor.table);
      const targetColumn = renderedColumn(nodes, target, anchor.column);
      if (targetColumn) edges.push({ id: `identity:${anchor.sliceId}`, source: entityId, sourceHandle: 'identity:out', target, targetHandle: encodeHandle('in:', targetColumn), label: anchor.column, type: 'default', deletable: false, className: 'entity-architecture-edge is-identity', style: { stroke: '#7950f2', strokeDasharray: '6 4', strokeLinecap: 'round', strokeLinejoin: 'round' }, markerEnd: { type: MarkerType.ArrowClosed, color: '#7950f2', width: 13, height: 13 } });
    });
  }
  return { nodes, edges, width: Math.max(1180, appStartX + 80), height: maxHeight };
}

function defaultTablePlan(sliceId: string, table: string): EntityTablePlan {
  return { sliceId, table, subsetWhereClause: '', criteria: [], traverseParents: true, traverseChildren: true, strategy: 'INHERIT', validatedAt: null };
}

function findTablePlan(plans: EntityTablePlan[], sliceId: string, table: string) {
  return plans.find((plan) => plan.sliceId === sliceId && normalize(plan.table) === normalize(table)) || defaultTablePlan(sliceId, table);
}

function traversalEdge(options: {
  id: string;
  source: string;
  target: string;
  sourceHandle?: string;
  targetHandle?: string;
  label?: string;
  className: string;
  q1: boolean;
  q2: boolean;
  deletable: boolean;
  manual: boolean;
  relationship?: CrossDatabaseLink;
}): Edge {
  const color = options.q1 && options.q2 ? '#0f766e' : options.q1 ? '#1971c2' : options.q2 ? '#2b8a3e' : '#94a3b8';
  const traversal = options.q1 && options.q2 ? 'Q1 + Q2' : options.q1 ? 'Q1 parent pull' : options.q2 ? 'Q2 child pull' : 'Traversal off';
  return {
    id: options.id,
    source: options.source,
    target: options.target,
    sourceHandle: options.sourceHandle,
    targetHandle: options.targetHandle,
    label: `${options.label || 'relationship'} · ${traversal}`,
    type: 'default',
    deletable: options.deletable,
    selectable: true,
    className: `${options.className}${options.q1 ? ' has-q1' : ''}${options.q2 ? ' has-q2' : ''}${!options.q1 && !options.q2 ? ' is-disabled' : ''}`,
    data: { q1: options.q1, q2: options.q2, relationship: options.relationship },
    style: {
      stroke: color,
      strokeWidth: options.manual ? 2.2 : 1.7,
      strokeDasharray: options.manual ? '7 4' : !options.q1 && !options.q2 ? '3 5' : undefined,
      strokeLinecap: 'round',
      strokeLinejoin: 'round',
      opacity: !options.q1 && !options.q2 ? 0.48 : 1
    },
    markerStart: options.q1 ? { type: MarkerType.ArrowClosed, color, width: 13, height: 13 } : undefined,
    markerEnd: options.q2 ? { type: MarkerType.ArrowClosed, color, width: 13, height: 13 } : undefined
  };
}

function architectureRows(application: LoadedApplication, table: string, graphNode: DiscoveryGraphNode | undefined, crossLinks: CrossDatabaseLink[], fieldRules: ArchitectureFieldRule[], allColumns: DataColumn[]) {
  const catalogPk = new Set<string>(); const catalogFk = new Set<string>(); const linked = new Set<string>();
  (application.graph?.edges || []).forEach((edge) => { if (normalize(edge.from) === normalize(table) && edge.pkColumn) catalogPk.add(normalize(edge.pkColumn)); if (normalize(edge.to) === normalize(table) && edge.fkColumn) catalogFk.add(normalize(edge.fkColumn)); });
  crossLinks.forEach((link) => { if (link.parentSliceId === application.id && normalize(link.parentTable) === normalize(table)) linked.add(normalize(link.parentColumn)); if (link.childSliceId === application.id && normalize(link.childTable) === normalize(table)) linked.add(normalize(link.childColumn)); });
  const pii = new Map((graphNode?.piiColumns || []).map((column) => [normalize(column.column), column]));
  fieldRules.filter((rule) => rule.sliceId === application.id && normalize(rule.table) === normalize(table) && normalize(rule.piiStatus) === 'approved' && rule.piiType).forEach((rule) => {
    pii.set(normalize(rule.column), { column: rule.column, piiType: rule.piiType || 'PII', function: rule.maskFunction || undefined, status: 'APPROVED', confidence: rule.confidence || undefined });
  });
  const rows: ArchitectureRow[] = []; const seen = new Set<string>();
  const add = (row: ArchitectureRow) => { if (!row.column || seen.has(normalize(row.column))) return; seen.add(normalize(row.column)); rows.push(row); };
  if (allColumns.length) {
    allColumns.forEach((column) => {
      const clean = normalize(column.column);
      const piiColumn = pii.get(clean);
      const badges: ArchitectureRow['badges'] = [];
      if (catalogPk.has(clean)) badges.push('PK');
      if (catalogFk.has(clean)) badges.push('FK');
      if (linked.has(clean)) badges.push('LINK');
      if (piiColumn) badges.push('PII');
      if (column.nullable === false) badges.push('REQUIRED');
      if (column.nullable === true) badges.push('NULL');
      add({ key: `column:${clean}`, column: column.column, type: formatColumnType(column), detail: piiColumn?.piiType || undefined, badges, input: true, output: true });
    });
  } else {
    const previewColumns = new Set([...catalogPk, ...catalogFk, ...linked, ...pii.keys()]);
    previewColumns.forEach((column) => {
      const piiColumn = pii.get(column);
      const badges: ArchitectureRow['badges'] = [];
      if (catalogPk.has(column)) badges.push('PK');
      if (catalogFk.has(column)) badges.push('FK');
      if (linked.has(column)) badges.push('LINK');
      if (piiColumn) badges.push('PII');
      add({ key: `preview:${column}`, column: piiColumn?.column || column, type: 'EXPAND FOR TYPE', detail: piiColumn?.piiType || undefined, badges, input: catalogPk.has(column) || catalogFk.has(column) || linked.has(column), output: catalogPk.has(column) || catalogFk.has(column) || linked.has(column) });
    });
  }
  return rows;
}

function formatColumnType(column: DataColumn) {
  const rawType = String(column.type || '').trim().replace(/\s+/g, ' ').toUpperCase();
  if (!rawType) return 'TYPE UNKNOWN';
  if (/\([^)]*\)/.test(rawType)) return rawType;

  const size = Number(column.size);
  if (!Number.isFinite(size) || size <= 0) return rawType;

  const supportsLength = /^(?:CHAR|CHARACTER|CHARACTER VARYING|VARCHAR|VARCHAR2|NVARCHAR|NVARCHAR2|NCHAR|BINARY|VARBINARY|RAW|BIT VARYING)$/.test(rawType);
  const supportsPrecision = /^(?:DECIMAL|DEC|NUMERIC|NUMBER)$/.test(rawType);
  if (!supportsLength && !supportsPrecision) return rawType;
  if (size >= 2_147_483_647) return `${rawType}(MAX)`;
  if (supportsPrecision && column.scale != null && Number.isFinite(Number(column.scale)) && Number(column.scale) >= 0) {
    return `${rawType}(${Math.trunc(size)},${Math.trunc(Number(column.scale))})`;
  }
  return `${rawType}(${Math.trunc(size)})`;
}

function columnBadgeTitle(badge: Exclude<ArchitectureRow['badges'][number], 'PII'>) {
  if (badge === 'PK') return 'Primary key';
  if (badge === 'FK') return 'Foreign key';
  if (badge === 'NULL') return 'Nullable';
  if (badge === 'REQUIRED') return 'Not nullable';
  return 'Cross-application relationship';
}

function catalogRelationship(
  applicationId: string,
  edge: DiscoveryGraphEdge,
  index: number,
  parent: string,
  child: string,
  relationships: CrossDatabaseLink[]
): CrossDatabaseLink {
  const existing = relationships.find((link) => link.source === 'DB_CATALOG'
    && link.parentSliceId === applicationId
    && link.childSliceId === applicationId
    && normalize(link.parentTable) === normalize(parent)
    && normalize(link.childTable) === normalize(child)
    && (!edge.pkColumn || normalize(link.parentColumn) === normalize(edge.pkColumn))
    && (!edge.fkColumn || normalize(link.childColumn) === normalize(edge.fkColumn)));
  return existing || {
    id: `catalog:${applicationId}:${edge.id || index}`,
    parentSliceId: applicationId,
    parentTable: parent,
    parentColumn: edge.pkColumn || '',
    childSliceId: applicationId,
    childTable: child,
    childColumn: edge.fkColumn || '',
    kind: 'PARENT_CHILD',
    source: 'DB_CATALOG',
    preference: 'AUTO',
    q1: true,
    q2: true,
    enabled: true
  };
}

function traversalSteps(edges: Edge[], nodes: ArchitectureFlowNode[]) {
  const titleById = new Map(nodes.map((node) => [node.id, node.data.title]));
  return edges.flatMap((edge) => {
    if (edge.id.startsWith('identity:')) return [];
    const data = edge.data as { q1?: boolean; q2?: boolean; relationship?: CrossDatabaseLink } | undefined;
    const relationship = data?.relationship;
    const source = titleById.get(edge.source) || shortTable(edge.source);
    const target = titleById.get(edge.target) || shortTable(edge.target);
    const sourceLabel = relationship?.source === 'DB_CATALOG' ? 'database catalog' : 'governed tool definition';
    const columnPath = relationship?.parentColumn && relationship?.childColumn
      ? `${relationship.parentColumn} -> ${relationship.childColumn}`
      : String(edge.label || 'configured key');
    const steps: Array<{ id: string; title: string; description: string }> = [];
    if (data?.q1) steps.push({
      id: `${edge.id}:q1`,
      title: `Q1 · ${target} requires ${source}`,
      description: `For each selected ${target} row, include its required parent row from ${source} through ${columnPath}. Source: ${sourceLabel}.`
    });
    if (data?.q2) steps.push({
      id: `${edge.id}:q2`,
      title: `Q2 · ${source} includes ${target}`,
      description: `For each selected ${source} row, include dependent ${target} rows through ${columnPath}. Source: ${sourceLabel}.`
    });
    return steps;
  });
}

function relationshipPreferenceOptions(
  selected: CrossDatabaseLink | undefined,
  relationships: CrossDatabaseLink[],
  applications: LoadedApplication[]
) {
  const options: Array<{ value: RelationshipPreference; label: string }> = [{ value: 'AUTO', label: 'Automatic source' }];
  if (!selected) return options;
  const sameEndpoint = (link: CrossDatabaseLink) => normalize(link.parentTable) === normalize(selected.parentTable)
    && normalize(link.childTable) === normalize(selected.childTable)
    && normalize(link.parentColumn) === normalize(selected.parentColumn)
    && normalize(link.childColumn) === normalize(selected.childColumn);
  const hasTool = selected.source !== 'DB_CATALOG' || relationships.some((link) => link.source !== 'DB_CATALOG' && sameEndpoint(link));
  const application = applications.find((candidate) => candidate.id === selected.parentSliceId && candidate.id === selected.childSliceId);
  const hasDb = selected.source === 'DB_CATALOG' || (application?.graph?.edges || []).some((edge) =>
    normalize(edge.from) === normalize(selected.parentTable)
    && normalize(edge.to) === normalize(selected.childTable)
    && (!selected.parentColumn || normalize(edge.pkColumn) === normalize(selected.parentColumn))
    && (!selected.childColumn || normalize(edge.fkColumn) === normalize(selected.childColumn)));
  if (hasDb) options.push({ value: 'DB', label: 'Database catalog' });
  if (hasTool) options.push({ value: 'TOOL', label: 'Tool-defined' });
  options.push({ value: 'NONE', label: 'Use no relationship' });
  return options;
}

function relationshipLevels(ids: string[], edges: Array<{ source: string; target: string }>) {
  const level = new Map(ids.map((id) => [id, 0])); const indegree = new Map(ids.map((id) => [id, 0])); const children = new Map(ids.map((id) => [id, [] as string[]]));
  edges.forEach((edge) => { if (!indegree.has(edge.source) || !indegree.has(edge.target)) return; indegree.set(edge.target, (indegree.get(edge.target) || 0) + 1); children.get(edge.source)?.push(edge.target); });
  const queue = ids.filter((id) => indegree.get(id) === 0); const visited = new Set<string>();
  while (queue.length) { const current = queue.shift() as string; visited.add(current); for (const child of children.get(current) || []) { level.set(child, Math.max(level.get(child) || 0, (level.get(current) || 0) + 1)); indegree.set(child, (indegree.get(child) || 0) - 1); if (indegree.get(child) === 0) queue.push(child); } }
  ids.filter((id) => !visited.has(id)).forEach((id, index) => level.set(id, index % 3)); return level;
}

function traceNodes(start: string, edges: Edge[]) { const parents = reachable(start, edges, 'up'); const children = reachable(start, edges, 'down'); return { parents, children, all: connected(start, edges) }; }
function reachable(start: string, edges: Edge[], direction: 'down' | 'up') { const seen = new Set<string>(); const queue = [start]; while (queue.length) { const current = queue.shift() as string; edges.filter((edge) => traversalAllowed(edge, direction)).forEach((edge) => { const next = direction === 'down' ? edge.source === current ? edge.target : null : edge.target === current ? edge.source : null; if (next && !seen.has(next)) { seen.add(next); queue.push(next); } }); } seen.delete(start); return seen; }
function connected(start: string, edges: Edge[]) { const seen = new Set<string>([start]); const queue = [start]; while (queue.length) { const current = queue.shift() as string; edges.filter((edge) => traversalAllowed(edge, 'either')).forEach((edge) => { const next = edge.source === current ? edge.target : edge.target === current ? edge.source : null; if (next && !seen.has(next)) { seen.add(next); queue.push(next); } }); } return seen; }
function traversalAllowed(edge: Edge, direction: 'down' | 'up' | 'either') {
  if (edge.id.startsWith('identity:')) return false;
  const data = edge.data as { q1?: boolean; q2?: boolean } | undefined;
  if (!data || (data.q1 === undefined && data.q2 === undefined)) return true;
  if (direction === 'up') return data.q1 === true;
  if (direction === 'down') return data.q2 === true;
  return data.q1 === true || data.q2 === true;
}
function reconcileModelNodes(current: ArchitectureFlowNode[], model: ArchitectureFlowNode[]) {
  const currentById = new Map(current.map((node) => [node.id, node]));
  return model.map((node) => {
    const previous = currentById.get(node.id);
    if (!previous) return node;
    return {
      ...node,
      selected: previous.selected,
      dragging: previous.dragging,
      measured: previous.measured
    };
  });
}
function reconcileModelEdges(current: Edge[], model: Edge[]) {
  const currentById = new Map(current.map((edge) => [edge.id, edge]));
  return model.map((edge) => ({
    ...edge,
    selected: currentById.get(edge.id)?.selected || false
  }));
}
function resolveApplicationPositions(nodes: ArchitectureFlowNode[], overrides: PositionMap) {
  const resolved = nodes.map((node) => ({
    ...node,
    position: validPosition(overrides[node.id]) || node.position
  }));
  const applicationIds = resolved.flatMap((node) =>
    node.data.kind === 'APPLICATION' && node.data.applicationId ? [node.data.applicationId] : []
  );
  const manuallyPositioned = new Set(applicationIds.filter((applicationId) =>
    resolved.some((node) => node.data.applicationId === applicationId && validPosition(overrides[node.id]))
  ));
  applicationIds.forEach((applicationId) => {
    const headerId = `app:${applicationId}`;
    const baseHeader = nodes.find((node) => node.id === headerId);
    const movedHeader = validPosition(overrides[headerId]);
    if (!baseHeader || !movedHeader) return;
    const dx = movedHeader.x - baseHeader.position.x;
    const dy = movedHeader.y - baseHeader.position.y;
    resolved.forEach((node) => {
      if (node.data.applicationId !== applicationId || validPosition(overrides[node.id])) return;
      node.position = { x: node.position.x + dx, y: node.position.y + dy };
    });
  });
  const occupied = applicationIds.flatMap((applicationId) => {
    if (!manuallyPositioned.has(applicationId)) return [];
    const bounds = canvasNodeBounds(resolved.filter((node) => node.data.applicationId === applicationId));
    return bounds ? [bounds] : [];
  });

  applicationIds.forEach((applicationId) => {
    if (manuallyPositioned.has(applicationId)) return;
    const members = resolved.filter((node) => node.data.applicationId === applicationId);
    let bounds = canvasNodeBounds(members);
    if (!bounds) return;
    if (occupied.length) {
      const rightmost = occupied.reduce((candidate, current) => current.right > candidate.right ? current : candidate);
      const shiftX = rightmost.right + APP_GAP - bounds.left;
      const shiftY = rightmost.top - bounds.top;
      members.forEach((node) => {
        node.position = { x: node.position.x + shiftX, y: node.position.y + shiftY };
      });
      bounds = canvasNodeBounds(members) || bounds;
    }
    if (bounds) occupied.push(bounds);
  });
  return resolved;
}
type CanvasBounds = { left: number; top: number; right: number; bottom: number; width: number; height: number };
function canvasNodeBounds(nodes: ArchitectureFlowNode[]): CanvasBounds | null {
  if (!nodes.length) return null;
  const left = Math.min(...nodes.map((node) => node.position.x));
  const top = Math.min(...nodes.map((node) => node.position.y));
  const right = Math.max(...nodes.map((node) => node.position.x + nodeDimensions(node).width));
  const bottom = Math.max(...nodes.map((node) => node.position.y + nodeDimensions(node).height));
  return {
    left,
    top,
    right,
    bottom,
    width: Math.max(1, right - left),
    height: Math.max(1, bottom - top)
  };
}
function nodeDimensions(node: ArchitectureFlowNode) {
  const measuredWidth = Number(node.measured?.width);
  const measuredHeight = Number(node.measured?.height);
  const width = Number.isFinite(measuredWidth) && measuredWidth > 0 ? measuredWidth : TABLE_WIDTH;
  if (Number.isFinite(measuredHeight) && measuredHeight > 0) return { width, height: measuredHeight };
  if (node.data.kind === 'APPLICATION') return { width, height: 58 };
  if (node.data.kind === 'ENTITY') return { width, height: 54 };
  return { width, height: TABLE_HEADER_HEIGHT + Math.max(1, node.data.rows?.length || 0) * 36 };
}
function validPosition(position?: { x: number; y: number } | null) {
  return position && Number.isFinite(position.x) && Number.isFinite(position.y) ? position : null;
}
function canvasStructureIds(applications: LoadedApplication[]) {
  return applications.flatMap((application) => [
    `app:${application.id}`,
    ...application.tables.map((table) => tableNodeId(application.id, table))
  ]);
}
function tableReference(nodeId: string, applications: LoadedApplication[]) { for (const application of applications) { const table = application.tables.find((candidate) => tableNodeId(application.id, candidate) === nodeId); if (table) return { application, table }; } return null; }
function flowBoardSize(nodes: ArchitectureFlowNode[], baseWidth: number, baseHeight: number) { const maxX = nodes.reduce((value, node) => Math.max(value, node.position.x + (node.measured?.width || TABLE_WIDTH)), baseWidth); const maxY = nodes.reduce((value, node) => Math.max(value, node.position.y + (node.measured?.height || 200)), baseHeight); return { width: Math.max(baseWidth, maxX + 180), height: Math.max(baseHeight, maxY + 180) }; }
function encodeHandle(prefix: 'in:' | 'out:', column: string) { return `${prefix}${encodeURIComponent(column)}`; }
function decodeHandle(handle: string, prefix: 'in:' | 'out:') { if (!handle.startsWith(prefix)) return ''; try { return decodeURIComponent(handle.slice(prefix.length)); } catch { return handle.slice(prefix.length); } }
function decodeAnyHandle(handle: string) { return handle.startsWith('in:') ? decodeHandle(handle, 'in:') : handle.startsWith('out:') ? decodeHandle(handle, 'out:') : ''; }
function renderedColumn(nodes: ArchitectureFlowNode[], nodeId: string, requested?: string | null) {
  if (!requested) return '';
  const node = nodes.find((candidate) => candidate.id === nodeId);
  if (!node || node.data.loadingColumns || node.data.columnsError) return '';
  return (node.data.rows || []).find((row) => normalize(row.column) === normalize(requested))?.column || '';
}
function tableNodeId(applicationId: string, table: string) { return `table:${applicationId}:${normalize(table)}`; }
function shortTable(nodeId: string) { return nodeId.split(':').at(-1) || nodeId; }
function normalize(value?: string | null) { return String(value || '').trim().toLowerCase(); }
function relationshipLabel(edge: DiscoveryGraphEdge) { if (edge.pkColumn && edge.fkColumn) return edge.pkColumn === edge.fkColumn ? edge.fkColumn : `${edge.pkColumn} -> ${edge.fkColumn}`; return edge.fkColumn || edge.pkColumn || edge.label || undefined; }
