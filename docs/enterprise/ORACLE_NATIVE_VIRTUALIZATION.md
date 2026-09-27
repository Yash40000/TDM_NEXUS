# Native Oracle virtualization — implementation boundary

## Status

The original **read-only onboarding and RMAN-plan milestone** now has a separate experimental,
disabled-by-default native restore executor. See [worker setup and boundaries](../../deploy/oracle-native/README.md).
It implements one-shot backup-based RMAN DUPLICATE NOOPEN and closed ZFS snapshot capture on an
administrator-configured isolated worker, with durable runs, single-use previews and no automatic
replay. A separately gated lifecycle adapter now implements restricted opening, closed bookmarks,
thin-clone branches, source-identity incremental recovery, and fresh-branch refresh/rewind. See the
worker guide's operation table and real-host acceptance matrix for exact constraints.
Neither adapter has been qualified against live Oracle/Linux/ZFS infrastructure. Neither publishes
an application-ready VDB. Initial source-identity image bootstrap is DBA-managed; continuous ingestion,
application sanitization/cutover, PDB opening and retained-storage garbage collection are unfinished.
The free-form planning endpoints below remain non-executable and cannot enable that worker.

Execution runtime (summary; details in the worker guide):

- Worker calls run on a dedicated pool, `scenara.oracle-native.max-concurrent-operations` (default 2)
  with `scenara.oracle-native.max-queued-operations` (default 8) waiting. They never use the
  provisioning pool. A full queue refuses the dispatch before anything is sent and frees the slot.
- Runs left DISPATCHED/RUNNING after a backend restart are reconciled automatically from the worker
  journal (`scenara.oracle-native.reconcile-interval-ms`, default 2 minutes). This only reads status;
  it never re-dispatches. An unreachable worker makes the run RECOVERY_REQUIRED.
- A finished restore run's dataset slot can be **released** after a DBA has shut the auxiliary down and
  emptied the staging directory. The worker verifies both; Scenara deletes nothing.
- The worker keeps every command's output in one per-run log (appended, not overwritten).

Implemented:

- Virtualization → **Oracle native**: searchable Oracle source selection, explicit metadata inspection,
  actionable blockers, whole-database acknowledgement and an isolated staging plan.
- `POST /api/virtualization/oracle-native/sources/{id}/inspect`: fixed SELECTs, bounded rows and statement
  timeouts; requires virtualization management and source visibility/capability.
- `POST /api/virtualization/oracle-native/plans`: re-inspects the source, validates inputs and returns
  a downloadable plan plus DBA-review PFILE and RMAN DUPLICATE text. It does not execute either file.
- Native/unknown provider names sent to the existing capture API are refused before background
  submission. They cannot accidentally become POOL snapshots.
- Existing Oracle ZFS capture is labelled **logical JDBC manifest + Oracle runtime**, not native RMAN.

Initial plan shape: Oracle **19c, Linux x86-64, single-instance primary, ARCHIVELOG, filesystem**.
Non-CDB and whole-CDB plans are distinguished. A CDB must be inspected through its root; all PDBs
are in scope. Oracle 11g/21c/23ai, PDB-only capture, RAC, ASM, TDE and standby sources are blocked
in this first plan rather than silently treated as supported.

`sourceEligible` means only that the inspected source shape passed these checks. It is **not** proof
of usable backups, full PDB/file coverage, sufficient privileges for RMAN or a recoverable database.
`executionEnabled` is always false on these planning/inspection responses. The plan is not a
VirtualSnapshot or a replayable approval. The separate execution API requires a server-allowlisted
worker and a fresh worker-bound preview; it never accepts the downloaded plan as executable input.

## Local infrastructure found

Read-only inspection on 2026-09-29 found Oracle XE 11.2 installed/running on Windows and an Ubuntu
24.04 WSL2 distribution that was stopped. No suitable running Linux/ZFS host was identified. No
Linux distribution, Oracle service, database mode, backup configuration or storage pool was changed.
This installation cannot qualify the proposed Oracle 19c native path.

