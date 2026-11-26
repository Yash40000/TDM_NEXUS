# Consistent full and split address masking

## Configuration shared by DataScope and Entity Architecture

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
If the full-address-only table has no shared identity column, join in that identity
before masking; the engine cannot safely infer it from the other table.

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
