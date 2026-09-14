import { expect, test, type Route } from '@playwright/test';

test('reconciled release loads protected target samples before certification', async ({ page }) => {
  test.setTimeout(180_000);
  let executionStatus = 'COMPLETED';
  let sampleRequests = 0;
  let certifyReviewToken = '';
  let reservationStatus = 'ACTIVE';
  let releaseFirstSample: () => void = () => undefined;
  const firstSampleGate = new Promise<void>((resolve) => { releaseFirstSample = resolve; });

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();

    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Banking sample validation',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 2
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Banking sample validation',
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
        tables: ['customers', 'accounts']
      }],
      relationships: [],
      fieldRules: [],
      tablePlans: [],
      layout: { nodes: {}, groups: {} },
      expandedTableIds: [],
      planMode: 'GENERATE'
    });
    if (url.pathname === '/api/discovery/graph/2') return json(route, { nodes: [{ id: 'customers' }, { id: 'accounts' }], edges: [] });
    if (url.pathname === '/api/business-entities/13') return json(route, {
      entity: { id: 13, name: 'Banking sample validation', primaryDatasetId: 501 },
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
    if (url.pathname === '/api/business-entities/13/reservations') return json(route, [{ id: 77, status: reservationStatus, expiresAt: '2099-01-01T00:00:00Z' }]);
    if (url.pathname === '/api/business-entities/reservations/77/release') {
      reservationStatus = 'RELEASED'; return json(route, { reservation: { id: 77, status: reservationStatus, expiresAt: '2099-01-01T00:00:00Z' } });
    }
    if (url.pathname === '/api/business-entities/13/snapshots') return json(route, { snapshot: { id: 99, status: 'AVAILABLE' } });
    if (url.pathname === '/api/datasources/native-loaders') return json(route, [{ engine: 'POSTGRES', strategy: 'COPY', ready: true }]);
    if (url.pathname === '/api/datasources/102/schemas') return json(route, [{ schema: 'core_tgt' }]);
    if (/^\/api\/datasources\/(2|102)\/tables\/(customers|accounts)\/columns$/.test(url.pathname)) {
      const table = url.pathname.split('/')[5];
      return json(route, [{ column: table === 'customers' ? 'customer_id' : 'account_id', type: 'BIGINT', nullable: false, primaryKey: true }]);
    }
    if (url.pathname === '/api/business-entities/13/execution-plans' && method === 'POST') return json(route, {
      id: 44,
      entityId: 13,
      name: 'Banking sample validation SIT delivery',
      status: 'APPROVED',
      planJson: JSON.stringify({
        maxRows: 1000,
        applicationSlices: [{
          sliceKey: 'core-target-102',
          label: 'Core Banking',
          sourceDataSourceName: 'core-source',
          targetDataSourceName: 'core-sit',
          targetSchema: 'core_tgt',
          route: 'POSTGRES -> POSTGRES',
          loadAction: 'INSERT',
          targetPrep: 'NONE',
          targetTableMappings: [{ sourceTable: 'customers', targetTable: 'customers' }, { sourceTable: 'accounts', targetTable: 'accounts' }]
        }]
      }),
      validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true, errors: [] })
    });
    if (url.pathname === '/api/business-entities/execution-plans/44' && method === 'GET') return json(route, {
      id: 44,
      entityId: 13,
      name: 'Banking sample validation SIT delivery',
      status: 'APPROVED',
      planJson: '{}',
      validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true })
    });
    if (url.pathname === '/api/business-entities/execution-plans/44/launch' && method === 'POST') return json(route, { status: 'SUBMITTED' });
    if (url.pathname === '/api/business-entities/execution-plans/44/status') return json(route, executionFixture(executionStatus));
    if (url.pathname === '/api/business-entities/execution-plans/44/reconcile' && method === 'POST') {
      executionStatus = 'RECONCILED';
      return json(route, executionFixture(executionStatus));
    }
    if (url.pathname === '/api/business-entities/execution-plans/44/samples') {
      sampleRequests += 1;
      if (sampleRequests === 1) {
        await firstSampleGate;
        return route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ message: 'Target sample service temporarily unavailable' }) });
      }
      return json(route, sampleFixture());
    }
    if (url.pathname === '/api/business-entities/execution-plans/44/certify' && method === 'POST') {
      certifyReviewToken = String((route.request().postDataJSON() as { reviewToken?: string }).reviewToken || '');
      executionStatus = 'CERTIFIED';
      return json(route, executionFixture(executionStatus));
    }
    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=13');
  await expect(page.getByText('Banking sample validation / published')).toBeVisible();
  await page.getByRole('button', { name: 'Plan & provision' }).click();

  const steps = page.getByRole('navigation', { name: 'Entity delivery steps' });
  await expect(steps.getByRole('button', { name: /Validate data/ })).toBeDisabled();
  await page.locator('.entity-route-card').getByRole('button', { name: 'Choose target database' }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /core-sit/ }).click();
  await page.locator('.entity-route-card').getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'core_tgt' }).click();
  await page.getByText('Physical table mappings (2)', { exact: true }).click();
  for (const table of ['customers', 'accounts']) {
    const mapping = page.locator('.entity-route-table-mapping').filter({ has: page.getByRole('textbox', { name: `Target table for ${table}`, exact: true }) });
    await mapping.getByRole('button', { name: 'Map columns', exact: true }).click();
    const mapper = page.getByRole('dialog', { name: new RegExp(`Map columns.*${table}`) });
    await expect(mapper.getByRole('button', { name: 'Save column mappings' })).toBeEnabled();
    await mapper.getByRole('button', { name: 'Save column mappings' }).click();
  }
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await page.getByRole('button', { name: 'Continue to approval' }).click();
  await page.getByRole('button', { name: 'Continue to run' }).click();
  await page.getByRole('button', { name: 'Launch coordinated run' }).click();
  await page.getByRole('button', { name: 'Review reconciliation' }).click();
  await expect(page.getByText('Reconcile the entity release')).toBeVisible();
  await expect(steps.getByRole('button', { name: /Validate data/ })).toBeDisabled();
  await page.getByRole('button', { name: 'Reconcile', exact: true }).click();

  await expect(page.getByText('Validate released data')).toBeVisible();
  await expect(page.getByText('Loading protected target samples...')).toBeVisible();
  releaseFirstSample();
  await expect(page.getByText('Sample validation could not be loaded')).toBeVisible();
  await page.getByRole('button', { name: 'Retry sample fetch' }).click();

  const validateStage = page.locator('.entity-operation-stage').filter({ hasText: 'Validate released data' });
  await expect(validateStage.locator('.entity-sample-target-summary').getByText('Core Banking', { exact: true })).toBeVisible();
  await expect(validateStage.getByText('MASK')).toBeVisible();
  await expect(validateStage.getByText('EMAIL · PROTECTED')).toBeVisible();
  await expect(validateStage.getByText('ref CUST-7A12')).toHaveCount(2);
  await expect(validateStage.getByText('COVERAGE 2/2')).toBeVisible();
  await expect(page.getByText('raw.alice@example.test')).toHaveCount(0);

  await validateStage.getByRole('button', { name: 'Back to reconciliation' }).click();
  await expect(page.getByText('Reconcile the entity release')).toBeVisible();
  await page.getByRole('button', { name: 'Review sample data' }).click();
  await expect.poll(() => sampleRequests).toBe(3);
  await expect(validateStage.getByText('EMAIL · PROTECTED')).toBeVisible();

  await page.getByRole('button', { name: 'Target table: customers' }).click();
  const tableDialog = page.getByRole('dialog', { name: 'Choose target table for Core Banking' });
  await tableDialog.getByPlaceholder('Search source or target table').fill('accounts');
  await tableDialog.getByRole('option', { name: /accounts/ }).click();
  await expect(page.getByText('accounts returned no sampled rows')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Certify release' })).toBeEnabled();
  await page.getByRole('button', { name: 'Certify release' }).click();
  await expect(page.getByText('Tester state lifecycle')).toBeVisible();
  expect(certifyReviewToken).toBe('review-token-plan-44');
  expect(sampleRequests).toBe(3);
  await expect(page.getByText('#77 · ACTIVE', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Reserve 24 hours', exact: true })).toBeDisabled();
  await page.getByRole('button', { name: 'Release reservation', exact: true }).click();
  await expect(page.getByText('#77 · RELEASED', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Create bookmark', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Reserve 24 hours', exact: true })).toBeEnabled();
});

