# Masking Script workbench

## Author workflow

Search saved scripts or templates, edit Lua, validate syntax, test the current draft, then save explicitly. New/template scripts default to PRIVATE. GLOBAL (Job-ready) means available for jobs, not validated or certified. Read-only users can view scripts and test server-resolved saved source; arbitrary draft execution and syntax validation require policy.manage.

The editor includes line numbers, cursor position, editable syntax coloring, and a full-screen expanded window. Both views edit the same source. Expanded mode includes Validate, Save/Update and Save as copy, plus validation/save feedback. Testing stays in the Test bench beside the sample input. Closing expanded mode keeps the draft; it does not save it.

Draft preview accepts a fictional value (including explicit null), param, optional seed, row index, original context columns and already-masked context columns. Context names normalize to lowercase. Original values feed row[] and masked values feed forge.masked(). No JSON editing is required. Every relevant edit clears stale test results and cancels/invalidates in-flight client responses. Canceling the client request does not guarantee server cancellation.

Compile validation does not execute code. Draft testing does not save code, replace the shared script provider, or start a data job. Results do not prove production correctness, privacy compliance or dataset-level referential integrity.

The primary Test draft action sits directly beneath the fictional test input. Toolbar/editor shortcuts remain available. There is no floating bottom Test/Save bar, avoiding redundant controls and screen obstruction.

## Save behavior

New/copy operations are create-only. Updates require confirmation and the loaded saved timestamp. The reviewed save path resolves the name once inside a transaction, locks existing rows, rejects a stale timestamp, and uses the database unique constraint for concurrent creation. It retains existing owner checks and save audit events. Timestamp revisions use PostgreSQL microsecond precision. Legacy save clients retain their existing upsert behavior; this is not a platform-wide version-history implementation.

Visible scalar policy references are available beneath the editor. They are filtered by existing policy ownership and source visibility. This is explicitly NOT a complete inventory: structured rules, frozen job definitions, hidden policies and other consumers may reference a script too. Deletion still requires confirmation and can break such references.

## API and execution boundaries

- POST /api/policies/scripts/validate: compile the submitted source, no execution.
- POST /api/policies/scripts/draft-preview: execute submitted source without saving (policy.manage).
- POST /api/policies/scripts/saved/preview: resolve a visible saved script on the server; ignores submitted Lua (policy.read).
- POST /api/policies/scripts/reviewed-save: explicit create-only or revision-checked update.
- GET /api/policies/script-references?name=...: visible scalar policy references.

Draft/saved workbench tests use fresh restricted Lua globals with no OS, filesystem, Java, debug or dynamic-loading API. Preview budgets check 100,000 Lua instructions and elapsed time at instruction boundaries. This is NOT a separate process/memory sandbox or a hard timeout around native library calls. Author access must remain restricted to trusted users. Source is capped at 20,000 characters, sample at 10,000, context maps at 30 columns each, and returned output at 100,000 characters. Large native allocations are not fully isolated; do not expose this as an untrusted public code runner. Existing production saved-script runtime behavior is unchanged.

## Verification and deployment

Focused Java tests cover draft vs saved source, context, null semantics, compile-only validation, execution budgets, isolation of globals/provider, stale/colliding saves, permission mapping and existing script samples/auditing. Mocked browser tests cover editor testing, stale responses, confirmations, copy, read-only access, mobile layout, editable syntax view and expanded-mode saving without a test button.

Updated backend package: target-data-spec/masking-scripts/forgetdm-1.0.0.jar. Backend deployment/restart is required for the new endpoints. No database migration is required. Existing frontend/backend services were not restarted during this work.
