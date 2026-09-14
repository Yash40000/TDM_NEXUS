# CDC, snapshots and recovery: implementation gap review

Date: 2026-09-09. Scope: read-only source/test review and official Delphix documentation. This report does not implement recovery changes, operate databases, or qualify production recovery. No CDC/restore test was executed during this audit.

## Assessment

ForgeTDM has real CDC adapters, immutable chunk manifests, logical snapshot materialization, physical container/ZFS providers, CDC-derived point snapshots, business-entity bookmarks and a compensating rollback attempt. They are not one uniformly qualified recovery contract. The first milestone should be trustworthy failure handling and verifiable recovery boundaries, before performance or feature-parity claims.

Provider distinctions matter: `POOL` streams rows and reconstructs tables; `CONTAINER` uses PostgreSQL physical backup/container images; `ZFS` includes storage snapshots/clones and PostgreSQL WAL recovery. A logical POOL copy is not a block-level thin clone. Existing ZFS/container code was inspected, not exercised against infrastructure in this review.

## Highest-priority findings

### 1. P1 — PostgreSQL acknowledges changes before the application durably stores them (bug)

[PostgresCdcProvider.java:220](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/PostgresCdcProvider.java:220) sets applied/flushed LSN and sends feedback inside `poll`. Only after it returns does [CdcService.java:219](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/CdcService.java:219) persist decoded changes and then save the checkpoint. `poll` has no encompassing application transaction; rows and checkpoint are separate repository writes. The source can therefore release WAL before config persistence succeeds. The buffer also lacks a unique source-event identity, so reversing the order alone would introduce duplicate replay exposure.

Next change: separate poll/decode from source acknowledgement; atomically persist events plus checkpoint in the configuration database, then acknowledge the committed boundary. Persist source incarnation, transaction position and event ordinal with uniqueness. Add a durable per-capture lease/fencing token; the current `pollLocks` synchronize only one JVM.

Acceptance: inject failures before buffer commit, between buffer/checkpoint writes, after commit/before acknowledgement, and on restart. No lost events; duplicates have one logical effect. Test competing pollers. Describe delivery as at-least-once with idempotent application until stronger guarantees are demonstrated.

### 2. P1 — snapshot content and advertised CDC boundary can describe different moments (bug)

[CdcTimeFlowService.java:103](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/CdcTimeFlowService.java:103) drains capture and records a checkpoint **before** beginning the consistent database read. A transaction committed in that gap can appear in the baseline although its CDC event lies after the stored boundary. Replaying to an earlier point cannot reliably remove those future effects.

Ordinary POOL snapshots are weaker: [VirtualizationService.java:224](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/VirtualizationService.java:224) opens a normal connection and [TimeFlowEngine.java:42](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/TimeFlowEngine.java:42) reads tables sequentially without establishing one consistent read transaction. A parent/child pair can come from different committed states.

Next change: a connector capability contract returns the consistent-read handle and matching source-log boundary together. Qualify PostgreSQL snapshot/slot alignment and Oracle SCN-based reads independently; do not infer that one JDBC isolation setting proves alignment. Until qualified, expose the weaker consistency level and refuse claims of exact source point-in-time recovery.

Acceptance: commit inserts, updates and deletes between checkpoint creation and baseline establishment, and between parent/child reads. Restore each selected boundary and compare counts, keys, values and RI to an independently recorded source-state oracle.

### 3. P1 — entity rollback cannot consume its own physical source snapshots; missing captures can become a successful no-op (bug)

[BusinessEntitySnapshotService.java:238](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/businessentity/BusinessEntitySnapshotService.java:238) captures `snapshotDataSource`, producing `DSOURCE` snapshots. Its rollback calls `virtualization.rewind` at line 193, but [VirtualizationService.java:418](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/VirtualizationService.java:418) requires a snapshot belonging to that specific VDB. These contracts conflict. Evidence-only members have no physical snapshot and are skipped, allowing an executed count of zero without a restore failure.

Next change: typed restore intent: refresh from an approved compatible source snapshot versus rewind to the target's own history. Resolve every required member and reject missing/incompatible snapshots before capturing safety states or altering any target. Evidence-only bookmarks must explicitly say “not restorable.”

Acceptance: create a physical entity snapshot and restore it into mapped targets; own-VDB rewind; incompatible source; evidence-only; one missing member. Required-member coverage must be complete before execution.

