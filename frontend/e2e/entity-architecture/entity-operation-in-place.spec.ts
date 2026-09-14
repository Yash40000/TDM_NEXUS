import { expect, test, type Route } from '@playwright/test';

test('configures an explicitly confirmed same-database and same-schema in-place mask route', async ({ page }) => {
  test.setTimeout(180_000);
  let executionPlanRequest: Record<string, unknown> | null = null;

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();

    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Banking in-place masking',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Banking in-place masking',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      root: { sliceId: 'core', table: 'customers', column: 'customer_id' },
      applications: [{
        id: 'core',
        label: 'Core Banking',
        dataSourceId: 2,
        dataSourceName: 'core-recoverable-copy',
        schema: 'core_mask_copy',
        tables: ['customers']
      }],
      relationships: [],
      fieldRules: [],
      tablePlans: [],
      layout: { nodes: {}, groups: {} },
      expandedTableIds: [],
      planMode: 'MASK'
    });
    if (url.pathname === '/api/discovery/graph/2') return json(route, { nodes: [{ id: 'customers' }], edges: [] });
    if (url.pathname === '/api/business-entities/13') return json(route, {
      entity: { id: 13, name: 'Banking in-place masking', primaryDatasetId: 501 },
      members: [{ systemName: 'Core Banking', dataSourceId: 2, schemaName: 'core_mask_copy', datasetId: 501 }]
    });
    if (url.pathname === '/api/datasets/501/drift') return json(route, {
      datasetId: 501,
      baselineRequired: false,
      blocking: false,
      baseline: { id: 1501, version: 1, fingerprint: 'fixture', reason: 'Accepted fixture' }
    });
    if (url.pathname === '/api/datasources') return json(route, [
      { id: 2, version: 1, name: 'core-recoverable-copy', kind: 'POSTGRES', role: 'BOTH', environment: 'DEV' },
      { id: 9, version: 1, name: 'source-only-do-not-offer', kind: 'POSTGRES', role: 'SOURCE', environment: 'DEV' },
      { id: 102, version: 1, name: 'core-sit-target', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' }
    ]);
    if (url.pathname === '/api/policies') return json(route, []);
    if (url.pathname === '/api/datasources/native-loaders') return json(route, [{ engine: 'POSTGRES', strategy: 'COPY', ready: true }]);
    if (url.pathname === '/api/business-entities/13/enterprise') return json(route, { executionPlans: [] });
    if (url.pathname === '/api/business-entities/13/execution-plans' && method === 'POST') {
      executionPlanRequest = route.request().postDataJSON() as Record<string, unknown>;
      return json(route, {
        id: 44,
        entityId: 13,
        name: 'Banking in-place masking SIT delivery',
        status: 'APPROVED',
        planJson: JSON.stringify({ maxRows: 1000, applicationSlices: [] }),
        validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true, errors: [] })
      });
    }
    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=13');
  await page.getByRole('button', { name: 'Plan & provision' }).click();
  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });

  await expect(routeCard.getByRole('button', { name: 'Choose target database' })).toBeVisible();
  await routeCard.getByRole('button', { name: 'Choose target database' }).click();
  const targetBrowser = page.getByRole('dialog', { name: 'Choose target database' });
  await expect(targetBrowser.getByRole('button', { name: /core-sit-target/ })).toBeVisible();
  await expect(targetBrowser.getByRole('button', { name: /source-only-do-not-offer/ })).toHaveCount(0);
  await targetBrowser.locator('.mantine-Modal-close').click();

  await page.getByRole('button', { name: 'Operation: Subset and mask' }).click();
  await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: /Synthetic generation/ }).click();
  await routeCard.getByRole('button', { name: 'Load action: Insert' }).click();
  const syntheticLoadActions = page.getByRole('dialog', { name: 'Choose load action for Core Banking' });
  await expect(syntheticLoadActions.getByRole('option', { name: /In-place mask/ })).toHaveCount(0);
  await syntheticLoadActions.locator('.mantine-Modal-close').click();
  await page.getByRole('button', { name: 'Operation: Synthetic generation' }).click();
  await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: /Subset and mask/ }).click();

  await routeCard.getByRole('button', { name: 'Load action: Insert' }).click();
  await page.getByRole('dialog', { name: 'Choose load action for Core Banking' }).getByRole('option', { name: /In-place mask/ }).click();
  const destructiveConfirm = page.getByRole('dialog', { name: 'In-place masking changes the source' });
  await expect(destructiveConfirm).toContainText('rows outside the selected scope may be permanently deleted');
  await destructiveConfirm.getByRole('button', { name: 'Cancel' }).click();
  await expect(routeCard.getByRole('button', { name: 'Load action: Insert' })).toBeVisible();

  await routeCard.getByRole('button', { name: 'Load action: Insert' }).click();
  await page.getByRole('dialog', { name: 'Choose load action for Core Banking' }).getByRole('option', { name: /In-place mask/ }).click();
  await page.getByRole('dialog', { name: 'In-place masking changes the source' }).getByRole('button', { name: 'Use in-place masking' }).click();

  await expect(routeCard.getByRole('button', { name: 'core-recoverable-copy · POSTGRES' })).toBeDisabled();
  await expect(routeCard.getByRole('button', { name: 'core_mask_copy' })).toBeDisabled();
  await expect(routeCard.getByRole('button', { name: 'Target preparation: No target preparation' })).toBeDisabled();
  await expect(routeCard.getByRole('button', { name: 'Loader strategy: Portable JDBC loader' })).toBeDisabled();
  await expect(routeCard.getByText('Source tables will be changed in place')).toBeVisible();
  await expect(routeCard.getByText('DESTRUCTIVE SCOPE CONFIRMED')).toBeVisible();

  await routeCard.getByText('Physical table mappings (1)').click();
  await expect(routeCard.getByRole('textbox', { name: 'Target table for customers' })).toHaveValue('customers');
  await expect(routeCard.getByRole('textbox', { name: 'Target table for customers' })).toHaveAttribute('readonly', '');
  await expect(routeCard.getByText('SAME SOURCE TABLE')).toBeVisible();
  await expect(routeCard.getByRole('button', { name: 'Map columns' })).toHaveCount(0);

  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await expect(page.getByText('Review frozen execution plan')).toBeVisible();
  expect(executionPlanRequest).toMatchObject({
    operationType: 'SUBSET_MASK',
    maxRows: 1000,
    applicationTargets: [{
      systemName: 'Core Banking',
      targetType: 'DATABASE',
      targetDataSourceId: 2,
      targetSchema: 'core_mask_copy',
      loadAction: 'IN_PLACE',
      targetPrep: 'NONE',
      loaderStrategy: 'JDBC',
      confirmInPlaceSubsetDelete: true,
      targetTableMappings: [{ sourceTable: 'customers', targetTable: 'customers' }],
      targetColumnMappings: []
    }]
  });
});

