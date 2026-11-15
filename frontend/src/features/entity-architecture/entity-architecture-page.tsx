'use client';

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Group, Loader, Modal, ScrollArea, Stack, Text, TextInput, Tooltip, UnstyledButton } from '@mantine/core';
import { useDisclosure, useLocalStorage } from '@mantine/hooks';
import { notifications } from '@mantine/notifications';
import { IconEdit, IconFolderOpen, IconFocusCentered, IconGitMerge, IconHistory, IconLink, IconLock, IconPlus, IconRefresh, IconRoute, IconSearch, IconShieldSearch, IconTablePlus, IconTrash, IconUser, IconUsers, IconWorld } from '@tabler/icons-react';
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import Link from 'next/link';

import { useConfirm } from '@/components/confirm';
import { apiFetch, apiPost, apiPut } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { keys } from '@/lib/keys';
import type { DiscoveryGraph } from '@/features/pii-discovery/types';
import { ApplicationDrawer } from './application-drawer';
import { ArchitectureCanvas } from './architecture-canvas';
import { CrossLinkDrawer } from './cross-link-drawer';
import { FieldIntelligenceWorkspace } from './field-intelligence-workspace';
import { EntityAiDesign } from './entity-ai-design';
import { MergeDrawer, type EntityMergeDraft } from './merge-drawer';
import { EntityOperationWorkspace } from './entity-operation-workspace';
import { emptyPlan, TablePlanningWorkspace } from './table-planning-workspace';
import type {
  ApplicationSlice,
  ArchitectureFieldRule,
  ArchitectureLayout,
  ArchitectureModelStatus,
  CreatedArchitecture,
  CrossDatabaseLink,
  EntityArchitectureSummary,
  EntityArchitectureVisibility,
  EntityArchitectureWorkspace,
  EntityArchitectureVersionSummary,
  EntityTablePlan,
  IdentityAnchor,
  LoadedApplication
} from './types';

const STORAGE_KEY = 'forgetdm.entity-architecture.applications';
const CROSS_LINK_STORAGE_KEY = 'forgetdm.entity-architecture.cross-links';
const FIELD_RULE_STORAGE_KEY = 'forgetdm.entity-architecture.field-rules';
const TABLE_PLAN_STORAGE_KEY = 'forgetdm.entity-architecture.table-plans';
const MODEL_STATUS_STORAGE_KEY = 'forgetdm.entity-architecture.model-status';
const MODEL_NAME_STORAGE_KEY = 'forgetdm.entity-architecture.model-name';
const MODEL_DESCRIPTION_STORAGE_KEY = 'forgetdm.entity-architecture.model-description';
const MODEL_DOMAIN_STORAGE_KEY = 'forgetdm.entity-architecture.model-domain';
const ENTITY_ID_STORAGE_KEY = 'forgetdm.entity-architecture.entity-id';
const ANCHOR_STORAGE_KEY = 'forgetdm.entity-architecture.anchors';
const LAYOUT_STORAGE_KEY = 'forgetdm.entity-architecture.layout';
const EXPANDED_STORAGE_KEY = 'forgetdm.entity-architecture.expanded-tables';
const PLAN_MODE_STORAGE_KEY = 'forgetdm.entity-architecture.plan-mode';
const DIRTY_STORAGE_KEY = 'forgetdm.entity-architecture.dirty';
const HISTORY_SELECTION_KEY = 'forgetdmEntityArchitectureSelection';

type MemberKeyRepairPreview = { entityId: number; version: number; ready: boolean; members: Array<{
  memberId: number; applicationId: string; schema: string; table: string;
  currentKey: string | null; physicalPrimaryKey: string | null; changed: boolean;
}> };

const PUBLISH_AUDIENCES: Array<{
  value: EntityArchitectureVisibility;
  label: string;
  description: string;
  icon: typeof IconLock;
}> = [
  { value: 'PRIVATE', label: 'Private', description: 'Only the entity application owner and administrators can open it.', icon: IconUser },
  { value: 'GROUP', label: 'Owner group', description: 'The owner and members of the owner group can open it.', icon: IconUsers },
  { value: 'SHARED', label: 'Shared', description: 'Any authenticated user with Entity Architecture route permission can open it.', icon: IconWorld }
];