function executionFixture(status: string) {
  const reconciled = ['RECONCILED', 'CERTIFIED'].includes(status);
  const certified = status === 'CERTIFIED';
  return {
    planId: 44,
    status,
    reconciliation: reconciled ? { status: 'PASSED' } : {},
    certification: certified ? { status: 'CERTIFIED' } : {},
    applications: [{
      jobId: 123,
      applicationSliceLabel: 'Core Banking',
      name: 'Core Banking run',
      status: 'COMPLETED',
      rowsProcessed: 2000,
      sourceDataSourceName: 'core-source',
      targetDataSourceName: 'core-sit',
      tableStatesJson: JSON.stringify([
        { table: 'customers', state: 'COMPLETED', rowsDone: 1000, rowsTotal: 1000 },
        { table: 'accounts', state: 'COMPLETED', rowsDone: 1000, rowsTotal: 1000 }
      ])
    }]
  };
}

function sampleFixture() {
  return {
    planId: 44,
    status: 'READY',
    generatedAt: '2026-08-22T22:00:00Z',
    limit: 5,
    source: 'TARGET_ONLY_RELEASE_SAMPLE',
    reviewToken: 'review-token-plan-44',
    truncated: false,
    applications: [{
      applicationSlice: 'core-target-102',
      label: 'Core Banking',
      targetDataSourceName: 'core-sit',
      targetEngine: 'POSTGRES',
      targetSchema: 'core_tgt',
      required: true,
      status: 'READY',
      evidenceScope: 'FROZEN_RELEASE_WRITE_SET',
      coverage: { expectedTables: 2, sampledTables: 2, errorTables: 0, complete: true },
      tables: [{
        sourceTable: 'customers',
        targetTable: 'customers',
        status: 'READY',
        columns: [
          { name: 'customer_id', dataType: 'BIGINT', pii: false, action: 'GENERATE' },
          { name: 'email', dataType: 'VARCHAR(255)', pii: true, piiType: 'EMAIL', action: 'MASK' }
        ],
        rows: [{
          customer_id: { state: 'VISIBLE', displayValue: 1001, correlationToken: 'CUST-7A12' },
          email: { state: 'VISIBLE', displayValue: 'raw.alice@example.test', correlationToken: 'CUST-7A12' }
        }]
      }, {
        sourceTable: 'accounts',
        targetTable: 'accounts',
        status: 'EMPTY',
        columns: [{ name: 'account_id', dataType: 'BIGINT', pii: false, action: 'GENERATE' }],
        rows: []
      }]
    }]
  };
}

function json(route: Route, body: unknown) {
  return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
}
