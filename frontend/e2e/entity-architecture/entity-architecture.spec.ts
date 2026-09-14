import { expect, test } from '@playwright/test';

test('canvas search locates duplicate table names by application and published layouts remain unchanged', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.model-name', JSON.stringify('Banking customer journey'));
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('PUBLISHED'));
    localStorage.setItem('forgetdm.entity-architecture.dirty', 'false');
    localStorage.setItem('forgetdm.entity-architecture.anchors', JSON.stringify([
      { sliceId: 'core', table: 'customers', column: 'customer_id' },
      { sliceId: 'cards', table: 'customers', column: 'core_customer_id' }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([
      { id: 'core', label: 'Core banking', dataSourceId: 2, dataSourceName: 'Bank PostgreSQL', schema: 'core', tables: ['customers', 'account_transactions'] },
      { id: 'cards', label: 'Card servicing', dataSourceId: 4, dataSourceName: 'Bank Oracle', schema: 'cards', tables: ['customers', 'customer_service_cases'] }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.layout', JSON.stringify({ nodes: {}, groups: { 'app:cards': { x: 5000, y: 2200 } } }));
  });
  await page.route('**/api/**', (route) => {
    if (new URL(route.request().url()).pathname === '/api/auth/me') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } }) });
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.goto('/entity-architecture');
  await expect(page.locator('.entity-architecture-table-node')).toHaveCount(4);
  await expect(page.locator('.entity-architecture-edge.is-identity .react-flow__edge-path')).toHaveCount(2);
  await expect(page.locator('.entity-architecture-table-node[data-id="table:cards:customers"] [title="Relationship port: core_customer_id"].is-input')).toHaveCount(1);
  await expect(page.getByRole('button', { name: 'Auto-layout tables' })).toBeDisabled();
  const originalLayout = await page.evaluate(() => localStorage.getItem('forgetdm.entity-architecture.layout'));
  await page.getByRole('button', { name: 'Find on canvas', exact: true }).click();
  const finder = page.getByRole('dialog', { name: 'Find on canvas' });
  await finder.getByRole('textbox', { name: 'Search canvas tables and applications' }).fill('cards customers');
  await expect(finder.locator('.entity-architecture-navigator-result')).toHaveCount(1);
  await finder.getByRole('button', { name: 'Locate table customers in Card servicing', exact: true }).click();
  await expect(finder).not.toBeVisible();
  const cardCustomer = page.locator('.entity-architecture-table-node[data-id="table:cards:customers"]');
  await expect(cardCustomer).toHaveClass(/selected/);
  await expect.poll(() => cardCustomer.evaluate((node) => {
    const viewport = document.querySelector('.entity-architecture-viewport')!.getBoundingClientRect();
    const bounds = node.getBoundingClientRect();
    return bounds.left >= viewport.left && bounds.right <= viewport.right && bounds.top >= viewport.top && bounds.bottom <= viewport.bottom;
  })).toBe(true);

  await page.getByRole('button', { name: 'Locate Card servicing on canvas' }).click();
  const application = page.locator('.entity-architecture-application-node[data-id="app:cards"]');
  await expect(application).not.toHaveClass(/draggable/);
  const origin = await application.boundingBox();
  expect(origin).not.toBeNull();
  await page.mouse.move(origin!.x + 80, origin!.y + 18);
  await page.mouse.down();
  await page.mouse.move(origin!.x + 140, origin!.y + 70, { steps: 5 });
  await page.mouse.up();
  await expect.poll(() => page.evaluate(() => localStorage.getItem('forgetdm.entity-architecture.layout'))).toBe(originalLayout);
  await expect(page.getByText('Unsaved changes', { exact: true })).not.toBeVisible();
  const titleWidth = await page.locator('.entity-architecture-table-title[title="customer_service_cases"]').evaluate((element) => element.getBoundingClientRect().width);
  expect(titleWidth).toBeGreaterThan(140);
  await page.screenshot({ path: testInfo.outputPath('published-canvas-navigation.png') });

  await page.setViewportSize({ width: 900, height: 850 });
  await page.getByRole('button', { name: 'Find on canvas', exact: true }).click();
  await finder.getByRole('textbox', { name: 'Search canvas tables and applications' }).fill('does-not-exist');
  await expect(finder.getByText('No matching tables or applications. Try a table name, database, or schema.')).toBeVisible();
  await finder.getByRole('button', { name: 'Close canvas search', exact: true }).click();
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(overflow).toBeLessThanOrEqual(1);
});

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