export function EntityArchitecturePage() {
  const queryClient = useQueryClient();
  const { can } = usePermissions();
  const [applications, setApplications] = useLocalStorage<ApplicationSlice[]>({ key: STORAGE_KEY, defaultValue: [] });
  const [crossLinks, setCrossLinks] = useLocalStorage<CrossDatabaseLink[]>({ key: CROSS_LINK_STORAGE_KEY, defaultValue: [] });
  const [fieldRules, setFieldRules] = useLocalStorage<ArchitectureFieldRule[]>({ key: FIELD_RULE_STORAGE_KEY, defaultValue: [] });
  const [tablePlans, setTablePlans] = useLocalStorage<EntityTablePlan[]>({ key: TABLE_PLAN_STORAGE_KEY, defaultValue: [] });
  const [modelStatus, setModelStatus] = useLocalStorage<ArchitectureModelStatus>({ key: MODEL_STATUS_STORAGE_KEY, defaultValue: 'DRAFT' });
  const [modelName, setModelName] = useLocalStorage<string>({ key: MODEL_NAME_STORAGE_KEY, defaultValue: '' });
  const [modelDescription, setModelDescription] = useLocalStorage<string>({ key: MODEL_DESCRIPTION_STORAGE_KEY, defaultValue: '' });
  const [modelDomain, setModelDomain] = useLocalStorage<string>({ key: MODEL_DOMAIN_STORAGE_KEY, defaultValue: '' });
  const [storedEntityId, setStoredEntityId] = useLocalStorage<number | null>({ key: ENTITY_ID_STORAGE_KEY, defaultValue: null });
  const [anchors, setAnchors] = useLocalStorage<IdentityAnchor[]>({ key: ANCHOR_STORAGE_KEY, defaultValue: [] });
  const [layout, setLayout] = useLocalStorage<ArchitectureLayout>({ key: LAYOUT_STORAGE_KEY, defaultValue: { nodes: {}, groups: {} } });
  const [expandedTableIds, setExpandedTableIds] = useLocalStorage<string[]>({ key: EXPANDED_STORAGE_KEY, defaultValue: [] });
  const [planMode, setPlanMode] = useLocalStorage<EntityArchitectureWorkspace['planMode']>({ key: PLAN_MODE_STORAGE_KEY, defaultValue: 'PASSTHROUGH' });
  const [workspaceDirty, setWorkspaceDirty] = useLocalStorage<boolean>({ key: DIRTY_STORAGE_KEY, defaultValue: false });
  const { confirm, confirmElement } = useConfirm();
  const [editing, setEditing] = useState<ApplicationSlice | null>(null);
  const [focusedFieldTable, setFocusedFieldTable] = useState<{ sliceId: string; table: string } | null>(null);
  const [aiDesignOpened, setAiDesignOpened] = useState(false);
  const [focusedPlanTable, setFocusedPlanTable] = useState<{ sliceId: string; table: string } | null>(null);
  const [applicationOpened, applicationDrawer] = useDisclosure(false);
  const [crossLinkOpened, crossLinkDrawer] = useDisclosure(false);
  const [mergeOpened, mergeDrawer] = useDisclosure(false);
  const [fieldWorkspaceOpened, fieldWorkspace] = useDisclosure(false);
  const [tablePlanOpened, tablePlanWorkspace] = useDisclosure(false);
  const [operationOpened, operationWorkspace] = useDisclosure(false);
  const [versionsOpened, versionsModal] = useDisclosure(false);
  const [keyRepairOpened, keyRepairModal] = useDisclosure(false);
  const [entityPickerOpened, entityPicker] = useDisclosure(false);
  const [publishAudienceOpened, publishAudienceModal] = useDisclosure(false);
  const [publishVisibility, setPublishVisibility] = useState<EntityArchitectureVisibility>('GROUP');
  const [publishVisibilityChoice, setPublishVisibilityChoice] = useState<EntityArchitectureVisibility>('GROUP');
  const [entitySearch, setEntitySearch] = useState('');
  const [openingEntityId, setOpeningEntityId] = useState<number | null>(null);
  const [canvasFocusRequest, setCanvasFocusRequest] = useState<{ applicationId: string; sequence: number } | null>(null);
  const [loadedEntityId, setLoadedEntityId] = useState<number | null>(null);
  const pendingHydrationRef = useRef<string | null>(null);
  const [urlSelection, setUrlSelection] = useState<{
    resolved: boolean;
    present: boolean;
    historyBound: boolean;
    entityId: number | null;
    error: string | null;
  }>({ resolved: false, present: false, historyBound: false, entityId: null, error: null });
  const entityId = urlSelection.resolved
    ? (urlSelection.present || urlSelection.historyBound ? urlSelection.entityId : storedEntityId)
    : null;
  const localDraftSelected = workspaceDirty && entityId === storedEntityId;
  const readOnly = ['PUBLISHED', 'CREATED', 'ACTIVE'].includes(String(modelStatus).toUpperCase());
  const entity: CreatedArchitecture['entity'] | null = entityId && (loadedEntityId === entityId || localDraftSelected)
    ? { id: entityId, name: modelName, status: modelStatus }
    : null;
  const totalTables = applications.reduce((count, application) => count + application.tables.length, 0);

  useEffect(() => {
    const syncUrlSelection = () => {
      const rawEntityId = new URLSearchParams(window.location.search).get('entityId');
      if (rawEntityId === null) {
        const historySelection = readHistorySelection(window.history.state);
        if (historySelection.found) {
          setLoadedEntityId((current) => current === historySelection.entityId ? current : null);
        }
        setUrlSelection({
          resolved: true,
          present: false,
          historyBound: historySelection.found,
          entityId: historySelection.entityId,
          error: null
        });
        return;
      }
      const parsedEntityId = Number(rawEntityId);
      if (!Number.isSafeInteger(parsedEntityId) || parsedEntityId <= 0) {
        setUrlSelection({
          resolved: true,
          present: true,
          historyBound: false,
          entityId: null,
          error: `“${rawEntityId}” is not a valid entity application id.`
        });
        return;
      }
      setLoadedEntityId((current) => current === parsedEntityId ? current : null);
      setUrlSelection({ resolved: true, present: true, historyBound: false, entityId: parsedEntityId, error: null });
    };

    syncUrlSelection();
    window.addEventListener('popstate', syncUrlSelection);
    return () => window.removeEventListener('popstate', syncUrlSelection);
  }, []);

  const applyWorkspace = useCallback((workspace: EntityArchitectureWorkspace, fallbackAnchors: IdentityAnchor[] = []) => {
    const hydratedApplications = (workspace.applications || []).map((application) => ({
      ...application,
      dataSourceName: application.dataSourceName || `Source ${application.dataSourceId}`,
      tables: application.tables || []
    }));
    const hydratedRelationships = (workspace.relationships || []).map(normalizeRelationship);
    const hydratedFieldRules = (workspace.fieldRules || []).map((rule) => ({ ...rule, executionAction: rule.executionAction || inferExecutionAction(rule) }));
    const hydratedTablePlans = (workspace.tablePlans || []).map((plan) => ({ ...plan, strategy: plan.strategy || 'INHERIT' as const }));
    const hydratedStatus = normalizeModelStatus(workspace.status);
    const hydratedLayout = workspace.layout || { nodes: {}, groups: {} };
    const hydratedExpandedTableIds = workspace.expandedTableIds || [];
    const hydratedPlanMode = workspace.planMode || 'PASSTHROUGH';
    const fallbackBySlice = new Map(fallbackAnchors.map((anchor) => [anchor.sliceId, anchor]));
    if (workspace.root?.sliceId) fallbackBySlice.delete(workspace.root.sliceId);
    const hydratedAnchors = workspace.root?.sliceId ? [workspace.root, ...fallbackBySlice.values()] : [...fallbackBySlice.values()];
    setApplications(hydratedApplications);
    setCrossLinks(hydratedRelationships);
    setFieldRules(hydratedFieldRules);
    setTablePlans(hydratedTablePlans);
    setModelStatus(hydratedStatus);
    setModelName(workspace.name || '');
    setModelDescription(workspace.description || '');
    setModelDomain(workspace.domain || '');
    setStoredEntityId(workspace.entityId || null);
    setLoadedEntityId(workspace.entityId || null);
    setAnchors(hydratedAnchors);
    setLayout(hydratedLayout);
    setExpandedTableIds(hydratedExpandedTableIds);
    setPlanMode(hydratedPlanMode);
    const hydratedVisibility = normalizeVisibility(workspace.visibility);
    setPublishVisibility(hydratedVisibility);
    setPublishVisibilityChoice(hydratedVisibility);
    setWorkspaceDirty(false);
  }, [setAnchors, setApplications, setCrossLinks, setExpandedTableIds, setFieldRules, setLayout, setModelDescription, setModelDomain, setModelName, setModelStatus, setPlanMode, setStoredEntityId, setTablePlans, setWorkspaceDirty]);

  const clearWorkspace = useCallback(() => {
    setApplications([]);
    setCrossLinks([]);
    setFieldRules([]);
    setTablePlans([]);
    setModelStatus('DRAFT');
    setModelName('');
    setModelDescription('');
    setModelDomain('');
    setStoredEntityId(null);
    setLoadedEntityId(null);
    setAnchors([]);
    setLayout({ nodes: {}, groups: {} });
    setExpandedTableIds([]);
    setPlanMode('PASSTHROUGH');
    setPublishVisibility('GROUP');
    setPublishVisibilityChoice('GROUP');
    setWorkspaceDirty(false);
  }, [setAnchors, setApplications, setCrossLinks, setExpandedTableIds, setFieldRules, setLayout, setModelDescription, setModelDomain, setModelName, setModelStatus, setPlanMode, setStoredEntityId, setTablePlans, setWorkspaceDirty]);

  const restoreDirtyWorkspaceSelection = useCallback(() => {
    replaceEntitySelectionUrl(storedEntityId);
    setLoadedEntityId(storedEntityId);
    setUrlSelection({
      resolved: true,
      present: storedEntityId !== null,
      historyBound: storedEntityId === null,
      entityId: storedEntityId,
      error: null
    });
  }, [storedEntityId]);

  const architectureListQuery = useQuery({
    queryKey: ['entity-architectures', 'summaries'],
    queryFn: () => apiFetch<EntityArchitectureSummary[]>('/api/entity-architectures'),
    staleTime: 15_000,
    retry: false
  });

  const workspaceQuery = useQuery({
    queryKey: ['entity-architectures', entityId],
    enabled: Boolean(entityId),
    queryFn: () => apiFetch<EntityArchitectureWorkspace>(`/api/entity-architectures/${entityId}`),
    staleTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    retry: false
  });
  const versionsQuery = useQuery({
    queryKey: ['entity-architectures', entityId, 'versions'],
    enabled: Boolean(entityId && versionsOpened),
    queryFn: () => apiFetch<EntityArchitectureVersionSummary[]>(`/api/entity-architectures/${entityId}/versions`)
  });
  const keyRepairQuery = useQuery({
    queryKey: ['entity-architectures', entityId, 'key-repair'],
    queryFn: () => apiFetch<MemberKeyRepairPreview>(`/api/entity-architectures/${entityId}/member-keys/repair-preview`),
    enabled: keyRepairOpened && Boolean(entityId)
  });

  useEffect(() => {
    if (!entityId || !workspaceQuery.data || workspaceQuery.isFetching || workspaceQuery.isError) return;
    if (workspaceDirty) {
      if (entityId === storedEntityId) return;
      const token = `workspace:${entityId}:${workspaceQuery.dataUpdatedAt}`;
      if (pendingHydrationRef.current === token) return;
      pendingHydrationRef.current = token;
      void confirm({
        title: 'Discard unsaved architecture changes?',
        message: `Open entity application #${entityId} and discard the unsaved architecture currently restored in this browser?`,
        okText: 'Discard and open',
        danger: true
      }).then((discard) => {
        if (pendingHydrationRef.current !== token) return;
        if (discard) applyWorkspace(workspaceQuery.data as EntityArchitectureWorkspace);
        else restoreDirtyWorkspaceSelection();
      }).finally(() => {
        if (pendingHydrationRef.current === token) pendingHydrationRef.current = null;
      });
      return;
    }
    applyWorkspace(workspaceQuery.data);
  }, [applyWorkspace, confirm, entityId, restoreDirtyWorkspaceSelection, storedEntityId, workspaceDirty, workspaceQuery.data, workspaceQuery.dataUpdatedAt, workspaceQuery.isError, workspaceQuery.isFetching]);

  useEffect(() => {
    if (!urlSelection.resolved || urlSelection.error || !urlSelection.historyBound || entityId !== null) return;
    if (workspaceDirty && storedEntityId === null) return;
    if (!workspaceDirty) {
      clearWorkspace();
      return;
    }
    const token = 'workspace:blank';
    if (pendingHydrationRef.current === token) return;
    pendingHydrationRef.current = token;
    void confirm({
      title: 'Discard unsaved architecture changes?',
      message: 'Return to a blank Entity Architecture workspace and discard the unsaved changes in this browser?',
      okText: 'Discard and continue',
      danger: true
    }).then((discard) => {
      if (pendingHydrationRef.current !== token) return;
      if (discard) clearWorkspace();
      else restoreDirtyWorkspaceSelection();
    }).finally(() => {
      if (pendingHydrationRef.current === token) pendingHydrationRef.current = null;
    });
  }, [clearWorkspace, confirm, entityId, restoreDirtyWorkspaceSelection, storedEntityId, urlSelection.error, urlSelection.historyBound, urlSelection.resolved, workspaceDirty]);

  const workspaceReady = !urlSelection.error && (!entityId || loadedEntityId === entityId || localDraftSelected);
  const workspaceLoading = Boolean(entityId && !workspaceQuery.isError && (!workspaceReady || workspaceQuery.isPending));
  const canvasApplications = workspaceReady ? applications : [];

  const filteredArchitectures = useMemo(() => {
    const query = normalize(entitySearch);
    if (!query) return architectureListQuery.data || [];
    return (architectureListQuery.data || []).filter((architecture) => [
      architecture.name,
      architecture.domain,
      architecture.status,
      architecture.entityId
    ].some((value) => normalize(String(value || '')).includes(query)));
  }, [architectureListQuery.data, entitySearch]);

  const graphQueries = useQueries({
    queries: canvasApplications.map((application) => ({
      queryKey: keys.discovery.graph(application.dataSourceId, application.schema, ''),
      queryFn: () => apiFetch<DiscoveryGraph>(
        `/api/discovery/graph/${application.dataSourceId}?schema=${encodeURIComponent(application.schema)}`
      ),
      staleTime: 30_000
    }))
  });
  const graphVersion = graphQueries
    .map((query) => `${query.dataUpdatedAt}:${query.errorUpdatedAt}:${query.fetchStatus}`)
    .join('|');
  const loadedApplications = useMemo<LoadedApplication[]>(
    () => canvasApplications.map((application, index) => ({
      ...application,
      graph: graphQueries[index]?.data,
      graphLoading: graphQueries[index]?.isPending,
      graphError: graphQueries[index]?.error instanceof Error ? graphQueries[index].error.message : null
    })),
    [canvasApplications, graphVersion]
  );

  const createEntity = useMutation({
    mutationFn: (draft: EntityMergeDraft) => {
      const primary = loadedApplications.find((application) => application.id === draft.primarySliceId);
      const primaryAnchor = draft.anchors.find((anchor) => anchor.sliceId === draft.primarySliceId);
      if (!primary || !primaryAnchor) throw new Error('Primary application identity is incomplete');
      return apiPost<EntityArchitectureWorkspace>('/api/entity-architectures', buildWorkspace({
        name: draft.name,
        description: draft.description || null,
        domain: draft.domain || null,
        applications,
        relationships: materializeRelationships(loadedApplications, crossLinks, tablePlans),
        fieldRules,
        tablePlans,
        root: primaryAnchor,
        layout,
        expandedTableIds,
        planMode
      }));
    },
    onSuccess: (created, draft) => {
      if (created.entityId) {
        commitEntitySelectionUrl(entityId, created.entityId);
        setUrlSelection({ resolved: true, present: true, historyBound: false, entityId: created.entityId, error: null });
      }
      setAnchors(draft.anchors);
      queryClient.setQueryData(['entity-architectures', created.entityId], created);
      applyWorkspace(created, draft.anchors);
      mergeDrawer.close();
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', 'summaries'] });
      queryClient.invalidateQueries({ queryKey: keys.businessEntity.all });
      notifications.show({ color: 'green', title: 'Entity application draft created', message: `${draft.name} now links ${applications.length} application${applications.length === 1 ? '' : 's'} and can be reviewed before publishing.` });
    },
    onError: (error) => notifications.show({ color: 'red', title: 'Could not create entity', message: error instanceof Error ? error.message : 'Unexpected error' })
  });

  const saveWorkspace = useMutation({
    mutationFn: async () => {
      if (!entityId) throw new Error('Create the entity application draft first.');
      const root = anchors[0];
      if (!root) throw new Error('Choose a root identity before saving.');
      return apiPut<EntityArchitectureWorkspace>(`/api/entity-architectures/${entityId}`, buildWorkspace({
        name: modelName,
        description: modelDescription || null,
        domain: modelDomain || null,
        applications,
        relationships: materializeRelationships(loadedApplications, crossLinks, tablePlans),
        fieldRules,
        tablePlans,
        root,
        layout,
        expandedTableIds,
        planMode
      }));
    },
    onSuccess: (saved) => {
      queryClient.setQueryData(['entity-architectures', saved.entityId || entityId], saved);
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', saved.entityId || entityId, 'versions'] });
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', 'summaries'] });
      applyWorkspace(saved, anchors);
      notifications.show({ color: 'green', title: 'Architecture draft saved', message: `${saved.name} is persisted on the server.` });
    },
    onError: (error) => notifications.show({ color: 'red', title: 'Could not save architecture', message: error instanceof Error ? error.message : 'Unexpected error' })
  });

  const publishWorkspace = useMutation({
    mutationFn: async (visibility: EntityArchitectureVisibility) => {
      const saved = await saveWorkspace.mutateAsync();
      return apiPost<EntityArchitectureWorkspace>(`/api/entity-architectures/${saved.entityId || entityId}/publish`, { visibility });
    },
    onSuccess: (published, requestedVisibility) => {
      queryClient.setQueryData(['entity-architectures', published.entityId || entityId], published);
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', published.entityId || entityId, 'versions'] });
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', 'summaries'] });
      applyWorkspace(published, anchors);
      const effectiveVisibility = normalizeVisibility(published.visibility || requestedVisibility);
      setPublishVisibility(effectiveVisibility);
      setPublishVisibilityChoice(effectiveVisibility);
      publishAudienceModal.close();
      notifications.show({ color: 'green', title: 'Entity application published', message: `This governed version is read-only and ${audienceSentence(published.visibility || requestedVisibility)} Choose Edit to create the next draft version.` });
    },
    onError: (error) => notifications.show({ color: 'red', title: 'Could not publish architecture', message: error instanceof Error ? error.message : 'Unexpected error' })
  });

  const editWorkspace = useMutation({
    mutationFn: () => {
      if (!entityId) throw new Error('No entity application is selected.');
      return apiPost<EntityArchitectureWorkspace>(`/api/entity-architectures/${entityId}/edit`, {});
    },
    onSuccess: (editable) => {
      queryClient.setQueryData(['entity-architectures', editable.entityId || entityId], editable);
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', editable.entityId || entityId, 'versions'] });
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', 'summaries'] });
      applyWorkspace(editable, anchors);
      notifications.show({ color: 'blue', title: 'Edit draft opened', message: 'Changes will create a new governed version when published.' });
    },
    onError: (error) => notifications.show({ color: 'red', title: 'Could not open edit mode', message: error instanceof Error ? error.message : 'Unexpected error' })
  });

  const repairMemberKeys = useMutation({
    mutationFn: async () => {
      if (!entityId || !keyRepairQuery.data) throw new Error('Review the row-key proposal first.');
      return apiPost<EntityArchitectureWorkspace>(
        `/api/entity-architectures/${entityId}/member-keys/repair`,
        { expectedVersion: keyRepairQuery.data.version }
      );
    },
    onSuccess: (repaired) => {
      queryClient.setQueryData(['entity-architectures', repaired.entityId || entityId], repaired);
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', repaired.entityId || entityId, 'versions'] });
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', 'summaries'] });
      void queryClient.invalidateQueries({ queryKey: ['entity-architectures', repaired.entityId || entityId, 'key-repair'] });
      applyWorkspace(repaired, anchors);
      keyRepairModal.close();
      notifications.show({ color: 'green', title: 'Row keys repaired', message: 'Physical primary keys were published in a new version. Table and relationship identities were preserved.' });
    },
    onError: (error) => notifications.show({ color: 'red', title: 'Row-key repair stopped', message: error instanceof Error ? error.message : 'Review the source metadata and active reservations.' })
  });

  const saveApplication = (slice: ApplicationSlice) => {
    if (readOnly) return;
    setWorkspaceDirty(true);
    const retainedTableIds = new Set(slice.tables.map((table) => architectureTableNodeId(slice.id, table)));
    setLayout((current) => ({
      nodes: Object.fromEntries(Object.entries(current.nodes || {}).filter(([id]) =>
        !id.startsWith(`table:${slice.id}:`) || retainedTableIds.has(id)
      )),
      groups: current.groups || {}
    }));
    setExpandedTableIds((current) => current.filter((id) =>
      !id.startsWith(`table:${slice.id}:`) || retainedTableIds.has(id)
    ));
    setApplications((current) => {
      const found = current.some((item) => item.id === slice.id);
      return found ? current.map((item) => item.id === slice.id ? slice : item) : [...current, slice];
    });
    setAnchors((current) => current.filter((anchor) => anchor.sliceId !== slice.id));
    setCrossLinks((current) => current.filter((link) => {
      if (link.parentSliceId === slice.id && !slice.tables.some((table) => normalize(table) === normalize(link.parentTable))) return false;
      if (link.childSliceId === slice.id && !slice.tables.some((table) => normalize(table) === normalize(link.childTable))) return false;
      return true;
    }));
    setFieldRules((current) => current.filter((rule) =>
      rule.sliceId !== slice.id
      || slice.tables.some((table) => normalize(table) === normalize(rule.table))
    ));
    setTablePlans((current) => current.filter((plan) =>
      plan.sliceId !== slice.id
      || slice.tables.some((table) => normalize(table) === normalize(plan.table))
    ));
    applicationDrawer.close();
  };

  const removeApplication = (sliceId: string) => {
    if (readOnly) return;
    setWorkspaceDirty(true);
    setLayout((current) => ({
      nodes: Object.fromEntries(Object.entries(current.nodes || {}).filter(([id]) => !id.startsWith(`table:${sliceId}:`))),
      groups: Object.fromEntries(Object.entries(current.groups || {}).filter(([id]) => id !== `app:${sliceId}`))
    }));
    setExpandedTableIds((current) => current.filter((id) => !id.startsWith(`table:${sliceId}:`)));
    setApplications((current) => current.filter((item) => item.id !== sliceId));
    setAnchors((current) => current.filter((anchor) => anchor.sliceId !== sliceId));
    setCrossLinks((current) => current.filter((link) => link.parentSliceId !== sliceId && link.childSliceId !== sliceId));
    setFieldRules((current) => current.filter((rule) => rule.sliceId !== sliceId));
    setTablePlans((current) => current.filter((plan) => plan.sliceId !== sliceId));
  };

  const removeTables = (tablesToRemove: Array<{ applicationId: string; table: string }>) => {
    if (readOnly || !tablesToRemove.length) return;
    const removalKeys = new Set(tablesToRemove.map(({ applicationId, table }) => `${applicationId}\u0000${normalize(table)}`));
    const isRemoved = (applicationId: string, table: string) => removalKeys.has(`${applicationId}\u0000${normalize(table)}`);
    const removedNodeIds = new Set(tablesToRemove.map(({ applicationId, table }) => architectureTableNodeId(applicationId, table)));
    const nextApplications = applications.flatMap((application) => {
      const tables = application.tables.filter((table) => !isRemoved(application.id, table));
      return tables.length ? [{ ...application, tables }] : [];
    });
    const retainedApplicationIds = new Set(nextApplications.map((application) => application.id));
    setWorkspaceDirty(true);
    setLayout((current) => ({
      nodes: Object.fromEntries(Object.entries(current.nodes || {}).filter(([id]) => !removedNodeIds.has(id))),
      groups: Object.fromEntries(Object.entries(current.groups || {}).filter(([id]) =>
        !id.startsWith('app:') || retainedApplicationIds.has(id.slice('app:'.length))
      ))
    }));
    setExpandedTableIds((current) => current.filter((id) => !removedNodeIds.has(id)));
    setApplications(nextApplications);
    setAnchors((current) => current.filter((anchor) =>
      !isRemoved(anchor.sliceId, anchor.table)
    ));
    setCrossLinks((current) => current.filter((link) =>
      !isRemoved(link.parentSliceId, link.parentTable)
      && !isRemoved(link.childSliceId, link.childTable)
    ));
    setFieldRules((current) => current.filter((rule) =>
      !isRemoved(rule.sliceId, rule.table)
    ));
    setTablePlans((current) => current.filter((plan) =>
      !isRemoved(plan.sliceId, plan.table)
    ));
    notifications.show({
      color: 'blue',
      title: `${tablesToRemove.length === 1 ? 'Table' : 'Tables'} removed from architecture`,
      message: `${tablesToRemove.map(({ table }) => table).join(', ')} ${tablesToRemove.length === 1 ? 'was' : 'were'} removed from this canvas. The physical database tables were not changed.`
    });
  };

  const openArchitecture = async (selectedEntityId: number) => {
    if (openingEntityId !== null) return;
    if (workspaceDirty) {
      const discard = await confirm({
        title: 'Discard unsaved architecture changes?',
        message: `Open entity application #${selectedEntityId} and discard the unsaved applications, links, rules, plans, or canvas changes in this workspace?`,
        okText: 'Discard and open',
        danger: true
      });
      if (!discard) return;
    }
    setOpeningEntityId(selectedEntityId);
    try {
      const opened = await queryClient.fetchQuery({
        queryKey: ['entity-architectures', selectedEntityId],
        queryFn: () => apiFetch<EntityArchitectureWorkspace>(`/api/entity-architectures/${selectedEntityId}`),
        staleTime: 0
      });
      if (opened.entityId !== selectedEntityId) {
        throw new Error(`The server returned entity application #${opened.entityId || 'unknown'} instead of #${selectedEntityId}.`);
      }
      commitEntitySelectionUrl(entityId, selectedEntityId);
      setUrlSelection({ resolved: true, present: true, historyBound: false, entityId: selectedEntityId, error: null });
      applyWorkspace(opened);
      setEntitySearch('');
      entityPicker.close();
    } catch (error) {
      notifications.show({
        color: 'red',
        title: 'Could not open entity application',
        message: error instanceof Error ? error.message : 'The saved architecture could not be loaded.'
      });
    } finally {
      setOpeningEntityId(null);
    }
  };

  const startNewArchitecture = async () => {
    const localOnlyWorkspace = storedEntityId === null && (
      applications.length > 0
      || crossLinks.length > 0
      || fieldRules.length > 0
      || tablePlans.length > 0
      || anchors.length > 0
      || Boolean(modelName.trim())
      || modelStatus !== 'DRAFT'
    );
    if (workspaceDirty || localOnlyWorkspace) {
      const discard = await confirm({
        title: 'Discard unsaved architecture changes?',
        message: localOnlyWorkspace
          ? 'This architecture exists only in this browser. Start a new entity application and discard its applications, links, rules, plans, and canvas layout?'
          : 'Start a new entity application and discard the unsaved applications, links, rules, plans, or canvas changes in this browser? Saved entity applications and published versions will not be changed.',
        okText: 'Discard and start new',
        danger: true
      });
      if (!discard) return;
    }

    commitEntitySelectionUrl(entityId, null);
    pendingHydrationRef.current = null;
    clearWorkspace();
    setUrlSelection({ resolved: true, present: false, historyBound: true, entityId: null, error: null });
    setEditing(null);
    setFocusedFieldTable(null);
    setFocusedPlanTable(null);
    setEntitySearch('');
    setOpeningEntityId(null);
    entityPicker.close();
    notifications.show({
      color: 'blue',
      title: 'New entity application workspace',
      message: 'Add the first source application. Existing saved entity applications were not changed.'
    });
  };

  return (
    <main className="entity-architecture-page">
      {confirmElement}
      <header className="entity-architecture-header">
        <div className="entity-architecture-heading-row">
        <div className="entity-architecture-heading-copy">
          <Text className="entity-architecture-eyebrow">DATA FOUNDATION</Text>
          <h1>Entity Architecture</h1>
        </div>
        <Group gap="sm" className="entity-architecture-navigation">
          <Button component={Link} href="/flow-studio" variant="default" size="sm" leftSection={<IconRoute size={16} />}>
            API Flow Studio
          </Button>
          <Button
            size="sm"
            variant="default"
            leftSection={<IconPlus size={16} />}
            onClick={() => void startNewArchitecture()}
          >
            New entity application
          </Button>
          <Button
            variant="default"
            size="sm"
            leftSection={<IconFolderOpen size={16} />}
            onClick={() => {
              setEntitySearch('');
              void architectureListQuery.refetch();
              entityPicker.open();
            }}
          >
            Open entity application
          </Button>
        </Group>
        </div>
        <div className="entity-architecture-document-bar">
        <Group gap="xs" className="entity-architecture-document-context">
          {workspaceReady && applications.length ? <Badge color={readOnly ? 'green' : 'blue'} variant="light" leftSection={readOnly ? <IconLock size={12} /> : undefined}>{readOnly ? `${modelName || 'Entity application'} / published` : entityId ? `${modelName || 'Entity application'} / draft` : 'Unsaved architecture'}</Badge> : null}
          {workspaceReady && workspaceDirty ? <Text size="xs" c="orange" role="status">Unsaved changes</Text> : null}
          {workspaceReady && entityId ? <Badge variant="outline" color="gray">Audience: {audienceLabel(publishVisibility)}</Badge> : null}
          {entity?.id ? (
            <>
              <Button component={Link} href="/business-entities" variant="subtle" size="sm">
                Open {entity.name || 'business entity'}
              </Button>
              <Button variant="subtle" size="sm" leftSection={<IconHistory size={15} />} onClick={versionsModal.open}>
                Versions{workspaceQuery.data?.currentVersionNo ? ` · v${workspaceQuery.data.currentVersionNo}` : ''}
              </Button>
            </>
          ) : null}
        </Group>
        <Group gap="xs" className="entity-architecture-edit-actions">
          {workspaceReady && !readOnly ? <Button
            variant="default"
            leftSection={<IconPlus size={17} />}
            onClick={() => {
              setEditing(null);
              applicationDrawer.open();
            }}
          >
            Add source application
          </Button> : null}
          {!readOnly ? <Button
            variant="default"
            leftSection={<IconLink size={17} />}
            disabled={!workspaceReady || readOnly || totalTables < 2}
            onClick={crossLinkDrawer.open}
          >
            Manage links{crossLinks.length ? ` (${crossLinks.length})` : ''}
          </Button> : null}
          <Button
            variant="default"
            leftSection={<IconShieldSearch size={17} />}
            disabled={!workspaceReady || !totalTables}
            onClick={() => {
              setFocusedFieldTable(null);
              fieldWorkspace.open();
            }}
          >
            Field intelligence
          </Button>
          <Tooltip label={!entityId ? 'Create a saved architecture first' : readOnly ? 'Choose Edit first' : workspaceDirty ? 'Save draft before AI analysis' : 'Inspect data and propose one mode of rules'}><span><Button variant="light" disabled={!workspaceReady || !entityId || readOnly || workspaceDirty || !workspaceQuery.data} onClick={() => setAiDesignOpened(true)}>AI design</Button></span></Tooltip>
          {workspaceReady && !entityId && !readOnly ? <Button
            leftSection={<IconGitMerge size={17} />}
            disabled={readOnly || applications.length < 1}
            onClick={mergeDrawer.open}
          >
            Create entity application
          </Button> : null}
          {workspaceReady && entityId && !readOnly ? <Button variant="default" loading={saveWorkspace.isPending} onClick={() => saveWorkspace.mutate()}>Save draft</Button> : null}
          {workspaceReady && readOnly ? (
            <Button
              leftSection={<IconEdit size={17} />}
              loading={Boolean(entityId && editWorkspace.isPending)}
              onClick={() => {
                if (entityId) {
                  editWorkspace.mutate();
                  return;
                }
                setModelStatus('DRAFT');
                setWorkspaceDirty(true);
                notifications.show({
                  color: 'blue',
                  title: 'Legacy architecture unlocked',
                  message: 'This canvas was published before versioned Entity Architecture storage was introduced. It is now editable as a local draft; its earlier publication did not retain a versioned architecture ID.'
                });
              }}
            >
              Edit entity application
            </Button>
          ) : workspaceReady && entityId ? (
            <Button color="teal" leftSection={<IconLock size={16} />} loading={publishWorkspace.isPending} disabled={!totalTables || !anchors.length} onClick={() => {
              setPublishVisibilityChoice(publishVisibility);
              publishAudienceModal.open();
            }}>
              Publish and lock
            </Button>
          ) : null}
          {entity?.id ? <Button leftSection={<IconRoute size={17} />} onClick={operationWorkspace.open}>Plan &amp; provision</Button> : null}
        </Group>
        </div>
      </header>

      {urlSelection.error ? (
        <section className="entity-architecture-load-state" role="alert">
          <Text fw={750}>That entity application link is invalid</Text>
          <Text c="dimmed" size="sm">{urlSelection.error}</Text>
          <Button variant="default" size="sm" leftSection={<IconFolderOpen size={15} />} onClick={entityPicker.open}>Browse entity applications</Button>
        </section>
      ) : workspaceLoading ? (
        <section className="entity-architecture-load-state" aria-live="polite" aria-label="Loading entity application">
          <Loader size="sm" />
          <Text fw={750}>Loading entity application...</Text>
          <Text c="dimmed" size="sm">Fetching the saved architecture and canvas layout from the server.</Text>
        </section>
      ) : workspaceQuery.isError && !workspaceReady ? (
        <section className="entity-architecture-load-state" role="alert">
          <Text fw={750}>Could not open this entity application</Text>
          <Text c="dimmed" size="sm">{workspaceQuery.error instanceof Error ? workspaceQuery.error.message : 'The saved architecture could not be loaded.'}</Text>
          <Group gap="sm">
            <Button size="sm" leftSection={<IconRefresh size={15} />} onClick={() => void workspaceQuery.refetch()}>Try again</Button>
            <Button variant="default" size="sm" leftSection={<IconFolderOpen size={15} />} onClick={entityPicker.open}>Choose another</Button>
            {workspaceDirty && storedEntityId !== entityId ? <Button variant="light" size="sm" onClick={restoreDirtyWorkspaceSelection}>Return to unsaved draft</Button> : null}
          </Group>
        </section>
      ) : (
        <>
          {applications.length ? (
            <section className="entity-architecture-app-strip" aria-label="Applications on canvas">
              {applications.map((application) => (
            <div className="entity-architecture-app-item" key={application.id}>
              <div>
                <Group gap="xs" wrap="nowrap">
                  <Text fw={700} size="sm">{application.label}</Text>
                  <Badge variant="light" size="xs">{application.tables.length} tables</Badge>
                </Group>
                <Text c="dimmed" size="xs">{application.dataSourceName} · {application.schema}</Text>
              </div>
              <Group gap={2} wrap="nowrap">
                <Tooltip label="Show application on canvas">
                  <ActionIcon variant="subtle" aria-label={`Locate ${application.label} on canvas`} onClick={() => setCanvasFocusRequest((current) => ({ applicationId: application.id, sequence: (current?.sequence || 0) + 1 }))}>
                    <IconFocusCentered size={16} />
                  </ActionIcon>
                </Tooltip>
                {!readOnly ? <Tooltip label="Add or remove tables">
                  <ActionIcon
                    variant="subtle"
                    aria-label={`Add tables to ${application.label}`}
                    onClick={() => {
                      setEditing(application);
                      applicationDrawer.open();
                    }}
                  >
                    <IconTablePlus size={16} />
                  </ActionIcon>
                </Tooltip> : null}
                {!readOnly ? <Tooltip label="Remove from canvas">
                  <ActionIcon color="red" variant="subtle" aria-label={`Remove ${application.label}`} onClick={() => removeApplication(application.id)}>
                    <IconTrash size={16} />
                  </ActionIcon>
                </Tooltip> : null}
              </Group>
            </div>
              ))}
            </section>
          ) : null}

          <ArchitectureCanvas
            applications={loadedApplications}
            focusRequest={canvasFocusRequest}
            anchors={anchors}
            crossLinks={crossLinks}
            entityName={entity?.name}
            fieldRules={fieldRules}
            tablePlans={tablePlans}
            readOnly={readOnly}
            onCrossLinksChange={(links) => {
              if (!readOnly) setWorkspaceDirty(true);
              setCrossLinks(links);
            }}
            onRemoveTables={removeTables}
            onOpenFields={(sliceId, table) => {
              setFocusedFieldTable({ sliceId, table });
              fieldWorkspace.open();
            }}
            onOpenPlan={(sliceId, table) => {
              setFocusedPlanTable({ sliceId, table });
              tablePlanWorkspace.open();
            }}
            onTablePlansChange={(plans) => {
              if (!readOnly) setWorkspaceDirty(true);
              setTablePlans(plans);
            }}
            layout={layout}
            expandedTableIds={expandedTableIds}
            onLayoutChange={(nextLayout) => {
              if (!readOnly) setWorkspaceDirty(true);
              setLayout(nextLayout);
            }}
            onExpandedTableIdsChange={(ids) => {
              if (!readOnly) setWorkspaceDirty(true);
              setExpandedTableIds(ids);
            }}
          />
        </>
      )}

      <ApplicationDrawer
        opened={applicationOpened}
        editing={editing}
        existing={applications}
        onClose={applicationDrawer.close}
        onSave={saveApplication}
      />
      <CrossLinkDrawer
        opened={crossLinkOpened}
        applications={loadedApplications}
        links={crossLinks}
        onClose={crossLinkDrawer.close}
        onChange={(links) => {
          if (!readOnly) setWorkspaceDirty(true);
          setCrossLinks(links);
        }}
      />
      <MergeDrawer
        opened={mergeOpened}
        applications={loadedApplications}
        initialAnchors={anchors}
        saving={createEntity.isPending}
        onClose={mergeDrawer.close}
        onSave={(draft) => createEntity.mutate(draft)}
      />
      {aiDesignOpened && workspaceQuery.data ? <EntityAiDesign workspace={workspaceQuery.data} onClose={() => setAiDesignOpened(false)} onApply={(mode, rules, plans) => {
        setFieldRules(current => [...current, ...rules]);
        setTablePlans(current => [...current.filter(old => !plans.some(plan => plan.sliceId === old.sliceId && normalize(plan.table) === normalize(old.table))), ...plans]);
        setPlanMode(mode === 'SUBSET' ? 'PASSTHROUGH' : mode);
        setWorkspaceDirty(true);
        notifications.show({ color: 'green', title: 'AI design applied to draft', message: `${rules.length} field rules and ${plans.length} table filters added. Review and Save draft; nothing has been executed.` });
      }} /> : null}
      <FieldIntelligenceWorkspace
        opened={fieldWorkspaceOpened}
        applications={loadedApplications}
        crossLinks={crossLinks}
        rules={fieldRules}
        initialSelection={focusedFieldTable}
        readOnly={readOnly}
        onClose={fieldWorkspace.close}
        onSave={(rules) => {
          setWorkspaceDirty(true);
          setFieldRules(rules);
        }}
      />
      <TablePlanningWorkspace
        opened={tablePlanOpened}
        application={loadedApplications.find((application) => application.id === focusedPlanTable?.sliceId) || null}
        table={focusedPlanTable?.table || null}
        plan={focusedPlanTable
          ? tablePlans.find((plan) => plan.sliceId === focusedPlanTable.sliceId && normalize(plan.table) === normalize(focusedPlanTable.table))
            || emptyPlan(focusedPlanTable.sliceId, focusedPlanTable.table)
          : null}
        readOnly={readOnly}
        onClose={tablePlanWorkspace.close}
        onSave={(plan) => {
          setWorkspaceDirty(true);
          setTablePlans((current) => [
            ...current.filter((candidate) => candidate.sliceId !== plan.sliceId || normalize(candidate.table) !== normalize(plan.table)),
            plan
          ]);
        }}
      />
      <EntityOperationWorkspace
        opened={operationOpened}
        entity={entity}
        applications={applications}
        relationships={crossLinks}
        fieldRules={fieldRules}
        onClose={operationWorkspace.close}
      />
      <Modal
        opened={entityPickerOpened}
        onClose={entityPicker.close}
        title="Open entity application"
        size="xl"
        centered
      >
        <Stack gap="md">
          <Group justify="space-between" align="center" wrap="wrap">
            <Text size="sm" c="dimmed">
              Choose a saved entity application to load its applications, tables, links, rules, and canvas layout.
            </Text>
            <Button size="xs" leftSection={<IconPlus size={14} />} onClick={() => void startNewArchitecture()}>
              New entity application
            </Button>
          </Group>
          <TextInput
            aria-label="Search entity applications"
            placeholder="Search by name, domain, status, or id"
            leftSection={<IconSearch size={15} />}
            value={entitySearch}
            onChange={(event) => setEntitySearch(event.currentTarget.value)}
            autoFocus
          />
          {architectureListQuery.isPending ? (
            <div className="entity-architecture-picker-state" aria-live="polite">
              <Loader size="sm" />
              <Text size="sm" c="dimmed">Loading entity applications...</Text>
            </div>
          ) : architectureListQuery.isError ? (
            <Alert
              color="red"
              title="Could not load entity applications"
            >
              <Stack gap="sm">
                <Text size="sm">{architectureListQuery.error instanceof Error ? architectureListQuery.error.message : 'The server did not return the entity application catalog.'}</Text>
                <Button variant="light" size="xs" leftSection={<IconRefresh size={14} />} onClick={() => void architectureListQuery.refetch()}>
                  Try again
                </Button>
              </Stack>
            </Alert>
          ) : filteredArchitectures.length ? (
            <ScrollArea h={420} type="auto" offsetScrollbars>
              <Stack gap="xs" pr="xs">
                {filteredArchitectures.map((architecture) => {
                  const selected = architecture.entityId === entityId;
                  const status = String(architecture.status || 'DRAFT').toUpperCase();
                  return (
                    <UnstyledButton
                      key={architecture.entityId}
                      type="button"
                      aria-label={`Open ${architecture.name}`}
                      aria-busy={openingEntityId === architecture.entityId}
                      disabled={openingEntityId !== null}
                      className={`entity-architecture-picker-row${selected ? ' is-selected' : ''}`}
                      onClick={() => void openArchitecture(architecture.entityId)}
                    >
                      <div className="entity-architecture-picker-copy">
                        <Group gap="xs" wrap="wrap">
                          <Text fw={750}>{architecture.name}</Text>
                          <Badge variant="light" color="violet" size="sm">Architecture canvas</Badge>
                          {selected ? <Badge variant="outline" color="blue" size="sm">Open now</Badge> : null}
                        </Group>
                        <Text size="xs" c="dimmed">
                          {architecture.domain || 'No domain'} · Entity #{architecture.entityId}
                          {architecture.updatedAt ? ` · Updated ${formatArchitectureDate(architecture.updatedAt)}` : ''}
                        </Text>
                      </div>
                      <Group gap="xs" justify="flex-end" wrap="wrap" className="entity-architecture-picker-facts">
                        {openingEntityId === architecture.entityId ? <Loader size="xs" /> : null}
                        <Badge color={status === 'PUBLISHED' ? 'green' : 'blue'} variant="light">{status}</Badge>
                        <Badge color="gray" variant="outline">{audienceLabel(architecture.visibility)}</Badge>
                        <Badge variant="outline">Current v{architecture.currentVersionNo || 1}</Badge>
                        {architecture.publishedVersionNo && architecture.publishedVersionNo !== architecture.currentVersionNo
                          ? <Badge color="green" variant="outline">Published v{architecture.publishedVersionNo}</Badge>
                          : null}
                        <Text size="xs" c="dimmed">
                          {architecture.applicationCount ?? 0} app{architecture.applicationCount === 1 ? '' : 's'} · {architecture.tableCount ?? 0} table{architecture.tableCount === 1 ? '' : 's'}
                        </Text>
                      </Group>
                    </UnstyledButton>
                  );
                })}
              </Stack>
            </ScrollArea>
          ) : (
            <div className="entity-architecture-picker-state">
              <IconFolderOpen size={24} />
              <Text fw={700}>{architectureListQuery.data?.length ? 'No entity applications match your search' : 'No saved entity applications yet'}</Text>
              <Text size="sm" c="dimmed">
                {architectureListQuery.data?.length
                  ? 'Try a different name, domain, status, or entity id.'
                  : 'Create and save an entity architecture, then it will appear here.'}
              </Text>
            </div>
          )}
        </Stack>
      </Modal>
      <Modal
        opened={publishAudienceOpened}
        onClose={publishWorkspace.isPending ? () => undefined : publishAudienceModal.close}
        title="Publish entity application"
        size="lg"
        centered
        closeOnClickOutside={!publishWorkspace.isPending}
        closeOnEscape={!publishWorkspace.isPending}
      >
        <Stack gap="md">
          <Alert color="blue" title="Choose who can discover this published architecture">
            This coarse audience is enforced by the server and recorded with the publication. Only the owner or an administrator can change it on a later draft.
          </Alert>
          <Stack gap="xs" role="radiogroup" aria-label="Published architecture audience">
            {PUBLISH_AUDIENCES.map((option) => {
              const AudienceIcon = option.icon;
              const selected = publishVisibilityChoice === option.value;
              return <UnstyledButton
                key={option.value}
                type="button"
                role="radio"
                aria-checked={selected}
                aria-label={`${option.label}: ${option.description}`}
                className={`entity-architecture-audience-choice${selected ? ' is-selected' : ''}`}
                onClick={() => setPublishVisibilityChoice(option.value)}
              >
                <AudienceIcon size={20} />
                <div><Text fw={800}>{option.label}</Text><Text size="sm" c="dimmed">{option.description}</Text></div>
                {selected ? <Badge color="blue" variant="light">Selected</Badge> : null}
              </UnstyledButton>;
            })}
          </Stack>
          <Alert color="gray" title="Named ACLs are not part of this publication">
            This MVP supports owner, owner-group, or route-authorized shared access. Named users and individually selected groups require a future ACL workflow.
          </Alert>
          <Group justify="flex-end">
            <Button variant="default" disabled={publishWorkspace.isPending} onClick={publishAudienceModal.close}>Cancel</Button>
            <Button color="teal" leftSection={<IconLock size={16} />} loading={publishWorkspace.isPending} onClick={() => publishWorkspace.mutate(publishVisibilityChoice)}>Publish and lock</Button>
          </Group>
        </Stack>
      </Modal>
      <Modal opened={versionsOpened} onClose={versionsModal.close} title="Entity architecture versions" size="lg" centered>
        {can('datascope.manage') && workspaceQuery.data?.status === 'PUBLISHED' ? <Group justify="flex-end" mb="sm">
          <Button variant="light" size="sm" onClick={() => { versionsModal.close(); keyRepairModal.open(); }}>
            Review physical row keys
          </Button>
        </Group> : null}
        {versionsQuery.isPending ? <Text size="sm" c="dimmed">Loading retained versions...</Text> : versionsQuery.isError ? <Alert color="red">Could not load architecture version history.</Alert> : (
          <Stack gap="xs">
            {(versionsQuery.data || []).map((version) => <div className="entity-architecture-version-row" key={version.versionNo}>
              <div><Group gap="xs"><Text fw={750}>Version {version.versionNo}</Text><Badge color={version.status === 'PUBLISHED' ? 'green' : 'blue'} variant="light">{version.status}</Badge><Badge variant="outline">{version.planMode}</Badge></Group><Text size="xs" c="dimmed">{version.changeReason || 'Governed architecture change'} · {version.createdBy || 'system'}</Text></div>
              <Text size="xs" c="dimmed">{version.createdAt ? new Date(version.createdAt).toLocaleString() : 'Timestamp unavailable'}</Text>
            </div>)}
            {!versionsQuery.data?.length ? <Text size="sm" c="dimmed">No retained versions are available.</Text> : null}
          </Stack>
        )}
      </Modal>
      <Modal opened={keyRepairOpened} onClose={repairMemberKeys.isPending ? () => undefined : keyRepairModal.close}
        title="Review physical row keys" size="xl" centered>
        {keyRepairQuery.isPending ? <Group><Loader size="sm" /><Text size="sm">Inspecting selected source tables...</Text></Group>
          : keyRepairQuery.isError ? <Alert color="red" title="Could not inspect row keys">{keyRepairQuery.error instanceof Error ? keyRepairQuery.error.message : 'Source metadata is unavailable.'}</Alert>
          : keyRepairQuery.data ? <Stack gap="sm">
            <Text size="sm" c="dimmed">Relationship columns connect tables; physical primary keys identify individual rows. This repair preserves member IDs and publishes a new architecture version. Active reservations block the change.</Text>
            <ScrollArea h={350} type="auto" offsetScrollbars>
              <Stack gap="xs">
                {keyRepairQuery.data.members.map((member) => <Group key={member.memberId} justify="space-between" wrap="nowrap" p="xs" style={{ border: '1px solid var(--mantine-color-default-border)', borderRadius: 8 }}>
                  <div><Text fw={700} size="sm">{member.applicationId} / {member.table}</Text><Text size="xs" c="dimmed">{member.schema} · Member #{member.memberId}</Text></div>
                  <div><Text size="xs">Saved: {member.currentKey || 'None'}</Text><Text size="xs" fw={700}>Physical PK: {member.physicalPrimaryKey || 'Not visible'}</Text></div>
                  <Badge color={member.physicalPrimaryKey ? member.changed ? 'orange' : 'green' : 'red'} variant="light">{member.physicalPrimaryKey ? member.changed ? 'Update' : 'Already correct' : 'Blocked'}</Badge>
                </Group>)}
              </Stack>
            </ScrollArea>
            {!keyRepairQuery.data.ready ? <Alert color="red">Every selected table needs a visible physical primary key before row identities can be repaired.</Alert> : null}
            <Group justify="flex-end"><Button variant="default" onClick={keyRepairModal.close}>Cancel</Button>
              <Button color="teal" disabled={!keyRepairQuery.data.ready || !keyRepairQuery.data.members.some((member) => member.changed)}
                loading={repairMemberKeys.isPending} onClick={() => repairMemberKeys.mutate()}>Publish repaired row keys</Button>
            </Group>
          </Stack> : null}
      </Modal>
    </main>
  );
}

