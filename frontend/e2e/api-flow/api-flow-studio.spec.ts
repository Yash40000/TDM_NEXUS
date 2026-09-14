import { expect, test, type Page } from '@playwright/test';
import type { ApiFlow, FlowRun } from '../../src/features/api-flow/types';

async function openNode(page: Page, label: string, readOnly = false) {
  const canvas = page.getByRole('region', { name: 'Visual flow builder', exact: true });
  await canvas.getByRole('button', { name: 'Find node', exact: true }).click();
  const finder = page.getByRole('dialog', { name: 'Find a workflow node', exact: true });
  await finder.getByRole('textbox', { name: 'Search workflow nodes', exact: true }).fill(label);
  await finder.getByRole('button', { name: `Locate node ${label}`, exact: true }).click();
  await expect(finder).not.toBeVisible();
  // The selected-node action stays available even when the canvas is zoomed in.
  await canvas.getByRole('button', { name: `${readOnly ? 'Inspect' : 'Configure'} node`, exact: true }).click();
}

const architectureFixtures = [
  { entityId: 41, name: 'Retail Banking 360', description: 'Customer, account and card services', domain: 'Banking', status: 'PUBLISHED', currentVersionNo: 3, publishedVersionNo: 3, applicationCount: 2, tableCount: 10 },
  { entityId: 42, name: 'Claims draft', domain: 'Insurance', status: 'DRAFT', currentVersionNo: 1, publishedVersionNo: null, applicationCount: 1, tableCount: 4 }
];

test('architecture demo installer opens its linked flow without launching a run', async ({ page }) => {
  const state = await mockStudio(page, { empty: true });
  let installs = 0;
  const flow = { ...demoFlow(), entityId: 41, status: 'PUBLISHED' as const };
  await page.route('**/api/api-flows/demo/architecture', route => {
    installs++;
    return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ entityId: 41, flows: [flow] }) });
  });
  await page.route('**/api/entity-architectures', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(architectureFixtures) }));
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Architecture demo', exact: true }).click();
  await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
  await expect(page.getByText('Architecture-linked demos installed.', { exact: false })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Entity #41', exact: true })).toHaveAttribute('href', '/entity-architecture?entityId=41');
  expect(installs).toBe(1);
  expect(state.actions).not.toContain('request');
  expect(state.actions).not.toContain('launch');
});

test('architecture picker searches, links, persists and unlinks without editing the architecture', async ({ page }) => {
  const state = await mockStudio(page);
  const architectureWrites: string[] = [];
  await page.route('**/api/entity-architectures**', route => {
    if (route.request().method() !== 'GET') architectureWrites.push(route.request().method());
    return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(architectureFixtures) });
  });
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Link architecture', exact: true }).click();
  const settings = page.getByRole('dialog', { name: 'Edit flow settings', exact: true });
  await expect(settings.getByLabel('Linked entity ID (optional)')).toHaveCount(0);
  await settings.getByRole('button', { name: 'Browse Entity Architectures', exact: true }).click();
  const picker = page.getByRole('dialog', { name: 'Link an Entity Architecture', exact: true });
  await picker.getByRole('textbox', { name: 'Search saved architectures' }).fill('banking');
  await expect(picker.getByRole('button', { name: 'Link architecture Claims draft', exact: true })).toHaveCount(0);
  await picker.getByRole('button', { name: 'Link architecture Retail Banking 360', exact: true }).click();
  await expect(settings).toContainText('Published v3');
  await expect(settings.getByRole('link', { name: 'Open architecture', exact: true })).toHaveAttribute('href', '/entity-architecture?entityId=41');
  await settings.getByRole('button', { name: 'Apply settings', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies[0]).toMatchObject({ entityId: 41, definition: { connectionId: 'banking-demo' } });
  await page.reload();
  await page.getByRole('button', { name: 'Flow settings', exact: true }).click();
  await expect(settings).toContainText('Retail Banking 360');
  await settings.getByRole('button', { name: 'Unlink architecture', exact: true }).click();
  await settings.getByRole('button', { name: 'Apply settings', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies.at(-1)).toMatchObject({ entityId: null });
  expect(architectureWrites).toEqual([]);
});

