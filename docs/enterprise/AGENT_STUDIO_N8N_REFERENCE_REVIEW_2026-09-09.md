# Agent Studio: observed n8n reference and implementation contract

## Scope and evidence

The user authorized inspection of their logged-in n8n Cloud UI and creation of a disposable reference workflow. Reviewed through the in-app browser on 2026-09-09. Reference: `ForgeTDM reference — not for execution`, workflow `IygjYuz1oHJBpwsh`.

Created only draft nodes: Chat Trigger, AI Agent, Groq Chat Model, Simple Memory, AI Agent Tool, Simple Vector Store, and an unconfigured HTTP Request. Enabled the visible System Message option on the agent. No credentials entered, public chat enabled, workflow published, API called, model invoked, or execution started. n8n saved draft edits automatically. Leave this draft available to the user; do not delete it without direction.

This is a focused review of the workflow-building experience, NOT a claim to have tested every n8n integration, administration capability, or live execution. Execution history was empty and no model was configured. Actual streaming, retries, delegation and output quality remain untested in n8n.

## What was directly observed

| Area | Observed n8n behaviour | ForgeTDM requirement |
| --- | --- | --- |
| Workspace | Small header, collapsed global navigation, broad dotted canvas, contextual floating controls | Give the canvas the majority of available space; no permanent large form/palette |
| New flow | Empty canvas offers first step; trigger picker appears first | Fresh draft identity, no old nodes, viewport, selection, run evidence, or old flow URL |
| Triggers | Manual, app event, schedule, webhook, form, chat, sub-workflow, evaluation | Agent workflows need chat/form input semantics, separate from API request construction |
| Node library | Search and categories: AI, application actions, transformation, flow, core, human review | Searchable contextual library; show only compatible attachment types at a selected port |
| Agent | Main flow connection plus distinct Chat Model, Memory and Tool connections | Typed edges and independent configurable nodes, not decorative badges |
| Prompts | User prompt can come from Chat Trigger or expressions; System Message is an option | First-class system prompt, user prompt, data binding and preview |
| Agent options | Max iterations, intermediate steps, streaming, tracing, binary PDF/image options, batching; fallback model and output format toggles | Expose supported controls explicitly; do not imply runtime support with UI-only controls |
| Model | Separate model node with provider credential and model controls | Separate model configuration; retain Forge's user-requested session-only key policy |
| Memory | Simple, MongoDB, Postgres, Redis and Xata choices; session binding and context window | Owner-scoped session identity, bounded context, retention/reset controls; no shared global memory |
| Delegation | AI Agent Tool attaches as a tool; its own prompt/model/memory/tools | Manager can choose a sub-agent and get a typed result, not only execute a fixed agent sequence |
| Tools | HTTP, JS/Python code, sub-workflow, app integrations, MCP, vector stores, human review | Real adapter contracts, argument schemas, selected outputs, permission checks, time/call budgets |
| RAG | Separate insert, ranked query, retrieval-for-chain and retrieval-as-agent-tool modes; embeddings connection; top-K, metadata, reranking | Separate ingestion and retrieval, source citations, source ACLs, explicit ranking method and empty-evidence behaviour |
| RAG sources | Simple store, Azure AI Search, Chroma, Milvus, MongoDB, Oracle, Pinecone, PGVector, Qdrant, Redis, Supabase, Weaviate, Zep | Deliver tested adapters progressively; no claim that a generic HTTP node natively supports every vendor |
| Inspector | Input / Parameters / Output side by side, Settings tab, data expressions, node test control and mock-output affordance | Wide inspector with input schema/sample, editing, output schema/sample and errors together |
| HTTP | Method, URL, authentication, optional query/headers/body, cURL import | Focused HTTP editing; safe credential separation and destination policy retained |
| Errors | Retry on failure; stop, continue, or separate error output | Real failure edges, bounded retry policy, no blind replay of uncertain writes |
| Flow control | Filter, If, Switch, Merge, Loop, Compare Datasets, sub-workflow, Wait, Stop/Error | Correct item/batch semantics and explicit joins; not a cosmetic branch graph |
| Test experience | Chat panel and logs dock below canvas; session control; execute-node controls | Test from canvas, inspect live per-node status and model/tool/delegation events without navigating away |
| History/evaluation | Executions with filters/auto-refresh; separate evaluation introduction | Immutable run snapshots, trace inspection, repeatable fixtures and acceptance checks |

## Product decision

Use a dedicated **Agent Studio** page for chat-driven and multi-agent authoring. Keep **API Flow Studio** for API orchestration. Share the underlying node registry, renderer, binding engine, execution contracts and export compiler; do not fork two incompatible workflow engines.

The requested experience is n8n-like interaction and runtime semantics, not a promise to reproduce all n8n integrations or copy its branding. Match the coherence of the workflow, not only its visual styling.

### Agent Studio shell

