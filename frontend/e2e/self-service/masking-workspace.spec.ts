import { expect, test, type Page } from '@playwright/test';
async function mock(page: Page, permissions = ['admin.all']) {
  const writes: string[] = [];
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const body = (value: unknown) => route.fulfill({ json: value });
    if (route.request().method() !== 'GET') {
      writes.push(path);
      if (path === '/api/policies/preview') return body({ original: 'fictional', masked: 'MASKED' });
      return body({});
    }
    if (path === '/api/auth/me') return body({ authenticated: true, user: { username: 'workspace-test', permissions } });
    if (path === '/api/policies') return body([{ id: 1, name: 'Customer policy', schemaName: 'public' }]);
    if (path === '/api/policies/functions') return body(['FIXED', 'EMAIL', 'SCRIPT']);
    return body([]);
  });
  return writes;
}
test('one navigation entry, policies by default, compatible legacy routes', async ({ page }) => {
  await mock(page); await page.goto('/masking');
  await expect(page.getByRole('tab', { name: 'Masking policies', exact: true })).toHaveAttribute('aria-selected', 'true');
  const nav = page.locator('.forge-shell-navbar');
  await expect(nav.getByRole('link', { name: 'Data Masking', exact: true })).toBeVisible();
  await expect(nav.getByRole('link', { name: /Masking Studio|Masking Scripts|Masking Policies/ })).toHaveCount(0);
  await page.goto('/masking-studio?example=keep');
  await expect(page).toHaveURL(/\/masking\?example=keep&tab=functions$/);
  await expect(page.getByRole('tab', { name: 'Masking functions', exact: true })).toHaveAttribute('aria-selected', 'true');
  await page.goto('/masking-scripts'); await expect(page).toHaveURL(/\/masking\?tab=scripts$/);
  await page.goto('/masking-policies'); await expect(page).toHaveURL(/\/masking$/);
});
test('policy rule survives function testing and explicit configuration handoff', async ({ page }) => {
  const writes = await mock(page); await page.goto('/masking');
  await page.getByRole('button', { name: 'Open', exact: true }).click();
  await page.getByRole('textbox', { name: 'Table', exact: true }).fill('customers');
  await page.getByRole('textbox', { name: 'Column', exact: true }).fill('email');
  await page.getByRole('button', { name: 'Browse & test functions', exact: true }).click();
  await page.getByRole('button', { name: 'Configure FIXED', exact: true }).click();
  await page.getByRole('textbox', { name: 'Fixed value', exact: true }).fill('fixture@example.test');
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await page.getByRole('button', { name: 'Use in policy', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Table', exact: true })).toHaveValue('customers');
  await expect(page.getByRole('textbox', { name: 'Column', exact: true })).toHaveValue('email');
  await page.getByRole('button', { name: 'Use tested configuration', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Fixed value', exact: true })).toHaveValue('fixture@example.test');
  expect(writes).toEqual(['/api/policies/preview']);
});
test('script drafts and browser back survive tab switches without saving', async ({ page }) => {
  const writes = await mock(page); await page.goto('/masking?tab=scripts');
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return "unsaved"');
  await page.getByRole('tab', { name: 'Masking policies', exact: true }).click();
  await expect(page).toHaveURL(/\/masking$/);
  await page.getByRole('tab', { name: 'Masking functions', exact: true }).click();
  await expect(page).toHaveURL(/\/masking\?tab=functions$/);
  await page.goBack();
  await expect(page.getByRole('tab', { name: 'Masking policies', exact: true })).toHaveAttribute('aria-selected', 'true');
  await page.getByRole('tab', { name: 'Custom scripts', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Lua source', exact: true })).toHaveValue('return "unsaved"');
  expect(writes).toHaveLength(0);
});
test('legacy bookmarks retain policy permissions and old favorites migrate', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('scenara.navigation.v1.workspace-test', JSON.stringify({ favorites: ['/masking-studio', '/masking-scripts', '/masking-policies'], recent: [], expanded: {} })));
  await mock(page, ['policy.read']); await page.goto('/masking-scripts');
  await expect(page.getByRole('heading', { name: 'Custom scripts', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Save new', exact: true })).toHaveCount(0);
  const favorites = page.getByRole('region', { name: 'Favorites', exact: true });
  await expect(favorites.getByRole('link', { name: 'Data Masking', exact: true })).toHaveCount(1);
});

test('policy inventory uses full workspace width below a compact header', async ({ page }, info) => {
  await mock(page); await page.goto('/masking');
  const panel = page.getByRole('tabpanel', { name: 'Masking policies', exact: true });
  await expect(page.getByText('Policy inventory', { exact: true })).toBeVisible();
  const main = await page.locator('main.forge-page').boundingBox();
  const box = await panel.boundingBox();
  expect(main).not.toBeNull(); expect(box).not.toBeNull();
  expect(box!.x - main!.x).toBeLessThan(25);
  expect(box!.width / main!.width).toBeGreaterThan(.94);
  expect(box!.y - main!.y).toBeLessThan(85);
  await page.screenshot({ path: info.outputPath('masking-workspace-desktop.png'), animations: 'disabled' });
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByRole('button', { name: 'New policy', exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  await page.screenshot({ path: info.outputPath('masking-workspace-mobile.png'), animations: 'disabled' });
});