function historyStateRecord(state: unknown): Record<string, unknown> {
  return state && typeof state === 'object' ? state as Record<string, unknown> : {};
}

function readHistorySelection(state: unknown): { found: boolean; entityId: number | null } {
  const record = historyStateRecord(state);
  if (!Object.prototype.hasOwnProperty.call(record, HISTORY_SELECTION_KEY)) return { found: false, entityId: null };
  const value = record[HISTORY_SELECTION_KEY];
  if (value === null) return { found: true, entityId: null };
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0
    ? { found: true, entityId: value }
    : { found: false, entityId: null };
}

function selectionUrl(entityId: number | null) {
  const url = new URL(window.location.href);
  if (entityId === null) url.searchParams.delete('entityId');
  else url.searchParams.set('entityId', String(entityId));
  return `${url.pathname}${url.search}${url.hash}`;
}

function replaceEntitySelectionUrl(entityId: number | null) {
  window.history.replaceState(
    { ...historyStateRecord(window.history.state), [HISTORY_SELECTION_KEY]: entityId },
    '',
    selectionUrl(entityId)
  );
}

function commitEntitySelectionUrl(currentEntityId: number | null, nextEntityId: number | null) {
  if (currentEntityId === nextEntityId) {
    replaceEntitySelectionUrl(nextEntityId);
    return;
  }
  window.history.replaceState(
    { ...historyStateRecord(window.history.state), [HISTORY_SELECTION_KEY]: currentEntityId },
    '',
    `${window.location.pathname}${window.location.search}${window.location.hash}`
  );
  window.history.pushState(
    { ...historyStateRecord(window.history.state), [HISTORY_SELECTION_KEY]: nextEntityId },
    '',
    selectionUrl(nextEntityId)
  );
}

