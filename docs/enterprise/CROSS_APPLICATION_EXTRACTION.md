# Coordinated cross-application extraction

Status: implemented on branch `feature/cross-app-extraction`, 2026-09-25. Verified with unit and
H2 integration tests; not yet run against live PostgreSQL/Oracle applications.

## Problem this solves

An Entity Architecture with several applications (for example core banking and cards) is executed
as one DataScope job per application. Before this change every job picked its own driver rows with
its own filter and row limit, so "50 customers" in core and "50 customers" in cards were unrelated
people. Linked key columns were also masked with a different salt in each job, so even matching
source keys stopped matching after masking. Self-service extraction therefore refused
multi-application entities.

## How a coordinated launch works

1. **Specs first.** The fan-out builds every application's job spec before submitting anything.
2. **Topology check** (`CrossApplicationTopology`). Relationships whose parent and child are in
   different applications are cross-application links. Keys flow:
   - parent to child when Q2 is on, child to parent when Q1 is on (`PARENT_CHILD`);
   - both ways for `SAME_AS`;
   - child to parent only for `REFERENCE`.

   Every application in the run must be reachable from the root application. Composite
   cross-application keys and identity-crosswalk translation are refused for now.
3. **Key transformation check.** Both ends of every linked key must use the same field action,
   function and parameters (or both pass through). Otherwise the launch stops.
4. **Root selection, once.** The root application plans with its driver table, approved filter and
   row limit (`ProvisioningService.planCoordinatedDataScope`, same inputs as the job).
5. **Propagation to a fixpoint** (`CrossApplicationKeyCoordinator`). Selected key values are pushed
   through each link into the next application, which plans from those values
   (`SubsetService.planWithSeeds`) and runs its normal closure. Values coming back the other way
   are pushed again until nothing new is selected (maximum 12 passes). Each pass reads linked values
   only for newly selected rows and extends planned applications with new values only
   (`SubsetService.extendWithSeeds`).
6. **Coverage.** For each non-`SAME_AS` link, child values without a delivered parent are reported
   as plan warnings (source orphans, or Q1 off on that link).
7. **Gates before submission.** An approved requirement's exact root count and complete-traversal
   rules are checked here, so one application cannot load while another later refuses.
8. **Freeze.** Plans are stored as compact, AES-256-GCM sealed files (`CoordinatedKeyManifestRegistry`,
   directory `FORGETDM_COORDINATED_MANIFEST_DIR`, 24 h by default via
   `FORGETDM_COORDINATED_MANIFEST_RETENTION_HOURS`). Each job spec gets `coordinatedKeyManifest`
   (manifest id, application, keyed plan digest). The job loads exactly that plan, and a retry after a
   restart finds it again within retention. If the manifest is gone, expired, unreadable with the current
   masking secret, or the digest differs, the job fails; keys are never re-selected. The file is deleted
   once every application has completed.
9. **One salt per linked key group.** `coordinatedKeySalts` gives linked key columns an
   entity-wide salt (`ri:x:<app|table.column>`). `ProvisioningService.applyCoordinatedKeySalts`
   applies it to the job's whole local key group, so joins inside and across applications both
   survive masking.

The execution record and log (`KEY_MANIFEST_FROZEN`) keep counts, seed origins, keyed digests and a
manifest hash. Raw key values are not persisted.

## Other rules

- Applications with no enabled link to each other are refused at plan preflight
  (`CROSS_APPLICATION_KEYS`) and at launch.
- In-place masking: all applications in place on whole tables is allowed (shared salts only). An
  in-place subset, or a mix of in-place and copy routes, is refused.
- Mainframe applications are not key-coordinated yet; links to them are noted, not followed.
- A linked application's own driver filter and row limit do not apply in a coordinated run. Per-table
  row caps that drop linked rows produce a warning.
- Key values are bound with the column's declared JDBC type, so a character key such as `000123`
  no longer also matches `123` (this also applies to ordinary single-application closure).

## Not done yet

- Composite-key and identity-crosswalk links.
- A single consistent source snapshot across applications (use `SyncService` coordinated snapshots).
- Post-load orphan check on the delivered targets.
- Live qualification on PostgreSQL + Oracle; release preview still estimates applications separately.

Scale changes and measurements: [SUBSET_SCALE.md](SUBSET_SCALE.md).

## Tests

- `CrossApplicationTopologyTest`: reachability, directions, blockers, salts, masking conflicts.
- `CrossApplicationKeyCoordinatorTest`: two H2 databases, fixpoint, orphans, gates, in-place, evidence.
- `SubsetSeededPlanTest`: seeded closure, leading-zero keys, row-cap warnings.
- `CoordinatedKeySaltAndManifestTest`: salt overlay, frozen-plan copy, digest checks, restart, wrong secret,
  compact storage, release.
- `RequirementCrossApplicationProblemsTest`: analysis-time blocker.
- `BusinessEntityEnterpriseServiceTest`: coordinated fan-out specs and the unlinked-application refusal.
