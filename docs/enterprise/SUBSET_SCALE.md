# Subset planning at scale

Status: implemented 2026-09-26 on branch `feature/cross-app-extraction`. Measured on H2 in memory. PostgreSQL,
Oracle, SQL Server and Db2 numbers still need a run of the benchmark below on real hardware.

## What changed

| # | Problem | Change |
|---|---|---|
| 1 | Every closure pass re-ran every relationship with every key selected so far | **Frontier closure**: each relationship keeps a cursor per direction and expands only keys it has not expanded before. Same pass structure, same guard, same result. |
| 2 | Primary keys looked up per relationship per pass; column types looked up per query (added in the cross-application change) | **Catalog cache**: primary keys, all column types of a table, and foreign keys are read once per table. Shared between planning calls for `FORGETDM_SUBSET_CATALOG_CACHE_SECONDS` (default 120, 0 = per call only), dropped when schema drift finds changes, or via `SubsetService.invalidateCatalog`. |
| 3 | Keys sent as bound IN-lists of 5,000 (900 on Oracle/Db2), in planning and in loading | **Session key table** above `FORGETDM_KEY_TEMP_TABLE_THRESHOLD` keys (default 20,000): one `IN (SELECT fdm_k FROM <temp>)` query. PostgreSQL/H2 temp table, SQL Server `#temp`, MySQL `TEMPORARY`, Oracle 18c+ private temporary table, Db2 declared global temporary table. The table copies the key column's exact type. Any setup failure falls back to IN-lists (after rolling back to a savepoint). `FORGETDM_KEY_TEMP_TABLE=false` turns it off. Used by subset planning, DataScope row copy and managed file output. |
| 4 | Frozen cross-application plans held as strings on the heap, 2–3 copies, for 24 h | **Compact sealed manifests**: gzip, numeric keys as 8-byte longs, AES-256-GCM under a key derived from the masking secret (expiry authenticated). Nothing on the heap between jobs; deleted when every application completes; survives a restart within retention if `FORGETDM_COORDINATED_MANIFEST_DIR` is persistent. |
| 5 | Coordinator re-planned whole applications and re-read all linked values each pass | **Incremental propagation**: linked values are read only for rows not yet propagated along that link; an application that is already planned is extended with the new values only (`SubsetService.extendWithSeeds`). |
| 6 | Whole-schema foreign-key read when no table profile exists | Cached per data source (item 2). Profile-scoped reads were already limited to profile tables. |
| 7 | No measurements | `SubsetScaleBenchmark` (test sources). |

## Measurements (H2 in memory, one JVM, 2 GB heap)

Tree-shaped schema, each table has a parent FK; every tenth table references a lookup table.

| Schema | Engine | Time | SQL statements | Catalog calls |
|---|---|---|---|---|
| 200 tables, 372k selected rows | before | 19.1 s | 1,333 | 1,535 |
| | after | 6.6 s | 418 | 602 |
| | after, second plan (warm cache) | 6.0 s | 418 | 1 |
| | after, key table above 500 keys | 3.6 s | 1,624* | 602 |
| 500 tables, 486k selected rows | before | 13.5 s | 3,031 | 3,533 |
| | after | 6.3 s | 1,048 | 1,502 |
| | after, second plan (warm cache) | 5.4 s | 1,048 | 1 |
| | after, key table above 500 keys | 4.5 s | 4,033* | 1,502 |

\* includes the key-table create, batched inserts and drop.

Every run selected exactly the same keys (SHA-256 digest of all selected keys matched). A random
equivalence run of 600 generated schemas (cycles, self-references, business-key links, DEFER, INDEPENDENT,
filters, row caps, exclusions, traversal rules, whole-schema and legacy paths) produced identical selections,
warnings and load order before and after, with and without the key table.

H2 catalog calls are nearly free. On Oracle or Db2 each catalog call is a dictionary query, so the drop from
thousands of calls per plan to one per table (and to none on a warm cache) matters more there than these
timings show.

Frozen manifests: one million keys take about 4 MB (numeric) or 2.5 MB (text) on disk, written in about
1.5 s and read in about 0.7 s.

## Running the benchmark

```
# H2 (default)
java -cp <test classpath> io.forgetdm.subset.bench.SubsetScaleBenchmark --tables 500 --rows 1000 --drivers 100 --fanout 2
# PostgreSQL / Oracle: an EMPTY schema you may create tables in
... --url jdbc:postgresql://host:5432/bench --user u --password p --schema bench --tables 500 --keytable 20000 --repeat 2
```

Options: `--tables`, `--rows` (per table), `--drivers` (root rows), `--branch` (child tables per table),
`--fanout` (child rows per parent row), `--profiles`, `--keytable`, `--repeat`, `--setup false` to reuse a
generated schema. Output: time, statements, catalog calls, peak heap, selection digest.

## Limits that remain

- Key sets are still Java strings while a plan is being built; `FORGETDM_SUBSET_MAX_KEYS` (5M) still applies.
- The key-table SQL for PostgreSQL, Oracle, SQL Server, Db2 and MySQL follows each engine's documented syntax
  but was only executed on H2 here. Failures fall back to IN-lists, so the risk is speed, not correctness.
- The load-path key table (DataScope copy and file output) was compiled and reviewed but not executed here.
- A catalog change is picked up after the cache expires, after a schema-drift check finds it, or on
  `invalidateCatalog`.
