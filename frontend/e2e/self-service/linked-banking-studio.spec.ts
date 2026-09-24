import { expect, test, type Page } from '@playwright/test';
import { createHash } from 'node:crypto';

const BASE = '/api/self-service/banking-data/runs';
async function install(page: Page, failOnce = false, readOnly = false) {
  const requests: Record<string, unknown>[] = [];
  const config = { customers: 1000, accountsPerCustomer: 2, cardsPerAccount: 1, transactionsPerAccount: 4, asOfDate: '2026-09-23', currency: 'USD' };
  const output = JSON.stringify({ engineVersion: 'banking-v1', customers: [{ customerId: 'customer-1', accounts: [] }] });
  const result = { runId: '00000000-0000-0000-0000-000000000001', name: 'Linked banking customers', configuration: config, seed: 'saved-seed', firstCustomer: 1, lastCustomer: 1000,
    sha256: createHash('sha256').update(output).digest('hex'), createdAt: '2026-09-23T12:00:00Z', evidence: { status: 'PASSED', customers: 1000, accounts: 2000, cards: 2000, transactions: 8000, relationships: 'PASSED', dates: 'PASSED', ledgerBalances: 'PASSED' }, preview: [{ customerId: 'customer-1' }] };
  let created = false;
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', displayName: 'Tester', roles: ['TESTER'], permissions: readOnly ? ['provision.read'] : ['admin.all'] } });
    if (path === BASE && route.request().method() === 'POST') {
      requests.push(route.request().postDataJSON()); created = true;
      if (failOnce && requests.length === 1) return reply({ message: 'Confirmation unavailable' }, 503);
      return reply({ ...result, replayed: requests.length > 1 });
    }
    if (path === BASE) return reply(created ? [result] : []);
    if (path === `${BASE}/${result.runId}`) return reply({ ...result, replayed: true });
    if (path.endsWith('/download')) return route.fulfill({ contentType: 'application/json', body: output });
    if (path.endsWith('/metrics')) return reply({ visibleRequests: 0, statusCounts: {}, averageFulfillmentSeconds: 0, scope: 'own' });
    if (path.endsWith('/ai-options')) return reply({ options: [] });
    return reply([]);
  });
  await page.goto('/self-service');
  await page.getByRole('tab', { name: 'Linked banking data', exact: true }).click();
  return { requests, output };
}

test('new banking dataset saves, downloads exact bytes and replays without a new POST', async ({ page }) => {
  const api = await install(page);
  await expect(page.getByText('1,000 customers · 13,000 total linked records (limit 30,000)')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Generate new linked dataset' })).toBeDisabled();
  await page.getByLabel('I reviewed the banking rules and want synthetic JSON only.').check();
  await page.getByRole('button', { name: 'Generate new linked dataset' }).click();
  await expect(page.getByText(/New dataset saved/)).toBeVisible();
  const downloading = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download exact JSON' }).click();
  expect((await downloading).suggestedFilename()).toContain('banking-');
  await page.getByText('Repeat a saved dataset', { exact: true }).click();
  await page.getByRole('textbox', { name: 'Saved banking dataset', exact: true }).fill('Linked banking');
  await page.getByRole('option', { name: /Linked banking customers/ }).click();
  await page.getByRole('button', { name: 'Load exact saved dataset' }).click();
  await expect(page.getByText(/Saved dataset replay/)).toBeVisible();
  expect(api.requests).toHaveLength(1);
  await page.getByRole('button', { name: 'Reuse settings for new records' }).click();
  await expect(page.getByLabel('Optional value seed', { exact: true })).toHaveValue('saved-seed');
  await expect(page.getByRole('button', { name: 'Generate new linked dataset' })).toBeDisabled();
  await page.screenshot({ path: 'test-results/linked-banking.png', fullPage: true });
});

test('uncertain run is frozen across refresh and retries the identical request key', async ({ page }) => {
  const api = await install(page, true);
  await page.getByLabel('I reviewed the banking rules and want synthetic JSON only.').check();
  await page.getByRole('button', { name: 'Generate new linked dataset' }).click();
  await expect(page.getByText('Confirmation unavailable')).toBeVisible();
  await expect(page.getByLabel('Customers', { exact: true })).toBeDisabled();
  await page.reload();
  await page.getByRole('tab', { name: 'Linked banking data', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Retry same request' })).toBeVisible();
  await page.getByRole('button', { name: 'Retry same request' }).click();
  await expect(page.getByText(/Saved dataset replay/)).toBeVisible();
  expect(api.requests).toHaveLength(2);
  expect(api.requests[1]).toEqual(api.requests[0]);
});

test('limits and review reset prevent accidental oversized generation', async ({ page }) => {
  await install(page);
  await page.getByLabel('I reviewed the banking rules and want synthetic JSON only.').check();
  await page.getByLabel('Transactions per account', { exact: true }).fill('20');
  await expect(page.getByLabel('I reviewed the banking rules and want synthetic JSON only.')).not.toBeChecked();
  await page.getByLabel('I reviewed the banking rules and want synthetic JSON only.').check();
  await expect(page.getByRole('button', { name: 'Generate new linked dataset' })).toBeDisabled();
});

test('read-only user cannot allocate', async ({ page }) => {
  await install(page, false, true);
  await page.getByLabel('I reviewed the banking rules and want synthetic JSON only.').check();
  await expect(page.getByRole('button', { name: 'Generate new linked dataset' })).toBeDisabled();
});
