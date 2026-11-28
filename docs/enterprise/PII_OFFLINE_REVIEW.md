# Offline PII review workbooks

Open **PII Discovery → Findings → Review spreadsheet** after selecting a data source and schema. The export includes the currently filtered findings, not only selected checkboxes. Users require `discovery.manage`; source access is checked server-side.

1. Download the XLSX workbook and share it with reviewers.
2. Edit the yellow Decision, Reviewed PII type, and Reviewer comment cells.
3. KEEP ignores a row; PII approves; NOT_PII rejects; REVIEW returns the finding to unresolved/SUGGESTED. Use the PII types sheet for exact category names.
4. Upload the saved XLSX and select Preview uploaded decisions.
5. Review the proposed changes and errors. Apply only becomes available with valid changes.

The import updates persisted discovery classifications. It does not run masking, write source data, or change existing policies. Generate/review a policy separately after classification review. A scalar type correction resets the suggested masking function and parameters to the new type's compatible defaults.

## Scope and safeguards

- No source-data samples are included. Evidence, confidence, source/table/column identity and revision are included for review. Avoid putting sensitive source values in reviewer comments.
- Existing findings only; this does not create findings for previously undetected columns. Use online manual marking for those.
- Structured XML/JSON columns receive a whole-column decision across nested fields. Per-path changes and nested type corrections remain in online review.
- Rejecting a manual mark removes it, matching the existing online behavior.
- Stale findings, changed identity, duplicate finding IDs, formulas, unknown types or invalid rows block the entire apply operation. Re-export after rescanning or another reviewer's changes.
- The preview digest binds apply to the uploaded file; apply revalidates current findings. Optimistic locking protects concurrent edits. Database changes are transactional; successful import audit events are emitted after commit.
- Review metadata stores the authenticated importer and timestamp, plus the supplied comment. A spreadsheet does not independently authenticate offline reviewers.
- XLSX only, maximum 5,000 findings, 2 MB compressed and 20 MB expanded. CSV report downloads remain separate. Macros and external workbook links are refused.
- Migration V136 adds review version, comment, reviewer and timestamp columns. Restart the updated backend to migrate.

## API

POST `/api/discovery/review-workbook/{source}/export`: JSON `{ "schema": "public", "ids": [1,2] }`. Returns filename, base64 XLSX and row count.

POST `/api/discovery/review-workbook/{source}/import?schema=public&apply=false`: multipart `file`; returns digest, proposed changes and row errors.

Re-submit the identical file with `apply=true&previewDigest=<digest>` to apply. Both routes require `discovery.manage` and source access.

## Comparable workflows researched

Enov8 documents Excel/CSV validation-report exports, but this research did not verify an editable classification workbook re-import workflow:
https://docs.enov8.com/docs/enov8-platform/test-data-management/validation/

Redgate SQL Data Catalog documents classification export and bulk assignment updates:
https://documentation.red-gate.com/sql-data-catalog/automation-with-powershell/powershell-cmdlet-reference/export-classification
https://documentation.red-gate.com/sql-data-catalog/automation-with-powershell/powershell-cmdlet-reference/set-classification

Scenara provides a review-specific workbook with preview, stale-result protection and explicit apply rather than treating a reporting export as an unrestricted import.

## Verification (2026-11-27)

- 21 selected Java tests passed: XLSX round-trip, preview without writes, stale/tampered sheets, type correction, formula rejection, source scope, permissions, existing manual-review behavior and data-value detectors.
- A real H2/JPA transaction test injects a failure on the second finding and verifies the first decision and review metadata are rolled back, with no success audit event. It also verifies optimistic locking rejects a stale entity save.
- All 12 discovery browser scenarios passed, including two new workbook scenarios. One existing dark-theme/session test timed out during the parallel build and passed when rerun alone. Browser tests use mocked APIs; they are not a claim of a live end-to-end import into a client database.
- Frontend TypeScript checking passed. Migration V136 applied to the local PostgreSQL control database during backend restart.
