import { expect, test } from '@playwright/test';

test('deep links override stale browser state and the picker switches saved entity applications', async ({ page }) => {
  test.setTimeout(240_000);
  const requestedEntityIds: number[] = [];
  const workspace = (
    entityId: number,
    name: string,
    applicationId: string,
    dataSourceId: number,
    table: string
  ) => ({
    entityId,
    name,
    description: `${name} architecture`,
    domain: entityId === 42 ? 'Customer' : 'Order management',
    status: 'PUBLISHED',
    currentVersionNo: entityId === 42 ? 3 : 5,
    publishedVersionNo: entityId === 42 ? 3 : 5,
    root: { sliceId: applicationId, table, column: `${table}_id` },
    applications: [{
      id: applicationId,
      label: `${name} source`,
      dataSourceId,
      dataSourceName: `${name} database`,
      schema: 'public',
      tables: [table]
    }],
    relationships: [],
    fieldRules: [],
    tablePlans: [],
    layout: { nodes: {}, groups: {} },
    expandedTableIds: [],
    planMode: 'PASSTHROUGH'
  });

  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.entity-id', '7');
    localStorage.setItem('forgetdm.entity-architecture.model-name', JSON.stringify('Stale local entity'));
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('PUBLISHED'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{
      id: 'stale-local',
      label: 'Stale local source',
      dataSourceId: 99,
      dataSourceName: 'old database',
      schema: 'legacy',
      tables: ['stale_table']
    }]));
  });

  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/auth/me') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          authenticated: true,
          user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
        })
      });
    }
    if (url.pathname === '/api/entity-architectures') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          { entityId: 42, name: 'Customer 360', domain: 'Customer', status: 'PUBLISHED', currentVersionNo: 3, publishedVersionNo: 3, applicationCount: 2, tableCount: 5, updatedAt: '2026-08-20T14:00:00Z' },
          { entityId: 84, name: 'Order lifecycle', domain: 'Order management', status: 'PUBLISHED', currentVersionNo: 5, publishedVersionNo: 5, applicationCount: 1, tableCount: 2, updatedAt: '2026-08-21T14:00:00Z' }
        ])
      });
    }
    const architectureMatch = url.pathname.match(/^\/api\/entity-architectures\/(\d+)$/);
    if (architectureMatch) {
      const entityId = Number(architectureMatch[1]);
      requestedEntityIds.push(entityId);
      if (entityId === 42) return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(workspace(42, 'Customer 360', 'customer-app', 12, 'customers')) });
      if (entityId === 84) return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(workspace(84, 'Order lifecycle', 'order-app', 13, 'orders')) });
      return route.fulfill({ status: 404, contentType: 'application/json', body: JSON.stringify({ message: 'Not found' }) });
    }
    if (url.pathname === '/api/discovery/graph/12') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ nodes: [{ id: 'customers' }], edges: [] }) });
    }
    if (url.pathname === '/api/discovery/graph/13') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ nodes: [{ id: 'orders' }], edges: [] }) });
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.goto('/entity-architecture?entityId=42');
  await expect(page.getByText('Customer 360 / published')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })).toHaveCount(1);
  await expect(page.getByText('Stale local source')).toHaveCount(0);
  expect(requestedEntityIds).toContain(42);
  expect(requestedEntityIds).not.toContain(7);

  // Model the common app-shell entry point, which has no entityId in its URL.
  // The picker must bind this history entry to the entity that is currently open.
  await page.evaluate(() => {
    window.history.replaceState(window.history.state, '', '/entity-architecture');
    window.dispatchEvent(new PopStateEvent('popstate'));
  });
  await expect(page).toHaveURL(/\/entity-architecture$/);

  await page.getByRole('button', { name: 'Open entity application' }).click();
  const picker = page.getByRole('dialog', { name: 'Open entity application' });
  await expect(picker.getByText('Architecture canvas').first()).toBeVisible();
  await expect(picker.getByText('2 apps · 5 tables')).toBeVisible();
  await picker.getByRole('textbox', { name: 'Search entity applications' }).fill('order');
  await expect(picker.getByRole('button', { name: 'Open Customer 360' })).toHaveCount(0);
  await picker.getByRole('button', { name: 'Open Order lifecycle' }).click();

  await expect(page).toHaveURL(/entityId=84/);
  await expect(page.getByText('Order lifecycle / published')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^orders$/ })).toHaveCount(1);
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })).toHaveCount(0);
  await expect.poll(() => page.evaluate(() => localStorage.getItem('forgetdm.entity-architecture.entity-id'))).toBe('84');

  await page.goBack();
  await expect(page).toHaveURL(/\/entity-architecture$/);
  await expect(page.getByText('Customer 360 / published')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })).toHaveCount(1);
  await expect.poll(() => page.evaluate(() => localStorage.getItem('forgetdm.entity-architecture.entity-id'))).toBe('42');

  await page.evaluate(() => {
    const url = new URL(window.location.href);
    url.searchParams.set('entityId', '999');
    window.history.pushState(window.history.state, '', `${url.pathname}${url.search}`);
    window.dispatchEvent(new PopStateEvent('popstate'));
  });
  await expect(page.getByText('Could not open this entity application')).toBeVisible();
  await expect.poll(() => page.evaluate(() => localStorage.getItem('forgetdm.entity-architecture.entity-id'))).toBe('42');

  await page.goBack();
  await expect(page).toHaveURL(/\/entity-architecture$/);
  await expect(page.getByText('Customer 360 / published')).toBeVisible();
});

