# Scenara — technical specification and client deployment guide

**Source snapshot:** 26 September 2026 · **Audience:** architects, developers, security, DBAs, QA and implementation teams.

This document describes the repository, not a certification of a deployed client environment. The accompanying [PowerPoint](SCENARA_TECHNICAL_SPECIFICATION.pptx) is the presentation view; this document and the linked engineering registers provide implementation detail. Legacy `forgetdm`, `FORGETDM_*`, package names, API routes and database identifiers remain intentionally unchanged after the Scenara brand change.

## 1. Scope and evidence language

Scenara combines metadata discovery, test-data design, masking, relational subsetting, synthetic generation, governed delivery, visual API/agent workflows and operational evidence. It is not a replacement for the application's own functional or financial validation.

| Classification | Meaning in this specification |
|---|---|
| Implemented | Source and a bounded execution path exist; the cited tests may use H2 or mocked integrations. |
| Pilot | Deliberately restricted implementation requiring installation-specific acceptance. |
| Client-qualified | Requires retained evidence for the exact engine, version, schema, permissions and workload. No blanket qualification is asserted here. |
| Remaining work | Explicit limitations, unsupported cases or acceptance gates, not silently implied capabilities. |

No vendor database lane is currently recorded as production-certified in the [connector register](../enterprise/CONNECTOR_CERTIFICATION_MATRIX.md). Its older driver-version column is historical: use the current `pom.xml` and resolved Maven dependency tree for a build's actual drivers. Likewise, historic test counts in engineering notes describe those individual test runs; they are not a fresh full-suite result for this source snapshot.

## 2. Logical and physical architecture

```text
User / CI client
   | HTTPS, authenticated and authorized requests
   v
Next.js workspace ---- /api proxy ---- Spring Boot control and execution services
                                        |           |             |
                                        v           v             v
                                  PostgreSQL    JDBC / files    Approved HTTP / AI
                                  control DB    source/target   providers and tools
                                        |
                                encrypted artifacts, manifests,
                                snapshots and persistent evidence
```

The backend is a modular Java application, not a fleet of independently deployed microservices. Execution commonly runs in application workers. A source, a target, the control database and an artifact volume have different security and recovery responsibilities. Cross-application delivery is not one distributed ACID transaction.

| Component | Current repository definition | Deployment implication |
|---|---|---|
| Backend | Spring Boot 3.5.16; Java bytecode target 17 | Use the project's JDK 21/25 build lanes; qualify the chosen JDK, driver and infrastructure together. |
| Web application | Next.js 16 / React 19 / TypeScript; Mantine; React Flow | Separate Node build/runtime; inspect lockfile and package engine requirements for the exact Node version. |
| Metadata | PostgreSQL; Flyway migrations; JPA, `ddl-auto: none` | Back up before migration; do not treat the application-source DB as the control DB. |
| Development fixtures | H2, often in PostgreSQL mode | Not a production metadata or vendor-compatibility substitute. |
| API description | Springdoc OpenAPI | Restrict documentation exposure as required by deployment policy. |
| Observability | Actuator, Micrometer/Prometheus, persistent diagnostics and audit | Separate management access from end-user access. |
| Files | Tika, Commons CSV, POI, jsoup; managed artifact storage | Format support varies; extraction is not native-format reconstruction. |
| Script rules | LuaJ and bounded application helpers | Trusted authors only; not an OS-process sandbox for hostile code. |

Source: [`pom.xml`](../../pom.xml), [`frontend/package.json`](../../frontend/package.json), [`application.yml`](../../src/main/resources/application.yml), [`frontend/next.config.ts`](../../frontend/next.config.ts).

## 3. Database and transport matrix

These are source/target adapter capabilities, not a promise that every feature works with every data type or server version.

