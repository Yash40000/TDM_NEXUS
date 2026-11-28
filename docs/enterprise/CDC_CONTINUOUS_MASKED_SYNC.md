# Continuous masked CDC sync

## Use in the tool

Open **Change Data Capture**, select a PostgreSQL or Oracle source, and enable capture with an explicit source schema. In **Continuous masked sync**, choose **New masked sync**.

1. Browse source and target schemas and tables. Target tables must already exist and be empty on the first run.
2. Choose the masking policy and map tables. Include every referenced parent table.
3. Validate and preview. Review every column copied unchanged, including primary/foreign keys.
4. Save the sync paused, then Start. Pause stops at a safe rollback point. After correcting an error, Retry resumes from the target checkpoint.
5. Open **Runs & mapping** for the frozen rules, checkpoints, counts and sanitized error details.

Supported routes are PostgreSQL to PostgreSQL and Oracle to Oracle, with a PostgreSQL application/control database. Cross-engine and Db2 delivery are not enabled. Oracle scope and prerequisites are below.

## Execution and correctness

- Initial load streams complete rows from a PostgreSQL repeatable-read snapshot or an Oracle READ ONLY transaction, masks them with the shared MaskingEngine and commits the baseline into empty target tables. A configured row limit bounds the operation; exceeding it rolls back the initial load.
- The buffer boundary is selected before the initial snapshot. Events after that boundary are subsequently reconciled, including changes overlapping the initial load.
- Subsequent cycles poll CDC, read a bounded set of committed events, then open the source snapshot. This order prevents advancing a cursor for an event that was not yet visible in the source snapshot.
- Changed keys are re-read from the source. The worker therefore has full original row context for names, addresses and other multi-column rules, even when the log event contains only changed columns. Missing current rows become deletes.
- This is **current-state reconciliation**, not a chronological event mirror or point-in-time replay. Multiple changes may collapse to the latest source row. The target may reflect source changes newer than the recorded capture position and converges as capture catches up.
- Referenced parents are hydrated from the same source snapshot. Parent tables load before children; deletes run child first. Composite keys are supported. Transaction groups are not intentionally split at a batch boundary.
- The target checkpoint and target changes commit in one PostgreSQL transaction. If the target commits and the application crashes before recording success, Retry reads the target checkpoint and avoids replaying that committed batch. This does not claim distributed exactly-once delivery for arbitrary target triggers or external side effects.
- A PostgreSQL advisory lock prevents concurrent workers for one saved job. Target table claims prevent two masked-sync jobs owning the same target tables.
- The capture epoch, source/target metadata, job-owner permissions and masking-secret fingerprint are checked. Schema drift, capture reset, permission loss or secret changes stop the job.
- Rules are frozen when the job is saved. Changing the source policy does not silently change a running sync. Re-baseline after rule/engine/catalogue upgrades that change masking behavior.

## Supported scope and deliberate stops

- Ordinary tables with matching source/target column names/order and primary keys. Target foreign keys must match the mapped source relationships.
- Primary keys, foreign keys and referenced relationship columns stay unchanged. A policy that masks them is rejected. Review whether those identifiers themselves are sensitive before authorizing this route.
- Acyclic relationships only. Self references, cycles, partitioned/inherited tables, row-level-security tables and generated target columns are refused.
- Deterministic scalar rules use the shared engine, logical salts and dependency order. Structured path policies, scripts, sequence rules, age-band/date-split rules, dynamic catalogue references and nested BY_INDICATOR/PARTIAL_MASK rules are currently refused because they need additional replay-stability qualification.
- Environment-managed target connections are currently refused at validation because this workflow does not yet expose environment selection. Use a dedicated unmanaged test connection; environment authorization is not bypassed.
- Masking collisions against target unique constraints fail the batch; the worker does not silently change mappings to make them fit.
- Columns without a rule are copied unchanged only after the user acknowledges the preview. This is not an assertion that the policy covers all PII.
- Capture must have a schema scope. Capturing control tables or the target's own writes is not supported; use a separate business schema/database. The application control schema itself is refused as a sync source.
- Truncate, primary-key changes and unsupported log operations require review/re-baselining. They are not silently skipped.
- Configured refresh interval: 10–3600 seconds; event page: 1–5000; initial load cap: up to 1,000,000 rows. A larger individual transaction may extend a page, bounded at 100,000 events. Parent hydration is bounded at 10,000 rows per batch.
- Initial loads are atomic, not chunk-resumable. Failed initial loads restart; incremental batches resume. This is not a certified large-volume throughput claim.
- Errors stop the job for an explicit Retry. This avoids unbounded retry loops on a broken mapping or policy.
- Target schemas are dedicated sync destinations. Do not edit them independently through other load tools. Pausing does not release table ownership or delete data.

## Database and security requirements

Source: logical replication prerequisites and SELECT/metadata access to selected tables and their parents. Target: table write privileges plus permission to create the `scenara_cdc` metadata schema/tables. The target stores `sync_checkpoint` and `sync_table_owner`; these are part of restart safety and must not be deleted independently.

