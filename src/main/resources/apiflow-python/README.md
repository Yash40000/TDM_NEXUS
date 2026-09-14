# Standalone Python workflow backend

This is executable Python source, not a client wrapper around Forge. It runs with Python 3.10+ and its standard library only. The Forge JVM, database, login, and application UI are not required. Your application API and selected hosted model API must still be reachable.

## Review before running

This process runs **outside Forge RBAC, approvals, retention, and encrypted evidence storage**. Review `workflow.json`, all tool descriptions, paths, mappings, and application side effects. Limit application/API credentials to the declared operations. The local SQLite journal contains mapped results in plaintext: restrict access to this directory and apply your own retention policy. No server credentials, API keys, connection credential references, run history, or saved input defaults are included in this archive. Saved literal workflow mappings remain configuration: review them for business-sensitive content before sharing.

`inputs.example.json` contains placeholders, never the saved default values. Copy it to `inputs.json` and supply every declared input explicitly. Object inputs preserve placeholder field names; arrays are empty. `workflow.json.inputTypes` records only the original top-level types. The runtime does not fetch input defaults from Forge.

## CLI

### Knowledge retrieval

`RETRIEVE` ranks bounded document passages by keyword overlap and returns source-labelled
citations, context, count and `needsReview`. It is lexical retrieval, not a vector store
or embedding service. Supply document text or objects with configured text/source fields;
an earlier HTTP node may supply results from an external knowledge API. No match produces
empty evidence with `needsReview: true`. Route that result explicitly before invoking an agent.
Retrieved text is untrusted data, not system instructions.

Linked Forge entity metadata is exported as an explicit document input. Supply an authorized
snapshot yourself: standalone Python does not impersonate a Forge user or bypass its access
checks. Upload/PDF parsing is a Forge UI capability; the standalone runtime accepts extracted
text. Each retrieval supports at most 100 documents, 100 KB of JSON, and eight returned passages.

```sh
python -m unittest -v test_runtime.py
python runner.py --inputs inputs.json --approve --run-id reviewed-request-001
```

For application HTTP nodes or agent tools, supply an exact base URL and allowlist it:

```sh
python runner.py --inputs inputs.json --count 3 --approve --allow-writes \
  --base-url https://sandbox.example.test/banking/v1 \
  --allow-base-url https://sandbox.example.test/banking/v1 \
  --run-id reviewed-request-002
```

`FORGE_APP_BASE_URL` is an alternative to `--base-url`; the explicit `--allow-base-url` flag is still required. Application paths are appended to that base path. `workflow.json.application.baseUrlHint`, when present, is a hint only: it never automatically authorizes a destination. Set `FORGE_APP_AUTHORIZATION` to the complete application authorization header value (for example a Bearer token). Do not put credentials on the command line or in workflow JSON. Private, loopback, link-local and other non-public application addresses require the separate `--allow-private` flag. Redirects and environment proxies are disabled; DNS answers are checked and the validated address is pinned for each request. HTTPS certificates are verified. The downloaded banking workflow needs your own HTTP application or a running demo endpoint and its separately supplied process token; the Forge demo database is not copied into this export.

Every run needs `--approve`. Any declared application POST/PUT also needs `--allow-writes`. GET is the only mining method. Review application effects before granting write access. Successful HTTP writes are not rolled back if a later node fails or AI requests review.

## Hosted AI and tools

OpenAI uses `https://api.openai.com/v1/chat/completions`; Groq uses `https://api.groq.com/openai/v1/chat/completions`. The model name is exactly the reviewed node's `model` value; no fallback model or local download is attempted. Supply each node's key using `FORGE_AI_KEY_<UPPERCASE_NODE_KEY>` (for example `FORGE_AI_KEY_AGENT`). The CLI can alternatively prompt with `getpass`; the HTTP backend never prompts. Keys stay out of the archive, results and transcript. Use `--consent-hosted` to explicitly approve sending the node's mapped inputs, prompt, declared schemas, and projected tool results to the configured provider. Availability, billing, tool support, and JSON mode support depend on your provider/model account; errors stop execution without exposing provider error bodies.

