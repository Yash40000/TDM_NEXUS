import { expect, test } from '@playwright/test';

test('fictional lifecycle transaction shows posted evidence and can continue the same policy', async ({ page }, testInfo) => {
  const vehicle = (n: number) => ({ id: `PU-DEMO-${n}`, vin: `1HGCM82633A00000${n}`, type: 'POWER_UNIT', eligible: true });
  const before = { number: 'NLI-1-DEMO', predecessor: null, status: 'DRAFT', pattern: 'STANDARD',
    termStart: '2026-01-01', termEnd: '2027-01-01', vehicles: [], feeBalance: 0 };
  const after = { ...before, status: 'ACTIVE', vehicles: [vehicle(1), vehicle(2)], feeBalance: 720 };
  const entry = { id: 'TX-1', policyNumber: 'NLI-1-DEMO', transaction: 'AQ upload',
    effectiveDate: '2026-01-01', processedDate: '2026-01-01', attributedTerm: '2026 term',
    amount: 720, explanation: 'Eligible power units create full-term charges' };
  const prepared = { id: 'run-1', scenarioCode: '1', parentRunId: null, status: 'PREPARED',
    createdAt: '2026-11-14T12:00:00Z', executedAt: null, before, after: null,
    ledger: [], invoices: [], checks: [] };
  const completed = { ...prepared, status: 'COMPLETED', after, ledger: [entry],
    executedAt: '2026-11-14T12:01:00Z', invoices: [{ id: 'INV-1', kind: 'INVOICE',
      dueDate: '2026-01-15', amount: 720, installment: 1, installmentCount: 1 }],
    checks: [{ label: 'Power-unit count', passed: true, evidence: '0 → 2; expected 2' }] };
  const continuation = { ...prepared, id: 'run-2', scenarioCode: '2', parentRunId: 'run-1',
    before: after, ledger: [entry] };
  let current: typeof prepared | typeof completed | typeof continuation = prepared;
  await page.route('**/api/**', async route => {
    const { pathname } = new URL(route.request().url());
    const respond = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (pathname === '/api/auth/me') return respond({ authenticated: true, user: {
      userId: 1, username: 'admin', roles: ['ADMIN'], permissions: ['admin.all', 'provision.read'] } });
    if (pathname.endsWith('/lifecycle/scenarios')) return respond({ installed: true,
      rules: { annualPowerUnitFee: 360, term: '2026-01-01 to 2027-01-01',
        proration: 'Calendar days remaining / term days', status: 'Fictional illustrative rules' },
      followUps: { '1': ['2'] }, scenarios: [
        { code: '1', sequence: '1', family: 'Current term', transactionType: 'AQ upload',
          title: 'AQ upload with eligible power units', validation: 'Initial policy and fee creation',
          prerequisite: 'New eligible policy', operation: 'UPLOAD', startingUnits: 0,
          unitChange: 2, effectiveDay: 0, processedDay: 0 },
        { code: '2', sequence: '2', family: 'Policy change', transactionType: 'Add vehicle',
          title: 'Add 1 vehicle mid-term', validation: 'Prorated additional fee',
          prerequisite: 'Active policy', operation: 'ADD', startingUnits: 1,
          unitChange: 1, effectiveDay: 183, processedDay: 183 }
      ] });
    if (pathname.endsWith('/lifecycle/runs') && route.request().method() === 'GET') return respond([]);
    if (pathname.endsWith('/lifecycle/runs') && route.request().method() === 'POST') {
      current = prepared; return respond(current);
    }
    if (pathname.endsWith('/run-1/execute')) { current = completed; return respond(current); }
    if (pathname.endsWith('/run-1/continue')) { current = continuation; return respond(current); }
    if (pathname.endsWith('/run-1') || pathname.endsWith('/run-2')) return respond(current);
    return respond({});
  });
  await page.goto('/insurance-sim/lifecycle');
  await expect(page.getByRole('heading', { name: 'Policy lifecycle' })).toBeVisible();
  await page.getByRole('button', { name: 'Prepare policy' }).click();
  await expect(page.getByText('NLI-1-DEMO')).toBeVisible();
  await page.getByRole('button', { name: 'Execute transaction' }).click();
  await expect(page.getByText('+$720.00').first()).toBeVisible();
  await expect(page.getByText('1/1 passed')).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('insurance-lifecycle.png'), fullPage: true });
  await page.getByRole('button', { name: /#2 · Add 1 vehicle mid-term/ }).click();
  await expect(page.getByText('follows run-1')).toBeVisible();
  await expect(page.getByText('Prorated additional fee').first()).toBeVisible();
});
