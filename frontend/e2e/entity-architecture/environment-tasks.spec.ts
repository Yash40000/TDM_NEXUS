import { expect, test } from '@playwright/test';

test('indexed clone consumes its task preview identifier, not a lifecycle run number', async ({ page }) => {
  const requests: Record<string, unknown>[] = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname; let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', permissions: ['admin.all'], roles: ['ADMIN'], groups: [], admin: true } };
    if (path === '/api/tasks') body = [{ id: 'indexed', name: 'NY customers', engine: 'INDEX_CLONE', task_type: 'CLONE', revision: 1 }];
    if (path === '/api/tasks/indexed/runs' && route.request().method() === 'POST') { const request = route.request().postDataJSON(); requests.push(request); body = { id: request.previewOnly ? 'preview-uuid' : 'executed', status: request.previewOnly ? 'PREVIEW' : 'COMPLETED', engine_run_id: 'preview-uuid' }; }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks'); await page.getByRole('button', { name: 'Preview / run', exact: true }).click();
  await page.getByRole('button', { name: 'Preview task', exact: true }).click(); await page.getByRole('button', { name: 'Execute this preview' }).click();
  await expect.poll(() => requests.length).toBe(2); expect(requests[1].selectionPreviewId).toBe('preview-uuid'); expect(requests[1]).not.toHaveProperty('previewRunId');
});

test('uncertain run recovery requires investigation and explicit stopped confirmation', async ({ page }) => {
  let resolution: Record<string, unknown> | undefined;
  const run = { id: 'run', status: 'UNCERTAIN', engine_run_id: 'child', created_at: new Date().toISOString(), hooks: [] };
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname; let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', permissions: ['admin.all'], roles: ['ADMIN'], groups: [], admin: true } };
    if (path === '/api/tasks') body = [{ id: 'task', name: 'Investigate delivery', engine: 'PIPELINE', task_type: 'LOAD', busy_run_id: 'run', revision: 1 }];
    if (path === '/api/tasks/task/runs') body = [run];
    if (path.endsWith('/refresh')) body = run;
    if (path.endsWith('/recovery')) { resolution = route.request().postDataJSON(); body = { ...run, status: 'CLOSED_UNCERTAIN' }; }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks'); await page.getByRole('button', { name: 'History', exact: true }).click(); await page.getByRole('button', { name: 'Inspect / refresh' }).click();
  await page.getByText('Administrator recovery · never replay automatically', { exact: true }).click();
  const close = page.getByRole('button', { name: 'Close without replay' }); await expect(close).toBeDisabled();
  await page.getByLabel('Investigation evidence').fill('Verified worker stopped and inspected committed rows in incident QA-123.'); await expect(close).toBeDisabled();
  await page.getByLabel('I verified the worker has stopped and investigated its effects.').check(); await close.click();
  await expect.poll(() => resolution?.confirmedStopped).toBe(true); expect(resolution?.expectedStatus).toBe('UNCERTAIN');
});

