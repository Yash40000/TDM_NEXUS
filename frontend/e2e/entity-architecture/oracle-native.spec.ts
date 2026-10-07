import { test, expect, type Page } from '@playwright/test';

const ready = {
  sourceId: 1, sourceName: 'Oracle 19c lab', sourceEligible: true, executionEnabled: false,
  inventory: { majorVersion: 19, databaseName: 'PROD', currentScn: '9007199254740995', cdb: 'YES' },
  checks: [{ code: 'VERSION', status: 'PASS', detail: 'Oracle 19c' }, { code: 'EXECUTION', status: 'BLOCKED', detail: 'Native execution is unavailable.' }]
};
async function mockApp(page: Page, reader = false) {
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    let body: unknown = [];
    if (path === '/api/auth/me') body = { authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: reader ? ['virtualization.read'] : ['admin.all'], groups: [], admin: !reader } };
    if (path === '/api/datasources') body = [
      { id: 1, name: 'Oracle 19c lab', kind: 'ORACLE', role: 'SOURCE' },
      { id: 2, name: 'Oracle XE local', kind: 'ORACLE', role: 'SOURCE' },
      { id: 3, name: 'PostgreSQL', kind: 'POSTGRES', role: 'SOURCE' }
    ];
    if (['/api/virtualization/pool', '/api/virtualization/zfs', '/api/virtualization/docker'].includes(path)) body = {};
    if (path.endsWith('/sources/1/inspect')) body = ready;
    if (path.endsWith('/sources/2/inspect')) body = { ...ready, sourceId: 2, sourceName: 'Oracle XE local', sourceEligible: false,
      inventory: { majorVersion: 11 }, checks: [{ code: 'VERSION', status: 'BLOCKED', detail: 'Oracle 11 is not qualified.' }] };
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.goto('/virtualization');
  await page.getByRole('tab', { name: 'Oracle native', exact: true }).click();
}
async function choose(page: Page, name: string) {
  await page.getByRole('button', { name: /^(Choose Oracle source|Oracle source:)/ }).click();
  await page.getByRole('dialog').getByPlaceholder('Search…').fill(name);
  await page.getByRole('dialog').getByRole('button', { name: new RegExp(name) }).click();
}

test('source inspection is explicit and Oracle XE cannot produce a native plan', async ({ page }) => {
  let inspected = 0;
  await mockApp(page);
  page.on('request', request => { if (request.url().endsWith('/inspect')) inspected++; });
  await expect(page.getByText('Planning only · not executable')).toBeVisible();
  await choose(page, 'Oracle XE local'); expect(inspected).toBe(0);
  await page.getByRole('button', { name: 'Inspect source readiness' }).click();
  await expect(page.getByText('Oracle 11 is not qualified.')).toBeVisible();
  await expect(page.getByText('Source blocked', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Prepare DBA-review plan' })).toHaveCount(0);
  expect(inspected).toBe(1);
});

test('plan requires full scope consent, preserves SCNs and invalidates on edits', async ({ page }) => {
  await mockApp(page);
  let submitted: Record<string, unknown> | undefined;
  await page.route('**/api/virtualization/oracle-native/plans', async route => {
    submitted = route.request().postDataJSON();
    await route.fulfill({ json: { mode: 'ORACLE_RMAN_ZFS', status: 'DBA_REVIEW_REQUIRED', executionEnabled: false,
      readiness: ready, parameters: { untilScnExclusive: submitted?.untilScn },
      artifacts: [{ name: 'duplicate-review.rman', content: "DUPLICATE DATABASE 'PROD' DBID 123 TO 'STAGE1' NOOPEN;" }],
      steps: ['Inspect backups before recovery.'], executionBlockers: ['No native executor is installed.'] } });
  });
  await choose(page, 'Oracle 19c lab'); await page.getByRole('button', { name: 'Inspect source readiness' }).click();
  const fields = {
    'Dedicated Linux staging host': 'oracle-stage.example.test', 'New staging database name': 'STAGE1',
    'Dedicated staging mount path': '/scenara/oracle/demo', 'Dedicated child ZFS dataset': 'tank/scenara/oracle-demo',
    'Read-only backup directory': '/backup/native', 'Oracle 19c home on staging host': '/u01/oracle/home',
    'Recovery stop SCN (exclusive)': '9007199254740993'
  };
  for (const [label, value] of Object.entries(fields)) await page.getByLabel(label, { exact: true }).fill(value);
  const build = page.getByRole('button', { name: 'Prepare DBA-review plan' }); await expect(build).toBeDisabled();
  await page.getByRole('checkbox', { name: /I confirm this plan covers/ }).check(); await build.click();
  await expect(page.getByText('DBA-review plan · no execution performed', { exact: true })).toBeVisible();
  expect(submitted?.wholeDatabaseAcknowledged).toBe(true); expect(submitted?.untilScn).toBe('9007199254740993');
  expect(submitted?.dataSourceId).toBe(1);
  const download = page.waitForEvent('download'); await page.getByRole('button', { name: 'Download plan', exact: true }).click();
  expect((await download).suggestedFilename()).toBe('tdm-nexus-oracle-native-plan.json');
  await expect(page.getByRole('button', { name: /^(Run|Execute|Provision)/ })).toHaveCount(0);
  await page.getByLabel('Dedicated staging mount path').fill('/scenara/oracle/another');
  await expect(page.getByRole('button', { name: 'Download plan', exact: true })).toHaveCount(0);
  await choose(page, 'Oracle XE local');
  await expect(page.getByText('Source eligible · execution unverified')).toHaveCount(0);
  await expect(build).toHaveCount(0);
});

test('read-only users cannot inspect or prepare native plans', async ({ page }) => {
  await mockApp(page, true);
  await expect(page.getByText('Virtualization management permission is required to inspect a source or prepare a plan.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Inspect source readiness' })).toHaveCount(0);
});

test('inspection failures are dismissible and do not enable the plan', async ({ page }) => {
  await mockApp(page);
  await page.route('**/api/virtualization/oracle-native/sources/1/inspect', route => route.fulfill({ status: 400, json: { message: 'Metadata unavailable' } }));
  await choose(page, 'Oracle 19c lab'); await page.getByRole('button', { name: 'Inspect source readiness' }).click();
  const alert = page.getByRole('alert').filter({ hasText: 'Action could not complete' }); await expect(alert).toBeVisible();
  await alert.getByRole('button').click(); await expect(alert).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Prepare DBA-review plan' })).toHaveCount(0);
});

test('late inspection for previous source cannot enable the new source', async ({ page }) => {
  await mockApp(page);
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/api/virtualization/oracle-native/sources/1/inspect', async route => {
    await held; await route.fulfill({ json: ready });
  });
  await choose(page, 'Oracle 19c lab');
  const sent = page.waitForRequest('**/api/virtualization/oracle-native/sources/1/inspect');
  await page.getByRole('button', { name: 'Inspect source readiness' }).click(); await sent;
  await choose(page, 'Oracle XE local');
  const response = page.waitForResponse('**/api/virtualization/oracle-native/sources/1/inspect'); release(); await response;
  await expect(page.getByRole('button', { name: 'Oracle source: Oracle XE local' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Prepare DBA-review plan' })).toHaveCount(0);
});
