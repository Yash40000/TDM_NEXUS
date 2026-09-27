# Experimental native Oracle restore worker

This worker runs real Oracle RMAN and OpenZFS commands **only on an explicitly configured isolated
Linux host**. It restores DBA-provided backups into a new auxiliary using `DUPLICATE ... NOOPEN`,
checks its mounted database/file inventory, shuts down that auxiliary, and takes a ZFS snapshot.
That initial restore operation does not open the database. The separate experimental lifecycle
adapter below can open restricted lab databases, take closed bookmarks, create thin-clone branches,
and recover source-identity image branches with DBA-provided incrementals/redo. Neither path publishes
an application-ready VDB, captures source backups, changes source settings, runs `zfs destroy`/`rollback`,
or falls back to logical JDBC copying.

**Not lab qualified:** portable command-contract tests are not evidence of a real Oracle recovery.
The source remains restricted to the existing Oracle 19c, Linux x86-64, single-instance,
filesystem, non-TDE, ARCHIVELOG primary scope. Whole CDBs include all PDBs. Other releases,
RAC, ASM, encrypted backups/tablespaces, standby and PDB-only recovery need separate adapters/tests.

## Prerequisites (DBA-managed; no automated infrastructure changes)

1. A dedicated Linux host with appropriate Oracle 19c binaries/licensing and matching source patch
   level, Python 3.9+, OpenZFS `/usr/sbin/zfs`, and `/usr/bin/findmnt`. Size memory/storage for the
   database. The 768 MB example is a starting configuration, not a production sizing recommendation.
2. A dedicated non-root OS account with local Oracle auxiliary SYSDBA capability. Restrict SSH to
   this worker via a forced command and disable port forwarding, agent forwarding and interactive
   shells. The account must never have source credentials. Network-quarantine the host.
3. An **existing, empty, dedicated child ZFS filesystem** mounted at the configured staging root.
   Account-owned with mode 0700; no child datasets or alternate mounts. Delegate only required dataset read/snapshot rights to
   the OS account; do not grant pool destruction or general root/sudo privileges.
4. A separate **read-only mounted** directory of native backup pieces containing the required
   controlfile/datafile/archived-redo backups. Do not use a live FRA. No source datafile mounts.
   Include only the exact manifest-listed pieces and `scenara-backup-manifest.json`.
5. A unique auxiliary name/SID with no running instance. The worker refuses an already running
   auxiliary instead of stopping it. Use a fresh dataset/SID/profile for each acceptance run.

Install `worker.py` root-owned, non-writable by the service account, at
`/opt/scenara/oracle-native/worker.py`. Install the root-owned registry at
`/etc/scenara/oracle-native.json` from `worker-config.example.json`, with group read access if needed
but no group/other writes. Parent directories and the worker program must also be protected from
the service account. Create a separate private, account-owned state directory with mode 0700.
The worker runs with umask 077 and rejects root execution. Its machine ID/UID/profile must match.

Pin the SSH host key using a fingerprint verified out-of-band. Do not automatically trust
`ssh-keyscan` output, use `StrictHostKeyChecking=no`, or enable password prompts.
The backend's SSH command is fixed; all operation parameters go through bounded JSON stdin.

## Prepare the backup manifest

Copy `backup-manifest.example.json` to `scenara-backup-manifest.json` **before** making the backup
directory read-only. The example intentionally contains unusable placeholders.

- Record the original DBID, database name and RESETLOGS SCN from the exact backed-up incarnation.
- Record a DBA-verified exclusive-UNTIL-SCN range covered by these backups and archived redo.
  Merely putting a number in this manifest does not prove recoverability; RMAN must actually succeed.
- List every datafile as `CON_ID:FILE#` from the source controlfile/dictionary for the backed-up scope,
  including seed/user PDBs. The recovered inventory must match exactly; excluded PDBs are not allowed.
- List every backup piece's basename, byte size and SHA-256. No duplicates, links or subdirectories.
  The worker hashes every piece before creating an auxiliary. This can take significant time for
  large backups. Large-database performance has not been qualified.
- Keep the source and target patch configuration in sync. The worker checks its SQL*Plus banner
  against `oracleVersion`; a DBA still must qualify Oracle binary/backup patch compatibility.

## Backend configuration

Migration V126 creates the native run journal and event table in Scenara's metadata database.
Place `backend-workers.example.json` outside the repository with protected filesystem permissions.
Set the actual source ID, hostname, staging paths, SSH key path and pinned known-hosts file.
The six physical settings must match the worker profile exactly.

Configure Spring properties (defaults keep execution disabled):

