# Indian field support and limits

Changes made alongside address-group masking (2026-11-26).

| Field | Generation | Masking / consistency |
| --- | --- | --- |
| Full / split address | Existing ADDRESS_BY_COUNTRY is a small generator pool, not the new postal masking catalogue | ADDRESS_IN: pinned broad locality/state/PIN catalogue, shared identity and group |
| First / last name | FIRST_NAME_BY_LOCALE and LAST_NAME_BY_LOCALE with IN | FIRST_NAME / LAST_NAME with param2 LOCALE_IN selects the Indian Latin-script synthetic catalogue |
| Middle name | Reuse FIRST_NAME_BY_LOCALE with IN on the middle-name column | MIDDLE_NAME uses a distinct semantic salt |
| Full name / middle initial | Use TEMPLATE from generated components | FULL_NAME reuses masked components; DERIVED `${middle_name | left(1)}` provides the matching initial |
| PAN | NATIONAL_ID, IN_PAN | NATIONAL_ID, IN_PAN; preserves recognized holder-type character; format-shaped only |
| Aadhaar | NATIONAL_ID, IN_AADHAAR | NATIONAL_ID, IN_AADHAAR; 12 digits, starts 2–9, Verhoeff checksum |
| IFSC | IFSC | NATIONAL_ID, IN_IFSC; fictional branch-code shape, not a registered bank/branch lookup |
| Indian mobile | PHONE_BY_COUNTRY, IN | PHONE with param2 COUNTRY_IN handles local, trunk-0 and +91 forms consistently |
| Fax | FAX, US or IN; E164 / DIGITS / NATIONAL | PHONE with COUNTRY_IN_FAX for Indian landlines, COUNTRY_US for US. PRESERVE_AREA supports the documented two-digit STD set; unsupported areas fail |
| GSTIN | NATIONAL_ID / IN_GSTIN (illustrative Maharashtra fixture) | IN_GSTIN preserves source state/entity code, transforms its embedded PAN using the same secret/salt as IN_PAN, recalculates mod-36 check digit |
| UPI | NATIONAL_ID / IN_UPI | IN_UPI produces test-prefixed local part and @scenara.test; deliberately not a live PSP handle |
| MICR / VID / passport / voter ID / driving licence | NATIONAL_ID / IN_MICR, IN_VID, IN_PASSPORT, IN_VOTER_ID, IN_DRIVING_LICENCE | Same explicit modes; synthetic shapes only, not issued/verified identifiers or live routing |
| Bank account | Existing ACCOUNT_NUMBER generator | BANK_ACCOUNT; bank-specific lengths and account-to-branch relationships need explicit design |

## Name consistency

Mask first, middle and last names before FULL_NAME, and derive the initial last.
Canonical salts are name.first, name.middle and name.last. Independent full-only
masking assumes the same unambiguous tokenization as split names. Indian names with
multiple surnames, patronymics, initials or different ordering cannot reliably be
matched through parsing alone. For those cases use a shared person mapping and
derive the full name; no fuzzy identity inference is implemented.

For individual PAN, set param2 `SURNAME=last_name` (or your actual masked surname
column). That column must be masked first. The fifth PAN character follows its
Latin initial. Use identical settings on GSTIN to keep its embedded PAN consistent.
Missing masked surname or a non-individual PAN fails rather than silently guessing.
The default remains independent substitution when this explicit option is absent.
There is no official issuance lookup or checksum verification for PAN here.
Checksum-valid Aadhaar-like values may coincide with real identifiers. Never submit
these outputs to production authentication, tax, payment, fax or messaging systems.

A generated PAN in a unique or primary-key column takes a unique PAN number slot per row,
so it stays a valid 10-character PAN in every execution mode, including partitions and
INSERT runs into a table that already has rows. To give the same customer the same PAN in
every row and table, set the PAN column's "Same value per" to the customer key. See
[Unique and keyed values in synthetic generation](SYNTHETIC_UNIQUE_AND_KEYED_VALUES.md).

## Limits and remaining work

- GSTIN preserves source state by default. Explicit `GST_STATE=state_code` reads an already-masked two-digit code; combine with `SURNAME=last_name` using a semicolon. Configure that code from a reviewed address-state mapping. No inference from arbitrary state names occurs.
- UPI provider-specific validation and linked account fixtures need approved test PSP configuration. The default test handle may deliberately fail an application's live-handle validator.
- MICR bank/branch/city relationships require an approved bank master; nine random digits do not constitute a verified branch.
- VID is only a 16-digit fixture, never a UIDAI-issued identifier. Driving licence uses an illustrative DL01/2020 prefix; state-specific variants and passport/EPIC issuance rules are not certified.
- Hindi person names and addresses have paired Hindi/Latin fixture support. Hindi addresses currently cover three documented demo localities; arbitrary source transliteration and nationwide Hindi address coverage remain unsupported.
- Current official postal and bank master-data reconciliation, including historical state labels.

## Sources and evidence

- PAN structure: https://www.incometaxindia.gov.in/documents/d/guest/1-permanent-account-number-pan-pdf
- Aadhaar verification: https://www.uidai.gov.in/images/LR_Aadhaar_Handbook_2026.pdf
- IFSC: https://www.rbi.org.in/scripts/PublicationsView.aspx?Id=20315
- Address catalogue attribution: `src/main/resources/seedlists/india-postal.NOTICE.md`.

