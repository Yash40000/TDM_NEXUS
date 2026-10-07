import { expect, test } from '@playwright/test';

test('plan and provision keeps searchable route controls usable across wide and compact layouts', async ({ page }) => {
  test.setTimeout(240_000);
  let releaseCompiledDatasets: () => void = () => undefined;
  const compiledDatasetsGate = new Promise<void>((resolve) => { releaseCompiledDatasets = () => resolve(); });
  let compiledDatasetsFulfilled = false;
  let driftRequestCount = 0;
  const fixtureColumns: Record<string, string[]> = {
    customers: ['customer_id'], accounts: ['account_id', 'customer_id'], loans: ['loan_id', 'customer_id'],
    cards: ['card_id', 'customer_id'], card_transactions: ['transaction_id', 'card_id']
  };

  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());

    if (url.pathname === '/api/auth/me') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          authenticated: true,
          user: {
            userId: 1,
            username: 'admin',
            displayName: 'Platform Admin',
            roles: ['ADMIN'],
            permissions: ['admin.all'],
            groups: [],
            admin: true
          }
        })
      });
    }

    if (url.pathname === '/api/entity-architectures') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          {
            entityId: 13,
            name: 'Banking customer delivery',
            domain: 'Banking',
            status: 'PUBLISHED',
            currentVersionNo: 4,
            publishedVersionNo: 4,
            applicationCount: 2,
            tableCount: 5,
            updatedAt: '2026-08-22T14:00:00Z'
          }
        ])
      });
    }

    if (url.pathname === '/api/entity-architectures/13') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          entityId: 13,
          name: 'Banking customer delivery',
          description: 'Coordinated customer, account, loan, and card delivery',
          domain: 'Banking',
          status: 'PUBLISHED',
          currentVersionNo: 4,
          publishedVersionNo: 4,
          root: { sliceId: 'banking-core', table: 'customers', column: 'customer_id' },
          applications: [
            {
              id: 'banking-core',
              label: 'Retail Banking Core',
              dataSourceId: 2,
              dataSourceName: 'banking-postgres',
              schema: 'core_banking',
              tables: ['customers', 'accounts', 'loans']
            },
            {
              id: 'card-servicing',
              label: 'Card Servicing',
              dataSourceId: 3,
              dataSourceName: 'cards-oracle',
              schema: 'CARD_BANKING',
              tables: ['cards', 'card_transactions']
            }
          ],
          relationships: [
            {
              id: 'customer-card-owner',
              parentSliceId: 'banking-core',
              parentTable: 'customers',
              parentColumn: 'customer_id',
              childSliceId: 'card-servicing',
              childTable: 'cards',
              childColumn: 'customer_id',
              kind: 'PARENT_CHILD',
              source: 'ENTITY_ARCHITECTURE',
              preference: 'TOOL',
              q1: true,
              q2: true,
              enabled: true
            }
          ],
          fieldRules: Object.entries(fixtureColumns).flatMap(([table, columns]) => columns.map((column) => ({
            sliceId: ['cards', 'card_transactions'].includes(table) ? 'card-servicing' : 'banking-core',
            table, column, executionAction: 'GENERATE', generator: 'SEQUENCE',
            generatorParam1: '1', generatorParam2: '0'
          }))),
          tablePlans: [],
          layout: { nodes: {}, groups: {} },
          expandedTableIds: [],
          planMode: 'MIXED'
        })
      });
    }

    if (url.pathname === '/api/business-entities/13') {
      return compiledDatasetsGate.then(() => {
        compiledDatasetsFulfilled = true;
        return route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            entity: { id: 13, name: 'Banking customer delivery', primaryDatasetId: 501 },
            members: [
              { systemName: 'Retail Banking Core', dataSourceId: 2, schemaName: 'core_banking', datasetId: 501 },
              { systemName: 'Card Servicing', dataSourceId: 3, schemaName: 'CARD_BANKING', datasetId: 502 }
            ]
          })
        });
      });
    }

    if (url.pathname === '/api/datasets/501/drift' || url.pathname === '/api/datasets/502/drift') {
      driftRequestCount += 1;
      const datasetId = Number(url.pathname.split('/')[3]);
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          datasetId,
          baselineRequired: false,
          blocking: false,
          baseline: { id: datasetId + 1000, version: 1, fingerprint: `fixture-${datasetId}`, reason: 'Accepted fixture', acceptedBy: 'admin', acceptedAt: '2026-08-22T14:00:00Z' }
        })
      });
    }

    if (url.pathname === '/api/discovery/graph/2') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          nodes: [{ id: 'customers' }, { id: 'accounts' }, { id: 'loans' }],
          edges: [
            { id: 'customers-accounts', from: 'customers', to: 'accounts', pkColumn: 'customer_id', fkColumn: 'customer_id' },
            { id: 'customers-loans', from: 'customers', to: 'loans', pkColumn: 'customer_id', fkColumn: 'customer_id' }
          ]
        })
      });
    }

    if (url.pathname === '/api/discovery/graph/3') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          nodes: [{ id: 'cards' }, { id: 'card_transactions' }],
          edges: [{ id: 'cards-transactions', from: 'cards', to: 'card_transactions', pkColumn: 'card_id', fkColumn: 'card_id' }]
        })
      });
    }

    if (url.pathname === '/api/datasources') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          { id: 2, version: 1, name: 'banking-postgres', kind: 'POSTGRES', role: 'SOURCE', environment: 'PROD' },
          { id: 3, version: 1, name: 'cards-oracle', kind: 'ORACLE', role: 'SOURCE', environment: 'PROD' },
          { id: 102, version: 1, name: 'banking-sit-postgres', kind: 'POSTGRES', role: 'TARGET', environment: 'SIT' },
          { id: 103, version: 1, name: 'cards-sit-oracle', kind: 'ORACLE', role: 'TARGET', environment: 'SIT' }
        ])
      });
    }

    if (url.pathname === '/api/policies') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([{ id: 7, name: 'Banking privacy policy' }])
      });
    }

    if (url.pathname === '/api/datasources/native-loaders') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          { engine: 'POSTGRES', strategy: 'COPY', ready: true },
          { engine: 'ORACLE', strategy: 'SQL*Loader', ready: true }
        ])
      });
    }

    if (url.pathname === '/api/datasources/102/schemas') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify([{ schema: 'core_banking_tgt' }]) });
    }

    if (url.pathname === '/api/datasources/103/schemas') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify([{ schema: 'CARD_BANKING_TGT' }]) });
    }

    if (/^\/api\/datasources\/(2|3|102|103)\/tables\/[^/]+\/columns$/.test(url.pathname)) {
      const table = url.pathname.split('/')[5];
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(
        (fixtureColumns[table] || []).map((column) => ({ column, type: 'BIGINT', nullable: false }))
      ) });
    }

    if (url.pathname === '/api/business-entities/13/execution-plans' && route.request().method() === 'POST') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          id: 44,
          entityId: 13,
          name: 'Banking customer delivery SIT delivery',
          status: 'APPROVED',
          planJson: JSON.stringify({
            maxRows: 1000,
            applicationSlices: [
              {
                sliceKey: 'dataset-501-target-102',
                label: 'Retail Banking Core',
                sourceDataSourceName: 'banking-postgres',
                targetDataSourceName: 'banking-sit-postgres',
                targetSchema: 'core_banking_tgt',
                route: 'POSTGRES -> POSTGRES',
                loadAction: 'INSERT',
                targetPrep: 'NONE',
                loaderStrategy: { strategy: 'JDBC_MULTI_ROW' },
                targetTableMappings: [{ sourceTable: 'customers', targetTable: 'customers' }]
              },
              {
                sliceKey: 'dataset-502-target-103',
                label: 'Card Servicing',
                sourceDataSourceName: 'cards-oracle',
                targetDataSourceName: 'cards-sit-oracle',
                targetSchema: 'CARD_BANKING_TGT',
                route: 'ORACLE -> ORACLE',
                loadAction: 'REPLACE',
                targetPrep: 'TRUNCATE',
                loaderStrategy: { strategy: 'JDBC_BATCH' },
                targetTableMappings: [{ sourceTable: 'cards', targetTable: 'CARDS' }]
              }
            ]
          }),
          validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true, errors: [] })
        })
      });
    }

    if (url.pathname === '/api/business-entities/execution-plans/44' && route.request().method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ id: 44, entityId: 13, name: 'Banking customer delivery SIT delivery', status: 'APPROVED', planJson: '{}', validationJson: JSON.stringify({ ready: true, adminApprovalBypass: true }) }) });
    }

    if (url.pathname === '/api/business-entities/execution-plans/44/launch' && route.request().method() === 'POST') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ status: 'SUBMITTED' }) });
    }

    if (url.pathname === '/api/business-entities/execution-plans/44/status') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          planId: 44,
          status: 'FAILED',
          applications: [
            {
              jobId: 123,
              applicationSliceLabel: 'Retail Banking Core',
              name: 'Retail Banking Core run',
              status: 'FAILED',
              rowsProcessed: 40,
              message: 'Connection reset while loading the target',
              sourceDataSourceName: 'banking-postgres',
              targetDataSourceName: 'banking-sit-postgres',
              specJson: JSON.stringify({ targetSchema: 'core_banking_tgt', loadAction: 'INSERT', targetPrep: 'NONE', effectiveLoaderStrategy: 'JDBC_MULTI_ROW' }),
              tableStatesJson: JSON.stringify([{ table: '__meta__', jobPhase: 'PROVISION' }, { table: 'customers', state: 'FAILED', rowsDone: 40, rowsTotal: 100 }]),
              executionMetricsJson: JSON.stringify({ currentTable: 'customers', loaderStrategy: 'JDBC_MULTI_ROW', resumable: true, chunksCommitted: 1 })
            },
            {
              jobId: 124,
              applicationSliceLabel: 'Card Servicing',
              name: 'Card Servicing run',
              status: 'FAILED',
              rowsProcessed: 0,
              message: 'Oracle target FTDM_BANK_CARDS_TGT.CARD_CUSTOMERS returned no visible columns for target user BE_CARDS. TDM Nexus will not auto-create a table in another Oracle schema because a missing table is indistinguishable from missing object privileges.',
              sourceDataSourceName: 'cards-oracle',
              targetDataSourceName: 'cards-sit-oracle',
              specJson: JSON.stringify({ targetSchema: 'CARD_BANKING_TGT', loadAction: 'REPLACE', targetPrep: 'TRUNCATE', effectiveLoaderStrategy: 'JDBC_BATCH' }),
              tableStatesJson: JSON.stringify([{ table: '__meta__', jobPhase: 'PROVISION' }, { table: 'CARD_CUSTOMERS', state: 'FAILED', rowsDone: 0, rowsTotal: 3 }]),
              executionMetricsJson: JSON.stringify({ loaderStrategy: 'JDBC_MULTI_ROW', resumable: true, chunksCommitted: 0 })
            }
          ]
        })
      });
    }

    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.setViewportSize({ width: 1892, height: 947 });
  await page.goto('/entity-architecture?entityId=13');
  await expect(page.getByText('Banking customer delivery / published')).toBeVisible();

  await page.getByRole('button', { name: 'Plan & provision' }).click();
  await expect(page.getByRole('navigation', { name: 'Entity delivery steps' })).toBeVisible();

  const operationTrigger = page.getByRole('button', { name: 'Operation: Subset and mask' });
  await expect(operationTrigger).toBeVisible();
  await expect(operationTrigger.locator('.architecture-search-choice-value')).toHaveText('Subset and mask');
  const operationGeometry = await operationTrigger.evaluate((element) => ({
    width: element.getBoundingClientRect().width,
    clipped: element.scrollWidth > element.clientWidth + 1
  }));
  expect(operationGeometry.width).toBeGreaterThanOrEqual(240);
  expect(operationGeometry.clipped).toBe(false);

  await operationTrigger.click();
  const operationDialog = page.getByRole('dialog', { name: 'Choose delivery operation' });
  await operationDialog.getByPlaceholder('Search mask, generate, extract, or passthrough').fill('synt');
  await operationDialog.getByRole('option', { name: /Synthetic generation/ }).click();
  releaseCompiledDatasets();

  const syntheticOperationTrigger = page.getByRole('button', { name: 'Operation: Synthetic generation' });
  await expect(syntheticOperationTrigger).toBeVisible();
  const syntheticOperationValue = syntheticOperationTrigger.locator('.architecture-search-choice-value');
  await expect(syntheticOperationValue).toHaveText('Synthetic generation');
  expect(await syntheticOperationValue.evaluate((element) => element.scrollWidth <= element.clientWidth + 1)).toBe(true);
  await expect(page.getByText('GENERATE fields use their configured generators; source values are not used for generated fields.', { exact: true })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Exact rows per generated table' })).toHaveValue('1,000');
  await expect(page.getByText(/Source baseline not required for generation/)).toBeVisible();
  await expect(page.getByText('Retail Banking Core · BASELINE v1')).toHaveCount(0);
  await expect(page.getByText('Card Servicing · BASELINE v1')).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Capture missing baselines' })).toHaveCount(0);
  await expect.poll(() => compiledDatasetsFulfilled).toBe(true);
  await page.waitForTimeout(100);
  expect(driftRequestCount).toBe(0);

  await syntheticOperationTrigger.click();
  const subsetDialog = page.getByRole('dialog', { name: 'Choose delivery operation' });
  await subsetDialog.getByPlaceholder('Search mask, generate, extract, or passthrough').fill('subset');
  await subsetDialog.getByRole('option', { name: /Subset and mask/ }).click();
  await expect(page.getByText('Source schema checks', { exact: true }).locator('..')).toContainText('Ready');
  await page.getByText('Source schema checks', { exact: true }).click();
  await expect(page.getByText('Retail Banking Core · BASELINE v1')).toBeVisible();
  await expect(page.getByText('Card Servicing · BASELINE v1')).toBeVisible();
  await expect.poll(() => driftRequestCount).toBe(2);

  await page.getByRole('button', { name: 'Operation: Subset and mask' }).click();
  const restoreSyntheticDialog = page.getByRole('dialog', { name: 'Choose delivery operation' });
  await restoreSyntheticDialog.getByPlaceholder('Search mask, generate, extract, or passthrough').fill('synt');
  await restoreSyntheticDialog.getByRole('option', { name: /Synthetic generation/ }).click();
  await expect(page.getByText(/Source baseline not required for generation/)).toBeVisible();

  const firstRoute = page.locator('.entity-route-card').filter({ hasText: 'Retail Banking Core' });
  await expect(firstRoute).toBeVisible();
  const loaderTrigger = firstRoute.getByRole('button', { name: 'Loader strategy: Automatic loader' });
  await loaderTrigger.click();
  const loaderDialog = page.getByRole('dialog', { name: 'Choose loader strategy for Retail Banking Core' });
  await loaderDialog.getByPlaceholder('Search loader strategies').fill('jdbc');
  await loaderDialog.getByRole('option', { name: /Portable JDBC loader/ }).click();
  await expect(firstRoute.getByRole('button', { name: 'Loader strategy: Portable JDBC loader' })).toBeVisible();

  const routeGeometry = await firstRoute.evaluate((card) => {
    const editor = card.querySelector<HTMLElement>('.entity-route-target-editor');
    if (!editor) return null;
    return {
      cardWidth: card.getBoundingClientRect().width,
      editorWidth: editor.getBoundingClientRect().width
    };
  });
  expect(routeGeometry).not.toBeNull();
  expect(routeGeometry!.editorWidth / routeGeometry!.cardWidth).toBeGreaterThan(0.92);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBeLessThanOrEqual(2);

  await page.setViewportSize({ width: 820, height: 900 });
  await expect(syntheticOperationTrigger).toBeVisible();
  await expect(firstRoute.getByRole('button', { name: 'Loader strategy: Portable JDBC loader' })).toBeVisible();

  const stepGeometry = await page.getByRole('navigation', { name: 'Entity delivery steps' }).evaluate((steps) => ({
    height: steps.getBoundingClientRect().height,
    clientWidth: steps.clientWidth,
    scrollWidth: steps.scrollWidth,
    display: getComputedStyle(steps).display
  }));
  expect(stepGeometry.display).toBe('flex');
  expect(stepGeometry.height).toBeLessThan(70);
  expect(stepGeometry.scrollWidth).toBeGreaterThan(stepGeometry.clientWidth);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBeLessThanOrEqual(2);

  await firstRoute.getByRole('button', { name: 'Choose target database' }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /banking-sit-postgres/ }).click();
  await firstRoute.getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'core_banking_tgt' }).click();

  const oracleRoute = page.locator('.entity-route-card').filter({ hasText: 'Card Servicing' });
  await oracleRoute.getByRole('button', { name: 'Choose target database' }).click();
  await page.getByRole('dialog', { name: 'Choose target database' }).getByRole('button', { name: /cards-sit-oracle/ }).click();
  await oracleRoute.getByRole('button', { name: 'Choose schema' }).click();
  await page.getByRole('dialog', { name: 'Choose target schema' }).getByRole('button', { name: 'CARD_BANKING_TGT' }).click();

  for (const [card, tables] of [[firstRoute, ['customers', 'accounts', 'loans']], [oracleRoute, ['cards', 'card_transactions']]] as const) {
    await card.getByText(`Physical table mappings (${tables.length})`, { exact: true }).click();
    for (const table of tables) {
      const mapping = card.locator('.entity-route-table-mapping').filter({ has: page.getByRole('textbox', { name: `Target table for ${table}`, exact: true }) });
      await mapping.getByRole('button', { name: 'Map columns', exact: true }).click();
      const mapper = page.getByRole('dialog', { name: new RegExp(`Map columns.*${table}`) });
      await expect(mapper.getByRole('button', { name: 'Save column mappings' })).toBeEnabled();
      await mapper.getByRole('button', { name: 'Save column mappings' }).click();
    }
  }
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeEnabled();
  await page.getByRole('button', { name: 'Build execution plan' }).click();
  await expect(page.getByText('Review frozen execution plan')).toBeVisible();
  await page.getByRole('button', { name: 'Continue to approval' }).click();
  await page.getByRole('button', { name: 'Continue to run' }).click();
  await page.getByRole('button', { name: 'Launch coordinated run' }).click();

  const coreRun = page.locator('.entity-run-grid article').filter({ hasText: 'Retail Banking Core run' });
  await expect(coreRun).toContainText('PROVISION');
  await expect(coreRun).toContainText('Target banking-sit-postgres · schema core_banking_tgt · INSERT / NONE · JDBC_MULTI_ROW');
  await coreRun.getByRole('button', { name: 'Retry application' }).click();
  const retryDialog = page.getByRole('dialog', { name: 'Retry frozen application route' });
  await expect(retryDialog).toContainText('exact target route frozen in this approved execution plan');
  await expect(retryDialog).toContainText('Target banking-sit-postgres · schema core_banking_tgt');
  await expect(retryDialog).toContainText('Loader JDBC_MULTI_ROW · INSERT / NONE');
  await expect(retryDialog.getByRole('button', { name: 'Retry frozen route' })).toBeVisible();
  await retryDialog.getByRole('button', { name: 'Cancel' }).click();

  const oracleRun = page.locator('.entity-run-grid article').filter({ hasText: 'Card Servicing run' });
  await expect(oracleRun).toContainText('returned no visible columns for target user BE_CARDS');
  await expect(oracleRun).toContainText('Target cards-sit-oracle · schema CARD_BANKING_TGT · REPLACE / TRUNCATE · JDBC_BATCH');
  await expect(oracleRun.getByRole('button', { name: 'Retry application' })).toHaveCount(0);
  await expect(oracleRun).toContainText('Retrying it unchanged would repeat the same failure');
  await oracleRun.getByRole('button', { name: 'Return to Targets and rebuild' }).click();
  await expect(page.getByText('Route each application')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Build execution plan' })).toBeVisible();
});
