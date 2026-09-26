'use client';

import { useEffect, useMemo, useState } from 'react';
import {
  ActionIcon,
  Alert,
  Badge,
  Button,
  Checkbox,
  Collapse,
  Group,
  Loader,
  Menu,
  Modal,
  NumberInput,
  Paper,
  Radio,
  ScrollArea,
  Select,
  SimpleGrid,
  Stack,
  Text,
  TextInput,
  Tooltip
} from '@mantine/core';
import { useDisclosure } from '@mantine/hooks';
import { notifications } from '@mantine/notifications';
import {
  IconAdjustmentsHorizontal,
  IconAlertTriangle,
  IconArrowRight,
  IconCheck,
  IconChevronDown,
  IconClock,
  IconDatabase,
  IconFolderOpen,
  IconPlus,
  IconWorld,
  IconX
} from '@tabler/icons-react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';

import { DataTable } from '@/components/data-table';
import { apiPut } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { ColumnOverride, DataSetDefinition, DataSource, MaskingPolicy, TableProfile } from '@/lib/types';
import { usePermissions } from '@/lib/use-permissions';
import { useSchemas, useTables } from '../hooks';
import {
  catalogHasName,
  catalogName,
  defaultsFromBlueprint,
  definitionPayload,
  duplicateTargets,
  emptyToNull,
  equalsIgnoreCase,
  isProfileIncluded,
  normalizeProfilesForSave,
  numberOrNull,
  profileIdentityKey,
  profileIdentityKeyFor,
  qModePatch,
  qModeValue,
  resolveDataSourceInput,
  sameNumber,
  targetKey,
  technicalInputProps,
  type TableMapDefaults
} from '../utils';
import { TableConditionEditor } from './table-condition-editor';
import { ColumnMapDrawer } from './column-map-drawer';
import { DataSourceBrowseModal, SchemaBrowseModal } from './browse-modals';

type CatalogTableRow = { table: string; alreadyProfiled: boolean };

/**
 * Table-map editor. Render with key={blueprint.id} so switching blueprints resets
 * the draft. While the draft is dirty, background refetches never overwrite it.
 */
