import { test, expect } from '@playwright/test';

const f = (name: string, n: number) => ({ name, selector: `/row/c${n}`, function: 'PRESERVE', domain: '', param1: null, param2: null });
const definition = (mode = 'SCALAR') => ({ name: 'Aligned association', dataSourceId: 1,
  tables: ['PARENT', 'CHILD'].map(name => ({ name, schema: 'BANK', physical: name, key: 'RECID', payload: 'XMLRECORD', fingerprint: 'reviewed', fields: [f('COMPANY', 1), f('NUMBER', 2)] })),
  relationships: [{ parent: 'PARENT', parentField: 'COMPANY', child: 'CHILD', childField: 'COMPANY', parentFields: ['COMPANY', 'NUMBER'], childFields: ['COMPANY', 'NUMBER'], childValueMode: mode, q1: true, q2: true, required: true }],
  root: 'CHILD', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 });

for (const version of [3, 4]) test(`aligned coordinate editor respects backend version ${version}`, async ({ page }) => {
  let posted: any;
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ samples: [], dictionary: [] });
    if (path.endsWith('/capabilities')) return reply({ version });
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Source Oracle', kind: 'ORACLE', role: 'SOURCE' }]);
    if (path.endsWith('/workspaces')) {
      if (route.request().method() === 'POST') { posted = route.request().postDataJSON().definition; return reply({ id: 'saved', definition: posted, createdAt: 'today' }); }
      return reply([{ id: 'workspace', definition: definition(version === 3 ? 'ALIGNED_MV' : 'SCALAR'), createdAt: 'today' }]);
    }
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Aligned'); await page.getByRole('option', { name: /Aligned association/ }).click();
  if (version === 3) {
    await expect(page.getByText('Aligned m/s relationships require backend version 4.', { exact: false })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Extract & mask saved workspace' })).toBeDisabled();
    await expect(page.getByRole('button', { name: 'Start durable extraction' })).toBeDisabled();
  } else {
    await page.getByRole('textbox', { name: 'Child reference values' }).click();
    await page.getByRole('option', { name: 'Match explicit multivalue / subvalue coordinates' }).click();
    await expect(page.getByText('Use only a reviewed association:', { exact: false })).toBeVisible();
    await page.getByLabel('I reviewed field meanings, masking rules and relationships for this database').check();
    await page.getByRole('button', { name: 'Save reviewed workspace' }).click();
    await expect.poll(() => posted?.relationships[0].childValueMode).toBe('ALIGNED_MV');
    expect(posted.relationships[0].childFields).toEqual(['COMPANY', 'NUMBER']);
  }
});

test('recover frozen output is distinct from fresh-source retry and never loads a target', async ({ page }) => {
  const posts: string[] = [];
  const failed = { id: 'failed', status: 'FAILED', failureCode: 'STAGING_INTERRUPTED', deliveryState: 'NONE', recordCount: 3, stagedRecords: 0, chunkCount: 0, attempt: 1, createdAt: 'today', message: 'Frozen checkpoint retained' };
  const recovered = { ...failed, id: 'recovered', status: 'READY', failureCode: null, attempt: 2, stagedRecords: 3, chunkCount: 1, message: 'Same frozen records recovered' };
  let runs: unknown[] = [failed];
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (route.request().method() === 'POST') posts.push(path);
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ samples: [], dictionary: [] });
    if (path.endsWith('/capabilities')) return reply({ version: 4 });
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Oracle', kind: 'ORACLE', role: 'SOURCE' }]);
    if (path.endsWith('/workspaces')) return reply([{ id: 'workspace', definition: definition(), createdAt: 'today' }]);
    if (path.endsWith('/executions')) return reply(runs);
    if (path.endsWith('/recover-staging')) { runs = [recovered, failed]; return reply(recovered); }
    if (path.endsWith('/records')) return reply({ total: 3, records: [] });
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Aligned'); await page.getByRole('option', { name: /Aligned association/ }).click();
  await page.getByRole('textbox', { name: 'Saved extraction' }).click(); await page.getByRole('option', { name: /FAILED/ }).click();
  await expect(page.getByRole('button', { name: 'Retry with new source snapshot' })).toBeVisible();
  await page.getByRole('button', { name: 'Recover frozen output', exact: false }).click();
  await expect(page.getByText('Same frozen records recovered', { exact: true })).toBeVisible();
  expect(posts).toEqual(['/api/discovery/temenos/executions/failed/recover-staging']);
});
