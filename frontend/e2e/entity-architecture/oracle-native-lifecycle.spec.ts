import { test, expect, type Page } from '@playwright/test';

const id = '12345678-1234-1234-1234-123456789abc';
const parentId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
const captured = { id: parentId, worker_id: 'lab', operation: 'RESTORE', status: 'SNAPSHOT_CAPTURED', stage: 'COMPLETE', expires_at: '2030-01-01', evidence: {}, events: [] };
const preview = { ...captured, id, operation: 'OPEN', status: 'PREVIEW' };
async function setup(page: Page, enabled = true) {
  let history = [captured];
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (url === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'] } };
    if (['/api/virtualization/pool', '/api/virtualization/zfs', '/api/virtualization/docker'].includes(url)) body = {};
    if (url.endsWith('/execution/configuration')) body = { enabled: true, lifecycleEnabled: enabled, workers: [{ id: 'lab', label: 'Quarantined lab', sourceId: 11 }] };
    if (url.endsWith('/execution/runs')) body = history;
    if (url.endsWith('/lifecycle-previews')) { body = preview; history = [captured, preview]; }
    if (url.endsWith('/execute')) { body = { ...preview, status: 'DISPATCHED' }; history = [captured, { ...preview, status: 'DISPATCHED' }]; }
    if (url.endsWith('/reconcile')) { body = { ...preview, status: 'OPEN_RESTRICTED' }; history = [{ ...captured, status: 'SUPERSEDED' }, { ...preview, status: 'OPEN_RESTRICTED' }]; }
    await route.fulfill({ json: body });
  });
  await page.goto('/virtualization'); await page.getByRole('tab', { name: 'Oracle native', exact: true }).click();
  await page.getByText('Native database lifecycle - isolated lab', { exact: true }).click();
  return page.getByTestId('oracle-native-lifecycle');
}
async function ready(page: Page) {
  const panel = await setup(page);
  await panel.getByRole('button', { name: 'Choose target worker profile' }).click();
  await page.getByRole('dialog').getByRole('button', { name: /Quarantined lab/ }).click();
  await panel.getByRole('button', { name: /Parent:/ }).click();
  await page.getByRole('dialog').getByRole('button', { name: /lab \/ RESTORE \/ aaaaaaaa/ }).click();
  await panel.getByLabel('Recovery SCN (exclusive, decimal string)').fill('9007199254740993');
  await panel.getByRole('checkbox', { name: /I acknowledge isolated-lab writes/ }).check();
  await panel.getByRole('button', { name: 'Check lifecycle prerequisites' }).click();
  await expect(panel.getByText('Single-use approval: Open recovered auxiliary')).toBeVisible();
  return panel;
}
test('lifecycle remains separately disabled and clearly unqualified', async ({ page }) => {
  const panel = await setup(page, false);
  await expect(panel.getByText(/Lifecycle execution is disabled/)).toBeVisible();
  await expect(panel.getByRole('button', { name: 'Check lifecycle prerequisites' })).toBeDisabled();
});
test('lifecycle preview is bound to settings and explicit approval', async ({ page }) => {
  const panel = await ready(page);
  await expect(panel.getByRole('button', { name: 'Execute approved lifecycle operation' })).toBeDisabled();
  await panel.getByLabel('Recovery SCN (exclusive, decimal string)').fill('9007199254740994');
  await expect(panel.getByRole('button', { name: 'Execute approved lifecycle operation' })).toHaveCount(0);
});
test('lost lifecycle response does not offer blind replay', async ({ page }) => {
  const panel = await ready(page);
  await page.route('**/execution/runs/*/execute', route => route.fulfill({ status: 504, json: { message: 'Outcome uncertain; reconcile the worker.' } }));
  await panel.getByRole('checkbox', { name: 'I approve: Open recovered auxiliary' }).check();
  await panel.getByRole('button', { name: 'Execute approved lifecycle operation' }).click();
  await expect(panel.getByText('Outcome uncertain; reconcile the worker.')).toBeVisible();
  await expect(panel.getByRole('button', { name: 'Execute approved lifecycle operation' })).toHaveCount(0);
});
test('bookmark picker explicitly warns that it stops the database', async ({ page }) => {
  const panel = await setup(page);
  await panel.getByRole('button', { name: 'Open recovered auxiliary', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: /Capture a closed bookmark/ }).click();
  await expect(panel.getByText('Stops this quarantined database and unmounts its dataset. This causes downtime.')).toBeVisible();
});