PROD-marked targets and in-place source/target schema routes are rejected. API writes require `virtualization.manage` and `policy.read`, plus access to both data sources and the policy. Background runs re-evaluate the original owner's permissions; they do not retain elevated privileges from the user who clicks Retry.

Run history records counts, checkpoints and sanitized errors, not row payloads. The UI shows the latest 50 runs; completed/failed run history is retained for 45 days. The existing CDC buffer contains sensitive captured source values: protect the control database and its backups accordingly. Shared CDC history is not purged by this worker because other consumers/bookmarks can depend on it.

## API

- GET `/api/cdc/masked-syncs?sourceId=...`
- POST `/api/cdc/masked-syncs/preview`
- POST `/api/cdc/masked-syncs` (creates PAUSED)
- GET `/api/cdc/masked-syncs/{id}` and `/{id}/runs`
- POST `/api/cdc/masked-syncs/{id}/start`, `/pause`, `/retry`

Create/preview payload contains name, sourceId, targetId, policyId, sourceSchema, targetSchema, tables (`source`, `target`), intervalSeconds, batchSize and initialRowLimit. Creation also requires `acknowledgeUnmaskedColumns: true`. No connection credentials are embedded in the saved plan.

Migration V137 creates the application job and run-history tables. Deploy the updated backend before using the UI.

## Verification

23 focused backend tests passed across validation, transaction paging, durable capture persistence and PostgreSQL 17.10 integration. The PostgreSQL checks include an actual logical replication slot, initial masking, incremental updates, parent hydration, deletes, rollback, pause, schema drift, table ownership, restart recovery and revoked owner permissions. Test schemas and the test replication slot are cleaned up.

Two Playwright browser tests passed for PostgreSQL and Oracle preview, acknowledgement, save-paused and explicit start using mocked APIs. Frontend TypeScript checking and lint for the new masked-sync panel passed. These checks do not establish large-volume throughput or support for other database engines.

## Oracle route

- Connect as the target schema owner. First Start creates SCENARA_CDC_CHECKPOINT and SCENARA_CDC_TABLE_OWNER before any target data transaction. These empty recovery tables can remain after a failed initial load; business rows, ownership claims and cursor rows roll back together. No Oracle DDL is issued inside a data batch.
- Source reads use an Oracle READ ONLY transaction established after selecting buffered changes. Target parameters use explicit NUMBER, character, DATE and TIMESTAMP types rather than NLS-dependent conversions. Empty strings follow Oracle NULL semantics.
- Supported columns: character, NUMBER, DATE, TIMESTAMP without time zone. Character/numeric primary keys are required. LOB/XML, binary, timezone timestamps, virtual/identity columns, enabled triggers, VPD policies, partitioned/IOT tables are refused.
- Source prerequisites: single-instance non-CDB, ARCHIVELOG, database-level minimal and primary-key supplemental logging, LogMiner and dictionary privileges. RAC and CDB/PDB capture need further adapters. This does not qualify every Oracle version or deployment.
- The provider records commit SCNs, transaction identities and stable event identities, assembles continued SQL_REDO and refuses unsupported redo, missing keys and primary-key changes. Event pages preserve complete commit-SCN groups.
- Existing captures using plugin logminer must be disabled and re-enabled to use logminer_committed_v2, followed by a new sync baseline. Old checkpoints cannot be resumed under the new semantics.
- Redo retention limitation: this conservative adapter re-mines from a fixed capture origin, including transactions open at enablement, then filters by commit SCN. Retain contiguous redo from that origin. Missing coverage stops capture without advancing the checkpoint. Mining cost grows with retained history; this is not a qualified high-throughput, indefinitely running connector. A durable pending-transaction spool and advancing mining low-watermark remain future work.
- The worker does not restore archives or change Oracle database configuration. Resetlogs/history recovery requires a new capture and baseline.

Oracle references: [transaction boundaries and DDL commits](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/SET-TRANSACTION.html), [committed transaction mining](https://docs.oracle.com/database/121/SUTIL/GUID-6A2398F7-D484-495A-8AD2-0A6B34C03536.htm), [LogMiner contents](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/V-LOGMNR_CONTENTS.html).

### Oracle verification

The Oracle extension adds tests for real Oracle 11g baseline masking, typed timestamp/numeric values, incremental updates, parent hydration, child-first deletion, rollback, pause, same-location rejection and durable target cursor recovery. LogMiner unit tests cover transaction/event identity, retained-origin mining, redo continuation, missing log coverage and refusal of primary-key changes.

The live LogMiner test is opt-in and was skipped on this local instance because its continuous-capture prerequisites are not configured. No ARCHIVELOG changes, database restarts or supplemental-logging changes were performed. Real Oracle redo-to-target delivery remains unverified here; the passing loader tests use explicit change events. Both PostgreSQL and Oracle setup browser tests use mocked APIs.
