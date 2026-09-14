import { expect, test, type Page, type Route } from '@playwright/test';

test('browses approved artifacts and carries the selected artifact into publication', async ({ page }) => {
  let published: Record<string, unknown> | null = null;
  await installPublishApi(page, (body) => { published = body; });

  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Publish product', exact: true }).click();

  const publishDialog = page.getByRole('dialog', { name: 'Publish governed data product' });
  await expect(publishDialog.getByText('No approved artifact selected')).toBeVisible();
  await expect(publishDialog.getByRole('button', { name: 'Publish product', exact: true })).toBeDisabled();
  await publishDialog.getByRole('button', { name: 'Browse artifacts' }).click();

  const picker = page.getByRole('dialog', { name: 'Browse approved artifacts' });
  const search = picker.getByLabel('Search approved artifacts');
  await search.fill('synthetic');
  await expect(picker.getByText('Card payload generator')).toBeVisible();
  await expect(picker.getByText('Core customer subset')).toHaveCount(0);

  await search.fill('syn-42');
  await expect(picker.getByText('Card payload generator')).toBeVisible();
  await search.fill('JSON API payload');
  await expect(picker.getByText('Card payload generator')).toBeVisible();

  await search.fill('does-not-exist');
  await expect(picker.getByText('No approved artifacts match this search')).toBeVisible();

  await search.fill('Card payload generator');
  await picker.getByRole('button', { name: 'Select Synthetic artifact Card payload generator (syn-42)' }).click();
  await expect(picker).toBeHidden();
  await expect(publishDialog.getByText('Card payload generator')).toBeVisible();
  await expect(publishDialog.getByText('Artifact ID: syn-42')).toBeVisible();
  await expect(publishDialog.getByLabel('Catalog name')).toHaveValue('Card payload generator');
  await expect(publishDialog.getByLabel('Tester-facing description')).toHaveValue('Produces governed JSON API payload fixtures.');

  await publishDialog.getByRole('button', { name: 'Change artifact' }).click();
  await page.getByRole('dialog', { name: 'Browse approved artifacts' })
    .getByRole('button', { name: 'Select Datascope artifact Core customer subset (scope-17)' }).click();
  await expect(publishDialog.getByLabel('Catalog name')).toHaveValue('Core customer subset');
  await expect(publishDialog.getByLabel('Tester-facing description')).toHaveValue('Approved masked customer subset for integration testing.');
  await expect(publishDialog.getByLabel('Maximum driver rows')).toBeVisible();

  await publishDialog.getByRole('button', { name: 'Publish product', exact: true }).click();
  await expect.poll(() => published).toMatchObject({
    productType: 'DATASCOPE',
    artifactId: 'scope-17',
    label: 'Core customer subset',
    description: 'Approved masked customer subset for integration testing.'
  });
});

async function installPublishApi(page: Page, onPublish: (body: Record<string, unknown>) => void) {
  const candidates = [
    {
      productType: 'DATASCOPE',
      artifactId: 'scope-17',
      name: 'Core customer subset',
      description: 'Approved masked customer subset for integration testing.'
    },
    {
      productType: 'SYNTHETIC',
      artifactId: 'syn-42',
      name: 'Card payload generator',
      description: 'Produces governed JSON API payload fixtures.'
    },
    {
      productType: 'MAPPING',
      artifactId: 'mapping-9',
      name: 'Payments tokenization policy',
      description: 'Approved deterministic cross-system masking design.'
    }
  ];

  await page.route('**/api/**', async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (path === '/api/auth/me') return json(route, {
      authenticated: true,
      user: {
        userId: 9001,
        username: 'catalog-manager',
        displayName: 'Catalog Manager',
        roles: ['CATALOG_MANAGER'],
        permissions: ['datascope.manage'],
        groups: []
      }
    });
    if (path === '/api/self-service/v2/candidates') return json(route, candidates);
    if (path === '/api/self-service/v2/products' && request.method() === 'GET') return json(route, []);
    if (path === '/api/self-service/v2/products' && request.method() === 'POST') {
      const body = await request.postDataJSON() as Record<string, unknown>;
      onPublish(body);
      return json(route, { id: 'product-1', ...body });
    }
    return json(route, []);
  });
}

function json(route: Route, body: unknown, status = 200) {
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
