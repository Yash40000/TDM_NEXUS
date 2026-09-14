import { expect, test, type Page } from '@playwright/test';
import type { AiAgentFlowStep, ApiFlow, FlowDraft, FlowRun } from '../../src/features/api-flow/types';

const fixtureAgent = (): AiAgentFlowStep => ({ key: 'agent', label: 'Support agent', type: 'AI_AGENT', providerId: 'groq', model: 'fixture-model-id', prompt: 'Answer the supplied message. Ask for review when uncertain.', input: { message: '{{input.message}}' }, responseFields: { answer: 'string', needsReview: 'boolean' }, maxIterations: 4, allowWrites: false, tools: [] });

test('typed capability nodes persist and live chat runs without JSON input', async ({ page }, testInfo) => {
  const errors: string[] = []; page.on('pageerror', error => errors.push(error.message));
  const state = await mockAgent(page, false, false, undefined, true, '/agent-studio');
  await page.getByRole('button', { name: 'Edit draft', exact: true }).click();
  await page.getByRole('button', { name: 'Add memory to Support agent', exact: true }).click();
  const browser = page.getByRole('dialog', { name: 'Add a workflow node' });
  await expect(browser).toContainText('Connects to Support agent');
  await expect(browser.getByRole('button', { name: 'Add Chat model node', exact: true })).toHaveCount(0);
  await expect(browser.getByRole('button', { name: 'Add HTTP tool node', exact: true })).toHaveCount(0);
  await browser.getByRole('textbox', { name: 'Search node types' }).fill('memory');
  await browser.getByRole('button', { name: 'Add Memory node', exact: true }).click();
  const memory = page.getByRole('dialog', { name: 'Conversation memory', exact: true });
  await memory.getByRole('button', { name: 'Apply changes', exact: true }).click();
  await expect(page.locator('[data-node-key="memory_1"]')).toBeVisible();
  await expect(page.locator('[data-handleid="cap:memory"]')).toHaveCount(2);
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  expect(state.saves[0].definition.attachments).toContainEqual({ source: 'memory_1', target: 'agent', port: 'memory' });
  expect(state.saves[0].definition.resources?.map(resource => resource.kind)).toEqual(['MODEL', 'MEMORY']);
  await expect(page.getByRole('button', { name: 'Download Python', exact: true })).toBeDisabled();
  await page.getByRole('button', { name: 'Validate', exact: true }).click();
  await page.getByRole('button', { name: 'Publish', exact: true }).click();
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download Python', exact: true }).click();
  expect((await download).suggestedFilename()).toMatch(/python\.zip$/);
  expect(state.exports).toBe(1);
  await page.getByRole('button', { name: 'Open test chat', exact: true }).click();
  const chat = page.getByRole('region', { name: 'Workflow live chat' });
  await chat.getByRole('textbox', { name: 'Chat message' }).fill('Explain this fictional card scenario.');
  await chat.getByRole('button', { name: 'Send & test' }).click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await expect(launch.getByRole('textbox', { name: 'Your message', exact: true })).toHaveValue('Explain this fictional card scenario.');
  await launch.getByRole('checkbox', { name: /Allow this workflow to send/ }).check();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture-not-a-real-key');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(chat).toContainText('Fictional answer.');
  await expect(chat.locator('.flow-chat-trace-event')).toHaveCount(1);
  await page.getByRole('button', { name: 'Fit workflow canvas' }).click();
  await page.screenshot({ path: testInfo.outputPath('typed-agent-chat-workbench.png'), fullPage: true });
  expect(errors).toEqual([]);
});
test('Markdown knowledge attaches to an agent and uploads as run input, not saved tool content', async ({ page }) => {
  const state=await mockAgent(page,false,false,undefined,true,'/agent-studio');
  await page.route('**/api/api-flows/documents/text',route=>route.fulfill({status:200,contentType:'application/json',body:JSON.stringify({source:'policy.md',text:'# Failed cards\nInspect the last seven days.'})}));
  await page.getByRole('button',{name:'Edit draft',exact:true}).click();
  await page.getByRole('button',{name:'Add tool to Support agent',exact:true}).click();
  const picker=page.getByRole('dialog',{name:'Add a workflow node'});
  await picker.getByRole('textbox',{name:'Search node types'}).fill('.md');
  await picker.getByRole('button',{name:'Add Document knowledge node',exact:true}).click();
  await page.getByRole('dialog',{name:'Document knowledge',exact:true}).getByRole('button',{name:'Apply changes',exact:true}).click();
  await page.getByRole('button',{name:'Save draft',exact:true}).click();
  await expect.poll(()=>state.saves.length).toBe(1);
  expect(state.saves[0].definition.attachments).toContainEqual({source:'document_tool_1',target:'agent',port:'tool'});
  expect(state.saves[0].definition.inputs.documents).toBe('');
  await page.getByRole('button',{name:'Validate',exact:true}).click();
  await page.getByRole('button',{name:'Publish',exact:true}).click();
  await page.locator('[data-node-key="start"]').getByRole('button',{name:'Run / Test',exact:true}).click();
  const request=page.getByRole('dialog',{name:'Run agent workflow',exact:true});
  await request.locator('input[type="file"]').setInputFiles({name:'policy.md',mimeType:'text/markdown',buffer:Buffer.from('# Failed cards\nInspect the last seven days.')});
  await expect(request.getByRole('textbox',{name:'Documents',exact:true})).toHaveValue('Source: policy.md\n# Failed cards\nInspect the last seven days.');
  expect(JSON.stringify(state.saves)).not.toContain('Inspect the last seven days');
});

