# Forge reusable test projects — version 1

These are starter repositories, not a claim to cover every application or test scenario.
The Forge library downloads source only. Managed test execution, CI agents, report import,
database assertions, entity-data provisioning and automatic story-to-test mapping are
not yet wired to these templates. Do not confuse download availability with runner readiness.

## Setup and boundaries

Use a dedicated test environment you are authorized to exercise. Set `FORGE_TEST_BASE_URL`
to its HTTP(S) origin, without credentials. Supply credentials via a secret manager or local
environment, never in source files. These templates deliberately do not acquire credentials
or retrieve production data. Browser navigation can itself trigger application side effects;
review the target and test cases before running. Restrict egress in your test worker.

Each folder is independently downloadable and versioned with Forge source. Add your own cases
and assertions; a generic page-load assertion cannot validate a business process. Use published
Forge entity releases as governed test fixtures, not direct admin database credentials.
The future runner must resolve authorized entity/release versions, not copy secrets into ZIPs.

## Playwright

Node.js 20+ recommended. Run `npm install`, commit the resulting lockfile in your test repository,
then `npx playwright install chromium`. Edit `cases.json`, set the base URL, and run `npm test`.
Alternatively set `FORGE_BROWSER_CHANNEL=msedge` or `chrome` to use that installed
browser. `FORGE_TEST_ARTIFACTS` can direct reports outside the template repository.
The default suite uses Chromium and one worker. Add projects for Firefox/WebKit/devices when
their browsers are installed. API cases are GET-only; add explicitly reviewed write/cleanup
fixtures for state-changing scenarios. Reports: `reports/junit.xml`, HTML, traces/screenshots
on failure. Reports may contain sensitive page or HTTP data: protect access and retention.

## WebdriverIO

Run `npm install`, commit the generated lockfile, then `npm test` with Chrome installed.
Edit `cases.json`. Mocha drives one browser at a time; JUnit evidence goes to `reports/`.
Driver acquisition may require network access. Review package lockfiles before CI use.

## Selenium Java

Requires JDK 17+, Maven and a separately managed Selenium Grid. Set `SELENIUM_REMOTE_URL`
and `FORGE_TEST_BASE_URL`. Edit `cases.properties`, then run `mvn test`.
No Grid or browser service is started by this project. Reports: `target/surefire-reports`.

## k6

Install k6 separately. Set `FORGE_ALLOW_LOAD_TEST=true` only after reviewing the target.
`k6 run load.js` runs one virtual user for ten seconds. `FORGE_LOAD_PROFILE=load` uses five
virtual users for thirty seconds. The included limits are intentionally small. For stress,
spike, soak or distributed tests, review capacity, rate budgets, abort thresholds and isolation
before defining larger profiles on dedicated workers. `FORGE_TEST_PATH` defaults to `/`.
The script enforces status assertions and p95/error thresholds. Summary: `reports-summary.json`.

## Coverage planning

Build a requirement-to-case matrix covering positive, negative, boundary, role/permission,
cross-browser, accessibility, visual, API contract, data integrity, resilience and performance
cases. Some cases need manual decisions, fixture data, application selectors or test oracles;
an agent must identify those gaps rather than invent expected results. Security tests and
large load tests require separately scoped approval. Failed/skipped/blocked are not passed.

## Primary references

- https://playwright.dev/docs/test-projects
- https://playwright.dev/docs/api-testing
- https://playwright.dev/docs/test-reporters
- https://webdriver.io/docs/frameworks/
- https://webdriver.io/docs/configuration/
- https://www.selenium.dev/documentation/grid/
- https://grafana.com/docs/k6/latest/using-k6/thresholds/
