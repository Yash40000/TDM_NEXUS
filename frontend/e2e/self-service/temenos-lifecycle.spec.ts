import { test, expect } from '@playwright/test';

test('verified clone lifecycle requires confirmation and reconciles uncertainty before rewind or release', async ({ page }) => {
  const posts: string[] = [];
  const definition = { name: 'Lifecycle demo', dataSourceId: 1, tables: [{ name: 'CUSTOMER', schema: 'BANK', physical: 'CUSTOMER', key: 'RECID', payload: 'XMLRECORD', fingerprint: 'reviewed', fields: [] }], relationships: [], root: 'CUSTOMER', filterField: 'RECID', operator: 'ALL', value: '', rootLimit: 1 };
  const runs = ['s1', 's2'].map(id => ({ id, status: 'READY', deliveryState: id === 's1' ? 'COMMITTED' : 'NONE', recordCount: 1, stagedRecords: 1, chunkCount: 1, attempt: 1, createdAt: id, message: 'Verified snapshot' }));
  let clone: any = null;
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname;
    const post = route.request().method() === 'POST'; if (post) posts.push(path);
    const reply = (body: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/auth/me') return reply({ authenticated: true, user: { userId: 1, username: 'tester', permissions: ['admin.all'] } });
    if (path.endsWith('/demo')) return reply({ samples: [], dictionary: [] });
    if (path.endsWith('/capabilities')) return reply({ version: 5 });
    if (path === '/api/datasources') return reply([{ id: 1, name: 'Oracle', kind: 'ORACLE', role: 'SOURCE' }]);
    if (path.endsWith('/workspaces')) return reply([{ id: 'workspace', definition, createdAt: 'today' }]);
    if (path.endsWith('/executions')) return reply(runs);
    if (path.endsWith('/records')) return reply({ total: 1, records: [] });
    if (path.endsWith('/deliveries')) return reply([{ id: 'plan', executionId: 's1', targetDataSourceId: 2, status: 'COMMITTED', message: 'Verified delivery', tables: [], checks: [] }]);
    if (path.endsWith('/clones')) {
      if (!post) return reply(clone ? [clone] : []);
      expect(route.request().postDataJSON()).toEqual({ deliveryPlanId: 'plan', name: 'QA clone', confirmed: true });
      clone = { id: 'clone', name: 'QA clone', status: 'RESERVED', currentExecutionId: 's1', activeOperationId: null, bookmarks: [{ id: 'baseline', name: 'Initial verified baseline', executionId: 's1' }], operations: [] };
      return reply(clone);
    }
    if (path.endsWith('/changes')) {
      const body = route.request().postDataJSON(); const rewind = !!body.bookmarkId;
      clone.operations.unshift({ id: rewind ? 'rewind' : 'refresh', kind: rewind ? 'REWIND' : 'REFRESH', status: 'READY', beforeExecutionId: clone.currentExecutionId, afterExecutionId: rewind ? 's1' : body.executionId, message: 'Review frozen XML-only plan' });
      return reply(clone);
    }
    if (path.endsWith('/apply')) {
      expect(route.request().postDataJSON()).toEqual({ confirmed: true });
      const op = clone.operations.find((o: any) => path.includes(`/${o.id}/`));
      if (op.kind === 'REFRESH') { op.status = 'UNCERTAIN'; clone.status = 'UNCERTAIN'; clone.activeOperationId = op.id; }
      else { op.status = 'COMMITTED'; clone.currentExecutionId = op.afterExecutionId; }
      return reply(clone);
    }
    if (path.endsWith('/reconcile')) { clone.operations[0].status = 'COMMITTED'; clone.currentExecutionId = 's2'; clone.status = 'RESERVED'; clone.activeOperationId = null; return reply(clone); }
    if (path.endsWith('/release')) { expect(route.request().postDataJSON()).toEqual({ confirmed: true }); clone.status = 'RELEASED'; return reply(clone); }
    return reply([]);
  });
  await page.goto('/temenos-masking'); await page.getByRole('tab', { name: 'Connected workspace' }).click();
  await page.getByRole('textbox', { name: 'Saved XML workspace' }).fill('Lifecycle'); await page.getByRole('option', { name: /Lifecycle demo/ }).click();
  await page.getByRole('textbox', { name: 'Saved extraction' }).click(); await page.getByRole('option', { name: /^s1/ }).click();
  await page.getByText('Reserve a committed clone delivery', { exact: true }).click();
  await page.getByRole('textbox', { name: 'Committed delivery to reserve' }).click(); await page.getByRole('option', { name: /Target 2/ }).click();
  await page.getByLabel('Reserved clone name', { exact: true }).fill('QA clone');
  await expect(page.getByRole('button', { name: 'Verify baseline & reserve clone' })).toBeDisabled();
  await page.getByLabel('Reserve these target tables and retain their frozen snapshot evidence until release').check();
  await page.getByRole('button', { name: 'Verify baseline & reserve clone' }).click();
  await page.getByRole('textbox', { name: 'Fresh snapshot for refresh' }).click(); await page.getByRole('option', { name: /^s2/ }).click();
  await page.getByRole('button', { name: 'Plan refresh', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Apply reviewed refresh' })).toBeDisabled();
  await page.getByLabel(/Confirm refresh of XML only/).check(); await page.getByRole('button', { name: 'Apply reviewed refresh' }).click();
  await expect(page.getByText('An operation is unresolved.', { exact: false })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Release clone reservation' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Reconcile frozen states · read only' }).click();
  await page.getByRole('textbox', { name: 'Bookmark to rewind' }).click(); await page.getByRole('option', { name: 'Initial verified baseline' }).click();
  await page.getByRole('button', { name: 'Plan rewind', exact: true }).click();
  await page.getByLabel(/Confirm rewind of XML only/).check(); await page.getByRole('button', { name: 'Apply reviewed rewind' }).click();
  await page.getByText('Release reservation (keep target data)', { exact: true }).click();
  await page.getByLabel('Release the table reservation and retention holds; do not delete target records').check();
  await page.getByRole('button', { name: 'Release clone reservation' }).click();
  await expect(page.getByText('Reservation released.', { exact: false })).toBeVisible();
  expect(posts.filter(p => p.endsWith('/apply'))).toHaveLength(2);
  expect(posts.filter(p => p.endsWith('/reconcile'))).toHaveLength(1);
  expect(posts.filter(p => p.endsWith('/release'))).toHaveLength(1);
  expect(posts.some(p => p.endsWith('/load'))).toBe(false);
});
