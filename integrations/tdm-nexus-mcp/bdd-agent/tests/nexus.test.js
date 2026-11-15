import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { mkdtemp, rm } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { generateJob } from '../src/orchestrator.js';
import { NexusClient } from '../src/nexus.js';

const specId = 'ae97a8e9-9829-43af-bc1d-6092675da905';
const runId = '9437988e-a17c-4271-829a-e89f8d7619d7';
const data = [
  { account_id: '00000000-0000-4000-8000-000000000001', status: 'FAILED' },
  { account_id: '00000000-0000-4000-8000-000000000002', status: 'FAILED' },
];
const fields = [
  { path: 'account_id', type: 'string', generator: 'UUID', param1: '', param2: '', reference: '', unique: true },
  { path: 'status', type: 'string', generator: 'LITERAL', param1: 'FAILED', param2: '', reference: '', unique: false },
];
const savedPlan = { name: 'Failed accounts', scenario: 'Two failed accounts', count: 2, fields, checks: [] };
const spec = { id: specId, name: savedPlan.name, plan: savedPlan,
  fingerprint: 'fixture-fingerprint', engineVersion: 'json-v1', createdAt: '2026-11-15T10:00:00Z' };
const receipt = { runId, specId, count: 2, data, sha256: 'fixture-hash',
  fingerprint: spec.fingerprint, engineVersion: 'json-v1', validation: 'PASSED',
  replayed: false, applicationStatePrepared: false };
const planned = { scenarioId: 'S1', title: 'Failed account test', domain: 'Account', industry: 'Banking',
  reviewRequired: false, issues: [], cases: [{ caseId: 'C1', title: 'Two failed accounts',
    expectedOutcome: 'FAILED', entities: [{ name: 'Account', count: 2, fields: [
      { name: 'account_id', dataType: 'string', source: 'generator', generatorName: 'UUID', unique: true },
      { name: 'status', dataType: 'string', source: 'fixed', value: 'FAILED' },
    ], checks: [{ type: 'equals', field: 'status', value: 'FAILED' }] }] }] };
const python = process.env.TDM_NEXUS_MCP_PYTHON || resolve(
  fileURLToPath(new URL('../../', import.meta.url)), '.venv',
  process.platform === 'win32' ? 'Scripts/python.exe' : 'bin/python',
);

