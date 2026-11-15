import { expect, test, type Page } from '@playwright/test';
import type { ApiFlow } from '../../src/features/api-flow/types';
import type { DesignProposal } from '../../src/features/api-flow/flow-design-assistant';

const openApi = JSON.stringify({ openapi: '3.0.3', info: { title: 'Bank API' }, paths: { '/customers': { post: { operationId: 'createCustomer', responses: {} } } } });

const endpoints = [{ method: 'POST', path: '/customers', operationId: 'createCustomer', summary: 'Create a customer', parameters: [], requestFields: ['firstName', 'email'], responseFields: ['id'] }];

function generateProposal(): DesignProposal {
  return {
    mode: 'NONE', reply: 'Built a starter draft without AI from the uploaded API description.', kind: 'GENERATE', name: 'Generate Bank API data',
    description: 'Starter draft built without AI.', entityId: null,
    definition: {
      connectionId: 'banking-demo', inputs: {}, generators: { email: { function: 'EMAIL' } },
      steps: [{ key: 'create_customer', label: 'Create a customer', type: 'HTTP', method: 'POST', path: '/customers', query: {}, body: { email: '{{generated.email}}' }, expectedStatus: 201, assertions: [] }],
      output: { customerId: '{{steps.create_customer.id}}' }, maxRecords: 10,
      graph: { version: 1, edges: [{ source: 'start', target: 'create_customer', port: 'next' }, { source: 'create_customer', target: 'output', port: 'next' }], positions: {} }
    },
    decisions: [{ topic: 'Steps', decision: '1 write call in document order', reason: 'Matched your request to POST endpoints.' }],
    questions: ['Confirm which response field carries the new ID.'], agents: [], valid: true, issues: [], warnings: [], redactions: 0, repaired: false, runtimeModel: 'groq: openai/gpt-oss-20b'
  } as DesignProposal;
}

function agentProposal(name = 'Card support with review'): DesignProposal {
  const agent = (key: string, label: string, input: Record<string, string>) => ({ key, label, type: 'AI_AGENT', providerId: 'groq', model: 'openai/gpt-oss-20b', prompt: `${label} instructions.`, input, responseFields: { answer: 'string', needsReview: 'boolean' }, maxIterations: 1, allowWrites: false, tools: [] });
  return {
    mode: 'SESSION', reply: 'A support agent drafts the answer and a reviewer checks it.', kind: 'AGENT', name, description: 'Two agents', entityId: 41,
    definition: {
      inputs: { request: '' }, generators: {},
      steps: [agent('support', 'Support agent', { request: '{{input.request}}' }), agent('reviewer', 'Reviewer', { draft: '{{steps.support.answer}}' })],
      output: { answer: '{{steps.reviewer.answer}}' }, maxRecords: 1,
      graph: { version: 1, edges: [{ source: 'start', target: 'support', port: 'next' }, { source: 'support', target: 'reviewer', port: 'next' }, { source: 'reviewer', target: 'output', port: 'next' }], positions: {} },
      resources: [
        { key: 'support_model', kind: 'MODEL', label: 'Model · Support agent', config: { providerId: 'groq', model: 'openai/gpt-oss-20b' } },
        { key: 'support_memory', kind: 'MEMORY', label: 'Memory · Support agent', config: { window: 3 } },
        { key: 'reviewer_model', kind: 'MODEL', label: 'Model · Reviewer', config: { providerId: 'groq', model: 'openai/gpt-oss-20b' } }],
      attachments: [{ source: 'support_model', target: 'support', port: 'model' }, { source: 'support_memory', target: 'support', port: 'memory' }, { source: 'reviewer_model', target: 'reviewer', port: 'model' }]
    },
    decisions: [{ topic: 'Agents', decision: 'Support agent + reviewer', reason: 'Approval is a separate responsibility.' }, { topic: 'Memory', decision: 'Support agent remembers 3 turns', reason: 'Follow-up questions.' }],
    questions: [], valid: true, issues: [], warnings: ['Input documents was added to Start.'], redactions: 2, repaired: false, runtimeModel: 'groq: openai/gpt-oss-20b',
    agents: [
      { key: 'support', label: 'Support agent', role: 'STEP', parent: null, prompt: 'Support agent instructions.', input: { request: '{{input.request}}' }, outputs: { answer: 'string', needsReview: 'boolean' }, memoryWindow: 3, maxIterations: 1, allowWrites: false, tools: [] },
      { key: 'reviewer', label: 'Reviewer', role: 'STEP', parent: null, prompt: 'Reviewer instructions.', input: { draft: '{{steps.support.answer}}' }, outputs: { answer: 'string', needsReview: 'boolean' }, memoryWindow: 0, maxIterations: 1, allowWrites: false, tools: [] }]
  } as DesignProposal;
}