test('new entity application starts a clean draft without changing the saved architecture', async ({ page }) => {
  test.setTimeout(240_000);
  let architectureWrites = 0;
  const savedWorkspace = {
    entityId: 42,
    name: 'Customer 360',
    description: 'Saved customer architecture',
    domain: 'Customer',
    status: 'PUBLISHED',
    currentVersionNo: 3,
    publishedVersionNo: 3,
    root: { sliceId: 'customer-app', table: 'customers', column: 'customer_id' },
    applications: [{
      id: 'customer-app',
      label: 'Customer source',
      dataSourceId: 12,
      dataSourceName: 'Customer database',
      schema: 'public',
      tables: ['customers']
    }],
    relationships: [],
    fieldRules: [],
    tablePlans: [],
    layout: { nodes: {}, groups: {} },
    expandedTableIds: [],
    planMode: 'PASSTHROUGH'
  };

  await page.route('**/api/**', (route) => {
    const request = route.request();
    const url = new URL(request.url());
    if (url.pathname.startsWith('/api/entity-architectures') && request.method() !== 'GET') {
      architectureWrites += 1;
    }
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
    if (url.pathname === '/api/entity-architectures/42') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(savedWorkspace) });
    }
    if (url.pathname === '/api/entity-architectures') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([{ entityId: 42, name: 'Customer 360', domain: 'Customer', status: 'PUBLISHED', currentVersionNo: 3, publishedVersionNo: 3, applicationCount: 1, tableCount: 1 }])
      });
    }
    if (url.pathname === '/api/discovery/graph/12') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ nodes: [{ id: 'customers' }], edges: [] }) });
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.goto('/entity-architecture?entityId=42');
  await expect(page.getByText('Customer 360 / published')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })).toHaveCount(1);

  await page.getByRole('button', { name: 'New entity application' }).first().click();

  await expect(page).toHaveURL(/\/entity-architecture$/);
  await expect(page.getByText('Add the first application')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Add source application' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Create entity application' })).toBeDisabled();
  await expect(page.getByText('Customer 360 / published')).toHaveCount(0);
  await expect(page.locator('.entity-architecture-application-node')).toHaveCount(0);
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })).toHaveCount(0);
  await expect.poll(() => page.evaluate(() => ({
    entityId: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.entity-id') || 'null'),
    status: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.model-status') || 'null'),
    applications: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.applications') || 'null'),
    relationships: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.cross-links') || 'null'),
    fieldRules: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || 'null'),
    tablePlans: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.table-plans') || 'null'),
    anchors: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.anchors') || 'null'),
    expanded: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.expanded-tables') || 'null'),
    layout: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.layout') || 'null'),
    planMode: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.plan-mode') || 'null'),
    dirty: JSON.parse(localStorage.getItem('forgetdm.entity-architecture.dirty') || 'null')
  }))).toEqual({
    entityId: null,
    status: 'DRAFT',
    applications: [],
    relationships: [],
    fieldRules: [],
    tablePlans: [],
    anchors: [],
    expanded: [],
    layout: { nodes: {}, groups: {} },
    planMode: 'PASSTHROUGH',
    dirty: false
  });
  expect(architectureWrites).toBe(0);

  await page.goBack();
  await expect(page).toHaveURL(/entityId=42/);
  await expect(page.getByText('Customer 360 / published')).toBeVisible();
  await expect(page.locator('.entity-architecture-table-title').filter({ hasText: /^customers$/ })).toHaveCount(1);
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

  await page.getByRole('button', { name: 'New entity application' }).click();
  const discardDialog = page.getByRole('dialog', { name: 'Discard unsaved architecture changes?' });
  await expect(discardDialog.getByText('This architecture exists only in this browser.')).toBeVisible();
  await discardDialog.getByRole('button', { name: 'Cancel' }).click();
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
  const applicationLanes = await page.locator('.entity-architecture-flow-app').evaluateAll((elements) =>
    Object.fromEntries(elements.map((element) => {
      const rectangle = element.getBoundingClientRect();
      return [element.getAttribute('data-application-id'), { x: rectangle.x, y: rectangle.y }];
    }))
  );
  expect(applicationLanes['service-app'].x).toBeGreaterThan(applicationLanes['core-app'].x + 250);
  expect(Math.abs(applicationLanes['service-app'].y - applicationLanes['core-app'].y)).toBeLessThan(3);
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