| Engine / channel | Implementation | Loading / qualification boundary |
|---|---|---|
| PostgreSQL | Dedicated dialect, metadata, masking, subset, generation | JDBC and in-process COPY; live lane qualification required. Current pinned JDBC: 42.7.13. |
| Oracle | Dedicated metadata/dialect and JDBC | JDBC streaming/batch; optional SQL*Loader and partition exchange. Current driver: ojdbc17 23.26.3.0.0. Oracle client tools and privileges are separate prerequisites. |
| SQL Server | Dedicated dialect and parameter-limit handling | JDBC and optional bcp; driver 13.4.0.jre11. Qualify identity, computed columns, collation and LOBs. |
| MySQL / MariaDB | Dedicated MySQL-family paths, separately qualified products | JDBC and optional LOAD DATA adapters. Resolve exact driver versions from Maven. |
| Db2 LUW / z/OS | Db2 dialect/JCC registration | JCC 12.1.4.0; LUW and z/OS require separate acceptance, security and character-set evidence. Mainframe files are a separate channel. |
| H2 | Development/test dialect | Test use only; cannot certify Oracle/PostgreSQL behavior. |
| Snowflake | Generic JDBC plus staged COPY adapter | Experimental; approved external driver/client and warehouse-stage acceptance needed. |
| Redshift, BigQuery, Teradata, HANA, ASE | Generic JDBC routes described in register | Experimental; not dedicated, certified feature parity. Driver licensing and dialect limitations require review. |
| Files / mainframe / HTTP | Managed file adapters, copybooks/Zowe, API flows | These are not database connectors. Each has its own contracts, credentials and test evidence. |

For each client, select an explicit source/target lane: server edition and full patch, driver, OS, TLS/auth method, direction, features, scale, recovery semantics and support owner. Test quoted names, leading-zero text keys, nulls, precision/scale, Unicode, dates/time zones, LOB/XML/JSON, composite keys, missing keys, cycles and restricted users. Do not grant broad DBA privileges merely to make discovery work.

## 4. Data foundation and discovery

Data Sources manages authorized connection registrations and connector diagnostics. Discovery catalogs schemas, tables, columns and relationships, then combines available names and sampled-value signals to propose PII findings. Sampling can miss rare values, masked-looking values, nested fields and undocumented semantics. A low-confidence or empty result is not proof of absence of PII.

Review scope, selected PII categories, profile and sample budget before scanning. Confirm findings before using them to construct policies. Data Topology and Entity Architecture expose links and impact; a visual edge alone is not evidence of a valid relationship or complete traversal.

The DataScope condition editor can browse selected source-table columns, compose a text condition or accept a bounded SQL boolean predicate, optionally starting with `WHERE`. This is not a general SELECT/DML editor. Saved destination mappings recheck target-table visibility; missing, invisible or ambiguous tables are rejected. Visibility is not proof of insert/update privileges or compatible target constraints.

## 5. Masking rules: design and execution

Rules select a physical field or supported subfield, a shared `MaskFunction`, validated parameters and, where necessary, a logical identity domain. Policies group reusable rules; DataScope and Entity Architecture bind them to an approved execution design. The Data Masking workspace combines policies, searchable functions and Lua authoring without merging their different lifecycle responsibilities.

| Family | Examples | Required review |
|---|---|---|
| Identity/contact | Names, email, phone, address, company | Domain consistency, plausible fictional values, length, locale and retained identifying information. |
| Financial/identifiers | Credit card, IBAN, bank account, routing, UUID | Checksum/shape is not proof of issued identifiers or business validity. Preserved prefixes/suffixes may remain sensitive. |
| Deterministic mapping | TOKENIZE, SECURE_LOOKUP, DIRECT_LOOKUP, HASH_LOOKUP | Secret/domain stability, lookup provenance, cardinality, collisions and consistent linked endpoints. |
| Generalization/perturbation | Date shifting/aging, age bands, numeric noise/buckets | Analytics utility versus privacy loss; not a quantified anonymity guarantee. |
| Redaction/control | REDACT, NULLIFY, FIXED, PASSTHROUGH | Passthrough is not masking. Null/default and target constraint behavior must be tested. |
| Contextual/custom | BY_INDICATOR, split fields, partial mask, SCRIPT, SWIFT_MT | Correct row context, sibling fields, ordering, bounded parameters and application-specific validation. |

The shared engine uses deterministic primitives where applicable. Determinism is **not** uniqueness, universal irreversibility, encryption certification or measured privacy. Character-shape preservation must not be marketed as a certified cryptographic FPE algorithm. Consistent names drawn from a small domain can collide. Match linked-key policies and salts, then validate constraints after delivery.

`BY_INDICATOR` reads another column from row context; appending `P` to a sample value does not supply that context. Lua previews execute the draft with fictional input, parameters, seed and row context. Syntax validation alone does not execute it. Private versus job-ready script availability is separate from a successful preview.

Source: [`MaskFunction.java`](../../src/main/java/io/forgetdm/core/mask/MaskFunction.java), [`MaskingEngine.java`](../../src/main/java/io/forgetdm/core/mask/MaskingEngine.java), [masking workbench](../enterprise/MASKING_SCRIPT_WORKBENCH.md).

## 6. File, text, XML and mainframe masking

