# Flow and Agent Studio completion checklist

This is an implementation acceptance checklist, not a claim of n8n or LangGraph parity.
The running Forge executor is Java; the exported standalone executor is Python.
Neither currently embeds LangGraph. Equivalent behavior must be tested independently.

## Delivery order

1. Bounded repeat execution, validation, trace, export parity, and deployment.
2. Durable execution cursor, explicit human-review decisions, restart-safe resume,
   and no replay of uncertain application writes.
3. Parallel forks/joins with isolated branch state and deterministic merge rules.
4. Extensible connector registry and MCP; native connectors with real authentication,
   operation schemas, permission checks, errors, trace and export parity.
5. Live hosted-provider acceptance run using user-supplied ephemeral credentials.

## LangGraph concept coverage

Reference index: https://docs.langchain.com/oss/python/langgraph/llms.txt
Index discovery: https://docs.langchain.com/llms.txt
The section index reports 43 pages. The section index itself could not be fetched
through the web reader during this review; do not describe all 43 pages as read.

| Concept | Forge coverage / acceptance remaining |
| --- | --- |
| Graph compilation, START/END, nodes and edges | Implemented bounded graph validation |
| Input/output/internal state schemas | Explicit inputs, typed AI output and field bindings; no general user-defined state schema |
| Reducers and concurrent updates | Missing; needed before parallel shared-state execution |
| Conditional routing | True/false conditions implemented |
| Cycles and recursion limits | One bounded repeat region verified by compiler/runtime tests; arbitrary/nested cycles unsupported |
| Dynamic Send/map-reduce | Missing |
| Command update/goto/resume | Missing general equivalent |
| Runtime context vs persisted state | Credentials are session-only; context deliberately scoped |
| Graph migrations | Frozen run definitions exist; suspended-run migrations unsupported |
| Subgraphs | Bounded specialist delegation exists; general reusable subgraphs missing |
| Multi-agent orchestration/handoffs | Tool-based delegation exists; general supervisor/handoff patterns limited |
| Checkpointers / thread identity | Encrypted run state and durable cursor; explicit agent-review resume tested across service reconstruction |
| Checkpoint history and time travel | Missing; must never silently replay external writes |
| Interrupts / human review | Explicit agent-output review and continuation tested; general arbitrary-node interrupts remain missing |
| Durable execution / task results | Cursor and safe-boundary recovery code exists; general crash-injection/uncertain-write recovery acceptance remains incomplete |
| Retry policies / timeouts / error handling | Bounded timeouts; uncertain writes stop; configurable retry policies missing |
| Short-term memory | Same user, flow/version, bounded exchanges, 24-hour scope |
| Long-term stores / semantic memory | Missing |
| Streaming updates / tasks / checkpoints | Recorded-event polling; native event stream and token streaming missing |
| Node caching | Missing; needs user/tenant/version-safe cache keys |
| Functional API / entrypoint / task | Not exposed by visual builder; Python runtime is custom |
| Async / concurrent supersteps | Missing parallel execution semantics |
| Observability and evaluations | Run trace exists; repeatable evaluation datasets and scorecards missing |
| Deployment, authentication, retention | Forge RBAC, frozen approvals, 45-day evidence retention; export has separate local policy |

## Official references reviewed

- https://docs.langchain.com/oss/python/langgraph/overview
- https://docs.langchain.com/oss/python/langgraph/graph-api
- https://docs.langchain.com/oss/python/langgraph/persistence
- https://docs.langchain.com/oss/python/langgraph/interrupts
- https://docs.langchain.com/oss/python/langgraph/streaming
- https://docs.langchain.com/oss/python/langgraph/use-subgraphs
- https://docs.n8n.io/integrations/builtin/cluster-nodes/root-nodes/n8n-nodes-langchain.agent/tools-agent/

## Connector acceptance

HTTP tools and specialist-agent tools are present. A native connector is not done
until its operations, credentials, policy checks, read/write semantics, pagination,
error handling, runnable Python export and tests exist. A generic HTTP call is not
a native Jira/Oracle/ServiceNow connector. RAG currently uses lexical retrieval,
not embeddings or a vector-store connector. MCP is not yet implemented.

## September 9 follow-up

- Document knowledge tools attach to an agent's Tool port, search a run-scoped `.md`
  input and return bounded cited evidence. Java and Python mocked-provider tests pass.
- Gmail, Outlook, Teams, Tavily and Firecrawl operation presets use reviewed managed
  HTTP connections with separate target IDs. These are NOT native OAuth connectors;
  real authenticated provider acceptance, pagination and empty-response normalization
  remain prerequisites before claiming production readiness.
- `/test-library` provides versioned downloadable Playwright, WebdriverIO,
  Selenium Java and k6 starter projects from `src/main/resources/test-projects`.
  They are download-only; managed workers, scenario authoring, DB/assertion nodes,
  Forge entity release provisioning, report ingestion and AI test generation remain
  integration work. No load test was run on the developer workstation.

## UI acceptance

- Compact canvas header and floating graph controls: focused browser checks passed.
- Inline model/memory/tool plus buttons: attachment persistence browser check passed.
- Validation banner hide/reopen: implemented; regression test added.
- Hiding errors must not make an invalid flow publishable or executable.

No blanket enterprise-complete or full n8n/LangGraph coverage claim is justified.