Tests: IndianIdentityAndNameTest, AddressGroupSampleTableTest and the existing masking
catalogue acceptance tests. These are local fixtures, not live-client certifications.

## Where to configure the rules

- DataScope: column mapping provides a link to Policies. Configure the shared policy
  and choose it for the DataScope job; changes to a shared policy affect other consumers.
- Entity Architecture: Field intelligence -> masking rule browser. Address and Indian
  identifier choices use the same parameter controls as the masking workspace.
- PII Discovery: choose Indian personal & financial data scan scope. Explicit Indian
  identifier names get type-specific recommendations. Full column review offers
  Suggested address groups from column names: choose country and shared identity,
  then review each proposed rule. The scan profile does not infer country or joins.
- File & Text Masking: Profiles -> Add Indian identifier rules to draft. Review each
  pattern and selector, save the profile, then preview fictional samples. Add rule
  supports ADDRESS_IN, ADDRESS_US, MIDDLE_NAME and NATIONAL_ID with labelled controls.

### Explicit file address context

Example text: `id=A-1; address=Fictional old address;`
Regex: `id=(?<addressid>[A-Z0-9-]+); address=([^;]+)`
Mask capture group: `2`; function: ADDRESS_IN; part: FULL; options: KEY=addressid.
Use the same secret/seed/group as database masking. Named captures provide original
context; they are not themselves removed unless another reviewed rule masks them.
Free-text preview requires identity and value in the same match. Native CSV jobs now
provide original row columns; native JSON jobs provide direct scalar siblings within
each object; native XML jobs provide unique simple sibling elements, including CDATA
values. Snapshots are captured before mutation, so earlier fields cannot change the
address identity. Repeated XML siblings are excluded from identity context. No key
is inferred from another record, parent object or distant document section.
Named captures that conflict with original siblings fail. Excel and free-text paths
still require explicit named captures. Structured sibling context supplies original
values plus a separate map of successfully masked siblings. CSV rows, JSON objects
and unique XML leaf siblings order explicit surname/state dependencies before PAN
and GSTIN. Missing masked dependencies and cycles fail closed. XML attributes,
repeated sibling elements, Excel and free-text do not provide this dependency graph.

### Additional verification

`IndianExtendedMaskingTest` checks PAN/GSTIN embedding and checksum, surname linking,
Indian locale full/split names, normalized phone forms and all new identifier modes.
`StructuredAddressContextTest` checks per-object JSON isolation, XML sibling/CDATA
context and missing identity rejection. These are regression fixtures, not evidence
of an installed client's application accepting every generated identifier.

## Hindi / Latin paired person fixtures

In a first/middle/last/full name rule, choose **Hindi · shared person identity** or
**Latin companion · shared person identity**. Choose the identity column and optional
person group. API param2 uses `PERSON_IN_HI;KEY=person_id;GROUP=party` or
`PERSON_IN_LATIN;KEY=person_id;GROUP=party`. Full-name param1 selects the name order.
Use canonical name salts, the same secret/seed, identity value and group in all tables.
Column names may differ between tables; identity values must match. Missing identity
fails. The selected paired spelling is independent of source spelling and row order.

The bundled v1 fixture list contains 36 first/middle and 24 family-name pairs. It is
deliberately a reviewed small bilingual fixture, not a unique-name guarantee or a
claim of comprehensive Hindi demographic coverage. It does not translate arbitrary
original names. Use the larger LOCALE_IN catalogue when Latin-only variety matters.
For Hindi middle initials use `${middle_name | initial}`: it preserves the first
Unicode grapheme (including vowel marks); `left(1)` remains a literal substring.
PAN surname linkage requires a Latin companion surname column, not Hindi text.

## Reusable file demo

File & Text Masking → Masking profiles → New profile → **Use Indian consistency demo**.
Review the six rules, choose Active and save. **Download fictional demo JSON** supplies
two fictional records, deliberately ordered with identifiers before their dependencies.
Upload that JSON using the saved profile. Verify PAN character five against the Latin
surname, embedded PAN in GSTIN, GST state 27 and the Maharashtra address. The state
rule is fixed for this bounded fixture, not a general state-to-code lookup.
Hindi full names share the same person identity as the Latin surname.
The preset and download are shipped in source and can be recreated on another installation.

### Local verification, 2026-11-26

91 focused backend tests passed; TypeScript checking passed. The packaged backend
was restarted and management health returned UP. Using the signed-in administrator,
profile #5 (Scenara Indian consistency demo, active v1) and file run #15 were saved
in this installation. Run #15 completed with 12 matches across two JSON records.
Downloaded output was checked for surname/PAN initial agreement, matching embedded
PAN in GSTIN, state-code/address agreement and Hindi names. IDs are installation-local.
This live file result does not replace a live DataScope or Entity Architecture demo;
those paths currently have the automated adapter/engine evidence described above.

`HindiPersonMaskTest` checks 300 shared identities in both scripts, split/full name
composition across different table key names, missing-key rejection and vowel marks.
