# Connected XML workspace: Oracle and PostgreSQL

Open **Temenos Masking → Connected workspace**. This is a bounded, real JDBC read-and-export workflow, with a separate opt-in installer for fictional demo data. It is not a certified Temenos T20–T24 masking product and does not modify existing application records.

## Installation and portable demo

The Java installer, fixtures, view DDL and screen ship with the project. No developer-side XML mapping changes are needed to add a supported table. The installer does **not** run automatically against registered databases during application startup.

1. Deploy the updated backend (including Flyway `V110__temenos_xml_workspace.sql`) and frontend.
2. Register an Oracle or PostgreSQL connection. Installation needs role **BOTH**, source access, `discovery.manage` and `datasource.manage`. Later extraction needs only source capability plus `discovery.manage`, `datasource.read`, and `provision.run`.
3. Use the search icon beside **Demo schema** to browse and refresh existing schemas. Choose a non-production schema. Oracle must authenticate as that schema's owner with CREATE TABLE / CREATE VIEW and suitable tablespace quota. PostgreSQL requires schema CREATE and table access. Forge does not grant privileges or create database users.
4. Expand **Install fictional database demo**, enter the schema and unused prefix such as `FTDM_DEMO_BANK`, confirm the write, and install.
5. This creates three tables and three views: `..._CUSTOMER`, `..._ACCOUNT`, `..._TXN` and their `_V` views. Oracle uses VARCHAR2 keys and XMLTYPE; PostgreSQL uses varchar keys and native XML. PostgreSQL physical table names are lowercase; the screen retains exact identifier case, including quoted view names.
6. The returned draft contains the separate fictional dictionary, reviewed-rule candidates and two relationships. Expand each table and **Inspect table & views**. Review all rules and relationships, check the review box and **Save reviewed workspace**.
7. **Extract & mask saved workspace**, inspect counts/traversal/XML, and download JSON containing record keys and masked XML. The source data is unchanged.

Existing objects are never dropped, replaced, truncated or reused by the installer. A repeated prefix is rejected. PostgreSQL DDL/seed data are transactional. Oracle DDL commits independently; a failed installation can leave partial demo objects. The error reports this; inspect the prefix before choosing a new one. Cleanup is an explicit DBA task, not automatic behavior.

## Real tables: no hardcoded backend dictionary

Add an XML table using exact schema/table/key/payload identifiers. The schema and physical-table search icons browse existing database objects; names retain exact case. The browser has loading, error, empty and refresh states, and still allows typing an exact identifier for inspection. Switching connections clears physical selections and inspection fingerprints. Inspection reads column metadata and visible direct view definitions; it never runs view functions. Choose a view if several are present, inspect again, then **Use view field mappings**. Imported fields default to PRESERVE and replace that table's field list. Unknown/ambiguous projections require manual dictionary input; no field meaning is guessed from `c1`, `c2`, etc.

Oracle supports the restricted EXTRACTVALUE / EXTRACT projection grammar described in [view mapping](TEMENOS_VIEW_MAPPING.md), plus direct `XMLTABLE('/row' PASSING alias.payload COLUMNS ... PATH 'cN')` proposals. Only direct selected XMLTABLE columns are mapped; namespaces, defaults, row expansion and arbitrary XQuery are not inferred. PostgreSQL supports exact scalar `(xpath('/row/cN[1]/text()', alias.payload))[1]::text` projections, including the deparser's text cast on the path. Unsupported SQL remains unresolved. Cross-schema/nested views, synonyms, namespaces and arbitrary expressions are not inferred.

Review the field name, exact selector, masking function, parameters and identity domain. Matching source values using the same function, parameters and domain mask consistently; this does not infer that differing values represent the same person. Supported standalone functions are shown in the searchable action picker; context-dependent scripts and multi-column functions are not exposed here.

### Identifier privacy

Existing definitions preserve physical record IDs by default, for backward compatibility. These IDs can be sensitive. **Mask linked identifiers** explicitly assigns TOKENIZE to physical IDs and all declared relationship endpoints, sharing one domain per connected key group. Review before saving. Each table's optional `recordKeyRule` describes `RECID` / `$RECID`; absent means PRESERVE. Matching endpoint policies are mandatory. Relationship/physical key tokens do not accept custom prefix or length parameters.