```properties
scenara.oracle-native.enabled=true
scenara.oracle-native.workers-file=C:/scenara-secrets/oracle-workers.json
scenara.oracle-native.ssh-binary=C:/Windows/System32/OpenSSH/ssh.exe
```

Optional runtime properties:

```properties
# Parallel native operations and waiting dispatches (own pool, not the provisioning pool)
scenara.oracle-native.max-concurrent-operations=2
scenara.oracle-native.max-queued-operations=8
# How often runs left DISPATCHED/RUNNING (for example after a restart) are reconciled from the worker
scenara.oracle-native.reconcile-interval-ms=120000
```

For a Linux backend, use appropriate absolute paths and `/usr/bin/ssh`. No credentials belong in
the JSON profile, UI, exported review plan, Git or command arguments. Register the Oracle source
in Scenara with the read-only metadata privileges documented in the main native integration guide.
Enable the worker registry/profile only after DBA/security review. The feature is admin-only;
preview, execution, history and reconciliation also re-check source visibility.

## UI and API

Virtualization -> Oracle native -> **Isolated native execution**:

1. Select an administrator-configured worker, enter the recovery SCN as a decimal string, and
   acknowledge the whole-database scope.
2. Create an execution preview. Scenara re-inspects the source, then checks the worker, mount,
   dataset GUID, capacity, idle SID and backup inventory. The preview expires after 30 minutes.
3. Review and explicitly approve the isolated restore. The exact preview may be consumed once.
4. Use **Check worker status - no replay** to read saved worker evidence. Browser refresh or
   backend restart does not resubmit RMAN. The worker's local journal records the current stage.

API prefix: `/api/virtualization/oracle-native/execution`:
`GET /configuration`, `POST /previews`, `GET /runs`, `GET /runs/{id}`,
`POST /runs/{id}/execute`, `POST /runs/{id}/reconcile`, `POST /runs/{id}/release`.
The free-form DBA-review `/plans` endpoint remains non-executable. It is not an approval token.

`SNAPSHOT_CAPTURED` means an unopened recovered auxiliary was closed and a named ZFS snapshot
was confirmed by GUID. It is **not** `READY`, application certified, or a provisionable VirtualSnapshot.
Scenara deliberately does not insert it into the logical snapshot/VDB tables.

## Failure/recovery boundary

The metadata database atomically consumes the preview and reserves the dataset slot before dispatch.
The worker additionally uses a POSIX filesystem lock and a permanent per-dataset claim. A repeated
request returns its existing journal rather than repeating commands. Claims persist even on success.
Lost transport, command timeout, worker crash, failed verification, or uncertain snapshot creation
requires reconciliation. A worker that died while RUNNING becomes RECOVERY_REQUIRED when status is
read and no lock is held. Scenara never destroys an auxiliary or deletes files as error cleanup.

Keep state storage durable. Do not delete a claim, clear a metadata resource key, or retry an RMAN
operation until a DBA has inspected the auxiliary processes, files, snapshots and backup state.
There is no "force retry" or cleanup API: Scenara never deletes files, snapshots or datasets.

**Releasing a dataset slot** (restore runs only, `SNAPSHOT_CAPTURED` or `RECOVERY_REQUIRED`):

1. A DBA shuts down the auxiliary, keeps or destroys the snapshot as needed, and empties the staging
   directory. If the dataset was recreated, update `datasetGuid` in the worker profile.
2. `POST /runs/{id}/release` with `{"operatorCleanupConfirmed": true}`.
3. The worker refuses unless its dataset lock is free (no running operation), the auxiliary SID is idle,
   the run is finished and owns the claim, and the staging directory is empty. It then renames the claim to
   `<slot>.claim.released-<runId>` (kept as evidence) and records `releasedAt` in the journal.
4. Scenara marks the run `RELEASED` and frees the metadata slot. A new restore can then use the dataset.

A run that never reached the worker holds no claim and is released without touching the worker's state.
Runs with a lifecycle child (OPEN, BOOKMARK, branches) and lifecycle runs themselves cannot be released here.

**Backend restart:** worker calls run on their own pool. A sweep (default every 2 minutes) reads the
worker journal of runs left DISPATCHED/RUNNING without a live call in this backend, and records what the
worker reports. It never re-dispatches. An unreachable worker makes the run RECOVERY_REQUIRED; a later
successful status read still records the real outcome. A full queue refuses the dispatch before anything
is sent and frees the slot.

