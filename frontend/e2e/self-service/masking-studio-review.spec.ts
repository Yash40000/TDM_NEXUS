import { expect, test, type Page, type Route } from '@playwright/test';

async function setup(page: Page, preview?: (route: Route) => Promise<void>, manage = true, functions = ['EMAIL', 'FIXED', 'NULLIFY']) {
  const writes: Array<{ path: string; body: Record<string, unknown> }> = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (route.request().method() !== 'GET') {
      const body = route.request().postDataJSON() as Record<string, unknown>;
      writes.push({ path, body });
      if (path === '/api/policies/preview') {
        if (preview) return preview(route);
        return reply({ original: body.value, masked: body.function === 'NULLIFY' ? null : body.function === 'FIXED' ? body.param1 ?? '' : `masked-${String(body.value)}` });
      }
      return reply({ id: 2 });
    }
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { username: 'studio-test', permissions: manage ? ['admin.all'] : ['policy.read'] } });
    if (path === '/api/policies/functions') return reply(functions);
    if (path === '/api/policies') return reply([{ id: 1, name: 'Sample privacy policy', schemaName: 'public', status: 'DRAFT' }]);
    return reply([]);
  });
  await page.goto('/masking-studio');
  await expect(page.getByRole('heading', { name: 'Function library', exact: true })).toBeVisible();
  return writes;
}

test('expanded Indian and company catalogues are selectable and sent explicitly to preview', async ({ page }) => {
  const writes = await setup(page, undefined, true, ['FIRST_NAME', 'MIDDLE_NAME', 'LAST_NAME', 'FULL_NAME', 'COMPANY']);
  await page.getByRole('button', { name: 'Configure FIRST_NAME', exact: true }).click();
  await page.getByRole('textbox', { name: 'Name locale / output case', exact: true }).click();
  await page.getByRole('option', { name: 'Indian Latin names · expanded version 2', exact: true }).click();
  await page.getByRole('textbox', { name: 'Sample 1', exact: true }).fill('Arjun');
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect.poll(() => writes.some(w => w.path === '/api/policies/preview' && w.body.param2 === 'LOCALE_IN_V2')).toBe(true);
  await expect(page.getByText(/Characters: 5 →/)).toBeVisible();
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: 'Configure COMPANY', exact: true }).click();
  await page.getByRole('textbox', { name: 'Company catalogue', exact: true }).click();
  await page.getByRole('option', { name: 'Expanded fictional companies · version 2', exact: true }).click();
  await page.getByRole('textbox', { name: 'Sample 1', exact: true }).fill('Example');
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect.poll(() => writes.some(w => w.path === '/api/policies/preview' && w.body.param1 === 'CATALOG_V2')).toBe(true);
  await page.getByRole('switch', { name: 'Normalize common company suffixes', exact: true }).check();
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect.poll(() => writes.some(w => w.path === '/api/policies/preview' && w.body.param1 === 'CATALOG_V2;NORMALIZE=LEGAL_V1')).toBe(true);
});

test('preview invalidates after every edit and late responses cannot replace a new configuration', async ({ page }) => {
  let release!: () => void;
  const wait = new Promise<void>(resolve => { release = resolve; });
  let started = false;
  let count = 0;
  await setup(page, async route => {
    count++;
    if (count === 1) { started = true; await wait; await route.fulfill({ json: { original: 'old', masked: 'STALE_OUTPUT' } }).catch(() => {}); }
    else await route.fulfill({ json: { original: 'new', masked: 'FRESH_OUTPUT' } });
  });
  await page.getByRole('button', { name: 'Configure EMAIL', exact: true }).click();
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect.poll(() => started).toBe(true);
  await page.getByRole('textbox', { name: 'Sample 1', exact: true }).fill('new@example.test');
  release();
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByText('"FRESH_OUTPUT"', { exact: true })).toBeVisible();
  await expect(page.getByText('"STALE_OUTPUT"', { exact: true })).toHaveCount(0);
  await page.getByRole('textbox', { name: 'Preview seed (optional)', exact: true }).fill('different');
  await expect(page.getByText('"FRESH_OUTPUT"', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Use in policy', exact: true })).toBeDisabled();
});

test('null, empty string and literal null text are distinct and null input is posted as null', async ({ page }) => {
  const writes = await setup(page);
  await page.getByRole('button', { name: 'Configure FIXED', exact: true }).click();
  await page.getByRole('textbox', { name: 'Fixed value', exact: true }).fill('(null)');
  await page.getByRole('textbox', { name: 'Sample 1', exact: true }).fill('');
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByText('(empty string)', { exact: true })).toBeVisible();
  await expect(page.getByText('"(null)"', { exact: true })).toBeVisible();
  await page.getByRole('textbox', { name: 'Fixed value', exact: true }).fill('');
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByText('(empty string)', { exact: true })).toHaveCount(2);
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: 'Configure NULLIFY', exact: true }).click();
  await expect(page.getByLabel('Param 1', { exact: true })).toHaveCount(0);
  await page.getByRole('checkbox', { name: 'Sample 1 is null', exact: true }).check();
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByText('(null)', { exact: true })).toHaveCount(2);
  expect(writes.at(-1)?.body.value).toBeNull();
});

