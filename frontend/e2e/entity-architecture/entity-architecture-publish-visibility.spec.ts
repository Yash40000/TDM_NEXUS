import { expect, test, type Route } from '@playwright/test';

test('publisher chooses and locks a coarse architecture audience', async ({ page }) => {
  let publishBody: Record<string, unknown> | null = null;
  const workspace = {
    entityId: 55,
    name: 'Claims customer architecture',
    description: 'Claims data for governed testing',
    domain: 'Claims',
    status: 'DRAFT',
    currentVersionNo: 2,
    publishedVersionNo: null,
    visibility: 'GROUP',
    root: { sliceId: 'claims-app', table: 'claim_customers', column: 'customer_id' },
    applications: [{
      id: 'claims-app',
      label: 'Claims core',
      dataSourceId: 22,
      dataSourceName: 'Claims database',
      schema: 'claims',
      tables: ['claim_customers']
    }],
    relationships: [],
    fieldRules: [],
    tablePlans: [],
    layout: { nodes: {}, groups: {} },
    expandedTableIds: [],
    planMode: 'PASSTHROUGH'
  };

  await page.route('**/api/**', async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    const method = request.method();
    if (path === '/api/auth/me') return json(route, {
      authenticated: true,
      user: {
        userId: 12,
        username: 'claims-owner',
        displayName: 'Claims Owner',
        roles: ['ARCHITECT'],
        permissions: ['datascope.read', 'datascope.manage'],
        groups: [{ id: 9, name: 'Claims QA' }]
      }
    });
    if (path === '/api/entity-architectures' && method === 'GET') return json(route, [{
      entityId: 55,
      name: workspace.name,
      domain: workspace.domain,
      status: workspace.status,
      currentVersionNo: workspace.currentVersionNo,
      publishedVersionNo: workspace.publishedVersionNo,
      visibility: workspace.visibility,
      applicationCount: 1,
      tableCount: 1
    }]);
    if (path === '/api/entity-architectures/55' && method === 'GET') return json(route, workspace);
    if (path === '/api/entity-architectures/55' && method === 'PUT') {
      return json(route, { ...workspace, ...(await request.postDataJSON()), visibility: workspace.visibility });
    }
    if (path === '/api/entity-architectures/55/publish' && method === 'POST') {
      publishBody = await request.postDataJSON() as Record<string, unknown>;
      return json(route, {
        ...workspace,
        status: 'PUBLISHED',
        currentVersionNo: 3,
        publishedVersionNo: 3,
        visibility: publishBody.visibility
      });
    }
    if (path === '/api/discovery/graph/22') return json(route, { nodes: [{ id: 'claim_customers' }], edges: [] });
    return json(route, []);
  });

  await page.goto('/entity-architecture?entityId=55');
  await expect(page.getByText('Claims customer architecture / draft')).toBeVisible();
  await expect(page.getByText('Audience: Owner group')).toBeVisible();

  await page.getByRole('button', { name: 'Publish and lock' }).click();
  const dialog = page.getByRole('dialog', { name: 'Publish entity application' });
  await expect(dialog.getByRole('radio', { name: /Owner group/ })).toHaveAttribute('aria-checked', 'true');
  await expect(dialog.getByText(/Named users and individually selected groups require a future ACL workflow/)).toBeVisible();
  await expect(dialog.getByRole('textbox')).toHaveCount(0);

  await dialog.getByRole('radio', { name: /Private/ }).click();
  await expect(dialog.getByRole('radio', { name: /Private/ })).toHaveAttribute('aria-checked', 'true');
  await dialog.getByRole('button', { name: 'Publish and lock' }).click();

  await expect.poll(() => publishBody).toEqual({ visibility: 'PRIVATE' });
  await expect(page.getByText('Claims customer architecture / published')).toBeVisible();
  await expect(page.getByText('Audience: Private')).toBeVisible();
  await expect(dialog).toHaveCount(0);
});

async function json(route: Route, body: unknown) {
  await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
}
