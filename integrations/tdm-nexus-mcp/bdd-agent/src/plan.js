import { assert, fail, countConfig } from './utils.js';

const ALLOWED_TYPES = new Set(['string','integer','decimal','number','boolean','date','datetime']);
const SOURCES = new Set(['fixed','options','generator','infer','regex','reference','copy','calculate']);
const CHECKS = new Set(['equals','notEquals','oneOf','min','max','regex','notNull','unique']);
const OPS = new Set(['add','subtract','multiply','divide','concat']);
const plain = x => x !== null && typeof x === 'object' && !Array.isArray(x);
const nameIsSafe = x => typeof x === 'string' && /^[a-zA-Z][a-zA-Z0-9_]*$/.test(x) && x.length <= 100;

/** Enforces a conservative, executable contract. LLM output must pass here before any paid call. */
export function validatePlan(plan) {
  assert(plain(plan), 'VALIDATION_ERROR', 'TestDataPlan must be an object');
  for (const field of ['scenarioId','title','domain','industry']) {
    assert(typeof plan[field] === 'string' && plan[field].trim(), 'VALIDATION_ERROR', `Plan ${field} is required`);
  }
  assert(nameIsSafe(plan.domain), 'VALIDATION_ERROR', 'Domain should be a simple name (letters/numbers/underscore)');
  assert(Array.isArray(plan.cases) && plan.cases.length > 0, 'VALIDATION_ERROR', 'Plan must contain one or more concrete cases');
  assert(plan.cases.length <= countConfig('MAX_CASES_PER_SCENARIO', 30), 'LIMIT_EXCEEDED', 'Too many cases in one plan');
  if (plan.reviewRequired === true || (Array.isArray(plan.issues) && plan.issues.length)) {
    fail('NEEDS_REVIEW', `Scenario needs human review: ${(plan.issues ?? ['insufficient detail']).join('; ')}`);
  }
  const caseIds = new Set();
  for (const testCase of plan.cases) {
    assert(plain(testCase) && typeof testCase.caseId === 'string' && testCase.caseId.trim(), 'VALIDATION_ERROR', 'Every case needs caseId');
    assert(!caseIds.has(testCase.caseId), 'VALIDATION_ERROR', `Duplicate caseId ${testCase.caseId}`);
    caseIds.add(testCase.caseId);
    assert(typeof testCase.expectedOutcome === 'string' && testCase.expectedOutcome.trim(), 'VALIDATION_ERROR', `Case ${testCase.caseId} must carry a deterministic expectedOutcome`);
    assert(Array.isArray(testCase.entities) && testCase.entities.length > 0, 'VALIDATION_ERROR', `Case ${testCase.caseId} needs entities`);
    const entityNames = new Set(testCase.entities.map(e => e.name));
    assert(entityNames.size === testCase.entities.length, 'VALIDATION_ERROR', `Duplicate entities in case ${testCase.caseId}`);
    for (const entity of testCase.entities) {
      assert(plain(entity) && nameIsSafe(entity.name), 'VALIDATION_ERROR', `Invalid entity name in case ${testCase.caseId}`);
      assert(Number.isInteger(entity.count) && entity.count >= 1 && entity.count <= countConfig('MAX_RECORDS_PER_ENTITY', 100), 'LIMIT_EXCEEDED', `${entity.name}: count must be 1..${countConfig('MAX_RECORDS_PER_ENTITY', 100)}`);
      assert(Array.isArray(entity.fields) && entity.fields.length, 'VALIDATION_ERROR', `${entity.name} needs fields`);
      const fieldNames = new Set();
      for (const f of entity.fields) {
        assert(plain(f) && nameIsSafe(f.name), 'VALIDATION_ERROR', `Invalid field name in ${entity.name}`);
        assert(!fieldNames.has(f.name), 'VALIDATION_ERROR', `Duplicate ${entity.name}.${f.name}`);
        fieldNames.add(f.name);
        assert(SOURCES.has(f.source), 'VALIDATION_ERROR', `${entity.name}.${f.name}: invalid source ${f.source}`);
        assert(ALLOWED_TYPES.has(f.dataType ?? 'string'), 'VALIDATION_ERROR', `${entity.name}.${f.name}: invalid dataType`);
        if (f.source === 'fixed') assert(Object.hasOwn(f,'value') && f.value !== undefined && f.value !== null, 'VALIDATION_ERROR', `${f.name}: missing fixed value (explicit nulls require review)`);
        if (f.source === 'options') assert(Array.isArray(f.options) && f.options.length && f.options.every(v => v !== null), 'VALIDATION_ERROR', `${f.name}: non-empty options required`);
        if (f.source === 'generator') assert(typeof f.generatorName === 'string' && f.generatorName.trim(), 'VALIDATION_ERROR', `${f.name}: generatorName required`);
        if (f.source === 'regex') { assert(typeof f.pattern === 'string' && f.pattern.length < 512, 'VALIDATION_ERROR', `${f.name}: regex pattern required`); try { new RegExp(f.pattern); } catch { fail('VALIDATION_ERROR', `${f.name}: invalid regex`); } }
        if (f.source === 'infer') assert(typeof f.description === 'string' && f.description.length >= 5, 'VALIDATION_ERROR', `${f.name}: infer requires a description`);
        if (f.source === 'reference') assert(entityNames.has(f.refEntity) && typeof f.refField === 'string', 'VALIDATION_ERROR', `${f.name}: refEntity and refField required`);
        if (f.source === 'copy') assert(typeof f.fromField === 'string', 'VALIDATION_ERROR', `${f.name}: fromField required`);
        if (f.source === 'calculate') {
          assert(OPS.has(f.operation) && Array.isArray(f.operands) && f.operands.length >= 2, 'VALIDATION_ERROR', `${f.name}: invalid calculate operands`);
          assert(f.operands.every(x => plain(x) && ((typeof x.field === 'string') !== Object.hasOwn(x, 'value'))), 'VALIDATION_ERROR', `${f.name}: each operand must specify either field or value`);
        }
      }
      for (const f of entity.fields) {
        if (f.source === 'copy') assert(fieldNames.has(f.fromField), 'VALIDATION_ERROR', `${entity.name}.${f.name}: unknown copy field`);
        if (f.source === 'calculate') for (const x of f.operands) if (x.field) assert(fieldNames.has(x.field), 'VALIDATION_ERROR', `${entity.name}.${f.name}: unknown calculation field ${x.field}`);
        if (f.source === 'reference') {
          const target = testCase.entities.find(e => e.name === f.refEntity);
          assert(target?.fields.some(tf => tf.name === f.refField), 'VALIDATION_ERROR', `${entity.name}.${f.name}: target ${f.refEntity}.${f.refField} missing`);
        }
      }
      for (const check of entity.checks ?? []) {
        assert(plain(check) && CHECKS.has(check.type) && fieldNames.has(check.field), 'VALIDATION_ERROR', `${entity.name}: invalid check`);
        if (check.type === 'oneOf') assert(Array.isArray(check.values) && check.values.length > 0, 'VALIDATION_ERROR', `${entity.name}: oneOf needs values`);
      }
    }
    sortEntities(testCase.entities); // Also detects cycles before generation.
  }
  return plan;
}

