# Unique and keyed values in synthetic generation

These rules apply to every generation path: in-memory runs (up to 500,000 rows), single-worker streaming,
partitioned local workers, distributed workers and partition retries. All of these paths build rows through
one class, `TableRules` in `SyntheticGenService`, so they produce values the same way.

## Unique columns

A column is unique when the plan marks it as the primary key, or when the target has a single-column
UNIQUE constraint or unique index on it. ForgeTDM reads the target's indexes at run start.

| Column | How each row gets its value |
|---|---|
| `NATIONAL_ID` `IN_PAN` | The row number picks one of 175,742,424 PAN number slots through a fixed one-to-one shuffle. The value is still a valid PAN (`AAAPA9999A`). Letters 4, 5 and 10 come from the generated value. Two rows never share a slot, even in different partitions, so no shared seen-set is needed. |
| `EMAIL` | The generator puts the row number in the address (`maya.patel42@example.test`), so the value is already unique and is kept as it is. |
| `SEQUENCE`, `PADDED_SEQUENCE`, card numbers, `UUID` | Unique by construction and kept as they are. |
| Anything else | In a single worker, ForgeTDM keeps the value if it is free, tries 25 fresh values, then adds the row number. Partition workers always add the row number. |

**Column length.** Values are cut to the column length before they are checked. The row number that makes a
value unique replaces the end of the value instead of being added after it, so the loader never cuts it off.
For example, row 4,821 of a 6-character code column that already holds `MUMB01` gets `M-4821`, not
`MUMB01-4821` cut back to `MUMB01`. If a column is too short even for the number, the run fails with a clear
message.

Before this change, a partitioned run added `-<row>` to a unique PAN and the loader then cut the value back to
10 characters. Random PANs repeat about four times per million rows, so ORA-00001 (or the local equivalent)
stopped the run. Retries regenerated the same values, so they failed the same way.

**Constraint violations are not retried.** A partition that fails on a unique, primary-key, foreign-key or
check constraint (SQLState class 23) stops at once with the database message. A retry would rebuild the same
rows and fail again.

## Appending to a table that already has rows

An INSERT run with target preparation `NONE`, and no drop and recreate, keeps the rows already in the table.
ForgeTDM keeps new values clear of those rows in two ways.

1. **Offsets, resolved when the run starts.** `SEQUENCE` and `PADDED_SEQUENCE` unique columns start after the
   largest value already stored. Other unique columns continue their row numbering after the number of rows
   already stored, so PAN slots, email numbers and the numbers added for uniqueness do not repeat an earlier
   run with the same seed. The offsets are saved in the job's plan, so partitions and retries use the same ones.
   This applies to database plans without target systems. FRESH releases with target systems already reserve
   sequence ranges in the same way.
2. **A check against stored values while rows are generated.** ForgeTDM reads the values already stored in each
   unique column it generates, except sequences, UUIDs and foreign keys. It holds them as 8-byte fingerprints;
   above 10 million values it uses a fixed 64 MB filter instead. A new value that matches a stored one moves on
   to the next free value. The match ignores case and trailing spaces. Partition workers each read the values
   for their own table.

For ordinary unkeyed generation, these checks reduce repeat-run collisions. Database constraints remain the
final check: concurrent external writers, composite constraints, unsupported collation rules, exhausted domains
or unavailable metadata can still cause a run to fail. This is not a universal collision-free guarantee.

## Same value for the same key

In the table designer, the **Same value per** column sets a key column for a field. Rows with the same value in
the key column get the same generated value. This holds in this table, and in any other table or later run that
uses the same generator, the same settings and the same seed. Column and table names do not affect the value.

Example: set `PAN_NUMBER` in `CUSTOMER_PII_TEST` and `PAN` in `ACCOUNTS` to follow `CUSTOMER_ID`. A customer
with two accounts gets the same PAN in both account rows, and that is also their PAN in `CUSTOMER_PII_TEST`.

How it works: the generator runs on a random stream seeded only by the run seed, the generator, its settings
and the key value. A whole-number key (`1042`) or a numbered code (`CUST-0001042`) also gives the generator its
index, so a keyed PAN takes the slot of the key number and a keyed email carries the key number. A keyed PAN
always takes its slot, even in a table where it is not unique, so it matches the table where it is.

Rules, checked before anything is written:

- The key column must be another column of the same table, and it cannot follow a key itself.
- A foreign-key column takes its value from the parent and cannot have a key. To copy a parent value through a
  foreign key in one run, `LOOKUP` still works.
- A unique column can only follow a key that is unique in the same table. Rows that share a key get the same
  value, so a repeating key would break the unique rule.
- Keys are normalised: `00123`, `123` and `123.0` are the same key.

**Keys the database fills.** If the key is an identity column the database fills (for example `CUSTOMER_ID
GENERATED ALWAYS AS IDENTITY`), ForgeTDM keys on its own generated value for that column, which can differ from
the value the database stores. Map the key column so ForgeTDM inserts it (`GENERATED BY DEFAULT`, or a
foreign key referencing it in the same plan), or key on another column whose stored value ForgeTDM writes.

**Keys that are not numbers.** Keys without a number (for example UUIDs) are hashed into an index. A unique
keyed column can then meet the same value for two keys. Keyed values are never changed independently to resolve
a collision: the run fails instead, preserving the cross-table contract. A target length that would truncate a
unique keyed value is rejected too. Partitioned runs also rely on database constraints to catch collisions
between workers. Numbered keys with different prefixes can share a numeric suffix; do not assume all strings
with numbers have distinct indexes. There is no shared durable key-to-value allocation registry in this feature.

## Where it lives

| Area | File |
|---|---|
| Rules shared by every path (`TableRules`), append offsets, stored-value check, validation | `src/main/java/io/forgetdm/provision/SyntheticGenService.java` |
| PAN slots, length-safe numbering, key normalisation, stored-value fingerprints | `src/main/java/io/forgetdm/provision/SyntheticUniqueValues.java`, `src/main/java/io/forgetdm/core/synth/GeneratorPacks.java` (`uniquePan`) |
| Plan field `keyColumn` | `GenColumn` (designer plans, saved jobs, reusable scenario fields via `SyntheticAssetService`, multi-target projections) |
| Designer setting | `frontend/src/features/synthetic/components/synthetic-designer.tsx` ("Same value per") |
| Tests | `SyntheticUniqueValuesTest`, `UniquePanTest`, `SyntheticUniqueAndKeyedGenerationTest` |
