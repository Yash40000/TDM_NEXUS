# API Flow Studio: first executable REST milestone

The subsequent [visual graph and AI preparation milestone](API_FLOW_VISUAL_GRAPH_2026-09-09.md)
replaces the sequential editing UI with a manual canvas and adds graph execution. This document
retains the original REST milestone's scope and verification record.

This is an additive, bounded application-data orchestration milestone, not Broadway parity or
a general enterprise integration platform. It does not replace the existing entity execution
engine or silently upgrade simulated legacy flow nodes into executable operations.

## Product entry points

- `/flow-studio`: searchable saved flows, sequential steps, request/response mapping drawer,
  validation, publication, frozen run requests, explicit approval, live evidence and downloads.
- Entity Architecture links to Flow Studio with an optional entity ID. A linked published entity
  version is checked again before application calls. This is a governed association, not automatic
  translation of table relationships or column rules into API contracts.
- The existing Business Entity Flow Studio links to the new executable REST workspace.

## Executable contract

`GENERATE` runs a bounded sequence for each requested record. Scalar generators populate
`generated` values; HTTP response bodies populate `steps.<stepKey>` and can feed later request
paths, queries, bodies and assertions. A GET step can also obtain values from a remote generator.

`MINE` is read-only: its first GET uses explicit cursor pagination and a distinct business-key
path. Optional later GETs enrich/read back each selected record. Duplicate identities do not count
twice; inconsistent versions of a duplicate identity fail. A shortfall is not filled with invented
rows. Bounded pagination is not an API-wide consistent snapshot.

Bindings use `{{input.name}}`, `{{steps.customer.id}}`, `{{generated.name}}`, and
`{{run.id}}`. Generation also exposes `{{record.index}}` and `{{record.key}}`; mining exposes
the original record fields. A whole binding preserves its JSON type; embedding inside text
requires a non-null scalar. There is no script execution or expression evaluation.

Assertions compare a response field with a literal or earlier binding. `EQUALS` is the default;
`AT_OR_AFTER` compares ISO instants inclusively. HTTP status alone does not satisfy configured
business assertions. A schema-driven OpenAPI import/editor is not yet implemented.

## Saved live demos

The explicit **Install banking demos** action installs two owner-scoped published definitions.
It never approves or launches a run itself:

1. **Banking API demo - create linked customers, accounts and cards**: generate a name; POST a
   customer; pass the returned ID to account creation; pass both returned IDs to card creation;
   GET the card and assert its identity, relationships and status. Default UI count: three.
2. **Banking API demo - mine 50 failed cards**: GET existing failed cards since a frozen input
   timestamp using pages of 20; select distinct IDs; read each back and check status, relationships
   and creation date. Default UI count: 50.

The opt-in banking application is a real loopback HTTP server on port 18089, with a random
per-process bearer credential that is never returned by the catalog or logged. It uses only
the new `api_flow_demo_*` metadata tables. Seventy clearly fictional, linked fixtures are seeded
idempotently: 60 FAILED cards and 10 ACTIVE cards. Fixture dates do not silently change on restart.
Generation has a persistent safety ceiling of 10,000 records per entity. No PANs or real customers
are used. Records, idempotency receipts, definitions and completed runs survive backend restarts.

Enable the fixture in the backend's PowerShell environment before normal startup:

```powershell
$env:FORGETDM_API_FLOW_DEMO_ENABLED = 'true'
# Optional; default is 18089. The listener binds only 127.0.0.1.
$env:FORGETDM_API_FLOW_DEMO_PORT = '18089'
```

New metadata migrations: V105 for definitions, immutable version history and encrypted run state;
V106 for the isolated banking fixture. Neither migration modifies existing application tables.

## Security and failure contract

- Existing authentication remains mandatory. Design uses `datascope.manage`; run requests and
  launch require `provision.run`; generation additionally requires `synthetic.run`; approval
  requires `provision.approve`; data/evidence viewing and downloads require `provision.read`.
- Definitions/runs are owner/group scoped; editing is owner/admin only. Maker and checker differ,
  except explicit audited administrator approval. Publication is not execution approval.
- Each run freezes the definition, version, input values, count, connection configuration
  fingerprint and optional published entity version. Editing a flow does not rewrite that run.
- Request IDs prevent accidental duplicate run creation; run launch uses a database compare-and-set.
  The demo application also enforces persistent request-body-aware idempotency per endpoint.
- A request intent is persisted before each HTTP call. Checkpoints and outputs are encrypted with
  the existing capsule AES-GCM mechanism. Configure a strong deployment master secret; encryption
  is not a substitute for production key management.
