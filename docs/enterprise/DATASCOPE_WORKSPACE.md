# DataScope guided workspace

DataScope uses one inline section at a time: Scope & filters, Relationships,
Destination & masking, Checks, and Preview & run. Saved jobs and Run history
are secondary destinations. Version history and blueprint administration live
in the blueprint action menu. Mainframe-only scopes retain their file tools.

## Interaction and safety

- Source and destination settings share a draft, but are displayed separately.
- Scope, relationship, and run drafts survive section navigation. Switching
  blueprints asks before discarding unsaved edits.
- Save scope & mappings is available without opening the detailed table map.
- Detailed table/column mapping remains an on-demand editor rather than a wide
  grid permanently occupying the main page.
- The source table catalogue starts collapsed for existing scopes; expand it
  only when adding tables. New empty scopes show it immediately.
- Preview and launch are disabled while scope or relationship edits are unsaved.
- The run driver row limit starts with the saved blueprint default. The same
  value is sent to preview, saved jobs, and execution. Blank adds no run-level
  cap; per-table limits still apply. Related records can increase total rows.
- Changed configuration invalidates preview evidence, including late responses.
- Advanced loading options are collapsed. Oracle partition exchange is shown
  only for Oracle targets or a previously loaded exchange configuration.
- Missing, failed, baseline-required, and successful checks are distinguished.
  A successful retained check is not authorization or a guarantee of execution.
- Backend permissions, approvals, schema checks and destructive-operation
  confirmations are unchanged. No database migration is needed.

## Table selection conditions and destinations

In Table Map, **Add condition / Edit SQL condition** opens a compact dialog.
The SQL editor accepts a boolean condition with or without a leading `WHERE`;
the prefix is removed before saving. Complete `SELECT`/CTE/DML statements are
not supported. Existing subset traversal semantics are unchanged. The text
builder supports equality, inequality, contains, starts/ends with, and null
checks, using source column metadata and escaped string literals. Apply updates
the workspace draft only; Save scope & mappings persists it. Preview plan is
the read-only database evaluation, not the Apply button.

**Browse columns** expands a compact searchable list of source columns and data
types in either editor mode. In SQL mode, selection inserts a dialect-quoted
column name at the cursor or replaces the selected text. In text mode it sets
the column for the match. Metadata failures have a retry action and never
replace the current condition. Browsing does not query row values or save edits.

Target table selection is searchable and populated from the selected target
database/schema. Save refetches metadata before submitting changes. The backend
also verifies included target mappings before deleting/replacing saved profile
rows; missing or invisible tables and metadata failures stop the save. Source-
only drafts and excluded tables do not require target tables. This does not
grant privileges, create a table, or prove the user has insert/truncate rights.
Tables can still change after saving, so execution checks remain necessary.

API-side normalization and target enforcement require the rebuilt backend:
`target-data-spec/table-map-ui/forgetdm-1.0.0.jar`. No schema migration is needed.
The existing running backend is not replaced automatically.

## Test coverage

`frontend/e2e/self-service/datascope-workspace.spec.ts` uses mocked API responses
with the isolated Playwright server. It checks stage navigation, draft
preservation, save/preview limits, stale responses, failed checks, permissions,
mainframe-only scopes and small-screen layout. These tests never provision real
data and do not establish database integration correctness.
