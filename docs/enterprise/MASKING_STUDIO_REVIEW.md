# Masking Studio review workspace

## Workflow

Browse the searchable function catalog, filter by category, or pin favorites. Choose a function to open the configuration drawer. Only applicable parameters appear. Preview up to five fictional samples; empty strings and explicit null inputs are supported. Results distinguish changed, unchanged and failed samples, with input/output character counts.

Changing any configuration or sample invalidates previous results and cancels the outstanding client request. Late responses cannot overwrite newer configuration. Closing the drawer also invalidates requests. Canceling a client request does not guarantee that the backend has stopped processing it.

Errors remain visible until dismissed or configuration changes. A partial preview failure prevents policy handoff. Preview uses the existing policy.read permission; policy handoff requires policy.manage.

## Policy handoff and storage

After all samples succeed, select **Use in policy**, open or create a policy, then select **Use tested configuration**. Only function name and its two parameters transfer into the unsaved rule editor. Choose the appropriate table/column and explicitly add/save the rule. No policy is saved and no data run is launched automatically.

The handoff is current-tab React Query memory, not a URL or browser-storage payload. Preview sample values and seeds are not transferred. Favorites and recent function names alone are stored per username in localStorage. Function parameters may themselves contain values; use fictional inputs and approved configuration only.

## API contract and limits

The preview endpoint now preserves JSON null instead of returning the literal string "(null)". Empty string, null and literal text remain distinct. This contract requires the updated backend artifact; the UI must not guess whether an old backend's literal string was actually null.

Samples are individual sequential preview requests, not a dataset execution. This does not establish referential integrity, regulatory compliance, production suitability or consistent cross-row masking. The 10,000-character sample limit is a UI bound, not a replacement for server-side request limits. Existing masking engines and authorization remain authoritative.

## Verification

- Six mocked-API browser tests cover stale responses, edits, null/empty values, partial errors, policy handoff without writes, favorites, read-only access and narrow layout.
- Four focused Java tests pass: preview null serialization/controller branches and existing seed wiring.
- Focused ESLint and frontend TypeScript checks pass.
- Backend package built in target-data-spec/masking-studio; runtime services were not restarted for this change.

These checks do not represent live source/target database masking validation.
