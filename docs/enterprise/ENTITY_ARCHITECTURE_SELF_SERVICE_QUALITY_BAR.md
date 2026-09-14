# Entity Architecture and Self Service quality bar

Status: implementation and qualification in progress, not a market-leadership claim.
Updated: 2026-09-09.

## Product promise

An architect defines a reusable, governed business entity. A tester describes a story or epic.
ForgeTDM turns that requirement into reviewable cases, finds appropriate published architectures,
proposes an enforceable data plan for each case, obtains required approval, and delivers the
requested data with evidence that the actual output satisfies the approved scope.

The tester should understand the requested data, the planned data, and the delivered data.
The architect should be able to understand and change the graph without navigating a wall of
configuration. Neither experience should expose credentials or require database administration
for routine work.

## Industry baseline and intended differentiation

Business-object extraction across related applications and databases is an established capability,
not an optional future differentiator. The published IBM Optim description explicitly covers
federated extraction and relationship integrity. This is the baseline for ForgeTDM's coordinated
extraction work. [IBM Optim](https://www.ibm.com/products/optim-test-data-management)

Physical and logical table relationships, reusable entities, column filters, policies, and saved
execution plans are established TDM concepts. ForgeTDM must make these understandable and dependable
through a single governed workflow. [Informatica TDM operations](https://docs.informatica.com/data-security-group/test-data-management/10-5-8/_user-guide_test-data-management_10-5-8_ditamap/introduction_to_test_data_management/tdm_process/define_data_masking_and_data_subset_operations.html)

The intended additional value is requirement-to-case-to-data traceability and evidence-driven
agent assistance. Agent quality must be evaluated against actual outcomes, with bounded tool access,
human checkpoints, and repeatable evaluations. Agent count alone is not a quality metric.
[Anthropic agent patterns](https://www.anthropic.com/engineering/building-effective-agents),
[agent evaluation guidance](https://www.anthropic.com/engineering/demystifying-evals-for-ai-agents)

These are published capability references, not independent comparative performance measurements.

## UI quality requirements

UI quality is a release requirement for both products, with dedicated visual and interaction
verification. It is not inferred from backend test results.

- Canvas-first architecture: one clear document toolbar, readable application groups and full table
  names, contextual edge/table actions, a searchable navigator, and discoverable Fit/Locate controls.
- Progressive disclosure: table/column intelligence, rule libraries and mapping editors open in
  focused panels; dense technical settings do not permanently consume the working canvas.
- Search-first choice controls for databases, schemas, tables, entities, functions and saved jobs;
  short mutually exclusive decisions use explicit buttons or segmented controls when appropriate.
- One obvious primary action per workflow stage, with clear prerequisites and a visible recovery
  action for errors. Review and published states must be visibly distinct from editing states.
- Result-first Self Service: a readable per-case promise, progress and actual downloadable output;
  source provenance, policy evidence and logs remain accessible in expandable details.
- Consistent typography, spacing, colors, icons and terminology across architecture, planning,
  monitoring, requirements and results. Badges communicate distinct meanings rather than duplicating
  nearby text. Narrow layouts must not clip actions, collapse labels or overflow the whole page.
- Keyboard reachability, visible focus, meaningful control labels, appropriate contrast, and no
  status conveyed only through color. Selection and loading states must remain understandable.
- Visual regression fixtures include empty, loading, populated, published, editing, permission-denied,
  partial failure, expired download and mixed extraction/generation cases at multiple viewport sizes.
- User walkthroughs must test whether someone can create an entity and obtain the correct test-case
  data without the implementer explaining hidden prerequisites.

## Acceptance gates

| Area | Required outcome | Evidence before claiming completion |
| --- | --- | --- |
| Canvas usability | New/Open/Edit are obvious; all added tables appear; search and Locate find any application/table; published graphs are protected | Browser tests plus a user walkthrough on real metadata |
| Graph fidelity | Exact source/target columns survive draw, save, reload, collapse and layout; relationships retain direction and provenance | Persistence tests and exact port assertions |
| Scalable graph | Large metadata sets remain navigable; expensive work is bounded and responsive | Measured timings, memory and interactions on declared hardware with 50/200/500-table fixtures |
| Per-case understanding | Every case retains its own mode, entity, count, criteria, output and unresolved questions | Reviewed requirement corpus with regression and repeated hosted-model trials |
| Data scope | Typed and semantic criteria are enforced; unsupported or ambiguous requirements stop for clarification | Positive, negative, compound, temporal and ambiguity tests against returned records |
| Cross-database integrity | One root-key scope drives all member extracts; required relationships remain intact | PostgreSQL/Oracle test including absent children, cycles and one failed application |
| Generation | Exact count semantics, reproducibility/fresh identity, insertion collision handling and scenario constraints are enforced | Output-level assertions for keys, uniqueness, distributions and every declared business constraint |
| Output contracts | User sees format, count scope, tables and expected files before approval; downloaded content matches them | XLSX/CSV/JSON/SQL parse-back tests; additional formats need their own schema validators |
| Governance | Published versions, visibility, privacy actions, independent approval and current permissions are enforced at launch and download | Adversarial access, stale revision, revocation and payload-tampering tests |
| Recovery | Partial results are honest; restart/retry does not duplicate work; interrupted claims are reconciled | Crash/retry/concurrent-launch tests with durable state and compensating actions |
| Processing efficiency | Work streams or batches with bounded memory; cancellation, timeouts and concurrency limits are effective | Increasing-volume and fault-injection runs with resource measurements |
| Observability | Parent/case/application/table status, counts, rejection reasons and reconciliation evidence can be traced to one release | End-to-end trace and retention tests; logs exclude secrets and sensitive record payloads |
| Learning | Reviewed corrections improve future matching without rewriting policy or silently changing released definitions | Versioned feedback, tenant isolation, regression evaluation and rollback evidence |

Performance targets must identify hardware, engines, concurrency and dataset shape. A mocked UI
test, row-estimate label, or unit test cannot establish production throughput or agent accuracy.

## Representative release scenario

Use a synthetic banking fixture and a requirement such as: "Find 50 cards associated with failed
transactions in the last seven days and deliver an Excel workbook. Also create 20 new card test
records for a separate scenario using the approved generators."

Before execution, clarify whether "50 cards" means distinct cards or transactions, which timestamp
and time zone define the seven-day window, what status field is authoritative, and how to handle
fewer than 50 matches. Do not guess these details when the approved architecture does not resolve them.

Acceptance includes:

1. Separate EXTRACT and GENERATE cases, linked to their supporting story and acceptance criteria.
2. A visible architecture/version, exact count semantics, filters, privacy actions and delivery
   manifest per case. Generation explains whether the count is per table or per business object.
3. Independent approval of the immutable scope with appropriate permissions for both cases.
4. Extracted roots satisfy the approved predicate and related rows follow the governed graph.
5. Generated rows satisfy the published rules and the scenario's enforceable conditions.
6. Workbook contents, relationships, counts and checksums match the completed case's evidence.
7. A failed application, missing approval, unsupported predicate, inaccessible artifact or partial
   count is visible and cannot be represented as a fully successful result.
8. A revised requirement cannot reuse the previous revision's result as its own.

## Delivery order

1. Complete the current canvas, plan and per-case Self Service regression pass.
2. Close processing-correctness and durable recovery gaps before widening supported scenarios.
3. Implement coordinated root-key extraction across applications and output-level contract checks.
4. Add reviewed scenario-specific generation and additional format adapters with validators.
5. Qualify real hosted analysis, live PostgreSQL/Oracle workflows and performance on representative
   datasets; record actual measurements and remaining failure cases.
6. Add governed learning and broader connectors only with tenant isolation and regression gates.

Normal backend/database start, restart and target-mutating qualification remain operator-controlled.
The isolated frontend test server does not authorize those actions.

See the [current implementation review](../testing/ENTITY_ARCHITECTURE_SELF_SERVICE_REVIEW_2026-09-09.md)
for verified work and current limitations. Items in this quality bar are acceptance requirements,
not claims that all functionality already exists.