Transport timeouts terminate only Scenara's SSH client. They cannot prove that remote Oracle work
has stopped. The lock/journal/claim prevent a new blind restore while this is unresolved.
Protect the private worker command log: Oracle diagnostic output can contain internal paths and
identifiers. It is never sent to the frontend. The log is appended per command with a timestamp, program name and
exit code, so every stage's output is kept (64 MB per run, 8 MB per command). Export approved, redacted
evidence before performing any manual recovery investigation.

## Acceptance still required on real infrastructure

- Non-CDB and multi-PDB fixtures: exact file coverage, incarnation, recovery boundary, mounted
  identity, retained source RESETLOGS incarnation before opening, and all output paths within the designated dataset.
- Corrupt/missing pieces and redo, insufficient space, wrong mount/GUID, stale manifest,
  insufficient Oracle/ZFS rights and active auxiliary refusal.
- Double clicks, concurrent coordinators, SSH failure at each stage, backend/worker crashes,
  command timeout and lost response after snapshot creation. No automatic second restore.
- Verify source is untouched, snapshot is closed, quarantine remains in force, and no usable VDB
  is advertised. The separate lifecycle adapter's opening, clone remapping, incremental recovery,
  refresh and rewind must each pass the real-host acceptance matrix below. Application sanitization
  and connection cutover remain unimplemented.

Portable tests: `python -B -m unittest discover -s deploy/oracle-native -p test_worker.py -v`.
Backend tests: `OracleNativeExecutionServiceTest`, `OracleNativeWorkerClientTest` plus the existing
native planning/inspection suites. To run the execution-service suite against PostgreSQL, provide
`SCENARA_NATIVE_TEST_JDBC_URL`, `SCENARA_NATIVE_TEST_DB_USER`, `SCENARA_NATIVE_TEST_DB_PASS` to Maven.
It creates and removes only uniquely named `scenara_native_test_<uuid>` schemas. Use a disposable
metadata test database and an account permitted to create schemas; never point this at an Oracle source.
H2 and simulated command tests do not qualify Linux flock semantics, Oracle or ZFS recovery.

## Experimental lifecycle adapter (not lab qualified)

Install **both** `worker.py` and `lifecycle.py` root-owned in `/opt/scenara/oracle-native`.
The isolated Python entry point loads only that protected sibling module. Also configure:

```properties
scenara.oracle-native.lifecycle-enabled=true
```

It defaults to false independently of the restore flag. Each applicable worker profile must set
`lifecycleEnabled: true` and `networkQuarantineAcknowledged: true` **only after** the lab operator
has enforced network isolation. An acknowledgement is an operator attestation, not an automated
firewall test. No source mounts, listener registration to production, application credentials,
public exposure, or source network routes are acceptable. Restrict other administrators from
concurrently changing managed SIDs/datasets. Local worker credentials are auxiliary-only.

### Operations and actual boundaries

| Action | Inputs | Implemented behavior | Still not provided |
| --- | --- | --- | --- |
| OPEN | Successful closed NOOPEN capture | Mount, validate identity/files, restricted OPEN RESETLOGS; jobs disabled, local listener directed to unused loopback port 1 | Application access, sanitization, automatic PDB opening |
| BOOKMARK | Current restricted-open run | Verify identity, clean shutdown, mount/header check, close, ZFS snapshot/hold, readonly + unmount | Online/zero-downtime bookmarks; automatic restart |
| PROVISION | Sealed bookmark or recovery image + unused registered profile | ZFS clone, remap control/data/temp/redo, validate headers, NID/new identity, restricted opening | Application-ready VDB publication |
| REFRESH / REWIND | Chosen image/bookmark, previous open branch, unused profile | Same guarded branch construction, with explicit retained predecessor in run history | Automatic connection switch, in-place rollback, deletion of old branches |
| CAPTURE_IMAGE | DBA-prepared **mounted** recovery image on an isolated worker | Validate source DBID/incarnation/files and exact checkpoint, close and seal image | Automatic bootstrap of source-identity image copies or production backup collection |
| INCREMENTAL_REFRESH | Sealed source-identity image, read-only incremental/redo pieces, newer exclusive SCN, unused profile | Clone image, remap local files, checksum/catalog supplied pieces, RECOVER DATABASE to SCN, verify boundary/identity, close/seal | Continuous ingestion, handling changed datafile topology, applying source incrementals to a changed-DBID VDB |

The UI is **Virtualization -> Oracle native -> Native database lifecycle - isolated lab**.
Search pickers select actions, configured workers and owned saved runs; no shell/SQL is entered.
`POST /api/virtualization/oracle-native/execution/lifecycle-previews` accepts:

```json
{
  "workerId": "oracle19-branch1",
  "operation": "PROVISION",
  "parentRunId": "<owned-bookmark-or-image-run-uuid>",
  "previousRunId": null,
  "untilScn": "<decimal-string>",
  "isolatedLifecycleAcknowledged": true
}
```

