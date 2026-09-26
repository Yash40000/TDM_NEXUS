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

## Privacy boundary

Samples in the active Findings and All columns views are hidden until explicitly revealed; reveal state is not stored. This is **presentation privacy**, not a new backend access-control or sample-reveal audit feature. The existing discovery.read response still contains samples. A separately authorized/audited sample endpoint would be required for stronger protection. CSV does not include sample values.

## Verification

`frontend/e2e/self-service/pii-discovery-review.spec.ts` mocks APIs and covers filtered bulk IDs/export, cancellation, selection invalidation, structured leaf decisions, read-only access, lazy impact loading, failed results, mobile/dark drawer layout and the All columns handoff. It does not run discovery against a real database.

Run from frontend:

```powershell
node.exe ./node_modules/@playwright/test/cli.js test --config=playwright.self-service.config.ts pii-discovery-review.spec.ts
```

The live DISC-007 rescan test has been adapted to the drawer and inline tabs, but requires a separately configured real database fixture.
