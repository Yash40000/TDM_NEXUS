# Entity tasks in test environments: clone, reload, delete

For the new environment records, saved Tasks screen, off-source parameter index and post-run hooks,
see [Environments and reusable data tasks](ENVIRONMENTS_PARAMETER_INDEX_AND_TASKS.md). That guide
also identifies the remaining work before full task convergence.

Business Entities → **Micro-DB** has three tester tasks that work on one entity in a target
environment. They follow the way K2View TDM lets testers clone entities, reload a data version and
clean up an environment. No K2View code or interface is used.

| Task | Where | What it does |
|---|---|---|
| **Clone with new keys** | Capsule → **Clone…** | Loads the capsule's rows into the target *N* times. Every key gets a new value in each copy. |
| **Reload a stored version** | Capsule → Versions → **Reload into target…** | Deletes what the entity has in the target today, then loads that capsule version. |
| **Delete entity data** | Test environment tasks → **Delete entity data…** | Deletes the rows that belong to the given business keys. |

Every task runs a **preview** first. The preview reads the target and changes nothing. Every run,
previews included, is listed under **Test environment tasks**.

## Preview, then run

- The preview stores a **plan hash**. It covers:
  - the task, the entity and capsule, the capsule version, the copies and the business keys;
  - the entity's table graph;
  - for each table, where its rows actually go: the resolved target data source, that data source's JDBC
    URL and user, and the schema and table.

  A different route, a reordered route list that resolves differently, or a data source re-pointed to
  another database therefore changes the hash.
- Routes must be unambiguous. A route without a source or target, or two routes for the same source, is
  refused.
- A run must name its preview (`previewRunId`). The server refuses the run if:
  - the preview belongs to another user, another task or another capsule;
  - the preview is older than 30 minutes;
  - the preview was BLOCKED or has already been used;
  - the run's plan hash differs from the preview's, because the settings or the entity's tables changed.
- Each preview can be used **once**. Sending the same run twice does not clone or delete twice.
- A clone runs the capsule version that was previewed, even if a newer version was captured since.
- In the UI, the run button is enabled only while the preview matches the dialog's task and settings. A
  response that arrives after its dialog was closed is ignored.

## Blockers

A preview reports **blockers** when the task cannot run safely. Its status is then BLOCKED, and it cannot
be run.

| Blocker | Tasks |
|---|---|
| A table outside the entity references an entity table with `ON DELETE CASCADE`, `SET NULL` or `SET DEFAULT`. Deleting would silently remove or change its rows. This also applies to an entity table that is not joined on exactly those columns, such as a self-reference. | Delete, reload |
| The capsule version has no stored rows for a table: the fragment is missing, reference-only, or cut off at the capture limit. Reload would empty the table and not fully restore it. | Reload |
| A fragment was cut off at the capture limit, and **Allow incomplete** is not ticked. | Clone |
| An entity table is joined on different column pairs than the cascading key. Pairs are compared, not column sets: `pc(x, y) → pp(a, b)` is not the entity join `pc.x → pp.b, pc.y → pp.a`. | Delete, reload |
| The target's catalog cannot list the foreign keys that reference an entity table, or does not know the table. A cascade cannot be ruled out. | Delete, reload |
| An earlier run on this entity and overlapping target is UNCERTAIN or COMMITTING. UNCERTAIN requires reconciliation; COMMITTING requires worker/outcome investigation and cannot be cleared by age. | All |
| A table has an identity column receiving explicit values outside PostgreSQL. On PostgreSQL: the sequence is not owned, has CACHE other than 1, descends/cycles, or (reload) is more than 1,000,000 values behind the loaded values. | Clone, reload |

`RESTRICT` and `NO ACTION` references are not blockers: the delete fails, and everything is rolled back.

## How the entity's tables are found

The tasks use the entity's member tables, in the same way capsule capture does:

1. The root table and its business key.
2. For each other table:
   - its declared relationship (parent table and columns to child columns), or
   - key columns with the same names as the root key, or
   - a single-column foreign key to the root table, read from the target's catalog.

Tables are processed parents first. A table that cannot be joined is left out, and the result says so.

## Delete order and safety

- Rows are found top-down: root rows by business key, then each child by its parent's key values.
- Rows are deleted bottom-up with the same predicates, so foreign keys are never violated inside the
  entity.
- If a table **outside** the entity still references a row through a `RESTRICT` or `NO ACTION` key, the
  delete fails and names the table. Nothing is changed. Cascading keys are blockers (see above).
