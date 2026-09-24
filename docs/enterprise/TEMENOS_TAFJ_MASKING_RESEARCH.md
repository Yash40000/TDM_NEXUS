# Temenos TAFJ masking: research and implementation decision

Research date: 2026-09-23. Status: research/design, not a deployed TAFJ adapter or compatibility certification.

User-selected first target: **Oracle and "T20-T24"**, provisionally interpreted as Transact releases 20 through 24. Confirm exact release naming, TAFJ build and Oracle version during onboarding. This is a requested coverage range, not a verified compatibility claim.

This addendum turns the existing [Temenos blueprint](TEMENOS_CORE_TDM_SOLUTION_BLUEPRINT.md) into a bounded implementation backlog. It also complements the [cross-system relationship blueprint](CROSS_SYSTEM_REFERENTIAL_TDM_INTEGRATION_BLUEPRINT.md). Existing documents describe intended capabilities, not proof that all are implemented. This investigation changed no application code, database records, permissions or services.

## 1. Findings and evidence boundaries

The product should mask a logical banking application, not blindly transform a database column. The acceptance target is an application-usable non-production environment with explicit privacy and integrity evidence.

Evidence levels used below:

- **Vendor statement:** the vendor describes its capability; we have not independently benchmarked it.
- **Primary technical evidence:** original documentation or an original technical example; its release and scope still matter.
- **Code observation:** inspected Forge source, not a reproduced production incident.
- **Proposal:** our engineering design, not a claim about a competitor's internals.
- **Unresolved:** requires licensed release documentation, a sanitized export or a real installation check.

### Validata / ConnectIQ

