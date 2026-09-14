import { expect, test, type Page, type Route } from '@playwright/test';
import type { RequirementDetail } from '../../src/features/self-service/requirement-types';

const REQUIREMENTS = '/api/agent/requirements';
const CONNECTORS = `${REQUIREMENTS}/connectors`;

test('previews a Jira requirement and imports the selected revisions in one atomic Draft batch', async ({ page }) => {
  const api = await installConnectorApi(page);

  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Browse requirement sources' }).click();

  await expect(page.getByRole('button', { name: /Manual entry/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Jira Cloud/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Azure DevOps/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /ServiceNow/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Generic REST API/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Normalized JSON import/ })).toBeVisible();

  const search = page.getByPlaceholder(/Search Jira/);
  await search.fill('ServiceNow');
  await expect(page.getByRole('button', { name: /ServiceNow/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Jira Cloud/ })).toHaveCount(0);
  await search.clear();

  await page.getByRole('button', { name: /Jira Cloud/ }).click();
  await page.getByRole('button', { name: /Payments Jira/ }).click();
  await expect(page.getByRole('textbox', { name: 'Project', exact: true })).toHaveValue('PAY');
  await expect(page.getByText(/project scope and response limit are forced server-side/i)).toBeVisible();
  await page.getByLabel('Issue key').fill('PAY-1842');
  await page.getByRole('button', { name: 'Preview requirements' }).click();

  await expect.poll(() => api.previewBody).toEqual({
    selector: { project: 'PAY', externalId: 'PAY-1842', itemType: 'Epic', maxItems: 10 }
  });
  await expect(page.getByText('Preview from Payments Jira')).toBeVisible();
  await expect(page.getByText('Api Verified', { exact: true })).toBeVisible();
  await expect(page.getByText('PAY-1842', { exact: true })).toBeVisible();
  await expect(page.getByText(/revision is pinned to etag-9/i)).toBeVisible();
  await expect(page.getByText('preview-jira-one-time-token')).toHaveCount(0);

  await page.getByLabel('Select PAY-1842 checkout authorization contract').check();
  await page.getByRole('button', { name: 'Import 1 selected' }).click();

  await expect.poll(() => api.importBody).toEqual({
    previewToken: 'preview-jira-one-time-token',
    selections: [{ externalId: 'PAY-1842', sourceRevision: 'etag-9', contentHash: 'sha256-jira-pay-1842' }]
  });
  await expect(page.getByRole('heading', { name: 'PAY-1842 checkout authorization contract' })).toBeVisible();
  await expect(page.getByText('Api Verified', { exact: true })).toBeVisible();
  await expect(page.getByText(/No analyzed revision yet/)).toBeVisible();
  await expect(page.getByRole('button', { name: /execute|provision|fulfill/i })).toHaveCount(0);
  expect(api.writes).toEqual([
    `POST ${CONNECTORS}/41/preview`,
    `POST ${CONNECTORS}/import`
  ]);
});

test('lets a connector manager validate and save only an allowlisted credential alias', async ({ page }) => {
  const api = await installConnectorApi(page, { manager: true, connections: [] });

  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Browse requirement sources' }).click();
  await page.getByRole('button', { name: /ServiceNow/ }).click();
  await page.getByRole('button', { name: 'Configure connection' }).click();

  await expect(page.getByText('Manager only', { exact: true })).toBeVisible();
  await expect(page.getByLabel(/password|token|client secret|authorization header/i)).toHaveCount(0);
  await page.getByLabel('Connection name').fill('Requirements ServiceNow');
  await page.getByLabel('Allowlisted HTTPS base URL').fill('https://company.service-now.com');
  await page.getByLabel('Authentication username').fill('svc_requirements_reader');
  await page.getByRole('textbox', { name: 'Credential alias', exact: true }).click();
  await page.getByRole('option', { name: 'SNOW_REQUIREMENTS_READ' }).click();
  await page.getByText('Advanced provider field mappings').click();
  await page.getByLabel('Project field').fill('u_product_scope');
  await page.getByRole('button', { name: 'Validate configuration' }).click();

  await expect.poll(() => api.validateBody).toEqual({
    name: 'Requirements ServiceNow',
    provider: 'SERVICENOW',
    baseUrl: 'https://company.service-now.com',
    allowedProjects: [],
    allowedItemTypes: ['rm_story'],
    fieldMap: { project: 'u_product_scope' },
    authMode: 'BASIC',
    authUsername: 'svc_requirements_reader',
    credentialAlias: 'SNOW_REQUIREMENTS_READ'
  });
  expect(JSON.stringify(api.validateBody)).not.toMatch(/password|bearerToken|clientSecret|authorization/i);
  await expect(page.getByText('Configuration is valid', { exact: true }).first()).toBeVisible();
  await page.getByRole('button', { name: 'Save managed connection' }).click();

  await expect.poll(() => api.createBody).toEqual(api.validateBody);
  await expect(page.getByText('Managed connection v1')).toBeVisible();
  expect(api.writes).toEqual([
    `POST ${CONNECTORS}/validate`,
    `POST ${CONNECTORS}`
  ]);
});