- All writes to a target run in one transaction per target connection. An error before the commit rolls
  back everything, and the pending work is rolled back explicitly before the connection closes.
- A target marked **PROD** is refused. Targets must be target-capable (role TARGET or BOTH) and visible
  to the user.
- A business key reserved by another user in the same environment is refused, and the reservation owner
  is named. Admins are not blocked. Only the root key columns are compared, after both sides are
  converted to the columns' types the way SQL binds them. `"01"`, `1` and `1.0` are therefore the same
  customer for a numeric key, and extra fields in a key change nothing.
- A delete or reload is limited to 50,000 rows per table for the given keys, counted tables included. A
  clone is limited to 1,000 copies and 500,000 rows.

## Run status and commits

| Status | Meaning |
|---|---|
| PLANNED | A preview that can be run. |
| BLOCKED | A preview with blockers. It cannot be run. |
| EXECUTED | A preview that a run has used. |
| RUNNING | The task is reading or writing; nothing is committed yet. |
| COMMITTING | Targets may still be committing, or the worker may have stopped without recording the outcome. Age alone cannot distinguish these cases. `committed_targets` shows which targets confirmed their commit. |
| SUCCEEDED | Everything is committed and recorded. |
| COMMITTED | The data is committed, but a later step (lineage, audit or history) failed. The warnings say which. It is never reported as FAILED. |
| UNCERTAIN | A commit call reported an error. The database may have committed before the error (for example, the connection dropped while the acknowledgement was on its way), so the target may or may not hold the changes. Targets whose commit returned normally are named; targets after the failing one were rolled back. |
| RECONCILED | An UNCERTAIN run whose outcome was checked and recorded: COMMITTED or NOT_COMMITTED, with who checked and how. |
| FAILED | The task stopped before any commit was attempted, so the target was not changed. |

- `committed_targets` is written after each target's commit returns.
- A clone's key report is stored **before** the commit, so committed rows always have their report. It is
  kept for UNCERTAIN runs and removed only for FAILED runs.

### Reconciling an uncertain run

An UNCERTAIN run, or a run left in COMMITTING, **blocks** every new clone, reload or delete on the same
entity and overlapping physical target tables, because a new run could duplicate or undo changes that
may already be there. Saved connection IDs are not database identities: aliases cannot bypass this block.
PostgreSQL uses the database name and resolved catalog/schema/table (conservatively overlapping identical
namespaces on separate clusters); H2 in-memory databases use their database URL without options.
Unknown engine identities, unreadable fingerprints and pre-V121 runs block all targets of the entity.

1. Check the target: for a clone, look for the new keys in the key report; for a reload or delete, look
   for the entity's rows.
2. Under **Test environment tasks**, choose **Reconcile…** on the run, pick what the target holds, and
   say how you checked.

Only the user who started the run, or an admin, can reconcile an UNCERTAIN run. COMMITTING cannot be
reconciled through the UI or API, regardless of age: the worker might still commit. A crashed-worker
case requires operator investigation, confirmed worker termination and database outcome verification
before recovery; there is no automatic timeout override. The outcome, user and note are kept on the run.

## Key replacement (clone)

A **key group** is a set of columns that hold the same identifier:

- the root key, plus every column joined to it (`customers.customer_id` and `accounts.customer_id`);
- every relationship key (`accounts.account_id` and `transactions.account_id`);
- each table's own primary key when no group covers it (`transactions.txn_id`). With a composite key,
  only the first column is replaced, and the result warns about it.

For each group and copy, every distinct old value gets one new value, used in every table of that copy.
That keeps joins intact.

**How new values are picked:**

- **Group names** are `schema.table.column` of the group's first table. If a name repeats within one
  entity, the member id is added. Two `accounts` tables in two schemas are therefore two groups.
- **Shape is kept:** numbers stay numbers, and `CUST-00042` becomes `CUST-00107` (same prefix, zero
  padding and suffix).
- **Starting point:** a shared counter starts above both the group's stored **high-water mark** for
  that target and the highest value already in the target.
- **Collision check:** each candidate is checked against every column of the group in the target, and
  values already in use are skipped.
- **High-water mark:** it is stored in `be_key_sequences`, keyed by group name and target. Repeated
  clones never hand out the same value, and entities with the same group name share the sequence.
