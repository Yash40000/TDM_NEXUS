import { expect, test, type Locator, type Page } from '@playwright/test';
import type { ApiFlow, FlowDraft } from '../../src/features/api-flow/types';

function graphFixture(withCondition = false): ApiFlow {
  const flow: ApiFlow = {
    id: 'graph-interaction', name: 'Visual banking workflow', description: 'Saved graph interaction fixture', kind: 'GENERATE',
    version: 1, status: 'DRAFT', editable: true, createdAt: '2026-09-09T16:00:00Z', updatedAt: '2026-09-09T16:00:00Z',
    definition: {
      connectionId: 'banking-demo', inputs: { customerId: 'customer-fixture' }, generators: {}, maxRecords: 100,
      steps: [{ key: 'fetch', label: 'Fetch customer', method: 'GET', path: '/customers/{{input.customerId}}', query: {}, body: null, expectedStatus: 200, assertions: [] }],
      output: { customerId: '{{steps.fetch.id}}' }
    }
  };
  if (withCondition) {
    flow.definition.steps.push(
      { key: 'eligible', label: 'Check eligibility', type: 'CONDITION', condition: { left: true, operator: 'EQUALS', right: true } },
      { key: 'review', label: 'Mark for review', type: 'MAP', values: { needsReview: true } }
    );
    flow.definition.graph = {
      version: 1,
      edges: [
        { source: 'start', target: 'fetch', port: 'next' },
        { source: 'fetch', target: 'eligible', port: 'next' },
        { source: 'eligible', target: 'output', port: 'true' },
        { source: 'eligible', target: 'output', port: 'false' },
        { source: 'review', target: 'output', port: 'next' }
      ], positions: {}
    };
  }
  return flow;
}

async function mockGraph(page: Page, withCondition = false, viewport = { width: 1540, height: 1080 }) {
  let flow = graphFixture(withCondition);
  const state = { saves: [] as FlowDraft[], listReads: 0 };
  await page.route('**/api/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    const send = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return send({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] } });
    if (path === '/api/api-flows/connections') return send([{ id: 'banking-demo', label: 'Isolated banking demo API', baseUrl: 'http://127.0.0.1:19120', demo: true, ready: true }]);
    if (path === '/api/api-flows/ai-models') return send({ models: [{ providerId: 'local-fixture', model: 'local-test-model', label: 'Local test model', mode: 'LOCAL', available: true }], maxCallsPerRun: 5 });
    if (path === '/api/api-flows' && route.request().method() === 'GET') { state.listReads += 1; return send([flow]); }
    if (path === '/api/api-flows' && route.request().method() === 'POST') {
      const body = route.request().postDataJSON() as FlowDraft;
      state.saves.push(structuredClone(body));
      flow = { ...flow, ...body, id: flow.id, version: flow.version + 1, status: 'DRAFT' };
      return send(flow);
    }
    if (path === '/api/api-flows/graph-interaction') return send(flow);
    return send([]);
  });
  await page.setViewportSize(viewport);
  await page.goto('/flow-studio?flowId=graph-interaction');
  await expect(page.getByRole('heading', { name: 'Visual banking workflow', exact: true })).toBeVisible();
  await expect(page.locator('.api-flow-graph-node[data-node-key="fetch"]')).toBeVisible();
  return state;
}

async function nodePosition(node: Locator) {
  return node.evaluate((element) => {
    const matrix = new DOMMatrixReadOnly(getComputedStyle(element).transform);
    return { x: matrix.m41, y: matrix.m42 };
  });
}

