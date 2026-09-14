import { expect, test, type Page } from '@playwright/test';
import type { ApiFlow, FlowDefinition, FlowRun, RunEvidence } from '../../src/features/api-flow/types';

function branchDefinition(): FlowDefinition {
  return {
    connectionId: 'banking-demo', inputs: { customerId: 'FROZEN-CUSTOMER-42', takeSelected: true }, generators: {}, maxRecords: 2,
    steps: [
      { key: 'choose', label: 'Choose route', type: 'CONDITION', condition: { left: '{{input.takeSelected}}', operator: 'EQUALS', right: true } },
      { key: 'selected', label: 'Create selected customer', type: 'HTTP', method: 'POST', path: '/customers', query: {}, body: { name: 'Fictional selected customer' }, expectedStatus: 201, assertions: [] },
      { key: 'other', label: 'Create other customer', type: 'HTTP', method: 'POST', path: '/customers', query: {}, body: { name: 'Fictional other customer' }, expectedStatus: 201, assertions: [] },
    ],
    output: { customerId: '{{input.customerId}}', selected: '{{steps.choose.result}}' },
    graph: {
      version: 1,
      edges: [
        { source: 'start', target: 'choose', port: 'next' },
        { source: 'choose', target: 'selected', port: 'true' },
        { source: 'choose', target: 'other', port: 'false' },
        { source: 'selected', target: 'output', port: 'next' },
        { source: 'other', target: 'output', port: 'next' },
      ],
      positions: { start: { x: 0, y: 170 }, choose: { x: 300, y: 170 }, selected: { x: 600, y: 30 }, other: { x: 600, y: 320 }, output: { x: 900, y: 170 } },
    },
  };
}

function reviewDefinition(): FlowDefinition {
  return {
    connectionId: 'banking-demo', inputs: { requirement: 'Find records for an unspecified banking product.' }, generators: {}, maxRecords: 1,
    steps: [
      { key: 'analyze', label: 'Analyze requirement', type: 'AI_TASK', providerId: 'local-fixture', model: 'local-test-model', prompt: 'Request review when the product is ambiguous.', input: { requirement: '{{input.requirement}}' }, responseFields: { needsReview: 'boolean', reason: 'string' } },
      { key: 'fetch', label: 'Fetch banking records', type: 'HTTP', method: 'GET', path: '/cards', query: {}, body: null, expectedStatus: 200, assertions: [] },
    ],
    output: { product: '{{steps.fetch.product}}' },
    graph: {
      version: 1,
      edges: [{ source: 'start', target: 'analyze', port: 'next' }, { source: 'analyze', target: 'fetch', port: 'next' }, { source: 'fetch', target: 'output', port: 'next' }],
      positions: { start: { x: 0, y: 100 }, analyze: { x: 300, y: 100 }, fetch: { x: 600, y: 100 }, output: { x: 900, y: 100 } },
    },
  };
}

function branchEvents(completed: boolean): RunEvidence[] {
  return Array.from({ length: completed ? 2 : 1 }, (_, recordIndex): RunEvidence[] => [
    { recordIndex, stepKey: 'choose', label: 'Choose route', type: 'CONDITION', status: 'PASSED', durationMs: 3, attempt: 1, port: 'true', branch: 'true', response: { result: true, port: 'true' } },
    { recordIndex, stepKey: 'selected', label: 'Create selected customer', type: 'HTTP', status: completed ? 'PASSED' : 'SENDING', durationMs: completed ? 18 : 0, attempt: 1, httpStatus: completed ? 201 : undefined, response: completed ? { id: `DEMO-CUSTOMER-${recordIndex + 1}` } : null },
  ]).flat();
}