/** Topological order prevents generating accounts before referenced customers. */
export function sortEntities(entities) {
  const byName = new Map(entities.map(e => [e.name, e]));
  const visited = new Set(); const visiting = new Set(); const ordered = [];
  const walk = name => {
    if (visiting.has(name)) fail('DEPENDENCY_ERROR', `Cyclic entity dependency at ${name}; redesign the scenario`);
    if (visited.has(name)) return;
    const e = byName.get(name);
    assert(e, 'VALIDATION_ERROR', `Unknown referenced entity ${name}`);
    visiting.add(name);
    for (const f of e.fields) if (f.source === 'reference') walk(f.refEntity);
    visiting.delete(name); visited.add(name); ordered.push(e);
  };
  for (const e of entities) walk(e.name);
  return ordered;
}

export function buildGenerationPayload(plan, entity) {
  const attributes = [];
  for (const f of entity.fields) {
    if (['reference','copy','calculate'].includes(f.source)) continue;
    const item = { name: f.name, dataType: f.dataType ?? 'string' };
    if (f.description) item.description = f.description;
    if (f.source === 'fixed') item.listOfOptions = [f.value];
    if (f.source === 'options') item.listOfOptions = f.options;
    if (f.source === 'regex') item.regex = f.pattern;
    if (f.source === 'generator') item.generator = [{ name: f.generatorName }];
    if (f.source === 'infer' && !f.description) fail('VALIDATION_ERROR', `${f.name} needs description`);
    attributes.push(item);
  }
  assert(attributes.length > 0, 'NEEDS_REVIEW', `${entity.name}: no fields can be generated; add a fixed or generated field`);
  return { domain: entity.name, industry: plan.industry, loopCount: entity.count, attributes };
}

export function checkCatalog(plan, generatorCatalog, industries = null) {
  const generatorNames = new Set(generatorCatalog);
  if (industries && !industries.includes(plan.industry)) fail('VALIDATION_ERROR', `Industry '${plan.industry}' not supported. Available: ${industries.join(', ')}`);
  for (const testCase of plan.cases) for (const e of testCase.entities) for (const f of e.fields) {
    if (f.source === 'generator' && !generatorNames.has(f.generatorName)) fail('GENERATOR_UNAVAILABLE', `${e.name}.${f.name}: GenRocket generator '${f.generatorName}' not in live catalog`);
  }
}