test('architecture picker handles draft, empty and failed listings with retry', async ({ page }) => {
  await mockStudio(page);
  let mode = 'error';
  await page.route('**/api/entity-architectures', route => route.fulfill({ status: mode === 'error' ? 503 : 200, contentType: 'application/json', body: JSON.stringify(mode === 'error' ? { message: 'Unavailable' } : mode === 'empty' ? [] : architectureFixtures) }));
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Link architecture', exact: true }).click();
  await page.getByRole('button', { name: 'Browse Entity Architectures', exact: true }).click();
  const picker = page.getByRole('dialog', { name: 'Link an Entity Architecture', exact: true });
  await expect(picker).toContainText('Unable to load the list');
  mode = 'empty';
  await picker.getByRole('button', { name: 'Refresh list', exact: true }).click();
  await expect(picker).toContainText('No saved Entity Architectures are available');
  mode = 'rows';
  await picker.getByRole('button', { name: 'Refresh list', exact: true }).click();
  await picker.getByRole('textbox', { name: 'Search saved architectures' }).fill('does not exist');
  await expect(picker).toContainText('No architectures match your search');
  await picker.getByRole('textbox', { name: 'Search saved architectures' }).fill('claims');
  await picker.getByRole('button', { name: 'Link architecture Claims draft', exact: true }).click();
  await expect(page.getByRole('dialog', { name: 'Edit flow settings', exact: true })).toContainText('Draft · publish before running');
});

test('published API flow requires explicit edit before changing its architecture link', async ({ page }) => {
  await mockStudio(page, { published: true });
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Link architecture', exact: true }).click();
  const settings = page.getByRole('dialog', { name: 'Flow settings', exact: true });
  await expect(settings.getByRole('button', { name: 'Browse Entity Architectures', exact: true })).toBeDisabled();
  await expect(settings).toContainText('Choose Edit draft');
});

function demoFlow(kind: 'GENERATE' | 'MINE' = 'GENERATE'): ApiFlow {
  return {
    id: kind === 'GENERATE' ? 'create-banking' : 'mine-banking',
    name: kind === 'GENERATE' ? 'Create linked banking records' : 'Mine failed transactions',
    description: kind === 'GENERATE' ? 'Customer → Account → Card using isolated fixture APIs' : 'Find failed transactions and enrich customer and account details',
    kind, version: 1, status: 'DRAFT', createdAt: '2026-09-09T12:00:00Z', updatedAt: '2026-09-09T12:00:00Z', editable: true,
    definition: {
      connectionId: 'banking-demo', inputs: kind === 'GENERATE' ? { label: 'Bank demo' } : { status: 'FAILED', since: '2026-09-02T12:00:00Z' },
      generators: kind === 'GENERATE' ? { name: { function: 'FULL_NAME' } } : {}, maxRecords: 100,
      steps: kind === 'GENERATE' ? [
        { key: 'customer', label: 'Create customer', method: 'POST', path: '/customers', query: {}, body: { name: '{{generated.name}}' }, expectedStatus: 201, assertions: [] },
        { key: 'account', label: 'Open account', method: 'POST', path: '/accounts', query: {}, body: { customerId: '{{steps.customer.id}}' }, expectedStatus: 201, assertions: [{ path: 'customerId', equals: '{{steps.customer.id}}' }] },
        { key: 'card', label: 'Issue card', method: 'POST', path: '/cards', query: {}, body: { customerId: '{{steps.customer.id}}', accountId: '{{steps.account.id}}' }, expectedStatus: 201, assertions: [{ path: 'accountId', equals: '{{steps.account.id}}' }] }
      ] : [{ key: 'transactions', label: 'Find failed transactions', method: 'GET', path: '/transactions', query: { status: '{{input.status}}', since: '{{input.since}}' }, body: null, expectedStatus: 200, assertions: [], pagination: { itemsPath: 'items', nextCursorPath: 'nextCursor', cursorParam: 'cursor', pageSizeParam: 'limit', pageSize: 20, maxPages: 20, identityPath: 'id' } }],
      output: kind === 'GENERATE' ? { customerId: '{{steps.customer.id}}', accountId: '{{steps.account.id}}', cardId: '{{steps.card.id}}' } : { transactionId: '{{record.id}}' }
    }
  };
}