test('marks normalized JSON provenance unverified and imports a bounded atomic batch without provisioning', async ({ page }) => {
  const api = await installConnectorApi(page);

  await page.goto('/self-service');
  await page.getByRole('button', { name: 'Browse requirement sources' }).click();
  await page.getByRole('button', { name: /Normalized JSON import/ }).click();
  await page.getByLabel('Normalized JSON requirements').fill(JSON.stringify([
    {
      externalId: 'offline-101',
      itemType: 'Epic',
      title: 'Offline card replacement epic',
      description: 'A normalized client-supplied snapshot.',
      acceptanceCriteria: ['Replacement card is active'],
      sourceRevision: 'export-7'
    },
    {
      externalId: 'offline-102',
      itemType: 'Story',
      title: 'Offline audit story',
      description: 'Audit history remains complete.',
      sourceRevision: 'export-8'
    }
  ]));
  await page.getByRole('button', { name: 'Validate and preview JSON' }).click();

  await expect.poll(() => api.normalizedPreviewBody).toEqual({ items: [
    {
      externalId: 'offline-101', itemType: 'Epic', title: 'Offline card replacement epic',
      description: 'A normalized client-supplied snapshot.', acceptanceCriteria: ['Replacement card is active'], sourceRevision: 'export-7'
    },
    {
      externalId: 'offline-102', itemType: 'Story', title: 'Offline audit story',
      description: 'Audit history remains complete.', sourceRevision: 'export-8'
    }
  ] });
  await expect(page.getByText('Api Unverified', { exact: true })).toBeVisible();
  await expect(page.getByText(/not provider-verified/i)).toBeVisible();
  await expect(page.getByText('preview-normalized-one-time-token')).toHaveCount(0);

  await page.getByLabel('Select all previewed items').check();
  await page.getByRole('button', { name: 'Import 2 selected' }).click();
  await expect.poll(() => api.importBody).toEqual({
    previewToken: 'preview-normalized-one-time-token',
    selections: [
      { externalId: 'offline-101', sourceRevision: 'export-7', contentHash: 'sha256-offline-101' },
      { externalId: 'offline-102', sourceRevision: 'export-8', contentHash: 'sha256-offline-102' }
    ]
  });
  await expect(page.getByRole('heading', { name: 'Offline card replacement epic' })).toBeVisible();
  await expect(page.getByText('Api Unverified', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: /execute|provision|fulfill/i })).toHaveCount(0);
  expect(api.writes).toEqual([
    `POST ${CONNECTORS}/normalized/preview`,
    `POST ${CONNECTORS}/import`
  ]);
});

type ConnectorApiState = {
  writes: string[];
  previewBody?: unknown;
  normalizedPreviewBody?: unknown;
  importBody?: unknown;
  validateBody?: Record<string, unknown>;
  createBody?: Record<string, unknown>;
};

