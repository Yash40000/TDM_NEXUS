# Column rule library review — 2026-09-09

## Scope and evidence

This records the current source implementation of the Entity Architecture column-rule library, not a production-readiness certification or a claim of parity with K2View or GenRocket. The comparison uses their official documentation to distinguish existing capability, newly improved discoverability, and remaining engineering gaps. Deployment and integrated execution evidence must be recorded separately.

**Integrated test status: passed.** On 2026-09-09, the focused rule/architecture suite passed 143 tests; the follow-up requirement/execution/generation safety suite passed 128 tests (271 total, zero failures/errors/skips). Four dedicated rule-browser tests and two existing bulk-rule regressions passed against mocked APIs, with a subsequent preview-visibility rerun passing. Final `tsc --noEmit --incremental false -p tsconfig.codex-check.json` passed. The normal frontend returned HTTP 200 for both pages on port 3000 and backend readiness returned HTTP 200 on port 8090 after starting backend port 8088 against the existing PostgreSQL metadata database. These are not live end-to-end Oracle/Groq execution results; no hosted AI key was available in the launched process environment.

The later combined regression supersedes the earlier backend count: **427 backend tests passed**
and **55 distinct mocked browser scenarios passed across the final run and targeted reruns**.
See [workflow verification](../testing/ENTITY_ARCHITECTURE_SELF_SERVICE_REVIEW_2026-09-09.md)
for coverage, test-fixture boundaries and final service status.

## Implemented additions

| Area | Current behavior | Boundary |
| --- | --- | --- |
| Rule catalogue | `/api/entity-architectures/rule-catalog` derives membership from the masking enum and generator registry. It provides purpose, category, parameter labels/requirements, examples, type-family compatibility, readiness, and dependencies. | Metadata does not independently prove length/precision compatibility, permissions, privacy, or execution readiness. Unrecognized types require review. |
| Architecture field browser | Search by name, purpose, category, or parameter; category filters; hide incompatible types; inspect details; configure parameters; explicitly Apply or Cancel. Used for scalar and structured-subfield mask/generator selection. | Inspecting a rule does not change the draft. Existing unavailable mappings are retained, not silently replaced. Applying remains subject to save/plan validation. |
| Illustrative preview | `/api/entity-architectures/rule-catalog/preview` computes bounded local examples. The browser requests three fabricated examples; the service permits at most five. | No source database reads/writes, hosted AI, arbitrary scripts, API lookups, or governed-list resolution. Context-dependent rules return a reason instead of fabricated success. Examples are not production identity-domain evidence. |
| `NUMERIC_BUCKET` mask | Positive decimal width; optional numeric origin, default `0`. Returns `origin + floor((value-origin)/width) × width`, including correct negative buckets. | Lossy generalization; duplicates are expected. Not a unique-key transform or a k-anonymity guarantee. |
| `DATE_GENERALIZE` mask | `YEAR`, `MONTH`, or `DAY`; returns the start of the selected period using the configured full-date Java format, default `yyyy-MM-dd`. Strict calendar parsing; null/empty inputs retain their existing contract. | Rejects invalid dates, incomplete/ambiguous date formats, and mismatching source text. No implicit current-date fallback; no timestamp/time-zone generalization. |
| `PATTERN` generator | Bounded template: `#` digit, `A` uppercase, `a` lowercase, `*` alphanumeric; backslash escapes literals. Maximum 1,024 Unicode code points; control characters and incomplete escapes rejected. | Not a regular-expression engine, cryptographic random source, or uniqueness guarantee. Repeatability depends on the supplied random stream. |
| `IBAN` generator | Synthetic country structure and mod-97 check digits for **DE, GB, and NL**; `COMPACT` or `SPACED` rendering. | Does not verify a real bank/account, domestic account rules, or uniqueness. Legacy `IBAN_LIKE` remains shape-only and is not silently upgraded. |
| Numeric registry coverage | Previously implemented `INT_RANGE` and `DECIMAL_RANGE` are now advertised explicitly. Full signed integer ranges no longer overflow into a degenerate range. | Decimal values retain existing two-decimal rounding; use cent-aligned bounds when strict output containment is required. |

The existing library already includes seeded names/locations, card/checksum-related functions, weighted and normal distributions, deterministic masking/lookup families, split-field masking, and row-aware `COPY`, `TEMPLATE`, `CASE`, `DATE_AFTER`, and parent `LOOKUP`. These are not new capabilities merely because they are now easier to discover.

## Configuration validation and compatibility change

`GeneratorConfiguration` centralizes pure generator checks, and `MaskingRuleValidator` extracts the existing policy checks for reuse by architecture and preview callers. The policy controller keeps its compatibility wrapper and tenant-scoped lookup checks.

