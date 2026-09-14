import { expect, test } from '@playwright/test';
import type { ApiFlow, FlowRun } from '../../src/features/api-flow/types';

const flowId = '11111111-1111-4111-8111-111111111111';
const childFlowId = '22222222-2222-4222-8222-222222222222';
const childRunId = '33333333-3333-4333-8333-333333333333';
function agentFlow(): ApiFlow {
  return { id: flowId, name: 'Discover and extract demo', description: 'Fixture', kind: 'AGENT', version: 1, publishedVersion: 1, status: 'PUBLISHED', editable: true, adminDirectRun: true, createdAt: '2026-09-13T12:00:00Z', updatedAt: '2026-09-13T12:00:00Z', definition: {
    maxRecords: 1, inputs: { request: 'Find 50 failed cards' }, generators: {},
    steps: [{ key: 'coordinator', label: 'Coordinate extracts', type: 'AI_AGENT', providerId: 'groq', model: 'openai/gpt-oss-20b', prompt: 'Find approved data.', input: { request: '{{input.request}}' }, responseFields: { answer: 'string', needsReview: 'boolean' }, maxIterations: 8, allowWrites: false, tools: [] }],
    output: { answer: '{{steps.coordinator.answer}}' },
    resources: [{ key: 'model', kind: 'MODEL', label: 'Groq model', config: { providerId: 'groq', model: 'openai/gpt-oss-20b' } },
      { key: 'find', kind: 'ARCHITECTURE_TOOL', label: 'Find Entity Architecture', config: { description: 'Find relevant architecture', flowIds: [childFlowId], maxRecords: 100 } },
      { key: 'execute', kind: 'SAVED_FLOW_TOOL', label: 'Run Saved Flow', config: { description: 'Run discovered read-only extract', flowIds: [childFlowId], maxRecords: 100 } }],
    attachments: [{ source: 'model', target: 'coordinator', port: 'model' }, { source: 'find', target: 'coordinator', port: 'tool' }, { source: 'execute', target: 'coordinator', port: 'tool' }],
    graph: { version: 1, edges: [{ source: 'start', target: 'coordinator', port: 'next' }, { source: 'coordinator', target: 'output', port: 'next' }], positions: { start: { x: 0, y: 0 }, coordinator: { x: 280, y: 0 }, output: { x: 580, y: 0 }, model: { x: 0, y: 240 }, find: { x: 280, y: 240 }, execute: { x: 580, y: 240 } } },
  } };
}

test('native architecture tools render and expose verified child downloads without launching on install', async ({ page }) => {
  const flow = agentFlow(); let installs = 0; let launches = 0;
  const run: FlowRun = { id: '44444444-4444-4444-8444-444444444444', flowId, flowName: flow.name, flowVersion: 1, kind: 'AGENT', status: 'COMPLETED', count: 1, completedRecords: 1, inputs: flow.definition.inputs, createdAt: flow.createdAt, outputAvailable: true, definition: flow.definition, rows: [{ answer: 'Extract ready' }], steps: [], childRuns: [{ runId: childRunId, requestedCount: 50, result: { runId: childRunId, flowId: childFlowId, entityId: 42, status: 'COMPLETED', completedRecords: 50, downloadPath: '', needsReview: false } }] };
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const send = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    if (path.endsWith('/launch')) launches++;
    if (path === '/api/auth/me') return send({ authenticated: true, user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] } });
    if (path === '/api/api-flows/demo/architecture/agent') { installs++; return send({ agentFlow: flow }); }
    if (path === '/api/api-flows') return send(installs ? [flow] : []);
    if (path === `/api/api-flows/${flowId}/runs`) return send([run]);
    if (path === `/api/api-flows/runs/${run.id}`) return send(run);
    if (path === `/api/api-flows/runs/${childRunId}/download`) return route.fulfill({ body: 'fake spreadsheet fixture', headers: { 'content-disposition': 'attachment; filename=fixture.xlsx', 'content-type': 'application/octet-stream' } });
    return send([]);
  });
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/agent-studio');
  await page.getByRole('button', { name: 'Agent architecture demo', exact: true }).click();
  await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
  await expect(page.locator('.react-flow__node[data-id="find"]')).toContainText('Find Entity Architecture');
  await expect(page.locator('.react-flow__node[data-id="execute"]')).toContainText('Run Saved Flow');
  expect(installs).toBe(1); expect(launches).toBe(0);
  await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
  await page.getByRole('tab', { name: 'Child extracts (1)', exact: true }).click();
  const extracts = page.locator('.api-flow-run-tabs > [role="tabpanel"]').filter({ has: page.getByRole('button', { name: 'Excel', exact: true }) });
  await expect(extracts).toContainText('50 / 50 records');
  const downloading = page.waitForEvent('download'); await extracts.getByRole('button', { name: 'Excel', exact: true }).click();
  expect((await downloading).suggestedFilename()).toBe(`extract-${childRunId}.xlsx`);
  await expect(extracts.getByRole('link', { name: 'Open child flow' })).toHaveAttribute('href', `/flow-studio?flowId=${childFlowId}&runId=${childRunId}`);
});