async function mockExecution(page: Page, review = false) {
  const frozen = review ? reviewDefinition() : branchDefinition();
  const latest = structuredClone(frozen);
  latest.steps.forEach((step) => { step.label = `Later draft ${step.key}`; });
  const flow: ApiFlow = {
    id: 'visual-execution', name: 'Visual execution fixture', description: 'Fictional mocked execution evidence', kind: 'GENERATE',
    version: 2, publishedVersion: 2, status: 'PUBLISHED', editable: true,
    createdAt: '2026-09-09T12:00:00Z', updatedAt: '2026-09-09T15:00:00Z', definition: latest,
  };
  const run: FlowRun = {
    id: 'visual-run-1', flowId: flow.id, flowName: flow.name, flowVersion: 1, kind: 'GENERATE',
    status: review ? 'NEEDS_REVIEW' : 'RUNNING', count: review ? 1 : 2, completedRecords: 0,
    inputs: structuredClone(frozen.inputs), createdAt: '2026-09-09T14:00:00Z', approvedBy: 'fixture-checker',
    outputAvailable: false, demo: true, definition: frozen, rows: [],
    message: review ? 'AI preparation requires human review before application calls.' : 'Executing the frozen selected route.',
    steps: review ? [{ recordIndex: -2, stepKey: 'analyze', label: 'Analyze requirement', type: 'AI_TASK', status: 'PASSED', durationMs: 25, attempt: 1, response: { needsReview: true, reason: 'Clarify the banking product before calling the API.' } }] : branchEvents(false),
  };
  const mutations: string[] = [];
  await page.route('**/api/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    const send = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    if (path.startsWith('/api/api-flows') && route.request().method() !== 'GET') mutations.push(path);
    if (path === '/api/auth/me') return send({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Fixture Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] } });
    if (path === '/api/api-flows/connections') return send([{ id: 'banking-demo', label: 'Isolated banking demo API', baseUrl: 'http://127.0.0.1:19120', demo: true, ready: true }]);
    if (path === '/api/api-flows/ai-models') return send({ models: [{ providerId: 'local-fixture', model: 'local-test-model', label: 'Local test model', mode: 'LOCAL', available: true }], maxCallsPerRun: 5 });
    if (path === '/api/api-flows') return send([flow]);
    if (path === `/api/api-flows/${flow.id}/runs`) return send([run]);
    if (path === `/api/api-flows/runs/${run.id}`) return send(run);
    if (path === `/api/api-flows/${flow.id}`) return send(flow);
    return send([]);
  });
  await page.setViewportSize({ width: 1640, height: 1120 });
  await page.goto(`/flow-studio?flowId=${flow.id}`);
  await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
  await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
  await expect(page.getByRole('tab', { name: 'Visual run', exact: true })).toHaveAttribute('aria-selected', 'true');
  return {
    mutations,
    pending() { run.status = 'PENDING_APPROVAL'; run.steps = []; run.message = ''; run.count = 50; },
    complete() {
      run.status = 'COMPLETED'; run.completedRecords = 2; run.steps = branchEvents(true); run.outputAvailable = true;
      run.rows = [{ customerId: 'FROZEN-CUSTOMER-42', selected: true }, { customerId: 'FROZEN-CUSTOMER-43', selected: true }];
      run.message = 'Both records completed on the selected branch.';
    },
  };
}

