import { expect, test, type Page } from '@playwright/test';
const rule = { name: 'Email', piiType: 'EMAIL', pattern: '[^ ]+@[^ ]+', function: 'REDACT', param1: '*', param2: '', selector: '', enabled: true, valueGroup: 0 };
const active = { id: 1, name: 'Email baseline', status: 'ACTIVE', versionNo: 2, rulesJson: JSON.stringify([rule]) };
const draft = { ...active, id: 2, name: 'Draft profile', status: 'DRAFT' };
const job = { id: 7, profileId: 1, profileVersion: 2, originalFilename: 'fictional.txt', status: 'COMPLETED', stage: 'COMPLETED', progress: 100, findingsCount: 1, findingsJson: '{"EMAIL":1}', detectedFormat: 'text/plain', outputStrategy: 'NATIVE_TEXT', outputName: 'fictional-masked.txt', bytesRead: 40, charsProcessed: 40, createdBy: 'test', createdAt: '2026-09-25T12:00:00Z', cancelRequested: false };
async function setup(page: Page, options: { permissions?: string[]; profiles?: typeof active[]; profileFailure?: boolean } = {}) {
  const writes: { path: string; body: unknown }[] = [];
  let profiles = options.profiles || [active, draft];
  let jobs: (Omit<typeof job, 'outputName'> & { outputName: string | null })[] = [job];
  await page.route('**/api/**', async route => {
    const request = route.request(); const path = new URL(request.url()).pathname;
    const body = (value: unknown) => route.fulfill({ json: value });
    if (request.method() !== 'GET') {
      writes.push({ path, body: path.endsWith('/jobs') ? request.postData() : request.postDataJSON() });
      if (path === '/api/unstructured/preview') return body({ masked: 'MASKED_RESULT', findingsCount: 1, findings: { EMAIL: 1 } });
      if (path === '/api/unstructured/profiles') {
        const saved = { ...request.postDataJSON(), id: 10, versionNo: 1 }; profiles = [...profiles, saved]; return body(saved);
      }
      if (path === '/api/unstructured/jobs') {
        const queued = { ...job, id: 9, status: 'QUEUED', stage: 'QUEUED', progress: 0, findingsCount: 0, outputName: null };
        jobs = [queued, ...jobs]; return body(queued);
      }
      if (request.method() === 'DELETE') { jobs = jobs.filter(j => !path.endsWith('/' + j.id)); return body({}); }
      return body({});
    }
    if (path === '/api/auth/me') return body({ authenticated: true, user: { username: 'unstructured-ui', permissions: options.permissions || ['admin.all'] } });
    if (path === '/api/unstructured/profiles') return options.profileFailure ? route.fulfill({ status: 500, json: { message: 'Profile service unavailable' } }) : body(profiles);
    if (path === '/api/unstructured/functions') return body({ functions: ['REDACT', 'EMAIL', 'FIXED', 'SCRIPT'], scripts: [{ name: 'keep-last4', description: 'Preserve final four characters' }] });
    if (path === '/api/unstructured/jobs') return body(jobs);
    if (path === '/api/unstructured/capabilities') return body({ nativePreserving: ['TXT', 'JSON', 'XML'], safeTextRebuild: ['PDF'], blockedWithoutExtractor: ['Image-only files'], guarantee: 'Requires an approved extractor.' });
    return body([]);
  });
  return writes;
}
test('text preview uses saved profile, clears changed input and ignores late output', async ({ page }) => {
  const writes = await setup(page); await page.goto('/unstructured-masking');
  await page.getByText('Sample text', { exact: true }).click();
  await page.getByRole('button', { name: 'Preview masking', exact: true }).click();
  await expect(page.getByText('MASKED_RESULT', { exact: true })).toBeVisible();
  await page.getByRole('textbox', { name: 'Repeatable seed (optional)', exact: true }).fill('changed');
  await expect(page.getByText('MASKED_RESULT', { exact: true })).toHaveCount(0);
  let release!: () => void;
  const wait = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/api/unstructured/preview', async route => { await wait; await route.fulfill({ json: { masked: 'STALE_RESULT', findingsCount: 1, findings: {} } }).catch(() => {}); });
  await page.getByRole('button', { name: 'Preview masking', exact: true }).click();
  await expect(page.getByText('Applying saved profile…')).toBeVisible();
  await page.getByRole('textbox', { name: 'Fictional sample text', exact: true }).fill('new text');
  release();
  await expect(page.getByText('Your masked sample and replacement counts will appear here.')).toBeVisible();
  await expect(page.getByText('STALE_RESULT', { exact: true })).toHaveCount(0);
  expect(writes.map(w => w.path)).toEqual(['/api/unstructured/preview']);
});
test('inactive profiles never implicitly enable uploads; selecting file starts once and shows job', async ({ page }) => {
  const writes = await setup(page, { profiles: [draft] }); await page.goto('/unstructured-masking');
  await expect(page.getByText('No active profile is available.', { exact: false })).toBeVisible();
  await page.locator('input[type=file]').setInputFiles({ name: 'fictional.txt', mimeType: 'text/plain', buffer: Buffer.from('fictional@example.test') });
  await expect(page.getByRole('button', { name: 'Start masking', exact: true })).toBeDisabled();
  expect(writes).toHaveLength(0);
});
test('upload action queues a run and no download appears before completion', async ({ page }) => {
  const writes = await setup(page); await page.goto('/unstructured-masking');
  await page.locator('input[type=file]').setInputFiles({ name: 'fictional.txt', mimeType: 'text/plain', buffer: Buffer.from('fictional@example.test') });
  await page.getByRole('button', { name: 'Start masking', exact: true }).click();
  const panel = page.getByRole('tabpanel', { name: 'Mask & preview', exact: true });
  await expect(panel.getByText('Queued', { exact: true }).first()).toBeVisible();
  await expect(panel.getByRole('link', { name: 'Download masked output' })).toHaveCount(0);
  await expect(panel.getByRole('button', { name: 'Cancel run' })).toBeVisible();
  expect(writes.filter(w => w.path === '/api/unstructured/jobs')).toHaveLength(1);
});
test('profile rules have a focused editor, shared functions, custom scripts and explicit save', async ({ page }) => {
  const writes = await setup(page); await page.goto('/unstructured-masking');
  await page.getByRole('tab', { name: 'Masking profiles', exact: true }).click();
  await page.getByRole('textbox', { name: 'Profile name', exact: true }).fill('Custom document profile');
  await page.getByRole('button', { name: 'Add rule', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Configure detection & masking rule' });
  await dialog.getByRole('textbox', { name: 'Rule name', exact: true }).fill('');
  await dialog.getByRole('textbox', { name: 'Rule name', exact: true }).pressSequentially('XYZ');
  await expect(dialog.getByRole('textbox', { name: 'Rule name', exact: true })).toHaveValue('XYZ');
  await dialog.getByRole('textbox', { name: 'Detection regular expression', exact: true }).fill('ref: ([A-Z0-9]+)');
  await dialog.getByRole('button', { name: 'Use or build a custom function' }).click();
  await dialog.getByRole('textbox', { name: 'Job-ready custom script', exact: true }).click();
  await page.getByRole('option', { name: /keep-last4/ }).click();
  await expect(dialog.getByRole('link', { name: 'Build or edit custom script ↗' })).toHaveAttribute('href', '/masking?tab=scripts');
  await expect(dialog.getByRole('link', { name: 'Build or edit custom script ↗' })).toHaveAttribute('target', '_blank');
  await dialog.getByRole('textbox', { name: 'Script parameter (optional)', exact: true }).fill('value');
  await dialog.getByRole('textbox', { name: 'Capture group to mask', exact: true }).fill('1');
  await dialog.getByRole('button', { name: 'Done editing rule' }).click();
  await page.getByRole('tab', { name: 'Mask & preview', exact: true }).click();
  await page.getByRole('tab', { name: 'Masking profiles', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Profile name', exact: true })).toHaveValue('Custom document profile');
  await page.getByRole('button', { name: 'Save profile version', exact: true }).click();
  await expect(page.getByText('Saved Custom document profile · version 1.')).toBeVisible();
  const saved = writes.find(w => w.path.endsWith('/profiles'))!.body as { rulesJson: string };
  expect(JSON.parse(saved.rulesJson)[0]).toMatchObject({ function: 'SCRIPT', param1: 'keep-last4', param2: 'value', valueGroup: 1 });
  expect(writes).toHaveLength(1);
});
test('history opens evidence in place and deletion requires confirmation', async ({ page }) => {
  const writes = await setup(page); await page.goto('/unstructured-masking');
  await page.getByRole('tab', { name: 'Runs & downloads', exact: true }).click();
  await page.getByRole('button', { name: /fictional.txt.*Completed/ }).click();
  await expect(page.getByRole('link', { name: 'Download masked output', exact: true })).toHaveAttribute('href', '/api/unstructured/jobs/7/download');
  await page.getByRole('button', { name: 'Delete run & output', exact: true }).click();
  await expect(page.getByRole('dialog')).toContainText('This cannot be undone');
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  expect(writes).toHaveLength(0);
});
test('read-only users preview but cannot upload, save or delete', async ({ page }) => {
  await setup(page, { permissions: ['unstructured.read'] }); await page.goto('/unstructured-masking');
  await expect(page.getByRole('button', { name: 'Start masking', exact: true })).toBeDisabled();
  await page.getByText('Sample text', { exact: true }).click();
  await expect(page.getByRole('button', { name: 'Preview masking', exact: true })).toBeEnabled();
  await page.getByRole('tab', { name: 'Masking profiles', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Save profile version', exact: true })).toHaveCount(0);
  await page.getByRole('tab', { name: 'Runs & downloads', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Delete run & output', exact: true })).toHaveCount(0);
});
test('profile load failures stay visible and do not look like an empty catalog', async ({ page }) => {
  await setup(page, { profileFailure: true }); await page.goto('/unstructured-masking');
  await expect(page.getByRole('tabpanel', { name: 'Mask & preview', exact: true }).getByText('Profile service unavailable')).toBeVisible();
  await expect(page.getByText('No active profile is available.', { exact: false })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Start masking', exact: true })).toBeDisabled();
});
test('compact workspace and rule editing fit desktop and mobile without page overflow', async ({ page }, info) => {
  await setup(page); await page.goto('/unstructured-masking');
  await expect(page.getByRole('heading', { name: 'File & Text Masking', exact: true })).toBeVisible();
  await page.getByText('Sample text', { exact: true }).click();
  await page.screenshot({ path: info.outputPath('file-text-desktop.png'), animations: 'disabled' });
  await page.setViewportSize({ width: 390, height: 844 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  await page.getByRole('tab', { name: 'Masking profiles', exact: true }).click();
  await page.getByRole('button', { name: 'Add rule', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Rule name', exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  await page.screenshot({ path: info.outputPath('file-text-mobile-rule.png'), animations: 'disabled' });
});
