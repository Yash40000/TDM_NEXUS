import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { mkdtemp, readFile, readdir, rmdir, unlink } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import { NexusDataConnect } from '../src/nexus-dataconnect.mjs';

const specId = 'ae97a8e9-9829-43af-bc1d-6092675da905';
const runId = '9437988e-a17c-4271-829a-e89f8d7619d7';
const data = [{ card: { status: 'FAILED' } }, { card: { status: 'FAILED' } }];
const plan = {
  name: 'Failed card scenario', scenario: 'Failed card transactions for BDD tests',
  count: 2, fields: [{ path: 'card.status', type: 'string', generator: 'CHOICE' }], checks: [],
};
const spec = {
  id: specId, name: plan.name, plan, fingerprint: 'fixture-fingerprint',
  engineVersion: 'json-v1', createdAt: '2026-11-14T10:00:00Z',
};
const receipt = {
  runId, specId, count: 2, data, sha256: 'fixture-output-hash',
  fingerprint: spec.fingerprint, engineVersion: 'json-v1', validation: 'PASSED',
  replayed: false, applicationStatePrepared: false,
};

const localDir = resolve(fileURLToPath(new URL('../', import.meta.url)));
const python = process.env.TDM_NEXUS_MCP_PYTHON || resolve(localDir, '..', '.venv',
  process.platform === 'win32' ? 'Scripts/python.exe' : 'bin/python');

test('JavaScript agent adapter calls the real Nexus MCP server over stdio', async () => {
  const calls = [];
  const server = createServer(async (request, response) => {
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    calls.push([request.method, request.url, Buffer.concat(chunks).toString('utf8')]);
    response.setHeader('Content-Type', 'application/json');
    if (request.headers.authorization !== 'Bearer fake-token') {
      response.writeHead(403).end(JSON.stringify({ message: 'denied' }));
      return;
    }
    const root = '/api/self-service/data-specs';
    const target = request.url;
    let value;
    if (request.method === 'GET' && target === root) value = [spec];
    else if (request.method === 'GET' && target === `${root}/${specId}`) value = spec;
    else if (request.method === 'GET' && target === `${root}/catalog`) value = {
      maxCount: 1000, generatorDetails: [{ name: 'CHOICE', available: true }],
    };
    else if (request.method === 'POST' && target === `${root}/preview`) value = {
      data, note: 'Preview only',
    };
    else if (request.method === 'POST' && target === `${root}/${specId}/runs`) value = receipt;
    else if (request.method === 'GET' && target === `${root}/${specId}/runs/${runId}`) value = receipt;
    else {
      response.writeHead(404).end(JSON.stringify({ message: 'not found' }));
      return;
    }
    response.writeHead(200).end(JSON.stringify(value));
  });
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  const address = server.address();
  const outputDir = await mkdtemp(resolve(tmpdir(), 'nexus-js-mcp-'));
  const nexus = new NexusDataConnect({
    python, token: 'fake-token', nexusUrl: `http://127.0.0.1:${address.port}`, outputDir,
  });
  try {
    await nexus.connect();
    assert.equal((await nexus.listDesigns('failed')).designs[0].id, specId);
    assert.equal((await nexus.describeDesign(specId)).fields[0].path, 'card.status');
    assert.equal((await nexus.listRules('CHOICE')).generators[0].name, 'CHOICE');
    assert.equal((await nexus.preview(specId, 2)).count, 2);
    const run = await nexus.generate({ specId, requestKey: 'bdd-failed-card-001', count: 2 });
    assert.equal(run.runId, runId);
    assert.equal(run.validation, 'PASSED');
    assert.deepEqual((await nexus.page(specId, runId, 1, 1)).records, data.slice(1));
    const exportResult = await nexus.exportRun(specId, runId, 'JSON');
    assert.deepEqual(JSON.parse(await readFile(exportResult.path, 'utf8')), data);
    const runCall = calls.find(([method, path]) => method === 'POST' && path === `/api/self-service/data-specs/${specId}/runs`);
    assert.deepEqual(JSON.parse(runCall[2]), {
      requestKey: 'bdd-failed-card-001', mode: 'FRESH', count: 2,
    });
    assert.equal(calls.some(([, path]) => path.includes('/setup')), false);
  } finally {
    await nexus.close();
    await new Promise((done) => server.close(done));
    for (const file of await readdir(outputDir)) await unlink(resolve(outputDir, file));
    await rmdir(outputDir);
  }
});
