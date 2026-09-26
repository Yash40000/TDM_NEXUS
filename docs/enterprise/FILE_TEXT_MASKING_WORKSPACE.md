# File & Text Masking workspace

The existing `/unstructured-masking` route is now labeled **File & Text Masking** in navigation. “Unstructured masking” remains a navigation search alias. Database policies, functions and Lua authoring live in the separate **Data Masking** workspace.

## Workflow

- **Mask & preview:** choose Upload file or Sample text, a searchable saved profile and optional seed. Input and result sit side by side on desktop and stack on narrow screens.
- Uploads require an Active profile, a non-empty file and `unstructured.run`. Draft/retired profiles never silently become an upload target. A cleared selection stays cleared.
- Preview uses the saved profile, not unsaved edits. Read-only users with `unstructured.read` can preview fictional samples. Preview results are invalidated on edits; late responses cannot replace newer input.
- Preview is plain text with selector `preview`. It does not simulate CSV/JSON/XML paths. File-specific selector rules need a fictional file test.
- **Masking profiles:** searchable library and focused per-rule drawer instead of a wide editable table. Configure pattern, capture group, selector, function and parameters. Saving is explicit. Active saves and discarding edits require confirmation.
- **Runs & downloads:** selecting a run reveals its status, findings, output strategy, errors and checksums alongside history. Download is offered for completed runs with an output. Deleting a run/output and cancellation require confirmation.
- **Format support:** capabilities come from the backend and distinguish logical structure preservation, text rebuild and extractor requirements. Completed processing is not a guarantee that every sensitive value was found.

## CSV and Excel: discover, approve, mask (like a table)

- **Same format out.** CSV comes back as CSV, TSV as TSV. Excel (.xlsx, .xlsm, .xltx, .xltm, .xls) comes back as a masked **.xlsx** workbook (`NATIVE_XLSX`), never as text.
- **Discover columns.** After choosing a CSV/TSV/Excel file, **Discover columns** (`POST /api/unstructured/scan`, `unstructured.run`) samples up to `forgetdm.discovery.sample-rows` rows per sheet and classifies every column with the database discovery classifier: the same name and value patterns (including your custom patterns), scoring and type-safe masking function. Samples are redacted. Columns with no classification but embedded PII in at least 20% of sampled values are offered as **FREE_TEXT** with the baseline text rules. The file is read for sampling only and is not stored.
- **Approve.** Tick the columns to mask and choose each function. **Approve** (`POST /api/unstructured/scan/profile`, `unstructured.manage`) saves an active profile with one rule per approved column. Each rule masks the whole cell and matches exactly one column: `=column` for CSV, `=Sheet.column` for Excel. Columns that are not approved are left unchanged, as for an unclassified table column. Reuse the profile for later files with the same layout.
- **Mask.** Start masking with that profile. Deterministic functions give the same output for the same value in CSV and Excel with the same seed.
- **Selectors.** Excel cells use `Sheet.header` (header = first row with content), header cells `Sheet.$header`, notes `Sheet.comment`, links `Sheet.hyperlink`, page header/footer `Sheet.header`/`Sheet.footer`, sheet names `$sheet`. A selector starting with `=` is an exact column match; any other selector is still a case-insensitive substring.

### What the Excel rebuild keeps and drops

The workbook is rebuilt, not edited in place, so only copied content reaches the output:

- **Kept:** every worksheet (hidden and very hidden ones stay hidden and are masked too), cell values with their types, number and date formats, fonts, fills, borders, column widths and hidden columns, row heights and hidden rows, merged cells, frozen panes, auto-filter range, notes (author replaced with ForgeTDM; the author's name is removed from the note text), hyperlinks (addresses masked), page headers and footers, defined names without literals.
- **Formulas:** kept when they contain no text or long-number literals and no external or table references; their cached results are recalculated from the masked cells. Other formulas become their result, masked by the column's rules. Formulas, names and links that point at a masked sheet name are replaced or removed.
- **Dropped and listed in the run message:** pivot tables and caches, charts, images, shapes and text boxes, external links, table definitions (cell data kept), data validation, conditional formatting, embedded objects, form controls, data connections, slicers, macros, custom XML, custom document properties, links to local files. Document properties are reset.
- **Refused:** password-protected workbooks.
- The source's shared-string table is never copied, so replaced values cannot survive there.

## Shared functions and custom scripts

`GET /api/unstructured/functions` returns shared `MaskFunction` names excluding functions requiring a database row (`BY_INDICATOR`, `PHONE_SPLIT`, `SSN_SPLIT`, `DATE_SPLIT`). The existing `unstructured.read` authorization applies. Job-ready (`GLOBAL`) script names/descriptions are returned; private scripts and script source are not exposed by this catalog.

In a rule, choose a shared masking function or **Use or build a custom function**. `SCRIPT` offers a searchable job-ready script picker. **Build or edit custom script** opens `/masking?tab=scripts` in another tab for users with the existing policy authoring permissions. Create/test the Lua there, save it as Job-ready, return and select **Refresh scripts**. The profile draft remains open.

The existing file engine passes each regex match (or capture group) to the shared engine. Scripts receive the matched `value`, `param` (rule param2), and match index; they do not receive sibling file fields as a database row. Nil becomes empty replacement text. Sequence indices are not globally unique across a file. Passthrough is explicitly non-masking.

## Boundaries

- No source database writes are made. Excel output is always .xlsx, also for .xls and .xlsm input (macros are not copied).
- Workbooks are processed in memory (Apache POI); the upload limit and `forgetdm.file-vault.max-extracted-chars` bound the size.
- The new catalog endpoint requires the updated backend. Missing endpoint/network errors are shown explicitly.
- The existing profile API remains an upsert without optimistic concurrency; the UI detects visible duplicate names, but this does not eliminate simultaneous-editor races.
- Profile drafts survive workspace tab switches, not refresh. They are not persisted in browser storage. Refresh/leave warns when a profile is dirty.
- This does not add file-context preview, OCR, an exhaustive PII classifier, or a hardened process sandbox for arbitrary untrusted Lua. Script authors remain trusted users.

## Verification

Focused Java tests cover the filtered catalog, exclusion of private script/source metadata, captured-value script execution, existing file upload processing and tenancy behavior. Mocked browser tests cover preview invalidation, inactive profile blocking, uploads, focused rule editing/script wiring, permissions, history confirmation, errors and narrow layouts. Browser fixtures do not upload real customer data.

Verified: 15 focused Java tests and 13 browser tests (8 File & Text Masking, 5 unified Data Masking). The new backend was packaged at `target-data-spec/unstructured-ui/forgetdm-1.0.0.jar`; live services were not restarted as part of these isolated checks.
