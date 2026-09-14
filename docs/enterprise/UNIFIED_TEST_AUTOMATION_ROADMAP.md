# Unified test automation and agent workflows

Status: initial repository-backed project library implemented; integrated execution
is NOT complete. This document is an acceptance backlog, not a parity claim.

## What code inspection established

Forge's Java executor and standalone Python export implement IF/ELSE and one bounded
repeat region, tested for branch routing, invalid graphs, repeat exhaustion and write
guardrails. `FlowGraphCompilerTest`, `FlowStudioServiceTest` and Python `test_runtime.py`
provide evidence. Nested repeat regions, parallel forks/joins, dynamic map/reduce and
general reusable workflow calls remain absent. Our runtime is not LangGraph.

The flow builder links an existing published Entity Architecture and can retrieve
its structural metadata under Forge access control. That is NOT an agent database
query/provision tool. Forge's data-source and Entity Architecture delivery services
already own connection credentials, mappings, criteria, targets and release evidence;
reuse those contracts rather than create a second unrestricted SQL executor.

## Design decision

Separate planning, orchestration, test execution and evidence. AI proposes bounded
cases and fixture requirements. Reviewed framework code runs in isolated workers,
not inside the Spring Boot process, browser UI or model tool callback. A successful
HTTP call is not a passed test; assertions, thresholds and artifact evidence decide.

User journey: select/import requirements -> review cases and expected outcomes ->
resolve authorized entity version/test data -> preview plan and target -> execute ->
inspect evidence/failures -> download repository and reports -> reuse the suite.

## Coverage families (each needs real acceptance cases)

| Family | Engine/integration direction | Evidence and safeguards |
| --- | --- | --- |
| Web UI and API | Playwright projects/fixtures | Case assertions, browser/device, trace, screenshots, JUnit; isolated contexts |
| Existing JS suites / BDD | WebdriverIO adapters | Mocha/Jasmine/Cucumber suites, bounded concurrency, JUnit |
| Existing Java suites | Selenium + JUnit/Grid | Test results and remote browser lifecycle; isolated workers |
| Performance | k6; evaluate Locust/JMeter adapters next | Smoke/load/spike/stress/soak profiles, p95/p99, throughput, errors, abort budgets |
| API contracts | OpenAPI schema + Pact where appropriate | Provider/consumer contracts, negative/boundary/auth cases; no invented schemas |
| Database and data | Reuse Forge data sources and governed entities | Parameterized reviewed reads, count/key/RI/nullability checks, dialect limits, read-only credentials |
| Accessibility/visual | Playwright with reviewed accessibility/visual plugins | Baseline approval, browser/font environment, violation evidence |
| Mobile | Evaluate Appium worker adapter | Explicit devices/emulators and budgets; not covered by desktop viewport emulation |
| Events/resilience | Dedicated adapters | Timeouts/retries/eventual assertions; scoped failure injection, compensation |
| Agent evaluation | Versioned datasets and deterministic checks plus reviewed rubric | Tool calls, citations, task success, privacy, cost, latency, regression comparisons |

No framework can infer every possible business case. Require traceability from
requirement to test, a reviewed expected result, assumptions, and explicit uncovered,
blocked, skipped and manual-review states. Never turn a missing test oracle into PASS.

## Implementation increments and gates

1. **Repository library (initial implementation):** immutable backend allowlist,
   downloadable source, UI search, explicit download-only state. Templates are basic
   data-driven starters, not comprehensive acceptance suites. Only independently
   exercised engines may be labelled verified.
2. **Suite model:** versioned suite/case/fixture/assertion contracts; a form-based
   case editor with reusable page objects and operation/schema pickers. Import pinned
   repositories by commit, scan dependencies and show changes before execution.
3. **Runner protocol:** leased run ID + immutable suite version + target allowlist +
   secret references + hard CPU/RAM/time limits. Worker allowlisted image digests,
   heartbeats, cancellation, process-tree cleanup, idempotent result submission and
   artifact checksums. Do not allow arbitrary shell commands through an AI node.
4. **Forge data nodes:** choose entity/version and required cases, derive reviewed
   subset/count/generation intent, validate mappings and permissions, provision a
   coordinated release, bind only authorized dataset handles into tests. Parameterized
   DB assertions and row/time budgets; no raw credentials in model prompts or exports.
5. **Execution graph:** test-suite node, fixture setup, IF/ELSE and bounded repeat,
   assertions, report output. Add explicit parallel fork/join and deterministic merge
   semantics before exposing parallel UI handles; define cancellation/error propagation.
6. **Reports:** durable lifecycle, case-level pass/fail/skip/block, JUnit import hardened
   against XML entities/zip traversal, screenshots/traces protected as sensitive data,
   45-day configurable retention and authorized download. No HTML report raw injection.
7. **AI assistance:** break epic/story into cases, use retrieved documents as untrusted
   reference data, suggest fixture criteria, require missing context/expectations via
   human review; benchmark on versioned datasets before auto-running recommendations.
8. **Native connectors:** OAuth consent/scopes/refresh, operation schemas, pagination,
   rate limits, error taxonomy, read/write classification, egress and export parity.
   Generic HTTP presets alone do not satisfy this gate. Add MCP only with explicit
   server/tool trust, schema validation and permission boundaries.

Do not run performance or security tests against public/production systems without
target-specific authorization. Low-memory developer laptops run smoke verification;
distributed and high-volume testing belongs on dedicated workers.

## Primary research, September 9, 2026

- [LangGraph graph API](https://docs.langchain.com/oss/python/langgraph/graph-api):
  conditional edges, Send, Command and parallel state semantics informed the graph gaps.
- [LangGraph persistence](https://docs.langchain.com/oss/python/langgraph/persistence):
  checkpoints support inspection and resumption, beyond merely retaining logs.
- [n8n official flow-logic source](https://github.com/n8n-io/n8n-docs/blob/main/docs/build/flow-logic/README.md):
  splitting, merging, looping and sub-workflows informed the orchestration checklist.
  Several live documentation paths returned missing-page errors; the entire product
  and documentation corpus were NOT inspected.
- [Temporal workflow execution](https://docs.temporal.io/workflow-execution):
  durable orchestration is a separate concern from individual worker activities.
- [Playwright projects](https://playwright.dev/docs/test-projects),
  [API testing](https://playwright.dev/docs/api-testing),
  [reports](https://playwright.dev/docs/test-reporters): reusable suites and evidence.
- [WebdriverIO frameworks](https://webdriver.io/docs/frameworks/) and
  [configuration](https://webdriver.io/docs/configuration/): framework adapters and concurrency.
- [Selenium Grid](https://www.selenium.dev/documentation/grid/): remote browser workers.
- [k6 thresholds](https://grafana.com/docs/k6/latest/using-k6/thresholds/): measurable performance gates.
- [Pact](https://docs.pact.io/getting_started/how_pact_works): consumer/provider contract evidence.
- [Locust](https://docs.locust.io/en/stable/index.html): additional performance-engine candidate.
