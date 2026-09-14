import { expect, test, type Page } from '@playwright/test';

const catalogItem = (kind: 'MASK' | 'GENERATE', name: string, details: Record<string, unknown> = {}) => ({
  id: `${kind}:${name}`, kind, name, label: name, category: 'General', description: `${name} rule`, parameters: [],
  compatibility: 'COMPATIBLE', readiness: 'AVAILABLE', readinessReason: 'Registered local runtime implementation.', dependencies: [], ...details
});
const generatorItems = [
  catalogItem('GENERATE', 'EMAIL', { label: 'Email address', category: 'Identity', description: 'Generate email addresses for customer contact tests.', parameters: [{ key: 'param1', label: 'Email domain', required: true, placeholder: 'example.test' }], example: 'customer@example.test' }),
  catalogItem('GENERATE', 'UUID', { label: 'UUID', category: 'Identity', description: 'Unique identifier shape.' }),
  catalogItem('GENERATE', 'SEQUENCE', { label: 'Numeric sequence', category: 'Numbers', compatibility: 'INCOMPATIBLE', description: 'Numeric sequence for integer fields.' })
];
const maskItems = [
  catalogItem('MASK', 'EMAIL', { label: 'Email mask', category: 'Identity', description: 'Replace email values with masked addresses.' }),
  catalogItem('MASK', 'DIRECT_LOOKUP', { label: 'Direct lookup', category: 'Lookup', description: 'Governed dictionary lookup.', readiness: 'CONTEXT_REQUIRED', readinessReason: 'Configure a lookup definition before execution.', dependencies: ['Requires a governed lookup definition.'], parameters: [{ key: 'param1', label: 'Lookup definition', required: true, placeholder: 'approved_lookup' }] })
];

async function openFields(page: Page, options: { action?: string; value?: string; failedCatalog?: boolean; subfield?: boolean } = {}) {
  const previews: Record<string, unknown>[] = [];
  const catalogRequests: URL[] = [];
  await page.addInitScript((options) => {
    localStorage.setItem('forgetdm.entity-architecture.model-status', JSON.stringify('DRAFT'));
    localStorage.setItem('forgetdm.entity-architecture.applications', JSON.stringify([{ id: 'core', label: 'Banking core', dataSourceId: 7, dataSourceName: 'Bank PostgreSQL', schema: 'core', tables: ['customers'] }]));
    localStorage.setItem('forgetdm.entity-architecture.cross-links', '[]');
    localStorage.setItem('forgetdm.entity-architecture.field-rules', JSON.stringify([
      { id: 'email', sliceId: 'core', table: 'customers', column: 'email', executionAction: options.action || 'GENERATE', generator: options.action === 'MASK' ? null : options.value || 'EMAIL', generatorParam1: 'old.example.test', maskFunction: options.action === 'MASK' ? options.value || 'EMAIL' : null, recommendationSource: 'MANUAL' },
      ...(options.subfield ? [{ id: 'payload-path', sliceId: 'core', table: 'customers', column: 'payload', fieldPath: '$.email', executionAction: 'MASK', maskFunction: 'EMAIL', dataType: 'jsonb' }] : [])
    ]));
  }, options);
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (url.pathname === '/api/auth/me') return json({ authenticated: true, user: { userId: 1, username: 'admin', displayName: 'Admin', roles: ['ADMIN'], permissions: ['admin.all'], groups: [], admin: true } });
    if (url.pathname === '/api/discovery/graph/7') return json({ nodes: [{ id: 'customers' }], edges: [] });
    if (url.pathname === '/api/datasources/7/tables/customers/columns') return json([{ column: 'email', type: 'VARCHAR(80)', nullable: false }, { column: 'payload', type: 'jsonb', nullable: true }]);
    if (url.pathname === '/api/policies/functions') return json(['EMAIL', 'DIRECT_LOOKUP']);
    if (url.pathname === '/api/synthetic/generators') return json([{ name: 'EMAIL', label: 'Email address', category: 'Identity', param1: 'Email domain' }, { name: 'UUID', category: 'Identity' }]);
    if (url.pathname === '/api/entity-architectures/rule-catalog') {
      catalogRequests.push(url);
      if (options.failedCatalog) return json({ message: 'Catalogue temporarily unavailable' }, 503);
      return json({ items: url.searchParams.get('kind') === 'MASK' ? maskItems : generatorItems, total: 3 });
    }
    if (url.pathname === '/api/entity-architectures/rule-catalog/preview') {
      const request = route.request().postDataJSON();
      previews.push(request);
      return json(request.name === 'DIRECT_LOOKUP'
        ? { status: 'CONTEXT_REQUIRED', message: 'This rule requires a governed lookup context; no sample was executed.', samples: [], warnings: ['No database or lookup access was performed.'] }
        : { status: 'PREVIEWED', message: 'Three fabricated sample values.', samples: [1, 2, 3].map((number) => ({ input: null, output: `person${number}@${request.param1}` })), warnings: ['Preview values do not represent production identities.'] });
    }
    return json([]);
  });
  await page.goto('/entity-architecture');
  await page.getByRole('button', { name: 'Field intelligence', exact: true }).click();
  await page.getByRole('button', { name: 'Configure email', exact: true }).click();
  return { previews, catalogRequests };
}

