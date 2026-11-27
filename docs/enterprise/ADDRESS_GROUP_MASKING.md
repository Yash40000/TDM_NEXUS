# Consistent full and split address masking

## Configuration shared by DataScope and Entity Architecture

### Address content matching without a key (ADDRESS_IN)

The guided editor supports **Full-address column** (`SOURCE=full_address`) and
**Combine split columns** (`PARTS=line1,line2,city,state,pin,country`). No primary
key, customer ID or address ID is required. Configure every output component of
the same address with the same source-column selection. Column names may differ
across tables: original content, order, group, seed and secret must agree.

The engine joins nonblank source components and normalizes Unicode NFKC, case,
commas and whitespace. For example `12 Lotus Road, Pune, Maharashtra 411001`
matches parts `12 LOTUS ROAD`, `Pune`, `Maharashtra`, `411001` in that order.
The resulting full masked address is exactly the concatenation of its masked
components. Original source values are used even if another column was already masked.

Missing mapped columns and entirely blank addresses fail rather than using a row
number or unrelated key. Optional blank components can be omitted from the matching
content. Abbreviations, reordered components, omitted countries and fuzzy matches
are not resolved automatically. Normalize those through a reviewed mapping before
claiming they represent the same address. This is deterministic content matching,
not a postal address parser or a guarantee that different addresses never collide.

`IndianAddressSourceTest` covers same-table full/split output, different-table
full/split input without IDs, formatting normalization and invalid configurations.
The key-based configuration below remains supported for existing jobs.

Select `ADDRESS_IN` for Indian addresses, or `ADDRESS_US` for US addresses.
Configure all fields of one logical address with the same seed and semantic salt.
Both workflows must use the same project masking secret for cross-workflow equality.

| Table | Column | Function part | Options |
| --- | --- | --- | --- |
| full_addresses | full_address | FULL | KEY=address_id |
| split_addresses | line1 | LINE1 | KEY=party_address_id |
| split_addresses | line2 | LINE2 | KEY=party_address_id |
| split_addresses | city | CITY | KEY=party_address_id |
| split_addresses | state | STATE | KEY=party_address_id |
| split_addresses | pin | PIN (India), ZIP (US) | KEY=party_address_id |
| split_addresses | country | COUNTRY | KEY=party_address_id |

The two identity columns may have different names but must carry the same original
address identity value. Do not use customer_id alone if one customer has multiple
addresses. Use a stable address ID or a precomputed shared composite identity.
No fuzzy matching or extraction of identity from free-form address text is performed.
If the full-address-only table has no shared identity column, use the Indian
address-content matching method above. It requires matching address content rather
than an inferred relationship. The US key-based method still requires shared identity.

India supports `GROUP=home` / `GROUP=billing` in options. Use the same group on all
columns representing the same address, including across tables. US groups can use
distinct semantic salts, e.g. `address.us.home` and `address.us.billing`.
India accepts `STATE=Karnataka` (full catalogue state name) to restrict selection;
use the identical restriction in both tables. Unknown state names fail closed.
US `PRESERVE_STATE` requires consistent original state context in both tables;
omit it when the full-only source cannot provide an unambiguous matching state.

Missing/blank configured identity keys stop masking instead of silently producing
different addresses. Keyed US and Indian rules fill empty components, including
LINE2, so FULL remains equal to the assembled components. This also fills an empty
FULL field. For an absent address, exclude the entire group using an explicit policy
condition; do not apply the group to only some of its fields.

Indian CITY is the postal locality from the catalogue, not necessarily a city or
municipality. Street, house, flat and building details are fictional. Locations are
selected together, not by independently randomizing PIN and state. Output is not a
guarantee of postal deliverability, uniqueness, all fields changing, or anonymity.

## Catalogue and reproducibility

The bundled catalogue is a pinned GeoNames postal-code snapshot, not a claim of
complete or current India Post coverage. No network lookup occurs during masking.
Changing the catalogue changes deterministic outputs: pin the same application
build/catalogue on every participating worker and workflow.
See `src/main/resources/seedlists/india-postal.NOTICE.md` for provenance/license.
The generator combines 155,542 locality/state/PIN tuples with fictional premises;
the tuple count is not the maximum number of generated addresses.
This snapshot contains 19,238 distinct PINs and 35 state/territory labels. Some labels
are historical (for example Pondicherry), and Ladakh is not a separate label. Do not
present these counts as verified nationwide current coverage. Validate the catalogue
against the client's required regions before deployment.

## Verification and sample tables

### Hindi companion addresses

Choose `SCRIPT=HI` or `SCRIPT=LATIN_PAIRED` with the same KEY, GROUP and optional
STATE restriction. Both use the same three-locality bilingual fixture catalogue:
New Delhi GPO, Lucknow GPO and Jaipur GPO. Full and split fields compose exactly;
Hindi and Latin companions share premises numbers and PIN. `SCRIPT=LATIN` remains
the broader GeoNames catalogue and is not the companion of `SCRIPT=HI`.
See `india-postal-hi.NOTICE.md` for provenance and scope. These are fictional
premises, not arbitrary address translation or nationwide verified Hindi coverage.

`AddressGroupSampleTableTest` creates two isolated H2 sample tables, `full_addresses`
and `split_addresses`, and writes 1,000 masked pairs for each country and adapter
salt path. A database join checks exact equality of FULL with the concatenated
components. It also checks missing-key errors, unknown-state rejection, groups,
empty components, variety and architecture catalogue visibility.

Run:

```powershell
mvn '-Dtest=AddressGroupSampleTableTest,MaskingDerivedFieldsTest,MaskingCrossTableConsistencyTest' test
```

These are isolated adapter/engine tests, not proof of a live DataScope or coordinated
architecture job. They do not create tables in a registered client database or in
the application UI. A live demo requires choosing a non-production demo connection.

## Guided address multi-column lookup

The ADDRESS_IN editor can match on one original column such as ADDRESS_LINE1. All mapped outputs use the same normalized matching value, group, language, state restriction, and run seed. Equal line 1 values intentionally select the same address even if their source cities differ. Select combined columns when city must distinguish them. No primary key or user-maintained lookup table is required; this is deterministic catalogue substitution, not IBM Optim's HASH_LOOKUP implementation.

Entry points:
- PII Discovery: Configure ADDRESS_IN → Address multi-column lookup. Browse actual table metadata; review seven output mappings; save the group in one transaction. Existing approval decisions remain unchanged. New findings are SUGGESTED.
- Entity Architecture: Field intelligence → Address multi-column lookup. Applies the group to the editable current-table draft. Save field intelligence afterward. Linked key fields are excluded.
- DataScope: Column map → select a masking policy → Address multi-column lookup. Uses source column names. Saving modifies the shared policy; columns must use Map / policy to consume it.
- Masking policies: Add-rule area → enter table/schema → Address multi-column lookup. Existing rule columns are suggestions; exact additional column names can be entered. Normal execution metadata validation still applies.
- File & Text Masking: Profile editor → Address multi-column lookup. Adds/replaces simple structured field-selector rules in the draft. Save the profile version afterward. Arbitrary free text and nested paths require individual rules.

Destination suggestions are editable and optional. Duplicate destinations are refused. Blank destinations leave existing rules untouched. Preview shows full address, line 1, line 2, city, state, PIN and country together using fictional inputs. Preview does not apply masking, approve findings or change application data. This group wizard currently covers Indian addresses; it does not add a name-group or US-address-group implementation.
