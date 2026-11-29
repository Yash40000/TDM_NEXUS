# Meridian Legacy Batch — file-based banking application

This fictional application adds a fourth, file-based system to the portable banking story. It runs in the bank Java process and persists its batches as files under `data/mainframe/<batch-id>/`. The bank's actual demo balances/transaction ledger remain in H2. No z/OS installation, COBOL compiler, FTP credentials or external database is required.

It is **not** a z/OS, CICS, JES, VSAM or COBOL runtime emulator. It demonstrates sequential fixed-length file interchange and batch processing with real Nexus copybook/record codecs. It does not submit JCL or model a real client's mainframe layouts.

## Demo sequence

1. Start both banking lab services normally. In the Nexus workbench, run a generation, masking or hybrid journey and hydrate QA.
2. Find **Deliver Nexus data to a legacy batch application**. Refresh its completed-run list and choose that run.
3. Choose **Valid transactions**, **Accepted transfers + insufficient-funds rejects**, or **Malformed file**. Click **Prepare batch files**. This only writes the input files; it does not post transactions.
4. Click **Inspect this batch**. The separate [Legacy Batch Console](http://127.0.0.1:19091/legacy.html) displays the input master and transactions, decoded from the files. The account/customer IDs, masked names, email and address match the bank's Core, Cards and Digital data.
5. Download the `.dat`, `.cpy` and `control.json` files. Binary `.dat` files should not be opened as UTF-8 text. All record boundaries come from LRECL, with no newline or RDW bytes.
6. Confirm fictional QA processing, then click **Process / resume batch**. Accepted transactions update the same accounts shown in the banking UI. In the mixed case, each customer receives one transfer and a deliberately excessive withdrawal that is rejected. Refresh the bank to see balances.
7. Inspect/download `ack.dat`, `master-after.dat` and `report.json`. The processor reconciles every account's expected balance and unchanged identity fields. The malformed file is rejected before any transaction is attempted.
8. Repeat processing through the API or resume an interrupted batch: the same transaction IDs cannot debit twice. Create a **new batch ID** for genuinely new transactions.

## Physical files

| File | Purpose | Format |
|---|---|---|
| `master-before.dat` | Prepared QA customer/account identities and opening balances | FB, LRECL 574 |
| `transactions.dat` | Transaction ID, from/to accounts, operation and amount | FB, LRECL 254 |
| `ack.dat` | Applied/rejected result, reason code and observed source balance per record | FB, LRECL 110 |
| `master-after.dat` | Account master reflecting current bank balances | FB, LRECL 574 |
| `account.cpy`, `transaction.cpy`, `ack.cpy` | Actual layouts parsed by Nexus | ASCII COBOL copybook text |
| `control.json` | Request identity, encoding, LRECLs, expected count, amount total, input checksums, status and events | JSON |
| `report.json` | Applied/rejected counts and balance/identity reconciliation result | JSON |
| `journal.json` | Internal durable per-record progress | JSON; not offered as a download |

Text fields use EBCDIC Cp037. Money fields use `PIC S9(9)V99 COMP-3`, six bytes each. The demo reuses `io.forgetdm.core.copybook.CopybookParser`, `RecordCodec` and packed-decimal codecs from the main repository. Its strict boundary checks reject unsupported text, overlong fields, invalid packed digits/signs and truncated records instead of silently truncating or accepting corrupt values.

## Correctness and recovery

Before posting **any** row, the processor validates file SHA-256, fixed record boundaries, packed numeric representation, row count, amount control total, duplicate transaction IDs and account membership in the prepared master. Input files are immutable through the HTTP API; this version does not accept arbitrary uploaded datasets. The malformed-file scenario deliberately writes a short record so it can exercise the file-format failure path without manual file editing.

Each accepted row is an atomic bank transaction. The batch as a whole is **not atomic**: earlier accepted rows remain committed when a later business transaction is rejected. The acknowledgement distinguishes each outcome. The progress journal and control files are written with temporary-file replacement; a crash after a bank commit but before journal persistence is recovered through the bank transaction ID's idempotency check. The automated recovery test deliberately removes a journal after committed transactions and verifies no second debit occurs on resume.

Unexpected processing failures can leave a partial batch; resume the same batch. A `PROCESSING` status retained after a restart is also resumable. A completed batch returns its saved result rather than posting again. QA reset does not delete batch artifacts; old completed results describe historical processing, not the current post-reset bank. Create a fresh run and batch after reset. An unrelated API/UI transaction between export and reconciliation can cause reconciliation failure; do not claim the whole environment is locked.

Generation and masking happen upstream in the Nexus workbench. The exported master reuses those exact prepared identities; the batch processor does **not** independently remask them. `master-before.dat` means before **batch processing**, not an unmasked production extract. Original source fixtures are not altered.

## Automated tests and APIs

From `test-kit` run `node mainframe-api.mjs` and `node mainframe-ui.cjs` (Playwright/Edge setup is described in README). Java tests cover copybook byte round-trip, strict invalid/truncated data rejection, masked-name consistency, mixed outcomes, request conflicts, checksum failure, path rejection and lost-journal recovery.

* Workbench `POST /api/runs/{runId}/mainframe`: `{ "requestId":"<new UUID>", "scenario":"STANDARD" }`. Only a completed banking run is accepted. Other scenarios: `MIXED_REJECTS`, `TRUNCATED_FILE`. Retry the same ID/body to retrieve the same prepared batch.
* Bank `GET /api/mainframe/batches` and `GET /api/mainframe/batches/{batchId}`.
* Bank `POST /api/mainframe/batches/{batchId}/process`: `{ "confirmed":true }`.
* Bank `GET /api/mainframe/batches/{batchId}/files/{name}` for the named artifacts above.

The full Nexus installation continues to have its existing Mainframe/Copybook features. This portable extension does not change those governance paths, register a new mainframe connection there, or automatically add a file slice to the full-platform Entity Architecture. It demonstrates the same entity IDs flowing into a downstream file system; the existing installer still creates the three database application slices.
