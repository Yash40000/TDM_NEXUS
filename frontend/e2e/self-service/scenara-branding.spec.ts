import { expect, test } from '@playwright/test';

test('TDM Nexus login preserves existing auth endpoint and theme preference key', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('forgetdm.theme', 'dark'));
  await page.route('**/api/**', route => route.fulfill({ contentType: 'application/json', body: JSON.stringify({ authenticated: false }) }));
  await page.goto('/login');
  await expect(page).toHaveTitle('TDM Nexus');
  await expect(page.getByRole('heading', { name: 'Sign in to TDM Nexus' })).toBeVisible();
  await expect(page.getByText('Use your TDM Nexus workspace credentials.')).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('data-forge-theme', 'dark');
  await expect(page.locator('.forge-brand-mark svg')).toHaveCount(1);
  await expect(page.locator('link[rel="icon"][href*="icon.svg"]')).toHaveCount(1);
});

test('TDM Nexus shell and navigation retain existing feature routes', async ({ page }) => {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const data = path === '/api/auth/me' ? { authenticated: true, user: { userId: 1, username: 'tester', displayName: 'Tester', permissions: ['admin.all'] } }
      : path.endsWith('/demo') ? { name: 'Fictional sample', version: '1', dictionaryNotice: 'Example', samples: [], dictionary: [] } : [];
    return route.fulfill({ contentType: 'application/json', body: JSON.stringify(data) });
  });
  await page.goto('/temenos-masking');
  await expect(page).toHaveTitle('TDM Nexus');
  await expect(page.getByRole('banner').getByText('TDM Nexus', { exact: true })).toBeVisible();
  await expect(page.getByRole('banner').getByText('A test data management tool')).toBeVisible();
  // Navigation groups start collapsed; open the one that holds these links.
  const group = page.locator('.forge-shell-navbar').getByRole('button', { name: 'Data & architecture', exact: true });
  if ((await group.getAttribute('aria-expanded')) !== 'true') await group.click();
  await expect(page.getByRole('link', { name: 'TDM Nexus Data Store' })).toHaveAttribute('href', '/intelligence-store');
  await expect(page.getByRole('link', { name: 'Entity Architecture' })).toHaveAttribute('href', '/entity-architecture');
  await expect(page.getByText(/Bundled with TDM Nexus/)).toBeVisible();
});