test('supplied BDD orchestrator binds a reviewed Nexus design and generates through MCP', async () => {
  assert.ok(existsSync(python), `Install the parent Python MCP package first: ${python}`);
  const calls = [];
  const server = createServer(async (request, response) => {
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    calls.push({ method: request.method, path: request.url, body: Buffer.concat(chunks).toString('utf8') });
    response.setHeader('Content-Type', 'application/json');
    if (request.headers.authorization !== 'Bearer fake-token') {
      response.writeHead(403).end(JSON.stringify({ message: 'denied' })); return;
    }
    const root = '/api/self-service/data-specs';
    let value;
    if (request.method === 'GET' && request.url === root) value = [spec];
    else if (request.method === 'GET' && request.url === `${root}/${specId}`) value = spec;
    else if (request.method === 'GET' && request.url === `${root}/catalog`) value = {
      maxCount: 1000, generatorDetails: [
        { name: 'UUID', available: true }, { name: 'LITERAL', available: true },
      ],
    };
    else if (request.method === 'POST' && request.url === `${root}/${specId}/runs`) value = receipt;
    else {
      response.writeHead(404).end(JSON.stringify({ message: 'not found' })); return;
    }
    response.writeHead(200).end(JSON.stringify(value));
  });
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  const root = await mkdtemp(join(tmpdir(), 'nexus-bdd-'));
  const previous = Object.fromEntries(['TDM_NEXUS_URL','TDM_NEXUS_API_TOKEN','TDM_NEXUS_MCP_PYTHON']
    .map((name) => [name, process.env[name]]));
  process.env.TDM_NEXUS_URL = `http://127.0.0.1:${server.address().port}`;
  process.env.TDM_NEXUS_API_TOKEN = 'fake-token';
  process.env.TDM_NEXUS_MCP_PYTHON = python;
  try {
    const options = { plans: planned, specMap: { 'S1/C1/Account': specId },
      requestKeyPrefix: 'bdd-run-001', outputRoot: root, formats: ['json'] };
    const preview = await generateJob({ ...options, dryRun: true });
    assert.equal(preview.status, 'PLANNED');
    assert.equal(preview.bindings[0].specId, specId);
    assert.equal(calls.some((call) => call.method === 'POST'), false);
    const autoMatched = await generateJob({ ...options, specMap: {}, dryRun: true });
    assert.equal(autoMatched.bindings[0].specId, specId);
    assert.equal(autoMatched.bindings[0].explicit, false);
    assert.equal(calls.some((call) => call.method === 'POST'), false);

    const run = await generateJob(options);
    assert.equal(run.engine, 'NEXUS_MCP');
    assert.equal(run.totalRecords, 2);
    assert.equal(run.scenarios[0].cases[0].entities[0].nexusReceipt.runId, runId);
    assert.deepEqual(run.scenarios[0].cases[0].entities[0].rows, data);
    const generation = calls.find((call) => call.method === 'POST');
    assert.ok(generation);
    assert.equal(generation.path, `${rootPath()}/${specId}/runs`);
    assert.equal(JSON.parse(generation.body).count, 2);
    assert.match(JSON.parse(generation.body).requestKey, /^bdd-run-001-C1-Account-/);
    assert.equal(calls.some((call) => call.path.includes('/setup')), false);

    const mismatch = structuredClone(planned);
    mismatch.cases[0].entities[0].fields[1].value = 'SUCCESS';
    await assert.rejects(generateJob({ ...options, plans: mismatch }), /fixed value differs/);
    assert.equal(calls.filter((call) => call.method === 'POST').length, 1);

    const feature = `Feature: account status\nScenario: inspect failed accounts\n  Given two accounts\n  When their transactions fail\n  Then each status is FAILED`;
    const model = { invoke: async () => ({ content: JSON.stringify(planned) }) };
    const fromFeature = await generateJob({ documentText: feature, filename: 'failed.feature', model,
      specMap: { 'SC-001/C1/Account': specId }, requestKeyPrefix: 'bdd-feature-001',
      outputRoot: root, formats: ['json'] });
    assert.equal(fromFeature.totalRecords, 2);
    assert.equal(fromFeature.scenarios[0].scenarioId, 'SC-001');
    assert.equal(calls.filter((call) => call.method === 'POST').length, 2);
  } finally {
    for (const [name, value] of Object.entries(previous)) {
      if (value === undefined) delete process.env[name]; else process.env[name] = value;
    }
    await new Promise((done) => server.close(done));
    if (dirname(root) !== resolve(tmpdir())) throw new Error('Unsafe temporary test path');
    await rm(root, { recursive: true, force: true });
  }
});

function rootPath() { return '/api/self-service/data-specs'; }

test('larger Nexus runs page without dropping records or changing the request key', async () => {
  const all = Array.from({ length: 23 }, (_, index) => ({ account_id: `A-${index + 1}` }));
  const offsets = [];
  const keys = [];
  const client = Object.create(NexusClient.prototype);
  client.requestKeyPrefix = 'bdd-paging-001';
  client.bridge = {
    generate: async ({ requestKey }) => {
      keys.push(requestKey);
      return { runId, count: 23, records: all.slice(0, 20), validation: 'PASSED',
        applicationStatePrepared: false, sha256: 'hash', fingerprint: 'fingerprint' };
    },
    page: async (_specId, _runId, offset) => {
      offsets.push(offset);
      return { count: 23, sha256: 'hash', records: all.slice(offset, offset + 50) };
    },
  };
  const binding = { key: 'S1/C1/Account', specId };
  const args = [{ loopCount: 23 }, { name: 'Account' }, { caseId: 'C1' }, binding];
  const first = await client.generate(...args);
  const second = await client.generate(...args);
  assert.deepEqual(first.rows, all);
  assert.deepEqual(second.rows, all);
  assert.deepEqual(offsets, [20, 20]);
  assert.equal(keys[0], keys[1]);
});
