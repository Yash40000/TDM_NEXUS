import { randomUUID } from 'node:crypto';

export class WorkflowError extends Error {
  constructor(code, message, info = {}) {
    super(message);
    this.name = 'WorkflowError';
    this.code = code;
    this.info = info;
  }
}

export function fail(code, message, info) { throw new WorkflowError(code, message, info); }
export function assert(condition, code, message, info) { if (!condition) fail(code, message, info); }
export function slug(value, max = 80) {
  return String(value || 'unnamed').replace(/[^a-zA-Z0-9_\-]+/g, '_').replace(/^_+|_+$/g, '').slice(0, max) || 'unnamed';
}
export function jobId() { return `${new Date().toISOString().replace(/[-:.TZ]/g, '').slice(0, 14)}_${randomUUID().slice(0, 8)}`; }
export const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

export function redactError(err) {
  const allowedCodes = ['VALIDATION_ERROR', 'NEEDS_REVIEW', 'BEDROCK_PLAN_FAILED', 'GENERATOR_UNAVAILABLE', 'MCP_CONNECTION_FAILED', 'MCP_GENERATION_FAILED', 'GENROCKET_AUTH_FAILED', 'GENROCKET_GENERATION_FAILED', 'QUOTA_EXCEEDED', 'DATA_VALIDATION_FAILED', 'FORMAT_ERROR', 'DEPENDENCY_ERROR', 'LIMIT_EXCEEDED', 'DOCUMENT_ERROR', 'DELIVERY_FAILED'];
  return { code: allowedCodes.includes(err?.code) ? err.code : 'INTERNAL_ERROR', message: allowedCodes.includes(err?.code) ? err.message : 'Operation failed; check secure server logs.' };
}

export function countConfig(name, fallback, min = 1, max = 1_000_000) {
  const n = Number(process.env[name] ?? fallback);
  return Number.isInteger(n) && n >= min && n <= max ? n : fallback;
}
