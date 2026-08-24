import { expect, test, type Page, type Route } from '@playwright/test';
import type {
  RequirementCreateRequest,
  RequirementDetail,
  RequirementManifest,
  RequirementQuestion,
  RequirementRevision
} from '../../src/features/self-service/requirement-types';

const REQUIREMENTS = '/api/agent/requirements';
const PERMISSIONS = ['provision.read', 'provision.run', 'provision.approve', 'assistant.use'];

test('turns a manual requirement into an explicit approved contract without execution', async ({ page }) => {
  const api = await installRequirementApi(page);

  await page.goto('/self-service');

  await expect(page.getByRole('tab', { name: 'Start from requirement' })).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByRole('heading', { name: 'Describe the test outcome' })).toBeVisible();
  await page.getByLabel('Requirement title').fill('Card replacement keeps customer state consistent');
  await page.getByLabel('Epic / story description').fill('A customer can replace an active card while account and card lifecycle state remain consistent.');
  await page.getByLabel('Acceptance criteria').fill('The old card becomes blocked\nThe replacement card is active\nAccount ownership remains unchanged');
  await page.getByLabel('Requested output').fill('25 generated customer roots in the QA payments database, with the exact tables documented.');
  await page.getByRole('button', { name: 'Analyze requirement' }).click();

  await expect(page.getByText('Needs your answer')).toBeVisible();
  await expect(page.getByText('1 required')).toBeVisible();
  await page.getByLabel('Which QA database should receive the generated records?').fill('qa_tdm/payments');
  await page.getByRole('button', { name: 'Compile clarification' }).click();

  await expect.poll(() => api.clarifyBody).toMatchObject({
    expectedRevisionNo: 1,
    answers: [{ questionId: 'q-destination', answer: 'qa_tdm/payments' }]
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
  await expect(page.getByText(/Revision 2/).first()).toBeVisible();
  await expect(page.getByText(/Phase 1 stops at approval/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Reject' })).toBeVisible();
  await page.getByRole('button', { name: 'Approve frozen contract' }).click();

  await expect.poll(() => api.approveBody).toEqual({ expectedRevisionNo: 2 });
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
  await expect(page.getByText(/No provisioning, source query, file creation, API delivery, or target write/)).toBeVisible();
  expect(api.writes).toEqual([]);
});

type RequirementApi = {
  writes: string[];
  clarifyBody?: Record<string, unknown>;
  approveBody?: Record<string, unknown>;
  feedbackBody?: Record<string, unknown>;
};

async function installRequirementApi(page: Page, initial?: RequirementDetail): Promise<RequirementApi> {
  const result: RequirementApi = { writes: [] };
  let current = initial;
  let summaries = current ? [summary(current)] : [];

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
        displayName: 'Requirement Reviewer',
        roles: ['SELF_SERVICE_REVIEWER'],
        permissions: PERMISSIONS,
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

    if (path === REQUIREMENTS && method === 'GET') return json(route, summaries);
    if (path === REQUIREMENTS && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      current = requirementDraft(701, await request.postDataJSON() as RequirementCreateRequest);
      summaries = [summary(current)];
      return json(route, current);
    }
    if (path === `${REQUIREMENTS}/701/analyze` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      current = requirementDetail({ id: 701, title: current?.title, status: 'NEEDS_INPUT', revisionNo: 1, questions: [destinationQuestion()], canApprove: false });
      summaries = [summary(current)];
      return json(route, current);
    }
    if (path === `${REQUIREMENTS}/701/clarify` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.clarifyBody = await request.postDataJSON();
      current = requirementDetail({ id: 701, title: current?.title, status: 'READY_FOR_REVIEW', revisionNo: 2, questions: [], canApprove: true });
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
  return {
    id,
    title: body.title || 'Untitled requirement',
    status: 'DRAFT',
    source: { ...body.source, contentHash: 'source-content-hash-701' },
    content: body.content || '',
    activeRevisionNo: 0,
    activeRevision: null,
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
    materialReason: revisionNo > 1 ? 'Requester clarification compiled' : 'Initial bounded analysis',
    modelAssisted: true,
    providerId: 'private-ai',
    modelName: 'governed-planner',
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
      stage: 'REQUIREMENT_DECOMPOSITION',
      role: 'STORY_ANALYST',
      status: 'COMPLETED',
      modelAssisted: true,
      providerId: 'private-ai',
      modelName: 'governed-planner',
      startedAt: now(),
      finishedAt: now(),
      summary: 'Requirement decomposed with source traceability',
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