test('environment editor saves quota, membership and application routing', async ({ page }) => {
  let saved: Record<string, unknown> = {};
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/datasources') body = [{ id: 10, name: 'QA PostgreSQL', environment: 'QA' }];
    if (path === '/api/environments' && route.request().method() === 'POST') { saved = route.request().postDataJSON(); body = { ...saved, id: 1 }; }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/environments');
  await page.getByRole('button', { name: 'New environment', exact: true }).click();
  await page.getByLabel(/^Name/).fill('Banking QA');
  await page.getByLabel('Maximum entities per task').fill('500');
  await page.getByRole('button', { name: 'Add application', exact: true }).click();
  await page.getByLabel('Application name / key').fill('Core');
  await page.getByRole('button', { name: 'Target database: Choose target database' }).click();
  await page.getByRole('option', { name: 'Choose QA PostgreSQL' }).click();
  await page.getByLabel('Target schema', { exact: true }).fill('qa_banking');
  await page.getByRole('button', { name: 'Save environment', exact: true }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(saved.maxEntitiesPerTask).toBe(500);
  expect(saved.connections).toEqual([{ applicationKey: 'Core', dataSourceId: 10, schemaName: 'qa_banking' }]);
});

test('task editor browses saved jobs and records selected environment', async ({ page }) => {
  let saved: Record<string, unknown> = {};
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/tasks/catalog') body = { dataScopeJobs: [{ id: 'job1', name: 'Customer subset' }], generationJobs: [], flows: [] };
    if (path === '/api/environments') body = [{ id: 1, name: 'Banking QA', active: true, maxEntitiesPerTask: 500, connections: [], members: [] }];
    if (['/api/tasks', '/api/tasks/adopt'].includes(path) && route.request().method() === 'POST') { saved = route.request().postDataJSON(); body = { ...saved, id: 'task1' }; }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks');
  await page.getByRole('button', { name: 'New task', exact: true }).click();
  await page.getByLabel('Task name').fill('Nightly customers');
  await page.getByRole('button', { name: 'Saved definition: Choose saved definition' }).click();
  await page.getByRole('option', { name: 'Choose Customer subset' }).click();
  await page.getByRole('button', { name: 'Environment: Choose environment' }).click();
  await page.getByRole('option', { name: 'Choose Banking QA' }).click();
  await page.getByLabel('Maximum root entities').fill('50');
  await page.getByRole('button', { name: 'Save task', exact: true }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(saved.referenceId).toBe('job1'); expect(saved.environmentId).toBe(1); expect(saved.parameters).toEqual({ count: 50 });
});

test('lifecycle task executes only from its successful preview', async ({ page }) => {
  const requests: Record<string, unknown>[] = [];
  const task = { id: 'clone1', name: 'Clone customer', engine: 'CLONE', task_type: 'CLONE', reference_id: '', entity_id: 1, environment_id: 1, config_json: '{"count":2,"instanceId":100,"versionNo":1,"targetDataSourceId":10,"targetSchema":"qa"}', hooks_json: '[]', revision: 1 };
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/tasks') body = [task];
    if (path === '/api/tasks/clone1/runs' && route.request().method() === 'POST') {
      const request = route.request().postDataJSON(); requests.push(request);
      body = { id: request.previewOnly ? 'preview' : 'execution', status: request.previewOnly ? 'PREVIEW' : 'COMPLETED', engine_run_id: '123', message: 'Two copies passed checks', created_at: new Date().toISOString() };
    }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks');
  await page.getByRole('button', { name: 'Preview / run', exact: true }).click();
  expect(requests).toHaveLength(0);
  await page.getByRole('button', { name: 'Preview task', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Execute this preview' })).toBeVisible();
  expect(requests[0].previewOnly).toBe(true);
  await page.getByRole('button', { name: 'Execute this preview' }).click();
  await expect.poll(() => requests.length).toBe(2);
  expect(requests[1].previewRunId).toBe(123);
  await expect(page.getByRole('button', { name: 'Execute this preview' })).toHaveCount(0);
});

test('business selection counts automatically from the index without a source request', async ({ page }) => {
  const countRequests: Record<string, unknown>[] = [];
  const sourceRequests: string[] = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path.includes('/datasources')) sourceRequests.push(path);
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/business-entities') body = [{ id: 1, name: 'Customer 360' }];
    if (path === '/api/business-entities/1') body = { members: [] };
    if (path === '/api/business-entities/1/parameter-index') body = { fields: [{ memberId: 10, column: 'state', label: 'State' }], values: { '10:state': ['NY', 'CA'] }, coverage: 'Captured entities only' };
    if (path.endsWith('/parameter-index/count')) {
      const request = route.request().postDataJSON(); countRequests.push(request);
      body = { count: request.conditions?.[0]?.value === 'NY' ? 1 : 2, instanceIds: [100], coverage: 'Captured entities only' };
    }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks');
  await page.getByRole('tab', { name: 'Select business data' }).click();
  await page.getByRole('button', { name: 'Entity architecture: Choose entity architecture' }).click();
  await page.getByRole('option', { name: 'Choose Customer 360' }).click();
  await expect(page.getByText('2 matching captured entities', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Add condition', exact: true }).click();
  await page.getByRole('button', { name: 'Value equals: Choose value equals' }).click();
  await page.getByRole('option', { name: 'Choose NY', exact: true }).click();
  await expect(page.getByText('1 matching captured entities', { exact: true })).toBeVisible();
  expect(countRequests.length).toBeGreaterThan(1); expect(sourceRequests).toEqual([]);
});

test('a late preview from a closed task cannot enable a different task', async ({ page }) => {
  let deliverPreview: () => void = () => {};
  const pendingPreview = new Promise<void>(resolve => { deliverPreview = resolve; });
  let requested = false;
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/tasks') body = ['First task', 'Second task'].map((name, i) => ({ id: `clone${i}`, name, engine: 'CLONE', task_type: 'CLONE', reference_id: '', entity_id: 1, environment_id: 1, config_json: '{"count":1}', hooks_json: '[]', revision: 1 }));
    if (path === '/api/tasks/clone0/runs' && route.request().method() === 'POST') {
      requested = true; await pendingPreview;
      body = { id: 'old-preview', status: 'PREVIEW', engine_run_id: '123', created_at: new Date().toISOString() };
    }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks');
  await page.getByRole('row').filter({ hasText: 'First task' }).getByRole('button', { name: 'Preview / run' }).click();
  await page.getByRole('button', { name: 'Preview task', exact: true }).click();
  await expect.poll(() => requested).toBe(true);
  await page.keyboard.press('Escape');
  await page.getByRole('row').filter({ hasText: 'Second task' }).getByRole('button', { name: 'Preview / run' }).click();
  const received = page.waitForResponse(response => response.url().endsWith('/api/tasks/clone0/runs') && response.request().method() === 'POST');
  deliverPreview(); await received;
  await expect(page.getByRole('dialog')).toContainText('Second task');
  await expect(page.getByRole('button', { name: 'Execute this preview' })).toHaveCount(0);
});

test('indexed business selection becomes a saved extract with downloadable run output', async ({ page }) => {
  let saved: Record<string, unknown> = {};
  let ran = false;
  const record = () => Object.keys(saved).length ? [{ id: 'extract1', name: saved.name, engine: saved.engine, task_type: saved.type, entity_id: saved.entityId, environment_id: saved.environmentId, reference_id: '', config_json: JSON.stringify(saved.parameters), hooks_json: '[]', revision: 1 }] : [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/tasks/catalog') body = { dataScopeJobs: [], generationJobs: [], flows: [] };
    if (path === '/api/environments') body = [{ id: 7, name: 'QA', active: true, maxEntitiesPerTask: 100, connections: [], members: [] }];
    if (path === '/api/business-entities') body = [{ id: 1, name: 'Customer 360' }];
    if (path === '/api/business-entities/1') body = { members: [] };
    if (path === '/api/business-entities/1/parameter-index') body = { fields: [{ memberId: 10, column: 'state', label: 'State' }], values: { '10:state': ['NY'] }, coverage: 'Captured only' };
    if (path.endsWith('/parameter-index/count')) body = { count: 2, instanceIds: [100, 101], coverage: 'Captured only' };
    if (path === '/api/tasks') {
      if (route.request().method() === 'POST') saved = route.request().postDataJSON();
      body = route.request().method() === 'POST' ? record()[0] : record();
    }
    if (path === '/api/tasks/extract1/runs') {
      if (route.request().method() === 'POST') ran = true;
      const run = { id: 'run1', engine_run_id: 'run1', status: 'COMPLETED', created_at: '2026-09-29T12:00:00Z' };
      body = route.request().method() === 'POST' ? run : ran ? [run] : [];
    }
    if (path === '/api/tasks/extract1/runs/run1/download') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: '{"entityCount":2,"entities":[{"instanceId":100,"versionNo":1}]}' });
    }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/tasks');
  await page.getByRole('tab', { name: 'Select business data' }).click();
  await page.getByRole('button', { name: 'Entity architecture: Choose entity architecture' }).click();
  await page.getByRole('option', { name: 'Choose Customer 360' }).click();
  await page.getByRole('button', { name: 'Add condition', exact: true }).click();
  await page.getByRole('button', { name: 'Value equals: Choose value equals' }).click();
  await page.getByRole('option', { name: 'Choose NY', exact: true }).click();
  await page.getByRole('button', { name: 'Use selection for extract task', exact: true }).click();
  await expect(page.getByLabel('Task name')).toHaveValue('Customer 360 extract');
  await page.getByRole('button', { name: 'Environment: Choose environment' }).click();
  await page.getByRole('option', { name: 'Choose QA', exact: true }).click();
  await page.getByRole('button', { name: 'Save task', exact: true }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(saved?.engine).toBe('INDEX_EXTRACT');
  expect((saved.parameters as { selection: { conditions: unknown[] } }).selection.conditions).toEqual([{ memberId: 10, column: 'state', operator: 'EQ', value: 'NY' }]);
  await page.getByRole('tab', { name: 'Saved tasks', exact: true }).click();
  await page.getByRole('button', { name: 'Run', exact: true }).click();
  const downloadEvent = page.waitForEvent('download');
  await page.getByRole('button', { name: /^Download JSON/ }).click();
  const download = await downloadEvent;
  expect(download.suggestedFilename()).toBe('tdm-nexus-extract-run1.json');
});