type WorkspaceBuildInput = {
  name: string;
  description?: string | null;
  domain?: string | null;
  applications: ApplicationSlice[];
  relationships: CrossDatabaseLink[];
  fieldRules: ArchitectureFieldRule[];
  tablePlans: EntityTablePlan[];
  root: IdentityAnchor;
  layout: ArchitectureLayout;
  expandedTableIds: string[];
  planMode: EntityArchitectureWorkspace['planMode'];
};

function buildWorkspace(input: WorkspaceBuildInput): EntityArchitectureWorkspace {
  return {
    name: input.name.trim(),
    description: input.description || null,
    domain: input.domain || null,
    root: input.root,
    applications: input.applications,
    relationships: input.relationships.map(normalizeRelationship),
    fieldRules: input.fieldRules.map((rule) => ({
      ...rule,
      executionAction: rule.executionAction || inferExecutionAction(rule)
    })),
    tablePlans: input.tablePlans.map((plan) => ({
      ...plan,
      strategy: plan.strategy || 'INHERIT',
      traverseParents: plan.strategy === 'INDEPENDENT' ? false : plan.traverseParents,
      traverseChildren: plan.strategy === 'INDEPENDENT' ? false : plan.traverseChildren
    })),
    layout: input.layout || { nodes: {}, groups: {} },
    expandedTableIds: input.expandedTableIds,
    planMode: resolvePlanMode(input.fieldRules, input.planMode),
    changeReason: 'Saved from Entity Architecture workspace'
  };
}