The exporter changes the physical ID in its output and the XML `row/@id` when present. A conflicting physical/XML ID fails, rather than guessing which is authoritative. It checks collisions within the selected identity domains, unique output IDs, preserved fields and relationships again after masking. No original-to-token crosswalk is exported. Tokens are 36 characters and do not preserve numeric formatting: this is not application-valid re-keying until the target/application contract is proven. There is no persistent cross-run collision registry. Data in other preserved fields is not automatically rewritten because it happens to resemble a key.

Every XML field occurrence encountered must be covered by an explicit mapping (including intentional PRESERVE fields). Unmapped elements fail extraction, so a view exposing only the first repeated occurrence cannot silently leave the others unreviewed. Only the root `id` and numeric field `m`/`s` attributes are accepted; richer structures require another profile. This structural coverage check does not prove the human-selected privacy classification is correct.

Each save creates an immutable owner-scoped definition in Forge's configuration database. Physical metadata/view fingerprints are checked at save and before/after extraction. Drift requires inspection and review again. No source payloads or downloaded results are stored in this profile table. Audit entries contain definition IDs and counts, not XML payloads. Changing the UI draft clears the previous run/download and requires saving again.

## Referential integrity and subsetting

Relationships inside XML are not ordinary relational foreign keys. Declare parent table/key and child table/reference explicitly. `RECID` is the virtual physical key; other fields reference reviewed XML selectors.

- **Q1** walks child → parent until all required ancestors are selected.
- **Q2** walks parent → dependent children and continues through further declared relationships.
- Selection runs to a fixed point across all included tables, then checks selected child references against selected parents.
- Disabling Q1 does not permit orphaned output. Missing/duplicate parent keys and required empty references fail closed. Ordered composite keys support 1–8 scalar components; partially empty composites fail. Optional wholly empty references remain optional. `EACH_VALUE` supports every repeated child value for a single-component key, with every required value resolved. Composite multivalue association alignment is not guessed.
- Self-references and cyclic graphs converge to a bounded fixed point and are checked before/after masking. Cyclic exports report `DEFERRED_LOAD_POLICY_REQUIRED`; the clone loader refuses them until a separately verified deferred-constraint strategy exists. A returned export order is not evidence of safe cyclic loading.
- Driver criteria support ALL, exact text EQUALS / NOT_EQUALS / IN / NOT_IN, missing/empty checks, decimal comparisons/ranges and ISO-date comparisons/ranges. Lists and range bounds use separate lines. No SQL or XPath is accepted as a criterion. Text IDs retain leading zeroes; numeric comparison is only used when explicitly selected. Missing fields do not satisfy NOT_EQUALS/NOT_IN. Invalid types fail clearly. The limit applies to driver records only; Q2 can add records outside that filter.
- Parent-first export order, per-table counts, validation evidence/warnings and plain-language traversal steps accompany the JSON. Preserved keys retain their original text, including leading zeroes. Masking is checked not to change declared PRESERVE fields or preserved relationship endpoints through overlapping selectors; tokenized endpoints are collision checked and validated again after masking.

Default demo: select one FAILED transaction; Q1 includes its account and customer; Q2 also includes the customer's other account and that account's transaction. Expected export: **1 customer, 2 accounts, 2 transactions**. With Q2 disabled on both relationships: **1 customer, 1 account, 1 transaction**.

## Boundaries

One source connection per workspace (multiple schemas/tables allowed), 1–10 tables, at most 30 relationships, 1–500 driver records, at most 1,000 **selected** records per table / 5,000 total and 16 million selected XML characters. JDBC now streams source tables and retains the selected closure, so tables larger than 1,000 records are allowed. Scans are capped at 200,000 row visits / 128 million XML characters across repeated traversal passes, with a two-minute scan budget and per-statement timeout. It remains a bounded consistent source transaction, not an indexed/pushed-down subset query or a durable production job. Unsupported XML encountered while scanning still fails closed, including unselected rows. Exceeding any limit rejects the entire extraction, never silently truncates relationship closure. XML parsing rejects DTD/XXE and oversized/deep documents.

