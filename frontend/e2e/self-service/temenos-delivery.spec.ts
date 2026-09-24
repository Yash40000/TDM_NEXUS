import { test, expect } from '@playwright/test';

test('durable clone requires reviewed destination and explicit confirmation; uncertain load is only reconciled', async ({ page }) => {
  const posts: string[] = [];
  const definition = { name: 'Retained clone demo', dataSourceId: 1, tables: [{ name: 'CUSTOMER', schema: 'BANK', physical: 'CUSTOMER', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'source', fields: [] }], relationships: [], root: 'CUSTOMER', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 };
  const run = { id: 'run-1', status: 'READY', deliveryState: 'NONE', recordCount: 1, stagedRecords: 1, chunkCount: 1, attempt: 1, createdAt: '2026-09-23', message: 'Encrypted snapshot ready' };
  let runs: unknown[] = [];
  let plans: { id: string; executionId: string; targetDataSourceId: number; status: string; message: string; tables: unknown[]; checks: string[] }[] = [];
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url()); const path = url.pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (route.request().method() === 'POST') posts.push(path);
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (path.endsWith('/capabilities')) return reply({ version: 3 });
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Source Oracle', kind: 'ORACLE', role: 'SOURCE' }, { id: 2, name: 'Clone Postgres', kind: 'POSTGRES', role: 'TARGET', environment: 'QA' }]);
    if (path.endsWith('/workspaces')) return reply([{ id: 'workspace', definition, createdAt: 'today' }]);
    if (path.endsWith('/executions')) { if (route.request().method() === 'POST') { expect(route.request().postDataJSON()).toEqual({ workspaceId: 'workspace' }); runs = [run]; return reply(run); } return reply(runs); }
    if (path.endsWith('/records')) return reply({ total: 1, records: [{ table: 'CUSTOMER', recid: 'masked-1', maskedXml: '<row><c1>fictional</c1></row>' }] });
    if (path.endsWith('/deliveries')) {
      if (route.request().method() === 'POST') { const body = route.request().postDataJSON(); expect(body.targetDataSourceId).toBe(2); expect(body.tables[0].schema).toBe('clone'); plans = [{ id: 'plan-1', executionId: run.id, targetDataSourceId: 2, status: 'READY', message: 'Metadata only; no insertion yet', tables: body.tables, checks: ['TARGET_CAPACITY_CHECKED'] }]; return reply(plans[0]); }
      return reply(plans);
    }
    if (path.endsWith('/load')) { expect(route.request().postDataJSON()).toEqual({ confirmed: true }); plans[0].status = 'UNCERTAIN'; plans[0].message = 'Commit uncertain: reconcile'; run.deliveryState = 'UNCERTAIN'; return reply(plans[0]); }
    if (path.endsWith('/reconcile')) { plans[0].status = 'COMMITTED'; plans[0].message = 'Exact snapshot verified'; run.deliveryState = 'COMMITTED'; return reply(plans[0]); }
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Retained'); await page.getByRole('option', { name: 'Retained clone demo · today' }).click();
  await page.getByRole('button', { name: 'Start durable extraction' }).click();
  await expect(page.getByText('Encrypted snapshot ready', { exact: true })).toBeVisible();
  await page.getByText('Plan loading into an existing nonproduction clone', { exact: true }).click();
  await page.getByRole('textbox', { name: 'Clone target connection' }).fill('Clone'); await page.getByRole('option', { name: 'Clone Postgres · POSTGRES · QA' }).click();
  await page.getByLabel('CUSTOMER target schema', { exact: true }).fill('clone');
  await page.getByRole('button', { name: 'Check target & save clone plan' }).click();
  await expect(page.getByRole('button', { name: 'Insert frozen snapshot into clone' })).toBeDisabled();
  expect(posts.some(p => p.endsWith('/load'))).toBe(false);
  await page.getByRole('checkbox', { name: /I confirm insertion/ }).check();
  await page.getByRole('button', { name: 'Insert frozen snapshot into clone' }).click();
  await expect(page.getByText('Recovery hold:', { exact: false })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Insert frozen snapshot into clone' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Reconcile target · read only' }).click();
  await expect(page.getByText('Exact snapshot verified', { exact: true })).toBeVisible();
  expect(posts.filter(p => p.endsWith('/load'))).toHaveLength(1);
  await page.screenshot({ path: 'test-results/temenos-durable-clone.png', fullPage: true });
});

test('advanced relationship editor saves ordered pairs and aligns masking domains', async ({ page }) => {
  const f = (name: string, selector: string) => ({ name, selector, function: 'PRESERVE', domain: '', param1: null, param2: null });
  const definition = { name: 'Composite bank', dataSourceId: 1, tables: [
    { name: 'CUSTOMER', schema: 'BANK', physical: 'CUSTOMER', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'source', fields: [f('COMPANY', '/row/c1')] },
    { name: 'ACCOUNT', schema: 'BANK', physical: 'ACCOUNT', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'source', fields: [f('CUSTOMER_ID', '/row/c1'), f('COMPANY', '/row/c2')] },
  ], relationships: [{ parent: 'CUSTOMER', parentField: 'RECID', child: 'ACCOUNT', childField: 'CUSTOMER_ID', q1: true, q2: true, required: true }], root: 'CUSTOMER', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 };
  let posted: any;
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (path.endsWith('/capabilities')) return reply({ version: 3 });
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Source Oracle', kind: 'ORACLE', role: 'SOURCE' }]);
    if (path.endsWith('/workspaces')) {
      if (route.request().method() === 'POST') { posted = route.request().postDataJSON().definition; return reply({ id: 'saved-new', definition: posted, createdAt: 'today' }); }
      return reply([{ id: 'workspace', definition, createdAt: 'today' }]);
    }
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Composite'); await page.getByRole('option', { name: 'Composite bank · today' }).click();
  await page.getByRole('button', { name: 'Add composite key pair' }).click();
  await page.getByRole('textbox', { name: 'Parent key component 2' }).fill('COMPANY'); await page.getByRole('option', { name: 'COMPANY', exact: true }).click();
  await page.getByRole('textbox', { name: 'Child key component 2' }).fill('COMPANY'); await page.getByRole('option', { name: 'COMPANY', exact: true }).click();
  await page.getByRole('textbox', { name: 'Child reference values' }).click();
  await expect(page.getByRole('option', { name: 'Every repeated XML value', exact: true })).toHaveAttribute('data-combobox-disabled', 'true');
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: 'Mask linked identifiers' }).click();
  await page.getByLabel('I reviewed field meanings, masking rules and relationships for this database').check();
  await page.getByRole('button', { name: 'Save reviewed workspace' }).click();
  await expect.poll(() => posted?.relationships[0].parentFields).toEqual(['RECID', 'COMPANY']);
  expect(posted.relationships[0].childFields).toEqual(['CUSTOMER_ID', 'COMPANY']);
  expect(posted.tables[0].fields[0].domain).toBe(posted.tables[1].fields[1].domain);
  expect(posted.tables[0].recordKeyRule.domain).toBe(posted.tables[1].fields[0].domain);
});
