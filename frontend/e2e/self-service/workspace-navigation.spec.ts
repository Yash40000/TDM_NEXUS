import { test, expect, type Page } from '@playwright/test';

async function mock(page: Page, user = 'nav-admin', permissions = ['admin.all']) {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: user, permissions } });
    if (path === '/api/diagnostics/overview') return reply({ counts: { ACTIVE: 0, ATTENTION: 0, APPROVAL: 0, COMPLETED: 0, OTHER: 0 }, total: 0, runs: [], hasMore: false, checkedAt: new Date().toISOString(), scope: 'Your recorded operations' });
    if (path === '/api/diagnostics/runs') return reply({ runs: [], hasMore: false, canConfigureTrace: false });
    return reply([]);
  });
}

test('groups collapse, persist, and administration stays separate', async ({ page }, info) => {
  await mock(page); await page.goto('/');
  const nav = page.locator('.forge-shell-navbar');
  const group = nav.getByRole('button', { name: 'Data & architecture', exact: true });
  await expect(group).toHaveAttribute('aria-expanded', 'false');
  await expect(nav.getByRole('link', { name: 'Data Sources', exact: true })).not.toBeVisible();
  await group.click();
  await expect(nav.getByRole('link', { name: 'Data Sources', exact: true })).toBeVisible();
  await page.reload();
  await expect(group).toHaveAttribute('aria-expanded', 'true');
  await expect(nav.getByRole('link', { name: 'Access Control', exact: true })).toBeVisible();
  await page.screenshot({ path: info.outputPath('navigation-expanded.png'), fullPage: true });
});

test('task search supports keyboard, favorites and persistent per-user shortcuts', async ({ page }) => {
  await mock(page); await page.goto('/');
  await expect(page.getByRole('button', { name: 'Search navigation', exact: true })).toBeVisible();
  await page.keyboard.press('Control+k');
  const dialog = page.getByRole('dialog', { name: 'Go to a page' });
  await expect(dialog).toBeVisible();
  const search = dialog.getByRole('textbox', { name: 'Search pages and tasks' });
  await search.fill('find logs');
  await expect(dialog.getByRole('link', { name: /Run Diagnostics/ })).toBeVisible();
  await dialog.getByRole('button', { name: 'Pin Run Diagnostics', exact: true }).click();
  await search.press('ArrowDown');
  await expect(dialog.getByRole('link', { name: /Run Diagnostics/ })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL(/\/run-diagnostics$/);
  const favorites = page.getByRole('region', { name: 'Favorites', exact: true });
  await expect(favorites.getByRole('link', { name: 'Run Diagnostics', exact: true })).toBeVisible();
  await page.reload();
  await expect(favorites.getByRole('link', { name: 'Run Diagnostics', exact: true })).toBeVisible();
  await expect(page.locator('.forge-shell-navbar').getByRole('button', { name: 'Operations', exact: true })).toHaveAttribute('aria-expanded', 'true');
  await page.keyboard.press('Control+k'); await search.fill('no-matching-page-xyz');
  await expect(dialog.getByText(/No matching pages/)).toBeVisible();
  await page.keyboard.press('Escape'); await expect(dialog).not.toBeVisible();
});

test('recent pages never persist query strings and can be cleared', async ({ page }) => {
  await mock(page); await page.goto('/run-diagnostics?test-sensitive=not-stored');
  await expect(page.getByRole('heading', { name: 'Run diagnostics', exact: true })).toBeVisible();
  await page.locator('.forge-shell-navbar').getByRole('link', { name: 'Dashboard', exact: true }).click();
  const recent = page.getByRole('region', { name: 'Recent pages', exact: true });
  await expect(recent.getByRole('link', { name: 'Run Diagnostics', exact: true })).toBeVisible();
  const stored = await page.evaluate(() => localStorage.getItem('scenara.navigation.v1.nav-admin'));
  expect(stored).not.toContain('not-stored'); expect(stored).not.toContain('test-sensitive');
  await page.getByRole('button', { name: 'Clear recent pages' }).click();
  await expect(recent).toHaveCount(0);
});

test('restricted account cannot see or restore unauthorized shortcuts', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('scenara.navigation.v1.reader', JSON.stringify({ favorites: ['/access-control', '/run-diagnostics'], recent: ['/access-control'], expanded: {} }));
    localStorage.setItem('scenara.navigation.v1.nav-admin', JSON.stringify({ favorites: ['/agent-studio'], recent: ['/flow-studio'], expanded: {} }));
  });
  await mock(page, 'reader', ['dashboard.read', 'audit.read']); await page.goto('/');
  await expect(page.getByRole('button', { name: 'Search navigation', exact: true })).toBeVisible();
  await expect(page.locator('.forge-shell-navbar').getByRole('link', { name: 'Access Control' })).toHaveCount(0);
  await expect(page.locator('.forge-shell-navbar').getByRole('link', { name: 'Agent Studio' })).toHaveCount(0);
  await page.keyboard.press('Control+k');
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox').fill('permissions');
  await expect(dialog.getByRole('link')).toHaveCount(0);
  await page.keyboard.press('Escape');
  await page.goto('/access-control');
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible();
});

