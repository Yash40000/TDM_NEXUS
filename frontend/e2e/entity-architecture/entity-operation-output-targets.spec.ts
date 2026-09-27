import { expect, test, type Page, type Route } from '@playwright/test';

test('builds a synthetic CSV receiver and exposes its authenticated artifact download', async ({ page }) => {
  test.setTimeout(180_000);
  let planRequest: Record<string, unknown> | null = null;
  await mockOutputWorkspace(page, {
    onPlan: (request) => { planRequest = request; },
    artifact: {
      artifactId: 9001,
      targetType: 'CSV',
      applicationSlice: 'core',
      applicationSliceLabel: 'Core Banking',
      fileName: 'core-banking-export.zip',
      contentType: 'application/zip',
      sizeBytes: 2048,
      sha256: '0123456789abcdef0123456789abcdef',
      rowCount: 1000,
      status: 'AVAILABLE',
      createdAt: '2026-08-23T16:00:00Z',
      expiresAt: '2026-08-30T16:00:00Z'
    }
  });

  await openDelivery(page);
  await chooseSynthetic(page);
  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
  await routeCard.getByRole('button', { name: 'Load action: Insert' }).click();
  await page.getByRole('dialog', { name: 'Choose load action for Core Banking' }).getByRole('option', { name: /Upsert/ }).click();
  await routeCard.getByRole('button', { name: 'Target preparation: No target preparation' }).click();
  await page.getByRole('dialog', { name: 'Choose target preparation for Core Banking' }).getByRole('option', { name: /Truncate first/ }).click();
  await routeCard.getByRole('button', { name: 'Loader strategy: Automatic loader' }).click();
  await page.getByRole('dialog', { name: 'Choose loader strategy for Core Banking' }).getByRole('option', { name: /Portable JDBC loader/ }).click();
  await routeCard.getByRole('button', { name: 'Target type: Database' }).click();
  await page.getByRole('dialog', { name: 'Choose target type for Core Banking' }).getByRole('option', { name: /CSV files/ }).click();

  await expect(routeCard.getByRole('button', { name: /Target type: CSV files/ })).toBeVisible();
  await expect(routeCard.getByRole('button', { name: 'Choose target database' })).toHaveCount(0);
  await routeCard.getByRole('textbox', { name: 'Artifact file name for Core Banking' }).fill('core-banking-export.zip');
  await routeCard.getByRole('button', { name: 'Compression: Automatic' }).click();
  await page.getByRole('dialog', { name: 'Choose artifact compression for Core Banking' }).getByRole('option', { name: /ZIP archive/ }).click();
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  const generationCount = page.getByRole('textbox', { name: 'Exact rows per generated table' });
  await generationCount.fill('');
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeDisabled();
  await expect(page.getByText('Enter a positive whole-number exact row count per generated table.').first()).toBeVisible();
  await generationCount.fill('1000');
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  await page.getByRole('button', { name: 'Build execution plan' }).click();

  await expect.poll(() => planRequest).not.toBeNull();
  expect(planRequest).toMatchObject({
    operationType: 'SYNTHETIC',
    maxRows: 1000,
    applicationTargets: [{
      systemName: 'Core Banking',
      targetType: 'CSV',
      loadAction: 'INSERT',
      targetPrep: 'NONE',
      loaderStrategy: 'AUTO',
      outputConfiguration: {
        fileName: 'core-banking-export.zip',
        compression: 'ZIP',
        includeHeader: true,
        delimiter: ',',
        quoteCharacter: '"',
        encoding: 'UTF-8'
      }
    }]
  });
  await expect(page.getByText('CSV files artifact')).toBeVisible();
  await expect(page.getByText(/core-banking-export\.zip/)).toBeVisible();

  await page.getByRole('button', { name: 'Continue to approval' }).click();
  await page.getByRole('button', { name: 'Continue to run' }).click();
  await page.getByRole('button', { name: 'Launch coordinated run' }).click();

  const outputs = page.getByRole('region', { name: 'Execution output artifacts' });
  await expect(outputs.getByText('Output delivery')).toBeVisible();
  await expect(outputs.getByText('core-banking-export.zip')).toBeVisible();
  const download = outputs.getByRole('link', { name: 'Download core-banking-export.zip' });
  await expect(download).toHaveAttribute('href', '/api/business-entities/execution-plans/44/artifacts/9001/download');
  await expect(download).toHaveAttribute('download', 'core-banking-export.zip');

  await page.getByRole('button', { name: 'Review reconciliation' }).click();
  await page.getByRole('button', { name: 'Reconcile', exact: true }).click();
  const validation = page.locator('.entity-operation-stage').filter({ hasText: 'Validate released data' });
  await expect(validation.getByRole('region', { name: 'Execution output artifacts' }).getByText('core-banking-export.zip')).toBeVisible();
  await expect(validation.getByText('No table samples for this application')).toHaveCount(0);
  await expect(validation.getByRole('button', { name: 'Certify release' })).toBeEnabled();
});

