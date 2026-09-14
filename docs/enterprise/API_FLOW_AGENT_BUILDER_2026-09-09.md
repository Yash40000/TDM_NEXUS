# Flow Studio: API workflows and bounded AI agents

Implemented and verified in the canonical C: workspace on 2026-09-09. This extends the visual graph milestone, not full n8n feature parity.

## User workflow

1. Open Flow Studio and choose **New flow** → **API workflow** or **AI agent workflow**.
2. API workflows use HTTP, field maps and conditions. Agent workflows run one conversation, with optional declared HTTP tools. An agent without tools/HTTP nodes needs no application connection.
3. Configure the agent's provider, exact model ID, instructions, mapped inputs, typed response fields, iteration limit and optional tools. Model/tool capabilities are visible on the agent card, separate from execution edges.
4. Save, validate and publish. Use **Run / Test** either on **Start** or in the top action bar. This opens the governed run request; it does not bypass approval.
5. Review inputs and hosted-data consent, request approval, approve with the configured authority, then launch. Agent keys are entered in a launch-only password drawer, per frozen agent node.
6. Follow recorded agent/model/tool events in the visual run and timeline. Successful mapped output is downloadable as CSV, JSON or XLSX.
7. **Download Python** exports the published version as a ZIP containing an independent Python CLI, local HTTP backend, workflow, placeholder inputs, tests and usage instructions.

## Scope and boundaries

- New `AGENT` flow kind: one conversation, `count=1`, `maxRecords=1`, explicit acyclic graph. Agent nodes can consume declared inputs and guaranteed earlier-node outputs, enabling agent chains. Existing `AI_TASK` preparation remains compatible.
- Hosted providers: OpenAI and Groq, fixed HTTPS endpoints. Model IDs are editable but must support the Chat Completions tool protocol. No silent model fallback or local model startup.
- Tool loop: at most six declared tools per agent, one call per model turn, 1–8 iterations including final response, 16 model calls and 12 tool calls per run. Tools have exact typed scalar arguments, relative application paths, expected HTTP status and explicit scalar response projections.
- Application destinations remain deployment-approved connections. POST/PUT tools require designer opt-in, immutable run approval and current write permission. Repeated identical writes are blocked; uncertain outcomes are not automatically replayed.
- `needsReview=true` stops downstream execution. Prior successful tool effects are not rolled back. Model prose is not chain-of-thought evidence; only validated result/action metadata is exposed.
- Credentials are not stored in definitions, run state, audit entries, browser storage or exported code. Browser fields clear on submission/close; worker-owned character arrays are cleared on completion/rejection. This is not a claim of forensic memory erasure: browsers, JSON parsing and HTTP libraries create transient string copies.
- Hosted providers receive the authentication key and approved content over TLS. Their account limits, billing and retention terms still apply. OpenAI requests explicitly use `store:false`. Forge's content guard remains conservative and rejects apparent secrets, PII and high-entropy values.
- No arbitrary shell/code tools, unrestricted URLs, custom provider endpoints, RAG/memory store, general autonomous delegation, webhooks, schedules or durable agent resume are implemented by this milestone.

## Python export

The ZIP is executable source, not a JSON-only export or a wrapper that requires the Forge server. It needs Python 3.10+ standard library, plus access to the configured application/model APIs. Export rejects unsupported providers/generators rather than pretending to implement them.

Saved default inputs and server credential references are removed. Application base URL is a non-authorizing hint. The standalone process requires its own explicit approval, exact destination allowlist, separate write and hosted-consent flags, and user-supplied credentials. It runs outside Forge RBAC/encrypted retention. Its local SQLite journal is plaintext and needs local access/retention controls. Uncertain calls are not replayed automatically.

Python fictional name generators use a small corpus, not Java generator distribution/PRNG parity. The built-in banking demo's US/ANY name configuration is supported. See the packaged README for all supported generators and limits.

## Retained examples

Published, **not yet executed against a live hosted model**:

- `8a90dd18-6be7-49fa-b080-d502c4815904`: **Agent demo - standalone requirement assistant**.
- `c5e52279-7760-4679-9ac7-442cdf988915`: **Agent demo - inspect a failed banking card**; one read-only banking-demo tool. Review/update the `since` input before running later.

Real banking API execution evidence retained in Forge:

- Creation flow `bd544335-c956-432e-befb-2d247b648bda`, run `2a40126a-f739-4106-bc7f-d445bf18abbd`: 3 linked records, 12 passed events.
- Mining flow `1d5e8b03-3e90-477a-bc00-af38cd0ce849`, run `05c512a5-a0b7-427b-bb15-0a9ba0570e90`: 50 distinct FAILED cards from the last seven days, 53 passed events; CSV/JSON/XLSX downloads verified.
- Branching flow `10ade466-d76b-4ddb-b965-2bbe9a8cb528`: true run `d68c2c7f-a7f8-4b44-8d9b-be43bea8c5b3`, false run `11364dd7-f149-45a8-8b57-b725820bcbf5`, each 2 records.

Existing user-published AI preparation starter was preserved; test installation no longer assumes an existing starter must still be a draft.

## Verification

- Backend: 203 focused Flow/Banking tests passed; 3 additional Python-package tests passed. Clean compilation succeeded.
- Browser: 14/17 passed initially; the three failures passed on focused rerun after fixing a duplicate React sibling key and scoping output-download assertions separately from code export. Start-node launch, approval, key clearing, tool evidence, graph interactions and review states covered.
- Live authenticated app: all 3 scenarios passed (agent starter/export, real banking create/mine, both graph branches). Hosted AI was not called by those live tests.
- Downloaded and extracted Python ZIP: all 16 included tests passed, including a real loopback HTTP chain, CLI JSON output, agent-loop fixtures, privacy checks and no-replay behavior.
- Frontend TypeScript check and scoped ESLint passed after the final changes.
- Backend readiness `UP` on 8090, app backend on 8088, frontend login HTTP 200 on 3000. Services left running.

Official interface references informing the implementation: [OpenAI function calling](https://developers.openai.com/api/docs/guides/function-calling), [Groq local tool use](https://console.groq.com/docs/tool-use/overview), and [n8n AI Agent](https://docs.n8n.io/integrations/builtin/cluster-nodes/root-nodes/n8n-nodes-langchain.agent/). These are protocol/interaction references, not claims of product equivalence.
