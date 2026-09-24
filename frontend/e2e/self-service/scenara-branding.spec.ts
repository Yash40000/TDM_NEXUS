import { expect, test } from '@playwright/test';

test('Scenara login preserves existing auth endpoint and theme preference key', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('forgetdm.theme', 'dark'));
  await page.route('**/api/**', route => route.fulfill({ contentType: 'application/json', body: JSON.stringify({ authenticated: false }) }));
  await page.goto('/login');
  await expect(page).toHaveTitle('Scenara');
  await expect(page.getByRole('heading', { name: 'Sign in to Scenara' })).toBeVisible();
  await expect(page.getByText('Use your Scenara workspace credentials.')).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('data-forge-theme', 'dark');
  await expect(page.locator('.forge-brand-mark')).toHaveText('S');
  await expect(page.locator('link[rel="icon"][href*="icon.svg"]')).toHaveCount(1);
});

test('Scenara shell and navigation retain existing feature routes', async ({ page }) => {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const data = path === '/api/auth/me' ? { authenticated: true, user: { userId: 1, username: 'tester', displayName: 'Tester', permissions: ['admin.all'] } }
      : path.endsWith('/demo') ? { name: 'Fictional sample', version: '1', dictionaryNotice: 'Example', samples: [], dictionary: [] } : [];
    return route.fulfill({ contentType: 'application/json', body: JSON.stringify(data) });
  });
  await page.goto('/temenos-masking');
  await expect(page).toHaveTitle('Scenara');
  await expect(page.getByRole('banner').getByText('Scenara', { exact: true })).toBeVisible();
  await expect(page.getByRole('banner').getByText('Intelligent Test Data & Automation')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Scenara Data Store' })).toHaveAttribute('href', '/intelligence-store');
  await expect(page.getByRole('link', { name: 'Entity Architecture' })).toHaveAttribute('href', '/entity-architecture');
  await expect(page.getByText(/Bundled with Scenara/)).toBeVisible();
});