Use the existing `/runs/{id}/execute` endpoint with explicit confirmation, then reconcile the saved
run. `previousRunId` is required for REFRESH/REWIND; `parentRunId` is absent only for CAPTURE_IMAGE.
OPEN/BOOKMARK must use the parent's profile. Branch operations must use a new SID/dataset/root.
The parent and branch must use the same source, worker host/account and Oracle home/patch/scope.
No request can supply an arbitrary command, credential, path or unregistered profile.

The new actions reuse V126's immutable request/evidence journal; no migration beyond V126 is required.
`OPEN_RESTRICTED` does **not** mean application-ready. CDB root alone is opened; PDBs remain closed.
`IMAGE_CAPTURED` and `BOOKMARK_CAPTURED` are immutable, held, unmounted images. `SUPERSEDED` denotes
a live state consumed by a later OPEN/BOOKMARK operation; it must not still appear as running/open.

### Storage layout and seed preparation

- A capture/bookmark profile owns an existing dataset. A **branch** profile owns a not-yet-created
  dataset name and an existing empty private directory directly beneath its configured parent ZFS
  dataset's mountpoint. `findmnt` must confirm that parent; over-mounting another dataset is refused.
- The account needs narrowly delegated clone/hold/snapshot/mount/unmount/property permissions on
  these dedicated datasets/parent. Never give pool destruction or unrestricted sudo rights.
- Every profile has a distinct SID, dataset and root; aliases cannot bypass resource fencing.
- Sealed origins stay unmounted. Parent file paths must not be visible. This matters because Oracle
  can delete an original OMF file during a RENAME operation. The worker refuses that situation.
- Only one controlfile at `<root>/control/control01.ctl` is supported by this adapter. All data,
  redo and temp files must be within that dataset. Reflink/ZFS space saving is not a license to retain
  any path pointing at a parent's writable files. Ambiguous per-PDB tempfile numbering is refused.
- Oracle `nid`, `rman` and `sqlplus` must be present at the pinned Oracle home. NID is reached only
  after a cleanly opened/closed database; a recovery-image branch first completes OPEN RESETLOGS
  locally, then cleanly closes/mounts before NID. Whole-CDB NID specifies `PDB=ALL`.
- CAPTURE_IMAGE is an **advanced DBA onboarding boundary**, not a production connection: restore a
  source-identity database/controlfile into the dedicated worker layout, remap every file inside it,
  recover it, and leave it MOUNTED with clean headers. Use the registered auxiliary SID, but retain
  the source `DB_NAME`, DBID and RESETLOGS incarnation. The source-identity profile additionally needs
  `allowSourceIdentityRecovery: true`. Never enable this on a source database host/profile.
- CAPTURE_IMAGE's requested exclusive SCN must be the prepared image checkpoint + 1. Incremental
  recovery must advance that boundary, preserve the source DBID/incarnation and cover the same exact
  file inventory. New/dropped datafiles and unrecoverable gaps block instead of silently losing scope.
- A DUPLICATE-generated DBID is **not** a source-identity seed. Do not relabel its journal or alter
  DBIDs in configuration to make it pass. Initial image-copy bootstrap remains DBA-managed.

### Fencing and retained data

Lifecycle operations acquire ordered local locks for target/parent datasets and SIDs. Durable
fences are created before any writes. An uncertain operation retains **all** fences and local
evidence; checking status never replays commands or clears fences. A repeated request must match
its exact digest. Concurrent coordinators cannot bypass single-use metadata previews or worker locks.
Only successful operations remove their own tiny fence records. Oracle files, previous branches,
snapshots and parent holds are never removed by cleanup. Consequently storage is retained and must
be capacity-managed by the DBA; garbage collection and automatic hold release are not implemented.

### Real-host acceptance required before wider enablement

Use fictional non-CDB and CDB fixtures on Oracle 19c/Linux/ZFS with a matching patch level. Record
the host/machine ID, Oracle/OpenZFS versions, actual command evidence, dataset GUID/origin, database
IDs/incarnations and fixture query hashes. Do not mark a test passed from simulated command output.

1. Restore NOOPEN -> restricted OPEN -> closed BOOKMARK. Verify each state in Oracle and ZFS,
   jobs/listeners/quarantine, exact row values, clean headers, source untouched and PDBs closed.
2. Provision **two** independent branches from one sealed bookmark. Confirm different DBIDs,
   paths/SIDs and CDB/PDB DBIDs, ZFS `origin`, shared-block usage; mutate one fixture and prove the
   other branch and origin are unchanged. Retain actual allocated/logical byte measurements.
