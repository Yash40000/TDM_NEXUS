# TDM Nexus Banking Lab — Meridian Bank

A separate fictional banking application and portable data workbench. Demonstrate preparation **and** consumption: generate/subset/mask → review → hydrate → reconcile → bank operations → API/UI tests. Source data, QA data, plans and test reports are persisted in H2. No external database, AI subscription or payment service is required for the standalone demo.

## Start on another laptop

Unzip `TDM-Nexus-Banking-Demo.zip`. Install Java 17 or later (Java 21 recommended). From the unzipped folder:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\start-demo.ps1
```

This policy applies only to that PowerShell process. If Java is not on PATH:

```powershell
.\start-demo.ps1 -Java 'C:\path\to\jdk-21\bin\java.exe'
```

macOS/Linux: `bash start-demo.sh` (requires `curl`). Open:

* **Banking application:** http://127.0.0.1:19091
* **Nexus demo workbench:** http://127.0.0.1:19092
* **File-based legacy banking console:** http://127.0.0.1:19091/legacy.html

### Mainframe-style file demo

Complete a generation, masking or hybrid run in the workbench, then use **Legacy batch files** to prepare its account master and transaction file. Open the legacy console, review the decoded records, confirm processing and download acknowledgements, the updated master and reconciliation report. EBCDIC Cp037 fixed-length files and COMP-3 amounts use Nexus's shared COBOL copybook codecs. The simulator includes successful transactions, insufficient-funds rejection, malformed-file rejection and replay-safe recovery. See [MAINFRAME_DEMO.md](MAINFRAME_DEMO.md) for the walkthrough and limits. This is a local file-backed simulator, not a z/OS runtime.

Stop with `stop-demo.ps1` / `bash stop-demo.sh`. Data is retained in `data/`; logs are under `logs/`. Start twice does not intentionally launch duplicate services. Port collisions are not resolved by killing unrelated processes. Windows startup verifies ownership of an existing process. On Unix an occupied healthy endpoint is left untouched; verify its identity yourself.

### Build from this complete repository

Java 17+, Maven 3.9+ and Internet access for first dependency download:

```powershell
mvn -f demo/banking-lab/pom.xml verify
.\demo\banking-lab\start-demo.ps1
.\demo\banking-lab\package-demo.ps1
```

Stop the demo before rebuilding on Windows: a running Java process can lock the JAR and prevent Maven from repackaging it.

The standalone source subfolder alone is **not** a complete build input: its Maven module compiles the current repository's `io.forgetdm.core.synth`, `core.mask` and supporting classes and includes the real seed lists. No copied or simulated engine implementation. The packaged JAR contains the runtime dependencies and needs no Maven or Internet to run. Each service has a 256 MB Java heap limit; total process memory is higher than heap size. Node/browser dependencies are needed only for the optional external test kit.

## A 12-minute live demonstration

1. **Show the bank first.** QA starts empty on a fresh installation. Select Source to see 40 fictional customers, 80 accounts, 40 cards, 40 digital profiles and 40 loans. There are 30 active and 10 failed customer/card fixtures. Source is read-only through the application API.
2. **Generate five connected customers.** Open the workbench, choose New banking customers and Create reviewed plan. Explain count, seed, provenance and connected preview. No QA data has been written yet. Check the review box and hydrate. Real persisted relationships and values are reconciled before completion.
3. **Demonstrate the application.** Refresh Meridian Bank QA. Open a customer: Core Banking, Card Servicing and Digital Channels have the same identity. Transfer $25 from checking to savings. Repeat the same request ID: the ledger is not duplicated and funds are not debited twice. Change the amount without changing the request ID: conflict is rejected.
4. **Show obfuscation.** Select Consistent obfuscation. Inspect fictional source versus masked name, email and address. Full names and split first/last names agree; the same result is reused on card holder and digital profile. Original balance, status, card last-four and loan principal are preserved; record IDs are replaced consistently. Hydrate and inspect the bank.
5. **Show hybrid shortfall fulfillment.** Select Hybrid shortfall hydration: request 35 active customers. Only 30 exist in Source; the workbench masks those and generates five additional customers. All five tables are loaded through the bank API in one transaction. This is actual mixed provenance, not a counter-only demonstration.
6. **Serve a tester.** Use the request form to select mode, count, status and scenario. Save the frozen plan, hydrate, download JSON (all five datasets), CSV (customer rows) or XML (customer identity fields). Saved runs, data and events survive restart. This is a deterministic demo self-service form; the business-purpose text is descriptive and is **not parsed by GenAI**.
7. **Use data for API testing.** Run API regression checks. See actual HTTP checks for negative amounts, unknown accounts, balance preservation, transfers, replay and conflicting replay. Reports are persisted. They are evidence of these demo behaviors, not inferred from generation success.
8. **Exercise negative/boundary cases.** Choose Failed card scenario (10 masked + 5 generated), Exact balance, Insufficient funds and Frozen account. The bank and checks demonstrate real rejection/success behavior. FAILED is a fictional customer/card label, not an integration to a payment network.
9. **Show automated UI testing.** Run `test-kit/ui-regression.cjs`: it makes a request, reviews/loads it, runs API checks through the UI, opens the bank, checks input rejection and captures desktop/mobile screenshots. Show the downloaded payload as the contract for other frameworks.
10. **Reset cleanly.** Meridian Bank → Isolated QA maintenance → Reset fictional QA. Source fixtures and saved plans/reports remain. A COMPLETED historical run is not automatically reloaded after reset; create a new plan. Failed/interrupted imports can be explicitly resumed with the same bundle/idempotency key.

## Architecture and supported behavior

```text
Nexus demo workbench :19092       Meridian Bank :19091
H2 file studio                   H2 file bank
                                 SOURCE_CORE   customers/accounts/loans
