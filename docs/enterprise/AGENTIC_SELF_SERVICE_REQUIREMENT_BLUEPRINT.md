# Agentic Self-Service Requirement Blueprint

Document owner: Product Engineering
Status: Phase 1 foundation and Phase 2 governed provider-neutral intake implemented
Audience: Product, QA, TDM, Security, and Platform Engineering
Last reviewed: 2026-08-23

## 1. Product promise

A tester can paste an epic or story, enter it manually, or import an immutable
snapshot from an approved work-management API. ForgeTDM turns that requirement
into reviewable stories and test cases, determines the data each case needs,
matches a published Entity Architecture, and presents an exact delivery contract
before anything can run.

The product promise is not merely "an execution succeeded." Before approval the
requester must be able to answer:

- Which stories, acceptance criteria, and test cases will be covered?
- Will data be generated, extracted, masked, passed through, or combined?
- How many root business objects are requested, and how many related rows are
  estimated?
- Which published entity version and request-only criteria overlay will be used?
- Where will the result land, in which format, with which schema and filename or
  API contract?
- Which assumptions, unsupported combinations, approvals, privacy controls, and
  verification checks apply?

## 2. Governing architecture

```text
Manual/API requirement snapshot
            |
            v
Requirement orchestrator
   |        |          |          |
   v        v          v          v
Test     Data-plan   Policy    Verification
design   specialist  reviewer  specialist
   \        |          |          /
    +-------+----------+---------+
            |
            v
Deterministic contract compiler
            |
            v
Human review -> immutable approved revision
            |
            v
Scenario Fabric -> pinned Entity Architecture plan -> existing execution engine
            |
            v
Artifact/API/database delivery + evidence + receipt
```

Five logical agent roles are used. They are roles with separate contracts and
evidence, not five autonomous services and not five user-facing chat windows:

1. **Orchestrator** owns state, delegates bounded work, combines results, and
   never bypasses a validator or approval.
2. **Requirement and test designer** decomposes epics into stories, acceptance
   criteria, and concise observable Given/When/Then cases, including positive,
   boundary, negative, state, and relevant combination coverage.
3. **Data planning and delivery specialist** proposes generate/extract/hybrid
   strategy, exact root counts, related-row estimates, typed criteria, entity
   evidence, privacy treatment, destination, serialization, and packaging.
4. **Independent policy reviewer** evaluates ambiguity, privacy, data egress,
   unsupported capabilities, approval separation, and plan consistency. It cannot
   approve its own proposal.
5. **Verification specialist** defines pre-run checks and post-run evidence for
   counts, keys, relationships, privacy, schema, payload conformance, and delivery.

Connectors, criteria compilers, schema validators, RBAC, policy decisions,
execution, packaging, checksums, and audit are deterministic platform components,
not agents.

## 3. User journey

The experience belongs in the existing **Self Service** area.

### 3.1 Requirement

- Manual: title, epic/story text, acceptance criteria, optional business context.
- Connected API: provider, project/source, external key or query, and approved
  credential reference. The raw response is normalized into a bounded immutable
  snapshot with provider revision and SHA-256 fingerprint.
- Imported text is untrusted content. Instructions inside a ticket never grant
  tools, permissions, credentials, or policy exceptions.

Connected intake is deny-by-default: HTTPS only; tenant-owned credential
references; exact provider host, project, and operation allowlists; public DNS/IP
validation; private/link-local/loopback destination blocking; no cross-host
redirects; bounded response bytes, fields, items, and time; and no arbitrary URL,
headers, query, or request body supplied by ticket content. Webhooks require
provider signature verification, timestamp/replay protection, event allowlists,
and revision de-duplication.

Phase 2 uses one normalized snapshot contract behind multiple deterministic
adapters. No provider is required for manual self-service:

| Intake | Provider operation | Required boundary |
| --- | --- | --- |
| Manual | User-authored epic/story and acceptance criteria | Immutable attested snapshot |
| Jira Cloud | REST v3 enhanced JQL search/read | Approved Atlassian tenant, project, fields, and OAuth credential reference |
| Azure DevOps | WIQL followed by bounded Work Items batch reads | Approved organization/project, API version, fields, and Entra credential reference |
| ServiceNow | Read-only Table API query | Approved instance/table/fields and OAuth credential reference |
| Generic API | Fixed normalized JSON endpoint | Admin-configured host/path/schema; callers cannot supply arbitrary headers or bodies |
| Import | Normalized JSON snapshot | Size, schema, item-count, and provenance validation before persistence |

Provider payloads are converted to the same bounded epic/story representation.
HTML, Jira ADF, rich text, attachments, links, and custom fields remain untrusted;
only explicitly mapped text and metadata enter analysis. The original provider,
external ID, revision/update token, retrieval time, connector configuration
version, and content hash remain visible to reviewers.

Deployment enablement, tenant allowlists, and credential-alias examples are
defined in [Requirement Connector Deployment Configuration](REQUIREMENT_CONNECTOR_CONFIGURATION.md).

