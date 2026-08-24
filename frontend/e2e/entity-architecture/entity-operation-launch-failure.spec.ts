import { expect, test, type Route } from '@playwright/test';

test('a launch-failed plan cannot reuse historical admin approval evidence', async ({ page }) => {
  test.setTimeout(180_000);

  const validationJson = JSON.stringify({
    ready: true,
    adminApprovalBypass: true,
    approvedRequestId: 9001,
    errors: []
  });
  let serverPlan: Record<string, unknown> | null = null;
  let failedPlanReads = 0;

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();

    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Launch failure guard',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Launch failure guard',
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
    if (url.pathname === '/api/business-entities/13/enterprise') return json(route, { executionPlans: [] });
    if (url.pathname === '/api/business-entities/13' && method === 'GET') return json(route, {
      entity: { id: 13, name: 'Launch failure guard', primaryDatasetId: 501 },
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
    if (url.pathname === '/api/datasources/102/schemas') return json(route, [{ schema: 'core_tgt' }]);
    if (url.pathname === '/api/datasources/2/tables/customers/columns') return json(route, [
      { column: 'customer_id', type: 'BIGINT', nullable: false }
    ]);
    if (url.pathname === '/api/datasources/102/tables/customers/columns') return json(route, [
      { column: 'customer_id', type: 'BIGINT', nullable: false }
    ]);
    if (url.pathname === '/api/business-entities/13/execution-plans' && method === 'POST') {
      const request = route.request().postDataJSON() as Record<string, unknown>;
      const applicationTarget = (request.applicationTargets as Array<Record<string, unknown>>)[0];
      serverPlan = {
        id: 44,
        entityId: 13,
        name: request.name,
        status: 'APPROVED',
        planJson: JSON.stringify({
          operationType: request.operationType,
          maxRows: request.maxRows,
          applicationSlices: [{ label: 'Core Banking', ...applicationTarget }]
        }),
        validationJson
      };
      return json(route, serverPlan);
    }
    if (url.pathname === '/api/business-entities/execution-plans/44/launch' && method === 'POST') {
      serverPlan = { ...serverPlan, status: 'LAUNCH_FAILED', validationJson };
      return json(route, { message: 'The frozen target route is no longer launchable.' }, 409);
    }
    if (url.pathname === '/api/business-entities/execution-plans/44' && method === 'GET') {
      if (serverPlan?.status === 'LAUNCH_FAILED') failedPlanReads += 1;
      return json(route, serverPlan);
    }
    if (url.pathname === '/api/business-entities/execution-plans/44/logs' && method === 'GET') return json(route, {
      planId: 44,
      status: 'LAUNCH_FAILED',
      terminal: true,
      retentionDays: 45,
      events: [{
        id: 1,
        cursor: 1,
        at: '2026-08-23T15:00:00Z',
        level: 'ERROR',
        scope: 'COORDINATOR',
        eventType: 'LAUNCH_FAILED',
        phase: 'LAUNCH',
        status: 'LAUNCH_FAILED',
        errorCode: 'ROUTE_STALE',
        message: 'The frozen target route is no longer launchable.'
      }],
      page: { nextAfter: 1, olderBefore: 1, hasMore: false, hasOlder: false, limit: 200 },
      facets: { applicationSlices: [], tables: [], levels: ['ERROR'], engines: [], statuses: ['LAUNCH_FAILED'] }
    });

    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=13');
  await page.getByRole('button', { name: 'Plan & provision' }).click();

  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
  await routeCard.getByRole('button', { name: 'Choose target database' }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /core-sit/ }).click();
  await routeCard.getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'core_tgt' }).click();
  await routeCard.getByText('Physical table mappings (1)').click();
  await routeCard.getByRole('button', { name: 'Map columns' }).click();
  const mapper = page.getByRole('dialog', { name: /Map columns.*customers.*customers/ });
  await expect(mapper.getByText('1/1 mapped')).toBeVisible();
  await mapper.getByRole('button', { name: 'Save column mappings' }).click();

  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await expect(page.getByText('Review frozen execution plan')).toBeVisible();
  await page.getByRole('button', { name: 'Continue to approval' }).click();
  await expect(page.getByText('Execution plan approved')).toBeVisible();
  await page.getByRole('button', { name: 'Continue to run' }).click();
  await expect(page.getByRole('button', { name: 'Launch coordinated run' })).toBeEnabled();

  await page.getByRole('button', { name: 'Launch coordinated run' }).click();
  await expect.poll(() => failedPlanReads).toBeGreaterThanOrEqual(1);
  const launchFailure = page.locator('.entity-operation-empty[role="alert"]');
  await expect(launchFailure).toContainText('Launch failed — rebuild required');
  await expect(launchFailure).toContainText('Historical approval evidence cannot authorize another launch');
  await expect(page.getByRole('button', { name: 'Launch coordinated run' })).toHaveCount(0);
  await expect(page.locator('.entity-operation-context-facts')).toContainText('LAUNCH_FAILED');
  await page.getByRole('button', { name: 'View launch logs' }).click();
  await expect(page.locator('.entity-run-log-panel').getByText('The frozen target route is no longer launchable.')).toBeVisible();
  await expect(page.getByText('Retained 45 days')).toBeVisible();
  await page.getByRole('button', { name: 'Back to launch failure' }).click();

  await page.getByRole('navigation', { name: 'Entity delivery steps' }).getByRole('button', { name: /Approval/ }).click();
  await expect(page.getByText('Execution plan approved')).toHaveCount(0);
  await expect(page.getByText('Execution plan launch failed')).toBeVisible();
  await expect(page.getByText('REBUILD REQUIRED')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Continue to run' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Return to Targets and rebuild' })).toBeVisible();
});

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
