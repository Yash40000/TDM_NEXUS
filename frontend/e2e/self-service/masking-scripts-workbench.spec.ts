import { expect, test, type Page, type Route } from '@playwright/test';
const saved = { id: 1, name: 'example', description: 'Saved example', visibility: 'GLOBAL', luaSource: 'return "saved"', updatedAt: '2026-01-01T00:00:00Z' };
async function setup(page: Page, preview?: (route: Route) => Promise<void>, manage = true) {
  const posts: Array<{ path: string; body: Record<string, unknown> }> = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    if (route.request().method() !== 'GET') {
      const body = route.request().postDataJSON(); posts.push({ path, body });
      if (path.endsWith('/draft-preview') || path.endsWith('/saved/preview')) {
        if (preview) return preview(route);
        return route.fulfill({ json: { original: body.value ?? null, masked: 'CURRENT_OUTPUT' } });
      }
      if (path.endsWith('/reviewed-save')) return route.fulfill({ json: { ...saved, ...body.script } });
      return route.fulfill({ json: { valid: true } });
    }
    if (path === '/api/auth/me') return route.fulfill({ json: { authenticated: true, user: { username: 'scripts-test', permissions: manage ? ['admin.all'] : ['policy.read'] } } });
    if (path === '/api/policies/scripts') return route.fulfill({ json: [saved] });
    if (path === '/api/policies/script-references') return route.fulfill({ json: [{ policyId: 1, policyName: 'Customer protection', table: 'customers', column: 'name' }] });
    return route.fulfill({ json: [] });
  });
  await page.goto('/masking-scripts');
  await expect(page.getByRole('heading', { name: 'Custom scripts', exact: true })).toBeVisible();
  return posts;
}
test('tests unsaved Lua with row context and never saves on validate or preview', async ({ page }, info) => {
  const posts = await setup(page);
  await page.getByRole('button', { name: /example Saved example/ }).click();
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return row["type_ind"] .. param');
  await page.getByRole('button', { name: 'Add column', exact: true }).click();
  await page.getByRole('textbox', { name: 'Column name', exact: true }).fill('type_ind');
  await page.getByRole('textbox', { name: 'Column value', exact: true }).fill('P');
  await page.getByRole('textbox', { name: 'Script parameter (param)', exact: true }).fill('fictional');
  await page.getByRole('button', { name: 'Validate', exact: true }).click();
  await expect(page.getByText('Syntax valid.', { exact: false })).toBeVisible();
  await page.getByRole('button', { name: 'Test input sample', exact: true }).click();
  await expect(page.getByText('"CURRENT_OUTPUT"', { exact: true })).toBeVisible();
  expect(posts.at(-1)?.body.luaSource).toBe('return row["type_ind"] .. param');
  expect(posts.at(-1)?.body.row).toEqual({ type_ind: 'P' });
  expect(posts.every(post => !post.path.endsWith('/reviewed-save'))).toBe(true);
  await page.screenshot({ path: info.outputPath('scripts-workbench.png'), fullPage: true });
  await page.getByRole('textbox', { name: 'Fictional test value', exact: true }).fill('changed');
  await expect(page.getByText('"CURRENT_OUTPUT"', { exact: true })).toHaveCount(0);
});
test('late test result cannot replace edited source and failures persist', async ({ page }) => {
  let release!: () => void; const wait = new Promise<void>(resolve => { release = resolve; }); let started = false;
  await setup(page, async route => { started = true; await wait; await route.fulfill({ json: { original: 'old', masked: 'STALE' } }).catch(() => {}); });
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return value');
  await page.getByRole('button', { name: 'Test draft', exact: true }).click();
  await expect.poll(() => started).toBe(true);
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return nil'); release();
  await expect(page.getByText('"STALE"', { exact: true })).toHaveCount(0);
  await page.route('**/api/policies/scripts/draft-preview', route => route.fulfill({ status: 400, json: { message: 'Lua draft error: draft:2: invalid call' } }));
  await page.getByRole('button', { name: 'Test draft', exact: true }).click();
  await expect(page.getByText('Lua draft error: draft:2: invalid call', { exact: true })).toBeVisible();
});
test('update requires confirmation and a saved timestamp; copies are create-only', async ({ page }) => {
  const posts = await setup(page);
  await page.getByRole('button', { name: /example Saved example/ }).click();
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return "new"');
  await page.getByRole('button', { name: 'Update saved', exact: true }).click();
  expect(posts).toHaveLength(0);
  await page.getByRole('button', { name: 'Update script', exact: true }).click();
  await expect(page.getByText('Saved example. No masking job was launched.', { exact: true })).toBeVisible();
  expect(posts.at(-1)?.body.expectedUpdatedAt).toBe(saved.updatedAt);
  expect(posts.at(-1)?.body.createOnly).toBe(false);
  await page.getByRole('button', { name: 'Save as copy', exact: true }).click();
  await page.getByRole('textbox', { name: 'New script name', exact: true }).fill('example-copy');
  await page.getByRole('button', { name: 'Create copy', exact: true }).click();
  await expect(page.getByText('Saved example-copy. No masking job was launched.', { exact: true })).toBeVisible();
  expect(posts.at(-1)?.body.createOnly).toBe(true);
});
test('read-only users can test saved source but cannot author drafts', async ({ page }) => {
  const posts = await setup(page, undefined, false);
  await page.getByRole('button', { name: /example Saved example/ }).click();
  await expect(page.getByRole('textbox', { name: 'Lua source', exact: true })).toHaveAttribute('readonly', '');
  await expect(page.getByRole('button', { name: 'Test draft', exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Save as copy', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Test saved', exact: true }).click();
  await expect(page.getByText('"CURRENT_OUTPUT"', { exact: true })).toBeVisible();
  expect(posts.at(-1)?.path).toBe('/api/policies/scripts/saved/preview');
});
test('new and templates respect unsaved work; mobile has no horizontal overflow', async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 }); await setup(page);
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return "keep"');
  await page.getByRole('button', { name: 'New', exact: true }).click();
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Lua source', exact: true })).toHaveValue('return "keep"');
  await page.getByRole('textbox', { name: 'Fictional test value', exact: true }).scrollIntoViewIfNeeded();
  await expect(page.getByRole('button', { name: 'Quick test script', exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Quick save script', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Test input sample', exact: true }).click();
  await expect(page.getByText('"CURRENT_OUTPUT"', { exact: true })).toBeVisible();
  const widths = await page.evaluate(() => [document.documentElement.scrollWidth, innerWidth]);
  expect(widths[0]).toBeLessThanOrEqual(widths[1] + 1);
  await page.screenshot({ path: info.outputPath('scripts-mobile.png'), fullPage: true });
});

