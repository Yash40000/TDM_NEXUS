# Persistent run diagnostics

## Deployment and use

Build and deploy the updated backend and frontend. Flyway migration **V116** creates
`diagnostic_run` and `diagnostic_event` in the application metadata database. The
source/target application databases are not altered. Open **Operations & governance
→ Run Diagnostics** (`/run-diagnostics`). Existing runs do not acquire retroactive
events: instrumentation records subsequent activity only.

The viewer provides module filtering, chronological cursor pages, severity and
context/error-reference search, pause/resume polling, developer details, and a JSON
diagnostic download. Downloads stop at 20,000 events and explicitly mark truncation.
The downloaded JSON is diagnostic evidence, not a recovery instruction or database backup.

## Recorded execution paths

| Module | Current integration |
|---|---|
| Entity Architecture | Existing coordinator/application/table/chunk timeline is mirrored with plan, entity and child-run references. Existing scoped log endpoint remains unchanged. |
| Provisioning / masking / load | Existing application, phase, table and retry events now also cover standalone provisioning; outer execution exceptions include sanitized cause metadata. |
| Synthetic generation | Queued run start, phase transitions, terminal state, outer execution exceptions and processed/planned counts; synchronous generation preflight/start/completion/failure under a distinct diagnostic ID. Database loads add a **target transaction log** (below). |
| API / Agent Studio | Changed last-node activity, processed count, attempts, elapsed time, debug/trace checkpoint events, terminal outcome and execution exceptions. |
| Mainframe masking | Run start/end, file start/completion, counts and file failure with exception metadata. |
| Virtualization / snapshots | Async operation start/end, stage entry, cancellation requests and exception metadata. History in this viewer survives JVM restart, unlike the original live in-memory tracker. |
| Temenos | Durable extraction start/ready/error and verified delivery outcomes. |

These are explicit integrations, not automatic coverage of every class. Standalone
unstructured masking, all mainframe generation/transfer engines, per-field masking
decisions, partition-level generator events, full nested-agent lineage, HTTP retry
internals and every lifecycle/CDC adapter still require additional instrumentation.
The original engine's run/evidence views remain authoritative.

## Synthetic target transaction log

Every connection a synthetic database load opens on its target (single runner, partition
workers, streaming loads, multi-target runs and the partition coordinator) is wrapped by
`SyntheticTransactionJournal`, which records under the run's `GENERATION` diagnostic run:

| Event | Context (names and counts only) |
|---|---|
| `TARGET_CONNECTED` / `TARGET_RELEASED` | target data source + schema, chunk, engine; on release the rows committed and commit count |
| `TARGET_STATEMENT` / `TARGET_STATEMENT_FAILED` | operation (TRUNCATE, DELETE, DROP TABLE, CREATE TABLE, ALTER TABLE) and table; rows removed for DELETE |
| `TRANSACTION_COMMITTED` | commit number, table, rows committed by that commit, rows written so far, rows rejected by continue-on-error (WARN), elapsed ms; target-preparation commits carry `phase=TARGET_PREPARATION` |
| `TRANSACTION_ROLLED_BACK` (WARN) | table, rows not kept, outcome `ROLLED_BACK`, `ROLLED_BACK_ON_CLOSE` or `UNKNOWN_ON_CLOSE` |
| `EXTERNAL_LOAD_COMMITTED` / `EXTERNAL_LOAD_FAILED` | native loader strategy, rows loaded / rejected (the loader commits on its own session) |

Row counts come from the loader's own progress reports after each executed batch, so the
wrapper adds no per-row work. Savepoint rollbacks used for row-level reject retries are not
logged as transaction rollbacks. The first 20 commits of a connection are logged one by one;
after that, checkpoint commits of a table are summarised (`commits` = how many) at most every
10 seconds and when the table finishes, so a small commit interval cannot flood the store.
Rejects, rollbacks and failures are always written immediately. SQL text, bind values and
generated data are never recorded, and a diagnostics outage never changes the load.

**Behaviour change:** when a load connection is closed with uncommitted work (the load threw
before its final commit), the journal now rolls that work back explicitly before closing, so
the logged outcome is the real outcome on every driver. Previously some drivers (notably
Oracle JDBC) committed the uncommitted tail on close. Checkpoint commits already made are kept.

The synthetic page reads this log through `GET /api/synthetic/jobs/{id}/log?after=` (visible
to anyone who can see the run, `synthetic.read`; no developer frames). The **Run log** view
shows per-table committed / rejected / rolled-back totals, filters and a text download, and
falls back to the persisted job summary for runs recorded before this log existed.