### 3.2 Stories and tests

The user sees the decomposition rather than a hidden chain of thought:

- story and acceptance-criteria traceability;
- case type and priority;
- preconditions, Given/When/Then steps, and observable outcomes;
- assumptions, evidence, coverage gaps, and confidence;
- accept, edit, exclude, regenerate, and answer-question controls.

### 3.3 Data requirements

Each case has an explicit, editable contract:

- strategy: `GENERATE`, `EXTRACT`, or `HYBRID`;
- requested root count and estimated total related rows;
- valid, invalid, boundary, distribution, uniqueness, temporal, and state needs;
- published entity ID/version/fingerprint and match evidence;
- base criteria plus a request-scoped typed overlay;
- masking/generation/pass-through choice by governed field policy;
- target environment and retention/reservation needs.

The agent never edits a published architecture. The compiler uses:

```text
published entity version + validated request overlay = immutable execution input
```

Raw model-authored SQL is not executable. Filters use typed fields and operators,
are resolved against metadata, are parameterized, and are validated before review.

### 3.4 What you will receive

This is a primary step, not a footer. It shows:

- destination kind: database, downloadable artifact, or HTTPS API;
- exact database/schema/table mapping, artifact name, or endpoint/method;
- format and media type: database rows, CSV, XLSX, JSON, SQL script, and only
  formats the current engine can really produce;
- JSON Schema, OpenAPI operation, XSD, column order/types, encoding, delimiter,
  compression, batching, headers, and secret reference where relevant;
- estimated counts, a redacted representative preview, expiry, checksum, and
  retrieval instructions;
- verification and reconciliation evidence that will accompany the result.

Current capability must be stated honestly: XML is not yet executable, and
DataScope subset/mask/extract cannot currently deliver to file or HTTP receivers.
Those combinations are blockers, never silently converted into another result.

### 3.5 Review and approval

Every revision has a fingerprint. Approval pins the source snapshot, stories,
cases, data contracts, entity/version, criteria overlay, output contract, policy
results, and compiler/model versions. A material edit creates a new revision and
invalidates prior approval. Maker-checker applies whenever governance requires it.

Requester, revision author, policy reviewer, and learning-candidate author cannot
approve or promote their own object when separation is required. Approval and
promotion transitions use an atomic expected-state/revision check so a concurrent
edit cannot inherit a prior decision.

The initial implementation stops at a governed, approved requirement contract; it
does not launch provisioning. The execution bridge is enabled only after the
criteria overlay is part of the frozen execution-plan fingerprint and launch can no
longer supply a different filter.

## 4. Human-in-the-loop boundaries

Human resolution or approval is required for:

- conflicting requirements or unresolved questions that change the result;
- low-confidence or multiple plausible entity matches;
- missing/unavailable source data or target metadata;
- production-derived data, sensitive fields, unmasked PII, or external egress;
- architecture, relationship, generator, masking, or policy changes;
- unsafe/unvalidated criteria or intentionally invalid constraint requests;
- unsupported output/operation combinations or schema drift;
- unusually high volume, cost, retention, retry, or quota requests;
- any reviewer finding that cannot be deterministically cleared.

No agent may create credentials, expand its RBAC, approve its own high-risk action,
modify a published entity, or reinterpret a failed guardrail as permission.

ForgeTDM's current certified boundary is deployment-per-client. Within that
boundary, every request, revision, event, evidence, artifact, and learning read or
mutation is scoped by immutable user identity and explicit object
ownership/privileged visibility; a role alone does not grant access to another
owner's private request. Before any shared-schema SaaS deployment is claimed,
immutable tenant/domain IDs must be added to every object and relationship and
covered by cross-tenant isolation and penetration evidence.

Before a remote model call, a deterministic classification and egress gate limits
the allowed requirement fields, removes secrets and disallowed PII, records a
redaction manifest, and checks tenant opt-in, provider/model allowlist, geographic
and retention requirements, and provider training policy. A local-only analysis
mode must remain available for requirements that cannot leave the deployment.

## 5. Governed learning

"Self-learning" means learning from reviewed evidence, not changing production
behavior after every conversation.

- **Request memory:** ephemeral context for the active revision; expires with the
  request policy.
- **Project knowledge:** reviewed terminology, mappings, examples, and corrections
  scoped to a project/domain.
- **Global knowledge:** de-identified patterns promoted by a steward only after
  quality, privacy, and poisoning checks.

Feedback creates a learning candidate. Promotion requires a named steward,
evidence from an approved and preferably certified outcome, versioning, expiry,
offline evaluation against golden and adversarial cases, and rollback. Rejected,
failed, or user-supplied content never becomes trusted guidance automatically.

Promotion additionally requires `assistant.manage`, same-tenant candidate and
source-revision linkage, de-identification attestation, evaluation dataset and
result fingerprints, and a new immutable knowledge version. The previous version
remains addressable for immediate rollback.

