# Entity lifecycle tasks: six review findings fixed

Date: 2026-09-29

Scope: the six findings from the re-review of the previous lifecycle fixes. No unrelated work was
reverted, no application services were restarted, and no Git commit or push was performed.

## Changes and regression evidence

1. **Exact metadata table resolution.** JDBC search patterns escape underscores and percent characters;
   returned catalog/schema/table names must match exactly. PostgreSQL resolves the quoted identifier
   through `to_regclass`, including the actual search path. The `account0notes` / `account_notes`
   regression confirms that an outside cascade blocks preview and execution and leaves rows intact.

2. **Cross-schema cascade coverage.** An unqualified member resolves to its actual physical schema;
   NULL no longer means every schema. An entity containing `public.notes` does not authorize the
   cascade into `arch.notes`. Removing the outside table restores normal delete behavior.

3. **No reconciliation of a potentially live commit.** COMMITTING is rejected regardless of run age,
   including through the API. Only UNCERTAIN is eligible for the conditional reconciliation update.
   The UI no longer offers Reconcile for COMMITTING. A latch-based regression pauses a real commit,
   ages the run by one hour, rejects both reconciliation outcomes, then allows the worker to finish.

4. **Connection aliases cannot bypass an uncertain run.** Migration V121 persists physical destination
   fingerprints. Blockers compare resolved target namespaces, not saved data-source IDs. A second
   saved connection is rejected for both a new preview and an older valid preview. Missing legacy
   fingerprints fail closed. PostgreSQL conservatively overlaps identical database/schema/table names
   across clusters rather than trusting hostnames or IP addresses; unsupported identity resolution
   blocks all targets of the entity until the uncertain run is reconciled.

5. **Unsafe PostgreSQL sequence settings are blocked.** Explicit identity loads require an owned,
   ascending, noncycling sequence with CACHE 1. Validation occurs during planning/execution and again
   before sequence allocation or advancement. Real PostgreSQL regressions retain an application
   session's cached values and confirm that reload/clone are blocked; a CACHE change after preview is
   also rejected before data writes. A JDBC-boundary test covers descending, cycling, missing and safe
   settings. No sequence configuration is silently changed.

6. **Use the sequence owner's connection.** Key-group sequence selection now carries the owning node
   together with the sequence name. Allocation uses that node's connection, not the first group
   member's connection. A two-connection JDBC-boundary regression verifies that `nextval` is never
   sent to the unrelated first connection. Preview identifies the owning target.

## Verification performed

| Check | Result |
| --- | --- |
| Lifecycle suite on H2 | 27 passed; 3 PostgreSQL-only tests skipped |
| Lifecycle suite on isolated PostgreSQL 17.10 | 29 passed; 1 H2-only test skipped |
| Capsule, reservation, sync and execution-log suites | 30 passed |
| Frontend `tsc --noEmit --incremental false` | Passed |

The PostgreSQL cluster was created solely for this test on loopback port 55439. Both its target and
metadata databases were disposable. No application database was used. Tests exercise the service and
database boundary; this was not a new browser end-to-end test. JDK 21 was used.

## Deployment and remaining limits

- Rebuild/restart the backend when ready; Flyway applies `V121__entity_task_physical_targets.sql`.
  V118, V119 and V120 were not edited. Re-preview outstanding tasks after deployment.
- A stuck COMMITTING run requires operator investigation and confirmed worker termination before
  recovery. There is deliberately no age-based UI override or automatic recovery procedure.
- CACHE 1 does not invalidate values cached before a settings change. Drain/reconnect affected
  application sessions under operator control before reload; already-reserved application IDs still
  require coordination. Sequence gaps on rollback are normal.
- This change does not add distributed transactions, trigger-side-effect discovery, or concurrent-task
  serialization. Other database engines and Java 25 were not certified by this verification.
- Updated source is in the working directory; running application processes were not redeployed.