async function mockStudio(page: Page, options: { empty?: boolean; readOnly?: boolean; published?: boolean; failed?: boolean; conflict?: boolean; typed?: boolean; aiInputs?: boolean; miningAiPrefix?: boolean } = {}) {
  let definitions = options.empty ? [] : [demoFlow(), demoFlow('MINE')];
  if (options.published) definitions[0].status = 'PUBLISHED';
  if (options.aiInputs) definitions[0].definition.inputs.requirement = 'Create two fictional customer records.';
  if (options.miningAiPrefix) {
    const mining = definitions[1].definition;
    mining.inputs.requirement = 'Find existing failed records.';
    mining.steps.unshift({ key: 'analyze', label: 'Understand requirement', type: 'AI_TASK', providerId: 'local-fixture', model: 'fictional-model', prompt: 'Extract the requested intent and review flag.', input: { requirement: '{{input.requirement}}' }, responseFields: { intent: 'string', needsReview: 'boolean' } });
    mining.graph = { version: 1, positions: {}, edges: [
      { source: 'start', target: 'analyze', port: 'next' },
      { source: 'analyze', target: 'transactions', port: 'next' },
      { source: 'transactions', target: 'output', port: 'next' },
    ] };
  }
  if (options.typed) definitions[0].definition.steps.push(
    { key: 'mapFields', label: 'Map application fields', type: 'MAP', values: { score: 2, eligible: true, empty: null } },
    { key: 'checkScore', label: 'Check eligibility', type: 'CONDITION', condition: { left: '{{steps.mapFields.score}}', operator: 'GREATER_THAN', right: 1 } },
  );
  let runs: FlowRun[] = [];
  const actions: string[] = [];
  const savedBodies: unknown[] = [];
  await page.route('**/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return json({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: options.readOnly ? ['VIEWER'] : ['ADMIN'], permissions: options.readOnly ? ['datascope.read'] : ['admin.all'], groups: [] } });
    if (path === '/api/api-flows/ai-models') return json({ models: [
      { providerId: 'local-fixture', model: 'fictional-model', label: 'Fictional local model', mode: 'LOCAL', available: true },
      { providerId: 'hosted-fixture', model: 'unavailable-model', label: 'Unavailable hosted fixture', mode: 'HOSTED', available: false, reason: 'Not configured in this test' },
    ], maxCallsPerRun: 5 });
    if (path === '/api/api-flows/connections') return json([{ id: 'banking-demo', label: 'Isolated banking demo API', baseUrl: 'http://127.0.0.1:19120', demo: true, ready: true }]);
    if (path === '/api/api-flows/demo') { definitions = [demoFlow(), demoFlow('MINE')]; actions.push('demo'); return json({ flows: definitions }); }
    if (path === '/api/api-flows' && method === 'GET') return json(definitions);
    if (path === '/api/api-flows' && method === 'POST') {
      const body = route.request().postDataJSON(); savedBodies.push(body); actions.push('save');
      if (options.conflict) return json({ message: 'Flow changed; reload before saving' }, 409);
      const updated: ApiFlow = { ...definitions[0], ...body, version: body.version + 1, status: 'DRAFT' };
      definitions = [updated, ...definitions.filter((flow) => flow.id !== updated.id)]; return json(updated);
    }
    const validate = path.match(/^\/api\/api-flows\/([^/]+)\/validate$/);
    if (validate) { actions.push('validate'); return json({ valid: true, issues: [], capabilities: ['Sequential REST JSON'] }); }
    const publish = path.match(/^\/api\/api-flows\/([^/]+)\/publish$/);
    if (publish) { actions.push('publish'); const selected = definitions.find((flow) => flow.id === publish[1])!; selected.status = 'PUBLISHED'; selected.publishedVersion = selected.version; return json(selected); }
    const flowRuns = path.match(/^\/api\/api-flows\/([^/]+)\/runs$/);
    if (flowRuns) {
      if (method === 'GET') return json(runs.filter((run) => run.flowId === flowRuns[1]));
      actions.push('request'); const body = route.request().postDataJSON(); const flow = definitions.find((item) => item.id === flowRuns[1])!;
      const run: FlowRun = { id: 'run-demo-1', flowId: flow.id, flowName: flow.name, flowVersion: flow.version, kind: flow.kind, status: 'PENDING_APPROVAL', count: body.count, completedRecords: 0, inputs: body.inputs, createdAt: '2026-09-09T14:00:00Z', steps: [], rows: [], outputAvailable: false, demo: true, definition: structuredClone(flow.definition) };
      runs = [run]; return json(run);
    }
    const runRoute = path.match(/^\/api\/api-flows\/runs\/([^/]+)(?:\/(approve|launch|cancel|download))?$/);
    if (runRoute) {
      const run = runs.find((item) => item.id === runRoute[1]);
      if (!run) return json({ message: 'Run not found' }, 404);
      if (runRoute[2] === 'approve') { actions.push('approve'); run.status = 'APPROVED'; run.approvedBy = 'admin'; }
      if (runRoute[2] === 'launch') {
        actions.push('launch'); run.status = options.failed ? 'UNKNOWN_OUTCOME' : 'COMPLETED'; run.completedRecords = options.failed ? 0 : run.count; run.message = options.failed ? 'Response unavailable after a write request.' : 'All requested records completed.';
        run.rows = options.failed ? [] : Array.from({ length: run.count }, (_, index) => ({ customerId: `customer-${index + 1}`, accountId: `account-${index + 1}`, cardId: `card-${index + 1}` }));
        run.steps = [{ recordIndex: 0, stepKey: 'customer', label: 'Create customer', status: options.failed ? 'UNKNOWN_OUTCOME' : 'PASSED', httpStatus: options.failed ? undefined : 201, durationMs: 12, message: run.message, response: { id: 'customer-1' }, attempt: 1 }]; run.outputAvailable = !options.failed;
      }
      if (runRoute[2] === 'cancel') { actions.push('cancel'); run.status = 'CANCELLED'; }
      if (runRoute[2] === 'download') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(run.rows) });
      return json(run);
    }
    return json([]);
  });
  return { actions, savedBodies, setReadOnly: () => { options.readOnly = true; } };
}