test('bulk generation overrides column rules by default, supports manual exceptions, and fills linked endpoints', async ({ page }) => {
  test.setTimeout(180_000);
  const profiledTables: string[] = [];
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('DRAFT'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([
      {
        id: 'core-app',
        label: 'Core banking',
        dataSourceId: 2,
        dataSourceName: 'Core PostgreSQL',
        schema: 'core',
        tables: ['accounts']
      },
      {
        id: 'payments-app',
        label: 'Payment servicing',
        dataSourceId: 4,
        dataSourceName: 'Payments Oracle',
        schema: 'payments',
        tables: ['account_transactions']
      }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', JSON.stringify([
      {
        id: 'account-domain',
        parentSliceId: 'CORE-APP',
        parentTable: 'ACCOUNTS',
        parentColumn: 'ACCOUNT_ID',
        childSliceId: 'Payments-App',
        childTable: 'Account_Transactions',
        childColumn: 'Account_ID',
        kind: 'PARENT_CHILD',
        source: 'ENTITY_ARCHITECTURE',
        preference: 'TOOL',
        enabled: true
      },
      {
        id: 'note-reference-only',
        parentSliceId: 'core-app',
        parentTable: 'accounts',
        parentColumn: 'manual_note',
        childSliceId: 'payments-app',
        childTable: 'account_transactions',
        childColumn: 'reference_note',
        kind: 'REFERENCE',
        source: 'ENTITY_ARCHITECTURE',
        preference: 'TOOL',
        enabled: true
      }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.field-rules', JSON.stringify([{
      id: 'manual-note',
      sliceId: 'core-app',
      table: 'accounts',
      column: 'manual_note',
      dataType: 'varchar',
      executionAction: 'GENERATE',
      generator: 'ALPHANUMERIC',
      generatorParam1: '24',
      confidence: 1,
      recommendationSource: 'PROFILE'
    }]));
  });

  await page.route('**/api/**', async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const json = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    if (url.pathname === '/api/auth/me') {
      return json({
        authenticated: true,
        user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
      });
    }
    if (url.pathname === '/api/discovery/graph/2') {
      return json({ nodes: [{ id: 'accounts' }], edges: [] });
    }
    if (url.pathname === '/api/discovery/graph/4') {
      return json({ nodes: [{ id: 'account_transactions' }], edges: [] });
    }
    if (url.pathname === '/api/datasources/2/tables/accounts/columns') {
      return json([
        { column: 'account_id', type: 'bigint', nullable: false },
        { column: 'manual_note', type: 'varchar', nullable: true }
      ]);
    }
    if (url.pathname === '/api/datasources/4/tables/account_transactions/columns') {
      return json([
        { column: 'transaction_id', type: 'bigint', nullable: false },
        { column: 'account_id', type: 'bigint', nullable: false },
        { column: 'reference_note', type: 'varchar', nullable: true }
      ]);
    }
    if (url.pathname === '/api/synthetic/generators') {
      return json([
        { name: 'NUMERIC_STRING', label: 'Numeric string', param1: 'Length' },
        { name: 'ALPHANUMERIC', label: 'Alphanumeric', param1: 'Length' }
      ]);
    }
    if (url.pathname === '/api/synthetic/profile') {
      const body = request.postDataJSON() as { table?: string };
      profiledTables.push(String(body.table || ''));
      if (body.table === 'accounts') {
        return json({
          table: 'accounts',
          columns: [
            { name: 'account_id', sqlType: 'bigint', generator: 'NUMERIC_STRING', param1: '12' },
            { name: 'manual_note', sqlType: 'varchar', generator: 'NUMERIC_STRING', param1: '8' }
          ]
        });
      }
      return json({
        table: 'account_transactions',
        columns: [
          { name: 'transaction_id', sqlType: 'bigint', generator: 'NUMERIC_STRING', param1: '14' },
          // Deliberately incompatible with the parent profile. The governed parent must win.
          { name: 'account_id', sqlType: 'bigint', generator: 'ALPHANUMERIC', param1: '8' },
          { name: 'reference_note', sqlType: 'varchar', generator: 'NUMERIC_STRING', param1: '6' }
        ]
      });
    }
    if (url.pathname.startsWith('/api/discovery/scan/')) return json([]);
    if (url.pathname.startsWith('/api/discovery/table-columns/')) return json([]);
    if (url.pathname === '/api/discovery/pii-types') return json([]);
    if (url.pathname === '/api/policies/functions') return json(['FORMAT_PRESERVE', 'FIXED']);
    return json([]);
  });

  await page.goto('/entity-architecture');
  await expect(page.locator('.entity-architecture-table-node')).toHaveCount(2);
  await page.getByRole('button', { name: 'Field intelligence' }).click();
  await expect(page.getByText('Bulk field defaults')).toBeVisible();
  await page.getByRole('button', { name: 'Configure manual_note' }).click();
  const manualField = page.locator('.entity-field-row').filter({ hasText: 'manual_note' });
  await manualField.getByRole('textbox', { name: 'Execution action' }).click();
  await page.getByRole('option', { name: 'Mask · transform source value' }).click();
  await manualField.getByRole('button', { name: /^Masking function:/ }).click();
  const maskPicker = page.getByRole('dialog', { name: 'Choose masking function for manual_note' });
  await maskPicker.getByRole('textbox', { name: 'Search masking function library' }).fill('format');
  await expect(maskPicker.getByRole('button', { name: 'Inspect FORMAT_PRESERVE' })).toBeVisible();
  await expect(maskPicker.getByRole('button', { name: 'Inspect FIXED' })).toHaveCount(0);
  await maskPicker.getByRole('button', { name: 'Inspect FORMAT_PRESERVE' }).click();
  await maskPicker.getByRole('button', { name: 'Apply masking function' }).click();
  await manualField.getByRole('textbox', { name: 'Execution action' }).click();
  await page.getByRole('option', { name: 'Generate · create synthetic value' }).click();
  await manualField.getByRole('button', { name: /^Generator:/ }).click();
  const generatorPicker = page.getByRole('dialog', { name: 'Choose generator for manual_note' });
  await generatorPicker.getByRole('textbox', { name: 'Search generator library' }).fill('alpha');
  await expect(generatorPicker.getByRole('button', { name: /Inspect Alphanumeric/ })).toBeVisible();
  await expect(generatorPicker.getByRole('button', { name: /Inspect Numeric string/ })).toHaveCount(0);
  await generatorPicker.getByRole('button', { name: /Inspect Alphanumeric/ }).click();
  await generatorPicker.getByRole('textbox', { name: 'Length', exact: true }).fill('31');
  await generatorPicker.getByRole('button', { name: 'Apply generator' }).click();
  await page.getByRole('checkbox', { name: 'Keep manual exceptions' }).check();
  await page.getByRole('textbox', { name: 'Apply scope' }).click();
  await page.getByRole('option', { name: 'All architecture tables' }).click();
  await page.getByRole('button', { name: 'Analyze override' }).click();

  const apply = page.getByRole('button', { name: /Override \d+ mappings/ });
  await expect(apply).toBeEnabled();
  await expect(page.getByText('Override is ready to apply')).toBeVisible();
  expect(profiledTables.sort()).toEqual(['account_transactions', 'accounts']);
  await apply.click();
  await expect(page.getByText('Default override applied to this draft')).toBeVisible();
  await page.getByRole('button', { name: 'Save rules' }).click();

  await expect.poll(() => page.evaluate(() => {
    const rules = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]') as Array<Record<string, unknown>>;
    const find = (sliceId: string, table: string, column: string) => rules.find((rule) => rule.sliceId === sliceId
      && String(rule.table).toLowerCase() === table
      && String(rule.column).toLowerCase() === column);
    const parent = find('core-app', 'accounts', 'account_id');
    const child = find('payments-app', 'account_transactions', 'account_id');
    const manual = find('core-app', 'accounts', 'manual_note');
    const reference = find('payments-app', 'account_transactions', 'reference_note');
    return {
      parent: [parent?.executionAction, parent?.generator, parent?.generatorParam1, parent?.dependencyGroup, parent?.dependencyRole, parent?.recommendationSource],
      child: [child?.executionAction, child?.generator, child?.generatorParam1, child?.dependencyGroup, child?.dependencyRole, child?.recommendationSource],
      manual: [manual?.executionAction, manual?.generator, manual?.generatorParam1, manual?.recommendationSource, manual?.dependencyGroup],
      reference: [reference?.executionAction, reference?.generator, reference?.generatorParam1, reference?.recommendationSource, reference?.dependencyGroup]
    };
  })).toEqual({
    parent: ['GENERATE', 'NUMERIC_STRING', '12', 'account-domain', 'PARENT', 'PROFILE'],
    child: ['GENERATE', 'NUMERIC_STRING', '12', 'account-domain', 'CHILD', 'RELATIONSHIP'],
    manual: ['GENERATE', 'ALPHANUMERIC', '31', 'MANUAL', null],
    reference: ['GENERATE', 'NUMERIC_STRING', '6', 'PROFILE', null]
  });

  await page.getByRole('checkbox', { name: 'Keep manual exceptions' }).uncheck();
  await page.getByRole('button', { name: 'Analyze override' }).click();
  const override = page.getByRole('button', { name: /Override \d+ mappings/ });
  await expect(override).toBeEnabled();
  await expect.poll(() => page.evaluate(() => {
    const rules = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]') as Array<Record<string, unknown>>;
    return rules.find((rule) => rule.sliceId === 'core-app'
      && String(rule.table).toLowerCase() === 'accounts'
      && String(rule.column).toLowerCase() === 'manual_note')?.generatorParam1;
  })).toBe('31');
  await override.click();
  await page.getByRole('button', { name: 'Save rules' }).click();

  await expect.poll(() => page.evaluate(() => {
    const rules = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]') as Array<Record<string, unknown>>;
    const manual = rules.find((rule) => rule.sliceId === 'core-app'
      && String(rule.table).toLowerCase() === 'accounts'
      && String(rule.column).toLowerCase() === 'manual_note');
    return [manual?.executionAction, manual?.generator, manual?.generatorParam1, manual?.recommendationSource];
  })).toEqual(['GENERATE', 'NUMERIC_STRING', '8', 'PROFILE']);

  await page.getByRole('textbox', { name: 'Default action' }).click();
  await page.getByRole('option', { name: 'Passthrough source values' }).click();
  await page.getByRole('button', { name: 'Analyze override' }).click();
  const passthroughOverride = page.getByRole('button', { name: /Override \d+ mappings/ });
  await expect(passthroughOverride).toBeEnabled();
  await passthroughOverride.click();
  await page.getByRole('button', { name: 'Save rules' }).click();

  await expect.poll(() => page.evaluate(() => {
    const rules = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]') as Array<Record<string, unknown>>;
    const manual = rules.find((rule) => rule.sliceId === 'core-app'
      && String(rule.table).toLowerCase() === 'accounts'
      && String(rule.column).toLowerCase() === 'manual_note');
    return [manual?.executionAction, manual?.generator ?? null, manual?.recommendationSource ?? null];
  })).toEqual(['PASSTHROUGH', null, null]);
});

