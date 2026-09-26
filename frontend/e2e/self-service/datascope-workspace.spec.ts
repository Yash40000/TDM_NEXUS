import { expect, test, type Page } from '@playwright/test';

const blueprint = { id: 71, name: 'Banking subset demo', scopeKind: 'RELATIONAL', dataSourceId: 1, schemaName: 'banking', targetDataSourceId: 2, targetSchemaName: 'test_bank', driverTable: 'customers', maxDriverRows: 50, globalQ1: true, globalQ2: true };
const profile = { id: 3, datasetId: 71, tableName: 'customers', included: true, referentialStrategy: 'INHERIT' };
const coverage = { approvedTotal: 0, approvedMasked: 0, unmaskedApproved: [] };
const drift = { baselineRequired: false, baseline: { version: 1, fingerprint: '0123456789abcdef', reason: 'Synthetic test fixture' }, checkedAt: '2026-09-25T12:00:00Z', latestRunId: 1, status: 'IN_SYNC', inSync: true, issues: [] };

async function setup(page: Page, options: { failed?: boolean; baseline?: boolean; readOnly?: boolean; mainframe?: boolean; missingTarget?: boolean; targetFailure?: boolean } = {}) {
  let definition = options.mainframe ? { ...blueprint, scopeKind: 'MAINFRAME', dataSourceId: null, driverTable: null } : blueprint;
  let profiles = [{ ...profile, targetTableName: options.missingTarget ? 'wrong_table' : null }];
  const writes: { path: string; body: Record<string, unknown> }[] = [];
  await page.route('**/api/**', async route => {
    const req = route.request(), path = new URL(req.url()).pathname;
    const reply = (json: unknown) => route.fulfill({ json });
    if (req.method() !== 'GET') {
      const body = req.postDataJSON(); writes.push({ path, body });
      if (path === '/api/datasets/71') { definition = body; return reply(definition); }
      if (path.endsWith('/profiles')) { profiles = body; return reply(profiles); }
      if (path.endsWith('/preview')) return reply({ totalRows: body.maxDriverRows, rowCounts: { customers: body.maxDriverRows }, loadOrder: ['customers'] });
      if (path === '/api/jobs') return reply({ id: 55, status: 'AWAITING_APPROVAL' });
      return reply({});
    }
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { username: 'scope-ui', permissions: options.readOnly ? ['datascope.read', 'provision.read'] : ['admin.all'] } });
    if (path === '/api/datasets') return reply([definition]);
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Source database', role: 'SOURCE', kind: 'POSTGRES' }, { id: 2, name: 'Target database', role: 'TARGET', kind: 'POSTGRES' }]);
    if (path.endsWith('/schemas')) return reply([{ schema: 'banking' }, { schema: 'test_bank' }]);
    if (path.endsWith('/columns')) return reply([{ column: 'customer_name', type: 'VARCHAR' }, { column: 'status', type: 'VARCHAR' }]);
    if (path.endsWith('/tables')) return options.targetFailure && path.includes('/2/') ? route.fulfill({ status: 500, json: { message: 'Target metadata unavailable' } }) : reply([{ table: 'customers' }]);
    if (path === '/api/datasets/71/profiles') return reply(profiles);
    if (path.endsWith('/pii-coverage')) return options.failed ? route.fulfill({ status: 500, json: { message: 'Coverage unavailable' } }) : reply(coverage);
    if (path === '/api/datasets/71/drift') return reply(options.baseline ? { baselineRequired: true } : drift);
    return reply([]);
  });
  await page.goto('/datascope');
  await page.getByRole('button', { name: 'Open blueprints', exact: true }).click();
  await page.getByRole('button', { name: /Banking subset demo/ }).click();
  await expect(page.getByRole('heading', { name: 'Banking subset demo' })).toBeVisible();
  return writes;
}

