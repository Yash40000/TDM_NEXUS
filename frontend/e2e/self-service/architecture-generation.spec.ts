import { expect, test } from '@playwright/test';

test('QA reviews a customer-root proposal before a governed run is submitted', async ({ page }) => {
  test.setTimeout(45_000);
  const writes: string[] = [];
  let statusReads = 0;
  const design = {
    id: 'generation-review-1', entityId: 19, entityName: 'Insurance demo - Customer Policy Billing Claim - demo 1',
    architectureVersion: 2, scenario: 'Create 1000 new customers with linked policies and billing accounts',
    rootCount: 1000, rootTableKey: 'policy.pc_customer', status: 'PREVIEW', designSource: 'RULE_CATALOG',
    tables: [
      { tableKey: 'policy.pc_customer', applicationId: 'policy', applicationLabel: 'Policy', table: 'pc_customer', rows: 1000, included: true },
      { tableKey: 'policy.pc_policy', applicationId: 'policy', applicationLabel: 'Policy', table: 'pc_policy', rows: 1000, included: true },
      { tableKey: 'billing.bc_account', applicationId: 'billing', applicationLabel: 'Billing', table: 'bc_account', rows: 1000, included: true },
    ],
    columns: [
      { tableKey: 'policy.pc_customer', column: 'customer_id', dataType: 'VARCHAR', length: 40, scale: 0, nullable: false, relationshipKey: true, generator: 'SEQUENCE', param1: 'T', param2: null, reason: 'Unique key', needsReview: false },
      { tableKey: 'billing.bc_account', column: 'customer_name', dataType: 'VARCHAR', length: 120, scale: 0, nullable: false, relationshipKey: false, generator: 'LOOKUP', param1: 'full_name', param2: 'party_key', reason: 'Shared identity', needsReview: false },
    ],
    targets: [
      { applicationId: 'policy', datasetId: 11, targetDataSourceId: 22, targetSchema: 'qa_pc', loadAction: 'INSERT' },
      { applicationId: 'billing', datasetId: 12, targetDataSourceId: 22, targetSchema: 'qa_bc', loadAction: 'INSERT' },
    ],
    identityLinks: [{ parentTableKey: 'policy.pc_customer', parentColumn: 'party_key', childTableKey: 'billing.bc_account', childColumn: 'party_key', parentAttribute: 'full_name', childAttribute: 'customer_name' }],
    warnings: [], planId: null, runId: null,
  };
  await page.route('**/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    const respond = (value: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(value) });
    if (path === '/api/auth/me') return respond({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all', 'assistant.use', 'provision.run'], groups: [] } });
    if (path === '/api/agent/requirements' && method === 'GET') return respond([]);
    if (path === '/api/agent/requirements/ai-options') return respond({ hostedEgressEnabled: false, options: [] });
    if (path === '/api/self-service/architecture-generation/architectures') return respond([{ entityId: 19, name: design.entityName, domain: 'Insurance', status: 'PUBLISHED', currentVersionNo: 2, applicationCount: 2, tableCount: 3 }]);
    if (path === '/api/self-service/architecture-generation/targets') return respond([{ id: 22, name: 'Insurance demo QA target', engine: 'H2', environment: 'QA' }]);
    if (path === '/api/self-service/architecture-generation/generators') return respond([{ name: 'SEQUENCE', label: 'Sequence', readiness: 'AVAILABLE' }]);
    if (path === '/api/self-service/architecture-generation' && method === 'GET') return respond([]);
    if (path === '/api/demo/guidewire/manifest') return respond({ installed: true });
    if (path === '/api/demo/guidewire/qa-customers') return respond([{ customer_id: '12001', full_name: 'Fictional Customer', policy_count: 1, account_count: 1, claim_count: 1 }]);
    if (path === '/api/demo/guidewire/qa-customers/12001') return respond({ present: true, scope: 'QA', customer: { customer_id: '12001', full_name: 'Fictional Customer' }, policy: { policy_number: 'POL-12001', customer_id: '12001', status: 'ACTIVE' }, billingAccounts: [{ account_id: 'ACC-12001', policy_number: 'POL-12001' }], claims: [] });
    if (path.startsWith('/api/demo/guidewire/cases/')) return respond({ present: false, scope: 'QA' });
    if (path.endsWith('/preview') && method === 'POST') { writes.push('preview'); return respond(design); }
    if (path.endsWith('/review') && method === 'POST') { writes.push('review'); return respond({ ...design, status: 'REVIEWED' }); }
    if (path.endsWith('/launch') && method === 'POST') { writes.push('launch'); return respond({ ...design, status: 'SUBMITTED', planId: 81, runId: 'run-1' }); }
    if (path.endsWith('/status')) {
      statusReads += 1;
      return respond(statusReads < 2 ? { status: 'RUNNING', applications: [{ applicationSliceLabel: 'Policy', status: 'RUNNING', rowsProcessed: 5, executionMetrics: { rowsTotal: 2000 } }] }
        : { status: 'COMPLETED', applications: [
          { applicationSliceLabel: 'Policy', targetType: 'DATABASE', status: 'COMPLETED', rowsProcessed: 2000, executionMetrics: { rowsTotal: 2000 }, tableStates: [{ table: 'pc_customer', rowsProcessed: 1000, plannedRows: 1000 }] },
          { applicationSliceLabel: 'Policy spreadsheet', targetType: 'XLSX', status: 'COMPLETED', rowsProcessed: 2000, executionMetrics: { rowsTotal: 2000 }, outputEvidence: { fileName: 'self-service-generation-review-1-application-1.xlsx', rowCount: 2000, downloadUrl: '/api/business-entities/execution-plans/81/artifacts/17/download' } },
        ] });
    }
    if (path.endsWith('/catalog') || path.endsWith('/orders') || path.endsWith('/products') || path.endsWith('/candidates')) return respond([]);
    if (path.endsWith('/metrics')) return respond({ visibleRequests: 0, statusCounts: {}, averageFulfillmentSeconds: 0, scope: 'USER' });
    return respond({});
  });

  await page.goto('/self-service');
  await page.getByRole('tab', { name: 'Generate from request' }).click();
  await page.getByLabel('QA request').fill(design.scenario);
  await expect(page.getByLabel('Root records')).toHaveValue('1,000');
  await page.getByRole('button', { name: 'Prepare proposal' }).click();
  await expect(page.getByText('3 tables · 3,000 total rows')).toBeVisible();
  await expect(page.getByText(/Shared identity: policy.pc_customer.party_key/)).toBeVisible();
  expect(writes).toEqual(['preview']);
  await page.getByRole('button', { name: 'Approve this design for planning' }).click();
  expect(writes).toEqual(['preview', 'review']);
  await page.getByRole('button', { name: 'Create plan and launch reviewed data' }).click();
  expect(writes).toEqual(['preview', 'review', 'launch']);
  await expect(page.getByText('2,000 / 2,000 rows delivered')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Download Policy spreadsheet XLSX' })).toHaveAttribute('href', '/api/business-entities/execution-plans/81/artifacts/17/download');
  await expect(page.getByRole('link', { name: 'Open QA insurance app' })).toHaveAttribute('href', '/insurance-sim');
  await page.getByRole('link', { name: 'Open QA insurance app' }).click();
  await expect(page).toHaveURL(/\/insurance-sim/);
  await expect(page.getByRole('button', { name: '12001 Fictional Customer 1' })).toBeVisible();
  await expect(page.getByText('POL-12001').first()).toBeVisible();
});