export function TableMapWorkspace({
  blueprint,
  rows,
  overrides,
  dataSources,
  policies,
  loading,
  onDirtyChange,
  section = 'all'
}: {
  blueprint: DataSetDefinition;
  rows: TableProfile[];
  overrides: ColumnOverride[];
  dataSources: DataSource[];
  policies: MaskingPolicy[];
  loading: boolean;
  onDirtyChange?: (dirty: boolean) => void;
  section?: 'scope' | 'destination' | 'all';
}) {
  const queryClient = useQueryClient();
  const { can } = usePermissions();
  const canManage = can('datascope.manage');
  const blueprintDefaults = useMemo(() => defaultsFromBlueprint(blueprint, dataSources), [blueprint, dataSources]);
  const [defaults, setDefaults] = useState<TableMapDefaults>(blueprintDefaults);
  const [draftRows, setDraftRows] = useState<TableProfile[]>(rows);
  const [dirty, setDirty] = useState(false);
  const [conditionIndex, setConditionIndex] = useState<number | null>(null);
  const [sourceReferenceDrafts, setSourceReferenceDrafts] = useState<Record<number, string>>({});
  const [selectedCatalogTables, setSelectedCatalogTables] = useState<string[]>([]);
  const [sourceBrowseOpened, sourceBrowse] = useDisclosure(false);
  const [targetBrowseOpened, targetBrowse] = useDisclosure(false);
  const [sourceSchemaBrowseOpened, sourceSchemaBrowse] = useDisclosure(false);
  const [targetSchemaBrowseOpened, targetSchemaBrowse] = useDisclosure(false);
  const [subsetControlsOpen, subsetControls] = useDisclosure(
    Boolean(
      blueprintDefaults.driverTable ||
        blueprintDefaults.driverFilter ||
        blueprintDefaults.maxDriverRows ||
        !blueprintDefaults.globalQ1 ||
        !blueprintDefaults.globalQ2
    )
  );
  const [mapOpened, mapDrawer] = useDisclosure(false);
  const [columnProfile, setColumnProfile] = useState<TableProfile | null>(null);
  const [columnOpened, columnDrawer] = useDisclosure(false);

  // Draft-clobber guard: only mirror fresh server data into the draft while it is CLEAN.
  // A background refetch (invalidation from another mutation, remount, etc.) must never
  // discard unsaved edits; after a successful save we mark the draft clean again.
  useEffect(() => {
    if (dirty) return;
    // eslint-disable-next-line react-hooks/set-state-in-effect
    setDraftRows(rows);
    setSourceReferenceDrafts({});
  }, [rows, dirty]);
  useEffect(() => {
    if (dirty) return;
    // eslint-disable-next-line react-hooks/set-state-in-effect
    setDefaults(blueprintDefaults);
  }, [blueprintDefaults, dirty]);

  useEffect(() => {
    onDirtyChange?.(dirty);
    if (!dirty) return;
    const warn = (event: BeforeUnloadEvent) => event.preventDefault();
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty, onDirtyChange]);

  const patchRow = (index: number, patch: Partial<TableProfile>) => {
    if (!canManage) return;
    setDirty(true);
    setDraftRows((current) => current.map((row, idx) => (idx === index ? { ...row, ...patch } : row)));
  };
  const dropRow = (index: number) => {
    if (!canManage) return;
    setDirty(true);
    setDraftRows((current) => current.filter((_, idx) => idx !== index));
    setSourceReferenceDrafts((current) => shiftIndexedRecord(current, index));
  };
  const updateDefault = (patch: Partial<TableMapDefaults>) => {
    if (!canManage) return;
    setDirty(true);
    setDefaults((current) => ({ ...current, ...patch }));
    setSelectedCatalogTables([]);
  };

  const commonSourceId =
    resolveDataSourceInput(defaults.sourceDataSourceId, dataSources) ||
    (!defaults.sourceDataSourceId.trim() ? blueprint.dataSourceId || null : null);
  const commonTargetId =
    resolveDataSourceInput(defaults.targetDataSourceId, dataSources) ||
    (!defaults.targetDataSourceId.trim() ? blueprint.targetDataSourceId || null : null);
  const sourceReferenceResults = draftRows.map((profile, index) =>
    parseSourceTableReference(
      sourceReferenceDrafts[index] ?? formatSourceTableReference(profile, commonSourceId, defaults.sourceSchemaName, dataSources),
      commonSourceId,
      defaults.sourceSchemaName,
      dataSources
    )
  );
  const firstSourceReferenceError = sourceReferenceResults.find((result) => result.error)?.error || null;
  const resolvedDraftRows = draftRows.map((profile, index) => {
    const parsed = sourceReferenceResults[index];
    return {
      ...profile,
      tableName: parsed?.tableName || profile.tableName,
      sourceDataSourceId: parsed && !parsed.error ? parsed.sourceDataSourceId : profile.sourceDataSourceId,
      sourceSchemaName: parsed && !parsed.error ? parsed.sourceSchemaName : profile.sourceSchemaName
    };
  });
  const commitSourceReference = (index: number) => {
    if (!canManage) return;
    const parsed = sourceReferenceResults[index];
    if (!parsed || parsed.error) return;
    patchRow(index, {
      tableName: parsed.tableName,
      sourceDataSourceId: parsed.sourceDataSourceId,
      sourceSchemaName: parsed.sourceSchemaName
    });
    setSourceReferenceDrafts((current) => {
      const next = { ...current };
      delete next[index];
      return next;
    });
  };
  const effectiveBlueprint = useMemo(
    () => ({
      ...blueprint,
      dataSourceId: commonSourceId || blueprint.dataSourceId,
      schemaName: defaults.sourceSchemaName || blueprint.schemaName,
      targetDataSourceId: commonTargetId || blueprint.targetDataSourceId,
      targetSchemaName: defaults.targetSchemaName || blueprint.targetSchemaName
    }),
    [blueprint, commonSourceId, commonTargetId, defaults.sourceSchemaName, defaults.targetSchemaName]
  );

  const sourceSchemasQuery = useSchemas(commonSourceId);
  const targetSchemasQuery = useSchemas(commonTargetId);
  const sourceTablesQuery = useTables(commonSourceId, defaults.sourceSchemaName);
  const targetTablesQuery = useTables(commonTargetId, defaults.targetSchemaName);
  const targetNames = [...new Set((targetTablesQuery.data || []).map(row => catalogName(row, 'table')).filter(Boolean))];
  const targetTableError = (name: string) => !commonTargetId ? 'Choose a target database to verify this mapping.'
    : targetTablesQuery.isError ? 'Target metadata unavailable. Retry before saving.'
      : targetTablesQuery.isPending || targetTablesQuery.isFetching ? 'Checking target tables…'
        : !targetNames.includes(name) && !targetNames.some(table => equalsIgnoreCase(table, name)) ? 'Table not found or not visible in the selected target schema.' : null;

  const sourceDefaultError =
    defaults.sourceDataSourceId.trim() && !commonSourceId ? 'Unknown source DB. Type a valid id/name or use Browse.' : null;
  const targetDefaultError =
    defaults.targetDataSourceId.trim() && !commonTargetId ? 'Unknown target DB. Type a valid id/name or use Browse.' : null;
  const sourceSchemaDefaultError =
    defaults.sourceSchemaName.trim() &&
    sourceSchemasQuery.data?.length &&
    !catalogHasName(sourceSchemasQuery.data, 'schema', defaults.sourceSchemaName)
      ? 'Schema not found in this source. Type a valid schema or use Browse.'
      : null;
  const targetSchemaDefaultError =
    defaults.targetSchemaName.trim() &&
    targetSchemasQuery.data?.length &&
    !catalogHasName(targetSchemasQuery.data, 'schema', defaults.targetSchemaName)
      ? 'Schema not found in this target. Type a valid schema or use Browse.'
      : null;

  const driverOptions = useMemo(
    () =>
      [{ value: '', label: 'No driver (start from every included table)' }].concat(
        [...new Set(draftRows.map((row) => row.tableName.trim()).filter(Boolean))]
          .sort((a, b) => a.localeCompare(b))
          .map((table) => ({ value: table, label: table }))
      ),
    [draftRows]
  );
  const driverMissing =
    !!defaults.driverTable.trim() && !draftRows.some((row) => equalsIgnoreCase(row.tableName, defaults.driverTable));

  const saveWorkspace = useMutation({
    mutationFn: async () => {
      if (!canManage) throw new Error('DataScope management permission is required.');
      if (defaults.sourceDataSourceId.trim() && !commonSourceId) throw new Error('Source DB does not match a known data source.');
      if (defaults.targetDataSourceId.trim() && !commonTargetId) throw new Error('Target DB does not match a known data source.');
      if (sourceSchemaDefaultError) throw new Error(sourceSchemaDefaultError);
      if (targetSchemaDefaultError) throw new Error(targetSchemaDefaultError);
      if (driverMissing) throw new Error('Driver table is not in this profile anymore. Pick another driver before saving.');
      if (firstSourceReferenceError) throw new Error(firstSourceReferenceError);
      if (commonTargetId && resolvedDraftRows.some(isProfileIncluded)) {
        const checked = await targetTablesQuery.refetch();
        if (checked.error || !checked.data) throw new Error('Target metadata could not be verified. Check connection access and retry.');
        const missing = resolvedDraftRows.filter(isProfileIncluded).filter(row => !catalogHasName(checked.data!, 'table', row.targetTableName || row.tableName));
        if (missing.length) throw new Error('Target table not found or not visible: ' + missing.map(row => row.targetTableName || row.tableName).join(', ') + '. Choose existing tables before saving.');
      }
      await apiPut<DataSetDefinition>(`/api/datasets/${blueprint.id}`, definitionPayload(blueprint, defaults, dataSources));
      return apiPut<TableProfile[]>(`/api/datasets/${blueprint.id}/profiles`, normalizeProfilesForSave(resolvedDraftRows, effectiveBlueprint));
    },
    onSuccess: async (savedRows) => {
      notifications.show({ color: 'green', title: 'DataScope profile saved', message: 'Defaults and table mappings were updated.' });
      setDraftRows(savedRows);
      setSourceReferenceDrafts({});
      await queryClient.invalidateQueries({ queryKey: keys.datascope.blueprints });
      await queryClient.invalidateQueries({ queryKey: keys.datascope.blueprint(blueprint.id) });
      await queryClient.invalidateQueries({ queryKey: keys.datascope.profiles(blueprint.id) });
      await queryClient.invalidateQueries({ queryKey: keys.datascope.piiCoverage(blueprint.id) });
      await queryClient.invalidateQueries({ queryKey: keys.datascope.drift(blueprint.id) });
      setDirty(false); // the refetch has caught up, so future server changes may resync this clean draft
    },
    onError: (error) => {
      notifications.show({ color: 'red', title: 'Could not save profile setup', message: error.message });
    }
  });

  const sourceCandidates = dataSources.filter((item) => ['SOURCE', 'BOTH'].includes(String(item.role || '').toUpperCase()));
  const targetCandidates = dataSources.filter((item) => ['TARGET', 'BOTH'].includes(String(item.role || '').toUpperCase()));
  const sourceSchemaNames = (sourceSchemasQuery.data || []).map((entry) => catalogName(entry, 'schema')).filter(Boolean);
  const targetSchemaNames = (targetSchemasQuery.data || []).map((entry) => catalogName(entry, 'schema')).filter(Boolean);
  const policyOptions = [{ value: '', label: 'No table policy' }].concat(
    policies.map((item) => ({ value: String(item.id), label: item.name }))
  );

  const duplicates = duplicateTargets(resolvedDraftRows);
  const profiledTableKeys = useMemo(
    () => new Set(draftRows.map((profile) => profileIdentityKey(profile, effectiveBlueprint)).filter(Boolean)),
    [draftRows, effectiveBlueprint]
  );
  const catalogRows = useMemo<CatalogTableRow[]>(() => {
    const names = (sourceTablesQuery.data || [])
      .map((entry) => catalogName(entry, 'table'))
      .filter(Boolean)
      .sort((a, b) => a.localeCompare(b))
      .slice(0, 500);
    return names.map((table) => ({
      table,
      alreadyProfiled: profiledTableKeys.has(profileIdentityKeyFor(commonSourceId, defaults.sourceSchemaName, table))
    }));
  }, [sourceTablesQuery.data, profiledTableKeys, commonSourceId, defaults.sourceSchemaName]);

  const catalogColumns = useMemo<ColumnDef<CatalogTableRow>[]>(
    () => [
      {
        id: 'add',
        header: 'Add',
        enableSorting: false,
        cell: ({ row }) => (
          <Checkbox
            aria-label={`Add ${row.original.table}`}
            checked={selectedCatalogTables.some((item) => equalsIgnoreCase(item, row.original.table))}
            disabled={!canManage || row.original.alreadyProfiled}
            onChange={(event) => {
              const checked = event.currentTarget.checked;
              setSelectedCatalogTables((current) =>
                checked ? current.concat(row.original.table) : current.filter((item) => !equalsIgnoreCase(item, row.original.table))
              );
            }}
          />
        )
      },
      {
        accessorKey: 'table',
        header: 'Table',
        cell: ({ row }) => <Text fw={700}>{row.original.table}</Text>
      },
      {
        id: 'status',
        header: 'Status',
        accessorFn: (row) => (row.alreadyProfiled ? 'already in profile' : 'available'),
        cell: ({ row }) =>
          row.original.alreadyProfiled ? (
            <Badge color="gray" variant="light">
              already in profile
            </Badge>
          ) : (
            <Badge color="green" variant="light">
              available
            </Badge>
          )
      }
    ],
    [canManage, selectedCatalogTables]
  );

  const addSelectedTables = () => {
    if (!canManage) return;
    if (!commonSourceId) {
      notifications.show({ color: 'red', title: 'Choose source first', message: 'Select a source DB before adding tables.' });
      return;
    }
    const additions = selectedCatalogTables.filter(
      (table) =>
        catalogRows.some((row) => equalsIgnoreCase(row.table, table)) &&
        !profiledTableKeys.has(profileIdentityKeyFor(commonSourceId, defaults.sourceSchemaName, table))
    );
    if (!additions.length) {
      notifications.show({ color: 'yellow', title: 'No new tables selected', message: 'Selected tables are already in this profile.' });
      return;
    }
    setDirty(true);
    setDraftRows((current) =>
      current.concat(
        additions.map((table) => ({
          datasetId: blueprint.id,
          sourceDataSourceId: sameNumber(commonSourceId, blueprint.dataSourceId) ? null : commonSourceId,
          sourceSchemaName:
            defaults.sourceSchemaName && !equalsIgnoreCase(defaults.sourceSchemaName, blueprint.schemaName || '')
              ? defaults.sourceSchemaName
              : null,
          tableName: table,
          targetTableName: null,
          policyId: blueprint.policyId || null,
          included: false,
          filterExpr: null,
          rowLimit: null,
          referentialStrategy: 'INHERIT',
          note: null
        }))
      )
    );
    setSelectedCatalogTables([]);
  };

  const addManualTable = () => {
    if (!canManage) return;
    setDirty(true);
    setDraftRows((current) => current.concat({
      datasetId: blueprint.id,
      sourceDataSourceId: null,
      sourceSchemaName: null,
      tableName: '',
      targetTableName: null,
      policyId: blueprint.policyId || null,
      included: false,
      filterExpr: null,
      rowLimit: null,
      referentialStrategy: 'INHERIT',
      note: null
    }));
    mapDrawer.open();
  };

  const renderSaveButton = () => canManage ? (
    <Button loading={saveWorkspace.isPending} disabled={!canManage || !!duplicates.size} onClick={() => saveWorkspace.mutate()}>
      Save scope & mappings
    </Button>
  ) : null;

  const browseButton = (label: string, action: () => void, disabled = false, loadingState = false) => (
    <Tooltip label={label} withArrow>
      <ActionIcon
        aria-label={label}
        title={label}
        variant="light"
        size={36}
        disabled={!canManage || disabled}
        loading={loadingState}
        onClick={action}
      >
        <IconFolderOpen size={17} />
      </ActionIcon>
    </Tooltip>
  );

  const renderConnectionDefaults = (showAll = false) => (
    <div className="ds-profile-path" style={section !== 'all' && !showAll ? { gridTemplateColumns: 'minmax(0, 1fr)' } : undefined}>
      {(section !== 'destination' || showAll) && <div className="ds-profile-endpoint">
        <Group gap={7} mb={6}>
          <IconDatabase size={15} />
          <Text size="xs" fw={750} tt="uppercase" c="dimmed">
            Source
          </Text>
        </Group>
        <div className="ds-profile-endpoint-fields">
          <Group align="flex-end" wrap="nowrap" gap="xs">
            <TextInput
              {...technicalInputProps}
              label="Database"
              placeholder="name or id"
              value={defaults.sourceDataSourceId}
              error={sourceDefaultError}
              disabled={!canManage}
              onChange={(event) => updateDefault({ sourceDataSourceId: event.currentTarget.value, sourceSchemaName: '' })}
              style={{ flex: 1 }}
            />
            {browseButton('Browse source databases', sourceBrowse.open)}
          </Group>
          <Group align="flex-end" wrap="nowrap" gap="xs">
            <TextInput
              {...technicalInputProps}
              label="Schema"
              placeholder="schema"
              value={defaults.sourceSchemaName}
              error={sourceSchemaDefaultError}
              disabled={!canManage}
              onChange={(event) => updateDefault({ sourceSchemaName: event.currentTarget.value })}
              style={{ flex: 1 }}
            />
            {browseButton('Browse source schemas', sourceSchemaBrowse.open, !commonSourceId, sourceSchemasQuery.isFetching)}
          </Group>
        </div>
      </div>}

      {(section === 'all' || showAll) && <IconArrowRight className="ds-profile-path-arrow" size={20} aria-hidden />}

      {(section !== 'scope' || showAll) && <div className="ds-profile-endpoint">
        <Group gap={7} mb={6}>
          <IconDatabase size={15} />
          <Text size="xs" fw={750} tt="uppercase" c="dimmed">
            Target
          </Text>
        </Group>
        <div className="ds-profile-endpoint-fields">
          <Group align="flex-end" wrap="nowrap" gap="xs">
            <TextInput
              {...technicalInputProps}
              label="Database"
              placeholder="name or id"
              value={defaults.targetDataSourceId}
              error={targetDefaultError}
              disabled={!canManage}
              onChange={(event) => updateDefault({ targetDataSourceId: event.currentTarget.value, targetSchemaName: '' })}
              style={{ flex: 1 }}
            />
            {browseButton('Browse target databases', targetBrowse.open)}
          </Group>
          <Group align="flex-end" wrap="nowrap" gap="xs">
            <TextInput
              {...technicalInputProps}
              label="Schema"
              placeholder="schema"
              value={defaults.targetSchemaName}
              error={targetSchemaDefaultError}
              disabled={!canManage}
              onChange={(event) => updateDefault({ targetSchemaName: event.currentTarget.value })}
              style={{ flex: 1 }}
            />
            {browseButton('Browse target schemas', targetSchemaBrowse.open, !commonTargetId, targetSchemasQuery.isFetching)}
          </Group>
        </div>
      </div>}
    </div>
  );

  const renderSubsetControls = () => (
    <>
      <button
        type="button"
        className="ds-subset-toggle"
        aria-expanded={subsetControlsOpen}
        aria-controls="datascope-subset-controls"
        onClick={subsetControls.toggle}
      >
        <span className="ds-subset-toggle-copy">
          <IconAdjustmentsHorizontal size={17} aria-hidden />
          <span>
            <strong>Subset behavior</strong>
            <small>Choose a driver only when this profile should extract a relational subset.</small>
          </span>
        </span>
        <span className="ds-subset-summary" aria-hidden>
          <Badge size="sm" variant="light" color={defaults.driverTable ? 'blue' : 'gray'}>
            {defaults.driverTable ? `Driver: ${defaults.driverTable}` : 'No driver'}
          </Badge>
          <Badge size="sm" variant="light" color={defaults.globalQ1 ? 'green' : 'gray'}>
            Parents {defaults.globalQ1 ? 'included' : 'off'}
          </Badge>
          <Badge size="sm" variant="light" color={defaults.globalQ2 ? 'blue' : 'gray'}>
            Children {defaults.globalQ2 ? 'included' : 'off'}
          </Badge>
          <IconChevronDown className={subsetControlsOpen ? 'is-open' : ''} size={17} />
        </span>
      </button>
      <Collapse in={subsetControlsOpen}>
        <SimpleGrid id="datascope-subset-controls" cols={{ base: 1, sm: 2, md: 3 }} mt="sm">
          <Select
            label="Driver table"
            description="Rows from this table start the subset."
            data={driverOptions}
            value={defaults.driverTable}
            searchable
            disabled={!canManage}
            error={driverMissing ? 'Driver is not in this profile anymore. Pick another table.' : null}
            onChange={(value) => updateDefault({ driverTable: value || '' })}
          />
          <TextInput
            {...technicalInputProps}
            label="Driver filter"
            description="Optional SQL WHERE condition."
            placeholder="status = 'ACTIVE'"
            value={defaults.driverFilter}
            disabled={!canManage || !defaults.driverTable.trim()}
            onChange={(event) => updateDefault({ driverFilter: event.currentTarget.value })}
          />
          <NumberInput
            label="Default driver row limit"
            description="Limits starting records; related tables can add more rows."
            min={1}
            value={defaults.maxDriverRows === '' ? '' : Number(defaults.maxDriverRows)}
            disabled={!canManage || !defaults.driverTable.trim()}
            onChange={(value) => updateDefault({ maxDriverRows: value === '' || value === null ? '' : String(value) })}
          />
          <Select
            label="Include required parents"
            description="Q1: keeps selected child rows from becoming orphans."
            data={[
              { value: 'yes', label: 'Yes - preserve relationships' },
              { value: 'no', label: 'No - parents already exist' }
            ]}
            value={defaults.globalQ1 ? 'yes' : 'no'}
            disabled={!canManage}
            onChange={(value) => updateDefault({ globalQ1: value !== 'no' })}
          />
          <Select
            label="Include dependent children"
            description="Q2: expands selected parents to their child rows."
            data={[
              { value: 'yes', label: 'Yes - cascade to children' },
              { value: 'no', label: 'No - keep subset smaller' }
            ]}
            value={defaults.globalQ2 ? 'yes' : 'no'}
            disabled={!canManage}
            onChange={(value) => updateDefault({ globalQ2: value !== 'no' })}
          />
        </SimpleGrid>
      </Collapse>
    </>
  );

  if (loading) {
    return (
      <Group>
        <Loader size="sm" />
        <Text c="dimmed">Loading table map...</Text>
      </Group>
    );
  }

  return (
    <>
      <Stack gap="md">
        <Group justify="space-between" align="flex-start">
          <div>
            <Text fw={850}>{section === 'destination' ? 'Destination & masking' : 'Scope & filters'}</Text>
            <Text size="sm" c="dimmed">
              {section === 'destination' ? 'Choose where data lands. Open table mappings for per-table policies and column rules.' : 'Choose your source, included tables, and the records that start the subset.'}
            </Text>
          </div>
          {renderSaveButton()}
        </Group>

        {duplicates.size ? (
          <Alert color="red" icon={<IconAlertTriangle size={16} />}>
            A target table can only be used once: {Array.from(duplicates).join(', ')}
          </Alert>
        ) : null}

        <Paper className="forge-card ds-profile-defaults" p="md">
          <Stack gap="sm">
            <Group justify="space-between" align="flex-start">
              <div>
                <Group gap="xs">
                  <Text fw={800}>{section === 'destination' ? 'Destination connection' : section === 'scope' ? 'Source connection' : 'Source and target'}</Text>
                </Group>
                <Text size="sm" c="dimmed">
                  Tables inherit this path by default. You can override it later for any individual table.
                </Text>
              </div>
            </Group>
            {renderConnectionDefaults()}
            {section !== 'destination' ? renderSubsetControls() : null}
          </Stack>
        </Paper>

        {section !== 'destination' && <details className="ds-scale-controls" open={!draftRows.length}>
          <summary><span>Browse & add tables</span><Text component="span" size="xs" c="dimmed">{draftRows.length} already in this scope · expand when you need more</Text></summary>
          <Paper className="forge-card" p="md" mt="sm">
          <Stack gap="sm">
            <Group justify="space-between" align="flex-start">
              <div>
                <Group gap="xs">
                  <Text fw={800}>Add tables to profile</Text>
                </Group>
                <Text size="sm" c="dimmed">
                  Browse the selected schema and add only the tables needed for this DataScope. Added rows start unchecked in the final Use flag.
                </Text>
              </div>
              <Group gap="xs">
                <Badge variant="light">{catalogRows.length} source tables</Badge>
                <Badge variant="light" color={selectedCatalogTables.length ? 'blue' : 'gray'}>
                  {selectedCatalogTables.length} selected
                </Badge>
                <Button
                  variant="light"
                  disabled={!canManage || !catalogRows.some((row) => !row.alreadyProfiled)}
                  onClick={() => setSelectedCatalogTables(catalogRows.filter((row) => !row.alreadyProfiled).map((row) => row.table))}
                >
                  Select all
                </Button>
                <Button variant="light" disabled={!canManage || !selectedCatalogTables.length} onClick={() => setSelectedCatalogTables([])}>
                  Clear
                </Button>
                <Button variant="light" leftSection={<IconPlus size={16} />} disabled={!canManage} onClick={addManualTable}>
                  Add manually
                </Button>
                <Button leftSection={<IconPlus size={16} />} disabled={!canManage || !selectedCatalogTables.length} onClick={addSelectedTables}>
                  Add selected
                </Button>
              </Group>
            </Group>
            {!commonSourceId ? (
              <Alert color="blue" variant="light">
                Choose a source DB and schema to browse tables.
              </Alert>
            ) : sourceTablesQuery.isFetching ? (
              <Group>
                <Loader size="sm" />
                <Text c="dimmed">Loading tables...</Text>
              </Group>
            ) : !catalogRows.length ? (
              <Alert color="yellow" icon={<IconAlertTriangle size={16} />}>
                No tables found for this source and schema.
              </Alert>
            ) : (
              <DataTable
                data={catalogRows}
                columns={catalogColumns}
                searchPlaceholder="customer, account, transaction..."
                maxHeight={300}
                tableClassName="ds-picker-table"
                initialSorting={[{ id: 'table', desc: false }]}
              />
            )}
          </Stack>
        </Paper></details>}

        {draftRows.length ? (
          <section className="ds-profile-map-step">
            <Group justify="space-between" align="center" wrap="wrap">
            <div>
              <Group gap="xs">
                <Text fw={800}>Table map</Text>
              </Group>
              <Text size="sm" c="dimmed">
                Configure Use, driver, source and target overrides, policy, row limits, filters, traversal behavior, and column maps in one place.
              </Text>
            </div>
              <Button onClick={mapDrawer.open}>Open table map</Button>
            </Group>
          </section>
        ) : null}
      </Stack>

      {conditionIndex !== null && resolvedDraftRows[conditionIndex] ? <TableConditionEditor
        key={conditionIndex}
        table={resolvedDraftRows[conditionIndex].tableName}
        sourceId={resolvedDraftRows[conditionIndex].sourceDataSourceId || commonSourceId}
        schema={resolvedDraftRows[conditionIndex].sourceSchemaName || defaults.sourceSchemaName}
        kind={String(dataSources.find(ds => ds.id === (resolvedDraftRows[conditionIndex].sourceDataSourceId || commonSourceId))?.kind || '').toUpperCase()}
        initialValue={draftRows[conditionIndex].filterExpr || draftRows[conditionIndex].filterSql || ''}
        readOnly={!canManage} onClose={() => setConditionIndex(null)}
        onApply={condition => { patchRow(conditionIndex, { filterExpr: emptyToNull(condition), filterSql: null }); setConditionIndex(null); }}
      /> : null}

      <Modal opened={mapOpened} onClose={mapDrawer.close} title="Table Map" fullScreen>
        <Stack gap="md">
          <Paper className="forge-card" p="md">
            <Group justify="space-between" align="flex-start">
              <div>
                <Text fw={850}>Detailed table mappings</Text>
                <Text size="sm" c="dimmed">
                  One row per profiled table. For another system, enter the source as DB_ALIAS,SCHEMA.TABLE; invalid aliases, schemas, and tables are rejected when this map is saved.
                </Text>
              </div>
              <Group gap="xs">
                <Button size="sm" variant="subtle" loading={targetTablesQuery.isFetching} disabled={!commonTargetId} onClick={() => void targetTablesQuery.refetch()}>Refresh target tables</Button>
                {renderSaveButton()}
              </Group>
            </Group>
            <Stack gap="sm" mt="sm">
              {renderConnectionDefaults(true)}
            </Stack>
          </Paper>

          {duplicates.size ? (
            <Alert color="red" icon={<IconAlertTriangle size={16} />}>
              A target table can only be used once: {Array.from(duplicates).join(', ')}
            </Alert>
          ) : null}

          {draftRows.length ? (
            <div className="forge-grid-panel">
              <ScrollArea type="always">
                <table className="forge-table ds-map-table">
                  <thead>
                    <tr>
                      <th>Use</th>
                      <th>Driver</th>
                      <th>Source table</th>
                      <th>Target table</th>
                      <th>Policy</th>
                      <th>Row limit</th>
                      <th>Selection condition</th>
                      <th>Strategy</th>
                      <th title="Q1 child-to-parent: pull this table's parent rows? Global = the Q1 default above; Yes/No forces it; Defer = pull parents only after the primary closure finishes (tames FK cycles).">
                        Q1 parents
                      </th>
                      <th title="Q2 parent-to-child: cascade from this table's rows down to its children? Global = the Q2 default above; Yes/No forces it; Defer = cascade only after the primary closure finishes (tames FK cycles).">
                        Q2 children
                      </th>
                      <th>Column map</th>
                      <th>Remove</th>
                    </tr>
                  </thead>
                  <tbody>
                    {draftRows.map((profile, idx) => {
                      const sourceReference = sourceReferenceDrafts[idx] ?? formatSourceTableReference(profile, commonSourceId, defaults.sourceSchemaName, dataSources);
                      const sourceResult = sourceReferenceResults[idx];
                      const effectiveSourceTable = sourceResult?.tableName || profile.tableName;
                      const target = profile.targetTableName || effectiveSourceTable;
                      const duplicate = duplicates.has(targetKey(target));
                      const tableOverrides = overrides.filter((item) => equalsIgnoreCase(item.tableName, profile.tableName));
                      const referentialStrategy = profile.referentialStrategy || profile.strategy || 'INHERIT';
                      const isIndependent = referentialStrategy === 'INDEPENDENT';
                      return (
                        <tr key={`${profile.tableName}-${idx}`}>
                          <td>
                            <Checkbox
                               aria-label={`Include ${profile.tableName}`}
                               checked={isProfileIncluded(profile)}
                               disabled={!canManage}
                              onChange={(event) => patchRow(idx, { included: event.currentTarget.checked })}
                            />
                          </td>
                          <td>
                            <Radio
                              aria-label={`Use ${profile.tableName} as driver`}
                               name="ds-driver-table-map"
                               checked={equalsIgnoreCase(defaults.driverTable, profile.tableName)}
                               disabled={!canManage}
                              onChange={() => updateDefault({ driverTable: profile.tableName })}
                            />
                          </td>
                          <td>
                            <TextInput
                              {...technicalInputProps}
                              className="ds-source-reference-input"
                              placeholder="table or DB_ALIAS,SCHEMA.TABLE"
                               value={sourceReference}
                               error={sourceResult?.error || null}
                               disabled={!canManage}
                              onChange={(event) => {
                                setDirty(true);
                                setSourceReferenceDrafts((current) => ({ ...current, [idx]: event.currentTarget.value }));
                              }}
                              onBlur={() => commitSourceReference(idx)}
                            />
                          </td>
                          <td>
                            <Select
                              aria-label={`Target table for ${profile.tableName}`}
                              searchable
                              placeholder="Search target tables"
                              data={targetNames.includes(target) ? targetNames : [{ value: target, label: target, disabled: true }, ...targetNames.map(name => ({ value: name, label: name }))]}
                              error={duplicate ? 'Already used' : targetTableError(target)}
                              value={target}
                              disabled={!canManage || !commonTargetId || targetTablesQuery.isFetching}
                              allowDeselect={false}
                              onChange={(value) => {
                                if (value) patchRow(idx, { targetTableName: !equalsIgnoreCase(value, profile.tableName) ? value : null });
                              }}
                            />
                          </td>
                          <td>
                            <Select
                              data={policyOptions}
                               value={String(profile.policyId || '')}
                               searchable
                               disabled={!canManage}
                              onChange={(value) => patchRow(idx, { policyId: numberOrNull(value) })}
                            />
                          </td>
                          <td>
                            <NumberInput
                               min={0}
                               value={profile.rowLimit ?? ''}
                               disabled={!canManage}
                              onChange={(value) => patchRow(idx, { rowLimit: numberOrNull(value) })}
                            />
                          </td>
                          <td>
                            <Stack gap={4} style={{ minWidth: 155, maxWidth: 230 }}>
                              <Button size="compact-sm" variant="light" aria-label={`Edit selection condition for ${profile.tableName}`} onClick={() => setConditionIndex(idx)}>
                                {profile.filterExpr || profile.filterSql ? 'Edit SQL condition' : 'Add condition'}
                              </Button>
                              <Text size="xs" c="dimmed" lineClamp={2} style={{ overflowWrap: 'anywhere' }}>
                                {profile.filterExpr || profile.filterSql || 'No extra condition'}
                              </Text>
                            </Stack>
                          </td>
                          <td>
                            <Select
                              data={[
                                { value: 'INHERIT', label: 'Inherit Q1/Q2' },
                                { value: 'FOLLOW_PARENT', label: 'Follow parent' },
                                { value: 'INDEPENDENT', label: 'Independent start' }
                               ]}
                               value={referentialStrategy}
                               disabled={!canManage}
                              onChange={(value) => {
                                const nextStrategy = value || 'INHERIT';
                                patchRow(
                                  idx,
                                  nextStrategy === 'INDEPENDENT'
                                    ? {
                                        referentialStrategy: nextStrategy,
                                        ...qModePatch('q1', 'global'),
                                        ...qModePatch('q2', 'global')
                                      }
                                    : { referentialStrategy: nextStrategy }
                                );
                              }}
                            />
                          </td>
                          <td>
                            <QModeButton
                              label="Q1 parents"
                              value={qModeValue(profile.q1Mode, profile.q1Override)}
                              onChange={(value) => patchRow(idx, qModePatch('q1', value))}
                              disabled={!canManage || isIndependent}
                            />
                          </td>
                          <td>
                            <QModeButton
                              label="Q2 children"
                              value={qModeValue(profile.q2Mode, profile.q2Override)}
                              onChange={(value) => patchRow(idx, qModePatch('q2', value))}
                              disabled={!canManage || isIndependent}
                            />
                          </td>
                          <td className="ds-map-actions">
                            <Group gap={6} wrap="nowrap">
                              <Button
                                size="xs"
                                variant="light"
                                onClick={() => {
                                  setColumnProfile(resolvedDraftRows[idx]);
                                  columnDrawer.open();
                                }}
                              >
                                Columns
                              </Button>
                              <Badge variant="light" color={tableOverrides.length ? 'blue' : 'gray'}>
                                {tableOverrides.length}
                              </Badge>
                            </Group>
                          </td>
                          <td>
                            {canManage ? <Button size="xs" variant="subtle" color="red" onClick={() => dropRow(idx)}>Remove</Button> : null}
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </ScrollArea>
            </div>
          ) : (
            <Alert color="blue" variant="light">
              Add tables to this profile first, then reopen Table Map.
            </Alert>
          )}
        </Stack>
      </Modal>

      <DataSourceBrowseModal
        opened={sourceBrowseOpened && canManage}
        onClose={sourceBrowse.close}
        title="Browse Source DB"
        candidates={sourceCandidates}
        onPick={(source) => canManage && updateDefault({ sourceDataSourceId: source.name, sourceSchemaName: '' })}
      />
      <DataSourceBrowseModal
        opened={targetBrowseOpened && canManage}
        onClose={targetBrowse.close}
        title="Browse Target DB"
        candidates={targetCandidates}
        onPick={(target) => canManage && updateDefault({ targetDataSourceId: target.name, targetSchemaName: '' })}
      />
      <SchemaBrowseModal
        opened={sourceSchemaBrowseOpened && canManage}
        onClose={sourceSchemaBrowse.close}
        title="Browse Source Schema"
        schemas={sourceSchemaNames}
        loading={sourceSchemasQuery.isFetching}
        onPick={(schema) => canManage && updateDefault({ sourceSchemaName: schema })}
      />
      <SchemaBrowseModal
        opened={targetSchemaBrowseOpened && canManage}
        onClose={targetSchemaBrowse.close}
        title="Browse Target Schema"
        schemas={targetSchemaNames}
        loading={targetSchemasQuery.isFetching}
        onPick={(schema) => canManage && updateDefault({ targetSchemaName: schema })}
      />

      <ColumnMapDrawer
        opened={columnOpened}
        onClose={columnDrawer.close}
        blueprint={effectiveBlueprint}
        profile={columnProfile}
        policies={policies}
        dataSources={dataSources}
        overrides={overrides}
      />
    </>
  );
}

type ParsedSourceTableReference = {
  tableName: string;
  sourceDataSourceId: number | null;
  sourceSchemaName: string | null;
  error?: string;
};

function formatSourceTableReference(
  profile: TableProfile,
  defaultSourceId: number | null,
  defaultSchema: string,
  dataSources: DataSource[]
) {
  const hasOverride = Boolean(profile.sourceDataSourceId || profile.sourceSchemaName);
  if (!hasOverride) return profile.tableName;
  const sourceId = profile.sourceDataSourceId || defaultSourceId;
  const alias = dataSources.find((source) => source.id === sourceId)?.name || (sourceId ? String(sourceId) : 'UNKNOWN');
  const schema = profile.sourceSchemaName || defaultSchema;
  return `${alias},${schema}.${profile.tableName}`;
}

function parseSourceTableReference(
  value: string,
  defaultSourceId: number | null,
  defaultSchema: string,
  dataSources: DataSource[]
): ParsedSourceTableReference {
  const reference = value.trim();
  if (!reference) return { tableName: '', sourceDataSourceId: null, sourceSchemaName: null, error: 'Source table is required.' };
  if (!reference.includes(',')) {
    if (reference.includes('.')) {
      return { tableName: '', sourceDataSourceId: null, sourceSchemaName: null, error: 'Use DB_ALIAS,SCHEMA.TABLE for an override.' };
    }
    if (!defaultSourceId) {
      return { tableName: '', sourceDataSourceId: null, sourceSchemaName: null, error: 'Choose the default source database first.' };
    }
    return { tableName: reference, sourceDataSourceId: null, sourceSchemaName: null };
  }

  const comma = reference.indexOf(',');
  const alias = reference.slice(0, comma).trim();
  const qualifiedTable = reference.slice(comma + 1).trim();
  const dot = qualifiedTable.indexOf('.');
  const schema = dot > 0 ? qualifiedTable.slice(0, dot).trim() : '';
  const tableName = dot > 0 ? qualifiedTable.slice(dot + 1).trim() : '';
  if (!alias || !schema || !tableName || tableName.includes(',') || tableName.includes('.')) {
    return { tableName: '', sourceDataSourceId: null, sourceSchemaName: null, error: 'Use the exact format DB_ALIAS,SCHEMA.TABLE.' };
  }
  const source = dataSources.find((candidate) => {
    const role = String(candidate.role || '').toUpperCase();
    return ['SOURCE', 'BOTH'].includes(role) && (String(candidate.id) === alias || candidate.name.toLowerCase() === alias.toLowerCase());
  });
  if (!source) {
    return { tableName: '', sourceDataSourceId: null, sourceSchemaName: null, error: `Unknown source DB alias "${alias}".` };
  }
  const sourceOverride = sameNumber(source.id, defaultSourceId) ? null : source.id;
  const schemaOverride = sourceOverride || !equalsIgnoreCase(schema, defaultSchema) ? schema : null;
  return { tableName, sourceDataSourceId: sourceOverride, sourceSchemaName: schemaOverride };
}

function shiftIndexedRecord<T>(record: Record<number, T>, removedIndex: number) {
  const next: Record<number, T> = {};
  Object.entries(record).forEach(([rawIndex, value]) => {
    const index = Number(rawIndex);
    if (index < removedIndex) next[index] = value;
    if (index > removedIndex) next[index - 1] = value;
  });
  return next;
}

function QModeButton({
  label,
  value,
  onChange,
  disabled = false
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  disabled?: boolean;
}) {
  const selectedLabel = value === 'yes' ? 'Yes' : value === 'no' ? 'No' : value === 'defer' ? 'Defer' : 'Global';
  const color = value === 'yes' ? 'green' : value === 'no' ? 'red' : value === 'defer' ? 'yellow' : 'gray';
  const icon = value === 'yes' ? <IconCheck size={16} /> : value === 'no' ? <IconX size={16} /> : value === 'defer' ? <IconClock size={16} /> : <IconWorld size={16} />;
  const title = disabled ? `${label}: disabled for an independent table` : `${label}: ${selectedLabel}`;
  return (
    <Menu withinPortal position="bottom-end" shadow="md">
      <Menu.Target>
        <ActionIcon variant="light" color={color} size={34} aria-label={title} title={title} disabled={disabled}>
          {icon}
        </ActionIcon>
      </Menu.Target>
      <Menu.Dropdown>
        <Menu.Label>{label}</Menu.Label>
        <Menu.Item leftSection={<IconWorld size={15} />} onClick={() => onChange('global')}>Use global setting</Menu.Item>
        <Menu.Item color="green" leftSection={<IconCheck size={15} />} onClick={() => onChange('yes')}>Always include</Menu.Item>
        <Menu.Item color="red" leftSection={<IconX size={15} />} onClick={() => onChange('no')}>Do not include</Menu.Item>
        <Menu.Item color="yellow" leftSection={<IconClock size={15} />} onClick={() => onChange('defer')}>Defer until closure settles</Menu.Item>
      </Menu.Dropdown>
    </Menu>
  );
}