File & Text Masking uses reviewed profiles, regex matches/capture groups, selectors and shared compatible masking functions. Native text/CSV/JSON/XML/HTML adapters and extracted-text formats must be distinguished in the UI. A rebuilt text result is not the original PDF or Word file with identical layout. Do not assume OCR, complete narrative PII discovery or arbitrary XPath semantics.

Scripts in file rules receive the matched value, parameter and match index—not database sibling-row context. Database-row-only functions are excluded from the file catalog. Test a fictional file for file selectors; plain-text preview does not simulate structured paths. Active profiles, explicit uploads and completed output are separate states.

Mainframe workflows add copybook parsing, record codecs, masking/generation and optional Zowe/z/OSMF transport. Validate fixed/variable records, REDEFINES/OCCURS support for the chosen layout, packed decimals, code page, record length, transport integrity and RACF permissions against representative fixtures. Never equate a copybook parser unit test with a live z/OS qualification.

## 7. Generation: catalog, composition and limits

The current coverage ledger records **181 shared executable catalog entries**, including **51 vocabulary presets and four aliases**. Bounded JSON enables 179 shared entries plus six scenario controls (185 picker entries); API/LOOKUP need additional execution context. These numbers are not independent algorithm counts or GenRocket parity.

Catalog metadata declares identifier, kind, scalar types, category, parameters and bounds. Shared factories validate configuration and produce values. `GeneratorPacks` groups algorithm/format/locale/preset registrations; the JSON and Entity Architecture consumers constrain the same catalog to compatible contexts. Adding a name to a picker is not implementing a generator.

A new generator should ship registration, parameter schema, deterministic compilation, output-type metadata, resource limits, invalid-input tests, boundary checks, seed tests and independent domain validation. New plugin code is not accepted as unrestricted Java/Python execution. See [coverage ledger](../enterprise/GENERATOR_COVERAGE.md).

Relations use explicit parent/reference mappings, not coincidental use of the same generator. General relational populations belong to Entity Architecture; the bounded JSON designer resolves same-record dependencies and fixed nested array paths. Fresh seeds vary random values but can repeat constants, sequences and tiny domains. External database uniqueness requires insert-aware allocation/collision checks; a fresh seed alone is insufficient. Linked banking has a bounded durable allocation/replay composition, not a universal global allocator.

## 8. Entity Architecture and relational subsetting

Users compose authorized application tables, reviewed relationships, field behavior, subset criteria and output routes. Design/publish, execution-plan approval, launch, application outcomes, reconciliation and certification are different stages. Persisted plans and saved jobs reduce repeated mapping work; source ZIPs do not contain the runtime database holding users' saved designs.

DataScope applies driver criteria and count, then relationship closure. Root count does not necessarily equal total delivered rows: children and mandatory parents can increase it. Table caps can compromise closure and must produce visible warnings/blocks under the chosen contract. Column mappings may omit source-only columns; unmapped target columns require valid defaults/nullability or explicit generation. Do not invent a value silently.

New cross-application extraction code selects the root once, propagates keys through reachable applications to a fixpoint and freezes encrypted plans before fan-out. Shared salts preserve linked masked keys. Composite cross-application keys and identity-crosswalk translation remain unsupported; sources do not share a globally consistent read snapshot. Linked applications do not independently apply their driver limits in this coordinated mode. Live PostgreSQL/Oracle qualification and delivered-target orphan acceptance remain required.

Scale code adds frontier closure, catalog caching, threshold-based session key tables with fallback and compact sealed manifests. Current measurements in [SUBSET_SCALE](../enterprise/SUBSET_SCALE.md) are H2-only; do not quote them as Oracle throughput. Plans still hold selected key sets in memory. Persistent coordinated manifests need a stable secret, protected persistent directory and retention appropriate to retry windows.

Source: [cross-application extraction](../enterprise/CROSS_APPLICATION_EXTRACTION.md), [DataScope](../enterprise/DATASCOPE_WORKSPACE.md), [reservations](../enterprise/ENTITY_RECORD_RESERVATIONS.md).

## 9. Loading, outputs and recovery

Database receivers use validated mappings, compatible types, load mode and preparation strategy. Insert/append, update, replace, delete/truncate and in-place behavior are consequential choices—not interchangeable labels. Confirm destination and rollback/recovery expectations before enabling destructive modes. Approval does not create missing DB privileges.

Managed Entity Architecture outputs include CSV, XLSX, JSON/SQL-oriented receivers and approved API destinations according to the selected execution contract. Inspect the receiver's actual capabilities and limits; a spreadsheet/file export is not a database load, and a generated SQL artifact is not executed automatically. Large spreadsheets require format limits and row splitting/limits to be tested. API destinations require approved endpoints, auth, schemas and idempotency semantics.