## How to use the implemented milestone

1. Open `/virtualization`, then **Oracle native**.
2. Choose a registered Oracle source and click **Inspect source readiness**. Nothing is queried until
   this explicit action. Missing metadata access is a blocker, not a successful empty inventory.
3. If eligible, enter a dedicated staging host, new database name, Linux paths, child ZFS dataset
   and a DBA-verified recovery stop SCN. These proposed paths/host are not contacted or verified.
4. Confirm whole-database scope and prepare the plan. Download the JSON evidence and review files.
5. Stop at DBA review. A generated plan is not authorization or assurance that running it is safe.

The SCN is a decimal string throughout browser, API and scripts (no JavaScript-number rounding).
Oracle `UNTIL SCN` is an **exclusive** stop boundary. It must be after the inspected RESETLOGS
incarnation and no later than the observed current SCN. Neither check establishes backup/log coverage.

All planned output paths must be distinct from source file paths, backup mounts and Oracle binaries.
Realpath, mount, symlink and physical host identities cannot be checked by a string validator; the
future executor must prove them independently. The current plan cannot bypass that missing gate.

Metadata reads need access to `V_$DATABASE`, `V_$PARAMETER`, `V_$ENCRYPTED_TABLESPACES`,
`V_$DATAFILE`, `V_$TEMPFILE`, `V_$CONTROLFILE`, `V_$LOGFILE` and normal session metadata. A DBA
should grant the minimum required read privileges, with appropriate CDB visibility. Do not grant
SYSDBA or a broad catalog role just to make this screen green. The source connection's credentials,
JDBC URL and private physical file inventory are not exported in the response or generated scripts.

## Native adapter architecture and remaining milestones

V126 and the isolated worker implement durable restore and experimental lifecycle paths, not the
complete production architecture below. Live recovery qualification, continuous ingestion and
application release remain required. Refresh/rewind retain previous branches without automatic
connection switching; bookmarks currently require downtime. The existing logical providers are unchanged.

1. **Durable operation state and leases:** persist immutable approved configuration, source DBID,
   RESETLOGS incarnation, target identity and per-stage evidence. Fence concurrent operations on the
   same dataset/instance and reconcile interrupted commands before any retry.
2. **Qualified Linux worker:** allowlisted binaries, restricted OS identity, pinned host identity,
   authenticated transport and protected local credential/wallet references. Verify ZFS dataset/mount,
   Oracle patch compatibility, free space, no source mounts and isolated networks. Never put passwords
   in command arguments or return raw shell/RMAN stderr as API errors.
3. **Native backup staging:** ingest DBA-provided backup sets/controlfile/redo first, verify file and
   incarnation coverage and perform backup-based recovery into an isolated auxiliary. No automatic
   `NOFILENAMECHECK`, source shutdown, source ARCHIVELOG change, source deletion or source credentials
   copied into scripts. `NOOPEN` is a review boundary, not a completed VDB.
4. **Incremental ingestion:** qualify RMAN image-copy incremental merge and archived-redo retention.
   A duplicate receives a new DBID; do not assume original-source incremental backups can roll that
   duplicate forward. Keep source-identity image-copy storage distinct from independently opened VDBs.
5. **Native ZFS capture/clone:** prove Oracle-consistent snapshot boundaries; remap every cloned
   control/data/redo/temp file, handle database identity and service isolation, and validate recovery.
   A simple `zfs clone` must never start an instance with references to its parent's writable files.
6. **Lifecycle:** provision, bookmark, refresh and rewind with staged replacement, protected parent
   snapshots/logs, explicit partial/recovery-required outcomes and durable restart reconciliation.
7. **Application safety:** physical clones include users, credentials, database links, scheduler jobs,
   external directory references and potentially all PDBs. Quarantine the runtime and apply approved
   sanitization/masking before releasing it to testers. Storage consistency is not application safety.

