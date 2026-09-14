import { test, expect } from '@playwright/test';
import { writeFile } from 'node:fs/promises';
import type { AiAgentFlowStep, ApiFlow, FlowDefinition } from '../../src/features/api-flow/types';

test('keeps published agent starters and verifies real credential-free Python downloads without calling hosted models', async ({ page }, testInfo) => {
  test.skip(process.env.FORGETDM_RUN_LIVE_API_DEMO !== 'true', 'Explicit demo-write opt-in required.');
  const password = process.env.FORGETDM_E2E_PASSWORD;
  expect(password).toBeTruthy();
  const login = await page.request.post('/api/auth/login', { data: { username: process.env.FORGETDM_E2E_USERNAME || 'admin', password } });
  expect(login.status()).toBe(200);
  const providers = await page.request.get('/api/api-flows/agent-providers');
  expect(providers.status(), await providers.text()).toBe(200);
  expect((await providers.json()).keyPolicy).toBe('LAUNCH_ONLY');
  const list = await page.request.get('/api/api-flows');
  expect(list.status()).toBe(200);
  const existing: ApiFlow[] = await list.json();
  const evidence: Array<{ id: string; name: string; modelExecuted: boolean; zipBytes: number }> = [];
  for (const withTool of [false, true]) {
    const name = withTool ? 'Agent demo - inspect a failed banking card' : 'Agent demo - standalone requirement assistant';
    let saved = existing.find((flow) => flow.name === name);
    if (!saved) {
      const agent: AiAgentFlowStep = { key: 'agent', label: withTool ? 'Inspect failed card' : 'Requirement assistant', type: 'AI_AGENT', providerId: 'groq', model: 'openai/gpt-oss-20b',
        prompt: withTool ? 'Call lookupFailedCard once. Return cardId and status exactly from the tool result. If evidence is missing or the request is unclear, set needsReview true. Never invent records.' : 'Explain the supplied fictional testing requirement in plain language. Return answer as text and needsReview as a boolean. Ask for review when ambiguous. Do not claim you queried an application.',
        input: { request: '{{input.request}}' }, responseFields: withTool ? { cardId: 'string', status: 'string', needsReview: 'boolean' } : { answer: 'string', needsReview: 'boolean' },
        maxIterations: 4, allowWrites: false, tools: withTool ? [{ key: 'lookupFailedCard', label: 'Look up one failed card', description: 'Read one fictional failed card created since the reviewed date. No application writes.', method: 'GET', path: '/cards', query: { status: 'FAILED', since: '{{input.since}}', pageSize: 1 }, body: null, expectedStatus: 200, arguments: {}, responseFields: { cardId: 'items.0.id', status: 'items.0.status' } }] : [] };
      const definition: FlowDefinition = { ...(withTool ? { connectionId: 'banking-demo' } : {}), inputs: { request: withTool ? 'Check one failed fictional card from the last seven days.' : 'Explain test data needed to verify a failed payment without using real customer data.', ...(withTool ? { since: new Date(Date.now() - 7 * 86400000).toISOString() } : {}) }, generators: {}, maxRecords: 1, steps: [agent],
        output: withTool ? { cardId: '{{steps.agent.cardId}}', status: '{{steps.agent.status}}', needsReview: '{{steps.agent.needsReview}}' } : { answer: '{{steps.agent.answer}}', needsReview: '{{steps.agent.needsReview}}' },
        graph: { version: 1, edges: [{ source: 'start', target: 'agent', port: 'next' }, { source: 'agent', target: 'output', port: 'next' }], positions: {} } };
      const response = await page.request.post('/api/api-flows', { data: { name, description: 'Published, key-free starter. Not a completed hosted-model run. Review inputs, request approval, then enter your own provider key at launch.', kind: 'AGENT', entityId: null, definition } });
      expect(response.status(), await response.text()).toBe(200);
      saved = await response.json() as ApiFlow;
      const published = await page.request.post(`/api/api-flows/${saved.id}/publish`, { data: { version: saved.version } });
      expect(published.status(), await published.text()).toBe(200);
      saved = await published.json() as ApiFlow;
    }
    const bundle = await page.request.get(`/api/api-flows/${saved.id}/export/python`);
    expect(bundle.status(), await bundle.text().then((text) => text.slice(0, 100))).toBe(200);
    expect(bundle.headers()['cache-control']).toBe('no-store');
    const bytes = await bundle.body();
    expect(bytes.subarray(0, 2).toString()).toBe('PK');
    await writeFile(testInfo.outputPath(withTool ? 'agent-tool-python.zip' : 'agent-pure-python.zip'), bytes);
    await page.goto(`/flow-studio?flowId=${saved.id}`);
    await expect(page.getByRole('heading', { name: saved.name, exact: true })).toBeVisible();
    const start = page.locator('.api-flow-graph-node[data-node-key="start"]:visible');
    await expect(start.getByRole('button', { name: 'Run / Test', exact: true })).toBeVisible();
    await page.screenshot({ path: testInfo.outputPath(withTool ? 'agent-tools-canvas.png' : 'agent-pure-canvas.png'), fullPage: true });
    evidence.push({ id: saved.id, name: saved.name, modelExecuted: false, zipBytes: bytes.length });
  }
  const banking = existing.find((flow) => flow.kind === 'GENERATE' && flow.definition.connectionId === 'banking-demo');
  if (banking) {
    const bundle = await page.request.get(`/api/api-flows/${banking.id}/export/python`);
    expect(bundle.status()).toBe(200);
    await writeFile(testInfo.outputPath('banking-api-python.zip'), await bundle.body());
  }
  await testInfo.attach('published-agent-starters-no-hosted-model-called', { body: JSON.stringify(evidence, null, 2), contentType: 'application/json' });
});