test('generator browse reviews metadata, validates parameters, previews fabricated values and applies only on confirmation', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 1440, height: 1000 });
  const { previews } = await openFields(page);
  const trigger = page.getByRole('button', { name: 'Generator: EMAIL', exact: true });
  await trigger.click();
  const browser = page.getByRole('dialog', { name: 'Choose generator for email', exact: true });
  await expect(browser.getByText('VARCHAR(80)', { exact: true })).toBeVisible();
  await browser.getByRole('button', { name: 'Inspect UUID', exact: true }).click();
  await browser.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(trigger).toBeVisible();

  await trigger.click();
  await browser.getByRole('textbox', { name: 'Search generator library', exact: true }).fill('customer email');
  await expect(browser.getByRole('button', { name: 'Inspect Email address', exact: true })).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Inspect UUID', exact: true })).toHaveCount(0);
  await browser.getByRole('textbox', { name: 'Search generator library', exact: true }).fill('');
  await expect(browser.getByRole('button', { name: 'Inspect Numeric sequence', exact: true })).toHaveCount(0);
  await browser.getByRole('checkbox', { name: 'Hide incompatible types' }).uncheck();
  await browser.getByRole('button', { name: 'Inspect Numeric sequence', exact: true }).click();
  await expect(browser.getByRole('button', { name: 'Apply generator', exact: true })).toBeDisabled();
  await browser.getByRole('button', { name: 'Inspect Email address', exact: true }).click();
  await browser.getByRole('textbox', { name: 'Email domain', exact: true }).fill('');
  await expect(browser.getByRole('button', { name: 'Apply generator', exact: true })).toBeDisabled();
  await browser.getByRole('textbox', { name: 'Email domain', exact: true }).fill('qa.example.test');
  await browser.getByRole('button', { name: 'Try with sample data' }).click();
  await expect(browser.getByText('person1@qa.example.test', { exact: true })).toBeVisible();
  await expect(browser.getByText('person1@qa.example.test', { exact: true })).toBeInViewport();
  expect(previews).toEqual([{ kind: 'GENERATE', name: 'EMAIL', param1: 'qa.example.test', param2: '', dataType: 'VARCHAR(80)', count: 3 }]);
  await page.screenshot({ path: testInfo.outputPath('generator-rule-browser.png') });
  await page.setViewportSize({ width: 680, height: 900 });
  expect(await browser.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(1);
  await browser.getByRole('button', { name: 'Apply generator', exact: true }).click();
  await page.getByRole('button', { name: 'Save rules', exact: true }).click();
  await expect.poll(() => page.evaluate(() => {
    const rule = JSON.parse(localStorage.getItem('forgetdm.entity-architecture.field-rules') || '[]').find((item: { column: string; fieldPath?: string }) => item.column === 'email' && !item.fieldPath);
    return [rule?.generator, rule?.generatorParam1, rule?.confidence ?? null];
  })).toEqual(['EMAIL', 'qa.example.test', null]);
});

test('missing masking rules remain visible and context-dependent lookup is never faked as a sample', async ({ page }) => {
  await openFields(page, { action: 'MASK', value: 'RETIRED_MASK' });
  await page.getByRole('button', { name: 'Masking function: RETIRED_MASK', exact: true }).click();
  const browser = page.getByRole('dialog', { name: 'Choose masking function for email', exact: true });
  await expect(browser.getByText('Current rule is not available for this field', { exact: true })).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Apply masking function', exact: true })).toBeDisabled();
  await browser.getByRole('textbox', { name: 'Search masking function library' }).fill('governed lookup');
  await browser.getByRole('button', { name: 'Inspect Direct lookup', exact: true }).click();
  await expect(browser.getByText('Requires a governed lookup definition.', { exact: true })).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Apply masking function', exact: true })).toBeDisabled();
  await browser.getByRole('textbox', { name: 'Lookup definition', exact: true }).fill('approved_customer_lookup');
  await browser.getByRole('button', { name: 'Try with sample data' }).click();
  await expect(browser.getByText('This rule requires a governed lookup context; no sample was executed.', { exact: true })).toBeVisible();
  await expect(browser.locator('.field-rule-browser-sample-values')).toHaveCount(0);
  await browser.getByRole('button', { name: 'Apply masking function', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Masking function: DIRECT_LOOKUP', exact: true })).toBeVisible();
});

test('catalogue failure is explicit and fallback only lists actual registry names', async ({ page }) => {
  await openFields(page, { failedCatalog: true });
  await page.getByRole('button', { name: 'Generator: EMAIL', exact: true }).click();
  const browser = page.getByRole('dialog', { name: 'Choose generator for email', exact: true });
  await expect(browser.getByText('Detailed rule catalogue unavailable', { exact: true })).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Inspect Email address', exact: true })).toBeVisible();
  await expect(browser.getByText('Review type', { exact: true })).toBeVisible();
  await expect(browser.getByRole('button', { name: 'Inspect Numeric sequence', exact: true })).toHaveCount(0);
  await browser.getByRole('textbox', { name: 'Search generator library' }).fill('nonexistent');
  await expect(browser.getByText('No matching rules', { exact: true })).toBeVisible();
  await browser.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Generator: EMAIL', exact: true })).toBeVisible();
});

test('structured subfield picker does not use the parent JSON datatype as its scalar compatibility', async ({ page }) => {
  const { catalogRequests } = await openFields(page, { subfield: true });
  await page.getByRole('button', { name: 'Configure payload', exact: true }).click();
  const subfield = page.locator('.entity-field-subfield-rule');
  await subfield.getByRole('button', { name: 'Masking function: EMAIL', exact: true }).click();
  const browser = page.getByRole('dialog', { name: 'Choose masking function for payload $.email', exact: true });
  await expect(browser.getByText(/parent column type is not its scalar type/)).toBeVisible();
  await expect.poll(() => catalogRequests.filter((url) => url.searchParams.get('kind') === 'MASK').map((url) => url.searchParams.get('dataType'))).toEqual(['']);
});
