export type JsonMap = Record<string, unknown>;

export type RequirementSourceType = 'MANUAL' | 'API';

export type RequirementAiMode = 'DETERMINISTIC' | 'LOCAL_PRIVATE' | 'HOSTED_TEST';

export type RequirementAiOption = {
  id: string;
  label: string;
  model?: string | null;
  mode: RequirementAiMode;
  available: boolean;
  requiresEgressConsent: boolean;
  description?: string | null;
};

export const DETERMINISTIC_REQUIREMENT_AI_OPTION: RequirementAiOption = {
  id: 'DETERMINISTIC',
  label: 'Deterministic compiler',
  model: null,
  mode: 'DETERMINISTIC',
  available: true,
  requiresEgressConsent: false,
  description: 'Default governed analysis. Requirement text stays inside TDM Nexus and no model is called.'
};

export type RequirementAnalysisRequest = {
  aiProvider: string;
  aiModel?: string;
  hostedEgressApproved: boolean;
  expectedRevisionNo?: number;
  expectedSourceContentHash?: string;
};

export type RequirementSource = {
  type: RequirementSourceType;
  provider?: string | null;
  project?: string | null;
  query?: string | null;
  externalId?: string | null;
  externalUrl?: string | null;
  sourceRevision?: string | null;
  contentHash?: string | null;
  verificationStatus?: 'API_UNVERIFIED' | 'MANUAL_ATTESTED' | string | null;
  connectorId?: string | number | null;
  connectorName?: string | null;
  verifiedAt?: string | null;
};

export type RequirementConnectorProvider =
  | 'JIRA_CLOUD'
  | 'AZURE_DEVOPS'
  | 'SERVICENOW'
  | 'GENERIC_REST'
  | 'NORMALIZED_IMPORT'
  | 'MANUAL';

export type RequirementConnectorCapability = {
  provider: RequirementConnectorProvider;
  label: string;
  description: string;
  remote: boolean;
  configured: boolean;
  supportsExternalId: boolean;
  supportsQuery: boolean;
  requiresProject: boolean;
  supportsItemType: boolean;
  authModes: string[];
  selectorFields: string[];
  credentialAliases: string[];
  maxPreviewItems: number;
  manualCreatePath?: string | null;
};

export type RequirementConnectorCatalog = {
  providers: RequirementConnectorCapability[];
};

export type RequirementConnectorSummary = {
  id: string | number;
  provider: RequirementConnectorProvider;
  name: string;
  enabled: boolean;
  version: number;
  allowedProjects: string[];
  allowedItemTypes: string[];
  fieldMap: Record<string, string>;
  authMode: string;
  credentialConfigured: boolean;
  credentialAlias?: string | null;
  endpointHost?: string | null;
  visibility?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
};

export type RequirementConnectorConfiguration = {
  expectedVersion?: number;
  provider: RequirementConnectorProvider;
  name: string;
  baseUrl: string;
  allowedProjects: string[];
  allowedItemTypes: string[];
  fieldMap: Record<string, string>;
  authMode: string;
  authUsername?: string;
  credentialAlias?: string;
};

export type RequirementConnectorValidation = {
  valid: boolean;
  provider: string;
  normalizedEndpointHost?: string | null;
  credentialConfigured: boolean;
  errors: string[];
  warnings: string[];
  capabilities?: RequirementConnectorCapability | null;
};

export type RequirementConnectorSelector = {
  project?: string;
  externalId?: string;
  query?: string;
  itemType?: string;
  maxItems?: number;
};

export type RequirementConnectorProvenance = {
  connectorId?: number | null;
  connectorVersion?: number | null;
  provider?: string | null;
  project?: string | null;
  externalId?: string | null;
  sourceRevision?: string | null;
  remoteItemHash?: string | null;
  retrievedAt?: string | null;
  normalizationSchema?: string | null;
  verificationStatus?: string | null;
};

export type RequirementConnectorPreviewItem = {
  provider: string;
  project?: string | null;
  externalId: string;
  itemType?: string | null;
  title: string;
  content: string;
  sourceRevision: string;
  contentHash: string;
  updatedAt?: string | null;
  status?: string | null;
  acceptanceCriteria: string[];
  provenance?: RequirementConnectorProvenance | null;
};

export type RequirementConnectorVerification = {
  status: string;
  endpointPolicy?: string | null;
  revisionProof?: string | null;
  normalizationSchema?: string | null;
  warnings: string[];
};

