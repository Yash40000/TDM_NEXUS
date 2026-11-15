import { createHash } from 'node:crypto';
import { NexusDataConnect } from 'tdm-nexus-dataconnect-js-client';
import { WorkflowError, assert } from './utils.js';

const safeKey = (value) => String(value).replace(/[^A-Za-z0-9_-]/g, '-');
const bindingKey = ({ scenarioId, caseId, entity }) => `${scenarioId}/${caseId}/${entity.name}`;
const generatedFields = (entity) => entity.fields.filter((field) => !['reference', 'copy', 'calculate'].includes(field.source));
const nexusType = (type) => ({ decimal: 'number', date: 'string', datetime: 'string' })[type] || type;

function bindingIssues(entity, design, explicit) {
  const issues = [];
  if (!Number.isInteger(design.maxCount) || design.maxCount < entity.count) {
    issues.push(`saved maximum ${design.maxCount} is below ${entity.count}`);
  }
  const expected = generatedFields(entity);
  const actual = new Map((design.fields || []).map((field) => [field.path, field]));
  if (actual.size !== expected.length) issues.push('saved field set differs from the planned generated fields');
  for (const field of expected) {
    const rule = actual.get(field.name);
    if (!rule) { issues.push(`missing ${field.name}`); continue; }
    if (rule.type !== nexusType(field.dataType || 'string')) issues.push(`${field.name} type differs`);
    if (field.unique && rule.unique !== true) issues.push(`${field.name} must be unique`);
    if (field.source === 'fixed' &&
        (rule.generator !== 'LITERAL' || String(rule.param1) !== String(field.value))) {
      issues.push(`${field.name} fixed value differs`);
    }
    if (field.source === 'options') {
      const wanted = field.options.map(String).sort();
      const saved = rule.generator === 'CHOICE' ? String(rule.param1).split('|').sort() : [];
      if (JSON.stringify(wanted) !== JSON.stringify(saved)) issues.push(`${field.name} options differ`);
    }
    if (field.source === 'generator' && rule.generator !== field.generatorName) {
      issues.push(`${field.name} generator differs`);
    }
    if (['infer', 'regex'].includes(field.source) && !explicit) {
      issues.push(`${field.name} needs an explicit reviewed binding`);
    }
  }
  return issues;
}

/**
 * Nexus equivalent of the supplied script's GenRocketClient. Each entity must
 * resolve to one reviewed design, and its field contract is checked before run.
 */
export class NexusClient {
  constructor({ specMap = {}, requestKeyPrefix = '', python, nexusUrl, token } = {}) {
    try { this.bridge = new NexusDataConnect({ python, nexusUrl, token }); }
    catch { throw new WorkflowError('MCP_CONNECTION_FAILED', 'Set TDM_NEXUS_API_TOKEN before connecting to Nexus MCP'); }
    this.specMap = specMap;
    this.requestKeyPrefix = requestKeyPrefix;
    this.catalog = null;
    this.designs = null;
    this.details = new Map();
  }

  async connect() {
    try { await this.bridge.connect(); }
    catch { throw new WorkflowError('MCP_CONNECTION_FAILED', 'Could not connect to the Nexus MCP server; check the Python environment and backend URL'); }
  }
  async close() { await this.bridge.close(); }

  async listGenerators() {
    if (this.catalog) return this.catalog;
    await this.connect();
    const names = [];
    for (let offset = 0; offset <= 1000; offset += 100) {
      const page = await this.bridge.listRules('', 100, offset);
      names.push(...page.generators.filter((entry) => entry.available).map((entry) => entry.name));
      if (!page.hasMore) break;
    }
    this.catalog = names;
    return names;
  }

  async listIndustries() { return null; }

  async detail(id) {
    if (!this.details.has(id)) this.details.set(id, await this.bridge.describeDesign(id));
    return this.details.get(id);
  }

  async bind(entity, context) {
    await this.connect();
    const key = bindingKey({ ...context, entity });
    const explicitId = this.specMap[key];
    if (explicitId) {
      let design;
      try { design = await this.detail(explicitId); }
      catch { throw new WorkflowError('NEEDS_REVIEW', `${key}: mapped Nexus design is unavailable to this token`); }
      const issues = bindingIssues(entity, design, true);
      assert(!issues.length, 'NEEDS_REVIEW', `${key}: reviewed Nexus design ${explicitId} does not match: ${issues.join('; ')}`);
      return { key, specId: explicitId, name: design.name, maxCount: design.maxCount, explicit: true };
    }
    if (!this.designs) {
      try { this.designs = (await this.bridge.listDesigns('', 50)).designs; }
      catch { throw new WorkflowError('MCP_CONNECTION_FAILED', 'Could not list the reviewed Nexus designs for this token'); }
    }
    const matches = [];
    for (const summary of this.designs) {
      if (summary.fieldCount !== generatedFields(entity).length || summary.maxCount < entity.count) continue;
      let design;
      try { design = await this.detail(summary.id); }
      catch { continue; }
      if (!bindingIssues(entity, design, false).length) matches.push(design);
    }
    assert(matches.length === 1, 'NEEDS_REVIEW', `${key}: ${matches.length ? 'multiple' : 'no'} reviewed Nexus designs match exactly. Add an explicit entry to --spec-map after reviewing the design.`);
    return { key, specId: matches[0].id, name: matches[0].name,
      maxCount: matches[0].maxCount, explicit: false };
  }

  async generate(payload, entity, context, binding) {
    assert(this.requestKeyPrefix && /^[A-Za-z0-9_-]{8,50}$/.test(this.requestKeyPrefix),
      'VALIDATION_ERROR', 'Nexus generation requires --request-key-prefix (8–50 safe characters). Reuse it after an uncertain run.');
    const selected = binding || await this.bind(entity, context);
    const hash = createHash('sha256').update(`${this.requestKeyPrefix}|${selected.key}`).digest('hex').slice(0, 12);
    const requestKey = `${this.requestKeyPrefix.slice(0, 50)}-${safeKey(context.caseId).slice(0, 20)}-${safeKey(entity.name).slice(0, 15)}-${hash}`;
    let run;
    try {
      run = await this.bridge.generate({
        specId: selected.specId, requestKey, count: payload.loopCount, inlineLimit: 20,
      });
    } catch (error) {
      throw new WorkflowError('MCP_GENERATION_FAILED',
        `${selected.key}: Nexus generation failed or its result is uncertain. Reuse request-key prefix ${this.requestKeyPrefix} after checking run status. ${error.message}`);
    }
    assert(run.count === payload.loopCount && run.validation === 'PASSED' && run.applicationStatePrepared === false,
      'DATA_VALIDATION_FAILED', `${selected.key}: Nexus returned an incomplete or invalid run`);
    const rows = [...run.records];
    while (rows.length < run.count) {
      let page;
      try { page = await this.bridge.page(selected.specId, run.runId, rows.length, 50); }
      catch { throw new WorkflowError('MCP_GENERATION_FAILED',
        `${selected.key}: generation run ${run.runId} exists, but its page could not be read. Inspect the Nexus run before retrying with the same request-key prefix.`); }
      assert(page.records?.length && page.count === run.count && page.sha256 === run.sha256,
        'DATA_VALIDATION_FAILED', `${selected.key}: Nexus page differs from the generation receipt`);
      rows.push(...page.records);
    }
    return { rows, receipt: {
      specId: selected.specId, runId: run.runId, requestKey,
      sha256: run.sha256, fingerprint: run.fingerprint, replayed: run.replayed,
    } };
  }
}