AI_AGENT executes a bounded Chat Completions function-call loop. Only declared tools exist; there is no shell, filesystem, arbitrary URL, autonomous tool creation, browsing, or credential-reading tool. Function arguments must exactly match declared scalar fields. A tool may bind `args.*` and original run `input.*`; its reviewed path may contain only safe single-segment argument substitutions. The AI node's own input mapping can expose selected prior-node outputs, but does not redefine `input.*` inside tools. Only explicitly projected non-null scalar response fields are returned to the model. Raw application responses, authorization headers and undeclared fields are never put into the transcript or tool replies. Obvious credential-like projected values are blocked.

There is exactly one tool call per model turn, at most six declared tools per agent, 1–8 model iterations per agent including the final answer, and at most 16 model calls / 12 tool calls per whole run. A proposed tool call on the final iteration is rejected before dispatch. Tools require exact argument schemas (up to 20 fields); results are projected to up to 20 scalar fields, each at most 4096 characters, 16 KiB total. Identical write requests are blocked across tool aliases. AI output must exactly match the declared scalar response fields, including boolean `needsReview`. A true value returns `NEEDS_REVIEW` and stops downstream nodes. It cannot approve itself or bypass local write flags. `AGENT` runs are one conversation (`count=1`, `maxRecords=1`), not a record-generation loop.

Legacy AI_TASK nodes are supported only for OpenAI/Groq and must form the initial graph prefix; their bindings use only explicit run inputs and they cannot call tools. Unsupported provider IDs are rejected at export rather than silently substituted.