- Compact document header: name, draft/version/save state, Test, Run, Export, overflow.
- Primary canvas with contextual plus controls, drag ports, node/edge actions, fit/layout/zoom, keyboard navigation and clear validation markers.
- On-demand node library with search, categories, descriptions and compatibility filtering.
- Wide node inspector: input data, parameters and output; simple/advanced options; no nested full-page forms.
- Collapsible test dock: chat/form on one side, selected-node trace/output on the other; resize and keep the graph visible.
- History and evaluations are secondary views, not clutter in the authoring canvas.

### Runtime model needed before claiming parity

1. Versioned typed graph: execution edges versus model, memory, tool, retrieval and parser attachments.
2. Server-owned node registry: type/version, parameter schema, input/output schema, port types, validation, runner, export support and side-effect classification.
3. Multi-agent tool dispatch: explicit parent/sub-agent relationships, depth/cycle/call/token budgets, cancellation, typed results, attribution and visible trace events.
4. Owner-isolated chat sessions and memory with explicit TTL/reset; session-only model keys never enter persisted workflow/run payloads or generated code.
5. Test execution from a frozen draft snapshot. Do not require publishing merely to inspect a safe test. External writes remain separately governed; admin agent approval bypass does not grant new data access.
6. RAG ingestion and retrieval with access-controlled sources, document IDs/version/citations, bounded uploads, metadata and selected data access. Hosted embedding use needs explicit provider/data consent. Local lexical search must be labelled lexical, not semantic/vector search.
7. Structured run events for node start/end, model calls, selected tools, delegation, retrieval evidence, errors, cancellation and output. Never label a client-side animation as execution evidence.
8. Standalone Python export supports only implemented nodes. Export input contracts and usage instructions; unsupported adapters fail clearly. Forge credentials/RBAC are not silently transferred to standalone code.

## User-required boundaries retained

- Admin agent runs may skip a separate approval, but auth, access checks, consent, budgets and tool-write controls remain.
- User chooses model/provider and supplies keys in the UI for the current run only.
- Multi-agent behaviour is required, not just a single agent with several prompts.
- RAG sources must cover documents, ForgeTDM metadata/data and external knowledge/vector APIs. Each has an explicit authorization boundary.
- New flow must not show the previous flow's canvas or run state.
- Keep working API flows and saved versions compatible. Migrate old definitions explicitly rather than dropping fields.

## Existing-code status at this review

- Prior admin bypass backend verification: 38 focused tests passed before subsequent retrieval edits. Those results do not validate the new retrieval implementation.
- New-flow reset changes and initial retrieval/editor/export work exist locally; final regression verification is still required.
- The initial retrieval implementation is bounded lexical retrieval, not a persistent vector store, embedding pipeline, or model-selected retrieval tool. It is not sufficient to claim n8n RAG parity.
- Current agent runtime supports sequential agents and bounded HTTP tools; typed visual attachments, manager delegation, durable conversation memory, draft-node testing and streaming test dock require further implementation and tests.

## Acceptance checks for the next implementation

1. Start two successive new unsaved flows after opening a published flow: only the chosen fresh graph remains; viewport, edges, node selection, dialogs, history and URL are reset correctly.
2. Build chat -> manager with model, memory and two sub-agents entirely from the canvas. Test shows which sub-agent was selected and why, its tool calls and final typed response.
3. Connect compatible ports; incompatible connections explain the problem and never persist. Disconnect/delete preserves unrelated work and reports downstream binding issues.
4. RAG retrieves from each authorized source, records citations, and returns honest no-match evidence. Unauthorized sources, oversize files, malformed documents and hostile retrieved instructions fail safely.
5. Admin can test without separate approval; non-admin/API policies remain enforced server-side. Keys are absent from logs, saved definitions, local storage and exports.
6. Node input/output previews and trace accurately match backend events. Errors, review requests and cancellations stop the appropriate downstream work.
7. Exported Python runs the same supported fixture graph and output assertions; unsupported functionality is identified before download.
8. Desktop, narrow width, keyboard navigation, light/dark themes and long labels remain usable. Canvas takes priority over explanatory text and always-visible controls.

Reference editor: https://yash4040.app.n8n.cloud/workflow/IygjYuz1oHJBpwsh

## Subsequent authorized live demo

After the inspection above, the user explicitly requested a live sample and personally entered a Groq credential in n8n. A separate draft was created: **ForgeTDM demo — fictional card request**, workflow `G3H6TwJQbu7h73PV`. The original non-executing reference workflow was preserved.

Topology: Chat Trigger -> manager AI Agent -> specialist AI Agent Tool -> manager final response. Both model attachments use the UI-listed `openai/gpt-oss-20b` hosted by Groq, using the credential the user supplied directly. No credential value was read, copied into this document, or written into the ForgeTDM repository. No workflow was published, public chat enabled, or database/API extraction performed.