test('test chat stays compact and accepts drafts before publication', async ({ page }, testInfo) => {
  const state = await mockAgent(page, false, false, { message: '', region: 'US' }, true, '/agent-studio');
  await page.getByRole('button', { name: 'Edit draft', exact: true }).click();
  await page.getByRole('button', { name: 'Open test chat', exact: true }).click();
  const chat = page.getByRole('region', { name: 'Workflow live chat' });
  for (const width of [1366, 1024]) {
    await page.setViewportSize({ width, height: 768 });
    const message = chat.getByRole('textbox', { name: 'Chat message', exact: true });
    await message.fill('Find 50 failed card transactions in the last seven days.');
    await expect(message).toBeEnabled();
    await expect(message).toHaveValue('Find 50 failed card transactions in the last seven days.');
    await expect(chat.getByRole('button', { name: 'Send & test' })).toBeDisabled();
    await message.press('Control+Enter');
    expect(state.writes.filter(write => write.path.endsWith('/runs'))).toHaveLength(0);
    const panel = await chat.boundingBox();
    const header = await chat.locator('.flow-chat-header').boundingBox();
    const canvas = await page.locator('.api-flow-canvas-stage').boundingBox();
    expect(panel!.height).toBeLessThanOrEqual(242);
    expect(header!.height).toBeLessThanOrEqual(32);
    expect(canvas!.height).toBeGreaterThan(250);
    await expect(message).toBeInViewport();
    await expect(chat.getByRole('button', { name: 'Send & test' })).toBeInViewport();
    expect(await page.evaluate(() => document.documentElement.scrollHeight <= innerHeight + 2)).toBeTruthy();
  }
  await chat.getByRole('button', { name: 'Hide activity', exact: true }).click();
  await expect(chat.getByRole('complementary', { name: 'Live execution' })).toHaveCount(0);
  await chat.getByRole('button', { name: 'Hide chat', exact: true }).click();
  await expect(chat).toBeHidden();
  await page.getByRole('button', { name: 'Open test chat', exact: true }).click();
  await expect(chat.getByRole('textbox', { name: 'Chat message' })).toHaveValue('Find 50 failed card transactions in the last seven days.');
  await page.screenshot({ path: testInfo.outputPath('compact-draft-chat.png'), fullPage: true });
});

test('model catalog shows provider icons and adds the selected model', async ({ page }) => {
  const state = await mockAgent(page, false, false, undefined, true, '/agent-studio');
  await page.getByRole('button', { name: 'Edit draft', exact: true }).click();
  await page.getByRole('button', { name: 'Add model to Support agent', exact: true }).click();
  const browser = page.getByRole('dialog', { name: 'Add a workflow node' });
  await expect(browser.getByRole('button', { name: 'Add OpenAI model openai-fixture-model', exact: true }).locator('.flow-provider-icon svg')).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Add Groq model groq-fixture-model', exact: true }).locator('.flow-provider-icon')).toBeVisible();
  await browser.getByRole('textbox', { name: 'Search node types' }).fill('groq');
  await expect(browser.getByRole('button', { name: 'Add OpenAI model openai-fixture-model', exact: true })).toHaveCount(0);
  await browser.getByRole('button', { name: 'Add Groq model groq-fixture-model', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Apply changes', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  expect(state.saves[0].definition.resources).toEqual(expect.arrayContaining([expect.objectContaining({ kind: 'MODEL', config: expect.objectContaining({ providerId: 'groq', model: 'groq-fixture-model' }) })]));
});

test('failed agent and model stay red when test chat is hidden; consent is explicit', async ({ page }, testInfo) => {
  const state = await mockAgent(page, false, false, undefined, true, '/agent-studio');
  await page.route('**/api/api-flows/runs/agent-run/launch', async route => {
    const run = state.getRun()!;
    run.status = 'FAILED'; run.message = 'Fixture model failed';
    run.steps = [
      { recordIndex: 0, stepKey: 'agent_model_1', label: 'First model call', parentStepKey: 'agent', type: 'AGENT_MODEL', status: 'PASSED', durationMs: 1, attempt: 1, response: {} },
      { recordIndex: 0, stepKey: 'agent_model_2', label: 'Second model call', parentStepKey: 'agent', type: 'AGENT_MODEL', status: 'FAILED', durationMs: 1, attempt: 1, response: {} },
      { recordIndex: 0, stepKey: 'agent', label: 'Support agent', type: 'AI_AGENT', status: 'FAILED', durationMs: 2, attempt: 1, response: {} }
    ];
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(run) });
  });
  await page.getByRole('button', { name: 'Open test chat', exact: true }).click();
  const chat = page.getByRole('region', { name: 'Workflow live chat' });
  await chat.getByRole('textbox', { name: 'Chat message' }).fill('Test a failure.');
  await chat.getByRole('button', { name: 'Send & test' }).click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await expect(launch.getByRole('button', { name: 'Run workflow', exact: true })).toBeDisabled();
  await launch.getByRole('checkbox', { name: /Allow this workflow to send/ }).check();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture-not-a-real-key');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(chat.locator('.flow-chat-trace-event.is-failed')).toHaveCount(2);
  const canvasPanel = page.getByRole('tabpanel', { name: 'Workflow canvas', exact: true });
  const agent = canvasPanel.locator('.api-flow-graph-node[data-node-key="agent"]');
  const model = canvasPanel.locator('.api-flow-graph-node.is-model');
  await expect(agent).toHaveClass(/has-failure/);
  await expect(model).toHaveClass(/has-failure/);
  await expect(agent).toHaveCSS('border-top-color', 'rgb(220, 65, 65)');
  await expect(model.locator('.api-flow-graph-node-icon')).toHaveCSS('border-top-color', 'rgb(220, 65, 65)');
  await expect(model.locator('.api-flow-node-evidence')).toHaveClass(/is-failed/);
  await chat.getByRole('textbox', { name: 'Chat message' }).fill('A new draft after the failed run.');
  await chat.getByRole('button', { name: 'Hide chat', exact: true }).click();
  await expect(agent).toHaveClass(/has-failure/);
  await canvasPanel.getByRole('button', { name: 'Fit workflow canvas' }).click();
  await page.screenshot({ path: testInfo.outputPath('failed-agent-and-model.png'), fullPage: true });
});

