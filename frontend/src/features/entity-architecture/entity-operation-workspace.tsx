'use client';

import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  Alert,
  Badge,
  Button,
  Group,
  Loader,
  Modal,
  MultiSelect,
  NumberInput,
  Progress,
  ScrollArea,
  SegmentedControl,
  Stack,
  Switch,
  Table,
  Text,
  TextInput
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconAlertTriangle,
  IconArrowRight,
  IconBookmark,
  IconCheck,
  IconColumns,
  IconDatabase,
  IconDeviceFloppy,
  IconDownload,
  IconEye,
  IconFileCode,
  IconFileSpreadsheet,
  IconFileTypeCsv,
  IconFolderOpen,
  IconHistory,
  IconJson,
  IconLock,
  IconPlayerPlay,
  IconRefresh,
  IconRoute,
  IconSend,
  IconSearch,
  IconShieldCheck,
  IconWand,
  IconX
} from '@tabler/icons-react';
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';

import { apiFetch, apiPost } from '@/lib/api';
import { useConfirm } from '@/components/confirm';
import { keys } from '@/lib/keys';
import type { DataColumn, DataSource, DataSourceSchema, DriftReport } from '@/lib/types';
import { usePermissions } from '@/lib/use-permissions';
import { ArchitectureSearchChoice, type ArchitectureSearchChoiceOption } from './architecture-search-choice';
import type { ManagedEnvironment } from '@/features/environments/environment-page';
import {
  EntityExecutionRunLogs,
  type ExecutionRunLogApplication,
  type ExecutionRunLogFocus
} from './entity-execution-run-logs';
import type { ApplicationSlice, ArchitectureFieldRule, CreatedArchitecture, CrossDatabaseLink } from './types';
import './entity-operation-workspace.css';

type StepKey = 'TARGETS' | 'REVIEW' | 'APPROVAL' | 'RUN' | 'RECONCILE' | 'VALIDATE' | 'LIFECYCLE';
type RunMonitorView = 'OVERVIEW' | 'LOGS';
type OperationMode = 'EXTRACT_ONLY' | 'SUBSET_MASK' | 'SYNTHETIC' | 'HYBRID';
type GenerationDatasetMode = 'FRESH' | 'REUSE_SAME';
type LoaderChoice = 'AUTO' | 'NATIVE' | 'JDBC';
type SnapshotCaptureMode = 'EVIDENCE_ONLY' | 'PHYSICAL_SNAPSHOT';
type TargetType = 'DATABASE' | 'CSV' | 'XLSX' | 'JSON' | 'SQL_SCRIPT' | 'HTTP_API';

type OutputConfiguration = {
  fileName?: string;
  compression?: 'AUTO' | 'NONE' | 'ZIP';
  includeHeader?: boolean;
  delimiter?: string;
  quoteCharacter?: string;
  encoding?: 'UTF-8';
  jsonLayout?: 'ARRAY' | 'NDJSON';
  prettyPrint?: boolean;
  sqlDialect?: 'ANSI' | 'POSTGRES' | 'ORACLE' | 'DB2' | 'SQL_SERVER';
  includeDdl?: boolean;
  insertBatchSize?: number;
  endpointUrl?: string;
  httpMethod?: 'POST' | 'PUT';
  contentType?: 'application/json' | 'text/csv';
  deliveryMode?: 'SINGLE_REQUEST' | 'BATCHED';
  batchSize?: number;
  timeoutSeconds?: number;
  idempotencyHeader?: string;
  secretRef?: string;
  headers?: Record<string, string>;
};

type TargetTableMapping = {
  sourceTable: string;
  targetTable: string;
};

type TargetColumnMappingAction = 'MAP' | 'OMIT_DEFAULT';

type TargetColumnMapping = {
  sourceTable: string;
  targetTable: string;
  sourceColumn: string;
  targetColumn: string | null;
  mappingAction: TargetColumnMappingAction;
};

type ColumnMappingDraftRow = {
  sourceColumn: string;
  targetColumn: string;
  mappingAction: TargetColumnMappingAction | null;
};

type ColumnMappingDescriptor = {
  key: string;
  application: ApplicationSlice;
  route: ApplicationTarget;
  tableMapping: TargetTableMapping;
  targetConfigured: boolean;
};

type ColumnMappingCoverage = {
  configured: boolean;
  loading: boolean;
  error: string | null;
  sourceCount: number;
  targetCount: number;
  mappedCount: number;
  omittedCount: number;
  incompleteCount: number;
  duplicateSourceCount: number;
  duplicateTargetCount: number;
  invalidMappingCount: number;
  requiredTargetGapCount: number;
  ready: boolean;
  retry: () => void;
};

type ApplicationTarget = {
  systemName: string;
  targetType: TargetType;
  outputConfiguration: OutputConfiguration;
  targetDataSourceId: number | null;
  targetSchema: string;
  policyId: number | null;
  loadAction: string;
  targetPrep: string;
  batchSize: number | null;
  required: boolean;
  targetTableMappings: TargetTableMapping[];
  targetColumnMappings: TargetColumnMapping[];
  loaderStrategy: LoaderChoice;
  validationRules: string[];
  confirmInPlaceSubsetDelete: boolean;
};

type ExecutionPlan = {
  id: number;
  entityId: number;
  name: string;
  status: string;
  planJson?: string | null;
  validationJson?: string | null;
  reconciliationJson?: string | null;
  certificationJson?: string | null;
};

type DemoReservationSelection = {
  caseCode: string;
  sourceOnly: boolean;
  businessKeys: Array<Record<string, string>>;
  memberCriteria: Record<string, string>;
};

type EnterpriseExecutionPlan = ExecutionPlan & {
  operationType?: string | null;
  targetEnvironment?: string | null;
  mode?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
};

type EnterpriseDashboard = {
  executionPlans?: EnterpriseExecutionPlan[];
};

type ApplicationRun = {
  jobId?: number;
  runId?: string | number;
  runKey?: string;
  applicationSlice?: string;
  name?: string;
  applicationSliceLabel?: string;
  status?: string;
  rowsProcessed?: number;
  message?: string;
  sourceDataSourceName?: string;
  sourceEngine?: string;
  targetDataSourceName?: string;
  targetEngine?: string;
  targetType?: TargetType | string | null;
  outputEvidence?: Record<string, unknown> | null;
  targetSchema?: string;
  loadAction?: string;
  targetPrep?: string;
  requestedLoaderStrategy?: string;
  effectiveLoaderStrategy?: string;
  specJson?: string | null;
  tableStatesJson?: string | null;
  executionMetricsJson?: string | null;
  conflictJson?: string | null;
  loaderStrategy?: string | Record<string, unknown> | null;
  engine?: string | null;
  required?: boolean;
  createdAt?: string | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  tableStates?: TableRunState[];
  executionMetrics?: Record<string, unknown> | null;
};

type ExecutionArtifact = {
  artifactId?: string | number | null;
  id?: string | number | null;
  targetType?: TargetType | string | null;
  applicationSlice?: string | null;
  applicationSliceLabel?: string | null;
  fileName?: string | null;
  contentType?: string | null;
  sizeBytes?: number | null;
  sha256?: string | null;
  rowCount?: number | null;
  status?: string | null;
  createdAt?: string | null;
  expiresAt?: string | null;
  downloadUrl?: string | null;
  deliveryStatus?: string | null;
  httpStatus?: number | null;
  deliveredRows?: number | null;
  attempts?: number | null;
  endpointHost?: string | null;
};

type ExecutionArtifactsResponse = {
  planId?: number | null;
  status?: string | null;
  items?: ExecutionArtifact[];
};

type ExecutionStatus = {
  planId: number;
  status: string;
  operationalStatus?: string;
  lifecycleStatus?: string;
  applications?: ApplicationRun[];
  applicationAttempts?: ApplicationRun[];
  evidence?: Array<Record<string, unknown>>;
  reconciliation?: Record<string, unknown>;
  certification?: Record<string, unknown>;
};

type SnapshotResult = { snapshot?: { id?: number; name?: string; status?: string } };
type ReservationResult = { reservation?: { id?: number; name?: string; status?: string; expiresAt?: string } };
type MaskingPolicy = { id: number; name: string };
type NativeLoaderStatus = { engine?: string | null; database?: string | null; strategy?: string | null; label?: string | null; enabled?: boolean; available?: boolean; ready?: boolean; nativeAvailable?: boolean; hint?: string | null; fallback?: string | null };
type RollbackPreview = { dryRun?: boolean; requiredConfirmText?: string; actions?: Array<Record<string, unknown>>; missingTargets?: Array<Record<string, unknown>>; executed?: number };
type TableRunState = { table?: string; state?: string; rowsDone?: number; rowsTotal?: number; rowsProcessed?: number; plannedRows?: number; message?: string; error?: string; loaderStrategy?: string; jobPhase?: string };
type EntityDatasetMember = { datasetId?: number | null; systemName?: string | null; dataSourceId?: number | null; schemaName?: string | null };
type EntityDatasetDetail = { members?: EntityDatasetMember[] };
type ApplicationDataset = { application: ApplicationSlice; datasetId: number | null; resolutionError?: string };
type RetryDraft = { run: ApplicationRun; resume: boolean };
type ExecutionSampleCell = {
  state?: 'VISIBLE' | 'PROTECTED' | 'NULL' | 'UNAVAILABLE' | string;
  displayValue?: unknown;
  correlationToken?: string | null;
};
type ExecutionSampleColumn = {
  name: string;
  dataType?: string | null;
  pii?: boolean;
  piiType?: string | null;
  action?: string | null;
};
type ExecutionSampleTable = {
  sourceTable?: string | null;
  targetTable: string;
  status?: string | null;
  columns?: ExecutionSampleColumn[];
  rows?: Array<Record<string, ExecutionSampleCell>>;
  error?: string | null;
};
type ExecutionSampleApplication = {
  applicationSlice: string;
  label?: string | null;
  targetType?: TargetType | string | null;
  targetDataSourceName?: string | null;
  targetEngine?: string | null;
  targetSchema?: string | null;
  required?: boolean;
  status?: string | null;
  evidenceScope?: string | null;
  coverage?: ExecutionSampleCoverage | string | null;
  tables?: ExecutionSampleTable[];
  artifacts?: ExecutionArtifact[];
};
type ExecutionSampleCoverage = {
  status?: string | null;
  complete?: boolean | null;
  expectedTables?: number | null;
  sampledTables?: number | null;
  errorTables?: number | null;
  missingTables?: string[] | null;
  contradictions?: string[] | null;
  contradiction?: boolean | null;
  message?: string | null;
};
type ExecutionSampleResponse = {
  planId: number;
  status?: string | null;
  generatedAt?: string | null;
  limit?: number | null;
  source?: string | null;
  reviewToken?: string | null;
  truncated?: boolean | null;
  coverage?: ExecutionSampleCoverage | string | null;
  applications?: ExecutionSampleApplication[];
};

type Props = {
  opened: boolean;
  entity: CreatedArchitecture['entity'] | null;
  applications: ApplicationSlice[];
  relationships: CrossDatabaseLink[];
  fieldRules: ArchitectureFieldRule[];
  onClose: () => void;
};

const STEPS: Array<{ key: StepKey; label: string }> = [
  { key: 'TARGETS', label: 'Targets' },
  { key: 'REVIEW', label: 'Review plan' },
  { key: 'APPROVAL', label: 'Approval' },
  { key: 'RUN', label: 'Run' },
  { key: 'RECONCILE', label: 'Reconcile' },
  { key: 'VALIDATE', label: 'Validate data' },
  { key: 'LIFECYCLE', label: 'Reserve & release' }
];

const TERMINAL_STATES = new Set([
  'COMPLETED',
  'COMPLETED_WITH_WARNINGS',
  'FAILED',
  'PARTIAL_FAILED',
  'CANCELED',
  'CANCELLED',
  'LAUNCH_FAILED',
  'RECONCILED',
  'RECONCILIATION_FAILED',
  'CERTIFIED',
  'REJECTED'
]);

const PRIOR_RUN_STATES = new Set([
  'LAUNCHING',
  'RUNNING',
  ...TERMINAL_STATES
]);

const ENVIRONMENT_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'DEV', label: 'Development (DEV)', description: 'Route this run to the development environment.', keywords: 'development' },
  { value: 'SIT', label: 'System integration testing (SIT)', description: 'Route this run to the integration-test environment.', keywords: 'system integration testing' },
  { value: 'QA', label: 'Quality assurance (QA)', description: 'Route this run to the quality-assurance environment.', keywords: 'quality assurance testing' },
  { value: 'UAT', label: 'User acceptance testing (UAT)', description: 'Route this run to the acceptance-test environment.', keywords: 'user acceptance testing' }
];

const OPERATION_OPTIONS: Array<ArchitectureSearchChoiceOption & { value: OperationMode }> = [
  { value: 'EXTRACT_ONLY', label: 'Extract only (passthrough)', description: 'Copy selected source values without masking or generation.', keywords: 'copy passthrough' },
  { value: 'SUBSET_MASK', label: 'Subset and mask', description: 'Apply approved masking rules and pass through all remaining fields.', keywords: 'mask privacy subset' },
  { value: 'SYNTHETIC', label: 'Synthetic generation', description: 'Generate configured fields without using their source values.', keywords: 'generate artificial data' },
  { value: 'HYBRID', label: 'Hybrid by field', description: 'Resolve every governed field independently to mask, generate, or passthrough.', keywords: 'mask generate passthrough' }
];

const LOAD_ACTION_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'INSERT', label: 'Insert', description: 'Append provisioned rows to the target tables.' },
  { value: 'REPLACE', label: 'Replace', description: 'Replace matching target rows with the provisioned values.' },
  { value: 'UPSERT', label: 'Upsert', description: 'Insert new rows and update matching rows.' },
  { value: 'UPDATE', label: 'Update', description: 'Update matching target rows without inserting new rows.' }
];

const IN_PLACE_LOAD_ACTION: ArchitectureSearchChoiceOption = {
  value: 'IN_PLACE',
  label: 'In-place mask (same source)',
  description: 'Mask the source tables in their current database and schema. No target copy is created.',
  keywords: 'same database schema source destructive overwrite'
};

const TARGET_PREP_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'NONE', label: 'No target preparation', description: 'Keep existing target rows before loading.' },
  { value: 'DELETE', label: 'Delete rows first', description: 'Delete eligible rows before loading the provisioned data.', keywords: 'clear destructive' },
  { value: 'TRUNCATE', label: 'Truncate first', description: 'Truncate target tables before loading. Requires target capability.', keywords: 'clear destructive' }
];

const LOADER_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'AUTO', label: 'Automatic loader', description: 'Use a ready native loader when available, otherwise portable JDBC.' },
  { value: 'NATIVE', label: 'Require native loader', description: 'Fail readiness unless the target engine native loader is available.' },
  { value: 'JDBC', label: 'Portable JDBC loader', description: 'Use the cross-engine JDBC loader explicitly.' }
];

const TARGET_TYPE_OPTIONS: Array<ArchitectureSearchChoiceOption & { value: TargetType }> = [
  { value: 'DATABASE', label: 'Database', description: 'Load mapped tables through a governed target connection and loader.', keywords: 'jdbc oracle postgres db2 sql server' },
  { value: 'CSV', label: 'CSV files', description: 'Create a downloadable CSV artifact; multiple tables are packaged safely.', keywords: 'comma delimited file download' },
  { value: 'XLSX', label: 'Excel workbook', description: 'Create a downloadable .xlsx workbook with a worksheet for each table.', keywords: 'excel spreadsheet workbook' },
  { value: 'JSON', label: 'JSON files', description: 'Create a downloadable JSON or newline-delimited JSON artifact.', keywords: 'ndjson file download' },
  { value: 'SQL_SCRIPT', label: 'SQL script', description: 'Create a downloadable SQL insert script for the chosen dialect.', keywords: 'ddl insert statements file download' },
  { value: 'HTTP_API', label: 'HTTP API', description: 'Deliver generated records to an approved HTTP endpoint without storing credentials in the plan.', keywords: 'rest webhook post put endpoint' }
];

const COMPRESSION_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'AUTO', label: 'Automatic', description: 'Use the safe native format and package multi-file output as ZIP.' },
  { value: 'NONE', label: 'No compression', description: 'Keep the generated artifact in its native format.' },
  { value: 'ZIP', label: 'ZIP archive', description: 'Package one or more generated files in a ZIP archive.' }
];

const JSON_LAYOUT_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'ARRAY', label: 'JSON array', description: 'Write each table as an array of JSON objects.' },
  { value: 'NDJSON', label: 'Newline-delimited JSON', description: 'Write one JSON object per line for streaming consumers.', keywords: 'jsonl ndjson streaming' }
];

const SQL_DIALECT_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'ANSI', label: 'ANSI SQL', description: 'Use conservative ANSI-compatible insert statements.' },
  { value: 'POSTGRES', label: 'PostgreSQL', description: 'Quote and render values for PostgreSQL.' },
  { value: 'ORACLE', label: 'Oracle', description: 'Quote and render values for Oracle Database.' },
  { value: 'DB2', label: 'IBM Db2', description: 'Quote and render values for IBM Db2.' },
  { value: 'SQL_SERVER', label: 'SQL Server', description: 'Quote and render values for Microsoft SQL Server.' }
];

const HTTP_METHOD_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'POST', label: 'POST', description: 'Create or submit a new batch at the receiver.' },
  { value: 'PUT', label: 'PUT', description: 'Replace an idempotent resource at the receiver.' }
];

const HTTP_CONTENT_TYPE_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'application/json', label: 'JSON (recommended)', description: 'Send governed rows as JSON request bodies; supports single-request or batched delivery.' },
  { value: 'text/csv', label: 'CSV', description: 'Send one application table as CSV in a single request.' }
];

const HTTP_DELIVERY_MODE_OPTIONS: ArchitectureSearchChoiceOption[] = [
  { value: 'BATCHED', label: 'Batched delivery', description: 'Send bounded batches and record each delivery attempt.' },
  { value: 'SINGLE_REQUEST', label: 'Single request', description: 'Send the application payload in one bounded request.' }
];

const GENERATION_DATASET_OPTIONS: Array<ArchitectureSearchChoiceOption & { value: GenerationDatasetMode }> = [
  { value: 'FRESH', label: 'Fresh records (recommended)', description: 'Create a new governed identity set. A retry of this release still replays the same set.', keywords: 'new unique append insert' },
  { value: 'REUSE_SAME', label: 'Reuse a prior dataset', description: 'Replay the identities and deterministic values retained by a completed compatible release.', keywords: 'same repeat reproduce previous' }
];

const SOURCE_DEPENDENT_SYNTHETIC_GENERATORS = new Set([
  'API',
  'TEMPLATE',
  'COPY',
  'LOOKUP',
  'CASE',
  'DATE_AFTER'
]);

