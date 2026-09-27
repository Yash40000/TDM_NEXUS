import { test, expect, type Page } from '@playwright/test';

async function app(page: Page, enabled = false) {
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } };
    if (path === '/api/datasources') body = [{ id: 1, name: 'PostgreSQL fixture', kind: 'POSTGRES', role: 'SOURCE' }];
    if (path === '/api/virtualization/zfs') body = { available: true, pool: 'tank/scenara', postgresNativeEnabled: enabled, postgresNativeVersion: 17, postgresPitrReady: false };
    if (path === '/api/virtualization/pool' || path === '/api/virtualization/docker') body = {};
    if (path === '/api/virtualization/snapshots') body = [{ id: 1, sourceId: 1, name: 'Verified PG fixture', snapshotType: 'DSOURCE', provider: 'ZFS', manifestHash: 'PG17:' + 'a'.repeat(64), tableCount: 0, rowCount: 0, storedBytes: 8192, logicalBytes: 8192, storagePath: 'zfs:tank/scenara/fixture@s1' }];
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/virtualization');
}

async function capture(page: Page) {
  await page.getByRole('button', { name: 'Capture snapshot', exact: true }).first().click();
  await page.getByRole('textbox', { name: 'Source database', exact: true }).click();
  await page.getByRole('dialog', { name: 'Select source database' }).getByRole('button', { name: /PostgreSQL fixture/ }).click();
  await page.getByRole('textbox', { name: 'Provider', exact: true }).click();
  await page.getByRole('option', { name: 'ZFS copy-on-write', exact: true }).click();
}

test('unqualified physical PostgreSQL is clearly gated without breaking logical capture', async ({ page }) => {
  await app(page);
  await capture(page);
  await expect(page.getByText('Experimental PostgreSQL 17 physical recovery', { exact: true })).toBeVisible();
  await expect(page.getByText(/Disabled until a dedicated Linux\/ZFS lab is qualified/)).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Schema', exact: true })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Capture', exact: true })).toBeDisabled();
  await page.getByRole('textbox', { name: 'Provider', exact: true }).click();
  await page.getByRole('option', { name: 'Storage pool (portable logical VDB)', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Capture', exact: true })).toBeEnabled();
});

test('enabled physical capture still explains whole-cluster scope and limitations', async ({ page }) => {
  await app(page, true);
  await capture(page);
  await expect(page.getByText(/Captures the whole cluster, not just the selected schema/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Capture', exact: true })).toBeEnabled();
});

test('physical snapshots are not mislabeled empty and cannot request unsupported PITR or NFS', async ({ page }) => {
  await app(page, true);
  await expect(page.getByText('Verified physical cluster · row counts not measured', { exact: true })).toBeVisible();
  await expect(page.getByText('Empty snapshot. Re-capture with the correct schema.')).toHaveCount(0);
  await page.getByRole('button', { name: 'Provision', exact: true }).click();
  await expect(page.getByText('Verified snapshot only', { exact: true })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Point in time', exact: true })).toBeDisabled();
  await expect(page.getByRole('textbox', { name: 'Target environment', exact: true })).toBeDisabled();
  await expect(page.getByRole('textbox', { name: 'Target data source', exact: true })).toBeDisabled();
});
