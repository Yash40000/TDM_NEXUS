import { expect, test, type Page, type Route } from '@playwright/test';
import type {
  RequirementCreateRequest,
  RequirementDetail,
  RequirementFulfillment,
  RequirementManifest,
  RequirementQuestion,
  RequirementRevision
} from '../../src/features/self-service/requirement-types';

const REQUIREMENTS = '/api/agent/requirements';
const PERMISSIONS = ['provision.read', 'provision.run', 'provision.approve', 'assistant.use', 'query.run'];

test('turns a manual requirement into an explicit approved contract without execution', async ({ page }) => {
  const api = await installRequirementApi(page);

  await page.goto('/self-service');

  await expect(page.getByRole('tab', { name: 'Start from requirement' })).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByRole('heading', { name: 'Describe the test data you need' })).toBeVisible();
  await page.getByLabel('Requirement title').fill('Card replacement keeps customer state consistent');
  await page.getByLabel('Epic / story description').fill('A customer can replace an active card while account and card lifecycle state remain consistent.');
  await page.getByLabel('Acceptance criteria').fill('The old card becomes blocked\nThe replacement card is active\nAccount ownership remains unchanged');
  await page.getByLabel('Requested output').fill('25 generated customer roots in the QA payments database, with the exact tables documented.');
  await page.getByRole('button', { name: 'Analyze requirement' }).click();

  await expect.poll(() => api.analyzeBody).toEqual({
    aiProvider: 'deterministic',
    hostedEgressApproved: false
  });

  await expect(page.getByText('Needs your answer')).toBeVisible();
  await expect(page.getByText('Actual revision: deterministic compiler')).toBeVisible();
  await expect(page.getByText('1 required', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Answer 1 required question' })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Clarification permission required' })).toHaveCount(0);
  await page.getByLabel('Which QA database should receive the generated records?').fill('qa_tdm/payments');
  await page.getByRole('button', { name: 'Compile clarification' }).click();

  await expect.poll(() => api.clarifyBody).toMatchObject({
    expectedRevisionNo: 2,
    answers: [{ questionId: 'q-destination', answer: 'qa_tdm/payments' }],
    aiProvider: 'deterministic',
    hostedEgressApproved: false
  });
  await page.getByRole('button', { name: /What you will receive/ }).click();
  await expect(page.locator('.reqx-manifest').getByText('What you will receive', { exact: true })).toBeVisible();
  await expect(page.getByText('qa_tdm', { exact: true })).toBeVisible();
  await expect(page.getByText('payments', { exact: true })).toBeVisible();
  await expect(page.getByText(/customer_seed/)).toBeVisible();
  await expect(page.getByText(/customerId/)).toBeVisible();
  await expect(page.getByText('25', { exact: true }).first()).toBeVisible();

  await page.getByRole('button', { name: 'Review Fingerprint & approval' }).click();
  await expect(page.getByText('Immutable revision history')).toBeVisible();
  await expect(page.getByText(/Revision 3/).first()).toBeVisible();
  await expect(page.getByText(/Approval does not read data/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Reject' })).toBeVisible();
  await page.getByRole('button', { name: 'Approve frozen contract' }).click();

  await expect.poll(() => api.approveBody).toEqual({ expectedRevisionNo: 3 });
  await expect(page.getByText('Approved', { exact: true }).first()).toBeVisible();

  await page.getByLabel('Correction or feedback').fill('The entity match and root-count semantics are correct.');
  await page.getByRole('button', { name: 'Submit for steward review' }).click();
  await expect.poll(() => api.feedbackBody).toMatchObject({
    rating: 5,
    comment: 'The entity match and root-count semantics are correct.'
  });

  expect(api.writes).toEqual([
    `POST ${REQUIREMENTS}`,
    `POST ${REQUIREMENTS}/701/analyze`,
    `POST ${REQUIREMENTS}/701/clarify`,
    `POST ${REQUIREMENTS}/701/approve`,
    `POST ${REQUIREMENTS}/701/feedback`
  ]);
  expect(api.writes.some((write) => /fulfill|execute|launch|provision|\/run(?:\s|$)/i.test(write))).toBe(false);
});