test('one section at a time preserves drafts and prevents running unsaved scope', async ({ page }) => {
  const writes = await setup(page);
  await expect(page.getByText('Source connection', { exact: true })).toBeVisible();
  await expect(page.getByText('Destination connection', { exact: true })).not.toBeVisible();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.getByRole('textbox', { name: 'Driver filter', exact: true }).fill("status = 'ACTIVE'");
  await page.getByRole('button', { name: '3 Destination & masking' }).click();
  await expect(page.getByText('Destination connection', { exact: true })).toBeVisible();
  await expect(page.getByText('Add tables to profile', { exact: true })).not.toBeVisible();
  await page.getByRole('button', { name: '5 Preview & run' }).click();
  await expect(page.getByRole('button', { name: 'Preview plan', exact: true })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Launch provision', exact: true })).toBeDisabled();
  await page.getByRole('button', { name: '1 Scope & filters' }).click();
  await expect(page.getByRole('textbox', { name: 'Driver filter', exact: true })).toHaveValue("status = 'ACTIVE'");
  await page.getByRole('button', { name: 'Save scope & mappings', exact: true }).click();
  await expect(page.getByText('Unsaved changes', { exact: true })).not.toBeVisible();
  expect(writes.map(w => w.path)).toEqual(['/api/datasets/71', '/api/datasets/71/profiles']);
});

test('preview and saved job use the same row limit, advanced options stay collapsed', async ({ page }) => {
  const writes = await setup(page);
  await page.getByRole('button', { name: '5 Preview & run' }).click();
  const limit = page.getByRole('textbox', { name: 'Run driver row limit', exact: true });
  await expect(limit).toHaveValue('50'); await limit.fill('125');
  await page.getByRole('button', { name: 'Preview plan', exact: true }).click();
  await expect(page.getByText('125 total row(s)', { exact: true })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Batch size', exact: true })).not.toBeVisible();
  await expect(page.getByText('Oracle partition exchange', { exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Save as job', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Save', exact: true }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  const preview = writes.find(w => w.path.endsWith('/preview'))!;
  const saved = writes.find(w => w.path.endsWith('/saved-jobs'))!;
  const spec = saved.body.spec as { specJson: string };
  expect(preview.body.maxDriverRows).toBe(125);
  expect(JSON.parse(spec.specJson).maxDriverRows).toBe(125);
  await page.getByRole('button', { name: 'Run history', exact: true }).click();
  await page.getByRole('button', { name: '5 Preview & run' }).click();
  await expect(limit).toHaveValue('125');
  await limit.fill('75');
  await expect(page.getByText('125 total row(s)', { exact: true })).not.toBeVisible();
});

test('late preview cannot replace changed form evidence', async ({ page }) => {
  await setup(page); await page.getByRole('button', { name: '5 Preview & run' }).click();
  let release!: () => void; const wait = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/api/datasets/71/preview', async route => { await wait; await route.fulfill({ json: { totalRows: 999, rowCounts: { customers: 999 } } }).catch(() => {}); });
  await page.getByRole('button', { name: 'Preview plan', exact: true }).click();
  await page.getByRole('textbox', { name: 'Run driver row limit', exact: true }).fill('25'); release();
  await expect(page.getByRole('button', { name: 'Preview plan', exact: true })).toBeEnabled();
  await expect(page.getByText('999 total row(s)', { exact: true })).not.toBeVisible();
});

test('missing baseline is not marked ready and checks are inline', async ({ page }) => {
  await setup(page, { baseline: true });
  await expect(page.getByText('Needs baseline', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '4 Checks' }).click();
  await expect(page.getByRole('button', { name: 'Capture baseline', exact: true })).toBeVisible();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.getByText('Checks passed', { exact: true })).toHaveCount(0);
});

test('failed privacy query never shows green coverage', async ({ page }) => {
  await setup(page, { failed: true });
  await expect(page.getByText('Unavailable', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '4 Checks' }).click();
  await expect(page.getByText('PII evidence is unavailable.', { exact: false })).toBeVisible();
  await expect(page.getByText('Checks passed', { exact: true })).toHaveCount(0);
});

test('read-only users cannot save or launch', async ({ page }) => {
  const writes = await setup(page, { readOnly: true });
  await expect(page.getByRole('button', { name: 'Save scope & mappings', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: '5 Preview & run' }).click();
  await expect(page.getByRole('button', { name: 'Preview plan', exact: true })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Launch provision', exact: true })).toBeDisabled();
  expect(writes).toHaveLength(0);
});

test('small workspace wraps sections without page-level horizontal scrolling', async ({ page }) => {
  await page.setViewportSize({ width: 820, height: 760 }); await setup(page);
  await page.getByRole('button', { name: '3 Destination & masking' }).click();
  await expect(page.getByRole('button', { name: 'Save scope & mappings', exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  await page.screenshot({ path: 'test-results/datascope-destination-small.png', fullPage: true });
});

test('mainframe scope keeps file tools without misleading relational readiness', async ({ page }) => {
  await setup(page, { mainframe: true });
  await expect(page.getByRole('button', { name: 'Mainframe files', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '5 Preview & run' })).toHaveCount(0);
  await expect(page.getByText('Checks passed', { exact: true })).toHaveCount(0);
});

test('launch retains approval behavior and navigates to run history', async ({ page }) => {
  const writes = await setup(page);
  await page.screenshot({ path: 'test-results/datascope-scope-desktop.png', fullPage: true });
  await page.getByRole('button', { name: '5 Preview & run' }).click();
  await page.getByRole('textbox', { name: 'Run driver row limit', exact: true }).fill('80');
  await page.getByRole('button', { name: 'Launch provision', exact: true }).click();
  await expect(page.getByText('Submitted for approval', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Launch provision', exact: true })).not.toBeVisible();
  const launch = writes.find(w => w.path === '/api/jobs')!;
  expect(JSON.parse(String(launch.body.specJson)).maxDriverRows).toBe(80);
  expect(writes.filter(w => w.path === '/api/jobs')).toHaveLength(1);
});

test('mini SQL editor normalizes WHERE, cancels without edits and rejects full statements', async ({ page }) => {
  const writes = await setup(page);
  await page.getByRole('button', { name: 'Open table map', exact: true }).click();
  const map = page.getByRole('dialog', { name: 'Table Map', exact: true });
  await map.getByRole('button', { name: 'Edit selection condition for customers' }).click();
  const editor = page.getByRole('dialog', { name: 'Selection condition · customers', exact: true });
  await editor.getByRole('textbox', { name: 'SQL / WHERE condition', exact: true }).fill('SELECT * FROM customers');
  await expect(editor.getByRole('button', { name: 'Apply condition' })).toBeDisabled();
  await editor.getByRole('textbox', { name: 'SQL / WHERE condition', exact: true }).fill("WHERE status = 'ACTIVE'");
  await editor.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(map.getByText('No extra condition', { exact: true })).toBeVisible();
  await map.getByRole('button', { name: 'Edit selection condition for customers' }).click();
  await editor.getByRole('textbox', { name: 'SQL / WHERE condition', exact: true }).fill("WHERE status = 'ACTIVE'");
  await editor.getByRole('button', { name: 'Apply condition' }).click();
  await expect(map.getByText("status = 'ACTIVE'", { exact: true })).toBeVisible();
  expect(writes).toHaveLength(0);
  await map.getByRole('button', { name: 'Save scope & mappings', exact: true }).click();
  await expect(page.getByText('DataScope profile saved', { exact: true })).toBeVisible();
  expect((writes.find(w => w.path.endsWith('/profiles'))!.body as unknown as { filterExpr: string }[])[0].filterExpr).toBe("status = 'ACTIVE'");
});

test('text builder escapes literal quotes and wildcard characters', async ({ page }) => {
  const writes = await setup(page);
  await page.getByRole('button', { name: 'Open table map', exact: true }).click();
  await page.getByRole('button', { name: 'Edit selection condition for customers' }).click();
  const editor = page.getByRole('dialog', { name: 'Selection condition · customers', exact: true });
  await editor.getByText('Text match builder', { exact: true }).click();
  await editor.getByRole('textbox', { name: 'Text column', exact: true }).click();
  await page.getByRole('option', { name: 'customer_name', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Match', exact: true }).click();
  await page.getByRole('option', { name: 'Contains text', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Text to match', exact: true }).fill("O'Brien_50%");
  await expect(editor.getByText('"customer_name" LIKE \'%O\'\'Brien!_50!%%\' ESCAPE \'!\'', { exact: true })).toBeVisible();
  await editor.getByRole('button', { name: 'Apply condition' }).click();
  expect(writes).toHaveLength(0);
});

test('missing target cannot be saved, existing target can be searched and selected', async ({ page }) => {
  const writes = await setup(page, { missingTarget: true });
  await page.getByRole('button', { name: 'Open table map', exact: true }).click();
  const map = page.getByRole('dialog', { name: 'Table Map', exact: true });
  await expect(map.getByText('Table not found or not visible in the selected target schema.', { exact: true })).toBeVisible();
  await map.getByRole('button', { name: 'Save scope & mappings', exact: true }).click();
  await expect(page.getByText(/Target table not found or not visible: wrong_table/)).toBeVisible();
  expect(writes).toHaveLength(0);
  await map.getByRole('textbox', { name: 'Target table for customers', exact: true }).fill('customers');
  await page.getByRole('option', { name: 'customers', exact: true }).click();
  await map.getByRole('button', { name: 'Save scope & mappings', exact: true }).click();
  await expect(page.getByText('DataScope profile saved', { exact: true })).toBeVisible();
  expect(writes.map(w => w.path)).toEqual(['/api/datasets/71', '/api/datasets/71/profiles']);
});

test('target metadata failure is explicit and blocks writes', async ({ page }) => {
  const writes = await setup(page, { targetFailure: true });
  await page.getByRole('button', { name: 'Open table map', exact: true }).click();
  const map = page.getByRole('dialog', { name: 'Table Map', exact: true });
  await expect(map.getByText('Target metadata unavailable. Retry before saving.', { exact: true })).toBeVisible();
  await map.getByRole('button', { name: 'Save scope & mappings', exact: true }).click();
  await expect(page.getByText('Target metadata could not be verified. Check connection access and retry.', { exact: true })).toBeVisible();
  expect(writes).toHaveLength(0);
});

test('column browser inserts into SQL at selection and also configures the text builder', async ({ page }) => {
  const writes = await setup(page);
  await page.getByRole('button', { name: 'Open table map', exact: true }).click();
  await page.getByRole('button', { name: 'Edit selection condition for customers' }).click();
  const editor = page.getByRole('dialog', { name: 'Selection condition · customers', exact: true });
  const sql = editor.getByRole('textbox', { name: 'SQL / WHERE condition', exact: true });
  await sql.fill("WHERE old = 'ACTIVE'");
  await sql.evaluate((element: HTMLTextAreaElement) => element.setSelectionRange(6, 9));
  await editor.getByRole('button', { name: 'Browse columns', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Find a source column', exact: true }).fill('stat');
  await expect(editor.getByRole('button', { name: 'Use column customer_name', exact: true })).not.toBeVisible();
  await editor.getByRole('button', { name: 'Use column status', exact: true }).click();
  await expect(sql).toHaveValue('WHERE "status" = \'ACTIVE\'');
  await expect(editor.getByRole('textbox', { name: 'Find a source column', exact: true })).not.toBeVisible();
  await editor.getByText('Text match builder', { exact: true }).click();
  await editor.getByRole('button', { name: 'Browse columns', exact: true }).click();
  await editor.getByRole('textbox', { name: 'Find a source column', exact: true }).fill('customer');
  await editor.getByRole('button', { name: 'Use column customer_name', exact: true }).click();
  await expect(editor.getByRole('textbox', { name: 'Text column', exact: true })).toHaveValue('customer_name');
  expect(writes).toHaveLength(0);
});

test('column browser reports metadata failures and retries without changing SQL', async ({ page }) => {
  const writes = await setup(page);
  await page.route('**/api/datasources/**/columns**', route => route.fulfill({ status: 500, json: { message: 'No column access' } }));
  await page.getByRole('button', { name: 'Open table map', exact: true }).click();
  await page.getByRole('button', { name: 'Edit selection condition for customers' }).click();
  const editor = page.getByRole('dialog', { name: 'Selection condition · customers', exact: true });
  await editor.getByRole('button', { name: 'Browse columns', exact: true }).click();
  await expect(editor.getByText('Column metadata unavailable.', { exact: false })).toBeVisible();
  await page.unroute('**/api/datasources/**/columns**');
  await editor.getByRole('button', { name: 'Retry column browser', exact: true }).click();
  await expect(editor.getByRole('button', { name: 'Use column status', exact: true })).toBeVisible();
  await expect(editor.getByRole('textbox', { name: 'SQL / WHERE condition', exact: true })).toHaveValue('');
  expect(writes).toHaveLength(0);
});
