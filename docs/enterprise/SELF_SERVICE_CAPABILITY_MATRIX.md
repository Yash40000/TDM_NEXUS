# Enterprise Self-Service Capability Matrix

This matrix is an implementation and evidence checklist, not a marketing claim. Vendor behavior was checked against the official K2View and GenRocket material linked below.

| Capability | ForgeTDM status | Evidence |
|---|---|---|
| Governed product catalog | Implemented | Unified DataScope, Synthetic, Mapping, Reservation, and virtual-data products in `/api/self-service/v2/catalog`. |
| Safe request questionnaire | Implemented | Product-owned questionnaire, environment allowlist, purpose, test type, volume, variety, delivery, schedule, and reservation inputs. |
| Maker-checker approval | Implemented | Requester cannot approve their own request; approve/reject decisions are immutable events. |
| Guardrails | Implemented | Maximum volume, reservation duration, environment, enabled state, and artifact approval checks run server-side. |
| Fulfillment | Implemented | Launches the real DataScope, Synthetic, Mapping, Reservation, Provision/Refresh/Rollback engines. |
| Request lifecycle | Implemented | Draft-free request, approval queue, scheduled/ready/running/completed/failed/cancelled status and comment timeline. |
| API and runner support | Implemented | REST endpoints and token-safe shell launch/status commands. |
| Versioned products | Implemented | Published artifacts retain product settings and source artifact/version references. |
| Reservation/refresh/rollback | Implemented | Governed reservation and virtual data lifecycle product types. |
| Notifications and audit | Implemented | Order events, comments, audit events, and existing platform webhook integration. |
| Test Domain | Implemented foundation | Pins a discovered topology version/hash, exposes human-readable relationships, and binds governed artifacts plus an approved execution product. Rich Business Entity/privacy certification remains next. |
| Scenario Blueprint | Implemented | Typed preconditions, event, outcomes, coverage, questionnaire, delivery and verification contracts with immutable version snapshots. |
| Intent-to-data compiler | Implemented deterministic slice | Compiles a selected Blueprint and structured tester Mission into the existing Self-Service engines. Private free-text grounding through Forge Data Store remains planned. |
| Coverage Composer | Implemented core | Baseline, boundary, negative, state-transition, and bounded pairwise cases with de-duplication and explicit warnings. Equivalence, decision tables, and exclusion constraints remain planned. |
| Ready-to-Test Pack | Implemented technical foundation | Retains scenario handles, expected outcomes, engine/reject/topology/coverage verification, lineage, reservation, and reset capability. Physical entity handles and fixture downloads remain planned. |
| Epic/story Requirement Studio | Implemented Phase 1 | Durable manual and unverified normalized-snapshot intake, immutable revisions, five-role analysis evidence, stories/tests, per-case data plans, published-entity evidence, typed criteria proposals, questions, exact outcome manifest, maker-checker review, and curated feedback candidates under `/api/agent/requirements` and `/self-service`. It has no execution side effects. |
| Live work-management connector | Implemented Phase 2 foundation | Governed Jira Cloud, Azure DevOps, ServiceNow, and fixed normalized REST adapters provide bounded preview and atomic immutable import through deployment-owned HTTPS/base/project/type/path allowlists and credential aliases. DNS/IP pinning, redirect blocking, absolute/response limits, expiring single-use preview leases, policy/version/hash revalidation, RBAC, and audit are enforced. No webhook/poll synchronization or vendor-account certification is claimed; normalized user imports remain `API_UNVERIFIED`. |
| Requirement-to-execution bridge | Not yet enabled | An approved requirement revision does not launch Scenario Fabric or provisioning. First freeze the typed criteria overlay and delivery receiver into the Business Entity execution-plan fingerprint so launch cannot substitute a different filter or destination. |
| Requirement-driven output manifest | Implemented Phase 1 | Shows root/related counts, entity version/fingerprint, privacy, destination, exact format/media/schema/serialization, representative redacted shape, retention statement, assumptions, and blockers. Current executable receivers are reflected honestly. |
| XML/XSD and DataScope file/API delivery | Not implemented | XML/XSD serialization is blocked. Extract/subset/mask/hybrid delivery remains database-only; non-database receivers are blocked rather than silently substituted. |
| Governed agent learning | Implemented candidate boundary | Feedback creates owner-scoped, de-identified steward candidates with evaluation/expiry/rollback evidence. Promotion remains deliberately inactive in live retrieval until the knowledge store gains matching tenancy, expiry, evaluation, and rollback enforcement. |
| Shared-schema SaaS tenant isolation | Not claimed | Current supported model remains deployment-per-client. Certification requires isolation and penetration evidence. |
| Vendor-certified connector breadth | Not claimed | Optional JDBC connectivity is tracked separately from certified, load-tested connector support. |

The target-state product design and implementation sequence are defined in
`docs/enterprise/FORGETDM_SCENARIO_FABRIC_BLUEPRINT.md`.

## Vendor references

- K2View test data management: https://www.k2view.com/solutions/test-data-management-tools/
- K2View TDM overview: https://support.k2view.com/Academy/articles/TDM/tdm_overview/01_tdm_overview.html
- K2View version 10 self-service and AI capabilities: https://www.k2view.com/k2view-version10-intro/
- GenRocket G-Portal: https://www.genrocket.com/wp-content/uploads/2024/11/Data-Sheet-G-Portal-2306-01.pdf
- GenRocket G-Questionnaire: https://www.genrocket.com/wp-content/uploads/2024/11/Data-Sheet-G-Questionnaire-2306-01.pdf
- GenRocket solution overview: https://www.genrocket.com/wp-content/uploads/2024/11/GenRocket-Solution-Overview-2312-01.pdf
