import type { DiscoveryGraph } from '@/features/pii-discovery/types';

export type ApplicationSlice = {
  id: string;
  label: string;
  dataSourceId: number;
  dataSourceName: string;
  schema: string;
  tables: string[];
};

export type IdentityAnchor = {
  sliceId: string;
  table: string;
  column: string;
};

export type CrossDatabaseLinkKind = 'PARENT_CHILD' | 'SAME_AS' | 'REFERENCE';

export type RelationshipSource = 'DB_CATALOG' | 'TOOL_DEFINED' | 'ENTITY_ARCHITECTURE' | 'ENTITY_CROSSWALK';
export type RelationshipPreference = 'DB' | 'TOOL' | 'NONE' | 'AUTO';

export type CrossDatabaseLink = {
  id: string;
  parentSliceId: string;
  parentTable: string;
  parentColumn: string;
  childSliceId: string;
  childTable: string;
  childColumn: string;
  kind: CrossDatabaseLinkKind;
  source?: RelationshipSource;
  preference?: RelationshipPreference;
  q1?: boolean;
  q2?: boolean;
  enabled?: boolean;
};

export type ArchitectureModelStatus = 'DRAFT' | 'EDITING' | 'PUBLISHED' | 'CREATED' | 'ACTIVE';
export type TraversalStrategy = 'INHERIT' | 'INDEPENDENT';
export type FieldExecutionAction = 'MASK' | 'GENERATE' | 'PASSTHROUGH' | 'LOOKUP' | 'SUPPRESS';
export type ArchitecturePlanMode = 'MASK' | 'GENERATE' | 'PASSTHROUGH' | 'MIXED';

export type SelectionOperator =
  | 'EQ'
  | 'NE'
  | 'GT'
  | 'GTE'
  | 'LT'
  | 'LTE'
  | 'LIKE'
  | 'NOT_LIKE'
  | 'IN'
  | 'NOT_IN'
  | 'BETWEEN'
  | 'IS_NULL'
  | 'IS_NOT_NULL';

export type ColumnSelectionCriterion = {
  id: string;
  column: string;
  operator: SelectionOperator;
  value?: string;
  secondValue?: string;
};

export type EntityTablePlan = {
  sliceId: string;
  table: string;
  subsetWhereClause: string;
  criteria: ColumnSelectionCriterion[];
  traverseParents: boolean;
  traverseChildren: boolean;
  strategy?: TraversalStrategy;
  validatedAt?: string | null;
};

export type ArchitectureFieldRule = {
  id: string;
  sliceId: string;
  table: string;
  column: string;
  fieldPath?: string | null;
  dataType?: string | null;
  executionAction?: FieldExecutionAction;
  classificationId?: number | null;
  piiType?: string | null;
  piiStatus?: string | null;
  maskFunction?: string | null;
  maskParam1?: string | null;
  maskParam2?: string | null;
  generator?: string | null;
  generatorParam1?: string | null;
  generatorParam2?: string | null;
  confidence?: number | null;
  recommendationSource?: 'DISCOVERY' | 'PROFILE' | 'RELATIONSHIP' | 'MANUAL' | 'AI' | null;
  dependencyGroup?: string | null;
  dependencyRole?: 'PARENT' | 'CHILD' | 'PEER' | null;
  updatedAt?: string | null;
};

export type LoadedApplication = ApplicationSlice & {
  graph?: DiscoveryGraph;
  graphLoading?: boolean;
  graphError?: string | null;
};

export type BusinessEntityMemberRequest = {
  systemName: string;
  dataSourceId: number;
  schemaName: string;
  logicalRole: string;
  tableName: string;
  keyColumns?: string | null;
  joinToRole?: string | null;
  relationshipJson?: string | null;
  fieldRulesJson?: string | null;
  selectionCriteriaJson?: string | null;
  subsetWhereClause?: string | null;
  traverseParents?: boolean;
  traverseChildren?: boolean;
  includeInSubset: boolean;
  includeInSynthetic: boolean;
  ordinalNo: number;
};

export type CreatedArchitecture = {
  entity?: {
    id?: number;
    name?: string;
    status?: string | null;
  };
};

export type ArchitecturePosition = { x: number; y: number };

export type ArchitectureLayout = {
  nodes: Record<string, ArchitecturePosition>;
  groups: Record<string, ArchitecturePosition>;
};

export type EntityArchitectureVisibility = 'PRIVATE' | 'GROUP' | 'SHARED';

export type EntityArchitectureWorkspace = {
  entityId?: number | null;
  name: string;
  description?: string | null;
  domain?: string | null;
  status?: ArchitectureModelStatus | string | null;
  currentVersionNo?: number | null;
  publishedVersionNo?: number | null;
  visibility?: EntityArchitectureVisibility | string | null;
  primaryDatasetId?: number | null;
  root: IdentityAnchor;
  applications: ApplicationSlice[];
  relationships: CrossDatabaseLink[];
  fieldRules: ArchitectureFieldRule[];
  tablePlans: EntityTablePlan[];
  layout: ArchitectureLayout;
  expandedTableIds: string[];
  planMode: ArchitecturePlanMode;
  changeReason?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
};

export type EntityArchitectureSummary = {
  entityId: number;
  name: string;
  domain?: string | null;
  status?: ArchitectureModelStatus | string | null;
  currentVersionNo?: number | null;
  publishedVersionNo?: number | null;
  visibility?: EntityArchitectureVisibility | string | null;
  applicationCount?: number | null;
  tableCount?: number | null;
  updatedAt?: string | null;
};

export type EntityArchitectureVersionSummary = {
  versionNo: number;
  status: string;
  planMode: ArchitecturePlanMode | string;
  changeReason?: string | null;
  createdBy?: string | null;
  createdAt?: string | null;
};
