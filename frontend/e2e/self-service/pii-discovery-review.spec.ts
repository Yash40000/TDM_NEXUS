import { readFile } from 'node:fs/promises';
import { expect, test, type Page } from '@playwright/test';

async function setup(page: Page, manage = true, failFindings = false) {
  const writes: { path: string; body: Record<string, unknown> }[] = [];
  const requests: string[] = [];
  const reveals: string[] = [];
  const findings = [
    { id: 1, dataSourceId: 1, schemaName: 'public', tableName: 'customers', columnName: 'email', dataType: 'VARCHAR(100)', piiType: 'EMAIL', confidence: 0.98, suggestedFunction: 'EMAIL', status: 'SUGGESTED', sampleAvailable: true },
    { id: 2, dataSourceId: 1, schemaName: 'public', tableName: 'accounts', columnName: 'owner_name', dataType: 'VARCHAR(80)', piiType: 'FULL_NAME', confidence: 0.9, suggestedFunction: 'FULL_NAME', status: 'SUGGESTED', sampleAvailable: true },
    { id: 3, dataSourceId: 1, schemaName: 'public', tableName: 'customers', columnName: 'payload', dataType: 'XML', piiType: 'EMAIL', confidence: 0.95, status: 'SUGGESTED', contentFormat: 'XML', pathReviewRequired: true, structuredReview: JSON.stringify([{ selector: '/row/c1', piiType: 'EMAIL', status: 'SUGGESTED', suggestedFunction: 'EMAIL' }]) },
  ];
  await page.route('**/api/**', async route => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    requests.push(path);
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (request.method() === 'POST' && path.endsWith('/sample')) {
      reveals.push(path);
      return reply({ sampleValue: path === '/api/discovery/classifications/1/sample' ? 'p***st' : 'F***on' });
    }
    if (request.method() !== 'GET') {
      const body = request.postDataJSON() as Record<string, unknown>;
      writes.push({ path, body });
      if (path.endsWith('/bulk')) {
        for (const row of findings) if ((body.ids as number[]).includes(row.id)) row.status = body.status as string;
        return reply({ count: (body.ids as number[]).length });
      }
      return reply({});
    }
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'pii-reviewer', permissions: manage ? ['admin.all'] : ['discovery.read', 'datasource.read', 'masking.read'] } });
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Demo PostgreSQL', kind: 'POSTGRES', role: 'SOURCE' }]);
    if (path.endsWith('/schemas')) return reply([{ schema: 'public' }, { schema: 'other' }]);
    if (path.endsWith('/tables')) return reply([{ table: 'customers' }, { table: 'accounts' }]);
    if (path === '/api/discovery/pii-types') return reply(['EMAIL', 'FULL_NAME']);
    if (path === '/api/policies/functions') return reply(['EMAIL', 'FULL_NAME']);
    if (path === '/api/discovery/scan-jobs') return reply([{ jobId: 'scan-1', dataSourceId: 1, status: 'COMPLETED', totalTables: 2, completedTables: 2, findings: 3, percent: 100, tables: [] }]);
    if (path === '/api/discovery/results/1') {
      if (failFindings) return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: 'Demo findings unavailable' }) });
      return reply(findings);
    }
    if (path === '/api/discovery/graph/1') return reply({ nodes: [], edges: [] });
    if (path === '/api/discovery/table-columns/1') return reply([
      ...findings.filter(row => row.tableName === 'customers').map(row => ({ ...row, classificationId: row.id })),
      { tableName: 'customers', columnName: 'city', dataType: 'VARCHAR(60)' },
    ]);
    return reply([]);
  });
  await page.goto('/pii-discovery');
  await page.getByRole('button', { name: 'Choose scope', exact: true }).click();
  await page.getByRole('textbox', { name: 'Data source', exact: true }).fill('Demo PostgreSQL');
  await page.getByRole('textbox', { name: 'Schema', exact: true }).fill('public');
  await page.getByRole('textbox', { name: 'Schema', exact: true }).blur();
  await expect(page.getByText('All 2 tables in this schema')).toBeVisible();
  await page.getByRole('button', { name: 'Review existing findings' }).click();
  return { writes, requests, reveals };
}