Not implemented here: in-place write-back, application-format key remapping, cross-database joins, implicit/scalar-broadcast or nested multivalue associations, cyclic deferred loads, arbitrary SQL filters, indexed/resumable large-estate extraction, release-specific dictionary certification, application reconciliation or whole-record PII completeness. A scalar view can omit later occurrences; a reviewed subset of selectors does not establish full privacy coverage. Existing Entity Architecture definitions are not automatically imported into this XML workspace. See [Validata comparison and acceptance register](TEMENOS_VALIDATA_GAP_REGISTER.md) for remaining work and acceptance gates.

### Explicit aligned multivalue references (capability v4)

Choose **Match explicit multivalue / subvalue coordinates** in the relationship editor to save `childValueMode: "ALIGNED_MV"`. Configure ordered parent/child key components as usual. Each parent key component remains scalar. Each child component must have exactly the same set of explicit `m` and optional `s` coordinates. The reviewed dictionary establishes that these fields belong to an association; the application never infers that fact from tags alone.

For example, child XML `<c1 m='3'>B</c1><c1 m='1'>A</c1><c2 m='1'>001</c2><c2 m='3'>002</c2>` produces keys `(B,002)` and `(A,001)`, not a document-order zip or Cartesian product. With subvalues, `(m=1,s=2)` only joins the same coordinate on another component. Missing `s` is distinct from an explicit `s=0`. Numeric aliases such as `m='01'` and `m='1'` denote the same coordinate and duplicates are rejected.

Missing/duplicate coordinates, missing components, scalar RECID broadcasting and partially empty tuples fail closed. An entirely empty tuple may be skipped only for an optional relationship. Required associations must contain at least one complete tuple. Q1/Q2, streamed closure and post-mask RI use the same tuple implementation; masking must preserve all relationship coordinates. Implicit first occurrences, nested profiles and scalar-plus-repeated associations remain unsupported rather than guessed. Saved aligned definitions cannot run against older backends.

## Durable snapshots and clone delivery

With backend capability v3, a saved workspace exposes **Durable extract & clone delivery**. The original direct extract/download remains available. Durable extraction uses the same bounded, consistent read and validation engine; it stores only the completed masked result in authenticated encrypted chunks. The manifest includes immutable reviewed configuration and chunk digests. Preserved fields can still be sensitive, so the entire payload and filter configuration are encrypted at rest.