test('legacy published local canvas unlocks without calling the versioned edit endpoint', async ({ page }) => {
  test.setTimeout(240_000);
  let editCalls = 0;

  await page.addInitScript(() => {
    localStorage.removeItem('forgetdm.entity-architecture.entity-id');
    localStorage.removeItem('forgetdm.entity-architecture.dirty');
    localStorage.setItem('forgetdm.entity-architecture.model-name', JSON.stringify('Legacy Customer Architecture'));
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('CREATED'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{
      id: 'legacy-customer-app',
      label: 'Legacy customer system',
      dataSourceId: 22,
      dataSourceName: 'legacyCustomerDB',
      schema: 'legacy',
      tables: ['legacy_customers']
    }]));
  });

  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/auth/me') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          authenticated: true,
          user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
        })
      });
    }
    if (url.pathname.startsWith('/api/entity-architectures/') && url.pathname.endsWith('/edit')) {
      editCalls += 1;
      return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: 'Legacy local canvases must not call edit' }) });
    }
    if (url.pathname === '/api/discovery/graph/22') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ nodes: [{ id: 'legacy_customers' }], edges: [] })
      });
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.goto('/entity-architecture');
  await expect(page.getByText('Legacy Customer Architecture / published')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^legacy_customers$/ })).toHaveCount(1);

  await page.getByRole('button', { name: 'Edit entity application' }).click();

  await expect(page.getByText('Legacy architecture unlocked')).toBeVisible();
  await expect(page.getByText('Unsaved architecture')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Add source application' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Create entity application' })).toBeVisible();
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.model-status') || 'null'))).toBe('DRAFT');
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.dirty') || 'false'))).toBe(true);
  expect(editCalls).toBe(0);
});

