import { test, expect } from '@playwright/test';

test('connected demo requires explicit install, review, saved snapshot and exports evidence', async ({ page }) => {
  const posts: string[] = [];
  const definition = { name: 'Connected demo', dataSourceId: 4, tables: [{ name: 'CUSTOMER', schema: 'BANK', physical: 'FTDM_DEMO_BANK_CUSTOMER', key: 'RECID', payload: 'XMLRECORD', view: 'CUSTOMER_V', fingerprint: null, fields: [{ name: 'NAME', selector: '/row/c1', function: 'FULL_NAME', domain: 'party.name', param1: null, param2: null }] }], relationships: [], root: 'CUSTOMER', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 };
  let saved: unknown[] = [];
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (data: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(data) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (path === '/api/datasources') return reply([{ id: 4, name: 'Oracle demo', kind: 'ORACLE', role: 'BOTH' }, { id: 5, name: 'Postgres demo', kind: 'POSTGRES', role: 'BOTH' }]);
    if (route.request().method() === 'POST') posts.push(path);
    if (path.endsWith('/install-demo')) { expect(route.request().postDataJSON()).toMatchObject({ confirmed: true, schema: 'BANK', prefix: 'FTDM_DEMO_BANK' }); return reply(definition); }
    if (path.endsWith('/inspect')) return reply({ fingerprint: 'abc', candidates: [{ column: 'NAME', selector: '/row/c1', kind: 'CANDIDATE' }], issues: [], views: ['CUSTOMER_V'] });
    if (path.endsWith('/extract')) return reply({ status: 'EXTRACTED_MASKED_RI_VALIDATED', counts: { CUSTOMER: 1 }, loadOrder: ['CUSTOMER'], steps: ['Driver CUSTOMER: 1 record'], records: [{ table: 'CUSTOMER', recid: '000101', maskedXml: '<row><c1>Masked demo</c1></row>' }], sourceModified: false, coverage: 'Declared relationships only' });
    if (path.endsWith('/workspaces')) {
      if (route.request().method() === 'POST') { const body = route.request().postDataJSON(); expect(body.reviewed).toBe(true); expect(body.definition.tables[0].fingerprint).toBe('abc'); saved = [{ id: 'saved-1', definition: body.definition, createdAt: '2026-09-23' }]; return reply(saved[0]); }
      return reply(saved);
    }
    return reply([]);
  });
  await page.goto('/temenos-masking');
  await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'XML database connection' }).fill('Oracle demo');
  await page.getByRole('option', { name: 'Oracle demo · ORACLE' }).click();
  await page.getByText('Install fictional database demo · 3 tables + 3 views').click();
  await page.getByLabel('Demo schema', { exact: true }).fill('BANK');
  await expect(page.getByRole('button', { name: 'Install database demo' })).toBeDisabled();
  await page.getByLabel('Create fictional demo objects in this database').check();
  await page.getByRole('button', { name: 'Install database demo' }).click();
  await expect(page.getByLabel('Workspace name', { exact: true })).toHaveValue('Connected demo');
  await page.getByRole('button', { name: 'Inspect table & views' }).click();
  await expect(page.getByRole('button', { name: 'Save reviewed workspace' })).toBeDisabled();
  await page.getByLabel('I reviewed field meanings, masking rules and relationships for this database').check();
  await page.getByRole('button', { name: 'Save reviewed workspace' }).click();
  await page.getByRole('button', { name: 'Extract & mask saved workspace' }).click();
  await expect(page.getByText('Declared RI validated', { exact: true })).toBeVisible();
  const download = page.waitForEvent('download'); await page.getByRole('button', { name: 'Download masked extract' }).click();
  expect((await download).suggestedFilename()).toBe('forge-temenos-connected-extract.json');
  await page.getByLabel('Driver record limit').fill('2');
  await expect(page.getByRole('button', { name: 'Extract & mask saved workspace' })).toBeDisabled();
  await expect(page.getByText('Declared RI validated', { exact: true })).toHaveCount(0);
  expect(posts).toHaveLength(4);
  await page.screenshot({ path: 'test-results/temenos-connected-workspace.png', fullPage: true });
});

