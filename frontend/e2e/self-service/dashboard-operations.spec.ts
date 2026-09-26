import { test, expect, Page } from '@playwright/test';

const now = new Date().toISOString();
const runs = [
  { id: 'run-failed', module: 'PROVISION', native_run_id: 'banking-load-42', category: 'ATTENTION', observed_status: 'FAILED', updated_at: now, event_count: 9, suppressed_count: 0, stale: false, latestEvent: { message: 'Target load failed. Check parameter types.', context: { table: 'CUSTOMER' } } },
  { id: 'run-active', module: 'GENERATION', native_run_id: 'customer-generation-12', category: 'ACTIVE', observed_status: 'RUNNING', updated_at: now, event_count: 4, suppressed_count: 0, stale: false, latestEvent: { message: 'Generating account records', context: { phase: 'Generation' } } },
  { id: 'run-done', module: 'API_FLOW', native_run_id: 'cards-api-demo', category: 'COMPLETED', observed_status: 'COMPLETED', updated_at: now, event_count: 17, suppressed_count: 0, stale: false, latestEvent: { message: 'Configured response assertions passed', context: {} } }
];
async function mock(page: Page, options: { failure?: boolean; permissions?: string[] } = {}) {
  const requests: string[] = [];
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url()); requests.push(url.pathname + url.search);
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (url.pathname === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'admin', permissions: options.permissions || ['admin.all'] } });
    if (url.pathname === '/api/diagnostics/overview') {
      if (options.failure) return route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ message: 'Diagnostic store unavailable' }) });
      const category = url.searchParams.get('category');
      return reply({ counts: { ACTIVE: 1, ATTENTION: 1, APPROVAL: 0, COMPLETED: 1, OTHER: 0 }, total: 3, runs: category === 'ALL' ? runs : runs.filter(r => r.category === category), hasMore: false, checkedAt: now, scope: 'All recorded operations', logging: { storeReadable: true, writeFailuresSinceStartup: 0 } });
    }
    if (url.pathname === '/api/business-entities') return reply([{ id: 19, name: 'Retail Banking Customer 360', status: 'PUBLISHED', createdAt: now }]);
    if (url.pathname === '/api/api-flows') return reply([{ id: 'agent-demo', name: 'Card requirements assistant', kind: 'AGENT', status: 'DRAFT', updatedAt: now }]);
    if (url.pathname === '/api/diagnostics/runs') return reply({ runs, hasMore: false, canConfigureTrace: true, writeFailuresSinceStartup: 0 });
    if (url.pathname.endsWith('/events')) return reply({ run: runs[0], events: [{ id: 1, message: 'Inspect this exact operation', context: {}, severity: 'ERROR', occurred_at: now, observed_status: 'FAILED' }], hasMore: false, effectiveLevel: 'STANDARD', nextAfter: 1, retentionDays: 45 });
    return reply([]);
  });
  return requests;
}

test('operations filters, compact layout and exact diagnostics drilldown', async ({ page }, info) => {
  await page.setViewportSize({ width: 1440, height: 950 });
  const requests = await mock(page);
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'Your work, at a glance' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Filter In progress' })).toContainText('1');
  await expect(page.getByText('banking-load-42', { exact: true })).toBeVisible();
  await expect(page.getByText('Enterprise readiness')).toHaveCount(0);
  expect(requests.some(r => r.startsWith('/api/api-flows'))).toBe(false);
  await page.screenshot({ path: info.outputPath('dashboard-desktop.png'), fullPage: true });
  await page.getByRole('button', { name: 'Filter Needs attention' }).click();
  await expect(page.getByRole('button', { name: 'Filter Needs attention' })).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText('customer-generation-12', { exact: true })).toHaveCount(0);
  expect(requests.some(r => r.includes('category=ATTENTION'))).toBe(true);
  await page.getByRole('button', { name: 'Pause live' }).click();
  await expect(page.getByRole('button', { name: 'Resume live' })).toBeVisible();
  await page.getByRole('link', { name: 'Inspect banking-load-42' }).click();
  await expect(page).toHaveURL(/run-diagnostics\?runId=run-failed/);
  await expect(page.getByText('Inspect this exact operation')).toBeVisible();
});

test('saved work is searchable and opens the exact architecture or agent', async ({ page }) => {
  await mock(page); await page.goto('/');
  await page.getByRole('tab', { name: 'Saved work' }).click();
  await expect(page.getByText('Retail Banking Customer 360', { exact: true })).toBeVisible();
  await expect(page.locator('a[href="/entity-architecture?entityId=19"]')).toHaveText(/Open design/);
  await page.getByRole('textbox', { name: 'Search saved work' }).fill('assistant');
  await expect(page.getByText('Retail Banking Customer 360', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('link', { name: 'Open design' })).toHaveAttribute('href', '/agent-studio?flowId=agent-demo');
});

test('unavailable evidence never shows a healthy zero', async ({ page }) => {
  await mock(page, { failure: true }); await page.goto('/');
  await expect(page.getByText('Operations unavailable', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Filter In progress' })).toContainText('—');
  await expect(page.getByText(/No attention states recorded/)).toHaveCount(0);
  await page.getByRole('tab', { name: 'Diagnostics health' }).click();
  await expect(page.getByText('Health evidence unavailable')).toBeVisible();
  await expect(page.getByText('Readable', { exact: true })).toHaveCount(0);
});

test('restricted user does not fetch unauthorized data or see admin health', async ({ page }) => {
  const requests = await mock(page, { permissions: ['dashboard.read', 'datascope.read'] }); await page.goto('/');
  await expect(page.getByText('Run history needs diagnostics access')).toBeVisible();
  await expect(page.getByRole('tab', { name: 'Diagnostics health' })).toHaveCount(0);
  await page.getByRole('tab', { name: 'Saved work' }).click();
  await expect(page.getByText('Retail Banking Customer 360', { exact: true })).toBeVisible();
  expect(requests.some(r => r.startsWith('/api/diagnostics/'))).toBe(false);
  expect(requests.some(r => r.startsWith('/api/synthetic/'))).toBe(false);
});

test('mobile dashboard fits the viewport and shows an honest empty state', async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 }); await mock(page);
  await page.route('**/api/diagnostics/overview?**', route => route.fulfill({ contentType: 'application/json', body: JSON.stringify({ counts: { ACTIVE: 0, ATTENTION: 0, APPROVAL: 0, COMPLETED: 0, OTHER: 0 }, total: 0, runs: [], hasMore: false, checkedAt: now, scope: 'Your recorded operations' }) }));
  await page.goto('/');
  await expect(page.getByText('No recorded operations in this view')).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true);
  await page.screenshot({ path: info.outputPath('dashboard-mobile.png'), fullPage: true });
});
