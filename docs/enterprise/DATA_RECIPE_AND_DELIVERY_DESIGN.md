# Data recipes, lookup, cloning, and delivery plugins

Status: **compiled guided requests and four origin receipts implemented**. Self-Service has one "Get test data" screen using generation, indexed search, Business Entity clone, and virtualization. It freezes a typed request and preview for 30 minutes; each preview is consumed once and each run has a durable receipt. Generated runs support JSON, CSV, XLSX, approved API-flow, Kafka, direct HTTP, and Apache Artemis JMS destinations. Network destinations stay unavailable until an administrator configures an allowlisted target. The compiler is bounded to these guided modes; it is not a general arbitrary graph compiler.

## User experience

The current screen has three stages: **Choose a data origin → Choose a compatible destination → Preview and run**. It offers reviewed specifications, indexed existing entities, captured-entity clone, and environment snapshot clone. The advanced Flow Studio remains available for multi-step application setup. A future typed recipe could also compile a request such as “50 failed card payments, with an existing merchant code, POST to the card API” without drawing a flow; the guided screen does not yet interpret that sentence or provide a direct HTTP plugin.

## One typed recipe

The current compiled request stores the chosen origin, destination, count, identifiers, indexed condition, delivery target, preview, fingerprint, owner and expiry. The broader versioned recipe design would also declare:

- Output contract: table schema, JSON Schema/OpenAPI request, or AsyncAPI message; field types and required/optional/default fields.
- Origin for each field: generated value, unchanged constant, queried value, copied field, cloned source value, masked value, or omission.
- Relationships and cardinalities across records and applications.
- Query binding: approved source connection, schema/table/view, selected columns, equality key(s), bounded selection and read mode. The user does not enter arbitrary executable SQL.
- Constraints: uniqueness scope, cross-field assertions, source freshness, PII controls and allowed destinations.
- Reproduction settings: immutable recipe version, request count, seed, source snapshot reference and run identity.

The guided compiler checks source/destination compatibility and reuses the origin's preview. It does not accept arbitrary SQL or user-supplied network addresses. A run claims the preview in a database transaction before any side effect. AI can propose a specification in the existing requirement path, but the reviewer and deterministic compiler decide whether it can run. AI never supplies connector secrets.

## Source operators

1. **Generate**: seeded rules, relational key allocation and cross-field assertions.
2. **Query before**: read an approved set of source rows once into a bounded run snapshot, then match generated keys in memory. Good for small, stable reference datasets.
3. **Query each**: perform a parameterized source lookup for each key, with a pooled connection, index requirement, timeout and rate limit. Good for large or changing reference datasets. Nexus's current matched reference implementation is a bounded first slice; it does not yet pool the per-row connection or prove an index exists.
4. **Entity clone**: start from an authorized captured entity version, allocate new key groups, rewrite internal references and optionally transform selected non-key fields. Reuse the existing Business Entity clone engine and its one-use preview.
5. **Environment clone**: provision a whole database state from a snapshot/bookmark through an engine-specific virtualization adapter. This is distinct from entity cloning and must report actual engine readiness rather than imply all engines are supported.

Multiple target fields may bind to the same source query. A future compiled query node should execute once per run/key and distribute its typed result to all mapped fields. This avoids duplicate database calls when ten payload fields come from one source row.

### Clone choices in the request

The request screen should offer **Copy one entity**, **Copy a selected subset of entities**, and **Copy an environment snapshot** as separate choices. The first two are logical copies; the third requires a supported storage/recovery adapter. For entity copies, the user chooses a captured version, count, target, and optional approved field overrides. Preview shows the full dependency graph, old-to-new key mapping shape, target row counts, and any missing/truncated tables. The run must preserve foreign keys, allocate keys above existing target values, advance target identity/sequence state where required, and emit a per-copy key report plus sample records. A failed or uncertain partial load must block blind replay and require reconciliation. Cloning a reserved entity does not consume or overwrite its original reservation; target copies receive distinct identities and reservation decisions.