- **Report:** the old → new list of every clone run is kept in `be_key_mappings` and shown as the **ID
  replacement report** (Key report).

Only keys change. Other columns are copied as stored in the capsule (masked by the capsule's policy), so
copies share names and emails. A unique constraint on such a column makes the clone fail with the
table named, and nothing is inserted.

## Types

Capsules store dates, timestamps and binary values as text. Before insert, and when binding keys,
values are converted to the target column's SQL type. Business keys typed in the UI as text therefore
match numeric columns.

Decimals are read from the capsule as exact `BigDecimal` values, never as `double`, so
`1234567890123456.78` is inserted unchanged.

**Identity (auto-increment) columns:**

A table's own counter does not know about values that are inserted explicitly, and could later hand them
out again. Entity tasks therefore handle identity columns only where this can be done safely, and block
them everywhere else.

- **PostgreSQL** (identity and serial columns with an owned sequence, found with
  `pg_get_serial_sequence`):
  - Explicit identity loads require a positive increment, `CACHE 1` and `NO CYCLE`. Unsupported or
    unreadable settings block preview/execution; settings are checked again at the write boundary.
    Scenara does not alter sequence settings automatically. Reducing CACHE does not discard allocations
    already held by other sessions: drain/reconnect those sessions under operator control before reload.
  - **Clone:** a key group that contains an identity column draws its new values from that column's
    sequence with `nextval`, using the owning column's target connection even when it is not the first
    group member. Values already present in the target are skipped.
  - **Before any insert** (clone or reload), each identity column's sequence is moved past the largest
    value being inserted, using `nextval` only on the verified ascending, noncycling sequence.
    `setval` could move a sequence backwards under concurrent use, so it is not used.
    Moving a sequence by more than 1,000,000 values is refused.
  - Inserts use `OVERRIDING SYSTEM VALUE`, which `GENERATED ALWAYS` columns require.
  - A reload writes the stored key values. An application insert that drew one of those exact values
    before the sequence moved, and has not committed yet, fails with a duplicate-key error; it does not
    overwrite anything.
- **Any other engine:** a clone or reload that would write into an identity column is **blocked**.
- Sequence values used by a run that later rolls back are skipped (gaps), as sequences always do.

## API

All task endpoints return a preview unless the request has `"dryRun": false`. A run also needs
`"previewRunId"`: the `runId` of its preview.

| Method | Path | Body |
|---|---|---|
| POST | `/api/business-entities/capsules/{instanceId}/clone` | `versionNo?`, `copies`, `targetDataSourceId`, `targetSchema?`, `routes?`, `allowTruncated?`, `dryRun?`, `previewRunId?` |
| POST | `/api/business-entities/capsules/{instanceId}/versions/{versionNo}/reload` | `targetDataSourceId`, `targetSchema?`, `routes?`, `dryRun?`, `previewRunId?` |
| POST | `/api/business-entities/{entityId}/footprint/delete` | `businessKeys` (list of `{column: value}`), `targetDataSourceId`, `targetSchema?`, `routes?`, `dryRun?`, `previewRunId?` |
| GET | `/api/business-entities/{entityId}/entity-tasks` | Last 100 runs |
| GET | `/api/business-entities/entity-tasks/{runId}/key-mappings` | ID replacement report |
| POST | `/api/business-entities/entity-tasks/{runId}/reconcile` | `outcome` (`COMMITTED` or `NOT_COMMITTED`), `note` |

`routes` sends the tables of one source data source to a different target:
`[{"sourceDataSourceId": 3, "targetDataSourceId": 9, "targetSchema": "core"}]`.

**Permissions:**

- Writes need `datascope.manage`.
- Clone and reload also need a **PROVISION** grant on the capsule, and the capsule must be ACTIVE.
- Reads need `datascope.read`.
- The key report also needs a **READ** grant on the capsule and visibility of every target the run
  wrote to.

## Storage

Migration `V118__entity_lifecycle_tasks.sql` adds three tables:

- `be_entity_task_runs`: request, result, status and user for every run.
- `be_key_sequences`: the high-water marks.
- `be_key_mappings`: the old → new key report.

Migration `V119__entity_task_plans.sql` adds three columns to `be_entity_task_runs`:

- `plan_hash`: the plan a preview approved.
- `preview_run_id`: the preview a run used.
- `committed_targets`: the targets committed so far.

Migration `V120__entity_task_reconcile.sql` adds `target_ids` (every target a run used), and
`reconciled_outcome`, `reconciled_by`, `reconciled_at` and `reconcile_note`.

Migration `V121__entity_task_physical_targets.sql` adds `physical_targets_json`. Older unresolved runs
with NULL fingerprints fail closed. V118, V119 and V120 are unchanged.

## Limits

- Clones copy what the capsule captured. A table cut off at the 500-row capture limit is refused unless
  **Allow incomplete** is ticked.
- Tables reached only through multi-hop or composite foreign keys, without a declared relationship, are
  left out.
- When an entity spans several target databases, each commits separately at the end, without two-phase
  commit. A commit error leaves the run UNCERTAIN; earlier targets may hold their changes and later ones
  are rolled back. Reconciling is manual.
- Only keys are varied per copy. Re-masking other columns per copy is not done yet.
- Foreign keys are checked through the target's JDBC catalog; if it cannot be read, the task is blocked.
  Metadata search patterns are escaped and each result must exactly match the resolved catalog, schema
  and table. An unqualified entity member does not cover a same-named table in another schema.
  Triggers that change other tables are not detected.
- The ID replacement report stores copies of capsule keys and new keys as text.
- **Verified in the September 29 remediation:** H2 (PostgreSQL mode) and PostgreSQL 17.10.
  The prior review reported PostgreSQL 16 results; that version was not rerun in this remediation.
  Oracle, SQL Server, Db2 and MySQL have not been run and are not claimed to work. On those engines,
  identity columns are blocked.

## Tests

The focused suite also covers exact underscore table names, cross-schema cascades, an old but still-live
commit, connection aliases and legacy fingerprints, unsafe PostgreSQL sequence settings, and allocation
through the owning target connection. PostgreSQL-only tests require disposable databases; H2/mocked-JDBC
results are not PostgreSQL integration evidence.

September 29 remediation results: 30 lifecycle tests discovered; H2 passed 27 with 3 PostgreSQL-only
skips; PostgreSQL 17.10 passed 29 with 1 H2-only skip. Thirty additional capsule/reservation/sync/log
tests and the frontend TypeScript check passed. See `docs/reviews/scenara-entity-tasks-round4-fixes.md`.

- **Delete:** preview, child-first delete, and keys typed as text.
- **Preview rules:**
  - a run needs its own unused preview with the same settings; a different key, a different copy count,
    another user, or reuse is refused;
  - duplicate routes for one source are refused in either order;
  - a run routed to another data source, or after the data source was re-pointed, is refused.
- **Cascades:**
  - a table outside the entity with `ON DELETE CASCADE` blocks the delete, and its rows stay;
  - a composite cascade whose column pairs are swapped against the entity join blocks the delete;
  - foreign-key metadata that cannot be read blocks delete and reload.
- **Commits:** a connection that commits and then throws makes the run UNCERTAIN, not FAILED:
  - the target keeps the rows and the key report is kept;
  - further clone and delete previews are blocked until the run is reconciled;
  - only the requester can reconcile, and a note is required.
- **Row limit:** counted leaf tables are covered.
- **Guards:** PROD targets are refused. A reservation is enforced for `1`, `"01"`, `"1.0"` and a key with
  extra fields.
- **Foreign-key-only tables** are included.
- **Clone:**
  - new keys with the same shape, intact joins, the report, and the high-water mark carrying over;
  - the run uses the previewed version;
  - a failure after the commit is reported as COMMITTED, not FAILED;
  - a failed insert rolls back the whole task;
  - decimals keep every digit;
  - same-named tables in two schemas get separate key groups.
- **Identity columns:**
  - on H2, clone and reload into an identity column are blocked;
  - on PostgreSQL, a clone draws from the column's sequence, a reload moves the sequence past the loaded
    value, and later application inserts do not collide.
- **Key report:** needs capsule READ access.
- **Reload:**
  - the entity is reset, other entities are untouched, and timestamps are converted;
  - a missing, reference-only or truncated fragment blocks the reload.

**Running the tests on PostgreSQL:**

- The same class runs on PostgreSQL when `SCENARA_LIFECYCLE_PG_TARGET_URL` and
  `SCENARA_LIFECYCLE_PG_META_URL` point to two empty, disposable databases. Each test drops and recreates
  their `public` schema.
- `scripts/test/lifecycle-postgres.sh` (or `.ps1` on Windows) starts a throwaway `postgres:16` container,
  sets both variables and runs the class with Maven.