3. Prepare a separate source-identity seed, capture it, supply known level-1/redo changes, and
   incrementally recover to a chosen SCN. Verify expected changed rows and excluded later changes.
   Provision the resulting image and verify its independently changed identity and data.
4. Refresh from the newer image and rewind from the older bookmark into new profiles. Compare
   fixture hashes at both points; verify the predecessor is still present and no client was switched.
5. Exercise missing/corrupt pieces, redo gaps, wrong DBID/incarnation, changed patch/file topology,
   mounted origins, OMF parent paths, symlinks, low space, active SID and insufficient privileges.
6. Interrupt transport/worker/backend around clone, remap, recovery, NID, OPEN, snapshot and final
   journal writes. Prove replay is refused, fences remain and a DBA can reconcile from local evidence.

Portable command tests: `python -B -m unittest discover -s deploy/oracle-native -p 'test_*.py' -v`.
They simulate Oracle/ZFS/flock and cannot pass this acceptance matrix on a Windows XE installation.

### Lifecycle verification on the development machine - 2026-09-30

- 94 focused Java tests passed (25 execution coordinator, 43 planner, 3 inspector, 3 SSH/flag,
  18 virtualization security and 2 audit coverage). Backend packaging also passed.
  H2 reports are under `target-data-spec/oracle-lifecycle/h2-reports`.
- All 25 coordinator tests also passed on the local PostgreSQL metadata engine using unique
  disposable test schemas. Reports: `target-data-spec/oracle-lifecycle/postgres-reports`.
- 38 portable Python tests passed, including lifecycle transitions, source-identity incremental
  restrictions, remapping, NID/open ordering, parent file visibility, mount checks and persistent
  fences after uncertainty. Oracle/ZFS/flock are simulated in these tests.
- 13 mocked browser tests passed for native planning, restore and lifecycle controls; the four
  lifecycle tests were rerun after the final UI changes. TypeScript checking passed.
- No real Oracle 19c/Linux/ZFS recovery, NID, opening, clone, refresh or rewind has run here.
  Windows Oracle XE 11.2 and a stopped Ubuntu WSL distribution do not qualify this adapter.
  Local native restore and lifecycle flags remain false. No source database or ZFS pool was changed.
- The updated backend is running on 8088 (readiness `UP` on 8090); frontend `/virtualization`
  returned HTTP 200 on 3000. Authenticated smoke checks confirmed both native flags are false,
  application cutover is false, no workers are configured, and a lifecycle preview request is
  rejected with HTTP 400 without creating a native run.

Implementation references: [Oracle SWITCH](https://docs.oracle.com/en/database/oracle/oracle-database/19/rcmrf/SWITCH.html),
[DBNEWID](https://docs.oracle.com/en/database/oracle/oracle-database/19/sutil/oracle-dbnewid-utility.html),
[incremental recovery](https://docs.oracle.com/en/database/oracle/oracle-database/19/bradv/backing-up-database.html),
[OMF file handling](https://docs.oracle.com/database/121/ADMIN/omf.htm),
[OpenZFS snapshots and clones](https://openzfs.github.io/openzfs-docs/Basic%20Concepts/Datasets/Snapshots%20and%20Clones.html).

### Recorded local verification — 2026-09-30

- 82 focused Java tests passed: execution/SSH contract, planning, inspection, virtualization
  security and audit coverage. H2 reports: `target-data-spec/oracle-executor/h2-reports`.
- All 14 execution-service tests also passed against the local PostgreSQL metadata engine,
  including concurrent single-use consumption. These test the coordinator, not a physical Oracle.
  Reports: `target-data-spec/oracle-executor/postgres-reports`.
- 15 portable Python worker tests passed with Oracle/ZFS commands and POSIX flock simulated.
  These cover profile binding, corruption, identity/incarnation, file coverage, replay prevention,
  timeout uncertainty and shutdown-before-snapshot ordering.
- 9 mocked browser tests passed; frontend TypeScript checking and backend packaging passed.
- No real RMAN or ZFS command has been executed in this acceptance environment. Native execution
  remains disabled locally; Oracle 19c/Linux/ZFS integration acceptance is still required.

Primary references:
- https://docs.oracle.com/en/database/oracle/oracle-database/19/rcmrf/DUPLICATE.html
- https://docs.oracle.com/en/database/oracle/oracle-database/19/bradv/rman-duplicating-databases.html
- https://openzfs.github.io/openzfs-docs/Basic%20Concepts/Datasets/Snapshots%20and%20Clones.html