This is a proposed common UX, not a claim that Nexus currently supports every clone mode. Today the Business Entity task can clone a captured entity version with new keys after a one-use preview. Subset cloning, arbitrary field overrides, and environment snapshot clone through one recipe are integration work. The existing clone's target sequence/counter behavior needs engine-specific acceptance testing before it can be advertised as safe for subsequent application inserts.

## Delivery plugin boundary

The implemented `DataRecipeDeliveryAdapter` exposes `destination`, `available`, `targets`, and `deliver`. The compiled request checks the adapter's approved targets. HTTP and JMS adapters do not change generated values; their acknowledgments are saved in the shared run receipt. The longer-term interface can add explicit `prepare`, `deliverBatch`, and `reconcile` contracts. Current destinations are:

- **HTTP**: server-approved HTTPS endpoint, or loopback HTTP for testing; one JSON POST per row, bearer token supplied by an environment variable, stable idempotency key, bounded timeout, response-code evidence. No OpenAPI operation mapping or retry is implemented yet.
- **Kafka**: approved cluster/topic, JSON message per row, run ID as key, producer acknowledgment and partition/offset receipts. AsyncAPI/Schema Registry formats are future work.
- **JMS queue**: Apache Artemis Jakarta JMS adapter, persistent text messages in transacted batches, run/record correlation IDs and committed message IDs. JMS topics and other providers are not implemented.
- **File**: JSON/JSONL/CSV/XLSX with a checksum and complete download manifest.
- **Database**: existing governed target loader, including column mapping and target validation.

Connections and credentials belong to deployment configuration, not a recipe or test request. A plugin advertises supported protocols, formats, maximum batch size, transactional behavior and required permissions. Unsupported combinations fail before execution.

## Run ledger and performance

Each guided run records a request key, compiled request fingerprint, origin, delivery target, requested/completed counts, status and typed result. A timeout after an HTTP call or broker send is **UNCERTAIN**, not automatically retried. The HTTP idempotency header and JMS correlation ID let an operator check the destination; automated destination reconciliation is not implemented. Exactly-once delivery is not promised without destination cooperation.

Generation streams bounded batches instead of retaining all records. Independent entities may run concurrently; records for one entity retain their required ordering and Kafka partition key. Query-before snapshots are reused within a run. Query-each uses connection pooling, a prepared statement and a per-key cache in the target architecture. Delivery plugins apply backpressure and expose rate limits. Throughput claims require measured tests with a real API/broker and realistic payload sizes.

## Current Nexus mapping and next implementation slices

| Capability | Current state | Next slice |
| --- | --- | --- |
| Generated JSON | Self-Service Data from test cases | Compile as reusable typed recipe |
| REST delivery | API Flow Studio and direct server-approved HTTP adapter | OpenAPI operation mapping and response assertions |
| Original source values | Reference-table rule, including bounded keyed read-once and query-each modes | Multi-column query node, pooled query-each, source freshness/index checks |
| Entity clone | Business Entity clone task with key remapping and preview | Make clone a recipe origin and support field overrides |
| Database snapshot clone | Engine-specific virtualization paths | Expose only tested engines and verified recovery points |
| Kafka/JMS | JSON Kafka producer and Artemis JMS queue adapter with allowlisted targets and receipts | AsyncAPI/schema contracts and other JMS providers |

## Guided request implementation (November 2026)