### Actual observations

- First attempt failed in 2.767 seconds. Groq rejected a tool call because the specialist had no declared dynamic argument fields, while the model supplied count/status/time-window/output fields. n8n marked the manager/model red, kept the chat error visible, and showed the precise schema failure in the selected-node output panel.
- Corrected the specialist's prompt to declare a single string `request` using n8n's `$fromAI` expression. The tool description explicitly documents that argument and the fictional/no-database boundary.
- Second attempt succeeded in **3.275 seconds**, with **1,985 tokens** displayed by n8n. These are UI-reported execution metrics, not a cost estimate.
- The log tree showed: Chat Trigger, manager, manager Groq call, specialist tool, specialist Groq call, manager Groq call. The manager's model node showed two calls/items, and the specialist branch one. This verifies an actual tool-selected sub-agent handoff, not a fixed two-prompt chain or an invented final-answer claim.
- Specialist duration displayed **973 ms / 782 tokens**. Its recorded input contained the full request. Its output identified EXTRACT, count 50, card transactions, failed status, relativeDays 7, Excel, `needsReview: true`, missing timezone/start/end questions and `executionPerformed: false`.
- Manager final response preserved the criteria, asked for the missing timezone and exact time-window boundaries, and explicitly stated that no database queries or extraction had occurred.
- The specialist returned JSON inside a Markdown string. This demo did **not** validate a structured-output parser contract. ForgeTDM should distinguish displayed JSON text from schema-validated typed output.

### UX/runtime lessons added by the live run

1. Live canvas, nested trace tree, selected-node input/output and chat need to stay in one workspace.
2. Record repeated model calls and tool/sub-agent parentage explicitly; a single green agent box is insufficient evidence.
3. Surface tool argument schema incompatibilities precisely, and validate contracts before execution where possible.
4. A technically successful planning conversation can still require human clarification. Do not equate workflow success with successful data extraction/provisioning.
5. Retain failed-attempt evidence separately from the corrected run; no silent replay or pretending the first attempt worked.
6. Hosted credentials remain in n8n according to its credential management. Forge's session-only-key promise is separate and must remain enforced.

Live demo editor: https://yash4040.app.n8n.cloud/workflow/G3H6TwJQbu7h73PV

## Shared workbench implementation pass

Implemented a dedicated `/agent-studio` route, using the same renderer and saved-definition
API as `/flow-studio`. Agent Studio filters its library to agent workflows and creates a new
agent draft directly. The legacy API Studio library still opens existing agent flows and URLs
for compatibility. New flow clears the canvas instance, selection, URL and prior run state.

Both canvases now use an on-demand searchable node browser instead of a permanent palette.
Overview is optional; Ctrl/Command selection and Shift marquee selection are enabled. The
Run/Test button remains on Start and in the document toolbar. API and agent node inspectors
share a wide Input / Configuration / Output layout on desktop, with existing data tabs retained
on smaller screens. Output panels show recorded evidence or an explicit empty state, not
invented previews.

The retrieval work is bounded lexical passage ranking for supplied documents, published
entity metadata, or earlier API results. It is **not** embedding/vector-store parity. Added
document upload access/format/budget tests, ranking/empty-evidence/budget tests, a runtime
retrieval-to-agent test and standalone export input-name collision regression. The Python
runtime has matching offline retrieval tests. Linked metadata exports require an explicit
authorized snapshot instead of exporting Forge identity or permissions.

Still pending for the larger n8n-style product: first-class typed attachment graph editing,
recursive manager/sub-agent tool invocation, session-isolated memory, integrated chat/trace
dock and corresponding exporter/runtime parity. Existing sequential agent nodes and nested
HTTP tools must not be described as completing these capabilities. No n8n credentials were
read or copied during this implementation pass.

### Verification for this pass

- Backend agent/session/service/export group: 41 tests passed.
- New retrieval, document input, export collision and retrieval-to-agent group: 12 tests passed.
- API route permissions: 11 tests passed, including document upload as run access rather than definition-edit access.
- Standalone Python: 18 offline tests passed.
- Frontend TypeScript check (`tsconfig.codex-check.json`): passed.
- Six focused browser scenarios passed across runs: new agent creation, new API canvas, admin direct-run inputs/keys,
  fresh-canvas reset, position persistence after reload, and the shared wide inspector/node browser. One cold-route
  navigation timed out; a subsequent run exposed an unnamed close button. Added an accessible name and reran the
  inspector scenario successfully. The screenshots use mocked fixtures, not live customer records or provider calls.
- Visually inspected `frontend/test-results/studio-workbench-final/artifacts/flow-agent-workflow-Agent--91937-sed-searchable-node-browser/agent-studio-wide-inspector.png`.

The existing frontend and backend processes were left running. Backend source changes in this pass have **not**
been deployed by a process restart. No full production build or new live hosted-provider execution was claimed.