test('saved demo publishes, freezes inputs, and requires separate approval and launch before output', async ({ page }, testInfo) => {
  const state = await mockStudio(page, { empty: true });
  await page.setViewportSize({ width: 1480, height: 1020 });
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Install banking demos', exact: true }).first().click();
  await expect(page.getByRole('heading', { name: 'Create linked banking records' })).toBeVisible();
  await expect(page.getByText('Isolated banking demo API', { exact: true }).first()).toBeVisible();
  await expect(page.locator('.api-flow-visual-actions').getByRole('button', { name: 'Run / Test', exact: true })).toBeDisabled();
  await openNode(page, 'Open account');
  await expect(page.getByLabel('customerId value', { exact: true })).toHaveValue('{{steps.customer.id}}');
  await expect(page.getByLabel('Request body (JSON)')).toHaveCount(0);
  await page.getByLabel('Request path', { exact: true }).fill('/accounts');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Validate', exact: true })).toBeDisabled();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies[0]).toMatchObject({ id: 'create-banking', version: 1 });
  await page.getByRole('button', { name: 'Validate', exact: true }).click();
  await page.getByRole('button', { name: 'Publish', exact: true }).click();
  await page.screenshot({ path: testInfo.outputPath('published-banking-flow.png'), fullPage: true });
  await page.locator('.api-flow-visual-actions').getByRole('button', { name: 'Run / Test', exact: true }).click();
  await page.getByLabel('Requested records', { exact: true }).fill('3');
  await page.getByLabel('label value', { exact: true }).fill('approved banking fixture');
  await page.getByRole('button', { name: 'Submit for approval', exact: true }).click();
  expect(state.actions).toEqual(['demo', 'save', 'validate', 'publish', 'request']);
  await expect(page.getByRole('button', { name: 'Launch approved run', exact: true })).toHaveCount(0);
  await page.getByRole('tab', { name: 'Frozen inputs', exact: true }).click();
  await expect(page.locator('.api-flow-json-preview')).toContainText('approved banking fixture');
  await page.getByRole('button', { name: 'Approve run', exact: true }).click();
  expect(state.actions.at(-1)).toBe('approve');
  await page.getByRole('button', { name: 'Launch approved run', exact: true }).click();
  await expect(page.getByText('All requested records completed.', { exact: true }).first()).toBeVisible();
  await page.getByRole('tab', { name: 'Request timeline (1)', exact: true }).click();
  await expect(page.getByText(/Record 1.*customer.*attempt 1/)).toBeVisible();
  await page.getByRole('tab', { name: 'Output preview (3)', exact: true }).click();
  await expect(page.getByRole('cell', { name: 'customer-1', exact: true })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'account-1', exact: true })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'card-1', exact: true })).toBeVisible();
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download JSON', exact: true }).click();
  await expect((await download).suggestedFilename()).toMatch(/\.json$/);
  await page.screenshot({ path: testInfo.outputPath('completed-linked-output.png'), fullPage: true });
  await page.reload();
  await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
  await expect(page.getByText('All requested records completed.', { exact: true }).first()).toBeVisible();
});

