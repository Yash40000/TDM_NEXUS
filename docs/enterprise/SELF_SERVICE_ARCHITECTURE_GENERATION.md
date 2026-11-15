# Self-Service generation from an Entity Architecture

QA can enter a request such as “Create 1000 new insurance customers with linked policies and billing accounts for QA” under **Self-Service → Generate from request**.

The preview selects a visible published architecture, reads authorized column metadata and bounded sample signals, proposes source-independent generators, identifies relevant tables and their required parents, and offers a target route per application. A Groq or OpenAI session model can suggest generators; its key is used for the request only and is not stored. Source record values are not sent to a hosted model.

The reviewer sees and can edit each table count and generator choice. The root count is fixed to the count in the request. A shared identity name is linked to its customer root only when the published architecture declares the same dependency domain and both tables carry a `party_key`; that one-to-one proposal requires equal table counts. The published architecture and its masking rules are unchanged.

Review freezes the proposed rules, counts, architecture version, and per-application target routes. Launch creates a governed synthetic execution plan and uses the existing multi-target generator and run history. Administrators use the configured approval bypass; other users need a different authorized approver. Only non-production database targets are accepted. INSERT uses fresh identity reservation, so repeated runs do not restart generated sequences at one.

The fictional insurance demo prefills its isolated QA target schemas (`qa_pc`, `qa_bc`, `qa_cc`). After a run, **Open QA insurance app** searches delivered customers and shows their linked policy, billing, and claim records. The QA list ranks generated numeric customer IDs correctly and opens a delivered QA customer by default. This demo uses fictional H2 data. A real application target needs its own approved connections and schema.

For new reviewed generation runs, the same generated logical rows are also materialized as a governed XLSX workbook per application. Each workbook has a sheet per physical table, so a tester can inspect the generated customer IDs and the policy, billing and claim rows that refer to them. **Delivery status → Your generated data** provides the run-specific downloads after the workbook targets complete. Files use the existing execution artifact access checks and expire after 45 days. Older completed runs are not retroactively given workbooks; their generated rows were not retained in a run-specific export.

Limits: up to 12 applications, 25 tables, 250 inspected columns, 50,000 root rows, and 500,000 planned logical rows per request. Generator and target choices still require human review. Database targets load before workbook targets, so an output failure after a committed database load is reported as a partial run and must be investigated before retrying.