test('visual run follows frozen active nodes and completed branch counts, with Start and Output inspection', async ({ page }) => {
  const state = await mockExecution(page);
  const canvas = page.locator('.api-flow-live-canvas');
  const selected = canvas.locator('.api-flow-graph-node[data-node-key="selected"]');
  const other = canvas.locator('.api-flow-graph-node[data-node-key="other"]');
  await expect(canvas.getByRole('status', { name: 'Live execution status' })).toContainText('Running: Create selected customer');
  await expect(page.getByRole('button', { name: 'Follow execution', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await expect(selected).toHaveClass(/is-executing/);
  await expect(selected.getByLabel('Node is executing', { exact: true })).toBeVisible();
  await expect(selected).toContainText('1 active');
  await expect(other).toContainText('Waiting for execution');
  await expect(canvas.getByRole('button', { name: 'Inspect node Later draft selected', exact: true })).toHaveCount(0);

  state.complete();
  // The selected running record refreshes automatically; no manual Refresh required.
  await expect(canvas.getByRole('status', { name: 'Live execution status' })).toContainText('Recorded execution path');
  await expect(selected).not.toHaveClass(/is-executing/);
  await expect(selected).toContainText('2 passed');
  await expect(other).toContainText('No recorded execution');
  await expect(other.locator('.api-flow-node-evidence')).toHaveCount(0);
  await expect(canvas.locator('.react-flow__edge[data-id="choose:true:selected"]')).toHaveAttribute('aria-label', /2 recorded traversals/);
  const unchosen = canvas.locator('.react-flow__edge[data-id="choose:false:other"]');
  await expect(unchosen).toHaveAttribute('aria-label', /0 recorded traversals/);
  await expect(unchosen.locator('.react-flow__edge-path')).toHaveCSS('stroke', 'rgb(195, 205, 217)');
  await expect(canvas.locator('.react-flow__edge[data-id="other:next:output"]')).toHaveAttribute('aria-label', /0 recorded traversals/);

  await canvas.getByRole('button', { name: 'Inspect node Start', exact: true }).click();
  await expect(page.getByRole('tab', { name: 'Frozen inputs', exact: true })).toHaveAttribute('aria-selected', 'true');
  await expect(page.locator('.api-flow-json-preview')).toContainText('FROZEN-CUSTOMER-42');
  await page.getByRole('tab', { name: 'Visual run', exact: true }).click();
  await canvas.getByRole('button', { name: 'Find node', exact: true }).click();
  await page.getByRole('dialog', { name: 'Find a workflow node', exact: true })
    .getByRole('button', { name: 'Locate node Output', exact: true }).click();
  await canvas.getByRole('button', { name: 'Inspect node Output', exact: true }).click();
  await expect(page.getByRole('tab', { name: 'Output preview (2)', exact: true })).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByRole('cell', { name: 'FROZEN-CUSTOMER-43', exact: true })).toBeVisible();
  expect(state.mutations).toEqual([]);
});

test('passed AI evidence requesting human review remains amber and cannot paint downstream execution', async ({ page }) => {
  const state = await mockExecution(page, true);
  const canvas = page.locator('.api-flow-live-canvas');
  const ai = canvas.locator('.api-flow-graph-node[data-node-key="analyze"]');
  await expect(page.getByText('AI needs human review', { exact: true })).toBeVisible();
  await expect(ai).toHaveClass(/needs-review/);
  await expect(ai.getByText('Human review requested', { exact: true })).toBeVisible();
  await expect(ai).toHaveCSS('border-top-color', 'rgb(210, 151, 48)');
  await expect(ai.locator('.api-flow-node-evidence.is-review')).toBeVisible();
  const fetch = canvas.locator('.api-flow-graph-node[data-node-key="fetch"]');
  await expect(fetch).toContainText('No recorded execution');
  await expect(fetch.locator('.api-flow-node-evidence')).toHaveCount(0);
  await expect(canvas.locator('.react-flow__edge[data-id="analyze:next:fetch"]')).toHaveAttribute('aria-label', /0 recorded traversals/);
  await expect(canvas.locator('.react-flow__edge[data-id="analyze:next:fetch"] .react-flow__edge-path')).toHaveCSS('stroke', 'rgb(195, 205, 217)');
  await expect(canvas.locator('.react-flow__edge[data-id="fetch:next:output"]')).toHaveAttribute('aria-label', /0 recorded traversals/);
  await expect(page.locator('.api-flow-runs').getByRole('button', { name: /^(Resume|Retry|Launch approved run|Download)/i })).toHaveCount(0);

  await page.getByRole('tab', { name: 'Request timeline (1)', exact: true }).click();
  const evidence = page.locator('.api-flow-evidence').filter({ has: page.locator('summary').filter({ hasText: 'Run preparation' }) });
  await evidence.locator('summary').click();
  await expect(evidence).toContainText('passed');
  await expect(evidence.locator('pre')).toContainText('"needsReview": true');
  await expect(evidence.locator('pre')).toContainText('Clarify the banking product before calling the API.');
  expect(state.mutations).toEqual([]);
});

test('run workspace keeps pending approval and the canvas visible without outer scrolling', async ({ page }, testInfo) => {
  const state = await mockExecution(page);
  state.pending();
  await page.getByRole('button', { name: 'Refresh runs', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Approve run', exact: true })).toBeVisible();
  for (const viewport of [{ width: 1600, height: 900 }, { width: 1280, height: 800 }]) {
    await page.setViewportSize(viewport);
    const stage = page.locator('.api-flow-live-canvas .api-flow-canvas-stage');
    await expect.poll(async () => (await stage.boundingBox())?.height || 0).toBeGreaterThan(390);
    const rect = await stage.boundingBox();
    expect(rect!.y + rect!.height).toBeLessThanOrEqual(viewport.height + 1);
    await expect.poll(async () => {
      const area = await stage.boundingBox();
      const boxes = await page.locator('.api-flow-live-canvas .react-flow__node').evaluateAll(nodes => nodes.map(node => { const box = node.getBoundingClientRect(); return { top: box.top, bottom: box.bottom, left: box.left, right: box.right }; }));
      return !!area && boxes.every(box => box.top >= area.y && box.bottom <= area.y + area.height && box.left >= area.x && box.right <= area.x + area.width);
    }).toBe(true);
    const scroll = await page.locator('.api-flow-runs').evaluate(element => ({ height: element.clientHeight, content: element.scrollHeight }));
    expect(scroll.content).toBeLessThanOrEqual(scroll.height + 1);
  }
  await expect(page.getByRole('complementary', { name: 'Run history', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Run history (1)', exact: true }).click();
  await expect(page.getByRole('complementary', { name: 'Run history', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Close run history', exact: true }).click();
  await page.getByRole('button', { name: 'Run details', exact: true }).click();
  await expect(page.getByRole('dialog', { name: 'Run details', exact: true })).toContainText('visual-run-1');
  await page.keyboard.press('Escape');
  await expect(page.locator('.api-flow-live-canvas').getByRole('status', { name: 'Live execution status' })).toContainText('Awaiting approval');
  await expect(page.locator('.api-flow-live-canvas .is-executing')).toHaveCount(0);
  await page.screenshot({ path: testInfo.outputPath('compact-api-run-pending.png') });
  expect(state.mutations).toEqual([]);
});
