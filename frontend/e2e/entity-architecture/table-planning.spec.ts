import { expect, test } from '@playwright/test';

test('table selection query and traversal controls update without a runtime error', async ({ page }) => {
  const pageErrors: Error[] = [];
  page.on('pageerror', (error) => pageErrors.push(error));

  await page.addInitScript(() => {
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('DRAFT'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{
      id: 'customer-app',
      label: 'Customer source',
      dataSourceId: 2,
      dataSourceName: 'sourceDB',
      schema: 'test',
      tables: ['customers']
    }]));
    localStorage.setItem('forgetdm.entity-architecture.table-plans', '[]');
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
    if (url.pathname === '/api/discovery/graph/2') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ nodes: [{ id: 'customers' }], edges: [] })
      });
    }
    if (url.pathname === '/api/datasources/2/tables/customers/columns') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          { column: 'customer_id', type: 'bigint', nullable: false },
          { column: 'status', type: 'varchar', nullable: false }
        ])
      });
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });

  await page.goto('/entity-architecture');
  await page.getByRole('button', { name: 'Configure row selection for customers' }).click();

  const predicate = page.getByPlaceholder("status = 'ACTIVE' AND opened_at >= DATE '2025-01-01'");
  const query = "status = 'ACTIVE' AND customer_id > 100";
  await predicate.pressSequentially(query);
  await expect(predicate).toHaveValue(query);

  await page.getByRole('button', { name: 'Add criterion' }).click();
  const criterionValue = page.getByPlaceholder('value', { exact: true });
  await criterionValue.pressSequentially('ACTIVE');
  await expect(criterionValue).toHaveValue('ACTIVE');

  const requiredParents = page.getByRole('switch', { name: 'Q1 required parents' });
  const dependentChildren = page.getByRole('switch', { name: 'Q2 dependent children' });
  await expect(requiredParents).toBeChecked();
  await expect(dependentChildren).toBeChecked();
  await requiredParents.click();
  await dependentChildren.click();
  await expect(requiredParents).not.toBeChecked();
  await expect(dependentChildren).not.toBeChecked();

  expect(pageErrors).toEqual([]);
});