test('bulk masking keeps structured PII at subfield scope', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('DRAFT'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{
      id: 'documents-app',
      label: 'Customer documents',
      dataSourceId: 7,
      dataSourceName: 'Documents PostgreSQL',
      schema: 'documents',
      tables: ['customer_documents']
    }]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', '[]');
    localStorage.setItem('forgetdm.entity-architecture.field-rules', JSON.stringify([{
      id: 'payload-email-path',
      sliceId: 'documents-app',
      table: 'customer_documents',
      column: 'profile_payload',
      fieldPath: '$.contact.email',
      dataType: 'jsonb',
      executionAction: 'MASK',
      piiType: 'EMAIL',
      piiStatus: 'APPROVED',
      maskFunction: 'EMAIL',
      recommendationSource: 'MANUAL'
    }]));
  });

  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());
    const json = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    const structuredFinding = {
      id: 701,
      dataSourceId: 7,
      schemaName: 'documents',
      tableName: 'customer_documents',
      columnName: 'profile_payload',
      dataType: 'jsonb',
      piiType: 'EMAIL',
      confidence: 0.98,
      suggestedFunction: 'EMAIL',
      status: 'SUGGESTED',
      contentFormat: 'JSON',
      logicalPaths: '$.contact.email',
      pathReviewRequired: true
    };
    if (url.pathname === '/api/auth/me') {
      return json({
        authenticated: true,
        user: { userId: 1, username: 'admin', displayName: 'Platform Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true }
      });
    }
    if (url.pathname === '/api/discovery/graph/7') return json({ nodes: [{ id: 'customer_documents' }], edges: [] });
    if (url.pathname === '/api/datasources/7/tables/customer_documents/columns') {
      return json([{ column: 'profile_payload', type: 'jsonb', nullable: true }]);
    }
    if (url.pathname === '/api/discovery/table-columns/7') {
      return json([{
        classificationId: 701,
        ...structuredFinding,
        columnName: 'profile_payload'
      }]);
    }
    if (url.pathname === '/api/discovery/scan/7') return json([structuredFinding]);
    if (url.pathname === '/api/discovery/pii-types') return json(['EMAIL']);
    if (url.pathname === '/api/policies/functions') return json(['EMAIL', 'FORMAT_PRESERVE']);
    return json([]);
  });

  await page.goto('/entity-architecture');
  await page.getByRole('button', { name: 'Field intelligence' }).click();
  const payloadRow = page.locator('.entity-field-row').filter({ hasText: 'profile_payload' });
  await expect(payloadRow.getByText('PASSTHROUGH', { exact: true })).toBeVisible();
  await expect(payloadRow.getByText('NOT CLASSIFIED', { exact: true })).toBeVisible();

  await page.getByRole('textbox', { name: 'Default action' }).click();
  await page.getByRole('option', { name: 'Mask discovered PII' }).click();
  await page.getByRole('button', { name: 'Analyze override' }).click();
  await expect(page.getByText(/customer_documents\.profile_payload \(review nested paths\)/)).toBeVisible();
  const apply = page.getByRole('button', { name: /Override \d+ mappings/ });
  await expect(apply).toBeEnabled();
  await apply.click();
  await page.getByRole('button', { name: 'Save rules' }).click();

  await expect.poll(() => page.evaluate(() => {
    const rules = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]') as Array<Record<string, unknown>>;
    const scalar = rules.find((rule) => rule.column === 'profile_payload' && !rule.fieldPath);
    const path = rules.find((rule) => rule.fieldPath === '$.contact.email');
    return {
      scalar: [scalar?.executionAction, scalar?.piiType ?? null, scalar?.maskFunction ?? null, scalar?.generator ?? null],
      path: [path?.executionAction, path?.piiType, path?.maskFunction, path?.recommendationSource]
    };
  })).toEqual({
    scalar: ['PASSTHROUGH', null, null, null],
    path: ['MASK', 'EMAIL', 'EMAIL', 'MANUAL']
  });
});

