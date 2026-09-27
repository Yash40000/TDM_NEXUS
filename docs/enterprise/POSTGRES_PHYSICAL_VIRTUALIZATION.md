# PostgreSQL physical virtualization: verified recovery foundations

Status: experimental PostgreSQL **17**, disabled by default. This is the native ZFS
path, not the portable logical POOL provider or the separate legacy CONTAINER provider.
No claim of Delphix equivalence, all-version compatibility, application certification,
or Linux/ZFS production qualification is made.

## What is implemented

- Capture a **whole PostgreSQL cluster**, including its other databases and roles.
  A schema selection does not restrict a physical backup; the UI disables that field.
- Preflight Linux PG17 primary identity and bounded recovery settings. Custom
  tablespaces, prepared transactions, preload libraries and non-plpgsql extensions
  are rejected. Every connectable database (maximum 32) is inspected for extensions.
- Full `pg_basebackup -Fp -Xs --manifest-checksums=SHA256` into a fresh ZFS dataset.
  Source credentials go through stdin, not process arguments. The previous image is
  never overwritten by rsync. Capture requires a source maintenance/DDL freeze:
  preflight is not an atomic lock against concurrent source schema/configuration changes.
- `pg_verifybackup` validates files and required WAL before a snapshot is registered.
  Saved evidence binds the PG major, system identifier, control-file digest and image
  type to metadata. Snapshots have a ZFS hold; base images become read-only.
- Thin-clone provisioning validates that evidence, rejects external symlinks, and
  replaces source startup/auto/HBA configuration **only in the new branch**. It disables
  archiving, replication connections, preload libraries and logical subscription workers.
  It uses a private/loopback published address and retains copied source credentials.
- Readiness requires an authenticated SQL check of system identity, recovery completion
  and writable/isolation settings. `pg_isready` alone is not used as proof.
- Bookmarks require a successful clean shutdown, stopped-container exit status and
  `pg_controldata` clean-state proof. They restart and verify the original VDB afterwards.
- Refresh/rewind recover and test a separate candidate **before stopping the current
  database**. The old dataset/container remain intact. A durable branch-local
  `scenara-transition.json` records old/new resources before endpoint cutover.
- A database-backed ACTIVE → MAINTENANCE compare-and-set prevents overlapping VDB
  maintenance. Exceptions leave RECOVERY_REQUIRED (or MAINTENANCE after process death)
  for operator review. No automatic destructive cleanup, rollback or uncertain replay.
- Existing UI/API workflow is retained: Capture snapshot → Provision → Bookmark /
  Refresh / Rewind. Physical images show “row counts not measured,” not “empty.”

Physical copies contain unmasked data, roles and potentially credentials in application
tables. They require an isolated lab, appropriate data-access authorization, encryption
and network controls. They are not substitutes for masking or a source-data export policy.

## Configuration and prerequisites

The local application stays disabled because no Linux/ZFS lab has been qualified:

```yaml
forgetdm:
  virtualization:
    zfs:
      host: pg-zfs-lab.example.test
      ssh-user: scenara-lab
      pool: tank/scenara
      postgres-native-enabled: false
      postgres-bind-address: 10.20.30.40
      localhost-alias: 10.20.30.50
```

Only set `postgres-native-enabled: true` for an approved isolated lab after the checklist
below. Remote engines need a private engine interface reachable from Scenara; loopback
is permitted only for a local Linux engine. No wildcard/public bind or NFS is accepted.
SSH host keys must already be verified and pinned in known_hosts (`StrictHostKeyChecking=yes`).
Use a dedicated child dataset; the account requires ZFS and Docker access. Docker needs
an approved PostgreSQL 17 image with compatible architecture/OS/locale capabilities.
The current image tag is `postgres:17`; pin/qualify the lab image operationally before use.

The registered source account needs replication/HBA access, metadata visibility, access
to `pg_control_system`, login to included databases and compatible SCRAM credentials for
the recovered database. The source must use Linux PostgreSQL 17. Bounded runtime settings:
max_connections ≤ 100, max_worker_processes ≤ 8, max_wal_senders ≤ 10,
max_locks_per_transaction ≤ 64, max_prepared_transactions = 0. Other installations need
a separately implemented/qualified runtime profile, not an ignored warning.

The source/engine firewall must allow only approved backup/client traffic. Source-side
mutations such as enabling replication, editing HBA or installing extensions are **not**
performed by this adapter. Application traffic must be quiesced for bookmark/cutover.

## Deliberately unavailable

- Arbitrary timestamp PITR and new LogSync: no validated WAL archive identity, timeline
  history, continuity/retention and target-reached proof yet. Existing receivers can be
  inspected/stopped, but “running” is not a recoverability guarantee.
