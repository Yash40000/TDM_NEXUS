# Environments and reusable data tasks

This guide describes backlog items 5 through 8: managed environments, business-parameter indexing, reusable Tasks and follow-up actions. Tasks now adopts saved jobs, entity templates, plans, flows and supported mapping pipelines into one execution, scheduling and history screen. Existing specialized editors remain available; the underlying engines retain their safety and approval rules. Adoption is explicit because assigning an old definition to the wrong environment could redirect data.

## Current scope

| Item | Implemented | Supported boundaries |
| --- | --- | --- |
| Environments | Owners/testers, global AND environment permissions, quotas, application routes, policy defaults, revisions, physical alias checks, managed-target guards on direct mapping and CDC writes | External services and scripts remain separate trust boundaries; physical identity checks fail closed when unavailable |
| Business parameters | Reviewed non-PII columns, queued bounded source acquisition, SQL distinct/count/cardinality queries, freshness checks, frozen indexed extract/clone/reload | Counts cover captured entities; acquisition is limited to 5,000 roots per request; no production-scale benchmark claimed |
| Tasks | Explicit idempotent adoption, legacy schedule transfer/history import, reusable entity templates, frozen mapping pipelines, one history/scheduling screen, uncertain-run closure | Specialized definition editors remain; unsupported legacy SQL must be redesigned, not silently executed |
| Then run | Ordered webhooks/notifications, approved API flows, allowlisted scripts, durable outcomes and recovery UI | At-least-once webhooks need receiver deduplication; uncertain effects require investigation, never automatic replay |

## Start using the screens

1. Back up the metadata database and deploy the updated backend and frontend together. Flyway adds V122 through V125. On this development machine the metadata backup is `_backups/task-convergence-20260929/metadata.dump`, and V125 has been applied. Never alter an already applied migration.
2. Open `/environments`. An administrator creates an environment, adds owners/testers, selects the permitted actions and sets entity and reservation-duration limits. Register each application's connection and explicit schema. The creator becomes an owner unless already listed.
3. Choose a managed environment in Entity Architecture's Plan and provision screen, or open `/tasks` and create a task from a saved definition. Existing plans must be rebuilt with the environment ID; changing an environment invalidates its frozen plan revision.
4. In **New task**, choose the action, saved definition and environment. Saving adopts the definition and imports available history without executing it. A DataScope schedule is disabled and transferred in the adoption transaction; an explicit new schedule takes precedence. Once adopted, its old manual-run and schedule-enable paths direct the user to Tasks. Adopt when the legacy engine has no in-flight run. Self-service remains a separate governed workflow.
5. Use History to inspect the engine run and hook states. A completed submission is not necessarily a completed load: the task polls the actual engine outcome.

The task form supports indexed extracts/clones/reloads, DataScope jobs, saved generation jobs, approved entity plans, reusable entity templates, mapping pipelines, published API flows, clone, reload, delete and reserve. Clone/reload/delete require explicit captured data or business keys, a destination and a preview. This form routes lifecycle operations to one registered destination; the underlying lifecycle API retains its separate route support.

## Environment permission rules

Environment membership never replaces global RBAC. Both checks must pass, including for administrators. An owner has environment actions, but still needs the corresponding global permission. Testers receive only their selected actions.

- Read uses `datascope.read`; load/extract use `provision.run`; generation uses `synthetic.run` (saved generation definitions also need `synthetic.read`).
- Reserve uses `reservation.manage`; clone/delete/environment management use `datascope.manage`.
- A Task run also requires `provision.run`.
- Replace, truncate, drop and reload operations require environment Delete permission in addition to the operation's normal permission.
- Disabling an environment prevents new work but does not prevent an authorized user from releasing an existing reservation.

The provisioning and synthetic-generation entry points, entity lifecycle operations, capsule provisioning and entity reservations check registered environment targets. Older callers cannot omit the environment when using a registered connection. Queued provisioning and generation recheck the current owner's access before their worker begins. Environment reservations use the environment's application routes, without modifying the published entity's source members.

Managed provisioning requires a positive bounded subset plan. Unbounded bulk copies and partition exchange are refused. The quota is a root-entity cap for subset/lifecycle operations; saved synthetic jobs are conservatively checked against their total planned table rows. A synthetic job's count is controlled by its approved saved definition, not silently overridden by Task parameters.

