export type UnstructuredRule = {
  name: string;
  piiType: string;
  pattern: string;
  function: string;
  param1: string;
  param2: string;
  selector: string;
  enabled: boolean;
  valueGroup?: number;
};

export type UnstructuredProfile = {
  id?: number;
  name: string;
  description?: string | null;
  rulesJson: string;
  status: 'DRAFT' | 'ACTIVE' | 'RETIRED';
  versionNo: number;
  createdBy?: string;
  createdAt?: string;
  updatedAt?: string;
};

export type UnstructuredJob = {
  id: number;
  profileId: number;
  profileVersion: number;
  originalFilename: string;
  detectedFormat?: string | null;
  outputStrategy?: string | null;
  status: string;
  stage: string;
  progress: number;
  message?: string | null;
  bytesRead: number;
  charsProcessed: number;
  findingsCount: number;
  findingsJson?: string | null;
  sourceSha256?: string | null;
  outputSha256?: string | null;
  outputName?: string | null;
  errorMessage?: string | null;
  cancelRequested: boolean;
  createdBy: string;
  createdAt: string;
  startedAt?: string | null;
  finishedAt?: string | null;
};

export type FileRuleReview = {
  id: string;
  fileName: string;
  mediaType: string;
  outputStrategy: string;
  outputExtension: string;
  size: number;
  sourceSha256: string;
  profileVersion: number;
  rules: { index: number; name: string; piiType: string; selector: string; function: string; pattern: string }[];
  expiresAt: string;
};

export type UnstructuredCapabilities = {
  nativePreserving: string[];
  safeTextRebuild: string[];
  blockedWithoutExtractor: string[];
  guarantee: string;
};

export type ScannedColumn = {
  index: number;
  name: string;
  selector: string;
  piiType?: string | null;
  confidence?: number | null;
  function?: string | null;
  param1?: string | null;
  param2?: string | null;
  sample?: string | null;
  textFindings: string[];
};

export type ScannedSheet = { name: string; hidden: boolean; sampledRows: number; columns: ScannedColumn[] };

export type FileColumnScan = {
  fileName: string;
  format: 'CSV' | 'TSV' | 'EXCEL' | 'JSON' | 'XML' | 'HTML' | 'TEXT' | 'DOCUMENT';
  mediaType: string;
  sampleRowLimit: number;
  sheets: ScannedSheet[];
};
