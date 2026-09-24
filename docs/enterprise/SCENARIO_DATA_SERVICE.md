# Data from test cases — architecture-optional JSON generation

Open **Self Service → Data from test cases**. No Testsigma installation, source
database or manually drawn entity architecture is required. This synthetic-only
workflow complements, rather than replaces, governed extraction and masking.

## Test without Testsigma or AI

Click **Try banking example → Preview 5 records → review → Save reviewed
specification → Generate JSON → Download JSON**. The fictional insufficient-funds
example links account IDs and asserts payment amount exceeds balance. It does not
create real accounts or prove how an application responds.

With Forge's backend and metadata database running, you can also use:

```powershell
python scripts/demo/test-scenario-data.py --url http://localhost:8088 --username admin
```

Enter your Forge password at the hidden prompt. This standard-library-only script
saves a reusable demo, imports a contract, verifies 50 generated records and
idempotent retry, and writes payloads/receipt to `target-demo-evidence`.
It never starts a model, provisions a business database or launches an API flow.
Specifications belong to the logged-in account; browse with that same account.

## Workflow

1. Enter a case/BRD excerpt or import TXT/Markdown (8,000 characters maximum).
2. Optionally import JSON Schema or select an OpenAPI JSON request operation.
   Contract import needs no AI. Review placeholder business values.
3. Optionally enable **Discover architecture from database metadata** and select
   authorized database/schema/table scopes. Discovery is off by default.
4. Select an exact configured model for AI planning. Confirm synthetic input and
   consent to hosted processing. Opted-in metadata and the attached contract are
   also sent. No provider fallback or business-row sampling occurs.
5. **Break requirement into test cases** proposes up to eight cases. Review each
   case's preconditions, conditions and missing details; then propose its data
   plan. This does not establish exhaustive test coverage.
6. Edit rules/references/assertions. Questions block saving/generation. Preview up
   to five records, then accept and save an immutable, owner-scoped specification.
   Edits create a new draft, never overwrite the saved original.
7. Generate fresh/repeatable JSON and download the complete array. Reuse saved
   specifications without AI. API responses include a verification receipt.
8. For several cases: **Saved specifications → Generate a multi-case JSON package**.
   Each reviewed case has its own result; partial failures remain visible.
9. For prerequisites, explicitly bind a published API flow before saving. After
   generating JSON, separately request setup, obtain the existing flow approval,
   and launch. Actual response/evidence remains available in API Flow Studio.

## Discovery: explicit opt-in in API and UI

`discovery` on `POST /analyze` is optional; omission means **disabled**:

```json
{"enabled": false, "sources": []}
```

For selected metadata:

```json
{
  "enabled": true,
  "sources": [{"dataSourceId": 7, "schema": "banking", "tables": ["accounts", "payments"]}]
}
```

Use the same body with `POST /discover` to inspect without AI. Limits: three source
scopes, six tables and 80 columns total. Empty tables means all tables in that
specific schema, still bounded. Oversized scopes fail rather than silently truncate.
Normal datasource ownership/role checks apply. Only table/column/type/FK metadata
is returned, not credentials, defaults, remarks or business rows. No architecture
is automatically created or published. Schema evidence cannot prove API field names
or business rules; those still require a contract or clarification. This is
metadata-assisted inference, not discovery of undocumented business semantics.

## Generation and contract support

- 1–1,000 records per case, 1–20 scalar fields, up to 20 assertions.
- Nested objects and fixed array paths such as `items[0].id`; six property levels.
  No variable-size population allocation or arrays directly containing arrays.
- String, integer, number, boolean; the NULL generator can explicitly emit JSON
  null. Contract import still rejects null/union schemas rather than ignoring them.
- The UI, API and AI planner share Forge's generator catalog, not a separate short
  list. All 181 shared catalog entries are visible: 179 are available for bounded JSON
  execution, while API and LOOKUP explain their missing execution context. This
  includes 51 explicitly labeled vocabulary presets and four legacy aliases, not
  181 independent algorithms. Six
  scenario-specific controls (CHOICE, INTEGER, DECIMAL, DATE_OFFSET, REFERENCE,
  NUMBER_OFFSET) remain available for backwards-compatible plans.