test('schema and table browsers use exact names, refresh, recover from errors and reset on connection change', async ({ page }) => {
  const requests: string[] = []; let schemasFail = true;
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url()); requests.push(url.pathname + url.search);
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (url.pathname === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (url.pathname.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (url.pathname === '/api/datasources') return reply([{ id: 4, name: 'Oracle demo', kind: 'ORACLE', role: 'BOTH' }, { id: 5, name: 'Postgres demo', kind: 'POSTGRES', role: 'BOTH' }]);
    if (url.pathname === '/api/datasources/4/schemas') {
      if (schemasFail) return route.fulfill({ status: 403, contentType: 'application/json', body: '{"message":"Access denied"}' });
      return reply([{ schema: 'EA_CARD_SERVICING' }, { schema: 'Bank_Mixed', current: true }]);
    }
    if (url.pathname === '/api/datasources/4/tables') { expect(url.searchParams.get('schema')).toBe('Bank_Mixed'); return reply([{ table: 'CUSTOMER_XML', type: 'TABLE' }, { table: 'CUSTOMER_VIEW', type: 'VIEW' }]); }
    if (url.pathname === '/api/datasources/5/schemas') return reply([{ schema: 'public', current: true }]);
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'XML database connection' }).fill('Oracle'); await page.getByRole('option', { name: 'Oracle demo · ORACLE' }).click();
  await page.getByRole('button', { name: 'Add XML table' }).click();
  await page.getByRole('button', { name: 'Browse Table schema', exact: true }).click();
  await expect(page.getByText('Could not list schemas.', { exact: false })).toBeVisible();
  schemasFail = false; await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await page.getByLabel('Search schemas', { exact: true }).fill('mixed');
  await page.getByRole('button', { name: 'Bank_Mixed Current' }).click();
  await expect(page.getByLabel('Table schema', { exact: true })).toHaveValue('Bank_Mixed');
  await page.getByRole('button', { name: 'Browse Physical XML table' }).click();
  await page.getByRole('button', { name: 'CUSTOMER_XML TABLE' }).click();
  await expect(page.getByLabel('Physical XML table', { exact: true })).toHaveValue('CUSTOMER_XML');
  await page.getByRole('textbox', { name: 'XML database connection' }).fill('Postgres'); await page.getByRole('option', { name: 'Postgres demo · POSTGRES' }).click();
  await expect(page.getByLabel('Table schema', { exact: true })).toHaveValue('');
  await expect(page.getByLabel('Physical XML table', { exact: true })).toHaveValue('');
  await page.getByRole('button', { name: 'Browse Table schema', exact: true }).click();
  await page.getByRole('button', { name: 'public Current' }).click();
  expect(requests.filter(x => x === '/api/datasources/4/schemas')).toHaveLength(2);
  expect(requests).toContain('/api/datasources/5/schemas');
});

test('mask linked identifiers assigns the same domain across physical keys and XML references', async ({ page }) => {
  const definition = { name: 'Bank subset', dataSourceId: 4, tables: [
    { name: 'CUSTOMER', schema: 'BANK', physical: 'CUSTOMER', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'abc', fields: [{ name: 'NAME', selector: '/row/c1', function: 'FULL_NAME', domain: 'party.name', param1: null, param2: null }] },
    { name: 'ACCOUNT', schema: 'BANK', physical: 'ACCOUNT', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'abc', fields: [{ name: 'CUSTOMER_ID', selector: '/row/c1', function: 'PRESERVE', domain: '', param1: null, param2: null }] }
  ], relationships: [{ parent: 'CUSTOMER', parentField: 'RECID', child: 'ACCOUNT', childField: 'CUSTOMER_ID', q1: true, q2: true, required: true }], root: 'CUSTOMER', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 };
  let posted: typeof definition & { tables: ({ recordKeyRule: { domain: string; function: string } } & typeof definition.tables[number])[] };
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/discovery/temenos/workspaces/capabilities') return reply({ version: 2 });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (path === '/api/datasources') return reply([{ id: 4, name: 'Oracle demo', kind: 'ORACLE', role: 'BOTH' }]);
    if (path.endsWith('/workspaces')) {
      if (route.request().method() === 'POST') { posted = route.request().postDataJSON().definition; return reply({ id: 'masked', definition: posted, createdAt: 'today' }); }
      return reply([{ id: 'saved', definition, createdAt: 'today' }]);
    }
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Bank'); await page.getByRole('option', { name: 'Bank subset · today' }).click();
  await page.getByRole('button', { name: 'Mask linked identifiers' }).click();
  await expect(page.getByRole('textbox', { name: 'CUSTOMER record ID' })).toHaveValue('TOKENIZE');
  await expect(page.getByRole('button', { name: 'Save reviewed workspace' })).toBeDisabled();
  await page.getByLabel('I reviewed field meanings, masking rules and relationships for this database').check();
  await page.getByRole('button', { name: 'Save reviewed workspace' }).click();
  await expect.poll(() => posted?.tables[0].recordKeyRule?.function).toBe('TOKENIZE');
  expect(posted!.tables[1].fields[0].domain).toBe(posted!.tables[0].recordKeyRule.domain);
  expect(posted!.tables[0].fields[0].function).toBe('FULL_NAME');
});

