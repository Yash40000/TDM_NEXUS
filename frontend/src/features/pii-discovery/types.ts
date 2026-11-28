export type DiscoveryFinding = {
  id: number;
  dataSourceId: number;
  schemaName?: string | null;
  tableName: string;
  columnName: string;
  dataType?: string | null;
  piiType: string;
  confidence: number;
  suggestedFunction?: string | null;
  suggestedParam1?: string | null;
  suggestedParam2?: string | null;
  status: string;
  /** Never returned by the list APIs; read through the audited reveal endpoint. */
  sampleValue?: string | null;
  /** True when a redacted sample was stored and can be revealed (needs discovery.manage). */
  sampleAvailable?: boolean;
  /** TABLE, VIEW, MATERIALIZED_VIEW or SYNONYM. Only TABLE findings become masking rules. */
  objectType?: string | null;
  /** Why the scanner flagged the column. */
  evidence?: string | null;
  reviewNote?: string | null;
  reviewedBy?: string | null;
  reviewedAt?: string | null;
  contentFormat?: string | null;
  logicalPaths?: string | null;
  structuredReview?: string | null;
  pathReviewRequired?: boolean;
  discoveredAt?: string | null;
  /** SCAN: found by the scanner. MANUAL: a reviewer marked the column; "Not PII" removes the mark. */
  origin?: 'SCAN' | 'MANUAL' | string | null;
};

export type DiscoveryTableProgress = {
  tableName: string;
  status: string;
  percent: number;
  scannedColumns: number;
  totalColumns: number;
  findings: number;
  currentColumn?: string | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  skippedColumns?: number;
};

export type DiscoverySkippedColumn = {
  tableName: string;
  columnName: string;
  reason?: string | null;
};

export type DiscoveryJob = {
  jobId: string;
  dataSourceId: number;
  requestedSchemaName?: string | null;
  schemaName?: string | null;
  selectedTypes?: string[];
  selectedTables?: string[];
  ownerUsername?: string | null;
  status: string;
  startedAt?: string | null;
  finishedAt?: string | null;
  totalTables: number;
  completedTables: number;
  currentTable?: string | null;
  currentColumn?: string | null;
  findings: number;
  percent: number;
  message?: string | null;
  error?: string | null;
  tables?: DiscoveryTableProgress[];
  includeViews?: boolean;
  /** Columns that could not be sampled and were checked by name only. */
  skippedColumnCount?: number;
  skippedColumns?: DiscoverySkippedColumn[];
};

export type DiscoveryColumnReviewRow = {
  classificationId?: number | null;
  tableName: string;
  columnName: string;
  dataType?: string | null;
  nullable?: boolean;
  piiType?: string | null;
  confidence?: number | null;
  suggestedFunction?: string | null;
  suggestedParam1?: string | null;
  suggestedParam2?: string | null;
  status?: string | null;
  /** Not returned by the column review API; read through the audited reveal endpoint. */
  sampleValue?: string | null;
  sampleAvailable?: boolean;
  objectType?: string | null;
  evidence?: string | null;
  contentFormat?: string | null;
  logicalPaths?: string | null;
  structuredReview?: string | null;
  pathReviewRequired?: boolean;
  origin?: 'SCAN' | 'MANUAL' | string | null;
};

export type DiscoveryGraph = {
  coverageKind?: 'policy' | 'discovery';
  schema?: string | null;
  traversalMode?: string | null;
  nodes?: DiscoveryGraphNode[];
  edges?: DiscoveryGraphEdge[];
  cycles?: Array<Record<string, unknown>>;
  cycleEdgeIds?: string[];
};

export type DiscoveryGraphNode = {
  id: string;
  label?: string;
  piiCount?: number;
  piiColumns?: Array<{
    column?: string;
    piiType?: string;
    function?: string;
    param1?: string | null;
    param2?: string | null;
    status?: string;
    confidence?: number;
  }>;
};

export type DiscoveryGraphEdge = {
  id?: string;
  from?: string;
  to?: string;
  pkColumn?: string;
  fkColumn?: string;
  label?: string;
};

export type PiiPattern = {
  id: number;
  piiType: string;
  kind: 'NAME' | 'VALUE' | string;
  regex: string;
  suggestedFunction?: string | null;
  description?: string | null;
  visibility?: string | null;
  ownerUsername?: string | null;
  ownerGroupId?: number | null;
};

export type PiiGroup = {
  id: number;
  name: string;
};

export type PatternDraft = {
  piiType: string;
  kind: 'NAME' | 'VALUE';
  regex: string;
  suggestedFunction: string;
  description: string;
  visibility: 'PRIVATE' | 'GROUP' | 'GLOBAL';
  ownerGroupId: string;
};

export type ManualDraft = {
  piiType: string;
  suggestedFunction: string;
  suggestedParam1: string;
  suggestedParam2: string;
};
