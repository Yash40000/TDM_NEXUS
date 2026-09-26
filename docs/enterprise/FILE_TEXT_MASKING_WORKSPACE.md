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

## Shared functions and custom scripts

`GET /api/unstructured/functions` returns shared `MaskFunction` names excluding functions requiring a database row (`BY_INDICATOR`, `PHONE_SPLIT`, `SSN_SPLIT`, `DATE_SPLIT`). The existing `unstructured.read` authorization applies. Job-ready (`GLOBAL`) script names/descriptions are returned; private scripts and script source are not exposed by this catalog.

In a rule, choose a shared masking function or **Use or build a custom function**. `SCRIPT` offers a searchable job-ready script picker. **Build or edit custom script** opens `/masking?tab=scripts` in another tab for users with the existing policy authoring permissions. Create/test the Lua there, save it as Job-ready, return and select **Refresh scripts**. The profile draft remains open.

The existing file engine passes each regex match (or capture group) to the shared engine. Scripts receive the matched `value`, `param` (rule param2), and match index; they do not receive sibling file fields as a database row. Nil becomes empty replacement text. Sequence indices are not globally unique across a file. Passthrough is explicitly non-masking.

## Boundaries

- No source database writes or new file formats are introduced by this UI update.
- The new catalog endpoint requires the updated backend. Missing endpoint/network errors are shown explicitly.
- The existing profile API remains an upsert without optimistic concurrency; the UI detects visible duplicate names, but this does not eliminate simultaneous-editor races.
- Profile drafts survive workspace tab switches, not refresh. They are not persisted in browser storage. Refresh/leave warns when a profile is dirty.
- This does not add file-context preview, OCR, an exhaustive PII classifier, or a hardened process sandbox for arbitrary untrusted Lua. Script authors remain trusted users.

## Verification

Focused Java tests cover the filtered catalog, exclusion of private script/source metadata, captured-value script execution, existing file upload processing and tenancy behavior. Mocked browser tests cover preview invalidation, inactive profile blocking, uploads, focused rule editing/script wiring, permissions, history confirmation, errors and narrow layouts. Browser fixtures do not upload real customer data.

Verified: 15 focused Java tests and 13 browser tests (8 File & Text Masking, 5 unified Data Masking). The new backend was packaged at `target-data-spec/unstructured-ui/forgetdm-1.0.0.jar`; live services were not restarted as part of these isolated checks.