Validata describes a model-driven catalog that extracts and refreshes application metadata and creates normalized data for querying. Its Temenos privacy brochure describes scanning both data and metadata, configurable masking, integration with virtual test copies, and bookmark/rewind workflows. These support a design centered on logical metadata and reusable masked environments. They do not disclose the exact record decoder, key-mapping algorithm, supported release matrix or crash-recovery protocol. [ConnectIQ](https://www.validata-software.com/connectiq/), [Temenos privacy brochure](https://www.validata-software.com/public/brochure/2022/ConnectIQ_DataPrivacy%20for%20Temenos.pdf)

Its migration product also describes internal staging, mapping templates and reconciliation. We must not infer that every masking job always normalizes the entire database or that SQL writes are always its chosen load path. [Migration product](https://www.validata-software.com/solutions/migrations/)

### Accutive / ADM for Transact

Accutive describes selective XML masking, rules varying between rows, and consistent transformations across connected systems. Its case study identifies discovery using field names and values, prebuilt Temenos templates, and Groovy customization for lookup relationships and masking rules. Therefore, the published approach is not evidence that every bank's relationships are discovered without configuration. Neither its proprietary XML implementation nor a universal compatibility/performance contract is public in the reviewed material. [Temenos product](https://accutivesecurity.com/data-masking-temenos-t24-transact/), [Bank case study](https://accutivesecurity.com/wp-content/uploads/2025/03/Case-Study-ADM-for-TemenosTransact-.pdf)

Temenos separately lists ADM as a discovery, subsetting and masking solution handling multivalue/subvalue fields. This corroborates the integration's existence, not any blanket compliance or performance guarantee. [Temenos solution listing](https://www.temenos.com/solution-provider/accutive-data-masking-discovery/)

### What to adopt, rather than copy

| Need | Forge design decision |
| --- | --- |
| Business-readable metadata | Versioned logical field catalog above the physical database |
| Complex record handling | Explicit storage profiles and tested codecs, never one assumed XML layout |
| Cross-system consistency | Identity-domain registry, reviewed relationships and collision checks |
| Bank-specific customization | Versioned mapping packs and bounded declarative rules before arbitrary scripts |
| Reusable environments | Certified masked baseline and controlled refresh, with proven recovery |
| Trustworthy execution | Per-record/field coverage, quarantines, resumable jobs and application validation |

These are intended differentiators to measure, not a claim that Forge already exceeds either vendor.

## 2. What can actually be established about storage

### Separate the layers

The database engine, TAFJ runtime, Transact logical application and integration payload are different contracts. Do not assume that an API response, a normalized view, an exported XML file and the persisted record have identical field names or structure. Temenos Journey documentation is not interchangeable with Transact/TAFJ database documentation.

An original PostgreSQL report submitted by a Temenos engineer contains a `recid`/`xmlrecord` test table and positional XML such as `row/c1`, repeated `c2`, and an `m` attribute. This is useful first-hand evidence of one shape. It is a 2019 reproducer, not a supported production schema specification or a reason to infer the key type used by another database. [Original report](https://www.postgresql.org/message-id/15908-1bc8d318fd8a5b9f@postgresql.org)

The user's earlier screenshot instead shows named wrapper fields with nested values. Both need distinct bindings. No field-number-to-business-name map should be invented from either example.

### Storage profiles to establish during onboarding

| Observed or possible representation | Required handling |
| --- | --- |
| Record key plus positional XML | Obtain field dictionary; address logical field and value occurrence explicitly |
| Named XML wrapper, e.g. field name plus value | Associate the name attribute with its value, not with all sibling values |
| Mark-delimited dynamic array | Confirm encoding and delimiter hierarchy; preserve empty and associated positions |
| Native XML versus text/CLOB containing XML | Use the correct JDBC read/write binding and independent payload validation |
| Binary/opaque record | Require documented decoder/runtime support; block rather than interpret arbitrary bytes as text |
| Promoted/generated columns, views, indexes or materialized copies | Discover ownership and derivation; do not write a read projection as though it were the authoritative record |
| Multi-column or other release-specific layout | Bind from inspected metadata; do not require exactly two columns |

This is an onboarding checklist, not a claim that all profiles exist in the user's installation or are already supported by Forge.

Oracle documents multiple XMLType storage models, including binary XML, and distinguishes XML fidelity from textual document fidelity. A plain CLOB containing XML and XMLType using a particular storage model are not equivalent JDBC contracts. PostgreSQL's XML type checks well-formedness, but does not itself validate against an XML Schema and does not provide ordinary XML equality operators. These differences require engine-specific adapters. [Oracle storage](https://docs.oracle.com/en/database/oracle/oracle-database/19/adxdb/choice-of-XMLType-storage-and-indexing.html), [PostgreSQL XML](https://www.postgresql.org/docs/current/datatype-xml.html)

### Metadata acquisition: unresolved installation contract

Candidate sources to verify are the installation's logical-to-physical vocabulary (`TAFJ_VOC` where present), application dictionaries (`STANDARD.SELECTION` where applicable), local-field definitions, company/file classifications, view definitions and release-provided metadata exports. Publicly redistributed training copies mention these, but this design does not use those copies as a current implementation contract. Exact columns, field offsets, associations, storage flags and supported extraction commands require customer-authorized documentation and inspected metadata.

The official Transact catalog lists table-definition metadata APIs, file classification, release information and application APIs. These are possible authorized acquisition/validation paths; availability and completeness must be checked in the bank's release and entitlements. [Official API catalog](https://developer.temenos.com/transact-apis)

Use database metadata + authoritative application metadata + approved overrides. Inference can propose additional links, but must not override an authoritative conflict silently. Preserve provenance and confidence for every binding.

## 3. Current Forge source audit

Read-only inspection in the canonical workspace found useful foundations and concrete limitations. Existing tests were read, not rerun for this research task.

| Component | Observed capability | Boundary or defect risk |
| --- | --- | --- |
| `core/temenos/TemenosCodec.java` | FM/VM/SVM/TM splitting, leaf transformation, empty-segment preservation | Character-marker detection is not a verified TAFJ storage profile or dictionary adapter. Marker sequence preservation is not byte-offset preservation when replacement lengths change. |
| `discovery/StructuredValueInspector.java` | Bounded XML and dynamic-array inspection | XML names come from element/attribute local names; parent name attributes are not propagated to value children. Generic `value` or `cN` names do not establish business semantics. |
| Same inspector | 256-leaf, depth-32 and 2,048-character-per-leaf bounds | Bounds are sensible safety measures but require explicit partial-coverage reporting, not a complete-discovery claim. |
| `discovery/DiscoveryService.java` | Structured path evidence and review flags | Generic semantic names can suppress value-pattern fallback. Evidence summaries stop at 16 tokens / 3,900 characters; they must not become the exhaustive field catalog. |
| `core/mask/StructuredMaskingCodec.java` | XML/JSON and dynamic-array rule application; XML external-entity protections | XML selectors normalize numeric occurrence indexes to wildcards and allow leaf-name fallback. Thus different wrapper `field[n]/value` paths can converge. Not a safe TAFJ logical-selector contract. |
| Same XML codec | Namespace-aware DOM parsing | Matching uses local names, losing namespace identity; serialization does not promise exact source bytes. Mixed text nodes need explicit semantics. |
| `provision/ProvisioningService.java` | Key-filtered reads and provisioning machinery | `bindValue` tries `Long.parseLong` before `setString`, irrespective of column metadata. Numeric-looking VARCHAR keys can therefore be bound as BIGINT and leading zeros discarded. |

The binding observation is a plausible match to the user's earlier `character varying = bigint` failure. It is not a confirmed diagnosis of the other machine without its statement and schema. The XML discovery observations likewise identify reproducible candidates, not proof of the exact historical failure.

No `TAFJ_VOC` or `STANDARD.SELECTION` integration was found in the searched Java implementation. Generic codecs and blueprint documents must not be presented as a complete application adapter.

## 4. Proposed implementation architecture

```text
Read-only source + approved metadata/export
  -> installation/storage profile
  -> versioned logical field and relationship catalog
  -> discovery + explicit coverage/uncertainty
  -> reviewed masking plan + identity domains
  -> bounded record transformation on isolated target/staging
  -> structural + relationship + privacy + financial checks
  -> Temenos application validation
  -> certified masked baseline
```

### A. Installation profile and logical catalog

Persist release, database/driver versions, metadata fingerprint, encoding, company scope, physical tables/keys/types, record codec and approved write strategy. A logical field stores application, stable field identity, dictionary position if relevant, physical selector, namespace, multivalue/subvalue selectors, association group, type/length and relationship provenance.

A physical selector is structured data, not a loosely matched string. Support exact, explicit wildcard and attribute-bound forms separately. Never silently promote exact occurrence selection to all occurrences. Do not use leaf-name fallback in a certified plan. Metadata drift invalidates the approved plan.

### B. Discovery and policy review

Separate all inventoried fields from fields detected as sensitive. Empty, unobserved, unparsed and truncated are not synonyms for non-sensitive. Combine approved dictionaries with bounded representative values and show disagreements. Attribute labels and numeric field positions resolve to stable logical identities before classification.

Inventory primary data and applicable history/unauthorized versions, local extensions, contact/KYC/beneficiary data, narratives, messages, attachments and downstream copies. The names and physical locations come from the installation, not fixed universal table lists. Exclusions remain visible and require a reason; a whole-estate privacy claim cannot omit them silently.

Suggested UI: applications on the left; searchable logical fields in the center; structured preview and rule configuration on the right. Show coverage and unresolved items persistently. Reuse Entity Architecture for relationships and the shared masking library, rather than forcing users to draw thousands of fields.

### C. Masking and identity integrity

Use protected versioned key/domain references, not literal keys in saved plans. Equal identities in the same approved domain need stable mappings; different tenants/companies must not accidentally share a domain. Cross-application identity equivalence requires an explicit mapping, not matching similarly named columns.

Determinism alone does not ensure uniqueness or anonymity. Validate collision risk and output capacity. Keep mapping vaults access-controlled if used; label reversible/tokenized outputs honestly. Do not describe keyed pseudonymization as universally anonymous.

Treat source identifiers as typed values. A VARCHAR key containing digits stays a string, including zeros and punctuation. Generated or replacement keys must satisfy field constraints and all known references. Block re-keying if inbound references, composite/history keys or derived copies are unresolved. Preserving a sensitive key also needs explicit privacy review; it cannot silently pass certification.

For free-text references, use approved token/entity spans and the same identity domain as structured fields. Unknown or ambiguous sensitive narrative content is redacted/quarantined or reviewed; do not claim universal PII detection. Preserve financial values by default, subject to the bank's privacy policy. If amounts/dates change, require balanced transformations and financial reconciliation.

### D. Execution and recovery

First support a separately restored, isolated non-production target. Production remains read-only. Turn off or reroute outbound payments, email/SMS and other real-world integrations before application validation.

Permit direct database changes only through a release-specific approved clone runbook. An application API can enforce business rules but can also trigger authorization, fees, events and audit updates; it is not a harmless replacement for bulk offline masking. Choose the write path with the Temenos owner.

Pin snapshot and plan versions. Use stable typed-key pagination, bounded workers and LOB limits. Commit checkpoint and target updates atomically where possible; otherwise use a durable work ledger with independently verifiable recovery. Resume must not remask already transformed records. Key changes require an original-to-target work identity. A lost connection after commit means uncertain outcome, not permission to replay blindly.

Parallelize only independently safe partitions. Record processing rate, memory, I/O, locks, rejects and restart duration against an agreed window; no vendor-derived throughput promise. Do not add CDC until initial-copy masking, metadata drift and update/delete handling have separate tests. Refresh must never overwrite masked targets with unmasked changes.

### E. Evidence and release

Use staged statuses such as DRAFT, PROFILED, REVIEW_REQUIRED, APPROVED, RUNNING, VALIDATING, READY_FOR_APPLICATION_TEST, CERTIFIED, FAILED and RECOVERY_REQUIRED. Syntax-valid XML is not a certified Temenos environment.

Required evidence: record counts, selector match counts, unchanged structure/association checks, typed keys, uniqueness, relationship closure, approved financial controls, residual-PII checks, rejected-record disposition and application test results. Restrict before/after previews; logs must not contain customer payloads or secrets. A zero-finding rescan is useful evidence, not mathematical proof that all PII is absent.

## 5. Delivery sequence and acceptance gates

1. **Correctness foundation:** metadata-based binding; exact logical selectors; attribute-label propagation; namespace-aware matching; visible partial coverage. Regression cases include numeric-looking text keys, leading zeros, sibling values with different rules, reordered/absent fields and repeated values.
2. **Adapter onboarding:** read-only inventory, authorized metadata import, profile fingerprint, codec selection and unknown-profile rejection. A synthetic fixture is labeled a simulation, never a live TAFJ-certified demo.
3. **Customer/account pilot:** reviewed masks on an isolated clone; stable relationship domains; immutable plan, checkpoint/restart and complete evidence. Expand to arrangements/payments only with approved dependency metadata.
4. **Application acceptance:** customer and account read/enquiry, approved representative maintenance/payment scenarios, derived-data checks and agreed COB tests. Block external side effects. Capture baseline defects separately from masking regressions.
5. **Scale and reusable baseline:** realistic LOB sizes and volumes, fault injection, recovery rehearsal, metadata-change tests, then controlled refresh and downstream-system expansion.

Acceptance fixtures must include multivalue associations, sparse subvalues, CDATA, namespaces, escaped text, malformed XML, DTD/XXE rejection, unknown binary storage, >256 leaves, non-ASCII values, composite keys, duplicate replacements, identity references in narratives, failed batches, process restart and uncertain commit outcomes.

## 6. Information needed before a real TAFJ pilot

- Exact Transact/TAFJ release/build and database/driver versions.
- Sanitized DDL and representative raw payloads for customer, account, history and local fields, including multivalue/subvalue examples.
- Authorized logical/physical dictionary export, company boundaries and storage/encoding information.
- Approved snapshot/restore and write/rebuild procedure, plus a non-production validation endpoint.
- Masking scope, retained-sensitive-key policy, financial invariants, volume/window and retention controls.

Public research cannot replace these. We can build and test the generic foundations while they are gathered, but must keep actual TAFJ compatibility and production-scale performance marked unverified.

## 7. Next engineering decision

Implementation update: the first correctness, read-only Oracle metadata and fictional Customer/Account slice is now documented in [the pilot guide](TEMENOS_CUSTOMER_ACCOUNT_PILOT.md). The release matrix below remains unverified; this implementation does not enable application database write-back.

Implement the correctness foundation before a new Temenos screen or a whole-database run. Preserve existing generic behavior through versioned selectors/migration rather than silently changing saved policies. Build the engine-neutral profile interface with **Oracle as the first real adapter**, and retain PostgreSQL regression coverage for the previously reported type error.

Requested release matrix:

| Transact release (provisional naming) | Exact TAFJ build | Oracle version/storage profile | Dictionary import | Round-trip and masking | Application acceptance |
| --- | --- | --- | --- | --- | --- |
| 20 | Needed | Needed | Not verified | Not verified | Not verified |
| 21 | Needed | Needed | Not verified | Not verified | Not verified |
| 22 | Needed | Needed | Not verified | Not verified | Not verified |
| 23 | Needed | Needed | Not verified | Not verified | Not verified |
| 24 | Needed | Needed | Not verified | Not verified | Not verified |

Oracle-specific onboarding must inspect actual key types, XMLType versus ordinary character/LOB payloads, schemas/synonyms, generated/promoted columns, view dependencies and character sets using least-privilege catalog access. Do not grant broad ANY privileges as a shortcut or automatically rebuild Temenos-owned objects. XMLType binding must be tested with the selected Oracle/JDBC combination, not just H2 emulation. Current local Oracle connectivity alone would not establish the presence of a real TAFJ installation.
