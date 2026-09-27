# Row consistency: templates, derived columns and linked addresses

Fields in one row often describe the same thing. Examples are a full name next to first and last name, a full
address next to street, city, state and ZIP, an age next to a date of birth, and a card's last four digits
next to the card number. Synthetic generation and masking can keep these fields in agreement. **Nothing is
linked automatically.** The designer suggests links and the user applies them.

## Template language (shared)

Synthetic `TEMPLATE` and masking `DERIVED` use the same template language, implemented in
`core/expr/FieldTemplate`.

| Write | Result |
|---|---|
| `${first_name} ${last_name}` | Concatenation. Any other text is kept as typed. |
| `Mr. ${last_name | upper}` | Functions are applied with `|`, left to right. |
| `${first_name | left(1)}.${last_name | lower}` | Substring, then case. |
| `$$` | A literal `$`. |
| `${full_name:slug}` | Legacy modifier form, still accepted. |

The functions are:

- **Case:** `upper`, `lower`, `title`
- **Cut:** `left(n)`, `right(n)`, `substr(start[,length])` (1-based), `first`, `last`, `rest`, `initial`
- **Clean:** `trim`, `digits`, `letters`, `nospace`, `slug`, `replace(find,with)`
- **Format:** `pad(width[,char])`, `padright(width[,char])`, `mask(keep[,char])`, `date(pattern)`, `age`, `cardbrand`,
  `sha256`
- **Fallback:** `default(text)`

Arguments are whole numbers or quoted text (`'x'` or `"x"`). A template is at most 2000 characters, and its
output is at most 4000. Rendering is pure string work: no I/O and no code.

The **template builder** (`frontend/src/components/template-builder.tsx`) offers the following:

- **Add field:** other columns of the table.
- **Apply function:** applies to the field at the cursor. Arguments are asked for inline.
- Separator buttons (space `,` `-` `.` `@` `_` `/`) and **Add text**.
- A list of the fields the template reads. Fields that are not in the table are shown in orange.
- A live **Example** that uses stand-in values and comes from the same engine as a run.

## Synthetic generation

- `TEMPLATE` also accepts these special tokens:
  - `${row}`: the row number, for unique emails and usernames.
  - `${domain}`: a test email domain.
  - `${rand:A|B|C}`: a random pick.

  A column named `row` or `domain` takes precedence over the special token.
- `POST /api/synthetic/template/preview {template, values}` returns `{fields, output}` or `{error}`. It
  requires `synthetic.read`.
- `POST /api/synthetic/consistency-check` takes a plan and returns suggestions. It requires `synthetic.read`.
  The table editor shows the suggestions in a banner with **Apply**, **Keep** and **Apply all**:

| Fields in the table | Suggested fix |
|---|---|
| first name, last name, full name | full name → `TEMPLATE ${first} ${last}` |
| first name, last name, email | email → `TEMPLATE ${first | lower}.${last | lower}${row}@${domain}` |
| first name, last name, username | username → `TEMPLATE ${first | left(1) | lower}${last | lower}${row}` |
| city, state, ZIP from different families | align to the first part's family (`CITY/STATE/ZIP` or `*_BY_COUNTRY`, with the same country and states) |
| `ADDRESS_BY_COUNTRY` address, no street column | city, state and ZIP → `*_BY_COUNTRY` with the address's country and states |
| other full address, no street column | address → `ADDRESS_BY_COUNTRY`, and the parts → `*_BY_COUNTRY` |
| street column plus other parts | full address → `TEMPLATE ${street}, ${city}, ${state} ${zip}` |
| date of birth, age | age → `TEMPLATE ${dob | age}` |
| card number, last four | last four → `TEMPLATE ${card | digits | right(4)}` |
| card number, card type / brand / network | card type → `TEMPLATE ${card | cardbrand}` |

Names are matched on common forms and business prefixes (`cust_first_name`, `billing_city`, `pin_code`
and similar). Look-alike names such as `product_name`, `ip_address` and `loan_state` are ignored. Columns
that are already derived, foreign keys, `NULL` or `LITERAL` are never flagged.

**Behaviour change (bug fix).** `CITY_BY_COUNTRY`, `STATE_BY_COUNTRY`, `POSTAL_BY_COUNTRY` and
`ADDRESS_BY_COUNTRY` now take one location per row for each table, keyed on the plan seed and the table.
They agree whenever their country and states match. Before this change, each column picked its own
location, so a row could say "Pune, KA". Runs with the same seed therefore produce different values for
these columns than before.