test('canvas starts compact, category menus work and width preference persists', async ({ page }, info) => {
  await mock(page); await page.goto('/agent-studio');
  const nav = page.locator('.forge-shell-navbar');
  await expect(nav.getByRole('button', { name: 'Expand sidebar' })).toBeVisible();
  await nav.getByRole('button', { name: 'Design & automate', exact: true }).click();
  await expect(page.getByRole('menuitem', { name: 'API Flow Studio', exact: true })).toBeVisible();
  await page.keyboard.press('Escape');
  await page.screenshot({ path: info.outputPath('navigation-compact.png'), fullPage: true });
  await nav.getByRole('button', { name: 'Expand sidebar' }).click();
  await expect(nav.getByRole('button', { name: 'Shrink sidebar' })).toBeVisible();
  await page.reload();
  await expect(nav.getByRole('button', { name: 'Shrink sidebar' })).toBeVisible();
});

test('mobile keeps full labels and closes the drawer on navigation', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 }); await mock(page); await page.goto('/');
  await page.getByRole('button', { name: 'Open navigation', exact: true }).click();
  const nav = page.locator('.forge-shell-navbar');
  await expect(nav.getByRole('button', { name: 'Search navigation', exact: true })).toBeVisible();
  await nav.getByRole('button', { name: 'Operations', exact: true }).click();
  await nav.getByRole('link', { name: 'Run Diagnostics', exact: true }).click();
  await expect(page).toHaveURL(/\/run-diagnostics$/);
  await expect(page.getByRole('button', { name: 'Open navigation', exact: true })).toBeVisible();
});

test('two tabs share favorites without repeatedly rewriting recent-page history', async ({ page, context }) => {
  await mock(page); await page.goto('/run-diagnostics');
  await expect(page.getByRole('heading', { name: 'Run diagnostics', exact: true })).toBeVisible();
  const other = await context.newPage(); await mock(other); await other.goto('/');
  await expect(other.getByRole('heading', { name: 'Your work, at a glance' })).toBeVisible();
  await page.keyboard.press('Control+k');
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox').fill('find logs');
  await dialog.getByRole('button', { name: 'Pin Run Diagnostics', exact: true }).click();
  await expect(other.getByRole('region', { name: 'Favorites' }).getByRole('link', { name: 'Run Diagnostics', exact: true })).toBeVisible();
  // A preference update from the first tab must not replace the second tab's last visit.
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('scenara.navigation.v1.nav-admin') || '{}').lastPath)).toBe('/');
  await page.keyboard.press('Escape');
  await page.locator('.forge-shell-navbar').getByRole('button', { name: 'Operations', exact: true }).click();
  await expect.poll(() => other.evaluate(() => JSON.parse(localStorage.getItem('scenara.navigation.v1.nav-admin') || '{}').lastPath)).toBe('/');
  await other.close();
});

test('navigation still works when browser preference storage is blocked', async ({ page }) => {
  await page.addInitScript(() => {
    const write = Storage.prototype.setItem;
    Storage.prototype.setItem = function(key, value) {
      if (key.startsWith('scenara.navigation.v1.')) throw new Error('Storage blocked for test');
      return write.call(this, key, value);
    };
  });
  await mock(page); await page.goto('/');
  await page.getByRole('button', { name: 'Search navigation', exact: true }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox').fill('find logs');
  await dialog.getByRole('button', { name: 'Pin Run Diagnostics', exact: true }).click();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('region', { name: 'Favorites' }).getByRole('link', { name: 'Run Diagnostics', exact: true })).toBeVisible();
});
