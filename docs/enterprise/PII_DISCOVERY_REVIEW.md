# PII Discovery review workspace

## Workflow

- **Choose scope / Scan settings** opens database, schema, profile, table and PII-type configuration in a focused drawer. The summary states when all catalog tables will be scanned. Selecting scope does not start a scan.
- **Review existing findings** reads current schema classifications without starting discovery. Scan settings are separate from review filters; table focus controls the next scan, not hidden filtering of existing findings.
- Inline **Findings, All columns, Impact, Scan progress, Scan history** tabs preserve context. Policy browsing explicitly labels saved policy rules and offers Back to discovery.
- Findings are current classifications, not a historical snapshot tied to the latest scan. Completion and lack of findings are not evidence of complete privacy coverage. Unclassified columns are not labeled safe/Not PII.
- Impact graph loads only when its tab is opened; the secondary table-level impact detail is collapsed initially.

### Relationships & PII coverage (formerly Impact)

- The tab and diagram describe database-catalog relationships, not a validated masking-impact plan. They explicitly do not certify changed records, referential integrity after masking, cross-application identity consistency, Entity Architecture manual links, or Temenos XML relationships.
- UI counts derive from classification statuses, not the legacy API `piiCount` aggregate: approved and awaiting-review classifications are separate, rejected classifications are excluded from active PII listings and reported separately. Missing/unknown statuses require review. Counts describe classifications, not distinct physical columns, structured leaves, or scan-completeness percentages.
- A table without active classifications is not called safe or unscanned; coverage is unknown. Metadata errors replace the graph with an error rather than a reassuring empty result.
- In selected-policy mode, only that policy's saved rules are overlaid. Tables absent from that policy have zero saved rules; unrelated discovery findings are not mixed into the policy view. Saved rules are not execution evidence.
- Cycle badges describe catalog cycle detection; they no longer imply an execution engine has guarded or validated a run.
- Backend graph API contracts are unchanged. A genuine masking-impact preview remains separate future execution-plan functionality.

## Decision correctness

- One parent-owned filter boundary controls findings rendering, row selection and CSV export.
- Bulk classification requires explicit checkbox selection, then confirmation showing the exact fields and count. Changing source, schema or filters discards selection rather than reviving hidden IDs. IDs are copied into the confirmation and checked against current selection before posting.
- Structured containers are excluded from bulk decisions. Review XML/JSON logical paths separately; All columns links back to the same structured review rather than approving the container wholesale.
- Existing discovery.manage authorization remains required. Failed/loading findings cannot be bulk classified or exported as if they were a successful empty result.

### Manual marks and Not PII

- Every classification records its **origin**: `SCAN` (found by the scanner) or `MANUAL` (a reviewer used
  **Mark PII** on a column the scanner did not flag). Flyway **V117** adds the column; existing
  `MANUAL_PII` rows are backfilled as `MANUAL`. Earlier manual marks that chose a specific PII type
  cannot be told apart from scanner findings and keep the scanner behaviour below.
- **Not PII on a manual mark is an undo.** The classification is removed (single, bulk and reject-all
  paths alike), `CLASSIFICATION_MANUAL_REMOVED` is written to the audit log with the column, type and
  previous status, and the column returns to *Not classified · Configure to classify · Mark PII*.
- **Not PII on a scanner finding is recorded.** The row stays `REJECTED` so rescans keep the decision
  and evidence packs show it as reviewed. Its masking cell reads **Not masked**; the stored function is
  kept only so **Mark PII again** restores it. A masking rule is shown as active only on a column that
  is currently PII.
- Configuring an existing scanner finding through the column editor keeps it a scanner finding. A column
  the scanner later finds on its own becomes `SCAN`.
- Masking policies were, and still are, generated from `APPROVED` classifications only.

## Detection

How a column becomes a finding. Every finding stores an **evidence** line (Flyway **V127**) that says
which of these applied, shown under the PII type in Findings and All columns.

- **Column names.** Names are matched as written and in expanded form: camelCase and digits are split,
  common abbreviations expanded (`CUST_NM1` reads as `customer_name_1`, `BRTH_DT` as `birth_date`,
  `ADR_LN1` as `address_line_1`, `custEml` as `customer_email`), and run-together words split when every
  piece is a known word (`phonenumber`, `dateofbirth`). Built-in hints now need a word boundary on both
  sides, so `statement`, `agency`, `machine` and `japan` no longer match STATE, AGE, MAC_ADDRESS or a card PAN.
- **Several matching types.** All name hints are tried. The longest match wins (`company_name` is COMPANY,
  `user_name` is USERNAME); when values support one of the candidates, that one wins. The others are
  listed as "also matched".
- **Values.** The value ratio is computed over non-empty values only; nulls and blanks are reported as
  ignored. Values must agree on 60% or more to count.
  - Check-digit and structure validators: Luhn and issuer prefix for cards, MOD-97 for IBAN, Verhoeff
    for Aadhaar, Luhn for Canadian SIN, SSN/ITIN area-group-serial rules.
  - Shapes: email, phone, ZIP+4, UK and Canadian postcodes (POSTCODE), Indian PAN, UK NINO, street
    lines (ADDRESS) and comma-separated full addresses (FULL_ADDRESS).
  - Person names: a built-in list of common given names and surnames (US, UK, Hispanic, Indian, European,
    East Asian). Every value must look like a name and a third must be on the list. This is weaker than a
    column name: alone it gives at most 0.65 confidence, and it never overrides a column name (a CITY
    column of Austin, Jackson and Charlotte stays CITY). With a name-type column name it raises confidence.
