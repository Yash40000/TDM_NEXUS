import { expect, test, type Page } from '@playwright/test';

async function install(page: Page, permissions = ['admin.all']) {
  const posts: { path: string; body: unknown }[] = [];
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', displayName: 'Tester', permissions } });
    if (route.request().method() === 'POST') posts.push({ path, body: route.request().postDataJSON() });
    if (path.endsWith('/view-example')) return reply({ owner: 'DEMO_BANK', table: 'F_CUSTOMER', keyColumn: 'RECID', payloadColumn: 'XMLRECORD', definition: "SELECT extractValue(a.XMLRECORD, '/row/c1[1]') NAME FROM DEMO_BANK.F_CUSTOMER a" });
    if (path.endsWith('/view-analysis')) return reply({ fingerprint: 'b'.repeat(64), status: 'REVIEW_REQUIRED', executable: false, fields: [{ column: 'NAME', sourceColumn: 'XMLRECORD', selector: '/row/c1[1]', kind: 'CANDIDATE', reason: 'Verify dictionary' }, { column: 'LOCAL_EXTENSION', sourceColumn: null, selector: null, kind: 'UNRESOLVED', reason: 'Custom function' }], issues: ['No write-back enabled'] });
    if (path.endsWith('/oracle-views')) return reply({ views: [], limitations: ['No visible direct views; this does not prove the table has no views'] });
    if (path.endsWith('/demo')) return reply({ name: 'Customer & Account positional XML demo', version: 'fictional-v1', dictionaryNotice: 'Fictional dictionary only', dictionary: [{ application: 'CUSTOMER', logicalField: 'CUSTOMER.NAME', selector: '/row/c1', action: 'FULL_NAME', domain: 'party.name' }], samples: [{ application: 'CUSTOMER', recid: '000101', xml: '<row id="000101"><c1>Jordan Mercer</c1></row>' }] });
    if (path.endsWith('/pilot')) return reply({ status: 'SYNTHETIC_PILOT_PASSED', customers: 2, accounts: 3, checks: { relationships: 'PASSED' }, limitations: ['Fictional fixture only'], records: [{ application: 'CUSTOMER', recid: '000101', before: '<row>Original</row>', after: '<row>Masked</row>', evidence: [{ field: 'NAME', matched: 1, changed: 1 }] }] });
    if (path === '/api/datasources') return reply([{ id: 4, name: 'Oracle fixture', kind: 'ORACLE', role: 'SOURCE' }, { id: 5, name: 'Not Oracle', kind: 'POSTGRES', role: 'BOTH' }]);
    if (path.endsWith('/oracle-profile')) return reply({ fingerprint: 'a'.repeat(64), physicalReady: true, applicationCertified: false, storage: 'ORACLE_XMLTYPE', databaseVersion: '19 fixture', columns: [{ name: 'RECID', type: 'VARCHAR2', nullable: false, virtual: false, hidden: false }], blockers: ['Dictionary review required'] });
    return reply([]);
  });
  await page.goto('/temenos-masking');
  return posts;
}

test('synthetic pilot is gated, displays evidence and downloads without database writes', async ({ page }) => {
  const posts = await install(page);
  await page.getByText('Review positional XML and separate dictionary', { exact: true }).click();
  await expect(page.getByRole('cell', { name: 'CUSTOMER.NAME', exact: true })).toBeVisible();
  await expect(page.getByText('<row id="000101">', { exact: false })).toBeVisible();
  const sampleDownload = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download sample pack' }).click();
  expect((await sampleDownload).suggestedFilename()).toBe('forge-temenos-demo-inputs.json');
  expect(posts).toHaveLength(0);
  await expect(page.getByRole('button', { name: 'Run synthetic pilot' })).toBeDisabled();
  await page.getByLabel('I understand this runs fictional fixtures, not my Temenos database.').check();
  await page.getByRole('button', { name: 'Run synthetic pilot' }).click();
  await expect(page.getByText('Synthetic pilot passed', { exact: true })).toBeVisible();
  await page.getByText('CUSTOMER · 000101 · 1 reviewed rules').click();
  await expect(page.getByText('<row>Masked</row>', { exact: true })).toBeVisible();
  const downloaded = page.waitForEvent('download'); await page.getByRole('button', { name: 'Download pilot evidence' }).click();
  expect((await downloaded).suggestedFilename()).toBe('forge-temenos-synthetic-pilot.json');
  expect(posts.map(p => p.path)).toEqual(['/api/discovery/temenos/pilot']);
  await page.screenshot({ path: 'test-results/temenos-pilot.png', fullPage: true });
});

test('sample fetch failures offer retry without running masking', async ({ page }) => {
  await install(page);
  await page.route('**/api/discovery/temenos/demo', route => route.fulfill({ status: 503, body: 'Unavailable' }));
  await page.reload();
  await expect(page.getByText('Sample could not load')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Retry sample' })).toBeVisible();
});

test('Oracle inspection is explicit and profile becomes stale on edits', async ({ page }) => {
  const posts = await install(page);
  await page.getByRole('tab', { name: 'Oracle profile' }).click();
  await page.getByRole('textbox', { name: 'Oracle source', exact: true }).fill('Oracle fixture');
  await page.getByRole('option', { name: 'Oracle fixture' }).click();
  await page.getByLabel('Oracle schema / owner', { exact: true }).fill('BANK'); await page.getByLabel('Physical table', { exact: true }).fill('F_CUSTOMER');
  expect(posts).toHaveLength(0);
  await page.getByRole('button', { name: 'Inspect metadata only' }).click();
  await expect(page.getByText('Dictionary review required')).toBeVisible();
  await expect(page.getByText('Application validation pending', { exact: true })).toBeVisible();
  expect(posts).toHaveLength(1);
  await page.getByLabel('Physical table', { exact: true }).fill('F_ACCOUNT');
  await expect(page.getByText('Dictionary review required')).toHaveCount(0);
});

test('read-only users cannot run or inspect', async ({ page }) => {
  const posts = await install(page, ['discovery.read']);
  await page.getByLabel('I understand this runs fictional fixtures, not my Temenos database.').check();
  await expect(page.getByRole('button', { name: 'Run synthetic pilot' })).toBeDisabled();
  await page.getByRole('tab', { name: 'Oracle profile' }).click();
  await expect(page.getByRole('button', { name: 'Inspect metadata only' })).toBeDisabled();
  expect(posts).toHaveLength(0);
});

test('view mapping lab needs no database and invalidates proposals on edit', async ({ page }) => {
  const posts = await install(page);
  await page.getByRole('tab', { name: 'View mapping lab' }).click();
  await page.getByRole('button', { name: 'Load fictional view example' }).click();
  await expect(page.getByLabel('Source owner', { exact: true })).toHaveValue('DEMO_BANK');
  expect(posts).toHaveLength(0);
  await page.getByRole('button', { name: 'Analyze mapping proposals' }).click();
  await expect(page.getByText('REVIEW REQUIRED', { exact: true })).toBeVisible();
  await expect(page.getByText('UNRESOLVED', { exact: true })).toBeVisible();
  await expect(page.getByText('Not executable · not approved')).toBeVisible();
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download mapping proposal' }).click();
  expect((await download).suggestedFilename()).toBe('forge-temenos-view-proposal.json');
  expect(posts.map(p => p.path)).toEqual(['/api/discovery/temenos/view-analysis']);
  await page.getByLabel('Source table', { exact: true }).fill('CHANGED');
  await expect(page.getByRole('button', { name: 'Download mapping proposal' })).toHaveCount(0);
});
