import { expect, test, type Route } from '@playwright/test';

test('auto-maps target columns and freezes manual overrides into the execution plan', async ({ page }) => {
  test.setTimeout(180_000);
  let executionPlanRequest: Record<string, unknown> | null = null;
  let targetColumnAttempts = 0;

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();

    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Banking column mapping',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Banking column mapping',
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
    if (url.pathname === '/api/business-entities/13') return json(route, {
      entity: { id: 13, name: 'Banking column mapping', primaryDatasetId: 501 },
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
    if (url.pathname === '/api/datasources/2/tables/customers/columns' && url.searchParams.get('schema') === 'core_src') return json(route, [
      { column: 'Customer_Id', type: 'BIGINT', nullable: false },
      { column: 'full_name', type: 'VARCHAR', size: 120, nullable: false },
      { column: 'loyalty_code', type: 'VARCHAR', size: 20, nullable: true }
    ]);
    if (url.pathname === '/api/datasources/102/tables/customers/columns' && url.searchParams.get('schema') === 'core_tgt') {
      targetColumnAttempts += 1;
      if (targetColumnAttempts === 1) return json(route, { message: 'Temporary target metadata failure' }, 503);
      return json(route, [
        { column: 'CUSTOMER_ID', type: 'NUMBER', nullable: false },
        { column: 'customer_id', type: 'NUMBER', nullable: false, autoIncrement: true },
        { column: 'FULL_NAME', type: 'VARCHAR', size: 120, nullable: false },
        { column: 'STATUS_CODE', type: 'VARCHAR', size: 20, nullable: false, defaultValue: "'STANDARD'" }
      ]);
    }
    if (url.pathname === '/api/business-entities/13/execution-plans' && method === 'POST') {
      executionPlanRequest = route.request().postDataJSON() as Record<string, unknown>;
      return json(route, {
        id: 44,
        entityId: 13,
        name: 'Banking column mapping SIT delivery',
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
  await routeCard.getByRole('button', { name: 'Choose target database' }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /core-sit/ }).click();
  await routeCard.getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'core_tgt' }).click();

  await routeCard.getByText('Physical table mappings (1)').click();
  const tableMapping = routeCard.locator('.entity-route-table-mapping').first();
  const mappingStatus = tableMapping.locator('[data-column-mapping-status]');
  await expect(mappingStatus).toContainText('Columns unavailable');
  await mappingStatus.getByRole('button', { name: 'Retry' }).click();
  await expect(mappingStatus).toContainText('0/3 mapped');
  await expect(mappingStatus).toContainText('3 incomplete');
  await routeCard.getByRole('button', { name: 'Map columns' }).click();

  const mapper = page.getByRole('dialog', { name: /Map columns.*customers.*customers/ });
  await expect(mapper.getByText('1/3 mapped')).toBeVisible();
  await expect(mapper.getByText('2 source columns need a choice')).toBeVisible();
  await expect(mapper.getByRole('button', { name: 'Save column mappings' })).toBeDisabled();
  const customerIdTarget = mapper.getByRole('button', { name: /Target column for Customer_Id:/ });
  await expect(customerIdTarget.locator('.architecture-search-choice-value')).toHaveText('Incomplete — search target columns');
  await customerIdTarget.click();
  const customerIdPicker = page.getByRole('dialog', { name: 'Choose target column for Customer_Id' });
  await expect(customerIdPicker.getByRole('option', { name: 'Choose CUSTOMER_ID', exact: true })).toBeVisible();
  await expect(customerIdPicker.getByRole('option', { name: 'Choose customer_id', exact: true })).toBeVisible();
  await customerIdPicker.getByRole('option', { name: 'Choose CUSTOMER_ID', exact: true }).click();
  await mapper.getByRole('button', { name: /Target column for loyalty_code:/ }).click();
  const loyaltyPicker = page.getByRole('dialog', { name: 'Choose target column for loyalty_code' });
  await loyaltyPicker.getByRole('textbox', { name: 'Search target columns' }).fill('customer');
  await expect(loyaltyPicker.getByRole('option', { name: 'Choose CUSTOMER_ID', exact: true })).toHaveCount(0);
  await expect(loyaltyPicker.getByRole('option', { name: 'Choose customer_id', exact: true })).toBeVisible();
  await loyaltyPicker.getByRole('textbox', { name: 'Search target columns' }).fill('standard');
  await expect(loyaltyPicker.getByText(/STATUS_CODE.*default.*STANDARD/)).toBeVisible();
  await loyaltyPicker.getByRole('button', { name: 'Close Choose target column for loyalty_code' }).click();
  await mapper.getByRole('button', { name: 'Omit loyalty_code and use target default' }).click();
  await expect(mapper.getByText('1 target default')).toBeVisible();
  await mapper.getByRole('button', { name: 'Save column mappings' }).click();

  await expect(mappingStatus).toContainText('2/3 mapped');
  await expect(mappingStatus).toContainText('1 target default');
  await expect(page.getByText('All application routes are ready for review.')).toBeVisible();
  await page.screenshot({ path: test.info().outputPath('delivery-targets.png'), fullPage: true });
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await expect(page.getByText('Review frozen execution plan')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Run name', exact: true })).toHaveAttribute('readonly', '');
  await expect(page.getByRole('button', { name: /^Operation:/ })).toBeDisabled();
  await expect(page.getByRole('button', { name: /^Target environment:/ })).toBeDisabled();
  await expect(page.locator('.entity-operation-context-facts')).toContainText('APPROVED');
  expect(executionPlanRequest).not.toBeNull();
  expect(executionPlanRequest).toMatchObject({
    applicationTargets: [{
      systemName: 'Core Banking',
      targetColumnMappings: [
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'Customer_Id', targetColumn: 'CUSTOMER_ID', mappingAction: 'MAP' },
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'full_name', targetColumn: 'FULL_NAME', mappingAction: 'MAP' },
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'loyalty_code', targetColumn: null, mappingAction: 'OMIT_DEFAULT' }
      ]
    }]
  });
});

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