Oracle native loading can use SQL*Loader for eligible scalar workloads; complex LOB/XML/time-zone/update/merge paths use JDBC. Enable native tools explicitly on each worker. Wallet or approved secret injection is preferable; evidence should not retain raw rejected records. Minimal-redo paths need a separately approved recovery plan. Native utility licenses and installation are client prerequisites, not bundled product guarantees.

Runs must distinguish completed, failed, partial, cancelled and uncertain outcomes. Verify committed chunks and destination state before retrying. Never blindly replay an uncertain API write or database commit. Cross-system compensation is not atomic rollback. Refer to [Oracle loading](../enterprise/ORACLE_NATIVE_LOADING.md) and module-specific recovery evidence.

## 10. AI architecture and provider boundaries

AI proposes interpretations and plans; deterministic services validate permissions, catalog membership, types, parameters, structure, constraints and execution limits. Humans resolve missing business semantics and approve consequential work where required. Models do not become a privilege boundary or authoritative test oracle.

| Surface | Model role | Important boundary |
|---|---|---|
| Requirement/self-service | Break epics/stories into reviewed cases; map requirements to authorized artifacts and data needs | Missing or ambiguous requirements require clarification; no exhaustive coverage promise. |
| Entity Architecture AI design | Propose masking, subset **or** generation rules from selected metadata/aggregate signals | Preview → review → apply to editable draft; no hybrid mode, automatic publish or data run. |
| Scenario JSON planning | Propose a bounded generation specification | Shared deterministic engine creates/checks data; AI is not called for each row. |
| Agent Studio | Bounded orchestration, model/tool/sub-agent decisions and review checkpoints | Tool arguments, endpoints, role checks and run limits remain enforced independently. |

Configured AI providers include OpenAI-compatible OpenAI/Groq endpoints and local Ollama/vLLM lanes. Support depends on the specific surface and adapter; arbitrary provider/model strings do not establish compatibility. Architecture session-key mode currently supports OpenAI and Groq; other configured models come from the server catalog. Requirement hosted AI requires server enablement, exact provider/origin/model allowlists and per-request consent. No silent provider fallback.

API keys belong in an approved server secret mechanism or the surface's transient session input, never source control, slides or sample datasets. Different surfaces have different lifetimes: architecture design clears its form key after a request; Agent Studio testing has its own session-key handling. Do not claim all keys are immediately erased from every layer. Hosted requirements and opted-in metadata can leave the client network. Agent tool results can contain data: review the specific flow's data-sharing contract, not a blanket “AI never sees data” claim.

Current AI controls and exact boundaries: [architecture designer](../enterprise/ENTITY_ARCHITECTURE_AI_DESIGN.md), [requirements configuration](../enterprise/REQUIREMENT_CONNECTOR_CONFIGURATION.md), [`application.yml`](../../src/main/resources/application.yml).

## 11. Self-service, BDD and test-data APIs

Two distinct paths must remain clear: (a) mine/provision existing authorized data through governed artifacts; (b) create synthetic JSON from reviewed test-case specifications without a source database or manually drawn architecture.

The JSON path supports explicit metadata-discovery opt-in in both UI and API. Current limits: 1–1,000 records/case, 1–20 scalar fields, up to 20 assertions, fixed nested paths, bounded schema import and local references. Unsupported contract constructs fail rather than being silently ignored. Saved reviewed plans are immutable; generation returns a receipt with identifiers, seed/hash/version and validation. Same-key retry preserves the generation run; conflicting input reuse fails. Optional approved API setup is a separate explicit request and launch, not a side effect of saving or downloading JSON.

```json
{"requestKey":"build42-case17-attempt1","mode":"REPEATABLE","seed":"regression-1","count":50}
```

Post to `/api/self-service/data-specs/{id}/runs` using an authorized session/service account. Count cannot exceed the saved limit. Integrators such as Testsigma or CI may consume the returned data; this is an HTTP integration contract, not a verified native vendor connector. [Full routes and constraints](../enterprise/SCENARIO_DATA_SERVICE.md).

Test Studio imports Given/When/Then features via the official Cucumber grammar, expands examples, retains source references and supports reviewed case revisions/classification/export. Business documents use bounded extraction/planning. Generated fixtures remain **NOT_RUN** for application-testing status. Managed UI/mobile/unit/performance/security runners, universal generated step definitions and exhaustive BRD coverage are not delivered merely by generating cases. Downloadable Playwright, WebdriverIO, Selenium Java and k6 starters need application configuration and external execution.

