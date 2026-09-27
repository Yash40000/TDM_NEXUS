# Fix review request: Entity tasks, round 3

**Project:** Scenara (ForgeTDM). Earlier this change added three entity tasks: **clone with new keys**,
**reload a capsule version** and **delete entity data**. The re-review found four remaining P1 problems
and asked for the identity-sequence collision risk to be resolved. This round fixes them.

Nothing has been pushed or merged.

**Please check:**

- that each fix closes its finding;
- that the fixes add no new data-safety, concurrency or authorization gap.

The diff below is **incremental**, relative to the version reviewed last time. Authorization and
reservation checks are unchanged.

## Round 3: findings and fixes

| # | Finding | Fix | Regression test |
|---|---|---|---|
| 1 | **Preview routing mismatch.** Duplicate routes for one source were accepted, the last one winning. The hash covered only the sorted request routes, so a reordered list could authorize a different destination. | `routesBySource()` refuses a route without a source or target, and a second route for the same source, whatever the order. The plan hash now records, for every member table, the **resolved** destination: target data-source id, that data source's JDBC URL and user, schema and table. A different route, or a data source re-pointed to another database between preview and run, changes the hash. | `routesMustBeUnambiguousAndThePlanFollowsTheResolvedDestination`: duplicates refused in both orders; a run routed to #501 from a preview routed to #500 is refused; a run after the data source's URL changed is refused. |
| 2 | **Composite cascade validation** compared child columns and parent columns as two independent sets, so a swapped pairing counted as "joined". | `joinedOn()` compares the sets of `child->parent` pairs (`columnPairs()`). `pc(x,y) → pp(a,b)` no longer matches an entity join `pc.x → pp.b, pc.y → pp.a`. | `aCascadeOnSwappedCompositeColumnsBlocksTheDelete`: with rows set up so the real cascade reaches a `pc` row outside the footprint, the preview is BLOCKED and `pc` keeps both rows. |
| 3 | **Uncertain commit outcome.** An exception from `commit()` was reported as "nothing was committed" (or PARTIAL), and the key mappings of a FAILED run were deleted, although the database may have committed before the acknowledgement was lost. | Any exception from a target's `commit()` makes the run **UNCERTAIN**. The message names the targets whose commit returned normally, and says the failing target may or may not hold the changes. Key mappings are kept; only FAILED runs, where no commit was attempted, lose them. Runs record `target_ids` (V120). An UNCERTAIN run, or one left in COMMITTING, adds a **blocker** to every new clone, reload or delete preview and run on the same entity and target. It stays until someone reconciles it: `POST /entity-tasks/{runId}/reconcile` with `COMMITTED`/`NOT_COMMITTED` and a required note. Only the requester or an admin can reconcile, a COMMITTING run only after 15 minutes, and the update is conditional (`WHERE status IN ('UNCERTAIN','COMMITTING')`). The UI adds a **Reconcile…** dialog and shows the recorded outcome. "Nothing was committed" now appears only where no commit call was made. | `aCommitWhoseAcknowledgementIsLostIsUncertainAndBlocksFurtherRuns` uses the test's `FaultyConnections` wrapper, whose `commit()` really commits and then throws `SQLException`. Checked: status UNCERTAIN, rows present in the target, key mappings kept, later clone and delete previews BLOCKED naming the run, another user cannot reconcile, a blank note is refused, and after reconciling the preview is PLANNED. |
| 4 | **Missing cascade metadata** produced a warning, and the delete went ahead. | If `getExportedKeys` throws, the task is **blocked**. The table must also be found through `getTables` (in its schema, or the connection's current schema) before an empty foreign-key list counts as "no references"; otherwise the task is blocked. | `unreadableForeignKeyMetadataBlocksDeleteAndReload`: `FaultyConnections` makes `getExportedKeys` throw, and the delete and reload previews are BLOCKED and the run is refused. |
| 5 | **Identity-sequence collision risk:** explicit values in identity columns, with the counter left behind. | **PostgreSQL** (identity or serial column with an owned sequence, found by `pg_get_serial_sequence`): a clone key group that contains an identity column draws its values with `nextval` from that sequence, and values already in the target are skipped. Before every insert (clone or reload), each identity column's sequence is moved past the largest inserted value using **`nextval` only**. `setval` is not used, because under concurrent use it can move a sequence backwards. A move of more than 1,000,000 values is refused (a preview blocker for reload). `OVERRIDING SYSTEM VALUE` is kept for `GENERATED ALWAYS`. **Every other engine:** a clone or reload that would write an identity column is **blocked**. The untested SQL Server `IDENTITY_INSERT` code from round 2 is removed. | `identityColumnsAreBlockedOutsidePostgres` (H2): clone and reload previews are BLOCKED. `identityColumnsUseTheirSequenceOnPostgres` (PostgreSQL, `GENERATED ALWAYS`): cloned ledger keys come from the sequence, a later application insert gets an unused value, and a reload of entry 900 moves the sequence past 900 so the next application insert is above 900. |

**Migrations:** V118 and V119 are unchanged. The new `V120__entity_task_reconcile.sql` adds `target_ids`,
`reconciled_outcome`, `reconciled_by`, `reconciled_at` and `reconcile_note` to `be_entity_task_runs`.

**Other changes:**

- **PostgreSQL tests in the repository.** `BusinessEntityLifecycleServiceTest` runs on H2 by default and
  on PostgreSQL when `SCENARA_LIFECYCLE_PG_TARGET_URL` and `SCENARA_LIFECYCLE_PG_META_URL` are set.
  `scripts/test/lifecycle-postgres.sh` and `.ps1` start a throwaway `postgres:16` container and run the
  class with Maven.
- **Docs.** `docs/enterprise/ENTITY_TEST_ENVIRONMENT_TASKS.md` is updated: blockers, statuses,
  reconciliation, identity handling and tested engines.

## Test evidence

**Environment:**

- Cloud workspace: JDK 21, compiled for Java 17.
- The tests ran with a small local JUnit 5 stand-in, because Maven Central is not reachable there. The
  classes are ordinary JUnit 5 tests.
- The PostgreSQL run used a local PostgreSQL 16.13 server with the two variables set.

**H2 (PostgreSQL mode), 22 tests, 1 skipped (PostgreSQL only):**

```
PASS BusinessEntityLifecycleServiceTest.deletePlansFirstThenRemovesOnlyThatCustomerChildrenFirst
PASS BusinessEntityLifecycleServiceTest.aRunNeedsItsOwnUnusedPreviewWithTheSameSettings
PASS BusinessEntityLifecycleServiceTest.aCascadingForeignKeyFromOutsideTheEntityBlocksTheDelete
PASS BusinessEntityLifecycleServiceTest.theRowLimitAlsoCoversTablesThatAreOnlyCounted
PASS BusinessEntityLifecycleServiceTest.refusesProductionTargetsAndEntitiesReservedByOthersHoweverTheKeyIsWritten
PASS BusinessEntityLifecycleServiceTest.aTableReachedOnlyByForeignKeyIsPartOfTheFootprint
PASS BusinessEntityLifecycleServiceTest.cloneGivesEveryCopyNewKeysAndKeepsTheJoinsIntact
PASS BusinessEntityLifecycleServiceTest.theRunClonesTheVersionThatWasPreviewed
PASS BusinessEntityLifecycleServiceTest.aFailureAfterTheCommitIsReportedAsCommittedNotFailed
PASS BusinessEntityLifecycleServiceTest.aFailedInsertLeavesTheTargetUnchanged
PASS BusinessEntityLifecycleServiceTest.decimalsKeepEveryDigit
PASS BusinessEntityLifecycleServiceTest.tablesWithTheSameNameInTwoSchemasGetSeparateKeyGroups
PASS BusinessEntityLifecycleServiceTest.theKeyReportNeedsReadAccessToTheCapsule
PASS BusinessEntityLifecycleServiceTest.reloadPutsTheStoredVersionBackAndLeavesOtherCustomersAlone
PASS BusinessEntityLifecycleServiceTest.reloadIsBlockedWhenTheVersionCannotRestoreEveryTable
PASS BusinessEntityLifecycleServiceTest.routesMustBeUnambiguousAndThePlanFollowsTheResolvedDestination
PASS BusinessEntityLifecycleServiceTest.aCascadeOnSwappedCompositeColumnsBlocksTheDelete
PASS BusinessEntityLifecycleServiceTest.aCommitWhoseAcknowledgementIsLostIsUncertainAndBlocksFurtherRuns
PASS BusinessEntityLifecycleServiceTest.unreadableForeignKeyMetadataBlocksDeleteAndReload
PASS BusinessEntityLifecycleServiceTest.identityColumnsAreBlockedOutsidePostgres
SKIP BusinessEntityLifecycleServiceTest.identityColumnsUseTheirSequenceOnPostgres (PostgreSQL only)
PASS BusinessEntityLifecycleServiceTest.newKeysKeepTheShapeOfTheOldOnes
Tests run: 22, Failures: 0, Skipped: 1
```

**PostgreSQL 16.13, 22 tests, 1 skipped (H2 only):**

```
PASS BusinessEntityLifecycleServiceTest.deletePlansFirstThenRemovesOnlyThatCustomerChildrenFirst
PASS BusinessEntityLifecycleServiceTest.aRunNeedsItsOwnUnusedPreviewWithTheSameSettings
PASS BusinessEntityLifecycleServiceTest.aCascadingForeignKeyFromOutsideTheEntityBlocksTheDelete
PASS BusinessEntityLifecycleServiceTest.theRowLimitAlsoCoversTablesThatAreOnlyCounted
PASS BusinessEntityLifecycleServiceTest.refusesProductionTargetsAndEntitiesReservedByOthersHoweverTheKeyIsWritten
PASS BusinessEntityLifecycleServiceTest.aTableReachedOnlyByForeignKeyIsPartOfTheFootprint
PASS BusinessEntityLifecycleServiceTest.cloneGivesEveryCopyNewKeysAndKeepsTheJoinsIntact
PASS BusinessEntityLifecycleServiceTest.theRunClonesTheVersionThatWasPreviewed
PASS BusinessEntityLifecycleServiceTest.aFailureAfterTheCommitIsReportedAsCommittedNotFailed
PASS BusinessEntityLifecycleServiceTest.aFailedInsertLeavesTheTargetUnchanged
PASS BusinessEntityLifecycleServiceTest.decimalsKeepEveryDigit
PASS BusinessEntityLifecycleServiceTest.tablesWithTheSameNameInTwoSchemasGetSeparateKeyGroups
PASS BusinessEntityLifecycleServiceTest.theKeyReportNeedsReadAccessToTheCapsule
PASS BusinessEntityLifecycleServiceTest.reloadPutsTheStoredVersionBackAndLeavesOtherCustomersAlone
PASS BusinessEntityLifecycleServiceTest.reloadIsBlockedWhenTheVersionCannotRestoreEveryTable
PASS BusinessEntityLifecycleServiceTest.routesMustBeUnambiguousAndThePlanFollowsTheResolvedDestination
PASS BusinessEntityLifecycleServiceTest.aCascadeOnSwappedCompositeColumnsBlocksTheDelete
PASS BusinessEntityLifecycleServiceTest.aCommitWhoseAcknowledgementIsLostIsUncertainAndBlocksFurtherRuns
PASS BusinessEntityLifecycleServiceTest.unreadableForeignKeyMetadataBlocksDeleteAndReload
SKIP BusinessEntityLifecycleServiceTest.identityColumnsAreBlockedOutsidePostgres (H2 only)
PASS BusinessEntityLifecycleServiceTest.identityColumnsUseTheirSequenceOnPostgres
PASS BusinessEntityLifecycleServiceTest.newKeysKeepTheShapeOfTheOldOnes
Tests run: 22, Failures: 0, Skipped: 1
```

**Also run:**

- **Related classes, unchanged results:** `BusinessEntityCapsuleServiceTest` (3), `BusinessEntityReservationServiceTest` (11),
  `BusinessEntitySyncServiceTest` (6), `BusinessEntityExecutionLogServiceTest` (9).
- **Running application** (Spring Boot on PostgreSQL 16, V120 applied by Flyway):
  - duplicate routes are refused (HTTP 400);
  - a run set to UNCERTAIN makes the next clone preview BLOCKED, naming the run;
  - reconciling through the UI (Playwright) sets RECONCILED/COMMITTED with the user and note, and removes
    the Reconcile button.
- **Frontend:** `tsc --noEmit` and eslint are clean.

**Not run:**

- `scripts/test/lifecycle-postgres.sh` / `.ps1` themselves. Docker Hub is not reachable from the
  workspace, so the PostgreSQL run above used the same environment variables against a local server.
- The new regression tests against the round-2 code. They use the new API (`reconcile`, `columnPairs`),
  so they do not compile there. Each one was written to reproduce the reported failure:
  - finding 1: the duplicate routes were accepted;
  - finding 2: the swapped pairs matched as sets;
  - finding 3: the commit error became FAILED with "nothing was committed" and the mappings were deleted;
  - finding 4: the metadata error was a warning.
- Oracle, SQL Server, Db2 and MySQL: **not run, not claimed**. Identity columns are blocked there, and the
  other paths use plain JDBC but are untested on those engines.

## Remaining limitations

- **No two-phase commit across several target databases.** A commit error makes the run UNCERTAIN, and
  reconciling is manual: someone has to check the target.
- **A reconciliation is only as good as the check behind it.** A wrong answer, for example
  NOT_COMMITTED when the rows are there, unblocks further runs. The note and the user are recorded.
- **A run that stops in COMMITTING** blocks the entity and target, and can be reconciled after 15
  minutes. A run that is committing right now briefly blocks other runs on the same entity and target.
- **Runs recorded before V120 have no `target_ids`.** An unresolved run of that kind blocks every
  target of its entity (the conservative reading).
- **PostgreSQL reload with identity columns:** an application transaction that drew one of the reloaded
  key values from the sequence before it was moved, and has not committed yet, fails with a duplicate-key
  error. Nothing is overwritten. Sequence gaps are normal.
- **Cascades** are detected from the JDBC catalog only. Triggers that change other tables are not
  detected.
- The ID replacement report stores capsule keys and new keys as text.

---

## Round 2 (history): findings from reviews 1 and 2

| # | Finding (review) | Fix | Regression test |
|---|---|---|---|
| 1 | Delete can remove data outside the entity through an external `ON DELETE CASCADE` (R1-1) | `cascadeBlockers()` reads `DatabaseMetaData.getExportedKeys` for every entity table. It reports a **blocker** for any `CASCADE`, `SET NULL` or `SET DEFAULT` key from a table that is not an entity node joined to that parent on exactly those columns. This includes self-references. A preview with blockers is **BLOCKED** and cannot be run. The check is repeated at run time. Applies to delete and reload. | `aCascadingForeignKeyFromOutsideTheEntityBlocksTheDelete` |
| 2 | Reload deletes rows of tables whose fragment is missing, reference-only (`RAW_REF`) or truncated, and reports success (R1-2, R2-1) | For reload, `fragmentRows()` turns a missing, non-MASKED or truncated fragment into a blocker. The fragments are matched by member id against the current entity graph, so a table added after capture blocks the reload. | `reloadIsBlockedWhenTheVersionCannotRestoreEveryTable` |
| 3 | A "failed" run can already have committed data; bookkeeping ran after the commit (R1-3, R2-4) | The clone's key report is saved **before** the commit, and removed if the run fails without committing. During the commit the status is `COMMITTING`, and `committed_targets` is written after each target commits. After the commit the status is `COMMITTED`. Lineage, audit and history run afterwards, each in its own try/catch: a failure there leaves the run COMMITTED with a warning, never FAILED. A commit failure was reported as `PARTIAL` or `FAILED`; round 3 replaces this with `UNCERTAIN` (see above). `fail()` only updates rows that are still `RUNNING`/`COMMITTING`. Idempotency comes from single-use previews (finding 5). | `aFailureAfterTheCommitIsReportedAsCommittedNotFailed`, `aFailedInsertLeavesTheTargetUnchanged` |
| 4 | Reservation bypass through `"01"` vs `1`, and through extra key fields (R1-4, R2-2) | Only the declared root key columns are compared. Both sides are converted with `coerce()` to the columns' JDBC types, as SQL binding does, then put in one canonical form: numbers use `BigDecimal.stripTrailingZeros().toPlainString()`. A reservation missing a key column matches any value for it. | `refusesProductionTargetsAndEntitiesReservedByOthersHoweverTheKeyIsWritten` (`1`, `"01"`, `"1.0"`, `" 1"` with an extra field) |
| 5 | The preview is not a frozen plan; `dryRun:false` works without a preview; the clone version is not pinned; a stale UI response can enable another task (R1-5, R2-9) | **Server:** a preview stores a SHA-256 `plan_hash`. It covers the task, entity, capsule, resolved version, copies, allowTruncated, target, schema, sorted routes, typed and deduplicated keys, and the table graph. A run needs `previewRunId`. The preview must have the same user, task, capsule and version (for reload), be PLANNED and be at most 30 minutes old, and the run's hash must be equal. The preview is consumed atomically (`UPDATE … SET status='EXECUTED' WHERE id=? AND status='PLANNED'`) just before the first write. A clone takes its version from the preview. **UI:** the fingerprint includes the task identity (kind, capsule, version or entity). A response that arrives after its dialog closed is ignored (generation counter). The run button is disabled for BLOCKED previews. | `aRunNeedsItsOwnUnusedPreviewWithTheSameSettings`, `theRunClonesTheVersionThatWasPreviewed` |
| 6 | The key report does not check capsule grants or targets (R1-6, R2-5) | `keyMappings()` requires a READ grant on the run's capsule (`BusinessEntityCapsuleService.assertReadable`) and `DataSourceService.get()` visibility of the run's target and every route target. | `theKeyReportNeedsReadAccessToTheCapsule` |
| 7 | The 50,000-row limit is not enforced for counted (leaf) tables (R1-7, R2-7) | The limit is also checked in the `COUNT(*)` path. | `theRowLimitAlsoCoversTablesThatAreOnlyCounted` |
| 8 | Decimals are decoded as `double` and lose precision (R2-3) | The service's `ObjectMapper` enables `USE_BIG_DECIMAL_FOR_FLOATS`. | `decimalsKeepEveryDigit` (`1234567890123456.78`) |
| 9 | Key groups named `table.column` collide across schemas (R2-6) | Groups are named `schema.table.column` from the owner's target schema. A name that repeats within one task gets `#memberId`. | `tablesWithTheSameNameInTwoSchemasGetSeparateKeyGroups` |
| 10 | SQL Server identity columns reject explicit values (R2-8) | Identity columns are detected through `ResultSetMetaData.isAutoIncrement`. Round 3 replaces this: identity columns are handled on PostgreSQL only and blocked elsewhere (see above). | superseded by round 3 |

**Migration:** `V118` is unchanged, because it may already be applied. The new `V119__entity_task_plans.sql`
adds `plan_hash`, `preview_run_id` and `committed_targets` to `be_entity_task_runs`.


---

## Diff (backend: relative to the round-2 version)

```diff
diff --git a/scripts/test/lifecycle-postgres.ps1 b/scripts/test/lifecycle-postgres.ps1
new file mode 100644
index 0000000..64df650
--- /dev/null
+++ b/scripts/test/lifecycle-postgres.ps1
@@ -0,0 +1,28 @@
+# Runs BusinessEntityLifecycleServiceTest against a throwaway PostgreSQL container (Windows / PowerShell).
+# See lifecycle-postgres.sh for the variables; with an existing server, set them yourself and run
+#   mvn -Dtest=BusinessEntityLifecycleServiceTest test
+$ErrorActionPreference = 'Stop'
+Set-Location (Join-Path $PSScriptRoot '..\..')
+$image = if ($env:PG_IMAGE) { $env:PG_IMAGE } else { 'postgres:16' }
+$port = if ($env:PG_PORT) { $env:PG_PORT } else { '55433' }
+$name = 'scenara-lifecycle-pg'
+
+docker rm -f $name 2>$null | Out-Null
+docker run -d --name $name -e POSTGRES_PASSWORD=lifecycle -p "127.0.0.1:${port}:5432" $image | Out-Null
+try {
+    $created = $false
+    for ($i = 0; $i -lt 60 -and -not $created; $i++) {
+        docker exec $name psql -U postgres -c "CREATE DATABASE lifet" 2>$null | Out-Null
+        if ($LASTEXITCODE -eq 0) { $created = $true } else { Start-Sleep -Seconds 1 }
+    }
+    if (-not $created) { throw 'PostgreSQL did not start.' }
+    docker exec $name psql -U postgres -c "CREATE DATABASE lifem" | Out-Null
+
+    $env:SCENARA_LIFECYCLE_PG_TARGET_URL = "jdbc:postgresql://localhost:$port/lifet?user=postgres&password=lifecycle"
+    $env:SCENARA_LIFECYCLE_PG_META_URL = "jdbc:postgresql://localhost:$port/lifem?user=postgres&password=lifecycle"
+    $mvn = if (Test-Path .\mvnw.cmd) { '.\mvnw.cmd' } else { 'mvn' }
+    & $mvn -q '-Dtest=BusinessEntityLifecycleServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
+    if ($LASTEXITCODE -ne 0) { throw "Tests failed ($LASTEXITCODE)." }
+} finally {
+    docker rm -f $name 2>$null | Out-Null
+}
diff --git a/scripts/test/lifecycle-postgres.sh b/scripts/test/lifecycle-postgres.sh
new file mode 100755
index 0000000..c31e7d7
--- /dev/null
+++ b/scripts/test/lifecycle-postgres.sh
@@ -0,0 +1,28 @@
+#!/usr/bin/env bash
+# Runs BusinessEntityLifecycleServiceTest against a throwaway PostgreSQL container.
+# The same test class runs on H2 by default; these two variables switch it to PostgreSQL:
+#   SCENARA_LIFECYCLE_PG_TARGET_URL  target database (dropped and recreated by every test)
+#   SCENARA_LIFECYCLE_PG_META_URL    metadata database (dropped and recreated by every test)
+# To use an existing server instead of Docker, export both variables (two EMPTY, disposable
+# databases) and run:  mvn -Dtest=BusinessEntityLifecycleServiceTest test
+set -euo pipefail
+cd "$(dirname "$0")/../.."
+IMAGE="${PG_IMAGE:-postgres:16}"
+PORT="${PG_PORT:-55433}"
+NAME=scenara-lifecycle-pg
+
+docker rm -f "$NAME" >/dev/null 2>&1 || true
+docker run -d --name "$NAME" -e POSTGRES_PASSWORD=lifecycle -p "127.0.0.1:$PORT:5432" "$IMAGE" >/dev/null
+trap 'docker rm -f "$NAME" >/dev/null 2>&1 || true' EXIT
+
+# The image restarts once after initialising, so retry until the databases can be created.
+for _ in $(seq 1 60); do
+  if docker exec "$NAME" psql -U postgres -c "CREATE DATABASE lifet" >/dev/null 2>&1; then break; fi
+  sleep 1
+done
+docker exec "$NAME" psql -U postgres -c "CREATE DATABASE lifem" >/dev/null
+
+export SCENARA_LIFECYCLE_PG_TARGET_URL="jdbc:postgresql://localhost:$PORT/lifet?user=postgres&password=lifecycle"
+export SCENARA_LIFECYCLE_PG_META_URL="jdbc:postgresql://localhost:$PORT/lifem?user=postgres&password=lifecycle"
+if [ -x ./mvnw ]; then MVN=./mvnw; else MVN=mvn; fi
+"$MVN" -q -Dtest=BusinessEntityLifecycleServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
diff --git a/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java
index 51c2f75..95d813d 100644
--- a/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java
+++ b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java
@@ -42,6 +42,13 @@ public class BusinessEntityLifecycleController {
         return lifecycle.runs(id);
     }
 
+    /** Record what an UNCERTAIN run actually did, after checking the target. */
+    @PostMapping("/entity-tasks/{runId}/reconcile")
+    public Map<String, Object> reconcile(@PathVariable Long runId,
+                                         @RequestBody BusinessEntityLifecycleService.ReconcileRequest body) {
+        return lifecycle.reconcile(runId, body);
+    }
+
     @GetMapping("/entity-tasks/{runId}/key-mappings")
     public Map<String, Object> keyMappings(@PathVariable Long runId) {
         return lifecycle.keyMappings(runId);
diff --git a/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java
index b191047..6556789 100644
--- a/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java
+++ b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java
@@ -51,9 +51,10 @@ import java.util.regex.Pattern;
  * <p>
  * A task runs only from its preview: the preview stores a hash of its plan, and the run names the
  * preview, must produce the same hash, and uses the preview once. Commits are tracked: the run is
- * COMMITTING while targets commit, each committed target is recorded, and a failure after a commit is
- * reported as PARTIAL (some targets committed) or COMMITTED (data committed, bookkeeping incomplete),
- * never as FAILED.
+ * COMMITTING while targets commit, and each committed target is recorded. A commit that reports an error
+ * may still have committed, so the run becomes UNCERTAIN, keeps its key report, and blocks further runs
+ * on the same entity and targets until it is reconciled. A failure after the commit (audit, lineage) is
+ * reported as COMMITTED with a warning, never as FAILED.
  */
 @Service
 public class BusinessEntityLifecycleService {
@@ -98,6 +99,9 @@ public class BusinessEntityLifecycleService {
     public record CloneRequest(Integer versionNo, Integer copies, Long targetDataSourceId, String targetSchema,
                                List<TargetRoute> routes, Boolean dryRun, Boolean allowTruncated, Long previewRunId) {}
 
+    /** Recorded outcome of an UNCERTAIN run: COMMITTED or NOT_COMMITTED, with a note saying how it was checked. */
+    public record ReconcileRequest(String outcome, String note) {}
+
     public record ReloadRequest(Long targetDataSourceId, String targetSchema, List<TargetRoute> routes, Boolean dryRun,
                                 Long previewRunId) {}
 
@@ -106,14 +110,19 @@ public class BusinessEntityLifecycleService {
 
     /**
      * Status: PLANNED or BLOCKED for a preview; SUCCEEDED, COMMITTED (data committed but a follow-up
-     * step such as the audit entry failed), PARTIAL or FAILED for a run. {@code blockers} explain why a
-     * preview cannot be run.
+     * step such as the audit entry failed), UNCERTAIN (a commit reported an error; the target may or may
+     * not hold the changes) or FAILED (no commit was attempted) for a run. {@code blockers} explain why
+     * a preview cannot be run.
      */
     public record TaskResult(Long runId, String taskType, String status, boolean dryRun, String message,
                              List<Map<String, Object>> tables, List<Map<String, Object>> keyGroups,
                              List<String> warnings, List<String> blockers) {}
 
-    /** A target commit failed. {@code committed} lists the targets that had already committed. */
+    /**
+     * A target's commit call threw. The commit may still have happened (the acknowledgement can be lost
+     * after the database committed), so its outcome is unknown. {@code committed} lists the targets whose
+     * commit returned normally before it; the targets after it were never committed.
+     */
     static final class CommitFailure extends RuntimeException {
         final Long target;
         final List<Long> committed;
@@ -229,10 +238,7 @@ public class BusinessEntityLifecycleService {
         final List<Long> committedTargets = new ArrayList<>();
 
         Targets(List<Node> nodes, Long defaultTarget, String defaultSchema, List<TargetRoute> routes) {
-            Map<Long, TargetRoute> bySource = new HashMap<>();
-            if (routes != null) for (TargetRoute r : routes) {
-                if (r != null && r.sourceDataSourceId() != null && r.targetDataSourceId() != null) bySource.put(r.sourceDataSourceId(), r);
-            }
+            Map<Long, TargetRoute> bySource = routesBySource(routes);
             for (Node n : nodes) {
                 TargetRoute route = n.sourceDataSourceId() == null ? null : bySource.get(n.sourceDataSourceId());
                 Long target = route != null ? route.targetDataSourceId() : defaultTarget;
@@ -328,6 +334,25 @@ public class BusinessEntityLifecycleService {
         }
     }
 
+    /**
+     * Routes by source data source. A route without a source or target, or a second route for the same
+     * source, is refused: with duplicates the destination would depend on the order of the list.
+     */
+    static Map<Long, TargetRoute> routesBySource(List<TargetRoute> routes) {
+        Map<Long, TargetRoute> bySource = new HashMap<>();
+        if (routes == null) return bySource;
+        for (TargetRoute r : routes) {
+            if (r == null || r.sourceDataSourceId() == null || r.targetDataSourceId() == null) {
+                throw ApiException.bad("Each route needs a sourceDataSourceId and a targetDataSourceId.");
+            }
+            if (bySource.put(r.sourceDataSourceId(), r) != null) {
+                throw ApiException.bad("Source data source #" + r.sourceDataSourceId() + " has more than one route."
+                        + " Give one route per source.");
+            }
+        }
+        return bySource;
+    }
+
     /** Targets must be target-capable, visible to the caller, and never production. */
     private DataSourceEntity guardedTarget(Long id) {
         DataSourceEntity ds = dataSources.getTargetCapable(id);
@@ -497,7 +522,7 @@ public class BusinessEntityLifecycleService {
      * or change those rows, so they block the task. RESTRICT / NO ACTION references make the delete
      * fail instead, which rolls everything back.
      */
-    List<String> cascadeBlockers(List<Node> nodes, Targets targets, List<String> warnings) {
+    List<String> cascadeBlockers(List<Node> nodes, Targets targets) {
         List<String> blockers = new ArrayList<>();
         for (Node n : nodes) {
             if (n.skipped()) continue;
@@ -507,8 +532,9 @@ public class BusinessEntityLifecycleService {
             } catch (ApiException e) {
                 throw e;
             } catch (Exception e) {
-                warnings.add("Could not read the foreign keys that reference " + n.table()
-                        + " (" + e.getMessage() + "), so cascading deletes from other tables were not checked.");
+                // Without the catalog, a cascade from another table cannot be ruled out: do not delete.
+                blockers.add("The foreign keys that reference " + n.table() + " could not be read from the target's"
+                        + " catalog (" + e.getMessage() + "), so cascading deletes from other tables cannot be ruled out.");
                 continue;
             }
             for (IncomingFk fk : incoming) {
@@ -530,11 +556,33 @@ public class BusinessEntityLifecycleService {
         return blockers;
     }
 
+    /**
+     * Foreign keys that reference a node's table. The table must be found in the catalog first (in the
+     * node's schema, or the connection's current schema); an empty answer for a table the catalog does
+     * not know would otherwise look like "no references".
+     */
     private List<IncomingFk> incomingKeys(Targets targets, Node n) throws SQLException {
-        DatabaseMetaData md = targets.connection(n).getMetaData();
+        Connection c = targets.connection(n);
+        DatabaseMetaData md = c.getMetaData();
+        String schema = blank(targets.schema(n));
+        if (schema == null) {
+            try { schema = blank(c.getSchema()); } catch (SQLException | AbstractMethodError ignored) { schema = null; }
+        }
+        String found = null;
+        String foundSchema = null;
         for (String table : nameVariants(n.table())) {
+            String sv = schemaVariant(schema, table);
+            try (ResultSet rs = md.getTables(null, sv, table, null)) {
+                if (rs.next()) { found = rs.getString("TABLE_NAME"); foundSchema = rs.getString("TABLE_SCHEM"); break; }
+            }
+        }
+        if (found == null) {
+            throw new SQLException("table " + n.table() + (schema == null ? "" : " in schema " + schema) + " was not found in the catalog");
+        }
+        {
+            String table = found;
             Map<String, IncomingFk> byName = new LinkedHashMap<>();
-            try (ResultSet rs = md.getExportedKeys(null, schemaVariant(targets.schema(n), table), table)) {
+            try (ResultSet rs = md.getExportedKeys(null, foundSchema, table)) {
                 while (rs.next()) {
                     String fkTable = rs.getString("FKTABLE_NAME");
                     String fkSchema = rs.getString("FKTABLE_SCHEM");
@@ -550,9 +598,8 @@ public class BusinessEntityLifecycleService {
                     fk.parentColumns().add(rs.getString("PKCOLUMN_NAME").toLowerCase(Locale.ROOT));
                 }
             }
-            if (!byName.isEmpty()) return new ArrayList<>(byName.values());
+            return new ArrayList<>(byName.values());
         }
-        return List.of();
     }
 
     /** True when an entity table is the referencing table and is joined to {@code parent} on exactly these columns. */
@@ -563,14 +610,112 @@ public class BusinessEntityLifecycleService {
             if (!Objects.equals(targets.targetId(c), targets.targetId(parent))) continue;
             String schema = targets.schema(c);
             if (schema != null && fk.schema() != null && !schema.equalsIgnoreCase(fk.schema())) continue;
-            if (new HashSet<>(lower(c.childColumns())).equals(new HashSet<>(fk.columns()))
-                    && new HashSet<>(lower(c.parentColumns())).equals(new HashSet<>(fk.parentColumns()))) {
+            // Compare child -> parent column pairs: (a->x, b->y) is not the same join as (a->y, b->x).
+            if (columnPairs(c.childColumns(), c.parentColumns()).equals(columnPairs(fk.columns(), fk.parentColumns()))) {
                 return true;
             }
         }
         return false;
     }
 
+    static Set<String> columnPairs(List<String> child, List<String> parent) {
+        Set<String> pairs = new HashSet<>();
+        for (int i = 0; i < child.size(); i++) {
+            pairs.add(child.get(i).toLowerCase(Locale.ROOT) + "->" + (i < parent.size() ? parent.get(i).toLowerCase(Locale.ROOT) : "?"));
+        }
+        return pairs;
+    }
+
+    // ------------------------------------------------------------------ unresolved runs
+
+    /**
+     * Runs on this entity whose outcome is unknown (UNCERTAIN, or stopped while COMMITTING) and that wrote
+     * to one of these targets. Another run could duplicate or undo what they did, so they must be
+     * reconciled first.
+     */
+    List<String> unresolvedRunBlockers(Long entityId, Long currentRunId, Targets targets) {
+        Set<Long> mine = new HashSet<>(targets.byId.keySet());
+        List<String> blockers = new ArrayList<>();
+        List<Map<String, Object>> open = jdbc.queryForList("""
+                SELECT id, task_type AS "taskType", status, requested_by AS "requestedBy", target_ids AS "targetIds",
+                       target_data_source_id AS "targetId"
+                  FROM be_entity_task_runs
+                 WHERE entity_id = ? AND dry_run = FALSE AND status IN ('UNCERTAIN', 'COMMITTING') AND id <> ?
+                 ORDER BY id
+                """, entityId, currentRunId);
+        for (Map<String, Object> r : open) {
+            Set<Long> theirs = parseIds(r.get("targetIds"));
+            if (theirs.isEmpty() && asLong(r.get("targetId")) != null) theirs.add(asLong(r.get("targetId")));
+            if (!theirs.isEmpty() && Collections.disjoint(theirs, mine)) continue;
+            blockers.add("Run #" + r.get("id") + " (" + r.get("taskType") + " by " + r.get("requestedBy") + ") is "
+                    + r.get("status") + ": its commit on " + joinIds(new ArrayList<>(theirs)) + " did not confirm, so the"
+                    + " target may or may not hold its changes. Check the target and record the outcome"
+                    + " (Reconcile) before running another task on this entity there.");
+        }
+        return blockers;
+    }
+
+    private void recordTargets(Long runId, Targets t) {
+        jdbc.update("UPDATE be_entity_task_runs SET target_ids = ? WHERE id = ?", clip(joinIds(new ArrayList<>(t.byId.keySet()))), runId);
+    }
+
+    private static Set<Long> parseIds(Object raw) {
+        Set<Long> ids = new LinkedHashSet<>();
+        if (raw == null) return ids;
+        for (String part : String.valueOf(raw).split(",")) {
+            Long id = asLong(part.replace("#", "").trim());
+            if (id != null) ids.add(id);
+        }
+        return ids;
+    }
+
+    /**
+     * Record what an UNCERTAIN run actually did, after checking the target. Only the user who ran it or an
+     * admin can do this. A run stuck in COMMITTING can be reconciled once it is 15 minutes old.
+     */
+    public Map<String, Object> reconcile(Long runId, ReconcileRequest req) {
+        String outcome = req == null || req.outcome() == null ? "" : req.outcome().trim().toUpperCase(Locale.ROOT);
+        if (!Set.of("COMMITTED", "NOT_COMMITTED").contains(outcome)) {
+            throw ApiException.bad("Outcome must be COMMITTED or NOT_COMMITTED.");
+        }
+        String note = req.note() == null ? null : blank(req.note());
+        if (note == null) throw ApiException.bad("Say how the target was checked (for example, the rows found).");
+        List<Map<String, Object>> found = jdbc.queryForList("""
+                SELECT entity_id AS "entityId", status, requested_by AS "requestedBy", started_at AS "startedAt"
+                  FROM be_entity_task_runs WHERE id = ?
+                """, runId);
+        if (found.isEmpty()) throw ApiException.notFound("Entity task run not found: " + runId);
+        Map<String, Object> run = found.get(0);
+        entities.getDetail(asLong(run.get("entityId")));
+        AccessPrincipal principal = AccessContext.current().orElse(null);
+        boolean admin = principal != null && principal.isAdmin();
+        if (!admin && !currentUsername().equalsIgnoreCase(String.valueOf(run.get("requestedBy")))) {
+            throw ApiException.forbidden("Only " + run.get("requestedBy") + " or an admin can reconcile run #" + runId + ".");
+        }
+        String status = String.valueOf(run.get("status"));
+        if ("COMMITTING".equals(status)) {
+            Instant started = run.get("startedAt") instanceof Timestamp ts ? ts.toInstant()
+                    : run.get("startedAt") instanceof java.time.OffsetDateTime odt ? odt.toInstant() : Instant.now();
+            if (started.isAfter(Instant.now().minus(Duration.ofMinutes(15)))) {
+                throw ApiException.conflict("Run #" + runId + " may still be committing. Try again later.");
+            }
+        } else if (!"UNCERTAIN".equals(status)) {
+            throw ApiException.conflict("Run #" + runId + " is " + status + "; only UNCERTAIN runs need reconciling.");
+        }
+        int updated = jdbc.update("""
+                UPDATE be_entity_task_runs SET status = 'RECONCILED', reconciled_outcome = ?, reconciled_by = ?,
+                       reconciled_at = ?, reconcile_note = ?
+                 WHERE id = ? AND status IN ('UNCERTAIN', 'COMMITTING')
+                """, outcome, currentUsername(), Timestamp.from(Instant.now()), clip2000(note), runId);
+        if (updated != 1) throw ApiException.conflict("Run #" + runId + " was reconciled by someone else.");
+        safeAudit("BUSINESS_ENTITY_TASK_RECONCILE", "run=" + runId + " outcome=" + outcome);
+        Map<String, Object> out = new LinkedHashMap<>();
+        out.put("runId", runId);
+        out.put("status", "RECONCILED");
+        out.put("outcome", outcome);
+        return out;
+    }
+
     // ------------------------------------------------------------------ previews and plans
 
     /**
@@ -625,7 +770,8 @@ public class BusinessEntityLifecycleService {
 
     /** SHA-256 of everything the task would do: task, capsule version, targets, keys and the table graph. */
     String planHash(String type, Long entityId, Long instanceId, Integer versionNo, Integer copies, Boolean allowTruncated,
-                    Long target, String schema, List<TargetRoute> routes, List<List<Object>> keys, List<Node> nodes) {
+                    Long target, String schema, List<TargetRoute> routes, List<List<Object>> keys, List<Node> nodes,
+                    Targets targets) {
         Map<String, Object> plan = new LinkedHashMap<>();
         plan.put("type", type);
         plan.put("entity", entityId);
@@ -648,8 +794,11 @@ public class BusinessEntityLifecycleService {
         plan.put("keys", k);
         List<String> g = new ArrayList<>();
         for (Node n : nodes) {
+            // Where each table's rows actually go: the resolved data source, its connection, schema and table.
+            DataSourceEntity ds = targets.target(n);
             g.add(n.memberId() + ":" + n.table() + ":" + n.schema() + ":" + n.parent() + ":" + n.parentColumns() + ":"
-                    + n.childColumns() + ":" + (n.skipped() ? "skipped" : ""));
+                    + n.childColumns() + ":" + (n.skipped() ? "skipped" : "") + " -> #" + targets.targetId(n) + " "
+                    + (ds == null ? "" : ds.getJdbcUrl() + " " + ds.getUsername()) + " " + targets.schema(n) + "." + n.table());
         }
         plan.put("graph", g);
         try {
@@ -740,11 +889,13 @@ public class BusinessEntityLifecycleService {
             Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
             try {
                 List<String> warnings = new ArrayList<>(warnings(nodes));
+                recordTargets(runId, t);
                 List<List<Object>> rootKeys = normalizedKeys(nodes.get(0), t, req.businessKeys());
                 String hash = planHash("DELETE", entityId, null, null, null, null, req.targetDataSourceId(),
-                        req.targetSchema(), req.routes(), rootKeys, nodes);
+                        req.targetSchema(), req.routes(), rootKeys, nodes, t);
                 guardReservations(entityId, rootKeys, nodes.get(0), t);
-                List<String> blockers = cascadeBlockers(nodes, t, warnings);
+                List<String> blockers = new ArrayList<>(unresolvedRunBlockers(entityId, runId, t));
+                blockers.addAll(cascadeBlockers(nodes, t));
                 Footprint footprint = readFootprint(nodes, t, rootKeys);
                 if (dryRun) {
                     List<Map<String, Object>> tables = new ArrayList<>();
@@ -793,15 +944,17 @@ public class BusinessEntityLifecycleService {
             List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
             Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
             try {
+                recordTargets(runId, t);
                 List<String> warnings = new ArrayList<>(warnings(nodes));
-                List<String> blockers = new ArrayList<>();
+                List<String> blockers = new ArrayList<>(unresolvedRunBlockers(entityId, runId, t));
                 // Reload deletes before it inserts, so every table must have a complete, restorable fragment.
                 Map<Integer, List<Map<String, Object>>> rows = fragmentRows(nodes, source.fragments(), warnings, blockers, versionNo);
                 List<List<Object>> rootKeys = normalizedKeys(nodes.get(0), t, List.of(businessKey));
                 String hash = planHash("RELOAD", entityId, instanceId, versionNo, null, null, req.targetDataSourceId(),
-                        req.targetSchema(), req.routes(), rootKeys, nodes);
+                        req.targetSchema(), req.routes(), rootKeys, nodes, t);
                 guardReservations(entityId, rootKeys, nodes.get(0), t);
-                blockers.addAll(cascadeBlockers(nodes, t, warnings));
+                blockers.addAll(cascadeBlockers(nodes, t));
+                blockers.addAll(identityBlockers(nodes, t, rows, true));
                 Footprint footprint = readFootprint(nodes, t, rootKeys);
                 if (dryRun) {
                     List<Map<String, Object>> tables = new ArrayList<>();
@@ -877,8 +1030,9 @@ public class BusinessEntityLifecycleService {
             List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
             Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
             try {
+                recordTargets(runId, t);
                 List<String> warnings = new ArrayList<>(warnings(nodes));
-                List<String> blockers = new ArrayList<>();
+                List<String> blockers = new ArrayList<>(unresolvedRunBlockers(entityId, runId, t));
                 if (Boolean.TRUE != req.allowTruncated()) {
                     for (BeEntityFragmentEntity f : source.fragments()) {
                         if (f.isTruncated()) {
@@ -896,7 +1050,8 @@ public class BusinessEntityLifecycleService {
                             + " rows. Use fewer copies.");
                 }
                 String hash = planHash("CLONE", entityId, instanceId, source.versionNo(), copies, req.allowTruncated(),
-                        req.targetDataSourceId(), req.targetSchema(), req.routes(), null, nodes);
+                        req.targetDataSourceId(), req.targetSchema(), req.routes(), null, nodes, t);
+                blockers.addAll(identityBlockers(nodes, t, rows, false));
                 List<KeyGroup> groups = keyGroups(nodes, t, warnings);
                 Map<String, Map<String, Object>> distinctByGroup = new LinkedHashMap<>();
                 for (KeyGroup g : groups) distinctByGroup.put(g.name(), distinctValues(g, rows));
@@ -1104,6 +1259,8 @@ public class BusinessEntityLifecycleService {
         if (distinct.isEmpty()) return perCopy;
         List<String> sources = new ArrayList<>(distinct.keySet());
         long need = (long) sources.size() * copies;
+        String sequence = groupSequence(g, nodes, targets);
+        if (sequence != null) return allocateFromSequence(g, nodes, targets, distinct, sources, copies, sequence);
         long targetMax = targetMaxNumber(g, nodes, targets);
         for (int attempt = 0; attempt < 8; attempt++) {
             long highWater = readHighWater(g.name(), targetId);
@@ -1135,6 +1292,50 @@ public class BusinessEntityLifecycleService {
         throw ApiException.conflict("Key values for " + g.name() + " are being allocated by another task. Try again.");
     }
 
+    /**
+     * Values drawn with nextval from the identity column's own sequence: other sessions using the same
+     * sequence can never be handed the same values, so the application's own inserts cannot collide with
+     * cloned keys. Values already present in the target are skipped.
+     */
+    private List<Map<String, Object>> allocateFromSequence(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct,
+                                                           List<String> sources, int copies, String sequence) throws SQLException {
+        List<Map<String, Object>> perCopy = new ArrayList<>();
+        for (int i = 0; i < copies; i++) perCopy.add(new LinkedHashMap<>());
+        Connection c = targets.connection(nodes.get(g.columns().get(0).getKey()));
+        ArrayDeque<int[]> open = new ArrayDeque<>();
+        for (int k = 0; k < copies; k++) for (int i = 0; i < sources.size(); i++) open.add(new int[]{k, i});
+        long need = (long) sources.size() * copies;
+        long drawn = 0;
+        while (!open.isEmpty()) {
+            List<int[]> slots = new ArrayList<>();
+            while (slots.size() < IN_CHUNK && !open.isEmpty()) slots.add(open.poll());
+            List<Long> numbers = drawSequence(c, sequence, slots.size());
+            List<Object> values = new ArrayList<>();
+            for (int k = 0; k < slots.size(); k++) values.add(shape(distinct.get(sources.get(slots.get(k)[1])), numbers.get(k)));
+            drawn += values.size();
+            if (drawn > need * 4 + 10_000)
+                throw ApiException.conflict("Could not find free key values for " + g.name() + " in sequence " + sequence + ".");
+            Set<String> taken = existingValues(g, nodes, targets, values);
+            for (int k = 0; k < slots.size(); k++) {
+                if (taken.contains(String.valueOf(values.get(k)))) { open.add(slots.get(k)); continue; }
+                perCopy.get(slots.get(k)[0]).put(sources.get(slots.get(k)[1]), values.get(k));
+            }
+        }
+        return perCopy;
+    }
+
+    /** The PostgreSQL sequence of the first identity column in a group, or null. */
+    private String groupSequence(KeyGroup g, List<Node> nodes, Targets targets) throws SQLException {
+        for (Map.Entry<Integer, String> col : g.columns()) {
+            Node n = nodes.get(col.getKey());
+            if (!targets.identity(n).contains(col.getValue())) continue;
+            Connection c = targets.connection(n);
+            if (!isPostgres(c)) return null; // blocked earlier by identityBlockers
+            return pgSequence(c, targets, n, col.getValue());
+        }
+        return null;
+    }
+
     /** A new value with the same shape as the old one: 10025 → 10026, "CUST-00042" → "CUST-00107". */
     static Object shape(Object source, long n) {
         if (source instanceof BigDecimal) return BigDecimal.valueOf(n);
@@ -1181,6 +1382,8 @@ public class BusinessEntityLifecycleService {
 
     private Object previewStart(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct) throws SQLException {
         if (distinct.isEmpty()) return null;
+        String sequence = groupSequence(g, nodes, targets);
+        if (sequence != null) return "next values of " + sequence;
         Long targetId = targets.targetId(nodes.get(g.columns().get(0).getKey()));
         long start = Math.max(readHighWater(g.name(), targetId), targetMaxNumber(g, nodes, targets)) + 1;
         return shape(distinct.values().iterator().next(), start);
@@ -1245,7 +1448,9 @@ public class BusinessEntityLifecycleService {
         List<Map<String, Object>> list = jdbc.queryForList("""
                 SELECT id, entity_id AS "entityId", instance_id AS "instanceId", task_type AS "taskType", status,
                        dry_run AS "dryRun", target_data_source_id AS "targetDataSourceId", version_no AS "versionNo",
-                       copies, message, requested_by AS "requestedBy", started_at AS "startedAt", finished_at AS "finishedAt"
+                       copies, message, requested_by AS "requestedBy", started_at AS "startedAt", finished_at AS "finishedAt",
+                       target_ids AS "targetIds", reconciled_outcome AS "reconciledOutcome", reconciled_by AS "reconciledBy",
+                       reconcile_note AS "reconcileNote"
                   FROM be_entity_task_runs WHERE entity_id = ? ORDER BY id DESC
                 """, entityId);
         return list.size() > 100 ? list.subList(0, 100) : list;
@@ -1258,7 +1463,8 @@ public class BusinessEntityLifecycleService {
     public Map<String, Object> keyMappings(Long runId) {
         List<Map<String, Object>> run = jdbc.queryForList("""
                 SELECT entity_id AS "entityId", instance_id AS "instanceId", task_type AS "taskType", status,
-                       target_data_source_id AS "targetId", request_json AS "request"
+                       target_data_source_id AS "targetId", request_json AS "request", target_ids AS "targetIds",
+                       reconciled_outcome AS "reconciledOutcome"
                   FROM be_entity_task_runs WHERE id = ?
                 """, runId);
         if (run.isEmpty()) throw ApiException.notFound("Entity task run not found: " + runId);
@@ -1267,6 +1473,7 @@ public class BusinessEntityLifecycleService {
         if (instanceId != null) capsules.assertReadable(instanceId);
         Set<Long> targetIds = new LinkedHashSet<>();
         if (asLong(run.get(0).get("targetId")) != null) targetIds.add(asLong(run.get(0).get("targetId")));
+        targetIds.addAll(parseIds(run.get(0).get("targetIds")));
         try {
             Map<String, Object> request = json.readValue(String.valueOf(run.get(0).get("request")),
                     new TypeReference<LinkedHashMap<String, Object>>() {});
@@ -1285,6 +1492,7 @@ public class BusinessEntityLifecycleService {
         out.put("runId", runId);
         out.put("taskType", run.get(0).get("taskType"));
         out.put("status", run.get(0).get("status"));
+        out.put("reconciledOutcome", run.get(0).get("reconciledOutcome"));
         out.put("mappings", rows);
         return out;
     }
@@ -1339,6 +1547,120 @@ public class BusinessEntityLifecycleService {
         return rows;
     }
 
+    // ------------------------------------------------------------------ identity columns
+
+    static final long MAX_SEQUENCE_ADVANCE = 1_000_000;
+
+    /**
+     * Identity (auto-increment) columns that would receive explicit values. The table's own counter does
+     * not know about those values and could hand them out again later. Only PostgreSQL is handled (the
+     * values come from, or the counter is moved past them with, nextval on the column's sequence); on any
+     * other engine the task is blocked. For reload, the counter must not be more than
+     * MAX_SEQUENCE_ADVANCE behind the values.
+     */
+    List<String> identityBlockers(List<Node> nodes, Targets targets, Map<Integer, List<Map<String, Object>>> rows, boolean reload)
+            throws SQLException {
+        List<String> blockers = new ArrayList<>();
+        for (Node n : nodes) {
+            List<Map<String, Object>> tableRows = rows.getOrDefault(n.index(), List.of());
+            if (n.skipped() || tableRows.isEmpty()) continue;
+            List<String> cols = identityColumnsWithValues(targets, n, tableRows);
+            if (cols.isEmpty()) continue;
+            Connection c = targets.connection(n);
+            if (!isPostgres(c)) {
+                blockers.add(n.table() + "." + String.join(", ", cols) + " is an identity (auto-increment) column on "
+                        + c.getMetaData().getDatabaseProductName() + ". Loading stored key values into identity columns is"
+                        + " only supported on PostgreSQL targets, where the column's sequence is moved past them; on this"
+                        + " engine the table's counter could later hand out the same values.");
+                continue;
+            }
+            for (String col : cols) {
+                String seq = pgSequence(c, targets, n, col);
+                if (seq == null) {
+                    blockers.add(n.table() + "." + col + " is generated by a default that is not an owned sequence, so its"
+                            + " counter cannot be moved past the loaded values.");
+                    continue;
+                }
+                if (!reload) continue; // clone keys are drawn from the sequence itself
+                long max = maxNumber(tableRows, col);
+                long last = sequencePosition(c, seq);
+                if (max - last > MAX_SEQUENCE_ADVANCE) {
+                    blockers.add(n.table() + "." + col + ": sequence " + seq + " is at " + last + " and the version holds "
+                            + max + "; moving it more than " + MAX_SEQUENCE_ADVANCE + " values is refused.");
+                }
+            }
+        }
+        return blockers;
+    }
+
+    private List<String> identityColumnsWithValues(Targets targets, Node n, List<Map<String, Object>> rows) throws SQLException {
+        Set<String> identity = targets.identity(n);
+        List<String> out = new ArrayList<>();
+        if (identity.isEmpty()) return out;
+        Set<String> present = new LinkedHashSet<>();
+        for (Map<String, Object> r : rows) present.addAll(r.keySet());
+        for (String col : present) if (identity.contains(col)) out.add(col);
+        return out;
+    }
+
+    private static boolean isPostgres(Connection c) throws SQLException {
+        return String.valueOf(c.getMetaData().getDatabaseProductName()).toLowerCase(Locale.ROOT).contains("postgresql");
+    }
+
+    /** pg_get_serial_sequence for identity and serial columns; null when the default is not an owned sequence. */
+    private String pgSequence(Connection c, Targets targets, Node n, String col) throws SQLException {
+        try (PreparedStatement ps = c.prepareStatement("SELECT pg_get_serial_sequence(?, ?)")) {
+            ps.setString(1, BusinessEntitySql.name(c, targets.schema(n), n.table()));
+            ps.setString(2, col);
+            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
+        }
+    }
+
+    private static long sequencePosition(Connection c, String seq) throws SQLException {
+        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(pg_sequence_last_value(CAST(? AS regclass)), 0)")) {
+            ps.setString(1, seq);
+            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
+        }
+    }
+
+    /** {@code count} values from a sequence with nextval, in the order drawn. */
+    private static List<Long> drawSequence(Connection c, String seq, long count) throws SQLException {
+        List<Long> out = new ArrayList<>();
+        try (PreparedStatement ps = c.prepareStatement("SELECT nextval(CAST(? AS regclass)) FROM generate_series(1, ?)")) {
+            ps.setString(1, seq);
+            ps.setLong(2, count);
+            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getLong(1)); }
+        }
+        return out;
+    }
+
+    /**
+     * Move a sequence past {@code max} using nextval only. nextval never goes backwards and never hands
+     * the same value to two sessions, so this is safe while other sessions insert; setval is not.
+     */
+    private static void advanceSequence(Connection c, String seq, long max) throws SQLException {
+        long v = drawSequence(c, seq, 1).get(0);
+        for (int round = 0; v < max; round++) {
+            long need = max - v;
+            if (need > MAX_SEQUENCE_ADVANCE || round >= 4) {
+                throw ApiException.conflict("Sequence " + seq + " is at " + v + " and would have to move to " + max
+                        + "; this is refused. Nothing was committed.");
+            }
+            List<Long> drawn = drawSequence(c, seq, need);
+            v = drawn.isEmpty() ? v : Collections.max(drawn);
+        }
+    }
+
+    private static long maxNumber(List<Map<String, Object>> rows, String col) {
+        long max = Long.MIN_VALUE;
+        for (Map<String, Object> r : rows) {
+            Object v = r.get(col);
+            if (v == null) continue;
+            try { max = Math.max(max, new BigDecimal(String.valueOf(v).trim()).longValue()); } catch (NumberFormatException ignored) { }
+        }
+        return max == Long.MIN_VALUE ? 0 : max;
+    }
+
     private long insertRows(Targets targets, Node n, List<Map<String, Object>> rows) throws SQLException {
         if (rows.isEmpty()) return 0;
         Connection c = targets.connection(n);
@@ -1348,18 +1670,20 @@ public class BusinessEntityLifecycleService {
         String sql = "INSERT INTO " + BusinessEntitySql.name(c, targets.schema(n), n.table()) + " (" + names + ") VALUES ("
                 + String.join(",", Collections.nCopies(cols.size(), "?")) + ")";
         Map<String, Integer> types = targets.types(n);
-        Set<String> identity = new HashSet<>(targets.identity(n));
-        identity.retainAll(cols);
-        String product = String.valueOf(c.getMetaData().getDatabaseProductName()).toLowerCase(Locale.ROOT);
-        String table = BusinessEntitySql.name(c, targets.schema(n), n.table());
-        boolean sqlServerIdentity = !identity.isEmpty() && product.contains("microsoft sql server");
-        if (!identity.isEmpty() && product.contains("postgresql")) {
-            // explicit values for GENERATED ALWAYS identity columns; harmless for BY DEFAULT and serial
+        List<String> identity = identityColumnsWithValues(targets, n, rows);
+        if (!identity.isEmpty()) {
+            if (!isPostgres(c)) {
+                throw ApiException.conflict(n.table() + " has identity columns; loading them is only supported on PostgreSQL targets.");
+            }
+            // Move each column's sequence past the values first, so the application's next inserts do not
+            // draw them; then allow explicit values for GENERATED ALWAYS columns.
+            for (String col : identity) {
+                String seq = pgSequence(c, targets, n, col);
+                if (seq == null) throw ApiException.conflict(n.table() + "." + col + " has no owned sequence to move past the loaded values.");
+                advanceSequence(c, seq, maxNumber(rows, col));
+            }
             sql = sql.replace(") VALUES (", ") OVERRIDING SYSTEM VALUE VALUES (");
         }
-        if (sqlServerIdentity) {
-            try (Statement st = c.createStatement()) { st.execute("SET IDENTITY_INSERT " + table + " ON"); }
-        }
         long inserted = 0;
         try (PreparedStatement ps = c.prepareStatement(sql)) {
             int pending = 0;
@@ -1372,12 +1696,7 @@ public class BusinessEntityLifecycleService {
         } catch (SQLException e) {
             SQLException next = e.getNextException();
             throw ApiException.conflict("Could not insert into " + n.table() + ": "
-                    + (next != null ? next.getMessage() : e.getMessage()) + " Nothing was changed.");
-        } finally {
-            if (sqlServerIdentity) {
-                try (Statement st = c.createStatement()) { st.execute("SET IDENTITY_INSERT " + table + " OFF"); }
-                catch (SQLException ignored) { /* the transaction is rolled back or committed next */ }
-            }
+                    + (next != null ? next.getMessage() : e.getMessage()) + " Nothing was committed.");
         }
         return inserted;
     }
@@ -1634,21 +1953,19 @@ public class BusinessEntityLifecycleService {
     }
 
     /**
-     * Record a failure. Only a run that has not committed can become FAILED; a commit that failed after
-     * other targets committed is PARTIAL. A run already COMMITTED is never changed here.
+     * Record a failure. FAILED means no commit was attempted, so the target was not changed and the key
+     * report is removed. If a commit call threw, the outcome is unknown: the run becomes UNCERTAIN, keeps
+     * its key report, and blocks further runs on the entity and targets until it is reconciled.
      */
     private RuntimeException fail(Long runId, Exception e) {
         String message = e instanceof ApiException ? e.getMessage() : "Task failed: " + e.getMessage();
         String status = "FAILED";
         if (e instanceof CommitFailure cf) {
-            if (cf.committed.isEmpty()) {
-                message = "The commit on target #" + cf.target + " failed: " + cf.getMessage() + " Nothing was committed.";
-            } else {
-                status = "PARTIAL";
-                message = "Target(s) " + joinIds(cf.committed) + " committed, but the commit on target #" + cf.target
-                        + " failed: " + cf.getMessage() + " The other targets were rolled back. Check the targets before"
-                        + " running the task again.";
-            }
+            status = "UNCERTAIN";
+            message = "The commit on target #" + cf.target + " reported an error (" + cf.getMessage() + "). The database"
+                    + " may have committed before the error, so the target may or may not hold this run's changes."
+                    + (cf.committed.isEmpty() ? "" : " Target(s) " + joinIds(cf.committed) + " committed.")
+                    + " Check the target, then record the outcome (Reconcile) before running this task again.";
         }
         try {
             jdbc.update("UPDATE be_entity_task_runs SET status = ?, message = ?, finished_at = ? "
diff --git a/src/main/resources/db/migration/V120__entity_task_reconcile.sql b/src/main/resources/db/migration/V120__entity_task_reconcile.sql
new file mode 100644
index 0000000..d0ccfbc
--- /dev/null
+++ b/src/main/resources/db/migration/V120__entity_task_reconcile.sql
@@ -0,0 +1,7 @@
+-- A commit that reports an error may still have committed. Such runs are UNCERTAIN and block further
+-- runs on the same entity and targets until someone records what the target actually holds.
+ALTER TABLE be_entity_task_runs ADD COLUMN target_ids VARCHAR(1000);
+ALTER TABLE be_entity_task_runs ADD COLUMN reconciled_outcome VARCHAR(20);
+ALTER TABLE be_entity_task_runs ADD COLUMN reconciled_by VARCHAR(200);
+ALTER TABLE be_entity_task_runs ADD COLUMN reconciled_at TIMESTAMP WITH TIME ZONE;
+ALTER TABLE be_entity_task_runs ADD COLUMN reconcile_note VARCHAR(2000);
diff --git a/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java b/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java
index 56c584e..ab45618 100644
--- a/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java
+++ b/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java
@@ -12,8 +12,14 @@ import org.junit.jupiter.api.Test;
 import org.springframework.jdbc.core.JdbcTemplate;
 import org.springframework.jdbc.datasource.DriverManagerDataSource;
 
+import java.lang.reflect.InvocationHandler;
+import java.lang.reflect.InvocationTargetException;
+import java.lang.reflect.Proxy;
 import java.nio.file.Files;
 import java.nio.file.Path;
+import java.sql.Connection;
+import java.sql.DatabaseMetaData;
+import java.sql.SQLException;
 import java.sql.Timestamp;
 import java.time.Instant;
 import java.util.*;
@@ -22,10 +28,24 @@ import static org.junit.jupiter.api.Assertions.*;
 import static org.mockito.ArgumentMatchers.*;
 import static org.mockito.Mockito.*;
 
-/** Clone, reload and delete against a real (H2) target: key replacement, delete order and guards. */
+/**
+ * Clone, reload and delete against a real target: key replacement, delete order and guards.
+ * <p>
+ * By default the target and the metadata tables are H2 databases in PostgreSQL mode. To run the same
+ * tests on PostgreSQL, set {@code SCENARA_LIFECYCLE_PG_TARGET_URL} and {@code SCENARA_LIFECYCLE_PG_META_URL}
+ * to two empty, disposable databases (each test drops and recreates their {@code public} schema), for
+ * example {@code jdbc:postgresql://localhost:5432/lifet?user=postgres&password=...}. See
+ * {@code scripts/test/lifecycle-postgres.sh}. Tests that only apply to one engine are skipped on the other.
+ */
 class BusinessEntityLifecycleServiceTest {
-    private static final String TARGET_URL = "jdbc:h2:mem:lifecycle_target;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
-    private static final String META_URL = "jdbc:h2:mem:lifecycle_meta;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
+    private static final String PG_TARGET_URL = System.getenv("SCENARA_LIFECYCLE_PG_TARGET_URL");
+    private static final String PG_META_URL = System.getenv("SCENARA_LIFECYCLE_PG_META_URL");
+    private static final boolean POSTGRES = PG_TARGET_URL != null && !PG_TARGET_URL.isBlank()
+            && PG_META_URL != null && !PG_META_URL.isBlank();
+    private static final String TARGET_URL = POSTGRES ? PG_TARGET_URL
+            : "jdbc:h2:mem:lifecycle_target;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
+    private static final String META_URL = POSTGRES ? PG_META_URL
+            : "jdbc:h2:mem:lifecycle_meta;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
 
     private JdbcTemplate target;
     private JdbcTemplate meta;
@@ -35,13 +55,22 @@ class BusinessEntityLifecycleServiceTest {
     private DataSourceEntity targetDs;
     private BusinessEntityLifecycleService service;
     private AuditService audit;
+    private FaultyConnections connectionFactory;
 
     @BeforeEach
     void setUp() throws Exception {
         target = new JdbcTemplate(new DriverManagerDataSource(TARGET_URL));
         meta = new JdbcTemplate(new DriverManagerDataSource(META_URL));
-        target.execute("DROP ALL OBJECTS");
-        meta.execute("DROP ALL OBJECTS");
+        if (POSTGRES) {
+            target.execute("DROP SCHEMA IF EXISTS arch CASCADE");
+            target.execute("DROP SCHEMA public CASCADE");
+            target.execute("CREATE SCHEMA public");
+            meta.execute("DROP SCHEMA public CASCADE");
+            meta.execute("CREATE SCHEMA public");
+        } else {
+            target.execute("DROP ALL OBJECTS");
+            meta.execute("DROP ALL OBJECTS");
+        }
         target.execute("CREATE TABLE customers (customer_id BIGINT PRIMARY KEY, name VARCHAR(80))");
         target.execute("CREATE TABLE accounts (account_id VARCHAR(20) PRIMARY KEY, customer_id BIGINT NOT NULL REFERENCES customers(customer_id))");
         target.execute("CREATE TABLE transactions (txn_id BIGINT PRIMARY KEY, account_id VARCHAR(20) NOT NULL REFERENCES accounts(account_id),"
@@ -51,7 +80,8 @@ class BusinessEntityLifecycleServiceTest {
         target.update("INSERT INTO transactions VALUES (10, 'ACC-0001', 1.00, TIMESTAMP '2026-01-01 09:00:00'),"
                 + " (11, 'ACC-0002', 2.00, NULL), (12, 'ACC-0003', 3.00, NULL), (13, 'ACC-0001', 4.00, NULL)");
 
-        for (String file : List.of("V118__entity_lifecycle_tasks.sql", "V119__entity_task_plans.sql")) {
+        for (String file : List.of("V118__entity_lifecycle_tasks.sql", "V119__entity_task_plans.sql",
+                "V120__entity_task_reconcile.sql")) {
             String migration = Files.readString(Path.of("src/main/resources/db/migration/" + file)).replaceAll("(?m)^--.*$", "");
             for (String statement : migration.split(";")) {
                 String sql = statement.trim();
@@ -68,13 +98,52 @@ class BusinessEntityLifecycleServiceTest {
         targetDs = new DataSourceEntity();
         targetDs.setId(500L);
         targetDs.setName("uat");
-        targetDs.setKind("H2");
+        targetDs.setKind(POSTGRES ? "POSTGRES" : "H2");
         targetDs.setJdbcUrl(TARGET_URL);
         targetDs.setRole("BOTH");
         targetDs.setEnvironment("UAT");
         when(dataSources.getTargetCapable(500L)).thenReturn(targetDs);
         audit = mock(AuditService.class);
-        service = new BusinessEntityLifecycleService(entities, capsules, dataSources, new ConnectionFactory(), meta, audit);
+        connectionFactory = new FaultyConnections();
+        service = new BusinessEntityLifecycleService(entities, capsules, dataSources, connectionFactory, meta, audit);
+    }
+
+    /**
+     * Real connections with injectable faults: a commit that succeeds and then throws (the acknowledgement
+     * was lost), and a catalog that refuses to list foreign keys.
+     */
+    static final class FaultyConnections extends ConnectionFactory {
+        volatile boolean commitThenThrow;
+        volatile boolean exportedKeysFail;
+
+        @Override
+        public Connection openForBulk(DataSourceEntity ds) {
+            Connection real = super.openForBulk(ds);
+            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
+                    (proxy, method, args) -> {
+                        if (method.getName().equals("commit") && commitThenThrow) {
+                            real.commit();
+                            throw new SQLException("I/O error: connection reset while reading the commit acknowledgement");
+                        }
+                        if (method.getName().equals("getMetaData") && exportedKeysFail) {
+                            DatabaseMetaData md = real.getMetaData();
+                            InvocationHandler h = (p2, m2, a2) -> {
+                                if (m2.getName().equals("getExportedKeys")) throw new SQLException("permission denied for the catalog");
+                                return invoke(md, m2, a2);
+                            };
+                            return Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(), new Class<?>[]{DatabaseMetaData.class}, h);
+                        }
+                        return invoke(real, method, args);
+                    });
+        }
+
+        private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
+            try {
+                return method.invoke(target, args);
+            } catch (InvocationTargetException e) {
+                throw e.getCause();
+            }
+        }
     }
 
     // ------------------------------------------------------------------ request helpers
@@ -394,6 +463,175 @@ class BusinessEntityLifecycleServiceTest {
         assertEquals(3, count("accounts"));
     }
 
+    // ------------------------------------------------------------------ review 3 regressions
+
+    @Test
+    void routesMustBeUnambiguousAndThePlanFollowsTheResolvedDestination() {
+        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
+        DataSourceEntity other = new DataSourceEntity();
+        other.setId(501L);
+        other.setName("uat-2");
+        other.setKind(targetDs.getKind());
+        other.setJdbcUrl(TARGET_URL);
+        other.setRole("BOTH");
+        other.setEnvironment("UAT");
+        when(dataSources.getTargetCapable(501L)).thenReturn(other);
+
+        // Two routes for one source: the destination would depend on their order.
+        List<BusinessEntityLifecycleService.TargetRoute> twoRoutes = List.of(
+                new BusinessEntityLifecycleService.TargetRoute(100L, 500L, null),
+                new BusinessEntityLifecycleService.TargetRoute(100L, 501L, null));
+        ApiException ambiguous = assertThrows(ApiException.class, () -> service.clone(42L,
+                new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null, twoRoutes, null, null, null)));
+        assertTrue(ambiguous.getMessage().contains("more than one route"), ambiguous.getMessage());
+        ApiException reversed = assertThrows(ApiException.class, () -> service.clone(42L,
+                new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null, List.of(twoRoutes.get(1), twoRoutes.get(0)), null, null, null)));
+        assertTrue(reversed.getMessage().contains("more than one route"), reversed.getMessage());
+
+        // A preview routed to #500 cannot authorise a run routed to #501.
+        var plan = service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null,
+                List.of(new BusinessEntityLifecycleService.TargetRoute(100L, 500L, null)), null, null, null));
+        ApiException moved = assertThrows(ApiException.class, () -> service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(
+                null, 1, 500L, null, List.of(new BusinessEntityLifecycleService.TargetRoute(100L, 501L, null)), false, null, plan.runId())));
+        assertTrue(moved.getMessage().contains("changed since preview"), moved.getMessage());
+
+        // Nor a run after the data source was re-pointed to another connection.
+        var plan2 = service.clone(42L, cloneRequest(1, null, null));
+        targetDs.setJdbcUrl(TARGET_URL + (POSTGRES ? "&ApplicationName=moved" : ";TRACE_LEVEL_FILE=0"));
+        ApiException repointed = assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(1, false, plan2.runId())));
+        assertTrue(repointed.getMessage().contains("changed since preview"), repointed.getMessage());
+        assertEquals(2, count("customers"));
+    }
+
+    @Test
+    void aCascadeOnSwappedCompositeColumnsBlocksTheDelete() {
+        target.execute("CREATE TABLE pp (a INT NOT NULL, b INT NOT NULL, PRIMARY KEY (a, b))");
+        target.execute("CREATE TABLE pc (id INT PRIMARY KEY, x INT, y INT, FOREIGN KEY (x, y) REFERENCES pp (a, b) ON DELETE CASCADE)");
+        target.update("INSERT INTO pp VALUES (1, 2), (2, 1)");
+        target.update("INSERT INTO pc VALUES (1, 1, 2), (2, 2, 1)");
+        BusinessEntityDefinitionEntity pair = new BusinessEntityDefinitionEntity();
+        pair.setId(8L);
+        pair.setName("Pair");
+        pair.setRootTable("pp");
+        pair.setBusinessKeyColumns("a,b");
+        // The entity joins pc.x -> pp.b and pc.y -> pp.a; the database cascades pc.x -> pp.a and pc.y -> pp.b.
+        BusinessEntityMemberEntity root = member(11L, "pp", "pp", "a,b", null, null);
+        BusinessEntityMemberEntity child = member(12L, "pc", "pc", "id", "pp",
+                "{\"parentTable\":\"pp\",\"parentColumns\":\"b,a\",\"childTable\":\"pc\",\"childColumns\":\"x,y\"}");
+        when(entities.getDetail(8L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(pair, List.of(root, child), null, Map.of()));
+
+        var plan = service.deleteFootprint(8L, new BusinessEntityLifecycleService.DeleteRequest(
+                List.of(Map.of("a", 1, "b", 2)), 500L, null, null, null, null));
+
+        assertEquals("BLOCKED", plan.status(), plan.message());
+        assertTrue(plan.blockers().get(0).contains("pc") && plan.blockers().get(0).contains("CASCADE"), plan.blockers().toString());
+        assertEquals(2, count("pc"));
+        assertEquals(Set.of("x->a", "y->b"), BusinessEntityLifecycleService.columnPairs(List.of("x", "y"), List.of("a", "b")));
+        assertNotEquals(BusinessEntityLifecycleService.columnPairs(List.of("x", "y"), List.of("b", "a")),
+                BusinessEntityLifecycleService.columnPairs(List.of("x", "y"), List.of("a", "b")));
+    }
+
+    @Test
+    void aCommitWhoseAcknowledgementIsLostIsUncertainAndBlocksFurtherRuns() {
+        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
+        var plan = service.clone(42L, cloneRequest(1, null, null));
+        connectionFactory.commitThenThrow = true;
+
+        ApiException lost = assertThrows(ApiException.class, () -> service.clone(42L, cloneRequest(1, false, plan.runId())));
+        connectionFactory.commitThenThrow = false;
+
+        assertTrue(lost.getMessage().contains("may or may not hold"), lost.getMessage());
+        assertFalse(lost.getMessage().toLowerCase(Locale.ROOT).contains("nothing was committed"), lost.getMessage());
+        Long runId = meta.queryForObject("SELECT MAX(id) FROM be_entity_task_runs", Long.class);
+        assertEquals("UNCERTAIN", runStatus(runId));
+        assertEquals(3, count("customers"), "the database did commit");
+        assertTrue(meta.queryForObject("SELECT COUNT(*) FROM be_key_mappings WHERE run_id = ?", Integer.class, runId) > 0,
+                "the key report is kept");
+
+        var blockedClone = service.clone(42L, cloneRequest(1, null, null));
+        assertEquals("BLOCKED", blockedClone.status());
+        assertTrue(blockedClone.blockers().get(0).contains("Run #" + runId), blockedClone.blockers().toString());
+        assertEquals("BLOCKED", previewDelete(List.of(Map.of("customer_id", 2))).status());
+
+        AccessPrincipal bob = new AccessPrincipal(2L, "bob", "Bob", Set.of("TESTER"), Set.of("datascope.manage"));
+        assertThrows(ApiException.class, () -> AccessContext.callAs(bob, null, () -> service.reconcile(runId,
+                new BusinessEntityLifecycleService.ReconcileRequest("COMMITTED", "checked"))));
+        assertThrows(ApiException.class, () -> service.reconcile(runId, new BusinessEntityLifecycleService.ReconcileRequest("COMMITTED", " ")));
+
+        service.reconcile(runId, new BusinessEntityLifecycleService.ReconcileRequest("COMMITTED", "customer 3 and its rows are in the target"));
+        assertEquals("RECONCILED", runStatus(runId));
+        assertEquals("COMMITTED", service.keyMappings(runId).get("reconciledOutcome"));
+        assertEquals("PLANNED", service.clone(42L, cloneRequest(1, null, null)).status());
+    }
+
+    @Test
+    void unreadableForeignKeyMetadataBlocksDeleteAndReload() {
+        capsuleVersion(2, "Masked A", List.of(txn(10, "ACC-0001")));
+        connectionFactory.exportedKeysFail = true;
+
+        var delete = previewDelete(List.of(Map.of("customer_id", 1)));
+        var reload = service.reloadVersion(42L, 2, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));
+
+        assertEquals("BLOCKED", delete.status());
+        assertTrue(delete.blockers().stream().anyMatch(b -> b.contains("could not be read")), delete.blockers().toString());
+        assertEquals("BLOCKED", reload.status());
+        assertThrows(ApiException.class, () -> runDelete(List.of(Map.of("customer_id", 1)), delete.runId()));
+        assertEquals(2, count("customers"));
+    }
+
+    @Test
+    void identityColumnsAreBlockedOutsidePostgres() {
+        org.junit.jupiter.api.Assumptions.assumeFalse(POSTGRES, "H2 only");
+        target.execute("CREATE TABLE ledger (entry_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
+                + " customer_id BIGINT REFERENCES customers(customer_id), memo VARCHAR(20))");
+        withLedger(900);
+
+        var clone = service.clone(42L, cloneRequest(1, null, null));
+        var reload = service.reloadVersion(42L, 1, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null, null));
+
+        assertEquals("BLOCKED", clone.status());
+        assertTrue(clone.blockers().stream().anyMatch(b -> b.contains("identity") && b.contains("only supported on PostgreSQL")),
+                clone.blockers().toString());
+        assertEquals("BLOCKED", reload.status());
+    }
+
+    @Test
+    void identityColumnsUseTheirSequenceOnPostgres() {
+        org.junit.jupiter.api.Assumptions.assumeTrue(POSTGRES, "PostgreSQL only");
+        target.execute("CREATE TABLE ledger (entry_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,"
+                + " customer_id BIGINT REFERENCES customers(customer_id), memo VARCHAR(20))");
+        target.update("INSERT INTO ledger (customer_id, memo) VALUES (1, 'app')");
+        withLedger(900);
+
+        // Clone: new ledger keys come from the ledger's own sequence.
+        var clone = cloneNow(2);
+        assertEquals("SUCCEEDED", clone.status(), clone.message());
+        assertEquals(List.of(2L, 3L), target.queryForList("SELECT entry_id FROM ledger WHERE customer_id > 2 ORDER BY 1", Long.class));
+        // The application's next insert gets a value the clone did not use (gaps are normal for sequences).
+        target.update("INSERT INTO ledger (customer_id, memo) VALUES (1, 'app')");
+        assertTrue(target.queryForObject("SELECT MAX(entry_id) FROM ledger WHERE memo = 'app'", Long.class) > 3);
+
+        // Reload: entry 900 is loaded as stored, and the sequence is moved past it first.
+        var reload = reloadNow(1);
+        assertEquals("SUCCEEDED", reload.status(), reload.message());
+        assertEquals(1, target.queryForObject("SELECT COUNT(*) FROM ledger WHERE entry_id = 900", Integer.class));
+        target.update("INSERT INTO ledger (customer_id, memo) VALUES (2, 'app')");
+        assertTrue(target.queryForObject("SELECT MAX(entry_id) FROM ledger WHERE customer_id = 2", Long.class) > 900);
+    }
+
+    private void withLedger(long entryId) {
+        BusinessEntityService.BusinessEntityDetail base = detail();
+        List<BusinessEntityMemberEntity> members = new ArrayList<>(base.members());
+        members.add(member(6L, "ledger", "ledger", "entry_id", "customer",
+                "{\"parentTable\":\"customers\",\"parentColumns\":\"customer_id\",\"childTable\":\"ledger\",\"childColumns\":\"customer_id\"}"));
+        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(base.entity(), members, null, Map.of()));
+        capsuleFragments(1, List.of(
+                fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", "Masked A"))),
+                fragment(2L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1))),
+                fragment(3L, "transactions", List.of(txn(10, "ACC-0001"))),
+                fragment(6L, "ledger", List.of(Map.of("entry_id", entryId, "customer_id", 1, "memo", "stored")))));
+    }
+
     @Test
     void newKeysKeepTheShapeOfTheOldOnes() {
         assertEquals("CUST-00107", BusinessEntityLifecycleService.shape("CUST-00042", 107));
```

## Diff (frontend: `entity-tasks.tsx`, relative to the round-2 version)

```diff
--- a/frontend/src/features/business-entity/components/entity-tasks.tsx
+++ b/frontend/src/features/business-entity/components/entity-tasks.tsx
@@ -1,7 +1,7 @@
 'use client';
 
 import { useMemo, useRef, useState } from 'react';
-import { Alert, Badge, Button, Checkbox, Group, Modal, NumberInput, Select, Stack, Table, Text, Textarea, TextInput } from '@mantine/core';
+import { Alert, Badge, Button, Checkbox, Group, Modal, NumberInput, Radio, Select, Stack, Table, Text, Textarea, TextInput } from '@mantine/core';
 import { notifications } from '@mantine/notifications';
 import { IconAlertTriangle, IconCopy, IconHistory, IconTrash } from '@tabler/icons-react';
 import { useQuery, useQueryClient } from '@tanstack/react-query';
@@ -48,6 +48,9 @@
   message?: string | null;
   requestedBy: string;
   startedAt: string;
+  reconciledOutcome?: string | null;
+  reconciledBy?: string | null;
+  reconcileNote?: string | null;
 };
 
 type KeyMappingReport = {
@@ -82,9 +85,12 @@
 }
 
 const STATUS_COLOR: Record<string, string> = {
-  SUCCEEDED: 'green', COMMITTED: 'yellow', PARTIAL: 'orange', COMMITTING: 'orange', FAILED: 'red', BLOCKED: 'red'
+  SUCCEEDED: 'green', COMMITTED: 'yellow', UNCERTAIN: 'orange', COMMITTING: 'orange', RECONCILED: 'gray', FAILED: 'red', BLOCKED: 'red'
 };
 
+/** Runs whose commit did not confirm: the target may or may not hold their changes. */
+const UNRESOLVED = ['UNCERTAIN', 'COMMITTING'];
+
 /**
  * One dialog for the three entity tasks. Every task is previewed first (a dry run that reads the
  * target and changes nothing); the run button is enabled only for the task and settings that were
@@ -371,6 +377,7 @@
 }) {
   const [task, setTask] = useState<EntityTask | null>(null);
   const [reportRun, setReportRun] = useState<number | null>(null);
+  const [reconcileRun, setReconcileRun] = useState<EntityTaskRun | null>(null);
   const history = useQuery({
     queryKey: keys.businessEntity.entityTasks(entityId),
     queryFn: () => apiFetch<EntityTaskRun[]>(`/api/business-entities/${entityId}/entity-tasks`)
@@ -395,23 +402,31 @@
       {runs.length ? runs.map((run) => (
         <div className="be-line-row" key={run.id}>
           <span className="be-dot" style={{ background: run.status === 'SUCCEEDED' ? '#16a34a' : run.status === 'FAILED' ? '#dc2626'
-            : ['PARTIAL', 'COMMITTING', 'COMMITTED'].includes(run.status) ? '#ea580c' : '#94a3b8' }} aria-hidden />
+            : [...UNRESOLVED, 'COMMITTED'].includes(run.status) ? '#ea580c' : '#94a3b8' }} aria-hidden />
           <div className="be-line-body">
             <Group gap={6} wrap="nowrap">
               <Text size="sm" fw={600}>
                 {run.taskType === 'CLONE' ? `Clone × ${run.copies ?? 1}` : run.taskType === 'RELOAD' ? `Reload v${run.versionNo}` : 'Delete'}
               </Text>
               <Badge size="xs" variant="light" color={STATUS_COLOR[run.status] || 'gray'}
-                title={run.status === 'COMMITTING' ? 'The outcome is uncertain: the task stopped while committing. Check the target.' : undefined}>
+                title={UNRESOLVED.includes(run.status) ? 'The commit did not confirm: the target may or may not hold these changes. Check it, then reconcile.' : undefined}>
                 {run.status}
               </Badge>
+              {run.reconciledOutcome ? (
+                <Badge size="xs" variant="outline" color="gray" title={run.reconcileNote || undefined}>
+                  {run.reconciledOutcome === 'COMMITTED' ? 'checked: committed' : 'checked: not committed'}{run.reconciledBy ? ` · ${run.reconciledBy}` : ''}
+                </Badge>
+              ) : null}
               {run.targetDataSourceId ? <Badge size="xs" variant="outline" color="gray">{names.get(run.targetDataSourceId) || `target #${run.targetDataSourceId}`}</Badge> : null}
             </Group>
             <Text size="xs" c="dimmed" lineClamp={2}>
               #{run.id} · {run.requestedBy} · {formatDate(run.startedAt)}{run.message ? ` · ${run.message}` : ''}
             </Text>
           </div>
-          {run.taskType === 'CLONE' && ['SUCCEEDED', 'COMMITTED', 'PARTIAL', 'COMMITTING'].includes(run.status) ? (
+          {canManage && UNRESOLVED.includes(run.status) ? (
+            <Button size="compact-xs" variant="light" color="orange" onClick={() => setReconcileRun(run)}>Reconcile…</Button>
+          ) : null}
+          {run.taskType === 'CLONE' && ['SUCCEEDED', 'COMMITTED', 'RECONCILED', ...UNRESOLVED].includes(run.status) ? (
             <Button size="compact-xs" variant="subtle" leftSection={<IconHistory size={13} />} onClick={() => setReportRun(run.id)}>
               Key report
             </Button>
@@ -424,6 +439,57 @@
       <Modal opened={reportRun !== null} onClose={() => setReportRun(null)} size="lg" title={<Text fw={800}>Run #{reportRun}</Text>}>
         {reportRun !== null ? <KeyMappingView runId={reportRun} /> : null}
       </Modal>
+      {reconcileRun ? <ReconcileDialog run={reconcileRun} entityId={entityId} onClose={() => setReconcileRun(null)} /> : null}
     </div>
   );
 }
+
+/**
+ * Record what an UNCERTAIN run actually did. Until then, further clone, reload or delete runs on the
+ * entity in that target are blocked, because another run could duplicate or undo its changes.
+ */
+function ReconcileDialog({ run, entityId, onClose }: { run: EntityTaskRun; entityId: number; onClose: () => void }) {
+  const queryClient = useQueryClient();
+  const [outcome, setOutcome] = useState<string>('');
+  const [note, setNote] = useState('');
+  const [busy, setBusy] = useState(false);
+  const [error, setError] = useState<string | null>(null);
+  const submit = async () => {
+    setBusy(true);
+    setError(null);
+    try {
+      await apiPost(`/api/business-entities/entity-tasks/${run.id}/reconcile`, { outcome, note });
+      await queryClient.invalidateQueries({ queryKey: keys.businessEntity.entityTasks(entityId) });
+      notifications.show({ color: 'green', title: `Run #${run.id}`, message: 'Outcome recorded.' });
+      onClose();
+    } catch (failure) {
+      setError(failure instanceof Error ? failure.message : 'Could not record the outcome.');
+    } finally {
+      setBusy(false);
+    }
+  };
+  return (
+    <Modal opened onClose={onClose} size="lg" title={<Text fw={800}>Reconcile run #{run.id}</Text>}>
+      <Stack gap="md">
+        <Text size="sm">{run.message}</Text>
+        <Text size="sm" c="dimmed">
+          Check the target first (for a clone, look for the new keys in the key report). Other runs on this entity in that
+          target stay blocked until the outcome is recorded.
+        </Text>
+        <Radio.Group label="What does the target hold?" value={outcome} onChange={setOutcome}>
+          <Stack gap={6} mt={6}>
+            <Radio value="COMMITTED" label="The run's changes are in the target" />
+            <Radio value="NOT_COMMITTED" label="The target does not have the run's changes" />
+          </Stack>
+        </Radio.Group>
+        <Textarea label="How was it checked?" autosize minRows={2} value={note} onChange={(event) => setNote(event.currentTarget.value)}
+          placeholder="e.g. customers 1210-1212 and their accounts are present" />
+        {error ? <Alert color="red" icon={<IconAlertTriangle size={16} />}>{error}</Alert> : null}
+        <Group justify="flex-end">
+          <Button variant="default" onClick={onClose}>Cancel</Button>
+          <Button color="orange" loading={busy} disabled={!outcome || !note.trim()} onClick={() => void submit()}>Record outcome</Button>
+        </Group>
+      </Stack>
+    </Modal>
+  );
+}
```