### 4. P1 — partial restore can escape compensation and be reported too favorably (bug)

[TimeFlowEngine.java:143](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/TimeFlowEngine.java:143) commits dropped tables, then created tables, then each loaded table. FK-creation exceptions are swallowed at line 161; final verification at line 391 checks table visibility, not restored counts, data or required constraints. [VirtualizationService.java:448](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/VirtualizationService.java:448) deletes the existing H2 files before materialization succeeds.

Entity compensation records a changed VDB only **after** `rewind` succeeds ([BusinessEntitySnapshotService.java:194](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/businessentity/BusinessEntitySnapshotService.java:194)). If the failing member was partly changed, it is excluded from compensation even though the error text says already-changed targets were restored.

Next change: durable restore journal with per-member PREPARED/APPLYING/VALIDATING/COMPLETED/COMPENSATING/RECOVERY_REQUIRED states. Mark mutation intent before entering the provider. Stage and validate a replacement, then switch safely where supported; otherwise use an explicit compensatable destructive mode and include the failing member in recovery. Treat required FK and count/checksum failures as restore failure, not warnings.

Acceptance: fail after first DROP, first table load, FK creation, provider success/config persistence failure and compensation itself; restart the coordinator at each stage. Never advertise ACTIVE/RESTORED unless validation passes; retain safety snapshot references for manual recovery.

### 5. P1 — virtualization inventory exposes unrestricted records and serializable credentials (security bug)

[VirtualizationService.java:78](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/VirtualizationService.java:78) lists all snapshots/VDBs/timeflows without per-object visibility filtering. Its direct snapshot/VDB getters at lines 482/486 are repository lookups. [VirtualDatabaseEntity.java:47](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/VirtualDatabaseEntity.java:47) exposes a public password getter without `JsonIgnore`; the controller returns these entities. Endpoint-level `virtualization.read` is not tenant ownership control.

Next change: secret-free response DTOs and ownership/lineage checks on listing, lookup, restore, delete, operation view/cancel, and async submission. Carry an authorized caller context into background work without expanding visibility. This is an immediate hardening item, not a cosmetic comparison feature.

Acceptance: two tenants plus read-only roles; foreign inventory/items/operation IDs are inaccessible; no password or credential-bearing URL appears in serialized JSON, logs or exceptions.

### 6. P1 — CDC retention and replay boundaries do not yet protect recovery dependencies (bug plus missing functionality)

[CdcService.java:275](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/CdcService.java:275) can purge the entire consumed range after one target apply, without anchoring it to the needs of other targets or existing CDC anchors. [CdcTimeFlowService.java:335](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/CdcTimeFlowService.java:335) checks outer requested bounds but does not prove contiguous retained history. Arbitrary change IDs/timestamps can split a source transaction; timestamps are capture time, not source commit time. The response correctly labels capture-time semantics, but comments elsewhere overstate “exact state.”

The generic applier skips keyless events ([CdcIncrementalApplier.java:87](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/CdcIncrementalApplier.java:87)) yet advances the consumed ID; an unbounded purge can discard those skipped events. PostgreSQL parsing only recognizes INSERT/UPDATE/DELETE and discards the old key of a key-changing update ([PostgresCdcProvider.java:323](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/cdc/PostgresCdcProvider.java:323)). Unsupported operations must not silently qualify complete recovery.

Next change: complete source-transaction envelopes; old/new key identity; explicit unsupported-operation findings; per-target application ledger/checkpoint; retained contiguous ranges pinned by anchors, targets and active jobs. Purge only below all protected consumers. Avoid collecting the entire history into memory (`loadBufferedChanges` currently accumulates every page).

Acceptance: transaction spanning tables/page boundary, PK change, TRUNCATE/DDL, keyless event, two targets at different offsets, purged middle range, and ambiguous target commit. No partial transaction or unavailable history is labeled a valid restore point.

### 7. P2 — group consistency, operation durability, leases and retention are incomplete (missing functionality with concurrency risks)

The entity `consistencyId` is a timestamp-based label ([BusinessEntitySnapshotService.java:73](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/businessentity/BusinessEntitySnapshotService.java:73)), not a cross-database barrier. Schemas are captured sequentially; row counts are queried afterwards. Physical capture uses the whole schema, not the member's subset criteria. `retentionUntil` is recorded but the virtual-snapshot deletion path only checks VDB source/current snapshot references. Migrations V42/V73 use `ON DELETE SET NULL` for entity-member and CDC-base snapshot references, so deletion can sever recovery lineage.

