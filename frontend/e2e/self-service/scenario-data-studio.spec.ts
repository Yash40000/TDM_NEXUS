import { expect, test, type Page } from '@playwright/test';

const BASE = '/api/self-service/data-specs';
async function install(page: Page, options: { questions?: boolean; failRun?: boolean; readOnly?: boolean } = {}) {
  let spec: Record<string, unknown> | null = null;
  const runs: Record<string, unknown>[] = [];
  const analyses: Record<string, unknown>[] = [];
  const saves: { plan: Record<string, unknown>; reviewed: boolean }[] = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    const reply = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', displayName: 'Tester', roles: ['TESTER'], permissions: options.readOnly ? ['provision.read'] : ['admin.all'] } });
    if (path === `${BASE}/models`) return reply({ models: [{ providerId: 'hosted-test', model: 'test-model', label: 'Hosted testing', mode: 'HOSTED', available: true, reason: '' }] });
    if (path === `${BASE}/catalog`) return reply({ generatorDetails: [
      { name: 'UUID', category: 'Technical', description: 'Seeded UUID', param1: '', param2: '', types: ['string'], available: true },
      { name: 'LITERAL', category: 'Control', description: 'Fixed typed value', param1: 'value', param2: '', types: ['string', 'integer', 'number', 'boolean'], available: true },
      { name: 'CREDIT_CARD_VISA', category: 'Finance', description: 'Luhn-valid synthetic Visa number', param1: '', param2: '', types: ['string'], available: true },
      { name: 'PATTERN', category: 'Technical', description: 'Bounded template, not arbitrary regex', param1: 'template', param2: '', types: ['string'], available: true },
      { name: 'IBAN', category: 'Finance', description: 'Checksum-valid synthetic IBAN', param1: 'country DE|GB|NL', param2: 'COMPACT|SPACED', types: ['string'], available: true },
      { name: 'LOAN_STATUS', category: 'Banking presets', kind: 'PRESET', description: 'Vocabulary preset for loan state', param1: 'override values separated by |', param2: '', types: ['string'], available: true },
      { name: 'BINOMIAL', category: 'Distribution', kind: 'GENERATOR', description: 'Count successes in trials', param1: 'trials (10)', param2: 'probability (0.5)', types: ['integer', 'number', 'string'], available: true },
      { name: 'API', category: 'Control', description: 'External lookup', param1: 'url', param2: 'path', types: ['string'], available: false, reason: 'Requires an approved API flow; unavailable in JSON-only generation.' }
    ] });
    if (path === BASE && method === 'GET') return reply(spec ? [spec] : []);
    if (path === BASE && method === 'POST') {
      const body = route.request().postDataJSON();
      saves.push(body);
      spec = { id: 'spec-001', name: body.plan.name, plan: body.plan, fingerprint: 'frozen', engineVersion: 'json-v1', createdAt: '2026-09-23T12:00:00Z' };
      return reply(spec, 201);
    }
    if (path === `${BASE}/preview`) return reply({ data: [{ request: { amount: 150 } }] });
    if (path === `${BASE}/analyze`) {
      const body = route.request().postDataJSON(); analyses.push(body);
      return reply({ name: body.name, scenario: body.scenario, count: body.count, asOfDate: '2026-09-23', fields: [{ path: 'accountId', type: 'string', generator: 'UUID', param1: '', param2: '', reference: '', unique: true }], checks: [], questions: options.questions ? ['Which account API contract should be used?'] : [], assumptions: ['Proposed synthetic account ID'] });
    }
    if (path === `${BASE}/spec-001/runs`) {
      const body = route.request().postDataJSON(); runs.push(body);
      if (options.failRun && runs.length === 1) return reply({ message: 'Run confirmation unavailable. Retry with the same key.' }, 503);
      return reply({ runId: 'run-001', count: 50, seed: 'fixed', sha256: 'test-hash', replayed: false, note: 'Synthetic payloads only; no application records were created.', data: Array.from({ length: 50 }, (_, i) => ({ request: { accountId: `test-${i}`, amount: 150 } })) });
    }
    if (path.endsWith('/ai-options')) return reply({ options: [] });
    if (path.endsWith('/metrics')) return reply({ visibleRequests: 0, statusCounts: {}, averageFulfillmentSeconds: 0, scope: 'own' });
    return reply([]);
  });
  await page.goto('/self-service');
  await page.getByRole('tab', { name: 'Data from test cases' }).click();
  return { runs, analyses, saves };
}