test('validation issues can be hidden and reopened without allowing publication', async ({ page }) => {
  await mockAgent(page, false, false, undefined, true, '/agent-studio');
  await page.route('**/api/api-flows/*/validate', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ valid: false, issues: ['Enter a valid model ID.'], capabilities: [] }) }));
  await page.getByRole('button', { name: 'Edit draft', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await page.getByRole('button', { name: 'Validate', exact: true }).click();
  await expect(page.getByText('Enter a valid model ID.', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Hide validation issues', exact: true }).click();
  await expect(page.getByText('Enter a valid model ID.', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Publish', exact: true })).toBeDisabled();
  await page.getByRole('button', { name: 'Show issues (1)', exact: true }).click();
  await expect(page.getByText('Enter a valid model ID.', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Hide validation issues', exact: true }).click();
  await page.getByRole('button', { name: 'Validate', exact: true }).click();
  await expect(page.getByText('Enter a valid model ID.', { exact: true })).toBeVisible();
});

test('launch rejection shows safe validation reason and retries the same approved request', async ({ page }) => {
  const state = await mockAgent(page, false, false, undefined, true, '/agent-studio');
  let launches = 0;
  await page.route('**/api/api-flows/runs/agent-run/launch', async route => {
    launches++;
    if (launches === 1) return route.fulfill({ status: 400, contentType: 'application/json', body: JSON.stringify({ error: 'Enter a valid session API key for each agent node' }) });
    return route.fallback();
  });
  await page.locator('[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await launch.getByRole('checkbox', { name: /Allow this workflow to send/ }).check();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture-key');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(launch).toContainText('The API key contains invalid characters.');
  await expect(launch).toContainText('Launch did not start.');
  await expect(launch.getByLabel('API key for Support agent', { exact: true })).toHaveValue('');
  await expect(launch.getByRole('textbox', { name: 'Your message', exact: true })).toBeDisabled();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('replacement-fixture-key');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(launch).not.toBeVisible();
  expect(launches).toBe(2);
  expect(state.writes.filter(write => write.path.endsWith('/runs'))).toHaveLength(1);
});

test('uncertain launch checks saved status and never replays a running execution or reflects secrets', async ({ page }) => {
  const state = await mockAgent(page, false, false, undefined, true, '/agent-studio');
  let launches = 0;
  await page.route('**/api/api-flows/runs/agent-run/launch', async route => {
    launches++; state.getRun()!.status = 'RUNNING';
    return route.fulfill({ status: 502, contentType: 'application/json', body: JSON.stringify({ error: 'proxy reflected fixture-secret-do-not-display' }) });
  });
  await page.locator('[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await launch.getByRole('checkbox', { name: /Allow this workflow to send/ }).check();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture-secret-do-not-display');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(launch).toContainText('HTTP 502');
  await expect(launch).toContainText('RUNNING');
  await expect(launch).not.toContainText('fixture-secret-do-not-display');
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('another-fixture-key');
  await expect(launch.getByRole('button', { name: 'Run workflow', exact: true })).toBeDisabled();
  await launch.getByRole('button', { name: 'Refresh run status', exact: true }).click();
  expect(launches).toBe(1);
});

test('malformed key is rejected locally before a run is created', async ({ page }) => {
  const state = await mockAgent(page, false, false, undefined, true, '/agent-studio');
  await page.locator('[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await launch.getByRole('checkbox', { name: /Allow this workflow to send/ }).check();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture key with spaces');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(launch).toContainText('No run was submitted.');
  expect(state.writes.filter(write => write.path.endsWith('/runs'))).toHaveLength(0);
});

async function mockAgent(page: Page, empty = false, withTool = false, inputs?: FlowDraft['definition']['inputs'], adminDirectRun = false, path = '/flow-studio') {
  const agent = fixtureAgent();
  if (withTool) agent.tools = [{ key: 'lookup', label: 'Lookup customer', description: 'Read one fictional customer by identifier.', method: 'GET', path: '/customers/{{args.id}}', query: {}, body: null, expectedStatus: 200, arguments: { id: 'string' }, responseFields: { id: 'id', status: 'status' } }];
  let flow: ApiFlow = { id: 'agent-fixture', name: 'Standalone support agent', description: 'Mocked agent fixture', kind: 'AGENT', version: 1, status: 'PUBLISHED', publishedVersion: 1, editable: true, createdAt: '2026-09-09T12:00:00Z', updatedAt: '2026-09-09T12:00:00Z', definition: { ...(withTool ? { connectionId: 'banking-demo' } : {}), inputs: { message: 'Explain the fictional account status.' }, generators: {}, steps: [agent], output: { answer: '{{steps.agent.answer}}', needsReview: '{{steps.agent.needsReview}}' }, maxRecords: 1, graph: { version: 1, edges: [{ source: 'start', target: 'agent', port: 'next' }, { source: 'agent', target: 'output', port: 'next' }], positions: {} } } };
  if (inputs) flow.definition.inputs = inputs;
  flow.adminDirectRun = adminDirectRun;
  let listed = !empty;
  let run: FlowRun | undefined;
  const state = { writes: [] as Array<{ path: string; body: Record<string, unknown> }>, saves: [] as FlowDraft[], exports: 0, getRun: () => run };
  await page.route('**/api/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    const send = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    const body = route.request().method() === 'POST' ? route.request().postDataJSON() as Record<string, unknown> : {};
    if (path.startsWith('/api/api-flows') && route.request().method() === 'POST') state.writes.push({ path, body });
    if (path === '/api/auth/me') return send({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Fixture Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] } });
    if (path === '/api/api-flows/connections') return send(withTool ? [{ id: 'banking-demo', label: 'Isolated banking fixture', baseUrl: 'http://127.0.0.1:19120', demo: true, ready: true }] : []);
    if (path === '/api/api-flows/agent-providers') return send({ providers: [{ id: 'openai', label: 'OpenAI', endpoint: 'https://api.openai.com/v1/chat/completions', models: ['openai-fixture-model'], available: true }, { id: 'groq', label: 'Groq', endpoint: 'https://api.groq.com/openai/v1/chat/completions', models: ['groq-fixture-model'], available: true }], keyPolicy: 'LAUNCH_ONLY' });
    if (path === '/api/api-flows' && route.request().method() === 'GET') return send(listed ? [flow] : []);
    if (path === '/api/api-flows' && route.request().method() === 'POST') { state.saves.push(body as FlowDraft); flow = { ...flow, ...body as FlowDraft, id: flow.id, version: flow.version + 1, status: 'DRAFT' }; listed = true; return send(flow); }
    if (path.endsWith('/validate')) return send({ valid: true, issues: [], capabilities: ['AI_AGENT'] });
    if (path.endsWith('/publish')) { flow = { ...flow, status: 'PUBLISHED', publishedVersion: flow.version }; return send(flow); }
    if (path === `/api/api-flows/${flow.id}/runs` && route.request().method() === 'POST') { run = { id: 'agent-run', flowId: flow.id, flowName: flow.name, flowVersion: flow.version, kind: 'AGENT', status: adminDirectRun ? 'APPROVED' : 'PENDING_APPROVAL', adminDirectRun, approvalMode: adminDirectRun ? 'ADMIN_DIRECT' : 'REQUIRED', count: 1, completedRecords: 0, inputs: body.inputs as FlowRun['inputs'], createdAt: '2026-09-09T13:00:00Z', steps: [], rows: [], outputAvailable: false, definition: structuredClone(flow.definition), demo: withTool }; return send(run); }
    if (path === `/api/api-flows/${flow.id}/runs`) return send(run ? [run] : []);
    if (path === '/api/api-flows/runs/agent-run/approve' && run) { run.status = 'APPROVED'; run.approvedBy = 'fixture-checker'; return send(run); }
    if (path === '/api/api-flows/runs/agent-run/launch' && run) {
      run.status = 'COMPLETED'; run.completedRecords = 1; run.outputAvailable = true; run.rows = [{ answer: 'Fictional answer.', needsReview: false }];
      run.steps = [{ recordIndex: 0, stepKey: 'agent', label: 'Support agent', type: 'AI_AGENT', status: 'PASSED', durationMs: 8, attempt: 1, iteration: 2, response: { answer: 'Fictional answer.', needsReview: false } }, ...(withTool ? [{ recordIndex: 0, stepKey: 'agent.lookup', parentStepKey: 'agent', toolKey: 'lookup', label: 'Lookup customer', type: 'AGENT_TOOL' as const, status: 'PASSED', durationMs: 3, attempt: 1, iteration: 1, response: { id: 'fixture-customer', status: 'ACTIVE' } }] : [])];
      return send(run);
    }
    if (path === '/api/api-flows/runs/agent-run') return send(run);
    if (path === `/api/api-flows/${flow.id}/export/python`) { state.exports += 1; return route.fulfill({ status: 200, contentType: 'application/zip', body: 'mock-python-bundle', headers: { 'content-disposition': 'attachment; filename="agent-python.zip"' } }); }
    if (path === `/api/api-flows/${flow.id}`) return send(flow);
    return send([]);
  });
  await page.setViewportSize({ width: 1580, height: 1080 });
  await page.goto(path, { waitUntil: 'domcontentloaded' });
  await expect(page.getByRole('button', { name: 'New flow', exact: true })).toBeVisible();
  if (!empty) await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
  return state;
}

async function requestAndApprove(page: Page) {
  await page.locator('.api-flow-graph-node[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  const request = page.getByRole('dialog', { name: 'Request a governed run', exact: true });
  await expect(request.locator('input[type="password"]')).toHaveCount(0);
  await expect(request.getByRole('textbox', { name: 'Your message', exact: true })).toBeVisible();
  await expect(request.getByRole('textbox', { name: 'Requested records', exact: true })).toHaveCount(0);
  await request.getByRole('checkbox', { name: /I approve sending mapped inputs, instructions, and selected tool-result fields/ }).check();
  await request.getByRole('button', { name: 'Submit for approval', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Launch approved run', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Approve run', exact: true }).click();
  await page.getByRole('button', { name: 'Launch approved run', exact: true }).click();
}

test('Agent Studio uses the shared full-width canvas and a focused searchable node browser', async ({ page }, testInfo) => {
  await mockAgent(page, false, false, undefined, false, '/agent-studio');
  await expect(page.getByRole('heading', { name: 'Agent Studio', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Standalone support agent', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Edit draft', exact: true }).click();
  await expect(page.getByRole('complementary', { name: 'Node palette' })).toHaveCount(0);
  const stage = await page.locator('.api-flow-canvas-stage').boundingBox();
  const body = await page.locator('.api-flow-builder-body').boundingBox();
  expect(stage!.width).toBeGreaterThan(body!.width - 4);
  const chrome = await page.locator('.api-flow-visual-page').boundingBox();
  expect(stage!.y - chrome!.y).toBeLessThan(150);
  await expect(page.getByRole('button', { name: 'Open test chat', exact: true })).toBeVisible();
  const tabBar = await page.locator('.api-flow-main-tabs > .mantine-Tabs-list').boundingBox();
  const chatToggle = await page.getByRole('button', { name: 'Open test chat', exact: true }).boundingBox();
  expect(chatToggle!.y).toBeLessThan(tabBar!.y + tabBar!.height);
  await page.screenshot({ path: testInfo.outputPath('compact-agent-canvas.png'), fullPage: true });
  await page.getByRole('button', { name: 'Add node', exact: true }).click();
  const browser = page.getByRole('dialog', { name: 'Add a workflow node' });
  await expect(browser).toHaveCSS('background-color', 'rgb(255, 255, 255)');
  await browser.getByRole('textbox', { name: 'Search node types' }).fill('knowledge');
  await expect(browser.getByRole('button', { name: 'Add Retrieve knowledge node' })).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Add HTTP request node' })).toHaveCount(0);
  await browser.getByRole('button', { name: 'Close node browser', exact: true }).click();
  await page.getByRole('button', { name: 'Configure node Support agent', exact: true }).click();
  const editor = page.getByRole('dialog').filter({ hasText: 'Configure agent' });
  await expect(editor.getByRole('complementary', { name: 'Available input fields' })).toBeVisible();
  await expect(editor.getByRole('complementary', { name: 'Recorded node output' })).toContainText('No recorded output');
  await expect(editor.getByRole('textbox', { name: 'System prompt' })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('agent-studio-wide-inspector.png') });
});

test('creating another agent flow clears the previous graph and selection', async ({ page }) => {
  await mockAgent(page, false, false, undefined, false, '/agent-studio');
  await expect(page.locator('[data-node-key="agent"]')).toContainText('Support agent');
  await page.getByRole('button', { name: 'New flow', exact: true }).click();
  const setup = page.getByRole('dialog', { name: 'New AI agent workflow', exact: true });
  await setup.getByRole('textbox', { name: 'Flow name', exact: true }).fill('Fresh agent canvas');
  await setup.getByRole('button', { name: 'Continue to canvas', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Fresh agent canvas', exact: true })).toBeVisible();
  await expect(page.locator('.api-flow-graph-node')).toHaveCount(4);
  await expect(page.locator('[data-node-key="agent"]')).toContainText('AI agent');
  await expect(page.locator('.api-flow-graph-node')).not.toContainText(['Support agent']);
  await expect(page).toHaveURL(/\/agent-studio$/);
});

test('new workflow setup is a solid, focused surface', async ({ page }, testInfo) => {
  await mockAgent(page, true);
  await page.setViewportSize({ width: 1000, height: 760 });
  await page.getByRole('button', { name: 'New flow', exact: true }).click();
  await page.getByRole('button', { name: 'Create AI agent workflow', exact: true }).click();
  const settings = page.getByRole('dialog', { name: 'New AI agent workflow', exact: true });
  await expect(settings).toBeVisible();
  await settings.getByRole('textbox', { name: 'Flow name', exact: true }).focus();
  await expect(settings).toHaveCSS('background-color', 'rgb(255, 255, 255)');
  await expect(settings.getByRole('tab')).toHaveCount(0);
  await expect(settings.getByRole('button', { name: 'Continue to canvas' })).toBeDisabled();
  await expect(settings.getByRole('textbox')).toHaveCount(2);
  await expect(settings.getByText('Managed API connection', { exact: true })).toHaveCount(0);
  await expect(settings.getByRole('textbox', { name: 'Flow name', exact: true })).toBeFocused();
  await page.screenshot({ path: testInfo.outputPath('new-agent-setup.png') });
  await page.setViewportSize({ width: 390, height: 740 });
  await expect(settings.getByRole('button', { name: 'Continue to canvas' })).toBeInViewport();
  expect(await settings.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBeTruthy();
  await page.screenshot({ path: testInfo.outputPath('new-agent-setup-narrow.png') });
});

test('New flow offers API or AI agent; standalone agent saves with no API connection or credentials', async ({ page }) => {
  const state = await mockAgent(page, true);
  await page.getByRole('button', { name: 'New flow', exact: true }).click();
  const choice = page.getByRole('dialog', { name: 'Choose a workflow type', exact: true });
  await expect(choice.getByRole('button', { name: 'Create API workflow', exact: true })).toBeVisible();
  await choice.getByRole('button', { name: 'Create AI agent workflow', exact: true }).click();
  const settings = page.getByRole('dialog', { name: 'New AI agent workflow', exact: true });
  await settings.getByRole('textbox', { name: 'Flow name', exact: true }).fill('Pure conversation');
  await expect(settings.locator('input[type="password"]')).toHaveCount(0);
  await settings.getByRole('button', { name: 'Continue to canvas', exact: true }).click();
  await page.getByRole('button', { name: 'Configure node AI agent', exact: true }).click();
  const editor = page.getByRole('dialog').filter({ hasText: 'Configure agent' });
  await expect(editor).toHaveCSS('background-color', 'rgb(255, 255, 255)');
  await expect(editor.getByRole('textbox', { name: 'User prompt', exact: true })).toHaveValue('{{input.message}}');
  await editor.getByRole('textbox', { name: 'System prompt', exact: true }).fill('Act as a banking requirements assistant. Ask for review when uncertain.');
  await editor.getByRole('textbox', { name: 'User prompt', exact: true }).fill('Analyze this request: {{input.message}}');
  await editor.getByRole('tab', { name: 'Model', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Model ID', exact: true }).fill('custom-exact-model-id');
  await expect(editor.locator('input[type="password"]')).toHaveCount(0);
  await editor.getByRole('button', { name: 'Apply node changes', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  expect(state.saves[0]).toMatchObject({ name: 'Pure conversation', kind: 'AGENT', definition: { maxRecords: 1, generators: {} } });
  expect(state.saves[0].definition.connectionId).toBeUndefined();
  expect(state.saves[0].definition.steps[0]).toMatchObject({ type: 'AI_AGENT', model: 'custom-exact-model-id', tools: [] });
  expect(state.saves[0].definition.steps[0]).toMatchObject({ prompt: 'Act as a banking requirements assistant. Ask for review when uncertain.', input: { message: 'Analyze this request: {{input.message}}' } });
  expect(JSON.stringify(state.saves)).not.toMatch(/modelKeys|apiKey|password/);
  await expect(page.locator('.api-flow-agent-attachment[data-attachment-key="model"]')).toContainText('custom-exact-model-id');
});

test('agent run form uses workflow-defined values rather than an API input editor', async ({ page }, testInfo) => {
  const state = await mockAgent(page, false, false, { message: '', recordCount: 50, includePending: false, region: 'US' });
  await page.locator('.api-flow-graph-node[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  const request = page.getByRole('dialog', { name: 'Request a governed run', exact: true });
  await expect(request.getByRole('button', { name: 'Add field', exact: true })).toHaveCount(0);
  await expect(request.getByRole('textbox', { name: /Field name/ })).toHaveCount(0);
  await request.getByRole('textbox', { name: 'Your message', exact: true }).fill('Find failed cards from the last seven days.');
  await request.getByRole('textbox', { name: 'Record Count', exact: true }).fill('25');
  await request.getByRole('checkbox', { name: 'Include Pending', exact: true }).check();
  await request.getByRole('textbox', { name: 'Region', exact: true }).fill('UK');
  await page.screenshot({ path: testInfo.outputPath('agent-user-input-form.png') });
  await request.getByRole('checkbox', { name: /I approve sending mapped inputs/ }).check();
  await request.getByRole('button', { name: 'Submit for approval', exact: true }).click();
  expect(state.writes.find((item) => item.path.endsWith('/runs'))?.body).toMatchObject({ count: 1, inputs: { message: 'Find failed cards from the last seven days.', recordCount: 25, includePending: true, region: 'UK' } });
  expect(state.writes.some((item) => item.path.endsWith('/launch'))).toBeFalsy();
});

test('agent prompt editor stays opaque in light and dark themes and at narrow widths', async ({ page }, testInfo) => {
  await mockAgent(page);
  await page.getByRole('button', { name: 'Inspect node Support agent', exact: true }).click();
  const editor = page.getByRole('dialog').filter({ hasText: 'Inspect agent' });
  await expect(editor.getByRole('textbox', { name: 'System prompt', exact: true })).toBeVisible();
  await expect(editor.getByRole('textbox', { name: 'User prompt', exact: true })).toBeVisible();
  await expect(editor).toHaveCSS('background-color', 'rgb(255, 255, 255)');
  await page.screenshot({ path: testInfo.outputPath('agent-prompts.png') });
  await page.evaluate(() => { document.documentElement.dataset.mantineColorScheme = 'dark'; document.documentElement.dataset.forgeTheme = 'dark'; });
  await expect(editor).toHaveCSS('background-color', 'rgb(22, 27, 34)');
  await page.setViewportSize({ width: 390, height: 740 });
  expect(await editor.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBeTruthy();
  await editor.getByRole('button', { name: 'Close', exact: true }).scrollIntoViewIfNeeded();
  await expect(editor.getByRole('button', { name: 'Close', exact: true })).toBeInViewport();
  await page.screenshot({ path: testInfo.outputPath('agent-prompts-dark-narrow.png') });
});

test('new API workflow can reach the canvas before connection and output configuration', async ({ page }) => {
  await mockAgent(page, true);
  await page.getByRole('button', { name: 'New flow', exact: true }).click();
  await page.getByRole('button', { name: 'Create API workflow', exact: true }).click();
  const settings = page.getByRole('dialog', { name: 'New API flow', exact: true });
  await settings.getByRole('textbox', { name: 'Flow name', exact: true }).fill('New API draft');
  await settings.getByRole('button', { name: 'Continue to canvas', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'New API draft', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Validate', exact: true })).toBeDisabled();
});

test('multiple agents keep independent prompts and map previous agent output into the next user prompt', async ({ page }) => {
  const state = await mockAgent(page, true);
  await page.getByRole('button', { name: 'New flow', exact: true }).click();
  await page.getByRole('button', { name: 'Create AI agent workflow', exact: true }).click();
  const setup = page.getByRole('dialog', { name: 'New AI agent workflow', exact: true });
  await setup.getByRole('textbox', { name: 'Flow name', exact: true }).fill('Requirements to test cases');
  await setup.getByRole('button', { name: 'Continue to canvas', exact: true }).click();
  await page.getByRole('button', { name: 'Configure node AI agent', exact: true }).click();
  const editor = page.getByRole('dialog').filter({ hasText: 'Configure agent' });
  await editor.getByRole('textbox', { name: 'Agent label', exact: true }).fill('Requirements analyst');
  await editor.getByRole('textbox', { name: 'System prompt', exact: true }).fill('Analyze the requirement and identify acceptance criteria.');
  await editor.getByRole('tab', { name: 'Model', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Model ID', exact: true }).fill('analyst-model');
  await editor.getByRole('button', { name: 'Apply node changes', exact: true }).click();
  await page.getByRole('button', { name: 'Add node', exact: true }).click();
  await page.getByRole('button', { name: 'Add AI agent node', exact: true }).click();
  await expect(editor.getByRole('textbox', { name: 'Agent label', exact: true })).toHaveValue('AI agent 2');
  await editor.getByRole('textbox', { name: 'Agent label', exact: true }).fill('Test case planner');
  await editor.getByRole('textbox', { name: 'System prompt', exact: true }).fill('Turn the analyst result into test cases.');
  await editor.getByRole('button', { name: 'Insert binding for User prompt', exact: true }).click();
  await page.getByRole('textbox', { name: 'Search available data fields', exact: true }).fill('steps.agent.answer');
  await page.locator('.flow-binding-option').filter({ hasText: 'steps.agent.answer' }).click();
  await expect(editor.getByRole('textbox', { name: 'User prompt', exact: true })).toHaveValue('{{steps.agent.answer}}');
  await editor.getByRole('tab', { name: 'Model', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Model ID', exact: true }).fill('planner-model');
  await editor.getByRole('button', { name: 'Apply node changes', exact: true }).click();
  await expect(page.locator('.react-flow__edge')).toHaveCount(3);
  await page.getByRole('button', { name: 'Configure output', exact: true }).click();
  const settings = page.getByRole('dialog', { name: 'Edit flow settings', exact: true });
  await settings.getByRole('textbox', { name: 'Output field mappings field 1 name', exact: true }).fill('testCases');
  await settings.getByRole('textbox', { name: 'testCases value', exact: true }).fill('{{steps.agent_1.answer}}');
  await settings.getByRole('textbox', { name: 'needsReview value', exact: true }).fill('{{steps.agent_1.needsReview}}');
  await settings.getByRole('button', { name: 'Apply settings', exact: true }).click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  await expect.poll(() => state.saves.length).toBe(1);
  expect(state.saves[0].definition.steps).toMatchObject([
    { key: 'agent', label: 'Requirements analyst', model: 'analyst-model', prompt: 'Analyze the requirement and identify acceptance criteria.', input: { message: '{{input.message}}' } },
    { key: 'agent_1', label: 'Test case planner', model: 'planner-model', prompt: 'Turn the analyst result into test cases.', input: { message: '{{steps.agent.answer}}' } },
  ]);
  expect(state.saves[0].definition.output.testCases).toBe('{{steps.agent_1.answer}}');
  expect(state.saves[0].definition.graph?.edges).toContainEqual({ source: 'agent', target: 'agent_1', port: 'next' });
});

test('agent keys are launch-only, cleared on cancel, sent only after approval, and absent from export/state', async ({ page }) => {
  const state = await mockAgent(page);
  await requestAndApprove(page);
  const launch = page.getByRole('dialog', { name: 'Launch approved agent run', exact: true });
  const key = 'fixture-key-not-a-real-credential';
  await launch.getByLabel('API key for Support agent', { exact: true }).fill(key);
  await launch.getByRole('button', { name: 'Cancel', exact: true }).click();
  await page.getByRole('button', { name: 'Launch approved run', exact: true }).click();
  await expect(launch.getByLabel('API key for Support agent', { exact: true })).toHaveValue('');
  expect(state.writes.filter((item) => item.path.endsWith('/launch'))).toHaveLength(0);
  await launch.getByLabel('API key for Support agent', { exact: true }).fill(key);
  await launch.getByRole('button', { name: 'Launch with provided keys', exact: true }).click();
  await expect(launch).not.toBeVisible();
  expect(state.writes.filter((item) => item.path.endsWith('/launch'))).toEqual([{ path: '/api/api-flows/runs/agent-run/launch', body: { modelKeys: { agent: key } } }]);
  expect(state.writes.filter((item) => !item.path.endsWith('/launch')).every((item) => !JSON.stringify(item.body).includes(key))).toBeTruthy();
  const stored = await page.evaluate(() => JSON.stringify({ local: { ...localStorage }, session: { ...sessionStorage } }));
  expect(stored).not.toContain(key);
  await expect(page.locator('input[type="password"]')).toHaveCount(0);
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download Python', exact: true }).click();
  expect((await download).suggestedFilename()).toMatch(/python\.zip$/);
  expect(state.exports).toBe(1);
});

test('admin tests use one launch panel and reuse provider keys without storage or approval', async ({ page }) => {
  const state = await mockAgent(page, false, false, undefined, true);
  await page.locator('.api-flow-graph-node[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await expect(page.getByRole('dialog', { name: 'Request a governed run', exact: true })).toHaveCount(0);
  await expect(launch).toContainText('No separate approval is needed');
  await launch.getByRole('textbox', { name: 'Your message', exact: true }).fill('Summarize this fictional workflow.');
  await launch.getByRole('checkbox', { name: /Allow this workflow to send/ }).check();
  await expect(launch).toBeVisible();
  await expect(page.getByRole('button', { name: 'Approve run', exact: true })).toHaveCount(0);
  await expect(launch.getByRole('button', { name: 'Run workflow', exact: true })).toBeDisabled();
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture-admin-direct-key');
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(launch).not.toBeVisible();
  await expect(page.getByRole('region', { name: 'Workflow live chat' })).toHaveCount(1);
  expect(state.writes.filter((item) => item.path.endsWith('/approve'))).toHaveLength(0);
  expect(state.writes.filter((item) => item.path.endsWith('/launch'))).toEqual([{ path: '/api/api-flows/runs/agent-run/launch', body: { modelKeys: { agent: 'fixture-admin-direct-key' } } }]);
  expect(state.writes.filter((item) => !item.path.endsWith('/launch')).every((item) => !JSON.stringify(item.body).includes('fixture-admin-direct-key'))).toBeTruthy();
  await page.locator('.api-flow-graph-node[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  await expect(launch.getByLabel('API key for Support agent', { exact: true })).toHaveValue('fixture-admin-direct-key');
  await expect(launch.getByRole('checkbox', { name: /Allow this workflow to send/ })).toBeChecked();
  await launch.getByRole('button', { name: 'Run workflow', exact: true }).click();
  await expect(launch).not.toBeVisible();
  expect(state.writes.filter(item => item.path.endsWith('/launch'))).toHaveLength(2);
  expect(await page.evaluate(() => JSON.stringify({ local: { ...localStorage }, session: { ...sessionStorage } }))).not.toContain('fixture-admin-direct-key');
  await page.getByRole('button', { name: 'Clear keys', exact: true }).click();
  await page.locator('.api-flow-graph-node[data-node-key="start"]').getByRole('button', { name: 'Run / Test', exact: true }).click();
  await expect(launch.getByLabel('API key for Support agent', { exact: true })).toHaveValue('');
});

test('attached HTTP tool is configured as a capability and shows only recorded tool evidence', async ({ page }) => {
  const runtimeErrors: string[] = [];
  page.on('pageerror', (error) => runtimeErrors.push(error.message));
  page.on('console', (message) => { if (message.type() === 'error' && /same key|Maximum update depth/.test(message.text())) runtimeErrors.push(message.text()); });
  await mockAgent(page, false, true);
  await expect(page.locator('.api-flow-agent-attachment[data-attachment-key="lookup"]')).toContainText('Lookup customer');
  await expect(page.locator('.react-flow__edge')).toHaveCount(2);
  await page.getByRole('button', { name: 'Flow settings', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Close', exact: true }).click();
  await requestAndApprove(page);
  const launch = page.getByRole('dialog', { name: 'Launch approved agent run', exact: true });
  await launch.getByLabel('API key for Support agent', { exact: true }).fill('fixture-key-for-mocked-tool-call');
  await launch.getByRole('button', { name: 'Launch with provided keys', exact: true }).click();
  await expect(launch).not.toBeVisible();
  const runCanvas = page.locator('.api-flow-live-canvas');
  await expect(runCanvas).toHaveCount(1);
  await expect(runCanvas.locator('.api-flow-agent-attachment[data-attachment-key="lookup"]')).toContainText('1 passed');
  await expect(runCanvas.locator('.react-flow__edge')).toHaveCount(2);
  await page.getByRole('tab', { name: /Request timeline/ }).click();
  await expect(page.locator('.api-flow-evidence')).toContainText(['Support agent', 'Lookup customer']);
  await expect(page.getByText('Chain of thought', { exact: true })).toHaveCount(0);
  expect(runtimeErrors).toEqual([]);
});