An explicit environment must use its registered connection IDs and schemas. Omitting the environment also checks the server-reported database identity, so a second datasource alias does not make a registered database unmanaged. PostgreSQL, Oracle, SQL Server and MySQL have identity queries; H2 uses its database URL. Unsupported engines or an unavailable identity check fail closed rather than assuming isolation. Physical identity matching is conservative, not a network/security sandbox: service proxies and failover topologies require deployment-specific validation. External scripts and API services still need their own destination permissions. Direct mapping loads and CDC database apply cannot bypass a managed destination by omitting its environment; use a governed task or an explicitly supported engine route instead.

## Business parameter selection

In Tasks, select **Select business data**, choose the entity and configure only explicitly reviewed non-PII fields. For example, index the customer's `state` and account `status`. Filter state to `NY`, status to `ACTIVE`, and set the account member's minimum matching rows to `2`.

The result counts accessible captured entities whose indexed member rows satisfy the conditions. Conditions on the same member must match the same row; minimum cardinality applies to that member. Conditions across members must hold for the same captured entity. Equality and inequality are supported by the API; the initial screen exposes equality.

Counts and dropdown values do not query the source. Index refresh reads stored capsule payloads; only the metadata picker used during configuration accesses source column metadata. Capsule capture, restore and retirement publish index-refresh events. Stale versions, stale/drifted watermarks, expired freshness budgets, reference-only/truncated fragments and revoked capsule access are excluded.

Known discovery findings, manually governed sensitive/masked fields, key columns and obvious sensitive/free-text names cannot be indexed. New sensitive findings invalidate the corresponding stored index values when checked. Review is still necessary: absence of a discovery finding does not prove a column is non-PII. Member/field deletion also removes its indexed values.

**Coverage is captured capsules only, not all eligible production entities.** Filtering now uses SQL `EXISTS`, distinct-value queries and `COUNT(DISTINCT row_no)` rather than loading all parameter rows into Java. Capsule authorization and freshness are still checked individually; this is not a claim of constant-time counts or production-scale performance.

### Acquire source coverage

The business selection panel has an explicit source-capture section. Choose a policy, a limit of 1–5,000 root entities, and confirm the source read. `POST /api/business-entities/{id}/parameter-index/acquisitions` accepts `policyId`, `limit` and `confirmSourceRead`; GET lists that user's capture jobs. The worker reads bounded root keys in key order, uses the normal masked capsule/traversal engine and updates the index. Read-only dropdown/count calls never queue acquisition. Completed captures remain available if a later capture fails, with PARTIAL reported honestly. This is a bounded initial acquisition, not an automatic full-production crawler or paginated scan; each request starts at the first root key. Captures use a 60-minute freshness budget and can then be synchronized through the existing capsule workflow.

### Use an indexed selection in a task

After selecting filters, choose **Use selection for extract task**, select an environment and save. `INDEX_EXTRACT` tasks have type `EXTRACT`; they require global `provision.run`, environment Extract permission and capsule READ access. A run reevaluates the saved criteria against the index, takes at most the requested count in capsule-ID order and freezes the exact matching versions and content hashes. A scheduled run evaluates the criteria anew; an existing run's download never switches to the latest version.

Run history offers **Download JSON** after successful extraction, including when a subsequent hook fails. Each captured entity contains its application/schema/table rows. Filters select whole captured entities, not individual rows within their member tables. This preserves the captured relationship footprint; it does not independently certify referential integrity or generate missing records.

Extraction requires every entity member to have a complete masked capture. Missing, reference-only or truncated members are refused. If a capsule advances while selection is being frozen, the run is refused rather than substituting different records. Downloads recheck current environment and capsule access, retirement status and frozen content hashes. Identifiers remain strings and decimal values retain precision. Task history stores version/hash manifests, not decrypted rows.

This JSON path has a maximum of 1,000 captured entities, 50,000 total member rows and 32 MB per extract, in addition to the environment quota. It performs no source queries or target writes. CSV/XLSX are not outputs of this particular indexed extractor; existing engine-specific formats are unchanged.

Choose **Clone · indexed business selection** or **Reload · indexed business selection** to use the same criteria for target writes. Preview freezes the matching versions and creates one lifecycle preview per capsule. Execution consumes that task preview once, verifies the frozen payload hashes and access again, and passes each original preview ID to the lifecycle engine. Rows and remapped keys retain the existing lifecycle evidence. Failure stops the batch; earlier commits are reported as PARTIAL, and an unconfirmed child outcome is UNCERTAIN. This is not a distributed transaction. Index-based reservation is not offered: the separate Reserve task retains the reservation engine's own selection and conflict checks.