test('review, preview, save, generate, download and reopen without architecture', async ({ page }) => {
  const api = await install(page);
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await expect(page.getByRole('button', { name: /request.amount.*NUMBER_OFFSET/ })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Save reviewed specification' })).toBeDisabled();
  await page.getByRole('button', { name: 'Preview 5 records' }).click();
  await expect(page.getByText(/"amount": 150/)).toBeVisible();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await page.getByRole('button', { name: 'Save reviewed specification' }).click();
  await page.getByRole('button', { name: 'Generate JSON', exact: true }).click();
  await expect(page.getByText('50 records generated · validation passed')).toBeVisible();
  expect(api.runs).toHaveLength(1);
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download JSON' }).click();
  expect((await download).suggestedFilename()).toBe('test-data-run-001.json');
  await page.getByRole('button', { name: 'Saved specifications', exact: true }).click();
  await page.getByRole('button', { name: 'Open', exact: true }).click();
  await expect(page.getByText('Saved · immutable')).toBeVisible();
  expect(api.analyses).toHaveLength(0);
  await page.screenshot({ path: 'test-results/scenario-data-desktop.png', fullPage: true });
});

test('hosted planning requires consent and unresolved questions block save', async ({ page }) => {
  const api = await install(page, { questions: true });
  await page.getByLabel('Data specification name').fill('Existing customers');
  await page.getByLabel('Test case and data requirements').fill('Find 50 existing customers and create their application accounts.');
  await page.getByRole('textbox', { name: 'Planning model', exact: true }).click();
  await page.getByRole('option', { name: /Hosted testing/ }).click();
  await page.getByLabel('This input contains synthetic requirements only', { exact: false }).check();
  await expect(page.getByRole('button', { name: 'Propose data plan' })).toBeDisabled();
  await page.getByLabel('Allow this requirement to be sent', { exact: false }).check();
  await page.getByRole('button', { name: 'Propose data plan' }).click();
  await expect(page.getByText('Which account API contract should be used?')).toBeVisible();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await expect(page.getByRole('button', { name: 'Save reviewed specification' })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Preview 5 records' })).toBeDisabled();
  expect(api.analyses[0]).toMatchObject({ hostedConsent: true, syntheticOnlyConfirmed: true });
  expect(api.analyses[0].discovery).toEqual({ enabled: false, sources: [] });
  await page.getByLabel('Test case and data requirements').fill('Clarified requirement');
  await expect(page.getByLabel('Allow this requirement to be sent', { exact: false })).not.toBeChecked();
});

test('metadata discovery is explicit and scoped in the planning request', async ({ page }) => {
  const api = await install(page);
  await page.route('**/api/datasources', r => r.fulfill({ json: [{ id: 7, name: 'Synthetic database', role: 'SOURCE' }] }));
  await page.route('**/api/datasources/7/schemas', r => r.fulfill({ json: [{ schema: 'banking' }] }));
  await page.route('**/api/datasources/7/tables?*', r => r.fulfill({ json: [{ table: 'accounts' }] }));
  await expect(page.getByLabel('Discover architecture from database metadata')).not.toBeChecked();
  await page.getByLabel('Discover architecture from database metadata').check();
  await page.getByRole('button', { name: 'Add database scope' }).click();
  await page.getByRole('textbox', { name: 'Discovery database', exact: true }).click();
  await page.getByRole('option', { name: 'Synthetic database' }).click();
  await page.getByRole('textbox', { name: 'Discovery schema', exact: true }).click();
  await page.getByRole('option', { name: 'banking' }).click();
  await page.getByRole('textbox', { name: 'Discovery tables (optional)' }).click();
  await page.getByRole('option', { name: 'accounts', exact: true }).click();
  await page.keyboard.press('Escape');
  await page.getByLabel('Data specification name').fill('Scoped proposal');
  await page.getByLabel('Test case and data requirements').fill('Synthetic account payloads matching the selected metadata.');
  await page.getByRole('textbox', { name: 'Planning model', exact: true }).click();
  await page.getByRole('option', { name: /Hosted testing/ }).click();
  await page.getByLabel('This input contains synthetic requirements only', { exact: false }).check();
  await page.getByLabel('Allow this requirement to be sent', { exact: false }).check();
  await page.getByRole('button', { name: 'Propose data plan' }).click();
  await expect.poll(() => api.analyses.length).toBe(1);
  expect(api.analyses[0].discovery).toEqual({ enabled: true, sources: [{ dataSourceId: 7, schema: 'banking', tables: ['accounts'] }] });
});

test('application setup is opt-in, separate from JSON generation, and waits for approval', async ({ page }) => {
  await install(page); const calls: string[] = [];
  await page.route(`**${BASE}/setup-flows`, r => r.fulfill({ json: [{ id: 'flow-1', name: 'Approved account setup', version: 2, recordInputs: ['records'] }] }));
  await page.route(`**${BASE}/spec-001/runs/run-001/setup`, r => {
    if (r.request().method() === 'POST') { calls.push('request'); expect(r.request().postDataJSON()).toEqual({ confirmed: true }); }
    return r.fulfill({ json: { id: 'setup-1', status: 'PENDING_APPROVAL' } });
  });
  await page.route(`**${BASE}/spec-001/runs/run-001/setup/launch`, r => { calls.push('launch'); return r.fulfill({ json: { id: 'setup-1', status: 'RUNNING' } }); });
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByLabel('Optional application setup through a published API flow').check();
  await page.getByRole('textbox', { name: 'Published setup flow', exact: true }).click();
  await page.getByRole('option', { name: /Approved account setup/ }).click();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await page.getByRole('button', { name: 'Save reviewed specification' }).click();
  await page.getByRole('button', { name: 'Generate JSON', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Request selected API-flow setup' })).toBeVisible();
  expect(calls).toEqual([]);
  await page.getByRole('button', { name: 'Request selected API-flow setup' }).click();
  await expect(page.getByText('PENDING_APPROVAL', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Launch approved application setup' })).toHaveCount(0);
  expect(calls).toEqual(['request']);
});

for (const availability of ['empty', 'available', 'unavailable'] as const) {
  test(`JSON can be saved with optional setup open and no selected flow (${availability})`, async ({ page }) => {
    const api = await install(page); const setupCalls: string[] = [];
    await page.route(`**${BASE}/setup-flows`, route => availability === 'unavailable'
      ? route.fulfill({ status: 503, json: { message: 'Setup flow catalog unavailable' } })
      : route.fulfill({ json: availability === 'available' ? [{ id: 'flow-1', name: 'Approved account setup', version: 2, recordInputs: ['records'] }] : [] }));
    page.on('request', request => { if (request.method() === 'POST' && request.url().includes('/setup')) setupCalls.push(request.url()); });
    await page.getByRole('button', { name: 'Try banking example' }).click();
    await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
    await page.getByLabel('Optional application setup through a published API flow').check();
    await expect(page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false })).toBeChecked();
    await expect(page.getByText('No API setup flow selected.', { exact: false })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Save reviewed specification' })).toBeEnabled();
    await page.getByRole('button', { name: 'Save reviewed specification' }).click();
    await expect(page.getByText('Saved for JSON generation only. No API setup flow is attached.')).toBeVisible();
    expect(api.saves).toHaveLength(1); expect(api.saves[0].reviewed).toBe(true);
    expect(api.saves[0].plan).not.toHaveProperty('setup');
    await expect(page.getByLabel('Optional application setup through a published API flow')).not.toBeChecked();
    await page.getByRole('button', { name: 'Generate JSON', exact: true }).click();
    await expect(page.getByText('50 records generated · validation passed')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Request selected API-flow setup' })).toHaveCount(0);
    expect(setupCalls).toEqual([]);
  });
}

test('removing an attached API flow clears review and saves JSON without the old attachment', async ({ page }) => {
  const api = await install(page);
  await page.route(`**${BASE}/setup-flows`, r => r.fulfill({ json: [{ id: 'flow-1', name: 'Approved account setup', version: 2, recordInputs: ['records'] }] }));
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByLabel('Optional application setup through a published API flow').check();
  await page.getByRole('textbox', { name: 'Published setup flow', exact: true }).click();
  await page.getByRole('option', { name: /Approved account setup/ }).click();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await page.getByLabel('Optional application setup through a published API flow').uncheck();
  await expect(page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false })).not.toBeChecked();
  await expect(page.getByRole('button', { name: 'Save reviewed specification' })).toBeDisabled();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await page.getByRole('button', { name: 'Save reviewed specification' }).click();
  await expect(page.getByText('Saved · immutable')).toBeVisible();
  expect(api.saves[0].plan).not.toHaveProperty('setup');
});

test('contract stays attached when requirement text changes', async ({ page }) => {
  const api = await install(page);
  const contract = { type: 'object', properties: { accountId: { type: 'string', format: 'uuid' } } };
  await page.route(`**${BASE}/import-contract`, r => r.fulfill({ json: { name: 'Imported contract', scenario: 'Synthetic contract', count: 50, asOfDate: '2026-09-23', fields: [{ path: 'accountId', type: 'string', generator: 'UUID', param1: '', param2: '', reference: '', unique: true }], checks: [], questions: [], assumptions: [], contract } }));
  await page.locator('input[type=file][accept=".json,application/json"]').setInputFiles({ name: 'schema.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(contract)) });
  await page.getByRole('button', { name: 'Build rules from contract' }).click();
  await expect(page.getByText('Output contract attached', { exact: true })).toBeVisible();
  await page.getByLabel('Test case and data requirements').fill('Generate customer payloads for a positive test');
  await expect(page.getByText('Output contract attached', { exact: true })).toBeVisible();
  await page.getByRole('textbox', { name: 'Planning model', exact: true }).click();
  await page.getByRole('option', { name: /Hosted testing/ }).click();
  await page.getByLabel('This input contains synthetic requirements only', { exact: false }).check();
  await page.getByLabel('Allow this requirement to be sent', { exact: false }).check();
  await page.getByRole('button', { name: 'Propose data plan' }).click();
  await expect.poll(() => api.analyses.length).toBe(1);
  expect(api.analyses[0].contract).toEqual(contract);
});

test('uncertain execution retries the same request key', async ({ page }) => {
  const api = await install(page, { failRun: true });
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await page.getByRole('button', { name: 'Save reviewed specification' }).click();
  await page.getByRole('button', { name: 'Generate JSON', exact: true }).click();
  await expect(page.getByText('Run confirmation unavailable. Retry with the same key.')).toBeVisible();
  await page.getByRole('button', { name: 'Generate JSON', exact: true }).click();
  await expect(page.getByText('50 records generated · validation passed')).toBeVisible();
  expect(api.runs[0].requestKey).toBe(api.runs[1].requestKey);
});

test('editing rules invalidates the saved specification and review', async ({ page }) => {
  await install(page);
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await page.getByRole('button', { name: /setup.balance.*LITERAL/ }).click();
  await page.getByLabel('Parameter 1: value', { exact: true }).fill('200');
  await page.getByRole('button', { name: 'Apply rule' }).click();
  await expect(page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false })).not.toBeChecked();
  await expect(page.getByRole('button', { name: 'Save reviewed specification' })).toBeDisabled();
});

test('shared catalog drives search, typed parameters and unavailable dependency explanations', async ({ page }) => {
  await install(page);
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByRole('button', { name: /setup.balance.*LITERAL/ }).click();
  const generator = page.getByRole('textbox', { name: 'Generator', exact: true });
  await generator.fill('VISA');
  await page.getByRole('option', { name: /CREDIT_CARD_VISA/ }).click();
  await expect(page.getByRole('textbox', { name: 'Value type', exact: true })).toHaveValue('string');
  await expect(page.getByText('Luhn-valid synthetic Visa number')).toBeVisible();
  await generator.fill('IBAN');
  await page.getByRole('option', { name: /IBAN/ }).click();
  await page.getByLabel('Parameter 1: country DE|GB|NL', { exact: true }).fill('GB');
  await page.getByLabel('Parameter 2: COMPACT|SPACED', { exact: true }).fill('SPACED');
  await generator.fill('API');
  // Mantine marks disabled combobox divs with data-combobox-disabled, not native disabled.
  await expect(page.getByRole('option', { name: /API.*unavailable here/ })).toHaveAttribute('data-combobox-disabled', 'true');
  await generator.press('Enter');
  await page.keyboard.press('Escape');
  await generator.press('Tab'); // Search text resets to the selected item on blur.
  await expect(generator).toHaveValue('IBAN · Finance');
  await page.getByText('Generators requiring another workflow', { exact: true }).click();
  await expect(page.getByText(/Requires an approved API flow; unavailable/)).toBeVisible();
});

test('small screens do not overflow and read-only users cannot save', async ({ page }) => {
  await page.setViewportSize({ width: 820, height: 1000 });
  await install(page, { readOnly: true });
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByLabel('I reviewed the fields, assumptions and checks.', { exact: false }).check();
  await expect(page.getByRole('button', { name: 'Save reviewed specification' })).toBeDisabled();
  expect(await page.locator('body').evaluate(e => e.scrollWidth <= window.innerWidth + 1)).toBeTruthy();
});

test('expanded presets and algorithms remain searchable and explicitly distinguished', async ({ page }) => {
  await install(page);
  await page.getByRole('button', { name: 'Try banking example' }).click();
  await page.getByRole('button', { name: /setup.balance.*LITERAL/ }).click();
  const generator = page.getByRole('textbox', { name: 'Generator', exact: true });
  await generator.fill('loan');
  await page.getByRole('option', { name: /LOAN_STATUS/ }).click();
  await expect(page.getByText('Reusable vocabulary preset', { exact: true })).toBeVisible();
  await page.getByLabel('Parameter 1: override values separated by |', { exact: true }).fill('APPROVED|DECLINED');
  await expect(page.getByText(/1 vocabulary presets/)).toBeVisible();
  await generator.fill('binomial');
  await page.getByRole('option', { name: /BINOMIAL/ }).click();
  await expect(page.getByText('Reusable vocabulary preset', { exact: true })).not.toBeVisible();
  await expect(page.getByLabel('Parameter 1: trials (10)', { exact: true })).toHaveValue('');
  await page.getByRole('textbox', { name: 'Value type', exact: true }).click();
  await page.getByRole('option', { name: 'integer', exact: true }).click();
  await page.getByLabel('Parameter 1: trials (10)', { exact: true }).fill('20');
  await page.getByLabel('Parameter 2: probability (0.5)', { exact: true }).fill('0.25');
  await page.getByRole('button', { name: 'Apply rule' }).click();
  await expect(page.getByRole('button', { name: /setup.balance.*BINOMIAL/ })).toBeVisible();
});
