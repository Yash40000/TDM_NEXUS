import { assert, fail } from './utils.js';

function equal(a,b) { return JSON.stringify(a) === JSON.stringify(b) || (a != null && b != null && String(a) === String(b)); }
export function normalizeFieldValue(v, f) {
  if (v === null || v === undefined) return v;
  if (['integer','number','decimal'].includes(f.dataType)) {
    if (typeof v === 'string' && !v.trim()) return v;
    const n = Number(v);
    if (Number.isFinite(n)) return n;
  }
  if (f.dataType === 'boolean') {
    if (v === 'true') return true;
    if (v === 'false') return false;
  }
  return v;
}
function matchesCheck(value, check) {
  switch (check.type) {
    case 'equals': return equal(value, check.value);
    case 'notEquals': return !equal(value, check.value);
    case 'oneOf': return check.values.some(v => equal(v, value));
    case 'min': return Number.isFinite(Number(value)) && Number(value) >= Number(check.value);
    case 'max': return Number.isFinite(Number(value)) && Number(value) <= Number(check.value);
    case 'regex': return typeof value === 'string' && new RegExp(check.value).test(value);
    case 'notNull': return value != null && String(value) !== '';
    case 'unique': return true; // uniqueness verified across rows by validateEntityRows
    default: return false;
  }
}

/** Guard both data type and scenario-specific business constraints. */
export function validateEntityRows(entity, rows, uniquenessRegistry = new Map()) {
  assert(Array.isArray(rows) && rows.length === entity.count, 'DATA_VALIDATION_FAILED', `${entity.name}: expected ${entity.count}, got ${rows?.length}`);
  const checked = [];
  for (const [index, raw] of rows.entries()) {
    assert(raw && typeof raw === 'object' && !Array.isArray(raw), 'DATA_VALIDATION_FAILED', `${entity.name} row ${index}: invalid object`);
    const row = { ...raw };
    for (const f of entity.fields) {
      assert(Object.hasOwn(row, f.name) && row[f.name] !== null && row[f.name] !== undefined, 'DATA_VALIDATION_FAILED', `${entity.name} row ${index}: missing ${f.name}`);
      row[f.name] = normalizeFieldValue(row[f.name], f);
      const v = row[f.name];
      if (['integer','number','decimal'].includes(f.dataType)) {
        // Intentionally-invalid test data must use dataType=string to preserve an invalid numeric input.
        assert(typeof v === 'number' && Number.isFinite(v), 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: expected numeric`);
        if (f.dataType === 'integer') assert(Number.isInteger(v), 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: expected integer`);
      }
      if (f.dataType === 'boolean') assert(typeof v === 'boolean', 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: expected boolean`);
      if (f.source === 'fixed') assert(equal(v,f.value), 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: expected fixed value ${JSON.stringify(f.value)}`);
      if (f.source === 'options') assert(f.options.some(o=>equal(o,v)), 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: value not in options`);
      if (f.source === 'regex') assert(new RegExp(f.pattern).test(String(v)), 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: regex mismatch`);
      if (f.unique || (entity.checks ?? []).some(c => c.type === 'unique' && c.field === f.name)) {
        const key = `${entity.name}.${f.name}`;
        const seen = uniquenessRegistry.get(key) || new Set();
        assert(!seen.has(String(v)), 'DATA_VALIDATION_FAILED', `${entity.name}.${f.name}: duplicate ${v}`);
        seen.add(String(v)); uniquenessRegistry.set(key,seen);
      }
    }
    for (const check of entity.checks ?? []) {
      if (!matchesCheck(row[check.field], check)) fail('DATA_VALIDATION_FAILED', `${entity.name} row ${index}: check ${check.type} failed on ${check.field}`);
    }
    checked.push(row);
  }
  return checked;
}

/** Insert only references/copies/calculations, never independently synthesize source values. */
export function fillDependentFields(entity, rows, previouslyGenerated) {
  for (const [i, row] of rows.entries()) {
    const pending = entity.fields.filter(f=>['reference','copy','calculate'].includes(f.source));
    for (let pass = 0; pending.length && pass < entity.fields.length + 1; pass++) {
      let progress = false;
      for (let idx = pending.length-1; idx>=0; idx--) {
        const f = pending[idx];
        let value;
        if (f.source === 'reference') {
          const parents = previouslyGenerated[f.refEntity];
          assert(parents?.length, 'DEPENDENCY_ERROR', `${entity.name}.${f.name}: parent ${f.refEntity} not generated`);
          value = parents[i % parents.length][f.refField];
          assert(value != null, 'DEPENDENCY_ERROR', `${entity.name}.${f.name}: parent ${f.refEntity}.${f.refField} is null`);
        } else if (f.source === 'copy') {
          if (!Object.hasOwn(row, f.fromField)) continue;
          value = row[f.fromField];
        } else if (f.source === 'calculate') {
          const args = f.operands.map(o=> o.field ? row[o.field] : o.value);
          if (args.some(v=>v===undefined)) continue;
          if (f.operation === 'concat') value = args.map(String).join('');
          else {
            assert(args.every(x=>Number.isFinite(Number(x))), 'DATA_VALIDATION_FAILED', `${f.name}: nonnumeric calculate operand`);
            const ns = args.map(Number);
            if (f.operation === 'add') value = ns.reduce((a,b)=>a+b);
            if (f.operation === 'subtract') value = ns.slice(1).reduce((a,b)=>a-b,ns[0]);
            if (f.operation === 'multiply') value = ns.reduce((a,b)=>a*b);
            if (f.operation === 'divide') value = ns.slice(1).reduce((a,b)=>a/b,ns[0]);
            assert(Number.isFinite(value), 'DATA_VALIDATION_FAILED', `${f.name}: calculation produced nonfinite number`);
          }
        }
        row[f.name] = value;
        pending.splice(idx,1); progress=true;
      }
      if (!progress) break;
    }
    assert(pending.length === 0, 'DEPENDENCY_ERROR', `${entity.name}: unresolved copy/calculate fields: ${pending.map(x=>x.name).join(', ')}`);
  }
  return rows;
}