test('requires explicit hosted-test egress consent and reports the analysis actually used', async ({ page }) => {
  const api = await installRequirementApi(page);

  await page.goto('/self-service');
  await page.getByLabel('Requirement title').fill('Synthetic checkout decline test');
  await page.getByLabel('Epic / story description').fill('Create synthetic test cases for a checkout decline without using customer data.');
  await page.getByRole('textbox', { name: 'Analysis method', exact: true }).click();
  await page.getByRole('option', { name: /Groq hosted test/ }).click();

  await expect(page.getByText('Testing-only hosted AI')).toBeVisible();
  await expect(page.getByText(/For this one analysis, TDM Nexus sends the requirement title, description, acceptance criteria, requested output, and any clarification answers outside TDM Nexus/)).toBeVisible();
  await expect(page.getByText(/Database rows and connection credentials are not sent/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Analyze requirement' })).toBeDisabled();
  await page.getByLabel(/I confirm this requirement contains no credentials/).check();
  await expect(page.getByRole('button', { name: 'Analyze requirement' })).toBeEnabled();
  await page.getByLabel('Requested output').fill('A managed JSON artifact containing only synthetic values.');
  await expect(page.getByLabel(/I confirm this requirement contains no credentials/)).not.toBeChecked();
  await expect(page.getByRole('button', { name: 'Analyze requirement' })).toBeDisabled();
  await page.getByLabel(/I confirm this requirement contains no credentials/).check();
  await page.getByRole('button', { name: 'Analyze requirement' }).click();

  await expect.poll(() => api.analyzeBody).toEqual({
    aiProvider: 'groq-test',
    aiModel: 'openai/gpt-oss-20b',
    hostedEgressApproved: true,
    expectedRevisionNo: 1,
    expectedSourceContentHash: 'source-content-hash-701'
  });
  await expect(page.getByText('Actual revision: hosted model-assisted')).toBeVisible();
  await expect(page.getByText(/Groq hosted test using openai\/gpt-oss-20b/)).toBeVisible();
  await expect(page.getByLabel(/I confirm this requirement contains no credentials/)).not.toBeChecked();
  await expect(page.getByRole('button', { name: 'Analyze new revision' })).toBeDisabled();
  await page.getByLabel(/I confirm this requirement contains no credentials/).check();
  await page.getByRole('button', { name: 'Analyze new revision' }).click();
  await expect.poll(() => api.analyzeBodies.length).toBe(2);
  await expect.poll(() => api.analyzeBodies[1]).toMatchObject({
    aiProvider: 'groq-test',
    hostedEgressApproved: true,
    expectedRevisionNo: 2,
    expectedSourceContentHash: 'source-content-hash-701'
  });
  await expect(page.getByText('Actual revision: hosted test selected, deterministic fallback used')).toBeVisible();
});

test('labels hosted re-consent separately from permission for Platform Admin clarification', async ({ page }) => {
  const api = await installRequirementApi(page, requirementDetail({
    id: 701,
    title: 'Hosted clarification consent',
    status: 'NEEDS_INPUT',
    revisionNo: 2,
    questions: [destinationQuestion()],
    canApprove: false
  }), {
    roles: ['ADMIN'],
    permissions: ['admin.all'],
    displayName: 'Platform Admin'
  });

  await page.goto('/self-service');
  await page.getByRole('button', { name: /Hosted clarification consent/ }).click();
  await page.getByRole('textbox', { name: 'Analysis method', exact: true }).click();
  await page.getByRole('option', { name: /Groq hosted test/ }).click();
  await page.getByLabel(/I confirm this requirement contains no credentials/).check();
  await page.getByLabel('Which QA database should receive the generated records?').fill('qa_tdm/payments');

  await expect(page.getByLabel(/I confirm this requirement contains no credentials/)).not.toBeChecked();
  await expect(page.getByRole('button', { name: 'Reconfirm hosted consent' })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Clarification permission required' })).toHaveCount(0);
  await expect(page.getByText(/Hosted consent is required again after any answer changes/)).toBeVisible();

  await page.getByLabel(/I confirm this requirement contains no credentials/).check();
  await expect(page.getByRole('button', { name: 'Compile clarification' })).toBeEnabled();
  await page.getByRole('button', { name: 'Compile clarification' }).click();
  await expect.poll(() => api.clarifyBody).toMatchObject({
    expectedRevisionNo: 2,
    answers: [{ questionId: 'q-destination', answer: 'qa_tdm/payments' }],
    aiProvider: 'groq-test',
    hostedEgressApproved: true
  });
});

test('allows clarification with assistant.use without requiring provision.run', async ({ page }) => {
  const api = await installRequirementApi(page, requirementDetail({
    id: 701,
    title: 'Assistant-only clarification',
    status: 'NEEDS_INPUT',
    revisionNo: 2,
    questions: [destinationQuestion()],
    canApprove: false
  }), {
    roles: ['REQUIREMENT_ANALYST'],
    permissions: ['assistant.use', 'provision.read'],
    displayName: 'Requirement Analyst'
  });

  await page.goto('/self-service');
  await page.getByRole('button', { name: /Assistant-only clarification/ }).click();
  await page.getByLabel('Which QA database should receive the generated records?').fill('qa_tdm/payments');

  await expect(page.getByRole('button', { name: 'Compile clarification' })).toBeEnabled();
  await expect(page.getByRole('button', { name: 'Clarification permission required' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Compile clarification' }).click();
  await expect.poll(() => api.clarifyBody).toMatchObject({
    expectedRevisionNo: 2,
    answers: [{ questionId: 'q-destination', answer: 'qa_tdm/payments' }],
    aiProvider: 'deterministic',
    hostedEgressApproved: false
  });
});

test('blocks unsupported XML and non-database DataScope delivery and hides unsafe source metadata', async ({ page }) => {
  const blocked = requirementDetail({
    id: 702,
    title: 'Imported customer subset for partner API',
    sourceType: 'API',
    status: 'READY_FOR_REVIEW',
    revisionNo: 4,
    questions: [],
    blocked: true,
    canApprove: false,
    createdBy: 'requester-user'
  });
  blocked.source = {
    type: 'API',
    provider: 'Azure DevOps',
    project: 'Customer Platform',
    externalId: 'CUS-492',
    externalUrl: 'javascript:alert(1)',
    sourceRevision: 'etag-8',
    contentHash: 'source-content-hash-702'
  };
  const api = await installRequirementApi(page, blocked);

  await page.goto('/self-service');
  await page.getByRole('button', { name: /Imported customer subset for partner API/ }).click();
  await page.getByRole('button', { name: 'Source and analysis settings' }).click();
  await page.getByRole('textbox', { name: 'Analysis method', exact: true }).click();
  await expect(page.getByRole('option', { name: /Groq hosted test/ })).toHaveAttribute('data-combobox-disabled', 'true');
  await page.keyboard.press('Escape');
  await expect(page.getByText('Unverified normalized snapshot: Azure DevOps / CUS-492', { exact: true })).toBeVisible();
  await expect(page.getByText('Api Unverified', { exact: true })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Open source reference' })).toHaveCount(0);
  await expect(page.getByLabel('Credential secret reference')).toHaveCount(0);

  await page.getByRole('button', { name: /What you will receive/ }).click();
  await expect(page.getByText(/XML.*not executable/i).first()).toBeVisible();
  await expect(page.getByText(/database target|database receivers/i).first()).toBeVisible();
  await expect(page.getByText('POST', { exact: true })).toBeVisible();
  await expect(page.getByText('[unsupported endpoint]', { exact: true })).toBeVisible();
  await expect(page.getByText(/customer-subset\.xml/).first()).toBeVisible();

  await page.getByRole('button', { name: 'Review Fingerprint & approval' }).click();
  await expect(page.getByText(/server-enforced maker-checker/i)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Approve frozen contract' })).toBeDisabled();
  await expect(page.getByText(/Approval authorizes the frozen contract/)).toBeVisible();
  expect(api.writes).toEqual([]);
});

test('compiles an approved Entity Architecture subset and exposes its spreadsheet download', async ({ page }) => {
  const api = await installRequirementApi(page, approvedExtractionRequirement());

  await page.goto('/self-service');
  await page.getByRole('button', { name: /Existing active-card customer subset/ }).click();
  await page.getByRole('button', { name: /What you will receive/ }).click();
  await expect(page.getByText('Contract complete', { exact: true })).toBeVisible();
  await expect(page.getByText(/XML.*not executable/i)).toHaveCount(0);
  await page.getByRole('button', { name: /Run & download/ }).click();

  await expect(page.getByRole('heading', { name: 'Extract and download the approved data' })).toBeVisible();
  await expect(page.getByText('Existing data only')).toBeVisible();
  await expect(page.getByText('Approved case scope')).toBeVisible();
  await expect(page.getByText('Customer 360', { exact: true })).toBeVisible();
  await expect(page.getByText('1,000', { exact: true }).first()).toBeVisible();
  await expect(page.getByText(/card.status/i)).toBeVisible();
  await expect(page.getByLabel(/generator/i)).toHaveCount(0);
  await expect(page.getByLabel(/masking/i)).toHaveCount(0);

  await page.getByRole('button', { name: 'Compile governed extraction plan' }).click();
  await expect.poll(() => api.fulfillmentCreateBody).toEqual({
    expectedRevisionNo: 5,
    dataRequirementId: 'DR-001'
  });
  await expect(page.getByRole('button', { name: 'Launch approved extraction' })).toBeVisible();
  await page.getByRole('button', { name: 'Launch approved extraction' }).click();

  await expect.poll(() => api.fulfillmentLaunchCount).toBe(1);
  await expect(page.getByText(/Extraction and output packaging completed/i)).toBeVisible();
  const download = page.getByRole('link', { name: 'Download' });
  await expect(download).toHaveAttribute('href', '/api/agent/requirements/703/fulfillments/7001/artifacts/9001/download');
  await expect(page.getByLabel('Requirement output artifacts').getByText('customer-360.xlsx', { exact: true })).toBeVisible();
});

test('retains a failed fulfillment and compiles a new immutable attempt', async ({ page }) => {
  const api = await installRequirementApi(page, approvedExtractionRequirement(), { launchStatus: 'FAILED' });

  await page.goto('/self-service');
  await page.getByRole('button', { name: /Existing active-card customer subset/ }).click();
  await page.getByRole('button', { name: /Run & download/ }).click();
  await page.getByRole('button', { name: 'Compile governed extraction plan' }).click();
  await page.getByRole('button', { name: 'Launch approved extraction' }).click();

  await expect(page.getByText('Extraction failed', { exact: true }).first()).toBeVisible();
  await expect(page.getByText(/Attempt 1 \/ fulfillment 7001/)).toBeVisible();
  await page.getByRole('button', { name: 'Compile new attempt' }).click();

  await expect.poll(() => api.fulfillmentCreateBodies).toHaveLength(2);
  await expect(page.getByText(/Attempt 2 \/ fulfillment 7002/).first()).toBeVisible();
  await expect(page.getByText(/failed fulfillment 7001/i)).toBeVisible();
  await expect(page.getByText('Audited fulfillment attempts')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Launch approved extraction' })).toBeVisible();
});

test('surfaces requirement approvals separately from empty legacy orders', async ({ page }) => {
  const detail = requirementDetail({ id: 701, title: 'Independent card test approval', status: 'READY_FOR_REVIEW', revisionNo: 3, questions: [], canApprove: true, createdBy: 'another-requester' });
  const api = await installRequirementApi(page, detail);
  await page.goto('/self-service');
  await page.getByRole('tab', { name: 'Approvals (1)' }).click();
  await expect(page.getByText('Requirements awaiting review', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Review request', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Approve frozen contract' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Approve frozen contract' })).toBeEnabled();
  expect(api.writes).toEqual([]);
});

test('resumes an approved request at its data run and searches saved requests', async ({ page }) => {
  const api = await installRequirementApi(page, approvedExtractionRequirement());
  await page.goto('/self-service');
  await page.getByRole('tab', { name: 'My requests (1)' }).click();
  const library = page.getByRole('tabpanel', { name: 'My requests (1)' }).locator('.reqx-library');
  await library.getByLabel('Find a requirement').fill('no match');
  await expect(library.getByText('No requirements match your search.')).toBeVisible();
  await library.getByLabel('Find a requirement').fill('active-card');
  await page.getByRole('button', { name: 'Open runs & downloads' }).click();
  await expect(page.getByRole('heading', { name: 'Extract and download the approved data' })).toBeVisible();
  await expect(page.getByLabel('Request outcome summary')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Analysis method', exact: true })).not.toBeVisible();
  expect(api.writes).toEqual([]);
});

test('does not reuse an earlier revision fulfillment for a newly approved count', async ({ page }) => {
  const previous = approvedExtractionRequirement();
  const oldRun = requirementFulfillment(previous, 'COMPLETED');
  const current = approvedExtractionRequirement();
  current.activeRevisionNo = 6;
  current.activeRevision!.revisionNo = 6;
  current.activeRevision!.fingerprint = 'revision-6-different-count';
  current.activeRevision!.dataRequirements[0].rootRecordCount = 2_000;
  await installRequirementApi(page, current, { initialFulfillments: [oldRun] });
  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Existing active-card customer subset', exact: true }).click();
  await expect(page.getByText(/1 run belong to earlier requirement revisions/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Compile governed extraction plan' })).toBeEnabled();
  await expect(page.getByRole('link', { name: 'Download', exact: true })).toHaveCount(0);
  await expect(page.getByText(/fulfillment 7001/)).toHaveCount(0);
});

test('runs a generation case from published rules with its per-table count', async ({ page }) => {
  const detail = approvedExtractionRequirement();
  detail.activeRevision!.dataRequirements[0].mode = 'GENERATE';
  detail.activeRevision!.dataRequirements[0].rootRecordCount = 50;
  detail.activeRevision!.dataRequirements[0].criteriaOverlay.criteria = [];
  const api = await installRequirementApi(page, detail, { permissions: [...PERMISSIONS, 'synthetic.run'] });
  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Existing active-card customer subset', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Generate and download the approved data' })).toBeVisible();
  await expect(page.getByText('Rows per table', { exact: true })).toBeVisible();
  await expect(page.getByText('Published generators', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Compile governed generation plan' }).click();
  await expect.poll(() => api.fulfillmentCreateBody).toEqual({ expectedRevisionNo: 5, dataRequirementId: 'DR-001' });
  await expect(page.getByText(/50 rows per table/).first()).toBeVisible();
  await page.getByRole('button', { name: 'Launch approved generation' }).click();
  await expect.poll(() => api.fulfillmentLaunchCount).toBe(1);
  await expect(page.getByRole('link', { name: 'Download', exact: true })).toBeVisible();
});

test('explains generation permission instead of sending an unauthorized compile', async ({ page }) => {
  const detail = approvedExtractionRequirement();
  detail.activeRevision!.dataRequirements[0].mode = 'GENERATE';
  const api = await installRequirementApi(page, detail);
  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Existing active-card customer subset', exact: true }).click();
  await expect(page.getByText('Generation permission required', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Compile governed generation plan' })).toBeDisabled();
  expect(api.writes).toEqual([]);
});

for (const launchResponseFails of [false, true]) {
  test(`retains a pending launch without offering a duplicate run (${launchResponseFails ? 'lost HTTP response' : 'pending acknowledgement'})`, async ({ page }) => {
    const api = await installRequirementApi(page, approvedExtractionRequirement(), { launchStatus: 'SUBMITTED', launchResponseFails });
    await page.goto('/self-service');
    await page.getByRole('button', { name: 'Existing active-card customer subset', exact: true }).click();
    await page.getByRole('button', { name: 'Compile governed extraction plan' }).click();
    await page.getByRole('button', { name: 'Launch approved extraction' }).click();
    await expect(page.locator('.reqx-fulfillment-run').getByText('Launch confirmation pending', { exact: true })).toBeVisible();
    await expect(page.getByText('Waiting for authoritative launch status', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Launch approved extraction' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Compile new attempt' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Compile governed extraction plan' })).toHaveCount(0);
    const refresh = page.locator('.reqx-fulfillment-run').getByRole('button', { name: 'Refresh', exact: true });
    await expect(refresh).toBeEnabled();
    await refresh.click();
    await expect(page.getByText('Waiting for launch confirmation', { exact: true })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Download', exact: true })).toHaveCount(0);
    await expect(page.getByText('Data fulfillment could not be launched', { exact: true })).toHaveCount(0);
    expect(api.fulfillmentLaunchCount).toBe(1);
    expect(api.fulfillmentCreateBodies).toHaveLength(1);
  });
}

test('keeps subset and generation cases, counts and fulfillment results separate', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 900 });
  const detail = approvedExtractionRequirement();
  const revision = detail.activeRevision!;
  revision.testCases.push({ ...revision.testCases[0], id: 'TC-002', title: 'New card generation scenario' });
  revision.dataRequirements.push({ ...revision.dataRequirements[0], id: 'DR-002', testCaseId: 'TC-002', mode: 'GENERATE', rootRecordCount: 50, criteriaOverlay: { ...revision.dataRequirements[0].criteriaOverlay, criteria: [] }, delivery: { ...revision.dataRequirements[0].delivery, targetType: 'CSV', fileName: 'new-card-generation.csv', mediaType: 'text/csv' } });
  revision.entityMatches.push({ ...revision.entityMatches[0], dataRequirementId: 'DR-002' });
  const api = await installRequirementApi(page, detail, { permissions: [...PERMISSIONS, 'synthetic.run'] });
  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Existing active-card customer subset', exact: true }).click();
  const outcome = page.getByLabel('Request outcome summary');
  await expect(outcome).toContainText('2 approved test cases, each with its own data scope, record count and downloadable result.');
  await expect(outcome).toContainText('Extract · 1,000 roots');
  await expect(outcome).toContainText('Generate · 50 rows per table');
  await expect(outcome).not.toContainText('1,000 existing Customer roots and governed related rows will be packaged as an Excel workbook.');
  await page.getByRole('button', { name: /What you will receive/ }).click();
  const manifest = page.locator('.reqx-manifest');
  await expect(manifest).toContainText('2 test cases, each with its own data scope, record count and downloadable result.');
  await expect(manifest).not.toContainText('1,000 existing Customer roots and governed related rows will be packaged as an Excel workbook.');
  await expect(manifest).toContainText('Csv · Managed ForgeTDM artifact');
  await expect(manifest).toContainText('new-card-generation.csv');
  await page.getByRole('button', { name: /Run & download/ }).click();
  await page.getByRole('button', { name: 'Compile governed extraction plan' }).click();
  await expect(page.getByRole('button', { name: 'Launch approved extraction' })).toBeVisible();
  await page.getByRole('textbox', { name: 'Test case data contract', exact: true }).click();
  await page.getByRole('option', { name: /New card generation scenario/ }).click();
  await expect(page.getByRole('button', { name: 'Launch approved extraction' })).toHaveCount(0);
  await expect(page.getByText('Rows per table', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Compile governed generation plan' }).click();
  await expect.poll(() => api.fulfillmentCreateBodies).toEqual([
    { expectedRevisionNo: 5, dataRequirementId: 'DR-001' },
    { expectedRevisionNo: 5, dataRequirementId: 'DR-002' }
  ]);
  await expect(page.getByRole('button', { name: 'Launch approved generation' })).toBeVisible();
  await expect(page.getByText(/fulfillment 7002 .*50 rows per table/)).toBeVisible();
  const results = page.getByLabel('Requirement output artifacts');
  await expect(results).toContainText('CSV output contains a separate file for each delivered table.');
  await expect(results).not.toContainText('One workbook can contain a worksheet per table');
  const steps = page.locator('.reqx-stepper').getByRole('button');
  await expect(steps).toHaveCount(5);
  const stepBounds = await Promise.all(Array.from({ length: 5 }, (_, index) => steps.nth(index).boundingBox()));
  expect(stepBounds.every((bounds) => bounds !== null)).toBe(true);
  const topEdges = stepBounds.map((bounds) => bounds!.y);
  expect(Math.max(...topEdges) - Math.min(...topEdges)).toBeLessThan(2);
  await page.setViewportSize({ width: 900, height: 900 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.setViewportSize({ width: 1280, height: 900 });
  await expect(page.locator('.mantine-Notification-root')).toHaveCount(0, { timeout: 15_000 });
  await page.evaluate(() => window.scrollTo(0, 0));
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(0);
  await page.screenshot({ path: test.info().outputPath('self-service-per-case-ready.png'), fullPage: true });
});

type RequirementApi = {
  writes: string[];
  analyzeBody?: Record<string, unknown>;
  analyzeBodies: Record<string, unknown>[];
  clarifyBody?: Record<string, unknown>;
  approveBody?: Record<string, unknown>;
  feedbackBody?: Record<string, unknown>;
  fulfillmentCreateBody?: Record<string, unknown>;
  fulfillmentCreateBodies: Record<string, unknown>[];
  fulfillmentLaunchCount: number;
};

type RequirementApiOptions = {
  launchStatus?: 'COMPLETED' | 'FAILED' | 'SUBMITTED';
  launchResponseFails?: boolean;
  roles?: string[];
  permissions?: string[];
  displayName?: string;
  initialFulfillments?: RequirementFulfillment[];
};

async function installRequirementApi(page: Page, initial?: RequirementDetail, options: RequirementApiOptions = {}): Promise<RequirementApi> {
  const result: RequirementApi = { writes: [], analyzeBodies: [], fulfillmentCreateBodies: [], fulfillmentLaunchCount: 0 };
  let current = initial;
  let summaries = current ? [summary(current)] : [];
  let fulfillments: RequirementFulfillment[] = options.initialFulfillments || [];

  await page.route('**/api/**', async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname;
    const method = request.method();

    if (path === '/api/auth/me') return json(route, {
      authenticated: true,
      user: {
        userId: 4401,
        username: 'requester-user',
        displayName: options.displayName || 'Requirement Reviewer',
        roles: options.roles || ['SELF_SERVICE_REVIEWER'],
        permissions: options.permissions || PERMISSIONS,
        groups: []
      }
    });
    if (path === '/api/self-service/v2/catalog' || path === '/api/self-service/v2/orders') return json(route, []);
    if (path === '/api/self-service/v2/metrics') return json(route, {
      visibleRequests: 0,
      statusCounts: {},
      averageFulfillmentSeconds: 0,
      scope: 'USER'
    });
    if (path === `${REQUIREMENTS}/ai-options` && method === 'GET') return json(route, {
      hostedEgressEnabled: true,
      options: [
        { id: 'deterministic', label: 'Deterministic compiler', mode: 'DETERMINISTIC', model: null, selectable: true, consentRequired: false, sendsRequirementContentOffPlatform: false, detail: 'No model call.' },
        { id: 'local-private', label: 'Local private model', mode: 'LOCAL_PRIVATE', model: 'local-test-model', selectable: false, consentRequired: false, sendsRequirementContentOffPlatform: false, detail: 'Not running for this test.' },
        { id: 'groq-test', label: 'Groq hosted test', mode: 'HOSTED_TEST', model: 'openai/gpt-oss-20b', selectable: true, consentRequired: true, sendsRequirementContentOffPlatform: true, detail: 'Synthetic testing only.' }
      ]
    });

    if (path === REQUIREMENTS && method === 'GET') return json(route, summaries);
    if (path === REQUIREMENTS && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      current = requirementDraft(701, await request.postDataJSON() as RequirementCreateRequest);
      summaries = [summary(current)];
      return json(route, current);
    }
    if (path === `${REQUIREMENTS}/701/analyze` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      const analyzeBody = await request.postDataJSON() as Record<string, unknown>;
      result.analyzeBody = analyzeBody;
      result.analyzeBodies.push(analyzeBody);
      current = requirementDetail({ id: 701, title: current?.title, status: 'NEEDS_INPUT', revisionNo: result.analyzeBodies.length + 1, questions: [destinationQuestion()], canApprove: false });
      if (analyzeBody.aiProvider === 'groq-test' && current.activeRevision) {
        current.activeRevision = {
          ...current.activeRevision,
          providerId: 'Groq hosted test',
          modelName: 'openai/gpt-oss-20b',
          modelAssisted: result.analyzeBodies.length === 1,
          aiMode: 'HOSTED',
          hostedEgressApproved: true,
          redactionStatus: 'REDACTED',
          contentClassification: 'SYNTHETIC_TEST_ONLY',
          agentTrace: current.activeRevision.agentTrace.map((trace) => result.analyzeBodies.length === 1 ? {
            ...trace,
            status: 'COMPLETED',
            modelAssisted: true,
            providerId: 'Groq hosted test',
            modelName: 'openai/gpt-oss-20b'
          } : trace)
        };
      }
      summaries = [summary(current)];
      return json(route, current);
    }
    if (path === `${REQUIREMENTS}/701/clarify` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.clarifyBody = await request.postDataJSON();
      current = requirementDetail({ id: 701, title: current?.title, status: 'READY_FOR_REVIEW', revisionNo: (current?.activeRevisionNo || 2) + 1, questions: [], canApprove: true });
      summaries = [summary(current)];
      return json(route, current);
    }
    if (path === `${REQUIREMENTS}/701/approve` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.approveBody = await request.postDataJSON();
      if (!current) return json(route, { error: 'Missing requirement' }, 404);
      current = {
        ...current,
        status: 'APPROVED',
        approvedBy: 'requester-user',
        approvedAt: now(),
        canApprove: false,
        canReject: false,
        activeRevision: current.activeRevision ? { ...current.activeRevision, status: 'APPROVED' } : null
      };
      summaries = [summary(current)];
      return json(route, current);
    }
    if (path === `${REQUIREMENTS}/701/feedback` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.feedbackBody = await request.postDataJSON();
      return json(route, { status: 'PENDING_STEWARD_REVIEW' });
    }
    if (current && path === `${REQUIREMENTS}/${current.id}/fulfillments` && method === 'GET') return json(route, fulfillments);
    if (current && path === `${REQUIREMENTS}/${current.id}/fulfillments` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      const body = await request.postDataJSON() as Record<string, unknown>;
      result.fulfillmentCreateBody = body;
      result.fulfillmentCreateBodies.push(body);
      const latest = fulfillments.find((item) => item.revisionNo === current?.activeRevisionNo && item.dataRequirementId === body.dataRequirementId);
      if (latest && latest.status !== 'FAILED') return json(route, withoutArtifacts(latest));
      const attemptNo = latest ? Number(latest.attemptNo || 1) + 1 : 1;
      const created = requirementFulfillment(current, 'READY', attemptNo, latest ? Number(latest.id) : null, String(body.dataRequirementId));
      created.id = 7_000 + fulfillments.length + 1;
      fulfillments = [created, ...fulfillments];
      return json(route, withoutArtifacts(created));
    }
    const currentRequirementId = current?.id;
    const selectedFulfillment = currentRequirementId
      ? fulfillments.find((item) => path === `${REQUIREMENTS}/${currentRequirementId}/fulfillments/${item.id}`
        || path.startsWith(`${REQUIREMENTS}/${currentRequirementId}/fulfillments/${item.id}/`))
      : undefined;
    if (current && selectedFulfillment && path === `${REQUIREMENTS}/${current.id}/fulfillments/${selectedFulfillment.id}` && method === 'GET') return json(route, withoutArtifacts(selectedFulfillment));
    if (current && selectedFulfillment && path === `${REQUIREMENTS}/${current.id}/fulfillments/${selectedFulfillment.id}/launch` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.fulfillmentLaunchCount++;
      const launched = requirementFulfillment(
        current,
        options.launchStatus || 'COMPLETED',
        Number(selectedFulfillment.attemptNo || 1),
        selectedFulfillment.parentFulfillmentId ?? null,
        selectedFulfillment.dataRequirementId
      );
      launched.id = selectedFulfillment.id;
      fulfillments = fulfillments.map((item) => String(item.id) === String(launched.id) ? launched : item);
      if (options.launchResponseFails) return json(route, { error: 'Launch response was not confirmed' }, 502);
      return json(route, withoutArtifacts(launched));
    }
    if (current && selectedFulfillment && path === `${REQUIREMENTS}/${current.id}/fulfillments/${selectedFulfillment.id}/artifacts` && method === 'GET') return json(route, {
      fulfillmentId: selectedFulfillment.id,
      requirementId: current.id,
      items: selectedFulfillment.status === 'COMPLETED' ? requirementArtifacts(current.id, selectedFulfillment.id) : []
    });
    if (current && path === `${REQUIREMENTS}/${current.id}` && method === 'GET') return json(route, current);

    if (method !== 'GET') {
      result.writes.push(`${method} ${path}`);
      return json(route, { error: 'Unexpected write in Phase 1 UI test' }, 403);
    }
    return json(route, []);
  });

  return result;
}

function requirementDraft(id: number, body: RequirementCreateRequest): RequirementDetail {
  const initialRevision = requirementRevision(1, [], false);
  initialRevision.status = 'DRAFT';
  return {
    id,
    title: body.title || 'Untitled requirement',
    status: 'DRAFT',
    source: { ...body.source, contentHash: 'source-content-hash-701' },
    content: body.content || '',
    activeRevisionNo: 1,
    activeRevision: initialRevision,
    revisionHistory: [],
    events: [],
    canAnalyze: true,
    canClarify: false,
    canApprove: false,
    canReject: false,
    createdBy: 'requester-user',
    createdAt: now(),
    updatedAt: now()
  };
}

function requirementDetail(options: {
  id: number;
  title?: string;
  sourceType?: 'MANUAL' | 'API';
  status: string;
  revisionNo: number;
  questions: Array<ReturnType<typeof destinationQuestion>>;
  blocked?: boolean;
  canApprove: boolean;
  createdBy?: string;
}): RequirementDetail {
  const blocked = Boolean(options.blocked);
  const revision = requirementRevision(options.revisionNo, options.questions, blocked);
  const earlier = options.revisionNo > 1 ? [{
    revisionNo: options.revisionNo - 1,
    status: 'NEEDS_INPUT',
    fingerprint: `revision-${options.revisionNo - 1}-fingerprint`,
    createdBy: options.createdBy || 'requester-user',
    createdAt: now(),
    materialReason: 'Initial bounded analysis'
  }] : [];
  return {
    id: options.id,
    title: options.title || 'Card replacement keeps customer state consistent',
    status: options.status,
    source: {
      type: options.sourceType || 'MANUAL',
      provider: options.sourceType === 'API' ? 'Imported tracker' : null,
      externalId: options.sourceType === 'API' ? `REQ-${options.id}` : null,
      sourceRevision: options.sourceType === 'API' ? 'snapshot-1' : null,
      contentHash: `source-content-hash-${options.id}`
    },
    content: 'Normalized requirement content',
    activeRevisionNo: options.revisionNo,
    activeRevision: revision,
    revisionHistory: [...earlier, {
      revisionNo: options.revisionNo,
      status: options.status,
      fingerprint: revision.fingerprint,
      createdBy: options.createdBy || 'requester-user',
      createdAt: now(),
      materialReason: options.revisionNo > 1 ? 'Requester clarification compiled' : 'Initial bounded analysis'
    }],
    events: [{ id: `event-${options.revisionNo}`, revisionNo: options.revisionNo, type: 'ANALYZED', actor: 'requirement-orchestrator', message: 'Contract compiled', detail: {}, createdAt: now() }],
    canAnalyze: true,
    canClarify: options.questions.length > 0,
    canApprove: options.canApprove,
    canReject: options.canApprove,
    createdBy: options.createdBy || 'requester-user',
    createdAt: now(),
    updatedAt: now()
  };
}

function requirementRevision(revisionNo: number, questions: RequirementQuestion[], blocked: boolean): RequirementRevision {
  return {
    id: `revision-${revisionNo}`,
    revisionNo,
    status: questions.length ? 'NEEDS_INPUT' : 'READY_FOR_REVIEW',
    content: 'Normalized requirement content',
    fingerprint: `revision-${revisionNo}-fingerprint-4e91d8b2320a`,
    sourceHash: 'source-content-hash-701',
    materialReason: revisionNo > 1 ? 'Requester clarification compiled' : 'Initial bounded analysis',
    modelAssisted: false,
    providerId: 'deterministic',
    modelName: null,
    aiMode: 'DETERMINISTIC',
    hostedEgressApproved: false,
    redactionStatus: 'NOT_REQUIRED',
    contentClassification: 'INTERNAL_REQUIREMENT',
    createdBy: 'requester-user',
    createdAt: now(),
    stories: [{
      id: 'ST-001',
      title: 'Replace an active card safely',
      narrative: 'As a card customer, I can replace an active card without changing account ownership.',
      acceptanceCriteria: ['Old card is blocked', 'Replacement card is active', 'Ownership stays unchanged'],
      sourceRefs: ['AC-1', 'AC-2', 'AC-3']
    }],
    testCases: [{
      id: 'TC-001',
      storyId: 'ST-001',
      title: 'Active card replacement preserves account state',
      caseType: 'FUNCTIONAL',
      priority: 'HIGH',
      preconditions: ['Customer owns one active card'],
      given: ['An active customer account and card'],
      when: ['The replacement request succeeds'],
      then: ['The old card is blocked', 'The replacement card is active'],
      observableOutcomes: ['Account owner ID is unchanged'],
      tags: ['REGRESSION', 'CARD_LIFECYCLE']
    }],
    dataRequirements: [{
      id: 'DR-001',
      testCaseId: 'TC-001',
      mode: blocked ? 'SUBSET' : 'GENERATE',
      businessEntityHints: ['Customer', 'Card'],
      rootRecordCount: blocked ? 12 : 25,
      estimatedRelatedRows: blocked ? 48 : 75,
      dataNeeds: {
        valid: ['active customer'],
        invalid: [],
        boundary: ['one active card'],
        distribution: [],
        uniqueness: ['customer ID'],
        temporal: ['card issued before replacement'],
        state: ['ACTIVE to BLOCKED']
      },
      criteriaOverlay: {
        criteria: [{ field: 'card.status', operator: 'EQ', value: 'ACTIVE', values: [], negative: false }],
        baseCriteriaPreserved: true
      },
      privacyMode: blocked ? 'MASK' : 'SYNTHETIC_ONLY',
      delivery: {
        targetType: blocked ? 'HTTP_API' : 'DATABASE',
        destination: blocked ? 'Partner contract endpoint' : 'qa_tdm.payments',
        fileName: blocked ? 'customer-subset.xml' : null,
        mediaType: blocked ? 'application/xml' : 'application/vnd.forgetdm.rows+json',
        serialization: { encoding: 'UTF-8', jsonLayout: 'records', delimiter: null, includeHeader: false, prettyPrint: true, compression: 'NONE' },
        supported: !blocked,
        blockers: blocked ? ['XML_NOT_EXECUTABLE', 'DATASCOPE_RECEIVER_UNSUPPORTED'] : []
      },
      validations: ['REFERENTIAL_INTEGRITY', 'ROOT_COUNT'],
      assumptions: ['The published entity architecture remains current']
    }],
    entityMatches: [{
      dataRequirementId: 'DR-001',
      entityId: 91,
      entityName: 'Customer',
      architectureVersion: 7,
      architectureFingerprint: 'entity-architecture-fingerprint-91',
      confidence: 0.94,
      evidence: ['customerId identity', 'card ownership relationship'],
      status: 'MATCHED'
    }],
    questions,
    findings: blocked ? [{
      id: 'finding-xml',
      severity: 'BLOCKER',
      code: 'XML_NOT_EXECUTABLE',
      message: 'XML/XSD output is not executable in the current engine.',
      remediation: 'Choose JSON, CSV, SQL, or a database contract',
      stage: 'DELIVERY'
    }, {
      id: 'finding-receiver',
      severity: 'BLOCKER',
      code: 'DATASCOPE_RECEIVER_UNSUPPORTED',
      message: 'DataScope subset delivery requires a database target.',
      remediation: 'Select an approved database receiver',
      stage: 'DELIVERY'
    }] : [],
    manifest: requirementManifest(blocked),
    agentTrace: [{
      stage: 'TEST_DESIGN',
      role: 'STORY_ANALYST',
      status: 'FALLBACK',
      modelAssisted: false,
      providerId: 'deterministic',
      modelName: null,
      startedAt: now(),
      finishedAt: now(),
      summary: 'Requirement decomposed with source traceability',
      findingCodes: []
    }, {
      stage: 'DATA_PLANNING',
      role: 'DATA_PLANNING_AND_DELIVERY_SPECIALIST',
      status: 'FALLBACK',
      modelAssisted: false,
      providerId: 'deterministic',
      modelName: null,
      startedAt: now(),
      finishedAt: now(),
      summary: 'Data contract compiled deterministically',
      findingCodes: []
    }],
    schemaVersion: '1',
    compilerVersion: 'phase-1',
    analyzedAt: now()
  };
}

function requirementManifest(blocked: boolean): RequirementManifest {
  return {
    summary: blocked
      ? 'A masked customer subset sent as XML to a partner endpoint cannot be promised by the current engine.'
      : '25 generated customer roots and their card relationships will be delivered to the QA payments database after a later approved execution.',
    deliverables: [{
      testCaseId: 'TC-001',
      name: blocked ? 'customer-subset.xml' : 'Customer and card test rows',
      type: blocked ? 'API_PAYLOAD' : 'DATABASE_ROWS',
      format: blocked ? 'XML' : 'DATABASE',
      destination: blocked ? 'Partner API' : 'qa_tdm.payments',
      status: blocked ? 'BLOCKED' : 'PLANNED'
    }],
    destination: blocked ? {
      type: 'HTTP_API',
      locator: 'Partner API',
      environment: 'QA',
      database: null,
      schema: null,
      tableMapping: {},
      artifactName: 'customer-subset.xml',
      endpoint: 'http://partner.invalid/import?token=secret',
      method: 'POST',
      instructions: 'Delivery is blocked until the receiver and format are supported.'
    } : {
      type: 'DATABASE',
      locator: 'qa_tdm.payments',
      environment: 'QA',
      database: 'qa_tdm',
      schema: 'payments',
      tableMapping: { Customer: 'customer_seed', Card: 'card_seed' },
      artifactName: null,
      endpoint: null,
      method: null,
      instructions: 'Write in one governed transaction during a later execution phase.'
    },
    format: {
      type: blocked ? 'XML' : 'DATABASE_ROWS',
      mediaType: blocked ? 'application/xml' : 'application/vnd.forgetdm.rows+json',
      fileExtension: blocked ? '.xml' : null,
      schemaContract: blocked
        ? { xsd: 'required-but-unsupported' }
        : { Customer: { customerId: 'uuid', state: 'ACTIVE' }, Card: { cardId: 'uuid', customerId: 'uuid', status: 'ACTIVE' } }
    },
    serialization: {
      encoding: 'UTF-8',
      jsonLayout: blocked ? null : 'records',
      delimiter: null,
      includeHeader: false,
      prettyPrint: true,
      compression: 'NONE'
    },
    recordCounts: { rootRecords: blocked ? 12 : 25, totalEstimated: blocked ? 48 : 75, semantics: 'Root Customer records; related Card rows are estimated separately.' },
    privacy: { mode: blocked ? 'MASK' : 'SYNTHETIC_ONLY', policyHint: 'Never deliver real PII', realPiiAllowed: false, controls: ['PII_BLOCK', 'REFERENTIAL_INTEGRITY'] },
    retention: { days: 7, expiresAfterDelivery: '7 days after successful delivery' },
    approvals: { required: true, status: blocked ? 'BLOCKED' : 'READY', reason: 'Maker-checker approval required' },
    assumptions: ['Entity architecture version 7 remains active'],
    blockers: blocked ? ['XML_NOT_EXECUTABLE', 'DATASCOPE_RECEIVER_UNSUPPORTED'] : []
  };
}

function approvedExtractionRequirement(): RequirementDetail {
  const detail = requirementDetail({
    id: 703,
    title: 'Existing active-card customer subset',
    status: 'APPROVED',
    revisionNo: 5,
    questions: [],
    canApprove: false
  });
  if (!detail.activeRevision) throw new Error('Expected an active revision');
  const dataRequirement = detail.activeRevision.dataRequirements[0];
  if (!dataRequirement) throw new Error('Expected a data requirement');
  dataRequirement.mode = 'EXTRACT';
  dataRequirement.rootRecordCount = 1_000;
  dataRequirement.estimatedRelatedRows = 4_000;
  dataRequirement.privacyMode = 'PUBLISHED_POLICY';
  dataRequirement.delivery = {
    targetType: 'XLSX',
    destination: 'Managed ForgeTDM artifact',
    fileName: 'customer-360.xlsx',
    mediaType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    serialization: { encoding: 'UTF-8', includeHeader: true, compression: 'NONE' },
    supported: true,
    blockers: []
  };
  if (detail.activeRevision.entityMatches[0]) detail.activeRevision.entityMatches[0].entityName = 'Customer 360';
  detail.activeRevision.status = 'APPROVED';
  detail.activeRevision.manifest = {
    ...detail.activeRevision.manifest,
    summary: '1,000 existing Customer roots and governed related rows will be packaged as an Excel workbook.',
    destination: {
      type: 'XLSX',
      locator: 'Managed ForgeTDM artifact',
      environment: 'QA',
      artifactName: 'customer-360.xlsx'
    },
    format: {
      type: 'XLSX',
      mediaType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      fileExtension: '.xlsx',
      schemaContract: { Customer: ['customer_id', 'status'], Card: ['card_id', 'customer_id', 'status'] }
    },
    serialization: { encoding: 'UTF-8', includeHeader: true, compression: 'NONE' },
    recordCounts: { rootRecords: 1_000, totalEstimated: 4_000, semantics: '1,000 distinct Customer roots' },
    blockers: []
  };
  return detail;
}

function requirementFulfillment(
  detail: RequirementDetail,
  status: 'READY' | 'COMPLETED' | 'FAILED' | 'SUBMITTED',
  attemptNo = 1,
  parentFulfillmentId: number | null = null,
  dataRequirementId = 'DR-001'
): RequirementFulfillment {
  const completed = status === 'COMPLETED';
  const contract = detail.activeRevision?.dataRequirements.find((item) => item.id === dataRequirementId);
  return {
    id: 7_000 + attemptNo,
    requirementId: detail.id,
    status,
    planId: 44,
    entityId: 91,
    entityName: 'Customer 360',
    architectureVersion: 7,
    architectureFingerprint: 'entity-architecture-fingerprint-91',
    revisionNo: detail.activeRevisionNo,
    revisionFingerprint: detail.activeRevision?.fingerprint || 'missing',
    dataRequirementId,
    operationType: contract?.mode === 'GENERATE' ? 'SYNTHETIC' : 'SUBSET_MASK',
    rootRecordCount: contract?.rootRecordCount || 1_000,
    criteriaOverlay: contract?.criteriaOverlay,
    compiledFilter: contract?.mode === 'GENERATE' ? '' : 'card.status = :p1',
    outputFormat: contract?.delivery.targetType || 'XLSX',
    outputContract: { fileName: contract?.delivery.fileName || 'customer-360.xlsx', worksheets: ['Customer', 'Card'] },
    contractFingerprint: 'fulfillment-contract-fingerprint-703',
    execution: {
      progress: completed || status === 'FAILED' ? 100 : 0,
      message: completed ? 'Extraction and output packaging completed'
        : status === 'FAILED' ? 'Extraction failed'
          : 'Ready for explicit launch'
    },
    artifacts: [],
    attemptNo,
    parentFulfillmentId,
    createdBy: 'requester-user',
    createdAt: now(),
    launchedAt: completed || status === 'FAILED' ? now() : null,
    completedAt: completed || status === 'FAILED' ? now() : null,
    error: status === 'SUBMITTED' ? 'Launch confirmation pending. The existing plan is retained; refresh to verify its authoritative status.' : status === 'FAILED' ? 'The governed extraction engine rejected this attempt.' : null
  };
}

function requirementArtifacts(requirementId: number, fulfillmentId: string | number) {
  return [{
      artifactId: 9001,
      targetType: 'XLSX',
      fileName: 'customer-360.xlsx',
      contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      rowCount: 4_000,
      sizeBytes: 204_800,
      sha256: 'artifact-sha256-9001',
      status: 'READY',
      createdAt: now(),
      expiresAt: '2026-10-08T12:00:00Z',
      downloadUrl: `/api/agent/requirements/${requirementId}/fulfillments/${fulfillmentId}/artifacts/9001/download`
    }];
}

function withoutArtifacts(fulfillment: RequirementFulfillment): RequirementFulfillment {
  return { ...fulfillment, artifacts: [] };
}

function destinationQuestion(): RequirementQuestion {
  return {
    id: 'q-destination',
    text: 'Which QA database should receive the generated records?',
    required: true,
    category: 'DELIVERY',
    options: []
  };
}

function summary(detail: RequirementDetail) {
  return {
    id: detail.id,
    title: detail.title,
    status: detail.status,
    source: detail.source,
    activeRevisionNo: detail.activeRevisionNo,
    createdBy: detail.createdBy,
    createdAt: detail.createdAt,
    updatedAt: detail.updatedAt,
    storyCount: detail.activeRevision?.stories.length || 0,
    testCaseCount: detail.activeRevision?.testCases.length || 0,
    blockerCount: detail.activeRevision?.manifest.blockers.length || 0
  };
}

async function json(route: Route, body: unknown, status = 200) {
  await route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}

function now() {
  return '2026-08-23T14:00:00.000Z';
}
