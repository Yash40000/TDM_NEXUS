# Verification record

## File-based legacy banking extension

On 29 November 2026, Maven verification passed all 12 Java tests (eight banking tests and four new legacy tests). New checks cover the shared EBCDIC/COMP-3 codec, strict length/encoding validation, masked identity consistency, accepted/rejected transactions, checksum corruption, malformed input with no bank writes, and simulated loss of the journal after bank commits followed by replay without duplicate debits.

`mainframe-api.mjs` passed real HTTP journeys for generation, masking and hybrid data, plus truncated-file rejection, unchanged source data, artifact checksums, acknowledgement lengths, confirmation enforcement and repeated processing with unchanged balances. `mainframe-ui.cjs` passed workbench preparation, console review, confirmed processing, reconciliation and acknowledgement download in Edge; desktop and 390px layouts had no horizontal document overflow or JavaScript errors. This validates the local simulator, not a real mainframe installation.

## Just-in-time API / UI extension

The updated Java build passed all eight existing backend tests. `on-demand-api.mjs` passed eight fresh-fixture cases (transfer and withdrawal × funded/boundary/zero/frozen), plus payload-only no-write checks, changed-request conflict rejection, concurrent same-request recovery, distinct account IDs across cases and invalid-request rejection. Payloads were sent directly to the bank HTTP API. `on-demand-ui.cjs` passed four fresh-fixture browser cases; generated values prefilled the bank UI, transactions were submitted through its button, successful balances and replay were checked, and expected negative responses were verified. The workbench's prepare → API execution controls also passed. Evidence is saved under `test-kit/evidence/on-demand-*`.

Tested locally on Windows with Java 21, H2 2.3.232 and Microsoft Edge on 29 November 2026.

* Eight Java integration tests passed: deterministic generation, consistent masking, import replay/conflict, late-collision rollback, transfer/replay, negative/frozen/missing account checks, concurrent withdrawals, source-preserving QA reset.
* Seven real HTTP journeys passed: five generated, five masked, 35 hybrid active (30 + 5), 15 hybrid failed (10 + 5), one boundary, one zero balance, one frozen account. 56 saved HTTP functional assertions across these runs; additionally source invariance, shortfall rejection, count bounds and cross-site write rejection.
* Playwright/Edge completed the workbench request/review/hydrate/test journey and bank negative-input/search checks, then performed a $25 transfer and replay through the UI while checking both balances; desktop 1440px and mobile 390px tested without document horizontal overflow or JavaScript errors.
* Bounded local performance smoke: 100 read-only summary requests, concurrency four, all HTTP 200. Observed ~804 ms total, p50 ~24 ms, p95 ~57 ms. These are local measurements, not an SLA or enterprise throughput claim.
* H2 TCP reader returned 40 source customers and rejected QA reads. The bridge is loopback-only.
* Service restart retained the QA dataset and saved history. The actual portable ZIP was extracted into a separate directory and started using only its packaged files. It created 40 fresh source customers and empty QA, completed a 35-customer hybrid run (30 masked + 5 generated) and passed nine real HTTP checks. The original demo instance was then restored.

Runtime evidence is written under `test-kit/evidence/` and intentionally excluded from Git and the portable archive. Re-run the provided tests to reproduce evidence on another machine. The main Nexus platform connector installer has been checked against the controller contract in source but has not been run against the main platform during this change. No claim is made that the full platform was migrated to H2, that a GenAI agent ran, or that actual client banking/Temenos behavior was validated.
