# Entity Architecture and Self Service improvement review

Date: 2026-09-09

## Scope and repository safety

Work was performed in `C:\Users\ForgeTDM_V1\forgetdm-private-complete-main`.
Existing unrelated working-tree changes were preserved. No commits or pushes were performed.
The user first approved an isolated frontend on port 3013 for mocked browser verification,
then explicitly authorized normal service startup/restart. Frontend 3000 and backend 8088 now
use the canonical workspace and existing metadata database; additive migrations V103/V104
applied on startup. No user source/target provisioning, restore or CDC capture was triggered.

The current requirement explicitly includes both subsetting existing data and generating data
for individual test cases. This extends the earlier extraction-only requirement, without relaxing
approval, privacy, publication, permission, or hosted-model consent boundaries.

## Implemented improvements

### Entity Architecture

- Separated document/navigation actions from canvas editing actions; reduced repeated guidance.
- Added searchable canvas navigation by table, application, database, and schema, including
  duplicate-table disambiguation and an application-level Locate action.
- Improved fitting and locating widely separated application layouts.
- Kept full table titles visible and protected published layouts until explicit Edit.
- Fixed identity connectors referencing nonexistent handles and missing collapsed anchor ports.

### Plan and provision

- Compacted saved-job/history, row-count, generation, and baseline-readiness controls.
- Added application-route search without changing the actual execution scope.
- Kept readiness and Save job / Build plan controls together in a sticky footer.
- Made blockers expandable and protected run name, environment, and operation outside Targets.
- Prevented an unrelated refreshed plan response from replacing the active plan.
- Matched file-output readiness to backend capabilities: managed XLSX/CSV/JSON/SQL output
  is allowed for SUBSET_MASK as well as supported synthetic receivers; unsupported operation
  and receiver combinations remain blocked. Required physical column mappings remain explicit.

### Self Service

- My requests and Approvals now reflect actual requirements, with searchable saved requests.
- Approved requests resume at Run & download; per-case outcomes expose architecture, operation,
  count semantics, and output format.
- Each case keeps its own EXTRACT or GENERATE mode, count, criteria, selected architecture,
  plan, and result; old revision artifacts cannot masquerade as the current revision's output.
- EXTRACT retains typed root selection and privacy/traversal checks.
- GENERATE compiles the approved published generators into the existing SYNTHETIC engine with
  FRESH identities and an exact count per included table. It additionally requires `synthetic.run`
  at plan creation and launch. Column rules cannot be arbitrarily rewritten by a requester.
- The deterministic fallback preserves explicitly listed cases and creates concrete evidence
  checks. Unsupported parts of compound criteria and unresolved business questions remain blockers.
- Source XML/JSON mentions no longer override an explicitly requested spreadsheet delivery format.
- Downloads appear before expandable technical scope and evidence panels; expired artifacts do
  not expose an active download action.
- Mixed-case summaries and format descriptions remain case-specific; CSV output is not described
  as a workbook. The compact five-stage navigation exposes the active step to assistive technology.
- Aligned page navigation with existing permissions so authorized catalog managers and requirement
  users can enter Self Service without an unrelated provisioning-read permission. Individual APIs
  still enforce their own permissions; this does not grant execution or approval access.

### Processing and recovery hardening

- Exact approved artifact extraction checks the root rows actually read before publication and
  rechecks the frozen root predicate on selected keys before masking. Deleted/rekeyed roots and
  roots that cease matching the predicate cannot produce a successful underfilled artifact.
- Related-table rows cannot satisfy the root quota; identical masked projections are still separate
  source rows. Ordinary non-exact extraction semantics remain unchanged.
- A lost launch acknowledgement retains the durable fulfillment claim and exposes pending
  confirmation with Refresh. It does not authorize a new plan or repeated launch.
- Reconciliation checks active/unresolved children before accepting an aggregate failure as
  retryable, rechecks historical failed attempts, and retains optional-completion warning evidence.
- A permanently unknown launch outcome needs operator reconciliation; no automatic replay is
  permitted while the original execution may still be running.

## Backend verification

The initial compilation completed for 383 main and 193 test sources. The following focused suites
passed with zero failures, errors, or skipped tests (105 tests):

| Suite | Tests |
| --- | ---: |
| RequirementAnalysisEngineTest | 24 |
| RequirementCapabilityMatrixTest | 8 |
| RequirementAnalysisControllerTest | 4 |
| RequirementAnalysisServiceTest | 7 |
| RequirementFulfillmentServiceTest | 11 |
| RequirementGenerationFulfillmentTest | 10 |
| RequirementAnalysisMigrationTest | 2 |
| BusinessEntityEnterpriseServiceTest | 25 |
| ProvisioningExplicitFieldContractTest | 14 |