export type RequirementConnectorPreview = {
  previewToken: string;
  expiresAt: string;
  connector?: RequirementConnectorSummary | null;
  items: RequirementConnectorPreviewItem[];
  pagesFetched: number;
  truncated: boolean;
  verification: RequirementConnectorVerification;
};

export type RequirementConnectorImportSelection = {
  externalId: string;
  sourceRevision: string;
  contentHash: string;
};

export type RequirementConnectorImportRequest = {
  previewToken: string;
  selections: RequirementConnectorImportSelection[];
};

export type RequirementNormalizedImportItem = {
  project?: string;
  externalId: string;
  itemType?: string;
  title: string;
  description?: string;
  acceptanceCriteria?: string[];
  sourceRevision: string;
  status?: string;
  updatedAt?: string;
};

export type RequirementStory = {
  id: string;
  title: string;
  narrative: string;
  acceptanceCriteria: string[];
  sourceRefs: string[];
};

export type RequirementTestCase = {
  id: string;
  storyId: string;
  title: string;
  caseType: string;
  given: string[];
  when: string[];
  then: string[];
  preconditions: string[];
  observableOutcomes: string[];
  tags: string[];
  priority: string;
};

export type RequirementCriteriaOverlay = {
  criteria: Array<{
    field: string;
    operator: string;
    value?: unknown;
    values?: string[];
    negative?: boolean;
  }>;
  baseCriteriaPreserved: boolean;
};

export type RequirementDelivery = {
  targetType: string;
  destination?: string | null;
  fileName?: string | null;
  mediaType?: string | null;
  serialization?: ManifestSerialization | null;
  supported: boolean;
  blockers: string[];
};

export type RequirementDataNeeds = {
  valid: string[];
  invalid: string[];
  boundary: string[];
  distribution: string[];
  uniqueness: string[];
  temporal: string[];
  state: string[];
};

export type TestCaseDataRequirement = {
  id: string;
  testCaseId: string;
  mode: string;
  businessEntityHints: string[];
  rootRecordCount: number;
  estimatedRelatedRows?: number | null;
  dataNeeds?: RequirementDataNeeds | null;
  criteriaOverlay: RequirementCriteriaOverlay;
  privacyMode: string;
  delivery: RequirementDelivery;
  validations: string[];
  assumptions: string[];
};

export type RequirementEntityMatch = {
  dataRequirementId: string;
  entityId?: number | null;
  entityName?: string | null;
  architectureVersion?: string | number | null;
  architectureFingerprint?: string | null;
  confidence?: number | null;
  evidence?: string[];
  status?: string | null;
};

export type RequirementQuestion = {
  id: string;
  text: string;
  required: boolean;
  category?: string | null;
  options?: string[];
  answer?: string | null;
  status?: string | null;
};

export type RequirementFinding = {
  id: string;
  severity: string;
  code: string;
  message: string;
  remediation: string;
  stage: string;
};

export type ManifestDestination = {
  type: string;
  locator?: string | null;
  environment?: string | null;
  database?: string | null;
  schema?: string | null;
  tableMapping?: Record<string, string>;
  artifactName?: string | null;
  endpoint?: string | null;
  method?: string | null;
  instructions?: string | null;
};

export type ManifestFormat = {
  type: string;
  mediaType?: string | null;
  fileExtension?: string | null;
  schemaContract?: unknown;
};

export type ManifestSerialization = {
  encoding?: string | null;
  jsonLayout?: string | null;
  delimiter?: string | null;
  includeHeader?: boolean | null;
  prettyPrint?: boolean | null;
  compression?: string | null;
};

export type ManifestDeliverable = {
  testCaseId: string;
  name: string;
  type: string;
  format: string;
  destination: string;
  status: string;
};

export type RequirementManifest = {
  summary: string;
  deliverables: ManifestDeliverable[];
  destination: ManifestDestination;
  format: ManifestFormat;
  serialization: ManifestSerialization;
  recordCounts: { rootRecords?: number | null; totalEstimated?: number | null; semantics?: string | null };
  privacy: { mode?: string | null; policyHint?: string | null; realPiiAllowed?: boolean; controls?: string[] };
  retention: { days?: number | null; expiresAfterDelivery?: string | null };
  approvals: { required?: boolean; status?: string | null; reason?: string | null };
  assumptions: string[];
  blockers: string[];
};

export type RequirementAgentTrace = {
  stage: string;
  role: string;
  status: string;
  modelAssisted?: boolean;
  providerId?: string | null;
  modelName?: string | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  summary?: string | null;
  findingCodes?: string[];
};

