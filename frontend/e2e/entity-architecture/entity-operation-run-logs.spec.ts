import { expect, test, type Route } from '@playwright/test';

test('prior coordinated runs reopen retained, filterable logs with terminal polling', async ({ page }) => {
  test.setTimeout(180_000);
  let executionStatus = 'RUNNING';
  const logRequests: Array<Record<string, string>> = [];

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();

    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Retained run evidence',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Retained run evidence',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      root: { sliceId: 'core', table: 'customers', column: 'customer_id' },
      applications: [{
        id: 'core',
        label: 'Core Banking',
        dataSourceId: 2,
        dataSourceName: 'core-source',
        schema: 'core_src',
        tables: ['customers']
      }],
      relationships: [],
      fieldRules: [],
      tablePlans: [],
      layout: { nodes: {}, groups: {} },
      expandedTableIds: [],
      planMode: 'MIXED'
    });
    if (url.pathname === '/api/discovery/graph/2') return json(route, { nodes: [{ id: 'customers' }], edges: [] });
    if (url.pathname === '/api/business-entities/13/enterprise') return json(route, {
      executionPlans: [{
        id: 44,
        entityId: 13,
        name: 'Core Banking SIT delivery',
        operationType: 'SUBSET_MASK',
        targetEnvironment: 'SIT',
        mode: 'EXECUTE',
        status: 'RUNNING',
        updatedAt: '2026-08-23T15:00:00Z',
        planJson: JSON.stringify({ operationType: 'SUBSET_MASK', targetEnvironment: 'SIT', maxRows: 1000 }),
        validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true })
      }]
    });
    if (url.pathname === '/api/business-entities/13' && method === 'GET') return json(route, {
      entity: { id: 13, name: 'Retained run evidence', primaryDatasetId: 501 },
      members: [{ systemName: 'Core Banking', dataSourceId: 2, schemaName: 'core_src', datasetId: 501 }]
    });
    if (url.pathname === '/api/datasets/501/drift') return json(route, {
      datasetId: 501,
      baselineRequired: false,
      blocking: false,
      baseline: { id: 1501, version: 1, fingerprint: 'fixture', reason: 'Accepted fixture' }
    });
    if (url.pathname === '/api/datasources') return json(route, [
      { id: 2, version: 1, name: 'core-source', kind: 'POSTGRES', role: 'SOURCE', environment: 'PROD' },
      { id: 102, version: 1, name: 'core-sit', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' }
    ]);
    if (url.pathname === '/api/policies') return json(route, []);
    if (url.pathname === '/api/datasources/native-loaders') return json(route, [{ engine: 'POSTGRES', strategy: 'COPY', ready: true }]);
    if (url.pathname === '/api/business-entities/execution-plans/44/status') return json(route, {
      planId: 44,
      status: executionStatus,
      operationalStatus: executionStatus,
      applications: [{
        runId: 123,
        engineRunId: 'ENGINE-RUN-123',
        jobId: 123,
        engine: 'DATASCOPE',
        applicationSlice: 'core',
        applicationSliceLabel: 'Core Banking',
        name: 'Core Banking run',
        status: executionStatus === 'RUNNING' ? 'RUNNING' : 'FAILED',
        rowsProcessed: 40,
        sourceDataSourceName: 'core-source',
        targetDataSourceName: 'core-sit',
        tableStates: [{ table: 'customers', state: executionStatus === 'RUNNING' ? 'RUNNING' : 'FAILED', rowsProcessed: 40, plannedRows: 1000 }],
        executionMetrics: { stage: 'PROVISION', loaderStrategy: 'POSTGRES_COPY', rowsWritten: 40 }
      }]
    });
    if (url.pathname === '/api/business-entities/execution-plans/44/logs') {
      const request = Object.fromEntries(url.searchParams.entries());
      logRequests.push(request);
      if (request.q === 'unavailable') return json(route, { message: 'Retained log store temporarily unavailable' }, 503);

      const errorEvent = {
        id: 3,
        cursor: 3,
        at: '2026-08-23T15:00:03Z',
        level: 'ERROR',
        scope: 'TABLE',
        eventType: 'TABLE_LOAD_FAILED',
        phase: 'PROVISION',
        status: 'FAILED',
        applicationSlice: 'core',
        applicationLabel: 'Core Banking',
        runKey: null,
        engineRunId: 'ENGINE-RUN-123',
        jobId: 123,
        attempt: 1,
        engine: 'DATASCOPE',
        table: 'customers',
        loaderStrategy: 'POSTGRES_COPY',
        rowsRead: 41,
        rowsWritten: 40,
        rowsRejected: 1,
        errorCode: '23505',
        errorReference: 'ERR-44-3',
        retryable: true,
        message: 'Unique constraint blocked load',
        detail: 'Target rejected the row; password=hunter2 token=plain-secret'
      };
      const events = request.level === 'ERROR'
        ? [errorEvent]
        : request.beforeId === '1'
          ? [{
              id: 0,
              cursor: 0,
              at: '2026-08-23T15:00:00Z',
              level: 'INFO',
              scope: 'COORDINATOR',
              eventType: 'PLAN_VALIDATED',
              phase: 'PLAN',
              status: 'READY',
              message: 'Plan validation retained'
            }]
        : request.afterId === '2'
          ? [errorEvent]
          : request.afterId
            ? []
            : [{
                id: 1,
                cursor: 1,
                at: '2026-08-23T15:00:01Z',
                level: 'INFO',
                scope: 'COORDINATOR',
                eventType: 'RUN_STARTED',
                phase: 'LAUNCH',
                status: 'RUNNING',
                message: 'Coordinated run started'
              }, {
                id: 2,
                cursor: 2,
                at: '2026-08-23T15:00:02Z',
                level: 'INFO',
                scope: 'APPLICATION',
                eventType: 'APPLICATION_STARTED',
                phase: 'PROVISION',
                status: 'RUNNING',
                applicationSlice: 'core',
                applicationLabel: 'Core Banking',
                runKey: 'DATASCOPE:123',
                attempt: 1,
                table: 'customers',
                message: 'Application route started'
              }];
      if (request.afterId === '2') executionStatus = 'PARTIAL_FAILED';
      const nextAfter = events.length ? String(events[events.length - 1].id) : request.afterId || '3';
      return json(route, {
        planId: 44,
        status: executionStatus,
        terminal: executionStatus === 'PARTIAL_FAILED',
        generatedAt: '2026-08-23T15:00:04Z',
        retentionDays: 45,
        events,
        page: {
          nextAfter,
          olderBefore: request.beforeId === '1' ? '0' : '1',
          hasMore: false,
          hasOlder: request.beforeId !== '1',
          limit: 200
        },
        facets: {
          applicationSlices: [{ value: 'core', label: 'Core Banking' }],
          tables: [{ value: 'customers', label: 'customers', applicationSlice: 'core' }],
          levels: { INFO: 2, ERROR: 1 },
          engines: ['DATASCOPE'],
          statuses: ['RUNNING', 'FAILED']
        }
      });
    }

    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=13');
  await page.getByRole('button', { name: 'Plan & provision' }).click();
  await page.getByRole('button', { name: 'Prior run: Search prior runs' }).click();
  await page.getByRole('dialog', { name: 'Open prior coordinated run' }).getByRole('option', { name: 'Choose Core Banking SIT delivery' }).click();

  await expect(page.getByText('Coordinated run started')).toBeVisible();
  await expect(page.getByText('Retained 45 days')).toBeVisible();
  await expect.poll(() => logRequests.some((request) => request.limit === '200')).toBe(true);
  await expect(page.getByText('Unique constraint blocked load')).toBeVisible({ timeout: 10_000 });
  await expect(page.getByText('ENGINE-RUN-123')).toBeVisible();
  await expect(page.getByText('REF ERR-44-3')).toBeVisible();
  await page.getByRole('button', { name: 'Load older' }).click();
  await expect(page.getByText('Plan validation retained')).toBeVisible();
  await expect.poll(() => logRequests.some((request) => request.beforeId === '1')).toBe(true);
  await expect(page.getByRole('button', { name: 'Load older' })).toHaveCount(0);
  await page.getByText('Diagnostic detail').click();
  await expect(page.getByText(/password=\*\*\*/)).toBeVisible();
  await expect(page.getByText('hunter2')).toHaveCount(0);
  await expect(page.getByText('plain-secret')).toHaveCount(0);

  const terminalLogRequestCount = logRequests.length;
  await page.waitForTimeout(2_300);
  expect(logRequests.length).toBe(terminalLogRequestCount);

  const viewSwitch = page.getByLabel('Run monitor view');
  await viewSwitch.getByText('Overview', { exact: true }).click();
  await page.getByRole('button', { name: 'View logs', exact: true }).click();
  await expect.poll(() => logRequests.some((request) => request.applicationSlice === 'core' && !request.table)).toBe(true);
  await expect(page.getByRole('button', { name: /Application: Core Banking/ })).toBeVisible();

  await page.getByLabel('Run monitor view').getByText('Overview', { exact: true }).click();
  await page.getByRole('button', { name: 'View logs for customers' }).click();
  await expect.poll(() => logRequests.some((request) => request.applicationSlice === 'core' && request.table === 'customers')).toBe(true);
  await expect(page.getByRole('button', { name: /Table: customers/ })).toBeVisible();

  await page.getByLabel('Run monitor view').getByText('Overview', { exact: true }).click();
  await page.getByLabel('Run monitor view').getByText('Run logs', { exact: true }).click();
  await expect(page.getByRole('button', { name: 'Application: All applications' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Table: All tables' })).toBeVisible();

  await page.getByLabel('Run log level').getByText('Errors', { exact: true }).click();
  await expect.poll(() => logRequests.some((request) => request.level === 'ERROR')).toBe(true);
  await expect(page.getByText('Unique constraint blocked load')).toBeVisible();

  await page.getByLabel('Search run events').fill('unavailable');
  await expect(page.getByRole('alert', { name: 'Run logs could not be loaded' })).toContainText('Retained log store temporarily unavailable');
  await expect(page.getByRole('button', { name: 'Retry logs' })).toBeVisible();
});

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