test('search opens the mining definition and no-match search is visible without overflow', async ({ page }, testInfo) => {
  await mockStudio(page);
  await page.setViewportSize({ width: 900, height: 900 });
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: /^Saved flows/ }).click();
  await page.getByRole('textbox', { name: 'Search saved API flows', exact: true }).fill('failed');
  await expect(page.locator('.api-flow-library-item')).toHaveCount(1);
  await page.getByRole('button', { name: 'Open flow Mine failed transactions', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Mine failed transactions' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Visual flow builder' })).toBeVisible();
  await openNode(page, 'Find failed transactions');
  await expect(page.getByLabel('since value', { exact: true })).toHaveValue('{{input.since}}');
  await expect(page.getByLabel('Read multiple pages (mining flows)', { exact: true })).toBeChecked();
  await expect(page.getByLabel('Unique record ID field', { exact: true })).toHaveValue('id');
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: /^Saved flows/ }).click();
  await page.getByRole('textbox', { name: 'Search saved API flows', exact: true }).fill('not-a-flow');
  await expect(page.getByText('No saved flows match your search.')).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(1);
  await page.screenshot({ path: testInfo.outputPath('mining-flow-900px.png'), fullPage: true });
});

test('read-only principals can inspect mappings but cannot edit, publish, install, or run', async ({ page }) => {
  await mockStudio(page, { readOnly: true });
  await page.goto('/flow-studio');
  await expect(page.getByText('Read-only flow', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Install banking demos' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'New flow', exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Publish', exact: true })).toHaveCount(0);
  await expect(page.locator('.api-flow-visual-actions').getByRole('button', { name: 'Run / Test', exact: true })).toBeDisabled();
  await openNode(page, 'Open account', true);
  await expect(page.getByLabel('customerId value', { exact: true })).toHaveAttribute('readonly', '');
  await expect(page.getByRole('button', { name: 'Insert binding for customerId value', exact: true })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Apply node' })).toHaveCount(0);
});

