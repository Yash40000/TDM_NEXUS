# Scenara — Intelligent Test Data & Automation

Current project repository: [Yash40000/TDM_NEXUS](https://github.com/Yash40000/TDM_NEXUS).
For the **latest code**, download [main.zip](https://github.com/Yash40000/TDM_NEXUS/archive/refs/heads/main.zip) while signed in with repository access. Build the backend and frontend on the destination laptop; this source archive does not contain local credentials, installed dependencies or a current database backup. Packaged Releases below may be older than `main`.
Download the [complete Nexus source + runnable banking demo ZIP from Releases](https://github.com/Yash40000/TDM_NEXUS/releases/latest). See [what the complete download contains and how to start it](docs/COMPLETE_BANKING_DOWNLOAD.md). Repository access is required because this repository is private.
For another Windows laptop, use Git LFS and the [portable workspace migration guide](docs/enterprise/PORTABLE_WORKSPACE_MIGRATION.md). A source ZIP alone does not restore saved architectures, flows or local demo databases; the encrypted state bundle also needs its separately transferred recovery key.

## Latest updates

- Company-name normalization: COMPANY rules now have an opt-in **Normalize common company suffixes** switch (`Ltd/Limited`, `Pvt Ltd/Private Limited`, `Inc/Incorporated`, etc.). Existing mappings remain unchanged unless enabled. Expanded Indian-name/company catalogues, optional connection schema scope, persistent terminal scan summaries, richer PII review workbooks and strict target text-length checks are included. See [client answers](docs/enterprise/TDM_PORTAL_CLIENT_ANSWERS.md) and [engineering verification](docs/enterprise/TDM_PORTAL_USAGE_REVIEW_2026-12-06.md).
- [Portable banking demo](demo/banking-lab/README.md): separate Meridian Bank and Nexus engine workbench, H2 source/QA data, seven generation/masking/hybrid journeys and just-in-time fixtures for API payloads and UI transactions. Includes a full-platform connector installer; the offline demo does not require the main platform database.
- [Continuous masked CDC sync](docs/enterprise/CDC_CONTINUOUS_MASKED_SYNC.md): PostgreSQL-to-PostgreSQL and the limited Oracle-to-Oracle route, with setup requirements, recovery behavior and validation limits.
- [PII Excel review](docs/enterprise/PII_OFFLINE_REVIEW.md): export findings for review and import reviewed decisions with validation.
- [Value-based PII discovery](docs/enterprise/DISCOVERY_VALUE_ONLY_AFTER_FIXES.md): detection improvements and evidence boundaries.
- [Unique and keyed generation](docs/enterprise/SYNTHETIC_UNIQUE_AND_KEYED_VALUES.md) and [test-only masking templates](docs/enterprise/TEST_ONLY_MASKING_SCRIPT_TEMPLATES.md).

Build and restart the backend after updating; migrations V136 and V137 add discovery-review and masked-sync storage, and V138 adds schema scope and terminal scan history. Rebuild the frontend for the new controls. Text overflow now fails with a target-column diagnostic instead of silently truncating masked output. Local credentials, build outputs and live database state are not included in the source ZIP. SSO remains planned, not implemented.

## Technical specification and client onboarding

- [Linux installation without the source repository](docs/INSTALL_LINUX.md) — runtime-only images, offline installation helper, HTTPS, backup and upgrade commands.
- [Private Linux release build](docs/BUILD_LINUX_RELEASE.md) — build the distributable privately; do not send the source ZIP to customers.

- [Technical slide deck](docs/client/SCENARA_TECHNICAL_SPECIFICATION.pptx) — 34 slides covering architecture, database adapters, masking/generation, AI, security, deployment and acceptance.
- [Detailed technical specification](docs/client/SCENARA_TECHNICAL_SPECIFICATION.md) — setup commands, configuration, evidence boundaries, source references and remaining qualification work.
- [Deck source](scripts/docs/build-technical-deck.cjs) — reproducible editable PowerPoint with detailed speaker notes. Install `pptxgenjs` in a separate build directory and set `NODE_PATH` to its `node_modules` before running it.

These documents describe source capabilities, not a production certification. Saved architectures, API/agent flows and run histories live in the metadata database. The private repository's encrypted portable snapshot includes this laptop's point-in-time local database state; its recovery key is held separately.

Scenara is the new product name for ForgeTDM. This is a branding change, not a data or configuration migration. Existing `FORGETDM_*` environment variables, `forgetdm` database/package/artifact names, API routes, authentication, browser storage keys, repository URLs and installation paths remain supported and unchanged. Existing saved jobs and historical records are not renamed. The legacy `Managed ForgeTDM artifact` receiver value remains valid for API compatibility.

A full-stack TDM tool synthesizing the best ideas from K2View (entity-based subsetting,
in-flight masking), CA TDM / Broadcom (deterministic seedlist masking, Find & Reserve),
IBM Optim (semantic coherence, compare/validate), GenRocket (intelligent synthetic
generators) and Delphix (self-service provisioning workflow) — in one Java 21 / Java 25 /
Spring Boot 3 application with a PostgreSQL config database and an embedded web console.

## Persistent run diagnostics

Open **Operations & governance → Run Diagnostics** for retained execution events,
searchable errors, developer details, bounded JSON exports and temporary per-run
Debug/Trace settings. The updated backend applies migration **V116**; operational
logs are retained for 45 days. See [coverage, permissions, limits and deployment](docs/enterprise/PERSISTENT_RUN_DIAGNOSTICS.md).

## Operations dashboard

The home page now separates live recorded operations, searchable saved work, and
admin diagnostics health. Click status tiles to filter runs and **Inspect** to
open the exact timeline. Failed or unavailable data is never presented as a healthy
zero. See [scope, permissions and deployment](docs/enterprise/OPERATIONS_DASHBOARD.md).

## Workspace navigation

Use **Find a page** or **Ctrl+K** to search page names and common tasks. Sidebar
groups collapse, stars pin favorites, and recent pages provide quick return links.
Canvas editors default to a compact desktop rail; expand it whenever needed.
Existing routes and permissions are preserved. See [navigation behavior and browser-local preferences](docs/enterprise/WORKSPACE_NAVIGATION.md).

## Test Studio

Open **Test Studio** (`/test-studio`) to import BDD feature files or propose test
cases from business requirements, review source-linked cases, save immutable
revisions and generate JSON fixtures through linked data specifications. A bundled
banking feature works without AI. UI, API, code, performance and other test objectives
are classified separately from execution: generated fixtures are not passed tests.
See [supported behavior, API, limits and verification](docs/enterprise/SCENARA_TEST_STUDIO.md).
The updated backend and Flyway migration V111 are required.

## Architecture-optional test data

**Self Service → Get test data** now compiles one reviewed request for generation, indexed existing data, captured-entity clone, or environment snapshot clone. Each run has a common durable receipt and one-use preview. Generated data supports JSON/CSV/XLSX download and optional approved API-flow, Kafka, HTTP, or Artemis JMS delivery. Only server-configured destinations are offered. See [data recipe and delivery design](docs/enterprise/DATA_RECIPE_AND_DELIVERY_DESIGN.md) for configuration and limits.

**Self Service → Data from test cases** supports reviewed case decomposition,
JSON Schema/OpenAPI import, reusable generation specifications and JSON downloads
without a source database or manually drawn Entity Architecture. Database metadata
discovery is an explicit API/UI opt-in. Optional application setup uses a separately
requested and approved published API flow; JSON generation never launches it.
A banking example and `scripts/demo/test-scenario-data.py` work without AI or Testsigma.
The rule editor and AI planner use Forge's shared generator catalog, with typed
parameters, repeatable execution and explicit restrictions for external lookups.
The shared catalog contains **181 entries**, including **51 vocabulary presets**
and four compatibility aliases. These are not 181 independent algorithms or a
claim of full GenRocket parity. The JSON workflow enables 179 shared entries plus
six scenario controls. See [generator coverage and remaining work](docs/enterprise/GENERATOR_COVERAGE.md).
See [setup, API integration and supported limits](docs/enterprise/SCENARIO_DATA_SERVICE.md).
An optional [DataConnect MCP server](integrations/tdm-nexus-mcp/README.md) exposes
reviewed synthetic specifications to local AI agents for discovery, preview,
bounded generation, result paging, and JSON/CSV/XLSX export. It uses a Nexus API
token and the same deterministic engine; it cannot load a database or run setup.
The [BDD agent adaptation](integrations/tdm-nexus-mcp/bdd-agent/README.md)
connects the supplied JavaScript/Bedrock scenario script to reviewed Nexus
designs over MCP, preserving its plan checks and output formatters.

**Self Service → Linked banking data** adds a reviewed customer/account/card/transaction
composition with durable ID allocation, nested JSON, ledger/relationship evidence,
automatically saved settings and exact snapshot replay. Fresh runs do not reuse keys
within the same Forge allocator. This does not check or load external targets.
See [banking workflow, API and collision boundaries](docs/enterprise/LINKED_BANKING_DATA.md).

## Coordinated cross-application extraction

A published Entity Architecture that spans several applications now extracts one set of business
entities: the root application selects its records once, their keys are pushed through the enabled
cross-application relationships into every linked application, and the per-application plans are
frozen before any job starts. Linked key columns share one masking salt, so masked keys still join
across systems. Unlinked applications, composite or crosswalk-translated cross-application keys, and
one-sided key masking are refused before anything runs. See
[behavior, limits and tests](docs/enterprise/CROSS_APPLICATION_EXTRACTION.md).

Subset planning at scale (frontier closure, catalog cache, session key tables, sealed key manifests)
and how to benchmark it: [SUBSET_SCALE.md](docs/enterprise/SUBSET_SCALE.md).

## Java runtime and source setup

Use JDK **21 or 25** with Maven 3.6.3+ (3.9 recommended). The compiler retains the
Java 17 bytecode floor, so building with JDK 25 does not require Java 25 at runtime.
Spring Boot is 3.5.16. See [Java compatibility](docs/JAVA_COMPATIBILITY.md) for test
coverage, driver versions and limitations. No preview features or Java 25-only APIs
are required. The separate Next.js frontend requires Node.js; Java does not replace it.

The source repository contains backend, frontend, migrations, templates, scripts and
documentation. It deliberately excludes credentials, local databases, `node_modules`,
compiled binaries and runtime logs. After downloading the source ZIP, run `npm ci` in
`frontend` and build the backend with `mvn package`; configure your own database and
secrets using the provided example configuration. Existing saved applications/runs
live in your metadata database and are not copied by downloading source code.

## Downloaded the ZIP but cannot see saved architectures or flows?

**The source ZIP is not a database backup.** Entity Architecture definitions, saved
API/agent flows, edits, approvals and run history are stored in the Scenara metadata
database. Downloading or building this repository does not copy another installation's
saved workspace, and the bundled demos are **not installed automatically**.

The repository includes portable demo templates, a fictional banking schema and
authenticated installers. Use the steps below to recreate these examples on a new
machine after completing normal backend/frontend and metadata-database setup.

### Install the bundled demos on a fresh installation

1. In the PowerShell window used to start the **backend**, set:

   ```powershell
   $env:FORGETDM_ARCHITECTURE_API_DEMO_ENABLED = "true"
   ```

   Then start the backend from that same window using your normal startup command.
   If it was already running, restart it with this flag. Setting the variable in a
   frontend or separate terminal does not change an already-running backend. For
   containers/services, set the variable in the backend container/service environment.

2. Start the frontend and sign in as an **administrator**. Use these installation
   buttons in the studio header:

   | Page and button | Saved examples created |
   |---|---|
   | API Flow Studio → **Architecture demo** | Published customer/account/card architecture, its fictional source connection, an API onboarding flow and a failed-card mining flow |
   | Agent Studio → **Agent architecture demo** | Architecture-discovery coordinator agent plus reusable failed/active-card extraction flows; reuses or installs the architecture/API demo |
   | Agent Studio → **Performance demo** | Published six-agent performance smoke-test workflow, including the bounded planner/reviewer loop |

3. Browse the resulting architecture under **Entity Architecture → Open entity
   application**. Open the API and agent examples through each studio's **Saved flows**.
   Install and browse with the same administrator account: demo definitions are owned
   by the installer, and the demo architecture is private by default.

To build a new workflow from a description and supporting documents (requirement notes,
OpenAPI, Swagger or Postman files), use **Design with AI** in either studio. See
[docs/enterprise/AI_FLOW_DESIGNER.md](docs/enterprise/AI_FLOW_DESIGNER.md).

**Command-line alternative:** from the extracted project root, with the backend
running and Python 3 installed, run:

```powershell
python scripts/demo/setup-architecture-api-demo.py --username admin --agent
```

The script prompts for your Scenara administrator password without displaying it.
Replace `admin` with your administrator username if different. The default backend
URL is `http://localhost:8088`; use `--url https://your-forgetdm-host` for a remote
installation. This command installs the architecture/API and architecture-agent
examples; install the performance example separately with **Performance demo**.

Installation saves/publishes demo definitions but does **not** launch data or AI runs.
No AI key is required to install them. To execute an agent, configure its model and
provide the required session key in **Run / Test**. Reinstalling preserves existing
edited demos instead of resetting them. The API setup script's optional `--run` flag
explicitly approves, executes and verifies the two fictional API examples; omit it
when you only want to install definitions.

### Bundled examples versus your exact saved workspace

These installers recreate the shipped examples, **not every architecture or flow
created on the original machine**. Exact saved versions, custom Retail Banking
architectures, mappings and prior runs require a separately planned metadata-database
migration or sanitized export/import. External PostgreSQL/Oracle application schemas,
business records, local demo database files and connection secrets are not in the ZIP.
Treat database backups as sensitive; do not commit them or API keys to GitHub.

For troubleshooting, check that the backend received the flag, you are signed in as
the installer administrator, and the frontend points to the intended backend/metadata
database. Demo IDs are allocated locally; do not reuse old machine-specific URLs.
An empty Saved flows list on a new database is not proof that source files are missing.

Detailed guides: [Architecture/API setup](docs/enterprise/ARCHITECTURE_API_DEMO.md),
[Architecture-discovery agent](docs/enterprise/ARCHITECTURE_AGENT_DEMO.md), and
[Performance agents and limits](docs/enterprise/PERFORMANCE_AGENT_DEMO.md).

```
 Discover PII  ->  Review & Approve  ->  Generate Policy  ->  Provision (mask-copy /
 subset-mask / synthetic)  ->  Validate (leak / format / RI)  ->  Reserve for testing
                                  ... all audited.
```

## Capability map

Detailed masking explanation: [How Masking Works in Scenara](docs/HOW_MASKING_WORKS.md).

| Capability | How Scenara does it |
|---|---|
| **PII discovery** | Dual-signal scan: column-name regex (60%) + sampled-value regex & Luhn analysis (40%) → confidence-scored review queue → one-click policy generation |
| **Masking** | Deterministic HMAC-SHA256 keyed on a project secret. Same input ⇒ same output across every table, DB, and run — with **zero shared state** (no XREF tables). Irreversible by construction. |
| Names | Seedlist substitution; FULL_NAME composes the same masked first/last as split columns |
| Email | Rebuilt from masked names + hash suffix @ reserved `.test` domains (never deliverable) |
| SSN | Keeps area number (first 3), regenerates group/serial with valid ranges (never 00/0000, never emits 666) |
| Credit card | Preserves BIN(6) + length + separators, regenerates middle, **repairs Luhn check digit** |
| DOB | Age-band preservation (eligibility logic keeps working) or deterministic date shift |
| Address/Geo | Street seedlists; **coherent city/state/zip triplets** (semantic integrity) |
| Phone | Format-preserving, **keeps country code** |
| Generic | FORMAT_PRESERVE (FPE-style), HASH_LOV, REDACT_KEEP_LAST4, FIXED, NULLIFY, SEQUENCE |
| **Subsetting** | Entity-based: driver table + optional WHERE filter + first-class row limit. FK-graph closure can be enabled for related rows, or disabled for simple driver-table samples. Keyless driver tables now produce a safe driver-only row-limited plan with warnings instead of a dead end. SQL-injection-guarded filters. |
| **Synthetic data** | 50+ categorized generators across person, location, finance, date/time, technical, business, and network data. Includes Luhn-valid cards, ABA-style routing numbers, account numbers, coherent row-indexed geo, API/network values, statuses, ranges, and seeded reproducibility. |
| **Provisioning** | Async job engine: MASK_COPY, SUBSET_MASK, SYNTHETIC_LOAD. Extract → mask in flight → batched inserts with live progress |
| **Reservation** | Find & Reserve: locks matching rows per tester with TTL + conflict prevention + scheduled expiry |
| **Validation** | Post-mask evidence: LEAK (masked == live source), FORMAT (Luhn/regex contracts), RI (consistent mapping across tables), DOMAIN (deliverable emails) → PASS/WARN/FAIL reports |
| **Virtualization** | Delphix-style logical TimeFlow engine: content-addressed storage pool (SHA-256 chunks, compression, optional AES-256-GCM encryption, dedup), incremental snapshots that store only changed blocks, TimeFlow lineage with branching, bookmarks, refresh/rewind, thin VDB provisioning into embedded H2 or real target DBs |
| **Audit** | Every consequential action recorded |

## Virtualization: the TimeFlow engine

Modeled on the Delphix architecture, one level up from the block device:

| Delphix concept | Scenara analog |
|---|---|
| Dedicated storage pool (ZFS) | `ChunkStore`: pool directory of SHA-256-addressed, compressed chunks with optional authenticated AES-256-GCM encryption |
| Backup/log ingestion per DB type | JDBC ingestion from any registered source (Postgres, Oracle, DB2, SQL Server, H2), rows streamed in PK order |
| Block/page-level indexing | Snapshot manifest: per-table ordered list of row-batch chunk hashes |
| Dedup + compression | Content addressing — identical row batches across snapshots are stored once; all chunks gzip'd |
| TimeFlow metadata store | `timeflows` + `virtual_snapshots` tables: dSource timeflows, per-VDB timeflows branched from a parent snapshot |
| Copy-on-write writable layer | VDB materialized from shared pool chunks into its own H2 file (or a real target DB); base chunks are immutable |
| Mount/export to target server | VDB auto-registered as a Scenara data source, usable by masking/subsetting/validation |
| Snapshots/bookmarks = metadata + changed blocks | Re-ingesting a VDB stores only chunks whose content changed; bookmark = named snapshot on the VDB timeflow |
| DB-specific recovery logic | Dialect-aware DDL type mapping + batched inserts on materialize (Postgres / Oracle / DB2 / SQL Server / H2) |

### Container CoW provider (true runtime thinness, PostgreSQL)

The CONTAINER provider steps outside the JVM and uses Docker's overlay2 layer store as
the copy-on-write storage pool:

| Delphix | Container provider |
|---|---|
| ZFS pool + TimeFlow | Docker image layers; each dSource snapshot builds `FROM` the previous one, copying only files that changed (computed by tree diff against the prior `pg_basebackup`) |
| Backup ingestion | `pg_basebackup` — exact physical datafiles: indexes, sequences, views, procedures, stats |
| Thin VDB, minutes, ~no space | `docker run` from the snapshot image — seconds at any size; reads come from shared image layers at runtime |
| Per-VDB writable layer | the container's overlay2 writable layer — holds only blocks the VDB changes |
| Bookmark = metadata + changed blocks | clean stop → `docker commit` → restart; the commit layer holds only changed files |
| Mount/export | published Postgres port, auto-registered as a Scenara data source |

Requirements: Docker Desktop/Engine running where Scenara runs; the Postgres source
must accept replication connections (`pg_hba.conf`: `host replication all <net> scram-sha-256`)
from a user with the `REPLICATION` role. CoW granularity is per file (Postgres segments
tables at 1 GB), so first-write copy-up is bounded at 1 GB per touched segment — the same
tradeoff postgres.ai's Database Lab accepts.

Still not Delphix: no continuous WAL shipping (snapshots are discrete), Postgres only,
and no point-in-time provisioning between snapshots.

### ZFS engine provider (real block-level storage pool — all five DB types)

The ZFS provider uses storage snapshots and clones; it is **not verified Delphix feature parity**.
Scenara is the management plane; a Linux **engine host** (reached over pinned-host-key
SSH, or local when Scenara runs on it) owns a real ZFS pool. PostgreSQL physical
execution is opt-in and experimental; see [PostgreSQL physical recovery](docs/enterprise/POSTGRES_PHYSICAL_VIRTUALIZATION.md)
for the current supported scope, safety changes, and acceptance requirements.

| Delphix | ZFS provider |
|---|---|
| Engine appliance + dedicated storage pool | Linux host with an OpenZFS pool (`tank/forgetdm`), driven over SSH |
| PostgreSQL backup ingestion | Full `pg_basebackup` into a new dataset, then `pg_verifybackup` before snapshotting. Native incremental network capture is not implemented. |
| TimeFlow snapshot = metadata + changed blocks | `zfs snapshot` — instant, block-level; per-snapshot delta reported from `written@prev` |
| Thin VDB, minutes, ~no space at any size | `zfs clone` — instant; the VDB's PostgreSQL container serves datafiles directly off the clone mountpoint; reads hit shared pool blocks |
| Per-VDB copy-on-write writable layer | the clone itself — ZFS block-level CoW |
| Bookmark | `zfs snapshot` on the clone |
| Rewind | branch: new `zfs clone` from the bookmark, new timeflow; earlier bookmarks all stay rewindable |
| Refresh | branch: new `zfs clone` from the chosen dSource snapshot, new timeflow |
| Compression / dedup | `compression=lz4` per dataset; pool-wide block dedup if you enable it |
| Mount/export | clone mounted into the VDB container; published Postgres port auto-registered as a data source |

**Supported databases in the ZFS provider**

| Kind | Snapshot mechanism | VDB container | Notes |
|---|---|---|---|
| `POSTGRES` | Full `pg_basebackup` → manifest/checksum/WAL verification → retained ZFS snapshot | `postgres:17` | Opt-in Linux PostgreSQL 17 lab; verified snapshot/bookmark recovery. Timestamp PITR and new LogSync are blocked. |
| `SQLSERVER` | `BACKUP DATABASE TO DISK` → RESTORE into ZFS → detach | `mcr.microsoft.com/mssql/server:2022-latest` | Backup mount required (see config) |
| `DB2` / `DB2UDB` | JDBC logical ingest → ChunkStore → marker on ZFS dataset | `icr.io/db2_community/db2` | Real DB2 LUW engine; ~5 min start-up |
| `DB2ZOS` | Same JDBC logical ingest as DB2 LUW | `icr.io/db2_community/db2` | VDB runs on DB2 LUW (cross-platform for dev/test) |
| `ORACLE` | JDBC logical ingest → ChunkStore → marker on ZFS dataset | `gvenzl/oracle-free:23-slim` | Oracle Free 23c; health-check based readiness |

**Logical snapshot** (DB2 / DB2 z/OS / Oracle): all rows are streamed from the source
via JDBC into the central ChunkStore (SHA-256 dedup + gzip). A tiny marker file in the
ZFS dataset records the dialect and manifest hash. ZFS snapshot of the marker file is
instant. VDB provisioning clones the dataset, starts the appropriate DB container, and
materialises the data via JDBC — VDB writes land in the container's storage on the ZFS
clone (ZFS block-level CoW). Advantage over the POOL provider: real DB engine in the
VDB, instant ZFS thin clones, ZFS block compression.

**Engine host setup** (Ubuntu 22.04+, e.g. a Hyper-V/Multipass VM or any Linux box):

```bash
sudo apt install -y openzfs-zfsutils docker.io rsync
# dedicate a disk (or a file for testing):
sudo truncate -s 50G /var/lib/forgetdm-pool.img
sudo zpool create tank /var/lib/forgetdm-pool.img
sudo zfs create -o compression=lz4 tank/forgetdm
```

Then key-based SSH from the Scenara machine (`ssh-copy-id root@engine-host`) and configure:

```yaml
forgetdm:
  virtualization:
    zfs:
      host: engine-host          # empty = Scenara runs on the engine itself
      ssh-user: root
      pool: tank/forgetdm
      localhost-alias: 192.168.1.50   # this machine's address as the engine sees it
```

(env vars: `FORGETDM_ZFS_HOST`, `FORGETDM_ZFS_SSH_USER`, `FORGETDM_ZFS_POOL`,
`FORGETDM_ZFS_LOCALHOST_ALIAS`)

DB2 and Oracle images are pulled on demand by the engine host's Docker daemon. Override if
needed:
```yaml
forgetdm:
  virtualization:
    zfs:
      db2-image: icr.io/db2_community/db2:11.5.9.0  # FORGETDM_ZFS_DB2_IMAGE
      db2-instance-password: Forgetdm!Str0ng1        # FORGETDM_ZFS_DB2_INSTANCE_PASSWORD
      oracle-image: gvenzl/oracle-free:23-slim        # FORGETDM_ZFS_ORACLE_IMAGE
      oracle-sys-password: Forgetdm1Oracle            # FORGETDM_ZFS_ORACLE_SYS_PASSWORD
```

**DB2 VDB prerequisites** — the engine host must be able to pull from `icr.io` (IBM
Container Registry; free for DB2 Community Edition). DB2 containers require `--privileged`
and take 3–5 minutes to complete database initialisation. Once started, they're re-used
across restarts. DB2 z/OS sources (`DB2ZOS`) provision into the same DB2 LUW container,
which is suitable for dev/test cross-platform usage.

**Oracle VDB prerequisites** — `gvenzl/oracle-free` is an Oracle-approved free tier image.
Scenara uses Oracle Free 23c (XE-compatible). The container signals readiness via Docker
health check. Connect as `system/<oracle-sys-password>` to the VDB.

PostgreSQL refresh/rewind stage a separate candidate, verify SQL recovery and cluster
identity, then switch the endpoint while retaining the previous stopped container and
dataset. An uncertain operation is fenced for operator review, not automatically retried.
Retention is not a promise that every historical image is recoverable forever.

#### LogSync — continuous WAL streaming (Postgres + ZFS)

New LogSync receivers and timestamp PITR are blocked until archive identity, timeline
and recovery coverage are verified. These endpoints remain available to inspect and
stop a previously configured receiver; `/enable` now refuses safely:

```
POST /api/virtualization/datasources/{id}/logsync/enable
GET  /api/virtualization/datasources/{id}/logsync
POST /api/virtualization/datasources/{id}/logsync/disable
```

Physical capture still needs replication connectivity and source permissions, using
SCRAM authentication and an allowlisted engine address. A running receiver alone is
not proof that a requested timestamp can be recovered. Use a verified snapshot/bookmark.

#### NFS export + target environments

**PostgreSQL physical recovery currently rejects remote NFS environments.** The legacy
setup below is not a qualified PostgreSQL configuration; do not enable unrestricted NFS
exports for the new adapter.

Register SSH-reachable Linux hosts where VDB containers should run instead of on the
engine:

```
GET    /api/virtualization/environments
POST   /api/virtualization/environments   {"name":"qa-host","host":"192.168.1.50","sshUser":"root","sshPort":22,"mountBase":"/mnt/forgetdm"}
DELETE /api/virtualization/environments/{id}
```

**Target host prerequisites:**
```bash
sudo apt install -y nfs-common docker.io
```
Engine host must export via `zfs set sharenfs='rw,no_root_squash,insecure'` (done
automatically at provision time). Add `environmentId` to the provision request to land
the VDB on that host.

#### SQL Server on the ZFS engine

Supported for ZFS provider when the source is a SQL Server instance. Scenara:
1. Issues `BACKUP DATABASE ... TO DISK` via JDBC (file lands in `mssqlSourceBackupDir`).
2. An ephemeral mssql container on the engine restores it into the dSource ZFS dataset.
3. `sp_detach_db` leaves the `.mdf`/`.ldf` files on ZFS.
4. Snapshots and clones work identically to Postgres.
5. VDB provisioning does `CREATE DATABASE ... FOR ATTACH` against the clone datafiles.

Configure the backup share path:
```yaml
forgetdm:
  virtualization:
    zfs:
      mssql-source-backup-dir: /var/opt/mssql/backup   # path on the SQL Server host
      mssql-backup-mount: /mnt/mssql-backup             # same dir as engine sees it (NFS/CIFS)
      mssql-image: mcr.microsoft.com/mssql/server:2022-latest
```

#### Delete operations

Delete VDBs and snapshots safely from the UI or API:

```
DELETE /api/virtualization/vdbs/{id}       # destroys container/clone + deregisters datasource
DELETE /api/virtualization/snapshots/{id}  # refused if any VDB depends on it
```

ZFS VDB delete destroys all branch clones. Snapshot delete refuses if another VDB is
at or branched from that snapshot. POOL snapshots share chunks — the chunk store is
not modified; only the manifest record is removed.

## Quick start (zero-install demo, H2 config DB)

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=demo
# open http://localhost:8088
```
(Uses an in-memory H2 config DB so you can explore the console instantly. Register any
reachable JDBC databases as sources/targets.)

## Supported source/target databases

| Kind | Driver (bundled) | JDBC URL example |
|---|---|---|
| `POSTGRES` | org.postgresql | `jdbc:postgresql://host:5432/db` |
| `H2` | com.h2database | `jdbc:h2:file:/path/to/db` |
| `DB2` / `DB2UDB` | com.ibm.db2 jcc (type 4, LUW + z/OS) | `jdbc:db2://host:50000/db` |
| `ORACLE` | ojdbc11 | `jdbc:oracle:thin:@//host:1521/service` |
| `SQLSERVER` | mssql-jdbc | `jdbc:sqlserver://host:1433;databaseName=db;encrypt=false` |
| `GENERIC` | any driver on the classpath | dialect inferred from the URL |

Identifier quoting, system-schema filtering, and TRUNCATE semantics are dialect-aware
(`SqlDialect`); everything else uses portable JDBC (metadata, `setMaxRows`, batched
prepared statements).

## Full stack with Docker (recommended)

```bash
docker compose up --build
# open http://localhost:8088
```
This starts: Scenara (8088) + its Postgres config DB (5432) + a demo **source** bank DB
with realistic PII (5433) + an empty **target** QA DB (5434).

### 5-minute demo walkthrough
1. **Data Sources** → register both demo DBs:
   - `bank-demo` · SOURCE · `jdbc:postgresql://bank-demo:5432/bankdemo` · demo / demo
     (use `jdbc:postgresql://localhost:5433/bankdemo` if running Scenara outside Docker)
   - `bank-qa` · TARGET · `jdbc:postgresql://bank-qa:5432/bankqa` · demo / demo
     (or `localhost:5434` outside Docker)
   Click **Test** on each.
2. **PII Discovery** → select `bank-demo` → **Scan for PII**. Watch it find ssn, email,
   card_number, dob, names, address… with confidence bars. **Approve** the findings.
3. Enter a policy name → **Generate Policy from Approved**.
4. **Provisioning Jobs** → MASK_COPY, source `bank-demo`, target `bank-qa`, pick the policy,
   tables blank (= all) → **Launch**. Status flips PENDING → RUNNING → COMPLETED.
5. **Validation** → source `bank-demo`, target `bank-qa`, the policy → **Run Validation** →
   expect **PASS** with leak/format/RI checks documented.
6. **Masking Studio** → try `123-45-6789` with SSN, `4111 1111 1111 1111` with CREDIT_CARD —
   note BIN/area preservation and re-run determinism.
7. **Subsetting** → driver `customers`, optional filter `state = 'TX'`, row limit `1000`,
   and related-row toggle → **Plan Subset** → see warnings, load order, closure counts,
   or a simple driver-only row-limited slice; execute via a SUBSET_MASK job.
8. **Find & Reserve** → table `customers`, criteria `vip = true`, count 2 → reserve; try
   reserving again to see conflict prevention.

## Running against your own databases
Any JDBC-reachable PostgreSQL works out of the box (drivers for Postgres + H2 ship in the
jar; add other vendors' drivers to the pom as needed). Targets must contain the destination
tables (provisioning copies data, not DDL).

## Configuration
For a packaged Windows backend, use the [portable local setup and startup guide](docs/enterprise/WINDOWS_RUNTIME_SETUP.md). It asks for the original stable secrets on each machine and keeps them out of Git.

For the QA Find & fill workflow, see the [self-service setup and verification guide](docs/enterprise/SELF_SERVICE_FIND_FILL.md). Its optional QA snapshot is manually refreshed, bounded, and rechecks selected rows live before a reservation or an approved adjustment.

| Env var | Default | Purpose |
|---|---|---|
| `FORGETDM_DB_URL` | `jdbc:postgresql://localhost:5432/forgetdm` | Config DB |
| `FORGETDM_DB_USER` / `FORGETDM_DB_PASS` | `forgetdm` | Config DB credentials |
| `FORGETDM_MASKING_SECRET` | `change-me-in-production` | **The determinism key.** Same secret ⇒ same masked values forever. Rotating it re-keys every masked output. Guard it like a password. |
| `FORGETDM_CAPSULE_SECRET` | masking secret | Encrypts stored capsule fragments; preserve it across restarts and migrations. |

## Temenos Oracle correctness pilot

Open **Discover & Protect → Temenos Masking** (`/temenos-masking`) for a fictional Customer/Account masking pilot and read-only Oracle metadata inspection. This is not a certified TAFJ installation or a database write-back feature. See [pilot usage, safety boundaries and remaining acceptance gates](docs/enterprise/TEMENOS_CUSTOMER_ACCOUNT_PILOT.md).

The **Connected workspace** tab adds opt-in Oracle/PostgreSQL demo installation (three fictional XML tables and views), reviewable dictionary mappings, saved definitions, Q1/Q2 multi-table subsetting, orphan checks and masked JSON export. Extraction never updates source records. See [connected demo setup, usage and supported limits](docs/enterprise/TEMENOS_CONNECTED_WORKSPACE.md).

## Tests
```bash
mvn test
```
Covers: masking determinism & normalization, SSN/CCN/email/DOB/geo/phone contracts,
secret rotation, Luhn validity of generated cards, generator bounds & reproducibility,
subset topological ordering, filter injection guard.

## Architecture
- `io.forgetdm.core.*` — **pure-Java engines** (masking, synth, Luhn, HMAC determinism,
  PII patterns). Zero framework dependencies: portable, unit-testable, reusable in Spark/CLI.
- `io.forgetdm.{datasource,discovery,policy,subset,provision,reservation,validation,audit}` —
  Spring services + REST controllers over the engines, JPA persistence to the config DB
  (Flyway-migrated schema in `db/migration/V1__init.sql`).
- `resources/static` — dependency-free single-page console (vanilla JS), served from the jar.

### Key design decisions
- **Keyed-HMAC determinism instead of XREF tables**: referential integrity across tables and
  databases without shared mutable state → stateless, horizontally scalable masking.
- **Canonical salts for identity functions** (`ssn`, `ccn`, `name.first`, `geo`, …): the same
  person masks identically everywhere; non-identity columns stay column-scoped to avoid
  accidental collisions.
- **Masking ≠ encryption**: there is intentionally no decrypt path.
- Identifier whitelisting (`[A-Za-z0-9_]+`) + filter guards on every dynamic SQL surface.

## Production hardening checklist (next milestones)
Authentication/RBAC (Spring Security + OIDC), encrypted credential storage (Vault),
target schema auto-DDL, additional locale seedpacks, CDC-based incremental refresh,
coverage analysis, re-identification risk scoring, REST hooks for CI pipelines.
