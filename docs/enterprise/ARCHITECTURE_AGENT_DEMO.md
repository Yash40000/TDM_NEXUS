# Architecture discovery and reusable extracts

Use **Agent architecture demo** in Agent Studio or API Flow Studio. Alternatively run
`python scripts/demo/setup-architecture-api-demo.py --agent` after enabling the isolated architecture API bank as described in [the setup guide](ARCHITECTURE_API_DEMO.md).

The installer creates a published coordinator agent and a second read-only mining flow. It reuses the portable customer/account/card architecture and failed-card flow; existing edited objects are not overwritten. No fixed database/entity/flow IDs or provider keys are shipped.

Default request: “Find 50 FAILED cards and 5 ACTIVE cards created since 2020-01-01T00:00:00Z. Use the matching saved architecture flows and provide a spreadsheet for each extract.” The fixed fixture date is intentional. Last-seven-days requests use the actual run timestamp and may correctly return a shortfall for older fixtures.

## Visual workflow

Start → run time context → coordinator → answer. Attach a Groq model, **Find Entity Architecture**, and **Run Saved Flow** to the coordinator's tool ports. The two Forge capabilities are available through the canvas's searchable Add node palette. Their editor lets the designer search/select up to eight published architecture-linked mining flows; no JSON entry is required for users configuring these tools.

The finder searches only that designer-approved catalogue and returns names, version references, table names and input types. Ranking is lexical evidence; the agent compares the requirement and requests review when uncertain. It does not silently search every architecture in the platform. The executor can invoke multiple saved flows and override only their declared, typed inputs. It cannot invent SQL, endpoints, field mappings, permissions, or generation plans.

When a finder is attached, the orchestrator requires that declared read-only discovery tool on the first model turn. This prevents a premature answer asking users for internal flow IDs before checking the approved catalogue. Later turns use automatic tool selection; discovery does not bypass permissions, limits or human review.

The model receives invocation-local references such as `flow_1` and `extract_1`, not internal UUIDs or download URLs. Forge resolves only references issued by discovery in that invocation, then applies the normal frozen-scope checks. Saved run evidence and download buttons retain the real identifiers. Descriptive metadata and user criteria still pass through the unchanged hosted privacy guard.

**Architecture discovery is executable; the actual extraction is still performed by the chosen saved API flow. This is not a direct Entity Architecture database provisioning-plan executor.**

## Running and evidence

Open the installed agent, choose Run / Test, confirm the data-sharing notice and enter your Groq session key. Administrators use the existing direct-test policy; other users retain the approval workflow. Keys remain launch-only/session-memory, not in saved definitions or demo source. The provider must support function calling; the demo selects `openai/gpt-oss-20b` on Groq ([official tool-use documentation](https://console.groq.com/docs/tool-use/overview)).

Model/tool activity highlights the attached canvas nodes. Each child is a real durable API run with its own frozen inputs, execution events, parent reference and downloadable Excel/CSV/JSON. **Child extracts** appears in chat and Runs & output. Parent output is an agent summary, not a replacement for the child data files. Only metadata and child status/count/download references reach the model; extracted rows do not.

## Enforced limits

- Published, architecture-linked MINE flows only; no writes, nested agent runs, recursion or AI preparation in children.
- Flow version, definition hash, architecture version and connection fingerprint frozen at parent request and rechecked before child execution. Changed definitions require a new run.
- User access and execution permission rechecked, including during each child's HTTP steps.
- Discover before executing; selected entity ID must match the allowed flow exactly.
- Up to four child runs, at most 100 requested records total and the designer's per-child bound. Identical repeated tool arguments reuse recorded child evidence.
- Child authorization comes from the parent approval and explicitly frozen read-only scope. Child shortfall/failure forces parent human review, even if the model would otherwise report success.
- Existing HTTP timeout, pagination, duplicate-identity, response-assertion and 45-day evidence-retention controls apply.
- Forge-native tools currently cannot be exported as standalone Python. Export fails clearly rather than producing code that silently omits discovery or delegated execution.

Automated runtime tests use a scripted model double and real fixture HTTP/database extraction. These are not evidence of a successful live Groq call. The live Groq demonstration requires a user-entered session key and its own recorded run.

Verification on 2026-09-13: 56 focused backend tests passed, including two real child extracts, stale-version rejection, missing-discovery rejection, record-limit enforcement and shortfall propagation. Frontend TypeScript passed; the native tool/download browser test and three visual-run regression tests passed. No live Groq success is claimed by these automated checks.
