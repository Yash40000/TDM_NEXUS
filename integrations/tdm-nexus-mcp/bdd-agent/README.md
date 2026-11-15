# BDD test data agent adapted for TDM Nexus

This is an adapted copy of the 23-file JavaScript project supplied in
`GenRocket_BDD_Agent_2026-11-10.zip`. The archive remains unchanged. The
original setup guide is retained as `README-GENROCKET-ORIGINAL.md` for
reference. The BDD parser, LangChain/Bedrock planner, plan validation,
parent-child linking, output validators and formatters are preserved.

**Nexus is now the default provider.** The agent reads a BDD feature, text
document, or prevalidated plan; it binds each case/entity to one saved,
reviewed Nexus data specification; then the Nexus MCP server generates the
records. It validates the generated rows again and writes JSON, CSV, XLSX,
XML, SQL, fixed-width, or API-payload files through the original formatter.
GenRocket remains available with `--provider genrocket` and its separate
credentials. This does not make GenRocket's and Nexus's generator catalogs or
tool schemas identical.

## Install and check

Install the [Python MCP server](../README.md) and its [JavaScript client](../js-client/README.md)
first. From this folder:

```powershell
npm ci
npm test
npm run smoke
```

`npm test` includes a real stdio MCP handshake and a BDD feature planning path,
with a fake model, fake Nexus HTTP API and fake token. It does not create
production records. `npm run smoke` uses the
script's original offline mock, not Nexus.

## Use Nexus for one reviewed BDD case

1. Review `examples/nexus-failed-accounts.spec.json`, then create that data
   specification in **Nexus → Self Service → Data from test cases**. Save it as
   reviewed. Note the saved specification UUID. The design may be created
   through the authenticated `POST /api/self-service/data-specs` API with
   `{ "reviewed": true, "plan": <the reviewed JSON> }` if you use API setup.
2. Copy `examples/nexus-spec-map.example.json` to a local file such as
   `nexus-spec-map.json`. Replace the placeholder with the saved UUID. The key
   is `scenarioId/caseId/entityName`. Keep the map local because it identifies
   your owned designs.
3. Under **Access Control → API tokens**, create a token for the same account.
   The account needs `provision.read` and `provision.run`. Put the token in a
   session environment variable, not in a file or chat.
4. Run a dry run and inspect the resolved design before generating:

```powershell
$env:TDM_NEXUS_MCP_PYTHON = (Resolve-Path ..\.venv\Scripts\python.exe).Path
$env:TDM_NEXUS_URL = 'http://127.0.0.1:8088'
$env:TDM_NEXUS_API_TOKEN = Read-Host 'Nexus API token'
npm run cli -- --plan examples/nexus-failed-accounts.plan.json --spec-map nexus-spec-map.json --dry-run
```

5. Generate after reviewing the binding. Choose a new request-key prefix for
   each new job; reuse the **same** prefix and inputs after an uncertain run:

```powershell
npm run cli -- --plan examples/nexus-failed-accounts.plan.json --spec-map nexus-spec-map.json --request-key-prefix bdd-demo-001 --format json,csv,xlsx
```

The result includes the Nexus specification ID, run ID, request key, and
output hash for each entity. It writes files under `outputs/<jobId>/`. Nexus
generation returns synthetic payloads only; it does not prove an application
accepted them or load a database.

## BDD feature files and API mode

For `.feature`, `.txt`, `.docx`, and `.pdf` input, the original LangChain planner
uses AWS Bedrock. Configure your own `AWS_REGION` and `BEDROCK_MODEL_ID`, then
run `--file path/to/file.feature` in place of `--plan`. The model proposes a
plan; Nexus still supplies the records from reviewed designs. If a design does
not match the proposed fields, types, fixed values, options, generator names,
or count, generation stops for human review. Auto-selection is allowed only
when exactly one owned reviewed design matches. `infer` and `regex` fields
require an explicit reviewed mapping.

The original Express API is available on **port 8095** by default (`npm start`).
`POST /api/analyze` accepts `{ "plan": ..., "provider": "nexus", "specMap": ...,
"dryRun": true }` for review. `POST /api/generate` also needs
`"requestKeyPrefix"`. Set `SERVICE_API_KEY` before exposing the API beyond
localhost. The API does not run in the TDM Nexus backend process.
S3 delivery is off unless `--upload-s3` (CLI) or `"uploadS3": true` (API)
is supplied together with `S3_BUCKET`.

The original project allowed GenRocket to create arbitrary attribute payloads
at call time. Nexus deliberately requires saved reviewed specifications.
Generator aliases such as `UUIDGen` are not silently mapped to `UUID`; update
the plan and saved design together. The included old GenRocket examples remain
for `--mock` or `--provider genrocket`; the new Nexus example uses Nexus names.

## Limits and verification

Nexus caps one reviewed design at 1,000 records and 20 scalar fields. This
script's default entity cap remains 100 and total job cap remains 1,000; change
them only after validating workload and output size. The supplied project's
original formatter writes SQL as a file for inspection; it does not execute
SQL. Cross-entity references are filled by the script after each Nexus run and
validated before output.