For the newly validated generator families, malformed explicit configuration now fails instead of silently selecting random fallback data: unknown generator names, invalid/reversed numeric or date bounds, nonfinite parameters, invalid lengths/percentages, malformed or duplicate weighted labels, zero-total/overflowing weights, missing required reference names, malformed CASE maps, and unsupported new-function options. Unknown generators no longer emit `GEN(name)#row` placeholder records. Normal-distribution samples fail on nonfinite output or 32-bit integer overflow instead of wrapping.

This intentionally changes invalid-configuration behavior. Existing valid configurations retain their defined behavior; omitted optional parameters still use documented defaults. This is not a claim that every historical mask fallback or every contextual dependency has been eliminated. Saved designs with previously tolerated malformed parameters need correction, not silent migration to a different rule.

## Official-documentation comparison

| Capability | ForgeTDM assessment | Reference and implication |
| --- | --- | --- |
| Discoverable, configurable generators | Existing implementations plus improved search/detail/parameter UX. | GenRocket separates generators from output receivers and documents assignment, linked generators, and tuning. A larger list of names does not establish equivalent composition or delivery capability. [Generators overview](https://genrocket.helpjuice.com/en_US/generators-overview-12/generators-overview) |
| Type and size safety | Catalogue type-family guidance and existing target checks; not a full schema proof. | GenRocket exposes type/size enforcement at generator level. Length, precision, scale, nullability, and keys still require actual target validation in ForgeTDM. [Type/size enforcement](https://genrocket.freshdesk.com/support/solutions/articles/19000121045) |
| Weighted results | `WEIGHTED` is probabilistic, repeatable for the same random stream, and now strictly validated. | GenRocket explicitly distinguishes exact-percentage allocation from probabilistic selection. ForgeTDM does not currently promise fixed quotas from `WEIGHTED`. [Weighted selection semantics](https://genrocket.freshdesk.com/support/solutions/articles/19000137549-how-do-i-use-the-multiweightswitchcsvgen-generator-) |
| Child distributions | Existing FK/cardinality bounds are narrower than an arbitrary weighted child-count design. | GenRocket documents child counts driven by weighted parent attributes. A scalar weighted label alone cannot reproduce that graph behavior. [Weighted children](https://genrocket.freshdesk.com/support/solutions/articles/19000132869) |
| Identity consistency and uniqueness | Shared salts/domains and deterministic functions exist; uniqueness and mutable lookup continuity are separate concerns. | K2View distinguishes seed-based consistency from mapping-table consistency and unique outputs; it warns that changing list contents or generation parameters can change seed-based results. [Masking flow](https://support.k2view.com/Academy/articles/41_masking/02_data_masking_flow.html) |
| Consistency across differently formatted representations | Specialized canonicalization/split-field handling exists; generic character-shape replacement is not a universal normalized identity formatter. | K2View documents normalization plus per-field formatting for the same underlying value. [Format-preserving masking](https://support.k2view.com/Academy/articles/41_masking/03_format_preserving_masking.html) |
| Random strings | `PATTERN` adds a deliberately narrow, bounded template. | GenRocket's string generator documents configurable alphabets, include/exclude options, seed, and uniqueness controls. ForgeTDM's template is not equivalent to all of those features. [Random strings](https://genrocket.helpjuice.com/string-manipulation-generators/how-do-i-use-the-randomstringgen) |

## Important remaining limitations

- **Derived dependencies:** the current row-aware engine uses two passes for derived columns, not a general topologically ordered expression graph. Arbitrary long chains, cycles, missing sibling/parent values, and context-sensitive rules need stronger preflight and execution semantics. A scalar preview cannot validate them.
- **Calendar replay:** relative-date generators still consult the wall clock. A repeated seed alone cannot freeze their output. Exact reuse currently rejects clock-dependent rules, open-ended date ranges, `DATE_AFTER` fallback risk, and API-backed generation rather than claiming replay fidelity. A frozen reference timestamp exists in execution context but is not yet the universal generator clock.
- **Statistical claims:** probabilistic weights are not fixed quotas; valid-looking records do not prove cross-column or cross-table statistical fidelity. Generalization does not demonstrate anonymity without dataset-level evaluation.
- **Identity claims:** deterministic does not mean unique. Finite replacement spaces, changed lookup-list contents, changed parameters, and domain configuration require explicit collision/version controls and verification.
- **Format claims:** an IBAN checksum does not validate a real bank or domestic account rules. Generic strings, JSON objects, and templates do not establish schema-certified XML, HL7, EDI, SWIFT, or API contract coverage.
- **Security claims:** generic masking functions are not cryptographic format-preserving encryption or a reversible token vault. Existing specialized structured/script facilities must be assessed on their own supported scope; do not substitute a generic generator and label the result enterprise-equivalent.

CDC, snapshots, bookmarks, and the Delphix lifecycle comparison were addressed in a separate
[first recovery-hardening milestone](CDC_SNAPSHOT_RECOVERY_HARDENING_2026-09-09.md), with explicit
remaining limitations. Neither review certifies market parity or production-scale recovery.
