import { test, expect } from '@playwright/test';

test('persistent diagnostics exposes errors, trace controls and a downloadable support page', async ({ page }) => {
  let mode = 'STANDARD'; let configured: unknown;
  const run = { id: 'run-1', module: 'PROVISION', native_run_id: '42', observed_status: 'FAILED', updated_at: '2026-09-25T12:00:00Z', suppressed_count: 0 };
  const event = { id: 1, occurred_at: run.updated_at, severity: 'ERROR', event_type: 'RUN_EXCEPTION', observed_status: 'FAILED', message: 'Database operator could not be resolved. Check parameter types.', error_reference: 'reference-42', context: { table: 'CUSTOMER', sqlState: '42883' }, developer: { causes: [{ exception: 'java.sql.SQLException', frames: ['Worker.run:123'] }] } };
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'admin', permissions: ['admin.all'] } });
    if (path.endsWith('/settings')) { configured = route.request().postDataJSON(); mode = (configured as { level: string }).level; return reply({ level: mode }); }
    if (path.endsWith('/events')) return reply({ run, events: [event], hasMore: false, nextAfter: 1, effectiveLevel: mode, retentionDays: 45 });
    if (path === '/api/diagnostics/runs') return reply({ runs: [run], hasMore: false, canConfigureTrace: true, writeFailuresSinceStartup: 0 });
    return reply([]);
  });
  await page.goto('/run-diagnostics');
  await page.getByRole('button', { name: /PROVISION.*FAILED.*42/ }).click();
  await expect(page.getByText('CUSTOMER', { exact: true })).toBeVisible();
  await page.getByText('Developer details', { exact: true }).click();
  await expect(page.getByText(/Worker.run:123/)).toBeVisible();
  await page.getByText('Temporary diagnostics settings', { exact: true }).click();
  await page.getByRole('button', { name: 'Enable', exact: true }).click();
  await expect.poll(() => configured).toEqual({ level: 'DEBUG', minutes: 15 });
  await page.getByRole('button', { name: 'Stop trace', exact: true }).click();
  await expect.poll(() => mode).toBe('STANDARD');
  await page.getByRole('button', { name: 'Pause live' }).click();
  await expect(page.getByRole('button', { name: 'Resume live' })).toBeVisible();
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download diagnostics' }).click();
  expect((await download).suggestedFilename()).toBe('run-diagnostics-run-1.json');
  await page.reload(); await page.getByRole('button', { name: /PROVISION.*FAILED.*42/ }).click();
  await expect(page.getByText(/Reference: reference-42/)).toBeVisible();
});

test('reader has no trace controls and sees explicit unavailable state', async ({ page }) => {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 2, username: 'reader', permissions: ['audit.read'] } });
    if (path === '/api/diagnostics/runs') return route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ message: 'Diagnostic store unavailable' }) });
    return reply([]);
  });
  await page.goto('/run-diagnostics');
  await expect(page.getByText('Diagnostics unavailable', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Enable', exact: true })).toHaveCount(0);
});