test('saved table selections remain visible on the architecture canvas after reload', async ({ page }) => {
  const chosenNames = ['accounts', 'branches', 'customers', 'loans', 'payments'];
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
    if (url.pathname === '/api/discovery/graph/2') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          nodes: [
            { id: 'accounts', piiCount: 1 },
            { id: 'branches', piiCount: 0 },
            { id: 'customers', piiCount: 2 },
            { id: 'loans', piiCount: 0 },
            { id: 'payments', piiCount: 0 }
          ],
          edges: [{ id: 'customer-accounts', from: 'customers', to: 'accounts', pkColumn: 'customer_id', fkColumn: 'customer_id' }]
        })
      });
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });
  await page.addInitScript((tables) => {
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{
      id: 'banking-test',
      label: 'Banking architecture',
      dataSourceId: 2,
      dataSourceName: 'sourceDB',
      schema: 'yash',
      tables
    }]));
  }, chosenNames);
  await page.goto('/entity-architecture');
  await expect(page.getByRole('heading', { name: 'Entity Architecture' })).toBeVisible();
  await expect(page.locator('.entity-architecture-application-node')).toHaveCount(1);
  await expect(page.locator('.entity-architecture-table-node')).toHaveCount(5);
  await expect(page.locator('.entity-architecture-application-node')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-node').first()).toBeVisible();
  for (const table of chosenNames) {
    await expect(page.locator('.entity-architecture-table-title').filter({ hasText: new RegExp(`^${table}$`) })).toHaveCount(1);
  }

  await page.reload();
  await expect(page.locator('.entity-architecture-table-node')).toHaveCount(5);
  await expect(page.locator('.entity-architecture-application-node')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-node').first()).toBeVisible();
  const customerNode = page.locator('.entity-architecture-table-node').filter({
    has: page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })
  });
  const accountNode = page.locator('.entity-architecture-table-node').filter({
    has: page.locator('.entity-architecture-table-title').filter({ hasText: /^accounts$/ })
  });
  await customerNode.click();
  await expect(customerNode).toHaveClass(/is-selected/);
  await expect(accountNode).toHaveClass(/is-child/);
});

test('multiple applications create a scrollable workspace and retained cross-database link', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([
      {
        id: 'core-app',
        label: 'Core banking',
        dataSourceId: 2,
        dataSourceName: 'sourceDB',
        schema: 'test',
        tables: ['customers', 'accounts']
      },
      {
        id: 'service-app',
        label: 'Customer service',
        dataSourceId: 4,
        dataSourceName: 'serviceDB',
        schema: 'test1',
        tables: ['customer_service_cases', 'case_activities']
      }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', JSON.stringify([{
      id: 'customer-case-link',
      parentSliceId: 'core-app',
      parentTable: 'customers',
      parentColumn: 'customer_id',
      childSliceId: 'service-app',
      childTable: 'customer_service_cases',
      childColumn: 'customer_id',
      kind: 'PARENT_CHILD'
    }]));
    localStorage.setItem('forgetdm.entity-architecture.field-rules', JSON.stringify([{
      id: 'legacy-auto-lookup',
      sliceId: 'service-app',
      table: 'customer_service_cases',
      column: 'customer_id',
      dataType: 'BIGINT',
      executionAction: 'LOOKUP',
      maskFunction: 'FORMAT_PRESERVE',
      generator: 'LOOKUP',
      recommendationSource: 'RELATIONSHIP',
      dependencyGroup: 'customer-case-link',
      dependencyRole: 'CHILD',
      confidence: 1
    }]));
  });
  await page.route('**/api/**', (route) => route.fulfill({ status: 200, contentType: 'application/json', body: '[]' }));
  await page.route('**/api/auth/me*', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      authenticated: true,
      user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
    })
  }));
  await page.route('**/api/discovery/graph/2?schema=test', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      nodes: [{ id: 'customers' }, { id: 'accounts' }],
      edges: [{ id: 'customer-account', from: 'customers', to: 'accounts', pkColumn: 'customer_id', fkColumn: 'customer_id' }]
    })
  }));
  await page.route('**/api/discovery/graph/4?schema=test1', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      nodes: [{ id: 'customer_service_cases' }, { id: 'case_activities' }],
      edges: [{ id: 'case-activity', from: 'customer_service_cases', to: 'case_activities', pkColumn: 'case_id', fkColumn: 'case_id' }]
    })
  }));
  await page.route('**/api/datasources/4/tables/customer_service_cases/columns?schema=test1', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([{ column: 'customer_id', type: 'bigint', nullable: false }])
  }));

  await page.goto('/entity-architecture');
  await expect(page.locator('.entity-architecture-application-node')).toHaveCount(2);
  await expect(page.locator('.entity-architecture-edge.is-cross')).toHaveCount(1);
  await expect(page.getByText('1 manual relationship')).toBeVisible();
  await page.getByRole('button', { name: 'Configure fields for customer_service_cases' }).click();
  await expect(page.getByText('PASSTHROUGH', { exact: true }).first()).toBeVisible();
  await page.getByRole('button', { name: 'Save field intelligence' }).click();
  await expect.poll(async () => page.evaluate(() => {
    const [rule] = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]');
    return `${rule?.executionAction}:${rule?.maskFunction}:${rule?.generator}`;
  })).toBe('PASSTHROUGH:null:null');
  await page.getByRole('button', { name: 'Close' }).click();
  const dimensions = await page.locator('.entity-architecture-viewport').evaluate((element) => ({
    clientWidth: element.clientWidth,
    scrollWidth: element.scrollWidth
  }));
  expect(dimensions.scrollWidth).toBeGreaterThan(dimensions.clientWidth);

  await page.getByRole('button', { name: 'Expand architecture workspace' }).click();
  await expect(page.locator('.entity-architecture-canvas')).toHaveClass(/is-expanded/);
  await expect(page.getByRole('button', { name: 'Exit expanded workspace' })).toBeVisible();
});

