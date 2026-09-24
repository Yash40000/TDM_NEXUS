import { expect, test, type Page } from '@playwright/test';

const BASE = '/api/self-service/test-studio';
const definition = () => ({ schemaVersion: 1, name: 'Banking withdrawal decisions', source: { name: 'withdrawals.feature', kind: 'GHERKIN', text: 'Feature: Withdrawals\n Scenario: Allowed\n  Given balance 1000\n  When withdraw 200\n  Then balance 800', sha256: 'source-hash' }, questions: [], cases: [{ id: 'TC-1', title: 'Withdraw 200', level: 'SYSTEM', objectives: ['FUNCTIONAL'], polarity: 'POSITIVE', purposes: ['REGRESSION'], priority: 'MEDIUM', reviewStatus: 'DRAFT', tags: ['@regression'], sourceLines: [2], questions: [], dataNeeds: '', dataSpecId: '', steps: [{ kind: 'CONTEXT', text: 'balance 1000', line: 3 }, { kind: 'ACTION', text: 'withdraw 200', line: 4 }, { kind: 'OUTCOME', text: 'balance 800', line: 5 }] }] });
async function install(page: Page, readOnly = false) {
  const versions: any[] = []; const runs: any[] = []; const analyses: any[] = [];
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname; const method = route.request().method();
    const reply = (json: unknown, status = 200) => route.fulfill({ json, status });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', displayName: 'Tester', roles: [], permissions: readOnly ? ['provision.read'] : ['admin.all'] } });
    if (path === '/api/self-service/data-specs/models') return reply({ models: [{ providerId: 'groq', model: 'configured', label: 'Configured provider', mode: 'HOSTED', available: true }] });
    if (path === '/api/self-service/data-specs') return reply([{ id: 'spec-1', name: 'Active account data', plan: { count: 50 } }]);
    if (path === BASE && method === 'GET') return reply(versions.length ? [versions.at(-1)] : []);
    if (path === `${BASE}/import`) return reply(definition());
    if (path === `${BASE}/analyze`) { analyses.push(route.request().postDataJSON()); return reply({ ...definition(), source: { ...definition().source, kind: 'DOCUMENT' } }); }
    if (path === BASE && method === 'POST') { const body = route.request().postDataJSON(); const saved = { id: `suite-${versions.length + 1}`, rootId: 'suite-1', version: versions.length + 1, fingerprint: 'saved', name: body.definition.name, definition: body.definition, createdAt: '2026-09-23T12:00:00Z' }; versions.push(saved); return reply(saved); }
    if (path.endsWith('/data-runs')) { runs.push(route.request().postDataJSON()); return reply({ runId: 'data-run-1', count: 10, data: [{ balance: 1000 }], testExecutionStatus: 'NOT_RUN' }); }
    if (path.endsWith('/evidence')) return reply(runs.length ? [{ data_run_id: 'data-run-1', created_at: '2026-09-23' }] : []);
    if (path.endsWith('/history')) return reply(versions);
    if (path.match(/\/test-studio\/suite-\d+$/)) return reply(versions.find(s => path.endsWith(s.id)));
    if (path === '/api/themes') return reply([]);
    return reply({});
  });
  await page.goto('/test-studio'); await expect(page.getByRole('heading', { name: 'Test Studio', exact: true })).toBeVisible();
  return { versions, runs, analyses };
}
test('BDD review, linked data, immutable saving and fixture generation remain distinct from execution', async ({ page }) => {
  const state = await install(page); const errors: string[] = []; page.on('pageerror', e => errors.push(e.message));
  await page.getByRole('button', { name: 'Try banking feature' }).click();
  await expect(page.getByLabel('Step 3', { exact: true })).toHaveValue('balance 800');
  await page.getByRole('tab', { name: 'Test data', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Generate JSON', exact: true })).toBeDisabled();
  await page.getByRole('textbox', { name: 'Linked reviewed data specification' }).click();
  await page.getByRole('option', { name: /Active account data/ }).click();
  await page.getByRole('tab', { name: 'Case design', exact: true }).click();
  await page.getByLabel('I reviewed this case', { exact: false }).check();
  await page.getByRole('button', { name: 'Save suite', exact: true }).click();
  await expect.poll(() => state.versions.length).toBe(1);
  await page.getByRole('tab', { name: 'Test data', exact: true }).click();
  await page.getByRole('button', { name: 'Generate JSON', exact: true }).click();
  await expect(page.getByText('Fixture generated; application test not run')).toBeVisible();
  expect(state.runs).toHaveLength(1); expect(state.runs[0].mode).toBe('REPEATABLE');
  await page.getByRole('tab', { name: 'Case design', exact: true }).click();
  await page.getByLabel('Step 2', { exact: true }).fill('withdraw 100');
  await expect(page.getByLabel('I reviewed this case', { exact: false })).not.toBeChecked();
  await page.getByRole('button', { name: 'Save revision', exact: true }).click();
  await expect.poll(() => state.versions.length).toBe(2);
  expect(state.versions[0].definition.cases[0].steps[1].text).toBe('withdraw 200');
  expect(errors).toEqual([]);
});
test('document proposals require provider consent and support manual fallback', async ({ page }) => {
  const state = await install(page); await page.getByRole('button', { name: 'New suite', exact: true }).click();
  await page.getByLabel('Suite name', { exact: true }).fill('BRD tests');
  await page.getByRole('textbox', { name: 'Input type', exact: true }).click();
  await page.getByRole('option', { name: /Business requirement/ }).click();
  await page.getByLabel('Business requirement text', { exact: true }).fill('Withdrawing 200 from an active account with 1000 leaves 800.');
  await page.getByRole('textbox', { name: 'Analysis model', exact: true }).click();
  await page.getByRole('option', { name: /Configured provider/ }).click();
  await expect(page.getByRole('button', { name: 'Propose test cases', exact: true })).toBeDisabled();
  await page.getByLabel('This document contains no credentials').check();
  await page.getByLabel('Allow this requirement to be sent', { exact: false }).check();
  await page.getByRole('button', { name: 'Propose test cases', exact: true }).click();
  await expect.poll(() => state.analyses.length).toBe(1); expect(state.analyses[0].hostedConsent).toBe(true);
  await expect(page.getByLabel('I reviewed this case', { exact: false })).not.toBeChecked();
});
test('coverage distinguishes classifications from runnable capabilities and source is visible', async ({ page }) => {
  await install(page); await page.getByRole('button', { name: 'Try banking feature' }).click();
  await page.getByRole('tab', { name: 'Source', exact: true }).click();
  await expect(page.getByText('Feature: Withdrawals', { exact: false })).toBeVisible();
  await page.getByRole('tab', { name: 'Coverage & readiness', exact: true }).click();
  await expect(page.getByText('performance', { exact: true })).toBeVisible();
  await expect(page.getByText('Not assessed', { exact: true }).first()).toBeVisible();
  await expect(page.getByText('All application execution is currently unconfigured.', { exact: false })).toBeVisible();
  await page.screenshot({ path: 'test-results/test-studio-coverage.png', fullPage: true });
});
test('read-only users cannot import or create suites', async ({ page }) => {
  await install(page, true);
  await expect(page.getByRole('button', { name: 'New suite', exact: true })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Try banking feature', exact: true })).toBeDisabled();
});