The first acceptance environment must have licensed/provided matching Oracle binaries, a dedicated
Linux/ZFS dataset and fictional data. Verify counts, all PDBs, objects, sequences, RI and checksums;
two independent writable clones; parent isolation; SCN boundaries; missing/corrupt redo; full disk;
worker/coordinator crashes; retention dependencies; and refresh/rewind. Record measured storage,
source overhead and recovery time. No performance or Oracle production-compatibility claim is made here.

## Tests and operation

- `OracleNativeServiceTest`: permissions, unsupported topologies, explicit scope, fresh source
  inspection, path/identity safeguards, SCN precision and provider fallback refusal.
- `OracleNativeExecutionServiceTest` (H2, or PostgreSQL with `SCENARA_NATIVE_TEST_JDBC_URL`): single-use
  previews, dataset slots, lifecycle transitions, evidence checks, the dedicated pool (full queue frees the
  slot), the restart sweep (reads status only, never re-dispatches) and release.
- `OracleNativeWorkerClientTest`: disabled defaults, independent lifecycle flag, pinned SSH command.
- `deploy/oracle-native/test_worker.py`, `test_lifecycle.py`: simulated-command contract tests for the
  worker, including release and the appended command log.
- `MigrationChecksumTest`: pins Flyway checksums of existing migrations (V1–V126), so an in-place edit
  of an applied migration fails the build instead of a user's startup.
- `OracleNativeInspectorTest`: only bounded SELECTs, unsupported-version handling, secret-safe errors.
- `frontend/e2e/entity-architecture/oracle-native.spec.ts`: mocked browser checks for selection,
  consent, download, stale-response protection and permission/error states.
- `scripts/test/oracle-native-live.mjs`: opt-in authenticated read-only inspection of an already
  registered **local** Oracle connection. Credentials come from shell environment, never reports.

Execution needs migration **V126** (`oracle_native_runs`, `oracle_native_events`). The planning and
inspection screens need no migration. Backend restart is required for new endpoints. Existing logical
snapshots/VDBs are unchanged. V126 is now pinned: any further schema change goes into a new migration.

### Verification on 2026-09-29

- 66 focused backend tests passed (46 new Oracle tests plus 20 existing virtualization security/audit tests).
- Five mocked browser tests passed; frontend TypeScript check passed.
- Packaged and deployed the backend on port 8088; management readiness on 8090 returned UP.
  Frontend remained running on 3000. No metadata migrations were needed.
- Live authenticated inspection of existing local Oracle source ID 11 reported major version 11,
  `SOURCE_BLOCKED` and `executionEnabled=false`. No remote source was inspected by that smoke test.
- No Oracle RMAN execution, ZFS command, native backup/restore or thin-clone test was performed.
  This verification proves onboarding guards, not physical recovery correctness.

## Primary references

- [Oracle 19c database duplication](https://docs.oracle.com/en/database/oracle/oracle-database/19/bradv/rman-duplicating-databases.html)
- [RMAN DUPLICATE reference](https://docs.oracle.com/en/database/oracle/oracle-database/19/rcmrf/DUPLICATE.html)
- [Oracle backup and incremental image copies](https://docs.oracle.com/en/database/oracle/oracle-database/19/bradv/backing-up-database.html)
- [OpenZFS snapshots and clones](https://openzfs.github.io/openzfs-docs/Basic%20Concepts/Datasets/Snapshots%20and%20Clones.html)

These establish building blocks, not certification of Scenara's implementation.

### Verification on 2026-10-01

- Backend compiles. Java on H2: 86 tests pass — planning 43, inspector 3, execution 33, worker client 3,
  virtualization audit coverage 2, migration checksums 2. The execution suite also passes on PostgreSQL 16
  (33 tests).
- Python worker/lifecycle contract tests: 41 pass.
- Not done: no Oracle 19c, Linux/ZFS host or real RMAN run. The only local Oracle is XE 11.2, which the
  source check blocks. These tests prove the control logic and guards, not physical recovery.
