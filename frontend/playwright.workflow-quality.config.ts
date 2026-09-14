import { defineConfig, devices } from '@playwright/test';

// Requires an explicitly started server. Never starts or stops application services.
export default defineConfig({
  testDir: './e2e',
  testMatch: ['entity-architecture/**/*.spec.ts', 'self-service/**/*.spec.ts', 'cdc/cdc-retention.spec.ts'],
  outputDir: './test-results/workflow-quality',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  forbidOnly: true,
  timeout: 120_000,
  expect: { timeout: 20_000 },
  reporter: [['list']],
  use: {
    ...devices['Desktop Edge'],
    baseURL: process.env.FORGETDM_UI_TEST_URL || 'http://127.0.0.1:3013',
    channel: 'msedge',
    headless: true,
    serviceWorkers: 'block',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure'
  }
});
