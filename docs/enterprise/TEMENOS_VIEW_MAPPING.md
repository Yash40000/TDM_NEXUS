# Temenos Oracle view mapping proposals

This feature is a conservative metadata parser and read-only catalog reader. It is **not** a general SQL parser, approved dictionary, masking plan, Oracle write adapter or TAFJ compatibility certification. No client implementation or real Oracle-driver test has been performed for this addition.

The proposal lab described below remains read-only. The newer [Connected workspace](TEMENOS_CONNECTED_WORKSPACE.md) adds user-reviewed mapping persistence, metadata drift checks, Oracle/PostgreSQL bounded extraction and an explicit fictional demo installer. Statements about missing persistence below refer to this standalone proposal lab, not the connected workspace.

## Try without a client database

The current packaged update is `target-data-spec/tafj-views/forgetdm-1.0.0.jar`. Restart the backend in its existing environment with this JAR before testing the endpoints. Do not build over an in-use JAR on Windows; use a separate output directory, for example `mvn -Dforge.build.directory=target-data-spec/tafj-views package` when that directory is not serving a running process.

Open **Temenos Masking → View mapping lab → Load fictional view example → Analyze mapping proposals**. The example includes a record key, positional scalar fields, repeated address fragments and an intentionally unresolved local function. Download the source identity and proposal as JSON. Input edits discard previous proposals. No supplied SQL is executed and no data-source connection is needed.

The example is compiled into the backend and travels with the project. It is fictional and must never be installed as a client dictionary. SELECT bodies may be pasted for offline analysis, but must contain metadata only, not customer values or secrets. They are not persisted as approved mappings by this feature; exported files contain the definition you supplied.

## Read existing Oracle views

In **Oracle profile**, select a source and specify exact physical identifiers, then **Discover view mappings**. The same discovery-management, data-source permission and source ownership checks apply as metadata inspection. Only catalog SELECT statements are executed, never a view query, custom function, DDL or application update.

- `ALL_DEPENDENCIES` locates accessible direct view dependencies in the same owner; matching a name prefix is not treated as lineage.
- `ALL_VIEWS.TEXT` is streamed with a hard size bound. `TEXT_VC` is deliberately not used because it may truncate at 4,000 characters.
- At most 20 views and 65,536 characters per definition are inspected. More views produce an explicit incomplete-inventory warning. Each statement has a 10-second timeout; the controller shares a two-request concurrency gate with physical inspection. Overall time depends on catalog latency and connection-pool limits.
- Empty results mean no *visible direct* views, not proof that no views exist. Nested views, synonyms, cross-schema dependencies, remote links and other editions/containers are not followed.

Oracle references: [ALL_VIEWS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_VIEWS.html), [ALL_DEPENDENCIES](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_DEPENDENCIES.html).

## Supported proposal grammar

Plain SELECT from one explicitly matching physical table, optionally schema-qualified and aliased. Quoted identifiers retain case; ordinary identifiers follow Oracle uppercase semantics. Supports direct qualified columns and `EXTRACTVALUE(alias.payload, 'path')` / `EXTRACT(alias.payload, 'path')` with an explicit projected column alias.

Recognized paths are narrowly bounded `/row/cN` selectors with optional exact occurrence or numeric `m`/`s` attribute equality. `position()=N` becomes `[N]`, never a wildcard; an ending `text()` selects the corresponding leaf value. Scalar and fragment expressions remain review candidates, not claims of complete occurrence coverage. Multiple aliases for the same selector raise an overlap warning.

Namespace bindings, arbitrary XPath, three-argument extraction, custom functions, transformations, promoted columns, XMLTABLE, XMLQuery, JSON_TABLE, joins, filters, subqueries, wildcards and compound queries are unresolved. Malformed, oversized or ambiguous definitions are rejected or explicitly marked unresolved. No fallbacks infer field meaning from sample contents. These restrictions are deliberate acceptance boundaries, not claims that such views are invalid in Temenos.

Every result has a SHA-256 source/definition fingerprint, per-field evidence/reason and `executable=false`. Fingerprints are not yet a persisted drift-enforcement system. Column aliases suggest logical names; the actual dictionary, release/build, local fields, associations, financial invariants and sample round-trip checks still need review. A SQL view's scalar projection may omit later multivalues; it cannot establish whole-record privacy coverage.

## API

- `GET /api/discovery/temenos/view-example` — `discovery.read`, fictional SELECT fixture.
- `POST /api/discovery/temenos/view-analysis` — `discovery.manage`; body: `owner`, `table`, `payloadColumn`, `keyColumn`, `definition`.
- `POST /api/discovery/temenos/oracle-views` — `discovery.manage` plus `datasource.read` and source access; same source-identity request shape as `/oracle-profile`. The release label is not a parser compatibility guarantee.

Responses are no-store. No approval, automatic policy application or database masking endpoint is introduced. Reviewed dictionary persistence, namespace/XMLTABLE parsers, indirect lineage, Oracle integration fixtures and approved clone write-back remain future work.
