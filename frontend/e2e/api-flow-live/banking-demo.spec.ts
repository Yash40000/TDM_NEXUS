import { test, expect, type APIRequestContext } from '@playwright/test';
import { randomUUID } from 'node:crypto';

test('keeps real banking API creation and mining demos with linked output in the tool', async ({ page }, testInfo) => {
  test.skip(process.env.FORGETDM_RUN_LIVE_API_DEMO !== 'true', 'Explicit live-demo opt-in required.');
  const password = process.env.FORGETDM_E2E_PASSWORD;
  expect(password, 'Set the local test account password in FORGETDM_E2E_PASSWORD; it is not written to traces.').toBeTruthy();
  const api = page.request;
  const login = await api.post('/api/auth/login', { data: { username: process.env.FORGETDM_E2E_USERNAME || 'admin', password } });
  expect(login.status(), 'The configured test account must be able to sign in.').toBe(200);
  const installed = await api.post('/api/api-flows/demo', { data: {} });
  expect(installed.status(), await installed.text()).toBe(200);
  const { flows } = await installed.json();
  const proof: Record<string, unknown>[] = [];
  for (const kind of ['GENERATE', 'MINE']) {
    const flow = flows.find((item: { kind: string }) => item.kind === kind);
    expect(flow.definition.connectionId).toBe('banking-demo');
    expect(flow.status).toBe('PUBLISHED');
    const count = kind === 'GENERATE' ? 3 : 50;
    const inputs = kind === 'MINE' ? { ...flow.definition.inputs, since: new Date(Date.now() - 7 * 86_400_000).toISOString() } : flow.definition.inputs;
    const requested = await api.post(`/api/api-flows/${flow.id}/runs`, { data: { count, inputs, clientRequestId: `live-demo-${randomUUID()}` } });
    expect(requested.status(), await requested.text()).toBe(200);
    const initial = await requested.json();
    expect(initial.status).toBe('PENDING_APPROVAL');
    const approved = await api.post(`/api/api-flows/runs/${initial.id}/approve`, { data: {} });
    expect(approved.status(), await approved.text()).toBe(200);
    expect((await approved.json()).status).toBe('APPROVED');
    const launch = await api.post(`/api/api-flows/runs/${initial.id}/launch`, { data: {} });
    expect(launch.status(), await launch.text()).toBe(200);
    const result = await completed(api, initial.id);
    expect(result.status, result.message).toBe('COMPLETED');
    expect(result.completedRecords).toBe(count);
    expect(result.rows).toHaveLength(count);
    expect(new Set(result.rows.map((row: { cardId: string }) => row.cardId)).size).toBe(count);
    for (const row of result.rows) {
      expect(row.customerId).toMatch(/^DEMO-CUS-/);
      expect(row.accountId).toMatch(/^DEMO-ACC-/);
      expect(row.cardId).toMatch(/^DEMO-CARD-/);
      expect(row.status).toBe(kind === 'MINE' ? 'FAILED' : 'ACTIVE');
      if (kind === 'MINE') expect(Date.parse(row.createdAt)).toBeGreaterThanOrEqual(Date.parse(inputs.since));
    }
    expect(result.steps.every((step: { status: string }) => step.status === 'PASSED')).toBe(true);
    expect(result.steps.length).toBe(kind === 'MINE' ? 53 : 12);
    for (const format of ['csv', 'json', 'xlsx']) {
      const output = await api.get(`/api/api-flows/runs/${initial.id}/download?format=${format}`);
      expect(output.status()).toBe(200);
      expect(output.headers()['cache-control']).toBe('no-store');
      const bytes = await output.body();
      expect(bytes.length).toBeGreaterThan(100);
      if (format === 'xlsx') expect(bytes.subarray(0, 2).toString()).toBe('PK');
      if (format === 'json') expect(JSON.parse(bytes.toString())).toHaveLength(count);
    }
    // A duplicate launch must return the same terminal run, not issue more application calls.
    const replay = await api.post(`/api/api-flows/runs/${initial.id}/launch`, { data: {} });
    expect((await replay.json()).steps).toHaveLength(result.steps.length);
    await page.goto(`/flow-studio?flowId=${flow.id}`);
    await expect(page.getByRole('heading', { name: flow.name, exact: true })).toBeVisible();
    await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
    await page.getByRole('button', { name: `Open run ${initial.id}`, exact: true }).click();
    await page.getByRole('tab', { name: `Output preview (${count})`, exact: true }).click();
    await expect(page.getByRole('cell', { name: result.rows[0].cardId, exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Download XLSX', exact: true })).toBeVisible();
    await page.screenshot({ path: testInfo.outputPath(`${kind.toLowerCase()}-live-output.png`), fullPage: true });
    await page.reload();
    await page.getByRole('tab', { name: 'Runs & output', exact: true }).click();
    await expect(page.getByRole('button', { name: `Open run ${initial.id}`, exact: true })).toBeVisible();
    proof.push({ flowId: flow.id, runId: initial.id, name: flow.name, kind, count, evidenceEvents: result.steps.length, status: result.status });
  }
  await testInfo.attach('saved-demo-run-ids', { body: JSON.stringify(proof, null, 2), contentType: 'application/json' });
  console.log('SAVED_BANKING_DEMOS', JSON.stringify(proof));
});

async function completed(api: APIRequestContext, id: string) {
  type Result = { status: string; message: string; completedRecords: number; rows: Array<{ customerId: string; accountId: string; cardId: string; status: string; createdAt: string }>; steps: Array<{ status: string }> };
  const readResult = async (): Promise<Result> => {
    const response = await api.get(`/api/api-flows/runs/${id}`);
    expect(response.status()).toBe(200);
    return response.json();
  };
  await expect.poll(async () => {
    const result = await readResult();
    return result.status !== 'RUNNING';
  }, { timeout: 90_000, intervals: [300, 600, 1000] }).toBe(true);
  return readResult();
}