## 12. Visual API and multi-agent workflows

Flow/Agent Studio offers a graph with typed attachments, prompts, inputs, HTTP tools, specialist delegation, short-term memory, recorded execution evidence and standalone Python export. The server executor is Java; exported Python is a separate runtime. Neither embeds LangGraph. Supported branches and bounded repeat regions are not arbitrary nested loops or concurrent graph supersteps.

Document `.md` knowledge tools provide bounded cited lexical retrieval, not automatic embedding/vector-store RAG. Gmail/Outlook/Teams/search/scraping presets use reviewed managed HTTP connections; they are not universal native OAuth connectors. MCP, general parallel reducers/map-reduce, long-term semantic memory, token streaming, arbitrary checkpoint time travel and complete n8n tool parity remain gaps in the [completion register](../enterprise/FLOW_STUDIO_COMPLETION_CHECKLIST.md).

Admin agent testing can bypass a separate approval by current default configuration. **Production recommendation:** explicitly set `FORGETDM_FLOW_AGENT_ADMIN_APPROVAL_REQUIRED=true` if the client requires maker/checker separation. This flag does not authorize disabling endpoint restrictions, other users' approvals or data-sharing review. Never automatically rerun uncertain external effects to make a demo pass.

## 13. Temenos Oracle/PostgreSQL pilot

Temenos XML positions such as `/row/c1` do not carry authoritative business meanings. Meaning is application/release/company/local-reference specific. Scenara accepts reviewed dictionaries and conservative view-derived proposals; unsupported transformed/nested projections remain unresolved. The fictional demo deliberately uses different meanings for the same position in Customer and Account.

The connected pilot supports scoped Oracle/PostgreSQL reads, reviewed relationships, selected XML masking, key/token policies, bounded dependency closure, encrypted durable results, explicit clone delivery and guarded same-key XML refresh/rewind. Target tables must already exist under the pilot contract. No automatic source writes, grants, schema creation or truncate/delete is authorized by discovery.

Fenced execution, snapshot staging recovery, read-back verification, reservations and uncertain-commit reconciliation provide bounded controls. Frozen-output recovery is not resumable source scanning. Identifier shape and XML equality are not evidence that Temenos transactions or COB work. T20–T24 require sanctioned dictionaries and per-build application/financial acceptance. See [gap register](../enterprise/TEMENOS_VALIDATA_GAP_REGISTER.md) and [connected workspace](../enterprise/TEMENOS_CONNECTED_WORKSPACE.md).

## 14. CDC, snapshots, virtualization and reservations

Logical TimeFlow storage uses content-addressed chunks, manifests and optional AES-GCM encryption; physical/container/ZFS paths have separate infrastructure prerequisites. Do not equate logical row chunks with storage-array block virtualization.

Implemented hardening includes restore preflight, content/hash/count checks, included-FK checks, compensation journals, dependency-aware deletion guards and PostgreSQL CDC durable buffer/checkpoint-before-ack behavior. Exact source snapshot/log alignment, globally fenced exactly-once target effects, every-engine atomic DDL recovery and complete per-consumer retention remain qualification/engineering gaps. Bookmarks only restore when physical artifacts and mappings exist; evidence-only bookmarks are not restorable.

Reservations are cooperative application controls with explicit scope, expiry/release and access checks, not a permanent DB lock against outside applications. Backups must preserve referenced snapshots and encryption keys. [Recovery boundaries](../enterprise/CDC_SNAPSHOT_RECOVERY_HARDENING_2026-09-09.md), [encrypted staging](../enterprise/ENCRYPTED_STAGING.md).

## 15. Security and governance design

| Layer | Implemented controls / client obligations |
|---|---|
| Identity and authorization | Backend permission/resource checks, owner-scoped resources, API-token lifecycle and configurable approvals. Password implementation uses salted PBKDF2-HMAC-SHA256 (160,000 iterations in current source). Reassess work factor and enterprise identity requirements during security review. |
| Isolation | Recommended deployment is one isolated client/tenant cell and control DB. Do not claim shared-table SaaS row-level multitenancy. |
| Secrets | Stable masking/capsule secrets, optional Vault integration, secret-free UI contracts. Replace all example/default credentials; protect service environment and mounted secrets. |
| Network | TLS ingress, private control DB, restricted management endpoint, approved outbound origins/hosts, bounded HTTP and DNS controls where implemented. Apply infrastructure egress controls as defense in depth. |
| Data at rest | Capsule/snapshot encryption paths and optional staging encryption; protect file volumes and database backups separately. Preserve old keys until controlled re-encryption/expiry is complete. |
| Execution | Explicit load modes and confirmation/approval gates; bounded generators and script helpers; imported documents/model text are untrusted inputs, not instructions to execute arbitrary code. |
| Evidence | Audit/lineage plus sanitized operational diagnostics. Do not put prompts, source rows, bind values, credentials or raw exceptions into diagnostic exports. |

