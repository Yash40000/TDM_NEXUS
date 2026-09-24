# Temenos Customer / Account correctness pilot

## Status and limits

This is a correctness foundation and Oracle **read-only metadata onboarding** slice, not an end-to-end certified TAFJ adapter. Releases 20–24 are selectable profile labels; none is certified by these tests. Exact TAFJ builds, Oracle versions, authorized dictionaries and local extensions must be supplied for a real installation.

No application database write, DDL, privilege grant, production masking, snapshot, COB or Temenos transaction is performed by this feature. The fixture does not need Oracle, hosted AI or a customer database. Existing running backend processes need the updated build before the new endpoints become available.

## Try it

1. Open **Discover & Protect → Temenos Masking**, or `/temenos-masking`.
2. On **Customer / Account pilot**, expand **Review positional XML and separate dictionary** to browse the five bundled records and their fictional mappings. **Download sample pack** exports these inputs and mappings. Then acknowledge the fictional fixture notice and choose **Run synthetic pilot**.
3. Inspect five before/after records: two customers and three linked accounts. Download the JSON evidence.
4. On **Oracle profile**, explicitly select a source-capable Oracle connection and provide the release, exact owner/table/key/payload column names. Choose **Inspect metadata**. Ordinary unquoted Oracle object names are normally uppercase; this adapter does not silently change identifier case.

`discovery.read` permits opening the page. Running the pilot needs `discovery.manage`; Oracle inspection additionally needs `datasource.read` and access to the selected source. Inspection uses existing connection credentials, not new secrets entered on this page. It reads `ALL_TAB_COLS` and enabled primary-key metadata; it does not sample payload values.

Endpoints:

- `POST /api/discovery/temenos/pilot` — fictional fixture and evidence, no body required.
- `GET /api/discovery/temenos/demo` — bundled, versioned sample records plus separate dictionary, available with `discovery.read`. Uses the same fixture builders and masking-rule definitions as the run. No database seeding or one-machine IDs are required; this demo is packaged in the backend source/JAR for every installation.
- `POST /api/discovery/temenos/oracle-profile` — JSON fields `dataSourceId`, `release`, `owner`, `table`, `keyColumn`, `payloadColumn`.

Both use the application's normal authentication and return `Cache-Control: no-store`. Metadata reads have bounded result sizes, statement timeouts and a two-request concurrency limit per process. Pool connection acquisition uses the existing connection factory settings.

## Correctness changes

- Provisioning key predicates and retained-key inserts now bind from JDBC column metadata rather than guessing a number from a string. Numeric-looking VARCHAR keys retain leading zeros. Unsupported key types fail instead of being guessed. H2 regression tests cover text and large decimal keys; this is not live PostgreSQL or Oracle driver certification.
- `XML_V2` preserves exact absolute selectors and named wrapper identities, for example `/temenosRecord/field[@name='EMAIL.ADDRESS']/value`. It does not silently turn `[2]` into `[*]`.
- The strict masker validates selector match bounds, overlap, leaf-only edits, XML structure and bounded input. DTD/entity expansion and external resources are prohibited. Explicit namespace bindings are supported by the strict Java API; the discovery-to-policy bridge does not yet collect namespace mappings, so those discoveries are blocked pending review.
- Discovery inherits meaning from named `<field name="...">` wrappers. Labels/positions are not themselves reported as sensitive values. A discovered named-field document uses V2 selectors.
- **Real positional TAFJ XML does not supply business field names.** Tags such as `c1`/`c5` must be resolved through the authorized release- and installation-specific application dictionary, local fields and multivalue associations. Positional discoveries are marked `XML_UNRESOLVED_DICTIONARY` and cannot compile into a masking plan. Value-pattern findings are review hints only. Dictionary onboarding is still pending; neither rescanning nor approving a sample finding substitutes for it. The named-wrapper support above is for self-describing XML, not a claim about native TAFJ storage.
- Truncated discovery, mixed sample formats, or evidence omitted by the bounded summary become `*_PARTIAL`. Such results cannot compile or execute as complete structured masking plans. Invalid label selectors and unresolved namespaces also fail closed.
- Legacy generic XML policies remain versioned as `XML`; named-wrapper and positional `cN` payloads using those legacy policies are blocked and need explicit V2 mapping/review. Positional mappings additionally require the installation dictionary. Legacy generic XML wildcard behavior is not represented as a certified Temenos policy.

Limits: strict XML input 1,000,000 Java characters, depth 64, 20,000 elements, 100 rules, and 5,000 matches per rule. Discovery is separately bounded to 256 leaves and its persisted evidence summary to 16 tokens / approximately 3,900 characters. It is a sample-based discovery aid, **not a complete dictionary inventory**. Increasing scope requires a reviewed logical catalog rather than suppressing partial-coverage errors.

XML round-trip preservation is semantic: elements, attributes, namespaces and untargeted values. Serialization can change formatting, XML declaration, CDATA representation and attribute ordering. Signed XML and byte-sensitive consumers require a separate approved profile.

## Fixture evidence

The demo uses fictional `c1`/`c2` mappings, not official Temenos field positions. Customer names and account-holder copies share a deterministic domain. Repeated address counts/associations and leading-zero record IDs are preserved; balances/currency remain unchanged. Identifiers are deliberately not re-keyed. The public fixture seed must never be used for real customer data.

`SYNTHETIC_PILOT_PASSED` means the declared fixture checks passed. It does not establish absence of all PII, collision-free masking at scale, complete multivalue/subvalue handling, or application acceptance. Before/after evidence contains fictional data only.

The Oracle profile fingerprints the inspected physical metadata. It recognizes SYS.XMLTYPE and supported character/LOB payload shapes, rejects unknown binary storage and requires a visible single-column primary key. `physicalReady` is only a shape check; `applicationCertified` is always false. Fingerprints are returned for evidence, not yet a durable approved-plan/drift enforcement mechanism.

## Remaining gates for a real Oracle pilot

Read-only direct view discovery and an offline SELECT-definition proposal lab are now available. See [view mapping capabilities and limits](TEMENOS_VIEW_MAPPING.md). These proposals do not remove any of the acceptance gates below.

1. Import and review the installation's dictionary, company boundaries, local fields, history/unauthorized versions, associations, narrative references and retained-sensitive-ID policy.
2. Implement and test the selected Oracle XMLType/LOB read/write codec against the actual driver/database combination; inspect synonyms, promoted columns, dependencies and character sets.
3. Approve an isolated clone and application-aware write/rebuild strategy. Add immutable plans, durable checkpoints, idempotent recovery and uncertain-commit handling before write-back.
4. Validate relationship closure, uniqueness, residual PII, financial invariants and full-scope exclusions, then run agreed Temenos enquiries/maintenance/COB acceptance tests.
5. Benchmark realistic payloads and volumes and test recovery/refresh before claiming production-scale support.

See [research and release matrix](TEMENOS_TAFJ_MASKING_RESEARCH.md) for rationale and required installation evidence.
