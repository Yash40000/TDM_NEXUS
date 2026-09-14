import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import type { ApiFlow, FlowDefinition, FlowGraphEdge, FlowRun, HttpFlowStep } from '../../src/features/api-flow/types';

test('retains a real branching banking graph with both execution paths and a clearly labelled AI draft', async ({ page }, testInfo) => {
  test.skip(process.env.FORGETDM_RUN_LIVE_API_DEMO !== 'true', 'Explicit isolated demo opt-in required.');
  const api = page.request;
  expect(process.env.FORGETDM_E2E_PASSWORD).toBeTruthy();
  expect((await api.post('/api/auth/login', { data: { username: process.env.FORGETDM_E2E_USERNAME || 'admin', password: process.env.FORGETDM_E2E_PASSWORD } })).status()).toBe(200);
  const install = await api.post('/api/api-flows/demo', { data: {} });
  expect(install.status()).toBe(200);
  const installed = (await install.json()).flows as ApiFlow[];
  const source = installed.find((flow) => flow.kind === 'GENERATE')!;
  const definition: FlowDefinition = structuredClone(source.definition);
  definition.inputs.verifyReadBack = true;
  // Store a deliberately different array order: only graph edges may determine execution.
  const requests = definition.steps as HttpFlowStep[];
  definition.steps = [
    { key: 'result', label: 'Shape linked output', type: 'MAP', values: { customerId: '{{steps.customer.id}}', accountId: '{{steps.account.id}}', cardId: '{{steps.card.id}}', status: '{{steps.card.status}}', createdAt: '{{steps.card.createdAt}}' } },
    ...requests,
    { key: 'check', label: 'Read-back requested?', type: 'CONDITION', condition: { left: '{{input.verifyReadBack}}', operator: 'EQUALS', right: true } }
  ];
  const edge = (source: string, target: string, port: FlowGraphEdge['port'] = 'next'): FlowGraphEdge => ({ source, target, port });
  definition.graph = { version: 1,
    edges: [edge('start','customer'),edge('customer','account'),edge('account','card'),edge('card','check'),edge('check','verify','true'),edge('check','result','false'),edge('verify','result'),edge('result','output')],
    positions: { start: { x: 0, y: 180 }, customer: { x: 300, y: 180 }, account: { x: 600, y: 180 }, card: { x: 900, y: 180 }, check: { x: 1200, y: 180 }, verify: { x: 1500, y: 0 }, result: { x: 1800, y: 180 }, output: { x: 2100, y: 180 } }
  };
  definition.output = { customerId: '{{steps.result.customerId}}', accountId: '{{steps.result.accountId}}', cardId: '{{steps.result.cardId}}', status: '{{steps.result.status}}', createdAt: '{{steps.result.createdAt}}' };
  const savedList = await (await api.get('/api/api-flows')).json() as ApiFlow[];
  const name = 'Banking visual demo - follow both branches';
  let flow = savedList.find((item) => item.name === name);
  if (!flow) {
    const created = await api.post('/api/api-flows', { data: { name, description: 'Live isolated banking graph: create linked data, choose a read-back branch, map the result and download it. Two completed runs demonstrate true and false routes.', kind: 'GENERATE', definition } });
    expect(created.status(), await created.text()).toBe(200); flow = await created.json() as ApiFlow;
  }
  expect(flow.definition).toEqual(definition); // Never overwrite an edited demo.
  if (flow.status === 'DRAFT') {
    expect((await (await api.post('/api/api-flows/' + flow.id + '/validate', { data: {} })).json()).valid).toBe(true);
    const published = await api.post('/api/api-flows/' + flow.id + '/publish', { data: { version: flow.version } });
    expect(published.status(), await published.text()).toBe(200); flow = await published.json() as ApiFlow;
  }
  const proofs: unknown[] = [];
  for (const readBack of [true, false]) {
    const requested = await api.post('/api/api-flows/' + flow.id + '/runs', { data: { count: 2, inputs: { ...definition.inputs, verifyReadBack: readBack }, clientRequestId: randomUUID() } });
    expect(requested.status(), await requested.text()).toBe(200);
    const runId = (await requested.json()).id as string;
    expect((await api.post('/api/api-flows/runs/' + runId + '/approve', { data: {} })).status()).toBe(200);
    expect((await api.post('/api/api-flows/runs/' + runId + '/launch', { data: {} })).status()).toBe(200);
    await expect.poll(async () => (await (await api.get('/api/api-flows/runs/' + runId)).json()).status, { timeout: 60_000 }).toBe('COMPLETED');
    const run = await (await api.get('/api/api-flows/runs/' + runId)).json() as FlowRun;
    expect(run.rows).toHaveLength(2); expect(run.completedRecords).toBe(2);
    expect(run.steps.filter((item) => item.stepKey === 'verify')).toHaveLength(readBack ? 2 : 0);
    expect(run.steps.filter((item) => item.stepKey === 'check').every((item) => item.response && typeof item.response === 'object' && !Array.isArray(item.response) && item.response.port === String(readBack))).toBe(true);
    expect(run.steps.every((item) => item.status === 'PASSED')).toBe(true);
    expect(run.steps[0].stepKey).toBe('customer');
    await page.goto('/flow-studio?flowId=' + flow.id);
    await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
    await page.getByRole('button', { name: 'Open run ' + runId, exact: true }).click();
    await expect(page.getByRole('tab', { name: 'Visual run', exact: true })).toBeVisible();
    await expect(page.locator('.api-flow-node-configure[aria-label="Inspect node Read-back requested?"]').last()).toBeVisible();
    await page.getByLabel('Record to follow', { exact: true }).fill('1');
    await page.getByRole('tabpanel', { name: 'Visual run', exact: true }).getByRole('button', { name: 'Find node', exact: true }).click();
    await page.getByRole('button', { name: 'Locate node Read-back requested?', exact: true }).click();
    await expect(page.getByRole('tabpanel', { name: 'Visual run', exact: true }).locator('[data-node-key="check"]')).toBeInViewport();
    await page.screenshot({ path: testInfo.outputPath('graph-' + readBack + '-live.png'), fullPage: true });
    await page.getByRole('tab', { name: 'Output preview (2)', exact: true }).click();
    await expect(page.getByRole('cell', { name: String(run.rows[0].cardId), exact: true })).toBeVisible();
    expect((await api.get('/api/api-flows/runs/' + runId + '/download?format=xlsx')).status()).toBe(200);
    proofs.push({ flowId: flow.id, runId, branch: String(readBack), records: run.completedRecords, status: run.status });
  }
  const aiName = 'AI workflow starter - requirement to failed-card extract';
  let aiDraft = savedList.find((item) => item.name === aiName);
  if (!aiDraft) {
    const models = (await (await api.get('/api/api-flows/ai-models')).json()).models as Array<{ providerId: string; model: string; mode: string; available: boolean }>;
    const model = models.find((item) => item.mode === 'HOSTED' && item.available);
    const mining = structuredClone(installed.find((item) => item.kind === 'MINE')!.definition);
    mining.inputs.requirement = 'Find 50 cards with FAILED status from the last seven days. Return matching existing records, never invented ones.';
    mining.steps.unshift({ key: 'analyze', label: 'Understand the requirement', type: 'AI_TASK', providerId: model?.providerId || 'groq', model: model?.model || 'openai/gpt-oss-20b', prompt: 'Extract the requested card status as status. Set needsReview to true if the request is ambiguous, unsafe, asks for generated records or does not explicitly request FAILED or ACTIVE cards. Do not claim any API has run.', input: { requirement: '{{input.requirement}}' }, responseFields: { status: 'string', needsReview: 'boolean' } });
    (mining.steps.find((step) => step.key === 'search') as HttpFlowStep).query.status = '{{steps.analyze.status}}';
    const verification = mining.steps.find((step) => step.key === 'verify') as HttpFlowStep;
    verification.assertions = verification.assertions.map((assertion) => assertion.path === 'status' ? { ...assertion, equals: '{{steps.analyze.status}}' } : assertion);
    mining.graph = { version: 1, edges: [edge('start','analyze'),edge('analyze','search'),edge('search','verify'),edge('verify','output')], positions: {} };
    const saved = await api.post('/api/api-flows', { data: { name: aiName, kind: 'MINE', description: 'AI starter draft, not a completed AI run. Choose an available hosted model, review the fixed prompt and manual inputs, publish and explicitly approve a run. AI executes once; needsReview stops before API calls.', definition: mining } });
    expect(saved.status(), await saved.text()).toBe(200); aiDraft = await saved.json() as ApiFlow;
    expect(aiDraft.status).toBe('DRAFT');
  }
  // An existing starter belongs to the user and may have been published since installation.
  expect(['DRAFT', 'PUBLISHED']).toContain(aiDraft.status);
  console.log('SAVED_VISUAL_DEMOS', JSON.stringify({ runs: proofs, aiDraft: { id: aiDraft.id, status: aiDraft.status, liveAiExecuted: false } }));
});