Avoid claims of GDPR/PCI/SOC2/ISO compliance, mathematical anonymization, penetration-test success or vendor certification without independent evidence. Trusted script authors, privileged administrators and host operators remain sensitive trust boundaries. Assess dependency CVEs, SBOM/license obligations, uploaded-document parsers, formula injection, SSRF, access revocation, exported Python and native utilities before a client release.

Source: [`security/`](../../src/main/java/io/forgetdm/security), [trust readiness](../enterprise/TRUST_READINESS.md), [encrypted staging](../enterprise/ENCRYPTED_STAGING.md).

## 16. Persistent logging and developer diagnosis

V116 adds `diagnostic_run` and `diagnostic_event` in the metadata DB. `/run-diagnostics` provides module/severity/context filters, cursor paging, polling controls, developer detail and bounded JSON export. Independent diagnostic transactions survive a failed business transaction, but a database outage has no durable disk-spool fallback. Degraded writes are surfaced; counters are process-local.

Standard is default. Admin Debug/Trace is prospective, time-bounded (1–60 minutes), audited and expires without restart. It adds bounded application frames/checkpoint details, not raw per-record payload tracing. Events have a 45-day query window and scheduled bounded cleanup; physical deletion may lag. Other stores have independent retention: do not assume audit, receipts, loader evidence and recovery holds all expire at 45 days.

Current integrations cover major provisioning, generation, entity, API/agent, mainframe masking, virtualization and Temenos boundaries. Full nested-agent lineage, every CDC adapter, standalone file masking and all generator/transfer internals are not automatically instrumented. Diagnostics does not resume or repair an application job. [Detailed contract](../enterprise/PERSISTENT_RUN_DIAGNOSTICS.md).

## 17. Client prerequisites and responsibility split

| Area | Client supplies / approves | Scenara implementation team verifies |
|---|---|---|
| Infrastructure | Supported hosts/containers, DNS, TLS certificate, PostgreSQL service, persistent encrypted storage, network routes | Build/runtime versions, health probes, resource limits, volume permissions and repeatable deployment. |
| Identity | Named admins/operators/reviewers, service accounts, access/approval policy | Least-privilege roles, ownership, revocation and negative authorization tests. Enterprise SSO requirements need explicit fit-gap review. |
| Databases | Server versions, allowed schemas, accounts, read/write grants, approved target preparation | Connector lane, metadata visibility, type mappings, SQL/native-loader contract, cancellation and recovery. |
| Data governance | Authorized sample data, PII policy, retention, data residency, source classification | Reviewed mappings, masks/RI checks, artifact access and trace redaction. |
| AI/integrations | Approved providers/models, contractual data-sharing decision, API credentials and endpoint scopes | Allowlist/consent behavior, bounded requests, negative tests and real provider acceptance. |
| Application specialists | Business constraints, expected results, Temenos dictionaries/COB sign-off where applicable | Traceability, unresolved gaps, agreed acceptance scenarios and evidence. |
| Operations | Monitoring/backup owners, RPO/RTO, support escalation and incident response | Restore drill, runbooks, dependency review, upgrade rehearsal and handover. |

Sizing must be measured against selected rows, relationship fan-out, row width/LOBs, concurrency, artifact retention and native-loader staging. A developer JVM heap example is not a production sizing recommendation. Start with an agreed small representative benchmark, record CPU/heap/IO/DB load and rejection rates, then scale under controlled load. No universal TB/hour or node-count guarantee is given.

## 18. Build and start: reference procedure

Use a clean checkout, compatible JDK 21 or 25, Maven (3.9 recommended) and a Node/npm version satisfying the frontend package engine requirements. The examples below assume executables are on PATH; use full installation paths on Windows if required.

```powershell
# Backend: repository root
mvn clean verify
# Set FORGETDM_DB_URL / FORGETDM_DB_USER / FORGETDM_DB_PASS through your secret mechanism.
# Set private stable FORGETDM_MASKING_SECRET and FORGETDM_CAPSULE_SECRET.
java -jar .\target\forgetdm-1.0.0.jar

# Frontend: a separate terminal
cd frontend
npm ci
npm run build
npm run start
```