test('save conflict preserves the local draft and invalid JSON remains in the request editor', async ({ page }) => {
  await mockStudio(page, { conflict: true });
  await page.goto('/flow-studio');
  await openNode(page, 'Open account');
  const bodySection = page.locator('.flow-field-section').filter({ has: page.getByText('Request body', { exact: true }) });
  await bodySection.getByRole('radiogroup', { name: 'Request body editor mode', exact: true }).locator('label').filter({ hasText: /^Advanced JSON$/ }).click();
  await page.getByLabel('Request body (JSON)').fill('{');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await expect(page.getByText('Unable to apply node', { exact: true })).toBeVisible();
  await expect(page.getByLabel('Request body (JSON)')).toHaveValue('{');
  await page.getByLabel('Request body (JSON)').fill('{"customerId":"{{steps.customer.id}}"}');
  await page.getByLabel('Node label', { exact: true }).fill('Open reviewed account');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect(page.getByText('Flow changed; reload before saving', { exact: true })).toBeVisible();
  await expect(page.getByText('Unsaved changes', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Configure node Open reviewed account' })).toBeVisible();
  await page.getByRole('button', { name: /^Saved flows/ }).click();
  await page.getByRole('button', { name: 'Open flow Mine failed transactions' }).click();
  await expect(page.getByRole('dialog', { name: 'Discard unsaved flow changes?' })).toBeVisible();
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Create linked banking records' })).toBeVisible();
});

test('uncertain writes require reconciliation and never expose resume or download', async ({ page }) => {
  await mockStudio(page, { published: true, failed: true });
  await page.goto('/flow-studio');
  await page.locator('.api-flow-visual-actions').getByRole('button', { name: 'Run / Test', exact: true }).click();
  await page.getByRole('button', { name: 'Submit for approval', exact: true }).click();
  await page.getByRole('button', { name: 'Approve run', exact: true }).click();
  await page.getByRole('button', { name: 'Launch approved run', exact: true }).click();
  await expect(page.getByText('Reconciliation required', { exact: true })).toBeVisible();
  await expect(page.locator('.api-flow-runs').getByRole('button', { name: /resume|retry|download/i })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Launch approved run', exact: true })).toHaveCount(0);
});

test('AI task editor uses mocked model choices and explicit inputs without calling a model', async ({ page }) => {
  const state = await mockStudio(page, { aiInputs: true });
  await page.setViewportSize({ width: 1480, height: 1020 });
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Add node', exact: true }).click();
  await page.getByRole('button', { name: 'Add AI task node', exact: true }).click();
  await expect(page.getByText('A bounded AI task', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await expect(page.getByText('Choose an AI provider and model.', { exact: true })).toBeVisible();
  await page.getByRole('textbox', { name: 'AI provider', exact: true }).click();
  await page.getByRole('option', { name: 'local-fixture', exact: true }).click();
  await page.getByRole('textbox', { name: 'AI model', exact: true }).click();
  await page.getByRole('option', { name: 'Fictional local model · Local', exact: true }).click();
  await page.getByLabel('Task instructions', { exact: true }).fill('Read the fictional requirement and return its intent, confidence, and review flag.');
  await page.getByRole('button', { name: 'Insert binding for requirement value', exact: true }).click();
  await expect(page.locator('.flow-binding-option').filter({ hasText: 'input.requirement' })).toBeVisible();
  await expect(page.locator('.flow-binding-option').filter({ hasText: 'steps.' })).toHaveCount(0);
  await expect(page.locator('.flow-binding-option').filter({ hasText: 'generated.' })).toHaveCount(0);
  await page.locator('.flow-binding-option').filter({ hasText: 'input.requirement' }).click();
  await expect(page.getByLabel('requirement value', { exact: true })).toHaveValue('{{input.requirement}}');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies[0]).toMatchObject({ definition: { steps: expect.arrayContaining([
    expect.objectContaining({ type: 'AI_TASK', providerId: 'local-fixture', model: 'fictional-model', input: { requirement: '{{input.requirement}}' }, responseFields: { intent: 'string', confidence: 'number', needsReview: 'boolean' } }),
  ]) } });
  expect(state.actions).toEqual(['save']);
  // The AI node is appended in storage, but executes before this HTTP node in the graph.
  await openNode(page, 'Create customer');
  await page.getByRole('button', { name: 'Insert binding for name value', exact: true }).click();
  await page.getByLabel('Search available data fields', { exact: true }).fill('analyzeRequirement.intent');
  await expect(page.locator('.flow-binding-option').filter({ hasText: 'steps.analyzeRequirement.intent' })).toBeVisible();
});

test('mapping and condition forms preserve typed values and become read-only for viewers', async ({ page }) => {
  const state = await mockStudio(page, { typed: true });
  await page.setViewportSize({ width: 1480, height: 1020 });
  await page.goto('/flow-studio');
  await openNode(page, 'Map application fields');
  await expect(page.getByLabel('Mapped fields (JSON)')).toHaveCount(0);
  await page.getByLabel('score value', { exact: true }).fill('3.5');
  await page.getByRole('textbox', { name: 'eligible value', exact: true }).click();
  await page.getByRole('option', { name: 'false', exact: true }).click();
  await expect(page.getByLabel('empty value', { exact: true })).toHaveValue('null');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await openNode(page, 'Check eligibility');
  await expect(page.getByLabel('Left value', { exact: true })).toHaveValue('{{steps.mapFields.score}}');
  await page.getByRole('textbox', { name: 'Condition', exact: true }).click();
  await page.getByRole('option', { name: 'Is less than', exact: true }).click();
  await page.getByLabel('Right value', { exact: true }).fill('10');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies[0]).toMatchObject({ definition: { steps: expect.arrayContaining([
    expect.objectContaining({ type: 'MAP', values: { score: 3.5, eligible: false, empty: null } }),
    expect.objectContaining({ type: 'CONDITION', condition: { left: '{{steps.mapFields.score}}', operator: 'LESS_THAN', right: 10 } }),
  ]) } });
  state.setReadOnly();
  await page.reload();
  await openNode(page, 'Map application fields', true);
  await expect(page.getByLabel('score value', { exact: true })).toHaveAttribute('readonly', '');
  await expect(page.getByRole('textbox', { name: 'eligible value', exact: true })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Apply node', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Close node', exact: true }).click();
  await openNode(page, 'Check eligibility', true);
  await expect(page.getByRole('textbox', { name: 'Condition', exact: true })).toBeDisabled();
  await expect(page.getByLabel('Right value', { exact: true })).toHaveAttribute('readonly', '');
  expect(state.actions).toEqual(['save']);
});

test('pagination remains editable on the first GET node after AI preparation', async ({ page }) => {
  const state = await mockStudio(page, { miningAiPrefix: true });
  await page.setViewportSize({ width: 1480, height: 1020 });
  await page.goto('/flow-studio?flowId=mine-banking');
  await openNode(page, 'Find failed transactions');
  await expect(page.getByLabel('Read multiple pages (mining flows)', { exact: true })).toBeChecked();
  await expect(page.getByLabel('Unique record ID field', { exact: true })).toHaveValue('id');
  await page.getByLabel('Records per page', { exact: true }).fill('25');
  await page.getByLabel('Node label', { exact: true }).fill('Find failed records after AI');
  await page.getByRole('button', { name: 'Apply node', exact: true }).click();
  await expect(page.getByText('Unable to apply node', { exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies[0]).toMatchObject({ id: 'mine-banking', definition: { steps: expect.arrayContaining([
    expect.objectContaining({ key: 'transactions', label: 'Find failed records after AI', pagination: expect.objectContaining({ pageSize: 25, identityPath: 'id' }) }),
  ]) } });
  expect(state.actions).toEqual(['save']);
});