test('tables expand, move, connect across applications, and delete without changing the database', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([
      {
        id: 'core-app',
        label: 'Core banking',
        dataSourceId: 2,
        dataSourceName: 'sourceDB',
        schema: 'test',
        tables: ['customers']
      },
      {
        id: 'service-app',
        label: 'Customer service',
        dataSourceId: 4,
        dataSourceName: 'serviceDB',
        schema: 'test1',
        tables: ['customer_service_cases']
      }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', '[]');
  });
  await page.route('**/api/**', (route) => route.fulfill({ status: 200, contentType: 'application/json', body: '[]' }));
  await page.route('**/api/auth/me*', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      authenticated: true,
      user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
    })
  }));
  await page.route('**/api/discovery/graph/2?schema=test', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ nodes: [{ id: 'customers' }], edges: [] })
  }));
  await page.route('**/api/discovery/graph/4?schema=test1', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ nodes: [{ id: 'customer_service_cases' }], edges: [] })
  }));
  await page.route('**/api/datasources/2/tables/customers/columns?schema=test', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([
      { column: 'customer_id', type: 'bigint', nullable: false },
      { column: 'customer_name', type: 'varchar', nullable: false }
    ])
  }));
  await page.route('**/api/datasources/4/tables/customer_service_cases/columns?schema=test1', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([
      { column: 'case_id', type: 'bigint', nullable: false },
      { column: 'customer_id', type: 'bigint', nullable: false },
      { column: 'subject', type: 'varchar', nullable: false }
    ])
  }));

  await page.goto('/entity-architecture');
  const customerNode = page.locator('.entity-architecture-table-node').filter({ hasText: 'customers' });
  const caseNode = page.locator('.entity-architecture-table-node').filter({ hasText: 'customer_service_cases' });
  await page.getByRole('button', { name: 'Expand customers' }).click();
  await page.getByRole('button', { name: 'Expand customer_service_cases' }).click();
  await expect(customerNode.getByText('customer_name', { exact: true })).toBeVisible();
  await expect(caseNode.getByText('subject', { exact: true })).toBeVisible();
  await expect(customerNode.locator('.entity-architecture-column-badge.is-required')).toHaveCount(2);
  await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.expanded-tables') || '[]').length)).toBe(2);

  const sourcePort = customerNode.locator('[title="Relationship port: customer_id"].is-output');
  const targetPort = caseNode.locator('[title="Relationship port: customer_id"].is-input');
  const sourceBox = await sourcePort.boundingBox();
  const targetBox = await targetPort.boundingBox();
  expect(sourceBox).not.toBeNull();
  expect(targetBox).not.toBeNull();
  // Users may naturally start from the child/FK port. The canvas must retain
  // the relationship regardless of drag direction.
  await page.mouse.move(targetBox!.x + targetBox!.width / 2, targetBox!.y + targetBox!.height / 2);
  await page.mouse.down();
  await page.mouse.move(sourceBox!.x + sourceBox!.width / 2, sourceBox!.y + sourceBox!.height / 2, { steps: 12 });
  await page.mouse.up();
  await expect(page.locator('.entity-architecture-edge.is-cross')).toHaveCount(1);
  await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.cross-links') || '[]').length)).toBe(1);

  const header = caseNode.locator('.entity-architecture-flow-table-head');
  const before = await caseNode.boundingBox();
  const headerBox = await header.boundingBox();
  expect(before).not.toBeNull();
  expect(headerBox).not.toBeNull();
  await page.mouse.move(headerBox!.x + 80, headerBox!.y + 18);
  await page.mouse.down();
  await page.mouse.move(headerBox!.x + 150, headerBox!.y + 70, { steps: 8 });
  await page.mouse.up();
  const after = await caseNode.boundingBox();
  expect(after!.x).toBeGreaterThan(before!.x + 30);
  await expect.poll(async () => page.evaluate(() => Object.keys(JSON.parse(localStorage.getItem('forgetdm.entity-architecture.layout') || '{"nodes":{}}').nodes || {}).length)).toBeGreaterThan(0);

  await page.locator('.entity-architecture-edge.is-cross .react-flow__edge-interaction').click({ force: true });
  await page.getByRole('button', { name: 'Delete selected link' }).click();
  await expect(page.locator('.entity-architecture-edge.is-cross')).toHaveCount(0);
  await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.cross-links') || '[]').length)).toBe(0);

  await caseNode.getByRole('button', { name: 'Remove customer_service_cases' }).click();
  await expect(page.locator('.entity-architecture-table-node')).toHaveCount(1);
  await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.applications') || '[]').length)).toBe(1);
});