- **Numeric columns** (NUMBER, BIGINT) are classified from values alone only for card numbers, Aadhaar
  and SIN, and never for primary-key columns. Other numeric findings still need a column name; values then
  confirm it. SSN-named numeric columns accept seven and eight digits (leading zeros lost in storage).
  Nine-digit numbers without an SSN-like name are not reported: about nine in ten random nine-digit ids
  pass the SSN structure rules.
- **Free text.** Prose columns (notes, remarks, descriptions) are searched for email, phone, SSN, card,
  IBAN, Aadhaar, PAN and NINO inside the text, with the same validators. The finding type is
  `FREE_TEXT_PII` and the suggested rule is `PARTIAL_MASK` with a regex of the identifier types found and
  `CHARACTER_MAP` for each match, so only those fragments change. Phone numbers need two rows; the others
  one. Only the first 16 KB of each value is inspected; the masking rule covers the whole value.
- **Foreign keys.** After the scan, a column on the other side of a foreign key from a finding inherits it
  as `SUGGESTED`, with the same function and parameters so the key masks identically on both sides, up to
  three hops. A column a reviewer has already decided is never changed, and links outside the scanned
  tables are ignored. The evidence names the key and the source column.
- **International types.** `AADHAAR`, `IN_PAN`, `UK_NINO`, `CA_SIN` and `POSTCODE` are new types.
  NINO and SIN suggest `NATIONAL_ID` with country UK or CA (check-digit-valid output); Aadhaar and PAN
  suggest `NATIONAL_ID` GENERIC (format-preserving character map, not checksum-valid).

## Sampling

- Only non-null values are read.
- Random sampling: `ORDER BY` a random function when the catalog row estimate is 50,000 or less, a
  `TABLESAMPLE`/`SAMPLE` clause above that. Row estimates come from `pg_class`, `ALL_TABLES`,
  `sys.partitions`, `information_schema.tables` and `SYSCAT.TABLES` (H2 counts rows). The evidence line
  says "random sample" or "first N non-null rows".
- Without an estimate (no statistics, views) or when the random query fails, the first non-null rows are
  used. Run `ANALYZE` (or the engine equivalent) on large tables first for representative samples.
- Tested engines: H2 and PostgreSQL 16 (`DiscoveryScanGapIntegrationTest`). The Oracle, SQL Server, MySQL
  and Db2 statements follow each engine's documented syntax but have no automated test here; any error
  falls back to first rows and does not fail the scan.
- Statements run inside a savepoint when the connection is not in auto-commit, so a failed sample cannot
  abort the scan transaction on PostgreSQL.

## Columns that could not be sampled

A column whose values cannot be read (permissions, conversion errors in a view, unsupported types) and
binary columns are classified from the name only and reported on the scan job (`skippedColumnCount`,
`skippedColumns` with table, column and reason; up to 200 listed). Scan progress shows them with the
reason. The sync scan writes the count to the `DISCOVERY_SCAN` audit event. No finding on such a column is
not evidence that it holds no PII.

## Views, materialized views and synonyms

Off by default. **Include views and synonyms** in scan settings (API: `"includeViews": true` on
`/scan` and `/scan-jobs`) adds them. Their findings carry `objectType` VIEW, MATERIALIZED_VIEW or SYNONYM
and can be reviewed like any other, but policy generation skips them and writes
`POLICY_VIEW_RULE_SKIPPED` to the audit log: masking jobs write base tables, so approve the matching
base-table column. Partitioned parents, system and foreign tables are not scanned. A rescan without the
option removes view suggestions; reviewed view findings stay.

## Privacy boundary

- `/api/discovery/results`, the scan responses and `/api/discovery/table-columns` no longer return
  sample values. Findings carry `sampleAvailable`; the structured review JSON has its per-field samples
  removed.
- Samples are read through `POST /api/discovery/classifications/{id}/sample` (stored redacted sample and
  per-field samples) and `POST /api/discovery/column-sample/{dataSourceId}` (one live redacted value for
  All columns). Both are POST, so they need `discovery.manage`, and each call writes
  `DISCOVERY_SAMPLE_REVEALED` with the user and column. Users with only `discovery.read` see no reveal button.
- Stored samples were already redacted (first character and last two). CSV does not include samples.

## Verification

`frontend/e2e/self-service/pii-discovery-review.spec.ts` mocks APIs and covers filtered bulk IDs/export, cancellation, selection invalidation, structured leaf decisions, audited sample reveal, read-only access, lazy impact loading, failed results, mobile/dark drawer layout and the All columns handoff. It does not run discovery against a real database.

Backend detection tests:

- `DiscoveryGapCoverageTest`: name expansion and boundaries, most-specific type, person names, addresses,
  free text (including masking the fragments), numeric columns, international identifiers, null handling,
  sample-free JSON.
- `DiscoveryScanGapIntegrationTest`: full scans on in-memory H2, and on PostgreSQL when
  `SCENARA_DISCOVERY_TEST_PG_URL` is set (it creates and drops its own schema). Covers random non-null
  sampling, unreadable and binary columns, views, FK inheritance, free text, policy generation skipping
  views, and audited reveal.
- `DiscoveryJobSkippedColumnsTest`: skipped columns and the view option on the job snapshot.

Run from frontend:

```powershell
node.exe ./node_modules/@playwright/test/cli.js test --config=playwright.self-service.config.ts pii-discovery-review.spec.ts
```

The live DISC-007 rescan test has been adapted to the drawer and inline tabs, but requires a separately configured real database fixture.