Default application port is 8088, management is 8090, Next.js is commonly 3000. The frontend proxies `/api` to `FORGETDM_API_BASE` (default `http://localhost:8088`); this is a server configuration value, not a browser API credential. Development `npm run dev` is not the production build command.

Copy `config/local.env.example.ps1` to the ignored `config/local.env.ps1` only for local development, replace every example value, inspect the file, and dot-source it in the **same PowerShell session** that starts Java. A signed-script/ExecutionPolicy error means variables were not loaded. Follow the organization's signing policy; do not globally weaken execution policy to bypass it. `Read-Host` stores what you type, not the text of the prompt. Never paste keys into chat or commit the local environment file.

Run the latest built JAR, not an older `target-data-spec/...` test build by accident. Back up metadata/artifacts first, apply/validate Flyway migrations, and check application health, authenticated login and a read-only connector. The local example uses metadata port 5433 while application defaults use 5432: choose the real service port explicitly. Connection refused means reachability/listener/configuration failed, not necessarily a masking defect.

Docker and Kubernetes/OpenShift examples exist in the repository. Treat them as deployment baselines requiring client secrets, ingress, storage, approved image versions and hardening—not turnkey production certification. Do not assume a backend image automatically serves the separately built Next.js UI.

## 19. Production configuration checklist

| Setting / control | Client decision |
|---|---|
| `FORGETDM_DB_URL`, `_USER`, `_PASS` | Private PostgreSQL control DB with TLS, backups and correct grants. |
| `FORGETDM_MASKING_SECRET`, `FORGETDM_CAPSULE_SECRET` | Strong stable secrets, secure injection, backup/recovery ownership; never retain shipped defaults. |
| `FORGETDM_STAGING_ENCRYPT` | Enable where TimeFlow staging is used; retain original key for encrypted content. |
| `FORGETDM_FILE_VAULT_ROOT` | Protected persistent volume, quotas, retention and backup policy. |
| `FORGETDM_COORDINATED_MANIFEST_DIR` | Persistent protected storage for restart-safe coordinated plans; align retention with retries. |
| `FORGETDM_REQUIREMENTS_HOSTED_AI_*` | Default deny unless approved; exact provider/model/origin allowlists plus user consent. |
| `FORGETDM_FLOW_AGENT_ADMIN_APPROVAL_REQUIRED` | Explicitly choose client governance; recommended true where admin maker/checker is required. |
| `FORGETDM_GOVERNANCE_REQUIRE_APPROVAL` | Review `prod-only` versus `always`; preserve unmasked-production-copy controls. |
| Management/OpenAPI exposure | Restrict 8090 and documentation endpoints to appropriate networks/roles. |
| Native loader/CDC/ZFS options | Enable only selected qualified lanes and install their separate prerequisites. |
| Logging and artifacts | 45-day diagnostics is not every-store retention; define receipts/audit/snapshots/legal holds separately. |

These are representative critical settings, not every tunable. Consult `application.yml`, environment reads in the relevant adapter and its engineering guide for the exact build. Legacy demo defaults are not suitable client secrets.

## 20. HA, backup, migration and incident recovery

Recommended enterprise topology is isolated tenant cells, stateless application replicas, shared PostgreSQL and correctly shared/persistent artifacts. Database-backed scheduler leases prevent selected duplicate schedules; in-process JDBC work does not migrate between pods. Validate every filesystem-dependent service under multi-replica deployment before enabling it.

Back up PostgreSQL, file vault/chunks/manifests, approved configurations and secret **references/versions**. Store actual secrets in the approved secret manager, separately from Git. A metadata-only backup cannot restore encrypted artifacts without their data and keys. A source-code ZIP contains neither saved client architectures nor historical runs.

Restore into an isolated network with production targets unreachable; use the recorded build, migrations and secret versions. Verify health, authentication, catalog visibility, audit integrity, artifacts and one safe synthetic output. Measure actual RPO/RTO. The HA runbook's example objectives are planning inputs, not an SLA. Reconcile interrupted/uncertain writes before retry, and preserve evidence under hold. [HA/DR runbook](../enterprise/HA_DR_RUNBOOK.md).

## 21. Demo installation and reproducibility

Portable demo templates/installers are part of the source; previously saved local demo records are in the runtime metadata DB and are not automatically present in a GitHub ZIP.

For the architecture/API demo, explicitly enable `FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true` in a demo backend, then use the authenticated installer or UI action. The installer prompts for the application password:

```powershell
python scripts/demo/setup-architecture-api-demo.py --username admin --agent
python scripts/demo/test-scenario-data.py --url http://localhost:8088 --username admin
```

The first installs owned demo definitions; inspect its flags before enabling any explicit run. The second exercises authenticated fictional JSON generation. Agent runs still require an approved provider configuration/key. Temenos demo fixtures are fictional and cannot certify a real T20–T24 installation. Keep demo installation disabled on client production instances unless specifically approved.

See [API demo](../enterprise/ARCHITECTURE_API_DEMO.md), [agent demo](../enterprise/ARCHITECTURE_AGENT_DEMO.md), [performance-agent demo](../enterprise/PERFORMANCE_AGENT_DEMO.md), [Temenos pilot](../enterprise/TEMENOS_CUSTOMER_ACCOUNT_PILOT.md).

## 22. Qualification and release acceptance

1. **Build:** immutable source revision, dependency lockfiles, JDK/Node versions, tests, SBOM/license scan, signed artifacts or recorded hashes.
2. **Security:** default-secret rejection/replacement, roles/resource isolation, token revocation, allowed endpoints, uploads/scripts, diagnostics redaction and hosted-AI consent.
3. **Connector:** real engine/version, typed metadata, restricted grants, source reads, target writes, load mode and native fallback.
4. **Data correctness:** mapping/defaults, nulls, PK/UK/FK, cross-table identity, privacy leakage, subsets/orphans, count semantics and business constraints.
5. **Failure injection:** network/DB/provider timeout, worker loss, cancel, partial commit, replay/idempotency, stale design and recovery holds.
6. **Scale:** representative fan-out/LOBs, concurrency, bounded memory, DB load, artifact/log volume and timeout budgets.
7. **Application acceptance:** functional tests and financial/COB validation where needed. Data-generation success is not application success.
8. **Operations:** restore drill, migration rehearsal, dashboards/alerts, support ownership, incident runbook and agreed limitations.

Record PASS/FAIL/NOT_TESTED per exact lane. Mocked browser tests verify UI contracts; H2 tests verify bounded logic; neither establishes live Oracle, hosted-model, native-loader or client application behavior. This documentation task does not assert a new full regression or production acceptance run.

## 23. Known gaps and roadmap priorities

Prioritize by risk rather than feature count: live connector qualification; broader failure/recovery evidence; target post-load cross-application validation; genuinely resumable large-volume Temenos reads; richer dictionary/association support; general concurrent agent/subgraph semantics and native connector acceptance; managed test-runner integration; all-path diagnostic instrumentation; comprehensive retention and key rotation; external security and operational readiness evidence.

Do not advertise every n8n/LangGraph concept, all GenRocket generators, Validata/Temenos application parity or Delphix recovery semantics. Existing focused implementations are useful precisely when their contract and remaining limits are explicit.

## 24. Source map and implementation handoff

| Concern | Repository location / engineering document |
|---|---|
| Build, runtime and dependencies | `pom.xml`, `frontend/package.json`, `frontend/package-lock.json`, `src/main/resources/application.yml` |
| Metadata/migrations | `src/main/resources/db/migration/`; use the actual migration set for the release |
| Authorization | `src/main/java/io/forgetdm/security/`, `vault/`, `audit/` |
| Masking/generation | `core/mask/`, `synthetic/`, `policy/`, `provision/`; [generator ledger](../enterprise/GENERATOR_COVERAGE.md) |
| Subsetting/architecture | `subset/`, `dataset/`, `businessentity/`, `ri/`; [cross-application design](../enterprise/CROSS_APPLICATION_EXTRACTION.md) |
| Requirements/AI/flows | `ai/`, `apiflow/`, `selfservicedata/`, `teststudio/` |
| Temenos/files/mainframe | `discovery/`, `unstructured/`, `copybook/`, `mainframe/` |
| Lifecycle/operations | `cdc/`, `virtualization/`, `reservation/`, `diagnostics/`, `dashboard/` |
| UI and automated evidence | `frontend/src/features/`, `frontend/e2e/`, `src/test/` |
| Client deployment | `Dockerfile`, `docker-compose.yml`, `deploy/`, `config/`, `scripts/demo/` |

The new source repository should include this specification, its PowerPoint and the deck generator. Exclude local credentials, database files/backups, logs, build outputs, dependencies and private customer data. Preserve migrations, source, tests, safe templates, fixtures and engineering documents. Provide saved-design migration separately when requested; do not confuse source publication with a database backup.