async function mockDesigner(page: Page, proposals: DesignProposal[]) {
  const proposeBodies: Record<string, unknown>[] = [];
  const savedBodies: Record<string, unknown>[] = [];
  let saved: ApiFlow[] = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return json({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] } });
    if (path === '/api/api-flows/connections') return json([{ id: 'banking-demo', label: 'Isolated banking demo API', baseUrl: 'http://127.0.0.1:19120', demo: true, ready: true }]);
    if (path === '/api/entity-architectures') return json([{ entityId: 41, name: 'Retail Banking 360', status: 'PUBLISHED', currentVersionNo: 3, publishedVersionNo: 3, applicationCount: 2, tableCount: 10 }]);
    if (path === '/api/api-flows/design-assistant/models') return json([
      { id: 'NONE', label: 'No AI · starter draft from API description', connectionMode: 'NONE', providerId: null, models: [], hosted: false, available: true, reason: 'Nothing leaves the server.' },
      { id: 'SESSION:groq', label: 'Groq · session key', connectionMode: 'SESSION', providerId: 'groq', models: ['openai/gpt-oss-20b'], hosted: true, available: true, reason: 'Your key is used for this request only.' }]);
    if (path === '/api/api-flows/design-assistant/documents') return json({ source: 'bank.json', format: 'OPENAPI_3', title: 'Bank API', text: null, truncated: false, endpoints });
    if (path === '/api/api-flows/design-assistant/propose') { proposeBodies.push(route.request().postDataJSON()); return json(proposals[Math.min(proposeBodies.length - 1, proposals.length - 1)]); }
    if (path === '/api/api-flows' && method === 'GET') return json(saved);
    if (path === '/api/api-flows' && method === 'POST') {
      const body = route.request().postDataJSON(); savedBodies.push(body);
      const flow = { ...body, id: body.id || 'designed-1', version: (body.version || 0) + 1, status: 'DRAFT', createdAt: '2026-10-07T00:00:00Z', updatedAt: '2026-10-07T00:00:00Z', editable: true } as ApiFlow;
      saved = [flow]; return json(flow);
    }
    if (/\/runs$/.test(path)) return json([]);
    return json({});
  });
  return { proposeBodies, savedBodies };
}

test('no-AI mode reads an API description and opens the starter as a new unsaved draft', async ({ page }) => {
  const state = await mockDesigner(page, [generateProposal()]);
  await page.goto('/flow-studio');
  await page.getByRole('button', { name: 'Design with AI', exact: true }).first().click();
  const panel = page.getByRole('dialog', { name: 'Design with AI' });
  await expect(panel.getByText('Describe what the workflow should do')).toBeVisible();
  await panel.locator('input[type=file]').setInputFiles({ name: 'bank.json', mimeType: 'application/json', buffer: Buffer.from(openApi) });
  await expect(panel.getByText('bank.json · 1 endpoints')).toBeVisible();
  await panel.getByLabel('Describe the workflow').fill('Create a customer');
  await panel.getByRole('button', { name: 'Build draft' }).click();
  const proposal = panel.getByRole('article', { name: 'Workflow proposal' });
  await expect(proposal).toContainText('Checks passed');
  await expect(proposal).toContainText('1 write call in document order');
  expect(state.proposeBodies[0]).toMatchObject({ studio: 'api', connectionMode: 'NONE', apiKey: null, current: null, documents: [{ source: 'bank.json', endpoints }] });
  await proposal.getByRole('button', { name: 'Open on canvas' }).click();
  await expect(page.getByRole('heading', { name: 'Generate Bank API data', exact: true })).toBeVisible();
  await expect(page.getByText('Unsaved changes')).toBeVisible();
  expect(state.savedBodies).toHaveLength(0);
  await expect(proposal.getByRole('button', { name: 'Opened on canvas' })).toBeVisible();
});

test('session-key design needs consent, explains agents and refines the open draft', async ({ page }) => {
  const state = await mockDesigner(page, [agentProposal(), agentProposal('Card support v2')]);
  await page.goto('/agent-studio');
  await page.getByRole('button', { name: 'Design with AI', exact: true }).first().click();
  const panel = page.getByRole('dialog', { name: 'Design with AI' });
  await panel.getByRole('textbox', { name: 'Designer' }).click();
  await page.getByRole('option', { name: 'Groq · session key' }).click();
  await panel.getByLabel('Describe the workflow').fill('Support agent with a reviewer');
  await panel.getByLabel('Groq key').fill('gsk_example_not_real');
  await expect(panel.getByRole('button', { name: 'Send', exact: true })).toBeDisabled();
  await panel.getByRole('checkbox').check();
  await panel.getByRole('button', { name: 'Send', exact: true }).click();
  const first = panel.getByRole('article', { name: 'Workflow proposal' }).first();
  await expect(first).toContainText('Support agent + reviewer');
  await first.getByRole('button', { name: /Support agent/ }).click();
  await expect(first).toContainText('{{input.request}}');
  await expect(first).toContainText('2 values removed before sending');
  expect(state.proposeBodies[0]).toMatchObject({ studio: 'agent', connectionMode: 'SESSION', providerId: 'groq', modelId: 'openai/gpt-oss-20b', apiKey: 'gsk_example_not_real', consent: true, current: null });
  await first.getByRole('button', { name: 'Open on canvas' }).click();
  await expect(page.getByRole('heading', { name: 'Card support with review', exact: true })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Entity #41' })).toBeVisible();

  // The next message changes what was just opened.
  await expect(panel.getByRole('switch')).toBeChecked();
  await panel.getByLabel('Describe the workflow').fill('Rename it to v2');
  await panel.getByRole('button', { name: 'Send', exact: true }).click();
  await expect(panel.getByRole('article', { name: 'Workflow proposal' })).toHaveCount(2);
  expect(state.proposeBodies[1]).toMatchObject({ kind: 'AGENT', name: 'Card support with review', current: { steps: [{ key: 'support' }, { key: 'reviewer' }] } });
  await panel.getByRole('article', { name: 'Workflow proposal' }).nth(1).getByRole('button', { name: 'Open on canvas' }).click();
  await expect(page.getByRole('heading', { name: 'Card support v2', exact: true })).toBeVisible();
  await panel.locator('.mantine-Drawer-close').click();
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  expect(state.savedBodies[0]).toMatchObject({ name: 'Card support v2', kind: 'AGENT', entityId: 41 });
  expect(JSON.stringify(state.savedBodies[0])).not.toContain('gsk_example_not_real');
});