export function EntityOperationWorkspace({ opened, entity, applications, relationships, fieldRules, onClose }: Props) {
  const { can } = usePermissions();
  const { confirm, confirmElement } = useConfirm();
  const queryClient = useQueryClient();
  const canPreviewSamples = can('provision.read') && can('query.run');
  const canCertifyRelease = can('datascope.manage');
  const [activeStep, setActiveStep] = useState<StepKey>('TARGETS');
  const [planName, setPlanName] = useState('');
  const [targetEnvironment, setTargetEnvironment] = useState('SIT');
  const [environmentId, setEnvironmentId] = useState<number | null>(null);
  const environmentsQuery = useQuery({ queryKey: ['managed-environments'], queryFn: () => apiFetch<ManagedEnvironment[]>('/api/environments'), enabled: opened });
  const [operationMode, setOperationMode] = useState<OperationMode>('SUBSET_MASK');
  const [generationDatasetMode, setGenerationDatasetMode] = useState<GenerationDatasetMode>('FRESH');
  const [reuseGenerationPlanId, setReuseGenerationPlanId] = useState<number | null>(null);
  const [selectedSavedJobId, setSelectedSavedJobId] = useState<number | null>(null);
  const [maxRows, setMaxRows] = useState<number | string>(1000);
  const [routes, setRoutes] = useState<ApplicationTarget[]>([]);
  const [plan, setPlan] = useState<ExecutionPlan | null>(null);
  const demoReservationCaseCode = guidewireDemoCaseCode(entity?.name, plan?.planJson);
  const [launched, setLaunched] = useState(false);
  const [snapshot, setSnapshot] = useState<SnapshotResult['snapshot'] | null>(null);
  const [reservation, setReservation] = useState<ReservationResult['reservation'] | null>(null);
  const [targetBrowserFor, setTargetBrowserFor] = useState<string | null>(null);
  const [schemaBrowserFor, setSchemaBrowserFor] = useState<string | null>(null);
  const [columnMapperFor, setColumnMapperFor] = useState<{ systemName: string; sourceTable: string } | null>(null);
  const [browserSearch, setBrowserSearch] = useState('');
  const [routeSearch, setRouteSearch] = useState('');
  const [snapshotCaptureMode, setSnapshotCaptureMode] = useState<SnapshotCaptureMode>('EVIDENCE_ONLY');
  const [lifecycleOpened, setLifecycleOpened] = useState(false);
  const [rollbackPreview, setRollbackPreview] = useState<RollbackPreview | null>(null);
  const [rollbackConfirm, setRollbackConfirm] = useState('');
  const [targetVdbs, setTargetVdbs] = useState<Record<number, string>>({});
  const [baselineCaptureOpened, setBaselineCaptureOpened] = useState(false);
  const [baselineCaptureReason, setBaselineCaptureReason] = useState('');
  const [retryDraft, setRetryDraft] = useState<RetryDraft | null>(null);
  const [runMonitorView, setRunMonitorView] = useState<RunMonitorView>('OVERVIEW');
  const [runLogFocus, setRunLogFocus] = useState<ExecutionRunLogFocus | null>(null);
  const [sampleApplicationSlice, setSampleApplicationSlice] = useState<string | null>(null);
  const [sampleTableName, setSampleTableName] = useState<string | null>(null);
  const routeSourceContextRef = useRef<string | null>(null);
  const routeSourceContextKey = useMemo(
    () => sourceRouteContextKey(entity?.id, applications),
    [applications, entity?.id]
  );
  const sourceBaselineRequired = operationMode !== 'SYNTHETIC';

  const reservationsQuery = useQuery({
    queryKey: ['entity-operation-reservations', entity?.id],
    queryFn: () => apiFetch<NonNullable<ReservationResult['reservation']>[]>(`/api/business-entities/${entity?.id}/reservations`),
    enabled: opened && Boolean(entity?.id),
    staleTime: 0,
    retry: false
  });
  const demoReservationSelection = useQuery({
    queryKey: ['guidewire-demo-reservation-selection', demoReservationCaseCode],
    queryFn: () => apiFetch<DemoReservationSelection>(`/api/demo/guidewire/cases/${demoReservationCaseCode}/reservation-selection`),
    enabled: opened && Boolean(snapshot?.id) && Boolean(demoReservationCaseCode),
    retry: false
  });
  useEffect(() => {
    if (!opened) return;
    if (reservation) {
      const current = reservationsQuery.data?.find(item => item.id === reservation.id);
      if (current && (current.status !== reservation.status || current.expiresAt !== reservation.expiresAt)) setReservation(current);
      return;
    }
    const active = reservationsQuery.data?.find(item => item.status === 'ACTIVE' && (!item.expiresAt || Date.parse(item.expiresAt) > Date.now()));
    if (active) setReservation(active);
  }, [opened, reservation, reservationsQuery.data]);

  const dataSourcesQuery = useQuery({
    queryKey: ['entity-operation-target-sources'],
    queryFn: () => apiFetch<DataSource[]>('/api/datasources'),
    enabled: opened,
    staleTime: 30_000
  });

  const policiesQuery = useQuery({
    queryKey: ['entity-operation-policies'],
    queryFn: () => apiFetch<MaskingPolicy[]>('/api/policies'),
    enabled: opened,
    staleTime: 30_000
  });

  const enterpriseQuery = useQuery({
    queryKey: ['entity-operation-enterprise', entity?.id],
    queryFn: () => apiFetch<EnterpriseDashboard>(`/api/business-entities/${entity?.id}/enterprise`),
    enabled: opened && Boolean(entity?.id),
    staleTime: 15_000,
    retry: false
  });

  const nativeLoadersQuery = useQuery({
    queryKey: ['entity-operation-native-loaders'],
    queryFn: () => apiFetch<NativeLoaderStatus[]>('/api/datasources/native-loaders'),
    enabled: opened,
    staleTime: 30_000
  });

  const entityDatasetQuery = useQuery({
    queryKey: ['entity-operation-compiled-datasets', entity?.id],
    queryFn: () => apiFetch<EntityDatasetDetail>(`/api/business-entities/${entity?.id}`),
    enabled: opened && sourceBaselineRequired && Boolean(entity?.id),
    staleTime: 30_000,
    retry: false
  });

  const applicationDatasets = useMemo(
    () => sourceBaselineRequired
      ? resolveApplicationDatasets(applications, entityDatasetQuery.data?.members || [])
      : [],
    [applications, entityDatasetQuery.data?.members, sourceBaselineRequired]
  );
  const datasetIds = useMemo(
    () => Array.from(new Set(applicationDatasets.map((entry) => entry.datasetId).filter((id): id is number => Boolean(id)))),
    [applicationDatasets]
  );
  const driftQueries = useQueries({
    queries: datasetIds.map((datasetId) => ({
      queryKey: ['entity-operation-schema-baseline', datasetId],
      queryFn: () => apiFetch<DriftReport>(`/api/datasets/${datasetId}/drift`),
      enabled: opened && sourceBaselineRequired,
      staleTime: 15_000,
      retry: false
    }))
  });
  const baselineStates = applicationDatasets.map((entry) => {
    const queryIndex = entry.datasetId == null ? -1 : datasetIds.indexOf(entry.datasetId);
    const query = queryIndex < 0 ? undefined : driftQueries[queryIndex];
    const report = query?.data;
    const invalidReport = Boolean(query?.isSuccess && typeof report?.baselineRequired !== 'boolean');
    return {
      ...entry,
      report,
      loading: Boolean(entityDatasetQuery.isPending || query?.isPending),
      error: entry.resolutionError
        || (query?.error instanceof Error ? query.error.message : null)
        || (invalidReport ? 'Schema baseline status is unavailable.' : null)
    };
  });
  const baselineLoading = sourceBaselineRequired && Boolean(entity?.id)
    && (entityDatasetQuery.isPending || driftQueries.some((query) => query.isPending));
  const baselineErrors = sourceBaselineRequired ? Array.from(new Set([
    ...(entityDatasetQuery.error instanceof Error ? [entityDatasetQuery.error.message] : []),
    ...baselineStates.map((state) => state.error).filter((error): error is string => Boolean(error))
  ])) : [];
  const missingBaselines = baselineStates.filter((state) => state.datasetId != null && state.report?.baselineRequired === true);
  const blockingDrift = baselineStates.filter((state) => state.datasetId != null && state.report?.blocking === true);
  const missingBaselineDatasetIds = Array.from(new Set(missingBaselines.map((state) => state.datasetId).filter((id): id is number => id != null)));
  const baselinesReady = !sourceBaselineRequired || (Boolean(entity?.id)
    && applications.length > 0
    && baselineStates.length === applications.length
    && !baselineLoading
    && baselineErrors.length === 0
    && missingBaselines.length === 0
    && blockingDrift.length === 0
    && baselineStates.every((state) => state.report?.baselineRequired === false));
  const maxRowsValue = positiveInteger(maxRows);
  const rowLimitRequired = operationMode === 'SYNTHETIC' || environmentId != null;
  const rowLimitEmpty = String(maxRows).trim() === '';
  const rowLimitValid = maxRowsValue != null || (!rowLimitRequired && rowLimitEmpty);
  const rowLimitError = rowLimitValid ? undefined : operationMode === 'SYNTHETIC'
    ? 'Enter a positive whole-number exact row count per generated table.'
    : environmentId != null && rowLimitEmpty
      ? 'This managed environment has a per-task quota. Enter a driver row limit within that quota.'
      : 'Enter a positive whole-number driver row limit, or leave it blank for no limit.';

  useEffect(() => {
    if (!opened) return;
    const sourceContextChanged = routeSourceContextRef.current !== routeSourceContextKey;
    routeSourceContextRef.current = routeSourceContextKey;
    setPlanName((current) => sourceContextChanged || !current.trim()
      ? `${entity?.name || 'Entity'} ${targetEnvironment} delivery`
      : current);
    setRoutes((current) => applications.map((application) => {
      const previous = sourceContextChanged
        ? undefined
        : current.find((route) => route.systemName === application.label);
      return previous ? {
        ...previous,
        targetType: savedTargetType(previous.targetType),
        outputConfiguration: previous.outputConfiguration || defaultOutputConfiguration(application.label, savedTargetType(previous.targetType)),
        targetTableMappings: application.tables.map((table) => previous.targetTableMappings?.find((mapping) => mapping.sourceTable === table) || { sourceTable: table, targetTable: table }),
        targetColumnMappings: (previous.targetColumnMappings || []).filter((mapping) => application.tables.some((table) => samePhysicalIdentifier(table, mapping.sourceTable))),
        loaderStrategy: previous.loaderStrategy || 'AUTO',
        validationRules: previous.validationRules?.length ? previous.validationRules : ['ROW_COUNT', 'REFERENTIAL_INTEGRITY', 'PRIVACY'],
        confirmInPlaceSubsetDelete: previous.confirmInPlaceSubsetDelete === true
      } : {
        systemName: application.label,
        targetType: 'DATABASE',
        outputConfiguration: defaultOutputConfiguration(application.label, 'DATABASE'),
        targetDataSourceId: null,
        targetSchema: '',
        policyId: null,
        loadAction: 'INSERT',
        targetPrep: 'NONE',
        batchSize: null,
        required: true,
        targetTableMappings: application.tables.map((table) => ({ sourceTable: table, targetTable: table })),
        targetColumnMappings: [],
        loaderStrategy: 'AUTO',
        validationRules: ['ROW_COUNT', 'REFERENTIAL_INTEGRITY', 'PRIVACY'],
        confirmInPlaceSubsetDelete: false
      };
    }));
    if (sourceContextChanged) {
      setActiveStep('TARGETS');
      setPlan(null);
      setLaunched(false);
      setRunMonitorView('OVERVIEW');
      setRunLogFocus(null);
      setSnapshot(null);
      setReservation(null);
      setColumnMapperFor(null);
      setTargetBrowserFor(null);
      setSchemaBrowserFor(null);
      setRouteSearch('');
    }
  }, [opened, entity?.name, applications, routeSourceContextKey, targetEnvironment]);

  useEffect(() => {
    setBaselineCaptureOpened(false);
    setBaselineCaptureReason('');
  }, [entity?.id, sourceBaselineRequired]);

  useEffect(() => {
    if (!opened) return;
    setGenerationDatasetMode('FRESH');
    setReuseGenerationPlanId(null);
    setSelectedSavedJobId(null);
  }, [opened, entity?.id]);

  const targetSources = useMemo(
    () => (dataSourcesQuery.data || []).filter((source) => ['TARGET', 'BOTH'].includes(String(source.role).toUpperCase())),
    [dataSourcesQuery.data]
  );
  const availableDataSources = dataSourcesQuery.data || [];
  const loadActionOptions = operationMode === 'SUBSET_MASK'
    ? [...LOAD_ACTION_OPTIONS, IN_PLACE_LOAD_ACTION]
    : LOAD_ACTION_OPTIONS;
  const policyOptions: ArchitectureSearchChoiceOption[] = (policiesQuery.data || []).map((policy) => ({
    value: String(policy.id),
    label: policy.name,
    description: 'Apply this governed masking policy to the target route.'
  }));
  const savedJobs = (enterpriseQuery.data?.executionPlans || []).filter((candidate) => (
    String(candidate.status || '').toUpperCase() === 'TEMPLATE'
      || String(candidate.mode || '').toUpperCase() === 'TEMPLATE'
  ));
  const savedJobOptions: ArchitectureSearchChoiceOption[] = savedJobs.map((candidate) => {
    const frozen = parseJson(candidate.planJson);
    const operation = String(candidate.operationType || frozen.operationType || '').toUpperCase();
    const rows = positiveInteger(frozen.generationRowsPerTable ?? frozen.maxRows);
    const environment = String(candidate.targetEnvironment || frozen.targetEnvironment || '').trim();
    return {
      value: String(candidate.id),
      label: candidate.name,
      description: `${operationDisplayName(operation)}${environment ? ` · ${environment}` : ''}${rows ? ` · ${rows.toLocaleString()} rows` : ''}`,
      keywords: `${candidate.id} ${operation} ${environment} ${candidate.updatedAt || ''}`
    };
  });
  const priorRunPlans = (enterpriseQuery.data?.executionPlans || []).filter((candidate) => {
    const status = String(candidate.status || '').toUpperCase();
    return String(candidate.mode || '').toUpperCase() !== 'TEMPLATE' && PRIOR_RUN_STATES.has(status);
  });
  const priorRunOptions: ArchitectureSearchChoiceOption[] = priorRunPlans.map((candidate) => {
    const operation = String(candidate.operationType || parseJson(candidate.planJson).operationType || '').toUpperCase();
    const environment = String(candidate.targetEnvironment || parseJson(candidate.planJson).targetEnvironment || '').trim();
    return {
      value: String(candidate.id),
      label: candidate.name,
      description: `${String(candidate.status || 'UNKNOWN').replaceAll('_', ' ')}${environment ? ` · ${environment}` : ''} · plan #${candidate.id}`,
      keywords: `${candidate.id} ${operation} ${environment} ${candidate.status || ''} ${candidate.createdAt || ''} ${candidate.updatedAt || ''}`
    };
  });
  const reusableGenerationPlans = (enterpriseQuery.data?.executionPlans || []).filter((candidate) => {
    const operation = String(candidate.operationType || parseJson(candidate.planJson).operationType || '').toUpperCase();
    const status = String(candidate.status || '').toUpperCase();
    return ['SYNTHETIC', 'SYNTHETIC_GENERATION'].includes(operation)
      && ['COMPLETED', 'RECONCILED', 'CERTIFIED'].includes(status);
  });
  const reusableGenerationOptions: ArchitectureSearchChoiceOption[] = reusableGenerationPlans.map((candidate) => {
    const frozen = parseJson(candidate.planJson);
    const rows = positiveInteger(frozen.generationRowsPerTable ?? frozen.maxRows);
    const version = positiveInteger(frozen.architectureVersionNo);
    return {
      value: String(candidate.id),
      label: candidate.name,
      description: `${candidate.status}${rows ? ` · ${rows.toLocaleString()} rows/table` : ''}${version ? ` · architecture v${version}` : ''}`,
      keywords: `${candidate.id} ${candidate.updatedAt || ''}`
    };
  });
  const columnMappingDescriptors = useMemo<ColumnMappingDescriptor[]>(() => applications.flatMap((application) => {
    const route = routes.find((candidate) => candidate.systemName === application.label);
    if (!route || savedTargetType(route.targetType) !== 'DATABASE' || route.loadAction === 'IN_PLACE') return [];
    return route.targetTableMappings.map((tableMapping) => ({
      key: columnMappingCoverageKey(application.id, tableMapping.sourceTable),
      application,
      route,
      tableMapping,
      targetConfigured: Boolean(route.targetDataSourceId && route.targetSchema.trim() && tableMapping.targetTable.trim())
    }));
  }), [applications, routes]);
  const columnMetadataQueries = useQueries({
    queries: columnMappingDescriptors.flatMap((descriptor) => ([
      {
        queryKey: keys.dataSources.columns(
          descriptor.application.dataSourceId,
          descriptor.tableMapping.sourceTable,
          descriptor.application.schema
        ),
        queryFn: () => fetchOperationColumns(
          descriptor.application.dataSourceId,
          descriptor.application.schema,
          descriptor.tableMapping.sourceTable
        ),
        enabled: opened && descriptor.targetConfigured,
        staleTime: 30_000,
        retry: false
      },
      {
        queryKey: keys.dataSources.columns(
          descriptor.route.targetDataSourceId,
          descriptor.tableMapping.targetTable,
          descriptor.route.targetSchema
        ),
        queryFn: () => fetchOperationColumns(
          descriptor.route.targetDataSourceId!,
          descriptor.route.targetSchema,
          descriptor.tableMapping.targetTable
        ),
        enabled: opened && descriptor.targetConfigured,
        staleTime: 30_000,
        retry: false
      }
    ]))
  });
  const columnMappingCoverage = new Map<string, ColumnMappingCoverage>();
  columnMappingDescriptors.forEach((descriptor, descriptorIndex) => {
    const sourceQuery = columnMetadataQueries[descriptorIndex * 2];
    const targetQuery = columnMetadataQueries[descriptorIndex * 2 + 1];
    const sourceColumns = sourceQuery?.data || [];
    const targetColumns = targetQuery?.data || [];
    const metadataError = sourceQuery?.isError
      ? `Source columns: ${queryError(sourceQuery.error)}`
      : targetQuery?.isError
        ? `Target columns: ${queryError(targetQuery.error)}`
        : null;
    columnMappingCoverage.set(descriptor.key, assessColumnMappingCoverage(
      descriptor.route,
      descriptor.tableMapping,
      sourceColumns,
      targetColumns,
      {
        configured: descriptor.targetConfigured,
        loading: descriptor.targetConfigured && Boolean(
          (sourceQuery?.isPending && !sourceQuery.data)
          || (targetQuery?.isPending && !targetQuery.data)
        ),
        error: metadataError,
        retry: () => {
          void Promise.all([sourceQuery?.refetch(), targetQuery?.refetch()]);
        }
      }
    ));
  });
  const generationSelectionReady = operationMode !== 'SYNTHETIC'
    || generationDatasetMode === 'FRESH'
    || reuseGenerationPlanId != null;
  const requiredRouteEntries = applications
    .map((application) => ({ application, route: routes.find((candidate) => candidate.systemName === application.label) }))
    .filter((entry): entry is { application: ApplicationSlice; route: ApplicationTarget } => Boolean(entry.route?.required));
  const routeReady = routes.length === applications.length
    && applications.length > 0
    && requiredRouteEntries.every(({ application, route }) => routeTargetReady(
      operationMode,
      application,
      route,
      availableDataSources,
      nativeLoadersQuery.data || [],
      columnMappingCoverage,
      fieldRules
    ));
  const readinessIssues = requiredRouteEntries.flatMap(({ application, route }) => routeReadinessIssues(
    operationMode,
    application,
    route,
    availableDataSources,
    nativeLoadersQuery.data || [],
    columnMappingCoverage,
    fieldRules
  ));
  const generationMappingIssues = syntheticRelationshipMappingIssues(
    operationMode,
    applications,
    relationships,
    fieldRules
  );
  const buildPlanReady = routeReady
    && baselinesReady
    && rowLimitValid
    && generationSelectionReady
    && generationMappingIssues.length === 0;
  const buildReadinessIssues = [
    ...readinessIssues,
    ...generationMappingIssues,
    ...(rowLimitError ? [rowLimitError] : []),
    ...(!generationSelectionReady ? ['Choose the completed synthetic release whose generated dataset should be reused.'] : []),
    ...(sourceBaselineRequired && baselineLoading ? ['Checking application schema baselines...'] : []),
    ...(sourceBaselineRequired && !baselineLoading ? baselineErrors : []),
    ...(sourceBaselineRequired && !baselineLoading && missingBaselines.length
      ? [`Capture an accepted schema baseline for ${missingBaselines.map((state) => state.application.label).join(', ')}.`]
      : []),
    ...(sourceBaselineRequired && !baselineLoading && blockingDrift.length
      ? [`Review and accept blocking schema drift in DataScope Guardrails for ${blockingDrift.map((state) => state.application.label).join(', ')}.`]
      : [])
  ];

  const schemaRoute = routes.find((route) => route.systemName === schemaBrowserFor);
  const schemasQuery = useQuery({
    queryKey: ['entity-operation-target-schemas', schemaRoute?.targetDataSourceId],
    queryFn: () => apiFetch<DataSourceSchema[]>(`/api/datasources/${schemaRoute?.targetDataSourceId}/schemas`),
    enabled: opened && Boolean(schemaRoute?.targetDataSourceId && schemaBrowserFor),
    staleTime: 30_000
  });
  const filteredTargetSources = useMemo(() => {
    const needle = browserSearch.trim().toLowerCase();
    return targetSources.filter((source) => !needle || `${source.name} ${source.kind} ${source.environment || ''}`.toLowerCase().includes(needle));
  }, [browserSearch, targetSources]);
  const filteredTargetSchemas = useMemo(() => {
    const needle = browserSearch.trim().toLowerCase();
    return (schemasQuery.data || [])
      .map((row) => String(row.schema || ''))
      .filter(Boolean)
      .filter((schema) => !needle || schema.toLowerCase().includes(needle));
  }, [browserSearch, schemasQuery.data]);

  const captureMissingBaselines = useMutation({
    mutationFn: async () => {
      const reason = baselineCaptureReason.trim();
      if (reason.length < 8) throw new Error('Enter an acceptance reason with at least 8 characters.');
      if (!missingBaselineDatasetIds.length) throw new Error('No application schema baseline needs to be captured.');
      return Promise.all(missingBaselineDatasetIds.map((datasetId) => apiPost<DriftReport>(
        `/api/datasets/${datasetId}/drift/baseline`,
        { reason }
      )));
    },
    onSuccess: (reports) => {
      setBaselineCaptureOpened(false);
      setBaselineCaptureReason('');
      notifications.show({
        color: 'green',
        title: 'Schema baselines captured',
        message: `${reports.length} application DataScope baseline${reports.length === 1 ? '' : 's'} accepted.`
      });
    },
    onError: showError('Could not capture schema baselines'),
    onSettled: async () => {
      await Promise.all(driftQueries.map((query) => query.refetch()));
    }
  });

  const executionPlanPayload = (mode: 'EXECUTE' | 'TEMPLATE') => ({
      name: planName.trim(),
      operationType: operationMode,
      maxRows: maxRowsValue,
      sourceEnvironment: 'PRODUCTION',
      targetEnvironment,
      environmentId,
      mode,
      ...(operationMode === 'SYNTHETIC' ? {
        generationDatasetMode,
        reuseGenerationPlanId: generationDatasetMode === 'REUSE_SAME' ? reuseGenerationPlanId : null
      } : {}),
      applicationTargets: routes
    });

  const saveJob = useMutation({
    mutationFn: () => apiPost<ExecutionPlan>(
      `/api/business-entities/${entity?.id}/execution-plans`,
      executionPlanPayload('TEMPLATE')
    ),
    onSuccess: async (saved) => {
      setSelectedSavedJobId(saved.id);
      await queryClient.invalidateQueries({ queryKey: ['entity-operation-enterprise', entity?.id] });
      notifications.show({
        color: 'green',
        title: 'Delivery job saved',
        message: 'Targets, table and column mappings, omitted columns, operation, and row settings can now be loaded again.'
      });
    },
    onError: showError('Could not save delivery job')
  });

  const createPlan = useMutation({
    mutationFn: () => apiPost<ExecutionPlan>(
      `/api/business-entities/${entity?.id}/execution-plans`,
      executionPlanPayload('EXECUTE')
    ),
    onSuccess: (created) => {
      setPlan(created);
      setLaunched(false);
      setRunMonitorView('OVERVIEW');
      setRunLogFocus(null);
      setSampleApplicationSlice(null);
      setSampleTableName(null);
      setActiveStep('REVIEW');
      const createdValidation = parseJson(created.validationJson);
      const createdReady = createdValidation.ready !== false;
      notifications.show({
        color: createdReady ? 'green' : 'red',
        title: createdReady ? 'Execution plan ready' : 'Execution plan needs changes',
        message: createdReady
          ? 'Every application route and field action is frozen for review.'
          : 'Review the failed preflight checks before requesting approval.'
      });
    },
    onError: showError('Could not build execution plan')
  });

  const requestApproval = useMutation({
    mutationFn: () => apiPost(`/api/business-entities/${entity?.id}/governance-requests`, {
      objectType: 'EXECUTION_PLAN',
      objectId: plan?.id,
      action: operationMode,
      riskLevel: operationMode === 'EXTRACT_ONLY' ? 'HIGH' : 'MEDIUM',
      comments: `Provision ${entity?.name || 'entity'} to ${targetEnvironment}`
    }),
    onSuccess: () => notifications.show({ color: 'blue', title: 'Approval requested', message: 'The execution plan is waiting for an authorized reviewer.' }),
    onError: showError('Could not request approval')
  });

  const launch = useMutation({
    mutationFn: () => apiPost(`/api/business-entities/execution-plans/${plan?.id}/launch`, {}),
    onSuccess: () => {
      if (plan?.id) queryClient.removeQueries({ queryKey: ['entity-execution-samples', plan.id] });
      if (plan?.id) queryClient.removeQueries({ queryKey: ['entity-execution-artifacts', plan.id] });
      setLaunched(true);
      setRunMonitorView('OVERVIEW');
      setRunLogFocus(null);
      setActiveStep('RUN');
      notifications.show({ color: 'green', title: 'Entity delivery launched', message: 'Application runs are now monitored independently.' });
    },
    onError: async (error) => {
      showError('Could not launch entity delivery')(error);
      const failedPlanId = plan?.id;
      if (!failedPlanId) return;
      const queryKey = ['entity-execution-plan', failedPlanId] as const;
      await queryClient.invalidateQueries({ queryKey, refetchType: 'none' });
      try {
        const refreshed = await queryClient.fetchQuery<ExecutionPlan>({
          queryKey,
          queryFn: () => apiFetch<ExecutionPlan>(`/api/business-entities/execution-plans/${failedPlanId}`)
        });
        setPlan(refreshed);
      } catch {
        // The launch error remains visible. Manual refresh can retry if the status request also failed.
      }
    }
  });

  const statusQuery = useQuery({
    queryKey: ['entity-execution-status', plan?.id],
    queryFn: () => apiFetch<ExecutionStatus>(`/api/business-entities/execution-plans/${plan?.id}/status`),
    enabled: Boolean(opened && plan?.id && launched),
    refetchInterval: (query) => {
      const status = String((query.state.data as ExecutionStatus | undefined)?.status || '').toUpperCase();
      return TERMINAL_STATES.has(status) ? false : 2_000;
    }
  });

  const planQuery = useQuery({
    queryKey: ['entity-execution-plan', plan?.id],
    queryFn: () => apiFetch<ExecutionPlan>(`/api/business-entities/execution-plans/${plan?.id}`),
    enabled: Boolean(opened && plan?.id && !launched),
    refetchInterval: (query) => String((query.state.data as ExecutionPlan | undefined)?.status || '').toUpperCase() === 'READY_FOR_APPROVAL' ? 3_000 : false
  });

  useEffect(() => {
    const refreshed = planQuery.data;
    if (refreshed?.id) setPlan((current) => current?.id === refreshed.id ? refreshed : current);
  }, [planQuery.data]);

  useEffect(() => {
    const planId = plan?.id;
    return () => {
      if (planId) queryClient.removeQueries({ queryKey: ['entity-execution-samples', planId] });
    };
  }, [plan?.id, queryClient]);

  useEffect(() => {
    if (!opened) queryClient.removeQueries({ queryKey: ['entity-execution-samples'] });
  }, [opened, queryClient]);

  useEffect(() => {
    if (activeStep === 'VALIDATE') return;
    if (plan?.id) queryClient.removeQueries({ queryKey: ['entity-execution-samples', plan.id] });
    setSampleApplicationSlice((current) => current === null ? current : null);
    setSampleTableName((current) => current === null ? current : null);
  }, [activeStep, plan?.id, queryClient]);

  const reconcile = useMutation({
    mutationFn: () => apiPost<ExecutionStatus>(`/api/business-entities/execution-plans/${plan?.id}/reconcile`, {}),
    onSuccess: (result) => {
      statusQuery.refetch();
      setActiveStep('VALIDATE');
      notifications.show({ color: 'green', title: 'Reconciliation passed', message: `${result.applications?.length || 0} application run(s) reconciled.` });
    },
    onError: showError('Reconciliation did not pass')
  });

  const reconciledExecution = sameExecutionPlan(reconcile.data, plan?.id) && executionReconciled(reconcile.data)
    ? reconcile.data
    : statusQuery.data;
  const reconciliationSucceeded = executionReconciled(reconciledExecution);
  const sampleRunSignature = executionSampleSignature(reconciledExecution);
  const sampleQueryKey = ['entity-execution-samples', plan?.id, sampleRunSignature] as const;
  const sampleQuery = useQuery({
    queryKey: sampleQueryKey,
    queryFn: () => apiFetch<ExecutionSampleResponse>(`/api/business-entities/execution-plans/${plan?.id}/samples?limit=5`),
    enabled: Boolean(opened && plan?.id && sampleRunSignature && activeStep === 'VALIDATE' && reconciliationSucceeded && canPreviewSamples),
    staleTime: 0,
    gcTime: 0,
    refetchOnWindowFocus: false,
    retry: false
  });

  const certify = useMutation({
    mutationFn: () => {
      if (!canCertifyRelease) throw new Error('DataScope management permission is required to certify this release.');
      const reviewToken = sampleQuery.data?.reviewToken?.trim();
      if (!reviewToken) throw new Error('Refresh and review the latest target sample before certification.');
      return apiPost<ExecutionStatus>(`/api/business-entities/execution-plans/${plan?.id}/certify`, { reviewToken });
    },
    onSuccess: () => {
      if (plan?.id) queryClient.removeQueries({ queryKey: ['entity-execution-samples', plan.id] });
      statusQuery.refetch();
      setActiveStep('LIFECYCLE');
      notifications.show({ color: 'green', title: 'Entity delivery certified', message: 'The coordinated release is ready to bookmark or reserve.' });
    },
    onError: showError('Could not certify delivery')
  });

  const createBookmark = useMutation({
    mutationFn: () => apiPost<SnapshotResult>(`/api/business-entities/${entity?.id}/snapshots`, {
      name: `${entity?.name || 'Entity'} certified ${targetEnvironment}`,
      snapshotType: 'ENTITY_BOOKMARK',
      captureMode: snapshotCaptureMode,
      note: `Certified execution plan ${plan?.id}`,
      retentionDays: 30
    }),
    onSuccess: (result) => {
      setSnapshot(result.snapshot || null);
      notifications.show({ color: 'green', title: 'Bookmark created', message: 'The certified state can now be reserved or rewound.' });
    },
    onError: showError('Could not create bookmark')
  });

  const reserve = useMutation({
    mutationFn: () => {
      if (demoReservationCaseCode && !demoReservationSelection.data)
        throw new Error('The selected demo scenario keys could not be loaded. Retry before reserving.');
      return apiPost<ReservationResult>(`/api/business-entities/${entity?.id}/reservations`, {
      name: `${entity?.name || 'Entity'} ${targetEnvironment} reservation`,
      snapshotId: snapshot?.id,
      purpose: `Testing from execution plan ${plan?.id}`,
      environment: targetEnvironment,
      environmentId,
      count: 1,
      ttlHours: 24,
      conflictPolicy: 'BLOCK',
      materializeCapsules: false,
      ...(demoReservationCaseCode ? {
        businessKeys: demoReservationSelection.data?.businessKeys,
        memberCriteria: demoReservationSelection.data?.memberCriteria
      } : {})
    });
    },
    onSuccess: (result) => {
      setReservation(result.reservation || null);
      if (result.reservation) queryClient.setQueryData<NonNullable<ReservationResult['reservation']>[]>(['entity-operation-reservations', entity?.id], items => [result.reservation!, ...(items || []).filter(item => item.id !== result.reservation?.id)]);
      void queryClient.invalidateQueries({ queryKey: ['entity-operation-reservations', entity?.id] });
      notifications.show({ color: 'green', title: 'Source record keys reserved', message: demoReservationCaseCode
        ? 'Keys were sampled only from this fictional scenario for 24 hours. This does not reserve the delivered QA dataset.'
        : 'The selected root and sampled source-member keys are reserved for 24 hours. This does not reserve the delivered QA dataset.' });
    },
    onError: showError('Could not reserve entity')
  });

  const release = useMutation({
    mutationFn: () => apiPost<ReservationResult>(`/api/business-entities/reservations/${reservation?.id}/release`, {}),
    onSuccess: (result) => {
      setReservation(result.reservation || { ...reservation, status: 'RELEASED' });
      queryClient.setQueryData<NonNullable<ReservationResult['reservation']>[]>(['entity-operation-reservations', entity?.id], items => items?.map(item => item.id === reservation?.id ? { ...item, status: 'RELEASED' } : item));
      void queryClient.invalidateQueries({ queryKey: ['entity-operation-reservations', entity?.id] });
      notifications.show({ color: 'green', title: 'Reservation released', message: 'The keys held by this reservation are available again. Other active reservations remain protected.' });
    },
    onError: showError('Could not release reservation')
  });

  const retryApplication = useMutation({
    mutationFn: ({ jobId, resume }: { jobId: number; resume: boolean }) => apiPost(`/api/business-entities/execution-plans/${plan?.id}/retry`, { jobId, resume }),
    onSuccess: (_result, variables) => {
      if (plan?.id) queryClient.removeQueries({ queryKey: ['entity-execution-samples', plan.id] });
      setRetryDraft(null);
      statusQuery.refetch();
      notifications.show({
        color: 'blue',
        title: variables.resume ? 'Resume submitted' : 'Retry submitted',
        message: variables.resume ? 'The frozen application route will continue from its committed checkpoint.' : 'A new application attempt was created from the frozen route.'
      });
    },
    onError: showError('Could not retry application run')
  });

  const previewRollback = useMutation({
    mutationFn: () => apiPost<RollbackPreview>(`/api/business-entities/snapshots/${snapshot?.id}/rollback`, {
      dryRun: true,
      targetVdbByDataSource: targetVdbPayload(applications, targetVdbs),
      reason: `Preview restore for execution plan ${plan?.id}`
    }),
    onSuccess: setRollbackPreview,
    onError: showError('Could not preview lifecycle restore')
  });

  const executeRollback = useMutation({
    mutationFn: () => apiPost<RollbackPreview>(`/api/business-entities/snapshots/${snapshot?.id}/rollback`, {
      dryRun: false,
      targetVdbByDataSource: targetVdbPayload(applications, targetVdbs),
      reason: `Restore certified entity state from execution plan ${plan?.id}`,
      confirmText: rollbackConfirm
    }),
    onSuccess: (result) => {
      setRollbackPreview(result);
      notifications.show({ color: 'green', title: 'Restore started', message: `${result.executed || 0} application target(s) submitted for refresh/rewind.` });
    },
    onError: showError('Could not restore entity state')
  });

  const parsedPlan = parseJson(plan?.planJson);
  const validation = parseJson(plan?.validationJson);
  const applicationSlices = Array.isArray(parsedPlan.applicationSlices) ? parsedPlan.applicationSlices as Array<Record<string, unknown>> : [];
  const frozenMaxRows = positiveInteger(parsedPlan.maxRows);
  const frozenGenerationMode = String(parsedPlan.generationDatasetMode || generationDatasetMode).toUpperCase();
  const frozenReusePlanId = positiveInteger(parsedPlan.reuseGenerationPlanId) || reuseGenerationPlanId;
  const frozenReusePlan = reusableGenerationPlans.find((candidate) => candidate.id === frozenReusePlanId);
  const status = statusQuery.data;
  const retryContext = retryDraft ? runFailureContext(retryDraft.run) : null;
  const planReady = validation.ready !== false;
  const planErrors = Array.isArray(validation.errors)
    ? validation.errors.map((error) => String(error)).filter(Boolean)
    : [];
  const planStatus = String(plan?.status || '').toUpperCase();
  const planLaunchFailed = planStatus === 'LAUNCH_FAILED';
  const planApproved = ['APPROVED', 'SUBMITTED'].includes(planStatus);
  const planLaunchable = planReady && planApproved;
  const currentExecutionStatus = String(status?.status || '').toUpperCase();
  const runTerminal = TERMINAL_STATES.has(currentExecutionStatus);
  const hasOutputReceivers = applicationSlices.some((slice) => savedTargetType(slice.targetType) !== 'DATABASE')
    || routes.some((route) => savedTargetType(route.targetType) !== 'DATABASE');
  const artifactsQuery = useQuery({
    queryKey: ['entity-execution-artifacts', plan?.id],
    queryFn: () => apiFetch<ExecutionArtifactsResponse | ExecutionArtifact[]>(`/api/business-entities/execution-plans/${plan?.id}/artifacts`),
    enabled: Boolean(opened && launched && plan?.id && hasOutputReceivers && activeStep === 'RUN'),
    refetchInterval: runTerminal ? false : 2_000,
    retry: false
  });
  const artifacts = Array.isArray(artifactsQuery.data)
    ? artifactsQuery.data
    : artifactsQuery.data?.items || [];
  const completed = ['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'RECONCILED', 'CERTIFIED'].includes(currentExecutionStatus) || reconciliationSucceeded;
  const reconciled = reconciliationSucceeded;
  const certified = executionCertified(status) || (sameExecutionPlan(certify.data, plan?.id) && executionCertified(certify.data));
  const runLogApplications = Array.from((status?.applications || []).reduce((scopes, run) => {
    const applicationSlice = String(run.applicationSlice || '').trim();
    if (!applicationSlice) return scopes;
    scopes.set(applicationSlice, {
      applicationSlice,
      label: String(run.applicationSliceLabel || run.name || applicationSlice)
    });
    return scopes;
  }, new Map<string, ExecutionRunLogApplication>()).values());
  const sampleApplications = useMemo(() => sampleQuery.data?.applications || [], [sampleQuery.data]);
  const selectedSampleApplication = sampleApplications.find((application) => application.applicationSlice === sampleApplicationSlice)
    || sampleApplications[0]
    || null;
  const sampleTables = selectedSampleApplication?.tables || [];
  const selectedSampleArtifacts = selectedSampleApplication?.artifacts || [];
  const selectedSampleTable = sampleTables.find((table) => table.targetTable === sampleTableName)
    || sampleTables[0]
    || null;
  const sampleBlockingErrors = sampleValidationErrors(sampleQuery.data);
  const reviewToken = sampleQuery.data?.reviewToken?.trim() || '';
  const sampleCertificationBlockers = [
    ...sampleBlockingErrors,
    ...(sampleQuery.isSuccess && !reviewToken ? ['The sample review token is missing. Refresh the latest reconciled release sample.'] : [])
  ];
  const sampleCanCertify = canPreviewSamples
    && canCertifyRelease
    && sampleQuery.isSuccess
    && !sampleQuery.isFetching
    && sampleCertificationBlockers.length === 0;

  useEffect(() => {
    if (!sampleApplications.length) {
      if (sampleApplicationSlice !== null) setSampleApplicationSlice(null);
      return;
    }
    if (!sampleApplications.some((application) => application.applicationSlice === sampleApplicationSlice)) {
      setSampleApplicationSlice(sampleApplications[0].applicationSlice);
    }
  }, [sampleApplicationSlice, sampleApplications]);

  useEffect(() => {
    const tables = selectedSampleApplication?.tables || [];
    if (!tables.length) {
      if (sampleTableName !== null) setSampleTableName(null);
      return;
    }
    if (!tables.some((table) => table.targetTable === sampleTableName)) {
      setSampleTableName(tables[0].targetTable);
    }
  }, [sampleTableName, selectedSampleApplication]);

  const columnMapperApplication = columnMapperFor
    ? applications.find((application) => application.label === columnMapperFor.systemName) || null
    : null;
  const columnMapperRoute = columnMapperFor
    ? routes.find((route) => route.systemName === columnMapperFor.systemName) || null
    : null;
  const columnMapperTable = columnMapperFor && columnMapperRoute
    ? columnMapperRoute.targetTableMappings.find((mapping) => samePhysicalIdentifier(mapping.sourceTable, columnMapperFor.sourceTable)) || null
    : null;

  function updateRoute(systemName: string, patch: Partial<ApplicationTarget>) {
    setRoutes((current) => current.map((route) => route.systemName === systemName ? { ...route, ...patch } : route));
    setPlan(null);
    setLaunched(false);
    setRunMonitorView('OVERVIEW');
    setRunLogFocus(null);
    setSnapshot(null);
    setReservation(null);
  }

  async function selectLoadAction(application: ApplicationSlice, value: string | null) {
    const nextAction = value || 'INSERT';
    if (nextAction !== 'IN_PLACE') {
      updateRoute(application.label, {
        loadAction: nextAction,
        confirmInPlaceSubsetDelete: false
      });
      return;
    }

    const accepted = await confirm({
      title: 'In-place masking changes the source',
      danger: true,
      okText: 'Use in-place masking',
      message: `TDM Nexus will mask the source tables in ${application.dataSourceName} / ${application.schema}; no copy is created.\n\nBecause this entity run has a driver row limit or subset criteria, rows outside the selected scope may be permanently deleted from those source tables. Use this only on a recoverable, non-production copy. Continue?`
    });
    if (!accepted) return;

    updateRoute(application.label, {
      targetType: 'DATABASE',
      targetDataSourceId: application.dataSourceId,
      targetSchema: application.schema,
      loadAction: 'IN_PLACE',
      targetPrep: 'NONE',
      loaderStrategy: 'JDBC',
      targetTableMappings: application.tables.map((table) => ({ sourceTable: table, targetTable: table })),
      targetColumnMappings: [],
      confirmInPlaceSubsetDelete: true
    });
  }

  function saveColumnMappings(mappings: TargetColumnMapping[]) {
    if (!columnMapperFor || !columnMapperRoute) return;
    const retained = (columnMapperRoute.targetColumnMappings || []).filter(
      (mapping) => !samePhysicalIdentifier(mapping.sourceTable, columnMapperFor.sourceTable)
    );
    updateRoute(columnMapperFor.systemName, { targetColumnMappings: [...retained, ...mappings] });
    setColumnMapperFor(null);
  }

  function loadSavedJob(candidate: EnterpriseExecutionPlan) {
    const frozen = parseJson(candidate.planJson);
    const frozenSlices = Array.isArray(frozen.applicationSlices)
      ? frozen.applicationSlices.filter(isRecord)
      : [];
    const restoredRoutes: ApplicationTarget[] = [];
    const missingApplications: string[] = [];
    for (const application of applications) {
      const matchingSlices = frozenSlices.filter((slice) => sameIdentifier(String(slice.label || ''), application.label));
      if (matchingSlices.length !== 1) {
        missingApplications.push(application.label);
        continue;
      }
      restoredRoutes.push(savedSliceRoute(application, matchingSlices[0]));
    }
    if (missingApplications.length || restoredRoutes.length !== applications.length) {
      notifications.show({
        color: 'red',
        title: 'Saved job does not match this architecture',
        message: `The published application set changed for: ${missingApplications.join(', ') || 'this entity'}. Open the job after restoring compatible application members.`
      });
      return;
    }

    const savedOperation = savedOperationMode(candidate.operationType || frozen.operationType);
    const savedRows = positiveInteger(frozen.generationRowsPerTable ?? frozen.maxRows);
    const savedEnvironment = String(candidate.targetEnvironment || frozen.targetEnvironment || 'SIT').trim() || 'SIT';
    const savedGenerationMode = String(frozen.generationDatasetMode || 'FRESH').toUpperCase() === 'REUSE_SAME'
      ? 'REUSE_SAME'
      : 'FRESH';
    const savedReusePlanId = positiveInteger(frozen.reuseGenerationPlanId);

    setSelectedSavedJobId(candidate.id);
    setPlanName(candidate.name);
    setTargetEnvironment(savedEnvironment);
    setEnvironmentId(positiveInteger(frozen.environmentId));
    setOperationMode(savedOperation);
    // A saved null means no requested cap, not the new-form default of 1,000.
    setMaxRows(savedRows ?? '');
    setGenerationDatasetMode(savedGenerationMode);
    setReuseGenerationPlanId(savedGenerationMode === 'REUSE_SAME' ? savedReusePlanId : null);
    setRoutes(restoredRoutes);
    setPlan(null);
    setLaunched(false);
    setRunMonitorView('OVERVIEW');
    setRunLogFocus(null);
    setSnapshot(null);
    setReservation(null);
    setColumnMapperFor(null);
    notifications.show({
      color: 'blue',
      title: 'Saved job loaded',
      message: 'The reusable setup is restored. Live source and target metadata is being checked before a new plan can be built.'
    });
  }

  function openPriorRun(candidate: EnterpriseExecutionPlan) {
    setEnvironmentId(positiveInteger(parseJson(candidate.planJson).environmentId));
    setPlanName(candidate.name);
    setTargetEnvironment(String(candidate.targetEnvironment || targetEnvironment).trim() || targetEnvironment);
    setOperationMode(savedOperationMode(candidate.operationType || parseJson(candidate.planJson).operationType));
    setPlan(candidate);
    setLaunched(true);
    setRunMonitorView('LOGS');
    setRunLogFocus(null);
    setSampleApplicationSlice(null);
    setSampleTableName(null);
    setActiveStep('RUN');
    notifications.show({
      color: 'blue',
      title: 'Prior run opened',
      message: `Plan #${candidate.id} status, application attempts, and retained logs are loading. Current target-route edits were not replaced.`
    });
  }

  function openRunLogs(applicationSlice?: string | null, table?: string | null) {
    setRunLogFocus({ applicationSlice: applicationSlice || null, table: table || null });
    setRunMonitorView('LOGS');
  }

  function refreshSamples() {
    return queryClient.resetQueries({ queryKey: sampleQueryKey, exact: true });
  }

  function stepAvailable(step: StepKey) {
    if (step === 'TARGETS') return true;
    if (step === 'REVIEW' || step === 'APPROVAL') return Boolean(plan);
    if (step === 'RUN') return Boolean(plan && planReady);
    if (step === 'RECONCILE') return completed;
    if (step === 'VALIDATE') return reconciled || certified;
    return certified;
  }

  return (
    <>
      <Modal
        opened={opened}
        onClose={() => { queryClient.removeQueries({ queryKey: ['entity-execution-samples'] }); setRetryDraft(null); setSampleApplicationSlice(null); setSampleTableName(null); onClose(); }}
        fullScreen
        title={<Group gap="sm"><IconRoute size={20} /><div><Text fw={800}>{entity?.name || 'Entity'} delivery</Text><Text size="xs" c="dimmed">One governed run, independently routed application targets</Text></div></Group>}
        classNames={{ body: 'entity-operation-modal-body', header: 'entity-operation-modal-header' }}
      >
        <div className="entity-operation-shell">
          <nav className="entity-operation-steps" aria-label="Entity delivery steps">
            {STEPS.map((step, index) => {
              const active = activeStep === step.key;
              const available = stepAvailable(step.key);
              return (
                <button key={step.key} type="button" className={active ? 'active' : ''} aria-current={active ? 'step' : undefined} disabled={!available} onClick={() => available && setActiveStep(step.key)}>
                  <span>{index + 1}</span>{step.label}
                </button>
              );
            })}
          </nav>

          <section className="entity-operation-context">
            <div className="entity-operation-context-run">
              <TextInput label="Run name" value={planName} readOnly={activeStep !== 'TARGETS'} onChange={(event) => { setPlanName(event.currentTarget.value); setPlan(null); setLaunched(false); }} spellCheck={false} />
            </div>
            <ArchitectureSearchChoice
              className="entity-operation-context-environment"
              label="Target environment"
              value={environmentId ? `managed:${environmentId}` : targetEnvironment}
              options={[...(environmentsQuery.data || []).filter(e => e.active).map(e => ({ value: `managed:${e.id}`, label: e.name, description: `${e.connections.length} applications · up to ${e.maxEntitiesPerTask.toLocaleString()} entities` })), ...ENVIRONMENT_OPTIONS.map(e => ({ ...e, description: 'Legacy label — no managed environment selected' }))]}
              modalTitle="Choose target environment"
              searchPlaceholder="Search environments"
              disabled={activeStep !== 'TARGETS'}
              onChange={(value) => {
                const selected = environmentsQuery.data?.find(e => `managed:${e.id}` === value);
                setEnvironmentId(selected?.id || null); setTargetEnvironment(selected?.name || value || 'SIT');
                if (selected) setRoutes(current => current.map(route => {
                  const target = selected.connections.find(c => c.applicationKey === route.systemName);
                  return target ? { ...route, targetDataSourceId: target.dataSourceId, targetSchema: target.schemaName, policyId: route.policyId || selected.defaultPolicyId } : route;
                }));
                setPlan(null); setLaunched(false);
              }}
            />
            <ArchitectureSearchChoice
              className="entity-operation-context-operation"
              label="Operation"
              value={operationMode}
              options={OPERATION_OPTIONS}
              modalTitle="Choose delivery operation"
              searchPlaceholder="Search mask, generate, extract, or passthrough"
              disabled={activeStep !== 'TARGETS'}
              onChange={(value) => {
                const nextMode = (value as OperationMode) || 'SUBSET_MASK';
                setOperationMode(nextMode);
                if (nextMode === 'SYNTHETIC') {
                  setBaselineCaptureOpened(false);
                  setBaselineCaptureReason('');
                }
                if (nextMode !== 'SUBSET_MASK') {
                  setRoutes((current) => current.map((route) => route.loadAction === 'IN_PLACE' ? {
                    ...route,
                    targetDataSourceId: null,
                    targetSchema: '',
                    loadAction: 'INSERT',
                    targetPrep: 'NONE',
                    loaderStrategy: 'AUTO',
                    targetColumnMappings: [],
                    confirmInPlaceSubsetDelete: false
                  } : route));
                }
                setPlan(null);
                setLaunched(false);
              }}
            />
            <div className="entity-operation-context-facts">
              <div><Text size="xs" c="dimmed" tt="uppercase" fw={800}>Applications</Text><Badge variant="light">{applications.length}</Badge></div>
              <div><Text size="xs" c="dimmed" tt="uppercase" fw={800}>Plan</Text><Badge color={planApproved ? 'green' : planLaunchFailed ? 'red' : plan ? 'yellow' : 'gray'} variant="light">{plan?.status || 'NOT BUILT'}</Badge></div>
            </div>
          </section>

          {activeStep === 'TARGETS' ? (
            <section className="entity-operation-stage entity-operation-targets-stage">
              <StageHeader title="Route each application" description="Choose a database, downloadable artifact, or governed API receiver independently for every application." />
              <div className="entity-operation-reuse">
              <div className="entity-plan-guardrails entity-saved-job-control">
                <IconFolderOpen size={20} />
                <Group justify="space-between" align="flex-end" wrap="wrap" style={{ flex: 1 }}>
                  <div className="entity-saved-job-choice">
                    <ArchitectureSearchChoice
                      label="Saved job"
                      value={selectedSavedJobId == null ? null : String(selectedSavedJobId)}
                      options={savedJobOptions}
                      placeholder={enterpriseQuery.isPending ? 'Loading saved jobs…' : 'Choose a saved job'}
                      modalTitle="Choose saved delivery job"
                      searchPlaceholder="Search jobs, operations, or environments"
                      emptyMessage="No saved jobs exist for this entity yet. Complete the setup below, then choose Save job."
                      disabled={enterpriseQuery.isPending}
                      clearable
                      onChange={(value) => {
                        if (!value) {
                          setSelectedSavedJobId(null);
                          return;
                        }
                        const selectedId = Number(value);
                        const selected = savedJobs.find((candidate) => candidate.id === selectedId);
                        if (selected) loadSavedJob(selected);
                      }}
                    />
                  </div>
                  {enterpriseQuery.isError ? <Button size="xs" variant="default" onClick={() => { void enterpriseQuery.refetch(); }}>Retry saved jobs</Button> : null}
                </Group>
              </div>
              <div className="entity-plan-guardrails entity-prior-run-control">
                <IconHistory size={20} />
                <Group justify="space-between" align="flex-end" wrap="wrap" style={{ flex: 1 }}>
                  <div className="entity-saved-job-choice">
                    <ArchitectureSearchChoice
                      label="Prior run"
                      value={launched && plan && priorRunPlans.some((candidate) => candidate.id === plan.id) ? String(plan.id) : null}
                      options={priorRunOptions}
                      placeholder={enterpriseQuery.isPending ? 'Loading prior runs…' : 'Search prior runs'}
                      modalTitle="Open prior coordinated run"
                      searchPlaceholder="Search run name, plan id, operation, environment, or status"
                      emptyMessage="No running or completed coordinated runs are available for this entity."
                      disabled={enterpriseQuery.isPending || enterpriseQuery.isError}
                      onChange={(value) => {
                        const selectedId = value ? Number(value) : null;
                        const selected = priorRunPlans.find((candidate) => candidate.id === selectedId);
                        if (selected) openPriorRun(selected);
                      }}
                    />
                  </div>
                </Group>
              </div>
              </div>
              <div className="entity-operation-volume">
                  <NumberInput
                    label={`${rowLimitLabel(operationMode)}${rowLimitRequired ? '' : ' (optional)'}`}
                    description={environmentId != null && operationMode !== 'SYNTHETIC'
                      ? 'This managed environment requires a bounded driver count to enforce its per-task quota. Saved criteria and table limits still apply.'
                      : rowLimitExplanation(operationMode)}
                    aria-label={rowLimitLabel(operationMode)}
                    value={maxRows}
                    placeholder={rowLimitRequired ? 'Enter row count' : 'No row limit'}
                    min={1}
                    step={100}
                    allowDecimal={false}
                    allowNegative={false}
                    thousandSeparator=","
                    disabled={operationMode === 'SYNTHETIC' && generationDatasetMode === 'REUSE_SAME'}
                    error={rowLimitError}
                    onChange={(value) => { setMaxRows(value); setPlan(null); setLaunched(false); }}
                  />
              {operationMode === 'SYNTHETIC' ? (
                <div className="entity-operation-generation">
                  <Group align="flex-end" wrap="wrap" style={{ flex: 1 }} grow>
                    <ArchitectureSearchChoice
                      label="Generated dataset"
                      value={generationDatasetMode}
                      options={GENERATION_DATASET_OPTIONS}
                      modalTitle="Choose generated dataset behavior"
                      searchPlaceholder="Search fresh or reuse"
                      onChange={(value) => {
                        const nextMode = (value as GenerationDatasetMode) || 'FRESH';
                        setGenerationDatasetMode(nextMode);
                        if (nextMode === 'FRESH') setReuseGenerationPlanId(null);
                        setPlan(null);
                        setLaunched(false);
                      }}
                    />
                    {generationDatasetMode === 'REUSE_SAME' ? (
                      <ArchitectureSearchChoice
                        label="Reuse from release"
                        value={reuseGenerationPlanId == null ? null : String(reuseGenerationPlanId)}
                        options={reusableGenerationOptions}
                        placeholder={enterpriseQuery.isPending ? 'Loading completed releases…' : 'Choose a completed release'}
                        modalTitle="Choose generated release to reuse"
                        searchPlaceholder="Search release name, id, or status"
                        emptyMessage="No completed compatible synthetic releases are available."
                        disabled={enterpriseQuery.isPending || enterpriseQuery.isError}
                        onChange={(value) => {
                          const selectedId = value ? Number(value) : null;
                          setReuseGenerationPlanId(selectedId && Number.isFinite(selectedId) ? selectedId : null);
                          const selected = reusableGenerationPlans.find((candidate) => candidate.id === selectedId);
                          const frozen = parseJson(selected?.planJson);
                          const frozenRows = positiveInteger(frozen.generationRowsPerTable ?? frozen.maxRows);
                          if (frozenRows) setMaxRows(frozenRows);
                          setPlan(null);
                          setLaunched(false);
                        }}
                      />
                    ) : null}
                  </Group>
                </div>
              ) : null}
              </div>
              <Text size="xs" c="dimmed">{operationExplanation(operationMode)}</Text>
              {sourceBaselineRequired ? (
                <details className="entity-operation-baselines" open={Boolean(missingBaselines.length || baselineErrors.length || blockingDrift.length)}>
                  <summary>
                    <IconShieldCheck size={16} />
                    <Text span size="sm" fw={650}>Source schema checks</Text>
                    <Badge size="sm" color={baselineLoading ? 'gray' : baselineErrors.length || blockingDrift.length ? 'red' : missingBaselines.length ? 'yellow' : 'green'} variant="light">
                      {baselineLoading ? 'Checking' : baselineErrors.length || blockingDrift.length ? 'Needs review' : missingBaselines.length ? 'Baseline required' : 'Ready'}
                    </Badge>
                  </summary>
                  <Stack gap={7} style={{ flex: 1 }}>
                  <Group justify="space-between" align="center" wrap="wrap">
                    <div>
                      <Text size="sm" fw={800}>Accepted source-schema baselines</Text>
                      <Text size="xs" c="dimmed">Each compiled application DataScope must have an accepted metadata baseline before a plan can be built.</Text>
                    </div>
                    {missingBaselines.length ? (
                      <Button
                        size="xs"
                        variant="light"
                        disabled={!can('provision.approve') || baselineLoading}
                        title={can('provision.approve') ? undefined : 'Provision approval permission is required.'}
                        onClick={() => { setBaselineCaptureReason(''); setBaselineCaptureOpened(true); }}
                      >
                        Capture missing baselines
                      </Button>
                    ) : null}
                    {baselineErrors.length ? (
                      <Button size="xs" variant="default" onClick={() => { void entityDatasetQuery.refetch(); void Promise.all(driftQueries.map((query) => query.refetch())); }}>
                        Retry baseline check
                      </Button>
                    ) : null}
                  </Group>
                  <Group gap="xs" wrap="wrap">
                    {baselineStates.map((state) => (
                      <Badge
                        key={state.application.id}
                        color={state.loading ? 'gray' : state.error || state.report?.blocking ? 'red' : state.report?.baselineRequired ? 'yellow' : 'green'}
                        variant="light"
                      >
                        {state.application.label} · {state.loading
                          ? 'CHECKING'
                          : state.error
                            ? 'ERROR'
                            : state.report?.baselineRequired
                              ? 'BASELINE REQUIRED'
                              : state.report?.blocking
                                ? 'BLOCKING DRIFT'
                              : `BASELINE v${state.report?.baseline?.version || '?'}`}
                      </Badge>
                    ))}
                  </Group>
                  {!can('provision.approve') && missingBaselines.length ? <Text size="xs" c="orange">An authorized provision approver must capture the missing baselines.</Text> : null}
                  {blockingDrift.length ? <Text size="xs" c="red">Blocking drift must be reviewed and accepted in each application&apos;s DataScope Guardrails; capturing a fresh baseline here is not offered as a shortcut.</Text> : null}
                  </Stack>
                </details>
              ) : (
                <Text size="xs" c="dimmed">Source baseline not required for generation. Target readiness and generator rules are checked before execution.</Text>
              )}
              {applications.length > 1 ? <TextInput
                className="entity-operation-route-search"
                leftSection={<IconSearch size={16} />}
                aria-label="Find an application route"
                placeholder="Find an application, database, schema, or table"
                value={routeSearch}
                onChange={(event) => setRouteSearch(event.currentTarget.value)}
                rightSection={routeSearch ? <Button size="compact-xs" variant="subtle" aria-label="Clear application search" onClick={() => setRouteSearch('')}><IconX size={14} /></Button> : undefined}
              /> : null}
              <div className="entity-route-list">
                {applications.map((application) => {
                  const matchesSearch = `${application.label} ${application.dataSourceName} ${application.schema} ${application.tables.join(' ')}`.toLowerCase().includes(routeSearch.trim().toLowerCase());
                  if (!matchesSearch) return null;
                  const route = routes.find((candidate) => candidate.systemName === application.label);
                  const source = (dataSourcesQuery.data || []).find((candidate) => candidate.id === application.dataSourceId);
                  const target = availableDataSources.find((candidate) => candidate.id === route?.targetDataSourceId);
                  const inPlace = route?.loadAction === 'IN_PLACE';
                  return (
                    <article className="entity-route-card" key={application.id}>
                      <header className="entity-route-card-header">
                        <div className="entity-route-source-summary">
                          <span className="entity-route-source-icon"><IconDatabase size={18} /></span>
                          <div>
                            <Group gap="xs"><Text fw={850}>{application.label}</Text><Badge variant="light" size="sm">{source?.kind || 'DATABASE'} · {application.tables.length} tables</Badge></Group>
                            <Text size="sm" c="dimmed">Source · {application.dataSourceName} / {application.schema}</Text>
                          </div>
                        </div>
                        <div className="entity-route-card-status">
                          {route ? <ReceiverReadiness operationMode={operationMode} application={application} route={route} target={target} loaders={nativeLoadersQuery.data || []} /> : null}
                          <Switch size="xs" label="Required" checked={route?.required ?? true} onChange={(event) => updateRoute(application.label, { required: event.currentTarget.checked })} />
                        </div>
                      </header>
                      <div className="entity-route-target-editor">
                        <div className="entity-route-editor-grid">
                          <ArchitectureSearchChoice
                            className="entity-route-target-type"
                            label="Target type"
                            value={savedTargetType(route?.targetType)}
                            options={TARGET_TYPE_OPTIONS}
                            modalTitle={`Choose target type for ${application.label}`}
                            searchPlaceholder="Search database, Excel, CSV, JSON, SQL, or API"
                            onChange={(value) => {
                              const targetType = savedTargetType(value);
                              updateRoute(application.label, {
                                targetType,
                                outputConfiguration: defaultOutputConfiguration(application.label, targetType),
                                ...(targetType === 'DATABASE'
                                  ? {}
                                  : { loadAction: 'INSERT', targetPrep: 'NONE', loaderStrategy: 'AUTO', confirmInPlaceSubsetDelete: false })
                              });
                            }}
                          />
                          {savedTargetType(route?.targetType) === 'DATABASE' ? (
                            <>
                          <div className="entity-route-field entity-route-field-database">
                            <Text component="span" className="entity-route-field-label">Target database</Text>
                            <Button variant="default" fullWidth className="entity-route-picker" leftSection={<IconDatabase size={16} />} disabled={inPlace} onClick={() => { setBrowserSearch(''); setTargetBrowserFor(application.label); }}>
                              {target ? `${target.name} · ${target.kind}` : 'Choose target database'}
                            </Button>
                          </div>
                          <div className="entity-route-field entity-route-field-schema">
                            <Text component="span" className="entity-route-field-label">Target schema</Text>
                            <Button variant="default" fullWidth className="entity-route-picker" disabled={!route?.targetDataSourceId || inPlace} onClick={() => { setBrowserSearch(''); setSchemaBrowserFor(application.label); }}>
                              {route?.targetSchema || 'Choose schema'}
                            </Button>
                          </div>
                          <ArchitectureSearchChoice
                            label="Load action"
                            value={route?.loadAction || 'INSERT'}
                            options={loadActionOptions}
                            modalTitle={`Choose load action for ${application.label}`}
                            onChange={(value) => { void selectLoadAction(application, value); }}
                          />
                          <ArchitectureSearchChoice
                            label="Target preparation"
                            value={route?.targetPrep || 'NONE'}
                            options={TARGET_PREP_OPTIONS}
                            modalTitle={`Choose target preparation for ${application.label}`}
                            searchPlaceholder="Search target preparation"
                            disabled={inPlace}
                            onChange={(value) => updateRoute(application.label, { targetPrep: value || 'NONE' })}
                          />
                            </>
                          ) : isFileTarget(route?.targetType) ? (
                            <FileOutputEditor
                              application={application}
                              route={route!}
                              onChange={(patch) => updateRoute(application.label, {
                                outputConfiguration: { ...(route?.outputConfiguration || {}), ...patch }
                              })}
                            />
                          ) : (
                            <HttpApiOutputEditor
                              application={application}
                              route={route!}
                              onChange={(patch) => updateRoute(application.label, {
                                outputConfiguration: { ...(route?.outputConfiguration || {}), ...patch }
                              })}
                            />
                          )}
                          <ArchitectureSearchChoice
                            label="Masking policy"
                            value={route?.policyId ? String(route.policyId) : null}
                            options={policyOptions}
                            placeholder={operationMode === 'EXTRACT_ONLY' || operationMode === 'SYNTHETIC' ? 'Not used for this operation' : 'Choose masking policy'}
                            modalTitle={`Choose masking policy for ${application.label}`}
                            searchPlaceholder="Search masking policies"
                            emptyMessage="No matching masking policies."
                            clearable
                            disabled={operationMode === 'EXTRACT_ONLY' || operationMode === 'SYNTHETIC'}
                            onChange={(value) => updateRoute(application.label, { policyId: value ? Number(value) : null })}
                          />
                          {savedTargetType(route?.targetType) === 'DATABASE' ? (
                            <ArchitectureSearchChoice
                              label="Loader strategy"
                              value={route?.loaderStrategy || 'AUTO'}
                              options={LOADER_OPTIONS}
                              modalTitle={`Choose loader strategy for ${application.label}`}
                              searchPlaceholder="Search loader strategies"
                              disabled={inPlace}
                              onChange={(value) => updateRoute(application.label, { loaderStrategy: (value as LoaderChoice) || 'AUTO' })}
                            />
                          ) : null}
                          <MultiSelect
                            className="entity-route-validation"
                            label="Validation rules"
                            aria-label="Target validation rules"
                            data={[{ value: 'ROW_COUNT', label: 'Row counts' }, { value: 'REFERENTIAL_INTEGRITY', label: 'Referential integrity' }, { value: 'PRIVACY', label: 'Privacy checks' }, { value: 'CHECKSUM', label: 'Checksums' }]}
                            value={route?.validationRules || []}
                            onChange={(value) => updateRoute(application.label, { validationRules: value })}
                            placeholder="Choose required target validation"
                            searchable
                            hidePickedOptions
                            nothingFoundMessage="No matching validation rules"
                          />
                        </div>
                        {inPlace ? (
                          <Alert mt="sm" color={route?.confirmInPlaceSubsetDelete ? 'orange' : 'red'} icon={<IconAlertTriangle size={18} />}>
                            <Group justify="space-between" align="center" wrap="wrap">
                              <div>
                                <Text size="sm" fw={800}>Source tables will be changed in place</Text>
                                <Text size="xs">
                                  No target copy is created. The database and schema are locked to {application.dataSourceName} / {application.schema}. Masked values overwrite source values, and rows outside the selected subset or driver row limit may be permanently deleted.
                                </Text>
                                {String(source?.role || '').toUpperCase() !== 'BOTH' ? (
                                  <Text size="xs" fw={750} c="red" mt={4}>This connection is {String(source?.role || 'SOURCE').toUpperCase()}-only. Change its connection role to BOTH before building this in-place plan.</Text>
                                ) : null}
                              </div>
                              <Group gap="xs">
                                <Badge color={route?.confirmInPlaceSubsetDelete ? 'orange' : 'red'} variant="light">
                                  {route?.confirmInPlaceSubsetDelete ? 'DESTRUCTIVE SCOPE CONFIRMED' : 'CONFIRMATION REQUIRED'}
                                </Badge>
                                {!route?.confirmInPlaceSubsetDelete ? (
                                  <Button size="xs" color="red" variant="light" onClick={() => { void selectLoadAction(application, 'IN_PLACE'); }}>Confirm in-place changes</Button>
                                ) : null}
                              </Group>
                            </Group>
                          </Alert>
                        ) : null}
                        {route && savedTargetType(route.targetType) === 'DATABASE' ? (
                          <details className="entity-route-mappings">
                            <summary><Text span size="sm" fw={750}>Physical table mappings ({route.targetTableMappings.length})</Text></summary>
                            <Stack gap="xs" mt="xs">
                              {route.targetTableMappings.map((mapping, mappingIndex) => (
                                <div className="entity-route-table-mapping" key={`${mapping.sourceTable}-${mappingIndex}`}>
                                  <TextInput aria-label={`Source table ${mapping.sourceTable}`} value={mapping.sourceTable} readOnly />
                                  <IconArrowRight size={15} />
                                  <TextInput
                                    aria-label={`Target table for ${mapping.sourceTable}`}
                                    value={mapping.targetTable}
                                    readOnly={inPlace}
                                    onChange={(event) => updateRoute(application.label, {
                                      targetTableMappings: route.targetTableMappings.map((candidate, index) => index === mappingIndex ? { ...candidate, targetTable: event.currentTarget.value } : candidate),
                                      targetColumnMappings: (route.targetColumnMappings || []).filter((columnMapping) => !samePhysicalIdentifier(columnMapping.sourceTable, mapping.sourceTable))
                                    })}
                                  />
                                  {inPlace ? <Badge variant="light" color="orange">SAME SOURCE TABLE</Badge> : <TargetColumnMappingStatus
                                    coverage={columnMappingCoverage.get(columnMappingCoverageKey(application.id, mapping.sourceTable))}
                                  />}
                                  {!inPlace ? <Button
                                    type="button"
                                    size="xs"
                                    variant="light"
                                    leftSection={<IconColumns size={15} />}
                                    disabled={!route.targetDataSourceId || !route.targetSchema.trim() || !mapping.targetTable.trim()}
                                    title={!route.targetDataSourceId || !route.targetSchema.trim() || !mapping.targetTable.trim()
                                      ? 'Choose a target database, schema, and table first.'
                                      : `Map columns for ${mapping.sourceTable}`}
                                    onClick={() => setColumnMapperFor({ systemName: application.label, sourceTable: mapping.sourceTable })}
                                  >
                                    Map columns
                                  </Button> : null}
                                </div>
                              ))}
                            </Stack>
                          </details>
                        ) : null}
                      </div>
                    </article>
                  );
                })}
              </div>
              {routeSearch.trim() && !applications.some((application) => `${application.label} ${application.dataSourceName} ${application.schema} ${application.tables.join(' ')}`.toLowerCase().includes(routeSearch.trim().toLowerCase())) ? <Text c="dimmed" size="sm" ta="center" py="lg">No applications match this search. Your configured routes are unchanged.</Text> : null}
              <StageActions>
                <div className="entity-operation-build-status" aria-live="polite">
                  {buildPlanReady ? <Text size="sm" c="green">All application routes are ready for review.</Text> : buildReadinessIssues.length ? <details>
                    <summary>{buildReadinessIssues.length} item{buildReadinessIssues.length === 1 ? '' : 's'} to resolve before review</summary>
                    <ul>{buildReadinessIssues.map((issue, index) => <li key={`${index}-${issue}`}>{issue}</li>)}</ul>
                  </details> : <Text size="sm" c="dimmed">Add an application route to begin.</Text>}
                </div>
                <Button variant="default" leftSection={<IconDeviceFloppy size={16} />} onClick={() => saveJob.mutate()} loading={saveJob.isPending} disabled={!entity?.id || !planName.trim() || !buildPlanReady}>Save job</Button>
                <Button onClick={() => createPlan.mutate()} loading={createPlan.isPending} disabled={!entity?.id || !planName.trim() || !buildPlanReady}>Build execution plan</Button>
              </StageActions>
            </section>
          ) : null}

          {activeStep === 'REVIEW' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Review frozen execution plan" description="Confirm every source-to-receiver route before approval or launch." />
              <div className="entity-plan-summary">
                {applicationSlices.map((slice, index) => (
                  <article key={String(slice.sliceKey || index)}>
                    <Badge variant="light">Application {index + 1}</Badge>
                    <Text fw={800}>{String(slice.label || 'Application')}</Text>
                    <FrozenTargetSummary slice={slice} />
                    <Text size="xs" c="dimmed">Resolved fields: {executionActionSummary(slice, operationMode)}</Text>
                  </article>
                ))}
              </div>
              <div className="entity-plan-guardrails"><IconDatabase size={20} /><Text size="sm"><b>{rowLimitLabel(operationMode)}:</b> {frozenMaxRows ? (operationMode === 'SYNTHETIC' ? `${frozenMaxRows.toLocaleString()} per generated table.` : `${frozenMaxRows.toLocaleString()} per application. Related-table counts follow saved criteria and Q1/Q2 traversal and may differ.`) : operationMode === 'SYNTHETIC' ? 'Not configured in this frozen plan. Return to Targets and rebuild the plan with an exact generation count.' : 'No driver row limit. All eligible rows matching the saved criteria may be selected; saved table limits, traversal rules and safety limits still apply.'}</Text></div>
              {operationMode === 'SYNTHETIC' ? (
                <div className="entity-plan-guardrails">
                  <IconRefresh size={20} />
                  <Text size="sm">
                    <b>Generated dataset:</b> {frozenGenerationMode === 'REUSE_SAME'
                      ? `Reuse ${frozenReusePlan?.name || `release ${frozenReusePlanId || ''}`}. The approved prior identity set is replayed; INSERT back into the same populated target is blocked.`
                      : 'Fresh records. A new release gets a new identity set; retrying this release keeps the same set.'}
                  </Text>
                </div>
              ) : null}
              {!planReady ? (
                <div className="entity-plan-guardrails"><IconX size={20} /><div><Text size="sm" fw={800}>Plan preflight failed</Text>{planErrors.map((error) => <Text key={error} size="xs" c="red">{error}</Text>)}</div></div>
              ) : null}
              <div className="entity-plan-guardrails"><IconRoute size={20} /><Text size="sm"><b>Field actions:</b> the frozen plan resolves each governed field to MASK, GENERATE, or PASSTHROUGH. {operationExplanation(operationMode)}</Text></div>
              <div className="entity-plan-guardrails"><IconShieldCheck size={20} /><Text size="sm"><b>Preflight:</b> receiver capability, database role and loader where applicable, output safety, policy coverage, relationship closure, and reservation conflicts are evaluated before launch.</Text></div>
              <StageActions>
                <Button variant="default" onClick={() => setActiveStep('TARGETS')}>Edit routes</Button>
                <Button disabled={!planReady} onClick={() => setActiveStep('APPROVAL')}>Continue to approval</Button>
              </StageActions>
            </section>
          ) : null}

          {activeStep === 'APPROVAL' ? (
            <section className="entity-operation-stage entity-operation-centered">
              {planLaunchFailed ? <IconAlertTriangle size={42} /> : <IconShieldCheck size={42} />}
              <Text fw={900} size="xl">{!planReady ? 'Execution plan needs changes' : planLaunchFailed ? 'Execution plan launch failed' : planApproved ? 'Execution plan approved' : 'Maker-checker approval required'}</Text>
              <Text c="dimmed" maw={640} ta="center">{!planReady ? 'Return to the plan review and resolve every failed preflight check before approval or launch.' : planLaunchFailed ? 'This frozen plan is no longer launchable. Return to Targets, confirm the current route configuration, and build a new execution plan.' : planApproved ? `The current ${planStatus} plan status authorizes launch. Approval evidence remains attached to the frozen plan.` : 'Submit the frozen plan to governance. A different authorized reviewer must approve it before launch.'}</Text>
              <Badge color={!planReady || planLaunchFailed ? 'red' : planApproved ? 'green' : 'yellow'} variant="light" size="lg">{!planReady ? 'NOT READY' : planLaunchFailed ? 'REBUILD REQUIRED' : planApproved ? 'READY TO RUN' : 'WAITING FOR APPROVAL'}</Badge>
              <Group>
                {planLaunchFailed ? <Button variant="default" onClick={() => setActiveStep('TARGETS')}>Return to Targets and rebuild</Button> : null}
                {!planApproved && !planLaunchFailed ? <Button variant="default" loading={requestApproval.isPending} disabled={!planReady} onClick={() => requestApproval.mutate()}>Request approval</Button> : null}
                {!planApproved && !planLaunchFailed ? <Button variant="subtle" loading={planQuery.isFetching} onClick={() => planQuery.refetch()}>Refresh approval</Button> : null}
                {!planLaunchFailed ? <Button disabled={!planLaunchable} onClick={() => setActiveStep('RUN')}>Continue to run</Button> : null}
              </Group>
            </section>
          ) : null}

          {activeStep === 'RUN' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Application run monitor" description="Each database, artifact, or API receiver runs independently while the entity release remains one governed execution." />
              {!launched ? (
                planLaunchFailed && runMonitorView === 'LOGS' && plan?.id ? (
                  <>
                    <Group justify="space-between" gap="sm" wrap="wrap">
                      <Badge color="red" variant="light">LAUNCH FAILED</Badge>
                      <Button size="xs" variant="default" onClick={() => setRunMonitorView('OVERVIEW')}>Back to launch failure</Button>
                    </Group>
                    <EntityExecutionRunLogs key={runLogKey(plan.id, runLogFocus)} planId={plan.id} visible={opened && activeStep === 'RUN'} terminal status={plan.status} focus={runLogFocus} />
                  </>
                ) : planLaunchFailed ? (
                  <div className="entity-operation-empty" role="alert">
                    <IconAlertTriangle size={36} />
                    <Text fw={800}>Launch failed — rebuild required</Text>
                    <Text size="sm" c="dimmed" maw={680} ta="center">The server marked this frozen plan LAUNCH_FAILED. Historical approval evidence cannot authorize another launch; return to Targets and build a new execution plan.</Text>
                    <Group gap="xs"><Button variant="default" onClick={() => setActiveStep('TARGETS')}>Return to Targets and rebuild</Button><Button variant="light" onClick={() => openRunLogs()}>View launch logs</Button></Group>
                  </div>
                ) : (
                  <div className="entity-operation-empty"><IconPlayerPlay size={36} /><Text fw={800}>Ready to launch {applications.length} application route(s)</Text><Button leftSection={<IconPlayerPlay size={16} />} loading={launch.isPending} disabled={!planLaunchable} onClick={() => launch.mutate()}>Launch coordinated run</Button></div>
                )
              ) : (
                <>
                  <Group justify="space-between" align="center" gap="sm" wrap="wrap" className="entity-run-monitor-toolbar">
                    <Group gap="xs"><Badge color={statusColor(status?.status)} size="lg" variant="light">{status?.status || 'STARTING'}</Badge>{statusQuery.isFetching ? <Group gap="xs"><Loader size="xs" /><Text size="xs" c="dimmed">Live status</Text></Group> : null}</Group>
                    <SegmentedControl
                      aria-label="Run monitor view"
                      size="xs"
                      value={runMonitorView}
                      data={[{ value: 'OVERVIEW', label: 'Overview' }, { value: 'LOGS', label: 'Run logs' }]}
                      onChange={(value) => {
                        setRunLogFocus(null);
                        setRunMonitorView(value as RunMonitorView);
                      }}
                    />
                  </Group>
                  {runMonitorView === 'LOGS' && plan?.id ? (
                    <EntityExecutionRunLogs
                      key={runLogKey(plan.id, runLogFocus)}
                      planId={plan.id}
                      visible={opened && launched && activeStep === 'RUN'}
                      terminal={runTerminal}
                      status={status?.status}
                      focus={runLogFocus}
                      applications={runLogApplications}
                    />
                  ) : (
                    <>
                  <div className="entity-run-grid">
                    {(status?.applications || []).map((run, index) => {
                      const retryable = applicationRetryable(run);
                      const privilegeBlocked = retryable && insufficientPrivilegesFailure(run);
                      const failure = runFailureContext(run);
                      const states = tableRunStates(run);
                      const runReceiverType = applicationRunTargetType(run);
                      return (
                        <article key={applicationRunCardKey(run, index)}>
                        <Group justify="space-between" wrap="nowrap">
                          <Text fw={800}>{run.name || run.applicationSliceLabel || `Application ${index + 1}`}</Text>
                          <Group gap={5} wrap="nowrap"><Button size="compact-xs" variant="subtle" onClick={() => openRunLogs(run.applicationSlice)}>View logs</Button><Badge color={statusColor(run.status)} variant="light">{run.status || 'QUEUED'}</Badge></Group>
                        </Group>
                        <Text size="sm">{run.sourceDataSourceName || run.sourceEngine || 'Source'} <IconArrowRight size={13} /> {applicationRunTargetLabel(run)}</Text>
                        <Progress value={progressFor(run.status)} mt="sm" animated={!TERMINAL_STATES.has(String(run.status || '').toUpperCase())} />
                        <Text size="xs" c="dimmed">{runReceiverType === 'DATABASE' ? `Loader: ${failure.loader}` : `Receiver: ${targetTypeLabel(runReceiverType)}`}</Text>
                        {states.length ? (
                          <Stack gap={4} mt="xs">
                            {states.map((tableState, tableIndex) => (
                              <Group key={`${tableState.table || 'table'}-${tableIndex}`} justify="space-between" wrap="nowrap">
                                {tableState.table ? <button type="button" className="entity-run-table-log-link" aria-label={`View logs for ${tableState.table}`} onClick={() => openRunLogs(run.applicationSlice, tableState.table)}>{tableState.table}</button> : <Text size="xs" ff="monospace">Table {tableIndex + 1}</Text>}
                                <Group gap="xs" wrap="nowrap"><Text size="xs" c="dimmed">{tableRows(tableState)}</Text><Badge size="xs" color={statusColor(tableState.state)} variant="light">{tableState.state || 'QUEUED'}</Badge></Group>
                              </Group>
                            ))}
                          </Stack>
                        ) : null}
                        {String(run.status || '').toUpperCase() === 'FAILED' ? (
                          <Stack gap={4} mt="sm" p="xs" style={{ border: '1px solid var(--mantine-color-red-2)', borderRadius: 8, background: 'var(--mantine-color-red-0)' }}>
                            <Group gap="xs" wrap="wrap">
                              <Badge size="xs" color="red" variant="light">{failure.phase}</Badge>
                              {failure.table ? <Badge size="xs" color="gray" variant="light">{failure.table}</Badge> : null}
                            </Group>
                            <Text size="xs" c="red" fw={700}>{failure.message}</Text>
                            <Text size="xs" c="dimmed">Target {failure.target} · schema {failure.schema} · {failure.loadAction} / {failure.targetPrep} · {failure.loader}</Text>
                          </Stack>
                        ) : null}
                        {run.jobId && retryable ? privilegeBlocked ? (
                          <Stack gap={6} mt="sm">
                            <Text size="xs" c="red" fw={700}>This frozen target route does not have sufficient database privileges. Retrying it unchanged would repeat the same failure.</Text>
                            <Text size="xs" c="dimmed">Have target access corrected first. To change the target or schema, return to Targets and build a new execution plan.</Text>
                            <Group gap="xs"><Button size="xs" variant="light" color="red" onClick={() => setActiveStep('TARGETS')}>Return to Targets and rebuild</Button></Group>
                          </Stack>
                        ) : (
                          <Group mt="sm" gap="xs">
                            <Button size="xs" variant="light" loading={retryApplication.isPending} onClick={() => setRetryDraft({ run, resume: false })}>Retry application</Button>
                            {applicationResumable(run) ? <Button size="xs" variant="subtle" loading={retryApplication.isPending} onClick={() => setRetryDraft({ run, resume: true })}>Resume checkpoints</Button> : null}
                          </Group>
                        ) : null}
                        <Text size="xs" c="dimmed" mt="xs">{Number(run.rowsProcessed || 0).toLocaleString()} rows · {safeRunMessage(run.message) || 'Waiting for status'}</Text>
                        </article>
                      );
                    })}
                    {!status?.applications?.length ? <div className="entity-operation-empty"><Loader size="sm" /><Text c="dimmed">Waiting for application runs to register...</Text></div> : null}
                  </div>
                  {hasOutputReceivers ? (
                    <ExecutionArtifactsPanel
                      planId={plan?.id || null}
                      items={artifacts}
                      loading={artifactsQuery.isPending || artifactsQuery.isFetching && !artifacts.length}
                      error={artifactsQuery.error}
                      terminal={runTerminal}
                      onRetry={() => { void artifactsQuery.refetch(); }}
                    />
                  ) : null}
                  <StageActions><Button disabled={!completed} onClick={() => setActiveStep('RECONCILE')}>Review reconciliation</Button></StageActions>
                    </>
                  )}
                </>
              )}
            </section>
          ) : null}

          {activeStep === 'RECONCILE' ? (
            <section className="entity-operation-stage entity-operation-centered">
              <IconCheck size={42} />
              <Text fw={900} size="xl">Reconcile the entity release</Text>
              <Text c="dimmed" maw={720} ta="center">All application jobs must complete. TDM Nexus then records row totals, referential-integrity evidence, deterministic cross-application identity, and loader decisions.</Text>
              <div className="entity-reconcile-facts"><Fact label="Applications" value={String(status?.applications?.length || 0)} /><Fact label="Rows" value={Number((status?.applications || []).reduce((sum, run) => sum + Number(run.rowsProcessed || 0), 0)).toLocaleString()} /><Fact label="Reconciliation" value={reconciled ? 'PASSED' : 'PENDING'} /><Fact label="Next" value="VALIDATE DATA" /></div>
              <Group><Button variant="default" disabled={!completed || reconciled} loading={reconcile.isPending} onClick={() => reconcile.mutate()}>Reconcile</Button><Button disabled={!reconciled} onClick={() => setActiveStep('VALIDATE')}>Review sample data</Button></Group>
            </section>
          ) : null}

          {activeStep === 'VALIDATE' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Validate released data" description="Inspect a protected database sample or metadata-only artifact/API receipt after reconciliation and before certification. Raw output payloads and PII are never embedded here." />
              {!canPreviewSamples ? (
                <div className="entity-operation-empty entity-sample-permission-state" role="status">
                  <IconLock size={32} />
                  <Text fw={800}>Additional permission is required</Text>
                  <Text size="sm" c="dimmed" maw={680} ta="center">Target sample validation and certification require both provision read and governed query-run permission. No sample request was sent.</Text>
                  <Button variant="default" onClick={() => setActiveStep('RECONCILE')}>Back to reconciliation</Button>
                </div>
              ) : sampleQuery.isPending ? (
                <div className="entity-operation-empty" role="status"><Loader size="sm" /><Text fw={800}>Loading protected target samples...</Text><Text size="sm" c="dimmed">Database samples and output receipts are read live and are not retained in the browser cache.</Text></div>
              ) : sampleQuery.isError ? (
                <div className="entity-operation-empty entity-sample-state-error" role="alert">
                  <IconX size={32} />
                  <Text fw={800}>Sample validation could not be loaded</Text>
                  <Text size="sm" c="dimmed" maw={680} ta="center">{sampleQuery.error instanceof Error ? safeRunMessage(sampleQuery.error.message) : 'The target-only sample endpoint returned an unexpected error.'}</Text>
                  <Button variant="light" onClick={() => void refreshSamples()}>Retry sample fetch</Button>
                </div>
              ) : (
                <>
                  <div className="entity-reconcile-facts entity-sample-facts">
                    <Fact label="Evidence" value={String(sampleQuery.data?.source || 'TARGET ONLY')} />
                    <Fact label="Applications" value={String(sampleApplications.length)} />
                    <Fact label="Rows per table" value={String(sampleQuery.data?.limit || 5)} />
                    <Fact label="Coverage" value={sampleQuery.data?.truncated ? 'TRUNCATED' : 'COMPLETE'} />
                  </div>
                  <Group justify="space-between" gap="xs" wrap="wrap">
                    <Group gap="xs" wrap="wrap"><Badge color={statusColor(sampleQuery.data?.status)} variant="light">{String(sampleQuery.data?.status || (sampleApplications.length ? 'READY' : 'EMPTY')).toUpperCase()}</Badge>{sampleQuery.data?.truncated ? <Badge color="red" variant="light">RESPONSE TRUNCATED</Badge> : <Badge color="green" variant="light">FULL RESPONSE</Badge>}<Text size="xs" c="dimmed">Generated {formatSampleTime(sampleQuery.data?.generatedAt)} · transient evidence only · not a full reconciliation proof</Text></Group>
                    <Button size="xs" variant="subtle" leftSection={<IconRefresh size={14} />} loading={sampleQuery.isFetching} onClick={() => void refreshSamples()}>Refresh samples</Button>
                  </Group>

                  {!sampleApplications.length ? (
                    <div className="entity-operation-empty"><IconEye size={32} /><Text fw={800}>No target sample rows were returned</Text><Text size="sm" c="dimmed" maw={680} ta="center">The sample service reported an empty release scope. This is allowed, is shown explicitly, and does not replace reconciliation evidence.</Text><Badge color="gray" variant="light">EMPTY</Badge></div>
                  ) : (
                    <>
                      <div className="entity-sample-toolbar">
                        <ArchitectureSearchChoice
                          label="Application target"
                          value={selectedSampleApplication?.applicationSlice || null}
                          options={sampleApplications.map((application) => ({
                            value: application.applicationSlice,
                            label: application.label || application.applicationSlice,
                            description: `${sampleApplicationTargetDescription(application)} · ${String(application.status || 'READY').toUpperCase()}`,
                            keywords: `${application.targetDataSourceName || ''} ${application.targetEngine || ''} ${application.targetSchema || ''}`
                          }))}
                          modalTitle="Choose application target sample"
                          searchPlaceholder="Search application, target, engine, or schema"
                          onChange={setSampleApplicationSlice}
                        />
                        <ArchitectureSearchChoice
                          label="Target table"
                          value={selectedSampleTable?.targetTable || null}
                          options={sampleTables.map((table) => ({
                            value: table.targetTable,
                            label: table.targetTable,
                            description: `${table.sourceTable && table.sourceTable !== table.targetTable ? `${table.sourceTable} to ` : ''}${Number(table.rows?.length || 0)} sampled row(s) · ${String(table.status || (table.rows?.length ? 'READY' : 'EMPTY')).toUpperCase()}`,
                            keywords: `${table.sourceTable || ''} ${table.status || ''}`
                          }))}
                          modalTitle={`Choose target table for ${selectedSampleApplication?.label || 'application'}`}
                          searchPlaceholder="Search source or target table"
                          emptyMessage="No tables were returned for this application target."
                          disabled={!sampleTables.length}
                          onChange={setSampleTableName}
                        />
                      </div>

                      {selectedSampleApplication ? (
                        <div className="entity-sample-target-summary">
                          <div><Text fw={850}>{selectedSampleApplication.label || selectedSampleApplication.applicationSlice}</Text><Text size="xs" c="dimmed">{sampleApplicationTargetDescription(selectedSampleApplication)}</Text></div>
                          <Group gap="xs" wrap="wrap"><Badge color={statusColor(selectedSampleApplication.status)} variant="light">{selectedSampleApplication.status || 'READY'}</Badge>{selectedSampleApplication.required === false ? <Badge color="gray" variant="light">OPTIONAL</Badge> : <Badge color="blue" variant="light">REQUIRED</Badge>}<Badge color={coverageColor(selectedSampleApplication.coverage)} variant="light">{coverageLabel(selectedSampleApplication.coverage)}</Badge><Badge color="gray" variant="outline">{selectedSampleApplication.evidenceScope || 'TARGET_ONLY_SAMPLE'}</Badge></Group>
                        </div>
                      ) : null}

                      {selectedSampleArtifacts.length ? (
                        <ExecutionArtifactsPanel
                          planId={plan?.id || null}
                          items={selectedSampleArtifacts}
                          loading={false}
                          error={null}
                          terminal
                          onRetry={() => { void refreshSamples(); }}
                        />
                      ) : !sampleTables.length ? (
                        <div className="entity-operation-empty"><IconEye size={30} /><Text fw={800}>{selectedSampleApplication && sampleApplicationTargetType(selectedSampleApplication) !== 'DATABASE' ? 'No output evidence for this application' : 'No table samples for this application'}</Text><Text size="sm" c="dimmed">{selectedSampleApplication && sampleApplicationTargetType(selectedSampleApplication) !== 'DATABASE' ? 'The receiver returned no artifact or API delivery receipt. Certification remains blocked.' : 'The application returned an explicit empty sample scope.'}</Text><Badge color="gray" variant="light">EMPTY</Badge></div>
                      ) : selectedSampleTable ? (
                        <SampleTableView table={selectedSampleTable} />
                      ) : null}
                    </>
                  )}

                  {sampleCertificationBlockers.length ? (
                    <div className="entity-sample-blocker" role="alert"><IconX size={18} /><div><Text fw={800} size="sm">Certification is blocked by incomplete sample evidence</Text>{sampleCertificationBlockers.map((error) => <Text key={error} size="xs">{error}</Text>)}</div></div>
                  ) : null}
                  {!canCertifyRelease && !certified ? <div className="entity-sample-readonly-note"><IconLock size={18} /><Text size="sm"><b>Read-only review:</b> you can inspect protected target samples, but an authorized architect with DataScope management permission must certify this release.</Text></div> : null}
                  <StageActions>
                    <Button variant="default" onClick={() => setActiveStep('RECONCILE')}>Back to reconciliation</Button>
                    {certified ? <Button onClick={() => setActiveStep('LIFECYCLE')}>Continue to reserve &amp; release</Button> : canCertifyRelease ? <Button leftSection={<IconShieldCheck size={16} />} disabled={!sampleCanCertify || !reconciled} loading={certify.isPending} onClick={() => certify.mutate()}>Certify release</Button> : null}
                  </StageActions>
                </>
              )}
            </section>
          ) : null}

          {activeStep === 'LIFECYCLE' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Tester state lifecycle" description="Bookmark the certified state, reserve it for a tester, then release it without rebuilding the entity architecture." />
              <div className="entity-lifecycle-grid">
                <LifecycleAction number="1" title="Bookmark" detail={snapshot ? `#${snapshot.id} · ${snapshot.status || 'CREATED'}` : snapshotCaptureMode === 'PHYSICAL_SNAPSHOT' ? 'Capture physical application snapshots that can be restored.' : 'Capture immutable execution and row-count evidence.'} icon={<IconBookmark size={22} />} action={<Stack gap="xs"><Text size="xs" fw={700}>Capture mode</Text><SegmentedControl aria-label="Bookmark capture mode" fullWidth size="xs" data={[{ value: 'EVIDENCE_ONLY', label: 'Evidence' }, { value: 'PHYSICAL_SNAPSHOT', label: 'Physical' }]} value={snapshotCaptureMode} disabled={Boolean(snapshot)} onChange={(value) => setSnapshotCaptureMode((value as SnapshotCaptureMode) || 'EVIDENCE_ONLY')} /><Button disabled={!certified || Boolean(snapshot)} loading={createBookmark.isPending} onClick={() => createBookmark.mutate()}>Create bookmark</Button></Stack>} />
                <LifecycleAction number="2" title="Reserve source record keys" detail={reservation ? `#${reservation.id} · ${reservation.status || 'ACTIVE'}` : demoReservationCaseCode ? 'Reserve keys sampled only from this fictional scenario. This does not reserve the delivered QA release.' : 'Reserve the selected source root and independently sampled member keys for 24 hours. This does not reserve the delivered QA release.'} icon={<IconShieldCheck size={22} />} action={<Stack gap={4}><Button disabled={!snapshot?.id || Boolean(demoReservationCaseCode && !demoReservationSelection.data) || Boolean(reservation && reservation.status !== 'RELEASED' && reservation.status !== 'EXPIRED' && (!reservation.expiresAt || Date.parse(reservation.expiresAt) > Date.now()))} loading={reserve.isPending || Boolean(demoReservationCaseCode && demoReservationSelection.isPending)} onClick={() => reserve.mutate()}>Reserve source keys</Button>{demoReservationCaseCode && demoReservationSelection.isError ? <Button size="xs" variant="subtle" onClick={() => void demoReservationSelection.refetch()}>Retry scenario keys</Button> : null}</Stack>} />
                <LifecycleAction number="3" title="Refresh / rewind" detail={snapshotCaptureMode === 'PHYSICAL_SNAPSHOT' ? 'Preview and restore every mapped VDB from this coordinated bookmark.' : 'A physical snapshot is required for refresh or rewind.'} icon={<IconRefresh size={22} />} action={<Button variant="default" disabled={!snapshot?.id || snapshotCaptureMode !== 'PHYSICAL_SNAPSHOT'} onClick={() => { setRollbackPreview(null); setRollbackConfirm(''); setLifecycleOpened(true); }}>Open lifecycle controls</Button>} />
                <LifecycleAction number="4" title="Release" detail="Release ownership while retaining immutable execution evidence." icon={<IconX size={22} />} action={<Button color="red" variant="light" disabled={!reservation?.id || reservation.status === 'RELEASED'} loading={release.isPending} onClick={() => release.mutate()}>Release reservation</Button>} />
              </div>
            </section>
          ) : null}
        </div>
      </Modal>

      {columnMapperApplication && columnMapperRoute && columnMapperTable ? (
        <TargetColumnMappingModal
          application={columnMapperApplication}
          route={columnMapperRoute}
          tableMapping={columnMapperTable}
          onClose={() => setColumnMapperFor(null)}
          onSave={saveColumnMappings}
        />
      ) : null}

      <Modal opened={Boolean(targetBrowserFor)} onClose={() => setTargetBrowserFor(null)} title="Choose target database" size="xl" centered>
        <TextInput mb="md" leftSection={<IconSearch size={16} />} placeholder="Search connection or engine" value={browserSearch} onChange={(event) => setBrowserSearch(event.currentTarget.value)} />
        <div className="entity-target-browser">
          {dataSourcesQuery.isPending ? <Group justify="center" py="xl"><Loader size="sm" /><Text size="sm" c="dimmed">Loading target databases…</Text></Group> : null}
          {dataSourcesQuery.isError ? <Text c="red" size="sm" ta="center" py="xl">Could not load target databases.</Text> : null}
          {!dataSourcesQuery.isPending && !dataSourcesQuery.isError ? filteredTargetSources.map((source) => (
            <button key={source.id} type="button" onClick={() => { if (targetBrowserFor) updateRoute(targetBrowserFor, { targetDataSourceId: source.id, targetSchema: '', targetColumnMappings: [], confirmInPlaceSubsetDelete: false }); setTargetBrowserFor(null); }}>
              <IconDatabase size={22} /><span><b>{source.name}</b><small>{source.kind} · {source.role} · {source.environment || 'environment not set'}</small></span>
            </button>
          )) : null}
          {!dataSourcesQuery.isPending && !dataSourcesQuery.isError && !filteredTargetSources.length ? <Text c="dimmed" size="sm" ta="center" py="xl">{targetSources.length ? 'No target databases match your search.' : 'No TARGET or BOTH data sources are available.'}</Text> : null}
        </div>
      </Modal>

      <Modal opened={Boolean(schemaBrowserFor)} onClose={() => setSchemaBrowserFor(null)} title="Choose target schema" size="lg" centered>
        <TextInput mb="md" leftSection={<IconSearch size={16} />} placeholder="Search schemas" value={browserSearch} onChange={(event) => setBrowserSearch(event.currentTarget.value)} />
        {schemasQuery.isLoading ? <Group justify="center" py="xl"><Loader size="sm" /><Text size="sm" c="dimmed">Loading target schemas…</Text></Group> : schemasQuery.isError ? <Text c="red" size="sm" ta="center" py="xl">Could not load target schemas.</Text> : (
          <div className="entity-schema-browser">
            {filteredTargetSchemas.map((schema) => (
              <button key={schema} type="button" onClick={() => { if (schemaBrowserFor) updateRoute(schemaBrowserFor, { targetSchema: schema, targetColumnMappings: [], confirmInPlaceSubsetDelete: false }); setSchemaBrowserFor(null); }}>{schema}</button>
            ))}
            {!filteredTargetSchemas.length ? <Text c="dimmed" size="sm" ta="center" py="xl">{(schemasQuery.data || []).length ? 'No target schemas match your search.' : 'This target database returned no visible schemas.'}</Text> : null}
          </div>
        )}
      </Modal>

      <Modal opened={sourceBaselineRequired && baselineCaptureOpened} onClose={() => setBaselineCaptureOpened(false)} title="Capture accepted schema baselines" size="lg" centered>
        <Stack gap="md">
          <Text size="sm" c="dimmed">TDM Nexus will read live metadata for every missing application DataScope and retain a new immutable accepted baseline. No source or target data is changed.</Text>
          <Stack gap="xs">
            {missingBaselines.map((state) => (
              <Group key={state.application.id} justify="space-between" wrap="nowrap">
                <div><Text size="sm" fw={800}>{state.application.label}</Text><Text size="xs" c="dimmed">{state.application.dataSourceName} / {state.application.schema}</Text></div>
                <Badge color="yellow" variant="light">DataScope #{state.datasetId}</Badge>
              </Group>
            ))}
          </Stack>
          <TextInput
            label="Acceptance reason"
            description="Required audit evidence; minimum 8 characters."
            value={baselineCaptureReason}
            maxLength={1000}
            data-autofocus
            onChange={(event) => setBaselineCaptureReason(event.currentTarget.value)}
          />
          <Group justify="flex-end">
            <Button variant="default" onClick={() => setBaselineCaptureOpened(false)}>Cancel</Button>
            <Button
              color="green"
              loading={captureMissingBaselines.isPending}
              disabled={baselineCaptureReason.trim().length < 8 || !missingBaselineDatasetIds.length}
              onClick={() => captureMissingBaselines.mutate()}
            >
              Capture and accept all
            </Button>
          </Group>
        </Stack>
      </Modal>

      <Modal
        opened={Boolean(retryDraft)}
        onClose={() => { if (!retryApplication.isPending) setRetryDraft(null); }}
        title={retryDraft?.resume ? 'Resume frozen application route' : 'Retry frozen application route'}
        size="lg"
        centered
      >
        <Stack gap="md">
          <Text size="sm">
            {retryDraft?.resume
              ? 'Resume continues from committed checkpoints using the exact approved target route.'
              : 'Retry creates a new attempt using the exact target route frozen in this approved execution plan.'}
          </Text>
          {retryContext ? (
            <Stack gap={5} p="sm" style={{ border: '1px solid var(--mantine-color-gray-3)', borderRadius: 8 }}>
              <Text size="sm" fw={800}>{retryDraft?.run.applicationSliceLabel || retryDraft?.run.name || 'Application route'}</Text>
              <Text size="xs" c="dimmed">Target {retryContext.target} · schema {retryContext.schema}</Text>
              <Text size="xs" c="dimmed">Loader {retryContext.loader} · {retryContext.loadAction} / {retryContext.targetPrep}</Text>
              <Text size="xs" c="red" fw={700}>Last failure: {retryContext.message}</Text>
            </Stack>
          ) : null}
          <Text size="xs" c="dimmed">Target database, schema, loader, mappings, and preparation cannot be changed by Retry. Return to Targets and build a new plan if any route setting must change.</Text>
          <Group justify="flex-end">
            <Button variant="default" disabled={retryApplication.isPending} onClick={() => setRetryDraft(null)}>Cancel</Button>
            <Button
              loading={retryApplication.isPending}
              disabled={!retryDraft?.run.jobId}
              onClick={() => {
                const jobId = retryDraft?.run.jobId;
                if (jobId) retryApplication.mutate({ jobId, resume: Boolean(retryDraft?.resume) });
              }}
            >
              {retryDraft?.resume ? 'Resume frozen route' : 'Retry frozen route'}
            </Button>
          </Group>
        </Stack>
      </Modal>

      <Modal opened={lifecycleOpened} onClose={() => setLifecycleOpened(false)} title="Refresh / rewind coordinated entity state" size="xl" centered>
        <Stack>
          <Text size="sm" c="dimmed">Map each application source to the target VDB that should be refreshed or rewound. TDM Nexus previews every member action before execution.</Text>
          {applications.map((application) => (
            <TextInput
              key={application.id}
              label={`${application.label} target VDB id`}
              description={`${application.dataSourceName} / ${application.schema}`}
              placeholder="Numeric VDB id"
              value={targetVdbs[application.dataSourceId] || ''}
              onChange={(event) => {
                const value = event.currentTarget.value.replace(/[^0-9]/g, '');
                setTargetVdbs((current) => ({ ...current, [application.dataSourceId]: value }));
              }}
            />
          ))}
          {rollbackPreview ? (
            <>
              <div className="entity-plan-guardrails"><IconRefresh size={20} /><Text size="sm"><b>Preview:</b> {rollbackPreview.actions?.length || 0} application action(s); {rollbackPreview.missingTargets?.length || 0} still need a target VDB.</Text></div>
              <TextInput label={`Type ${rollbackPreview.requiredConfirmText || `ROLLBACK ${snapshot?.id}`} to confirm`} value={rollbackConfirm} onChange={(event) => setRollbackConfirm(event.currentTarget.value)} />
            </>
          ) : null}
          <Group justify="flex-end">
            <Button variant="default" loading={previewRollback.isPending} disabled={!snapshot?.id} onClick={() => previewRollback.mutate()}>Preview restore</Button>
            <Button color="red" loading={executeRollback.isPending} disabled={!rollbackPreview || Boolean(rollbackPreview.missingTargets?.length) || rollbackConfirm !== (rollbackPreview.requiredConfirmText || `ROLLBACK ${snapshot?.id}`)} onClick={() => executeRollback.mutate()}>Confirm refresh / rewind</Button>
          </Group>
        </Stack>
      </Modal>
      {confirmElement}
    </>
  );
}

