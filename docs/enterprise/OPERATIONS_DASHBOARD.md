# Operations dashboard

The home page separates **Operations**, **Saved work**, and admin-only
**Diagnostics health**. The previous setup/readiness score and duplicate module
cards are removed. The dashboard never starts a run, approves a request, replays
a failed operation, or probes a customer database.

## Using it

- Click a status tile to filter activity; click it again or All activity to reset.
- Search by native run ID or module. Choose a searchable module and 24h/7/30/45-day
  window. Time filters use the last recorded update, not creation time.
- Inspect opens the exact operation's retained timeline, including runs outside
  the first diagnostics list page. Check engine recovery evidence before retrying.
- Live refresh runs every 10 seconds while the operations/health view is active;
  it can be paused. Failed refreshes hide counts instead of showing healthy zeros.
- Saved work loads only when opened, and only collections permitted to the user.
  Architectures and API/agent flows link to their exact saved design. DataScope
  and generation jobs link to their existing job libraries.

## Evidence contract and limits

`GET /api/diagnostics/overview?days=7&module=&q=&category=ALL&offset=0`
requires `audit.read`; non-admins additionally require module permissions and see
their own recorded operations only, matching Run Diagnostics. This deliberately
does not expand access to shared-resource history. Admins can see all records.
Saved designs continue to use their existing resource/ownership-checked APIs.

Counts cover the whole selected accessible window, not only the visible page
(25 operations). Server-side SQL uses bound parameters, literal search and a
repeatable-read snapshot. Latest event queries are bounded to that page. The API
is no-store; no developer exception details or raw data payloads are returned.

Each `(module, native_run_id)` is one recorded operation. Repeated events are not
counted as new runs. Parent entity plans and application jobs are distinct
operations; these counts are **not unique coordinated releases**. Entity streams
mix plan/table/application activity, so their successful events are not counted
as completed releases. Failed entity activity still needs attention. Provisioning
records use the owning job status, not a table's completion status.

Active states without evidence for 15 minutes become **Check status**, not FAILED.
Unknown states remain Other activity. A completed operation is not proof of
certification or a downloadable dataset. Diagnostics are last-observed evidence,
not worker heartbeats or authoritative recovery ledgers.

This dashboard only covers instrumented, retained diagnostics after V116 is
deployed. Historical engine rows and every pending approval are not backfilled.
The 45-day retention ceiling applies. The admin health tab reports store
readability and per-process failed diagnostic writes; it does not claim database,
worker, queue, snapshot, or storage health. Write-failure counters reset on restart.

## Not implemented in this iteration

Authoritative cross-engine run/delivery adapters, certified artifact download
aggregation, environment/project filters, cross-module reservations/approvals,
personal pins, worker/queue/storage health and snapshot-freshness aggregation need
their own permission-aware contracts. They are not represented by invented tiles.
Downloads, approvals and recovery remain in their owning modules.

## Deployment and verification

Deploy the backend containing V116 and the `/api/diagnostics/overview` endpoint,
alongside the frontend. An older backend produces an explicit unavailable state.
The local packaged artifact is `target-data-spec/diagnostics/forgetdm-1.0.0.jar`.

Focused tests: `DashboardOverviewTest`, `RunDiagnosticsTest`,
`ProvisioningTenancyTest`; frontend `dashboard-operations.spec.ts` uses mocked APIs
to verify filtering, exact links, unavailable states, permission gating and mobile
layout. Those browser tests do not certify production database connectivity.