test('manual table supports PostgreSQL and imports field proposals as preserve', async ({ page }) => {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (path === '/api/datasources') return reply([{ id: 5, name: 'Postgres demo', kind: 'POSTGRES', role: 'SOURCE' }]);
    if (path.endsWith('/inspect')) return reply({ fingerprint: 'pg-hash', candidates: [{ column: 'CUSTOMER_NAME', selector: '/row/c1[1]', kind: 'CANDIDATE' }], views: ['customer_v'], issues: ['Verify the authorized dictionary'] });
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'XML database connection' }).fill('Postgres'); await page.getByRole('option', { name: 'Postgres demo · POSTGRES' }).click();
  await page.getByRole('button', { name: 'Add XML table' }).click();
  await expect(page.getByLabel('Text key column')).toHaveValue('recid');
  await page.getByLabel('Application alias').fill('CUSTOMER'); await page.getByLabel('Table schema', { exact: true }).fill('public'); await page.getByLabel('Physical XML table', { exact: true }).fill('customer');
  await page.getByRole('button', { name: 'Inspect table & views' }).click(); await page.getByRole('button', { name: 'Use view field mappings' }).click();
  await expect(page.getByLabel('Dictionary field', { exact: true })).toHaveValue('CUSTOMER_NAME');
  await expect(page.getByLabel('XML selector')).toHaveValue('/row/c1[1]'); await expect(page.getByRole('textbox', { name: 'Field action' })).toHaveValue('PRESERVE');
  await page.getByLabel('Physical XML table', { exact: true }).fill('other_customer');
  await expect(page.getByRole('button', { name: 'Use view field mappings' })).toBeDisabled();
});

test('older backend cannot silently accept identifier masking', async ({ page }) => {
  const definition = { name: 'Tokenized draft', dataSourceId: 4, tables: [{ name: 'CUSTOMER', schema: 'BANK', physical: 'CUSTOMER', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'old', fields: [{ name: 'NAME', selector: '/row/c1', function: 'FULL_NAME', domain: 'party.name' }], recordKeyRule: { name: 'RECID', selector: '$RECID', function: 'TOKENIZE', domain: 'customer.key' } }], relationships: [], root: 'CUSTOMER', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 };
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ name: 'Fixture', version: '1', dictionaryNotice: 'Fictional', samples: [], dictionary: [] });
    if (path === '/api/discovery/temenos/workspaces/capabilities') return route.fulfill({ status: 404, body: '{}' });
    if (path === '/api/datasources') return reply([{ id: 4, name: 'Oracle demo', kind: 'ORACLE', role: 'BOTH' }]);
    if (path.endsWith('/workspaces')) return reply([{ id: 'saved', definition, createdAt: 'today' }]);
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Tokenized'); await page.getByRole('option', { name: 'Tokenized draft · today' }).click();
  await expect(page.getByText('Deploy the updated backend', { exact: false })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Mask linked identifiers' })).toBeDisabled();
  await page.getByLabel('I reviewed field meanings, masking rules and relationships for this database').check();
  await expect(page.getByRole('button', { name: 'Save reviewed workspace' })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Extract & mask saved workspace' })).toBeDisabled();
});