function ExecutionArtifactsPanel({
  planId,
  items,
  loading,
  error,
  terminal,
  onRetry
}: {
  planId: number | null;
  items: ExecutionArtifact[];
  loading: boolean;
  error: unknown;
  terminal: boolean;
  onRetry: () => void;
}) {
  return (
    <section className="entity-output-artifacts" aria-label="Execution output artifacts">
      <header>
        <div><Text fw={850}>Output delivery</Text><Text size="xs" c="dimmed">Artifact metadata and API receipts are loaded separately; generated payloads are never embedded in this page.</Text></div>
        {loading ? <Group gap="xs"><Loader size="xs" /><Text size="xs" c="dimmed">Checking output</Text></Group> : <Badge variant="light">{items.length} result{items.length === 1 ? '' : 's'}</Badge>}
      </header>
      {error ? (
        <Alert color="red" title="Output evidence could not be loaded">
          <Group justify="space-between" align="center" gap="sm"><Text size="sm">{queryError(error)}</Text><Button size="xs" variant="light" color="red" onClick={onRetry}>Retry output</Button></Group>
        </Alert>
      ) : items.length ? (
        <div className="entity-output-artifact-grid">
          {items.map((artifact, index) => {
            const artifactId = artifact.artifactId ?? artifact.id;
            const targetType = artifactTargetType(artifact);
            const downloadable = Boolean(planId && artifactId != null && isFileTarget(targetType) && artifactIsReady(artifact));
            return (
              <article key={String(artifactId ?? `${artifact.applicationSlice || 'output'}-${index}`)}>
                <div className="entity-output-artifact-icon">{targetTypeIcon(targetType)}</div>
                <div className="entity-output-artifact-body">
                  <Group gap="xs" wrap="wrap"><Text size="sm" fw={800}>{safeArtifactText(artifact.fileName) || targetTypeLabel(targetType)}</Text><Badge size="xs" color={statusColor(artifact.deliveryStatus || artifact.status)} variant="light">{artifact.deliveryStatus || artifact.status || 'PENDING'}</Badge></Group>
                  <Text size="xs" c="dimmed">{safeArtifactText(artifact.applicationSliceLabel || artifact.applicationSlice) || 'Application output'} · {targetTypeLabel(targetType)}</Text>
                  {targetType === 'HTTP_API' ? (
                    <Text size="xs" c="dimmed">{safeArtifactText(artifact.endpointHost) || 'Approved endpoint'} · HTTP {artifact.httpStatus || 'pending'} · {Number(artifact.deliveredRows || artifact.rowCount || 0).toLocaleString()} rows · {Number(artifact.attempts || 0).toLocaleString()} attempt(s)</Text>
                  ) : (
                    <Text size="xs" c="dimmed">{formatBytes(artifact.sizeBytes)} · {Number(artifact.rowCount || 0).toLocaleString()} rows{artifact.sha256 ? ` · SHA-256 ${safeArtifactText(artifact.sha256).slice(0, 12)}…` : ''}</Text>
                  )}
                  <Text size="xs" c="dimmed">Created {formatArtifactTime(artifact.createdAt)}{artifact.expiresAt ? ` · expires ${formatArtifactTime(artifact.expiresAt)}` : ''}</Text>
                </div>
                {downloadable ? (
                  <Button
                    component="a"
                    size="xs"
                    variant="light"
                    leftSection={<IconDownload size={14} />}
                    href={artifactDownloadHref(planId!, artifactId!)}
                    download={safeDownloadName(artifact.fileName)}
                    aria-label={`Download ${safeArtifactText(artifact.fileName) || targetTypeLabel(targetType)}`}
                  >
                    Download
                  </Button>
                ) : null}
              </article>
            );
          })}
        </div>
      ) : (
        <div className="entity-output-artifact-empty" role="status">
          {loading ? <Loader size="xs" /> : targetTypeIcon('XLSX')}
          <div><Text size="sm" fw={750}>{terminal ? 'No output evidence was returned' : 'Output is being prepared'}</Text><Text size="xs" c="dimmed">{terminal ? 'Review the run logs for an artifact or API delivery failure.' : 'Download links and API receipts appear when each receiver completes.'}</Text></div>
        </div>
      )}
    </section>
  );
}