test('batch preview reports partial errors and preserves settings for correction', async ({ page }, info) => {
  const writes = await setup(page, async route => {
    const body = route.request().postDataJSON();
    if (body.value === 'bad') await route.fulfill({ status: 400, json: { message: 'Demo input is incompatible' } });
    else await route.fulfill({ json: { original: body.value, masked: 'example-output' } });
  });
  await page.getByRole('button', { name: 'Configure EMAIL', exact: true }).click();
  await page.getByRole('button', { name: 'Add sample', exact: true }).click();
  await page.getByRole('textbox', { name: 'Sample 2', exact: true }).fill('bad');
  await page.getByRole('button', { name: 'Preview 2 samples', exact: true }).click();
  await expect(page.getByText('Demo input is incompatible', { exact: true })).toBeVisible();
  await expect(page.getByText('1 of 2 samples failed.', { exact: false })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Use in policy', exact: true })).toBeDisabled();
  expect(writes).toHaveLength(2);
  await page.screenshot({ path: info.outputPath('masking-preview-errors.png'), animations: 'disabled' });
  await page.getByRole('textbox', { name: 'Sample 2', exact: true }).fill('fixed@example.test');
  await expect(page.getByText('Demo input is incompatible', { exact: true })).toHaveCount(0);
});

test('tested configuration reaches an unsaved policy rule without sample or seed persistence', async ({ page }) => {
  const writes = await setup(page);
  await page.getByRole('button', { name: 'Configure FIXED', exact: true }).click();
  await page.getByRole('textbox', { name: 'Fixed value', exact: true }).fill('fictional replacement');
  await page.getByRole('textbox', { name: 'Sample 1', exact: true }).fill('DO_NOT_PERSIST_SAMPLE');
  await page.getByRole('textbox', { name: 'Preview seed (optional)', exact: true }).fill('DO_NOT_PERSIST_SEED');
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Use in policy', exact: true })).toBeEnabled();
  await page.getByRole('button', { name: 'Use in policy', exact: true }).click();
  await expect(page).toHaveURL(/\/masking$/);
  await expect(page.getByText('Tested configuration ready: FIXED', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Open', exact: true }).click();
  await page.getByRole('button', { name: 'Use tested configuration', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Fixed value', exact: true })).toHaveValue('fictional replacement');
  expect(writes.every(write => write.path === '/api/policies/preview')).toBe(true);
  const stored = await page.evaluate(() => JSON.stringify({ ...localStorage, ...sessionStorage }));
  expect(stored).not.toContain('DO_NOT_PERSIST');
  expect(stored).not.toContain('fictional replacement');
});

test('favorites survive reload, read-only reviewers cannot hand off policy writes', async ({ page }) => {
  await setup(page, undefined, false);
  await page.getByRole('button', { name: 'Pin EMAIL', exact: true }).click();
  await page.reload();
  await expect(page.getByRole('button', { name: 'Unpin EMAIL', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Configure EMAIL', exact: true }).click();
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByText('Sample 1 result', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Use in policy', exact: true })).toHaveCount(0);
});

test('mobile catalog and preview stay within viewport', async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await setup(page);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  await page.getByRole('button', { name: 'Configure EMAIL', exact: true }).click();
  await page.getByRole('button', { name: 'Preview 1 sample', exact: true }).click();
  await expect(page.getByText('Sample 1 result', { exact: true })).toBeVisible();
  const dialog = page.getByRole('dialog');
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
  await page.screenshot({ path: info.outputPath('masking-studio-mobile.png'), animations: 'disabled' });
});