test('persisted account_id relationship anchors to account_id preview ports while tables stay collapsed', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([
      {
        id: 'banking-transactions',
        label: 'Banking transactions',
        dataSourceId: 2,
        dataSourceName: 'bankingDB',
        schema: 'test',
        tables: ['account_transactions']
      },
      {
        id: 'customer-service',
        label: 'Customer service',
        dataSourceId: 4,
        dataSourceName: 'serviceDB',
        schema: 'test1',
        tables: ['customer_service_cases']
      }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', JSON.stringify([{
      id: 'account-id-link',
      parentSliceId: 'banking-transactions',
      parentTable: 'account_transactions',
      parentColumn: 'account_id',
      childSliceId: 'customer-service',
      childTable: 'customer_service_cases',
      childColumn: 'account_id',
      kind: 'PARENT_CHILD',
      source: 'TOOL_DEFINED',
      preference: 'AUTO',
      q1: true,
      q2: true,
      enabled: true
    }]));
    localStorage.setItem('forgetdm.entity-architecture.expanded-tables', '[]');
  });
  await page.route('**/api/**', (route) => route.fulfill({ status: 200, contentType: 'application/json', body: '[]' }));
  await page.route('**/api/auth/me*', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      authenticated: true,
      user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
    })
  }));
  await page.route('**/api/discovery/graph/2?schema=test', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      nodes: [{ id: 'accounts' }, { id: 'account_transactions' }, { id: 'transaction_items' }],
      edges: [
        { id: 'transaction-items', from: 'account_transactions', to: 'transaction_items', pkColumn: 'transaction_id', fkColumn: 'transaction_id' },
        { id: 'account-transactions', from: 'accounts', to: 'account_transactions', pkColumn: 'account_id', fkColumn: 'account_id' }
      ]
    })
  }));
  await page.route('**/api/discovery/graph/4?schema=test1', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      nodes: [{ id: 'accounts' }, { id: 'customer_service_cases' }, { id: 'case_notes' }],
      edges: [
        { id: 'case-notes', from: 'customer_service_cases', to: 'case_notes', pkColumn: 'case_id', fkColumn: 'case_id' },
        { id: 'account-cases', from: 'accounts', to: 'customer_service_cases', pkColumn: 'account_id', fkColumn: 'account_id' }
      ]
    })
  }));
  await page.goto('/entity-architecture');
  const transactionNode = page.locator('.entity-architecture-table-node').filter({
    has: page.locator('.entity-architecture-table-title[title="account_transactions"]')
  });
  const caseNode = page.locator('.entity-architecture-table-node').filter({
    has: page.locator('.entity-architecture-table-title[title="customer_service_cases"]')
  });
  await expect(page.locator('.entity-architecture-edge.is-cross')).toHaveCount(1);

  const transactionPkPort = transactionNode.locator('[title="Relationship port: transaction_id"].is-output');
  const transactionAccountPort = transactionNode.locator('[title="Relationship port: account_id"].is-output');
  const casePkPort = caseNode.locator('[title="Relationship port: case_id"].is-input');
  const caseAccountPort = caseNode.locator('[title="Relationship port: account_id"].is-input');
  await expect(transactionPkPort).toBeVisible();
  await expect(transactionAccountPort).toBeVisible();
  await expect(casePkPort).toBeVisible();
  await expect(caseAccountPort).toBeVisible();
  await expect(transactionNode.locator('.entity-architecture-flow-column').first().locator('.entity-architecture-column-name')).toHaveText('transaction_id');
  await expect(transactionNode.locator('.entity-architecture-flow-column').nth(1).locator('.entity-architecture-column-name')).toHaveText('account_id');
  await expect(caseNode.locator('.entity-architecture-flow-column').first().locator('.entity-architecture-column-name')).toHaveText('case_id');
  await expect(caseNode.locator('.entity-architecture-flow-column').nth(1).locator('.entity-architecture-column-name')).toHaveText('account_id');
  await expect(transactionNode.locator('.entity-architecture-flow-column').first().locator('.entity-architecture-column-badge.is-pk')).toHaveCount(1);
  await expect(caseNode.locator('.entity-architecture-flow-column').first().locator('.entity-architecture-column-badge.is-pk')).toHaveCount(1);
  await expect(transactionNode.locator('.entity-architecture-column-type')).toHaveText(['EXPAND FOR TYPE', 'EXPAND FOR TYPE']);
  await expect(caseNode.locator('.entity-architecture-column-type')).toHaveText(['EXPAND FOR TYPE', 'EXPAND FOR TYPE']);
  await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.expanded-tables') || '[]'))).toEqual([]);

  await expect.poll(async () => page.evaluate(() => {
    const [link] = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.cross-links') || '[]');
    return {
      parentTable: link?.parentTable,
      parentColumn: link?.parentColumn,
      childTable: link?.childTable,
      childColumn: link?.childColumn
    };
  })).toEqual({
    parentTable: 'account_transactions',
    parentColumn: 'account_id',
    childTable: 'customer_service_cases',
    childColumn: 'account_id'
  });

  const portCenter = async (port: typeof transactionAccountPort) => {
    const box = await port.boundingBox();
    expect(box).not.toBeNull();
    return { x: box!.x + box!.width / 2, y: box!.y + box!.height / 2 };
  };
  const transactionPkCenter = await portCenter(transactionPkPort);
  const transactionAccountCenter = await portCenter(transactionAccountPort);
  const casePkCenter = await portCenter(casePkPort);
  const caseAccountCenter = await portCenter(caseAccountPort);
  const edgePath = page.locator('.entity-architecture-edge.is-cross .react-flow__edge-path');
  await expect(edgePath).toHaveCount(1);
  await expect(edgePath).toHaveAttribute('d', /^M/);
  const endpoints = await edgePath.evaluate((element) => {
    const path = element as SVGPathElement;
    const matrix = path.getScreenCTM();
    if (!matrix) throw new Error('Relationship path has no screen transform');
    const screenPoint = (point: DOMPoint) => {
      const transformed = new DOMPoint(point.x, point.y).matrixTransform(matrix);
      return { x: transformed.x, y: transformed.y };
    };
    return {
      start: screenPoint(path.getPointAtLength(0)),
      end: screenPoint(path.getPointAtLength(path.getTotalLength()))
    };
  });
  const distance = (left: { x: number; y: number }, right: { x: number; y: number }) => Math.hypot(left.x - right.x, left.y - right.y);

  expect(distance(endpoints.start, transactionAccountCenter)).toBeLessThan(8);
  expect(distance(endpoints.end, caseAccountCenter)).toBeLessThan(8);
  expect(distance(endpoints.start, transactionPkCenter)).toBeGreaterThan(18);
  expect(distance(endpoints.end, casePkCenter)).toBeGreaterThan(18);
});
