'use client';

import { useEffect, useState } from 'react';
import { Alert, Badge, Button, Card, Drawer, Group, Menu, Modal, Select, Stack, Text, Textarea, Title } from '@mantine/core';
import { IconDatabase, IconFolderOpen, IconPlus, IconDots } from '@tabler/icons-react';
import { notifications } from '@mantine/notifications';
import { useQueryClient } from '@tanstack/react-query';

import { NameInput } from '@/components/name-input';
import { useConfirm } from '@/components/confirm';
import { scopeChecks } from '../readiness';
import styles from '../datascope-workspace.module.css';
import { apiFetch, apiPut } from '@/lib/api';
import { keys } from '@/lib/keys';
import { usePermissions } from '@/lib/use-permissions';
import type {
  ColumnOverride,
  DataScopeMainframeAsset,
  DataSetDefinition,
  DataSource,
  DriftReport,
  MaskingPolicy,
  PiiCoverage,
  SavedDataScopeJob,
  TableProfile
} from '@/lib/types';
import {
  DATASCOPE_BLUEPRINT_NAME_MAX_LENGTH,
  DATASCOPE_BLUEPRINT_NAME_MIN_LENGTH,
  isProfileIncluded,
  numberOrNull,
  sourceName
} from '../utils';
import { GuardrailsPanel } from './guardrails-panel';
import { RelationshipsPanel } from './relationships-panel';
import { RunPanel } from './run-panel';
import { TableMapWorkspace } from './table-map-workspace';
import { MainframeAssetsPanel } from './mainframe-assets-panel';
import { VersionsPanel } from './versions-panel';

type BlueprintWorkspaceView = 'profiles' | 'destination' | 'mainframe' | 'relationships' | 'guardrails' | 'provision' | 'history' | 'saved';

