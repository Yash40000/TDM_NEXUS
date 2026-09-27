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

## 2026-09-27 additions: people, users, calendar and finance

A gap review of names, addresses, dates, financial, account, card, phone and email
generators added 16 entries. The shared catalogue now has 196. Every entry has typed
settings (choices, numbers, dates, weights), validation and a live sample, and the same
settings dialog appears in Synthetic data, Entity Architecture → Field intelligence and
Mainframe → MF File Generator.

| Area | Generator | Settings | Notes |
| --- | --- | --- | --- |
| Person | `SSN` | Format `DASHED`/`DIGITS`/`SPACES`; Range `VALID`/`NEVER_ISSUED` | `NEVER_ISSUED` uses areas 900–999, which are never assigned |
| Person | `DATE_OF_BIRTH` | Minimum and maximum age (18–80) | `yyyy-MM-dd`, relative to today |
| Person | `NATIONAL_ID` | `UK_NINO`, `CA_SIN`, `IN_PAN`, `IN_AADHAAR`; `PLAIN`/`SPACED` | Format- and checksum-valid (Luhn, Verhoeff); values may coincide with real ones, so use them in test environments only |
| Person | `PHONE_BY_COUNTRY` | `US`/`UK`/`IN`; `NATIONAL`/`E164`/`DIGITS` | US 555-01xx and UK 07700 900xxx are fictional ranges |
| Person | `NAME_TITLE` (preset) | Allowed values | Mr, Ms, Mrs, Miss, Dr, Mx |
| Address | `ADDRESS_LINE2` | Share of rows that have one (%) | Apt / Suite / Unit / Floor; the rest are empty |
| User | `PASSWORD` | Length 4–128; `STRONG`/`ALNUM`/`LETTERS`/`PIN` | Seeded test data, not a secret. Existing `USERNAME` and `EMAIL` cover the rest |
| User | `USER_AGENT` | none | Common desktop and mobile browser strings |
| Calendar | `TIMESTAMP_SEQUENCE` | Start instant; step (`15m`, `1h`, `1d`, `1w`) | Ordered event stream: row 1 is the start |
| Calendar | `BUSINESS_HOURS_TIMESTAMP` | Start and end date | Monday–Friday, 09:00–17:00; no holiday calendar |
| Calendar | `DATE_AFTER` (changed) | Amount now accepts `m`, `h` or `d` (`30`, `8h`, `90m`) | Keeps the base value's shape (date, or timestamp with `T`/space/`Z`) |
| Card | `CREDIT_CARD` | Brand mix (weights); `DIGITS`/`SPACES`/`DASHES` | Mixed Visa, Mastercard, Amex, Discover, JCB, Diners, UnionPay; Luhn-valid and collision-free per column |
| Card | `CARD_EXPIRY` | Months ahead, minimum and maximum | `MM/yy` |
| Card | `CVV` | 3 or 4 digits | |
| Banking | `IFSC`, `SORT_CODE`, `EIN` | Bank code (IFSC); `DASHED`/`DIGITS` | Shape-valid. IFSC uses public bank codes with random branch codes; EIN uses IRS-assigned prefixes. Values may coincide with real ones |
| Finance | `CURRENCY_CODE` (preset) | Allowed values | USD, EUR, GBP, INR, JPY, AUD, CAD, CHF, SGD, AED |

Related changes:

- `SEQUENCE` asks for **Start at** (for example 7). It is stored as the offset before the
  first number, so saved plans are unchanged.
- Template functions `cardbrand` (VISA, MASTERCARD, AMEX, DISCOVER, JCB, DINERS, UNIONPAY
  or empty) and `sha256` (hex). The consistency check suggests
  `TEMPLATE ${card | cardbrand}` for a card type/brand column next to a card number.
- Name-based suggestions: `card` → `CREDIT_CARD`, `cvv` → `CVV`, card expiry →
  `CARD_EXPIRY`, `password` → `PASSWORD`, `username` → `USERNAME`, `dob`/`birth` →
  `DATE_OF_BIRTH`. Mainframe suggestions also fit the field: SSN in a field shorter than 11
  bytes uses `DIGITS`, and a newly chosen text or digit generator takes the field width.
- Entity Architecture: row-derived generators (`TEMPLATE`, `COPY`, `CASE`, `DATE_AFTER`,
  `LOOKUP`, `API`) are marked **Synthetic designs only** and cannot be applied. Entity
  copies and generation runs stop at preflight (`FIELD_ACTION_MODE` /
  `ARCHITECTURE_GENERATION_MAPPING`) and name the fields, instead of writing NULL.
- The MF File Generator accepts row-derived generators, because it runs the synthetic
  engine on one record. Templates refer to other fields by copybook path.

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
| National identifiers | `SSN`, `NATIONAL_ID` (UK NINO, Canadian SIN, Indian PAN and Aadhaar) and `EIN` are format-valid. Other countries are not covered; generic patterns must not be advertised as compliant national IDs |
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
