# Portable Entity Architecture + API demo

For agent-driven architecture discovery and multiple saved extracts, see [Architecture agent demo](ARCHITECTURE_AGENT_DEMO.md) or add `--agent` to the setup command.

This opt-in demo ships in the application JAR. It requires no external business database,
Groq key, internet API or hard-coded entity IDs. Normal ForgeTDM platform setup (metadata
database, administrator account and encryption configuration) is still required.

## Setup on a new machine

1. Build the current backend and frontend using the repository's normal setup instructions.
2. Set `FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true` in the **backend process** environment
   before starting it. In PowerShell: `$env:FORGETDM_ARCHITECTURE_API_DEMO_ENABLED = 'true'`.
   In Bash: `export FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true`.
3. Sign in as an administrator. Open **API Flow Studio → Architecture demo**.
   This explicitly creates a read-only source connection, publishes one architecture,
   and publishes two API workflows linked to it. Existing edited objects are preserved.
4. Alternatively, from the repository root run:

   ```text
   python scripts/demo/setup-architecture-api-demo.py --username admin
   ```

   To explicitly approve, launch, verify and download both examples:

   ```text
   python scripts/demo/setup-architecture-api-demo.py --username admin --run
   ```

   The password is prompted without echo; automation may pass the process-only
   `FORGETDM_DEMO_ADMIN_PASSWORD` environment variable. Never commit it.

The installer resolves local IDs and works with the authenticated admin's ownership.
Repeated setup does not overwrite edited architectures, flows or connections. The run
script uses stable request IDs, so rerunning it retrieves the same completed demo runs
instead of repeating API writes. For a new run, use Run/Test in the UI.

## What to demonstrate

**Architecture:** `API Banking - Customer Account Card - demo <installer user id>`.
Three real tables with customer/account/card foreign keys, browsable on the architecture
canvas. A dedicated embedded H2 database stores exactly the records served by the API;
this is not an unrelated architecture diagram attached to a fixture response.

**Onboarding:** `Architecture API demo - onboard linked banking customers`.
Choose 3 records → create customer → pass returned customer ID into account creation →
pass returned account/customer IDs into card creation → GET card → assert linked IDs and
status → output. The saved generated records remain in the demo database.

**Mining:** `Architecture API demo - find 50 failed cards`.
Choose 50 records → paginated GET filtered by `status` and `since` → GET each distinct
card → assert IDs, status and date → output. There are 60 seeded failed cards and 10
active cards. The saved fixture date boundary is deliberately broad (2020-01-01) so an
older installation still works. For a real “last seven days” exercise, override `since`
at run time; an aged fixture may honestly produce SHORTFALL. No fake count padding.

In **Runs & output**, inspect step responses/assertions and download CSV, JSON or Excel.
Use **Fit workflow canvas** (the bottom-right focus icon) to see the full API chain;
opening a flow initially prioritizes readable node labels over a zoomed-out overview.
The CLI also saves those files and a manifest under `target-demo-evidence/architecture-api`.
Execution evidence follows the platform's existing 45-day retention; definitions and
fictional business records persist independently. The CLI is not a retention bypass.

## Boundary and safety

- Linking an architecture freezes governed context/version; it does **not** silently
  turn database tables into API endpoints or execute a database extraction. The HTTP
  steps perform this demo's reads/writes against an API backed by those same tables.
- No production databases, existing application schemas, external services or AI models
  are involved. Only explicit demo runs create additional fictional business records.
- The demo HTTP server binds loopback only, uses a per-process token and bounded workers.
  It is not a public service. API workflows retain normal approval rules.
- The registered datasource is SOURCE-only and its database user has SELECT on only the
  three business tables, not the idempotency ledger or ForgeTDM metadata. Its documented
  fixture password has no authority outside this isolated demo database.
- Default database file: `./data/architecture-api-demo/bank.mv.db`, ignored by Git.
  Set `FORGETDM_ARCHITECTURE_API_DEMO_PATH` to a stable persistent path in containers.
  Start from the same working directory on restart. Each backend instance needs its own
  database path; this fixture is not designed for multi-replica/shared-filesystem use.
- Default loopback port: 18091; override `FORGETDM_ARCHITECTURE_API_DEMO_PORT` if occupied.
  Keep it stable during a requested run, as connection fingerprints are frozen at approval.
- Source ZIPs contain the installer/schema/flow templates, not your local database or
  live sessions. Fresh machines recreate demo fixtures through these setup steps.

To disable, restart without the demo-enabled flag. Saved definitions remain, but demo
execution is unavailable until re-enabled. Setup does not automatically start real runs.

## Verified on 2026-09-13

- 82 focused backend tests passed across the new bank/installer and existing banking API,
  connection catalog and flow runtime suites. Packaged with Java 21.
- Frontend TypeScript check and the mocked installer-button browser test passed.
- Both real saved workflows completed (3 onboarding records; 50 distinct failed cards),
  with CSV, JSON and XLSX downloaded and checked by the setup script.
- Running setup again returned the same entity, flow and run IDs; no extra API writes.
- Authenticated live-browser smoke test passed for both flow canvases and the published
  three-table architecture (including its application and governed-entity nodes), with
  no uncaught browser errors.
- The isolated database test confirmed actual API-created records are queryable through
  the registered reader credentials, writes/ledger access are denied, and restart preserves
  the data. This is local single-instance verification, not a claim of every deployment
  topology or database vendor being tested.