## Task execution and schedules

Tasks wrap existing execution engines rather than duplicating their approval logic. Published API flows keep their approval requirements. Session-key AI agent conversations are not eligible as scheduled API-flow tasks or hooks.

A run requires a unique `requestKey`. Reusing it returns the same task-run record. A database compare-and-set claim includes the task revision and prevents concurrent runs of that task. Edits are blocked while a run remains active. These guarantees do not serialize unrelated tasks or independently invoked external tools.

Clone, reload and delete first create a preview. Execution supplies its `previewRunId`; the lifecycle engine enforces the same user, identical settings, 30-minute expiry, target safety and single use. A blocked preview cannot enable execution.

Eligible tasks accept a six-field Spring cron and IANA time zone. Clone/reload/delete, including their indexed variants, require a fresh preview, and ENTITY_PLAN refers to a one-shot approved plan; these cannot be scheduled. Schedules reload the owner's current identity and recheck access. Use the adoption endpoint to transfer a legacy DataScope schedule atomically; the lower-level generic task-save endpoint refuses an enabled legacy schedule. Adopted jobs cannot re-enable the old schedule.

The task history retains engine identifiers and status evidence, not decrypted flow output rows. Output remains in the engine's governed store. Failed, canceled, partial, committed-with-warning or uncertain outcomes do not trigger success hooks. A lost submission acknowledgment becomes UNCERTAIN and keeps the task busy rather than automatically repeating a possible write.

### Legacy definitions and history

`POST /api/tasks/adopt` uses the normal task-save request. Re-adopting the same engine/reference for the same owner returns its existing task. Available DataScope audit/last-run evidence, generation lineage, API-flow runs, entity-plan status and the legacy pipeline's last recorded result are imported as ARCHIVED. Original timestamps are retained when available; otherwise the UI explicitly identifies import time. Importing again is safe and never dispatches work or hooks. It cannot reconstruct history the old engine never retained. Access checks filter every source artifact and run. Flow imports are not limited to the flow screen's first 100 entries. Task history uses pages of 200, with Older/Newer controls and an API `offset` parameter.

ENTITY_TEMPLATE compiles a new execution plan on every run, preserving routes, table/column mappings, policies and loader choices. Approval is not copied. A changed architecture version blocks the old template until reviewed. Old database templates can be reconstructed from their saved application slices; incomplete non-database templates must be re-saved. Pending approval is visible in Tasks, with a link to the entity's plans. Once approved, the task launches through a durable one-time claim.

PIPELINE freezes SQL and saved-mapping load statements before dispatch. It supports explicitly schema-qualified INSERT statements against ordinary PostgreSQL/H2 tables, at most 50 steps/100 statements, with a 60-second statement timeout. Total inserted rows are checked before each commit. DDL/CTAS, multiple statements, unapproved functions, custom cast syntax, user triggers, and PostgreSQL rewrite rules/views/partitions are refused. Prepare tables separately. SQL is still privileged configuration, not a general-purpose SQL sandbox; restrict mapping administration and database privileges. Each step has its own transaction, so a later failure can produce PARTIAL. Legacy manual pipeline/generation runs are refused after adoption. The specialized editors remain available for reviewing and changing definitions.

### Investigate and close uncertain runs

Run history offers **Administrator recovery** for stuck/uncertain dispatch or hooks. An administrator must inspect the engine and destination, confirm the worker has stopped and write investigation evidence. Closure requires an unchanged state and at least a minute since the last update. It records CLOSED_UNCERTAIN, retains all child IDs/evidence, releases the task's busy claim, and disables its schedule. It does not cancel an external worker, undo writes, mark success or retry anything. Existing lifecycle reconciliation remains the place to record a proven committed/not-committed database outcome. The task's closure audit is available under `/api/tasks/{task}/runs/{run}/recovery`.

## Configure then run hooks

Hooks execute in order after confirmed engine success. A failed or uncertain hook stops subsequent hooks and records HOOKS_FAILED without changing the engine's actual outcome. An uncertain hook keeps the task busy, preventing the scheduler or another manual run from replaying its possible external effects. The recovery panel closes an investigated incident without replay; it does not guess an external outcome.

### Webhook and notification

Choose an enabled integration endpoint ID. The existing integration outbox delivers a TASK_COMPLETED event containing the task-run ID, not extracted records. Delivery can be retried by the outbox: receivers must deduplicate by event ID. This is not an exactly-once network delivery guarantee.