function FrozenTargetSummary({ slice }: { slice: Record<string, unknown> }) {
  const targetType = savedTargetType(slice.targetType);
  const label = String(slice.label || 'Application');
  const configuration = savedOutputConfiguration(label, targetType, slice.outputConfiguration);
  const source = String(slice.sourceDataSourceName || slice.sourceEngine || 'Source');
  const mappingCount = Array.isArray(slice.targetTableMappings)
    ? slice.targetTableMappings.length
    : Array.isArray(slice.members) ? slice.members.length : 0;
  if (targetType === 'DATABASE') {
    return (
      <>
        <Text size="sm">{source} <IconArrowRight size={13} /> {String(slice.targetDataSourceName || slice.targetEngine || 'Target database')}</Text>
        <Text size="xs" c="dimmed">{String(slice.route || '')} · schema {String(slice.targetSchema || 'default')} · {String(slice.loadAction || 'INSERT')} / {String(slice.targetPrep || 'NONE')}</Text>
        <Text size="xs" c="dimmed">Loader: {loaderText(slice.loaderStrategy)} · {mappingCount} physical table mapping(s)</Text>
      </>
    );
  }
  if (targetType === 'HTTP_API') {
    return (
      <>
        <Text size="sm">{source} <IconArrowRight size={13} /> HTTP API</Text>
        <Text size="xs" c="dimmed">{configuration.httpMethod || 'POST'} · {safeEndpointDisplay(configuration.endpointUrl) || 'endpoint unavailable'} · {configuration.contentType || 'application/json'}</Text>
        <Text size="xs" c="dimmed">{String(configuration.deliveryMode || 'BATCHED').replaceAll('_', ' ')} delivery · {configuration.deliveryMode === 'SINGLE_REQUEST' ? 'one bounded request' : `${Number(configuration.batchSize || 500).toLocaleString()} rows/request`} · timeout {configuration.timeoutSeconds || 30}s</Text>
      </>
    );
  }
  return (
    <>
      <Text size="sm">{source} <IconArrowRight size={13} /> {targetTypeLabel(targetType)} artifact</Text>
      <Text size="xs" c="dimmed">{configuration.fileName || 'Server-generated file name'} · {String(configuration.compression || (targetType === 'XLSX' ? 'WORKBOOK' : 'NONE')).replaceAll('_', ' ')}</Text>
      <Text size="xs" c="dimmed">{mappingCount || Number(slice.tableCount || 0)} architecture table(s) · downloadable execution artifact</Text>
    </>
  );
}