async function selectConnection(page: Page, source: string, target: string, port: 'Next' | 'True' | 'False') {
  await page.getByRole('button', { name: 'Connect nodes', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Connect workflow nodes', exact: true });
  await dialog.getByRole('textbox', { name: 'Source node', exact: true }).click();
  await page.getByRole('option', { name: source, exact: true }).click();
  await dialog.getByRole('radiogroup', { name: 'Source output port', exact: true }).getByText(port, { exact: true }).click();
  await expect(dialog.getByRole('radio', { name: port, exact: true })).toBeChecked();
  await dialog.getByRole('textbox', { name: 'Target node', exact: true }).click();
  await page.getByRole('option', { name: target, exact: true }).click();
  await dialog.getByRole('button', { name: 'Connect', exact: true }).click();
  return dialog;
}

test('canvas mount and viewport interactions stay clean; dragging persists model coordinates across reload', async ({ page }, testInfo) => {
  const state = await mockGraph(page);
  const node = page.locator('.react-flow__node[data-id="fetch"]');
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Save draft', exact: true })).toBeDisabled();
  expect(state.saves).toHaveLength(0);
  const original = await nodePosition(node);
  await node.locator('header').click();
  await page.getByRole('button', { name: 'Zoom in flow canvas', exact: true }).click();
  await page.getByRole('button', { name: 'Fit workflow canvas', exact: true }).click();
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);

  const header = node.locator('header');
  await expect(header).toBeVisible();
  await header.click({ trial: true });
  const box = await header.boundingBox();
  expect(box).not.toBeNull();
  const start = { x: box!.x + box!.width * 0.48, y: box!.y + box!.height * 0.55 };
  await page.mouse.move(start.x, start.y);
  await page.mouse.down();
  await page.mouse.move(start.x + 88, start.y + 67, { steps: 12 });
  await page.mouse.up();
  await expect(page.getByText('Unsaved changes', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  const saved = state.saves[0];
  expect(saved.version).toBe(1);
  const position = saved.definition.graph!.positions.fetch;
  expect(Math.abs(position.x - original.x) + Math.abs(position.y - original.y)).toBeGreaterThan(20);
  expect(saved.definition.graph?.edges).toEqual([{ source: 'start', target: 'fetch', port: 'next' }, { source: 'fetch', target: 'output', port: 'next' }]);
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
  await page.reload();
  await expect(page.locator('.api-flow-graph-node[data-node-key="fetch"]')).toBeVisible();
  await expect.poll(() => nodePosition(page.locator('.react-flow__node[data-id="fetch"]'))).toEqual(position);
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
  expect(state.saves).toHaveLength(1);
  await page.screenshot({ path: testInfo.outputPath('manual-node-position-restored.png'), fullPage: true });
});

test('accessible connections preserve true and false routing, reject cycles, and remove selected edges', async ({ page }, testInfo) => {
  const state = await mockGraph(page, true);
  await expect(page.getByText('1 unconnected', { exact: true })).toBeVisible();
  const linked = await selectConnection(page, 'Check eligibility · eligible', 'Mark for review · review', 'False');
  await expect(linked).not.toBeVisible();
  await expect(page.locator('.react-flow__edge[data-id="eligible:false:review"]')).toHaveCount(1);
  await expect(page.locator('.react-flow__edge[data-id="eligible:false:output"]')).toHaveCount(0);
  await expect(page.locator('.react-flow__edge[data-id="eligible:true:output"]')).toHaveCount(1);
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  expect(state.saves[0].definition.graph?.edges).toEqual(expect.arrayContaining([
    { source: 'eligible', target: 'review', port: 'false' },
    { source: 'eligible', target: 'output', port: 'true' },
    { source: 'review', target: 'output', port: 'next' }
  ]));
  const cycle = await selectConnection(page, 'Mark for review · review', 'Fetch customer · fetch', 'Next');
  await expect(cycle.getByText('This connection would create a cycle. Flow paths must move forward.', { exact: true })).toBeVisible();
  await cycle.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
  expect(state.saves).toHaveLength(1);

  await page.getByRole('button', { name: 'Fit workflow canvas', exact: true }).click();
  const edge = page.locator('.react-flow__edge[data-id="eligible:false:review"]');
  await expect(edge).toBeInViewport();
  await edge.focus();
  await edge.press('Enter');
  await expect(page.getByRole('button', { name: 'Remove connection', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Remove connection', exact: true }).click();
  await expect(edge).toHaveCount(0);
  await expect(page.getByText('Unsaved changes', { exact: true })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('branch-connection-edited.png'), fullPage: true });
});

test('reload never materializes a graph; adding an AI node inserts a persisted run prelude', async ({ page }) => {
  const state = await mockGraph(page);
  const reads = state.listReads;
  await page.reload();
  await expect(page.locator('.api-flow-graph-node[data-node-key="fetch"]')).toBeVisible();
  await expect.poll(() => state.listReads).toBeGreaterThan(reads);
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Save draft', exact: true })).toBeDisabled();
  expect(state.saves).toHaveLength(0);

  await page.getByRole('button', { name: 'Add node', exact: true }).click();
  await page.getByRole('textbox', { name: 'Search node types', exact: true }).fill('AI');
  await expect(page.getByRole('button', { name: 'Add AI task node', exact: true })).toHaveCount(1);
  await expect(page.getByRole('button', { name: 'Add HTTP request node', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Add AI task node', exact: true }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.locator('.react-flow__edge[data-id="start:next:analyzeRequirement"]')).toHaveCount(1);
  await expect(page.locator('.react-flow__edge[data-id="analyzeRequirement:next:fetch"]')).toHaveCount(1);
  await expect(page.locator('.react-flow__edge[data-id="fetch:next:output"]')).toHaveCount(1);
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  expect(state.saves[0].definition.inputs).toEqual({ customerId: 'customer-fixture', requirement: '' });
  expect(state.saves[0].definition.steps.find((step) => step.type === 'AI_TASK')).toMatchObject({ key: 'analyzeRequirement', providerId: '', model: '', input: { requirement: '{{input.requirement}}' } });
  expect(state.saves[0].definition.graph?.edges).toEqual(expect.arrayContaining([{ source: 'start', target: 'analyzeRequirement', port: 'next' }, { source: 'analyzeRequirement', target: 'fetch', port: 'next' }]));
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
});

test('Find node reveals the selected node below the page fold without modifying its position', async ({ page }) => {
  const state = await mockGraph(page, true, { width: 1280, height: 720 });
  const node = page.locator('.react-flow__node[data-id="eligible"]');
  const original = await nodePosition(node);
  await page.getByRole('button', { name: 'Find node', exact: true }).click();
  const finder = page.getByRole('dialog', { name: 'Find a workflow node', exact: true });
  await finder.getByRole('textbox', { name: 'Search workflow nodes', exact: true }).fill('eligibility');
  await finder.getByRole('button', { name: 'Locate node Check eligibility', exact: true }).click();
  await expect(finder).not.toBeVisible();
  await expect(node).toBeInViewport({ ratio: 0.95 });
  await expect(node).toHaveClass(/selected/);
  expect(await nodePosition(node)).toEqual(original);
  await expect(page.getByText('Unsaved changes', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Save draft', exact: true })).toBeDisabled();
  expect(state.saves).toHaveLength(0);
});