The generation integration test uses real H2 persistence and migrations V99/V101/V102/V103.
It verifies frozen operation/count contracts, checker evidence, launch claiming, duplicate-launch
rejection, completion synchronization, permission denial, uncertain launch acknowledgements,
historical false failures, and optional/required child status handling. Artifact extraction tests
perform actual H2 reads after source rows or statuses change. Artifact storage and downstream
execution boundaries remain mocked; this is not evidence of live PostgreSQL/Oracle generation
or actual downloadable data. This initial Maven pass completed successfully in 1 minute 39 seconds.

The final combined Maven regression supersedes the initial count above: **427 tests passed,
zero failures/errors/skips**, including column-rule validation, preview/permissions, requirement
fulfillment, entity execution/output contracts, snapshot compensation, virtualization security,
CDC persistence/driver feedback, lifecycle ordering and criteria provenance. It completed on
2026-09-09 at 14:55 Eastern in 5 minutes 8 seconds. Tests use bounded H2/provider/network fixtures
unless documented otherwise; this is not a live multi-database or hosted-model qualification.

## Browser verification and repeatability

`frontend/playwright.workflow-quality.config.ts` runs against an already-running isolated frontend
(`FORGETDM_UI_TEST_URL`, default `http://127.0.0.1:3013`). It does not start or stop services.
The browser tests mock API responses and use one worker to limit resource use.

Relevant suites:

- `frontend/e2e/entity-architecture/entity-architecture.spec.ts`
- `frontend/e2e/entity-architecture/entity-operation-column-mapping.spec.ts`
- `frontend/e2e/self-service/requirement-studio.spec.ts`

The browser fixtures are synthetic test scenarios, not screenshots or results from the user's
live database. TypeScript checks run separately from browser tests.

Initial browser result: 27 distinct tests passed: all 11 canvas regressions, the Plan and provision
column-mapping/frozen-review regression, and all 15 Requirement Studio regressions. The final
complete 15-case Requirement Studio run passed in 1.9 minutes. Coverage includes mixed
extraction/generation outputs, current-revision isolation, permissions, approvals, downloads,
uncertain launch responses, and responsive layout checks at 1280px and 900px.

Final browser verification supersedes that initial count: **55 distinct scenarios passed across
the broad run and targeted reruns**. This was not a single uninterrupted 55-test pass. Coverage
also includes searchable field-rule previews, in-place targets, output receivers and file naming,
sample evidence, publication visibility, connector import, catalog publication and CDC history
retention. Cold Next.js route compilation caused timeouts; routes were warmed and rerun. Stale
fixtures were updated to provide required metadata and explicitly save column mappings, without
bypassing production readiness/approval checks. The final two-test run passed at 15:19 Eastern.

Local browser artifacts (ignored by Git):

- `frontend/test-results/workflow-quality-final-20260909`
- `frontend/test-results/workflow-quality-rerun-20260909`
- `frontend/test-results/workflow-quality-final-two-20260909`

The scoped frontend TypeScript verification (`tsc --noEmit --incremental false -p
tsconfig.codex-check.json`) passed after the production changes. Normal `next-env.d.ts` references
the normal `.next` directory. The isolated `.next-self-service-e2e` cache is now ignored by Git and
excluded from the normal TypeScript project to avoid test-build type contamination. The isolated
server was stopped after verification; the normal frontend and backend were left running.
The default-project `tsc --noEmit --incremental false` also passed after that exclusion. Final
health checks returned HTTP 200 for `/entity-architecture` and `/self-service` on port 3000 and
HTTP 200/UP for backend readiness on port 8090 (application API on port 8088). Scoped Git
whitespace checks passed. Playwright discovery confirms 55 scenarios in 16 files.

## Deployment and remaining boundaries

- On the authorized backend startup, Flyway applied
  `V103__requirement_generation_fulfillments.sql`. It extends the operation constraint without
  rewriting completed extraction evidence or changing V102's checksum.
- Live hosted-model analysis, PostgreSQL/Oracle execution, and actual output-file content were
  not verified in this pass. The normal backend and frontend are now running; the existing
  PostgreSQL metadata database was reused, not replaced with a demo database. A later controlled
  backend restart also applied V104 for CDC durability and passed readiness checks. The combined
  final backend regression passed 427 tests with zero failures, errors or skips.
- Generation uses published scalar rules. New negative-case, distribution, temporal, structured
  payload, or other business-specific generation conditions require reviewed enforceable mappings.
  Unsupported conditions are not silently treated as successfully generated data.
- Cross-application extraction remains blocked where a coordinated root-key manifest is required;
  per-application selection is not a substitute for a coherent cross-database extract.
- Actual root-count and predicate validation do not establish a consistent source snapshot.
  Same-count changes to other values and relationship drift still require coordinated source
  boundaries and output-level relationship verification.
- The requirement-download path supports managed XLSX/CSV/JSON/SQL artifacts. Arbitrary XML/XSD,
  API receivers, and direct database receivers are not implemented by this workflow.
- Hosted models retain the existing consent/egress boundary and receive requirement/test context,
  not private architecture metadata. Deterministic grounding and approval remain authoritative.
