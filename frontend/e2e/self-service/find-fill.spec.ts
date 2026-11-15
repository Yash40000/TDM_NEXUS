import { expect, test } from '@playwright/test';

test('QA reviews AI criteria, reserves exact connected records and sees a shortfall', async ({ page }) => {
  const writes: string[] = [];
  let indexed = false;
  const preview = {
    id: '11111111-1111-4111-8111-111111111111', entityId: 19, environmentId: 5,
    requestedCount: 50, availableCount: 10, matchingCount: 12, alreadyReservedCount: 2,
    shortfall: 40, status: 'PREVIEW', coverage: 'Registered QA target',
    reservationId: null, generationId: null,
    nearMatches: [{ id: '33333333-3333-4333-8333-333333333333', rootKey: { id: 101 }, matchedConditions: 1, totalConditions: 2, unmetCriteria: ['status needs 2 matching rows'] }],
  };
  await page.route('**/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    const reply = (value: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(value) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: {
      userId: 7, username: 'tester', displayName: 'Tester', roles: ['ADMIN'], groups: [],
      permissions: ['admin.all', 'assistant.use', 'datascope.read', 'datascope.manage', 'reservation.manage', 'synthetic.run', 'unstructured.read', 'unstructured.run'],
    } });
    if (path === '/api/agent/requirements' || path === '/api/self-service/find-fill') return reply([]);
    if (path === '/api/agent/requirements/ai-options') return reply({ hostedEgressEnabled: true, options: [] });
    if (path === '/api/self-service/architecture-generation/architectures') return reply([{ entityId: 19, name: 'Customer 360', status: 'PUBLISHED', applicationCount: 2, tableCount: 3 }]);
    if (path === '/api/environments') return reply([{ id: 5, name: 'SIT', active: true, maxEntitiesPerTask: 1000, maxReservationDays: 7, connections: [{ applicationKey: 'core', dataSourceId: 30, schemaName: 'qa' }] }]);
    if (path === '/api/api-flows') return reply([{ id: '22222222-2222-4222-8222-222222222222', name: 'Adjust QA account', kind: 'GENERATE', entityId: 19, status: 'PUBLISHED', version: 2, publishedVersion: 2 }]);
    if (path === '/api/api-flows/22222222-2222-4222-8222-222222222222') return reply({ id: '22222222-2222-4222-8222-222222222222', name: 'Adjust QA account', kind: 'GENERATE', entityId: 19, status: 'PUBLISHED', version: 2, publishedVersion: 2, definition: { inputs: { environmentId: 0, id: 0, status: 'ACTIVE' } } });
    if (path === '/api/api-flows/runs/44444444-4444-4444-8444-444444444444') return reply({ id: '44444444-4444-4444-8444-444444444444', status: 'PENDING_APPROVAL' });
    if (path === '/api/self-service/find-fill/fields/19') return reply([{ memberId: 10, column: 'state', label: 'State' }, { memberId: 11, column: 'status', label: 'Account status' }]);
    if (path === '/api/self-service/find-fill/index/19/5' && method === 'GET') return reply({ snapshotId: indexed ? 'index-1' : null, entityId: 19, environmentId: 5, rootCount: indexed ? 12000 : 0, rowCount: indexed ? 24000 : 0, refreshedAt: indexed ? '2026-11-15T10:00:00Z' : null, current: indexed });
    if (path === '/api/self-service/find-fill/index/19/5/refresh' && method === 'POST') { indexed = true; writes.push('refresh-index'); return reply({ snapshotId: 'index-1', entityId: 19, environmentId: 5, rootCount: 12000, rowCount: 24000, refreshedAt: '2026-11-15T10:00:00Z', current: true }); }
    if (path === '/api/unstructured/profiles') return reply([]);
    if (path === '/api/self-service/find-fill/interpret' && method === 'POST') {
      writes.push('interpret');
      return reply({ entityId: 19, count: 50, conditions: [{ memberId: 10, column: 'state', operator: 'EQ', value: 'NY' }, { memberId: 11, column: 'status', operator: 'EQ', value: 'ACTIVE' }], minimumMatchingRows: { 11: 2 }, unresolved: [], explanation: 'Matched the reviewed customer and account fields' });
    }
    if (path === '/api/self-service/find-fill/search' && method === 'POST') {
      writes.push('search'); return reply(preview);
    }
    if (path.endsWith('/adjustment') && method === 'POST') {
      writes.push('adjustment');
      const body = route.request().postDataJSON();
      expect(body.inputs).toMatchObject({ environmentId: 5, id: 101, status: 'ACTIVE' });
      return reply({ id: '55555555-5555-4555-8555-555555555555', previewId: preview.id, candidateId: body.candidateId, flowId: body.flowId, runId: '44444444-4444-4444-8444-444444444444', status: 'PENDING_APPROVAL', count: 1 });
    }
    if (path.endsWith('/reserve') && method === 'POST') {
      writes.push('reserve'); return reply({ ...preview, status: 'RESERVED', reservationId: 45 });
    }
    if (path.endsWith('/catalog') || path.endsWith('/orders') || path.endsWith('/products') || path.endsWith('/candidates')) return reply([]);
    if (path.endsWith('/metrics')) return reply({ visibleRequests: 0, statusCounts: {}, averageFulfillmentSeconds: 0, scope: 'USER' });
    return reply({});
  });

  await page.goto('/self-service');
  await page.getByRole('tab', { name: 'Find & fill QA data' }).click();
  await page.getByLabel('QA requirement').fill('Find 50 customers in NY with at least 2 active accounts');
  await page.getByRole('textbox', { name: 'Model provider' }).click();
  await page.getByRole('option', { name: 'Groq' }).click();
  await page.getByLabel('Session API key').fill('test-key');
  await page.getByRole('checkbox', { name: /I agree to send/ }).check();
  await page.getByRole('button', { name: 'Suggest search criteria' }).click();
  await expect(page.getByText('Architecture #19')).toBeVisible();
  expect(writes).toEqual(['interpret']);
  await page.getByRole('button', { name: 'Apply to form for review' }).click();
  await page.getByRole('textbox', { name: 'QA environment' }).click();
  await page.getByRole('option', { name: 'SIT' }).click();
  await page.getByRole('button', { name: 'Refresh QA index' }).click();
  await expect(page.getByText(/QA search snapshot · 12000 connected roots/)).toBeVisible();
  await expect(page.getByLabel('Value 1')).toHaveValue('NY');
  await expect(page.getByLabel('Value 2')).toHaveValue('ACTIVE');
  await page.getByRole('button', { name: 'Search QA records' }).click();
  await expect(page.getByText('Still needed')).toBeVisible();
  await page.getByRole('textbox', { name: 'Near-match record' }).click();
  await page.getByRole('option', { name: /id 101/ }).click();
  await page.getByRole('textbox', { name: 'Published application flow' }).click();
  await page.getByRole('option', { name: 'Adjust QA account · v2' }).click();
  await expect(page.getByRole('link', { name: 'Open flow design' })).toHaveAttribute('href', '/flow-studio?flowId=22222222-2222-4222-8222-222222222222');
  await expect(page.getByRole('textbox', { name: 'environmentId' })).toHaveValue('5');
  await page.getByRole('button', { name: 'Request reviewed adjustment' }).click();
  await expect(page.getByRole('button', { name: 'Approve frozen run' })).toBeVisible();
  await page.getByRole('button', { name: 'Reserve 10 connected entities' }).click();
  await expect(page.getByRole('button', { name: 'Release reservation #45' })).toBeVisible();
  expect(writes).toEqual(['interpret', 'refresh-index', 'search', 'adjustment', 'reserve']);
});
