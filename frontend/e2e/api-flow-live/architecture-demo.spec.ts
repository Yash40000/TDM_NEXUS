import { expect, test } from '@playwright/test';

test('portable architecture API demo remains browsable with completed runs', async ({ page }, testInfo) => {
  test.skip(process.env.FORGETDM_RUN_LIVE_ARCHITECTURE_DEMO !== 'true', 'Install and run the portable demo first; live opt-in required.');
  const password = process.env.FORGETDM_E2E_PASSWORD;
  expect(password).toBeTruthy();
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.setViewportSize({ width: 1500, height: 980 });
  const login = await page.request.post('/api/auth/login', { data: { username: process.env.FORGETDM_E2E_USERNAME || 'admin', password } });
  expect(login.status()).toBe(200);
  const flows = await (await page.request.get('/api/api-flows')).json();
  const demos = flows.filter((flow: { definition: { connectionId?: string } }) => flow.definition?.connectionId === 'architecture-banking-demo');
  expect(demos.length).toBeGreaterThanOrEqual(2);
  for (const kind of ['GENERATE', 'MINE']) {
    const flow = demos.find((item: { kind: string; definition: { inputs?: { status?: string } } }) => item.kind === kind && (kind !== 'MINE' || item.definition.inputs?.status === 'FAILED'));
    expect(flow.entityId).toBeTruthy();
    const runs = await (await page.request.get(`/api/api-flows/${flow.id}/runs`)).json();
    expect(runs.some((run: { status: string; completedRecords: number }) => run.status === 'COMPLETED' && run.completedRecords === (kind === 'GENERATE' ? 3 : 50))).toBeTruthy();
    await page.goto(`/flow-studio?flowId=${flow.id}`);
    await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
    await expect(page.getByRole('link', { name: `Entity #${flow.entityId}`, exact: true })).toBeVisible();
    await expect(page.getByRole('region', { name: 'Visual flow builder', exact: true }).first().locator('.react-flow__node')).toHaveCount(flow.definition.steps.length + 2);
    await page.getByRole('button', { name: 'Fit workflow canvas', exact: true }).click();
    await page.screenshot({ path: testInfo.outputPath(`${kind.toLowerCase()}-architecture-api-flow.png`) });
    await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
    const stage = page.locator('.api-flow-live-canvas .api-flow-canvas-stage');
    await expect.poll(async () => (await stage.boundingBox())?.height || 0).toBeGreaterThan(400);
    await expect(page.getByRole('button', { name: 'Run details', exact: true })).toBeVisible();
    await page.screenshot({ path: testInfo.outputPath(`${kind.toLowerCase()}-compact-run-workspace.png`) });
  }
  await page.goto(`/entity-architecture?entityId=${demos[0].entityId}`);
  await expect(page.getByRole('heading', { name: 'Entity Architecture', exact: true })).toBeVisible();
  // One governed-entity node, one application group and three physical table nodes.
  await expect(page.locator('.react-flow__node')).toHaveCount(5);
  for (const table of ['api_flow_demo_customer', 'api_flow_demo_account', 'api_flow_demo_card']) {
    await expect(page.locator('.react-flow__node').filter({ hasText: table }).first()).toBeVisible();
  }
  await page.screenshot({ path: testInfo.outputPath('published-demo-architecture.png') });
  expect(errors).toEqual([]);
  await page.request.post('/api/auth/logout');
});

test('saved architecture agent demo shows native tools and a session-key launch without executing', async ({ page }, testInfo) => {
  test.skip(process.env.FORGETDM_RUN_LIVE_ARCHITECTURE_DEMO !== 'true', 'Explicit live demo inspection required');
  const errors: string[] = []; page.on('pageerror', error => errors.push(error.message));
  const login = await page.request.post('/api/auth/login', { data: { username: process.env.FORGETDM_E2E_USERNAME || 'admin', password: process.env.FORGETDM_E2E_PASSWORD } });
  expect(login.status()).toBe(200);
  const flows = await (await page.request.get('/api/api-flows')).json();
  const flow = flows.find((item: { name: string; kind: string }) => item.kind === 'AGENT' && item.name.startsWith('Architecture agent demo - discover and run saved extracts'));
  expect(flow).toBeTruthy(); expect(flow.status).toBe('PUBLISHED');
  expect(flow.entityId).toBeNull(); // Runtime discovers permitted architectures, rather than a fixed toolbar link.
  expect(flow.definition.resources.filter((resource: { kind: string }) => resource.kind === 'SAVED_FLOW_TOOL')[0].config.flowIds).toHaveLength(2);
  await page.setViewportSize({ width: 1500, height: 980 });
  await page.goto(`/agent-studio?flowId=${flow.id}`);
  await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Fit workflow canvas', exact: true }).click();
  await expect(page.locator('.react-flow__node[data-id="find_architecture"]')).toContainText('Find Entity Architecture');
  await expect(page.locator('.react-flow__node[data-id="run_saved_flow"]')).toContainText('Run Saved Flow');
  await page.screenshot({ path: testInfo.outputPath('architecture-agent-demo.png') });
  await page.locator('.react-flow__node[data-id="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  await expect(page.getByLabel(/API key/i).first()).toBeVisible();
  expect(errors).toEqual([]);
  await page.request.post('/api/auth/logout');
});