function normalizeRelationship(link: CrossDatabaseLink): CrossDatabaseLink {
  return {
    ...link,
    source: link.source || 'TOOL_DEFINED',
    preference: link.preference || 'AUTO',
    q1: link.q1 ?? true,
    q2: link.q2 ?? true,
    enabled: link.enabled ?? link.preference !== 'NONE'
  };
}

function inferExecutionAction(rule: ArchitectureFieldRule): NonNullable<ArchitectureFieldRule['executionAction']> {
  if (rule.maskFunction) return 'MASK';
  if (rule.generator) return 'GENERATE';
  return 'PASSTHROUGH';
}

function resolvePlanMode(rules: ArchitectureFieldRule[], fallback: EntityArchitectureWorkspace['planMode']) {
  const actions = new Set(rules.map((rule) => rule.executionAction || inferExecutionAction(rule)));
  const hasMask = actions.has('MASK') || actions.has('LOOKUP');
  const hasGeneration = actions.has('GENERATE');
  const hasPass = actions.has('PASSTHROUGH') || actions.has('SUPPRESS');
  if (fallback === 'MASK' && hasMask && !hasGeneration) return 'MASK';
  if (fallback === 'GENERATE' && hasGeneration && !hasMask) return 'GENERATE';
  if (Number(hasMask) + Number(hasGeneration) + Number(hasPass) > 1) return 'MIXED';
  if (hasMask) return 'MASK';
  if (hasGeneration) return 'GENERATE';
  if (hasPass) return 'PASSTHROUGH';
  return fallback;
}

