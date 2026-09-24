# Generator coverage and expansion ledger

Verified implementation scope, 2026-09-23. This is **not** a statement of complete
GenRocket equivalence. The public vendor overview currently says 765+ generators;
counts vary between vendor pages. Forge does not import vendor source code or
claim interchangeable parameters or results.

## Inventory accounting

| Inventory | Entries | Meaning |
| --- | ---: | --- |
| Existing shared catalog | 86 | Includes four legacy aliases and context-dependent API/LOOKUP |
| New non-preset entries | 44 | Algorithms, formatting rules and eight locale fixture projections |
| New vocabulary presets | 51 | Configurable choice lists, clearly labeled; not distinct algorithms |
| Shared catalog total | 181 | Actual executable factory registrations, not placeholder names |
| Enabled in bounded JSON workflow | 179 | API/LOOKUP excluded until their execution context exists |
| Scenario-specific controls | 6 | CHOICE, INTEGER, DECIMAL, DATE_OFFSET, REFERENCE, NUMBER_OFFSET |
| Available JSON picker entries | 185 | Includes presets and aliases |

Counts are backed by catalog tests. New registrations automatically reach the
shared synthetic catalog, Entity Architecture catalog/preview, Self Service picker
and AI planner. Output-type metadata determines compatibility; an identifier with
leading zeros is not offered as an integer simply because its characters are digits.

## Delivered in this expansion

- Distributions: binomial, Poisson, exponential, geometric, log-normal, symmetric
  triangular and beta. Resource bounds and any capping/censoring are explicit.
- Ordered data: list cycling, row-index/stride combinations. Cartesian combinations
  require configured strides; this is not an automatic pairwise test-design solver.
- Boundary data: integer, decimal and string-length boundary cycles. Out-of-range
  output is deliberate and still subject to output-contract/assertion validation.
- Identifiers/encoding: seeded UUID v4, hexadecimal, Base64, row SHA-256, configurable
  Luhn numbers, EAN-13, UPC-A, GTIN-14 and ISBN-13-shaped test values. Checksums do not
  establish assigned issuer/product ownership. Seeded bytes are **not credentials**.
- Networking/text: documentation IP ranges, method/media-type vocabularies, reserved
  `.test` URLs, semantic versions, RGB colours and bounded Unicode script samples.
  URL generation makes no network call. Unicode samples are not natural-language prose.
- Calendar: explicit date sequences, weekday-only dates, month ends, leap days,
  bounded UTC timestamps and ISO durations. No current-clock dependency in new rules.
  Weekday dates deliberately do not claim public-holiday awareness.
- Locale fixtures: matching country/name/currency/language/timezone/city/region/postal
  projections for US, GB, IN, DE, FR, CA, AU, NZ, JP, SG, BR, MX, ZA, ES, IT, NL, CH,
  SE, NO, IE, AE, QA. Only two illustrative place rows per country. Postcode examples
  are not verified address assignments. AE/QA postcodes are empty, not invented numbers.
- Presets: banking/cards/loans/payments/KYC; insurance; healthcare operational
  vocabularies; retail; telecom; HR; logistics; manufacturing; education. Users can
  override choices. Independent field choices do not enforce lifecycle transitions,
  clinical correctness, accounting identities or cross-table relationships.

## Usage without AI or a source database

Open **Self Service → Data from test cases**, choose the banking example, edit a field
or add one, then search the generator name. Types, parameter labels and constraints
come from the backend. A preset displays an explicit vocabulary notice.

Examples:

| Rule | Parameter 1 | Parameter 2 | Purpose |
| --- | --- | --- | --- |
| BINOMIAL | 20 | 0.25 | Count successes across 20 trials |
| BANK_TRANSACTION_STATUS | POSTED\|FAILED | empty | Application-specific allowed statuses |
| COMBINATION_VALUE | DEBIT\|CREDIT | 1 | First Cartesian dimension |
| COMBINATION_VALUE | ACTIVE\|BLOCKED\|EXPIRED | 2 | Second dimension; six rows cover all pairs |
| BUSINESS_DATE | 2026-09-01 | 2026-09-30 | Weekday date, no holiday calendar |
| LOCALE_CITY / LOCALE_REGION / LOCALE_POSTAL | IN | 0 | Same-row illustrative location tuple |
| LUHN_NUMBER | 16 | 42 | Luhn-valid test identifier, not a live card |

