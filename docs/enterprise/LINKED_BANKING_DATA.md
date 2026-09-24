# Linked banking generation and exact replay

Open **Self Service → Linked banking data**. This is the first versioned business
composition, not a general-purpose replacement for Entity Architecture. It needs
the Forge configuration database, but no source database, AI provider or API key.

## What it delivers

- 1–1,000 customers per run, each with 1–3 accounts, 1–2 cards per account and
  1–20 transactions per account; at most 30,000 total linked records.
- Defaults: 1,000 customers, 2,000 accounts, 2,000 cards and 8,000 transactions.
- Nested JSON with explicit parent IDs, cardholder/customer consistency, ordered
  dates, Luhn-valid synthetic card numbers and reconciled ledger balances.
- Fresh runs reserve disjoint IDs and PAN positions in a durable installation-wide
  allocator, even when different users/seeds/fan-out configurations are used.
- Exact repeat downloads read the immutable saved snapshot, not a new generation.
  SHA-256 is verified by the server and by the UI before a file is downloaded.
- Every successful run saves its settings. Select a saved dataset and choose
  **Reuse settings for new records** to allocate a new non-overlapping range.

This is **JSON only**. It does not insert into an external database, create application
accounts, submit cards to payment networks or demonstrate actual application behavior.

## Banking rules in version banking-v1

All customers, accounts and cards are ACTIVE. The optional user seed controls
non-key values; customer names use the shared Forge name generators. Opening
balances are 1,000–5,000 units, all monetary values use two decimal places, and
currency is selected from USD/GBP/EUR/INR/AED/QAR/CAD/AUD. These are illustrative
business rules, not legal, regulatory, credit-risk or accounting-system certification.

Customer creation precedes account opening, account opening precedes card issuance,
and transactions occur after issuance and no later than the frozen reference date.
Transactions alternate according to a documented deterministic pattern: every third
allocated transaction is a credit (also credit when balance is zero); a transaction
is FAILED when its account ordinal plus zero-based transaction position is divisible
by five. Other transactions are POSTED. Small runs need not have exactly 20% failures.
Failed transactions leave balances unchanged. Posted debits cannot overdraw the
account. Closing balance equals opening balance plus posted credits minus posted debits.

A separate verification pass checks uniqueness, parent/child references, cardinality,
PAN checksums, date order and every running/closing balance before persistence. The
receipt shows that evidence and one customer preview; the download contains all data.

## Durability, replay and collision boundaries

Migration `V109__linked_banking_data.sql` adds:

- `banking_data_allocator`: a single row locked with `SELECT ... FOR UPDATE`.
- `banking_data_run`: owner-scoped immutable snapshots, configuration, request
  fingerprint, allocation boundaries, seed, timestamp and output checksum.

The allocation increment and run snapshot commit in one database transaction.
Failure rolls both back. Two server instances requesting the same owner/request key
return the same run rather than allocating twice. Reusing that key with different
inputs returns conflict. A request whose response is lost must retain the same key.
The UI stores pending inputs/key in owner-specific browser-tab session storage before
sending; they survive refresh and stay frozen until confirmation. No API secrets
are stored there. Closing the tab clears browser retry state; find the saved run in
history before intentionally requesting another dataset.

Fixed maximum child strides prevent changing fan-out from reusing child keys:
3 account slots/customer, 2 card slots/account, 20 transaction slots/account. PAN
generation uses a fixed allocator namespace seed and the allocated card ordinal,
not a reshuffled user seed. Customer ordinal space is capped at one billion.

**The uniqueness guarantee is scoped to this allocator and its durable history.**
Names, statuses, dates and amounts can legitimately repeat. Existing external targets
are not inspected. Identifiers are namespaced strings and might require physical
column mapping/type/length changes before application loading. Restoring an older
Forge configuration database rewinds allocation state; coordinate restoration and
target reconciliation before appending. Independent copied installations are not
coordinated. No global uniqueness or external-insert safety is claimed.

Saved snapshots are retained in the configuration database; no automatic expiry is
introduced here. Back up the allocator and runs together. Storage/retention controls,
target-aware allocation and general linked-template authoring remain follow-ups.

## API

Authentication and normal Forge permissions apply. POST requires `provision.run`
and `provision.read`; GET requires `provision.read`. All reads are owner-scoped,
including administrators. Responses are `Cache-Control: no-store`.

`POST /api/self-service/banking-data/runs`

```json
{
  "name": "Banking regression dataset",
  "configuration": {
    "customers": 1000,
    "accountsPerCustomer": 2,
    "cardsPerAccount": 1,
    "transactionsPerAccount": 4,
    "asOfDate": "2026-09-23",
    "currency": "USD"
  },
  "seed": "banking-regression-1",
  "requestKey": "banking-regression-run-001",
  "reviewed": true
}
```

An empty seed requests a new saved seed. A new request key always allocates fresh
IDs, even if the seed/configuration are unchanged. Retry the exact body and key
after an uncertain response. To repeat exactly, GET the saved download instead.

- `GET /api/self-service/banking-data/runs`: most recent 50 owned receipts/settings.
- `GET /api/self-service/banking-data/runs/{runId}`: evidence and bounded preview.
- `GET /api/self-service/banking-data/runs/{runId}/download`: exact UTF-8 JSON snapshot
  with attachment filename; no regeneration or allocation.

Example in PowerShell after setting your own Forge bearer token without printing it:

```powershell
$headers = @{ Authorization = "Bearer $env:FORGETDM_TOKEN" }
$body = @{
  name = 'Banking regression dataset'
  configuration = @{ customers = 1000; accountsPerCustomer = 2; cardsPerAccount = 1; transactionsPerAccount = 4; asOfDate = '2026-09-23'; currency = 'USD' }
  seed = 'banking-regression-1'
  requestKey = [guid]::NewGuid().ToString()
  reviewed = $true
} | ConvertTo-Json -Depth 5
$run = Invoke-RestMethod 'http://localhost:8088/api/self-service/banking-data/runs' -Method Post -Headers $headers -ContentType 'application/json' -Body $body
Invoke-WebRequest "http://localhost:8088/api/self-service/banking-data/runs/$($run.runId)/download" -Headers $headers -OutFile "banking-$($run.runId).json"
```

The token is optional when invoking through an existing authenticated browser session,
but not for anonymous API calls. Do not commit credentials or downloaded test data.

## Verification scope

`BankingDataEngineTest`, `BankingDataServiceTest`, `BankingDataControllerTest` use the
real generation/service/controller code, an H2 PostgreSQL-mode database and real
Spring transactions. Tests generate two disjoint 1,000-customer datasets, recreate
the service, replay exact saved bytes, test concurrent requests, rollback, changed
fan-out, owners, permissions, integrity failures and UTF-8 download hashes.

Playwright checks review, count limits, download, saved replay, settings reuse and
same-key retry across refresh. Browser transport is mocked. These tests do not claim
a live PostgreSQL deployment, real application insert or hosted-model execution.