export function SelectedBlueprintWorkspace({
  blueprint,
  dataSources,
  policies,
  profiles,
  mainframeAssets,
  overrides,
  piiCoverage,
  drift,
  savedJobs,
  isProfilesLoading,
  isMainframeAssetsLoading,
  isGuardrailsLoading,
  guardrailsFailed = false,
  onOpenLibrary,
  onOpenCreate,
  onDeleted,
  onDraftDirtyChange
}: {
  blueprint: DataSetDefinition | null;
  dataSources: DataSource[];
  policies: MaskingPolicy[];
  profiles: TableProfile[];
  mainframeAssets: DataScopeMainframeAsset[];
  overrides: ColumnOverride[];
  piiCoverage?: PiiCoverage;
  drift?: DriftReport;
  savedJobs: SavedDataScopeJob[];
  isProfilesLoading: boolean;
  isMainframeAssetsLoading: boolean;
  isGuardrailsLoading: boolean;
  guardrailsFailed?: boolean;
  onOpenLibrary?: () => void;
  onOpenCreate?: () => void;
  onDeleted?: () => void;
  onDraftDirtyChange?: (dirty: boolean) => void;
}) {
  const queryClient = useQueryClient();
  const { confirm, confirmElement } = useConfirm();
  const { can } = usePermissions();
  const canManage = can('datascope.manage');
  const [editOpened, setEditOpened] = useState(false);
  const [editName, setEditName] = useState('');
  const [editDescription, setEditDescription] = useState('');
  const [editPolicyId, setEditPolicyId] = useState('');
  const [workspaceView, setWorkspaceView] = useState<BlueprintWorkspaceView>(blueprint?.scopeKind === 'MAINFRAME' ? 'mainframe' : 'profiles');
  const [visited, setVisited] = useState<BlueprintWorkspaceView[]>([]);
  const navigate = (view: BlueprintWorkspaceView) => { setWorkspaceView(view); setVisited((current) => current.includes(view) ? current : [...current, view]); };
  const [versionsOpened, setVersionsOpened] = useState(false);
  const [mapDirty, setMapDirty] = useState(false);
  const [relationshipsDirty, setRelationshipsDirty] = useState(false);
  const [runDirty, setRunDirty] = useState(false);
  const draftDirty = mapDirty || relationshipsDirty || runDirty;
  useEffect(() => { onDraftDirtyChange?.(draftDirty); }, [draftDirty, onDraftDirtyChange]);
  const [savingEdit, setSavingEdit] = useState(false);
  const [deleting, setDeleting] = useState(false);

  if (!blueprint) {
    return (
      <section className="datascope-empty-workspace">
        <span className="datascope-empty-icon"><IconDatabase size={24} /></span>
        <div>
          <Text fw={850}>Choose a blueprint to begin</Text>
          <Text c="dimmed" size="sm">Open an existing definition or create one without filling the page with setup forms.</Text>
        </div>
        <Group gap="xs">
          <Button variant="light" leftSection={<IconFolderOpen size={16} />} onClick={onOpenLibrary}>Open blueprints</Button>
          {canManage ? <Button leftSection={<IconPlus size={16} />} onClick={onOpenCreate}>New blueprint</Button> : null}
        </Group>
      </section>
    );
  }

  const includedProfiles = profiles.filter(isProfileIncluded);
  const includedCount = includedProfiles.length;
  const scopeKind = String(blueprint.scopeKind || 'RELATIONAL').toUpperCase();
  const hasRelationalScope = scopeKind !== 'MAINFRAME';
  const hasMainframeScope = scopeKind !== 'RELATIONAL';
  const relationalReady = hasRelationalScope
    && Boolean(blueprint.dataSourceId)
    && includedCount > 0
    && Boolean(blueprint.driverTable);
  const checks = scopeChecks(piiCoverage, drift, isGuardrailsLoading, guardrailsFailed);
  const target = blueprint.targetDataSourceId ? sourceName(blueprint.targetDataSourceId, dataSources) : 'Not configured';
  const editNameLength = editName.trim().length;
  const editNameError = editNameLength > 0 && editNameLength < DATASCOPE_BLUEPRINT_NAME_MIN_LENGTH
    ? `Use at least ${DATASCOPE_BLUEPRINT_NAME_MIN_LENGTH} characters.`
    : editNameLength > DATASCOPE_BLUEPRINT_NAME_MAX_LENGTH
      ? `Use no more than ${DATASCOPE_BLUEPRINT_NAME_MAX_LENGTH} characters.`
      : null;

  const openEdit = () => {
    if (!canManage) return;
    setEditName(blueprint.name);
    setEditDescription(blueprint.description || '');
    setEditPolicyId(blueprint.policyId ? String(blueprint.policyId) : '');
    setEditOpened(true);
  };

  const saveEdit = async () => {
    if (!canManage || savingEdit || editNameError || editNameLength < DATASCOPE_BLUEPRINT_NAME_MIN_LENGTH) return;
    setSavingEdit(true);
    try {
      await apiPut<DataSetDefinition>(`/api/datasets/${blueprint.id}`, {
        ...blueprint,
        name: editName.trim(),
        description: editDescription.trim() || null
      });
      if ((numberOrNull(editPolicyId) || null) !== (blueprint.policyId || null)) {
        await apiPut<DataSetDefinition>(`/api/datasets/${blueprint.id}/policy`, { policyId: numberOrNull(editPolicyId) });
      }
      notifications.show({ color: 'green', title: 'Blueprint updated', message: editName.trim() });
      setEditOpened(false);
      await queryClient.invalidateQueries({ queryKey: keys.datascope.blueprints });
    } catch (error) {
      notifications.show({ color: 'red', title: 'Could not update blueprint', message: (error as Error).message });
    } finally {
      setSavingEdit(false);
    }
  };

  const deleteBlueprint = async () => {
    if (!canManage || deleting) return;
    const ok = await confirm({
      title: 'Delete blueprint',
      danger: true,
      okText: 'Delete',
      message: `Delete "${blueprint.name}" and its table profiles, mainframe file assets, column maps, custom relationships, traversal rules, and versions? Saved jobs that reference it will fail. This cannot be undone.`
    });
    if (!ok) return;
    setDeleting(true);
    try {
      await apiFetch(`/api/datasets/${blueprint.id}`, { method: 'DELETE' });
      notifications.show({ color: 'green', title: 'Blueprint deleted', message: blueprint.name });
      await queryClient.invalidateQueries({ queryKey: keys.datascope.blueprints });
      onDeleted?.();
    } catch (error) {
      notifications.show({ color: 'red', title: 'Could not delete blueprint', message: (error as Error).message });
    } finally {
      setDeleting(false);
    }
  };

  return (
    <Card className={`forge-card ${styles.workspace}`} p={0}>
      {confirmElement}
      <header className={styles.header}>
        <div className={styles.identity}>
          <Group gap="xs"><Title order={2} size="h3">{blueprint.name}</Title>
            <Badge color={draftDirty ? 'yellow' : hasRelationalScope ? checks.color : 'gray'} variant="light">
              {draftDirty ? 'Unsaved changes' : hasRelationalScope ? checks.label : 'File scope'}
            </Badge>
          </Group>
          {blueprint.description ? <Text size="sm" c="dimmed">{blueprint.description}</Text> : null}
        </div>
        <Group gap={6}>
          <Button size="xs" variant={workspaceView === 'saved' ? 'light' : 'subtle'} onClick={() => navigate('saved')}>Saved jobs</Button>
          <Button size="xs" variant={workspaceView === 'history' ? 'light' : 'subtle'} onClick={() => navigate('history')}>Run history</Button>
          <Menu withinPortal position="bottom-end"><Menu.Target><Button size="xs" variant="default" aria-label="Blueprint actions"><IconDots size={16} /></Button></Menu.Target>
            <Menu.Dropdown>
              <Menu.Item onClick={() => setVersionsOpened(true)}>Versions</Menu.Item>
              {canManage ? <Menu.Item disabled={mapDirty || relationshipsDirty} onClick={openEdit}>Edit blueprint details</Menu.Item> : null}
              {canManage && scopeKind === 'RELATIONAL' ? <Menu.Item onClick={() => navigate('mainframe')}>Add mainframe files</Menu.Item> : null}
              {canManage ? <Menu.Item color="red" disabled={deleting} onClick={() => void deleteBlueprint()}>Delete blueprint</Menu.Item> : null}
            </Menu.Dropdown>
          </Menu>
        </Group>
      </header>
      <div className={styles.summary} aria-label="Saved blueprint summary">
        <span>Source: <b>{blueprint.dataSourceId ? sourceName(blueprint.dataSourceId, dataSources) : 'Not set'}</b>{blueprint.schemaName ? ` / ${blueprint.schemaName}` : ''}</span>
        {hasRelationalScope ? <><span>Driver: <b>{blueprint.driverTable || 'Not set'}</b> · {includedCount} included tables</span><span>Destination: <b>{target}</b></span></> : null}
      </div>
      <nav className={styles.steps} aria-label="DataScope sections">
        {(hasRelationalScope ? [
          { id: 'profiles', label: 'Scope & filters', disabled: false },
          { id: 'relationships', label: 'Relationships', disabled: !includedCount },
          { id: 'destination', label: 'Destination & masking', disabled: false },
          { id: 'guardrails', label: 'Checks', disabled: !includedCount },
          { id: 'provision', label: 'Preview & run', disabled: !relationalReady }
        ] : []).map((step, index) => (
          <button key={step.id} type="button" className={styles.step} aria-current={workspaceView === step.id ? 'step' : undefined}
            disabled={step.disabled} onClick={() => navigate(step.id as BlueprintWorkspaceView)}>
            <span className={styles.stepNumber}>{index + 1}</span>{step.label}
          </button>
        ))}
        {hasMainframeScope || visited.includes('mainframe') ? <button type="button" className={styles.step} aria-current={workspaceView === 'mainframe' ? 'step' : undefined} onClick={() => navigate('mainframe')}>Mainframe files</button> : null}
      </nav>
      <div className={styles.content}>
        {(mapDirty || relationshipsDirty) && !['profiles', 'destination', 'relationships'].includes(workspaceView) ?
          <Alert color="yellow" mb="md">Save your scope and relationship edits before previewing or running. Checks below describe the saved configuration.</Alert> : null}
        {hasRelationalScope ? <div hidden={workspaceView !== 'profiles' && workspaceView !== 'destination'}>
          <TableMapWorkspace blueprint={blueprint} rows={profiles} overrides={overrides} dataSources={dataSources}
            policies={policies} loading={isProfilesLoading} onDirtyChange={setMapDirty}
            section={workspaceView === 'destination' ? 'destination' : 'scope'} />
        </div> : null}
        {visited.includes('relationships') ? <div hidden={workspaceView !== 'relationships'}>
          <RelationshipsPanel blueprint={blueprint} profiles={profiles} onDirtyChange={setRelationshipsDirty} />
        </div> : null}
        {hasMainframeScope || visited.includes('mainframe') ? <div hidden={workspaceView !== 'mainframe'}>
          <MainframeAssetsPanel datasetId={blueprint.id} assets={mainframeAssets} loading={isMainframeAssetsLoading} policies={policies} defaultPolicyId={blueprint.policyId || null} />
        </div> : null}
        {workspaceView === 'guardrails' ? <Stack gap="md">
          <Alert color={checks.color} title={checks.label}>{checks.detail}</Alert>
          <GuardrailsPanel datasetId={blueprint.id} coverage={piiCoverage} drift={drift} loading={isGuardrailsLoading} failed={guardrailsFailed} />
        </Stack> : null}
        {visited.some((view) => ['provision', 'history', 'saved'].includes(view)) ? <div hidden={!['provision', 'history', 'saved'].includes(workspaceView)}>
          <RunPanel blueprint={blueprint} profiles={profiles} policies={policies} dataSources={dataSources} drift={drift} savedJobs={savedJobs}
            section={workspaceView === 'history' ? 'history' : workspaceView === 'saved' ? 'saved' : 'build'}
            onSectionChange={(section) => navigate(section === 'build' ? 'provision' : section)} embedded
            configurationDirty={mapDirty || relationshipsDirty} onDirtyChange={setRunDirty} />
        </div> : null}
      </div>

      <Drawer opened={versionsOpened} onClose={() => setVersionsOpened(false)} position="right" size="xl" title="Blueprint versions">
        <VersionsPanel key={blueprint.id} blueprint={blueprint} />
      </Drawer>

      <Modal opened={editOpened} onClose={() => setEditOpened(false)} title="Edit blueprint" size="lg">
        <Stack gap="sm">
          <NameInput
            label="Name"
            description={`${DATASCOPE_BLUEPRINT_NAME_MIN_LENGTH}-${DATASCOPE_BLUEPRINT_NAME_MAX_LENGTH} characters`}
             value={editName}
             disabled={!canManage}
            onChange={setEditName}
            maxLength={DATASCOPE_BLUEPRINT_NAME_MAX_LENGTH}
            error={editNameError}
          />
          <Textarea label="Description" minRows={2} value={editDescription} disabled={!canManage} onChange={(event) => setEditDescription(event.currentTarget.value)} />
          <Select
            label="Default masking policy"
            description="Per-table policies in the table map override this."
            data={[{ value: '', label: 'No default policy' }].concat(policies.map((item) => ({ value: String(item.id), label: item.name })))}
            value={editPolicyId}
             searchable
             disabled={!canManage}
            onChange={(value) => setEditPolicyId(value || '')}
          />
          <Group justify="flex-end">
            <Button variant="light" onClick={() => setEditOpened(false)}>Cancel</Button>
            <Button loading={savingEdit} disabled={!canManage || !!editNameError || editNameLength < DATASCOPE_BLUEPRINT_NAME_MIN_LENGTH} onClick={() => void saveEdit()}>Save</Button>
          </Group>
        </Stack>
      </Modal>
    </Card>
  );
}