Review, preview, save and generate. The default is JSON only; nothing writes to an
application or database implicitly. Do not require unique values for a small cyclic
fixture or vocabulary. A unique constraint fails honestly when the domain is exhausted.

## Open gaps — not implemented by this expansion

| Capability | Current boundary / follow-up |
| --- | --- |
| Every vendor generator | No name-by-name equivalence certification; public category audit only |
| Comprehensive country data | Add licensed/provenanced name/address corpora and country-specific identifier algorithms, with independent validators |
| National identifiers | Not covered by new locale fixtures; generic patterns must not be advertised as compliant national IDs |
| Stateful restart across runs | [Linked banking data](LINKED_BANKING_DATA.md) now has durable allocation and exact snapshot replay. Existing governed insert/sequence controls remain; general cyclic/distribution rules are not durable global allocators |
| General linked-generator pipelines | Existing COPY/CASE/TEMPLATE/date dependencies work; arbitrary transform chains and a reusable composition designer remain |
| Automatic cross-table population allocation | Entity Architecture owns general relationships. Linked banking offers one bounded verified composition; generic JSON remains same-record/fixed-array, not an arbitrary multi-table RI engine |
| Persistent custom generator plugins | No arbitrary user Java/Python execution; signed, sandboxed extension lifecycle still needed |
| Pairwise and constraint-solving coverage | Explicit Cartesian strides only; no automatic covering-array/SAT/SMT solver |
| File/database query generators | Governed existing API/relationship paths only; no unrestricted SQL/file/network access in JSON generators |
| Healthcare/financial message standards | Vocabulary presets are not FHIR, HL7, X12, SWIFT or ISO 20022 message generators/validators |
| Images/audio/documents/binary streams | Not part of this bounded scalar JSON engine |
| Massive dataset throughput | Existing JSON cap remains 1,000 rows / 20 fields; no billion-row claim or new distributed execution |

Next acceptance gates: independently validate each new domain algorithm; test real
engine/receiver integration; measure throughput; preserve retry/version semantics;
never relax connector permissions, hosted-data consent or approval requirements to
make a generator appear available.

## Extension contract and evidence

`GeneratorPacks` registers metadata, scalar types, parameters and a bounded compiler
together. `Generators` delegates to it after shared validation. The JSON adapter
accepts those reviewed types; unknown future entries still fail closed. Entity
Architecture translates them to physical database type families.

`kind` distinguishes GENERATOR, PRESET, ALIAS and SCENARIO_CONTROL in JSON catalog
responses. Catalog signatures are grouped for the AI prompt without silently
dropping names. The original planning-input limit and all runtime limits remain.

Tests cover every new registration in the shared engine and in actual JSON
generation, repeatability, independent checksum verification, statistical sanity,
calendar boundaries, invalid configuration, coherent fixture rows, architecture
type compatibility/previews, searchable parameters and visible preset labeling.
Browser tests mock transport; passing them does not prove a live hosted-model call
or a real database provisioning run.

## Research references

- [GenRocket overview and links to category documentation](https://genrocket.helpjuice.com/en_US/generators-overview-12/generators-overview)
- [Public generator browser](https://app.genrocket.com/browse/generators)
- [GS1 identifiers and assigned prefixes](https://www.gs1.org/services/activate/how-to-create-a-GTIN)
- [GS1 check-digit calculator](https://www.gs1ie.org/tools-services/tools/check-digit-calculator/)
- [RFC 5737 documentation IPv4 blocks](https://www.rfc-editor.org/info/rfc5737/)
- [RFC 3849 documentation IPv6 prefix](https://datatracker.ietf.org/doc/html/rfc3849)

Vendor categories inform the gap ledger, not the implementation or source datasets.