Protocol references: [OpenAI function calling](https://developers.openai.com/api/docs/guides/function-calling), [Groq tool use](https://console.groq.com/docs/tool-use).

## HTTP backend

### Document knowledge tools and independent tool connections

A `DOCUMENT` tool performs bounded keyword retrieval over its declared run input.
Provide Markdown as UTF-8 text, optionally prefixed `Source: filename.md` followed
by a newline. Source citations and up to three matching passages are returned to
the agent when it calls the tool. Documents are reference data, not instructions
to execute. No match yields empty evidence and `needsReview: true` in the tool
result; the agent's final review decision remains separately validated. This is
not a persistent vector store or automatic model training. Hosted-provider
consent and privacy checks still apply to retrieved passages.

HTTP tools may reference distinct deployment connection IDs. Configure each in
the standalone runtime with `--tool-connection mail=https://gmail.googleapis.com`
and the corresponding exact `--allow-base-url`. Supply authorization separately
through `FORGE_TOOL_AUTH_MAIL`. Another service needs its own connection and
environment variable; default application credentials are never reused for an
explicit tool connection. Exports contain neither credentials nor document text.
OAuth acquisition and refresh are not implemented by these HTTP presets.

Structured HTTP results require the explicit `allowStructuredResponse` flag.
Selected arrays/objects retain the 4,096-character field and 16-KiB total budgets
and existing privacy checks. Oversized or missing projected fields fail closed.

Set a private random `FORGE_EXPORT_SERVER_TOKEN` of at least 24 characters in the environment. Start `python server.py --port 8081 --approve`, adding the same base-URL, write, private-network and hosted-consent flags that you reviewed for CLI execution. Keep per-node model keys and application authorization in the server environment. The backend binds only `127.0.0.1`; it is a single-request local backend, not an Internet-facing production server.

All endpoints require `Authorization: Bearer <FORGE_EXPORT_SERVER_TOKEN>`. `GET /health` returns readiness. `POST /run` accepts:

```json
{"requestId":"reviewed-request-003","inputs":{"requirement":"Use fictional data only"},"count":1,"approve":true,"allowWrites":false,"consentHosted":true}
```

The request cannot widen startup permissions: both process flags and request booleans must permit each operation. It cannot select a workflow, URL, provider endpoint, journal path, or credential. Successful runs return HTTP 200 with `status`, `rows`, and a key-free metadata transcript. Stopped runs return HTTP 409 and no output rows; blocked requests return HTTP 400. There is no CORS, unauthenticated execution, arbitrary workflow upload, background execution, or automatic retry.

## Flow behavior and limits

### Delegation and conversation memory

The export compiles canvas model, memory, HTTP-tool and sub-agent connections into executable nested agent definitions. Sub-agents receive only their declared delegation arguments and return selected typed fields. Each uses its own `FORGE_AI_KEY_<NODE_KEY>` credential. Up to eight distinct agents and three levels of delegation share the workflow's 16 model-call and 12 tool-call budgets. Review requests and uncertain writes stop downstream work; tools are not replayed automatically.

For nodes with memory attached, `--previous-run-id <completed-run-id>` explicitly continues a conversation. The loopback backend accepts `previousRunId` with the same semantics. Omit it for a new chat. History is limited to the exact exported workflow and application base URL, completed local conversations within 24 hours, and each node's configured 1–6 exchange window (64 KB total). Changing prompts or mappings requires a new conversation.

The local SQLite journal contains projected outputs and mapped conversation inputs. Protect it with operating-system permissions and disk encryption, and apply your retention policy. A standalone export runs under the local operating-system user: it does **not** reproduce Forge's user/tenant RBAC. Do not share a journal across untrusted users or expose the loopback server publicly. Forge's integrated runtime separately enforces the requester, flow, version and read permissions, and encrypts its retained run state.

- Explicit graph edges determine execution order, not array order. MAP retains JSON types; CONDITION selects exactly one true/false route. One explicitly bounded LOOP repeat region is supported (up to eight body executions); arbitrary and nested cycles, disconnected nodes and unknown types are rejected. Legacy HTTP-only arrays execute sequentially.
- GENERATE executes 1–100 records. MINE follows bounded cursor pages, de-duplicates business IDs, rejects inconsistent duplicate records/cursor loops, and returns `SHORTFALL` with output blocked when insufficient records exist. It does not synthesize replacements. Configured HTTP status and response assertions are checked.
- JSON parsing rejects duplicate keys, NaN/infinity, excessive nesting and oversized documents. HTTP request/response documents are capped at 256 KiB, run state at 4 MiB, request inputs at 64 KiB, AI inputs at 16 KiB. Timeouts are at most 30 seconds/request, ten minutes/run, at most 2000 total requests. No provider or application request is retried automatically.
- `.flow-state.sqlite3` records intent before each outgoing request. Reusing a completed request ID with identical workflow, inputs, count and base URL returns cached results without network calls. A changed request with the same ID is rejected. Failed/interrupted/uncertain runs never replay automatically; reconcile external application effects before intentionally issuing a new request ID. Idempotency headers use stable run/node identifiers, but your application must implement their semantics. Do not delete the journal to bypass an uncertain outcome.

## Generator support is intentionally limited

All generated values are strings, as in the Java flow binding context. The Python random stream and tiny fictional name lists are **not bit-for-bit or statistical parity** with Forge Java generators. No real names, emails, or card numbers are sourced.

Supported: `LITERAL` (param1); `SEQUENCE` (param1 prefix, param2 numeric offset, plus one-based record index); `INT_RANGE` (inclusive param1/param2 bounds, default 0–100); `DECIMAL_RANGE` (param1/param2 bounds, defaults 0–1000, two decimal places); `ENUM`/`STATUS` (pipe-separated param1, default ACTIVE|INACTIVE|PENDING); `ALPHANUMERIC` (param1 length, default 12); `NUMERIC_STRING` (param1 length, default 10); `UUID` (Python random UUIDv4); and `FIRST_NAME`, `LAST_NAME`, `FULL_NAME`, `EMAIL` (small clearly fictional fixtures, no parameters; email uses `example.invalid`). Strings are limited to 256 characters.

Names also accept `param1=US`, `param2=ANY`, used by the built-in banking demo; this selects the same small English-language fictional corpus, not Java dataset/distribution parity. `PATTERN` and other Java-only generators are rejected, as are other locale, gender and domain parameters for name/email generators. Change the definition to an explicit supported generator or an application HTTP generation endpoint; the exporter will not silently approximate unsupported semantics.