test('table filter, selection, confirmation and CSV share exactly the same scope', async ({ page }, info) => {
  const { writes } = await setup(page);
  await expect(page.locator('.pii-review-list-row')).toHaveCount(3);
  await page.getByRole('textbox', { name: 'Filter findings by table', exact: true }).click();
  await page.getByRole('option', { name: 'customers', exact: true }).click();
  await expect(page.locator('.pii-review-list-row')).toHaveCount(2);
  await page.getByRole('checkbox', { name: 'Select all 1 matching non-structured findings' }).check();
  await page.getByRole('button', { name: 'Approve selected (1)', exact: true }).click();
  const confirm = page.getByRole('dialog', { name: 'Confirm classification changes' });
  await expect(confirm.getByText('customers.email', { exact: true })).toBeVisible();
  await expect(confirm.getByText('accounts.owner_name')).toHaveCount(0);
  expect(writes).toHaveLength(0);
  await confirm.getByRole('button', { name: 'Confirm changes' }).click();
  await expect(confirm).not.toBeVisible();
  expect(writes).toEqual([{ path: '/api/discovery/classifications/bulk', body: { status: 'APPROVED', ids: [1] } }]);
  const downloading = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download CSV' }).click();
  const download = await downloading;
  const csv = await readFile((await download.path())!, 'utf8');
  expect(csv).toContain('customers'); expect(csv).not.toContain('accounts');
  expect(csv).not.toContain('private@example.test');
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: info.outputPath('pii-review.png'), fullPage: true });
});