- The Self-Service default tab selects Generate, Find existing entities, Clone an entity, or Clone an environment. `/api/self-service/data-recipes/capabilities` advertises compatible destinations. `/compile` saves a bounded, typed, owner-scoped preview, `/compilations/{id}/runs` claims it once, and `/runs/{id}` returns the common receipt. A lost response can be checked with `/compilations/{id}/run` without replaying execution.
- Generate selects a previously reviewed specification, previews five records through the existing engine, then creates an idempotent recorded run. JSON/CSV/XLSX downloads read that recorded run; they do not run generation again. An API destination uses the specification's existing published flow binding and governed flow launch path.
- Find existing entities uses the indexed search and reservation service. A requester with reservation permission can download a key manifest. A requester with governed task permissions can choose **Masked entity JSON**: the screen saves and runs an `INDEX_EXTRACT` task against complete masked capsule versions, then downloads the task's frozen output. A query result with missing or unmasked capture is refused by the extract engine.
- Entity clone delegates to the lifecycle engine's dry-run preview and one-use preview ID. The resulting key mapping is a separate receipt. Environment clone delegates to the existing asynchronous virtualization provider and polls its operation status. Its current screen previews snapshot metadata; full engine readiness is checked at execution.
- Kafka sending is opt-in. Configure `FORGETDM_RECIPE_KAFKA_BOOTSTRAP` and comma-separated `FORGETDM_RECIPE_KAFKA_TOPICS` in the server environment. Local loopback may use `PLAINTEXT`; remote brokers require `FORGETDM_RECIPE_KAFKA_SECURITY_PROTOCOL=SSL` or `SASL_SSL`. For SASL_SSL also set `FORGETDM_RECIPE_KAFKA_SASL_MECHANISM` and `FORGETDM_RECIPE_KAFKA_SASL_JAAS_CONFIG` outside source control. One recorded synthetic run produces at most one delivery per topic; receipts record broker partition and offset. An embedded KRaft broker test sends, consumes, and verifies duplicate-run protection without Docker. The portable app has no persistent broker configured.
- HTTP uses `FORGETDM_RECIPE_HTTP_TARGETS_JSON`, a server-side JSON array of `{id,url,tokenEnv}` entries. The named token variable stays outside source control. The adapter rejects unapproved targets, redirects and non-TLS remote URLs. Its local HTTP receiver test verifies payloads, idempotency headers and uncertain non-success responses.
- Artemis JMS uses `FORGETDM_RECIPE_JMS_BROKER_URL`, `FORGETDM_RECIPE_JMS_QUEUES`, and optional user/password variables. Remote URLs require `sslEnabled=true`. Its embedded broker test verifies transaction commit, JSON body and correlation IDs. The app does not start a broker; a deployment must supply one.
- The common compiler and run ledger are implemented for the four guided origins. Remaining work is a general graph compiler, multi-column lookup node, source snapshot locking across arbitrary queries, richer OpenAPI/AsyncAPI contracts, streaming large runs, and automated destination reconciliation.

## Research basis

- K2View describes rule generation in Broadway LU population flows, separate Pub/Sub actors for Kafka/JMS, and entity clone sequence replacement: https://support.k2view.com/Academy/articles/TDM/tdm_implementation/16_tdm_data_generation_implementation.html ; https://support.k2view.com/Academy/articles/19_Broadway/actors/04_queue_actors.html ; https://support.k2view.com/Academy/articles/TDM/tdm_implementation/05d_tdm_sequence.html
- K2View's load task can clone a chosen entity or the first entity matching task parameters N times, replacing sequences in each copy: https://support.k2view.com/Academy/articles/TDM/tdm_gui/17_load_task_regular_mode.html
- GenRocket describes query-before/query-each blending and receiver-based REST delivery: https://genrocket.helpjuice.com/test-data-queries-g-queries/test-data-queries-overview ; https://genrocket.helpjuice.com/en_US/web-service-receivers/how-do-i-use-the-realtime-test-receiver
- Delphix provisions a writable virtual database from a dSource/VDB snapshot, with refresh and rewind on its timeline: https://cd.delphix.com/docs/latest/virtual-database-vdb-management
- AsyncAPI documents message channels and send operations: https://www.asyncapi.com/docs/concepts/asyncapi-document/structure