test('adding an application places its lane beside the existing graph and fits the visible canvas', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 840 });
  let releaseCoreGraph: () => void = () => undefined;
  const coreGraphGate = new Promise<void>((resolve) => { releaseCoreGraph = () => resolve(); });
  let releaseCardGraph: () => void = () => undefined;
  const cardGraphGate = new Promise<void>((resolve) => { releaseCardGraph = () => resolve(); });
  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('DRAFT'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{
      id: 'core-app',
      label: 'Core banking',
      dataSourceId: 2,
      dataSourceName: 'Core PostgreSQL',
      schema: 'core',
      tables: ['customers', 'accounts']
    }]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', '[]');
    localStorage.setItem('forgetdm.entity-architecture.layout', JSON.stringify({
      nodes: {},
      groups: { 'app:core-app': { x: 5000, y: 2200 } }
    }));
  });
  await page.route('**/api/**', async (route) => {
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
    if (url.pathname === '/api/datasources') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          { id: 2, name: 'Core PostgreSQL', kind: 'POSTGRES', role: 'SOURCE' },
          { id: 4, name: 'Card Oracle', kind: 'ORACLE', role: 'SOURCE' }
        ])
      });
    }
    if (url.pathname === '/api/datasources/4/schemas') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify([{ schema: 'cards' }]) });
    }
    if (url.pathname === '/api/datasources/4/tables') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify(['card_customers', 'card_accounts', 'payment_cards', 'card_transactions', 'fraud_cases'].map((table) => ({ table })))
      });
    }
    if (url.pathname === '/api/discovery/graph/2') {
      await coreGraphGate;
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          nodes: [{ id: 'customers' }, { id: 'accounts' }],
          edges: [{ id: 'customer-account', from: 'customers', to: 'accounts', pkColumn: 'customer_id', fkColumn: 'customer_id' }]
        })
      });
    }
    if (url.pathname === '/api/discovery/graph/4') {
      await cardGraphGate;
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          nodes: ['card_customers', 'card_accounts', 'payment_cards', 'card_transactions', 'fraud_cases'].map((id) => ({ id })),
          edges: [
            { id: 'customer-account', from: 'card_customers', to: 'card_accounts', pkColumn: 'customer_id', fkColumn: 'customer_id' },
            { id: 'account-card', from: 'card_accounts', to: 'payment_cards', pkColumn: 'account_id', fkColumn: 'account_id' },
            { id: 'card-transaction', from: 'payment_cards', to: 'card_transactions', pkColumn: 'card_id', fkColumn: 'card_id' },
            { id: 'transaction-fraud', from: 'card_transactions', to: 'fraud_cases', pkColumn: 'transaction_id', fkColumn: 'transaction_id' }
          ]
        })
      });
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.goto('/entity-architecture');
  try {
    const coreApplicationNode = page.locator('.entity-architecture-application-node').filter({ hasText: 'Core banking' });
    await expect(coreApplicationNode).toHaveCount(1);
    await expect(coreApplicationNode).toHaveAttribute('style', /translate\(5000px, 2200px\)/);
    releaseCoreGraph();
    await expect(page.locator('.entity-architecture-edge.is-catalog')).toHaveCount(1);
    await expect.poll(() => coreApplicationNode.evaluate((node) => {
      const rectangle = node.getBoundingClientRect();
      const visible = node.closest('.entity-architecture-viewport')?.getBoundingClientRect();
      if (!visible) return false;
      const intersectionWidth = Math.max(0, Math.min(rectangle.right, visible.right) - Math.max(rectangle.left, visible.left));
      const intersectionHeight = Math.max(0, Math.min(rectangle.bottom, visible.bottom) - Math.max(rectangle.top, visible.top));
      return intersectionWidth * intersectionHeight / Math.max(1, rectangle.width * rectangle.height) >= 0.75;
    })).toBe(true);

    await page.getByRole('button', { name: 'Add source application' }).click();
    await page.getByLabel('Application name').fill('Card servicing');
    await page.getByRole('button', { name: 'Browse data source' }).click();
    await page.getByRole('button', { name: /Card Oracle/ }).click();
    await page.getByRole('button', { name: 'Browse schema' }).click();
    await page.getByRole('button', { name: /^cards\b/ }).click();
    await page.getByRole('button', { name: 'Browse tables' }).click();
    for (const table of ['card_customers', 'card_accounts', 'payment_cards', 'card_transactions', 'fraud_cases']) {
      await page.getByRole('button', { name: new RegExp(`^${table}`) }).click();
    }
    await page.getByRole('button', { name: 'Add 5 tables' }).click();
    await page.getByRole('button', { name: 'Add to canvas' }).click();

    await expect(page.locator('.entity-architecture-application-node')).toHaveCount(2);
    await expect(page.locator('.entity-architecture-table-node')).toHaveCount(7);
    await expect.poll(() => page.locator('.entity-architecture-viewport').evaluate((viewport) => {
      const visible = viewport.getBoundingClientRect();
      const nodes = [...viewport.querySelectorAll<HTMLElement>('[data-application-id]')];
      return nodes.length === 9 && nodes.every((node) => {
        const rectangle = node.getBoundingClientRect();
        const intersectionWidth = Math.max(0, Math.min(rectangle.right, visible.right) - Math.max(rectangle.left, visible.left));
        const intersectionHeight = Math.max(0, Math.min(rectangle.bottom, visible.bottom) - Math.max(rectangle.top, visible.top));
        return intersectionWidth * intersectionHeight / Math.max(1, rectangle.width * rectangle.height) >= 0.75;
      });
    }), { timeout: 5_000 }).toBe(true);
    await expect.poll(() => page.evaluate(() => {
      const layout = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.layout') || '{"groups":{}}');
      return layout.groups?.['app:core-app'];
    })).toEqual({ x: 5000, y: 2200 });
    await expect(coreApplicationNode).toHaveAttribute('style', /translate\(5000px, 2200px\)/);

    releaseCardGraph();
    await expect(page.locator('.entity-architecture-edge.is-catalog')).toHaveCount(5);
    await expect.poll(() => page.locator('.entity-architecture-viewport').evaluate((viewport) => {
      const items = [...viewport.querySelectorAll<HTMLElement>('[data-application-id]')];
      const ids = [...new Set(items.map((item) => item.dataset.applicationId).filter(Boolean))] as string[];
      if (ids.length !== 2) return false;
      const bounds = ids.map((id) => {
        const rectangles = items.filter((item) => item.dataset.applicationId === id).map((item) => item.getBoundingClientRect());
        return {
          id,
          left: Math.min(...rectangles.map((rectangle) => rectangle.left)),
          right: Math.max(...rectangles.map((rectangle) => rectangle.right)),
          top: Math.min(...rectangles.map((rectangle) => rectangle.top))
        };
      });
      const coreId = items.find((item) => item.textContent?.includes('Core banking'))?.dataset.applicationId;
      const cardsId = items.find((item) => item.textContent?.includes('Card servicing'))?.dataset.applicationId;
      const core = bounds.find((bound) => bound.id === coreId);
      const cards = bounds.find((bound) => bound.id === cardsId);
      return Boolean(core && cards && cards.left >= core.right + 20 && Math.abs(cards.top - core.top) < 3);
    })).toBe(true);
    await expect.poll(() => page.locator('.entity-architecture-viewport').evaluate((viewport) => {
      const visible = viewport.getBoundingClientRect();
      const nodes = [...viewport.querySelectorAll<HTMLElement>('[data-application-id]')];
      return nodes.length === 9 && nodes.every((node) => {
        const rectangle = node.getBoundingClientRect();
        const intersectionWidth = Math.max(0, Math.min(rectangle.right, visible.right) - Math.max(rectangle.left, visible.left));
        const intersectionHeight = Math.max(0, Math.min(rectangle.bottom, visible.bottom) - Math.max(rectangle.top, visible.top));
        return intersectionWidth * intersectionHeight / Math.max(1, rectangle.width * rectangle.height) >= 0.75;
      });
    }), { timeout: 10_000 }).toBe(true);
  } finally {
    releaseCoreGraph();
    releaseCardGraph();
  }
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
        tables: ['customer_service_cases', 'service_notes']
      }
    ]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', '[]');
    localStorage.setItem('forgetdm.entity-architecture.layout', JSON.stringify({
      nodes: {},
      groups: { 'app:service-app': { x: 880, y: 80 } }
    }));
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
    body: JSON.stringify({ nodes: [{ id: 'customer_service_cases' }, { id: 'service_notes' }], edges: [] })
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
  await page.route('**/api/datasources/4/tables/service_notes/columns?schema=test1', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([
      { column: 'note_id', type: 'bigint', nullable: false },
      { column: 'case_id', type: 'bigint', nullable: false }
    ])
  }));

  await page.goto('/entity-architecture');
  const customerNode = page.locator('.entity-architecture-table-node').filter({ hasText: 'customers' });
  const caseNode = page.locator('.entity-architecture-table-node').filter({ hasText: 'customer_service_cases' });
  const notesNode = page.locator('.entity-architecture-table-node').filter({ hasText: 'service_notes' });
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

  await caseNode.locator('.entity-architecture-flow-table-head').click();
  await notesNode.locator('.entity-architecture-flow-table-head').click({ modifiers: ['Control'] });
  await expect(page.getByText('2 tables selected', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Remove tables' }).click();
  await expect(page.locator('.entity-architecture-table-node')).toHaveCount(1);
  await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.applications') || '[]').length)).toBe(1);
  await expect.poll(async () => page.evaluate(() => {
    const layout = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.layout') || '{"nodes":{},"groups":{}}');
    return Object.keys(layout.nodes || {}).some((id) => id.startsWith('table:service-app:'))
      || Object.prototype.hasOwnProperty.call(layout.groups || {}, 'app:service-app');
  })).toBe(false);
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