- Generator packs add 44 non-preset entries and 51 industry vocabulary presets.
  Categories include bounded distributions, ordered combinations, boundary cases,
  checksum-bearing test identifiers, encoding, calendar dates, networking and
  illustrative locale fixtures. See [coverage and remaining gaps](GENERATOR_COVERAGE.md).
- LOCALE_* selects matching country/offset/row tuples in all generation consumers.
  It has only two illustrative rows per supported country (22 countries), repeats
  every two rows, and is not a postal directory. AE/QA emit empty postcode fields.
  Identical fixtures across seeds are intentional and are not a uniqueness promise.
- Names, locales, phones, payment cards, IBANs, patterns, business/network values,
  distributions and sequences use shared factories and parameter validation.
  Generated identifiers remain strings so leading zeros are preserved.
- COPY, CASE, DATE_AFTER and TEMPLATE resolve same-record dependencies, including
  forward references; unknown references, unsupported modifiers and cycles fail.
  TEMPLATE is a bounded substitution language, not executable code. JSON_OBJECT
  returns serialized JSON text; use dotted/indexed paths for actual nested objects.
- DATE_RECENT, DATE_FUTURE and DOB_ADULT use the saved UTC date anchor;
  TIMESTAMP_RECENT is relative to that date's midnight. Retry values don't drift
  with the clock. Card/phone factories use the run seed and logical field path.
- Same-container CITY/STATE/POSTAL/ADDRESS_BY_COUNTRY fields with matching parameters
  share a location selection. For linked identities, use explicit COPY/REFERENCE;
  selecting the same generator independently does not establish a relationship.
- Numeric rule bounds +/- one billion; decimal ranges have two places.
- References link fields within a record, not arbitrary cross-record/table RI.
- Assertions EQ/NE/GT/GE/LT/LE: numeric values compare numerically, strings
  lexically, booleans only EQ/NE. Every record is checked before output is returned.
- Per-field uniqueness is enforced within a run; collisions fail. Fresh seeds do
  not guarantee external/global uniqueness. Constants/sequences can repeat.
  Prefer UUID identifiers. Relative dates use the saved UTC date anchor.
- Additional scenario limits: text-length parameters up to 512, generated strings
  up to 1,024 characters, lorem sentences up to 50 words, relative date windows up
  to 36,500 days. Fixed-area fictional phone pools have only 100 distinct values;
  requesting more with uniqueness enabled fails rather than inventing real numbers.
- JSON contracts up to 100 KB: JSON Schema objects or OpenAPI JSON request schemas
  with local references. Supported: properties, required, boolean
  additionalProperties, items/minItems/maxItems, enum/const, numeric bounds, string
  lengths and uuid/email/date formats. All declared properties are included;
  imported arrays use fixed nonempty valid lengths up to ten.
- Unsupported keywords (e.g. oneOf, pattern, conditional schemas), remote or
  recursive/excessively expanded references and unsupported types fail clearly.
  The compiled plan stays within 24 KB and 20 expanded scalar fields.
- Attached contracts are normalized and checked on every record after rule edits.
  To deliberately violate a contract for a negative test, explicitly remove it,
  define the intended invalid condition and review the new specification.

AI proposes rules; the deterministic engine generates records. No arbitrary code,
SQL or network operations run inside generation. Validation fails closed.

## Optional approved API-flow setup

API setup is not required to save a reviewed specification or generate/download
JSON. Opening the optional setup section without choosing a flow does not block
saving, including when no flows exist or the flow catalog cannot load. The UI
explains that the specification will be saved without application setup. Merely
opening the section preserves review; selecting or removing an attached flow
changes the specification and requires review again.

Saved specifications may include:

```json
{"setup":{"flowId":"<published-flow-uuid>","version":2,"inputName":"records"}}
```

Choose a published non-agent API flow with a declared array input. The generated
array enters that input in **one flow execution**; configure the flow's own batch
endpoint/iteration behavior. The bridge does not invent API semantics or map response
IDs back into later data runs. The existing 20 KB flow-input limit applies; lower
the record count for larger records.