function FileOutputEditor({
  application,
  route,
  onChange
}: {
  application: ApplicationSlice;
  route: ApplicationTarget;
  onChange: (patch: Partial<OutputConfiguration>) => void;
}) {
  const targetType = savedTargetType(route.targetType);
  const configuration = route.outputConfiguration || {};
  const fileError = outputFileNameError(configuration.fileName, targetType);
  const formatLabel = targetTypeLabel(targetType);
  return (
    <>
      <div className="entity-output-kind-summary">
        <span>{targetTypeIcon(targetType)}</span>
        <div>
          <Text size="sm" fw={800}>{formatLabel} artifact</Text>
          <Text size="xs" c="dimmed">{fileOutputExplanation(targetType, application.tables.length)}</Text>
        </div>
      </div>
      <TextInput
        className="entity-output-file-name"
        label="Artifact file name"
        description="File name only; folders and traversal are not accepted."
        aria-label={`Artifact file name for ${application.label}`}
        value={configuration.fileName || ''}
        error={fileError || undefined}
        spellCheck={false}
        maxLength={180}
        onChange={(event) => onChange({ fileName: event.currentTarget.value })}
      />
      {['CSV', 'JSON'].includes(targetType) ? (
        <ArchitectureSearchChoice
          label="Compression"
          value={configuration.compression || 'AUTO'}
          options={COMPRESSION_OPTIONS}
          modalTitle={`Choose artifact compression for ${application.label}`}
          searchPlaceholder="Search automatic, ZIP, or uncompressed"
          onChange={(value) => onChange({ compression: (value as OutputConfiguration['compression']) || 'AUTO' })}
        />
      ) : null}
      {targetType === 'CSV' ? (
        <>
          <TextInput
            label="Delimiter"
            aria-label={`CSV delimiter for ${application.label}`}
            value={configuration.delimiter ?? ','}
            maxLength={1}
            error={String(configuration.delimiter ?? ',').length !== 1 ? 'Enter one character' : undefined}
            onChange={(event) => onChange({ delimiter: event.currentTarget.value })}
          />
          <TextInput
            label="Quote character"
            aria-label={`CSV quote character for ${application.label}`}
            value={configuration.quoteCharacter ?? '"'}
            maxLength={1}
            error={String(configuration.quoteCharacter ?? '"').length !== 1 ? 'Enter one character' : undefined}
            onChange={(event) => onChange({ quoteCharacter: event.currentTarget.value })}
          />
          <OutputSwitch
            label="Include column headers"
            detail="Write governed column names as the first row."
            checked={configuration.includeHeader !== false}
            onChange={(checked) => onChange({ includeHeader: checked })}
          />
        </>
      ) : null}
      {targetType === 'XLSX' ? (
        <OutputSwitch
          className="entity-output-option-wide"
          label="Include column headers"
          detail="Each architecture table becomes a worksheet with governed column names."
          checked={configuration.includeHeader !== false}
          onChange={(checked) => onChange({ includeHeader: checked })}
        />
      ) : null}
      {targetType === 'JSON' ? (
        <>
          <ArchitectureSearchChoice
            label="JSON layout"
            value={configuration.jsonLayout || 'ARRAY'}
            options={JSON_LAYOUT_OPTIONS}
            modalTitle={`Choose JSON layout for ${application.label}`}
            searchPlaceholder="Search JSON array or NDJSON"
            onChange={(value) => onChange({ jsonLayout: (value as OutputConfiguration['jsonLayout']) || 'ARRAY' })}
          />
          <OutputSwitch
            label="Pretty print"
            detail="Indent JSON for human review; increases artifact size."
            checked={configuration.prettyPrint === true}
            onChange={(checked) => onChange({ prettyPrint: checked })}
          />
        </>
      ) : null}
      {targetType === 'SQL_SCRIPT' ? (
        <>
          <ArchitectureSearchChoice
            label="SQL dialect"
            value={configuration.sqlDialect || 'ANSI'}
            options={SQL_DIALECT_OPTIONS}
            modalTitle={`Choose SQL dialect for ${application.label}`}
            searchPlaceholder="Search database dialects"
            onChange={(value) => onChange({ sqlDialect: (value as OutputConfiguration['sqlDialect']) || 'ANSI' })}
          />
          <NumberInput
            label="Rows per commit"
            aria-label={`Rows per SQL commit for ${application.label}`}
            value={configuration.insertBatchSize || 100}
            min={1}
            max={1000}
            allowDecimal={false}
            allowNegative={false}
            onChange={(value) => onChange({ insertBatchSize: positiveInteger(value) || 100 })}
          />
          <OutputSwitch
            label="Include table DDL"
            detail="Prepend portable CREATE TABLE statements to the script."
            checked={configuration.includeDdl === true}
            onChange={(checked) => onChange({ includeDdl: checked })}
          />
        </>
      ) : null}
    </>
  );
}