read fictional source API <----  SOURCE_CARDS  cards
                                 SOURCE_DIGITAL profiles
shared Nexus engines
frozen plan + explicit review
transactional hydrate API ---->  QA_CORE       customers/accounts/loans/transactions
                                 QA_CARDS      cards
reconcile persisted values <--  QA_DIGITAL    profiles
saved report + download          banking APIs + customer UI
```

The three systems are **separate H2 schemas in one bank database**, not three independently deployed databases. That enables an honest single-transaction rollback demonstration. Distributed commit/recovery across vendors is not demonstrated. The workbench is a second process/database; its API orchestration uses persisted intent and an idempotent import ledger. A process restart marks in-flight runs INTERRUPTED; explicit resume is safe for an unchanged import. A failure after a committed import can leave data loaded but reconciliation failed; the run reports failure and does not claim the bank transaction was undone.

Boundaries: 1–100 root customers per plan, 500 total QA customers, two accounts + one card + one profile + one loan per customer. Seeds repeat generated values for a fixed namespace, while run IDs create a new key namespace on every request. Exact duplicate datasets across independently created runs are intentionally not promised. Fixed/frozen plans are replayable. SOURCE and QA environments are explicit. Source fixtures are fictional; they are not real client extracts. Last-four card digits do not constitute issued PANs. Email/phone strings are data only; no message delivery is implemented.

## Use the full TDM Nexus platform

The bank also opens an H2 TCP bridge on loopback `19093`:

* URL `jdbc:h2:tcp://127.0.0.1:19093/./bank`
* Source-only user `BANK_READER`, password `fictional-bank-reader` (SELECT on source schemas)
* QA writer `BANK_QA`, password `fictional-bank-qa` (DML only on QA schemas)

These public demo credentials are **only for fictional local data**. Never use them for real environments. The database must already exist; start the bank first. Do not connect to its file URL from a second process.

With the full Nexus backend running locally:

```powershell
.\register-with-nexus.ps1 -Url http://localhost:8088 -Username admin
```

The installer prompts for the platform password without saving it, registers source/target connections and creates a **draft** three-application Entity Architecture with relationships. Repeated installs keep existing definitions; edited datasource definitions are not overwritten. It does not publish, configure masking rules, bypass approval or launch a platform job. Review the architecture and add field rules, map source schemas to matching `QA_*` schemas, and use existing platform flows/self-service publication. Normal platform permissions still apply.

The **embedded demo is ready without the main platform**, but it is not the full Nexus Self Service UI, GenAI requirement analysis or production approval system. Full Nexus metadata remains PostgreSQL; this change does not migrate it to H2. The connector installer must be verified against a running Nexus instance before a client presentation using that integration. Never describe the offline form as a live agent.

## Test kit

From `test-kit`, with both applications running:

```powershell
node api-regression.mjs
node bounded-performance.mjs
npm install
npx playwright install chromium
$env:PLAYWRIGHT_CHANNEL='chromium'
node ui-regression.cjs
```

The UI script defaults to installed Microsoft Edge. Set `PLAYWRIGHT_CHANNEL=chromium` for Playwright Chromium. Tests create new QA records; repeated API suites add 63 roots, UI adds five. Reset QA explicitly before reaching 500. API regressions change the tested accounts' balances. Source is verified unchanged. Reports/screenshots go in the test kit's `evidence/` folder. Java tests use an isolated in-memory H2 and do not touch running demo files.

The bounded performance smoke test makes 100 read-only summary requests with four workers; it records local p50/p95/max. It is not evidence of enterprise throughput. Java tests also exercise concurrent withdrawals and full transaction rollback on a late child-key collision. Other consumers (Postman/Newman, Selenium, JMeter, k6, test frameworks) can read the JSON and call the same bank APIs; this kit does not claim to ship runners for every framework.

## API contract

### Just-in-time API and UI transaction fixtures