- Native incremental capture/combine, continuous image refresh and pg_rewind-based
  resynchronization. **Every capture is a new full network backup.** Thin clones share
  blocks with their origin; independently captured full datasets do not claim incremental
  source I/O or automatic block deduplication.
- NFS target environments, other PG majors, non-Linux physical source migration,
  custom tablespace/extension profiles, cross-cluster refresh, automatic retirement.
- Automated failback or application-aware cutover. If an error occurs after old-server
  shutdown, the service may be unavailable until the operator reconciles the journal.
  Retaining the old branch is not automatic failover.

Legacy ZFS PostgreSQL snapshots lack the new evidence and must be recaptured. A legacy
VDB cannot silently enter the new lifecycle. No existing resources are deleted/migrated.
Failed provision/capture can leave unregistered datasets/containers; UUID names prevent
name reuse. Reconcile retained resources before retrying. Do not start both a retained
candidate container and its final container: they reference the same candidate data.

## Failure handling / operator recovery

1. Do not resubmit a MAINTENANCE/RECOVERY_REQUIRED operation. Stop application use.
2. Inspect the dedicated engine's datasets, PostgreSQL/Docker logs and the new branch's
   `scenara-transition.json`. Check actual process state and mounted data paths; do not
   infer success/failure solely from an SSH timeout or application status.
3. Preserve both branches and all ZFS holds. Identify which container (if any) owns the
   published endpoint. Never run two PostgreSQL servers against one data directory.
4. A DBA may recover the previous stopped container only after proving the replacement
   cannot use the same endpoint/data. Reconcile application metadata separately.
5. Manually reviewed retirement must release only the specific holds and dependent
   clones approved for deletion. The application currently refuses PostgreSQL VDB delete.

No worker transport journal/reconciliation API or unattended retention manager exists
for this PostgreSQL adapter yet. Native execution remains experimental for this reason.

## Verification and repeatable tests

Focused Java tests cover configuration/evidence validation, corruption rejection before
registration, unsupported versions/layouts, private binding, authenticated recovery
identity, safe startup retry, maintenance claims, clean bookmarks, candidate-first
cutover, durable transition evidence and audit failure after data success. Oracle and
existing virtualization security tests are included as regressions.

```powershell
mvn -Dforge.build.directory=target-data-spec/postgres-physical `
  -Dscenara.pg.acceptance.config=target-data-spec/postgres-physical/isolated-postgres.conf `
  -Dtest=PostgresPhysicalSafetyTest,PostgresZfsServiceTest test
python -B scripts/test/postgres-physical-live.py `
  --bin 'C:\Program Files\PostgreSQL\17\bin' `
  --config target-data-spec/postgres-physical/isolated-postgres.conf `
  --output-parent target-data-spec/postgres-physical/native
```

The native acceptance script uses real PostgreSQL 17 binaries and the **Java-generated
configuration**, fictional text IDs/decimal balances, unique directories and dynamically
allocated loopback ports. It verifies full backup/WAL checksums, rejects a corrupted
backup, recovers a writable clone, restores a clean bookmark, refreshes to newer source
data and rewinds without altering the source or retained branch. It stops only its own
clusters and retains files/logs plus `report.json`. It never connects to Scenara's metadata
database. **It uses file copies on Windows, not ZFS or Docker; this does not qualify the
storage adapter.** Earlier failed harness attempts remain in their separate directories.

Frontend checks: TypeScript plus `postgres-physical.spec.ts` (mocked API, real Edge).

Verified locally on 2026-09-30: 137 focused Java tests passed (42 new PostgreSQL
tests plus 95 regression tests); all 3 PostgreSQL browser tests and TypeScript passed.
The PostgreSQL 17.10 acceptance script passed all 6 checks with its own clusters stopped
cleanly afterwards. The updated backend is healthy on 8088 (readiness on 8090), and the
frontend remains available on 3000. Authenticated live checks confirm PostgreSQL physical
execution/PITR and Oracle native execution/lifecycle remain disabled in this unqualified lab.

Before live enablement, repeat on the actual Linux/ZFS/Docker host: source preflight,
full capture, backup verification, thin-clone block sharing, clean bookmark, refresh,
rewind, all source/clone identities and row comparisons, both failed startup and lost SSH
responses, application quiescence, stop/cutover failure, multi-worker maintenance races,
disk-full, process restart with a maintenance fence, retained resource reconciliation,
firewall/credential isolation and restore from independently retained backup media.

PostgreSQL references: [pg_basebackup](https://www.postgresql.org/docs/17/app-pgbasebackup.html),
[pg_verifybackup](https://www.postgresql.org/docs/17/app-pgverifybackup.html),
[recovery/WAL settings](https://www.postgresql.org/docs/17/runtime-config-wal.html).
Backup verification does not replace a test restore or application acceptance.
