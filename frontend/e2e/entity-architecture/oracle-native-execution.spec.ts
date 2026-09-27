import { test, expect, type Page } from '@playwright/test';

const runId = '12345678-1234-1234-1234-123456789abc';
const initial = { id: runId, worker_id: 'lab', status: 'PREVIEW', stage: 'PREFLIGHT', expires_at: '2030-01-01T00:00:00Z', evidence: {}, events: [] };
async function setup(page: Page, enabled = true) {
  let history: unknown[] = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all'] } };
    if (path === '/api/datasources') body = [];
    if (['/api/virtualization/pool', '/api/virtualization/zfs', '/api/virtualization/docker'].includes(path)) body = {};
    if (path.endsWith('/execution/configuration')) body = { enabled, workers: enabled ? [{ id: 'lab', label: 'Isolated lab', sourceId: 11 }] : [] };
    if (path.endsWith('/execution/runs')) body = history;
    if (path.endsWith('/execution/previews')) { body = initial; history = [initial]; }
    if (path.endsWith('/execute')) { body = { ...initial, status: 'DISPATCHED' }; history = [body]; }
    if (path.endsWith('/reconcile')) { body = { ...initial, status: 'SNAPSHOT_CAPTURED', stage: 'COMPLETE', evidence: { snapshot: `tank/scenara/stage@scenara-${runId}` } }; history = [body]; }
    await route.fulfill({ json: body });
  });
  await page.goto('/virtualization'); await page.getByRole('tab', { name: 'Oracle native', exact: true }).click();
}
async function preview(page: Page) {
  const panel = page.getByTestId('oracle-native-execution');
  await panel.getByRole('button', { name: 'Choose isolated worker' }).click();
  await page.getByRole('dialog').getByRole('button', { name: /Isolated lab/ }).click();
  await panel.getByLabel('Native execution recovery SCN (exclusive)').fill('9007199254740993');
  await panel.getByRole('checkbox', { name: /I acknowledge whole-database scope/ }).check();
  await panel.getByRole('button', { name: 'Check worker and create execution preview' }).click();
  await expect(panel.getByText('Single-use restore approval')).toBeVisible();
  return panel;
}
test('disabled worker never offers restore action', async ({ page }) => {
  await setup(page, false); await expect(page.getByText(/Disabled by default/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Execute isolated restore' })).toHaveCount(0);
});
test('requires preview and consent; saved outcome is not a usable VDB', async ({ page }) => {
  await setup(page); const panel = await preview(page);
  const execute = panel.getByRole('button', { name: 'Execute isolated restore' }); await expect(execute).toBeDisabled();
  await panel.getByRole('checkbox', { name: /I approve writing only/ }).check(); await execute.click();
  await expect(execute).toHaveCount(0); await expect(panel.getByText('DISPATCHED', { exact: true })).toBeVisible();
  await panel.getByRole('button', { name: /Check worker status/ }).click();
  await expect(panel.getByText('SNAPSHOT CAPTURED', { exact: true })).toBeVisible();
  await expect(panel.getByText('Not application-ready. No database was opened or published.')).toBeVisible();
});
test('edited SCN invalidates approval', async ({ page }) => {
  await setup(page); const panel = await preview(page);
  await panel.getByLabel('Native execution recovery SCN (exclusive)').fill('9007199254740994');
  await expect(panel.getByRole('button', { name: 'Execute isolated restore' })).toHaveCount(0);
});
test('uncertain execution response removes run action and leaves status reconciliation', async ({ page }) => {
  await setup(page); const panel = await preview(page);
  await page.route('**/execution/runs/*/execute', route => route.fulfill({ status: 504, json: { message: 'Outcome unavailable. Reconcile run status.' } }));
  await panel.getByRole('checkbox', { name: /I approve writing only/ }).check();
  await panel.getByRole('button', { name: 'Execute isolated restore' }).click();
  await expect(panel.getByText('Outcome unavailable. Reconcile run status.')).toBeVisible();
  await expect(panel.getByRole('button', { name: 'Execute isolated restore' })).toHaveCount(0);
});