File receivers (CSV / JSON / SQL) keep their generated files with the run. The page lists
them from `GET /api/synthetic/jobs/{id}/files` (names, sizes, rows) and downloads them from
`GET /api/synthetic/jobs/{id}/download[?file=]` — one file as-is, several as a ZIP. Download
requires `synthetic.export` and is audited as `SYNTHETIC_OUTPUT_DOWNLOADED`.

## Persistence and transaction boundaries

Events are written in an independent transaction so a failed business transaction
does not erase its diagnostics. Run registration races are isolated from the event
transaction; writes for one diagnostic run serialize on its row. The common store
does not change job execution, rollback or retry behavior (the synthetic target
transaction log's explicit rollback-on-close is described above).

Database outages cannot produce durable events. Failed writes are counted per
backend process and surfaced to administrators as degraded logging; only a generic
server error is printed, never the offending event/payload. There is currently no
disk spool/replay queue. The counter resets on process restart and is not a cluster-wide
health metric. Interrupted engine runs retain their last **observed** status; this
store does not invent completion, rollback or automatic recovery after a restart.

## Levels and limits

- Standard is the default. Controlled lifecycle/progress metadata and bounded,
  message-free exception classes/frames/SQLState/vendor codes are recorded.
- Administrators can enable Debug or Trace on an existing diagnostic run for 1–60
  minutes, or stop it immediately. Settings persist and expire without a restart.
- Debug adds up to six application emission call frames; Trace adds up to sixteen.
  API/agent checkpoints also emit dedicated DEBUG/TRACE events. Other modules only
  expose their instrumented boundaries, not invisible per-record tracing.
- Raw SQL, bind values, banking records, XML/JSON payloads, credentials, prompts,
  model responses and private reasoning are not collected. Exception messages are
  omitted rather than relying on regex redaction of arbitrary driver messages.
- Context is a small scalar allow-list. Human-facing failure advice uses SQLState/
  vendor codes, not speculative claims about commit/rollback.
- After 20,000 events per run, noncritical events are suppressed and counted.
  Warnings, errors and start/completion boundaries continue to be retained. This
  is not a hard storage quota: terminal/error evidence must not silently disappear.
- Operational events have a 45-day query window and bounded scheduled cleanup.
  Audit and engine recovery evidence are not deleted. Cleanup backlog can mean
  physical deletion takes longer than the query window.

## Access

The aggregate viewer/API requires `audit.read`. Administrators see all runs and
developer details; other users see only owner-stamped runs for modules they still
have permission to read. Group-wide sharing is not expanded by diagnostics.
Entity aggregate and Temenos events deliberately have no owner stamp and are
admin-only here; their existing resource-checked engine views remain available.
Temporary diagnostic settings additionally require `admin.all` and produce an
audit event. APIs return `Cache-Control: no-store`. No event-ingestion endpoint is
exposed to the browser. New resource types must not be enabled for non-admin users
without reviewing their underlying resource-revocation semantics.

## API

- `GET /api/diagnostics/runs?module=PROVISION&offset=0`
- `GET /api/diagnostics/runs/{id}/events?after=0&level=ERROR&q=CUSTOMER`
- `PUT /api/diagnostics/runs/{id}/settings` with `{"level":"DEBUG","minutes":15}`

No endpoint reruns, resumes, cancels or changes an application job. Trace is prospective.

## Verification

`RunDiagnosticsTest` uses H2 in PostgreSQL mode to check independent commits,
service recreation, owner isolation, current module permissions, administrator-only
developer details/settings, trace expiry, secret exclusion, retention, cursor filters,
event budgets, concurrent registration and degraded-write reporting. Playwright
`run-diagnostics.spec.ts` exercises the viewer against mocked APIs. Neither is a live
Oracle/PostgreSQL load test or proof of production-scale diagnostic throughput.

Verified on 2026-09-25: **105 focused backend tests**, including 11 diagnostics
tests, passed; **2 mocked-API browser tests** passed; frontend TypeScript no-emit
check passed. The focused suite includes Flow Studio, existing entity logs,
Temenos execution, mainframe masking, provisioning tenancy, direct generation
audit and authentication regression checks. A stale direct-generation audit test
was corrected to expect preflight rejection without a fabricated generation-start
event. Production authorization behavior was not weakened.