Generating JSON never requests or launches setup. A separate confirmed setup request
uses a stable key per data run, frozen flow version and existing permissions,
allowlists and approvals. Changed flow versions require a newly reviewed spec.
Launch is separately confirmed. Uncertain external executions are never recreated
automatically. Actual setup output is separate from fictional data; the generation
receipt's `applicationStatePrepared:false` remains true. Inspect setup status/output
to establish the application operation's outcome.

## API reference

Base: `/api/self-service/data-specs`. Use Forge's authenticated session/service
account, never embed passwords or AI keys. Responses are no-store.

| Route | Purpose |
| --- | --- |
| GET `/catalog`, GET `/models` | Shared generatorDetails (category, parameters, types, availability/reason, kind distinguishing presets/aliases/controls), rules/limits and configured models |
| POST `/discover` | Explicit scoped metadata inspection; no AI |
| POST `/import-contract` | `{name,scenario,count,document,operationPath?,method?}` to plan |
| POST `/decompose` | Case proposals using the analysis request body |
| POST `/analyze` | `{name,scenario,count,providerId,model,hostedConsent,syntheticOnlyConfirmed,discovery?,contract?}` to plan |
| POST `/preview` | Plan to up to five validated records |
| POST base | Save `{plan,reviewed:true}` |
| GET base / GET `/{id}` | Owner's specifications |
| POST `/{id}/runs` | Saved plan to JSON; no AI |
| GET `/{id}/runs/{runId}` | Recompute and verify owned receipt |
| POST `/batch` | 1–8 `{specId,run:{requestKey,mode,seed?,count?}}` cases; JSON only |
| GET `/setup-flows` | Authorized published flows with array inputs |
| POST `/{id}/runs/{runId}/setup` | `{confirmed:true}` requests setup, never launches |
| GET `/{id}/runs/{runId}/setup` | Existing setup run status |
| POST `/{id}/runs/{runId}/setup/launch` | `{confirmed:true}` launches through existing governance |

Run example:

```json
{"requestKey":"build42-case17-attempt1","mode":"REPEATABLE","seed":"regression-1","count":50}
```

`FRESH` omits seed; count may be omitted/lowered, never increased beyond the saved
limit. Retry uncertain generation with the **same key and inputs**. Conflicting
reuse returns 409; completed retries preserve run ID/data. New executions use new
keys. JSON-only batches report each case and never launch application setup.

The envelope includes data/count/specId/fingerprint/engineVersion/runId/seed/sha256/
replayed/validation. UI downloads contain the array; batch packages include case
receipts. Testsigma or any authenticated HTTP client can capture `data`. This is not
a native Testsigma connector or a claim of live Testsigma verification.

## Permissions, deployment and boundaries

Read: `provision.read`; save/preview/run/import: `provision.run`; AI additionally
`assistant.use`; discovery additionally `datasource.read` and datasource access.
Setup follows API Flow Studio permissions. Specs/receipts are private to their owner.
No database permission is needed for JSON-only generation.

Deploy backend and frontend. Flyway applies V107/V108 to Forge's metadata database;
no source DB is needed unless discovery is enabled. Receipts store seed/count/hash,
not full rows; replay checks spec integrity, engine version and output hash. The new
spec/receipt tables have no automated retention cleanup yet; define a retention
policy before high-volume production use.

Limits: no guaranteed arbitrary BRD coverage, PDF/Word parsing in this tab, live
source extraction/masking, universal schema dialects, cross-run collision repair,
or automatic multi-stage application orchestration. Use existing architecture/API
flows for those operations. Synthetic JSON is not evidence of application state
or a passed functional test.

## Verification

Backend: `ScenarioData*Test`, `ScenarioGeneratorCatalogTest`, `FlowAiTaskServiceTest`, real H2/JDBC/generator with
mocked AI/flow execution. Browser: `scenario-data-studio.spec.ts` plus existing
self-service tests using isolated Playwright and mocked APIs. The demo script
exercises live authenticated JSON generation without AI. Real provider analysis,
database discovery and approved external API setup need environment-specific checks;
unit/browser mocks do not establish these outcomes.