- There is no automatic HTTP retry or resume of uncertain writes. A lost transport outcome or
  expired worker lease is explicit. Reconcile against the application before creating another run.
  Previously completed application operations are not rolled back when a later step fails.
- Evidence expires after 45 days; expired encrypted payloads are cleared while run metadata remains.
  JSON/CSV/XLSX downloads require completed validation. CSV formula prefixes are escaped and XLSX
  cells are written as strings rather than formulas. External raw responses are not shown in the
  timeline; explicit mapped output columns remain protected by normal data permissions.

## Deployment-managed external connections

External execution is administrator-only in this first milestone. Connections are an explicit
deployment allowlist, not arbitrary URLs supplied by an agent or tester:

```powershell
$env:FORGETDM_API_FLOW_CONNECTIONS = '[{"id":"bank-sit","label":"Bank SIT API","baseUrl":"https://bank-sit.example.test/api/v1","credentialRef":"FORGETDM_FLOW_SECRET_BANK_SIT","allowPrivate":false}]'
# Populate FORGETDM_FLOW_SECRET_BANK_SIT securely in the backend environment; do not paste it into a flow.
```

The optional secret reference accepts only the `FORGETDM_FLOW_SECRET_...` namespace. HTTPS is
required for external connections. Approved private-network endpoints require explicit
`allowPrivate:true`; loopback, link-local and metadata addresses remain blocked. The internal
fixture exemption is tied to the actual running demo instance, not a configurable flag supplied
by a client. DNS is pinned to the validated destination; redirects and automatic retries are off.

Bounds: two simultaneous flow workers, no queued execution lease; four HTTP exchanges; 20 seconds
per exchange; 10 minutes per run; 1–100 records, 1–12 sequential steps, at most 50 pagination pages;
256 KiB request and 1 MiB response. Exhausted capacity leaves an unlaunched request approved.

## Remaining scope

OpenAPI/WSDL imports, SOAP/XML, arbitrary branches/joins, callback/polling actors, automatic
compensation, safe resumable step replay, distributed target leases, a durable workflow-engine
integration, per-connection non-admin grants, environment promotion, and direct Self Service
agent selection/execution of these flows remain future work. Existing requirement guardrails
are unchanged. HTTP POST/PUT transport alone does not establish exactly-once business effects.

## Verification

Verified on 2026-09-09 in the canonical C: workspace:

- 144 selected backend tests passed, including real HTTP fixture creation/mining, pagination,
  identity linkage, approvals, tenancy, replay prevention, encryption, exports and transport limits.
- Five mocked browser tests passed (design/publication, approval/output, mining/search, read-only
  access, draft conflicts and uncertain outcomes). These do not prove live backend execution.
- The separate opt-in live browser test passed against normal frontend port 3000 and backend
  port 8088. It installed both definitions, requested and explicitly approved each run, launched
  real HTTP calls on the isolated port-18089 fixture, checked output/downloads and reloaded history.
- Frontend source and E2E TypeScript check passed using `tsconfig.codex-check.json`.
- Migrations V105/V106 applied successfully to the existing metadata database; readiness is UP.

Saved under the local admin account:

| Demo | Flow ID | Completed run ID | Verified result |
| --- | --- | --- | --- |
| Create linked customers, accounts and cards | `bd544335-c956-432e-befb-2d247b648bda` | `c476bf71-51cd-491e-bdf6-81f27acdd48b` | 3 records; 12 passed HTTP evidence events |
| Mine 50 failed cards | `1d5e8b03-3e90-477a-bc00-af38cd0ce849` | `4fb310bd-e58b-4189-aa9a-33a6835c9cbf` | 50 distinct cards; 53 passed HTTP evidence events |

Open `/flow-studio`, select a saved demo, then **Runs & output → Output preview** to inspect
records or download Excel, CSV or JSON. The mining run froze a last-seven-days cutoff and
verified each result against it. Those timestamps intentionally do not roll forward in old runs.

The repeatable test is `frontend/e2e/api-flow-live/banking-demo.spec.ts`, configured by
`frontend/playwright.api-flow-live.config.ts`. It requires `FORGETDM_RUN_LIVE_API_DEMO=true`
and local test-account credentials supplied in `FORGETDM_E2E_USERNAME` and
`FORGETDM_E2E_PASSWORD`; authentication traces are disabled. Each explicit rerun creates new
isolated demo records and retained runs. Live results are in
`frontend/test-results/api-flow-live/results.json`; screenshots are in its `artifacts` directory.

These are real HTTP integration tests against an isolated fixture, not qualification against
the user's real banking applications. SOAP/XML and the remaining scope above are not claimed
as implemented or tested.
