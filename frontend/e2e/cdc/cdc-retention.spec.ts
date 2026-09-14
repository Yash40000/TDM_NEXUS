import { expect, test } from '@playwright/test';

test('retains shared history during apply and explains deferred cleanup', async ({ page }) => {
  const applyRequests: unknown[] = [];
  const retentionReason = 'Shared CDC history was retained for existing bookmarks and target checkpoints.';
  await page.route('**/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = {
      authenticated: true,
      user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [] }
    };
    if (path === '/api/datasources') body = [
      { id: 1, name: 'CDC source', kind: 'POSTGRES', role: 'SOURCE' },
      { id: 2, name: 'CDC target', kind: 'POSTGRES', role: 'TARGET' }
    ];
    if (path === '/api/cdc/datasources/1/status') body = {
      dataSourceId: 1, dataSourceName: 'CDC source', active: true, status: 'ACTIVE',
      mechanism: 'POSTGRES_LOGICAL', bufferedChanges: 3, rowsCaptured: 3,
      lag: 0, lagUnit: 'bytes', confirmedLsn: '0/20'
    };
    if (path === '/api/cdc/datasources/1/preflight') body = { ok: true, messages: [], mechanism: 'POSTGRES_LOGICAL' };
    if (path === '/api/cdc/datasources/1/apply') {
      applyRequests.push(route.request().postDataJSON());
      // Older queued requests can still carry the server's deferred-purge explanation.
      body = { applied: true, upserts: 3, deletes: 0, purgedFromBuffer: 0, purgeDeferred: true, purgeDeferredReason: retentionReason };
    }
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });

  await page.goto('/cdc');
  await page.getByRole('textbox', { name: 'Source', exact: true }).click();
  await page.getByRole('option', { name: /CDC source/ }).click();
  await expect(page.getByText('Shared CDC history retained', { exact: true })).toBeVisible();
  await expect(page.getByText(/Dependency-aware cleanup for bookmarks and target checkpoints is not available yet/)).toBeVisible();
  await expect(page.getByRole('switch', { name: 'purge', exact: true })).toHaveCount(0);
  await expect(page.getByRole('checkbox', { name: 'purge', exact: true })).toHaveCount(0);
  await page.getByPlaceholder('Target (PostgreSQL)').click();
  await page.getByRole('option', { name: /CDC target/ }).click();
  await page.getByRole('button', { name: 'Apply', exact: true }).click();

  await expect.poll(() => applyRequests.length).toBe(1);
  expect(applyRequests[0]).toEqual({ targetDataSourceId: 2, purge: false });
  await expect(page.getByText(retentionReason, { exact: true })).toBeVisible();

  await page.getByPlaceholder('as-of change #').fill('12');
  await page.getByRole('button', { name: 'Replay to point', exact: true }).click();
  await expect.poll(() => applyRequests.length).toBe(2);
  expect(applyRequests[1]).toEqual({ targetDataSourceId: 2, purge: false, throughChangeId: 12 });
});