test('keeps unsupported DataScope output honest and builds a governed HTTPS API receiver for generation', async ({ page }) => {
  test.setTimeout(180_000);
  let planRequest: Record<string, unknown> | null = null;
  await mockOutputWorkspace(page, { onPlan: (request) => { planRequest = request; } });

  await openDelivery(page);
  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
  await routeCard.getByRole('button', { name: 'Target type: Database' }).click();
  const chooser = page.getByRole('dialog', { name: 'Choose target type for Core Banking' });
  await expect(chooser.getByRole('option', { name: /Excel workbook/ })).toBeVisible();
  await expect(chooser.getByRole('option', { name: /JSON files/ })).toBeVisible();
  await expect(chooser.getByRole('option', { name: /SQL script/ })).toBeVisible();
  await chooser.getByRole('option', { name: /HTTP API/ }).click();

  await expect(routeCard.getByText('HTTP API currently requires Synthetic generation', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeDisabled();
  await chooseSynthetic(page);
  await routeCard.getByRole('textbox', { name: 'HTTP endpoint URL for Core Banking' }).fill('https://receiver.example.test/v1/test-data?token=raw');
  await routeCard.getByRole('textbox', { name: 'HTTP credential secret reference for Core Banking' }).fill('raw-token');
  await expect(routeCard.getByText('URL query strings are not allowed', { exact: true })).toBeVisible();
  await expect(routeCard.getByText('Use 3-101 uppercase letters, digits, or underscores, starting with a letter', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeDisabled();
  await routeCard.getByRole('textbox', { name: 'HTTP endpoint URL for Core Banking' }).fill('https://receiver.example.test/v1/test-data');
  await routeCard.getByRole('textbox', { name: 'HTTP credential secret reference for Core Banking' }).fill('FORGETDM_TARGET_API_TOKEN');
  await routeCard.getByRole('button', { name: 'HTTP method: POST' }).click();
  await page.getByRole('dialog', { name: 'Choose HTTP method for Core Banking' }).getByRole('option', { name: /PUT/ }).click();
  await routeCard.getByRole('button', { name: 'Delivery mode: Batched delivery' }).click();
  await page.getByRole('dialog', { name: 'Choose API delivery mode for Core Banking' }).getByRole('option', { name: /Single request/ }).click();

  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await expect.poll(() => planRequest).not.toBeNull();
  expect(planRequest).toMatchObject({
    operationType: 'SYNTHETIC',
    applicationTargets: [{
      systemName: 'Core Banking',
      targetType: 'HTTP_API',
      outputConfiguration: {
        endpointUrl: 'https://receiver.example.test/v1/test-data',
        httpMethod: 'PUT',
        contentType: 'application/json',
        deliveryMode: 'SINGLE_REQUEST',
        batchSize: 500,
        timeoutSeconds: 30,
        idempotencyHeader: 'Idempotency-Key',
        secretRef: 'FORGETDM_TARGET_API_TOKEN'
      }
    }]
  });
  await expect(page.getByText('HTTP API')).toBeVisible();
  await expect(page.getByText(/https:\/\/receiver\.example\.test\/v1\/test-data/)).toBeVisible();
});

for (const output of [
  { type: 'XLSX', label: 'Excel workbook', fileName: 'subset-customers.xlsx' },
  { type: 'CSV', label: 'CSV files', fileName: 'subset-customers.csv' },
  { type: 'JSON', label: 'JSON files', fileName: 'subset-customers.json' },
  { type: 'SQL_SCRIPT', label: 'SQL script', fileName: 'subset-customers.sql' }
]) {
  test(`builds subset-and-mask managed ${output.type} output while retaining file validation`, async ({ page }) => {
    test.setTimeout(180_000);
    let planRequest: Record<string, unknown> | null = null;
    await mockOutputWorkspace(page, { onPlan: (request) => { planRequest = request; } });
    await openDelivery(page);
    await page.getByRole('button', { name: /Operation:/ }).click();
    await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: /Subset and mask/ }).click();

    const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
    await routeCard.getByRole('button', { name: 'Target type: Database' }).click();
    await page.getByRole('dialog', { name: 'Choose target type for Core Banking' }).getByRole('option', { name: new RegExp(output.label) }).click();
    await expect(routeCard.getByRole('button', { name: 'Choose target database' })).toHaveCount(0);
    await expect(routeCard.getByText('RECEIVER READY', { exact: true })).toBeVisible();
    const fileName = routeCard.getByRole('textbox', { name: 'Artifact file name for Core Banking' });
    await fileName.fill('../unsafe-output');
    await expect(routeCard.getByText('Path traversal is not allowed', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeDisabled();
    await fileName.fill(output.fileName);
    await expect(routeCard.getByText('RECEIVER READY', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
    await page.getByRole('button', { name: 'Build execution plan' }).click();

    await expect.poll(() => planRequest).not.toBeNull();
    expect(planRequest).toMatchObject({
      operationType: 'SUBSET_MASK',
      applicationTargets: [{
        systemName: 'Core Banking',
        targetType: output.type,
        outputConfiguration: { fileName: output.fileName }
      }]
    });
    await expect(page.getByRole('button', { name: 'Continue to approval' })).toBeVisible();
  });
}

for (const operation of ['Extract only \\(passthrough\\)', 'Hybrid by field']) {
  test(`keeps managed file output blocked for unsupported operation ${operation}`, async ({ page }) => {
    test.setTimeout(180_000);
    let submitted = false;
    await mockOutputWorkspace(page, { onPlan: () => { submitted = true; } });
    await openDelivery(page);
    await page.getByRole('button', { name: /Operation:/ }).click();
    await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: new RegExp(operation) }).click();
    const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
    await routeCard.getByRole('button', { name: 'Target type: Database' }).click();
    await page.getByRole('dialog', { name: 'Choose target type for Core Banking' }).getByRole('option', { name: /CSV files/ }).click();

    await expect(routeCard.getByText('NOT READY', { exact: true })).toBeVisible();
    await expect(routeCard.getByText('CSV files requires Synthetic generation or Subset and mask', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeDisabled();
    expect(submitted).toBe(false);
  });
}

test('restores the legacy SQL receiver alias as a canonical SQL script target', async ({ page }) => {
  test.setTimeout(180_000);
  await mockOutputWorkspace(page, {
    onPlan: () => undefined,
    enterprisePlans: [{
      id: 88,
      entityId: 13,
      name: 'Legacy SQL delivery',
      status: 'TEMPLATE',
      mode: 'TEMPLATE',
      operationType: 'SYNTHETIC',
      targetEnvironment: 'SIT',
      updatedAt: '2026-08-23T12:00:00Z',
      planJson: JSON.stringify({
        operationType: 'SYNTHETIC',
        maxRows: 250,
        applicationSlices: [{
          label: 'Core Banking',
          targetType: 'SQL',
          outputConfiguration: {
            fileName: 'legacy-core.sql',
            compression: 'NONE',
            sqlDialect: 'SQLSERVER',
            insertBatchSize: 75,
            includeDdl: true
          }
        }]
      })
    }]
  });

  await openDelivery(page);
  await page.getByRole('button', { name: 'Saved job: Choose a saved job' }).click();
  await page.getByRole('dialog', { name: 'Choose saved delivery job' }).getByRole('option', { name: /Legacy SQL delivery/ }).click();
  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
  await expect(routeCard.getByRole('button', { name: 'Target type: SQL script' })).toBeVisible();
  await expect(routeCard.getByRole('textbox', { name: 'Artifact file name for Core Banking' })).toHaveValue('legacy-core.sql');
  await expect(routeCard.getByRole('button', { name: 'SQL dialect: SQL Server' })).toBeVisible();
  await expect(routeCard.getByLabel('Rows per SQL commit for Core Banking')).toHaveValue('75');
  await expect(routeCard.getByRole('button', { name: /^Compression:/ })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
});

test('renders each output target when application cards share one synthetic run key', async ({ page }) => {
  test.setTimeout(180_000);
  const duplicateKeyWarnings: string[] = [];
  page.on('console', (message) => {
    if (message.type() === 'error' && message.text().includes('Encountered two children with the same key')) {
      duplicateKeyWarnings.push(message.text());
    }
  });
  await mockOutputWorkspace(page, {
    onPlan: () => undefined,
    statusApplications: [
      {
        runKey: 'SYNTHETIC:shared-run',
        runId: 'shared-run',
        applicationSlice: 'core',
        applicationSliceLabel: 'Core Banking CSV',
        targetType: 'CSV',
        status: 'COMPLETED',
        rowsProcessed: 1000
      },
      {
        runKey: 'SYNTHETIC:shared-run',
        runId: 'shared-run',
        applicationSlice: 'cards',
        applicationSliceLabel: 'Card Servicing Excel',
        targetType: 'XLSX',
        status: 'COMPLETED',
        rowsProcessed: 1000
      }
    ]
  });

  await openDelivery(page);
  await chooseSynthetic(page);
  const routeCard = page.locator('.entity-route-card').filter({ hasText: 'Core Banking' });
  await routeCard.getByRole('button', { name: 'Target type: Database' }).click();
  await page.getByRole('dialog', { name: 'Choose target type for Core Banking' }).getByRole('option', { name: /CSV files/ }).click();
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await page.getByRole('button', { name: 'Continue to approval' }).click();
  await page.getByRole('button', { name: 'Continue to run' }).click();
  await page.getByRole('button', { name: 'Launch coordinated run' }).click();

  const monitor = page.locator('.entity-run-grid');
  await expect(monitor.getByText('Core Banking CSV')).toBeVisible();
  await expect(monitor.getByText('Card Servicing Excel')).toBeVisible();
  expect(duplicateKeyWarnings).toEqual([]);
});

async function openDelivery(page: Page) {
  await page.goto('/entity-architecture?entityId=13');
  await page.getByRole('button', { name: 'Plan & provision' }).click();
}

async function chooseSynthetic(page: Page) {
  const operation = page.getByRole('button', { name: /Operation:/ });
  await operation.click();
  await page.getByRole('dialog', { name: 'Choose delivery operation' }).getByRole('option', { name: /Synthetic generation/ }).click();
}

async function mockOutputWorkspace(page: Page, options: {
  onPlan: (request: Record<string, unknown>) => void;
  artifact?: Record<string, unknown>;
  enterprisePlans?: Array<Record<string, unknown>>;
  statusApplications?: Array<Record<string, unknown>>;
}) {
  let serverPlan: Record<string, unknown> | null = null;
  let executionStatus = 'COMPLETED';
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (url.pathname === '/api/auth/me') return json(route, {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    });
    if (url.pathname === '/api/entity-architectures') return json(route, [{
      entityId: 13,
      name: 'Receiver delivery',
      status: 'PUBLISHED',
      currentVersionNo: 1,
      publishedVersionNo: 1,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (url.pathname === '/api/entity-architectures/13') return json(route, {
      entityId: 13,
      name: 'Receiver delivery',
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
      planMode: 'GENERATE'
    });
    if (url.pathname === '/api/discovery/graph/2') return json(route, { nodes: [{ id: 'customers' }], edges: [] });
    if (url.pathname === '/api/business-entities/13') return json(route, {
      entity: { id: 13, name: 'Receiver delivery', primaryDatasetId: 501 },
      members: [{ applicationId: 'core', systemName: 'Core Banking', dataSourceId: 2, schemaName: 'core_src', tableName: 'customers', datasetId: 501 }]
    });
    if (url.pathname === '/api/datasets/501/drift') return json(route, {
      datasetId: 501,
      baselineRequired: false,
      blocking: false,
      baseline: { id: 1501, version: 1, fingerprint: 'fixture-core', reason: 'Accepted test fixture', acceptedBy: 'admin' }
    });
    if (url.pathname === '/api/business-entities/13/enterprise') return json(route, { executionPlans: options.enterprisePlans || [] });
    if (url.pathname === '/api/datasources') return json(route, [
      { id: 2, version: 1, name: 'core-source', kind: 'POSTGRES', role: 'SOURCE', environment: 'PROD' },
      { id: 102, version: 1, name: 'core-sit', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' }
    ]);
    if (url.pathname === '/api/policies') return json(route, []);
    if (url.pathname === '/api/datasources/native-loaders') return json(route, [{ engine: 'POSTGRES', strategy: 'COPY', ready: true }]);
    if (url.pathname === '/api/business-entities/13/execution-plans' && method === 'POST') {
      const request = route.request().postDataJSON() as Record<string, unknown>;
      options.onPlan(request);
      const applicationTarget = (request.applicationTargets as Array<Record<string, unknown>>)[0];
      serverPlan = {
        id: 44,
        entityId: 13,
        name: request.name,
        status: 'APPROVED',
        planJson: JSON.stringify({
          operationType: request.operationType,
          maxRows: request.maxRows,
          applicationSlices: [{
            label: 'Core Banking',
            sourceDataSourceName: 'core-source',
            tableCount: 1,
            ...applicationTarget
          }]
        }),
        validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true, errors: [] })
      };
      return json(route, serverPlan);
    }
    if (url.pathname === '/api/business-entities/execution-plans/44' && method === 'GET') return json(route, serverPlan);
    if (url.pathname === '/api/business-entities/execution-plans/44/launch' && method === 'POST') return json(route, { planId: 44, status: 'RUNNING' });
    if (url.pathname === '/api/business-entities/execution-plans/44/status') return json(route, {
      planId: 44,
      status: executionStatus,
      reconciliation: executionStatus === 'RECONCILED' ? { status: 'PASSED', reconciledAt: '2026-08-23T16:05:00Z' } : {},
      applications: options.statusApplications || [{
        runKey: 'SYNTHETIC:77',
        runId: 77,
        applicationSlice: 'core',
        applicationSliceLabel: 'Core Banking',
        sourceDataSourceName: 'core-source',
        targetType: options.artifact?.targetType || 'CSV',
        status: 'COMPLETED',
        rowsProcessed: 1000,
        message: 'Output completed',
        tableStates: [{ table: 'customers', state: 'COMPLETED', rowsProcessed: 1000, plannedRows: 1000 }]
      }]
    });
    if (url.pathname === '/api/business-entities/execution-plans/44/reconcile' && method === 'POST') {
      executionStatus = 'RECONCILED';
      return json(route, {
        planId: 44,
        status: executionStatus,
        reconciliation: { status: 'PASSED', reconciledAt: '2026-08-23T16:05:00Z' },
        applications: [{ runKey: 'SYNTHETIC:77', runId: 77, applicationSlice: 'core', applicationSliceLabel: 'Core Banking', targetType: options.artifact?.targetType || 'CSV', status: 'COMPLETED', rowsProcessed: 1000 }]
      });
    }
    if (url.pathname === '/api/business-entities/execution-plans/44/samples') return json(route, {
      planId: 44,
      status: 'READY',
      source: 'OUTPUT_EVIDENCE',
      generatedAt: '2026-08-23T16:06:00Z',
      reviewToken: 'output-review-token',
      coverage: { complete: true, expectedTables: 0, sampledTables: 0, errorTables: 0 },
      applications: [{
        applicationSlice: 'core',
        label: 'Core Banking',
        targetType: options.artifact?.targetType || 'CSV',
        status: 'READY',
        required: true,
        evidenceScope: 'OUTPUT_METADATA_ONLY',
        coverage: { complete: true, expectedTables: 0, sampledTables: 0, errorTables: 0 },
        tables: [],
        artifacts: options.artifact ? [options.artifact] : []
      }]
    });
    if (url.pathname === '/api/business-entities/execution-plans/44/artifacts') return json(route, {
      planId: 44,
      status: 'COMPLETED',
      items: options.artifact ? [options.artifact] : []
    });
    return json(route, []);
  });
}

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
