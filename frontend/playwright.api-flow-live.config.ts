import { defineConfig, devices } from '@playwright/test';

// Opt-in: real authenticated writes go only to the installed isolated banking demo.
export default defineConfig({
  testDir: './e2e/api-flow-live',
  outputDir: './test-results/api-flow-live/artifacts',
  workers: 1, retries: 0, timeout: 180_000, expect: { timeout: 30_000 },
  reporter: [['list'], ['json', { outputFile: 'test-results/api-flow-live/results.json' }]],
  use: { ...devices['Desktop Edge'], channel: 'msedge', headless: true,
    baseURL: process.env.API_FLOW_UI_BASE_URL || 'http://127.0.0.1:3000',
    trace: 'off', screenshot: 'only-on-failure' }
});