async function installConnectorApi(page: Page, options: { manager?: boolean; connections?: unknown[] } = {}): Promise<ConnectorApiState> {
  const result: ConnectorApiState = { writes: [] };
  let connections = options.connections || [jiraConnection()];
  let requirements: RequirementDetail[] = [];

  await page.route('**/api/**', async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    const method = request.method();

    if (path === '/api/auth/me') return json(route, {
      authenticated: true,
      user: {
        userId: 9401,
        username: options.manager ? 'connector-manager' : 'requirement-user',
        displayName: options.manager ? 'Connector Manager' : 'Requirement User',
        roles: options.manager ? ['CONNECTOR_MANAGER'] : ['SELF_SERVICE_USER'],
        permissions: ['provision.read', 'provision.run', 'assistant.use', ...(options.manager ? ['assistant.manage'] : [])],
        groups: []
      }
    });
    if (path === '/api/self-service/v2/catalog' || path === '/api/self-service/v2/orders') return json(route, []);
    if (path === '/api/self-service/v2/metrics') return json(route, { visibleRequests: 0, statusCounts: {}, averageFulfillmentSeconds: 0, scope: 'USER' });
    if (path === REQUIREMENTS && method === 'GET') return json(route, requirements.map(requirementSummary));
    if (/^\/api\/agent\/requirements\/\d+$/.test(path) && method === 'GET') {
      const id = Number(path.split('/').at(-1));
      const detail = requirements.find((item) => item.id === id);
      return detail ? json(route, detail) : json(route, { error: 'Not found' }, 404);
    }
    if (path === `${CONNECTORS}/catalog` && method === 'GET') return json(route, connectorCatalog(options.manager));
    if (path === CONNECTORS && method === 'GET') return json(route, connections);

    if (path === `${CONNECTORS}/41/preview` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.previewBody = await request.postDataJSON();
      return json(route, jiraPreview());
    }
    if (path === `${CONNECTORS}/normalized/preview` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.normalizedPreviewBody = await request.postDataJSON();
      return json(route, normalizedPreview());
    }
    if (path === `${CONNECTORS}/validate` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.validateBody = await request.postDataJSON();
      return json(route, {
        valid: true,
        provider: 'SERVICENOW',
        normalizedEndpointHost: 'company.service-now.com',
        credentialConfigured: true,
        errors: [], warnings: [], capabilities: serviceNowCapability(options.manager)
      });
    }
    if (path === CONNECTORS && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.createBody = await request.postDataJSON();
      const created = serviceNowConnection();
      connections = [created];
      return json(route, created, 201);
    }
    if (path === `${CONNECTORS}/import` && method === 'POST') {
      result.writes.push(`${method} ${path}`);
      result.importBody = await request.postDataJSON();
      const normalized = String((result.importBody as { previewToken?: string }).previewToken).includes('normalized');
      requirements = normalized
        ? [draftRequirement(910, 'Offline card replacement epic', 'NORMALIZED_IMPORT', 'offline-101', 'export-7', 'sha256-offline-101', 'API_UNVERIFIED'), draftRequirement(911, 'Offline audit story', 'NORMALIZED_IMPORT', 'offline-102', 'export-8', 'sha256-offline-102', 'API_UNVERIFIED')]
        : [draftRequirement(909, 'PAY-1842 checkout authorization contract', 'JIRA_CLOUD', 'PAY-1842', 'etag-9', 'sha256-jira-pay-1842', 'API_VERIFIED')];
      return json(route, requirements, 201);
    }

    if (method !== 'GET') {
      result.writes.push(`${method} ${path}`);
      return json(route, { error: 'Unexpected connector UI write' }, 403);
    }
    return json(route, []);
  });

  return result;
}

function connectorCatalog(manager = false) {
  return [
    capability('JIRA_CLOUD', 'Jira Cloud', true, true, ['BEARER'], true, manager ? ['JIRA_REQUIREMENTS_READ'] : []),
    capability('AZURE_DEVOPS', 'Azure DevOps', true, true, ['BEARER', 'PAT'], true, manager ? ['ADO_REQUIREMENTS_READ'] : []),
    serviceNowCapability(manager),
    capability('GENERIC_REST', 'Generic REST API', true, false, ['NONE', 'BASIC', 'BEARER'], true, []),
    capability('NORMALIZED_IMPORT', 'Normalized JSON import', false, false, [], true, []),
    capability('MANUAL', 'Manual entry', false, false, [], true, [])
  ];
}

function capability(provider: string, label: string, remote: boolean, requiresProject: boolean, authModes: string[], configured: boolean, credentialAliases: string[]) {
  return {
    provider, label, description: `${label} governed intake`, remote, configured,
    supportsExternalId: provider !== 'NORMALIZED_IMPORT' && provider !== 'MANUAL',
    supportsQuery: remote, requiresProject, supportsItemType: provider !== 'MANUAL',
    authModes, selectorFields: remote ? ['project', 'externalId', 'query', 'itemType'] : ['items'],
    credentialAliases, maxPreviewItems: 25, manualCreatePath: provider === 'MANUAL' ? REQUIREMENTS : null
  };
}

function serviceNowCapability(manager = false) {
  return capability('SERVICENOW', 'ServiceNow', true, false, ['BASIC', 'BEARER'], false, manager ? ['SNOW_REQUIREMENTS_READ'] : []);
}

function jiraConnection() {
  return {
    id: 41, name: 'Payments Jira', provider: 'JIRA_CLOUD', enabled: true, version: 3,
    allowedProjects: ['PAY'], allowedItemTypes: ['Epic', 'Story'], fieldMap: {}, authMode: 'BEARER',
    credentialConfigured: true, visibility: 'GROUP', createdAt: '2026-08-20T10:00:00Z', updatedAt: '2026-08-23T10:00:00Z'
  };
}

