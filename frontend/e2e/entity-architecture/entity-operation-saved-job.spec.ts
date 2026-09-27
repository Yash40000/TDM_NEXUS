import { expect, test, type Route } from '@playwright/test';

for (const rowLimit of [321, null]) {
test(`saves and reloads a reusable delivery job with ${rowLimit ?? 'no'} row limit before building an executable plan`, async ({ page }) => {
  test.setTimeout(180_000);

  const planRequests: Array<Record<string, unknown>> = [];
  let enterpriseReads = 0;
  let savedTemplate: Record<string, unknown> | null = null;

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();

    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Banking reusable delivery',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Banking reusable delivery',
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
    if (url.pathname === '/api/business-entities/13/enterprise') {
      enterpriseReads += 1;
      return json(route, { executionPlans: savedTemplate ? [savedTemplate] : [] });
    }
    if (url.pathname === '/api/business-entities/13' && method === 'GET') return json(route, {
      entity: { id: 13, name: 'Banking reusable delivery', primaryDatasetId: 501 },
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
      { id: 102, version: 1, name: 'core-sit', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' },
      { id: 103, version: 1, name: 'scratch-sit', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' }
    ]);
    if (url.pathname === '/api/policies') return json(route, []);
    if (url.pathname === '/api/datasources/native-loaders') return json(route, [{ engine: 'POSTGRES', strategy: 'COPY', ready: true }]);
    if (url.pathname === '/api/datasources/102/schemas') return json(route, [{ schema: 'core_tgt' }]);
    if (url.pathname === '/api/datasources/103/schemas') return json(route, [{ schema: 'scratch_tgt' }]);
    if (url.pathname === '/api/datasources/2/tables/customers/columns' && url.searchParams.get('schema') === 'core_src') return json(route, [
      { column: 'customer_id', type: 'BIGINT', nullable: false },
      { column: 'full_name', type: 'VARCHAR', size: 120, nullable: false },
      { column: 'legacy_code', type: 'VARCHAR', size: 20, nullable: true }
    ]);
    if ([102, 103].some((id) => url.pathname === `/api/datasources/${id}/tables/customers/columns`)) return json(route, [
      { column: 'customer_id', type: 'BIGINT', nullable: false },
      { column: 'full_name', type: 'VARCHAR', size: 120, nullable: false },
      { column: 'status_code', type: 'VARCHAR', size: 20, nullable: false, defaultValue: "'STANDARD'" }
    ]);
    if (url.pathname === '/api/business-entities/13/execution-plans' && method === 'POST') {
      const request = route.request().postDataJSON() as Record<string, unknown>;
      planRequests.push(request);
      const applicationTarget = (request.applicationTargets as Array<Record<string, unknown>>)[0];
      const frozenPlan = {
        operationType: request.operationType,
        maxRows: request.maxRows,
        targetEnvironment: request.targetEnvironment,
        applicationSlices: [{
          label: 'Core Banking',
          targetDataSourceId: applicationTarget.targetDataSourceId,
          targetSchema: applicationTarget.targetSchema,
          policyId: applicationTarget.policyId,
          loadAction: applicationTarget.loadAction,
          targetPrep: applicationTarget.targetPrep,
          batchSize: applicationTarget.batchSize,
          required: applicationTarget.required,
          requestedLoaderStrategy: applicationTarget.loaderStrategy,
          validationRules: applicationTarget.validationRules,
          targetTableMappings: applicationTarget.targetTableMappings,
          targetColumnMappings: applicationTarget.targetColumnMappings
        }]
      };

      if (request.mode === 'TEMPLATE') {
        savedTemplate = {
          id: 77,
          entityId: 13,
          name: request.name,
          status: 'TEMPLATE',
          mode: 'TEMPLATE',
          operationType: request.operationType,
          targetEnvironment: request.targetEnvironment,
          updatedAt: '2026-08-23T12:00:00Z',
          planJson: JSON.stringify(frozenPlan),
          validationJson: JSON.stringify({ ready: true, errors: [] })
        };
        return json(route, savedTemplate);
      }

      return json(route, {
        id: 78,
        entityId: 13,
        name: request.name,
        status: 'APPROVED',
        planJson: JSON.stringify(frozenPlan),
        validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true, errors: [] })
      });
    }

    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=13');
  await page.getByRole('button', { name: 'Plan & provision' }).click();

  await page.getByRole('textbox', { name: 'Run name' }).fill('Core Banking reusable job');
  await page.getByRole('button', { name: 'Operation: Subset and mask' }).click();
  await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: /Hybrid by field/ }).click();
  await page.getByRole('textbox', { name: 'Driver rows per application' }).fill(rowLimit == null ? '' : String(rowLimit));

  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
  await routeCard.getByRole('button', { name: 'Choose target database' }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /core-sit/ }).click();
  await routeCard.getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'core_tgt' }).click();

  await routeCard.getByRole('button', { name: 'Load action: Insert' }).click();
  await page.getByRole('dialog', { name: 'Choose load action for Core Banking' }).getByRole('option', { name: /Upsert/ }).click();
  await routeCard.getByRole('button', { name: 'Target preparation: No target preparation' }).click();
  await page.getByRole('dialog', { name: 'Choose target preparation for Core Banking' }).getByRole('option', { name: /Truncate first/ }).click();
  await routeCard.getByRole('button', { name: 'Loader strategy: Automatic loader' }).click();
  await page.getByRole('dialog', { name: 'Choose loader strategy for Core Banking' }).getByRole('option', { name: /Portable JDBC loader/ }).click();

  await routeCard.getByText('Physical table mappings (1)').click();
  const mappingStatus = routeCard.locator('[data-column-mapping-status]');
  await expect(mappingStatus).toContainText('0/3 mapped');
  await routeCard.getByRole('button', { name: 'Map columns' }).click();
  const mapper = page.getByRole('dialog', { name: /Map columns.*customers.*customers/ });
  await expect(mapper.getByText('2/3 mapped')).toBeVisible();
  await mapper.getByRole('button', { name: 'Omit legacy_code and use target default' }).click();
  await mapper.getByRole('button', { name: 'Save column mappings' }).click();
  await expect(mappingStatus).toContainText('2/3 mapped');
  await expect(mappingStatus).toContainText('1 target default');

  await page.getByRole('button', { name: 'Save job' }).click();
  await expect.poll(() => planRequests.length).toBe(1);
  expect(planRequests[0]).toMatchObject({
    name: 'Core Banking reusable job',
    operationType: 'HYBRID',
    maxRows: rowLimit,
    targetEnvironment: 'SIT',
    mode: 'TEMPLATE',
    applicationTargets: [{
      systemName: 'Core Banking',
      targetDataSourceId: 102,
      targetSchema: 'core_tgt',
      loadAction: 'UPSERT',
      targetPrep: 'TRUNCATE',
      loaderStrategy: 'JDBC',
      targetTableMappings: [{ sourceTable: 'customers', targetTable: 'customers' }],
      targetColumnMappings: [
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'customer_id', targetColumn: 'customer_id', mappingAction: 'MAP' },
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'full_name', targetColumn: 'full_name', mappingAction: 'MAP' },
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'legacy_code', targetColumn: null, mappingAction: 'OMIT_DEFAULT' }
      ]
    }]
  });
  await expect(page.getByText('Review frozen execution plan')).toHaveCount(0);
  await expect(page.getByRole('navigation', { name: 'Entity delivery steps' }).getByText('Targets')).toBeVisible();
  await expect.poll(() => enterpriseReads).toBeGreaterThanOrEqual(2);
  await expect(page.getByRole('button', { name: 'Saved job: Core Banking reusable job' })).toBeVisible();

  await page.getByRole('button', { name: 'Operation: Hybrid by field' }).click();
  await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: /Extract only/ }).click();
  await page.getByRole('textbox', { name: 'Driver rows per application' }).fill('17');
  await routeCard.getByRole('button', { name: /core-sit/ }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /scratch-sit/ }).click();
  await routeCard.getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'scratch_tgt' }).click();
  await routeCard.getByRole('button', { name: 'Load action: Upsert' }).click();
  await page.getByRole('dialog', { name: 'Choose load action for Core Banking' }).getByRole('option', { name: /Update/ }).click();

  await page.getByRole('button', { name: 'Saved job: Core Banking reusable job' }).click();
  const savedJobDialog = page.getByRole('dialog', { name: 'Choose saved delivery job' });
  await expect(savedJobDialog.getByRole('option', { name: 'Choose Core Banking reusable job' })).toBeVisible();
  await savedJobDialog.getByRole('option', { name: 'Choose Core Banking reusable job' }).click();

  await expect(page.getByRole('button', { name: 'Operation: Hybrid by field' })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Driver rows per application' })).toHaveValue(rowLimit == null ? '' : String(rowLimit));
  await expect(routeCard.getByRole('button', { name: /core-sit.*POSTGRES/ })).toBeVisible();
  await expect(routeCard.getByRole('button', { name: 'core_tgt' })).toBeVisible();
  await expect(routeCard.getByRole('button', { name: 'Load action: Upsert' })).toBeVisible();
  await expect(routeCard.getByRole('button', { name: 'Target preparation: Truncate first' })).toBeVisible();
  await expect(routeCard.getByRole('button', { name: 'Loader strategy: Portable JDBC loader' })).toBeVisible();
  await expect(mappingStatus).toContainText('1 target default');

  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await expect(page.getByText('Review frozen execution plan')).toBeVisible();
  await expect.poll(() => planRequests.length).toBe(2);
  expect(planRequests[1]).toMatchObject({
    name: 'Core Banking reusable job',
    operationType: 'HYBRID',
    maxRows: rowLimit,
    targetEnvironment: 'SIT',
    mode: 'EXECUTE',
    applicationTargets: [{
      systemName: 'Core Banking',
      targetDataSourceId: 102,
      targetSchema: 'core_tgt',
      loadAction: 'UPSERT',
      targetPrep: 'TRUNCATE',
      loaderStrategy: 'JDBC',
      targetTableMappings: [{ sourceTable: 'customers', targetTable: 'customers' }],
      targetColumnMappings: [
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'customer_id', targetColumn: 'customer_id', mappingAction: 'MAP' },
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'full_name', targetColumn: 'full_name', mappingAction: 'MAP' },
        { sourceTable: 'customers', targetTable: 'customers', sourceColumn: 'legacy_code', targetColumn: null, mappingAction: 'OMIT_DEFAULT' }
      ]
    }]
  });
  if (rowLimit == null) await expect(page.getByText(/No driver row limit\. All eligible rows/)).toBeVisible();
});
}

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