- Set a private stable `FORGETDM_CAPSULE_SECRET` of at least 32 characters in the backend environment. Keep it across restarts while snapshots are retained. Do not enter it in the browser or change existing secrets casually.
- A database-backed lease permits one active extraction across replicas. Progress, 100-record/size-bounded staging chunks, cancel and new-attempt retry are recorded. Cancellation suppresses output, but a started JDBC read may finish safely.
- **Not source resume:** failure during source extraction requires a new source snapshot. Capability v4 saves an authenticated encrypted checkpoint of the complete validated masked result before chunk staging. An interrupted staging attempt offers **Recover frozen output**, using a new audited attempt ID and the same frozen records, definition and source fingerprint, without calling the source reader. Partial page chunks are discarded and rebuilt from the checkpoint; this is not an incremental source cursor. A complete READY snapshot survives restarts and is reused for delivery without rereading the source.
- Staging recovery is explicit, owner/permission checked, and mutually exclusive with a fresh-source retry of the same failed attempt. Invalid ciphertext or a changed encryption secret blocks recovery. Cancellation removes that attempt's staging checkpoint. READY finalization removes its redundant checkpoint atomically. Failed checkpoints expire after the normal 45-day retention. Original source identity remains frozen even if its registration later changes; target delivery still rejects that drift. V114 adds encrypted staging columns; no application database schema is modified by this migration.
- Output is normally retained 45 days. LOADING/UNCERTAIN deliveries hold the encrypted snapshot beyond expiry until reconciled; deleting the evidence would make safe recovery impossible.
- Target plan checks are metadata-only. Clone loading is administrator-only; source and target must both have explicitly nonproduction environments. Production/unknown sources and nonadmin writes are blocked until provisioning approvals are integrated. Select an existing Oracle/Postgres target, schema/table/key/payload for every application. The server orders loads by the validated graph, independent of UI order. Identical source schema/table names are conservatively rejected even across registrations to prevent host-alias writes. Connection identity/version is captured in the encrypted extraction manifest and checked before/after reading and again before planning/loading; repointing a source invalidates delivery from that snapshot.
- Loading requires an explicit checkbox confirmation. The loader locks all mapped targets, repeats metadata/capacity checks, requires empty tables, inserts with text key bindings/native XML or LOB handling, then verifies counts, every key and canonical XML before one commit. No DDL, privilege changes, truncate/delete, update or automatic repair is issued.
- Unknown commit/rollback results become UNCERTAIN. **Reconcile target** reads and locks the exact frozen destination: exact output → COMMITTED; all tables empty → a separate explicit retry allowed; partial/extra/conflicting rows → still blocked. Another destination's empty tables cannot release an uncertain run. Per-execution control locks prevent concurrent load/reconcile.
- Reject enabled user triggers, missing unique text keys, unsupported/generated/hidden required columns and implicit extra-column computation. Key/XML target capacity and source separation are checked. This is a conservative clone loader, not the Temenos application loader.
- Oracle targets with enabled VPD policies are rejected using [Oracle's documented ALL_POLICIES metadata](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_POLICIES.html); PostgreSQL row-security targets are also rejected. Filtered row visibility must never be mistaken for an empty clone.

API prefixes (authenticated, owner-scoped, no-store):

* `/api/discovery/temenos/executions`: POST `{workspaceId}`, GET `?workspaceId=...`; GET `/{id}`, `/{id}/records?offset=0&limit=100` (limit max 200), `/{id}/download`; POST `/{id}/cancel`, `/{id}/retry` (fresh source), and v4 `/{id}/recover-staging` (frozen output, only `FAILED` / `STAGING_INTERRUPTED` before delivery).
* `/api/discovery/temenos/deliveries`: POST `{executionId,targetDataSourceId,tables:[{application,schema,table,key,payload}]}` for metadata preflight; GET `?executionId=...`; POST `/{id}/load` with `{confirmed:true}`; POST `/{id}/reconcile` (no row writes).

These endpoints exercise a single source and single target transaction. They do not promise atomicity across independent databases or Temenos application/COB certification.

## API

### Reserved clone lifecycle (capability v5)

After a durable clone delivery is COMMITTED, select that extraction and open **Reserved clones & bookmarks**. Name the environment and explicitly confirm whole-table reservation. Scenara reads back the target against the committed masked snapshot before recording its initial baseline. No new source read or target modification occurs during reservation or bookmarking.

* Reservations are owner-scoped, administrator-only and nonproduction-only. Repeated reservation of an occupied scope is rejected, including by the same user. Original clone insertion/reconciliation and lifecycle operations share scope locks across application instances. Identical case-normalized schema/table names conservatively conflict across connection registrations, even if those registrations refer to different databases. This avoids an alias-based bypass but can create false-positive conflicts.
* A reservation is a **Scenara control**, not a database lock held for the duration of a test. External applications can still modify the clone. Each bookmark verifies the current target; refresh/rewind compare exact keys/counts/canonical XML to the frozen before-state under target locks. External drift blocks writes rather than being overwritten.
* **Plan refresh** selects another completed extraction from the same immutable reviewed workspace. **Plan rewind** selects one of that clone's verified bookmarks. Both retain immutable before/after snapshot IDs. Different definitions, dictionary/policy changes, target configuration drift, or changed application/key sets are rejected. Metadata preflight alone does not write rows.
* Applying a plan requires a separate explicit confirmation. One serializable target transaction locks the mapped tables, rechecks metadata and the before-state, updates **only XML payloads**, and verifies the after-state before commit. Keys, additional columns and row membership are unchanged. There is no DELETE, TRUNCATE, DDL, automatic repair, application loader or CDC replay.
* An uncertain acknowledgement or interrupted APPLYING operation blocks new changes and release. **Reconcile frozen states** is read-only: exact after-state means COMMITTED; exact before-state permits a separate explicit retry; mixed/extra/drifted rows remain UNCERTAIN. No automatic rollback-to-baseline is attempted against externally changed data. Source-registration drift does not prevent read-only recovery, but reviewed target identity/metadata and current source permissions still apply.
* The initial baseline, bookmarks and planned before/after snapshots are pinned beyond normal 45-day expiry while the clone is reserved. Encryption secrets must remain stable. **Release reservation** removes these holds and the scope claim, **does not delete or modify target records**, and restores normal expiry. Released environments cannot execute their old plans. A retained bookmark is a masked XML snapshot, not a database backup or Temenos/COB certification.

Migration V115 adds configuration-database lifecycle/lock/hold tables. Authenticated endpoints under `/api/discovery/temenos/clones`:

* `GET ?workspaceId=...`, `GET /{id}`: owned environments and evidence.
* `POST {deliveryPlanId,name,confirmed:true}`: verify and reserve a committed clone.
* `POST /{id}/bookmarks {name}`: verify target and retain its current frozen snapshot.
* `POST /{id}/changes {executionId}` or `{bookmarkId}`: freeze a refresh or rewind plan; choose exactly one.
* `POST /{id}/changes/{operationId}/apply {confirmed:true}`: explicit guarded XML update.
* `POST /{id}/changes/{operationId}/reconcile {}`: read-only uncertain-state reconciliation.
* `POST /{id}/release {confirmed:true}`: release cooperative reservation/retention, leave data untouched.

Key-set-changing refresh, record-granular reservations, cross-database compensation and physical snapshot/CDC restoration remain outside this bounded contract.

### Workspace API

Prefix: `/api/discovery/temenos/workspaces`. Responses use `Cache-Control: no-store`.

- `GET /`: list current user's definitions.
- `GET /capabilities`: authenticated capability version. The UI blocks new key/typed-criteria configurations against an older backend rather than silently ignoring them.
- `POST /inspect`: `{dataSourceId, table}` → metadata fingerprint, views, field candidates and issues.
- `POST /install-demo`: `{dataSourceId, schema, prefix, confirmed:true}` → editable demo definition. Explicit database write.
- `POST /`: `{definition, reviewed:true}` → immutable saved definition.
- `POST /{id}/extract`: execute saved definition; read-only source transaction and masked JSON response.

## Verification and activation

Unit tests cover XML closure, keys, masking consistency, orphan rejection, bounds, view parsing and permissions. Browser tests mock APIs and are not Oracle evidence. An optional `TemenosConnectedDatabaseTest` runs the actual JDBC installer and extraction when `FORGE_TEMENOS_DEMO_TEST_URL`, `_USER`, `_PASSWORD`, `_SCHEMA`, and `_PREFIX` are supplied. It **creates and retains** the demo; use an unused prefix and disposable non-production schema.

Build into a directory that is not serving a running JAR, for example:

```powershell
mvn -Dforge.build.directory=target-data-spec/tafj-workspace package
```

Restart from the same environment that contains your existing database credentials and masking secret, using `target-data-spec/tafj-workspace/forgetdm-1.0.0.jar`. Do not invent new secrets or rebuild over an in-use Windows JAR. Oracle/Temenos client certification still requires a real installation and release-specific acceptance evidence.

The delivery-extension build verified on 2026-09-23 is `target-data-spec/temenos-delivery/forgetdm-1.0.0.jar` (137 backend tests, 12 mocked browser checks and TypeScript checking passed). V112/V113 are applied by the normal migration lifecycle on activation; back up the platform configuration database under your deployment procedure. Do not run a second backend over the current 8088 listener. Restart from its existing environment, preserving all datasource credentials and masking/encryption secrets.

The subsequent capability-v4 build at the same path adds V114, aligned associations and frozen staging recovery. Verification increased to **152 backend tests and 15 mocked browser checks**, with TypeScript and packaging passing. The user-facing services were not restarted by these checks; the old backend must be replaced from its existing credential-configured environment before v4 controls become available.

The latest capability-v5 lifecycle build is `target-data-spec/temenos-lifecycle/forgetdm-1.0.0.jar`, with V115 and **173 backend / 16 mocked browser checks** passing, plus TypeScript and packaging. Start this artifact from the original configured backend environment to enable **Reserved clones & bookmarks**. The checks did not restart the existing services or write to live application databases.
