import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './e2e/api-flow',
  outputDir: './test-results/api-flow/artifacts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  forbidOnly: true,
  timeout: 90_000,
  expect: { timeout: 20_000 },
  reporter: [['list'], ['json', { outputFile: 'test-results/api-flow/results.json' }]],
  use: {
    ...devices['Desktop Edge'],
    baseURL: process.env.API_FLOW_UI_BASE_URL?.trim() || 'http://localhost:3000',
    channel: 'msedge',
    headless: true,
    serviceWorkers: 'block',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure'
  }
});