function HttpApiOutputEditor({
  application,
  route,
  onChange
}: {
  application: ApplicationSlice;
  route: ApplicationTarget;
  onChange: (patch: Partial<OutputConfiguration>) => void;
}) {
  const configuration = route.outputConfiguration || {};
  const endpointError = httpEndpointError(configuration.endpointUrl);
  const secretError = secretReferenceError(configuration.secretRef);
  const idempotencyError = httpHeaderNameError(configuration.idempotencyHeader);
  return (
    <>
      <div className="entity-output-kind-summary">
        <span><IconSend size={17} /></span>
        <div>
          <Text size="sm" fw={800}>Governed HTTP delivery</Text>
          <Text size="xs" c="dimmed">The backend validates the endpoint, sends bounded requests, and records delivery evidence without retaining response bodies.</Text>
        </div>
      </div>
      <TextInput
        className="entity-output-endpoint"
        label="Endpoint URL"
        description="HTTPS only. Embedded credentials, query strings, and URL fragments are rejected."
        aria-label={`HTTP endpoint URL for ${application.label}`}
        placeholder="https://approved-api.example.test/test-data"
        value={configuration.endpointUrl || ''}
        error={endpointError || undefined}
        spellCheck={false}
        maxLength={2048}
        onChange={(event) => onChange({ endpointUrl: event.currentTarget.value })}
      />
      <ArchitectureSearchChoice
        label="HTTP method"
        value={configuration.httpMethod || 'POST'}
        options={HTTP_METHOD_OPTIONS}
        modalTitle={`Choose HTTP method for ${application.label}`}
        searchPlaceholder="Search POST or PUT"
        onChange={(value) => onChange({ httpMethod: (value as OutputConfiguration['httpMethod']) || 'POST' })}
      />
      <ArchitectureSearchChoice
        label="Payload format"
        value={configuration.contentType || 'application/json'}
        options={HTTP_CONTENT_TYPE_OPTIONS}
        modalTitle={`Choose API payload format for ${application.label}`}
        searchPlaceholder="Search JSON or CSV"
        onChange={(value) => onChange({ contentType: (value as OutputConfiguration['contentType']) || 'application/json' })}
      />
      <ArchitectureSearchChoice
        label="Delivery mode"
        value={configuration.deliveryMode || 'BATCHED'}
        options={HTTP_DELIVERY_MODE_OPTIONS}
        modalTitle={`Choose API delivery mode for ${application.label}`}
        searchPlaceholder="Search batch or row delivery"
        onChange={(value) => onChange({ deliveryMode: (value as OutputConfiguration['deliveryMode']) || 'BATCHED' })}
      />
      <NumberInput
        label="Rows per request"
        aria-label={`HTTP rows per request for ${application.label}`}
        value={configuration.batchSize || 500}
        min={1}
        max={10_000}
        allowDecimal={false}
        allowNegative={false}
        disabled={configuration.deliveryMode === 'SINGLE_REQUEST'}
        onChange={(value) => onChange({ batchSize: positiveInteger(value) || 500 })}
      />
      <NumberInput
        label="Timeout (seconds)"
        aria-label={`HTTP timeout for ${application.label}`}
        value={configuration.timeoutSeconds || 30}
        min={1}
        max={60}
        allowDecimal={false}
        allowNegative={false}
        onChange={(value) => onChange({ timeoutSeconds: positiveInteger(value) || 30 })}
      />
      <TextInput
        className="entity-output-secret-ref"
        label="Credential secret reference"
        description="Optional server environment-variable name. Never paste a token or password."
        aria-label={`HTTP credential secret reference for ${application.label}`}
        placeholder="FORGETDM_TARGET_API_TOKEN"
        value={configuration.secretRef || ''}
        error={secretError || undefined}
        spellCheck={false}
        maxLength={101}
        onChange={(event) => onChange({ secretRef: event.currentTarget.value })}
      />
      <TextInput
        className="entity-output-idempotency"
        label="Idempotency header"
        description="Optional header name; TDM Nexus derives a stable value for retries."
        aria-label={`HTTP idempotency header for ${application.label}`}
        placeholder="Idempotency-Key"
        value={configuration.idempotencyHeader || ''}
        error={idempotencyError || undefined}
        spellCheck={false}
        maxLength={128}
        onChange={(event) => onChange({ idempotencyHeader: event.currentTarget.value })}
      />
      <Alert className="entity-output-api-safety" color="blue" icon={<IconShieldCheck size={17} />}>
        Endpoint allowlisting and private-network protection are checked again by the backend. Only a secret reference is frozen; raw authorization values are never accepted here.
      </Alert>
    </>
  );
}

function OutputSwitch({
  className,
  label,
  detail,
  checked,
  onChange
}: {
  className?: string;
  label: string;
  detail: string;
  checked: boolean;
  onChange: (checked: boolean) => void;
}) {
  return (
    <div className={`entity-output-switch ${className || ''}`.trim()}>
      <div><Text size="sm" fw={700}>{label}</Text><Text size="xs" c="dimmed">{detail}</Text></div>
      <Switch aria-label={label} checked={checked} onChange={(event) => onChange(event.currentTarget.checked)} />
    </div>
  );
}

function TargetColumnMappingStatus({ coverage }: { coverage?: ColumnMappingCoverage }) {
  if (!coverage?.configured) {
    return <Badge data-column-mapping-status="true" color="gray" variant="light">Choose target first</Badge>;
  }
  if (coverage.loading) {
    return <Badge data-column-mapping-status="true" color="gray" variant="light">Checking columns</Badge>;
  }
  if (coverage.error) {
    return (
      <Group className="entity-column-mapping-status" gap={4} wrap="nowrap" data-column-mapping-status="true">
        <Badge color="red" variant="light" title={coverage.error}>Columns unavailable</Badge>
        <Button type="button" size="compact-xs" variant="subtle" onClick={coverage.retry}>Retry</Button>
      </Group>
    );
  }
  const invalid = coverage.duplicateSourceCount + coverage.duplicateTargetCount + coverage.invalidMappingCount + coverage.requiredTargetGapCount;
  return (
    <Badge
      data-column-mapping-status="true"
      color={coverage.ready ? 'green' : invalid ? 'red' : 'yellow'}
      variant="light"
      title={invalid ? 'Remove duplicate/stale mappings and resolve required target columns that have no default.' : undefined}
    >
      {coverage.mappedCount}/{coverage.sourceCount} mapped
      {coverage.omittedCount ? ` · ${coverage.omittedCount} target default` : ''}
      {coverage.incompleteCount ? ` · ${coverage.incompleteCount} incomplete` : ''}
      {invalid ? ` · ${invalid} invalid` : ''}
    </Badge>
  );
}

function TargetColumnMappingModal({
  application,
  route,
  tableMapping,
  onClose,
  onSave
}: {
  application: ApplicationSlice;
  route: ApplicationTarget;
  tableMapping: TargetTableMapping;
  onClose: () => void;
  onSave: (mappings: TargetColumnMapping[]) => void;
}) {
  const [draft, setDraft] = useState<ColumnMappingDraftRow[]>([]);
  const [initialized, setInitialized] = useState(false);
  const [search, setSearch] = useState('');
  const sourceColumnsQuery = useQuery({
    queryKey: keys.dataSources.columns(application.dataSourceId, tableMapping.sourceTable, application.schema),
    queryFn: () => fetchOperationColumns(application.dataSourceId, application.schema, tableMapping.sourceTable),
    staleTime: 30_000,
    retry: false
  });
  const targetColumnsQuery = useQuery({
    queryKey: keys.dataSources.columns(route.targetDataSourceId, tableMapping.targetTable, route.targetSchema),
    queryFn: () => fetchOperationColumns(route.targetDataSourceId!, route.targetSchema, tableMapping.targetTable),
    enabled: Boolean(route.targetDataSourceId && route.targetSchema.trim() && tableMapping.targetTable.trim()),
    staleTime: 30_000,
    retry: false
  });
  const sourceColumns = useMemo(() => sourceColumnsQuery.data || [], [sourceColumnsQuery.data]);
  const targetColumns = useMemo(() => targetColumnsQuery.data || [], [targetColumnsQuery.data]);
  const savedMappings = useMemo(() => (route.targetColumnMappings || []).filter(
    (mapping) => samePhysicalIdentifier(mapping.sourceTable, tableMapping.sourceTable)
      && samePhysicalIdentifier(mapping.targetTable, tableMapping.targetTable)
  ), [route.targetColumnMappings, tableMapping.sourceTable, tableMapping.targetTable]);

  useEffect(() => {
    if (initialized || !sourceColumnsQuery.isSuccess || !targetColumnsQuery.isSuccess) return;
    setDraft(buildColumnMappingDraft(sourceColumns, targetColumns, savedMappings));
    setInitialized(true);
  }, [initialized, savedMappings, sourceColumns, sourceColumnsQuery.isSuccess, targetColumns, targetColumnsQuery.isSuccess]);

  const filteredDraft = draft.filter((row) => matchesColumnSearch(row, search));
  const mappedCount = draft.filter((row) => row.mappingAction === 'MAP' && row.targetColumn).length;
  const omittedCount = draft.filter((row) => row.mappingAction === 'OMIT_DEFAULT').length;
  const incompleteCount = Math.max(0, draft.length - mappedCount - omittedCount);
  const selectedTargets = new Set(draft
    .filter((row) => row.mappingAction === 'MAP')
    .map((row) => physicalIdentifierKey(row.targetColumn))
    .filter(Boolean));
  const targetOnlyCount = targetColumns.filter((column) => !selectedTargets.has(physicalIdentifierKey(column.column))).length;
  const requiredTargetGaps = targetColumns.filter((column) => !selectedTargets.has(physicalIdentifierKey(column.column))
    && column.nullable === false
    && !columnDefaultValue(column)
    && !column.autoIncrement
    && !column.generated);
  const loading = sourceColumnsQuery.isPending || targetColumnsQuery.isPending;
  const failed = sourceColumnsQuery.isError || targetColumnsQuery.isError;

  function autoMap() {
    setDraft(buildColumnMappingDraft(sourceColumns, targetColumns, []));
  }

  function save() {
    onSave(draft.filter((row) => row.mappingAction).map((row) => ({
      sourceTable: tableMapping.sourceTable,
      targetTable: tableMapping.targetTable,
      sourceColumn: row.sourceColumn,
      targetColumn: row.mappingAction === 'MAP' ? row.targetColumn : null,
      mappingAction: row.mappingAction!
    })));
  }

  return (
    <Modal
      opened
      onClose={onClose}
      title={`Map columns · ${tableMapping.sourceTable} → ${tableMapping.targetTable}`}
      size="min(1120px, calc(100vw - 32px))"
      centered
      classNames={{ body: 'entity-column-mapping-modal-body' }}
    >
      <Stack gap="md">
        <div className="entity-column-mapping-context">
          <div>
            <Text size="xs" c="dimmed" tt="uppercase" fw={800}>Source</Text>
            <Text fw={800}>{application.dataSourceName} / {application.schema} / {tableMapping.sourceTable}</Text>
          </div>
          <IconArrowRight size={18} />
          <div>
            <Text size="xs" c="dimmed" tt="uppercase" fw={800}>Target</Text>
            <Text fw={800}>{route.targetSchema} / {tableMapping.targetTable}</Text>
          </div>
        </div>

        {loading ? <div className="entity-column-mapping-state"><Loader size="sm" /><Text size="sm">Loading live source and target columns…</Text></div> : null}
        {sourceColumnsQuery.isError ? (
          <Alert color="red" icon={<IconAlertTriangle size={17} />} title="Source columns could not be loaded">
            <Group justify="space-between" align="center" wrap="wrap">
              <Text size="sm">{queryError(sourceColumnsQuery.error)}</Text>
              <Button type="button" size="xs" variant="light" color="red" onClick={() => { void sourceColumnsQuery.refetch(); }}>Retry source columns</Button>
            </Group>
          </Alert>
        ) : null}
        {targetColumnsQuery.isError ? (
          <Alert color="red" icon={<IconAlertTriangle size={17} />} title="Target columns could not be loaded">
            <Group justify="space-between" align="center" wrap="wrap">
              <Text size="sm">{queryError(targetColumnsQuery.error)}</Text>
              <Button type="button" size="xs" variant="light" color="red" onClick={() => { void targetColumnsQuery.refetch(); }}>Retry target columns</Button>
            </Group>
          </Alert>
        ) : null}
        {!loading && !failed && !sourceColumns.length ? <Alert color="yellow" icon={<IconAlertTriangle size={17} />} title="No source columns returned">Check the source table and metadata permissions before mapping.</Alert> : null}
        {!loading && !failed && sourceColumns.length > 0 && !targetColumns.length ? <Alert color="yellow" icon={<IconAlertTriangle size={17} />} title="No target columns returned">The selected target table is missing or its columns are not visible to this connection.</Alert> : null}

        {!loading && !failed && sourceColumns.length > 0 && targetColumns.length > 0 ? (
          <>
            <Group justify="space-between" align="flex-end" wrap="wrap">
              <TextInput
                leftSection={<IconSearch size={16} />}
                label="Find source or target column"
                placeholder="Search columns"
                value={search}
                onChange={(event) => setSearch(event.currentTarget.value)}
                spellCheck={false}
                w="min(420px, 100%)"
              />
              <Group gap="xs">
                <Badge color={incompleteCount ? 'yellow' : 'green'} variant="light">{mappedCount}/{draft.length} mapped</Badge>
                {omittedCount ? <Badge color="blue" variant="light">{omittedCount} target default</Badge> : null}
                <Badge color="gray" variant="outline">{targetOnlyCount} target-only</Badge>
                <Button type="button" variant="light" size="xs" leftSection={<IconWand size={15} />} onClick={autoMap}>Auto-match names</Button>
              </Group>
            </Group>
            {incompleteCount ? (
              <Alert color="yellow" icon={<IconAlertTriangle size={17} />} title={`${incompleteCount} source column${incompleteCount === 1 ? '' : 's'} need a choice`}>
                Map each source column to a target, or explicitly choose Omit / use target default. An accidental blank remains incomplete.
              </Alert>
            ) : null}
            {requiredTargetGaps.length ? (
              <Alert color="red" icon={<IconAlertTriangle size={17} />} title={`${requiredTargetGaps.length} required target column${requiredTargetGaps.length === 1 ? '' : 's'} need a source mapping`}>
                These target columns are not nullable and expose no database default: {requiredTargetGaps.map((column) => column.column).join(', ')}.
              </Alert>
            ) : null}
            <ScrollArea h={Math.min(520, Math.max(230, draft.length * 82 + 52))} type="auto">
              <Table className="entity-column-mapping-table" striped highlightOnHover verticalSpacing="xs" horizontalSpacing="sm" miw={760}>
                <Table.Thead>
                  <Table.Tr><Table.Th>Source column</Table.Th><Table.Th /><Table.Th>Target column</Table.Th><Table.Th>Status</Table.Th></Table.Tr>
                </Table.Thead>
                <Table.Tbody>
                  {filteredDraft.map((row) => {
                    const sourceColumn = sourceColumns.find((column) => samePhysicalIdentifier(column.column, row.sourceColumn));
                    const options = targetColumnOptions(targetColumns, draft, row.sourceColumn);
                    return (
                      <Table.Tr key={row.sourceColumn}>
                        <Table.Td><Text fw={750} ff="monospace" size="sm">{row.sourceColumn}</Text><Text size="xs" c="dimmed">{columnTypeLabel(sourceColumn)}</Text></Table.Td>
                        <Table.Td><IconArrowRight size={15} /></Table.Td>
                        <Table.Td>
                          <Stack gap={4}>
                            <Group gap={6} wrap="nowrap" align="flex-start">
                              <ArchitectureSearchChoice
                                label={`Target column for ${row.sourceColumn}`}
                                hideLabel
                                placeholder={row.mappingAction === 'OMIT_DEFAULT' ? 'Omitted — target default' : 'Incomplete — search target columns'}
                                options={options}
                                value={row.mappingAction === 'MAP' ? row.targetColumn || null : null}
                                disabled={row.mappingAction === 'OMIT_DEFAULT'}
                                modalTitle={`Choose target column for ${row.sourceColumn}`}
                                searchPlaceholder="Search target columns"
                                emptyMessage="No target columns match your search."
                                onChange={(value) => setDraft((current) => current.map((candidate) => samePhysicalIdentifier(candidate.sourceColumn, row.sourceColumn)
                                  ? { ...candidate, targetColumn: value || '', mappingAction: value ? 'MAP' : null }
                                  : candidate))}
                                clearable
                                className="entity-column-target-choice"
                              />
                              <Button
                                type="button"
                                size="xs"
                                variant={row.mappingAction === 'OMIT_DEFAULT' ? 'light' : 'default'}
                                aria-label={`Omit ${row.sourceColumn} and use target default`}
                                title="Do not project this source column. Unmapped target columns use their database default or nullability contract."
                                onClick={() => setDraft((current) => current.map((candidate) => samePhysicalIdentifier(candidate.sourceColumn, row.sourceColumn)
                                  ? {
                                      ...candidate,
                                      targetColumn: '',
                                      mappingAction: candidate.mappingAction === 'OMIT_DEFAULT' ? null : 'OMIT_DEFAULT'
                                    }
                                  : candidate))}
                              >
                                {row.mappingAction === 'OMIT_DEFAULT' ? 'Target default' : 'Omit / default'}
                              </Button>
                            </Group>
                            {row.mappingAction === 'OMIT_DEFAULT' ? <Text size="xs" c="dimmed">{omittedSourceBehavior(row.sourceColumn, targetColumns)}</Text> : null}
                          </Stack>
                        </Table.Td>
                        <Table.Td>
                          <Badge color={row.mappingAction === 'MAP' ? 'green' : row.mappingAction === 'OMIT_DEFAULT' ? 'blue' : 'yellow'} variant="light">
                            {row.mappingAction === 'MAP' ? 'Mapped' : row.mappingAction === 'OMIT_DEFAULT' ? 'Target default' : 'Incomplete'}
                          </Badge>
                        </Table.Td>
                      </Table.Tr>
                    );
                  })}
                </Table.Tbody>
              </Table>
              {!filteredDraft.length ? <Text c="dimmed" size="sm" ta="center" py="xl">No source or selected target columns match this search.</Text> : null}
            </ScrollArea>
          </>
        ) : null}

        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>Cancel</Button>
          <Button onClick={save} disabled={loading || failed || !sourceColumns.length || !targetColumns.length || incompleteCount > 0 || requiredTargetGaps.length > 0}>Save column mappings</Button>
        </Group>
      </Stack>
    </Modal>
  );
}

function StageHeader({ title, description }: { title: string; description: string }) {
  return <header className="entity-operation-stage-header"><div><Text fw={900} size="lg">{title}</Text><Text c="dimmed" size="sm">{description}</Text></div></header>;
}

function StageActions({ children }: { children: ReactNode }) {
  return <div className="entity-operation-stage-actions">{children}</div>;
}

function Fact({ label, value }: { label: string; value: string }) {
  return <div><Text size="xs" c="dimmed" tt="uppercase" fw={800}>{label}</Text><Text fw={900}>{value}</Text></div>;
}

function LifecycleAction({ number, title, detail, icon, action }: { number: string; title: string; detail: string; icon: ReactNode; action: ReactNode }) {
  return <article><div className="entity-lifecycle-icon"><span>{number}</span>{icon}</div><Text fw={900}>{title}</Text><Text size="sm" c="dimmed">{detail}</Text><div>{action}</div></article>;
}

