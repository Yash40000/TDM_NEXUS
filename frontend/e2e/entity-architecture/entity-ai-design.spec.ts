import { expect, test, type Page } from '@playwright/test';

const stamp = '2026-09-14T00:00:00Z';
const draft = { entityId: 9, name: 'Customer AI design example', domain: '', description: '', status: 'DRAFT', currentVersionNo: 2, publishedVersionNo: 1, root: { sliceId: 'app', table: 'customers', column: 'id' }, applications: [{ id: 'app', label: 'Banking', dataSourceId: 10, dataSourceName: 'Demo', schema: 'public', tables: ['customers'] }], relationships: [], fieldRules: [], tablePlans: [], layout: { nodes: {}, groups: {} }, expandedTableIds: [], planMode: 'PASSTHROUGH', updatedAt: stamp };
async function setup(page: Page, stale = false, connection = 'Groq · session key') {
  let analyzed = false;
  const requests: Record<string, unknown>[] = [];
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (data: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(data) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } });
    if (path === '/api/entity-architectures/9/ai-design/models') return reply([
      { id: 'SESSION:groq', label: 'Groq · session key', connectionMode: 'SESSION', providerId: 'groq', models: ['openai/gpt-oss-20b'], hosted: true, available: true, reason: 'Suggested models or exact compatible model ID' },
      { id: 'SESSION:openai', label: 'OpenAI · session key', connectionMode: 'SESSION', providerId: 'openai', models: ['gpt-4.1-mini'], hosted: true, available: true, reason: 'Suggested models or exact compatible model ID' },
      { id: 'CONFIGURED:private', label: 'Private AI · configured', connectionMode: 'CONFIGURED', providerId: 'private', models: ['local-model'], hosted: false, available: true, reason: 'Configured local model' },
    ]);
    if (path === '/api/entity-architectures/9/ai-design/preview') {
      const body = route.request().postDataJSON(); requests.push(body); analyzed = true;
      return reply({ mode: body.mode, version: 2, updatedAt: stamp, evidence: [{ id: 'c1', table: 'customers', column: 'email', dataType: 'VARCHAR', sampled: 100, nulls: 2, distinct: 98, emailSignals: 98, key: false, structured: false }], warnings: ['Raw samples never went to the model.'], changes: [{ id: 'c1', sliceId: 'app', table: 'customers', column: 'email', status: 'READY', message: 'Catalog/type checks passed.', rule: { id: 'ai-1', sliceId: 'app', table: 'customers', column: 'email', executionAction: 'MASK', maskFunction: 'EMAIL', piiType: 'EMAIL', piiStatus: 'SUGGESTED', recommendationSource: 'AI' } }, { id: 'c0', sliceId: 'app', table: 'customers', column: 'id', status: 'REVIEW', message: 'Linked key needs coordinated design.' }] });
    }
    if (path === '/api/entity-architectures/9') return reply({ ...draft, ...(stale && analyzed ? { updatedAt: '2026-09-14T00:01:00Z' } : {}) });
    if (path === '/api/entity-architectures') return reply([draft]);
    return reply([]);
  });
  await page.goto('/entity-architecture?entityId=9');
  await page.getByRole('button', { name: 'AI design', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'AI architecture design', exact: true });
  await dialog.getByLabel('AI connection', { exact: true }).fill(connection.split(' · ')[0]);
  await page.getByRole('option', { name: connection, exact: true }).click();
  if (connection === 'Private AI · configured') {
    await dialog.getByLabel('AI model', { exact: true }).click();
    await page.getByRole('option', { name: 'local-model', exact: true }).click();
    await expect(dialog.getByLabel('Session API key', { exact: true })).toHaveCount(0);
    await expect(dialog.getByRole('checkbox', { name: /I allow the requirement/ })).toHaveCount(0);
  } else {
  await dialog.getByLabel('AI model', { exact: true }).fill('custom-model-v2');
  await dialog.getByLabel('Session API key', { exact: true }).fill('test-not-a-real-key');
  await expect(dialog.getByRole('button', { name: 'Analyze & preview' })).toBeDisabled();
  await dialog.getByRole('checkbox', { name: /I allow the requirement/ }).check();
  }
  await dialog.getByRole('button', { name: 'Analyze & preview' }).click();
  await expect(dialog.getByRole('button', { name: 'Apply 1 selected to draft' })).toBeVisible();
  return { dialog, requests };
}
test('AI design previews one mode and applies only accepted validated rules to the local draft', async ({ page }, info) => {
  await page.setViewportSize({ width: 1440, height: 960 });
  const errors: string[] = []; page.on('pageerror', e => errors.push(e.message));
  const { dialog, requests } = await setup(page);
  expect(requests[0].mode).toBe('MASK');
  expect(requests[0]).toMatchObject({ connectionMode: 'SESSION', providerId: 'groq', modelId: 'custom-model-v2' });
  await expect(dialog.getByText('Hybrid', { exact: true })).toHaveCount(0);
  await expect(dialog.getByRole('checkbox', { name: 'Apply customers.id' })).toBeDisabled();
  expect(await page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]'))).toEqual([]);
  await page.screenshot({ path: info.outputPath('entity-ai-design-preview.png') });
  await dialog.getByRole('button', { name: 'Apply 1 selected to draft' }).click();
  await expect(dialog).not.toBeVisible();
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]'))).toEqual([expect.objectContaining({ column: 'email', maskFunction: 'EMAIL', piiStatus: 'APPROVED', recommendationSource: 'AI' })]);
  await expect(page.getByText('Unsaved changes', { exact: true })).toBeVisible();
  expect(await page.evaluate(() => JSON.stringify(localStorage))).not.toContain('test-not-a-real-key');
  expect(errors).toEqual([]);
});
test('AI preview cannot overwrite a draft changed after analysis', async ({ page }) => {
  const { dialog } = await setup(page, true);
  await dialog.getByRole('button', { name: 'Apply 1 selected to draft' }).click();
  await expect(dialog.getByText(/architecture changed after analysis/)).toBeVisible();
  expect(await page.evaluate(() => JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]'))).toEqual([]);
});

test('OpenAI selection sends its exact model instead of a fixed Groq model', async ({ page }) => {
  const { requests } = await setup(page, false, 'OpenAI · session key');
  expect(requests[0]).toMatchObject({ connectionMode: 'SESSION', providerId: 'openai', modelId: 'custom-model-v2' });
});

test('configured local model does not request or submit a session key', async ({ page }) => {
  const { requests } = await setup(page, false, 'Private AI · configured');
  expect(requests[0]).toMatchObject({ connectionMode: 'CONFIGURED', providerId: 'private', modelId: 'local-model', consent: false });
  expect(requests[0]).not.toHaveProperty('apiKey');
});