[VirtOps.java:22](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/virtualization/VirtOps.java:22) keeps operations in memory (50 retained entries), despite the class comment describing persisted final status. [BusinessEntityReservationService.java:189](C:/Users/ForgeTDM_V1/forgetdm-private-complete-main/src/main/java/io/forgetdm/businessentity/BusinessEntityReservationService.java:189) checks JSON key conflicts then inserts without a unique key-lease constraint/row lock; competing requests can reserve the same key. Non-root member keys are selected independently rather than resolved through the governed relationship graph.

Next change: immutable bookmark manifest containing member-specific point, source incarnation, schema/entity version, scope, capture start/end, consistency level, completeness and evidence. A coordinated bookmark must either use an approved quiescence/barrier or disclose measured per-member skew and weaker semantics. Persist jobs/leases and enforce normalized key leases atomically. Deletion/retention must respect bookmarks, children, CDC replay ranges, reservations and in-progress recovery jobs.

## Delphix comparison: documented behavior, not assumed guarantees

- DCT 2026.4 supports grouped bookmark/refresh/rewind, preflights incompatible members, and tracks a parent job plus child operations. Importantly, its docs explicitly say successful children may complete even when another child fails; this is not evidence of globally atomic rollback. Group snapshot work runs in parallel to reduce drift. ForgeTDM should show honest per-member status and describe any compensation contract separately. [DCT concepts](https://help.delphix.com/dct/current/content/dct_concepts.htm).
- Delphix exposes typed Timeflow points: snapshot, timestamp, source-specific position such as SCN/LSN, and bookmark; its examples include consistency and provisionability/missing-log information. Use this as the benchmark for explicit recoverability metadata, not a promise that every connector supports every point. [Continuous Data Timeflow API](https://help.delphix.com/cd/current/content/api_timeflows.htm).
- DCT bookmarks have visibility and retention controls. Snapshot deletion considers other bookmarks, dependent VDBs/timeflows and retention requirements. ForgeTDM needs an equivalent dependency-aware deletion contract before timed cleanup is enabled. [DCT bookmarks](https://help.delphix.com/dct/current/content/bookmarks.htm).
- Delphix distinguishes refresh/rewind and documents undo refresh and dependency restrictions. Provider-specific support still matters. Do not treat a user-visible “rewind” button as proof of atomic restoration. [DCT VDB operations](https://help.delphix.com/dct/current/content/cd_vdb_operations.htm).

These sources do not establish an exactly-once row-CDC guarantee for Delphix, so no such competitive claim is made here. Continuous Data backup/log ingestion and ForgeTDM's row-event CDC must be benchmarked as distinct mechanisms.

## Existing evidence and proposed next-phase order

Existing tests include H2 anchor/replay (`CdcTimeFlowServiceTest`), partial-update netting (`CdcIncrementalApplierTimeFlowTest`), scheduler retry/status (`CdcContinuousPollingTest`), dialect/schema materialization (`TimeFlowSchemaTest`), provider parsers and chunk encryption. The real PostgreSQL WAL test is opt-in via `FORGETDM_CDC_TEST_URL`. `Operation500TbCdcQualificationTest` models byte/chunk arithmetic and explicitly reports real apply scale pending; it is not a 500-TB ingestion/recovery benchmark. None of these observations replace a fresh test run or failure-injection evidence.

1. Secure inventory/operations and correct typed restore/no-op preflight.
2. Persist CDC before source acknowledgement; add event identity and fencing.
3. Qualify one aligned baseline/transaction-boundary path (PostgreSQL first), then Oracle/DB2 separately.
4. Add durable staged restore/compensation with required post-restore evidence.
5. Add dependency-aware retention, key leases and coordinated bookmark manifests.
6. Benchmark only qualified provider/engine combinations: capture duration and skew, changed bytes versus scanned bytes, source overhead, RPO/RTO, replay lag, restore validation, restart recovery and failure/compensation outcomes. Use a small real fixture first, then increase size; report actual versus projected scale separately.

Exit gate: users can identify the exact preserved state, see whether it is recoverable, restore it without silent partial success, and recover or safely stop after a crash. No “Delphix parity,” “exactly once,” or cross-application atomicity label before that evidence exists.