test('blocks synthetic planning when an active relationship endpoint has no scalar generator mapping', async ({ page }) => {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 14,
      name: 'Banking relationship generation',
      status: 'PUBLISHED',
      currentVersionNo: 2,
      publishedVersionNo: 2,
      applicationCount: 1,
      tableCount: 2
    }]);
    if (url.pathname === '/api/entity-architectures/14') return json(route, {
      entityId: 14,
      name: 'Banking relationship generation',
      status: 'PUBLISHED',
      currentVersionNo: 2,
      publishedVersionNo: 2,
      root: { sliceId: 'core', table: 'accounts', column: 'account_id' },
      applications: [{
        id: 'core',
        label: 'Core Banking',
        dataSourceId: 2,
        dataSourceName: 'core-source',
        schema: 'core',
        tables: ['accounts', 'account_transactions']
      }],
      relationships: [{
        id: 'accounts-to-transactions',
        parentSliceId: 'core',
        parentTable: 'accounts',
        parentColumn: 'account_id',
        childSliceId: 'core',
        childTable: 'account_transactions',
        childColumn: 'account_id',
        kind: 'PARENT_CHILD',
        source: 'DB_CATALOG',
        preference: 'AUTO',
        enabled: true
      }],
      fieldRules: [],
      tablePlans: [],
      layout: { nodes: {}, groups: {} },
      expandedTableIds: [],
      planMode: 'GENERATE'
    });
    if (url.pathname === '/api/discovery/graph/2') return json(route, {
      nodes: [{ id: 'accounts' }, { id: 'account_transactions' }],
      edges: [{ id: 'accounts-to-transactions', from: 'accounts', to: 'account_transactions', pkColumn: 'account_id', fkColumn: 'account_id' }]
    });
    if (url.pathname === '/api/business-entities/14') return json(route, {
      entity: { id: 14, name: 'Banking relationship generation', primaryDatasetId: 502 },
      members: [{ systemName: 'Core Banking', dataSourceId: 2, schemaName: 'core', datasetId: 502 }]
    });
    if (url.pathname === '/api/datasources') return json(route, [
      { id: 2, version: 1, name: 'core-source', kind: 'POSTGRES', role: 'SOURCE', environment: 'DEV' },
      { id: 102, version: 1, name: 'core-sit-target', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' }
    ]);
    if (url.pathname === '/api/policies') return json(route, []);
    if (url.pathname === '/api/datasources/native-loaders') return json(route, []);
    if (url.pathname === '/api/business-entities/14/enterprise') return json(route, { executionPlans: [] });
    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=14');
  await page.getByRole('button', { name: 'Plan & provision' }).click();
  await page.getByRole('button', { name: 'Operation: Subset and mask' }).click();
  await page.getByRole('dialog', { name: 'Choose delivery operation' })
    .getByRole('option', { name: /Synthetic generation/ }).click();

  await expect(page.getByText(/missing complete linked scalar generation mappings/i)).toContainText('accounts.account_id');
  await expect(page.getByText(/missing complete linked scalar generation mappings/i)).toContainText('account_transactions.account_id');
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeDisabled();
});

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
