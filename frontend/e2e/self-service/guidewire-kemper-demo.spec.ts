import { expect, test } from '@playwright/test';

test('fictional KCC case exposes the provisioned Policy and Claims data states', async ({ page }) => {
  const fixture = {
    caseCode: 'KEMPER_KCC_CHECK', scope: 'SOURCE', present: true,
    customer: { customer_id: 'C-IL-4001', full_name: 'Fictional Insured' },
    policy: { policy_number: 'P-IL-4001', status: 'ACTIVE', insurer_name: 'Kemper Financial Indemnity Company', program_name: 'Essential', offering_name: 'Basic' },
    drivers: [{ driver_id: 'D-IL-4001', full_name: 'Fictional Insured', license_number: 'IL-DEMO-4001' }],
    vehicles: [{ vehicle_id: 'V-IL-4001', vin: '1HGBH41JXMN109004', model: 'Fictional sedan' }],
    coverages: [{ coverage_id: 'CV-IL-4001-CE', coverage_code: 'CUSTOM_EQUIPMENT', coverage_name: 'Custom or Additional Equipment', limit_description: '5000' }],
    billingAccounts: [], invoices: [], payments: [],
    claims: [{ claim_number: 'CL-IL-4001', status: 'OPEN', claimant_name: 'Fictional Insured' }],
    exposures: [{ exposure_id: 'EX-IL-4001', vehicle_id: 'V-IL-4001', exposure_type: 'VEHICLE_DAMAGE', reserve_amount: 7500, status: 'OPEN' }],
    checks: [{ check_id: 'CHK-IL-4001-P', exposure_id: 'EX-IL-4001', amount: 2500, status: 'ISSUED', check_type: 'MANUAL', payment_stage: 'PARTIAL', bank_name: 'Fictional Claims Bank', routing_number: '071923284', frn: '70-2328/719 IL' }],
    checkEvents: [{ event_id: 'EV-1', check_id: 'CHK-IL-4001-P', sequence_no: 1, status: 'AWAITING_SUBMISSION', event_note: 'Finish reached' },
      { event_id: 'EV-2', check_id: 'CHK-IL-4001-P', sequence_no: 2, status: 'ISSUED', event_note: 'Post-escalation state' }],
    formRequests: [{ request_id: 'FORM-IL-4001', check_id: 'CHK-IL-4001-P', step_number: 3, form_code: 'CHECK_DETAIL_FORM', status: 'REQUESTED' }],
    escalations: [{ job_id: 'ESC-IL-4001', claim_number: 'CL-IL-4001', status: 'COMPLETED', result_code: 'CHECK_ISSUED' }],
  };
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    const respond = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return respond({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all', 'provision.read'], groups: [] } });
    if (path === '/api/demo/guidewire/manifest') return respond({ installed: true });
    if (path === '/api/demo/guidewire/cases/KEMPER_KCC_CHECK') return respond(fixture);
    if (path.startsWith('/api/demo/guidewire/cases/')) return respond({ present: false, scope: 'SOURCE' });
    return respond({});
  });
  await page.goto('/insurance-sim?case=KEMPER_KCC_CHECK&scope=SOURCE&app=policy');
  await expect(page.getByText('Policy General')).toBeVisible();
  await expect(page.getByText('Kemper Financial Indemnity Company')).toBeVisible();
  await expect(page.getByText('Custom or Additional Equipment')).toBeVisible();
  await expect(page.getByText('1HGBH41JXMN109004')).toBeVisible();
  await page.getByRole('button', { name: 'Claims', exact: true }).click();
  await expect(page.getByText('Recorded check states')).toBeVisible();
  await expect(page.getByText('AWAITING_SUBMISSION')).toBeVisible();
  await expect(page.getByText('Form requests')).toBeVisible();
  await expect(page.getByText('Financial escalation')).toBeVisible();
  await expect(page.getByText('Fictional Claims Bank')).toBeVisible();
});