### API flow

Choose a published non-agent API flow. Declared defaults supply its inputs. If its definition declares a text `taskRunId` input, the hook supplies the parent run ID; otherwise it sends no undeclared input. Required approvals are not granted automatically. A later approved child is launched through a durable claim.

### Allowlisted script

Only administrators may attach script or webhook hooks. Configure a script identifier in server properties, for example `scenara.tasks.scripts.refresh-cache` pointing to an absolute regular file. The UI accepts the identifier, never arbitrary shell text or a caller-supplied executable path.

For `.ps1`, `.py` or `.sh`, also configure an absolute regular interpreter file under `scenara.tasks.interpreters.ps1`, `.py` or `.sh`. PowerShell uses `-NoProfile -NonInteractive -File`. Batch/cmd files are refused. Native executables can run directly.

The task-run ID is passed as one argument. Provider/database secrets and PATH are not inherited; only required Windows system/temp path variables are retained. Standard output/error are discarded, exit status is recorded and execution has a 30-second timeout. A timeout is uncertain because external effects may already have occurred. Allowlisted scripts and their interpreters must be writable only by trusted administrators. They run with the backend account's OS privileges, not in a sandbox.

## Verification and rollout limits

Verification uses isolated build output under `target-data-spec/environment-tasks`. The full Flyway chain through V125 has passed on a disposable PostgreSQL 17.10 database and is deployed to the local metadata database. Backend tests cover permissions, quotas, parameter privacy/freshness, exact-version extraction, access revocation, task idempotency, revision races, lifecycle behavior, ordered hooks, adoption/history, fresh template compilation, real transactional pipeline inserts and rollback, and uncertain-run closure. `TaskHookLiveTransportTest` verifies real HTTP delivery to a local receiver and a real allowlisted Python child process with stripped environment secrets. Eight mocked browser tests cover environment/task creation, both lifecycle and indexed previews, off-source counts, late-preview rejection, saved extraction/download, and confirmed incident closure. The lifecycle suite also passed 29 tests on real PostgreSQL, with its one H2-only test skipped; its H2 lane passed 27 tests with three PostgreSQL-only tests skipped.

The reproducible local acceptance scenario is `scripts/test/task-convergence-live.mjs`. Install `scripts/test/task-convergence-fixture.sql` only into a separate database named `scenara_task_demo`; it contains fictional customers/accounts and a dedicated target schema. Set `SCENARA_TEST_FIXTURE_URL`, `SCENARA_TEST_USER` and `SCENARA_TEST_PASSWORD` in the invoking shell, then run the script with Node from the repository root. Optional fixture credentials use `SCENARA_TEST_DB_USER` and `SCENARA_TEST_DB_PASSWORD`. The script creates clearly named demo metadata artifacts, exercises the deployed API and leaves saved Tasks in the tool. It writes only IDs and results to ignored local reports; no passwords or session cookies are saved.

On September 29, 2026, all nine checks passed against the deployed backend: physical-alias denial, bounded capture, NY/active-account cardinality, environment quota denial, saved extract/download, preview-controlled clone, preview-reuse denial, pipeline adoption/execution, and legacy-run denial. Target SQL checks found no orphan accounts or forbidden writes and retained `1234567890123456.7890` exactly. A real signed-in browser, without mocked responses, also opened Tasks and confirmed the completed pipeline history through the frontend proxy. Search **Task acceptance** in Tasks to inspect the retained demos. Frontend port 3000 and backend port 8088 were left running with the verified package.

The acceptance database uses a separate local PostgreSQL cluster on port 55441, not the application's metadata database on 5433. It is a development fixture, not a production database or auto-start Windows service. Historical extracts remain in the metadata store; rerunning target writes requires the fixture cluster to be running. The fixture SQL and API acceptance script allow recreating it on another machine with that machine's explicit connection settings.

These checks do not certify Oracle, SQL Server, Db2 or MySQL execution, external SaaS endpoints, arbitrary scripts, distributed commit recovery, every historical pipeline dialect or production index scale. Pipeline execution is deliberately limited to PostgreSQL/H2. Existing lifecycle engine restrictions in [Entity tasks in test environments](ENTITY_TEST_ENVIRONMENT_TASKS.md) still apply. No user definitions are bulk-reassigned to environments, and no existing business workload is launched merely by adopting it.