export type RequirementRevision = {
  id?: string | number | null;
  revision?: number | null;
  revisionNo?: number | null;
  status?: string | null;
  sourceRevision?: string | null;
  sourceHash?: string | null;
  materialReason?: string | null;
  providerId?: string | null;
  modelName?: string | null;
  modelAssisted?: boolean;
  aiMode?: RequirementAiMode | string | null;
  hostedEgressApproved?: boolean | null;
  redactionStatus?: string | null;
  contentClassification?: string | null;
  fingerprint: string;
  content?: string | null;
  stories: RequirementStory[];
  testCases: RequirementTestCase[];
  dataRequirements: TestCaseDataRequirement[];
  entityMatches: RequirementEntityMatch[];
  questions: RequirementQuestion[];
  findings: RequirementFinding[];
  manifest: RequirementManifest;
  agentTrace: RequirementAgentTrace[];
  createdAt: string;
  createdBy?: string | null;
  schemaVersion?: string | null;
  compilerVersion?: string | null;
  analyzedAt?: string | null;
};

export type RequirementRevisionSummary = {
  revisionNo: number;
  status: string;
  fingerprint: string;
  createdBy?: string | null;
  createdAt: string;
  materialReason?: string | null;
};

export type RequirementEvent = {
  id?: string | number | null;
  revisionNo?: number | null;
  type: string;
  actor?: string | null;
  message?: string | null;
  detail?: JsonMap;
  createdAt: string;
};

export type RequirementSummary = {
  id: number;
  status: string;
  title: string;
  source: RequirementSource;
  activeRevisionNo?: number;
  createdBy?: string | null;
  approvedBy?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  storyCount?: number;
  testCaseCount?: number;
  blockerCount?: number;
};

export type RequirementDetail = RequirementSummary & {
  content?: string | null;
  activeRevision: RequirementRevision | null;
  revisionHistory: RequirementRevisionSummary[];
  events: RequirementEvent[];
  activeRevisionNo: number;
  approvedAt?: string | null;
  rejectedBy?: string | null;
  rejectedAt?: string | null;
  rejectionReason?: string | null;
  canApprove: boolean;
  canReject?: boolean;
  canAnalyze: boolean;
  canClarify: boolean;
};

export type RequirementCreateRequest = {
  source: RequirementSource;
  title: string;
  content: string;
};

export type RequirementClarificationRequest = {
  expectedRevisionNo: number;
  answers: Array<{ questionId: string; answer: string }>;
  content?: string;
  sourceRevision?: string;
  aiProvider?: string;
  aiModel?: string;
  hostedEgressApproved?: boolean;
};

export type RequirementFeedbackRequest = {
  rating?: number;
  comment: string;
  labels?: string[];
};

export type RequirementFulfillmentOutputFormat = 'XLSX' | 'CSV' | 'JSON' | 'SQL_SCRIPT';

export type RequirementFulfillmentArtifact = {
  artifactId?: string | number | null;
  id?: string | number | null;
  targetType?: string | null;
  fileName?: string | null;
  contentType?: string | null;
  rowCount?: number | null;
  sizeBytes?: number | null;
  sha256?: string | null;
  status?: string | null;
  deliveryStatus?: string | null;
  createdAt?: string | null;
  expiresAt?: string | null;
  downloadUrl?: string | null;
};

export type RequirementFulfillment = {
  id: string | number;
  requirementId: number;
  status: string;
  planId?: number | null;
  entityId?: number | null;
  entityName?: string | null;
  architectureVersion?: string | number | null;
  architectureFingerprint?: string | null;
  revisionNo: number;
  revisionFingerprint: string;
  dataRequirementId: string;
  operationType: 'SUBSET_MASK' | string;
  rootRecordCount?: number | null;
  criteriaOverlay?: RequirementCriteriaOverlay | JsonMap | null;
  compiledFilter?: string | null;
  outputFormat: RequirementFulfillmentOutputFormat | string;
  outputContract?: JsonMap | null;
  contractFingerprint?: string | null;
  execution?: JsonMap | null;
  artifacts?: RequirementFulfillmentArtifact[];
  attemptNo: number;
  parentFulfillmentId: number | null;
  createdBy?: string | null;
  createdAt?: string | null;
  launchedAt?: string | null;
  completedAt?: string | null;
  error?: string | null;
};

export type RequirementFulfillmentCreateRequest = {
  expectedRevisionNo: number;
  dataRequirementId: string;
};
