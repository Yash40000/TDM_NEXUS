# Visual API workflows and bounded AI preparation

This extends the first REST Flow Studio milestone. ForgeTDM now has a manual graph editor and a
matching backend graph executor; it does not embed n8n or LangGraph and does not claim their full
integration catalog or runtime parity.

## Interaction model and research

The design follows these documented patterns:

- Searchable node library and node-level controls, inspired by [n8n's node editor](https://docs.n8n.io/build/understand-workflows/workflow-components/work-with-nodes).
- Field-based parameters and selection of earlier outputs, based on [n8n UI mapping](https://docs.n8n.io/build/work-with-data/reference-data/use-the-ui-mapper) and [Edit Fields](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-base.set).
- Explicit nodes, state, connections and graph validation before execution, informed by [LangGraph's graph model](https://docs.langchain.com/oss/python/langgraph/graph-api).

ForgeTDM keeps its existing approval boundary. Clicking a node never silently sends an HTTP request.
Users save, validate and publish the graph, then submit an exact record count and input snapshot for
approval before launching. No unsafe single-node write replay was added.

## What users can do

- Work on a large pannable/zoomable canvas with saved positions, fit, auto-layout, node search and
  a minimap. Focus mode expands the workspace. Saved workflows live in a searchable drawer.
- Add HTTP, Map fields, Condition and AI task nodes. Connect ports by dragging or use the accessible
  searchable connection dialog. A condition has explicit true/false routes.
- Configure request parameters, typed body fields, assertions, cursor pagination, generators and
  output columns through forms. Advanced JSON remains available for nested structures.
- Choose data bindings from declared inputs, guaranteed preceding nodes and available saved
  evidence. Missing HTTP schemas are not invented. Binding examples from a previous run remain
  samples, not proof that an edited draft was executed.
- Open **Runs & output → Visual run** to follow actual backend evidence on the frozen graph.
  The view distinguishes completed, active, failed/uncertain and not-observed steps, records branch
  counts, and can focus on one record. Clicking a step inspects its retained evidence.

## Executable graph contract

The existing `steps` array remains backward compatible. Optional `definition.graph` stores:

```json
{
  "version": 1,
  "edges": [{ "source": "start", "target": "customer", "port": "next" }],
  "positions": { "customer": { "x": 300, "y": 180 } }
}
```

`start` and `output` are reserved graph endpoints. For graph definitions, edges determine execution
order, not the stored array order. HTTP/MAP/AI nodes have one `next` connection; conditions have
exactly one `true` and one `false` connection. Paths may converge, but ordinary fan-out, loops and
parallel branch execution are not supported. Validation rejects missing paths, cycles, unknown
nodes and downstream bindings whose source does not execute on every possible route.

MAP resolves explicit typed values into `steps.<key>`. CONDITION supports equality, inequality,
numeric greater/less-than and empty checks, and records the route actually chosen. Numeric checks
do not coerce text into numbers. A condition chooses a path; it is not an implicit subset filter.

For MINE, the first record-processing node must be a paginated GET. It collects distinct matching
identities; each selected record then follows its own downstream path. Requested counts, shortfall
behavior, connection allowlists, evidence encryption, 45-day retention, request idempotency and
uncertain-write safeguards remain in force. Existing graphless flows run in their original order.

## AI boundary

AI tasks are deliberately bounded planning nodes, not unrestricted autonomous agents:

- At most five AI nodes form a contiguous prefix after Start, and each runs once for the entire
  workflow. A 50-record extraction does not make 50 model calls.
- Each node selects an exact configured provider/model from the existing Requirement Studio
  allowlist, has fixed reviewed instructions, explicitly mapped manual inputs, and declared scalar
  output fields. `needsReview` must be declared as a boolean.
- AI outputs can feed downstream conditions, query parameters, bodies or output mappings. AI input
  can reference manual `input.*` values only; API records, generated customer data, credentials and
  implicit context are not sent. There is no direct model tool access, script execution or arbitrary
  endpoint selection. Chaining prior model outputs into another model is not enabled in this version.
- Hosted AI requires separate explicit input-egress consent, frozen with the run request, along
  with the existing server opt-in, provider/origin/model allowlists and content-safety checks. Fixed
  task instructions are scanned as well as input values. No local model is started automatically.
- Configuration failures do not fall back to another provider or pretend deterministic rules are
  model output. Calls have a 45-second outer limit, two-call concurrency bound and strict local
  response validation (including duplicate-key rejection).
- `needsReview: true` ends preparation with **NEEDS_REVIEW**, retains evidence and makes no subsequent
  application calls. A user reviews the result, corrects the manual inputs or definition, and creates
  a new approval request. There is no automatic continuation or replay of this run.

The AI response is a proposal within the approved graph, not proof that source data exists. Real
HTTP assertions and count checks still determine successful delivery. This is not a self-learning
agent or a general multi-agent tool loop.

## Verification and retained examples

### Trying the visual experience

Open `/flow-studio` and choose **Saved flows → Banking visual demo - follow both branches**.
The canvas opens at a readable zoom anchored to Start. Pan along the graph, use **Find node** to
jump to a step, or **Fit** for the whole workflow. Published definitions are read-only until
**Edit draft** is selected; saving a changed draft does not alter the graph frozen into prior runs.

Under **Runs & output → Visual run**, the two retained demo runs use `verifyReadBack: true` and
`false`. Inspect the condition and its edges to see which route actually executed. **Record to
follow** isolates one record without discarding run-level preparation evidence. The Start control
opens frozen inputs; Output opens the result preview and available downloads.

For a new workflow, start with **New API flow**, select a configured connection, add/search nodes,
connect their ports and configure their fields. Save, validate, publish, then request an exact count
and inputs. Approve and launch are separate actions. AI steps require a configured provider/model;
an unavailable provider is not silently replaced with a local model.

Verified in the canonical C: workspace:

- Focused backend compilation and 181 tests passed, including graph order, branches, bindings,
  connection security, AI response validation, approval permissions and human-review stops.
- Frontend TypeScript check and scoped ESLint passed.
- All 14 mocked browser scenarios passed across the combined run and focused reruns after
  test navigation was adapted to the readable initial zoom. Coverage includes position persistence,
  manual connections, cycles, typed mapping, pagination after AI, frozen visual execution,
  human-review evidence, permissions, preservation of invalid input/local drafts, and bringing
  a located node into the visible page without changing its saved coordinates.
- AI tests use mocked providers. They do not prove a successful hosted-provider call.

The previous three-record creation and 50-card mining definitions remain unchanged and passed new
live end-to-end runs, including JSON/CSV/XLSX downloads and duplicate-launch protection.
The new branching graph passed a separate live end-to-end test, including both routes, saved
per-record evidence, browser inspection and XLSX download.

| Retained example | Flow ID | Completed run ID | Records |
| --- | --- | --- | --- |
| Linked creation | `bd544335-c956-432e-befb-2d247b648bda` | `fbacc794-88d9-4372-9a53-f0db1bfea2a0` | 3 |
| Failed-card mining | `1d5e8b03-3e90-477a-bc00-af38cd0ce849` | `7d0f5ef8-799e-4334-98b9-21525a42a2b7` | 50 |
| Visual graph, true branch | `10ade466-d76b-4ddb-b965-2bbe9a8cb528` | `8fde2a49-bd04-4b9a-8fa1-4aec25471e1b` | 2 |
| Visual graph, false branch | `10ade466-d76b-4ddb-b965-2bbe9a8cb528` | `ad2cabf6-392e-467f-9435-5341209beaa5` | 2 |

**AI workflow starter - requirement to failed-card extract** is retained as draft
`6ccf9c3c-375b-4a97-83d3-ed6726db04a9`. Runtime model discovery showed only the configured local
Ollama option, with no hosted model. No local model was started and no hosted call was made.
Configure an allowed hosted provider/model, review the draft and give explicit input-egress
consent before submitting an AI run. This starter is not evidence of completed AI execution.
