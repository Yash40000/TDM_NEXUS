# Temenos masking: Validata comparison and acceptance register

Last reviewed: 2026-09-23. This is an engineering register, not a competitive certification or performance benchmark.

## Published comparison points

Validata describes model-driven metadata extraction, normalized data models, masking, versioned data and reusable environments in [ConnectIQ](https://www.validata-software.com/connectiq/). Its [Temenos solution page](https://www.validata-software.com/solutions/solutions-for-temenos) describes a prepackaged Temenos banking model updated with application changes. These are vendor statements, not independently measured capabilities.

Scenara must be evaluated on executable evidence, not a claim of feature-count parity. Generic platform functionality (CDC, provisioning, bookmarks, etc.) does not establish Temenos-specific correctness unless exercised through the Temenos adapter and application acceptance suite.

| Requirement | Implemented boundary | Remaining acceptance / engineering |
| --- | --- | --- |
| Browse existing database objects | Searchable, refreshable existing schemas and tables in connected workspace, demo installer and Oracle inspection | Verify visibility against client-specific grants; hidden schemas are not permission bypasses |
| Positional XML field meaning | Explicit dictionaries; conservative direct Oracle/Postgres view proposals plus restricted Oracle XMLTABLE `/row` projections; coverage and metadata-drift checks | Authorized release/company/local-reference dictionaries; XMLQuery, nested views, namespace and transformed lineage; unsupported projections remain unresolved |
| Identifier privacy and RI | Opt-in tokenized physical IDs, XML row IDs, ordered composite/single-component repeated references and explicit m/s-aligned composite associations; matching endpoint policies; collision and post-mask RI checks | Format/application-specific key rules; external-system synchronization; implicit/nested/scalar-broadcast associations; persistent cross-run collision registry |
| Dependency-aware subsets | Q1/Q2 closure, typed driver criteria; streamed source scans retaining selected rows; self-reference and cyclic export with explicit load warnings | Indexed predicate pushdown, distributed/cross-source snapshots, cyclic target loading and richer association semantics |
| Scale and durability | Bounded async extraction; fenced worker lease; encrypted completed snapshots and chunks; explicit frozen-output staging recovery without a source reread; pagination/download; cancellation and explicit new-snapshot retry; 45-day retention with uncertain-delivery recovery hold | Production-volume benchmarks, parallel workers and resumable source cursors. Staging recovery rebuilds pages from one fully captured bounded result; it does NOT close the large-volume source-processing gap |
| Masked target delivery | Explicit immutable Oracle/Postgres clone plan, width/type/unique-key checks, empty-table insert-only transaction, guarded same-key XML-only refresh, read-back key/count/XML verification, destination-bound uncertain-commit recovery | Live-engine acceptance; Temenos-supported application load route; cyclic/deferred loads; key-set-changing merge/insert/delete; application/COB verification. No DDL/truncate/delete/source writes |
| Privacy validation | Complete declared-selector coverage, preserved-field checks, key collision checks, post-mask RI | Installation-wide PII classification, narrative/free-text privacy, client-specific format/semantic validation |
| Refresh / rewind | Owner-scoped verified baseline reservation, frozen bookmarks, same-key XML-only refresh/rewind with drift rejection, serialized scope locks, uncertain-commit reconciliation, retention holds and explicit release leaving target data untouched | Live-engine acceptance; cross-database compensation; key-set-changing refresh; physical database/CDC restore; granular cross-source record reservations. Reservations are cooperative Scenara controls, not permanent DB locks |
| T20–T24 application correctness | Fictional fixtures and focused automated checks | Per-release/build/company testing; sanctioned real-data shapes; transaction smoke tests; financial reconciliation and COB acceptance |

## Correctness and operational rules

* Never infer business meaning from `c1`, `c2`, etc. An attribute/tag is not an authorized dictionary.
* No automatic production database write, privilege grant, source update, truncation or schema creation.
* Reject unresolved mappings, inconsistent key policies, duplicate/missing required references, source drift, oversized closures and masking collisions. Never return a partially validated payload.
* Identifier TOKENIZE changes length/format (36 characters by default). A correct export is **not** evidence that the resulting identifier is valid inside Temenos.
* Preserved IDs can remain sensitive. Preserved business amounts, status values and free text need explicit privacy review.
* Resuming a failed write must not replay an uncertain commit. Durable checkpoints, target-side idempotency and read-back verification must exist before enabling retry.
* A cross-source release is not one SQL transaction. Do not claim an atomic rollback across independent systems.

## Next gated delivery: real Customer → Account → Transaction clone

1. Obtain an authorized version-specific dictionary, representative sanitized XML, target constraints and an approved Temenos loading route. Include historical, multi-company, local-reference, multivalue/subvalue and missing/empty-value examples.
2. Exercise the implemented immutable target plan, width checks, source/target separation and explicit write confirmation on disposable Oracle and PostgreSQL clones. The current loader requires existing empty base tables in an explicitly nonproduction environment; it rejects user triggers and implicit extra-column computation.
3. Extend bounded durable snapshots into resumable source/batch processing with stable SCN/snapshot provenance and deterministic partition closure. Do not mislabel a fresh-source retry as resume. Current clone replay guards and exact frozen-snapshot reconciliation are implemented and tested with JDBC doubles.
4. Validate the implemented key/count/canonical-XML read-back on real target engines, then add application-specific financial/privacy controls. Generic XML equality is not COB acceptance.
5. Run sanctioned Temenos transactions and COB/reconciliation acceptance for each supported release. Only then label that combination application-validated.
6. Exercise guarded masked baseline/refresh/rewind against disposable clones, then extend beyond the implemented same-key XML-only contract only with a validated insertion/deletion and application recovery policy.

Not having a client installation prevents step 5 from being truthfully completed. A fictional Oracle/Postgres demo can exercise adapters but cannot replace Temenos application acceptance.

## Verification of the earlier hardening baseline

* 63 focused backend tests passed, covering existing XML/view/metadata adapters, service permissions, subset closure, tokenized IDs/references, collision rejection, larger source scans, typed filters and old JSON compatibility.
* 10 Playwright checks passed across the Temenos page/workspace, including schema/table browsing, refresh/error handling, identifier rules and refusing new features against an older backend. These use mocked APIs and are not live Oracle evidence.
* TypeScript no-emit check passed. Maven package succeeded at `target-data-spec/temenos-hardening/forgetdm-1.0.0.jar` using JDK 21.
* No application database writes or production-service restarts were performed for this change. Existing frontend 3000 and backend 8088 were left running; the new backend JAR still needs activation from the original credential-configured environment. The UI capability gate explains this instead of silently downgrading masking.

## Delivery/recovery extension

See [connected workspace](TEMENOS_CONNECTED_WORKSPACE.md#durable-snapshots-and-clone-delivery) for the v3 APIs, security requirements and recovery protocol. Migration V112 stores encrypted snapshots; V113 stores destination plans and execution mutexes. A stable private `FORGETDM_CAPSULE_SECRET` (at least 32 characters) must be configured server-side before durable extraction; existing secrets are never generated or replaced by the UI.

The UI's explicit clone confirmation is not a maker/checker approval system. The clone pilot is administrator-only (`admin.all`) and requires explicitly nonproduction source AND target, owner-scoped execution access and target access. Nonadministrators and PROD/unknown environments are blocked until the main provisioning approvals are integrated. Source identity/version is captured at extraction time and drift blocks delivery. Do not deploy this pilot as a substitute for installation-specific production approvals.

Still-open engineering is listed above, not waived: truly resumable large-volume scans, implicit/nested association profiles, transformed/nested metadata, application loading and refresh/rewind remain separate acceptance gates. Explicit m/s-aligned composite associations and recovery of frozen output staging are covered by the v4 extension. Real T20–T24 dictionary, application and COB tests cannot be completed with fictional fixtures.

### Verified delivery extension (2026-09-23)

* **137 focused backend tests passed**, including 18 clone-loader JDBC-double tests, 18 delivery service/H2 tests, 22 encrypted execution/H2 tests and 13 advanced relationship tests, plus prior XML/metadata/PII hardening regressions. No live Oracle/Postgres target was written.
* **12 Playwright tests passed** with mocked APIs, including explicit clone confirmation, uncertain delivery/read-only reconciliation, ordered composite key editing and shared masking domains. An isolated Windows test-server teardown stalled on an earlier attempt; the full final suite passed after restarting only that test server.
* TypeScript no-emit passed. JDK 21 Maven package passed with Java 17 bytecode target; output is `target-data-spec/temenos-delivery/forgetdm-1.0.0.jar`.
* Frontend 3000 and backend 8088 were left running unchanged. The isolated test server 3013 was stopped after verification. Activate the new JAR from the existing credential-configured backend environment to apply V112/V113 and capability v3. The UI explains when an older backend is still active.

### Verified association and staging-recovery extension (capability v4)

* Explicit `ALIGNED_MV` joins use reviewed ordered components and exact XML m/s coordinates. Ten new backend cases exercise reordered occurrences, subvalues, Q1/Q2, tokenized RI, optional/required empties, duplicate/missing coordinates, orphans and prohibited scalar broadcasting.
* Before page staging, V114 stores the full **bounded, already validated masked result** encrypted. `recover-staging` starts a new audited attempt from that frozen result, not a new source read. Five new failure-injection/service cases cover storage failure/restart, changed source identity, permission/ownership revocation, ciphertext tampering, expired leases, cancellation, single-retry selection and forbidden delivery replay. Partial pages are rebuilt; this is not resumable production-volume source processing.
* **152 focused backend tests passed; 15 mocked-API Playwright tests passed; TypeScript no-emit passed; Maven package passed.** Build: `target-data-spec/temenos-delivery/forgetdm-1.0.0.jar`. No live Oracle/PostgreSQL application writes were performed.
* Existing frontend 3000 and backend 8088 remain unchanged/running. Activate this JAR from the existing credential-configured backend environment to apply V114 and expose capability v4. Do not change the stable encryption or masking secrets. The isolated 3013 test server was removed after testing.
* Still required: resumable/indexed large-volume source processing, transformed/nested metadata and association profiles, persistent cross-run collision management, integrated refresh/rewind/reservations, live-engine clone acceptance and release-specific Temenos/COB acceptance. These are not marked complete by the new tests.

### Verified clone lifecycle extension (capability v5)

The v4 refresh/rewind/reservation engineering entry is now partially addressed by a specific bounded contract, not by a database-virtualization parity claim:

* A committed clone can be verified and reserved as a whole target scope. Same-scope duplicates, including the same owner or aliased registrations, are rejected. Legacy clone load/reconciliation and lifecycle operations share target-scope serialization. Schema/table matching is intentionally conservative across databases.
* Initial baseline and user bookmarks refer to authenticated encrypted execution snapshots. Refresh/rewind plans freeze both before and desired snapshot IDs, require the same immutable reviewed workspace and exact record-key set, and require separate write confirmation.
* Oracle/PostgreSQL adapters compare target keys/counts/XML under locks, update only XML, verify read-back and commit once. External target drift is never silently overwritten. Uncertain commits and interrupted APPLYING records require read-only before/after reconciliation; mixed states block retries and release.
* Snapshot holds survive normal 45-day expiry until explicit release. Release removes the cooperative reservation and holds without deleting application records. These are not physical snapshots, permanent database locks, CDC replay or arbitrary test-environment rollback.
* **173 focused backend tests passed, 16 mocked-API Playwright tests passed, TypeScript no-emit and Maven package passed.** Tests include JDBC doubles for both engines, H2 control-ledger/migration tests, scope/ownership/security tests and a complete mocked browser lifecycle. No live Oracle/PostgreSQL application writes were performed.
* Build: `target-data-spec/temenos-lifecycle/forgetdm-1.0.0.jar`. V115 adds lifecycle tables; activate the JAR from the existing credential-configured environment, preserving stable masking/encryption secrets. Frontend 3000 and backend 8088 were left running unchanged; only the isolated 3013 test server was stopped.

Still open: resumable/indexed production-volume source processing; transformed/nested metadata and richer association profiles; persistent cross-run collision management; cyclic/key-set-changing target loading; record-granular/cross-database reservations and compensation; live-engine acceptance; release dictionaries and Temenos transaction/COB validation. The last group requires a sanctioned installation; the other engineering is not represented as completed by this extension.