test('syntax view is editable and executes the same changed source', async ({ page }, info) => {
  const posts = await setup(page);
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return "before"');
  await page.getByText('Syntax view', { exact: true }).click();
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('-- fictional sample\nreturn "highlighted edit"');
  await page.getByRole('button', { name: 'Test draft', exact: true }).click();
  await expect(page.getByText('"CURRENT_OUTPUT"', { exact: true })).toBeVisible();
  expect(posts.at(-1)?.body.luaSource).toBe('-- fictional sample\nreturn "highlighted edit"');
  await page.screenshot({ path: info.outputPath('editable-syntax.png'), fullPage: true });
  await page.getByText('Plain text', { exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Lua source', exact: true })).toHaveValue('-- fictional sample\nreturn "highlighted edit"');
});

test('expanded editor shares draft changes without automatically saving', async ({ page }, info) => {
  const posts = await setup(page);
  await page.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return "small"');
  await page.getByRole('button', { name: 'Expand editor', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Expanded Lua editor', exact: true });
  await expect(dialog).toBeVisible();
  await dialog.getByRole('textbox', { name: 'Lua source', exact: true }).fill('return "expanded edit"');
  expect(posts).toHaveLength(0);
  await expect(dialog.getByRole('button', { name: /Test draft|Test saved/ })).toHaveCount(0);
  await dialog.getByRole('button', { name: 'Save as copy', exact: true }).click();
  const copy = page.getByRole('dialog', { name: 'Save a separate copy', exact: true });
  await copy.getByRole('textbox', { name: 'New script name', exact: true }).fill('expanded-demo');
  await copy.getByRole('button', { name: 'Create copy', exact: true }).click();
  await expect(dialog.getByText('Saved expanded-demo. No masking job was launched.', { exact: true })).toBeVisible();
  await page.screenshot({ path: info.outputPath('expanded-editor.png'), animations: 'disabled' });
  await dialog.getByRole('button', { name: 'Return to workbench', exact: true }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByRole('textbox', { name: 'Lua source', exact: true })).toHaveValue('return "expanded edit"');
  await page.getByRole('button', { name: 'Test draft', exact: true }).click();
  await expect.poll(() => posts.at(-1)?.body.luaSource).toBe('return "expanded edit"');
});