function normalizeModelStatus(status?: string | null): ArchitectureModelStatus {
  const normalized = String(status || 'DRAFT').toUpperCase();
  if (normalized === 'PUBLISHED' || normalized === 'ACTIVE' || normalized === 'CREATED' || normalized === 'EDITING') return normalized;
  return 'DRAFT';
}

function normalizeVisibility(value?: string | null): EntityArchitectureVisibility {
  const normalized = String(value || 'GROUP').trim().toUpperCase();
  return normalized === 'PRIVATE' || normalized === 'SHARED' ? normalized : 'GROUP';
}

function audienceLabel(value?: string | null) {
  const normalized = normalizeVisibility(value);
  if (normalized === 'PRIVATE') return 'Private';
  if (normalized === 'SHARED') return 'Shared';
  return 'Owner group';
}

function audienceSentence(value?: string | null) {
  const normalized = normalizeVisibility(value);
  if (normalized === 'PRIVATE') return 'visible only to its owner and administrators.';
  if (normalized === 'SHARED') return 'visible to authenticated users who have route permission.';
  return 'visible to its owner group.';
}

function materializeRelationships(
  applications: LoadedApplication[],
  relationships: CrossDatabaseLink[],
  plans: EntityTablePlan[]
) {
  const next = [...relationships];
  applications.forEach((application) => {
    const selected = new Map(application.tables.map((table) => [normalize(table), table]));
    (application.graph?.edges || []).forEach((edge, index) => {
      const parent = selected.get(normalize(edge.from));
      const child = selected.get(normalize(edge.to));
      if (!parent || !child || normalize(parent) === normalize(child)) return;
      const existing = next.find((link) => link.source === 'DB_CATALOG'
        && link.parentSliceId === application.id
        && link.childSliceId === application.id
        && normalize(link.parentTable) === normalize(parent)
        && normalize(link.childTable) === normalize(child)
        && normalize(link.parentColumn) === normalize(edge.pkColumn)
        && normalize(link.childColumn) === normalize(edge.fkColumn));
      if (existing) return;
      const parentPlan = plans.find((plan) => plan.sliceId === application.id && normalize(plan.table) === normalize(parent));
      const childPlan = plans.find((plan) => plan.sliceId === application.id && normalize(plan.table) === normalize(child));
      next.push({
        id: `catalog:${application.id}:${edge.id || index}`,
        parentSliceId: application.id,
        parentTable: parent,
        parentColumn: edge.pkColumn || '',
        childSliceId: application.id,
        childTable: child,
        childColumn: edge.fkColumn || '',
        kind: 'PARENT_CHILD',
        source: 'DB_CATALOG',
        preference: 'AUTO',
        q1: childPlan?.strategy === 'INDEPENDENT' ? false : childPlan?.traverseParents ?? true,
        q2: parentPlan?.strategy === 'INDEPENDENT' ? false : parentPlan?.traverseChildren ?? true,
        enabled: true
      });
    });
  });
  return next.map(normalizeRelationship);
}

function normalize(value?: string | null) {
  return String(value || '').trim().toLowerCase();
}

function architectureTableNodeId(sliceId: string, table: string) {
  return `table:${sliceId}:${normalize(table)}`;
}

function formatArchitectureDate(value: string) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
}
