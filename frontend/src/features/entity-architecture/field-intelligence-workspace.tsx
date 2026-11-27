'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import {
  ActionIcon,
  Badge,
  Button,
  Checkbox,
  Divider,
  Group,
  Loader,
  Modal,
  Select,
  Text,
  TextInput,
  Tooltip
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconCheck,
  IconChevronDown,
  IconChevronRight,
  IconDatabaseSearch,
  IconEye,
  IconGitBranch,
  IconRefresh,
  IconShieldCheck,
  IconSparkles,
  IconX
} from '@tabler/icons-react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { useDiscoveryColumnReview, useMaskFunctions, usePiiTypes } from '@/features/pii-discovery/hooks';
import type { DiscoveryColumnReviewRow, DiscoveryFinding } from '@/features/pii-discovery/types';
import {
  compatibleFunctions,
  completePiiTypeCatalog,
  defaultFunctionForPii,
  paramLabels
} from '@/features/pii-discovery/utils';
import { fetchColumns, useSyntheticGenerators } from '@/features/synthetic/hooks';
import type { GeneratorSpec, ProfileResponse } from '@/features/synthetic/types';
import { paramFields } from '@/features/synthetic/components/generator-params';
import { apiPatch, apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { DataColumn, MaskPreview } from '@/lib/types';
import { ArchitectureSearchChoice } from './architecture-search-choice';
import { AddressGroupBuilder } from '@/features/masking/address-group-builder';
import { FieldRuleBrowser, type FieldRuleCatalogItem } from './field-rule-browser';
import type { ArchitectureFieldRule, CrossDatabaseLink, LoadedApplication } from './types';

type Props = {
  opened: boolean;
  applications: LoadedApplication[];
  crossLinks: CrossDatabaseLink[];
  rules: ArchitectureFieldRule[];
  initialSelection: { sliceId: string; table: string } | null;
  readOnly: boolean;
  onClose: () => void;
  onSave: (rules: ArchitectureFieldRule[]) => void;
};

type AnalysisResult = {
  findings: DiscoveryFinding[];
  profile: ProfileResponse;
};

type PersistedFinding = {
  id?: number | null;
  tableName?: string | null;
  columnName?: string | null;
};

type FieldView = {
  column: string;
  dataType: string;
  nullable?: boolean;
  review?: DiscoveryColumnReviewRow;
  rule: ArchitectureFieldRule;
};

const DETERMINISTIC_LINK_FUNCTIONS = new Set([
  'FORMAT_PRESERVE',
  'CHARACTER_MAP',
  'HASH_LOOKUP',
  'DIRECT_LOOKUP',
  'BANK_ACCOUNT',
  'ABA_ROUTING',
  'CREDIT_CARD',
  'SSN'
]);
const LOOKUP_MASK_FUNCTIONS = new Set(['HASH_LOOKUP', 'DIRECT_LOOKUP']);
type RulePropagation = 'NONE' | 'MASK' | 'GENERATE' | 'LOOKUP' | 'PASSTHROUGH';
type BulkFieldAction = 'GENERATE' | 'MASK' | 'PASSTHROUGH';
type BulkFieldScope = 'CURRENT_TABLE' | 'ALL_ARCHITECTURE';

type BulkFieldPreview = {
  rules: ArchitectureFieldRule[];
  action: BulkFieldAction;
  scope: BulkFieldScope;
  tableCount: number;
  fieldCount: number;
  changedCount: number;
  linkedCount: number;
  preservedManualCount: number;
  unresolved: string[];
  blockingIssues: string[];
};

type BulkTableTarget = {
  application: LoadedApplication;
  table: string;
  wholeTable: boolean;
  endpointColumns: Set<string>;
};

type BulkColumnEvidence = {
  application: LoadedApplication;
  table: string;
  column: DataColumn;
  finding?: DiscoveryFinding;
  recommendation?: NonNullable<ProfileResponse['columns']>[number];
};

const EXECUTION_ACTIONS: Array<{ value: NonNullable<ArchitectureFieldRule['executionAction']>; label: string }> = [
  { value: 'PASSTHROUGH', label: 'Passthrough · copy source value' },
  { value: 'MASK', label: 'Mask · transform source value' },
  { value: 'GENERATE', label: 'Generate · create synthetic value' },
  { value: 'LOOKUP', label: 'Lookup · governed deterministic lookup' },
  { value: 'SUPPRESS', label: 'Suppress · omit this field' }
];

export function FieldIntelligenceWorkspace({
  opened,
  applications,
  crossLinks,
  rules,
  initialSelection,
  readOnly,
  onClose,
  onSave
}: Props) {
  const queryClient = useQueryClient();
  const [draftRules, setDraftRules] = useState<ArchitectureFieldRule[]>(rules);
  const [selectedSliceId, setSelectedSliceId] = useState('');
  const [selectedTable, setSelectedTable] = useState('');
  const [expandedField, setExpandedField] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [previewValues, setPreviewValues] = useState<Record<string, string>>({});
  const [previewResults, setPreviewResults] = useState<Record<string, MaskPreview>>({});
  const [bulkAction, setBulkAction] = useState<BulkFieldAction>('GENERATE');
  const [bulkScope, setBulkScope] = useState<BulkFieldScope>('CURRENT_TABLE');
  const [preserveManualRules, setPreserveManualRules] = useState(false);
  const [bulkPreview, setBulkPreview] = useState<BulkFieldPreview | null>(null);
  const [bulkPreviewApplied, setBulkPreviewApplied] = useState(false);
  const wasOpened = useRef(false);

  useEffect(() => {
    if (opened && !wasOpened.current) {
      const preferredApplication = applications.find((application) => normalize(application.id) === normalize(initialSelection?.sliceId))
        || applications[0];
      const preferredTable = preferredApplication?.tables.find((table) => normalize(table) === normalize(initialSelection?.table))
        || preferredApplication?.tables[0]
        || '';
      setDraftRules(normalizeLegacyLinkedRules(rules));
      setSelectedSliceId(preferredApplication?.id || '');
      setSelectedTable(preferredTable);
      setExpandedField(initialSelection?.table ? preferredTable : null);
      setSearch('');
      setPreviewValues({});
      setPreviewResults({});
      setBulkAction('GENERATE');
      setBulkScope('CURRENT_TABLE');
      setPreserveManualRules(false);
      setBulkPreview(null);
      setBulkPreviewApplied(false);
    }
    wasOpened.current = opened;
  }, [applications, initialSelection, opened, rules]);

  const selectedApplication = useMemo(
    () => applications.find((application) => application.id === selectedSliceId) || null,
    [applications, selectedSliceId]
  );
  const effectiveTable = selectedApplication?.tables.some((table) => normalize(table) === normalize(selectedTable))
    ? selectedTable
    : selectedApplication?.tables[0] || '';

  const columnQuery = useQuery({
    queryKey: keys.dataSources.columns(selectedApplication?.dataSourceId, effectiveTable, selectedApplication?.schema),
    enabled: opened && Boolean(selectedApplication?.dataSourceId) && Boolean(effectiveTable),
    queryFn: () => selectedApplication
      ? fetchColumns(selectedApplication.dataSourceId, selectedApplication.schema, effectiveTable)
      : Promise.resolve([])
  });
  const reviewQuery = useDiscoveryColumnReview(
    opened ? selectedApplication?.dataSourceId || null : null,
    opened ? selectedApplication?.schema || null : null,
    opened ? effectiveTable || null : null,
    []
  );
  const piiTypesQuery = usePiiTypes();
  const maskFunctionsQuery = useMaskFunctions();
  const generatorsQuery = useSyntheticGenerators();

  const piiTypeOptions = useMemo(
    () => completePiiTypeCatalog(piiTypesQuery.data || []).map((value) => ({ value, label: value.replaceAll('_', ' ') })),
    [piiTypesQuery.data]
  );
  const generatorCatalog = useMemo(() => generatorCatalogItems(generatorsQuery.data || []), [generatorsQuery.data]);
  const fieldViews = useMemo(() => buildFieldViews(
    selectedApplication,
    effectiveTable,
    columnQuery.data || [],
    reviewQuery.data || [],
    draftRules,
    crossLinks
  ), [columnQuery.data, crossLinks, draftRules, effectiveTable, reviewQuery.data, selectedApplication]);
  const visibleFields = useMemo(() => {
    const needle = search.trim().toLowerCase();
    return needle ? fieldViews.filter((field) => [
      field.column,
      field.dataType,
      field.rule.piiType,
      field.rule.maskFunction,
      field.rule.generator,
      field.rule.fieldPath,
      field.rule.executionAction
    ].some((value) => normalize(value).includes(needle))) : fieldViews;
  }, [fieldViews, search]);
  const tableRules = useMemo(() => draftRules.filter((rule) =>
    normalize(rule.sliceId) === normalize(selectedApplication?.id) && normalize(rule.table) === normalize(effectiveTable)
  ), [draftRules, effectiveTable, selectedApplication?.id]);
  const approvedCount = tableRules.filter((rule) => normalize(rule.piiStatus) === 'approved' && rule.piiType).length;
  const linkedCount = fieldViews.filter((field) => field.rule.dependencyGroup).length;

  const analysisMutation = useMutation({
    mutationFn: async (): Promise<AnalysisResult> => {
      if (!selectedApplication || !effectiveTable) throw new Error('Choose an application and table first.');
      const [findings, profile] = await Promise.all([
        apiPost<DiscoveryFinding[]>(
          `/api/discovery/scan/${selectedApplication.dataSourceId}?schema=${encodeURIComponent(selectedApplication.schema)}`,
          { piiTypes: [], tableNames: [effectiveTable] }
        ),
        apiPost<ProfileResponse>('/api/synthetic/profile', {
          dataSourceId: selectedApplication.dataSourceId,
          schema: selectedApplication.schema,
          table: effectiveTable,
          bankingSafeProfile: true
        })
      ]);
      return { findings, profile };
    },
    onSuccess: ({ findings, profile }) => {
      if (!selectedApplication) return;
      setDraftRules((current) => mergeAnalysis(
        current,
        selectedApplication,
        effectiveTable,
        columnQuery.data || [],
        findings,
        profile,
        crossLinks
      ));
      void queryClient.invalidateQueries({
        queryKey: keys.discovery.tableColumns(selectedApplication.dataSourceId, selectedApplication.schema, effectiveTable, '')
      });
      notifications.show({
        color: 'green',
        title: 'Field analysis complete',
        message: `${findings.length} PII signal${findings.length === 1 ? '' : 's'} and ${profile.columns?.length || 0} generation recommendations were evaluated from live source samples.`
      });
    },
    onError: (error) => notifications.show({
      color: 'red',
      title: 'Could not analyze table',
      message: error instanceof Error ? error.message : 'Unexpected analysis error'
    })
  });

  const bulkPreviewMutation = useMutation({
    mutationFn: (input: {
      action: BulkFieldAction;
      scope: BulkFieldScope;
      preserveManual: boolean;
      baseRules: ArchitectureFieldRule[];
    }) => buildBulkFieldPreview({
      ...input,
      applications,
      selectedApplication,
      selectedTable: effectiveTable,
      crossLinks,
      generators: generatorsQuery.data || []
    }),
    onSuccess: (preview) => {
      setBulkPreview(preview);
      setBulkPreviewApplied(false);
      notifications.show({
        color: preview.blockingIssues.length ? 'yellow' : 'blue',
        title: preview.blockingIssues.length ? 'Bulk mapping needs review' : 'Bulk mapping preview ready',
        message: preview.blockingIssues.length
          ? `${preview.blockingIssues.length} linked-key issue${preview.blockingIssues.length === 1 ? '' : 's'} must be resolved before these defaults can be applied.`
          : `${preview.changedCount} field mapping${preview.changedCount === 1 ? '' : 's'} can be applied across ${preview.tableCount} table${preview.tableCount === 1 ? '' : 's'}.`
      });
    },
    onError: (error) => notifications.show({
      color: 'red',
      title: 'Could not build bulk mapping preview',
      message: error instanceof Error ? error.message : 'Unexpected bulk field analysis error'
    })
  });

  const previewMutation = useMutation({
    mutationFn: async ({ field, value }: { field: FieldView; value: string }) => {
      if (!field.rule.maskFunction) throw new Error('Choose a masking function first.');
      if (!value.trim()) throw new Error('Enter a sample value to preview.');
      return apiPost<MaskPreview>('/api/policies/preview', {
        function: field.rule.maskFunction,
        value,
        param1: field.rule.maskParam1 || '',
        param2: field.rule.maskParam2 || '',
        salt: field.rule.dependencyGroup || `${selectedApplication?.dataSourceName}.${selectedApplication?.schema}.${effectiveTable}.${field.column}`
      });
    },
    onSuccess: (result, variables) => setPreviewResults((current) => ({ ...current, [normalize(variables.field.column)]: result })),
    onError: (error) => notifications.show({
      color: 'red',
      title: 'Mask preview failed',
      message: error instanceof Error ? error.message : 'Unexpected preview error'
    })
  });

  const saveMutation = useMutation({
    mutationFn: async () => {
      if (!selectedApplication) throw new Error('Choose an application first.');
      const invalidSubfield = tableRules.find((rule) => rule.fieldPath && !validFieldPath(rule.fieldPath));
      if (invalidSubfield) throw new Error(`${invalidSubfield.column} has an invalid structured subfield path. Use JSONPath beginning with $ or XPath beginning with /.`);
      const subfieldKeys = tableRules.filter((rule) => rule.fieldPath).map((rule) => `${normalize(rule.column)}|${normalize(rule.fieldPath)}`);
      if (new Set(subfieldKeys).size !== subfieldKeys.length) throw new Error('Structured subfield paths must be unique within each column.');
      const unsafeLinkedRule = tableRules.find((rule) => rule.dependencyGroup
        && ['MASK', 'LOOKUP'].includes(rule.executionAction || '')
        && rule.maskFunction
        && !DETERMINISTIC_LINK_FUNCTIONS.has(rule.maskFunction));
      if (unsafeLinkedRule) {
        throw new Error(`${unsafeLinkedRule.column} is linked to another application. Choose a deterministic masking function before saving.`);
      }
      const incompleteAction = tableRules.find((rule) => (rule.executionAction === 'MASK' && !rule.maskFunction)
        || (rule.executionAction === 'GENERATE' && !rule.generator)
        || (rule.executionAction === 'LOOKUP'
          && (!LOOKUP_MASK_FUNCTIONS.has(rule.maskFunction || '') || !String(rule.maskParam1 || '').trim())));
      if (incompleteAction) {
        throw new Error(`${incompleteAction.column} has an incomplete ${incompleteAction.executionAction} action. Choose a compatible function or generator and provide its required parameters first.`);
      }
      const persisted: PersistedFinding[] = [];
      for (const rule of tableRules) {
        if (rule.fieldPath) continue;
        if (!rule.piiType || !rule.piiStatus) continue;
        const body = {
          status: rule.piiStatus.toUpperCase(),
          suggestedFunction: rule.maskFunction || defaultFunctionForPii(rule.piiType),
          suggestedParam1: rule.maskParam1 || '',
          suggestedParam2: rule.maskParam2 || ''
        };
        if (rule.classificationId) {
          persisted.push(await apiPatch<DiscoveryFinding>(`/api/discovery/classifications/${rule.classificationId}`, body));
        } else {
          persisted.push(await apiPost<DiscoveryFinding>(`/api/discovery/manual/${selectedApplication.dataSourceId}`, {
            schemaName: selectedApplication.schema,
            tableName: effectiveTable,
            columnName: rule.column,
            piiType: rule.piiType,
            ...body
          }));
        }
      }
      return persisted;
    },
    onSuccess: (persisted) => {
      const saved = mergePersistedIds(draftRules, selectedApplication?.id || '', effectiveTable, persisted);
      setDraftRules(saved);
      onSave(saved);
      notifications.show({
        color: 'green',
        title: 'Field intelligence saved',
        message: 'PII decisions, masking rules, generator mappings, and dependency groups are now part of this architecture.'
      });
    },
    onError: (error) => notifications.show({
      color: 'red',
      title: 'Could not save field rules',
      message: error instanceof Error ? error.message : 'Unexpected save error'
    })
  });

  const updateRule = (field: FieldView, patch: Partial<ArchitectureFieldRule>, propagation: RulePropagation = 'NONE') => {
    if (!selectedApplication || readOnly) return;
    setBulkPreview(null);
    setBulkPreviewApplied(false);
    if ((propagation === 'MASK' || propagation === 'LOOKUP') && patch.maskFunction && !DETERMINISTIC_LINK_FUNCTIONS.has(patch.maskFunction)) {
      notifications.show({
        color: 'yellow',
        title: 'Choose a relationship-safe mask',
        message: 'Connected columns must use a deterministic function so the same business key remains aligned in every application.'
      });
      return;
    }
    setDraftRules((current) => {
      const endpoint = endpointKey(selectedApplication.id, effectiveTable, field.column);
      const component = propagation !== 'NONE' ? connectedFieldKeys(endpoint, crossLinks) : new Set([endpoint]);
      let next = current;
      component.forEach((key) => {
        const target = decodeEndpoint(key);
        if (!target) return;
        const targetApplication = applications.find((application) => normalize(application.id) === normalize(target.sliceId));
        const targetSliceId = targetApplication?.id || target.sliceId;
        const targetTable = targetApplication?.tables.find((table) => normalize(table) === normalize(target.table)) || target.table;
        const relationship = dependencyFor(targetSliceId, targetTable, target.column, crossLinks);
        const actionPatch = key === endpoint
          ? { ...patch, recommendationSource: 'MANUAL' as const }
          : { ...propagatedActionPatch(patch, propagation), recommendationSource: 'RELATIONSHIP' as const };
        next = upsertRule(next, {
          id: ruleId(targetSliceId, targetTable, target.column),
          sliceId: targetSliceId,
          table: targetTable,
          column: target.column,
          ...relationship,
          ...actionPatch,
          updatedAt: new Date().toISOString()
        });
      });
      return next;
    });
  };

  const chooseExecutionAction = (field: FieldView, action: NonNullable<ArchitectureFieldRule['executionAction']>) => {
    const linked = Boolean(field.rule.dependencyGroup);
    if (action === 'MASK') {
      const maskFunction = relationshipSafeMask(field.rule.maskFunction || defaultFunctionForPii(field.rule.piiType));
      updateRule(field, { executionAction: 'MASK', maskFunction, generator: null, generatorParam1: null, generatorParam2: null }, linked ? 'MASK' : 'NONE');
      return;
    }
    if (action === 'GENERATE') {
      updateRule(field, { executionAction: 'GENERATE', maskFunction: null, maskParam1: null, maskParam2: null }, linked ? 'GENERATE' : 'NONE');
      return;
    }
    if (action === 'LOOKUP') {
      updateRule(field, { executionAction: 'LOOKUP', maskFunction: LOOKUP_MASK_FUNCTIONS.has(field.rule.maskFunction || '') ? field.rule.maskFunction : 'DIRECT_LOOKUP', generator: null, generatorParam1: null, generatorParam2: null }, linked ? 'LOOKUP' : 'NONE');
      return;
    }
    if (action === 'PASSTHROUGH') {
      updateRule(field, { executionAction: 'PASSTHROUGH', maskFunction: null, maskParam1: null, maskParam2: null, generator: null, generatorParam1: null, generatorParam2: null }, linked ? 'PASSTHROUGH' : 'NONE');
      return;
    }
    updateRule(field, { executionAction: action });
  };

  const updateSubfieldRule = (id: string, patch: Partial<ArchitectureFieldRule>) => {
    if (readOnly) return;
    setBulkPreview(null);
    setBulkPreviewApplied(false);
    setDraftRules((current) => current.map((rule) => rule.id === id
      ? { ...rule, ...patch, recommendationSource: 'MANUAL', updatedAt: new Date().toISOString() }
      : rule));
  };

  const addSubfieldRule = (field: FieldView) => {
    if (!selectedApplication || readOnly) return;
    setBulkPreview(null);
    setBulkPreviewApplied(false);
    const id = `${ruleId(selectedApplication.id, effectiveTable, field.column)}:path:${Date.now()}`;
    setDraftRules((current) => [...current, {
      ...field.rule,
      id,
      classificationId: null,
      fieldPath: '$.',
      piiType: null,
      piiStatus: null,
      maskFunction: null,
      generator: null,
      executionAction: 'PASSTHROUGH',
      recommendationSource: 'MANUAL',
      updatedAt: new Date().toISOString()
    }]);
  };

  const switchApplication = (sliceId: string | null) => {
    const application = applications.find((candidate) => normalize(candidate.id) === normalize(sliceId));
    setSelectedSliceId(sliceId || '');
    setSelectedTable(application?.tables[0] || '');
    setExpandedField(null);
    setSearch('');
    setBulkPreview(null);
    setBulkPreviewApplied(false);
  };

  return (
    <Modal
      opened={opened}
      onClose={onClose}
      fullScreen
      title={null}
      padding={0}
      classNames={{ content: 'entity-field-workspace-modal', body: 'entity-field-workspace-modal-body' }}
    >
      <div className="entity-field-workspace">
        <header className="entity-field-workspace-head">
          <div>
            <Group gap="xs">
              <Text fw={850} size="lg">Field intelligence</Text>
              <Badge variant="light" color={readOnly ? 'green' : 'blue'}>{readOnly ? 'READ ONLY' : 'EDITABLE'}</Badge>
            </Group>
            <Text size="sm" c="dimmed">Profile real values, govern PII, and keep masking and generation consistent across every connected application.</Text>
          </div>
          <Group gap="sm">
            {!readOnly ? <Button
              variant="light"
              leftSection={<IconSparkles size={16} />}
              loading={analysisMutation.isPending}
              disabled={!selectedApplication || !effectiveTable}
              onClick={() => analysisMutation.mutate()}
            >Analyze live samples</Button> : null}
            {!readOnly ? <Button
              leftSection={<IconShieldCheck size={16} />}
              loading={saveMutation.isPending}
              disabled={!selectedApplication || !effectiveTable}
              onClick={() => saveMutation.mutate()}
            >Save rules</Button> : null}
            <Button variant="default" onClick={onClose}>Close</Button>
          </Group>
        </header>

        <section className="entity-field-workspace-context">
          <ArchitectureSearchChoice
            label="Application"
            options={applications.map((application) => ({
              value: application.id,
              label: application.label,
              description: `${application.dataSourceName} · ${application.schema} · ${application.tables.length} table${application.tables.length === 1 ? '' : 's'}`,
              keywords: `${application.dataSourceName} ${application.schema}`
            }))}
            value={selectedApplication?.id || null}
            onChange={switchApplication}
            modalTitle="Choose field-intelligence application"
            searchPlaceholder="Search applications, databases, or schemas"
            emptyMessage="No applications match your search."
          />
          <ArchitectureSearchChoice
            label="Table"
            options={(selectedApplication?.tables || []).map((table) => ({
              value: table,
              label: table,
              description: selectedApplication ? `${selectedApplication.dataSourceName} · ${selectedApplication.schema}` : undefined
            }))}
            value={effectiveTable || null}
            disabled={!selectedApplication}
            modalTitle={`Choose table${selectedApplication ? ` for ${selectedApplication.label}` : ''}`}
            searchPlaceholder="Search architecture tables"
            emptyMessage="No tables match your search."
            onChange={(value) => {
              setSelectedTable(value || '');
              setExpandedField(null);
              setSearch('');
              setBulkPreview(null);
              setBulkPreviewApplied(false);
            }}
          />
          <TextInput label="Find field" placeholder="Column, PII type, mask, or generator" value={search} onChange={(event) => setSearch(event.currentTarget.value)} />
          <div className="entity-field-workspace-metrics">
            <div><small>FIELDS</small><b>{fieldViews.length}</b></div>
            <div><small>APPROVED PII</small><b>{approvedCount}</b></div>
            <div><small>LINKED FIELDS</small><b>{linkedCount}</b></div>
          </div>
        </section>

        {!readOnly ? <section className="entity-field-bulk">
          <div className="entity-field-bulk-copy">
            <Group gap="xs">
              <IconSparkles size={17} />
              <Text fw={800} size="sm">Bulk field defaults</Text>
              <Badge variant="light" color="violet">PREVIEW FIRST</Badge>
            </Group>
            <Text size="xs" c="dimmed">Profile the selected scope and replace its scalar column actions. Enable manual exceptions only when specific reviewed mappings must remain unchanged.</Text>
          </div>
          <Select
            label="Default action"
            data={[
              { value: 'GENERATE', label: 'Generate from profile' },
              { value: 'MASK', label: 'Mask discovered PII' },
              { value: 'PASSTHROUGH', label: 'Passthrough source values' }
            ]}
            value={bulkAction}
            allowDeselect={false}
            onChange={(value) => {
              setBulkAction((value || 'GENERATE') as BulkFieldAction);
              setBulkPreview(null);
              setBulkPreviewApplied(false);
            }}
          />
          <Select
            label="Apply scope"
            data={[
              { value: 'CURRENT_TABLE', label: 'Current table' },
              { value: 'ALL_ARCHITECTURE', label: 'All architecture tables' }
            ]}
            value={bulkScope}
            allowDeselect={false}
            onChange={(value) => {
              setBulkScope((value || 'CURRENT_TABLE') as BulkFieldScope);
              setBulkPreview(null);
              setBulkPreviewApplied(false);
            }}
          />
          <Checkbox
            className="entity-field-bulk-preserve"
            label="Keep manual exceptions"
            description="Off by default. Turn on only when reviewed MANUAL mappings must not be overridden."
            checked={preserveManualRules}
            onChange={(event) => {
              setPreserveManualRules(event.currentTarget.checked);
              setBulkPreview(null);
              setBulkPreviewApplied(false);
            }}
          />
          <Button
            variant="light"
            leftSection={<IconDatabaseSearch size={16} />}
            loading={bulkPreviewMutation.isPending}
            disabled={!selectedApplication || !effectiveTable || (bulkAction === 'GENERATE' && generatorsQuery.isPending)}
            onClick={() => bulkPreviewMutation.mutate({
              action: bulkAction,
              scope: bulkScope,
              preserveManual: preserveManualRules,
              baseRules: draftRules
            })}
          >Analyze override</Button>
          {bulkPreview ? <div className={`entity-field-bulk-preview${bulkPreview.blockingIssues.length ? ' has-blockers' : ''}${bulkPreviewApplied ? ' is-applied' : ''}`}>
            <div className="entity-field-bulk-preview-summary">
              <span><b>{bulkPreview.changedCount}</b><small>CHANGES</small></span>
              <span><b>{bulkPreview.tableCount}</b><small>TABLES</small></span>
              <span><b>{bulkPreview.linkedCount}</b><small>LINKED FIELDS</small></span>
              <span><b>{bulkPreview.preservedManualCount}</b><small>MANUAL KEPT</small></span>
            </div>
            <div className="entity-field-bulk-preview-message">
              <Text fw={750} size="sm">{bulkPreviewApplied ? 'Default override applied to this draft' : bulkPreview.blockingIssues.length ? 'Resolve linked-key conflicts' : 'Override is ready to apply'}</Text>
              {bulkPreview.blockingIssues.length ? <Text size="xs" c="red">{bulkPreview.blockingIssues.slice(0, 3).join(' ')}</Text>
                  : bulkPreview.unresolved.length ? <Text size="xs" c="yellow.8">{bulkPreview.unresolved.length} independent field{bulkPreview.unresolved.length === 1 ? '' : 's'} had no safe recommendation and will remain unchanged: {bulkPreview.unresolved.slice(0, 4).join(', ')}{bulkPreview.unresolved.length > 4 ? '...' : ''}</Text>
                  : <Text size="xs" c="dimmed">Every selected scalar field has a governed action; linked keys use one relationship-safe mapping.</Text>}
            </div>
            <Button
              size="xs"
              color={bulkPreviewApplied ? 'green' : 'blue'}
              disabled={bulkPreviewApplied || bulkPreview.changedCount === 0 || bulkPreview.blockingIssues.length > 0}
              onClick={() => {
                setDraftRules(bulkPreview.rules);
                setBulkPreviewApplied(true);
                notifications.show({
                  color: 'green',
                  title: 'Bulk defaults applied',
                  message: `${bulkPreview.changedCount} mapping${bulkPreview.changedCount === 1 ? '' : 's'} are in the draft. Save field intelligence to keep them.`
                });
              }}
            >Override {bulkPreview.changedCount} mappings</Button>
          </div> : null}
        </section> : null}

        {!readOnly && selectedApplication && effectiveTable && <Group px="md" py="xs">
          <AddressGroupBuilder columns={fieldViews.filter(field=>!field.rule.dependencyGroup).map(field=>field.column)} disabled={columnQuery.isPending || Boolean(columnQuery.error)} context={`Configure address outputs for ${effectiveTable}. Relationship keys are excluded. Save field intelligence after applying.`} onApply={({options,columns})=>{
            if(!selectedApplication || readOnly) return;
            const targets=fieldViews.filter(field=>Object.hasOwn(columns,field.column));
            if(targets.some(field=>field.rule.dependencyGroup)) throw new Error('Relationship keys cannot be changed by this address group.');
            setBulkPreview(null);setBulkPreviewApplied(false);
            setDraftRules(current=>targets.reduce((next,field)=>upsertRule(next,{
              ...field.rule, id:ruleId(selectedApplication.id,effectiveTable,field.column), sliceId:selectedApplication.id, table:effectiveTable, column:field.column,
              executionAction:'MASK', maskFunction:'ADDRESS_IN', maskParam1:columns[field.column], maskParam2:options,
              generator:null,generatorParam1:null,generatorParam2:null,recommendationSource:'MANUAL',updatedAt:new Date().toISOString()
            }),current));
          }}/>
        </Group>}
        <section className="entity-field-workspace-content">
          {columnQuery.isPending || reviewQuery.isPending ? (
            <div className="entity-field-workspace-state"><Loader size="sm" /><Text size="sm">Loading field metadata...</Text></div>
          ) : columnQuery.error ? (
            <div className="entity-field-workspace-state is-error"><Text fw={700}>Columns could not be loaded</Text><Text size="sm">{columnQuery.error instanceof Error ? columnQuery.error.message : 'Unexpected metadata error'}</Text></div>
          ) : !visibleFields.length ? (
            <div className="entity-field-workspace-state"><IconDatabaseSearch size={30} /><Text fw={700}>No matching fields</Text><Text c="dimmed" size="sm">Clear the search or choose a table with columns.</Text></div>
          ) : (
            <div className="entity-field-list">
              {visibleFields.map((field) => {
                const key = normalize(field.column);
                const expanded = expandedField === key;
                const approved = normalize(field.rule.piiStatus) === 'approved';
                const rejected = normalize(field.rule.piiStatus) === 'rejected';
                const linkedEndpoints = field.rule.dependencyGroup ? connectedFieldKeys(
                  endpointKey(field.rule.sliceId, field.rule.table, field.rule.column),
                  crossLinks
                ).size : 1;
                const maskCatalog = maskingCatalogItems(maskFunctionsQuery.data || [], field.dataType);
                const maskingRestriction = field.rule.executionAction === 'LOOKUP'
                  ? [...LOOKUP_MASK_FUNCTIONS]
                  : field.rule.dependencyGroup ? [...DETERMINISTIC_LINK_FUNCTIONS] : undefined;
                const sample = previewValues[key] ?? field.review?.sampleValue ?? '';
                const preview = previewResults[key];
                const subfieldRules = draftRules.filter((rule) => normalize(rule.sliceId) === normalize(field.rule.sliceId)
                  && normalize(rule.table) === normalize(field.rule.table)
                  && normalize(rule.column) === normalize(field.column)
                  && Boolean(rule.fieldPath));
                return (
                  <article className={`entity-field-row${expanded ? ' is-expanded' : ''}`} key={field.column}>
                    <div className="entity-field-row-summary">
                      <button className="entity-field-expand" type="button" onClick={() => setExpandedField(expanded ? null : key)} aria-label={`${expanded ? 'Collapse' : 'Configure'} ${field.column}`}>
                        {expanded ? <IconChevronDown size={17} /> : <IconChevronRight size={17} />}
                      </button>
                      <div className="entity-field-identity">
                        <b>{field.column}</b>
                        <small>{field.dataType}{field.nullable === false ? ' · required' : ''}</small>
                      </div>
                      <div className="entity-field-classification">
                        {field.rule.piiType ? <Badge variant="light" color={approved ? 'green' : rejected ? 'gray' : 'yellow'}>{field.rule.piiType}</Badge> : <Badge variant="light" color="gray">NOT CLASSIFIED</Badge>}
                        {field.rule.confidence ? <span>{Math.round(field.rule.confidence * (field.rule.confidence <= 1 ? 100 : 1))}% evidence</span> : null}
                      </div>
                      <div className="entity-field-rule-summary">
                        <span><b>{inferExecutionAction(field.rule)}</b><small>Provision action</small></span>
                        <span><b>{field.rule.maskFunction || 'No mask'}</b><small>Masking</small></span>
                        <span><b>{field.rule.generator || 'Not mapped'}</b><small>Generation</small></span>
                      </div>
                      <div className="entity-field-dependency">
                        {field.rule.dependencyGroup ? <Badge leftSection={<IconGitBranch size={11} />} variant="light" color="violet">{field.rule.dependencyRole || 'LINKED'} · {linkedEndpoints} fields</Badge> : <Text size="xs" c="dimmed">Independent</Text>}
                      </div>
                      <Group gap={4} wrap="nowrap">
                        <Tooltip label="Approve as PII"><ActionIcon
                          color="green"
                          variant={approved ? 'filled' : 'light'}
                          disabled={readOnly}
                          aria-label={`Approve ${field.column} as PII`}
                          onClick={() => updateRule(field, {
                            piiStatus: 'APPROVED',
                            piiType: field.rule.piiType || field.review?.piiType || 'MANUAL_PII',
                            executionAction: 'MASK',
                            generator: null,
                            generatorParam1: null,
                            generatorParam2: null,
                            maskFunction: field.rule.maskFunction || (field.rule.dependencyGroup
                              ? 'FORMAT_PRESERVE'
                              : defaultFunctionForPii(field.rule.piiType || field.review?.piiType))
                          }, field.rule.dependencyGroup ? 'MASK' : 'NONE')}
                        ><IconCheck size={15} /></ActionIcon></Tooltip>
                        <Tooltip label="Mark not PII"><ActionIcon
                          color="red"
                          variant={rejected ? 'filled' : 'light'}
                          disabled={readOnly}
                          aria-label={`Reject ${field.column} as PII`}
                          onClick={() => updateRule(field, { piiStatus: 'REJECTED' })}
                        ><IconX size={15} /></ActionIcon></Tooltip>
                      </Group>
                    </div>

                    {expanded ? <div className="entity-field-row-details">
                      <section>
                        <Group justify="space-between" mb="xs"><div><Text fw={750} size="sm">Provision action</Text><Text size="xs" c="dimmed">This explicit action tells provisioning whether to copy, mask, generate, look up, or suppress the value.</Text></div></Group>
                        <div className="entity-field-control-grid">
                          <Select
                            label="Execution action"
                            data={EXECUTION_ACTIONS}
                            value={inferExecutionAction(field.rule)}
                            disabled={readOnly}
                            searchable
                            allowDeselect={false}
                            nothingFoundMessage="No provision actions match your search"
                            onChange={(value) => chooseExecutionAction(field, (value || 'PASSTHROUGH') as NonNullable<ArchitectureFieldRule['executionAction']>)}
                          />
                        </div>
                      </section>
                      <section>
                        <Group justify="space-between" mb="xs"><div><Text fw={750} size="sm">PII and masking</Text><Text size="xs" c="dimmed">Linked columns receive the same deterministic mask and semantic dependency group.</Text></div>{field.rule.recommendationSource ? <Badge variant="outline">{field.rule.recommendationSource}</Badge> : null}</Group>
                        <div className="entity-field-control-grid">
                          <ArchitectureSearchChoice
                            label="PII type"
                            options={piiTypeOptions}
                            value={field.rule.piiType || null}
                            disabled={readOnly}
                            clearable
                            modalTitle={`Choose PII type for ${field.column}`}
                            searchPlaceholder="Search PII types"
                            emptyMessage="No PII types match your search."
                            onChange={(value) => updateRule(field, {
                              piiType: value,
                              piiStatus: value ? field.rule.piiStatus || 'SUGGESTED' : null,
                              maskFunction: value && (field.rule.executionAction === 'MASK' || !field.rule.dependencyGroup)
                                ? field.rule.maskFunction || (field.rule.dependencyGroup ? 'FORMAT_PRESERVE' : defaultFunctionForPii(value))
                                : field.rule.maskFunction,
                              recommendationSource: value ? field.rule.recommendationSource || 'MANUAL' : null
                            })}
                          />
                          {['MASK', 'LOOKUP'].includes(field.rule.executionAction || '') ? <FieldRuleBrowser
                            kind="MASK"
                            availableColumns={fieldViews.map(candidate=>candidate.column)}
                            column={field.column}
                            dataType={field.dataType}
                            fallbackItems={maskCatalog}
                            registryPending={maskFunctionsQuery.isPending}
                            registryError={maskFunctionsQuery.isError}
                            restrictedTo={maskingRestriction}
                            contextNote={field.rule.dependencyGroup ? `This is a linked key. Applying this mask updates ${linkedEndpoints} connected fields in the same identity domain.` : undefined}
                            value={field.rule.maskFunction || null}
                            param1={field.rule.maskParam1}
                            param2={field.rule.maskParam2}
                            disabled={readOnly}
                            onApply={(selection) => updateRule(field, {
                              maskFunction: selection.name,
                              maskParam1: selection.param1,
                              maskParam2: selection.param2,
                              executionAction: selection.name ? (field.rule.executionAction === 'LOOKUP' ? 'LOOKUP' : 'MASK') : field.rule.executionAction,
                              recommendationSource: selection.name ? 'MANUAL' : field.rule.recommendationSource
                            }, field.rule.dependencyGroup ? (field.rule.executionAction === 'LOOKUP' ? 'LOOKUP' : 'MASK') : 'NONE')}
                          /> : null}
                        </div>
                        {field.rule.dependencyGroup && field.rule.maskFunction && !DETERMINISTIC_LINK_FUNCTIONS.has(field.rule.maskFunction) ? <Text className="entity-field-warning" size="xs">This linked field uses a function that may not produce an identical token in every system. Prefer FORMAT_PRESERVE, CHARACTER_MAP, HASH_LOOKUP, or DIRECT_LOOKUP for cross-application identity keys.</Text> : null}
                        {['MASK', 'LOOKUP'].includes(field.rule.executionAction || '') ? <><Divider my="sm" />
                        <div className="entity-field-preview">
                          <TextInput label="Safe preview value" value={sample} onChange={(event) => {
                            const value = event.currentTarget.value;
                            setPreviewValues((current) => ({ ...current, [key]: value }));
                          }} />
                          <Button variant="light" leftSection={<IconEye size={15} />} loading={previewMutation.isPending && previewMutation.variables?.field.column === field.column} disabled={!field.rule.maskFunction || !sample.trim()} onClick={() => previewMutation.mutate({ field, value: sample })}>Preview</Button>
                          <div><small>MASKED RESULT</small><b>{preview?.masked ?? 'Run preview'}</b></div>
                        </div></> : null}
                      </section>

                      {field.rule.executionAction === 'GENERATE' ? <section>
                        <Group justify="space-between" mb="xs"><div><Text fw={750} size="sm">Synthetic generation</Text><Text size="xs" c="dimmed">Live profiling recommends data shape; relationship keys use parent lookup to preserve RI.</Text></div>{field.rule.confidence ? <Badge color={confidencePercent(field.rule.confidence) >= 90 ? 'green' : 'yellow'} variant="light">{confidencePercent(field.rule.confidence)}% confidence</Badge> : null}</Group>
                        <div className="entity-field-control-grid is-generation">
                          <FieldRuleBrowser
                            kind="GENERATE"
                            column={field.column}
                            dataType={field.dataType}
                            fallbackItems={generatorCatalog}
                            generatorSpecs={generatorsQuery.data}
                            availableColumns={fieldViews.map((candidate) => candidate.column)}
                            registryPending={generatorsQuery.isPending}
                            registryError={generatorsQuery.isError}
                            contextNote={field.rule.dependencyGroup ? `This is a linked key. Applying a generator propagates a governed mapping across ${linkedEndpoints} connected fields.` : undefined}
                            value={field.rule.generator || null}
                            param1={field.rule.generatorParam1}
                            param2={field.rule.generatorParam2}
                            disabled={readOnly}
                            onApply={(selection) => updateRule(field, {
                              generator: selection.name,
                              generatorParam1: selection.param1,
                              generatorParam2: selection.param2,
                              executionAction: selection.name ? 'GENERATE' : field.rule.executionAction,
                              recommendationSource: selection.name ? 'MANUAL' : field.rule.recommendationSource,
                              confidence: selection.name ? null : field.rule.confidence
                            }, field.rule.dependencyGroup ? 'GENERATE' : 'NONE')}
                          />
                        </div>
                        {field.rule.dependencyGroup ? <div className="entity-field-ri-note"><IconGitBranch size={16} /><div><b>Connected key domain</b><small>An explicit MASK or GENERATE choice is propagated to every connected key. Until configured, linked fields remain PASSTHROUGH.</small></div></div> : null}
                      </section> : null}
                      <section className="entity-field-subfields">
                        <Group justify="space-between" mb="xs"><div><Text fw={750} size="sm">Structured subfields</Text><Text size="xs" c="dimmed">Create independent rules for JSON/XML paths without classifying the complete parent column.</Text></div>{!readOnly ? <Button size="xs" variant="light" onClick={() => addSubfieldRule(field)}>Add subfield</Button> : null}</Group>
                        {subfieldRules.map((rule) => <div className="entity-field-subfield-rule" key={rule.id}>
                          <TextInput label="JSONPath / XPath" value={rule.fieldPath || ''} disabled={readOnly} placeholder="$.field or /root/field" onChange={(event) => updateSubfieldRule(rule.id, { fieldPath: event.currentTarget.value || null })} />
                          <Select searchable allowDeselect={false} nothingFoundMessage="No provision actions match your search" label="Execution action" data={EXECUTION_ACTIONS} value={inferExecutionAction(rule)} disabled={readOnly} onChange={(value) => {
                            const action = (value || 'PASSTHROUGH') as NonNullable<ArchitectureFieldRule['executionAction']>;
                            updateSubfieldRule(rule.id, action === 'LOOKUP'
                              ? { executionAction: action, maskFunction: LOOKUP_MASK_FUNCTIONS.has(rule.maskFunction || '') ? rule.maskFunction : 'DIRECT_LOOKUP', generator: null, generatorParam1: null, generatorParam2: null }
                              : action === 'GENERATE'
                                ? { executionAction: action, maskFunction: null, maskParam1: null, maskParam2: null }
                                : action === 'MASK'
                                  ? { executionAction: action, generator: null, generatorParam1: null, generatorParam2: null }
                                  : { executionAction: action, maskFunction: null, maskParam1: null, maskParam2: null, generator: null, generatorParam1: null, generatorParam2: null });
                          }} />
                          <ArchitectureSearchChoice label="PII type" options={piiTypeOptions} value={rule.piiType || null} disabled={readOnly} clearable modalTitle={`Choose PII type for ${field.column} ${rule.fieldPath || 'subfield'}`} searchPlaceholder="Search PII types" emptyMessage="No PII types match your search." onChange={(value) => updateSubfieldRule(rule.id, { piiType: value, piiStatus: value ? 'APPROVED' : null })} />
                          {['MASK', 'LOOKUP'].includes(rule.executionAction || '') ? <FieldRuleBrowser kind="MASK" column={`${field.column} ${rule.fieldPath || 'subfield'}`} dataType="" contextNote="This rule applies only to the selected JSON/XML path. Verify the subfield value type; the parent column type is not its scalar type." fallbackItems={maskingCatalogItems(maskFunctionsQuery.data || [], '')} registryPending={maskFunctionsQuery.isPending} registryError={maskFunctionsQuery.isError} restrictedTo={rule.executionAction === 'LOOKUP' ? [...LOOKUP_MASK_FUNCTIONS] : undefined} value={rule.maskFunction || null} param1={rule.maskParam1} param2={rule.maskParam2} disabled={readOnly} onApply={(selection) => updateSubfieldRule(rule.id, { maskFunction: selection.name, maskParam1: selection.param1, maskParam2: selection.param2, executionAction: selection.name ? (rule.executionAction === 'LOOKUP' ? 'LOOKUP' : 'MASK') : rule.executionAction })} /> : null}
                          {rule.executionAction === 'GENERATE' ? <FieldRuleBrowser kind="GENERATE" column={`${field.column} ${rule.fieldPath || 'subfield'}`} dataType="" contextNote="This rule applies only to the selected JSON/XML path. Verify the subfield value type; the parent column type is not its scalar type." fallbackItems={generatorCatalog} generatorSpecs={generatorsQuery.data} registryPending={generatorsQuery.isPending} registryError={generatorsQuery.isError} value={rule.generator || null} param1={rule.generatorParam1} param2={rule.generatorParam2} disabled={readOnly} onApply={(selection) => updateSubfieldRule(rule.id, { generator: selection.name, generatorParam1: selection.param1, generatorParam2: selection.param2, executionAction: selection.name ? 'GENERATE' : rule.executionAction })} /> : null}
                          {!readOnly ? <ActionIcon color="red" variant="subtle" aria-label={`Remove subfield ${rule.fieldPath || ''}`} onClick={() => setDraftRules((current) => current.filter((candidate) => candidate.id !== rule.id))}><IconX size={15} /></ActionIcon> : null}
                        </div>)}
                        {!subfieldRules.length ? <Text size="xs" c="dimmed">No subfield-specific rules. The column-level action applies to the complete value.</Text> : null}
                      </section>
                    </div> : null}
                  </article>
                );
              })}
            </div>
          )}
        </section>

        <footer className="entity-field-workspace-footer">
          <Text size="xs" c="dimmed">Recommendations are evidence-based, not blind guesses: discovery inspects sampled values, profiling evaluates data distributions, and relationship mappings override child-key generation to preserve RI.</Text>
          <Group gap="sm">
            <Button variant="default" leftSection={<IconRefresh size={15} />} onClick={() => {
              setDraftRules(normalizeLegacyLinkedRules(rules));
              setPreviewResults({});
            }} disabled={readOnly}>Discard unsaved</Button>
            {!readOnly ? <Button loading={saveMutation.isPending} onClick={() => saveMutation.mutate()}>Save field intelligence</Button> : null}
          </Group>
        </footer>
      </div>
    </Modal>
  );
}

async function buildBulkFieldPreview(input: {
  action: BulkFieldAction;
  scope: BulkFieldScope;
  preserveManual: boolean;
  baseRules: ArchitectureFieldRule[];
  applications: LoadedApplication[];
  selectedApplication: LoadedApplication | null;
  selectedTable: string;
  crossLinks: CrossDatabaseLink[];
  generators: GeneratorSpec[];
}): Promise<BulkFieldPreview> {
  const {
    action,
    scope,
    preserveManual,
    baseRules,
    applications,
    selectedApplication,
    selectedTable,
    crossLinks,
    generators
  } = input;
  if (!selectedApplication || !selectedTable) throw new Error('Choose an application and table first.');

  const activeLinks = crossLinks.filter(activeKeyDomainLink);
  const initialTables = scope === 'ALL_ARCHITECTURE'
    ? applications.flatMap((application) => application.tables.map((table) => ({ application, table })))
    : [{ application: selectedApplication, table: selectedTable }];
  const initialTableKeys = new Set(initialTables.map(({ application, table }) => bulkTableKey(application.id, table)));
  const components = relationshipComponents(activeLinks);
  const relevantComponents = components.filter((component) => component.some((endpoint) => {
    const decoded = decodeEndpoint(endpoint);
    return decoded ? initialTableKeys.has(bulkTableKey(decoded.sliceId, decoded.table)) : false;
  }));
  const linkedEndpointKeys = new Set(relevantComponents.flat());
  const targetByTable = new Map<string, BulkTableTarget>();
  const blockingIssues: string[] = [];

  const addTarget = (application: LoadedApplication, table: string, wholeTable: boolean, endpointColumn?: string) => {
    const key = bulkTableKey(application.id, table);
    const current = targetByTable.get(key) || { application, table, wholeTable: false, endpointColumns: new Set<string>() };
    current.wholeTable ||= wholeTable;
    if (endpointColumn) current.endpointColumns.add(normalize(endpointColumn));
    targetByTable.set(key, current);
  };
  initialTables.forEach(({ application, table }) => addTarget(application, table, true));
  linkedEndpointKeys.forEach((endpoint) => {
    const decoded = decodeEndpoint(endpoint);
    const application = applications.find((candidate) => normalize(candidate.id) === normalize(decoded?.sliceId));
    const table = application?.tables.find((candidate) => normalize(candidate) === normalize(decoded?.table));
    if (!decoded || !application || !table) {
      blockingIssues.push(`Relationship endpoint ${bulkEndpointLabel(endpoint)} is not part of the selected architecture.`);
      return;
    }
    addTarget(application, table, initialTableKeys.has(bulkTableKey(application.id, table)), decoded.column);
  });

  const supportedGenerators = new Set(generators.flatMap((generator) => {
    const name = String(generator.name || generator.id || '').trim();
    return name ? [name.toUpperCase()] : [];
  }));
  if (action === 'GENERATE' && supportedGenerators.size === 0) {
    throw new Error('The governed generator catalog is unavailable. Reload the catalog before applying generation defaults.');
  }

  const evidenceByEndpoint = new Map<string, BulkColumnEvidence>();
  for (const target of targetByTable.values()) {
    const columns = await fetchColumns(target.application.dataSourceId, target.application.schema, target.table);
    let findings: DiscoveryFinding[] = [];
    let profile: ProfileResponse = {};
    if (action === 'MASK') {
      findings = await apiPost<DiscoveryFinding[]>(
        `/api/discovery/scan/${target.application.dataSourceId}?schema=${encodeURIComponent(target.application.schema)}`,
        { piiTypes: [], tableNames: [target.table] }
      );
    } else if (action === 'GENERATE') {
      profile = await apiPost<ProfileResponse>('/api/synthetic/profile', {
        dataSourceId: target.application.dataSourceId,
        schema: target.application.schema,
        table: target.table,
        bankingSafeProfile: true
      });
    }
    const findingByColumn = new Map(findings
      .filter((finding) => normalize(finding.tableName) === normalize(target.table))
      .map((finding) => [normalize(finding.columnName), finding]));
    const recommendationByColumn = new Map((profile.columns || [])
      .filter((column) => column.name)
      .map((column) => [normalize(column.name), column]));
    columns.filter((column) => target.wholeTable || target.endpointColumns.has(normalize(column.column))).forEach((column) => {
      const endpoint = endpointKey(target.application.id, target.table, column.column);
      evidenceByEndpoint.set(endpoint, {
        application: target.application,
        table: target.table,
        column,
        finding: findingByColumn.get(normalize(column.column)),
        recommendation: recommendationByColumn.get(normalize(column.column))
      });
    });
  }
  linkedEndpointKeys.forEach((endpoint) => {
    if (!evidenceByEndpoint.has(endpoint)) {
      blockingIssues.push(`Column metadata is unavailable for linked field ${bulkEndpointLabel(endpoint)}.`);
    }
  });

  let proposedRules = [...baseRules];
  const protectedManualKeys = new Set<string>();
  const preservedManualKeys = new Set<string>();
  const structuredMaskReviews = new Set<string>();
  const now = new Date().toISOString();
  evidenceByEndpoint.forEach((evidence, endpoint) => {
    const existing = scalarRuleForEndpoint(proposedRules, endpoint);
    if (preserveManual && normalize(existing?.recommendationSource) === 'manual') {
      protectedManualKeys.add(endpoint);
      preservedManualKeys.add(endpoint);
      return;
    }
    const relationship = dependencyFor(evidence.application.id, evidence.table, evidence.column.column, activeLinks);
    const structuredReview = structuredFindingRequiresFieldPath(evidence.finding);
    const scalarFinding = structuredReview ? undefined : evidence.finding;
    const common: ArchitectureFieldRule = {
      id: existing?.id || ruleId(evidence.application.id, evidence.table, evidence.column.column),
      sliceId: evidence.application.id,
      table: evidence.table,
      column: evidence.column.column,
      dataType: String(evidence.column.type || evidence.finding?.dataType || evidence.recommendation?.sqlType || existing?.dataType || ''),
      classificationId: scalarFinding?.id || (structuredReview ? null : existing?.classificationId),
      piiType: scalarFinding?.piiType || (structuredReview ? null : existing?.piiType),
      piiStatus: scalarFinding?.status || (structuredReview ? null : existing?.piiStatus) || (scalarFinding?.piiType ? 'SUGGESTED' : null),
      ...relationship,
      updatedAt: now
    };
    if (action === 'GENERATE') {
      const recommendedGenerator = String(evidence.recommendation?.generator || '').trim();
      const generator = recommendedGenerator && supportedGenerators.has(recommendedGenerator.toUpperCase())
        ? recommendedGenerator
        : String(existing?.generator || '').trim();
      if (!generator) return;
      proposedRules = upsertRule(proposedRules, {
        ...common,
        executionAction: 'GENERATE',
        maskFunction: null,
        maskParam1: null,
        maskParam2: null,
        generator,
        generatorParam1: evidence.recommendation?.param1 ?? existing?.generatorParam1 ?? null,
        generatorParam2: evidence.recommendation?.param2 ?? existing?.generatorParam2 ?? null,
        confidence: evidence.recommendation?.generator ? 0.95 : existing?.confidence,
        recommendationSource: evidence.recommendation?.generator ? 'PROFILE' : existing?.recommendationSource || 'PROFILE'
      });
      return;
    }
    if (action === 'MASK') {
      if (structuredReview) {
        structuredMaskReviews.add(`${evidence.table}.${evidence.column.column} (review nested paths)`);
        proposedRules = upsertRule(proposedRules, {
          ...common,
          executionAction: 'PASSTHROUGH',
          maskFunction: null,
          maskParam1: null,
          maskParam2: null,
          generator: null,
          generatorParam1: null,
          generatorParam2: null,
          recommendationSource: 'DISCOVERY'
        });
        return;
      }
      const piiType = scalarFinding?.piiType || existing?.piiType;
      if (piiType) {
        const suggestedMask = scalarFinding?.suggestedFunction || existing?.maskFunction || defaultFunctionForPii(piiType);
        proposedRules = upsertRule(proposedRules, {
          ...common,
          executionAction: 'MASK',
          maskFunction: relationship.dependencyGroup ? relationshipSafeMask(suggestedMask) : suggestedMask,
          maskParam1: scalarFinding?.suggestedParam1 ?? existing?.maskParam1 ?? null,
          maskParam2: scalarFinding?.suggestedParam2 ?? existing?.maskParam2 ?? null,
          generator: null,
          generatorParam1: null,
          generatorParam2: null,
          confidence: scalarFinding?.confidence ?? existing?.confidence,
          recommendationSource: scalarFinding ? 'DISCOVERY' : existing?.recommendationSource || 'DISCOVERY'
        });
        return;
      }
    }
    proposedRules = upsertRule(proposedRules, {
      ...common,
      executionAction: 'PASSTHROUGH',
      maskFunction: null,
      maskParam1: null,
      maskParam2: null,
      generator: null,
      generatorParam1: null,
      generatorParam2: null,
      recommendationSource: action === 'PASSTHROUGH' ? null : existing?.recommendationSource || 'PROFILE'
    });
  });

  for (const component of relevantComponents) {
    const componentSet = new Set(component);
    const componentLinks = activeLinks.filter((link) => componentSet.has(endpointKey(link.parentSliceId, link.parentTable, link.parentColumn))
      && componentSet.has(endpointKey(link.childSliceId, link.childTable, link.childColumn)));
    const protectedRules = component.flatMap((endpoint) => {
      if (!protectedManualKeys.has(endpoint)) return [];
      const rule = scalarRuleForEndpoint(proposedRules, endpoint);
      return rule ? [{ endpoint, rule }] : [];
    });

    if (action === 'GENERATE') {
      const incompleteManual = protectedRules.find(({ rule }) => rule.executionAction !== 'GENERATE' || !String(rule.generator || '').trim());
      if (incompleteManual) {
        blockingIssues.push(`Manual linked field ${bulkEndpointLabel(incompleteManual.endpoint)} does not provide a generator.`);
        continue;
      }
      const manualSignatures = new Set(protectedRules.map(({ rule }) => generatorRuleSignature(rule)));
      if (manualSignatures.size > 1) {
        blockingIssues.push(`Manual generators conflict inside linked domain ${component.map(bulkEndpointLabel).join(' <-> ')}.`);
        continue;
      }
      const rootEndpoints = relationshipRootEndpoints(component, componentLinks);
      const candidates = component.flatMap((endpoint) => {
        const rule = scalarRuleForEndpoint(proposedRules, endpoint);
        return rule?.executionAction === 'GENERATE' && rule.generator ? [{ endpoint, rule }] : [];
      });
      const canonical = protectedRules[0]
        || rootEndpoints.flatMap((endpoint) => candidates.filter((candidate) => candidate.endpoint === endpoint))[0]
        || candidates[0];
      if (!canonical) {
        blockingIssues.push(`No safe generator was recommended for linked domain ${component.map(bulkEndpointLabel).join(' <-> ')}.`);
        continue;
      }
      const manualConflict = protectedRules.find(({ rule }) => generatorRuleSignature(rule) !== generatorRuleSignature(canonical.rule));
      if (manualConflict) {
        blockingIssues.push(`Manual generator for ${bulkEndpointLabel(manualConflict.endpoint)} conflicts with its linked parent mapping.`);
        continue;
      }
      component.forEach((endpoint) => {
        const evidence = evidenceByEndpoint.get(endpoint);
        if (!evidence) return;
        const relationship = dependencyFor(evidence.application.id, evidence.table, evidence.column.column, activeLinks);
        const current = scalarRuleForEndpoint(proposedRules, endpoint);
        proposedRules = upsertRule(proposedRules, {
          ...(current || canonical.rule),
          id: current?.id || ruleId(evidence.application.id, evidence.table, evidence.column.column),
          sliceId: evidence.application.id,
          table: evidence.table,
          column: evidence.column.column,
          dataType: String(evidence.column.type || current?.dataType || canonical.rule.dataType || ''),
          executionAction: 'GENERATE',
          maskFunction: null,
          maskParam1: null,
          maskParam2: null,
          generator: canonical.rule.generator,
          generatorParam1: canonical.rule.generatorParam1 ?? null,
          generatorParam2: canonical.rule.generatorParam2 ?? null,
          recommendationSource: protectedManualKeys.has(endpoint)
            ? current?.recommendationSource || 'MANUAL'
            : endpoint === canonical.endpoint ? canonical.rule.recommendationSource || 'PROFILE' : 'RELATIONSHIP',
          ...relationship,
          updatedAt: now
        });
      });
      continue;
    }

    if (action === 'MASK') {
      const manualMasks = protectedRules.filter(({ rule }) => rule.executionAction === 'MASK' && rule.maskFunction);
      const manualMaskSignatures = new Set(manualMasks.map(({ rule }) => maskRuleSignature(rule)));
      if (manualMaskSignatures.size > 1) {
        blockingIssues.push(`Manual masks conflict inside linked domain ${component.map(bulkEndpointLabel).join(' <-> ')}.`);
        continue;
      }
      const candidates = component.flatMap((endpoint) => {
        const rule = scalarRuleForEndpoint(proposedRules, endpoint);
        return rule?.executionAction === 'MASK' && rule.maskFunction ? [{ endpoint, rule }] : [];
      });
      const rootEndpoints = relationshipRootEndpoints(component, componentLinks);
      const canonical = manualMasks[0]
        || rootEndpoints.flatMap((endpoint) => candidates.filter((candidate) => candidate.endpoint === endpoint))[0]
        || candidates[0];
      if (!canonical) {
        const incompatibleManual = protectedRules.find(({ rule }) => rule.executionAction !== 'PASSTHROUGH');
        if (incompatibleManual) {
          blockingIssues.push(`Manual action for ${bulkEndpointLabel(incompatibleManual.endpoint)} conflicts with a linked mask domain that has no reviewed scalar mask.`);
        }
        continue;
      }
      if (!DETERMINISTIC_LINK_FUNCTIONS.has(canonical.rule.maskFunction || '')) {
        blockingIssues.push(`Manual mask for linked field ${bulkEndpointLabel(canonical.endpoint)} is not deterministic.`);
        continue;
      }
      const incompatibleManual = protectedRules.find(({ rule }) => rule.executionAction !== 'MASK'
        || maskRuleSignature(rule) !== maskRuleSignature(canonical.rule));
      if (incompatibleManual) {
        blockingIssues.push(`Manual action for ${bulkEndpointLabel(incompatibleManual.endpoint)} conflicts with the linked mask mapping.`);
        continue;
      }
      component.forEach((endpoint) => {
        const evidence = evidenceByEndpoint.get(endpoint);
        if (!evidence) return;
        const current = scalarRuleForEndpoint(proposedRules, endpoint);
        proposedRules = upsertRule(proposedRules, {
          ...(current || canonical.rule),
          id: current?.id || ruleId(evidence.application.id, evidence.table, evidence.column.column),
          sliceId: evidence.application.id,
          table: evidence.table,
          column: evidence.column.column,
          dataType: String(evidence.column.type || current?.dataType || canonical.rule.dataType || ''),
          executionAction: 'MASK',
          maskFunction: canonical.rule.maskFunction,
          maskParam1: canonical.rule.maskParam1 ?? null,
          maskParam2: canonical.rule.maskParam2 ?? null,
          generator: null,
          generatorParam1: null,
          generatorParam2: null,
          recommendationSource: protectedManualKeys.has(endpoint)
            ? current?.recommendationSource || 'MANUAL'
            : endpoint === canonical.endpoint ? canonical.rule.recommendationSource || 'DISCOVERY' : 'RELATIONSHIP',
          ...dependencyFor(evidence.application.id, evidence.table, evidence.column.column, activeLinks),
          updatedAt: now
        });
      });
      continue;
    }

    const incompatibleManual = protectedRules.find(({ rule }) => rule.executionAction !== 'PASSTHROUGH');
    if (incompatibleManual) {
      blockingIssues.push(`Manual action for ${bulkEndpointLabel(incompatibleManual.endpoint)} conflicts with the linked passthrough default.`);
    }
  }

  const unresolved = action === 'GENERATE'
    ? [...evidenceByEndpoint.entries()].flatMap(([endpoint, evidence]) => {
        const rule = scalarRuleForEndpoint(proposedRules, endpoint);
        if (rule?.executionAction === 'GENERATE' && rule.generator) return [];
        if (linkedEndpointKeys.has(endpoint)) return [];
        return [`${evidence.table}.${evidence.column.column}`];
      })
    : action === 'MASK' ? [...structuredMaskReviews] : [];
  const before = scalarRuleFingerprintMap(baseRules);
  const changedCount = proposedRules.filter((rule) => !rule.fieldPath)
    .filter((rule) => before.get(scalarRuleKey(rule)) !== scalarRuleFingerprint(rule)).length;

  return {
    rules: proposedRules,
    action,
    scope,
    tableCount: targetByTable.size,
    fieldCount: evidenceByEndpoint.size,
    changedCount,
    linkedCount: linkedEndpointKeys.size,
    preservedManualCount: preservedManualKeys.size,
    unresolved: [...new Set(unresolved)].sort(),
    blockingIssues: [...new Set(blockingIssues)]
  };
}

function relationshipComponents(links: CrossDatabaseLink[]) {
  const adjacency = new Map<string, Set<string>>();
  links.forEach((link) => {
    const parent = endpointKey(link.parentSliceId, link.parentTable, link.parentColumn);
    const child = endpointKey(link.childSliceId, link.childTable, link.childColumn);
    if (!adjacency.has(parent)) adjacency.set(parent, new Set());
    if (!adjacency.has(child)) adjacency.set(child, new Set());
    adjacency.get(parent)?.add(child);
    adjacency.get(child)?.add(parent);
  });
  const seen = new Set<string>();
  const components: string[][] = [];
  adjacency.forEach((_, start) => {
    if (seen.has(start)) return;
    const component: string[] = [];
    const queue = [start];
    seen.add(start);
    while (queue.length) {
      const current = queue.shift() as string;
      component.push(current);
      adjacency.get(current)?.forEach((next) => {
        if (seen.has(next)) return;
        seen.add(next);
        queue.push(next);
      });
    }
    components.push(component);
  });
  return components;
}

function relationshipRootEndpoints(component: string[], links: CrossDatabaseLink[]) {
  const children = new Set(links.filter((link) => normalize(link.kind || 'PARENT_CHILD') === 'parent_child')
    .map((link) => endpointKey(link.childSliceId, link.childTable, link.childColumn)));
  const parents = new Set(links.filter((link) => normalize(link.kind || 'PARENT_CHILD') === 'parent_child')
    .map((link) => endpointKey(link.parentSliceId, link.parentTable, link.parentColumn)));
  const roots = component.filter((endpoint) => parents.has(endpoint) && !children.has(endpoint));
  return roots.length ? roots : component.filter((endpoint) => parents.has(endpoint));
}

function scalarRuleForEndpoint(rules: ArchitectureFieldRule[], endpoint: string) {
  const decoded = decodeEndpoint(endpoint);
  if (!decoded) return undefined;
  return rules.find((rule) => !rule.fieldPath
    && normalize(rule.sliceId) === normalize(decoded.sliceId)
    && normalize(rule.table) === normalize(decoded.table)
    && normalize(rule.column) === normalize(decoded.column));
}

function bulkTableKey(sliceId: string, table: string) {
  return `${normalize(sliceId)}|${normalize(table)}`;
}

function bulkEndpointLabel(endpoint: string) {
  const decoded = decodeEndpoint(endpoint);
  return decoded ? `${decoded.table}.${decoded.column}` : endpoint;
}

function generatorRuleSignature(rule: ArchitectureFieldRule) {
  return [rule.generator, rule.generatorParam1, rule.generatorParam2].map(normalize).join('|');
}

function maskRuleSignature(rule: ArchitectureFieldRule) {
  return [rule.maskFunction, rule.maskParam1, rule.maskParam2].map(normalize).join('|');
}

function scalarRuleKey(rule: ArchitectureFieldRule) {
  return endpointKey(rule.sliceId, rule.table, rule.column);
}

function scalarRuleFingerprintMap(rules: ArchitectureFieldRule[]) {
  return new Map(rules.filter((rule) => !rule.fieldPath).map((rule) => [scalarRuleKey(rule), scalarRuleFingerprint(rule)]));
}

function scalarRuleFingerprint(rule: ArchitectureFieldRule) {
  return JSON.stringify({
    dataType: rule.dataType || null,
    executionAction: rule.executionAction || null,
    classificationId: rule.classificationId || null,
    piiType: rule.piiType || null,
    piiStatus: rule.piiStatus || null,
    maskFunction: rule.maskFunction || null,
    maskParam1: rule.maskParam1 || null,
    maskParam2: rule.maskParam2 || null,
    generator: rule.generator || null,
    generatorParam1: rule.generatorParam1 || null,
    generatorParam2: rule.generatorParam2 || null,
    recommendationSource: rule.recommendationSource || null,
    dependencyGroup: rule.dependencyGroup || null,
    dependencyRole: rule.dependencyRole || null
  });
}

function buildFieldViews(
  application: LoadedApplication | null,
  table: string,
  columns: DataColumn[],
  reviews: DiscoveryColumnReviewRow[],
  rules: ArchitectureFieldRule[],
  links: CrossDatabaseLink[]
): FieldView[] {
  if (!application || !table) return [];
  const reviewByColumn = new Map(reviews.map((review) => [normalize(review.columnName), review]));
  const columnByName = new Map(columns.map((column) => [normalize(column.column), column]));
  reviews.forEach((review) => {
    if (!columnByName.has(normalize(review.columnName))) {
      columnByName.set(normalize(review.columnName), {
        column: review.columnName,
        type: review.dataType || '',
        nullable: review.nullable
      });
    }
  });
  return [...columnByName.values()].sort((a, b) => a.column.localeCompare(b.column)).map((column) => {
    const review = reviewByColumn.get(normalize(column.column));
    const scalarReview = structuredFindingRequiresFieldPath(review) ? undefined : review;
    const existingRule = rules.find((rule) => normalize(rule.sliceId) === normalize(application.id)
      && normalize(rule.table) === normalize(table)
      && normalize(rule.column) === normalize(column.column)
      && !rule.fieldPath);
    const existing = existingRule ? normalizeLegacyLinkedRule(existingRule) : undefined;
    const relationship = dependencyFor(application.id, table, column.column, links);
    const discoveredMask = scalarReview?.suggestedFunction || (scalarReview?.piiType ? defaultFunctionForPii(scalarReview.piiType) : null);
    const baseRule: ArchitectureFieldRule = existing ? {
      ...existing,
      ...relationship
    } : {
      id: ruleId(application.id, table, column.column),
      sliceId: application.id,
      table,
      column: column.column,
      dataType: String(column.type || review?.dataType || ''),
      executionAction: relationship.dependencyGroup ? 'PASSTHROUGH' : discoveredMask ? 'MASK' : 'PASSTHROUGH',
      classificationId: scalarReview?.classificationId,
      piiType: scalarReview?.piiType,
      piiStatus: scalarReview?.status || (scalarReview?.piiType ? 'SUGGESTED' : null),
      maskFunction: relationship.dependencyGroup ? null : discoveredMask,
      maskParam1: scalarReview?.suggestedParam1,
      maskParam2: scalarReview?.suggestedParam2,
      confidence: scalarReview?.confidence,
      recommendationSource: scalarReview?.piiType ? 'DISCOVERY' : null,
      ...relationship
    };
    return {
      column: column.column,
      dataType: String(column.type || review?.dataType || ''),
      nullable: column.nullable ?? review?.nullable,
      review,
      rule: baseRule
    };
  });
}

function mergeAnalysis(
  current: ArchitectureFieldRule[],
  application: LoadedApplication,
  table: string,
  columns: DataColumn[],
  findings: DiscoveryFinding[],
  profile: ProfileResponse,
  links: CrossDatabaseLink[]
) {
  let next = [...current];
  const findingByColumn = new Map(findings
    .filter((finding) => normalize(finding.tableName) === normalize(table))
    .map((finding) => [normalize(finding.columnName), finding]));
  const profileByColumn = new Map((profile.columns || []).map((column) => [normalize(column.name), column]));
  const allColumns = new Map(columns.map((column) => [normalize(column.column), column]));
  findings.forEach((finding) => {
    if (!allColumns.has(normalize(finding.columnName))) allColumns.set(normalize(finding.columnName), { column: finding.columnName, type: finding.dataType });
  });
  (profile.columns || []).forEach((column) => {
    if (column.name && !allColumns.has(normalize(column.name))) allColumns.set(normalize(column.name), { column: column.name, type: column.sqlType });
  });

  allColumns.forEach((column) => {
    const finding = findingByColumn.get(normalize(column.column));
    const scalarFinding = structuredFindingRequiresFieldPath(finding) ? undefined : finding;
    const recommendation = profileByColumn.get(normalize(column.column));
    const relationship = dependencyFor(application.id, table, column.column, links);
    const existingRule = next.find((rule) => normalize(rule.sliceId) === normalize(application.id)
      && normalize(rule.table) === normalize(table)
      && normalize(rule.column) === normalize(column.column)
      && !rule.fieldPath);
    const existing = existingRule ? normalizeLegacyLinkedRule(existingRule) : undefined;
    const discoveredMask = existing?.maskFunction || scalarFinding?.suggestedFunction
      || (scalarFinding?.piiType ? defaultFunctionForPii(scalarFinding.piiType) : null);
    next = upsertRule(next, {
      id: ruleId(application.id, table, column.column),
      sliceId: application.id,
      table,
      column: column.column,
      dataType: String(column.type || finding?.dataType || recommendation?.sqlType || ''),
      executionAction: existing?.executionAction || (relationship.dependencyGroup ? 'PASSTHROUGH' : discoveredMask ? 'MASK' : recommendation?.generator ? 'GENERATE' : 'PASSTHROUGH'),
      classificationId: scalarFinding?.id || existing?.classificationId,
      piiType: scalarFinding?.piiType || existing?.piiType,
      piiStatus: scalarFinding?.status || existing?.piiStatus || (scalarFinding ? 'SUGGESTED' : null),
      maskFunction: existing?.maskFunction || (relationship.dependencyGroup ? null : discoveredMask),
      maskParam1: existing?.maskParam1 || scalarFinding?.suggestedParam1,
      maskParam2: existing?.maskParam2 || scalarFinding?.suggestedParam2,
      generator: existing?.generator || (relationship.dependencyGroup ? null : recommendation?.generator),
      generatorParam1: existing?.generatorParam1 || (relationship.dependencyGroup ? null : recommendation?.param1),
      generatorParam2: existing?.generatorParam2 || (relationship.dependencyGroup ? null : recommendation?.param2),
      confidence: scalarFinding?.confidence || (recommendation?.generator ? 0.95 : existing?.confidence),
      recommendationSource: scalarFinding?.piiType ? 'DISCOVERY' : recommendation?.generator ? 'PROFILE' : existing?.recommendationSource,
      ...relationship,
      updatedAt: new Date().toISOString()
    });
  });
  return next;
}

function activeKeyDomainLink(link: CrossDatabaseLink) {
  const kind = String(link.kind || 'PARENT_CHILD').trim().toUpperCase();
  const preference = String(link.preference || '').trim().toUpperCase();
  return link.enabled !== false
    && preference !== 'NONE'
    && (kind === 'PARENT_CHILD' || kind === 'SAME_AS');
}

function structuredFindingRequiresFieldPath(finding?: {
  contentFormat?: string | null;
  logicalPaths?: string | null;
  pathReviewRequired?: boolean;
}) {
  if (!finding) return false;
  const format = normalize(finding.contentFormat);
  return Boolean(finding.pathReviewRequired)
    || Boolean(String(finding.logicalPaths || '').trim())
    || format === 'json'
    || format === 'xml';
}

function dependencyFor(sliceId: string, table: string, column: string, links: CrossDatabaseLink[]) {
  const active = links.filter(activeKeyDomainLink);
  const child = active.find((link) => normalize(link.childSliceId) === normalize(sliceId)
    && normalize(link.childTable) === normalize(table)
    && normalize(link.childColumn) === normalize(column));
  const parent = active.find((link) => normalize(link.parentSliceId) === normalize(sliceId)
    && normalize(link.parentTable) === normalize(table)
    && normalize(link.parentColumn) === normalize(column));
  if (child && parent) return { dependencyGroup: child.id, dependencyRole: 'PEER' as const, parentColumn: child.parentColumn };
  if (child) return { dependencyGroup: child.id, dependencyRole: 'CHILD' as const, parentColumn: child.parentColumn };
  if (parent) return { dependencyGroup: parent.id, dependencyRole: 'PARENT' as const, parentColumn: parent.parentColumn };
  return { dependencyGroup: null, dependencyRole: null, parentColumn: null };
}

function connectedFieldKeys(start: string, links: CrossDatabaseLink[]) {
  const seen = new Set([start]);
  const queue = [start];
  while (queue.length) {
    const current = queue.shift() as string;
    links.filter(activeKeyDomainLink).forEach((link) => {
      const parent = endpointKey(link.parentSliceId, link.parentTable, link.parentColumn);
      const child = endpointKey(link.childSliceId, link.childTable, link.childColumn);
      const next = parent === current ? child : child === current ? parent : null;
      if (next && !seen.has(next)) {
        seen.add(next);
        queue.push(next);
      }
    });
  }
  return seen;
}

function upsertRule(rules: ArchitectureFieldRule[], patch: ArchitectureFieldRule) {
  const index = rules.findIndex((rule) => normalize(rule.sliceId) === normalize(patch.sliceId)
    && normalize(rule.table) === normalize(patch.table)
    && normalize(rule.column) === normalize(patch.column)
    && normalize(rule.fieldPath) === normalize(patch.fieldPath));
  if (index < 0) return [...rules, patch];
  const next = [...rules];
  next[index] = { ...next[index], ...patch };
  return next;
}

function propagatedActionPatch(patch: Partial<ArchitectureFieldRule>, propagation: RulePropagation): Partial<ArchitectureFieldRule> {
  if (propagation === 'NONE') return {};
  if (propagation === 'PASSTHROUGH') return {
    executionAction: 'PASSTHROUGH',
    maskFunction: null,
    maskParam1: null,
    maskParam2: null,
    generator: null,
    generatorParam1: null,
    generatorParam2: null,
    recommendationSource: 'MANUAL'
  };
  if (propagation === 'GENERATE') return {
    executionAction: 'GENERATE',
    ...pickRuleFields(patch, ['generator', 'generatorParam1', 'generatorParam2', 'confidence', 'recommendationSource']),
    maskFunction: null,
    maskParam1: null,
    maskParam2: null
  };
  return {
    executionAction: propagation,
    ...pickRuleFields(patch, ['maskFunction', 'maskParam1', 'maskParam2', 'recommendationSource']),
    generator: null,
    generatorParam1: null,
    generatorParam2: null
  };
}

function pickRuleFields(patch: Partial<ArchitectureFieldRule>, keys: Array<keyof ArchitectureFieldRule>): Partial<ArchitectureFieldRule> {
  const selected: Partial<ArchitectureFieldRule> = {};
  keys.forEach((key) => {
    if (key in patch) Object.assign(selected, { [key]: patch[key] });
  });
  return selected;
}

function relationshipSafeMask(maskFunction?: string | null) {
  return maskFunction && DETERMINISTIC_LINK_FUNCTIONS.has(maskFunction) ? maskFunction : 'FORMAT_PRESERVE';
}

function mergePersistedIds(rules: ArchitectureFieldRule[], sliceId: string, table: string, findings: PersistedFinding[]) {
  const persistedByColumn = new Map(findings.map((finding) => [normalize(finding.columnName), finding]));
  return rules.map((rule) => {
    if (normalize(rule.sliceId) !== normalize(sliceId) || normalize(rule.table) !== normalize(table) || rule.fieldPath) return rule;
    const persisted = persistedByColumn.get(normalize(rule.column));
    return persisted?.id ? { ...rule, classificationId: persisted.id } : rule;
  });
}

function generatorCatalogItems(generators: GeneratorSpec[]): FieldRuleCatalogItem[] {
  return generators.flatMap((generator) => {
    const value = String(generator.name || generator.id || '').trim();
    return value ? [{
      id: `GENERATE:${value}`,
      kind: 'GENERATE' as const,
      name: value,
      label: generator.label || value,
      category: generator.category,
      description: generator.description,
      example: generator.example,
      parameters: Array.isArray(generator.params)
        ? paramFields(generator).map((field) => ({ key: `param${field.slot}`, label: field.label, required: Boolean(field.required), placeholder: field.placeholder || field.defaultValue || undefined }))
        : [generator.param1, generator.param2].flatMap((label, index) => label ? [{ key: `param${index + 1}`, label }] : []),
      compatibility: 'REVIEW' as const,
      readiness: 'REVIEW' as const,
      readinessReason: 'The registry lists this generator. Detailed type compatibility and dependencies require catalogue or execution-plan validation.'
    }] : [];
  });
}

function maskingCatalogItems(functions: string[], dataType: string): FieldRuleCatalogItem[] {
  const compatibleNames = new Set(functions.length ? compatibleFunctions(functions, dataType).map((option) => option.value) : []);
  return functions.map((name) => ({
    id: `MASK:${name}`,
    kind: 'MASK',
    name,
    label: name,
    category: 'Masking functions',
    parameters: paramLabels(name).map((parameter) => ({ key: `param${parameter.n}`, label: parameter.label, required: LOOKUP_MASK_FUNCTIONS.has(name) && parameter.n === 1 })),
    compatibility: !dataType ? 'REVIEW' : compatibleNames.has(name) ? 'COMPATIBLE' : 'INCOMPATIBLE',
    readiness: 'REVIEW',
    readinessReason: 'The registry lists this function. Execution-plan validation must confirm parameters and dependencies.'
  }));
}

function ruleId(sliceId: string, table: string, column: string) {
  return `${sliceId}:${normalize(table)}:${normalize(column)}`;
}

function inferExecutionAction(rule: ArchitectureFieldRule): NonNullable<ArchitectureFieldRule['executionAction']> {
  if (rule.executionAction === 'LOOKUP') {
    return LOOKUP_MASK_FUNCTIONS.has(rule.maskFunction || '') ? 'LOOKUP' : 'PASSTHROUGH';
  }
  if (rule.executionAction) return rule.executionAction;
  if (rule.maskFunction) return 'MASK';
  if (rule.generator) return 'GENERATE';
  return 'PASSTHROUGH';
}

function normalizeLegacyLinkedRules(rules: ArchitectureFieldRule[]) {
  return rules.map(normalizeLegacyLinkedRule);
}

function normalizeLegacyLinkedRule(rule: ArchitectureFieldRule): ArchitectureFieldRule {
  const legacyAutoLookup = Boolean(rule.dependencyGroup)
    && rule.dependencyRole === 'CHILD'
    && rule.executionAction === 'LOOKUP'
    && rule.generator === 'LOOKUP'
    && rule.recommendationSource === 'RELATIONSHIP'
    && (!rule.maskFunction || rule.maskFunction === 'FORMAT_PRESERVE');
  if (!legacyAutoLookup) return rule;
  return {
    ...rule,
    executionAction: 'PASSTHROUGH',
    maskFunction: null,
    maskParam1: null,
    maskParam2: null,
    generator: null,
    generatorParam1: null,
    generatorParam2: null,
    confidence: null,
    recommendationSource: null
  };
}

function validFieldPath(value: string) {
  const path = value.trim();
  return path.length > 1 && (path.startsWith('$.') || path.startsWith('$[') || path.startsWith('/'));
}

function endpointKey(sliceId: string, table: string, column: string) {
  return `${encodeURIComponent(normalize(sliceId))}|${encodeURIComponent(normalize(table))}|${encodeURIComponent(normalize(column))}`;
}

function decodeEndpoint(value: string) {
  const parts = value.split('|');
  if (parts.length !== 3) return null;
  try {
    return { sliceId: decodeURIComponent(parts[0]), table: decodeURIComponent(parts[1]), column: decodeURIComponent(parts[2]) };
  } catch {
    return null;
  }
}

function confidencePercent(value?: number | null) {
  if (!value) return 0;
  return Math.round(value <= 1 ? value * 100 : value);
}

function normalize(value?: string | null) {
  return String(value || '').trim().toLowerCase();
}
