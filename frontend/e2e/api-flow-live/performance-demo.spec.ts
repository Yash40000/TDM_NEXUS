import { expect, test } from '@playwright/test';

test('performance demo installs from UI and exposes all roles without launching a model', async ({ page }, testInfo) => {
  test.skip(process.env.FORGETDM_RUN_LIVE_PERFORMANCE_DEMO !== 'true', 'Explicit local demo installation opt-in required');
  const errors: string[] = [];
  page.on('pageerror', error => { errors.push(error.message); console.error('Browser runtime:', error.message); });
  const login = await page.request.post('/api/auth/login', { data: { username: process.env.FORGETDM_E2E_USERNAME || 'admin', password: process.env.FORGETDM_E2E_PASSWORD } });
  expect(login.status()).toBe(200);
  await page.setViewportSize({ width: 1580, height: 980 });
  await page.goto('/agent-studio');
  await expect(page.getByRole('button', { name: 'Performance demo', exact: true })).toBeVisible({ timeout: 30_000 });
  await page.getByRole('button', { name: 'Performance demo', exact: true }).click();
  const heading = page.getByRole('heading', { name: /Performance testing - six-agent safety and evidence demo/ });
  await expect(heading).toBeVisible();
  await page.getByRole('button', { name: 'Fit workflow canvas', exact: true }).click();
  const canvas = page.getByRole('region', { name: 'Visual flow builder', exact: true }).first();
  await expect(canvas.locator('.react-flow__node')).toHaveCount(16); // 8 steps, 6 models, start/output.
  for (const role of ['manager', 'planner', 'safety', 'plan_check', 'smoke', 'analyst', 'validator', 'reporter']) {
    await expect(canvas.locator(`.react-flow__node[data-id="${role}"]`)).toBeVisible();
  }
  await page.screenshot({ path: testInfo.outputPath('performance-six-agent-canvas.png') });
  await canvas.getByRole('button', { name: 'Inspect node Plan accepted? (max 3 rounds)', exact: true }).click();
  const loopEditor = page.getByRole('dialog', { name: 'Repeat until', exact: true });
  await expect(loopEditor.getByLabel('Maximum body executions')).toHaveValue('3');
  await expect(loopEditor.getByText('Feedback for the next round (optional text)', { exact: true })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(loopEditor).not.toBeVisible();
  await page.getByRole('button', { name: 'Run / Test', exact: true }).first().click();
  const launch = page.getByRole('dialog', { name: 'Run agent workflow', exact: true });
  await expect(launch).toBeVisible();
  await expect(launch.getByRole('textbox', { name: 'Request', exact: true })).toHaveValue(/local fictional bank smoke test/);
  await expect(launch.getByRole('textbox', { name: 'Profile', exact: true })).toHaveValue('FIXTURE_SMOKE');
  await expect(launch.locator('input[type="password"]')).toHaveCount(1); // Admin testing reuses one provider key across all six roles.
  expect(errors).toEqual([]);
  // Do not submit, access a user's key, or contact a hosted model.
  await page.request.post('/api/auth/logout');
});