function serviceNowConnection() {
  return {
    id: 52, name: 'Requirements ServiceNow', provider: 'SERVICENOW', enabled: true, version: 1,
    allowedProjects: [], allowedItemTypes: ['rm_story'], fieldMap: {}, authMode: 'BASIC',
    credentialConfigured: true, credentialAlias: 'SNOW_REQUIREMENTS_READ', endpointHost: 'company.service-now.com',
    visibility: 'OWNER', createdAt: '2026-08-23T10:00:00Z', updatedAt: '2026-08-23T10:00:00Z'
  };
}

function jiraPreview() {
  return {
    previewToken: 'preview-jira-one-time-token', expiresAt: '2026-08-23T22:00:00Z', connector: jiraConnection(),
    items: [{
      provider: 'JIRA_CLOUD', project: 'PAY', externalId: 'PAY-1842', itemType: 'Epic',
      title: 'PAY-1842 checkout authorization contract', content: 'Checkout authorization must preserve account state.',
      sourceRevision: 'etag-9', contentHash: 'sha256-jira-pay-1842', updatedAt: '2026-08-23T09:00:00Z', status: 'Ready',
      acceptanceCriteria: ['Declines are deterministic'],
      provenance: { connectorId: 41, connectorVersion: 3, provider: 'JIRA_CLOUD', project: 'PAY', externalId: 'PAY-1842', sourceRevision: 'etag-9', remoteItemHash: 'sha256-jira-pay-1842', retrievedAt: '2026-08-23T10:30:00Z', normalizationSchema: 'requirement-connector.v1', verificationStatus: 'API_VERIFIED' }
    }],
    pagesFetched: 1, truncated: false,
    verification: { status: 'API_VERIFIED', endpointPolicy: 'Allowlisted Jira Cloud tenant', revisionProof: 'Provider revision is pinned to etag-9', normalizationSchema: 'requirement-connector.v1', warnings: [] }
  };
}

function normalizedPreview() {
  return {
    previewToken: 'preview-normalized-one-time-token', expiresAt: '2026-08-23T22:00:00Z', connector: null,
    items: [
      { provider: 'NORMALIZED_IMPORT', externalId: 'offline-101', itemType: 'Epic', title: 'Offline card replacement epic', content: 'A normalized client-supplied snapshot.', sourceRevision: 'export-7', contentHash: 'sha256-offline-101', status: null, updatedAt: null, acceptanceCriteria: ['Replacement card is active'], provenance: { externalId: 'offline-101', sourceRevision: 'export-7', normalizationSchema: 'requirement-connector.v1', verificationStatus: 'API_UNVERIFIED' } },
      { provider: 'NORMALIZED_IMPORT', externalId: 'offline-102', itemType: 'Story', title: 'Offline audit story', content: 'Audit history remains complete.', sourceRevision: 'export-8', contentHash: 'sha256-offline-102', status: null, updatedAt: null, acceptanceCriteria: [], provenance: { externalId: 'offline-102', sourceRevision: 'export-8', normalizationSchema: 'requirement-connector.v1', verificationStatus: 'API_UNVERIFIED' } }
    ],
    pagesFetched: 0, truncated: false,
    verification: { status: 'API_UNVERIFIED', endpointPolicy: 'Offline normalized payload only', revisionProof: 'Client-supplied revision; no remote proof', normalizationSchema: 'requirement-connector.v1', warnings: ['Approval remains blocked until a configured connector verifies the source.'] }
  };
}

function draftRequirement(id: number, title: string, provider: string, externalId: string, sourceRevision: string, contentHash: string, verificationStatus: string): RequirementDetail {
  return {
    id, title, status: 'DRAFT',
    source: { type: 'API', provider, project: provider === 'JIRA_CLOUD' ? 'PAY' : null, externalId, sourceRevision, contentHash, verificationStatus },
    content: 'Immutable normalized connector snapshot', activeRevisionNo: 0, activeRevision: null,
    revisionHistory: [], events: [], canApprove: false, canReject: false, canAnalyze: true, canClarify: false,
    createdBy: 'requirement-user', createdAt: '2026-08-23T10:31:00Z', updatedAt: '2026-08-23T10:31:00Z'
  };
}

function requirementSummary(detail: RequirementDetail) {
  return { id: detail.id, title: detail.title, status: detail.status, source: detail.source, activeRevisionNo: detail.activeRevisionNo, createdBy: detail.createdBy, createdAt: detail.createdAt, updatedAt: detail.updatedAt, storyCount: 0, testCaseCount: 0, blockerCount: 0 };
}

async function json(route: Route, body: unknown, status = 200) {
  await route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}
