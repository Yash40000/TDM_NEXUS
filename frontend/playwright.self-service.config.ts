import { defineConfig, devices } from '@playwright/test';

const baseURL = process.env.SELF_SERVICE_REQUIREMENTS_BASE_URL?.trim() || 'http://127.0.0.1:3013';

export default defineConfig({
  testDir: './e2e/self-service',
  outputDir: './test-results/self-service-requirements/artifacts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  forbidOnly: true,
  timeout: 90_000,
  expect: { timeout: 20_000 },
  reporter: [['list']],
  webServer: {
    command: 'npm.cmd run dev -- --hostname 127.0.0.1 --port 3013',
    url: baseURL,
    reuseExistingServer: true,
    timeout: 180_000,
    env: {
      ...process.env,
      FORGETDM_API_BASE: process.env.FORGETDM_API_BASE?.trim() || 'http://127.0.0.1:8099',
      FORGETDM_NEXT_DIST_DIR: '.next-self-service-e2e'
    }
  },
  use: {
    ...devices['Desktop Edge'],
    baseURL,
    channel: 'msedge',
    headless: true,
    serviceWorkers: 'block',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure'
  }
});