In the workbench, **Fresh data → API payload or transaction UI** creates data at test time. Choose transfer/withdrawal and a funded, boundary, zero-balance or frozen-account scenario. **Generate payload only** writes a saved fixture but no bank rows. **Prepare fresh QA test data** explicitly provisions its prerequisite customer/accounts through the bank import API. The transaction itself is not submitted until you click **Send payload to bank API** or submit the prefilled banking UI.

Tests can request data directly, without preparing a CSV or knowing any account IDs:

```javascript
const fixture = await fetch('http://127.0.0.1:19092/api/fixtures', {
  method: 'POST', headers: {'Content-Type': 'application/json'},
  body: JSON.stringify({requestId: crypto.randomUUID(), operation: 'transfer',
    scenario: 'STANDARD', delivery: 'HYDRATE_QA'})
}).then(r => r.json());
// fixture.payload contains fresh requestId, accountId, destinationId and generated amount.
const result = await fetch('http://127.0.0.1:19091' + fixture.path, {
  method: 'POST', headers: {'Content-Type': 'application/json'},
  body: JSON.stringify(fixture.payload)
});
// In a Playwright test instead: await page.goto(fixture.uiUrl);
// Review generated fields, then click Submit transaction through the browser.
```

Run from `test-kit`:

```powershell
node on-demand-api.mjs
node on-demand-ui.cjs
```

The API suite requests a new fixture immediately before each transfer/withdrawal test, passes the returned JSON directly to the bank, and checks status/balances/replay across all four scenarios. The UI suite provisions a fresh fixture before each browser case and creates the transaction **through the UI**, including negative cases. It never picks an unrelated existing account. These use actual Nexus generators inside the local demo runtime, not a new main-platform production endpoint.

`POST /api/fixtures` requires a client-generated `requestId`, `operation` (`transfer`/`withdraw`), `scenario` and `delivery` (`PAYLOAD_ONLY`/`HYDRATE_QA`); `seed` is optional. Each new request ID creates fresh record IDs. Retry the **same request and ID** after a timeout to recover the same frozen fixture; conflicting changes return HTTP 409. Use a new ID for each new independent test. No automatic unbounded retries. QA capacity remains 500 customers. `GET /api/fixtures/{requestId}` retrieves the saved payload and most recent API execution evidence. `POST /api/fixtures/{requestId}/execute` submits only that saved payload to the fixed demo bank endpoint and checks HTTP status and balances; it does not accept an arbitrary destination or body. Successful repeats use the same banking transaction ID and cannot debit twice. After a QA reset, create a fresh fixture. Payload-only fixtures contain new IDs whose prerequisite bank records have not been created.

Use either API or UI for a fixture's first transaction; switching to the other with the same transaction ID demonstrates replay, not a second new transaction. The `uiUrl` pre-fills fictional data only and never auto-submits. Saved execution evidence records actual HTTP results, not assumed test success.

* Workbench `POST /api/plans`: `{ "mode":"HYBRID", "count":35, "seed":2026, "status":"ACTIVE", "scenario":"STANDARD", "requirement":"Regression test data" }`
* `POST /api/runs/{id}/launch`: `{ "reviewed":true }`
* `GET /api/runs/{id}` and `GET /api/runs` — persistent status/events/history.
* `GET /api/runs/{id}/download?format=json|csv|xml`
* `POST /api/runs/{id}/test`: `{}`; `GET /api/runs/{id}/tests` — saved real HTTP test reports.
* Bank `GET /api/data?environment=QA&count=500` — connected payload.
* `GET /api/accounts/{id}`, `/api/transactions`, `/api/summary`.
* `POST /api/banking/transfer`: `{ "requestId":"unique-1", "accountId":"...", "destinationId":"...", "amount":25.00 }`
* `POST /api/banking/withdraw`: same body with `destinationId:null`.
* `POST /api/test-support/hydrate`: `{ "runId":"unique-run", "data":{ "customers":[],"accounts":[],"cards":[],"profiles":[],"loans":[] } }` (requires a nonempty valid connected bundle).
* `POST /api/test-support/reset`: `{ "confirmation":"RESET FICTIONAL QA" }`.

Local only: services bind to loopback; host/origin checks and JSON-only writes reject common cross-site writes. There is no production authentication, encryption-at-rest, tenant isolation, payment processing or approved PII handling in this demo. Do not expose ports, use client data, or treat the demo as a deployable banking product. It has no outbound AI/payment/notification integration.

## Further demos worth adding

This version includes seven executable journeys. Good future extensions are mortgage approval boundary matrices; Open Banking consent expiry; payment reversals and ledger reconciliation; joint-account ownership; GDPR erasure; CDC changes followed by remasking; and environment snapshot restore. These need additional application behavior and are not represented as already implemented. See RESEARCH.md for vendor inspiration and distinctions.