test('changing filters clears active selection and cancelling confirmation writes nothing', async ({ page }) => {
  const { writes } = await setup(page);
  await page.getByRole('checkbox', { name: 'Select customers.email', exact: true }).check();
  await page.getByRole('textbox', { name: 'Search findings', exact: true }).fill('owner');
  await expect(page.getByRole('button', { name: 'Approve selected (0)', exact: true })).toBeDisabled();
  await page.getByRole('textbox', { name: 'Search findings', exact: true }).fill('');
  await expect(page.getByRole('checkbox', { name: 'Select customers.email', exact: true })).not.toBeChecked();
  await page.getByRole('textbox', { name: 'Search findings', exact: true }).fill('owner');
  await page.getByRole('checkbox', { name: 'Select accounts.owner_name', exact: true }).check();
  await page.getByRole('button', { name: 'Mark selected not PII (1)' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Cancel', exact: true }).click();
  expect(writes).toHaveLength(0);
});

test('samples start hidden and structured containers cannot be bulk-approved', async ({ page }) => {
  const { writes, reveals } = await setup(page);
  await expect(page.getByText('p***st', { exact: true })).toHaveCount(0);
  expect(reveals).toEqual([]);
  await page.getByRole('button', { name: 'Reveal sample for customers.email', exact: true }).click();
  await expect(page.getByText('p***st', { exact: true })).toBeVisible();
  expect(reveals).toEqual(['/api/discovery/classifications/1/sample']);
  await page.getByRole('button', { name: 'Hide sample for customers.email', exact: true }).click();
  await expect(page.getByText('p***st', { exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Reveal sample for customers.email', exact: true }).click();
  expect(reveals).toHaveLength(1);
  await expect(page.getByRole('checkbox', { name: 'Select customers.payload', exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Approve customers.payload as PII', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Review fields', exact: true }).click();
  await page.getByRole('button', { name: 'Approve c1 as PII', exact: true }).click();
  expect(writes).toEqual([{ path: '/api/discovery/classifications/3', body: { structuredSelector: '/row/c1', status: 'APPROVED' } }]);
});

test('views stay inline, impact loads on demand, read-only users cannot classify', async ({ page }) => {
  const { writes, requests } = await setup(page, false);
  await expect(page.locator('.pii-review-list-row')).toHaveCount(3);
  await expect(page.getByRole('button', { name: /Reveal sample/ })).toHaveCount(0);
  await expect(page.getByRole('button', { name: /Approve selected/ })).toHaveCount(0);
  await expect(page.getByRole('checkbox', { name: /Select customers/ })).toHaveCount(0);
  expect(requests).not.toContain('/api/discovery/graph/1');
  await page.getByRole('tab', { name: 'Relationships & PII coverage', exact: true }).click();
  await expect.poll(() => requests.includes('/api/discovery/graph/1')).toBe(true);
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.getByRole('tab', { name: 'Scan history', exact: true }).click();
  await expect(page.getByRole('region', { name: 'Discovery run history workspace' })).toBeVisible();
  await page.getByRole('tab', { name: 'Findings', exact: true }).click();
  await expect(page.locator('.pii-review-list-row')).toHaveCount(3);
  expect(writes).toHaveLength(0);
});

test('failed findings requests show an error rather than an empty safe result', async ({ page }) => {
  await setup(page, true, true);
  await expect(page.getByText('Findings could not be loaded. Retry using Refresh; review actions are disabled.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Approve selected (0)', exact: true })).toBeDisabled();
  await expect(page.getByText('No findings match this view')).toHaveCount(0);
});

test('mobile supports scope picker and review tabs without page overflow', async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await setup(page);
  await expect(page.locator('.pii-review-list-row')).toHaveCount(3);
  await page.getByRole('tab', { name: 'Scan history', exact: true }).click();
  await expect(page.getByRole('region', { name: 'Discovery run history workspace' })).toBeVisible();
  await page.getByRole('tab', { name: 'Findings', exact: true }).click();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true);
  await page.screenshot({ path: info.outputPath('pii-review-mobile.png'), fullPage: true });
  await page.getByRole('button', { name: 'Scan settings', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Scan scope & settings', exact: true });
  const summary = dialog.getByText('All 2 tables in this schema');
  const action = dialog.getByRole('button', { name: 'Review existing findings', exact: true });
  await action.scrollIntoViewIfNeeded();
  const summaryBox = await summary.boundingBox(); const actionBox = await action.boundingBox();
  expect(actionBox!.y).toBeGreaterThan(summaryBox!.y + summaryBox!.height);
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
  await page.screenshot({ path: info.outputPath('pii-scope-mobile.png'), animations: 'disabled' });
});

test('dark scan drawer keeps its summary above actions before choosing any source', async ({ page }, info) => {
  await page.addInitScript(() => localStorage.setItem('forgetdm.theme', JSON.stringify('dark')));
  await setup(page);
  await page.reload();
  await page.getByRole('button', { name: 'Choose scope', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Scan scope & settings', exact: true });
  const summaryBox = await dialog.getByText('All tables (catalog not loaded)').boundingBox();
  const action = dialog.getByRole('button', { name: 'Review existing findings', exact: true });
  const actionBox = await action.boundingBox();
  expect(actionBox!.y).toBeGreaterThan(summaryBox!.y + summaryBox!.height);
  await expect(action).toBeDisabled();
  await page.screenshot({ path: info.outputPath('pii-scope-dark.png'), animations: 'disabled' });
});

test('all-columns review distinguishes unclassified fields and routes XML to leaf review', async ({ page }) => {
  const { writes } = await setup(page);
  await page.getByRole('tab', { name: 'All columns', exact: true }).click();
  await page.getByRole('textbox', { name: 'Column review table', exact: true }).click();
  await page.getByRole('option', { name: 'customers', exact: true }).click();
  const structuredRow = page.locator('.pii-column-review-list .pii-review-list-row').filter({ hasText: 'payload' });
  await expect(structuredRow.getByRole('button', { name: 'Approve', exact: true })).toHaveCount(0);
  await expect(page.getByText('UNCLASSIFIED', { exact: true })).toBeVisible();
  await structuredRow.getByRole('button', { name: 'Review fields', exact: true }).click();
  await expect(page.getByRole('tab', { name: 'Findings', exact: true })).toHaveAttribute('aria-selected', 'true');
  await expect(page.locator('.pii-findings-list .pii-review-list-row')).toHaveCount(1);
  await expect(page.locator('.pii-findings-list .pii-review-list-row')).toContainText('payload');
  expect(writes).toHaveLength(0);
});

test('relationship coverage excludes rejected findings and never implies validated masking', async ({ page }, info) => {
  await setup(page);
  await page.route('**/api/discovery/graph/1?**', route => route.fulfill({ contentType: 'application/json', body: JSON.stringify({
    traversalMode: 'ACYCLIC', nodes: [
      { id: 'customers', piiCount: 99, piiColumns: [
        { column: 'email', piiType: 'EMAIL', status: 'APPROVED', function: 'EMAIL' },
        { column: 'full_name', piiType: 'FULL_NAME', status: 'SUGGESTED' },
        { column: 'rejected_code', piiType: 'SSN', status: 'REJECTED' },
      ] },
      { id: 'accounts', piiCount: 1, piiColumns: [{ column: 'rejected_reference', piiType: 'SSN', status: 'REJECTED' }] },
    ], edges: [{ id: 'fk', from: 'customers', to: 'accounts', pkColumn: 'id', fkColumn: 'customer_id' }],
  }) }));
  await page.getByRole('tab', { name: 'Relationships & PII coverage', exact: true }).click();
  await expect(page.getByText('Catalog relationships, not a validated masking-impact plan', { exact: true })).toBeVisible();
  const customer = page.getByRole('button', { name: 'customers: 1 approved · 1 to review', exact: true });
  await expect(customer).toBeVisible();
  await expect(page.getByRole('button', { name: 'accounts: 0 approved · 0 to review', exact: true })).toBeVisible();
  await expect(page.getByText('99 PII', { exact: true })).toHaveCount(0);
  await expect(page.getByText('rejected_code', { exact: true })).toHaveCount(0);
  await customer.click();
  await expect(page.getByText('Catalog connections — customers', { exact: true })).toBeVisible();
  await expect(page.getByText(/1 rejected \(excluded\)/)).toBeVisible();
  await page.getByText('Table-level classification details', { exact: true }).click();
  await expect(page.getByText('1 rejected classifications excluded from PII totals')).toHaveCount(2);
  await page.getByText('What this view does and does not verify', { exact: true }).click();
  await expect(page.getByText(/manual Entity Architecture links/)).toBeVisible();
  await page.screenshot({ path: info.outputPath('pii-relationships.png'), animations: 'disabled', fullPage: true });
});

test('relationship failures do not render a reassuring empty graph', async ({ page }) => {
  await setup(page);
  await page.route('**/api/discovery/graph/1?**', route => route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: 'Metadata unavailable' }) }));
  await page.getByRole('tab', { name: 'Relationships & PII coverage', exact: true }).click();
  await expect(page.getByText('Relationship data could not be loaded. Refresh to retry; no coverage conclusion is available.')).toBeVisible();
  await expect(page.getByText('No catalog cycles reported', { exact: true })).toHaveCount(0);
  await expect(page.getByText('Catalog relationship diagram', { exact: true })).toHaveCount(0);
});

test('review spreadsheet previews before applying and reports the result', async ({ page }) => {
  await setup(page);
  const applied: boolean[] = [];
  await page.route('**/api/discovery/review-workbook/**', async route => {
    const apply = new URL(route.request().url()).searchParams.get('apply') === 'true';
    applied.push(apply);
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify({
      digest: 'review-digest', rows: 1, applied: apply, errors: [], changes: [
        { row: 2, id: 1, table: 'customers', column: 'email', fromStatus: 'SUGGESTED', toStatus: 'APPROVED', fromType: 'EMAIL', toType: 'EMAIL', comment: 'Verified' }
      ]
    }) });
  });
  await page.getByRole('button', { name: 'Review spreadsheet', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Review findings in Excel' });
  await expect(dialog.getByRole('button', { name: 'Download 3 findings (.xlsx)' })).toBeVisible();
  await dialog.locator('input[type=file]').setInputFiles({ name: 'review.xlsx', mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: Buffer.from('mock workbook') });
  await dialog.getByRole('button', { name: 'Preview uploaded decisions' }).click();
  await expect(dialog.getByText('1 proposed decisions · 0 errors')).toBeVisible();
  expect(applied).toEqual([false]);
  await dialog.getByRole('button', { name: 'Apply 1 reviewed decisions' }).click();
  await expect(dialog.getByText('Applied 1 review decisions. Existing policies were not changed.')).toBeVisible();
  expect(applied).toEqual([false, true]);
});

test('workbook row errors prevent applying and readers cannot import', async ({ page }) => {
  await setup(page);
  await page.route('**/api/discovery/review-workbook/**', route => route.fulfill({ contentType: 'application/json', body: JSON.stringify({
    digest: 'bad', rows: 1, applied: false, changes: [], errors: ['Row 2: Finding changed since export; re-export and review it again']
  }) }));
  await page.getByRole('button', { name: 'Review spreadsheet', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Review findings in Excel' });
  await dialog.locator('input[type=file]').setInputFiles({ name: 'review.xlsx', mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: Buffer.from('mock') });
  await dialog.getByRole('button', { name: 'Preview uploaded decisions' }).click();
  await expect(dialog.getByText('Row 2: Finding changed since export; re-export and review it again')).toBeVisible();
  await expect(dialog.getByRole('button', { name: 'Apply 0 reviewed decisions' })).toBeDisabled();
  await setup(page, false);
  await expect(page.getByRole('button', { name: 'Review spreadsheet', exact: true })).toHaveCount(0);
});