The starter design and the name-based suggestions for imported tables now use `ADDRESS_BY_COUNTRY`,
`CITY/STATE/POSTAL_BY_COUNTRY` and `CREDIT_CARD` (mixed brands). `ADDRESS_US` and `CITY_STATE_ZIP` are
masking functions, not generators, so plans that still use them fail with "Unknown generator". Change
those columns in saved plans. `CREDIT_CARD` is both a masking function and, since 2026-09-27, a
generator.

## Masking

### DERIVED

`DERIVED` builds a column from the other columns of the same row **as they are written**:

- A masked column contributes its masked value.
- A column without a rule contributes its original value.
- The original value of a masked column is never read.

| | |
|---|---|
| `param1` | The template, for example `${first_name} ${last_name}`, `${card_no | digits | right(4)}` or `${dob | age}`. |
| `param2` | `FAIL` (default): a referenced field with no value stops the run and names the field, never the value. `EMPTY`: the field contributes nothing. |

Evaluation order for each row is:

1. `FIRST_NAME` and `LAST_NAME`
2. Other rules and copied columns
3. `FULL_NAME`, `EMAIL` and `SCRIPT`
4. `DERIVED`

A `DERIVED` column that reads another `DERIVED` column runs after it. Cycles keep column order and fail
with the missing-field message. `MaskingSemantics.evaluationOrder` holds this order. It is used by
provisioning (copy, subset and in-place), the DataScope mask preview, business-entity capsules and mapping
execution. Every output, including numbers and dates, is visible to `DERIVED` and `SCRIPT`.

`DERIVED` is not offered for File & Text masking, which has no row. Structured leaves (XML/JSON) and
copybook records have no sibling columns, so `DERIVED` fails there with a clear message.

Previews:

- `POST /api/policies/preview` with `function=DERIVED` fills each referenced field from `field.<name>` in
  the body, or with a `[name]` placeholder.
- The UI template builder sends stand-in values.

### Linked addresses: `KEY=<column>`

`ADDRESS_US` and `CITY_STATE_ZIP` accept `param2` options separated by `;` or `,`:

| Option | Meaning |
|---|---|
| `PRESERVE_STATE` | Keep the source state. With a key, the row's state column wins, so every keyed column lands in one state. |
| `OBFUSCATE_ALL` | Default: a new state. |
| `KEY=customer_id` | Every address column keyed on the same column gets **one fake address**, chosen from the key's original value. |

With a key, the following all agree:

- `ADDRESS_US` `LINE1`, `CITY`, `STATE` and `ZIP`
- the `FULL` address
- `CITY_STATE_ZIP` `CITY` and `FULL`

This also holds across tables. For example, `customers.address` and `orders.ship_to` keyed on `customer_id`
get the same fake address for the same customer. Without a key, each column masks its own value as before.

A full address can also be built from masked parts with `DERIVED`, for example
`${street}, ${city}, ${state} ${zip}`.

In the UI, the masking policy editors and the PII Discovery column editor show:

- **State:** New / Keep source state
- **Same address as key:** a column picker

## Referential integrity: covered and not covered

The following cases are covered:

- **Primary key / foreign key values.** Masking shares a salt across related key columns. Generation lets
  a child inherit the parent key.
- **Same value, same mask, everywhere.** Deterministic masking gives the same output for the same input,
  across tables and runs, when the seed and salt are the same.
- **Name, email and username.** Generation uses the suggestions above. Masking uses `FULL_NAME` and
  `EMAIL NAME_SAFE`, which read masked first and last names. `DERIVED` handles any other names or formats.
- **Address parts and full address.** Generation uses the `*_BY_COUNTRY` family. Masking uses the `KEY`
  option or `DERIVED`.
- **Age and date of birth, card and last four digits, initials, display and masked account forms.**
  Covered with `mask(4)` and `DERIVED` / `TEMPLATE`.

The following cases are **not** linked yet:

- a gender column and first-name gender
- phone area code and state
- postcode and a separate country column
- totals that must equal the sum of line items
- names inside free-text notes

## Tests

- `FieldTemplateTest`
- `SyntheticRowConsistencyTest` (suggestions, generated rows that agree, shared location per row, template
  preview)
- `MaskingDerivedFieldsTest`
- `DerivedNameProvisioningOrderTest`
- `MaskingFunctionCatalogAcceptanceTest` (`DERIVED` reference and invalid cases)
- RBAC route matrix entries for the two synthetic endpoints