function SampleTableView({ table }: { table: ExecutionSampleTable }) {
  const status = String(table.status || (table.rows?.length ? 'READY' : 'EMPTY')).toUpperCase();
  const columns = table.columns || [];
  const rows = table.rows || [];
  if (status === 'ERROR' || table.error) {
    return (
      <div className="entity-operation-empty entity-sample-state-error" role="alert">
        <IconX size={30} />
        <Text fw={800}>Could not sample {table.targetTable}</Text>
        <Text size="sm" c="dimmed" maw={680} ta="center">{safeRunMessage(table.error) || 'The target table returned a sample error.'}</Text>
        <Badge color="red" variant="light">ERROR</Badge>
      </div>
    );
  }
  if (!rows.length) {
    return (
      <div className="entity-operation-empty">
        <IconEye size={30} />
        <Text fw={800}>{table.targetTable} returned no sampled rows</Text>
        <Text size="sm" c="dimmed">An empty table is allowed and is retained as explicit validation evidence.</Text>
        <Badge color="gray" variant="light">EMPTY</Badge>
      </div>
    );
  }
  if (!columns.length) {
    return (
      <div className="entity-operation-empty">
        <IconEye size={30} />
        <Text fw={800}>No displayable columns were returned</Text>
        <Text size="sm" c="dimmed">The sample contained rows, but the protected response exposed no column metadata.</Text>
        <Badge color="gray" variant="light">NO COLUMNS</Badge>
      </div>
    );
  }
  return (
    <article className="entity-sample-table-shell">
      <header>
        <div><Text fw={850}>{table.targetTable}</Text>{table.sourceTable && table.sourceTable !== table.targetTable ? <Text size="xs" c="dimmed">Mapped from {table.sourceTable}</Text> : null}</div>
        <Group gap="xs"><Badge color={statusColor(status)} variant="light">{status}</Badge><Text size="xs" c="dimmed">{rows.length} transient row{rows.length === 1 ? '' : 's'}</Text></Group>
      </header>
      <ScrollArea type="auto" offsetScrollbars>
        <Table className="entity-sample-table" miw={Math.max(680, columns.length * 170)} verticalSpacing="xs" horizontalSpacing="sm" striped highlightOnHover>
          <Table.Thead>
            <Table.Tr>
              {columns.map((column) => (
                <Table.Th key={column.name}>
                  <Stack gap={3}>
                    <Text size="xs" fw={850} ff="monospace">{column.name}</Text>
                    <Group gap={4} wrap="wrap">
                      <Badge size="xs" color="gray" variant="outline">{column.dataType || 'TYPE UNKNOWN'}</Badge>
                      {column.action ? <Badge size="xs" color={actionColor(column.action)} variant="light">{column.action}</Badge> : null}
                      {column.pii ? <Badge size="xs" color="red" variant="light" leftSection={<IconLock size={9} />}>{column.piiType || 'PII'} · PROTECTED</Badge> : null}
                    </Group>
                  </Stack>
                </Table.Th>
              ))}
            </Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {rows.map((row, rowIndex) => (
              <Table.Tr key={rowIndex}>
                {columns.map((column) => <Table.Td key={column.name}><SampleCellValue column={column} cell={sampleCell(row[column.name])} /></Table.Td>)}
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      </ScrollArea>
    </article>
  );
}

function SampleCellValue({ column, cell }: { column: ExecutionSampleColumn; cell: ExecutionSampleCell }) {
  const state = String(cell.state || 'UNAVAILABLE').toUpperCase();
  const protectedValue = column.pii || state === 'PROTECTED';
  const correlation = safeContextValue(cell.correlationToken);
  const display = protectedValue
    ? state === 'PROTECTED' ? safeSampleValue(cell.displayValue) || 'Protected' : 'Protected'
    : state === 'NULL' ? 'NULL' : state === 'UNAVAILABLE' ? 'Unavailable' : safeSampleValue(cell.displayValue);
  return (
    <Stack gap={3} className={protectedValue ? 'entity-sample-cell is-protected' : 'entity-sample-cell'}>
      <Text size="xs" ff="monospace" truncate title={display}>{display}</Text>
      {correlation ? <Badge size="xs" color="blue" variant="light">ref {correlation}</Badge> : null}
    </Stack>
  );
}

function sampleCell(value: unknown): ExecutionSampleCell {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as ExecutionSampleCell : { state: 'UNAVAILABLE' };
}

function safeSampleValue(value: unknown) {
  if (value == null) return '';
  if (typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean') return String(value).slice(0, 180);
  return '[protected value]';
}

function sampleValidationErrors(sample?: ExecutionSampleResponse): string[] {
  if (!sample) return [];
  const errors: string[] = [];
  if (sample.truncated) errors.push('The sample response was truncated, so release coverage is incomplete.');
  if (String(sample.status || '').toUpperCase() === 'ERROR') errors.push('The release-level sample response is ERROR.');
  (sample.applications || []).filter((application) => application.required !== false).forEach((application) => {
    const label = application.label || application.applicationSlice;
    if (String(application.status || '').toUpperCase() === 'ERROR') errors.push(`${label}: application sample failed.`);
    const targetType = sampleApplicationTargetType(application);
    const artifacts = application.artifacts || [];
    if (targetType !== 'DATABASE') {
      if (!artifacts.length) errors.push(`${label}: no artifact or API delivery evidence was returned.`);
      artifacts.forEach((artifact) => {
        const artifactType = artifactTargetType(artifact);
        if (!artifactIsReady(artifact)) errors.push(`${label}: ${targetTypeLabel(artifactType)} output is not ready.`);
        if (isFileTarget(artifactType)) {
          if (!String(artifact.sha256 || '').trim()) errors.push(`${label}: downloadable artifact checksum is missing.`);
          if (!String(artifact.expiresAt || '').trim()) errors.push(`${label}: downloadable artifact expiry is missing.`);
          if (artifact.rowCount == null || !Number.isFinite(Number(artifact.rowCount)) || Number(artifact.rowCount) < 0) errors.push(`${label}: downloadable artifact row count is missing.`);
        }
        if (artifactType === 'HTTP_API') {
          const httpStatus = Number(artifact.httpStatus || 0);
          if (httpStatus < 200 || httpStatus >= 300) errors.push(`${label}: HTTP delivery did not return a successful status.`);
          if (artifact.deliveredRows == null || Number(artifact.deliveredRows) < 0) errors.push(`${label}: HTTP delivered-row evidence is missing.`);
        }
      });
    }
    const coverage = application.coverage;
    if (coverage && typeof coverage === 'object') {
      const expected = Number(coverage.expectedTables || 0);
      const sampled = Number(coverage.sampledTables || 0);
      const failed = Number(coverage.errorTables || 0);
      if (coverage.complete === false || failed > 0 || (expected > 0 && sampled !== expected)) {
        errors.push(`${label}: sample coverage is incomplete (${sampled}/${expected || '?'} tables, ${failed} error).`);
      }
      if (coverage.contradiction || coverage.contradictions?.length) {
        errors.push(`${label}: empty sample evidence contradicts the reported release coverage.`);
      }
    } else if (typeof coverage === 'string' && ['ERROR', 'INCOMPLETE', 'TRUNCATED', 'CONTRADICTION'].includes(coverage.toUpperCase())) {
      errors.push(`${label}: sample coverage is ${coverage.toUpperCase()}.`);
    }
    (application.tables || []).forEach((table) => {
      if (String(table.status || '').toUpperCase() === 'ERROR' || table.error) errors.push(`${label} / ${table.targetTable}: ${safeRunMessage(table.error) || 'sample failed.'}`);
    });
  });
  return Array.from(new Set(errors));
}

function sampleApplicationTargetType(application: ExecutionSampleApplication) {
  return savedTargetType(application.targetType || application.artifacts?.[0]?.targetType);
}

function sampleApplicationTargetDescription(application: ExecutionSampleApplication) {
  const targetType = sampleApplicationTargetType(application);
  if (targetType === 'DATABASE') {
    return `${application.targetDataSourceName || application.targetEngine || 'Target database'} / ${application.targetSchema || 'default schema'}`;
  }
  if (targetType === 'HTTP_API') {
    const host = safeArtifactText(application.artifacts?.[0]?.endpointHost);
    return `${targetTypeLabel(targetType)}${host ? ` / ${host}` : ''}`;
  }
  return `${targetTypeLabel(targetType)} artifact`;
}

function executionReconciled(status?: ExecutionStatus) {
  return String(status?.reconciliation?.status || '').toUpperCase() === 'PASSED'
    || ['RECONCILED', 'CERTIFIED'].includes(String(status?.status || '').toUpperCase());
}

function executionCertified(status?: ExecutionStatus) {
  return String(status?.certification?.status || '').toUpperCase() === 'CERTIFIED'
    || String(status?.status || '').toUpperCase() === 'CERTIFIED';
}

function sameExecutionPlan(status: ExecutionStatus | undefined, planId?: number) {
  return Boolean(status && planId && Number(status.planId) === Number(planId));
}

function executionSampleSignature(status?: ExecutionStatus) {
  if (!status || !executionReconciled(status)) return '';
  const runs = (status.applications || []).map((run) => ({
    slice: String(run.applicationSlice || run.applicationSliceLabel || run.name || ''),
    run: String(run.runKey || run.runId || run.jobId || ''),
    status: String(run.status || '').toUpperCase()
  })).sort((left, right) => `${left.slice}:${left.run}`.localeCompare(`${right.slice}:${right.run}`));
  const reconciliation = status.reconciliation || {};
  const runKeys = Array.isArray(reconciliation.runKeys) ? reconciliation.runKeys.map(String).sort() : [];
  return JSON.stringify({
    planId: status.planId,
    runs,
    reconciliation: {
      status: String(reconciliation.status || '').toUpperCase(),
      reconciledAt: String(reconciliation.reconciledAt || ''),
      runKeys
    }
  });
}

function coverageLabel(coverage?: ExecutionSampleCoverage | string | null) {
  if (typeof coverage === 'string') return `COVERAGE ${coverage.toUpperCase()}`;
  if (!coverage) return 'COVERAGE UNKNOWN';
  const expected = Number(coverage.expectedTables || 0);
  const sampled = Number(coverage.sampledTables || 0);
  const failed = Number(coverage.errorTables || 0);
  return `${coverage.complete && failed === 0 ? 'COVERAGE' : 'INCOMPLETE'} ${sampled}/${expected || '?'}${failed ? ` · ${failed} ERROR` : ''}`;
}

function coverageColor(coverage?: ExecutionSampleCoverage | string | null) {
  if (typeof coverage === 'string') return ['COMPLETE', 'READY', 'PASSED'].includes(coverage.toUpperCase()) ? 'green' : 'red';
  if (!coverage) return 'gray';
  return coverage.complete && Number(coverage.errorTables || 0) === 0 ? 'green' : 'red';
}

function formatSampleTime(value?: string | null) {
  if (!value) return 'just now';
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? 'at an unreported time' : parsed.toLocaleString();
}

function actionColor(action?: string | null) {
  const value = String(action || '').toUpperCase();
  if (value === 'GENERATE') return 'violet';
  if (value === 'MASK') return 'blue';
  if (value === 'SUPPRESS') return 'red';
  if (value === 'LOOKUP') return 'teal';
  return 'gray';
}

function parseJson(value?: string | null): Record<string, unknown> {
  if (!value) return {};
  try { return JSON.parse(value) as Record<string, unknown>; } catch { return {}; }
}

function guidewireDemoCaseCode(entityName?: string, planJson?: string | null): string | null {
  if (!entityName?.startsWith('Insurance demo - ')) return null;
  const tablePlans = parseJson(planJson).tablePlans;
  if (!Array.isArray(tablePlans)) return null;
  for (const tablePlan of tablePlans) {
    if (!tablePlan || typeof tablePlan !== 'object' || !Array.isArray(tablePlan.criteria)) continue;
    for (const criterion of tablePlan.criteria) {
      if (criterion?.column !== 'scenario_code' || criterion?.operator !== 'EQ') continue;
      const code = String(criterion.value || '');
      if (['DUI_RENEWAL', 'BILLING_DELINQUENCY', 'CLAIM_PARTIAL_CHECK'].includes(code)) return code;
    }
  }
  return null;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value && typeof value === 'object' && !Array.isArray(value));
}

function savedOperationMode(value: unknown): OperationMode {
  const operation = String(value || '').toUpperCase();
  return ['EXTRACT_ONLY', 'SUBSET_MASK', 'SYNTHETIC', 'HYBRID'].includes(operation)
    ? operation as OperationMode
    : 'SUBSET_MASK';
}

function savedTargetType(value: unknown): TargetType {
  const rawTargetType = String(value || 'DATABASE').trim().toUpperCase();
  const targetType = rawTargetType === 'SQL'
    ? 'SQL_SCRIPT'
    : rawTargetType === 'DB'
      ? 'DATABASE'
      : rawTargetType;
  return ['DATABASE', 'CSV', 'XLSX', 'JSON', 'SQL_SCRIPT', 'HTTP_API'].includes(targetType)
    ? targetType as TargetType
    : 'DATABASE';
}

function isFileTarget(value: unknown): value is 'CSV' | 'XLSX' | 'JSON' | 'SQL_SCRIPT' {
  return ['CSV', 'XLSX', 'JSON', 'SQL_SCRIPT'].includes(savedTargetType(value));
}

function defaultOutputConfiguration(systemName: string, targetType: TargetType): OutputConfiguration {
  const base = artifactBaseName(systemName);
  if (targetType === 'CSV') return {
    fileName: `${base}-csv.zip`,
    compression: 'AUTO',
    includeHeader: true,
    delimiter: ',',
    quoteCharacter: '"',
    encoding: 'UTF-8'
  };
  if (targetType === 'XLSX') return { fileName: `${base}.xlsx`, includeHeader: true };
  if (targetType === 'JSON') return {
    fileName: `${base}-json.zip`,
    compression: 'AUTO',
    jsonLayout: 'ARRAY',
    prettyPrint: false,
    encoding: 'UTF-8'
  };
  if (targetType === 'SQL_SCRIPT') return {
    fileName: `${base}.sql`,
    compression: 'NONE',
    sqlDialect: 'ANSI',
    includeDdl: false,
    insertBatchSize: 100,
    encoding: 'UTF-8'
  };
  if (targetType === 'HTTP_API') return {
    endpointUrl: '',
    httpMethod: 'POST',
    contentType: 'application/json',
    deliveryMode: 'BATCHED',
    batchSize: 500,
    timeoutSeconds: 30,
    idempotencyHeader: 'Idempotency-Key',
    secretRef: ''
  };
  return {};
}

function savedOutputConfiguration(systemName: string, targetType: TargetType, raw: unknown): OutputConfiguration {
  const defaults = defaultOutputConfiguration(systemName, targetType);
  if (!isRecord(raw)) return defaults;
  const output: OutputConfiguration = { ...defaults };
  const textKeys: Array<keyof Pick<OutputConfiguration,
    'fileName' | 'delimiter' | 'quoteCharacter' | 'endpointUrl' | 'idempotencyHeader' | 'secretRef'>> = [
      'fileName', 'delimiter', 'quoteCharacter', 'endpointUrl', 'idempotencyHeader', 'secretRef'
    ];
  textKeys.forEach((key) => {
    if (raw[key] != null) output[key] = String(raw[key]);
  });
  if (['AUTO', 'NONE', 'ZIP'].includes(String(raw.compression || '').toUpperCase())) {
    output.compression = String(raw.compression).toUpperCase() as OutputConfiguration['compression'];
  }
  if (['ARRAY', 'NDJSON'].includes(String(raw.jsonLayout || '').toUpperCase())) {
    output.jsonLayout = String(raw.jsonLayout).toUpperCase() as OutputConfiguration['jsonLayout'];
  }
  const rawSqlDialect = String(raw.sqlDialect || '').toUpperCase().replace('SQLSERVER', 'SQL_SERVER');
  if (['POSTGRES', 'ORACLE', 'DB2', 'SQL_SERVER', 'ANSI'].includes(rawSqlDialect)) {
    output.sqlDialect = rawSqlDialect as OutputConfiguration['sqlDialect'];
  }
  if (['POST', 'PUT'].includes(String(raw.httpMethod || '').toUpperCase())) {
    output.httpMethod = String(raw.httpMethod).toUpperCase() as OutputConfiguration['httpMethod'];
  }
  if (['application/json', 'text/csv'].includes(String(raw.contentType || '').toLowerCase())) {
    output.contentType = String(raw.contentType).toLowerCase() as OutputConfiguration['contentType'];
  }
  const rawDeliveryMode = String(raw.deliveryMode || '').toUpperCase()
    .replace(/^BATCH$/, 'BATCHED')
    .replace(/^ROW$/, 'SINGLE_REQUEST');
  if (['BATCHED', 'SINGLE_REQUEST'].includes(rawDeliveryMode)) {
    output.deliveryMode = rawDeliveryMode as OutputConfiguration['deliveryMode'];
  }
  if (typeof raw.includeHeader === 'boolean') output.includeHeader = raw.includeHeader;
  if (typeof raw.prettyPrint === 'boolean') output.prettyPrint = raw.prettyPrint;
  if (typeof raw.includeDdl === 'boolean') output.includeDdl = raw.includeDdl;
  const insertBatchSize = positiveInteger(raw.insertBatchSize);
  const batchSize = positiveInteger(raw.batchSize);
  const timeoutSeconds = positiveInteger(raw.timeoutSeconds);
  if (insertBatchSize) output.insertBatchSize = insertBatchSize;
  if (batchSize) output.batchSize = batchSize;
  if (timeoutSeconds) output.timeoutSeconds = timeoutSeconds;
  if (isRecord(raw.headers)) {
    output.headers = Object.fromEntries(Object.entries(raw.headers)
      .filter(([name, value]) => !sensitiveHeaderName(name) && typeof value === 'string')
      .map(([name, value]) => [name, String(value)]));
  }
  return output;
}

function artifactBaseName(value: string) {
  return String(value || 'entity-output')
    .normalize('NFKD')
    .replace(/[^a-zA-Z0-9._-]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 100)
    .toLowerCase() || 'entity-output';
}

function operationDisplayName(value: unknown) {
  const operation = savedOperationMode(value);
  return OPERATION_OPTIONS.find((option) => option.value === operation)?.label || operation;
}

function savedSliceRoute(application: ApplicationSlice, slice: Record<string, unknown>): ApplicationTarget {
  const targetType = savedTargetType(slice.targetType);
  const targetTableMappings = savedTableMappings(application.tables, slice.targetTableMappings);
  const targetColumnMappings = savedColumnMappings(slice.targetColumnMappings, targetTableMappings);
  const requestedLoader = String(slice.requestedLoaderStrategy || 'AUTO').toUpperCase();
  const loaderStrategy: LoaderChoice = ['AUTO', 'NATIVE', 'JDBC'].includes(requestedLoader)
    ? requestedLoader as LoaderChoice
    : 'AUTO';
  const validationRules = Array.isArray(slice.validationRules)
    ? slice.validationRules.map((value) => String(value).trim()).filter(Boolean)
    : [];
  const batchSize = positiveInteger(slice.batchSize);
  return {
    systemName: application.label,
    targetType,
    outputConfiguration: savedOutputConfiguration(application.label, targetType, slice.outputConfiguration),
    targetDataSourceId: positiveInteger(slice.targetDataSourceId),
    targetSchema: String(slice.targetSchema || '').trim(),
    policyId: positiveInteger(slice.policyId),
    loadAction: String(slice.loadAction || 'INSERT').toUpperCase(),
    targetPrep: String(slice.targetPrep || 'NONE').toUpperCase(),
    batchSize,
    required: slice.required !== false,
    targetTableMappings,
    targetColumnMappings,
    loaderStrategy,
    validationRules: validationRules.length ? validationRules : ['ROW_COUNT', 'REFERENTIAL_INTEGRITY', 'PRIVACY'],
    confirmInPlaceSubsetDelete: slice.confirmInPlaceSubsetDelete === true
  };
}

function savedTableMappings(sourceTables: string[], raw: unknown): TargetTableMapping[] {
  const rows: TargetTableMapping[] = [];
  if (Array.isArray(raw)) {
    raw.filter(isRecord).forEach((entry) => {
      const sourceTable = String(entry.sourceTable || '').trim();
      const targetTable = String(entry.targetTable || '').trim();
      if (sourceTable && targetTable) rows.push({ sourceTable, targetTable });
    });
  } else if (isRecord(raw)) {
    Object.entries(raw).forEach(([sourceTable, target]) => {
      const targetTable = String(target || '').trim();
      if (sourceTable.trim() && targetTable) rows.push({ sourceTable: sourceTable.trim(), targetTable });
    });
  }
  return sourceTables.map((sourceTable) => {
    const exact = rows.filter((row) => samePhysicalIdentifier(row.sourceTable, sourceTable));
    const folded = rows.filter((row) => sameIdentifier(row.sourceTable, sourceTable));
    const saved = exact.length === 1 ? exact[0] : folded.length === 1 ? folded[0] : undefined;
    return { sourceTable, targetTable: saved?.targetTable || sourceTable };
  });
}

function savedColumnMappings(raw: unknown, tableMappings: TargetTableMapping[]): TargetColumnMapping[] {
  if (!Array.isArray(raw)) return [];
  const saved: TargetColumnMapping[] = [];
  raw.filter(isRecord).forEach((entry) => {
    const sourceTable = String(entry.sourceTable || '').trim();
    const sourceColumn = String(entry.sourceColumn || '').trim();
    const exactTable = tableMappings.find((mapping) => samePhysicalIdentifier(mapping.sourceTable, sourceTable));
    const foldedTables = tableMappings.filter((mapping) => sameIdentifier(mapping.sourceTable, sourceTable));
    const matchingTable = exactTable || (foldedTables.length === 1 ? foldedTables[0] : undefined);
    if (!matchingTable || !sourceColumn) return;
    const action = String(entry.mappingAction || (entry.targetColumn ? 'MAP' : '')).toUpperCase();
    if (action === 'OMIT_DEFAULT') {
      saved.push({
        sourceTable: matchingTable.sourceTable,
        targetTable: matchingTable.targetTable,
        sourceColumn,
        targetColumn: null,
        mappingAction: 'OMIT_DEFAULT'
      });
      return;
    }
    const targetColumn = String(entry.targetColumn || '').trim();
    if (action !== 'MAP' || !targetColumn) return;
    saved.push({
      sourceTable: matchingTable.sourceTable,
      targetTable: matchingTable.targetTable,
      sourceColumn,
      targetColumn,
      mappingAction: 'MAP'
    });
  });
  return saved;
}

function applicationRetryable(run: ApplicationRun) {
  return ['FAILED', 'CANCELLED', 'CANCELED'].includes(String(run.status || '').toUpperCase());
}

function insufficientPrivilegesFailure(run: ApplicationRun) {
  const conflict = parseJson(run.conflictJson);
  const evidence = [
    run.message,
    conflict.message,
    ...parsedTableRunStates(run).flatMap((table) => [table.error, table.message])
  ].filter(Boolean).join(' ');
  return /\[PRIVILEGE\]|\bORA-01031\b|insufficient\s+privileges?|returned\s+no\s+visible\s+columns|missing\s+object\s+privileges|will\s+not\s+auto-create\s+a\s+table\s+in\s+another\s+Oracle\s+schema/i.test(evidence);
}

function runFailureContext(run: ApplicationRun) {
  const spec = parseJson(run.specJson);
  const metrics = runExecutionMetrics(run);
  const states = parsedTableRunStates(run);
  const meta = states.find((state) => state.table === '__meta__');
  const failedTable = states.find((state) => String(state.state || '').toUpperCase() === 'FAILED');
  const phase = String(meta?.jobPhase || metrics.stage || (applicationRetryable(run) ? 'FAILED' : 'PROVISION')).toUpperCase();
  const table = safeContextValue(metrics.currentTable || failedTable?.table);
  const target = safeContextValue(run.targetDataSourceName || run.targetEngine) || 'configured target';
  const schema = safeContextValue(run.targetSchema || spec.targetSchema) || 'default';
  const loadAction = safeContextValue(run.loadAction || spec.loadAction) || 'INSERT';
  const targetPrep = safeContextValue(run.targetPrep || spec.targetPrep) || 'NONE';
  const loader = loaderText(run.effectiveLoaderStrategy || spec.effectiveLoaderStrategy
    || spec.loaderStrategy || run.loaderStrategy || metrics.loaderStrategy);
  return {
    phase,
    table,
    target,
    schema,
    loadAction,
    targetPrep,
    loader,
    message: safeRunMessage(run.message) || 'Run failed without a detailed database message.'
  };
}

function applicationRunTargetType(run: ApplicationRun) {
  const spec = parseJson(run.specJson);
  return savedTargetType(run.targetType || spec.targetType);
}

function applicationRunTargetLabel(run: ApplicationRun) {
  const targetType = applicationRunTargetType(run);
  if (targetType === 'DATABASE') return run.targetDataSourceName || run.targetEngine || 'Target database';
  if (targetType === 'HTTP_API') {
    const evidence = isRecord(run.outputEvidence) ? run.outputEvidence : {};
    return `${targetTypeLabel(targetType)}${evidence.endpointHost ? ` · ${safeArtifactText(evidence.endpointHost)}` : ''}`;
  }
  return `${targetTypeLabel(targetType)} artifact`;
}

function artifactTargetType(artifact: ExecutionArtifact) {
  if (artifact.targetType) return savedTargetType(artifact.targetType);
  const contentType = String(artifact.contentType || '').toLowerCase();
  const fileName = String(artifact.fileName || '').toLowerCase();
  if (contentType.includes('spreadsheet') || fileName.endsWith('.xlsx')) return 'XLSX';
  if (contentType.includes('csv') || fileName.endsWith('.csv')) return 'CSV';
  if (contentType.includes('json') || fileName.endsWith('.json') || fileName.endsWith('.ndjson')) return 'JSON';
  if (contentType.includes('sql') || fileName.endsWith('.sql')) return 'SQL_SCRIPT';
  if (artifact.httpStatus != null || artifact.deliveryStatus || artifact.endpointHost) return 'HTTP_API';
  return 'CSV';
}

function artifactIsReady(artifact: ExecutionArtifact) {
  const status = String(artifact.deliveryStatus || artifact.status || '').toUpperCase();
  return ['READY', 'AVAILABLE', 'COMPLETED', 'DELIVERED', 'SUCCESS'].includes(status);
}

function artifactDownloadHref(planId: number, artifactId: string | number) {
  return `/api/business-entities/execution-plans/${encodeURIComponent(String(planId))}/artifacts/${encodeURIComponent(String(artifactId))}/download`;
}

function safeDownloadName(value: unknown) {
  const fileName = String(value || 'forgetdm-output').trim().split(/[\\/]/).pop() || 'forgetdm-output';
  return fileName.replace(/[\u0000-\u001f:*?"<>|]/g, '-').slice(0, 180) || 'forgetdm-output';
}

function safeArtifactText(value: unknown) {
  const text = String(value || '').trim();
  return text.replace(/[\r\n\u0000-\u001f]+/g, ' ').slice(0, 240);
}

function formatBytes(value: unknown) {
  const bytes = Number(value || 0);
  if (!Number.isFinite(bytes) || bytes <= 0) return 'Size pending';
  if (bytes < 1024) return `${bytes.toLocaleString()} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(1)} GB`;
}

function formatArtifactTime(value: unknown) {
  const date = new Date(String(value || ''));
  return Number.isNaN(date.getTime()) ? 'time unavailable' : date.toLocaleString();
}

function safeContextValue(value: unknown) {
  const text = String(value ?? '').trim();
  return text ? text.slice(0, 160) : '';
}

function safeRunMessage(value?: string | null) {
  const firstLine = String(value || '').split(/\r?\n/).map((line) => line.trim()).find(Boolean) || '';
  return firstLine
    .replace(/https?:\/\/\S+/gi, '')
    .replace(/\b(password|passwd|pwd|token|secret)\s*[:=]\s*\S+/gi, '$1=***')
    .replace(/\bKey\s*\(([^)]*)\)\s*=\s*\([^)]*\)/gi, 'Key ($1)=(redacted)')
    .replace(/\bVALUES?\s*\([^)]*\)/gi, 'VALUES (…)')
    .replace(/'[^']*'/g, "'…'")
    .trim()
    .slice(0, 320);
}

function statusColor(status?: string | null) {
  const value = String(status || '').toUpperCase();
  if (['COMPLETED', 'RECONCILED', 'CERTIFIED', 'SUCCESS', 'READY', 'PASSED'].includes(value)) return 'green';
  if (['FAILED', 'ERROR', 'CANCELLED', 'CANCELED', 'PARTIAL_FAILED', 'RECONCILIATION_FAILED', 'LAUNCH_FAILED', 'REJECTED'].includes(value)) return 'red';
  if (['RUNNING', 'STARTED'].includes(value)) return 'blue';
  if (value === 'COMPLETED_WITH_WARNINGS') return 'yellow';
  if (value === 'EMPTY') return 'gray';
  return 'yellow';
}

function progressFor(status?: string) {
  const value = String(status || '').toUpperCase();
  if (['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'RECONCILED', 'RECONCILIATION_FAILED', 'CERTIFIED', 'SUCCESS'].includes(value)) return 100;
  if (['FAILED', 'ERROR', 'PARTIAL_FAILED', 'CANCELLED', 'CANCELED', 'LAUNCH_FAILED', 'REJECTED'].includes(value)) return 100;
  if (['RUNNING', 'STARTED'].includes(value)) return 62;
  return 12;
}

function operationLabel(mode: OperationMode) {
  return OPERATION_OPTIONS.find((option) => option.value === mode)?.label || mode;
}

function rowLimitLabel(mode: OperationMode) {
  return mode === 'SYNTHETIC' ? 'Exact rows per generated table' : 'Driver rows per application';
}

function rowLimitExplanation(mode: OperationMode) {
  if (mode === 'SYNTHETIC') {
    return 'Generates exactly this many rows for every included architecture table. Source row counts are not used; governed links keep generated keys consistent across applications.';
  }
  return 'Optional: clear this field for no driver row limit. Saved criteria, table limits and Q1/Q2 traversal still apply. Linked applications follow the root selection; otherwise each application selects its own driver rows.';
}

function positiveInteger(value: unknown) {
  const parsed = typeof value === 'number' ? value : Number(String(value ?? '').replaceAll(',', '').trim());
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
}

function resolveApplicationDatasets(applications: ApplicationSlice[], members: EntityDatasetMember[]): ApplicationDataset[] {
  return applications.map((application) => {
    const bySystem = members.filter((member) => sameName(member.systemName, application.label));
    const bySourceAndSchema = members.filter((member) => member.dataSourceId === application.dataSourceId
      && sameName(member.schemaName, application.schema));
    const candidates = bySystem.length ? bySystem : bySourceAndSchema;
    const ids = Array.from(new Set(candidates
      .map((member) => Number(member.datasetId))
      .filter((datasetId) => Number.isSafeInteger(datasetId) && datasetId > 0)));
    if (ids.length === 1) return { application, datasetId: ids[0] };
    if (!ids.length) {
      return {
        application,
        datasetId: null,
        resolutionError: `${application.label}: compiled application DataScope could not be resolved.`
      };
    }
    return {
      application,
      datasetId: null,
      resolutionError: `${application.label}: more than one compiled application DataScope was resolved.`
    };
  });
}

function sameName(left?: string | null, right?: string | null) {
  return String(left || '').trim().toLowerCase() === String(right || '').trim().toLowerCase();
}

function operationExplanation(mode: OperationMode) {
  if (mode === 'EXTRACT_ONLY') return 'all selected fields are copied as PASSTHROUGH; masking and generation rules are intentionally not executed.';
  if (mode === 'SUBSET_MASK') return 'approved MASK fields use their masking functions; fields without a mask action remain PASSTHROUGH.';
  if (mode === 'SYNTHETIC') return 'GENERATE fields use their configured generators; source values are not used for generated fields.';
  return 'each field follows its saved executionAction: MASK, GENERATE, or PASSTHROUGH. Missing or conflicting actions fail plan readiness.';
}

function sourceRouteContextKey(entityId: number | undefined, applications: ApplicationSlice[]) {
  return JSON.stringify({
    entityId: entityId ?? null,
    applications: applications.map((application) => ({
      id: application.id,
      label: application.label,
      dataSourceId: application.dataSourceId,
      schema: physicalIdentifierKey(application.schema),
      tables: application.tables.map(physicalIdentifierKey).sort()
    })).sort((left, right) => left.id.localeCompare(right.id))
  });
}

function columnMappingCoverageKey(applicationId: string, sourceTable: string) {
  return JSON.stringify([applicationId, physicalIdentifierKey(sourceTable)]);
}

function assessColumnMappingCoverage(
  route: ApplicationTarget,
  tableMapping: TargetTableMapping,
  sourceColumns: DataColumn[],
  targetColumns: DataColumn[],
  metadata: Pick<ColumnMappingCoverage, 'configured' | 'loading' | 'error' | 'retry'>
): ColumnMappingCoverage {
  const mappings = (route.targetColumnMappings || []).filter((mapping) => (
    samePhysicalIdentifier(mapping.sourceTable, tableMapping.sourceTable)
      && samePhysicalIdentifier(mapping.targetTable, tableMapping.targetTable)
  ));
  const resolvedMappings = mappings.map((mapping) => {
    const action = mapping.mappingAction === 'OMIT_DEFAULT'
      ? 'OMIT_DEFAULT'
      : mapping.mappingAction === 'MAP' || String(mapping.targetColumn || '').trim()
        ? 'MAP'
        : null;
    return {
      mapping,
      action,
      source: mapping.sourceColumn.trim() ? uniquePhysicalColumn(mapping.sourceColumn, sourceColumns) : undefined,
      target: action === 'MAP' && String(mapping.targetColumn || '').trim()
        ? uniquePhysicalColumn(String(mapping.targetColumn), targetColumns)
        : undefined
    };
  });
  const validMappings = resolvedMappings.filter((entry) => entry.source
    && (entry.action === 'MAP' ? entry.target : entry.action === 'OMIT_DEFAULT' && !String(entry.mapping.targetColumn || '').trim()));
  const sourceUseCounts = physicalIdentifierCounts(validMappings.map((entry) => entry.source!.column));
  const mappedMappings = validMappings.filter((entry) => entry.action === 'MAP' && entry.target);
  const targetUseCounts = physicalIdentifierCounts(mappedMappings.map((entry) => entry.target!.column));
  const duplicateSourceCount = duplicateIdentifierCount(sourceUseCounts);
  const duplicateTargetCount = duplicateIdentifierCount(targetUseCounts);
  const invalidMappingCount = resolvedMappings.length - validMappings.length;
  const uniquelyMappedSources = new Set(mappedMappings
    .filter((entry) => sourceUseCounts.get(physicalIdentifierKey(entry.source!.column)) === 1
      && targetUseCounts.get(physicalIdentifierKey(entry.target!.column)) === 1)
    .map((entry) => physicalIdentifierKey(entry.source!.column)));
  const uniquelyOmittedSources = new Set(validMappings
    .filter((entry) => entry.action === 'OMIT_DEFAULT'
      && sourceUseCounts.get(physicalIdentifierKey(entry.source!.column)) === 1)
    .map((entry) => physicalIdentifierKey(entry.source!.column)));
  const mappedCount = sourceColumns.filter((column) => uniquelyMappedSources.has(physicalIdentifierKey(column.column))).length;
  const omittedCount = sourceColumns.filter((column) => uniquelyOmittedSources.has(physicalIdentifierKey(column.column))).length;
  const mappedTargetKeys = new Set(mappedMappings.map((entry) => physicalIdentifierKey(entry.target!.column)));
  const requiredTargetGapCount = targetColumns.filter((column) => !mappedTargetKeys.has(physicalIdentifierKey(column.column))
    && column.nullable === false
    && !columnDefaultValue(column)
    && !column.autoIncrement
    && !column.generated).length;
  const sourceCount = sourceColumns.length;
  const targetCount = targetColumns.length;
  const incompleteCount = Math.max(0, sourceCount - mappedCount - omittedCount);
  const metadataError = metadata.error
    || (metadata.configured && !metadata.loading && sourceCount === 0 ? 'No source columns were returned.' : null)
    || (metadata.configured && !metadata.loading && targetCount === 0 ? 'No target columns were returned.' : null);
  const ready = metadata.configured
    && !metadata.loading
    && !metadataError
    && sourceCount > 0
    && targetCount > 0
    && mappings.length === sourceCount
    && mappedCount + omittedCount === sourceCount
    && incompleteCount === 0
    && duplicateSourceCount === 0
    && duplicateTargetCount === 0
    && invalidMappingCount === 0
    && requiredTargetGapCount === 0;
  return {
    ...metadata,
    error: metadataError,
    sourceCount,
    targetCount,
    mappedCount,
    omittedCount,
    incompleteCount,
    duplicateSourceCount,
    duplicateTargetCount,
    invalidMappingCount,
    requiredTargetGapCount,
    ready
  };
}

async function fetchOperationColumns(dataSourceId: number, schema: string, table: string) {
  const query = schema.trim() ? `?schema=${encodeURIComponent(schema.trim())}` : '';
  return apiFetch<DataColumn[]>(`/api/datasources/${dataSourceId}/tables/${encodeURIComponent(table.trim())}/columns${query}`);
}

function buildColumnMappingDraft(
  sourceColumns: DataColumn[],
  targetColumns: DataColumn[],
  savedMappings: TargetColumnMapping[]
) {
  const usedTargets = new Set<string>();
  const sourceNameCounts = identifierCounts(sourceColumns.map((column) => column.column));
  const targetNameCounts = identifierCounts(targetColumns.map((column) => column.column));
  return sourceColumns.map((sourceColumn) => {
    const exactSaved = savedMappings.filter((mapping) => samePhysicalIdentifier(mapping.sourceColumn, sourceColumn.column));
    const foldedSaved = savedMappings.filter((mapping) => sameIdentifier(mapping.sourceColumn, sourceColumn.column));
    const savedMapping = exactSaved.length === 1 ? exactSaved[0] : foldedSaved.length === 1 ? foldedSaved[0] : undefined;
    if (savedMapping?.mappingAction === 'OMIT_DEFAULT') {
      return { sourceColumn: sourceColumn.column, targetColumn: '', mappingAction: 'OMIT_DEFAULT' } satisfies ColumnMappingDraftRow;
    }
    const savedTarget = savedMapping?.targetColumn;
    const savedMatch = savedTarget
      ? uniquePhysicalColumn(savedTarget, targetColumns)
      : undefined;
    const sourceKey = normalizedIdentifier(sourceColumn.column);
    const automaticMatch = sourceNameCounts.get(sourceKey) === 1 && targetNameCounts.get(sourceKey) === 1
      ? targetColumns.find((targetColumn) => normalizedIdentifier(targetColumn.column) === sourceKey)
      : undefined;
    const targetColumn = savedMatch && !usedTargets.has(physicalIdentifierKey(savedMatch.column))
      ? savedMatch.column
      : automaticMatch && !usedTargets.has(physicalIdentifierKey(automaticMatch.column))
        ? automaticMatch.column
        : '';
    if (targetColumn) usedTargets.add(physicalIdentifierKey(targetColumn));
    return {
      sourceColumn: sourceColumn.column,
      targetColumn,
      mappingAction: targetColumn ? 'MAP' : null
    } satisfies ColumnMappingDraftRow;
  });
}

function targetColumnOptions(
  targetColumns: DataColumn[],
  draft: ColumnMappingDraftRow[],
  sourceColumn: string
) {
  const usedByOtherRows = new Set(draft
    .filter((row) => !samePhysicalIdentifier(row.sourceColumn, sourceColumn) && row.mappingAction === 'MAP' && row.targetColumn)
    .map((row) => physicalIdentifierKey(row.targetColumn)));
  return targetColumns
    .filter((column) => !usedByOtherRows.has(physicalIdentifierKey(column.column)))
    .map((column) => ({
      value: column.column,
      label: column.column,
      description: columnTypeLabel(column),
      keywords: columnTypeLabel(column)
    }));
}

function matchesColumnSearch(row: ColumnMappingDraftRow, search: string) {
  const clean = search.trim().toLowerCase();
  if (!clean) return true;
  const haystack = `${row.sourceColumn} ${row.targetColumn} ${row.mappingAction === 'OMIT_DEFAULT' ? 'target default omitted' : ''}`.toLowerCase();
  return haystack.includes(clean) || compactSearchValue(haystack).includes(compactSearchValue(clean));
}

function normalizedIdentifier(value: string | null | undefined) {
  return String(value || '').trim().toLowerCase();
}

function sameIdentifier(left: string | null | undefined, right: string | null | undefined) {
  return normalizedIdentifier(left) === normalizedIdentifier(right);
}

function physicalIdentifierKey(value: string | null | undefined) {
  return String(value || '').trim();
}

function samePhysicalIdentifier(left: string | null | undefined, right: string | null | undefined) {
  return physicalIdentifierKey(left) === physicalIdentifierKey(right);
}

function identifierCounts(values: string[]) {
  const counts = new Map<string, number>();
  values.forEach((value) => {
    const key = normalizedIdentifier(value);
    counts.set(key, (counts.get(key) || 0) + 1);
  });
  return counts;
}

function physicalIdentifierCounts(values: string[]) {
  const counts = new Map<string, number>();
  values.forEach((value) => {
    const key = physicalIdentifierKey(value);
    counts.set(key, (counts.get(key) || 0) + 1);
  });
  return counts;
}

function duplicateIdentifierCount(counts: Map<string, number>) {
  return Array.from(counts.values()).reduce((total, count) => total + Math.max(0, count - 1), 0);
}

function uniquePhysicalColumn(requested: string, columns: DataColumn[]) {
  const exact = columns.filter((column) => samePhysicalIdentifier(column.column, requested));
  if (exact.length === 1) return exact[0];
  const folded = columns.filter((column) => sameIdentifier(column.column, requested));
  return folded.length === 1 ? folded[0] : undefined;
}

function compactSearchValue(value: string | null | undefined) {
  return normalizedIdentifier(value).replace(/[^a-z0-9]/g, '');
}

function columnTypeLabel(column: DataColumn | undefined) {
  if (!column) return 'type unavailable';
  const size = column.size == null ? '' : `(${column.size}${column.scale == null ? '' : `,${column.scale}`})`;
  const nullable = column.nullable === true ? ' · nullable' : column.nullable === false ? ' · required' : '';
  const defaultValue = columnDefaultValue(column);
  const targetDefault = defaultValue ? ` · default ${defaultValue.slice(0, 80)}` : '';
  const generated = column.autoIncrement ? ' · identity' : column.generated ? ' · generated' : '';
  return `${column.type || 'type unavailable'}${size}${nullable}${targetDefault}${generated}`;
}

function columnDefaultValue(column: DataColumn | undefined) {
  if (!column) return '';
  const value = column.defaultValue;
  return value == null ? '' : String(value).trim();
}

function omittedSourceBehavior(sourceColumn: string, targetColumns: DataColumn[]) {
  const targetColumn = uniquePhysicalColumn(sourceColumn, targetColumns);
  if (!targetColumn) return 'Source projection is omitted. Target-only columns retain their database default or nullability behavior.';
  const defaultValue = columnDefaultValue(targetColumn);
  if (defaultValue) return `${targetColumn.column} is not projected and will use database default ${defaultValue.slice(0, 80)}.`;
  if (targetColumn.autoIncrement) return `${targetColumn.column} is not projected and will use its database identity value.`;
  if (targetColumn.generated) return `${targetColumn.column} is not projected and will use its generated expression.`;
  if (targetColumn.nullable === true) return `${targetColumn.column} is not projected and may receive NULL.`;
  if (targetColumn.nullable === false) return `${targetColumn.column} is required and has no visible default; map a source column to it.`;
  return `${targetColumn.column} is not projected; its database default/nullability contract will apply.`;
}

function queryError(error: unknown) {
  return error instanceof Error ? error.message : 'Unexpected metadata error.';
}

function targetTypeLabel(value: unknown) {
  const targetType = savedTargetType(value);
  return TARGET_TYPE_OPTIONS.find((option) => option.value === targetType)?.label || targetType;
}

function targetTypeIcon(value: unknown): ReactNode {
  const targetType = savedTargetType(value);
  if (targetType === 'CSV') return <IconFileTypeCsv size={17} />;
  if (targetType === 'XLSX') return <IconFileSpreadsheet size={17} />;
  if (targetType === 'JSON') return <IconJson size={17} />;
  if (targetType === 'SQL_SCRIPT') return <IconFileCode size={17} />;
  if (targetType === 'HTTP_API') return <IconSend size={17} />;
  return <IconDatabase size={17} />;
}

function fileOutputExplanation(targetType: TargetType, tableCount: number) {
  if (targetType === 'CSV') return `${tableCount} table${tableCount === 1 ? '' : 's'} written as governed CSV output; multiple files are bundled.`;
  if (targetType === 'XLSX') return `${tableCount} table${tableCount === 1 ? '' : 's'} written to separate workbook worksheet${tableCount === 1 ? '' : 's'}.`;
  if (targetType === 'JSON') return `${tableCount} table${tableCount === 1 ? '' : 's'} written as JSON with the selected streaming layout.`;
  return `${tableCount} table${tableCount === 1 ? '' : 's'} rendered as executable INSERT statements without connecting to a target database.`;
}

function outputFileNameError(value: unknown, targetType: TargetType) {
  if (!isFileTarget(targetType)) return null;
  const fileName = String(value || '').trim();
  if (!fileName) return 'Enter an artifact file name';
  if (fileName.length > 180) return 'Use at most 180 characters';
  if (fileName === '.' || fileName === '..' || fileName.includes('..')) return 'Path traversal is not allowed';
  if (/[\\/:*?"<>|\u0000-\u001f]/.test(fileName)) return 'Use a file name without folders or reserved characters';
  return null;
}

function httpEndpointError(value: unknown) {
  const endpoint = String(value || '').trim();
  if (!endpoint) return 'Enter an HTTP API endpoint';
  try {
    const parsed = new URL(endpoint);
    if (parsed.protocol !== 'https:') return 'Use an HTTPS URL';
    if (!parsed.hostname) return 'Enter a URL with a host';
    if (parsed.username || parsed.password) return 'Embedded credentials are not allowed; use the secret reference';
    if (parsed.search) return 'URL query strings are not allowed';
    if (parsed.hash) return 'URL fragments are not allowed';
    return null;
  } catch {
    return 'Enter a valid absolute HTTPS URL';
  }
}

function safeEndpointDisplay(value: unknown) {
  const endpoint = String(value || '').trim();
  if (!endpoint) return '';
  try {
    const parsed = new URL(endpoint);
    return `${parsed.origin}${parsed.pathname}`.slice(0, 180);
  } catch {
    return '';
  }
}

function secretReferenceError(value: unknown) {
  const secretRef = String(value || '').trim();
  if (!secretRef) return null;
  return /^[A-Z][A-Z0-9_]{2,100}$/.test(secretRef)
    ? null
    : 'Use 3-101 uppercase letters, digits, or underscores, starting with a letter';
}

function httpHeaderNameError(value: unknown) {
  const header = String(value || '').trim();
  if (!header) return null;
  if (sensitiveHeaderName(header)) return 'Authorization and credential headers are supplied through the secret reference';
  return /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/.test(header) ? null : 'Enter a valid non-sensitive HTTP header name';
}

function sensitiveHeaderName(value: unknown) {
  return /^(authorization|proxy-authorization|cookie|set-cookie|x-api-key|api-key)$/i.test(String(value || '').trim());
}

function routeLoader(route: ApplicationTarget, target: DataSource | undefined, loaders: NativeLoaderStatus[]) {
  if (route.loadAction === 'IN_PLACE') {
    const writableSource = String(target?.role || '').toUpperCase() === 'BOTH';
    return {
      ready: Boolean(target) && writableSource && route.loaderStrategy === 'JDBC',
      label: writableSource ? 'Portable JDBC in-place masking' : 'Source connection role must be BOTH'
    };
  }
  if (target && !['TARGET', 'BOTH'].includes(String(target.role || '').toUpperCase())) {
    return { ready: false, label: 'Connection is not target-capable' };
  }
  const engine = normalizeEngine(target?.kind);
  const native = loaders.find((loader) => [loader.engine, loader.database, loader.label, loader.strategy].some((value) => engineMatches(engine, normalizeEngine(value))));
  const nativeReady = Boolean(native && (native.ready ?? native.available ?? native.nativeAvailable ?? native.enabled));
  if (route.loaderStrategy === 'JDBC') return { ready: true, label: 'Portable JDBC selected' };
  if (route.loaderStrategy === 'NATIVE') return { ready: nativeReady, label: nativeReady ? `${native?.strategy || native?.label || 'Native loader'} ready` : `Native loader unavailable for ${target?.kind || 'target'}` };
  return { ready: Boolean(target), label: nativeReady ? `Automatic: ${native?.strategy || native?.label || 'native loader'}` : 'Automatic: portable JDBC fallback' };
}

function routeLoaderReady(route: ApplicationTarget, targets: DataSource[], loaders: NativeLoaderStatus[]) {
  return routeLoader(route, targets.find((target) => target.id === route.targetDataSourceId), loaders).ready;
}

function syntheticRelationshipMappingIssues(
  operationMode: OperationMode,
  applications: ApplicationSlice[],
  relationships: CrossDatabaseLink[],
  fieldRules: ArchitectureFieldRule[]
) {
  if (operationMode !== 'SYNTHETIC') return [];
  const scalarMappings = new Map(fieldRules
    .filter((rule) => !String(rule.fieldPath || '').trim())
    .map((rule) => [relationshipEndpointKey(rule.sliceId, rule.table, rule.column), rule]));
  const missing = new Map<string, { sliceId: string; table: string; column: string }>();
  relationships
    .filter((relationship) => {
      const preference = String(relationship.preference || '').trim().toUpperCase();
      const kind = String(relationship.kind || 'PARENT_CHILD').trim().toUpperCase();
      return relationship.enabled !== false
        && preference !== 'NONE'
        && (kind === 'PARENT_CHILD' || kind === 'SAME_AS');
    })
    .forEach((relationship) => {
      const endpoints = [
        { sliceId: relationship.parentSliceId, table: relationship.parentTable, column: relationship.parentColumn },
        { sliceId: relationship.childSliceId, table: relationship.childTable, column: relationship.childColumn }
      ];
      endpoints.forEach((endpoint) => {
        const key = relationshipEndpointKey(endpoint.sliceId, endpoint.table, endpoint.column);
        const rule = scalarMappings.get(key);
        const generator = String(rule?.generator || '').trim().toUpperCase();
        if (!rule
          || String(rule.executionAction || '').trim().toUpperCase() !== 'GENERATE'
          || !generator
          || SOURCE_DEPENDENT_SYNTHETIC_GENERATORS.has(generator)) {
          missing.set(key, endpoint);
        }
      });
    });
  if (!missing.size) return [];
  const labels = [...missing.values()].map((endpoint) => {
    const application = applications.find((candidate) => String(candidate.id).trim().toLowerCase() === String(endpoint.sliceId).trim().toLowerCase());
    return `${application?.label || endpoint.sliceId} / ${endpoint.table}.${endpoint.column}`;
  });
  const visible = labels.slice(0, 8).join(', ');
  const remainder = labels.length > 8 ? ` and ${labels.length - 8} more` : '';
  return [`Synthetic generation is missing complete linked scalar generation mappings for ${visible}${remainder}. Open Field intelligence in Edit mode and apply a Generate default before building the plan.`];
}

function relationshipEndpointKey(sliceId: string, table: string, column: string) {
  return `${String(sliceId || '').trim().toLowerCase()}\u001f${String(table || '').trim().toLowerCase()}\u001f${String(column || '').trim().toLowerCase()}`;
}

function routeTargetReady(
  operationMode: OperationMode,
  application: ApplicationSlice,
  route: ApplicationTarget,
  targets: DataSource[],
  loaders: NativeLoaderStatus[],
  coverageByTable: ReadonlyMap<string, ColumnMappingCoverage>,
  fieldRules: ArchitectureFieldRule[]
) {
  return routeReadinessIssues(operationMode, application, route, targets, loaders, coverageByTable, fieldRules).length === 0;
}

function supportsNonDatabaseOutput(operationMode: OperationMode, targetType: TargetType) {
  return operationMode === 'SYNTHETIC' || (operationMode === 'SUBSET_MASK' && isFileTarget(targetType));
}

function routeReadinessIssues(
  operationMode: OperationMode,
  application: ApplicationSlice,
  route: ApplicationTarget,
  targets: DataSource[],
  loaders: NativeLoaderStatus[],
  coverageByTable: ReadonlyMap<string, ColumnMappingCoverage>,
  fieldRules: ArchitectureFieldRule[]
) {
  const issues: string[] = [];
  const targetType = savedTargetType(route.targetType);
  if (targetType !== 'DATABASE') {
    if (!supportsNonDatabaseOutput(operationMode, targetType)) {
      issues.push(targetType === 'HTTP_API'
        ? `${route.systemName}: ${targetTypeLabel(targetType)} output currently supports Synthetic generation; choose Synthetic generation or use a Database target`
        : `${route.systemName}: ${targetTypeLabel(targetType)} output supports Synthetic generation or Subset and mask; choose one of these operations or use a Database target`);
    }
    outputConfigurationIssues(route.systemName, targetType, route.outputConfiguration, application.tables.length).forEach((issue) => issues.push(issue));
    return issues;
  }
  const inPlace = route.loadAction === 'IN_PLACE';
  const selectedTarget = targets.find((target) => target.id === route.targetDataSourceId);
  if (!route.targetDataSourceId) issues.push(`${route.systemName}: choose a target database`);
  if (!route.targetSchema.trim()) issues.push(`${route.systemName}: choose a target schema`);
  if (inPlace) {
    if (operationMode !== 'SUBSET_MASK') issues.push(`${route.systemName}: in-place masking is available only for Subset and mask`);
    if (route.targetDataSourceId !== application.dataSourceId) issues.push(`${route.systemName}: in-place target database must be the application source database`);
    if (!samePhysicalIdentifier(route.targetSchema, application.schema)) issues.push(`${route.systemName}: in-place target schema must be the application source schema`);
    if (String(selectedTarget?.role || '').toUpperCase() !== 'BOTH') issues.push(`${route.systemName}: change the source connection role to BOTH before using it for in-place masking`);
    if (route.targetPrep !== 'NONE') issues.push(`${route.systemName}: in-place masking requires no target preparation`);
    if (route.loaderStrategy !== 'JDBC') issues.push(`${route.systemName}: in-place masking requires the portable JDBC loader`);
    const generatedFields = fieldRules.filter((rule) => rule.sliceId === application.id && rule.executionAction === 'GENERATE');
    if (generatedFields.length) {
      issues.push(`${route.systemName}: in-place masking cannot generate ${generatedFields.length} configured field${generatedFields.length === 1 ? '' : 's'}; change each GENERATE action to MASK or PASSTHROUGH, or choose a separate target`);
    }
    if (route.targetTableMappings.length !== application.tables.length
      || route.targetTableMappings.some((mapping) => !samePhysicalIdentifier(mapping.sourceTable, mapping.targetTable))
      || application.tables.some((table) => route.targetTableMappings.filter((mapping) => samePhysicalIdentifier(mapping.sourceTable, table)).length !== 1)) {
      issues.push(`${route.systemName}: in-place masking requires every source table to remain mapped to itself`);
    }
    if (!route.confirmInPlaceSubsetDelete) issues.push(`${route.systemName}: confirm that subset rows outside the selected scope may be permanently deleted in place`);
  } else if (route.targetDataSourceId && !['TARGET', 'BOTH'].includes(String(selectedTarget?.role || '').toUpperCase())) {
    issues.push(`${route.systemName}: choose a target-capable database connection (TARGET or BOTH)`);
  }
  if (route.targetTableMappings.some((mapping) => !mapping.targetTable.trim())) issues.push(`${route.systemName}: complete every physical table mapping`);
  if (!inPlace) route.targetTableMappings.filter((mapping) => mapping.targetTable.trim()).forEach((mapping) => {
    const coverage = coverageByTable.get(columnMappingCoverageKey(application.id, mapping.sourceTable));
    if (!coverage?.configured) return;
    if (coverage.loading) {
      issues.push(`${route.systemName} / ${mapping.sourceTable}: checking live source and target columns`);
      return;
    }
    if (coverage.error) {
      issues.push(`${route.systemName} / ${mapping.sourceTable}: ${coverage.error}`);
      return;
    }
    const invalid = coverage.duplicateSourceCount + coverage.duplicateTargetCount + coverage.invalidMappingCount + coverage.requiredTargetGapCount;
    if (invalid) {
      issues.push(`${route.systemName} / ${mapping.sourceTable}: resolve ${invalid} duplicate/stale mapping or required target column without a default`);
      return;
    }
    if (!coverage.ready) {
      issues.push(`${route.systemName} / ${mapping.sourceTable}: choose Map or Omit / use target default for every source column (${coverage.mappedCount + coverage.omittedCount}/${coverage.sourceCount} decided)`);
    }
  });
  if (route.targetDataSourceId && !routeLoaderReady(route, targets, loaders)) issues.push(`${route.systemName}: selected loader is not ready`);
  return issues;
}

function outputConfigurationIssues(systemName: string, targetType: TargetType, configuration: OutputConfiguration = {}, tableCount = 0) {
  const issues: string[] = [];
  if (isFileTarget(targetType)) {
    const fileError = outputFileNameError(configuration.fileName, targetType);
    if (fileError) issues.push(`${systemName}: ${fileError.toLowerCase()}`);
  }
  if (targetType === 'CSV') {
    if (String(configuration.delimiter ?? ',').length !== 1) issues.push(`${systemName}: CSV delimiter must be one character`);
    if (String(configuration.quoteCharacter ?? '"').length !== 1) issues.push(`${systemName}: CSV quote character must be one character`);
  }
  if (targetType === 'SQL_SCRIPT') {
    const size = positiveInteger(configuration.insertBatchSize);
    if (!size || size > 1000) issues.push(`${systemName}: SQL rows per commit must be between 1 and 1,000`);
  }
  if (targetType === 'HTTP_API') {
    const endpointError = httpEndpointError(configuration.endpointUrl);
    const secretError = secretReferenceError(configuration.secretRef);
    const idempotencyError = httpHeaderNameError(configuration.idempotencyHeader);
    if (endpointError) issues.push(`${systemName}: ${endpointError.toLowerCase()}`);
    if (secretError) issues.push(`${systemName}: ${secretError}`);
    if (idempotencyError) issues.push(`${systemName}: ${idempotencyError}`);
    if (configuration.contentType === 'text/csv' && tableCount !== 1) {
      issues.push(`${systemName}: HTTP CSV delivery requires exactly one application table; choose JSON for a multi-table application`);
    }
    if (configuration.deliveryMode === 'BATCHED' && configuration.contentType !== 'application/json') {
      issues.push(`${systemName}: batched HTTP delivery requires JSON payloads`);
    }
    const batchSize = positiveInteger(configuration.batchSize);
    if (configuration.deliveryMode !== 'SINGLE_REQUEST' && (!batchSize || batchSize > 10_000)) {
      issues.push(`${systemName}: HTTP rows per request must be between 1 and 10,000`);
    }
    const timeout = positiveInteger(configuration.timeoutSeconds);
    if (!timeout || timeout > 60) issues.push(`${systemName}: HTTP timeout must be between 1 and 60 seconds`);
  }
  return issues;
}

function ReceiverReadiness({
  operationMode,
  application,
  route,
  target,
  loaders
}: {
  operationMode: OperationMode;
  application: ApplicationSlice;
  route: ApplicationTarget;
  target?: DataSource;
  loaders: NativeLoaderStatus[];
}) {
  const targetType = savedTargetType(route.targetType);
  if (targetType === 'DATABASE') {
    const readiness = routeLoader(route, target, loaders);
    return <Group gap="xs"><Badge size="xs" color={readiness.ready ? 'green' : 'red'} variant="light">{readiness.ready ? 'LOADER READY' : 'NOT READY'}</Badge><Text size="xs" c="dimmed">{readiness.label}</Text></Group>;
  }
  const issues = [
    ...(supportsNonDatabaseOutput(operationMode, targetType) ? [] : [targetType === 'HTTP_API'
      ? `${targetTypeLabel(targetType)} currently requires Synthetic generation`
      : `${targetTypeLabel(targetType)} requires Synthetic generation or Subset and mask`]),
    ...outputConfigurationIssues(route.systemName, targetType, route.outputConfiguration, application.tables.length)
  ];
  return (
    <Group gap="xs">
      <Badge size="xs" color={issues.length ? 'red' : 'green'} variant="light">{issues.length ? 'NOT READY' : 'RECEIVER READY'}</Badge>
      <Text size="xs" c="dimmed">{issues[0] || targetTypeLabel(targetType)}</Text>
    </Group>
  );
}

function normalizeEngine(value?: string | null) {
  return String(value || '').toUpperCase().replace(/[^A-Z0-9]/g, '').replace('POSTGRESQL', 'POSTGRES').replace('MSSQL', 'SQLSERVER');
}

function engineMatches(targetEngine: string, loaderEngine: string) {
  return Boolean(targetEngine && loaderEngine && (targetEngine === loaderEngine || loaderEngine.startsWith(targetEngine) || targetEngine.startsWith(loaderEngine)));
}

function loaderText(value: unknown) {
  if (!value) return 'Automatic';
  if (typeof value === 'string') return value;
  if (typeof value === 'object') {
    const row = value as Record<string, unknown>;
    return String(row.strategy || row.label || row.engine || 'Automatic');
  }
  return String(value);
}

function executionActionSummary(slice: Record<string, unknown>, mode: OperationMode) {
  const raw = slice.executionActions || slice.fieldExecutionActions || slice.resolvedExecutionActions;
  if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    const counts = Object.entries(raw as Record<string, unknown>).map(([action, count]) => `${action} ${Number(count || 0).toLocaleString()}`);
    if (counts.length) return counts.join(' · ');
  }
  if (mode === 'EXTRACT_ONLY') return 'PASSTHROUGH';
  if (mode === 'SUBSET_MASK') return 'MASK + PASSTHROUGH';
  if (mode === 'SYNTHETIC') return 'GENERATE';
  return 'MASK + GENERATE + PASSTHROUGH (validated per field)';
}

function parsedTableRunStates(run: ApplicationRun): TableRunState[] {
  if (Array.isArray(run.tableStates)) return run.tableStates.filter((row) => Boolean(row && typeof row === 'object'));
  if (!run.tableStatesJson) return [];
  try {
    const rows = JSON.parse(run.tableStatesJson) as unknown;
    return Array.isArray(rows) ? rows.filter((row): row is TableRunState => Boolean(row && typeof row === 'object')) : [];
  } catch {
    return [];
  }
}

function tableRunStates(run: ApplicationRun): TableRunState[] {
  return parsedTableRunStates(run).filter((row) => row.table !== '__meta__');
}

function runLogKey(planId: number, focus?: ExecutionRunLogFocus | null) {
  return `${planId}:${focus?.applicationSlice || ''}:${focus?.table || ''}`;
}

function applicationRunCardKey(run: ApplicationRun, index: number) {
  const runIdentity = String(run.runKey || run.runId || run.jobId || '').trim();
  const applicationSlice = String(run.applicationSlice || '').trim();
  if (applicationSlice) return JSON.stringify(['application-run', applicationSlice]);

  const applicationLabel = String(run.applicationSliceLabel || run.name || '').trim();
  if (applicationLabel) {
    return JSON.stringify([
      'application-run',
      applicationLabel,
      runIdentity,
      applicationRunTargetType(run),
      String(run.targetDataSourceName || '').trim(),
      String(run.targetSchema || '').trim()
    ]);
  }

  return JSON.stringify(['application-run', runIdentity || 'unidentified', index]);
}

function applicationResumable(run: ApplicationRun) {
  const metrics = runExecutionMetrics(run);
  return Boolean(metrics.resumable) && Number(metrics.chunksCommitted || 0) > 0;
}

function tableRows(table: TableRunState) {
  const done = Number(table.rowsDone ?? table.rowsProcessed ?? 0);
  const total = Number(table.rowsTotal ?? table.plannedRows ?? 0);
  if (total > 0) return `${done.toLocaleString()} / ${total.toLocaleString()} rows`;
  return done > 0 ? `${done.toLocaleString()} rows` : (table.error || table.message || '');
}

function runExecutionMetrics(run: ApplicationRun): Record<string, unknown> {
  if (run.executionMetrics && typeof run.executionMetrics === 'object' && !Array.isArray(run.executionMetrics)) return run.executionMetrics;
  return parseJson(run.executionMetricsJson);
}

function targetVdbPayload(applications: ApplicationSlice[], targetVdbs: Record<number, string>) {
  const entries: Array<[string, number]> = [];
  applications.forEach((application) => {
    const value = Number(targetVdbs[application.dataSourceId]);
    if (Number.isFinite(value) && value > 0) entries.push([String(application.dataSourceId), value]);
  });
  return Object.fromEntries(entries);
}

function showError(title: string) {
  return (error: unknown) => notifications.show({ color: 'red', title, message: error instanceof Error ? error.message : 'Unexpected server error' });
}