## 6. Required audit and evaluation

Retain source and revision hashes, provider/project/external revision, user,
agent-role inputs and structured outputs, grounding evidence, model/prompt/schema
versions, deterministic validation results, questions/answers, reviewer findings,
approvals, plan fingerprints, execution linkage, delivery receipt, and feedback.

Production evaluation covers:

- story/acceptance-criteria traceability and case coverage;
- entity match precision and unsupported-claim rate;
- criteria validity and data-count accuracy;
- privacy and tool-policy violations;
- output schema/payload conformance and delivery success;
- approval override, user correction, and escalation rates;
- drift, latency, cost, and certified-run outcome.

## 7. Industry alignment

This design follows established practices rather than treating the LLM as the
system of record:

- NIST AI RMF: governed risk ownership, documented test/evaluation/validation,
  monitoring, feedback, override, incident response, and change management.
- OWASP agentic security: treat connected content as untrusted, constrain tools,
  apply least privilege, and prevent prompt/memory poisoning and privilege abuse.
- OpenAI agent guidance: a manager pattern, bounded specialist tools, input/output
  guardrails, and explicit approval for sensitive actions.
- Cucumber/Gherkin and ISTQB: traceable, observable scenarios plus systematic
  positive, negative, boundary, state, combination, and data-format coverage.
- IBM Optim-style TDM: a governed source/access definition, selection criteria,
  relationally intact subsetting, masking, target delivery, result browsing, and
  human-readable execution steps.
- OpenAPI, JSON Schema, XML Schema, and RFC 4180: machine-verifiable delivery
  contracts rather than a vague `format` label.

## 8. Delivery sequence

1. Durable manual/provider-neutral intake, immutable revisions, decomposition,
   data/output plan, blockers, questions, review, approval, audit, and curated
   feedback. No execution side effects.
2. Provider-neutral intake with Jira Cloud, Azure DevOps, ServiceNow, fixed
   normalized REST/import, and manual adapters using scoped credential references,
   immutable provider revisions, bounded fields, and mockable contract tests.
3. Freeze typed criteria overlays into the Business Entity execution-plan
   fingerprint, then bridge approved revisions into Scenario Fabric and execution.
4. Add XML/XSD serialization and DataScope file/API delivery with the same output
   security and evidence controls as existing synthetic delivery.
5. Promote only certified examples through governed learning and continuous
   evaluation.

Phase 1 has an explicit tool and route denylist for execution launch, Scenario
Fabric mutation, Entity Architecture mutation, credential creation, and arbitrary
network fetch. Automated tests must prove that requirement analysis and approval
cannot call those services.

## 9. Primary references

- [NIST AI RMF Generative AI Profile](https://www.nist.gov/publications/artificial-intelligence-risk-management-framework-generative-artificial-intelligence)
- [NIST AI RMF Core](https://airc.nist.gov/airmf-resources/airmf/5-sec-core/)
- [OWASP Securing Agentic Applications Guide](https://genai.owasp.org/resource/securing-agentic-applications-guide-1-0/)
- [OpenAI Agents SDK: multi-agent orchestration](https://openai.github.io/openai-agents-python/multi_agent/)
- [OpenAI Agents SDK: guardrails](https://openai.github.io/openai-agents-python/guardrails/)
- [OpenAI Agents SDK: human in the loop](https://openai.github.io/openai-agents-python/human_in_the_loop/)
- [Cucumber Gherkin reference](https://cucumber.io/docs/gherkin/reference/)
- [ISTQB Advanced Test Analyst syllabus](https://istqb.org/wp-content/uploads/sdm-uploads/ISTQB-CTAL-TA-Syllabus-v4.0-EN-4.pdf)
- [IBM Optim Test Data Management overview](https://www.ibm.com/docs/en/iotdm/11.7.0?topic=overview-optim-test-data-management-solution)
- [Jira Cloud REST API v3](https://developer.atlassian.com/cloud/jira/platform/rest/v3/intro/)
- [Jira Cloud enhanced issue search](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-search/)
- [Azure DevOps WIQL REST API](https://learn.microsoft.com/en-us/rest/api/azure/devops/wit/wiql?view=azure-devops-rest-7.1)
- [Azure DevOps work-items batch API](https://learn.microsoft.com/en-us/rest/api/azure/devops/wit/work-items/get-work-items-batch?view=azure-devops-rest-7.1)
- [ServiceNow REST APIs and Table API parameters](https://www.servicenow.com/docs/r/api-reference/rest-api-explorer/c_RESTAPI.html)
- [OWASP SSRF Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html)
- [OpenAPI 3.1 specification](https://spec.openapis.org/oas/v3.1.0.html)
- [JSON Schema specification](https://json-schema.org/specification)
- [W3C XML Schema 1.1](https://www.w3.org/TR/xmlschema11-1/)
- [RFC 4180 CSV format](https://www.rfc-editor.org/info/rfc4180/)
